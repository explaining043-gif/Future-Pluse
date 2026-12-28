-- FuturePlus Dual Exchange Auto Position Management:
-- 1. Persist live trend & TP/SL plan targets on managed_positions
-- 2. Add idempotent pg_cron 2-minute background reconciliation & SL/TP guard schedule

ALTER TABLE public.managed_positions
    ADD COLUMN IF NOT EXISTS suggested_sl DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS suggested_tp1 DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS suggested_tp2 DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS suggested_tp3 DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS trend_bias TEXT,
    ADD COLUMN IF NOT EXISTS trend_strength DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS reversal_risk DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS trend_summary TEXT;

CREATE EXTENSION IF NOT EXISTS pg_cron;
CREATE EXTENSION IF NOT EXISTS pg_net;

CREATE OR REPLACE FUNCTION public.trigger_auto_position_manager()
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
        RETURN NULL;
    END IF;

    SELECT net.http_post(
        url := rtrim(v_supabase_url, '/') || '/functions/v1/auto-position-manager',
        headers := jsonb_build_object(
            'Content-Type', 'application/json',
            'Authorization', 'Bearer ' || v_service_role_key,
            'apikey', v_service_role_key
        ),
        body := '{}'::jsonb,
        timeout_milliseconds := 15000
    ) INTO v_request_id;

    RETURN v_request_id;
END;
$$;

REVOKE ALL ON FUNCTION public.trigger_auto_position_manager() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.trigger_auto_position_manager() TO postgres, service_role;

DO $$
DECLARE
    v_job_id BIGINT;
BEGIN
    SELECT jobid INTO v_job_id
    FROM cron.job
    WHERE jobname = 'futurespulse-auto-position-manager-2m'
    LIMIT 1;

    IF v_job_id IS NOT NULL THEN
        PERFORM cron.unschedule(v_job_id);
    END IF;

    PERFORM cron.schedule(
        'futurespulse-auto-position-manager-2m',
        '*/2 * * * *',
        'SELECT public.trigger_auto_position_manager();'
    );
END $$;

NOTIFY pgrst, 'reload schema';
