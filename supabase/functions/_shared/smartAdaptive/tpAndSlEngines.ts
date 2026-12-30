/**
 * AdaptiveTpEngine & AdaptiveSlEngine.
 *
 * TP rules:
 * - Expands when trend is strong & unobstructed
 * - Tightens when momentum weakens, obstacle appears, or reversal risk rises
 * - Uses hysteresis so exchange TP isn't churned on market noise
 * - Never places TP on the wrong side of mark price
 *
 * SL rules:
 * - NEVER installs initial SL from unreliable/synthetic candles
 * - Supports fee-aware Break-Even, Profit Lock floor, ATR/Swing/Hybrid trailing
 * - Strictly monotonic (LONG SL only moves UP, SHORT SL only moves DOWN)
 * - Uses hysteresis and never moves SL inside the live mark price
 */

import { roundPriceToTick } from "../cryptoSigning.ts";
import type { ExchangeSymbolRules, PositionSide } from "../exchangeTypes.ts";
import {
    DEFAULT_SMART_ADAPTIVE_CONFIG,
    type AdaptiveSlDecision,
    type AdaptiveTpDecision,
    type ProfitGivebackSnapshot,
    type ReversalAssessment,
    type RoiMetrics,
    type SmartAdaptiveConfig
} from "./types.ts";

export function evaluateAdaptiveTp(params: {
    side: PositionSide;
    entryPrice: number;
    markPrice: number;
    currentExchangeTp: number | null;
    baseTargetTp: number;
    atr14: number;
    trendStrengthScore: number;
    emaAligned: boolean;
    hasStrongObstacleAhead: boolean;
    reversal: ReversalAssessment;
    rules: ExchangeSymbolRules;
    config?: Partial<SmartAdaptiveConfig>;
}): AdaptiveTpDecision {
    const cfg = { ...DEFAULT_SMART_ADAPTIVE_CONFIG, ...(params.config ?? {}) };
    const isShort = params.side === "SHORT";
    const safeAtr = Math.max(params.atr14, params.markPrice * 0.0025);
    const minGap = Math.max(params.rules.tickSize * 3, safeAtr * 0.3, params.markPrice * 0.002);
    const hysteresis = Math.max(params.rules.tickSize * 3, safeAtr * cfg.tpHysteresisAtrMult, params.markPrice * 0.002);

    let candidate = params.baseTargetTp;
    let tpMode: AdaptiveTpDecision["tpMode"] = "HOLD";
    let rationale = "Maintaining current adaptive TP.";

    // Strong intact trend: expand TP further out
    if (
        params.emaAligned &&
        params.trendStrengthScore >= 72 &&
        params.reversal.tier === "HEALTHY_PULLBACK" &&
        !params.hasStrongObstacleAhead
    ) {
        const expansionMult = params.trendStrengthScore >= 85 ? 1.35 : 0.85;
        const expanded = isShort
            ? Math.min(candidate, params.markPrice - safeAtr * (1.8 + expansionMult))
            : Math.max(candidate, params.markPrice + safeAtr * (1.8 + expansionMult));
        candidate = Math.max(params.markPrice * 0.05, expanded);
        tpMode = "EXPAND";
        rationale = `Strong trend (score=${params.trendStrengthScore.toFixed(0)}) — expanding TP to capture continuation.`;
    } else if (params.reversal.shouldTightenTp || params.hasStrongObstacleAhead) {
        // Weakening / obstacle / reversal risk: tighten TP closer to protect profit
        const tightenAtrMult = params.reversal.tier === "TREND_EXHAUSTION" || params.reversal.tier === "REVERSAL_WARNING"
            ? 0.9
            : 1.5;
        const tightened = isShort
            ? Math.max(candidate, params.markPrice - safeAtr * tightenAtrMult)
            : Math.min(candidate, params.markPrice + safeAtr * tightenAtrMult);
        candidate = tightened;
        tpMode = "TIGHTEN";
        rationale = params.hasStrongObstacleAhead
            ? "Strong structural obstacle ahead — tightening TP ahead of zone."
            : `${params.reversal.tier} — tightening TP to realistic target.`;
    }

    const rounded = roundPriceToTick(candidate, params.rules.tickSize, isShort ? "CEIL" : "FLOOR");
    const onProfitSide = isShort
        ? rounded < params.markPrice - minGap
        : rounded > params.markPrice + minGap;

    if (!onProfitSide || !Number.isFinite(rounded) || rounded <= 0) {
        return {
            shouldUpdateExchangeTp: false,
            targetTp: params.currentExchangeTp,
            tpMode: "HOLD",
            rationale: "Candidate TP too close to mark price — holding existing TP."
        };
    }

    const tpMissing = params.currentExchangeTp === null || params.currentExchangeTp <= 0;
    if (tpMissing) {
        return {
            shouldUpdateExchangeTp: true,
            targetTp: rounded,
            tpMode: "INITIAL_SET",
            rationale: `Installing initial adaptive TP at ${rounded}.`
        };
    }

    const delta = Math.abs(rounded - params.currentExchangeTp!);
    if (delta >= hysteresis) {
        // Avoid loosening TP during weakening/reversal states
        if (tpMode === "TIGHTEN") {
            const isActuallyTighter = isShort
                ? rounded > params.currentExchangeTp!
                : rounded < params.currentExchangeTp!;
            if (!isActuallyTighter) {
                return {
                    shouldUpdateExchangeTp: false,
                    targetTp: params.currentExchangeTp,
                    tpMode: "HOLD",
                    rationale: "Refusing to widen TP during weakening/reversal conditions."
                };
            }
        }
        return {
            shouldUpdateExchangeTp: true,
            targetTp: rounded,
            tpMode: tpMode === "HOLD" ? "TIGHTEN" : tpMode,
            rationale
        };
    }

    return {
        shouldUpdateExchangeTp: false,
        targetTp: params.currentExchangeTp,
        tpMode: "HOLD",
        rationale: "TP shift within hysteresis band — avoiding unnecessary order churn."
    };
}

