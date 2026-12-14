package com.example.model

enum class TrendBias(val label: String) {
    STRONG_BULLISH("Strong Bullish"),
    BULLISH("Bullish"),
    NEUTRAL("Neutral"),
    BEARISH("Bearish"),
    STRONG_BEARISH("Strong Bearish");

    val isBullish: Boolean get() = this == STRONG_BULLISH || this == BULLISH
    val isBearish: Boolean get() = this == STRONG_BEARISH || this == BEARISH
}

enum class MarketStructureState(val label: String) {
    UPTREND_HH_HL("HH / HL Uptrend"),
    DOWNTREND_LH_LL("LH / LL Downtrend"),
    TRANSITION("Structural Transition"),
    RANGING("Range / Chop")
}

enum class BreakoutDirection(val label: String) {
    BULLISH("Bullish"),
    BEARISH("Bearish"),
    NONE("None")
}

enum class CandlePatternType(
    val label: String,
    val isBullish: Boolean = false,
    val isBearish: Boolean = false
) {
    HAMMER("Hammer", isBullish = true),
    INVERTED_HAMMER("Inverted Hammer", isBullish = true),
    SHOOTING_STAR("Shooting Star", isBearish = true),
    HANGING_MAN("Hanging Man", isBearish = true),
    BULLISH_PIN_BAR("Bullish Pin Bar", isBullish = true),
    BEARISH_PIN_BAR("Bearish Pin Bar", isBearish = true),
    BULLISH_ENGULFING("Bullish Engulfing", isBullish = true),
    BEARISH_ENGULFING("Bearish Engulfing", isBearish = true),
    MORNING_STAR("Morning Star", isBullish = true),
    EVENING_STAR("Evening Star", isBearish = true),
    PIERCING_PATTERN("Piercing Pattern", isBullish = true),
    DARK_CLOUD_COVER("Dark Cloud Cover", isBearish = true),
    TWEEZER_BOTTOM("Tweezer Bottom", isBullish = true),
    TWEEZER_TOP("Tweezer Top", isBearish = true),
    THREE_WHITE_SOLDIERS("Three White Soldiers", isBullish = true),
    THREE_BLACK_CROWS("Three Black Crows", isBearish = true),
    BULLISH_HARAMI("Bullish Harami", isBullish = true),
    BEARISH_HARAMI("Bearish Harami", isBearish = true),
    BULLISH_HARAMI_CROSS("Bullish Harami Cross", isBullish = true),
    BEARISH_HARAMI_CROSS("Bearish Harami Cross", isBearish = true),
    STRONG_BULL_MARUBOZU("Bullish Momentum Candle", isBullish = true),
    STRONG_BEAR_MARUBOZU("Bearish Momentum Candle", isBearish = true),
    DOJI("Doji"),
    DRAGONFLY_DOJI("Dragonfly Doji", isBullish = true),
    GRAVESTONE_DOJI("Gravestone Doji", isBearish = true),
    SPINNING_TOP("Spinning Top"),
    INSIDE_BAR("Inside Bar"),
    OUTSIDE_BAR("Outside Bar"),
    NONE("None");

    val direction: CandlestickDirection
        get() = when {
            isBullish -> CandlestickDirection.BULLISH
            isBearish -> CandlestickDirection.BEARISH
            else -> CandlestickDirection.NEUTRAL
        }

    val isNeutral: Boolean get() = !isBullish && !isBearish

    companion object {
        fun fromKind(kind: com.example.model.CandlestickPatternKind?): CandlePatternType = when (kind) {
            com.example.model.CandlestickPatternKind.HAMMER -> HAMMER
            com.example.model.CandlestickPatternKind.INVERTED_HAMMER -> INVERTED_HAMMER
            com.example.model.CandlestickPatternKind.SHOOTING_STAR -> SHOOTING_STAR
            com.example.model.CandlestickPatternKind.HANGING_MAN -> HANGING_MAN
            com.example.model.CandlestickPatternKind.BULLISH_PIN_BAR -> BULLISH_PIN_BAR
            com.example.model.CandlestickPatternKind.BEARISH_PIN_BAR -> BEARISH_PIN_BAR
            com.example.model.CandlestickPatternKind.BULLISH_ENGULFING -> BULLISH_ENGULFING
            com.example.model.CandlestickPatternKind.BEARISH_ENGULFING -> BEARISH_ENGULFING
            com.example.model.CandlestickPatternKind.MORNING_STAR -> MORNING_STAR
            com.example.model.CandlestickPatternKind.EVENING_STAR -> EVENING_STAR
            com.example.model.CandlestickPatternKind.PIERCING_PATTERN -> PIERCING_PATTERN
            com.example.model.CandlestickPatternKind.DARK_CLOUD_COVER -> DARK_CLOUD_COVER
            com.example.model.CandlestickPatternKind.TWEEZER_BOTTOM -> TWEEZER_BOTTOM
            com.example.model.CandlestickPatternKind.TWEEZER_TOP -> TWEEZER_TOP
            com.example.model.CandlestickPatternKind.THREE_WHITE_SOLDIERS -> THREE_WHITE_SOLDIERS
            com.example.model.CandlestickPatternKind.THREE_BLACK_CROWS -> THREE_BLACK_CROWS
            com.example.model.CandlestickPatternKind.BULLISH_HARAMI -> BULLISH_HARAMI
            com.example.model.CandlestickPatternKind.BEARISH_HARAMI -> BEARISH_HARAMI
            com.example.model.CandlestickPatternKind.BULLISH_HARAMI_CROSS -> BULLISH_HARAMI_CROSS
            com.example.model.CandlestickPatternKind.BEARISH_HARAMI_CROSS -> BEARISH_HARAMI_CROSS
            com.example.model.CandlestickPatternKind.BULLISH_MARUBOZU -> STRONG_BULL_MARUBOZU
            com.example.model.CandlestickPatternKind.BEARISH_MARUBOZU -> STRONG_BEAR_MARUBOZU
            com.example.model.CandlestickPatternKind.DOJI -> DOJI
            com.example.model.CandlestickPatternKind.DRAGONFLY_DOJI -> DRAGONFLY_DOJI
            com.example.model.CandlestickPatternKind.GRAVESTONE_DOJI -> GRAVESTONE_DOJI
            com.example.model.CandlestickPatternKind.SPINNING_TOP -> SPINNING_TOP
            com.example.model.CandlestickPatternKind.INSIDE_BAR -> INSIDE_BAR
            com.example.model.CandlestickPatternKind.OUTSIDE_BAR -> OUTSIDE_BAR
            null -> NONE
        }
    }
}

