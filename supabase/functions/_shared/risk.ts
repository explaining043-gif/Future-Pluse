import type { MarketRegime8 } from "./regime.ts";
import type { ZoneCandidate } from "./zones.ts";
import type { DetectedChartPattern } from "./patterns.ts";
import type { FibonacciAnalysis } from "./fibonacci.ts";

export interface FrictionMetrics {
    grossRiskPerUnit: number;
    grossRiskRewardTp1: number;
    grossRiskRewardTp2: number;
    netRiskPerUnit: number;
    netRiskRewardTp1: number;
    netRiskRewardTp2: number;
    roundTripFrictionPct: number;
    estimatedFundingCostPct: number;
}

export interface NetTradePlan {
    direction: "CONFIRMED_LONG" | "CONFIRMED_SHORT" | "NO_TRADE";
    entryPrice: number;
    stopLoss: number;
    takeProfit1: number;
    takeProfit2: number;
    takeProfit3: number;
    grossRiskRewardTp1: number;
    grossRiskRewardTp2: number;
    netRiskRewardTp1: number;
    netRiskRewardTp2: number;
    roundTripFeeAndSlippagePct: number;
    estimatedFundingCostPct: number;
    supportedTakeProfitCount: number;
    stopLossRationale: string;
    invalidationCondition: string;
    tp1Reason: string;
    tp2Reason: string | null;
    tp3Reason: string | null;
    entryZoneLow: number;
    entryZoneHigh: number;
    entryDeviationPct: number;
    riskWarnings: string[];
}

export function adverseFundingPctPerInterval(
    isShort: boolean,
    fundingRate: number | null,
    estimatedFundingCostPct = 0.01
): number {
    const fallbackPct = Math.max(0, estimatedFundingCostPct);
    if (fundingRate === null || !Number.isFinite(fundingRate)) return fallbackPct;
    const livePct = fundingRate * 100.0;
    if (!isShort && livePct > 0) return Math.max(fallbackPct, livePct);
    if (isShort && livePct < 0) return Math.max(fallbackPct, Math.abs(livePct));
    return 0.0;
}

export function validateGeometricLevels(
    isShort: boolean,
    entryPrice: number,
    stopLoss: number,
    tp1: number,
    tp2: number,
    tp3: number
): boolean {
    if (!Number.isFinite(entryPrice) || !Number.isFinite(stopLoss) ||
        !Number.isFinite(tp1) || !Number.isFinite(tp2) || !Number.isFinite(tp3)
    ) return false;
    if (entryPrice <= 0 || stopLoss <= 0 || tp1 <= 0 || tp2 <= 0 || tp3 <= 0) return false;

    if (!isShort) {
        return stopLoss < entryPrice && tp1 > entryPrice && tp2 > tp1 && tp3 > tp2;
    } else {
        return stopLoss > entryPrice && tp1 < entryPrice && tp2 < tp1 && tp3 < tp2;
    }
}

export function calculateFrictionMetrics(
    isShort: boolean,
    entryPrice: number,
    stopLoss: number,
    tp1: number,
    tp2: number,
    tp3: number,
    fundingRate: number | null,
    takerFeeRatePct = 0.05,
    slippagePct = 0.03,
    estimatedFundingCostPct = 0.01
): FrictionMetrics | null {
    if (!validateGeometricLevels(isShort, entryPrice, stopLoss, tp1, tp2, tp3)) {
        return null;
    }

    const grossRiskPerUnit = Math.abs(entryPrice - stopLoss);
    if (grossRiskPerUnit <= entryPrice * 0.0002) return null;

    const grossRewardTp1 = Math.abs(tp1 - entryPrice);
    const grossRewardTp2 = Math.abs(tp2 - entryPrice);

    // 2x taker fee + 2x slippage (round-trip)
    const roundTripFrictionPct = (2.0 * Math.max(0, takerFeeRatePct)) + (2.0 * Math.max(0, slippagePct));
    const liveAdverseFundingPct = adverseFundingPctPerInterval(isShort, fundingRate, estimatedFundingCostPct);
    const totalFrictionPct = roundTripFrictionPct + liveAdverseFundingPct;
    const frictionPerUnit = entryPrice * (totalFrictionPct / 100.0);

    const netRiskPerUnit = grossRiskPerUnit + frictionPerUnit;
    const netRewardTp1 = grossRewardTp1 - frictionPerUnit;
    const netRewardTp2 = grossRewardTp2 - frictionPerUnit;

    if (netRiskPerUnit <= 0 || netRewardTp2 <= 0) return null;

    const netRrTp1 = Math.max(0, netRewardTp1 / netRiskPerUnit);
    const netRrTp2 = netRewardTp2 / netRiskPerUnit;
    if (!Number.isFinite(netRrTp2) || netRrTp2 <= 0) return null;

    return {
        grossRiskPerUnit,
        grossRiskRewardTp1: grossRewardTp1 / grossRiskPerUnit,
        grossRiskRewardTp2: grossRewardTp2 / grossRiskPerUnit,
        netRiskPerUnit,
        netRiskRewardTp1: netRrTp1,
        netRiskRewardTp2: netRrTp2,
        roundTripFrictionPct,
        estimatedFundingCostPct: liveAdverseFundingPct
    };
}

