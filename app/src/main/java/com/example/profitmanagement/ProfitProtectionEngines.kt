package com.example.profitmanagement

import com.example.analysis.RiskManagementEngine
import com.example.model.BreakEvenAdvice
import com.example.model.ExchangePositionSnapshot
import com.example.model.PositionMarketContext
import com.example.model.ProfitMetricsBreakdown
import com.example.model.StructuralProtectionAssessment
import com.example.model.TrailingStopAdvice
import com.example.model.TrailingStopType
import java.util.Locale
import kotlin.math.abs

/**
 * Component F: BreakEvenGuidanceEngine
 * Component G: AdaptiveTrailingStopAdvisor
 * Component J: StructuralProfitProtectionEngine
 *
 * Strictly advisory (MODE A). Separates currentExchangeSl, lastSuggestedSl, and newSuggestedSl,
 * computes fee/slippage/funding-aware break-even, and enforces monotonic trailing protection.
 */
object BreakEvenGuidanceEngine {

    fun evaluate(
        position: ExchangePositionSnapshot,
        metrics: ProfitMetricsBreakdown,
        takerFeeRatePct: Double,
        slippagePct: Double,
        fundingRatePer8hPct: Double,
        elapsedFundingIntervals: Int,
        breakEvenTriggerR: Double = 1.0
    ): BreakEvenAdvice {
        val isShort = position.side.isShort
        val rawEntry = position.avgEntryPrice
        val roundTripPct = (2.0 * takerFeeRatePct.coerceAtLeast(0.0)) + slippagePct.coerceAtLeast(0.0)
        val fundingBufferPct = fundingRatePer8hPct.coerceAtLeast(0.0) * elapsedFundingIntervals.coerceAtLeast(0)
        val totalCostPct = roundTripPct + fundingBufferPct

        // Compute fee+slippage+funding-aware net break-even price (never equal to raw entry if cost > 0)
        val effectiveCostRatio = (totalCostPct.coerceAtLeast(0.0)) / 100.0
        val minPositiveFloorRatio = maxOf(effectiveCostRatio, 0.0002) // ensures strictly net-positive when costs apply
        val netBreakEvenPrice = if (!isShort) {
            rawEntry * (1.0 + minPositiveFloorRatio)
        } else {
            rawEntry * (1.0 - minPositiveFloorRatio)
        }

        val currentExSl = position.exchangeStopLoss
        val alreadyProtected = if (currentExSl != null && currentExSl > 0.0) {
            if (!isShort) currentExSl >= netBreakEvenPrice else currentExSl <= netBreakEvenPrice
        } else {
            false
        }

        val isEligibleByProfit = metrics.currentRMultiple >= breakEvenTriggerR
        val currentPrice = position.effectiveMarketPrice
        val marketSupportsStop = if (!isShort) currentPrice > netBreakEvenPrice else currentPrice < netBreakEvenPrice
        val triggered = isEligibleByProfit && marketSupportsStop && !alreadyProtected

        val rationale = when {
            alreadyProtected -> "Exchange SL already protects net break-even (${formatNum(netBreakEvenPrice)})."
            triggered -> "Position is +${String.format(Locale.US, "%.2f", metrics.currentRMultiple)}R; moving SL to ${formatNum(netBreakEvenPrice)} covers ${String.format(Locale.US, "%.3f", totalCostPct)}% round-trip fees, slippage & funding."
            isEligibleByProfit && !marketSupportsStop -> "Price near fee-aware break-even (${formatNum(netBreakEvenPrice)}); wait for clean buffer before tightening SL."
            else -> "Fee-aware net break-even sits at ${formatNum(netBreakEvenPrice)} (+${String.format(Locale.US, "%.3f", totalCostPct)}% costs above raw entry ${formatNum(rawEntry)})."
        }

        return BreakEvenAdvice(
            rawEntryPrice = rawEntry,
            netBreakEvenPrice = netBreakEvenPrice,
            isEligibleByProfit = isEligibleByProfit,
            isTriggered = triggered,
            currentExchangeSl = currentExSl,
            isAlreadyProtectedAtBreakEven = alreadyProtected,
            totalRoundTripCostPct = roundTripPct,
            fundingBufferPct = fundingBufferPct,
            rationale = rationale
        )
    }

    private fun formatNum(value: Double): String {
        return when {
            abs(value) >= 1000.0 -> String.format(Locale.US, "%.2f", value)
            abs(value) >= 1.0 -> String.format(Locale.US, "%.4f", value)
            else -> String.format(Locale.US, "%.6f", value)
        }
    }
}

object StructuralProfitProtectionEngine {

