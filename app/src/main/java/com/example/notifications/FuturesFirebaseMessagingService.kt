package com.example.notifications

import android.util.Log
import com.example.data.BotPreferencesStore
import com.example.data.CloudScannerRepository
import com.example.data.FcmTokenRepository
import com.example.data.SupabaseAuthRepository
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
import java.util.UUID

class FuturesFirebaseMessagingService : FirebaseMessagingService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "FCM token refreshed")
        val tokenRepo = FcmTokenRepository(applicationContext)
        val authRepo = SupabaseAuthRepository(applicationContext)
        serviceScope.launch {
            runCatching {
                val auth = authRepo.authStateFlow.first()
                tokenRepo.saveAndSyncToken(
                    token = token,
                    notificationsEnabled = SignalNotificationHelper.hasNotificationPermission(applicationContext),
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
        SignalNotificationHelper.ensureChannels(applicationContext)

        val payload = SignalNotificationHelper.parseFcmPayload(
            data = message.data,
            notificationTitle = message.notification?.title,
            notificationBody = message.notification?.body
        )

        SignalNotificationHelper.postFcmPushNotification(applicationContext, payload)

        // Persist canonical snapshot + TriggeredAlertEvent + report DELIVERED outbox receipt
        if (payload.symbol != null || message.data.isNotEmpty() || message.notification != null) {
            val prefsStore = BotPreferencesStore(applicationContext)
            val cloudRepo = CloudScannerRepository(applicationContext)
            val direction = SignalNotificationHelper.resolveSignalDirection(payload.directionName)
            val nowMs = if (message.sentTime > 0L) message.sentTime else System.currentTimeMillis()
            val event = TriggeredAlertEvent(
                id = payload.signalId?.let { "cloud_$it" } ?: message.messageId ?: UUID.randomUUID().toString(),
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
                signalId = payload.signalId,
                outboxEventId = payload.outboxEventId,
                entryZoneLow = payload.entryZoneLow,
                entryZoneHigh = payload.entryZoneHigh,
                takeProfit2 = payload.tp2,
                takeProfit3 = payload.tp3,
                signalReason = payload.signalReason,
                invalidationCondition = payload.invalidationCondition,
                scoreSummary = payload.scoreSummary,
                expiresAtMillis = payload.expiresAtMs
            )

            serviceScope.launch {
                runCatching { prefsStore.appendTriggeredAlerts(listOf(event)) }

                val sigId = payload.signalId
                val sym = payload.symbol
                if (!sigId.isNullOrBlank() && !sym.isNullOrBlank()) {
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
                        candleConfirmationTimeMs = payload.candleConfirmationTimeMs ?: nowMs,
                        expiresAtMs = payload.expiresAtMs ?: (nowMs + 3_600_000L),
                        createdAt = FcmTokenRepository.formatIso8601Utc(nowMs),
                        outboxEventId = payload.outboxEventId,
                        outboxStatus = "DELIVERED"
                    )
                    runCatching { prefsStore.mergeAndSaveCloudSignalsCache(listOf(canonicalDto)) }
                }

                if (!payload.outboxEventId.isNullOrBlank()) {
                    runCatching { cloudRepo.ackOutboxEvent(payload.outboxEventId, "DELIVERED") }
                }
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FuturesFcmService"
    }
}
