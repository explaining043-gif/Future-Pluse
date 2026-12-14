import type { Candle } from "./indicators.ts";
import { computeAtr, computeSma } from "./indicators.ts";
import {
    HistoricalReliabilityLevel,
    type HistoricalCandlestickStats
} from "./historicalIntelligenceModels.ts";
import { CandlestickPatternKind } from "./patterns.ts";

export class HistoricalCandlestickIntelligenceEngine {
    private readonly horizonBars: number;

    constructor(horizonBars: number = 16) {
        this.horizonBars = horizonBars;
    }

    /**
     * Evaluates historical performance and contextual edge of a specific candlestick pattern.
     * Never fabricates fallback win rates when occurrences or history are insufficient.
     */
    public evaluatePattern(
        candles: Candle[],
        targetPattern: string = CandlestickPatternKind.BULLISH_ENGULFING
    ): HistoricalCandlestickStats {
        const n = candles.length;
        if (n < 45 || n <= 20 + this.horizonBars) {
            return this.buildInsufficientStats(targetPattern);
        }

        const volumes = candles.map(c => c.volume);
        const volSma = computeSma(volumes, 20);
        const atrs = computeAtr(candles, 14);

        let occurrences = 0;
        let bullishWins = 0;
        let bearishWins = 0;
        let continuationCount = 0;
        let reversalCount = 0;
        let totalMfe = 0;
        let totalMae = 0;

        let volConfirmedOccurrences = 0;
        let volConfirmedWins = 0;
        let volUnconfirmedOccurrences = 0;
        let volUnconfirmedWins = 0;

        let structConfluenceOccurrences = 0;
        let structConfluenceWins = 0;

        const isBullishPattern = this.isPatternBullish(targetPattern);
        const isBearishPattern = this.isPatternBearish(targetPattern);

        for (let i = 20; i < n - this.horizonBars; i++) {
            const c = candles[i];
            if (c.close <= 0) continue;
            const prev = candles[i - 1];
            const vSma = volSma[i] ?? c.volume;
            const atr = atrs[i] ?? (c.high - c.low);

            if (!this.matchesPattern(candles, i, targetPattern)) continue;

            occurrences++;
            const hasVolConfirmation = vSma > 0 && c.volume >= 1.25 * vSma;

            let maxH = -Infinity;
            let minL = Infinity;
            for (let k = i + 1; k <= i + this.horizonBars; k++) {
                if (candles[k].high > maxH) maxH = candles[k].high;
                if (candles[k].low < minL) minL = candles[k].low;
            }

            const endClose = candles[i + this.horizonBars].close;
            const atrThresholdPct = 1.5 * ((atr / c.close) * 100);
            let mfePct: number;
            let maePct: number;
            let isWin: boolean;

            const effectiveBullish = isBullishPattern
                ? true
                : isBearishPattern
                ? false
                : endClose >= c.close;

            if (effectiveBullish) {
                mfePct = ((maxH - c.close) / c.close) * 100;
                maePct = ((c.close - minL) / c.close) * 100;
                isWin = endClose > c.close && mfePct >= atrThresholdPct;
                if (isWin) bullishWins++;
            } else {
                mfePct = ((c.close - minL) / c.close) * 100;
                maePct = ((maxH - c.close) / c.close) * 100;
                isWin = endClose < c.close && mfePct >= atrThresholdPct;
                if (isWin) bearishWins++;
            }

            totalMfe += mfePct;
            totalMae += maePct;

            const priorTrendBullish = prev.close > (candles[i - 8]?.close ?? prev.close);
            if (effectiveBullish) {
                if (priorTrendBullish) continuationCount++;
                else reversalCount++;
            } else {
                if (!priorTrendBullish) continuationCount++;
                else reversalCount++;
            }

            if (hasVolConfirmation) {
                volConfirmedOccurrences++;
                if (isWin) volConfirmedWins++;
            } else {
                volUnconfirmedOccurrences++;
                if (isWin) volUnconfirmedWins++;
            }

            const refLow = candles[i - 5]?.low ?? c.low;
            const isNearSwing = Math.abs(c.low - refLow) / c.close < 0.005;
            if (isNearSwing) {
                structConfluenceOccurrences++;
                if (isWin) structConfluenceWins++;
            }
        }

        if (occurrences === 0) {
            return this.buildInsufficientStats(targetPattern);
        }

        const winCount = isBullishPattern
            ? bullishWins
            : isBearishPattern
            ? bearishWins
            : Math.max(bullishWins, bearishWins);
        const winRate = (winCount / occurrences) * 100;
        const contRate = (continuationCount / occurrences) * 100;
        const revRate = (reversalCount / occurrences) * 100;
        const avgMfe = totalMfe / occurrences;
        const avgMae = totalMae / occurrences;

        const volConfWinRate = volConfirmedOccurrences > 0 ? (volConfirmedWins / volConfirmedOccurrences) * 100 : winRate;
        const volUnconfWinRate = volUnconfirmedOccurrences > 0 ? (volUnconfirmedWins / volUnconfirmedOccurrences) * 100 : winRate;
        const volAdvantage = Math.max(0, volConfWinRate - volUnconfWinRate);

        const structWinRate = structConfluenceOccurrences > 0 ? (structConfluenceWins / structConfluenceOccurrences) * 100 : winRate;
        const structAdvantage = Math.max(0, structWinRate - winRate);

        let reliability: HistoricalReliabilityLevel = HistoricalReliabilityLevel.LOW;
        if (occurrences >= 20) {
            reliability = HistoricalReliabilityLevel.HIGH;
        } else if (occurrences >= 8) {
            reliability = HistoricalReliabilityLevel.MEDIUM;
        }

        return {
            patternName: targetPattern,
            occurrencesCount: occurrences,
            bullishWinRatePct: Math.round((bullishWins / occurrences) * 1000) / 10,
            bearishWinRatePct: Math.round((bearishWins / occurrences) * 1000) / 10,
            continuationRatePct: Math.round(contRate * 10) / 10,
            reversalRatePct: Math.round(revRate * 10) / 10,
            avgMfePct: Math.round(avgMfe * 100) / 100,
            avgMaePct: Math.round(avgMae * 100) / 100,
            avgBarsHeld: this.horizonBars,
            volumeConfirmationAdvantagePct: Math.round(volAdvantage * 10) / 10,
            structuralConfluenceAdvantagePct: Math.round(structAdvantage * 10) / 10,
            reliability
        };
    }

