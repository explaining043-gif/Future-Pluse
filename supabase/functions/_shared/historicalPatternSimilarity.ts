import type { Candle } from "./indicators.ts";
import { computeAtr, computeAdx, computeEma, computeMacd, computeRsi, computeBollingerBands, computeSma } from "./indicators.ts";
import {
    HistoricalReliabilityLevel,
    type HistoricalPatternFeatureVector,
    type HistoricalPatternMatch,
    type HistoricalSimilarityReport
} from "./historicalIntelligenceModels.ts";
import { MarketRegime8 } from "./regime.ts";
import { TrendLifecycleStage, DirectionalBias } from "./adaptiveModels.ts";
import { MarketStructureState } from "./structure.ts";

const FEATURE_WEIGHTS = [1.2, 1.1, 1.2, 0.8, 0.8, 0.7, 1.5, 1.3, 1.2, 1.4] as const;

export class HistoricalPatternSimilarityEngine {
    private readonly horizonBars: number;
    private readonly minMatchesRequired: number;

    constructor(horizonBars: number = 24, minMatchesRequired: number = 5) {
        this.horizonBars = horizonBars;
        this.minMatchesRequired = minMatchesRequired;
    }

    /**
     * Extracts normalized feature vectors for all applicable candles.
     */
    public extractFeatureVectors(
        symbol: string,
        timeframe: string,
        candles: Candle[],
        regimes?: MarketRegime8[],
        lifecycles?: TrendLifecycleStage[],
        biases?: DirectionalBias[],
        structures?: MarketStructureState[]
    ): HistoricalPatternFeatureVector[] {
        const n = candles.length;
        if (n < 50) return [];

        const closes = candles.map(c => c.close);
        const volumes = candles.map(c => c.volume);
        const ema20 = computeEma(closes, 20);
        const ema50 = computeEma(closes, 50);
        const rsiVals = computeRsi(closes, 14);
        const { macdHist } = computeMacd(closes, 12, 26, 9);
        const adxPoints = computeAdx(candles, 14);
        const atrVals = computeAtr(candles, 14);
        const { upper, lower } = computeBollingerBands(closes, 20, 2.0);
        const volSma = computeSma(volumes, 20);

        const vectors: HistoricalPatternFeatureVector[] = [];

        for (let i = 35; i < n; i++) {
            const c = candles[i];
            const rsi = rsiVals[i];
            const mHist = macdHist[i];
            const adx = adxPoints[i]?.adx;
            const atr = atrVals[i];
            const bbU = upper[i];
            const bbL = lower[i];
            const vSma = volSma[i];
            const e20 = ema20[i] ?? c.close;
            const e50 = ema50[i] ?? c.close;

            if (rsi === null || mHist === null || adx === undefined || atr === null || bbU === null || bbL === null || vSma === null || c.close <= 0) {
                continue;
            }

            const atrPct = (atr / c.close) * 100;
            const bbWidthPct = ((bbU - bbL) / c.close) * 100;
            const volRatio = vSma > 0 ? c.volume / vSma : 1.0;
            const mHistNormalized = Math.max(-1.0, Math.min(1.0, atr > 0 ? mHist / atr : 0));

            const bias = biases?.[i] ?? (() => {
                const prevClose20 = candles[i - 20]?.close ?? c.close;
                if (e20 > e50 && c.close > prevClose20) return DirectionalBias.BULLISH;
                if (e20 < e50 && c.close < prevClose20) return DirectionalBias.BEARISH;
                return DirectionalBias.NEUTRAL;
            })();

            const regime = regimes?.[i] ?? (() => {
                if (bbWidthPct < 1.8 && adx < 18.0) return MarketRegime8.VOLATILITY_COMPRESSION;
                if (atrPct > 3.5) return MarketRegime8.HIGH_VOLATILITY;
                if (adx >= 24.0 && e20 > e50) return MarketRegime8.STRONG_BULLISH_TREND;
                if (adx >= 24.0 && e20 < e50) return MarketRegime8.STRONG_BEARISH_TREND;
                if (adx < 18.0) return MarketRegime8.RANGE_BOUND;
                if (Math.abs(e20 - e50) / c.close < 0.0025) return MarketRegime8.TREND_TRANSITION;
                return MarketRegime8.WEAK_TREND;
            })();

            const extAtr = atr > 0 ? Math.abs(c.close - e20) / atr : 0;
            const lifecycle = lifecycles?.[i] ?? (() => {
                if (rsi > 76 || rsi < 24 || extAtr > 3.2) return TrendLifecycleStage.TREND_EXHAUSTION;
                if (extAtr > 2.1) return TrendLifecycleStage.MATURE_TREND;
                if (Math.abs(e20 - e50) / c.close < 0.004 && adx < 22.0) return TrendLifecycleStage.EARLY_FORMATION;
                if (adx < 25.0 && Math.abs(mHistNormalized) > 0.15) return TrendLifecycleStage.EARLY_TREND;
                return TrendLifecycleStage.ACTIVE_TREND;
            })();

            const structure = structures?.[i] ?? (() => {
                const recentWindow = candles.slice(Math.max(0, i - 10), i);
                const recentHigh = recentWindow.length > 0 ? Math.max(...recentWindow.map(b => b.high)) : c.high;
                const recentLow = recentWindow.length > 0 ? Math.min(...recentWindow.map(b => b.low)) : c.low;
                if (c.close > recentHigh && e20 >= e50) return MarketStructureState.UPTREND_HH_HL;
                if (c.close < recentLow && e20 <= e50) return MarketStructureState.DOWNTREND_LH_LL;
                if (Math.abs(e20 - e50) / c.close < 0.002) return MarketStructureState.TRANSITION;
                if (bias === DirectionalBias.BULLISH) return MarketStructureState.UPTREND_HH_HL;
                if (bias === DirectionalBias.BEARISH) return MarketStructureState.DOWNTREND_LH_LL;
                return MarketStructureState.RANGING;
            })();

            const featureVector = [
                Math.max(0, Math.min(1, rsi / 100)),
                (mHistNormalized + 1) / 2,
                Math.max(0, Math.min(1, adx / 100)),
                Math.min(1, atrPct / 5.0),
                Math.min(1, bbWidthPct / 10.0),
                Math.min(1, volRatio / 3.0),
                this.regimeToNum(regime),
                this.lifecycleToNum(lifecycle),
                bias === DirectionalBias.BULLISH ? 1.0 : bias === DirectionalBias.BEARISH ? 0.0 : 0.5,
                this.structureToNum(structure)
            ];

            let fwdMfePct: number | null = null;
            let fwdMaePct: number | null = null;
            let fwdReturnPct: number | null = null;
            let tp1Reached: boolean | null = null;
            let slReached: boolean | null = null;
            let barsToOutcome: number | null = null;

            if (i + this.horizonBars < n) {
                let maxH = -Infinity;
                let minL = Infinity;
                const endIdx = Math.min(n - 1, i + this.horizonBars);

                for (let k = i + 1; k <= endIdx; k++) {
                    if (candles[k].high > maxH) maxH = candles[k].high;
                    if (candles[k].low < minL) minL = candles[k].low;
                }

                const finalClose = candles[endIdx].close;
                const isBull = bias !== DirectionalBias.BEARISH;

                if (isBull) {
                    fwdMfePct = Math.min(25.0, Math.max(0.0, ((maxH - c.close) / c.close) * 100));
                    fwdMaePct = Math.min(25.0, Math.max(0.0, ((c.close - minL) / c.close) * 100));
                    fwdReturnPct = ((finalClose - c.close) / c.close) * 100;
                } else {
                    fwdMfePct = Math.min(25.0, Math.max(0.0, ((c.close - minL) / c.close) * 100));
                    fwdMaePct = Math.min(25.0, Math.max(0.0, ((maxH - c.close) / c.close) * 100));
                    fwdReturnPct = ((c.close - finalClose) / c.close) * 100;
                }
                const tpDist = atrPct * 1.5;
                const slDist = atrPct * 1.5;
                tp1Reached = fwdMfePct >= tpDist;
                slReached = fwdMaePct >= slDist;
                barsToOutcome = endIdx - i;
            }

            vectors.push({
                symbol,
                timeframe,
                candleTime: c.openTime,
                closePrice: c.close,
                regime,
                lifecycleStage: lifecycle,
                directionalBias: bias,
                rsi14: rsi,
                macdHist: mHist,
                adx14: adx,
                atrPct,
                bbWidthPct,
                volumeRatio: volRatio,
                candlePattern: null,
                structureState: structure,
                hasSweep: false,
                hasBreakout: false,
                featureVector,
                fwdMfePct,
                fwdMaePct,
                fwdReturnPct,
                tp1Reached,
                slReached,
                barsToOutcome
            });
        }

        return vectors;
    }

