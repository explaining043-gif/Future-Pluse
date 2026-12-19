-- ============================================================================
-- FuturePlus Free-Tier Storage & Telemetry Janitor
-- Keeps hot Supabase tables permanently within the 500 MB free limit while
-- strictly preserving all active/recent trading signals, active entry setups,
-- latest per-symbol/timeframe analyses, and live cycle state.
-- ============================================================================

CREATE EXTENSION IF NOT EXISTS pg_cron;

CREATE OR REPLACE FUNCTION public.prune_free_tier_cold_history()
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_now_ms BIGINT := (EXTRACT(EPOCH FROM v_now) * 1000)::BIGINT;
    v_del_waves INTEGER := 0;
    v_del_wave_events INTEGER := 0;
    v_del_reviews INTEGER := 0;
    v_del_setups INTEGER := 0;
    v_del_batches INTEGER := 0;
    v_del_cycles INTEGER := 0;
    v_del_logs INTEGER := 0;
    v_del_cron_logs INTEGER := 0;
    v_del_ai_cache INTEGER := 0;
    v_del_elliott_cache INTEGER := 0;
    v_del_ai_telemetry INTEGER := 0;
    v_del_inactive_tf INTEGER := 0;
    v_del_sys_cron INTEGER := 0;
    v_del_sys_net INTEGER := 0;
    v_tmp INTEGER := 0;
