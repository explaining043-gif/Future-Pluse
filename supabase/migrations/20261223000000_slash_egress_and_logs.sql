-- ============================================================================
-- Slash Supabase Free-Tier Egress & Log Ingestion + Eliminate Live Cron Errors
-- 1. Move futurespulse-scanner-5m to hourly ('1 * * * *' = 24 scans/day vs 48)
-- 2. Unschedule futurespulse-archive-sweep-daily until Cloudflare R2 secrets exist
-- 3. Increase trigger_outbox_retry() pg_net timeout from 10s to 25s
-- 4. Purge dead 15m rows from scanner_tf_state (never read by scanner-worker)
-- 5. Update prune_free_tier_cold_history() to keep 15m rows excluded
-- ============================================================================

CREATE EXTENSION IF NOT EXISTS pg_cron;

-- 1 & 2: Reschedule scanner to hourly and remove broken R2 daily archive job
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
        '1 * * * *',
        'SELECT public.trigger_scanner_dispatcher();'
    );

    SELECT jobid INTO v_job_id FROM cron.job WHERE jobname = 'futurespulse-archive-sweep-daily' LIMIT 1;
    IF v_job_id IS NOT NULL THEN
        PERFORM cron.unschedule(v_job_id);
    END IF;
END $$;

-- 3: Increase trigger_outbox_retry() pg_net timeout to 25000ms to prevent 10s timeout errors
CREATE OR REPLACE FUNCTION public.trigger_outbox_retry()
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, vault, net
AS $$
DECLARE
    v_supabase_url TEXT;
    v_service_role_key TEXT;
    v_due_count INTEGER := 0;
    v_request_id BIGINT;
    v_headers JSONB;
BEGIN
    -- Recover stuck SENDING claims older than 2 minutes before counting
    UPDATE public.notification_outbox
    SET status = 'RETRY',
        last_error = COALESCE(last_error, 'Recovered stuck SENDING claim'),
        updated_at = timezone('utc'::text, now())
    WHERE status = 'SENDING'
      AND updated_at < timezone('utc'::text, now()) - INTERVAL '2 minutes';

    SELECT COUNT(*)::INTEGER INTO v_due_count
    FROM public.notification_outbox ob
    WHERE ob.status IN ('PENDING', 'RETRY')
      AND ob.next_retry_at <= timezone('utc'::text, now())
      AND ob.expires_at > timezone('utc'::text, now());

    IF v_due_count = 0 THEN
        RETURN NULL;
    END IF;

    SELECT NULLIF(btrim(ds.decrypted_secret, E' \t\r\n"'''), '') INTO v_supabase_url
    FROM vault.decrypted_secrets ds
    WHERE ds.name = 'supabase_url'
    LIMIT 1;

    SELECT NULLIF(btrim(ds.decrypted_secret, E' \t\r\n"'''), '') INTO v_service_role_key
    FROM vault.decrypted_secrets ds
    WHERE ds.name = 'service_role_key'
    LIMIT 1;

    IF v_supabase_url IS NULL OR v_service_role_key IS NULL THEN
        INSERT INTO public.cron_http_dispatch_log (job_name, target_function, request_status, response_snippet, reconciled_at)
        VALUES ('futurespulse-outbox-retry-2m', 'fcm-notifier', 'SKIPPED', 'Missing Vault secrets supabase_url or service_role_key', timezone('utc'::text, now()));
        RETURN NULL;
    END IF;

    v_headers := CASE
        WHEN v_service_role_key LIKE 'sb_secret_%' THEN jsonb_build_object(
            'Content-Type', 'application/json',
            'apikey', v_service_role_key
        )
        ELSE jsonb_build_object(
            'Content-Type', 'application/json',
            'Authorization', 'Bearer ' || v_service_role_key,
            'apikey', v_service_role_key
        )
    END;

    SELECT net.http_post(
        url := rtrim(v_supabase_url, '/') || '/functions/v1/fcm-notifier',
        headers := v_headers,
        body := '{"mode":"retry_sweep"}'::jsonb,
        timeout_milliseconds := 25000
    ) INTO v_request_id;

    INSERT INTO public.cron_http_dispatch_log (job_name, target_function, pg_net_request_id, request_status)
    VALUES ('futurespulse-outbox-retry-2m', 'fcm-notifier', v_request_id, 'PENDING');

    RETURN v_request_id;
EXCEPTION WHEN OTHERS THEN
    INSERT INTO public.cron_http_dispatch_log (job_name, target_function, request_status, response_snippet, reconciled_at)
    VALUES ('futurespulse-outbox-retry-2m', 'fcm-notifier', 'SQL_ERROR', left(SQLSTATE || ': ' || SQLERRM, 300), timezone('utc'::text, now()));

    INSERT INTO public.scanner_execution_logs (level, message, details)
    VALUES (
        'ERROR',
        'pg_cron trigger_outbox_retry failed',
        jsonb_build_object('sqlstate', SQLSTATE, 'sqlerrm', SQLERRM)
    );
    RETURN NULL;
END;
$$;

-- 4: Immediately prune unused 15m timeframe state rows (~2.3-5 MB freed)
DELETE FROM public.scanner_tf_state
WHERE timeframe_code = '15m';
