package com.example.analysis

import com.example.model.BotConfig
import com.example.model.FibonacciAnalysis
import com.example.model.HighAccuracyDecision
import com.example.model.ModuleDataQuality
import com.example.model.NetTradePlan
import com.example.model.TrailingStopType
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.round

object RiskManagementEngine {

    data class TrailingStopLossOutcome(
        val newStopLoss: Double,
        val isTightened: Boolean,
        val reason: String
    )

    data class PartialTranche(
        val milestone: String,
        val trancheQty: Double,
        val remainingQty: Double,
        val isFinalTranche: Boolean
    )

    private const val BASE_MAINTENANCE_MARGIN_RATE = 0.005 // 0.5% base USD-M tier MMR approximation
    const val FUNDING_INTERVAL_MS: Long = 8L * 3_600_000L

    data class FrictionMetrics(
        val grossRiskPerUnit: Double,
        val grossRiskRewardTp1: Double,
        val grossRiskRewardTp2: Double,
        val netRiskPerUnit: Double,
        val netRiskRewardTp1: Double,
        val netRiskRewardTp2: Double,
        val roundTripFrictionPct: Double,
        val estimatedFundingCostPct: Double
    )

    data class OpenPositionEstimatedCost(
        val entryFeeUsd: Double,
        val estExitFeeUsd: Double,
        val estExitSlippageUsd: Double,
        val estFundingUsd: Double,
        val settledFundingIntervals: Int,
        val totalEstimatedCostUsd: Double
    )

    data class RealizedTradeCostBreakdown(
        val entryFeeUsd: Double,
        val exitFeeUsd: Double,
        val fundingCostUsd: Double,
        val settledFundingIntervals: Int,
        val totalCostUsd: Double
    )

    fun adverseFundingPctPerInterval(
        isShort: Boolean,
        fundingRate: Double?,
        estimatedFundingCostPct: Double
    ): Double {
        val fallbackPct = estimatedFundingCostPct.coerceAtLeast(0.0)
        if (fundingRate == null || !fundingRate.isFinite()) return fallbackPct
        val livePct = fundingRate * 100.0
        return when {
            !isShort && livePct > 0.0 -> maxOf(fallbackPct, livePct)
            isShort && livePct < 0.0 -> maxOf(fallbackPct, abs(livePct))
            else -> 0.0
        }
    }

    /**
     * Counts Binance USD-M 8h UTC funding settlements crossed strictly after [entryTimeMillis]
     * and up to [exitTimeMillis] (00:00, 08:00, 16:00 UTC).
     */
    fun countSettledFundingIntervals(entryTimeMillis: Long, exitTimeMillis: Long): Int {
        if (entryTimeMillis <= 0L || exitTimeMillis <= entryTimeMillis) return 0
        val firstBoundary = ((entryTimeMillis / FUNDING_INTERVAL_MS) + 1L) * FUNDING_INTERVAL_MS
        if (exitTimeMillis < firstBoundary) return 0
        return (((exitTimeMillis - firstBoundary) / FUNDING_INTERVAL_MS) + 1L).toInt().coerceAtLeast(0)
    }

    fun applyEntrySlippage(rawPrice: Double, isShort: Boolean, slippagePct: Double): Double {
        if (!rawPrice.isFinite() || rawPrice <= 0.0) return rawPrice
        val factor = slippagePct.coerceAtLeast(0.0) / 100.0
        return if (!isShort) rawPrice * (1.0 + factor) else rawPrice * (1.0 - factor)
    }

    fun applyExitSlippage(rawPrice: Double, isShort: Boolean, slippagePct: Double): Double {
        if (!rawPrice.isFinite() || rawPrice <= 0.0) return rawPrice
        val factor = slippagePct.coerceAtLeast(0.0) / 100.0
        return if (!isShort) rawPrice * (1.0 - factor) else rawPrice * (1.0 + factor)
    }

