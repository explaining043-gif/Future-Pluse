package com.example.profitmanagement

import com.example.model.AdaptiveTp1Assessment
import com.example.model.AdaptiveTp1Decision
import com.example.model.DynamicProfitTarget
import com.example.model.ExchangePositionSnapshot
import com.example.model.InstrumentTradingRules
import com.example.model.PartialProfitAllocationPlan
import com.example.model.PositionMarketContext
import com.example.model.ProfitMetricsBreakdown
import com.example.model.ReversalExitAssessment
import com.example.model.ReversalExitTier
import com.example.model.StructuralProtectionAssessment
import com.example.model.TargetExecutionStatus
import com.example.model.TrendHealthSnapshot
import com.example.model.TrendLifecycleStage
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Exchange tick-size and lot-size precision helper using BigDecimal to eliminate floating-point drift.
 */
object ExchangePrecisionHelper {

    data class ValidatedOrderQty(
        val rawQty: Double,
        val adjustedQty: Double,
        val remainingQty: Double,
        val tooSmallForPartialClose: Boolean,
        val reason: String?
    )

    fun roundPriceToTick(price: Double, tickSize: Double, isShort: Boolean? = null): Double {
        if (!price.isFinite() || price <= 0.0) return price
        if (!tickSize.isFinite() || tickSize <= 0.0) return price
        val bdPrice = BigDecimal.valueOf(price)
        val bdTick = BigDecimal.valueOf(tickSize)
        val steps = bdPrice.divide(bdTick, 8, RoundingMode.HALF_UP)
        val roundedSteps = when (isShort) {
            false -> steps.setScale(0, RoundingMode.FLOOR)
            true -> steps.setScale(0, RoundingMode.CEILING)
            null -> steps.setScale(0, RoundingMode.HALF_UP)
        }
        return roundedSteps.multiply(bdTick).toDouble()
    }

    fun roundQtyDownToStep(qty: Double, qtyStep: Double): Double {
        if (!qty.isFinite() || qty <= 0.0) return 0.0
        if (!qtyStep.isFinite() || qtyStep <= 0.0) return qty
        val bdQty = BigDecimal.valueOf(qty)
        val bdStep = BigDecimal.valueOf(qtyStep)
        val steps = bdQty.divideToIntegralValue(bdStep)
        return steps.multiply(bdStep).toDouble()
    }

    fun formatByStep(value: Double, step: Double, fallbackDecimals: Int = 4): String {
        if (!value.isFinite()) return "0"
        val scale = if (step.isFinite() && step > 0.0) {
            BigDecimal.valueOf(step).stripTrailingZeros().scale().coerceIn(0, 8)
        } else {
            fallbackDecimals.coerceIn(0, 8)
        }
        return BigDecimal.valueOf(value)
            .setScale(scale, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString()
    }

    fun validatePartialOrderQty(
        positionSize: Double,
        targetClosePct: Double,
        rules: InstrumentTradingRules
    ): ValidatedOrderQty {
        val safePos = positionSize.coerceAtLeast(0.0)
        val safeMin = rules.minOrderQty.takeIf { it.isFinite() && it > 0.0 } ?: 0.001
        val safeStep = rules.qtyStep.takeIf { it.isFinite() && it > 0.0 } ?: safeMin
        val clampedPct = targetClosePct.coerceIn(0.0, 100.0)
        val rawQty = safePos * (clampedPct / 100.0)

        if (safePos <= 0.0) {
            return ValidatedOrderQty(0.0, 0.0, 0.0, true, "No open position quantity remaining.")
        }
        if (clampedPct >= 99.5) {
            val fullQty = roundQtyDownToStep(safePos, safeStep).coerceAtMost(safePos)
            return ValidatedOrderQty(
                rawQty = safePos,
                adjustedQty = fullQty.takeIf { it >= safeMin } ?: safePos,
                remainingQty = 0.0,
                tooSmallForPartialClose = false,
                reason = null
            )
        }
        if (safePos < safeMin * 2.0) {
            return ValidatedOrderQty(
                rawQty = rawQty,
                adjustedQty = 0.0,
                remainingQty = safePos,
                tooSmallForPartialClose = true,
                reason = "Position size (${formatByStep(safePos, safeStep)}) is too small to split safely above minOrderQty (${formatByStep(safeMin, safeStep)})."
            )
        }

        val steppedQty = roundQtyDownToStep(rawQty, safeStep).coerceAtMost(rules.maxOrderQty)
        val remaining = (safePos - steppedQty).coerceAtLeast(0.0)
        if (steppedQty < safeMin || remaining < safeMin) {
            return ValidatedOrderQty(
                rawQty = rawQty,
                adjustedQty = 0.0,
                remainingQty = safePos,
                tooSmallForPartialClose = true,
                reason = "Partial slice (${formatByStep(steppedQty, safeStep)}) or remaining runner (${formatByStep(remaining, safeStep)}) falls below exchange minOrderQty (${formatByStep(safeMin, safeStep)})."
            )
        }

        return ValidatedOrderQty(
            rawQty = rawQty,
            adjustedQty = steppedQty,
            remainingQty = remaining,
            tooSmallForPartialClose = false,
            reason = null
        )
    }
}

/**
 * Component D: DynamicProfitTargetAnalyzer
 * Component E: PartialProfitGuidanceEngine
 *
 * Implements ADAPTIVE TP1 logic (never fixed dollar, never universal %/ROI target)
 * using live structural liquidity walls, S&R, Fibonacci, ATR, ADX, MTF trend strength,
 * and Bybit instrument rules (minOrderQty / qtyStep / tickSize).
 */
object DynamicProfitTargetAnalyzer {

