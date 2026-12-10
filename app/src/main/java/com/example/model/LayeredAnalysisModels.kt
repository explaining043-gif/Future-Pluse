package com.example.model

/**
 * Quantitative 9-Layer Multi-Timeframe Technical Analysis & Explainable Report Models.
 */

// ==================== LAYER 1: MARKET REGIME DETECTION ====================

enum class MarketRegime8(val label: String, val strategyGuidance: String) {
    STRONG_BULLISH_TREND(
        label = "Strong Bullish Trend",
        strategyGuidance = "Favor trend-continuation pullbacks to EMA20/demand and confirmed breakouts; restrict counter-trend shorts."
    ),
    STRONG_BEARISH_TREND(
        label = "Strong Bearish Trend",
        strategyGuidance = "Favor trend-continuation rallies into EMA20/supply and confirmed breakdowns; restrict counter-trend longs."
    ),
    WEAK_TREND(
        label = "Weak / Developing Trend",
        strategyGuidance = "Allow selective pullback entries at key S/R; require strong volume and clean structure for breakouts."
    ),
    RANGE_BOUND(
        label = "Range-Bound Consolidation",
        strategyGuidance = "Mean-reversion at range extremes and confirmed liquidity sweeps permitted; midrange breakouts blocked."
    ),
    HIGH_VOLATILITY(
        label = "High Volatility Expansion",
        strategyGuidance = "Elevated whip/wick risk: demand strict SL buffer, lower size or wait for structure re-anchoring."
    ),
    VOLATILITY_COMPRESSION(
        label = "Volatility Compression (Squeeze)",
        strategyGuidance = "Wait for closed-candle breakout + volume expansion; block premature directional entries."
    ),
    TREND_TRANSITION(
        label = "Trend Transition / Reversal Watch",
        strategyGuidance = "Conflicting EMA/ADX/structure signals; wait for confirmed CHoCH + BOS/retest alignment."
    ),
    UNCLASSIFIED_INSUFFICIENT_DATA(
        label = "Unclassified (Insufficient Data)",
        strategyGuidance = "Market history incomplete or invalid; all directional setups disabled."
    )
}

enum class StrategyPermission {
    TREND_FOLLOWING_PULLBACK,
    BREAKOUT_CONTINUATION,
    MEAN_REVERSION_SR,
    REVERSAL_CHOCH_SWEEP
}

data class MarketRegimeReport(
    val regime: MarketRegime8,
    val confidenceScore: Int,
    val ema20SlopePct: Double,
    val ema50SlopePct: Double,
    val adx14: Double,
    val plusDi: Double,
    val minusDi: Double,
    val atrPct: Double,
    val bbWidthPct: Double,
    val bbWidthPercentile: Double,
    val rangeRatio: Double,
    val trendPersistencePct: Double,
    val volumeRatio: Double,
    val permittedStrategies: Set<StrategyPermission>,
    val blockedStrategies: Set<StrategyPermission>,
    val summary: String,
    val directionalBias: DirectionalBias = DirectionalBias.NEUTRAL,
    val volatilityCondition: VolatilityCondition = VolatilityCondition.NORMAL,
    val trendStrength: Int = 0,
    val evidence: List<String> = emptyList(),
    val classificationReason: String = summary,
    val hysteresisApplied: Boolean = false,
    val contextualStrategies: Set<StrategyPermission> = permittedStrategies
)

// ==================== LAYER 2: MULTI-TIMEFRAME MARKET STRUCTURE ====================

enum class TrendlineDirection(val label: String) {
    ASCENDING_SUPPORT("Ascending Support Trendline"),
    DESCENDING_RESISTANCE("Descending Resistance Trendline")
}

data class TrendlineBreak(
    val timeframe: Timeframe,
    val direction: TrendlineDirection,
    val brokenAbove: Boolean,
    val trendlinePriceAtBreak: Double,
    val breakClosePrice: Double,
    val barAge: Int,
    val anchorIndices: Pair<Int, Int>,
    val description: String
)

