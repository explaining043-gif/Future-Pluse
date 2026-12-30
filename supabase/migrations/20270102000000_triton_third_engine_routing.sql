-- =============================================================================
-- TRITON ENGINE — Third Independent Engine Routing & Isolated Tracking Tables
-- Strictly additive & idempotent. Zero changes to ATLAS or ORION records/rules.
-- =============================================================================

ALTER TABLE IF EXISTS public.user_engine_preferences
    ADD COLUMN IF NOT EXISTS triton_production_approved BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS triton_approved_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS triton_shadow_mode_enabled BOOLEAN NOT NULL DEFAULT TRUE;

-- Safely widen active_engine CHECK constraint to allow ATLAS, ORION, and TRITON
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'user_engine_preferences_active_engine_check'
          AND conrelid = 'public.user_engine_preferences'::regclass
    ) THEN
        ALTER TABLE public.user_engine_preferences
            DROP CONSTRAINT user_engine_preferences_active_engine_check;
    END IF;
    ALTER TABLE public.user_engine_preferences
        ADD CONSTRAINT user_engine_preferences_active_engine_check
        CHECK (active_engine IN ('ATLAS', 'ORION', 'TRITON'));
EXCEPTION
    WHEN undefined_table THEN
        NULL;
END $$;

-- Isolated TRITON Risk Firewall rejection log (never modifies ATLAS or ORION tables)
CREATE TABLE IF NOT EXISTS public.triton_signal_rejections (
    id BIGSERIAL PRIMARY KEY,
    user_id UUID REFERENCES auth.users(id) ON DELETE CASCADE,
    symbol TEXT NOT NULL,
    exchange TEXT NOT NULL DEFAULT 'BINANCE',
    timeframe TEXT NOT NULL,
    raw_direction TEXT NOT NULL,
    raw_technical_score INTEGER NOT NULL,
    rejection_reason TEXT NOT NULL,
    engine_version TEXT NOT NULL DEFAULT 'triton-classic-baseline-0.9.0',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Isolated TRITON performance tracking (never combined with ORION or ATLAS)
CREATE TABLE IF NOT EXISTS public.triton_performance_records (
    id BIGSERIAL PRIMARY KEY,
    user_id UUID REFERENCES auth.users(id) ON DELETE CASCADE,
    signal_id TEXT NOT NULL,
    exchange TEXT NOT NULL DEFAULT 'BINANCE',
    symbol TEXT NOT NULL,
    timeframe TEXT NOT NULL,
    direction TEXT NOT NULL,
    evaluation_mode TEXT NOT NULL DEFAULT 'LIVE', -- 'BACKTEST' | 'PAPER' | 'LIVE'
    outcome TEXT, -- 'WIN' | 'LOSS' | 'BREAKEVEN' | NULL
    pnl_pct DOUBLE PRECISION,
    net_rr DOUBLE PRECISION,
    engine_version TEXT NOT NULL DEFAULT 'triton-classic-baseline-0.9.0',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (signal_id, evaluation_mode)
);

ALTER TABLE public.triton_signal_rejections ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.triton_performance_records ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "triton_rejections_owner_select" ON public.triton_signal_rejections;
CREATE POLICY "triton_rejections_owner_select" ON public.triton_signal_rejections
    FOR SELECT USING (auth.uid() = user_id);

DROP POLICY IF EXISTS "triton_perf_owner_select" ON public.triton_performance_records;
CREATE POLICY "triton_perf_owner_select" ON public.triton_performance_records
    FOR SELECT USING (auth.uid() = user_id);