    /**
     * Estimates remaining + incurred costs for an already-filled open position evaluated at [currentPrice].
     * Entry slippage is already baked into [entryPrice], so only 1x exit slippage is estimated alongside
     * entry taker fee, estimated exit taker fee, and any crossed 8h funding settlements.
     */
    fun calculateOpenPositionEstimatedCost(
        isShort: Boolean,
        entryPrice: Double,
        currentPrice: Double,
        quantity: Double,
        contractMultiplier: Double = 1.0,
        takerFeeRatePct: Double,
        slippagePct: Double,
        estimatedFundingCostPct: Double,
        fundingRate: Double?,
        entryTimeMillis: Long,
        evalTimeMillis: Long
    ): OpenPositionEstimatedCost {
        if (quantity <= 0.0 || contractMultiplier <= 0.0 || entryPrice <= 0.0 || currentPrice <= 0.0) {
            return OpenPositionEstimatedCost(0.0, 0.0, 0.0, 0.0, 0, 0.0)
        }
        val entryNotional = entryPrice * quantity * contractMultiplier
        val exitNotional = currentPrice * quantity * contractMultiplier
        val feeRate = takerFeeRatePct.coerceAtLeast(0.0) / 100.0
        val slipRate = slippagePct.coerceAtLeast(0.0) / 100.0

        val entryFee = entryNotional * feeRate
        val estExitFee = exitNotional * feeRate
        val estExitSlip = exitNotional * slipRate

        val intervals = countSettledFundingIntervals(entryTimeMillis, evalTimeMillis)
        val adverseFundingRate = adverseFundingPctPerInterval(isShort, fundingRate, estimatedFundingCostPct) / 100.0
        val estFunding = if (intervals > 0 && adverseFundingRate > 0.0) {
            ((entryNotional + exitNotional) * 0.5) * adverseFundingRate * intervals
        } else 0.0

        val total = entryFee + estExitFee + estExitSlip + estFunding
        return OpenPositionEstimatedCost(
            entryFeeUsd = entryFee,
            estExitFeeUsd = estExitFee,
            estExitSlippageUsd = estExitSlip,
            estFundingUsd = estFunding,
            settledFundingIntervals = intervals,
            totalEstimatedCostUsd = total
        )
    }

    /**
     * Computes realized transaction costs when both [entryPrice] and [exitPrice] are actual fill prices
     * (slippage is already embedded in fill prices and is NOT double-charged).
     */
    fun calculateRealizedTradeCost(
        isShort: Boolean,
        entryPrice: Double,
        exitPrice: Double,
        quantity: Double,
        contractMultiplier: Double = 1.0,
        takerFeeRatePct: Double,
        estimatedFundingCostPct: Double,
        fundingRate: Double?,
        entryTimeMillis: Long,
        exitTimeMillis: Long
    ): RealizedTradeCostBreakdown {
        if (quantity <= 0.0 || contractMultiplier <= 0.0 || entryPrice <= 0.0 || exitPrice <= 0.0) {
            return RealizedTradeCostBreakdown(0.0, 0.0, 0.0, 0, 0.0)
        }
        val entryNotional = entryPrice * quantity * contractMultiplier
        val exitNotional = exitPrice * quantity * contractMultiplier
        val feeRate = takerFeeRatePct.coerceAtLeast(0.0) / 100.0

        val entryFee = entryNotional * feeRate
        val exitFee = exitNotional * feeRate
        val intervals = countSettledFundingIntervals(entryTimeMillis, exitTimeMillis)
        val adverseFundingRate = adverseFundingPctPerInterval(isShort, fundingRate, estimatedFundingCostPct) / 100.0
        val fundingCost = if (intervals > 0 && adverseFundingRate > 0.0) {
            ((entryNotional + exitNotional) * 0.5) * adverseFundingRate * intervals
        } else 0.0

        return RealizedTradeCostBreakdown(
            entryFeeUsd = entryFee,
            exitFeeUsd = exitFee,
            fundingCostUsd = fundingCost,
            settledFundingIntervals = intervals,
            totalCostUsd = entryFee + exitFee + fundingCost
        )
    }

    fun validateGeometricLevels(
        isShort: Boolean,
        entryPrice: Double,
        stopLoss: Double,
        tp1: Double,
        tp2: Double,
        tp3: Double
    ): Boolean {
        if (!entryPrice.isFinite() || !stopLoss.isFinite() ||
            !tp1.isFinite() || !tp2.isFinite() || !tp3.isFinite()
        ) return false
        if (entryPrice <= 0.0 || stopLoss <= 0.0 || tp1 <= 0.0 || tp2 <= 0.0 || tp3 <= 0.0) return false

        return if (!isShort) {
            stopLoss < entryPrice && tp1 > entryPrice && tp2 > tp1 && tp3 > tp2
        } else {
            stopLoss > entryPrice && tp1 < entryPrice && tp2 < tp1 && tp3 < tp2
        }
    }

