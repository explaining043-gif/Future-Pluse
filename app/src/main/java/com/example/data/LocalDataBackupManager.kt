package com.example.data

import android.content.Context
import android.net.Uri
import com.example.BuildConfig
import com.example.model.AlertPreferences
import com.example.model.BotConfig
import com.example.model.PersistedReversalSnapshot
import com.example.model.PersistedSignalStabilitySnapshot
import com.example.model.SignalAlertRule
import com.example.model.TrackedTradeRecord
import com.example.model.TradeNotificationPreferences
import com.example.model.TriggeredAlertEvent
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Exports and restores all local user data that is NOT synchronized to Supabase:
 * - Tracked trades, trade history, TP/SL milestones, partial exits, and management states
 * - Trade notification preferences
 * - Bot configuration, watchlist, MTF stack, and Smart Risk settings
 * - Alert preferences, custom alert rules, triggered alert history, and cooldowns
 * - Reversal lifecycle states and high-accuracy signal stability history
 *
 * Security boundary: Supabase Auth sessions, access/refresh tokens, FCM device tokens,
 * passwords, and API/service-role keys are intentionally excluded from backups.
 */
@JsonClass(generateAdapter = true)
data class FuturesLocalBackupPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtMillis: Long = System.currentTimeMillis(),
    val appId: String = BuildConfig.APPLICATION_ID,
    val appVersion: String = BuildConfig.VERSION_NAME,
    val trackedTrades: List<TrackedTradeRecord> = emptyList(),
    val tradeNotificationPreferences: TradeNotificationPreferences = TradeNotificationPreferences(),
    val botConfig: BotConfig = BotConfig(),
    val alertPreferences: AlertPreferences = AlertPreferences(),
    val alertRules: List<SignalAlertRule> = emptyList(),
    val triggeredAlerts: List<TriggeredAlertEvent> = emptyList(),
    val alertCooldowns: Map<String, Long> = emptyMap(),
    val reversalSnapshot: PersistedReversalSnapshot = PersistedReversalSnapshot(),
    val signalStabilitySnapshot: PersistedSignalStabilitySnapshot = PersistedSignalStabilitySnapshot()
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

data class BackupRestoreResult(
    val success: Boolean,
    val restoredTradesCount: Int = 0,
    val restoredRulesCount: Int = 0,
    val restoredTriggeredAlertsCount: Int = 0,
    val restoredReversalStatesCount: Int = 0,
    val restoredStabilityRecordsCount: Int = 0,
    val droppedInvalidItems: Int = 0,
    val errorMessage: String? = null
) {
    fun summaryMessage(): String {
        if (!success) return errorMessage ?: "Failed to restore backup."
        val suffix = if (droppedInvalidItems > 0) " ($droppedInvalidItems invalid entries skipped)" else ""
        return "Restored $restoredTradesCount trades, $restoredRulesCount alert rules, $restoredTriggeredAlertsCount alerts, and bot settings$suffix."
    }
}

