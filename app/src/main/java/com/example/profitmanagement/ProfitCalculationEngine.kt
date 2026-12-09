package com.example.profitmanagement

import com.example.analysis.RiskManagementEngine
import com.example.model.ProfitMetricsBreakdown
import com.example.model.ProfitPositionSide
import kotlin.math.abs

/**
 * Component C: ProfitCalculationEngine
 * Computes direction-aware unrealized/realized gross & net PnL, entry/exit taker fees,
 * exit slippage, elapsed 8h funding costs, net ROE%, and R-multiples without double-counting
 * previously confirmed partial closes.
 */
object ProfitCalculationEngine {

    private const val EIGHT_HOURS_MS = 8L * 60L * 60L * 1000L

    fun calculate(
        side: ProfitPositionSide,
        currentQuantity: Double,
        initialQuantity: Double,
        weightedEntryPrice: Double,
        referencePrice: Double,
        leverage: Double,
        initialRiskPerUnit: Double,
        accumulatedRealizedPnlUsd: Double,
        openedAtMillis: Long,
        nowMillis: Long,
        takerFeeRatePct: Double = 0.055,
        slippagePct: Double = 0.03,
        fundingRatePer8hPct: Double = 0.01,
        exchangeReportedUnrealisedPnlUsd: Double? = null
    ): ProfitMetricsBreakdown {
        val safeQty = currentQuantity.coerceAtLeast(0.0)
        val safeInitQty = maxOf(initialQuantity, safeQty).coerceAtLeast(0.0)
        val safeEntry = weightedEntryPrice.coerceAtLeast(1e-9)
        val safeRef = referencePrice.takeIf { it.isFinite() && it > 0.0 } ?: safeEntry
        val safeLev = leverage.coerceAtLeast(1.0)

        val notionalUsd = safeQty * safeRef
        val entryNotionalUsd = safeQty * safeEntry
        val initialMarginUsd = (entryNotionalUsd / safeLev).coerceAtLeast(0.0)

        val priceDelta = if (!side.isShort) {
            safeRef - safeEntry
        } else {
            safeEntry - safeRef
        }
        val computedGrossUnrealized = priceDelta * safeQty
        val grossUnrealized = exchangeReportedUnrealisedPnlUsd?.takeIf { it.isFinite() && safeQty > 0.0 }
            ?: computedGrossUnrealized

        // Reuse RiskManagementEngine cost baseline + funding intervals for parity
        val feeRateRatio = takerFeeRatePct.coerceAtLeast(0.0) / 100.0
        val slippageRatio = slippagePct.coerceAtLeast(0.0) / 100.0
        val fundingIntervalCount = if (nowMillis > openedAtMillis && openedAtMillis > 0L) {
            ((nowMillis - openedAtMillis) / EIGHT_HOURS_MS).toInt().coerceIn(0, 90)
        } else {
            0
        }
        val fundingRatio = (fundingRatePer8hPct.coerceAtLeast(0.0) / 100.0) * fundingIntervalCount

        // Only compute remaining-quantity fees here (already-closed qty costs belong to accumulatedRealizedPnlUsd)
        val estEntryFeeUsd = entryNotionalUsd * feeRateRatio
        val estExitFeeUsd = notionalUsd * feeRateRatio
        val estExitSlippageUsd = notionalUsd * slippageRatio
        val estFundingUsd = notionalUsd * fundingRatio

        val sharedCostCheck = RiskManagementEngine.calculateOpenPositionEstimatedCost(
            isShort = side.isShort,
            entryPrice = safeEntry,
            currentPrice = safeRef,
            quantity = safeQty,
            takerFeeRatePct = takerFeeRatePct,
            slippagePct = slippagePct,
            estimatedFundingCostPct = fundingRatePer8hPct,
            fundingRate = null,
            entryTimeMillis = openedAtMillis,
            evalTimeMillis = nowMillis
        )
        // Use consistent remaining-position net calculation without double counting realized partials
        val totalRemainingCostUsd = sharedCostCheck.totalEstimatedCostUsd
        val estNetUnrealized = computedGrossUnrealized - totalRemainingCostUsd
        val combinedNetPnl = estNetUnrealized + accumulatedRealizedPnlUsd

        val netRoePct = if (initialMarginUsd > 0.0) {
            (estNetUnrealized / initialMarginUsd) * 100.0
        } else {
            0.0
        }

        val safeRiskUnit = initialRiskPerUnit.takeIf { it.isFinite() && it > 0.0 }
            ?: (safeEntry * 0.015)
        val netPerUnitMove = if (safeQty > 0.0) estNetUnrealized / safeQty else priceDelta
        val currentRMultiple = if (safeRiskUnit > 0.0) netPerUnitMove / safeRiskUnit else 0.0

        val roundTripFrictionPct = (2.0 * takerFeeRatePct.coerceAtLeast(0.0)) + slippagePct.coerceAtLeast(0.0)

        return ProfitMetricsBreakdown(
            side = side,
            quantity = safeQty,
            initialQuantity = safeInitQty,
            weightedEntryPrice = safeEntry,
            referencePrice = safeRef,
            positionNotionalUsd = notionalUsd,
            leverage = safeLev,
            initialMarginUsd = initialMarginUsd,
            grossUnrealizedPnlUsd = grossUnrealized,
            estimatedEntryFeeUsd = estEntryFeeUsd,
            estimatedExitFeeUsd = estExitFeeUsd,
            estimatedExitSlippageUsd = estExitSlippageUsd,
            estimatedFundingCostUsd = estFundingUsd,
            estimatedNetUnrealizedPnlUsd = estNetUnrealized,
            realizedPartialPnlUsd = accumulatedRealizedPnlUsd,
            combinedNetPnlUsd = combinedNetPnl,
            netRoePct = netRoePct,
            currentRMultiple = currentRMultiple,
            initialRiskPerUnit = safeRiskUnit,
            feeFrictionPctRoundTrip = roundTripFrictionPct
        )
    }

