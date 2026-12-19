package com.example.profitmanagement

import com.example.model.AdaptiveRunnerAssessment
import com.example.model.AdaptiveRunnerState
import com.example.model.AdaptiveTp1Assessment
import com.example.model.AdaptiveTp1Decision
import com.example.model.BreakEvenAdvice
import com.example.model.BreakEvenTier
import kotlin.math.roundToInt
import com.example.model.ChartAnalysis
import com.example.model.DynamicProfitTarget
import com.example.model.ExchangePositionSnapshot
import com.example.model.IntelligentExitDecision
import com.example.model.PartialProfitAllocationPlan
import com.example.model.PositionMarketContext
import com.example.model.ProfitExitAction
import com.example.model.ProfitLifecycleState
import com.example.model.ProfitMetricsBreakdown
import com.example.model.ProfitPositionSide
import com.example.model.ReversalExitAssessment
import com.example.model.ReversalExitTier
import com.example.model.StructuralProtectionAssessment
import com.example.model.TargetExecutionStatus
import com.example.model.Timeframe
import com.example.model.TimeframeRoleCondition
import com.example.model.TrailingStopAdvice
import com.example.model.TrendHealthSnapshot
import java.util.Locale
import kotlin.math.abs

/**
 * Component B: TradeLifecycleTracker
 * Component K: IntelligentExitDecisionEngine
 * + PositionMarketContextFactory (read-only adapter from ChartAnalysis)
 */
object TradeLifecycleTracker {

    fun determineLifecycleState(
        previousState: ProfitLifecycleState?,
        position: ExchangePositionSnapshot,
        context: PositionMarketContext,
        metrics: ProfitMetricsBreakdown,
        targets: List<DynamicProfitTarget>,
        breakEvenAdvice: BreakEvenAdvice,
        trailingStopAdvice: TrailingStopAdvice,
        reversalAssessment: ReversalExitAssessment,
        exitDecision: IntelligentExitDecision,
        qtyReducedConfirmedThisCycle: Boolean,
        isExchangeConnected: Boolean,
        tp1Completed: Boolean = false,
        adaptiveTp1Assessment: AdaptiveTp1Assessment? = null,
        adaptiveRunnerAssessment: AdaptiveRunnerAssessment? = null
    ): ProfitLifecycleState {
        if (previousState == ProfitLifecycleState.POSITION_CLOSED) {
            return ProfitLifecycleState.POSITION_CLOSED
        }
        if (!isExchangeConnected || !context.isDataReliable) {
            return ProfitLifecycleState.DATA_UNAVAILABLE
        }
        if (position.size <= 0.0) {
            return ProfitLifecycleState.POSITION_CLOSED
        }
        if (previousState == null) {
            return ProfitLifecycleState.POSITION_DETECTED
        }

        val sl = position.exchangeStopLoss?.takeIf { it > 0.0 }
        val price = position.effectiveMarketPrice
        val slNear = if (sl != null && price > 0.0) {
            val slDistPct = if (!position.side.isShort) (price - sl) / price * 100.0 else (sl - price) / price * 100.0
            slDistPct in 0.0..0.45
        } else false

        if (slNear || exitDecision.primaryAction == ProfitExitAction.EXIT_RECOMMENDED) {
            return if (slNear && metrics.estimatedNetUnrealizedPnlUsd <= 0.0) {
                ProfitLifecycleState.STOP_LOSS_APPROACHING
            } else {
                ProfitLifecycleState.EXIT_RECOMMENDED
            }
        }

        if (reversalAssessment.tier == ReversalExitTier.EARLY_REVERSAL_WARNING ||
            reversalAssessment.tier == ReversalExitTier.REVERSAL_CONFIRMED ||
            exitDecision.primaryAction == ProfitExitAction.REVERSAL_WARNING
        ) {
            return ProfitLifecycleState.REVERSAL_WARNING
        }

        if (qtyReducedConfirmedThisCycle) {
            return if (tp1Completed && adaptiveRunnerAssessment?.isActive == true) {
                ProfitLifecycleState.TP1_EXECUTED
            } else {
                ProfitLifecycleState.POSITION_PARTIALLY_CLOSED
            }
        }

        val tp3 = targets.getOrNull(2)
        val tp2 = targets.getOrNull(1)
        val tp1 = targets.getOrNull(0)

        if (!tp1Completed && adaptiveTp1Assessment?.decision == AdaptiveTp1Decision.TAKE_PARTIAL_TP1) {
            return ProfitLifecycleState.TP1_RECOMMENDED
        }

        when {
            tp3?.status == TargetExecutionStatus.REACHED_UNCONFIRMED -> return ProfitLifecycleState.TP3_REACHED
            tp3?.status == TargetExecutionStatus.APPROACHING -> return ProfitLifecycleState.TP3_APPROACHING
            tp2?.status == TargetExecutionStatus.REACHED_UNCONFIRMED -> return ProfitLifecycleState.TP2_REACHED
            tp2?.status == TargetExecutionStatus.APPROACHING -> return ProfitLifecycleState.TP2_APPROACHING
            !tp1Completed && tp1?.status == TargetExecutionStatus.REACHED_UNCONFIRMED -> return ProfitLifecycleState.TP1_REACHED
            !tp1Completed && tp1?.status == TargetExecutionStatus.APPROACHING -> return ProfitLifecycleState.TP1_APPROACHING
        }

        if (trailingStopAdvice.shouldTightenExchangeSl && trailingStopAdvice.newSuggestedSl != null) {
            return if (breakEvenAdvice.isTriggered &&
                trailingStopAdvice.newSuggestedSl == breakEvenAdvice.proposedSlPrice
            ) {
                ProfitLifecycleState.BREAK_EVEN_RECOMMENDED
            } else {
                ProfitLifecycleState.TRAILING_UPDATE_RECOMMENDED
            }
        }

        if (tp1Completed && adaptiveRunnerAssessment?.isActive == true) {
            return ProfitLifecycleState.RUNNER_ACTIVE
        }

        if (breakEvenAdvice.isAlreadyProtectedAtBreakEven || trailingStopAdvice.newSuggestedSl != null) {
            return ProfitLifecycleState.PROFIT_PROTECTION
        }

        if (metrics.currentRMultiple >= 0.6 || (tp1 != null && tp1.progressRatio >= 0.65)) {
            return ProfitLifecycleState.PROFIT_ZONE_APPROACHING
        }

        return if (previousState == ProfitLifecycleState.POSITION_DETECTED) {
            ProfitLifecycleState.TRADE_INITIALIZED
        } else {
            ProfitLifecycleState.ACTIVE_MONITORING
        }
    }
}

