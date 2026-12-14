package com.example.model

/**
 * Models for the FuturePlus Adaptive Trend Intelligence & Multi-Strategy Signal System.
 * All scores/confidence levels remain distinct from calibrated statistical win probability.
 */

enum class TrendLifecycleStage(val label: String) {
    EARLY_FORMATION("Early Formation"),
    EARLY_EXPANSION("Early Expansion"),
    EARLY_TREND("Early Trend"),
    TREND_EXPANSION("Trend Expansion"),
    ACTIVE_TREND("Active Trend"),
    MATURE_TREND("Mature Trend"),
    TREND_EXHAUSTION("Trend Exhaustion"),
    EXHAUSTED_TREND("Exhausted Trend"),
    REVERSAL_CONFIRMED("Reversal Confirmed"),
    REVERSAL_NEW_TREND("Reversal / New Trend")
}

enum class ReversalProgressionState(val label: String) {
    NONE("No Reversal Signal"),
    EARLY_EXHAUSTION_WARNING("Early Exhaustion Warning"),
    DEVELOPING_REVERSAL("Developing Reversal"),
    CONFIRMED_STRUCTURAL_REVERSAL("Confirmed Structural Reversal"),
    FAILED_REVERSAL("Failed Reversal"),
    NEW_TREND_ESTABLISHED("New Trend Established")
}

enum class DirectionalBias(val label: String) {
    BULLISH("Bullish"),
    BEARISH("Bearish"),
    NEUTRAL("Neutral")
}

enum class VolatilityCondition(val label: String) {
    COMPRESSED("Compressed (Squeeze)"),
    LOW("Low Volatility"),
    NORMAL("Normal Volatility"),
    EXPANDING("Expanding Volatility"),
    EXTREME("Extreme Volatility")
}

enum class AdaptiveStrategyType(
    val code: String,
    val label: String,
    val directionIsShort: Boolean?
) {
    BULLISH_TREND_FOLLOWING("A", "Bullish Trend Following", false),
    BEARISH_TREND_FOLLOWING("B", "Bearish Trend Following", true),
    BULLISH_REVERSAL("C", "Bullish Reversal", false),
    BEARISH_REVERSAL("D", "Bearish Reversal", true),
    RANGE_MARKET("E", "Range Market", null),
    VOLATILITY_COMPRESSION_BREAKOUT("F", "Volatility Compression / Breakout", null),
    HIGH_VOLATILITY("G", "High Volatility Tactical", null)
}

enum class AdaptiveMtfMode(val label: String) {
    TREND_CONTINUATION("Trend Continuation"),
    COUNTERTREND_REVERSAL("Countertrend Reversal"),
    RANGE_TRADING("Range Trading"),
    BREAKOUT_TRADING("Breakout Trading")
}

enum class AdaptiveMtfRole(val label: String) {
    MACRO_CONTEXT_1D("1D Macro Trend Context"),
    MAIN_STRUCTURE_4H("4H Main Market Structure"),
    SHORT_TERM_REVERSAL_1H("1H Short-Term Trend & Reversal Context"),
    ENTRY_EXECUTION_15M("15m Entry & Execution"),
    MICRO_TIMING_5M("5m Micro Timing")
}

data class AdaptiveMtfRoleAssessment(
    val timeframe: Timeframe,
    val role: AdaptiveMtfRole,
    val trendBias: TrendBias,
    val structureState: MarketStructureState,
    val isExhausted: Boolean,
    val exhaustionScore: Int,
    val hasChochTowardCandidate: Boolean,
    val hasBosTowardCandidate: Boolean,
    val hasSweepOrTrapTowardCandidate: Boolean,
    val summary: String
)

data class AdaptiveMtfAssessment(
    val mode: AdaptiveMtfMode,
    val roleAssessments: List<AdaptiveMtfRoleAssessment>,
    val alignmentScore: Int,
    val contextualConflictPresent: Boolean,
    val conflictBlocksStrategy: Boolean,
    val allowsCandidate: Boolean,
    val requiresWait: Boolean,
    val explanation: String,
    val alignedCount: Int = 0,
    val neutralCount: Int = 0,
    val opposingCount: Int = 0,
    val missingCount: Int = 0
)

data class AdaptiveWeightEntry(
    val factorName: String,
    val rawNormalizedScore: Int, // 0..100
    val weightPct: Double,       // sum of present factors = 100 or unscaled profile weight
    val weightedContribution: Double,
    val evidencePresent: Boolean,
    val detail: String
)

