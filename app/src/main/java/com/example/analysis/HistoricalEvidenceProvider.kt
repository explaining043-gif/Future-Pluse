package com.example.analysis

import com.example.model.HistoricalEvidenceImpact
import com.example.model.HistoricalIntelligenceReport
import com.example.model.HistoricalReliabilityLevel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Converts a verified [HistoricalIntelligenceReport] into a bounded, explainable modifier
 * for the Adaptive Trend Intelligence engine.
 *
 * Design guarantees:
 * - Never acts as a rigid blocker or overrides Hard Safety / MTF role hierarchy.
 * - Returns zero adjustment and `available = false` when evidence is INSUFFICIENT_DATA.
 * - Bounds score adjustment strictly within [-maxScoreAdjust, +maxScoreAdjust] (default +/-6.0).
 * - Bounds confidence adjustment strictly within [-maxConfidenceAdjust, +maxConfidenceAdjust] (default +/-5).
 */
object HistoricalEvidenceProvider {

    fun evaluateImpact(
        report: HistoricalIntelligenceReport?,
        candidateIsShort: Boolean,
        maxScoreAdjust: Double = 6.0,
        maxConfidenceAdjust: Int = 5
    ): HistoricalEvidenceImpact {
        if (report == null || report.evidenceReliability == HistoricalReliabilityLevel.INSUFFICIENT_DATA) {
            return unavailableImpact("Historical evidence unavailable or insufficient — zero adjustment applied.")
        }

        val sim = report.patternSimilarity
        val out = report.outcomeValidation
        val simAvailable = !sim.insufficientData && sim.evidenceReliability != HistoricalReliabilityLevel.INSUFFICIENT_DATA && sim.sampleSize > 0
        val outAvailable = out != null && !out.insufficientData && out.totalTradesAnalyzed > 0

        if (!simAvailable && !outAvailable) {
            return unavailableImpact("Insufficient matched historical setups and trade outcomes — zero adjustment applied.")
        }

        val reliabilityWeight = when (report.evidenceReliability) {
            HistoricalReliabilityLevel.HIGH -> 1.0
            HistoricalReliabilityLevel.MEDIUM -> 0.65
            HistoricalReliabilityLevel.LOW -> 0.30
            HistoricalReliabilityLevel.INSUFFICIENT_DATA -> 0.0
        }

        val alignedContPct = if (simAvailable) {
            if (candidateIsShort) sim.bearishContinuationProbabilityPct else sim.bullishContinuationProbabilityPct
        } else 0.0
        val opposingContPct = if (simAvailable) {
            if (candidateIsShort) sim.bullishContinuationProbabilityPct else sim.bearishContinuationProbabilityPct
        } else 0.0
        val reversalPct = if (simAvailable) sim.reversalProbabilityPct else 0.0

        var rawScoreDelta = 0.0
        if (simAvailable) {
            val edgeRatio = (alignedContPct - opposingContPct) / 100.0
            rawScoreDelta += edgeRatio * 3.5
            if (alignedContPct >= 62.0 && sim.expectedRewardToRisk >= 1.2) {
                rawScoreDelta += 1.0
            } else if (reversalPct >= 55.0) {
                rawScoreDelta -= 1.25
            }
        }

        val historicalWinRatePct = if (outAvailable) out!!.winRatePct else 0.0
        if (outAvailable && out != null) {
            when {
                out.expectancyR >= 0.35 && out.winRatePct >= 55.0 -> rawScoreDelta += 2.25
                out.expectancyR >= 0.15 && out.winRatePct >= 50.0 -> rawScoreDelta += 1.0
                out.expectancyR <= -0.15 || out.winRatePct < 42.0 -> rawScoreDelta -= 2.5
                out.expectancyR < 0.0 -> rawScoreDelta -= 1.0
            }
        }

        val lifecycle = report.trendLifecycleIntelligence
        val highExhaustionRisk = lifecycle != null &&
            lifecycle.historicalSampleCount >= 4 &&
            lifecycle.exhaustionProgressionProbabilityPct >= 65.0
        if (highExhaustionRisk) {
            rawScoreDelta -= 1.0
        }

        val weightedDelta = (rawScoreDelta * reliabilityWeight).coerceIn(-maxScoreAdjust, maxScoreAdjust)
        val roundedDelta = (weightedDelta * 100.0).roundToLong() / 100.0
        val confDelta = ((roundedDelta / max(0.01, maxScoreAdjust)) * maxConfidenceAdjust)
            .roundToInt()
            .coerceIn(-maxConfidenceAdjust, maxConfidenceAdjust)

        val riskCautionFlag = (simAvailable && sim.sampleSize >= 5 && (sim.slHitRatePct >= 55.0 || reversalPct >= 55.0)) ||
            (outAvailable && out != null && (out.maxDrawdownPct >= 25.0 || out.slHitPct >= 60.0 || out.expectancyR < 0.0)) ||
            highExhaustionRisk

        val sampleSize = if (outAvailable) max(sim.sampleSize, out!!.totalTradesAnalyzed) else sim.sampleSize
        val parts = mutableListOf<String>()
        parts += "Historical [${report.evidenceReliability.name}, n=$sampleSize]"
        if (simAvailable) {
            parts += "cont=${alignedContPct.roundToInt()}%, rev=${reversalPct.roundToInt()}%"
        }
        if (outAvailable && out != null) {
            parts += "OOS/net WR=${out.winRatePct.roundToInt()}%, Exp=${"%+.2fR".format(out.expectancyR)}"
        }
        if (riskCautionFlag) {
            parts += "CAUTION: elevated reversal/drawdown risk"
        }
        parts += "adj=${"%+.2f".format(roundedDelta)} pts"

        return HistoricalEvidenceImpact(
            available = true,
            evidenceReliability = report.evidenceReliability,
            scoreAdjustment = roundedDelta,
            confidenceAdjustment = confDelta,
            riskCautionFlag = riskCautionFlag,
            continuationProbabilityPct = alignedContPct,
            reversalProbabilityPct = reversalPct,
            historicalWinRatePct = historicalWinRatePct,
            sampleSize = sampleSize,
            explanation = parts.joinToString(" • ")
        )
    }

    private fun unavailableImpact(reason: String): HistoricalEvidenceImpact {
        return HistoricalEvidenceImpact(
            available = false,
            evidenceReliability = HistoricalReliabilityLevel.INSUFFICIENT_DATA,
            scoreAdjustment = 0.0,
            confidenceAdjustment = 0,
            riskCautionFlag = false,
            continuationProbabilityPct = 0.0,
            reversalProbabilityPct = 0.0,
            historicalWinRatePct = 0.0,
            sampleSize = 0,
            explanation = reason
        )
    }
}
