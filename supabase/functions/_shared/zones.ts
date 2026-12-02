import type { Candle } from "./indicators.ts";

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
    ORDER_BLOCK_BULLISH: "ORDER_BLOCK_BULLISH",
    ORDER_BLOCK_BEARISH: "ORDER_BLOCK_BEARISH",
    FVG_BULLISH: "FVG_BULLISH",
    FVG_BEARISH: "FVG_BEARISH"
} as const;
export type MarketZoneType = (typeof MarketZoneType)[keyof typeof MarketZoneType];

export interface LiquidityPool {
    type: MarketZoneType;
    price: number;
    interactionCount: number;
    barIndex: number;
}

export interface LiquiditySweep {
    levelPrice: number;
    poolType: MarketZoneType;
    isBullishReclaim: boolean;
    sweepBarAge: number;
    wickDepthAtr: number;
    confirmedByClose: boolean;
}

export interface OrderBlock {
    direction: ZoneDirection;
    lowPrice: number;
    highPrice: number;
    barIndex: number;
    mitigated: boolean;
}

export interface FairValueGap {
    direction: ZoneDirection;
    lowPrice: number;
    highPrice: number;
    barIndex: number;
    mitigated: boolean;
}

export interface PremiumDiscountZone {
    rangeLow: number;
    rangeHigh: number;
    equilibrium: number;
    currentPercentile: number; // 0.0 to 1.0
    zone: "DISCOUNT" | "PREMIUM" | "EQUILIBRIUM";
}

export interface SmartMoneyAnalysis {
    activeOrderBlocks: OrderBlock[];
    activeFvgs: FairValueGap[];
    premiumDiscount: PremiumDiscountZone | null;
    alignedBullishConfluence: boolean;
    alignedBearishConfluence: boolean;
}

