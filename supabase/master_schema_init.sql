-- FuturePlus Master Consolidated Database Schema Initialization
-- Run this entire script once in the Supabase SQL Editor of your new project (uxmnryqyfawlqskwsqxo)
-- to create all required operational tables, indexes, RLS policies, and helper functions.

-- 1. Extensions
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";
CREATE EXTENSION IF NOT EXISTS "pg_cron";
CREATE EXTENSION IF NOT EXISTS "pg_net";

-- 2. Scanner Cycles & Symbols
CREATE TABLE IF NOT EXISTS public.scanner_cycles (
    cycle_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ,
    heartbeat_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    total_symbols INTEGER NOT NULL DEFAULT 0,
    universe_count INTEGER NOT NULL DEFAULT 0,
    completed_symbols INTEGER NOT NULL DEFAULT 0,
    failed_symbols INTEGER NOT NULL DEFAULT 0,
    total_batches INTEGER NOT NULL DEFAULT 0,
    completed_batches INTEGER NOT NULL DEFAULT 0,
    failed_batches INTEGER NOT NULL DEFAULT 0,
    pending_batches INTEGER NOT NULL DEFAULT 0,
    trigger_source TEXT NOT NULL DEFAULT 'pg_cron',
    engine_version TEXT NOT NULL DEFAULT 'v2.5',
    error_summary TEXT,
    status TEXT NOT NULL CHECK (status IN ('PROCESSING', 'COMPLETED', 'FAILED', 'DEGRADED')) DEFAULT 'PROCESSING',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.scanner_symbols (
    symbol TEXT PRIMARY KEY,
    base_asset TEXT NOT NULL,
    quote_asset TEXT NOT NULL DEFAULT 'USDT',
    quote_volume_24h REAL NOT NULL DEFAULT 0,
    funding_rate REAL NOT NULL DEFAULT 0,
    mark_price REAL NOT NULL DEFAULT 0,
    overall_status TEXT NOT NULL DEFAULT 'IDLE',
    unified_decision TEXT NOT NULL DEFAULT 'WAIT',
    unified_score REAL NOT NULL DEFAULT 0,
    last_scanned_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_scanner_symbols_volume ON public.scanner_symbols (quote_volume_24h DESC);

-- 3. Scanner Batches & Execution Logs
CREATE TABLE IF NOT EXISTS public.scanner_batches (
    batch_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    cycle_id UUID NOT NULL REFERENCES public.scanner_cycles(cycle_id) ON DELETE CASCADE,
    symbol TEXT NOT NULL,
    timeframe_code TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('QUEUED', 'CLAIMED', 'PROCESSING', 'COMPLETED', 'FAILED', 'RETRY')) DEFAULT 'QUEUED',
    retry_count INTEGER NOT NULL DEFAULT 0,
    worker_id TEXT,
    error_message TEXT,
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_scanner_batches_status_cycle ON public.scanner_batches (status, cycle_id);

CREATE TABLE IF NOT EXISTS public.scanner_execution_logs (
    log_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    cycle_id UUID REFERENCES public.scanner_cycles(cycle_id) ON DELETE SET NULL,
    level TEXT NOT NULL CHECK (level IN ('INFO', 'WARN', 'ERROR')) DEFAULT 'INFO',
    message TEXT NOT NULL,
    details JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 4. Trading Signals
CREATE TABLE IF NOT EXISTS public.trading_signals (
    signal_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    symbol TEXT NOT NULL,
    direction TEXT NOT NULL CHECK (direction IN ('LONG', 'SHORT')),
    entry_timeframe TEXT NOT NULL DEFAULT '15m',
    entry_price REAL NOT NULL,
    entry_zone_low REAL NOT NULL,
    entry_zone_high REAL NOT NULL,
    stop_loss REAL NOT NULL,
    tp1 REAL NOT NULL,
    tp2 REAL NOT NULL,
    tp3 REAL NOT NULL,
    net_rr_tp1 REAL NOT NULL DEFAULT 0,
    net_rr_tp2 REAL NOT NULL DEFAULT 0,
    confidence_score INTEGER NOT NULL DEFAULT 50,
    signal_quality TEXT NOT NULL DEFAULT 'MEDIUM',
    regime TEXT NOT NULL DEFAULT 'TRENDING',
    engine_version TEXT NOT NULL DEFAULT 'v2.5',
    signal_reason TEXT NOT NULL,
    invalidation_condition TEXT NOT NULL,
    score_summary JSONB,
    timeframe_summary JSONB,
    elliott_wave_summary JSONB,
    elliott_ai_insight JSONB,
    institutional_ai_summary JSONB,
    ai_decision_status TEXT NOT NULL DEFAULT 'PENDING',
    ai_final_decision TEXT NOT NULL DEFAULT 'WAIT',
    candle_confirmation_time_ms BIGINT NOT NULL DEFAULT 0,
    expires_at_ms BIGINT NOT NULL DEFAULT 0,
    lifecycle_status TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (lifecycle_status IN ('ACTIVE', 'WARNING', 'TP1_HIT', 'TP2_HIT', 'TP3_HIT', 'STOPPED', 'INVALIDATED')),
    expired_at TIMESTAMPTZ,
    invalidated_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    setup_fingerprint TEXT UNIQUE,
    warning_reason TEXT,
    warning_at TIMESTAMPTZ,
    tp1_hit_at TIMESTAMPTZ,
    tp2_hit_at TIMESTAMPTZ,
    tp3_hit_at TIMESTAMPTZ,
    stopped_at TIMESTAMPTZ,
    monitoring_status TEXT NOT NULL DEFAULT 'MONITORING',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_trading_signals_symbol_created ON public.trading_signals (symbol, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_trading_signals_lifecycle ON public.trading_signals (lifecycle_status, created_at DESC);

-- 5. FCM Device Tokens & Notification Outbox
CREATE TABLE IF NOT EXISTS public.fcm_device_tokens (
    token_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID,
    fcm_token TEXT NOT NULL UNIQUE,
    device_name TEXT,
    app_version TEXT,
    is_active BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.notification_outbox (
    event_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    signal_id UUID REFERENCES public.trading_signals(signal_id) ON DELETE CASCADE,
    symbol TEXT NOT NULL,
    direction TEXT NOT NULL,
    event_type TEXT NOT NULL,
    event_payload JSONB NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'PROCESSING', 'DELIVERED', 'FAILED')) DEFAULT 'PENDING',
    retry_count INTEGER NOT NULL DEFAULT 0,
    error_message TEXT,
    dispatched_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 6. Elliott Wave, Institutional AI & Chief Trader Tables
CREATE TABLE IF NOT EXISTS public.elliott_wave_analyses (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    symbol TEXT NOT NULL,
    timeframe_code TEXT NOT NULL,
    closed_candle_time_ms BIGINT NOT NULL,
    direction TEXT,
    pattern_type TEXT,
    current_wave TEXT,
    wave_quality_score INTEGER,
    mtf_alignment TEXT,
    reversal_state TEXT,
    validity_state TEXT NOT NULL DEFAULT 'VALID',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.institutional_ai_reviews (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    symbol TEXT NOT NULL,
    timeframe TEXT,
    direction TEXT,
    final_decision TEXT,
    market_bias TEXT,
    trend_maturity TEXT,
    ai_display_status TEXT NOT NULL DEFAULT 'COMPLETED',
    candle_confirmation_time_ms BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.ai_entry_setups (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    forecast_id TEXT,
    symbol TEXT NOT NULL,
    direction TEXT NOT NULL,
    setup_status TEXT NOT NULL DEFAULT 'WATCHING_ZONE',
    preferred_entry_price REAL,
    structural_stop_loss REAL,
    expected_risk_reward REAL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.ai_confirmation_checks (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    setup_id UUID REFERENCES public.ai_entry_setups(id) ON DELETE CASCADE,
    symbol TEXT NOT NULL,
    direction TEXT NOT NULL,
    decision TEXT NOT NULL,
    passed_checks INTEGER NOT NULL DEFAULT 0,
    checked_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 7. Three-Layer Archive Infrastructure Tables
CREATE TABLE IF NOT EXISTS public.archive_retention_policies (
    source_table TEXT PRIMARY KEY,
    category TEXT NOT NULL,
    retention_days INTEGER NOT NULL DEFAULT 14,
    batch_size INTEGER NOT NULL DEFAULT 500,
    is_enabled BOOLEAN NOT NULL DEFAULT true,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.archive_batches (
    batch_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    source_table TEXT NOT NULL,
    category TEXT NOT NULL,
    archive_date TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'VERIFIED',
    exported_rows INTEGER NOT NULL DEFAULT 0,
    r2_verified_rows INTEGER NOT NULL DEFAULT 0,
    turso_verified_rows INTEGER NOT NULL DEFAULT 0,
    sha256_checksum TEXT,
    r2_object_key TEXT,
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ
);

CREATE TABLE IF NOT EXISTS public.archive_record_watermarks (
    source_table TEXT NOT NULL,
    record_pk TEXT NOT NULL,
    batch_id UUID NOT NULL REFERENCES public.archive_batches(batch_id) ON DELETE CASCADE,
    archived_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (source_table, record_pk)
);

CREATE TABLE IF NOT EXISTS public.archive_locks (
    lock_key TEXT PRIMARY KEY,
    locked_by TEXT NOT NULL,
    lease_expires_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 8. Enable Row Level Security (RLS) & Policies
ALTER TABLE public.scanner_cycles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.scanner_symbols ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.scanner_batches ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.scanner_execution_logs ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.trading_signals ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.fcm_device_tokens ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.notification_outbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.elliott_wave_analyses ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.institutional_ai_reviews ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ai_entry_setups ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ai_confirmation_checks ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.archive_retention_policies ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.archive_batches ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.archive_record_watermarks ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.archive_locks ENABLE ROW LEVEL SECURITY;

-- Allow public/authenticated read access for signals and scanner info, service_role full access
DROP POLICY IF EXISTS "public_read_signals" ON public.trading_signals;
CREATE POLICY "public_read_signals" ON public.trading_signals FOR SELECT TO public USING (true);

DROP POLICY IF EXISTS "public_read_symbols" ON public.scanner_symbols;
CREATE POLICY "public_read_symbols" ON public.scanner_symbols FOR SELECT TO public USING (true);

DROP POLICY IF EXISTS "public_read_cycles" ON public.scanner_cycles;
CREATE POLICY "public_read_cycles" ON public.scanner_cycles FOR SELECT TO public USING (true);

DROP POLICY IF EXISTS "fcm_tokens_all_service" ON public.fcm_device_tokens;
CREATE POLICY "fcm_tokens_all_service" ON public.fcm_device_tokens FOR ALL TO service_role USING (true) WITH CHECK (true);

DROP POLICY IF EXISTS "fcm_tokens_anon_upsert" ON public.fcm_device_tokens;
CREATE POLICY "fcm_tokens_anon_upsert" ON public.fcm_device_tokens FOR INSERT TO anon, authenticated WITH CHECK (true);

DROP POLICY IF EXISTS "fcm_tokens_anon_select" ON public.fcm_device_tokens;
CREATE POLICY "fcm_tokens_anon_select" ON public.fcm_device_tokens FOR SELECT TO anon, authenticated USING (true);

-- Done! All operational and archive tables are now created and ready.
