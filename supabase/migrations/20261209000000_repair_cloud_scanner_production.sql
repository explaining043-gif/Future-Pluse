-- 20261209000000_repair_cloud_scanner_production.sql
-- Comprehensive, idempotent production repair migration for FuturesPulse Cloud Scanner:
-- 1. Ensures all required extensions, tables, columns, indexes, and RLS policies exist.
-- 2. Repairs acquire_scanner_cycle_or_recover (eliminating unassigned v_lock & missing schema objects).
-- 3. Repairs claim_scanner_batch, heartbeat_scanner_batch, complete_scanner_batch, enqueue_signal_outbox_events.
-- 4. Repairs sync_cloud_signals_cursor, ack_notification_outbox, get_scanner_health_summary, recover_stalled_scanner_cycle.
-- 5. Hardens trigger_scanner_dispatcher & trigger_outbox_retry (trims Vault secrets & logs diagnostics safely).
-- 6. Enforces least-privilege RPC EXECUTE grants and reloads PostgREST schema cache.

CREATE EXTENSION IF NOT EXISTS "uuid-ossp";
CREATE EXTENSION IF NOT EXISTS pg_cron;
CREATE EXTENSION IF NOT EXISTS pg_net;

-- ============================================================================
-- 1. Core Tables & Columns (Defensive Idempotent Repair)
-- ============================================================================

CREATE TABLE IF NOT EXISTS public.scanner_cycles (
    cycle_id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    started_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    completed_at TIMESTAMPTZ,
    total_symbols INTEGER NOT NULL DEFAULT 0,
    completed_symbols INTEGER NOT NULL DEFAULT 0,
    failed_symbols INTEGER NOT NULL DEFAULT 0,
    status TEXT NOT NULL DEFAULT 'PENDING',
    error_summary TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

ALTER TABLE public.scanner_cycles
    ADD COLUMN IF NOT EXISTS total_batches INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS completed_batches INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS failed_batches INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS pending_batches INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS universe_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS heartbeat_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    ADD COLUMN IF NOT EXISTS expires_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS trigger_source TEXT NOT NULL DEFAULT 'pg_cron',
    ADD COLUMN IF NOT EXISTS engine_version TEXT NOT NULL DEFAULT 'v2-parity';

CREATE TABLE IF NOT EXISTS public.scanner_symbols (
    symbol TEXT PRIMARY KEY,
    base_asset TEXT NOT NULL,
    quote_asset TEXT NOT NULL DEFAULT 'USDT',
    is_active BOOLEAN NOT NULL DEFAULT true,
    quote_volume_24h NUMERIC DEFAULT 0,
    funding_rate NUMERIC DEFAULT 0,
    mark_price NUMERIC DEFAULT 0,
    last_15m_closed_at BIGINT,
    last_1h_closed_at BIGINT,
    last_4h_closed_at BIGINT,
    last_1d_closed_at BIGINT,
    overall_status TEXT NOT NULL DEFAULT 'PENDING',
    unified_decision TEXT,
    unified_score INTEGER,
    last_scanned_at TIMESTAMPTZ,
    last_error TEXT,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE TABLE IF NOT EXISTS public.scanner_tf_state (
    symbol TEXT NOT NULL REFERENCES public.scanner_symbols(symbol) ON DELETE CASCADE,
    timeframe_code TEXT NOT NULL,
    closed_candle_time BIGINT NOT NULL,
    trend_bias TEXT NOT NULL,
    market_structure TEXT NOT NULL,
    rsi14 NUMERIC NOT NULL,
    macd_hist NUMERIC NOT NULL,
    atr14 NUMERIC NOT NULL,
    adx14 NUMERIC NOT NULL,
    bb_width_pct NUMERIC NOT NULL,
    payload_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    PRIMARY KEY (symbol, timeframe_code)
);

CREATE TABLE IF NOT EXISTS public.scanner_batches (
    batch_id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    cycle_id UUID NOT NULL REFERENCES public.scanner_cycles(cycle_id) ON DELETE CASCADE,
    symbols TEXT[] NOT NULL,
    status TEXT NOT NULL DEFAULT 'QUEUED',
    retry_count INTEGER NOT NULL DEFAULT 0,
    max_retries INTEGER NOT NULL DEFAULT 3,
    locked_until TIMESTAMPTZ,
    worker_id TEXT,
    error_message TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

ALTER TABLE public.scanner_batches
    ADD COLUMN IF NOT EXISTS batch_index INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS started_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS heartbeat_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS completed_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS next_retry_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    ADD COLUMN IF NOT EXISTS success_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS failed_count INTEGER NOT NULL DEFAULT 0;

CREATE INDEX IF NOT EXISTS idx_scanner_batches_status
    ON public.scanner_batches(status, created_at);

CREATE INDEX IF NOT EXISTS idx_scanner_batches_cycle_claim
    ON public.scanner_batches(cycle_id, status, next_retry_at, batch_index);

CREATE TABLE IF NOT EXISTS public.scanner_execution_logs (
    log_id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    cycle_id UUID REFERENCES public.scanner_cycles(cycle_id) ON DELETE SET NULL,
    level TEXT NOT NULL DEFAULT 'INFO',
    message TEXT NOT NULL,
    details JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE TABLE IF NOT EXISTS public.fcm_device_tokens (
    device_id TEXT PRIMARY KEY,
    user_id UUID,
    fcm_token TEXT NOT NULL,
    platform TEXT NOT NULL DEFAULT 'android',
    app_id TEXT,
    app_version TEXT,
    notifications_enabled BOOLEAN NOT NULL DEFAULT true,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE TABLE IF NOT EXISTS public.trading_signals (
    signal_id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    symbol TEXT NOT NULL,
    direction TEXT NOT NULL,
    entry_timeframe TEXT NOT NULL,
    entry_price NUMERIC NOT NULL,
    stop_loss NUMERIC NOT NULL,
    tp1 NUMERIC NOT NULL,
    tp2 NUMERIC NOT NULL,
    tp3 NUMERIC NOT NULL,
    net_rr_tp1 NUMERIC NOT NULL,
    net_rr_tp2 NUMERIC NOT NULL,
    confidence_score INTEGER NOT NULL,
    signal_quality TEXT NOT NULL,
    regime TEXT NOT NULL,
    candle_confirmation_time_ms BIGINT NOT NULL,
    expires_at_ms BIGINT NOT NULL,
    dedupe_key TEXT UNIQUE NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

ALTER TABLE public.trading_signals
    ADD COLUMN IF NOT EXISTS engine_version TEXT NOT NULL DEFAULT 'v2-parity',
    ADD COLUMN IF NOT EXISTS entry_zone_low NUMERIC,
    ADD COLUMN IF NOT EXISTS entry_zone_high NUMERIC,
    ADD COLUMN IF NOT EXISTS signal_reason TEXT,
    ADD COLUMN IF NOT EXISTS invalidation_condition TEXT,
    ADD COLUMN IF NOT EXISTS score_summary TEXT,
    ADD COLUMN IF NOT EXISTS timeframe_summary JSONB NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN IF NOT EXISTS elliott_wave_summary JSONB,
    ADD COLUMN IF NOT EXISTS elliott_ai_insight JSONB,
    ADD COLUMN IF NOT EXISTS institutional_ai_summary JSONB,
    ADD COLUMN IF NOT EXISTS ai_decision_status TEXT,
    ADD COLUMN IF NOT EXISTS ai_final_decision TEXT,
    ADD COLUMN IF NOT EXISTS lifecycle_status TEXT NOT NULL DEFAULT 'ACTIVE',
    ADD COLUMN IF NOT EXISTS expired_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS invalidated_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS completed_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now());

CREATE INDEX IF NOT EXISTS idx_trading_signals_created
    ON public.trading_signals(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_trading_signals_keyset
    ON public.trading_signals(created_at DESC, signal_id DESC);
CREATE INDEX IF NOT EXISTS idx_trading_signals_symbol_tf_created
    ON public.trading_signals(symbol, entry_timeframe, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_trading_signals_lifecycle_created
    ON public.trading_signals(lifecycle_status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_trading_signals_updated
    ON public.trading_signals(updated_at DESC);

CREATE TABLE IF NOT EXISTS public.scanner_scheduler_lock (
    lock_name TEXT PRIMARY KEY,
    locked_by TEXT,
    locked_at TIMESTAMPTZ,
    lease_expires_at TIMESTAMPTZ,
    active_cycle_id UUID REFERENCES public.scanner_cycles(cycle_id) ON DELETE SET NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

INSERT INTO public.scanner_scheduler_lock (lock_name)
VALUES ('global_mtf_5m')
ON CONFLICT (lock_name) DO NOTHING;

CREATE TABLE IF NOT EXISTS public.notification_outbox (
    event_id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    signal_id UUID NOT NULL REFERENCES public.trading_signals(signal_id) ON DELETE CASCADE,
    device_id TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'PENDING' CHECK (
        status IN ('PENDING', 'SENDING', 'SENT', 'DELIVERED', 'ACKNOWLEDGED', 'RETRY', 'EXPIRED', 'FAILED')
    ),
    attempt_count INTEGER NOT NULL DEFAULT 0,
    max_attempts INTEGER NOT NULL DEFAULT 5,
    next_retry_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    expires_at TIMESTAMPTZ NOT NULL,
    fcm_message_id TEXT,
    http_status_code INTEGER,
    last_error TEXT,
    sent_at TIMESTAMPTZ,
    delivered_at TIMESTAMPTZ,
    acknowledged_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (signal_id, device_id)
);

CREATE INDEX IF NOT EXISTS idx_notification_outbox_dispatch
    ON public.notification_outbox(status, next_retry_at, expires_at)
    WHERE status IN ('PENDING', 'RETRY', 'SENDING');

CREATE INDEX IF NOT EXISTS idx_notification_outbox_device_signal
    ON public.notification_outbox(device_id, signal_id);

-- Ensure RLS and policies exist cleanly on core scanner tables
ALTER TABLE public.scanner_cycles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.scanner_symbols ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.scanner_tf_state ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.scanner_batches ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.trading_signals ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.scanner_execution_logs ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.scanner_scheduler_lock ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.notification_outbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.fcm_device_tokens ENABLE ROW LEVEL SECURITY;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'scanner_cycles' AND policyname = 'Allow public read access on scanner cycles') THEN
        CREATE POLICY "Allow public read access on scanner cycles" ON public.scanner_cycles FOR SELECT USING (true);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'scanner_symbols' AND policyname = 'Allow public read access on scanner symbols') THEN
        CREATE POLICY "Allow public read access on scanner symbols" ON public.scanner_symbols FOR SELECT USING (true);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'scanner_tf_state' AND policyname = 'Allow public read access on scanner tf state') THEN
        CREATE POLICY "Allow public read access on scanner tf state" ON public.scanner_tf_state FOR SELECT USING (true);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'trading_signals' AND policyname = 'Allow public read access on trading signals') THEN
        CREATE POLICY "Allow public read access on trading signals" ON public.trading_signals FOR SELECT USING (true);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'scanner_cycles' AND policyname = 'Allow service role full access on scanner cycles') THEN
        CREATE POLICY "Allow service role full access on scanner cycles" ON public.scanner_cycles USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'scanner_symbols' AND policyname = 'Allow service role full access on scanner symbols') THEN
        CREATE POLICY "Allow service role full access on scanner symbols" ON public.scanner_symbols USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'scanner_tf_state' AND policyname = 'Allow service role full access on scanner tf state') THEN
        CREATE POLICY "Allow service role full access on scanner tf state" ON public.scanner_tf_state USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'scanner_batches' AND policyname = 'Allow service role full access on scanner batches') THEN
        CREATE POLICY "Allow service role full access on scanner batches" ON public.scanner_batches USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'trading_signals' AND policyname = 'Allow service role full access on trading signals') THEN
        CREATE POLICY "Allow service role full access on trading signals" ON public.trading_signals USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'scanner_execution_logs' AND policyname = 'Allow service role full access on scanner execution logs') THEN
        CREATE POLICY "Allow service role full access on scanner execution logs" ON public.scanner_execution_logs USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'scanner_scheduler_lock' AND policyname = 'Allow service role full access on scanner scheduler lock') THEN
        CREATE POLICY "Allow service role full access on scanner scheduler lock" ON public.scanner_scheduler_lock USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'notification_outbox' AND policyname = 'Allow service role full access on notification outbox') THEN
        CREATE POLICY "Allow service role full access on notification outbox" ON public.notification_outbox USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'fcm_device_tokens' AND policyname = 'Allow service role full access on fcm device tokens') THEN
        CREATE POLICY "Allow service role full access on fcm device tokens" ON public.fcm_device_tokens USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'fcm_device_tokens' AND policyname = 'Allow authenticated owner access on fcm device tokens') THEN
        CREATE POLICY "Allow authenticated owner access on fcm device tokens" ON public.fcm_device_tokens
            FOR ALL TO authenticated
            USING (auth.uid() IS NOT NULL AND user_id = auth.uid())
            WITH CHECK (auth.uid() IS NOT NULL AND user_id = auth.uid());
    END IF;
