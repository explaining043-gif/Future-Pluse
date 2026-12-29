/**
 * ORION Adaptive Confirmation Engine:
 *  - Context-sensitive 7-stage Strategy Selector (Trend, Pullback, Breakout Retest, Reversal)
 *  - Dynamic Weighting with strict Anti-Double-Counting across correlated groups
 *  - Entry Location Intelligence (VWAP/EMA20 ATR distance, Fib golden zone, OB/FVG/Sweep, Opposing Barrier Room)
 *  - Probabilistic Breakdown (Continuation / Exhaustion / Reversal / Entry Quality / Remaining Move)
 *  - Strict Anti-Late-Entry Gating (higher-TF alignment cannot override exhaustion or extended location)
 */
import { type Candle, computeAtr, computeEma } from "../indicators.ts";
import type {
    OrionConfidenceLevel,
    OrionDetectedPattern,
    OrionDirection,
    OrionElliottWaveContext,
    OrionEntryLocationAssessment,
    OrionEntryTimingState,
    OrionEvidenceCategory,
    OrionEvidenceItem,
    OrionLifecycleAssessment,
    OrionLiquidityVolumeReport,
    OrionMarketOpportunityScore,
    OrionOiFundingReport,
    OrionPriceActionSignal,
    OrionProbabilityBreakdown,
    OrionRegimeAssessment,
    OrionRejectionCode,
    OrionRiskPlan,
    OrionSmcReport,
    OrionStrategyMode,
    OrionWyckoffReport
} from "./orionTypes.ts";

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

function lastFinite(arr: (number | null)[], fallback: number): number {
    for (let i = arr.length - 1; i >= 0; i--) {
        const v = arr[i];
        if (v !== null && Number.isFinite(v)) return v;
    }
    return fallback;
}

function computeRollingVwap(candles: Candle[], lookback = 48): number {
    const slice = candles.slice(-Math.min(candles.length, lookback));
    let pv = 0;
    let v = 0;
    for (const c of slice) {
        const typical = (c.high + c.low + c.close) / 3;
        const vol = Math.max(0, c.volume || 0);
        pv += typical * vol;
        v += vol;
    }
    if (v > 0) return pv / v;
    return slice[slice.length - 1]?.close ?? 0;
}

export function selectOrionStrategy(
    regime: OrionRegimeAssessment,
    lifecycle: OrionLifecycleAssessment
): OrionStrategyMode {
    if (regime.regime === "VOLATILE" && lifecycle.reversalRisk === "CRITICAL") {
        return "DEFENSIVE_STAND_DOWN";
    }
    if (
        lifecycle.stage === "REVERSAL_TRANSITION" ||
        lifecycle.stage === "CONFIRMED_REVERSAL" ||
        lifecycle.stage === "TREND_EXHAUSTION" ||
        lifecycle.stage === "EXHAUSTING_TREND" ||
        regime.regime === "EARLY_REVERSAL" ||
        regime.regime === "TREND_EXHAUSTION"
    ) {
        return "REVERSAL_STRUCTURE";
    }
    if (regime.regime === "RANGE_EXPANSION") {
        return "BREAKOUT_RETEST";
    }
    if (regime.regime === "SIDEWAYS" || regime.regime === "ACCUMULATION" || regime.regime === "DISTRIBUTION") {
        return "RANGE_LIQUIDITY";
    }
    if (regime.regime === "LOW_VOLATILITY") {
        return "VOLATILITY_EXPANSION";
    }
    return "TREND_CONTINUATION";
}

function findOpposingBarrier(params: {
    direction: "LONG" | "SHORT";
    currentPrice: number;
    atr: number;
    smc4h?: OrionSmcReport | null;
    smc15m: OrionSmcReport;
}): number | null {
    const { direction, currentPrice, atr, smc4h, smc15m } = params;
    const minOffset = Math.max(atr * 0.15, currentPrice * 0.0012);
    const levels: number[] = [];

    const collectSmc = (smc: OrionSmcReport | null | undefined) => {
        if (!smc) return;
        const tightWallLimit = Math.max(atr * 0.72, currentPrice * 0.004);
        if (direction === "LONG") {
            const eqSet = new Set(smc.equalHighs.map((v) => v.toFixed(6)));
            for (const lvl of smc.equalHighs) {
                if (Number.isFinite(lvl) && lvl > currentPrice + minOffset) levels.push(lvl);
            }
            for (const lvl of smc.bslLevels) {
                if (!Number.isFinite(lvl) || lvl <= currentPrice + minOffset) continue;
                const isEqualPool = eqSet.has(lvl.toFixed(6));
                const isWithTrendTarget = smc.externalStructure === "BULLISH" && !isEqualPool;
                if (!isWithTrendTarget || (lvl - currentPrice) < tightWallLimit) {
                    levels.push(lvl);
                }
            }
            for (const z of smc.activeZones) {
                if (
                    !z.invalidated &&
                    !z.mitigated &&
                    (z.kind === "SUPPLY" || z.kind === "BEARISH_OB" || z.kind === "BREAKER_BEAR") &&
                    z.low > currentPrice + minOffset
                ) {
                    levels.push(z.low);
                }
            }
        } else {
            const eqSet = new Set(smc.equalLows.map((v) => v.toFixed(6)));
            for (const lvl of smc.equalLows) {
                if (Number.isFinite(lvl) && lvl < currentPrice - minOffset) levels.push(lvl);
            }
            for (const lvl of smc.sslLevels) {
                if (!Number.isFinite(lvl) || lvl >= currentPrice - minOffset) continue;
                const isEqualPool = eqSet.has(lvl.toFixed(6));
                const isWithTrendTarget = smc.externalStructure === "BEARISH" && !isEqualPool;
                if (!isWithTrendTarget || (currentPrice - lvl) < tightWallLimit) {
                    levels.push(lvl);
                }
            }
            for (const z of smc.activeZones) {
                if (
                    !z.invalidated &&
                    !z.mitigated &&
                    (z.kind === "DEMAND" || z.kind === "BULLISH_OB" || z.kind === "BREAKER_BULL") &&
                    z.high < currentPrice - minOffset
                ) {
                    levels.push(z.high);
                }
            }
        }
    };

    collectSmc(smc4h);
    if (levels.length === 0) {
        collectSmc(smc15m);
    }

    if (levels.length === 0) return null;
    return direction === "LONG" ? Math.min(...levels) : Math.max(...levels);
}

