/**
 * ReversalProtectionEngine & ProgressiveExitEngine.
 *
 * Key invariants:
 * - Differentiates 5 distinct reversal tiers (never panics on a healthy pullback).
 * - NO `tp1Completed` prerequisite for reversal-based risk reduction or SL tightening!
 * - Progressive exits default to configurable 25% / 25% / 50% runner.
 * - Executable partial qty is always computed against ACTUAL remaining size,
 *   respecting minQty, qtyStep, and minNotionalUsd, with safe fallback when too small to split.
 */

import { floorQtyToStep } from "../cryptoSigning.ts";
import type { ExchangeSymbolRules, PositionSide } from "../exchangeTypes.ts";
import {
    DEFAULT_SMART_ADAPTIVE_CONFIG,
    type ProfitGivebackSnapshot,
    type ProgressiveExitDecision,
    type ReversalAssessment,
    type ReversalSeverityTier,
    type RoiMetrics,
    type SmartAdaptiveConfig
} from "./types.ts";

export function assessReversalProtection(params: {
    side: PositionSide;
    markPrice: number;
    structuralInvalidationPrice: number | null;
    invalidationTriggeredByEngine: boolean;
    confirmedReversalAgainstPosition: boolean;
    earlyReversalWarningAgainstPosition: boolean;
    reversalRiskScore: number;
    trendStrengthScore: number;
    exhaustionProbabilityPct: number;
    adx14: number;
    emaAligned: boolean;
    mtfAlignedCount: number;
    totalMtfCount: number;
    currentRoiPct: number;
    momentumSlope: number;
}): ReversalAssessment {
    const isShort = params.side === "SHORT";
    const structBroken = params.structuralInvalidationPrice !== null &&
        params.structuralInvalidationPrice > 0 &&
        (isShort
            ? params.markPrice > params.structuralInvalidationPrice
            : params.markPrice < params.structuralInvalidationPrice);
    const mtfRatio = params.totalMtfCount > 0 ? params.mtfAlignedCount / params.totalMtfCount : 0.5;
    const revRisk = Math.max(0, Math.min(100, params.reversalRiskScore));
    const exh = Math.max(0, Math.min(100, params.exhaustionProbabilityPct));

    let tier: ReversalSeverityTier = "HEALTHY_PULLBACK";
    let confidencePct = 50;
    let shouldTightenSl = false;
    let shouldTightenTp = false;
    let shouldPartialReduce = false;
    let shouldFullExit = false;
    let recommendedReducePct = 0;
    let rationale = "Healthy pullback / intact trend structure.";

    if (params.invalidationTriggeredByEngine || (params.confirmedReversalAgainstPosition && (structBroken || revRisk >= 75))) {
        tier = "CONFIRMED_REVERSAL";
        confidencePct = Math.min(98, Math.max(78, revRisk));
        shouldTightenSl = true;
        shouldTightenTp = true;
        shouldPartialReduce = true;
        shouldFullExit = true;
        recommendedReducePct = 100;
        rationale = params.invalidationTriggeredByEngine
            ? "Structural trade invalidation confirmed — full reduce-only exit required."
            : "Confirmed reversal against position with structural confirmation.";
    } else if (exh >= 78 && (revRisk >= 68 || (!params.emaAligned && params.momentumSlope < -4))) {
        tier = "TREND_EXHAUSTION";
        confidencePct = Math.min(92, Math.max(70, exh));
        shouldTightenSl = true;
        shouldTightenTp = true;
        shouldPartialReduce = true;
        shouldFullExit = params.currentRoiPct >= 15 && revRisk >= 78 && mtfRatio <= 0.34;
        recommendedReducePct = shouldFullExit ? 100 : 50;
        rationale = `Trend exhaustion (${exh.toFixed(0)}%) with reversal risk ${revRisk.toFixed(0)}% — lock gains and cut exposure.`;
    } else if (params.earlyReversalWarningAgainstPosition || revRisk >= 56 || (structBroken && !params.emaAligned)) {
        tier = "REVERSAL_WARNING";
        confidencePct = Math.min(88, Math.max(58, revRisk));
        shouldTightenSl = true;
        shouldTightenTp = true;
        // NO tp1Completed gate! Allow pre-TP1 defensive reduction when in meaningful profit or sharp deterioration
        shouldPartialReduce = params.currentRoiPct >= 18 || (revRisk >= 68 && !params.emaAligned);
        recommendedReducePct = params.currentRoiPct >= 30 ? 35 : 25;
        rationale = `Early reversal warning (risk=${revRisk.toFixed(0)}%, MTF=${params.mtfAlignedCount}/${params.totalMtfCount}) — tighten SL/TP and protect capital.`;
    } else if (!params.emaAligned || params.adx14 < 19 || revRisk >= 40 || params.momentumSlope < -3 || mtfRatio < 0.5) {
        tier = "EARLY_WEAKENING";
        confidencePct = Math.min(75, Math.max(45, 100 - params.trendStrengthScore * 0.5));
        shouldTightenSl = params.currentRoiPct >= 10;
        shouldTightenTp = true;
        shouldPartialReduce = false;
        rationale = `Momentum weakening (ADX=${params.adx14.toFixed(1)}, EMA aligned=${params.emaAligned}) — hold but stop expanding TP and tighten defensively.`;
    } else {
        tier = "HEALTHY_PULLBACK";
        confidencePct = Math.min(90, Math.max(55, params.trendStrengthScore));
        rationale = `Trend intact (strength=${params.trendStrengthScore.toFixed(0)}, revRisk=${revRisk.toFixed(0)}%) — allow normal breathing room.`;
    }

    return {
        tier,
        confidencePct: Math.round(confidencePct),
        shouldTightenSl,
        shouldTightenTp,
        shouldPartialReduce,
        shouldFullExit,
        recommendedReducePct,
        rationale
    };
}

