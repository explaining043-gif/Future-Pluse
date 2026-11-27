package com.example.model

enum class SmartEntryTimingState(val label: String, val shortLabel: String) {
    ENTER_NOW("ENTER NOW", "ENTER NOW"),
    WAIT_PULLBACK("WAIT FOR PULLBACK", "WAIT PULLBACK"),
    WAIT_CONFIRMATION("WAIT FOR CONFIRMATION", "WAIT CONFIRM"),
    NO_TRADE("NO TRADE / WAIT", "NO TRADE")
}

data class ScoreFactorBreakdown(
    val factorName: String,
    val score: Int,
    val maxScore: Int,
    val weightPct: Double,
    val positiveFactors: List<String>,
    val negativeFactors: List<String>,
    val missingOrUnavailable: List<String>,
    val summary: String
)

data class ScoreCategoryBreakdown(
    val categoryName: String,
    val score: Int,
    val maxScore: Int,
    val factors: List<ScoreFactorBreakdown>,
    val explanation: String
)

data class SmartEntryTimingAnalysis(
    val timeframe: Timeframe,
    val timingState: SmartEntryTimingState,
    val entryQualityScore: Int, // 0..100
    val qualityRatingLabel: String, // 90-100: Excellent, 80-89: Strong, 70-79: Moderate, 50-69: Weak, 0-49: Poor
    val trendScore: Int,
    val marketStructureScore: Int,
    val confluenceScore: Int,
    val riskRewardScore: Int,
    val reversalRiskScorePlaceholder: Int = 0, // Reserved / integrated with Step 4
    val suggestedEntryZoneLower: Double?,
    val suggestedEntryZoneUpper: Double?,
    val confirmationCondition: String?,
    val invalidationPrice: Double?,
    val invalidationReason: String?,
    val setupExpiryMillis: Long?,
    val categoryBreakdowns: List<ScoreCategoryBreakdown>,
    val positiveFactors: List<String>,
    val negativeFactors: List<String>,
    val missingFactors: List<String>,
    val summary: String,
    val isOverextended: Boolean = false,
    val isBreakoutAtZone: Boolean = false,
    val distanceFromEma21Atr: Double? = null,
    val atrPct: Double? = null,
    val spreadPct: Double? = null,
    val roundTripFrictionPct: Double? = null,
    val activeTrapWarning: String? = null
)