    fun assess(
        position: ExchangePositionSnapshot,
        context: PositionMarketContext
    ): StructuralProtectionAssessment {
        val isShort = position.side.isShort
        val currentPrice = position.effectiveMarketPrice
        val atr = context.atr14.takeIf { it.isFinite() && it > 0.0 } ?: (currentPrice * 0.01)

        val supportFloor = (context.supportLevels + context.swingLows)
            .filter { it.isFinite() && it > 0.0 && it < currentPrice }
            .maxOrNull()
        val resistanceCeiling = (context.resistanceLevels + context.swingHighs)
            .filter { it.isFinite() && it > 0.0 && it > currentPrice }
            .minOrNull()

        val opposingWall = if (!isShort) {
            (context.liquidityPoolWalls + context.resistanceLevels)
                .filter { it.isFinite() && it > currentPrice }
                .minOrNull()
        } else {
            (context.liquidityPoolWalls + context.supportLevels)
                .filter { it.isFinite() && it < currentPrice }
                .maxOrNull()
        }

        val reversalInv = context.reversalAnalysis?.invalidationPrice?.takeIf { it.isFinite() && it > 0.0 }
        val structuralInvalidation = if (!isShort) {
            reversalInv?.takeIf { it < currentPrice }
                ?: supportFloor?.let { it - (atr * 0.25) }
        } else {
            reversalInv?.takeIf { it > currentPrice }
                ?: resistanceCeiling?.let { it + (atr * 0.25) }
        }

        val safeAnchor = if (!isShort) {
            supportFloor?.let { it - (atr * 0.20) }
        } else {
            resistanceCeiling?.let { it + (atr * 0.20) }
        }

        val invReason = when {
            structuralInvalidation == null -> "No clean structural invalidation anchor identified yet."
            !isShort -> "Break below structural support ${String.format(Locale.US, "%.2f", structuralInvalidation)} invalidates bullish continuation."
            else -> "Break above structural resistance ${String.format(Locale.US, "%.2f", structuralInvalidation)} invalidates bearish continuation."
        }

        val summary = buildString {
            append(invReason)
            if (opposingWall != null) {
                val distPct = abs(opposingWall - currentPrice) / currentPrice.coerceAtLeast(1e-9) * 100.0
                append(" Opposing liquidity wall ${String.format(Locale.US, "%.2f", distPct)}% away.")
            }
        }

        return StructuralProtectionAssessment(
            structuralInvalidationPrice = structuralInvalidation,
            structuralInvalidationReason = invReason,
            nearestOpposingLiquidityWall = opposingWall,
            structuralSupportFloor = supportFloor,
            structuralResistanceCeiling = resistanceCeiling,
            safeStopAnchor = safeAnchor,
            riskSummary = summary
        )
    }
}

object AdaptiveTrailingStopAdvisor {

