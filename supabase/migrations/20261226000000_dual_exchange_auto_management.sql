-- FuturePlus Dual Exchange Full Auto Position Management (Binance USD-M + Bybit V5)
-- Strictly additive migration preserving all existing trading_signals and profit_guidance_* tables.
-- Security:
--   * Every Auto Management switch defaults strictly to FALSE (OFF).
--   * Default environment is TESTNET; Live trading requires explicit live_trading_authorized = true.
--   * Encrypted API credential ciphertext is readable ONLY by service_role — never by authenticated clients.
--   * Strict Row Level Security (auth.uid() = user_id) on every user-owned table.

-- 1. Auto Management Settings (all switches default OFF)
CREATE TABLE IF NOT EXISTS public.auto_management_settings (
    user_id UUID PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
    global_enabled BOOLEAN NOT NULL DEFAULT false,
    binance_enabled BOOLEAN NOT NULL DEFAULT false,
    bybit_enabled BOOLEAN NOT NULL DEFAULT false,
    emergency_stop BOOLEAN NOT NULL DEFAULT false,
    automation_pause_lock BOOLEAN NOT NULL DEFAULT false,
    pause_reason TEXT,
    passive_tracking_enabled BOOLEAN NOT NULL DEFAULT true,
    environment TEXT NOT NULL DEFAULT 'TESTNET' CHECK (environment IN ('DEMO', 'TESTNET', 'LIVE')),
    live_trading_authorized BOOLEAN NOT NULL DEFAULT false,
    testnet_validation_passed BOOLEAN NOT NULL DEFAULT false,
    tp1_pct DOUBLE PRECISION NOT NULL DEFAULT 30.0 CHECK (tp1_pct >= 0 AND tp1_pct <= 100),
    tp2_pct DOUBLE PRECISION NOT NULL DEFAULT 30.0 CHECK (tp2_pct >= 0 AND tp2_pct <= 100),
    tp3_pct DOUBLE PRECISION NOT NULL DEFAULT 20.0 CHECK (tp3_pct >= 0 AND tp3_pct <= 100),
    runner_pct DOUBLE PRECISION NOT NULL DEFAULT 20.0 CHECK (runner_pct >= 0 AND runner_pct <= 100),
    break_even_trigger_r DOUBLE PRECISION NOT NULL DEFAULT 1.0 CHECK (break_even_trigger_r > 0),
    trailing_mode TEXT NOT NULL DEFAULT 'HYBRID' CHECK (trailing_mode IN ('ATR', 'SWING', 'HYBRID')),
    max_data_staleness_ms INTEGER NOT NULL DEFAULT 180000 CHECK (max_data_staleness_ms >= 15000),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    CHECK (tp1_pct + tp2_pct + tp3_pct + runner_pct <= 100.01)
);

-- 2. Exchange Credentials (AES-256-GCM encrypted server-side custody; NO client SELECT on secrets)
CREATE TABLE IF NOT EXISTS public.exchange_credentials (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    exchange TEXT NOT NULL CHECK (exchange IN ('BINANCE', 'BYBIT')),
    environment TEXT NOT NULL CHECK (environment IN ('DEMO', 'TESTNET', 'LIVE')),
    api_key_masked TEXT NOT NULL,
    encrypted_payload JSONB NOT NULL,
    key_version INTEGER NOT NULL DEFAULT 1,
    trade_only_confirmed BOOLEAN NOT NULL DEFAULT false,
    withdrawals_disabled_confirmed BOOLEAN NOT NULL DEFAULT false,
    ip_whitelist_recommended_ack BOOLEAN NOT NULL DEFAULT false,
    connection_status TEXT NOT NULL DEFAULT 'UNVERIFIED'
        CHECK (connection_status IN ('UNVERIFIED', 'CONNECTED', 'DISCONNECTED', 'PERMISSION_ERROR', 'RATE_LIMITED')),
    position_mode TEXT CHECK (position_mode IN ('ONE_WAY', 'HEDGE')),
    last_verified_at TIMESTAMPTZ,
    last_error TEXT,
    migrated_from_device BOOLEAN NOT NULL DEFAULT false,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (user_id, exchange, environment)
);

-- Client-safe metadata view (never exposes encrypted_payload)
CREATE OR REPLACE VIEW public.exchange_credentials_metadata
WITH (security_invoker = true) AS
SELECT
    id,
    user_id,
    exchange,
    environment,
    api_key_masked,
    key_version,
    trade_only_confirmed,
    withdrawals_disabled_confirmed,
    ip_whitelist_recommended_ack,
    connection_status,
    position_mode,
    last_verified_at,
    last_error,
    migrated_from_device,
    updated_at
