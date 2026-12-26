package com.example.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.MainActivity
import com.example.R
import com.example.model.AutoManagementEventType
import java.util.concurrent.ConcurrentHashMap

/**
 * Dedicated notification dispatcher for all 13 confirmed Dual Exchange Auto Position Management events.
 * Strictly deduplicated and only reports verified execution outcomes.
 */
object AutoManagementNotificationHelper {
    const val CHANNEL_AUTO_MGMT_ID = "futures_auto_management"
    private val postedDedup = ConcurrentHashMap<String, Long>()

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_AUTO_MGMT_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_AUTO_MGMT_ID,
                    "Auto Position Management",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Verified position tracking, TP/SL updates, disconnects, and Emergency Stop alerts."
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    fun isHighSeverity(eventType: AutoManagementEventType): Boolean = when (eventType) {
        AutoManagementEventType.EXECUTION_FAILED,
        AutoManagementEventType.EXCHANGE_DISCONNECTED,
        AutoManagementEventType.AUTOMATION_SUSPENDED,
        AutoManagementEventType.EMERGENCY_STOP_ACTIVATED,
        AutoManagementEventType.FINAL_POSITION_CLOSED -> true
        else -> false
    }

    fun accentColorFor(eventType: AutoManagementEventType): Int = when (eventType) {
        AutoManagementEventType.TP1_COMPLETED,
        AutoManagementEventType.TP2_COMPLETED,
        AutoManagementEventType.TP3_COMPLETED,
        AutoManagementEventType.PARTIAL_CLOSE_COMPLETED,
        AutoManagementEventType.BREAK_EVEN_ACTIVATED,
        AutoManagementEventType.AUTO_MANAGEMENT_ENABLED -> SignalNotificationHelper.COLOR_BULLISH_GREEN
        AutoManagementEventType.EXECUTION_FAILED,
        AutoManagementEventType.EXCHANGE_DISCONNECTED,
        AutoManagementEventType.EMERGENCY_STOP_ACTIVATED -> SignalNotificationHelper.COLOR_BEARISH_RED
        AutoManagementEventType.AUTOMATION_SUSPENDED -> SignalNotificationHelper.COLOR_WARNING_AMBER
        else -> SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE
    }

    fun postEventNotification(
        context: Context,
        eventType: AutoManagementEventType,
        dedupKey: String,
        title: String,
        body: String,
        symbol: String? = null
    ): Boolean {
        if (!SignalNotificationHelper.hasNotificationPermission(context)) return false
        val now = System.currentTimeMillis()
        val prev = postedDedup.putIfAbsent(dedupKey, now)
        if (prev != null && now - prev < 5 * 60_000L) return false
        postedDedup[dedupKey] = now

        ensureChannel(context)
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(SignalNotificationHelper.EXTRA_NAVIGATE_TAB, "TRADES")
            if (!symbol.isNullOrBlank()) {
                putExtra(SignalNotificationHelper.EXTRA_NAVIGATE_SYMBOL, symbol)
            }
            putExtra(SignalNotificationHelper.EXTRA_EVENT_TYPE, eventType.name)
        }
        val pi = PendingIntent.getActivity(
            context,
            dedupKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, CHANNEL_AUTO_MGMT_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title.ifBlank { eventType.defaultTitle })
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setColor(accentColorFor(eventType))
            .setPriority(if (isHighSeverity(eventType)) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(dedupKey.hashCode(), notif)
            return true
        }
        return false
    }

    fun clearDedupeCacheForTest() {
        postedDedup.clear()
    }
}
