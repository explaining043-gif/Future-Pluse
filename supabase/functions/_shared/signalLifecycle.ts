/**
 * FuturePlus Adaptive Signal Lifecycle, Persistence & Anti-Churn Intelligence
 * Shared TypeScript engine for Supabase Cloud Scanner and Parity Test Suites.
 */

export const SignalLifecycleState = {
    DISCOVERED: "DISCOVERED",
    CONFIRMING: "CONFIRMING",
    ACTIVE: "ACTIVE",
    WARNING: "WARNING",
    TP1_HIT: "TP1_HIT",
    TP2_HIT: "TP2_HIT",
    TP3_HIT: "TP3_HIT",
    STOPPED: "STOPPED",
    INVALIDATED: "INVALIDATED",
    EXPIRED: "EXPIRED",
    CANCELLED: "CANCELLED"
} as const;
export type SignalLifecycleState = (typeof SignalLifecycleState)[keyof typeof SignalLifecycleState];

export const SignalLifecycleDecision = {
    WAIT: "WAIT",
    WATCH: "WATCH",
    CONFIRMED: "CONFIRMED",
    REJECTED: "REJECTED",
    EXPIRED: "EXPIRED",
    INVALIDATED: "INVALIDATED"
} as const;
export type SignalLifecycleDecision = (typeof SignalLifecycleDecision)[keyof typeof SignalLifecycleDecision];

export const SignalAlertCategory = {
    NORMAL_SIGNAL_UPDATE: "NORMAL_SIGNAL_UPDATE",
    ENTRY_SIGNAL: "ENTRY_SIGNAL",
    CONFIRMED_REVERSAL: "CONFIRMED_REVERSAL",
    POSITION_INVALIDATION: "POSITION_INVALIDATION",
    EMERGENCY_RISK_WARNING: "EMERGENCY_RISK_WARNING"
} as const;
export type SignalAlertCategory = (typeof SignalAlertCategory)[keyof typeof SignalAlertCategory];

export type LifecycleEventType =
    | "SIGNAL_DISCOVERED"
    | "SIGNAL_CONFIRMING"
    | "SIGNAL_ACTIVATED"
    | "SIGNAL_WARNING"
    | "TP1_HIT"
    | "TP2_HIT"
    | "TP3_HIT"
    | "SIGNAL_STOPPED"
    | "SIGNAL_INVALIDATED"
    | "SIGNAL_EXPIRED"
    | "SIGNAL_CANCELLED";

export interface SetupFingerprintComponents {
    exchange: string;
    symbol: string;
    entryTimeframe: string;
    direction: string;
    strategyId: string;
    confirmationCandleTimeMs: number;
    structuralSetupId: string;
}

export interface CanonicalDecisionSnapshot {
    symbol: string;
    direction: string;
    entryTimeframe: string;
    strategyId: string;
    strategyLabel: string;
    entryPrice: number;
    entryZoneLow: number | null;
    entryZoneHigh: number | null;
    stopLoss: number;
    tp1: number;
    tp2: number;
    tp3: number;
    netRrTp1: number;
    netRrTp2: number;
    regime: string;
    lifecycleStage: string;
    mtfMode: string;
    mtfAlignmentScore: number;
    entryQualityScore: number;
    obstacleWallStrength: number;
    initialConfluenceScore: number;
    candleConfirmationTimeMs: number;
    createdAtMs: number;
}

export interface MonitoringCandleBar {
    openTime: number;
    closeTime: number;
    high: number;
    low: number;
    close: number;
}

