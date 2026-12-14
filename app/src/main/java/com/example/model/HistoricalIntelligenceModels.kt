package com.example.model

enum class HistoricalReliabilityLevel {
    HIGH,
    MEDIUM,
    LOW,
    INSUFFICIENT_DATA
}

enum class HistoricalStructureType {
    SWING_HIGH,
    SWING_LOW,
    BOS_BULLISH,
    BOS_BEARISH,
    CHOCH_BULLISH,
    CHOCH_BEARISH,
    ORDER_BLOCK,
    FVG,
    LIQUIDITY_POOL,
    LIQUIDITY_SWEEP
}

data class HistoricalSyncStatus(
    val symbol: String,
    val timeframe: String,
    val earliestCandleTime: Long?,
    val latestCandleTime: Long?,
    val totalCandles: Int,
    val isComplete: Boolean,
    val lastSyncedAtMillis: Long,
    val gapCount: Int,
    val syncCursor: Long?,
    val listingTime: Long?,
    val dataQualityPct: Double,
    val provenance: String = "LIVE_BINANCE_FUTURES",
    val corruptCandlesCount: Int = 0,
    val unclosedDroppedCount: Int = 0
)

data class HistoricalDataGap(
    val symbol: String,
    val timeframe: String,
    val gapStartTime: Long,
    val gapEndTime: Long,
    val missingCount: Int,
    val isRepaired: Boolean
)

data class HistoricalDataIntegrityReport(
    val symbol: String,
    val timeframe: String,
    val totalCandlesChecked: Int,
    val validCandlesCount: Int,
    val corruptCandlesCount: Int,
    val duplicatesRemovedCount: Int,
    val chronologicalOrderValid: Boolean,
    val gapsDetectedCount: Int,
    val earliestCandleTime: Long?,
    val latestCandleTime: Long?,
    val dataQualityPct: Double,
    val issues: List<String>,
    val unclosedDroppedCount: Int = 0,
    val missingCandlesCount: Int = 0,
    val provenance: String = "LIVE_BINANCE_FUTURES",
    val detectedGaps: List<HistoricalDataGap> = emptyList()
)

data class HistoricalStructureItem(
    val type: HistoricalStructureType,
    val candleTime: Long,
    val priceLevel: Double,
    val secondaryPriceLevel: Double? = null,
    val barIndex: Int,
    val isMitigated: Boolean,
    val volumeWeight: Double,
    val description: String
)

data class HistoricalPatternFeatureVector(
    val symbol: String,
    val timeframe: String,
    val candleTime: Long,
    val closePrice: Double,
    val regime: MarketRegime8,
    val lifecycleStage: TrendLifecycleStage,
    val directionalBias: DirectionalBias,
    val rsi14: Double,
    val macdHist: Double,
    val adx14: Double,
    val atrPct: Double,
    val bbWidthPct: Double,
    val volumeRatio: Double,
    val candlePattern: String? = null,
    val structureState: MarketStructureState,
    val hasSweep: Boolean = false,
    val hasBreakout: Boolean = false,
    val featureVector: List<Double>,
    val fwdMfePct: Double? = null,
    val fwdMaePct: Double? = null,
    val fwdReturnPct: Double? = null,
    val tp1Reached: Boolean? = null,
    val slReached: Boolean? = null,
    val barsToOutcome: Int? = null
)

data class HistoricalPatternMatch(
    val matchedCandleTime: Long,
    val matchedClosePrice: Double,
    val similarityScore: Double,
    val regime: MarketRegime8,
    val lifecycleStage: TrendLifecycleStage,
    val candlePattern: String? = null,
    val structureState: MarketStructureState,
    val subsequentMfePct: Double,
    val subsequentMaePct: Double,
    val subsequentReturnPct: Double,
    val tp1Hit: Boolean,
    val slHit: Boolean,
    val barsToOutcome: Int,
    val isContinuation: Boolean,
    val isReversal: Boolean
)

data class HistoricalSimilarityReport(
    val symbol: String,
    val timeframe: String,
    val queryCandleTime: Long,
    val matchesFoundCount: Int,
    val avgSimilarityScore: Double,
    val bullishContinuationProbabilityPct: Double,
    val bearishContinuationProbabilityPct: Double,
    val reversalProbabilityPct: Double,
    val avgMfePct: Double,
    val avgMaePct: Double,
    val expectedRewardToRisk: Double,
    val tp1HitRatePct: Double,
    val tp2HitRatePct: Double,
    val slHitRatePct: Double,
    val medianBarsToOutcome: Int,
    val sampleSize: Int,
    val confidenceIntervalMarginPct: Double,
    val evidenceReliability: HistoricalReliabilityLevel,
    val summary: String,
    val topMatches: List<HistoricalPatternMatch>,
    val insufficientData: Boolean = evidenceReliability == HistoricalReliabilityLevel.INSUFFICIENT_DATA
)

