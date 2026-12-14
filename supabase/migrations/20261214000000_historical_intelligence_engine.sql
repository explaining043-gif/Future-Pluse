-- FuturePlus Maximum Historical Intelligence Engine
-- Comprehensive Historical Market Data, Pattern Features, Market Structure, Similarity, and Validation Tables
-- Tiered storage compatible with Supabase Free Tier: chunked candle blocks + extracted analytical feature vectors.

-- 1. Chunked Historical Market Data (Compressed / Batched OHLCV storage)
CREATE TABLE IF NOT EXISTS public.historical_market_data (
    id BIGSERIAL PRIMARY KEY,
    symbol TEXT NOT NULL,
    timeframe TEXT NOT NULL,
    start_time BIGINT NOT NULL,
    end_time BIGINT NOT NULL,
    candle_count INTEGER NOT NULL,
    candles_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    is_verified BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (symbol, timeframe, start_time)
);

CREATE INDEX IF NOT EXISTS idx_historical_market_data_lookup
    ON public.historical_market_data (symbol, timeframe, start_time DESC, end_time DESC);

-- 2. Historical Synchronization Status
CREATE TABLE IF NOT EXISTS public.historical_data_sync_status (
    symbol TEXT NOT NULL,
    timeframe TEXT NOT NULL,
    earliest_candle_time BIGINT,
    latest_candle_time BIGINT,
    total_candles BIGINT NOT NULL DEFAULT 0,
    is_complete BOOLEAN NOT NULL DEFAULT false,
    last_synced_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    gap_count INTEGER NOT NULL DEFAULT 0,
    sync_cursor BIGINT,
    listing_time BIGINT,
    data_quality_pct DOUBLE PRECISION NOT NULL DEFAULT 100.0,
    PRIMARY KEY (symbol, timeframe)
);

CREATE INDEX IF NOT EXISTS idx_historical_sync_status_lookup
    ON public.historical_data_sync_status (symbol, timeframe);

