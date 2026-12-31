package com.example

import com.example.data.ChartTradeLifecycleStore
import com.example.model.ChartTradeLifecycleMachine
import com.example.model.ChartTradeLifecycleSnapshot
import com.example.model.ChartTradeLifecycleState
import com.example.model.ExchangeVerifiedPositionSnapshot
import com.example.model.TakeProfitStageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartTradeLifecycleTest {

    private val t0 = 1_767_000_000_000L

    private fun startTrade() = ChartTradeLifecycleMachine.beginEnterTrade(
        current = null,
        lifecycleId = "life-1",
        symbol = "BTCUSDT",
        side = "LONG",
        exchange = "BYBIT",
        environment = "DEMO",
        timeframeCode = "15m",
        matchedSignalId = "sig-100",
        plannedEntryPrice = 95000.0,
        stopLoss = 93500.0,
        tp1 = 96500.0,
        tp2 = 98000.0,
        tp3 = 100000.0,
        nowMs = t0
    ).getOrThrow()

    private fun exchangePos(
        remainingQty: Double = 0.1,
        tp1Done: Boolean = false,
        tp1Qty: Double = 0.0,
        tp2Done: Boolean = false,
        tp2Qty: Double = 0.0,
        tp3Done: Boolean = false,
        tp3Qty: Double = 0.0,
        isClosed: Boolean = false,
        realized: Double = 0.0,
        unrealized: Double = 120.0
    ) = ExchangeVerifiedPositionSnapshot(
        positionKey = "BYBIT:BTCUSDT:LONG:0",
        exchange = "BYBIT",
        environment = "DEMO",
        symbol = "BTCUSDT",
        side = "LONG",
        leverage = 10.0,
        actualEntryPrice = 95050.0,
        markPrice = 96250.0,
        originalQuantity = 0.1,
        remainingQuantity = remainingQty,
        executedPartialQty = tp1Qty + tp2Qty + tp3Qty,
        unrealizedPnlUsd = unrealized,
        realizedPnlUsd = realized,
        feesUsd = 4.5,
        fundingUsd = 1.5,
        currentStopLoss = 93500.0,
        tp1Completed = tp1Done,
        tp1ExecutedQty = tp1Qty,
        tp2Completed = tp2Done,
        tp2ExecutedQty = tp2Qty,
        tp3Completed = tp3Done,
        tp3ExecutedQty = tp3Qty,
        isClosed = isClosed,
        syncedAtMs = t0 + 10_000
    )

    @Test
    fun `enter trade prevents duplicate entry while syncing or active`() {
        val pending = startTrade()
        assertEquals(ChartTradeLifecycleState.POSITION_SYNC_PENDING, pending.state)
        val dupPending = ChartTradeLifecycleMachine.beginEnterTrade(
            current = pending,
            lifecycleId = "life-2",
            symbol = "ETHUSDT",
            side = "LONG",
            exchange = "BINANCE",
            environment = "TESTNET",
            timeframeCode = "15m",
            matchedSignalId = null,
            plannedEntryPrice = 3000.0,
            stopLoss = 2900.0,
            tp1 = 3100.0,
            tp2 = null,
            tp3 = null,
            nowMs = t0 + 1000
        )
        assertTrue(dupPending.isFailure)

        val active = ChartTradeLifecycleMachine.applyVerifiedExchangeSync(pending, exchangePos(), t0 + 2000)
        assertEquals(ChartTradeLifecycleState.ACTIVE_MONITORING, active.state)
        assertFalse(ChartTradeLifecycleMachine.isResetAllowed(active))
    }

    @Test
    fun `sync error never falsely marks unverified trade as active`() {
        val pending = startTrade()
        val err = ChartTradeLifecycleMachine.markSyncError(pending, "No open position found", t0 + 1000)
        assertEquals(ChartTradeLifecycleState.SYNC_ERROR, err.state)
        assertFalse(err.isLiveOpen)
        assertEquals("ERROR", err.exchangeSyncStatus)
        assertTrue(ChartTradeLifecycleMachine.isResetAllowed(err))
    }

    @Test
    fun `TP stages require verified exchange fills and advance to EXIT_READY`() {
        val active = ChartTradeLifecycleMachine.applyVerifiedExchangeSync(startTrade(), exchangePos(), t0 + 1000)
        assertTrue(active.tpLegs.all { it.status == TakeProfitStageStatus.PENDING })

        val tp1Partial = ChartTradeLifecycleMachine.applyVerifiedExchangeSync(
            active,
            exchangePos(remainingQty = 0.08, tp1Done = false, tp1Qty = 0.02, realized = 28.0),
            t0 + 2000
        )
        assertEquals(ChartTradeLifecycleState.TP_PARTIAL, tp1Partial.state)
        assertEquals(TakeProfitStageStatus.PARTIALLY_FILLED, tp1Partial.tpLegs[0].status)
        assertEquals(TakeProfitStageStatus.PENDING, tp1Partial.tpLegs[1].status)

        val allFilled = ChartTradeLifecycleMachine.applyVerifiedExchangeSync(
            tp1Partial,
            exchangePos(
                remainingQty = 0.01,
                tp1Done = true, tp1Qty = 0.03,
                tp2Done = true, tp2Qty = 0.03,
                tp3Done = true, tp3Qty = 0.03,
                realized = 280.0,
                unrealized = 25.0
            ),
            t0 + 3000
        )
        assertEquals(ChartTradeLifecycleState.EXIT_READY, allFilled.state)
        assertTrue(allFilled.allConfiguredTpsCompleted)
    }

    @Test
    fun `exit refuses silent discard when residual position remains open`() {
        val active = ChartTradeLifecycleMachine.applyVerifiedExchangeSync(startTrade(), exchangePos(remainingQty = 0.05), t0 + 1000)
        val checked = ChartTradeLifecycleMachine.requestExitCheck(active, exchangePos(remainingQty = 0.05), t0 + 2000)
        assertEquals(ChartTradeLifecycleState.EXIT_CONFIRMATION, checked.state)
        assertNotNull(checked.residualPositionWarning)
        assertFalse(ChartTradeLifecycleMachine.isResetAllowed(checked))

        val archiveBlocked = ChartTradeLifecycleMachine.finalizeAndArchive(
            ChartTradeLifecycleSnapshot(activeTrade = checked),
            t0 + 3000
        )
        assertTrue(archiveBlocked.isFailure)
    }

    @Test
    fun `confirmed flat exit archives trade, preserves history, and resets cleanly`() {
        val active = ChartTradeLifecycleMachine.applyVerifiedExchangeSync(
            startTrade(),
            exchangePos(remainingQty = 0.02, realized = 240.0, unrealized = 40.0),
            t0 + 1000
        )
        val closed = ChartTradeLifecycleMachine.requestExitCheck(active, exchangePos(remainingQty = 0.0, isClosed = true), t0 + 2000)
        assertEquals(ChartTradeLifecycleState.EXCHANGE_POSITION_CLOSED, closed.state)

        val finalized = ChartTradeLifecycleMachine.finalizeAndArchive(
            ChartTradeLifecycleSnapshot(activeTrade = closed),
            t0 + 3000
        ).getOrThrow()

        assertNull(finalized.activeTrade)
        assertEquals(1, finalized.archivedTrades.size)
        assertEquals("BTCUSDT", finalized.archivedTrades.first().symbol)
        assertEquals("WIN", finalized.archivedTrades.first().outcome)

        // Next signal can now cleanly enter without contaminating state
        val next = ChartTradeLifecycleMachine.beginEnterTrade(
            current = finalized.activeTrade,
            lifecycleId = "life-next",
            symbol = "ETHUSDT",
            side = "SHORT",
            exchange = "BINANCE",
            environment = "TESTNET",
            timeframeCode = "15m",
            matchedSignalId = "sig-200",
            plannedEntryPrice = 3200.0,
            stopLoss = 3300.0,
            tp1 = 3050.0,
            tp2 = null,
            tp3 = null,
            nowMs = t0 + 5000
        ).getOrThrow()
        assertEquals("ETHUSDT", next.symbol)
        assertEquals(1, next.tpLegs.size)
        assertEquals(TakeProfitStageStatus.PENDING, next.tpLegs.first().status)
    }

    @Test
    fun `lifecycle snapshot survives app restart JSON round-trip`() {
        val active = ChartTradeLifecycleMachine.applyVerifiedExchangeSync(startTrade(), exchangePos(), t0 + 1000)
        val snap = ChartTradeLifecycleSnapshot(activeTrade = active, lastUpdatedMs = t0 + 1000)
        val raw = ChartTradeLifecycleStore.serialize(snap)
        val restored = ChartTradeLifecycleStore.deserialize(raw)
        assertEquals(active.lifecycleId, restored.activeTrade?.lifecycleId)
        assertEquals(active.state, restored.activeTrade?.state)
        assertEquals(active.actualEntryPrice, restored.activeTrade?.actualEntryPrice ?: 0.0, 0.01)
    }

    @Test
    fun `per-symbol tracking isolates pairs and archives independently`() {
        val miraPending = ChartTradeLifecycleMachine.beginEnterTrade(
            current = null,
            lifecycleId = "life-mira",
            symbol = "MIRAUSDT",
            side = "LONG",
            exchange = "BYBIT",
            environment = "DEMO",
            timeframeCode = "15m",
            matchedSignalId = "sig-mira",
            plannedEntryPrice = 0.02649,
            stopLoss = 0.02621,
            tp1 = 0.026934,
            tp2 = 0.027224,
            tp3 = 0.027513,
            nowMs = t0
        ).getOrThrow()

        val miraActive = ChartTradeLifecycleMachine.applyVerifiedExchangeSync(
            miraPending,
            exchangePos(remainingQty = 3776.4).copy(
                positionKey = "BYBIT:MIRAUSDT:LONG:0",
                symbol = "MIRAUSDT",
                actualEntryPrice = 0.02649,
                markPrice = 0.02654,
                currentStopLoss = null,
                profitProtectionStatus = "SL MISSING",
                trendLifecycle = "Bullish Momentum"
            ),
            t0 + 1000
        )
        // Verified sync clears stale planned SL when exchange has no SL
        assertNull(miraActive.currentStopLoss)
        assertEquals(0.02621, miraActive.initialStopLoss ?: 0.0, 1e-6)
        assertEquals("Bullish Momentum", miraActive.trendLifecycle)

        var snap = ChartTradeLifecycleSnapshot().withTradeForSymbol(miraActive, t0 + 1000)

        // Switching to CFGUSDT must NOT show MIRAUSDT's tracking
        assertNotNull(snap.tradeForSymbol("MIRAUSDT"))
        assertNull(snap.tradeForSymbol("CFGUSDT"))

        // Entering CFGUSDT independently must succeed while MIRAUSDT remains active
        val cfgPending = ChartTradeLifecycleMachine.beginEnterTrade(
            current = snap.tradeForSymbol("CFGUSDT"),
            lifecycleId = "life-cfg",
            symbol = "CFGUSDT",
            side = "SHORT",
            exchange = "BYBIT",
            environment = "DEMO",
            timeframeCode = "15m",
            matchedSignalId = "sig-cfg",
            plannedEntryPrice = 0.35,
            stopLoss = 0.37,
            tp1 = 0.32,
            tp2 = null,
            tp3 = null,
            nowMs = t0 + 2000
        ).getOrThrow()
        val cfgActive = ChartTradeLifecycleMachine.applyVerifiedExchangeSync(
            cfgPending,
            exchangePos(remainingQty = 100.0).copy(
                positionKey = "BYBIT:CFGUSDT:SHORT:0",
                symbol = "CFGUSDT",
                side = "SHORT",
                actualEntryPrice = 0.35,
                markPrice = 0.34,
                currentStopLoss = 0.37
            ),
            t0 + 3000
        )
        snap = snap.withTradeForSymbol(cfgActive, t0 + 3000)

        assertEquals("MIRAUSDT", snap.tradeForSymbol("MIRAUSDT")?.symbol)
        assertEquals("CFGUSDT", snap.tradeForSymbol("CFGUSDT")?.symbol)
        assertEquals(2, snap.allActiveTrades().size)

        // Closing and archiving CFGUSDT must keep MIRAUSDT intact
        val cfgClosed = ChartTradeLifecycleMachine.requestExitCheck(
            cfgActive,
            exchangePos(remainingQty = 0.0, isClosed = true).copy(
                positionKey = "BYBIT:CFGUSDT:SHORT:0",
                symbol = "CFGUSDT",
                side = "SHORT"
            ),
            t0 + 4000
        )
        snap = snap.withTradeForSymbol(cfgClosed, t0 + 4000)
        val afterArchive = ChartTradeLifecycleMachine.finalizeAndArchiveForSymbol(snap, "CFGUSDT", t0 + 5000).getOrThrow()

        assertNull(afterArchive.tradeForSymbol("CFGUSDT"))
        assertNotNull(afterArchive.tradeForSymbol("MIRAUSDT"))
        assertEquals(1, afterArchive.archivedTrades.size)
        assertEquals("CFGUSDT", afterArchive.archivedTrades.first().symbol)
    }

    @Test
    fun `legacy snapshot JSON without activeTradesBySymbol resolves only matching symbol`() {
        val active = ChartTradeLifecycleMachine.applyVerifiedExchangeSync(startTrade(), exchangePos(), t0 + 1000)
        val rawWithMap = ChartTradeLifecycleStore.serialize(
            ChartTradeLifecycleSnapshot(activeTrade = active, lastUpdatedMs = t0 + 1000)
        )
        // Simulate legacy payload omitting activeTradesBySymbol
        val legacyJson = rawWithMap.replace(",\"activeTradesBySymbol\":{}", "")
        val restored = ChartTradeLifecycleStore.deserialize(legacyJson)
        assertNotNull(restored.tradeForSymbol("BTCUSDT"))
        assertNull(restored.tradeForSymbol("CFGUSDT"))
    }
}
