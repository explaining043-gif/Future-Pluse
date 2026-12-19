package com.example.profitmanagement

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.BotPreferencesStore
import com.example.data.ProfitGuidanceStore
import com.example.model.ExchangePositionSnapshot
import com.example.model.GuidanceHistoryItem
import com.example.model.IntelligentExitDecision
import com.example.model.MonitoredPositionState
import com.example.model.PositionOriginKind
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitLifecycleState
import com.example.model.ProfitPositionSide
import com.example.model.TradeNotificationPreferences
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first
import java.util.Locale

internal val Context.legacyTrackedTradesDataStore: DataStore<Preferences> by preferencesDataStore(name = "futures_tracked_trades")

data class LegacyOriginalSignalDto(
    val signalId: String = "",
    val symbol: String = "",
    val direction: String = "LONG",
    val signalEntryPrice: Double = 0.0,
    val stopLoss: Double = 0.0,
    val tp1: Double = 0.0,
    val tp2: Double = 0.0,
    val tp3: Double = 0.0,
    val suggestedLeverage: Int = 10,
    val suggestedQuantity: Double = 0.0,
    val confidencePct: Int = 0,
    val confluenceScore: Int = 0,
    val timeframeCode: String = "15m",
    val signalGeneratedAtMillis: Long = 0L,
    val sourceModeLabel: String = ""
)

data class LegacyPartialExitDto(
    val id: String = "",
    val milestone: String = "",
    val exitedQty: Double = 0.0,
    val exitPrice: Double = 0.0,
    val realizedNetPnlUsd: Double = 0.0,
    val confirmedAtMillis: Long = 0L,
    val note: String = ""
)

data class LegacyTradeEventDto(
    val id: String = "",
    val eventType: String = "",
    val title: String = "",
    val detail: String = "",
    val price: Double? = null,
    val timestampMillis: Long = 0L
)

data class LegacyTrackedTradeDto(
    val tradeId: String = "",
    val originalSignal: LegacyOriginalSignalDto = LegacyOriginalSignalDto(),
    val entryMethod: String = "METHOD_B_ACTUAL_ENTRY",
    val actualEntryPrice: Double = 0.0,
    val initialQuantity: Double = 0.0,
    val remainingQuantity: Double = 0.0,
    val leverage: Int = 10,
    val stopLoss: Double = 0.0,
    val tp1: Double = 0.0,
    val tp2: Double = 0.0,
    val tp3: Double = 0.0,
    val takerFeeRatePct: Double = 0.05,
    val slippagePct: Double = 0.03,
    val estimatedFundingCostPct: Double = 0.01,
    val lifecycleState: String = "ACTIVE",
    val isPaused: Boolean = false,
    val createdAtMillis: Long = 0L,
    val confirmedAtMillis: Long? = null,
    val closedAtMillis: Long? = null,
    val confirmedRealizedPnlUsd: Double = 0.0,
    val lastMarkPrice: Double? = null,
    val lastTradedPrice: Double? = null,
    val lastMarketUpdateMillis: Long? = null,
    val tp1Hit: Boolean = false,
    val tp2Hit: Boolean = false,
    val tp3Hit: Boolean = false,
    val stopLossHit: Boolean = false,
    val partialExits: List<LegacyPartialExitDto> = emptyList(),
    val eventHistory: List<LegacyTradeEventDto> = emptyList()
)

/**
 * Idempotently migrates active and historical records from the deleted legacy Trading Tracker
 * (`futures_tracked_trades` DataStore & backup JSON `trackedTrades`) into the single unified
 * AI Position Tracking store (`ProfitGuidanceStore`).
 */
object LegacyTradeMigration {

    private val KEY_TRADES_JSON = stringPreferencesKey("tracked_trades_json")
    private val KEY_TRADE_NOTIF_PREFS_JSON = stringPreferencesKey("trade_notif_prefs_json")

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val legacyListType = Types.newParameterizedType(List::class.java, LegacyTrackedTradeDto::class.java)
    private val legacyListAdapter = moshi.adapter<List<LegacyTrackedTradeDto>>(legacyListType)
    private val notifPrefsAdapter = moshi.adapter(TradeNotificationPreferences::class.java)