export interface LiquidityAnalysis {
    buySidePools: LiquidityPool[];
    sellSidePools: LiquidityPool[];
    equalHighs: LiquidityPool[];
    equalLows: LiquidityPool[];
    latestSweep: LiquiditySweep | null;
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

export function analyzeLiquidity(
    candles: Candle[],
    pivotHighs: [number, number][],
    pivotLows: [number, number][],
    atr: number,
    evalIndex = candles.length - 1
): LiquidityAnalysis {
    const current = candles[evalIndex];
    const safeAtr = Math.max(atr, current.close * 0.001);
    const eqTol = safeAtr * 0.15;

    const buySidePools: LiquidityPool[] = [];
    const sellSidePools: LiquidityPool[] = [];
    const equalHighs: LiquidityPool[] = [];
    const equalLows: LiquidityPool[] = [];

    // Check Equal Highs
    for (let i = 0; i < pivotHighs.length; i++) {
        const ph1 = pivotHighs[i];
        let interactions = 1;
        for (let j = i + 1; j < pivotHighs.length; j++) {
            const ph2 = pivotHighs[j];
            if (Math.abs(ph1[1] - ph2[1]) <= eqTol) {
                interactions++;
            }
        }
        if (interactions >= 2) {
            equalHighs.push({
                type: MarketZoneType.EQUAL_HIGHS,
                price: ph1[1],
                interactionCount: interactions,
                barIndex: ph1[0]
            });
        }
        buySidePools.push({
            type: MarketZoneType.BUY_SIDE_LIQUIDITY,
            price: ph1[1],
            interactionCount: interactions,
            barIndex: ph1[0]
        });
    }

    // Check Equal Lows
    for (let i = 0; i < pivotLows.length; i++) {
        const pl1 = pivotLows[i];
        let interactions = 1;
        for (let j = i + 1; j < pivotLows.length; j++) {
            const pl2 = pivotLows[j];
            if (Math.abs(pl1[1] - pl2[1]) <= eqTol) {
                interactions++;
            }
        }
        if (interactions >= 2) {
            equalLows.push({
                type: MarketZoneType.EQUAL_LOWS,
                price: pl1[1],
                interactionCount: interactions,
                barIndex: pl1[0]
            });
        }
        sellSidePools.push({
            type: MarketZoneType.SELL_SIDE_LIQUIDITY,
            price: pl1[1],
            interactionCount: interactions,
            barIndex: pl1[0]
        });
    }

    // Sweep detection within recent 1..4 bars
    let latestSweep: LiquiditySweep | null = null;
    const sweepLookback = Math.max(0, evalIndex - 4);

    for (let b = evalIndex; b >= sweepLookback; b--) {
        const bar = candles[b];
        const age = evalIndex - b;

        // Check bullish sweep of sell-side liquidity (low dips below pool, closes back above)
        for (const pl of sellSidePools) {
            if (bar.low < pl.price && bar.close > pl.price) {
                const wickDepth = (pl.price - bar.low) / safeAtr;
                if (wickDepth >= 0.20) {
                    latestSweep = {
                        levelPrice: pl.price,
                        poolType: pl.type,
                        isBullishReclaim: true,
                        sweepBarAge: age,
                        wickDepthAtr: wickDepth,
                        confirmedByClose: true
                    };
                    break;
                }
            }
        }
        if (latestSweep) break;

        // Check bearish sweep of buy-side liquidity (high pushes above pool, closes back below)
        for (const ph of buySidePools) {
            if (bar.high > ph.price && bar.close < ph.price) {
                const wickDepth = (bar.high - ph.price) / safeAtr;
                if (wickDepth >= 0.20) {
                    latestSweep = {
                        levelPrice: ph.price,
                        poolType: ph.type,
                        isBullishReclaim: false,
                        sweepBarAge: age,
                        wickDepthAtr: wickDepth,
                        confirmedByClose: true
                    };
                    break;
                }
            }
        }
        if (latestSweep) break;
    }

    return {
        buySidePools,
        sellSidePools,
        equalHighs,
        equalLows,
        latestSweep
    };
}

export function analyzeSmartMoney(
    candles: Candle[],
    pivotHighs: [number, number][],
    pivotLows: [number, number][],
    atr: number,
    evalIndex = candles.length - 1
): SmartMoneyAnalysis {
    const current = candles[evalIndex];
    const safeAtr = Math.max(atr, current.close * 0.001);

    const orderBlocks: OrderBlock[] = [];
    const fvgs: FairValueGap[] = [];

    const obLookbackStart = Math.max(3, evalIndex - 60);

    for (let i = obLookbackStart; i < evalIndex; i++) {
        const c0 = candles[i];
        const c1 = candles[i + 1];

        // Bullish Order Block: Bearish candle followed by strong bullish displacement
        if (c0.close < c0.open && c1.close > c1.open && (c1.close - c1.open) >= safeAtr * 0.9) {
            let mitigated = false;
            for (let m = i + 2; m <= evalIndex; m++) {
                if (candles[m].low < c0.low) {
                    mitigated = true;
                    break;
                }
            }
            if (!mitigated) {
                orderBlocks.push({
                    direction: ZoneDirection.BULLISH,
                    lowPrice: c0.low,
                    highPrice: c0.high,
                    barIndex: i,
                    mitigated: false
                });
            }
        }

        // Bearish Order Block: Bullish candle followed by strong bearish displacement
        if (c0.close > c0.open && c1.close < c1.open && (c1.open - c1.close) >= safeAtr * 0.9) {
            let mitigated = false;
            for (let m = i + 2; m <= evalIndex; m++) {
                if (candles[m].high > c0.high) {
                    mitigated = true;
                    break;
                }
            }
            if (!mitigated) {
                orderBlocks.push({
                    direction: ZoneDirection.BEARISH,
                    lowPrice: c0.low,
                    highPrice: c0.high,
                    barIndex: i,
                    mitigated: false
                });
            }
        }
    }

    // Fair Value Gaps (3-bar pattern: bar[i-2] and bar[i])
    for (let i = obLookbackStart; i <= evalIndex; i++) {
        if (i < 2) continue;
        const cPrev2 = candles[i - 2];
        const cCurr = candles[i];

        // Bullish FVG: cCurr.low > cPrev2.high + gap
        if (cCurr.low > cPrev2.high + safeAtr * 0.15) {
            let mitigated = false;
            for (let m = i + 1; m <= evalIndex; m++) {
                if (candles[m].low <= cPrev2.high) {
                    mitigated = true;
                    break;
                }
            }
            if (!mitigated) {
                fvgs.push({
                    direction: ZoneDirection.BULLISH,
                    lowPrice: cPrev2.high,
                    highPrice: cCurr.low,
                    barIndex: i - 1,
                    mitigated: false
                });
            }
        }

        // Bearish FVG: cCurr.high < cPrev2.low - gap
        if (cCurr.high < cPrev2.low - safeAtr * 0.15) {
            let mitigated = false;
            for (let m = i + 1; m <= evalIndex; m++) {
                if (candles[m].high >= cPrev2.low) {
                    mitigated = true;
                    break;
                }
            }
            if (!mitigated) {
                fvgs.push({
                    direction: ZoneDirection.BEARISH,
                    lowPrice: cCurr.high,
                    highPrice: cPrev2.low,
                    barIndex: i - 1,
                    mitigated: false
                });
            }
        }
    }

    // Dealing range: swing high and low
    let premiumDiscount: PremiumDiscountZone | null = null;
    if (pivotHighs.length > 0 && pivotLows.length > 0) {
        const lastHigh = pivotHighs[pivotHighs.length - 1][1];
        const lastLow = pivotLows[pivotLows.length - 1][1];
        if (lastHigh > lastLow) {
            const eq = (lastHigh + lastLow) * 0.5;
            const pct = (current.close - lastLow) / (lastHigh - lastLow);
            const zone = pct < 0.45 ? "DISCOUNT" : pct > 0.55 ? "PREMIUM" : "EQUILIBRIUM";
            premiumDiscount = {
                rangeLow: lastLow,
                rangeHigh: lastHigh,
                equilibrium: eq,
                currentPercentile: Math.max(0, Math.min(1, pct)),
                zone
            };
        }
    }

    const alignedBullishConfluence =
        (premiumDiscount?.zone === "DISCOUNT" || orderBlocks.some(ob => ob.direction === ZoneDirection.BULLISH)) &&
        fvgs.some(fvg => fvg.direction === ZoneDirection.BULLISH);

    const alignedBearishConfluence =
        (premiumDiscount?.zone === "PREMIUM" || orderBlocks.some(ob => ob.direction === ZoneDirection.BEARISH)) &&
        fvgs.some(fvg => fvg.direction === ZoneDirection.BEARISH);

    return {
        activeOrderBlocks: orderBlocks.slice(-5),
        activeFvgs: fvgs.slice(-5),
        premiumDiscount,
        alignedBullishConfluence,
        alignedBearishConfluence
    };
}

export function buildZoneLiquidityReport(
    candles: Candle[],
    atr: number,
    liquidity: LiquidityAnalysis,
    smc: SmartMoneyAnalysis,
    evalIndex = candles.length - 1
): ZoneLiquidityReport {
    if (candles.length === 0) {
        return {
            zones: [],
            nearestSupportZone: null,
            nearestResistanceZone: null,
            latestSweep: null,
            summary: "No candle data available"
        };
    }

    const currentPrice = candles[evalIndex].close;
    const safeAtr = Math.max(atr, currentPrice * 0.001);
    const zones: ZoneCandidate[] = [];

    // Map Order Blocks to candidates
    smc.activeOrderBlocks.forEach((ob, idx) => {
        const mid = (ob.lowPrice + ob.highPrice) * 0.5;
        zones.push({
            id: `ob_${idx}`,
            type: ob.direction === ZoneDirection.BULLISH ? MarketZoneType.ORDER_BLOCK_BULLISH : MarketZoneType.ORDER_BLOCK_BEARISH,
            direction: ob.direction,
            lowPrice: ob.lowPrice,
            highPrice: ob.highPrice,
            midpointPrice: mid,
            strengthScore: 78,
            distanceAtr: Math.abs(currentPrice - mid) / safeAtr,
            isInvalidated: ob.mitigated
        });
    });

    // Map FVGs to candidates
    smc.activeFvgs.forEach((fvg, idx) => {
        const mid = (fvg.lowPrice + fvg.highPrice) * 0.5;
        zones.push({
            id: `fvg_${idx}`,
            type: fvg.direction === ZoneDirection.BULLISH ? MarketZoneType.FVG_BULLISH : MarketZoneType.FVG_BEARISH,
            direction: fvg.direction,
            lowPrice: fvg.lowPrice,
            highPrice: fvg.highPrice,
            midpointPrice: mid,
            strengthScore: 72,
            distanceAtr: Math.abs(currentPrice - mid) / safeAtr,
            isInvalidated: fvg.mitigated
        });
    });

    // Add Liquidity pools as S/R
    liquidity.buySidePools.forEach((pool, idx) => {
        zones.push({
            id: `bsl_${idx}`,
            type: MarketZoneType.BUY_SIDE_LIQUIDITY,
            direction: ZoneDirection.BEARISH,
            lowPrice: pool.price - safeAtr * 0.1,
            highPrice: pool.price + safeAtr * 0.1,
            midpointPrice: pool.price,
            strengthScore: 65 + pool.interactionCount * 5,
            distanceAtr: Math.abs(currentPrice - pool.price) / safeAtr,
            isInvalidated: false
        });
    });

    liquidity.sellSidePools.forEach((pool, idx) => {
        zones.push({
            id: `ssl_${idx}`,
            type: MarketZoneType.SELL_SIDE_LIQUIDITY,
            direction: ZoneDirection.BULLISH,
            lowPrice: pool.price - safeAtr * 0.1,
            highPrice: pool.price + safeAtr * 0.1,
            midpointPrice: pool.price,
            strengthScore: 65 + pool.interactionCount * 5,
            distanceAtr: Math.abs(currentPrice - pool.price) / safeAtr,
            isInvalidated: false
        });
    });

    const supports = zones.filter(z => z.direction === ZoneDirection.BULLISH && z.midpointPrice <= currentPrice);
    const resistances = zones.filter(z => z.direction === ZoneDirection.BEARISH && z.midpointPrice >= currentPrice);

    supports.sort((a, b) => a.distanceAtr - b.distanceAtr);
    resistances.sort((a, b) => a.distanceAtr - b.distanceAtr);

    const nearestSupport = supports[0] || null;
    const nearestResistance = resistances[0] || null;

    let summary = "Balanced Market Zones";
    if (smc.premiumDiscount) {
        summary = `Dealing Range: ${smc.premiumDiscount.zone} (${(smc.premiumDiscount.currentPercentile * 100).toFixed(0)}%)`;
    }
    if (liquidity.latestSweep) {
        summary += ` • Sweep Confirmed (${liquidity.latestSweep.isBullishReclaim ? "Bullish" : "Bearish"})`;
    }

    return {
        zones,
        nearestSupportZone: nearestSupport,
        nearestResistanceZone: nearestResistance,
        latestSweep: liquidity.latestSweep,
        summary
    };
}
