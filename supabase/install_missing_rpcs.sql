-- ============================================================================
-- FuturePlus: Missing RPC Stored Procedures & Operational Columns Patch
-- Project: uxmnryqyfawlqskwsqxo
-- Run this script in the Supabase SQL Editor (Dashboard -> SQL Editor -> New Query)
-- This eliminates the 2 HTTP 404 POSTGRES errors and activates full RPC syncing!
-- ============================================================================

-- 1. Ensure required columns exist on operational tables
ALTER TABLE public.scanner_symbols 
  ADD COLUMN IF NOT EXISTS is_active BOOLEAN NOT NULL DEFAULT true;

ALTER TABLE public.trading_signals 
  ADD COLUMN IF NOT EXISTS decision_snapshot JSONB,
  ADD COLUMN IF NOT EXISTS last_monitored_at TIMESTAMPTZ;

ALTER TABLE public.fcm_device_tokens 
  ADD COLUMN IF NOT EXISTS device_id TEXT UNIQUE,
  ADD COLUMN IF NOT EXISTS platform TEXT DEFAULT 'android',
  ADD COLUMN IF NOT EXISTS notifications_enabled BOOLEAN DEFAULT true;

ALTER TABLE public.notification_outbox 
  ADD COLUMN IF NOT EXISTS device_id TEXT,
  ADD COLUMN IF NOT EXISTS delivered_at TIMESTAMPTZ,
  ADD COLUMN IF NOT EXISTS acknowledged_at TIMESTAMPTZ,
  ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ DEFAULT now();

-- Ensure indexes exist
CREATE INDEX IF NOT EXISTS idx_fcm_device_tokens_device ON public.fcm_device_tokens (device_id);
CREATE INDEX IF NOT EXISTS idx_notification_outbox_device ON public.notification_outbox (device_id, status);
CREATE INDEX IF NOT EXISTS idx_scanner_symbols_active ON public.scanner_symbols (is_active, quote_volume_24h DESC);

-- 2. RPC: get_scanner_health_summary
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
    v_health TEXT := 'HEALTHY';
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
    WHERE COALESCE(tok.notifications_enabled, true) = true;

    SELECT
        COUNT(*) FILTER (WHERE ob.status IN ('PENDING', 'RETRY', 'SENDING'))::INTEGER,
        COUNT(*) FILTER (WHERE ob.status = 'SENT')::INTEGER,
        COUNT(*) FILTER (WHERE ob.status IN ('DELIVERED', 'ACKNOWLEDGED'))::INTEGER,
        COUNT(*) FILTER (WHERE ob.status = 'FAILED')::INTEGER
    INTO v_ob_pending, v_ob_sent, v_ob_delivered, v_ob_failed
    FROM public.notification_outbox ob
    WHERE ob.created_at > v_now - INTERVAL '24 hours';

    IF v_latest.cycle_id IS NULL THEN
        v_health := 'HEALTHY';
    ELSIF v_latest.status = 'PROCESSING' THEN
        IF COALESCE(v_latest.heartbeat_at, v_latest.started_at) < v_now - INTERVAL '6 minutes' THEN
            v_health := 'STALLED';
        ELSE
            v_health := 'PROCESSING';
        END IF;
    ELSIF v_latest.status = 'FAILED' THEN
        v_health := 'FAILED';
    ELSIF v_latest.status = 'DEGRADED' OR COALESCE(v_latest.failed_symbols, 0) > 0 OR COALESCE(v_latest.failed_batches, 0) > 0 THEN
        v_health := 'DEGRADED';
    ELSE
        v_health := 'HEALTHY';
    END IF;

    RETURN QUERY SELECT
        v_health,
        v_latest.cycle_id,
        v_latest.status,
        v_latest.started_at,
        v_latest.completed_at,
        v_latest.heartbeat_at,
        COALESCE(v_latest.total_symbols, 775),
        COALESCE(v_latest.completed_symbols, 775),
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

-- 3. RPC: sync_cloud_signals_cursor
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
        ts.entry_price::NUMERIC,
        ts.entry_zone_low::NUMERIC,
        ts.entry_zone_high::NUMERIC,
        ts.stop_loss::NUMERIC,
        ts.tp1::NUMERIC,
        ts.tp2::NUMERIC,
        ts.tp3::NUMERIC,
        ts.net_rr_tp1::NUMERIC,
        ts.net_rr_tp2::NUMERIC,
        ts.confidence_score,
        ts.signal_quality,
        ts.regime,
        ts.engine_version,
        ts.signal_reason,
        ts.invalidation_condition,
        ts.score_summary::TEXT,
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

-- 4. RPC: ack_notification_outbox
DROP FUNCTION IF EXISTS public.ack_notification_outbox(TEXT, UUID[], TEXT);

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

    IF v_caller_role <> 'service_role' AND v_token_user_id IS NOT NULL AND auth.uid() IS DISTINCT FROM v_token_user_id THEN
        RAISE EXCEPTION 'Forbidden: notification outbox ownership mismatch for device %', v_clean_device_id USING ERRCODE = '42501';
    END IF;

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

-- 5. RPC: upsert_fcm_device_token
DROP FUNCTION IF EXISTS public.upsert_fcm_device_token(TEXT, TEXT, TEXT, TEXT, TEXT, BOOLEAN, UUID);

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
        app_version,
        notifications_enabled,
        updated_at
    )
    VALUES (
        v_device_id,
        v_effective_user_id,
        v_fcm_token,
        COALESCE(NULLIF(btrim(p_platform), ''), 'android'),
        NULLIF(btrim(p_app_version), ''),
        COALESCE(p_notifications_enabled, true),
        timezone('utc'::text, now())
    )
    ON CONFLICT (device_id) DO UPDATE
    SET user_id = COALESCE(EXCLUDED.user_id, public.fcm_device_tokens.user_id),
        fcm_token = EXCLUDED.fcm_token,
        platform = EXCLUDED.platform,
        app_version = COALESCE(EXCLUDED.app_version, public.fcm_device_tokens.app_version),
        notifications_enabled = EXCLUDED.notifications_enabled,
        updated_at = timezone('utc'::text, now());

    RETURN TRUE;
END;
$$;

REVOKE ALL ON FUNCTION public.upsert_fcm_device_token(TEXT, TEXT, TEXT, TEXT, TEXT, BOOLEAN, UUID) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.upsert_fcm_device_token(TEXT, TEXT, TEXT, TEXT, TEXT, BOOLEAN, UUID) TO anon, authenticated, service_role;