FROM public.exchange_credentials;

-- 3. Managed Positions (extends profit_guidance_* lifecycle tracking with dual-exchange auto state)
CREATE TABLE IF NOT EXISTS public.managed_positions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    position_key TEXT NOT NULL,
    linked_lifecycle_id TEXT,
    exchange TEXT NOT NULL CHECK (exchange IN ('BINANCE', 'BYBIT')),
    environment TEXT NOT NULL CHECK (environment IN ('DEMO', 'TESTNET', 'LIVE')),
    symbol TEXT NOT NULL,
    side TEXT NOT NULL CHECK (side IN ('LONG', 'SHORT')),
    position_idx INTEGER NOT NULL DEFAULT 0,
    position_mode TEXT NOT NULL DEFAULT 'ONE_WAY' CHECK (position_mode IN ('ONE_WAY', 'HEDGE')),
    auto_manage_enabled BOOLEAN NOT NULL DEFAULT false,
    lifecycle_status TEXT NOT NULL DEFAULT 'DETECTED'
        CHECK (lifecycle_status IN ('DETECTED', 'ACTIVE', 'PAUSED', 'CLOSING', 'CLOSED', 'SYNC_LOST')),
    sync_status TEXT NOT NULL DEFAULT 'VERIFIED'
        CHECK (sync_status IN ('VERIFIED', 'STALE', 'DISCONNECTED', 'ERROR')),
    original_authorized_qty DOUBLE PRECISION NOT NULL CHECK (original_authorized_qty >= 0),
    confirmed_remaining_qty DOUBLE PRECISION NOT NULL CHECK (confirmed_remaining_qty >= 0),
    executed_partial_qty DOUBLE PRECISION NOT NULL DEFAULT 0 CHECK (executed_partial_qty >= 0),
    entry_price DOUBLE PRECISION NOT NULL CHECK (entry_price > 0),
    mark_price DOUBLE PRECISION NOT NULL CHECK (mark_price > 0),
    leverage DOUBLE PRECISION NOT NULL DEFAULT 1 CHECK (leverage >= 1),
    unrealized_pnl_usd DOUBLE PRECISION NOT NULL DEFAULT 0,
    realized_pnl_usd DOUBLE PRECISION NOT NULL DEFAULT 0,
    exchange_stop_loss DOUBLE PRECISION,
    exchange_take_profit DOUBLE PRECISION,
    liquidation_price DOUBLE PRECISION,
    tp1_completed BOOLEAN NOT NULL DEFAULT false,
    tp2_completed BOOLEAN NOT NULL DEFAULT false,
    tp3_completed BOOLEAN NOT NULL DEFAULT false,
    tp1_executed_qty DOUBLE PRECISION NOT NULL DEFAULT 0,
    tp2_executed_qty DOUBLE PRECISION NOT NULL DEFAULT 0,
    tp3_executed_qty DOUBLE PRECISION NOT NULL DEFAULT 0,
    break_even_activated BOOLEAN NOT NULL DEFAULT false,
    net_break_even_price DOUBLE PRECISION,
    trailing_stop_price DOUBLE PRECISION,
    trailing_mode TEXT DEFAULT 'HYBRID',
    last_ai_action TEXT,
    last_ai_confidence_pct DOUBLE PRECISION,
    last_ai_status TEXT,
    last_ai_summary TEXT,
    last_ai_invalidation TEXT,
    last_ai_evaluated_at_ms BIGINT,
    last_execution_status TEXT,
    last_execution_message TEXT,
    last_execution_at_ms BIGINT,
    exchange_updated_at_ms BIGINT NOT NULL DEFAULT 0,
    last_reconciled_at_ms BIGINT NOT NULL DEFAULT 0,
    opened_at_ms BIGINT NOT NULL DEFAULT 0,
    closed_at_ms BIGINT,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (user_id, position_key)
);

CREATE INDEX IF NOT EXISTS idx_managed_positions_user_status
    ON public.managed_positions (user_id, lifecycle_status, updated_at DESC);

