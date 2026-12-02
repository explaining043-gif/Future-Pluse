-- Enable pg_cron and pg_net for automated 5-minute MTF cloud scanning
CREATE EXTENSION IF NOT EXISTS pg_cron;
CREATE EXTENSION IF NOT EXISTS pg_net;

-- Helper invoked by pg_cron that reads Supabase URL and service_role key from Vault
CREATE OR REPLACE FUNCTION public.trigger_scanner_dispatcher()
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, vault, net, pg_temp
AS $$
DECLARE
    v_supabase_url TEXT;
    v_service_role_key TEXT;
    v_request_id BIGINT;
BEGIN
    SELECT decrypted_secret INTO v_supabase_url
    FROM vault.decrypted_secrets
    WHERE name = 'supabase_url'
    LIMIT 1;

    SELECT decrypted_secret INTO v_service_role_key
    FROM vault.decrypted_secrets
    WHERE name = 'service_role_key'
    LIMIT 1;

    IF v_supabase_url IS NULL OR v_supabase_url = '' OR v_service_role_key IS NULL OR v_service_role_key = '' THEN
        INSERT INTO public.scanner_execution_logs (level, message, details)
        VALUES (
            'WARN',
            'pg_cron skipped scanner-dispatcher call: missing Vault secrets supabase_url or service_role_key',
            jsonb_build_object(
                'has_url', v_supabase_url IS NOT NULL AND v_supabase_url <> '',
                'has_key', v_service_role_key IS NOT NULL AND v_service_role_key <> ''
            )
        );
        RETURN NULL;
    END IF;

    SELECT net.http_post(
        url := rtrim(v_supabase_url, '/') || '/functions/v1/scanner-dispatcher',
        headers := jsonb_build_object(
            'Content-Type', 'application/json',
            'Authorization', 'Bearer ' || v_service_role_key,
            'apikey', v_service_role_key
        ),
        body := '{}'::jsonb,
        timeout_milliseconds := 10000
    ) INTO v_request_id;

    RETURN v_request_id;
END;
$$;

REVOKE ALL ON FUNCTION public.trigger_scanner_dispatcher() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.trigger_scanner_dispatcher() TO postgres, service_role;

-- Schedule automated 5-minute scan idempotently
DO $$
DECLARE
    v_job_id BIGINT;
BEGIN
    SELECT jobid INTO v_job_id
    FROM cron.job
    WHERE jobname = 'futurespulse-scanner-5m'
    LIMIT 1;

    IF v_job_id IS NOT NULL THEN
        PERFORM cron.unschedule(v_job_id);
    END IF;

    PERFORM cron.schedule(
        'futurespulse-scanner-5m',
        '*/5 * * * *',
        'SELECT public.trigger_scanner_dispatcher();'
    );
END $$;