    /**
     * Pre-trade friction & Net R:R calculation (includes 2x taker fee + 2x slippage + 1x adverse funding).
     */
    fun calculateFrictionMetrics(
        isShort: Boolean,
        entryPrice: Double,
        stopLoss: Double,
        tp1: Double,
        tp2: Double,
        tp3: Double,
        fundingRate: Double?,
        config: BotConfig
    ): FrictionMetrics? = calculateCustomFrictionMetrics(
        isShort = isShort,
        entryPrice = entryPrice,
        stopLoss = stopLoss,
        tp1 = tp1,
        tp2 = tp2,
        tp3 = tp3,
        takerFeeRatePct = config.takerFeeRatePct,
        slippageSides = 2,
        slippagePct = config.slippagePct,
        estimatedFundingCostPct = config.estimatedFundingCostPct,
        fundingRate = fundingRate
    )

    /**
     * Post-entry-fill friction & Net R:R calculation (entry slippage already reflected in [execEntryPrice],
     * so only 2x taker fee + 1x exit slippage + 1x adverse funding remain).
     */
    fun calculatePostFillFrictionMetrics(
        isShort: Boolean,
        execEntryPrice: Double,
        stopLoss: Double,
        tp1: Double,
        tp2: Double,
        tp3: Double,
        takerFeeRatePct: Double,
        exitSlippagePct: Double,
        estimatedFundingCostPct: Double,
        fundingRate: Double?
    ): FrictionMetrics? = calculateCustomFrictionMetrics(
        isShort = isShort,
        entryPrice = execEntryPrice,
        stopLoss = stopLoss,
        tp1 = tp1,
        tp2 = tp2,
        tp3 = tp3,
        takerFeeRatePct = takerFeeRatePct,
        slippageSides = 1,
        slippagePct = exitSlippagePct,
        estimatedFundingCostPct = estimatedFundingCostPct,
        fundingRate = fundingRate
    )

    private fun calculateCustomFrictionMetrics(
        isShort: Boolean,
        entryPrice: Double,
        stopLoss: Double,
        tp1: Double,
        tp2: Double,
        tp3: Double,
        takerFeeRatePct: Double,
        slippageSides: Int,
        slippagePct: Double,
        estimatedFundingCostPct: Double,
        fundingRate: Double?
    ): FrictionMetrics? {
        if (!validateGeometricLevels(isShort, entryPrice, stopLoss, tp1, tp2, tp3)) {
            return null
        }
        val grossRiskPerUnit = abs(entryPrice - stopLoss)
        if (grossRiskPerUnit <= entryPrice * 0.0002) return null

        val grossRewardTp1 = abs(tp1 - entryPrice)
        val grossRewardTp2 = abs(tp2 - entryPrice)

        val roundTripFrictionPct =
            (2.0 * takerFeeRatePct.coerceAtLeast(0.0)) +
                (slippageSides.coerceAtLeast(0) * slippagePct.coerceAtLeast(0.0))

        val liveAdverseFundingPct = adverseFundingPctPerInterval(
            isShort = isShort,
            fundingRate = fundingRate,
            estimatedFundingCostPct = estimatedFundingCostPct
        )

        val totalFrictionPct = roundTripFrictionPct + liveAdverseFundingPct
        val frictionPerUnit = entryPrice * (totalFrictionPct / 100.0)

        val netRiskPerUnit = grossRiskPerUnit + frictionPerUnit
        val netRewardTp1 = grossRewardTp1 - frictionPerUnit
        val netRewardTp2 = grossRewardTp2 - frictionPerUnit

        // Reject if fees/slippage/funding wipe out TP2 reward
        if (netRiskPerUnit <= 0.0 || netRewardTp2 <= 0.0) return null

        val netRrTp1 = (netRewardTp1 / netRiskPerUnit).coerceAtLeast(0.0)
        val netRrTp2 = netRewardTp2 / netRiskPerUnit
        if (!netRrTp2.isFinite() || netRrTp2 <= 0.0) return null

        return FrictionMetrics(
            grossRiskPerUnit = grossRiskPerUnit,
            grossRiskRewardTp1 = grossRewardTp1 / grossRiskPerUnit,
            grossRiskRewardTp2 = grossRewardTp2 / grossRiskPerUnit,
            netRiskPerUnit = netRiskPerUnit,
            netRiskRewardTp1 = netRrTp1,
            netRiskRewardTp2 = netRrTp2,
            roundTripFrictionPct = roundTripFrictionPct,
            estimatedFundingCostPct = liveAdverseFundingPct
        )
    }

