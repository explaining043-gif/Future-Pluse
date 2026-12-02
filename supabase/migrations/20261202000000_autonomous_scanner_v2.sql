-- FuturesPulse Autonomous Cloud Scanner V2 Migration
-- Covers: Distributed Scheduler Lock, Cycle/Batch Recovery, Retry Backoff,
-- Canonical Signal Snapshot Columns, Persistent Notification Outbox State Machine,
-- Unbounded Keyset Cursor Sync, Verified Device Ack RPC, and Health Summary RPC.

CREATE EXTENSION IF NOT EXISTS "uuid-ossp";
CREATE EXTENSION IF NOT EXISTS pg_cron;
CREATE EXTENSION IF NOT EXISTS pg_net;

-- 0. Ensure fcm_device_tokens exists defensively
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

-- 1. Distributed Scheduler Lock table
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

ALTER TABLE public.scanner_scheduler_lock ENABLE ROW LEVEL SECURITY;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE policyname = 'Allow service role full access on scanner scheduler lock') THEN
        CREATE POLICY "Allow service role full access on scanner scheduler lock"
            ON public.scanner_scheduler_lock USING (auth.role() = 'service_role');
    END IF;
END $$;

-- 2. Upgrade scanner_cycles with batch tracking, heartbeat, engine version & recovery metadata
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

-- 3. Upgrade scanner_batches with index, heartbeat, retry backoff, and symbol counters
ALTER TABLE public.scanner_batches
    ADD COLUMN IF NOT EXISTS batch_index INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS started_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS heartbeat_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS completed_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS next_retry_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    ADD COLUMN IF NOT EXISTS success_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS failed_count INTEGER NOT NULL DEFAULT 0;

CREATE INDEX IF NOT EXISTS idx_scanner_batches_cycle_claim
    ON public.scanner_batches(cycle_id, status, next_retry_at, batch_index);

-- 4. Upgrade trading_signals with full immutable Canonical Cloud Signal snapshot fields
ALTER TABLE public.trading_signals
    ADD COLUMN IF NOT EXISTS engine_version TEXT NOT NULL DEFAULT 'v2-parity',
    ADD COLUMN IF NOT EXISTS entry_zone_low NUMERIC,
    ADD COLUMN IF NOT EXISTS entry_zone_high NUMERIC,
    ADD COLUMN IF NOT EXISTS signal_reason TEXT,
    ADD COLUMN IF NOT EXISTS invalidation_condition TEXT,
    ADD COLUMN IF NOT EXISTS score_summary TEXT,
    ADD COLUMN IF NOT EXISTS timeframe_summary JSONB NOT NULL DEFAULT '{}'::jsonb;

CREATE INDEX IF NOT EXISTS idx_trading_signals_keyset
    ON public.trading_signals(created_at DESC, signal_id DESC);

CREATE INDEX IF NOT EXISTS idx_trading_signals_symbol_tf_created
    ON public.trading_signals(symbol, entry_timeframe, created_at DESC);

-- 5. Clean up legacy stuck PROCESSING cycles older than 10 minutes
WITH stale_cycles AS (
    UPDATE public.scanner_cycles sc
    SET status = CASE WHEN sc.completed_symbols > 0 THEN 'DEGRADED' ELSE 'FAILED' END,
        completed_at = COALESCE(sc.completed_at, timezone('utc'::text, now())),
        error_summary = COALESCE(sc.error_summary, 'Recovered stale legacy PROCESSING cycle during v2 migration')
    WHERE sc.status = 'PROCESSING'
      AND COALESCE(sc.heartbeat_at, sc.started_at) < timezone('utc'::text, now()) - INTERVAL '10 minutes'
    RETURNING sc.cycle_id
)
UPDATE public.scanner_batches sb
SET status = 'FAILED',
    error_message = COALESCE(sb.error_message, 'Parent cycle recovered as stale during v2 migration'),
    updated_at = timezone('utc'::text, now())
WHERE sb.cycle_id IN (SELECT cycle_id FROM stale_cycles)
  AND sb.status IN ('QUEUED', 'CLAIMED', 'RETRY');

-- 6. Persistent Notification Outbox State Machine (Strictly service_role managed)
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

ALTER TABLE public.notification_outbox ENABLE ROW LEVEL SECURITY;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE policyname = 'Allow service role full access on notification outbox') THEN
        CREATE POLICY "Allow service role full access on notification outbox"
            ON public.notification_outbox USING (auth.role() = 'service_role');
    END IF;
