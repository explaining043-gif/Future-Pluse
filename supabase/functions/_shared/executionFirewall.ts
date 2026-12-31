/**
 * Deterministic Execution Firewall for Dual Exchange Full Auto Position Management.
 *
 * AI recommendations NEVER directly execute exchange orders.
 * Every automated partial TP, break-even SL update, trailing SL update, or final close
 * MUST pass every single gate below before touching Binance or Bybit APIs.
 */

import {
    validateMonotonicStopLoss,
    validateReduceOnlyCloseSafety,
    type ExchangeEnvironment,
    type ExchangeId,
    type ExchangePosition,
    type ExchangeSymbolRules
} from "./exchangeTypes.ts";
import type { GranularTradePermissions } from "./institutional/types.ts";

export type AutomatedActionKind =
    | "SET_INITIAL_SL"
    | "UPDATE_TP"
    | "PARTIAL_TP1"
    | "PARTIAL_TP2"
    | "PARTIAL_TP3"
    | "REDUCE_POSITION"
    | "MOVE_BREAK_EVEN"
    | "UPDATE_TRAILING_SL"
    | "CLOSE_REMAINING";

export interface AutoManagementSettingsState {
    userId: string;
    globalEnabled: boolean;
    binanceEnabled: boolean;
    bybitEnabled: boolean;
    emergencyStop: boolean;
    automationPauseLock: boolean;
    passiveTrackingEnabled: boolean;
    environment: ExchangeEnvironment;
    liveTradingAuthorized: boolean;
    testnetValidationPassed: boolean;
    tp1Pct: number;
    tp2Pct: number;
    tp3Pct: number;
    runnerPct: number;
    breakEvenTriggerR: number;
    trailingMode: "ATR" | "SWING" | "HYBRID";
    maxDataStalenessMs: number;
}

export interface ManagedPositionFirewallContext {
    userId: string;
    positionKey: string;
    exchange: ExchangeId;
    environment: ExchangeEnvironment;
    symbol: string;
    side: "LONG" | "SHORT";
    positionIdx: number;
    positionMode: "ONE_WAY" | "HEDGE";
    autoManageEnabled: boolean;
    lifecycleStatus: "DETECTED" | "ACTIVE" | "PAUSED" | "CLOSING" | "CLOSED" | "SYNC_LOST";
    syncStatus: "VERIFIED" | "STALE" | "DISCONNECTED" | "ERROR";
    originalAuthorizedQty: number;
    confirmedRemainingQty: number;
    tp1Completed: boolean;
    tp2Completed: boolean;
    tp3Completed: boolean;
    currentStopLoss: number | null;
    /** Optional granular per-trade permissions (defaults to Advisory Only when explicitly passed with false flags). */
    permissions?: GranularTradePermissions;
}

export interface ExecutionFirewallRequest {
    actorUserId: string;
    credentialOwnerUserId: string;
    settings: AutoManagementSettingsState;
    managedPosition: ManagedPositionFirewallContext;
    liveExchangePosition: ExchangePosition | null;
    actionKind: AutomatedActionKind;
    requestedQty?: number;
    proposedStopLoss?: number;
    proposedTakeProfit?: number;
    rules: ExchangeSymbolRules;
    idempotencyKey: string;
    alreadyExecutedKeys: Set<string>;
    marketDataTimestampMs: number;
    nowMs: number;
    hasExecutionLock: boolean;
    /** Optional flag from livePositionMarketSignals. When explicitly false, destructive/update actions are vetoed while keeping existing SL intact. */
    isDataReliable?: boolean;
    /** Optional monotonic plan version guard preventing stale/initial TP/SL from overwriting newer validated Smart TP/SL. */
    currentSmartPlanVersion?: number;
    incomingSmartPlanVersion?: number;
}

export interface ExecutionFirewallDecision {
    allowed: boolean;
    vetoReasons: string[];
    adjustedQty: number;
    closingSide: "BUY" | "SELL" | null;
    requiresPauseAutomation: boolean;
}

