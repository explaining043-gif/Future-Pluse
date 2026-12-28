-- Repair migration: allow 'DEMO', 'TESTNET', and 'LIVE' environments across all
-- Dual Exchange Auto Management tables.
-- Fixes remote Postgres error:
--   new row for relation "exchange_credentials" violates check constraint "exchange_credentials_environment_check"
-- Safe & idempotent: preserves all existing rows and policies.

DO $$
DECLARE
    tbl TEXT;
    con RECORD;
BEGIN
    FOREACH tbl IN ARRAY ARRAY[
        'auto_management_settings',
        'exchange_credentials',
        'managed_positions',
        'management_audit_logs'
    ]
    LOOP
        IF to_regclass(format('public.%I', tbl)) IS NULL THEN
            CONTINUE;
        END IF;

        -- Drop any existing CHECK constraint referencing the environment column
        FOR con IN
            SELECT c.conname
            FROM pg_constraint c
            JOIN pg_class r ON r.oid = c.conrelid
            JOIN pg_namespace n ON n.oid = r.relnamespace
            WHERE n.nspname = 'public'
              AND r.relname = tbl
              AND c.contype = 'c'
              AND pg_get_constraintdef(c.oid) ILIKE '%environment%'
        LOOP
            EXECUTE format('ALTER TABLE public.%I DROP CONSTRAINT IF EXISTS %I', tbl, con.conname);
        END LOOP;

        EXECUTE format(
            'ALTER TABLE public.%I ADD CONSTRAINT %I CHECK (environment IN (''DEMO'', ''TESTNET'', ''LIVE''))',
            tbl,
            tbl || '_environment_check'
        );
    END LOOP;
END $$;
