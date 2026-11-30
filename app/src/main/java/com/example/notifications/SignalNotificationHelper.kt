package com.example.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.model.SignalDirection
import com.example.model.TradeAlertType
import com.example.model.TradeNotificationEvent
import com.example.model.TriggeredAlertEvent
import com.example.ui.components.formatPrice

object SignalNotificationHelper {

    private const val TAG = "SignalNotification"

    const val CHANNEL_SIGNALS_ID = "futures_trading_signals"
    const val CHANNEL_MONITOR_ID = "futures_live_monitor"
    const val CHANNEL_TRADE_TRACKER_ID = "futures_trade_tracker"
    const val CHANNEL_FCM_PUSH_ID = "futures_fcm_push"
    const val MONITOR_NOTIFICATION_ID = 9001

    const val EXTRA_NAVIGATE_SYMBOL = "extra_navigate_symbol"
    const val EXTRA_NAVIGATE_TIMEFRAME = "extra_navigate_timeframe"
    const val EXTRA_NAVIGATE_TAB = "extra_navigate_tab"
    const val EXTRA_NAVIGATE_TRADE_ID = "extra_navigate_trade_id"

    data class FcmPushPayload(
        val title: String,
        val body: String,
        val channelId: String,
        val symbol: String?,
        val timeframeCode: String?,
        val destinationTab: String?,
        val tradeId: String?,
        val directionName: String?,
        val triggerPrice: Double?,
        val stopLoss: Double?,
        val tp1: Double?
    )

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return

            val signalsChannel = NotificationChannel(
                CHANNEL_SIGNALS_ID,
                context.getString(R.string.channel_signals_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_signals_desc)
                enableVibration(true)
                enableLights(true)
            }

            val monitorChannel = NotificationChannel(
                CHANNEL_MONITOR_ID,
                context.getString(R.string.channel_monitor_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.channel_monitor_desc)
                setShowBadge(false)
            }

            val tradeTrackerChannel = NotificationChannel(
                CHANNEL_TRADE_TRACKER_ID,
                context.getString(R.string.channel_trade_tracker_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_trade_tracker_desc)
                enableVibration(true)
                enableLights(true)
            }

            val fcmPushChannel = NotificationChannel(
                CHANNEL_FCM_PUSH_ID,
                context.getString(R.string.channel_fcm_push_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_fcm_push_desc)
                enableVibration(true)
                enableLights(true)
            }

            manager.createNotificationChannel(signalsChannel)
            manager.createNotificationChannel(monitorChannel)
            manager.createNotificationChannel(tradeTrackerChannel)
            manager.createNotificationChannel(fcmPushChannel)
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun areNotificationsAllowed(context: Context): Boolean {
        if (!hasNotificationPermission(context)) return false
        return runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(true)
    }

