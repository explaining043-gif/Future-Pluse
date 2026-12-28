/**
 * Exchange-Independent Cloud Position Tracking & Reconciliation Engine.
 *
 * Hosting honesty:
 * - On $0-first serverless infrastructure (Supabase Edge Functions / Vercel HTTP / GitHub cron),
 *   persistent WebSockets cannot stay open indefinitely inside an HTTP function invocation.
 * - Therefore, this engine implements safe, idempotent scheduled REST reconciliation,
 *   missed-event recovery, manual-partial-close detection, duplicate-event prevention,
 *   and lifecycle persistence — AND exposes `ingestNormalizedPositionSnapshot` so a dedicated
 *   WebSocket host can stream updates into the exact same reconciliation path.
 */

import type { ExchangeEnvironment, ExchangeId, ExchangePosition } from "./exchangeTypes.ts";
import { buildAutoPositionNotificationCopy, normalizeClosedPercent } from "./autoPositionNotifications.ts";

export type PositionManagementEventType =
    | "POSITION_DETECTED"
    | "AUTO_MANAGEMENT_ENABLED"
    | "TP1_COMPLETED"
    | "TP2_COMPLETED"
    | "TP3_COMPLETED"
    | "BREAK_EVEN_ACTIVATED"
    | "TRAILING_STOP_UPDATED"
    | "PARTIAL_CLOSE_COMPLETED"
    | "FINAL_POSITION_CLOSED"
    | "STOP_LOSS_HIT"
    | "EXECUTION_FAILED"
    | "EXCHANGE_DISCONNECTED"
    | "AUTOMATION_SUSPENDED"
    | "EMERGENCY_STOP_ACTIVATED";

export interface TrackedPositionRecord {
    userId: string;
    positionKey: string;
    exchange: ExchangeId;
    environment: ExchangeEnvironment;
    symbol: string;
    side: "LONG" | "SHORT";
    positionIdx: number;
    positionMode: "ONE_WAY" | "HEDGE";
    autoManageEnabled: boolean; // ALWAYS defaults to false on discovery!
    lifecycleStatus: "DETECTED" | "ACTIVE" | "PAUSED" | "CLOSING" | "CLOSED" | "SYNC_LOST";
    syncStatus: "VERIFIED" | "STALE" | "DISCONNECTED" | "ERROR";
    originalAuthorizedQty: number;
    confirmedRemainingQty: number;
    executedPartialQty: number;
    entryPrice: number;
    markPrice: number;
    leverage: number;
    unrealizedPnlUsd: number;
    realizedPnlUsd: number;
    exchangeStopLoss: number | null;
    exchangeTakeProfit: number | null;
    liquidationPrice: number | null;
    tp1Completed: boolean;
    tp2Completed: boolean;
    tp3Completed: boolean;
    tp1ExecutedQty: number;
    tp2ExecutedQty: number;
    tp3ExecutedQty: number;
    breakEvenActivated: boolean;
    netBreakEvenPrice: number | null;
    trailingStopPrice: number | null;
    exchangeUpdatedAtMs: number;
    lastReconciledAtMs: number;
    openedAtMs: number;
    closedAtMs: number | null;
}

export interface PendingPositionEvent {
    userId: string;
    positionKey: string;
    dedupKey: string;
    eventType: PositionManagementEventType;
    severity: "INFO" | "WARNING" | "CRITICAL";
    exchange: ExchangeId;
    symbol: string;
    title: string;
    body: string;
    occurredAtMs: number;
    payload: Record<string, unknown>;
}

export interface ReconciliationResult {
    updatedRecords: TrackedPositionRecord[];
    emittedEvents: PendingPositionEvent[];
    newlyDetectedCount: number;
    closedCount: number;
    manualReductionDetectedCount: number;
}

export function buildPositionKey(pos: {
    exchange: ExchangeId;
    environment: ExchangeEnvironment;
    symbol: string;
    side: "LONG" | "SHORT";
    positionIdx: number;
}): string {
    return `${pos.exchange}:${pos.environment}:${pos.symbol.trim().toUpperCase()}:${pos.side}:${pos.positionIdx}`;
}

/**
 * Reconciles persisted tracked positions against a fresh verified REST/WebSocket snapshot
 * from one exchange & environment for a single user.
 *
 * Guarantees:
 * - Newly detected manual positions ALWAYS initialize with `autoManageEnabled: false`.
 * - Detects external manual partial closes and adjusts `confirmedRemainingQty` without
 *   falsely claiming a FuturePlus TP ran.
 * - Detects closed positions when absent from a verified full exchange snapshot.
 * - Prevents duplicate events via deterministic `dedupKey`.
 */
