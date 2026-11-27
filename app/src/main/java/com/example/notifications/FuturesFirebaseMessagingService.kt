package com.example.notifications

import android.util.Log
import com.example.data.BotPreferencesStore
import com.example.data.FcmTokenRepository
import com.example.data.SupabaseAuthRepository
import com.example.model.SignalDirection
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

        // Record remote alert in local Triggered Signal Log if symbol/alert metadata is present
        if (payload.symbol != null || message.data.isNotEmpty() || message.notification != null) {
            val prefsStore = BotPreferencesStore(applicationContext)
            val direction = SignalDirection.entries.firstOrNull {
                it.name.equals(payload.directionName, ignoreCase = true)
            } ?: SignalDirection.NEUTRAL
            val event = TriggeredAlertEvent(
                id = message.messageId ?: UUID.randomUUID().toString(),
                symbol = payload.symbol ?: "MARKET",
                timeframeCode = payload.timeframeCode ?: "15m",
                title = payload.title,
                message = payload.body,
                directionName = direction.name,
                triggerPrice = payload.triggerPrice ?: 0.0,
                stopLoss = payload.stopLoss ?: 0.0,
                takeProfit1 = payload.tp1 ?: 0.0,
                confidencePct = message.data["confidence"]?.toIntOrNull() ?: 100,
                triggeredAtMillis = if (message.sentTime > 0L) message.sentTime else System.currentTimeMillis()
            )
            serviceScope.launch {
                runCatching { prefsStore.appendTriggeredAlerts(listOf(event)) }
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
