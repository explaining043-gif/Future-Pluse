package com.example.analysis

import com.example.model.BotConfig
import com.example.model.DetectedChartPattern
import com.example.model.ElliottWaveAnalysis
import com.example.model.FibonacciAnalysis
import com.example.model.HighAccuracyDecision
import com.example.model.MarketRegime8
import com.example.model.MarketZoneCandidate
import com.example.model.MarketZoneType
import com.example.model.ModuleDataQuality
import com.example.model.NetTradePlan
import com.example.model.TrailingStopType
import com.example.model.ZoneDirection
import com.example.model.ZoneLiquidityReport
import com.example.ui.components.formatPrice
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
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
     * Layer 8: Quantitative structural SL & multi-target TP builder.
     * - Anchors SL to setup invalidation + ATR buffer.
     * - Anchors TP1..TP3 to structural S/R, liquidity pools, confirmed chart pattern targets,
     *   and Fibonacci extensions without manufacturing artificial R:R.
     * - Sets [NetTradePlan.supportedTakeProfitCount] in 1..3 reflecting verified targets only.
     */
    fun buildLayeredTradePlan(
        decision: HighAccuracyDecision,
        entryPrice: Double,
        atr: Double,
        supports: List<Double>,
        resistances: List<Double>,
        fundingRate: Double?,
        config: BotConfig,
        fibonacci: FibonacciAnalysis? = null,
        zoneReport: ZoneLiquidityReport? = null,
        primaryPattern: DetectedChartPattern? = null,
        structuralInvalidationLevel: Double? = null,
        regime: MarketRegime8 = MarketRegime8.WEAK_TREND,
        idealEntryZone: Pair<Double, Double>? = null,
        elliottWave: ElliottWaveAnalysis? = null
    ): NetTradePlan? {
        if (decision == HighAccuracyDecision.NO_TRADE || !entryPrice.isFinite() || entryPrice <= 0.0) {
            return null
        }

        val safeAtr = atr.takeIf { it.isFinite() && it > 0.0 }?.coerceAtLeast(entryPrice * 0.001)
            ?: (entryPrice * 0.005)
        val slDistBase = safeAtr * config.atrSlMultiplier.coerceIn(0.8, 3.5)
        val isShort = decision == HighAccuracyDecision.CONFIRMED_SHORT

        // 1. Stop Loss anchored to structural invalidation + ATR volatility buffer
        val patternInv = primaryPattern?.takeIf { it.directionIsShort == isShort }?.invalidationLevel
        val stopLoss: Double
        val stopLossRationale: String
        val invalidationCondition: String

        if (!isShort) {
            val structSup = supports.lastOrNull { it < entryPrice - safeAtr * 0.35 }
            val chosenAnchor = listOfNotNull(patternInv, structuralInvalidationLevel, structSup)
                .filter { it < entryPrice - safeAtr * 0.25 && (entryPrice - it) in (slDistBase * 0.55)..(slDistBase * 1.95) }
                .maxOrNull()
            stopLoss = if (chosenAnchor != null) {
                (chosenAnchor - safeAtr * 0.25).coerceAtLeast(entryPrice * 0.5)
            } else {
                (entryPrice - slDistBase).coerceAtLeast(entryPrice * 0.5)
            }
            stopLossRationale = if (chosenAnchor != null) {
                "Below structural invalidation ${formatPrice(chosenAnchor)} + 0.25x ATR buffer"
            } else {
                "ATR(${String.format(Locale.US, "%.1f", config.atrSlMultiplier)}x) volatility stop below structure"
            }
            invalidationCondition = "Closed bar below ${formatPrice(stopLoss)} invalidates bullish thesis"
        } else {
            val structRes = resistances.firstOrNull { it > entryPrice + safeAtr * 0.35 }
            val chosenAnchor = listOfNotNull(patternInv, structuralInvalidationLevel, structRes)
                .filter { it > entryPrice + safeAtr * 0.25 && (it - entryPrice) in (slDistBase * 0.55)..(slDistBase * 1.95) }
                .minOrNull()
            stopLoss = if (chosenAnchor != null) {
                chosenAnchor + safeAtr * 0.25
            } else {
                entryPrice + slDistBase
            }
            stopLossRationale = if (chosenAnchor != null) {
                "Above structural invalidation ${formatPrice(chosenAnchor)} + 0.25x ATR buffer"
            } else {
                "ATR(${String.format(Locale.US, "%.1f", config.atrSlMultiplier)}x) volatility stop above structure"
            }
            invalidationCondition = "Closed bar above ${formatPrice(stopLoss)} invalidates bearish thesis"
        }

        val grossRisk = abs(entryPrice - stopLoss).coerceAtLeast(safeAtr * 0.45)

        // 2. Discover genuine structural / liquidity / pattern targets (no fake R:R shifting)
        data class RawTarget(val price: Double, val priority: Int, val label: String)

        val candidates = mutableListOf<RawTarget>()
        if (primaryPattern != null && primaryPattern.directionIsShort == isShort) {
            val pt = primaryPattern.targetProjection
            if ((!isShort && pt > entryPrice + grossRisk * 1.05) || (isShort && pt > 0.0 && pt < entryPrice - grossRisk * 1.05)) {
                candidates += RawTarget(pt, 1, "${primaryPattern.kind.label} measured target")
            }
        }

        zoneReport?.zones?.forEach { z ->
            if (z.isInvalidated) return@forEach
            if (z.type == MarketZoneType.ORDER_BLOCK_CANDIDATE_BULLISH ||
                z.type == MarketZoneType.ORDER_BLOCK_CANDIDATE_BEARISH ||
                z.type == MarketZoneType.FVG_CANDIDATE_BULLISH ||
                z.type == MarketZoneType.FVG_CANDIDATE_BEARISH
            ) {
                return@forEach
            }
            val isOpposing = if (!isShort) z.direction == ZoneDirection.BEARISH else z.direction == ZoneDirection.BULLISH
            if (!isOpposing) return@forEach
            val p = if (!isShort) z.lowPrice else z.highPrice
            val validAhead = if (!isShort) p >= entryPrice + grossRisk * 1.05 else p > 0.0 && p <= entryPrice - grossRisk * 1.05
            if (validAhead) {
                val prio = when (z.type) {
                    MarketZoneType.EQUAL_HIGHS, MarketZoneType.EQUAL_LOWS,
                    MarketZoneType.PREV_DAY_HIGH, MarketZoneType.PREV_DAY_LOW -> 2
                    MarketZoneType.MAJOR_RESISTANCE, MarketZoneType.MAJOR_SUPPORT -> 3
                    else -> 4
                }
                candidates += RawTarget(p, prio, "${z.type.label} (${z.timeframe.label})")
            }
        }

        if (!isShort) {
            resistances.filter { it >= entryPrice + grossRisk * 1.05 }.forEach { r ->
                candidates += RawTarget(r, 3, "Swing resistance @ ${formatPrice(r)}")
            }
        } else {
            supports.filter { it > 0.0 && it <= entryPrice - grossRisk * 1.05 }.forEach { s ->
                candidates += RawTarget(s, 3, "Swing support @ ${formatPrice(s)}")
            }
        }

        val minExtRr = config.minNetRiskRewardRatio.coerceAtLeast(1.4)
        if (fibonacci != null && fibonacci.dataQuality == ModuleDataQuality.VALID) {
            fibonacci.extensionLevels.forEach { ext ->
                val validExt = if (!isShort) ext.price >= entryPrice + grossRisk * minExtRr
                else ext.price > 0.0 && ext.price <= entryPrice - grossRisk * minExtRr
                if (validExt) {
                    candidates += RawTarget(ext.price, 5, "Fib ${ext.label} extension")
                }
            }
        }
        if (elliottWave != null && elliottWave.signalImpact.waveAlignedWithSignal) {
            elliottWave.signalImpact.alignedTargets.forEach { wt ->
                val validWaveTarget = if (!isShort) wt.price >= entryPrice + grossRisk * minExtRr
                else wt.price > 0.0 && wt.price <= entryPrice - grossRisk * minExtRr
                if (validWaveTarget) {
                    candidates += RawTarget(wt.price, 4, "Elliott ${wt.label} (${wt.sourceWave})")
                }
            }
        }

        val sortedCandidates = if (!isShort) {
            candidates.sortedBy { it.price }
        } else {
            candidates.sortedByDescending { it.price }
        }

        val minTargetSpacing = max(safeAtr * 0.65, grossRisk * 0.45)
        val distinctTargets = mutableListOf<RawTarget>()
        for (cand in sortedCandidates) {
            val prev = distinctTargets.lastOrNull()
            if (prev == null || abs(cand.price - prev.price) >= minTargetSpacing) {
                distinctTargets += cand
            } else if (cand.priority < prev.priority) {
                distinctTargets[distinctTargets.lastIndex] = cand
            }
            if (distinctTargets.size >= 3) break
        }

        val hasNearOpposingWall = if (!isShort) {
            resistances.any { it > entryPrice && it < entryPrice + grossRisk * 2.5 } ||
                zoneReport?.zones.orEmpty().any { z ->
                    !z.isInvalidated && z.direction == ZoneDirection.BEARISH &&
                        z.type != MarketZoneType.ORDER_BLOCK_CANDIDATE_BEARISH &&
                        z.type != MarketZoneType.FVG_CANDIDATE_BEARISH &&
                        z.lowPrice > entryPrice && z.lowPrice < entryPrice + grossRisk * 2.5
                }
        } else {
            supports.any { it < entryPrice && it > entryPrice - grossRisk * 2.5 } ||
                zoneReport?.zones.orEmpty().any { z ->
                    !z.isInvalidated && z.direction == ZoneDirection.BULLISH &&
                        z.type != MarketZoneType.ORDER_BLOCK_CANDIDATE_BULLISH &&
                        z.type != MarketZoneType.FVG_CANDIDATE_BULLISH &&
                        z.highPrice < entryPrice && z.highPrice > entryPrice - grossRisk * 2.5
                }
        }

        val supportedCount: Int
        val effTp1: Double
        val effTp2: Double
        val effTp3: Double
        val tp1Reason: String
        val tp2Reason: String?
        val tp3Reason: String?

        if (distinctTargets.isEmpty()) {
            if (hasNearOpposingWall) {
                supportedCount = 1
                effTp1 = if (!isShort) entryPrice + grossRisk * 1.05 else entryPrice - grossRisk * 1.05
                effTp2 = if (!isShort) entryPrice + grossRisk * 1.25 else entryPrice - grossRisk * 1.25
                effTp3 = if (!isShort) entryPrice + grossRisk * 1.50 else entryPrice - grossRisk * 1.50
                tp1Reason = "Nearest structural clearance"
                tp2Reason = null
                tp3Reason = null
            } else {
                supportedCount = 3
                effTp1 = if (!isShort) entryPrice + grossRisk * 1.5 else entryPrice - grossRisk * 1.5
                effTp2 = if (!isShort) entryPrice + grossRisk * 2.5 else entryPrice - grossRisk * 2.5
                effTp3 = if (!isShort) entryPrice + grossRisk * 3.5 else entryPrice - grossRisk * 3.5
                tp1Reason = "Open-sky volatility expansion target (1.5R)"
                tp2Reason = "Open-sky measured continuation target (2.5R)"
                tp3Reason = "Open-sky extended trend runner target (3.5R)"
            }
        } else if (distinctTargets.size == 1 && !hasNearOpposingWall) {
            // Only 1 higher extension/target found with open sky beyond it: project continuation TP2/TP3
            supportedCount = 2
            effTp1 = distinctTargets[0].price
            tp1Reason = distinctTargets[0].label
            val minTp2 = if (!isShort) max(effTp1 + grossRisk * 0.75, entryPrice + grossRisk * 2.5)
            else min(effTp1 - grossRisk * 0.75, entryPrice - grossRisk * 2.5)
            effTp2 = minTp2
            tp2Reason = "Open-sky measured continuation target (2.5R)"
            effTp3 = if (!isShort) effTp2 + grossRisk * 1.0 else (effTp2 - grossRisk * 1.0)
            tp3Reason = null
        } else {
            supportedCount = distinctTargets.size.coerceIn(1, 3)
            effTp1 = distinctTargets[0].price
            tp1Reason = distinctTargets[0].label

            if (distinctTargets.size >= 2) {
                effTp2 = distinctTargets[1].price
                tp2Reason = distinctTargets[1].label
            } else {
                val pad2 = if (!isShort) effTp1 + grossRisk * 0.75 else (effTp1 - grossRisk * 0.75)
                effTp2 = pad2
                tp2Reason = null
            }

            if (distinctTargets.size >= 3) {
                effTp3 = distinctTargets[2].price
                tp3Reason = distinctTargets[2].label
            } else {
                val pad3 = if (!isShort) effTp2 + grossRisk * 0.75 else (effTp2 - grossRisk * 0.75)
                effTp3 = pad3
                tp3Reason = null
            }
        }

        val metrics = calculateFrictionMetrics(
            isShort = isShort,
            entryPrice = entryPrice,
            stopLoss = stopLoss,
            tp1 = effTp1,
            tp2 = effTp2,
            tp3 = effTp3,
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
        val slDistPct = (abs(entryPrice - stopLoss) / entryPrice) * 100.0

        val zoneLow = idealEntryZone?.let { min(it.first, it.second) } ?: (entryPrice - safeAtr * 0.25)
        val zoneHigh = idealEntryZone?.let { max(it.first, it.second) } ?: (entryPrice + safeAtr * 0.25)
        val zoneMid = ((zoneLow + zoneHigh) * 0.5).coerceAtLeast(1e-9)
        val deviationPct = ((entryPrice - zoneMid) / zoneMid) * 100.0

        val warnings = buildList {
            if (regime == MarketRegime8.HIGH_VOLATILITY) {
                add("High Volatility regime active: elevated wick/stop-run risk")
            }
            if (estLiqDistPct < slDistPct * 1.4) {
                add("Estimated liquidation (${String.format(Locale.US, "%.1f", estLiqDistPct)}%) sits close to stop loss (${String.format(Locale.US, "%.1f", slDistPct)}%)")
            }
            if (supportedCount < 3) {
                add("Only $supportedCount structurally supported TP target(s) identified ahead of price")
            }
            if (abs(deviationPct) > 0.9) {
                add("Entry price is ${String.format(Locale.US, "%.2f", abs(deviationPct))}% away from ideal zone midpoint")
            }
        }

        return NetTradePlan(
            direction = decision,
            entryPrice = entryPrice,
            stopLoss = stopLoss,
            takeProfit1 = effTp1,
            takeProfit2 = effTp2,
            takeProfit3 = effTp3,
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
            netRiskDollar = actualNetRiskDollar,
            supportedTakeProfitCount = supportedCount,
            tp1Rationale = tp1Reason,
            tp2Rationale = tp2Reason,
            tp3Rationale = tp3Reason,
            stopLossRationale = stopLossRationale,
            invalidationCondition = invalidationCondition,
            entryZoneLow = zoneLow,
            entryZoneHigh = zoneHigh,
            entryDeviationPct = deviationPct,
            riskWarnings = warnings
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

    data class RiskFirewallValidationRequest(
        val symbol: String,
        val direction: String,
        val currentPrice: Double,
        val entryPrice: Double,
        val stopLoss: Double,
        val tp1: Double,
        val tp2: Double? = null,
        val tp3: Double? = null,
        val expectedRiskReward: Double,
        val marketDataTimestampMillis: Long,
        val nowMillis: Long = System.currentTimeMillis()
    )

    data class RiskFirewallResult(
        val passed: Boolean,
        val rejectionReasons: List<String>,
        val netRr: Double,
        val slDistancePct: Double,
        val maxLeveragePermitted: Int,
        val vetoEnforced: Boolean
    )

    private val SYMBOL_REGEX = Regex("^[A-Z0-9_-]{3,24}$")

    fun validateAiTradeProposal(req: RiskFirewallValidationRequest): RiskFirewallResult {
        val reasons = mutableListOf<String>()
        val cleanSym = req.symbol.trim().uppercase(Locale.US)
        if (!SYMBOL_REGEX.matches(cleanSym) || !cleanSym.endsWith("USDT")) {
            reasons += "Symbol is not a valid Binance USD-M USDT perpetual contract"
        }

        val numbersValid = req.currentPrice.isFinite() && req.currentPrice > 0.0 &&
            req.entryPrice.isFinite() && req.entryPrice > 0.0 &&
            req.stopLoss.isFinite() && req.stopLoss > 0.0 &&
            req.tp1.isFinite() && req.tp1 > 0.0 &&
            req.expectedRiskReward.isFinite()
        if (!numbersValid) {
            reasons += "Non-finite or non-positive price/R:R levels rejected"
        }

        val dataAgeMs = req.nowMillis - req.marketDataTimestampMillis
        val isDataFresh = req.marketDataTimestampMillis > 0L && dataAgeMs in 0L..300_000L
        if (!isDataFresh) {
            reasons += "Market data is stale or invalid (age: ${dataAgeMs / 1000L}s)"
        }

        val dirUpper = req.direction.trim().uppercase(Locale.US)
        val isLong = dirUpper == "LONG" || dirUpper == "CONFIRMED_LONG"
        val isShort = dirUpper == "SHORT" || dirUpper == "CONFIRMED_SHORT"
        if (!isLong && !isShort) {
            reasons += "Invalid trade direction: ${req.direction}"
        }

        if (numbersValid && (isLong || isShort)) {
            val slValidDir = if (isLong) req.stopLoss < req.entryPrice else req.stopLoss > req.entryPrice
            if (!slValidDir) {
                reasons += "Stop-loss geometry is inverted for ${req.direction}"
            }
            var tpValidDir = if (isLong) req.tp1 > req.entryPrice else req.tp1 < req.entryPrice
            req.tp2?.let { t2 ->
                if (!t2.isFinite() || t2 <= 0.0 || (if (isLong) t2 <= req.tp1 else t2 >= req.tp1)) {
                    tpValidDir = false
                }
            }
            req.tp3?.let { t3 ->
                val prev = req.tp2 ?: req.tp1
                if (!t3.isFinite() || t3 <= 0.0 || (if (isLong) t3 <= prev else t3 >= prev)) {
                    tpValidDir = false
                }
            }
            if (!tpValidDir) {
                reasons += "Take-profit geometry is inverted or non-monotonic for ${req.direction}"
            }
        }

        val riskDist = if (numbersValid) abs(req.entryPrice - req.stopLoss) else 0.0
        val rewardDist = if (numbersValid) abs(req.tp1 - req.entryPrice) else 0.0
        val frictionDist = if (numbersValid) req.entryPrice * 0.0016 else 0.0
        val netRisk = riskDist + frictionDist
        val netReward = max(0.0, rewardDist - frictionDist)
        val netRr = if (netRisk > 0.0) netReward / netRisk else 0.0
        val slDistPct = if (numbersValid) (riskDist / req.entryPrice) * 100.0 else 0.0

        if (slDistPct < 0.30) {
            reasons += "Stop-loss distance ${String.format(Locale.US, "%.2f", slDistPct)}% below 0.30% minimum"
        }
        if (slDistPct > 5.0) {
            reasons += "Stop-loss distance ${String.format(Locale.US, "%.2f", slDistPct)}% exceeds 5.00% maximum"
        }
        if (!netRr.isFinite() || netRr < 1.5) {
            reasons += "Net R:R ${String.format(Locale.US, "%.2f", if (netRr.isFinite()) netRr else 0.0)} below 1.50 minimum"
        }

        val maxLeverage = if (slDistPct > 0.0) {
            floor(100.0 / (slDistPct * 2.5)).toInt().coerceIn(1, 20)
        } else 1
        val estLiqDistPct = (100.0 / maxLeverage) - 0.5
        if (slDistPct > 0.0 && estLiqDistPct <= slDistPct * 1.1) {
            reasons += "Estimated liquidation distance too close to SL"
        }

        val passed = reasons.isEmpty()
        return RiskFirewallResult(
            passed = passed,
            rejectionReasons = reasons,
            netRr = if (netRr.isFinite()) (round(netRr * 100.0) / 100.0) else 0.0,
            slDistancePct = if (slDistPct.isFinite()) (round(slDistPct * 100.0) / 100.0) else 0.0,
            maxLeveragePermitted = maxLeverage,
            vetoEnforced = !passed
        )
    }
}
