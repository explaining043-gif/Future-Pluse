import type { Candle } from "./indicators.ts";
import { computeAtr } from "./indicators.ts";
import {
    HistoricalReliabilityLevel,
    type HistoricalElliottWaveStats
} from "./historicalIntelligenceModels.ts";

export class HistoricalElliottWaveIntelligenceEngine {
    /**
     * Evaluates empirical Elliott Wave completion and Fibonacci extension/retracement rates.
     * Supports both bullish and bearish impulse sequences and never fabricates fallback ratios.
     */
    public evaluateElliottStats(
        candles: Candle[],
        currentWaveLabel: string = "Trend Wave Cycle"
    ): HistoricalElliottWaveStats {
        const n = candles.length;
        if (n < 60) {
            return this.buildInsufficientStats(currentWaveLabel);
        }

        const atrs = computeAtr(candles, 14);
        const pivots: { index: number; price: number; isHigh: boolean; atr: number }[] = [];
        const p = 3;

        for (let i = p; i < n - p; i++) {
            const c = candles[i];
            let isHigh = true;
            let isLow = true;

            for (let j = 1; j <= p; j++) {
                if (candles[i - j].high >= c.high || candles[i + j].high > c.high) isHigh = false;
                if (candles[i - j].low <= c.low || candles[i + j].low < c.low) isLow = false;
            }

            const atr = atrs[i] ?? (c.high - c.low);
            if (isHigh) pivots.push({ index: i, price: c.high, isHigh: true, atr });
            else if (isLow) pivots.push({ index: i, price: c.low, isHigh: false, atr });
        }

        if (pivots.length < 5) {
            return this.buildInsufficientStats(currentWaveLabel);
        }

        let completedWaves = 0;
        let invalidatedWaves = 0;
        let totalExtensionRatio = 0;
        let totalRetracementFib = 0;
        let sampleCount = 0;

        for (let i = 0; i < pivots.length - 4; i++) {
            const p0 = pivots[i];
            const p1 = pivots[i + 1];
            const p2 = pivots[i + 2];
            const p3 = pivots[i + 3];

            const isBullishSetup = !p0.isHigh && p1.isHigh && !p2.isHigh && p3.isHigh;
            const isBearishSetup = p0.isHigh && !p1.isHigh && p2.isHigh && !p3.isHigh;

            if (isBullishSetup) {
                const wave1 = p1.price - p0.price;
                if (wave1 <= 0) continue;
                sampleCount++;
                const wave2Retracement = (p1.price - p2.price) / wave1;
                const wave3 = p3.price - p2.price;
                const wave3Extension = wave3 / wave1;

                const isWave2Valid = p2.price > p0.price;
                const isWave3Strong = wave3 > wave1;

                if (isWave2Valid && isWave3Strong) {
                    completedWaves++;
                    totalExtensionRatio += wave3Extension;
                    totalRetracementFib += wave2Retracement;
                } else {
                    invalidatedWaves++;
                }
            } else if (isBearishSetup) {
                const wave1 = p0.price - p1.price;
                if (wave1 <= 0) continue;
                sampleCount++;
                const wave2Retracement = (p2.price - p1.price) / wave1;
                const wave3 = p2.price - p3.price;
                const wave3Extension = wave3 / wave1;

                const isWave2Valid = p2.price < p0.price;
                const isWave3Strong = wave3 > wave1;

                if (isWave2Valid && isWave3Strong) {
                    completedWaves++;
                    totalExtensionRatio += wave3Extension;
                    totalRetracementFib += wave2Retracement;
                } else {
                    invalidatedWaves++;
                }
            }
        }

        if (sampleCount === 0) {
            return this.buildInsufficientStats(currentWaveLabel);
        }

        const completionRate = (completedWaves / sampleCount) * 100;
        const invalidationRate = (invalidatedWaves / sampleCount) * 100;
        const avgExtension = completedWaves > 0 ? totalExtensionRatio / completedWaves : 0;
        const avgRetracement = completedWaves > 0 ? totalRetracementFib / completedWaves : 0;
        const structuralConfidence = completedWaves > 0
            ? Math.min(95, Math.max(10, Math.round(completionRate * 0.9)))
            : 0;
        const reliability: HistoricalReliabilityLevel = sampleCount >= 8
            ? HistoricalReliabilityLevel.HIGH
            : sampleCount >= 3
            ? HistoricalReliabilityLevel.MEDIUM
            : HistoricalReliabilityLevel.LOW;

        return {
            currentWaveLabel,
            historicalCompletionRatePct: Math.round(completionRate * 10) / 10,
            avgExtensionRatio: Math.round(avgExtension * 100) / 100,
            invalidationRatePct: Math.round(invalidationRate * 10) / 10,
            typicalRetracementFib: Math.round(avgRetracement * 1000) / 1000,
            sampleCount,
            structuralConfidencePct: structuralConfidence,
            reliability
        };
    }

    private buildInsufficientStats(label: string): HistoricalElliottWaveStats {
        return {
            currentWaveLabel: label,
            historicalCompletionRatePct: 0,
            avgExtensionRatio: 0,
            invalidationRatePct: 0,
            typicalRetracementFib: 0,
            sampleCount: 0,
            structuralConfidencePct: 0,
            reliability: HistoricalReliabilityLevel.INSUFFICIENT_DATA
        };
    }
}
