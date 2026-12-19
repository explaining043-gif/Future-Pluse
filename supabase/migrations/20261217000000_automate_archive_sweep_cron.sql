-- FuturePlus: Automated Daily Archive Sweep via pg_cron & pg_net
-- Automatically offloads eligible cold records from Supabase to Turso & Cloudflare R2 every day at midnight (00:00 UTC).

CREATE EXTENSION IF NOT EXISTS pg_cron;
CREATE EXTENSION IF NOT EXISTS pg_net;

CREATE OR REPLACE FUNCTION public.trigger_archive_sweep()
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_supabase_url TEXT;
    v_service_role_key TEXT;
    v_headers JSONB;
    v_request_id BIGINT;
BEGIN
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
        VALUES ('futurespulse-archive-sweep-daily', 'archive-manager', 'SKIPPED', 'Missing Vault secrets supabase_url or service_role_key', timezone('utc'::text, now()));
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
        url := rtrim(v_supabase_url, '/') || '/functions/v1/archive-manager',
        headers := v_headers,
        body := '{"action":"run_archive_sweep","includeBackupCopy":true}'::jsonb,
        timeout_milliseconds := 30000
    ) INTO v_request_id;

    INSERT INTO public.cron_http_dispatch_log (job_name, target_function, pg_net_request_id, request_status)
    VALUES ('futurespulse-archive-sweep-daily', 'archive-manager', v_request_id, 'PENDING');

    RETURN v_request_id;
EXCEPTION WHEN OTHERS THEN
    INSERT INTO public.cron_http_dispatch_log (job_name, target_function, request_status, response_snippet, reconciled_at)
    VALUES ('futurespulse-archive-sweep-daily', 'archive-manager', 'SQL_ERROR', left(SQLSTATE || ': ' || SQLERRM, 300), timezone('utc'::text, now()));
    RETURN NULL;
END;
$$;

REVOKE ALL ON FUNCTION public.trigger_archive_sweep() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.trigger_archive_sweep() TO postgres, service_role;

-- Schedule daily archive sweep job idempotently at 00:00 UTC
DO $$
DECLARE
    v_job_id INTEGER;
BEGIN
    SELECT jobid INTO v_job_id FROM cron.job WHERE jobname = 'futurespulse-archive-sweep-daily' LIMIT 1;
    IF v_job_id IS NOT NULL THEN
        PERFORM cron.unschedule(v_job_id);
    END IF;

    PERFORM cron.schedule(
        'futurespulse-archive-sweep-daily',
        '0 0 * * *',
        'SELECT public.trigger_archive_sweep();'
    );
END;
$$;