object IntelligentExitDecisionEngine {

    fun decide(
        position: ExchangePositionSnapshot,
        context: PositionMarketContext,
        metrics: ProfitMetricsBreakdown,
        targets: List<DynamicProfitTarget>,
        partialPlan: PartialProfitAllocationPlan,
        breakEvenAdvice: BreakEvenAdvice,
        trailingStopAdvice: TrailingStopAdvice,
        structuralProtection: StructuralProtectionAssessment,
        trendHealth: TrendHealthSnapshot,
        reversalAssessment: ReversalExitAssessment,
        adaptiveTp1Assessment: AdaptiveTp1Assessment? = null,
        adaptiveRunnerAssessment: AdaptiveRunnerAssessment? = null,
        givebackAssessment: com.example.model.ProfitGivebackAssessment? = null,
        progressiveExitAssessment: com.example.model.ProgressiveExitAssessment? = null
    ): IntelligentExitDecision {
        val venueTargetLabel = if (position.originKind.isManualLocal) "position" else "Bybit"
        if (!context.isDataReliable) {
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE,
                confidencePct = 0,
                headline = "Wait for Reliable Data",
                explanation = "Live candle or multi-timeframe market data is unavailable or stale (${context.dataIssueReason ?: "feed issue"}). Waiting for verified market data before advising changes.",
                evidenceBullets = listOfNotNull(
                    context.dataIssueReason,
                    "Confirmation-only protection active: existing $venueTargetLabel position and SL/TP remain untouched."
                ),
                nextTriggerCondition = "Resume guidance automatically once fresh closed candle data arrives.",
                isReliableData = false,
                staleReason = context.dataIssueReason ?: "Market data unavailable"
            )
        }

        val price = position.effectiveMarketPrice
        val tp1 = targets.getOrNull(0)
        val tp2 = targets.getOrNull(1)
        val tp3 = targets.getOrNull(2)

        val sl = position.exchangeStopLoss?.takeIf { it > 0.0 }
        val slDistPct = if (sl != null && price > 0.0) {
            if (!position.side.isShort) (price - sl) / price * 100.0 else (sl - price) / price * 100.0
        } else null

        val evidence = mutableListOf<String>()
        val reversalStatusLabel = when (reversalAssessment.tier) {
            ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED,
            ReversalExitTier.REVERSAL_CONFIRMED -> "Confirmed"
            else -> "Unconfirmed (${reversalAssessment.tier.label})"
        }
        evidence += "Net Unrealized: ${formatSignedUsd(metrics.estimatedNetUnrealizedPnlUsd)} (${String.format(Locale.US, "%+.2f", metrics.currentRMultiple)}R • ${String.format(Locale.US, "%+.1f", metrics.netRoePct)}% ROI)"
        givebackAssessment?.let { gb ->
            if (gb.maxAchievedRoiPct > 0.0) {
                evidence += "Peak ROI ${String.format(Locale.US, "%.1f", gb.maxAchievedRoiPct)}% • Giveback ${String.format(Locale.US, "%.1f", gb.givebackRoiPct)}% (${String.format(Locale.US, "%.0f", gb.givebackRatioPct)}% of peak)"
            }
        }
        evidence += trendHealth.summary
        evidence += "Reversal Risk ${reversalAssessment.reversalRiskScore}/100 • Status: $reversalStatusLabel"
        trailingStopAdvice.slRiskWarning?.let { evidence += it }