data class TimeframeStructureDetail(
    val timeframe: Timeframe,
    val roleLabel: String,
    val trendBias: TrendBias,
    val structureState: MarketStructureState,
    val structuralStrengthScore: Int,
    val lastSwingHigh: Double?,
    val lastSwingLow: Double?,
    val bullishInvalidationLevel: Double?,
    val bearishInvalidationLevel: Double?,
    val lastStructureEvent: StructureBreakEvent?,
    val trendlineBreak: TrendlineBreak?,
    val ema20: Double,
    val ema50: Double,
    val ema200: Double?,
    val closedAtMillis: Long
)

data class TimeframeConflict(
    val higherTimeframe: Timeframe,
    val lowerTimeframe: Timeframe,
    val higherBias: TrendBias,
    val lowerBias: TrendBias,
    val severity: String,
    val description: String
)

data class MultiTimeframeStructureReport(
    val configuredStackLabel: String,
    val majorTimeframe: Timeframe,
    val intermediateTimeframe: Timeframe,
    val setupTimeframe: Timeframe,
    val timingTimeframe: Timeframe?,
    val timeframeDetails: List<TimeframeStructureDetail>,
    val overallStructuralBias: TrendBias,
    val alignmentScore: Int,
    val conflicts: List<TimeframeConflict>,
    val hasMajorConflict: Boolean,
    val trendlineBreaks: List<TrendlineBreak>,
    val summary: String,
    val alignedCount: Int = 0,
    val neutralCount: Int = 0,
    val opposingCount: Int = 0,
    val missingCount: Int = 0
)

// ==================== LAYER 3: SUPPORT, RESISTANCE & LIQUIDITY ====================

enum class MarketZoneType(val label: String) {
    MAJOR_SUPPORT("Major Support"),
    MAJOR_RESISTANCE("Major Resistance"),
    SUPPLY_ZONE("Supply Zone"),
    DEMAND_ZONE("Demand Zone"),
    SWING_LIQUIDITY_HIGH("Swing High Liquidity (BSL)"),
    SWING_LIQUIDITY_LOW("Swing Low Liquidity (SSL)"),
    EQUAL_HIGHS("Equal Highs (EQH)"),
    EQUAL_LOWS("Equal Lows (EQL)"),
    LIQUIDITY_SWEEP_BULLISH("Confirmed SSL Liquidity Sweep"),
    LIQUIDITY_SWEEP_BEARISH("Confirmed BSL Liquidity Sweep"),
    PREV_DAY_HIGH("Previous Day High (PDH)"),
    PREV_DAY_LOW("Previous Day Low (PDL)"),
    PREV_SESSION_HIGH("Previous Session High (PSH)"),
    PREV_SESSION_LOW("Previous Session Low (PSL)"),
    BREAKOUT_RETEST_SUPPORT("Breakout Retest Support"),
    BREAKOUT_RETEST_RESISTANCE("Breakdown Retest Resistance"),
    FVG_CANDIDATE_BULLISH("Bullish FVG Candidate"),
    FVG_CANDIDATE_BEARISH("Bearish FVG Candidate"),
    ORDER_BLOCK_CANDIDATE_BULLISH("Bullish OB Candidate"),
    ORDER_BLOCK_CANDIDATE_BEARISH("Bearish OB Candidate")
}

enum class ZoneFreshness(val label: String) {
    FRESH("Fresh (Untested)"),
    TESTED("Tested (1-2x)"),
    STALE_OVERWORKED("Over-tested (3+x)"),
    INVALIDATED("Invalidated")
}

data class MarketZoneCandidate(
    val id: String,
    val type: MarketZoneType,
    val timeframe: Timeframe,
    val direction: ZoneDirection,
    val lowPrice: Double,
    val highPrice: Double,
    val midpointPrice: Double,
    val detectedAtMillis: Long,
    val strengthScore: Int,
    val interactionCount: Int,
    val invalidationCondition: String,
    val isInvalidated: Boolean,
    val freshness: ZoneFreshness,
    val distancePct: Double,
    val distanceAtr: Double,
    val nonGuaranteeNote: String? = null
)

data class ZoneLiquidityReport(
    val zones: List<MarketZoneCandidate>,
    val nearestSupportZone: MarketZoneCandidate?,
    val nearestResistanceZone: MarketZoneCandidate?,
    val activeBullishSweeps: List<MarketZoneCandidate>,
    val activeBearishSweeps: List<MarketZoneCandidate>,
    val unguaranteedSmcCaveat: String = "Order Blocks and Fair Value Gaps are probability-weighted candidate zones, never guaranteed price reactions.",
    val summary: String
)

