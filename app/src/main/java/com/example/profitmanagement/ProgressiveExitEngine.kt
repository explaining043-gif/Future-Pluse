package com.example.profitmanagement

import com.example.model.AdaptiveRunnerAssessment
import com.example.model.AdaptiveRunnerState
import com.example.model.AdaptiveTp1Assessment
import com.example.model.AdaptiveTp1Decision
import com.example.model.BreakEvenAdvice
import com.example.model.DynamicProfitTarget
import com.example.model.ExchangePositionSnapshot
import com.example.model.GivebackAction
import com.example.model.InstrumentTradingRules
import com.example.model.PositionMarketContext
import com.example.model.ProfitGivebackAssessment
import com.example.model.ProfitMetricsBreakdown
import com.example.model.ProfitMilestoneCheckpoint
import com.example.model.ProgressiveExitAction
import com.example.model.ProgressiveExitAssessment
import com.example.model.ReversalExitAssessment
import com.example.model.ReversalExitTier
import com.example.model.StructuralProtectionAssessment
import com.example.model.TrailingStopAdvice
import com.example.model.TrendHealthSnapshot
import com.example.model.TrendLifecycleStage
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * ProgressiveExitEngine & Extended Profit Runner Coordinator.
 *
 * Implements:
 * - Non-mandatory profit checkpoints at 20%, 30%, 50%, 100%, 150%, 200%, and 300%+ ROI
 *   (NONE of them force mandatory full closure — positions only scale/protect adaptively).
 * - Immediate strong reversal handling BEFORE any profit milestone is reached.
 * - Extended Trend Mode (>= 300% ROI) holding core runner with dynamic ATR/structural trailing stops.
 * - Duplicate checkpoint suppression using `bookedCheckpointKeys`.
 * - Partial booking quantities strictly calculated from CURRENT remaining quantity and validated
 *   against exchange qtyStep / minOrderQty.
 */
object ProgressiveExitEngine {

    val ROI_CHECKPOINTS = listOf(20, 30, 50, 100, 150, 200, 300)

    fun checkpointKeyFor(roiThresholdPct: Int): String = "CHECKPOINT_${roiThresholdPct}"

    fun buildMilestoneCheckpoints(
        maxAchievedRoiPct: Double,
        currentRoiPct: Double,
        bookedCheckpointKeys: List<String>,
        extendedTrendMode: Boolean
    ): List<ProfitMilestoneCheckpoint> {
        val peakRoi = maxOf(maxAchievedRoiPct, currentRoiPct, 0.0)
        val activeThreshold = ROI_CHECKPOINTS.lastOrNull { peakRoi >= it }
        return ROI_CHECKPOINTS.map { threshold ->
            val key = checkpointKeyFor(threshold)
            val reached = peakRoi >= threshold
            val isCurrent = activeThreshold == threshold
            val isBooked = key in bookedCheckpointKeys
            val label = when (threshold) {
                20 -> "20% Early Zone"
                30 -> "30% Review"
                50 -> "50% Milestone 1"
                100 -> "100% Milestone 2"
                150 -> "150% Runner"
                200 -> "200% Adv Runner"
                else -> "300%+ Extended"
            }
            val note = when {
                isBooked -> "Partial booked • non-mandatory"
                threshold == 300 && extendedTrendMode -> "Extended Trend Mode — trailing SL protects runner"
                reached && threshold in listOf(20, 30) -> "Early profit review (BE / protect)"
                reached && threshold == 50 -> "1st checkpoint reached (hold if trend strong)"
                reached && threshold == 100 -> "2nd checkpoint reached (runner lock review)"
                reached && threshold >= 150 -> "Advanced runner tier (trail behind structure)"
                else -> "Non-mandatory checkpoint"
            }
            ProfitMilestoneCheckpoint(
                roiThresholdPct = threshold,
                tierLabel = label,
                isReached = reached,
                isCurrentTier = isCurrent,
                isBooked = isBooked,
                isMandatoryExit = false,
                actionNote = note
            )
        }
    }

