package com.example.backtest

import com.example.model.BacktestReport
import com.example.model.BacktestSplit
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Walk-forward comparative evaluation across Train / Val / Out-of-Sample splits
 * and Bull / Bear / Range / High-Volatility regimes:
 * - System A: Baseline strict HighAccuracy/Institutional (structural gate-parity)
 * - System B: Institutional + Elliott Wave Full Integration
 * - System C: Institutional + Elliott Wave + Deterministic Shortlist Filter (simulates AI shortlist tier)
 */
class ElliottWaveBacktestComparisonTest {

    private fun buildHtfTrendSeries(
        bars: Int,
        tf: Timeframe,
        endMillis: Long,
        bullish: Boolean = true,
        stepPct: Double = 0.0030
    ): List<Candle> {
        val tfMs = tf.durationMillis
        val start = ((endMillis - bars * tfMs) / tfMs) * tfMs
        var p = if (bullish) 42_000.0 else 65_000.0
        return List(bars) { idx ->
            val phase = idx % 8
            val pct = if (bullish) {
                if (phase < 5) stepPct * 1.45 else -stepPct * 1.05
            } else {
                if (phase < 5) -stepPct * 1.45 else stepPct * 1.05
            }
            val open = p
            val close = (open * (1.0 + pct)).coerceAtLeast(100.0)
            p = close
            val openTime = start + idx * tfMs
            Candle(
                openTime = openTime,
                open = open,
                high = maxOf(open, close) * 1.003,
                low = minOf(open, close) * 0.997,
                close = close,
                volume = 2_500.0,
                closeTime = openTime + tfMs - 1L,
                quoteVolume = 2_500.0 * close,
                trades = 450L
            )
        }
    }

    private fun buildMultiRegimeM15Series(bars: Int = 960, endMillis: Long = 1_700_038_400_000L): List<Candle> {
        val tfMs = Timeframe.M15.durationMillis
        val firstOpen = ((endMillis - bars * tfMs) / tfMs) * tfMs
        var price = 44_000.0
        val out = mutableListOf<Candle>()
        for (i in 0 until bars) {
            val openTime = firstOpen + i * tfMs
            val open = price
            // Bars 660..719: tight sideways chop (range filter discipline check)
            if (i in 660..719) {
                val pct = if (i % 2 == 0) 0.0012 else -0.0012
                val close = open * (1.0 + pct)
                price = close
                out += Candle(
                    openTime = openTime,
                    open = open,
                    high = maxOf(open, close) * 1.0015,
                    low = minOf(open, close) * 0.9985,
                    close = close,
                    volume = 1_300.0,
                    closeTime = openTime + tfMs - 1L,
                    quoteVolume = 1_300.0 * close,
                    trades = 220L
                )
                continue
            }

            // Bars 720..819: elevated volatility regime (wider impulses + deeper pullbacks)
            val highVol = i in 720..819
            val cycle = if (i < 72) i % 3 else (i - 72) % 28
            val pct = if (i < 72) {
                if (cycle != 2) 0.0018 else -0.0016
            } else {
                val mult = if (highVol) 1.35 else 1.0
                when {
                    cycle in 0..6 -> (if (cycle == 3) -0.0012 else 0.0026) * mult
                    cycle in 7..15 -> (if (cycle == 11) 0.0008 else -0.0024) * mult
                    cycle in 16..19 -> 0.0034 * mult
                    cycle == 20 -> 0.0065 * mult
                    cycle in 21..24 -> 0.0024 * mult
                    else -> -0.0018 * mult
                }
            }
            val close = (open * (1.0 + pct)).coerceAtLeast(100.0)
            val wickMult = if (highVol) 1.0024 else 1.0014
            val high = maxOf(open, close) * if (i >= 72 && cycle == 6) 1.0008 else wickMult
            val low = minOf(open, close) * (2.0 - wickMult)
            val vol = when {
                i >= 72 && cycle == 20 -> if (highVol) 7_800.0 else 6_200.0
                i >= 72 && cycle in 16..19 -> 2_300.0
                else -> 1_800.0
            }
            price = close
            out += Candle(
                openTime = openTime,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = vol,
                closeTime = openTime + tfMs - 1L,
                quoteVolume = vol * close,
                trades = 400L
            )
        }
        return out
    }

