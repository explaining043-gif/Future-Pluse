package com.example.analysis

import com.example.model.BotConfig
import com.example.model.NetTradePlan
import com.example.model.ObstacleCategory
import com.example.model.PriceActionSetup
import com.example.model.StructuralLevel
import com.example.model.StructuralObstacleAssessment
import com.example.model.Timeframe
import com.example.ui.components.formatPrice
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Adaptive Structural Obstacle Assessment engine replacing the binary 0.65x ATR rejection check.
 * Classifies opposing S&R levels into STRONG, MODERATE, WEAK, or NO_SIGNIFICANT_OBSTACLE using:
 * - Recency-weighted historical price reactions and broken-level invalidation
 * - Opposing rejection wick strength and trading volume at the level
 * - Higher-timeframe (1H / 4H / 1D) S&R confluence
 * - Distance from actual proposed entry price in ATR units
 * - Available runway to TP1 and cost-adjusted Net Risk-to-Reward before the obstacle
 */
object StructuralObstacleAssessor {

    private data class CandidateEvaluation(
        val level: StructuralLevel,
        val htfConfluence: List<Timeframe>,
        val gap: Double,
        val distanceAtr: Double,
        val distancePct: Double,
        val tp1SpaceRatio: Double,
        val obstacleNetRr: Double,
        val wallStrengthScore: Int,
        val threatIndex: Int,
        val category: ObstacleCategory
    )