/**
 * Institutional Entry Location & Remaining-Move Intelligence.
 * Evaluates whether current price is in an optimal pullback / liquidity retest zone
 * vs chasing mid-move or near an exhausted trend extreme / opposing wall.
 */
export function assessOrionEntryLocation(params: {
    direction: OrionDirection;
    lifecycle: OrionLifecycleAssessment;
    patterns: OrionDetectedPattern[];
    smc15m: OrionSmcReport;
    smc4h?: OrionSmcReport | null;
    candles15m?: Candle[];
    candles1h?: Candle[];
    currentPrice?: number;
    candle15mClosed: boolean;
    isReversalSetup?: boolean;
}): OrionEntryLocationAssessment {
    const {
        direction,
        lifecycle,
        patterns,
        smc15m,
        smc4h,
        candles15m,
        candles1h,
        candle15mClosed,
        isReversalSetup = false
    } = params;

    const fallbackPrice = candles15m?.[candles15m.length - 1]?.close ?? candles1h?.[candles1h.length - 1]?.close ?? 0;
    const price = params.currentPrice && params.currentPrice > 0 ? params.currentPrice : fallbackPrice;

    if (direction === "NEUTRAL") {
        return {
            state: "UNCONFIRMED",
            score: 0,
            blocksConfirmed: true,
            requiresPullback: false,
            reason: "No clear directional bias",
            rejectionCodes: [],
            vwapPrice: price,
            distanceFromVwapAtr: 0,
            distanceFromEma20Atr: 0,
            fibRetracementRatio: null,
            inGoldenPullbackZone: false,
            atLiquidityOrZone: false,
            opposingBarrierPrice: null,
            remainingMovePct: null,
            remainingMoveAtr: null,
            remainingMoveScore: 0
        };
    }

    let vwapPrice = price;
    let distVwapAtr = lifecycle.extensionFromVwapAtr ?? lifecycle.extensionAtr;
    let distEma20Atr = lifecycle.extensionAtr;
    let atrRef = price > 0 ? price * 0.008 : 1;

    if (candles15m && candles15m.length >= 25 && price > 0) {
        const closes15 = candles15m.map((c) => c.close);
        const ema20Arr = computeEma(closes15, 20);
        const atrArr = computeAtr(candles15m, 14);
        const atr15 = Math.max(price * 0.0008, lastFinite(atrArr, price * 0.006));
        const e20_15 = lastFinite(ema20Arr, price);
        vwapPrice = computeRollingVwap(candles15m, 48);
        const signedVwapAtr = (price - vwapPrice) / atr15;
        const signedEmaAtr = (price - e20_15) / atr15;
        distVwapAtr = Math.round((direction === "LONG" ? signedVwapAtr : -signedVwapAtr) * 100) / 100;
        distEma20Atr = Math.round((direction === "LONG" ? signedEmaAtr : -signedEmaAtr) * 100) / 100;

        if (candles1h && candles1h.length >= 20) {
            const atr1hArr = computeAtr(candles1h, 14);
            atrRef = Math.max(atr15 * 1.5, lastFinite(atr1hArr, atr15 * 2));
        } else {
            atrRef = atr15 * 1.8;
        }
    }

    // Compute Fibonacci retracement ratio from recent impulse range
    let fibRetracementRatio: number | null = null;
    const structCandles = candles1h && candles1h.length >= 30 ? candles1h.slice(-60) : candles15m?.slice(-80) ?? [];
    if (structCandles.length >= 20 && price > 0) {
        const hi = Math.max(...structCandles.map((c) => c.high));
        const lo = Math.min(...structCandles.map((c) => c.low));
        const span = hi - lo;
        if (span > atrRef * 1.5) {
            fibRetracementRatio = direction === "LONG"
                ? Math.round(clamp((hi - price) / span, 0, 1) * 1000) / 1000
                : Math.round(clamp((price - lo) / span, 0, 1) * 1000) / 1000;
        }
    }

    const inGoldenPullbackZone =
        fibRetracementRatio !== null && fibRetracementRatio >= 0.36 && fibRetracementRatio <= 0.786;

    // Check unmitigated OB / FVG / Supply / Demand zone proximity in direction
    const tol = Math.max(atrRef * 0.35, price * 0.0025);
    const alignedKinds = direction === "LONG"
        ? new Set(["BULLISH_OB", "FVG_BULL", "IFVG_BULL", "BREAKER_BULL", "MITIGATION_BULL", "DEMAND"])
        : new Set(["BEARISH_OB", "FVG_BEAR", "IFVG_BEAR", "BREAKER_BEAR", "MITIGATION_BEAR", "SUPPLY"]);
    const zonePool = [...smc15m.activeZones, ...(smc4h?.activeZones ?? [])];
    const atAlignedOrderZone = price > 0 && zonePool.some(
        (z) => !z.invalidated && alignedKinds.has(z.kind) && price >= z.low - tol && price <= z.high + tol
    );

    const alignedPdZone =
        (direction === "LONG" && smc15m.premiumDiscountZone === "DISCOUNT") ||
        (direction === "SHORT" && smc15m.premiumDiscountZone === "PREMIUM");
    const alignedSweep =
        (direction === "LONG" && (smc15m.recentSweep === "SSL_SWEPT" || smc4h?.recentSweep === "SSL_SWEPT")) ||
        (direction === "SHORT" && (smc15m.recentSweep === "BSL_SWEPT" || smc4h?.recentSweep === "BSL_SWEPT"));
    const atLiquidityOrZone = atAlignedOrderZone || alignedSweep || (alignedPdZone && inGoldenPullbackZone);

    // Remaining structural move before nearest opposing 4H/15m barrier
    const opposingBarrierPrice = price > 0
        ? findOpposingBarrier({ direction, currentPrice: price, atr: atrRef, smc4h, smc15m })
        : null;
    const remainingMovePct = opposingBarrierPrice !== null && price > 0
        ? Math.round((Math.abs(opposingBarrierPrice - price) / price) * 10000) / 100
        : null;
    const remainingMoveAtr = opposingBarrierPrice !== null && atrRef > 0
        ? Math.round((Math.abs(opposingBarrierPrice - price) / atrRef) * 100) / 100
        : null;

    let remainingMoveScore = clamp(Math.round(100 - lifecycle.moveConsumedPct * 0.85), 10, 95);
    if (remainingMoveAtr !== null) {
        const roomScore = clamp(Math.round((remainingMoveAtr / 2.6) * 100), 8, 98);
        remainingMoveScore = Math.min(remainingMoveScore, roomScore);
    }

    const rejectionCodes: OrionRejectionCode[] = [];
    const barrierBlocksEntry = remainingMoveAtr !== null && remainingMoveAtr < 1.15;
    if (barrierBlocksEntry) {
        rejectionCodes.push("INSUFFICIENT_REMAINING_MOVE");
    }

    // Reversal entries target the OPPOSITE direction of a confirmed exhausted trend,
    // so trend-continuation consumption checks must not penalize valid reversal retests.
    if (!isReversalSetup) {
        if (
            lifecycle.stage === "TREND_EXHAUSTION" ||
            lifecycle.stage === "EXHAUSTING_TREND" ||
            lifecycle.blocksContinuation
        ) {
            rejectionCodes.push("TREND_EXHAUSTION");
            return {
                state: "MISSED_WINDOW",
                score: 16,
                blocksConfirmed: true,
                requiresPullback: true,
                reason: `Trend exhaustion detected (${lifecycle.stage}, Exh ${lifecycle.exhaustion?.activeDirectionExhaustionScore ?? 0}/100) — continuation blocked`,
                rejectionCodes: [...new Set(rejectionCodes)],
                vwapPrice,
                distanceFromVwapAtr: distVwapAtr,
                distanceFromEma20Atr: distEma20Atr,
                fibRetracementRatio,
                inGoldenPullbackZone,
                atLiquidityOrZone,
                opposingBarrierPrice,
                remainingMovePct,
                remainingMoveAtr,
                remainingMoveScore
            };
        }

        if (lifecycle.extensionAtr >= 2.6 || lifecycle.moveConsumedPct >= 86) {
            rejectionCodes.push("ENTRY_TOO_EXTENDED");
            return {
                state: "MISSED_WINDOW",
                score: 18,
                blocksConfirmed: true,
                requiresPullback: true,
                reason: `Entry window missed (${lifecycle.extensionAtr.toFixed(2)} ATR extended, ${lifecycle.moveConsumedPct}% of structural move consumed)`,
                rejectionCodes: [...new Set(rejectionCodes)],
                vwapPrice,
                distanceFromVwapAtr: distVwapAtr,
                distanceFromEma20Atr: distEma20Atr,
                fibRetracementRatio,
                inGoldenPullbackZone,
                atLiquidityOrZone,
                opposingBarrierPrice,
                remainingMovePct,
                remainingMoveAtr,
                remainingMoveScore
            };
        }

        if (
            lifecycle.extensionAtr >= 1.95 ||
            lifecycle.moveConsumedPct >= 75 ||
            distEma20Atr >= 1.85 ||
            distVwapAtr >= 2.35
        ) {
            rejectionCodes.push("ENTRY_TOO_EXTENDED", "PULLBACK_REQUIRED");
            return {
                state: "EXTENDED_LATE",
                score: 36,
                blocksConfirmed: true,
                requiresPullback: true,
                reason: `Extended move (${lifecycle.extensionAtr.toFixed(2)} ATR, ${lifecycle.moveConsumedPct}% consumed) — pullback to EMA20/VWAP/OB required`,
                rejectionCodes: [...new Set(rejectionCodes)],
                vwapPrice,
                distanceFromVwapAtr: distVwapAtr,
                distanceFromEma20Atr: distEma20Atr,
                fibRetracementRatio,
                inGoldenPullbackZone,
                atLiquidityOrZone,
                opposingBarrierPrice,
                remainingMovePct,
                remainingMoveAtr,
                remainingMoveScore
            };
        }

        if (lifecycle.stage === "MATURE_TREND" && !atAlignedOrderZone && !alignedSweep && !inGoldenPullbackZone) {
            rejectionCodes.push("TREND_TOO_MATURE", "PULLBACK_REQUIRED");
            return {
                state: "EXTENDED_LATE",
                score: 42,
                blocksConfirmed: true,
                requiresPullback: true,
                reason: `Mature trend (${lifecycle.moveConsumedPct}% consumed) without deep pullback/OB confluence — standing aside`,
                rejectionCodes: [...new Set(rejectionCodes)],
                vwapPrice,
                distanceFromVwapAtr: distVwapAtr,
                distanceFromEma20Atr: distEma20Atr,
                fibRetracementRatio,
                inGoldenPullbackZone,
                atLiquidityOrZone,
                opposingBarrierPrice,
                remainingMovePct,
                remainingMoveAtr,
                remainingMoveScore
            };
        }
    }

    if (barrierBlocksEntry) {
        return {
            state: "EXTENDED_LATE",
            score: 38,
            blocksConfirmed: true,
            requiresPullback: true,
            reason: `Opposing structural barrier (${remainingMoveAtr?.toFixed(2)} ATR away) leaves insufficient expansion room`,
            rejectionCodes: [...new Set(rejectionCodes)],
            vwapPrice,
            distanceFromVwapAtr: distVwapAtr,
            distanceFromEma20Atr: distEma20Atr,
            fibRetracementRatio,
            inGoldenPullbackZone,
            atLiquidityOrZone,
            opposingBarrierPrice,
            remainingMovePct,
            remainingMoveAtr,
            remainingMoveScore
        };
    }

    const hasRetest = patterns.some((p) => p.direction === direction && p.name === "Breakout Retest" && p.isComplete);
    if (hasRetest) {
        return {
            state: "BREAKOUT_RETEST",
            score: candle15mClosed ? 92 : 76,
            blocksConfirmed: !candle15mClosed,
            requiresPullback: false,
            reason: "Breakout retest aligned with direction and structural room",
            rejectionCodes,
            vwapPrice,
            distanceFromVwapAtr: distVwapAtr,
            distanceFromEma20Atr: distEma20Atr,
            fibRetracementRatio,
            inGoldenPullbackZone,
            atLiquidityOrZone,
            opposingBarrierPrice,
            remainingMovePct,
            remainingMoveAtr,
            remainingMoveScore
        };
    }

    if (
        (lifecycle.stage === "EARLY_TREND" || lifecycle.stage === "TREND_FORMATION" || isReversalSetup) &&
        (alignedPdZone || atAlignedOrderZone || inGoldenPullbackZone)
    ) {
        return {
            state: "OPTIMAL_EARLY",
            score: candle15mClosed ? 94 : 80,
            blocksConfirmed: !candle15mClosed,
            requiresPullback: false,
            reason: isReversalSetup
                ? "Confirmed reversal retest inside institutional OB/liquidity zone"
                : `Early trend entry in favorable ${smc15m.premiumDiscountZone} / pullback zone`,
            rejectionCodes,
            vwapPrice,
            distanceFromVwapAtr: distVwapAtr,
            distanceFromEma20Atr: distEma20Atr,
            fibRetracementRatio,
            inGoldenPullbackZone,
            atLiquidityOrZone: true,
            opposingBarrierPrice,
            remainingMovePct,
            remainingMoveAtr,
            remainingMoveScore
        };
    }

    if (atLiquidityOrZone || alignedPdZone || alignedSweep) {
        return {
            state: "PULLBACK_WINDOW",
            score: candle15mClosed ? 85 : 70,
            blocksConfirmed: !candle15mClosed,
            requiresPullback: false,
            reason: "Pullback into OB/FVG/liquidity sweep offers favorable entry location",
            rejectionCodes,
            vwapPrice,
            distanceFromVwapAtr: distVwapAtr,
            distanceFromEma20Atr: distEma20Atr,
            fibRetracementRatio,
            inGoldenPullbackZone,
            atLiquidityOrZone: true,
            opposingBarrierPrice,
            remainingMovePct,
            remainingMoveAtr,
            remainingMoveScore
        };
    }

    // Mid-structure without key zone or pullback confluence: only permit during early/developing trends close to EMA20/VWAP
    if (
        lifecycle.moveConsumedPct <= 58 &&
        Math.abs(distEma20Atr) <= 1.05 &&
        remainingMoveScore >= 55 &&
        candle15mClosed
    ) {
        return {
            state: "PULLBACK_WINDOW",
            score: 72,
            blocksConfirmed: false,
            requiresPullback: false,
            reason: "Developing trend near EMA20/VWAP equilibrium with adequate expansion room",
            rejectionCodes,
            vwapPrice,
            distanceFromVwapAtr: distVwapAtr,
            distanceFromEma20Atr: distEma20Atr,
            fibRetracementRatio,
            inGoldenPullbackZone,
            atLiquidityOrZone,
            opposingBarrierPrice,
            remainingMovePct,
            remainingMoveAtr,
            remainingMoveScore
        };
    }

    rejectionCodes.push("PULLBACK_REQUIRED");
    return {
        state: "UNCONFIRMED",
        score: candle15mClosed ? 52 : 44,
        blocksConfirmed: true,
        requiresPullback: true,
        reason: candle15mClosed
            ? "Mid-range location without OB/FVG/sweep/golden-fib pullback — waiting for better price"
            : "Awaiting 15m candle close & pullback location confirmation",
        rejectionCodes: [...new Set(rejectionCodes)],
        vwapPrice,
        distanceFromVwapAtr: distVwapAtr,
        distanceFromEma20Atr: distEma20Atr,
        fibRetracementRatio,
        inGoldenPullbackZone,
        atLiquidityOrZone,
        opposingBarrierPrice,
        remainingMovePct,
        remainingMoveAtr,
        remainingMoveScore
    };
}

