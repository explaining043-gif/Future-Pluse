package com.example.model

enum class WaveDirection(val label: String) {
    BULLISH("Bullish"),
    BEARISH("Bearish"),
    NEUTRAL("Sideways / Neutral")
}

enum class WaveValidityState(val label: String) {
    VALID("VALID"),
    PROVISIONAL("PROVISIONAL"),
    INVALID("INVALID"),
    UNAVAILABLE("UNAVAILABLE")
}

enum class WaveDegree(val label: String, val rank: Int) {
    PRIMARY("Primary", 6),
    INTERMEDIATE("Intermediate", 5),
    MINOR("Minor", 4),
    MINUTE("Minute", 3),
    MINUETTE("Minuette", 2),
    SUBMINUETTE("Subminuette", 1)
}

enum class WavePatternType(val label: String, val isCorrective: Boolean) {
    IMPULSE("5-Wave Impulse (1-2-3-4-5)", false),
    LEADING_DIAGONAL("Leading Diagonal (W1/A)", false),
    ENDING_DIAGONAL("Ending Diagonal (W5/C)", false),
    ZIGZAG("Zigzag (A-B-C)", true),
    FLAT_REGULAR("Regular Flat (A-B-C)", true),
    FLAT_EXPANDED("Expanded Flat (A-B-C)", true),
    FLAT_RUNNING("Running Flat (A-B-C)", true),
    DOUBLE_ZIGZAG("Double Zigzag (W-X-Y)", true),
    TRIPLE_ZIGZAG("Triple Zigzag (W-X-Y-X-Z)", true),
    DOUBLE_THREE("Complex Double Three (W-X-Y)", true),
    TRIPLE_THREE("Complex Triple Three (W-X-Y-X-Z)", true),
    TRIANGLE_CONTRACTING("Contracting Triangle (A-B-C-D-E)", true),
    TRIANGLE_EXPANDING("Expanding Triangle (A-B-C-D-E)", true),
    UNCLASSIFIED("Unclassified Structure", true)
}

enum class WaveReversalState(val label: String) {
    NONE("No Active Wave Reversal"),
    POTENTIAL("Potential Exhaustion / Reversal"),
    CONFIRMED("Confirmed Closed-Bar Reversal"),
    INVALIDATED("Wave Reversal Invalidated")
}

data class WavePivot(
    val index: Int,
    val timestampMillis: Long,
    val price: Double,
    val isHigh: Boolean,
    val isConfirmed: Boolean,
    val confirmedAtIndex: Int,
    val atrProminence: Double
)

data class WaveLeg(
    val label: String,
    val startPivot: WavePivot,
    val endPivot: WavePivot,
    val priceChange: Double,
    val priceChangePct: Double,
    val retracementRatio: Double?,
    val extensionRatio: Double?,
    val isProvisional: Boolean
)

data class WaveFibonacciTarget(
    val label: String,
    val ratio: Double,
    val price: Double,
    val sourceWave: String,
    val isExtension: Boolean
)

data class WaveRuleCheck(
    val ruleName: String,
    val passed: Boolean,
    val isHardRule: Boolean,
    val detail: String
)

data class WaveScoreBreakdown(
    val structureValidityPts: Int,      // max 25
    val fibonacciAccuracyPts: Int,      // max 20
    val mtfAlignmentPts: Int,           // max 20
    val momentumAlignmentPts: Int,      // max 10
    val volumeBehaviorPts: Int,         // max 10
    val marketStructurePts: Int,        // max 10
    val pivotClarityPts: Int,           // max 5
    val coveragePct: Int,
    val totalScore: Int                 // 0..100 Wave Quality Score (NOT win probability)
)

