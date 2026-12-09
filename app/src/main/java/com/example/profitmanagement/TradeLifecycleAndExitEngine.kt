package com.example.profitmanagement

import com.example.model.BreakEvenAdvice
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
        isExchangeConnected: Boolean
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
        if (qtyReducedConfirmedThisCycle) {
            return ProfitLifecycleState.POSITION_PARTIALLY_CLOSED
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

        val tp3 = targets.getOrNull(2)
        val tp2 = targets.getOrNull(1)
        val tp1 = targets.getOrNull(0)

        when {
            tp3?.status == TargetExecutionStatus.REACHED_UNCONFIRMED -> return ProfitLifecycleState.TP3_REACHED
            tp3?.status == TargetExecutionStatus.APPROACHING -> return ProfitLifecycleState.TP3_APPROACHING
            tp2?.status == TargetExecutionStatus.REACHED_UNCONFIRMED -> return ProfitLifecycleState.TP2_REACHED
            tp2?.status == TargetExecutionStatus.APPROACHING -> return ProfitLifecycleState.TP2_APPROACHING
            tp1?.status == TargetExecutionStatus.REACHED_UNCONFIRMED -> return ProfitLifecycleState.TP1_REACHED
            tp1?.status == TargetExecutionStatus.APPROACHING -> return ProfitLifecycleState.TP1_APPROACHING
        }

        if (trailingStopAdvice.shouldTightenExchangeSl && trailingStopAdvice.newSuggestedSl != null) {
            return if (breakEvenAdvice.isTriggered &&
                trailingStopAdvice.newSuggestedSl == breakEvenAdvice.netBreakEvenPrice
            ) {
                ProfitLifecycleState.BREAK_EVEN_SUGGESTED
            } else {
                ProfitLifecycleState.TRAILING_PROTECTION_SUGGESTED
            }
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
        reversalAssessment: ReversalExitAssessment
    ): IntelligentExitDecision {
        if (!context.isDataReliable) {
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE,
                confidencePct = 0,
                headline = "No Reliable Market Guidance",
                explanation = "Live candle or multi-timeframe market data is unavailable or stale (${context.dataIssueReason ?: "feed issue"}). Waiting for verified market data before advising changes.",
                evidenceBullets = listOfNotNull(
                    context.dataIssueReason,
                    "Read-only mode preserved: existing Bybit position and SL/TP remain untouched."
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
        evidence += "Net Unrealized: ${formatSignedUsd(metrics.estimatedNetUnrealizedPnlUsd)} (${String.format(Locale.US, "%+.2f", metrics.currentRMultiple)}R after fees & funding)"
        evidence += trendHealth.summary
        evidence += reversalAssessment.summary
        trailingStopAdvice.slRiskWarning?.let { evidence += it }

        // 1. Thesis Invalidated or Strong Confirmed Reversal -> EXIT_RECOMMENDED
        if (reversalAssessment.tier == ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED ||
            (reversalAssessment.tier == ReversalExitTier.REVERSAL_CONFIRMED && reversalAssessment.reversalRiskScore >= 78)
        ) {
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.EXIT_RECOMMENDED,
                confidencePct = reversalAssessment.reversalRiskScore.coerceIn(72, 95),
                headline = "Exit Recommended — Thesis Broken",
                explanation = "Opposing market structure and reversal confirmation indicate the original ${position.side.label} setup is no longer supported. Consider closing the position manually on Bybit.",
                evidenceBullets = (reversalAssessment.signalsDetected + evidence).distinct().take(5),
                nextTriggerCondition = "Only hold if price immediately reclaims ${structuralProtection.structuralInvalidationPrice?.let { formatNum(it) } ?: "structure"} with volume.",
                isReliableData = true
            )
        }

        // 2. Confirmed Reversal at moderate confidence OR Unconfirmed Reached Target with weakening momentum -> CONSIDER_EXIT / BOOK_PARTIAL_PROFIT
        if (reversalAssessment.tier == ReversalExitTier.REVERSAL_CONFIRMED) {
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.CONSIDER_EXIT,
                confidencePct = reversalAssessment.reversalRiskScore.coerceIn(65, 90),
                headline = "Consider Closing Position",
                explanation = "Multiple reversal signals developed against your ${position.side.label} trade. Protecting gains or closing manually reduces giveback risk.",
                evidenceBullets = (reversalAssessment.signalsDetected + evidence).distinct().take(5),
                nextTriggerCondition = "If holding a partial runner, tighten stop strictly to ${trailingStopAdvice.effectiveStopFloor?.let { formatNum(it) } ?: "recent swing"}.",
                isReliableData = true
            )
        }

        // 3. Reached TP1 / TP2 / TP3 (not yet reduced on exchange) -> BOOK_PARTIAL_PROFIT
        val reachedTarget = listOfNotNull(tp3, tp2, tp1).firstOrNull {
            it.status == TargetExecutionStatus.REACHED_UNCONFIRMED
        }
        if (reachedTarget != null) {
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.BOOK_PARTIAL_PROFIT,
                confidencePct = reachedTarget.confidencePct.coerceIn(65, 92),
                headline = "Book Partial Profit at TP${reachedTarget.tpIndex}",
                explanation = "Price reached TP${reachedTarget.tpIndex} (${formatNum(reachedTarget.targetPrice)}). Consider booking ~${reachedTarget.suggestedBookPct.toInt()}% manually on Bybit and moving your stop toward protected territory.",
                evidenceBullets = (listOf(
                    "TP${reachedTarget.tpIndex} Rationale: ${reachedTarget.rationale} (Net ${String.format(Locale.US, "%.2f", reachedTarget.netRiskReward)}R)",
                    partialPlan.note
                ) + evidence).distinct().take(5),
                nextTriggerCondition = "Confirm partial fill on exchange; move SL to ${trailingStopAdvice.newSuggestedSl?.let { formatNum(it) } ?: formatNum(breakEvenAdvice.netBreakEvenPrice)}.",
                isReliableData = true
            )
        }

        // 4. Early Reversal Warning -> REVERSAL_WARNING
        if (reversalAssessment.tier == ReversalExitTier.EARLY_REVERSAL_WARNING) {
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.REVERSAL_WARNING,
                confidencePct = reversalAssessment.reversalRiskScore.coerceIn(60, 88),
                headline = "Early Reversal Warning",
                explanation = "Early exhaustion or opposing pressure appeared against ${position.side.label}. Avoid widening risk; consider locking profit or tightening stop loss.",
                evidenceBullets = (reversalAssessment.signalsDetected + evidence).distinct().take(5),
                nextTriggerCondition = "Watch ${structuralProtection.structuralInvalidationPrice?.let { formatNum(it) } ?: "support/resistance"}; exit if confirmed structural shift occurs.",
                isReliableData = true
            )
        }

        // 5. Trailing Stop Tightening Available -> CONSIDER_TRAILING_STOP
        if (trailingStopAdvice.shouldTightenExchangeSl &&
            trailingStopAdvice.newSuggestedSl != null &&
            metrics.currentRMultiple >= 1.25 &&
            (!breakEvenAdvice.isTriggered || trailingStopAdvice.newSuggestedSl != breakEvenAdvice.netBreakEvenPrice)
        ) {
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.CONSIDER_TRAILING_STOP,
                confidencePct = (65 + (trendHealth.trendStrengthScore / 5)).coerceIn(65, 90),
                headline = "Consider Tightening Trailing Stop",
                explanation = "Trend expanded cleanly (+${String.format(Locale.US, "%.2f", metrics.currentRMultiple)}R). Moving your exchange SL to ${formatNum(trailingStopAdvice.newSuggestedSl)} locks in profit behind structure (${trailingStopAdvice.structuralAnchorLabel}).",
                evidenceBullets = (listOf(trailingStopAdvice.rationale) + evidence).distinct().take(5),
                nextTriggerCondition = tp2?.let { "Next profit milestone TP2 at ${formatNum(it.targetPrice)}." } ?: "Trail behind new higher-timeframe swings.",
                isReliableData = true
            )
        }

        // 6. Fee-Aware Break-Even Triggered -> CONSIDER_BREAK_EVEN
        if (breakEvenAdvice.isTriggered) {
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.CONSIDER_BREAK_EVEN,
                confidencePct = 76,
                headline = "Consider Moving SL to Net Break-Even",
                explanation = breakEvenAdvice.rationale,
                evidenceBullets = (listOf(
                    "Raw entry ${formatNum(breakEvenAdvice.rawEntryPrice)} -> Net BE ${formatNum(breakEvenAdvice.netBreakEvenPrice)} (covers ${String.format(Locale.US, "%.3f", breakEvenAdvice.totalRoundTripCostPct + breakEvenAdvice.fundingBufferPct)}% costs)"
                ) + evidence).distinct().take(5),
                nextTriggerCondition = "After break-even protection is set, monitor TP1 (${tp1?.let { formatNum(it.targetPrice) } ?: "next level"}).",
                isReliableData = true
            )
        }

        // 7. Target Approaching -> PREPARE_PARTIAL_PROFIT
        val approachingTarget = listOfNotNull(tp1, tp2, tp3).firstOrNull {
            it.status == TargetExecutionStatus.APPROACHING
        }
        if (approachingTarget != null) {
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.PREPARE_PARTIAL_PROFIT,
                confidencePct = approachingTarget.confidencePct.coerceIn(60, 88),
                headline = "Approaching TP${approachingTarget.tpIndex} (${String.format(Locale.US, "%.2f", abs(approachingTarget.distancePct))}% away)",
                explanation = "Price is approaching TP${approachingTarget.tpIndex} (${formatNum(approachingTarget.targetPrice)}). Prepare to scale ~${approachingTarget.suggestedBookPct.toInt()}% if reaction stalls at ${approachingTarget.rationale}.",
                evidenceBullets = (listOf(partialPlan.note) + evidence).distinct().take(5),
                nextTriggerCondition = "Trigger partial profit review upon testing ${formatNum(approachingTarget.targetPrice)}.",
                isReliableData = true
            )
        }

        // 8. Near Stop Loss or Missing SL -> HOLD_WITH_CAUTION / PROTECT_PROFIT
        if (slDistPct != null && slDistPct in 0.0..0.45 && metrics.estimatedNetUnrealizedPnlUsd <= 0.0) {
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.HOLD_WITH_CAUTION,
                confidencePct = 68,
                headline = "Approaching Stop Loss — Hold With Caution",
                explanation = "Price sits within ${String.format(Locale.US, "%.2f", slDistPct)}% of your exchange stop loss. Let your predefined stop manage risk; do not average down blindly.",
                evidenceBullets = evidence.distinct().take(5),
                nextTriggerCondition = "Reassess only if price bounces cleanly away from invalidation.",
                isReliableData = true
            )
        }

        if (metrics.currentRMultiple >= 1.0 && trailingStopAdvice.currentExchangeSl == null) {
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.PROTECT_PROFIT,
                confidencePct = 80,
                headline = "Protect Open Profit — No Exchange SL",
                explanation = "Your trade is in net profit (+${String.format(Locale.US, "%.2f", metrics.currentRMultiple)}R) without a protective Stop Loss on Bybit. Place a protective SL around ${trailingStopAdvice.newSuggestedSl?.let { formatNum(it) } ?: formatNum(breakEvenAdvice.netBreakEvenPrice)}.",
                evidenceBullets = evidence.distinct().take(5),
                nextTriggerCondition = "Add protective SL on Bybit to secure gains.",
                isReliableData = true
            )
        }

        // 9. Momentum Weakening or Normal Pullback -> HOLD / HOLD_WITH_CAUTION
        if (reversalAssessment.tier == ReversalExitTier.MOMENTUM_WEAKENING ||
            trendHealth.trendStrengthScore < 50 ||
            trailingStopAdvice.slRiskWarning != null
        ) {
            return IntelligentExitDecision(
                primaryAction = ProfitExitAction.HOLD_WITH_CAUTION,
                confidencePct = trendHealth.trendStrengthScore.coerceIn(45, 78),
                headline = "Hold With Caution",
                explanation = "Primary direction remains valid, but momentum or protective stop placement warrants close attention.",
                evidenceBullets = evidence.distinct().take(5),
                nextTriggerCondition = tp1?.let { "Watch TP1 at ${formatNum(it.targetPrice)} vs invalidation ${structuralProtection.structuralInvalidationPrice?.let { p -> formatNum(p) } ?: "N/A"}." }
                    ?: "Monitor next closed 15m/1h candle.",
                isReliableData = true
            )
        }

        return IntelligentExitDecision(
            primaryAction = ProfitExitAction.HOLD,
            confidencePct = trendHealth.trendStrengthScore.coerceIn(60, 92),
            headline = "Hold Position — Trend Intact",
            explanation = "Multi-timeframe structure and momentum continue supporting your ${position.side.label} position. Pullback noise remains within normal volatility.",
            evidenceBullets = evidence.distinct().take(5),
            nextTriggerCondition = tp1?.let { "Next target TP1 at ${formatNum(it.targetPrice)} (+${String.format(Locale.US, "%.2f", abs(it.distancePct))}%)." }
                ?: "Continue monitoring trend strength.",
            isReliableData = true
        )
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
