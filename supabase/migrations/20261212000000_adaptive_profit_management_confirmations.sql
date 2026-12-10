-- FuturePlus Adaptive AI Profit Management Engine
-- Additive migration extending profit_guidance_* tables for Adaptive TP1, Adaptive Profit Runner,
-- User Confirmation Center recommendations, and Execution Audit records.
-- Strict RLS (auth.uid() = user_id & service_role). Never stores Bybit API keys or secrets.

-- 1. Extend profit_guidance_lifecycles with Adaptive TP1 & Runner fields
ALTER TABLE public.profit_guidance_lifecycles
    ADD COLUMN IF NOT EXISTS tp1_completed BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS tp1_executed_qty DOUBLE PRECISION NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS runner_state TEXT,
    ADD COLUMN IF NOT EXISTS runner_roi_pct DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS adaptive_tp1_decision TEXT;

-- 2. Extend profit_guidance_snapshots with Adaptive TP1, Runner, and Break-Even tier telemetry
ALTER TABLE public.profit_guidance_snapshots
    ADD COLUMN IF NOT EXISTS break_even_tier TEXT,
    ADD COLUMN IF NOT EXISTS adaptive_tp1_decision TEXT,
    ADD COLUMN IF NOT EXISTS runner_state TEXT,
    ADD COLUMN IF NOT EXISTS runner_roi_pct DOUBLE PRECISION;

-- 3. User Confirmation Center Pending / Resolved Recommendations
CREATE TABLE IF NOT EXISTS public.profit_guidance_confirmations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    confirmation_id TEXT NOT NULL,
    lifecycle_id TEXT NOT NULL,
    position_key TEXT NOT NULL,
    symbol TEXT NOT NULL,
    side TEXT NOT NULL CHECK (side IN ('LONG', 'SHORT')),
    position_idx INTEGER NOT NULL DEFAULT 0,
    action_type TEXT NOT NULL,
    status TEXT NOT NULL,
    title TEXT NOT NULL,
    reason TEXT NOT NULL,
    proposed_close_pct DOUBLE PRECISION,
    proposed_order_qty DOUBLE PRECISION,
    remaining_qty_after_action DOUBLE PRECISION,
    proposed_stop_loss DOUBLE PRECISION,
    current_exchange_stop_loss DOUBLE PRECISION,
    net_break_even_price DOUBLE PRECISION,
    trigger_price_at_creation DOUBLE PRECISION NOT NULL,
    estimated_gross_pnl_usd DOUBLE PRECISION,
    estimated_fees_and_funding_usd DOUBLE PRECISION,
    estimated_net_pnl_usd DOUBLE PRECISION,
    expected_net_rr DOUBLE PRECISION,
    idempotency_key TEXT NOT NULL,
    exchange_order_id TEXT,
    verified_fill_qty DOUBLE PRECISION,
    verified_fill_price DOUBLE PRECISION,
    resolution_note TEXT,
    created_at_ms BIGINT NOT NULL,
    expires_at_ms BIGINT NOT NULL,
    resolved_at_ms BIGINT,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (user_id, confirmation_id)
);

CREATE INDEX IF NOT EXISTS idx_profit_guidance_confirmations_user_created
    ON public.profit_guidance_confirmations (user_id, created_at_ms DESC);

-- 4. Execution Audit Trail (Verified Bybit order & trading-stop outcomes)
CREATE TABLE IF NOT EXISTS public.profit_guidance_executions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    audit_id TEXT NOT NULL,
    confirmation_id TEXT NOT NULL,
    lifecycle_id TEXT NOT NULL,
    position_key TEXT NOT NULL,
    symbol TEXT NOT NULL,
    side TEXT NOT NULL CHECK (side IN ('LONG', 'SHORT')),
    position_idx INTEGER NOT NULL DEFAULT 0,
    action_type TEXT NOT NULL,
    idempotency_key TEXT NOT NULL,
    requested_qty DOUBLE PRECISION,
    requested_sl DOUBLE PRECISION,
    status TEXT NOT NULL,
    exchange_order_id TEXT,
    filled_qty DOUBLE PRECISION,
    avg_fill_price DOUBLE PRECISION,
    realized_pnl_usd DOUBLE PRECISION,
    fee_usd DOUBLE PRECISION,
    failure_reason TEXT,
    created_at_ms BIGINT NOT NULL,
    verified_at_ms BIGINT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (user_id, audit_id)
);

CREATE INDEX IF NOT EXISTS idx_profit_guidance_executions_user_created
    ON public.profit_guidance_executions (user_id, created_at_ms DESC);

-- 5. Strict Row Level Security on new tables
ALTER TABLE public.profit_guidance_confirmations ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.profit_guidance_executions ENABLE ROW LEVEL SECURITY;

DO $$
DECLARE
    tbl TEXT;
BEGIN
    FOREACH tbl IN ARRAY ARRAY[
        'profit_guidance_confirmations',
        'profit_guidance_executions'
    ]
    LOOP
        EXECUTE format('DROP POLICY IF EXISTS "Users read own %1$s" ON public.%1$s', tbl);
        EXECUTE format('DROP POLICY IF EXISTS "Users insert own %1$s" ON public.%1$s', tbl);
        EXECUTE format('DROP POLICY IF EXISTS "Users update own %1$s" ON public.%1$s', tbl);
        EXECUTE format('DROP POLICY IF EXISTS "Users delete own %1$s" ON public.%1$s', tbl);
        EXECUTE format('DROP POLICY IF EXISTS "Service role full access %1$s" ON public.%1$s', tbl);

        EXECUTE format('CREATE POLICY "Users read own %1$s" ON public.%1$s FOR SELECT USING (auth.uid() = user_id)', tbl);
        EXECUTE format('CREATE POLICY "Users insert own %1$s" ON public.%1$s FOR INSERT WITH CHECK (auth.uid() = user_id)', tbl);
        EXECUTE format('CREATE POLICY "Users update own %1$s" ON public.%1$s FOR UPDATE USING (auth.uid() = user_id) WITH CHECK (auth.uid() = user_id)', tbl);
        EXECUTE format('CREATE POLICY "Users delete own %1$s" ON public.%1$s FOR DELETE USING (auth.uid() = user_id)', tbl);
        EXECUTE format('CREATE POLICY "Service role full access %1$s" ON public.%1$s FOR ALL USING (auth.role() = ''service_role'') WITH CHECK (auth.role() = ''service_role'')', tbl);
    END LOOP;
END $$;