    fun deserializeLegacyTrades(rawJson: String?): List<LegacyTrackedTradeDto> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching { legacyListAdapter.fromJson(rawJson) }.getOrNull().orEmpty()
    }

    suspend fun migrateIfNeeded(
        context: Context,
        profitStore: ProfitGuidanceStore,
        prefsStore: BotPreferencesStore,
        nowMillis: Long = System.currentTimeMillis()
    ): ProfitGuidancePersistedSnapshot {
        val current = profitStore.getSnapshot()
        if (current.legacyMigrationCompleted) return current

        val legacyPrefs = runCatching {
            context.legacyTrackedTradesDataStore.data.first()
        }.getOrNull()

        val rawNotifPrefs = legacyPrefs?.get(KEY_TRADE_NOTIF_PREFS_JSON)
        if (!rawNotifPrefs.isNullOrBlank()) {
            runCatching { notifPrefsAdapter.fromJson(rawNotifPrefs) }.getOrNull()?.let { parsedPrefs ->
                prefsStore.restoreTradeNotificationPreferences(parsedPrefs)
            }
        }

        val rawTrades = legacyPrefs?.get(KEY_TRADES_JSON)
        val legacyTrades = deserializeLegacyTrades(rawTrades)
        val migrated = mapLegacyTradesIntoSnapshot(
            snapshot = current,
            legacyTrades = legacyTrades,
            nowMillis = nowMillis
        ).copy(legacyMigrationCompleted = true)

        profitStore.saveSnapshot(migrated)

        if (!rawTrades.isNullOrBlank() || !rawNotifPrefs.isNullOrBlank()) {
            runCatching {
                context.legacyTrackedTradesDataStore.edit { prefs ->
                    prefs.remove(KEY_TRADES_JSON)
                    prefs.remove(KEY_TRADE_NOTIF_PREFS_JSON)
                }
            }
        }
        return migrated
    }

    fun mapLegacyTradesIntoSnapshot(
        snapshot: ProfitGuidancePersistedSnapshot,
        legacyTrades: List<LegacyTrackedTradeDto>,
        nowMillis: Long = System.currentTimeMillis()
    ): ProfitGuidancePersistedSnapshot {
        if (legacyTrades.isEmpty()) return snapshot

        val existingIds = (snapshot.activePositions + snapshot.closedPositions)
            .flatMap { listOf(it.lifecycleId, it.positionKey) }
            .toHashSet()

        val addedActive = mutableListOf<MonitoredPositionState>()
        val addedClosed = mutableListOf<MonitoredPositionState>()

        for (dto in legacyTrades) {
            val cleanTradeId = dto.tradeId.trim()
            val symbol = dto.originalSignal.symbol.trim().uppercase(Locale.US)
            if (cleanTradeId.isBlank() || symbol.isBlank()) continue
            if (dto.actualEntryPrice <= 0.0 || !dto.actualEntryPrice.isFinite()) continue
            if (dto.initialQuantity <= 0.0 || !dto.initialQuantity.isFinite()) continue

            val lifecycleId = "legacy_$cleanTradeId"
            val positionKey = "MANUAL:$lifecycleId"
            if (lifecycleId in existingIds || positionKey in existingIds) continue

            val side = if (dto.originalSignal.direction.equals("SHORT", ignoreCase = true)) {
                ProfitPositionSide.SHORT
            } else {
                ProfitPositionSide.LONG
            }
            val isTerminalState = dto.lifecycleState in setOf(
                "TP3_HIT", "STOP_LOSS_HIT", "MANUALLY_CLOSED", "CANCELLED"
            ) || dto.closedAtMillis != null || dto.remainingQuantity <= 0.0

            val remainingQty = if (isTerminalState) 0.0 else dto.remainingQuantity.coerceIn(0.0, dto.initialQuantity)
            val closedQty = (dto.initialQuantity - remainingQty).coerceAtLeast(0.0)
            val refPrice = (dto.lastTradedPrice ?: dto.lastMarkPrice ?: dto.actualEntryPrice)
                .takeIf { it.isFinite() && it > 0.0 } ?: dto.actualEntryPrice
            val openedAt = dto.confirmedAtMillis ?: dto.createdAtMillis.takeIf { it > 0L } ?: nowMillis
            val sl = dto.stopLoss.takeIf { it.isFinite() && it > 0.0 }
            val baselineRisk = ProfitCalculationEngine.resolveInitialRiskPerUnit(
                side = side,
                entryPrice = dto.actualEntryPrice,
                exchangeStopLoss = sl,
                atr14 = null
            )
            val metrics = ProfitCalculationEngine.calculate(
                side = side,
                currentQuantity = remainingQty,
                initialQuantity = dto.initialQuantity,
                weightedEntryPrice = dto.actualEntryPrice,
                referencePrice = refPrice,
                leverage = dto.leverage.coerceIn(1, 125).toDouble(),
                initialRiskPerUnit = baselineRisk,
                accumulatedRealizedPnlUsd = dto.confirmedRealizedPnlUsd,
                openedAtMillis = openedAt,
                nowMillis = nowMillis,
                takerFeeRatePct = dto.takerFeeRatePct,
                slippagePct = dto.slippagePct,
                fundingRatePer8hPct = dto.estimatedFundingCostPct
            )
            val tp1Done = dto.tp1Hit || closedQty > 0.0 || dto.lifecycleState in setOf("TP1_HIT", "TP2_HIT", "PARTIALLY_CLOSED")
            val origin = if (dto.entryMethod == "METHOD_A_AUTO_FILLED") {
                PositionOriginKind.FUTUREPLUS_SIGNAL
            } else {
                PositionOriginKind.MANUAL_TRACKED
            }
            val mappedLifecycle = when {
                isTerminalState -> ProfitLifecycleState.POSITION_CLOSED
                dto.lifecycleState == "BREAK_EVEN" -> ProfitLifecycleState.BREAK_EVEN_EXECUTED
                dto.lifecycleState == "TRAILING" -> ProfitLifecycleState.PROFIT_PROTECTION
                tp1Done && remainingQty > 0.0 -> ProfitLifecycleState.RUNNER_ACTIVE
                else -> ProfitLifecycleState.ACTIVE_MONITORING
            }

            val historyItems = listOf(
                GuidanceHistoryItem(
                    id = "mig_$cleanTradeId",
                    timestampMillis = nowMillis,
                    lifecycleState = mappedLifecycle,
                    previousAction = null,
                    newAction = ProfitExitAction.HOLD,
                    triggerPrice = refPrice,
                    reason = "Migrated cleanly from previous position tracker (${dto.lifecycleState})."
                )
            ) + dto.eventHistory.take(15).map { ev ->
                GuidanceHistoryItem(
                    id = ev.id.ifBlank { "ev_${cleanTradeId}_${ev.timestampMillis}" },
                    timestampMillis = ev.timestampMillis.takeIf { it > 0L } ?: openedAt,
                    lifecycleState = mappedLifecycle,
                    previousAction = null,
                    newAction = ProfitExitAction.HOLD,
                    triggerPrice = ev.price ?: refPrice,
                    reason = "${ev.title}: ${ev.detail}".trim(':', ' ')
                )
            }

            val peakRoi = maxOf(0.0, metrics.netRoePct)
            val checkpoints = ProgressiveExitEngine.buildMilestoneCheckpoints(
                maxAchievedRoiPct = peakRoi,
                currentRoiPct = metrics.netRoePct,
                bookedCheckpointKeys = if (tp1Done) listOf("TP1_ADAPTIVE") else emptyList(),
                extendedTrendMode = peakRoi >= 300.0
            )

            val exchangeSnap = ExchangePositionSnapshot(
                positionKey = positionKey,
                exchangeEnvironmentCode = "MANUAL_LOCAL",
                symbol = symbol,
                side = side,
                positionIdx = 0,
                size = remainingQty,
                avgEntryPrice = dto.actualEntryPrice,
                markPrice = dto.lastMarkPrice?.takeIf { it > 0.0 } ?: refPrice,
                lastPrice = dto.lastTradedPrice?.takeIf { it > 0.0 } ?: refPrice,
                positionValueUsd = remainingQty * refPrice,
                unrealisedPnlUsd = metrics.grossUnrealizedPnlUsd,
                exchangeCurRealisedPnlUsd = dto.confirmedRealizedPnlUsd,
                exchangeCumRealisedPnlUsd = dto.confirmedRealizedPnlUsd,
                exchangeStopLoss = sl,
                exchangeTakeProfit = dto.tp1.takeIf { it > 0.0 },
                leverage = dto.leverage.coerceIn(1, 125).toDouble(),
                createdTimeMillis = openedAt,
                updatedTimeMillis = dto.lastMarketUpdateMillis ?: openedAt,
                fetchedAtMillis = nowMillis,
                originKind = origin,
                matchedSignalId = dto.originalSignal.signalId.takeIf { it.isNotBlank() }
            )

            val state = MonitoredPositionState(
                lifecycleId = lifecycleId,
                positionKey = positionKey,
                exchangeEnvironmentCode = "MANUAL_LOCAL",
                symbol = symbol,
                side = side,
                positionIdx = 0,
                originKind = origin,
                matchedSignalId = dto.originalSignal.signalId.takeIf { it.isNotBlank() },
                lifecycleState = mappedLifecycle,
                snapshot = exchangeSnap,
                initialQuantity = dto.initialQuantity,
                previousObservedQuantity = remainingQty,
                executedPartialQtyTotal = closedQty,
                accumulatedRealizedPnlUsd = dto.confirmedRealizedPnlUsd,
                peakFavorablePrice = refPrice,
                worstAdversePrice = refPrice,
                baselineInitialRiskPerUnit = baselineRisk,
                metrics = metrics,
                exitDecision = IntelligentExitDecision(
                    primaryAction = ProfitExitAction.HOLD,
                    confidencePct = if (isTerminalState) 0 else 70,
                    headline = if (isTerminalState) "Migrated Closed Position" else "Hold Position — Migrated",
                    explanation = if (isTerminalState) {
                        "Historical trade migrated from legacy tracker."
                    } else {
                        "Migrated to unified AI Position Tracking. Evaluating live Binance market data."
                    },
                    evidenceBullets = listOf("Entry ${dto.actualEntryPrice} • Qty ${dto.initialQuantity}"),
                    nextTriggerCondition = "Evaluates on next live market update.",
                    isReliableData = !isTerminalState
                ),
                lastSuggestedSl = sl,
                guidanceHistory = historyItems.take(50),
                openedAtMillis = openedAt,
                closedAtMillis = if (isTerminalState) (dto.closedAtMillis ?: nowMillis) else null,
                exchangeUpdatedTimeMillis = dto.lastMarketUpdateMillis ?: openedAt,
                lastAnalysisTimestampMillis = nowMillis,
                isExchangeConnected = true,
                tp1Completed = tp1Done,
                tp1CompletedAtMillis = if (tp1Done) openedAt else null,
                tp1ExecutedQty = if (tp1Done) closedQty else 0.0,
                highestObservedRoiPct = peakRoi,
                initialStopLoss = sl,
                peakUnrealizedPnlUsd = maxOf(0.0, metrics.estimatedNetUnrealizedPnlUsd),
                peakPrice = refPrice,
                peakTimestampMillis = dto.lastMarketUpdateMillis ?: openedAt,
                milestoneCheckpoints = checkpoints,
                bookedCheckpointKeys = if (tp1Done) listOf("TP1_ADAPTIVE") else emptyList(),
                extendedTrendMode = peakRoi >= 300.0,
                isManualPosition = true,
                isPaused = dto.isPaused,
                timeframeCode = dto.originalSignal.timeframeCode.takeIf { it.isNotBlank() }
            )

            existingIds += lifecycleId
            existingIds += positionKey
            if (isTerminalState) addedClosed += state else addedActive += state
        }

        return snapshot.copy(
            activePositions = snapshot.activePositions + addedActive,
            closedPositions = (addedClosed + snapshot.closedPositions).distinctBy { it.lifecycleId }.take(40)
        )
    }
}
