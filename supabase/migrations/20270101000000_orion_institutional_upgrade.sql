-- FuturePlus — ORION Institutional Trend Intelligence & Diagnostics Upgrade
-- Strictly additive migration preserving all ATLAS tables, signals, and existing ORION schema.

CREATE TABLE IF NOT EXISTS public.orion_candidate_diagnostics (
    id BIGSERIAL PRIMARY KEY,
    signal_id TEXT NOT NULL UNIQUE,
    exchange TEXT NOT NULL CHECK (exchange IN ('BINANCE', 'BYBIT')),
    symbol TEXT NOT NULL,
    liquidity_rank INTEGER NULL,
    quote_volume_24h NUMERIC NULL,
    spread_bps NUMERIC NULL,
    trend_direction TEXT NOT NULL,
    lifecycle_stage TEXT NOT NULL,
    exhaustion_score INTEGER NOT NULL DEFAULT 0,
    reversal_risk_level TEXT NOT NULL,
    entry_quality_score INTEGER NOT NULL DEFAULT 0,
    remaining_move_atr NUMERIC NULL,
    net_risk_reward NUMERIC NULL,
    passed_all_gates BOOLEAN NOT NULL DEFAULT FALSE,
    rejection_codes TEXT[] NOT NULL DEFAULT ARRAY[]::TEXT[],
    diagnostic_summary TEXT NOT NULL,
    candle_timestamp BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

CREATE INDEX IF NOT EXISTS idx_orion_candidate_diagnostics_exchange_created
    ON public.orion_candidate_diagnostics (exchange, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_orion_candidate_diagnostics_symbol
    ON public.orion_candidate_diagnostics (exchange, symbol, candle_timestamp DESC);

ALTER TABLE public.orion_candidate_diagnostics ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "orion_candidate_diagnostics_read_authenticated" ON public.orion_candidate_diagnostics;
CREATE POLICY "orion_candidate_diagnostics_read_authenticated"
    ON public.orion_candidate_diagnostics
    FOR SELECT
    TO authenticated
    USING (true);

DROP POLICY IF EXISTS "orion_candidate_diagnostics_service_write" ON public.orion_candidate_diagnostics;
CREATE POLICY "orion_candidate_diagnostics_service_write"
    ON public.orion_candidate_diagnostics
    FOR ALL
    TO service_role
    USING (true)
    WITH CHECK (true);

-- Update switch_user_engine_selection default ORION version to orion-1.2.0 while staying backwards compatible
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
    v_next_approved BOOLEAN;
    v_next_shadow BOOLEAN;
    v_next_version TEXT;
    v_next_cfg TEXT;
    v_now TIMESTAMPTZ := timezone('utc'::text, now());
    v_result public.user_engine_preferences%ROWTYPE;
BEGIN
    IF v_caller_role <> 'service_role' AND (auth.uid() IS NULL OR auth.uid() <> p_user_id) THEN
        RAISE EXCEPTION 'Forbidden: cannot modify another user engine selection' USING ERRCODE = '42501';
    END IF;

    IF v_target NOT IN ('ATLAS', 'ORION') THEN
        RAISE EXCEPTION 'Invalid engine_id: %. Must be ATLAS or ORION', v_target USING ERRCODE = '22023';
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

    v_next_approved := CASE
        WHEN v_target = 'ORION' THEN (COALESCE(v_existing.orion_production_approved, FALSE) OR COALESCE(p_explicit_user_approval, FALSE))
        ELSE COALESCE(v_existing.orion_production_approved, FALSE)
    END;

    IF v_target = 'ORION' AND NOT v_next_approved THEN
        RAISE EXCEPTION 'ORION_APPROVAL_REQUIRED: explicit user approval required to activate ORION'
            USING ERRCODE = '42501';
    END IF;

    v_next_rev := CASE WHEN v_found THEN v_existing.selection_revision + 1 ELSE 1 END;
    v_next_shadow := COALESCE(p_orion_shadow_mode_enabled, v_existing.orion_shadow_mode_enabled, TRUE);
    v_next_version := COALESCE(
        NULLIF(BTRIM(p_engine_version), ''),
        CASE WHEN v_target = 'ORION' THEN 'orion-1.2.0' ELSE 'v4-adaptive-persistence' END
    );
    v_next_cfg := COALESCE(
        NULLIF(BTRIM(p_config_version), ''),
        CASE WHEN v_target = 'ORION' THEN 'orion-cfg-1.2.0' ELSE 'atlas-cfg-1.0.0' END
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
        v_next_approved,
        CASE WHEN v_target = 'ORION' THEN COALESCE(v_existing.orion_approved_at, v_now) ELSE v_existing.orion_approved_at END,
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
        live_auto_trading_enabled = FALSE,
        updated_at = EXCLUDED.updated_at
    RETURNING * INTO v_result;

    RETURN v_result;
END;
$$;
