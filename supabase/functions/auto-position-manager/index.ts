import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";
import {
    executeGuardedManagementAction,
    evaluatePositionManagementCycle,
    type EvaluationCycleOutput
} from "../_shared/autoPositionManager.ts";
import { BinanceFuturesAdapter } from "../_shared/binanceFuturesAdapter.ts";
import { BybitV5Adapter } from "../_shared/bybitV5Adapter.ts";
import {
    decryptCredentialsPayload,
    type EncryptedSecretEnvelope
} from "../_shared/cryptoSigning.ts";
import type { ExchangeEnvironment, ExchangeId, ExchangePosition } from "../_shared/exchangeTypes.ts";
import {
    createDefaultAutoManagementSettings,
    type AutoManagementSettingsState
} from "../_shared/executionFirewall.ts";
import { getDefaultExternalAiBrainManifest } from "../_shared/externalAiAnalyst/index.ts";
import { computeLivePositionMarketSignals } from "../_shared/livePositionMarketSignals.ts";
import { createFunctionLogger, sanitizeLogMessage } from "../_shared/logger.ts";
import {
    reconcileExchangePositions,
    type TrackedPositionRecord
} from "../_shared/positionTracker.ts";
import { dispatchPendingAutoPositionNotifications } from "../_shared/autoPositionNotifications.ts";
import {
    analyzePositionWithGemini,
    resolveAutoTradeGeminiKey,
    shouldTriggerSmartAiEvaluation
} from "../_shared/smartPositionAnalyst.ts";
import {
    classifyOrderLifecycleState,
    evaluatePreDispatchIdempotency
} from "../_shared/smartAdaptive/orderPlanner.ts";
import {
    buildSystemHealthSnapshot,
    describePermissionMode,
    evaluateGlobalMarketEmergency,
    evaluatePortfolioRisk,
    type GranularTradePermissions
} from "../_shared/institutional/index.ts";

const CORS_HEADERS = {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
    "Access-Control-Allow-Methods": "GET, POST, OPTIONS"
};

function jsonResponse(body: unknown, status: number): Response {
    return new Response(JSON.stringify(body), {
        status,
        headers: { "Content-Type": "application/json", ...CORS_HEADERS }
    });
}

function parseEnvironment(raw: unknown): ExchangeEnvironment {
    const val = String(raw ?? "").trim().toUpperCase();
    if (val === "LIVE") return "LIVE";
    if (val === "DEMO") return "DEMO";
    return "TESTNET";
}

function rowToSettings(userId: string, row: any): AutoManagementSettingsState {
    if (!row) return createDefaultAutoManagementSettings(userId);
    return {
        userId,
        globalEnabled: row.global_enabled === true,
        binanceEnabled: row.binance_enabled === true,
        bybitEnabled: row.bybit_enabled === true,
        emergencyStop: row.emergency_stop === true,
        automationPauseLock: row.automation_pause_lock === true,
        passiveTrackingEnabled: row.passive_tracking_enabled !== false,
        environment: parseEnvironment(row.environment),
        liveTradingAuthorized: row.live_trading_authorized === true,
        testnetValidationPassed: row.testnet_validation_passed === true,
        tp1Pct: Number(row.tp1_pct ?? 30),
        tp2Pct: Number(row.tp2_pct ?? 30),
        tp3Pct: Number(row.tp3_pct ?? 20),
        runnerPct: Number(row.runner_pct ?? 20),
        breakEvenTriggerR: Number(row.break_even_trigger_r ?? 1.0),
        trailingMode: row.trailing_mode === "ATR" || row.trailing_mode === "SWING" ? row.trailing_mode : "HYBRID",
        maxDataStalenessMs: Number(row.max_data_staleness_ms ?? 180_000)
    };
}

function rowToTracked(row: any): TrackedPositionRecord {
    return {
        userId: String(row.user_id),
        positionKey: String(row.position_key),
        exchange: row.exchange === "BINANCE" ? "BINANCE" : "BYBIT",
        environment: parseEnvironment(row.environment),
        symbol: String(row.symbol),
        side: row.side === "SHORT" ? "SHORT" : "LONG",
        positionIdx: Number(row.position_idx ?? 0),
        positionMode: row.position_mode === "HEDGE" ? "HEDGE" : "ONE_WAY",
        autoManageEnabled: row.auto_manage_enabled === true,
        lifecycleStatus: row.lifecycle_status ?? "DETECTED",
        syncStatus: row.sync_status ?? "VERIFIED",
        originalAuthorizedQty: Number(row.original_authorized_qty ?? 0),
        confirmedRemainingQty: Number(row.confirmed_remaining_qty ?? 0),
        executedPartialQty: Number(row.executed_partial_qty ?? 0),
        entryPrice: Number(row.entry_price ?? 0),
        markPrice: Number(row.mark_price ?? 0),
        leverage: Number(row.leverage ?? 1),
        unrealizedPnlUsd: Number(row.unrealized_pnl_usd ?? 0),
        realizedPnlUsd: Number(row.realized_pnl_usd ?? 0),
        exchangeStopLoss: row.exchange_stop_loss !== null ? Number(row.exchange_stop_loss) : null,
        exchangeTakeProfit: row.exchange_take_profit !== null ? Number(row.exchange_take_profit) : null,
        liquidationPrice: row.liquidation_price !== null ? Number(row.liquidation_price) : null,
        tp1Completed: row.tp1_completed === true,
        tp2Completed: row.tp2_completed === true,
        tp3Completed: row.tp3_completed === true,
        tp1ExecutedQty: Number(row.tp1_executed_qty ?? 0),
        tp2ExecutedQty: Number(row.tp2_executed_qty ?? 0),
        tp3ExecutedQty: Number(row.tp3_executed_qty ?? 0),
        breakEvenActivated: row.break_even_activated === true,
        netBreakEvenPrice: row.net_break_even_price !== null ? Number(row.net_break_even_price) : null,
        trailingStopPrice: row.trailing_stop_price !== null ? Number(row.trailing_stop_price) : null,
        peakFavorablePrice: row.peak_favorable_price !== undefined && row.peak_favorable_price !== null
            ? Number(row.peak_favorable_price)
            : null,
        smartPlanVersion: Number(row.smart_plan_version ?? 0) || 0,
        lastSmartUpdateAtMs: row.last_smart_update_at_ms !== undefined && row.last_smart_update_at_ms !== null
            ? Number(row.last_smart_update_at_ms)
            : null,
        smartSlOrderId: row.smart_sl_order_id ? String(row.smart_sl_order_id) : null,
        smartTpOrderId: row.smart_tp_order_id ? String(row.smart_tp_order_id) : null,
        lifecycleStage: row.lifecycle_stage ? String(row.lifecycle_stage) as TrackedPositionRecord["lifecycleStage"] : "STAGE_A_INITIAL",
        smartTpSource: row.smart_tp_source ? String(row.smart_tp_source) : null,
        smartSlSource: row.smart_sl_source ? String(row.smart_sl_source) : null,
        smartState: row.smart_state ? String(row.smart_state) : "POSITION_DETECTED",
        maxAchievedRoiPct: row.max_achieved_roi_pct !== undefined && row.max_achieved_roi_pct !== null ? Number(row.max_achieved_roi_pct) : 0,
        maxAchievedNetPnlUsd: row.max_achieved_net_pnl_usd !== undefined && row.max_achieved_net_pnl_usd !== null ? Number(row.max_achieved_net_pnl_usd) : 0,
        peakTrendStrength: row.peak_trend_strength !== undefined && row.peak_trend_strength !== null ? Number(row.peak_trend_strength) : null,
        currentRoiPct: row.current_roi_pct !== undefined && row.current_roi_pct !== null ? Number(row.current_roi_pct) : 0,
        givebackRoiPct: row.giveback_roi_pct !== undefined && row.giveback_roi_pct !== null ? Number(row.giveback_roi_pct) : 0,
        givebackUsd: row.giveback_usd !== undefined && row.giveback_usd !== null ? Number(row.giveback_usd) : 0,
        profitProtectionScore: row.profit_protection_score !== undefined && row.profit_protection_score !== null ? Number(row.profit_protection_score) : null,
        dataConfidenceScore: row.data_confidence_score !== undefined && row.data_confidence_score !== null ? Number(row.data_confidence_score) : null,
        slConfirmed: row.sl_confirmed === true || (row.exchange_stop_loss !== null && Number(row.exchange_stop_loss) > 0),
        tpConfirmed: row.tp_confirmed === true || (row.exchange_take_profit !== null && Number(row.exchange_take_profit) > 0),
        profitLockActive: row.profit_lock_active === true,
        protectionFailureReason: row.protection_failure_reason ? String(row.protection_failure_reason) : null,
        lastVerifiedSlAtMs: row.last_verified_sl_at_ms !== undefined && row.last_verified_sl_at_ms !== null ? Number(row.last_verified_sl_at_ms) : null,
        lastVerifiedTpAtMs: row.last_verified_tp_at_ms !== undefined && row.last_verified_tp_at_ms !== null ? Number(row.last_verified_tp_at_ms) : null,
        bookedRoiCheckpoints: Array.isArray(row.booked_roi_checkpoints_json) ? row.booked_roi_checkpoints_json.map(Number).filter(Number.isFinite) : [],
        smartStateHistory: Array.isArray(row.smart_state_history_json) ? row.smart_state_history_json : [],
        permissions: row.allow_partial_tp !== undefined ? {
            allowPartialTp: row.allow_partial_tp === true,
            allowSlAdjustment: row.allow_sl_adjustment === true,
            allowBreakEven: row.allow_break_even === true,
            allowTrailingSl: row.allow_trailing_sl === true,
            allowFullExit: row.allow_full_exit === true
        } : undefined,
        tradePriority: row.trade_priority ? String(row.trade_priority) as TrackedPositionRecord["tradePriority"] : null,
        reversalState: row.reversal_state ? String(row.reversal_state) as TrackedPositionRecord["reversalState"] : null,
        activeScenario: row.active_scenario ? String(row.active_scenario) as TrackedPositionRecord["activeScenario"] : null,
        scenarioHistory: Array.isArray(row.scenario_history_json) ? row.scenario_history_json : [],
        exchangeUpdatedAtMs: Number(row.exchange_updated_at_ms ?? 0),
        lastReconciledAtMs: Number(row.last_reconciled_at_ms ?? 0),
        openedAtMs: Number(row.opened_at_ms ?? 0),
        closedAtMs: row.closed_at_ms !== null ? Number(row.closed_at_ms) : null
    };
}