    /**
     * Builds a cost-aware futures trade plan using causal structural levels, ATR(14),
     * round-trip taker fees, slippage, and estimated perpetual funding costs.
     */
    fun buildNetTradePlan(
        decision: HighAccuracyDecision,
        entryPrice: Double,
        atr: Double,
        supports: List<Double>,
        resistances: List<Double>,
        fundingRate: Double?,
        config: BotConfig,
        fibonacci: FibonacciAnalysis? = null
    ): NetTradePlan? {
        if (decision == HighAccuracyDecision.NO_TRADE || !entryPrice.isFinite() || entryPrice <= 0.0) {
            return null
        }

        val safeAtr = atr.takeIf { it.isFinite() && it > 0.0 }?.coerceAtLeast(entryPrice * 0.001)
            ?: (entryPrice * 0.005)
        val slDistBase = safeAtr * config.atrSlMultiplier.coerceIn(0.8, 3.5)
        val isShort = decision == HighAccuracyDecision.CONFIRMED_SHORT

        val stopLoss: Double
        val tp1: Double
        val tp2: Double
        val tp3: Double

        if (!isShort) {
            val structuralSupport = supports.lastOrNull { it < entryPrice - (safeAtr * 0.4) }
            val rawSl = if (structuralSupport != null &&
                (entryPrice - structuralSupport) in (slDistBase * 0.6)..(slDistBase * 1.8)
            ) {
                structuralSupport - (safeAtr * 0.25)
            } else {
                entryPrice - slDistBase
            }
            stopLoss = rawSl.coerceAtLeast(entryPrice * 0.5)
            val grossRisk = (entryPrice - stopLoss).coerceAtLeast(safeAtr * 0.5)
            tp1 = entryPrice + grossRisk * 1.5
            tp2 = entryPrice + grossRisk * 2.5
            tp3 = entryPrice + grossRisk * 3.5
        } else {
            val structuralResistance = resistances.firstOrNull { it > entryPrice + (safeAtr * 0.4) }
            val rawSl = if (structuralResistance != null &&
                (structuralResistance - entryPrice) in (slDistBase * 0.6)..(slDistBase * 1.8)
            ) {
                structuralResistance + (safeAtr * 0.25)
            } else {
                entryPrice + slDistBase
            }
            stopLoss = rawSl
            val grossRisk = (stopLoss - entryPrice).coerceAtLeast(safeAtr * 0.5)
            tp1 = entryPrice - grossRisk * 1.5
            tp2 = entryPrice - grossRisk * 2.5
            tp3 = entryPrice - grossRisk * 3.5
        }

        // Align with confirmed Fibonacci extension levels if available and valid
        var effectiveTp1 = tp1
        var effectiveTp2 = tp2
        var effectiveTp3 = tp3

        if (fibonacci != null && fibonacci.dataQuality == ModuleDataQuality.VALID) {
            val ext1 = fibonacci.extensionLevels.firstOrNull { it.ratio == 1.272 }?.price
            val ext2 = fibonacci.extensionLevels.firstOrNull { it.ratio == 1.618 }?.price
            val ext3 = fibonacci.extensionLevels.firstOrNull { it.ratio == 2.618 }?.price
            if (!isShort) {
                val candTp1 = if (ext1 != null && ext1 > entryPrice && abs(ext1 - tp1) <= safeAtr * 0.8) ext1 else tp1
                val candTp2 = if (ext2 != null && ext2 > candTp1 && abs(ext2 - tp2) <= safeAtr * 0.9) ext2 else tp2
                val candTp3 = if (ext3 != null && ext3 > candTp2 && abs(ext3 - tp3) <= safeAtr * 1.2) ext3 else tp3
                if (validateGeometricLevels(false, entryPrice, stopLoss, candTp1, candTp2, candTp3)) {
                    val fibMetrics = calculateFrictionMetrics(false, entryPrice, stopLoss, candTp1, candTp2, candTp3, fundingRate, config)
                    if (fibMetrics != null && fibMetrics.netRiskRewardTp2 >= config.minNetRiskRewardRatio) {
                        effectiveTp1 = candTp1
                        effectiveTp2 = candTp2
                        effectiveTp3 = candTp3
                    }
                }
            } else {
                val candTp1 = if (ext1 != null && ext1 < entryPrice && abs(ext1 - tp1) <= safeAtr * 0.8) ext1 else tp1
                val candTp2 = if (ext2 != null && ext2 < candTp1 && abs(ext2 - tp2) <= safeAtr * 0.9) ext2 else tp2
                val candTp3 = if (ext3 != null && ext3 < candTp2 && abs(ext3 - tp3) <= safeAtr * 1.2) ext3 else tp3
                if (validateGeometricLevels(true, entryPrice, stopLoss, candTp1, candTp2, candTp3)) {
                    val fibMetrics = calculateFrictionMetrics(true, entryPrice, stopLoss, candTp1, candTp2, candTp3, fundingRate, config)
                    if (fibMetrics != null && fibMetrics.netRiskRewardTp2 >= config.minNetRiskRewardRatio) {
                        effectiveTp1 = candTp1
                        effectiveTp2 = candTp2
                        effectiveTp3 = candTp3
                    }
                }
            }
        }

        val metrics = calculateFrictionMetrics(
            isShort = isShort,
            entryPrice = entryPrice,
            stopLoss = stopLoss,
            tp1 = effectiveTp1,
            tp2 = effectiveTp2,
            tp3 = effectiveTp3,
            fundingRate = fundingRate,
            config = config
        ) ?: return null

        val leverage = config.leverage.coerceIn(1, 50)
        val equity = config.accountEquityUsd.coerceAtLeast(10.0)
        val maxRiskDollar = equity * (config.riskPerTradePct.coerceIn(0.1, 10.0) / 100.0)

        val netRiskPct = metrics.netRiskPerUnit / entryPrice
        val uncappedNotional = if (netRiskPct > 0.0) maxRiskDollar / netRiskPct else 0.0
        val maxLeverageNotional = equity * leverage
        val notionalUsd = uncappedNotional.coerceAtMost(maxLeverageNotional)
        val positionSizeUnits = notionalUsd / entryPrice
        val requiredMarginUsd = notionalUsd / leverage
        val actualNetRiskDollar = notionalUsd * netRiskPct

        val estLiqPrice = if (!isShort) {
            (entryPrice * (1.0 - (1.0 / leverage) + BASE_MAINTENANCE_MARGIN_RATE)).coerceAtLeast(0.0)
        } else {
            entryPrice * (1.0 + (1.0 / leverage) - BASE_MAINTENANCE_MARGIN_RATE)
        }
        val estLiqDistPct = (abs(entryPrice - estLiqPrice) / entryPrice) * 100.0

        return NetTradePlan(
            direction = decision,
            entryPrice = entryPrice,
            stopLoss = stopLoss,
            takeProfit1 = effectiveTp1,
            takeProfit2 = effectiveTp2,
            takeProfit3 = effectiveTp3,
            positionSizeUnits = positionSizeUnits,
            notionalUsd = notionalUsd,
            requiredMarginUsd = requiredMarginUsd,
            estLiquidationPrice = estLiqPrice,
            estLiquidationDistancePct = estLiqDistPct,
            grossRiskRewardTp1 = metrics.grossRiskRewardTp1,
            grossRiskRewardTp2 = metrics.grossRiskRewardTp2,
            netRiskRewardTp1 = metrics.netRiskRewardTp1,
            netRiskRewardTp2 = metrics.netRiskRewardTp2,
            roundTripFeeAndSlippagePct = metrics.roundTripFrictionPct,
            estimatedFundingCostPct = metrics.estimatedFundingCostPct,
            netRiskDollar = actualNetRiskDollar
        )
    }