data class HistoricalCandlestickStats(
    val patternName: String,
    val occurrencesCount: Int,
    val bullishWinRatePct: Double,
    val bearishWinRatePct: Double,
    val continuationRatePct: Double,
    val reversalRatePct: Double,
    val avgMfePct: Double,
    val avgMaePct: Double,
    val avgBarsHeld: Int,
    val volumeConfirmationAdvantagePct: Double,
    val structuralConfluenceAdvantagePct: Double,
    val reliability: HistoricalReliabilityLevel
)

data class HistoricalElliottWaveStats(
    val currentWaveLabel: String,
    val historicalCompletionRatePct: Double,
    val avgExtensionRatio: Double,
    val invalidationRatePct: Double,
    val typicalRetracementFib: Double,
    val sampleCount: Int,
    val structuralConfidencePct: Int,
    val reliability: HistoricalReliabilityLevel =
        if (sampleCount >= 8) HistoricalReliabilityLevel.HIGH
        else if (sampleCount >= 3) HistoricalReliabilityLevel.MEDIUM
        else if (sampleCount >= 1) HistoricalReliabilityLevel.LOW
        else HistoricalReliabilityLevel.INSUFFICIENT_DATA
)

data class HistoricalTrendLifecycleStats(
    val currentStage: TrendLifecycleStage,
    val avgStageDurationBars: Int,
    val exhaustionProgressionProbabilityPct: Double,
    val freshContinuationProbabilityPct: Double,
    val typicalAtrExtensionAtExhaustion: Double,
    val historicalChochFollowthroughPct: Double,
    val historicalSampleCount: Int,
    val reliability: HistoricalReliabilityLevel =
        if (historicalSampleCount >= 10) HistoricalReliabilityLevel.HIGH
        else if (historicalSampleCount >= 4) HistoricalReliabilityLevel.MEDIUM
        else if (historicalSampleCount >= 1) HistoricalReliabilityLevel.LOW
        else HistoricalReliabilityLevel.INSUFFICIENT_DATA
)

data class HistoricalOutcomeStats(
    val totalTradesAnalyzed: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val expectancyR: Double,
    val maxDrawdownPct: Double,
    val avgFavorableExcursionR: Double,
    val avgAdverseExcursionR: Double,
    val tp1AchievementPct: Double,
    val tp2AchievementPct: Double,
    val tp3AchievementPct: Double,
    val slHitPct: Double,
    val medianBarsHeld: Int,
    val walkForwardSharpeRatio: Double,
    val ambiguousSameCandleCount: Int = 0,
    val breakevenCount: Int = 0,
    val sortinoRatio: Double = 0.0,
    val walkForwardOosWinRatePct: Double = 0.0,
    val walkForwardOosExpectancyR: Double = 0.0,
    val netCostAdjustmentPct: Double = 0.0,
    val liquidationEventsCount: Int = 0,
    val insufficientData: Boolean = totalTradesAnalyzed <= 0
)

data class HistoricalEvidenceImpact(
    val available: Boolean,
    val evidenceReliability: HistoricalReliabilityLevel,
    val scoreAdjustment: Double,
    val confidenceAdjustment: Int,
    val riskCautionFlag: Boolean,
    val continuationProbabilityPct: Double,
    val reversalProbabilityPct: Double,
    val historicalWinRatePct: Double,
    val sampleSize: Int,
    val explanation: String
)

data class HistoricalIntelligenceReport(
    val symbol: String,
    val timeframe: String,
    val earliestDataAvailableMs: Long?,
    val latestSynchronizedAtMs: Long?,
    val totalHistoricalCandles: Int,
    val coverageDays: Int,
    val dataCompletenessPct: Double,
    val trendContext: DirectionalBias,
    val patternSimilarity: HistoricalSimilarityReport,
    val candlestickIntelligence: HistoricalCandlestickStats? = null,
    val elliottWaveIntelligence: HistoricalElliottWaveStats? = null,
    val trendLifecycleIntelligence: HistoricalTrendLifecycleStats? = null,
    val outcomeValidation: HistoricalOutcomeStats? = null,
    val evidenceReliability: HistoricalReliabilityLevel,
    val summary: String,
    val signalInfluenceSummary: String,
    val evidenceVersion: String = "hist-v2.0",
    val dataProvenance: String = "LIVE_BINANCE_FUTURES",
    val corruptCandlesFiltered: Int = 0,
    val unclosedCandlesDropped: Int = 0,
    val duplicatesRemoved: Int = 0,
    val gapsDetectedCount: Int = 0,
    val missingCandlesCount: Int = 0,
    val detectedGaps: List<HistoricalDataGap> = emptyList(),
    val evidenceImpact: HistoricalEvidenceImpact? = null
)
