import type { Candle } from "./indicators.ts";
import { computeAtr, computeEma } from "./indicators.ts";
import { getTimeframeStepMs } from "./historicalDataIntegrity.ts";
import type { HistoricalOutcomeStats } from "./historicalIntelligenceModels.ts";

interface SimulatedTrade {
    netReturnPct: number;
    rMultiple: number;
    costPct: number;
}

export class HistoricalOutcomeValidationEngine {
    private readonly takerFeePctPerSide: number = 0.05;
    private readonly slippagePctPerSide: number = 0.02;
    private readonly fundingPctPer8h: number = 0.01;
    private readonly maxHoldingBars: number = 30;

    /**
     * Conducts causal historical outcome validation with realistic transaction friction and partial exits.
     */
    public backtestHistoricalOutcomes(
        candles: Candle[],
        targetTimeframe: string = "15m",
        leverage: number = 5.0
    ): HistoricalOutcomeStats {
        const n = candles.length;
        if (n < 80) {
            return this.buildInsufficientDataStats();
        }

        const stepMs = getTimeframeStepMs(targetTimeframe);
        const closes = candles.map(c => c.close);
        const ema20 = computeEma(closes, 20);
        const ema50 = computeEma(closes, 50);
        const atrs = computeAtr(candles, 14);

        const trades: SimulatedTrade[] = [];
        const barsHeldList: number[] = [];

        let winningTrades = 0;
        let grossProfit = 0;
        let grossLoss = 0;
        let totalR = 0;
        let maxDrawdown = 0;
        let peakEquity = 1000;
        let currentEquity = 1000;

        let tp1Count = 0;
        let tp2Count = 0;
        let tp3Count = 0;
        let slCount = 0;
        let breakevenCount = 0;
        let ambiguousCount = 0;
        let liquidationCount = 0;
        let totalCostPct = 0;
        let totalMfeR = 0;
        let totalMaeR = 0;

        let cooldownUntil = 0;
        const effLeverage = Math.max(1.0, Math.min(20.0, leverage));
        const liquidationMovePct = (100.0 / effLeverage) * 0.85;

        for (let i = 50; i < n - this.maxHoldingBars; i++) {
            if (i < cooldownUntil) continue;

            const c = candles[i];
            const prev = candles[i - 1];
            const e20 = ema20[i];
            const e50 = ema50[i];
            const atr = atrs[i] ?? (c.high - c.low);
            if (e20 === null || e50 === null || atr <= 0 || c.close <= 0) continue;

            const isBullishTrigger = e20 > e50 && prev.low <= e20 && c.close > e20 && c.close > c.open;
            const isBearishTrigger = e20 < e50 && prev.high >= e20 && c.close < e20 && c.close < c.open;
            if (!isBullishTrigger && !isBearishTrigger) continue;

            const isLong = isBullishTrigger;
            const entryPrice = isLong
                ? c.close * (1 + this.slippagePctPerSide / 100)
                : c.close * (1 - this.slippagePctPerSide / 100);
            const riskDist = atr * 1.5;
            if (riskDist <= 0 || entryPrice <= 0) continue;

            let activeSl = isLong ? entryPrice - riskDist : entryPrice + riskDist;
            const tp1Price = isLong ? entryPrice + atr * 1.5 : entryPrice - atr * 1.5;
            const tp2Price = isLong ? entryPrice + atr * 3.0 : entryPrice - atr * 3.0;
            const tp3Price = isLong ? entryPrice + atr * 4.5 : entryPrice - atr * 4.5;

            let tp1Hit = false;
            let tp2Hit = false;
            let tp3Hit = false;
            let remainingWeight = 1.0;
            let realizedRawPct = 0.0;
            let barsInTrade = 0;
            let mfePrice = entryPrice;
            let maePrice = entryPrice;
            let liquidated = false;
            let slExited = false;

            for (let j = i + 1; j <= i + this.maxHoldingBars; j++) {
                barsInTrade++;
                const bar = candles[j];

                if (isLong) {
                    if (bar.high > mfePrice) mfePrice = bar.high;
                    if (bar.low < maePrice) maePrice = bar.low;

                    const maePctNow = ((entryPrice - bar.low) / entryPrice) * 100;
                    if (maePctNow >= liquidationMovePct) {
                        realizedRawPct += remainingWeight * (-liquidationMovePct);
                        remainingWeight = 0;
                        liquidated = true;
                        liquidationCount++;
                        slExited = true;
                        break;
                    }

                    const hitsSl = bar.low <= activeSl;
                    const hitsNextTp = (!tp1Hit && bar.high >= tp1Price) || (tp1Hit && !tp2Hit && bar.high >= tp2Price) || (tp2Hit && !tp3Hit && bar.high >= tp3Price);
                    if (hitsSl && hitsNextTp) {
                        ambiguousCount++;
                    }
                    if (hitsSl) {
                        const legRet = ((activeSl - entryPrice) / entryPrice) * 100;
                        realizedRawPct += remainingWeight * legRet;
                        remainingWeight = 0;
                        if (tp1Hit && Math.abs(activeSl - entryPrice) < 1e-9) {
                            breakevenCount++;
                        } else {
                            slExited = true;
                        }
                        break;
                    }

                    if (!tp1Hit && bar.high >= tp1Price) {
                        tp1Hit = true;
                        realizedRawPct += 0.40 * (((tp1Price - entryPrice) / entryPrice) * 100);
                        remainingWeight -= 0.40;
                        activeSl = entryPrice;
                    }
                    if (!tp2Hit && bar.high >= tp2Price) {
                        tp2Hit = true;
                        realizedRawPct += 0.40 * (((tp2Price - entryPrice) / entryPrice) * 100);
                        remainingWeight -= 0.40;
                    }
                    if (!tp3Hit && bar.high >= tp3Price) {
                        tp3Hit = true;
                        realizedRawPct += remainingWeight * (((tp3Price - entryPrice) / entryPrice) * 100);
                        remainingWeight = 0;
                        break;
                    }
                } else {
                    if (bar.low < mfePrice) mfePrice = bar.low;
                    if (bar.high > maePrice) maePrice = bar.high;

                    const maePctNow = ((bar.high - entryPrice) / entryPrice) * 100;
                    if (maePctNow >= liquidationMovePct) {
                        realizedRawPct += remainingWeight * (-liquidationMovePct);
                        remainingWeight = 0;
                        liquidated = true;
                        liquidationCount++;
                        slExited = true;
                        break;
                    }

                    const hitsSl = bar.high >= activeSl;
                    const hitsNextTp = (!tp1Hit && bar.low <= tp1Price) || (tp1Hit && !tp2Hit && bar.low <= tp2Price) || (tp2Hit && !tp3Hit && bar.low <= tp3Price);
                    if (hitsSl && hitsNextTp) {
                        ambiguousCount++;
                    }
                    if (hitsSl) {
                        const legRet = ((entryPrice - activeSl) / entryPrice) * 100;
                        realizedRawPct += remainingWeight * legRet;
                        remainingWeight = 0;
                        if (tp1Hit && Math.abs(activeSl - entryPrice) < 1e-9) {
                            breakevenCount++;
                        } else {
                            slExited = true;
                        }
                        break;
                    }

                    if (!tp1Hit && bar.low <= tp1Price) {
                        tp1Hit = true;
                        realizedRawPct += 0.40 * (((entryPrice - tp1Price) / entryPrice) * 100);
                        remainingWeight -= 0.40;
                        activeSl = entryPrice;
                    }
                    if (!tp2Hit && bar.low <= tp2Price) {
                        tp2Hit = true;
                        realizedRawPct += 0.40 * (((entryPrice - tp2Price) / entryPrice) * 100);
                        remainingWeight -= 0.40;
                    }
                    if (!tp3Hit && bar.low <= tp3Price) {
                        tp3Hit = true;
                        realizedRawPct += remainingWeight * (((entryPrice - tp3Price) / entryPrice) * 100);
                        remainingWeight = 0;
                        break;
                    }
                }
            }

            if (remainingWeight > 1e-6 && !liquidated) {
                const timeExitClose = candles[i + this.maxHoldingBars].close;
                const legRet = isLong
                    ? ((timeExitClose - entryPrice) / entryPrice) * 100
                    : ((entryPrice - timeExitClose) / entryPrice) * 100;
                realizedRawPct += remainingWeight * legRet;
            }

            if (tp1Hit) tp1Count++;
            if (tp2Hit) tp2Count++;
            if (tp3Hit) tp3Count++;
            if (slExited && !tp1Hit) slCount++;

            barsHeldList.push(barsInTrade);
            cooldownUntil = i + barsInTrade + 2;

            const fundingIntervals = Math.max(0, Math.floor((barsInTrade * stepMs) / 28_800_000));
            const tradeCostPct = (this.takerFeePctPerSide * 2) + this.slippagePctPerSide + (this.fundingPctPer8h * fundingIntervals);
            const netReturnPct = realizedRawPct - tradeCostPct;
            const riskPct = (riskDist / entryPrice) * 100;
            const rMultiple = riskPct > 0 ? netReturnPct / riskPct : 0;

            const mfeR = isLong ? (mfePrice - entryPrice) / riskDist : (entryPrice - mfePrice) / riskDist;
            const maeR = isLong ? (entryPrice - maePrice) / riskDist : (maePrice - entryPrice) / riskDist;
            totalMfeR += Math.max(0, mfeR);
            totalMaeR += Math.max(0, maeR);
            totalCostPct += tradeCostPct;
            totalR += rMultiple;

            trades.push({ netReturnPct, rMultiple, costPct: tradeCostPct });

            if (netReturnPct > 0) {
                winningTrades++;
                grossProfit += netReturnPct;
            } else {
                grossLoss += Math.abs(netReturnPct);
            }

            currentEquity *= Math.max(0.01, 1 + netReturnPct / 100);
            if (currentEquity > peakEquity) peakEquity = currentEquity;
            const dd = peakEquity > 0 ? ((peakEquity - currentEquity) / peakEquity) * 100 : 0;
            if (dd > maxDrawdown) maxDrawdown = dd;
        }

        const totalTrades = trades.length;
        if (totalTrades === 0) {
            return this.buildInsufficientDataStats();
        }

        const winRate = (winningTrades / totalTrades) * 100;
        const profitFactor = grossLoss > 0 ? grossProfit / grossLoss : (grossProfit > 0 ? 99.99 : 0);
        const expectancyR = totalR / totalTrades;

        const sortedBars = [...barsHeldList].sort((a, b) => a - b);
        const medianBars = sortedBars.length > 0 ? sortedBars[Math.floor(sortedBars.length / 2)] : 0;
        const avgBarsHeld = Math.max(1, barsHeldList.reduce((a, b) => a + b, 0) / barsHeldList.length);

        const returns = trades.map(t => t.netReturnPct);
        const meanRet = returns.reduce((a, b) => a + b, 0) / returns.length;
        const varRet = returns.reduce((a, b) => a + Math.pow(b - meanRet, 2), 0) / returns.length;
        const stdRet = Math.sqrt(varRet);
        const downsideSq = returns.reduce((a, b) => a + (b < 0 ? b * b : 0), 0) / returns.length;
        const downsideStd = Math.sqrt(downsideSq);

        const barsPerYear = (365.0 * 86_400_000) / stepMs;
        const tradesPerYear = Math.max(12, barsPerYear / avgBarsHeld);
        const sharpe = stdRet > 1e-9 ? (meanRet / stdRet) * Math.sqrt(tradesPerYear) : 0;
        const sortino = downsideStd > 1e-9 ? (meanRet / downsideStd) * Math.sqrt(tradesPerYear) : 0;

        const splitIdx = Math.max(1, Math.min(totalTrades, Math.floor(totalTrades * 0.7)));
        const oosTrades = totalTrades - splitIdx >= 2 ? trades.slice(splitIdx) : [];
        const oosWinRate = oosTrades.length > 0
            ? (oosTrades.filter(t => t.netReturnPct > 0).length / oosTrades.length) * 100
            : 0;
        const oosExpectancyR = oosTrades.length > 0
            ? oosTrades.reduce((a, b) => a + b.rMultiple, 0) / oosTrades.length
            : 0;

        return {
            totalTradesAnalyzed: totalTrades,
            winRatePct: Math.round(winRate * 10) / 10,
            profitFactor: Math.round(profitFactor * 100) / 100,
            expectancyR: Math.round(expectancyR * 100) / 100,
            maxDrawdownPct: Math.round(maxDrawdown * 10) / 10,
            avgFavorableExcursionR: Math.round((totalMfeR / totalTrades) * 100) / 100,
            avgAdverseExcursionR: Math.round((totalMaeR / totalTrades) * 100) / 100,
            tp1AchievementPct: Math.round(((tp1Count / totalTrades) * 100) * 10) / 10,
            tp2AchievementPct: Math.round(((tp2Count / totalTrades) * 100) * 10) / 10,
            tp3AchievementPct: Math.round(((tp3Count / totalTrades) * 100) * 10) / 10,
            slHitPct: Math.round(((slCount / totalTrades) * 100) * 10) / 10,
            medianBarsHeld: medianBars,
            walkForwardSharpeRatio: Math.round(sharpe * 100) / 100,
            ambiguousSameCandleCount: ambiguousCount,
            breakevenCount,
            sortinoRatio: Math.round(sortino * 100) / 100,
            walkForwardOosWinRatePct: Math.round(oosWinRate * 10) / 10,
            walkForwardOosExpectancyR: Math.round(oosExpectancyR * 100) / 100,
            netCostAdjustmentPct: Math.round((totalCostPct / totalTrades) * 100) / 100,
            liquidationEventsCount: liquidationCount,
            insufficientData: false
        };
    }

    private buildInsufficientDataStats(): HistoricalOutcomeStats {
        return {
            totalTradesAnalyzed: 0,
            winRatePct: 0,
            profitFactor: 0,
            expectancyR: 0,
            maxDrawdownPct: 0,
            avgFavorableExcursionR: 0,
            avgAdverseExcursionR: 0,
            tp1AchievementPct: 0,
            tp2AchievementPct: 0,
            tp3AchievementPct: 0,
            slHitPct: 0,
            medianBarsHeld: 0,
            walkForwardSharpeRatio: 0,
            ambiguousSameCandleCount: 0,
            breakevenCount: 0,
            sortinoRatio: 0,
            walkForwardOosWinRatePct: 0,
            walkForwardOosExpectancyR: 0,
            netCostAdjustmentPct: 0,
            liquidationEventsCount: 0,
            insufficientData: true
        };
    }
}