// ==================== LAYER 4: CHART & CANDLESTICK PATTERNS ====================

enum class PatternCategory(val label: String) {
    REVERSAL("Reversal Chart Pattern"),
    CONTINUATION("Continuation Chart Pattern"),
    CANDLESTICK("Candlestick Pattern")
}

enum class ChartPatternKind(
    val label: String,
    val category: PatternCategory,
    val bullishBias: Boolean?
) {
    // Reversal Patterns (11)
    HEAD_AND_SHOULDERS("Head & Shoulders", PatternCategory.REVERSAL, false),
    INVERSE_HEAD_AND_SHOULDERS("Inverse Head & Shoulders", PatternCategory.REVERSAL, true),
    DOUBLE_TOP("Double Top", PatternCategory.REVERSAL, false),
    DOUBLE_BOTTOM("Double Bottom", PatternCategory.REVERSAL, true),
    TRIPLE_TOP("Triple Top", PatternCategory.REVERSAL, false),
    TRIPLE_BOTTOM("Triple Bottom", PatternCategory.REVERSAL, true),
    RISING_WEDGE("Rising Wedge", PatternCategory.REVERSAL, false),
    FALLING_WEDGE("Falling Wedge", PatternCategory.REVERSAL, true),
    DIAMOND_TOP("Diamond Top", PatternCategory.REVERSAL, false),
    DIAMOND_BOTTOM("Diamond Bottom", PatternCategory.REVERSAL, true),
    ROUNDED_BOTTOM("Rounded Bottom", PatternCategory.REVERSAL, true),
    ROUNDED_TOP("Rounded Top", PatternCategory.REVERSAL, false),

    // Continuation Patterns (9)
    BULL_FLAG("Bull Flag", PatternCategory.CONTINUATION, true),
    BEAR_FLAG("Bear Flag", PatternCategory.CONTINUATION, false),
    BULL_PENNANT("Bull Pennant", PatternCategory.CONTINUATION, true),
    BEAR_PENNANT("Bear Pennant", PatternCategory.CONTINUATION, false),
    ASCENDING_TRIANGLE("Ascending Triangle", PatternCategory.CONTINUATION, true),
    DESCENDING_TRIANGLE("Descending Triangle", PatternCategory.CONTINUATION, false),
    SYMMETRICAL_TRIANGLE("Symmetrical Triangle", PatternCategory.CONTINUATION, null),
    RECTANGLE_CONTINUATION("Rectangle Consolidation", PatternCategory.CONTINUATION, null),
    CUP_AND_HANDLE("Cup & Handle", PatternCategory.CONTINUATION, true)
}

enum class CandlestickDirection(val label: String) {
    BULLISH("Bullish"),
    BEARISH("Bearish"),
    NEUTRAL("Neutral")
}

enum class CandlestickPatternState(val label: String) {
    FORMING_PATTERN("Forming Pattern"),
    CONFIRMED_PATTERN("Confirmed Pattern"),
    INVALIDATED_PATTERN("Invalidated Pattern")
}

enum class CandlestickConfirmationState {
    PROVISIONAL,
    CONFIRMED,
    INVALIDATED
}

data class CandleMetrics(
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val body: Double,
    val upperWick: Double,
    val lowerWick: Double,
    val range: Double,
    val bodyRatio: Double,
    val upperWickRatio: Double,
    val lowerWickRatio: Double,
    val volumeRatio: Double,
    val isBullish: Boolean
)

