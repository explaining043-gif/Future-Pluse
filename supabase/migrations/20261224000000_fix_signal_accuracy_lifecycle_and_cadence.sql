-- ============================================================================
-- Fix Signal Accuracy, Lifecycle Monitoring, Expiry Status, & 30m Scan Cadence
-- 1. Add load_scanner_batch_context() RPC to merge 4-5 PostgREST calls per batch into 1
-- 2. Update expire_overdue_trading_signals() to cleanly set monitoring_status = 'EXPIRED'
-- 3. Expire legacy unaligned WATCHING_ZONE setups prior to 4-TF alignment filter upgrade
-- 4. Restore 30-minute scanning ('1,31 * * * *') cleanly within Free-Tier quota
-- ============================================================================

CREATE EXTENSION IF NOT EXISTS pg_cron;

-- 1. Consolidated batch context loader RPC (strictly service_role / postgres)
CREATE OR REPLACE FUNCTION public.load_scanner_batch_context(
    p_cycle_id UUID,
    p_current_batch_id UUID,
    p_symbols TEXT[],
    p_expected_1h BIGINT,
    p_expected_4h BIGINT,
    p_expected_1d BIGINT,
    p_cooldown_floor_ms BIGINT
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_sym_rows JSONB;
    v_tf_rows JSONB;
    v_recent_signals JSONB;
    v_active_signals JSONB;
    v_remaining_claimable INTEGER := 0;
    v_symbols_with_btc TEXT[];
BEGIN
    IF COALESCE(auth.role(), '') IN ('anon', 'authenticated') THEN
        RAISE EXCEPTION 'Access denied: load_scanner_batch_context requires service_role';
    END IF;

    v_symbols_with_btc := CASE
        WHEN 'BTCUSDT' = ANY(COALESCE(p_symbols, ARRAY[]::TEXT[])) THEN COALESCE(p_symbols, ARRAY[]::TEXT[])
        ELSE COALESCE(p_symbols, ARRAY[]::TEXT[]) || ARRAY['BTCUSDT']
    END;

    SELECT COALESCE(jsonb_agg(row_to_json(s)), '[]'::jsonb)
    INTO v_sym_rows
    FROM (
        SELECT symbol, base_asset, quote_asset, quote_volume_24h, funding_rate, mark_price, unified_decision, unified_score
        FROM public.scanner_symbols
        WHERE symbol = ANY(COALESCE(p_symbols, ARRAY[]::TEXT[]))
    ) s;

    SELECT COALESCE(jsonb_agg(row_to_json(t)), '[]'::jsonb)
    INTO v_tf_rows
    FROM (
        SELECT symbol, timeframe_code, closed_candle_time, trend_bias, rsi14, payload_json
        FROM public.scanner_tf_state
        WHERE symbol = ANY(v_symbols_with_btc)
          AND (
              (timeframe_code = '1h' AND closed_candle_time = p_expected_1h)
              OR (timeframe_code = '4h' AND closed_candle_time = p_expected_4h)
              OR (timeframe_code = '1d' AND closed_candle_time = p_expected_1d)
              OR (symbol = 'BTCUSDT' AND timeframe_code = '1h')
          )
    ) t;

    SELECT COALESCE(jsonb_agg(row_to_json(rs)), '[]'::jsonb)
    INTO v_recent_signals
    FROM (
        SELECT symbol, direction, entry_timeframe, candle_confirmation_time_ms
        FROM public.trading_signals
        WHERE symbol = ANY(COALESCE(p_symbols, ARRAY[]::TEXT[]))
          AND candle_confirmation_time_ms >= p_cooldown_floor_ms
    ) rs;

    SELECT COALESCE(jsonb_agg(row_to_json(act)), '[]'::jsonb)
    INTO v_active_signals
    FROM (
        SELECT signal_id, symbol, direction, entry_timeframe, entry_price, entry_zone_low, entry_zone_high,
               stop_loss, tp1, tp2, tp3, candle_confirmation_time_ms, expires_at_ms, lifecycle_status,
               warning_reason, setup_fingerprint, decision_snapshot, last_monitored_at
        FROM public.trading_signals
        WHERE symbol = ANY(COALESCE(p_symbols, ARRAY[]::TEXT[]))
          AND lifecycle_status IN ('ACTIVE', 'WARNING', 'TP1_HIT', 'TP2_HIT')
    ) act;

    IF p_cycle_id IS NOT NULL THEN
        SELECT COUNT(*)::INTEGER INTO v_remaining_claimable
        FROM public.scanner_batches sb
        WHERE sb.cycle_id = p_cycle_id
          AND (p_current_batch_id IS NULL OR sb.batch_id <> p_current_batch_id)
          AND (sb.status = 'QUEUED' OR (sb.status = 'RETRY' AND sb.next_retry_at <= v_now));
    END IF;

    RETURN jsonb_build_object(
        'sym_rows', v_sym_rows,
        'tf_rows', v_tf_rows,
        'recent_signals', v_recent_signals,
        'active_signals', v_active_signals,
        'remaining_claimable_batches', v_remaining_claimable
    );
END;
$$;

REVOKE ALL ON FUNCTION public.load_scanner_batch_context(UUID, UUID, TEXT[], BIGINT, BIGINT, BIGINT, BIGINT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.load_scanner_batch_context(UUID, UUID, TEXT[], BIGINT, BIGINT, BIGINT, BIGINT) TO postgres, service_role;

-- 2. Keep monitoring_status synchronized when expiring overdue signals
CREATE OR REPLACE FUNCTION public.expire_overdue_trading_signals(
    p_now_ms BIGINT DEFAULT NULL
)
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_now_ms BIGINT := COALESCE(p_now_ms, (EXTRACT(EPOCH FROM timezone('utc'::text, now())) * 1000.0)::BIGINT);
    v_now_ts TIMESTAMPTZ := to_timestamp(v_now_ms / 1000.0);
    v_updated INTEGER := 0;
BEGIN
    UPDATE public.trading_signals ts
    SET lifecycle_status = 'EXPIRED',
        expired_at = COALESCE(ts.expired_at, v_now_ts),
        monitoring_status = 'EXPIRED',
        last_monitored_at = timezone('utc'::text, now()),
        invalidation_condition = COALESCE(NULLIF(ts.invalidation_condition, ''), 'Signal exceeded maximum valid candle lifespan'),
        updated_at = timezone('utc'::text, now())
    WHERE ts.lifecycle_status = 'ACTIVE'
      AND ts.expires_at_ms > 0
      AND ts.expires_at_ms <= v_now_ms;

    GET DIAGNOSTICS v_updated = ROW_COUNT;
    RETURN v_updated;
END;
$$;

REVOKE ALL ON FUNCTION public.expire_overdue_trading_signals(BIGINT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.expire_overdue_trading_signals(BIGINT) TO postgres, service_role;

-- 3. Clear legacy unaligned WATCHING_ZONE setups from prior noisy WAIT enqueueing
UPDATE public.ai_entry_setups
SET setup_status = 'EXPIRED',
    status_reason = 'Superseded by 4-TF alignment filter upgrade',
    updated_at = timezone('utc'::text, now())
WHERE setup_status = 'WATCHING_ZONE'
  AND created_at < timezone('utc'::text, now()) - INTERVAL '30 minutes';

-- 4. Restore 30-minute scanning ('1,31 * * * *' = 48 scans/day) & 15m outbox retry check
DO $$
DECLARE
    v_job_id INTEGER;
BEGIN
    SELECT jobid INTO v_job_id FROM cron.job WHERE jobname = 'futurespulse-scanner-5m' LIMIT 1;
    IF v_job_id IS NOT NULL THEN
        PERFORM cron.unschedule(v_job_id);
    END IF;
    PERFORM cron.schedule(
        'futurespulse-scanner-5m',
        '1,31 * * * *',
        'SELECT public.trigger_scanner_dispatcher();'
    );

    v_job_id := NULL;
    SELECT jobid INTO v_job_id FROM cron.job WHERE jobname = 'futurespulse-outbox-retry-2m' LIMIT 1;
    IF v_job_id IS NOT NULL THEN
        PERFORM cron.unschedule(v_job_id);
    END IF;
    PERFORM cron.schedule(
        'futurespulse-outbox-retry-2m',
        '5,20,35,50 * * * *',
        'SELECT public.trigger_outbox_retry();'
    );
END $$;

NOTIFY pgrst, 'reload schema';