function trackedToRow(rec: TrackedPositionRecord) {
    return {
        user_id: rec.userId,
        position_key: rec.positionKey,
        exchange: rec.exchange,
        environment: rec.environment,
        symbol: rec.symbol,
        side: rec.side,
        position_idx: rec.positionIdx,
        position_mode: rec.positionMode,
        auto_manage_enabled: rec.autoManageEnabled,
        lifecycle_status: rec.lifecycleStatus,
        sync_status: rec.syncStatus,
        original_authorized_qty: rec.originalAuthorizedQty,
        confirmed_remaining_qty: rec.confirmedRemainingQty,
        executed_partial_qty: rec.executedPartialQty,
        entry_price: Math.max(1e-8, Number.isFinite(rec.entryPrice) && rec.entryPrice > 0 ? rec.entryPrice : (rec.markPrice > 0 ? rec.markPrice : 1e-8)),
        mark_price: Math.max(1e-8, Number.isFinite(rec.markPrice) && rec.markPrice > 0 ? rec.markPrice : (rec.entryPrice > 0 ? rec.entryPrice : 1e-8)),
        leverage: rec.leverage,
        unrealized_pnl_usd: rec.unrealizedPnlUsd,
        realized_pnl_usd: rec.realizedPnlUsd,
        exchange_stop_loss: rec.exchangeStopLoss,
        exchange_take_profit: rec.exchangeTakeProfit,
        liquidation_price: rec.liquidationPrice,
        tp1_completed: rec.tp1Completed,
        tp2_completed: rec.tp2Completed,
        tp3_completed: rec.tp3Completed,
        tp1_executed_qty: rec.tp1ExecutedQty,
        tp2_executed_qty: rec.tp2ExecutedQty,
        tp3_executed_qty: rec.tp3ExecutedQty,
        break_even_activated: rec.breakEvenActivated,
        net_break_even_price: rec.netBreakEvenPrice,
        trailing_stop_price: rec.trailingStopPrice,
        exchange_updated_at_ms: rec.exchangeUpdatedAtMs,
        last_reconciled_at_ms: rec.lastReconciledAtMs,
        opened_at_ms: rec.openedAtMs,
        closed_at_ms: rec.closedAtMs,
        updated_at: new Date().toISOString()
    };
}

async function safeUpdateManagedPositionPlan(
    admin: any,
    userId: string,
    positionKey: string,
    baseFields: Record<string, unknown>,
    extendedPlanFields: Record<string, unknown>,
    smartPlanFields: Record<string, unknown> = {},
    smartV2Fields: Record<string, unknown> = {}
): Promise<void> {
    const isMissingColumnErr = (e: any): boolean => {
        if (!e) return false;
        const msg = String(e.message ?? "");
        const code = String(e.code ?? "");
        return code === "42703" || code === "PGRST204" || msg.includes("column") || msg.includes("schema cache");
    };

    // 1. Try full write including 20261231000003 Smart Adaptive v2 columns
    const { error } = await admin
        .from("managed_positions")
        .update({ ...baseFields, ...extendedPlanFields, ...smartPlanFields, ...smartV2Fields })
        .eq("user_id", userId)
        .eq("position_key", positionKey);
    if (!error) return;
    if (!isMissingColumnErr(error)) return;

    // 2. Fallback to 20261231000002 Smart Adaptive v1 columns
    const { error: err2 } = await admin
        .from("managed_positions")
        .update({ ...baseFields, ...extendedPlanFields, ...smartPlanFields })
        .eq("user_id", userId)
        .eq("position_key", positionKey);
    if (!err2) return;
    if (!isMissingColumnErr(err2)) return;

    // 3. Fallback to 20261231000001 columns
    const { error: err3 } = await admin
        .from("managed_positions")
        .update({ ...baseFields, ...extendedPlanFields })
        .eq("user_id", userId)
        .eq("position_key", positionKey);
    if (!err3) return;
    if (!isMissingColumnErr(err3)) return;

    // 4. Fallback to base schema
    await admin
        .from("managed_positions")
        .update(baseFields)
        .eq("user_id", userId)
        .eq("position_key", positionKey);
}

async function resolveCallerUser(
    req: Request,
    supabaseUrl: string,
    anonKey: string
): Promise<string | null> {
    const authHeader = req.headers.get("authorization") ?? req.headers.get("Authorization") ?? "";
    const token = authHeader.replace(/^\s*Bearer\s+/i, "").trim();
    if (!token) return null;
    const authClient = createClient(supabaseUrl, anonKey, {
        global: { headers: { Authorization: `Bearer ${token}` } },
        auth: { persistSession: false }
    });
    const { data, error } = await authClient.auth.getUser(token);
    if (error || !data?.user?.id) return null;
    return data.user.id;
}

function buildGateDiagnosticMessage(
    settings: AutoManagementSettingsState,
    rec: TrackedPositionRecord
): string | null {
    if (settings.emergencyStop) return "Emergency Stop active — automated orders paused.";
    if (settings.automationPauseLock) return "Automation pause lock active.";
    if (!settings.globalEnabled) return "Turn ON Global Auto Management switch above to place SL/TP.";
    if (rec.exchange === "BINANCE" && !settings.binanceEnabled) {
        return "Turn ON Binance Master switch above to place SL/TP.";
    }
    if (rec.exchange === "BYBIT" && !settings.bybitEnabled) {
        return "Turn ON Bybit Master switch above to place SL/TP.";
    }
    if (!rec.autoManageEnabled) return "Switch ON to auto-manage SL & trend TP.";
    return null;
}