enum class CandlestickPatternKind(
    val label: String,
    val direction: CandlestickDirection
) {
    HAMMER("Hammer", CandlestickDirection.BULLISH),
    INVERTED_HAMMER("Inverted Hammer", CandlestickDirection.BULLISH),
    SHOOTING_STAR("Shooting Star", CandlestickDirection.BEARISH),
    HANGING_MAN("Hanging Man", CandlestickDirection.BEARISH),
    BULLISH_ENGULFING("Bullish Engulfing", CandlestickDirection.BULLISH),
    BEARISH_ENGULFING("Bearish Engulfing", CandlestickDirection.BEARISH),
    MORNING_STAR("Morning Star", CandlestickDirection.BULLISH),
    EVENING_STAR("Evening Star", CandlestickDirection.BEARISH),
    PIERCING_PATTERN("Piercing Pattern", CandlestickDirection.BULLISH),
    DARK_CLOUD_COVER("Dark Cloud Cover", CandlestickDirection.BEARISH),
    TWEEZER_BOTTOM("Tweezer Bottom", CandlestickDirection.BULLISH),
    TWEEZER_TOP("Tweezer Top", CandlestickDirection.BEARISH),
    THREE_WHITE_SOLDIERS("Three White Soldiers", CandlestickDirection.BULLISH),
    THREE_BLACK_CROWS("Three Black Crows", CandlestickDirection.BEARISH),
    BULLISH_PIN_BAR("Bullish Pin Bar", CandlestickDirection.BULLISH),
    BEARISH_PIN_BAR("Bearish Pin Bar", CandlestickDirection.BEARISH),
    DOJI("Doji", CandlestickDirection.NEUTRAL),
    DRAGONFLY_DOJI("Dragonfly Doji", CandlestickDirection.BULLISH),
    GRAVESTONE_DOJI("Gravestone Doji", CandlestickDirection.BEARISH),
    SPINNING_TOP("Spinning Top", CandlestickDirection.NEUTRAL),
    INSIDE_BAR("Inside Bar", CandlestickDirection.NEUTRAL),
    OUTSIDE_BAR("Outside Bar", CandlestickDirection.NEUTRAL),
    BULLISH_HARAMI("Bullish Harami", CandlestickDirection.BULLISH),
    BEARISH_HARAMI("Bearish Harami", CandlestickDirection.BEARISH),
    BULLISH_HARAMI_CROSS("Bullish Harami Cross", CandlestickDirection.BULLISH),
    BEARISH_HARAMI_CROSS("Bearish Harami Cross", CandlestickDirection.BEARISH),
    BULLISH_MARUBOZU("Bullish Momentum Candle", CandlestickDirection.BULLISH),
    BEARISH_MARUBOZU("Bearish Momentum Candle", CandlestickDirection.BEARISH);

    val isBullish: Boolean get() = direction == CandlestickDirection.BULLISH
    val isBearish: Boolean get() = direction == CandlestickDirection.BEARISH
    val isNeutral: Boolean get() = direction == CandlestickDirection.NEUTRAL
}

enum class PatternState(val label: String) {
    FORMING_UNCONFIRMED("Forming (Awaiting Breakout Close)"),
    CONFIRMED_BREAKOUT("Confirmed Closed-Bar Breakout"),
    RETESTING_BREAKOUT("Confirmed Breakout Retest"),
    INVALIDATED("Invalidated")
}

data class DetectedChartPattern(
    val kind: ChartPatternKind,
    val directionIsShort: Boolean,
    val state: PatternState,
    val timeframe: Timeframe,
    val startIndex: Int,
    val endIndex: Int,
    val confirmedAtMillis: Long,
    val priorTrendVerified: Boolean,
    val structuralPoints: List<Pair<Int, Double>>,
    val upperBoundary: Double,
    val lowerBoundary: Double,
    val breakoutLevel: Double,
    val invalidationLevel: Double,
    val targetProjection: Double,
    val volumeConfirmed: Boolean,
    val qualityScore: Int,
    val summary: String
)

data class DetectedCandlestickPattern(
    val kind: CandlestickPatternKind,
    val barIndex: Int,
    val closedAtMillis: Long,
    val contextZoneNote: String?,
    val volumeRatio: Double,
    val qualityScore: Int,
    val confirmationState: CandlestickConfirmationState = CandlestickConfirmationState.CONFIRMED,
    val metrics: CandleMetrics? = null,
    val direction: CandlestickDirection = kind.direction,
    val patternState: CandlestickPatternState = when (confirmationState) {
        CandlestickConfirmationState.CONFIRMED -> CandlestickPatternState.CONFIRMED_PATTERN
        CandlestickConfirmationState.PROVISIONAL -> CandlestickPatternState.FORMING_PATTERN
        CandlestickConfirmationState.INVALIDATED -> CandlestickPatternState.INVALIDATED_PATTERN
    },
    val priorTrendAligned: Boolean = false,
    val atKeyZone: Boolean = contextZoneNote != null
)