export interface ActiveSignalMonitoringInput {
    signalId: string;
    symbol: string;
    direction:
        | "CONFIRMED_BUY"
        | "CONFIRMED_SELL"
        | "CONFIRMED_LONG"
        | "CONFIRMED_SHORT"
        | "CONFIRM_LONG"
        | "CONFIRM_SHORT"
        | "STRONG_LONG"
        | "STRONG_SHORT"
        | "LONG"
        | "SHORT"
        | string;
    currentStatus: SignalLifecycleState;
    entryPrice: number;
    entryZoneLow: number | null;
    entryZoneHigh: number | null;
    stopLoss: number;
    tp1: number;
    tp2: number;
    tp3: number;
    expiresAtMs: number;
    invalidationPrice?: number | null;
    decisionSnapshot?: CanonicalDecisionSnapshot | null;
    markPrice?: number | null;
    highPrice?: number | null;
    lowPrice?: number | null;
    recentClosedCandles?: MonitoringCandleBar[] | null;
    nowMs: number;
    isDataUnavailable?: boolean;
    // Current technical context for warning/invalidation evaluation
    opposingDivergenceDetected?: boolean;
    momentumExhausted?: boolean;
    structuralBreakOpposite?: boolean;
    structuralObstacleWallAhead?: boolean;
    hardInvalidationReason?: string | null;
}

export function isLongSignalDirection(direction: string | null | undefined): boolean {
    const norm = String(direction ?? "").trim().toUpperCase();
    return (
        norm === "LONG" ||
        norm === "CONFIRMED_LONG" ||
        norm === "CONFIRM_LONG" ||
        norm === "CONFIRMED_BUY" ||
        norm === "STRONG_LONG" ||
        norm === "BUY"
    );
}

export interface ActiveSignalMonitoringResult {
    nextStatus: SignalLifecycleState;
    hasStatusChanged: boolean;
    warningReason: string | null;
    terminalReason: string | null;
    monitoringStatus: string;
    eventType: LifecycleEventType | null;
}

/**
 * Checks if a state is terminal (cannot transition further).
 */
export function isTerminalLifecycleState(state: SignalLifecycleState): boolean {
    return (
        state === SignalLifecycleState.STOPPED ||
        state === SignalLifecycleState.INVALIDATED ||
        state === SignalLifecycleState.EXPIRED ||
        state === SignalLifecycleState.CANCELLED ||
        state === SignalLifecycleState.TP3_HIT
    );
}

/**
 * Checks if a signal is currently in an active monitoring state.
 */
export function isActiveMonitoringState(state: SignalLifecycleState): boolean {
    return (
        state === SignalLifecycleState.ACTIVE ||
        state === SignalLifecycleState.WARNING ||
        state === SignalLifecycleState.TP1_HIT ||
        state === SignalLifecycleState.TP2_HIT
    );
}

/**
 * Enforces valid state transition matrix.
 */
export function canTransitionLifecycle(
    from: SignalLifecycleState,
    to: SignalLifecycleState
): boolean {
    if (from === to) return true;

    // Terminal states cannot transition to anything else
    if (isTerminalLifecycleState(from)) {
        return false;
    }

    switch (from) {
        case SignalLifecycleState.DISCOVERED:
            return (
                to === SignalLifecycleState.CONFIRMING ||
                to === SignalLifecycleState.CANCELLED
            );

        case SignalLifecycleState.CONFIRMING:
            return (
                to === SignalLifecycleState.ACTIVE ||
                to === SignalLifecycleState.INVALIDATED ||
                to === SignalLifecycleState.CANCELLED
            );

        case SignalLifecycleState.ACTIVE:
            return (
                to === SignalLifecycleState.WARNING ||
                to === SignalLifecycleState.TP1_HIT ||
                to === SignalLifecycleState.TP2_HIT ||
                to === SignalLifecycleState.TP3_HIT ||
                to === SignalLifecycleState.STOPPED ||
                to === SignalLifecycleState.INVALIDATED ||
                to === SignalLifecycleState.EXPIRED ||
                to === SignalLifecycleState.CANCELLED
            );

        case SignalLifecycleState.WARNING:
            return (
                to === SignalLifecycleState.ACTIVE || // Recovered from warning!
                to === SignalLifecycleState.TP1_HIT ||
                to === SignalLifecycleState.TP2_HIT ||
                to === SignalLifecycleState.TP3_HIT ||
                to === SignalLifecycleState.STOPPED ||
                to === SignalLifecycleState.INVALIDATED ||
                to === SignalLifecycleState.EXPIRED ||
                to === SignalLifecycleState.CANCELLED
            );

        case SignalLifecycleState.TP1_HIT:
            return (
                to === SignalLifecycleState.TP2_HIT ||
                to === SignalLifecycleState.TP3_HIT ||
                to === SignalLifecycleState.STOPPED || // Trailing stop hit
                to === SignalLifecycleState.EXPIRED ||
                to === SignalLifecycleState.CANCELLED
            );

        case SignalLifecycleState.TP2_HIT:
            return (
                to === SignalLifecycleState.TP3_HIT ||
                to === SignalLifecycleState.STOPPED ||
                to === SignalLifecycleState.EXPIRED ||
                to === SignalLifecycleState.CANCELLED
            );

        default:
            return false;
    }
}

