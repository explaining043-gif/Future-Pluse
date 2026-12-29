-- FuturePlus Smart Adaptive TP/SL & Progressive Profit Protection Engine
-- Additive columns only; preserves all existing managed_positions data and backward compatibility.

ALTER TABLE public.managed_positions
    ADD COLUMN IF NOT EXISTS peak_favorable_price DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS smart_plan_version INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS last_smart_update_at_ms BIGINT,
    ADD COLUMN IF NOT EXISTS smart_sl_order_id TEXT,
    ADD COLUMN IF NOT EXISTS smart_tp_order_id TEXT,
    ADD COLUMN IF NOT EXISTS lifecycle_stage TEXT,
    ADD COLUMN IF NOT EXISTS smart_tp_source TEXT,
    ADD COLUMN IF NOT EXISTS smart_sl_source TEXT,
    ADD COLUMN IF NOT EXISTS last_ai_evaluated_at_ms BIGINT,
    ADD COLUMN IF NOT EXISTS last_ai_action TEXT,
    ADD COLUMN IF NOT EXISTS last_ai_summary TEXT;

CREATE INDEX IF NOT EXISTS idx_managed_positions_user_status
    ON public.managed_positions (user_id, lifecycle_status, updated_at DESC);

NOTIFY pgrst, 'reload schema';