data class PatternDetectionReport(
    val chartPatterns: List<DetectedChartPattern>,
    val candlestickPatterns: List<DetectedCandlestickPattern>,
    val primaryConfirmedPattern: DetectedChartPattern?,
    val summary: String
)

// ==================== LAYER 5: INDICATORS & MOMENTUM ====================

data class MomentumVolumeReport(
    val ema20: Double,
    val ema50: Double,
    val ema200: Double?,
    val priceVsEma20Pct: Double,
    val priceVsEma50Pct: Double,
    val priceVsEma200Pct: Double?,
    val emaStackBias: TrendBias,
    val rsi14: Double,
    val prevRsi14: Double,
    val rsiDivergence: String,
    val macdLine: Double,
    val macdSignal: Double,
    val macdHist: Double,
    val prevMacdHist: Double,
    val atr14: Double,
    val atrPct: Double,
    val adx14: Double,
    val plusDi: Double,
    val minusDi: Double,
    val volumeRatio: Double,
    val volumeState: String,
    val vwapPrice: Double?,
    val vwapDistancePct: Double?,
    val momentumSummary: String,
    val antiDoubleCountNote: String = "Trend EMAs, Momentum (MACD/RSI), ADX volatility, and Volume are scored in orthogonal buckets."
)

// ==================== LAYER 6, 7 & 9: SETUP VALIDATION, SCORING & FINAL DECISION ====================

enum class EntryTriggerType(val label: String) {
    CONFIRMED_BREAKOUT("Confirmed Breakout Close"),
    BREAKOUT_RETEST("Breakout-Retest Hold"),
    SR_REJECTION("S&R Rejection + Candle Confirmation"),
    BOS_CHOCH_CONFIRMATION("BOS / CHoCH + Displacement"),
    PATTERN_BREAKOUT("Chart Pattern Confirmed Breakout"),
    LIQUIDITY_SWEEP_CONFIRMATION("Liquidity Sweep + Reclaim Close"),
    NONE("No Valid Entry Trigger")
}

data class SetupCriterionResult(
    val index: Int,
    val criterion: String,
    val passed: Boolean,
    val detail: String
)

data class ScorePenalty(
    val code: String,
    val pointsDeducted: Int,
    val reason: String
)

enum class HardRejectionReason(val label: String) {
    DATA_UNAVAILABLE("Insufficient / Stale / Corrupted Market Data"),
    SPOT_FALLBACK_ACTIVE("Spot Mirror Fallback Active (Futures Disabled)"),
    MAJOR_HTF_CONFLICT("Higher-Timeframe Trend / Structure Conflict"),
    REGIME_MISMATCH("Strategy Prohibited in Current Market Regime"),
    EXTREME_OVEREXTENSION("Price Overextended / Chasing Away From Structure"),
    NO_CONFIRMED_TRIGGER("No Closed-Candle Entry Trigger Present"),
    POOR_NET_RISK_REWARD("Net R:R After Fees/Slippage/Funding Below Minimum"),
    MISSING_INVALIDATION_OR_SL("Invalid Stop-Loss or Undefined Invalidation Level"),
    OPPOSING_OBSTACLE_WALL("Strong Opposing Structural Wall Blocking Target Path"),
    TREND_REVERSAL_INVALIDATION("Active Setup Invalidated by Reversal / Trap")
}

enum class SetupTier(val label: String, val minScore: Int) {
    ELITE_SETUP("Elite Setup (90–100)", 90),
    STRONG_SETUP("Strong Setup (80–89)", 80),
    WATCH_CONDITIONAL("Watch / Conditional (70–79)", 70),
    NO_TRADE("No Trade (<70)", 0);

    companion object {
        fun fromScore(score: Int, rejected: Boolean): SetupTier = when {
            rejected || score < 70 -> NO_TRADE
            score >= 90 -> ELITE_SETUP
            score >= 80 -> STRONG_SETUP
            else -> WATCH_CONDITIONAL
        }
    }
}