    fun assess(
        isShort: Boolean,
        entryTimeframe: Timeframe,
        entryClosePrice: Double,
        atr14: Double,
        entryVolumeRatio: Double,
        candidatePlan: NetTradePlan?,
        entryPa: PriceActionSetup,
        tfPriceActionMap: Map<Timeframe, PriceActionSetup>,
        config: BotConfig
    ): StructuralObstacleAssessment {
        val entryPrice = candidatePlan?.entryPrice ?: entryClosePrice
        val safeAtr = atr14.coerceAtLeast(entryPrice * 0.001)
        val tp1 = candidatePlan?.takeProfit1 ?: if (!isShort) entryPrice + safeAtr * 2.25 else (entryPrice - safeAtr * 2.25).coerceAtLeast(entryPrice * 0.1)
        val tp2 = candidatePlan?.takeProfit2 ?: if (!isShort) entryPrice + safeAtr * 3.75 else (entryPrice - safeAtr * 3.75).coerceAtLeast(entryPrice * 0.05)

        val tp1Dist = abs(tp1 - entryPrice).coerceAtLeast(safeAtr * 0.5)
        val tp2Dist = abs(tp2 - entryPrice).coerceAtLeast(safeAtr * 1.0)
        val corridorMaxGap = max(safeAtr * 1.50, tp2Dist * 1.15)

        val frictionPct = candidatePlan?.let {
            it.roundTripFeeAndSlippagePct + it.estimatedFundingCostPct
        } ?: (2.0 * config.takerFeeRatePct + 2.0 * config.slippagePct + config.estimatedFundingCostPct)
        val frictionPerUnit = entryPrice * (frictionPct / 100.0)
        val netRiskPerUnit = candidatePlan?.let {
            abs(it.entryPrice - it.stopLoss) + frictionPerUnit
        } ?: (safeAtr * config.atrSlMultiplier + frictionPerUnit)
        val minNetRr = config.minNetRiskRewardRatio.coerceAtLeast(1.0)

        val entryCandidates = (if (!isShort) entryPa.resistanceLevels else entryPa.supportLevels)
            .filter { !it.isInvalidated }
            .filter { lvl ->
                val gap = if (!isShort) lvl.price - entryPrice else entryPrice - lvl.price
                gap > 0.0 && gap <= corridorMaxGap
            }

        val htfTfs = listOf(Timeframe.H1, Timeframe.H4, Timeframe.D1).filter { it != entryTimeframe }
        val htfCandidates = htfTfs.flatMap { tf ->
            val pa = tfPriceActionMap[tf] ?: return@flatMap emptyList()
            val lvls = if (!isShort) pa.resistanceLevels else pa.supportLevels
            lvls.filter { !it.isInvalidated }.filter { lvl ->
                val gap = if (!isShort) lvl.price - entryPrice else entryPrice - lvl.price
                gap > 0.0 && gap <= corridorMaxGap
            }
        }

        val matchTol = max(entryPrice * 0.005, safeAtr * 0.65)

        // Merge entry-TF levels with overlapping HTF levels, plus standalone HTF levels in corridor
        val mergedPairs = mutableListOf<Pair<StructuralLevel, List<Timeframe>>>()
        val matchedHtfIds = mutableSetOf<Int>()

        for (lvl in entryCandidates) {
            val matchedTfs = mutableListOf<Timeframe>()
            htfCandidates.forEachIndexed { idx, htfLvl ->
                if (abs(htfLvl.price - lvl.price) <= matchTol) {
                    matchedTfs += htfLvl.sourceTimeframe
                    matchedHtfIds += idx
                }
            }
            mergedPairs += lvl to matchedTfs.distinct()
        }

        htfCandidates.forEachIndexed { idx, htfLvl ->
            if (idx !in matchedHtfIds) {
                mergedPairs += htfLvl to listOf(htfLvl.sourceTimeframe)
            }
        }

        if (mergedPairs.isEmpty()) {
            return clearAssessment(
                reason = "No active opposing S&R obstacle within ${String.format(Locale.US, "%.2f", corridorMaxGap / safeAtr)}x ATR corridor (100%+ TP1 space open)"
            )
        }

        val evaluated = mergedPairs.map { (lvl, htf) ->
            scoreCandidate(
                lvl = lvl,
                htf = htf,
                isShort = isShort,
                entryPrice = entryPrice,
                safeAtr = safeAtr,
                tp1Dist = tp1Dist,
                frictionPerUnit = frictionPerUnit,
                netRiskPerUnit = netRiskPerUnit,
                minNetRr = minNetRr
            )
        }

        // Exclude distant levels beyond both 1.5x ATR and 1.05x TP1 with sufficient Net R:R
        val activeThreats = evaluated.filter { it.category != ObstacleCategory.NO_SIGNIFICANT_OBSTACLE }
        if (activeThreats.isEmpty()) {
            val farthest = evaluated.minByOrNull { it.tp1SpaceRatio }
            return clearAssessment(
                obstaclePrice = farthest?.level?.price,
                distanceAtr = farthest?.distanceAtr,
                distancePct = farthest?.distancePct,
                tp1SpacePct = farthest?.let { it.tp1SpaceRatio * 100.0 },
                obstacleNetRr = farthest?.obstacleNetRr,
                reason = if (farthest != null) {
                    "Nearest opposing level @ ${formatPrice(farthest.level.price)} sits ${String.format(Locale.US, "%.2f", farthest.distanceAtr)}x ATR (${String.format(Locale.US, "%.0f", farthest.tp1SpaceRatio * 100)}% TP1, ${String.format(Locale.US, "%.2f", farthest.obstacleNetRr)}R net)"
                } else {
                    "Full runway open to TP1 & TP2"
                }
            )
        }

        val primary = activeThreats.maxWithOrNull(
            compareBy<CandidateEvaluation>(
                { severityRank(it.category) },
                { it.threatIndex },
                { -it.tp1SpaceRatio }
            )
        )!!

        val passed: Boolean
        val reason: String
        val tp1Pct = primary.tp1SpaceRatio * 100.0
        val htfTag = if (primary.htfConfluence.isEmpty()) "Entry TF" else primary.htfConfluence.joinToString("/") { it.label }

        when (primary.category) {
            ObstacleCategory.STRONG_OBSTACLE -> {
                val requiredNetRr = max(1.15, 0.85 * minNetRr)
                passed = primary.distanceAtr >= 1.15 &&
                    primary.tp1SpaceRatio >= 0.95 &&
                    primary.obstacleNetRr >= requiredNetRr
                reason = if (passed) {
                    "STRONG OBSTACLE @ ${formatPrice(primary.level.price)} cleared (${String.format(Locale.US, "%.2f", primary.distanceAtr)}x ATR • ${String.format(Locale.US, "%.0f", tp1Pct)}% TP1 • ${String.format(Locale.US, "%.2f", primary.obstacleNetRr)}R net)"
                } else {
                    "STRONG OBSTACLE @ ${formatPrice(primary.level.price)} (S=${primary.wallStrengthScore}/100): ${String.format(Locale.US, "%.2f", primary.distanceAtr)}x ATR away • ${primary.level.reactionCount} reactions • ${String.format(Locale.US, "%.2f", primary.level.volumeRatioAtLevel)}x vol • $htfTag • ${String.format(Locale.US, "%.0f", tp1Pct)}% TP1 space • ${String.format(Locale.US, "%.2f", primary.obstacleNetRr)}R net (< ${String.format(Locale.US, "%.2f", requiredNetRr)}R / 95% TP1)"
                }
            }

            ObstacleCategory.MODERATE_OBSTACLE -> {
                passed = (primary.tp1SpaceRatio >= 0.80 || primary.distanceAtr >= 0.65) &&
                    primary.obstacleNetRr >= 1.05
                reason = if (passed) {
                    "MODERATE OBSTACLE @ ${formatPrice(primary.level.price)} passed clearance (${String.format(Locale.US, "%.2f", primary.distanceAtr)}x ATR • ${String.format(Locale.US, "%.0f", tp1Pct)}% TP1 • ${String.format(Locale.US, "%.2f", primary.obstacleNetRr)}R net >= 1.05R)"
                } else {
                    "MODERATE OBSTACLE @ ${formatPrice(primary.level.price)} (S=${primary.wallStrengthScore}/100): ${String.format(Locale.US, "%.2f", primary.distanceAtr)}x ATR away • ${primary.level.reactionCount} reactions • $htfTag • ${String.format(Locale.US, "%.0f", tp1Pct)}% TP1 space • ${String.format(Locale.US, "%.2f", primary.obstacleNetRr)}R net (< 1.05R min)"
                }
            }

            ObstacleCategory.WEAK_OBSTACLE -> {
                val microChoke = primary.distanceAtr < 0.25 &&
                    primary.tp1SpaceRatio < 0.50 &&
                    primary.obstacleNetRr < 0.80 &&
                    entryVolumeRatio < 1.15
                passed = !microChoke
                reason = if (passed) {
                    "WEAK OBSTACLE @ ${formatPrice(primary.level.price)} cleared (S=${primary.wallStrengthScore}/100 • ${String.format(Locale.US, "%.2f", primary.distanceAtr)}x ATR • ${primary.level.reactionCount} touch • ${String.format(Locale.US, "%.2f", primary.level.volumeRatioAtLevel)}x vol • ${String.format(Locale.US, "%.2f", primary.obstacleNetRr)}R net)"
                } else {
                    "Immediate WEAK OBSTACLE cap @ ${formatPrice(primary.level.price)} (${String.format(Locale.US, "%.2f", primary.distanceAtr)}x ATR < 0.25x, ${String.format(Locale.US, "%.2f", primary.obstacleNetRr)}R net < 0.80R, vol ${String.format(Locale.US, "%.2f", entryVolumeRatio)}x)"
                }
            }

            ObstacleCategory.NO_SIGNIFICANT_OBSTACLE -> {
                passed = true
                reason = "No significant S&R obstacle before TP1"
            }
        }

        return StructuralObstacleAssessment(
            category = primary.category,
            obstaclePrice = primary.level.price,
            distanceAtr = primary.distanceAtr,
            distancePct = primary.distancePct,
            wallStrengthScore = primary.wallStrengthScore,
            threatIndex = primary.threatIndex,
            reactionCount = primary.level.reactionCount,
            lastReactionAgeBars = primary.level.lastReactionAgeBars,
            rejectionStrengthPct = (primary.level.rejectionStrength * 100.0).roundToInt(),
            volumeRatioAtLevel = primary.level.volumeRatioAtLevel,
            htfConfluence = primary.htfConfluence,
            tp1SpacePct = tp1Pct,
            obstacleNetRr = primary.obstacleNetRr,
            passed = passed,
            reason = reason
        )
    }

