import type { Candle } from "./indicators.ts";
import { computeAtr } from "./indicators.ts";
import {
    HistoricalStructureType,
    type HistoricalStructureType as HistStructType
} from "./historicalIntelligenceModels.ts";
import { MarketStructureState } from "./structure.ts";

export interface HistoricalStructureItem {
    type: HistStructType;
    candleTime: number;
    priceLevel: number;
    secondaryPriceLevel?: number; // e.g. Zone boundary
    barIndex: number;
    isMitigated: boolean;
    volumeWeight: number;
    description: string;
}

export interface HistoricalMarketStructureReport {
    symbol: string;
    timeframe: string;
    totalSwingsDetected: number;
    swingHighs: HistoricalStructureItem[];
    swingLows: HistoricalStructureItem[];
    bosEvents: HistoricalStructureItem[];
    chochEvents: HistoricalStructureItem[];
    orderBlocks: HistoricalStructureItem[];
    fvgs: HistoricalStructureItem[];
    liquiditySweeps: HistoricalStructureItem[];
    unmitigatedOrderBlocks: HistoricalStructureItem[];
    unfilledFvgs: HistoricalStructureItem[];
    activeLiquidityPools: HistoricalStructureItem[];
    overallStructureState: MarketStructureState;
}

export class HistoricalMarketStructureEngine {
    private readonly swingPivotBars: number;

    constructor(swingPivotBars: number = 3) {
        this.swingPivotBars = Math.max(2, swingPivotBars);
    }

