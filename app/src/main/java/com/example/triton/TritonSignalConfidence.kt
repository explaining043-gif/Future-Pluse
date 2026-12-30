package com.example.triton

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Classic TRITON confidence scorer — mirrors exact formula from classic `TechnicalAnalyzer`:
 * 28 + (agreementRatio * 34) + (strengthFactor * 22) + volumeBonus - conflictPenalty.
 * Strictly distinct from raw technical score and never reports unverified win rates.
 */
object TritonSignalConfidence {

    fun compute(
        direction: TritonDirection,
        technicalScore: Int,
        bullishEvidenceCount: Int,
        bearishEvidenceCount: Int,
        volumeRatio: Double,
        divergence: TritonRsiDivergence
    ): Int {
        if (direction == TritonDirection.NEUTRAL) {
            return (15 + (abs(technicalScore) * 0.6).roundToInt()).coerceIn(10, 42)
        }
        val isShort = direction.isShort
        val total = (bullishEvidenceCount + bearishEvidenceCount).coerceAtLeast(1)
        val aligned = if (isShort) bearishEvidenceCount else bullishEvidenceCount
        val opposing = if (isShort) bullishEvidenceCount else bearishEvidenceCount

        val agreementRatio = aligned.toDouble() / total.toDouble()
        val strengthFactor = (abs(technicalScore) / 100.0).coerceIn(0.0, 1.0)
        val volumeBonus = when {
            volumeRatio >= 1.5 -> 6.0
            volumeRatio >= 1.15 -> 3.0
            volumeRatio < 0.7 -> -5.0
            else -> 0.0
        }
        val divConflict = (!isShort && divergence == TritonRsiDivergence.BEARISH) ||
            (isShort && divergence == TritonRsiDivergence.BULLISH)
        val conflictPenalty = (opposing * 5.0) + (if (divConflict) 12.0 else 0.0)
        val raw = 28.0 + (agreementRatio * 34.0) + (strengthFactor * 22.0) + volumeBonus - conflictPenalty
        return raw.roundToInt().coerceIn(12, 86)
    }
}