    private matchesPattern(candles: Candle[], i: number, pattern: string): boolean {
        const p = pattern.toUpperCase();
        if (p === "NONE" || !p.trim()) return false;
        const c = candles[i];
        const prev = candles[i - 1];
        const body = Math.abs(c.close - c.open);
        const range = c.high - c.low;
        if (range <= 0) return false;
        const prevRange = prev.high - prev.low;
        const prevBody = Math.abs(prev.close - prev.open);
        const lowerWick = Math.min(c.open, c.close) - c.low;
        const upperWick = c.high - Math.max(c.open, c.close);

        if (p === "INSIDE_BAR") {
            return c.high <= prev.high * 1.0005 && c.low >= prev.low * 0.9995;
        }
        if (p === "OUTSIDE_BAR") {
            return c.high >= prev.high && c.low <= prev.low && body >= 0.35 * range;
        }
        if (p === "BULLISH_REJECTION" || p === "HAMMER" || p === "BULLISH_PIN_BAR" || p === "INVERTED_HAMMER") {
            return lowerWick >= 2.0 * Math.max(body, 1e-9) && upperWick <= 0.25 * range;
        }
        if (p === "BEARISH_REJECTION" || p === "SHOOTING_STAR" || p === "BEARISH_PIN_BAR" || p === "HANGING_MAN") {
            return upperWick >= 2.0 * Math.max(body, 1e-9) && lowerWick <= 0.25 * range;
        }
        if (p.includes("ENGULFING")) {
            return this.isPatternBullish(p)
                ? prev.close < prev.open && c.close > c.open && c.close >= prev.open && c.open <= prev.close
                : prev.close > prev.open && c.close < c.open && c.close <= prev.open && c.open >= prev.close;
        }
        if (p === "MORNING_STAR") {
            if (i < 2) return false;
            const bar0 = candles[i - 2];
            const r0 = Math.max(1e-9, bar0.high - bar0.low);
            return bar0.close < bar0.open && prevBody < 0.35 * r0 && c.close > c.open && c.close > (bar0.open + bar0.close) / 2;
        }
        if (p === "EVENING_STAR") {
            if (i < 2) return false;
            const bar0 = candles[i - 2];
            const r0 = Math.max(1e-9, bar0.high - bar0.low);
            return bar0.close > bar0.open && prevBody < 0.35 * r0 && c.close < c.open && c.close < (bar0.open + bar0.close) / 2;
        }
        if (p === "PIERCING_PATTERN") {
            return prev.close < prev.open && c.close > c.open && c.open <= prev.close * 1.001 &&
                c.close >= prev.close + prevBody * 0.5 && c.close < prev.open;
        }
        if (p === "DARK_CLOUD_COVER") {
            return prev.close > prev.open && c.close < c.open && c.open >= prev.close * 0.999 &&
                c.close <= prev.close - prevBody * 0.5 && c.close > prev.open;
        }
        if (p.includes("MARUBOZU")) {
            const isBull = this.isPatternBullish(p);
            return (isBull ? c.close > c.open : c.close < c.open) && body / range >= 0.72;
        }
        if (p.includes("HARAMI")) {
            return prevRange > 0 &&
                c.open <= Math.max(prev.open, prev.close) && c.close <= Math.max(prev.open, prev.close) &&
                c.open >= Math.min(prev.open, prev.close) && c.close >= Math.min(prev.open, prev.close) &&
                body < prevBody * 0.65;
        }
        if (p.includes("TWEEZER_BOTTOM")) return Math.abs(c.low - prev.low) <= 0.15 * range && c.close >= c.open;
        if (p.includes("TWEEZER_TOP")) return Math.abs(c.high - prev.high) <= 0.15 * range && c.close <= c.open;
        if (p.includes("DOJI")) return body <= 0.10 * range;
        if (p.includes("SPINNING_TOP")) {
            const br = body / range;
            return br >= 0.10 && br <= 0.35 && upperWick >= 0.25 * range && lowerWick >= 0.25 * range;
        }
        if (this.isPatternBullish(p)) return c.close > c.open && body >= 0.45 * range;
        if (this.isPatternBearish(p)) return c.close < c.open && body >= 0.45 * range;
        return false;
    }

