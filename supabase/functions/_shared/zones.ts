import type { Candle } from "./indicators.ts";
import { BreakoutDirection, type PriceActionSetup } from "./priceAction.ts";

export const ZoneDirection = {
    BULLISH: "BULLISH",
    BEARISH: "BEARISH",
    NEUTRAL: "NEUTRAL"
} as const;
export type ZoneDirection = (typeof ZoneDirection)[keyof typeof ZoneDirection];

export const MarketZoneType = {
    MAJOR_SUPPORT: "MAJOR_SUPPORT",
    MAJOR_RESISTANCE: "MAJOR_RESISTANCE",
    BREAKOUT_RETEST_SUPPORT: "BREAKOUT_RETEST_SUPPORT",
    BREAKOUT_RETEST_RESISTANCE: "BREAKOUT_RETEST_RESISTANCE",
    BUY_SIDE_LIQUIDITY: "BUY_SIDE_LIQUIDITY",
    SELL_SIDE_LIQUIDITY: "SELL_SIDE_LIQUIDITY",
    EQUAL_HIGHS: "EQUAL_HIGHS",
    EQUAL_LOWS: "EQUAL_LOWS",
    PREV_DAY_HIGH: "PREV_DAY_HIGH",
    PREV_DAY_LOW: "PREV_DAY_LOW",
    PREV_SESSION_HIGH: "PREV_SESSION_HIGH",
    PREV_SESSION_LOW: "PREV_SESSION_LOW",
    SWING_LIQUIDITY_HIGH: "SWING_LIQUIDITY_HIGH",
    SWING_LIQUIDITY_LOW: "SWING_LIQUIDITY_LOW",
    LIQUIDITY_SWEEP_BULLISH: "LIQUIDITY_SWEEP_BULLISH",
    LIQUIDITY_SWEEP_BEARISH: "LIQUIDITY_SWEEP_BEARISH",
    DEMAND_ZONE: "DEMAND_ZONE",
    SUPPLY_ZONE: "SUPPLY_ZONE",
    ORDER_BLOCK_BULLISH: "ORDER_BLOCK_BULLISH",
    ORDER_BLOCK_BEARISH: "ORDER_BLOCK_BEARISH",
    FVG_BULLISH: "FVG_BULLISH",
    FVG_BEARISH: "FVG_BEARISH",
    ORDER_BLOCK_CANDIDATE_BULLISH: "ORDER_BLOCK_CANDIDATE_BULLISH",
    ORDER_BLOCK_CANDIDATE_BEARISH: "ORDER_BLOCK_CANDIDATE_BEARISH",
    FVG_CANDIDATE_BULLISH: "FVG_CANDIDATE_BULLISH",
    FVG_CANDIDATE_BEARISH: "FVG_CANDIDATE_BEARISH"
} as const;
export type MarketZoneType = (typeof MarketZoneType)[keyof typeof MarketZoneType];

export interface LiquidityPool {
    type: MarketZoneType | string;
    price: number;
    interactionCount: number;
    barIndex: number;
    isSwept?: boolean;
    sweepAgeBars?: number | null;
    sweepConfirmedByClose?: boolean;
}

export interface LiquiditySweep {
    levelPrice: number;
    poolType: MarketZoneType | string;
    isBullishReclaim: boolean;
    sweepBarAge: number;
    wickDepthAtr: number;
    volumeRatio?: number;
    confirmedByClose: boolean;
}

export interface InstitutionalZone {
    kind: "ORDER_BLOCK" | "SUPPLY_ZONE" | "DEMAND_ZONE";
    direction: ZoneDirection;
    lowPrice: number;
    highPrice: number;
    midpoint: number;
    originAgeBars: number;
    touchCount: number;
    isMitigated: boolean;
    hasImpulseConfirmation: boolean;
    barIndex: number;
    mitigated: boolean;
}

export type OrderBlock = InstitutionalZone;

export interface FairValueGap {
    direction: ZoneDirection;
    lowPrice: number;
    highPrice: number;
    midpoint: number;
    ageBars: number;
    sizeAtr: number;
    barIndex: number;
    mitigated: boolean;
}

export interface PremiumDiscountZone {
    rangeLow: number;
    rangeHigh: number;
    equilibrium: number;
    currentPercentile: number; // 0.0 to 1.0
    rangePositionPct: number; // 0 to 100
    zone: "DISCOUNT" | "PREMIUM" | "EQUILIBRIUM";
}

export interface SmartMoneyAnalysis {
    activeOrderBlocks: OrderBlock[];
    activeFvgs: FairValueGap[];
    supplyZones: InstitutionalZone[];
    demandZones: InstitutionalZone[];
    premiumDiscount: PremiumDiscountZone | null;
    alignedBullishConfluence: boolean;
    alignedBearishConfluence: boolean;
    summary: string;
}

export interface LiquidityAnalysis {
    buySidePools: LiquidityPool[];
    sellSidePools: LiquidityPool[];
    equalHighs: LiquidityPool[];
    equalLows: LiquidityPool[];
    latestSweep: LiquiditySweep | null;
    summary: string;
    previousDayHigh: number | null;
    previousDayLow: number | null;
    previousSessionHigh: number | null;
    previousSessionLow: number | null;
    stopHuntDetected: boolean;
    reclaimConfirmed: boolean;
}

