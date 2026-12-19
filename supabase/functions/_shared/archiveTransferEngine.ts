/**
 * FuturePlus Verified Archive Transfer & Restore Engine (Layer 1 -> Layer 3 R2 -> Layer 2 Turso)
 * Strictly NON-DESTRUCTIVE by default: NEVER deletes or truncates Supabase source rows unless
 * explicit owner-approved cleanup is invoked after R2 + Turso checksum verification.
 */

import {
    buildR2ArchiveKey,
    buildR2BackupKey,
    buildR2ManifestKey,
    gzipCompress,
    gzipDecompress,
    r2GetObject,
    r2HeadObject,
    r2PutObject,
    resolveR2Config,
    sha256Hex,
    type R2Config
} from "./cloudflareR2.ts";
import {
    executeTursoPipeline,
    queryTursoArchive,
    resolveTursoConfig,
    toTursoArg,
    upsertArchivedBatchToTurso,
    verifyTursoBatchReadBack,
    type ArchivedRecordInput,
    type TursoConfig
} from "./tursoArchive.ts";
import { sanitizeLogMessage } from "./logger.ts";

export interface ArchiveTableDescriptor {
    tableName: string;
    category: string;
    pkColumn: string;
    tsColumn: string;
    symbolColumn?: string;
    timeframeColumn?: string;
    directionColumn?: string;
    statusColumn?: string;
    analysisType: string;
    activeStatusExclusions?: string[];
}

export const ARCHIVE_TABLE_REGISTRY: Record<string, ArchiveTableDescriptor> = {
    elliott_wave_analyses: {
        tableName: "elliott_wave_analyses",
        category: "elliott_wave",
        pkColumn: "id",
        tsColumn: "created_at",
        symbolColumn: "symbol",
        timeframeColumn: "timeframe_code",
        directionColumn: "direction",
        statusColumn: "validity_state",
        analysisType: "ELLIOTT_WAVE_SNAPSHOT"
    },
    elliott_wave_events: {
        tableName: "elliott_wave_events",
        category: "elliott_wave",
        pkColumn: "id",
        tsColumn: "created_at",
        symbolColumn: "symbol",
        timeframeColumn: "timeframe_code",
        statusColumn: "event_type",
        analysisType: "ELLIOTT_WAVE_EVENT"
    },
    institutional_ai_reviews: {
        tableName: "institutional_ai_reviews",
        category: "institutional_ai",
        pkColumn: "id",
        tsColumn: "created_at",
        symbolColumn: "symbol",
        directionColumn: "final_decision",
        statusColumn: "ai_display_status",
        analysisType: "INSTITUTIONAL_AI_REVIEW"
    },
    ai_market_analyses: {
        tableName: "ai_market_analyses",
        category: "institutional_ai",
        pkColumn: "analysis_id",
        tsColumn: "created_at",
        symbolColumn: "symbol",
        directionColumn: "primary_direction",
        statusColumn: "selected_scenario",
        analysisType: "AI_CHIEF_TRADER_ANALYSIS"
    },
    ai_forecast_scenarios: {
        tableName: "ai_forecast_scenarios",
        category: "institutional_ai",
        pkColumn: "id",
        tsColumn: "created_at",
        symbolColumn: "symbol",
        directionColumn: "direction",
        statusColumn: "scenario_type",
        analysisType: "AI_FORECAST_SCENARIO"
    },
    ai_entry_setups: {
        tableName: "ai_entry_setups",
        category: "ai_entry_setups",
        pkColumn: "id",
        tsColumn: "created_at",
        symbolColumn: "symbol",
        directionColumn: "direction",
        statusColumn: "setup_status",
        analysisType: "AI_ENTRY_SETUP",
        activeStatusExclusions: ["WATCHING_ZONE", "ZONE_REACHED"]
    },
    ai_confirmation_checks: {
        tableName: "ai_confirmation_checks",
        category: "ai_entry_setups",
        pkColumn: "id",
        tsColumn: "checked_at",
        symbolColumn: "symbol",
        directionColumn: "direction",
        statusColumn: "decision",
        analysisType: "AI_CONFIRMATION_CHECK"
    },
    ai_tool_call_logs: {
        tableName: "ai_tool_call_logs",
        category: "institutional_ai",
        pkColumn: "id",
        tsColumn: "created_at",
        symbolColumn: "symbol",
        statusColumn: "tool_name",
        analysisType: "AI_TOOL_CALL_LOG"
    },
    ai_decision_history: {
        tableName: "ai_decision_history",
        category: "institutional_ai",
        pkColumn: "id",
        tsColumn: "created_at",
        symbolColumn: "symbol",
        statusColumn: "event_type",
        analysisType: "AI_DECISION_HISTORY"
    },
    scanner_batches: {
        tableName: "scanner_batches",
        category: "scanner_telemetry",
        pkColumn: "batch_id",
        tsColumn: "created_at",
        statusColumn: "status",
        analysisType: "SCANNER_BATCH",
        activeStatusExclusions: ["QUEUED", "CLAIMED", "RETRY"]
    },
    scanner_execution_logs: {
        tableName: "scanner_execution_logs",
        category: "scanner_telemetry",
        pkColumn: "log_id",
        tsColumn: "created_at",
        statusColumn: "level",
        analysisType: "SCANNER_EXECUTION_LOG"
    },
    historical_market_data: {
        tableName: "historical_market_data",
        category: "historical_market_data",
        pkColumn: "id",
        tsColumn: "created_at",
        symbolColumn: "symbol",
        timeframeColumn: "timeframe",
        analysisType: "HISTORICAL_OHLCV_CHUNK"
    },
    historical_pattern_features: {
        tableName: "historical_pattern_features",
        category: "historical_analytics",
        pkColumn: "id",
        tsColumn: "created_at",
        symbolColumn: "symbol",
        timeframeColumn: "timeframe",
        directionColumn: "directional_bias",
        statusColumn: "regime",
        analysisType: "HISTORICAL_PATTERN_FEATURE"
    },
    historical_market_structure: {
        tableName: "historical_market_structure",
        category: "historical_analytics",
        pkColumn: "id",
        tsColumn: "created_at",
        symbolColumn: "symbol",
        timeframeColumn: "timeframe",
        statusColumn: "structure_type",
        analysisType: "HISTORICAL_MARKET_STRUCTURE"
    },
    historical_pattern_matches: {
        tableName: "historical_pattern_matches",
        category: "historical_analytics",
        pkColumn: "id",
        tsColumn: "created_at",
        symbolColumn: "symbol",
        timeframeColumn: "timeframe",
        statusColumn: "evidence_reliability",
        analysisType: "HISTORICAL_PATTERN_MATCH"
    },
    historical_validation_results: {
        tableName: "historical_validation_results",
        category: "historical_analytics",
        pkColumn: "id",
        tsColumn: "created_at",
        symbolColumn: "symbol",
        timeframeColumn: "timeframe",
        statusColumn: "validation_type",
        analysisType: "HISTORICAL_VALIDATION_RESULT"
    }
};

