-- FuturePlus Adaptive Signal Lifecycle, Persistence & Anti-Churn Intelligence
-- 11-State Signal Lifecycle, Canonical Signal Lock, Fingerprinting, and Monitoring Notifications.

-- 1. Upgrade lifecycle_status check constraint and add tracking columns on trading_signals
DO $$
BEGIN
    ALTER TABLE public.trading_signals DROP CONSTRAINT IF EXISTS trading_signals_lifecycle_status_check;
    ALTER TABLE public.trading_signals
        ADD CONSTRAINT trading_signals_lifecycle_status_check CHECK (
            lifecycle_status IN (
                'DISCOVERED',
                'CONFIRMING',
                'ACTIVE',
                'WARNING',
                'TP1_HIT',
                'TP2_HIT',
                'TP3_HIT',
                'STOPPED',
                'INVALIDATED',
                'EXPIRED',
                'CANCELLED'
            )
        );
EXCEPTION
    WHEN OTHERS THEN
        RAISE NOTICE 'Constraint update handled: %', SQLERRM;
END $$;

ALTER TABLE public.trading_signals
    ADD COLUMN IF NOT EXISTS setup_fingerprint TEXT,
    ADD COLUMN IF NOT EXISTS warning_reason TEXT,
    ADD COLUMN IF NOT EXISTS warning_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS tp1_hit_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS tp2_hit_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS tp3_hit_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS stopped_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS decision_snapshot JSONB,
    ADD COLUMN IF NOT EXISTS last_monitored_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS monitoring_status TEXT;

-- Enforce Canonical Signal Lock: Only ONE active signal can exist per symbol + timeframe simultaneously
CREATE UNIQUE INDEX IF NOT EXISTS idx_active_signal_unique
    ON public.trading_signals(symbol, entry_timeframe)
    WHERE lifecycle_status IN ('ACTIVE', 'WARNING', 'TP1_HIT', 'TP2_HIT');

CREATE INDEX IF NOT EXISTS idx_trading_signals_fingerprint
    ON public.trading_signals(setup_fingerprint);

CREATE INDEX IF NOT EXISTS idx_trading_signals_lifecycle_monitored
    ON public.trading_signals(lifecycle_status, last_monitored_at DESC);

-- 2. Enhance notification_outbox with lifecycle event types and deduplication
ALTER TABLE public.notification_outbox
    ADD COLUMN IF NOT EXISTS event_type TEXT NOT NULL DEFAULT 'SIGNAL_ACTIVATED',
    ADD COLUMN IF NOT EXISTS event_payload JSONB;

-- Drop legacy unique constraint if present to allow lifecycle transition notifications
DO $$
BEGIN
    ALTER TABLE public.notification_outbox DROP CONSTRAINT IF EXISTS notification_outbox_signal_id_device_id_key;
EXCEPTION
    WHEN OTHERS THEN
        NULL;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS idx_notification_outbox_signal_device_event
    ON public.notification_outbox(signal_id, device_id, event_type);

-- 3. Upgrade enqueue_signal_outbox_events RPC (Restricted strictly to service_role)
CREATE OR REPLACE FUNCTION public.enqueue_signal_outbox_events(
    p_signal_ids UUID[],
    p_event_type TEXT DEFAULT 'SIGNAL_ACTIVATED',
    p_event_payload JSONB DEFAULT NULL,
    p_ttl_seconds INTEGER DEFAULT 7200
)
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_inserted INTEGER := 0;
    v_clean_type TEXT := COALESCE(NULLIF(trim(p_event_type), ''), 'SIGNAL_ACTIVATED');
    v_ttl INTEGER := LEAST(GREATEST(COALESCE(p_ttl_seconds, 7200), 300), 86400);
BEGIN
    -- Security check: strictly require service_role
    IF auth.role() <> 'service_role' THEN
        RAISE EXCEPTION 'Access denied: enqueue_signal_outbox_events requires service_role';
    END IF;

    IF p_signal_ids IS NULL OR array_length(p_signal_ids, 1) IS NULL THEN
        RETURN 0;
    END IF;

    WITH target_devices AS (
        SELECT device_id
        FROM public.fcm_device_tokens
        WHERE notifications_enabled = true
          AND fcm_token IS NOT NULL
          AND trim(fcm_token) <> ''
    ),
    inserted_rows AS (
        INSERT INTO public.notification_outbox (
            signal_id,
            device_id,
            event_type,
            event_payload,
            status,
            expires_at
        )
        SELECT
            sig.signal_id,
            dev.device_id,
            v_clean_type,
            p_event_payload,
            'PENDING',
            timezone('utc'::text, now()) + make_interval(secs => v_ttl)
        FROM unnest(p_signal_ids) sig(signal_id)
        CROSS JOIN target_devices dev
        ON CONFLICT (signal_id, device_id, event_type) DO NOTHING
        RETURNING 1
    )
    SELECT count(*)::INTEGER INTO v_inserted FROM inserted_rows;

    RETURN v_inserted;
