package com.example.profitmanagement

import com.example.model.DynamicProfitTarget
import com.example.model.ExchangePositionSnapshot
import com.example.model.PartialProfitAllocationPlan
import com.example.model.PositionMarketContext
import com.example.model.ProfitPositionSide
import com.example.model.TargetExecutionStatus
import com.example.model.TrendLifecycleStage
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Component D: DynamicProfitTargetAnalyzer
 * Component E: PartialProfitGuidanceEngine
 *
 * Computes TP1, TP2, TP3 from market structure, S&R, liquidity walls, Fibonacci extensions,
 * ATR volatility, and net R:R. Never marks any TP as executed until exchange quantity drops.
 */
object DynamicProfitTargetAnalyzer {

    fun analyzeTargets(
        position: ExchangePositionSnapshot,
        context: PositionMarketContext,
        initialRiskPerUnit: Double,
        roundTripCostPct: Double,
        executedPartialQtyTotal: Double,
        initialQuantity: Double,
        peakFavorablePrice: Double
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

        // ATR + R-multiple anchors ensure 3 clean progressive targets even if sparse S&R
        val rMultiples = listOf(
            1.4 to "1.4R Net Risk-Reward",
            2.4 to "2.4R Structural Expansion",
            3.6 to "3.6R Extended Trend Runner"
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
            val mult = idx * 1.35
            val fallbackPrice = if (!isShort) entry + (riskUnit * mult) else maxOf(entry * 0.05, entry - (riskUnit * mult))
            selected += fallbackPrice to "${String.format(Locale.US, "%.1f", mult)}R ATR Target"
        }

        val allocations = PartialProfitGuidanceEngine.computeDefaultAllocations(context.trendLifecycleStage)
        val closedRatio = if (initialQuantity > 0.0) (executedPartialQtyTotal / initialQuantity).coerceIn(0.0, 1.0) else 0.0
        val costRatio = roundTripCostPct.coerceAtLeast(0.0) / 100.0

        return selected.mapIndexed { idx, (targetPrice, rationale) ->
            val tpIndex = idx + 1
            val bookPct = when (tpIndex) {
                1 -> allocations.first
                2 -> allocations.second
                else -> allocations.third
            }
            val suggestedQty = (position.size * (bookPct / 100.0)).coerceAtMost(position.size)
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

    /**
     * Returns (TP1%, TP2%, TP3%) summing <= 100%.
     */
    fun computeDefaultAllocations(stage: TrendLifecycleStage?): Triple<Double, Double, Double> {
        return when (stage) {
            TrendLifecycleStage.EARLY_TREND,
            TrendLifecycleStage.ACTIVE_TREND -> Triple(35.0, 35.0, 30.0) // Keep meaningful runner
            TrendLifecycleStage.MATURE_TREND -> Triple(45.0, 35.0, 20.0)
            TrendLifecycleStage.EXHAUSTED_TREND,
            TrendLifecycleStage.REVERSAL_NEW_TREND -> Triple(50.0, 35.0, 15.0)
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
            targets.getOrNull(0)?.suggestedBookPct ?: 40.0,
            targets.getOrNull(1)?.suggestedBookPct ?: 30.0,
            targets.getOrNull(2)?.suggestedBookPct ?: 30.0
        )
        // Enforce <= 100% invariant strictly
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
            nextUnbooked == null -> "All targets accounted for; monitor runner stop protection."
            nextUnbooked.status == TargetExecutionStatus.REACHED_UNCONFIRMED ->
                "TP${nextUnbooked.tpIndex} reached on market; consider booking ${nextUnbooked.suggestedBookPct.toInt()}% (~${String.format(Locale.US, "%.4f", nextQty)} ${position.symbol}). Status stays unconfirmed until Bybit quantity drops."
            else ->
                "Plan: ${tp1Pct.toInt()}% TP1 / ${tp2Pct.toInt()}% TP2 / ${tp3Pct.toInt()}% TP3 (confirmed closed: ${String.format(Locale.US, "%.4f", executedPartialQtyTotal)} / ${String.format(Locale.US, "%.4f", initialQuantity)})."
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