BEGIN
    -- 1. Expire overdue WATCHING_ZONE / ZONE_REACHED setups cleanly before pruning terminal setups
    UPDATE public.ai_entry_setups
    SET setup_status = 'EXPIRED',
        status_reason = COALESCE(status_reason, 'Setup window elapsed before confirmation'),
        updated_at = v_now
    WHERE setup_status IN ('WATCHING_ZONE', 'ZONE_REACHED')
      AND expires_at_ms > 0
      AND expires_at_ms < (v_now_ms - 60 * 60 * 1000);

    -- 2. Deduplicate identical forecast_id setups keeping the newest row per forecast_id
    WITH ranked_setups AS (
        SELECT id,
               ROW_NUMBER() OVER (PARTITION BY forecast_id ORDER BY created_at DESC, id DESC) AS rn
        FROM public.ai_entry_setups
        WHERE forecast_id IS NOT NULL
    )
    DELETE FROM public.ai_entry_setups s
    USING ranked_setups r
    WHERE s.id = r.id
      AND r.rn > 1
      AND s.setup_status NOT IN ('ZONE_REACHED');
    GET DIAGNOSTICS v_tmp = ROW_COUNT;
    v_del_setups := v_del_setups + v_tmp;

    -- Prune terminal ai_entry_setups older than 24h (CASCADE cleans ai_confirmation_checks)
    DELETE FROM public.ai_entry_setups s
    WHERE s.setup_status IN ('EXPIRED', 'INVALIDATED', 'REJECTED', 'CONFIRMED')
      AND s.created_at < v_now - INTERVAL '24 hours';
    GET DIAGNOSTICS v_tmp = ROW_COUNT;
    v_del_setups := v_del_setups + v_tmp;

    -- 3. Prune superseded elliott_wave_analyses while strictly keeping latest 2 per (symbol, timeframe_code),
    -- anything < 6h old, and any active signal confirmation timestamps.
    WITH ranked_waves AS (
        SELECT id,
               symbol,
               closed_candle_time_ms,
               created_at,
               ROW_NUMBER() OVER (
                   PARTITION BY symbol, timeframe_code
                   ORDER BY closed_candle_time_ms DESC, updated_at DESC, id DESC
               ) AS rn
        FROM public.elliott_wave_analyses
    )
    DELETE FROM public.elliott_wave_analyses ewa
    USING ranked_waves rw
    WHERE ewa.id = rw.id
      AND rw.rn > 2
      AND rw.created_at < v_now - INTERVAL '6 hours'
      AND NOT EXISTS (
          SELECT 1
          FROM public.trading_signals ts
          WHERE ts.symbol = rw.symbol
            AND ts.candle_confirmation_time_ms = rw.closed_candle_time_ms
            AND ts.lifecycle_status IN ('ACTIVE', 'WARNING', 'TP1_HIT', 'TP2_HIT')
      );
    GET DIAGNOSTICS v_del_waves = ROW_COUNT;

    -- 4. Prune elliott_wave_events older than 24h (always keep latest 200 overall)
    WITH ranked_events AS (
        SELECT id,
               created_at,
               ROW_NUMBER() OVER (ORDER BY created_at DESC, id DESC) AS rn
        FROM public.elliott_wave_events
    )
    DELETE FROM public.elliott_wave_events ewe
    USING ranked_events re
    WHERE ewe.id = re.id
      AND re.rn > 200
      AND re.created_at < v_now - INTERVAL '24 hours';
    GET DIAGNOSTICS v_del_wave_events = ROW_COUNT;

    -- 5. Prune superseded institutional_ai_reviews while keeping latest 2 per (symbol, prompt_version),
    -- anything < 12h old, and any active signal or active setup reference.
    WITH ranked_reviews AS (
        SELECT id,
               symbol,
               candle_confirmation_time_ms,
               created_at,
               ROW_NUMBER() OVER (
                   PARTITION BY symbol, prompt_version
                   ORDER BY candle_confirmation_time_ms DESC, updated_at DESC, id DESC
               ) AS rn
        FROM public.institutional_ai_reviews
    )
    DELETE FROM public.institutional_ai_reviews iar
    USING ranked_reviews rr
    WHERE iar.id = rr.id
      AND rr.rn > 2
      AND rr.created_at < v_now - INTERVAL '12 hours'
      AND NOT EXISTS (
          SELECT 1
          FROM public.trading_signals ts
          WHERE ts.symbol = rr.symbol
            AND ts.candle_confirmation_time_ms = rr.candle_confirmation_time_ms
            AND ts.lifecycle_status IN ('ACTIVE', 'WARNING', 'TP1_HIT', 'TP2_HIT')
      );
    GET DIAGNOSTICS v_del_reviews = ROW_COUNT;

    -- 6. Prune finished scanner_batches older than 4h (never touch PROCESSING/PENDING cycles)
    DELETE FROM public.scanner_batches sb
    USING public.scanner_cycles sc
    WHERE sb.cycle_id = sc.cycle_id
      AND sc.status IN ('COMPLETED', 'FAILED', 'DEGRADED')
      AND sb.created_at < v_now - INTERVAL '4 hours';
    GET DIAGNOSTICS v_del_batches = ROW_COUNT;

    -- Prune terminal scanner_cycles older than 3 days
    DELETE FROM public.scanner_cycles sc
    WHERE sc.status IN ('COMPLETED', 'FAILED', 'DEGRADED')
      AND sc.started_at < v_now - INTERVAL '3 days'
      AND NOT EXISTS (
          SELECT 1 FROM public.scanner_scheduler_lock l
          WHERE l.active_cycle_id = sc.cycle_id
      );
    GET DIAGNOSTICS v_del_cycles = ROW_COUNT;

    -- 7. Prune routine execution & cron HTTP telemetry older than 24h
    DELETE FROM public.scanner_execution_logs
    WHERE created_at < v_now - INTERVAL '24 hours';
    GET DIAGNOSTICS v_del_logs = ROW_COUNT;

    DELETE FROM public.cron_http_dispatch_log
    WHERE created_at < v_now - INTERVAL '24 hours';
    GET DIAGNOSTICS v_del_cron_logs = ROW_COUNT;

    -- 8. Prune expired AI caches
    DELETE FROM public.institutional_ai_cache
    WHERE expires_at < v_now - INTERVAL '6 hours';
    GET DIAGNOSTICS v_del_ai_cache = ROW_COUNT;

    DELETE FROM public.elliott_ai_cache
    WHERE expires_at < v_now - INTERVAL '6 hours';
    GET DIAGNOSTICS v_del_elliott_cache = ROW_COUNT;

    -- 9. Prune AI audit tables older than 7 days
    DELETE FROM public.ai_tool_call_logs WHERE created_at < v_now - INTERVAL '7 days';
    GET DIAGNOSTICS v_tmp = ROW_COUNT; v_del_ai_telemetry := v_del_ai_telemetry + v_tmp;
    DELETE FROM public.ai_decision_history WHERE created_at < v_now - INTERVAL '7 days';
    GET DIAGNOSTICS v_tmp = ROW_COUNT; v_del_ai_telemetry := v_del_ai_telemetry + v_tmp;
    DELETE FROM public.ai_forecast_scenarios WHERE created_at < v_now - INTERVAL '7 days';
    GET DIAGNOSTICS v_tmp = ROW_COUNT; v_del_ai_telemetry := v_del_ai_telemetry + v_tmp;
    DELETE FROM public.ai_market_analyses WHERE created_at < v_now - INTERVAL '7 days';
    GET DIAGNOSTICS v_tmp = ROW_COUNT; v_del_ai_telemetry := v_del_ai_telemetry + v_tmp;

    -- 10. Remove TF cache rows for delisted/inactive symbols
    DELETE FROM public.scanner_tf_state t
    USING public.scanner_symbols s
    WHERE t.symbol = s.symbol
      AND s.is_active = false;
    GET DIAGNOSTICS v_del_inactive_tf = ROW_COUNT;

    -- 11. Best-effort cleanup of pg_cron / pg_net internal logs older than 24h
    BEGIN
        DELETE FROM cron.job_run_details WHERE end_time < v_now - INTERVAL '24 hours';
        GET DIAGNOSTICS v_del_sys_cron = ROW_COUNT;
    EXCEPTION WHEN OTHERS THEN
        v_del_sys_cron := 0;
    END;

    BEGIN
        DELETE FROM net._http_response WHERE created < v_now - INTERVAL '24 hours';
        GET DIAGNOSTICS v_del_sys_net = ROW_COUNT;
    EXCEPTION WHEN OTHERS THEN
        v_del_sys_net := 0;
    END;

    IF (v_del_waves + v_del_wave_events + v_del_reviews + v_del_setups + v_del_batches + v_del_cycles + v_del_logs + v_del_cron_logs + v_del_inactive_tf) > 0 THEN
        INSERT INTO public.scanner_execution_logs (level, message, details)
        VALUES (
            'INFO',
            'Free-tier janitor pruned superseded cold telemetry & snapshots',
            jsonb_build_object(
                'wavesDeleted', v_del_waves,
                'waveEventsDeleted', v_del_wave_events,
                'reviewsDeleted', v_del_reviews,
                'setupsDeleted', v_del_setups,
                'batchesDeleted', v_del_batches,
                'cyclesDeleted', v_del_cycles,
                'logsDeleted', v_del_logs,
                'cronLogsDeleted', v_del_cron_logs,
                'inactiveTfDeleted', v_del_inactive_tf,
                'ranAt', v_now
            )
        );
    END IF;

    RETURN jsonb_build_object(
        'success', true,
        'ran_at', v_now,
        'deleted', jsonb_build_object(
            'elliott_wave_analyses', v_del_waves,
            'elliott_wave_events', v_del_wave_events,
            'institutional_ai_reviews', v_del_reviews,
            'ai_entry_setups', v_del_setups,
            'scanner_batches', v_del_batches,
            'scanner_cycles', v_del_cycles,
            'scanner_execution_logs', v_del_logs,
            'cron_http_dispatch_log', v_del_cron_logs,
            'institutional_ai_cache', v_del_ai_cache,
            'elliott_ai_cache', v_del_elliott_cache,
            'ai_telemetry', v_del_ai_telemetry,
            'inactive_tf_state', v_del_inactive_tf,
            'cron_job_run_details', v_del_sys_cron,
            'net_http_response', v_del_sys_net
        )
    );
END;
$$;

REVOKE ALL ON FUNCTION public.prune_free_tier_cold_history() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.prune_free_tier_cold_history() TO postgres, service_role;

DO $$
DECLARE
    v_job_id INTEGER;
BEGIN
    SELECT jobid INTO v_job_id FROM cron.job WHERE jobname = 'futurespulse-free-tier-janitor' LIMIT 1;
    IF v_job_id IS NOT NULL THEN
        PERFORM cron.unschedule(v_job_id);
    END IF;

    PERFORM cron.schedule(
        'futurespulse-free-tier-janitor',
        '0 */4 * * *',
        'SELECT public.prune_free_tier_cold_history();'
    );
END $$;
