-- FuturePlus Turso (libSQL / SQLite) Historical Archive Schema
-- Layer 2: Queryable historical archive separated cleanly from Supabase live operational tables.
-- Idempotent creation compatible with SQLite 3 / libSQL HTTP Pipeline API.

CREATE TABLE IF NOT EXISTS archive_manifests (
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
);

CREATE TABLE IF NOT EXISTS archived_records (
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
);

CREATE INDEX IF NOT EXISTS idx_archived_records_symbol_time
    ON archived_records (symbol, original_created_at_ms DESC, source_table);

CREATE INDEX IF NOT EXISTS idx_archived_records_category_time
    ON archived_records (category, timeframe, original_created_at_ms DESC);

CREATE INDEX IF NOT EXISTS idx_archived_records_batch
    ON archived_records (batch_id);

CREATE INDEX IF NOT EXISTS idx_archived_records_analysis_type
    ON archived_records (analysis_type, symbol, original_created_at_ms DESC);

-- Dedicated query-optimized projection views / typed tables for key historical categories
CREATE TABLE IF NOT EXISTS archived_elliott_wave_analyses (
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
);

CREATE INDEX IF NOT EXISTS idx_archived_ew_symbol_tf_time
    ON archived_elliott_wave_analyses (symbol, timeframe, closed_candle_time_ms DESC);

CREATE TABLE IF NOT EXISTS archived_institutional_ai_reviews (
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
);

CREATE INDEX IF NOT EXISTS idx_archived_ai_symbol_time
    ON archived_institutional_ai_reviews (symbol, candle_confirmation_time_ms DESC);

CREATE TABLE IF NOT EXISTS archived_ai_entry_setups (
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
);

CREATE INDEX IF NOT EXISTS idx_archived_setups_symbol_status
    ON archived_ai_entry_setups (symbol, setup_status, original_created_at DESC);

CREATE TABLE IF NOT EXISTS archived_ai_confirmation_checks (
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
);

CREATE INDEX IF NOT EXISTS idx_archived_conf_checks_setup
    ON archived_ai_confirmation_checks (setup_id, checked_at DESC);