export interface ArchiveTransferResult {
    success: boolean;
    batchId: string | null;
    sourceTable: string;
    exportedRows: number;
    linkedChildRows: number;
    r2VerifiedRows: number;
    tursoVerifiedRows: number;
    sha256Checksum: string | null;
    r2ObjectKey: string | null;
    r2ManifestKey: string | null;
    backupObjectKey: string | null;
    status: string;
    deletedFromSupabase: boolean;
    message: string;
}

export async function canonicalizeRowForChecksum(row: Record<string, unknown>): Promise<string> {
    const sortKeys = (v: unknown): unknown => {
        if (Array.isArray(v)) return v.map(sortKeys);
        if (v && typeof v === "object") {
            const obj = v as Record<string, unknown>;
            const out: Record<string, unknown> = {};
            for (const k of Object.keys(obj).sort()) {
                out[k] = sortKeys(obj[k]);
            }
            return out;
        }
        return v;
    };
    return JSON.stringify(sortKeys(row));
}

export async function buildTursoRecordsFromRows(params: {
    descriptor: ArchiveTableDescriptor;
    rows: Array<Record<string, unknown>>;
    batchId: string;
    archivedAtIso: string;
}): Promise<{
    records: ArchivedRecordInput[];
    jsonl: string;
    batchSha256: string;
    minTs: string | null;
    maxTs: string | null;
    minPk: string | null;
    maxPk: string | null;
}> {
    const { descriptor, rows, batchId, archivedAtIso } = params;
    const sortedRows = [...rows].sort((a, b) => {
        const tsA = String(a[descriptor.tsColumn] ?? "");
        const tsB = String(b[descriptor.tsColumn] ?? "");
        if (tsA !== tsB) return tsA < tsB ? -1 : 1;
        const pkA = String(a[descriptor.pkColumn] ?? "");
        const pkB = String(b[descriptor.pkColumn] ?? "");
        return pkA < pkB ? -1 : pkA > pkB ? 1 : 0;
    });

    const records: ArchivedRecordInput[] = [];
    const jsonlLines: string[] = [];

    for (const row of sortedRows) {
        const recordId = String(row[descriptor.pkColumn] ?? "");
        if (!recordId) continue;
        const canonical = await canonicalizeRowForChecksum(row);
        const rowChecksum = await sha256Hex(canonical);
        const origTsRaw = row[descriptor.tsColumn] ? String(row[descriptor.tsColumn]) : archivedAtIso;
        const parsedMs = Date.parse(origTsRaw);
        const origMs = Number.isFinite(parsedMs) ? parsedMs : 0;

        jsonlLines.push(JSON.stringify({
            source_table: descriptor.tableName,
            record_id: recordId,
            checksum_sha256: rowChecksum,
            row
        }));

        records.push({
            sourceTable: descriptor.tableName,
            recordId,
            category: descriptor.category,
            schemaVersion: 1,
            batchId,
            symbol: descriptor.symbolColumn && row[descriptor.symbolColumn] != null
                ? String(row[descriptor.symbolColumn]).toUpperCase()
                : null,
            timeframe: descriptor.timeframeColumn && row[descriptor.timeframeColumn] != null
                ? String(row[descriptor.timeframeColumn]).toLowerCase()
                : null,
            direction: descriptor.directionColumn && row[descriptor.directionColumn] != null
                ? String(row[descriptor.directionColumn])
                : null,
            analysisType: descriptor.analysisType,
            status: descriptor.statusColumn && row[descriptor.statusColumn] != null
                ? String(row[descriptor.statusColumn])
                : null,
            originalCreatedAt: origTsRaw,
            originalCreatedAtMs: origMs,
            archivedAt: archivedAtIso,
            checksumSha256: rowChecksum,
            structuredJson: JSON.stringify(row),
            rawRow: row
        });
    }

    const jsonl = jsonlLines.join("\n") + (jsonlLines.length > 0 ? "\n" : "");
    const batchSha256 = await sha256Hex(jsonl);
    const minTs = records.length > 0 ? records[0].originalCreatedAt : null;
    const maxTs = records.length > 0 ? records[records.length - 1].originalCreatedAt : null;
    const minPk = records.length > 0 ? records[0].recordId : null;
    const maxPk = records.length > 0 ? records[records.length - 1].recordId : null;

    return { records, jsonl, batchSha256, minTs, maxTs, minPk, maxPk };
}

