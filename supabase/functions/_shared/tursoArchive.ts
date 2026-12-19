/**
 * Turso (libSQL / SQLite) Historical Archive Client
 * Uses Turso Hrana v2 HTTP Pipeline API (`POST /v2/pipeline`) with strict parameterized SQL bindings.
 * Compatible with Deno Edge Functions & Node 22 without native binary bindings.
 */

export interface TursoConfig {
    httpBaseUrl: string;
    authToken: string;
}

export interface TursoArg {
    type: "null" | "text" | "integer" | "float";
    value?: string | null;
}

export interface TursoStatement {
    sql: string;
    args?: TursoArg[];
}

export interface ArchivedRecordInput {
    sourceTable: string;
    recordId: string;
    category: string;
    schemaVersion?: number;
    batchId: string;
    symbol?: string | null;
    timeframe?: string | null;
    direction?: string | null;
    analysisType?: string | null;
    status?: string | null;
    originalCreatedAt: string;
    originalCreatedAtMs: number;
    archivedAt: string;
    checksumSha256: string;
    structuredJson: string;
    rawRow: Record<string, unknown>;
}

export interface ArchiveQueryFilter {
    symbol?: string;
    timeframe?: string;
    category?: string;
    analysisType?: string;
    sourceTable?: string;
    startDateIso?: string;
    endDateIso?: string;
    page?: number;
    limit?: number;
}

export const REQUIRED_TURSO_ENV_KEYS = [
    "TURSO_DATABASE_URL",
    "TURSO_AUTH_TOKEN"
] as const;

function readEnv(key: string, envOverride?: Record<string, string | undefined>): string {
    if (envOverride && key in envOverride) {
        return (envOverride[key] ?? "").trim();
    }
    try {
        const denoVal = (globalThis as any).Deno?.env?.get?.(key);
        if (typeof denoVal === "string") return denoVal.trim();
    } catch {
        // Ignore
    }
    try {
        const procVal = (globalThis as any).process?.env?.[key];
        if (typeof procVal === "string") return procVal.trim();
    } catch {
        // Ignore
    }
    return "";
}

export function getMissingTursoEnvKeys(envOverride?: Record<string, string | undefined>): string[] {
    const missing: string[] = [];
    for (const k of REQUIRED_TURSO_ENV_KEYS) {
        if (!readEnv(k, envOverride)) missing.push(k);
    }
    return missing;
}

export function normalizeTursoHttpUrl(rawUrl: string): string {
    const clean = rawUrl.trim().replace(/\/+$/, "");
    if (clean.startsWith("libsql://")) {
        return `https://${clean.slice("libsql://".length)}`;
    }
    if (clean.startsWith("https://")) {
        return clean;
    }
    throw new Error("TURSO_DATABASE_URL must start with libsql:// or https://");
}

export function resolveTursoConfig(envOverride?: Record<string, string | undefined>): TursoConfig {
    const missing = getMissingTursoEnvKeys(envOverride);
    if (missing.length > 0) {
        throw new Error(`Missing required Turso secrets: ${missing.join(", ")}`);
    }
    const rawUrl = readEnv("TURSO_DATABASE_URL", envOverride);
    const authToken = readEnv("TURSO_AUTH_TOKEN", envOverride);
    return {
        httpBaseUrl: normalizeTursoHttpUrl(rawUrl),
        authToken
    };
}

export function toTursoArg(value: string | number | boolean | null | undefined): TursoArg {
    if (value === null || value === undefined) return { type: "null" };
    if (typeof value === "boolean") return { type: "integer", value: value ? "1" : "0" };
    if (typeof value === "number") {
        if (!Number.isFinite(value)) return { type: "null" };
        if (Number.isInteger(value)) return { type: "integer", value: String(value) };
        return { type: "float", value: String(value) };
    }
    return { type: "text", value: String(value) };
}