    private fun scoreCandidate(
        lvl: StructuralLevel,
        htf: List<Timeframe>,
        isShort: Boolean,
        entryPrice: Double,
        safeAtr: Double,
        tp1Dist: Double,
        frictionPerUnit: Double,
        netRiskPerUnit: Double,
        minNetRr: Double
    ): CandidateEvaluation {
        val gap = if (!isShort) lvl.price - entryPrice else entryPrice - lvl.price
        val dAtr = (gap / safeAtr).coerceAtLeast(0.0)
        val distPct = (gap / entryPrice.coerceAtLeast(1e-9)) * 100.0
        val tp1Space = (gap / tp1Dist).coerceAtLeast(0.0)
        val obsNetRr = max(0.0, gap - frictionPerUnit) / netRiskPerUnit.coerceAtLeast(1e-9)

        val htfSum = (if (Timeframe.H1 in htf) 0.24 else 0.0) +
            (if (Timeframe.H4 in htf) 0.40 else 0.0) +
            (if (Timeframe.D1 in htf) 0.52 else 0.0)
        val hHtf = min(1.0, htfSum)

        val sReact = min(35.0, 11.0 * lvl.weightedReactions)
        val sRej = 20.0 * (lvl.rejectionStrength / 0.55).coerceIn(0.0, 1.0)
        val sVol = 20.0 * ((lvl.volumeRatioAtLevel - 0.70) / 1.00).coerceIn(0.0, 1.0)
        val sHtf = 25.0 * hHtf
        val pBreak = if (lvl.invalidationCount == 1 || lvl.lastReactionAgeBars > 75) 12.0 else 0.0

        val sWall = (sReact + sRej + sVol + sHtf - pBreak).coerceIn(0.0, 100.0)
        val phi = ((1.50 - dAtr) / 1.25).coerceIn(0.0, 1.0)
        val theta = sWall * (0.55 + 0.45 * phi)

        val sWallInt = sWall.roundToInt().coerceIn(0, 100)
        val thetaInt = theta.roundToInt().coerceIn(0, 100)

        val hasMajorHtfConfluence = (Timeframe.H4 in htf || Timeframe.D1 in htf) &&
            lvl.reactionCount >= 2 && lvl.lastReactionAgeBars <= 60

        val category = when {
            dAtr >= 1.50 && tp1Space >= 1.05 && obsNetRr >= minNetRr -> ObstacleCategory.NO_SIGNIFICANT_OBSTACLE
            sWall >= 70.0 || theta >= 68.0 || hasMajorHtfConfluence -> ObstacleCategory.STRONG_OBSTACLE
            sWall >= 40.0 || theta >= 38.0 -> ObstacleCategory.MODERATE_OBSTACLE
            else -> ObstacleCategory.WEAK_OBSTACLE
        }

        return CandidateEvaluation(
            level = lvl,
            htfConfluence = htf,
            gap = gap,
            distanceAtr = dAtr,
            distancePct = distPct,
            tp1SpaceRatio = tp1Space,
            obstacleNetRr = obsNetRr,
            wallStrengthScore = sWallInt,
            threatIndex = thetaInt,
            category = category
        )
    }

    private fun severityRank(cat: ObstacleCategory): Int = when (cat) {
        ObstacleCategory.STRONG_OBSTACLE -> 3
        ObstacleCategory.MODERATE_OBSTACLE -> 2
        ObstacleCategory.WEAK_OBSTACLE -> 1
        ObstacleCategory.NO_SIGNIFICANT_OBSTACLE -> 0
    }

    private fun clearAssessment(
        obstaclePrice: Double? = null,
        distanceAtr: Double? = null,
        distancePct: Double? = null,
        tp1SpacePct: Double? = null,
        obstacleNetRr: Double? = null,
        reason: String
    ) = StructuralObstacleAssessment(
        category = ObstacleCategory.NO_SIGNIFICANT_OBSTACLE,
        obstaclePrice = obstaclePrice,
        distanceAtr = distanceAtr,
        distancePct = distancePct,
        wallStrengthScore = 0,
        threatIndex = 0,
        reactionCount = 0,
        lastReactionAgeBars = null,
        rejectionStrengthPct = 0,
        volumeRatioAtLevel = 1.0,
        htfConfluence = emptyList(),
        tp1SpacePct = tp1SpacePct,
        obstacleNetRr = obstacleNetRr,
        passed = true,
        reason = reason
    )
}