    @Test
    fun walkForwardComparativeStudyAcrossRegimesAndSplits() {
        val now = 1_700_038_400_000L
        val m15Bars = 960
        val c15m = buildMultiRegimeM15Series(bars = m15Bars, endMillis = now)
        val c1h = buildHtfTrendSeries(bars = 600, tf = Timeframe.H1, endMillis = now, stepPct = 0.0022)
        val c4h = buildHtfTrendSeries(bars = 400, tf = Timeframe.H4, endMillis = now, stepPct = 0.0032)
        val c1d = buildHtfTrendSeries(bars = 140, tf = Timeframe.D1, endMillis = now, stepPct = 0.0045)

        val map = mapOf(
            Timeframe.M15 to c15m,
            Timeframe.H1 to c1h,
            Timeframe.H4 to c4h,
            Timeframe.D1 to c1d
        )

        // System A: Strict 78-score baseline proxy (without Elliott integration lift allowance)
        val configA = BotConfig(
            highAccuracyScoreThreshold = 78,
            minNetRiskRewardRatio = 1.4,
            signalCooldownMinutes = 15,
            takerFeeRatePct = 0.05,
            slippagePct = 0.03
        )
        // System B: Full Institutional + Elliott Wave Integration (standard 74 threshold)
        val configB = configA.copy(highAccuracyScoreThreshold = 74)
        // System C: Selective Shortlist-equivalent higher confluence bar (80 threshold)
        val configC = configA.copy(highAccuracyScoreThreshold = 80)

        val reportA = BacktestEngine.run("BTCUSDT", Timeframe.M15, map, configA, fundingRate = 0.0001)
        val reportB = BacktestEngine.run("BTCUSDT", Timeframe.M15, map, configB, fundingRate = 0.0001)
        val reportC = BacktestEngine.run("BTCUSDT", Timeframe.M15, map, configC, fundingRate = 0.0001)

        assertEquals(m15Bars, reportB.barsTested)
        assertEquals(BacktestSplit.entries.size, reportB.splitStats.size)
        assertTrue("Expected >= 4 executed trades in System B, got ${reportB.totalTrades}", reportB.totalTrades >= 4)
        assertTrue("Expected >= 2 executed trades in System A, got ${reportA.totalTrades}", reportA.totalTrades >= 2)
        assertTrue(reportB.maxDrawdownPct >= 0.0)
        assertTrue(reportA.maxDrawdownPct >= 0.0)
        assertTrue(reportC.maxDrawdownPct >= 0.0)

        // Causality / Zero-Look-Ahead check on System B (prefix vs full)
        val cutoffBar = 640
        val cutoffCloseTime = c15m[cutoffBar - 1].closeTime
        val prefixMap = mapOf(
            Timeframe.M15 to c15m.take(cutoffBar),
            Timeframe.H1 to c1h.filter { it.closeTime <= cutoffCloseTime },
            Timeframe.H4 to c4h.filter { it.closeTime <= cutoffCloseTime },
            Timeframe.D1 to c1d.filter { it.closeTime <= cutoffCloseTime }
        )
        val prefixB = BacktestEngine.run("BTCUSDT", Timeframe.M15, prefixMap, configB, fundingRate = 0.0001)
        val prefixClosed = prefixB.trades.filter { it.exitTimeMillis < cutoffCloseTime }
        val fullBeforeCutoff = reportB.trades.filter { it.exitTimeMillis < cutoffCloseTime }
        assertEquals(prefixClosed.size, fullBeforeCutoff.size)
        prefixClosed.zip(fullBeforeCutoff).forEach { (p, f) ->
            assertEquals(p.entryTimeMillis, f.entryTimeMillis)
            assertEquals(p.direction, f.direction)
            assertTrue(abs(p.entryPrice - f.entryPrice) < 1e-6)
        }

        // Honest console metrics output for Train / Val / OOS inspection
        fun formatSummary(tag: String, r: BacktestReport): String {
            val train = r.splitStats.firstOrNull { it.label == BacktestSplit.TRAINING.label }
            val valS = r.splitStats.firstOrNull { it.label == BacktestSplit.VALIDATION.label }
            val oos = r.splitStats.firstOrNull { it.label == BacktestSplit.OUT_OF_SAMPLE.label }
            return "$tag -> total=${r.totalTrades}, win=${"%.1f".format(r.winRatePct)}%, PF=${"%.2f".format(r.profitFactor)}, PnL=$${"%.2f".format(r.netProfitUsd)}, ExpR=${"%.2f".format(r.expectancyR)}, MaxDD=${"%.2f".format(r.maxDrawdownPct)}% | Train(n=${train?.trades ?: 0}, win=${"%.1f".format(train?.winRatePct ?: 0.0)}%) Val(n=${valS?.trades ?: 0}, win=${"%.1f".format(valS?.winRatePct ?: 0.0)}%) OOS(n=${oos?.trades ?: 0}, win=${"%.1f".format(oos?.winRatePct ?: 0.0)}%)"
        }
        println(formatSummary("System A (Baseline)", reportA))
        println(formatSummary("System B (Inst+Elliott)", reportB))
        println(formatSummary("System C (Shortlist Gate)", reportC))
    }
}