enum class FinalSignalOutcome(val label: String, val shortLabel: String) {
    CONFIRMED_LONG("CONFIRMED LONG", "CONF. LONG"),
    CONFIRMED_SHORT("CONFIRMED SHORT", "CONF. SHORT"),
    WAIT("WAIT FOR TRIGGER", "WAIT"),
    NO_TRADE("NO TRADE", "NO TRADE"),
    INVALID_SETUP("INVALID SETUP", "INVALID"),
    DATA_UNAVAILABLE("DATA UNAVAILABLE", "NO DATA")
}

data class LayeredScoreBreakdown(
    val categories: List<CategoryScore>, // 8 exact categories totaling max 100
    val rawScore: Int,
    val penalties: List<ScorePenalty>,
    val totalPenalty: Int,
    val finalScore: Int,
    val tier: SetupTier,
    val hardRejections: List<HardRejectionReason>,
    val antiDoubleCountVerified: Boolean = true
)

// ==================== LAYER 8 & PHASE 4: RISK PLAN & EXPLAINABLE ANALYSIS REPORT ====================

data class StructuralTargetLevel(
    val index: Int, // 1, 2, or 3
    val price: Double,
    val rationale: String
)

data class ExplainableAnalysisReport(
    val symbol: String,
    val entryTimeframe: Timeframe,
    val evaluatedAtMillis: Long,
    val closedCandleTimeMillis: Long,
    // 1. Market regime
    val regimeReport: MarketRegimeReport,
    // 2. Higher-timeframe bias & conflicts
    val mtfReport: MultiTimeframeStructureReport,
    // 3. Market structure state
    val structureSummary: String,
    // 4. Support, resistance & liquidity zones
    val zoneReport: ZoneLiquidityReport,
    // 5. Detected chart & candlestick patterns
    val patternReport: PatternDetectionReport,
    // 6. Indicators & momentum (including EMA 20/50/200, RSI, MACD, ATR, ADX, Vol, VWAP)
    val momentumReport: MomentumVolumeReport,
    // 7. Entry trigger evaluation
    val entryTriggerType: EntryTriggerType,
    val entryTriggerDetail: String,
    val setupCriteria: List<SetupCriterionResult>,
    // 8. Confidence score & breakdown (distinct from probability)
    val scoreBreakdown: LayeredScoreBreakdown,
    // 9. Hard rejection flags
    val hardRejections: List<HardRejectionReason>,
    // 10. Final signal decision (6 outcomes)
    val finalOutcome: FinalSignalOutcome,
    val waitMissingConfirmation: String?,
    // 11. Entry price / zone
    val entryPrice: Double?,
    val entryZoneLow: Double?,
    val entryZoneHigh: Double?,
    val entryDeviationPct: Double?,
    // 12. Stop loss + reason
    val stopLoss: Double?,
    val stopLossRationale: String?,
    // 13. Take profit targets + reasons (1..3 supported targets only)
    val takeProfitTargets: List<StructuralTargetLevel>,
    // 14. Gross/Net R:R & sizing metrics
    val grossRiskRewardTp1: Double?,
    val netRiskRewardTp1: Double?,
    val grossRiskRewardTp2: Double?,
    val netRiskRewardTp2: Double?,
    val suggestedNotionalUsd: Double?,
    val requiredMarginUsd: Double?,
    val riskWarnings: List<String>,
    // 15. Invalidation condition
    val invalidationCondition: String,
    // 16. Honest calibration / uncertainty notes
    val calibratedWinProbabilityPct: Int?,
    val calibrationSampleCount: Int,
    val calibrationNote: String,
    val uncertaintyDisclosure: String,
    val adaptiveReport: AdaptiveDecisionReport? = null
)

data class MultiSymbolBacktestReport(
    val entryTimeframe: Timeframe,
    val symbolReports: List<BacktestReport>,
    val totalSymbolsTested: Int,
    val totalTrades: Int,
    val aggregateWinRatePct: Double,
    val aggregateProfitFactor: Double,
    val aggregateNetProfitUsd: Double,
    val aggregateExpectancyR: Double,
    val worstMaxDrawdownPct: Double,
    val maxConsecutiveLossesAcrossSymbols: Int,
    val combinedOosStats: BacktestSegmentStats,
    val combinedRegimeStats: List<BacktestSegmentStats>,
    val combinedPatternStats: List<BacktestSegmentStats>
)
