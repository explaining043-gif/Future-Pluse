/**
 * Two-Stage Entry Intelligence & Chase Protection Engine.
 *
 * Wraps existing engine / adaptive strategy outputs (ORION, ATLAS, TRITON, Adaptive MTF)
 * without duplicating indicator math or modifying existing engine logic.
 *
 * Stage 1: WATCH -> EARLY_OPPORTUNITY (non-intrusive early alert, never bypasses Risk Firewall)
 * Stage 2: CONFIRMED_OPPORTUNITY (strictly requires Risk Firewall approval & valid chase R:R)
 * Rejections and chase-extended setups are surfaced honestly with reasons.
 */

import type {
    ChaseProtectionAssessment,
    ChaseRecommendation,
    EarlyAlertLifecycle,
    EntryEvaluationInput,
    EntryStrategyMode,
    EntryTriggerType,
    OpportunityStage,
    TwoStageEntryAssessment
} from "./types.ts";

const DEFAULT_MAX_ALERT_AGE_MS = 30 * 60 * 1000; // 30 min
const DEFAULT_MAX_CHASE_ATR = 0.85;
const DEFAULT_MIN_NET_RR = 1.5;

export function selectEntryStrategyMode(input: {
    inPullbackZone: boolean;
    breakoutConfirmed: boolean;
    retestHeld: boolean;
    trendStrengthScore: number;
    reversalRiskScore: number;
}): { mode: EntryStrategyMode; trigger: EntryTriggerType } {
    if (input.breakoutConfirmed && input.retestHeld) {
        return { mode: "CONFIRMATION_ENTRY", trigger: "BREAKOUT_RETEST" };
    }
    if (input.inPullbackZone && input.reversalRiskScore < 50) {
        return { mode: "PULLBACK_ENTRY", trigger: "PULLBACK" };
    }
    if (input.breakoutConfirmed && input.trendStrengthScore >= 68 && input.reversalRiskScore < 45) {
        return { mode: "EARLY_ENTRY", trigger: "BREAKOUT" };
    }
    return { mode: "CONFIRMATION_ENTRY", trigger: "MOMENTUM_CONFIRMATION" };
}

export function evaluateChaseProtection(input: {
    side: EntryEvaluationInput["side"];
    currentPrice: number;
    idealEntryPrice: number;
    stopLossPrice: number;
    takeProfit1Price: number;
    atr: number;
    maxChaseAtr?: number;
    minNetRr?: number;
}): ChaseProtectionAssessment {
    const maxChaseAtr = input.maxChaseAtr ?? DEFAULT_MAX_CHASE_ATR;
    const minNetRr = input.minNetRr ?? DEFAULT_MIN_NET_RR;

    if (
        !Number.isFinite(input.currentPrice) || input.currentPrice <= 0 ||
        !Number.isFinite(input.idealEntryPrice) || input.idealEntryPrice <= 0 ||
        !Number.isFinite(input.stopLossPrice) || input.stopLossPrice <= 0 ||
        !Number.isFinite(input.takeProfit1Price) || input.takeProfit1Price <= 0
    ) {
        return {
            distanceFromIdealPrice: 0,
            distanceInAtr: 0,
            distancePct: 0,
            recalculatedRr: 0,
            stopDistancePct: 0,
            isExtended: true,
            recommendation: "EXPIRE",
            reason: "Invalid price inputs for chase protection calculation."
        };
    }

    const isLong = input.side === "LONG";
    // Positive adverseChase means price already ran away in trade direction (worse entry)
    const adverseMove = isLong
        ? input.currentPrice - input.idealEntryPrice
        : input.idealEntryPrice - input.currentPrice;
    const distanceFromIdealPrice = Math.max(0, adverseMove);
    const distancePct = (distanceFromIdealPrice / input.idealEntryPrice) * 100;
    const safeAtr = input.atr > 0 ? input.atr : input.idealEntryPrice * 0.008;
    const distanceInAtr = distanceFromIdealPrice / safeAtr;

    const currentRisk = isLong
        ? input.currentPrice - input.stopLossPrice
        : input.stopLossPrice - input.currentPrice;
    const currentReward = isLong
        ? input.takeProfit1Price - input.currentPrice
        : input.currentPrice - input.takeProfit1Price;

    const stopDistancePct = currentRisk > 0 ? (currentRisk / input.currentPrice) * 100 : 0;
    const recalculatedRr = currentRisk > 0 && currentReward > 0 ? currentReward / currentRisk : 0;

    let recommendation: ChaseRecommendation = "ENTER";
    let isExtended = false;
    let reason = `Entry within ${distanceInAtr.toFixed(2)} ATR of plan with R:R ${recalculatedRr.toFixed(2)}.`;

    if (currentRisk <= 0 || currentReward <= 0) {
        recommendation = "EXPIRE";
        isExtended = true;
        reason = currentRisk <= 0
            ? "Stop-loss already crossed by live price — setup expired."
            : "TP1 already reached or passed — do not chase.";
    } else if (distanceInAtr > maxChaseAtr * 1.6 || recalculatedRr < minNetRr * 0.75) {
        recommendation = "EXPIRE";
        isExtended = true;
        reason = `Price extended ${distanceInAtr.toFixed(2)} ATR beyond ideal entry (R:R dropped to ${recalculatedRr.toFixed(2)}) — expire setup.`;
    } else if (distanceInAtr > maxChaseAtr || recalculatedRr < minNetRr) {
        recommendation = "WAIT";
        isExtended = true;
        reason = `Chasing risk: ${distanceInAtr.toFixed(2)} ATR past ideal entry (recalculated R:R ${recalculatedRr.toFixed(2)} < ${minNetRr.toFixed(2)}) — wait for pullback.`;
    }

    return {
        distanceFromIdealPrice,
        distanceInAtr: Number(distanceInAtr.toFixed(3)),
        distancePct: Number(distancePct.toFixed(3)),
        recalculatedRr: Number(recalculatedRr.toFixed(3)),
        stopDistancePct: Number(stopDistancePct.toFixed(3)),
        isExtended,
        recommendation,
        reason
    };
}

