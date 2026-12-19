import assert from "node:assert/strict";
import { resolveR2Config, sha256Hex, sanitizeObjectKey, buildR2ArchiveKey, gzipCompress, gzipDecompress, r2PutObject, r2HeadObject, r2GetObject, checkR2Health } from "../supabase/functions/_shared/cloudflareR2.ts";
import { resolveTursoConfig, executeTursoPipeline, toTursoArg, ensureTursoArchiveSchema, checkTursoHealth, upsertArchivedBatchToTurso, verifyTursoBatchReadBack } from "../supabase/functions/_shared/tursoArchive.ts";
import { ARCHIVE_TABLE_REGISTRY, canonicalizeRowForChecksum, buildTursoRecordsFromRows } from "../supabase/functions/_shared/archiveTransferEngine.ts";

let passed = 0;
let failed = 0;

async function runTest(name: string, fn: () => Promise<void> | void) {
    try {
        await fn();
        passed++;
        console.log(`PASS: ${name}`);
    } catch (err) {
        failed++;
        console.error(`FAIL: ${name}`, err);
    }
}

console.log("=== FuturePlus Three-Layer Database Architecture Test Suite ===");

await runTest("Table registry contains all required tables across categories", () => {
    const expectedTables = [
        "elliott_wave_analyses", "elliott_wave_events",
        "institutional_ai_reviews", "ai_market_analyses", "ai_forecast_scenarios",
        "ai_entry_setups", "ai_confirmation_checks", "ai_tool_call_logs", "ai_decision_history",
        "scanner_batches", "scanner_execution_logs",
        "historical_market_data", "historical_pattern_features", "historical_market_structure",
        "historical_pattern_matches", "historical_validation_results"
    ];
    for (const t of expectedTables) {
        assert.ok(ARCHIVE_TABLE_REGISTRY[t], `Missing registry entry for ${t}`);
    }
    assert.ok(Object.keys(ARCHIVE_TABLE_REGISTRY).length >= 16);
});

await runTest("Row canonicalization produces deterministic SHA-256 checksums", async () => {
    const rowA = { id: "123", symbol: "BTCUSDT", price: 65000.5, meta: { b: 2, a: 1 } };
    const rowB = { meta: { a: 1, b: 2 }, price: 65000.5, symbol: "BTCUSDT", id: "123" };
    const canonA = await canonicalizeRowForChecksum(rowA);
    const canonB = await canonicalizeRowForChecksum(rowB);
    assert.equal(canonA, canonB);
    const shaA = await sha256Hex(canonA);
    const shaB = await sha256Hex(canonB);
    assert.equal(shaA, shaB);
    assert.match(shaA, /^[a-f0-9]{64}$/);
});

await runTest("Gzip compression and decompression roundtrip maintains bit-exact fidelity", async () => {
    const rawData = "FuturePlus institutional market intelligence archive JSONL payload data 1234567890\n";
    const compressed = await gzipCompress(rawData);
    assert.ok(compressed instanceof Uint8Array);
    assert.ok(compressed.byteLength > 0);
    const decompressed = await gzipDecompress(compressed);
    const decoded = new TextDecoder().decode(decompressed);
    assert.equal(decoded, rawData);
});

await runTest("Object key sanitization rejects directory traversal attempts", () => {
    assert.equal(sanitizeObjectKey("/archives/test/file.jsonl.gz"), "archives/test/file.jsonl.gz");
    assert.throws(() => sanitizeObjectKey("../etc/passwd"), /Unsafe R2 object key/);
    assert.throws(() => sanitizeObjectKey("foo\\bar"), /Unsafe R2 object key/);
});

await runTest("Turso parameter serialization handles all scalar types correctly", () => {
    assert.deepEqual(toTursoArg(null), { type: "null" });
    assert.deepEqual(toTursoArg(undefined), { type: "null" });
    assert.deepEqual(toTursoArg(true), { type: "integer", value: "1" });
    assert.deepEqual(toTursoArg(false), { type: "integer", value: "0" });
    assert.deepEqual(toTursoArg(42), { type: "integer", value: "42" });
    assert.deepEqual(toTursoArg(3.14159), { type: "float", value: "3.14159" });
    assert.deepEqual(toTursoArg("hello"), { type: "text", value: "hello" });
});

