package com.example.notifications

import android.util.Log
import com.example.data.BotPreferencesStore
import com.example.data.CloudScannerRepository
import com.example.data.CloudSignalSyncWorker
import com.example.data.FcmTokenRepository
import com.example.data.SupabaseAuthRepository
import com.example.model.CloudInstitutionalAiSummaryDto
import com.example.model.CloudTradingSignalDto
import com.example.model.TriggeredAlertEvent
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

class FuturesFirebaseMessagingService : FirebaseMessagingService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "FCM token refreshed")
        SignalNotificationHelper.ensureChannels(applicationContext)
        AutoManagementNotificationHelper.ensureChannel(applicationContext)
        CloudSignalSyncWorker.schedulePeriodicSync(applicationContext)
        val tokenRepo = FcmTokenRepository(applicationContext)
        val authRepo = SupabaseAuthRepository(applicationContext)
        serviceScope.launch {
            runCatching {
                val auth = authRepo.authStateFlow.first()
                tokenRepo.saveAndSyncToken(
                    token = token,
                    notificationsEnabled = SignalNotificationHelper.areNotificationsAllowed(applicationContext),
                    userId = auth.userId,
                    userAccessToken = authRepo.getValidAccessToken(),
                    forceSync = true
                )
            }.onFailure { err ->
                Log.w(TAG, "Failed syncing refreshed FCM token", err)
            }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)

        // Strictly isolated branch for confirmed Auto Position Tracking events (Binance & Bybit).
        // Leaves general trading signal notifications and cloud scanner notifications completely untouched.
        if (message.data["message_category"] == AutoManagementNotificationHelper.FCM_CATEGORY_AUTO_POSITION_EVENT) {
            AutoManagementNotificationHelper.ensureChannel(applicationContext)
            val evType = com.example.model.AutoManagementEventType.fromRaw(message.data["event_type"]) ?: return
            val allowBlankSymbol = evType == com.example.model.AutoManagementEventType.EMERGENCY_STOP_ACTIVATED
            val symbol = message.data["symbol"]?.trim()?.uppercase().orEmpty()
            if (symbol.isBlank() && !allowBlankSymbol) {
                Log.w(TAG, "Dropped AUTO_POSITION_EVENT ($evType): missing symbol")
                return
            }
            val exchange = com.example.model.AutoExchangeId.fromRaw(message.data["exchange"])
            val dedupKey = message.data["dedup_key"]?.trim().orEmpty().ifBlank {
                "${evType.name}:${message.data["position_key"].orEmpty()}:${message.data["occurred_at_ms"].orEmpty()}"
            }
            val closedPct = message.data["closed_pct"]?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            val posted = AutoManagementNotificationHelper.postEventNotification(
                context = applicationContext,
                eventType = evType,
                dedupKey = dedupKey,
                title = message.data["title"].orEmpty(),
                body = message.data["body"].orEmpty(),
                symbol = symbol,
                exchange = exchange,
                closedPct = closedPct
            )
            if (!posted) {
                Log.d(TAG, "AUTO_POSITION_EVENT ($evType / $symbol) not posted (duplicate, permission, or channel disabled)")
            }
            return
        }

        SignalNotificationHelper.ensureChannels(applicationContext)
        CloudSignalSyncWorker.schedulePeriodicSync(applicationContext)

        val payload = SignalNotificationHelper.parseFcmPayload(
            data = message.data,
            notificationTitle = message.notification?.title,
            notificationBody = message.notification?.body
        )

        val nowMs = if (message.sentTime > 0L) message.sentTime else System.currentTimeMillis()
        val hasSignalIdentity = !payload.signalId.isNullOrBlank()
        val tradeEligible = !hasSignalIdentity || payload.isTradeEligible(System.currentTimeMillis())

        // Execute local persistence, deduplication, notification posting, and bounded DELIVERED ack
        // synchronously so Android does not kill the service before completion.
        runBlocking(Dispatchers.IO) {
            val prefsStore = BotPreferencesStore(applicationContext)
            val cloudRepo = CloudScannerRepository(applicationContext)
            val sigId = payload.signalId
            val compositeKey = payload.compositeDedupeKey()

            withTimeoutOrNull(5_500L) {
                val tradeNotifPrefs = runCatching { prefsStore.getTradeNotificationPreferencesSnapshot() }.getOrNull()
                val categoryAllowed = tradeNotifPrefs == null || isPayloadCategoryEnabled(payload, tradeNotifPrefs)
                val notifiedIds = runCatching {
                    prefsStore.getNotifiedSignalIdsSnapshot()
                }.getOrDefault(emptySet())
                val notifiedEventKeys = runCatching {
                    prefsStore.getNotifiedEventKeysSnapshot()
                }.getOrDefault(emptySet())
                val alreadyNotified = compositeKey in notifiedEventKeys ||
                    (!sigId.isNullOrBlank() && payload.eventVersion <= 1 && (payload.eventType == null || payload.eventType == "SIGNAL_CONFIRMED" || payload.eventType == "SIGNAL_ALERT") && sigId in notifiedIds)

                if (tradeEligible && categoryAllowed && !alreadyNotified) {
                    payload.symbol?.let { sym ->
                        runCatching { SignalNotificationHelper.prefetchCoinIcon(applicationContext, sym, payload.coinImageUrl) }
                    }
                    val posted = SignalNotificationHelper.postFcmPushNotification(applicationContext, payload)
                    if (posted) {
                        runCatching { prefsStore.markSignalEventsNotified(listOf(compositeKey)) }
                        if (!sigId.isNullOrBlank() && payload.eventVersion <= 1) {
                            runCatching { prefsStore.markSignalsNotified(listOf(sigId)) }
                        }
                    }
                } else {
                    Log.d(
                        TAG,
                        "Skipped FCM notification for signalId=$sigId key=$compositeKey eligible=$tradeEligible categoryAllowed=$categoryAllowed alreadyNotified=$alreadyNotified"
                    )
                }

                if ((payload.symbol != null || message.data.isNotEmpty() || message.notification != null) && tradeEligible) {
                    val direction = SignalNotificationHelper.resolveSignalDirection(payload.directionName)
                    val event = TriggeredAlertEvent(
                        id = sigId?.let { "cloud_${it}_${payload.eventType ?: "SIGNAL"}_v${payload.eventVersion}" }
                            ?: message.messageId ?: UUID.randomUUID().toString(),
                        symbol = payload.symbol ?: "MARKET",
                        timeframeCode = payload.timeframeCode ?: "15m",
                        title = payload.title,
                        message = payload.body,
                        directionName = direction.name,
                        triggerPrice = payload.triggerPrice ?: 0.0,
                        stopLoss = payload.stopLoss ?: 0.0,
                        takeProfit1 = payload.tp1 ?: 0.0,
                        confidencePct = payload.confidencePct ?: 100,
                        triggeredAtMillis = payload.candleConfirmationTimeMs ?: nowMs,
                        signalId = sigId,
                        outboxEventId = payload.outboxEventId,
                        entryZoneLow = payload.entryZoneLow,
                        entryZoneHigh = payload.entryZoneHigh,
                        takeProfit2 = payload.tp2,
                        takeProfit3 = payload.tp3,
                        signalReason = payload.signalReason,
                        invalidationCondition = payload.invalidationCondition,
                        scoreSummary = payload.scoreSummary,
                        expiresAtMillis = payload.expiresAtMs,
                        marketCategory = payload.marketCategory,
                        eventType = payload.eventType ?: "SIGNAL_CONFIRMED",
                        eventVersion = payload.eventVersion,
                        exchange = payload.exchange,
                        coinImageUrl = payload.coinImageUrl
                    )
                    runCatching { prefsStore.appendTriggeredAlerts(listOf(event)) }

                    val sym = payload.symbol
                    if (!sigId.isNullOrBlank() && !sym.isNullOrBlank()) {
                        val hasAiFields = listOf(
                            payload.aiStatus,
                            payload.aiDecision,
                            payload.aiEntryTiming,
                            payload.aiTrendMaturity,
                            payload.aiReversalRisk
                        ).any { !it.isNullOrBlank() }

                        val aiSummaryDto = if (hasAiFields) {
                            CloudInstitutionalAiSummaryDto(
                                symbol = sym,
                                aiDisplayStatus = payload.aiStatus,
                                finalDecision = payload.aiDecision,
                                entryTiming = payload.aiEntryTiming,
                                trendMaturity = payload.aiTrendMaturity,
                                reversalRisk = payload.aiReversalRisk
                            )
                        } else null

                        val canonicalDto = CloudTradingSignalDto(
                            signalId = sigId,
                            symbol = sym,
                            direction = payload.directionName ?: direction.name,
                            entryTimeframe = payload.timeframeCode ?: "15m",
                            entryPrice = payload.triggerPrice ?: 0.0,
                            entryZoneLow = payload.entryZoneLow,
                            entryZoneHigh = payload.entryZoneHigh,
                            stopLoss = payload.stopLoss ?: 0.0,
                            tp1 = payload.tp1 ?: 0.0,
                            tp2 = payload.tp2 ?: 0.0,
                            tp3 = payload.tp3 ?: 0.0,
                            confidenceScore = payload.confidencePct ?: 100,
                            signalQuality = payload.signalQuality ?: "HIGH",
                            regime = payload.regime,
                            engineVersion = "v2-parity",
                            signalReason = payload.signalReason,
                            invalidationCondition = payload.invalidationCondition,
                            scoreSummary = payload.scoreSummary,
                            institutionalAiSummary = aiSummaryDto,
                            aiDecisionStatus = payload.aiStatus,
                            aiFinalDecision = payload.aiDecision,
                            candleConfirmationTimeMs = payload.candleConfirmationTimeMs ?: nowMs,
                            expiresAtMs = payload.expiresAtMs ?: (nowMs + 3_600_000L),
                            lifecycleStatus = message.data["lifecycle_status"]?.takeIf { it.isNotBlank() } ?: "CONFIRMED",
                            createdAt = FcmTokenRepository.formatIso8601Utc(nowMs),
                            outboxEventId = payload.outboxEventId,
                            outboxStatus = "DELIVERED",
                            outboxEventType = payload.eventType
                        )
                        runCatching { prefsStore.mergeAndSaveCloudSignalsCache(listOf(canonicalDto)) }
                    }
                }
            }

            if (!payload.outboxEventId.isNullOrBlank()) {
                val acked = withTimeoutOrNull(3_500L) {
                    runCatching {
                        cloudRepo.ackOutboxEvent(payload.outboxEventId, "DELIVERED")
                    }.getOrDefault(0)
                } ?: 0
                if (acked <= 0) {
                    CloudSignalSyncWorker.enqueueReconnectSync(applicationContext, "fcm_ack_retry")
                }
            }
        }
    }

    private fun isPayloadCategoryEnabled(
        payload: SignalNotificationHelper.FcmPushPayload,
        prefs: com.example.model.TradeNotificationPreferences
    ): Boolean {
        val raw = (payload.eventType ?: payload.channelId).uppercase(java.util.Locale.US)
        val cat = when {
            raw.contains("FINAL_TRADE_SUMMARY") || raw.contains("POSITION_CLOSED") ->
                com.example.model.NotificationPreferenceCategory.FINAL_TRADE_SUMMARIES
            raw.contains("STOP_LOSS") || raw.contains("LIQUIDATION") || raw.contains("HIGH_VOLATILITY") || raw.contains("CONNECTION_LOST") ->
                com.example.model.NotificationPreferenceCategory.STOP_LOSS_RISK_EVENTS
            raw.contains("REVERSAL") ->
                com.example.model.NotificationPreferenceCategory.REVERSAL_WARNINGS
            raw.contains("BREAK_EVEN") ->
                com.example.model.NotificationPreferenceCategory.BREAK_EVEN_UPDATES
            raw.contains("PROFIT_LOCK") || raw.contains("RUNNER") ->
                com.example.model.NotificationPreferenceCategory.PROFIT_LOCK_UPDATES
            raw.contains("TRAILING") || raw.contains("PROFIT_PROTECTED") ->
                com.example.model.NotificationPreferenceCategory.TRAILING_STOP_UPDATES
            raw.contains("TP1") || raw.contains("TP2") || raw.contains("TP3") || raw.contains("PARTIAL") || raw.contains("POSITION_REDUCED") ->
                com.example.model.NotificationPreferenceCategory.TAKE_PROFIT_EVENTS
            raw.contains("ENTRY") || raw.contains("SCALED_IN") ->
                com.example.model.NotificationPreferenceCategory.ENTRY_EVENTS
            raw.contains("SCANNER_STATUS") || raw.contains("RESTORED") ->
                com.example.model.NotificationPreferenceCategory.CLOUD_SCANNER_STATUS
            else -> com.example.model.NotificationPreferenceCategory.SIGNAL_CONFIRMATIONS
        }
        return prefs.isCategoryEnabled(cat)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FuturesFcmService"
    }
}
