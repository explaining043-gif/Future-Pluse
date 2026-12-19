-- ============================================================================
-- Optimize Free-Tier Log Ingestion & DB Size + Fix Outbox RPC Ambiguity
-- 1. Resolves ambiguous enqueue_signal_outbox_events overloads & duplicate unique index
-- 2. Tightens prune_free_tier_cold_history() retention to cap DB size smoothly
-- 3. Aligns scanner cron schedule with 15m closed-candle strategy (3x fewer scans & logs)
--    and reduces idle outbox retry polling by 5x.
-- ============================================================================

CREATE EXTENSION IF NOT EXISTS pg_cron;

-- 1. Remove ambiguous 1-arg overload and conflicting unique index on notification_outbox
DROP FUNCTION IF EXISTS public.enqueue_signal_outbox_events(UUID[]);
DROP INDEX IF EXISTS public.idx_notification_outbox_signal_device_unique;

-- Single canonical 4-arg RPC with defaults (supports both 1-arg { p_signal_ids } and 4-arg calls)
CREATE OR REPLACE FUNCTION public.enqueue_signal_outbox_events(
    p_signal_ids UUID[],
    p_event_type TEXT DEFAULT 'SIGNAL_ACTIVATED',
    p_event_payload JSONB DEFAULT NULL,
    p_ttl_seconds INTEGER DEFAULT 7200
)
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_inserted INTEGER := 0;
    v_clean_type TEXT := COALESCE(NULLIF(trim(p_event_type), ''), 'SIGNAL_ACTIVATED');
    v_ttl INTEGER := LEAST(GREATEST(COALESCE(p_ttl_seconds, 7200), 300), 86400);
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_now_ms BIGINT := (EXTRACT(EPOCH FROM v_now) * 1000)::BIGINT;
BEGIN
    -- Block anon/authenticated callers while permitting service_role & internal postgres RPCs
    IF COALESCE(auth.role(), '') IN ('anon', 'authenticated') THEN
        RAISE EXCEPTION 'Access denied: enqueue_signal_outbox_events requires service_role';
    END IF;

    IF p_signal_ids IS NULL OR array_length(p_signal_ids, 1) IS NULL THEN
        RETURN 0;
    END IF;

    IF v_clean_type = 'SIGNAL_ACTIVATED' THEN
        PERFORM public.expire_overdue_trading_signals();
    END IF;

    WITH target_devices AS (
        SELECT device_id
        FROM public.fcm_device_tokens
        WHERE notifications_enabled = true
          AND fcm_token IS NOT NULL
          AND trim(fcm_token) <> ''
    ),
    eligible_signals AS (
        SELECT
            ts.signal_id,
            CASE
                WHEN v_clean_type = 'SIGNAL_ACTIVATED' AND ts.expires_at_ms > v_now_ms
                    THEN to_timestamp(ts.expires_at_ms / 1000.0)
                ELSE v_now + make_interval(secs => v_ttl)
            END AS event_expires_at
        FROM public.trading_signals ts
        WHERE ts.signal_id = ANY(p_signal_ids)
          AND (
              v_clean_type <> 'SIGNAL_ACTIVATED'
              OR (ts.lifecycle_status = 'ACTIVE' AND ts.expires_at_ms > v_now_ms)
          )
    ),
    inserted_rows AS (
        INSERT INTO public.notification_outbox (
            signal_id,
            device_id,
            event_type,
            event_payload,
            status,
            expires_at
        )
        SELECT
            sig.signal_id,
            dev.device_id,
            v_clean_type,
            p_event_payload,
            'PENDING',
            sig.event_expires_at
        FROM eligible_signals sig
        CROSS JOIN target_devices dev
        ON CONFLICT (signal_id, device_id, event_type) DO NOTHING
        RETURNING 1
    )
    SELECT count(*)::INTEGER INTO v_inserted FROM inserted_rows;

    RETURN v_inserted;
END;
$$;