/**
 * Constructs an immutable canonical setup fingerprint string.
 */
export function buildSetupFingerprint(components: SetupFingerprintComponents): string {
    const exchange = (components.exchange || "BINANCE_FUTURES").trim().toUpperCase();
    const symbol = components.symbol.trim().toUpperCase();
    const tf = components.entryTimeframe.trim().toLowerCase();
    const dir = components.direction.trim().toUpperCase().replace("CONFIRMED_", "");
    const strat = (components.strategyId || "A").trim().toUpperCase();
    const candleTime = components.confirmationCandleTimeMs;
    const setupId = (components.structuralSetupId || "STD").trim().replace(/[^A-Za-z0-9_.-]/g, "_");
    return `${exchange}:${symbol}:${tf}:${dir}:${strat}:${candleTime}:${setupId}`;
}

/**
 * Evaluates active signal monitoring state against current price and technical conditions.
 * Guarantees that DATA_UNAVAILABLE does not invent price or invalidate signal.
 * Guarantees that warnings preserve original signal ID, entry, SL, and TPs.
 */
export function evaluateActiveSignalMonitoring(
    input: ActiveSignalMonitoringInput
): ActiveSignalMonitoringResult {
    const current = input.currentStatus;

    // If already in a terminal state, maintain it cleanly
    if (isTerminalLifecycleState(current)) {
        return {
            nextStatus: current,
            hasStatusChanged: false,
            warningReason: null,
            terminalReason: null,
            monitoringStatus: "TERMINAL",
            eventType: null
        };
    }

    // Safety: If data is unavailable, hold status and monitoring state cleanly
    if (input.isDataUnavailable || input.markPrice === null || input.markPrice === undefined || input.markPrice <= 0) {
        return {
            nextStatus: current,
            hasStatusChanged: false,
            warningReason: current === SignalLifecycleState.WARNING ? "Awaiting data update" : null,
            terminalReason: null,
            monitoringStatus: "DATA_UNAVAILABLE_HOLD",
            eventType: null
        };
    }

    const price = input.markPrice;
    const isLong = isLongSignalDirection(input.direction);

    // 1. Check Hard Invalidation First (Independent of Stop Loss)
    if (input.hardInvalidationReason) {
        if (canTransitionLifecycle(current, SignalLifecycleState.INVALIDATED)) {
            return {
                nextStatus: SignalLifecycleState.INVALIDATED,
                hasStatusChanged: true,
                warningReason: null,
                terminalReason: input.hardInvalidationReason,
                monitoringStatus: "HARD_INVALIDATED",
                eventType: "SIGNAL_INVALIDATED"
            };
        }
    }

    if (input.invalidationPrice && input.invalidationPrice > 0) {
        const invalidationHit = isLong ? price <= input.invalidationPrice : price >= input.invalidationPrice;
        if (invalidationHit && canTransitionLifecycle(current, SignalLifecycleState.INVALIDATED)) {
            return {
                nextStatus: SignalLifecycleState.INVALIDATED,
                hasStatusChanged: true,
                warningReason: null,
                terminalReason: `Price ${price} breached invalidation level ${input.invalidationPrice}`,
                monitoringStatus: "HARD_INVALIDATED",
                eventType: "SIGNAL_INVALIDATED"
            };
        }
    }

    if (input.structuralBreakOpposite) {
        if (canTransitionLifecycle(current, SignalLifecycleState.INVALIDATED)) {
            return {
                nextStatus: SignalLifecycleState.INVALIDATED,
                hasStatusChanged: true,
                warningReason: null,
                terminalReason: "Opposing structural break and regime transition confirmed",
                monitoringStatus: "HARD_INVALIDATED",
                eventType: "SIGNAL_INVALIDATED"
            };
        }
    }

    // 2 & 3. Chronological Stop Loss & Take Profit evaluation across recent closed candles (if provided) or latest snapshot
    const chronologicalBars: Array<{ high: number; low: number; close: number }> =
        Array.isArray(input.recentClosedCandles) && input.recentClosedCandles.length > 0
            ? [...input.recentClosedCandles]
                .sort((a, b) => a.closeTime - b.closeTime)
                .map((b) => ({ high: b.high, low: b.low, close: b.close }))
            : [{ high: input.highPrice ?? price, low: input.lowPrice ?? price, close: price }];

    let simulatedStatus: SignalLifecycleState = current;
    let highestMilestoneResult: ActiveSignalMonitoringResult | null = null;

    for (const bar of chronologicalBars) {
        const barHigh = Math.max(bar.high, bar.close);
        const barLow = Math.min(bar.low, bar.close);

        // Conservative tie-breaker: if SL and TP trigger inside the exact same candle, SL takes precedence
        const slHit = isLong ? barLow <= input.stopLoss : barHigh >= input.stopLoss;
        if (slHit && canTransitionLifecycle(simulatedStatus, SignalLifecycleState.STOPPED)) {
            return {
                nextStatus: SignalLifecycleState.STOPPED,
                hasStatusChanged: true,
                warningReason: null,
                terminalReason: `Stop loss ${input.stopLoss} triggered at price ${isLong ? barLow : barHigh}`,
                monitoringStatus: "STOPPED",
                eventType: "SIGNAL_STOPPED"
            };
        }

        if (input.tp3 > 0) {
            const tp3Hit = isLong ? barHigh >= input.tp3 : barLow <= input.tp3;
            if (tp3Hit && canTransitionLifecycle(simulatedStatus, SignalLifecycleState.TP3_HIT)) {
                return {
                    nextStatus: SignalLifecycleState.TP3_HIT,
                    hasStatusChanged: true,
                    warningReason: null,
                    terminalReason: `Full target TP3 ${input.tp3} reached`,
                    monitoringStatus: "TP3_TARGET_ACHIEVED",
                    eventType: "TP3_HIT"
                };
            }
        }

        if (input.tp2 > 0) {
            const tp2Hit = isLong ? barHigh >= input.tp2 : barLow <= input.tp2;
            if (tp2Hit && simulatedStatus !== SignalLifecycleState.TP2_HIT && canTransitionLifecycle(simulatedStatus, SignalLifecycleState.TP2_HIT)) {
                simulatedStatus = SignalLifecycleState.TP2_HIT;
                highestMilestoneResult = {
                    nextStatus: SignalLifecycleState.TP2_HIT,
                    hasStatusChanged: true,
                    warningReason: null,
                    terminalReason: null,
                    monitoringStatus: "TP2_TARGET_HIT",
                    eventType: "TP2_HIT"
                };
            }
        }

        if (input.tp1 > 0) {
            const tp1Hit = isLong ? barHigh >= input.tp1 : barLow <= input.tp1;
            if (
                tp1Hit &&
                simulatedStatus !== SignalLifecycleState.TP1_HIT &&
                simulatedStatus !== SignalLifecycleState.TP2_HIT &&
                canTransitionLifecycle(simulatedStatus, SignalLifecycleState.TP1_HIT)
            ) {
                simulatedStatus = SignalLifecycleState.TP1_HIT;
                highestMilestoneResult = {
                    nextStatus: SignalLifecycleState.TP1_HIT,
                    hasStatusChanged: true,
                    warningReason: null,
                    terminalReason: null,
                    monitoringStatus: "TP1_TARGET_HIT",
                    eventType: "TP1_HIT"
                };
            }
        }
    }

    if (highestMilestoneResult) {
        return highestMilestoneResult;
    }

    // 4. Check Maximum Expiry Time
    if (input.expiresAtMs > 0 && input.nowMs >= input.expiresAtMs) {
        if (current === SignalLifecycleState.TP1_HIT || current === SignalLifecycleState.TP2_HIT) {
            return {
                nextStatus: current,
                hasStatusChanged: false,
                warningReason: null,
                terminalReason: null,
                monitoringStatus: "TRAILING_TARGET",
                eventType: null
            };
        }
        if (canTransitionLifecycle(current, SignalLifecycleState.EXPIRED)) {
            return {
                nextStatus: SignalLifecycleState.EXPIRED,
                hasStatusChanged: true,
                warningReason: null,
                terminalReason: "Signal exceeded maximum valid candle lifespan without reaching target",
                monitoringStatus: "EXPIRED",
                eventType: "SIGNAL_EXPIRED"
            };
        }
    }

    // 5. Evaluate Degrading Conditions (WARNING State) vs Recovery
    const warningReasons: string[] = [];
    if (input.opposingDivergenceDetected) {
        warningReasons.push("Opposing RSI divergence forming on 15m");
    }
    if (input.momentumExhausted) {
        warningReasons.push("Momentum flattening / early exhaustion signs");
    }
    if (input.structuralObstacleWallAhead) {
        warningReasons.push("Approaching heavy structural liquidity obstacle wall");
    }

    const totalSlDistance = Math.abs(input.entryPrice - input.stopLoss);
    if (totalSlDistance > 0) {
        const adverseDistance = isLong ? (input.entryPrice - price) : (price - input.entryPrice);
        if (adverseDistance > 0 && (adverseDistance / totalSlDistance) >= 0.55) {
            warningReasons.push(`Adverse excursion: ${((adverseDistance / totalSlDistance) * 100).toFixed(0)}% toward stop-loss`);
        }
    }

    if (warningReasons.length > 0) {
        const fullWarningReason = warningReasons.join(" • ");
        if (current === SignalLifecycleState.ACTIVE) {
            return {
                nextStatus: SignalLifecycleState.WARNING,
                hasStatusChanged: true,
                warningReason: fullWarningReason,
                terminalReason: null,
                monitoringStatus: "WARNING_ACTIVE",
                eventType: "SIGNAL_WARNING"
            };
        } else if (current === SignalLifecycleState.WARNING) {
            return {
                nextStatus: SignalLifecycleState.WARNING,
                hasStatusChanged: false,
                warningReason: fullWarningReason,
                terminalReason: null,
                monitoringStatus: "WARNING_ACTIVE",
                eventType: null
            };
        }
    } else {
        if (current === SignalLifecycleState.WARNING) {
            return {
                nextStatus: SignalLifecycleState.ACTIVE,
                hasStatusChanged: true,
                warningReason: null,
                terminalReason: null,
                monitoringStatus: "MONITORING_HEALTHY",
                eventType: "SIGNAL_ACTIVATED"
            };
        }
    }

    return {
        nextStatus: current,
        hasStatusChanged: false,
        warningReason: null,
        terminalReason: null,
        monitoringStatus: current === SignalLifecycleState.ACTIVE ? "MONITORING_HEALTHY" : current,
        eventType: null
    };
}