    /**
     * Finds most similar historical situations and enforces statistical sample-size reliability gates.
     */
    public findSimilarSituations(
        queryVector: HistoricalPatternFeatureVector,
        historyVectors: HistoricalPatternFeatureVector[],
        queryBias: DirectionalBias = DirectionalBias.BULLISH,
        maxMatches: number = 15
    ): HistoricalSimilarityReport {
        const candidates: { vector: HistoricalPatternFeatureVector; similarity: number }[] = [];
        const minGapTime = 24 * 3600 * 1000;

        for (const h of historyVectors) {
            if (Math.abs(h.candleTime - queryVector.candleTime) < minGapTime) {
                continue;
            }
            if (h.fwdMfePct === null || h.fwdMfePct === undefined) {
                continue;
            }

            const sim = this.computeWeightedCosineSimilarity(queryVector.featureVector, h.featureVector);
            if (sim >= 0.70) {
                candidates.push({ vector: h, similarity: sim });
            }
        }

        candidates.sort((a, b) => b.similarity - a.similarity);
        const top = candidates.slice(0, maxMatches);

        if (top.length < this.minMatchesRequired) {
            return this.buildEmptyReport(
                queryVector.symbol,
                queryVector.timeframe,
                queryVector.candleTime,
                top.length,
                this.minMatchesRequired
            );
        }

        let totalSim = 0;
        let bullContCount = 0;
        let bearContCount = 0;
        let reversalCount = 0;
        let totalMfe = 0;
        let totalMae = 0;
        let tp1Hits = 0;
        let tp2Hits = 0;
        let slHits = 0;
        const barsList: number[] = [];
        const matches: HistoricalPatternMatch[] = [];

        for (const { vector: v, similarity } of top) {
            totalSim += similarity;
            const mfe = Math.min(25.0, Math.max(0.0, v.fwdMfePct ?? 0));
            const mae = Math.min(25.0, Math.max(0.0, v.fwdMaePct ?? 0));
            const ret = v.fwdReturnPct ?? 0;
            totalMfe += mfe;
            totalMae += mae;
            const barsOut = v.barsToOutcome ?? this.horizonBars;
            barsList.push(barsOut);

            const isContinuation = ret > 0;
            const isReversal = ret < 0;

            if (isContinuation) {
                if (queryBias === DirectionalBias.BULLISH) bullContCount++;
                else if (queryBias === DirectionalBias.BEARISH) bearContCount++;
                else if (v.directionalBias === DirectionalBias.BEARISH) bearContCount++;
                else bullContCount++;
            } else if (isReversal) {
                reversalCount++;
            }

            const tp1 = v.tp1Reached ?? (mfe >= 1.5 * v.atrPct);
            const tp2 = mfe >= 3.0 * v.atrPct;
            const sl = v.slReached ?? (mae >= 1.5 * v.atrPct);

            if (tp1) tp1Hits++;
            if (tp2) tp2Hits++;
            if (sl) slHits++;

            matches.push({
                matchedCandleTime: v.candleTime,
                matchedClosePrice: v.closePrice,
                similarityScore: Math.round(similarity * 1000) / 1000,
                regime: v.regime,
                lifecycleStage: v.lifecycleStage,
                candlePattern: v.candlePattern,
                structureState: v.structureState,
                subsequentMfePct: Math.round(mfe * 100) / 100,
                subsequentMaePct: Math.round(mae * 100) / 100,
                subsequentReturnPct: Math.round(ret * 100) / 100,
                tp1Hit: tp1,
                slHit: sl,
                barsToOutcome: barsOut,
                isContinuation,
                isReversal
            });
        }

        const count = top.length;
        const avgSim = totalSim / count;
        const bullContProb = (bullContCount / count) * 100;
        const bearContProb = (bearContCount / count) * 100;
        const revProb = (reversalCount / count) * 100;
        const avgMfe = totalMfe / count;
        const avgMae = totalMae / count;
        const tp1Rate = (tp1Hits / count) * 100;
        const tp2Rate = (tp2Hits / count) * 100;
        const slRate = (slHits / count) * 100;
        const expectedRR = avgMae > 1e-6 ? avgMfe / avgMae : 0.0;

        const sortedBars = [...barsList].sort((a, b) => a - b);
        const medianBars = sortedBars.length > 0 ? sortedBars[Math.floor(sortedBars.length / 2)] : 0;

        const p = tp1Hits / count;
        const margin = Math.min(35, Math.round(1.96 * Math.sqrt((p * (1 - p)) / count) * 100));

        let reliability: HistoricalReliabilityLevel = HistoricalReliabilityLevel.LOW;
        if (count >= 12 && avgSim >= 0.85) {
            reliability = HistoricalReliabilityLevel.HIGH;
        } else if (count >= 6 && avgSim >= 0.75) {
            reliability = HistoricalReliabilityLevel.MEDIUM;
        }

        const summary = `${count} historical pattern matches identified (Avg similarity ${(avgSim * 100).toFixed(1)}%). Historical TP1 hit rate: ${tp1Rate.toFixed(1)}%, Expected R:R: ${expectedRR.toFixed(2)}:1.`;

        return {
            symbol: queryVector.symbol,
            timeframe: queryVector.timeframe,
            queryCandleTime: queryVector.candleTime,
            matchesFoundCount: count,
            avgSimilarityScore: Math.round(avgSim * 100) / 100,
            bullishContinuationProbabilityPct: Math.round(bullContProb * 10) / 10,
            bearishContinuationProbabilityPct: Math.round(bearContProb * 10) / 10,
            reversalProbabilityPct: Math.round(revProb * 10) / 10,
            avgMfePct: Math.round(avgMfe * 100) / 100,
            avgMaePct: Math.round(avgMae * 100) / 100,
            expectedRewardToRisk: Math.round(expectedRR * 100) / 100,
            tp1HitRatePct: Math.round(tp1Rate * 10) / 10,
            tp2HitRatePct: Math.round(tp2Rate * 10) / 10,
            slHitRatePct: Math.round(slRate * 10) / 10,
            medianBarsToOutcome: medianBars,
            sampleSize: count,
            confidenceIntervalMarginPct: margin,
            evidenceReliability: reliability,
            summary,
            topMatches: matches,
            insufficientData: false
        };
    }