    fun analyzeTargets(
        position: ExchangePositionSnapshot,
        context: PositionMarketContext,
        initialRiskPerUnit: Double,
        roundTripCostPct: Double,
        executedPartialQtyTotal: Double,
        initialQuantity: Double,
        peakFavorablePrice: Double,
        instrumentRules: InstrumentTradingRules? = null
    ): List<DynamicProfitTarget> {
        if (!context.isDataReliable || position.avgEntryPrice <= 0.0) {
            return emptyList()
        }

        val isShort = position.side.isShort
        val entry = position.avgEntryPrice
        val currentPrice = position.effectiveMarketPrice
        val atr = context.atr14.takeIf { it.isFinite() && it > 0.0 } ?: (entry * 0.01)
        val riskUnit = initialRiskPerUnit.coerceAtLeast(atr * 0.8)

        // Gather directional structural candidates ahead of entry
        val rawCandidates = mutableListOf<Pair<Double, String>>()
        val candidatePool = if (!isShort) {
            (context.resistanceLevels + context.swingHighs + context.liquidityPoolWalls)
        } else {
            (context.supportLevels + context.swingLows + context.liquidityPoolWalls)
        }
            .filter { it.isFinite() && it > 0.0 }
            .distinct()

        for (lvl in candidatePool) {
            val isAhead = if (!isShort) lvl > entry + (atr * 0.4) else lvl < entry - (atr * 0.4)
            if (isAhead) {
                val label = when {
                    lvl in context.liquidityPoolWalls -> "Liquidity Pool Wall"
                    !isShort && lvl in context.resistanceLevels -> "Structural Resistance"
                    isShort && lvl in context.supportLevels -> "Structural Support"
                    else -> "Swing Structure Level"
                }
                // Buffer just ahead of liquidity/S&R wall to improve fill probability
                val buffered = if (!isShort) lvl - (atr * 0.12) else lvl + (atr * 0.12)
                if ((!isShort && buffered > entry + atr * 0.3) || (isShort && buffered < entry - atr * 0.3)) {
                    rawCandidates += buffered to label
                }
            }
        }

        // Fibonacci extensions ahead of entry
        for (fib in context.fibExtensionTargets.filter { it.isFinite() && it > 0.0 }) {
            val isAhead = if (!isShort) fib > entry + (atr * 0.8) else fib < entry - (atr * 0.8)
            if (isAhead) {
                rawCandidates += fib to "Fibonacci Extension"
            }
        }

        // Volatility-adaptive structural fallback expansion only when S&R / Fib / Liquidity are sparse
        val regimeExpansionScale = when {
            context.adx14 >= 32.0 -> 1.18
            context.adx14 < 18.0 -> 0.82
            else -> 1.0
        }
        val rMultiples = listOf(
            (1.4 * regimeExpansionScale) to "Volatility Expansion Floor",
            (2.4 * regimeExpansionScale) to "Measured Trend Expansion",
            (3.6 * regimeExpansionScale) to "Extended Structure Target"
        )
        for ((mult, lbl) in rMultiples) {
            val price = if (!isShort) entry + (riskUnit * mult) else entry - (riskUnit * mult)
            if (price > 0.0) {
                rawCandidates += price to lbl
            }
        }

        val sorted = if (!isShort) {
            rawCandidates.sortedBy { it.first }
        } else {
            rawCandidates.sortedByDescending { it.first }
        }

        val selected = mutableListOf<Pair<Double, String>>()
        val minStep = maxOf(atr * 0.65, riskUnit * 0.55)
        for (cand in sorted) {
            if (selected.isEmpty()) {
                selected += cand
            } else {
                val prev = selected.last().first
                if (abs(cand.first - prev) >= minStep) {
                    selected += cand
                }
            }
            if (selected.size == 3) break
        }

        while (selected.size < 3) {
            val idx = selected.size + 1
            val mult = idx * 1.35 * regimeExpansionScale
            val fallbackPrice = if (!isShort) entry + (riskUnit * mult) else maxOf(entry * 0.05, entry - (riskUnit * mult))
            selected += fallbackPrice to "${String.format(Locale.US, "%.1f", mult)}R ATR Projection"
        }

        val allocations = PartialProfitGuidanceEngine.computeAdaptiveAllocations(
            context = context,
            trendHealthScore = null,
            reversalScore = context.reversalAnalysis?.reversalRiskScore ?: 0
        )
        val closedRatio = if (initialQuantity > 0.0) (executedPartialQtyTotal / initialQuantity).coerceIn(0.0, 1.0) else 0.0
        val costRatio = roundTripCostPct.coerceAtLeast(0.0) / 100.0
        val tick = instrumentRules?.tickSize ?: 0.0

        return selected.mapIndexed { idx, (rawTargetPrice, rationale) ->
            val targetPrice = if (tick > 0.0) {
                ExchangePrecisionHelper.roundPriceToTick(rawTargetPrice, tick, isShort)
            } else rawTargetPrice

            val tpIndex = idx + 1
            val bookPct = when (tpIndex) {
                1 -> allocations.first
                2 -> allocations.second
                else -> allocations.third
            }
            val rawSuggestedQty = (position.size * (bookPct / 100.0)).coerceAtMost(position.size)
            val suggestedQty = if (instrumentRules != null) {
                val validated = ExchangePrecisionHelper.validatePartialOrderQty(position.size, bookPct, instrumentRules)
                if (!validated.tooSmallForPartialClose) validated.adjustedQty else rawSuggestedQty
            } else {
                rawSuggestedQty
            }
            val grossMovePerUnit = if (!isShort) targetPrice - entry else entry - targetPrice
            val netMovePerUnit = grossMovePerUnit - (entry * costRatio)
            val netRr = if (riskUnit > 0.0) netMovePerUnit / riskUnit else 0.0
            val estNetUsd = netMovePerUnit * suggestedQty

            val distPct = if (currentPrice > 0.0) {
                val signedDist = if (!isShort) (targetPrice - currentPrice) / currentPrice else (currentPrice - targetPrice) / currentPrice
                signedDist * 100.0
            } else 0.0

            val totalSpan = abs(targetPrice - entry).coerceAtLeast(1e-9)
            val currentFavMove = if (!isShort) currentPrice - entry else entry - currentPrice
            val progress = (currentFavMove / totalSpan).coerceIn(0.0, 1.0)

            val reached = if (!isShort) {
                currentPrice >= targetPrice || peakFavorablePrice >= targetPrice
            } else {
                currentPrice <= targetPrice || peakFavorablePrice <= targetPrice
            }

            // CRITICAL INVARIANT: Never mark TP executed from price touch alone!
            // Only mark PARTIALLY_BOOKED_CONFIRMED if Bybit quantity actually decreased proportionally.
            val cumulativeThresholdRatio = when (tpIndex) {
                1 -> (allocations.first * 0.5) / 100.0
                2 -> ((allocations.first + allocations.second * 0.5)) / 100.0
                else -> 0.90
            }

            val exchangeTp = position.exchangeTakeProfit
            val isManualOverride = exchangeTp != null && tpIndex == 1 &&
                abs(exchangeTp - targetPrice) > atr * 0.35

            val status = when {
                executedPartialQtyTotal > 0.0 && closedRatio >= cumulativeThresholdRatio ->
                    TargetExecutionStatus.PARTIALLY_BOOKED_CONFIRMED
                reached -> TargetExecutionStatus.REACHED_UNCONFIRMED
                distPct in -0.25..0.65 -> TargetExecutionStatus.APPROACHING
                isManualOverride -> TargetExecutionStatus.BYPASSED_OR_REPLACED
                else -> TargetExecutionStatus.PENDING
            }

            val confidence = computeTargetConfidence(
                tpIndex = tpIndex,
                netRr = netRr,
                adx14 = context.adx14,
                alignedCount = context.mtfConditions.count { it.isAlignedWithPosition },
                totalMtf = context.mtfConditions.size.coerceAtLeast(1)
            )

            DynamicProfitTarget(
                tpIndex = tpIndex,
                targetPrice = targetPrice,
                rationale = rationale,
                netRiskReward = netRr,
                suggestedBookPct = bookPct,
                suggestedBookQty = suggestedQty,
                estNetProfitAtTargetUsd = estNetUsd,
                confidencePct = confidence,
                status = status,
                distancePct = distPct,
                progressRatio = progress
            )
        }
    }

