-- =============================================================================
-- FuturePlus Institutional AI Trading & Professional Trade Management Layer
-- Strictly additive & idempotent. Preserves all existing tables, rows, and RLS.
-- Default execution permission mode is ADVISORY ONLY (all auto toggles FALSE).
-- =============================================================================

-- 1. Granular per-trade permissions & institutional intelligence fields on managed_positions
ALTER TABLE IF EXISTS public.managed_positions
    ADD COLUMN IF NOT EXISTS allow_partial_tp BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS allow_sl_adjustment BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS allow_break_even BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS allow_trailing_sl BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS allow_full_exit BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS trade_priority TEXT,
    ADD COLUMN IF NOT EXISTS reversal_state TEXT,
    ADD COLUMN IF NOT EXISTS active_scenario TEXT,
    ADD COLUMN IF NOT EXISTS arbitration_action TEXT,
    ADD COLUMN IF NOT EXISTS arbitration_json JSONB,
    ADD COLUMN IF NOT EXISTS scenario_history_json JSONB NOT NULL DEFAULT '[]'::jsonb;

-- 2. Two-Stage Early Opportunity Alerts (with Chase Protection & Dedupe)
CREATE TABLE IF NOT EXISTS public.early_opportunity_alerts (
    id BIGSERIAL PRIMARY KEY,
    user_id UUID REFERENCES auth.users(id) ON DELETE CASCADE,
    dedupe_key TEXT NOT NULL,
    exchange TEXT NOT NULL,
    symbol TEXT NOT NULL,
    timeframe TEXT NOT NULL,
    side TEXT NOT NULL,
    strategy_mode TEXT NOT NULL, -- EARLY_ENTRY | CONFIRMATION_ENTRY | PULLBACK_ENTRY
    trigger_type TEXT NOT NULL,  -- BREAKOUT | BREAKOUT_RETEST | PULLBACK | MOMENTUM_CONFIRMATION
    stage TEXT NOT NULL,         -- WATCH | EARLY_OPPORTUNITY | CONFIRMED_OPPORTUNITY | REJECTED
    lifecycle_state TEXT NOT NULL DEFAULT 'ACTIVE', -- ACTIVE | UPDATED | WEAKENED | INVALIDATED | EXPIRED
    confidence_score INTEGER NOT NULL DEFAULT 0,
    recalculated_rr DOUBLE PRECISION,
    distance_in_atr DOUBLE PRECISION,
    chase_recommendation TEXT,   -- ENTER | WAIT | EXPIRE
    invalidation_price DOUBLE PRECISION,
    rationale TEXT,
    payload_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (user_id, dedupe_key)
);

CREATE INDEX IF NOT EXISTS idx_early_alerts_user_stage
    ON public.early_opportunity_alerts (user_id, stage, updated_at DESC);

ALTER TABLE public.early_opportunity_alerts ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "early_alerts_owner_select" ON public.early_opportunity_alerts;
CREATE POLICY "early_alerts_owner_select" ON public.early_opportunity_alerts
    FOR SELECT USING (auth.uid() = user_id);

DROP POLICY IF EXISTS "early_alerts_service_all" ON public.early_opportunity_alerts;
CREATE POLICY "early_alerts_service_all" ON public.early_opportunity_alerts
    FOR ALL USING (auth.role() = 'service_role')
    WITH CHECK (auth.role() = 'service_role');

-- 3. Trade Decision Audit & Isolated Unvalidated Trade Memory
-- AI learning records are stored separately and NEVER auto-modify live rules.
CREATE TABLE IF NOT EXISTS public.trade_decision_audit (
    id BIGSERIAL PRIMARY KEY,
    user_id UUID REFERENCES auth.users(id) ON DELETE CASCADE,
    position_key TEXT NOT NULL,
    exchange TEXT NOT NULL,
    symbol TEXT NOT NULL,
    reversal_state TEXT,
    active_scenario TEXT,
    recommended_action TEXT NOT NULL, -- HOLD | MOVE_SL | PARTIAL_EXIT | FULL_EXIT
    final_action TEXT NOT NULL,
    overridden_by_firewall BOOLEAN NOT NULL DEFAULT FALSE,
    evidence_strength_pct INTEGER,
    has_material_conflict BOOLEAN NOT NULL DEFAULT FALSE,
    rationale TEXT,
    evidence_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    memory_status TEXT NOT NULL DEFAULT 'UNVALIDATED_OBSERVATION',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_trade_decision_audit_user_pos
    ON public.trade_decision_audit (user_id, position_key, created_at DESC);

ALTER TABLE public.trade_decision_audit ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "trade_decision_audit_owner_select" ON public.trade_decision_audit;
CREATE POLICY "trade_decision_audit_owner_select" ON public.trade_decision_audit
    FOR SELECT USING (auth.uid() = user_id);

DROP POLICY IF EXISTS "trade_decision_audit_service_all" ON public.trade_decision_audit;
CREATE POLICY "trade_decision_audit_service_all" ON public.trade_decision_audit
    FOR ALL USING (auth.role() = 'service_role')
    WITH CHECK (auth.role() = 'service_role');

-- 4. Institutional System Health Telemetry Snapshots
CREATE TABLE IF NOT EXISTS public.system_health_snapshots (
    id BIGSERIAL PRIMARY KEY,
    overall_status TEXT NOT NULL, -- HEALTHY | DEGRADED | DOWN | UNKNOWN
    degraded_components JSONB NOT NULL DEFAULT '[]'::jsonb,
    components_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

ALTER TABLE public.system_health_snapshots ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "system_health_auth_read" ON public.system_health_snapshots;
CREATE POLICY "system_health_auth_read" ON public.system_health_snapshots
    FOR SELECT USING (auth.role() = 'authenticated' OR auth.role() = 'service_role');

DROP POLICY IF EXISTS "system_health_service_write" ON public.system_health_snapshots;
CREATE POLICY "system_health_service_write" ON public.system_health_snapshots
    FOR ALL USING (auth.role() = 'service_role')
    WITH CHECK (auth.role() = 'service_role');