    /**
     * Evaluates monotonic trailing protection while keeping:
     * - currentExchangeSl (what Bybit actually has on the exchange)
     * - lastSuggestedSl (prior AI recommendation)
     * - newSuggestedSl (updated monotonic AI recommendation)
     * strictly separate and clearly reported.
     */
    fun evaluate(
        position: ExchangePositionSnapshot,
        context: PositionMarketContext,
        metrics: ProfitMetricsBreakdown,
        breakEvenAdvice: BreakEvenAdvice,
        structuralProtection: StructuralProtectionAssessment,
        lastSuggestedSl: Double?,
        peakFavorablePrice: Double,
        atrMultiplier: Double = 2.0,
        profitLockTriggerR: Double = 1.5,
        profitLockFloorPct: Double = 50.0
    ): TrailingStopAdvice {
        val isShort = position.side.isShort
        val currentPrice = position.effectiveMarketPrice
        val entry = position.avgEntryPrice
        val currentExchangeSl = position.exchangeStopLoss?.takeIf { it.isFinite() && it > 0.0 }
        val atr = context.atr14.takeIf { it.isFinite() && it > 0.0 } ?: (currentPrice * 0.01)

        // Baseline protective floor starts from lastSuggestedSl, currentExchangeSl, or structural fallback
        val baselineSl = if (!isShort) {
            listOfNotNull(
                lastSuggestedSl,
                currentExchangeSl?.takeIf { it < currentPrice }
            ).maxOrNull() ?: (entry - metrics.initialRiskPerUnit)
        } else {
            listOfNotNull(
                lastSuggestedSl,
                currentExchangeSl?.takeIf { it > currentPrice }
            ).minOrNull() ?: (entry + metrics.initialRiskPerUnit)
        }

        val candidates = mutableListOf<Pair<Double, String>>()

        if (breakEvenAdvice.isEligibleByProfit) {
            val bePrice = breakEvenAdvice.netBreakEvenPrice
            if ((!isShort && bePrice < currentPrice) || (isShort && bePrice > currentPrice)) {
                candidates += bePrice to "Fee-Aware Net Break-Even"
            }
        }

        if (metrics.currentRMultiple >= 1.2) {
            val swingAnchor = if (!isShort) structuralProtection.structuralSupportFloor else structuralProtection.structuralResistanceCeiling
            val smartOutcome = RiskManagementEngine.calculateSmartTrailingStopLoss(
                isShort = isShort,
                currentPrice = currentPrice,
                currentStopLoss = baselineSl,
                entryPrice = entry,
                atr = atr,
                atrMultiplier = atrMultiplier,
                trailingType = TrailingStopType.ATR_AND_SWING,
                swingAnchor = swingAnchor,
                structuralObstacle = structuralProtection.safeStopAnchor
            )
            if (smartOutcome.isTightened) {
                candidates += smartOutcome.newStopLoss to smartOutcome.reason
            }
        }

        if (metrics.currentRMultiple >= profitLockTriggerR) {
            val floorOutcome = RiskManagementEngine.calculateProfitLockFloor(
                isShort = isShort,
                entryPrice = entry,
                currentStopLoss = baselineSl,
                peakPrice = peakFavorablePrice,
                initialRisk = metrics.initialRiskPerUnit,
                triggerR = profitLockTriggerR,
                floorPct = profitLockFloorPct
            )
            if (floorOutcome.isTightened) {
                candidates += floorOutcome.newStopLoss to floorOutcome.reason
            }
        }

        val bestCandidate = if (!isShort) {
            candidates.filter { it.first < currentPrice - (atr * 0.15) }.maxByOrNull { it.first }
        } else {
            candidates.filter { it.first > currentPrice + (atr * 0.15) }.minByOrNull { it.first }
        }

        // Strict Monotonic Guard against lastSuggestedSl
        val newSuggestedSl: Double?
        val anchorLabel: String
        if (bestCandidate != null) {
            val candPrice = bestCandidate.first
            val violatesMonotonic = if (lastSuggestedSl != null) {
                if (!isShort) candPrice < lastSuggestedSl else candPrice > lastSuggestedSl
            } else false

            if (violatesMonotonic) {
                newSuggestedSl = lastSuggestedSl
                anchorLabel = "Monotonic Protected Floor Preserved"
            } else if (!isShort && candPrice > (lastSuggestedSl ?: Double.NEGATIVE_INFINITY)) {
                newSuggestedSl = candPrice
                anchorLabel = bestCandidate.second
            } else if (isShort && candPrice < (lastSuggestedSl ?: Double.POSITIVE_INFINITY)) {
                newSuggestedSl = candPrice
                anchorLabel = bestCandidate.second
            } else {
                newSuggestedSl = lastSuggestedSl
                anchorLabel = "Existing AI Protected Floor"
            }
        } else {
            newSuggestedSl = lastSuggestedSl
            anchorLabel = if (lastSuggestedSl != null) "Existing AI Protected Floor" else "Initial Structural Risk Floor"
        }

        val effectiveStopFloor = newSuggestedSl ?: currentExchangeSl

        val shouldTightenExchangeSl = if (newSuggestedSl != null) {
            when {
                currentExchangeSl == null -> true
                !isShort -> newSuggestedSl > currentExchangeSl + (atr * 0.05)
                else -> newSuggestedSl < currentExchangeSl - (atr * 0.05)
            }
        } else false

        val slRiskWarning = when {
            currentExchangeSl == null ->
                "No Stop Loss detected on exchange! Set protective SL manually on Bybit."
            !isShort && currentExchangeSl >= currentPrice ->
                "Exchange SL sits above current price; verify order status on Bybit."
            isShort && currentExchangeSl <= currentPrice ->
                "Exchange SL sits below current price; verify order status on Bybit."
            newSuggestedSl != null && ((!isShort && currentExchangeSl < newSuggestedSl - atr * 0.15) ||
                (isShort && currentExchangeSl > newSuggestedSl + atr * 0.15)) ->
                "Exchange SL (${String.format(Locale.US, "%.2f", currentExchangeSl)}) is looser than AI suggested protected level (${String.format(Locale.US, "%.2f", newSuggestedSl)})."
            else -> null
        }

        val estProtectedProfitUsd = newSuggestedSl?.let { sl ->
            val rawDiff = if (!isShort) sl - entry else entry - sl
            val estFeeSlip = (entry + sl) * (breakEvenAdvice.totalRoundTripCostPct / 200.0)
            (rawDiff - estFeeSlip) * position.size
        }

        val rationale = when {
            newSuggestedSl == null ->
                "Position at ${String.format(Locale.US, "%.2f", metrics.currentRMultiple)}R; keep standard initial stop below structure until >= ${profitLockTriggerR}R or BE trigger."
            shouldTightenExchangeSl ->
                "Consider tightening Bybit SL manually to ${String.format(Locale.US, "%.2f", newSuggestedSl)} ($anchorLabel)."
            else ->
                "Protected stop floor remains at ${String.format(Locale.US, "%.2f", newSuggestedSl)} (monotonic invariant preserved)."
        }

        return TrailingStopAdvice(
            currentExchangeSl = currentExchangeSl,
            lastSuggestedSl = lastSuggestedSl,
            newSuggestedSl = newSuggestedSl,
            effectiveStopFloor = effectiveStopFloor,
            shouldTightenExchangeSl = shouldTightenExchangeSl,
            monotonicPreserved = true,
            structuralAnchorLabel = anchorLabel,
            estProtectedNetProfitUsd = estProtectedProfitUsd,
            slRiskWarning = slRiskWarning,
            rationale = rationale
        )
    }
}