    /**
     * Calculates fee-aware break-even stop loss covering entry taker fee, exit taker fee, and slippage.
     * Enforces that the stop-loss never loosens initial trade risk.
     */
    fun calculateFeeAwareBreakEvenStopLoss(
        isShort: Boolean,
        entryPrice: Double,
        currentStopLoss: Double,
        takerFeeRatePct: Double,
        slippagePct: Double,
        additionalBufferPct: Double = 0.0
    ): Double {
        if (!entryPrice.isFinite() || entryPrice <= 0.0) return currentStopLoss
        val frictionPct = (2.0 * takerFeeRatePct.coerceAtLeast(0.0)) + slippagePct.coerceAtLeast(0.0) + additionalBufferPct.coerceAtLeast(0.0)
        val feeBuffer = entryPrice * (frictionPct / 100.0)
        val beCandidate = if (!isShort) entryPrice + feeBuffer else entryPrice - feeBuffer
        return if (!isShort) {
            maxOf(currentStopLoss, beCandidate)
        } else {
            minOf(currentStopLoss, beCandidate)
        }
    }

    /**
     * Calculates smart trailing stop loss using ATR, swing anchor, and/or structural levels.
     * CRITICAL SAFETY INVARIANT: Strictly monotonic - never loosens or widens risk.
     */
    fun calculateSmartTrailingStopLoss(
        isShort: Boolean,
        currentPrice: Double,
        currentStopLoss: Double,
        entryPrice: Double,
        atr: Double?,
        atrMultiplier: Double = 2.0,
        trailingType: TrailingStopType = TrailingStopType.ATR_AND_SWING,
        swingAnchor: Double? = null,
        structuralObstacle: Double? = null
    ): TrailingStopLossOutcome {
        if (!currentPrice.isFinite() || currentPrice <= 0.0) {
            return TrailingStopLossOutcome(currentStopLoss, false, "Invalid current price")
        }

        val safeAtr = atr?.takeIf { it.isFinite() && it > 0.0 } ?: (currentPrice * 0.005)
        val atrDist = safeAtr * atrMultiplier.coerceIn(1.0, 4.0)
        val atrSl = if (!isShort) currentPrice - atrDist else currentPrice + atrDist

        val candidates = mutableListOf<Pair<Double, String>>()

        if (trailingType == TrailingStopType.ATR_ONLY || trailingType == TrailingStopType.ATR_AND_SWING) {
            candidates.add(atrSl to "ATR($atrMultiplier x)")
        }

        if (trailingType == TrailingStopType.SWING_STRUCTURE || trailingType == TrailingStopType.ATR_AND_SWING) {
            if (swingAnchor != null && swingAnchor.isFinite() && swingAnchor > 0.0) {
                if (!isShort && swingAnchor < currentPrice) {
                    candidates.add((swingAnchor - (safeAtr * 0.20)) to "Swing Low (${String.format(java.util.Locale.US, "%.2f", swingAnchor)})")
                } else if (isShort && swingAnchor > currentPrice) {
                    candidates.add((swingAnchor + (safeAtr * 0.20)) to "Swing High (${String.format(java.util.Locale.US, "%.2f", swingAnchor)})")
                }
            }
            if (structuralObstacle != null && structuralObstacle.isFinite() && structuralObstacle > 0.0) {
                if (!isShort && structuralObstacle < currentPrice) {
                    candidates.add((structuralObstacle - (safeAtr * 0.20)) to "Structure Support")
                } else if (isShort && structuralObstacle > currentPrice) {
                    candidates.add((structuralObstacle + (safeAtr * 0.20)) to "Structure Resistance")
                }
            }
        }

        if (candidates.isEmpty()) {
            return TrailingStopLossOutcome(currentStopLoss, false, "No valid trailing candidate")
        }

        return if (!isShort) {
            val valid = candidates.filter { it.first < currentPrice }
            val best = valid.maxByOrNull { it.first }
            if (best != null && best.first > currentStopLoss) {
                TrailingStopLossOutcome(best.first, true, "Trailing tightened to ${String.format(java.util.Locale.US, "%.2f", best.first)} via ${best.second}")
            } else {
                TrailingStopLossOutcome(currentStopLoss, false, "Monotonic constraint preserved (candidate <= current SL)")
            }
        } else {
            val valid = candidates.filter { it.first > currentPrice }
            val best = valid.minByOrNull { it.first }
            if (best != null && best.first < currentStopLoss) {
                TrailingStopLossOutcome(best.first, true, "Trailing tightened to ${String.format(java.util.Locale.US, "%.2f", best.first)} via ${best.second}")
            } else {
                TrailingStopLossOutcome(currentStopLoss, false, "Monotonic constraint preserved (candidate >= current SL)")
            }
        }
    }