    private computeWeightedCosineSimilarity(a: number[], b: number[]): number {
        if (a.length !== b.length || a.length === 0) return 0;
        let dot = 0;
        let magA = 0;
        let magB = 0;

        for (let i = 0; i < a.length; i++) {
            const w = FEATURE_WEIGHTS[i] ?? 1.0;
            const wa = a[i] * w;
            const wb = b[i] * w;
            dot += wa * wb;
            magA += wa * wa;
            magB += wb * wb;
        }

        if (magA <= 0 || magB <= 0) return 0;
        return dot / (Math.sqrt(magA) * Math.sqrt(magB));
    }

    private regimeToNum(regime: MarketRegime8): number {
        switch (regime) {
            case MarketRegime8.STRONG_BULLISH_TREND: return 1.0;
            case MarketRegime8.WEAK_TREND: return 0.7;
            case MarketRegime8.RANGE_BOUND: return 0.5;
            case MarketRegime8.VOLATILITY_COMPRESSION: return 0.4;
            case MarketRegime8.HIGH_VOLATILITY: return 0.3;
            case MarketRegime8.TREND_TRANSITION: return 0.2;
            case MarketRegime8.STRONG_BEARISH_TREND: return 0.0;
            default: return 0.5;
        }
    }

    private lifecycleToNum(stage: TrendLifecycleStage): number {
        switch (stage) {
            case TrendLifecycleStage.EARLY_FORMATION: return 0.1;
            case TrendLifecycleStage.EARLY_EXPANSION: return 0.2;
            case TrendLifecycleStage.EARLY_TREND: return 0.3;
            case TrendLifecycleStage.TREND_EXPANSION: return 0.5;
            case TrendLifecycleStage.ACTIVE_TREND: return 0.7;
            case TrendLifecycleStage.MATURE_TREND: return 0.85;
            case TrendLifecycleStage.TREND_EXHAUSTION: return 0.95;
            case TrendLifecycleStage.EXHAUSTED_TREND: return 1.0;
            default: return 0.5;
        }
    }