export function buildLayeredTradePlan(
    decision: "CONFIRMED_LONG" | "CONFIRMED_SHORT" | "NO_TRADE",
    entryPrice: number,
    atr: number,
    supports: number[],
    resistances: number[],
    fundingRate: number | null,
    atrSlMultiplier = 1.5,
    minNetRiskReward = 1.5,
    zoneCandidates: ZoneCandidate[] = [],
    primaryPattern: DetectedChartPattern | null = null,
    structuralInvalidationLevel: number | null = null,
    regime: MarketRegime8 = "WEAK_TREND",
    fibonacci: FibonacciAnalysis | null = null,
    idealEntryZone: [number, number] | null = null
): NetTradePlan | null {
    if (decision === "NO_TRADE" || !Number.isFinite(entryPrice) || entryPrice <= 0) {
        return null;
    }

    const safeAtr = Number.isFinite(atr) && atr > 0 ? Math.max(atr, entryPrice * 0.001) : entryPrice * 0.005;
    const slDistBase = safeAtr * Math.max(0.8, Math.min(3.5, atrSlMultiplier));
    const isShort = decision === "CONFIRMED_SHORT";

    // 1. Stop loss anchored to structural invalidation + 0.25x ATR buffer
    let stopLoss: number;
    let stopLossRationale: string;
    let invalidationCondition: string;

    const patternInv = primaryPattern && primaryPattern.directionIsShort === isShort ? primaryPattern.invalidationLevel : null;

    if (!isShort) {
        const structSup = supports.filter(s => s < entryPrice - safeAtr * 0.35).slice(-1)[0] ?? null;
        const anchors = [patternInv, structuralInvalidationLevel, structSup]
            .filter((a): a is number => a !== null && a < entryPrice - safeAtr * 0.25 && (entryPrice - a) >= slDistBase * 0.55 && (entryPrice - a) <= slDistBase * 1.95);
        const chosenAnchor = anchors.length > 0 ? Math.max(...anchors) : null;

        if (chosenAnchor !== null) {
            stopLoss = Math.max(entryPrice * 0.5, chosenAnchor - safeAtr * 0.25);
            stopLossRationale = `Below structural invalidation ${chosenAnchor.toFixed(4)} + 0.25x ATR buffer`;
        } else {
            stopLoss = Math.max(entryPrice * 0.5, entryPrice - slDistBase);
            stopLossRationale = `ATR (${atrSlMultiplier.toFixed(1)}x) volatility stop below structure`;
        }
        invalidationCondition = `Closed bar below ${stopLoss.toFixed(4)} invalidates bullish thesis`;
    } else {
        const structRes = resistances.filter(r => r > entryPrice + safeAtr * 0.35)[0] ?? null;
        const anchors = [patternInv, structuralInvalidationLevel, structRes]
            .filter((a): a is number => a !== null && a > entryPrice + safeAtr * 0.25 && (a - entryPrice) >= slDistBase * 0.55 && (a - entryPrice) <= slDistBase * 1.95);
        const chosenAnchor = anchors.length > 0 ? Math.min(...anchors) : null;

        if (chosenAnchor !== null) {
            stopLoss = chosenAnchor + safeAtr * 0.25;
            stopLossRationale = `Above structural invalidation ${chosenAnchor.toFixed(4)} + 0.25x ATR buffer`;
        } else {
            stopLoss = entryPrice + slDistBase;
            stopLossRationale = `ATR (${atrSlMultiplier.toFixed(1)}x) volatility stop above structure`;
        }
        invalidationCondition = `Closed bar above ${stopLoss.toFixed(4)} invalidates bearish thesis`;
    }

    const grossRisk = Math.max(safeAtr * 0.45, Math.abs(entryPrice - stopLoss));

    // 2. Discover structural / liquidity targets
    interface RawTarget { price: number; priority: number; label: string; }
    const candidates: RawTarget[] = [];

    if (primaryPattern && primaryPattern.directionIsShort === isShort) {
        const pt = primaryPattern.targetProjection;
        if ((!isShort && pt > entryPrice + grossRisk * 1.05) || (isShort && pt > 0 && pt < entryPrice - grossRisk * 1.05)) {
            candidates.push({ price: pt, priority: 1, label: `${primaryPattern.kind} measured target` });
        }
    }

    zoneCandidates.forEach(z => {
        if (z.isInvalidated) return;
        if (
            z.type === "ORDER_BLOCK_CANDIDATE_BULLISH" ||
            z.type === "ORDER_BLOCK_CANDIDATE_BEARISH" ||
            z.type === "FVG_CANDIDATE_BULLISH" ||
            z.type === "FVG_CANDIDATE_BEARISH"
        ) {
            return;
        }
        const isOpposing = !isShort ? z.direction === "BEARISH" : z.direction === "BULLISH";
        if (!isOpposing) return;
        const p = !isShort ? z.lowPrice : z.highPrice;
        const validAhead = !isShort ? p >= entryPrice + grossRisk * 1.05 : p > 0 && p <= entryPrice - grossRisk * 1.05;
        if (validAhead) {
            const prio =
                z.type === "EQUAL_HIGHS" ||
                z.type === "EQUAL_LOWS" ||
                z.type === "PREV_DAY_HIGH" ||
                z.type === "PREV_DAY_LOW"
                    ? 2
                    : z.type === "MAJOR_RESISTANCE" || z.type === "MAJOR_SUPPORT"
                    ? 3
                    : 4;
            candidates.push({ price: p, priority: prio, label: `${z.type} key level` });
        }
    });

    if (!isShort) {
        resistances.filter(r => r >= entryPrice + grossRisk * 1.05).forEach(r => {
            candidates.push({ price: r, priority: 3, label: `Swing resistance @ ${r.toFixed(4)}` });
        });
    } else {
        supports.filter(s => s > 0 && s <= entryPrice - grossRisk * 1.05).forEach(s => {
            candidates.push({ price: s, priority: 3, label: `Swing support @ ${s.toFixed(4)}` });
        });
    }

    const minExtRr = Math.max(1.4, minNetRiskReward);
    if (fibonacci && fibonacci.valid) {
        for (const ext of fibonacci.extensionLevels) {
            const validExt = !isShort
                ? ext.price >= entryPrice + grossRisk * minExtRr
                : ext.price > 0 && ext.price <= entryPrice - grossRisk * minExtRr;
            if (validExt) {
                candidates.push({ price: ext.price, priority: 5, label: `Fib ${ext.label} extension` });
            }
        }
    }

    if (!isShort) {
        candidates.sort((a, b) => a.price - b.price);
    } else {
        candidates.sort((a, b) => b.price - a.price);
    }

    const minTargetSpacing = Math.max(safeAtr * 0.65, grossRisk * 0.45);
    const distinctTargets: RawTarget[] = [];
    for (const cand of candidates) {
        const prev = distinctTargets[distinctTargets.length - 1];
        if (!prev || Math.abs(cand.price - prev.price) >= minTargetSpacing) {
            distinctTargets.push(cand);
        } else if (cand.priority < prev.priority) {
            distinctTargets[distinctTargets.length - 1] = cand;
        }
        if (distinctTargets.length >= 3) break;
    }

    const hasNearOpposingWall = !isShort
        ? (resistances.some(r => r > entryPrice && r < entryPrice + grossRisk * 2.5) ||
            zoneCandidates.some(z =>
                !z.isInvalidated &&
                z.direction === "BEARISH" &&
                z.type !== "ORDER_BLOCK_CANDIDATE_BEARISH" &&
                z.type !== "FVG_CANDIDATE_BEARISH" &&
                z.lowPrice > entryPrice &&
                z.lowPrice < entryPrice + grossRisk * 2.5
            ))
        : (supports.some(s => s < entryPrice && s > entryPrice - grossRisk * 2.5) ||
            zoneCandidates.some(z =>
                !z.isInvalidated &&
                z.direction === "BULLISH" &&
                z.type !== "ORDER_BLOCK_CANDIDATE_BULLISH" &&
                z.type !== "FVG_CANDIDATE_BULLISH" &&
                z.highPrice < entryPrice &&
                z.highPrice > entryPrice - grossRisk * 2.5
            ));

    let supportedCount = distinctTargets.length;
    let effTp1: number;
    let effTp2: number;
    let effTp3: number;
    let tp1Reason: string;
    let tp2Reason: string | null = null;
    let tp3Reason: string | null = null;

    if (distinctTargets.length === 0) {
        if (hasNearOpposingWall) {
            supportedCount = 1;
            effTp1 = !isShort ? entryPrice + grossRisk * 1.05 : entryPrice - grossRisk * 1.05;
            effTp2 = !isShort ? entryPrice + grossRisk * 1.25 : entryPrice - grossRisk * 1.25;
            effTp3 = !isShort ? entryPrice + grossRisk * 1.50 : entryPrice - grossRisk * 1.50;
            tp1Reason = "Nearest structural clearance";
        } else {
            supportedCount = 3;
            effTp1 = !isShort ? entryPrice + grossRisk * 1.5 : entryPrice - grossRisk * 1.5;
            effTp2 = !isShort ? entryPrice + grossRisk * 2.5 : entryPrice - grossRisk * 2.5;
            effTp3 = !isShort ? entryPrice + grossRisk * 3.5 : entryPrice - grossRisk * 3.5;
            tp1Reason = "Open-sky volatility expansion target (1.5R)";
            tp2Reason = "Open-sky measured continuation target (2.5R)";
            tp3Reason = "Open-sky extended trend runner target (3.5R)";
        }
    } else if (distinctTargets.length === 1 && !hasNearOpposingWall) {
        supportedCount = 2;
        effTp1 = distinctTargets[0].price;
        tp1Reason = distinctTargets[0].label;
        effTp2 = !isShort
            ? Math.max(effTp1 + grossRisk * 0.75, entryPrice + grossRisk * 2.5)
            : Math.min(effTp1 - grossRisk * 0.75, entryPrice - grossRisk * 2.5);
        tp2Reason = "Open-sky measured continuation target (2.5R)";
        effTp3 = !isShort ? effTp2 + grossRisk * 1.0 : effTp2 - grossRisk * 1.0;
        tp3Reason = null;
    } else {
        supportedCount = Math.max(1, Math.min(3, distinctTargets.length));
        effTp1 = distinctTargets[0].price;
        tp1Reason = distinctTargets[0].label;
        effTp2 = distinctTargets.length >= 2
            ? distinctTargets[1].price
            : (!isShort ? effTp1 + grossRisk * 0.75 : effTp1 - grossRisk * 0.75);
        tp2Reason = distinctTargets.length >= 2 ? distinctTargets[1].label : null;
        effTp3 = distinctTargets.length >= 3
            ? distinctTargets[2].price
            : (!isShort ? effTp2 + grossRisk * 0.75 : effTp2 - grossRisk * 0.75);
        tp3Reason = distinctTargets.length >= 3 ? distinctTargets[2].label : null;
    }

    const metrics = calculateFrictionMetrics(
        isShort,
        entryPrice,
        stopLoss,
        effTp1,
        effTp2,
        effTp3,
        fundingRate
    );
    if (!metrics) return null;

    const zoneLow = idealEntryZone ? Math.min(idealEntryZone[0], idealEntryZone[1]) : entryPrice - safeAtr * 0.25;
    const zoneHigh = idealEntryZone ? Math.max(idealEntryZone[0], idealEntryZone[1]) : entryPrice + safeAtr * 0.25;
    const zoneMid = Math.max(1e-9, (zoneLow + zoneHigh) * 0.5);
    const deviationPct = ((entryPrice - zoneMid) / zoneMid) * 100.0;

    const warnings: string[] = [];
    if (regime === "HIGH_VOLATILITY") {
        warnings.push("High Volatility regime active: elevated wick/stop-run risk");
    }
    if (supportedCount < 3) {
        warnings.push(`Only ${supportedCount} structurally supported TP target(s) identified ahead of price`);
    }
    if (Math.abs(deviationPct) > 0.9) {
        warnings.push(`Entry price is ${Math.abs(deviationPct).toFixed(2)}% away from ideal zone midpoint`);
    }

    return {
        direction: decision,
        entryPrice,
        stopLoss,
        takeProfit1: effTp1,
        takeProfit2: effTp2,
        takeProfit3: effTp3,
        grossRiskRewardTp1: metrics.grossRiskRewardTp1,
        grossRiskRewardTp2: metrics.grossRiskRewardTp2,
        netRiskRewardTp1: metrics.netRiskRewardTp1,
        netRiskRewardTp2: metrics.netRiskRewardTp2,
        roundTripFeeAndSlippagePct: metrics.roundTripFrictionPct,
        estimatedFundingCostPct: metrics.estimatedFundingCostPct,
        supportedTakeProfitCount: supportedCount,
        stopLossRationale,
        invalidationCondition,
        tp1Reason,
        tp2Reason,
        tp3Reason,
        entryZoneLow: zoneLow,
        entryZoneHigh: zoneHigh,
        entryDeviationPct: deviationPct,
        riskWarnings: warnings
    };
}