    /**
     * Calculates Profit Lock Floor.
     * When trade advances >= triggerR (e.g. 1.5R or 2.0R), locks a guaranteed percentage (e.g. 50%) of peak profit.
     * Enforces monotonicity: SL never loosens.
     */
    fun calculateProfitLockFloor(
        isShort: Boolean,
        entryPrice: Double,
        currentStopLoss: Double,
        peakPrice: Double,
        initialRisk: Double,
        triggerR: Double = 1.5,
        floorPct: Double = 50.0
    ): TrailingStopLossOutcome {
        if (initialRisk <= 0.0 || !peakPrice.isFinite() || peakPrice <= 0.0) {
            return TrailingStopLossOutcome(currentStopLoss, false, "Invalid risk or peak price")
        }
        val favorableMove = if (!isShort) peakPrice - entryPrice else entryPrice - peakPrice
        if (favorableMove <= 0.0) return TrailingStopLossOutcome(currentStopLoss, false, "No favorable peak move")

        val currentPeakR = favorableMove / initialRisk
        if (currentPeakR < triggerR) {
            return TrailingStopLossOutcome(currentStopLoss, false, "Peak ${String.format(java.util.Locale.US, "%.2f", currentPeakR)}R below trigger ${triggerR}R")
        }

        val lockedProfitDistance = favorableMove * (floorPct.coerceIn(10.0, 90.0) / 100.0)
        val candidateSl = if (!isShort) entryPrice + lockedProfitDistance else entryPrice - lockedProfitDistance

        return if (!isShort) {
            if (candidateSl > currentStopLoss) {
                TrailingStopLossOutcome(candidateSl, true, "Profit floor locked ${String.format(java.util.Locale.US, "%.1f", floorPct)}% of ${String.format(java.util.Locale.US, "%.2f", currentPeakR)}R peak")
            } else {
                TrailingStopLossOutcome(currentStopLoss, false, "Monotonic constraint preserved")
            }
        } else {
            if (candidateSl < currentStopLoss) {
                TrailingStopLossOutcome(candidateSl, true, "Profit floor locked ${String.format(java.util.Locale.US, "%.1f", floorPct)}% of ${String.format(java.util.Locale.US, "%.2f", currentPeakR)}R peak")
            } else {
                TrailingStopLossOutcome(currentStopLoss, false, "Monotonic constraint preserved")
            }
        }
    }

