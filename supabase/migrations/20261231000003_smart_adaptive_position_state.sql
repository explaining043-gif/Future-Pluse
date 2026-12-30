-- Strictly additive migration for Smart Adaptive TP/SL Management System v2.
-- Does NOT drop, rename, or alter existing columns, constraints, or RLS policies.

ALTER TABLE public.managed_positions
    ADD COLUMN IF NOT EXISTS smart_state TEXT NOT NULL DEFAULT 'POSITION_DETECTED',
    ADD COLUMN IF NOT EXISTS max_achieved_roi_pct DOUBLE PRECISION NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS max_achieved_net_pnl_usd DOUBLE PRECISION NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS peak_trend_strength DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS current_roi_pct DOUBLE PRECISION NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS giveback_roi_pct DOUBLE PRECISION NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS giveback_usd DOUBLE PRECISION NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS profit_protection_score DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS data_confidence_score DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS sl_confirmed BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS tp_confirmed BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS profit_lock_active BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS protection_failure_reason TEXT,
    ADD COLUMN IF NOT EXISTS last_verified_sl_at_ms BIGINT,
    ADD COLUMN IF NOT EXISTS last_verified_tp_at_ms BIGINT,
    ADD COLUMN IF NOT EXISTS booked_roi_checkpoints_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN IF NOT EXISTS smart_state_history_json JSONB NOT NULL DEFAULT '[]'::jsonb;

-- Additive lifecycle tracking columns for pre-POST idempotency (CLAIMED -> SUBMITTED -> CONFIRMED/FAILED/UNKNOWN)
ALTER TABLE public.execution_idempotency
    ADD COLUMN IF NOT EXISTS attempt_count INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS last_error TEXT,
    ADD COLUMN IF NOT EXISTS submitted_at_ms BIGINT;

-- Bump pg_net cron timeout to 60000ms (matching 60s lock + multi-pass reconciliation) and emit warning if Vault secrets are absent.
DO $$
DECLARE
    v_job_id BIGINT;
BEGIN
    IF EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_cron')
       AND EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_net') THEN
        SELECT jobid INTO v_job_id FROM cron.job WHERE jobname = 'auto-position-manager-minute' LIMIT 1;
        IF v_job_id IS NOT NULL THEN
            PERFORM cron.unschedule(v_job_id);
        END IF;

        PERFORM cron.schedule(
            'auto-position-manager-minute',
            '* * * * *',
            $cmd$
            DO $inner$
            DECLARE
                v_url TEXT;
                v_secret TEXT;
            BEGIN
                SELECT decrypted_secret INTO v_url FROM vault.decrypted_secrets WHERE name = 'auto_position_manager_url' LIMIT 1;
                SELECT decrypted_secret INTO v_secret FROM vault.decrypted_secrets WHERE name = 'auto_position_manager_cron_secret' LIMIT 1;
                IF v_url IS NULL OR v_secret IS NULL THEN
                    RAISE WARNING 'auto-position-manager-minute skipped: Vault secrets auto_position_manager_url or auto_position_manager_cron_secret missing';
                    RETURN;
                END IF;
                PERFORM net.http_post(
                    url := v_url,
                    headers := jsonb_build_object(
                        'Content-Type', 'application/json',
                        'x-cron-secret', v_secret
                    ),
                    body := '{"action":"CRON_TICK"}'::jsonb,
                    timeout_milliseconds := 60000
                );
            END
            $inner$;
            $cmd$
        );
    END IF;
END
$$;