export function evaluateAdaptiveSl(params: {
    side: PositionSide;
    entryPrice: number;
    markPrice: number;
    currentExchangeSl: number | null;
    desiredInitialSl: number | null;
    netBreakEvenPrice: number;
    breakEvenAlreadyActive: boolean;
    breakEvenTriggered: boolean;
    trailingMode: "ATR" | "SWING" | "HYBRID";
    atr14: number;
    swingTrailingCandidate: number | null;
    peakFavorablePrice: number;
    roi: RoiMetrics;
    giveback: ProfitGivebackSnapshot;
    reversal: ReversalAssessment;
    trendStrengthScore: number;
    emaAligned: boolean;
    isDataReliable: boolean;
    rules: ExchangeSymbolRules;
    config?: Partial<SmartAdaptiveConfig>;
}): AdaptiveSlDecision {
    const cfg = { ...DEFAULT_SMART_ADAPTIVE_CONFIG, ...(params.config ?? {}) };
    const isShort = params.side === "SHORT";
    const safeAtr = Math.max(params.atr14, params.markPrice * 0.0025);
    const minSlGap = Math.max(params.rules.tickSize * 3, safeAtr * 0.35, params.markPrice * 0.0025);
    const hysteresis = Math.max(params.rules.tickSize * 2, safeAtr * cfg.slHysteresisAtrMult);

    const isOnSafeSideOfMark = (sl: number): boolean =>
        Number.isFinite(sl) && sl > 0 && (isShort ? sl >= params.markPrice + minSlGap : sl <= params.markPrice - minSlGap);

    const isStrictlyTighter = (candidate: number, current: number | null): boolean => {
        if (current === null || !Number.isFinite(current) || current <= 0) return true;
        return isShort ? candidate < current - hysteresis : candidate > current + hysteresis;
    };

    const isAlreadyProfitProtected = (current: number | null): boolean => {
        if (current === null || current <= 0) return false;
        return isShort ? current <= params.netBreakEvenPrice : current >= params.netBreakEvenPrice;
    };

    // 1. Initial protective SL when missing on exchange
    if (params.currentExchangeSl === null || params.currentExchangeSl <= 0) {
        if (!params.isDataReliable) {
            return {
                shouldUpdateExchangeSl: false,
                targetSl: null,
                slMode: "NONE",
                profitLockActive: false,
                rationale: "Market data unreliable (synthetic fallback blocked) — cannot safely compute initial SL."
            };
        }
        const rawInitial = params.desiredInitialSl && params.desiredInitialSl > 0
            ? params.desiredInitialSl
            : (isShort ? params.markPrice + safeAtr * 1.5 : Math.max(params.markPrice * 0.5, params.markPrice - safeAtr * 1.5));
        const safeInitial = isOnSafeSideOfMark(rawInitial)
            ? rawInitial
            : (isShort ? params.markPrice + Math.max(minSlGap, safeAtr * 1.4) : Math.max(params.markPrice * 0.5, params.markPrice - Math.max(minSlGap, safeAtr * 1.4)));
        const rounded = roundPriceToTick(safeInitial, params.rules.tickSize, isShort ? "CEIL" : "FLOOR");
        return {
            shouldUpdateExchangeSl: isOnSafeSideOfMark(rounded),
            targetSl: rounded,
            slMode: "INITIAL_SL",
            profitLockActive: false,
            rationale: `Installing verified initial protective SL at ${rounded}.`
        };
    }

    const profitLockAlready = isAlreadyProfitProtected(params.currentExchangeSl);
    if (!params.isDataReliable) {
        return {
            shouldUpdateExchangeSl: false,
            targetSl: params.currentExchangeSl,
            slMode: "NONE",
            profitLockActive: profitLockAlready,
            rationale: "Market data unreliable — preserving existing exchange SL."
        };
    }

    // 2. Gather candidate tighter SLs (Profit Lock, Break-Even, ATR/Swing/Hybrid, Reversal tighten)
    const candidates: Array<{ price: number; mode: AdaptiveSlDecision["slMode"]; rationale: string }> = [];

    // 2a. Peak Profit Lock Floor (activates at >= +30% ROI or giveback pressure when in profit!)
    const peakMove = Math.max(0, isShort ? (params.entryPrice - params.peakFavorablePrice) : (params.peakFavorablePrice - params.entryPrice));
    const profitLockEligible =
        params.giveback.maxAchievedRoiPct >= 30 ||
        (params.giveback.maxAchievedRoiPct >= 20 && params.reversal.shouldTightenSl) ||
        params.giveback.response === "LOCK_PROFIT" ||
        params.giveback.response === "RECOMMEND_PARTIAL_PROTECT";

    if (profitLockEligible && peakMove > 0) {
        const lockFraction =
            params.reversal.tier === "TREND_EXHAUSTION" || params.reversal.tier === "REVERSAL_WARNING"
                ? 0.72
                : (params.giveback.response === "LOCK_PROFIT" ? 0.60 : (params.trendStrengthScore >= 72 && params.emaAligned ? 0.35 : cfg.profitLockMinGainPctOfPeak));
        const rawLock = isShort
            ? params.entryPrice - peakMove * lockFraction
            : params.entryPrice + peakMove * lockFraction;
        // Guarantee profit lock is never worse than fee-aware BE
        const guaranteedLock = isShort
            ? Math.min(rawLock, params.netBreakEvenPrice)
            : Math.max(rawLock, params.netBreakEvenPrice);
        if (isOnSafeSideOfMark(guaranteedLock)) {
            candidates.push({
                price: guaranteedLock,
                mode: "PROFIT_LOCK",
                rationale: `Profit Lock (${Math.round(lockFraction * 100)}% of peak +${params.giveback.maxAchievedRoiPct.toFixed(1)}% ROI move).`
            });
        }
    }

    // 2b. Fee-aware Break-Even (triggers at >= +20% ROI OR breakEvenTriggered!)
    const roiBeEligible = params.roi.currentRoiPct >= 20 || params.giveback.maxAchievedRoiPct >= 20;
    if (!params.breakEvenAlreadyActive && !profitLockAlready && (params.breakEvenTriggered || roiBeEligible)) {
        const roundedBe = roundPriceToTick(params.netBreakEvenPrice, params.rules.tickSize, isShort ? "FLOOR" : "CEIL");
        if (isOnSafeSideOfMark(roundedBe)) {
            candidates.push({
                price: roundedBe,
                mode: "BREAK_EVEN",
                rationale: `Fee-aware Break-Even activated (ROI ${params.roi.currentRoiPct.toFixed(1)}%).`
            });
        }
    }

    // 2c. Adaptive ATR / Swing / Hybrid trailing stop
    const trailActive =
        params.breakEvenAlreadyActive ||
        profitLockAlready ||
        params.roi.currentRoiPct >= 25 ||
        params.reversal.shouldTightenSl;
    if (trailActive) {
        const atrMult =
            params.reversal.tier === "REVERSAL_WARNING" || params.reversal.tier === "TREND_EXHAUSTION"
                ? 0.95
                : (params.reversal.tier === "EARLY_WEAKENING" ? 1.25 : (params.trendStrengthScore >= 72 ? 1.85 : 1.5));
        if (params.trailingMode === "ATR" || params.trailingMode === "HYBRID") {
            const atrStop = isShort ? params.markPrice + safeAtr * atrMult : params.markPrice - safeAtr * atrMult;
            if (isOnSafeSideOfMark(atrStop)) {
                candidates.push({
                    price: atrStop,
                    mode: params.reversal.shouldTightenSl ? "REVERSAL_TIGHTEN" : (params.trailingMode === "HYBRID" ? "TRAILING_HYBRID" : "TRAILING_ATR"),
                    rationale: `Adaptive ${params.trailingMode} stop (${atrMult}x ATR, ${params.reversal.tier}).`
                });
            }
        }
        if ((params.trailingMode === "SWING" || params.trailingMode === "HYBRID") &&
            params.swingTrailingCandidate !== null && params.swingTrailingCandidate > 0 &&
            isOnSafeSideOfMark(params.swingTrailingCandidate)) {
            candidates.push({
                price: params.swingTrailingCandidate,
                mode: params.trailingMode === "HYBRID" ? "TRAILING_HYBRID" : "TRAILING_SWING",
                rationale: `Adaptive swing trailing stop at structure.`
            });
        }
    }

    if (candidates.length === 0) {
        return {
            shouldUpdateExchangeSl: false,
            targetSl: params.currentExchangeSl,
            slMode: "NONE",
            profitLockActive: profitLockAlready,
            rationale: "Existing SL remains optimal."
        };
    }

    // Choose tightest strictly monotonic candidate
    const best = candidates.reduce((acc, cur) =>
        isShort ? (cur.price < acc.price ? cur : acc) : (cur.price > acc.price ? cur : acc)
    );
    const roundedBest = roundPriceToTick(best.price, params.rules.tickSize, isShort ? "CEIL" : "FLOOR");

    if (!isOnSafeSideOfMark(roundedBest) || !isStrictlyTighter(roundedBest, params.currentExchangeSl)) {
        return {
            shouldUpdateExchangeSl: false,
            targetSl: params.currentExchangeSl,
            slMode: "NONE",
            profitLockActive: profitLockAlready,
            rationale: "Candidate SL inside hysteresis band or would loosen existing SL."
        };
    }

    return {
        shouldUpdateExchangeSl: true,
        targetSl: roundedBest,
        slMode: best.mode,
        profitLockActive: profitLockAlready || best.mode === "PROFIT_LOCK" || isAlreadyProfitProtected(roundedBest),
        rationale: best.rationale
    };
}