    /**
     * Calculates partial take-profit quantity for TP1, TP2, or TP3 while respecting stepSize and minQty.
     */
    fun calculatePartialTranche(
        initialQuantity: Double,
        remainingQuantity: Double,
        milestone: String,
        tp1Pct: Double = 40.0,
        tp2Pct: Double = 40.0,
        tp3Pct: Double = 20.0,
        stepSize: Double = 0.001,
        minQty: Double = 0.001
    ): PartialTranche {
        if (remainingQuantity <= 0.0 || initialQuantity <= 0.0) {
            return PartialTranche(milestone, 0.0, 0.0, true)
        }
        val targetAllocPct = when (milestone.uppercase()) {
            "TP1" -> tp1Pct
            "TP2" -> tp2Pct
            "TP3" -> tp3Pct
            else -> 33.33
        }
        val rawTranche = initialQuantity * (targetAllocPct / 100.0)
        val rounded = if (stepSize > 0.0) {
            val steps = floor(rawTranche / stepSize + 1e-9)
            round(steps * stepSize * 1_000_000.0) / 1_000_000.0
        } else rawTranche

        val clampedTranche = rounded.coerceAtLeast(minQty).coerceAtMost(remainingQuantity)
        val newRemaining = (remainingQuantity - clampedTranche).let {
            if (it < minQty * 0.5) 0.0 else it
        }
        val isFinal = newRemaining <= 0.0 || milestone.uppercase() == "TP3"
        return PartialTranche(milestone, clampedTranche, newRemaining, isFinal)
    }
}
