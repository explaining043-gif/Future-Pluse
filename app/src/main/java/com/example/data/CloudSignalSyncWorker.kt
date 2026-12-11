package com.example.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.notifications.SignalNotificationHelper
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

class CloudSignalSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val repo = CloudScannerRepository(applicationContext)
        if (repo.currentConfigurationError() != null) {
            return Result.success()
        }

        // Ensure FCM token registration is current on reconnect
        runCatching {
            val auth = SupabaseAuthRepository(applicationContext)
            val state = auth.authStateFlow.first()
            val token = auth.getValidAccessToken()
            FcmTokenRepository(applicationContext).fetchAndSyncCurrentToken(
                notificationsEnabled = SignalNotificationHelper.areNotificationsAllowed(applicationContext),
                userId = state.userId,
                userAccessToken = token
            )
        }

        val outcome = repo.syncMissedAndNewSignals(recordSyncedAlerts = true, ackDelivered = true)
        if (outcome.errorMessage != null && outcome.allCachedSignals.isEmpty()) {
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        }

        val nowMs = System.currentTimeMillis()
        val prefsStore = BotPreferencesStore(applicationContext)
        val alreadyNotified = prefsStore.getNotifiedSignalIdsSnapshot(nowMs)
        val alreadyNotifiedEvents = prefsStore.getNotifiedEventKeysSnapshot(nowMs)
        val eligibleToNotify = outcome.newlySyncedSignals.filter { sig ->
            val compositeKey = SignalNotificationHelper.computeDedupeKey(
                entityId = sig.signalId,
                eventType = sig.outboxEventType ?: "SIGNAL_CONFIRMED",
                eventVersion = 1
            )
            sig.isTradeNotificationEligible(nowMs) &&
                sig.signalId !in alreadyNotified &&
                compositeKey !in alreadyNotifiedEvents
        }

        if (eligibleToNotify.isNotEmpty() && SignalNotificationHelper.areNotificationsAllowed(applicationContext)) {
            if (eligibleToNotify.size == 1) {
                SignalNotificationHelper.prefetchCoinIcon(applicationContext, eligibleToNotify.first().symbol)
            }
            val posted = SignalNotificationHelper.postMissedSignalsRecoveryNotification(
                context = applicationContext,
                signals = eligibleToNotify
            )
            if (posted) {
                prefsStore.markSignalsNotified(eligibleToNotify.map { it.signalId }, nowMs)
                prefsStore.markSignalEventsNotified(
                    eligibleToNotify.map { sig ->
                        SignalNotificationHelper.computeDedupeKey(
                            entityId = sig.signalId,
                            eventType = sig.outboxEventType ?: "SIGNAL_CONFIRMED",
                            eventVersion = 1
                        )
                    },
                    nowMs
                )
            }
        }

        return Result.success(
            workDataOf(
                "synced_count" to outcome.newlySyncedSignals.size,
                "notified_count" to eligibleToNotify.size,
                "acked_count" to outcome.ackedOutboxCount
            )
        )
    }

    companion object {
        const val PERIODIC_WORK_NAME = "futurespulse_cloud_signal_periodic_sync"
        const val RECONNECT_WORK_NAME = "futurespulse_cloud_signal_reconnect_sync"

        fun schedulePeriodicSync(context: Context) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val request = PeriodicWorkRequestBuilder<CloudSignalSyncWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    PERIODIC_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            }
        }

        fun enqueueReconnectSync(context: Context, reason: String = "reconnect") {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val request = OneTimeWorkRequestBuilder<CloudSignalSyncWorker>()
                    .setConstraints(constraints)
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setInputData(workDataOf("reason" to reason))
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    RECONNECT_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request
                )
            }
        }
    }
}