export async function executeTursoPipeline(
    config: TursoConfig,
    statements: TursoStatement[],
    fetchFn: typeof fetch = fetch
): Promise<Array<{ cols: string[]; rows: Array<Record<string, unknown>> }>> {
    if (statements.length === 0) return [];
    const requests = [
        ...statements.map((stmt) => ({
            type: "execute",
            stmt: {
                sql: stmt.sql,
                ...(stmt.args && stmt.args.length > 0 ? { args: stmt.args } : {})
            }
        })),
        { type: "close" }
    ];

    const res = await fetchFn(`${config.httpBaseUrl}/v2/pipeline`, {
        method: "POST",
        headers: {
            "Authorization": `Bearer ${config.authToken}`,
            "Content-Type": "application/json"
        },
        body: JSON.stringify({ requests }),
        signal: AbortSignal.timeout(15_000)
    });

    if (!res.ok) {
        const text = await res.text().catch(() => "");
        throw new Error(`Turso HTTP pipeline failed: HTTP ${res.status} ${text.slice(0, 200)}`);
    }

    const payload = await res.json();
    const results = Array.isArray(payload?.results) ? payload.results : [];
    const out: Array<{ cols: string[]; rows: Array<Record<string, unknown>> }> = [];

    for (let i = 0; i < statements.length; i++) {
        const r = results[i];
        if (!r || r.type === "error") {
            const msg = r?.error?.message ?? "Unknown Turso statement error";
            throw new Error(`Turso SQL error on statement ${i}: ${msg}`);
        }
        const execResult = r.response?.result;
        const cols = Array.isArray(execResult?.cols)
            ? execResult.cols.map((c: any) => String(c.name ?? ""))
            : [];
        const rawRows = Array.isArray(execResult?.rows) ? execResult.rows : [];
        const mappedRows = rawRows.map((rowVals: any[]) => {
            const obj: Record<string, unknown> = {};
            for (let cIdx = 0; cIdx < cols.length; cIdx++) {
                const cell = rowVals?.[cIdx];
                if (!cell || cell.type === "null") {
                    obj[cols[cIdx]] = null;
                } else if (cell.type === "integer") {
                    obj[cols[cIdx]] = Number(cell.value);
                } else if (cell.type === "float") {
                    obj[cols[cIdx]] = Number(cell.value);
                } else {
                    obj[cols[cIdx]] = cell.value ?? null;
                }
            }
            return obj;
        });
        out.push({ cols, rows: mappedRows });
    }

    return out;
}