END $$;

-- Drop legacy overly-permissive public FOR ALL policies on fcm_device_tokens
DROP POLICY IF EXISTS "Allow public device token upsert and select" ON public.fcm_device_tokens;
DROP POLICY IF EXISTS "Allow authenticated or anon upsert own device token" ON public.fcm_device_tokens;
DROP POLICY IF EXISTS "Allow public write on fcm device tokens" ON public.fcm_device_tokens;

-- Widen status CHECK constraints on scanner_cycles & scanner_batches so DEGRADED / RETRY are permitted
DO $$
DECLARE
    v_con RECORD;
BEGIN
    FOR v_con IN
        SELECT c.conname
        FROM pg_constraint c
        JOIN pg_class t ON t.oid = c.conrelid
        JOIN pg_namespace n ON n.oid = t.relnamespace
        WHERE n.nspname = 'public'
          AND t.relname = 'scanner_cycles'
          AND c.contype = 'c'
          AND (
              c.conname = 'scanner_cycles_status_check'
              OR pg_get_constraintdef(c.oid) ~* '\mstatus\M'
          )
    LOOP
        EXECUTE format('ALTER TABLE public.scanner_cycles DROP CONSTRAINT IF EXISTS %I', v_con.conname);
    END LOOP;

    UPDATE public.scanner_cycles
    SET status = UPPER(btrim(status))
    WHERE status IS NOT NULL AND status <> UPPER(btrim(status));

    UPDATE public.scanner_cycles
    SET status = CASE
        WHEN status IN ('PENDING', 'PROCESSING', 'COMPLETED', 'DEGRADED', 'FAILED') THEN status
        WHEN status IN ('SUCCESS', 'DONE', 'FINISHED') THEN 'COMPLETED'
        WHEN status IN ('RUNNING', 'ACTIVE', 'IN_PROGRESS') THEN 'PROCESSING'
        WHEN status IN ('PARTIAL', 'WARN', 'WARNING') THEN 'DEGRADED'
        ELSE 'FAILED'
    END
    WHERE status IS NULL
       OR status NOT IN ('PENDING', 'PROCESSING', 'COMPLETED', 'DEGRADED', 'FAILED');

    ALTER TABLE public.scanner_cycles
        ADD CONSTRAINT scanner_cycles_status_check
        CHECK (status IN ('PENDING', 'PROCESSING', 'COMPLETED', 'DEGRADED', 'FAILED'));

    FOR v_con IN
        SELECT c.conname
        FROM pg_constraint c
        JOIN pg_class t ON t.oid = c.conrelid
        JOIN pg_namespace n ON n.oid = t.relnamespace
        WHERE n.nspname = 'public'
          AND t.relname = 'scanner_batches'
          AND c.contype = 'c'
          AND (
              c.conname = 'scanner_batches_status_check'
              OR pg_get_constraintdef(c.oid) ~* '\mstatus\M'
          )
    LOOP
        EXECUTE format('ALTER TABLE public.scanner_batches DROP CONSTRAINT IF EXISTS %I', v_con.conname);
    END LOOP;

    UPDATE public.scanner_batches
    SET status = UPPER(btrim(status))
    WHERE status IS NOT NULL AND status <> UPPER(btrim(status));

    UPDATE public.scanner_batches
    SET status = CASE
        WHEN status IN ('QUEUED', 'CLAIMED', 'RETRY', 'COMPLETED', 'FAILED') THEN status
        WHEN status IN ('PENDING') THEN 'QUEUED'
        WHEN status IN ('PROCESSING', 'RUNNING') THEN 'CLAIMED'
        WHEN status IN ('SUCCESS', 'DONE') THEN 'COMPLETED'
        ELSE 'FAILED'
    END
    WHERE status IS NULL
       OR status NOT IN ('QUEUED', 'CLAIMED', 'RETRY', 'COMPLETED', 'FAILED');

    ALTER TABLE public.scanner_batches
        ADD CONSTRAINT scanner_batches_status_check
        CHECK (status IN ('QUEUED', 'CLAIMED', 'RETRY', 'COMPLETED', 'FAILED'));
END $$;

-- Clean up any stalled PROCESSING cycles older than 6 minutes and orphaned lock
WITH stale_cycles AS (
    UPDATE public.scanner_cycles sc
    SET status = CASE WHEN COALESCE(sc.completed_symbols, 0) > 0 THEN 'DEGRADED' ELSE 'FAILED' END,
        completed_at = COALESCE(sc.completed_at, timezone('utc'::text, now())),
        pending_batches = 0,
        error_summary = COALESCE(sc.error_summary, 'Recovered stale PROCESSING cycle during production repair migration')
    WHERE sc.status = 'PROCESSING'
      AND COALESCE(sc.heartbeat_at, sc.started_at) < timezone('utc'::text, now()) - INTERVAL '6 minutes'
    RETURNING sc.cycle_id
)
UPDATE public.scanner_batches sb
SET status = 'FAILED',
    error_message = COALESCE(sb.error_message, 'Parent cycle recovered as stale during production repair migration'),
    updated_at = timezone('utc'::text, now())
WHERE sb.cycle_id IN (SELECT sc2.cycle_id FROM stale_cycles sc2)
  AND sb.status IN ('QUEUED', 'CLAIMED', 'RETRY');

UPDATE public.scanner_scheduler_lock ssl
SET locked_by = NULL,
    lease_expires_at = NULL,
    active_cycle_id = NULL,
    updated_at = timezone('utc'::text, now())
WHERE ssl.lock_name = 'global_mtf_5m'
  AND (
      ssl.active_cycle_id IS NULL
      OR NOT EXISTS (
          SELECT 1 FROM public.scanner_cycles sc
          WHERE sc.cycle_id = ssl.active_cycle_id AND sc.status = 'PROCESSING'
      )
  );

-- ============================================================================
-- 2. RPC: acquire_scanner_cycle_or_recover (Hardened against missing lock row)
-- ============================================================================

DROP FUNCTION IF EXISTS public.acquire_scanner_cycle_or_recover(TEXT, INTEGER, INTEGER, BOOLEAN);