/**
 * Backwards-compatible wrapper exposing the legacy timing fields plus the full location report.
 */
export function assessOrionEntryTiming(params: {
    direction: OrionDirection;
    lifecycle: OrionLifecycleAssessment;
    patterns: OrionDetectedPattern[];
    smc15m: OrionSmcReport;
    smc4h?: OrionSmcReport | null;
    candles15m?: Candle[];
    candles1h?: Candle[];
    currentPrice?: number;
    candle15mClosed: boolean;
    isReversalSetup?: boolean;
}): OrionEntryLocationAssessment {
    return assessOrionEntryLocation(params);
}

export interface AdaptiveWeightInputs {
    strategy: OrionStrategyMode;
    candidateDirection: OrionDirection;
    macro1dBias: OrionDirection;
    smc4h: OrionSmcReport;
    regime1h: OrionRegimeAssessment;
    lifecycle1h: OrionLifecycleAssessment;
    smc15m: OrionSmcReport;
    patterns: OrionDetectedPattern[];
    wyckoff: OrionWyckoffReport;
    elliott: OrionElliottWaveContext;
    priceAction15m: OrionPriceActionSignal[];
    volumeConfirmed: boolean;
    timingScore: number;
    entryLocation?: OrionEntryLocationAssessment | null;
    isReversalSetup?: boolean;
}