const TURSO_DDL_STATEMENTS: string[] = [
    `CREATE TABLE IF NOT EXISTS archive_manifests (
        batch_id TEXT PRIMARY KEY,
        source_table TEXT NOT NULL,
        category TEXT NOT NULL,
        archive_date TEXT NOT NULL,
        schema_version INTEGER NOT NULL DEFAULT 1,
        exported_rows INTEGER NOT NULL,
        sha256_checksum TEXT NOT NULL,
        r2_object_key TEXT NOT NULL,
        r2_manifest_key TEXT,
        min_record_ts TEXT,
        max_record_ts TEXT,
        status TEXT NOT NULL DEFAULT 'VERIFIED',
        created_at TEXT NOT NULL
    )`,
    `CREATE TABLE IF NOT EXISTS archived_records (
        source_table TEXT NOT NULL,
        record_id TEXT NOT NULL,
        category TEXT NOT NULL,
        schema_version INTEGER NOT NULL DEFAULT 1,
        batch_id TEXT NOT NULL,
        symbol TEXT,
        timeframe TEXT,
        direction TEXT,
        analysis_type TEXT,
        status TEXT,
        original_created_at TEXT NOT NULL,
        original_created_at_ms INTEGER NOT NULL DEFAULT 0,
        archived_at TEXT NOT NULL,
        checksum_sha256 TEXT NOT NULL,
        structured_json TEXT NOT NULL,
        PRIMARY KEY (source_table, record_id)
    )`,
    `CREATE INDEX IF NOT EXISTS idx_archived_records_symbol_time
        ON archived_records (symbol, original_created_at_ms DESC, source_table)`,
    `CREATE INDEX IF NOT EXISTS idx_archived_records_category_time
        ON archived_records (category, timeframe, original_created_at_ms DESC)`,
    `CREATE INDEX IF NOT EXISTS idx_archived_records_batch
        ON archived_records (batch_id)`,
    `CREATE TABLE IF NOT EXISTS archived_elliott_wave_analyses (
        record_id TEXT PRIMARY KEY,
        batch_id TEXT NOT NULL,
        symbol TEXT NOT NULL,
        timeframe TEXT NOT NULL,
        closed_candle_time_ms INTEGER NOT NULL,
        direction TEXT,
        pattern_type TEXT,
        current_wave TEXT,
        wave_quality_score INTEGER,
        mtf_alignment TEXT,
        reversal_state TEXT,
        original_created_at TEXT NOT NULL,
        archived_at TEXT NOT NULL,
        checksum_sha256 TEXT NOT NULL,
        structured_json TEXT NOT NULL
    )`,
    `CREATE INDEX IF NOT EXISTS idx_archived_ew_symbol_tf_time
        ON archived_elliott_wave_analyses (symbol, timeframe, closed_candle_time_ms DESC)`,
    `CREATE TABLE IF NOT EXISTS archived_institutional_ai_reviews (
        record_id TEXT PRIMARY KEY,
        batch_id TEXT NOT NULL,
        symbol TEXT NOT NULL,
        timeframe TEXT,
        direction TEXT,
        final_decision TEXT,
        market_bias TEXT,
        trend_maturity TEXT,
        candle_confirmation_time_ms INTEGER NOT NULL DEFAULT 0,
        original_created_at TEXT NOT NULL,
        archived_at TEXT NOT NULL,
        checksum_sha256 TEXT NOT NULL,
        structured_json TEXT NOT NULL
    )`,
    `CREATE INDEX IF NOT EXISTS idx_archived_ai_symbol_time
        ON archived_institutional_ai_reviews (symbol, candle_confirmation_time_ms DESC)`,
    `CREATE TABLE IF NOT EXISTS archived_ai_entry_setups (
        record_id TEXT PRIMARY KEY,
        batch_id TEXT NOT NULL,
        forecast_id TEXT,
        symbol TEXT NOT NULL,
        direction TEXT NOT NULL,
        setup_status TEXT NOT NULL,
        preferred_entry_price REAL,
        structural_stop_loss REAL,
        expected_risk_reward REAL,
        original_created_at TEXT NOT NULL,
        archived_at TEXT NOT NULL,
        checksum_sha256 TEXT NOT NULL,
        structured_json TEXT NOT NULL
    )`,
    `CREATE INDEX IF NOT EXISTS idx_archived_setups_symbol_status
        ON archived_ai_entry_setups (symbol, setup_status, original_created_at DESC)`,
    `CREATE TABLE IF NOT EXISTS archived_ai_confirmation_checks (
        record_id TEXT PRIMARY KEY,
        setup_id TEXT NOT NULL,
        batch_id TEXT NOT NULL,
        symbol TEXT NOT NULL,
        direction TEXT NOT NULL,
        decision TEXT NOT NULL,
        passed_checks INTEGER NOT NULL DEFAULT 0,
        checked_at TEXT NOT NULL,
        archived_at TEXT NOT NULL,
        checksum_sha256 TEXT NOT NULL,
        structured_json TEXT NOT NULL
    )`,
    `CREATE INDEX IF NOT EXISTS idx_archived_conf_checks_setup
        ON archived_ai_confirmation_checks (setup_id, checked_at DESC)`
];

export async function ensureTursoArchiveSchema(
    config: TursoConfig,
    fetchFn: typeof fetch = fetch
): Promise<void> {
    await executeTursoPipeline(
        config,
        TURSO_DDL_STATEMENTS.map((sql) => ({ sql })),
        fetchFn
    );
}

