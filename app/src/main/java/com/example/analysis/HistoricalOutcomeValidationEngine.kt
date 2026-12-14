package com.example.analysis

import com.example.model.Candle
import com.example.model.HistoricalOutcomeStats
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

class HistoricalOutcomeValidationEngine {
    private val takerFeePctPerSide: Double = 0.05
    private val slippagePctPerSide: Double = 0.02
    private val fundingPctPer8h: Double = 0.01
    private val maxHoldingBars: Int = 30

    private data class SimulatedTrade(
        val netReturnPct: Double,
        val rMultiple: Double,
        val costPct: Double
    )

    fun backtestHistoricalOutcomes(
        candles: List<Candle>,
        targetTimeframe: String = "15m",
        leverage: Double = 5.0
    ): HistoricalOutcomeStats {
        val n = candles.size
        if (n < 80) return buildInsufficientDataStats()

        val stepMs = HistoricalDataIntegrityEngine.getTimeframeStepMs(targetTimeframe)
        val closes = candles.map { it.close }
        val ema20 = TechnicalAnalyzer.computeEma(closes, 20)
        val ema50 = TechnicalAnalyzer.computeEma(closes, 50)
        val atrs = TechnicalAnalyzer.computeAtr(candles, 14)

        val trades = mutableListOf<SimulatedTrade>()
        val barsHeldList = mutableListOf<Int>()

        var winningTrades = 0
        var grossProfit = 0.0
        var grossLoss = 0.0
        var totalR = 0.0
        var maxDrawdown = 0.0
        var peakEquity = 1000.0
        var currentEquity = 1000.0

        var tp1Count = 0
        var tp2Count = 0
        var tp3Count = 0
        var slCount = 0
        var breakevenCount = 0
        var ambiguousCount = 0
        var liquidationCount = 0
        var totalCostPct = 0.0
        var totalMfeR = 0.0
        var totalMaeR = 0.0

        var cooldownUntil = 0
        val effLeverage = leverage.coerceIn(1.0, 20.0)
        val liquidationMovePct = (100.0 / effLeverage) * 0.85

        for (i in 50 until (n - maxHoldingBars)) {
            if (i < cooldownUntil) continue

            val c = candles[i]
            val prev = candles[i - 1]
            val e20 = ema20.getOrNull(i) ?: continue
            val e50 = ema50.getOrNull(i) ?: continue
            val atr = atrs.getOrNull(i) ?: (c.high - c.low)
            if (atr <= 0.0 || c.close <= 0.0) continue

            val isBullishTrigger = e20 > e50 && prev.low <= e20 && c.close > e20 && c.close > c.open
            val isBearishTrigger = e20 < e50 && prev.high >= e20 && c.close < e20 && c.close < c.open
            if (!isBullishTrigger && !isBearishTrigger) continue

            val isLong = isBullishTrigger
            val entryPrice = if (isLong) {
                c.close * (1.0 + slippagePctPerSide / 100.0)
            } else {
                c.close * (1.0 - slippagePctPerSide / 100.0)
            }
            val riskDist = atr * 1.5
            if (riskDist <= 0.0 || entryPrice <= 0.0) continue

            var activeSl = if (isLong) entryPrice - riskDist else entryPrice + riskDist
            val tp1Price = if (isLong) entryPrice + atr * 1.5 else entryPrice - atr * 1.5
            val tp2Price = if (isLong) entryPrice + atr * 3.0 else entryPrice - atr * 3.0
            val tp3Price = if (isLong) entryPrice + atr * 4.5 else entryPrice - atr * 4.5

            var tp1Hit = false
            var tp2Hit = false
            var tp3Hit = false
            var remainingWeight = 1.0
            var realizedRawPct = 0.0
            var barsInTrade = 0
            var mfePrice = entryPrice
            var maePrice = entryPrice
            var liquidated = false
            var slExited = false

            for (j in (i + 1)..(i + maxHoldingBars)) {
                barsInTrade++
                val bar = candles[j]

                if (isLong) {
                    if (bar.high > mfePrice) mfePrice = bar.high
                    if (bar.low < maePrice) maePrice = bar.low

                    val maePctNow = ((entryPrice - bar.low) / entryPrice) * 100.0
                    if (maePctNow >= liquidationMovePct) {
                        realizedRawPct += remainingWeight * (-liquidationMovePct)
                        remainingWeight = 0.0
                        liquidated = true
                        liquidationCount++
                        slExited = true
                        break
                    }

                    val hitsSl = bar.low <= activeSl
                    val hitsNextTp = (!tp1Hit && bar.high >= tp1Price) || (tp1Hit && !tp2Hit && bar.high >= tp2Price) || (tp2Hit && !tp3Hit && bar.high >= tp3Price)
                    if (hitsSl && hitsNextTp) {
                        ambiguousCount++
                    }
                    // Conservative ambiguity resolution: stop-loss evaluates before take-profits within the same bar
                    if (hitsSl) {
                        val legRet = ((activeSl - entryPrice) / entryPrice) * 100.0
                        realizedRawPct += remainingWeight * legRet
                        remainingWeight = 0.0
                        if (tp1Hit && abs(activeSl - entryPrice) < 1e-9) {
                            breakevenCount++
                        } else {
                            slExited = true
                        }
                        break
                    }

                    if (!tp1Hit && bar.high >= tp1Price) {
                        tp1Hit = true
                        val legRet = ((tp1Price - entryPrice) / entryPrice) * 100.0
                        realizedRawPct += 0.40 * legRet
                        remainingWeight -= 0.40
                        activeSl = entryPrice // Move stop on remainder to breakeven
                    }
                    if (!tp2Hit && bar.high >= tp2Price) {
                        tp2Hit = true
                        val legRet = ((tp2Price - entryPrice) / entryPrice) * 100.0
                        realizedRawPct += 0.40 * legRet
                        remainingWeight -= 0.40
                    }
                    if (!tp3Hit && bar.high >= tp3Price) {
                        tp3Hit = true
                        val legRet = ((tp3Price - entryPrice) / entryPrice) * 100.0
                        realizedRawPct += remainingWeight * legRet
                        remainingWeight = 0.0
                        break
                    }
                } else {
                    if (bar.low < mfePrice) mfePrice = bar.low
                    if (bar.high > maePrice) maePrice = bar.high

                    val maePctNow = ((bar.high - entryPrice) / entryPrice) * 100.0
                    if (maePctNow >= liquidationMovePct) {
                        realizedRawPct += remainingWeight * (-liquidationMovePct)
                        remainingWeight = 0.0
                        liquidated = true
                        liquidationCount++
                        slExited = true
                        break
                    }

                    val hitsSl = bar.high >= activeSl
                    val hitsNextTp = (!tp1Hit && bar.low <= tp1Price) || (tp1Hit && !tp2Hit && bar.low <= tp2Price) || (tp2Hit && !tp3Hit && bar.low <= tp3Price)
                    if (hitsSl && hitsNextTp) {
                        ambiguousCount++
                    }
                    if (hitsSl) {
                        val legRet = ((entryPrice - activeSl) / entryPrice) * 100.0
                        realizedRawPct += remainingWeight * legRet
                        remainingWeight = 0.0
                        if (tp1Hit && abs(activeSl - entryPrice) < 1e-9) {
                            breakevenCount++
                        } else {
                            slExited = true
                        }
                        break
                    }

                    if (!tp1Hit && bar.low <= tp1Price) {
                        tp1Hit = true
                        val legRet = ((entryPrice - tp1Price) / entryPrice) * 100.0
                        realizedRawPct += 0.40 * legRet
                        remainingWeight -= 0.40
                        activeSl = entryPrice
                    }
                    if (!tp2Hit && bar.low <= tp2Price) {
                        tp2Hit = true
                        val legRet = ((entryPrice - tp2Price) / entryPrice) * 100.0
                        realizedRawPct += 0.40 * legRet
                        remainingWeight -= 0.40
                    }
                    if (!tp3Hit && bar.low <= tp3Price) {
                        tp3Hit = true
                        val legRet = ((entryPrice - tp3Price) / entryPrice) * 100.0
                        realizedRawPct += remainingWeight * legRet
                        remainingWeight = 0.0
                        break
                    }
                }
            }

            if (remainingWeight > 1e-6 && !liquidated) {
                val timeExitClose = candles[i + maxHoldingBars].close
                val legRet = if (isLong) {
                    ((timeExitClose - entryPrice) / entryPrice) * 100.0
                } else {
                    ((entryPrice - timeExitClose) / entryPrice) * 100.0
                }
                realizedRawPct += remainingWeight * legRet
            }

            if (tp1Hit) tp1Count++
            if (tp2Hit) tp2Count++
            if (tp3Hit) tp3Count++
            if (slExited && !tp1Hit) slCount++

            barsHeldList.add(barsInTrade)
            cooldownUntil = i + barsInTrade + 2

            val fundingIntervals = floor((barsInTrade.toDouble() * stepMs.toDouble()) / 28_800_000.0).coerceAtLeast(0.0)
            val tradeCostPct = (takerFeePctPerSide * 2.0) + slippagePctPerSide + (fundingPctPer8h * fundingIntervals)
            val netReturnPct = realizedRawPct - tradeCostPct
            val riskPct = (riskDist / entryPrice) * 100.0
            val rMultiple = if (riskPct > 0.0) netReturnPct / riskPct else 0.0

            val mfeR = if (isLong) (mfePrice - entryPrice) / riskDist else (entryPrice - mfePrice) / riskDist
            val maeR = if (isLong) (entryPrice - maePrice) / riskDist else (maePrice - entryPrice) / riskDist
            totalMfeR += max(0.0, mfeR)
            totalMaeR += max(0.0, maeR)
            totalCostPct += tradeCostPct
            totalR += rMultiple

            trades.add(SimulatedTrade(netReturnPct, rMultiple, tradeCostPct))

            if (netReturnPct > 0.0) {
                winningTrades++
                grossProfit += netReturnPct
            } else {
                grossLoss += abs(netReturnPct)
            }

            currentEquity *= max(0.01, 1.0 + netReturnPct / 100.0)
            if (currentEquity > peakEquity) peakEquity = currentEquity
            val dd = if (peakEquity > 0.0) ((peakEquity - currentEquity) / peakEquity) * 100.0 else 0.0
            if (dd > maxDrawdown) maxDrawdown = dd
        }

        val totalTrades = trades.size
        if (totalTrades == 0) return buildInsufficientDataStats()

        val winRate = (winningTrades.toDouble() / totalTrades) * 100.0
        val profitFactor = when {
            grossLoss > 0.0 -> grossProfit / grossLoss
            grossProfit > 0.0 -> 99.99
            else -> 0.0
        }
        val expectancyR = totalR / totalTrades

        val sortedBars = barsHeldList.sorted()
        val medianBars = if (sortedBars.isNotEmpty()) sortedBars[sortedBars.size / 2] else 0
        val avgBarsHeld = barsHeldList.average().coerceAtLeast(1.0)

        val returns = trades.map { it.netReturnPct }
        val meanRet = returns.average()
        val stdRet = sqrt(returns.map { (it - meanRet).pow(2) }.average())
        val downsideSq = returns.map { r -> if (r < 0.0) r * r else 0.0 }.average()
        val downsideStd = sqrt(downsideSq)

        val barsPerYear = (365.0 * 86_400_000.0) / stepMs.toDouble()
        val tradesPerYear = max(12.0, barsPerYear / avgBarsHeld)
        val sharpe = if (stdRet > 1e-9) (meanRet / stdRet) * sqrt(tradesPerYear) else 0.0
        val sortino = if (downsideStd > 1e-9) (meanRet / downsideStd) * sqrt(tradesPerYear) else 0.0

        // Walk-Forward out-of-sample (final 30% chronological slice)
        val splitIdx = ((totalTrades * 0.7).toInt()).coerceIn(1, totalTrades)
        val oosTrades = if (totalTrades - splitIdx >= 2) trades.subList(splitIdx, totalTrades) else emptyList()
        val oosWinRate = if (oosTrades.isNotEmpty()) {
            (oosTrades.count { it.netReturnPct > 0.0 }.toDouble() / oosTrades.size) * 100.0
        } else 0.0
        val oosExpectancyR = if (oosTrades.isNotEmpty()) {
            oosTrades.map { it.rMultiple }.average()
        } else 0.0

        return HistoricalOutcomeStats(
            totalTradesAnalyzed = totalTrades,
            winRatePct = round1(winRate),
            profitFactor = round2(profitFactor),
            expectancyR = round2(expectancyR),
            maxDrawdownPct = round1(maxDrawdown),
            avgFavorableExcursionR = round2(totalMfeR / totalTrades),
            avgAdverseExcursionR = round2(totalMaeR / totalTrades),
            tp1AchievementPct = round1((tp1Count.toDouble() / totalTrades) * 100.0),
            tp2AchievementPct = round1((tp2Count.toDouble() / totalTrades) * 100.0),
            tp3AchievementPct = round1((tp3Count.toDouble() / totalTrades) * 100.0),
            slHitPct = round1((slCount.toDouble() / totalTrades) * 100.0),
            medianBarsHeld = medianBars,
            walkForwardSharpeRatio = round2(sharpe),
            ambiguousSameCandleCount = ambiguousCount,
            breakevenCount = breakevenCount,
            sortinoRatio = round2(sortino),
            walkForwardOosWinRatePct = round1(oosWinRate),
            walkForwardOosExpectancyR = round2(oosExpectancyR),
            netCostAdjustmentPct = round2(totalCostPct / totalTrades),
            liquidationEventsCount = liquidationCount,
            insufficientData = false
        )
    }

    private fun buildInsufficientDataStats(): HistoricalOutcomeStats {
        return HistoricalOutcomeStats(
            totalTradesAnalyzed = 0,
            winRatePct = 0.0,
            profitFactor = 0.0,
            expectancyR = 0.0,
            maxDrawdownPct = 0.0,
            avgFavorableExcursionR = 0.0,
            avgAdverseExcursionR = 0.0,
            tp1AchievementPct = 0.0,
            tp2AchievementPct = 0.0,
            tp3AchievementPct = 0.0,
            slHitPct = 0.0,
            medianBarsHeld = 0,
            walkForwardSharpeRatio = 0.0,
            ambiguousSameCandleCount = 0,
            breakevenCount = 0,
            sortinoRatio = 0.0,
            walkForwardOosWinRatePct = 0.0,
            walkForwardOosExpectancyR = 0.0,
            netCostAdjustmentPct = 0.0,
            liquidationEventsCount = 0,
            insufficientData = true
        )
    }

    private fun round1(v: Double): Double = (v * 10.0).roundToLong() / 10.0
    private fun round2(v: Double): Double = (v * 100.0).roundToLong() / 100.0
}