END;
$$;

REVOKE ALL ON FUNCTION public.enqueue_signal_outbox_events(UUID[], TEXT, JSONB, INTEGER) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.enqueue_signal_outbox_events(UUID[], TEXT, JSONB, INTEGER) TO service_role;

-- 4. RPC: update_monitored_signal_lifecycle
-- Securely locked to service_role, uses FOR UPDATE row locking, validates transition matrix, and prevents terminal modifications.
CREATE OR REPLACE FUNCTION public.update_monitored_signal_lifecycle(
    p_signal_id UUID,
    p_new_status TEXT,
    p_warning_reason TEXT DEFAULT NULL,
    p_terminal_reason TEXT DEFAULT NULL,
    p_monitoring_status TEXT DEFAULT NULL,
    p_mark_price NUMERIC DEFAULT NULL,
    p_event_type TEXT DEFAULT NULL
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_current_status TEXT;
    v_clean_new TEXT := upper(trim(COALESCE(p_new_status, '')));
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
BEGIN
    -- Security check: strictly require service_role
    IF auth.role() <> 'service_role' THEN
        RAISE EXCEPTION 'Access denied: update_monitored_signal_lifecycle requires service_role';
    END IF;

    IF v_clean_new NOT IN ('DISCOVERED', 'CONFIRMING', 'ACTIVE', 'WARNING', 'TP1_HIT', 'TP2_HIT', 'TP3_HIT', 'STOPPED', 'INVALIDATED', 'EXPIRED', 'CANCELLED') THEN
        RAISE EXCEPTION 'Invalid target lifecycle state: %', v_clean_new;
    END IF;

    -- Lock the target row atomically for update to prevent concurrent race conditions
    SELECT lifecycle_status INTO v_current_status
    FROM public.trading_signals
    WHERE signal_id = p_signal_id
    FOR UPDATE;

    IF v_current_status IS NULL THEN
        RETURN FALSE;
    END IF;

    -- Terminal states cannot transition further
    IF v_current_status IN ('STOPPED', 'INVALIDATED', 'EXPIRED', 'CANCELLED', 'TP3_HIT') THEN
        RETURN FALSE;
    END IF;

    -- Validate transition matrix in PL/pgSQL
    IF v_current_status = v_clean_new THEN
        -- Same state update (e.g. heartbeat / monitoring status refresh)
        UPDATE public.trading_signals
        SET monitoring_status = COALESCE(p_monitoring_status, monitoring_status),
            last_monitored_at = v_now,
            updated_at = v_now
        WHERE signal_id = p_signal_id;
        RETURN TRUE;
    END IF;

    -- Enforce valid transitions
    IF v_current_status = 'ACTIVE' AND v_clean_new NOT IN ('WARNING', 'TP1_HIT', 'TP2_HIT', 'TP3_HIT', 'STOPPED', 'INVALIDATED', 'EXPIRED', 'CANCELLED') THEN
        RETURN FALSE;
    END IF;
    IF v_current_status = 'WARNING' AND v_clean_new NOT IN ('ACTIVE', 'TP1_HIT', 'TP2_HIT', 'TP3_HIT', 'STOPPED', 'INVALIDATED', 'EXPIRED', 'CANCELLED') THEN
        RETURN FALSE;
    END IF;
    IF v_current_status = 'TP1_HIT' AND v_clean_new NOT IN ('TP2_HIT', 'TP3_HIT', 'STOPPED', 'EXPIRED', 'CANCELLED') THEN
        RETURN FALSE;
    END IF;
    IF v_current_status = 'TP2_HIT' AND v_clean_new NOT IN ('TP3_HIT', 'STOPPED', 'EXPIRED', 'CANCELLED') THEN
        RETURN FALSE;
    END IF;

    UPDATE public.trading_signals
    SET lifecycle_status = v_clean_new,
        warning_reason = CASE
            WHEN v_clean_new = 'WARNING' THEN COALESCE(p_warning_reason, warning_reason)
            WHEN v_clean_new = 'ACTIVE' THEN NULL
            ELSE warning_reason
        END,
        warning_at = CASE
            WHEN v_clean_new = 'WARNING' AND v_current_status <> 'WARNING' THEN v_now
            ELSE warning_at
        END,
        tp1_hit_at = CASE WHEN v_clean_new = 'TP1_HIT' AND tp1_hit_at IS NULL THEN v_now ELSE tp1_hit_at END,
        tp2_hit_at = CASE WHEN v_clean_new = 'TP2_HIT' AND tp2_hit_at IS NULL THEN v_now ELSE tp2_hit_at END,
        tp3_hit_at = CASE WHEN v_clean_new = 'TP3_HIT' AND tp3_hit_at IS NULL THEN v_now ELSE tp3_hit_at END,
        stopped_at = CASE WHEN v_clean_new = 'STOPPED' AND stopped_at IS NULL THEN v_now ELSE stopped_at END,
        invalidated_at = CASE WHEN v_clean_new = 'INVALIDATED' AND invalidated_at IS NULL THEN v_now ELSE invalidated_at END,
        expired_at = CASE WHEN v_clean_new = 'EXPIRED' AND expired_at IS NULL THEN v_now ELSE expired_at END,
        invalidation_condition = COALESCE(p_terminal_reason, invalidation_condition),
        monitoring_status = COALESCE(p_monitoring_status, monitoring_status),
        last_monitored_at = v_now,
        updated_at = v_now
    WHERE signal_id = p_signal_id;

    -- Enqueue exactly one outbox event for the transition
    IF p_event_type IS NOT NULL AND trim(p_event_type) <> '' THEN
        PERFORM public.enqueue_signal_outbox_events(
            ARRAY[p_signal_id],
            trim(p_event_type),
            jsonb_build_object(
                'signal_id', p_signal_id,
                'previous_status', v_current_status,
                'new_status', v_clean_new,
                'warning_reason', p_warning_reason,
                'terminal_reason', p_terminal_reason,
                'mark_price', p_mark_price,
                'timestamp', v_now
            )
        );
    END IF;

    RETURN TRUE;
END;
$$;

REVOKE ALL ON FUNCTION public.update_monitored_signal_lifecycle(UUID, TEXT, TEXT, TEXT, TEXT, NUMERIC, TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.update_monitored_signal_lifecycle(UUID, TEXT, TEXT, TEXT, TEXT, NUMERIC, TEXT) TO service_role;

-- 5. Upgrade sync_cloud_signals_cursor to project complete lifecycle fields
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
    setup_fingerprint TEXT,
    warning_reason TEXT,
    warning_at TIMESTAMPTZ,
    tp1_hit_at TIMESTAMPTZ,
    tp2_hit_at TIMESTAMPTZ,
    tp3_hit_at TIMESTAMPTZ,
    stopped_at TIMESTAMPTZ,
    decision_snapshot JSONB,
    last_monitored_at TIMESTAMPTZ,
    monitoring_status TEXT,
    updated_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ,
    outbox_event_id UUID,
    outbox_status TEXT,
    outbox_event_type TEXT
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
        ts.setup_fingerprint,
        ts.warning_reason,
        ts.warning_at,
        ts.tp1_hit_at,
        ts.tp2_hit_at,
        ts.tp3_hit_at,
        ts.stopped_at,
        ts.decision_snapshot,
        ts.last_monitored_at,
        ts.monitoring_status,
        ts.updated_at,
        ts.created_at,
        CASE WHEN v_can_read_outbox THEN ob.event_id ELSE NULL END AS outbox_event_id,
        CASE WHEN v_can_read_outbox THEN ob.status ELSE NULL END AS outbox_status,
        CASE WHEN v_can_read_outbox THEN ob.event_type ELSE NULL END AS outbox_event_type
    FROM public.trading_signals ts
    LEFT JOIN LATERAL (
        SELECT ob_inner.event_id, ob_inner.status, ob_inner.event_type
        FROM public.notification_outbox ob_inner
        WHERE v_can_read_outbox
          AND ob_inner.signal_id = ts.signal_id
          AND ob_inner.device_id = v_clean_device_id
        ORDER BY ob_inner.created_at DESC
        LIMIT 1
    ) ob ON true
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
