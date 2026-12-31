-- =============================================================================
-- TRITON ENGINE — Fix Cloud Scan Routing, Signal Constraint, Cursor & Outbox
-- Strictly additive & idempotent. Preserves ATLAS and ORION engines and data.
-- Fixes:
--   1. Widens trading_signals chk_trading_signals_engine_id to allow 'TRITON'
--   2. Unifies enqueue_signal_outbox_events (removes ambiguous 1-arg overload,
--      uses (signal_id, device_id, event_type) conflict target, and routes
--      TRITON alerts strictly to approved TRITON users)
--   3. Updates sync_cloud_signals_cursor to honor 'TRITON' instead of rewriting
--      TRITON requests back to 'ATLAS'
--   4. Updates switch_user_engine_selection to accept 'TRITON'
-- =============================================================================

-- 1. Allow 'TRITON' in trading_signals.engine_id CHECK constraint
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'chk_trading_signals_engine_id'
          AND conrelid = 'public.trading_signals'::regclass
    ) THEN
        ALTER TABLE public.trading_signals
            DROP CONSTRAINT chk_trading_signals_engine_id;
    END IF;
    ALTER TABLE public.trading_signals
        ADD CONSTRAINT chk_trading_signals_engine_id
        CHECK (engine_id IN ('ATLAS', 'ORION', 'TRITON'));
EXCEPTION
    WHEN undefined_table THEN
        NULL;
END $$;

-- 2. Remove ambiguous 1-arg overload and unify canonical 4-arg outbox RPC
--    with strict 3-way per-user engine isolation (ATLAS / ORION / TRITON)
DROP FUNCTION IF EXISTS public.enqueue_signal_outbox_events(UUID[]);

CREATE OR REPLACE FUNCTION public.enqueue_signal_outbox_events(
    p_signal_ids UUID[],
    p_event_type TEXT DEFAULT 'SIGNAL_ACTIVATED',
    p_event_payload JSONB DEFAULT NULL,
    p_ttl_seconds INTEGER DEFAULT 7200
)
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_inserted INTEGER := 0;
    v_clean_type TEXT := COALESCE(NULLIF(trim(p_event_type), ''), 'SIGNAL_ACTIVATED');
    v_ttl INTEGER := LEAST(GREATEST(COALESCE(p_ttl_seconds, 7200), 300), 86400);
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_now_ms BIGINT := (EXTRACT(EPOCH FROM v_now) * 1000)::BIGINT;
BEGIN
    -- Block anon/authenticated callers while permitting service_role & internal postgres RPCs
    IF COALESCE(auth.role(), '') IN ('anon', 'authenticated') THEN
        RAISE EXCEPTION 'Access denied: enqueue_signal_outbox_events requires service_role';
    END IF;

    IF p_signal_ids IS NULL OR array_length(p_signal_ids, 1) IS NULL THEN
        RETURN 0;
    END IF;

    IF v_clean_type = 'SIGNAL_ACTIVATED' THEN
        PERFORM public.expire_overdue_trading_signals();
    END IF;

    WITH target_devices AS (
        SELECT
            tok.device_id,
            COALESCE(pref.active_engine, 'ATLAS') AS active_engine,
            COALESCE(pref.orion_production_approved, FALSE) AS orion_approved,
            COALESCE(pref.triton_production_approved, FALSE) AS triton_approved
        FROM public.fcm_device_tokens tok
        LEFT JOIN public.user_engine_preferences pref
            ON pref.user_id = tok.user_id
        WHERE tok.notifications_enabled = true
          AND tok.fcm_token IS NOT NULL
          AND trim(tok.fcm_token) <> ''
    ),
    eligible_signals AS (
        SELECT
            ts.signal_id,
            COALESCE(NULLIF(UPPER(BTRIM(ts.engine_id)), ''), 'ATLAS') AS signal_engine_id,
            CASE
                WHEN v_clean_type = 'SIGNAL_ACTIVATED' AND ts.expires_at_ms > v_now_ms
                    THEN to_timestamp(ts.expires_at_ms / 1000.0)
                ELSE v_now + make_interval(secs => v_ttl)
            END AS event_expires_at
        FROM public.trading_signals ts
        WHERE ts.signal_id = ANY(p_signal_ids)
          AND (
              v_clean_type <> 'SIGNAL_ACTIVATED'
              OR (ts.lifecycle_status = 'ACTIVE' AND ts.expires_at_ms > v_now_ms)
          )
    ),
    inserted_rows AS (
        INSERT INTO public.notification_outbox (
            signal_id,
            device_id,
            event_type,
            event_payload,
            status,
            expires_at
        )
        SELECT
            sig.signal_id,
            dev.device_id,
            v_clean_type,
            p_event_payload,
            'PENDING',
            sig.event_expires_at
        FROM eligible_signals sig
        CROSS JOIN target_devices dev
        WHERE (
            (sig.signal_engine_id = 'ATLAS' AND dev.active_engine = 'ATLAS')
            OR (sig.signal_engine_id = 'ORION' AND dev.active_engine = 'ORION' AND dev.orion_approved = TRUE)
            OR (sig.signal_engine_id = 'TRITON' AND dev.active_engine = 'TRITON' AND dev.triton_approved = TRUE)
        )
        ON CONFLICT (signal_id, device_id, event_type) DO NOTHING
        RETURNING 1
    )
    SELECT count(*)::INTEGER INTO v_inserted FROM inserted_rows;

    RETURN v_inserted;
