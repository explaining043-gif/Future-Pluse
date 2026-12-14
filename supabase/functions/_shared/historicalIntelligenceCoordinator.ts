import type { Candle } from "./indicators.ts";
import { HistoricalDataIntegrityEngine } from "./historicalDataIntegrity.ts";
import { HistoricalMarketStructureEngine } from "./historicalMarketStructure.ts";
import { HistoricalPatternSimilarityEngine } from "./historicalPatternSimilarity.ts";
import { HistoricalCandlestickIntelligenceEngine } from "./historicalCandlestickIntelligence.ts";
import { HistoricalElliottWaveIntelligenceEngine } from "./historicalElliottWaveIntelligence.ts";
import { HistoricalTrendLifecycleIntelligenceEngine } from "./historicalTrendLifecycleIntelligence.ts";
import { HistoricalOutcomeValidationEngine } from "./historicalOutcomeValidation.ts";
import {
    HistoricalReliabilityLevel,
    type HistoricalDataIntegrityReport,
    type HistoricalIntelligenceReport
} from "./historicalIntelligenceModels.ts";
import { DirectionalBias, TrendLifecycleStage } from "./adaptiveModels.ts";

export class HistoricalIntelligenceCoordinator {
    private readonly integrityEngine: HistoricalDataIntegrityEngine;
    private readonly structureEngine: HistoricalMarketStructureEngine;
    private readonly similarityEngine: HistoricalPatternSimilarityEngine;
    private readonly candleEngine: HistoricalCandlestickIntelligenceEngine;
    private readonly elliottEngine: HistoricalElliottWaveIntelligenceEngine;
    private readonly lifecycleEngine: HistoricalTrendLifecycleIntelligenceEngine;
    private readonly outcomeEngine: HistoricalOutcomeValidationEngine;

    constructor() {
        this.integrityEngine = new HistoricalDataIntegrityEngine();
        this.structureEngine = new HistoricalMarketStructureEngine(3);
        this.similarityEngine = new HistoricalPatternSimilarityEngine(24, 5);
        this.candleEngine = new HistoricalCandlestickIntelligenceEngine(16);
        this.elliottEngine = new HistoricalElliottWaveIntelligenceEngine();
        this.lifecycleEngine = new HistoricalTrendLifecycleIntelligenceEngine();
        this.outcomeEngine = new HistoricalOutcomeValidationEngine();
    }