    private isPatternBullish(pattern: string): boolean {
        const p = pattern.toUpperCase();
        if (p.includes("BEARISH")) return false;
        return p.includes("BULLISH") || p.includes("HAMMER") || p.includes("MORNING") ||
            p.includes("WHITE") || p.includes("PIERCING") || p.includes("TWEEZER_BOTTOM") || p.includes("DRAGONFLY");
    }

    private isPatternBearish(pattern: string): boolean {
        const p = pattern.toUpperCase();
        if (p.includes("BULLISH")) return false;
        return p.includes("BEARISH") || p.includes("SHOOTING") || p.includes("EVENING") ||
            p.includes("CROWS") || p.includes("DARK") || p.includes("HANGING") ||
            p.includes("TWEEZER_TOP") || p.includes("GRAVESTONE");
    }

    private buildInsufficientStats(pattern: string): HistoricalCandlestickStats {
        return {
            patternName: pattern,
            occurrencesCount: 0,
            bullishWinRatePct: 0,
            bearishWinRatePct: 0,
            continuationRatePct: 0,
            reversalRatePct: 0,
            avgMfePct: 0,
            avgMaePct: 0,
            avgBarsHeld: 0,
            volumeConfirmationAdvantagePct: 0,
            structuralConfluenceAdvantagePct: 0,
            reliability: HistoricalReliabilityLevel.INSUFFICIENT_DATA
        };
    }
}