    /**
     * Evaluates Adaptive TP1 dynamically:
     * - No fixed dollar / % / ROI / universal partial-close percentage.
     * - Holds for expansion if strong trend & clear runway with no nearby wall.
     * - Recommends dynamic partial close % when price reaches/tests TP1 or obstacle/exhaustion emerges.
     * - Validates exact Bybit qtyStep/minOrderQty and provides small-position alternatives.
     * - Locks out duplicate TP1 recommendations once tp1Completed == true.
     */
    fun evaluateAdaptiveTp1(
        position: ExchangePositionSnapshot,
        context: PositionMarketContext,
        metrics: ProfitMetricsBreakdown,
        targets: List<DynamicProfitTarget>,
        structuralProtection: StructuralProtectionAssessment,
        trendHealth: TrendHealthSnapshot,
        reversalAssessment: ReversalExitAssessment,
        tp1Completed: Boolean,
        instrumentRules: InstrumentTradingRules? = null
    ): AdaptiveTp1Assessment {
        val rules = instrumentRules ?: InstrumentTradingRules(symbol = position.symbol)
        val tp1Target = targets.firstOrNull()
        val tp1Price = tp1Target?.targetPrice ?: position.effectiveMarketPrice
        val currentPrice = position.effectiveMarketPrice
        val isShort = position.side.isShort
        val atr = context.atr14.takeIf { it.isFinite() && it > 0.0 } ?: (position.avgEntryPrice * 0.01)

        if (tp1Completed) {
            return AdaptiveTp1Assessment(
                tp1Price = tp1Price,
                tp1Completed = true,
                decision = AdaptiveTp1Decision.COMPLETED_LOCKED,
                recommendedClosePct = 0.0,
                rawRecommendedQty = 0.0,
                adjustedCloseQty = 0.0,
                remainingQtyAfterTp1 = position.size,
                estimatedGrossPnlUsd = 0.0,
                estimatedNetPnlUsd = 0.0,
                estimatedFeesAndFundingUsd = 0.0,
                expectedNetRrAtTp1 = tp1Target?.netRiskReward ?: metrics.currentRMultiple,
                shouldHoldInsteadOfTp1 = false,
                tooSmallForPartialClose = false,
                smallPositionAlternative = null,
                rationale = "TP1 already executed & verified on exchange. Adaptive Profit Runner now manages remaining ${ExchangePrecisionHelper.formatByStep(position.size, rules.qtyStep)} ${position.symbol}.",
                supportingSignals = listOf("TP1 lockout active", "Profit Runner managing remaining exposure")
            )
        }

        val nearestWall = structuralProtection.nearestOpposingLiquidityWall
        val wallDistanceAtr = if (nearestWall != null && atr > 0.0) {
            val signed = if (!isShort) nearestWall - currentPrice else currentPrice - nearestWall
            if (signed >= -atr * 0.15) abs(signed) / atr else Double.POSITIVE_INFINITY
        } else Double.POSITIVE_INFINITY

        val healthyMatureStageRunway = context.trendLifecycleStage == TrendLifecycleStage.MATURE_TREND ||
            ((context.trendLifecycleStage == TrendLifecycleStage.EXHAUSTED_TREND ||
                context.trendLifecycleStage == TrendLifecycleStage.TREND_EXHAUSTION) &&
                trendHealth.momentumState == "Healthy Expansion" &&
                reversalAssessment.reversalRiskScore < 30)

        val strongRunwayNoObstacle = trendHealth.trendStrengthScore >= 74 &&
            trendHealth.emaAlignmentAligned &&
            context.adx14 >= 26.0 &&
            reversalAssessment.reversalRiskScore < 35 &&
            wallDistanceAtr > 1.0 &&
            (context.trendLifecycleStage == TrendLifecycleStage.EARLY_FORMATION ||
                context.trendLifecycleStage == TrendLifecycleStage.EARLY_EXPANSION ||
                context.trendLifecycleStage == TrendLifecycleStage.EARLY_TREND ||
                context.trendLifecycleStage == TrendLifecycleStage.TREND_EXPANSION ||
                context.trendLifecycleStage == TrendLifecycleStage.ACTIVE_TREND ||
                healthyMatureStageRunway ||
                context.trendLifecycleStage == null)

        val inNetProfit = metrics.estimatedNetUnrealizedPnlUsd > 0.0
        val tp1Reached = tp1Target?.status == TargetExecutionStatus.REACHED_UNCONFIRMED
        val tp1Approaching = tp1Target?.status == TargetExecutionStatus.APPROACHING
        val obstacleVeryClose = wallDistanceAtr <= 0.55 && inNetProfit && metrics.currentRMultiple >= 0.75
        val lateStageWithWeakness = (context.trendLifecycleStage == TrendLifecycleStage.MATURE_TREND ||
            context.trendLifecycleStage == TrendLifecycleStage.EXHAUSTED_TREND ||
            context.trendLifecycleStage == TrendLifecycleStage.TREND_EXHAUSTION) &&
            (!trendHealth.emaAlignmentAligned ||
                trendHealth.momentumState != "Healthy Expansion" ||
                context.adx14 < 22.0 ||
                wallDistanceAtr <= 1.0)
        val weakeningInProfit = (reversalAssessment.tier == ReversalExitTier.MOMENTUM_WEAKENING ||
            reversalAssessment.tier == ReversalExitTier.EARLY_REVERSAL_WARNING ||
            lateStageWithWeakness) &&
            inNetProfit && metrics.currentRMultiple >= 0.65

        val dynamicClosePct = computeDynamicTp1ClosePct(
            trendHealthScore = trendHealth.trendStrengthScore,
            reversalRiskScore = reversalAssessment.reversalRiskScore,
            adx14 = context.adx14,
            wallDistanceAtr = wallDistanceAtr,
            stage = context.trendLifecycleStage
        )

        val shouldHoldForExpansion = strongRunwayNoObstacle &&
            (!tp1Reached || reversalAssessment.tier == ReversalExitTier.NORMAL_PULLBACK) &&
            !obstacleVeryClose &&
            metrics.currentRMultiple < 2.2

        val wantsPartialTp1Now = inNetProfit && !shouldHoldForExpansion && (
            tp1Reached ||
                (tp1Approaching && reversalAssessment.reversalRiskScore >= 40) ||
                weakeningInProfit
            )

        val validated = ExchangePrecisionHelper.validatePartialOrderQty(
            positionSize = position.size,
            targetClosePct = dynamicClosePct,
            rules = rules
        )

        val priceDiffPerUnit = if (!isShort) currentPrice - position.avgEntryPrice else position.avgEntryPrice - currentPrice
        val closeQtyForCalc = if (validated.adjustedQty > 0.0) validated.adjustedQty else position.size
        val ratioOfCurrent = if (position.size > 0.0) (closeQtyForCalc / position.size).coerceIn(0.0, 1.0) else 0.0
        val sliceGross = priceDiffPerUnit * closeQtyForCalc
        val sliceCost = (metrics.estimatedEntryFeeUsd + metrics.estimatedExitFeeUsd + metrics.estimatedExitSlippageUsd + metrics.estimatedFundingCostUsd) * ratioOfCurrent
        val sliceNet = sliceGross - sliceCost

        val supporting = buildList {
            add("Trend Health ${trendHealth.trendStrengthScore}/100 • ADX ${String.format(Locale.US, "%.1f", context.adx14)}")
            if (nearestWall != null) {
                add("Nearest opposing liquidity/S&R: ${ExchangePrecisionHelper.formatByStep(nearestWall, rules.tickSize)} (${String.format(Locale.US, "%.2f", wallDistanceAtr)}x ATR)")
            } else {
                add("Open structural runway ahead (no close liquidity wall)")
            }
            add("Reversal Risk: ${reversalAssessment.reversalRiskScore}/100 (${reversalAssessment.tier.label})")
            tp1Target?.let { add("Structural TP1 anchor: ${ExchangePrecisionHelper.formatByStep(it.targetPrice, rules.tickSize)} (${it.rationale})") }
        }

        if (wantsPartialTp1Now && validated.tooSmallForPartialClose) {
            val useFullExit = reversalAssessment.tier.severityRank >= ReversalExitTier.EARLY_REVERSAL_WARNING.severityRank
            val decision = if (useFullExit) {
                AdaptiveTp1Decision.FULL_EXIT_SMALL_POSITION
            } else {
                AdaptiveTp1Decision.HOLD_AND_MOVE_SL_INSTEAD
            }
            val altMsg = if (useFullExit) {
                "Position too small to split (${validated.reason}); reversal pressure warrants 100% exit upon confirmation."
            } else {
                "Position too small to split (${validated.reason}); hold 100% and tighten SL to fee-aware net break-even / trailing floor."
            }
            return AdaptiveTp1Assessment(
                tp1Price = tp1Price,
                tp1Completed = false,
                decision = decision,
                recommendedClosePct = if (useFullExit) 100.0 else 0.0,
                rawRecommendedQty = validated.rawQty,
                adjustedCloseQty = if (useFullExit) position.size else 0.0,
                remainingQtyAfterTp1 = if (useFullExit) 0.0 else position.size,
                estimatedGrossPnlUsd = priceDiffPerUnit * position.size,
                estimatedNetPnlUsd = metrics.estimatedNetUnrealizedPnlUsd,
                estimatedFeesAndFundingUsd = metrics.estimatedEntryFeeUsd + metrics.estimatedExitFeeUsd + metrics.estimatedExitSlippageUsd + metrics.estimatedFundingCostUsd,
                expectedNetRrAtTp1 = metrics.currentRMultiple,
                shouldHoldInsteadOfTp1 = !useFullExit,
                tooSmallForPartialClose = true,
                smallPositionAlternative = altMsg,
                rationale = altMsg,
                supportingSignals = supporting
            )
        }

        val finalDecision = when {
            wantsPartialTp1Now -> AdaptiveTp1Decision.TAKE_PARTIAL_TP1
            else -> AdaptiveTp1Decision.HOLD_FOR_EXPANSION
        }

        val rationale = when (finalDecision) {
            AdaptiveTp1Decision.TAKE_PARTIAL_TP1 ->
                "Adaptive TP1 recommends securing ${dynamicClosePct.toInt()}% (${ExchangePrecisionHelper.formatByStep(validated.adjustedQty, rules.qtyStep)} ${position.symbol}) and keeping ${ExchangePrecisionHelper.formatByStep(validated.remainingQty, rules.qtyStep)} as an adaptive runner."
            AdaptiveTp1Decision.HOLD_FOR_EXPANSION ->
                if (strongRunwayNoObstacle && tp1Reached) {
                    "Price reached initial projection, but strong continuation (Health ${trendHealth.trendStrengthScore}/100, clear runway) favors holding for further expansion rather than cutting early."
                } else {
                    "Adaptive TP1 holds exposure (${dynamicClosePct.toInt()}% planned scale near ${ExchangePrecisionHelper.formatByStep(tp1Price, rules.tickSize)}) while trend remains aligned."
                }
            else -> "TP1 monitoring active."
        }

        return AdaptiveTp1Assessment(
            tp1Price = tp1Price,
            tp1Completed = false,
            decision = finalDecision,
            recommendedClosePct = if (finalDecision == AdaptiveTp1Decision.TAKE_PARTIAL_TP1) dynamicClosePct else 0.0,
            rawRecommendedQty = validated.rawQty,
            adjustedCloseQty = if (finalDecision == AdaptiveTp1Decision.TAKE_PARTIAL_TP1) validated.adjustedQty else 0.0,
            remainingQtyAfterTp1 = if (finalDecision == AdaptiveTp1Decision.TAKE_PARTIAL_TP1) validated.remainingQty else position.size,
            estimatedGrossPnlUsd = sliceGross,
            estimatedNetPnlUsd = sliceNet,
            estimatedFeesAndFundingUsd = sliceCost,
            expectedNetRrAtTp1 = tp1Target?.netRiskReward ?: metrics.currentRMultiple,
            shouldHoldInsteadOfTp1 = finalDecision == AdaptiveTp1Decision.HOLD_FOR_EXPANSION,
            tooSmallForPartialClose = false,
            smallPositionAlternative = null,
            rationale = rationale,
            supportingSignals = supporting
        )
    }