enum class SrReactionType(val label: String) {
    SUPPORT_BOUNCE("Support Bounce"),
    RESISTANCE_REJECTION("Resistance Rejection"),
    NONE("None")
}

enum class SignalQuality(val label: String) {
    ELITE("ELITE (90+)"),
    HIGH("HIGH (80-89)"),
    MODERATE("MODERATE"),
    LOW("LOW"),
    NONE("NO TRADE")
}

enum class HighAccuracySignalState(val label: String) {
    PENDING("PENDING"),
    CONFIRMED("CONFIRMED"),
    WARNING("WARNING"),
    TP1_HIT("TP1 HIT"),
    TP2_HIT("TP2 HIT"),
    TP3_HIT("TP3 HIT"),
    STOPPED("STOPPED"),
    INVALIDATED("INVALIDATED"),
    EXPIRED("EXPIRED"),
    CANCELLED("CANCELLED");

    val isLiveActive: Boolean
        get() = this == CONFIRMED || this == WARNING || this == TP1_HIT || this == TP2_HIT

    val isTerminal: Boolean
        get() = this == STOPPED || this == INVALIDATED || this == EXPIRED || this == CANCELLED || this == TP3_HIT
}

enum class HighAccuracyDecision(val label: String, val shortLabel: String) {
    CONFIRMED_LONG("CONFIRMED LONG", "CONF. LONG"),
    CONFIRMED_SHORT("CONFIRMED SHORT", "CONF. SHORT"),
    NO_TRADE("NO TRADE", "NO TRADE")
}

