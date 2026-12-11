package com.example.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.model.CloudTradingSignalDto
import com.example.model.NotificationEventPriority
import com.example.model.SignalDirection
import com.example.model.TradeAlertType
import com.example.model.TradeDirection
import com.example.model.TradeNotificationEvent
import com.example.model.TriggeredAlertEvent
import com.example.model.VerifiedFinalTradeSummary
import com.example.ui.components.formatPrice
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

object SignalNotificationHelper {

    private const val TAG = "SignalNotification"

    // Authentic FuturePlus Blue Brand Identity (#135BEC -> #0D47CC)
    const val COLOR_FUTUREPLUS_BLUE: Int = 0xFF135BEC.toInt()
    const val COLOR_FUTUREPLUS_BLUE_DARK: Int = 0xFF0D47CC.toInt()

    @Deprecated("Use COLOR_FUTUREPLUS_BLUE", ReplaceWith("COLOR_FUTUREPLUS_BLUE"))
    const val COLOR_APP_YELLOW: Int = COLOR_FUTUREPLUS_BLUE

    const val COLOR_BULLISH_GREEN: Int = 0xFF00A86B.toInt()
    const val COLOR_BEARISH_RED: Int = 0xFFE11D48.toInt()
    const val COLOR_NEUTRAL_GRAY: Int = 0xFF64748B.toInt()
    const val COLOR_WARNING_AMBER: Int = 0xFFF59E0B.toInt()
    private const val LARGE_ICON_SIZE_PX = 128

    // Channels: Preserve legacy IDs + Priority-separated Channels (Phase 8)
    const val CHANNEL_SIGNALS_ID = "futures_trading_signals"
    const val CHANNEL_MONITOR_ID = "futures_live_monitor"
    const val CHANNEL_TRADE_TRACKER_ID = "futures_trade_tracker"
    const val CHANNEL_FCM_PUSH_ID = "futures_fcm_push"
    const val CHANNEL_PRIORITY_HIGH = "futures_priority_high"
    const val CHANNEL_PRIORITY_MEDIUM = "futures_priority_medium"
    const val CHANNEL_PRIORITY_LOW = "futures_priority_low"
    const val MONITOR_NOTIFICATION_ID = 9001

    // Immutable Notification Tap Extras (Phase 6)
    const val EXTRA_NAVIGATE_SYMBOL = "extra_navigate_symbol"
    const val EXTRA_NAVIGATE_TIMEFRAME = "extra_navigate_timeframe"
    const val EXTRA_NAVIGATE_TAB = "extra_navigate_tab"
    const val EXTRA_NAVIGATE_TRADE_ID = "extra_navigate_trade_id"
    const val EXTRA_NAVIGATE_SIGNAL_ID = "extra_navigate_signal_id"
    const val EXTRA_OUTBOX_EVENT_ID = "extra_outbox_event_id"
    const val EXTRA_MARKET_CATEGORY = "extra_market_category"
    const val EXTRA_EXCHANGE = "extra_exchange"
    const val EXTRA_EVENT_TYPE = "extra_event_type"
    const val EXTRA_EVENT_VERSION = "extra_event_version"
    const val EXTRA_POSITION_ID = "extra_position_id"
    const val EXTRA_SIDE = "extra_side"
    const val EXTRA_ENTRY_PRICE = "extra_entry_price"
    const val EXTRA_STOP_LOSS = "extra_stop_loss"
    const val EXTRA_TP1 = "extra_tp1"
    const val EXTRA_TP2 = "extra_tp2"
    const val EXTRA_TP3 = "extra_tp3"
    const val EXTRA_EXPIRES_AT_MS = "extra_expires_at_ms"
    const val EXTRA_CANDLE_CONFIRMATION_MS = "extra_candle_confirmation_ms"
    const val EXTRA_LIFECYCLE_STATUS = "extra_lifecycle_status"
    const val EXTRA_CONFIDENCE_PCT = "extra_confidence_pct"

    enum class NotificationTone(val colorInt: Int) {
        BULLISH(COLOR_BULLISH_GREEN),
        BEARISH(COLOR_BEARISH_RED),
        NEUTRAL(COLOR_NEUTRAL_GRAY)
    }

    private val largeIconCache = ConcurrentHashMap<NotificationTone, Bitmap>()
    private val postedDedupeTimestamps = ConcurrentHashMap<String, Long>()

