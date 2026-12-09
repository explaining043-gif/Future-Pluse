-- FuturePlus AI-Guided Profit Management (MODE A: Strictly Isolated Read-Only Guidance)
-- Additive migration creating dedicated profit_guidance_* tables with strict auth.uid() & service_role RLS.
-- Zero modifications to trading_signals or existing Trade Tracking tables.
-- Zero storage of Bybit API keys or secrets.

-- 1. Persistent Lifecycles
CREATE TABLE IF NOT EXISTS public.profit_guidance_lifecycles (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    lifecycle_id TEXT NOT NULL,
    position_key TEXT NOT NULL,
    exchange_environment TEXT NOT NULL,
    symbol TEXT NOT NULL,
    side TEXT NOT NULL CHECK (side IN ('LONG', 'SHORT')),
    position_idx INTEGER NOT NULL DEFAULT 0,
    origin_kind TEXT NOT NULL,
    matched_signal_id TEXT,
    lifecycle_state TEXT NOT NULL,
    initial_quantity DOUBLE PRECISION NOT NULL CHECK (initial_quantity >= 0),
    current_quantity DOUBLE PRECISION NOT NULL CHECK (current_quantity >= 0),
    executed_partial_qty DOUBLE PRECISION NOT NULL DEFAULT 0 CHECK (executed_partial_qty >= 0),
    weighted_entry_price DOUBLE PRECISION NOT NULL CHECK (weighted_entry_price > 0),
    last_suggested_sl DOUBLE PRECISION,
    exchange_stop_loss DOUBLE PRECISION,
    exchange_take_profit DOUBLE PRECISION,
    accumulated_realized_pnl_usd DOUBLE PRECISION NOT NULL DEFAULT 0,
    primary_action TEXT NOT NULL,
    exchange_updated_at_ms BIGINT NOT NULL DEFAULT 0,
    last_analysis_at_ms BIGINT NOT NULL DEFAULT 0,
    opened_at_ms BIGINT NOT NULL DEFAULT 0,
    closed_at_ms BIGINT,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (user_id, lifecycle_id)
);

CREATE INDEX IF NOT EXISTS idx_profit_guidance_lifecycles_user_updated
    ON public.profit_guidance_lifecycles (user_id, exchange_updated_at_ms DESC);

-- 2. Latest Guidance Snapshots
CREATE TABLE IF NOT EXISTS public.profit_guidance_snapshots (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    lifecycle_id TEXT NOT NULL,
    position_key TEXT NOT NULL,
    symbol TEXT NOT NULL,
    side TEXT NOT NULL CHECK (side IN ('LONG', 'SHORT')),
    reference_price DOUBLE PRECISION NOT NULL,
    gross_unrealized_pnl_usd DOUBLE PRECISION NOT NULL,
    estimated_net_unrealized_pnl_usd DOUBLE PRECISION NOT NULL,
    net_roe_pct DOUBLE PRECISION NOT NULL,
    current_r_multiple DOUBLE PRECISION NOT NULL,
    net_break_even_price DOUBLE PRECISION,
    new_suggested_sl DOUBLE PRECISION,
    trend_health_score INTEGER,
    reversal_tier TEXT,
    primary_action TEXT NOT NULL,
    confidence_pct INTEGER NOT NULL DEFAULT 0,
    headline TEXT NOT NULL,
    explanation TEXT NOT NULL,
    captured_at_ms BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (user_id, lifecycle_id)
);

-- 3. Dynamic Profit Targets (TP1-TP3)
CREATE TABLE IF NOT EXISTS public.profit_guidance_targets (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    lifecycle_id TEXT NOT NULL,
    tp_index INTEGER NOT NULL CHECK (tp_index BETWEEN 1 AND 3),
    target_price DOUBLE PRECISION NOT NULL,
    rationale TEXT NOT NULL,
    net_risk_reward DOUBLE PRECISION NOT NULL,
    suggested_book_pct DOUBLE PRECISION NOT NULL,
    suggested_book_qty DOUBLE PRECISION NOT NULL,
    confidence_pct INTEGER NOT NULL DEFAULT 0,
    status TEXT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (user_id, lifecycle_id, tp_index)
);

-- 4. Chronological Guidance Decision History
CREATE TABLE IF NOT EXISTS public.profit_guidance_history (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    lifecycle_id TEXT NOT NULL,
    history_id TEXT NOT NULL,
    lifecycle_state TEXT NOT NULL,
    previous_action TEXT,
    new_action TEXT NOT NULL,
    trigger_price DOUBLE PRECISION NOT NULL,
    reason TEXT NOT NULL,
    occurred_at_ms BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (user_id, lifecycle_id, history_id)
);

-- 5. Deduplicated Guidance Notifications
CREATE TABLE IF NOT EXISTS public.profit_guidance_notifications (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    lifecycle_id TEXT NOT NULL,
    dedup_key TEXT NOT NULL,
    symbol TEXT NOT NULL,
    side TEXT NOT NULL CHECK (side IN ('LONG', 'SHORT')),
    alert_type TEXT NOT NULL,
    title TEXT NOT NULL,
    body TEXT NOT NULL,
    trigger_price DOUBLE PRECISION NOT NULL,
    created_at_ms BIGINT NOT NULL,
    acknowledged BOOLEAN NOT NULL DEFAULT false,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (user_id, dedup_key)
);

-- 6. Strict Row Level Security (Users access ONLY their own rows; service_role has administrative access)
ALTER TABLE public.profit_guidance_lifecycles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.profit_guidance_snapshots ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.profit_guidance_targets ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.profit_guidance_history ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.profit_guidance_notifications ENABLE ROW LEVEL SECURITY;

DO $$
DECLARE
    tbl TEXT;
BEGIN
    FOREACH tbl IN ARRAY ARRAY[
        'profit_guidance_lifecycles',
        'profit_guidance_snapshots',
        'profit_guidance_targets',
        'profit_guidance_history',
        'profit_guidance_notifications'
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