REVOKE ALL ON FUNCTION public.enqueue_signal_outbox_events(UUID[], TEXT, JSONB, INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.enqueue_signal_outbox_events(UUID[], TEXT, JSONB, INTEGER) TO postgres, service_role;

-- 2. Tighten Free-Tier retention janitor to keep DB comfortably under 500 MB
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
    -- Expire overdue WATCHING_ZONE / ZONE_REACHED setups cleanly before pruning terminal setups
    UPDATE public.ai_entry_setups
    SET setup_status = 'EXPIRED',
        status_reason = COALESCE(status_reason, 'Setup window elapsed before confirmation'),
        updated_at = v_now
    WHERE setup_status IN ('WATCHING_ZONE', 'ZONE_REACHED')
      AND expires_at_ms > 0
      AND expires_at_ms < (v_now_ms - 60 * 60 * 1000);

    -- Deduplicate identical forecast_id setups keeping the newest row per forecast_id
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

    -- Prune terminal ai_entry_setups older than 6h (CASCADE cleans ai_confirmation_checks)
    DELETE FROM public.ai_entry_setups s
    WHERE s.setup_status IN ('EXPIRED', 'INVALIDATED', 'REJECTED', 'CONFIRMED')
      AND s.created_at < v_now - INTERVAL '6 hours';
    GET DIAGNOSTICS v_tmp = ROW_COUNT;
    v_del_setups := v_del_setups + v_tmp;

    -- Keep latest 1 elliott_wave_analyses per (symbol, timeframe_code), < 1h old, or active signal refs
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
      AND rw.rn > 1
      AND rw.created_at < v_now - INTERVAL '1 hour'
      AND NOT EXISTS (
          SELECT 1
          FROM public.trading_signals ts
          WHERE ts.symbol = rw.symbol
            AND ts.candle_confirmation_time_ms = rw.closed_candle_time_ms
            AND ts.lifecycle_status IN ('ACTIVE', 'WARNING', 'TP1_HIT', 'TP2_HIT')
      );
    GET DIAGNOSTICS v_del_waves = ROW_COUNT;

    -- Keep latest 200 elliott_wave_events overall or anything < 6h old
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
      AND re.created_at < v_now - INTERVAL '6 hours';
    GET DIAGNOSTICS v_del_wave_events = ROW_COUNT;

    -- Keep latest 1 institutional_ai_reviews per (symbol, prompt_version), < 2h old, or active signal refs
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
      AND rr.rn > 1
      AND rr.created_at < v_now - INTERVAL '2 hours'
      AND NOT EXISTS (
          SELECT 1
          FROM public.trading_signals ts
          WHERE ts.symbol = rr.symbol
            AND ts.candle_confirmation_time_ms = rr.candle_confirmation_time_ms
            AND ts.lifecycle_status IN ('ACTIVE', 'WARNING', 'TP1_HIT', 'TP2_HIT')
      );
    GET DIAGNOSTICS v_del_reviews = ROW_COUNT;

    -- Prune finished scanner_batches older than 1h (never touch PROCESSING/PENDING cycles)
    DELETE FROM public.scanner_batches sb
    USING public.scanner_cycles sc
    WHERE sb.cycle_id = sc.cycle_id
      AND sc.status IN ('COMPLETED', 'FAILED', 'DEGRADED')
      AND sb.created_at < v_now - INTERVAL '1 hour';
    GET DIAGNOSTICS v_del_batches = ROW_COUNT;

    -- Prune terminal scanner_cycles older than 24h
    DELETE FROM public.scanner_cycles sc
    WHERE sc.status IN ('COMPLETED', 'FAILED', 'DEGRADED')
      AND sc.started_at < v_now - INTERVAL '24 hours'
      AND NOT EXISTS (
          SELECT 1 FROM public.scanner_scheduler_lock l
          WHERE l.active_cycle_id = sc.cycle_id
      );
    GET DIAGNOSTICS v_del_cycles = ROW_COUNT;

    -- Prune execution & cron HTTP logs older than 12h
    DELETE FROM public.scanner_execution_logs
    WHERE created_at < v_now - INTERVAL '12 hours';
    GET DIAGNOSTICS v_del_logs = ROW_COUNT;

    DELETE FROM public.cron_http_dispatch_log
    WHERE created_at < v_now - INTERVAL '12 hours';
    GET DIAGNOSTICS v_del_cron_logs = ROW_COUNT;

    -- Prune expired AI caches older than 2h
    DELETE FROM public.institutional_ai_cache
    WHERE expires_at < v_now - INTERVAL '2 hours';
    GET DIAGNOSTICS v_del_ai_cache = ROW_COUNT;

    DELETE FROM public.elliott_ai_cache
    WHERE expires_at < v_now - INTERVAL '2 hours';
    GET DIAGNOSTICS v_del_elliott_cache = ROW_COUNT;

    -- Prune AI audit tables older than 3 days
    DELETE FROM public.ai_tool_call_logs WHERE created_at < v_now - INTERVAL '3 days';
    GET DIAGNOSTICS v_tmp = ROW_COUNT; v_del_ai_telemetry := v_del_ai_telemetry + v_tmp;
    DELETE FROM public.ai_decision_history WHERE created_at < v_now - INTERVAL '3 days';
    GET DIAGNOSTICS v_tmp = ROW_COUNT; v_del_ai_telemetry := v_del_ai_telemetry + v_tmp;
    DELETE FROM public.ai_forecast_scenarios WHERE created_at < v_now - INTERVAL '3 days';
    GET DIAGNOSTICS v_tmp = ROW_COUNT; v_del_ai_telemetry := v_del_ai_telemetry + v_tmp;
    DELETE FROM public.ai_market_analyses WHERE created_at < v_now - INTERVAL '3 days';
    GET DIAGNOSTICS v_tmp = ROW_COUNT; v_del_ai_telemetry := v_del_ai_telemetry + v_tmp;

    -- Remove TF cache rows for delisted/inactive symbols
    DELETE FROM public.scanner_tf_state t
    USING public.scanner_symbols s
    WHERE t.symbol = s.symbol
      AND s.is_active = false;
    GET DIAGNOSTICS v_del_inactive_tf = ROW_COUNT;

    -- Best-effort cleanup of pg_cron / pg_net internal logs older than 12h
    BEGIN
        DELETE FROM cron.job_run_details WHERE end_time < v_now - INTERVAL '12 hours';
        GET DIAGNOSTICS v_del_sys_cron = ROW_COUNT;
    EXCEPTION WHEN OTHERS THEN
        v_del_sys_cron := 0;
    END;

    BEGIN
        DELETE FROM net._http_response WHERE created < v_now - INTERVAL '12 hours';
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

-- 3. Align pg_cron schedules to slash Log Ingestion without losing 15m closed-candle accuracy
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
        '1,16,31,46 * * * *',
        'SELECT public.trigger_scanner_dispatcher();'
    );

    SELECT jobid INTO v_job_id FROM cron.job WHERE jobname = 'futurespulse-outbox-retry-2m' LIMIT 1;
    IF v_job_id IS NOT NULL THEN
        PERFORM cron.unschedule(v_job_id);
    END IF;
    PERFORM cron.schedule(
        'futurespulse-outbox-retry-2m',
        '*/10 * * * *',
        'SELECT public.trigger_outbox_retry();'
    );

    SELECT jobid INTO v_job_id FROM cron.job WHERE jobname = 'futurespulse-free-tier-janitor' LIMIT 1;
    IF v_job_id IS NOT NULL THEN
        PERFORM cron.unschedule(v_job_id);
    END IF;
    PERFORM cron.schedule(
        'futurespulse-free-tier-janitor',
        '10 * * * *',
        'SELECT public.prune_free_tier_cold_history();'
    );
END $$;