async function reconcileForUser(params: {
    admin: any;
    userId: string;
    masterKey: string;
    nowMs: number;
    allowExecution: boolean;
    targetPositionKey?: string;
}) {
    const { admin, userId, masterKey, nowMs, allowExecution, targetPositionKey } = params;
    const { data: settingsRow } = await admin
        .from("auto_management_settings")
        .select("*")
        .eq("user_id", userId)
        .maybeSingle();
    const settings = rowToSettings(userId, settingsRow);

    const { data: credRows } = await admin
        .from("exchange_credentials")
        .select("*")
        .eq("user_id", userId)
        .eq("environment", settings.environment);

    const { data: posRows } = await admin
        .from("managed_positions")
        .select("*")
        .eq("user_id", userId);
    const existingRecords = (posRows ?? []).map(rowToTracked);

    const { data: evRows } = await admin
        .from("position_management_events")
        .select("dedup_key")
        .eq("user_id", userId)
        .order("occurred_at_ms", { ascending: false })
        .limit(300);
    const dedupKeys = new Set<string>((evRows ?? []).map((e: any) => String(e.dedup_key)));

    const { data: idemRows } = await admin
        .from("execution_idempotency")
        .select("idempotency_key, position_key, action_type, status, exchange_order_id, updated_at")
        .eq("user_id", userId)
        .in("status", ["VERIFIED_FILLED", "VERIFIED_PARTIAL", "SUBMITTED", "CLAIMED"]);
    const executedKeys = new Set<string>((idemRows ?? []).map((i: any) => String(i.idempotency_key)));
    const pendingIdemRows = (idemRows ?? []).filter((i: any) => i.status === "CLAIMED" || i.status === "SUBMITTED");

    let syncedExchanges = 0;
    let totalDetected = 0;
    let totalClosed = 0;
    let totalExecuted = 0;
    const executedActionsSummary: string[] = [];
    const errors: string[] = [];

    for (const cred of (credRows ?? [])) {
        const exchange = cred.exchange as ExchangeId;
        const environment = cred.environment as ExchangeEnvironment;
        if (!masterKey || masterKey.length < 32) {
            errors.push(`EXCHANGE_CREDENTIALS_MASTER_KEY missing; cannot decrypt ${exchange} credentials`);
            continue;
        }
        let decrypted: { apiKey: string; apiSecret: string };
        try {
            const raw = await decryptCredentialsPayload(cred.encrypted_payload as EncryptedSecretEnvelope, masterKey);
            decrypted = JSON.parse(raw);
        } catch {
            errors.push(`Failed to decrypt ${exchange} (${environment}) credentials`);
            continue;
        }

        const adapter = exchange === "BINANCE"
            ? new BinanceFuturesAdapter({ exchange, environment, apiKey: decrypted.apiKey, apiSecret: decrypted.apiSecret })
            : new BybitV5Adapter({ exchange, environment, apiKey: decrypted.apiKey, apiSecret: decrypted.apiSecret });

        let livePositions: ExchangePosition[] = [];
        let reachable = true;
        try {
            livePositions = await adapter.fetchOpenPositions();
            syncedExchanges++;
            await admin
                .from("exchange_credentials")
                .update({ connection_status: "CONNECTED", last_verified_at: new Date(nowMs).toISOString(), last_error: null })
                .eq("id", cred.id);
        } catch (err: unknown) {
            reachable = false;
            const msg = sanitizeLogMessage(err);
            errors.push(`${exchange}: ${msg}`);
            await admin
                .from("exchange_credentials")
                .update({ connection_status: "DISCONNECTED", last_error: msg.slice(0, 200) })
                .eq("id", cred.id);
        }

        // Best-effort Bybit closed-pnl lookup so STOP_LOSS_HIT is confirmed rather than purely heuristic
        const closedReasonByKey = (reachable && exchange === "BYBIT")
            ? await (adapter as BybitV5Adapter).fetchClosedPnlReasons().catch(() => new Map<string, "STOP_LOSS_HIT" | "CLOSED">())
            : undefined;

        const recon = reconcileExchangePositions({
            userId,
            exchange,
            environment,
            existingRecords,
            livePositions,
            existingDedupKeys: dedupKeys,
            nowMs,
            exchangeReachable: reachable,
            closedReasonByKey
        });
        totalDetected += recon.newlyDetectedCount;
        totalClosed += recon.closedCount;

        for (const rec of recon.updatedRecords) {
            const { error: posUpsertErr } = await admin
                .from("managed_positions")
                .upsert(trackedToRow(rec), { onConflict: "user_id,position_key" });
            if (posUpsertErr) {
                errors.push(`DB save failed (${rec.symbol}): ${sanitizeLogMessage(posUpsertErr.message)}`);
            }
        }
        for (const ev of recon.emittedEvents) {
            const { error: evUpsertErr } = await admin.from("position_management_events").upsert({
                user_id: ev.userId,
                position_key: ev.positionKey,
                dedup_key: ev.dedupKey,
                event_type: ev.eventType,
                severity: ev.severity,
                exchange: ev.exchange,
                symbol: ev.symbol,
                title: ev.title,
                body: ev.body,
                payload: ev.payload,
                occurred_at_ms: ev.occurredAtMs
            }, { onConflict: "user_id,dedup_key" });
            if (evUpsertErr) {
                errors.push(`Event log failed (${ev.symbol}): ${sanitizeLogMessage(evUpsertErr.message)}`);
            }
        }

        if (!reachable) continue;

        // Cloud worker restart recovery: reconcile stale CLAIMED/SUBMITTED idempotency rows
        const existingByKeyMap = new Map(existingRecords.map((r) => [r.positionKey, r]));
        for (const pending of pendingIdemRows) {
            const pKey = String(pending.position_key ?? "");
            const recMatch = existingByKeyMap.get(pKey);
            if (!recMatch || recMatch.exchange !== exchange || recMatch.environment !== environment) continue;
            try {
                const statusRes = await adapter.getOrderStatus(recMatch.symbol, String(pending.idempotency_key));
                if (statusRes.status === "FILLED") {
                    await admin.from("execution_idempotency").update({
                        status: "VERIFIED_FILLED",
                        exchange_order_id: statusRes.orderId,
                        updated_at: new Date(nowMs).toISOString()
                    }).eq("user_id", userId).eq("idempotency_key", String(pending.idempotency_key));
                } else if (statusRes.status === "PARTIALLY_FILLED") {
                    await admin.from("execution_idempotency").update({
                        status: "VERIFIED_PARTIAL",
                        exchange_order_id: statusRes.orderId,
                        updated_at: new Date(nowMs).toISOString()
                    }).eq("user_id", userId).eq("idempotency_key", String(pending.idempotency_key));
                } else if (statusRes.status === "CANCELLED" || statusRes.status === "REJECTED") {
                    await admin.from("execution_idempotency").update({
                        status: "FAILED",
                        updated_at: new Date(nowMs).toISOString()
                    }).eq("user_id", userId).eq("idempotency_key", String(pending.idempotency_key));
                    executedKeys.delete(String(pending.idempotency_key));
                }
            } catch {
                // Keep lock/idempotency record conservatively until confirmed
            }
        }

        // Cleanup obsolete SL/TP orders strictly for positions newly reconciled as CLOSED
        for (const rec of recon.updatedRecords) {
            const prev = existingByKeyMap.get(rec.positionKey);
            if (prev && prev.lifecycleStatus !== "CLOSED" && rec.lifecycleStatus === "CLOSED") {
                try {
                    if (exchange === "BINANCE") {
                        await (adapter as BinanceFuturesAdapter).cancelObsoletePositionOrders(
                            rec.symbol,
                            rec.side,
                            rec.positionMode
                        );
                    } else {
                        await (adapter as BybitV5Adapter).cancelObsoletePositionOrders(
                            rec.symbol,
                            rec.side,
                            rec.positionIdx
                        );
                    }
                } catch {
                    // Best-effort cleanup after confirmed flat reconciliation
                }
            }
        }

        const geminiKeyInfo = resolveAutoTradeGeminiKey((k) => Deno.env.get(k));
        const posMetaByKey = new Map<string, { lastAiAt: number | null; lastStage: string | null; lastAiAction: string | null; lastAiSummary: string | null }>();
        for (const rawRow of (posRows ?? [])) {
            posMetaByKey.set(String(rawRow.position_key), {
                lastAiAt: rawRow.last_ai_evaluated_at_ms !== undefined && rawRow.last_ai_evaluated_at_ms !== null
                    ? Number(rawRow.last_ai_evaluated_at_ms)
                    : null,
                lastStage: rawRow.lifecycle_stage ? String(rawRow.lifecycle_stage) : null,
                lastAiAction: rawRow.last_ai_action ? String(rawRow.last_ai_action) : null,
                lastAiSummary: rawRow.last_ai_summary ? String(rawRow.last_ai_summary) : null
            });
        }

        const liveByKey = new Map(livePositions.map((p) => [`${p.exchange}:${p.environment}:${p.symbol}:${p.side}:${p.positionIdx}`, p]));
        const exchangeCanExecute =
            allowExecution &&
            !settings.emergencyStop &&
            !settings.automationPauseLock &&
            settings.globalEnabled &&
            (exchange === "BINANCE" ? settings.binanceEnabled : settings.bybitEnabled);

        for (const rec of recon.updatedRecords) {
            if (rec.lifecycleStatus === "CLOSED" || rec.confirmedRemainingQty <= 0) continue;
            if (targetPositionKey && rec.positionKey !== targetPositionKey) continue;
            const livePos = liveByKey.get(rec.positionKey);
            if (!livePos) continue;

            let rules;
            let liveBundle;
            try {
                const [fetchedRules, computedSignals] = await Promise.all([
                    adapter.fetchSymbolRules(rec.symbol),
                    computeLivePositionMarketSignals({
                        symbol: livePos.symbol,
                        side: livePos.side,
                        exchange,
                        entryPrice: livePos.entryPrice,
                        markPrice: livePos.markPrice,
                        currentStopLoss: livePos.stopLoss,
                        currentTakeProfit: livePos.takeProfit,
                        leverage: livePos.leverage,
                        nowMs
                    })
                ]);
                rules = fetchedRules;
                liveBundle = computedSignals;
            } catch (sigErr: unknown) {
                errors.push(`${rec.symbol} signals: ${sanitizeLogMessage(sigErr)}`);
                continue;
            }

            try {
                // First deterministic evaluation (computes stage, Smart SL/TP, R-multiple)
                let evaluation: EvaluationCycleOutput = evaluatePositionManagementCycle({
                    record: rec,
                    livePosition: livePos,
                    settings,
                    rules,
                    signals: liveBundle.signals,
                    nowMs
                });

                // Optional event-triggered Gemini Smart Position Analyst (advisory only; never blocks deterministic protection)
                let aiEvaluatedAtMs: number | null = null;
                let aiActionLabel: string | null = null;
                let aiSummaryLabel: string | null = null;
                const prevMeta = posMetaByKey.get(rec.positionKey);
                if (
                    exchangeCanExecute &&
                    rec.autoManageEnabled &&
                    liveBundle.isDataReliable &&
                    geminiKeyInfo.source !== "NONE" &&
                    shouldTriggerSmartAiEvaluation({
                        lastEvaluatedAtMs: prevMeta?.lastAiAt ?? null,
                        lastStage: prevMeta?.lastStage ?? null,
                        currentStage: evaluation.lifecycleStage,
                        reversalRiskScore: liveBundle.signals.reversalRiskScore,
                        exhaustionProbabilityPct: liveBundle.exhaustionProbabilityPct,
                        nowMs
                    })
                ) {
                    const aiRes = await analyzePositionWithGemini({
                        apiKey: geminiKeyInfo.apiKey,
                        input: {
                            positionKey: rec.positionKey,
                            exchange,
                            symbol: livePos.symbol,
                            side: livePos.side,
                            entryPrice: livePos.entryPrice,
                            markPrice: livePos.markPrice,
                            currentStopLoss: livePos.stopLoss,
                            currentTakeProfit: livePos.takeProfit,
                            confirmedRemainingQty: livePos.quantity,
                            leverage: livePos.leverage,
                            unrealizedPnlUsd: livePos.unrealizedPnlUsd,
                            currentRMultiple: evaluation.currentRMultiple,
                            trendBias: evaluation.plan.trendBias,
                            trendStrengthScore: liveBundle.signals.trendStrengthScore,
                            reversalRiskScore: liveBundle.signals.reversalRiskScore,
                            exhaustionProbabilityPct: liveBundle.exhaustionProbabilityPct,
                            remainingMoveScore: liveBundle.remainingMoveScore,
                            adx14: liveBundle.adx14,
                            atr14: liveBundle.signals.atr14,
                            momentumSlope: liveBundle.momentumSlope,
                            rvol: liveBundle.volumeIntelligence.rvol,
                            buyingPressurePct: liveBundle.volumeIntelligence.buyingPressurePct,
                            tp1Completed: rec.tp1Completed,
                            breakEvenActivated: rec.breakEvenActivated,
                            lifecycleStage: evaluation.lifecycleStage,
                            suggestedSl: evaluation.plan.slTarget,
                            suggestedTp: evaluation.plan.exchangeTpTarget,
                            nearestSupport: liveBundle.supportResistance.nearestSupport,
                            nearestResistance: liveBundle.supportResistance.nearestResistance,
                            fibExt1618: liveBundle.fibonacciLevels.ext1618,
                            nowMs
                        }
                    });
                    aiEvaluatedAtMs = aiRes.evaluatedAtMs;
                    if (aiRes.advisory) {
                        aiActionLabel = aiRes.advisory.decision;
                        aiSummaryLabel = aiRes.advisory.rationale;
                        liveBundle.signals.smartAiAdvisory = aiRes.advisory;
                        // Re-evaluate deterministically with advisory attached (Firewall still gates everything!)
                        evaluation = evaluatePositionManagementCycle({
                            record: rec,
                            livePosition: livePos,
                            settings,
                            rules,
                            signals: liveBundle.signals,
                            nowMs
                        });
                    }
                }

                const trendSummary = `${liveBundle.trendBias} • 15m ${liveBundle.fifteenMinBias} • 1h ${liveBundle.oneHourBias} • ADX ${liveBundle.adx14} • RevRisk ${liveBundle.signals.reversalRiskScore}% • Exh ${liveBundle.exhaustionProbabilityPct}%`;
                const gateMessage = buildGateDiagnosticMessage(settings, rec);

                await safeUpdateManagedPositionPlan(
                    admin,
                    userId,
                    rec.positionKey,
                    {
                        net_break_even_price: evaluation.netBreakEvenPrice,
                        last_ai_status: aiActionLabel ? `GEMINI_${aiActionLabel}` : getDefaultExternalAiBrainManifest().importStatus,
                        ...(gateMessage ? { last_execution_status: "WAITING", last_execution_message: gateMessage } : {}),
                        updated_at: new Date(nowMs).toISOString()
                    },
                    {
                        suggested_sl: evaluation.plan.slTarget,
                        suggested_tp1: evaluation.plan.tp1Target,
                        suggested_tp2: evaluation.plan.tp2Target,
                        suggested_tp3: evaluation.plan.tp3Target,
                        trend_bias: evaluation.plan.trendBias,
                        trend_strength: evaluation.plan.trendStrength,
                        reversal_risk: evaluation.plan.reversalRisk,
                        trend_summary: trendSummary
                    },
                    {
                        peak_favorable_price: evaluation.plan.peakFavorablePrice,
                        lifecycle_stage: evaluation.lifecycleStage,
                        smart_tp_source: evaluation.plan.smartTpSource,
                        smart_sl_source: evaluation.plan.smartSlSource,
                        ...(aiEvaluatedAtMs !== null ? { last_ai_evaluated_at_ms: aiEvaluatedAtMs } : {}),
                        ...(aiActionLabel !== null ? { last_ai_action: aiActionLabel } : {}),
                        ...(aiSummaryLabel !== null ? { last_ai_summary: aiSummaryLabel } : {})
                    },
                    {
                        smart_state: evaluation.smartState ?? "NORMAL_MANAGEMENT",
                        current_roi_pct: evaluation.smartDecision?.roi.currentRoiPct ?? evaluation.netRoePct,
                        max_achieved_roi_pct: evaluation.smartDecision?.giveback.maxAchievedRoiPct ?? Math.max(0, evaluation.netRoePct),
                        max_achieved_net_pnl_usd: evaluation.smartDecision?.giveback.maxAchievedNetPnlUsd ?? 0,
                        peak_trend_strength: evaluation.smartDecision?.giveback.peakTrendStrength ?? evaluation.plan.trendStrength,
                        giveback_roi_pct: evaluation.smartDecision?.giveback.givebackRoiPct ?? 0,
                        giveback_usd: evaluation.smartDecision?.giveback.givebackUsd ?? 0,
                        profit_protection_score: evaluation.scores?.profitProtectionScore ?? null,
                        data_confidence_score: evaluation.scores?.dataConfidenceScore ?? null,
                        sl_confirmed: livePos.stopLoss !== null && livePos.stopLoss > 0,
                        tp_confirmed: livePos.takeProfit !== null && livePos.takeProfit > 0,
                        profit_lock_active: evaluation.smartDecision?.slDecision.profitLockActive ?? false,
                        protection_failure_reason: evaluation.protectionFailureReason ?? null,
                        smart_state_history_json: evaluation.smartDecision?.stateHistory ?? []
                    }
                );

                if (!exchangeCanExecute || !rec.autoManageEnabled || rec.lifecycleStatus !== "ACTIVE" || rec.syncStatus !== "VERIFIED") {
                    continue;
                }

                const ownerId = `worker_${nowMs}_${Math.random().toString(36).slice(2, 8)}`;
                const lockKey = `pos_${userId}_${rec.positionKey}`;
                const { data: lockAcquired, error: lockClaimErr } = await admin.rpc("claim_position_execution_lock", {
                    p_lock_key: lockKey,
                    p_user_id: userId,
                    p_position_key: rec.positionKey,
                    p_owner_id: ownerId,
                    p_ttl_seconds: 60
                });
                if (lockClaimErr) {
                    errors.push(`${rec.symbol} lock: ${sanitizeLogMessage(lockClaimErr.message ?? lockClaimErr)}`);
                    continue;
                }
                if (!lockAcquired) continue;

                try {
                    let workingRecord = rec;
                    let workingLivePos = { ...livePos };
                    let currentEval = evaluation;
                    const ranActionKinds = new Set<string>();

                    // Up to 4 guarded sequential passes per cycle so:
                    // - SET_INITIAL_SL -> UPDATE_TP
                    // - PARTIAL_TP1 (confirmed filled!) -> MOVE_BREAK_EVEN -> UPDATE_TP for remaining qty
                    // - MOVE_BREAK_EVEN / UPDATE_TRAILING_SL -> UPDATE_TP when Smart TP shifts
                    // - REDUCE_POSITION -> UPDATE_TRAILING_SL / UPDATE_TP
                    for (let pass = 0; pass < 4; pass++) {
                        if (!currentEval.proposedAction) break;
                        const action = currentEval.proposedAction;
                        if (ranActionKinds.has(action.actionKind)) break;
                        ranActionKinds.add(action.actionKind);

                        // Pre-POST idempotency gate: check prior row before dispatching!
                        const { data: existingIdem } = await admin
                            .from("execution_idempotency")
                            .select("idempotency_key,status,exchange_order_id,attempt_count,last_error")
                            .eq("user_id", userId)
                            .eq("idempotency_key", action.idempotencyKey)
                            .maybeSingle();
                        const preDispatch = evaluatePreDispatchIdempotency(existingIdem ? {
                            idempotencyKey: String(existingIdem.idempotency_key),
                            status: String(existingIdem.status ?? ""),
                            orderId: existingIdem.exchange_order_id ? String(existingIdem.exchange_order_id) : null,
                            attemptCount: Number(existingIdem.attempt_count ?? 1),
                            lastError: existingIdem.last_error ? String(existingIdem.last_error) : null
                        } : null);
                        if (preDispatch.action !== "DISPATCH") {
                            executedKeys.add(action.idempotencyKey);
                            errors.push(`${rec.symbol} idem ${action.actionKind}: ${preDispatch.reason}`);
                            break;
                        }

                        // Step 1: Write CLAIMED BEFORE touching the exchange API!
                        await admin.from("execution_idempotency").upsert({
                            user_id: userId,
                            idempotency_key: action.idempotencyKey,
                            position_key: rec.positionKey,
                            action_type: action.actionKind,
                            status: "CLAIMED",
                            exchange_order_id: null,
                            updated_at: new Date(nowMs).toISOString()
                        }, { onConflict: "user_id,idempotency_key" });

                        let dispatchedStatus: "CONFIRMED" | "FAILED" | "UNKNOWN" = "FAILED";
                        let dispatchedOrderId: string | null = null;
                        let dispatchedError: string | null = null;

                        const markSubmitted = async () => {
                            await admin.from("execution_idempotency").update({
                                status: "SUBMITTED",
                                updated_at: new Date(Date.now()).toISOString()
                            }).eq("user_id", userId).eq("idempotency_key", action.idempotencyKey);
                        };

                        const execRes = await executeGuardedManagementAction({
                            actorUserId: userId,
                            credentialOwnerUserId: String(cred.user_id),
                            settings,
                            record: workingRecord,
                            livePosition: workingLivePos,
                            rules,
                            action,
                            alreadyExecutedKeys: executedKeys,
                            marketDataTimestampMs: liveBundle.signals.marketDataTimestampMs,
                            hasExecutionLock: true,
                            isDataReliable: liveBundle.isDataReliable,
                            nowMs,
                            executeClose: async (adjustedQty, idempotencyKey) => {
                                await markSubmitted();
                                const r = await adapter.executeReduceOnlyClose({
                                    symbol: workingLivePos.symbol,
                                    positionSide: workingLivePos.side,
                                    positionIdx: workingLivePos.positionIdx,
                                    positionMode: workingLivePos.positionMode,
                                    quantity: adjustedQty,
                                    confirmedRemainingQty: workingLivePos.quantity,
                                    referencePrice: workingLivePos.markPrice,
                                    orderType: "MARKET",
                                    idempotencyKey,
                                    rules
                                });
                                dispatchedStatus = classifyOrderLifecycleState(r);
                                dispatchedOrderId = r.orderId;
                                dispatchedError = r.error;
                                return r;
                            },
                            executeStopLossUpdate: async (stopLoss, idempotencyKey) => {
                                await markSubmitted();
                                const r = await adapter.updateStopLoss({
                                    symbol: workingLivePos.symbol,
                                    positionSide: workingLivePos.side,
                                    positionIdx: workingLivePos.positionIdx,
                                    positionMode: workingLivePos.positionMode,
                                    newStopLoss: stopLoss,
                                    currentStopLoss: workingLivePos.stopLoss,
                                    confirmedRemainingQty: workingLivePos.quantity,
                                    rules,
                                    idempotencyKey
                                });
                                dispatchedStatus = r.success && r.appliedStopLoss !== null ? "CONFIRMED" : "FAILED";
                                dispatchedOrderId = r.orderId;
                                dispatchedError = r.error;
                                return r;
                            },
                            executeTakeProfitUpdate: async (takeProfit, idempotencyKey) => {
                                await markSubmitted();
                                const r = await adapter.updateTakeProfit({
                                    symbol: workingLivePos.symbol,
                                    positionSide: workingLivePos.side,
                                    positionIdx: workingLivePos.positionIdx,
                                    positionMode: workingLivePos.positionMode,
                                    newTakeProfit: takeProfit,
                                    currentTakeProfit: workingLivePos.takeProfit,
                                    confirmedRemainingQty: workingLivePos.quantity,
                                    rules,
                                    idempotencyKey
                                });
                                dispatchedStatus = r.success && r.appliedTakeProfit !== null ? "CONFIRMED" : "FAILED";
                                dispatchedOrderId = r.orderId;
                                dispatchedError = r.error;
                                return r;
                            }
                        });

                        // Step 2: Finalize idempotency row with confirmed outcome (or UNKNOWN for restart reconciliation)
                        await admin.from("execution_idempotency").update({
                            status: execRes.executed ? "VERIFIED_FILLED" : (!execRes.allowed ? "FAILED" : dispatchedStatus),
                            exchange_order_id: execRes.orderId ?? dispatchedOrderId,
                            updated_at: new Date(Date.now()).toISOString()
                        }).eq("user_id", userId).eq("idempotency_key", action.idempotencyKey);

                        await admin.from("management_audit_logs").insert({
                            user_id: userId,
                            position_key: rec.positionKey,
                            exchange: rec.exchange,
                            environment: rec.environment,
                            symbol: rec.symbol,
                            side: rec.side,
                            action_type: action.actionKind,
                            outcome: !execRes.allowed ? "VETOED" : execRes.executed ? "CONFIRMED" : "FAILED",
                            reason: execRes.message,
                            idempotency_key: action.idempotencyKey,
                            exchange_order_id: execRes.orderId,
                            requested_qty: action.requestedQty ?? null,
                            filled_qty: execRes.filledQty || null,
                            requested_price: action.proposedStopLoss ?? action.proposedTakeProfit ?? null,
                            avg_fill_price: execRes.appliedStopLoss ?? execRes.appliedTakeProfit ?? null
                        });

                        if (execRes.event) {
                            const { error: execEvErr } = await admin.from("position_management_events").upsert({
                                user_id: execRes.event.userId,
                                position_key: execRes.event.positionKey,
                                dedup_key: execRes.event.dedupKey,
                                event_type: execRes.event.eventType,
                                severity: execRes.event.severity,
                                exchange: execRes.event.exchange,
                                symbol: execRes.event.symbol,
                                title: execRes.event.title,
                                body: execRes.event.body,
                                payload: execRes.event.payload,
                                occurred_at_ms: execRes.event.occurredAtMs
                            }, { onConflict: "user_id,dedup_key" });
                            if (execEvErr) {
                                errors.push(`Event log failed (${execRes.event.symbol}): ${sanitizeLogMessage(execEvErr.message)}`);
                            }
                        }

                        if (!execRes.executed) {
                            const isSlFailure = action.actionKind === "SET_INITIAL_SL";
                            await safeUpdateManagedPositionPlan(
                                admin,
                                userId,
                                rec.positionKey,
                                {
                                    last_execution_status: execRes.allowed ? "FAILED" : "VETOED",
                                    last_execution_message: execRes.message,
                                    last_execution_at_ms: nowMs,
                                    updated_at: new Date(nowMs).toISOString()
                                },
                                {},
                                {},
                                isSlFailure ? {
                                    smart_state: "PROTECTION_FAILURE",
                                    sl_confirmed: false,
                                    protection_failure_reason: sanitizeLogMessage(dispatchedError ?? execRes.message).slice(0, 200)
                                } : {}
                            );
                            break;
                        }

                        totalExecuted++;
                        executedActionsSummary.push(`${rec.symbol}: ${execRes.message}`);
                        executedKeys.add(action.idempotencyKey);

                        workingRecord = execRes.updatedRecord;
                        if (currentEval.triggeredRoiCheckpoint !== null && currentEval.triggeredRoiCheckpoint !== undefined) {
                            const prevBooked = new Set(workingRecord.bookedRoiCheckpoints ?? []);
                            prevBooked.add(currentEval.triggeredRoiCheckpoint);
                            workingRecord.bookedRoiCheckpoints = [...prevBooked].sort((a, b) => a - b);
                        }
                        if (execRes.appliedStopLoss !== null) {
                            workingLivePos.stopLoss = execRes.appliedStopLoss;
                        }
                        if (execRes.appliedTakeProfit !== undefined && execRes.appliedTakeProfit !== null) {
                            workingLivePos.takeProfit = execRes.appliedTakeProfit;
                        }
                        if (execRes.filledQty > 0) {
                            workingLivePos.quantity = Math.max(0, workingLivePos.quantity - execRes.filledQty);
                        }

                        await admin.from("managed_positions").upsert({
                            ...trackedToRow(workingRecord),
                            last_execution_status: "CONFIRMED",
                            last_execution_message: execRes.message,
                            last_execution_at_ms: nowMs
                        }, { onConflict: "user_id,position_key" });

                        await safeUpdateManagedPositionPlan(
                            admin,
                            userId,
                            rec.positionKey,
                            { updated_at: new Date(nowMs).toISOString() },
                            {},
                            {
                                smart_plan_version: workingRecord.smartPlanVersion ?? 0,
                                last_smart_update_at_ms: workingRecord.lastSmartUpdateAtMs ?? nowMs,
                                smart_sl_order_id: workingRecord.smartSlOrderId ?? null,
                                smart_tp_order_id: workingRecord.smartTpOrderId ?? null,
                                lifecycle_stage: workingRecord.lifecycleStage ?? currentEval.lifecycleStage,
                                smart_tp_source: workingRecord.smartTpSource ?? currentEval.plan.smartTpSource,
                                smart_sl_source: workingRecord.smartSlSource ?? currentEval.plan.smartSlSource
                            },
                            {
                                smart_state: currentEval.smartState ?? "NORMAL_MANAGEMENT",
                                sl_confirmed: workingLivePos.stopLoss !== null && workingLivePos.stopLoss > 0,
                                tp_confirmed: workingLivePos.takeProfit !== null && workingLivePos.takeProfit > 0,
                                profit_lock_active: currentEval.smartDecision?.slDecision.profitLockActive ?? false,
                                protection_failure_reason: null,
                                ...(execRes.appliedStopLoss !== null ? { last_verified_sl_at_ms: nowMs } : {}),
                                ...(execRes.appliedTakeProfit !== undefined && execRes.appliedTakeProfit !== null ? { last_verified_tp_at_ms: nowMs } : {}),
                                booked_roi_checkpoints_json: workingRecord.bookedRoiCheckpoints ?? []
                            }
                        );

                        // Clean up obsolete SL/TP orders on confirmed full close
                        if (workingRecord.lifecycleStatus === "CLOSED" || workingLivePos.quantity <= 0) {
                            try {
                                if (exchange === "BINANCE") {
                                    await (adapter as BinanceFuturesAdapter).cancelObsoletePositionOrders(
                                        workingLivePos.symbol,
                                        workingLivePos.side,
                                        workingLivePos.positionMode
                                    );
                                } else {
                                    await (adapter as BybitV5Adapter).cancelObsoletePositionOrders(
                                        workingLivePos.symbol,
                                        workingLivePos.side,
                                        workingLivePos.positionIdx
                                    );
                                }
                            } catch {
                                // Best-effort cleanup after confirmed full close
                            }
                            break;
                        }

                        // Follow-up chained passes
                        const shouldChainNextPass =
                            action.actionKind === "SET_INITIAL_SL" ||
                            action.actionKind === "PARTIAL_TP1" ||
                            action.actionKind === "PARTIAL_TP2" ||
                            action.actionKind === "PARTIAL_TP3" ||
                            action.actionKind === "REDUCE_POSITION" ||
                            action.actionKind === "MOVE_BREAK_EVEN" ||
                            action.actionKind === "UPDATE_TRAILING_SL";
                        if (!shouldChainNextPass) break;

                        currentEval = evaluatePositionManagementCycle({
                            record: workingRecord,
                            livePosition: workingLivePos,
                            settings,
                            rules,
                            signals: liveBundle.signals,
                            nowMs
                        });
                    }
                } finally {
                    try {
                        await admin.rpc("release_position_execution_lock", {
                            p_lock_key: lockKey,
                            p_owner_id: ownerId
                        });
                    } catch {
                        // Lock TTL auto-expires; never throw from cleanup
                    }
                }
            } catch (posErr: unknown) {
                errors.push(`${rec.symbol}: ${sanitizeLogMessage(posErr)}`);
            }
        }
    }

    // Dispatch push notifications strictly for confirmed, unsent Auto Position lifecycle events
    const pushSummary = await dispatchPendingAutoPositionNotifications({ admin, userId }).catch((err: unknown) => ({
        sentEvents: 0,
        pendingEvents: 0,
        skippedReason: "PUSH_DISPATCH_ERROR",
        lastError: sanitizeLogMessage(err)
    }));
    if (pushSummary.skippedReason) {
        console.warn(`[auto-position-manager] Push dispatch skipped (${userId}): ${pushSummary.skippedReason} ${pushSummary.lastError ?? ""}`);
    }

    return {
        syncedExchanges,
        totalDetected,
        totalClosed,
        totalExecuted,
        executedActionsSummary,
        notificationsSent: pushSummary.sentEvents,
        notificationsPending: pushSummary.pendingEvents,
        notificationsSkippedReason: pushSummary.skippedReason,
        notificationError: pushSummary.lastError,
        errors
    };
}

