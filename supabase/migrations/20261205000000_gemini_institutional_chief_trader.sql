-- ============================================================================
-- Migration: 20261205000000_gemini_institutional_chief_trader.sql
-- Description: Full Institutional Gemini AI Chief Trader & Predictive Entry Zones
-- Author: FuturePlus Institutional Trading Systems Architect
-- ============================================================================

-- 1. AI Model Versions tracking
CREATE TABLE IF NOT EXISTS public.ai_model_versions (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    model_name TEXT NOT NULL,
    prompt_version TEXT NOT NULL,
    system_role TEXT NOT NULL DEFAULT 'CHIEF_TRADER',
    tool_count INTEGER NOT NULL DEFAULT 27,
    max_tool_iterations INTEGER NOT NULL DEFAULT 4,
    temperature NUMERIC(3, 2) NOT NULL DEFAULT 0.20,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE(model_name, prompt_version)
);

ALTER TABLE public.ai_model_versions ENABLE ROW LEVEL SECURITY;
DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'ai_model_versions' AND policyname = 'Allow public read access on ai_model_versions') THEN
        CREATE POLICY "Allow public read access on ai_model_versions"
            ON public.ai_model_versions FOR SELECT
            USING (true);
    END IF;
END $$;

-- 2. AI Market Analyses
CREATE TABLE IF NOT EXISTS public.ai_market_analyses (
    analysis_id TEXT PRIMARY KEY,
    symbol TEXT NOT NULL,
    market_data_timestamp_ms BIGINT NOT NULL,
    current_price NUMERIC(18, 8) NOT NULL,
    market_regime TEXT NOT NULL,
    macro_bias TEXT NOT NULL,
    primary_direction TEXT NOT NULL,
    selected_scenario TEXT NOT NULL,
    model_used TEXT NOT NULL,
    prompt_version TEXT NOT NULL,
    full_analysis_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_ai_market_analyses_symbol
    ON public.ai_market_analyses(symbol, created_at DESC);

ALTER TABLE public.ai_market_analyses ENABLE ROW LEVEL SECURITY;
DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'ai_market_analyses' AND policyname = 'Allow public read access on ai_market_analyses') THEN
        CREATE POLICY "Allow public read access on ai_market_analyses"
            ON public.ai_market_analyses FOR SELECT
            USING (true);
    END IF;
END $$;

-- 3. AI Forecast Scenarios (Bullish and Bearish Scenarios)
CREATE TABLE IF NOT EXISTS public.ai_forecast_scenarios (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    forecast_id TEXT NOT NULL,
    symbol TEXT NOT NULL,
    scenario_type TEXT NOT NULL CHECK (scenario_type IN ('BULLISH', 'BEARISH')),
    direction TEXT NOT NULL CHECK (direction IN ('LONG', 'SHORT', 'NEUTRAL')),
    rationale TEXT NOT NULL,
    supporting_structure TEXT NOT NULL,
    key_support NUMERIC(18, 8) NOT NULL,
    key_resistance NUMERIC(18, 8) NOT NULL,
    liquidity_targets TEXT[] NOT NULL DEFAULT '{}'::text[],
    fibonacci_confluence TEXT NOT NULL,
    elliott_wave_interpretation TEXT NOT NULL,
    confirmation_conditions TEXT[] NOT NULL DEFAULT '{}'::text[],
    invalidation_level NUMERIC(18, 8) NOT NULL,
    target_areas TEXT[] NOT NULL DEFAULT '{}'::text[],
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_ai_forecast_scenarios_forecast
    ON public.ai_forecast_scenarios(forecast_id);

ALTER TABLE public.ai_forecast_scenarios ENABLE ROW LEVEL SECURITY;
DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'ai_forecast_scenarios' AND policyname = 'Allow public read access on ai_forecast_scenarios') THEN
        CREATE POLICY "Allow public read access on ai_forecast_scenarios"
            ON public.ai_forecast_scenarios FOR SELECT
            USING (true);
    END IF;
END $$;

-- 4. AI Predictive Entry Setups (Zones & Watcher State)
CREATE TABLE IF NOT EXISTS public.ai_entry_setups (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    forecast_id TEXT NOT NULL,
    symbol TEXT NOT NULL,
    direction TEXT NOT NULL CHECK (direction IN ('LONG', 'SHORT')),
    entry_zone_low NUMERIC(18, 8) NOT NULL,
    entry_zone_high NUMERIC(18, 8) NOT NULL,
    preferred_entry_price NUMERIC(18, 8) NOT NULL,
    structural_stop_loss NUMERIC(18, 8) NOT NULL,
    tp1 NUMERIC(18, 8) NOT NULL,
    tp2 NUMERIC(18, 8) NOT NULL,
    tp3 NUMERIC(18, 8) NOT NULL,
    expected_risk_reward NUMERIC(6, 2) NOT NULL,
    invalidation_price NUMERIC(18, 8) NOT NULL,
    confirmation_conditions TEXT[] NOT NULL DEFAULT '{}'::text[],
    setup_status TEXT NOT NULL DEFAULT 'WATCHING_ZONE'
        CHECK (setup_status IN ('WATCHING_ZONE', 'ZONE_REACHED', 'CONFIRMED_LONG', 'CONFIRMED_SHORT', 'WAIT', 'REJECTED', 'INVALIDATED', 'EXPIRED')),
    status_reason TEXT,
    expires_at_ms BIGINT NOT NULL,
    setup_payload_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    confirmed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_ai_entry_setups_status
    ON public.ai_entry_setups(setup_status, symbol);

CREATE INDEX IF NOT EXISTS idx_ai_entry_setups_symbol
    ON public.ai_entry_setups(symbol, created_at DESC);

ALTER TABLE public.ai_entry_setups ENABLE ROW LEVEL SECURITY;
DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'ai_entry_setups' AND policyname = 'Allow public read access on ai_entry_setups') THEN
        CREATE POLICY "Allow public read access on ai_entry_setups"
            ON public.ai_entry_setups FOR SELECT
            USING (true);
    END IF;
