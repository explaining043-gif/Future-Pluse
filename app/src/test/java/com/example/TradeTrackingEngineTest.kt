package com.example

import com.example.analysis.TradeTrackingEngine
import com.example.data.BinanceFuturesStreamClient
import com.example.data.TrackedTradesStore
import com.example.model.BotConfig
import com.example.model.MarketPriceTick
import com.example.model.PerpContractInfo
import com.example.model.TrackedTradeRecord
import com.example.model.TrackingConnectionStatus
import com.example.model.TradeAlertType
import com.example.model.TradeDirection
import com.example.model.TradeEntryMethod
import com.example.model.TradeLifecycleState
import com.example.model.TradeNotificationPreferences
import com.example.model.TradePriceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TradeTrackingEngineTest {

    private val btcContract = PerpContractInfo(
        symbol = "BTCUSDT",
        baseAsset = "BTC",
        quoteAsset = "USDT",
        tickSize = 0.1,
        stepSize = 0.001,
        minQty = 0.001
    )

    private val ethContract = PerpContractInfo(
        symbol = "ETHUSDT",
        baseAsset = "ETH",
        quoteAsset = "USDT",
        tickSize = 0.01,
        stepSize = 0.001,
        minQty = 0.001
    )

    private fun buildSampleLongDraft(now: Long = 1_700_000_000_000L): TrackedTradeRecord {
        val signalSnapshot = com.example.model.OriginalSignalSnapshot(
            signalId = "HA-BTCUSDT-15m-1",
            symbol = "BTCUSDT",
            direction = TradeDirection.LONG,
            signalEntryPrice = 90_000.0,
            stopLoss = 88_000.0,
            tp1 = 93_000.0,
            tp2 = 95_000.0,
            tp3 = 97_000.0,
            suggestedLeverage = 10,
            suggestedQuantity = 0.050,
            confidencePct = 86,
            confluenceScore = 88,
            timeframeCode = "15m",
            signalGeneratedAtMillis = now,
            sourceModeLabel = "High Accuracy Mode"
        )
        return TrackedTradeRecord(
            tradeId = "trade-long-1",
            originalSignal = signalSnapshot,
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 90_000.0,
            initialQuantity = 0.050,
            remainingQuantity = 0.050,
            leverage = 10,
            stopLoss = 88_000.0,
            tp1 = 93_000.0,
            tp2 = 95_000.0,
            tp3 = 97_000.0,
            takerFeeRatePct = 0.05,
            slippagePct = 0.03,
            contractSpec = com.example.model.ContractSpecification(0.1, 0.001, 0.001, 1.0),
            lifecycleState = TradeLifecycleState.PENDING_CONFIRMATION,
            createdAtMillis = now
        )
    }

    private fun buildSampleShortDraft(now: Long = 1_700_000_000_000L): TrackedTradeRecord {
        val signalSnapshot = com.example.model.OriginalSignalSnapshot(
            signalId = "HA-ETHUSDT-15m-1",
            symbol = "ETHUSDT",
            direction = TradeDirection.SHORT,
            signalEntryPrice = 3_000.0,
            stopLoss = 3_100.0,
            tp1 = 2_850.0,
            tp2 = 2_750.0,
            tp3 = 2_650.0,
            suggestedLeverage = 10,
            suggestedQuantity = 1.0,
            confidencePct = 84,
            confluenceScore = 85,
            timeframeCode = "15m",
            signalGeneratedAtMillis = now,
            sourceModeLabel = "High Accuracy Mode"
        )
        return TrackedTradeRecord(
            tradeId = "trade-short-1",
            originalSignal = signalSnapshot,
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 3_000.0,
            initialQuantity = 1.0,
            remainingQuantity = 1.0,
            leverage = 10,
            stopLoss = 3_100.0,
            tp1 = 2_850.0,
            tp2 = 2_750.0,
            tp3 = 2_650.0,
            takerFeeRatePct = 0.05,
            slippagePct = 0.03,
            contractSpec = com.example.model.ContractSpecification(0.01, 0.001, 0.001, 1.0),
            lifecycleState = TradeLifecycleState.PENDING_CONFIRMATION,
            createdAtMillis = now
        )
    }

    @Test
    fun `long trade tracking calculates unrealized PnL fees and distances accurately`() {
        val t0 = 1_700_000_000_000L
        val prefs = TradeNotificationPreferences()
        val draft = buildSampleLongDraft(t0)
        assertEquals(TradeLifecycleState.PENDING_CONFIRMATION, draft.lifecycleState)

        val confirmOutcome = TradeTrackingEngine.confirmEntry(
            draft = draft,
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 90_000.0,
            quantity = 0.100,
            leverage = 10,
            stopLoss = 88_000.0,
            tp1 = 93_000.0,
            tp2 = 95_000.0,
            tp3 = 97_000.0,
            prefs = prefs,
            nowMillis = t0 + 1_000L
        )
        assertNull(confirmOutcome.rejectedReason)
        assertEquals(TradeLifecycleState.ACTIVE, confirmOutcome.updatedTrade.lifecycleState)
        assertEquals(1, confirmOutcome.notifications.size)
        assertEquals(TradeAlertType.TRADE_ENTRY_CONFIRMED, confirmOutcome.notifications.first().alertType)

        val tick = MarketPriceTick(
            symbol = "BTCUSDT",
            lastPrice = 91_500.0,
            markPrice = 91_480.0,
            timestampMillis = t0 + 61_000L,
            source = TrackingConnectionStatus.CONNECTED_WS
        )
        val eval = TradeTrackingEngine.evaluatePriceUpdate(confirmOutcome.updatedTrade, tick, prefs, nowMillis = t0 + 61_500L)
        val metrics = TradeTrackingEngine.calculateMetrics(eval.updatedTrade, t0 + 61_500L, TradePriceSource.LAST_PRICE)

        // Gross = (91500 - 90000) * 0.1 = +$150.00
        assertEquals(150.0, metrics.estimatedGrossUnrealizedPnlUsd, 0.01)
        assertTrue(metrics.estimatedNetUnrealizedPnlUsd < 150.0)
        assertTrue(metrics.estimatedNetUnrealizedPnlUsd > 135.0)
        assertEquals(0.0, metrics.confirmedRealizedPnlUsd, 0.001)
        assertEquals(60_500L, metrics.durationMillis)
        assertTrue(metrics.slDistancePct > 3.0)
        assertTrue(metrics.tp1DistancePct > 1.0)
    }

    @Test
    fun `short trade tracking calculates inverse PnL and distances accurately`() {
        val t0 = 1_700_000_000_000L
        val prefs = TradeNotificationPreferences()
        val draft = buildSampleShortDraft(t0)

        val confirmed = TradeTrackingEngine.confirmEntry(
            draft = draft,
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 3_000.0,
            quantity = 2.0,
            leverage = 10,
            stopLoss = 3_100.0,
            tp1 = 2_850.0,
            tp2 = 2_750.0,
            tp3 = 2_650.0,
            prefs = prefs,
            nowMillis = t0
        ).updatedTrade

        val tick = MarketPriceTick(
            symbol = "ETHUSDT",
            lastPrice = 2_900.0,
            markPrice = 2_902.0,
            timestampMillis = t0 + 10_000L,
            source = TrackingConnectionStatus.CONNECTED_WS
        )
        val updated = TradeTrackingEngine.evaluatePriceUpdate(confirmed, tick, prefs, nowMillis = t0 + 10_000L).updatedTrade
        val metrics = TradeTrackingEngine.calculateMetrics(updated, t0 + 10_000L, TradePriceSource.LAST_PRICE)

        // Gross = (3000 - 2900) * 2.0 = +$200.00
        assertEquals(200.0, metrics.estimatedGrossUnrealizedPnlUsd, 0.01)
        assertTrue(metrics.estimatedNetUnrealizedPnlUsd > 190.0)
        assertTrue(metrics.slDistancePct > 6.0)
        assertTrue(metrics.tp1DistancePct > 1.5)
    }

    @Test
    fun `method B manual entry calculates deviation and preserves original signal snapshot immutably`() {
        val t0 = 1_700_000_000_000L
        val prefs = TradeNotificationPreferences()
        val draft = buildSampleLongDraft(t0)

        val outcome = TradeTrackingEngine.confirmEntry(
            draft = draft,
            entryMethod = TradeEntryMethod.METHOD_B_ACTUAL_ENTRY,
            actualEntryPrice = 90_450.0, // +0.50% higher than signal entry 90,000
            quantity = 0.080,
            leverage = 5,
            stopLoss = 88_200.0,
            tp1 = 93_500.0,
            tp2 = 95_500.0,
            tp3 = 98_000.0,
            prefs = prefs,
            nowMillis = t0
        )
        assertNull(outcome.rejectedReason)
        val active = outcome.updatedTrade
        assertEquals(TradeEntryMethod.METHOD_B_ACTUAL_ENTRY, active.entryMethod)
        // Original signal snapshot stays untouched
        assertEquals(90_000.0, active.originalSignal.signalEntryPrice, 0.001)
        assertEquals(88_000.0, active.originalSignal.stopLoss, 0.001)
        assertEquals(10, active.originalSignal.suggestedLeverage)
        // Actual execution stored separately
        assertEquals(90_450.0, active.actualEntryPrice, 0.001)
        assertEquals(5, active.leverage)

        val deviation = TradeTrackingEngine.computeEntryDeviation(
            originalEntry = active.originalSignal.signalEntryPrice,
            actualEntry = active.actualEntryPrice,
            direction = TradeDirection.LONG
        )
        assertEquals(450.0, deviation.deltaPrice, 0.01)
        assertEquals(0.50, deviation.deltaPct, 0.01)
        assertFalse(deviation.isFavorableSlippage)
    }

    @Test
    fun `tp1 tp2 tp3 detection and customizable approaching threshold fire cleanly without duplicates`() {
        val t0 = 1_700_000_000_000L
        val prefs = TradeNotificationPreferences(approachingThresholdPct = 10.0)
        var trade = TradeTrackingEngine.confirmEntry(
            draft = buildSampleLongDraft(t0),
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 90_000.0,
            quantity = 0.1,
            leverage = 10,
            stopLoss = 88_000.0,
            tp1 = 93_000.0,
            tp2 = 95_000.0,
            tp3 = 97_000.0,
            prefs = prefs,
            nowMillis = t0
        ).updatedTrade

        // 10% of (93000 - 90000 = 3000) is 300 => >= 92700 approaches TP1
        val approachTick = MarketPriceTick("BTCUSDT", lastPrice = 92_750.0, markPrice = 92_740.0, timestampMillis = t0 + 1_000L, source = TrackingConnectionStatus.CONNECTED_WS)
        val out1 = TradeTrackingEngine.evaluatePriceUpdate(trade, approachTick, prefs, nowMillis = t0 + 1_000L)
        assertTrue(out1.notifications.any { it.alertType == TradeAlertType.TP1_APPROACHING })
        trade = out1.updatedTrade

        // Repeated tick in approaching zone must NOT duplicate TP1_APPROACHING
        val approachRepeat = MarketPriceTick("BTCUSDT", lastPrice = 92_800.0, markPrice = 92_790.0, timestampMillis = t0 + 2_000L, source = TrackingConnectionStatus.CONNECTED_WS)
        val outRepeat = TradeTrackingEngine.evaluatePriceUpdate(trade, approachRepeat, prefs, nowMillis = t0 + 2_000L)
        assertTrue(outRepeat.notifications.isEmpty())
        trade = outRepeat.updatedTrade

        // Reach TP1 -> TP1_HIT
        val tp1Tick = MarketPriceTick("BTCUSDT", lastPrice = 93_050.0, markPrice = 93_040.0, timestampMillis = t0 + 3_000L, source = TrackingConnectionStatus.CONNECTED_WS)
        val outTp1 = TradeTrackingEngine.evaluatePriceUpdate(trade, tp1Tick, prefs, nowMillis = t0 + 3_000L)
        assertEquals(TradeLifecycleState.TP1_HIT, outTp1.updatedTrade.lifecycleState)
        assertTrue(outTp1.notifications.any { it.alertType == TradeAlertType.TP1_HIT })
        assertEquals(0.1, outTp1.updatedTrade.remainingQuantity, 0.0001) // never assumes auto-exit
        trade = outTp1.updatedTrade

        // Reach TP2 -> TP2_HIT
        val tp2Tick = MarketPriceTick("BTCUSDT", lastPrice = 95_010.0, markPrice = 95_000.0, timestampMillis = t0 + 4_000L, source = TrackingConnectionStatus.CONNECTED_WS)
        val outTp2 = TradeTrackingEngine.evaluatePriceUpdate(trade, tp2Tick, prefs, nowMillis = t0 + 4_000L)
        assertEquals(TradeLifecycleState.TP2_HIT, outTp2.updatedTrade.lifecycleState)
        assertTrue(outTp2.notifications.any { it.alertType == TradeAlertType.TP2_HIT })
        trade = outTp2.updatedTrade

        // Reach TP3 -> TP3_HIT (terminal)
        val tp3Tick = MarketPriceTick("BTCUSDT", lastPrice = 97_100.0, markPrice = 97_050.0, timestampMillis = t0 + 5_000L, source = TrackingConnectionStatus.CONNECTED_WS)
        val outTp3 = TradeTrackingEngine.evaluatePriceUpdate(trade, tp3Tick, prefs, nowMillis = t0 + 5_000L)
        assertEquals(TradeLifecycleState.TP3_HIT, outTp3.updatedTrade.lifecycleState)
        assertTrue(outTp3.notifications.any { it.alertType == TradeAlertType.TP3_HIT })
    }

    @Test
    fun `stop loss approaching and hit respect Mark vs Last price preference`() {
        val t0 = 1_700_000_000_000L
        val prefsMark = TradeNotificationPreferences(approachingThresholdPct = 10.0, useMarkPriceForStopLoss = true)
        var trade = TradeTrackingEngine.confirmEntry(
            draft = buildSampleLongDraft(t0),
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 90_000.0,
            quantity = 0.1,
            leverage = 10,
            stopLoss = 88_000.0,
            tp1 = 93_000.0,
            tp2 = 95_000.0,
            tp3 = 97_000.0,
            prefs = prefsMark,
            nowMillis = t0
        ).updatedTrade

        // Last price wicked down to 87,950 (below SL 88,000) BUT Mark price held at 88,150 (within 10% of SL = 88,200)
        // Because useMarkPriceForStopLoss=true, it must fire STOP_LOSS_APPROACHING, NOT STOP_LOSS_HIT
        val wickTick = MarketPriceTick("BTCUSDT", lastPrice = 87_950.0, markPrice = 88_150.0, timestampMillis = t0 + 1_000L, source = TrackingConnectionStatus.CONNECTED_WS)
        val outApproach = TradeTrackingEngine.evaluatePriceUpdate(trade, wickTick, prefsMark, nowMillis = t0 + 1_000L)
        assertEquals(TradeLifecycleState.ACTIVE, outApproach.updatedTrade.lifecycleState)
        assertTrue(outApproach.notifications.any { it.alertType == TradeAlertType.STOP_LOSS_APPROACHING })
        assertEquals(TradePriceSource.MARK_PRICE, outApproach.notifications.first { it.alertType == TradeAlertType.STOP_LOSS_APPROACHING }.priceSource)
        trade = outApproach.updatedTrade

        // Now Mark Price breaches 87,980 -> STOP_LOSS_HIT
        val markBreachTick = MarketPriceTick("BTCUSDT", lastPrice = 87_970.0, markPrice = 87_980.0, timestampMillis = t0 + 2_000L, source = TrackingConnectionStatus.CONNECTED_WS)
        val outSl = TradeTrackingEngine.evaluatePriceUpdate(trade, markBreachTick, prefsMark, nowMillis = t0 + 2_000L)
        assertEquals(TradeLifecycleState.STOP_LOSS_HIT, outSl.updatedTrade.lifecycleState)
        assertTrue(outSl.notifications.any { it.alertType == TradeAlertType.STOP_LOSS_HIT })
    }

    @Test
    fun `partial take profits track remaining quantity and confirmed realized PnL independently`() {
        val t0 = 1_700_000_000_000L
        val prefs = TradeNotificationPreferences()
        val active = TradeTrackingEngine.confirmEntry(
            draft = buildSampleLongDraft(t0),
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 90_000.0,
            quantity = 0.200,
            leverage = 10,
            stopLoss = 88_000.0,
            tp1 = 93_000.0,
            tp2 = 95_000.0,
            tp3 = 97_000.0,
            prefs = prefs,
            nowMillis = t0
        ).updatedTrade

        val afterPartial = TradeTrackingEngine.confirmPartialExit(
            trade = active,
            exitedQty = 0.100,
            exitPrice = 93_000.0,
            priceSource = TradePriceSource.LAST_PRICE,
            milestoneLabel = "TP1 Partial",
            nowMillis = t0 + 5_000L
        ).updatedTrade

        assertEquals(0.100, afterPartial.remainingQuantity, 0.0001)
        assertEquals(TradeLifecycleState.ACTIVE, afterPartial.lifecycleState)
        assertEquals(1, afterPartial.partialExits.size)
        // Realized gross = +$300 minus fees (~$11.9)
        assertTrue(afterPartial.confirmedRealizedPnlUsd > 280.0)

        // Closing remaining 0.100 @ 95,000 finalizes position
        val fullyClosed = TradeTrackingEngine.confirmPartialExit(
            trade = afterPartial,
            exitedQty = 0.100,
            exitPrice = 95_000.0,
            priceSource = TradePriceSource.LAST_PRICE,
            milestoneLabel = "TP2 Final Partial",
            nowMillis = t0 + 10_000L
        ).updatedTrade

        assertEquals(0.0, fullyClosed.remainingQuantity, 0.0001)
        assertEquals(TradeLifecycleState.MANUALLY_CLOSED, fullyClosed.lifecycleState)
        assertTrue(fullyClosed.confirmedRealizedPnlUsd > 750.0)
    }

    @Test
    fun `multiple simultaneous long and short trades evaluate independently`() {
        val t0 = 1_700_000_000_000L
        val prefs = TradeNotificationPreferences()
        val btcLong = TradeTrackingEngine.confirmEntry(
            draft = buildSampleLongDraft(t0),
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 90_000.0,
            quantity = 0.1,
            leverage = 10,
            stopLoss = 88_000.0,
            tp1 = 93_000.0,
            tp2 = 95_000.0,
            tp3 = 97_000.0,
            prefs = prefs,
            nowMillis = t0
        ).updatedTrade

        val ethShort = TradeTrackingEngine.confirmEntry(
            draft = buildSampleShortDraft(t0),
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 3_000.0,
            quantity = 1.0,
            leverage = 10,
            stopLoss = 3_100.0,
            tp1 = 2_850.0,
            tp2 = 2_750.0,
            tp3 = 2_650.0,
            prefs = prefs,
            nowMillis = t0
        ).updatedTrade

        // Tick for ETHUSDT must reject for BTCUSDT and hit TP1 for ETHUSDT
        val ethTp1Tick = MarketPriceTick("ETHUSDT", lastPrice = 2_845.0, markPrice = 2_848.0, timestampMillis = t0 + 5_000L, source = TrackingConnectionStatus.CONNECTED_WS)
        val btcCheck = TradeTrackingEngine.evaluatePriceUpdate(btcLong, ethTp1Tick, prefs, nowMillis = t0 + 5_000L)
        assertNotNull(btcCheck.rejectedReason)

        val ethOut = TradeTrackingEngine.evaluatePriceUpdate(ethShort, ethTp1Tick, prefs, nowMillis = t0 + 5_000L)
        assertNull(ethOut.rejectedReason)
        assertEquals(TradeLifecycleState.TP1_HIT, ethOut.updatedTrade.lifecycleState)
        assertEquals(TradeLifecycleState.ACTIVE, btcLong.lifecycleState)
    }

    @Test
    fun `multi-target price gap triggers sequential TP1 and TP2 milestones without missing skipped targets`() {
        val t0 = 1_700_000_000_000L
        val prefs = TradeNotificationPreferences()
        val active = TradeTrackingEngine.confirmEntry(
            draft = buildSampleLongDraft(t0),
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 90_000.0,
            quantity = 0.1,
            leverage = 10,
            stopLoss = 88_000.0,
            tp1 = 93_000.0,
            tp2 = 95_000.0,
            tp3 = 97_000.0,
            prefs = prefs,
            nowMillis = t0
        ).updatedTrade

        // Sudden gap straight from 90,000 to 95,400 (past both TP1 and TP2)
        val gapTick = MarketPriceTick("BTCUSDT", lastPrice = 95_400.0, markPrice = 95_350.0, timestampMillis = t0 + 2_000L, source = TrackingConnectionStatus.CONNECTED_WS)
        val outcome = TradeTrackingEngine.evaluatePriceUpdate(active, gapTick, prefs, nowMillis = t0 + 2_000L)

        assertTrue(outcome.updatedTrade.tp1Hit)
        assertTrue(outcome.updatedTrade.tp2Hit)
        assertFalse(outcome.updatedTrade.tp3Hit)
        assertEquals(TradeLifecycleState.TP2_HIT, outcome.updatedTrade.lifecycleState)
        assertTrue(outcome.notifications.any { it.alertType == TradeAlertType.TP1_HIT })
        assertTrue(outcome.notifications.any { it.alertType == TradeAlertType.TP2_HIT })
    }

    @Test
    fun `websocket json parsing and connection lost restored edge notifications fire without spam`() {
        val markJson = """{"stream":"btcusdt@markPrice@1s","data":{"e":"markPriceUpdate","E":1700000010000,"s":"BTCUSDT","p":"91234.50"}}"""
        val miniJson = """{"stream":"btcusdt@miniTicker","data":{"e":"24hrMiniTicker","E":1700000011000,"s":"BTCUSDT","c":"91240.00"}}"""

        val markTick = BinanceFuturesStreamClient.parseCombinedStreamMessage(markJson)
        val miniTick = BinanceFuturesStreamClient.parseCombinedStreamMessage(miniJson)
        assertNotNull(markTick)
        assertNotNull(miniTick)
        assertEquals(91_234.50, markTick!!.markPrice!!, 0.001)
        assertEquals(91_240.00, miniTick!!.lastPrice!!, 0.001)

        val t0 = 1_700_000_000_000L
        val prefs = TradeNotificationPreferences()
        var trade = TradeTrackingEngine.confirmEntry(
            draft = buildSampleLongDraft(t0),
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 90_000.0,
            quantity = 0.1,
            leverage = 10,
            stopLoss = 88_000.0,
            tp1 = 93_000.0,
            tp2 = 95_000.0,
            tp3 = 97_000.0,
            prefs = prefs,
            nowMillis = t0
        ).updatedTrade.copy(connectionStatus = TrackingConnectionStatus.CONNECTED_WS)

        // Disconnect 1 -> fires CONNECTION_LOST once
        val loss1 = TradeTrackingEngine.handleConnectionTransition(trade, isConnected = false, nextStatus = TrackingConnectionStatus.DISCONNECTED, prefs = prefs, nowMillis = t0 + 5_000L)
        assertEquals(1, loss1.notifications.size)
        assertEquals(TradeAlertType.CONNECTION_LOST, loss1.notifications.first().alertType)
        trade = loss1.updatedTrade

        // Repeated poll while disconnected -> NO duplicate notification
        val lossRepeat = TradeTrackingEngine.handleConnectionTransition(trade, isConnected = false, nextStatus = TrackingConnectionStatus.RECONNECTING, prefs = prefs, nowMillis = t0 + 10_000L)
        assertTrue(lossRepeat.notifications.isEmpty())
        trade = lossRepeat.updatedTrade

        // Reconnect -> fires TRACKING_RESTORED once
        val restored = TradeTrackingEngine.handleConnectionTransition(trade, isConnected = true, nextStatus = TrackingConnectionStatus.CONNECTED_WS, prefs = prefs, nowMillis = t0 + 15_000L)
        assertEquals(1, restored.notifications.size)
        assertEquals(TradeAlertType.TRACKING_RESTORED, restored.notifications.first().alertType)
    }

    @Test
    fun `incorrect and stale market data ticks are safely rejected`() {
        val t0 = 1_700_000_000_000L
        val prefs = TradeNotificationPreferences()
        val active = TradeTrackingEngine.confirmEntry(
            draft = buildSampleLongDraft(t0),
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 90_000.0,
            quantity = 0.1,
            leverage = 10,
            stopLoss = 88_000.0,
            tp1 = 93_000.0,
            tp2 = 95_000.0,
            tp3 = 97_000.0,
            prefs = prefs,
            nowMillis = t0
        ).updatedTrade

        // 1. Stale tick (120s old > 45s limit)
        val staleTick = MarketPriceTick("BTCUSDT", 95_000.0, 95_000.0, timestampMillis = t0, source = TrackingConnectionStatus.CONNECTED_WS)
        val staleOutcome = TradeTrackingEngine.evaluatePriceUpdate(active, staleTick, prefs, nowMillis = t0 + 120_000L)
        assertNotNull(staleOutcome.rejectedReason)
        assertFalse(staleOutcome.updatedTrade.tp1Hit)
        assertEquals(TrackingConnectionStatus.STALE_DATA, staleOutcome.updatedTrade.connectionStatus)

        // 2. Negative/zero price
        val badPriceTick = MarketPriceTick("BTCUSDT", -100.0, null, timestampMillis = t0 + 1_000L, source = TrackingConnectionStatus.CONNECTED_WS)
        val badOutcome = TradeTrackingEngine.evaluatePriceUpdate(active, badPriceTick, prefs, nowMillis = t0 + 1_000L)
        assertNotNull(badOutcome.rejectedReason)

        // 3. Extreme divergence (>25%) between Mark & Last
        val outlierTick = MarketPriceTick("BTCUSDT", lastPrice = 90_000.0, markPrice = 150_000.0, timestampMillis = t0 + 1_000L, source = TrackingConnectionStatus.CONNECTED_WS)
        val outlierOutcome = TradeTrackingEngine.evaluatePriceUpdate(active, outlierTick, prefs, nowMillis = t0 + 1_000L)
        assertNotNull(outlierOutcome.rejectedReason)
    }

    @Test
    fun `tracked trades store serializes and deserializes state cleanly for app restart recovery`() {
        val t0 = 1_700_000_000_000L
        val prefs = TradeNotificationPreferences(approachingThresholdPct = 15.0, useMarkPriceForStopLoss = false)
        val active = TradeTrackingEngine.confirmEntry(
            draft = buildSampleLongDraft(t0),
            entryMethod = TradeEntryMethod.METHOD_B_ACTUAL_ENTRY,
            actualEntryPrice = 90_125.0,
            quantity = 0.2,
            leverage = 8,
            stopLoss = 88_100.0,
            tp1 = 93_000.0,
            tp2 = 95_000.0,
            tp3 = 97_000.0,
            prefs = prefs,
            nowMillis = t0
        ).updatedTrade

        val jsonTrades = TrackedTradesStore.serializeTrades(listOf(active))
        val restoredTrades = TrackedTradesStore.deserializeTrades(jsonTrades)
        assertEquals(1, restoredTrades.size)
        val restored = restoredTrades.first()
        assertEquals(active.tradeId, restored.tradeId)
        assertEquals(active.originalSignal.signalEntryPrice, restored.originalSignal.signalEntryPrice, 0.001)
        assertEquals(90_125.0, restored.actualEntryPrice, 0.001)
        assertEquals(TradeLifecycleState.ACTIVE, restored.lifecycleState)
        assertEquals(active.firedNotificationKeys, restored.firedNotificationKeys)

        val jsonPrefs = TrackedTradesStore.serializeNotificationPreferences(prefs)
        val restoredPrefs = TrackedTradesStore.deserializeNotificationPreferences(jsonPrefs)
        assertEquals(15.0, restoredPrefs.approachingThresholdPct, 0.001)
        assertFalse(restoredPrefs.useMarkPriceForStopLoss)
    }

    @Test
    fun `evaluatePriceUpdate preserves TP1 partial exit and smart risk eventHistory and keeps initialRisk anchored`() {
        val t0 = 1_700_000_000_000L
        val prefs = TradeNotificationPreferences(approachingThresholdPct = 10.0)
        val cfg = BotConfig(
            partialTpEnabled = true,
            tp1AllocationPct = 40.0,
            tp2AllocationPct = 35.0,
            tp3AllocationPct = 25.0,
            autoBreakEvenEnabled = true,
            breakEvenTriggerR = 0.75,
            trailingSlEnabled = false,
            profitLockFloorEnabled = true,
            profitLockTriggerR = 1.5
        )
        val active = TradeTrackingEngine.confirmEntry(
            draft = buildSampleLongDraft(t0),
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 90_000.0,
            quantity = 0.1,
            leverage = 10,
            stopLoss = 88_000.0,
            tp1 = 93_000.0,
            tp2 = 95_000.0,
            tp3 = 97_000.0,
            prefs = prefs,
            nowMillis = t0
        ).updatedTrade

        // Step 1: Price reaches 91,600 (R = 1600/2000 = 0.80R >= 0.75R -> Break-Even triggers, < 1.5R Profit Lock)
        val beTick = MarketPriceTick("BTCUSDT", 91_600.0, 91_600.0, t0 + 5_000L, TrackingConnectionStatus.CONNECTED_WS)
        val afterBe = TradeTrackingEngine.evaluatePriceUpdate(active, beTick, prefs, t0 + 5_000L, config = cfg).updatedTrade
        assertTrue(afterBe.stopLoss > 90_000.0)
        assertTrue(afterBe.eventHistory.any { it.eventType == TradeAlertType.BREAK_EVEN_TRIGGERED.name })
        // Profit lock should NOT fire at 0.8R just because Break-Even narrowed current SL distance
        assertFalse(afterBe.eventHistory.any { it.eventType == TradeAlertType.PROFIT_LOCK_ACTIVATED.name })

        // Step 2: Price hits TP1 (93,000) -> TP1_HIT & PARTIAL_EXIT_CONFIRMED must both remain in eventHistory
        val tp1Tick = MarketPriceTick("BTCUSDT", 93_050.0, 93_050.0, t0 + 10_000L, TrackingConnectionStatus.CONNECTED_WS)
        val afterTp1 = TradeTrackingEngine.evaluatePriceUpdate(afterBe, tp1Tick, prefs, t0 + 10_000L, config = cfg).updatedTrade
        assertTrue(afterTp1.tp1Hit)
        assertTrue(afterTp1.remainingQuantity < 0.1)
        assertTrue(afterTp1.eventHistory.any { it.eventType == TradeAlertType.TP1_HIT.name })
        assertTrue(afterTp1.eventHistory.any { it.eventType == TradeAlertType.PARTIAL_EXIT_CONFIRMED.name })
        assertTrue(afterTp1.eventHistory.any { it.eventType == TradeAlertType.BREAK_EVEN_TRIGGERED.name })
    }
}