-- 4. Position Management Events (deduplicated lifecycle & notification dispatch log)
CREATE TABLE IF NOT EXISTS public.position_management_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    position_key TEXT NOT NULL,
    dedup_key TEXT NOT NULL,
    event_type TEXT NOT NULL CHECK (event_type IN (
        'POSITION_DETECTED',
        'AUTO_MANAGEMENT_ENABLED',
        'TP1_COMPLETED',
        'TP2_COMPLETED',
        'TP3_COMPLETED',
        'BREAK_EVEN_ACTIVATED',
        'TRAILING_STOP_UPDATED',
        'PARTIAL_CLOSE_COMPLETED',
        'FINAL_POSITION_CLOSED',
        'EXECUTION_FAILED',
        'EXCHANGE_DISCONNECTED',
        'AUTOMATION_SUSPENDED',
        'EMERGENCY_STOP_ACTIVATED'
    )),
    severity TEXT NOT NULL DEFAULT 'INFO' CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    exchange TEXT CHECK (exchange IN ('BINANCE', 'BYBIT')),
    symbol TEXT,
    title TEXT NOT NULL,
    body TEXT NOT NULL,
    payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    notification_sent BOOLEAN NOT NULL DEFAULT false,
    occurred_at_ms BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (user_id, dedup_key)
);

CREATE INDEX IF NOT EXISTS idx_pos_mgmt_events_user_time
    ON public.position_management_events (user_id, occurred_at_ms DESC);

-- 5. Atomic Execution Locks (prevents concurrent workers from racing on the same position)
CREATE TABLE IF NOT EXISTS public.automation_execution_locks (
    lock_key TEXT PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    position_key TEXT NOT NULL,
    owner_id TEXT NOT NULL,
    acquired_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    expires_at TIMESTAMPTZ NOT NULL
);

-- 6. Execution Idempotency Registry (prevents duplicate TP/BE/trailing/close execution)
CREATE TABLE IF NOT EXISTS public.execution_idempotency (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    idempotency_key TEXT NOT NULL,
    position_key TEXT NOT NULL,
    action_type TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('CLAIMED', 'SUBMITTED', 'VERIFIED_FILLED', 'VERIFIED_PARTIAL', 'FAILED', 'CANCELLED')),
    exchange_order_id TEXT,
    client_order_id TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (user_id, idempotency_key)
);

-- 7. Immutable Management Audit Logs (append-only for users/service; no client UPDATE/DELETE)
CREATE TABLE IF NOT EXISTS public.management_audit_logs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    position_key TEXT,
    exchange TEXT CHECK (exchange IN ('BINANCE', 'BYBIT')),
    environment TEXT CHECK (environment IN ('DEMO', 'TESTNET', 'LIVE')),
    symbol TEXT,
    side TEXT CHECK (side IN ('LONG', 'SHORT')),
    action_type TEXT NOT NULL,
    outcome TEXT NOT NULL CHECK (outcome IN ('ALLOWED', 'VETOED', 'SUBMITTED', 'CONFIRMED', 'PARTIAL', 'FAILED', 'CANCELLED', 'PAUSED', 'EMERGENCY_STOP')),
    reason TEXT NOT NULL,
    idempotency_key TEXT,
    exchange_order_id TEXT,
    requested_qty DOUBLE PRECISION,
    filled_qty DOUBLE PRECISION,
    requested_price DOUBLE PRECISION,
    avg_fill_price DOUBLE PRECISION,
    fee_usd DOUBLE PRECISION,
    realized_pnl_usd DOUBLE PRECISION,
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_mgmt_audit_logs_user_created
    ON public.management_audit_logs (user_id, created_at DESC);

-- 8. Strict Row Level Security Policies
ALTER TABLE public.auto_management_settings ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.exchange_credentials ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.managed_positions ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.position_management_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.automation_execution_locks ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.execution_idempotency ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.management_audit_logs ENABLE ROW LEVEL SECURITY;

-- auto_management_settings: user reads & updates own (service_role full)
DROP POLICY IF EXISTS "Users read own auto_management_settings" ON public.auto_management_settings;
DROP POLICY IF EXISTS "Users insert own auto_management_settings" ON public.auto_management_settings;
DROP POLICY IF EXISTS "Users update own auto_management_settings" ON public.auto_management_settings;
DROP POLICY IF EXISTS "Service role full auto_management_settings" ON public.auto_management_settings;
CREATE POLICY "Users read own auto_management_settings" ON public.auto_management_settings FOR SELECT USING (auth.uid() = user_id);
CREATE POLICY "Users insert own auto_management_settings" ON public.auto_management_settings FOR INSERT WITH CHECK (auth.uid() = user_id);
CREATE POLICY "Users update own auto_management_settings" ON public.auto_management_settings FOR UPDATE USING (auth.uid() = user_id) WITH CHECK (auth.uid() = user_id);
CREATE POLICY "Service role full auto_management_settings" ON public.auto_management_settings FOR ALL USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');

