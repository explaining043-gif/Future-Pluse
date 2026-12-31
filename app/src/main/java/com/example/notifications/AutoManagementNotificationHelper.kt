package com.example.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.MainActivity
import com.example.R
import com.example.model.AutoExchangeId
import com.example.model.AutoManagementEventType
import com.example.model.AutoPositionEventItem
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Dedicated notification dispatcher for confirmed Dual Exchange Auto Position Tracking events.
 * Strictly isolated from general trading signal notifications and cloud scanner notifications.
 *
 * Guarantees:
 * - Always displays the exact trading pair (e.g. SOLUSDT) and exchange (Binance or Bybit).
 * - Displays actual closed percentage (%) ONLY on profit-taking events — never monetary amounts.
 * - Uses persistent deduplication across app restarts so identical events never duplicate.
 * - Uses unique notification IDs per event/position so notifications never overwrite across pairs.
 */
object AutoManagementNotificationHelper {
    const val CHANNEL_AUTO_MGMT_ID = "futures_auto_management"
    const val FCM_CATEGORY_AUTO_POSITION_EVENT = "AUTO_POSITION_EVENT"
    private const val PREFS_NAME = "auto_position_notif_dedup"
    private const val KEY_DEDUP_SET = "sent_dedup_keys"
    private const val MAX_PERSISTED_KEYS = 200

    private const val TAG = "AutoMgmtNotif"

    val REQUIRED_PUSH_EVENT_TYPES: Set<AutoManagementEventType> = setOf(
        AutoManagementEventType.AUTO_MANAGEMENT_ENABLED,
        AutoManagementEventType.PARTIAL_CLOSE_COMPLETED,
        AutoManagementEventType.TP1_COMPLETED,
        AutoManagementEventType.TP2_COMPLETED,
        AutoManagementEventType.TP3_COMPLETED,
        AutoManagementEventType.BREAK_EVEN_ACTIVATED,
        AutoManagementEventType.TRAILING_STOP_UPDATED,
        AutoManagementEventType.STOP_LOSS_HIT,
        AutoManagementEventType.FINAL_POSITION_CLOSED,
        AutoManagementEventType.EXECUTION_FAILED,
        AutoManagementEventType.EMERGENCY_STOP_ACTIVATED
    )