        // 1. Thesis Invalidated or Strong Confirmed Reversal (including before profit milestones) -> EXIT_RECOMMENDED
        if (reversalAssessment.tier == ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED ||
            (reversalAssessment.tier == ReversalExitTier.REVERSAL_CONFIRMED && reversalAssessment.reversalRiskScore >= 78) ||
            adaptiveRunnerAssessment?.runnerState == AdaptiveRunnerState.TRADE_THESIS_INVALIDATED ||
            adaptiveRunnerAssessment?.runnerState == AdaptiveRunnerState.CONFIRMED_STRUCTURAL_REVERSAL ||
            progressiveExitAssessment?.action == com.example.model.ProgressiveExitAction.RECOMMEND_CLOSE_REMAINING_POSITION
        ) {
            val conf = computeDecisionConfidence(
                action = ProfitExitAction.EXIT_RECOMMENDED,
                position = position,
                context = context,
                metrics = metrics,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingStopAdvice,
                structuralProtection = structuralProtection,
                slDistPct = slDistPct
            )
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.EXIT_RECOMMENDED,
                confidencePct = conf,
                headline = if (progressiveExitAssessment?.reversalBeforeProfitMilestone == true) {
                    "Close Recommended — Pre-Milestone Reversal"
                } else {
                    "Close Remaining Position — Thesis Broken"
                },
                explanation = "Opposing market structure and reversal confirmation indicate the original ${position.side.label} setup is no longer supported. Confirm exit to close your $venueTargetLabel position.",
                evidenceBullets = (reversalAssessment.signalsDetected + evidence).distinct().take(5),
                nextTriggerCondition = "Only hold if price immediately reclaims ${structuralProtection.structuralInvalidationPrice?.let { formatNum(it) } ?: "structure"} with volume.",
                isReliableData = true
            )
        }

        // 2. Confirmed Reversal at moderate confidence -> CONSIDER_EXIT
        if (reversalAssessment.tier == ReversalExitTier.REVERSAL_CONFIRMED) {
            val conf = computeDecisionConfidence(
                action = ProfitExitAction.CONSIDER_EXIT,
                position = position,
                context = context,
                metrics = metrics,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingStopAdvice,
                structuralProtection = structuralProtection,
                slDistPct = slDistPct
            )
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.CONSIDER_EXIT,
                confidencePct = conf,
                headline = "Consider Closing Position",
                explanation = "Multiple reversal signals developed against your ${position.side.label} trade. Confirm exit or scale-out to protect accumulated net profit.",
                evidenceBullets = (reversalAssessment.signalsDetected + evidence).distinct().take(5),
                nextTriggerCondition = "If holding a partial runner, tighten stop strictly to ${trailingStopAdvice.effectiveStopFloor?.let { formatNum(it) } ?: "recent swing"}.",
                isReliableData = true
            )
        }

        // 3. Progressive Exit / Giveback / Adaptive TP1 partial booking
        if (progressiveExitAssessment?.action == com.example.model.ProgressiveExitAction.RECOMMEND_PARTIAL_EXIT &&
            !progressiveExitAssessment.duplicateCheckpointBlocked
        ) {
            val conf = computeDecisionConfidence(
                action = ProfitExitAction.BOOK_PARTIAL_PROFIT,
                position = position,
                context = context,
                metrics = metrics,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingStopAdvice,
                structuralProtection = structuralProtection,
                target = tp1,
                slDistPct = slDistPct
            )
            val pctLabel = progressiveExitAssessment.recommendedPartialPct?.toInt() ?: 30
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.BOOK_PARTIAL_PROFIT,
                confidencePct = conf,
                headline = "Partial Profit Booking ($pctLabel%)",
                explanation = progressiveExitAssessment.rationale,
                evidenceBullets = (progressiveExitAssessment.supportingSignals + evidence).distinct().take(5),
                nextTriggerCondition = "Awaiting manual confirmation to book partial profit and keep remaining runner active.",
                isReliableData = true
            )
        }

        if (adaptiveTp1Assessment != null &&
            !adaptiveTp1Assessment.tp1Completed &&
            adaptiveTp1Assessment.decision == AdaptiveTp1Decision.TAKE_PARTIAL_TP1
        ) {
            val conf = computeDecisionConfidence(
                action = ProfitExitAction.BOOK_PARTIAL_PROFIT,
                position = position,
                context = context,
                metrics = metrics,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingStopAdvice,
                structuralProtection = structuralProtection,
                target = tp1,
                slDistPct = slDistPct
            )
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.BOOK_PARTIAL_PROFIT,
                confidencePct = conf,
                headline = "Adaptive TP1 Ready (${adaptiveTp1Assessment.recommendedClosePct.toInt()}%)",
                explanation = adaptiveTp1Assessment.rationale,
                evidenceBullets = (adaptiveTp1Assessment.supportingSignals + evidence).distinct().take(5),
                nextTriggerCondition = "Awaiting user confirmation to book partial profit and activate Profit Runner.",
                isReliableData = true
            )
        }

        // 4. Adaptive Profit Runner partial scale-out or Reached TP2/TP3 unconfirmed
        if (adaptiveRunnerAssessment?.isActive == true && adaptiveRunnerAssessment.recommendedPartialClosePct != null) {
            val runnerAction = if (adaptiveRunnerAssessment.runnerState == AdaptiveRunnerState.REVERSAL_WARNING) {
                ProfitExitAction.REVERSAL_WARNING
            } else {
                ProfitExitAction.BOOK_PARTIAL_PROFIT
            }
            val conf = computeDecisionConfidence(
                action = runnerAction,
                position = position,
                context = context,
                metrics = metrics,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingStopAdvice,
                structuralProtection = structuralProtection,
                slDistPct = slDistPct
            )
            return IntelligentExitDecision(
                primaryAction = runnerAction,
                confidencePct = conf,
                headline = adaptiveRunnerAssessment.uiStatusHeadline,
                explanation = adaptiveRunnerAssessment.rationale,
                evidenceBullets = (adaptiveRunnerAssessment.riskSignals + evidence).distinct().take(5),
                nextTriggerCondition = "Confirm runner partial protection or update trailing SL.",
                isReliableData = true
            )
        }

        val reachedTarget = listOfNotNull(tp3, tp2, tp1).firstOrNull {
            it.status == TargetExecutionStatus.REACHED_UNCONFIRMED &&
                !(it.tpIndex == 1 && (adaptiveTp1Assessment?.tp1Completed == true || adaptiveTp1Assessment?.shouldHoldInsteadOfTp1 == true))
        }
        if (reachedTarget != null) {
            val conf = computeDecisionConfidence(
                action = ProfitExitAction.BOOK_PARTIAL_PROFIT,
                position = position,
                context = context,
                metrics = metrics,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingStopAdvice,
                structuralProtection = structuralProtection,
                target = reachedTarget,
                slDistPct = slDistPct
            )
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.BOOK_PARTIAL_PROFIT,
                confidencePct = conf,
                headline = "Book Partial Profit at TP${reachedTarget.tpIndex}",
                explanation = "Price reached TP${reachedTarget.tpIndex} (${formatNum(reachedTarget.targetPrice)}). Review booking ~${reachedTarget.suggestedBookPct.toInt()}% via manual confirmation.",
                evidenceBullets = (listOf(
                    "TP${reachedTarget.tpIndex} Rationale: ${reachedTarget.rationale} (Net ${String.format(Locale.US, "%.2f", reachedTarget.netRiskReward)}R)",
                    partialPlan.note
                ) + evidence).distinct().take(5),
                nextTriggerCondition = "After confirmation, trail SL protection around ${trailingStopAdvice.newSuggestedSl?.let { formatNum(it) } ?: formatNum(breakEvenAdvice.netBreakEvenPrice)}.",
                isReliableData = true
            )
        }

        // 5. Early Reversal Warning -> REVERSAL_WARNING
        if (reversalAssessment.tier == ReversalExitTier.EARLY_REVERSAL_WARNING) {
            val conf = computeDecisionConfidence(
                action = ProfitExitAction.REVERSAL_WARNING,
                position = position,
                context = context,
                metrics = metrics,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingStopAdvice,
                structuralProtection = structuralProtection,
                slDistPct = slDistPct
            )
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.REVERSAL_WARNING,
                confidencePct = conf,
                headline = "Early Reversal Warning (Unconfirmed)",
                explanation = "Early exhaustion or opposing pressure appeared against ${position.side.label}, without a confirmed structural break yet. Review tightening SL or scaling out via confirmation.",
                evidenceBullets = (reversalAssessment.signalsDetected + evidence).distinct().take(5),
                nextTriggerCondition = "Watch ${structuralProtection.structuralInvalidationPrice?.let { formatNum(it) } ?: "support/resistance"}; exit if confirmed structural shift occurs.",
                isReliableData = true
            )
        }

        // 6. Trailing Stop Tightening Available -> CONSIDER_TRAILING_STOP
        if (trailingStopAdvice.shouldTightenExchangeSl &&
            trailingStopAdvice.newSuggestedSl != null &&
            (metrics.currentRMultiple >= 1.25 || progressiveExitAssessment?.action == com.example.model.ProgressiveExitAction.RECOMMEND_TRAILING_ADJUSTMENT) &&
            (!breakEvenAdvice.isTriggered || trailingStopAdvice.newSuggestedSl != breakEvenAdvice.proposedSlPrice)
        ) {
            val conf = computeDecisionConfidence(
                action = ProfitExitAction.CONSIDER_TRAILING_STOP,
                position = position,
                context = context,
                metrics = metrics,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingStopAdvice,
                structuralProtection = structuralProtection,
                slDistPct = slDistPct
            )
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.CONSIDER_TRAILING_STOP,
                confidencePct = conf,
                headline = if (progressiveExitAssessment?.extendedTrendMode == true) {
                    "Extended Trend — Tighten Trailing SL"
                } else {
                    "Trailing Stop Upgrade Ready (${trailingStopAdvice.selectedMethod.name})"
                },
                explanation = "Trend expanded cleanly (+${String.format(Locale.US, "%.2f", metrics.currentRMultiple)}R). Confirm moving SL to ${formatNum(trailingStopAdvice.newSuggestedSl)} (${trailingStopAdvice.structuralAnchorLabel}).",
                evidenceBullets = (listOf(trailingStopAdvice.rationale) + evidence).distinct().take(5),
                nextTriggerCondition = tp2?.let { "Next structural milestone near ${formatNum(it.targetPrice)}." } ?: "Trail behind new higher-timeframe swings.",
                isReliableData = true
            )
        }

        // 7. Fee-Aware Break-Even Triggered -> CONSIDER_BREAK_EVEN
        if (breakEvenAdvice.isTriggered) {
            val conf = computeDecisionConfidence(
                action = ProfitExitAction.CONSIDER_BREAK_EVEN,
                position = position,
                context = context,
                metrics = metrics,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingStopAdvice,
                structuralProtection = structuralProtection,
                slDistPct = slDistPct
            )
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.CONSIDER_BREAK_EVEN,
                confidencePct = conf,
                headline = "Confirm Move SL to ${breakEvenAdvice.tier.label}",
                explanation = breakEvenAdvice.rationale,
                evidenceBullets = (listOf(
                    "Raw entry ${formatNum(breakEvenAdvice.rawEntryPrice)} -> Net BE ${formatNum(breakEvenAdvice.netBreakEvenPrice)} (covers ${String.format(Locale.US, "%.3f", breakEvenAdvice.totalRoundTripCostPct + breakEvenAdvice.fundingBufferPct)}% costs)"
                ) + evidence).distinct().take(5),
                nextTriggerCondition = "After break-even confirmation, Adaptive Profit Runner continues tracking upside.",
                isReliableData = true
            )
        }

        // 8. Target Approaching -> PREPARE_PARTIAL_PROFIT
        val approachingTarget = listOfNotNull(tp1, tp2, tp3).firstOrNull {
            it.status == TargetExecutionStatus.APPROACHING &&
                !(it.tpIndex == 1 && adaptiveTp1Assessment?.tp1Completed == true)
        }
        if (approachingTarget != null) {
            val conf = computeDecisionConfidence(
                action = ProfitExitAction.PREPARE_PARTIAL_PROFIT,
                position = position,
                context = context,
                metrics = metrics,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingStopAdvice,
                structuralProtection = structuralProtection,
                target = approachingTarget,
                slDistPct = slDistPct
            )
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.PREPARE_PARTIAL_PROFIT,
                confidencePct = conf,
                headline = "Approaching TP${approachingTarget.tpIndex} (${String.format(Locale.US, "%.2f", abs(approachingTarget.distancePct))}% away)",
                explanation = "Price is approaching TP${approachingTarget.tpIndex} (${formatNum(approachingTarget.targetPrice)}). Adaptive TP1 evaluates obstacle strength vs continuation before requesting confirmation.",
                evidenceBullets = (listOf(partialPlan.note) + evidence).distinct().take(5),
                nextTriggerCondition = "Trigger adaptive TP1 review upon testing ${formatNum(approachingTarget.targetPrice)}.",
                isReliableData = true
            )
        }

        // 8b. Near Stop Loss or Missing SL / Giveback Protection -> HOLD_WITH_CAUTION / PROTECT_PROFIT
        if (slDistPct != null && slDistPct in 0.0..0.45 && metrics.estimatedNetUnrealizedPnlUsd <= 0.0) {
            val conf = computeDecisionConfidence(
                action = ProfitExitAction.HOLD_WITH_CAUTION,
                position = position,
                context = context,
                metrics = metrics,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingStopAdvice,
                structuralProtection = structuralProtection,
                slDistPct = slDistPct
            )
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.HOLD_WITH_CAUTION,
                confidencePct = conf,
                headline = "Approaching Stop Loss — Hold With Caution",
                explanation = "Price sits within ${String.format(Locale.US, "%.2f", slDistPct)}% of your stop loss. Let your predefined stop manage risk; do not average down blindly.",
                evidenceBullets = evidence.distinct().take(5),
                nextTriggerCondition = "Reassess only if price bounces cleanly away from invalidation.",
                isReliableData = true
            )
        }

        if ((metrics.currentRMultiple >= 1.0 && trailingStopAdvice.currentExchangeSl == null) ||
            givebackAssessment?.recommendedAction == com.example.model.GivebackAction.PROTECT_PROFIT
        ) {
            val conf = computeDecisionConfidence(
                action = ProfitExitAction.PROTECT_PROFIT,
                position = position,
                context = context,
                metrics = metrics,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingStopAdvice,
                structuralProtection = structuralProtection,
                slDistPct = slDistPct
            )
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.PROTECT_PROFIT,
                confidencePct = conf,
                headline = if (trailingStopAdvice.currentExchangeSl == null) "Protect Open Profit — Set SL" else "Protect Profit — Giveback Watch",
                explanation = givebackAssessment?.rationale ?: "Your trade is in net profit (+${String.format(Locale.US, "%.2f", metrics.currentRMultiple)}R) without a protective Stop Loss. Set a protective SL around ${trailingStopAdvice.newSuggestedSl?.let { formatNum(it) } ?: formatNum(breakEvenAdvice.netBreakEvenPrice)}.",
                evidenceBullets = evidence.distinct().take(5),
                nextTriggerCondition = "Confirm protective SL update to secure gains.",
                isReliableData = true
            )
        }

        // 9. Momentum Weakening or Normal Pullback -> HOLD / HOLD_WITH_CAUTION
        if (reversalAssessment.tier == ReversalExitTier.MOMENTUM_WEAKENING ||
            trendHealth.trendStrengthScore < 50 ||
            trailingStopAdvice.slRiskWarning != null
        ) {
            val conf = computeDecisionConfidence(
                action = ProfitExitAction.HOLD_WITH_CAUTION,
                position = position,
                context = context,
                metrics = metrics,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingStopAdvice,
                structuralProtection = structuralProtection,
                slDistPct = slDistPct
            )
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.HOLD_WITH_CAUTION,
                confidencePct = conf,
                headline = "Hold With Caution",
                explanation = "Primary direction remains valid, but momentum or protective stop placement warrants close attention.",
                evidenceBullets = evidence.distinct().take(5),
                nextTriggerCondition = tp1?.let { "Watch TP1 at ${formatNum(it.targetPrice)} vs invalidation ${structuralProtection.structuralInvalidationPrice?.let { p -> formatNum(p) } ?: "N/A"}." }
                    ?: "Monitor next closed 15m/1h candle.",
                isReliableData = true
            )
        }

        val holdConf = computeDecisionConfidence(
            action = ProfitExitAction.HOLD,
            position = position,
            context = context,
            metrics = metrics,
            trendHealth = trendHealth,
            reversalAssessment = reversalAssessment,
            breakEvenAdvice = breakEvenAdvice,
            trailingStopAdvice = trailingStopAdvice,
            structuralProtection = structuralProtection,
            slDistPct = slDistPct
        )
        return IntelligentExitDecision(
            primaryAction = ProfitExitAction.HOLD,
            confidencePct = holdConf,
            headline = if (progressiveExitAssessment?.extendedTrendMode == true) {
                "Extended Trend Runner — Hold Position"
            } else {
                "Hold Remaining Position — Trend Intact"
            },
            explanation = progressiveExitAssessment?.rationale
                ?: "Multi-timeframe structure and momentum continue supporting your ${position.side.label} position. Pullback noise remains within normal volatility.",
            evidenceBullets = evidence.distinct().take(5),
            nextTriggerCondition = tp1?.let { "Next structural target near ${formatNum(it.targetPrice)} (+${String.format(Locale.US, "%.2f", abs(it.distancePct))}%)." }
                ?: "Continue trailing profit runner dynamically.",
            isReliableData = true
        )
    }

    /**
     * Evidence-based decision confidence model combining non-redundant dimensions:
     * - Structural confirmation / invalidation proximity
     * - MTF agreement ratio
     * - Closed-candle momentum & ADX trend quality
     * - Liquidity/S&R obstacle distance in ATR
     * - Break-Even R-multiple margin, ATR buffer, and cost-coverage tier
     */
    fun computeDecisionConfidence(
        action: ProfitExitAction,
        position: ExchangePositionSnapshot,
        context: PositionMarketContext,
        metrics: ProfitMetricsBreakdown,
        trendHealth: TrendHealthSnapshot,
        reversalAssessment: ReversalExitAssessment,
        breakEvenAdvice: BreakEvenAdvice,
        trailingStopAdvice: TrailingStopAdvice,
        structuralProtection: StructuralProtectionAssessment,
        target: DynamicProfitTarget? = null,
        slDistPct: Double? = null
    ): Int {
        val price = position.effectiveMarketPrice.coerceAtLeast(1e-9)
        val atr = context.atr14.takeIf { it.isFinite() && it > 0.0 } ?: (price * 0.01)
        val isShort = position.side.isShort

        val totalMtf = trendHealth.timeframeConditions.size.coerceAtLeast(1)
        val alignedMtf = trendHealth.timeframeConditions.count { it.isAlignedWithPosition }
        val alignedMtfRatio = alignedMtf.toDouble() / totalMtf.toDouble()
        val opposingMtfRatio = 1.0 - alignedMtfRatio

        val wallDistAtr = structuralProtection.nearestOpposingLiquidityWall?.let { wall ->
            val signed = if (!isShort) wall - price else price - wall
            if (signed >= -atr * 0.15) abs(signed) / atr else Double.POSITIVE_INFINITY
        } ?: Double.POSITIVE_INFINITY

        val distinctRevCategories = context.reversalAnalysis
            ?.exhaustionFactors
            ?.filter { it.isTriggered }
            ?.map { it.category.ifBlank { it.factorName }.lowercase(Locale.US) }
            ?.distinct()
            ?.size ?: 0

        return when (action) {
            ProfitExitAction.EXIT_RECOMMENDED -> {
                val tierBonus = if (reversalAssessment.tier == ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED) 14 else 8
                val scorePart = (reversalAssessment.reversalRiskScore * 0.42).roundToInt()
                val mtfPart = (opposingMtfRatio * 14.0).roundToInt()
                val breadthPart = (distinctRevCategories * 4).coerceAtMost(16)
                val emaBonus = if (!trendHealth.emaAlignmentAligned) 6 else 0
                (26 + tierBonus + scorePart + mtfPart + breadthPart + emaBonus).coerceIn(62, 96)
            }

            ProfitExitAction.CONSIDER_EXIT -> {
                val scorePart = (reversalAssessment.reversalRiskScore * 0.35).roundToInt()
                val mtfPart = (opposingMtfRatio * 12.0).roundToInt()
                val breadthPart = (distinctRevCategories * 3).coerceAtMost(12)
                val emaBonus = if (!trendHealth.emaAlignmentAligned) 6 else 0
                (38 + scorePart + mtfPart + breadthPart + emaBonus).coerceIn(58, 91)
            }

            ProfitExitAction.REVERSAL_WARNING -> {
                val scorePart = (reversalAssessment.reversalRiskScore * 0.42).roundToInt()
                val mtfPart = (opposingMtfRatio * 14.0).roundToInt()
                val breadthPart = (distinctRevCategories * 4).coerceAtMost(14)
                val wallBonus = if (wallDistAtr <= 0.8) 7 else 0
                val momBonus = if (trendHealth.momentumState != "Healthy Expansion") 6 else 0
                (22 + scorePart + mtfPart + breadthPart + wallBonus + momBonus).coerceIn(52, 89)
            }

            ProfitExitAction.BOOK_PARTIAL_PROFIT -> {
                val baseTarget = target?.confidencePct ?: ((trendHealth.trendStrengthScore * 0.55).roundToInt() + 26)
                val wallAdj = when {
                    wallDistAtr <= 0.55 -> 10
                    wallDistAtr <= 1.1 -> 5
                    else -> 0
                }
                val riskAdj = if (reversalAssessment.reversalRiskScore >= 40) 6 else 0
                val rMarginAdj = (metrics.currentRMultiple.coerceIn(0.0, 2.5) * 3.0).roundToInt()
                (baseTarget + wallAdj + riskAdj + rMarginAdj - 4).coerceIn(55, 94)
            }

            ProfitExitAction.PREPARE_PARTIAL_PROFIT -> {
                val baseTarget = target?.confidencePct ?: 64
                val proximityBonus = target?.let {
                    if (abs(it.distancePct) <= 0.35) 6 else 2
                } ?: 0
                val adxBonus = if (context.adx14 >= 24.0) 4 else -2
                (baseTarget + proximityBonus + adxBonus).coerceIn(56, 90)
            }

            ProfitExitAction.CONSIDER_TRAILING_STOP -> {
                val healthPart = (trendHealth.trendStrengthScore * 0.40).roundToInt()
                val rPart = (metrics.currentRMultiple.coerceIn(1.0, 4.0) * 6.0).roundToInt()
                val stopBufferAtr = trailingStopAdvice.newSuggestedSl?.let { abs(price - it) / atr } ?: 1.0
                val bufferPart = (stopBufferAtr.coerceIn(0.25, 2.5) * 4.0).roundToInt()
                val adxBonus = if (context.adx14 >= 26.0) 6 else 2
                (24 + healthPart + rPart + bufferPart + adxBonus).coerceIn(60, 93)
            }

            ProfitExitAction.CONSIDER_BREAK_EVEN -> {
                val rPart = (metrics.currentRMultiple.coerceIn(0.75, 3.0) * 14.0).roundToInt()
                val bufferAtr = (abs(price - breakEvenAdvice.proposedSlPrice) / atr).coerceIn(0.15, 2.5)
                val bufferPart = (bufferAtr * 10.0).roundToInt()
                val tierPart = when (breakEvenAdvice.tier) {
                    BreakEvenTier.PROFIT_LOCK_STOP -> 10
                    BreakEvenTier.ENTRY_PRICE_ONLY -> 8
                    BreakEvenTier.FEE_AWARE_NET -> 5
                    BreakEvenTier.NONE -> 0
                }
                val healthPart = (trendHealth.trendStrengthScore * 0.20).roundToInt()
                (34 + rPart + bufferPart + tierPart + healthPart).coerceIn(58, 94)
            }

            ProfitExitAction.PROTECT_PROFIT -> {
                val rPart = (metrics.currentRMultiple.coerceIn(1.0, 5.0) * 7.0).roundToInt()
                val volUrgency = if (
                    context.volatilityCondition.contains("High", ignoreCase = true) ||
                    reversalAssessment.reversalRiskScore >= 35
                ) 10 else 4
                val mtfPart = (alignedMtfRatio * 6.0).roundToInt()
                (56 + rPart + volUrgency + mtfPart).coerceIn(68, 95)
            }

            ProfitExitAction.HOLD_WITH_CAUTION -> {
                if (slDistPct != null && slDistPct in 0.0..0.45 && metrics.estimatedNetUnrealizedPnlUsd <= 0.0) {
                    val healthPart = (trendHealth.trendStrengthScore * 0.35).roundToInt()
                    val distPart = ((slDistPct / 0.45) * 12.0).roundToInt()
                    val mtfPart = (alignedMtfRatio * 14.0).roundToInt()
                    val riskPenalty = (reversalAssessment.reversalRiskScore * 0.15).roundToInt()
                    (34 + healthPart + distPart + mtfPart - riskPenalty).coerceIn(45, 82)
                } else {
                    val healthPart = (trendHealth.trendStrengthScore * 0.55).roundToInt()
                    val mtfPart = (alignedMtfRatio * 12.0).roundToInt()
                    val riskPenalty = (reversalAssessment.reversalRiskScore * 0.15).roundToInt()
                    (22 + healthPart + mtfPart - riskPenalty).coerceIn(45, 84)
                }
            }

            ProfitExitAction.HOLD -> {
                val healthPart = (trendHealth.trendStrengthScore * 0.55).roundToInt()
                val mtfPart = (alignedMtfRatio * 16.0).roundToInt()
                val emaBonus = if (trendHealth.emaAlignmentAligned) 9 else 0
                val adxBonus = if (context.adx14 >= 25.0) 7 else 2
                val riskPenalty = (reversalAssessment.reversalRiskScore * 0.20).roundToInt()
                (14 + healthPart + mtfPart + emaBonus + adxBonus - riskPenalty).coerceIn(56, 95)
            }

            ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE -> 0
        }
    }

    private fun formatSignedUsd(v: Double): String {
        val sign = if (v >= 0.0) "+" else "-"
        return "$sign$${String.format(Locale.US, "%.2f", abs(v))}"
    }

    private fun formatNum(value: Double): String {
        return when {
            abs(value) >= 1000.0 -> String.format(Locale.US, "%.2f", value)
            abs(value) >= 1.0 -> String.format(Locale.US, "%.4f", value)
            else -> String.format(Locale.US, "%.6f", value)
        }
    }
}