    /**
     * Dynamically calculates TP1 partial-close percentage (20%..65%) from live trend & risk telemetry.
     * Never uses a universal fixed percentage.
     */
    fun computeDynamicTp1ClosePct(
        trendHealthScore: Int,
        reversalRiskScore: Int,
        adx14: Double,
        wallDistanceAtr: Double,
        stage: TrendLifecycleStage?
    ): Double {
        var pct = 35.0
        // Stronger trend retains larger runner -> smaller TP1 slice
        pct -= ((trendHealthScore - 55) * 0.25)
        if (adx14 >= 30.0) pct -= 5.0 else if (adx14 < 18.0) pct += 8.0 else if (adx14 <= 21.0) pct += 4.0
        // Closer opposing wall or rising reversal risk books slightly more
        if (wallDistanceAtr <= 0.65) pct += 10.0
        if (reversalRiskScore >= 40) pct += ((reversalRiskScore - 35) * 0.35)
        pct += when (stage) {
            TrendLifecycleStage.EARLY_TREND,
            TrendLifecycleStage.EARLY_FORMATION,
            TrendLifecycleStage.EARLY_EXPANSION -> -6.0
            TrendLifecycleStage.ACTIVE_TREND,
            TrendLifecycleStage.TREND_EXPANSION -> -2.0
            TrendLifecycleStage.MATURE_TREND -> 6.0
            TrendLifecycleStage.EXHAUSTED_TREND,
            TrendLifecycleStage.TREND_EXHAUSTION,
            TrendLifecycleStage.REVERSAL_NEW_TREND,
            TrendLifecycleStage.REVERSAL_CONFIRMED -> 12.0
            null -> 0.0
        }
        val roundedStep5 = (pct / 5.0).roundToInt() * 5.0
        return roundedStep5.coerceIn(20.0, 65.0)
    }