data class WaveCountCandidate(
    val id: String,
    val rank: Int, // 1 = Primary, 2 = Alt 1, 3 = Alt 2
    val patternType: WavePatternType,
    val direction: WaveDirection,
    val degree: WaveDegree,
    val currentWaveLabel: String,
    val currentPhaseNote: String,
    val validityState: WaveValidityState,
    val waveScore: Int, // Wave Quality Score (0..100)
    val scoreBreakdown: WaveScoreBreakdown,
    val invalidationLevel: Double,
    val invalidationReason: String,
    val confirmationCondition: String,
    val pivots: List<WavePivot>,
    val legs: List<WaveLeg>,
    val fibRetracements: List<WaveFibonacciTarget>,
    val fibExtensions: List<WaveFibonacciTarget>,
    val ruleChecks: List<WaveRuleCheck>,
    val summary: String,
    val isAutoInvalidated: Boolean = false
) {
    val hasProvisionalTail: Boolean
        get() = pivots.any { !it.isConfirmed } || legs.any { it.isProvisional }
}

data class MtfWaveSnapshot(
    val timeframe: Timeframe,
    val degree: WaveDegree,
    val primaryDirection: WaveDirection,
    val patternType: WavePatternType,
    val currentWaveLabel: String,
    val validityState: WaveValidityState,
    val waveScore: Int,
    val invalidationLevel: Double?,
    val summary: String
)

data class MtfWaveAlignment(
    val hierarchySnapshots: Map<Timeframe, MtfWaveSnapshot>,
    val overallWaveBias: WaveDirection,
    val alignmentScore: Int, // 0..100
    val nestingSummary: String,
    val conflicts: List<String>,
    val missingTimeframes: List<Timeframe>
)

data class WaveReversalSignal(
    val state: WaveReversalState,
    val reversalDirection: WaveDirection,
    val triggerWave: String, // e.g. "Wave 5", "Ending Diagonal W5", "Wave C"
    val exhaustionPrice: Double?,
    val confirmationTriggerPrice: Double?,
    val invalidationPrice: Double?,
    val divergenceDetected: Boolean,
    val volumeClimaxOrFade: Boolean,
    val fibTargetConfluence: Boolean,
    val confluenceFactors: List<String>,
    val reason: String
)

data class ElliottWaveAiInsight(
    val preferredCountId: String?,
    val marketContextAlignment: String,
    val alternativeCountRisk: String,
    val invalidationRiskNote: String,
    val confirmationTrigger: String,
    val uncertaintyExplanation: String,
    val confidenceAdjustmentNote: String,
    val modelUsed: String,
    val generatedAtMillis: Long,
    val fromCache: Boolean,
    val isFallback: Boolean,
    val promptTokens: Int = 0,
    val outputTokens: Int = 0
)

data class ElliottWaveChartOverlay(
    val symbol: String,
    val timeframe: Timeframe,
    val counts: List<WaveCountCandidate>, // Primary (rank 1) + Alt 1 + Alt 2
    val activeCountId: String?
)

data class ElliottWaveSignalImpact(
    val confluenceAdjustment: Int, // bounded -8..+6
    val waveAlignedWithSignal: Boolean,
    val waveBlocksSignal: Boolean,
    val blockReason: String?,
    val alignedTargets: List<WaveFibonacciTarget>,
    val tighterInvalidationLevel: Double?,
    val summary: String
)

data class ElliottWaveAnalysis(
    val symbol: String,
    val timeframe: Timeframe,
    val evaluatedAtMillis: Long,
    val latestClosedCandleTimeMillis: Long,
    val strictnessMode: String = "BALANCED",
    val validityState: WaveValidityState,
    val primaryCount: WaveCountCandidate?,
    val alternativeCounts: List<WaveCountCandidate>,
    val mtfAlignment: MtfWaveAlignment,
    val reversalSignal: WaveReversalSignal,
    val overlay: ElliottWaveChartOverlay,
    val signalImpact: ElliottWaveSignalImpact,
    val aiInsight: ElliottWaveAiInsight? = null,
    val dataCoverageNote: String,
    val uncertaintyDisclaimer: String = "Wave Quality Score (0-100) measures structural & Fibonacci alignment—NOT probability of profit."
)