export function createDefaultAutoManagementSettings(userId: string): AutoManagementSettingsState {
    return {
        userId,
        globalEnabled: false,
        binanceEnabled: false,
        bybitEnabled: false,
        emergencyStop: false,
        automationPauseLock: false,
        passiveTrackingEnabled: true,
        environment: "TESTNET",
        liveTradingAuthorized: false,
        testnetValidationPassed: false,
        tp1Pct: 30,
        tp2Pct: 30,
        tp3Pct: 20,
        runnerPct: 20,
        breakEvenTriggerR: 1.0,
        trailingMode: "HYBRID",
        maxDataStalenessMs: 180_000
    };
}

export function evaluateExecutionFirewall(req: ExecutionFirewallRequest): ExecutionFirewallDecision {
    const vetoReasons: string[] = [];
    let requiresPauseAutomation = false;

    // 1. User ownership & credential isolation
    if (
        !req.actorUserId ||
        req.actorUserId !== req.settings.userId ||
        req.actorUserId !== req.managedPosition.userId ||
        req.actorUserId !== req.credentialOwnerUserId
    ) {
        vetoReasons.push("Ownership mismatch across actor, settings, position, and credentials");
    }

    // 2. Emergency Stop & Pause Lock
    if (req.settings.emergencyStop) {
        vetoReasons.push("Emergency Stop is ACTIVE — all automated execution halted");
    }
    if (req.settings.automationPauseLock) {
        vetoReasons.push("Server-side automation pause lock is active");
    }

    // 3. Explicit default-OFF master switches (Global + Exchange + Per-Position)
    if (!req.settings.globalEnabled) {
        vetoReasons.push("Global Auto Management switch is OFF");
    }
    if (req.managedPosition.exchange === "BINANCE" && !req.settings.binanceEnabled) {
        vetoReasons.push("Binance Auto Management switch is OFF");
    }
    if (req.managedPosition.exchange === "BYBIT" && !req.settings.bybitEnabled) {
        vetoReasons.push("Bybit Auto Management switch is OFF");
    }
    if (!req.managedPosition.autoManageEnabled) {
        vetoReasons.push("Per-position Auto Management switch is OFF");
    }

    // 3b. Granular per-trade permission enforcement (Advisory Only by default when configured)
    const perms = req.managedPosition.permissions;
    if (perms) {
        const permDenied =
            ((req.actionKind === "PARTIAL_TP1" || req.actionKind === "PARTIAL_TP2" || req.actionKind === "PARTIAL_TP3" || req.actionKind === "REDUCE_POSITION" || req.actionKind === "UPDATE_TP") && !perms.allowPartialTp)
                ? "Partial TP / TP update permission is OFF (Advisory Only)"
                : (req.actionKind === "SET_INITIAL_SL" && !perms.allowSlAdjustment)
                    ? "Stop-Loss adjustment permission is OFF (Advisory Only)"
                    : (req.actionKind === "MOVE_BREAK_EVEN" && !perms.allowBreakEven)
                        ? "Break-Even SL permission is OFF (Advisory Only)"
                        : (req.actionKind === "UPDATE_TRAILING_SL" && !perms.allowTrailingSl)
                            ? "Trailing SL permission is OFF (Advisory Only)"
                            : (req.actionKind === "CLOSE_REMAINING" && !perms.allowFullExit)
                                ? "Full exit permission is OFF (Advisory Only)"
                                : null;
        if (permDenied) {
            vetoReasons.push(permDenied);
        }
    }

    // 4. Environment & Live trading authorization gate
    if (req.managedPosition.environment !== req.settings.environment) {
        vetoReasons.push(`Environment mismatch (position=${req.managedPosition.environment}, settings=${req.settings.environment})`);
    }
    if (req.managedPosition.environment === "LIVE" && (!req.settings.liveTradingAuthorized || !req.settings.testnetValidationPassed)) {
        vetoReasons.push("Live trading requires verified Testnet validation and explicit liveTradingAuthorized flag");
    }

    // 5. Atomic execution lock & idempotency
    if (!req.hasExecutionLock) {
        vetoReasons.push("Atomic position execution lock not acquired");
    }
    if (!req.idempotencyKey || req.idempotencyKey.trim().length < 6) {
        vetoReasons.push("Missing valid idempotency key");
    } else if (req.alreadyExecutedKeys.has(req.idempotencyKey)) {
        vetoReasons.push(`Duplicate execution blocked (idempotencyKey=${req.idempotencyKey})`);
    }

    // 6. Lifecycle & sync health checks
    if (req.managedPosition.lifecycleStatus === "CLOSED" || req.managedPosition.lifecycleStatus === "PAUSED") {
        vetoReasons.push(`Position lifecycle is ${req.managedPosition.lifecycleStatus}`);
    }
    if (req.managedPosition.syncStatus !== "VERIFIED") {
        requiresPauseAutomation = true;
        vetoReasons.push(`Exchange sync status is ${req.managedPosition.syncStatus} — suspending automated execution`);
    }

    // 7. Market data staleness & exchange data reliability protection
    const ageMs = req.nowMs - req.marketDataTimestampMs;
    if (!Number.isFinite(req.marketDataTimestampMs) || req.marketDataTimestampMs <= 0 || ageMs < -10_000 || ageMs > req.settings.maxDataStalenessMs) {
        requiresPauseAutomation = true;
        vetoReasons.push(`Stale market data (age=${Number.isFinite(ageMs) ? Math.round(ageMs / 1000) : "NaN"}s)`);
    }
    if (req.isDataReliable === false) {
        requiresPauseAutomation = true;
        vetoReasons.push("Exchange market data unavailable or unreliable — refusing synthetic SL/TP or destructive updates");
    }
    if (
        req.incomingSmartPlanVersion !== undefined &&
        req.currentSmartPlanVersion !== undefined &&
        req.incomingSmartPlanVersion < req.currentSmartPlanVersion
    ) {
        vetoReasons.push(
            `Stale plan overwrite blocked (incoming v${req.incomingSmartPlanVersion} < current Smart Plan v${req.currentSmartPlanVersion})`
        );
    }

    // 8. Live exchange position confirmation
    const live = req.liveExchangePosition;
    if (!live || live.quantity <= 0) {
        requiresPauseAutomation = true;
        vetoReasons.push("Live exchange position missing or already flat");
    } else {
        if (live.exchange !== req.managedPosition.exchange) {
            vetoReasons.push("Exchange mismatch between managed state and live exchange position");
        }
        if (live.environment !== req.managedPosition.environment) {
            vetoReasons.push("Environment mismatch between managed state and live exchange position");
        }
        if (live.symbol.toUpperCase() !== req.managedPosition.symbol.toUpperCase()) {
            vetoReasons.push("Symbol mismatch between managed state and live exchange position");
        }
        if (live.side !== req.managedPosition.side) {
            vetoReasons.push("Position direction mismatch — execution blocked to prevent reversal");
        }
        if (live.positionMode !== req.managedPosition.positionMode || live.positionIdx !== req.managedPosition.positionIdx) {
            vetoReasons.push("Position mode / positionIdx mismatch");
        }
    }

    // 9. Action-specific safety guards
    let adjustedQty = 0;
    let closingSide: "BUY" | "SELL" | null = null;

    if (req.actionKind === "PARTIAL_TP1" && req.managedPosition.tp1Completed) {
        vetoReasons.push("TP1 already completed — duplicate TP blocked");
    }
    if (req.actionKind === "PARTIAL_TP2" && req.managedPosition.tp2Completed) {
        vetoReasons.push("TP2 already completed — duplicate TP blocked");
    }
    if (req.actionKind === "PARTIAL_TP3" && req.managedPosition.tp3Completed) {
        vetoReasons.push("TP3 already completed — duplicate TP blocked");
    }

    if (req.actionKind === "SET_INITIAL_SL") {
        const existingSl = live?.stopLoss ?? null;
        if (existingSl !== null && existingSl > 0) {
            vetoReasons.push("Exchange already has an active Stop-Loss; initial placement skipped");
        }
        if (req.proposedStopLoss === undefined || req.proposedStopLoss === null || !Number.isFinite(req.proposedStopLoss) || req.proposedStopLoss <= 0) {
            vetoReasons.push("Missing valid proposed initial stop-loss price");
        } else if (live && live.markPrice > 0) {
            const invalidSide = req.managedPosition.side === "LONG"
                ? req.proposedStopLoss >= live.markPrice
                : req.proposedStopLoss <= live.markPrice;
            if (invalidSide) {
                vetoReasons.push("Proposed initial stop-loss would immediately trigger against current mark price");
            }
        }
    } else if (req.actionKind === "UPDATE_TP") {
        if (req.proposedTakeProfit === undefined || req.proposedTakeProfit === null || !Number.isFinite(req.proposedTakeProfit) || req.proposedTakeProfit <= 0) {
            vetoReasons.push("Missing valid proposed take-profit price");
        } else if (live && live.markPrice > 0) {
            const invalidTpSide = req.managedPosition.side === "LONG"
                ? req.proposedTakeProfit <= live.markPrice
                : req.proposedTakeProfit >= live.markPrice;
            if (invalidTpSide) {
                vetoReasons.push("Proposed take-profit sits on wrong side of current mark price");
            }
        }
    } else if (req.actionKind === "MOVE_BREAK_EVEN" || req.actionKind === "UPDATE_TRAILING_SL") {
        if (req.proposedStopLoss === undefined || req.proposedStopLoss === null) {
            vetoReasons.push("Missing proposed stop-loss price");
        } else {
            const mono = validateMonotonicStopLoss({
                side: req.managedPosition.side,
                newStopLoss: req.proposedStopLoss,
                currentStopLoss: live?.stopLoss ?? req.managedPosition.currentStopLoss,
                tickSize: req.rules.tickSize
            });
            if (!mono.valid && mono.error) {
                vetoReasons.push(mono.error);
            }
            // Also verify SL sits strictly on the protective side of live mark price
            if (live && live.markPrice > 0) {
                const invalidSide = req.managedPosition.side === "LONG"
                    ? req.proposedStopLoss >= live.markPrice
                    : req.proposedStopLoss <= live.markPrice;
                if (invalidSide) {
                    vetoReasons.push("Proposed stop-loss would immediately trigger against current mark price");
                }
            }
        }
    } else {
        // Reduce-only close order validation (TP1, TP2, TP3, REDUCE_POSITION, CLOSE_REMAINING)
        const confirmedQty = live?.quantity ?? req.managedPosition.confirmedRemainingQty;
        const closeCheck = validateReduceOnlyCloseSafety({
            symbol: req.managedPosition.symbol,
            positionSide: req.managedPosition.side,
            positionIdx: req.managedPosition.positionIdx,
            positionMode: req.managedPosition.positionMode,
            quantity: req.requestedQty ?? 0,
            confirmedRemainingQty: confirmedQty,
            orderType: "MARKET",
            referencePrice: live?.markPrice,
            idempotencyKey: req.idempotencyKey,
            rules: req.rules
        });
        if (!closeCheck.valid && closeCheck.error) {
            vetoReasons.push(closeCheck.error);
        } else {
            adjustedQty = closeCheck.adjustedQty;
            closingSide = closeCheck.closingSide;
        }
    }

    return {
        allowed: vetoReasons.length === 0,
        vetoReasons,
        adjustedQty,
        closingSide,
        requiresPauseAutomation
    };
}