-- 3. Historical Data Gaps Tracking
CREATE TABLE IF NOT EXISTS public.historical_data_gaps (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    symbol TEXT NOT NULL,
    timeframe TEXT NOT NULL,
    gap_start_time BIGINT NOT NULL,
    gap_end_time BIGINT NOT NULL,
    missing_count INTEGER NOT NULL DEFAULT 1,
    is_repaired BOOLEAN NOT NULL DEFAULT false,
    detected_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    repaired_at TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_historical_gaps_unrepaired
    ON public.historical_data_gaps (symbol, timeframe, is_repaired);

-- 4. Extracted Quantitative Pattern Features (High-Speed Analytical Store)
CREATE TABLE IF NOT EXISTS public.historical_pattern_features (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    symbol TEXT NOT NULL,
    timeframe TEXT NOT NULL,
    candle_time BIGINT NOT NULL,
    close_price DOUBLE PRECISION NOT NULL,
    regime TEXT NOT NULL,
    lifecycle_stage TEXT NOT NULL,
    directional_bias TEXT NOT NULL,
    rsi14 DOUBLE PRECISION NOT NULL,
    macd_hist DOUBLE PRECISION NOT NULL,
    adx14 DOUBLE PRECISION NOT NULL,
    atr_pct DOUBLE PRECISION NOT NULL,
    bb_width_pct DOUBLE PRECISION NOT NULL,
    volume_ratio DOUBLE PRECISION NOT NULL,
    candle_pattern TEXT,
    structure_state TEXT NOT NULL,
    has_sweep BOOLEAN NOT NULL DEFAULT false,
    has_breakout BOOLEAN NOT NULL DEFAULT false,
    feature_vector JSONB NOT NULL DEFAULT '[]'::jsonb,
    fwd_mfe_pct DOUBLE PRECISION,
    fwd_mae_pct DOUBLE PRECISION,
    fwd_return_pct DOUBLE PRECISION,
    tp1_reached BOOLEAN,
    sl_reached BOOLEAN,
    bars_to_outcome INTEGER,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (symbol, timeframe, candle_time)
);

CREATE INDEX IF NOT EXISTS idx_historical_pattern_features_query
    ON public.historical_pattern_features (symbol, timeframe, candle_time DESC);

CREATE INDEX IF NOT EXISTS idx_historical_pattern_features_regime
    ON public.historical_pattern_features (regime, lifecycle_stage);

-- 5. Historical Market Structure (Confirmed Swings, S/R, Order Blocks, FVGs)
CREATE TABLE IF NOT EXISTS public.historical_market_structure (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    symbol TEXT NOT NULL,
    timeframe TEXT NOT NULL,
    candle_time BIGINT NOT NULL,
    structure_type TEXT NOT NULL,
    price_level DOUBLE PRECISION NOT NULL,
    secondary_price DOUBLE PRECISION,
    is_confirmed BOOLEAN NOT NULL DEFAULT true,
    strength_score INTEGER NOT NULL DEFAULT 50,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_historical_market_structure_lookup
    ON public.historical_market_structure (symbol, timeframe, candle_time DESC);

-- 6. Historical Pattern Matches (Cached Real-Time Similarity Inferences)
CREATE TABLE IF NOT EXISTS public.historical_pattern_matches (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    symbol TEXT NOT NULL,
    timeframe TEXT NOT NULL,
    query_candle_time BIGINT NOT NULL,
    matches_count INTEGER NOT NULL,
    avg_similarity_score DOUBLE PRECISION NOT NULL,
    bullish_outcome_pct DOUBLE PRECISION NOT NULL,
    bearish_outcome_pct DOUBLE PRECISION NOT NULL,
    avg_mfe_pct DOUBLE PRECISION NOT NULL,
    avg_mae_pct DOUBLE PRECISION NOT NULL,
    tp1_hit_rate_pct DOUBLE PRECISION NOT NULL,
    sl_hit_rate_pct DOUBLE PRECISION NOT NULL,
    evidence_reliability TEXT NOT NULL,
    summary TEXT NOT NULL,
    matches_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (symbol, timeframe, query_candle_time)
);

CREATE INDEX IF NOT EXISTS idx_historical_pattern_matches_lookup
    ON public.historical_pattern_matches (symbol, timeframe, query_candle_time DESC);

-- 7. Historical Validation & Backtesting Results
CREATE TABLE IF NOT EXISTS public.historical_validation_results (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    symbol TEXT NOT NULL,
    timeframe TEXT NOT NULL,
    validation_type TEXT NOT NULL,
    start_time BIGINT NOT NULL,
    end_time BIGINT NOT NULL,
    total_trades INTEGER NOT NULL,
    win_rate_pct DOUBLE PRECISION NOT NULL,
    profit_factor DOUBLE PRECISION NOT NULL,
    net_profit_r DOUBLE PRECISION NOT NULL,
    max_drawdown_pct DOUBLE PRECISION NOT NULL,
    avg_reward_risk DOUBLE PRECISION NOT NULL,
    mfe_avg_pct DOUBLE PRECISION NOT NULL,
    mae_avg_pct DOUBLE PRECISION NOT NULL,
    tp1_hit_rate_pct DOUBLE PRECISION NOT NULL,
    sl_hit_rate_pct DOUBLE PRECISION NOT NULL,
    metrics_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_historical_validation_results_lookup
    ON public.historical_validation_results (symbol, timeframe, created_at DESC);

-- Enable Row Level Security (RLS) on all historical tables
ALTER TABLE public.historical_market_data ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.historical_data_sync_status ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.historical_data_gaps ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.historical_pattern_features ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.historical_market_structure ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.historical_pattern_matches ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.historical_validation_results ENABLE ROW LEVEL SECURITY;

-- Read policies for Authenticated and Anon users
CREATE POLICY "historical_market_data_select_policy"
    ON public.historical_market_data FOR SELECT
    TO anon, authenticated
    USING (true);

CREATE POLICY "historical_data_sync_status_select_policy"
    ON public.historical_data_sync_status FOR SELECT
    TO anon, authenticated
    USING (true);

CREATE POLICY "historical_data_gaps_select_policy"
    ON public.historical_data_gaps FOR SELECT
    TO anon, authenticated
    USING (true);

CREATE POLICY "historical_pattern_features_select_policy"
    ON public.historical_pattern_features FOR SELECT
    TO anon, authenticated
    USING (true);

CREATE POLICY "historical_market_structure_select_policy"
    ON public.historical_market_structure FOR SELECT
    TO anon, authenticated
    USING (true);

CREATE POLICY "historical_pattern_matches_select_policy"
    ON public.historical_pattern_matches FOR SELECT
    TO anon, authenticated
    USING (true);

CREATE POLICY "historical_validation_results_select_policy"
    ON public.historical_validation_results FOR SELECT
    TO anon, authenticated
    USING (true);

-- Service role full access policies
CREATE POLICY "historical_market_data_service_role_policy"
    ON public.historical_market_data FOR ALL
    TO service_role
    USING (true)
    WITH CHECK (true);

CREATE POLICY "historical_data_sync_status_service_role_policy"
    ON public.historical_data_sync_status FOR ALL
    TO service_role
    USING (true)
    WITH CHECK (true);

CREATE POLICY "historical_data_gaps_service_role_policy"
    ON public.historical_data_gaps FOR ALL
    TO service_role
    USING (true)
    WITH CHECK (true);

CREATE POLICY "historical_pattern_features_service_role_policy"
    ON public.historical_pattern_features FOR ALL
    TO service_role
    USING (true)
    WITH CHECK (true);

CREATE POLICY "historical_market_structure_service_role_policy"
    ON public.historical_market_structure FOR ALL
    TO service_role
    USING (true)
    WITH CHECK (true);

CREATE POLICY "historical_pattern_matches_service_role_policy"
    ON public.historical_pattern_matches FOR ALL
    TO service_role
    USING (true)
    WITH CHECK (true);

CREATE POLICY "historical_validation_results_service_role_policy"
    ON public.historical_validation_results FOR ALL
    TO service_role
    USING (true)
    WITH CHECK (true);

-- 8. Provenance, Integrity Auditing, and Walk-Forward Metrics Columns (Idempotent Upgrade)
ALTER TABLE public.historical_market_data
    ADD COLUMN IF NOT EXISTS provenance TEXT NOT NULL DEFAULT 'LIVE_BINANCE_FUTURES';

ALTER TABLE public.historical_data_sync_status
    ADD COLUMN IF NOT EXISTS provenance TEXT NOT NULL DEFAULT 'LIVE_BINANCE_FUTURES',
    ADD COLUMN IF NOT EXISTS corrupt_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS unclosed_dropped_count INTEGER NOT NULL DEFAULT 0;

ALTER TABLE public.historical_pattern_matches
    ADD COLUMN IF NOT EXISTS evidence_version TEXT NOT NULL DEFAULT 'hist-v2.0';

ALTER TABLE public.historical_validation_results
    ADD COLUMN IF NOT EXISTS ambiguous_same_candle_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS breakeven_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS walk_forward_oos_win_rate_pct DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    ADD COLUMN IF NOT EXISTS walk_forward_oos_expectancy_r DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    ADD COLUMN IF NOT EXISTS evidence_version TEXT NOT NULL DEFAULT 'hist-v2.0';