function checkOrderPrecision(
    rawQty: number,
    remainingQty: number,
    markPrice: number,
    rules: ExchangeSymbolRules,
    isFullIntent: boolean
): { executableQty: number; valid: boolean; tooSmallToSplit: boolean } {
    const qty = floorQtyToStep(Math.min(rawQty, remainingQty), rules.qtyStep);
    const remAfter = Math.max(0, remainingQty - qty);
    const minOk = qty >= rules.minQty;
    const notionalOk = rules.minNotionalUsd <= 0 || markPrice <= 0 || isFullIntent || qty * markPrice >= rules.minNotionalUsd;
    const remainderOk = isFullIntent || remAfter <= 0 || remAfter >= rules.minQty;
    const valid = minOk && notionalOk && remainderOk;
    const tooSmallToSplit = !isFullIntent && (!minOk || !notionalOk || !remainderOk);
    return { executableQty: valid ? qty : 0, valid, tooSmallToSplit };
}

export function evaluateProgressiveExit(params: {
    originalQty: number;
    remainingQty: number;
    markPrice: number;
    rules: ExchangeSymbolRules;
    tp1Completed: boolean;
    tp2Completed: boolean;
    tp3Completed: boolean;
    tp1Reached: boolean;
    tp2Reached: boolean;
    tp3Reached: boolean;
    roi: RoiMetrics;
    giveback: ProfitGivebackSnapshot;
    reversal: ReversalAssessment;
    trendStrengthScore: number;
    hasStrongObstacleAhead: boolean;
    configuredTp1Pct?: number;
    configuredTp2Pct?: number;
    configuredTp3Pct?: number;
    configuredRunnerPct?: number;
    config?: Partial<SmartAdaptiveConfig>;
}): ProgressiveExitDecision {
    const cfg = { ...DEFAULT_SMART_ADAPTIVE_CONFIG, ...(params.config ?? {}) };
    const none: ProgressiveExitDecision = {
        shouldExit: false,
        exitType: "NONE",
        targetClosePctOfRemaining: 0,
        targetClosePctOfOriginal: 0,
        requestedQty: 0,
        remainingAfterQty: params.remainingQty,
        tooSmallToSplit: false,
        fallbackAction: "NONE",
        rationale: "No exit trigger active."
    };

    if (!Number.isFinite(params.remainingQty) || params.remainingQty <= 0) {
        return none;
    }

    // 1. Confirmed reversal / invalidation / exhaustion full exit (no tp1Completed gate!)
    if (params.reversal.shouldFullExit) {
        const fullQty = floorQtyToStep(params.remainingQty, params.rules.qtyStep);
        if (fullQty >= params.rules.minQty) {
            return {
                shouldExit: true,
                exitType: "FULL_EXIT",
                targetClosePctOfRemaining: 100,
                targetClosePctOfOriginal: params.originalQty > 0 ? Math.min(100, (fullQty / params.originalQty) * 100) : 100,
                requestedQty: fullQty,
                remainingAfterQty: Math.max(0, params.remainingQty - fullQty),
                tooSmallToSplit: false,
                fallbackAction: "NONE",
                rationale: params.reversal.rationale
            };
        }
    }

    // Normalize split percentages (default 25 / 25 / 50 runner when unspecified)
    const rawTp1 = Math.max(0, params.configuredTp1Pct ?? cfg.defaultTp1Pct);
    const rawTp2 = Math.max(0, params.configuredTp2Pct ?? cfg.defaultTp2Pct);
    const rawTp3 = Math.max(0, params.configuredTp3Pct ?? 0);
    const rawRunner = Math.max(0, params.configuredRunnerPct ?? cfg.defaultRunnerPct);
    const sum = rawTp1 + rawTp2 + rawTp3 + rawRunner;
    const scale = sum > 100 ? 100 / sum : 1;
    const tp1Pct = rawTp1 * scale;
    const tp2Pct = rawTp2 * scale;
    const tp3Pct = rawTp3 * scale;

    // 2. Profit giveback protection (never on isolated dip alone — requires reversal/weakening signal in giveback.response)
    if (params.giveback.response === "RECOMMEND_PARTIAL_PROTECT" && params.roi.currentRoiPct >= 5) {
        const closePctOfRem = params.reversal.tier === "TREND_EXHAUSTION" ? 50 : 35;
        const targetRaw = params.remainingQty * (closePctOfRem / 100);
        const check = checkOrderPrecision(targetRaw, params.remainingQty, params.markPrice, params.rules, false);
        if (check.valid) {
            return {
                shouldExit: true,
                exitType: "GIVEBACK_PARTIAL",
                targetClosePctOfRemaining: closePctOfRem,
                targetClosePctOfOriginal: params.originalQty > 0 ? (check.executableQty / params.originalQty) * 100 : closePctOfRem,
                requestedQty: check.executableQty,
                remainingAfterQty: params.remainingQty - check.executableQty,
                tooSmallToSplit: false,
                fallbackAction: "NONE",
                rationale: params.giveback.rationale
            };
        }
        return {
            ...none,
            tooSmallToSplit: check.tooSmallToSplit,
            fallbackAction: params.reversal.tier === "TREND_EXHAUSTION" ? "FULL_EXIT" : "TIGHTEN_SL",
            rationale: `${params.giveback.rationale} Position too small to split safely — fallback to ${params.reversal.tier === "TREND_EXHAUSTION" ? "FULL_EXIT" : "TIGHTEN_SL"}.`
        };
    }

    // 3. Pre-TP1 or post-TP1 Reversal/Exhaustion partial risk reduction (NO tp1Completed gate!)
    if (params.reversal.shouldPartialReduce && params.reversal.recommendedReducePct > 0 && params.reversal.recommendedReducePct < 100) {
        const reducePctOfRem = params.reversal.recommendedReducePct;
        const targetRaw = params.remainingQty * (reducePctOfRem / 100);
        const check = checkOrderPrecision(targetRaw, params.remainingQty, params.markPrice, params.rules, false);
        if (check.valid) {
            return {
                shouldExit: true,
                exitType: "REVERSAL_PARTIAL",
                targetClosePctOfRemaining: reducePctOfRem,
                targetClosePctOfOriginal: params.originalQty > 0 ? (check.executableQty / params.originalQty) * 100 : reducePctOfRem,
                requestedQty: check.executableQty,
                remainingAfterQty: params.remainingQty - check.executableQty,
                tooSmallToSplit: false,
                fallbackAction: "NONE",
                rationale: params.reversal.rationale
            };
        }
        return {
            ...none,
            tooSmallToSplit: check.tooSmallToSplit,
            fallbackAction: "TIGHTEN_SL",
            rationale: `${params.reversal.rationale} Position too small to split — tighten SL instead.`
        };
    }

    // 4. ROI checkpoint protection booking (solves the high-leverage +30% ROI < 1.25R gap!)
    if (params.roi.newlyTriggeredCheckpoint !== null && params.roi.newlyTriggeredCheckpoint >= 30) {
        const cp = params.roi.newlyTriggeredCheckpoint;
        const strongUnobstructed = params.trendStrengthScore >= 72 &&
            params.reversal.tier === "HEALTHY_PULLBACK" &&
            !params.hasStrongObstacleAhead;
        // On +30% ROI in a strong healthy trend, we prefer SL/BE protection rather than killing upside prematurely.
        // At +50%+ OR when trend weakens/faces obstacle at +30%, book a disciplined slice of remaining size!
        if (cp >= 50 || !strongUnobstructed) {
            const pctOfRemaining = cp >= 150 ? 35 : (cp >= 100 ? 30 : (cp >= 50 ? 25 : Math.max(20, Math.min(30, tp1Pct || 25))));
            const targetRaw = params.remainingQty * (pctOfRemaining / 100);
            const check = checkOrderPrecision(targetRaw, params.remainingQty, params.markPrice, params.rules, false);
            if (check.valid) {
                return {
                    shouldExit: true,
                    exitType: "ROI_CHECKPOINT",
                    targetClosePctOfRemaining: pctOfRemaining,
                    targetClosePctOfOriginal: params.originalQty > 0 ? (check.executableQty / params.originalQty) * 100 : pctOfRemaining,
                    requestedQty: check.executableQty,
                    remainingAfterQty: params.remainingQty - check.executableQty,
                    tooSmallToSplit: false,
                    fallbackAction: "NONE",
                    rationale: `ROI checkpoint +${cp}% reached (${params.roi.currentRoiPct.toFixed(1)}% net ROI) — booking ${pctOfRemaining}% of remaining size to protect gains.`
                };
            }
            return {
                ...none,
                tooSmallToSplit: check.tooSmallToSplit,
                fallbackAction: "TIGHTEN_SL",
                rationale: `ROI checkpoint +${cp}% reached, but position too small to split — protecting via Profit-Lock SL.`
            };
        }
    }

    // 5. Progressive TP1 / TP2 / TP3 based on actual remaining size
    if (!params.tp1Completed && params.tp1Reached && tp1Pct > 0) {
        const targetRaw = params.remainingQty * (tp1Pct / 100);
        const check = checkOrderPrecision(targetRaw, params.remainingQty, params.markPrice, params.rules, false);
        if (check.valid) {
            return {
                shouldExit: true,
                exitType: "TP1",
                targetClosePctOfRemaining: tp1Pct,
                targetClosePctOfOriginal: params.originalQty > 0 ? (check.executableQty / params.originalQty) * 100 : tp1Pct,
                requestedQty: check.executableQty,
                remainingAfterQty: params.remainingQty - check.executableQty,
                tooSmallToSplit: false,
                fallbackAction: "NONE",
                rationale: `TP1 reached — closing ${tp1Pct.toFixed(0)}% of remaining size.`
            };
        }
        return {
            ...none,
            tooSmallToSplit: check.tooSmallToSplit,
            fallbackAction: "TIGHTEN_SL",
            rationale: "TP1 reached but remaining qty is too small to split — tighten SL to Break-Even/Profit-Lock."
        };
    }

    if (params.tp1Completed && !params.tp2Completed && params.tp2Reached && tp2Pct > 0) {
        // Compute remaining-size fraction proportional to TP2 vs (TP2 + TP3 + Runner)
        const remainingBucketSum = Math.max(tp2Pct, tp2Pct + tp3Pct + rawRunner * scale);
        const pctOfRemaining = Math.min(80, (tp2Pct / remainingBucketSum) * 100);
        const targetRaw = params.remainingQty * (pctOfRemaining / 100);
        const check = checkOrderPrecision(targetRaw, params.remainingQty, params.markPrice, params.rules, false);
        if (check.valid) {
            return {
                shouldExit: true,
                exitType: "TP2",
                targetClosePctOfRemaining: pctOfRemaining,
                targetClosePctOfOriginal: params.originalQty > 0 ? (check.executableQty / params.originalQty) * 100 : tp2Pct,
                requestedQty: check.executableQty,
                remainingAfterQty: params.remainingQty - check.executableQty,
                tooSmallToSplit: false,
                fallbackAction: "NONE",
                rationale: `TP2 reached — closing ${pctOfRemaining.toFixed(0)}% of remaining size.`
            };
        }
        return {
            ...none,
            tooSmallToSplit: check.tooSmallToSplit,
            fallbackAction: "TIGHTEN_SL",
            rationale: "TP2 reached but remaining qty is too small to split — tighten trailing SL."
        };
    }

    if (params.tp2Completed && !params.tp3Completed && params.tp3Reached && tp3Pct > 0) {
        const remainingBucketSum = Math.max(tp3Pct, tp3Pct + rawRunner * scale);
        const pctOfRemaining = Math.min(80, (tp3Pct / remainingBucketSum) * 100);
        const targetRaw = params.remainingQty * (pctOfRemaining / 100);
        const check = checkOrderPrecision(targetRaw, params.remainingQty, params.markPrice, params.rules, false);
        if (check.valid) {
            return {
                shouldExit: true,
                exitType: "TP3",
                targetClosePctOfRemaining: pctOfRemaining,
                targetClosePctOfOriginal: params.originalQty > 0 ? (check.executableQty / params.originalQty) * 100 : tp3Pct,
                requestedQty: check.executableQty,
                remainingAfterQty: params.remainingQty - check.executableQty,
                tooSmallToSplit: false,
                fallbackAction: "NONE",
                rationale: `TP3 reached — closing ${pctOfRemaining.toFixed(0)}% of remaining size.`
            };
        }
    }

    return none;
}
