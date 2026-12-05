-- 20261207000000_cloud_scanner_recovery.sql
-- Idempotent recovery helper for stalled cloud scanner cycles and public dispatcher permissions

-- 1. Create public RPC to automatically clear stuck PROCESSING cycles and release distributed lock
CREATE OR REPLACE FUNCTION public.recover_stalled_scanner_cycle()
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_stalled_id UUID;
    v_count INTEGER := 0;
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
BEGIN
    -- Mark any cycle stuck in PROCESSING beyond 6 minutes as DEGRADED / completed
    FOR v_stalled_id IN
        SELECT cycle_id
        FROM public.scanner_cycles
        WHERE status = 'PROCESSING'
          AND COALESCE(heartbeat_at, started_at) < v_now - INTERVAL '6 minutes'
    LOOP
        UPDATE public.scanner_cycles
        SET status = CASE WHEN COALESCE(completed_symbols, 0) > 0 THEN 'DEGRADED' ELSE 'FAILED' END,
            completed_at = v_now,
            pending_batches = 0,
            error_summary = COALESCE(error_summary, 'Auto-recovered stalled cycle by client trigger')
        WHERE cycle_id = v_stalled_id;

        UPDATE public.scanner_batches
        SET status = 'FAILED',
            error_message = 'Batch timed out in stalled cycle'
        WHERE cycle_id = v_stalled_id
          AND status IN ('QUEUED', 'CLAIMED', 'RETRY');

        v_count := v_count + 1;
    END LOOP;

    -- Clear scheduler lock so new cycles can start immediately
    UPDATE public.scanner_scheduler_lock
    SET locked_by = NULL,
        lease_expires_at = NULL,
        active_cycle_id = NULL,
        updated_at = v_now
    WHERE lock_name = 'global_mtf_5m';

    RETURN jsonb_build_object(
        'recovered_cycles', v_count,
        'recovered_at', v_now
    );
END;
$$;

REVOKE ALL ON FUNCTION public.recover_stalled_scanner_cycle() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.recover_stalled_scanner_cycle() TO anon, authenticated, service_role;

-- 2. Allow anon and authenticated to invoke trigger_scanner_dispatcher
GRANT EXECUTE ON FUNCTION public.trigger_scanner_dispatcher() TO anon, authenticated, service_role;