    private structureToNum(state: MarketStructureState): number {
        switch (state) {
            case MarketStructureState.UPTREND_HH_HL: return 1.0;
            case MarketStructureState.TRANSITION: return 0.5;
            case MarketStructureState.RANGING: return 0.3;
            case MarketStructureState.DOWNTREND_LH_LL: return 0.0;
            default: return 0.5;
        }
    }

    private buildEmptyReport(
        symbol: string,
        timeframe: string,
        candleTime: number,
        partialMatchCount: number = 0,
        minRequired: number = this.minMatchesRequired
    ): HistoricalSimilarityReport {
        return {
            symbol,
            timeframe,
            queryCandleTime: candleTime,
            matchesFoundCount: 0,
            avgSimilarityScore: 0,
            bullishContinuationProbabilityPct: 0,
            bearishContinuationProbabilityPct: 0,
            reversalProbabilityPct: 0,
            avgMfePct: 0,
            avgMaePct: 0,
            expectedRewardToRisk: 0,
            tp1HitRatePct: 0,
            tp2HitRatePct: 0,
            slHitRatePct: 0,
            medianBarsToOutcome: 0,
            sampleSize: partialMatchCount,
            confidenceIntervalMarginPct: 0,
            evidenceReliability: HistoricalReliabilityLevel.INSUFFICIENT_DATA,
            summary: `Insufficient historical pattern matches (${partialMatchCount}/${minRequired} minimum required).`,
            topMatches: [],
            insufficientData: true
        };
    }
}