async function filterDependencySafeRows(
    supabase: any,
    descriptor: ArchiveTableDescriptor,
    candidateRows: Array<Record<string, unknown>>
): Promise<{
    safeRows: Array<Record<string, unknown>>;
    linkedChildRows: Array<Record<string, unknown>>;
}> {
    if (candidateRows.length === 0) {
        return { safeRows: [], linkedChildRows: [] };
    }

    // 1. Exclude already watermarked rows for strict idempotency
    const candidatePks = candidateRows.map((r) => String(r[descriptor.pkColumn] ?? "")).filter(Boolean);
    const alreadyArchived = new Set<string>();
    for (let i = 0; i < candidatePks.length; i += 200) {
        const chunk = candidatePks.slice(i, i + 200);
        const { data: wmRows } = await supabase
            .from("archive_record_watermarks")
            .select("record_pk")
            .eq("source_table", descriptor.tableName)
            .in("record_pk", chunk);
        for (const w of wmRows ?? []) {
            if (w?.record_pk) alreadyArchived.add(String(w.record_pk));
        }
    }

    let filtered = candidateRows.filter((r) => !alreadyArchived.has(String(r[descriptor.pkColumn] ?? "")));
    if (filtered.length === 0) {
        return { safeRows: [], linkedChildRows: [] };
    }

    // 2. Active state exclusions on same table
    if (descriptor.activeStatusExclusions && descriptor.activeStatusExclusions.length > 0 && descriptor.statusColumn) {
        const excluded = new Set(descriptor.activeStatusExclusions);
        filtered = filtered.filter((r) => !excluded.has(String(r[descriptor.statusColumn!] ?? "")));
    }

    // 3. Cross-table dependency checks
    let linkedChildRows: Array<Record<string, unknown>> = [];

    if (descriptor.tableName === "ai_entry_setups") {
        // Parent setups must carry linked child ai_confirmation_checks together
        const setupIds = filtered.map((r) => String(r.id ?? "")).filter(Boolean);
        for (let i = 0; i < setupIds.length; i += 100) {
            const { data: checks } = await supabase
                .from("ai_confirmation_checks")
                .select("*")
                .in("setup_id", setupIds.slice(i, i + 100));
            if (Array.isArray(checks)) linkedChildRows.push(...checks);
        }
    } else if (descriptor.tableName === "ai_confirmation_checks") {
        // Never archive confirmation checks whose parent ai_entry_setup is still WATCHING_ZONE or ZONE_REACHED
        const setupIds = [...new Set(filtered.map((r) => String(r.setup_id ?? "")).filter(Boolean))];
        const activeSetupIds = new Set<string>();
        for (let i = 0; i < setupIds.length; i += 100) {
            const { data: parents } = await supabase
                .from("ai_entry_setups")
                .select("id, setup_status")
                .in("id", setupIds.slice(i, i + 100))
                .in("setup_status", ["WATCHING_ZONE", "ZONE_REACHED"]);
            for (const p of parents ?? []) {
                if (p?.id) activeSetupIds.add(String(p.id));
            }
        }
        filtered = filtered.filter((r) => !activeSetupIds.has(String(r.setup_id ?? "")));
    } else if (descriptor.tableName === "ai_forecast_scenarios") {
        const forecastIds = [...new Set(filtered.map((r) => String(r.forecast_id ?? "")).filter(Boolean))];
        const activeForecastIds = new Set<string>();
        for (let i = 0; i < forecastIds.length; i += 100) {
            const { data: activeSetups } = await supabase
                .from("ai_entry_setups")
                .select("forecast_id")
                .in("forecast_id", forecastIds.slice(i, i + 100))
                .in("setup_status", ["WATCHING_ZONE", "ZONE_REACHED"]);
            for (const s of activeSetups ?? []) {
                if (s?.forecast_id) activeForecastIds.add(String(s.forecast_id));
            }
        }
        filtered = filtered.filter((r) => !activeForecastIds.has(String(r.forecast_id ?? "")));
    } else if (descriptor.tableName === "scanner_batches") {
        // Exclude batches belonging to non-terminal PROCESSING cycles
        const cycleIds = [...new Set(filtered.map((r) => String(r.cycle_id ?? "")).filter(Boolean))];
        const activeCycles = new Set<string>();
        for (let i = 0; i < cycleIds.length; i += 100) {
            const { data: cycles } = await supabase
                .from("scanner_cycles")
                .select("cycle_id, status")
                .in("cycle_id", cycleIds.slice(i, i + 100))
                .eq("status", "PROCESSING");
            for (const c of cycles ?? []) {
                if (c?.cycle_id) activeCycles.add(String(c.cycle_id));
            }
        }
        filtered = filtered.filter((r) => !activeCycles.has(String(r.cycle_id ?? "")));
    }

    return { safeRows: filtered, linkedChildRows };
}

