-- FuturesPulse Full Institutional Gemini AI Analyst Migration (Additive & Safe)
-- 1. Global free-tier atomic budget accounting table (service_role only)
CREATE TABLE IF NOT EXISTS public.institutional_ai_usage (
    usage_date DATE PRIMARY KEY,
    calls_reserved INTEGER NOT NULL DEFAULT 0 CHECK (calls_reserved >= 0),
    calls_used INTEGER NOT NULL DEFAULT 0 CHECK (calls_used >= 0),
    cache_hits INTEGER NOT NULL DEFAULT 0 CHECK (cache_hits >= 0),
    errors INTEGER NOT NULL DEFAULT 0 CHECK (errors >= 0),
    rate_limit_hits INTEGER NOT NULL DEFAULT 0 CHECK (rate_limit_hits >= 0),
    prompt_tokens BIGINT NOT NULL DEFAULT 0 CHECK (prompt_tokens >= 0),
    output_tokens BIGINT NOT NULL DEFAULT 0 CHECK (output_tokens >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

ALTER TABLE public.institutional_ai_usage ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.institutional_ai_usage FROM PUBLIC, anon, authenticated;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE policyname = 'Allow service role full access on institutional_ai_usage') THEN
        CREATE POLICY "Allow service role full access on institutional_ai_usage"
            ON public.institutional_ai_usage
            USING (auth.role() = 'service_role')
            WITH CHECK (auth.role() = 'service_role');
    END IF;
END $$;

-- 2. Institutional AI deterministic feature-hash cache (service_role only)
CREATE TABLE IF NOT EXISTS public.institutional_ai_cache (
    feature_hash TEXT PRIMARY KEY,
    symbol TEXT NOT NULL,
    prompt_version TEXT NOT NULL,
    model_used TEXT NOT NULL,
    result_json JSONB NOT NULL,
    prompt_tokens INTEGER NOT NULL DEFAULT 0,
    output_tokens INTEGER NOT NULL DEFAULT 0,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_institutional_ai_cache_expires
    ON public.institutional_ai_cache(expires_at);

ALTER TABLE public.institutional_ai_cache ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.institutional_ai_cache FROM PUBLIC, anon, authenticated;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE policyname = 'Allow service role full access on institutional_ai_cache') THEN
        CREATE POLICY "Allow service role full access on institutional_ai_cache"
            ON public.institutional_ai_cache
            USING (auth.role() = 'service_role')
            WITH CHECK (auth.role() = 'service_role');
    END IF;
END $$;

-- 3. Structured Institutional AI Candidate Review History (public read-only; service_role write)
CREATE TABLE IF NOT EXISTS public.institutional_ai_reviews (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    symbol TEXT NOT NULL,
    scan_cycle_id TEXT NOT NULL,
    candle_confirmation_time_ms BIGINT NOT NULL,
    quantitative_decision TEXT NOT NULL,
    quantitative_score INTEGER NOT NULL DEFAULT 0,
    quantitative_status TEXT NOT NULL DEFAULT 'QUANTITATIVE_ANALYSIS_COMPLETE',
    gemini_decision TEXT NOT NULL DEFAULT 'NONE',
    final_decision TEXT NOT NULL,
    ai_display_status TEXT NOT NULL,
    market_bias TEXT,
    trend_maturity TEXT,
    mtf_assessment_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    reversal_risk TEXT,
    entry_timing TEXT,
    primary_scenario_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    alternative_scenario_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    counter_argument_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    reason_codes TEXT[] NOT NULL DEFAULT '{}'::text[],
    explanation TEXT NOT NULL DEFAULT '',
    model_name TEXT,
    prompt_version TEXT NOT NULL,
    feature_hash TEXT,
    prompt_tokens INTEGER NOT NULL DEFAULT 0,
    output_tokens INTEGER NOT NULL DEFAULT 0,
    cache_hit BOOLEAN NOT NULL DEFAULT FALSE,
    ai_execution_status TEXT NOT NULL,
    analysis_payload_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (symbol, candle_confirmation_time_ms, prompt_version)
);

CREATE INDEX IF NOT EXISTS idx_institutional_ai_reviews_symbol_time
    ON public.institutional_ai_reviews(symbol, candle_confirmation_time_ms DESC);

CREATE INDEX IF NOT EXISTS idx_institutional_ai_reviews_cycle
    ON public.institutional_ai_reviews(scan_cycle_id, created_at DESC);

ALTER TABLE public.institutional_ai_reviews ENABLE ROW LEVEL SECURITY;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE policyname = 'Allow public read access on institutional_ai_reviews') THEN
        CREATE POLICY "Allow public read access on institutional_ai_reviews"
            ON public.institutional_ai_reviews FOR SELECT
            USING (auth.role() IN ('anon', 'authenticated', 'service_role'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE policyname = 'Allow service role full access on institutional_ai_reviews') THEN
        CREATE POLICY "Allow service role full access on institutional_ai_reviews"
            ON public.institutional_ai_reviews
            USING (auth.role() = 'service_role')
            WITH CHECK (auth.role() = 'service_role');
    END IF;
END $$;

-- 4. Atomic global daily budget reservation RPCs (strictly service_role only)
CREATE OR REPLACE FUNCTION public.reserve_institutional_ai_budget(
    p_usage_date DATE,
    p_daily_limit INTEGER
)
RETURNS TABLE (
    reserved BOOLEAN,
    calls_used INTEGER,
    calls_reserved INTEGER,
    daily_limit INTEGER,
    reason TEXT
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_used INTEGER;
    v_reserved INTEGER;
    v_safe_limit INTEGER := GREATEST(0, COALESCE(p_daily_limit, 30));
BEGIN
    INSERT INTO public.institutional_ai_usage(usage_date)
    VALUES (p_usage_date)
    ON CONFLICT (usage_date) DO NOTHING;

    SELECT u.calls_used, u.calls_reserved
    INTO v_used, v_reserved
    FROM public.institutional_ai_usage u
    WHERE u.usage_date = p_usage_date
    FOR UPDATE;

    IF (v_used + v_reserved) >= v_safe_limit THEN
        RETURN QUERY SELECT FALSE, v_used, v_reserved, v_safe_limit, 'Daily Gemini budget reached';
        RETURN;
    END IF;

    UPDATE public.institutional_ai_usage
    SET calls_reserved = public.institutional_ai_usage.calls_reserved + 1,
        updated_at = timezone('utc'::text, now())
    WHERE usage_date = p_usage_date;

    RETURN QUERY SELECT TRUE, v_used, (v_reserved + 1), v_safe_limit, 'Reserved';
END;
$$;

REVOKE ALL ON FUNCTION public.reserve_institutional_ai_budget(DATE, INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.reserve_institutional_ai_budget(DATE, INTEGER) TO service_role;

CREATE OR REPLACE FUNCTION public.finalize_institutional_ai_usage(
    p_usage_date DATE,
    p_prompt_tokens INTEGER DEFAULT 0,
    p_output_tokens INTEGER DEFAULT 0,
    p_is_error BOOLEAN DEFAULT FALSE,
    p_is_rate_limit BOOLEAN DEFAULT FALSE,
    p_is_cache_hit BOOLEAN DEFAULT FALSE
)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
    INSERT INTO public.institutional_ai_usage(usage_date)
    VALUES (p_usage_date)
    ON CONFLICT (usage_date) DO NOTHING;

    UPDATE public.institutional_ai_usage
    SET
        calls_reserved = CASE
            WHEN p_is_cache_hit THEN public.institutional_ai_usage.calls_reserved
            ELSE GREATEST(0, public.institutional_ai_usage.calls_reserved - 1)
        END,
        calls_used = CASE
            WHEN p_is_cache_hit THEN public.institutional_ai_usage.calls_used
            ELSE public.institutional_ai_usage.calls_used + 1
        END,
        cache_hits = public.institutional_ai_usage.cache_hits + CASE WHEN p_is_cache_hit THEN 1 ELSE 0 END,
        errors = public.institutional_ai_usage.errors + CASE WHEN p_is_error THEN 1 ELSE 0 END,
        rate_limit_hits = public.institutional_ai_usage.rate_limit_hits + CASE WHEN p_is_rate_limit THEN 1 ELSE 0 END,
        prompt_tokens = public.institutional_ai_usage.prompt_tokens + GREATEST(0, COALESCE(p_prompt_tokens, 0)),
        output_tokens = public.institutional_ai_usage.output_tokens + GREATEST(0, COALESCE(p_output_tokens, 0)),
        updated_at = timezone('utc'::text, now())
    WHERE usage_date = p_usage_date;
END;
$$;

REVOKE ALL ON FUNCTION public.finalize_institutional_ai_usage(DATE, INTEGER, INTEGER, BOOLEAN, BOOLEAN, BOOLEAN) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.finalize_institutional_ai_usage(DATE, INTEGER, INTEGER, BOOLEAN, BOOLEAN, BOOLEAN) TO service_role;

CREATE OR REPLACE FUNCTION public.release_institutional_ai_reservation(
    p_usage_date DATE
)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
    UPDATE public.institutional_ai_usage
    SET
        calls_reserved = GREATEST(0, public.institutional_ai_usage.calls_reserved - 1),
        updated_at = timezone('utc'::text, now())
    WHERE usage_date = p_usage_date;
END;
$$;

REVOKE ALL ON FUNCTION public.release_institutional_ai_reservation(DATE) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.release_institutional_ai_reservation(DATE) TO service_role;

-- 5. Additive columns on trading_signals + compatible cursor RPC upgrade
ALTER TABLE public.trading_signals
    ADD COLUMN IF NOT EXISTS institutional_ai_summary JSONB,
    ADD COLUMN IF NOT EXISTS ai_decision_status TEXT,
    ADD COLUMN IF NOT EXISTS ai_final_decision TEXT;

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
    created_at TIMESTAMPTZ,
    outbox_event_id UUID,
    outbox_status TEXT
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_safe_limit INTEGER := LEAST(GREATEST(COALESCE(p_limit, 100), 1), 500);
BEGIN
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
        ts.created_at,
        ob.event_id AS outbox_event_id,
        ob.status AS outbox_status
    FROM public.trading_signals ts
    LEFT JOIN public.notification_outbox ob
        ON ob.signal_id = ts.signal_id
       AND p_device_id IS NOT NULL
       AND ob.device_id = p_device_id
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

-- ROLLBACK REFERENCE (Run manually only if reverting Institutional Gemini AI migration):
-- DROP FUNCTION IF EXISTS public.reserve_institutional_ai_budget(DATE, INTEGER);
-- DROP FUNCTION IF EXISTS public.finalize_institutional_ai_usage(DATE, INTEGER, INTEGER, BOOLEAN, BOOLEAN, BOOLEAN);
-- DROP FUNCTION IF EXISTS public.release_institutional_ai_reservation(DATE);
-- DROP TABLE IF EXISTS public.institutional_ai_reviews;
-- DROP TABLE IF EXISTS public.institutional_ai_cache;
-- DROP TABLE IF EXISTS public.institutional_ai_usage;
-- ALTER TABLE public.trading_signals DROP COLUMN IF EXISTS institutional_ai_summary, DROP COLUMN IF EXISTS ai_decision_status, DROP COLUMN IF EXISTS ai_final_decision;