    fun parseFcmPayload(
        data: Map<String, String>,
        notificationTitle: String? = null,
        notificationBody: String? = null
    ): FcmPushPayload {
        val symbol = (data["symbol"] ?: data["pair"])?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
        val timeframeCode = (data["timeframe"] ?: data["timeframeCode"])?.trim()?.takeIf { it.isNotBlank() }
        val directionName = data["direction"]?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
        val tradeId = (data["trade_id"] ?: data["tradeId"])?.trim()?.takeIf { it.isNotBlank() }
        val rawType = (data["channel"] ?: data["type"] ?: data["alert_type"]).orEmpty().trim().uppercase()

        val channelId = when {
            rawType == CHANNEL_TRADE_TRACKER_ID.uppercase() ||
                tradeId != null ||
                rawType.contains("TP1") ||
                rawType.contains("TP2") ||
                rawType.contains("TP3") ||
                rawType.contains("STOP_LOSS") ||
                rawType.contains("TRADE_ENTRY") ||
                rawType.contains("TRADE") -> CHANNEL_TRADE_TRACKER_ID
            rawType == CHANNEL_SIGNALS_ID.uppercase() ||
                rawType.contains("SIGNAL") ||
                directionName != null -> CHANNEL_SIGNALS_ID
            else -> CHANNEL_FCM_PUSH_ID
        }

        val destinationTab = (data["tab"] ?: data["destination"])?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
            ?: when {
                tradeId != null -> "TRADES"
                symbol != null -> "CHART"
                else -> "ALERTS"
            }

        val title = (data["title"] ?: notificationTitle)?.takeIf { it.isNotBlank() }
            ?: if (symbol != null) "FuturesPulse • $symbol" else "FuturesPulse Alert"
        val body = (data["body"] ?: data["message"] ?: notificationBody)?.takeIf { it.isNotBlank() }
            ?: "Open FuturesPulse to inspect the latest market alert."

        return FcmPushPayload(
            title = title,
            body = body,
            channelId = channelId,
            symbol = symbol,
            timeframeCode = timeframeCode,
            destinationTab = destinationTab,
            tradeId = tradeId,
            directionName = directionName,
            triggerPrice = data["price"]?.toDoubleOrNull() ?: data["triggerPrice"]?.toDoubleOrNull(),
            stopLoss = data["sl"]?.toDoubleOrNull() ?: data["stopLoss"]?.toDoubleOrNull(),
            tp1 = data["tp1"]?.toDoubleOrNull() ?: data["takeProfit1"]?.toDoubleOrNull()
        )
    }