export function buildEntryAlertDedupeKey(input: {
    exchange: string;
    symbol: string;
    timeframe: string;
    side: string;
    idealEntryPrice: number;
    bucketMs: number;
}): string {
    const bucket = Math.floor(input.bucketMs / (15 * 60 * 1000));
    const roundedPrice = Number.isFinite(input.idealEntryPrice)
        ? input.idealEntryPrice.toPrecision(4)
        : "0";
    return `${input.exchange}:${input.symbol.toUpperCase()}:${input.timeframe}:${input.side}:${roundedPrice}:${bucket}`;
}

export function evaluateTwoStageEntry(input: EntryEvaluationInput): TwoStageEntryAssessment {
    const maxAgeMs = input.maxAlertAgeMs ?? DEFAULT_MAX_ALERT_AGE_MS;
    const { mode, trigger } = selectEntryStrategyMode({
        inPullbackZone: input.inPullbackZone,
        breakoutConfirmed: input.breakoutConfirmed,
        retestHeld: input.retestHeld,
        trendStrengthScore: input.trendStrengthScore,
        reversalRiskScore: input.reversalRiskScore
    });

    const chase = evaluateChaseProtection({
        side: input.side,
        currentPrice: input.currentPrice,
        idealEntryPrice: input.idealEntryPrice,
        stopLossPrice: input.stopLossPrice,
        takeProfit1Price: input.takeProfit1Price,
        atr: input.atr,
        maxChaseAtr: input.maxChaseAtr,
        minNetRr: input.minNetRr
    });

    const rejectionReasons: string[] = [...(input.riskFirewallReasons ?? [])];
    const mtfRatio = input.totalMtfCount > 0 ? input.mtfAlignedCount / input.totalMtfCount : 0;
    const alertAgeMs = input.alertCreatedAtMs !== undefined ? Math.max(0, input.nowMs - input.alertCreatedAtMs) : 0;
    const ageExpired = input.alertCreatedAtMs !== undefined && alertAgeMs > maxAgeMs;

    const invalidatedByPrice = input.side === "LONG"
        ? input.currentPrice <= input.stopLossPrice
        : input.currentPrice >= input.stopLossPrice;

    let stage: OpportunityStage = "WATCH";
    let earlyAlertLifecycle: EarlyAlertLifecycle = input.previousLifecycle ?? "ACTIVE";
    let rationale = "";

    if (invalidatedByPrice || input.reversalRiskScore >= 75) {
        stage = "REJECTED";
        earlyAlertLifecycle = "INVALIDATED";
        rejectionReasons.push(
            invalidatedByPrice
                ? "Live price breached structural invalidation / stop-loss."
                : `High reversal risk (${input.reversalRiskScore.toFixed(0)}%) invalidates entry.`
        );
        rationale = rejectionReasons[rejectionReasons.length - 1];
    } else if (ageExpired || chase.recommendation === "EXPIRE") {
        stage = "REJECTED";
        earlyAlertLifecycle = "EXPIRED";
        rejectionReasons.push(ageExpired ? "Early opportunity alert expired by time window." : chase.reason);
        rationale = rejectionReasons[rejectionReasons.length - 1];
    } else if (!input.riskFirewallApproved) {
        if (input.confidenceScore >= 60 && input.trendStrengthScore >= 58 && input.reversalRiskScore < 55) {
            stage = "EARLY_OPPORTUNITY";
            earlyAlertLifecycle = input.reversalRiskScore >= 42 ? "WEAKENED" : input.previousLifecycle ? "UPDATED" : "ACTIVE";
            rationale = `Early ${mode.toLowerCase()} forming (${trigger}), awaiting full Risk Firewall confirmation.`;
        } else {
            stage = "REJECTED";
            earlyAlertLifecycle = "WEAKENED";
            if (rejectionReasons.length === 0) {
                rejectionReasons.push("Risk Firewall declined setup.");
            }
            rationale = rejectionReasons[0];
        }
    } else if (chase.recommendation === "WAIT") {
        stage = "EARLY_OPPORTUNITY";
        earlyAlertLifecycle = "UPDATED";
        rationale = `Valid setup, chase protection active: ${chase.reason}`;
    } else if (
        input.confidenceScore >= 72 &&
        input.volumeExpansionRatio >= 1.0 &&
        mtfRatio >= 0.5 &&
        chase.recommendation === "ENTER"
    ) {
        stage = "CONFIRMED_OPPORTUNITY";
        earlyAlertLifecycle = input.previousLifecycle ? "UPDATED" : "ACTIVE";
        rationale = `Confirmed ${mode} via ${trigger} (strength ${input.confidenceScore.toFixed(0)}%, R:R ${chase.recalculatedRr.toFixed(2)}, ${chase.distanceInAtr.toFixed(2)} ATR from ideal).`;
    } else if (input.confidenceScore >= 58 && input.reversalRiskScore < 55) {
        stage = "EARLY_OPPORTUNITY";
        earlyAlertLifecycle = input.reversalRiskScore >= 45 ? "WEAKENED" : "ACTIVE";
        rationale = `Stage-1 early alert (${trigger}): strength ${input.confidenceScore.toFixed(0)}%, waiting for stronger volume/MTF confirmation.`;
    } else {
        stage = "WATCH";
        earlyAlertLifecycle = input.previousLifecycle ? "WEAKENED" : "ACTIVE";
        rationale = `Monitoring setup on watchlist (strength ${input.confidenceScore.toFixed(0)}%, MTF ${input.mtfAlignedCount}/${input.totalMtfCount}).`;
    }

    return {
        symbol: input.symbol.toUpperCase(),
        exchange: input.exchange,
        timeframe: input.timeframe,
        side: input.side,
        strategyMode: mode,
        triggerType: trigger,
        stage,
        earlyAlertLifecycle,
        dedupeKey: buildEntryAlertDedupeKey({
            exchange: input.exchange,
            symbol: input.symbol,
            timeframe: input.timeframe,
            side: input.side,
            idealEntryPrice: input.idealEntryPrice,
            bucketMs: input.nowMs
        }),
        chase,
        confidenceScore: Math.round(Math.max(0, Math.min(100, input.confidenceScore))),
        rationale,
        invalidationPrice: input.stopLossPrice,
        rejectionReasons,
        evaluatedAtMs: input.nowMs
    };
}
