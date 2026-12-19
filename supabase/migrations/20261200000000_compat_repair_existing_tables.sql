-- ============================================================================
-- Compatibility Pre-Repair Migration for Projects Bootstrapped with master_schema_init.sql
-- Safe & Idempotent: No-op on blank databases; upgrades simplified tables so
-- 20261201..20261217 migrations and all 8 Edge Functions execute cleanly.
-- ============================================================================

CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

DO $$
DECLARE
    v_con RECORD;
BEGIN
    -- 1. Repair scanner_cycles (drop restrictive status CHECK if present)
    IF to_regclass('public.scanner_cycles') IS NOT NULL THEN
        FOR v_con IN
            SELECT c.conname
            FROM pg_constraint c
            JOIN pg_class t ON t.oid = c.conrelid
            JOIN pg_namespace n ON n.oid = t.relnamespace
            WHERE n.nspname = 'public' AND t.relname = 'scanner_cycles' AND c.contype = 'c'
        LOOP
            EXECUTE format('ALTER TABLE public.scanner_cycles DROP CONSTRAINT IF EXISTS %I', v_con.conname);
        END LOOP;
    END IF;

    -- 2. Repair scanner_symbols (add missing worker columns)
    IF to_regclass('public.scanner_symbols') IS NOT NULL THEN
        ALTER TABLE public.scanner_symbols
            ADD COLUMN IF NOT EXISTS is_active BOOLEAN NOT NULL DEFAULT true,
            ADD COLUMN IF NOT EXISTS last_15m_closed_at BIGINT,
            ADD COLUMN IF NOT EXISTS last_1h_closed_at BIGINT,
            ADD COLUMN IF NOT EXISTS last_4h_closed_at BIGINT,
            ADD COLUMN IF NOT EXISTS last_1d_closed_at BIGINT,
            ADD COLUMN IF NOT EXISTS last_error TEXT;
    END IF;

    -- 3. Repair scanner_batches (align simplified symbol/timeframe_code to symbols[] batch queue)
    IF to_regclass('public.scanner_batches') IS NOT NULL THEN
        FOR v_con IN
            SELECT c.conname
            FROM pg_constraint c
            JOIN pg_class t ON t.oid = c.conrelid
            JOIN pg_namespace n ON n.oid = t.relnamespace
            WHERE n.nspname = 'public' AND t.relname = 'scanner_batches' AND c.contype = 'c'
        LOOP
            EXECUTE format('ALTER TABLE public.scanner_batches DROP CONSTRAINT IF EXISTS %I', v_con.conname);
        END LOOP;

        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'scanner_batches' AND column_name = 'symbol'
        ) THEN
            ALTER TABLE public.scanner_batches ALTER COLUMN symbol DROP NOT NULL;
        END IF;

        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'scanner_batches' AND column_name = 'timeframe_code'
        ) THEN
            ALTER TABLE public.scanner_batches ALTER COLUMN timeframe_code DROP NOT NULL;
        END IF;

        ALTER TABLE public.scanner_batches
            ADD COLUMN IF NOT EXISTS symbols TEXT[] NOT NULL DEFAULT '{}'::text[],
            ADD COLUMN IF NOT EXISTS max_retries INTEGER NOT NULL DEFAULT 3,
            ADD COLUMN IF NOT EXISTS locked_until TIMESTAMPTZ,
            ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
            ADD COLUMN IF NOT EXISTS batch_index INTEGER NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS heartbeat_at TIMESTAMPTZ,
            ADD COLUMN IF NOT EXISTS next_retry_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
            ADD COLUMN IF NOT EXISTS success_count INTEGER NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS failed_count INTEGER NOT NULL DEFAULT 0;
    END IF;

    -- 4. Repair trading_signals (support CONFIRMED_LONG/CONFIRMED_SHORT, TEXT score_summary, nullable ai_final_decision, dedupe_key)
    IF to_regclass('public.trading_signals') IS NOT NULL THEN
        FOR v_con IN
            SELECT c.conname
            FROM pg_constraint c
            JOIN pg_class t ON t.oid = c.conrelid
            JOIN pg_namespace n ON n.oid = t.relnamespace
            WHERE n.nspname = 'public' AND t.relname = 'trading_signals' AND c.contype = 'c'
        LOOP
            EXECUTE format('ALTER TABLE public.trading_signals DROP CONSTRAINT IF EXISTS %I', v_con.conname);
        END LOOP;

        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'trading_signals'
              AND column_name = 'score_summary' AND data_type <> 'text'
        ) THEN
            ALTER TABLE public.trading_signals ALTER COLUMN score_summary TYPE TEXT USING score_summary::TEXT;
        END IF;

        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'trading_signals'
              AND column_name = 'entry_price' AND data_type IN ('real', 'double precision')
        ) THEN
            ALTER TABLE public.trading_signals
                ALTER COLUMN entry_price TYPE NUMERIC USING entry_price::NUMERIC,
                ALTER COLUMN entry_zone_low TYPE NUMERIC USING entry_zone_low::NUMERIC,
                ALTER COLUMN entry_zone_high TYPE NUMERIC USING entry_zone_high::NUMERIC,
                ALTER COLUMN stop_loss TYPE NUMERIC USING stop_loss::NUMERIC,
                ALTER COLUMN tp1 TYPE NUMERIC USING tp1::NUMERIC,
                ALTER COLUMN tp2 TYPE NUMERIC USING tp2::NUMERIC,
                ALTER COLUMN tp3 TYPE NUMERIC USING tp3::NUMERIC,
                ALTER COLUMN net_rr_tp1 TYPE NUMERIC USING net_rr_tp1::NUMERIC,
                ALTER COLUMN net_rr_tp2 TYPE NUMERIC USING net_rr_tp2::NUMERIC;
        END IF;

        ALTER TABLE public.trading_signals
            ALTER COLUMN ai_decision_status DROP NOT NULL,
            ALTER COLUMN ai_final_decision DROP NOT NULL,
            ALTER COLUMN signal_reason DROP NOT NULL,
            ALTER COLUMN invalidation_condition DROP NOT NULL;

        ALTER TABLE public.trading_signals
            ADD COLUMN IF NOT EXISTS dedupe_key TEXT,
            ADD COLUMN IF NOT EXISTS decision_snapshot JSONB,
            ADD COLUMN IF NOT EXISTS last_monitored_at TIMESTAMPTZ;

        IF NOT EXISTS (
            SELECT 1 FROM pg_constraint
            WHERE conrelid = 'public.trading_signals'::regclass
              AND conname = 'trading_signals_dedupe_key_key'
        ) THEN
            UPDATE public.trading_signals
            SET dedupe_key = symbol || '_' || entry_timeframe || '_' || direction || '_' || candle_confirmation_time_ms::TEXT || '_' || signal_id::TEXT
            WHERE dedupe_key IS NULL;

            ALTER TABLE public.trading_signals
                ADD CONSTRAINT trading_signals_dedupe_key_key UNIQUE (dedupe_key);
        END IF;
    END IF;

    -- 5. Repair fcm_device_tokens
    IF to_regclass('public.fcm_device_tokens') IS NOT NULL THEN
        ALTER TABLE public.fcm_device_tokens
            ADD COLUMN IF NOT EXISTS device_id TEXT,
            ADD COLUMN IF NOT EXISTS platform TEXT NOT NULL DEFAULT 'android',
            ADD COLUMN IF NOT EXISTS app_id TEXT,
            ADD COLUMN IF NOT EXISTS notifications_enabled BOOLEAN NOT NULL DEFAULT true;

        UPDATE public.fcm_device_tokens
        SET device_id = COALESCE(device_id, token_id::TEXT)
        WHERE device_id IS NULL;

        IF NOT EXISTS (
            SELECT 1 FROM pg_constraint
            WHERE conrelid = 'public.fcm_device_tokens'::regclass
              AND contype = 'u'
              AND pg_get_constraintdef(oid) ILIKE '%(device_id)%'
        ) THEN
            ALTER TABLE public.fcm_device_tokens ADD CONSTRAINT fcm_device_tokens_device_id_key UNIQUE (device_id);
        END IF;
    END IF;

    -- 6. Repair notification_outbox
    IF to_regclass('public.notification_outbox') IS NOT NULL THEN
        FOR v_con IN
            SELECT c.conname
            FROM pg_constraint c
            JOIN pg_class t ON t.oid = c.conrelid
            JOIN pg_namespace n ON n.oid = t.relnamespace
            WHERE n.nspname = 'public' AND t.relname = 'notification_outbox' AND c.contype = 'c'
        LOOP
            EXECUTE format('ALTER TABLE public.notification_outbox DROP CONSTRAINT IF EXISTS %I', v_con.conname);
        END LOOP;

        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'notification_outbox' AND column_name = 'symbol'
        ) THEN
            ALTER TABLE public.notification_outbox ALTER COLUMN symbol DROP NOT NULL;
        END IF;
        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'notification_outbox' AND column_name = 'direction'
        ) THEN
            ALTER TABLE public.notification_outbox ALTER COLUMN direction DROP NOT NULL;
        END IF;
        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'notification_outbox' AND column_name = 'event_payload'
        ) THEN
            ALTER TABLE public.notification_outbox ALTER COLUMN event_payload DROP NOT NULL;
        END IF;
        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'notification_outbox' AND column_name = 'event_type'
        ) THEN
            ALTER TABLE public.notification_outbox ALTER COLUMN event_type SET DEFAULT 'NEW_SIGNAL';
            ALTER TABLE public.notification_outbox ALTER COLUMN event_type DROP NOT NULL;
        END IF;

        ALTER TABLE public.notification_outbox
            ADD COLUMN IF NOT EXISTS device_id TEXT,
            ADD COLUMN IF NOT EXISTS event_type TEXT NOT NULL DEFAULT 'NEW_SIGNAL',
            ADD COLUMN IF NOT EXISTS attempt_count INTEGER NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS max_attempts INTEGER NOT NULL DEFAULT 5,
            ADD COLUMN IF NOT EXISTS next_retry_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
            ADD COLUMN IF NOT EXISTS expires_at TIMESTAMPTZ NOT NULL DEFAULT (timezone('utc'::text, now()) + INTERVAL '2 hours'),
            ADD COLUMN IF NOT EXISTS fcm_message_id TEXT,
            ADD COLUMN IF NOT EXISTS http_status_code INTEGER,
            ADD COLUMN IF NOT EXISTS last_error TEXT,
            ADD COLUMN IF NOT EXISTS sent_at TIMESTAMPTZ,
            ADD COLUMN IF NOT EXISTS delivered_at TIMESTAMPTZ,
            ADD COLUMN IF NOT EXISTS acknowledged_at TIMESTAMPTZ,
            ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now());

        ALTER TABLE public.notification_outbox
            ADD CONSTRAINT notification_outbox_status_check CHECK (
                status IN ('PENDING', 'SENDING', 'SENT', 'DELIVERED', 'ACKNOWLEDGED', 'RETRY', 'EXPIRED', 'FAILED')
            );

        IF NOT EXISTS (
            SELECT 1 FROM pg_constraint
            WHERE conrelid = 'public.notification_outbox'::regclass
              AND conname = 'notification_outbox_signal_device_event_key'
        ) THEN
            CREATE UNIQUE INDEX IF NOT EXISTS idx_notification_outbox_signal_device_unique
                ON public.notification_outbox (signal_id, device_id)
                WHERE device_id IS NOT NULL;
        END IF;
    END IF;

    -- 7. Repair elliott_wave_analyses
    IF to_regclass('public.elliott_wave_analyses') IS NOT NULL THEN
        ALTER TABLE public.elliott_wave_analyses
            ADD COLUMN IF NOT EXISTS degree TEXT NOT NULL DEFAULT 'MINOR',
            ADD COLUMN IF NOT EXISTS wave_score INTEGER NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS invalidation_level NUMERIC,
            ADD COLUMN IF NOT EXISTS primary_count_json JSONB NOT NULL DEFAULT '{}'::jsonb,
            ADD COLUMN IF NOT EXISTS alternatives_json JSONB NOT NULL DEFAULT '[]'::jsonb,
            ADD COLUMN IF NOT EXISTS signal_impact_json JSONB NOT NULL DEFAULT '{}'::jsonb,
            ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now());

        IF NOT EXISTS (
            SELECT 1 FROM pg_constraint
            WHERE conrelid = 'public.elliott_wave_analyses'::regclass
              AND contype = 'u'
              AND pg_get_constraintdef(oid) ILIKE '%symbol, timeframe_code, closed_candle_time_ms%'
        ) THEN
            ALTER TABLE public.elliott_wave_analyses
                ADD CONSTRAINT elliott_wave_analyses_sym_tf_time_key UNIQUE (symbol, timeframe_code, closed_candle_time_ms);
        END IF;
    END IF;

    -- 8. Repair institutional_ai_reviews
    IF to_regclass('public.institutional_ai_reviews') IS NOT NULL THEN
        ALTER TABLE public.institutional_ai_reviews
            ADD COLUMN IF NOT EXISTS scan_cycle_id TEXT NOT NULL DEFAULT '',
            ADD COLUMN IF NOT EXISTS quantitative_decision TEXT NOT NULL DEFAULT 'NO_TRADE',
            ADD COLUMN IF NOT EXISTS quantitative_score INTEGER NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS quantitative_status TEXT NOT NULL DEFAULT 'QUANTITATIVE_ANALYSIS_COMPLETE',
            ADD COLUMN IF NOT EXISTS gemini_decision TEXT NOT NULL DEFAULT 'NONE',
            ADD COLUMN IF NOT EXISTS mtf_assessment_json JSONB NOT NULL DEFAULT '{}'::jsonb,
            ADD COLUMN IF NOT EXISTS reversal_risk TEXT,
            ADD COLUMN IF NOT EXISTS entry_timing TEXT,
            ADD COLUMN IF NOT EXISTS primary_scenario_json JSONB NOT NULL DEFAULT '{}'::jsonb,
            ADD COLUMN IF NOT EXISTS alternative_scenario_json JSONB NOT NULL DEFAULT '{}'::jsonb,
            ADD COLUMN IF NOT EXISTS counter_argument_json JSONB NOT NULL DEFAULT '{}'::jsonb,
            ADD COLUMN IF NOT EXISTS reason_codes TEXT[] NOT NULL DEFAULT '{}'::text[],
            ADD COLUMN IF NOT EXISTS explanation TEXT NOT NULL DEFAULT '',
            ADD COLUMN IF NOT EXISTS model_name TEXT,
            ADD COLUMN IF NOT EXISTS prompt_version TEXT NOT NULL DEFAULT 'v1',
            ADD COLUMN IF NOT EXISTS feature_hash TEXT,
            ADD COLUMN IF NOT EXISTS prompt_tokens INTEGER NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS output_tokens INTEGER NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS cache_hit BOOLEAN NOT NULL DEFAULT FALSE,
            ADD COLUMN IF NOT EXISTS ai_execution_status TEXT NOT NULL DEFAULT 'COMPLETED',
            ADD COLUMN IF NOT EXISTS analysis_payload_json JSONB NOT NULL DEFAULT '{}'::jsonb,
            ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now());

        IF NOT EXISTS (
            SELECT 1 FROM pg_constraint
            WHERE conrelid = 'public.institutional_ai_reviews'::regclass
              AND contype = 'u'
              AND pg_get_constraintdef(oid) ILIKE '%symbol, candle_confirmation_time_ms, prompt_version%'
        ) THEN
            ALTER TABLE public.institutional_ai_reviews
                ADD CONSTRAINT institutional_ai_reviews_sym_time_prompt_key UNIQUE (symbol, candle_confirmation_time_ms, prompt_version);
        END IF;
    END IF;

    -- 9. Repair ai_entry_setups & ai_confirmation_checks
    IF to_regclass('public.ai_entry_setups') IS NOT NULL THEN
        ALTER TABLE public.ai_entry_setups
            ADD COLUMN IF NOT EXISTS entry_zone_low NUMERIC(18, 8) NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS entry_zone_high NUMERIC(18, 8) NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS tp1 NUMERIC(18, 8) NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS tp2 NUMERIC(18, 8) NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS tp3 NUMERIC(18, 8) NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS invalidation_price NUMERIC(18, 8) NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS confirmation_conditions TEXT[] NOT NULL DEFAULT '{}'::text[],
            ADD COLUMN IF NOT EXISTS status_reason TEXT,
            ADD COLUMN IF NOT EXISTS expires_at_ms BIGINT NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS setup_payload_json JSONB NOT NULL DEFAULT '{}'::jsonb,
            ADD COLUMN IF NOT EXISTS confirmed_at TIMESTAMPTZ,
            ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now());
    END IF;

    IF to_regclass('public.ai_confirmation_checks') IS NOT NULL THEN
        ALTER TABLE public.ai_confirmation_checks
            ADD COLUMN IF NOT EXISTS audit_json JSONB NOT NULL DEFAULT '{}'::jsonb,
            ADD COLUMN IF NOT EXISTS risk_firewall_json JSONB NOT NULL DEFAULT '{}'::jsonb,
            ADD COLUMN IF NOT EXISTS execution_price NUMERIC(18, 8) NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS reason TEXT NOT NULL DEFAULT '';
    END IF;

    -- 10. Repair archive tables
    IF to_regclass('public.archive_retention_policies') IS NOT NULL THEN
        ALTER TABLE public.archive_retention_policies
            ADD COLUMN IF NOT EXISTS keep_latest_per_symbol BOOLEAN NOT NULL DEFAULT true,
            ADD COLUMN IF NOT EXISTS protect_active_records BOOLEAN NOT NULL DEFAULT true,
            ADD COLUMN IF NOT EXISTS delete_after_verification BOOLEAN NOT NULL DEFAULT false,
            ADD COLUMN IF NOT EXISTS notes TEXT;
    END IF;

    IF to_regclass('public.archive_batches') IS NOT NULL THEN
        ALTER TABLE public.archive_batches
            ADD COLUMN IF NOT EXISTS min_record_ts TIMESTAMPTZ,
            ADD COLUMN IF NOT EXISTS max_record_ts TIMESTAMPTZ,
            ADD COLUMN IF NOT EXISTS min_cursor_id TEXT,
            ADD COLUMN IF NOT EXISTS max_cursor_id TEXT,
            ADD COLUMN IF NOT EXISTS r2_manifest_key TEXT,
            ADD COLUMN IF NOT EXISTS r2_etag TEXT,
            ADD COLUMN IF NOT EXISTS r2_byte_size BIGINT NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS backup_object_key TEXT,
            ADD COLUMN IF NOT EXISTS cleanup_approved BOOLEAN NOT NULL DEFAULT false,
            ADD COLUMN IF NOT EXISTS cleanup_executed_at TIMESTAMPTZ,
            ADD COLUMN IF NOT EXISTS worker_lock_id TEXT,
            ADD COLUMN IF NOT EXISTS error_message TEXT,
            ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT now();
    END IF;

    IF to_regclass('public.archive_record_watermarks') IS NOT NULL THEN
        ALTER TABLE public.archive_record_watermarks
            ADD COLUMN IF NOT EXISTS record_ts TIMESTAMPTZ;
    END IF;
END $$;