    /**
     * Extracts full causal market structure across historical candles.
     */
    public analyzeStructure(
        symbol: string,
        timeframe: string,
        candles: Candle[]
    ): HistoricalMarketStructureReport {
        if (!candles || candles.length < this.swingPivotBars * 2 + 1) {
            return this.emptyReport(symbol, timeframe);
        }

        const swingHighs: HistoricalStructureItem[] = [];
        const swingLows: HistoricalStructureItem[] = [];
        const bosEvents: HistoricalStructureItem[] = [];
        const chochEvents: HistoricalStructureItem[] = [];
        const orderBlocks: HistoricalStructureItem[] = [];
        const fvgs: HistoricalStructureItem[] = [];
        const liquiditySweeps: HistoricalStructureItem[] = [];

        const atrs = computeAtr(candles, 14);
        const p = this.swingPivotBars;
        const n = candles.length;

        let lastHigh: HistoricalStructureItem | null = null;
        let lastLow: HistoricalStructureItem | null = null;
        let prevHigh: HistoricalStructureItem | null = null;
        let prevLow: HistoricalStructureItem | null = null;
        let currentBias: "BULLISH" | "BEARISH" | "RANGING" = "RANGING";

        // 1. Detect Swings with causal confirmation window
        for (let i = p; i < n - p; i++) {
            const c = candles[i];
            let isHigh = true;
            let isLow = true;

            for (let j = 1; j <= p; j++) {
                if (candles[i - j].high >= c.high || candles[i + j].high > c.high) {
                    isHigh = false;
                }
                if (candles[i - j].low <= c.low || candles[i + j].low < c.low) {
                    isLow = false;
                }
            }

            if (isHigh) {
                const highItem: HistoricalStructureItem = {
                    type: HistoricalStructureType.SWING_HIGH,
                    candleTime: c.openTime,
                    priceLevel: c.high,
                    barIndex: i,
                    isMitigated: false,
                    volumeWeight: c.volume,
                    description: `Swing High at ${c.high.toFixed(4)}`
                };
                swingHighs.push(highItem);

                // Check Liquidity Sweep of previous swing high
                if (lastHigh && c.high > lastHigh.priceLevel && c.close < lastHigh.priceLevel) {
                    liquiditySweeps.push({
                        type: HistoricalStructureType.LIQUIDITY_SWEEP,
                        candleTime: c.openTime,
                        priceLevel: c.high,
                        secondaryPriceLevel: lastHigh.priceLevel,
                        barIndex: i,
                        isMitigated: true,
                        volumeWeight: c.volume,
                        description: `Bearish Liquidity Sweep of Swing High ${lastHigh.priceLevel.toFixed(4)}`
                    });
                }

                prevHigh = lastHigh;
                lastHigh = highItem;
            }

            if (isLow) {
                const lowItem: HistoricalStructureItem = {
                    type: HistoricalStructureType.SWING_LOW,
                    candleTime: c.openTime,
                    priceLevel: c.low,
                    barIndex: i,
                    isMitigated: false,
                    volumeWeight: c.volume,
                    description: `Swing Low at ${c.low.toFixed(4)}`
                };
                swingLows.push(lowItem);

                // Check Liquidity Sweep of previous swing low
                if (lastLow && c.low < lastLow.priceLevel && c.close > lastLow.priceLevel) {
                    liquiditySweeps.push({
                        type: HistoricalStructureType.LIQUIDITY_SWEEP,
                        candleTime: c.openTime,
                        priceLevel: c.low,
                        secondaryPriceLevel: lastLow.priceLevel,
                        barIndex: i,
                        isMitigated: true,
                        volumeWeight: c.volume,
                        description: `Bullish Liquidity Sweep of Swing Low ${lastLow.priceLevel.toFixed(4)}`
                    });
                }

                prevLow = lastLow;
                lastLow = lowItem;
            }
        }

        // 2. Identify BOS, CHoCH, and Order Blocks across bars
        for (let i = 2; i < n; i++) {
            const c = candles[i];
            const prev = candles[i - 1];
            const barAtr = atrs[i] || (c.high - c.low);

            // Fair Value Gaps (FVG)
            if (i >= 2) {
                const bar0 = candles[i - 2];
                // Bullish FVG: Bar 0 High < Bar 2 Low
                if (c.low > bar0.high && barAtr > 0 && (c.low - bar0.high) >= 0.15 * barAtr) {
                    fvgs.push({
                        type: HistoricalStructureType.FVG,
                        candleTime: prev.openTime,
                        priceLevel: bar0.high,
                        secondaryPriceLevel: c.low,
                        barIndex: i - 1,
                        isMitigated: false,
                        volumeWeight: prev.volume,
                        description: `Bullish FVG between ${bar0.high.toFixed(4)} and ${c.low.toFixed(4)}`
                    });
                }
                // Bearish FVG: Bar 0 Low > Bar 2 High
                if (c.high < bar0.low && barAtr > 0 && (bar0.low - c.high) >= 0.15 * barAtr) {
                    fvgs.push({
                        type: HistoricalStructureType.FVG,
                        candleTime: prev.openTime,
                        priceLevel: c.high,
                        secondaryPriceLevel: bar0.low,
                        barIndex: i - 1,
                        isMitigated: false,
                        volumeWeight: prev.volume,
                        description: `Bearish FVG between ${c.high.toFixed(4)} and ${bar0.low.toFixed(4)}`
                    });
                }
            }

            // BOS & CHoCH checks strictly against causally confirmed swings (barIndex + p <= i)
            const priorHighs = swingHighs.filter(s => s.barIndex + p <= i);
            const priorLows = swingLows.filter(s => s.barIndex + p <= i);

            if (priorHighs.length > 0) {
                const recentHigh = priorHighs[priorHighs.length - 1];
                if (prev.close <= recentHigh.priceLevel && c.close > recentHigh.priceLevel) {
                    const isChoch = currentBias === "BEARISH";
                    const eventType = isChoch ? HistoricalStructureType.CHOCH_BULLISH : HistoricalStructureType.BOS_BULLISH;
                    const event: HistoricalStructureItem = {
                        type: eventType,
                        candleTime: c.openTime,
                        priceLevel: recentHigh.priceLevel,
                        barIndex: i,
                        isMitigated: false,
                        volumeWeight: c.volume,
                        description: `${isChoch ? "Bullish CHoCH" : "Bullish BOS"} breaking ${recentHigh.priceLevel.toFixed(4)}`
                    };
                    if (isChoch) {
                        chochEvents.push(event);
                        currentBias = "BULLISH";
                    } else {
                        bosEvents.push(event);
                        currentBias = "BULLISH";
                    }

                    // Order block: The last bearish candle before this bullish break
                    for (let k = i - 1; k >= Math.max(0, i - 6); k--) {
                        if (candles[k].close < candles[k].open) {
                            orderBlocks.push({
                                type: HistoricalStructureType.ORDER_BLOCK,
                                candleTime: candles[k].openTime,
                                priceLevel: candles[k].low,
                                secondaryPriceLevel: candles[k].high,
                                barIndex: k,
                                isMitigated: false,
                                volumeWeight: candles[k].volume,
                                description: `Bullish Order Block at [${candles[k].low.toFixed(4)} - ${candles[k].high.toFixed(4)}]`
                            });
                            break;
                        }
                    }
                }
            }

            if (priorLows.length > 0) {
                const recentLow = priorLows[priorLows.length - 1];
                if (prev.close >= recentLow.priceLevel && c.close < recentLow.priceLevel) {
                    const isChoch = currentBias === "BULLISH";
                    const eventType = isChoch ? HistoricalStructureType.CHOCH_BEARISH : HistoricalStructureType.BOS_BEARISH;
                    const event: HistoricalStructureItem = {
                        type: eventType,
                        candleTime: c.openTime,
                        priceLevel: recentLow.priceLevel,
                        barIndex: i,
                        isMitigated: false,
                        volumeWeight: c.volume,
                        description: `${isChoch ? "Bearish CHoCH" : "Bearish BOS"} breaking ${recentLow.priceLevel.toFixed(4)}`
                    };
                    if (isChoch) {
                        chochEvents.push(event);
                        currentBias = "BEARISH";
                    } else {
                        bosEvents.push(event);
                        currentBias = "BEARISH";
                    }

                    // Order block: The last bullish candle before this bearish break
                    for (let k = i - 1; k >= Math.max(0, i - 6); k--) {
                        if (candles[k].close > candles[k].open) {
                            orderBlocks.push({
                                type: HistoricalStructureType.ORDER_BLOCK,
                                candleTime: candles[k].openTime,
                                priceLevel: candles[k].low,
                                secondaryPriceLevel: candles[k].high,
                                barIndex: k,
                                isMitigated: false,
                                volumeWeight: candles[k].volume,
                                description: `Bearish Order Block at [${candles[k].low.toFixed(4)} - ${candles[k].high.toFixed(4)}]`
                            });
                            break;
                        }
                    }
                }
            }
        }

        // 3. Mark mitigation of Order Blocks and FVGs by subsequent price action
        for (const ob of orderBlocks) {
            const highZone = ob.secondaryPriceLevel ?? ob.priceLevel;
            const lowZone = ob.priceLevel;
            for (let i = ob.barIndex + 1; i < n; i++) {
                if (candles[i].low <= highZone && candles[i].high >= lowZone) {
                    ob.isMitigated = true;
                    break;
                }
            }
        }

        for (const fvg of fvgs) {
            const lowZone = Math.min(fvg.priceLevel, fvg.secondaryPriceLevel ?? fvg.priceLevel);
            const highZone = Math.max(fvg.priceLevel, fvg.secondaryPriceLevel ?? fvg.priceLevel);
            for (let i = fvg.barIndex + 1; i < n; i++) {
                if (candles[i].low <= lowZone && candles[i].high >= highZone) {
                    fvg.isMitigated = true;
                    break;
                }
            }
        }

        // 4. Liquidity Pools (Equal Highs and Equal Lows within 0.15%)
        const liquidityPools: HistoricalStructureItem[] = [];
        for (let i = 0; i < swingHighs.length; i++) {
            const basePrice = swingHighs[i].priceLevel;
            if (basePrice <= 0) continue;
            for (let j = i + 1; j < swingHighs.length; j++) {
                const diff = Math.abs(basePrice - swingHighs[j].priceLevel) / basePrice;
                if (diff < 0.0015) {
                    liquidityPools.push({
                        type: HistoricalStructureType.LIQUIDITY_POOL,
                        candleTime: swingHighs[j].candleTime,
                        priceLevel: Math.max(basePrice, swingHighs[j].priceLevel),
                        barIndex: swingHighs[j].barIndex,
                        isMitigated: false,
                        volumeWeight: (swingHighs[i].volumeWeight + swingHighs[j].volumeWeight) / 2,
                        description: `Equal Highs Liquidity Pool at ${swingHighs[j].priceLevel.toFixed(4)}`
                    });
                }
            }
        }
        for (let i = 0; i < swingLows.length; i++) {
            const basePrice = swingLows[i].priceLevel;
            if (basePrice <= 0) continue;
            for (let j = i + 1; j < swingLows.length; j++) {
                const diff = Math.abs(basePrice - swingLows[j].priceLevel) / basePrice;
                if (diff < 0.0015) {
                    liquidityPools.push({
                        type: HistoricalStructureType.LIQUIDITY_POOL,
                        candleTime: swingLows[j].candleTime,
                        priceLevel: Math.min(basePrice, swingLows[j].priceLevel),
                        barIndex: swingLows[j].barIndex,
                        isMitigated: false,
                        volumeWeight: (swingLows[i].volumeWeight + swingLows[j].volumeWeight) / 2,
                        description: `Equal Lows Liquidity Pool at ${swingLows[j].priceLevel.toFixed(4)}`
                    });
                }
            }
        }

        const unmitigatedOBs = orderBlocks.filter(ob => !ob.isMitigated);
        const unfilledFvgs = fvgs.filter(f => !f.isMitigated);
        const activePools = liquidityPools.filter(lp => !lp.isMitigated);

        let overallState = MarketStructureState.RANGING;
        if (currentBias === "BULLISH") {
            overallState = MarketStructureState.UPTREND_HH_HL;
        } else if (currentBias === "BEARISH") {
            overallState = MarketStructureState.DOWNTREND_LH_LL;
        }

        return {
            symbol,
            timeframe,
            totalSwingsDetected: swingHighs.length + swingLows.length,
            swingHighs,
            swingLows,
            bosEvents,
            chochEvents,
            orderBlocks,
            fvgs,
            liquiditySweeps,
            unmitigatedOrderBlocks: unmitigatedOBs.slice(-10),
            unfilledFvgs: unfilledFvgs.slice(-10),
            activeLiquidityPools: activePools.slice(-10),
            overallStructureState: overallState
        };
    }

    private emptyReport(symbol: string, timeframe: string): HistoricalMarketStructureReport {
        return {
            symbol,
            timeframe,
            totalSwingsDetected: 0,
            swingHighs: [],
            swingLows: [],
            bosEvents: [],
            chochEvents: [],
            orderBlocks: [],
            fvgs: [],
            liquiditySweeps: [],
            unmitigatedOrderBlocks: [],
            unfilledFvgs: [],
            activeLiquidityPools: [],
            overallStructureState: MarketStructureState.RANGING
        };
    }
}
