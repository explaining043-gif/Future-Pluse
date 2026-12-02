import type { Candle } from "./indicators.ts";
import type { CausalStructureResult } from "./structure.ts";
import type { PriceActionSetup } from "./priceAction.ts";
import type { LiquidityAnalysis } from "./zones.ts";

export interface FailedBreakoutEvent {
    type: "FAILED_RESISTANCE_BREAKOUT" | "FAILED_SUPPORT_BREAKDOWN" | "BULL_TRAP" | "BEAR_TRAP";
    direction: "BEARISH_FAILURE" | "BULLISH_FAILURE";
    levelPrice: number;
    confirmed: boolean;
    ageBars: number;
    isBullTrap: boolean;
    isBearTrap: boolean;
    reason: string;
}

export interface FailedBreakoutAnalysis {
    latestEvent: FailedBreakoutEvent | null;
    recentEvents: FailedBreakoutEvent[];
    hasActiveBullTrap: boolean;
    hasActiveBearTrap: boolean;
    valid: boolean;
}

function upperWickRatio(c: Candle): number {
    const range = Math.max(1e-9, c.high - c.low);
    return Math.max(0, Math.min(1, (c.high - Math.max(c.open, c.close)) / range));
}

function lowerWickRatio(c: Candle): number {
    const range = Math.max(1e-9, c.high - c.low);
    return Math.max(0, Math.min(1, (Math.min(c.open, c.close) - c.low) / range));
}

function estimatePriorLevelBar(candles: Candle[], evalIdx: number, price: number, tol: number, reactionAgeBars: number): number {
    const rawIdx = Math.max(1, evalIdx - Math.max(reactionAgeBars, 2));
    for (let idx = 1; idx <= rawIdx; idx++) {
        if (candles[idx].high >= price - tol && candles[idx].low <= price + tol) return idx;
    }
    return rawIdx;
}