export interface ReconcileSignalTransitionInput {
    activeSignalId: string | null;
    activeDirection: "CONFIRMED_LONG" | "CONFIRMED_SHORT" | null;
    activeVersion: number;
    activeCooldownRemainingMs: number;
    candidateDirection: "CONFIRMED_LONG" | "CONFIRMED_SHORT" | "NO_TRADE";
    isConfirmedStructuralReversal: boolean;
}

export interface ReconcileSignalTransitionResult {
    lifecycleDecision: SignalLifecycleDecision;
    supersedeActiveSignal: boolean;
    bypassCooldown: boolean;
    nextVersion: number;
    alertCategory: SignalAlertCategory;
    reason: string;
}

export function resolveCandidateTransition(input: ReconcileSignalTransitionInput): ReconcileSignalTransitionResult {
    const hasOppositeActive = input.activeDirection !== null &&
        input.candidateDirection !== "NO_TRADE" &&
        input.activeDirection !== input.candidateDirection;

    if (hasOppositeActive && !input.isConfirmedStructuralReversal) {
        return {
            lifecycleDecision: SignalLifecycleDecision.REJECTED,
            supersedeActiveSignal: false,
            bypassCooldown: false,
            nextVersion: Math.max(1, input.activeVersion),
            alertCategory: SignalAlertCategory.NORMAL_SIGNAL_UPDATE,
            reason: `Blocked by active opposite ${input.activeDirection} signal until invalidated/expired`
        };
    }

    if (hasOppositeActive && input.isConfirmedStructuralReversal) {
        return {
            lifecycleDecision: SignalLifecycleDecision.CONFIRMED,
            supersedeActiveSignal: true,
            bypassCooldown: true,
            nextVersion: Math.max(1, input.activeVersion) + 2,
            alertCategory: SignalAlertCategory.CONFIRMED_REVERSAL,
            reason: `Confirmed structural reversal supersedes prior ${input.activeDirection}`
        };
    }

    if (input.candidateDirection !== "NO_TRADE" && input.activeCooldownRemainingMs > 0) {
        if (input.isConfirmedStructuralReversal) {
            return {
                lifecycleDecision: SignalLifecycleDecision.CONFIRMED,
                supersedeActiveSignal: false,
                bypassCooldown: true,
                nextVersion: Math.max(1, input.activeVersion) + 1,
                alertCategory: SignalAlertCategory.CONFIRMED_REVERSAL,
                reason: "Confirmed structural reversal bypassed cooldown"
            };
        }
        return {
            lifecycleDecision: SignalLifecycleDecision.WAIT,
            supersedeActiveSignal: false,
            bypassCooldown: false,
            nextVersion: Math.max(1, input.activeVersion),
            alertCategory: SignalAlertCategory.NORMAL_SIGNAL_UPDATE,
            reason: "Signal cooldown active"
        };
    }

    if (input.candidateDirection !== "NO_TRADE") {
        return {
            lifecycleDecision: SignalLifecycleDecision.CONFIRMED,
            supersedeActiveSignal: false,
            bypassCooldown: false,
            nextVersion: Math.max(1, input.activeVersion) + 1,
            alertCategory: SignalAlertCategory.ENTRY_SIGNAL,
            reason: `Confirmed ${input.candidateDirection}`
        };
    }

    return {
        lifecycleDecision: input.activeDirection ? SignalLifecycleDecision.CONFIRMED : SignalLifecycleDecision.WAIT,
        supersedeActiveSignal: false,
        bypassCooldown: false,
        nextVersion: Math.max(1, input.activeVersion),
        alertCategory: SignalAlertCategory.NORMAL_SIGNAL_UPDATE,
        reason: input.activeDirection ? "Active signal retained during pullback" : "Awaiting setup confirmation"
    };
}

