-- ============================================================================
-- Reduce Cloud Scanner & Outbox Cron Frequency to Stay Under 1 GB Log Ingestion Limit
-- 1. Reschedules futurespulse-scanner-5m from every 15m (96 scans/day) to every 30m ('1,31 * * * *' = 48 scans/day)
-- 2. Reschedules futurespulse-outbox-retry-2m from every 10m to hourly ('0 * * * *')
-- ============================================================================

CREATE EXTENSION IF NOT EXISTS pg_cron;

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

    SELECT jobid INTO v_job_id FROM cron.job WHERE jobname = 'futurespulse-outbox-retry-2m' LIMIT 1;
    IF v_job_id IS NOT NULL THEN
        PERFORM cron.unschedule(v_job_id);
    END IF;
    PERFORM cron.schedule(
        'futurespulse-outbox-retry-2m',
        '0 * * * *',
        'SELECT public.trigger_outbox_retry();'
    );
END $$;
