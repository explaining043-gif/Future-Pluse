package com.example.profitmanagement

import com.example.model.AdaptiveRunnerAssessment
import com.example.model.AdaptiveRunnerState
import com.example.model.ExchangePositionSnapshot
import com.example.model.InstrumentTradingRules
import com.example.model.PositionMarketContext
import com.example.model.ProfitMetricsBreakdown
import com.example.model.ReversalExitAssessment
import com.example.model.ReversalExitTier
import com.example.model.StructuralProtectionAssessment
import com.example.model.TrailingStopAdvice
import com.example.model.TrendHealthSnapshot
import com.example.model.TrendLifecycleStage
import java.util.Locale
import kotlin.math.abs

/**
 * AdaptiveProfitRunnerEngine
 *
 * Activated once TP1 is verified complete and remaining exposure > 0.
 * Manages remaining profit exposure dynamically without ANY fixed ROI ceiling:
 * - Never closes purely because ROI hits 50%, 100%, 150%, 200%, etc.
 * - Filters out temporary healthy pullbacks while reacting decisively to structural reversals.
 * - Evaluates 15m/1h/4h/1D trend alignment, ADX, EMA stack, liquidity obstacles, and momentum.
 */
object AdaptiveProfitRunnerEngine {

    fun evaluate(
        position: ExchangePositionSnapshot,
        context: PositionMarketContext,
        metrics: ProfitMetricsBreakdown,
        initialQuantity: Double,
        tp1Completed: Boolean,
        peakPriceSinceTp1: Double?,
        highestObservedRoiPct: Double,
        trendHealth: TrendHealthSnapshot,
        reversalAssessment: ReversalExitAssessment,
        structuralProtection: StructuralProtectionAssessment,
        trailingStopAdvice: TrailingStopAdvice,
        instrumentRules: InstrumentTradingRules? = null
    ): AdaptiveRunnerAssessment {
        val rules = instrumentRules ?: InstrumentTradingRules(symbol = position.symbol)
        val remainingQty = position.size.coerceAtLeast(0.0)
        val remainingRatioPct = if (initialQuantity > 0.0) {
            ((remainingQty / initialQuantity) * 100.0).coerceIn(0.0, 100.0)
        } else 100.0
        val currentPrice = position.effectiveMarketPrice
        val peakSince = peakPriceSinceTp1 ?: currentPrice
        val peakRoi = maxOf(highestObservedRoiPct, metrics.netRoePct)
        val atr = context.atr14.takeIf { it.isFinite() && it > 0.0 } ?: (currentPrice * 0.01)

        if (!tp1Completed || remainingQty <= 0.0) {
            return AdaptiveRunnerAssessment(
                isActive = false,
                runnerState = if (trendHealth.trendStrengthScore >= 72) {
                    AdaptiveRunnerState.STRONG_CONTINUATION
                } else {
                    AdaptiveRunnerState.HEALTHY_CONTINUATION
                },
                uiStatusHeadline = "RUNNER STANDBY (PRE-TP1)",
                remainingQty = remainingQty,
                remainingRatioPct = remainingRatioPct,
                currentRoiPct = metrics.netRoePct,
                highestObservedRoiPct = peakRoi,
                peakPriceSinceTp1 = peakSince,
                runnerNetUnrealizedPnlUsd = metrics.estimatedNetUnrealizedPnlUsd,
                recommendedPartialClosePct = null,
                recommendedExitFull = false,
                holdReasons = listOf("Adaptive TP1 phase active before runner activation."),
                riskSignals = emptyList(),
                trailingGuidanceSummary = trailingStopAdvice.rationale,
                rationale = "Runner activates after verified TP1 partial profit execution."
            )
        }

        val isShort = position.side.isShort
        val alignedMtfCount = trendHealth.timeframeConditions.count { it.isAlignedWithPosition }
        val totalMtfCount = trendHealth.timeframeConditions.size.coerceAtLeast(1)

        val nearestWall = structuralProtection.nearestOpposingLiquidityWall
        val wallDistAtr = if (nearestWall != null && atr > 0.0) {
            val signed = if (!isShort) nearestWall - currentPrice else currentPrice - nearestWall
            if (signed >= -atr * 0.15) abs(signed) / atr else Double.POSITIVE_INFINITY
        } else Double.POSITIVE_INFINITY

        val isExhaustedStage = context.trendLifecycleStage == TrendLifecycleStage.EXHAUSTED_TREND ||
            context.trendLifecycleStage == TrendLifecycleStage.TREND_EXHAUSTION
        val exhaustedWithRealWeakness = isExhaustedStage && (
            !trendHealth.emaAlignmentAligned ||
                trendHealth.momentumState == "Momentum Slowing" ||
                trendHealth.momentumState == "Opposing Pressure" ||
                context.adx14 < 20.0 ||
                alignedMtfCount <= (totalMtfCount / 2) ||
                wallDistAtr <= 0.50 ||
                reversalAssessment.reversalRiskScore >= 35
            )

        val runnerState = when {
            reversalAssessment.tier == ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED ->
                AdaptiveRunnerState.TRADE_THESIS_INVALIDATED
            reversalAssessment.tier == ReversalExitTier.REVERSAL_CONFIRMED ->
                AdaptiveRunnerState.CONFIRMED_STRUCTURAL_REVERSAL
            reversalAssessment.tier == ReversalExitTier.EARLY_REVERSAL_WARNING ->
                AdaptiveRunnerState.REVERSAL_WARNING
            reversalAssessment.tier == ReversalExitTier.MOMENTUM_WEAKENING ||
                trendHealth.momentumState == "Opposing Pressure" ||
                (wallDistAtr <= 0.45 && trendHealth.momentumState == "Momentum Slowing") ||
                exhaustedWithRealWeakness ->
                AdaptiveRunnerState.MOMENTUM_WEAKENING
            trendHealth.trendStrengthScore >= 72 &&
                trendHealth.emaAlignmentAligned &&
                context.adx14 >= 24.0 &&
                alignedMtfCount >= (totalMtfCount - 1) &&
                reversalAssessment.reversalRiskScore < 35 ->
                AdaptiveRunnerState.STRONG_CONTINUATION
            else ->
                AdaptiveRunnerState.HEALTHY_CONTINUATION
        }

        val holdReasons = buildList {
            if (trendHealth.emaAlignmentAligned) add("EMA9/21/50 stack aligned with ${position.side.label}")
            if (context.adx14 >= 24.0) add("ADX ${String.format(Locale.US, "%.1f", context.adx14)} confirms active trend expansion")
            add("$alignedMtfCount/$totalMtfCount higher/lower timeframes support continuation")
            if (reversalAssessment.tier == ReversalExitTier.NORMAL_PULLBACK) {
                add("Minor retracements remain within normal pullback noise (no structural break)")
            }
            if (isExhaustedStage &&
                (runnerState == AdaptiveRunnerState.STRONG_CONTINUATION || runnerState == AdaptiveRunnerState.HEALTHY_CONTINUATION)
            ) {
                add("Extended trend lifecycle remains structurally aligned — trailing SL protects profit instead of premature exit")
            }
            if (metrics.netRoePct >= 80.0 &&
                (runnerState == AdaptiveRunnerState.STRONG_CONTINUATION || runnerState == AdaptiveRunnerState.HEALTHY_CONTINUATION)
            ) {
                add("Runner at ${String.format(Locale.US, "%+.1f", metrics.netRoePct)}% ROI — no artificial ROI cap applied while trend holds")
            }
        }

        val riskSignals = buildList {
            addAll(reversalAssessment.signalsDetected)
            if (wallDistAtr <= 0.65 && nearestWall != null) {
                add("Testing opposing liquidity/S&R wall at ${ExchangePrecisionHelper.formatByStep(nearestWall, rules.tickSize)} (${String.format(Locale.US, "%.2f", wallDistAtr)}x ATR)")
            }
        }.distinct()

        // Optional adaptive runner partial close ONLY on Reversal Warning or Momentum Weakening near HTF obstacle
        // (never triggered by fixed ROI%)
        val validatedScaleOut = when (runnerState) {
            AdaptiveRunnerState.REVERSAL_WARNING -> {
                val pct = if (reversalAssessment.reversalRiskScore >= 65) 50.0 else 35.0
                ExchangePrecisionHelper.validatePartialOrderQty(remainingQty, pct, rules)
                    .takeIf { !it.tooSmallForPartialClose }?.let { pct }
            }
            AdaptiveRunnerState.MOMENTUM_WEAKENING -> {
                if (wallDistAtr <= 0.5 && metrics.estimatedNetUnrealizedPnlUsd > 0.0) {
                    val pct = 30.0
                    ExchangePrecisionHelper.validatePartialOrderQty(remainingQty, pct, rules)
                        .takeIf { !it.tooSmallForPartialClose }?.let { pct }
                } else null
            }
            else -> null
        }

        val recommendFullExit = runnerState == AdaptiveRunnerState.CONFIRMED_STRUCTURAL_REVERSAL ||
            runnerState == AdaptiveRunnerState.TRADE_THESIS_INVALIDATED

        val rationale = when (runnerState) {
            AdaptiveRunnerState.STRONG_CONTINUATION ->
                "Strong trend continuation (${trendHealth.trendStrengthScore}/100, ROI ${String.format(Locale.US, "%+.1f", metrics.netRoePct)}%). Hold runner for further expansion while trailing SL protects gains."
            AdaptiveRunnerState.HEALTHY_CONTINUATION ->
                "Healthy continuation structure remains intact. Continue riding the runner and trail protection monotonically."
            AdaptiveRunnerState.MOMENTUM_WEAKENING ->
                if (validatedScaleOut != null) {
                    "Momentum slowing near structural resistance/support. Review tightening SL or scaling out ${validatedScaleOut.toInt()}% of runner."
                } else {
                    "Momentum slowing slightly; structure intact. Tighten trailing protection rather than closing prematurely."
                }
            AdaptiveRunnerState.REVERSAL_WARNING ->
                if (validatedScaleOut != null) {
                    "Early reversal signals detected against ${position.side.label}. Consider scaling out ${validatedScaleOut.toInt()}% and tightening trailing SL."
                } else {
                    "Early reversal warning active; review full exit or tighten SL tightly behind structure."
                }
            AdaptiveRunnerState.CONFIRMED_STRUCTURAL_REVERSAL ->
                "Confirmed structural reversal against ${position.side.label}. Recommend closing remaining runner to lock accumulated profit."
            AdaptiveRunnerState.TRADE_THESIS_INVALIDATED ->
                "Original trade thesis invalidated (${reversalAssessment.summary}). Immediate full exit confirmation recommended."
        }

        return AdaptiveRunnerAssessment(
            isActive = true,
            runnerState = runnerState,
            uiStatusHeadline = runnerState.uiStatusTitle,
            remainingQty = remainingQty,
            remainingRatioPct = remainingRatioPct,
            currentRoiPct = metrics.netRoePct,
            highestObservedRoiPct = peakRoi,
            peakPriceSinceTp1 = peakSince,
            runnerNetUnrealizedPnlUsd = metrics.estimatedNetUnrealizedPnlUsd,
            recommendedPartialClosePct = validatedScaleOut,
            recommendedExitFull = recommendFullExit,
            holdReasons = holdReasons,
            riskSignals = riskSignals,
            trailingGuidanceSummary = trailingStopAdvice.rationale,
            rationale = rationale
        )
    }
}
