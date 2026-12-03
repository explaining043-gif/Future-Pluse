-- FuturesPulse Elliott Wave Intelligence Engine & Gemini AI Assistant Migration
-- Adds compact Elliott Wave summaries + AI insights to trading_signals,
-- creates normalized wave analysis & invalidation event tables,
-- creates SHA-256 Gemini response cache table (service_role only),
-- and updates sync_cloud_signals_cursor to project the new columns cleanly.

-- 1. Extend trading_signals with nullable Elliott Wave & Gemini AI summary columns
ALTER TABLE public.trading_signals
    ADD COLUMN IF NOT EXISTS elliott_wave_summary JSONB,
    ADD COLUMN IF NOT EXISTS elliott_ai_insight JSONB;

-- 2. Elliott Wave Structural Analysis Snapshots per symbol / timeframe / closed candle
CREATE TABLE IF NOT EXISTS public.elliott_wave_analyses (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    symbol TEXT NOT NULL,
    timeframe_code TEXT NOT NULL CHECK (timeframe_code IN ('15m', '1h', '4h', '1d')),
    direction TEXT NOT NULL CHECK (direction IN ('BULLISH', 'BEARISH', 'NEUTRAL')),
    pattern_type TEXT NOT NULL,
    current_wave TEXT NOT NULL,
    degree TEXT NOT NULL,
    validity_state TEXT NOT NULL CHECK (validity_state IN ('VALID', 'PROVISIONAL', 'INVALID', 'UNAVAILABLE')),
    wave_score INTEGER NOT NULL DEFAULT 0 CHECK (wave_score >= 0 AND wave_score <= 100),
    invalidation_level NUMERIC,
    mtf_alignment TEXT,
    reversal_state TEXT NOT NULL DEFAULT 'NONE' CHECK (reversal_state IN ('NONE', 'POTENTIAL', 'CONFIRMED', 'INVALIDATED')),
    primary_count_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    alternatives_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    signal_impact_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    closed_candle_time_ms BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (symbol, timeframe_code, closed_candle_time_ms)
);

CREATE INDEX IF NOT EXISTS idx_elliott_wave_analyses_symbol_tf_time
    ON public.elliott_wave_analyses(symbol, timeframe_code, closed_candle_time_ms DESC);

CREATE INDEX IF NOT EXISTS idx_elliott_wave_analyses_validity_score
    ON public.elliott_wave_analyses(validity_state, wave_score DESC, updated_at DESC);

ALTER TABLE public.elliott_wave_analyses ENABLE ROW LEVEL SECURITY;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE policyname = 'Allow public read access on elliott_wave_analyses') THEN
        CREATE POLICY "Allow public read access on elliott_wave_analyses"
            ON public.elliott_wave_analyses FOR SELECT
            USING (auth.role() IN ('anon', 'authenticated', 'service_role'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE policyname = 'Allow service role full access on elliott_wave_analyses') THEN
        CREATE POLICY "Allow service role full access on elliott_wave_analyses"
            ON public.elliott_wave_analyses
            USING (auth.role() = 'service_role')
            WITH CHECK (auth.role() = 'service_role');
    END IF;
END $$;

-- 3. Elliott Wave Structural Events (Invalidations, Count Flips, Reversal Triggers)
CREATE TABLE IF NOT EXISTS public.elliott_wave_events (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    symbol TEXT NOT NULL,
    timeframe_code TEXT NOT NULL CHECK (timeframe_code IN ('15m', '1h', '4h', '1d')),
    event_type TEXT NOT NULL CHECK (event_type IN ('INVALIDATED', 'COUNT_FLIP', 'REVERSAL_CONFIRMED', 'REVERSAL_POTENTIAL')),
    previous_count_id TEXT,
    new_count_id TEXT,
    wave_label TEXT NOT NULL,
    trigger_price NUMERIC,
    reason TEXT NOT NULL,
    closed_candle_time_ms BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    UNIQUE (symbol, timeframe_code, event_type, closed_candle_time_ms)
);

CREATE INDEX IF NOT EXISTS idx_elliott_wave_events_symbol_created
    ON public.elliott_wave_events(symbol, timeframe_code, created_at DESC);

ALTER TABLE public.elliott_wave_events ENABLE ROW LEVEL SECURITY;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE policyname = 'Allow public read access on elliott_wave_events') THEN
        CREATE POLICY "Allow public read access on elliott_wave_events"
            ON public.elliott_wave_events FOR SELECT
            USING (auth.role() IN ('anon', 'authenticated', 'service_role'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE policyname = 'Allow service role full access on elliott_wave_events') THEN
        CREATE POLICY "Allow service role full access on elliott_wave_events"
            ON public.elliott_wave_events
            USING (auth.role() = 'service_role')
            WITH CHECK (auth.role() = 'service_role');
    END IF;
END $$;

-- 4. Gemini AI Response Cache (Strictly service_role managed; keyed by SHA-256 input_hash)
CREATE TABLE IF NOT EXISTS public.elliott_ai_cache (
    input_hash TEXT PRIMARY KEY,
    symbol TEXT NOT NULL,
    timeframe_code TEXT NOT NULL CHECK (timeframe_code IN ('15m', '1h', '4h', '1d')),
    model_used TEXT NOT NULL,
    insight_json JSONB NOT NULL,
    prompt_tokens INTEGER NOT NULL DEFAULT 0,
    output_tokens INTEGER NOT NULL DEFAULT 0,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_elliott_ai_cache_expires
    ON public.elliott_ai_cache(expires_at);

ALTER TABLE public.elliott_ai_cache ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON public.elliott_ai_cache FROM PUBLIC, anon, authenticated;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE policyname = 'Allow service role full access on elliott_ai_cache') THEN
        CREATE POLICY "Allow service role full access on elliott_ai_cache"
            ON public.elliott_ai_cache
            USING (auth.role() = 'service_role')
            WITH CHECK (auth.role() = 'service_role');
    END IF;
END $$;

-- 5. Upgrade sync_cloud_signals_cursor RPC to project elliott_wave_summary & elliott_ai_insight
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

-- ROLLBACK REFERENCE (Run manually only if reverting Elliott Wave Intelligence migration):
-- DROP TABLE IF EXISTS public.elliott_ai_cache;
-- DROP TABLE IF EXISTS public.elliott_wave_events;
-- DROP TABLE IF EXISTS public.elliott_wave_analyses;
-- ALTER TABLE public.trading_signals DROP COLUMN IF EXISTS elliott_wave_summary, DROP COLUMN IF EXISTS elliott_ai_insight;
-- Restore previous sync_cloud_signals_cursor from 20261202000000_autonomous_scanner_v2.sql.