    fun evaluate(
        position: ExchangePositionSnapshot,
        context: PositionMarketContext,
        metrics: ProfitMetricsBreakdown,
        giveback: ProfitGivebackAssessment,
        trendHealth: TrendHealthSnapshot,
        reversalAssessment: ReversalExitAssessment,
        structuralProtection: StructuralProtectionAssessment,
        breakEvenAdvice: BreakEvenAdvice,
        trailingStopAdvice: TrailingStopAdvice,
        adaptiveTp1: AdaptiveTp1Assessment?,
        adaptiveRunner: AdaptiveRunnerAssessment?,
        targets: List<DynamicProfitTarget>,
        bookedCheckpointKeys: List<String>,
        instrumentRules: InstrumentTradingRules? = null
    ): ProgressiveExitAssessment {
        val rules = instrumentRules ?: InstrumentTradingRules(symbol = position.symbol)
        val remainingQty = position.size.coerceAtLeast(0.0)
        val currentRoi = metrics.netRoePct
        val peakRoi = maxOf(giveback.maxAchievedRoiPct, currentRoi, 0.0)
        val extendedTrendMode = peakRoi >= 300.0 || currentRoi >= 300.0

        if (!context.isDataReliable) {
            return ProgressiveExitAssessment(
                action = ProgressiveExitAction.WAIT_FOR_RELIABLE_DATA,
                activeCheckpointRoiPct = ROI_CHECKPOINTS.lastOrNull { peakRoi >= it },
                checkpointTierLabel = tierLabelFor(peakRoi),
                extendedTrendMode = extendedTrendMode,
                reversalBeforeProfitMilestone = false,
                pullbackVsReversalLabel = "Data Unverified",
                confidencePct = 0,
                rationale = "Waiting for reliable market/candle data before issuing exit or stop adjustments (${context.dataIssueReason ?: "feed stale"}).",
                supportingSignals = listOfNotNull(context.dataIssueReason)
            )
        }

        val activeThreshold = ROI_CHECKPOINTS.lastOrNull { peakRoi >= it }
        val activeCheckpointKey = activeThreshold?.let { checkpointKeyFor(it) }
        val alreadyBookedActiveCheckpoint = activeCheckpointKey != null && activeCheckpointKey in bookedCheckpointKeys

        val atr = context.atr14.takeIf { it.isFinite() && it > 0.0 } ?: (position.avgEntryPrice * 0.01)
        val price = position.effectiveMarketPrice
        val wallDistAtr = structuralProtection.nearestOpposingLiquidityWall?.let { wall ->
            val signed = if (!position.side.isShort) wall - price else price - wall
            if (signed >= -atr * 0.15) abs(signed) / atr else Double.POSITIVE_INFINITY
        } ?: Double.POSITIVE_INFINITY

        val strongTrendIntact = trendHealth.trendStrengthScore >= 70 &&
            trendHealth.emaAlignmentAligned &&
            context.adx14 >= 24.0 &&
            reversalAssessment.tier == ReversalExitTier.NORMAL_PULLBACK &&
            giveback.recommendedAction == GivebackAction.HOLD

        val pullbackVsReversal = when {
            reversalAssessment.tier == ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED -> "Thesis Invalidated"
            reversalAssessment.tier == ReversalExitTier.REVERSAL_CONFIRMED -> "Confirmed Reversal"
            reversalAssessment.tier == ReversalExitTier.EARLY_REVERSAL_WARNING -> "Trend Exhaustion / Early Warning"
            reversalAssessment.tier == ReversalExitTier.MOMENTUM_WEAKENING -> "Momentum Weakening"
            strongTrendIntact -> "Strong Continuation"
            else -> "Normal Pullback"
        }

        val supportingSignals = buildList {
            add("Peak ROI ${formatPct(peakRoi)} • Current ${formatPct(currentRoi)} • Giveback ${formatPct(giveback.givebackRoiPct)}")
            add(trendHealth.summary)
            add("Structure Classification: $pullbackVsReversal")
            if (extendedTrendMode) {
                add("Extended Trend Mode (300%+ ROI) active — protecting runner with dynamic trailing stop")
            }
            if (wallDistAtr <= 0.8) {
                add("Near opposing liquidity/S&R obstacle (${String.format(Locale.US, "%.2f", wallDistAtr)}x ATR)")
            }
        }

        // 1. Confirmed Strong Reversal OR Thesis Invalidated (can happen BEFORE 20% or ANY profit milestone!)
        if (reversalAssessment.tier == ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED ||
            (reversalAssessment.tier == ReversalExitTier.REVERSAL_CONFIRMED && reversalAssessment.reversalRiskScore >= 70) ||
            adaptiveRunner?.runnerState == AdaptiveRunnerState.TRADE_THESIS_INVALIDATED ||
            adaptiveRunner?.runnerState == AdaptiveRunnerState.CONFIRMED_STRUCTURAL_REVERSAL ||
            giveback.recommendedAction == GivebackAction.CLOSE_REMAINING_POSITION
        ) {
            val preMilestone = peakRoi < 50.0
            return ProgressiveExitAssessment(
                action = ProgressiveExitAction.RECOMMEND_CLOSE_REMAINING_POSITION,
                activeCheckpointRoiPct = activeThreshold,
                checkpointTierLabel = tierLabelFor(peakRoi),
                extendedTrendMode = extendedTrendMode,
                reversalBeforeProfitMilestone = preMilestone,
                recommendedPartialPct = 100.0,
                recommendedPartialQty = remainingQty,
                remainingQtyAfterPartial = 0.0,
                proposedStopLoss = null,
                checkpointKey = null,
                duplicateCheckpointBlocked = false,
                pullbackVsReversalLabel = pullbackVsReversal,
                confidencePct = maxOf(74, reversalAssessment.reversalRiskScore).coerceIn(70, 96),
                rationale = if (preMilestone) {
                    "Confirmed reversal or structural invalidation detected before profit milestones — recommend confirming full exit to protect capital."
                } else {
                    "Confirmed opposing reversal (${reversalAssessment.summary}) — recommend confirming close of remaining runner."
                },
                supportingSignals = (supportingSignals + reversalAssessment.signalsDetected).distinct()
            )
        }

        // 2. Determine whether partial exit is justified (adaptive TP1, giveback partial, runner warning, or milestone weakness)
        val wantsMilestonePartial = activeThreshold != null && !alreadyBookedActiveCheckpoint && when {
            activeThreshold in 20..30 ->
                (reversalAssessment.tier.severityRank >= ReversalExitTier.MOMENTUM_WEAKENING.severityRank || wallDistAtr <= 0.55) &&
                    !strongTrendIntact &&
                    currentRoi >= 18.0
            activeThreshold == 50 ->
                (!strongTrendIntact && (reversalAssessment.tier.severityRank >= ReversalExitTier.MOMENTUM_WEAKENING.severityRank ||
                    wallDistAtr <= 0.65 ||
                    giveback.recommendedAction == GivebackAction.PARTIAL_BOOKING))
            activeThreshold == 100 ->
                (!strongTrendIntact && (reversalAssessment.tier.severityRank >= ReversalExitTier.MOMENTUM_WEAKENING.severityRank ||
                    wallDistAtr <= 0.70 ||
                    giveback.recommendedAction == GivebackAction.PARTIAL_BOOKING ||
                    context.trendLifecycleStage == TrendLifecycleStage.MATURE_TREND))
            activeThreshold in 150..200 ->
                (!strongTrendIntact && (reversalAssessment.tier.severityRank >= ReversalExitTier.MOMENTUM_WEAKENING.severityRank ||
                    giveback.recommendedAction == GivebackAction.PARTIAL_BOOKING ||
                    context.trendLifecycleStage == TrendLifecycleStage.TREND_EXHAUSTION ||
                    context.trendLifecycleStage == TrendLifecycleStage.EXHAUSTED_TREND))
            else -> // 300%+ ExtendedTrendMode scales partials only on genuine exhaustion / early warning
                reversalAssessment.tier.severityRank >= ReversalExitTier.EARLY_REVERSAL_WARNING.severityRank ||
                    giveback.recommendedAction == GivebackAction.PARTIAL_BOOKING
        }

        val adaptiveTp1WantsPartial = adaptiveTp1 != null &&
            !adaptiveTp1.tp1Completed &&
            adaptiveTp1.decision == AdaptiveTp1Decision.TAKE_PARTIAL_TP1
        val tp1KeyAlreadyBooked = "TP1_ADAPTIVE" in bookedCheckpointKeys

        val rawCandidatePct: Double? = when {
            giveback.recommendedAction == GivebackAction.PARTIAL_BOOKING && !alreadyBookedActiveCheckpoint ->
                giveback.suggestedPartialPct ?: 30.0
            adaptiveRunner?.isActive == true && adaptiveRunner.recommendedPartialClosePct != null && !alreadyBookedActiveCheckpoint ->
                adaptiveRunner.recommendedPartialClosePct
            adaptiveTp1WantsPartial && !tp1KeyAlreadyBooked ->
                adaptiveTp1?.recommendedClosePct
            wantsMilestonePartial -> computeCheckpointPartialPct(
                checkpointRoi = activeThreshold ?: 50,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                wallDistAtr = wallDistAtr
            )
            else -> null
        }

        val resolvedCheckpointKey = when {
            adaptiveTp1WantsPartial && !tp1KeyAlreadyBooked -> "TP1_ADAPTIVE"
            activeCheckpointKey != null && rawCandidatePct != null -> activeCheckpointKey
            else -> null
        }

        if (rawCandidatePct != null && remainingQty > 0.0) {
            val validated = ExchangePrecisionHelper.validatePartialOrderQty(remainingQty, rawCandidatePct, rules)
            if (!validated.tooSmallForPartialClose && validated.adjustedQty > 0.0) {
                val conf = ((trendHealth.trendStrengthScore * 0.35) + (reversalAssessment.reversalRiskScore * 0.40) + 32)
                    .roundToInt().coerceIn(58, 93)
                return ProgressiveExitAssessment(
                    action = ProgressiveExitAction.RECOMMEND_PARTIAL_EXIT,
                    activeCheckpointRoiPct = activeThreshold,
                    checkpointTierLabel = tierLabelFor(peakRoi),
                    extendedTrendMode = extendedTrendMode,
                    reversalBeforeProfitMilestone = false,
                    recommendedPartialPct = rawCandidatePct,
                    recommendedPartialQty = validated.adjustedQty,
                    remainingQtyAfterPartial = validated.remainingQty,
                    proposedStopLoss = trailingStopAdvice.newSuggestedSl?.takeIf { trailingStopAdvice.shouldTightenExchangeSl },
                    checkpointKey = resolvedCheckpointKey,
                    duplicateCheckpointBlocked = false,
                    pullbackVsReversalLabel = pullbackVsReversal,
                    confidencePct = conf,
                    rationale = "${tierLabelFor(peakRoi)}: recommend booking ${rawCandidatePct.toInt()}% of remaining qty (${ExchangePrecisionHelper.formatByStep(validated.adjustedQty, rules.qtyStep)} ${position.symbol}) and trailing remaining ${ExchangePrecisionHelper.formatByStep(validated.remainingQty, rules.qtyStep)} runner.",
                    supportingSignals = supportingSignals
                )
            }
        }

        val dupBlocked = activeCheckpointKey != null && alreadyBookedActiveCheckpoint &&
            (giveback.recommendedAction == GivebackAction.PARTIAL_BOOKING || reversalAssessment.tier.severityRank >= ReversalExitTier.MOMENTUM_WEAKENING.severityRank)

        // 3. Fee-Aware Break-Even Recommendation
        if (breakEvenAdvice.isTriggered || giveback.recommendedAction == GivebackAction.MOVE_TO_BREAK_EVEN) {
            return ProgressiveExitAssessment(
                action = ProgressiveExitAction.RECOMMEND_BREAK_EVEN,
                activeCheckpointRoiPct = activeThreshold,
                checkpointTierLabel = tierLabelFor(peakRoi),
                extendedTrendMode = extendedTrendMode,
                reversalBeforeProfitMilestone = false,
                proposedStopLoss = breakEvenAdvice.proposedSlPrice,
                checkpointKey = null,
                duplicateCheckpointBlocked = dupBlocked,
                pullbackVsReversalLabel = pullbackVsReversal,
                confidencePct = 82,
                rationale = breakEvenAdvice.rationale,
                supportingSignals = supportingSignals
            )
        }

        // 4. Monotonic Trailing Stop Adjustment (especially in 100% / 150% / 200% / 300%+ tiers or giveback tightening)
        if (trailingStopAdvice.shouldTightenExchangeSl &&
            trailingStopAdvice.newSuggestedSl != null &&
            (metrics.currentRMultiple >= 1.2 || extendedTrendMode || giveback.recommendedAction == GivebackAction.TIGHTEN_TRAILING_STOP)
        ) {
            return ProgressiveExitAssessment(
                action = ProgressiveExitAction.RECOMMEND_TRAILING_ADJUSTMENT,
                activeCheckpointRoiPct = activeThreshold,
                checkpointTierLabel = tierLabelFor(peakRoi),
                extendedTrendMode = extendedTrendMode,
                reversalBeforeProfitMilestone = false,
                proposedStopLoss = trailingStopAdvice.newSuggestedSl,
                checkpointKey = null,
                duplicateCheckpointBlocked = dupBlocked,
                pullbackVsReversalLabel = pullbackVsReversal,
                confidencePct = 80,
                rationale = if (extendedTrendMode) {
                    "Extended Trend Mode (${formatPct(currentRoi)} ROI): tighten monotonic trailing SL dynamically rather than imposing an ROI exit cap."
                } else {
                    trailingStopAdvice.rationale
                },
                supportingSignals = supportingSignals
            )
        }

        // 5. Missing SL / Giveback Protection Warning
        if (giveback.recommendedAction == GivebackAction.PROTECT_PROFIT ||
            (metrics.currentRMultiple >= 1.0 && position.exchangeStopLoss == null)
        ) {
            return ProgressiveExitAssessment(
                action = ProgressiveExitAction.RECOMMEND_PROFIT_PROTECTION,
                activeCheckpointRoiPct = activeThreshold,
                checkpointTierLabel = tierLabelFor(peakRoi),
                extendedTrendMode = extendedTrendMode,
                reversalBeforeProfitMilestone = false,
                proposedStopLoss = trailingStopAdvice.newSuggestedSl ?: breakEvenAdvice.proposedSlPrice,
                checkpointKey = null,
                duplicateCheckpointBlocked = dupBlocked,
                pullbackVsReversalLabel = pullbackVsReversal,
                confidencePct = 78,
                rationale = giveback.rationale,
                supportingSignals = supportingSignals
            )
        }

        // 6. Default: Hold Remaining Position (Profit Runner active or trend intact)
        val holdHeadline = when {
            extendedTrendMode ->
                "Extended Trend Mode (${formatPct(currentRoi)} ROI): strong structure remains aligned — hold runner and trail SL behind swings."
            activeThreshold != null && activeThreshold >= 50 && strongTrendIntact ->
                "${tierLabelFor(peakRoi)}: trend continuation intact (Health ${trendHealth.trendStrengthScore}/100, ADX ${String.format(Locale.US, "%.1f", context.adx14)}) — hold full runner past non-mandatory checkpoint."
            else ->
                "Normal market pullback / trend intact; continue holding remaining exposure while monitoring next checkpoint."
        }

        return ProgressiveExitAssessment(
            action = ProgressiveExitAction.HOLD_REMAINING_POSITION,
            activeCheckpointRoiPct = activeThreshold,
            checkpointTierLabel = tierLabelFor(peakRoi),
            extendedTrendMode = extendedTrendMode,
            reversalBeforeProfitMilestone = false,
            checkpointKey = null,
            duplicateCheckpointBlocked = dupBlocked,
            pullbackVsReversalLabel = pullbackVsReversal,
            confidencePct = trendHealth.trendStrengthScore.coerceIn(55, 94),
            rationale = holdHeadline,
            supportingSignals = supportingSignals
        )
    }