await runTest("Mock connectivity checks handle unconfigured/missing environment gracefully", async () => {
    const mockEnvEmpty = {};
    const r2Health = await checkR2Health(mockEnvEmpty, async () => new Response("Not Configured", { status: 400 }));
    assert.equal(r2Health.configured, false);
    assert.ok(r2Health.missingKeys.length > 0);

    const tursoHealth = await checkTursoHealth(mockEnvEmpty, async () => new Response("Not Configured", { status: 400 }));
    assert.equal(tursoHealth.configured, false);
    assert.ok(tursoHealth.missingKeys.length > 0);
});

await runTest("Simulated non-destructive R2 test write, read-back, checksum verification, and cleanup", async () => {
    const mockConfig = {
        accountId: "mock_account",
        accessKeyId: "mock_key",
        secretAccessKey: "mock_secret",
        bucketName: "futureplus-archive",
        endpoint: "https://mock.r2.cloudflarestorage.com",
        region: "auto"
    };

    const storage = new Map<string, { body: Uint8Array; contentType: string }>();
    const mockFetch = async (url: string, init?: RequestInit) => {
        const parsed = new URL(url);
        const method = init?.method ?? "GET";
        const path = parsed.pathname;

        if (method === "PUT") {
            const bodyBytes = init?.body instanceof Uint8Array ? init.body : new TextEncoder().encode(String(init?.body ?? ""));
            storage.set(path, { body: bodyBytes, contentType: String(init?.headers?.["content-type"] ?? "application/octet-stream") });
            const etag = `"${await sha256Hex(bodyBytes)}"`;
            return new Response(null, { status: 200, headers: { etag, "content-length": String(bodyBytes.byteLength) } });
        }
        if (method === "HEAD") {
            const item = storage.get(path);
            if (!item) return new Response(null, { status: 404 });
            const etag = `"${await sha256Hex(item.body)}"`;
            return new Response(null, { status: 200, headers: { etag, "content-length": String(item.body.byteLength), "content-type": item.contentType } });
        }
        if (method === "GET") {
            const item = storage.get(path);
            if (!item) return new Response(null, { status: 404 });
            const etag = `"${await sha256Hex(item.body)}"`;
            return new Response(item.body, { status: 200, headers: { etag, "content-length": String(item.body.byteLength), "content-type": item.contentType } });
        }
        return new Response("Not Found", { status: 404 });
    };

    const testKey = buildR2ArchiveKey("institutional_ai", "2026-12-16T00:00:00Z", "test-batch-001");
    const testContent = JSON.stringify({ source_table: "institutional_ai_reviews", record_id: "test-rec-1", checksum_sha256: "abc" });

    // 1. Write
    const putRes = await r2PutObject(mockConfig, testKey, testContent, "application/json", mockFetch as any);
    assert.ok(putRes.etag.length > 0);
    assert.equal(putRes.contentLength, new TextEncoder().encode(testContent).byteLength);

    // 2. Read back & verify HEAD
    const headMeta = await r2HeadObject(mockConfig, testKey, mockFetch as any);
    assert.ok(headMeta);
    assert.equal(headMeta.key, testKey);
    assert.equal(headMeta.contentLength, putRes.contentLength);

    // 3. Get & verify content & checksum
    const downloaded = await r2GetObject(mockConfig, testKey, mockFetch as any);
    const downloadedStr = new TextDecoder().decode(downloaded);
    assert.equal(downloadedStr, testContent);

    // 4. Simulate test object deletion / cleanup check
    storage.clear();
    const headAfterDelete = await r2HeadObject(mockConfig, testKey, mockFetch as any);
    assert.equal(headAfterDelete, null);
});

