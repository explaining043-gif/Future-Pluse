package com.example.profitmanagement

import com.example.model.ExchangePositionSnapshot
import com.example.model.PositionMarketContext
import com.example.model.ReversalDirection
import com.example.model.ReversalExitAssessment
import com.example.model.ReversalExitTier
import com.example.model.ReversalLifecycleState
import com.example.model.ReversalProgressionState
import com.example.model.TimeframeRoleCondition
import com.example.model.TrendHealthSnapshot
import com.example.model.TrendLifecycleStage
import java.util.Locale

/**
 * Component H: TrendStrengthMonitor
 * Component I: EarlyReversalExitAnalyzer
 *
 * Consumes existing Adaptive Trend Intelligence & Early Reversal Engine outputs read-only
 * across 15m / 1h / 4h / 1D roles without duplicating or mutating decision engines.
 */
object TrendStrengthMonitor {

    fun evaluate(
        position: ExchangePositionSnapshot,
        context: PositionMarketContext
    ): TrendHealthSnapshot {
        val isShort = position.side.isShort
        val price = position.effectiveMarketPrice
        val ema9 = context.ema9
        val ema21 = context.ema21
        val ema50 = context.ema50

        val emaAligned = when {
            ema9 != null && ema21 != null && ema50 != null -> {
                if (!isShort) ema9 >= ema21 && ema21 >= ema50 && price >= ema21
                else ema9 <= ema21 && ema21 <= ema50 && price <= ema21
            }
            ema21 != null -> if (!isShort) price >= ema21 else price <= ema21
            else -> false
        }

        val momentumAligned = if (!isShort) {
            context.macdHistogram >= 0.0 && context.rsi14 in 45.0..78.0
        } else {
            context.macdHistogram <= 0.0 && context.rsi14 in 22.0..55.0
        }

        val momentumFading = if (!isShort) {
            (context.prevMacdHistogram != null && context.macdHistogram < context.prevMacdHistogram) ||
                context.rsi14 > 78.0
        } else {
            (context.prevMacdHistogram != null && context.macdHistogram > context.prevMacdHistogram) ||
                context.rsi14 < 22.0
        }

        val mtfList = if (context.mtfConditions.isNotEmpty()) {
            context.mtfConditions
        } else {
            listOf(
                TimeframeRoleCondition("15m", "Entry Execution", "Active", emaAligned, "15m execution context"),
                TimeframeRoleCondition("1h", "Short-Term Trend", if (emaAligned) "Aligned" else "Mixed", emaAligned, "1h trend check"),
                TimeframeRoleCondition("4h", "Main Structure", context.marketRegimeLabel, emaAligned, "4h structure check"),
                TimeframeRoleCondition("1D", "Macro Context", context.marketRegimeLabel, true, "1D macro backdrop")
            )
        }

        val alignedMtfCount = mtfList.count { it.isAlignedWithPosition }
        val mtfScore = (alignedMtfCount.toDouble() / mtfList.size.coerceAtLeast(1)) * 45.0
        val adxScore = when {
            context.adx14 >= 30.0 -> 30.0
            context.adx14 >= 22.0 -> 22.0
            context.adx14 >= 15.0 -> 12.0
            else -> 5.0
        }
        val emaScore = if (emaAligned) 15.0 else 4.0
        val momScore = when {
            momentumAligned && !momentumFading -> 10.0
            momentumAligned -> 6.0
            else -> 2.0
        }

        val healthScore = (mtfScore + adxScore + emaScore + momScore).toInt().coerceIn(0, 100)

        val momState = when {
            momentumAligned && !momentumFading -> "Healthy Expansion"
            momentumAligned && momentumFading -> "Momentum Slowing"
            !momentumAligned && momentumFading -> "Opposing Pressure"
            else -> "Consolidating"
        }

        val summary = "Trend Health $healthScore/100 • ADX ${String.format(Locale.US, "%.1f", context.adx14)} • $momState ($alignedMtfCount/${mtfList.size} TFs aligned)"

        return TrendHealthSnapshot(
            trendStrengthScore = healthScore,
            adx14 = context.adx14,
            emaAlignmentAligned = emaAligned,
            momentumState = momState,
            volatilityRegime = context.volatilityCondition,
            timeframeConditions = mtfList,
            summary = summary
        )
    }
}

object EarlyReversalExitAnalyzer {