    fun postFcmPushNotification(context: Context, payload: FcmPushPayload): Boolean {
        if (!areNotificationsAllowed(context)) return false
        ensureChannels(context)

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            payload.symbol?.let { putExtra(EXTRA_NAVIGATE_SYMBOL, it) }
            payload.timeframeCode?.let { putExtra(EXTRA_NAVIGATE_TIMEFRAME, it) }
            payload.destinationTab?.let { putExtra(EXTRA_NAVIGATE_TAB, it) }
            payload.tradeId?.let { putExtra(EXTRA_NAVIGATE_TRADE_ID, it) }
        }
        val requestCode = ((payload.tradeId ?: payload.symbol ?: payload.title) + payload.channelId).hashCode()
        val pendingIntent = PendingIntent.getActivity(
            context,
            requestCode,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val accentColor = when {
            payload.directionName?.contains("LONG") == true ||
                payload.title.contains("TP", ignoreCase = true) -> 0xFF0ECB81.toInt()
            payload.directionName?.contains("SHORT") == true ||
                payload.title.contains("SL", ignoreCase = true) ||
                payload.title.contains("STOP", ignoreCase = true) -> 0xFFF6465D.toInt()
            else -> 0xFFF0B90B.toInt()
        }

        val expandedText = buildString {
            append(payload.body)
            if (payload.triggerPrice != null || payload.stopLoss != null || payload.tp1 != null) {
                append("\n")
                val parts = buildList {
                    payload.triggerPrice?.let { add("Price ${formatPrice(it)}") }
                    payload.stopLoss?.let { add("SL ${formatPrice(it)}") }
                    payload.tp1?.let { add("TP1 ${formatPrice(it)}") }
                }
                append(parts.joinToString(" • "))
            }
        }

        val notification = NotificationCompat.Builder(context, payload.channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(accentColor)
            .setContentTitle(payload.title)
            .setContentText(payload.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val notifId = (System.currentTimeMillis().toInt() xor requestCode) and 0x7FFFFFFF
        return notifySafely(context, notifId, notification)
    }

    fun postSignalAlert(context: Context, event: TriggeredAlertEvent): Boolean {
        if (!areNotificationsAllowed(context)) return false
        ensureChannels(context)

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_NAVIGATE_SYMBOL, event.symbol)
            putExtra(EXTRA_NAVIGATE_TIMEFRAME, event.timeframeCode)
            putExtra(EXTRA_NAVIGATE_TAB, "CHART")
        }
        val uniqueKey = "${event.symbol}_${event.timeframeCode}_${event.directionName}"
        val pendingIntent = PendingIntent.getActivity(
            context,
            uniqueKey.hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val accentColor = when (event.direction) {
            SignalDirection.STRONG_LONG, SignalDirection.LONG -> 0xFF0ECB81.toInt()
            SignalDirection.STRONG_SHORT, SignalDirection.SHORT -> 0xFFF6465D.toInt()
            SignalDirection.NEUTRAL -> 0xFFF0B90B.toInt()
        }

        val expandedBody = buildString {
            append(event.message)
            if (event.triggerPrice > 0.0) {
                append("\n")
                append("Entry ${formatPrice(event.triggerPrice)}")
                if (event.stopLoss > 0.0) append(" • SL ${formatPrice(event.stopLoss)}")
                if (event.takeProfit1 > 0.0) append(" • TP1 ${formatPrice(event.takeProfit1)}")
            }
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_SIGNALS_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(accentColor)
            .setContentTitle(event.title)
            .setContentText(event.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedBody))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val notifId = uniqueKey.hashCode() and 0x7FFFFFFF
        return notifySafely(context, notifId, notification)
    }

    fun postTradeAlert(
        context: Context,
        event: TradeNotificationEvent
    ): Boolean {
        if (!areNotificationsAllowed(context)) return false
        ensureChannels(context)

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_NAVIGATE_SYMBOL, event.symbol)
            putExtra(EXTRA_NAVIGATE_TIMEFRAME, event.timeframeCode)
            putExtra(EXTRA_NAVIGATE_TRADE_ID, event.tradeId)
            putExtra(EXTRA_NAVIGATE_TAB, "TRADES")
        }
        val uniqueKey = "${event.tradeId}_${event.alertType.name}"
        val pendingIntent = PendingIntent.getActivity(
            context,
            uniqueKey.hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val accentColor = when (event.alertType) {
            TradeAlertType.STOP_LOSS_HIT,
            TradeAlertType.STOP_LOSS_APPROACHING,
            TradeAlertType.CONNECTION_LOST -> 0xFFF6465D.toInt()
            TradeAlertType.TP1_HIT,
            TradeAlertType.TP2_HIT,
            TradeAlertType.TP3_HIT,
            TradeAlertType.TRACKING_RESTORED -> 0xFF0ECB81.toInt()
            TradeAlertType.REVERSAL_WARNING -> 0xFFF0B90B.toInt()
            else -> 0xFFF0B90B.toInt()
        }

        val expandedBody = buildString {
            append(event.message)
            event.priceSource?.let { append(" • Source: ${it.label}") }
            if (event.isEstimatedPnl) {
                append(" • Tracking Only (Estimated)")
            }
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_TRADE_TRACKER_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(accentColor)
            .setContentTitle(event.title)
            .setContentText(event.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedBody))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val notifId = uniqueKey.hashCode() and 0x7FFFFFFF
        return notifySafely(context, notifId, notification)
    }

    fun buildMonitorNotification(
        context: Context,
        statusText: String,
        titleText: String = "FuturesPulse Live Tracker Active"
    ): Notification {
        ensureChannels(context)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_NAVIGATE_TAB, "TRADES")
        }
        val openPending = PendingIntent.getActivity(
            context,
            1001,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(context, FuturesMonitorService::class.java).apply {
            action = FuturesMonitorService.ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            context,
            1002,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(context, CHANNEL_MONITOR_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFFF0B90B.toInt())
            .setContentTitle(titleText)
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openPending)
            .addAction(0, "Stop Monitor", stopPending)
            .build()
    }

    private fun notifySafely(context: Context, id: Int, notification: Notification): Boolean {
        return try {
            NotificationManagerCompat.from(context).notify(id, notification)
            true
        } catch (se: SecurityException) {
            Log.w(TAG, "Notification permission denied while posting id=$id", se)
            false
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to post notification id=$id", t)
            false
        }
    }
}