enum class SignalLifecycleDecision(val label: String) {
    WAIT("WAIT"),
    WATCH("WATCH"),
    CONFIRMED("CONFIRMED"),
    REJECTED("REJECTED"),
    EXPIRED("EXPIRED"),
    INVALIDATED("INVALIDATED")
}

data class DataValidationResult(
    val isValid: Boolean,
    val symbol: String,
    val timeframe: Timeframe,
    val closedCandles: List<Candle>,
    val latestClosedCandleTimeMillis: Long?,
    val issues: List<String>,
    val droppedUnclosedCandle: Boolean,
    val isMirrorFallback: Boolean,
    val isOptional: Boolean = false,
    val isStale: Boolean = false
)

data class TimeframeTrendStatus(
    val timeframe: Timeframe,
    val roleLabel: String,
    val trend: TrendBias,
    val ema9: Double,
    val ema21: Double,
    val ema50: Double,
    val ema200: Double?,
    val adx14: Double,
    val plusDi: Double,
    val minusDi: Double,
    val rsi14: Double,
    val macdHist: Double,
    val atr14: Double,
    val marketStructure: MarketStructureState,
    val closedAtMillis: Long,
    val ema20: Double = ema21
)

enum class ObstacleCategory(val label: String) {
    STRONG_OBSTACLE("STRONG OBSTACLE"),
    MODERATE_OBSTACLE("MODERATE OBSTACLE"),
    WEAK_OBSTACLE("WEAK OBSTACLE"),
    NO_SIGNIFICANT_OBSTACLE("NO SIGNIFICANT OBSTACLE")
}

enum class ObstacleDecision(val label: String) {
    PASS("PASS"),
    WAIT("WAIT"),
    REJECT("REJECT")
}

data class StructuralLevel(
    val price: Double,
    val isResistance: Boolean,
    val reactionCount: Int,
    val weightedReactions: Double,
    val lastReactionAgeBars: Int,
    val invalidationCount: Int,
    val isInvalidated: Boolean,
    val rejectionStrength: Double,
    val volumeRatioAtLevel: Double,
    val sourceTimeframe: Timeframe
)

data class StructuralObstacleAssessment(
    val category: ObstacleCategory,
    val obstaclePrice: Double?,
    val distanceAtr: Double?,
    val distancePct: Double?,
    val wallStrengthScore: Int,
    val threatIndex: Int,
    val reactionCount: Int,
    val lastReactionAgeBars: Int?,
    val rejectionStrengthPct: Int,
    val volumeRatioAtLevel: Double,
    val htfConfluence: List<Timeframe>,
    val tp1SpacePct: Double?,
    val obstacleNetRr: Double?,
    val passed: Boolean,
    val reason: String,
    val decision: ObstacleDecision = if (passed) ObstacleDecision.PASS else ObstacleDecision.REJECT,
    val strategyContextNote: String? = null
)

data class PriceActionSetup(
    val confirmedBreakout: BreakoutDirection,
    val breakoutRetest: BreakoutDirection,
    val structure: MarketStructureState,
    val candlePattern: CandlePatternType,
    val srReaction: SrReactionType,
    val swingHighs: List<Double>,
    val swingLows: List<Double>,
    val details: List<String>,
    val resistanceLevels: List<StructuralLevel> = emptyList(),
    val supportLevels: List<StructuralLevel> = emptyList(),
    val candlePatternDirection: CandlestickDirection = candlePattern.direction,
    val candlePatternState: CandlestickPatternState = if (candlePattern == CandlePatternType.NONE) {
        CandlestickPatternState.INVALIDATED_PATTERN
    } else {
        CandlestickPatternState.CONFIRMED_PATTERN
    },
    val candlePatternScore: Int = 0,
    val opposingCandlePattern: CandlePatternType = CandlePatternType.NONE
)

