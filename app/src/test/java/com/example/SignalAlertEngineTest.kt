package com.example

import com.example.analysis.TechnicalAnalyzer
import com.example.model.AlertPreferences
import com.example.model.AlertTriggerCondition
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.MarketFeedSource
import com.example.model.SignalAlertRule
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.notifications.SignalAlertEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalAlertEngineTest {

    private fun buildBullishAnalysis(symbol: String = "BTCUSDT") = run {
        val list = mutableListOf<Candle>()
        var price = 60000.0
        val baseTime = 1_700_000_000_000L
        for (i in 0 until 120) {
            val open = price
            val step = when {
                i == 119 -> 320.0
                i % 4 == 2 -> -80.0
                else -> 160.0
            }
            val close = open + step
            list += Candle(
                openTime = baseTime + i * 900_000L,
                open = open,
                high = maxOf(open, close) * 1.003,
                low = minOf(open, close) * 0.997,
                close = close,
                volume = if (i == 119) 5000.0 else 1500.0,
                closeTime = baseTime + (i + 1) * 900_000L - 1,
                quoteVolume = 1500.0 * close,
                trades = 300L
            )
            price = close
        }
        val ticker = TickerSnapshot(
            symbol = symbol,
            lastPrice = price,
            priceChangePercent24h = 5.4,
            high24h = price * 1.01,
            low24h = 60000.0,
            volume24h = 100000.0,
            quoteVolume24h = 7_000_000_000.0,
            markPrice = price,
            fundingRate = 0.0001,
            nextFundingTime = null,
            openInterest = 90000.0,
            feedSource = MarketFeedSource.BINANCE_FUTURES
        )
        TechnicalAnalyzer.analyze(symbol, Timeframe.M15, ticker, list, BotConfig())
    }

    @Test
    fun customPriceAboveRuleTriggersAndRespectsCooldown() {
        val analysis = buildBullishAnalysis("BTCUSDT")
        val rule = SignalAlertRule(
            id = "r1",
            symbol = "BTCUSDT",
            timeframeCode = "15m",
            conditionName = AlertTriggerCondition.PRICE_ABOVE.name,
            targetPrice = 65000.0
        )
        val prefs = AlertPreferences(
            notificationsEnabled = true,
            autoWatchlistAlerts = false,
            cooldownMinutes = 15
        )

        val now = 1_700_000_000_000L
        val (firstTrigger, cooldowns1) = SignalAlertEngine.evaluateAnalyses(
            analyses = listOf(analysis),
            rules = listOf(rule),
            alertPrefs = prefs,
            botConfig = BotConfig(),
            lastFiredMap = emptyMap(),
            nowMillis = now
        )
        assertEquals(1, firstTrigger.size)
        assertEquals("BTCUSDT", firstTrigger.first().symbol)

        // Within cooldown (5 minutes later) -> should NOT fire again
        val (secondTrigger, _) = SignalAlertEngine.evaluateAnalyses(
            analyses = listOf(analysis),
            rules = listOf(rule),
            alertPrefs = prefs,
            botConfig = BotConfig(),
            lastFiredMap = cooldowns1,
            nowMillis = now + 5 * 60_000L
        )
        assertTrue(secondTrigger.isEmpty())

        // After cooldown (16 minutes later) -> fires again
        val (thirdTrigger, _) = SignalAlertEngine.evaluateAnalyses(
            analyses = listOf(analysis),
            rules = listOf(rule),
            alertPrefs = prefs,
            botConfig = BotConfig(),
            lastFiredMap = cooldowns1,
            nowMillis = now + 16 * 60_000L
        )
        assertEquals(1, thirdTrigger.size)
    }

    @Test
    fun watchlistAutoAlertsTriggerForMonitoredAssets() {
        val analysis = buildBullishAnalysis("SOLUSDT")
        val prefs = AlertPreferences(
            notificationsEnabled = true,
            autoWatchlistAlerts = true,
            strongSignalsOnly = false,
            cooldownMinutes = 15
        )
        val config = BotConfig(
            watchlist = listOf("BTCUSDT", "SOLUSDT"),
            minConfidencePct = 40
        )

        val (triggered, _) = SignalAlertEngine.evaluateAnalyses(
            analyses = listOf(analysis),
            rules = emptyList(),
            alertPrefs = prefs,
            botConfig = config,
            lastFiredMap = emptyMap(),
            nowMillis = 1_700_000_000_000L
        )
        assertEquals(1, triggered.size)
        assertEquals("SOLUSDT", triggered.first().symbol)
    }

    @Test
    fun strictSymbolAndTimeframeIsolationBlocksCrossTimeframeAlerts() {
        val m15Analysis = buildBullishAnalysis("BTCUSDT")
        val ruleFor4h = SignalAlertRule(
            id = "r_4h",
            symbol = "BTCUSDT",
            timeframeCode = Timeframe.H4.code,
            conditionName = AlertTriggerCondition.PRICE_ABOVE.name,
            targetPrice = 60000.0
        )
        val prefs = AlertPreferences(
            notificationsEnabled = true,
            autoWatchlistAlerts = false
        )

        val (triggered, _) = SignalAlertEngine.evaluateAnalyses(
            analyses = listOf(m15Analysis),
            rules = listOf(ruleFor4h),
            alertPrefs = prefs,
            botConfig = BotConfig(),
            lastFiredMap = emptyMap(),
            nowMillis = 1_700_000_000_000L
        )
        assertTrue("4H rule must never fire from 15m analysis", triggered.isEmpty())
    }

    @Test
    fun highAccuracyModeSuppressesNoTradeAndTriggersOnlyOnConfirmedSignals() {
        val base = buildBullishAnalysis("BTCUSDT")
        val now = 1_700_000_000_000L
        val pa = com.example.model.PriceActionSetup(
            confirmedBreakout = com.example.model.BreakoutDirection.BULLISH,
            breakoutRetest = com.example.model.BreakoutDirection.NONE,
            structure = com.example.model.MarketStructureState.UPTREND_HH_HL,
            candlePattern = com.example.model.CandlePatternType.NONE,
            srReaction = com.example.model.SrReactionType.NONE,
            swingHighs = emptyList(),
            swingLows = emptyList(),
            details = emptyList()
        )
        val noTradeHa = com.example.model.HighAccuracyEvaluation(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            mode = com.example.model.AnalysisMode.HIGH_ACCURACY,
            decision = com.example.model.HighAccuracyDecision.NO_TRADE,
            signalState = com.example.model.HighAccuracySignalState.PENDING,
            confluenceScore = 68,
            scoreThreshold = 80,
            signalQuality = com.example.model.SignalQuality.NONE,
            calibratedWinProbabilityPct = null,
            calibrationSampleNote = "",
            categoryScores = emptyList(),
            mtfStatuses = emptyMap(),
            priceAction = pa,
            gates = emptyList(),
            rejectionReasons = listOf("Gate 3 failed"),
            netTradePlan = null,
            candleConfirmationTimeMillis = now,
            expiresAtMillis = now + 3_600_000L,
            adx14 = 16.0,
            bbWidthPct = 2.0,
            volumeRatio = 1.1,
            evaluatedAtMillis = now
        )
        val confirmedPlan = com.example.model.NetTradePlan(
            direction = com.example.model.HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = base.ticker.lastPrice,
            stopLoss = base.ticker.lastPrice * 0.985,
            takeProfit1 = base.ticker.lastPrice * 1.0225,
            takeProfit2 = base.ticker.lastPrice * 1.0375,
            takeProfit3 = base.ticker.lastPrice * 1.0525,
            positionSizeUnits = 0.5,
            notionalUsd = 3000.0,
            requiredMarginUsd = 300.0,
            estLiquidationPrice = base.ticker.lastPrice * 0.905,
            estLiquidationDistancePct = 9.5,
            grossRiskRewardTp1 = 1.5,
            grossRiskRewardTp2 = 2.5,
            netRiskRewardTp1 = 1.4,
            netRiskRewardTp2 = 2.3,
            roundTripFeeAndSlippagePct = 0.16,
            estimatedFundingCostPct = 0.01,
            netRiskDollar = 45.0
        )
        val confirmedHa = noTradeHa.copy(
            decision = com.example.model.HighAccuracyDecision.CONFIRMED_LONG,
            signalState = com.example.model.HighAccuracySignalState.CONFIRMED,
            confluenceScore = 88,
            signalQuality = com.example.model.SignalQuality.HIGH,
            netTradePlan = confirmedPlan
        )

        val prefs = AlertPreferences(notificationsEnabled = true, autoWatchlistAlerts = true, cooldownMinutes = 15)
        val haConfig = BotConfig(analysisMode = com.example.model.AnalysisMode.HIGH_ACCURACY, watchlist = listOf("BTCUSDT"))

        val (suppressed, _) = SignalAlertEngine.evaluateAnalyses(
            analyses = listOf(base.copy(highAccuracy = noTradeHa)),
            rules = emptyList(),
            alertPrefs = prefs,
            botConfig = haConfig,
            lastFiredMap = emptyMap(),
            nowMillis = now
        )
        assertTrue("NO_TRADE in High Accuracy Mode must suppress auto-alerts", suppressed.isEmpty())

        val (fired, _) = SignalAlertEngine.evaluateAnalyses(
            analyses = listOf(base.copy(highAccuracy = confirmedHa)),
            rules = emptyList(),
            alertPrefs = prefs,
            botConfig = haConfig,
            lastFiredMap = emptyMap(),
            nowMillis = now
        )
        assertEquals(1, fired.size)
        assertTrue(fired.first().title.contains("CONFIRMED LONG"))
    }
}