class LocalDataBackupManager(
    private val context: Context,
    private val prefsStore: BotPreferencesStore = BotPreferencesStore(context.applicationContext),
    private val tradesStore: TrackedTradesStore = TrackedTradesStore(context.applicationContext),
    private val reversalStore: ReversalStateStore = ReversalStateStore(context.applicationContext),
    private val stabilityStore: SignalStabilityStore = SignalStabilityStore(context.applicationContext),
    private val onStateRestored: (suspend () -> Unit)? = null
) {

    suspend fun exportBackupSnapshot(nowMillis: Long = System.currentTimeMillis()): FuturesLocalBackupPayload {
        val trades = tradesStore.getTradesSnapshot()
        val tradeNotifPrefs = tradesStore.getNotificationPreferencesSnapshot()
        val config = prefsStore.getConfigSnapshot()
        val alertPrefs = prefsStore.getAlertPreferencesSnapshot()
        val alertRules = prefsStore.getAlertRulesSnapshot()
        val triggeredAlerts = prefsStore.getTriggeredAlertsSnapshot()
        val cooldowns = prefsStore.getCooldownsSnapshot()
        val reversalSnapshot = reversalStore.loadSnapshot().snapshot
        val stabilitySnapshot = stabilityStore.loadSnapshot().snapshot

        return FuturesLocalBackupPayload(
            schemaVersion = FuturesLocalBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtMillis = nowMillis,
            appId = BuildConfig.APPLICATION_ID,
            appVersion = BuildConfig.VERSION_NAME,
            trackedTrades = trades,
            tradeNotificationPreferences = tradeNotifPrefs,
            botConfig = config,
            alertPreferences = alertPrefs,
            alertRules = alertRules,
            triggeredAlerts = triggeredAlerts,
            alertCooldowns = cooldowns,
            reversalSnapshot = reversalSnapshot,
            signalStabilitySnapshot = stabilitySnapshot
        )
    }

    suspend fun exportBackupJson(nowMillis: Long = System.currentTimeMillis()): String {
        val payload = exportBackupSnapshot(nowMillis)
        return serializePayload(payload)
    }

    suspend fun writeBackupToUri(uri: Uri, nowMillis: Long = System.currentTimeMillis()): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = exportBackupSnapshot(nowMillis)
                val json = serializePayload(payload)
                val outputStream = context.contentResolver.openOutputStream(uri)
                    ?: error("Unable to open destination file for writing.")
                outputStream.use { stream ->
                    stream.write(json.toByteArray(Charsets.UTF_8))
                    stream.flush()
                }
                payload.trackedTrades.size
            }
        }

    suspend fun restoreFromUri(uri: Uri, nowMillis: Long = System.currentTimeMillis()): BackupRestoreResult =
        withContext(Dispatchers.IO) {
            val rawJson = runCatching {
                val inputStream = context.contentResolver.openInputStream(uri)
                    ?: error("Unable to open selected backup file.")
                inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrElse { err ->
                return@withContext BackupRestoreResult(
                    success = false,
                    errorMessage = err.localizedMessage ?: "Failed to read backup file."
                )
            }
            restoreFromJson(rawJson, nowMillis)
        }

    suspend fun restoreFromJson(
        rawJson: String,
        nowMillis: Long = System.currentTimeMillis()
    ): BackupRestoreResult {
        val validation = parseAndSanitizeBackupJson(rawJson, nowMillis)
        val payload = validation.payload
            ?: return BackupRestoreResult(
                success = false,
                errorMessage = validation.errorMessage ?: "Invalid backup file."
            )

        tradesStore.restoreSnapshot(
            trades = payload.trackedTrades,
            notificationPreferences = payload.tradeNotificationPreferences
        )
        prefsStore.restoreSnapshot(
            config = payload.botConfig,
            alertPreferences = payload.alertPreferences,
            alertRules = payload.alertRules,
            triggeredAlerts = payload.triggeredAlerts,
            cooldowns = payload.alertCooldowns
        )
        reversalStore.saveSnapshot(payload.reversalSnapshot)
        stabilityStore.saveSnapshot(payload.signalStabilitySnapshot)
        onStateRestored?.invoke()

        return BackupRestoreResult(
            success = true,
            restoredTradesCount = payload.trackedTrades.size,
            restoredRulesCount = payload.alertRules.size,
            restoredTriggeredAlertsCount = payload.triggeredAlerts.size,
            restoredReversalStatesCount = payload.reversalSnapshot.states.size,
            restoredStabilityRecordsCount = payload.signalStabilitySnapshot.records.size,
            droppedInvalidItems = validation.droppedInvalidItems
        )
    }

    data class ParsedBackupValidation(
        val payload: FuturesLocalBackupPayload? = null,
        val droppedInvalidItems: Int = 0,
        val errorMessage: String? = null
    )

    companion object {
        private val moshi: Moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()

        private val payloadAdapter = moshi.adapter(FuturesLocalBackupPayload::class.java).indent("  ")

        fun serializePayload(payload: FuturesLocalBackupPayload): String = payloadAdapter.toJson(payload)

        fun suggestBackupFileName(nowMillis: Long = System.currentTimeMillis()): String {
            val fmt = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            return "futurespulse-backup-${fmt.format(Date(nowMillis))}.json"
        }

        fun parseAndSanitizeBackupJson(
            rawJson: String,
            nowMillis: Long = System.currentTimeMillis()
        ): ParsedBackupValidation {
            val trimmed = rawJson.trim()
            if (trimmed.isBlank()) {
                return ParsedBackupValidation(errorMessage = "Backup file is empty.")
            }

            val rootJson = runCatching { JSONObject(trimmed) }.getOrNull()
                ?: return ParsedBackupValidation(errorMessage = "Backup file is not valid JSON.")

            val hasKnownSection = rootJson.has("trackedTrades") ||
                rootJson.has("botConfig") ||
                rootJson.has("alertRules") ||
                rootJson.has("signalStabilitySnapshot") ||
                rootJson.has("reversalSnapshot")
            if (!hasKnownSection) {
                return ParsedBackupValidation(
                    errorMessage = "Selected JSON is not a FuturesPulse backup file."
                )
            }

            val schemaVersion = rootJson.optInt("schemaVersion", 1)
            if (schemaVersion < 1 || schemaVersion > FuturesLocalBackupPayload.CURRENT_SCHEMA_VERSION) {
                return ParsedBackupValidation(
                    errorMessage = "Unsupported backup schema version ($schemaVersion)."
                )
            }

            val parsed = runCatching { payloadAdapter.fromJson(trimmed) }.getOrNull()
                ?: return ParsedBackupValidation(errorMessage = "Unable to parse FuturesPulse backup contents.")

            var dropped = 0
            val validTrades = mutableListOf<TrackedTradeRecord>()
            val seenTradeIds = HashSet<String>()
            parsed.trackedTrades.forEach { rawTrade ->
                val cleanId = rawTrade.tradeId.trim()
                val cleanSymbol = rawTrade.originalSignal.symbol.trim().uppercase(Locale.US)
                val validPrices = rawTrade.actualEntryPrice.isFinite() && rawTrade.actualEntryPrice > 0.0 &&
                    rawTrade.initialQuantity.isFinite() && rawTrade.initialQuantity > 0.0 &&
                    rawTrade.stopLoss.isFinite() && rawTrade.stopLoss > 0.0 &&
                    rawTrade.tp1.isFinite() && rawTrade.tp1 > 0.0
                if (cleanId.isNotEmpty() && cleanSymbol.isNotEmpty() && validPrices && seenTradeIds.add(cleanId)) {
                    validTrades += rawTrade.copy(
                        tradeId = cleanId,
                        remainingQuantity = rawTrade.remainingQuantity.coerceIn(0.0, rawTrade.initialQuantity),
                        leverage = rawTrade.leverage.coerceIn(1, 125),
                        originalSignal = rawTrade.originalSignal.copy(symbol = cleanSymbol)
                    )
                } else {
                    dropped++
                }
            }

            val validRules = mutableListOf<SignalAlertRule>()
            val seenRuleIds = HashSet<String>()
            parsed.alertRules.forEach { rawRule ->
                val cleanId = rawRule.id.trim()
                val cleanSymbol = rawRule.symbol.trim().uppercase(Locale.US)
                if (cleanId.isNotEmpty() && cleanSymbol.isNotEmpty() && seenRuleIds.add(cleanId)) {
                    validRules += rawRule.copy(
                        id = cleanId,
                        symbol = cleanSymbol,
                        minConfidencePct = rawRule.minConfidencePct.coerceIn(0, 100)
                    )
                } else {
                    dropped++
                }
            }

            val validEvents = parsed.triggeredAlerts.filter { event ->
                event.id.isNotBlank() && event.symbol.isNotBlank() && event.triggeredAtMillis > 0L
            }.take(50)
            dropped += (parsed.triggeredAlerts.size - validEvents.size).coerceAtLeast(0)

            val cleanCooldowns = parsed.alertCooldowns.entries
                .filter { (k, v) -> k.isNotBlank() && v > 0L }
                .associate { it.key.trim() to it.value }

            val cleanWatchlist = parsed.botConfig.watchlist
                .map { it.trim().uppercase(Locale.US) }
                .filter { it.isNotBlank() }
                .distinct()
                .ifEmpty { BotConfig.DEFAULT_WATCHLIST }

            val cleanConfig = parsed.botConfig.copy(
                selectedSymbol = parsed.botConfig.selectedSymbol.trim().uppercase(Locale.US).ifBlank { "BTCUSDT" },
                scanIntervalSeconds = parsed.botConfig.scanIntervalSeconds.coerceIn(5, 3600),
                minConfidencePct = parsed.botConfig.minConfidencePct.coerceIn(1, 100),
                highAccuracyScoreThreshold = parsed.botConfig.highAccuracyScoreThreshold.coerceIn(1, 100),
                minNetRiskRewardRatio = parsed.botConfig.minNetRiskRewardRatio.coerceIn(0.5, 20.0),
                accountEquityUsd = parsed.botConfig.accountEquityUsd.coerceAtLeast(10.0),
                riskPerTradePct = parsed.botConfig.riskPerTradePct.coerceIn(0.1, 100.0),
                leverage = parsed.botConfig.leverage.coerceIn(1, 125),
                atrSlMultiplier = parsed.botConfig.atrSlMultiplier.coerceIn(0.2, 10.0),
                watchlist = cleanWatchlist
            )

            val (cleanReversal, droppedReversals) = ReversalStateStore.sanitizeSnapshot(parsed.reversalSnapshot)
            val (cleanStability, droppedStability) = SignalStabilityStore.sanitizeSnapshot(parsed.signalStabilitySnapshot)
            dropped += droppedReversals + droppedStability

            val cleanPayload = parsed.copy(
                schemaVersion = FuturesLocalBackupPayload.CURRENT_SCHEMA_VERSION,
                exportedAtMillis = parsed.exportedAtMillis.takeIf { it > 0L } ?: nowMillis,
                trackedTrades = validTrades,
                botConfig = cleanConfig,
                alertRules = validRules,
                triggeredAlerts = validEvents,
                alertCooldowns = cleanCooldowns,
                reversalSnapshot = cleanReversal,
                signalStabilitySnapshot = cleanStability
            )

            return ParsedBackupValidation(
                payload = cleanPayload,
                droppedInvalidItems = dropped
            )
        }
    }
}