    @Volatile
    private var appLogoLargeIconCache: Bitmap? = null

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
        val tp1: Double?,
        val signalId: String? = null,
        val outboxEventId: String? = null,
        val entryZoneLow: Double? = null,
        val entryZoneHigh: Double? = null,
        val tp2: Double? = null,
        val tp3: Double? = null,
        val confidencePct: Int? = null,
        val signalQuality: String? = null,
        val regime: String? = null,
        val signalReason: String? = null,
        val invalidationCondition: String? = null,
        val scoreSummary: String? = null,
        val candleConfirmationTimeMs: Long? = null,
        val expiresAtMs: Long? = null,
        val aiDecision: String? = null,
        val aiStatus: String? = null,
        val aiEntryTiming: String? = null,
        val aiTrendMaturity: String? = null,
        val aiReversalRisk: String? = null,
        val eventType: String? = null,
        val eventVersion: Int = 1,
        val exchange: String = "Bybit",
        val marketCategory: String = "Futures Perpetual",
        val priority: NotificationEventPriority = NotificationEventPriority.HIGH,
        val coinImageUrl: String? = null
    ) {
        fun compositeDedupeKey(): String = computeDedupeKey(
            entityId = signalId ?: tradeId ?: outboxEventId ?: symbol ?: "GLOBAL",
            eventType = eventType ?: channelId,
            eventVersion = eventVersion
        )

        fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean =
            expiresAtMs != null && expiresAtMs > 0L && nowMillis >= expiresAtMs

        fun isTradeEligible(nowMillis: Long = System.currentTimeMillis()): Boolean {
            if (isExpired(nowMillis)) return false
            val dir = resolveSignalDirection(directionName)
            if (dir == SignalDirection.NEUTRAL) return false
            val decisionUpper = aiDecision?.trim()?.uppercase().orEmpty()
            val statusUpper = aiStatus?.trim()?.uppercase()?.replace('_', ' ').orEmpty()
            if (decisionUpper in setOf("WAIT", "REJECT", "INSUFFICIENT_DATA") &&
                statusUpper !in setOf("", "AI UNAVAILABLE", "AI NOT REVIEWED")
            ) {
                return false
            }
            if (statusUpper in setOf("WATCHING ENTRY ZONE", "ZONE REACHED", "CONFIRMING", "ANALYZING", "REJECTED", "INVALIDATED", "EXPIRED")) {
                return false
            }
            return true
        }
    }

    fun computeDedupeKey(
        entityId: String,
        eventType: String,
        eventVersion: Int = 1
    ): String {
        val cleanId = entityId.trim().ifBlank { "GLOBAL" }
        val cleanType = eventType.trim().uppercase(Locale.US).ifBlank { "EVENT" }
        return "$cleanId:$cleanType:${eventVersion.coerceAtLeast(1)}"
    }

    internal fun shouldPostDeduplicated(
        dedupeKey: String,
        nowMillis: Long = System.currentTimeMillis(),
        windowMillis: Long = 24L * 60L * 60L * 1000L
    ): Boolean {
        val prev = postedDedupeTimestamps[dedupeKey]
        if (prev != null && (nowMillis - prev) < windowMillis) {
            return false
        }
        if (postedDedupeTimestamps.size > 500) {
            val cutoff = nowMillis - windowMillis
            postedDedupeTimestamps.entries.removeIf { it.value < cutoff }
        }
        postedDedupeTimestamps[dedupeKey] = nowMillis
        return true
    }

    internal fun clearDedupeCacheForTesting() {
        postedDedupeTimestamps.clear()
    }

    fun resolveSignalDirection(rawDirection: String?): SignalDirection {
        val norm = rawDirection?.trim()?.uppercase().orEmpty()
        if (norm.isBlank() ||
            norm == "NEUTRAL" ||
            norm == "NO_TRADE" ||
            norm == "NO TRADE" ||
            norm == "NONE" ||
            norm == "WAIT"
        ) {
            return SignalDirection.NEUTRAL
        }
        return when {
            norm == "STRONG_LONG" || norm == "CONFIRMED_LONG" || norm == "S.LONG" -> SignalDirection.STRONG_LONG
            norm == "STRONG_SHORT" || norm == "CONFIRMED_SHORT" || norm == "S.SHORT" -> SignalDirection.STRONG_SHORT
            norm == "LONG" || norm == "BULLISH" || norm == "BULLISH_REVERSAL" || norm == "BUY" ||
                norm.contains("BULLISH") || norm.contains("LONG") -> SignalDirection.LONG
            norm == "SHORT" || norm == "BEARISH" || norm == "BEARISH_REVERSAL" || norm == "SELL" ||
                norm.contains("BEARISH") || norm.contains("SHORT") -> SignalDirection.SHORT
            else -> SignalDirection.NEUTRAL
        }
    }

    fun resolveToneForDirection(direction: SignalDirection): NotificationTone = when (direction) {
        SignalDirection.STRONG_LONG, SignalDirection.LONG -> NotificationTone.BULLISH
        SignalDirection.STRONG_SHORT, SignalDirection.SHORT -> NotificationTone.BEARISH
        SignalDirection.NEUTRAL -> NotificationTone.NEUTRAL
    }

    fun resolveToneForSignal(event: TriggeredAlertEvent): NotificationTone =
        resolveToneForDirection(resolveSignalDirection(event.directionName))

    fun resolveToneForTradeEvent(event: TradeNotificationEvent): NotificationTone = when (event.alertType) {
        TradeAlertType.CONNECTION_LOST,
        TradeAlertType.TRACKING_RESTORED,
        TradeAlertType.CLOUD_SCANNER_STATUS -> NotificationTone.NEUTRAL
        TradeAlertType.REVERSAL_WARNING -> when (event.direction) {
            TradeDirection.LONG -> NotificationTone.BEARISH
            TradeDirection.SHORT -> NotificationTone.BULLISH
        }
        else -> when (event.direction) {
            TradeDirection.LONG -> NotificationTone.BULLISH
            TradeDirection.SHORT -> NotificationTone.BEARISH
        }
    }

    fun resolveToneForFcm(payload: FcmPushPayload): NotificationTone =
        resolveToneForDirection(resolveSignalDirection(payload.directionName))

    fun resolveAccentColorForSignal(event: TriggeredAlertEvent): Int =
        resolveToneForSignal(event).colorInt

    fun resolveAccentColorForTradeEvent(event: TradeNotificationEvent): Int =
        resolveToneForTradeEvent(event).colorInt

    fun resolveAccentColorForFcm(payload: FcmPushPayload): Int =
        resolveToneForFcm(payload).colorInt

    suspend fun prefetchCoinIcon(context: Context, symbol: String?, explicitUrl: String? = null) {
        FuturesCoinLogoMapper.prefetchCoinIcon(context, symbol, explicitUrl)
    }

    /**
     * Builds the FuturePlus Blue (#135BEC) + crisp White 4-candlestick app brand badge bitmap
     * used for system notification left identity / monitor / multi-signal large icon.
     */
    fun createAppLogoLargeIcon(context: Context): Bitmap? {
        appLogoLargeIconCache?.takeIf { !it.isRecycled }?.let { return it }
        return runCatching {
            val sizePx = LARGE_ICON_SIZE_PX
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.TRANSPARENT)
            val canvas = Canvas(bitmap)

            val cornerRadius = sizePx * 0.24f
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, sizePx.toFloat(), sizePx.toFloat(),
                    COLOR_FUTUREPLUS_BLUE,
                    COLOR_FUTUREPLUS_BLUE_DARK,
                    Shader.TileMode.CLAMP
                )
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(
                RectF(4f, 4f, sizePx - 4f, sizePx - 4f),
                cornerRadius,
                cornerRadius,
                bgPaint
            )

            val foreground = ContextCompat.getDrawable(context, R.drawable.ic_launcher_logo_foreground)?.mutate()
                ?: ContextCompat.getDrawable(context, R.drawable.ic_notification)?.mutate()
            if (foreground != null) {
                val inset = (sizePx * 0.16f).toInt()
                foreground.setBounds(inset, inset, sizePx - inset, sizePx - inset)
                foreground.colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
                foreground.draw(canvas)
            }
            appLogoLargeIconCache = bitmap
            bitmap
        }.getOrNull()
    }

    /**
     * Returns a clean transparent coin logo bitmap WITHOUT any red/green square or circular backdrop.
     */
    fun createCoinLargeIcon(
        context: Context,
        symbol: String?,
        tone: NotificationTone = NotificationTone.NEUTRAL,
        explicitUrl: String? = null
    ): Bitmap? {
        val cleanSymbol = symbol?.trim().orEmpty()
        val baseCoin = FuturesCoinLogoMapper.extractBaseCoinSymbol(cleanSymbol)
        if (baseCoin.isBlank()) {
            return createAppLogoLargeIcon(context)
        }
        return runCatching {
            FuturesCoinLogoMapper.resolveTransparentCoinBitmapOrNeutralFallback(
                context = context,
                symbol = cleanSymbol,
                sizePx = 96,
                explicitUrl = explicitUrl
            )
        }.getOrNull()
    }

    fun createDirectionLargeIcon(context: Context, tone: NotificationTone): Bitmap? {
        largeIconCache[tone]?.takeIf { !it.isRecycled }?.let { return it }
        return runCatching {
            val sizePx = LARGE_ICON_SIZE_PX
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.TRANSPARENT)
            val canvas = Canvas(bitmap)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tone.colorInt
                style = Paint.Style.FILL
            }
            canvas.drawCircle(sizePx / 2f, sizePx / 2f, sizePx * 0.46f, bgPaint)

            val logoDrawable = ContextCompat.getDrawable(context, R.drawable.ic_notification)?.mutate()
            if (logoDrawable != null) {
                val inset = 24
                logoDrawable.setBounds(inset, inset, sizePx - inset, sizePx - inset)
                logoDrawable.colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
                logoDrawable.draw(canvas)
            }
            largeIconCache[tone] = bitmap
            bitmap
        }.getOrNull()
    }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return

            val channels = listOf(
                NotificationChannel(
                    CHANNEL_SIGNALS_ID,
                    context.getString(R.string.channel_signals_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.channel_signals_desc)
                    enableVibration(true)
                    enableLights(true)
                    lightColor = COLOR_FUTUREPLUS_BLUE
                },
                NotificationChannel(
                    CHANNEL_MONITOR_ID,
                    context.getString(R.string.channel_monitor_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.channel_monitor_desc)
                    setShowBadge(false)
                },
                NotificationChannel(
                    CHANNEL_TRADE_TRACKER_ID,
                    context.getString(R.string.channel_trade_tracker_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.channel_trade_tracker_desc)
                    enableVibration(true)
                    enableLights(true)
                    lightColor = COLOR_FUTUREPLUS_BLUE
                },
                NotificationChannel(
                    CHANNEL_FCM_PUSH_ID,
                    context.getString(R.string.channel_fcm_push_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.channel_fcm_push_desc)
                    enableVibration(true)
                    enableLights(true)
                    lightColor = COLOR_FUTUREPLUS_BLUE
                },
                NotificationChannel(
                    CHANNEL_PRIORITY_HIGH,
                    context.getString(R.string.channel_priority_high_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.channel_priority_high_desc)
                    enableVibration(true)
                    enableLights(true)
                    lightColor = COLOR_FUTUREPLUS_BLUE
                },
                NotificationChannel(
                    CHANNEL_PRIORITY_MEDIUM,
                    context.getString(R.string.channel_priority_medium_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = context.getString(R.string.channel_priority_medium_desc)
                    enableVibration(true)
                },
                NotificationChannel(
                    CHANNEL_PRIORITY_LOW,
                    context.getString(R.string.channel_priority_low_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.channel_priority_low_desc)
                    setShowBadge(false)
                }
            )
            manager.createNotificationChannels(channels)
        }
    }

    fun resolveChannelForPriority(
        priority: NotificationEventPriority,
        fallbackChannel: String
    ): String = when (priority) {
        NotificationEventPriority.HIGH -> fallbackChannel
        NotificationEventPriority.MEDIUM -> CHANNEL_PRIORITY_MEDIUM
        NotificationEventPriority.LOW -> CHANNEL_PRIORITY_LOW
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
        val directionName = (
            data["direction"]
                ?: data["signal_direction"]
                ?: data["signalDirection"]
                ?: data["reversal_direction"]
                ?: data["reversalDirection"]
                ?: data["trade_direction"]
                ?: data["tradeDirection"]
                ?: data["decision"]
            )?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
        val tradeId = (data["trade_id"] ?: data["tradeId"])?.trim()?.takeIf { it.isNotBlank() }
        val eventType = (data["event_type"] ?: data["outbox_event_type"] ?: data["type"] ?: data["alert_type"])
            ?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
        val eventVersion = (data["event_version"] ?: data["signal_version"])?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val rawChannelOrType = (data["channel"] ?: data["type"] ?: data["alert_type"]).orEmpty().trim().uppercase()

        val priority = when (data["priority"]?.trim()?.uppercase()) {
            "LOW" -> NotificationEventPriority.LOW
            "MEDIUM" -> NotificationEventPriority.MEDIUM
            "HIGH" -> NotificationEventPriority.HIGH
            else -> when {
                rawChannelOrType.contains("APPROACHING") ||
                    rawChannelOrType.contains("TRAILING") ||
                    rawChannelOrType.contains("BREAK_EVEN_RECOMMENDED") -> NotificationEventPriority.MEDIUM
                rawChannelOrType.contains("SCANNER_STATUS") ||
                    rawChannelOrType.contains("WATCHING") -> NotificationEventPriority.LOW
                else -> NotificationEventPriority.HIGH
            }
        }

        val channelId = when {
            rawChannelOrType == CHANNEL_TRADE_TRACKER_ID.uppercase() ||
                tradeId != null ||
                rawChannelOrType.contains("TP1") ||
                rawChannelOrType.contains("TP2") ||
                rawChannelOrType.contains("TP3") ||
                rawChannelOrType.contains("STOP_LOSS") ||
                rawChannelOrType.contains("BREAK_EVEN") ||
                rawChannelOrType.contains("TRAILING") ||
                rawChannelOrType.contains("TRADE_ENTRY") ||
                rawChannelOrType.contains("TRADE") -> CHANNEL_TRADE_TRACKER_ID
            rawChannelOrType == CHANNEL_SIGNALS_ID.uppercase() ||
                rawChannelOrType.contains("SIGNAL") ||
                rawChannelOrType.contains("REVERSAL") ||
                directionName != null -> CHANNEL_SIGNALS_ID
            else -> CHANNEL_FCM_PUSH_ID
        }

        val destinationTab = (data["tab"] ?: data["destination"])?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
            ?: when {
                tradeId != null -> "TRADES"
                symbol != null -> "CHART"
                else -> "ALERTS"
            }

        val triggerPrice = data["entry_price"]?.toDoubleOrNull()
            ?: data["price"]?.toDoubleOrNull()
            ?: data["triggerPrice"]?.toDoubleOrNull()
        val stopLoss = data["stop_loss"]?.toDoubleOrNull()
            ?: data["sl"]?.toDoubleOrNull()
            ?: data["stopLoss"]?.toDoubleOrNull()
        val tp1 = data["tp1"]?.toDoubleOrNull() ?: data["takeProfit1"]?.toDoubleOrNull()
        val tp2 = data["tp2"]?.toDoubleOrNull() ?: data["takeProfit2"]?.toDoubleOrNull()
        val tp3 = data["tp3"]?.toDoubleOrNull() ?: data["takeProfit3"]?.toDoubleOrNull()
        val confidencePct = data["confidence"]?.toIntOrNull()
        val signalReason = data["signal_reason"]?.trim()?.takeIf { it.isNotBlank() }
        val aiDecision = data["ai_decision"]?.trim()?.takeIf { it.isNotBlank() }
        val aiStatus = data["ai_status"]?.trim()?.takeIf { it.isNotBlank() }
        val aiEntryTiming = data["ai_entry_timing"]?.trim()?.takeIf { it.isNotBlank() }
        val aiTrendMaturity = data["ai_trend_maturity"]?.trim()?.takeIf { it.isNotBlank() }
        val aiReversalRisk = data["ai_reversal_risk"]?.trim()?.takeIf { it.isNotBlank() }

        val resolvedDir = resolveSignalDirection(directionName)
        val dirShort = when (resolvedDir) {
            SignalDirection.LONG, SignalDirection.STRONG_LONG -> "LONG"
            SignalDirection.SHORT, SignalDirection.STRONG_SHORT -> "SHORT"
            SignalDirection.NEUTRAL -> null
        }

        val title = (data["title"] ?: notificationTitle)?.takeIf { it.isNotBlank() }
            ?: if (symbol != null) {
                buildString {
                    append(symbol)
                    if (!timeframeCode.isNullOrBlank()) append(" ($timeframeCode)")
                    if (dirShort != null) append(" • $dirShort")
                    if (!aiStatus.isNullOrBlank() && aiStatus.equals("AI APPROVED", ignoreCase = true)) {
                        append(" • AI")
                    }
                }
            } else {
                "FuturesPulse Alert"
            }

        val body = (data["body"] ?: data["message"] ?: notificationBody)?.takeIf { it.isNotBlank() }
            ?: buildString {
                val metrics = buildList {
                    triggerPrice?.let { add("Entry ${formatPrice(it)}") }
                    confidencePct?.let { add("Score $it/100") }
                    tp1?.let { add("TP1 ${formatPrice(it)}") }
                    stopLoss?.let { add("SL ${formatPrice(it)}") }
                    if (!aiEntryTiming.isNullOrBlank()) add("Timing $aiEntryTiming")
                    if (!aiReversalRisk.isNullOrBlank()) add("RevRisk $aiReversalRisk")
                }
                if (metrics.isNotEmpty()) {
                    append(metrics.joinToString(" • "))
                    if (!signalReason.isNullOrBlank()) {
                        append(" | ")
                        append(signalReason.take(90))
                    }
                } else {
                    append("Open FuturesPulse to inspect the latest market alert.")
                }
            }

        return FcmPushPayload(
            title = title,
            body = body,
            channelId = channelId,
            symbol = symbol,
            timeframeCode = timeframeCode,
            destinationTab = destinationTab,
            tradeId = tradeId,
            directionName = directionName,
            triggerPrice = triggerPrice,
            stopLoss = stopLoss,
            tp1 = tp1,
            signalId = data["signal_id"]?.trim()?.takeIf { it.isNotBlank() },
            outboxEventId = data["event_id"]?.trim()?.takeIf { it.isNotBlank() },
            entryZoneLow = data["entry_zone_low"]?.toDoubleOrNull(),
            entryZoneHigh = data["entry_zone_high"]?.toDoubleOrNull(),
            tp2 = tp2,
            tp3 = tp3,
            confidencePct = confidencePct,
            signalQuality = data["signal_quality"]?.trim()?.takeIf { it.isNotBlank() },
            regime = data["regime"]?.trim()?.takeIf { it.isNotBlank() },
            signalReason = signalReason,
            invalidationCondition = data["invalidation_condition"]?.trim()?.takeIf { it.isNotBlank() },
            scoreSummary = data["score_summary"]?.trim()?.takeIf { it.isNotBlank() },
            candleConfirmationTimeMs = data["candle_confirmation_time_ms"]?.toLongOrNull(),
            expiresAtMs = data["expires_at_ms"]?.toLongOrNull(),
            aiDecision = aiDecision,
            aiStatus = aiStatus,
            aiEntryTiming = aiEntryTiming,
            aiTrendMaturity = aiTrendMaturity,
            aiReversalRisk = aiReversalRisk,
            eventType = eventType,
            eventVersion = eventVersion,
            exchange = data["exchange"]?.trim()?.takeIf { it.isNotBlank() } ?: "Bybit",
            marketCategory = data["market_category"]?.trim()?.takeIf { it.isNotBlank() } ?: "Futures Perpetual",
            priority = priority,
            coinImageUrl = data["coin_image_url"]?.trim()?.takeIf { it.startsWith("http") }
        )
    }

    fun postFcmPushNotification(context: Context, payload: FcmPushPayload): Boolean {
        if (!areNotificationsAllowed(context)) return false
        if (payload.signalId != null && !payload.isTradeEligible()) return false
        val dedupeKey = payload.compositeDedupeKey()
        if (!shouldPostDeduplicated(dedupeKey)) {
            Log.d(TAG, "Deduplicated duplicate FCM notification key=$dedupeKey")
            return false
        }
        ensureChannels(context)

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            payload.symbol?.let { putExtra(EXTRA_NAVIGATE_SYMBOL, it) }
            payload.timeframeCode?.let { putExtra(EXTRA_NAVIGATE_TIMEFRAME, it) }
            payload.destinationTab?.let { putExtra(EXTRA_NAVIGATE_TAB, it) }
            payload.tradeId?.let { putExtra(EXTRA_NAVIGATE_TRADE_ID, it) }
            payload.signalId?.let { putExtra(EXTRA_NAVIGATE_SIGNAL_ID, it) }
            payload.outboxEventId?.let { putExtra(EXTRA_OUTBOX_EVENT_ID, it) }
            payload.eventType?.let { putExtra(EXTRA_EVENT_TYPE, it) }
            putExtra(EXTRA_EVENT_VERSION, payload.eventVersion)
            putExtra(EXTRA_EXCHANGE, payload.exchange)
            putExtra(EXTRA_MARKET_CATEGORY, payload.marketCategory)
            payload.directionName?.let { putExtra(EXTRA_SIDE, it) }
            payload.triggerPrice?.let { putExtra(EXTRA_ENTRY_PRICE, it) }
            payload.stopLoss?.let { putExtra(EXTRA_STOP_LOSS, it) }
            payload.tp1?.let { putExtra(EXTRA_TP1, it) }
            payload.tp2?.let { putExtra(EXTRA_TP2, it) }
            payload.tp3?.let { putExtra(EXTRA_TP3, it) }
            payload.expiresAtMs?.let { putExtra(EXTRA_EXPIRES_AT_MS, it) }
            payload.candleConfirmationTimeMs?.let { putExtra(EXTRA_CANDLE_CONFIRMATION_MS, it) }
            payload.confidencePct?.let { putExtra(EXTRA_CONFIDENCE_PCT, it) }
        }

        val groupEntityKey = payload.signalId ?: payload.tradeId ?: payload.symbol ?: payload.title
        val stableGroupId = "${groupEntityKey}_${payload.channelId}"
        val requestCode = stableGroupId.hashCode()
        val pendingIntent = PendingIntent.getActivity(
            context,
            requestCode,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val tone = resolveToneForFcm(payload)
        val badgeLabel = when (tone) {
            NotificationTone.BULLISH -> "LONG"
            NotificationTone.BEARISH -> "SHORT"
            NotificationTone.NEUTRAL -> "INFO"
        }
        val metricLeft = payload.triggerPrice?.let { "Entry ${formatPrice(it)}" }
        val metricCenter = payload.stopLoss?.let { "SL ${formatPrice(it)}" }
        val metricRight = payload.tp1?.let { "TP1 ${formatPrice(it)}" }
        val subtitle = buildString {
            append(payload.exchange)
            append(" • ")
            append(payload.marketCategory)
            payload.timeframeCode?.let { append(" • $it") }
            if (payload.eventVersion > 1) append(" • v${payload.eventVersion}")
        }
        val footer = buildList {
            payload.confidencePct?.let { add("Score $it/100") }
            payload.aiStatus?.takeIf { it.isNotBlank() }?.let { add(it) }
            payload.regime?.takeIf { it.isNotBlank() }?.let { add(it) }
        }.joinToString(" • ").takeIf { it.isNotBlank() }

        val notification = buildBrandedTradeNotification(
            context = context,
            channelId = payload.channelId,
            priority = payload.priority,
            category = NotificationCompat.CATEGORY_MESSAGE,
            symbol = payload.symbol,
            explicitCoinUrl = payload.coinImageUrl,
            tone = tone,
            title = payload.title,
            subtitle = subtitle,
            body = payload.body,
            badgeLabel = badgeLabel,
            statusBadge = payload.eventType?.replace('_', ' ')?.take(18),
            metricLeft = metricLeft,
            metricCenter = metricCenter,
            metricRight = metricRight,
            footer = footer,
            groupKey = "futureplus_group_$groupEntityKey",
            pendingIntent = pendingIntent
        )

        // Deterministic notification ID enables clean in-place updates instead of spamming duplicates
        val notifId = deterministicNotificationId(groupEntityKey, payload.channelId)
        return notifySafely(context, notifId, notification)
    }

    fun postSignalAlert(context: Context, event: TriggeredAlertEvent): Boolean {
        if (!areNotificationsAllowed(context)) return false
        val dedupeKey = computeDedupeKey(
            entityId = event.signalId ?: event.id,
            eventType = event.eventType ?: event.alertCategory.name,
            eventVersion = event.eventVersion
        )
        if (!shouldPostDeduplicated(dedupeKey)) {
            Log.d(TAG, "Deduplicated duplicate signal alert key=$dedupeKey")
            return false
        }
        ensureChannels(context)

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_NAVIGATE_SYMBOL, event.symbol)
            putExtra(EXTRA_NAVIGATE_TIMEFRAME, event.timeframeCode)
            putExtra(EXTRA_NAVIGATE_TAB, "CHART")
            event.signalId?.let { putExtra(EXTRA_NAVIGATE_SIGNAL_ID, it) }
            event.outboxEventId?.let { putExtra(EXTRA_OUTBOX_EVENT_ID, it) }
            putExtra(EXTRA_MARKET_CATEGORY, event.marketCategory)
            putExtra(EXTRA_EXCHANGE, event.exchange)
            event.eventType?.let { putExtra(EXTRA_EVENT_TYPE, it) }
            putExtra(EXTRA_EVENT_VERSION, event.eventVersion)
            putExtra(EXTRA_SIDE, event.directionName)
            putExtra(EXTRA_ENTRY_PRICE, event.triggerPrice)
            putExtra(EXTRA_STOP_LOSS, event.stopLoss)
            putExtra(EXTRA_TP1, event.takeProfit1)
            event.takeProfit2?.let { putExtra(EXTRA_TP2, it) }
            event.takeProfit3?.let { putExtra(EXTRA_TP3, it) }
            event.expiresAtMillis?.let { putExtra(EXTRA_EXPIRES_AT_MS, it) }
            putExtra(EXTRA_CANDLE_CONFIRMATION_MS, event.triggeredAtMillis)
            putExtra(EXTRA_CONFIDENCE_PCT, event.confidencePct)
        }
        val groupKey = "${event.symbol}_${event.timeframeCode}_${event.signalId ?: event.id}"
        val pendingIntent = PendingIntent.getActivity(
            context,
            groupKey.hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val tone = resolveToneForSignal(event)
        val badgeLabel = when (tone) {
            NotificationTone.BULLISH -> "LONG"
            NotificationTone.BEARISH -> "SHORT"
            NotificationTone.NEUTRAL -> "NEUTRAL"
        }
        val metricLeft = if (event.triggerPrice > 0.0) "Entry ${formatPrice(event.triggerPrice)}" else null
        val metricCenter = if (event.stopLoss > 0.0) "SL ${formatPrice(event.stopLoss)}" else null
        val metricRight = if (event.takeProfit1 > 0.0) "TP1 ${formatPrice(event.takeProfit1)}" else null
        val subtitle = "${event.exchange} • ${event.marketCategory} • ${event.timeframeCode.uppercase(Locale.US)}"
        val footer = buildList {
            if (event.confidencePct > 0) add("Confidence ${event.confidencePct}%")
            event.scoreSummary?.takeIf { it.isNotBlank() }?.let { add(it.take(40)) }
        }.joinToString(" • ").takeIf { it.isNotBlank() }

        val notification = buildBrandedTradeNotification(
            context = context,
            channelId = CHANNEL_SIGNALS_ID,
            priority = NotificationEventPriority.HIGH,
            category = NotificationCompat.CATEGORY_ALARM,
            symbol = event.symbol,
            explicitCoinUrl = event.coinImageUrl,
            tone = tone,
            title = event.title,
            subtitle = subtitle,
            body = event.message,
            badgeLabel = badgeLabel,
            statusBadge = event.alertCategory.label.uppercase(Locale.US),
            metricLeft = metricLeft,
            metricCenter = metricCenter,
            metricRight = metricRight,
            footer = footer,
            groupKey = "futureplus_signal_${event.symbol}",
            pendingIntent = pendingIntent
        )

        val notifId = deterministicNotificationId(groupKey, CHANNEL_SIGNALS_ID)
        return notifySafely(context, notifId, notification)
    }

    fun postMissedSignalsRecoveryNotification(
        context: Context,
        signals: List<CloudTradingSignalDto>
    ): Boolean {
        if (signals.isEmpty() || !areNotificationsAllowed(context)) return false
        ensureChannels(context)

        if (signals.size == 1) {
            val sig = signals.first()
            val dir = sig.resolvedDirection()
            val dirShort = if (dir == SignalDirection.LONG || dir == SignalDirection.STRONG_LONG) "LONG" else "SHORT"
            val tapIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_NAVIGATE_SYMBOL, sig.symbol)
                putExtra(EXTRA_NAVIGATE_TIMEFRAME, sig.entryTimeframe)
                putExtra(EXTRA_NAVIGATE_TAB, "CHART")
                putExtra(EXTRA_NAVIGATE_SIGNAL_ID, sig.signalId)
                sig.outboxEventId?.let { putExtra(EXTRA_OUTBOX_EVENT_ID, it) }
                putExtra(EXTRA_SIDE, sig.direction)
                putExtra(EXTRA_ENTRY_PRICE, sig.entryPrice)
                putExtra(EXTRA_STOP_LOSS, sig.stopLoss)
                putExtra(EXTRA_TP1, sig.tp1)
                putExtra(EXTRA_TP2, sig.tp2)
                putExtra(EXTRA_TP3, sig.tp3)
                if (sig.expiresAtMs > 0L) putExtra(EXTRA_EXPIRES_AT_MS, sig.expiresAtMs)
                if (sig.candleConfirmationTimeMs > 0L) putExtra(EXTRA_CANDLE_CONFIRMATION_MS, sig.candleConfirmationTimeMs)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                ("missed_${sig.signalId}").hashCode(),
                tapIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val tone = resolveToneForDirection(dir)
            val title = "Synced Cloud Signal: ${sig.symbol} (${sig.entryTimeframe})"
            val body = "Entry ${formatPrice(sig.entryPrice)} • Score ${sig.confidenceScore}/100 • TP1 ${formatPrice(sig.tp1)} • SL ${formatPrice(sig.stopLoss)}"
            val notification = buildBrandedTradeNotification(
                context = context,
                channelId = CHANNEL_FCM_PUSH_ID,
                priority = NotificationEventPriority.MEDIUM,
                category = NotificationCompat.CATEGORY_STATUS,
                symbol = sig.symbol,
                explicitCoinUrl = null,
                tone = tone,
                title = title,
                subtitle = "Cloud MTF Recovery • ${sig.entryTimeframe}",
                body = body,
                badgeLabel = dirShort,
                statusBadge = "SYNCED",
                metricLeft = "Entry ${formatPrice(sig.entryPrice)}",
                metricCenter = "SL ${formatPrice(sig.stopLoss)}",
                metricRight = "TP1 ${formatPrice(sig.tp1)}",
                footer = "Score ${sig.confidenceScore}/100",
                groupKey = "futureplus_signal_${sig.symbol}",
                pendingIntent = pendingIntent
            )
            return notifySafely(context, deterministicNotificationId(sig.signalId, "MISSED_SINGLE"), notification)
        }

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_NAVIGATE_TAB, "ALERTS")
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            8802,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val inbox = NotificationCompat.InboxStyle()
            .setBigContentTitle("${signals.size} Missed Cloud Signals Synced")
        signals.take(5).forEach { sig ->
            val dir = sig.resolvedDirection()
            val dirShort = if (dir == SignalDirection.LONG || dir == SignalDirection.STRONG_LONG) "LONG" else "SHORT"
            inbox.addLine("$dirShort ${sig.symbol} (${sig.entryTimeframe}) • Entry ${formatPrice(sig.entryPrice)} • ${sig.confidenceScore}/100")
        }
        if (signals.size > 5) {
            inbox.setSummaryText("+${signals.size - 5} more synced to Alerts History")
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_FCM_PUSH_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(COLOR_FUTUREPLUS_BLUE)
            .setContentTitle("${signals.size} Missed Cloud Signals Synced")
            .setContentText("Tap to inspect synced canonical signals & levels")
            .setStyle(inbox)
            .setNumber(signals.size)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
        createAppLogoLargeIcon(context)?.let { builder.setLargeIcon(it) }
        return notifySafely(context, 880200, builder.build())
    }

    fun postTradeAlert(
        context: Context,
        event: TradeNotificationEvent
    ): Boolean {
        if (!areNotificationsAllowed(context)) return false
        event.finalSummary?.let { summary ->
            return postVerifiedFinalTradeSummary(context, summary)
        }

        val dedupeKey = computeDedupeKey(
            entityId = event.tradeId,
            eventType = event.alertType.name,
            eventVersion = event.eventVersion
        )
        if (!shouldPostDeduplicated(dedupeKey)) {
            Log.d(TAG, "Deduplicated duplicate trade alert key=$dedupeKey")
            return false
        }
        ensureChannels(context)

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_NAVIGATE_SYMBOL, event.symbol)
            putExtra(EXTRA_NAVIGATE_TIMEFRAME, event.timeframeCode)
            putExtra(EXTRA_NAVIGATE_TRADE_ID, event.tradeId)
            putExtra(EXTRA_POSITION_ID, event.tradeId)
            putExtra(EXTRA_SIDE, event.direction.name)
            putExtra(EXTRA_ENTRY_PRICE, event.triggerPrice)
            putExtra(EXTRA_STOP_LOSS, event.stopLoss)
            putExtra(EXTRA_TP1, event.tp1)
            putExtra(EXTRA_EVENT_TYPE, event.alertType.name)
            putExtra(EXTRA_EVENT_VERSION, event.eventVersion)
            putExtra(EXTRA_MARKET_CATEGORY, "Futures Perpetual")
            putExtra(EXTRA_NAVIGATE_TAB, "TRADES")
        }
        val uniqueKey = "${event.tradeId}_${event.symbol}_${event.direction.name}_${event.timeframeCode}_${event.alertType.name}"
        val pendingIntent = PendingIntent.getActivity(
            context,
            uniqueKey.hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val tone = resolveToneForTradeEvent(event)
        val badgeLabel = when {
            event.alertType == TradeAlertType.CONNECTION_LOST -> "FEED LOST"
            event.alertType == TradeAlertType.TRACKING_RESTORED -> "RESTORED"
            event.alertType == TradeAlertType.CLOUD_SCANNER_STATUS -> "SCANNER"
            event.direction == TradeDirection.LONG -> "LONG"
            else -> "SHORT"
        }
        val metricLeft = if (event.triggerPrice > 0.0) "Price ${formatPrice(event.triggerPrice)}" else null
        val metricCenter = if (event.stopLoss > 0.0) "SL ${formatPrice(event.stopLoss)}" else null
        val metricRight = if (event.tp1 > 0.0) "TP1 ${formatPrice(event.tp1)}" else null
        val footer = buildList {
            event.priceSource?.let { add("Source: ${it.label}") }
            if (event.isEstimatedPnl) add("Tracking Only (Estimated)")
        }.joinToString(" • ").takeIf { it.isNotBlank() }

        val targetChannel = resolveChannelForPriority(event.priority, CHANNEL_TRADE_TRACKER_ID)
        val notification = buildBrandedTradeNotification(
            context = context,
            channelId = targetChannel,
            priority = event.priority,
            category = NotificationCompat.CATEGORY_ALARM,
            symbol = event.symbol,
            explicitCoinUrl = null,
            tone = tone,
            title = event.title,
            subtitle = "Bybit Linear • ${event.timeframeCode.uppercase(Locale.US)} • ${event.alertType.label}",
            body = event.message,
            badgeLabel = badgeLabel,
            statusBadge = event.alertType.label.uppercase(Locale.US).take(18),
            metricLeft = metricLeft,
            metricCenter = metricCenter,
            metricRight = metricRight,
            footer = footer,
            groupKey = "futureplus_trade_${event.tradeId}",
            pendingIntent = pendingIntent
        )

        val notifId = deterministicNotificationId(uniqueKey, targetChannel)
        return notifySafely(context, notifId, notification)
    }

    /**
     * Posts a Verified Final Trade Summary ONLY after verified closed/zero-remaining quantity state.
     * Never misreports unrealized estimates as realized PnL.
     */
    fun postVerifiedFinalTradeSummary(
        context: Context,
        summary: VerifiedFinalTradeSummary
    ): Boolean {
        if (!areNotificationsAllowed(context)) return false
        val dedupeKey = computeDedupeKey(summary.tradeId, TradeAlertType.FINAL_TRADE_SUMMARY.name, 1)
        if (!shouldPostDeduplicated(dedupeKey)) {
            return false
        }
        ensureChannels(context)

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_NAVIGATE_SYMBOL, summary.symbol)
            putExtra(EXTRA_NAVIGATE_TIMEFRAME, summary.timeframeCode)
            putExtra(EXTRA_NAVIGATE_TRADE_ID, summary.tradeId)
            summary.signalId?.let { putExtra(EXTRA_NAVIGATE_SIGNAL_ID, it) }
            putExtra(EXTRA_SIDE, summary.direction.name)
            putExtra(EXTRA_EVENT_TYPE, TradeAlertType.FINAL_TRADE_SUMMARY.name)
            putExtra(EXTRA_NAVIGATE_TAB, "TRADES")
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            ("summary_${summary.tradeId}").hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val tone = if (summary.direction == TradeDirection.LONG) NotificationTone.BULLISH else NotificationTone.BEARISH
        val netText = formatSignedUsd(summary.netRealizedPnlUsd)
        val roiText = formatSignedPct(summary.roiPct)
        val durationText = formatDuration(summary.durationMillis)
        val title = "${summary.symbol} Closed • Net $netText ($roiText)"
        val body = "Entry ${formatPrice(summary.entryPrice)} → Avg Exit ${formatPrice(summary.averageExitPrice)} • Exit: ${summary.exitReason}"
        val footer = "Gross ${formatSignedUsd(summary.grossPnlUsd)} • Fees -${formatUsd(abs(summary.feesUsd))} • Funding ${formatSignedUsd(-summary.fundingUsd)} • ${summary.finalStatus}"

        val notification = buildBrandedTradeNotification(
            context = context,
            channelId = CHANNEL_TRADE_TRACKER_ID,
            priority = NotificationEventPriority.HIGH,
            category = NotificationCompat.CATEGORY_STATUS,
            symbol = summary.symbol,
            explicitCoinUrl = null,
            tone = tone,
            title = title,
            subtitle = "${if (summary.isExchangeVerified) "Bybit Verified Close" else "Closed Summary"} • ${summary.leverage}x • ${summary.timeframeCode.uppercase(Locale.US)}",
            body = body,
            badgeLabel = summary.direction.label,
            statusBadge = summary.finalStatus,
            metricLeft = "Net $netText",
            metricCenter = "ROI $roiText",
            metricRight = durationText,
            footer = footer,
            groupKey = "futureplus_trade_${summary.tradeId}",
            pendingIntent = pendingIntent
        )

        val notifId = deterministicNotificationId(summary.tradeId, TradeAlertType.FINAL_TRADE_SUMMARY.name)
        return notifySafely(context, notifId, notification)
    }

    internal fun buildBrandedTradeNotification(
        context: Context,
        channelId: String,
        priority: NotificationEventPriority,
        category: String,
        symbol: String?,
        explicitCoinUrl: String?,
        tone: NotificationTone,
        title: String,
        subtitle: String?,
        body: String,
        badgeLabel: String,
        statusBadge: String?,
        metricLeft: String?,
        metricCenter: String?,
        metricRight: String?,
        footer: String?,
        groupKey: String?,
        pendingIntent: PendingIntent
    ): Notification {
        val compatPriority = when (priority) {
            NotificationEventPriority.HIGH -> NotificationCompat.PRIORITY_HIGH
            NotificationEventPriority.MEDIUM -> NotificationCompat.PRIORITY_DEFAULT
            NotificationEventPriority.LOW -> NotificationCompat.PRIORITY_LOW
        }
        val coinBitmap = if (!symbol.isNullOrBlank()) {
            createCoinLargeIcon(context, symbol, tone, explicitCoinUrl)
        } else {
            null
        }
        val appLogo = createAppLogoLargeIcon(context)

        val expandedFallback = buildString {
            append(body)
            val metrics = listOfNotNull(metricLeft, metricCenter, metricRight).joinToString(" • ")
            if (metrics.isNotBlank()) {
                append("\n")
                append(metrics)
            }
            if (!footer.isNullOrBlank()) {
                append("\n")
                append(footer)
            }
        }

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(COLOR_FUTUREPLUS_BLUE)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(compatPriority)
            .setCategory(category)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        if (!groupKey.isNullOrBlank()) {
            builder.setGroup(groupKey)
        }
        if (appLogo != null) {
            builder.setLargeIcon(appLogo)
        } else if (coinBitmap != null) {
            builder.setLargeIcon(coinBitmap)
        }

        val customViewsApplied = runCatching {
            val badgeDrawableRes = when {
                badgeLabel == "LONG" -> R.drawable.bg_notif_badge_long
                badgeLabel == "SHORT" -> R.drawable.bg_notif_badge_short
                badgeLabel.contains("WARN", ignoreCase = true) ||
                    badgeLabel.contains("RISK", ignoreCase = true) ||
                    badgeLabel.contains("LOST", ignoreCase = true) -> R.drawable.bg_notif_badge_warning
                else -> R.drawable.bg_notif_badge_neutral
            }

            val collapsed = RemoteViews(context.packageName, R.layout.notification_trade_collapsed).apply {
                if (coinBitmap != null) {
                    setViewVisibility(R.id.notif_coin_icon, View.VISIBLE)
                    setImageViewBitmap(R.id.notif_coin_icon, coinBitmap)
                } else {
                    setViewVisibility(R.id.notif_coin_icon, View.GONE)
                }
                setTextViewText(R.id.notif_title, title)
                setTextViewText(R.id.notif_direction_badge, badgeLabel)
                setInt(R.id.notif_direction_badge, "setBackgroundResource", badgeDrawableRes)
                setTextViewText(R.id.notif_body, body)
            }

            val expanded = RemoteViews(context.packageName, R.layout.notification_trade_expanded).apply {
                if (coinBitmap != null) {
                    setViewVisibility(R.id.notif_coin_icon, View.VISIBLE)
                    setImageViewBitmap(R.id.notif_coin_icon, coinBitmap)
                } else {
                    setViewVisibility(R.id.notif_coin_icon, View.GONE)
                }
                setTextViewText(R.id.notif_title, title)
                setTextViewText(R.id.notif_direction_badge, badgeLabel)
                setInt(R.id.notif_direction_badge, "setBackgroundResource", badgeDrawableRes)

                if (!statusBadge.isNullOrBlank()) {
                    setViewVisibility(R.id.notif_status_badge, View.VISIBLE)
                    setTextViewText(R.id.notif_status_badge, statusBadge)
                } else {
                    setViewVisibility(R.id.notif_status_badge, View.GONE)
                }

                if (!subtitle.isNullOrBlank()) {
                    setViewVisibility(R.id.notif_subtitle, View.VISIBLE)
                    setTextViewText(R.id.notif_subtitle, subtitle)
                } else {
                    setViewVisibility(R.id.notif_subtitle, View.GONE)
                }

                setTextViewText(R.id.notif_body, body)

                val hasMetrics = !metricLeft.isNullOrBlank() || !metricCenter.isNullOrBlank() || !metricRight.isNullOrBlank()
                if (hasMetrics) {
                    setViewVisibility(R.id.notif_divider, View.VISIBLE)
                    setViewVisibility(R.id.notif_metrics_row, View.VISIBLE)
                    setTextViewText(R.id.notif_metric_left, metricLeft.orEmpty())
                    setTextViewText(R.id.notif_metric_center, metricCenter.orEmpty())
                    setTextViewText(R.id.notif_metric_right, metricRight.orEmpty())
                } else {
                    setViewVisibility(R.id.notif_divider, View.GONE)
                    setViewVisibility(R.id.notif_metrics_row, View.GONE)
                }

                if (!footer.isNullOrBlank()) {
                    setViewVisibility(R.id.notif_footer, View.VISIBLE)
                    setTextViewText(R.id.notif_footer, footer)
                } else {
                    setViewVisibility(R.id.notif_footer, View.GONE)
                }
            }

            builder
                .setStyle(NotificationCompat.DecoratedCustomViewStyle())
                .setCustomContentView(collapsed)
                .setCustomBigContentView(expanded)
            true
        }.getOrDefault(false)

        if (!customViewsApplied) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(expandedFallback))
        }

        return builder.build()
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

        val builder = NotificationCompat.Builder(context, CHANNEL_MONITOR_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(COLOR_FUTUREPLUS_BLUE)
            .setContentTitle(titleText)
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openPending)
            .addAction(0, "Stop Monitor", stopPending)
        createAppLogoLargeIcon(context)?.let {
            builder.setLargeIcon(it)
        }
        return builder.build()
    }

    fun deterministicNotificationId(entityKey: String, categoryKey: String): Int {
        val raw = "${entityKey.trim()}:${categoryKey.trim()}".hashCode() and 0x7FFFFFFF
        return if (raw == MONITOR_NOTIFICATION_ID || raw == 880200) raw + 17 else raw.coerceAtLeast(100)
    }

    private fun formatSignedUsd(usd: Double): String =
        "${if (usd >= 0.0) "+" else "-"}$${String.format(Locale.US, "%,.2f", abs(usd))}"

    private fun formatUsd(usd: Double): String =
        "$${String.format(Locale.US, "%,.2f", abs(usd))}"

    private fun formatSignedPct(pct: Double): String =
        "${if (pct >= 0.0) "+" else ""}${String.format(Locale.US, "%.2f", pct)}%"

    internal fun formatDuration(durationMillis: Long): String {
        val totalMinutes = (durationMillis / 60_000L).coerceAtLeast(0L)
        val days = totalMinutes / (24L * 60L)
        val hours = (totalMinutes % (24L * 60L)) / 60L
        val mins = totalMinutes % 60L
        return when {
            days > 0L -> "${days}d ${hours}h"
            hours > 0L -> "${hours}h ${mins}m"
            else -> "${mins.coerceAtLeast(1L)}m"
        }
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