export function reconcileExchangePositions(params: {
    userId: string;
    exchange: ExchangeId;
    environment: ExchangeEnvironment;
    existingRecords: TrackedPositionRecord[];
    livePositions: ExchangePosition[];
    existingDedupKeys: Set<string>;
    nowMs: number;
    exchangeReachable: boolean;
    closedReasonByKey?: Map<string, "STOP_LOSS_HIT" | "CLOSED">;
}): ReconciliationResult {
    const updatedRecords: TrackedPositionRecord[] = [];
    const emittedEvents: PendingPositionEvent[] = [];
    let newlyDetectedCount = 0;
    let closedCount = 0;
    let manualReductionDetectedCount = 0;

    const pushEvent = (ev: PendingPositionEvent) => {
        if (params.existingDedupKeys.has(ev.dedupKey)) return;
        params.existingDedupKeys.add(ev.dedupKey);
        emittedEvents.push(ev);
    };

    const scopedExisting = params.existingRecords.filter(
        (r) => r.userId === params.userId && r.exchange === params.exchange && r.environment === params.environment
    );

    if (!params.exchangeReachable) {
        for (const rec of scopedExisting) {
            if (rec.lifecycleStatus === "CLOSED") {
                updatedRecords.push(rec);
                continue;
            }
            updatedRecords.push({
                ...rec,
                syncStatus: "DISCONNECTED",
                lifecycleStatus: rec.lifecycleStatus === "ACTIVE" ? "SYNC_LOST" : rec.lifecycleStatus
            });
            const bucket = Math.floor(params.nowMs / (15 * 60_000));
            pushEvent({
                userId: params.userId,
                positionKey: rec.positionKey,
                dedupKey: `DISCONN:${params.exchange}:${params.environment}:${bucket}`,
                eventType: "EXCHANGE_DISCONNECTED",
                severity: "CRITICAL",
                exchange: params.exchange,
                symbol: rec.symbol,
                title: `${params.exchange} Sync Disconnected`,
                body: `Unable to verify ${rec.symbol} ${rec.side} (${params.environment}). Automated actions suspended.`,
                occurredAtMs: params.nowMs,
                payload: { exchange: params.exchange, environment: params.environment }
            });
        }
        return {
            updatedRecords,
            emittedEvents,
            newlyDetectedCount,
            closedCount,
            manualReductionDetectedCount
        };
    }

    const existingByKey = new Map(scopedExisting.map((r) => [r.positionKey, r]));
    const liveKeys = new Set<string>();

    for (const live of params.livePositions) {
        if (live.exchange !== params.exchange || live.environment !== params.environment || live.quantity <= 0) {
            continue;
        }
        const key = buildPositionKey(live);
        liveKeys.add(key);
        const existing = existingByKey.get(key);

        if (!existing || existing.lifecycleStatus === "CLOSED") {
            newlyDetectedCount++;
            const openedAtMs = live.exchangeUpdatedAtMs || params.nowMs;
            const rec: TrackedPositionRecord = {
                userId: params.userId,
                positionKey: key,
                exchange: live.exchange,
                environment: live.environment,
                symbol: live.symbol,
                side: live.side,
                positionIdx: live.positionIdx,
                positionMode: live.positionMode,
                autoManageEnabled: false, // STRICT SAFETY DEFAULT: OFF
                lifecycleStatus: "DETECTED",
                syncStatus: "VERIFIED",
                originalAuthorizedQty: live.quantity,
                confirmedRemainingQty: live.quantity,
                executedPartialQty: 0,
                entryPrice: live.entryPrice,
                markPrice: live.markPrice,
                leverage: live.leverage,
                unrealizedPnlUsd: live.unrealizedPnlUsd,
                realizedPnlUsd: 0,
                exchangeStopLoss: live.stopLoss,
                exchangeTakeProfit: live.takeProfit,
                liquidationPrice: live.liquidationPrice,
                tp1Completed: false,
                tp2Completed: false,
                tp3Completed: false,
                tp1ExecutedQty: 0,
                tp2ExecutedQty: 0,
                tp3ExecutedQty: 0,
                breakEvenActivated: false,
                netBreakEvenPrice: null,
                trailingStopPrice: null,
                exchangeUpdatedAtMs: live.exchangeUpdatedAtMs || params.nowMs,
                lastReconciledAtMs: params.nowMs,
                openedAtMs,
                closedAtMs: null
            };
            updatedRecords.push(rec);
            pushEvent({
                userId: params.userId,
                positionKey: key,
                dedupKey: `DETECTED:${key}:${openedAtMs}`,
                eventType: "POSITION_DETECTED",
                severity: "INFO",
                exchange: live.exchange,
                symbol: live.symbol,
                title: `Position Detected · ${live.symbol} ${live.side}`,
                body: `Detected on ${live.exchange} (${live.environment}) qty ${live.quantity} @ ${live.entryPrice}. Auto Management is OFF until you enable it.`,
                occurredAtMs: params.nowMs,
                payload: { qty: live.quantity, entryPrice: live.entryPrice, leverage: live.leverage }
            });
            continue;
        }

        // Reconcile manual or exchange-side size changes (confirmed reduction or top-up)
        const qtyDelta = live.quantity - existing.confirmedRemainingQty;
        const reductionTol = Math.max(existing.confirmedRemainingQty * 0.005, 1e-8);
        if (qtyDelta < -reductionTol) {
            manualReductionDetectedCount++;
            const reducedQty = Math.abs(qtyDelta);
            const baseQty = existing.originalAuthorizedQty > 0
                ? existing.originalAuthorizedQty
                : existing.confirmedRemainingQty;
            const closedPct = normalizeClosedPercent(reducedQty, baseQty);
            if (closedPct !== null && closedPct < 99.5) {
                const copy = buildAutoPositionNotificationCopy({
                    eventType: "PARTIAL_CLOSE_COMPLETED",
                    symbol: live.symbol,
                    exchange: live.exchange,
                    closedPct
                });
                const qtyBucket = Number(live.quantity.toPrecision(6));
                pushEvent({
                    userId: params.userId,
                    positionKey: key,
                    dedupKey: `PARTIAL:${key}:${existing.openedAtMs}:${qtyBucket}`,
                    eventType: "PARTIAL_CLOSE_COMPLETED",
                    severity: "INFO",
                    exchange: live.exchange,
                    symbol: live.symbol,
                    title: copy.title,
                    body: copy.body,
                    occurredAtMs: params.nowMs,
                    payload: { closedPct, exchange: live.exchange, side: live.side }
                });
            }
        }
        const nextOriginal = live.quantity > existing.originalAuthorizedQty
            ? live.quantity
            : existing.originalAuthorizedQty;

        updatedRecords.push({
            ...existing,
            lifecycleStatus: existing.autoManageEnabled ? "ACTIVE" : (existing.lifecycleStatus === "SYNC_LOST" ? "DETECTED" : existing.lifecycleStatus),
            syncStatus: "VERIFIED",
            originalAuthorizedQty: nextOriginal,
            confirmedRemainingQty: live.quantity,
            entryPrice: live.entryPrice,
            markPrice: live.markPrice,
            leverage: live.leverage,
            unrealizedPnlUsd: live.unrealizedPnlUsd,
            exchangeStopLoss: live.stopLoss,
            exchangeTakeProfit: live.takeProfit,
            liquidationPrice: live.liquidationPrice,
            exchangeUpdatedAtMs: Math.max(existing.exchangeUpdatedAtMs, live.exchangeUpdatedAtMs || 0),
            lastReconciledAtMs: params.nowMs
        });
    }

    // Any previously open position absent from verified exchange snapshot is reconciled as CLOSED or STOP_LOSS_HIT
    for (const existing of scopedExisting) {
        if (liveKeys.has(existing.positionKey) || existing.lifecycleStatus === "CLOSED") continue;
        closedCount++;
        const explicitReason = params.closedReasonByKey?.get(existing.positionKey);
        const sl = existing.exchangeStopLoss;
        const mark = existing.markPrice;
        const slCrossedByLastPrice = sl !== null && sl > 0 && mark > 0 && (
            existing.side === "LONG"
                ? mark <= sl * 1.0015
                : mark >= sl * 0.9985
        );
        const isStopLossHit = explicitReason === "STOP_LOSS_HIT" || (explicitReason === undefined && slCrossedByLastPrice);
        const eventType: PositionManagementEventType = isStopLossHit ? "STOP_LOSS_HIT" : "FINAL_POSITION_CLOSED";
        const copy = buildAutoPositionNotificationCopy({
            eventType,
            symbol: existing.symbol,
            exchange: existing.exchange
        });
        updatedRecords.push({
            ...existing,
            lifecycleStatus: "CLOSED",
            syncStatus: "VERIFIED",
            autoManageEnabled: false,
            confirmedRemainingQty: 0,
            unrealizedPnlUsd: 0,
            lastReconciledAtMs: params.nowMs,
            closedAtMs: params.nowMs
        });
        pushEvent({
            userId: params.userId,
            positionKey: existing.positionKey,
            dedupKey: `${isStopLossHit ? "SL_HIT" : "CLOSED"}:${existing.positionKey}:${existing.openedAtMs}`,
            eventType,
            severity: isStopLossHit ? "CRITICAL" : "INFO",
            exchange: existing.exchange,
            symbol: existing.symbol,
            title: copy.title,
            body: copy.body,
            occurredAtMs: params.nowMs,
            payload: { exchange: existing.exchange, side: existing.side, stopLossConfirmed: isStopLossHit }
        });
    }

    return {
        updatedRecords,
        emittedEvents,
        newlyDetectedCount,
        closedCount,
        manualReductionDetectedCount
    };
}