END;
$$;

REVOKE ALL ON FUNCTION public.enqueue_signal_outbox_events(UUID[], TEXT, JSONB, INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.enqueue_signal_outbox_events(UUID[], TEXT, JSONB, INTEGER) TO postgres, service_role;

-- 3. Update sync_cloud_signals_cursor to honor ATLAS, ORION, and TRITON cleanly
DROP FUNCTION IF EXISTS public.sync_cloud_signals_cursor(TEXT, TIMESTAMPTZ, UUID, INTEGER);
DROP FUNCTION IF EXISTS public.sync_cloud_signals_cursor(TEXT, TIMESTAMPTZ, UUID, INTEGER, TEXT);

CREATE OR REPLACE FUNCTION public.sync_cloud_signals_cursor(
    p_device_id TEXT DEFAULT NULL,
    p_after_created_at TIMESTAMPTZ DEFAULT NULL,
    p_after_signal_id UUID DEFAULT NULL,
    p_limit INTEGER DEFAULT 100,
    p_engine_id TEXT DEFAULT NULL
)
RETURNS TABLE (
    signal_id UUID,
    symbol TEXT,
    direction TEXT,
    entry_timeframe TEXT,
    entry_price NUMERIC,
    entry_zone_low NUMERIC,
    entry_zone_high NUMERIC,
    stop_loss NUMERIC,
    tp1 NUMERIC,
    tp2 NUMERIC,
    tp3 NUMERIC,
    net_rr_tp1 NUMERIC,
    net_rr_tp2 NUMERIC,
    confidence_score INTEGER,
    signal_quality TEXT,
    regime TEXT,
    engine_id TEXT,
    engine_version TEXT,
    configuration_version TEXT,
    selection_revision BIGINT,
    signal_reason TEXT,
    invalidation_condition TEXT,
    score_summary TEXT,
    timeframe_summary JSONB,
    elliott_wave_summary JSONB,
    elliott_ai_insight JSONB,
    institutional_ai_summary JSONB,
    ai_decision_status TEXT,
    ai_final_decision TEXT,
    candle_confirmation_time_ms BIGINT,
    expires_at_ms BIGINT,
    lifecycle_status TEXT,
    expired_at TIMESTAMPTZ,
    invalidated_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ,
    outbox_event_id UUID,
    outbox_status TEXT
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_safe_limit INTEGER := LEAST(GREATEST(COALESCE(p_limit, 100), 1), 500);
    v_clean_device_id TEXT := NULLIF(btrim(COALESCE(p_device_id, '')), '');
    v_caller_role TEXT := COALESCE(auth.role(), '');
    v_can_read_outbox BOOLEAN := FALSE;
    v_effective_engine TEXT := NULL;
BEGIN
    IF v_clean_device_id IS NOT NULL AND v_clean_device_id ~ '^[A-Za-z0-9._:-]{8,128}$' THEN
        IF v_caller_role = 'service_role' THEN
            v_can_read_outbox := TRUE;
        ELSE
            v_can_read_outbox := EXISTS (
                SELECT 1
                FROM public.fcm_device_tokens tok
                WHERE tok.device_id = v_clean_device_id
                  AND (tok.user_id IS NULL OR tok.user_id = auth.uid())
            );
        END IF;
    END IF;

    IF p_engine_id IS NOT NULL AND UPPER(BTRIM(p_engine_id)) IN ('ATLAS', 'ORION', 'TRITON') THEN
        v_effective_engine := UPPER(BTRIM(p_engine_id));
        IF v_caller_role <> 'service_role' AND v_effective_engine = 'ORION' THEN
            IF NOT EXISTS (
                SELECT 1
                FROM public.user_engine_preferences p
                WHERE p.user_id = auth.uid()
                  AND p.active_engine = 'ORION'
                  AND p.orion_production_approved = true
            ) THEN
                v_effective_engine := 'ATLAS';
            END IF;
        ELSIF v_caller_role <> 'service_role' AND v_effective_engine = 'TRITON' THEN
            IF NOT EXISTS (
                SELECT 1
                FROM public.user_engine_preferences p
                WHERE p.user_id = auth.uid()
                  AND p.active_engine = 'TRITON'
                  AND p.triton_production_approved = true
            ) THEN
                v_effective_engine := 'ATLAS';
            END IF;
        END IF;
    ELSIF auth.uid() IS NOT NULL THEN
        SELECT CASE
            WHEN p.active_engine = 'ORION' AND p.orion_production_approved = true THEN 'ORION'
            WHEN p.active_engine = 'TRITON' AND p.triton_production_approved = true THEN 'TRITON'
            ELSE 'ATLAS'
        END
        INTO v_effective_engine
        FROM public.user_engine_preferences p
        WHERE p.user_id = auth.uid();
        v_effective_engine := COALESCE(v_effective_engine, 'ATLAS');
    ELSE
        v_effective_engine := 'ATLAS';
    END IF;

    RETURN QUERY
    SELECT
        ts.signal_id,
        ts.symbol,
        ts.direction,
        ts.entry_timeframe,
        ts.entry_price,
        ts.entry_zone_low,
        ts.entry_zone_high,
        ts.stop_loss,
        ts.tp1,
        ts.tp2,
        ts.tp3,
        ts.net_rr_tp1,
        ts.net_rr_tp2,
        ts.confidence_score,
        ts.signal_quality,
        ts.regime,
        ts.engine_id,
        ts.engine_version,
        ts.configuration_version,
        ts.selection_revision,
        ts.signal_reason,
        ts.invalidation_condition,
        ts.score_summary,
        ts.timeframe_summary,
        ts.elliott_wave_summary,
        ts.elliott_ai_insight,
        ts.institutional_ai_summary,
        ts.ai_decision_status,
        ts.ai_final_decision,
        ts.candle_confirmation_time_ms,
        ts.expires_at_ms,
        ts.lifecycle_status,
        ts.expired_at,
        ts.invalidated_at,
        ts.completed_at,
        ts.updated_at,
        ts.created_at,
        CASE WHEN v_can_read_outbox THEN ob.event_id ELSE NULL END AS outbox_event_id,
        CASE WHEN v_can_read_outbox THEN ob.status ELSE NULL END AS outbox_status
    FROM public.trading_signals ts
    LEFT JOIN public.notification_outbox ob
        ON v_can_read_outbox
       AND ob.signal_id = ts.signal_id
       AND ob.device_id = v_clean_device_id
    WHERE ts.engine_id = v_effective_engine
      AND (
        p_after_created_at IS NULL
        OR ts.created_at > p_after_created_at
        OR (
            ts.created_at = p_after_created_at
            AND p_after_signal_id IS NOT NULL
            AND ts.signal_id > p_after_signal_id
        )
    )
    ORDER BY ts.created_at ASC, ts.signal_id ASC
    LIMIT v_safe_limit;
END;
$$;

REVOKE ALL ON FUNCTION public.sync_cloud_signals_cursor(TEXT, TIMESTAMPTZ, UUID, INTEGER, TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.sync_cloud_signals_cursor(TEXT, TIMESTAMPTZ, UUID, INTEGER, TEXT) TO anon, authenticated, service_role;

-- 4. Update switch_user_engine_selection to accept ATLAS, ORION, and TRITON
CREATE OR REPLACE FUNCTION public.switch_user_engine_selection(
    p_user_id UUID,
    p_target_engine TEXT,
    p_engine_version TEXT DEFAULT NULL,
    p_config_version TEXT DEFAULT NULL,
    p_expected_revision BIGINT DEFAULT NULL,
    p_explicit_user_approval BOOLEAN DEFAULT FALSE,
    p_orion_shadow_mode_enabled BOOLEAN DEFAULT NULL
)
RETURNS public.user_engine_preferences
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_caller_role TEXT := COALESCE(auth.role(), '');
    v_target TEXT := UPPER(BTRIM(COALESCE(p_target_engine, '')));
    v_existing public.user_engine_preferences%ROWTYPE;
    v_found BOOLEAN := FALSE;
    v_next_rev BIGINT;
    v_next_orion_approved BOOLEAN;
    v_next_triton_approved BOOLEAN;
    v_next_shadow BOOLEAN;
    v_next_version TEXT;
    v_next_cfg TEXT;
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_result public.user_engine_preferences%ROWTYPE;
BEGIN
    IF v_caller_role <> 'service_role' AND (auth.uid() IS NULL OR auth.uid() <> p_user_id) THEN
        RAISE EXCEPTION 'Forbidden: cannot modify another user engine selection' USING ERRCODE = '42501';
    END IF;

    IF v_target NOT IN ('ATLAS', 'ORION', 'TRITON') THEN
        RAISE EXCEPTION 'Invalid engine_id: %. Must be ATLAS, ORION, or TRITON', v_target USING ERRCODE = '22023';
    END IF;

    SELECT * INTO v_existing
    FROM public.user_engine_preferences
    WHERE user_id = p_user_id
    FOR UPDATE;
    v_found := FOUND;

    IF v_found AND p_expected_revision IS NOT NULL AND v_existing.selection_revision <> p_expected_revision THEN
        RAISE EXCEPTION 'STALE_REVISION: expected %, current %', p_expected_revision, v_existing.selection_revision
            USING ERRCODE = '40001';
    END IF;

    v_next_orion_approved := CASE
        WHEN v_target = 'ORION' THEN (COALESCE(v_existing.orion_production_approved, FALSE) OR COALESCE(p_explicit_user_approval, FALSE))
        ELSE COALESCE(v_existing.orion_production_approved, FALSE)
    END;
    v_next_triton_approved := CASE
        WHEN v_target = 'TRITON' THEN (COALESCE(v_existing.triton_production_approved, FALSE) OR COALESCE(p_explicit_user_approval, FALSE))
        ELSE COALESCE(v_existing.triton_production_approved, FALSE)
    END;

    IF v_target = 'ORION' AND NOT v_next_orion_approved THEN
        RAISE EXCEPTION 'ORION_APPROVAL_REQUIRED: explicit user approval required to activate ORION'
            USING ERRCODE = '42501';
    END IF;
    IF v_target = 'TRITON' AND NOT v_next_triton_approved THEN
        RAISE EXCEPTION 'TRITON_APPROVAL_REQUIRED: explicit user approval required to activate TRITON'
            USING ERRCODE = '42501';
    END IF;

    v_next_rev := CASE WHEN v_found THEN v_existing.selection_revision + 1 ELSE 1 END;
    v_next_shadow := COALESCE(p_orion_shadow_mode_enabled, v_existing.orion_shadow_mode_enabled, TRUE);
    v_next_version := COALESCE(
        NULLIF(BTRIM(p_engine_version), ''),
        CASE
            WHEN v_target = 'ORION' THEN 'orion-1.2.0'
            WHEN v_target = 'TRITON' THEN 'triton-dec13-verified-1.0.0'
            ELSE 'v4-adaptive-persistence'
        END
    );
    v_next_cfg := COALESCE(
        NULLIF(BTRIM(p_config_version), ''),
        CASE
            WHEN v_target = 'ORION' THEN 'orion-cfg-1.2.0'
            WHEN v_target = 'TRITON' THEN 'triton-cfg-1.0.0'
            ELSE 'atlas-cfg-1.0.0'
        END
    );

    INSERT INTO public.user_engine_preferences (
        user_id,
        active_engine,
        engine_version,
        engine_config_version,
        selection_revision,
        activation_status,
        activation_timestamp,
        orion_shadow_mode_enabled,
        orion_production_approved,
        orion_approved_at,
        triton_production_approved,
        triton_approved_at,
        live_auto_trading_enabled,
        updated_at
    ) VALUES (
        p_user_id,
        v_target,
        v_next_version,
        v_next_cfg,
        v_next_rev,
        'ACTIVE',
        v_now,
        v_next_shadow,
        v_next_orion_approved,
        CASE WHEN v_target = 'ORION' THEN COALESCE(v_existing.orion_approved_at, v_now) ELSE v_existing.orion_approved_at END,
        v_next_triton_approved,
        CASE WHEN v_target = 'TRITON' THEN COALESCE(v_existing.triton_approved_at, v_now) ELSE v_existing.triton_approved_at END,
        FALSE,
        v_now
    )
    ON CONFLICT (user_id) DO UPDATE SET
        active_engine = EXCLUDED.active_engine,
        engine_version = EXCLUDED.engine_version,
        engine_config_version = EXCLUDED.engine_config_version,
        selection_revision = EXCLUDED.selection_revision,
        activation_status = 'ACTIVE',
        activation_timestamp = EXCLUDED.activation_timestamp,
        orion_shadow_mode_enabled = EXCLUDED.orion_shadow_mode_enabled,
        orion_production_approved = EXCLUDED.orion_production_approved,
        orion_approved_at = EXCLUDED.orion_approved_at,
        triton_production_approved = EXCLUDED.triton_production_approved,
        triton_approved_at = EXCLUDED.triton_approved_at,
        live_auto_trading_enabled = FALSE,
        updated_at = EXCLUDED.updated_at
    RETURNING * INTO v_result;

    RETURN v_result;
END;
$$;

REVOKE ALL ON FUNCTION public.switch_user_engine_selection(UUID, TEXT, TEXT, TEXT, BIGINT, BOOLEAN, BOOLEAN) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.switch_user_engine_selection(UUID, TEXT, TEXT, TEXT, BIGINT, BOOLEAN, BOOLEAN) TO authenticated, service_role;