-- exchange_credentials: ZERO direct client access to encrypted secrets; ONLY service_role
DROP POLICY IF EXISTS "Service role full exchange_credentials" ON public.exchange_credentials;
CREATE POLICY "Service role full exchange_credentials" ON public.exchange_credentials FOR ALL USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');
REVOKE ALL ON public.exchange_credentials FROM anon, authenticated;

-- managed_positions: user reads own and can toggle auto_manage_enabled/pause via Edge Function or owner policy; service_role full
DROP POLICY IF EXISTS "Users read own managed_positions" ON public.managed_positions;
DROP POLICY IF EXISTS "Service role full managed_positions" ON public.managed_positions;
CREATE POLICY "Users read own managed_positions" ON public.managed_positions FOR SELECT USING (auth.uid() = user_id);
CREATE POLICY "Service role full managed_positions" ON public.managed_positions FOR ALL USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');

-- position_management_events: user reads own; service_role full
DROP POLICY IF EXISTS "Users read own position_management_events" ON public.position_management_events;
DROP POLICY IF EXISTS "Service role full position_management_events" ON public.position_management_events;
CREATE POLICY "Users read own position_management_events" ON public.position_management_events FOR SELECT USING (auth.uid() = user_id);
CREATE POLICY "Service role full position_management_events" ON public.position_management_events FOR ALL USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');

-- automation_execution_locks: service_role only
DROP POLICY IF EXISTS "Service role full automation_execution_locks" ON public.automation_execution_locks;
CREATE POLICY "Service role full automation_execution_locks" ON public.automation_execution_locks FOR ALL USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');
REVOKE ALL ON public.automation_execution_locks FROM anon, authenticated;

-- execution_idempotency: service_role only
DROP POLICY IF EXISTS "Service role full execution_idempotency" ON public.execution_idempotency;
CREATE POLICY "Service role full execution_idempotency" ON public.execution_idempotency FOR ALL USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');
REVOKE ALL ON public.execution_idempotency FROM anon, authenticated;

-- management_audit_logs: append-only (users read own, NO client INSERT/UPDATE/DELETE)
DROP POLICY IF EXISTS "Users read own management_audit_logs" ON public.management_audit_logs;
DROP POLICY IF EXISTS "Service role full management_audit_logs" ON public.management_audit_logs;
CREATE POLICY "Users read own management_audit_logs" ON public.management_audit_logs FOR SELECT USING (auth.uid() = user_id);
CREATE POLICY "Service role full management_audit_logs" ON public.management_audit_logs FOR ALL USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');

-- 9. Atomic Execution Lock RPCs (service_role exclusive)
CREATE OR REPLACE FUNCTION public.claim_position_execution_lock(
    p_lock_key TEXT,
    p_user_id UUID,
    p_position_key TEXT,
    p_owner_id TEXT,
    p_ttl_seconds INTEGER DEFAULT 45
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_exp TIMESTAMPTZ := v_now + make_interval(secs => GREATEST(5, LEAST(300, p_ttl_seconds)));
BEGIN
    DELETE FROM public.automation_execution_locks
    WHERE lock_key = p_lock_key AND expires_at < v_now;

    INSERT INTO public.automation_execution_locks (lock_key, user_id, position_key, owner_id, acquired_at, expires_at)
    VALUES (p_lock_key, p_user_id, p_position_key, p_owner_id, v_now, v_exp)
    ON CONFLICT (lock_key) DO NOTHING;

    RETURN EXISTS (
        SELECT 1 FROM public.automation_execution_locks
        WHERE lock_key = p_lock_key AND owner_id = p_owner_id
    );
END;
$$;

CREATE OR REPLACE FUNCTION public.release_position_execution_lock(
    p_lock_key TEXT,
    p_owner_id TEXT
)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
    DELETE FROM public.automation_execution_locks
    WHERE lock_key = p_lock_key AND owner_id = p_owner_id;
END;
$$;

REVOKE ALL ON FUNCTION public.claim_position_execution_lock(TEXT, UUID, TEXT, TEXT, INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.claim_position_execution_lock(TEXT, UUID, TEXT, TEXT, INTEGER) TO service_role;

REVOKE ALL ON FUNCTION public.release_position_execution_lock(TEXT, TEXT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.release_position_execution_lock(TEXT, TEXT) TO service_role;
