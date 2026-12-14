import type { Candle } from "./indicators.ts";
import { computeAtr, computeEma, computeRsi } from "./indicators.ts";
import { TrendLifecycleStage } from "./adaptiveModels.ts";
import {
    HistoricalReliabilityLevel,
    type HistoricalTrendLifecycleStats
} from "./historicalIntelligenceModels.ts";

export class HistoricalTrendLifecycleIntelligenceEngine {
    /**
     * Evaluates empirical duration, exhaustion probabilities, and continuation rates for trend lifecycle stages.
     * Never fabricates fallback durations, exhaustion ratios, or sample counts.
     */
    public evaluateLifecycleStats(
        candles: Candle[],
        currentStage: TrendLifecycleStage = TrendLifecycleStage.ACTIVE_TREND
    ): HistoricalTrendLifecycleStats {
        const n = candles.length;
        if (n < 60) {
            return this.buildInsufficientStats(currentStage);
        }

        const closes = candles.map(c => c.close);
        const ema20 = computeEma(closes, 20);
        const ema50 = computeEma(closes, 50);
        const rsis = computeRsi(closes, 14);
        const atrs = computeAtr(candles, 14);

        const stageDurations: number[] = [];
        let totalExhaustions = 0;
        let totalContinuations = 0;
        let chochFollowthroughCount = 0;
        let chochTotal = 0;
        let totalAtrExtensions = 0;
        let sampleCount = 0;

        let currentSegmentLength = 0;
        let inTrend = false;

        for (let i = 25; i < n; i++) {
            const e20 = ema20[i];
            const e50 = ema50[i];
            const rsi = rsis[i];
            const atr = atrs[i] ?? 1.0;
            const c = candles[i];

            if (e20 === null || e50 === null || rsi === null || c.close <= 0) continue;

            const isTrend = Math.abs(e20 - e50) / c.close > 0.005;

            if (isTrend) {
                if (!inTrend) {
                    inTrend = true;
                    currentSegmentLength = 1;
                } else {
                    currentSegmentLength++;
                }

                const extensionFromEma = atr > 0 ? Math.abs(c.close - e50) / atr : 0;
                const isExhausted = rsi > 78 || rsi < 22 || extensionFromEma > 3.5;

                if (isExhausted) {
                    totalExhaustions++;
                    totalAtrExtensions += extensionFromEma;
                } else {
                    totalContinuations++;
                }
            } else {
                if (inTrend) {
                    inTrend = false;
                    stageDurations.push(currentSegmentLength);
                    sampleCount++;
                    currentSegmentLength = 0;
                }

                const prev = candles[i - 1];
                if (Math.abs(c.close - prev.close) > 1.2 * atr && i + 1 < n) {
                    chochTotal++;
                    const nextBars = candles.slice(i + 1, Math.min(n, i + 6));
                    const followedThrough = nextBars.some(b => (c.close > prev.close ? b.close > c.close : b.close < c.close));
                    if (followedThrough) chochFollowthroughCount++;
                }
            }
        }

        if (inTrend && currentSegmentLength >= 4) {
            stageDurations.push(currentSegmentLength);
            sampleCount++;
        }

        if (sampleCount === 0 || stageDurations.length === 0) {
            return this.buildInsufficientStats(currentStage);
        }

        const avgDuration = stageDurations.reduce((a, b) => a + b, 0) / stageDurations.length;
        const totalEvaluated = totalExhaustions + totalContinuations;
        const exhaustProb = totalEvaluated > 0 ? (totalExhaustions / totalEvaluated) * 100 : 0;
        const contProb = totalEvaluated > 0 ? 100 - exhaustProb : 0;
        const avgExtension = totalExhaustions > 0 ? totalAtrExtensions / totalExhaustions : 0;
        const chochRate = chochTotal > 0 ? (chochFollowthroughCount / chochTotal) * 100 : 0;
        const reliability: HistoricalReliabilityLevel = sampleCount >= 10
            ? HistoricalReliabilityLevel.HIGH
            : sampleCount >= 4
            ? HistoricalReliabilityLevel.MEDIUM
            : HistoricalReliabilityLevel.LOW;

        return {
            currentStage,
            avgStageDurationBars: Math.max(1, Math.round(avgDuration)),
            exhaustionProgressionProbabilityPct: Math.round(exhaustProb * 10) / 10,
            freshContinuationProbabilityPct: Math.round(contProb * 10) / 10,
            typicalAtrExtensionAtExhaustion: Math.round(avgExtension * 10) / 10,
            historicalChochFollowthroughPct: Math.round(chochRate * 10) / 10,
            historicalSampleCount: sampleCount,
            reliability
        };
    }

    private buildInsufficientStats(stage: TrendLifecycleStage): HistoricalTrendLifecycleStats {
        return {
            currentStage: stage,
            avgStageDurationBars: 0,
            exhaustionProgressionProbabilityPct: 0,
            freshContinuationProbabilityPct: 0,
            typicalAtrExtensionAtExhaustion: 0,
            historicalChochFollowthroughPct: 0,
            historicalSampleCount: 0,
            reliability: HistoricalReliabilityLevel.INSUFFICIENT_DATA
        };
    }
}