function isCronSecretAuthorized(req: Request): boolean {
    const provided = (req.headers.get("x-cron-secret") ?? "").trim();
    if (!provided) return false;
    const expectedList = [
        (Deno.env.get("AUTO_POSITION_MANAGER_CRON_SECRET") ?? "").trim(),
        (Deno.env.get("CRON_SECRET") ?? "").trim()
    ].filter((s) => s.length >= 12);
    for (const expected of expectedList) {
        if (provided.length !== expected.length) continue;
        let diff = 0;
        for (let i = 0; i < expected.length; i++) {
            diff |= provided.charCodeAt(i) ^ expected.charCodeAt(i);
        }
        if (diff === 0) return true;
    }
    return false;
}

Deno.serve(async (req) => {
    if (req.method === "OPTIONS") {
        return new Response("ok", { headers: CORS_HEADERS });
    }
    const logger = createFunctionLogger("auto-position-manager", req);

    try {
        const supabaseUrl = (Deno.env.get("SUPABASE_URL") ?? "").trim().replace(/\/+$/, "");
        const serviceKey = (Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "").trim();
        const anonKey = (Deno.env.get("SUPABASE_ANON_KEY") ?? serviceKey).trim();
        const masterKey = (Deno.env.get("EXCHANGE_CREDENTIALS_MASTER_KEY") ?? "").trim();

        if (!supabaseUrl || !serviceKey) {
            return jsonResponse({ error: "Missing Supabase environment variables" }, 500);
        }

        const admin = createClient(supabaseUrl, serviceKey, { auth: { persistSession: false } });
        const nowMs = Date.now();

        // MODE 1: Scheduled server-side reconciliation cycle (service_role or x-cron-secret only)
        if ((await isServiceRoleAuthorized(req, supabaseUrl, serviceKey)) || isCronSecretAuthorized(req)) {
            const { data: usersRows } = await admin
                .from("exchange_credentials")
                .select("user_id");
            const uniqueUserIds = [...new Set((usersRows ?? []).map((r: any) => String(r.user_id)))];
            const summary = [];
            for (const uid of uniqueUserIds) {
                const res = await reconcileForUser({
                    admin,
                    userId: uid,
                    masterKey,
                    nowMs,
                    allowExecution: true
                });
                summary.push({ userId: uid, ...res });
            }
            return jsonResponse({ mode: "scheduled_cycle", usersProcessed: uniqueUserIds.length, summary }, 200);
        }

        // MODE 2: Authenticated user dashboard controls & reconciliation
        const userId = await resolveCallerUser(req, supabaseUrl, anonKey);
        if (!userId) {
            return jsonResponse({ error: "Unauthorized" }, 401);
        }

        if (req.method === "GET") {
            const [{ data: settingsRow }, { data: credRows }, { data: posRows }, { data: auditRows }, { data: evRows }] = await Promise.all([
                admin.from("auto_management_settings").select("*").eq("user_id", userId).maybeSingle(),
                admin.from("exchange_credentials").select("id, exchange, environment, api_key_masked, connection_status, position_mode, trade_only_confirmed, withdrawals_disabled_confirmed, last_verified_at, last_error, migrated_from_device").eq("user_id", userId),
                admin.from("managed_positions").select("*").eq("user_id", userId).order("updated_at", { ascending: false }),
                admin.from("management_audit_logs").select("*").eq("user_id", userId).order("created_at", { ascending: false }).limit(40),
                admin.from("position_management_events").select("*").eq("user_id", userId).order("occurred_at_ms", { ascending: false }).limit(30)
            ]);
            const allPositions = (posRows ?? []) as any[];
            const openPositions = allPositions.filter(
                (p) => String(p.lifecycle_status ?? "").toUpperCase() !== "CLOSED" && Number(p.confirmed_remaining_qty ?? 0) > 0
            );
            const closedPositions = allPositions.filter(
                (p) => String(p.lifecycle_status ?? "").toUpperCase() === "CLOSED" || Number(p.confirmed_remaining_qty ?? 0) <= 0
            );
            const manifest = getDefaultExternalAiBrainManifest();
            const autoTradeKey = (Deno.env.get("AUTO_TRADE_GEMINI_API_KEY") ?? "").trim();
            const sharedGeminiKey = (Deno.env.get("GEMINI_API_KEY") ?? "").trim();
            const geminiKeySource = autoTradeKey.length > 0
                ? "AUTO_TRADE_GEMINI_API_KEY"
                : (sharedGeminiKey.length > 0 ? "GEMINI_API_KEY" : "NONE");
            const fcmConfigured = (Deno.env.get("FIREBASE_SERVICE_ACCOUNT") ?? "").trim().length > 0;

            const credsList = (credRows ?? []) as any[];
            const binanceCred = credsList.find((c) => String(c.exchange ?? "").toUpperCase() === "BINANCE");
            const bybitCred = credsList.find((c) => String(c.exchange ?? "").toUpperCase() === "BYBIT");

            const portfolioRisk = evaluatePortfolioRisk({
                positions: openPositions.map((p) => ({
                    positionKey: String(p.position_key),
                    exchange: p.exchange === "BINANCE" ? "BINANCE" : "BYBIT",
                    environment: parseEnvironment(p.environment),
                    symbol: String(p.symbol),
                    side: p.side === "SHORT" ? "SHORT" : "LONG",
                    notionalUsd: Number(p.confirmed_remaining_qty ?? 0) * Number(p.mark_price ?? p.entry_price ?? 0),
                    leverage: Number(p.leverage ?? 1),
                    unrealizedPnlUsd: p.unrealized_pnl_usd !== null && p.unrealized_pnl_usd !== undefined ? Number(p.unrealized_pnl_usd) : null,
                    liquidationPrice: p.liquidation_price !== null && p.liquidation_price !== undefined ? Number(p.liquidation_price) : null,
                    markPrice: p.mark_price !== null && p.mark_price !== undefined ? Number(p.mark_price) : null
                })),
                accountSnapshots: credsList.map((c) => ({
                    exchange: c.exchange === "BINANCE" ? "BINANCE" : "BYBIT",
                    environment: parseEnvironment(c.environment),
                    connected: String(c.connection_status ?? "").toUpperCase() === "CONNECTED" || String(c.connection_status ?? "").toUpperCase() === "VERIFIED",
                    accountEquityUsd: null,
                    availableMarginUsd: null,
                    usedMarginUsd: null
                })),
                nowMs
            });

            const stalePositionCount = openPositions.filter((p) => String(p.sync_status ?? "").toUpperCase() !== "VERIFIED").length;
            const simultaneousReversalCount = openPositions.filter((p) => {
                const rs = String(p.reversal_state ?? "").toUpperCase();
                return rs === "EARLY_REVERSAL_WARNING" || rs === "REVERSAL_CONFIRMATION" || rs === "TREND_TERMINATION";
            }).length;

            const binanceHealthy = binanceCred
                ? String(binanceCred.connection_status ?? "").toUpperCase() !== "ERROR" && String(binanceCred.connection_status ?? "").toUpperCase() !== "DISCONNECTED"
                : null;
            const bybitHealthy = bybitCred
                ? String(bybitCred.connection_status ?? "").toUpperCase() !== "ERROR" && String(bybitCred.connection_status ?? "").toUpperCase() !== "DISCONNECTED"
                : null;

            const marketEmergency = evaluateGlobalMarketEmergency({
                binanceApiHealthy: binanceHealthy !== false,
                bybitApiHealthy: bybitHealthy !== false,
                stalePositionCount,
                simultaneousReversalCount,
                totalOpenPositions: openPositions.length,
                nowMs
            });

            const systemHealth = buildSystemHealthSnapshot({
                binanceConfigured: Boolean(binanceCred),
                binanceHealthy,
                binanceLastSyncMs: binanceCred?.last_verified_at ? Date.parse(String(binanceCred.last_verified_at)) || null : null,
                binanceError: binanceCred?.last_error ? String(binanceCred.last_error) : null,
                bybitConfigured: Boolean(bybitCred),
                bybitHealthy,
                bybitLastSyncMs: bybitCred?.last_verified_at ? Date.parse(String(bybitCred.last_verified_at)) || null : null,
                bybitError: bybitCred?.last_error ? String(bybitCred.last_error) : null,
                geminiConfigured: geminiKeySource !== "NONE",
                geminiHealthy: geminiKeySource !== "NONE" ? null : null,
                dbHealthy: true,
                scannerLastRunMs: null,
                positionSyncStaleCount: stalePositionCount,
                totalOpenPositions: openPositions.length,
                fcmConfigured,
                nowMs
            });

            const permissionModes: Record<string, string> = {};
            for (const p of allPositions) {
                const perms: GranularTradePermissions = {
                    allowPartialTp: p.allow_partial_tp === true,
                    allowSlAdjustment: p.allow_sl_adjustment === true,
                    allowBreakEven: p.allow_break_even === true,
                    allowTrailingSl: p.allow_trailing_sl === true,
                    allowFullExit: p.allow_full_exit === true
                };
                permissionModes[String(p.position_key)] = describePermissionMode(perms);
            }

            return jsonResponse({
                settings: settingsRow ?? {
                    user_id: userId,
                    global_enabled: false,
                    binance_enabled: false,
                    bybit_enabled: false,
                    emergency_stop: false,
                    automation_pause_lock: false,
                    passive_tracking_enabled: true,
                    environment: "TESTNET",
                    live_trading_authorized: false,
                    testnet_validation_passed: false,
                    tp1_pct: 30,
                    tp2_pct: 30,
                    tp3_pct: 20,
                    runner_pct: 20,
                    break_even_trigger_r: 1.0,
                    trailing_mode: "HYBRID"
                },
                credentials: credRows ?? [],
                positions: allPositions,
                openPositions,
                closedPositions,
                auditLogs: auditRows ?? [],
                events: evRows ?? [],
                externalAiStatus: {
                    integrationVersion: manifest.integrationVersion,
                    importStatus: manifest.importStatus,
                    missingModulesCount: manifest.modules.filter((m) => !m.imported).length,
                    notes: manifest.notes,
                    geminiKeyConfigured: geminiKeySource !== "NONE",
                    geminiKeySource
                },
                portfolioRisk,
                marketEmergency,
                systemHealth,
                permissionModes,
                hostingMode: "SCHEDULED_REST_RECONCILIATION_FREE_TIER"
            }, 200);
        }

        if (req.method === "POST") {
            const body = await req.json().catch(() => null) as Record<string, unknown> | null;
            if (!body) return jsonResponse({ error: "Invalid JSON body" }, 400);
            const action = String(body.action ?? "").trim().toUpperCase();

            if (action === "UPDATE_SETTINGS") {
                const { data: current } = await admin
                    .from("auto_management_settings")
                    .select("*")
                    .eq("user_id", userId)
                    .maybeSingle();

                const patch: Record<string, unknown> = {
                    user_id: userId,
                    updated_at: new Date(nowMs).toISOString()
                };
                if (typeof body.globalEnabled === "boolean") patch.global_enabled = body.globalEnabled;
                if (typeof body.binanceEnabled === "boolean") patch.binance_enabled = body.binanceEnabled;
                if (typeof body.bybitEnabled === "boolean") patch.bybit_enabled = body.bybitEnabled;
                if (typeof body.passiveTrackingEnabled === "boolean") patch.passive_tracking_enabled = body.passiveTrackingEnabled;
                if (body.environment === "DEMO" || body.environment === "TESTNET" || body.environment === "LIVE") {
                    if (body.environment === "LIVE" && current?.testnet_validation_passed !== true) {
                        return jsonResponse({ error: "Complete Binance & Bybit Testnet validation before switching to LIVE." }, 400);
                    }
                    patch.environment = body.environment;
                }
                if (body.trailingMode === "ATR" || body.trailingMode === "SWING" || body.trailingMode === "HYBRID") {
                    patch.trailing_mode = body.trailingMode;
                }
                await admin.from("auto_management_settings").upsert(patch, { onConflict: "user_id" });

                // If automation or trailing mode was enabled/updated, immediately evaluate open positions
                const shouldRun = body.globalEnabled === true || body.binanceEnabled === true || body.bybitEnabled === true || typeof body.trailingMode === "string";
                let reconcileError: string | null = null;
                if (shouldRun) {
                    try {
                        await reconcileForUser({ admin, userId, masterKey, nowMs, allowExecution: true });
                    } catch (err: unknown) {
                        reconcileError = sanitizeLogMessage(err);
                        logger.error("update_settings_reconcile_err", "UPDATE_SETTINGS_RECONCILE_FAILED", reconcileError);
                    }
                }
                return jsonResponse({ ok: true, action, reconcileError }, 200);
            }

            if (action === "EMERGENCY_STOP") {
                await admin.from("auto_management_settings").upsert({
                    user_id: userId,
                    emergency_stop: true,
                    global_enabled: false,
                    binance_enabled: false,
                    bybit_enabled: false,
                    automation_pause_lock: true,
                    pause_reason: "User activated Emergency Stop",
                    updated_at: new Date(nowMs).toISOString()
                }, { onConflict: "user_id" });
                await admin.from("managed_positions").update({
                    auto_manage_enabled: false,
                    lifecycle_status: "PAUSED",
                    updated_at: new Date(nowMs).toISOString()
                }).eq("user_id", userId).neq("lifecycle_status", "CLOSED");

                await admin.from("position_management_events").upsert({
                    user_id: userId,
                    position_key: "GLOBAL",
                    dedup_key: `ESTOP_${userId}_${Math.floor(nowMs / 1000)}`,
                    event_type: "EMERGENCY_STOP_ACTIVATED",
                    severity: "CRITICAL",
                    title: "EMERGENCY STOP ACTIVATED",
                    body: "All automated execution halted immediately. Existing exchange stop-loss and take-profit orders remain untouched.",
                    occurred_at_ms: nowMs
                }, { onConflict: "user_id,dedup_key" });

                await admin.from("management_audit_logs").insert({
                    user_id: userId,
                    action_type: "EMERGENCY_STOP",
                    outcome: "EMERGENCY_STOP",
                    reason: "User activated Emergency Stop. All switches forced OFF; exchange SL/TP preserved."
                });
                const estopPush = await dispatchPendingAutoPositionNotifications({ admin, userId }).catch(() => ({
                    sentEvents: 0,
                    pendingEvents: 0,
                    skippedReason: "PUSH_DISPATCH_ERROR",
                    lastError: null
                }));
                return jsonResponse({
                    ok: true,
                    emergencyStop: true,
                    notificationsSent: estopPush.sentEvents,
                    notificationsSkippedReason: estopPush.skippedReason
                }, 200);
            }

            if (action === "RESET_EMERGENCY_STOP") {
                await admin.from("auto_management_settings").upsert({
                    user_id: userId,
                    emergency_stop: false,
                    automation_pause_lock: false,
                    pause_reason: null,
                    global_enabled: false,
                    binance_enabled: false,
                    bybit_enabled: false,
                    updated_at: new Date(nowMs).toISOString()
                }, { onConflict: "user_id" });
                return jsonResponse({ ok: true, emergencyStop: false }, 200);
            }

            if (action === "TOGGLE_POSITION") {
                const positionKey = String(body.positionKey ?? "").trim();
                const enabled = body.enabled === true;
                if (!positionKey) return jsonResponse({ error: "positionKey required" }, 400);

                const { data: pos } = await admin
                    .from("managed_positions")
                    .select("*")
                    .eq("user_id", userId)
                    .eq("position_key", positionKey)
                    .maybeSingle();
                if (!pos) return jsonResponse({ error: "Position not found" }, 404);
                if (enabled && String(pos.lifecycle_status ?? "").toUpperCase() === "CLOSED") {
                    return jsonResponse({ error: "Cannot enable Auto Management on a closed position." }, 400);
                }

                await admin.from("managed_positions").update({
                    auto_manage_enabled: enabled,
                    lifecycle_status: enabled ? "ACTIVE" : "PAUSED",
                    updated_at: new Date(nowMs).toISOString()
                }).eq("user_id", userId).eq("position_key", positionKey);

                if (enabled) {
                    await admin.from("position_management_events").upsert({
                        user_id: userId,
                        position_key: positionKey,
                        dedup_key: `ENABLED_${positionKey}_${Math.floor(nowMs / 60_000)}`,
                        event_type: "AUTO_MANAGEMENT_ENABLED",
                        severity: "INFO",
                        exchange: pos.exchange,
                        symbol: pos.symbol,
                        title: `Auto Management Enabled · ${pos.symbol}`,
                        body: `Authorized FuturePlus to manage this existing ${pos.side} position on ${pos.exchange}.`,
                        occurred_at_ms: nowMs
                    }, { onConflict: "user_id,dedup_key" });

                    let reconRes: unknown = null;
                    let reconcileError: string | null = null;
                    try {
                        reconRes = await reconcileForUser({
                            admin,
                            userId,
                            masterKey,
                            nowMs,
                            allowExecution: true,
                            targetPositionKey: positionKey
                        });
                    } catch (err: unknown) {
                        reconcileError = sanitizeLogMessage(err);
                        logger.error("toggle_position_reconcile_err", "TOGGLE_POSITION_RECONCILE_FAILED", reconcileError);
                        await dispatchPendingAutoPositionNotifications({ admin, userId }).catch(() => null);
                    }
                    return jsonResponse({ ok: true, positionKey, enabled, executionResult: reconRes, reconcileError }, 200);
                }
                return jsonResponse({ ok: true, positionKey, enabled }, 200);
            }

            if (action === "UPDATE_POSITION_PERMISSIONS") {
                const positionKey = String(body.positionKey ?? "").trim();
                if (!positionKey) return jsonResponse({ error: "positionKey required" }, 400);

                const { data: pos } = await admin
                    .from("managed_positions")
                    .select("position_key, symbol, exchange, lifecycle_status")
                    .eq("user_id", userId)
                    .eq("position_key", positionKey)
                    .maybeSingle();
                if (!pos) return jsonResponse({ error: "Position not found" }, 404);

                const patch: Record<string, unknown> = {
                    updated_at: new Date(nowMs).toISOString()
                };
                if (typeof body.allowPartialTp === "boolean") patch.allow_partial_tp = body.allowPartialTp;
                if (typeof body.allowSlAdjustment === "boolean") patch.allow_sl_adjustment = body.allowSlAdjustment;
                if (typeof body.allowBreakEven === "boolean") patch.allow_break_even = body.allowBreakEven;
                if (typeof body.allowTrailingSl === "boolean") patch.allow_trailing_sl = body.allowTrailingSl;
                if (typeof body.allowFullExit === "boolean") patch.allow_full_exit = body.allowFullExit;

                const { error: updErr } = await admin
                    .from("managed_positions")
                    .update(patch)
                    .eq("user_id", userId)
                    .eq("position_key", positionKey);

                if (updErr) {
                    return jsonResponse({
                        error: `Failed to update granular permissions (ensure migration 20270103000000 is applied): ${sanitizeLogMessage(updErr)}`
                    }, 500);
                }

                const mode = describePermissionMode({
                    allowPartialTp: body.allowPartialTp === true,
                    allowSlAdjustment: body.allowSlAdjustment === true,
                    allowBreakEven: body.allowBreakEven === true,
                    allowTrailingSl: body.allowTrailingSl === true,
                    allowFullExit: body.allowFullExit === true
                });

                await admin.from("management_audit_logs").insert({
                    user_id: userId,
                    position_key: positionKey,
                    action_type: "UPDATE_POSITION_PERMISSIONS",
                    outcome: mode,
                    reason: `Updated granular permissions for ${pos.symbol} (${pos.exchange}) -> ${mode}`
                });

                return jsonResponse({ ok: true, positionKey, permissionMode: mode }, 200);
            }

            if (action === "RECONCILE_NOW") {
                const res = await reconcileForUser({
                    admin,
                    userId,
                    masterKey,
                    nowMs,
                    allowExecution: true // Safely checks global, exchange, and per-position switches inside Firewall!
                });
                return jsonResponse({ ok: true, ...res }, 200);
            }

            return jsonResponse({ error: `Unsupported action: ${action}` }, 400);
        }

        return jsonResponse({ error: "Method not allowed" }, 405);
    } catch (err: unknown) {
        const detail = sanitizeLogMessage(err);
        logger.error("auto_pos_mgr_err", "AUTO_POS_MGR_ERROR", detail);
        return jsonResponse({ error: detail ? `Auto-position-manager error: ${detail}` : "Internal auto-position-manager error" }, 500);
    }
});
