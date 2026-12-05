-- 20261208000000_grant_dispatcher_rpcs.sql
-- Safely enforce least-privilege execute permissions on dispatcher and client-sync RPCs.

DO $$
BEGIN
    IF to_regprocedure('public.acquire_scanner_cycle_or_recover(text, integer, integer, boolean)') IS NOT NULL THEN
        REVOKE ALL ON FUNCTION public.acquire_scanner_cycle_or_recover(TEXT, INTEGER, INTEGER, BOOLEAN) FROM PUBLIC, anon, authenticated;
        GRANT EXECUTE ON FUNCTION public.acquire_scanner_cycle_or_recover(TEXT, INTEGER, INTEGER, BOOLEAN) TO service_role;
    END IF;

    IF to_regprocedure('public.trigger_scanner_dispatcher()') IS NOT NULL THEN
        REVOKE ALL ON FUNCTION public.trigger_scanner_dispatcher() FROM PUBLIC, anon, authenticated;
        GRANT EXECUTE ON FUNCTION public.trigger_scanner_dispatcher() TO postgres, service_role;
    END IF;

    IF to_regprocedure('public.get_scanner_health_summary()') IS NOT NULL THEN
        REVOKE ALL ON FUNCTION public.get_scanner_health_summary() FROM PUBLIC;
        GRANT EXECUTE ON FUNCTION public.get_scanner_health_summary() TO anon, authenticated, service_role;
    END IF;

    IF to_regprocedure('public.sync_cloud_signals_cursor(text, timestamp with time zone, uuid, integer)') IS NOT NULL THEN
        REVOKE ALL ON FUNCTION public.sync_cloud_signals_cursor(TEXT, TIMESTAMPTZ, UUID, INTEGER) FROM PUBLIC;
        GRANT EXECUTE ON FUNCTION public.sync_cloud_signals_cursor(TEXT, TIMESTAMPTZ, UUID, INTEGER) TO anon, authenticated, service_role;
    END IF;
END $$;