    private val PRESERVE_SERVER_COPY_EVENT_TYPES: Set<AutoManagementEventType> = setOf(
        AutoManagementEventType.TRAILING_STOP_UPDATED,
        AutoManagementEventType.EXECUTION_FAILED,
        AutoManagementEventType.AUTO_MANAGEMENT_ENABLED,
        AutoManagementEventType.EMERGENCY_STOP_ACTIVATED
    )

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
                    description = "Verified Binance & Bybit position tracking, partial TP, break-even, stop-loss hit, and close alerts."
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
        AutoManagementEventType.STOP_LOSS_HIT,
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
        AutoManagementEventType.STOP_LOSS_HIT,
        AutoManagementEventType.EXECUTION_FAILED,
        AutoManagementEventType.EXCHANGE_DISCONNECTED,
        AutoManagementEventType.EMERGENCY_STOP_ACTIVATED -> SignalNotificationHelper.COLOR_BEARISH_RED
        AutoManagementEventType.AUTOMATION_SUSPENDED -> SignalNotificationHelper.COLOR_WARNING_AMBER
        else -> SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE
    }

    fun formatPercentOnly(closedPct: Double?): String? {
        if (closedPct == null || !closedPct.isFinite() || closedPct <= 0.0) return null
        val clamped = closedPct.coerceIn(0.1, 100.0)
        val rounded1 = (clamped * 10.0).roundToInt() / 10.0
        return if (abs(rounded1 - rounded1.roundToInt()) < 0.05) {
            "${rounded1.roundToInt()}%"
        } else {
            String.format(Locale.US, "%.1f%%", rounded1)
        }
    }

    fun formatNotificationCopy(
        eventType: AutoManagementEventType,
        symbol: String,
        exchange: AutoExchangeId,
        closedPct: Double? = null
    ): Pair<String, String> {
        val cleanSymbol = symbol.trim().uppercase(Locale.US)
        val exchangeLabel = exchange.displayName
        val pctText = formatPercentOnly(closedPct)
        return when (eventType) {
            AutoManagementEventType.PARTIAL_CLOSE_COMPLETED -> {
                val title = if (pctText != null) {
                    "💰 $cleanSymbol – $pctText Position Closed"
                } else {
                    "💰 $cleanSymbol – Partial Profit Taken"
                }
                val body = if (pctText != null) {
                    "Nice work! $pctText of your $cleanSymbol position was closed on $exchangeLabel."
                } else {
                    "Nice work! Part of your $cleanSymbol position was closed on $exchangeLabel."
                }
                title to body
            }
            AutoManagementEventType.TP1_COMPLETED -> {
                val title = "🎯 $cleanSymbol – TP1 Achieved"
                val body = if (pctText != null) {
                    "Congrats! First take-profit target hit on $exchangeLabel ($pctText closed)."
                } else {
                    "Congrats! First take-profit target confirmed on $exchangeLabel."
                }
                title to body
            }
            AutoManagementEventType.TP2_COMPLETED -> {
                val title = "🎯 $cleanSymbol – TP2 Achieved"
                val body = if (pctText != null) {
                    "Second take-profit target hit on $exchangeLabel ($pctText closed)."
                } else {
                    "Second take-profit target confirmed on $exchangeLabel."
                }
                title to body
            }
            AutoManagementEventType.TP3_COMPLETED -> {
                val title = "🎯 $cleanSymbol – TP3 Achieved"
                val body = if (pctText != null) {
                    "Third take-profit target hit on $exchangeLabel ($pctText closed)."
                } else {
                    "Third take-profit target confirmed on $exchangeLabel."
                }
                title to body
            }
            AutoManagementEventType.BREAK_EVEN_ACTIVATED -> {
                val title = "🛡️ $cleanSymbol – Stop Loss Moved to Entry"
                val body = "Capital protected! Stop Loss confirmed at Entry (Break-Even) on $exchangeLabel."
                title to body
            }
            AutoManagementEventType.TRAILING_STOP_UPDATED -> {
                val title = "🛡️ $cleanSymbol – Stop Loss Updated"
                val body = "Verified Stop Loss updated on $exchangeLabel."
                title to body
            }
            AutoManagementEventType.STOP_LOSS_HIT -> {
                val title = "🛑 $cleanSymbol – Stop Loss Hit"
                val body = "Exchange confirmed Stop Loss triggered and $cleanSymbol position closed on $exchangeLabel."
                title to body
            }
            AutoManagementEventType.FINAL_POSITION_CLOSED -> {
                val title = "✅ $cleanSymbol – Final Position Closed"
                val body = "Your $cleanSymbol position is now completely closed on $exchangeLabel."
                title to body
            }
            AutoManagementEventType.AUTO_MANAGEMENT_ENABLED -> {
                val title = "⚡ $cleanSymbol – Auto Management Enabled"
                val body = "Authorized FuturePlus to manage your $cleanSymbol position on $exchangeLabel."
                title to body
            }
            AutoManagementEventType.EXECUTION_FAILED -> {
                val title = "⚠️ $cleanSymbol – Auto Action Failed"
                val body = "An automated action for $cleanSymbol failed on $exchangeLabel. Open Auto Management to review."
                title to body
            }
            AutoManagementEventType.EMERGENCY_STOP_ACTIVATED -> {
                val title = "🚨 Emergency Stop Activated"
                val body = "All automated execution halted immediately. Existing exchange SL/TP orders remain untouched."
                title to body
            }
            else -> {
                val title = if (cleanSymbol.isNotBlank()) {
                    "$cleanSymbol – ${eventType.defaultTitle}"
                } else {
                    eventType.defaultTitle
                }
                val body = "Confirmed update for $cleanSymbol on $exchangeLabel."
                title to body
            }
        }
    }

    fun buildNotificationId(dedupKey: String, symbol: String, exchange: String): Int {
        return ("$exchange|$symbol|$dedupKey".hashCode() and 0x7FFFFFFF).coerceAtLeast(1)
    }

    private fun isPersistedDuplicate(context: Context, key: String): Boolean {
        return runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val saved = prefs.getStringSet(KEY_DEDUP_SET, emptySet()).orEmpty()
            key in saved
        }.getOrDefault(false)
    }

    private fun markPersistedSent(context: Context, key: String) {
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existing = prefs.getStringSet(KEY_DEDUP_SET, emptySet()).orEmpty().toMutableList()
            if (key !in existing) {
                existing.add(key)
                val trimmed = if (existing.size > MAX_PERSISTED_KEYS) {
                    existing.takeLast(MAX_PERSISTED_KEYS)
                } else {
                    existing
                }
                prefs.edit().putStringSet(KEY_DEDUP_SET, trimmed.toSet()).apply()
            }
        }
    }

    fun postEventNotification(
        context: Context,
        eventType: AutoManagementEventType,
        dedupKey: String,
        title: String,
        body: String,
        symbol: String? = null,
        exchange: AutoExchangeId? = null,
        closedPct: Double? = null
    ): Boolean {
        if (!SignalNotificationHelper.hasNotificationPermission(context)) {
            Log.w(TAG, "Skipped auto-mgmt notification ($eventType): POST_NOTIFICATIONS permission missing")
            return false
        }
        val appNotificationsEnabled = runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(true)
        if (!appNotificationsEnabled) {
            Log.w(TAG, "Skipped auto-mgmt notification ($eventType): app notifications disabled in Android settings")
            return false
        }

        val allowBlankSymbol = eventType == AutoManagementEventType.EMERGENCY_STOP_ACTIVATED
        val cleanSymbol = symbol?.trim()?.uppercase(Locale.US).orEmpty()
        // Never emit a required position lifecycle notification without its exact trading pair
        if (eventType in REQUIRED_PUSH_EVENT_TYPES && !allowBlankSymbol && cleanSymbol.isBlank()) return false

        val cleanDedup = dedupKey.trim()
        if (cleanDedup.isBlank()) return false

        val scopedKey = "${exchange?.name ?: "EX"}:${cleanSymbol.ifBlank { "GLOBAL" }}:$cleanDedup"
        val now = System.currentTimeMillis()
        if (isPersistedDuplicate(context, scopedKey)) return false
        val prev = postedDedup.putIfAbsent(scopedKey, now)
        if (prev != null && now - prev < 24 * 60 * 60_000L) return false

        val resolvedExchange = exchange ?: AutoExchangeId.BYBIT
        val (formattedTitle, formattedBody) = when {
            eventType in PRESERVE_SERVER_COPY_EVENT_TYPES && title.isNotBlank() && body.isNotBlank() ->
                title.trim() to body.trim()
            eventType in REQUIRED_PUSH_EVENT_TYPES -> formatNotificationCopy(
                eventType = eventType,
                symbol = cleanSymbol.ifBlank { "GLOBAL" },
                exchange = resolvedExchange,
                closedPct = closedPct
            )
            else -> title.ifBlank { eventType.defaultTitle } to body
        }

        ensureChannel(context)
        val notifId = buildNotificationId(cleanDedup, cleanSymbol, resolvedExchange.name)
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(SignalNotificationHelper.EXTRA_NAVIGATE_TAB, "TRADES")
            if (cleanSymbol.isNotBlank()) {
                putExtra(SignalNotificationHelper.EXTRA_NAVIGATE_SYMBOL, cleanSymbol)
            }
            putExtra(SignalNotificationHelper.EXTRA_EVENT_TYPE, eventType.name)
        }
        val pi = PendingIntent.getActivity(
            context,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, CHANNEL_AUTO_MGMT_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(formattedTitle)
            .setContentText(formattedBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(formattedBody))
            .setColor(accentColorFor(eventType))
            .setPriority(if (isHighSeverity(eventType)) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        val posted = runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notif)
            true
        }.onFailure { err ->
            Log.w(TAG, "Failed posting auto-mgmt notification ($eventType / $cleanSymbol)", err)
        }.getOrDefault(false)

        if (posted) {
            postedDedup[scopedKey] = now
            markPersistedSent(context, scopedKey)
        } else {
            postedDedup.remove(scopedKey)
        }
        return posted
    }

    /**
     * Dispatches any newly synced confirmed position lifecycle events fetched from the server
     * (backup path when FCM push is delayed/offline). Strictly deduplicated via SharedPreferences.
     */
    fun dispatchConfirmedEvents(
        context: Context,
        events: List<AutoPositionEventItem>
    ): Int {
        var sentCount = 0
        for (ev in events) {
            if (ev.eventType !in REQUIRED_PUSH_EVENT_TYPES) continue
            val allowBlankSymbol = ev.eventType == AutoManagementEventType.EMERGENCY_STOP_ACTIVATED
            if (!allowBlankSymbol && ev.symbol.isBlank()) continue
            val posted = postEventNotification(
                context = context,
                eventType = ev.eventType,
                dedupKey = ev.dedupKey,
                title = ev.title,
                body = ev.body,
                symbol = ev.symbol,
                exchange = ev.exchange,
                closedPct = ev.closedPct
            )
            if (posted) sentCount++
        }
        return sentCount
    }

    fun clearDedupeCacheForTest() {
        postedDedup.clear()
    }
}