data class SignalGateResult(
    val gateNumber: Int,
    val name: String,
    val passed: Boolean,
    val reason: String
)

data class CategoryScore(
    val category: String,
    val score: Int,
    val maxScore: Int,
    val detail: String
)

data class NetTradePlan(
    val direction: HighAccuracyDecision,
    val entryPrice: Double,
    val stopLoss: Double,
    val takeProfit1: Double,
    val takeProfit2: Double,
    val takeProfit3: Double,
    val positionSizeUnits: Double,
    val notionalUsd: Double,
    val requiredMarginUsd: Double,
    val estLiquidationPrice: Double,
    val estLiquidationDistancePct: Double,
    val grossRiskRewardTp1: Double,
    val grossRiskRewardTp2: Double,
    val netRiskRewardTp1: Double,
    val netRiskRewardTp2: Double,
    val roundTripFeeAndSlippagePct: Double,
    val estimatedFundingCostPct: Double,
    val netRiskDollar: Double,
    val supportedTakeProfitCount: Int = 3,
    val tp1Rationale: String = "",
    val tp2Rationale: String? = null,
    val tp3Rationale: String? = null,
    val stopLossRationale: String = "",
    val invalidationCondition: String = "",
    val entryZoneLow: Double = entryPrice,
    val entryZoneHigh: Double = entryPrice,
    val entryDeviationPct: Double = 0.0,
    val riskWarnings: List<String> = emptyList()
)

data class CalibrationBucket(
    val minScore: Int,
    val maxScore: Int,
    val totalTrades: Int,
    val wins: Int,
    val calibratedProbabilityPct: Int
)

data class HighAccuracyEvaluation(
    val symbol: String,
    val entryTimeframe: Timeframe,
    val mode: AnalysisMode,
    val decision: HighAccuracyDecision,
    val signalState: HighAccuracySignalState,
    val confluenceScore: Int,
    val scoreThreshold: Int,
    val signalQuality: SignalQuality,
    val calibratedWinProbabilityPct: Int?,
    val calibrationSampleNote: String,
    val categoryScores: List<CategoryScore>,
    val mtfStatuses: Map<Timeframe, TimeframeTrendStatus>,
    val priceAction: PriceActionSetup,
    val gates: List<SignalGateResult>,
    val rejectionReasons: List<String>,
    val netTradePlan: NetTradePlan?,
    val candleConfirmationTimeMillis: Long,
    val expiresAtMillis: Long,
    val adx14: Double,
    val bbWidthPct: Double,
    val volumeRatio: Double,
    val evaluatedAtMillis: Long,
    val obstacleAssessment: StructuralObstacleAssessment? = null,
    val institutionalAnalysis: InstitutionalAnalysisBundle? = null,
    val calibrationSampleCount: Int = 0,
    val spotFallbackBlocked: Boolean = false,
    val signalId: String? = null,
    val invalidationReason: String? = null,
    val invalidatedAtMillis: Long? = null,
    val finalOutcome: FinalSignalOutcome = when (decision) {
        HighAccuracyDecision.CONFIRMED_LONG -> FinalSignalOutcome.CONFIRMED_LONG
        HighAccuracyDecision.CONFIRMED_SHORT -> FinalSignalOutcome.CONFIRMED_SHORT
        HighAccuracyDecision.NO_TRADE -> FinalSignalOutcome.NO_TRADE
    },
    val waitCondition: String? = null,
    val explainableReport: ExplainableAnalysisReport? = null,
    val elliottWave: ElliottWaveAnalysis? = null,
    val adaptiveReport: AdaptiveDecisionReport? = null,
    val lifecycleDecision: SignalLifecycleDecision = when (finalOutcome) {
        FinalSignalOutcome.CONFIRMED_LONG, FinalSignalOutcome.CONFIRMED_SHORT -> SignalLifecycleDecision.CONFIRMED
        FinalSignalOutcome.WAIT -> SignalLifecycleDecision.WAIT
        FinalSignalOutcome.INVALID_SETUP -> SignalLifecycleDecision.INVALIDATED
        FinalSignalOutcome.DATA_UNAVAILABLE, FinalSignalOutcome.NO_TRADE -> SignalLifecycleDecision.REJECTED
    },
    val signalVersion: Int = 1,
    val marketCategory: String = "Futures Perpetual",
    val optionalTimingNote: String? = null,
    val historicalIntelligence: HistoricalIntelligenceReport? = null,
    val historicalEvidenceImpact: HistoricalEvidenceImpact? = null
)