object PositionMarketContextFactory {

    fun fromChartAnalysis(
        analysis: ChartAnalysis?,
        side: ProfitPositionSide,
        nowMillis: Long,
        maxStaleMillis: Long = 10L * 60L * 1000L
    ): PositionMarketContext {
        if (analysis == null || analysis.candles.size < 20) {
            return PositionMarketContext(
                symbol = analysis?.symbol.orEmpty(),
                currentPrice = analysis?.ticker?.lastPrice ?: 0.0,
                markPrice = analysis?.ticker?.markPrice ?: 0.0,
                atr14 = 0.0,
                adx14 = 0.0,
                rsi14 = 50.0,
                macdHistogram = 0.0,
                candleTimestampMillis = analysis?.confirmedClosedCandleTimeMillis ?: 0L,
                evaluatedAtMillis = nowMillis,
                isDataReliable = false,
                dataIssueReason = if (analysis == null) "Market analysis unavailable" else "Insufficient closed candles (${analysis.candles.size})"
            )
        }

        val lastCandleTime = analysis.confirmedClosedCandleTimeMillis
        val isStale = lastCandleTime > 0L && (nowMillis - analysis.analyzedAtMillis) > maxStaleMillis
        val currentPrice = analysis.ticker.lastPrice.takeIf { it > 0.0 }
            ?: analysis.candles.lastOrNull()?.close
            ?: 0.0
        val markPrice = analysis.ticker.markPrice?.takeIf { it > 0.0 } ?: currentPrice

        val ha = analysis.highAccuracy
        val inst = ha?.institutionalAnalysis
        val adaptive = ha?.adaptiveReport
        val fib = inst?.fibonacci

        val liquidityWalls = buildList {
            inst?.liquidity?.buySidePools?.forEach { add(it.price) }
            inst?.liquidity?.sellSidePools?.forEach { add(it.price) }
            inst?.liquidity?.equalHighs?.forEach { add(it.price) }
            inst?.liquidity?.equalLows?.forEach { add(it.price) }
        }

        val fibExtensions = fib?.extensionLevels?.map { it.price }.orEmpty()

        val desiredTfs = listOf(Timeframe.M15, Timeframe.H1, Timeframe.H4, Timeframe.D1)
        val mtfConditions = desiredTfs.mapNotNull { tf ->
            val st = ha?.mtfStatuses?.get(tf) ?: return@mapNotNull null
            val aligned = if (!side.isShort) st.trend.isBullish else st.trend.isBearish
            val roleName = when (tf) {
                Timeframe.M15 -> "Entry Execution"
                Timeframe.H1 -> "Short-Term Trend"
                Timeframe.H4 -> "Main Structure"
                Timeframe.D1 -> "Macro Context"
                else -> st.roleLabel
            }
            TimeframeRoleCondition(
                timeframeCode = tf.code,
                roleLabel = roleName,
                trendLabel = st.trend.label,
                isAlignedWithPosition = aligned,
                summary = "${tf.code} (${roleName}): ${st.trend.label} • ADX ${String.format(Locale.US, "%.1f", st.adx14)}"
            )
        }

        val histList = analysis.indicators.macdHist
        val prevHist = if (histList.size >= 2) histList[histList.size - 2] else null

        return PositionMarketContext(
            symbol = analysis.symbol,
            currentPrice = currentPrice,
            markPrice = markPrice,
            atr14 = analysis.latestAtr,
            adx14 = ha?.adx14 ?: 20.0,
            rsi14 = analysis.latestRsi,
            macdHistogram = analysis.latestMacdHist,
            prevMacdHistogram = prevHist,
            ema9 = analysis.indicators.ema9.lastOrNull(),
            ema21 = analysis.indicators.ema21.lastOrNull(),
            ema50 = analysis.indicators.ema50.lastOrNull(),
            supportLevels = analysis.supportLevels,
            resistanceLevels = analysis.resistanceLevels,
            swingHighs = ha?.priceAction?.swingHighs.orEmpty(),
            swingLows = ha?.priceAction?.swingLows.orEmpty(),
            liquidityPoolWalls = liquidityWalls,
            fibExtensionTargets = fibExtensions,
            volatilityCondition = adaptive?.volatilityCondition?.label ?: "Normal Volatility",
            marketRegimeLabel = adaptive?.regime?.label ?: analysis.marketRegime,
            trendLifecycleStage = adaptive?.lifecycleReport?.stage,
            reversalAnalysis = inst?.trendReversal,
            adaptiveReport = adaptive,
            mtfConditions = mtfConditions,
            candleTimestampMillis = lastCandleTime,
            evaluatedAtMillis = nowMillis,
            isDataReliable = !isStale && currentPrice > 0.0,
            dataIssueReason = if (isStale) "Market analysis snapshot stale" else null
        )
    }
}
