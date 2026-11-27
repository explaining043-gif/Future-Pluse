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
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.model.SignalDirection
import com.example.model.TriggeredAlertEvent
import com.example.ui.components.formatPrice

object SignalNotificationHelper {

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
            ?: if (symbol != null || tradeId != null) "CHART" else "ALERTS"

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
        if (!hasNotificationPermission(context)) return false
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
            .setSmallIcon(R.mipmap.ic_launcher)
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
        NotificationManagerCompat.from(context).notify(notifId, notification)
        return true
    }

    fun postSignalAlert(context: Context, event: TriggeredAlertEvent): Boolean {
        if (!hasNotificationPermission(context)) return false
        ensureChannels(context)

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_NAVIGATE_SYMBOL, event.symbol)
            putExtra(EXTRA_NAVIGATE_TIMEFRAME, event.timeframeCode)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            event.symbol.hashCode(),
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
            append("\n")
            append("Entry ${formatPrice(event.triggerPrice)} • SL ${formatPrice(event.stopLoss)} • TP1 ${formatPrice(event.takeProfit1)}")
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_SIGNALS_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setColor(accentColor)
            .setContentTitle(event.title)
            .setContentText(event.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedBody))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val notifId = (event.symbol + event.directionName).hashCode() and 0x7FFFFFFF
        NotificationManagerCompat.from(context).notify(notifId, notification)
        return true
    }

    fun postTradeAlert(
        context: Context,
        event: com.example.model.TradeNotificationEvent
    ): Boolean {
        if (!hasNotificationPermission(context)) return false
        ensureChannels(context)

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_NAVIGATE_SYMBOL, event.symbol)
            putExtra(EXTRA_NAVIGATE_TIMEFRAME, event.timeframeCode)
            putExtra(EXTRA_NAVIGATE_TRADE_ID, event.tradeId)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            (event.tradeId + event.alertType.name).hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val accentColor = when (event.alertType) {
            com.example.model.TradeAlertType.STOP_LOSS_HIT,
            com.example.model.TradeAlertType.STOP_LOSS_APPROACHING,
            com.example.model.TradeAlertType.CONNECTION_LOST -> 0xFFF6465D.toInt()
            com.example.model.TradeAlertType.TP1_HIT,
            com.example.model.TradeAlertType.TP2_HIT,
            com.example.model.TradeAlertType.TP3_HIT,
            com.example.model.TradeAlertType.TRACKING_RESTORED -> 0xFF0ECB81.toInt()
            com.example.model.TradeAlertType.REVERSAL_WARNING -> 0xFFF0B90B.toInt()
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
            .setSmallIcon(R.mipmap.ic_launcher)
            .setColor(accentColor)
            .setContentTitle(event.title)
            .setContentText(event.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedBody))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val notifId = (event.tradeId + event.alertType.name).hashCode() and 0x7FFFFFFF
        NotificationManagerCompat.from(context).notify(notifId, notification)
        return true
    }

    fun buildMonitorNotification(
        context: Context,
        statusText: String
    ): Notification {
        ensureChannels(context)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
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
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("FuturesPulse Signal Monitor Active")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, "Stop Monitor", stopPending)
            .build()
    }
}
