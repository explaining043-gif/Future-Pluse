-- FuturePlus — ORION Next-Generation Adaptive AI Trading Engine
-- Strictly additive & isolated migration.
-- ZERO modifications to existing ATLAS tables (trading_signals, managed_positions, profit_guidance_*, etc.).
-- Safety defaults:
--   * active_engine defaults strictly to 'ATLAS' (never auto-switches users to ORION).
--   * orion_shadow_mode_enabled defaults to true (zero orders, zero competing production signals).
--   * orion_production_approved defaults to false (explicit user approval required).
--   * live_auto_trading_enabled defaults to false.
--   * Strict Row Level Security (auth.uid() = user_id) on every user-owned table.

-- 1. Dual Engine Selection Preferences (ATLAS default; ORION isolated opt-in / Shadow Mode)
CREATE TABLE IF NOT EXISTS public.user_engine_preferences (
    user_id UUID PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
    active_engine TEXT NOT NULL DEFAULT 'ATLAS'
        CHECK (active_engine IN ('ATLAS', 'ORION')),
    orion_shadow_mode_enabled BOOLEAN NOT NULL DEFAULT true,
    orion_production_approved BOOLEAN NOT NULL DEFAULT false,
    orion_approved_at TIMESTAMPTZ,
    live_auto_trading_enabled BOOLEAN NOT NULL DEFAULT false,
    engine_config_version TEXT NOT NULL DEFAULT 'orion-cfg-1.0.0',
    selection_revision BIGINT NOT NULL DEFAULT 1,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

-- Guardrail: cannot activate ORION as production active_engine unless explicitly approved
ALTER TABLE public.user_engine_preferences
    DROP CONSTRAINT IF EXISTS chk_orion_prod_approval;
ALTER TABLE public.user_engine_preferences
    ADD CONSTRAINT chk_orion_prod_approval
    CHECK (active_engine <> 'ORION' OR orion_production_approved = true);

-- 2. ORION Cloud Decision Records (completely separate from ATLAS trading_signals)
CREATE TABLE IF NOT EXISTS public.orion_signal_decisions (
    signal_id TEXT PRIMARY KEY,
    user_id UUID REFERENCES auth.users(id) ON DELETE CASCADE,
    exchange TEXT NOT NULL CHECK (exchange IN ('BINANCE', 'BYBIT')),
    symbol TEXT NOT NULL,
    engine_id TEXT NOT NULL DEFAULT 'ORION' CHECK (engine_id = 'ORION'),
    engine_version TEXT NOT NULL DEFAULT 'orion-1.0.0',
    configuration_version TEXT NOT NULL DEFAULT 'orion-cfg-1.0.0',
    timeframe TEXT NOT NULL CHECK (timeframe IN ('1D', '4H', '1H', '15m')),
    candle_timestamp BIGINT NOT NULL,
    candle_closed BOOLEAN NOT NULL DEFAULT false,
    direction TEXT NOT NULL CHECK (direction IN ('LONG', 'SHORT', 'NEUTRAL')),
    status TEXT NOT NULL CHECK (status IN ('EARLY_SETUP', 'MONITORING', 'CONFIRMED', 'WAIT', 'REJECTED', 'DATA_PENDING')),
    confidence_level TEXT NOT NULL CHECK (confidence_level IN ('HIGH', 'MEDIUM', 'LOW')),
    confidence_score DOUBLE PRECISION NOT NULL CHECK (confidence_score >= 0 AND confidence_score <= 100),
    adaptive_threshold DOUBLE PRECISION NOT NULL CHECK (adaptive_threshold >= 0 AND adaptive_threshold <= 100),
    market_regime TEXT NOT NULL,
    trend_lifecycle TEXT NOT NULL,
    selected_strategy TEXT NOT NULL,
    entry_timing_state TEXT NOT NULL,
    reversal_risk_level TEXT NOT NULL CHECK (reversal_risk_level IN ('LOW', 'MODERATE', 'HIGH', 'CRITICAL')),
    evidence_breakdown JSONB NOT NULL DEFAULT '{}'::jsonb,
    mtf_matrix JSONB NOT NULL DEFAULT '{}'::jsonb,
    annotations_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    entry_price DOUBLE PRECISION,
    stop_loss DOUBLE PRECISION,
    take_profit_levels JSONB NOT NULL DEFAULT '[]'::jsonb,
    net_risk_reward DOUBLE PRECISION,
    estimated_fee_slippage_pct DOUBLE PRECISION,
    invalidation_reason TEXT,
    status_transition_reason TEXT,
    ai_vision_status TEXT NOT NULL DEFAULT 'NOT_NEEDED'
        CHECK (ai_vision_status IN ('NOT_NEEDED', 'CACHED', 'VERIFIED', 'UNCERTAIN', 'CONFLICT', 'SKIPPED_BUDGET')),
    is_shadow_mode BOOLEAN NOT NULL DEFAULT true,
    selection_revision BIGINT NOT NULL DEFAULT 1,
    notification_sent_at TIMESTAMPTZ,
    decision_timestamp TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    idempotency_key TEXT NOT NULL UNIQUE,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_orion_decisions_symbol_ts
    ON public.orion_signal_decisions (exchange, symbol, candle_timestamp DESC);
CREATE INDEX IF NOT EXISTS idx_orion_decisions_user_status
    ON public.orion_signal_decisions (user_id, status, decision_timestamp DESC);
CREATE INDEX IF NOT EXISTS idx_orion_decisions_shadow
    ON public.orion_signal_decisions (is_shadow_mode, decision_timestamp DESC);

-- Prevent stale Cloud workers from overwriting a newer ORION decision
CREATE OR REPLACE FUNCTION public.prevent_stale_orion_decision_overwrite()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    IF NEW.candle_timestamp < OLD.candle_timestamp THEN
        RAISE EXCEPTION 'Stale ORION decision rejected: candle_timestamp % < existing %',
            NEW.candle_timestamp, OLD.candle_timestamp;
    END IF;
    IF NEW.candle_timestamp = OLD.candle_timestamp AND NEW.decision_timestamp < OLD.decision_timestamp THEN
        RAISE EXCEPTION 'Stale ORION decision rejected: decision_timestamp % < existing %',
            NEW.decision_timestamp, OLD.decision_timestamp;
    END IF;
    NEW.updated_at := timezone('utc'::text, now());
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_orion_no_stale_overwrite ON public.orion_signal_decisions;
CREATE TRIGGER trg_orion_no_stale_overwrite
    BEFORE UPDATE ON public.orion_signal_decisions
    FOR EACH ROW
    EXECUTE FUNCTION public.prevent_stale_orion_decision_overwrite();

-- 3. Immutable Status Transition History (prevents duplicate alerts & preserves audit trail)
CREATE TABLE IF NOT EXISTS public.orion_signal_status_history (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    signal_id TEXT NOT NULL REFERENCES public.orion_signal_decisions(signal_id) ON DELETE CASCADE,
    user_id UUID REFERENCES auth.users(id) ON DELETE CASCADE,
    previous_status TEXT,
    new_status TEXT NOT NULL CHECK (new_status IN ('EARLY_SETUP', 'MONITORING', 'CONFIRMED', 'WAIT', 'REJECTED', 'DATA_PENDING')),
    transition_reason TEXT NOT NULL,
    confidence_score DOUBLE PRECISION,
    candle_timestamp BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (signal_id, new_status, candle_timestamp)
);

CREATE INDEX IF NOT EXISTS idx_orion_status_history_signal
    ON public.orion_signal_status_history (signal_id, created_at DESC);

-- 4. Shadow Mode Hypothetical Outcome Tracking (strictly zero orders, zero ATLAS mutation)
CREATE TABLE IF NOT EXISTS public.orion_shadow_evaluations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    signal_id TEXT NOT NULL REFERENCES public.orion_signal_decisions(signal_id) ON DELETE CASCADE,
    user_id UUID REFERENCES auth.users(id) ON DELETE CASCADE,
    exchange TEXT NOT NULL CHECK (exchange IN ('BINANCE', 'BYBIT')),
    symbol TEXT NOT NULL,
    direction TEXT NOT NULL CHECK (direction IN ('LONG', 'SHORT')),
    hypothetical_entry DOUBLE PRECISION NOT NULL,
    hypothetical_sl DOUBLE PRECISION NOT NULL,
    hypothetical_tp1 DOUBLE PRECISION NOT NULL,
    hypothetical_tp2 DOUBLE PRECISION,
    hypothetical_tp3 DOUBLE PRECISION,
    outcome_status TEXT NOT NULL DEFAULT 'OPEN'
        CHECK (outcome_status IN ('OPEN', 'TP1_HIT', 'TP2_HIT', 'TP3_HIT', 'SL_HIT', 'EXPIRED', 'INVALIDATED')),
    max_favorable_excursion_pct DOUBLE PRECISION NOT NULL DEFAULT 0,
    max_adverse_excursion_pct DOUBLE PRECISION NOT NULL DEFAULT 0,
    net_pnl_pct_after_costs DOUBLE PRECISION,
    was_late_entry BOOLEAN NOT NULL DEFAULT false,
    was_false_confirmation BOOLEAN NOT NULL DEFAULT false,
    atlas_comparison_signal_id TEXT,
    atlas_comparison_outcome TEXT,
    evaluated_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (signal_id)
);

CREATE INDEX IF NOT EXISTS idx_orion_shadow_eval_outcome
    ON public.orion_shadow_evaluations (outcome_status, created_at DESC);

-- 5. Selective AI Vision Cache (free-tier quota conservation)
CREATE TABLE IF NOT EXISTS public.orion_ai_vision_cache (
    cache_key TEXT PRIMARY KEY,
    exchange TEXT NOT NULL CHECK (exchange IN ('BINANCE', 'BYBIT')),
    symbol TEXT NOT NULL,
    timeframe TEXT NOT NULL CHECK (timeframe IN ('1D', '4H', '1H', '15m')),
    candle_timestamp BIGINT NOT NULL,
    context_hash TEXT NOT NULL,
    visual_status TEXT NOT NULL CHECK (visual_status IN ('VERIFIED', 'UNCERTAIN', 'CONFLICT')),
    visual_summary TEXT NOT NULL,
    confidence_adjustment DOUBLE PRECISION NOT NULL DEFAULT 0,
    raw_conflict_detected BOOLEAN NOT NULL DEFAULT false,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

-- 6. Deterministic Backtest Runs (real historical runs only; never fabricated)
CREATE TABLE IF NOT EXISTS public.orion_backtest_runs (
    run_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID REFERENCES auth.users(id) ON DELETE CASCADE,
    engine_version TEXT NOT NULL DEFAULT 'orion-1.0.0',
    exchange TEXT NOT NULL CHECK (exchange IN ('BINANCE', 'BYBIT')),
    symbol TEXT NOT NULL,
    start_candle_ts BIGINT NOT NULL,
    end_candle_ts BIGINT NOT NULL,
    total_trades INTEGER NOT NULL DEFAULT 0,
    win_rate_pct DOUBLE PRECISION NOT NULL DEFAULT 0,
    loss_rate_pct DOUBLE PRECISION NOT NULL DEFAULT 0,
    net_profit_pct_after_costs DOUBLE PRECISION NOT NULL DEFAULT 0,
    profit_factor DOUBLE PRECISION NOT NULL DEFAULT 0,
    max_drawdown_pct DOUBLE PRECISION NOT NULL DEFAULT 0,
    avg_net_rr DOUBLE PRECISION NOT NULL DEFAULT 0,
    expectancy_r DOUBLE PRECISION NOT NULL DEFAULT 0,
    late_entry_count INTEGER NOT NULL DEFAULT 0,
    fee_pct_round_trip DOUBLE PRECISION NOT NULL,
    slippage_pct_round_trip DOUBLE PRECISION NOT NULL,
    funding_cost_assumption_pct DOUBLE PRECISION NOT NULL,
    metrics_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

-- Row Level Security
ALTER TABLE public.user_engine_preferences ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.orion_signal_decisions ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.orion_signal_status_history ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.orion_shadow_evaluations ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.orion_ai_vision_cache ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.orion_backtest_runs ENABLE ROW LEVEL SECURITY;

-- user_engine_preferences: user owns own row
DROP POLICY IF EXISTS "Users select own engine prefs" ON public.user_engine_preferences;
CREATE POLICY "Users select own engine prefs" ON public.user_engine_preferences
    FOR SELECT TO authenticated USING (auth.uid() = user_id);
DROP POLICY IF EXISTS "Users insert own engine prefs" ON public.user_engine_preferences;
CREATE POLICY "Users insert own engine prefs" ON public.user_engine_preferences
    FOR INSERT TO authenticated WITH CHECK (auth.uid() = user_id);
DROP POLICY IF EXISTS "Users update own engine prefs" ON public.user_engine_preferences;
CREATE POLICY "Users update own engine prefs" ON public.user_engine_preferences
    FOR UPDATE TO authenticated USING (auth.uid() = user_id) WITH CHECK (auth.uid() = user_id);

-- orion_signal_decisions: authenticated users read their own OR global shadow snapshots (user_id IS NULL); only service_role writes
DROP POLICY IF EXISTS "Users read own or global orion decisions" ON public.orion_signal_decisions;
CREATE POLICY "Users read own or global orion decisions" ON public.orion_signal_decisions
    FOR SELECT TO authenticated USING (user_id IS NULL OR auth.uid() = user_id);

-- orion_signal_status_history: read own or global shadow snapshots
DROP POLICY IF EXISTS "Users read own or global orion history" ON public.orion_signal_status_history;
CREATE POLICY "Users read own or global orion history" ON public.orion_signal_status_history
    FOR SELECT TO authenticated USING (user_id IS NULL OR auth.uid() = user_id);

-- orion_shadow_evaluations: read own or global shadow evaluations
DROP POLICY IF EXISTS "Users read own or global orion shadow evals" ON public.orion_shadow_evaluations;
CREATE POLICY "Users read own or global orion shadow evals" ON public.orion_shadow_evaluations
    FOR SELECT TO authenticated USING (user_id IS NULL OR auth.uid() = user_id);

-- orion_ai_vision_cache: service_role only (no client access needed)
DROP POLICY IF EXISTS "Service role only vision cache" ON public.orion_ai_vision_cache;
CREATE POLICY "Service role only vision cache" ON public.orion_ai_vision_cache
    FOR ALL TO service_role USING (true) WITH CHECK (true);

-- orion_backtest_runs: read own or global backtests
DROP POLICY IF EXISTS "Users read own or global orion backtests" ON public.orion_backtest_runs;
CREATE POLICY "Users read own or global orion backtests" ON public.orion_backtest_runs
    FOR SELECT TO authenticated USING (user_id IS NULL OR auth.uid() = user_id);