export interface AdaptiveConfirmationOutput {
    confidenceScore: number;
    confidenceLevel: OrionConfidenceLevel;
    adaptiveThreshold: number;
    evidenceItems: OrionEvidenceItem[];
    supportingCount: number;
    conflictingCount: number;
    strongReversalWarning: boolean;
    majorConflictDetected: boolean;
    antiDoubleCountApplied: boolean;
    probabilities: OrionProbabilityBreakdown;
    rejectionCodes: OrionRejectionCode[];
}

export function evaluateOrionAdaptiveConfirmation(input: AdaptiveWeightInputs): AdaptiveConfirmationOutput {
    const {
        strategy,
        candidateDirection: dir,
        macro1dBias,
        smc4h,
        regime1h,
        lifecycle1h,
        smc15m,
        patterns,
        wyckoff,
        elliott,
        priceAction15m,
        volumeConfirmed,
        timingScore,
        entryLocation,
        isReversalSetup = false
    } = input;

    // Context-sensitive base weights (sum = 100)
    const baseWeights: Record<OrionEvidenceCategory, number> = strategy === "REVERSAL_STRUCTURE"
        ? {
            MACRO_DIRECTION: 5,
            MARKET_STRUCTURE: 18,
            TREND_STRENGTH: 4,
            LIQUIDITY: 15,
            SMC: 14,
            CHART_PATTERNS: 9,
            PRICE_ACTION: 10,
            VOLUME: 8,
            MOMENTUM: 4,
            ELLIOTT_WAVE: 4,
            WYCKOFF: 4,
            ENTRY_TIMING: 5
        }
        : strategy === "RANGE_LIQUIDITY"
            ? {
                MACRO_DIRECTION: 5,
                MARKET_STRUCTURE: 12,
                TREND_STRENGTH: 4,
                LIQUIDITY: 18,
                SMC: 16,
                CHART_PATTERNS: 8,
                PRICE_ACTION: 11,
                VOLUME: 8,
                MOMENTUM: 4,
                ELLIOTT_WAVE: 2,
                WYCKOFF: 6,
                ENTRY_TIMING: 6
            }
            : {
                MACRO_DIRECTION: 12,
                MARKET_STRUCTURE: 15,
                TREND_STRENGTH: 8,
                LIQUIDITY: 9,
                SMC: 11,
                CHART_PATTERNS: 8,
                PRICE_ACTION: 8,
                VOLUME: 8,
                MOMENTUM: 5,
                ELLIOTT_WAVE: 3,
                WYCKOFF: 3,
                ENTRY_TIMING: 10
            };

    const items: OrionEvidenceItem[] = [];
    const pushItem = (
        category: OrionEvidenceCategory,
        group: OrionEvidenceItem["group"],
        itemDir: OrionDirection,
        rawStrength: number,
        label: string,
        detail: string
    ) => {
        items.push({
            category,
            group,
            direction: itemDir,
            rawStrength: clamp(Math.round(rawStrength), 0, 100),
            weightPct: baseWeights[category],
            weightedScore: 0,
            correlatedDamped: false,
            label,
            detail
        });
    };

    const struct4hDir: OrionDirection =
        smc4h.externalStructure === "BULLISH" ? "LONG" : smc4h.externalStructure === "BEARISH" ? "SHORT" : "NEUTRAL";
    const struct15mDir: OrionDirection =
        smc15m.choch === "BULLISH" || smc15m.bos === "BULLISH"
            ? "LONG"
            : smc15m.choch === "BEARISH" || smc15m.bos === "BEARISH"
                ? "SHORT"
                : smc15m.externalStructure === "BULLISH"
                    ? "LONG"
                    : smc15m.externalStructure === "BEARISH"
                        ? "SHORT"
                        : "NEUTRAL";
    const trend1hDir: OrionDirection = regime1h.directionalBias;

    pushItem("MACRO_DIRECTION", "DIRECTION_GROUP", macro1dBias, macro1dBias === dir ? 88 : macro1dBias === "NEUTRAL" ? 45 : 15, "1D Macro", `1D bias: ${macro1dBias}`);
    pushItem("MARKET_STRUCTURE", "STRUCTURE_GROUP", struct4hDir, struct4hDir === dir ? 90 : struct4hDir === "NEUTRAL" ? 45 : 15, "4H Structure", `4H ${smc4h.externalStructure} (BOS:${smc4h.bos}, CHOCH:${smc4h.choch})`);
    pushItem("TREND_STRENGTH", "DIRECTION_GROUP", trend1hDir, clamp(regime1h.adx14 * 2.5, 20, 95), "1H Trend Strength", `ADX ${regime1h.adx14.toFixed(1)} • ${regime1h.regime}`);

    const liqDir: OrionDirection =
        smc15m.recentSweep === "SSL_SWEPT" || smc4h.recentSweep === "SSL_SWEPT"
            ? "LONG"
            : smc15m.recentSweep === "BSL_SWEPT" || smc4h.recentSweep === "BSL_SWEPT"
                ? "SHORT"
                : "NEUTRAL";
    pushItem("LIQUIDITY", "STRUCTURE_GROUP", liqDir, liqDir === dir ? 88 : liqDir === "NEUTRAL" ? 55 : 18, "Liquidity", `Sweep: ${smc15m.recentSweep !== "NONE" ? smc15m.recentSweep : smc4h.recentSweep}`);

    const smcZoneAligned =
        (dir === "LONG" && smc4h.premiumDiscountZone === "DISCOUNT") ||
        (dir === "SHORT" && smc4h.premiumDiscountZone === "PREMIUM");
    pushItem("SMC", "STRUCTURE_GROUP", struct15mDir, smcZoneAligned && struct15mDir === dir ? 92 : struct15mDir === dir ? 78 : 42, "SMC Zones", `Zone ${smc4h.premiumDiscountZone} • ${smc15m.activeZones.length} active zones`);

    const completePattern = patterns.find((p) => p.isComplete && p.direction === dir);
    const opposingPattern = patterns.find((p) => p.isComplete && p.direction !== "NEUTRAL" && p.direction !== dir);
    pushItem(
        "CHART_PATTERNS",
        "PATTERN_GROUP",
        completePattern ? dir : opposingPattern ? opposingPattern.direction : "NEUTRAL",
        completePattern ? (completePattern.volumeConfirmed ? 90 : 75) : opposingPattern ? 15 : 0,
        "Chart Patterns",
        completePattern ? `${completePattern.name} (complete)` : opposingPattern ? `Opposing: ${opposingPattern.name}` : "No completed pattern"
    );

    const bestPa = priceAction15m
        .filter((p) => p.direction === dir)
        .sort((a, b) => b.contextualStrength - a.contextualStrength)[0];
    const oppPa = priceAction15m
        .filter((p) => p.direction !== "NEUTRAL" && p.direction !== dir)
        .sort((a, b) => b.contextualStrength - a.contextualStrength)[0];
    pushItem(
        "PRICE_ACTION",
        "PATTERN_GROUP",
        bestPa ? dir : oppPa ? oppPa.direction : "NEUTRAL",
        bestPa ? Math.round(bestPa.contextualStrength * 100) : oppPa ? 20 : 52,
        "Price Action",
        bestPa ? `${bestPa.name} (${bestPa.candleClosed ? "closed" : "forming"})` : oppPa ? `Opposing ${oppPa.name}` : "No key candle trigger"
    );

    pushItem("VOLUME", "FLOW_GROUP", volumeConfirmed ? dir : "NEUTRAL", volumeConfirmed ? 86 : 52, "Volume", volumeConfirmed ? "Volume confirms move" : "Neutral volume participation");
    pushItem(
        "MOMENTUM",
        "DIRECTION_GROUP",
        lifecycle1h.momentumSlope >= 0 ? "LONG" : "SHORT",
        lifecycle1h.hasExhaustionDivergence ? 18 : clamp(58 + (dir === "LONG" ? lifecycle1h.momentumSlope : -lifecycle1h.momentumSlope) * 4, 28, 92),
        "Momentum",
        lifecycle1h.hasExhaustionDivergence ? "Exhaustion divergence warning" : `RSI slope ${lifecycle1h.momentumSlope}`
    );
    pushItem(
        "ELLIOTT_WAVE",
        "PATTERN_GROUP",
        elliott.available ? elliott.direction : "NEUTRAL",
        elliott.available ? Math.round(elliott.reliability * 100) : 0,
        "Elliott Wave",
        elliott.available ? elliott.summary : "Unclear — skipped safely"
    );
    pushItem(
        "WYCKOFF",
        "FLOW_GROUP",
        wyckoff.primaryEvent ? wyckoff.phaseBias : "NEUTRAL",
        wyckoff.primaryEvent ? Math.round(wyckoff.reliability * 100) : 0,
        "Wyckoff",
        wyckoff.primaryEvent ? `${wyckoff.primaryEvent} (${wyckoff.phaseBias})` : "No confirmed phase"
    );
    pushItem("ENTRY_TIMING", "TIMING_GROUP", timingScore >= 60 ? dir : "NEUTRAL", timingScore, "Entry Location", `Location score ${timingScore}/100`);

    // Anti-double-counting within correlated DIRECTION_GROUP and STRUCTURE_GROUP:
    // damp marginal WEIGHT (both numerator and denominator) rather than reducing raw strength.
    // Skip unformed optional modules (rawStrength === 0 & NEUTRAL) so non-forcing skips never penalize clean trends.
    let antiDoubleCountApplied = false;
    const seenAlignedByGroup = new Set<string>();
    let totalWeight = 0;
    let totalWeighted = 0;
    let supportingCount = 0;
    let conflictingCount = 0;

    for (const item of items) {
        const isSkippedOptional =
            item.direction === "NEUTRAL" &&
            item.rawStrength === 0 &&
            (item.category === "ELLIOTT_WAVE" || item.category === "WYCKOFF" || item.category === "CHART_PATTERNS");
        if (isSkippedOptional) {
            item.weightedScore = 0;
            continue;
        }

        const aligned = item.direction === dir;
        const opposing = item.direction !== "NEUTRAL" && item.direction !== dir;
        if (aligned) supportingCount++;
        if (opposing) conflictingCount++;

        const effectiveFactor = aligned
            ? item.rawStrength
            : opposing
                ? Math.max(0, 100 - item.rawStrength * 1.1) * 0.25
                : item.rawStrength;

        let effWeight = item.weightPct;
        if (aligned && (item.group === "DIRECTION_GROUP" || item.group === "STRUCTURE_GROUP")) {
            if (seenAlignedByGroup.has(item.group)) {
                effWeight *= 0.65;
                item.correlatedDamped = true;
                antiDoubleCountApplied = true;
            } else {
                seenAlignedByGroup.add(item.group);
            }
        }
        const contrib = (effectiveFactor * effWeight) / 100;
        item.weightedScore = Math.round(contrib * 10) / 10;
        totalWeight += effWeight;
        totalWeighted += contrib;
    }

    const exhScore = lifecycle1h.exhaustion?.activeDirectionExhaustionScore ?? (lifecycle1h.hasExhaustionDivergence ? 60 : 20);
    const strongReversalWarning =
        !isReversalSetup &&
        (
            lifecycle1h.reversalRisk === "HIGH" ||
            lifecycle1h.reversalRisk === "CRITICAL" ||
            lifecycle1h.blocksContinuation ||
            lifecycle1h.stage === "TREND_EXHAUSTION" ||
            lifecycle1h.stage === "EXHAUSTING_TREND" ||
            lifecycle1h.stage === "REVERSAL_TRANSITION"
        );

    const majorConflictDetected = isReversalSetup
        ? ((conflictingCount >= 6 && supportingCount <= 2) || Boolean(opposingPattern && !completePattern))
        : (
            (macro1dBias !== "NEUTRAL" && macro1dBias !== dir && struct4hDir !== "NEUTRAL" && struct4hDir !== dir) ||
            (struct4hDir !== "NEUTRAL" && struct4hDir !== dir && trend1hDir !== dir) ||
            (conflictingCount >= 4 && conflictingCount >= supportingCount) ||
            Boolean(opposingPattern && !completePattern)
        );

    const rejectionCodes: OrionRejectionCode[] = [...(entryLocation?.rejectionCodes ?? [])];
    if (strongReversalWarning) {
        rejectionCodes.push(
            lifecycle1h.stage === "TREND_EXHAUSTION" || lifecycle1h.stage === "EXHAUSTING_TREND"
                ? "TREND_EXHAUSTION"
                : "REVERSAL_RISK_HIGH"
        );
    }
    if (majorConflictDetected) {
        rejectionCodes.push("MTF_CONFLICT");
    }

    let confidenceScore = totalWeight > 0 ? Math.round((totalWeighted / totalWeight) * 100) : 0;
    // Higher-TF bias CANNOT rescue a late/exhausted/conflicting setup
    if (strongReversalWarning) confidenceScore = Math.min(confidenceScore, 56);
    if (majorConflictDetected) confidenceScore = Math.min(confidenceScore, 54);
    if (entryLocation?.blocksConfirmed && timingScore < 50) {
        confidenceScore = Math.min(confidenceScore, 58);
    }
    confidenceScore = clamp(confidenceScore, 0, 100);

    let adaptiveThreshold = 68;
    if (regime1h.regime === "STRONG_BULLISH_TREND" || regime1h.regime === "STRONG_BEARISH_TREND") adaptiveThreshold -= 3;
    if (regime1h.regime === "VOLATILE" || regime1h.regime === "SIDEWAYS") adaptiveThreshold += 8;
    if (lifecycle1h.stage === "TREND_FORMATION" || lifecycle1h.stage === "EARLY_TREND") adaptiveThreshold -= 2;
    if (lifecycle1h.stage === "MATURE_TREND") adaptiveThreshold += 7;
    if (
        lifecycle1h.stage === "TREND_EXHAUSTION" ||
        lifecycle1h.stage === "EXHAUSTING_TREND" ||
        lifecycle1h.stage === "REVERSAL_TRANSITION"
    ) {
        adaptiveThreshold += isReversalSetup ? 3 : 14;
    }
    if (lifecycle1h.stage === "CONFIRMED_REVERSAL" && isReversalSetup) adaptiveThreshold -= 1;
    if (!isReversalSetup && struct4hDir === "NEUTRAL") {
        adaptiveThreshold += 7;
    }
    if (conflictingCount >= 3 && !isReversalSetup) adaptiveThreshold += 5;
    if (!isReversalSetup && lifecycle1h.reversalRisk === "HIGH") adaptiveThreshold += 7;
    if (!isReversalSetup && lifecycle1h.reversalRisk === "CRITICAL") adaptiveThreshold += 12;
    adaptiveThreshold = clamp(Math.round(adaptiveThreshold), 62, 88);

    const confidenceLevel: OrionConfidenceLevel =
        confidenceScore >= 78 ? "HIGH" : confidenceScore >= 58 ? "MEDIUM" : "LOW";

    // Explicit probabilistic decomposition
    const exhaustionProbability = clamp(
        Math.round(
            exhScore * 0.65 +
            Math.max(0, lifecycle1h.moveConsumedPct - 50) * 0.55 +
            (lifecycle1h.hasExhaustionDivergence ? 14 : 0)
        ),
        0,
        99
    );

    const reversalProbability = clamp(
        Math.round(
            exhaustionProbability * 0.48 +
            (lifecycle1h.hasStructuralShift ? 24 : 0) +
            (smc15m.choch !== "NONE" ? 14 : 0) +
            (smc15m.recentSweep !== "NONE" ? 10 : 0) +
            (wyckoff.primaryEvent === "SPRING" || wyckoff.primaryEvent === "UPTHRUST" ? 12 : 0)
        ),
        0,
        99
    );

    const remainingMoveScore = entryLocation?.remainingMoveScore ?? clamp(100 - lifecycle1h.moveConsumedPct, 5, 95);
    const entryQualityScore = clamp(Math.round(timingScore * 0.72 + remainingMoveScore * 0.28), 0, 100);

    let continuationProbability = clamp(
        Math.round(
            confidenceScore * 0.45 +
            remainingMoveScore * 0.30 +
            entryQualityScore * 0.25 -
            exhaustionProbability * 0.42
        ),
        0,
        98
    );
    if (!isReversalSetup && (lifecycle1h.blocksContinuation || lifecycle1h.stage === "TREND_EXHAUSTION" || lifecycle1h.stage === "EXHAUSTING_TREND")) {
        continuationProbability = Math.min(continuationProbability, 34);
    }

    return {
        confidenceScore,
        confidenceLevel,
        adaptiveThreshold,
        evidenceItems: items,
        supportingCount,
        conflictingCount,
        strongReversalWarning,
        majorConflictDetected,
        antiDoubleCountApplied,
        probabilities: {
            continuationProbability,
            exhaustionProbability,
            reversalProbability,
            entryQualityScore,
            remainingMoveScore
        },
        rejectionCodes: [...new Set(rejectionCodes)]
    };
}