    /**
     * Conducts comprehensive Maximum Historical Intelligence analysis across genuine historical data.
     * Validates integrity on rawCandles first so corrupt/unclosed/duplicate/gap counts are preserved.
     */
    public analyze(
        symbol: string,
        timeframe: string,
        rawCandles: Candle[],
        currentBias: DirectionalBias = DirectionalBias.BULLISH,
        currentStage: TrendLifecycleStage = TrendLifecycleStage.ACTIVE_TREND,
        currentPatternName?: string,
        nowMillis: number = Date.now(),
        provenance: string = "LIVE_BINANCE_FUTURES",
        currentWaveLabel?: string
    ): HistoricalIntelligenceReport {
        void this.integrityEngine;
        const validation = HistoricalDataIntegrityEngine.validateAndSanitize(
            symbol,
            timeframe,
            rawCandles,
            nowMillis,
            false,
            provenance
        );
        const sanitizedCandles = validation.sanitizedCandles;
        const integrityReport = validation.report;
        const earliestMs = integrityReport.earliestCandleTime;
        const latestMs = integrityReport.latestCandleTime;
        const coverageDays = (earliestMs !== null && latestMs !== null && latestMs > earliestMs)
            ? Math.max(0, Math.round((latestMs - earliestMs) / (86400 * 1000)))
            : 0;

        if (sanitizedCandles.length < 50) {
            return this.buildInsufficientReport(symbol, timeframe, integrityReport, coverageDays, currentBias);
        }

        const structureReport = this.structureEngine.analyzeStructure(symbol, timeframe, sanitizedCandles);
        const featureVectors = this.similarityEngine.extractFeatureVectors(symbol, timeframe, sanitizedCandles);
        const queryVector = featureVectors[featureVectors.length - 1];

        const similarityReport = queryVector
            ? this.similarityEngine.findSimilarSituations(queryVector, featureVectors, currentBias)
            : this.buildEmptySimilarityReport(symbol, timeframe, sanitizedCandles[sanitizedCandles.length - 1]?.openTime ?? nowMillis);

        const resolvedPattern = currentPatternName ?? this.inferRecentCandlePattern(sanitizedCandles);
        const candleStats = resolvedPattern !== "NONE"
            ? this.candleEngine.evaluatePattern(sanitizedCandles, resolvedPattern)
            : null;

        const elliottStats = this.elliottEngine.evaluateElliottStats(sanitizedCandles, currentWaveLabel ?? "Trend Wave Cycle");
        const lifecycleStats = this.lifecycleEngine.evaluateLifecycleStats(sanitizedCandles, currentStage);
        const outcomeStats = this.outcomeEngine.backtestHistoricalOutcomes(sanitizedCandles, timeframe);

        const simInsufficient = similarityReport.insufficientData ??
            similarityReport.evidenceReliability === HistoricalReliabilityLevel.INSUFFICIENT_DATA;
        const outInsufficient = outcomeStats.insufficientData ?? outcomeStats.totalTradesAnalyzed <= 0;
        const noUsableEvidence = sanitizedCandles.length < 60 || (simInsufficient && outInsufficient);

        let reliability: HistoricalReliabilityLevel = HistoricalReliabilityLevel.LOW;
        if (noUsableEvidence) {
            reliability = HistoricalReliabilityLevel.INSUFFICIENT_DATA;
        } else if (
            sanitizedCandles.length >= 500 &&
            integrityReport.dataQualityPct >= 95 &&
            !outInsufficient &&
            similarityReport.evidenceReliability !== HistoricalReliabilityLevel.LOW &&
            similarityReport.evidenceReliability !== HistoricalReliabilityLevel.INSUFFICIENT_DATA
        ) {
            reliability = HistoricalReliabilityLevel.HIGH;
        } else if (
            sanitizedCandles.length >= 180 &&
            integrityReport.dataQualityPct >= 80 &&
            (!outInsufficient || !simInsufficient)
        ) {
            reliability = HistoricalReliabilityLevel.MEDIUM;
        }

        const simSummaryPart = simInsufficient
            ? `Pattern similarity: insufficient comparable matches (${similarityReport.matchesFoundCount}). `
            : `${similarityReport.matchesFoundCount} similar situations (${(similarityReport.avgSimilarityScore * 100).toFixed(0)}% avg similarity). `;
        const outSummaryPart = outInsufficient
            ? "Walk-forward outcomes: insufficient trade sample (<80)."
            : `Net historical win rate: ${outcomeStats.winRatePct.toFixed(1)}%, Expectancy: ${outcomeStats.expectancyR >= 0 ? "+" : ""}${outcomeStats.expectancyR.toFixed(2)}R (n=${outcomeStats.totalTradesAnalyzed}).`;

        const summary = `Historical Intelligence [${integrityReport.provenance ?? provenance}]: ${sanitizedCandles.length} validated candles (${coverageDays} d span, ${integrityReport.dataQualityPct.toFixed(1)}% completeness, ${integrityReport.gapsDetectedCount} gap(s)). ${simSummaryPart}${outSummaryPart}`;

        const contProb = currentBias === DirectionalBias.BEARISH
            ? similarityReport.bearishContinuationProbabilityPct
            : similarityReport.bullishContinuationProbabilityPct;
        const influenceSummary = simInsufficient
            ? `Empirical continuation unavailable (insufficient similarity matches). S/R Confluence: ${structureReport.unmitigatedOrderBlocks.length} active order blocks, ${structureReport.unfilledFvgs.length} unfilled FVGs.`
            : `Empirical Evidence: ${contProb.toFixed(1)}% continuation probability. S/R Confluence: ${structureReport.unmitigatedOrderBlocks.length} active order blocks, ${structureReport.unfilledFvgs.length} unfilled FVGs.`;

        return {
            symbol,
            timeframe,
            earliestDataAvailableMs: earliestMs,
            latestSynchronizedAtMs: latestMs,
            totalHistoricalCandles: sanitizedCandles.length,
            coverageDays,
            dataCompletenessPct: integrityReport.dataQualityPct,
            trendContext: currentBias,
            patternSimilarity: similarityReport,
            candlestickIntelligence: candleStats,
            elliottWaveIntelligence: elliottStats,
            trendLifecycleIntelligence: lifecycleStats,
            outcomeValidation: outcomeStats,
            evidenceReliability: reliability,
            summary,
            signalInfluenceSummary: influenceSummary,
            evidenceVersion: "hist-v2.0",
            dataProvenance: integrityReport.provenance ?? provenance,
            corruptCandlesFiltered: integrityReport.corruptCandlesCount,
            unclosedCandlesDropped: integrityReport.unclosedDroppedCount ?? 0,
            duplicatesRemoved: integrityReport.duplicatesRemovedCount,
            gapsDetectedCount: integrityReport.gapsDetectedCount,
            missingCandlesCount: integrityReport.missingCandlesCount ?? 0,
            detectedGaps: validation.detectedGaps
        };
    }