enum class BacktestRegime(val label: String) {
    BULL_MARKET("Bull Market"),
    BEAR_MARKET("Bear Market"),
    SIDEWAYS_MARKET("Sideways"),
    HIGH_VOLATILITY("High Volatility"),
    LOW_VOLATILITY("Low Volatility")
}

enum class BacktestSplit(val label: String) {
    TRAINING("Training (50%)"),
    VALIDATION("Validation (25%)"),
    OUT_OF_SAMPLE("Out-of-Sample (25%)")
}

enum class BacktestExitReason(val label: String) {
    TAKE_PROFIT_2("TP2 (2.5R)"),
    TAKE_PROFIT_1("TP1 (1.5R)"),
    STOP_LOSS("Stop Loss"),
    TIME_EXPIRY("Expired")
}

data class BacktestTrade(
    val symbol: String,
    val timeframe: Timeframe,
    val direction: HighAccuracyDecision,
    val entryTimeMillis: Long,
    val exitTimeMillis: Long,
    val entryPrice: Double,
    val exitPrice: Double,
    val stopLoss: Double,
    val takeProfit1: Double,
    val takeProfit2: Double,
    val confluenceScore: Int,
    val netPnlUsd: Double,
    val rMultiple: Double,
    val exitReason: BacktestExitReason,
    val regime: BacktestRegime,
    val volatilityRegime: BacktestRegime,
    val split: BacktestSplit,
    val setupCategory: String = "Breakout / Structure",
    val layeredRegime: MarketRegime8 = MarketRegime8.WEAK_TREND,
    val strategyType: AdaptiveStrategyType = AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
    val lifecycleStage: TrendLifecycleStage = TrendLifecycleStage.ACTIVE_TREND,
    val holdBars: Int = 1,
    val hitTp1Partial: Boolean = false,
    val lateEntryFlag: Boolean = false,
    val falseReversalFlag: Boolean = false
)

data class BacktestSegmentStats(
    val label: String,
    val trades: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val netProfitUsd: Double,
    val expectancyR: Double,
    val avgRMultiple: Double
)

data class BacktestReport(
    val symbol: String,
    val timeframe: Timeframe,
    val barsTested: Int,
    val startTimeMillis: Long,
    val endTimeMillis: Long,
    val totalTrades: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val netProfitUsd: Double,
    val netProfitPct: Double,
    val expectancyUsd: Double,
    val expectancyR: Double,
    val maxDrawdownUsd: Double,
    val maxDrawdownPct: Double,
    val avgRMultiple: Double,
    val longStats: BacktestSegmentStats,
    val shortStats: BacktestSegmentStats,
    val regimeStats: List<BacktestSegmentStats>,
    val splitStats: List<BacktestSegmentStats>,
    val timeframeStats: List<BacktestSegmentStats>,
    val calibrationBuckets: List<CalibrationBucket>,
    val trades: List<BacktestTrade>,
    val maxConsecutiveLosses: Int = 0,
    val setupCategoryStats: List<BacktestSegmentStats> = emptyList(),
    val layeredRegimeStats: List<BacktestSegmentStats> = emptyList(),
    val strategyStats: List<BacktestSegmentStats> = emptyList(),
    val regimePerformanceReports: List<RegimePerformanceReport> = emptyList(),
    val qualityDiagnostics: BacktestQualityDiagnostics? = null,
    val walkForwardFolds: List<WalkForwardFoldSummary> = emptyList()
)
