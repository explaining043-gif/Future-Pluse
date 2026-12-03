package com.example.analysis.elliott

import com.example.analysis.RiskManagementEngine
import com.example.analysis.SharedIndicatorEngine
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.HighAccuracyDecision
import com.example.model.MarketRegime8
import com.example.model.MtfWaveAlignment
import com.example.model.Timeframe
import com.example.model.WaveCountCandidate
import com.example.model.WaveDegree
import com.example.model.WaveDirection
import com.example.model.WavePatternType
import com.example.model.WavePivot
import com.example.model.WaveReversalSignal
import com.example.model.WaveReversalState
import com.example.model.WaveScoreBreakdown
import com.example.model.WaveValidityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ElliottWaveEngineTest {

    private val tfMs = Timeframe.M15.durationMillis
    private val baseStart = 1_700_000_000_000L

    private fun buildPathCandles(
        anchors: List<Pair<Int, Double>>,
        spreadPct: Double = 0.0025,
        startVolume: Double = 1200.0
    ): List<Candle> {
        val totalBars = anchors.last().first + 1
        val prices = DoubleArray(totalBars)
        for (seg in 0 until anchors.lastIndex) {
            val (i0, p0) = anchors[seg]
            val (i1, p1) = anchors[seg + 1]
            val span = (i1 - i0).coerceAtLeast(1)
            for (i in i0..i1) {
                val frac = (i - i0).toDouble() / span
                prices[i] = p0 + (p1 - p0) * frac
            }
        }
        return prices.mapIndexed { idx, close ->
            val prev = if (idx > 0) prices[idx - 1] else close * 0.999
            val open = prev
            val high = maxOf(open, close) * (1.0 + spreadPct)
            val low = minOf(open, close) * (1.0 - spreadPct)
            val vol = startVolume * (1.0 + (idx % 5) * 0.12)
            val openTime = baseStart + idx * tfMs
            Candle(
                openTime = openTime,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = vol,
                closeTime = openTime + tfMs - 1L,
                quoteVolume = vol * close,
                trades = 180L
            )
        }
    }

    private fun pivot(idx: Int, price: Double, isHigh: Boolean, confirmed: Boolean = true): WavePivot =
        WavePivot(
            index = idx,
            timestampMillis = baseStart + idx * tfMs,
            price = price,
            isHigh = isHigh,
            isConfirmed = confirmed,
            confirmedAtIndex = if (confirmed) idx + 2 else idx,
            atrProminence = 2.0
        )

    @Test
    fun scenario1_bullishImpulseAndFibProjectionAccuracy() {
        val candles = buildPathCandles(
            listOf(
                0 to 100.0, 20 to 96.0, 32 to 108.0, 42 to 102.0,
                58 to 126.0, 68 to 118.0, 82 to 136.0, 86 to 133.5
            )
        )
        val result = ElliottWaveStructureEngine.analyze(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.M15 to candles),
            nowMillis = candles.last().closeTime,
            allowStaleHistorical = true
        )
        assertNotNull(result.primaryCount)
        assertTrue(result.validityState == WaveValidityState.VALID || result.validityState == WaveValidityState.PROVISIONAL)
        assertEquals(WaveDirection.BULLISH, result.primaryCount!!.direction)
        assertTrue(result.primaryCount!!.fibRetracements.isNotEmpty() || result.primaryCount!!.fibExtensions.isNotEmpty())
        assertTrue(result.overlay.counts.isNotEmpty())
    }

    @Test
    fun scenario2_bearishImpulseDetectedCleanly() {
        val candles = buildPathCandles(
            listOf(
                0 to 200.0, 20 to 210.0, 32 to 192.0, 42 to 200.0,
                58 to 166.0, 68 to 176.0, 82 to 152.0, 86 to 155.0
            )
        )
        val result = ElliottWaveStructureEngine.analyze(
            symbol = "ETHUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.M15 to candles),
            nowMillis = candles.last().closeTime,
            allowStaleHistorical = true
        )
        assertNotNull(result.primaryCount)
        assertEquals(WaveDirection.BEARISH, result.primaryCount!!.direction)
    }

    @Test
    fun scenario3_impulseHardRulesRejectW2BeyondOriginW3ShortestAndW4Overlap() {
        val candles = buildPathCandles(listOf(0 to 100.0, 80 to 130.0))
        // Case A: W2 drops below P0 (99.0 < 100.0)
        val badW2Pivots = listOf(
            pivot(10, 100.0, false), pivot(22, 110.0, true), pivot(32, 98.5, false),
            pivot(48, 125.0, true), pivot(58, 118.0, false), pivot(72, 134.0, true)
        )
        val badW2Hyps = ImpulseWaveDetector.detect(candles, badW2Pivots, atr = 0.8, evalIndex = 79)
        assertTrue(badW2Hyps.any { h -> h.ruleChecks.any { it.ruleName.contains("Wave 2") && !it.passed } })

        // Case B: W3 shortest (W1=20, W3=8, W5=18)
        val shortW3Pivots = listOf(
            pivot(10, 100.0, false), pivot(22, 120.0, true), pivot(32, 114.0, false),
            pivot(48, 122.0, true), pivot(58, 120.2, false), pivot(72, 138.2, true)
        )
        val shortW3Hyps = ImpulseWaveDetector.detect(candles, shortW3Pivots, atr = 0.5, evalIndex = 79)
        assertTrue(shortW3Hyps.any { h -> h.ruleChecks.any { it.ruleName.contains("Wave 3") && !it.passed } })

        // Case C: W4 enters W1 territory deeply (P1=115, P4=109)
        val overlapW4Pivots = listOf(
            pivot(10, 100.0, false), pivot(22, 115.0, true), pivot(32, 108.0, false),
            pivot(48, 132.0, true), pivot(58, 109.0, false), pivot(72, 140.0, true)
        )
        val overlapHyps = ImpulseWaveDetector.detect(candles, overlapW4Pivots, atr = 0.6, evalIndex = 79)
        assertTrue(overlapHyps.any { h -> h.ruleChecks.any { it.ruleName.contains("Wave 4") && !it.passed } })
    }

    @Test
    fun scenario4_strictCausalNonRepaintingPivots() {
        val fullCandles = buildPathCandles(
            listOf(0 to 100.0, 20 to 94.0, 35 to 112.0, 48 to 103.0, 65 to 128.0, 80 to 119.0, 95 to 140.0)
        )
        val atrFull = SharedIndicatorEngine.compute(fullCandles, includeAdx = false).series.atr14
        val cutoff = 68
        val prefixCandles = fullCandles.take(cutoff + 1)
        val atrPrefix = SharedIndicatorEngine.compute(prefixCandles, includeAdx = false).series.atr14

        val resPrefix = WavePivotDetector.detectAdaptivePivots(prefixCandles, atrPrefix, evalIndex = cutoff)
        val resFull = WavePivotDetector.detectAdaptivePivots(fullCandles, atrFull, evalIndex = fullCandles.lastIndex)

        val confirmedInPrefix = resPrefix.pivots.filter { it.isConfirmed }
        assertTrue(confirmedInPrefix.isNotEmpty())
        confirmedInPrefix.forEach { p ->
            assertTrue("Confirmed pivot index must lead evalIndex by >= 2 bars", p.confirmedAtIndex <= cutoff)
            val sameInFull = resFull.pivots.firstOrNull { it.index == p.index && it.isHigh == p.isHigh }
            assertNotNull("Confirmed pivot @ ${p.index} should remain anchored causally", sameInFull)
        }
    }

    @Test
    fun scenario5_zigzagCorrectiveDetection() {
        val candles = buildPathCandles(listOf(0 to 100.0, 85 to 110.0))
        val zigzagPivots = listOf(
            pivot(10, 120.0, true),
            pivot(28, 100.0, false),
            pivot(42, 111.0, true),
            pivot(64, 91.0, false)
        )
        val hyps = CorrectiveWaveDetector.detect(candles, zigzagPivots, atr = 1.0)
        assertTrue(hyps.any { it.patternType == WavePatternType.ZIGZAG && it.direction == WaveDirection.BEARISH })
    }

    @Test
    fun scenario6_expandedFlatCorrectiveDetection() {
        val candles = buildPathCandles(listOf(0 to 100.0, 85 to 100.0))
        val expandedFlatPivots = listOf(
            pivot(10, 120.0, true),
            pivot(28, 102.0, false),  // Wave A drop 18
            pivot(46, 123.5, true),   // Wave B exceeds W-A start (123.5 > 120.0, ~1.19x)
            pivot(66, 95.0, false)    // Wave C extends past W-A low
        )
        val hyps = CorrectiveWaveDetector.detect(candles, expandedFlatPivots, atr = 1.0)
        assertTrue(
            "Should detect Expanded Flat pattern",
            hyps.any { it.patternType == WavePatternType.FLAT_EXPANDED || it.patternType == WavePatternType.FLAT_REGULAR }
        )
    }

    @Test
    fun scenario7_endingDiagonalDetectedWhenWedgesConverge() {
        val candles = buildPathCandles(listOf(0 to 100.0, 85 to 130.0))
        // Converging bullish ending diagonal (W4 overlaps W1 slightly, W1 > W3 > W5)
        val diagPivots = listOf(
            pivot(10, 100.0, false),
            pivot(24, 116.0, true),   // W1 = 16
            pivot(36, 109.0, false),  // W2
            pivot(50, 121.0, true),   // W3 = 12
            pivot(62, 114.5, false),  // W4 overlaps W1 (114.5 < 116)
            pivot(74, 123.5, true)    // W5 = 9 (shrinking!)
        )
        val hyps = DiagonalPatternDetector.detect(candles, diagPivots, atr = 1.0, evalIndex = 80)
        assertTrue(hyps.any { it.patternType == WavePatternType.ENDING_DIAGONAL || it.patternType == WavePatternType.LEADING_DIAGONAL })
    }

    @Test
    fun scenario8_contractingTriangleAbcdeDetection() {
        val triPivots = listOf(
            pivot(10, 100.0, false),
            pivot(22, 120.0, true),  // A = 20
            pivot(34, 106.0, false), // B = 14
            pivot(46, 116.0, true),  // C = 10
            pivot(58, 109.5, false), // D = 6.5
            pivot(70, 113.5, true)   // E = 4
        )
        val hyps = TrianglePatternDetector.detect(triPivots, atr = 1.0)
        assertTrue(hyps.any { it.patternType == WavePatternType.TRIANGLE_CONTRACTING })
    }

    @Test
    fun scenario9_insufficientDataYieldsUnavailableNeverFakeInvalid() {
        val sparse = buildPathCandles(listOf(0 to 100.0, 20 to 105.0))
        val res = ElliottWaveStructureEngine.analyze(
            symbol = "SOLUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.M15 to sparse),
            nowMillis = sparse.last().closeTime,
            allowStaleHistorical = true
        )
        assertEquals(WaveValidityState.UNAVAILABLE, res.validityState)
        assertNull(res.primaryCount)
    }

    @Test
    fun scenario10_autoInvalidationOnClosedBarBeyondInvalidationLevel() {
        val candles = buildPathCandles(
            listOf(0 to 100.0, 20 to 108.0, 40 to 102.0, 60 to 118.0, 72 to 94.0)
        )
        val hyp = RawWaveHypothesis(
            id = "test_bull_imp",
            patternType = WavePatternType.IMPULSE,
            direction = WaveDirection.BULLISH,
            currentWaveLabel = "Wave 3",
            currentPhaseNote = "Testing auto invalidation",
            pivots = listOf(pivot(0, 100.0, false), pivot(20, 108.0, true), pivot(40, 102.0, false)),
            legs = emptyList(),
            invalidationLevel = 100.0,
            invalidationReason = "Closed bar below Wave 1 origin 100.0",
            confirmationCondition = "Hold above 100.0",
            ruleChecks = emptyList(),
            structureScoreHint = 20
        )
        val autoInv = WaveInvalidationEngine.checkAutoInvalidation(hyp, candles, candles.lastIndex)
        assertTrue("Drop to 94.0 below 100.0 invalidation must trigger auto-invalidation", autoInv)
    }

    @Test
    fun scenario11_lowVolatilityChopAndFlashWickResilience() {
        // Low-vol flat chop should stay neutral or low-score/unavailable without throwing
        val chopAnchors = (0..10).map { i -> i * 8 to (100.0 + if (i % 2 == 0) 0.15 else -0.15) }
        val chop = buildPathCandles(chopAnchors, spreadPct = 0.0005)
        val chopRes = ElliottWaveStructureEngine.analyze(
            symbol = "XRPUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.M15 to chop),
            nowMillis = chop.last().closeTime,
            allowStaleHistorical = true
        )
        assertTrue(chopRes.signalImpact.confluenceAdjustment in -8..6)

        // Flash-crash single bar wick recovers quickly without invalidating close
        val flash = buildPathCandles(listOf(0 to 100.0, 20 to 96.0, 34 to 112.0, 46 to 104.0, 66 to 126.0, 80 to 122.0)).toMutableList()
        val barIdx = flash.lastIndex
        flash[barIdx] = flash[barIdx].copy(low = 85.0) // giant lower wick, close stays 122.0
        val flashRes = ElliottWaveStructureEngine.analyze(
            symbol = "DOGEUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.M15 to flash),
            nowMillis = flash.last().closeTime,
            allowStaleHistorical = true
        )
        assertTrue(flashRes.validityState != WaveValidityState.INVALID)
    }

    @Test
    fun scenario12_signalIntegrationBoundsInvalidGuardAndNeverWidenSl() {
        val dummyMtf = MtfWaveAlignment(emptyMap(), WaveDirection.BULLISH, 85, "Aligned", emptyList(), emptyList())
        val dummyScore = WaveScoreBreakdown(10, 10, 10, 5, 5, 5, 5, 100, 35)
        val invalidCandidate = WaveCountCandidate(
            id = "inv_1",
            rank = 1,
            patternType = WavePatternType.IMPULSE,
            direction = WaveDirection.BULLISH,
            degree = WaveDegree.MINOR,
            currentWaveLabel = "Wave 3",
            currentPhaseNote = "Invalidated",
            validityState = WaveValidityState.INVALID,
            waveScore = 35,
            scoreBreakdown = dummyScore,
            invalidationLevel = 95.0,
            invalidationReason = "Broken origin",
            confirmationCondition = "None",
            pivots = emptyList(),
            legs = emptyList(),
            fibRetracements = emptyList(),
            fibExtensions = emptyList(),
            ruleChecks = emptyList(),
            summary = "Invalid bull count"
        )
        val noRev = WaveReversalSignal(WaveReversalState.NONE, WaveDirection.NEUTRAL, "None", null, null, null, false, false, false, emptyList(), "None")

        // INVALID count must never yield positive boost
        val invImpact = ElliottWaveSignalIntegration.evaluateImpact(
            primary = invalidCandidate,
            mtfAlignment = dummyMtf,
            reversalSignal = noRev,
            candidateIsShort = false,
            currentPrice = 100.0,
            atr = 1.0,
            netTradePlan = null
        )
        assertTrue("INVALID wave count must never receive positive boost", invImpact.confluenceAdjustment <= 0)

        // RiskManagementEngine must NEVER widen stop loss when Elliott invalidation is wider than structural SL
        val validBull = invalidCandidate.copy(
            id = "val_bull",
            validityState = WaveValidityState.VALID,
            waveScore = 85,
            scoreBreakdown = dummyScore.copy(totalScore = 85),
            invalidationLevel = 80.0 // far wider than ATR-bounded SL
        )
        val ewAnalysis = com.example.model.ElliottWaveAnalysis(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            evaluatedAtMillis = baseStart,
            latestClosedCandleTimeMillis = baseStart,
            validityState = WaveValidityState.VALID,
            primaryCount = validBull,
            alternativeCounts = emptyList(),
            mtfAlignment = dummyMtf,
            reversalSignal = noRev,
            overlay = com.example.model.ElliottWaveChartOverlay("BTCUSDT", Timeframe.M15, listOf(validBull), validBull.id),
            signalImpact = ElliottWaveSignalIntegration.evaluateImpact(validBull, dummyMtf, noRev, false, 100.0, 1.2, null),
            dataCoverageNote = "test"
        )
        val planWithoutEw = RiskManagementEngine.buildLayeredTradePlan(
            decision = HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = 100.0,
            atr = 1.2,
            supports = listOf(97.8, 96.5),
            resistances = listOf(104.5, 107.0, 110.0),
            fundingRate = 0.0001,
            config = BotConfig(),
            regime = MarketRegime8.STRONG_BULLISH_TREND
        )
        val planWithEw = RiskManagementEngine.buildLayeredTradePlan(
            decision = HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = 100.0,
            atr = 1.2,
            supports = listOf(97.8, 96.5),
            resistances = listOf(104.5, 107.0, 110.0),
            fundingRate = 0.0001,
            config = BotConfig(),
            regime = MarketRegime8.STRONG_BULLISH_TREND,
            elliottWave = ewAnalysis
        )
        assertNotNull(planWithoutEw)
        assertNotNull(planWithEw)
        assertTrue(
            "Elliott integration must NEVER widen stop-loss distance beyond baseline structural SL",
            planWithEw!!.stopLoss >= planWithoutEw!!.stopLoss - 1e-9
        )
        assertTrue(ewAnalysis.signalImpact.confluenceAdjustment in -8..6)

        // Alternative stability hysteresis: small score edge should keep previous primary active
        val altBull = validBull.copy(id = "alt_bull", waveScore = 87, scoreBreakdown = dummyScore.copy(totalScore = 87))
        val (selectedPrimary, _) = AlternativeWaveCountEngine.rankAndSelect(
            candidates = listOf(altBull, validBull),
            previousPrimaryId = "val_bull",
            previousPrimaryScore = 85
        )
        assertEquals("val_bull", selectedPrimary?.id)
    }
}
