package com.example

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.SignalStabilityPersistence
import com.example.analysis.SignalStabilityTracker
import com.example.data.BotPreferencesStore
import com.example.data.ProfitGuidanceStore
import com.example.data.SignalStabilityStore
import com.example.profitmanagement.TradeGuidanceCoordinator
import com.example.model.AlertPreferences
import com.example.model.AnalysisMode
import com.example.model.BotConfig
import com.example.model.BreakoutDirection
import com.example.model.Candle
import com.example.model.CandlePatternType
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracyEvaluation
import com.example.model.HighAccuracySignalState
import com.example.model.ManualPositionDraft
import com.example.model.MarketFeedSource
import com.example.model.MarketStructureState
import com.example.model.NetTradePlan
import com.example.model.PersistedSignalCooldown
import com.example.model.PersistedSignalRecord
import com.example.model.PersistedSignalStabilitySnapshot
import com.example.model.PositionOriginKind
import com.example.model.PriceActionSetup
import com.example.model.ProfitPositionSide
import com.example.model.SignalGateResult
import com.example.model.SignalQuality
import com.example.model.SignalStabilityLoadResult
import com.example.model.SignalStabilityLoadStatus
import com.example.model.SrReactionType
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TimeframeTrendStatus
import com.example.model.TrendBias
import com.example.notifications.SignalAlertEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3Step1dSignalPersistenceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * Thread-safe fake DataStore<Preferences> backed by a shared Preferences snapshot
     * so we can test real SignalStabilityStore serialization, schema versioning,
     * migration, and simulated app restarts deterministically without DataStore singleton locks.
     */
    private class RestartableFakePrefsDataStore(
        initial: Preferences = emptyPreferences()
    ) : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state

        var writeCount: Int = 0
            private set

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences
        ): Preferences = mutex.withLock {
            val next = transform(state.value)
            state.value = next
            writeCount++
            next
        }

        suspend fun overwriteRaw(transform: (MutablePreferences) -> Unit) {
            mutex.withLock {
                val mutable = state.value.toMutablePreferences()
                transform(mutable)
                state.value = mutable
            }
        }
    }

    private fun buildEvaluation(
        symbol: String = "BTCUSDT",
        timeframe: Timeframe = Timeframe.M15,
        decision: HighAccuracyDecision = HighAccuracyDecision.CONFIRMED_LONG,
        entryPrice: Double = 60_000.0,
        candleCloseMillis: Long = 1_700_000_000_000L,
        evaluatedAtMillis: Long = candleCloseMillis + 1_000L,
        expirationBars: Int = 4,
        confluenceScore: Int = 88,
        withUiContext: Boolean = true
    ): HighAccuracyEvaluation {
        val isLong = decision == HighAccuracyDecision.CONFIRMED_LONG
        val isShort = decision == HighAccuracyDecision.CONFIRMED_SHORT
        val plan = if (isLong || isShort) {
            val sl = if (isLong) entryPrice * 0.985 else entryPrice * 1.015
            val tp1 = if (isLong) entryPrice * 1.0225 else entryPrice * 0.9775
            val tp2 = if (isLong) entryPrice * 1.0375 else entryPrice * 0.9625
            val tp3 = if (isLong) entryPrice * 1.0525 else entryPrice * 0.9475
            NetTradePlan(
                direction = decision,
                entryPrice = entryPrice,
                stopLoss = sl,
                takeProfit1 = tp1,
                takeProfit2 = tp2,
                takeProfit3 = tp3,
                positionSizeUnits = 0.5,
                notionalUsd = 30_000.0,
                requiredMarginUsd = 3_000.0,
                estLiquidationPrice = if (isLong) entryPrice * 0.905 else entryPrice * 1.095,
                estLiquidationDistancePct = 9.5,
                grossRiskRewardTp1 = 1.5,
                grossRiskRewardTp2 = 2.5,
                netRiskRewardTp1 = 1.38,
                netRiskRewardTp2 = 2.32,
                roundTripFeeAndSlippagePct = 0.16,
                estimatedFundingCostPct = 0.01,
                netRiskDollar = 450.0
            )
        } else null

        val pa = PriceActionSetup(
            confirmedBreakout = when {
                isLong -> BreakoutDirection.BULLISH
                isShort -> BreakoutDirection.BEARISH
                else -> BreakoutDirection.NONE
            },
            breakoutRetest = BreakoutDirection.NONE,
            structure = if (isShort) MarketStructureState.DOWNTREND_LH_LL else MarketStructureState.UPTREND_HH_HL,
            candlePattern = CandlePatternType.NONE,
            srReaction = SrReactionType.NONE,
            swingHighs = emptyList(),
            swingLows = emptyList(),
            details = listOf("Breakout confirmed")
        )

        val statuses = if (withUiContext) {
            mapOf(
                timeframe to TimeframeTrendStatus(
                    timeframe = timeframe,
                    roleLabel = "Entry",
                    trend = if (isShort) TrendBias.STRONG_BEARISH else TrendBias.STRONG_BULLISH,
                    ema9 = entryPrice,
                    ema21 = entryPrice * 0.995,
                    ema50 = entryPrice * 0.99,
                    ema200 = entryPrice * 0.97,
                    adx14 = 28.0,
                    plusDi = 30.0,
                    minusDi = 14.0,
                    rsi14 = 58.0,
                    macdHist = 12.0,
                    atr14 = entryPrice * 0.01,
                    marketStructure = pa.structure,
                    closedAtMillis = candleCloseMillis
                )
            )
        } else emptyMap()

        val gates = if (withUiContext) {
            listOf(SignalGateResult(1, "Valid Market Data", true, "OK"))
        } else emptyList()

        return HighAccuracyEvaluation(
            symbol = symbol,
            entryTimeframe = timeframe,
            mode = AnalysisMode.HIGH_ACCURACY,
            decision = decision,
            signalState = if (decision == HighAccuracyDecision.NO_TRADE) {
                HighAccuracySignalState.PENDING
            } else {
                HighAccuracySignalState.CONFIRMED
            },
            confluenceScore = confluenceScore,
            scoreThreshold = 80,
            signalQuality = if (decision == HighAccuracyDecision.NO_TRADE) SignalQuality.NONE else SignalQuality.HIGH,
            calibratedWinProbabilityPct = 66,
            calibrationSampleNote = "OOS calibrated (n=25)",
            categoryScores = emptyList(),
            mtfStatuses = statuses,
            priceAction = pa,
            gates = gates,
            rejectionReasons = if (decision == HighAccuracyDecision.NO_TRADE) listOf("Gate 3 failed") else emptyList(),
            netTradePlan = plan,
            candleConfirmationTimeMillis = candleCloseMillis,
            expiresAtMillis = candleCloseMillis + timeframe.durationMillis * expirationBars,
            adx14 = 28.0,
            bbWidthPct = 3.2,
            volumeRatio = 1.6,
            evaluatedAtMillis = evaluatedAtMillis,
            calibrationSampleCount = 25,
            spotFallbackBlocked = false
        )
    }

    private fun buildSteadyCandles(
        count: Int,
        tf: Timeframe,
        endTime: Long,
        startPrice: Double,
        step: Double
    ): List<Candle> {
        val tfMs = tf.durationMillis
        val firstOpen = endTime - count * tfMs - 30_000L
        var price = startPrice
        return (0 until count).map { i ->
            val openTime = firstOpen + i * tfMs
            val open = price
            val delta = if (i % 6 == 3) -step * 0.7 else step * 1.25
            val close = (open + delta).coerceAtLeast(1.0)
            val high = maxOf(open, close) * 1.002
            val low = minOf(open, close) * 0.998
            price = close
            Candle(
                openTime = openTime,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = 1800.0,
                closeTime = openTime + tfMs - 1L,
                quoteVolume = 1800.0 * close,
                trades = 400L
            )
        }
    }

    private fun buildBreakoutEntrySeries(nowMillis: Long): List<Candle> {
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

    @Test
    fun test01_savingAndRestoringConfirmedSignalsPreservesAllRequiredMetadata(): Unit = runBlocking {
        val fakeDs = RestartableFakePrefsDataStore()
        val store1 = SignalStabilityStore(fakeDs)
        val tracker1 = SignalStabilityTracker(store1, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

        val candleTime = 1_700_000_000_000L
        val confirmTime = candleTime + 2_000L
        val cfg = BotConfig(signalCooldownMinutes = 30, signalExpirationBars = 4)
        val candidate = buildEvaluation(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            decision = HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = 62_500.0,
            candleCloseMillis = candleTime,
            evaluatedAtMillis = confirmTime
        )

        val confirmed = tracker1.reconcile(candidate, 62_500.0, TrendBias.STRONG_BULLISH, cfg, confirmTime)
        tracker1.flushPersistence()

        assertEquals(HighAccuracySignalState.CONFIRMED, confirmed.signalState)
        assertNotNull(confirmed.signalId)
        assertTrue(fakeDs.writeCount == 1)

        // Simulate full app restart with brand new store & tracker on same persisted storage
        val store2 = SignalStabilityStore(fakeDs)
        val tracker2 = SignalStabilityTracker(store2, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        val restoreTime = confirmTime + 60_000L
        val restoreStatus = tracker2.ensureRestored(restoreTime)

        assertTrue(restoreStatus.restored)
        assertEquals(1, restoreStatus.activeConfirmedCount)
        assertEquals(0, restoreStatus.expiredOnRestoreCount)

        val restoredRecord = tracker2.getRecord("BTCUSDT", Timeframe.M15)!!
        val restoredPlan = restoredRecord.evaluation.netTradePlan!!
        val origPlan = candidate.netTradePlan!!
        assertEquals(confirmed.signalId, restoredRecord.signalId)
        assertEquals(HighAccuracySignalState.CONFIRMED, restoredRecord.evaluation.signalState)
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, restoredRecord.evaluation.decision)
        assertEquals(62_500.0, restoredPlan.entryPrice, 1e-6)
        assertEquals(origPlan.stopLoss, restoredPlan.stopLoss, 1e-6)
        assertEquals(origPlan.takeProfit1, restoredPlan.takeProfit1, 1e-6)
        assertEquals(origPlan.takeProfit2, restoredPlan.takeProfit2, 1e-6)
        assertEquals(origPlan.takeProfit3, restoredPlan.takeProfit3, 1e-6)
        assertEquals(candleTime, restoredRecord.evaluation.candleConfirmationTimeMillis)
        assertEquals(candidate.expiresAtMillis, restoredRecord.evaluation.expiresAtMillis)

        // Reconciling a NO_TRADE on the same candle still yields the immutable CONFIRMED signal + hydrates UI context
        val noTradeSameBar = buildEvaluation(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            decision = HighAccuracyDecision.NO_TRADE,
            entryPrice = 62_450.0,
            candleCloseMillis = candleTime,
            evaluatedAtMillis = restoreTime
        )
        val reconciled = tracker2.reconcile(noTradeSameBar, 62_450.0, TrendBias.STRONG_BULLISH, cfg, restoreTime)
        assertEquals(HighAccuracySignalState.CONFIRMED, reconciled.signalState)
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, reconciled.decision)
        assertEquals(confirmed.signalId, reconciled.signalId)
        assertEquals(62_500.0, reconciled.netTradePlan!!.entryPrice, 1e-6)
        assertTrue(reconciled.mtfStatuses.isNotEmpty())
        assertTrue(reconciled.gates.isNotEmpty())
        // Reconciling same steady state should NOT cause extra disk writes
        assertEquals(1, fakeDs.writeCount)
    }

    @Test
    fun test02_restoringCooldownStateAfterSimulatedRestartAndPersistingCooldownEnd() : Unit = runBlocking {
        val fakeDs = RestartableFakePrefsDataStore()
        val store1 = SignalStabilityStore(fakeDs)
        val tracker1 = SignalStabilityTracker(store1, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

        val t0 = 1_700_000_000_000L
        val tfMs = Timeframe.M15.durationMillis
        val cfg = BotConfig(signalCooldownMinutes = 30, signalExpirationBars = 4)
        val cand = buildEvaluation("ETHUSDT", Timeframe.M15, HighAccuracyDecision.CONFIRMED_LONG, 3_000.0, t0, t0)

        val confirmed = tracker1.reconcile(cand, 3_000.0, TrendBias.STRONG_BULLISH, cfg, t0)
        // Trigger SL invalidation 2m later so only cooldown protects against rapid re-entry
        val invalidated = tracker1.reconcile(
            cand.copy(decision = HighAccuracyDecision.NO_TRADE, netTradePlan = null, candleConfirmationTimeMillis = t0 + tfMs),
            confirmed.netTradePlan!!.stopLoss - 5.0,
            TrendBias.STRONG_BULLISH,
            cfg,
            t0 + 2 * 60_000L
        )
        assertEquals(HighAccuracySignalState.INVALIDATED, invalidated.signalState)
        tracker1.flushPersistence()
        val writesBeforeRestart = fakeDs.writeCount

        // Restart 10 minutes after initial confirmation (cooldown = 30m still active!)
        val tracker2 = SignalStabilityTracker(SignalStabilityStore(fakeDs), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        val status = tracker2.ensureRestored(t0 + 10 * 60_000L)
        assertEquals(1, status.restoredCooldownCount)
        assertTrue(tracker2.isCooldownActive("ETHUSDT", Timeframe.M15, cfg, t0 + 10 * 60_000L))

        val reEntryTooSoon = buildEvaluation(
            "ETHUSDT",
            Timeframe.M15,
            HighAccuracyDecision.CONFIRMED_LONG,
            3_020.0,
            t0 + 2 * tfMs,
            t0 + 10 * 60_000L
        )
        val blocked = tracker2.reconcile(reEntryTooSoon, 3_020.0, TrendBias.STRONG_BULLISH, cfg, t0 + 10 * 60_000L)
        assertEquals(HighAccuracyDecision.NO_TRADE, blocked.decision)
        assertTrue(blocked.rejectionReasons.any { it.contains("cooldown", ignoreCase = true) })

        // After 31 minutes, cooldown expires -> cooldown-ended transition persists and a valid new candle confirms
        val noTradeAfterCooldown = reEntryTooSoon.copy(decision = HighAccuracyDecision.NO_TRADE, netTradePlan = null)
        tracker2.reconcile(noTradeAfterCooldown, 3_020.0, TrendBias.STRONG_BULLISH, cfg, t0 + 31 * 60_000L)
        tracker2.flushPersistence()
        assertTrue("Cooldown expiry should persist state once", fakeDs.writeCount > writesBeforeRestart)
        assertFalse(tracker2.isCooldownActive("ETHUSDT", Timeframe.M15, cfg, t0 + 31 * 60_000L))

        val validAfterCooldown = buildEvaluation(
            "ETHUSDT",
            Timeframe.M15,
            HighAccuracyDecision.CONFIRMED_LONG,
            3_050.0,
            t0 + 3 * tfMs,
            t0 + 32 * 60_000L
        )
        val confirmedNew = tracker2.reconcile(validAfterCooldown, 3_050.0, TrendBias.STRONG_BULLISH, cfg, t0 + 32 * 60_000L)
        assertEquals(HighAccuracySignalState.CONFIRMED, confirmedNew.signalState)
    }

    @Test
    fun test03_restoringInvalidatedAndExpiredStatusesWithReasonAndTimestamp() : Unit = runBlocking {
        val fakeDs = RestartableFakePrefsDataStore()
        val tracker1 = SignalStabilityTracker(SignalStabilityStore(fakeDs), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

        val t0 = 1_700_000_000_000L
        val tfMs = Timeframe.M15.durationMillis
        val cfg = BotConfig(signalCooldownMinutes = 30, signalExpirationBars = 4)

        val btc = buildEvaluation("BTCUSDT", Timeframe.M15, HighAccuracyDecision.CONFIRMED_LONG, 60_000.0, t0, t0)
        val sol = buildEvaluation("SOLUSDT", Timeframe.M15, HighAccuracyDecision.CONFIRMED_SHORT, 150.0, t0, t0)
        tracker1.reconcile(btc, 60_000.0, TrendBias.STRONG_BULLISH, cfg, t0)
        tracker1.reconcile(sol, 150.0, TrendBias.STRONG_BEARISH, cfg, t0)

        // Invalidate BTC via HTF trend flip, expire SOL via time
        val invTime = t0 + 5 * 60_000L
        tracker1.reconcile(
            btc.copy(decision = HighAccuracyDecision.NO_TRADE, netTradePlan = null, candleConfirmationTimeMillis = t0 + tfMs),
            60_100.0,
            TrendBias.BEARISH,
            cfg,
            invTime
        )
        val expTime = sol.expiresAtMillis + 5_000L
        tracker1.reconcile(
            sol.copy(decision = HighAccuracyDecision.NO_TRADE, netTradePlan = null, candleConfirmationTimeMillis = t0 + 5 * tfMs),
            149.0,
            TrendBias.STRONG_BEARISH,
            cfg,
            expTime
        )
        tracker1.flushPersistence()

        // Restart tracker and verify both terminal states + invalidation reason/timestamp + history restored
        val tracker2 = SignalStabilityTracker(SignalStabilityStore(fakeDs), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        val restoreStatus = tracker2.ensureRestored(expTime + 1_000L)
        assertEquals(0, restoreStatus.activeConfirmedCount)
        assertEquals(2, restoreStatus.terminalHistoryCount)

        val btcRec = tracker2.getRecord("BTCUSDT", Timeframe.M15)!!
        assertEquals(HighAccuracySignalState.INVALIDATED, btcRec.evaluation.signalState)
        assertEquals("Main Trend reversed", btcRec.invalidationReason)
        assertEquals(invTime, btcRec.invalidatedAtMillis)

        val solRec = tracker2.getRecord("SOLUSDT", Timeframe.M15)!!
        assertEquals(HighAccuracySignalState.EXPIRED, solRec.evaluation.signalState)

        val history = tracker2.getConfirmedHistory()
        assertEquals(2, history.size)
        assertTrue(history.any { it.symbol == "BTCUSDT" && it.signalState == HighAccuracySignalState.INVALIDATED })
        assertTrue(history.any { it.symbol == "SOLUSDT" && it.signalState == HighAccuracySignalState.EXPIRED })
    }

    @Test
    fun test04_preventingDuplicateSignalsAndDuplicateNotificationsAfterRestart() : Unit = runBlocking {
        val fakeDs = RestartableFakePrefsDataStore()
        val store1 = SignalStabilityStore(fakeDs)
        val tracker1 = SignalStabilityTracker(store1, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

        val t0 = 1_700_000_000_000L
        val cfg = BotConfig(
            analysisMode = AnalysisMode.HIGH_ACCURACY,
            signalCooldownMinutes = 1, // Even with short cooldown, same candle dedupeId prevents re-trigger
            signalExpirationBars = 4,
            watchlist = listOf("BTCUSDT")
        )
        val alertPrefs = AlertPreferences(notificationsEnabled = true, autoWatchlistAlerts = true, cooldownMinutes = 15)
        val cand = buildEvaluation("BTCUSDT", Timeframe.H1, HighAccuracyDecision.CONFIRMED_LONG, 65_000.0, t0, t0)

        val confirmed = tracker1.reconcile(cand, 65_000.0, TrendBias.STRONG_BULLISH, cfg, t0)
        assertEquals(HighAccuracySignalState.CONFIRMED, confirmed.signalState)
        tracker1.flushPersistence()

        // First notification fires once before restart
        val analysisBeforeRestart = com.example.model.ChartAnalysis(
            symbol = "BTCUSDT",
            timeframe = Timeframe.H1,
            ticker = TickerSnapshot("BTCUSDT", 65_000.0, 2.0, 66_000.0, 63_000.0, 1e5, 6e9, 65_000.0, 0.0001, null, null, MarketFeedSource.BINANCE_FUTURES),
            candles = buildSteadyCandles(60, Timeframe.H1, t0, 62_000.0, 50.0),
            indicators = com.example.model.IndicatorSeries(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()),
            direction = com.example.model.SignalDirection.STRONG_LONG,
            confluenceScore = 88,
            confidencePct = 88,
            latestRsi = 58.0,
            latestMacdHist = 10.0,
            latestAtr = 500.0,
            volumeRatio = 1.5,
            bbWidthPct = 3.0,
            marketRegime = "Trending",
            supportLevels = emptyList(),
            resistanceLevels = emptyList(),
            tradePlan = null,
            factors = emptyList(),
            analyzedAtMillis = t0,
            highAccuracy = confirmed
        )
        val (firstAlerts, persistedAlertCooldowns) = SignalAlertEngine.evaluateAnalyses(
            analyses = listOf(analysisBeforeRestart),
            rules = emptyList(),
            alertPrefs = alertPrefs,
            botConfig = cfg,
            lastFiredMap = emptyMap(),
            nowMillis = t0
        )
        assertEquals(1, firstAlerts.size)

        // Simulate app restart 20 minutes later (alert cooldown 15m ALREADY elapsed, 1H signal still active!)
        val restartAt = t0 + 20 * 60_000L
        val tracker2 = SignalStabilityTracker(SignalStabilityStore(fakeDs), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        tracker2.ensureRestored(restartAt)

        val sameCandleAfterRestart = tracker2.reconcile(cand, 65_200.0, TrendBias.STRONG_BULLISH, cfg, restartAt)
        assertEquals(HighAccuracySignalState.CONFIRMED, sameCandleAfterRestart.signalState)
        assertEquals(confirmed.signalId, sameCandleAfterRestart.signalId)

        // Must NOT fire duplicate notification on restart even after 15m alert cooldown passed!
        val (duplicateAlerts, _) = SignalAlertEngine.evaluateAnalyses(
            analyses = listOf(analysisBeforeRestart.copy(highAccuracy = sameCandleAfterRestart)),
            rules = emptyList(),
            alertPrefs = alertPrefs,
            botConfig = cfg,
            lastFiredMap = persistedAlertCooldowns,
            nowMillis = restartAt
        )
        assertTrue("Restored signal on same candle must not trigger duplicate notification", duplicateAlerts.isEmpty())

        // Also if signal invalidated and cooldown (1m) elapsed, exact same candle t0 must STILL be deduped after restart
        tracker2.reconcile(
            cand.copy(decision = HighAccuracyDecision.NO_TRADE, netTradePlan = null, candleConfirmationTimeMillis = t0 + 60_000L),
            confirmed.netTradePlan!!.stopLoss - 10.0,
            TrendBias.STRONG_BULLISH,
            cfg,
            restartAt + 1_000L
        )
        tracker2.flushPersistence()

        val tracker3 = SignalStabilityTracker(SignalStabilityStore(fakeDs), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        tracker3.ensureRestored(restartAt + 5 * 60_000L)
        val reConfirmSameCandle = tracker3.reconcile(cand, 65_200.0, TrendBias.STRONG_BULLISH, cfg, restartAt + 5 * 60_000L)
        assertEquals(HighAccuracyDecision.NO_TRADE, reConfirmSameCandle.decision)
        assertTrue(reConfirmSameCandle.rejectionReasons.any { it.contains("Duplicate signal suppressed", ignoreCase = true) })
    }

    @Test
    fun test05_correctExpirationHandlingAcrossRestartPreventsStaleSignalActivation() : Unit = runBlocking {
        val fakeDs = RestartableFakePrefsDataStore()
        val tracker1 = SignalStabilityTracker(SignalStabilityStore(fakeDs), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

        val t0 = 1_700_000_000_000L
        val cfg = BotConfig(signalCooldownMinutes = 30, signalExpirationBars = 2) // expires at t0 + 30m
        val cand = buildEvaluation("AVAXUSDT", Timeframe.M15, HighAccuracyDecision.CONFIRMED_LONG, 35.0, t0, t0, expirationBars = 2)
        val confirmed = tracker1.reconcile(cand, 35.0, TrendBias.STRONG_BULLISH, cfg, t0)
        assertEquals(HighAccuracySignalState.CONFIRMED, confirmed.signalState)
        tracker1.flushPersistence()

        // Restart well AFTER expiration timestamp (e.g., 2 hours later)
        val afterExpiry = confirmed.expiresAtMillis + 3_600_000L
        val tracker2 = SignalStabilityTracker(SignalStabilityStore(fakeDs), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        val restoreStatus = tracker2.ensureRestored(afterExpiry)

        assertEquals(0, restoreStatus.activeConfirmedCount)
        assertEquals(1, restoreStatus.expiredOnRestoreCount)
        assertTrue(restoreStatus.needsPersistenceCleanup)
        tracker2.flushPersistence()

        // Old expired signal must remain EXPIRED and never display as CONFIRMED again
        val rec = tracker2.getRecord("AVAXUSDT", Timeframe.M15)!!
        assertEquals(HighAccuracySignalState.EXPIRED, rec.evaluation.signalState)

        val staleCheck = tracker2.reconcile(
            cand.copy(decision = HighAccuracyDecision.NO_TRADE, netTradePlan = null),
            35.2,
            TrendBias.STRONG_BULLISH,
            cfg,
            afterExpiry + 1_000L
        )
        assertEquals(HighAccuracySignalState.EXPIRED, staleCheck.signalState)
        assertEquals(HighAccuracyDecision.NO_TRADE, staleCheck.decision)
    }

    @Test
    fun test06_corruptedMissingLegacyMigratedAndInvalidRecordsHandledSafelyWithoutCrashing() : Unit = runBlocking {
        // 6a. Missing / empty storage
        val emptyDs = RestartableFakePrefsDataStore()
        val emptyLoad = SignalStabilityStore(emptyDs).loadSnapshot()
        assertEquals(SignalStabilityLoadStatus.EMPTY, emptyLoad.status)
        assertTrue(emptyLoad.snapshot.records.isEmpty())

        // 6b. Malformed / corrupted JSON
        val corruptDs = RestartableFakePrefsDataStore()
        corruptDs.overwriteRaw { prefs ->
            prefs[intPreferencesKey("signal_stability_schema_version")] = 1
            prefs[stringPreferencesKey("signal_stability_snapshot_json")] = "{corrupted_json: [123"
        }
        val corruptTracker = SignalStabilityTracker(SignalStabilityStore(corruptDs))
        val corruptStatus = corruptTracker.ensureRestored(1_700_000_000_000L)
        assertEquals(SignalStabilityLoadStatus.RECOVERED_FROM_CORRUPTION, corruptStatus.loadStatus)
        assertEquals(0, corruptStatus.activeConfirmedCount)

        // 6c. Schema v0 legacy JSON array migration preserves valid records
        val t0 = 1_700_000_000_000L
        val validRec = PersistedSignalRecord(
            signalId = "SIG_LEGACY_1",
            dedupeId = "BTCUSDT_15m_CONFIRMED_LONG_$t0",
            symbol = "btcusdt",
            timeframeCode = "15m",
            directionName = HighAccuracyDecision.CONFIRMED_LONG.name,
            signalStateName = HighAccuracySignalState.CONFIRMED.name,
            createdAtMillis = t0,
            candleConfirmationTimeMillis = t0,
            expiresAtMillis = t0 + 3_600_000L,
            lastEvaluatedAtMillis = t0,
            entryPrice = 60_000.0,
            stopLoss = 59_000.0,
            takeProfit1 = 61_500.0,
            takeProfit2 = 62_500.0,
            takeProfit3 = 63_500.0,
            confluenceScore = 86,
            scoreThreshold = 80,
            signalQualityName = SignalQuality.HIGH.name,
            positionSizeUnits = 0.5,
            notionalUsd = 30_000.0,
            requiredMarginUsd = 3_000.0,
            estLiquidationPrice = 54_000.0,
            estLiquidationDistancePct = 10.0,
            grossRiskRewardTp1 = 1.5,
            grossRiskRewardTp2 = 2.5,
            netRiskRewardTp1 = 1.4,
            netRiskRewardTp2 = 2.3,
            roundTripFeeAndSlippagePct = 0.16,
            estimatedFundingCostPct = 0.01,
            netRiskDollar = 450.0
        )
        // Corrupt sibling: bad SL geometry (SL > Entry for LONG) & unknown timeframe
        val badGeometryRec = validRec.copy(signalId = "SIG_BAD_1", symbol = "ETHUSDT", stopLoss = 65_000.0)
        val badTfRec = validRec.copy(signalId = "SIG_BAD_2", symbol = "SOLUSDT", timeframeCode = "99m")

        val migratedSnapshot = PersistedSignalStabilitySnapshot(
            schemaVersion = 0,
            revision = 3L,
            records = mapOf(
                "BTCUSDT_15m" to validRec,
                "ETHUSDT_15m" to badGeometryRec,
                "SOLUSDT_99m" to badTfRec
            ),
            cooldowns = mapOf(
                "BAD_CD" to PersistedSignalCooldown("BAD_CD", "", "15m", "", 0L, 0L, true)
            )
        )
        val legacyDs = RestartableFakePrefsDataStore()
        legacyDs.overwriteRaw { prefs ->
            prefs[stringPreferencesKey("signal_stability_snapshot_json")] =
                SignalStabilityStore.serializeSnapshot(migratedSnapshot)
        }
        val migratedTracker = SignalStabilityTracker(
            SignalStabilityStore(legacyDs),
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )
        val migratedStatus = migratedTracker.ensureRestored(t0 + 60_000L)
        migratedTracker.flushPersistence()

        assertEquals(SignalStabilityLoadStatus.MIGRATED, migratedStatus.loadStatus)
        assertEquals(1, migratedStatus.activeConfirmedCount)
        assertEquals(3, migratedStatus.droppedInvalidRecords)
        assertNotNull(migratedTracker.getRecord("BTCUSDT", Timeframe.M15))
        assertNull(migratedTracker.getRecord("ETHUSDT", Timeframe.M15))

        // 6d. Real disk DataStore file CorruptionException recovery
        val pbFile = File(tempFolder.newFolder("ds_corrupt"), "corrupt_stability.preferences_pb")
        pbFile.writeText("NOT_A_VALID_PROTOBUF_FILE_$$$###")
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val realCorruptDs = PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            scope = dsScope,
            produceFile = { pbFile }
        )
        try {
            val res = SignalStabilityStore(realCorruptDs).loadSnapshot()
            assertEquals(SignalStabilityLoadStatus.EMPTY, res.status)
            assertTrue(res.snapshot.records.isEmpty())
        } finally {
            dsScope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test
    fun test07_concurrentStateUpdatesDoNotLoseUpdatesOrCorruptSnapshot() : Unit = runBlocking {
        val fakeDs = RestartableFakePrefsDataStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = SignalStabilityStore(fakeDs)
        val tracker = SignalStabilityTracker(store, scope)
        val t0 = 1_700_000_000_000L
        val cfg = BotConfig(signalCooldownMinutes = 30, signalExpirationBars = 4)

        val symbols = listOf(
            "BTCUSDT", "ETHUSDT", "SOLUSDT", "BNBUSDT",
            "XRPUSDT", "DOGEUSDT", "AVAXUSDT", "LINKUSDT",
            "ADAUSDT", "SUIUSDT", "ARBUSDT", "OPUSDT"
        )

        symbols.mapIndexed { idx, sym ->
            async(Dispatchers.Default) {
                val cand = buildEvaluation(
                    symbol = sym,
                    timeframe = if (idx % 2 == 0) Timeframe.M15 else Timeframe.H1,
                    decision = if (idx % 3 == 0) HighAccuracyDecision.CONFIRMED_SHORT else HighAccuracyDecision.CONFIRMED_LONG,
                    entryPrice = 100.0 + idx * 10.0,
                    candleCloseMillis = t0,
                    evaluatedAtMillis = t0 + idx * 100L
                )
                tracker.reconcile(
                    candidate = cand,
                    latestPrice = cand.netTradePlan!!.entryPrice,
                    h4Trend = if (cand.decision == HighAccuracyDecision.CONFIRMED_SHORT) TrendBias.STRONG_BEARISH else TrendBias.STRONG_BULLISH,
                    config = cfg,
                    nowMillis = t0 + idx * 100L
                )
            }
        }.awaitAll()

        tracker.flushPersistence()

        // Restart on same DataStore and verify all 12 concurrent signals survived atomically
        val tracker2 = SignalStabilityTracker(SignalStabilityStore(fakeDs))
        val restoreStatus = tracker2.ensureRestored(t0 + 10_000L)
        assertEquals(symbols.size, restoreStatus.activeConfirmedCount)
        symbols.forEachIndexed { idx, sym ->
            val tf = if (idx % 2 == 0) Timeframe.M15 else Timeframe.H1
            val rec = tracker2.getRecord(sym, tf)
            assertNotNull("Expected record for $sym ${tf.code}", rec)
            assertEquals(HighAccuracySignalState.CONFIRMED, rec!!.evaluation.signalState)
        }
        scope.coroutineContext[Job]?.cancelAndJoin()
    }

    @Test
    fun test08_multipleSymbolsAndTimeframesRestoredWithStrictIsolation() : Unit = runBlocking {
        val fakeDs = RestartableFakePrefsDataStore()
        val tracker1 = SignalStabilityTracker(SignalStabilityStore(fakeDs), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

        val t0 = 1_700_000_000_000L
        val cfg = BotConfig(signalCooldownMinutes = 30, signalExpirationBars = 4)

        val btcM15 = buildEvaluation("BTCUSDT", Timeframe.M15, HighAccuracyDecision.CONFIRMED_LONG, 60_000.0, t0, t0)
        val btcH1 = buildEvaluation("BTCUSDT", Timeframe.H1, HighAccuracyDecision.CONFIRMED_SHORT, 60_100.0, t0, t0)
        val ethM5 = buildEvaluation("ETHUSDT", Timeframe.M5, HighAccuracyDecision.CONFIRMED_LONG, 3_000.0, t0, t0)

        tracker1.reconcile(btcM15, 60_000.0, TrendBias.STRONG_BULLISH, cfg, t0)
        tracker1.reconcile(btcH1, 60_100.0, TrendBias.STRONG_BEARISH, cfg, t0)
        tracker1.reconcile(ethM5, 3_000.0, TrendBias.STRONG_BULLISH, cfg, t0)

        // Expire only ETHUSDT 5m after 20m (5m * 4 bars = 20m), while BTC 15m (60m) and BTC 1h (240m) remain CONFIRMED!
        tracker1.flushPersistence()

        val restartAt = t0 + 25 * 60_000L
        val tracker2 = SignalStabilityTracker(SignalStabilityStore(fakeDs), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        val status = tracker2.ensureRestored(restartAt)

        assertEquals(2, status.activeConfirmedCount)
        assertEquals(1, status.expiredOnRestoreCount)

        assertEquals(HighAccuracySignalState.CONFIRMED, tracker2.getRecord("BTCUSDT", Timeframe.M15)!!.evaluation.signalState)
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, tracker2.getRecord("BTCUSDT", Timeframe.M15)!!.evaluation.decision)

        assertEquals(HighAccuracySignalState.CONFIRMED, tracker2.getRecord("BTCUSDT", Timeframe.H1)!!.evaluation.signalState)
        assertEquals(HighAccuracyDecision.CONFIRMED_SHORT, tracker2.getRecord("BTCUSDT", Timeframe.H1)!!.evaluation.decision)

        assertEquals(HighAccuracySignalState.EXPIRED, tracker2.getRecord("ETHUSDT", Timeframe.M5)!!.evaluation.signalState)
    }

    @Test
    fun test09_activeTrackedTradesAndBotPreferencesRemainIndependentOfSignalPersistence() : Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsStore = BotPreferencesStore(context)
        val profitStore = ProfitGuidanceStore(context)
        val signalStore = SignalStabilityStore(context)
        val coordinator = TradeGuidanceCoordinator()
        profitStore.saveSnapshot(com.example.model.ProfitGuidancePersistedSnapshot())

        // Save user BotConfig & an active Manual Position in their DataStores
        prefsStore.updateConfig { it.copy(selectedSymbol = "SOLUSDT", leverage = 12, highAccuracyScoreThreshold = 82) }
        val t0 = 1_700_000_000_000L
        val eval = buildEvaluation("SOLUSDT", Timeframe.M15, HighAccuracyDecision.CONFIRMED_LONG, 150.0, t0, t0)
        val created = coordinator.openManualPosition(
            context = context,
            store = profitStore,
            repository = null,
            config = BotConfig(leverage = 12),
            draft = ManualPositionDraft(
                symbol = "SOLUSDT",
                side = ProfitPositionSide.LONG,
                entryPrice = 150.0,
                quantity = 5.0,
                leverage = 12.0,
                stopLoss = 144.0,
                takeProfit = 165.0,
                originKind = PositionOriginKind.FUTUREPLUS_SIGNAL,
                matchedSignalId = "sig-sol-1"
            ),
            nowMillis = t0
        ).getOrThrow()

        // Save & then invalidate & clear signal stability state in SignalStabilityStore
        val tracker = SignalStabilityTracker(signalStore, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        tracker.reconcile(eval, 150.0, TrendBias.STRONG_BULLISH, BotConfig(), t0)
        tracker.reconcile(
            eval.copy(decision = HighAccuracyDecision.NO_TRADE, netTradePlan = null, candleConfirmationTimeMillis = t0 + Timeframe.M15.durationMillis),
            eval.netTradePlan!!.stopLoss - 2.0,
            TrendBias.STRONG_BULLISH,
            BotConfig(),
            t0 + 60_000L
        )
        tracker.flushPersistence()
        signalStore.clear()

        // Unified active position & BotConfig must be completely untouched and still active!
        val persistedPositions = profitStore.getSnapshot().activePositions
        val persistedConfig = prefsStore.configFlow.first()
        assertEquals(1, persistedPositions.size)
        assertEquals(created.lifecycleId, persistedPositions.first().lifecycleId)
        assertFalse(persistedPositions.first().lifecycleState.isTerminal)
        assertEquals("SOLUSDT", persistedConfig.selectedSymbol)
        assertEquals(12, persistedConfig.leverage)
        assertEquals(82, persistedConfig.highAccuracyScoreThreshold)
    }

    @Test
    fun test10_existingSignalBehaviorRemainsIdenticalWithPersistenceEnabled() : Unit = runBlocking {
        val now = 1_700_000_000_000L
        val d1Bull = buildSteadyCandles(90, Timeframe.D1, now, 40_000.0, 280.0)
        val h4Bull = buildSteadyCandles(90, Timeframe.H4, now, 45_000.0, 160.0)
        val h1Bull = buildSteadyCandles(90, Timeframe.H1, now, 52_000.0, 95.0)
        val m15Entry = buildBreakoutEntrySeries(now)
        val breakoutClose = m15Entry.last().close
        val cfg = BotConfig(highAccuracyScoreThreshold = 75, signalCooldownMinutes = 30, signalExpirationBars = 4)

        val candidate = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1Bull,
                Timeframe.H4 to h4Bull,
                Timeframe.H1 to h1Bull,
                Timeframe.M15 to m15Entry
            ),
            ticker = TickerSnapshot("BTCUSDT", breakoutClose, 3.0, breakoutClose * 1.01, breakoutClose * 0.96, 1e5, 5e9, breakoutClose, 0.0001, null, 1e4, MarketFeedSource.BINANCE_FUTURES),
            config = cfg,
            nowMillis = now
        )
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, candidate.decision)

        val inMemoryTracker = SignalStabilityTracker()
        val persistentTracker = SignalStabilityTracker(
            SignalStabilityStore(RestartableFakePrefsDataStore()),
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )

        val tfMs = Timeframe.M15.durationMillis
        val noTradeSameBar = candidate.copy(decision = HighAccuracyDecision.NO_TRADE, netTradePlan = null)
        val oppositeCand = candidate.copy(
            decision = HighAccuracyDecision.CONFIRMED_SHORT,
            candleConfirmationTimeMillis = candidate.candleConfirmationTimeMillis + tfMs
        )
        val slBreachCand = noTradeSameBar.copy(candleConfirmationTimeMillis = candidate.candleConfirmationTimeMillis + tfMs)

        val r1a = inMemoryTracker.reconcile(candidate, breakoutClose, TrendBias.STRONG_BULLISH, cfg, now)
        val r1b = persistentTracker.reconcile(candidate, breakoutClose, TrendBias.STRONG_BULLISH, cfg, now)
        assertEquals(r1a.decision, r1b.decision)
        assertEquals(r1a.signalState, r1b.signalState)
        assertEquals(r1a.confluenceScore, r1b.confluenceScore)
        assertEquals(r1a.netTradePlan, r1b.netTradePlan)

        val r2a = inMemoryTracker.reconcile(noTradeSameBar, breakoutClose, TrendBias.STRONG_BULLISH, cfg, now + 5_000L)
        val r2b = persistentTracker.reconcile(noTradeSameBar, breakoutClose, TrendBias.STRONG_BULLISH, cfg, now + 5_000L)
        assertEquals(r2a.decision, r2b.decision)
        assertEquals(r2a.signalState, r2b.signalState)

        val r3a = inMemoryTracker.reconcile(oppositeCand, breakoutClose, TrendBias.STRONG_BULLISH, cfg, now + 60_000L)
        val r3b = persistentTracker.reconcile(oppositeCand, breakoutClose, TrendBias.STRONG_BULLISH, cfg, now + 60_000L)
        assertEquals(r3a.decision, r3b.decision)
        assertEquals(r3a.signalState, r3b.signalState)

        val slPrice = r1a.netTradePlan!!.stopLoss - 1.0
        val r4a = inMemoryTracker.reconcile(slBreachCand, slPrice, TrendBias.STRONG_BULLISH, cfg, now + 120_000L)
        val r4b = persistentTracker.reconcile(slBreachCand, slPrice, TrendBias.STRONG_BULLISH, cfg, now + 120_000L)
        assertEquals(r4a.decision, r4b.decision)
        assertEquals(r4a.signalState, r4b.signalState)
    }
}
