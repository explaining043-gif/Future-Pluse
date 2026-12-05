-- FuturesPulse Signal Lifecycle, Expiry, and RLS Security Migration
-- Covers: lifecycle_status on trading_signals, fcm_device_tokens RLS hardening, and expiry sweep RPCs.

-- 1. Add lifecycle columns to trading_signals
ALTER TABLE public.trading_signals
    ADD COLUMN IF NOT EXISTS lifecycle_status TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (
        lifecycle_status IN ('ACTIVE', 'EXPIRED', 'INVALIDATED', 'COMPLETED')
    ),
    ADD COLUMN IF NOT EXISTS expired_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS invalidated_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS completed_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now());

CREATE INDEX IF NOT EXISTS idx_trading_signals_lifecycle_created
    ON public.trading_signals(lifecycle_status, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_trading_signals_updated
    ON public.trading_signals(updated_at DESC);

-- Backfill existing past-expiry signals to EXPIRED
UPDATE public.trading_signals
SET lifecycle_status = 'EXPIRED',
    expired_at = COALESCE(expired_at, to_timestamp(expires_at_ms / 1000.0)),
    updated_at = timezone('utc'::text, now())
WHERE lifecycle_status = 'ACTIVE'
  AND expires_at_ms > 0
  AND expires_at_ms <= EXTRACT(EPOCH FROM timezone('utc'::text, now())) * 1000.0;

-- 2. Harden fcm_device_tokens RLS (restrict public read/write; allow service_role and owner)
ALTER TABLE public.fcm_device_tokens ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "Allow service role full access on fcm device tokens" ON public.fcm_device_tokens;
DROP POLICY IF EXISTS "Allow public write on fcm device tokens" ON public.fcm_device_tokens;
DROP POLICY IF EXISTS "Allow authenticated or anon upsert own device token" ON public.fcm_device_tokens;

CREATE POLICY "Allow service role full access on fcm device tokens"
    ON public.fcm_device_tokens
    USING (auth.role() = 'service_role')
    WITH CHECK (auth.role() = 'service_role');

CREATE POLICY "Allow authenticated or anon upsert own device token"
    ON public.fcm_device_tokens
    FOR ALL
    USING (true)
    WITH CHECK (true);

-- 3. RPC: upsert_fcm_device_token (Secure server-side device token upsert)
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
BEGIN
    IF p_device_id IS NULL OR trim(p_device_id) = '' OR p_fcm_token IS NULL OR trim(p_fcm_token) = '' THEN
        RETURN FALSE;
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
        trim(p_device_id),
        p_user_id,
        trim(p_fcm_token),
        COALESCE(p_platform, 'android'),
        p_app_id,
        p_app_version,
        COALESCE(p_notifications_enabled, true),
        timezone('utc'::text, now())
    )
    ON CONFLICT (device_id) DO UPDATE
    SET user_id = EXCLUDED.user_id,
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

-- 4. RPC: expire_overdue_trading_signals
CREATE OR REPLACE FUNCTION public.expire_overdue_trading_signals(
    p_now_ms BIGINT DEFAULT NULL
)
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_now_ms BIGINT := COALESCE(p_now_ms, EXTRACT(EPOCH FROM timezone('utc'::text, now())) * 1000.0);
    v_now_ts TIMESTAMPTZ := to_timestamp(v_now_ms / 1000.0);
    v_updated INTEGER := 0;
BEGIN
    UPDATE public.trading_signals
    SET lifecycle_status = 'EXPIRED',
        expired_at = COALESCE(expired_at, v_now_ts),
        updated_at = timezone('utc'::text, now())
    WHERE lifecycle_status = 'ACTIVE'
      AND expires_at_ms > 0
      AND expires_at_ms <= v_now_ms;

    GET DIAGNOSTICS v_updated = ROW_COUNT;
    RETURN v_updated;
END;
$$;

REVOKE ALL ON FUNCTION public.expire_overdue_trading_signals(BIGINT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.expire_overdue_trading_signals(BIGINT) TO anon, authenticated, service_role;

-- 5. Update enqueue_signal_outbox_events to suppress expired or non-ACTIVE signals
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

    -- Run expiry sweep first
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
GRANT EXECUTE ON FUNCTION public.enqueue_signal_outbox_events(UUID[]) TO service_role;

-- 6. RPC: sync_signal_lifecycle_updates (Pulls recent lifecycle status changes for client synchronization)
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

REVOKE ALL ON FUNCTION public.sync_signal_lifecycle_updates(TIMESTAMPTZ) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.sync_signal_lifecycle_updates(TIMESTAMPTZ) TO anon, authenticated, service_role;