    private fun computeTargetConfidence(
        tpIndex: Int,
        netRr: Double,
        adx14: Double,
        alignedCount: Int,
        totalMtf: Int
    ): Int {
        val base = when (tpIndex) {
            1 -> 78
            2 -> 64
            else -> 48
        }
        val adxAdj = if (adx14 >= 25.0) 8 else if (adx14 < 16.0) -10 else 0
        val mtfRatio = alignedCount.toDouble() / totalMtf.toDouble()
        val mtfAdj = ((mtfRatio - 0.5) * 16.0).roundToInt()
        val rrPenalty = if (netRr < 0.5) -15 else 0
        return (base + adxAdj + mtfAdj + rrPenalty).coerceIn(15, 95)
    }
}

object PartialProfitGuidanceEngine {

    fun computeAdaptiveAllocations(
        context: PositionMarketContext,
        trendHealthScore: Int? = null,
        reversalScore: Int = 0
    ): Triple<Double, Double, Double> {
        val health = trendHealthScore ?: when {
            context.adx14 >= 30.0 -> 78
            context.adx14 >= 22.0 -> 64
            else -> 45
        }
        val tp1 = DynamicProfitTargetAnalyzer.computeDynamicTp1ClosePct(
            trendHealthScore = health,
            reversalRiskScore = reversalScore,
            adx14 = context.adx14,
            wallDistanceAtr = 1.5,
            stage = context.trendLifecycleStage
        )
        val remaining = (100.0 - tp1).coerceAtLeast(20.0)
        val tp2 = (remaining * 0.55).roundToInt().toDouble().coerceAtLeast(15.0)
        val tp3 = (100.0 - tp1 - tp2).coerceAtLeast(10.0)
        val sum = tp1 + tp2 + tp3
        return if (sum > 100.0) {
            val scale = 100.0 / sum
            Triple(tp1 * scale, tp2 * scale, tp3 * scale)
        } else {
            Triple(tp1, tp2, tp3)
        }
    }