    fun evaluate(
        position: ExchangePositionSnapshot,
        context: PositionMarketContext,
        trendHealth: TrendHealthSnapshot,
        structuralInvalidationPrice: Double?
    ): ReversalExitAssessment {
        val isShort = position.side.isShort
        val price = position.effectiveMarketPrice
        val rev = context.reversalAnalysis
        val adaptive = context.adaptiveReport
        val lifecycle = adaptive?.lifecycleReport

        val opposingReversalDir = if (!isShort) ReversalDirection.BEARISH_REVERSAL else ReversalDirection.BULLISH_REVERSAL

        val revRiskAgainstPosition = if (rev != null) {
            val opposingExhaustion = if (!isShort) rev.isBullishExhaustion || rev.reversalDirection == opposingReversalDir
            else rev.isBearishExhaustion || rev.reversalDirection == opposingReversalDir

            val dirScore = if (!isShort) rev.bearishReversalScore else rev.bullishReversalScore
            if (opposingExhaustion) maxOf(rev.reversalRiskScore, dirScore) else dirScore
        } else 0

        val structuralBreached = structuralInvalidationPrice != null && structuralInvalidationPrice > 0.0 && (
            (!isShort && price <= structuralInvalidationPrice) ||
                (isShort && price >= structuralInvalidationPrice)
            )

        val revInvalidatedByEngine = rev != null && rev.invalidationTriggered &&
            (rev.reversalDirection == opposingReversalDir || rev.reversalDirection == ReversalDirection.NONE)

        val confirmedOpposingReversal = (rev != null &&
            rev.confirmedReversal &&
            (rev.reversalDirection == opposingReversalDir ||
                (!isShort && rev.isBullishExhaustion) ||
                (isShort && rev.isBearishExhaustion))) ||
            (lifecycle != null &&
                (lifecycle.reversalState == ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL ||
                    lifecycle.reversalState == ReversalProgressionState.NEW_TREND_ESTABLISHED) &&
                lifecycle.reversalDirection == opposingReversalDir)

        val earlyReversalWarning = (rev != null &&
            (rev.lifecycleState == ReversalLifecycleState.EARLY_WARNING ||
                rev.lifecycleState == ReversalLifecycleState.REVERSAL_DEVELOPING) &&
            (rev.reversalDirection == opposingReversalDir || revRiskAgainstPosition >= 50)) ||
            (lifecycle != null &&
                (lifecycle.reversalState == ReversalProgressionState.EARLY_EXHAUSTION_WARNING ||
                    lifecycle.reversalState == ReversalProgressionState.DEVELOPING_REVERSAL) &&
                lifecycle.reversalDirection == opposingReversalDir) ||
            revRiskAgainstPosition >= 55

        val signals = mutableListOf<String>()
        if (structuralBreached && structuralInvalidationPrice != null) {
            signals += "Price crossed structural invalidation (${String.format(Locale.US, "%.2f", structuralInvalidationPrice)})"
        }
        if (revInvalidatedByEngine) {
            rev.invalidationReason?.takeIf { it.isNotBlank() }?.let { signals += it }
        }
        if (confirmedOpposingReversal) {
            signals += "Opposing structural reversal confirmed against ${position.side.label}"
        }
        if (rev != null && revRiskAgainstPosition >= 45) {
            signals += rev.exhaustionFactors.filter { it.isTriggered }.take(2).joinToString("; ") { it.factorName }
                .ifBlank { "Reversal risk score $revRiskAgainstPosition/100" }
        }
        if (lifecycle?.hasChochShift == true && lifecycle.reversalDirection == opposingReversalDir) {
            signals += "Opposing CHoCH detected on trend lifecycle"
        }
        if (trendHealth.momentumState == "Momentum Slowing" || trendHealth.momentumState == "Opposing Pressure") {
            signals += trendHealth.momentumState
        }
        if (context.trendLifecycleStage == TrendLifecycleStage.EXHAUSTED_TREND) {
            signals += "Trend lifecycle reached Exhausted stage"
        }

        val tier = when {
            structuralBreached || revInvalidatedByEngine -> ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED
            confirmedOpposingReversal || revRiskAgainstPosition >= 78 -> ReversalExitTier.REVERSAL_CONFIRMED
            earlyReversalWarning -> ReversalExitTier.EARLY_REVERSAL_WARNING
            trendHealth.momentumState == "Momentum Slowing" ||
                trendHealth.momentumState == "Opposing Pressure" ||
                revRiskAgainstPosition >= 35 -> ReversalExitTier.MOMENTUM_WEAKENING
            else -> ReversalExitTier.NORMAL_PULLBACK
        }

        val combinedRiskScore = maxOf(
            revRiskAgainstPosition,
            when (tier) {
                ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED -> 92
                ReversalExitTier.REVERSAL_CONFIRMED -> 80
                ReversalExitTier.EARLY_REVERSAL_WARNING -> 60
                ReversalExitTier.MOMENTUM_WEAKENING -> 38
                ReversalExitTier.NORMAL_PULLBACK -> 15
            }
        ).coerceIn(0, 100)

        val summary = when (tier) {
            ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED ->
                "Original ${position.side.label} thesis invalidated by structure/reversal shift."
            ReversalExitTier.REVERSAL_CONFIRMED ->
                "Confirmed opposing reversal pressure against ${position.side.label} (${combinedRiskScore}/100)."
            ReversalExitTier.EARLY_REVERSAL_WARNING ->
                "Early reversal warning developing; tighten protection or scale out."
            ReversalExitTier.MOMENTUM_WEAKENING ->
                "Momentum slowing on LTF, though primary structure remains intact."
            ReversalExitTier.NORMAL_PULLBACK ->
                "Healthy pullback inside intact trend (${trendHealth.trendStrengthScore}/100 health)."
        }

        return ReversalExitAssessment(
            tier = tier,
            reversalRiskScore = combinedRiskScore,
            againstPosition = tier.severityRank >= ReversalExitTier.EARLY_REVERSAL_WARNING.severityRank,
            signalsDetected = signals.distinct().filter { it.isNotBlank() },
            invalidationPrice = structuralInvalidationPrice,
            summary = summary
        )
    }
}
