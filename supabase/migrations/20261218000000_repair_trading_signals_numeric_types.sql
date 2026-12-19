-- ============================================================================
-- Ensure trading_signals price/RR columns are NUMERIC to match
-- sync_cloud_signals_cursor RETURNS TABLE signature when upgraded from
-- simplified REAL columns.
-- ============================================================================

DO $$
DECLARE
    v_col TEXT;
    v_cols TEXT[] := ARRAY[
        'entry_price',
        'entry_zone_low',
        'entry_zone_high',
        'stop_loss',
        'tp1',
        'tp2',
        'tp3',
        'net_rr_tp1',
        'net_rr_tp2'
    ];
BEGIN
    IF to_regclass('public.trading_signals') IS NOT NULL THEN
        FOREACH v_col IN ARRAY v_cols LOOP
            IF EXISTS (
                SELECT 1
                FROM information_schema.columns
                WHERE table_schema = 'public'
                  AND table_name = 'trading_signals'
                  AND column_name = v_col
                  AND data_type IN ('real', 'double precision')
            ) THEN
                EXECUTE format(
                    'ALTER TABLE public.trading_signals ALTER COLUMN %I TYPE NUMERIC USING %I::NUMERIC',
                    v_col,
                    v_col
                );
            END IF;
        END LOOP;
    END IF;
END $$;