export interface ZoneCandidate {
    id: string;
    type: MarketZoneType;
    direction: ZoneDirection;
    lowPrice: number;
    highPrice: number;
    midpointPrice: number;
    strengthScore: number;
    distanceAtr: number;
    isInvalidated: boolean;
}

export interface ZoneLiquidityReport {
    zones: ZoneCandidate[];
    nearestSupportZone: ZoneCandidate | null;
    nearestResistanceZone: ZoneCandidate | null;
    latestSweep: LiquiditySweep | null;
    summary: string;
}

const DAY_MS = 86_400_000;
const SESSION_MS = 8 * 3_600_000;

function clusterEqualPivots(pivots: [number, number][], tolerance: number): [number, number][][] {
    if (pivots.length === 0) return [];
    const sorted = [...pivots].sort((a, b) => a[1] - b[1]);
    const clusters: [number, number][][] = [];
    for (const p of sorted) {
        const existing = clusters[clusters.length - 1];
        if (existing) {
            const avg = existing.reduce((s, x) => s + x[1], 0) / existing.length;
            if (Math.abs(p[1] - avg) <= tolerance) {
                existing.push(p);
                continue;
            }
        }
        clusters.push([p]);
    }
    return clusters;
}

function extractPreviousBucketExtremes(
    candles: Candle[],
    evalIndex: number,
    bucketDurationMs: number,
    minBarsInBucket: number
): { high: number; low: number; endBarIdx: number } | null {
    const currentBucket = Math.floor(candles[evalIndex].openTime / bucketDurationMs);
    let targetBucket: number | null = null;
    let high = -Infinity;
    let low = Infinity;
    let endBarIdx = -1;
    let count = 0;

    for (let i = evalIndex - 1; i >= 0; i--) {
        const b = Math.floor(candles[i].openTime / bucketDurationMs);
        if (b < currentBucket) {
            if (targetBucket === null) targetBucket = b;
            if (b === targetBucket) {
                high = Math.max(high, candles[i].high);
                low = Math.min(low, candles[i].low);
                if (endBarIdx < 0) endBarIdx = i;
                count++;
            } else {
                break;
            }
        }
    }
    return targetBucket !== null && count >= minBarsInBucket && endBarIdx >= 0
        ? { high, low, endBarIdx }
        : null;
}

function evaluateSweepOnPool(
    candles: Candle[],
    volumeSma20: (number | null)[],
    levelPrice: number,
    isBuySide: boolean,
    knownAt: number,
    evalIndex: number,
    safeAtr: number,
    minPierce: number,
    poolType: MarketZoneType
): { wasBreachedOrSwept: boolean; sweepEvent: LiquiditySweep | null } {
    let breached = false;
    let latestSweep: LiquiditySweep | null = null;

    for (let k = knownAt + 1; k <= evalIndex; k++) {
        const c = candles[k];
        const range = Math.max(1e-9, c.high - c.low);
        const volSma = volumeSma20[k] ?? c.volume;
        const volRatio = volSma > 0.0 ? c.volume / volSma : 1.0;
        const cIsBullish = c.close >= c.open;

        if (isBuySide) {
            if (c.close > levelPrice + minPierce) {
                breached = true;
            } else if (c.high > levelPrice + minPierce && c.close < levelPrice) {
                breached = true;
                const wickAtr = (c.high - levelPrice) / safeAtr;
                const upperWickRatio = (c.high - Math.max(c.open, c.close)) / range;
                const closePos = (c.close - c.low) / range;
                const confirmed = wickAtr >= 0.10 &&
                    (upperWickRatio >= 0.30 || (!cIsBullish && closePos <= 0.45)) &&
                    volRatio >= 0.85;
                latestSweep = {
                    poolType,
                    levelPrice,
                    isBullishReclaim: false,
                    sweepBarAge: evalIndex - k,
                    wickDepthAtr: wickAtr,
                    volumeRatio: volRatio,
                    confirmedByClose: confirmed
                };
            }
        } else {
            if (c.close < levelPrice - minPierce) {
                breached = true;
            } else if (c.low < levelPrice - minPierce && c.close > levelPrice) {
                breached = true;
                const wickAtr = (levelPrice - c.low) / safeAtr;
                const lowerWickRatio = (Math.min(c.open, c.close) - c.low) / range;
                const closePos = (c.close - c.low) / range;
                const confirmed = wickAtr >= 0.10 &&
                    (lowerWickRatio >= 0.30 || (cIsBullish && closePos >= 0.55)) &&
                    volRatio >= 0.85;
                latestSweep = {
                    poolType,
                    levelPrice,
                    isBullishReclaim: true,
                    sweepBarAge: evalIndex - k,
                    wickDepthAtr: wickAtr,
                    volumeRatio: volRatio,
                    confirmedByClose: confirmed
                };
            }
        }
    }
    return { wasBreachedOrSwept: breached, sweepEvent: latestSweep };
}