const CRITICAL_SAFETY_VETO_CODES: ReadonlySet<OrionRejectionCode> = new Set<OrionRejectionCode>([
    "LOW_TRADING_VOLUME",
    "INSUFFICIENT_LIQUIDITY",
    "EXCESSIVE_SPREAD",
    "ABNORMAL_VOLUME",
    "MARKET_DATA_UNRELIABLE",
    "TREND_EXHAUSTION",
    "OPPOSITE_STRUCTURE_CONFIRMED",
    "INVALID_STOP_LOSS",
    "INSUFFICIENT_REMAINING_MOVE",
    "INSUFFICIENT_NET_RR",
    "REVERSAL_RISK_HIGH",
    "GEMINI_VETO"
]);

/**
 * 9-Dimension Market Opportunity Score (0..100).
 * Weighted score can NEVER override a critical safety veto.
 */
export function computeOrionMarketOpportunityScore(params: {
    direction: OrionDirection;
    regime1h: OrionRegimeAssessment;
    lifecycle1h: OrionLifecycleAssessment;
    entryLocation: OrionEntryLocationAssessment;
    confirmation: AdaptiveConfirmationOutput;
    liquidityVolume?: OrionLiquidityVolumeReport | null;
    oiFunding?: OrionOiFundingReport | null;
    riskPlan?: OrionRiskPlan | null;
    liquidityScoreFallback?: number | null;
    rejectionCodes: OrionRejectionCode[];
    isReversalSetup?: boolean;
}): OrionMarketOpportunityScore {
    const {
        direction,
        regime1h,
        lifecycle1h,
        entryLocation,
        confirmation,
        liquidityVolume,
        oiFunding,
        riskPlan,
        liquidityScoreFallback,
        rejectionCodes,
        isReversalSetup = false
    } = params;

    const liquidityQuality = clamp(
        Math.round(liquidityVolume?.liquidityScore ?? liquidityScoreFallback ?? 65),
        0,
        100
    );

    const stageScores: Record<string, number> = {
        TREND_FORMATION: 82,
        EARLY_TREND: 95,
        DEVELOPING_TREND: 78,
        MATURE_TREND: 38,
        TREND_EXHAUSTION: isReversalSetup ? 72 : 12,
        EXHAUSTING_TREND: isReversalSetup ? 72 : 12,
        REVERSAL_TRANSITION: isReversalSetup ? 78 : 24,
        CONFIRMED_REVERSAL: isReversalSetup ? 92 : 20
    };
    const trendLifecycle = stageScores[lifecycle1h.stage] ?? 50;

    const trendStrength = direction === "NEUTRAL"
        ? 25
        : clamp(Math.round(regime1h.adx14 * 2.4 + (regime1h.directionalBias === direction ? 18 : 0)), 15, 96);

    const entryLocationScore = clamp(Math.round(entryLocation.score), 0, 100);
    const remainingMoveOpportunity = clamp(Math.round(entryLocation.remainingMoveScore), 0, 100);

    const activeExh = lifecycle1h.exhaustion?.activeDirectionExhaustionScore ?? 20;
    const reversalSafety = isReversalSetup
        ? clamp(Math.round(100 - confirmation.probabilities.continuationProbability * 0.4), 30, 95)
        : clamp(Math.round(100 - activeExh * 0.85 - (lifecycle1h.reversalRisk === "CRITICAL" ? 25 : lifecycle1h.reversalRisk === "HIGH" ? 15 : 0)), 5, 98);

    const baseVolScore = liquidityVolume?.volumeScore ?? 55;
    const oiAdj = oiFunding
        ? (direction === "LONG" && oiFunding.supportingForLong) || (direction === "SHORT" && oiFunding.supportingForShort)
            ? 8
            : oiFunding.crowdingState !== "BALANCED"
                ? -10
                : 0
        : 0;
    const volumeStrength = clamp(Math.round(baseVolScore + oiAdj), 5, 98);

    const totalItems = Math.max(1, confirmation.supportingCount + confirmation.conflictingCount);
    const mtfAlignment = clamp(
        Math.round((confirmation.supportingCount / totalItems) * 85 + (confirmation.majorConflictDetected ? 0 : 15)),
        10,
        98
    );

    const netRiskRewardQuality = !riskPlan
        ? 35
        : !riskPlan.slIntegrityValid || riskPlan.rejectionCodes.includes("INVALID_STOP_LOSS")
            ? 10
            : clamp(Math.round((riskPlan.netRiskReward / 3.0) * 95), 10, 98);

    // Weighted sum across all 9 independent dimensions (weights sum to 1.00)
    const totalScore = clamp(
        Math.round(
            liquidityQuality * 0.10 +
            trendLifecycle * 0.14 +
            trendStrength * 0.10 +
            entryLocationScore * 0.14 +
            remainingMoveOpportunity * 0.12 +
            reversalSafety * 0.14 +
            volumeStrength * 0.09 +
            mtfAlignment * 0.09 +
            netRiskRewardQuality * 0.08
        ),
        0,
        100
    );

    const vetoReasons = [...new Set(rejectionCodes)].filter((c) => CRITICAL_SAFETY_VETO_CODES.has(c));
    const vetoedByCriticalSafety = vetoReasons.length > 0;

    return {
        totalScore,
        vetoedByCriticalSafety,
        vetoReasons,
        dimensions: {
            liquidityQuality,
            trendLifecycle,
            trendStrength,
            entryLocation: entryLocationScore,
            remainingMoveOpportunity,
            reversalSafety,
            volumeStrength,
            mtfAlignment,
            netRiskRewardQuality
        },
        explanation: vetoedByCriticalSafety
            ? `Opportunity ${totalScore}/100 VETOED by critical safety (${vetoReasons.join(", ")}) — safety vetoes cannot be overridden`
            : `Opportunity ${totalScore}/100 (Liq ${liquidityQuality}, Life ${trendLifecycle}, Loc ${entryLocationScore}, Room ${remainingMoveOpportunity}, Safe ${reversalSafety}, Vol ${volumeStrength}, MTF ${mtfAlignment}, RR ${netRiskRewardQuality})`
    };
}