export async function runVerifiedArchiveBatch(params: {
    supabase: any;
    sourceTable: string;
    retentionDaysOverride?: number;
    batchSizeOverride?: number;
    includeBackupCopy?: boolean;
    workerId?: string;
    r2Config?: R2Config;
    tursoConfig?: TursoConfig;
    fetchFn?: typeof fetch;
}): Promise<ArchiveTransferResult> {
    const descriptor = ARCHIVE_TABLE_REGISTRY[params.sourceTable];
    if (!descriptor) {
        throw new Error(`Unsupported archive sourceTable: ${params.sourceTable}`);
    }

    const r2Config = params.r2Config ?? resolveR2Config();
    const tursoConfig = params.tursoConfig ?? resolveTursoConfig();
    const fetchFn = params.fetchFn ?? fetch;
    const workerId = params.workerId ?? `archive_worker_${crypto.randomUUID().slice(0, 8)}`;
    const lockKey = `archive:${descriptor.tableName}`;

    const { data: lockAcquired, error: lockErr } = await params.supabase.rpc("acquire_archive_lock", {
        p_lock_key: lockKey,
        p_owner: workerId,
        p_lease_seconds: 240
    });
    if (lockErr || !lockAcquired) {
        return {
            success: false,
            batchId: null,
            sourceTable: descriptor.tableName,
            exportedRows: 0,
            linkedChildRows: 0,
            r2VerifiedRows: 0,
            tursoVerifiedRows: 0,
            sha256Checksum: null,
            r2ObjectKey: null,
            r2ManifestKey: null,
            backupObjectKey: null,
            status: "LOCKED",
            deletedFromSupabase: false,
            message: lockErr ? `Archive lock error: ${lockErr.message}` : "Another archive worker already holds the table lock"
        };
    }

    let createdBatchId: string | null = null;
    try {
        const { data: policyRow } = await params.supabase
            .from("archive_retention_policies")
            .select("retention_days, batch_size, is_enabled")
            .eq("source_table", descriptor.tableName)
            .maybeSingle();

        if (policyRow && policyRow.is_enabled === false) {
            return {
                success: true,
                batchId: null,
                sourceTable: descriptor.tableName,
                exportedRows: 0,
                linkedChildRows: 0,
                r2VerifiedRows: 0,
                tursoVerifiedRows: 0,
                sha256Checksum: null,
                r2ObjectKey: null,
                r2ManifestKey: null,
                backupObjectKey: null,
                status: "DISABLED",
                deletedFromSupabase: false,
                message: `Retention policy for ${descriptor.tableName} is disabled.`
            };
        }

        const retentionDays = Math.max(1, Number(params.retentionDaysOverride ?? policyRow?.retention_days ?? 14));
        const batchSize = Math.max(50, Math.min(2000, Number(params.batchSizeOverride ?? policyRow?.batch_size ?? 500)));
        const nowMs = Date.now();
        const nowIso = new Date(nowMs).toISOString();
        const cutoffIso = new Date(nowMs - retentionDays * 86_400_000).toISOString();

        let query = params.supabase
            .from(descriptor.tableName)
            .select("*")
            .lt(descriptor.tsColumn, cutoffIso)
            .order(descriptor.tsColumn, { ascending: true })
            .limit(batchSize);

        if (descriptor.activeStatusExclusions && descriptor.activeStatusExclusions.length > 0 && descriptor.statusColumn) {
            for (const ex of descriptor.activeStatusExclusions) {
                query = query.neq(descriptor.statusColumn, ex);
            }
        }

        const { data: rawRows, error: fetchErr } = await query;
        if (fetchErr) {
            throw new Error(`Failed querying archive candidates from ${descriptor.tableName}: ${fetchErr.message}`);
        }

        const { safeRows, linkedChildRows } = await filterDependencySafeRows(
            params.supabase,
            descriptor,
            Array.isArray(rawRows) ? rawRows : []
        );

        if (safeRows.length === 0) {
            return {
                success: true,
                batchId: null,
                sourceTable: descriptor.tableName,
                exportedRows: 0,
                linkedChildRows: 0,
                r2VerifiedRows: 0,
                tursoVerifiedRows: 0,
                sha256Checksum: null,
                r2ObjectKey: null,
                r2ManifestKey: null,
                backupObjectKey: null,
                status: "NO_CANDIDATES",
                deletedFromSupabase: false,
                message: `No eligible unarchived records older than ${retentionDays}d in ${descriptor.tableName}.`
            };
        }

        const batchId = crypto.randomUUID();
        createdBatchId = batchId;
        const archiveDate = nowIso.slice(0, 10).replace(/-/g, "/");

        const primaryBuilt = await buildTursoRecordsFromRows({
            descriptor,
            rows: safeRows,
            batchId,
            archivedAtIso: nowIso
        });

        let allRecords = primaryBuilt.records;
        let combinedJsonl = primaryBuilt.jsonl;

        if (descriptor.tableName === "ai_entry_setups" && linkedChildRows.length > 0) {
            const childBuilt = await buildTursoRecordsFromRows({
                descriptor: ARCHIVE_TABLE_REGISTRY.ai_confirmation_checks,
                rows: linkedChildRows,
                batchId,
                archivedAtIso: nowIso
            });
            allRecords = [...primaryBuilt.records, ...childBuilt.records];
            combinedJsonl = primaryBuilt.jsonl + childBuilt.jsonl;
        }

        const batchChecksum = await sha256Hex(combinedJsonl);
        const compressedBytes = await gzipCompress(combinedJsonl);

        const r2ObjectKey = buildR2ArchiveKey(descriptor.category, nowIso, batchId);
        const r2ManifestKey = buildR2ManifestKey(nowIso, batchId);
        const backupObjectKey = params.includeBackupCopy
            ? buildR2BackupKey(descriptor.tableName, nowIso, batchId)
            : null;

        // Record batch start in Supabase metadata table
        const { error: batchInsErr } = await params.supabase.from("archive_batches").insert({
            batch_id: batchId,
            source_table: descriptor.tableName,
            category: descriptor.category,
            archive_date: archiveDate,
            status: "EXPORTING",
            min_record_ts: primaryBuilt.minTs,
            max_record_ts: primaryBuilt.maxTs,
            min_cursor_id: primaryBuilt.minPk,
            max_cursor_id: primaryBuilt.maxPk,
            exported_rows: allRecords.length,
            sha256_checksum: batchChecksum,
            r2_object_key: r2ObjectKey,
            r2_manifest_key: r2ManifestKey,
            backup_object_key: backupObjectKey,
            cleanup_approved: false,
            worker_lock_id: workerId,
            started_at: nowIso,
            updated_at: nowIso
        });
        if (batchInsErr) {
            throw new Error(`Failed inserting archive_batches row: ${batchInsErr.message}`);
        }

        // Upload compressed JSONL archive + manifest (+ optional backup snapshot) to private R2
        const putRes = await r2PutObject(r2Config, r2ObjectKey, compressedBytes, "application/gzip", fetchFn);
        if (backupObjectKey) {
            await r2PutObject(r2Config, backupObjectKey, compressedBytes, "application/gzip", fetchFn);
        }

        const manifestDoc = {
            batchId,
            sourceTable: descriptor.tableName,
            category: descriptor.category,
            schemaVersion: 1,
            archiveDate,
            exportedRows: allRecords.length,
            primaryRows: primaryBuilt.records.length,
            linkedChildRows: linkedChildRows.length,
            sha256Checksum: batchChecksum,
            r2ObjectKey,
            backupObjectKey,
            minRecordTs: primaryBuilt.minTs,
            maxRecordTs: primaryBuilt.maxTs,
            createdAt: nowIso
        };
        await r2PutObject(
            r2Config,
            r2ManifestKey,
            JSON.stringify(manifestDoc, null, 2),
            "application/json",
            fetchFn
        );

        await params.supabase.from("archive_batches").update({
            status: "R2_UPLOADED",
            r2_etag: putRes.etag,
            r2_byte_size: putRes.contentLength,
            updated_at: new Date().toISOString()
        }).eq("batch_id", batchId);

        // Verify R2 object integrity (HEAD + GET + Gunzip + SHA-256 checksum + row count)
        const headMeta = await r2HeadObject(r2Config, r2ObjectKey, fetchFn);
        if (!headMeta || headMeta.contentLength !== compressedBytes.byteLength) {
            throw new Error(`R2 HEAD size verification mismatch for ${r2ObjectKey}`);
        }
        const downloadedGz = await r2GetObject(r2Config, r2ObjectKey, fetchFn);
        const decompressedText = new TextDecoder().decode(await gzipDecompress(downloadedGz));
        const verifiedR2Sha = await sha256Hex(decompressedText);
        if (verifiedR2Sha !== batchChecksum) {
            throw new Error(`R2 checksum mismatch: expected ${batchChecksum}, got ${verifiedR2Sha}`);
        }
        const verifiedLines = decompressedText.split("\n").filter((l) => l.trim().length > 0);
        if (verifiedLines.length !== allRecords.length) {
            throw new Error(`R2 line count mismatch: expected ${allRecords.length}, got ${verifiedLines.length}`);
        }

        await params.supabase.from("archive_batches").update({
            status: "R2_VERIFIED",
            r2_verified_rows: verifiedLines.length,
            updated_at: new Date().toISOString()
        }).eq("batch_id", batchId);

        // Import into Turso idempotently & verify read-back
        await upsertArchivedBatchToTurso({
            config: tursoConfig,
            manifest: {
                batchId,
                sourceTable: descriptor.tableName,
                category: descriptor.category,
                archiveDate,
                exportedRows: allRecords.length,
                sha256Checksum: batchChecksum,
                r2ObjectKey,
                r2ManifestKey,
                minRecordTs: primaryBuilt.minTs,
                maxRecordTs: primaryBuilt.maxTs,
                createdAt: nowIso
            },
            records: allRecords,
            fetchFn
        });

        await params.supabase.from("archive_batches").update({
            status: "TURSO_IMPORTED",
            updated_at: new Date().toISOString()
        }).eq("batch_id", batchId);

        const expectedChecksums = new Map<string, string>(
            allRecords.map((r) => [r.recordId, r.checksumSha256])
        );
        const tursoReadback = await verifyTursoBatchReadBack({
            config: tursoConfig,
            batchId,
            expectedCount: allRecords.length,
            expectedRecordIds: allRecords.map((r) => r.recordId),
            expectedChecksumsById: expectedChecksums,
            fetchFn
        });

        if (!tursoReadback.verified) {
            throw new Error(
                `Turso verification failed: count=${tursoReadback.tursoCount}/${allRecords.length}, ` +
                `missing=${tursoReadback.missingIds.length}, checksumMismatches=${tursoReadback.checksumMismatches}`
            );
        }

        // Record non-destructive archive watermarks in batches
        const watermarkRows = allRecords.map((r) => ({
            source_table: r.sourceTable,
            record_pk: r.recordId,
            batch_id: batchId,
            record_ts: r.originalCreatedAt,
            archived_at: nowIso
        }));
        for (let i = 0; i < watermarkRows.length; i += 200) {
            const { error: wmErr } = await params.supabase
                .from("archive_record_watermarks")
                .upsert(watermarkRows.slice(i, i + 200), { onConflict: "source_table,record_pk" });
            if (wmErr) {
                throw new Error(`Watermark upsert failed: ${wmErr.message}`);
            }
        }

        const completedIso = new Date().toISOString();
        await params.supabase.from("archive_batches").update({
            status: "VERIFIED",
            turso_verified_rows: tursoReadback.tursoCount,
            completed_at: completedIso,
            updated_at: completedIso
        }).eq("batch_id", batchId);

        return {
            success: true,
            batchId,
            sourceTable: descriptor.tableName,
            exportedRows: primaryBuilt.records.length,
            linkedChildRows: linkedChildRows.length,
            r2VerifiedRows: verifiedLines.length,
            tursoVerifiedRows: tursoReadback.tursoCount,
            sha256Checksum: batchChecksum,
            r2ObjectKey,
            r2ManifestKey,
            backupObjectKey,
            status: "VERIFIED",
            deletedFromSupabase: false,
            message: `Verified non-destructive archive batch ${batchId}: ${allRecords.length} records verified in R2 and Turso; Supabase rows retained pending cleanup approval.`
        };
    } catch (err: any) {
        const msg = sanitizeLogMessage(err);
        if (createdBatchId) {
            await params.supabase.from("archive_batches").update({
                status: "FAILED",
                error_message: msg,
                completed_at: new Date().toISOString(),
                updated_at: new Date().toISOString()
            }).eq("batch_id", createdBatchId);
        }
        return {
            success: false,
            batchId: createdBatchId,
            sourceTable: descriptor.tableName,
            exportedRows: 0,
            linkedChildRows: 0,
            r2VerifiedRows: 0,
            tursoVerifiedRows: 0,
            sha256Checksum: null,
            r2ObjectKey: null,
            r2ManifestKey: null,
            backupObjectKey: null,
            status: "FAILED",
            deletedFromSupabase: false,
            message: msg
        };
    } finally {
        await params.supabase.rpc("release_archive_lock", {
            p_lock_key: lockKey,
            p_owner: workerId
        });
    }
}