    private inferRecentCandlePattern(candles: Candle[]): string {
        if (candles.length < 3) return "NONE";
        const c = candles[candles.length - 1];
        const prev = candles[candles.length - 2];
        const range = c.high - c.low;
        if (range <= 0) return "NONE";
        const body = Math.abs(c.close - c.open);
        const lowerWick = Math.min(c.open, c.close) - c.low;
        const upperWick = c.high - Math.max(c.open, c.close);

        if (prev.close < prev.open && c.close > c.open && c.close >= prev.open && c.open <= prev.close) {
            return "BULLISH_ENGULFING";
        }
        if (prev.close > prev.open && c.close < c.open && c.close <= prev.open && c.open >= prev.close) {
            return "BEARISH_ENGULFING";
        }
        if (lowerWick >= 2.0 * Math.max(body, 1e-9) && upperWick <= 0.25 * range) {
            return "BULLISH_REJECTION";
        }
        if (upperWick >= 2.0 * Math.max(body, 1e-9) && lowerWick <= 0.25 * range) {
            return "BEARISH_REJECTION";
        }
        if (c.high <= prev.high * 1.0005 && c.low >= prev.low * 0.9995) {
            return "INSIDE_BAR";
        }
        if (c.high >= prev.high && c.low <= prev.low && body >= 0.35 * range) {
            return "OUTSIDE_BAR";
        }
        return "NONE";
    }

    private buildInsufficientReport(
        symbol: string,
        timeframe: string,
        integrityReport: HistoricalDataIntegrityReport,
        coverageDays: number,
        bias: DirectionalBias
    ): HistoricalIntelligenceReport {
        const count = integrityReport.validCandlesCount;
        return {
            symbol,
            timeframe,
            earliestDataAvailableMs: integrityReport.earliestCandleTime,
            latestSynchronizedAtMs: integrityReport.latestCandleTime,
            totalHistoricalCandles: count,
            coverageDays,
            dataCompletenessPct: integrityReport.dataQualityPct,
            trendContext: bias,
            patternSimilarity: this.buildEmptySimilarityReport(
                symbol,
                timeframe,
                integrityReport.latestCandleTime ?? 0
            ),
            candlestickIntelligence: null,
            elliottWaveIntelligence: null,
            trendLifecycleIntelligence: null,
            outcomeValidation: null,
            evidenceReliability: HistoricalReliabilityLevel.INSUFFICIENT_DATA,
            summary: `Insufficient historical data (${count}/50 valid closed candles, ${integrityReport.gapsDetectedCount} gap(s)).`,
            signalInfluenceSummary: "No historical evidence adjustments applied due to insufficient history.",
            evidenceVersion: "hist-v2.0",
            dataProvenance: integrityReport.provenance ?? "LIVE_BINANCE_FUTURES",
            corruptCandlesFiltered: integrityReport.corruptCandlesCount,
            unclosedCandlesDropped: integrityReport.unclosedDroppedCount ?? 0,
            duplicatesRemoved: integrityReport.duplicatesRemovedCount,
            gapsDetectedCount: integrityReport.gapsDetectedCount,
            missingCandlesCount: integrityReport.missingCandlesCount ?? 0,
            detectedGaps: integrityReport.detectedGaps ?? []
        };
    }

    private buildEmptySimilarityReport(symbol: string, timeframe: string, queryTime: number) {
        return {
            symbol,
            timeframe,
            queryCandleTime: queryTime,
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
            sampleSize: 0,
            confidenceIntervalMarginPct: 0,
            evidenceReliability: HistoricalReliabilityLevel.INSUFFICIENT_DATA,
            summary: "Insufficient historical matches found.",
            topMatches: [],
            insufficientData: true
        };
    }
}