END $$;

-- 5. AI Confirmation Checks (12-Gate audit & Risk Firewall)
CREATE TABLE IF NOT EXISTS public.ai_confirmation_checks (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    setup_id UUID REFERENCES public.ai_entry_setups(id) ON DELETE CASCADE,
    symbol TEXT NOT NULL,
    direction TEXT NOT NULL,
    decision TEXT NOT NULL,
    audit_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    risk_firewall_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    execution_price NUMERIC(18, 8) NOT NULL,
    passed_checks INTEGER NOT NULL DEFAULT 0,
    reason TEXT NOT NULL,
    checked_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_ai_confirmation_checks_setup
    ON public.ai_confirmation_checks(setup_id, checked_at DESC);

ALTER TABLE public.ai_confirmation_checks ENABLE ROW LEVEL SECURITY;
DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'ai_confirmation_checks' AND policyname = 'Allow public read access on ai_confirmation_checks') THEN
        CREATE POLICY "Allow public read access on ai_confirmation_checks"
            ON public.ai_confirmation_checks FOR SELECT
            USING (true);
    END IF;
END $$;

-- 6. AI Tool Call Logs
CREATE TABLE IF NOT EXISTS public.ai_tool_call_logs (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    analysis_id TEXT NOT NULL,
    symbol TEXT NOT NULL,
    tool_name TEXT NOT NULL,
    args_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    result_summary TEXT NOT NULL,
    execution_time_ms INTEGER NOT NULL DEFAULT 0,
    success BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_ai_tool_call_logs_analysis
    ON public.ai_tool_call_logs(analysis_id);

ALTER TABLE public.ai_tool_call_logs ENABLE ROW LEVEL SECURITY;
DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'ai_tool_call_logs' AND policyname = 'Allow public read access on ai_tool_call_logs') THEN
        CREATE POLICY "Allow public read access on ai_tool_call_logs"
            ON public.ai_tool_call_logs FOR SELECT
            USING (true);
    END IF;
END $$;

-- 7. AI Decision History
CREATE TABLE IF NOT EXISTS public.ai_decision_history (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    symbol TEXT NOT NULL,
    event_type TEXT NOT NULL,
    prior_state TEXT NOT NULL,
    new_state TEXT NOT NULL,
    price NUMERIC(18, 8) NOT NULL,
    reason TEXT NOT NULL,
    metadata_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_ai_decision_history_symbol
    ON public.ai_decision_history(symbol, created_at DESC);

ALTER TABLE public.ai_decision_history ENABLE ROW LEVEL SECURITY;
DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'ai_decision_history' AND policyname = 'Allow public read access on ai_decision_history') THEN
        CREATE POLICY "Allow public read access on ai_decision_history"
            ON public.ai_decision_history FOR SELECT
            USING (true);
    END IF;
END $$;

-- 8. AI Forecast Performance (P&L and outcome tracking)
CREATE TABLE IF NOT EXISTS public.ai_forecast_performance (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    setup_id UUID REFERENCES public.ai_entry_setups(id) ON DELETE CASCADE,
    symbol TEXT NOT NULL,
    direction TEXT NOT NULL,
    entry_price NUMERIC(18, 8) NOT NULL,
    exit_price NUMERIC(18, 8),
    highest_favorable_price NUMERIC(18, 8),
    lowest_adverse_price NUMERIC(18, 8),
    outcome TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (outcome IN ('ACTIVE', 'TP1_HIT', 'TP2_HIT', 'TP3_HIT', 'STOPPED_OUT', 'EXPIRED', 'INVALIDATED')),
    realized_rr NUMERIC(6, 2) DEFAULT 0.00,
    net_pnl_pct NUMERIC(6, 2) DEFAULT 0.00,
    closed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_ai_forecast_performance_symbol
    ON public.ai_forecast_performance(symbol, outcome);

ALTER TABLE public.ai_forecast_performance ENABLE ROW LEVEL SECURITY;
DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'ai_forecast_performance' AND policyname = 'Allow public read access on ai_forecast_performance') THEN
        CREATE POLICY "Allow public read access on ai_forecast_performance"
            ON public.ai_forecast_performance FOR SELECT
            USING (true);
    END IF;
END $$;

-- Grant service_role full management permissions on all new AI tables
GRANT ALL ON public.ai_model_versions TO service_role;
GRANT ALL ON public.ai_market_analyses TO service_role;
GRANT ALL ON public.ai_forecast_scenarios TO service_role;
GRANT ALL ON public.ai_entry_setups TO service_role;
GRANT ALL ON public.ai_confirmation_checks TO service_role;
GRANT ALL ON public.ai_tool_call_logs TO service_role;
GRANT ALL ON public.ai_decision_history TO service_role;
GRANT ALL ON public.ai_forecast_performance TO service_role;