export async function upsertArchivedBatchToTurso(params: {
    config: TursoConfig;
    manifest: {
        batchId: string;
        sourceTable: string;
        category: string;
        archiveDate: string;
        exportedRows: number;
        sha256Checksum: string;
        r2ObjectKey: string;
        r2ManifestKey: string;
        minRecordTs: string | null;
        maxRecordTs: string | null;
        createdAt: string;
    };
    records: ArchivedRecordInput[];
    fetchFn?: typeof fetch;
}): Promise<void> {
    const { config, manifest, records, fetchFn = fetch } = params;
    await ensureTursoArchiveSchema(config, fetchFn);

    const stmts: TursoStatement[] = [];
    for (const rec of records) {
        stmts.push({
            sql: `INSERT INTO archived_records (
                source_table, record_id, category, schema_version, batch_id,
                symbol, timeframe, direction, analysis_type, status,
                original_created_at, original_created_at_ms, archived_at,
                checksum_sha256, structured_json
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(source_table, record_id) DO UPDATE SET
                batch_id = excluded.batch_id,
                archived_at = excluded.archived_at,
                checksum_sha256 = excluded.checksum_sha256,
                structured_json = excluded.structured_json`,
            args: [
                toTursoArg(rec.sourceTable),
                toTursoArg(rec.recordId),
                toTursoArg(rec.category),
                toTursoArg(rec.schemaVersion ?? 1),
                toTursoArg(rec.batchId),
                toTursoArg(rec.symbol ?? null),
                toTursoArg(rec.timeframe ?? null),
                toTursoArg(rec.direction ?? null),
                toTursoArg(rec.analysisType ?? null),
                toTursoArg(rec.status ?? null),
                toTursoArg(rec.originalCreatedAt),
                toTursoArg(rec.originalCreatedAtMs),
                toTursoArg(rec.archivedAt),
                toTursoArg(rec.checksumSha256),
                toTursoArg(rec.structuredJson)
            ]
        });

        if (rec.sourceTable === "elliott_wave_analyses") {
            const row = rec.rawRow;
            stmts.push({
                sql: `INSERT INTO archived_elliott_wave_analyses (
                    record_id, batch_id, symbol, timeframe, closed_candle_time_ms,
                    direction, pattern_type, current_wave, wave_quality_score,
                    mtf_alignment, reversal_state, original_created_at, archived_at,
                    checksum_sha256, structured_json
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(record_id) DO UPDATE SET
                    batch_id = excluded.batch_id,
                    archived_at = excluded.archived_at,
                    checksum_sha256 = excluded.checksum_sha256,
                    structured_json = excluded.structured_json`,
                args: [
                    toTursoArg(rec.recordId),
                    toTursoArg(rec.batchId),
                    toTursoArg(String(row.symbol ?? rec.symbol ?? "")),
                    toTursoArg(String(row.timeframe_code ?? rec.timeframe ?? "")),
                    toTursoArg(Number(row.closed_candle_time_ms ?? rec.originalCreatedAtMs)),
                    toTursoArg(row.direction != null ? String(row.direction) : null),
                    toTursoArg(row.pattern_type != null ? String(row.pattern_type) : null),
                    toTursoArg(row.current_wave != null ? String(row.current_wave) : null),
                    toTursoArg(row.wave_quality_score != null ? Number(row.wave_quality_score) : null),
                    toTursoArg(row.mtf_alignment != null ? String(row.mtf_alignment) : null),
                    toTursoArg(row.reversal_state != null ? String(row.reversal_state) : null),
                    toTursoArg(rec.originalCreatedAt),
                    toTursoArg(rec.archivedAt),
                    toTursoArg(rec.checksumSha256),
                    toTursoArg(rec.structuredJson)
                ]
            });
        } else if (rec.sourceTable === "institutional_ai_reviews") {
            const row = rec.rawRow;
            stmts.push({
                sql: `INSERT INTO archived_institutional_ai_reviews (
                    record_id, batch_id, symbol, timeframe, direction,
                    final_decision, market_bias, trend_maturity, candle_confirmation_time_ms,
                    original_created_at, archived_at, checksum_sha256, structured_json
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(record_id) DO UPDATE SET
                    batch_id = excluded.batch_id,
                    archived_at = excluded.archived_at,
                    checksum_sha256 = excluded.checksum_sha256,
                    structured_json = excluded.structured_json`,
                args: [
                    toTursoArg(rec.recordId),
                    toTursoArg(rec.batchId),
                    toTursoArg(String(row.symbol ?? rec.symbol ?? "")),
                    toTursoArg(rec.timeframe ?? null),
                    toTursoArg(rec.direction ?? null),
                    toTursoArg(row.final_decision != null ? String(row.final_decision) : null),
                    toTursoArg(row.market_bias != null ? String(row.market_bias) : null),
                    toTursoArg(row.trend_maturity != null ? String(row.trend_maturity) : null),
                    toTursoArg(Number(row.candle_confirmation_time_ms ?? rec.originalCreatedAtMs)),
                    toTursoArg(rec.originalCreatedAt),
                    toTursoArg(rec.archivedAt),
                    toTursoArg(rec.checksumSha256),
                    toTursoArg(rec.structuredJson)
                ]
            });
        } else if (rec.sourceTable === "ai_entry_setups") {
            const row = rec.rawRow;
            stmts.push({
                sql: `INSERT INTO archived_ai_entry_setups (
                    record_id, batch_id, forecast_id, symbol, direction, setup_status,
                    preferred_entry_price, structural_stop_loss, expected_risk_reward,
                    original_created_at, archived_at, checksum_sha256, structured_json
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(record_id) DO UPDATE SET
                    batch_id = excluded.batch_id,
                    archived_at = excluded.archived_at,
                    checksum_sha256 = excluded.checksum_sha256,
                    structured_json = excluded.structured_json`,
                args: [
                    toTursoArg(rec.recordId),
                    toTursoArg(rec.batchId),
                    toTursoArg(row.forecast_id != null ? String(row.forecast_id) : null),
                    toTursoArg(String(row.symbol ?? rec.symbol ?? "")),
                    toTursoArg(String(row.direction ?? rec.direction ?? "LONG")),
                    toTursoArg(String(row.setup_status ?? rec.status ?? "EXPIRED")),
                    toTursoArg(row.preferred_entry_price != null ? Number(row.preferred_entry_price) : null),
                    toTursoArg(row.structural_stop_loss != null ? Number(row.structural_stop_loss) : null),
                    toTursoArg(row.expected_risk_reward != null ? Number(row.expected_risk_reward) : null),
                    toTursoArg(rec.originalCreatedAt),
                    toTursoArg(rec.archivedAt),
                    toTursoArg(rec.checksumSha256),
                    toTursoArg(rec.structuredJson)
                ]
            });
        } else if (rec.sourceTable === "ai_confirmation_checks") {
            const row = rec.rawRow;
            stmts.push({
                sql: `INSERT INTO archived_ai_confirmation_checks (
                    record_id, setup_id, batch_id, symbol, direction, decision,
                    passed_checks, checked_at, archived_at, checksum_sha256, structured_json
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(record_id) DO UPDATE SET
                    batch_id = excluded.batch_id,
                    archived_at = excluded.archived_at,
                    checksum_sha256 = excluded.checksum_sha256,
                    structured_json = excluded.structured_json`,
                args: [
                    toTursoArg(rec.recordId),
                    toTursoArg(String(row.setup_id ?? "")),
                    toTursoArg(rec.batchId),
                    toTursoArg(String(row.symbol ?? rec.symbol ?? "")),
                    toTursoArg(String(row.direction ?? rec.direction ?? "LONG")),
                    toTursoArg(String(row.decision ?? rec.status ?? "WAIT")),
                    toTursoArg(Number(row.passed_checks ?? 0)),
                    toTursoArg(String(row.checked_at ?? rec.originalCreatedAt)),
                    toTursoArg(rec.archivedAt),
                    toTursoArg(rec.checksumSha256),
                    toTursoArg(rec.structuredJson)
                ]
            });
        }
    }

    // Execute in bounded chunks of 100 SQL statements per HTTP pipeline call
    for (let i = 0; i < stmts.length; i += 100) {
        await executeTursoPipeline(config, stmts.slice(i, i + 100), fetchFn);
    }

    await executeTursoPipeline(config, [{
        sql: `INSERT INTO archive_manifests (
            batch_id, source_table, category, archive_date, schema_version,
            exported_rows, sha256_checksum, r2_object_key, r2_manifest_key,
            min_record_ts, max_record_ts, status, created_at
        ) VALUES (?, ?, ?, ?, 1, ?, ?, ?, ?, ?, ?, 'VERIFIED', ?)
        ON CONFLICT(batch_id) DO UPDATE SET
            exported_rows = excluded.exported_rows,
            sha256_checksum = excluded.sha256_checksum,
            status = excluded.status`,
        args: [
            toTursoArg(manifest.batchId),
            toTursoArg(manifest.sourceTable),
            toTursoArg(manifest.category),
            toTursoArg(manifest.archiveDate),
            toTursoArg(manifest.exportedRows),
            toTursoArg(manifest.sha256Checksum),
            toTursoArg(manifest.r2ObjectKey),
            toTursoArg(manifest.r2ManifestKey),
            toTursoArg(manifest.minRecordTs),
            toTursoArg(manifest.maxRecordTs),
            toTursoArg(manifest.createdAt)
        ]
    }], fetchFn);
}