export function analyzeLiquidity(
    candles: Candle[],
    pivotHighs: [number, number][],
    pivotLows: [number, number][],
    atr: number,
    evalIndex = candles.length - 1,
    volumeSma20: (number | null)[] = [],
    rightBars = 2
): LiquidityAnalysis {
    if (candles.length === 0 || evalIndex < 15 || evalIndex > candles.length - 1) {
        return {
            buySidePools: [],
            sellSidePools: [],
            equalHighs: [],
            equalLows: [],
            latestSweep: null,
            summary: "Insufficient history for liquidity mapping",
            previousDayHigh: null,
            previousDayLow: null,
            previousSessionHigh: null,
            previousSessionLow: null,
            stopHuntDetected: false,
            reclaimConfirmed: false
        };
    }

    const current = candles[evalIndex];
    const safeAtr = Math.max(atr, current.close * 0.001);
    const eqTol = Math.max(current.close * 0.0025, safeAtr * 0.28);
    const minPierce = Math.max(current.close * 0.0005, safeAtr * 0.08);

    const highClusters = clusterEqualPivots(pivotHighs, eqTol);
    const lowClusters = clusterEqualPivots(pivotLows, eqTol);

    const buyPools: LiquidityPool[] = [];
    const sellPools: LiquidityPool[] = [];
    const recentSweeps: LiquiditySweep[] = [];

    for (const cluster of highClusters) {
        const minIdx = Math.min(...cluster.map(p => p[0]));
        const maxIdx = Math.max(...cluster.map(p => p[0]));
        const isEq = cluster.length >= 2 && (maxIdx - minIdx) >= 4;
        const poolType = isEq ? MarketZoneType.EQUAL_HIGHS : MarketZoneType.SWING_LIQUIDITY_HIGH;
        const levelPrice = Math.max(...cluster.map(p => p[1]));
        const knownAt = Math.min(evalIndex, maxIdx + rightBars);

        const sweepCheck = evaluateSweepOnPool(
            candles, volumeSma20, levelPrice, true, knownAt, evalIndex, safeAtr, minPierce, poolType
        );
        if (levelPrice > current.close || (sweepCheck.sweepEvent && sweepCheck.sweepEvent.sweepBarAge <= 4)) {
            buyPools.push({
                type: poolType,
                price: levelPrice,
                interactionCount: cluster.length,
                barIndex: maxIdx,
                isSwept: sweepCheck.wasBreachedOrSwept,
                sweepAgeBars: sweepCheck.sweepEvent?.sweepBarAge ?? null,
                sweepConfirmedByClose: sweepCheck.sweepEvent?.confirmedByClose === true
            });
        }
        if (sweepCheck.sweepEvent && sweepCheck.sweepEvent.sweepBarAge <= 4) {
            recentSweeps.push(sweepCheck.sweepEvent);
        }
    }

    for (const cluster of lowClusters) {
        const minIdx = Math.min(...cluster.map(p => p[0]));
        const maxIdx = Math.max(...cluster.map(p => p[0]));
        const isEq = cluster.length >= 2 && (maxIdx - minIdx) >= 4;
        const poolType = isEq ? MarketZoneType.EQUAL_LOWS : MarketZoneType.SWING_LIQUIDITY_LOW;
        const levelPrice = Math.min(...cluster.map(p => p[1]));
        const knownAt = Math.min(evalIndex, maxIdx + rightBars);

        const sweepCheck = evaluateSweepOnPool(
            candles, volumeSma20, levelPrice, false, knownAt, evalIndex, safeAtr, minPierce, poolType
        );
        if (levelPrice < current.close || (sweepCheck.sweepEvent && sweepCheck.sweepEvent.sweepBarAge <= 4)) {
            sellPools.push({
                type: poolType,
                price: levelPrice,
                interactionCount: cluster.length,
                barIndex: maxIdx,
                isSwept: sweepCheck.wasBreachedOrSwept,
                sweepAgeBars: sweepCheck.sweepEvent?.sweepBarAge ?? null,
                sweepConfirmedByClose: sweepCheck.sweepEvent?.confirmedByClose === true
            });
        }
        if (sweepCheck.sweepEvent && sweepCheck.sweepEvent.sweepBarAge <= 4) {
            recentSweeps.push(sweepCheck.sweepEvent);
        }
    }

    const prevDay = extractPreviousBucketExtremes(candles, evalIndex, DAY_MS, 2);
    const prevSession = extractPreviousBucketExtremes(candles, evalIndex, SESSION_MS, 2);

    const periodLevels: { poolType: MarketZoneType; price: number; endBarIdx: number; isBuySide: boolean }[] = [];
    if (prevDay) {
        periodLevels.push({ poolType: MarketZoneType.PREV_DAY_HIGH, price: prevDay.high, endBarIdx: prevDay.endBarIdx, isBuySide: true });
        periodLevels.push({ poolType: MarketZoneType.PREV_DAY_LOW, price: prevDay.low, endBarIdx: prevDay.endBarIdx, isBuySide: false });
    }
    if (prevSession) {
        periodLevels.push({ poolType: MarketZoneType.PREV_SESSION_HIGH, price: prevSession.high, endBarIdx: prevSession.endBarIdx, isBuySide: true });
        periodLevels.push({ poolType: MarketZoneType.PREV_SESSION_LOW, price: prevSession.low, endBarIdx: prevSession.endBarIdx, isBuySide: false });
    }

    for (const meta of periodLevels) {
        const sweepCheck = evaluateSweepOnPool(
            candles, volumeSma20, meta.price, meta.isBuySide, meta.endBarIdx, evalIndex, safeAtr, minPierce, meta.poolType
        );
        const pool: LiquidityPool = {
            type: meta.poolType,
            price: meta.price,
            interactionCount: 1,
            barIndex: meta.endBarIdx,
            isSwept: sweepCheck.wasBreachedOrSwept,
            sweepAgeBars: sweepCheck.sweepEvent?.sweepBarAge ?? null,
            sweepConfirmedByClose: sweepCheck.sweepEvent?.confirmedByClose === true
        };
        if (meta.isBuySide) {
            if (meta.price > current.close || (sweepCheck.sweepEvent && sweepCheck.sweepEvent.sweepBarAge <= 4)) {
                buyPools.push(pool);
            }
        } else {
            if (meta.price < current.close || (sweepCheck.sweepEvent && sweepCheck.sweepEvent.sweepBarAge <= 4)) {
                sellPools.push(pool);
            }
        }
        if (sweepCheck.sweepEvent && sweepCheck.sweepEvent.sweepBarAge <= 4) {
            recentSweeps.push(sweepCheck.sweepEvent);
        }
    }

    const sortedBuyPools = buyPools
        .sort((a, b) => Math.abs(a.price - current.close) - Math.abs(b.price - current.close))
        .slice(0, 6);
    const sortedSellPools = sellPools
        .sort((a, b) => Math.abs(current.close - a.price) - Math.abs(current.close - b.price))
        .slice(0, 6);
    const equalHighs = sortedBuyPools.filter(p => p.type === MarketZoneType.EQUAL_HIGHS);
    const equalLows = sortedSellPools.filter(p => p.type === MarketZoneType.EQUAL_LOWS);

    recentSweeps.sort((a, b) => {
        const confDiff = (a.confirmedByClose ? 0 : 1) - (b.confirmedByClose ? 0 : 1);
        if (confDiff !== 0) return confDiff;
        const ageDiff = a.sweepBarAge - b.sweepBarAge;
        if (ageDiff !== 0) return ageDiff;
        return b.wickDepthAtr - a.wickDepthAtr;
    });
    const latestSweep = recentSweeps[0] ?? null;

    let summary = `BSL: ${sortedBuyPools.length} (${equalHighs.length} EQH) • SSL: ${sortedSellPools.length} (${equalLows.length} EQL)`;
    if (prevDay) summary += " • PDH/PDL mapped";
    if (latestSweep) {
        const tag = latestSweep.isBullishReclaim ? "Bullish SSL Sweep" : "Bearish BSL Sweep";
        const conf = latestSweep.confirmedByClose ? "Reclaim Confirmed" : "Unconfirmed Stop Hunt";
        summary += ` • ${tag} (${conf}, ${latestSweep.sweepBarAge}b)`;
    }

    return {
        buySidePools: sortedBuyPools,
        sellSidePools: sortedSellPools,
        equalHighs,
        equalLows,
        latestSweep,
        summary,
        previousDayHigh: prevDay?.high ?? null,
        previousDayLow: prevDay?.low ?? null,
        previousSessionHigh: prevSession?.high ?? null,
        previousSessionLow: prevSession?.low ?? null,
        stopHuntDetected: latestSweep !== null,
        reclaimConfirmed: latestSweep?.confirmedByClose === true
    };
}