CREATE OR REPLACE FUNCTION public.acquire_scanner_cycle_or_recover(
    p_dispatcher_id TEXT,
    p_lease_seconds INTEGER DEFAULT 90,
    p_stale_cycle_seconds INTEGER DEFAULT 360,
    p_force BOOLEAN DEFAULT false
)
RETURNS TABLE (
    action TEXT,
    active_cycle_id UUID,
    queued_batches INTEGER,
    retry_batches INTEGER,
    expired_leases INTEGER,
    latest_cycle_started_at TIMESTAMPTZ,
    latest_cycle_completed_at TIMESTAMPTZ,
    latest_cycle_status TEXT
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_lock public.scanner_scheduler_lock%ROWTYPE;
    v_proc RECORD;
    v_recent RECORD;
    v_queued INTEGER := 0;
    v_retry INTEGER := 0;
    v_expired INTEGER := 0;
    v_active INTEGER := 0;
    v_failed INTEGER := 0;
    v_new_status TEXT;
    v_safe_lease INTEGER := GREATEST(15, COALESCE(p_lease_seconds, 90));
    v_safe_stale INTEGER := GREATEST(60, COALESCE(p_stale_cycle_seconds, 360));
BEGIN
    -- Guarantee the singleton lock row exists before SELECT ... INTO ... FOR UPDATE
    INSERT INTO public.scanner_scheduler_lock (lock_name)
    VALUES ('global_mtf_5m')
    ON CONFLICT (lock_name) DO NOTHING;

    SELECT ssl.* INTO v_lock
    FROM public.scanner_scheduler_lock ssl
    WHERE ssl.lock_name = 'global_mtf_5m'
    FOR UPDATE;

    -- Inspect any PROCESSING cycles and recover expired leases or abandoned cycles
    FOR v_proc IN
        SELECT sc.cycle_id, sc.started_at, sc.heartbeat_at, sc.completed_symbols
        FROM public.scanner_cycles sc
        WHERE sc.status = 'PROCESSING'
        ORDER BY sc.started_at ASC
    LOOP
        -- Close out batches whose lease expired and retries are exhausted
        UPDATE public.scanner_batches sb
        SET status = 'FAILED',
            error_message = COALESCE(sb.error_message, 'Max retries exceeded after lease expiration'),
            completed_at = v_now,
            updated_at = v_now
        WHERE sb.cycle_id = v_proc.cycle_id
          AND sb.status = 'CLAIMED'
          AND sb.locked_until < v_now
          AND sb.retry_count >= sb.max_retries;

        -- Evaluate remaining active batches
        SELECT
            COUNT(*) FILTER (WHERE sb.status = 'QUEUED')::INTEGER,
            COUNT(*) FILTER (WHERE sb.status = 'RETRY' AND sb.retry_count < sb.max_retries)::INTEGER,
            COUNT(*) FILTER (WHERE sb.status = 'CLAIMED' AND sb.locked_until < v_now AND sb.retry_count < sb.max_retries)::INTEGER,
            COUNT(*) FILTER (WHERE sb.status IN ('QUEUED', 'CLAIMED', 'RETRY'))::INTEGER,
            COUNT(*) FILTER (WHERE sb.status = 'FAILED')::INTEGER
        INTO v_queued, v_retry, v_expired, v_active, v_failed
        FROM public.scanner_batches sb
        WHERE sb.cycle_id = v_proc.cycle_id;

        IF v_active = 0 THEN
            v_new_status := CASE
                WHEN v_failed = 0 THEN 'COMPLETED'
                WHEN COALESCE(v_proc.completed_symbols, 0) > 0 THEN 'DEGRADED'
                ELSE 'FAILED'
            END;
            UPDATE public.scanner_cycles sc
            SET status = v_new_status,
                completed_at = COALESCE(sc.completed_at, v_now),
                pending_batches = 0,
                failed_batches = v_failed,
                heartbeat_at = v_now
            WHERE sc.cycle_id = v_proc.cycle_id;
        ELSIF COALESCE(v_proc.heartbeat_at, v_proc.started_at) < v_now - (v_safe_stale || ' seconds')::INTERVAL THEN
            UPDATE public.scanner_batches sb
            SET status = 'FAILED',
                error_message = COALESCE(sb.error_message, 'Cycle exceeded stale heartbeat horizon'),
                completed_at = v_now,
                updated_at = v_now
            WHERE sb.cycle_id = v_proc.cycle_id
              AND sb.status IN ('QUEUED', 'CLAIMED', 'RETRY');

            UPDATE public.scanner_cycles sc
            SET status = CASE WHEN COALESCE(sc.completed_symbols, 0) > 0 THEN 'DEGRADED' ELSE 'FAILED' END,
                completed_at = v_now,
                pending_batches = 0,
                error_summary = COALESCE(sc.error_summary, 'Interrupted cycle closed after stale timeout')
            WHERE sc.cycle_id = v_proc.cycle_id;

            INSERT INTO public.scanner_execution_logs (cycle_id, level, message, details)
            VALUES (
                v_proc.cycle_id,
                'WARN',
                'Recovered abandoned PROCESSING cycle beyond stale timeout',
                jsonb_build_object('dispatcher', p_dispatcher_id, 'stale_seconds', v_safe_stale)
            );
        ELSE
            IF v_expired > 0 THEN
                UPDATE public.scanner_batches sb
                SET status = 'RETRY',
                    next_retry_at = v_now,
                    error_message = COALESCE(sb.error_message, 'Worker lease expired; queued for retry'),
                    updated_at = v_now
                WHERE sb.cycle_id = v_proc.cycle_id
                  AND sb.status = 'CLAIMED'
                  AND sb.locked_until < v_now
                  AND sb.retry_count < sb.max_retries;
            END IF;

            IF NOT COALESCE(p_force, false) THEN
                UPDATE public.scanner_scheduler_lock ssl
                SET locked_by = p_dispatcher_id,
                    locked_at = v_now,
                    lease_expires_at = v_now + (v_safe_lease || ' seconds')::INTERVAL,
                    active_cycle_id = v_proc.cycle_id,
                    updated_at = v_now
                WHERE ssl.lock_name = 'global_mtf_5m';

                RETURN QUERY SELECT
                    'RESUME_ACTIVE'::TEXT,
                    v_proc.cycle_id,
                    v_queued,
                    (v_retry + v_expired),
                    v_expired,
                    v_proc.started_at,
                    NULL::TIMESTAMPTZ,
                    'PROCESSING'::TEXT;
                RETURN;
            END IF;
        END IF;
    END LOOP;

    -- Prevent concurrent dispatcher double-start if another dispatcher holds active non-expired lock
    IF NOT COALESCE(p_force, false)
       AND v_lock.locked_by IS NOT NULL
       AND v_lock.lease_expires_at > v_now
       AND v_lock.active_cycle_id IS NULL THEN
        RETURN QUERY SELECT
            'SKIP_LOCKED'::TEXT,
            NULL::UUID,
            0, 0, 0,
            NULL::TIMESTAMPTZ,
            NULL::TIMESTAMPTZ,
            NULL::TEXT;
        RETURN;
    END IF;

    -- Prevent duplicate cycle trigger within 210s unless p_force=true
    IF NOT COALESCE(p_force, false) THEN
        SELECT sc.cycle_id, sc.started_at, sc.completed_at, sc.status
        INTO v_recent
        FROM public.scanner_cycles sc
        ORDER BY sc.started_at DESC
        LIMIT 1;

        IF v_recent.cycle_id IS NOT NULL
           AND v_recent.status IN ('COMPLETED', 'DEGRADED')
           AND v_recent.started_at > v_now - INTERVAL '210 seconds' THEN
            RETURN QUERY SELECT
                'SKIP_RECENT'::TEXT,
                v_recent.cycle_id,
                0, 0, 0,
                v_recent.started_at,
                v_recent.completed_at,
                v_recent.status;
            RETURN;
        END IF;
    END IF;

    UPDATE public.scanner_scheduler_lock ssl
    SET locked_by = p_dispatcher_id,
        locked_at = v_now,
        lease_expires_at = v_now + (v_safe_lease || ' seconds')::INTERVAL,
        active_cycle_id = NULL,
        updated_at = v_now
    WHERE ssl.lock_name = 'global_mtf_5m';

    RETURN QUERY SELECT
        'START_NEW'::TEXT,
        NULL::UUID,
        0, 0, 0,
        NULL::TIMESTAMPTZ,
        NULL::TIMESTAMPTZ,
        NULL::TEXT;
END;
$$;

REVOKE ALL ON FUNCTION public.acquire_scanner_cycle_or_recover(TEXT, INTEGER, INTEGER, BOOLEAN) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.acquire_scanner_cycle_or_recover(TEXT, INTEGER, INTEGER, BOOLEAN) TO postgres, service_role;

-- ============================================================================
-- 3. Worker Batch RPCs (claim, heartbeat, complete)
-- ============================================================================

DROP FUNCTION IF EXISTS public.claim_scanner_batch(TEXT, INTEGER);
DROP FUNCTION IF EXISTS public.claim_scanner_batch(TEXT, INTEGER, UUID);

CREATE OR REPLACE FUNCTION public.claim_scanner_batch(
    p_worker_id TEXT,
    p_lease_seconds INTEGER DEFAULT 120,
    p_cycle_id UUID DEFAULT NULL
)
RETURNS TABLE (
    batch_id UUID,
    cycle_id UUID,
    symbols TEXT[],
    retry_count INTEGER,
    batch_index INTEGER
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_target_cycle_id UUID;
    v_batch_id UUID;
    v_cycle_id UUID;
    v_symbols TEXT[];
    v_retry_count INTEGER;
    v_batch_index INTEGER;
BEGIN
    IF p_cycle_id IS NOT NULL THEN
        SELECT sc.cycle_id INTO v_target_cycle_id
        FROM public.scanner_cycles sc
        WHERE sc.cycle_id = p_cycle_id AND sc.status = 'PROCESSING';
    ELSE
        SELECT sc.cycle_id INTO v_target_cycle_id
        FROM public.scanner_cycles sc
        WHERE sc.status = 'PROCESSING'
        ORDER BY sc.started_at ASC
        LIMIT 1;
    END IF;

    UPDATE public.scanner_batches sb
    SET status = 'FAILED',
        error_message = COALESCE(sb.error_message, 'Max retries exceeded or lease abandoned'),
        completed_at = v_now,
        updated_at = v_now
    WHERE (v_target_cycle_id IS NULL OR sb.cycle_id = v_target_cycle_id)
      AND sb.status = 'CLAIMED'
      AND sb.locked_until < v_now
      AND sb.retry_count >= sb.max_retries;

    IF v_target_cycle_id IS NULL THEN
        RETURN;
    END IF;

    SELECT sb.batch_id, sb.cycle_id, sb.symbols, sb.retry_count, sb.batch_index
    INTO v_batch_id, v_cycle_id, v_symbols, v_retry_count, v_batch_index
    FROM public.scanner_batches sb
    WHERE sb.cycle_id = v_target_cycle_id
      AND (
          sb.status = 'QUEUED'
          OR (sb.status = 'RETRY' AND sb.next_retry_at <= v_now)
          OR (sb.status = 'CLAIMED' AND sb.locked_until < v_now)
      )
      AND sb.retry_count < sb.max_retries
    ORDER BY sb.batch_index ASC, sb.created_at ASC
    FOR UPDATE SKIP LOCKED
    LIMIT 1;

    IF v_batch_id IS NOT NULL THEN
        UPDATE public.scanner_batches sb
        SET status = 'CLAIMED',
            worker_id = p_worker_id,
            started_at = COALESCE(sb.started_at, v_now),
            heartbeat_at = v_now,
            locked_until = v_now + (GREATEST(15, COALESCE(p_lease_seconds, 120)) || ' seconds')::INTERVAL,
            retry_count = v_retry_count + 1,
            updated_at = v_now
        WHERE sb.batch_id = v_batch_id;

        UPDATE public.scanner_cycles sc
        SET heartbeat_at = v_now
        WHERE sc.cycle_id = v_cycle_id;

        RETURN QUERY SELECT v_batch_id, v_cycle_id, v_symbols, v_retry_count, v_batch_index;
    END IF;
END;
$$;

REVOKE ALL ON FUNCTION public.claim_scanner_batch(TEXT, INTEGER, UUID) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.claim_scanner_batch(TEXT, INTEGER, UUID) TO postgres, service_role;

CREATE OR REPLACE FUNCTION public.heartbeat_scanner_batch(
    p_batch_id UUID,
    p_worker_id TEXT,
    p_lease_seconds INTEGER DEFAULT 120
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_cycle_id UUID;
BEGIN
    UPDATE public.scanner_batches sb
    SET heartbeat_at = v_now,
        locked_until = v_now + (GREATEST(15, COALESCE(p_lease_seconds, 120)) || ' seconds')::INTERVAL,
        updated_at = v_now
    WHERE sb.batch_id = p_batch_id
      AND sb.worker_id = p_worker_id
      AND sb.status = 'CLAIMED'
    RETURNING sb.cycle_id INTO v_cycle_id;

    IF v_cycle_id IS NULL THEN
        RETURN FALSE;
    END IF;

    UPDATE public.scanner_cycles sc
    SET heartbeat_at = v_now
    WHERE sc.cycle_id = v_cycle_id;

    RETURN TRUE;
END;
$$;

REVOKE ALL ON FUNCTION public.heartbeat_scanner_batch(UUID, TEXT, INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.heartbeat_scanner_batch(UUID, TEXT, INTEGER) TO postgres, service_role;

DROP FUNCTION IF EXISTS public.complete_scanner_batch(UUID, INTEGER, INTEGER, TEXT);
DROP FUNCTION IF EXISTS public.complete_scanner_batch(UUID, INTEGER, INTEGER, TEXT, INTEGER);

CREATE OR REPLACE FUNCTION public.complete_scanner_batch(
    p_batch_id UUID,
    p_success_count INTEGER,
    p_failed_count INTEGER,
    p_error_message TEXT DEFAULT NULL,
    p_retry_backoff_seconds INTEGER DEFAULT 30
)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_batch public.scanner_batches%ROWTYPE;
    v_new_batch_status TEXT;
    v_completed_batches INTEGER := 0;
    v_failed_batches INTEGER := 0;
    v_pending_batches INTEGER := 0;
    v_sum_success INTEGER := 0;
    v_sum_failed INTEGER := 0;
    v_cycle_status TEXT;
BEGIN
    SELECT sb.* INTO v_batch
    FROM public.scanner_batches sb
    WHERE sb.batch_id = p_batch_id
    FOR UPDATE;

    IF v_batch.batch_id IS NULL THEN
        RETURN;
    END IF;

    IF v_batch.status IN ('COMPLETED', 'FAILED') THEN
        RETURN;
    END IF;

    IF p_failed_count > 0 AND p_success_count = 0 AND v_batch.retry_count < v_batch.max_retries THEN
        v_new_batch_status := 'RETRY';
    ELSIF p_failed_count > 0 AND p_success_count = 0 THEN
        v_new_batch_status := 'FAILED';
    ELSE
        v_new_batch_status := 'COMPLETED';
    END IF;

    UPDATE public.scanner_batches sb
    SET status = v_new_batch_status,
        success_count = p_success_count,
        failed_count = p_failed_count,
        error_message = p_error_message,
        heartbeat_at = v_now,
        completed_at = CASE WHEN v_new_batch_status IN ('COMPLETED', 'FAILED') THEN v_now ELSE NULL END,
        next_retry_at = CASE
            WHEN v_new_batch_status = 'RETRY' THEN v_now + (
                LEAST(300, GREATEST(5, (COALESCE(p_retry_backoff_seconds, 30) * POWER(2, GREATEST(0, v_batch.retry_count - 1)))::INTEGER))
                || ' seconds'
            )::INTERVAL
            ELSE sb.next_retry_at
        END,
        updated_at = v_now
    WHERE sb.batch_id = p_batch_id;

    SELECT
        COUNT(*) FILTER (WHERE sb.status = 'COMPLETED')::INTEGER,
        COUNT(*) FILTER (WHERE sb.status = 'FAILED')::INTEGER,
        COUNT(*) FILTER (WHERE sb.status IN ('QUEUED', 'CLAIMED', 'RETRY'))::INTEGER,
        COALESCE(SUM(sb.success_count) FILTER (WHERE sb.status IN ('COMPLETED', 'FAILED')), 0)::INTEGER,
        COALESCE(SUM(sb.failed_count) FILTER (WHERE sb.status IN ('COMPLETED', 'FAILED')), 0)::INTEGER
    INTO v_completed_batches, v_failed_batches, v_pending_batches, v_sum_success, v_sum_failed
    FROM public.scanner_batches sb
    WHERE sb.cycle_id = v_batch.cycle_id;

    IF v_pending_batches = 0 THEN
        v_cycle_status := CASE
            WHEN v_failed_batches = 0 AND v_sum_failed = 0 THEN 'COMPLETED'
            WHEN v_sum_success > 0 OR v_completed_batches > 0 THEN 'DEGRADED'
            ELSE 'FAILED'
        END;

        UPDATE public.scanner_cycles sc
        SET completed_symbols = v_sum_success,
            failed_symbols = v_sum_failed,
            completed_batches = v_completed_batches,
            failed_batches = v_failed_batches,
            pending_batches = 0,
            heartbeat_at = v_now,
            status = v_cycle_status,
            completed_at = v_now,
            error_summary = CASE
                WHEN v_sum_failed > 0 OR v_failed_batches > 0
                    THEN COALESCE(p_error_message, format('%s symbol errors across %s failed batches', v_sum_failed, v_failed_batches))
                ELSE NULL
            END
        WHERE sc.cycle_id = v_batch.cycle_id;

        UPDATE public.scanner_scheduler_lock ssl
        SET active_cycle_id = NULL,
            locked_by = NULL,
            lease_expires_at = NULL,
            updated_at = v_now
        WHERE ssl.lock_name = 'global_mtf_5m'
          AND ssl.active_cycle_id = v_batch.cycle_id;
    ELSE
        UPDATE public.scanner_cycles sc
        SET completed_symbols = v_sum_success,
            failed_symbols = v_sum_failed,
            completed_batches = v_completed_batches,
            failed_batches = v_failed_batches,
            pending_batches = v_pending_batches,
            heartbeat_at = v_now
        WHERE sc.cycle_id = v_batch.cycle_id;
    END IF;
END;
$$;

REVOKE ALL ON FUNCTION public.complete_scanner_batch(UUID, INTEGER, INTEGER, TEXT, INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.complete_scanner_batch(UUID, INTEGER, INTEGER, TEXT, INTEGER) TO postgres, service_role;

-- ============================================================================
-- 4. Signal Expiry, Outbox Enqueue & Hardened Device Token RPCs
-- ============================================================================

CREATE OR REPLACE FUNCTION public.upsert_fcm_device_token(
    p_device_id TEXT,
    p_fcm_token TEXT,
    p_platform TEXT DEFAULT 'android',
    p_app_id TEXT DEFAULT NULL,
    p_app_version TEXT DEFAULT NULL,
    p_notifications_enabled BOOLEAN DEFAULT true,
    p_user_id UUID DEFAULT NULL
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_device_id TEXT := btrim(COALESCE(p_device_id, ''));
    v_fcm_token TEXT := btrim(COALESCE(p_fcm_token, ''));
    v_caller_role TEXT := COALESCE(auth.role(), '');
    v_effective_user_id UUID;
    v_existing_user_id UUID;
BEGIN
    IF v_device_id = '' OR v_device_id !~ '^[A-Za-z0-9._:-]{8,128}$' THEN
        RAISE EXCEPTION 'Invalid device_id format' USING ERRCODE = '22023';
    END IF;
    IF length(v_fcm_token) < 10 OR length(v_fcm_token) > 4096 THEN
        RAISE EXCEPTION 'Invalid fcm_token length' USING ERRCODE = '22023';
    END IF;

    IF v_caller_role = 'service_role' THEN
        v_effective_user_id := p_user_id;
    ELSE
        v_effective_user_id := auth.uid();
        IF p_user_id IS NOT NULL AND v_effective_user_id IS DISTINCT FROM p_user_id THEN
            RAISE EXCEPTION 'Forbidden: caller cannot bind device token to another user_id' USING ERRCODE = '42501';
        END IF;
    END IF;

    SELECT tok.user_id INTO v_existing_user_id
    FROM public.fcm_device_tokens tok
    WHERE tok.device_id = v_device_id
    FOR UPDATE;

    IF FOUND AND v_caller_role <> 'service_role' AND v_existing_user_id IS NOT NULL AND auth.uid() IS DISTINCT FROM v_existing_user_id THEN
        RAISE EXCEPTION 'Forbidden: device_id is owned by another user' USING ERRCODE = '42501';
    END IF;

    INSERT INTO public.fcm_device_tokens (
        device_id,
        user_id,
        fcm_token,
        platform,
        app_id,
        app_version,
        notifications_enabled,
        updated_at
    )
    VALUES (
        v_device_id,
        v_effective_user_id,
        v_fcm_token,
        COALESCE(NULLIF(btrim(p_platform), ''), 'android'),
        NULLIF(btrim(p_app_id), ''),
        NULLIF(btrim(p_app_version), ''),
        COALESCE(p_notifications_enabled, true),
        timezone('utc'::text, now())
    )
    ON CONFLICT (device_id) DO UPDATE
    SET user_id = COALESCE(EXCLUDED.user_id, public.fcm_device_tokens.user_id),
        fcm_token = EXCLUDED.fcm_token,
        platform = EXCLUDED.platform,
        app_id = COALESCE(EXCLUDED.app_id, public.fcm_device_tokens.app_id),
        app_version = COALESCE(EXCLUDED.app_version, public.fcm_device_tokens.app_version),
        notifications_enabled = EXCLUDED.notifications_enabled,
        updated_at = timezone('utc'::text, now());

    RETURN TRUE;
END;
$$;

REVOKE ALL ON FUNCTION public.upsert_fcm_device_token(TEXT, TEXT, TEXT, TEXT, TEXT, BOOLEAN, UUID) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.upsert_fcm_device_token(TEXT, TEXT, TEXT, TEXT, TEXT, BOOLEAN, UUID) TO anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION public.expire_overdue_trading_signals(
    p_now_ms BIGINT DEFAULT NULL
)
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_now_ms BIGINT := COALESCE(p_now_ms, (EXTRACT(EPOCH FROM timezone('utc'::text, now())) * 1000.0)::BIGINT);
    v_now_ts TIMESTAMPTZ := to_timestamp(v_now_ms / 1000.0);
    v_updated INTEGER := 0;
BEGIN
    UPDATE public.trading_signals ts
    SET lifecycle_status = 'EXPIRED',
        expired_at = COALESCE(ts.expired_at, v_now_ts),
        updated_at = timezone('utc'::text, now())
    WHERE ts.lifecycle_status = 'ACTIVE'
      AND ts.expires_at_ms > 0
      AND ts.expires_at_ms <= v_now_ms;

    GET DIAGNOSTICS v_updated = ROW_COUNT;
    RETURN v_updated;
END;
$$;

-- Privileged state-mutating expiry sweep: restricted strictly to postgres & service_role
REVOKE ALL ON FUNCTION public.expire_overdue_trading_signals(BIGINT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.expire_overdue_trading_signals(BIGINT) TO postgres, service_role;

CREATE OR REPLACE FUNCTION public.enqueue_signal_outbox_events(
    p_signal_ids UUID[]
)
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_inserted INTEGER := 0;
BEGIN
    IF p_signal_ids IS NULL OR array_length(p_signal_ids, 1) IS NULL THEN
        RETURN 0;
    END IF;

    PERFORM public.expire_overdue_trading_signals();

    INSERT INTO public.notification_outbox (signal_id, device_id, status, expires_at)
    SELECT
        ts.signal_id,
        tok.device_id,
        'PENDING',
        to_timestamp(ts.expires_at_ms / 1000.0)
    FROM public.trading_signals ts
    CROSS JOIN public.fcm_device_tokens tok
    WHERE ts.signal_id = ANY(p_signal_ids)
      AND ts.lifecycle_status = 'ACTIVE'
      AND ts.expires_at_ms > EXTRACT(EPOCH FROM timezone('utc'::text, now())) * 1000.0
      AND tok.notifications_enabled = true
      AND coalesce(tok.fcm_token, '') <> ''
    ON CONFLICT (signal_id, device_id) DO NOTHING;

    GET DIAGNOSTICS v_inserted = ROW_COUNT;
    RETURN v_inserted;
END;
$$;

REVOKE ALL ON FUNCTION public.enqueue_signal_outbox_events(UUID[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.enqueue_signal_outbox_events(UUID[]) TO postgres, service_role;

-- ============================================================================
-- 5. Client-Safe Sync, Ack, Health & Privileged Stall Recovery RPCs
-- ============================================================================

DROP FUNCTION IF EXISTS public.sync_cloud_signals_cursor(TEXT, TIMESTAMPTZ, UUID, INTEGER);

CREATE OR REPLACE FUNCTION public.sync_cloud_signals_cursor(
    p_device_id TEXT DEFAULT NULL,
    p_after_created_at TIMESTAMPTZ DEFAULT NULL,
    p_after_signal_id UUID DEFAULT NULL,
    p_limit INTEGER DEFAULT 100
)
RETURNS TABLE (
    signal_id UUID,
    symbol TEXT,
    direction TEXT,
    entry_timeframe TEXT,
    entry_price NUMERIC,
    entry_zone_low NUMERIC,
    entry_zone_high NUMERIC,
    stop_loss NUMERIC,
    tp1 NUMERIC,
    tp2 NUMERIC,
    tp3 NUMERIC,
    net_rr_tp1 NUMERIC,
    net_rr_tp2 NUMERIC,
    confidence_score INTEGER,
    signal_quality TEXT,
    regime TEXT,
    engine_version TEXT,
    signal_reason TEXT,
    invalidation_condition TEXT,
    score_summary TEXT,
    timeframe_summary JSONB,
    elliott_wave_summary JSONB,
    elliott_ai_insight JSONB,
    institutional_ai_summary JSONB,
    ai_decision_status TEXT,
    ai_final_decision TEXT,
    candle_confirmation_time_ms BIGINT,
    expires_at_ms BIGINT,
    lifecycle_status TEXT,
    expired_at TIMESTAMPTZ,
    invalidated_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ,
    outbox_event_id UUID,
    outbox_status TEXT
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_safe_limit INTEGER := LEAST(GREATEST(COALESCE(p_limit, 100), 1), 500);
    v_clean_device_id TEXT := NULLIF(btrim(COALESCE(p_device_id, '')), '');
    v_caller_role TEXT := COALESCE(auth.role(), '');
    v_can_read_outbox BOOLEAN := FALSE;
BEGIN
    -- Global confirmed trading_signals sync is intentionally readable to Android clients.
    -- Device-specific notification_outbox metadata is strictly gated by device registration & user_id ownership.
    IF v_clean_device_id IS NOT NULL AND v_clean_device_id ~ '^[A-Za-z0-9._:-]{8,128}$' THEN
        IF v_caller_role = 'service_role' THEN
            v_can_read_outbox := TRUE;
        ELSE
            v_can_read_outbox := EXISTS (
                SELECT 1
                FROM public.fcm_device_tokens tok
                WHERE tok.device_id = v_clean_device_id
                  AND (tok.user_id IS NULL OR tok.user_id = auth.uid())
            );
        END IF;
    END IF;

    RETURN QUERY
    SELECT
        ts.signal_id,
        ts.symbol,
        ts.direction,
        ts.entry_timeframe,
        ts.entry_price,
        ts.entry_zone_low,
        ts.entry_zone_high,
        ts.stop_loss,
        ts.tp1,
        ts.tp2,
        ts.tp3,
        ts.net_rr_tp1,
        ts.net_rr_tp2,
        ts.confidence_score,
        ts.signal_quality,
        ts.regime,
        ts.engine_version,
        ts.signal_reason,
        ts.invalidation_condition,
        ts.score_summary,
        ts.timeframe_summary,
        ts.elliott_wave_summary,
        ts.elliott_ai_insight,
        ts.institutional_ai_summary,
        ts.ai_decision_status,
        ts.ai_final_decision,
        ts.candle_confirmation_time_ms,
        ts.expires_at_ms,
        ts.lifecycle_status,
        ts.expired_at,
        ts.invalidated_at,
        ts.completed_at,
        ts.updated_at,
        ts.created_at,
        CASE WHEN v_can_read_outbox THEN ob.event_id ELSE NULL END AS outbox_event_id,
        CASE WHEN v_can_read_outbox THEN ob.status ELSE NULL END AS outbox_status
    FROM public.trading_signals ts
    LEFT JOIN public.notification_outbox ob
        ON v_can_read_outbox
       AND ob.signal_id = ts.signal_id
       AND ob.device_id = v_clean_device_id
    WHERE (
        p_after_created_at IS NULL
        OR ts.created_at > p_after_created_at
        OR (
            ts.created_at = p_after_created_at
            AND p_after_signal_id IS NOT NULL
            AND ts.signal_id > p_after_signal_id
        )
    )
    ORDER BY ts.created_at ASC, ts.signal_id ASC
    LIMIT v_safe_limit;
END;
$$;

REVOKE ALL ON FUNCTION public.sync_cloud_signals_cursor(TEXT, TIMESTAMPTZ, UUID, INTEGER) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.sync_cloud_signals_cursor(TEXT, TIMESTAMPTZ, UUID, INTEGER) TO anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION public.ack_notification_outbox(
    p_device_id TEXT,
    p_event_ids UUID[],
    p_status TEXT
)
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_clean_device_id TEXT := btrim(COALESCE(p_device_id, ''));
    v_caller_role TEXT := COALESCE(auth.role(), '');
    v_token_user_id UUID;
    v_updated INTEGER := 0;
BEGIN
    IF v_clean_device_id = '' OR v_clean_device_id !~ '^[A-Za-z0-9._:-]{8,128}$' THEN
        RAISE EXCEPTION 'Invalid device_id format' USING ERRCODE = '22023';
    END IF;
    IF p_event_ids IS NULL OR array_length(p_event_ids, 1) IS NULL THEN
        RETURN 0;
    END IF;
    IF array_length(p_event_ids, 1) > 250 THEN
        RAISE EXCEPTION 'Too many event_ids in single ack batch (max 250)' USING ERRCODE = '22023';
    END IF;
    IF p_status NOT IN ('DELIVERED', 'ACKNOWLEDGED') THEN
        RAISE EXCEPTION 'Invalid client ack status: %', p_status USING ERRCODE = '22023';
    END IF;

    SELECT tok.user_id INTO v_token_user_id
    FROM public.fcm_device_tokens tok
    WHERE tok.device_id = v_clean_device_id;

    IF NOT FOUND THEN
        RETURN 0;
    END IF;

    -- Enforce user ownership when device token is bound to an authenticated user_id
    IF v_caller_role <> 'service_role' AND v_token_user_id IS NOT NULL AND auth.uid() IS DISTINCT FROM v_token_user_id THEN
        RAISE EXCEPTION 'Forbidden: notification outbox ownership mismatch for device %', v_clean_device_id USING ERRCODE = '42501';
    END IF;

    -- Reject attempts to acknowledge another device's outbox events
    IF v_caller_role <> 'service_role' AND EXISTS (
        SELECT 1
        FROM public.notification_outbox ob
        WHERE ob.event_id = ANY(p_event_ids)
          AND ob.device_id <> v_clean_device_id
    ) THEN
        RAISE EXCEPTION 'Forbidden: cross-device notification outbox acknowledgment rejected' USING ERRCODE = '42501';
    END IF;

    UPDATE public.notification_outbox ob
    SET status = CASE
            WHEN ob.status = 'ACKNOWLEDGED' THEN 'ACKNOWLEDGED'
            WHEN p_status = 'ACKNOWLEDGED' THEN 'ACKNOWLEDGED'
            WHEN ob.status IN ('PENDING', 'SENDING', 'SENT', 'RETRY', 'EXPIRED', 'FAILED') THEN 'DELIVERED'
            ELSE ob.status
        END,
        delivered_at = COALESCE(ob.delivered_at, v_now),
        acknowledged_at = CASE WHEN p_status = 'ACKNOWLEDGED' THEN COALESCE(ob.acknowledged_at, v_now) ELSE ob.acknowledged_at END,
        updated_at = v_now
    WHERE ob.device_id = v_clean_device_id
      AND ob.event_id = ANY(p_event_ids);

    GET DIAGNOSTICS v_updated = ROW_COUNT;
    RETURN v_updated;
END;
$$;

REVOKE ALL ON FUNCTION public.ack_notification_outbox(TEXT, UUID[], TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.ack_notification_outbox(TEXT, UUID[], TEXT) TO anon, authenticated, service_role;

DROP FUNCTION IF EXISTS public.get_scanner_health_summary();

CREATE OR REPLACE FUNCTION public.get_scanner_health_summary()
RETURNS TABLE (
    health_status TEXT,
    latest_cycle_id UUID,
    latest_cycle_status TEXT,
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    heartbeat_at TIMESTAMPTZ,
    total_symbols INTEGER,
    completed_symbols INTEGER,
    failed_symbols INTEGER,
    total_batches INTEGER,
    completed_batches INTEGER,
    failed_batches INTEGER,
    pending_batches INTEGER,
    active_symbol_count INTEGER,
    active_device_count INTEGER,
    outbox_pending_count INTEGER,
    outbox_sent_count INTEGER,
    outbox_delivered_count INTEGER,
    outbox_failed_count INTEGER,
    server_now TIMESTAMPTZ
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_latest public.scanner_cycles%ROWTYPE;
    v_active_symbols INTEGER := 0;
    v_active_devices INTEGER := 0;
    v_ob_pending INTEGER := 0;
    v_ob_sent INTEGER := 0;
    v_ob_delivered INTEGER := 0;
    v_ob_failed INTEGER := 0;
    v_health TEXT := 'STALLED';
BEGIN
    SELECT sc.* INTO v_latest
    FROM public.scanner_cycles sc
    ORDER BY sc.started_at DESC
    LIMIT 1;

    SELECT COUNT(*)::INTEGER INTO v_active_symbols
    FROM public.scanner_symbols ss
    WHERE ss.is_active = true;

    SELECT COUNT(*)::INTEGER INTO v_active_devices
    FROM public.fcm_device_tokens tok
    WHERE tok.notifications_enabled = true;

    SELECT
        COUNT(*) FILTER (WHERE ob.status IN ('PENDING', 'RETRY', 'SENDING'))::INTEGER,
        COUNT(*) FILTER (WHERE ob.status = 'SENT')::INTEGER,
        COUNT(*) FILTER (WHERE ob.status IN ('DELIVERED', 'ACKNOWLEDGED'))::INTEGER,
        COUNT(*) FILTER (WHERE ob.status = 'FAILED')::INTEGER
    INTO v_ob_pending, v_ob_sent, v_ob_delivered, v_ob_failed
    FROM public.notification_outbox ob
    WHERE ob.created_at > v_now - INTERVAL '24 hours';

    IF v_latest.cycle_id IS NULL THEN
        v_health := 'STALLED';
    ELSIF v_latest.status = 'PROCESSING' THEN
        IF COALESCE(v_latest.heartbeat_at, v_latest.started_at) < v_now - INTERVAL '6 minutes' THEN
            v_health := 'STALLED';
        ELSE
            v_health := 'PROCESSING';
        END IF;
    ELSIF v_latest.status = 'FAILED' THEN
        v_health := 'FAILED';
    ELSIF v_latest.started_at < v_now - INTERVAL '12 minutes' THEN
        v_health := 'STALLED';
    ELSIF v_latest.status = 'DEGRADED' OR COALESCE(v_latest.failed_symbols, 0) > 0 OR COALESCE(v_latest.failed_batches, 0) > 0 THEN
        v_health := 'DEGRADED';
    ELSE
        v_health := 'RUNNING';
    END IF;

    RETURN QUERY SELECT
        v_health,
        v_latest.cycle_id,
        v_latest.status,
        v_latest.started_at,
        v_latest.completed_at,
        v_latest.heartbeat_at,
        COALESCE(v_latest.total_symbols, 0),
        COALESCE(v_latest.completed_symbols, 0),
        COALESCE(v_latest.failed_symbols, 0),
        COALESCE(v_latest.total_batches, 0),
        COALESCE(v_latest.completed_batches, 0),
        COALESCE(v_latest.failed_batches, 0),
        COALESCE(v_latest.pending_batches, 0),
        v_active_symbols,
        v_active_devices,
        v_ob_pending,
        v_ob_sent,
        v_ob_delivered,
        v_ob_failed,
        v_now;
END;
$$;

-- Read-only aggregate telemetry summary (no PII/tokens returned) for Android Cloud Scanner screen
REVOKE ALL ON FUNCTION public.get_scanner_health_summary() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_scanner_health_summary() TO anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION public.recover_stalled_scanner_cycle()
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_stalled_id UUID;
    v_count INTEGER := 0;
    v_lock_released INTEGER := 0;
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
BEGIN
    FOR v_stalled_id IN
        SELECT sc.cycle_id
        FROM public.scanner_cycles sc
        WHERE sc.status = 'PROCESSING'
          AND COALESCE(sc.heartbeat_at, sc.started_at) < v_now - INTERVAL '6 minutes'
    LOOP
        UPDATE public.scanner_cycles sc
        SET status = CASE WHEN COALESCE(sc.completed_symbols, 0) > 0 THEN 'DEGRADED' ELSE 'FAILED' END,
            completed_at = v_now,
            pending_batches = 0,
            error_summary = COALESCE(sc.error_summary, 'Auto-recovered stalled cycle by privileged server maintenance')
        WHERE sc.cycle_id = v_stalled_id;

        UPDATE public.scanner_batches sb
        SET status = 'FAILED',
            error_message = COALESCE(sb.error_message, 'Batch timed out in stalled cycle'),
            completed_at = COALESCE(sb.completed_at, v_now),
            updated_at = v_now
        WHERE sb.cycle_id = v_stalled_id
          AND sb.status IN ('QUEUED', 'CLAIMED', 'RETRY');

        v_count := v_count + 1;
    END LOOP;

    -- Release scheduler lock ONLY if cycles were recovered, lock lease expired, or active_cycle_id is orphaned
    UPDATE public.scanner_scheduler_lock ssl
    SET locked_by = NULL,
        lease_expires_at = NULL,
        active_cycle_id = NULL,
        updated_at = v_now
    WHERE ssl.lock_name = 'global_mtf_5m'
      AND (
          v_count > 0
          OR (ssl.active_cycle_id IS NULL AND ssl.lease_expires_at IS NOT NULL AND ssl.lease_expires_at <= v_now)
          OR (
              ssl.active_cycle_id IS NOT NULL
              AND NOT EXISTS (
                  SELECT 1 FROM public.scanner_cycles sc
                  WHERE sc.cycle_id = ssl.active_cycle_id AND sc.status = 'PROCESSING'
              )
          )
      );

    GET DIAGNOSTICS v_lock_released = ROW_COUNT;

    RETURN jsonb_build_object(
        'recovered_cycles', v_count,
        'lock_released', v_lock_released > 0,
        'recovered_at', v_now
    );
END;
$$;

-- Privileged global lock & cycle state mutator: strictly restricted to postgres & service_role
REVOKE ALL ON FUNCTION public.recover_stalled_scanner_cycle() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.recover_stalled_scanner_cycle() TO postgres, service_role;

DROP FUNCTION IF EXISTS public.sync_signal_lifecycle_updates(TIMESTAMPTZ);

CREATE OR REPLACE FUNCTION public.sync_signal_lifecycle_updates(
    p_since_updated_at TIMESTAMPTZ
)
RETURNS TABLE (
    signal_id UUID,
    lifecycle_status TEXT,
    expired_at TIMESTAMPTZ,
    invalidated_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
    RETURN QUERY
    SELECT
        ts.signal_id,
        ts.lifecycle_status,
        ts.expired_at,
        ts.invalidated_at,
        ts.completed_at,
        ts.updated_at
    FROM public.trading_signals ts
    WHERE ts.updated_at > p_since_updated_at
    ORDER BY ts.updated_at ASC
    LIMIT 250;
END;
$$;

-- Read-only global signal lifecycle feed matching public trading_signals SELECT policy
REVOKE ALL ON FUNCTION public.sync_signal_lifecycle_updates(TIMESTAMPTZ) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.sync_signal_lifecycle_updates(TIMESTAMPTZ) TO anon, authenticated, service_role;

-- ============================================================================
-- 6. Hardened pg_cron + pg_net Observability & HTTP Response Reconciliation
-- ============================================================================

CREATE TABLE IF NOT EXISTS public.cron_http_dispatch_log (
    dispatch_id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    job_name TEXT NOT NULL,
    target_function TEXT NOT NULL,
    pg_net_request_id BIGINT,
    request_status TEXT NOT NULL DEFAULT 'PENDING' CHECK (
        request_status IN ('PENDING', 'SUCCEEDED', 'HTTP_ERROR', 'TIMEOUT_OR_NET_ERROR', 'SKIPPED', 'SQL_ERROR')
    ),
    http_status_code INTEGER,
    response_snippet TEXT,
    reconciled_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_cron_http_dispatch_pending
    ON public.cron_http_dispatch_log(request_status, created_at DESC);

ALTER TABLE public.cron_http_dispatch_log ENABLE ROW LEVEL SECURITY;

DO $$ BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_policies
        WHERE schemaname = 'public' AND tablename = 'cron_http_dispatch_log'
          AND policyname = 'Allow service role full access on cron http dispatch log'
    ) THEN
        CREATE POLICY "Allow service role full access on cron http dispatch log"
            ON public.cron_http_dispatch_log
            USING (auth.role() = 'service_role')
            WITH CHECK (auth.role() = 'service_role');
    END IF;
END $$;

CREATE OR REPLACE FUNCTION public.reconcile_cron_http_responses()
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, net, cron, pg_temp
AS $$
DECLARE
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_row RECORD;
    v_resp RECORD;
    v_cron_err RECORD;
    v_reconciled INTEGER := 0;
    v_failures INTEGER := 0;
BEGIN
    FOR v_row IN
        SELECT d.dispatch_id, d.job_name, d.target_function, d.pg_net_request_id, d.created_at
        FROM public.cron_http_dispatch_log d
        WHERE d.request_status = 'PENDING'
          AND d.pg_net_request_id IS NOT NULL
        ORDER BY d.created_at ASC
        LIMIT 50
    LOOP
        SELECT r.status_code, left(COALESCE(r.content, r.error_msg, ''), 300) AS body_snippet, r.timed_out, r.error_msg
        INTO v_resp
        FROM net._http_response r
        WHERE r.id = v_row.pg_net_request_id
        LIMIT 1;

        IF FOUND THEN
            IF COALESCE(v_resp.timed_out, false) OR v_resp.status_code IS NULL THEN
                UPDATE public.cron_http_dispatch_log d
                SET request_status = 'TIMEOUT_OR_NET_ERROR',
                    http_status_code = v_resp.status_code,
                    response_snippet = COALESCE(NULLIF(v_resp.error_msg, ''), v_resp.body_snippet, 'pg_net timeout or network failure'),
                    reconciled_at = v_now
                WHERE d.dispatch_id = v_row.dispatch_id;

                INSERT INTO public.scanner_execution_logs (level, message, details)
                VALUES (
                    'ERROR',
                    format('pg_cron HTTP dispatch to %s timed out or failed (req_id=%s)', v_row.target_function, v_row.pg_net_request_id),
                    jsonb_build_object(
                        'jobName', v_row.job_name,
                        'targetFunction', v_row.target_function,
                        'pgNetRequestId', v_row.pg_net_request_id,
                        'timedOut', v_resp.timed_out,
                        'errorMsg', v_resp.error_msg
                    )
                );
                v_failures := v_failures + 1;
            ELSIF v_resp.status_code >= 400 THEN
                UPDATE public.cron_http_dispatch_log d
                SET request_status = 'HTTP_ERROR',
                    http_status_code = v_resp.status_code,
                    response_snippet = v_resp.body_snippet,
                    reconciled_at = v_now
                WHERE d.dispatch_id = v_row.dispatch_id;

                INSERT INTO public.scanner_execution_logs (level, message, details)
                VALUES (
                    'ERROR',
                    format('pg_cron HTTP dispatch to %s returned HTTP %s', v_row.target_function, v_resp.status_code),
                    jsonb_build_object(
                        'jobName', v_row.job_name,
                        'targetFunction', v_row.target_function,
                        'pgNetRequestId', v_row.pg_net_request_id,
                        'httpStatus', v_resp.status_code,
                        'responseSnippet', v_resp.body_snippet
                    )
                );
                v_failures := v_failures + 1;
            ELSE
                UPDATE public.cron_http_dispatch_log d
                SET request_status = 'SUCCEEDED',
                    http_status_code = v_resp.status_code,
                    response_snippet = v_resp.body_snippet,
                    reconciled_at = v_now
                WHERE d.dispatch_id = v_row.dispatch_id;
            END IF;
            v_reconciled := v_reconciled + 1;
        ELSIF v_row.created_at < v_now - INTERVAL '45 seconds' THEN
            UPDATE public.cron_http_dispatch_log d
            SET request_status = 'TIMEOUT_OR_NET_ERROR',
                response_snippet = 'No net._http_response recorded within 45s window',
                reconciled_at = v_now
            WHERE d.dispatch_id = v_row.dispatch_id;

            INSERT INTO public.scanner_execution_logs (level, message, details)
            VALUES (
                'WARN',
                format('pg_cron HTTP dispatch to %s had no net._http_response after 45s (req_id=%s)', v_row.target_function, v_row.pg_net_request_id),
                jsonb_build_object(
                    'jobName', v_row.job_name,
                    'targetFunction', v_row.target_function,
                    'pgNetRequestId', v_row.pg_net_request_id
                )
            );
            v_reconciled := v_reconciled + 1;
            v_failures := v_failures + 1;
        END IF;
    END LOOP;

    -- Check recent pg_cron SQL execution failures in cron.job_run_details
    FOR v_cron_err IN
        SELECT j.jobname, rd.runid, rd.status, rd.return_message, rd.start_time
        FROM cron.job_run_details rd
        JOIN cron.job j ON j.jobid = rd.jobid
        WHERE j.jobname IN ('futurespulse-scanner-5m', 'futurespulse-outbox-retry-2m')
          AND rd.status = 'failed'
          AND rd.start_time > v_now - INTERVAL '30 minutes'
          AND NOT EXISTS (
              SELECT 1 FROM public.scanner_execution_logs sel
              WHERE sel.details ->> 'cronRunId' = rd.runid::TEXT
          )
    LOOP
        INSERT INTO public.scanner_execution_logs (level, message, details)
        VALUES (
            'ERROR',
            format('pg_cron SQL job %s failed (runid=%s)', v_cron_err.jobname, v_cron_err.runid),
            jsonb_build_object(
                'cronRunId', v_cron_err.runid::TEXT,
                'jobName', v_cron_err.jobname,
                'status', v_cron_err.status,
                'returnMessage', left(COALESCE(v_cron_err.return_message, ''), 300),
                'startTime', v_cron_err.start_time
            )
        );
        v_failures := v_failures + 1;
    END LOOP;

    RETURN jsonb_build_object(
        'reconciled_count', v_reconciled,
        'failure_count', v_failures,
        'reconciled_at', v_now
    );
EXCEPTION WHEN OTHERS THEN
    RETURN jsonb_build_object(
        'reconciled_count', v_reconciled,
        'failure_count', v_failures,
        'error', SQLERRM
    );
END;
$$;

REVOKE ALL ON FUNCTION public.reconcile_cron_http_responses() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.reconcile_cron_http_responses() TO postgres, service_role;

CREATE OR REPLACE FUNCTION public.get_cron_execution_diagnostics(
    p_limit INTEGER DEFAULT 25
)
RETURNS TABLE (
    dispatch_id UUID,
    job_name TEXT,
    target_function TEXT,
    pg_net_request_id BIGINT,
    request_status TEXT,
    http_status_code INTEGER,
    response_snippet TEXT,
    reconciled_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_safe_limit INTEGER := LEAST(GREATEST(COALESCE(p_limit, 25), 1), 100);
BEGIN
    PERFORM public.reconcile_cron_http_responses();

    RETURN QUERY
    SELECT
        d.dispatch_id,
        d.job_name,
        d.target_function,
        d.pg_net_request_id,
        d.request_status,
        d.http_status_code,
        d.response_snippet,
        d.reconciled_at,
        d.created_at
    FROM public.cron_http_dispatch_log d
    ORDER BY d.created_at DESC
    LIMIT v_safe_limit;
END;
$$;

REVOKE ALL ON FUNCTION public.get_cron_execution_diagnostics(INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.get_cron_execution_diagnostics(INTEGER) TO postgres, service_role;

CREATE OR REPLACE FUNCTION public.trigger_scanner_dispatcher()
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, vault, net, pg_temp
AS $$
DECLARE
    v_supabase_url TEXT;
    v_service_role_key TEXT;
    v_headers JSONB;
    v_request_id BIGINT;
BEGIN
    -- Reconcile previous pg_net HTTP status codes & cron.job_run_details failures before firing next request
    PERFORM public.reconcile_cron_http_responses();

    SELECT NULLIF(btrim(ds.decrypted_secret, E' \t\r\n"'''), '') INTO v_supabase_url
    FROM vault.decrypted_secrets ds
    WHERE ds.name = 'supabase_url'
    LIMIT 1;

    SELECT NULLIF(btrim(ds.decrypted_secret, E' \t\r\n"'''), '') INTO v_service_role_key
    FROM vault.decrypted_secrets ds
    WHERE ds.name = 'service_role_key'
    LIMIT 1;

    IF v_supabase_url IS NULL OR v_service_role_key IS NULL THEN
        INSERT INTO public.cron_http_dispatch_log (job_name, target_function, request_status, response_snippet, reconciled_at)
        VALUES ('futurespulse-scanner-5m', 'scanner-dispatcher', 'SKIPPED', 'Missing Vault secrets supabase_url or service_role_key', timezone('utc'::text, now()));

        INSERT INTO public.scanner_execution_logs (level, message, details)
        VALUES (
            'WARN',
            'pg_cron skipped scanner-dispatcher call: missing Vault secrets supabase_url or service_role_key',
            jsonb_build_object(
                'has_url', v_supabase_url IS NOT NULL,
                'has_key', v_service_role_key IS NOT NULL
            )
        );
        RETURN NULL;
    END IF;

    v_headers := CASE
        WHEN v_service_role_key LIKE 'sb_secret_%' THEN jsonb_build_object(
            'Content-Type', 'application/json',
            'apikey', v_service_role_key
        )
        ELSE jsonb_build_object(
            'Content-Type', 'application/json',
            'Authorization', 'Bearer ' || v_service_role_key,
            'apikey', v_service_role_key
        )
    END;

    SELECT net.http_post(
        url := rtrim(v_supabase_url, '/') || '/functions/v1/scanner-dispatcher',
        headers := v_headers,
        body := '{"triggerSource":"pg_cron"}'::jsonb,
        timeout_milliseconds := 10000
    ) INTO v_request_id;

    INSERT INTO public.cron_http_dispatch_log (job_name, target_function, pg_net_request_id, request_status)
    VALUES ('futurespulse-scanner-5m', 'scanner-dispatcher', v_request_id, 'PENDING');

    RETURN v_request_id;
EXCEPTION WHEN OTHERS THEN
    INSERT INTO public.cron_http_dispatch_log (job_name, target_function, request_status, response_snippet, reconciled_at)
    VALUES ('futurespulse-scanner-5m', 'scanner-dispatcher', 'SQL_ERROR', left(SQLSTATE || ': ' || SQLERRM, 300), timezone('utc'::text, now()));

    INSERT INTO public.scanner_execution_logs (level, message, details)
    VALUES (
        'ERROR',
        'pg_cron trigger_scanner_dispatcher failed',
        jsonb_build_object('sqlstate', SQLSTATE, 'sqlerrm', SQLERRM)
    );
    RETURN NULL;
END;
$$;

REVOKE ALL ON FUNCTION public.trigger_scanner_dispatcher() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.trigger_scanner_dispatcher() TO postgres, service_role;

CREATE OR REPLACE FUNCTION public.trigger_outbox_retry()
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, vault, net, pg_temp
AS $$
DECLARE
    v_supabase_url TEXT;
    v_service_role_key TEXT;
    v_headers JSONB;
    v_due_count INTEGER := 0;
    v_request_id BIGINT;
BEGIN
    PERFORM public.reconcile_cron_http_responses();

    UPDATE public.notification_outbox ob
    SET status = 'EXPIRED',
        updated_at = timezone('utc'::text, now())
    WHERE ob.status IN ('PENDING', 'RETRY')
      AND ob.expires_at <= timezone('utc'::text, now());

    SELECT COUNT(*)::INTEGER INTO v_due_count
    FROM public.notification_outbox ob
    WHERE ob.status IN ('PENDING', 'RETRY')
      AND ob.next_retry_at <= timezone('utc'::text, now())
      AND ob.expires_at > timezone('utc'::text, now());

    IF v_due_count = 0 THEN
        RETURN NULL;
    END IF;

    SELECT NULLIF(btrim(ds.decrypted_secret, E' \t\r\n"'''), '') INTO v_supabase_url
    FROM vault.decrypted_secrets ds
    WHERE ds.name = 'supabase_url'
    LIMIT 1;

    SELECT NULLIF(btrim(ds.decrypted_secret, E' \t\r\n"'''), '') INTO v_service_role_key
    FROM vault.decrypted_secrets ds
    WHERE ds.name = 'service_role_key'
    LIMIT 1;

    IF v_supabase_url IS NULL OR v_service_role_key IS NULL THEN
        INSERT INTO public.cron_http_dispatch_log (job_name, target_function, request_status, response_snippet, reconciled_at)
        VALUES ('futurespulse-outbox-retry-2m', 'fcm-notifier', 'SKIPPED', 'Missing Vault secrets supabase_url or service_role_key', timezone('utc'::text, now()));
        RETURN NULL;
    END IF;

    v_headers := CASE
        WHEN v_service_role_key LIKE 'sb_secret_%' THEN jsonb_build_object(
            'Content-Type', 'application/json',
            'apikey', v_service_role_key
        )
        ELSE jsonb_build_object(
            'Content-Type', 'application/json',
            'Authorization', 'Bearer ' || v_service_role_key,
            'apikey', v_service_role_key
        )
    END;

    SELECT net.http_post(
        url := rtrim(v_supabase_url, '/') || '/functions/v1/fcm-notifier',
        headers := v_headers,
        body := '{"mode":"retry_sweep"}'::jsonb,
        timeout_milliseconds := 10000
    ) INTO v_request_id;

    INSERT INTO public.cron_http_dispatch_log (job_name, target_function, pg_net_request_id, request_status)
    VALUES ('futurespulse-outbox-retry-2m', 'fcm-notifier', v_request_id, 'PENDING');

    RETURN v_request_id;
EXCEPTION WHEN OTHERS THEN
    INSERT INTO public.cron_http_dispatch_log (job_name, target_function, request_status, response_snippet, reconciled_at)
    VALUES ('futurespulse-outbox-retry-2m', 'fcm-notifier', 'SQL_ERROR', left(SQLSTATE || ': ' || SQLERRM, 300), timezone('utc'::text, now()));

    INSERT INTO public.scanner_execution_logs (level, message, details)
    VALUES (
        'ERROR',
        'pg_cron trigger_outbox_retry failed',
        jsonb_build_object('sqlstate', SQLSTATE, 'sqlerrm', SQLERRM)
    );
    RETURN NULL;
END;
$$;

REVOKE ALL ON FUNCTION public.trigger_outbox_retry() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.trigger_outbox_retry() TO postgres, service_role;

-- Reschedule pg_cron jobs idempotently
DO $$
DECLARE
    v_job_id BIGINT;
BEGIN
    SELECT jobid INTO v_job_id FROM cron.job WHERE jobname = 'futurespulse-scanner-5m' LIMIT 1;
    IF v_job_id IS NOT NULL THEN
        PERFORM cron.unschedule(v_job_id);
    END IF;
    PERFORM cron.schedule(
        'futurespulse-scanner-5m',
        '*/5 * * * *',
        'SELECT public.trigger_scanner_dispatcher();'
    );

    v_job_id := NULL;
    SELECT jobid INTO v_job_id FROM cron.job WHERE jobname = 'futurespulse-outbox-retry-2m' LIMIT 1;
    IF v_job_id IS NOT NULL THEN
        PERFORM cron.unschedule(v_job_id);
    END IF;
    PERFORM cron.schedule(
        'futurespulse-outbox-retry-2m',
        '*/2 * * * *',
        'SELECT public.trigger_outbox_retry();'
    );
END $$;

-- Reload PostgREST schema cache so updated RPCs & tables are immediately visible
NOTIFY pgrst, 'reload schema';