export async function verifyTursoBatchReadBack(params: {
    config: TursoConfig;
    batchId: string;
    expectedCount: number;
    expectedRecordIds: string[];
    expectedChecksumsById: Map<string, string>;
    fetchFn?: typeof fetch;
}): Promise<{
    verified: boolean;
    tursoCount: number;
    checksumMismatches: number;
    missingIds: string[];
}> {
    const { config, batchId, expectedCount, expectedRecordIds, expectedChecksumsById, fetchFn = fetch } = params;
    const res = await executeTursoPipeline(config, [
        {
            sql: `SELECT record_id, checksum_sha256 FROM archived_records WHERE batch_id = ?`,
            args: [toTursoArg(batchId)]
        }
    ], fetchFn);

    const rows = res[0]?.rows ?? [];
    const foundMap = new Map<string, string>();
    for (const r of rows) {
        foundMap.set(String(r.record_id), String(r.checksum_sha256 ?? ""));
    }

    const missingIds: string[] = [];
    let checksumMismatches = 0;
    for (const id of expectedRecordIds) {
        const foundChecksum = foundMap.get(id);
        if (foundChecksum === undefined) {
            missingIds.push(id);
        } else if (foundChecksum !== expectedChecksumsById.get(id)) {
            checksumMismatches++;
        }
    }

    const verified = rows.length === expectedCount && missingIds.length === 0 && checksumMismatches === 0;
    return {
        verified,
        tursoCount: rows.length,
        checksumMismatches,
        missingIds
    };
}