END $$;

-- 7. RPC: acquire_scanner_cycle_or_recover (Distributed cycle lock + interrupted cycle recovery)
CREATE OR REPLACE FUNCTION public.acquire_scanner_cycle_or_recover(
    p_dispatcher_id TEXT,
    p_lease_seconds INTEGER DEFAULT 90,
    p_stale_cycle_seconds INTEGER DEFAULT 360,
    p_force BOOLEAN DEFAULT false
)
RETURNS TABLE (
    action TEXT, -- 'START_NEW', 'RESUME_ACTIVE', 'SKIP_LOCKED', 'SKIP_RECENT'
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
    v_lock RECORD;
    v_proc RECORD;
    v_recent RECORD;
    v_queued INTEGER := 0;
    v_retry INTEGER := 0;
    v_expired INTEGER := 0;
    v_active INTEGER := 0;
    v_failed INTEGER := 0;
    v_new_status TEXT;
BEGIN
    SELECT * INTO v_lock
    FROM public.scanner_scheduler_lock
    WHERE lock_name = 'global_mtf_5m'
    FOR UPDATE;

    -- Recover any stale PROCESSING cycles whose heartbeat/started_at is older than p_stale_cycle_seconds
    FOR v_proc IN
        SELECT sc.cycle_id, sc.started_at, sc.heartbeat_at, sc.completed_symbols
        FROM public.scanner_cycles sc
        WHERE sc.status = 'PROCESSING'
        ORDER BY sc.started_at ASC
    LOOP
        SELECT
            COUNT(*) FILTER (WHERE sb.status = 'QUEUED'),
            COUNT(*) FILTER (WHERE sb.status = 'RETRY' AND sb.retry_count < sb.max_retries),
            COUNT(*) FILTER (WHERE sb.status = 'CLAIMED' AND sb.locked_until < v_now AND sb.retry_count < sb.max_retries),
            COUNT(*) FILTER (WHERE sb.status IN ('QUEUED', 'CLAIMED', 'RETRY')),
            COUNT(*) FILTER (WHERE sb.status = 'FAILED')
        INTO v_queued, v_retry, v_expired, v_active, v_failed
        FROM public.scanner_batches sb
        WHERE sb.cycle_id = v_proc.cycle_id;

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

        -- Re-evaluate remaining active batches
        SELECT
            COUNT(*) FILTER (WHERE sb.status = 'QUEUED'),
            COUNT(*) FILTER (WHERE sb.status = 'RETRY' AND sb.retry_count < sb.max_retries),
            COUNT(*) FILTER (WHERE sb.status = 'CLAIMED' AND sb.locked_until < v_now),
            COUNT(*) FILTER (WHERE sb.status IN ('QUEUED', 'CLAIMED', 'RETRY')),
            COUNT(*) FILTER (WHERE sb.status = 'FAILED')
        INTO v_queued, v_retry, v_expired, v_active, v_failed
        FROM public.scanner_batches sb
        WHERE sb.cycle_id = v_proc.cycle_id;

        IF v_active = 0 THEN
            v_new_status := CASE
                WHEN v_failed = 0 THEN 'COMPLETED'
                WHEN COALESCE(v_proc.completed_symbols, 0) > 0 THEN 'DEGRADED'
                ELSE 'FAILED'
            END;
            UPDATE public.scanner_cycles
            SET status = v_new_status,
                completed_at = COALESCE(completed_at, v_now),
                pending_batches = 0,
                failed_batches = v_failed,
                heartbeat_at = v_now
            WHERE cycle_id = v_proc.cycle_id;
        ELSIF COALESCE(v_proc.heartbeat_at, v_proc.started_at) < v_now - (p_stale_cycle_seconds || ' seconds')::INTERVAL THEN
            -- Interrupted/abandoned cycle beyond stale horizon: fail leftover batches and release lock
            UPDATE public.scanner_batches sb
            SET status = 'FAILED',
                error_message = COALESCE(sb.error_message, 'Cycle exceeded stale heartbeat horizon'),
                completed_at = v_now,
                updated_at = v_now
            WHERE sb.cycle_id = v_proc.cycle_id
              AND sb.status IN ('QUEUED', 'CLAIMED', 'RETRY');

            UPDATE public.scanner_cycles
            SET status = CASE WHEN COALESCE(completed_symbols, 0) > 0 THEN 'DEGRADED' ELSE 'FAILED' END,
                completed_at = v_now,
                pending_batches = 0,
                error_summary = COALESCE(error_summary, 'Interrupted cycle closed after stale timeout')
            WHERE cycle_id = v_proc.cycle_id;

            INSERT INTO public.scanner_execution_logs (cycle_id, level, message, details)
            VALUES (
                v_proc.cycle_id,
                'WARN',
                'Recovered abandoned PROCESSING cycle beyond stale timeout',
                jsonb_build_object('dispatcher', p_dispatcher_id, 'stale_seconds', p_stale_cycle_seconds)
            );
        ELSE
            -- Active in-flight cycle still within healthy window: recover expired leases to RETRY and resume workers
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

            IF NOT p_force THEN
                UPDATE public.scanner_scheduler_lock
                SET locked_by = p_dispatcher_id,
                    locked_at = v_now,
                    lease_expires_at = v_now + (p_lease_seconds || ' seconds')::INTERVAL,
                    active_cycle_id = v_proc.cycle_id,
                    updated_at = v_now
                WHERE lock_name = 'global_mtf_5m';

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
    IF NOT p_force AND v_lock.locked_by IS NOT NULL AND v_lock.lease_expires_at > v_now AND v_lock.active_cycle_id IS NULL THEN
        RETURN QUERY SELECT
            'SKIP_LOCKED'::TEXT,
            NULL::UUID,
            0, 0, 0,
            NULL::TIMESTAMPTZ,
            NULL::TIMESTAMPTZ,
            NULL::TEXT;
        RETURN;
    END IF;

    -- Check most recent completed cycle to prevent duplicate trigger within 3.5 minutes unless force=true
    IF NOT p_force THEN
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

    -- Acquire distributed lock for starting a new cycle
    UPDATE public.scanner_scheduler_lock
    SET locked_by = p_dispatcher_id,
        locked_at = v_now,
        lease_expires_at = v_now + (p_lease_seconds || ' seconds')::INTERVAL,
        active_cycle_id = NULL,
        updated_at = v_now
    WHERE lock_name = 'global_mtf_5m';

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
GRANT EXECUTE ON FUNCTION public.acquire_scanner_cycle_or_recover(TEXT, INTEGER, INTEGER, BOOLEAN) TO service_role;

-- 8. RPC: claim_scanner_batch (Drop legacy 2-arg version and create cycle-aware retry/lease-safe version)
DROP FUNCTION IF EXISTS public.claim_scanner_batch(TEXT, INTEGER);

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
    -- Determine target PROCESSING cycle (explicitly requested or oldest active PROCESSING cycle)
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

    -- Close out any expired non-retryable CLAIMED batches cleanly first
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
            locked_until = v_now + (p_lease_seconds || ' seconds')::INTERVAL,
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
GRANT EXECUTE ON FUNCTION public.claim_scanner_batch(TEXT, INTEGER, UUID) TO service_role;

-- 9. RPC: heartbeat_scanner_batch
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
        locked_until = v_now + (p_lease_seconds || ' seconds')::INTERVAL,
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
GRANT EXECUTE ON FUNCTION public.heartbeat_scanner_batch(UUID, TEXT, INTEGER) TO service_role;

-- 10. RPC: complete_scanner_batch (Supports RETRY backoff, DEGRADED cycles, accurate counters, lock release)
DROP FUNCTION IF EXISTS public.complete_scanner_batch(UUID, INTEGER, INTEGER, TEXT);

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
    v_batch RECORD;
    v_new_batch_status TEXT;
    v_completed_batches INTEGER := 0;
    v_failed_batches INTEGER := 0;
    v_pending_batches INTEGER := 0;
    v_sum_success INTEGER := 0;
    v_sum_failed INTEGER := 0;
    v_cycle_status TEXT;
BEGIN
    SELECT * INTO v_batch
    FROM public.scanner_batches
    WHERE batch_id = p_batch_id
    FOR UPDATE;

    IF v_batch.batch_id IS NULL THEN
        RETURN;
    END IF;

    -- Idempotency check
    IF v_batch.status IN ('COMPLETED', 'FAILED') THEN
        RETURN;
    END IF;

    -- Determine next batch state cleanly:
    -- If p_failed_count > 0 and p_success_count == 0 and retries remain -> RETRY with backoff
    -- If p_failed_count > 0 and p_success_count > 0 -> mark COMPLETED when retries exhausted or no full-batch failure; track exact counts!
    IF p_failed_count > 0 AND p_success_count = 0 AND v_batch.retry_count < v_batch.max_retries THEN
        v_new_batch_status := 'RETRY';
    ELSIF p_failed_count > 0 AND p_success_count = 0 THEN
        v_new_batch_status := 'FAILED';
    ELSE
        v_new_batch_status := 'COMPLETED';
    END IF;

    UPDATE public.scanner_batches
    SET status = v_new_batch_status,
        success_count = p_success_count,
        failed_count = p_failed_count,
        error_message = p_error_message,
        heartbeat_at = v_now,
        completed_at = CASE WHEN v_new_batch_status IN ('COMPLETED', 'FAILED') THEN v_now ELSE NULL END,
        next_retry_at = CASE
            WHEN v_new_batch_status = 'RETRY' THEN v_now + (GREATEST(5, p_retry_backoff_seconds * v_batch.retry_count) || ' seconds')::INTERVAL
            ELSE next_retry_at
        END,
        updated_at = v_now
    WHERE batch_id = p_batch_id;

    -- Recompute authoritative cycle totals from scanner_batches (prevents drift or double-counting)
    SELECT
        COUNT(*) FILTER (WHERE sb.status = 'COMPLETED'),
        COUNT(*) FILTER (WHERE sb.status = 'FAILED'),
        COUNT(*) FILTER (WHERE sb.status IN ('QUEUED', 'CLAIMED', 'RETRY')),
        COALESCE(SUM(sb.success_count) FILTER (WHERE sb.status IN ('COMPLETED', 'FAILED')), 0),
        COALESCE(SUM(sb.failed_count) FILTER (WHERE sb.status IN ('COMPLETED', 'FAILED')), 0)
    INTO v_completed_batches, v_failed_batches, v_pending_batches, v_sum_success, v_sum_failed
    FROM public.scanner_batches sb
    WHERE sb.cycle_id = v_batch.cycle_id;

    IF v_pending_batches = 0 THEN
        v_cycle_status := CASE
            WHEN v_failed_batches = 0 AND v_sum_failed = 0 THEN 'COMPLETED'
            WHEN v_sum_success > 0 OR v_completed_batches > 0 THEN 'DEGRADED'
            ELSE 'FAILED'
        END;

        UPDATE public.scanner_cycles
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
        WHERE cycle_id = v_batch.cycle_id;

        UPDATE public.scanner_scheduler_lock
        SET active_cycle_id = NULL,
            locked_by = NULL,
            lease_expires_at = NULL,
            updated_at = v_now
        WHERE lock_name = 'global_mtf_5m'
          AND active_cycle_id = v_batch.cycle_id;
    ELSE
        UPDATE public.scanner_cycles
        SET completed_symbols = v_sum_success,
            failed_symbols = v_sum_failed,
            completed_batches = v_completed_batches,
            failed_batches = v_failed_batches,
            pending_batches = v_pending_batches,
            heartbeat_at = v_now
        WHERE cycle_id = v_batch.cycle_id;
    END IF;
END;
$$;

REVOKE ALL ON FUNCTION public.complete_scanner_batch(UUID, INTEGER, INTEGER, TEXT, INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.complete_scanner_batch(UUID, INTEGER, INTEGER, TEXT, INTEGER) TO service_role;

-- 11. RPC: enqueue_signal_outbox_events (Creates persistent per-device outbox entries idempotently)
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

    INSERT INTO public.notification_outbox (signal_id, device_id, status, expires_at)
    SELECT
        ts.signal_id,
        tok.device_id,
        CASE
            WHEN to_timestamp(ts.expires_at_ms / 1000.0) <= timezone('utc'::text, now()) THEN 'EXPIRED'
            ELSE 'PENDING'
        END,
        to_timestamp(ts.expires_at_ms / 1000.0)
    FROM public.trading_signals ts
    CROSS JOIN public.fcm_device_tokens tok
    WHERE ts.signal_id = ANY(p_signal_ids)
      AND tok.notifications_enabled = true
      AND coalesce(tok.fcm_token, '') <> ''
    ON CONFLICT (signal_id, device_id) DO NOTHING;

    GET DIAGNOSTICS v_inserted = ROW_COUNT;
    RETURN v_inserted;
END;
$$;

REVOKE ALL ON FUNCTION public.enqueue_signal_outbox_events(UUID[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.enqueue_signal_outbox_events(UUID[]) TO service_role;

-- 12. RPC: sync_cloud_signals_cursor (Client-safe keyset paginated missed & new signal sync)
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
    candle_confirmation_time_ms BIGINT,
    expires_at_ms BIGINT,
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
BEGIN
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
        ts.candle_confirmation_time_ms,
        ts.expires_at_ms,
        ts.created_at,
        ob.event_id AS outbox_event_id,
        ob.status AS outbox_status
    FROM public.trading_signals ts
    LEFT JOIN public.notification_outbox ob
        ON ob.signal_id = ts.signal_id
       AND p_device_id IS NOT NULL
       AND ob.device_id = p_device_id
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

-- 13. RPC: ack_notification_outbox (Verifies registered device ownership; enforces monotonic transitions)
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
    v_updated INTEGER := 0;
BEGIN
    IF p_device_id IS NULL OR trim(p_device_id) = '' THEN
        RETURN 0;
    END IF;
    IF p_event_ids IS NULL OR array_length(p_event_ids, 1) IS NULL THEN
        RETURN 0;
    END IF;
    IF p_status NOT IN ('DELIVERED', 'ACKNOWLEDGED') THEN
        RAISE EXCEPTION 'Invalid client ack status: %', p_status;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM public.fcm_device_tokens tok WHERE tok.device_id = p_device_id) THEN
        RETURN 0;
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
    WHERE ob.device_id = p_device_id
      AND ob.event_id = ANY(p_event_ids);

    GET DIAGNOSTICS v_updated = ROW_COUNT;
    RETURN v_updated;
END;
$$;

REVOKE ALL ON FUNCTION public.ack_notification_outbox(TEXT, UUID[], TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.ack_notification_outbox(TEXT, UUID[], TEXT) TO anon, authenticated, service_role;

-- 14. RPC: get_scanner_health_summary (Real telemetry for ScannerScreen & AlertsScreen)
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
    v_latest RECORD;
    v_active_symbols INTEGER := 0;
    v_active_devices INTEGER := 0;
    v_ob_pending INTEGER := 0;
    v_ob_sent INTEGER := 0;
    v_ob_delivered INTEGER := 0;
    v_ob_failed INTEGER := 0;
    v_health TEXT := 'STALLED';
BEGIN
    SELECT * INTO v_latest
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

REVOKE ALL ON FUNCTION public.get_scanner_health_summary() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_scanner_health_summary() TO anon, authenticated, service_role;

-- 15. Helper for pg_cron outbox retry sweep every 2 minutes
CREATE OR REPLACE FUNCTION public.trigger_outbox_retry()
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, vault, net, pg_temp
AS $$
DECLARE
    v_supabase_url TEXT;
    v_service_role_key TEXT;
    v_due_count INTEGER := 0;
    v_request_id BIGINT;
BEGIN
    -- First expire any overdue PENDING/RETRY outbox entries directly in SQL
    UPDATE public.notification_outbox
    SET status = 'EXPIRED',
        updated_at = timezone('utc'::text, now())
    WHERE status IN ('PENDING', 'RETRY')
      AND expires_at <= timezone('utc'::text, now());

    SELECT COUNT(*)::INTEGER INTO v_due_count
    FROM public.notification_outbox
    WHERE status IN ('PENDING', 'RETRY')
      AND next_retry_at <= timezone('utc'::text, now())
      AND expires_at > timezone('utc'::text, now());

    IF v_due_count = 0 THEN
        RETURN NULL;
    END IF;

    SELECT decrypted_secret INTO v_supabase_url FROM vault.decrypted_secrets WHERE name = 'supabase_url' LIMIT 1;
    SELECT decrypted_secret INTO v_service_role_key FROM vault.decrypted_secrets WHERE name = 'service_role_key' LIMIT 1;

    IF v_supabase_url IS NULL OR v_supabase_url = '' OR v_service_role_key IS NULL OR v_service_role_key = '' THEN
        RETURN NULL;
    END IF;

    SELECT net.http_post(
        url := rtrim(v_supabase_url, '/') || '/functions/v1/fcm-notifier',
        headers := jsonb_build_object(
            'Content-Type', 'application/json',
            'Authorization', 'Bearer ' || v_service_role_key,
            'apikey', v_service_role_key
        ),
        body := '{"mode":"retry_sweep"}'::jsonb,
        timeout_milliseconds := 10000
    ) INTO v_request_id;

    RETURN v_request_id;
END;
$$;

REVOKE ALL ON FUNCTION public.trigger_outbox_retry() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.trigger_outbox_retry() TO postgres, service_role;

DO $$
DECLARE
    v_job_id BIGINT;
BEGIN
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