export function analyzeSmartMoney(
    candles: Candle[],
    pivotHighs: [number, number][],
    pivotLows: [number, number][],
    atr: number,
    evalIndex = candles.length - 1
): SmartMoneyAnalysis {
    if (candles.length === 0 || evalIndex < 15 || evalIndex > candles.length - 1) {
        return {
            activeOrderBlocks: [],
            activeFvgs: [],
            supplyZones: [],
            demandZones: [],
            premiumDiscount: null,
            alignedBullishConfluence: false,
            alignedBearishConfluence: false,
            summary: "Insufficient history for SMC zones"
        };
    }

    const current = candles[evalIndex];
    const safeAtr = Math.max(atr, current.close * 0.001);

    // 1. Fair Value Gaps
    const fvgStart = Math.max(2, evalIndex - 60);
    const minGap = safeAtr * 0.15;
    const fvgs: FairValueGap[] = [];
    for (let i = fvgStart; i <= evalIndex; i++) {
        const c0 = candles[i - 2];
        const c1 = candles[i - 1];
        const c2 = candles[i];
        const c1Bull = c1.close >= c1.open;

        if (c0.high < c2.low && (c2.low - c0.high) >= minGap && c1Bull) {
            const bottom = c0.high;
            const top = c2.low;
            const span = top - bottom;
            let mitigated = false;
            for (let m = i + 1; m <= evalIndex; m++) {
                if (candles[m].close < bottom || candles[m].low <= bottom + span * 0.15) {
                    mitigated = true;
                    break;
                }
            }
            if (!mitigated) {
                fvgs.push({
                    direction: ZoneDirection.BULLISH,
                    lowPrice: bottom,
                    highPrice: top,
                    midpoint: (top + bottom) * 0.5,
                    ageBars: evalIndex - i,
                    sizeAtr: span / safeAtr,
                    barIndex: i - 1,
                    mitigated: false
                });
            }
        } else if (c0.low > c2.high && (c0.low - c2.high) >= minGap && !c1Bull) {
            const top = c0.low;
            const bottom = c2.high;
            const span = top - bottom;
            let mitigated = false;
            for (let m = i + 1; m <= evalIndex; m++) {
                if (candles[m].close > top || candles[m].high >= top - span * 0.15) {
                    mitigated = true;
                    break;
                }
            }
            if (!mitigated) {
                fvgs.push({
                    direction: ZoneDirection.BEARISH,
                    lowPrice: bottom,
                    highPrice: top,
                    midpoint: (top + bottom) * 0.5,
                    ageBars: evalIndex - i,
                    sizeAtr: span / safeAtr,
                    barIndex: i - 1,
                    mitigated: false
                });
            }
        }
    }
    const activeFvgs = fvgs
        .sort((a, b) => Math.abs(a.midpoint - current.close) - Math.abs(b.midpoint - current.close))
        .slice(0, 6);

    // 2. Order Blocks (3-bar impulsive displacement lookahead)
    const obStart = Math.max(3, evalIndex - 70);
    const obMax = Math.max(obStart, evalIndex - 2);
    const obList: InstitutionalZone[] = [];

    for (let i = obStart; i <= obMax; i++) {
        const origin = candles[i];
        const originBull = origin.close >= origin.open;
        const endCheck = Math.min(evalIndex, i + 3);

        if (!originBull) {
            let impulseIdx: number | null = null;
            for (let d = i + 1; d <= endCheck; d++) {
                const dc = candles[d];
                if (dc.close >= dc.open && (dc.close - dc.open) >= safeAtr * 0.85 && dc.close > origin.high) {
                    impulseIdx = d;
                    break;
                }
            }
            if (impulseIdx !== null) {
                const zoneLow = origin.low;
                const zoneHigh = Math.max(origin.open, origin.close);
                let mitigated = false;
                let touches = 0;
                for (let k = impulseIdx + 1; k <= evalIndex; k++) {
                    const ck = candles[k];
                    if (ck.close < zoneLow) {
                        mitigated = true;
                        break;
                    }
                    if (ck.low <= zoneHigh && ck.close >= zoneLow) touches++;
                }
                if (!mitigated) {
                    obList.push({
                        kind: "ORDER_BLOCK",
                        direction: ZoneDirection.BULLISH,
                        highPrice: zoneHigh,
                        lowPrice: zoneLow,
                        midpoint: (zoneHigh + zoneLow) * 0.5,
                        originAgeBars: evalIndex - i,
                        touchCount: touches,
                        isMitigated: false,
                        hasImpulseConfirmation: true,
                        barIndex: i,
                        mitigated: false
                    });
                }
            }
        } else {
            let impulseIdx: number | null = null;
            for (let d = i + 1; d <= endCheck; d++) {
                const dc = candles[d];
                if (dc.close < dc.open && (dc.open - dc.close) >= safeAtr * 0.85 && dc.close < origin.low) {
                    impulseIdx = d;
                    break;
                }
            }
            if (impulseIdx !== null) {
                const zoneHigh = origin.high;
                const zoneLow = Math.min(origin.open, origin.close);
                let mitigated = false;
                let touches = 0;
                for (let k = impulseIdx + 1; k <= evalIndex; k++) {
                    const ck = candles[k];
                    if (ck.close > zoneHigh) {
                        mitigated = true;
                        break;
                    }
                    if (ck.high >= zoneLow && ck.close <= zoneHigh) touches++;
                }
                if (!mitigated) {
                    obList.push({
                        kind: "ORDER_BLOCK",
                        direction: ZoneDirection.BEARISH,
                        highPrice: zoneHigh,
                        lowPrice: zoneLow,
                        midpoint: (zoneHigh + zoneLow) * 0.5,
                        originAgeBars: evalIndex - i,
                        touchCount: touches,
                        isMitigated: false,
                        hasImpulseConfirmation: true,
                        barIndex: i,
                        mitigated: false
                    });
                }
            }
        }
    }

    const activeOrderBlocks = obList
        .sort((a, b) => Math.abs(a.midpoint - current.close) - Math.abs(b.midpoint - current.close))
        .slice(0, 6);

    // 3. Demand & Supply Zones
    const demandZones: InstitutionalZone[] = activeOrderBlocks
        .filter(z => z.direction === ZoneDirection.BULLISH)
        .map(z => ({ ...z, kind: "DEMAND_ZONE" }));

    for (const [pIdx, lowPrice] of pivotLows) {
        if (pIdx < 0 || pIdx >= candles.length) continue;
        const c = candles[pIdx];
        const zoneHigh = Math.max(lowPrice + safeAtr * 0.25, Math.min(c.open, c.close));
        if (zoneHigh <= current.close * 1.01) {
            const covered = demandZones.some(z => Math.abs(z.midpoint - lowPrice) <= safeAtr * 0.45);
            if (!covered) {
                let broken = false;
                let touches = 0;
                for (let k = pIdx + 3; k <= evalIndex; k++) {
                    if (candles[k].close < lowPrice) {
                        broken = true;
                        break;
                    }
                    if (candles[k].low <= zoneHigh && candles[k].close >= lowPrice) touches++;
                }
                if (!broken) {
                    demandZones.push({
                        kind: "DEMAND_ZONE",
                        direction: ZoneDirection.BULLISH,
                        highPrice: zoneHigh,
                        lowPrice,
                        midpoint: (zoneHigh + lowPrice) * 0.5,
                        originAgeBars: evalIndex - pIdx,
                        touchCount: touches,
                        isMitigated: false,
                        hasImpulseConfirmation: false,
                        barIndex: pIdx,
                        mitigated: false
                    });
                }
            }
        }
    }
    const sortedDemandZones = demandZones
        .sort((a, b) => Math.abs(current.close - a.midpoint) - Math.abs(current.close - b.midpoint))
        .slice(0, 5);

    const supplyZones: InstitutionalZone[] = activeOrderBlocks
        .filter(z => z.direction === ZoneDirection.BEARISH)
        .map(z => ({ ...z, kind: "SUPPLY_ZONE" }));

    for (const [pIdx, highPrice] of pivotHighs) {
        if (pIdx < 0 || pIdx >= candles.length) continue;
        const c = candles[pIdx];
        const zoneLow = Math.min(highPrice - safeAtr * 0.25, Math.max(c.open, c.close));
        if (zoneLow >= current.close * 0.99) {
            const covered = supplyZones.some(z => Math.abs(z.midpoint - highPrice) <= safeAtr * 0.45);
            if (!covered) {
                let broken = false;
                let touches = 0;
                for (let k = pIdx + 3; k <= evalIndex; k++) {
                    if (candles[k].close > highPrice) {
                        broken = true;
                        break;
                    }
                    if (candles[k].high >= zoneLow && candles[k].close <= highPrice) touches++;
                }
                if (!broken) {
                    supplyZones.push({
                        kind: "SUPPLY_ZONE",
                        direction: ZoneDirection.BEARISH,
                        highPrice,
                        lowPrice: zoneLow,
                        midpoint: (highPrice + zoneLow) * 0.5,
                        originAgeBars: evalIndex - pIdx,
                        touchCount: touches,
                        isMitigated: false,
                        hasImpulseConfirmation: false,
                        barIndex: pIdx,
                        mitigated: false
                    });
                }
            }
        }
    }
    const sortedSupplyZones = supplyZones
        .sort((a, b) => Math.abs(a.midpoint - current.close) - Math.abs(b.midpoint - current.close))
        .slice(0, 5);

    // 4. Premium / Discount Dealing Range
    const minIdx = Math.max(0, evalIndex - 80);
    const recentHighs = pivotHighs.filter(p => p[0] >= minIdx).map(p => p[1]);
    const recentLows = pivotLows.filter(p => p[0] >= minIdx).map(p => p[1]);
    const windowSlice = candles.slice(Math.max(0, evalIndex - 40), evalIndex + 1);
    const windowMaxHigh = Math.max(...windowSlice.map(c => c.high));
    const windowMinLow = Math.min(...windowSlice.map(c => c.low));

    const dealingHigh = Math.max(recentHighs.length > 0 ? Math.max(...recentHighs) : windowMaxHigh, current.high);
    const dealingLow = Math.min(recentLows.length > 0 ? Math.min(...recentLows) : windowMinLow, current.low);
    const span = Math.max(safeAtr, dealingHigh - dealingLow);
    const equilibrium = (dealingHigh + dealingLow) * 0.5;
    const rangePositionPct = Math.max(0.0, Math.min(100.0, ((current.close - dealingLow) / span) * 100.0));
    const zone: PremiumDiscountZone["zone"] =
        rangePositionPct < 45.0 ? "DISCOUNT"
        : rangePositionPct > 55.0 ? "PREMIUM"
        : "EQUILIBRIUM";

    const premiumDiscount: PremiumDiscountZone = {
        rangeLow: dealingLow,
        rangeHigh: dealingHigh,
        equilibrium,
        currentPercentile: rangePositionPct / 100.0,
        rangePositionPct,
        zone
    };

    const zoneProximityTol = safeAtr * 0.40;
    const nearBullFvg = activeFvgs.some(
        it => it.direction === ZoneDirection.BULLISH &&
            current.low <= it.highPrice + zoneProximityTol &&
            current.close >= it.lowPrice - zoneProximityTol
    );
    const nearBearFvg = activeFvgs.some(
        it => it.direction === ZoneDirection.BEARISH &&
            current.high >= it.lowPrice - zoneProximityTol &&
            current.close <= it.highPrice + zoneProximityTol
    );
    const nearDemandOrBullOb = [...sortedDemandZones, ...activeOrderBlocks.filter(it => it.direction === ZoneDirection.BULLISH)]
        .some(it => current.low <= it.highPrice + zoneProximityTol && current.close >= it.lowPrice - zoneProximityTol);
    const nearSupplyOrBearOb = [...sortedSupplyZones, ...activeOrderBlocks.filter(it => it.direction === ZoneDirection.BEARISH)]
        .some(it => current.high >= it.lowPrice - zoneProximityTol && current.close <= it.highPrice + zoneProximityTol);

    const inDiscountOrEq = zone === "DISCOUNT" || zone === "EQUILIBRIUM";
    const inPremiumOrEq = zone === "PREMIUM" || zone === "EQUILIBRIUM";

    const alignedBullishConfluence = (nearBullFvg || nearDemandOrBullOb) && inDiscountOrEq;
    const alignedBearishConfluence = (nearBearFvg || nearSupplyOrBearOb) && inPremiumOrEq;

    const summary = `${zone} (${rangePositionPct.toFixed(0)}%) • FVG ${activeFvgs.length} • OB ${activeOrderBlocks.length} • S/D ${sortedSupplyZones.length}/${sortedDemandZones.length}`;

    return {
        activeOrderBlocks,
        activeFvgs,
        supplyZones: sortedSupplyZones,
        demandZones: sortedDemandZones,
        premiumDiscount,
        alignedBullishConfluence,
        alignedBearishConfluence,
        summary
    };
}