export function detectFailedBreakouts(
    candles: Candle[],
    marketStructure: CausalStructureResult,
    atr: number,
    volumeSma20: (number | null)[],
    evalIndex = candles.length - 1,
    priceAction?: PriceActionSetup,
    liquidity?: LiquidityAnalysis,
    lookbackFailureBars = 6
): FailedBreakoutAnalysis {
    if (candles.length === 0 || evalIndex < 15 || evalIndex > candles.length - 1) {
        return {
            latestEvent: null,
            recentEvents: [],
            hasActiveBullTrap: false,
            hasActiveBearTrap: false,
            valid: false
        };
    }

    const current = candles[evalIndex];
    const safeAtr = Math.max(Number.isFinite(atr) && atr > 0 ? atr : current.close * 0.005, current.close * 0.001);
    const clusterTol = Math.max(current.close * 0.0025, safeAtr * 0.28);

    interface CandLevel { price: number; knownAtBar: number; priority: number; }
    const collect = (isResistance: boolean): CandLevel[] => {
        const raw: CandLevel[] = [];
        if (isResistance) {
            marketStructure.externalPivotHighs
                .filter((p) => p[0] >= 0 && p[0] <= evalIndex - 3)
                .forEach(([idx, price]) => raw.push({ price, knownAtBar: idx + 3, priority: 4 }));
            marketStructure.pivotHighs
                .filter((p) => p[0] >= 0 && p[0] <= evalIndex - 2)
                .forEach(([idx, price]) => raw.push({ price, knownAtBar: idx + 2, priority: 3 }));
            priceAction?.resistanceLevels
                .filter((l) => !l.isInvalidated)
                .forEach((l) => {
                    const k = estimatePriorLevelBar(candles, evalIndex, l.price, clusterTol, l.lastReactionAgeBars);
                    if (k < evalIndex) raw.push({ price: l.price, knownAtBar: k, priority: 2 });
                });
        } else {
            marketStructure.externalPivotLows
                .filter((p) => p[0] >= 0 && p[0] <= evalIndex - 3)
                .forEach(([idx, price]) => raw.push({ price, knownAtBar: idx + 3, priority: 4 }));
            marketStructure.pivotLows
                .filter((p) => p[0] >= 0 && p[0] <= evalIndex - 2)
                .forEach(([idx, price]) => raw.push({ price, knownAtBar: idx + 2, priority: 3 }));
            priceAction?.supportLevels
                .filter((l) => !l.isInvalidated)
                .forEach((l) => {
                    const k = estimatePriorLevelBar(candles, evalIndex, l.price, clusterTol, l.lastReactionAgeBars);
                    if (k < evalIndex) raw.push({ price: l.price, knownAtBar: k, priority: 2 });
                });
        }
        const sorted = raw.filter((r) => Number.isFinite(r.price) && r.price > 0).sort((a, b) => a.price - b.price);
        const clusters: CandLevel[][] = [];
        for (const item of sorted) {
            const last = clusters[clusters.length - 1];
            if (last && Math.abs(item.price - last[0].price) <= clusterTol) last.push(item);
            else clusters.push([item]);
        }
        return clusters.map((group) => {
            const best = group.reduce((a, b) => (b.priority > a.priority ? b : a), group[0]);
            return {
                price: best.price,
                knownAtBar: Math.min(...group.map((g) => g.knownAtBar)),
                priority: best.priority
            };
        });
    };

    const detected: Array<FailedBreakoutEvent & { failureBarIndex: number }> = [];

    const scanLevel = (lvl: CandLevel, isResistance: boolean) => {
        const lPrice = lvl.price;
        const breakoutCloseBuffer = Math.max(safeAtr * 0.06, lPrice * 0.0004);
        const reclaimBuffer = Math.max(safeAtr * 0.03, lPrice * 0.0002);
        const minTrapPierce = Math.max(safeAtr * 0.25, lPrice * 0.0020);

        const scanStart = Math.max(1, lvl.knownAtBar + 1, evalIndex - (lookbackFailureBars + 4));
        if (scanStart > evalIndex) return;

        let b = scanStart;
        while (b <= evalIndex) {
            const prevClose = candles[b - 1].close;
            const bar = candles[b];
            const barBull = bar.close >= bar.open;

            if (isResistance) {
                if (prevClose > lPrice + breakoutCloseBuffer * 0.5) {
                    b++;
                    continue;
                }
                if (bar.close > lPrice + breakoutCloseBuffer) {
                    const maxFailIdx = Math.min(b + 4, evalIndex);
                    let failIdx: number | null = null;
                    for (let f = b + 1; f <= maxFailIdx; f++) {
                        if (candles[f].close < lPrice - reclaimBuffer) {
                            failIdx = f;
                            break;
                        }
                    }
                    if (failIdx !== null) {
                        const age = evalIndex - failIdx;
                        if (age <= lookbackFailureBars) {
                            let extremeHigh = -Infinity;
                            let maxWick = 0;
                            let peakVol = 0;
                            for (let k = b; k <= failIdx; k++) {
                                extremeHigh = Math.max(extremeHigh, candles[k].high);
                                maxWick = Math.max(maxWick, upperWickRatio(candles[k]));
                                peakVol = Math.max(peakVol, candles[k].volume);
                            }
                            const sma = volumeSma20[failIdx] ?? volumeSma20[b];
                            const volAvail = sma !== null && sma > 0 && peakVol > 0;
                            const volRatio = volAvail ? peakVol / sma! : 0;
                            const sweepMatched = liquidity?.latestSweep !== null && liquidity?.latestSweep !== undefined &&
                                !liquidity.latestSweep.isBullishReclaim &&
                                Math.abs(liquidity.latestSweep.levelPrice - lPrice) <= clusterTol * 1.5;

                            const failBar = candles[failIdx];
                            const failBull = failBar.close >= failBar.open;
                            const pierceAtr = (extremeHigh - lPrice) / safeAtr;
                            const volConfirmed = volAvail && volRatio >= 1.15;
                            const decisiveReclaim = failBar.close < lPrice - Math.max(safeAtr * 0.12, reclaimBuffer * 2.0);
                            const wickRejected = maxWick >= 0.25 && pierceAtr >= 0.15;
                            const isBullTrap = (wickRejected && pierceAtr >= 0.25) ||
                                (volConfirmed && !failBull) ||
                                sweepMatched ||
                                (failIdx - b <= 2 && !failBull && failBar.close < bar.open);
                            const confirmSignals = [wickRejected, volConfirmed, sweepMatched, decisiveReclaim].filter(Boolean).length;
                            detected.push({
                                type: "FAILED_RESISTANCE_BREAKOUT",
                                direction: "BEARISH_FAILURE",
                                levelPrice: lPrice,
                                confirmed: confirmSignals >= 2 || (!volAvail && decisiveReclaim),
                                ageBars: age,
                                isBullTrap,
                                isBearTrap: false,
                                failureBarIndex: failIdx,
                                reason: `Failed resistance breakout @ ${lPrice.toFixed(4)} (${age}b ago)`
                            });
                        }
                        b = failIdx + 1;
                        continue;
                    }
                }
                const age = evalIndex - b;
                if (age <= lookbackFailureBars && bar.high >= lPrice + minTrapPierce && bar.close < lPrice - reclaimBuffer) {
                    const range = Math.max(1e-9, bar.high - bar.low);
                    const wickRatio = upperWickRatio(bar);
                    const closePos = (bar.close - bar.low) / range;
                    const pierceAtr = (bar.high - lPrice) / safeAtr;
                    const sma = volumeSma20[b];
                    const volAvail = sma !== null && sma > 0 && bar.volume > 0;
                    const volRatio = volAvail ? bar.volume / sma! : 0;
                    const sweepMatched = liquidity?.latestSweep !== null && liquidity?.latestSweep !== undefined &&
                        !liquidity.latestSweep.isBullishReclaim &&
                        Math.abs(liquidity.latestSweep.levelPrice - lPrice) <= clusterTol * 1.5;
                    const strongWick = wickRatio >= 0.40 || (!barBull && closePos <= 0.40 && wickRatio >= 0.28);
                    const contextOk = volAvail
                        ? (volRatio >= 1.10 || sweepMatched || pierceAtr >= 0.55)
                        : (sweepMatched || (pierceAtr >= 0.35 && wickRatio >= 0.45));
                    if (strongWick && contextOk) {
                        const confirmSignals = [strongWick, volAvail && volRatio >= 1.15, sweepMatched, pierceAtr >= 0.35].filter(Boolean).length;
                        detected.push({
                            type: "BULL_TRAP",
                            direction: "BEARISH_FAILURE",
                            levelPrice: lPrice,
                            confirmed: confirmSignals >= 2,
                            ageBars: age,
                            isBullTrap: true,
                            isBearTrap: false,
                            failureBarIndex: b,
                            reason: `Bull Trap @ ${lPrice.toFixed(4)} (${age}b ago)`
                        });
                        b++;
                        continue;
                    }
                }
            } else {
                if (prevClose < lPrice - breakoutCloseBuffer * 0.5) {
                    b++;
                    continue;
                }
                if (bar.close < lPrice - breakoutCloseBuffer) {
                    const maxFailIdx = Math.min(b + 4, evalIndex);
                    let failIdx: number | null = null;
                    for (let f = b + 1; f <= maxFailIdx; f++) {
                        if (candles[f].close > lPrice + reclaimBuffer) {
                            failIdx = f;
                            break;
                        }
                    }
                    if (failIdx !== null) {
                        const age = evalIndex - failIdx;
                        if (age <= lookbackFailureBars) {
                            let extremeLow = Infinity;
                            let maxWick = 0;
                            let peakVol = 0;
                            for (let k = b; k <= failIdx; k++) {
                                extremeLow = Math.min(extremeLow, candles[k].low);
                                maxWick = Math.max(maxWick, lowerWickRatio(candles[k]));
                                peakVol = Math.max(peakVol, candles[k].volume);
                            }
                            const sma = volumeSma20[failIdx] ?? volumeSma20[b];
                            const volAvail = sma !== null && sma > 0 && peakVol > 0;
                            const volRatio = volAvail ? peakVol / sma! : 0;
                            const sweepMatched = liquidity?.latestSweep !== null && liquidity?.latestSweep !== undefined &&
                                liquidity.latestSweep.isBullishReclaim &&
                                Math.abs(liquidity.latestSweep.levelPrice - lPrice) <= clusterTol * 1.5;

                            const failBar = candles[failIdx];
                            const failBull = failBar.close >= failBar.open;
                            const pierceAtr = (lPrice - extremeLow) / safeAtr;
                            const volConfirmed = volAvail && volRatio >= 1.15;
                            const decisiveReclaim = failBar.close > lPrice + Math.max(safeAtr * 0.12, reclaimBuffer * 2.0);
                            const wickRejected = maxWick >= 0.25 && pierceAtr >= 0.15;
                            const isBearTrap = (wickRejected && pierceAtr >= 0.25) ||
                                (volConfirmed && failBull) ||
                                sweepMatched ||
                                (failIdx - b <= 2 && failBull && failBar.close > bar.open);
                            const confirmSignals = [wickRejected, volConfirmed, sweepMatched, decisiveReclaim].filter(Boolean).length;
                            detected.push({
                                type: "FAILED_SUPPORT_BREAKDOWN",
                                direction: "BULLISH_FAILURE",
                                levelPrice: lPrice,
                                confirmed: confirmSignals >= 2 || (!volAvail && decisiveReclaim),
                                ageBars: age,
                                isBullTrap: false,
                                isBearTrap,
                                failureBarIndex: failIdx,
                                reason: `Failed support breakdown @ ${lPrice.toFixed(4)} (${age}b ago)`
                            });
                        }
                        b = failIdx + 1;
                        continue;
                    }
                }
                const age = evalIndex - b;
                if (age <= lookbackFailureBars && bar.low <= lPrice - minTrapPierce && bar.close > lPrice + reclaimBuffer) {
                    const range = Math.max(1e-9, bar.high - bar.low);
                    const wickRatio = lowerWickRatio(bar);
                    const closePos = (bar.close - bar.low) / range;
                    const pierceAtr = (lPrice - bar.low) / safeAtr;
                    const sma = volumeSma20[b];
                    const volAvail = sma !== null && sma > 0 && bar.volume > 0;
                    const volRatio = volAvail ? bar.volume / sma! : 0;
                    const sweepMatched = liquidity?.latestSweep !== null && liquidity?.latestSweep !== undefined &&
                        liquidity.latestSweep.isBullishReclaim &&
                        Math.abs(liquidity.latestSweep.levelPrice - lPrice) <= clusterTol * 1.5;
                    const strongWick = wickRatio >= 0.40 || (barBull && closePos >= 0.60 && wickRatio >= 0.28);
                    const contextOk = volAvail
                        ? (volRatio >= 1.10 || sweepMatched || pierceAtr >= 0.55)
                        : (sweepMatched || (pierceAtr >= 0.35 && wickRatio >= 0.45));
                    if (strongWick && contextOk) {
                        const confirmSignals = [strongWick, volAvail && volRatio >= 1.15, sweepMatched, pierceAtr >= 0.35].filter(Boolean).length;
                        detected.push({
                            type: "BEAR_TRAP",
                            direction: "BULLISH_FAILURE",
                            levelPrice: lPrice,
                            confirmed: confirmSignals >= 2,
                            ageBars: age,
                            isBullTrap: false,
                            isBearTrap: true,
                            failureBarIndex: b,
                            reason: `Bear Trap @ ${lPrice.toFixed(4)} (${age}b ago)`
                        });
                        b++;
                        continue;
                    }
                }
            }
            b++;
        }
    };

    for (const lvl of collect(true)) scanLevel(lvl, true);
    for (const lvl of collect(false)) scanLevel(lvl, false);

    detected.sort((a, b) => b.failureBarIndex - a.failureBarIndex);
    const latest = detected[0] ?? null;
    const hasActiveBullTrap = detected.some((e) => e.isBullTrap && e.ageBars <= 3);
    const hasActiveBearTrap = detected.some((e) => e.isBearTrap && e.ageBars <= 3);

    return {
        latestEvent: latest,
        recentEvents: detected,
        hasActiveBullTrap,
        hasActiveBearTrap,
        valid: true
    };
}
