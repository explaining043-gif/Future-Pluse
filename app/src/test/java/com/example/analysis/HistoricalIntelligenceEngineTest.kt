package com.example.analysis

import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.DirectionalBias
import com.example.model.HistoricalEvidenceImpact
import com.example.model.HistoricalIntelligenceReport
import com.example.model.HistoricalOutcomeStats
import com.example.model.HistoricalReliabilityLevel
import com.example.model.HistoricalSimilarityReport
import com.example.model.MarketFeedSource
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TrendLifecycleStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class HistoricalIntelligenceEngineTest {

    private fun buildOscillatingTrendCandles(
        count: Int,
        timeframe: Timeframe = Timeframe.M15,
        nowMillis: Long = 1_750_000_000_000L,
        startPrice: Double = 60_000.0
    ): List<Candle> {
        val stepMs = timeframe.durationMillis
        val firstOpen = nowMillis - (count + 2L) * stepMs
        var price = startPrice
        return (0 until count).map { i ->
            val openTime = firstOpen + i * stepMs
            val cyclePos = i % 24
            val pctMove = when {
                cyclePos in 15..18 -> -0.0045
                cyclePos in 19..22 -> 0.0068
                else -> 0.0012 + 0.0015 * sin(i * 0.35)
            }
            val open = price
            val close = (open * (1.0 + pctMove)).coerceAtLeast(10.0)
            val high = maxOf(open, close) * 1.0028
            val low = minOf(open, close) * 0.9972
            val volume = if (cyclePos == 19) 4200.0 else 1600.0 + (i % 5) * 180.0
            price = close
            Candle(
                openTime = openTime,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = volume,
                closeTime = openTime + stepMs - 1L,
                quoteVolume = volume * close,
                trades = 450L
            )
        }
    }

    private fun tickerFor(symbol: String, price: Double) = TickerSnapshot(
        symbol = symbol,
        lastPrice = price,
        priceChangePercent24h = 1.8,
        high24h = price * 1.02,
        low24h = price * 0.98,
        volume24h = 85_000.0,
        quoteVolume24h = 5_100_000_000.0,
        markPrice = price,
        fundingRate = 0.0001,
        nextFundingTime = null,
        openInterest = 90_000.0,
        feedSource = MarketFeedSource.BINANCE_FUTURES
    )

    @Test
    fun dataIntegrityEngine_stripsUnclosedCorruptDuplicatesAndDetectsGaps() {
        val now = 1_750_000_000_000L
        val stepMs = Timeframe.M15.durationMillis
        val base = buildOscillatingTrendCandles(30, Timeframe.M15, nowMillis = now - 5 * stepMs)

        val corruptHighLow = base[5].copy(openTime = base[5].openTime + 1_000L, high = 100.0, low = 200.0)
        val corruptNan = base[6].copy(openTime = base[6].openTime + 1_000L, open = Double.NaN)
        val corruptNegVol = base[7].copy(openTime = base[7].openTime + 1_000L, volume = -50.0)
        val duplicate = base[10].copy(close = base[10].close + 1.0)
        val withGap = base.filterIndexed { idx, _ -> idx !in 15..17 }
        val lastClosed = base.last()
        val unclosed = Candle(
            openTime = lastClosed.openTime + stepMs,
            open = lastClosed.close,
            high = lastClosed.close * 1.005,
            low = lastClosed.close * 0.998,
            close = lastClosed.close * 1.002,
            volume = 500.0,
            closeTime = now + 60_000L,
            quoteVolume = 500.0 * lastClosed.close,
            trades = 120L
        )

        val mixed = (withGap + listOf(corruptHighLow, corruptNan, corruptNegVol, duplicate, unclosed)).reversed()
        val result = HistoricalDataIntegrityEngine().validateAndSanitize(
            symbol = "btcusdt",
            timeframe = "15m",
            rawCandles = mixed,
            nowMillis = now,
            provenance = "LIVE_BINANCE_FUTURES"
        )

        assertEquals("BTCUSDT", result.report.symbol)
        assertEquals(27, result.sanitizedCandles.size)
        assertEquals(3, result.report.corruptCandlesCount)
        assertEquals(1, result.report.unclosedDroppedCount)
        assertEquals(1, result.report.duplicatesRemovedCount)
        assertEquals(1, result.report.gapsDetectedCount)
        assertEquals(3, result.report.missingCandlesCount)
        assertFalse(result.report.chronologicalOrderValid)
        assertTrue(result.report.dataQualityPct in 85.0..95.0)
        assertTrue(result.sanitizedCandles.all { it.closeTime <= now })
        for (i in 1 until result.sanitizedCandles.size) {
            assertTrue(result.sanitizedCandles[i].openTime > result.sanitizedCandles[i - 1].openTime)
        }
    }

    @Test
    fun insufficientData_neverFabricatesProbabilitiesOrWinRates() {
        val now = 1_750_000_000_000L
        val candles30 = buildOscillatingTrendCandles(30, nowMillis = now)
        val candles40 = buildOscillatingTrendCandles(40, nowMillis = now)
        val candles60 = buildOscillatingTrendCandles(60, nowMillis = now)

        val candleStats = HistoricalCandlestickIntelligenceEngine(16)
            .evaluatePattern(candles30, "BULLISH_ENGULFING")
        assertEquals(HistoricalReliabilityLevel.INSUFFICIENT_DATA, candleStats.reliability)
        assertEquals(0, candleStats.occurrencesCount)
        assertEquals(0.0, candleStats.bullishWinRatePct, 0.0001)

        val ewStats = HistoricalElliottWaveIntelligenceEngine().evaluateElliottStats(candles40)
        assertEquals(HistoricalReliabilityLevel.INSUFFICIENT_DATA, ewStats.reliability)
        assertEquals(0, ewStats.sampleCount)
        assertEquals(0.0, ewStats.historicalCompletionRatePct, 0.0001)

        val lifecycleStats = HistoricalTrendLifecycleIntelligenceEngine()
            .evaluateLifecycleStats(candles40, TrendLifecycleStage.ACTIVE_TREND)
        assertEquals(HistoricalReliabilityLevel.INSUFFICIENT_DATA, lifecycleStats.reliability)
        assertEquals(0, lifecycleStats.historicalSampleCount)

        val outcomeStats = HistoricalOutcomeValidationEngine()
            .backtestHistoricalOutcomes(candles60, "15m")
        assertTrue(outcomeStats.insufficientData)
        assertEquals(0, outcomeStats.totalTradesAnalyzed)
        assertEquals(0.0, outcomeStats.winRatePct, 0.0001)

        val simEngine = HistoricalPatternSimilarityEngine(horizonBars = 24, minMatchesRequired = 5)
        val vectors60 = simEngine.extractFeatureVectors("BTCUSDT", "15m", candles60)
        val query = vectors60.lastOrNull()
        val sparseSim = if (query != null) {
            simEngine.findSimilarSituations(query, vectors60.take(2), DirectionalBias.BULLISH)
        } else {
            HistoricalSimilarityReport(
                symbol = "BTCUSDT",
                timeframe = "15m",
                queryCandleTime = now,
                matchesFoundCount = 0,
                avgSimilarityScore = 0.0,
                bullishContinuationProbabilityPct = 0.0,
                bearishContinuationProbabilityPct = 0.0,
                reversalProbabilityPct = 0.0,
                avgMfePct = 0.0,
                avgMaePct = 0.0,
                expectedRewardToRisk = 0.0,
                tp1HitRatePct = 0.0,
                tp2HitRatePct = 0.0,
                slHitRatePct = 0.0,
                medianBarsToOutcome = 0,
                sampleSize = 0,
                confidenceIntervalMarginPct = 0.0,
                evidenceReliability = HistoricalReliabilityLevel.INSUFFICIENT_DATA,
                summary = "Insufficient",
                topMatches = emptyList(),
                insufficientData = true
            )
        }
        assertTrue(sparseSim.insufficientData)
        assertEquals(HistoricalReliabilityLevel.INSUFFICIENT_DATA, sparseSim.evidenceReliability)
        assertEquals(0, sparseSim.sampleSize)

        val coordReport = HistoricalIntelligenceCoordinator().analyze(
            symbol = "BTCUSDT",
            timeframe = "15m",
            rawCandles = candles30,
            nowMillis = now
        )
        assertEquals(HistoricalReliabilityLevel.INSUFFICIENT_DATA, coordReport.evidenceReliability)
        assertEquals(30, coordReport.totalHistoricalCandles)
        assertTrue(coordReport.patternSimilarity.insufficientData)
        assertNull(coordReport.outcomeValidation)
        assertTrue(coordReport.summary.contains("Insufficient historical data", ignoreCase = true))
    }

    @Test
    fun outcomeValidationEngine_computesCausalWalkForwardMetricsWithFeesOn1800Bars() {
        val now = 1_750_000_000_000L
        val candles = buildOscillatingTrendCandles(1800, Timeframe.M15, nowMillis = now)

        val stats = HistoricalOutcomeValidationEngine()
            .backtestHistoricalOutcomes(candles, targetTimeframe = "15m", leverage = 5.0)

        assertFalse(stats.insufficientData)
        assertTrue("Expected > 5 simulated trades, got ${stats.totalTradesAnalyzed}", stats.totalTradesAnalyzed > 5)
        assertTrue(stats.netCostAdjustmentPct > 0.0)
        assertTrue(stats.winRatePct in 0.0..100.0)
        assertTrue(stats.profitFactor.isFinite())
        assertTrue(stats.walkForwardSharpeRatio.isFinite())
        assertTrue(stats.sortinoRatio.isFinite())
        assertTrue(stats.walkForwardOosWinRatePct in 0.0..100.0)
        assertTrue(stats.maxDrawdownPct in 0.0..100.0)
    }

    @Test
    fun historicalEvidenceProvider_boundsModifiersWithinPlusMinusSixAndZeroesInsufficient() {
        val now = 1_750_000_000_000L
        val candles = buildOscillatingTrendCandles(800, Timeframe.M15, nowMillis = now)
        val fullReport = HistoricalIntelligenceCoordinator().analyze(
            symbol = "BTCUSDT",
            timeframe = "15m",
            rawCandles = candles,
            currentBias = DirectionalBias.BULLISH,
            nowMillis = now
        )

        val nullImpact = HistoricalEvidenceProvider.evaluateImpact(null, candidateIsShort = false)
        assertFalse(nullImpact.available)
        assertEquals(0.0, nullImpact.scoreAdjustment, 0.0001)
        assertEquals(0, nullImpact.confidenceAdjustment)

        val insuffReport = HistoricalIntelligenceCoordinator().analyze(
            symbol = "BTCUSDT",
            timeframe = "15m",
            rawCandles = candles.take(25),
            nowMillis = now
        )
        val insuffImpact = HistoricalEvidenceProvider.evaluateImpact(insuffReport, candidateIsShort = false)
        assertFalse(insuffImpact.available)
        assertEquals(0.0, insuffImpact.scoreAdjustment, 0.0001)
        assertEquals(0, insuffImpact.confidenceAdjustment)

        val fullImpact = HistoricalEvidenceProvider.evaluateImpact(fullReport, candidateIsShort = false)
        assertTrue(fullImpact.available)
        assertTrue(abs(fullImpact.scoreAdjustment) <= 6.0)
        assertTrue(fullImpact.confidenceAdjustment in -5..5)
        assertTrue(fullImpact.explanation.contains("Historical ["))

        val candlesMtf = mapOf(
            Timeframe.D1 to buildOscillatingTrendCandles(90, Timeframe.D1, nowMillis = now),
            Timeframe.H4 to buildOscillatingTrendCandles(90, Timeframe.H4, nowMillis = now),
            Timeframe.H1 to buildOscillatingTrendCandles(120, Timeframe.H1, nowMillis = now),
            Timeframe.M15 to candles
        )
        val ticker = tickerFor("BTCUSDT", candles.last().close)
        val evalEnabled = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = candlesMtf,
            ticker = ticker,
            config = BotConfig(enableHistoricalEvidenceModifier = true),
            nowMillis = now,
            historicalReport = fullReport
        )
        val evalDisabled = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = candlesMtf,
            ticker = ticker,
            config = BotConfig(enableHistoricalEvidenceModifier = false),
            nowMillis = now,
            historicalReport = fullReport
        )

        assertTrue(evalEnabled.historicalEvidenceImpact != null)
        assertTrue(abs(evalEnabled.historicalEvidenceImpact!!.scoreAdjustment) <= 6.0)
        assertEquals(0.0, evalDisabled.historicalEvidenceImpact?.scoreAdjustment ?: 0.0, 0.0001)
        assertFalse(evalDisabled.historicalEvidenceImpact?.available == true)
    }

    @Test
    fun riskFirewall_enforcesGeometrySlippageFeesAndFreshnessForAiProposals() {
        val now = 1_750_000_000_000L

        val validLong = RiskManagementEngine.validateAiTradeProposal(
            RiskManagementEngine.RiskFirewallValidationRequest(
                symbol = "BTCUSDT",
                direction = "LONG",
                currentPrice = 90_000.0,
                entryPrice = 90_000.0,
                stopLoss = 88_650.0,
                tp1 = 92_700.0,
                tp2 = 94_000.0,
                tp3 = 96_000.0,
                expectedRiskReward = 2.0,
                marketDataTimestampMillis = now - 30_000L,
                nowMillis = now
            )
        )
        assertTrue("Expected valid LONG to pass: ${validLong.rejectionReasons}", validLong.passed)
        assertFalse(validLong.vetoEnforced)
        assertTrue(validLong.netRr >= 1.5)

        val validShort = RiskManagementEngine.validateAiTradeProposal(
            RiskManagementEngine.RiskFirewallValidationRequest(
                symbol = "ETHUSDT",
                direction = "SHORT",
                currentPrice = 3_000.0,
                entryPrice = 3_000.0,
                stopLoss = 3_045.0,
                tp1 = 2_910.0,
                tp2 = 2_860.0,
                tp3 = 2_800.0,
                expectedRiskReward = 2.0,
                marketDataTimestampMillis = now - 15_000L,
                nowMillis = now
            )
        )
        assertTrue("Expected valid SHORT to pass: ${validShort.rejectionReasons}", validShort.passed)

        val nanRejected = RiskManagementEngine.validateAiTradeProposal(
            RiskManagementEngine.RiskFirewallValidationRequest(
                symbol = "BTCUSDT",
                direction = "LONG",
                currentPrice = Double.NaN,
                entryPrice = 90_000.0,
                stopLoss = 88_650.0,
                tp1 = 92_700.0,
                expectedRiskReward = 2.0,
                marketDataTimestampMillis = now - 10_000L,
                nowMillis = now
            )
        )
        assertFalse(nanRejected.passed)
        assertTrue(nanRejected.vetoEnforced)

        val invertedSl = RiskManagementEngine.validateAiTradeProposal(
            RiskManagementEngine.RiskFirewallValidationRequest(
                symbol = "BTCUSDT",
                direction = "LONG",
                currentPrice = 90_000.0,
                entryPrice = 90_000.0,
                stopLoss = 91_000.0,
                tp1 = 93_000.0,
                expectedRiskReward = 2.0,
                marketDataTimestampMillis = now - 10_000L,
                nowMillis = now
            )
        )
        assertFalse(invertedSl.passed)

        val nonMonotonicTp = RiskManagementEngine.validateAiTradeProposal(
            RiskManagementEngine.RiskFirewallValidationRequest(
                symbol = "BTCUSDT",
                direction = "LONG",
                currentPrice = 90_000.0,
                entryPrice = 90_000.0,
                stopLoss = 88_650.0,
                tp1 = 93_000.0,
                tp2 = 92_000.0,
                expectedRiskReward = 2.0,
                marketDataTimestampMillis = now - 10_000L,
                nowMillis = now
            )
        )
        assertFalse(nonMonotonicTp.passed)

        val lowNetRr = RiskManagementEngine.validateAiTradeProposal(
            RiskManagementEngine.RiskFirewallValidationRequest(
                symbol = "BTCUSDT",
                direction = "LONG",
                currentPrice = 90_000.0,
                entryPrice = 90_000.0,
                stopLoss = 88_650.0,
                tp1 = 91_800.0,
                expectedRiskReward = 1.33,
                marketDataTimestampMillis = now - 10_000L,
                nowMillis = now
            )
        )
        assertFalse(lowNetRr.passed)

        val staleData = RiskManagementEngine.validateAiTradeProposal(
            RiskManagementEngine.RiskFirewallValidationRequest(
                symbol = "BTCUSDT",
                direction = "LONG",
                currentPrice = 90_000.0,
                entryPrice = 90_000.0,
                stopLoss = 88_650.0,
                tp1 = 93_000.0,
                expectedRiskReward = 2.2,
                marketDataTimestampMillis = now - 600_000L,
                nowMillis = now
            )
        )
        assertFalse(staleData.passed)
    }
}