await runTest("Simulated non-destructive Turso test record insertion, read-back, and cleanup", async () => {
    const mockTursoConfig = {
        httpBaseUrl: "https://mock.turso.io",
        authToken: "mock_token"
    };

    const tables = new Map<string, Array<Record<string, unknown>>>();
    tables.set("archived_records", []);
    tables.set("archive_manifests", []);

    const mockFetch = async (url: string, init?: RequestInit) => {
        assert.equal(url, "https://mock.turso.io/v2/pipeline");
        const body = JSON.parse(String(init?.body ?? "{}"));
        const requests = body.requests ?? [];
        const results = [];

        for (const req of requests) {
            if (req.type === "close") {
                results.push({ type: "close" });
                continue;
            }
            if (req.type === "execute") {
                const sql = req.stmt.sql.trim();
                if (sql.startsWith("CREATE TABLE") || sql.startsWith("CREATE INDEX")) {
                    results.push({ type: "ok", response: { result: { cols: [], rows: [] } } });
                } else if (sql.startsWith("INSERT INTO archived_records")) {
                    const args = req.stmt.args ?? [];
                    const sourceTable = args[0]?.value;
                    const recordId = args[1]?.value;
                    const category = args[2]?.value;
                    const batchId = args[4]?.value;
                    const symbol = args[5]?.value;
                    const checksum = args[13]?.value;
                    const json = args[14]?.value;
                    const records = tables.get("archived_records")!;
                    const existingIdx = records.findIndex((r) => r.source_table === sourceTable && r.record_id === recordId);
                    const rowObj = { source_table: sourceTable, record_id: recordId, category, batch_id: batchId, symbol, checksum_sha256: checksum, structured_json: json };
                    if (existingIdx >= 0) records[existingIdx] = rowObj;
                    else records.push(rowObj);
                    results.push({ type: "ok", response: { result: { cols: [], rows: [] } } });
                } else if (sql.startsWith("SELECT record_id, checksum_sha256 FROM archived_records")) {
                    const records = tables.get("archived_records")!;
                    const rows = records.map((r) => [{ type: "text", value: r.record_id }, { type: "text", value: r.checksum_sha256 }]);
                    results.push({ type: "ok", response: { result: { cols: [{ name: "record_id" }, { name: "checksum_sha256" }], rows } } });
                } else {
                    results.push({ type: "ok", response: { result: { cols: [], rows: [] } } });
                }
            }
        }
        return new Response(JSON.stringify({ results }), { status: 200, headers: { "content-type": "application/json" } });
    };

    const testManifest = {
        batchId: "test-batch-turso-1",
        sourceTable: "institutional_ai_reviews",
        category: "institutional_ai",
        archiveDate: "2026/12/16",
        exportedRows: 1,
        sha256Checksum: "deadbeef",
        r2ObjectKey: "archives/institutional_ai/2026/12/16/test_archive.jsonl.gz",
        r2ManifestKey: "manifests/2026/12/16/test_manifest.json",
        minRecordTs: "2026-12-16T00:00:00Z",
        maxRecordTs: "2026-12-16T00:00:00Z",
        createdAt: "2026-12-16T12:00:00Z"
    };

    const testRecord = {
        sourceTable: "institutional_ai_reviews",
        recordId: "rec-turso-test-1",
        category: "institutional_ai",
        schemaVersion: 1,
        batchId: "test-batch-turso-1",
        symbol: "BTCUSDT",
        timeframe: "15m",
        direction: "BULLISH",
        analysisType: "INSTITUTIONAL_AI_REVIEW",
        status: "COMPLETED",
        originalCreatedAt: "2026-12-16T10:00:00Z",
        originalCreatedAtMs: 1700000000000,
        archivedAt: "2026-12-16T12:00:00Z",
        checksumSha256: "abc123sha",
        structuredJson: JSON.stringify({ symbol: "BTCUSDT", bias: "BULLISH" }),
        rawRow: { symbol: "BTCUSDT" }
    };

    // Insert into Turso via pipeline
    await upsertArchivedBatchToTurso({
        config: mockTursoConfig,
        manifest: testManifest,
        records: [testRecord],
        fetchFn: mockFetch as any
    });

    const recordsInTurso = tables.get("archived_records")!;
    assert.equal(recordsInTurso.length, 1);
    assert.equal(recordsInTurso[0].record_id, "rec-turso-test-1");

    // Read back and verify checksum
    const readback = await verifyTursoBatchReadBack({
        config: mockTursoConfig,
        batchId: "test-batch-turso-1",
        expectedCount: 1,
        expectedRecordIds: ["rec-turso-test-1"],
        expectedChecksumsById: new Map([["rec-turso-test-1", "abc123sha"]]),
        fetchFn: mockFetch as any
    });
    assert.equal(readback.verified, true);
    assert.equal(readback.tursoCount, 1);
});

console.log("\n========================================================");
console.log(`TEST RESULTS: ${passed} passed, ${failed} failed`);
console.log("========================================================");

if (failed > 0) {
    process.exit(1);
}
