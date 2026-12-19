package com.example.profitmanagement

import com.example.model.BreakEvenAdvice
import com.example.model.ExchangePositionSnapshot
import com.example.model.GivebackAction
import com.example.model.PositionMarketContext
import com.example.model.ProfitGivebackAssessment
import com.example.model.ProfitMetricsBreakdown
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
 * Adaptive Profit Giveback Prevention Engine.
 *
 * Tracks persisted Max Achieved ROI, peak unrealized PnL, peak price, and peak timestamp.
 * Computes ROI giveback & percentage giveback relative to peak, modulated dynamically by ATR,
 * ADX, trend lifecycle stage, momentum, MTF alignment, candle/reversal structure, and S/R walls.
 *
 * INVARIANT: ROI giveback alone NEVER forces a full position exit. Full exit is reserved for
 * confirmed structural reversal or trade thesis invalidation.
 */
object ProfitGivebackPreventionEngine {

    data class PeakProfitState(
        val maxAchievedRoiPct: Double,
        val peakUnrealizedPnlUsd: Double,
        val peakPrice: Double,
        val peakTimestampMillis: Long
    )

    fun updatePeakState(
        position: ExchangePositionSnapshot,
        metrics: ProfitMetricsBreakdown,
        previousMaxRoiPct: Double,
        previousPeakPnlUsd: Double,
        previousPeakPrice: Double,
        previousPeakTimestampMillis: Long,
        nowMillis: Long
    ): PeakProfitState {
        val price = position.effectiveMarketPrice
        val currentRoi = metrics.netRoePct
        val currentPnl = metrics.estimatedNetUnrealizedPnlUsd

        val newMaxRoi = if (currentRoi.isFinite()) {
            maxOf(previousMaxRoiPct.takeIf { it.isFinite() } ?: Double.NEGATIVE_INFINITY, currentRoi)
                .takeIf { it.isFinite() } ?: currentRoi
        } else previousMaxRoiPct

        val isNewRoiPeak = currentRoi.isFinite() && currentRoi > (previousMaxRoiPct.takeIf { it.isFinite() } ?: Double.NEGATIVE_INFINITY)
        val newPeakPnl = if (currentPnl.isFinite()) {
            maxOf(previousPeakPnlUsd.takeIf { it.isFinite() } ?: Double.NEGATIVE_INFINITY, currentPnl)
                .takeIf { it.isFinite() } ?: currentPnl
        } else previousPeakPnlUsd

        val validPrevPrice = previousPeakPrice.takeIf { it.isFinite() && it > 0.0 } ?: position.avgEntryPrice
        val newPeakPrice = if (!position.side.isShort) {
            maxOf(validPrevPrice, price)
        } else {
            minOf(validPrevPrice, price)
        }

        val ts = when {
            isNewRoiPeak && nowMillis > 0L -> nowMillis
            previousPeakTimestampMillis > 0L -> previousPeakTimestampMillis
            nowMillis > 0L -> nowMillis
            else -> position.createdTimeMillis
        }

        return PeakProfitState(
            maxAchievedRoiPct = newMaxRoi.coerceAtLeast(0.0),
            peakUnrealizedPnlUsd = newPeakPnl,
            peakPrice = newPeakPrice,
            peakTimestampMillis = ts
        )
    }

