-- FuturePlus Three-Layer Database Architecture (Supabase + Turso + Cloudflare R2)
-- Phase 2: Non-destructive archive metadata, retention policies, locks, watermarks & storage audit RPCs.
-- Zero modification to trading logic, profit management, or live production rows.

CREATE TABLE IF NOT EXISTS public.archive_retention_policies (
    source_table TEXT PRIMARY KEY,
    category TEXT NOT NULL CHECK (
        category IN (
            'elliott_wave',
            'institutional_ai',
            'ai_entry_setups',
            'scanner_telemetry',
            'historical_market_data',
            'historical_analytics'
        )
    ),
    retention_days INTEGER NOT NULL CHECK (retention_days >= 1),
    batch_size INTEGER NOT NULL DEFAULT 500 CHECK (batch_size BETWEEN 50 AND 5000),
    keep_latest_per_symbol BOOLEAN NOT NULL DEFAULT true,
    protect_active_records BOOLEAN NOT NULL DEFAULT true,
    delete_after_verification BOOLEAN NOT NULL DEFAULT false,
    is_enabled BOOLEAN NOT NULL DEFAULT true,
    notes TEXT,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO public.archive_retention_policies (
    source_table, category, retention_days, batch_size,
    keep_latest_per_symbol, protect_active_records, delete_after_verification, is_enabled, notes
) VALUES
    ('elliott_wave_analyses', 'elliott_wave', 30, 500, true, true, false, true, 'Keep latest closed TF wave analysis per symbol and any active trading_signals window.'),
    ('elliott_wave_events', 'elliott_wave', 30, 500, false, false, false, true, 'Historical wave invalidation/count flip logs older than retention.'),
    ('institutional_ai_reviews', 'institutional_ai', 30, 300, true, true, false, true, 'Historical Gemini institutional review payloads older than retention.'),
    ('ai_market_analyses', 'institutional_ai', 30, 300, false, false, false, true, 'Historical Gemini Chief Trader analyses older than retention (excluding referenced active forecasts).'),
    ('ai_forecast_scenarios', 'institutional_ai', 30, 500, false, true, false, true, 'Expired/completed forecast scenarios only.'),
    ('ai_entry_setups', 'ai_entry_setups', 14, 300, false, true, false, true, 'Only terminal EXPIRED/INVALIDATED/REJECTED/CONFIRMED setups; NEVER WATCHING_ZONE or ZONE_REACHED. Archived with ai_confirmation_checks.'),
    ('ai_confirmation_checks', 'ai_entry_setups', 14, 500, false, true, false, true, 'Child checks tied to terminal ai_entry_setups (parent-child integrity preserved).'),
    ('ai_tool_call_logs', 'institutional_ai', 14, 1000, false, true, false, true, 'AI tool diagnostic call logs linked to archived market analyses.'),
    ('ai_decision_history', 'institutional_ai', 30, 500, false, false, false, true, 'Historical AI decision audit rows older than retention.'),
    ('scanner_batches', 'scanner_telemetry', 3, 500, false, true, false, true, 'Terminal COMPLETED/FAILED/DEGRADED batches of completed cycles only.'),
    ('scanner_execution_logs', 'scanner_telemetry', 7, 1000, false, false, false, true, 'Routine execution logs older than retention.'),
    ('cron_http_dispatch_log', 'scanner_telemetry', 7, 1000, false, false, false, true, 'Cron HTTP dispatch telemetry older than retention.'),
    ('historical_market_data', 'historical_market_data', 7, 250, true, true, false, true, 'Large historical candle JSON chunks replicated to R2 & Turso; never delete active sync references without approval.'),
    ('historical_pattern_features', 'historical_analytics', 14, 500, true, true, false, true, 'Historical extracted feature vectors older than retention.'),
    ('historical_market_structure', 'historical_analytics', 14, 500, true, true, false, true, 'Historical swing structure analytics older than retention.'),
    ('historical_pattern_matches', 'historical_analytics', 14, 500, true, true, false, true, 'Keep latest cached 15m match summary per symbol for scanner_worker warm path.'),
    ('historical_validation_results', 'historical_analytics', 30, 500, true, true, false, true, 'Keep latest walk-forward validation report per symbol/tf for scanner_worker fast reads.')
ON CONFLICT (source_table) DO NOTHING;

CREATE TABLE IF NOT EXISTS public.archive_batches (
    batch_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    source_table TEXT NOT NULL,
    category TEXT NOT NULL,
    archive_date TEXT NOT NULL,
    status TEXT NOT NULL CHECK (
        status IN ('EXPORTING', 'R2_UPLOADED', 'R2_VERIFIED', 'TURSO_IMPORTED', 'VERIFIED', 'FAILED')
    ),
    min_record_ts TIMESTAMPTZ,
    max_record_ts TIMESTAMPTZ,
    min_cursor_id TEXT,
    max_cursor_id TEXT,
    exported_rows INTEGER NOT NULL DEFAULT 0,
    r2_verified_rows INTEGER NOT NULL DEFAULT 0,
    turso_verified_rows INTEGER NOT NULL DEFAULT 0,
    sha256_checksum TEXT,
    r2_object_key TEXT,
    r2_manifest_key TEXT,
    r2_etag TEXT,
    r2_byte_size BIGINT NOT NULL DEFAULT 0,
    backup_object_key TEXT,
    cleanup_approved BOOLEAN NOT NULL DEFAULT false,
    cleanup_executed_at TIMESTAMPTZ,
    worker_lock_id TEXT,
    error_message TEXT,
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_archive_batches_table_status
    ON public.archive_batches (source_table, status, started_at DESC);

CREATE TABLE IF NOT EXISTS public.archive_record_watermarks (
    source_table TEXT NOT NULL,
    record_pk TEXT NOT NULL,
    batch_id UUID NOT NULL REFERENCES public.archive_batches(batch_id) ON DELETE CASCADE,
    record_ts TIMESTAMPTZ,
    archived_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (source_table, record_pk)
);

CREATE INDEX IF NOT EXISTS idx_archive_record_watermarks_batch
    ON public.archive_record_watermarks (batch_id);

CREATE TABLE IF NOT EXISTS public.archive_locks (
    lock_key TEXT PRIMARY KEY,
    locked_by TEXT NOT NULL,
    lease_expires_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Strict RLS: archive control tables are privileged backend infrastructure; read-only status is exposed via Edge Function.
ALTER TABLE public.archive_retention_policies ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.archive_batches ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.archive_record_watermarks ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.archive_locks ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "service_role_all_archive_retention_policies" ON public.archive_retention_policies;
CREATE POLICY "service_role_all_archive_retention_policies"
    ON public.archive_retention_policies
    FOR ALL
    TO service_role
    USING (true)
    WITH CHECK (true);

DROP POLICY IF EXISTS "authenticated_read_archive_retention_policies" ON public.archive_retention_policies;
CREATE POLICY "authenticated_read_archive_retention_policies"
    ON public.archive_retention_policies
    FOR SELECT
    TO authenticated
    USING (true);

DROP POLICY IF EXISTS "service_role_all_archive_batches" ON public.archive_batches;
CREATE POLICY "service_role_all_archive_batches"
    ON public.archive_batches
    FOR ALL
    TO service_role
    USING (true)
    WITH CHECK (true);

DROP POLICY IF EXISTS "authenticated_read_archive_batches" ON public.archive_batches;
CREATE POLICY "authenticated_read_archive_batches"
    ON public.archive_batches
    FOR SELECT
    TO authenticated
    USING (true);

DROP POLICY IF EXISTS "service_role_all_archive_watermarks" ON public.archive_record_watermarks;
CREATE POLICY "service_role_all_archive_watermarks"
    ON public.archive_record_watermarks
    FOR ALL
    TO service_role
    USING (true)
    WITH CHECK (true);

DROP POLICY IF EXISTS "service_role_all_archive_locks" ON public.archive_locks;
CREATE POLICY "service_role_all_archive_locks"
    ON public.archive_locks
    FOR ALL
    TO service_role
    USING (true)
    WITH CHECK (true);

CREATE OR REPLACE FUNCTION public.acquire_archive_lock(
    p_lock_key TEXT,
    p_owner TEXT,
    p_lease_seconds INTEGER DEFAULT 180
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_now TIMESTAMPTZ := now();
    v_lease TIMESTAMPTZ := v_now + make_interval(secs => GREATEST(30, LEAST(900, p_lease_seconds)));
    v_acquired BOOLEAN := false;
BEGIN
    INSERT INTO public.archive_locks (lock_key, locked_by, lease_expires_at, updated_at)
    VALUES (p_lock_key, p_owner, v_lease, v_now)
    ON CONFLICT (lock_key) DO UPDATE
        SET locked_by = EXCLUDED.locked_by,
            lease_expires_at = EXCLUDED.lease_expires_at,
            updated_at = EXCLUDED.updated_at
        WHERE public.archive_locks.lease_expires_at <= v_now
           OR public.archive_locks.locked_by = EXCLUDED.locked_by;

    SELECT EXISTS (
        SELECT 1
        FROM public.archive_locks
        WHERE lock_key = p_lock_key
          AND locked_by = p_owner
          AND lease_expires_at > v_now
    ) INTO v_acquired;

    RETURN COALESCE(v_acquired, false);
END;
$$;

CREATE OR REPLACE FUNCTION public.release_archive_lock(
    p_lock_key TEXT,
    p_owner TEXT
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_deleted INTEGER := 0;
BEGIN
    DELETE FROM public.archive_locks
    WHERE lock_key = p_lock_key
      AND locked_by = p_owner;
    GET DIAGNOSTICS v_deleted = ROW_COUNT;
    RETURN v_deleted > 0;
END;
$$;

CREATE OR REPLACE FUNCTION public.get_supabase_storage_audit()
RETURNS TABLE (
    table_name TEXT,
    live_rows BIGINT,
    total_bytes BIGINT,
    table_bytes BIGINT,
    index_bytes BIGINT,
    retention_days INTEGER,
    is_archive_candidate BOOLEAN,
    archived_watermarks BIGINT
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
    RETURN QUERY
    SELECT
        c.relname::TEXT AS table_name,
        COALESCE(s.n_live_tup, 0)::BIGINT AS live_rows,
        pg_total_relation_size(c.oid)::BIGINT AS total_bytes,
        pg_table_size(c.oid)::BIGINT AS table_bytes,
        pg_indexes_size(c.oid)::BIGINT AS index_bytes,
        p.retention_days,
        (p.source_table IS NOT NULL) AS is_archive_candidate,
        COALESCE((
            SELECT COUNT(*)
            FROM public.archive_record_watermarks w
            WHERE w.source_table = c.relname::TEXT
        ), 0)::BIGINT AS archived_watermarks
    FROM pg_class c
    JOIN pg_namespace n ON n.oid = c.relnamespace
    LEFT JOIN pg_stat_user_tables s ON s.relid = c.oid
    LEFT JOIN public.archive_retention_policies p ON p.source_table = c.relname::TEXT
    WHERE n.nspname = 'public'
      AND c.relkind = 'r'
    ORDER BY pg_total_relation_size(c.oid) DESC, c.relname ASC;
END;
$$;

REVOKE ALL ON FUNCTION public.acquire_archive_lock(TEXT, TEXT, INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.acquire_archive_lock(TEXT, TEXT, INTEGER) TO service_role;

REVOKE ALL ON FUNCTION public.release_archive_lock(TEXT, TEXT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.release_archive_lock(TEXT, TEXT) TO service_role;

REVOKE ALL ON FUNCTION public.get_supabase_storage_audit() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.get_supabase_storage_audit() TO service_role;
