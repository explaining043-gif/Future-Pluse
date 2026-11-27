package com.example

import com.example.backtest.BacktestEngine
import com.example.model.BacktestRegime
import com.example.model.BacktestSplit
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class BacktestEngineTest {

    private fun buildMultiRegime15mSeries(bars: Int = 960): List<Candle> {
        val tfMs = Timeframe.M15.durationMillis
        val startOpen = 1_700_000_000_000L
        var price = 100.0
        val list = mutableListOf<Candle>()

        for (i in 0 until bars) {
            val openTime = startOpen + i * tfMs
            val regimePhase = (i * 5) / bars
            val (drift, amp, volMult) = when (regimePhase) {
                0 -> Triple(0.0022, 0.004, 1.4)    // Bull Market
                1 -> Triple(0.0001, 0.012, 2.0)    // High Volatility chop/breakouts
                2 -> Triple(0.0000, 0.002, 0.8)    // Sideways / Low Volatility
                3 -> Triple(-0.0024, 0.005, 1.5)   // Bear Market
                else -> Triple(0.0012, 0.0015, 0.7) // Low Volatility Recovery
            }
            val wave = sin(i * 0.55) * amp
            val open = price
            val pctMove = drift + wave + (if (i % 19 == 0) drift * 3.5 else 0.0)
            val close = (open * (1.0 + pctMove)).coerceAtLeast(10.0)
            val high = maxOf(open, close) * (1.0 + amp * 0.7)
            val low = minOf(open, close) * (1.0 - amp * 0.7)
            val volume = (1000.0 * volMult) * (if (i % 19 == 0) 2.4 else 1.0)
            price = close

            list += Candle(
                openTime = openTime,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = volume,
                closeTime = openTime + tfMs - 1L,
                quoteVolume = volume * close,
                trades = 250L
            )
        }
        return list
    }

    @Test
    fun multiRegimeBacktestProducesCompleteSplitsRegimesAndZeroLookAheadBias() {
        val full15m = buildMultiRegime15mSeries(bars = 720)
        // Build clean resampled higher timeframes across full span + prefix warmup
        val h1 = BacktestEngine.resampleCandles(full15m, Timeframe.H1)
        val h4 = BacktestEngine.resampleCandles(full15m, Timeframe.H4)
        val d1 = BacktestEngine.resampleCandles(full15m, Timeframe.D1)

        val cfg = BotConfig(
            highAccuracyScoreThreshold = 72,
            minNetRiskRewardRatio = 1.4,
            takerFeeRatePct = 0.05,
            slippagePct = 0.03
        )

        // Compare truncated prefix [0..520) vs full [0..720) for zero look-ahead bias
        val cutoffIdx = 520
        val cutoffCloseTime = full15m[cutoffIdx - 1].closeTime
        val prefixReport = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.M15 to full15m.take(cutoffIdx),
                Timeframe.H1 to h1.filter { it.closeTime <= cutoffCloseTime },
                Timeframe.H4 to h4.filter { it.closeTime <= cutoffCloseTime },
                Timeframe.D1 to d1.filter { it.closeTime <= cutoffCloseTime }
            ),
            config = cfg
        )

        val fullReport = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.M15 to full15m,
                Timeframe.H1 to h1,
                Timeframe.H4 to h4,
                Timeframe.D1 to d1
            ),
            config = cfg
        )

        assertEquals(720, fullReport.barsTested)
        assertEquals(5, fullReport.regimeStats.size)
        assertEquals(BacktestSplit.entries.size, fullReport.splitStats.size)
        assertEquals(1, fullReport.timeframeStats.size)
        assertTrue(fullReport.regimeStats.any { it.label == BacktestRegime.BULL_MARKET.label })
        assertTrue(fullReport.regimeStats.any { it.label == BacktestRegime.BEAR_MARKET.label })
        assertTrue(fullReport.regimeStats.any { it.label == BacktestRegime.SIDEWAYS_MARKET.label })
        assertTrue(fullReport.regimeStats.any { it.label == BacktestRegime.HIGH_VOLATILITY.label })
        assertTrue(fullReport.regimeStats.any { it.label == BacktestRegime.LOW_VOLATILITY.label })

        // Any trade completed strictly before cutoffCloseTime in prefixReport must match entryPrice & direction in fullReport
        val prefixCompleted = prefixReport.trades.filter { it.exitTimeMillis < cutoffCloseTime }
        val fullBeforeCutoff = fullReport.trades.filter { it.exitTimeMillis < cutoffCloseTime }
        assertEquals(prefixCompleted.size, fullBeforeCutoff.size)
        prefixCompleted.zip(fullBeforeCutoff).forEach { (pTrade, fTrade) ->
            assertEquals(pTrade.entryTimeMillis, fTrade.entryTimeMillis)
            assertEquals(pTrade.direction, fTrade.direction)
            assertEquals(pTrade.entryPrice, fTrade.entryPrice, 1e-6)
        }
    }
}
