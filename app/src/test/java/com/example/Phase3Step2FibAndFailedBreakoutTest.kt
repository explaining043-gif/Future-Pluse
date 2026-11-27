package com.example

import com.example.analysis.FailedBreakoutDetector
import com.example.analysis.FibonacciEngine
import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.LiquidityAnalysisEngine
import com.example.analysis.MarketStructureEngine
import com.example.analysis.PriceActionEngine
import com.example.analysis.SmartMoneyEngine
import com.example.analysis.TechnicalAnalyzer
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.ConfirmationStatus
import com.example.model.FailedBreakoutDirection
import com.example.model.FailedBreakoutType
import com.example.model.FibPriceInteraction
import com.example.model.FibSwingDirection
import com.example.model.HighAccuracyDecision
import com.example.model.MarketFeedSource
import com.example.model.ModuleDataQuality
import com.example.model.SignalDirection
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Phase3Step2FibAndFailedBreakoutTest {

    @Before
    fun clearEngineCaches() {
        FibonacciEngine.clearCacheForTesting()
        FailedBreakoutDetector.clearCacheForTesting()
    }

    private fun candleSeriesFromOhlc(
        bars: List<List<Double>>,
        tf: Timeframe = Timeframe.M15,
        startOpenMillis: Long = 1_700_006_400_000L,
        volumes: List<Double>? = null
    ): List<Candle> {
        val step = tf.durationMillis
        return bars.mapIndexed { i, ohlc ->
            val o = ohlc[0]
            val h = ohlc[1]
            val l = ohlc[2]
            val c = ohlc[3]
            val v = volumes?.getOrNull(i) ?: 2_000.0
            val openTime = startOpenMillis + i * step
            Candle(
                openTime = openTime,
                open = o,
                high = h,
                low = l,
                close = c,
                volume = v,
                closeTime = openTime + step - 1L,
                quoteVolume = v * c,
                trades = 300L
            )
        }
    }

    private fun buildSwingBullishCandles(finalClose: Double, finalLow: Double = finalClose * 0.999, finalHigh: Double = finalClose * 1.001, finalOpen: Double = finalClose): List<Candle> {
        // Bars 0..14 baseline ~105, Bar 15 Swing Low = 100.0, Bars 16..27 rally, Bar 28 Swing High = 120.0, Bars 29..32 hold below 120 so both external pivots confirm
        val bars = MutableList(34) { idx ->
            when {
                idx < 10 -> listOf(106.0, 107.0, 105.0, 106.0)
                idx in 10..14 -> {
                    val p = 105.0 - (idx - 10) * 0.8
                    listOf(p + 0.3, p + 0.8, p - 0.5, p)
                }
                idx == 15 -> listOf(101.8, 102.2, 100.0, 101.5) // Swing Low = 100.0
                idx in 16..27 -> {
                    val p = 102.0 + (idx - 16) * 1.4
                    listOf(p - 0.5, p + 0.6, p - 0.7, p)
                }
                idx == 28 -> listOf(118.5, 120.0, 118.0, 119.5) // Swing High = 120.0
                idx in 29..32 -> {
                    val p = 119.0 - (idx - 29) * 0.8
                    listOf(p + 0.4, p + 0.5, p - 0.5, p)
                }
                else -> listOf(finalOpen, finalHigh, finalLow, finalClose)
            }
        }
        return candleSeriesFromOhlc(bars)
    }

    private fun buildSwingBearishCandles(finalClose: Double, finalLow: Double = finalClose * 0.999, finalHigh: Double = finalClose * 1.001, finalOpen: Double = finalClose): List<Candle> {
        // Bar 15 Swing High = 200.0, Bar 28 Swing Low = 160.0, Bars 29..32 bounce cleanly so both external pivots confirm
        val bars = MutableList(34) { idx ->
            when {
                idx < 10 -> listOf(190.0, 191.5, 189.0, 190.5)
                idx in 10..14 -> {
                    val p = 191.0 + (idx - 10) * 1.6
                    listOf(p - 0.5, p + 0.8, p - 0.8, p)
                }
                idx == 15 -> listOf(198.0, 200.0, 197.5, 198.5) // Swing High = 200.0
                idx in 16..27 -> {
                    val p = 197.0 - (idx - 16) * 2.9
                    listOf(p + 0.6, p + 0.8, p - 0.8, p)
                }
                idx == 28 -> listOf(162.5, 163.0, 160.0, 161.5) // Swing Low = 160.0
                idx in 29..32 -> {
                    val p = 162.5 + (idx - 29) * 1.8
                    listOf(p - 0.4, p + 0.5, p - 0.6, p)
                }
                else -> listOf(finalOpen, finalHigh, finalLow, finalClose)
            }
        }
        return candleSeriesFromOhlc(bars)
    }

    private fun buildSteadySeries(
        count: Int,
        timeframe: Timeframe,
        nowMillis: Long,
        startPrice: Double,
        stepPerBar: Double
    ): List<Candle> {
        val tfMs = timeframe.durationMillis
        val firstOpen = nowMillis - count * tfMs - 30_000L
        var price = startPrice
        return (0 until count).map { i ->
            val openTime = firstOpen + i * tfMs
            val open = price
            val delta = if (i % 6 == 3) -stepPerBar * 0.7 else stepPerBar * 1.25
            val close = (open + delta).coerceAtLeast(1.0)
            price = close
            Candle(
                openTime = openTime,
                open = open,
                high = maxOf(open, close) * 1.002,
                low = minOf(open, close) * 0.998,
                close = close,
                volume = 1_800.0,
                closeTime = openTime + tfMs - 1L,
                quoteVolume = 1_800.0 * close,
                trades = 400L
            )
        }
    }

    private fun buildHealthyUptrendWithPullbackBreakout(nowMillis: Long): List<Candle> {
        val tfMs = Timeframe.M15.durationMillis
        val count = 120
        val firstOpen = nowMillis - count * tfMs - 30_000L
        val candles = mutableListOf<Candle>()
        var price = 50_000.0

        for (i in 0..97) {
            val openTime = firstOpen + i * tfMs
            val open = price
            val pct = if (i % 2 == 0) 0.0030 else -0.0022
            val close = open * (1.0 + pct)
            val high = maxOf(open, close) * 1.0045
            val low = minOf(open, close) * 0.9955
            price = close
            candles += Candle(openTime, open, high, low, close, 1800.0, openTime + tfMs - 1L, 1800.0 * close, 350L)
        }

        val pushMoves = listOf(0.002, 0.003, -0.0015, 0.003, 0.0035, -0.0015, 0.003, 0.003, 0.004)
        for ((idx, pct) in pushMoves.withIndex()) {
            val i = 98 + idx
            val openTime = firstOpen + i * tfMs
            val open = price
            val close = open * (1.0 + pct)
            val high = if (i == 106) close * 1.002 else maxOf(open, close) * 1.0015
            val low = minOf(open, close) * 0.996
            price = close
            candles += Candle(openTime, open, high, low, close, 2000.0, openTime + tfMs - 1L, 2000.0 * close, 380L)
        }
        val pivotResistance = candles[106].high

        val pullMoves = listOf(-0.0035, -0.0035, 0.0012, -0.0030, -0.0025, 0.0015, -0.0020, 0.0010)
        for ((idx, pct) in pullMoves.withIndex()) {
            val i = 107 + idx
            val openTime = firstOpen + i * tfMs
            val open = price
            val close = open * (1.0 + pct)
            val high = maxOf(open, close) * 1.002
            val low = minOf(open, close) * 0.996
            price = close
            candles += Candle(openTime, open, high, low, close, 1600.0, openTime + tfMs - 1L, 1600.0 * close, 300L)
        }

        val accelMoves = listOf(0.0025, -0.0018, 0.0032, 0.0036)
        for ((idx, pct) in accelMoves.withIndex()) {
            val i = 115 + idx
            val openTime = firstOpen + i * tfMs
            val open = price
            val close = (open * (1.0 + pct)).coerceAtMost(pivotResistance * 0.998)
            val high = maxOf(open, close).coerceAtMost(pivotResistance * 0.999)
            val low = minOf(open, close) * 0.997
            price = close
            candles += Candle(openTime, open, high, low, close, 2100.0, openTime + tfMs - 1L, 2100.0 * close, 360L)
        }

        val open119 = price
        val close119 = pivotResistance * 1.0016
        val openTime119 = firstOpen + 119 * tfMs
        candles += Candle(
            openTime = openTime119,
            open = open119,
            high = close119 * 1.0015,
            low = open119 * 0.9985,
            close = close119,
            volume = 5500.0,
            closeTime = openTime119 + tfMs - 1L,
            quoteVolume = 5500.0 * close119,
            trades = 800L
        )
        return candles
    }

    private fun tickerFor(symbol: String, price: Double) = TickerSnapshot(
        symbol = symbol,
        lastPrice = price,
        priceChangePercent24h = 2.0,
        high24h = price * 1.02,
        low24h = price * 0.98,
        volume24h = 100_000.0,
        quoteVolume24h = 5_000_000_000.0,
        markPrice = price,
        fundingRate = 0.0001,
        nextFundingTime = null,
        openInterest = 90_000.0,
        feedSource = MarketFeedSource.BINANCE_FUTURES
    )

    // -------------------- FIBONACCI TESTS --------------------

    @Test
    fun fib01_bullishSwingRetracementsGoldenPocketAndExtensionsExact() {
        // Swing Low = 100.0 -> Swing High = 120.0 (Range = 20.0).
        // Final candle bounces off Golden Pocket (~107.64..107.00): wicks into 107.30 and closes bullish at 107.90
        val candles = buildSwingBullishCandles(
            finalOpen = 107.40,
            finalLow = 107.10,
            finalHigh = 108.10,
            finalClose = 107.90
        )
        val atr = 1.2
        val ms = MarketStructureEngine.analyze(candles, atr = atr)
        val pa = PriceActionEngine.analyze(candles, List(candles.size) { atr }, List(candles.size) { 2000.0 }, precomputedStructure = ms)
        val smc = SmartMoneyEngine.analyze(candles, ms.pivotHighs, ms.pivotLows, atr = atr)

        val fib = FibonacciEngine.analyze(
            candles = candles,
            marketStructure = ms,
            atr = atr,
            timeframe = Timeframe.M15,
            priceAction = pa,
            smc = smc
        )

        assertEquals(ModuleDataQuality.VALID, fib.dataQuality)
        assertEquals(FibSwingDirection.BULLISH, fib.direction)
        assertEquals(120.0, fib.swingHighPrice!!, 1e-6)
        assertEquals(100.0, fib.swingLowPrice!!, 1e-6)
        assertEquals(listOf(0.382, 0.500, 0.618, 0.786), fib.retracementLevels.map { it.ratio })

        // Bullish Retracements: H - R * ratio
        val rMap = fib.retracementLevels.associateBy { it.label }
        assertEquals(112.36, rMap["0.382"]!!.price, 1e-6)
        assertEquals(110.00, rMap["0.500"]!!.price, 1e-6)
        assertEquals(107.64, rMap["0.618"]!!.price, 1e-6)
        assertEquals(104.28, rMap["0.786"]!!.price, 1e-6)

        // Golden Pocket: 0.618..0.650 -> [107.00, 107.64]
        val gp = fib.goldenPocket!!
        assertEquals(107.00, gp.lowerPrice, 1e-6)
        assertEquals(107.64, gp.upperPrice, 1e-6)
        assertEquals(FibPriceInteraction.REJECTING, gp.interaction)
        assertEquals(FibPriceInteraction.REJECTING, fib.activeInteraction)

        // Bullish Extensions: L + R * ext
        assertEquals(listOf(1.272, 1.618, 2.618), fib.extensionLevels.map { it.ratio })
        val eMap = fib.extensionLevels.associateBy { it.label }
        assertEquals(125.44, eMap["1.272"]!!.price, 1e-6)
        assertEquals(132.36, eMap["1.618"]!!.price, 1e-6)
        assertEquals(152.36, eMap["2.618"]!!.price, 1e-6)

        // Price distances populated & valid
        assertTrue(rMap["0.618"]!!.distancePct >= 0.0)
        assertTrue(rMap["0.618"]!!.distanceAtr >= 0.0)
        assertNotNull(fib.nearestLevel)
        assertEquals("0.618", fib.nearestLevel!!.label)
    }

    @Test
    fun fib02_bearishSwingRetracementsGoldenPocketAndExtensionsExact() {
        // Swing High = 200.0 -> Swing Low = 160.0 (Range = 40.0).
        // Final candle approaches 0.382 retracement (160 + 40*0.382 = 175.28), closing at 174.30 after prev 167.90
        val candles = buildSwingBearishCandles(
            finalOpen = 173.0,
            finalLow = 172.8,
            finalHigh = 174.5,
            finalClose = 174.3
        )
        val atr = 2.0
        val ms = MarketStructureEngine.analyze(candles, atr = atr)

        val fib = FibonacciEngine.analyze(
            candles = candles,
            marketStructure = ms,
            atr = atr,
            timeframe = Timeframe.H1
        )

        assertEquals(ModuleDataQuality.VALID, fib.dataQuality)
        assertEquals(FibSwingDirection.BEARISH, fib.direction)
        assertEquals(200.0, fib.swingHighPrice!!, 1e-6)
        assertEquals(160.0, fib.swingLowPrice!!, 1e-6)

        // Bearish Retracements: L + R * ratio
        val rMap = fib.retracementLevels.associateBy { it.label }
        assertEquals(175.28, rMap["0.382"]!!.price, 1e-6)
        assertEquals(180.00, rMap["0.500"]!!.price, 1e-6)
        assertEquals(184.72, rMap["0.618"]!!.price, 1e-6)
        assertEquals(191.44, rMap["0.786"]!!.price, 1e-6)

        // Golden Pocket: [184.72, 186.00]
        val gp = fib.goldenPocket!!
        assertEquals(184.72, gp.lowerPrice, 1e-6)
        assertEquals(186.00, gp.upperPrice, 1e-6)
        assertFalse(gp.isPriceInside)

        // Bearish Extensions: H - R * ext
        val eMap = fib.extensionLevels.associateBy { it.label }
        assertEquals(149.12, eMap["1.272"]!!.price, 1e-6)
        assertEquals(135.28, eMap["1.618"]!!.price, 1e-6)
        assertEquals(95.28, eMap["2.618"]!!.price, 1e-6)

        // Interaction approaching 0.382 (distance ~0.98 <= 0.85 * 2.0 = 1.70)
        assertEquals(FibPriceInteraction.APPROACHING, rMap["0.382"]!!.interaction)
    }

    @Test
    fun fib03_touchingConfluenceAndMissingInsufficientDataHandledSafely() {
        // Touching inside Golden Pocket + confluence with Liquidity / SMC / VWAP
        val candles = buildSwingBullishCandles(
            finalOpen = 107.40,
            finalLow = 107.15,
            finalHigh = 107.50,
            finalClose = 107.30
        )
        val atr = 1.2
        val ms = MarketStructureEngine.analyze(candles, atr = atr)
        val liq = LiquidityAnalysisEngine.analyze(candles, ms.pivotHighs, ms.pivotLows, atr, List(candles.size) { 2000.0 })
            .copy(previousSessionLow = 107.35)
        val fib = FibonacciEngine.analyze(
            candles = candles,
            marketStructure = ms,
            atr = atr,
            liquidity = liq
        )
        val gp = fib.goldenPocket!!
        assertTrue(gp.isPriceInside)
        assertEquals(FibPriceInteraction.TOUCHING, gp.interaction)
        assertTrue(fib.confluenceZones.any { it.confluenceWith == "Prev Session Low" })

        // Insufficient candle history (< 15 bars)
        val shortCandles = candles.take(10)
        val shortMs = MarketStructureEngine.analyze(shortCandles, atr = atr)
        val unavailableShort = FibonacciEngine.analyze(shortCandles, shortMs, atr = atr)
        assertEquals(ModuleDataQuality.UNAVAILABLE, unavailableShort.dataQuality)
        assertEquals(FibSwingDirection.NONE, unavailableShort.direction)
        assertNull(unavailableShort.swingHighPrice)
        assertNull(unavailableShort.goldenPocket)

        // Flat / missing swings
        val flatCandles = candleSeriesFromOhlc(List(40) { listOf(100.0, 100.02, 99.98, 100.0) })
        val flatMs = MarketStructureEngine.analyze(flatCandles, atr = 0.5)
        val unavailableFlat = FibonacciEngine.analyze(flatCandles, flatMs, atr = 0.5)
        assertEquals(ModuleDataQuality.UNAVAILABLE, unavailableFlat.dataQuality)
        assertEquals(FibSwingDirection.NONE, unavailableFlat.direction)
    }

    @Test
    fun fib04_confirmedSwingStabilityAndZeroLookAheadLeakage() {
        val baseCandles = buildSwingBullishCandles(
            finalOpen = 113.0,
            finalLow = 112.1,
            finalHigh = 113.2,
            finalClose = 112.4
        ).toMutableList()
        val k = baseCandles.lastIndex
        val step = Timeframe.M15.durationMillis
        val atr = 1.2

        val msAtK = MarketStructureEngine.analyze(baseCandles, atr = atr, evalIndex = k)
        val fibAtK = FibonacciEngine.analyze(baseCandles, msAtK, atr = atr, evalIndex = k)

        // Append subsequent candles staying within [100..120] without confirming a new swing
        val nextOpen = baseCandles.last().closeTime + 1L
        val extended = baseCandles + listOf(
            Candle(nextOpen, 112.4, 112.6, 109.8, 110.0, 2000.0, nextOpen + step - 1L, 220_000.0, 300L),
            Candle(nextOpen + step, 110.0, 110.5, 107.2, 107.5, 2100.0, nextOpen + 2 * step - 1L, 225_000.0, 320L)
        )
        val msAtEnd = MarketStructureEngine.analyze(extended, atr = atr, evalIndex = extended.lastIndex)
        val fibAtEnd = FibonacciEngine.analyze(extended, msAtEnd, atr = atr, evalIndex = extended.lastIndex)

        // Confirmed swing anchors and all Fibonacci levels MUST NOT repaint
        assertEquals(fibAtK.direction, fibAtEnd.direction)
        assertEquals(fibAtK.swingHighPrice!!, fibAtEnd.swingHighPrice!!, 1e-9)
        assertEquals(fibAtK.swingLowPrice!!, fibAtEnd.swingLowPrice!!, 1e-9)
        assertEquals(fibAtK.retracementLevels.map { it.price }, fibAtEnd.retracementLevels.map { it.price })
        assertEquals(fibAtK.extensionLevels.map { it.price }, fibAtEnd.extensionLevels.map { it.price })

        // Strictly no future look-ahead: mutate future bars violently after k, evaluate at evalIndex = k
        val wildlyMutated = extended.toMutableList()
        wildlyMutated[k + 1] = wildlyMutated[k + 1].copy(open = 500.0, high = 999.0, low = 5.0, close = 10.0)
        wildlyMutated[k + 2] = wildlyMutated[k + 2].copy(open = 10.0, high = 888.0, low = 2.0, close = 850.0)
        val msCausal = MarketStructureEngine.analyze(wildlyMutated, atr = atr, evalIndex = k)
        val fibCausal = FibonacciEngine.analyze(wildlyMutated, msCausal, atr = atr, evalIndex = k)
        assertEquals(fibAtK, fibCausal)

        // Cache hit & invalidation verification
        FibonacciEngine.clearCacheForTesting()
        val c0 = FibonacciEngine.getOrCompute("BTCUSDT", Timeframe.M15, baseCandles, msAtK, atr)
        val hitsBefore = FibonacciEngine.cacheHitCount.get()
        val c1 = FibonacciEngine.getOrCompute("BTCUSDT", Timeframe.M15, baseCandles, msAtK, atr)
        assertEquals(hitsBefore + 1L, FibonacciEngine.cacheHitCount.get())
        assertEquals(c0, c1)
        val c2 = FibonacciEngine.getOrCompute("BTCUSDT", Timeframe.M15, extended, msAtEnd, atr)
        assertTrue(c2.evaluatedPrice != c1.evaluatedPrice)
    }

    // -------------------- FAILED BREAKOUT TESTS --------------------

    private fun buildResistanceRangeCandles(
        tailBars: List<List<Double>>,
        tailVolumes: List<Double>? = null,
        uniformVolume: Double = 2_000.0
    ): List<Candle> {
        // Bar 12 establishes clear confirmed Swing High at 100.0; neighbors have highs ~96.5
        val prefix = MutableList(24) { idx ->
            when {
                idx < 12 -> listOf(95.5, 96.5, 94.5, 96.0)
                idx == 12 -> listOf(99.0, 100.0, 98.5, 99.5) // Swing High = 100.0
                else -> listOf(96.5, 97.5, 95.5, 97.0)
            }
        }
        val allBars = prefix + tailBars
        val allVols = List(prefix.size) { uniformVolume } + (tailVolumes ?: List(tailBars.size) { uniformVolume })
        return candleSeriesFromOhlc(allBars, volumes = allVols)
    }

    private fun buildSupportRangeCandles(
        tailBars: List<List<Double>>,
        tailVolumes: List<Double>? = null,
        uniformVolume: Double = 2_000.0
    ): List<Candle> {
        // Bar 12 establishes clear confirmed Swing Low at 100.0; neighbors have lows ~103.5
        val prefix = MutableList(24) { idx ->
            when {
                idx < 12 -> listOf(104.0, 105.0, 103.0, 104.5)
                idx == 12 -> listOf(101.0, 101.5, 100.0, 100.5) // Swing Low = 100.0
                else -> listOf(103.0, 104.0, 102.0, 103.5)
            }
        }
        val allBars = prefix + tailBars
        val allVols = List(prefix.size) { uniformVolume } + (tailVolumes ?: List(tailBars.size) { uniformVolume })
        return candleSeriesFromOhlc(allBars, volumes = allVols)
    }

    @Test
    fun fb01_detectsFailedResistanceBreakoutWhenClosedBreakoutClosesBackInside() {
        // Bar 24 closes above 100.0 (101.3); Bar 25 reverses and closes back below 100.0 (98.9)
        val candles = buildResistanceRangeCandles(
            tailBars = listOf(
                listOf(98.8, 101.8, 98.7, 101.3), // breakout close above 100.0
                listOf(101.3, 101.6, 98.6, 98.9)  // confirmed close back inside < 100.0
            ),
            tailVolumes = listOf(3_600.0, 4_200.0)
        )
        val atr = 1.2
        val volSma = TechnicalAnalyzer.computeSma(candles.map { it.volume }, 20)
        val ms = MarketStructureEngine.analyze(candles, atr = atr)
        val liq = LiquidityAnalysisEngine.analyze(candles, ms.pivotHighs, ms.pivotLows, atr, volSma)

        val result = FailedBreakoutDetector.analyze(
            candles = candles,
            marketStructure = ms,
            atr = atr,
            volumeSma20 = volSma,
            timeframe = Timeframe.M15,
            liquidity = liq,
            symbol = "BTCUSDT"
        )

        assertEquals(ModuleDataQuality.VALID, result.dataQuality)
        val evt = result.latestEvent!!
        assertEquals(FailedBreakoutType.FAILED_RESISTANCE_BREAKOUT, evt.type)
        assertEquals(FailedBreakoutDirection.BEARISH_FAILURE, evt.direction)
        assertEquals(100.0, evt.levelPrice, 1e-6)
        assertTrue(evt.closedBackInside)
        assertTrue(evt.isResistanceBreakoutFailure)
        assertTrue(evt.isBullTrap)
        assertEquals(candles.last().closeTime, evt.detectionTimestampMillis)
        assertEquals(ConfirmationStatus.CONFIRMED, evt.confirmationStatus)
        assertTrue(evt.reason.isNotBlank())
    }

    @Test
    fun fb02_detectsFailedSupportBreakdownWhenClosedBreakdownReclaimsInside() {
        // Bar 24 closes below 100.0 (98.7); Bar 25 reclaims back above 100.0 (101.1)
        val candles = buildSupportRangeCandles(
            tailBars = listOf(
                listOf(101.2, 101.3, 98.2, 98.7), // breakdown close below 100.0
                listOf(98.7, 101.4, 98.5, 101.1)  // confirmed reclaim close > 100.0
            ),
            tailVolumes = listOf(3_800.0, 4_400.0)
        )
        val atr = 1.2
        val volSma = TechnicalAnalyzer.computeSma(candles.map { it.volume }, 20)
        val ms = MarketStructureEngine.analyze(candles, atr = atr)

        val result = FailedBreakoutDetector.analyze(
            candles = candles,
            marketStructure = ms,
            atr = atr,
            volumeSma20 = volSma,
            timeframe = Timeframe.M15,
            symbol = "BTCUSDT"
        )

        val evt = result.latestEvent!!
        assertEquals(FailedBreakoutType.FAILED_SUPPORT_BREAKDOWN, evt.type)
        assertEquals(FailedBreakoutDirection.BULLISH_FAILURE, evt.direction)
        assertEquals(100.0, evt.levelPrice, 1e-6)
        assertTrue(evt.closedBackInside)
        assertTrue(evt.isSupportBreakdownFailure)
        assertTrue(evt.isBearTrap)
        assertEquals(candles.last().closeTime, evt.detectionTimestampMillis)
        assertEquals(ConfirmationStatus.CONFIRMED, evt.confirmationStatus)
    }

    @Test
    fun fb03_detectsSingleBarBullTrapAndBearTrapWithLiquiditySweepCorroboration() {
        // Bull trap: deep stop-run pierce above 100.0 (high = 101.5) with long upper rejection wick + high volume + close back below 100.0 (99.1)
        val bullTrapCandles = buildResistanceRangeCandles(
            tailBars = listOf(
                listOf(99.3, 101.5, 98.9, 99.1)
            ),
            tailVolumes = listOf(5_200.0)
        )
        val atr = 1.2
        val bullVolSma = TechnicalAnalyzer.computeSma(bullTrapCandles.map { it.volume }, 20)
        val bullMs = MarketStructureEngine.analyze(bullTrapCandles, atr = atr)
        val bullLiq = LiquidityAnalysisEngine.analyze(bullTrapCandles, bullMs.pivotHighs, bullMs.pivotLows, atr, bullVolSma)

        val bullRes = FailedBreakoutDetector.analyze(
            candles = bullTrapCandles,
            marketStructure = bullMs,
            atr = atr,
            volumeSma20 = bullVolSma,
            liquidity = bullLiq,
            symbol = "BTCUSDT"
        )
        assertTrue(bullRes.hasActiveBullTrap)
        val bullEvt = bullRes.latestEvent!!
        assertEquals(FailedBreakoutType.BULL_TRAP, bullEvt.type)
        assertEquals(FailedBreakoutDirection.BEARISH_FAILURE, bullEvt.direction)
        assertTrue(bullEvt.isBullTrap)
        assertTrue(bullEvt.corroboratedByLiquiditySweep)
        assertEquals(ConfirmationStatus.CONFIRMED, bullEvt.confirmationStatus)

        // Bear trap: deep stop-run pierce below 100.0 (low = 98.4) with long lower rejection wick + high volume + close above 100.0 (100.9)
        val bearTrapCandles = buildSupportRangeCandles(
            tailBars = listOf(
                listOf(100.7, 101.2, 98.4, 100.9)
            ),
            tailVolumes = listOf(5_400.0)
        )
        val bearVolSma = TechnicalAnalyzer.computeSma(bearTrapCandles.map { it.volume }, 20)
        val bearMs = MarketStructureEngine.analyze(bearTrapCandles, atr = atr)
        val bearLiq = LiquidityAnalysisEngine.analyze(bearTrapCandles, bearMs.pivotHighs, bearMs.pivotLows, atr, bearVolSma)

        val bearRes = FailedBreakoutDetector.analyze(
            candles = bearTrapCandles,
            marketStructure = bearMs,
            atr = atr,
            volumeSma20 = bearVolSma,
            liquidity = bearLiq,
            symbol = "BTCUSDT"
        )
        assertTrue(bearRes.hasActiveBearTrap)
        val bearEvt = bearRes.latestEvent!!
        assertEquals(FailedBreakoutType.BEAR_TRAP, bearEvt.type)
        assertEquals(FailedBreakoutDirection.BULLISH_FAILURE, bearEvt.direction)
        assertTrue(bearEvt.isBearTrap)
        assertTrue(bearEvt.corroboratedByLiquiditySweep)
        assertEquals(ConfirmationStatus.CONFIRMED, bearEvt.confirmationStatus)
    }

    @Test
    fun fb04_preventsFalseDetectionOnMinorWicksAndUnconfirmedOpenCandles() {
        // 1) Minor wick barely poking above resistance (100.08 vs ATR 1.5 -> 0.05x ATR pierce) must NOT trigger failed breakout
        val minorWickCandles = buildResistanceRangeCandles(
            tailBars = listOf(
                listOf(99.5, 100.08, 99.1, 99.6)
            ),
            tailVolumes = listOf(1_700.0)
        )
        val atr = 1.5
        val minorMs = MarketStructureEngine.analyze(minorWickCandles, atr = atr)
        val minorVolSma = TechnicalAnalyzer.computeSma(minorWickCandles.map { it.volume }, 20)
        val minorRes = FailedBreakoutDetector.analyze(minorWickCandles, minorMs, atr, minorVolSma)
        assertNull("Minor wick must not trigger a failed breakout event", minorRes.latestEvent)

        // 2) Active breakout still open/holding above level (not closed back inside) -> NO failed breakout
        val holdingBreakoutCandles = buildResistanceRangeCandles(
            tailBars = listOf(
                listOf(98.8, 101.8, 98.7, 101.4),
                listOf(101.4, 102.0, 100.8, 101.6)
            ),
            tailVolumes = listOf(3_500.0, 3_000.0)
        )
        val holdMs = MarketStructureEngine.analyze(holdingBreakoutCandles, atr = atr)
        val holdVolSma = TechnicalAnalyzer.computeSma(holdingBreakoutCandles.map { it.volume }, 20)
        val holdRes = FailedBreakoutDetector.analyze(holdingBreakoutCandles, holdMs, atr, holdVolSma)
        assertNull("Sustained closed breakout must not report failure", holdRes.latestEvent)

        // 3) Unconfirmed/open candle reversal: bar 24 closed above 100.0, bar 25 reverses inside BUT closeTime > nowMillis
        val openReversalCandles = buildResistanceRangeCandles(
            tailBars = listOf(
                listOf(98.8, 101.8, 98.7, 101.3),
                listOf(101.3, 101.5, 98.2, 98.5)
            ),
            tailVolumes = listOf(3_600.0, 4_500.0)
        )
        val nowBeforeLastClose = openReversalCandles[openReversalCandles.lastIndex - 1].closeTime + 1_000L
        val openMs = MarketStructureEngine.analyze(
            openReversalCandles.dropLast(1),
            atr = atr
        )
        val openVolSma = TechnicalAnalyzer.computeSma(openReversalCandles.map { it.volume }, 20)
        val openRes = FailedBreakoutDetector.analyze(
            candles = openReversalCandles,
            marketStructure = openMs,
            atr = atr,
            volumeSma20 = openVolSma,
            nowMillis = nowBeforeLastClose,
            allowStaleHistorical = false
        )
        assertNull("Unclosed reversal candle must be ignored", openRes.latestEvent)
    }

    @Test
    fun fb05_preventsDuplicateEventsAndHandlesMissingVolumeSafely() {
        // 1) Two clustered resistance pivots + trailing consolidation bars -> still only ONE event with fixed timestamp
        val candles = buildResistanceRangeCandles(
            tailBars = listOf(
                listOf(98.8, 101.8, 98.7, 101.3), // bar 24 breakout
                listOf(101.3, 101.5, 98.4, 98.8), // bar 25 failure
                listOf(98.8, 99.2, 98.1, 98.4),   // bar 26 continues inside
                listOf(98.4, 98.9, 97.8, 98.1)    // bar 27 continues inside
            ),
            tailVolumes = listOf(3_500.0, 4_000.0, 1_800.0, 1_700.0)
        )
        val atr = 1.2
        val volSma = TechnicalAnalyzer.computeSma(candles.map { it.volume }, 20)
        val msBase = MarketStructureEngine.analyze(candles, atr = atr)
        // Inject a near-duplicate resistance pivot (100.10 alongside 100.00) to confirm cluster deduplication
        val msWithDupPivot = msBase.copy(
            pivotHighs = msBase.pivotHighs + (14 to 100.10),
            externalPivotHighs = msBase.externalPivotHighs + (14 to 100.10)
        )
        val res = FailedBreakoutDetector.analyze(
            candles = candles,
            marketStructure = msWithDupPivot,
            atr = atr,
            volumeSma20 = volSma,
            symbol = "ETHUSDT"
        )
        assertEquals(1, res.recentEvents.size)
        val evt = res.latestEvent!!
        assertEquals(candles[25].closeTime, evt.detectionTimestampMillis)
        assertEquals(2, evt.ageBars)

        // 2) Missing / zero volume data must not crash or invent volumeRatio
        val zeroVolCandles = buildResistanceRangeCandles(
            tailBars = listOf(
                listOf(98.8, 101.8, 98.7, 101.3),
                listOf(101.3, 101.5, 98.3, 98.5)
            ),
            uniformVolume = 0.0,
            tailVolumes = listOf(0.0, 0.0)
        )
        val zeroVolSma = List(zeroVolCandles.size) { null }
        val zeroMs = MarketStructureEngine.analyze(zeroVolCandles, atr = atr)
        val zeroVolRes = FailedBreakoutDetector.analyze(
            candles = zeroVolCandles,
            marketStructure = zeroMs,
            atr = atr,
            volumeSma20 = zeroVolSma,
            symbol = "ETHUSDT"
        )
        val zeroEvt = zeroVolRes.latestEvent!!
        assertFalse(zeroEvt.volumeDataAvailable)
        assertNull(zeroEvt.volumeRatio)
        assertEquals(FailedBreakoutType.FAILED_RESISTANCE_BREAKOUT, zeroEvt.type)
    }

    // -------------------- HIGH ACCURACY & STANDARD INTEGRATION TESTS --------------------

    @Test
    fun integration01_gatesThresholdsPlanAndStandardModeRemainUnchangedAndFibOrTrapAloneCannotTrade() {
        val now = 1_700_000_000_000L
        val d1Bull = buildSteadySeries(90, Timeframe.D1, now, startPrice = 40_000.0, stepPerBar = 280.0)
        val h4Bull = buildSteadySeries(90, Timeframe.H4, now, startPrice = 45_000.0, stepPerBar = 160.0)
        val h1Bull = buildSteadySeries(90, Timeframe.H1, now, startPrice = 52_000.0, stepPerBar = 95.0)
        val m15Entry = buildHealthyUptrendWithPullbackBreakout(now)

        val msCallsBefore = MarketStructureEngine.analysisInvocationCount.get()
        val confirmedEval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1Bull,
                Timeframe.H4 to h4Bull,
                Timeframe.H1 to h1Bull,
                Timeframe.M15 to m15Entry
            ),
            ticker = tickerFor("BTCUSDT", m15Entry.last().close),
            config = BotConfig(highAccuracyScoreThreshold = 75, minNetRiskRewardRatio = 1.5),
            nowMillis = now
        )
        val msCallsAfter = MarketStructureEngine.analysisInvocationCount.get()

        // Step 1A guarantee preserved: still 4 MS executions (one per MTF timeframe), zero duplicates
        assertEquals(4L, msCallsAfter - msCallsBefore)
        // Gates, score threshold, and signal preserved identically
        assertEquals(10, confirmedEval.gates.size)
        assertTrue(confirmedEval.gates.all { it.passed })
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, confirmedEval.decision)
        assertNotNull(confirmedEval.netTradePlan)
        assertNotNull(confirmedEval.institutionalAnalysis?.fibonacci)
        assertNotNull(confirmedEval.institutionalAnalysis?.failedBreakout)
        assertEquals(ModuleDataQuality.VALID, confirmedEval.institutionalAnalysis?.fibonacci?.dataQuality)
        assertEquals(ModuleDataQuality.VALID, confirmedEval.institutionalAnalysis?.failedBreakout?.dataQuality)

        // Fibonacci Golden Pocket touch/rejection ALONE cannot generate a signal when MTF/gates conflict
        val d1Bear = buildSteadySeries(90, Timeframe.D1, now, startPrice = 90_000.0, stepPerBar = -350.0)
        val h4Bear = buildSteadySeries(90, Timeframe.H4, now, startPrice = 70_000.0, stepPerBar = -180.0)
        val h1Bear = buildSteadySeries(90, Timeframe.H1, now, startPrice = 50_000.0, stepPerBar = -90.0)
        val fibBounceEntry = buildSwingBullishCandles(
            finalOpen = 107.40,
            finalLow = 107.10,
            finalHigh = 108.10,
            finalClose = 107.90
        ).let { base ->
            // Pad leading bars to satisfy >= 35 closed candles and align timestamps to `now`
            val step = Timeframe.M15.durationMillis
            val padded = List(6) { base[0] } + base
            val start = now - padded.size * step - 30_000L
            padded.mapIndexed { i, c ->
                val openT = start + i * step
                c.copy(openTime = openT, closeTime = openT + step - 1L)
            }
        }
        val fibOnlyEval = HighAccuracySignalEngine.evaluate(
            symbol = "SOLUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1Bear,
                Timeframe.H4 to h4Bear,
                Timeframe.H1 to h1Bear,
                Timeframe.M15 to fibBounceEntry
            ),
            ticker = tickerFor("SOLUSDT", fibBounceEntry.last().close),
            config = BotConfig(highAccuracyScoreThreshold = 50),
            nowMillis = now
        )
        assertEquals(FibPriceInteraction.REJECTING, fibOnlyEval.institutionalAnalysis?.fibonacci?.activeInteraction)
        assertEquals(HighAccuracyDecision.NO_TRADE, fibOnlyEval.decision)
        assertNull(fibOnlyEval.netTradePlan)

        // Failed Breakout / Bull Trap ALONE cannot bypass confirmation gates
        val trapEntry = buildResistanceRangeCandles(
            tailBars = listOf(listOf(99.3, 101.5, 98.9, 99.1)),
            tailVolumes = listOf(5_400.0)
        ).let { base ->
            val step = Timeframe.M15.durationMillis
            val padded = List(12) { base[0] } + base
            val start = now - padded.size * step - 30_000L
            padded.mapIndexed { i, c ->
                val openT = start + i * step
                c.copy(openTime = openT, closeTime = openT + step - 1L)
            }
        }
        val trapOnlyEval = HighAccuracySignalEngine.evaluate(
            symbol = "ADAUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1Bear,
                Timeframe.H4 to h4Bear,
                Timeframe.H1 to h1Bear,
                Timeframe.M15 to trapEntry
            ),
            ticker = tickerFor("ADAUSDT", trapEntry.last().close),
            config = BotConfig(highAccuracyScoreThreshold = 50),
            nowMillis = now
        )
        assertTrue(trapOnlyEval.institutionalAnalysis?.failedBreakout?.hasActiveBullTrap == true)
        assertEquals(HighAccuracyDecision.NO_TRADE, trapOnlyEval.decision)
        assertNull(trapOnlyEval.netTradePlan)

        // Standard Mode remains completely unaffected
        val chart = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = tickerFor("BTCUSDT", m15Entry.last().close),
            candles = m15Entry,
            config = BotConfig(),
            nowMillis = now
        )
        assertTrue(chart.direction == SignalDirection.LONG || chart.direction == SignalDirection.STRONG_LONG)
        assertNull(chart.highAccuracy)
        assertNotNull(chart.tradePlan)
    }
}