    /**
     * Retained for backward compatibility with existing callers/tests.
     */
    fun computeDefaultAllocations(stage: TrendLifecycleStage?): Triple<Double, Double, Double> {
        return when (stage) {
            TrendLifecycleStage.EARLY_TREND,
            TrendLifecycleStage.EARLY_FORMATION,
            TrendLifecycleStage.EARLY_EXPANSION,
            TrendLifecycleStage.ACTIVE_TREND,
            TrendLifecycleStage.TREND_EXPANSION -> Triple(35.0, 35.0, 30.0)
            TrendLifecycleStage.MATURE_TREND -> Triple(45.0, 35.0, 20.0)
            TrendLifecycleStage.EXHAUSTED_TREND,
            TrendLifecycleStage.TREND_EXHAUSTION,
            TrendLifecycleStage.REVERSAL_NEW_TREND,
            TrendLifecycleStage.REVERSAL_CONFIRMED -> Triple(50.0, 35.0, 15.0)
            null -> Triple(40.0, 30.0, 30.0)
        }
    }

    fun buildPlan(
        position: ExchangePositionSnapshot,
        targets: List<DynamicProfitTarget>,
        initialQuantity: Double,
        executedPartialQtyTotal: Double
    ): PartialProfitAllocationPlan {
        val remaining = position.size.coerceAtLeast(0.0)
        val rawAlloc = Triple(
            targets.getOrNull(0)?.suggestedBookPct ?: 35.0,
            targets.getOrNull(1)?.suggestedBookPct ?: 35.0,
            targets.getOrNull(2)?.suggestedBookPct ?: 30.0
        )
        val totalPct = rawAlloc.first + rawAlloc.second + rawAlloc.third
        val scale = if (totalPct > 100.0) 100.0 / totalPct else 1.0
        val tp1Pct = rawAlloc.first * scale
        val tp2Pct = rawAlloc.second * scale
        val tp3Pct = rawAlloc.third * scale
        val runnerReserve = (100.0 - (tp1Pct + tp2Pct + tp3Pct)).coerceAtLeast(0.0)

        val nextUnbooked = targets.firstOrNull {
            it.status != TargetExecutionStatus.PARTIALLY_BOOKED_CONFIRMED
        }
        val nextQty = if (nextUnbooked != null) {
            (remaining * (nextUnbooked.suggestedBookPct / 100.0)).coerceAtMost(remaining)
        } else 0.0

        val note = when {
            nextUnbooked == null -> "All targets accounted for; Adaptive Profit Runner manages trailing protection."
            nextUnbooked.status == TargetExecutionStatus.REACHED_UNCONFIRMED ->
                "TP${nextUnbooked.tpIndex} reached on market; confirm ${nextUnbooked.suggestedBookPct.toInt()}% (~${String.format(Locale.US, "%.4f", nextQty)} ${position.symbol}) or hold runner if strong continuation."
            else ->
                "Adaptive Plan: ${tp1Pct.toInt()}% TP1 / ${tp2Pct.toInt()}% TP2 / ${tp3Pct.toInt()}% TP3 (confirmed closed: ${String.format(Locale.US, "%.4f", executedPartialQtyTotal)} / ${String.format(Locale.US, "%.4f", initialQuantity)})."
        }

        return PartialProfitAllocationPlan(
            remainingQty = remaining,
            confirmedClosedQty = executedPartialQtyTotal.coerceAtLeast(0.0),
            tp1Pct = tp1Pct,
            tp2Pct = tp2Pct,
            tp3Pct = tp3Pct,
            runnerReservePct = runnerReserve,
            nextRecommendedTpIndex = nextUnbooked?.tpIndex,
            nextRecommendedQty = nextQty,
            note = note
        )
    }
}