export async function queryTursoArchive(params: {
    config: TursoConfig;
    filter: ArchiveQueryFilter;
    fetchFn?: typeof fetch;
}): Promise<{
    items: Array<Record<string, unknown>>;
    totalCount: number;
    page: number;
    limit: number;
}> {
    const { config, filter, fetchFn = fetch } = params;
    await ensureTursoArchiveSchema(config, fetchFn);

    const whereClauses: string[] = [];
    const args: TursoArg[] = [];

    if (filter.symbol?.trim()) {
        whereClauses.push("symbol = ?");
        args.push(toTursoArg(filter.symbol.trim().toUpperCase()));
    }
    if (filter.timeframe?.trim()) {
        whereClauses.push("timeframe = ?");
        args.push(toTursoArg(filter.timeframe.trim().toLowerCase()));
    }
    if (filter.category?.trim()) {
        whereClauses.push("category = ?");
        args.push(toTursoArg(filter.category.trim()));
    }
    if (filter.analysisType?.trim()) {
        whereClauses.push("analysis_type = ?");
        args.push(toTursoArg(filter.analysisType.trim()));
    }
    if (filter.sourceTable?.trim()) {
        whereClauses.push("source_table = ?");
        args.push(toTursoArg(filter.sourceTable.trim()));
    }
    if (filter.startDateIso?.trim()) {
        const ms = Date.parse(filter.startDateIso.trim());
        if (Number.isFinite(ms)) {
            whereClauses.push("original_created_at_ms >= ?");
            args.push(toTursoArg(ms));
        }
    }
    if (filter.endDateIso?.trim()) {
        const ms = Date.parse(filter.endDateIso.trim());
        if (Number.isFinite(ms)) {
            whereClauses.push("original_created_at_ms <= ?");
            args.push(toTursoArg(ms));
        }
    }

    const whereSql = whereClauses.length > 0 ? `WHERE ${whereClauses.join(" AND ")}` : "";
    const limit = Math.max(1, Math.min(100, Number(filter.limit ?? 25) || 25));
    const page = Math.max(1, Number(filter.page ?? 1) || 1);
    const offset = (page - 1) * limit;

    const results = await executeTursoPipeline(config, [
        {
            sql: `SELECT COUNT(*) AS cnt FROM archived_records ${whereSql}`,
            args
        },
        {
            sql: `SELECT source_table, record_id, category, schema_version, batch_id,
                         symbol, timeframe, direction, analysis_type, status,
                         original_created_at, original_created_at_ms, archived_at,
                         checksum_sha256, structured_json
                  FROM archived_records
                  ${whereSql}
                  ORDER BY original_created_at_ms DESC, record_id ASC
                  LIMIT ? OFFSET ?`,
            args: [...args, toTursoArg(limit), toTursoArg(offset)]
        }
    ], fetchFn);

    const totalCount = Number(results[0]?.rows?.[0]?.cnt ?? 0);
    const items = (results[1]?.rows ?? []).map((r) => {
        let parsedJson: unknown = null;
        try {
            parsedJson = typeof r.structured_json === "string" ? JSON.parse(r.structured_json) : null;
        } catch {
            parsedJson = null;
        }
        return {
            sourceTable: r.source_table,
            recordId: r.record_id,
            category: r.category,
            schemaVersion: r.schema_version,
            batchId: r.batch_id,
            symbol: r.symbol,
            timeframe: r.timeframe,
            direction: r.direction,
            analysisType: r.analysis_type,
            status: r.status,
            originalCreatedAt: r.original_created_at,
            originalCreatedAtMs: r.original_created_at_ms,
            archivedAt: r.archived_at,
            checksumSha256: r.checksum_sha256,
            payload: parsedJson
        };
    });

    return { items, totalCount, page, limit };
}

export async function checkTursoHealth(
    envOverride?: Record<string, string | undefined>,
    fetchFn: typeof fetch = fetch
): Promise<{
    configured: boolean;
    reachable: boolean;
    missingKeys: string[];
    manifestCount?: number;
    archivedRecordCount?: number;
    error?: string;
}> {
    const missing = getMissingTursoEnvKeys(envOverride);
    if (missing.length > 0) {
        return { configured: false, reachable: false, missingKeys: missing };
    }
    try {
        const config = resolveTursoConfig(envOverride);
        await ensureTursoArchiveSchema(config, fetchFn);
        const res = await executeTursoPipeline(config, [
            { sql: "SELECT COUNT(*) AS cnt FROM archive_manifests" },
            { sql: "SELECT COUNT(*) AS cnt FROM archived_records" }
        ], fetchFn);
        return {
            configured: true,
            reachable: true,
            missingKeys: [],
            manifestCount: Number(res[0]?.rows?.[0]?.cnt ?? 0),
            archivedRecordCount: Number(res[1]?.rows?.[0]?.cnt ?? 0)
        };
    } catch (err: any) {
        return {
            configured: true,
            reachable: false,
            missingKeys: [],
            error: err?.message ?? String(err)
        };
    }
}
