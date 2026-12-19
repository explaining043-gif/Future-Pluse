package com.example.profitmanagement

import com.example.analysis.RiskManagementEngine
import com.example.model.BreakEvenAdvice
import com.example.model.BreakEvenTier
import com.example.model.ExchangePositionSnapshot
import com.example.model.InstrumentTradingRules
import com.example.model.PositionMarketContext
import com.example.model.ProfitMetricsBreakdown
import com.example.model.StructuralProtectionAssessment
import com.example.model.TrailingStopAdvice
import com.example.model.TrailingStopType
import java.util.Locale
import kotlin.math.abs

/**
 * Component F: BreakEvenGuidanceEngine (3-tier distinction + fee-aware + user confirmation gated)
 * Component G: AdaptiveTrailingStopAdvisor (ATR / Swing / Hybrid selection + tick rounding + monotonic)
 * Component J: StructuralProfitProtectionEngine
 */
object BreakEvenGuidanceEngine {

    fun evaluate(
        position: ExchangePositionSnapshot,
        metrics: ProfitMetricsBreakdown,
        takerFeeRatePct: Double,
        slippagePct: Double,
        fundingRatePer8hPct: Double,
        elapsedFundingIntervals: Int,
        breakEvenTriggerR: Double = 1.0,
        tp1Completed: Boolean = false,
        atr14: Double = 0.0,
        instrumentRules: InstrumentTradingRules? = null
    ): BreakEvenAdvice {
        val isShort = position.side.isShort
        val rawEntry = position.avgEntryPrice
        val roundTripPct = (2.0 * takerFeeRatePct.coerceAtLeast(0.0)) + slippagePct.coerceAtLeast(0.0)
        val fundingBufferPct = fundingRatePer8hPct.coerceAtLeast(0.0) * elapsedFundingIntervals.coerceAtLeast(0)
        val totalCostPct = roundTripPct + fundingBufferPct

        // 1. Fee-aware net break-even covers entry fee + exit fee + exit slippage + accrued funding
        val effectiveCostRatio = totalCostPct.coerceAtLeast(0.0) / 100.0
        val minPositiveRatio = maxOf(effectiveCostRatio, 0.0002)
        val rawNetBe = if (!isShort) {
            rawEntry * (1.0 + minPositiveRatio)
        } else {
            rawEntry * (1.0 - minPositiveRatio)
        }
        val tick = instrumentRules?.tickSize ?: 0.0
        val netBreakEvenPrice = if (tick > 0.0) {
            val rounded = ExchangePrecisionHelper.roundPriceToTick(rawNetBe, tick, isShort)
            when {
                !isShort && rounded < rawNetBe -> rounded + tick
                isShort && rounded > rawNetBe -> (rounded - tick).coerceAtLeast(tick)
                !isShort && rounded <= rawEntry -> rounded + tick
                isShort && rounded >= rawEntry -> (rounded - tick).coerceAtLeast(tick)
                else -> rounded
            }
        } else rawNetBe

        // 2. Profit-lock stop (locks a small net cushion above net BE once >= 1.5R or post-TP1 expansion)
        val profitLockRatio = minPositiveRatio + 0.0025
        val rawProfitLock = if (!isShort) rawEntry * (1.0 + profitLockRatio) else rawEntry * (1.0 - profitLockRatio)
        val profitLockPrice = if (metrics.currentRMultiple >= 1.5 || (tp1Completed && metrics.currentRMultiple >= 1.2)) {
            if (tick > 0.0) {
                val rounded = ExchangePrecisionHelper.roundPriceToTick(rawProfitLock, tick, isShort)
                when {
                    !isShort && rounded < rawProfitLock -> rounded + tick
                    isShort && rounded > rawProfitLock -> (rounded - tick).coerceAtLeast(tick)
                    else -> rounded
                }
            } else rawProfitLock
        } else null

        val currentPrice = position.effectiveMarketPrice
        val safeBuffer = maxOf(atr14 * 0.15, rawEntry * 0.0008)
        val proposedSlPrice = if (profitLockPrice != null &&
            ((!isShort && currentPrice > profitLockPrice + safeBuffer) ||
                (isShort && currentPrice < profitLockPrice - safeBuffer))
        ) {
            profitLockPrice
        } else {
            netBreakEvenPrice
        }

        val currentExSl = position.exchangeStopLoss?.takeIf { it.isFinite() && it > 0.0 }
        val alreadyProtected = if (currentExSl != null && currentExSl > 0.0) {
            if (!isShort) currentExSl >= netBreakEvenPrice else currentExSl <= netBreakEvenPrice
        } else {
            false
        }
        val onlyEntryPriceProtected = currentExSl != null && !alreadyProtected && (
            (!isShort && currentExSl >= rawEntry) || (isShort && currentExSl <= rawEntry)
            )

        val tier = when {
            alreadyProtected && profitLockPrice != null &&
                ((!isShort && (currentExSl ?: 0.0) >= profitLockPrice) ||
                    (isShort && (currentExSl ?: Double.MAX_VALUE) <= profitLockPrice)) -> BreakEvenTier.PROFIT_LOCK_STOP
            alreadyProtected -> BreakEvenTier.FEE_AWARE_NET
            onlyEntryPriceProtected -> BreakEvenTier.ENTRY_PRICE_ONLY
            profitLockPrice != null && proposedSlPrice == profitLockPrice -> BreakEvenTier.PROFIT_LOCK_STOP
            else -> BreakEvenTier.FEE_AWARE_NET
        }

        val isEligibleByProfit = metrics.currentRMultiple >= breakEvenTriggerR ||
            (tp1Completed && metrics.estimatedNetUnrealizedPnlUsd > 0.0 && metrics.currentRMultiple >= 0.75)

        val marketSupportsStop = if (!isShort) {
            currentPrice > proposedSlPrice + (safeBuffer * 0.35)
        } else {
            currentPrice < proposedSlPrice - (safeBuffer * 0.35)
        }
        val triggered = isEligibleByProfit && marketSupportsStop && !alreadyProtected

        val estFeesAndFundingUsd = metrics.estimatedEntryFeeUsd +
            metrics.estimatedExitFeeUsd +
            metrics.estimatedExitSlippageUsd +
            metrics.estimatedFundingCostUsd
        val grossOutcomeAtProposed = if (!isShort) {
            (proposedSlPrice - rawEntry) * position.size
        } else {
            (rawEntry - proposedSlPrice) * position.size
        }
        val expectedNetOutcomeUsd = grossOutcomeAtProposed - estFeesAndFundingUsd

        val venueLabel = if (position.originKind.isManualLocal) "Position" else "Exchange"
        val rationale = when {
            alreadyProtected ->
                "$venueLabel SL already protects ${tier.label} (${formatNum(netBreakEvenPrice)})."
            onlyEntryPriceProtected && triggered ->
                "Current SL (${formatNum(currentExSl)}) covers only raw entry — fees/funding would still lose money. Confirm move to Fee-Aware Net BE (${formatNum(proposedSlPrice)})."
            triggered ->
                "Position at +${String.format(Locale.US, "%.2f", metrics.currentRMultiple)}R; confirm moving SL to ${formatNum(proposedSlPrice)} (${tier.label}) to cover ${String.format(Locale.US, "%.3f", totalCostPct)}% total costs."
            isEligibleByProfit && !marketSupportsStop ->
                "Price near fee-aware break-even (${formatNum(proposedSlPrice)}); waiting for cleaner buffer before recommending SL update."
            else ->
                "Fee-aware Net BE sits at ${formatNum(netBreakEvenPrice)} (Raw entry ${formatNum(rawEntry)} + ${String.format(Locale.US, "%.3f", totalCostPct)}% costs)."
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
            rationale = rationale,
            tier = tier,
            entryOnlyBreakEvenPrice = rawEntry,
            profitLockPrice = profitLockPrice,
            proposedSlPrice = proposedSlPrice,
            estimatedFeesAndFundingUsd = estFeesAndFundingUsd,
            expectedNetOutcomeIfTriggeredUsd = expectedNetOutcomeUsd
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
     * Adaptively chooses trailing method (ATR_ONLY, SWING_STRUCTURE, or ATR_AND_SWING),
     * separates currentExchangeSl vs lastSuggestedSl vs newSuggestedSl, rounds to exchange tickSize,
     * preserves a volatility noise buffer, and enforces strict monotonicity.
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
        profitLockFloorPct: Double = 50.0,
        instrumentRules: InstrumentTradingRules? = null
    ): TrailingStopAdvice {
        val isShort = position.side.isShort
        val currentPrice = position.effectiveMarketPrice
        val entry = position.avgEntryPrice
        val currentExchangeSl = position.exchangeStopLoss?.takeIf { it.isFinite() && it > 0.0 }
        val atr = context.atr14.takeIf { it.isFinite() && it > 0.0 } ?: (currentPrice * 0.01)
        val noiseBuffer = maxOf(atr * 0.22, currentPrice * 0.0010)

        val swingAnchor = if (!isShort) structuralProtection.structuralSupportFloor else structuralProtection.structuralResistanceCeiling
        val swingDistAtr = if (swingAnchor != null && atr > 0.0) {
            abs(currentPrice - swingAnchor) / atr
        } else Double.POSITIVE_INFINITY

        val selectedMethod = when {
            context.volatilityCondition.contains("High", ignoreCase = true) || swingAnchor == null || swingDistAtr > 3.2 ->
                TrailingStopType.ATR_ONLY
            context.adx14 >= 22.0 && swingDistAtr in 0.7..2.4 ->
                TrailingStopType.SWING_STRUCTURE
            else ->
                TrailingStopType.ATR_AND_SWING
        }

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
            val bePrice = breakEvenAdvice.proposedSlPrice
            if ((!isShort && bePrice < currentPrice - noiseBuffer * 0.4) ||
                (isShort && bePrice > currentPrice + noiseBuffer * 0.4)
            ) {
                candidates += bePrice to breakEvenAdvice.tier.label
            }
        }

        if (metrics.currentRMultiple >= 1.2) {
            val smartOutcome = RiskManagementEngine.calculateSmartTrailingStopLoss(
                isShort = isShort,
                currentPrice = currentPrice,
                currentStopLoss = baselineSl,
                entryPrice = entry,
                atr = atr,
                atrMultiplier = atrMultiplier,
                trailingType = selectedMethod,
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
            candidates.filter { it.first < currentPrice - noiseBuffer }.maxByOrNull { it.first }
        } else {
            candidates.filter { it.first > currentPrice + noiseBuffer }.minByOrNull { it.first }
        }

        // Strict Monotonic Guard against lastSuggestedSl
        val rawSuggestedSl: Double?
        val anchorLabel: String
        if (bestCandidate != null) {
            val candPrice = bestCandidate.first
            val violatesMonotonic = if (lastSuggestedSl != null) {
                if (!isShort) candPrice < lastSuggestedSl else candPrice > lastSuggestedSl
            } else false

            if (violatesMonotonic) {
                rawSuggestedSl = lastSuggestedSl
                anchorLabel = "Monotonic Protected Floor Preserved"
            } else if (!isShort && candPrice > (lastSuggestedSl ?: Double.NEGATIVE_INFINITY)) {
                rawSuggestedSl = candPrice
                anchorLabel = bestCandidate.second
            } else if (isShort && candPrice < (lastSuggestedSl ?: Double.POSITIVE_INFINITY)) {
                rawSuggestedSl = candPrice
                anchorLabel = bestCandidate.second
            } else {
                rawSuggestedSl = lastSuggestedSl
                anchorLabel = "Existing AI Protected Floor"
            }
        } else {
            rawSuggestedSl = lastSuggestedSl
            anchorLabel = if (lastSuggestedSl != null) "Existing AI Protected Floor" else "Initial Structural Risk Floor"
        }

        val tick = instrumentRules?.tickSize ?: 0.0
        val newSuggestedSl = if (rawSuggestedSl != null && tick > 0.0) {
            val rounded = ExchangePrecisionHelper.roundPriceToTick(rawSuggestedSl, tick, isShort)
            if (lastSuggestedSl != null) {
                if (!isShort) maxOf(rounded, lastSuggestedSl) else minOf(rounded, lastSuggestedSl)
            } else rounded
        } else rawSuggestedSl

        val effectiveStopFloor = newSuggestedSl ?: currentExchangeSl

        val shouldTightenExchangeSl = if (newSuggestedSl != null) {
            when {
                currentExchangeSl == null -> true
                !isShort -> newSuggestedSl > currentExchangeSl + (atr * 0.05)
                else -> newSuggestedSl < currentExchangeSl - (atr * 0.05)
            }
        } else false

        val venueLabel = if (position.originKind.isManualLocal) "Position" else "Bybit"
        val slRiskWarning = when {
            currentExchangeSl == null ->
                if (position.originKind.isManualLocal) {
                    "No Stop Loss set on this tracked position! Confirm placing a protective SL."
                } else {
                    "No Stop Loss detected on Bybit! Confirm placing protective SL."
                }
            !isShort && currentExchangeSl >= currentPrice ->
                "Current SL sits above current price; verify stop placement."
            isShort && currentExchangeSl <= currentPrice ->
                "Current SL sits below current price; verify stop placement."
            newSuggestedSl != null && ((!isShort && currentExchangeSl < newSuggestedSl - atr * 0.15) ||
                (isShort && currentExchangeSl > newSuggestedSl + atr * 0.15)) ->
                "$venueLabel SL (${String.format(Locale.US, "%.2f", currentExchangeSl)}) is looser than AI suggested protected level (${String.format(Locale.US, "%.2f", newSuggestedSl)})."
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
                "Confirm tightening $venueLabel SL to ${String.format(Locale.US, "%.2f", newSuggestedSl)} via ${selectedMethod.name} ($anchorLabel)."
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
            rationale = rationale,
            selectedMethod = selectedMethod,
            tickAdjustedSuggestedSl = newSuggestedSl,
            volatilityBufferPrice = noiseBuffer
        )
    }
}