data class AdaptiveWeightProfile(
    val strategyType: AdaptiveStrategyType,
    val normalizedScore: Int, // 0..100
    val entries: List<AdaptiveWeightEntry>,
    val missingFactors: List<String>,
    val antiDoubleCountNote: String = "Orthogonal buckets prevent double-counting overlapping BOS, sweep, and momentum signals; missing feeds contribute 0 positive score.",
    val historicalEvidenceImpact: HistoricalEvidenceImpact? = null
)

enum class SignalBlockCategory(val label: String) {
    HARD_SAFETY_GATE("Hard Safety Gate"),
    STRATEGY_CONFIRMATION_GATE("Strategy Confirmation Gate"),
    QUALITY_CONTROL("Signal Quality Control")
}

data class SignalBlockReason(
    val code: String,
    val category: SignalBlockCategory,
    val message: String
)

data class TrendLifecycleReport(
    val stage: TrendLifecycleStage,
    val dominantTrendBias: DirectionalBias,
    val reversalState: ReversalProgressionState,
    val reversalDirection: ReversalDirection,
    val exhaustionScore: Int,
    val reversalProgressScore: Int,
    val extensionAtr: Double,
    val pullbackDepthPct: Double,
    val emaSlopePct: Double,
    val emaSeparationPct: Double,
    val adx14: Double,
    val adxDelta5: Double,
    val trendPersistencePct: Double,
    val hasRsiOrMacdDivergence: Boolean,
    val hasLiquiditySweep: Boolean,
    val hasFailedBreakout: Boolean,
    val hasChochShift: Boolean,
    val hasBosShift: Boolean,
    val isOverextended: Boolean,
    val blocksNewContinuation: Boolean,
    val evidence: List<String>,
    val summary: String
)

data class StrategyCandidateReport(
    val strategyType: AdaptiveStrategyType,
    val candidateIsShort: Boolean,
    val eligibleInContext: Boolean,
    val normalizedScore: Int,
    val mtfAllows: Boolean,
    val triggerReady: Boolean,
    val hardSafetyFailed: Boolean,
    val blockReasons: List<SignalBlockReason>,
    val rationale: String
)

data class AdaptiveDecisionReport(
    val selectedStrategy: AdaptiveStrategyType,
    val candidateDirection: HighAccuracyDecision,
    val finalOutcome: FinalSignalOutcome,
    val regime: MarketRegime8,
    val regimeConfidence: Int,
    val directionalBias: DirectionalBias,
    val volatilityCondition: VolatilityCondition,
    val trendStrength: Int,
    val lifecycleReport: TrendLifecycleReport,
    val mtfAssessment: AdaptiveMtfAssessment,
    val weightProfile: AdaptiveWeightProfile,
    val strategyConfidence: Int,
    val entryQuality: Int,
    val entryTrigger: EntryTriggerType,
    val entryPrice: Double?,
    val stopLoss: Double?,
    val takeProfits: List<Double>,
    val netRiskReward: Double?,
    val lateEntryDetected: Boolean,
    val lateEntryWarning: String?,
    val reversalRiskLevel: ReversalRiskLevel,
    val blockReasons: List<SignalBlockReason>,
    val missingConfirmations: List<String>,
    val evaluatedStrategies: List<StrategyCandidateReport>,
    val timestampMillis: Long,
    val timeframe: Timeframe,
    val summary: String,
    val historicalEvidenceImpact: HistoricalEvidenceImpact? = null
)

data class RegimePerformanceReport(
    val regime: MarketRegime8,
    val trades: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val expectancyR: Double,
    val avgRMultiple: Double,
    val netProfitUsd: Double,
    val maxDrawdownPct: Double,
    val avgHoldHours: Double,
    val lateEntryRatePct: Double,
    val falseReversalRatePct: Double
)

data class BacktestQualityDiagnostics(
    val avgHoldHours: Double,
    val lateEntryCount: Int,
    val lateEntryRatePct: Double,
    val falseReversalCount: Int,
    val falseReversalRatePct: Double,
    val missedValidSetupCount: Int,
    val missedValidSetupRatePct: Double,
    val partialTp1HitCount: Int,
    val breakEvenMovedCount: Int,
    val trailingStopExitCount: Int
)

data class WalkForwardFoldSummary(
    val foldIndex: Int,
    val trainTrades: Int,
    val oosTrades: Int,
    val trainExpectancyR: Double,
    val oosExpectancyR: Double,
    val oosWinRatePct: Double,
    val recommendedThreshold: Int
)
