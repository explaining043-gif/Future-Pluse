-- FuturePlus Auto Position Tracking Notification Enhancement
-- Idempotently adds 'STOP_LOSS_HIT' to position_management_events_event_type_check
-- without modifying any existing signal, scanner, or position data.

DO $$
DECLARE
    rec RECORD;
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.tables
        WHERE table_schema = 'public'
          AND table_name = 'position_management_events'
    ) THEN
        FOR rec IN
            SELECT conname
            FROM pg_constraint c
            JOIN pg_class t ON c.conrelid = t.oid
            JOIN pg_namespace n ON t.relnamespace = n.oid
            WHERE n.nspname = 'public'
              AND t.relname = 'position_management_events'
              AND c.contype = 'c'
              AND pg_get_constraintdef(c.oid) ILIKE '%event_type%'
        LOOP
            EXECUTE format('ALTER TABLE public.position_management_events DROP CONSTRAINT IF EXISTS %I', rec.conname);
        END LOOP;

        ALTER TABLE public.position_management_events
            ADD CONSTRAINT position_management_events_event_type_check
            CHECK (event_type IN (
                'POSITION_DETECTED',
                'AUTO_MANAGEMENT_ENABLED',
                'TP1_COMPLETED',
                'TP2_COMPLETED',
                'TP3_COMPLETED',
                'BREAK_EVEN_ACTIVATED',
                'TRAILING_STOP_UPDATED',
                'PARTIAL_CLOSE_COMPLETED',
                'FINAL_POSITION_CLOSED',
                'STOP_LOSS_HIT',
                'EXECUTION_FAILED',
                'EXCHANGE_DISCONNECTED',
                'AUTOMATION_SUSPENDED',
                'EMERGENCY_STOP_ACTIVATED'
            ));
    END IF;
END $$;