export async function restoreArchiveRecordsFromCloud(params: {
    supabase: any;
    batchId?: string;
    r2ObjectKey?: string;
    sourceTable?: string;
    recordIds?: string[];
    r2Config?: R2Config;
    tursoConfig?: TursoConfig;
    fetchFn?: typeof fetch;
}): Promise<{
    success: boolean;
    source: "TURSO" | "R2_BACKUP";
    restoredRows: number;
    skippedExistingRows: number;
    message: string;
}> {
    const fetchFn = params.fetchFn ?? fetch;

    // Path A: Restore from R2 compressed archive file if batchId/r2ObjectKey provided
    if (params.r2ObjectKey || params.batchId) {
        let objectKey = params.r2ObjectKey ?? "";
        let expectedSha: string | null = null;
        if (!objectKey && params.batchId) {
            const { data: batchRow } = await params.supabase
                .from("archive_batches")
                .select("r2_object_key, sha256_checksum")
                .eq("batch_id", params.batchId)
                .maybeSingle();
            if (!batchRow?.r2_object_key) {
                throw new Error(`Archive batch ${params.batchId} not found or missing r2_object_key`);
            }
            objectKey = String(batchRow.r2_object_key);
            expectedSha = batchRow.sha256_checksum ? String(batchRow.sha256_checksum) : null;
        }

        const r2Config = params.r2Config ?? resolveR2Config();
        const gz = await r2GetObject(r2Config, objectKey, fetchFn);
        const text = new TextDecoder().decode(await gzipDecompress(gz));
        const actualSha = await sha256Hex(text);
        if (expectedSha && actualSha !== expectedSha) {
            throw new Error(`R2 restore checksum verification failed: expected ${expectedSha}, got ${actualSha}`);
        }

        const rowsByTable = new Map<string, Array<Record<string, unknown>>>();
        for (const line of text.split("\n")) {
            if (!line.trim()) continue;
            const parsed = JSON.parse(line);
            const tbl = String(parsed.source_table ?? "");
            const recId = String(parsed.record_id ?? "");
            if (!ARCHIVE_TABLE_REGISTRY[tbl] || !parsed.row) continue;
            if (params.recordIds && params.recordIds.length > 0 && !params.recordIds.includes(recId)) {
                continue;
            }
            if (!rowsByTable.has(tbl)) rowsByTable.set(tbl, []);
            rowsByTable.get(tbl)!.push(parsed.row);
        }

        let restoredRows = 0;
        for (const [tbl, rows] of rowsByTable.entries()) {
            const descriptor = ARCHIVE_TABLE_REGISTRY[tbl];
            for (let i = 0; i < rows.length; i += 100) {
                const { error } = await params.supabase
                    .from(tbl)
                    .upsert(rows.slice(i, i + 100), { onConflict: descriptor.pkColumn, ignoreDuplicates: true });
                if (error) {
                    throw new Error(`Restore upsert into ${tbl} failed: ${error.message}`);
                }
                restoredRows += Math.min(100, rows.length - i);
            }
        }

        return {
            success: true,
            source: "R2_BACKUP",
            restoredRows,
            skippedExistingRows: 0,
            message: `Verified R2 checksum ${actualSha.slice(0, 12)}... and idempotently restored ${restoredRows} row(s).`
        };
    }

    // Path B: Selective restore from Turso archived_records
    const tursoConfig = params.tursoConfig ?? resolveTursoConfig();
    if (!params.sourceTable || !ARCHIVE_TABLE_REGISTRY[params.sourceTable]) {
        throw new Error("Provide either batchId, r2ObjectKey, or valid sourceTable for restore");
    }
    const descriptor = ARCHIVE_TABLE_REGISTRY[params.sourceTable];
    const queryRes = await queryTursoArchive({
        config: tursoConfig,
        filter: {
            sourceTable: descriptor.tableName,
            limit: 100,
            page: 1
        },
        fetchFn
    });

    const targetIds = params.recordIds?.length ? new Set(params.recordIds) : null;
    const rowsToRestore = queryRes.items
        .filter((item) => !targetIds || targetIds.has(String(item.recordId)))
        .map((item) => item.payload as Record<string, unknown>)
        .filter((r) => Boolean(r && typeof r === "object"));

    let restoredRows = 0;
    for (let i = 0; i < rowsToRestore.length; i += 100) {
        const chunk = rowsToRestore.slice(i, i + 100);
        const { error } = await params.supabase
            .from(descriptor.tableName)
            .upsert(chunk, { onConflict: descriptor.pkColumn, ignoreDuplicates: true });
        if (error) {
            throw new Error(`Turso->Supabase restore failed for ${descriptor.tableName}: ${error.message}`);
        }
        restoredRows += chunk.length;
    }

    return {
        success: true,
        source: "TURSO",
        restoredRows,
        skippedExistingRows: 0,
        message: `Idempotently restored ${restoredRows} record(s) from Turso into ${descriptor.tableName}.`
    };
}