    fun evaluate(
        position: ExchangePositionSnapshot,
        context: PositionMarketContext,
        metrics: ProfitMetricsBreakdown,
        peakState: PeakProfitState,
        trendHealth: TrendHealthSnapshot,
        reversalAssessment: ReversalExitAssessment,
        structuralProtection: StructuralProtectionAssessment,
        breakEvenAdvice: BreakEvenAdvice,
        trailingStopAdvice: TrailingStopAdvice
    ): ProfitGivebackAssessment {
        val currentRoi = metrics.netRoePct
        val maxRoi = maxOf(peakState.maxAchievedRoiPct, currentRoi, 0.0)
        val givebackRoi = if (maxRoi > currentRoi) (maxRoi - currentRoi).coerceAtLeast(0.0) else 0.0
        val givebackRatio = if (maxRoi > 0.0) {
            ((givebackRoi / maxRoi) * 100.0).coerceIn(0.0, 200.0)
        } else {
            0.0
        }

        val price = position.effectiveMarketPrice.coerceAtLeast(1e-9)
        val atr = context.atr14.takeIf { it.isFinite() && it > 0.0 } ?: (price * 0.01)
        val atrPct = (atr / price) * 100.0
        val leveragedAtrRoi = atrPct * position.leverage.coerceAtLeast(1.0)
        val totalMtf = trendHealth.timeframeConditions.size.coerceAtLeast(1)
        val alignedMtfRatio = trendHealth.timeframeConditions.count { it.isAlignedWithPosition }.toDouble() / totalMtf

        val wallDistAtr = structuralProtection.nearestOpposingLiquidityWall?.let { wall ->
            val signed = if (!position.side.isShort) wall - price else price - wall
            if (signed >= -atr * 0.15) abs(signed) / atr else Double.POSITIVE_INFINITY
        } ?: Double.POSITIVE_INFINITY

        // Adaptive pullback ratio tolerance (in % of max achieved ROI)
        var toleranceRatioPct = 28.0
        if (trendHealth.trendStrengthScore >= 72 && trendHealth.emaAlignmentAligned && alignedMtfRatio >= 0.7) {
            toleranceRatioPct += 8.0 // healthy strong trends need breathing room for normal pullbacks
        } else if (trendHealth.trendStrengthScore < 50 || alignedMtfRatio < 0.5) {
            toleranceRatioPct -= 6.0
        }
        if (context.volatilityCondition.contains("High", ignoreCase = true) || atrPct >= 1.5) {
            toleranceRatioPct += 5.0
        }
        if (context.adx14 >= 28.0 && trendHealth.momentumState == "Healthy Expansion") {
            toleranceRatioPct += 4.0
        } else if (context.adx14 < 18.0 || trendHealth.momentumState != "Healthy Expansion") {
            toleranceRatioPct -= 4.0
        }
        if (context.trendLifecycleStage == TrendLifecycleStage.MATURE_TREND ||
            context.trendLifecycleStage == TrendLifecycleStage.EXHAUSTED_TREND ||
            context.trendLifecycleStage == TrendLifecycleStage.TREND_EXHAUSTION
        ) {
            toleranceRatioPct -= 5.0
        }
        if (reversalAssessment.tier.severityRank >= ReversalExitTier.MOMENTUM_WEAKENING.severityRank) {
            toleranceRatioPct -= 5.0
        }
        if (wallDistAtr <= 0.75) {
            toleranceRatioPct -= 4.0
        }
        // Higher ROI cushions tighten ratio slightly to protect meaningful multi-R gains
        if (maxRoi >= 150.0) {
            toleranceRatioPct -= 4.0
        } else if (maxRoi >= 80.0) {
            toleranceRatioPct -= 2.0
        }
        toleranceRatioPct = toleranceRatioPct.coerceIn(16.0, 42.0)

        val toleranceRoiPct = maxOf(
            maxRoi * (toleranceRatioPct / 100.0),
            (leveragedAtrRoi * 1.15).coerceIn(6.0, 40.0)
        )

        val isEarlyProfit = maxRoi < 15.0
        val givebackExceeded = !isEarlyProfit &&
            (givebackRatio >= toleranceRatioPct || givebackRoi >= toleranceRoiPct)

        val severityRatio = if (toleranceRatioPct > 0.0) (givebackRatio / toleranceRatioPct) else 0.0
        val riskScore = when {
            isEarlyProfit -> (givebackRatio * 0.25).roundToInt().coerceIn(0, 30)
            else -> {
                val base = (severityRatio * 55.0).roundToInt()
                val revAdd = (reversalAssessment.reversalRiskScore * 0.35).roundToInt()
                val unprotAdd = if (!breakEvenAdvice.isAlreadyProtectedAtBreakEven && maxRoi >= 25.0) 12 else 0
                (base + revAdd + unprotAdd).coerceIn(0, 100)
            }
        }

        val strongConfirmedReversal = reversalAssessment.tier == ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED ||
            (reversalAssessment.tier == ReversalExitTier.REVERSAL_CONFIRMED &&
                (reversalAssessment.reversalRiskScore >= 72 || givebackExceeded))

        val unprotectedSl = breakEvenAdvice.currentExchangeSl == null
        val meaningfulWeakness = reversalAssessment.tier.severityRank >= ReversalExitTier.MOMENTUM_WEAKENING.severityRank ||
            !trendHealth.emaAlignmentAligned ||
            alignedMtfRatio < 0.6 ||
            wallDistAtr <= 0.65

        var suggestedPartialPct: Double? = null
        val action = when {
            // Only recommend closing remaining position when STRUCTURAL reversal/invalidation confirms — NEVER on ROI giveback alone
            strongConfirmedReversal -> GivebackAction.CLOSE_REMAINING_POSITION

            isEarlyProfit -> {
                if (unprotectedSl && currentRoi >= 10.0 && metrics.currentRMultiple >= 0.8) {
                    GivebackAction.PROTECT_PROFIT
                } else {
                    GivebackAction.HOLD
                }
            }

            givebackExceeded && !breakEvenAdvice.isAlreadyProtectedAtBreakEven && breakEvenAdvice.isEligibleByProfit ->
                GivebackAction.MOVE_TO_BREAK_EVEN

            givebackExceeded && currentRoi > 0.0 && maxRoi >= 30.0 &&
                (meaningfulWeakness || givebackRatio >= toleranceRatioPct * 1.25) -> {
                suggestedPartialPct = when {
                    maxRoi >= 150.0 && reversalAssessment.tier == ReversalExitTier.EARLY_REVERSAL_WARNING -> 40.0
                    reversalAssessment.tier.severityRank >= ReversalExitTier.EARLY_REVERSAL_WARNING.severityRank -> 40.0
                    meaningfulWeakness -> 30.0
                    else -> 25.0
                }
                GivebackAction.PARTIAL_BOOKING
            }

            givebackExceeded && trailingStopAdvice.shouldTightenExchangeSl ->
                GivebackAction.TIGHTEN_TRAILING_STOP

            givebackExceeded || (maxRoi >= 25.0 && (unprotectedSl || breakEvenAdvice.isTriggered)) -> {
                when {
                    breakEvenAdvice.isTriggered -> GivebackAction.MOVE_TO_BREAK_EVEN
                    trailingStopAdvice.shouldTightenExchangeSl -> GivebackAction.TIGHTEN_TRAILING_STOP
                    else -> GivebackAction.PROTECT_PROFIT
                }
            }

            maxRoi >= 50.0 && givebackRatio >= toleranceRatioPct * 0.72 && trailingStopAdvice.shouldTightenExchangeSl ->
                GivebackAction.TIGHTEN_TRAILING_STOP

            else -> GivebackAction.HOLD
        }

        val rationale = when (action) {
            GivebackAction.CLOSE_REMAINING_POSITION ->
                "Peak ${formatPct(maxRoi)} ROI pulled back ${formatPct(givebackRoi)} (${formatPct(givebackRatio)}% giveback) alongside confirmed opposing reversal/structural invalidation."
            GivebackAction.PARTIAL_BOOKING ->
                "Peak ${formatPct(maxRoi)} ROI retracted by ${formatPct(givebackRoi)} (${formatPct(givebackRatio)}% vs ${formatPct(toleranceRatioPct)}% adaptive limit) with weakening structure — book ~${suggestedPartialPct?.toInt() ?: 30}% partial profit to lock gains."
            GivebackAction.MOVE_TO_BREAK_EVEN ->
                "ROI retraced from ${formatPct(maxRoi)} peak to ${formatPct(currentRoi)} without fee-aware break-even protection — confirm moving SL to ${BreakEvenGuidanceEngine.run { "%.4f".format(Locale.US, breakEvenAdvice.proposedSlPrice) }}."
            GivebackAction.TIGHTEN_TRAILING_STOP ->
                "Giveback reached ${formatPct(givebackRatio)}% from ${formatPct(maxRoi)} peak; trend remains valid — tighten trailing SL monotonically rather than exiting."
            GivebackAction.PROTECT_PROFIT ->
                "Reached ${formatPct(maxRoi)} peak ROI (${formatPct(givebackRatio)}% pullback); verify stop-loss protection is in place."
            GivebackAction.HOLD ->
                if (isEarlyProfit) {
                    "Early profit tracking (${formatPct(currentRoi)} ROI); giveback monitoring active above 15% ROI."
                } else {
                    "Current pullback (${formatPct(givebackRatio)}% from ${formatPct(maxRoi)} peak) sits safely inside ${formatPct(toleranceRatioPct)}% adaptive tolerance."
                }
        }

        return ProfitGivebackAssessment(
            maxAchievedRoiPct = maxRoi,
            currentRoiPct = currentRoi,
            givebackRoiPct = givebackRoi,
            givebackRatioPct = givebackRatio,
            peakUnrealizedPnlUsd = peakState.peakUnrealizedPnlUsd,
            peakPrice = peakState.peakPrice,
            peakTimestampMillis = peakState.peakTimestampMillis,
            adaptiveToleranceRoiPct = toleranceRoiPct,
            adaptiveToleranceRatioPct = toleranceRatioPct,
            givebackRiskScore = riskScore,
            recommendedAction = action,
            suggestedPartialPct = suggestedPartialPct,
            isEarlyProfitPhase = isEarlyProfit,
            rationale = rationale
        )
    }

    private fun formatPct(value: Double): String = "${String.format(Locale.US, "%.1f", value)}%"
}