    /**
     * Computes net realized PnL for a newly confirmed partial or full quantity reduction.
     */
    fun calculateRealizedSliceNetPnl(
        side: ProfitPositionSide,
        closedQty: Double,
        avgEntryPrice: Double,
        exitReferencePrice: Double,
        takerFeeRatePct: Double = 0.055,
        slippagePct: Double = 0.03
    ): Double {
        if (closedQty <= 0.0 || avgEntryPrice <= 0.0 || exitReferencePrice <= 0.0) return 0.0
        val gross = if (!side.isShort) {
            (exitReferencePrice - avgEntryPrice) * closedQty
        } else {
            (avgEntryPrice - exitReferencePrice) * closedQty
        }
        val cost = RiskManagementEngine.calculateRealizedTradeCost(
            isShort = side.isShort,
            entryPrice = avgEntryPrice,
            exitPrice = exitReferencePrice,
            quantity = closedQty,
            takerFeeRatePct = takerFeeRatePct,
            estimatedFundingCostPct = 0.0,
            fundingRate = null,
            entryTimeMillis = 0L,
            exitTimeMillis = 0L
        )
        val slipCost = (exitReferencePrice * closedQty) * (slippagePct.coerceAtLeast(0.0) / 100.0)
        return gross - cost.totalCostUsd - slipCost
    }

    /**
     * Derives safe baseline risk per unit from exchange SL if valid, or structural/ATR fallback.
     */
    fun resolveInitialRiskPerUnit(
        side: ProfitPositionSide,
        entryPrice: Double,
        exchangeStopLoss: Double?,
        atr14: Double?
    ): Double {
        if (exchangeStopLoss != null && exchangeStopLoss.isFinite() && exchangeStopLoss > 0.0) {
            val slDist = if (!side.isShort) entryPrice - exchangeStopLoss else exchangeStopLoss - entryPrice
            if (slDist > entryPrice * 0.0005) {
                return slDist
            }
        }
        val safeAtr = atr14?.takeIf { it.isFinite() && it > 0.0 } ?: (entryPrice * 0.01)
        return maxOf(abs(safeAtr * 1.5), entryPrice * 0.005)
    }
}