export function buildZoneLiquidityReport(
    candles: Candle[],
    atr: number,
    liquidity: LiquidityAnalysis,
    smc: SmartMoneyAnalysis,
    evalIndex = candles.length - 1,
    entryPa?: PriceActionSetup
): ZoneLiquidityReport {
    if (candles.length === 0) {
        return {
            zones: [],
            nearestSupportZone: null,
            nearestResistanceZone: null,
            latestSweep: null,
            summary: "Unavailable — no closed candles"
        };
    }

    const lastCandle = candles[evalIndex];
    const currentPrice = lastCandle.close;
    const safeAtr = Math.max(atr, currentPrice * 0.001);
    const bandHalfWidth = safeAtr * 0.22;
    const zones: ZoneCandidate[] = [];

    function addZone(
        id: string,
        type: MarketZoneType,
        direction: ZoneDirection,
        low: number,
        high: number,
        strength: number,
        isInvalidated: boolean
    ) {
        if (!Number.isFinite(low) || !Number.isFinite(high) || low <= 0 || high <= 0) return;
        const lo = Math.min(low, high);
        const hi = Math.max(low, high);
        const mid = (lo + hi) * 0.5;
        zones.push({
            id,
            type,
            direction,
            lowPrice: lo,
            highPrice: hi,
            midpointPrice: mid,
            strengthScore: Math.max(0, Math.min(100, strength)),
            distanceAtr: Math.abs(currentPrice - mid) / safeAtr,
            isInvalidated
        });
    }

    // 1. Structural S&R Levels
    if (entryPa) {
        entryPa.supportLevels.forEach((lvl, idx) => {
            const strength = Math.max(30, Math.min(96, 45 + lvl.reactionCount * 12 + Math.trunc(lvl.rejectionStrength * 20)));
            addZone(`sr_sup_${idx}`, MarketZoneType.MAJOR_SUPPORT, ZoneDirection.BULLISH, lvl.price - bandHalfWidth, lvl.price + bandHalfWidth, strength, lvl.isInvalidated);
        });
        entryPa.resistanceLevels.forEach((lvl, idx) => {
            const strength = Math.max(30, Math.min(96, 45 + lvl.reactionCount * 12 + Math.trunc(lvl.rejectionStrength * 20)));
            addZone(`sr_res_${idx}`, MarketZoneType.MAJOR_RESISTANCE, ZoneDirection.BEARISH, lvl.price - bandHalfWidth, lvl.price + bandHalfWidth, strength, lvl.isInvalidated);
        });

        // 2. Breakout-Retest Flipped Zone
        if (entryPa.breakoutRetest === BreakoutDirection.BULLISH) {
            const anchor = entryPa.supportLevels[0]?.price ?? (lastCandle.low + bandHalfWidth);
            addZone("retest_bull", MarketZoneType.BREAKOUT_RETEST_SUPPORT, ZoneDirection.BULLISH, anchor - bandHalfWidth, anchor + bandHalfWidth, 84, false);
        } else if (entryPa.breakoutRetest === BreakoutDirection.BEARISH) {
            const anchor = entryPa.resistanceLevels[0]?.price ?? (lastCandle.high - bandHalfWidth);
            addZone("retest_bear", MarketZoneType.BREAKOUT_RETEST_RESISTANCE, ZoneDirection.BEARISH, anchor - bandHalfWidth, anchor + bandHalfWidth, 84, false);
        }
    }

    // 3. Liquidity Pools & Sweeps
    liquidity.buySidePools.forEach((pool, idx) => {
        const zType = pool.type === MarketZoneType.EQUAL_HIGHS ? MarketZoneType.EQUAL_HIGHS
            : pool.type === MarketZoneType.PREV_DAY_HIGH ? MarketZoneType.PREV_DAY_HIGH
            : pool.type === MarketZoneType.PREV_SESSION_HIGH ? MarketZoneType.PREV_SESSION_HIGH
            : MarketZoneType.SWING_LIQUIDITY_HIGH;
        addZone(
            `liq_bsl_${idx}`,
            zType,
            ZoneDirection.BEARISH,
            pool.price - bandHalfWidth * 0.6,
            pool.price + bandHalfWidth * 0.6,
            Math.max(45, Math.min(94, 55 + pool.interactionCount * 12)),
            Boolean(pool.isSwept && !pool.sweepConfirmedByClose)
        );
    });

    liquidity.sellSidePools.forEach((pool, idx) => {
        const zType = pool.type === MarketZoneType.EQUAL_LOWS ? MarketZoneType.EQUAL_LOWS
            : pool.type === MarketZoneType.PREV_DAY_LOW ? MarketZoneType.PREV_DAY_LOW
            : pool.type === MarketZoneType.PREV_SESSION_LOW ? MarketZoneType.PREV_SESSION_LOW
            : MarketZoneType.SWING_LIQUIDITY_LOW;
        addZone(
            `liq_ssl_${idx}`,
            zType,
            ZoneDirection.BULLISH,
            pool.price - bandHalfWidth * 0.6,
            pool.price + bandHalfWidth * 0.6,
            Math.max(45, Math.min(94, 55 + pool.interactionCount * 12)),
            Boolean(pool.isSwept && !pool.sweepConfirmedByClose)
        );
    });

    if (liquidity.latestSweep && liquidity.latestSweep.confirmedByClose) {
        const sw = liquidity.latestSweep;
        const zType = sw.isBullishReclaim ? MarketZoneType.LIQUIDITY_SWEEP_BULLISH : MarketZoneType.LIQUIDITY_SWEEP_BEARISH;
        const dir = sw.isBullishReclaim ? ZoneDirection.BULLISH : ZoneDirection.BEARISH;
        addZone(
            "liq_sweep_latest",
            zType,
            dir,
            sw.levelPrice - bandHalfWidth * 0.6,
            sw.levelPrice + bandHalfWidth * 0.6,
            Math.max(72, Math.min(96, 78 + Math.trunc(sw.wickDepthAtr * 10))),
            false
        );
    }

    // 4. Demand, Supply, OB Candidates & FVG Candidates
    smc.demandZones.forEach((z, idx) => {
        const strength = Math.max(30, Math.min(88, 55 + (z.hasImpulseConfirmation ? 18 : 0) - z.touchCount * 6));
        addZone(`smc_demand_${idx}`, MarketZoneType.DEMAND_ZONE, ZoneDirection.BULLISH, z.lowPrice, z.highPrice, strength, z.isMitigated);
    });
    smc.supplyZones.forEach((z, idx) => {
        const strength = Math.max(30, Math.min(88, 55 + (z.hasImpulseConfirmation ? 18 : 0) - z.touchCount * 6));
        addZone(`smc_supply_${idx}`, MarketZoneType.SUPPLY_ZONE, ZoneDirection.BEARISH, z.lowPrice, z.highPrice, strength, z.isMitigated);
    });
    smc.activeOrderBlocks.forEach((ob, idx) => {
        const zType = ob.direction === ZoneDirection.BULLISH
            ? MarketZoneType.ORDER_BLOCK_CANDIDATE_BULLISH
            : MarketZoneType.ORDER_BLOCK_CANDIDATE_BEARISH;
        const strength = Math.max(25, Math.min(82, 58 - ob.touchCount * 8));
        addZone(`smc_ob_${idx}`, zType, ob.direction, ob.lowPrice, ob.highPrice, strength, ob.mitigated);
    });
    smc.activeFvgs.forEach((fvg, idx) => {
        const zType = fvg.direction === ZoneDirection.BULLISH
            ? MarketZoneType.FVG_CANDIDATE_BULLISH
            : MarketZoneType.FVG_CANDIDATE_BEARISH;
        const strength = Math.max(25, Math.min(78, 52 + Math.trunc(fvg.sizeAtr * 15)));
        addZone(`smc_fvg_${idx}`, zType, fvg.direction, fvg.lowPrice, fvg.highPrice, strength, fvg.mitigated);
    });

    const sortedZones = zones
        .sort((a, b) => {
            const inv = (a.isInvalidated ? 1 : 0) - (b.isInvalidated ? 1 : 0);
            if (inv !== 0) return inv;
            return a.distanceAtr - b.distanceAtr;
        })
        .slice(0, 24);

    const nearestSupport = sortedZones.find(
        z => !z.isInvalidated && z.direction === ZoneDirection.BULLISH && z.midpointPrice <= currentPrice * 1.005
    ) ?? null;
    const nearestResistance = sortedZones.find(
        z => !z.isInvalidated && z.direction === ZoneDirection.BEARISH && z.midpointPrice >= currentPrice * 0.995
    ) ?? null;

    let summary = `${sortedZones.filter(z => !z.isInvalidated).length} active zones`;
    if (nearestSupport) summary += ` • Sup ${nearestSupport.midpointPrice.toFixed(4)} (${nearestSupport.distanceAtr.toFixed(1)} ATR)`;
    if (nearestResistance) summary += ` • Res ${nearestResistance.midpointPrice.toFixed(4)} (${nearestResistance.distanceAtr.toFixed(1)} ATR)`;

    return {
        zones: sortedZones,
        nearestSupportZone: nearestSupport,
        nearestResistanceZone: nearestResistance,
        latestSweep: liquidity.latestSweep,
        summary
    };
}