    fun tierLabelFor(roiPct: Double): String = when {
        roiPct >= 300.0 -> "Extended Trend Mode (300%+ ROI)"
        roiPct >= 200.0 -> "Advanced Profit Runner (200%+ ROI)"
        roiPct >= 150.0 -> "Advanced Profit Runner (150%+ ROI)"
        roiPct >= 100.0 -> "Milestone 2 (100%+ ROI)"
        roiPct >= 50.0 -> "Milestone 1 (50%+ ROI)"
        roiPct >= 30.0 -> "Protection Review (30%+ ROI)"
        roiPct >= 20.0 -> "Early Profit Zone (20%+ ROI)"
        roiPct > 0.0 -> "Early Profit (<20% ROI)"
        else -> "Pre-Profit Zone"
    }

    private fun computeCheckpointPartialPct(
        checkpointRoi: Int,
        trendHealth: TrendHealthSnapshot,
        reversalAssessment: ReversalExitAssessment,
        wallDistAtr: Double
    ): Double {
        var pct = when {
            checkpointRoi <= 30 -> 25.0
            checkpointRoi <= 50 -> 30.0
            checkpointRoi <= 100 -> 35.0
            checkpointRoi <= 200 -> 30.0
            else -> 25.0
        }
        if (reversalAssessment.tier.severityRank >= ReversalExitTier.EARLY_REVERSAL_WARNING.severityRank) pct += 15.0
        if (wallDistAtr <= 0.65) pct += 10.0
        if (trendHealth.trendStrengthScore >= 72) pct -= 5.0
        val rounded = ((pct / 5.0).roundToInt() * 5.0)
        return rounded.coerceIn(20.0, 60.0)
    }

    private fun formatPct(v: Double): String = "${String.format(Locale.US, "%.1f", v)}%"
}
