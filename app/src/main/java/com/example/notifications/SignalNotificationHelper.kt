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
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.model.CloudTradingSignalDto
import com.example.model.SignalDirection
import com.example.model.TradeAlertType
import com.example.model.TradeDirection
import com.example.model.TradeNotificationEvent
import com.example.model.TriggeredAlertEvent
import com.example.ui.components.buildCryptoIconFallbackUrls
import com.example.ui.components.extractBaseCoinSymbol
import com.example.ui.components.formatPrice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

object SignalNotificationHelper {

    private const val TAG = "SignalNotification"

    const val COLOR_APP_YELLOW: Int = 0xFFF0B90B.toInt()
    const val COLOR_BULLISH_GREEN: Int = 0xFF00A86B.toInt()
    const val COLOR_BEARISH_RED: Int = 0xFFF00018.toInt()
    const val COLOR_NEUTRAL_GRAY: Int = 0xFF6B7280.toInt()
    private const val COLOR_BADGE_BG: Int = 0xFF12161C.toInt()
    private const val COLOR_COIN_DISC_BG: Int = 0xFF1E2329.toInt()
    private const val COLOR_RING_BORDER: Int = 0xFF2B3139.toInt()
    private const val LARGE_ICON_SIZE_PX = 128

    private val FALLBACK_BADGE_COLORS = intArrayOf(
        0xFFF0B90B.toInt(),
        0xFF00D2FF.toInt(),
        0xFF0ECB81.toInt(),
        0xFF9D7BFF.toInt(),
        0xFFFF9F43.toInt()
    )

    const val CHANNEL_SIGNALS_ID = "futures_trading_signals"
    const val CHANNEL_MONITOR_ID = "futures_live_monitor"
    const val CHANNEL_TRADE_TRACKER_ID = "futures_trade_tracker"
    const val CHANNEL_FCM_PUSH_ID = "futures_fcm_push"
    const val MONITOR_NOTIFICATION_ID = 9001

    const val EXTRA_NAVIGATE_SYMBOL = "extra_navigate_symbol"
    const val EXTRA_NAVIGATE_TIMEFRAME = "extra_navigate_timeframe"
    const val EXTRA_NAVIGATE_TAB = "extra_navigate_tab"
    const val EXTRA_NAVIGATE_TRADE_ID = "extra_navigate_trade_id"
    const val EXTRA_NAVIGATE_SIGNAL_ID = "extra_navigate_signal_id"
    const val EXTRA_OUTBOX_EVENT_ID = "extra_outbox_event_id"
    const val EXTRA_MARKET_CATEGORY = "extra_market_category"
    const val EXTRA_POSITION_ID = "extra_position_id"
    const val EXTRA_SIDE = "extra_side"
    const val EXTRA_ENTRY_PRICE = "extra_entry_price"

    enum class NotificationTone(val colorInt: Int) {
        BULLISH(COLOR_BULLISH_GREEN),
        BEARISH(COLOR_BEARISH_RED),
        NEUTRAL(COLOR_NEUTRAL_GRAY)
    }

    private val rawCoinBitmapCache = ConcurrentHashMap<String, Bitmap>()
    private val largeIconCache = ConcurrentHashMap<NotificationTone, Bitmap>()
    @Volatile
    private var appLogoLargeIconCache: Bitmap? = null

    private val iconHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(1_000, TimeUnit.MILLISECONDS)
            .readTimeout(1_000, TimeUnit.MILLISECONDS)
            .callTimeout(1_200, TimeUnit.MILLISECONDS)
            .build()
    }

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
        val aiReversalRisk: String? = null
    ) {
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
        TradeAlertType.TRACKING_RESTORED -> NotificationTone.NEUTRAL
        TradeAlertType.REVERSAL_WARNING -> when (event.direction) {
            TradeDirection.LONG -> NotificationTone.BEARISH
            TradeDirection.SHORT -> NotificationTone.BULLISH
        }
        TradeAlertType.TRADE_ENTRY_CONFIRMED,
        TradeAlertType.TP1_APPROACHING,
        TradeAlertType.TP1_HIT,
        TradeAlertType.TP2_APPROACHING,
        TradeAlertType.TP2_HIT,
        TradeAlertType.TP3_APPROACHING,
        TradeAlertType.TP3_HIT,
        TradeAlertType.STOP_LOSS_APPROACHING,
        TradeAlertType.STOP_LOSS_HIT,
        TradeAlertType.BREAK_EVEN_TRIGGERED,
        TradeAlertType.TRAILING_SL_UPDATED,
        TradeAlertType.PROFIT_LOCK_ACTIVATED,
        TradeAlertType.PARTIAL_EXIT_CONFIRMED -> when (event.direction) {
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

    suspend fun prefetchCoinIcon(context: Context, symbol: String?) {
        val cleanSymbol = symbol?.trim().orEmpty()
        if (cleanSymbol.isBlank()) return
        val baseCoin = extractBaseCoinSymbol(cleanSymbol)
        if (baseCoin.isBlank()) return
        if (rawCoinBitmapCache[baseCoin]?.takeIf { !it.isRecycled } != null) return

        withTimeoutOrNull(2_000L) {
            withContext(Dispatchers.IO) {
                fetchAndCacheRawCoinBitmap(context.applicationContext ?: context, cleanSymbol)
            }
        }
    }

    private fun coinCacheFile(context: Context, baseCoin: String): File {
        val safeName = baseCoin.replace(Regex("[^A-Z0-9_-]"), "_")
        val dir = File(context.cacheDir, "notif_coin_icons")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$safeName.png")
    }

    private fun fetchAndCacheRawCoinBitmap(context: Context, symbol: String): Bitmap? {
        val baseCoin = extractBaseCoinSymbol(symbol)
        if (baseCoin.isBlank()) return null

        rawCoinBitmapCache[baseCoin]?.takeIf { !it.isRecycled }?.let { return it }

        val cacheFile = coinCacheFile(context, baseCoin)
        if (cacheFile.isFile && cacheFile.length() > 0L) {
            runCatching {
                BitmapFactory.decodeFile(cacheFile.absolutePath)
            }.getOrNull()?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }?.let { cached ->
                rawCoinBitmapCache[baseCoin] = cached
                return cached
            }
        }

        // Never execute network calls synchronously on the Android main thread.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return null
        }

        val urls = buildCryptoIconFallbackUrls(symbol)
        val startedAtMs = System.currentTimeMillis()
        for (url in urls) {
            if (System.currentTimeMillis() - startedAtMs >= 1_500L) break
            val decoded = runCatching {
                val req = Request.Builder().url(url).build()
                iconHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val bytes = resp.body?.bytes() ?: return@use null
                    if (bytes.isEmpty()) return@use null
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@use null
                    if (bmp.width <= 0 || bmp.height <= 0) return@use null
                    val normalized = if (bmp.width > 256 || bmp.height > 256) {
                        Bitmap.createScaledBitmap(bmp, 128, 128, true).also {
                            if (it !== bmp) bmp.recycle()
                        }
                    } else {
                        bmp
                    }
                    runCatching { cacheFile.writeBytes(bytes) }
                    normalized
                }
            }.getOrNull()
            if (decoded != null) {
                rawCoinBitmapCache[baseCoin] = decoded
                return decoded
            }
        }
        return null
    }

    fun createAppLogoLargeIcon(context: Context): Bitmap? {
        appLogoLargeIconCache?.takeIf { !it.isRecycled }?.let { return it }
        return runCatching {
            val sizePx = LARGE_ICON_SIZE_PX
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(COLOR_APP_YELLOW)
            val canvas = Canvas(bitmap)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_APP_YELLOW
                style = Paint.Style.FILL
            }
            canvas.drawRect(0f, 0f, sizePx.toFloat(), sizePx.toFloat(), bgPaint)

            val foreground = ContextCompat.getDrawable(context, R.drawable.ic_launcher_logo_foreground)?.mutate()
            if (foreground != null) {
                val inset = 16
                foreground.setBounds(inset, inset, sizePx - inset, sizePx - inset)
                foreground.draw(canvas)
            } else {
                val fallback = ContextCompat.getDrawable(context, R.drawable.ic_notification)?.mutate()
                if (fallback != null) {
                    val inset = 22
                    fallback.setBounds(inset, inset, sizePx - inset, sizePx - inset)
                    fallback.colorFilter = PorterDuffColorFilter(COLOR_BADGE_BG, PorterDuff.Mode.SRC_IN)
                    fallback.draw(canvas)
                }
            }
            appLogoLargeIconCache = bitmap
            bitmap
        }.getOrNull()
    }

    fun createCoinLargeIcon(
        context: Context,
        symbol: String?,
        tone: NotificationTone
    ): Bitmap? {
        val cleanSymbol = symbol?.trim().orEmpty()
        val baseCoin = extractBaseCoinSymbol(cleanSymbol)
        if (baseCoin.isBlank()) {
            return createAppLogoLargeIcon(context)
        }

        val rawCoinBitmap = fetchAndCacheRawCoinBitmap(context, cleanSymbol)
        return runCatching {
            val sizePx = LARGE_ICON_SIZE_PX
            val center = sizePx / 2f
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            // Outer border holds the signal/trade direction tone (Green/Red/Gray)
            bitmap.eraseColor(tone.colorInt)
            val canvas = Canvas(bitmap)

            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_BADGE_BG
                style = Paint.Style.FILL
            }
            canvas.drawCircle(center, center, 52f, bgPaint)

            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_RING_BORDER
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            canvas.drawCircle(center, center, 50f, ringPaint)

            if (rawCoinBitmap != null && !rawCoinBitmap.isRecycled) {
                val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = COLOR_COIN_DISC_BG
                    style = Paint.Style.FILL
                }
                canvas.drawCircle(center, center, 46f, discPaint)

                val clipPath = Path().apply {
                    addCircle(center, center, 45f, Path.Direction.CW)
                }
                val saveCount = canvas.save()
                canvas.clipPath(clipPath)
                val dest = RectF(19f, 19f, sizePx - 19f, sizePx - 19f)
                val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(rawCoinBitmap, null, dest, imgPaint)
                canvas.restoreToCount(saveCount)
            } else {
                val accent = FALLBACK_BADGE_COLORS[abs(baseCoin.hashCode()) % FALLBACK_BADGE_COLORS.size]
                val tintBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(46, Color.red(accent), Color.green(accent), Color.blue(accent))
                    style = Paint.Style.FILL
                }
                canvas.drawCircle(center, center, 46f, tintBgPaint)

                val tintStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(150, Color.red(accent), Color.green(accent), Color.blue(accent))
                    style = Paint.Style.STROKE
                    strokeWidth = 2.5f
                }
                canvas.drawCircle(center, center, 45f, tintStrokePaint)

                val badgeText = baseCoin.take(4)
                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accent
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textSize = when {
                        badgeText.length <= 2 -> 32f
                        badgeText.length == 3 -> 26f
                        else -> 20f
                    }
                }
                val fm = textPaint.fontMetrics
                val textY = center - (fm.ascent + fm.descent) / 2f
                canvas.drawText(badgeText, center, textY, textPaint)
            }
            bitmap
        }.getOrNull()
    }

    fun createDirectionLargeIcon(context: Context, tone: NotificationTone): Bitmap? {
        largeIconCache[tone]?.takeIf { !it.isRecycled }?.let { return it }
        return runCatching {
            val sizePx = LARGE_ICON_SIZE_PX
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(tone.colorInt)
            val canvas = Canvas(bitmap)

            val logoDrawable = ContextCompat.getDrawable(context, R.drawable.ic_notification)?.mutate()
            if (logoDrawable != null) {
                val inset = 22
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
        val rawType = (data["channel"] ?: data["type"] ?: data["alert_type"]).orEmpty().trim().uppercase()

        val channelId = when {
            rawType == CHANNEL_TRADE_TRACKER_ID.uppercase() ||
                tradeId != null ||
                rawType.contains("TP1") ||
                rawType.contains("TP2") ||
                rawType.contains("TP3") ||
                rawType.contains("STOP_LOSS") ||
                rawType.contains("BREAK_EVEN") ||
                rawType.contains("TRAILING") ||
                rawType.contains("TRADE_ENTRY") ||
                rawType.contains("TRADE") -> CHANNEL_TRADE_TRACKER_ID
            rawType == CHANNEL_SIGNALS_ID.uppercase() ||
                rawType.contains("SIGNAL") ||
                rawType.contains("REVERSAL") ||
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
                    append("FuturesPulse: ")
                    if (dirShort != null) append("$dirShort ")
                    append(symbol)
                    if (!timeframeCode.isNullOrBlank()) append(" ($timeframeCode)")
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
            aiReversalRisk = aiReversalRisk
        )
    }

    fun postFcmPushNotification(context: Context, payload: FcmPushPayload): Boolean {
        if (!areNotificationsAllowed(context)) return false
        if (payload.signalId != null && !payload.isTradeEligible()) return false
        ensureChannels(context)

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            payload.symbol?.let { putExtra(EXTRA_NAVIGATE_SYMBOL, it) }
            payload.timeframeCode?.let { putExtra(EXTRA_NAVIGATE_TIMEFRAME, it) }
            payload.destinationTab?.let { putExtra(EXTRA_NAVIGATE_TAB, it) }
            payload.tradeId?.let { putExtra(EXTRA_NAVIGATE_TRADE_ID, it) }
            payload.signalId?.let { putExtra(EXTRA_NAVIGATE_SIGNAL_ID, it) }
            payload.outboxEventId?.let { putExtra(EXTRA_OUTBOX_EVENT_ID, it) }
        }
        val requestCode = ((payload.signalId ?: payload.tradeId ?: payload.symbol ?: payload.title) + payload.channelId).hashCode()
        val pendingIntent = PendingIntent.getActivity(
            context,
            requestCode,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val tone = resolveToneForFcm(payload)
        val largeIcon = createCoinLargeIcon(context, payload.symbol, tone)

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

        val builder = NotificationCompat.Builder(context, payload.channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(COLOR_APP_YELLOW)
            .setContentTitle(payload.title)
            .setContentText(payload.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
        if (largeIcon != null) {
            builder.setLargeIcon(largeIcon)
        }
        val notification = builder.build()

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
            event.signalId?.let { putExtra(EXTRA_NAVIGATE_SIGNAL_ID, it) }
            putExtra(EXTRA_MARKET_CATEGORY, event.marketCategory)
            putExtra(EXTRA_SIDE, event.directionName)
            putExtra(EXTRA_ENTRY_PRICE, event.triggerPrice)
        }
        val uniqueKey = "${event.symbol}_${event.marketCategory}_${event.timeframeCode}_${event.signalId ?: event.id}_${event.signalVersion}_${event.alertCategory.name}_${event.directionName}"
        val pendingIntent = PendingIntent.getActivity(
            context,
            uniqueKey.hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val tone = resolveToneForSignal(event)
        val largeIcon = createCoinLargeIcon(context, event.symbol, tone)

        val expandedBody = buildString {
            append(event.message)
            if (event.triggerPrice > 0.0) {
                append("\n")
                append("Entry ${formatPrice(event.triggerPrice)}")
                if (event.stopLoss > 0.0) append(" • SL ${formatPrice(event.stopLoss)}")
                if (event.takeProfit1 > 0.0) append(" • TP1 ${formatPrice(event.takeProfit1)}")
            }
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_SIGNALS_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(COLOR_APP_YELLOW)
            .setContentTitle(event.title)
            .setContentText(event.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedBody))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
        if (largeIcon != null) {
            builder.setLargeIcon(largeIcon)
        }
        val notification = builder.build()

        val notifId = uniqueKey.hashCode() and 0x7FFFFFFF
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
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                ("missed_${sig.signalId}").hashCode(),
                tapIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val tone = resolveToneForDirection(dir)
            val largeIcon = createCoinLargeIcon(context, sig.symbol, tone)
            val title = "Synced Cloud Signal: $dirShort ${sig.symbol} (${sig.entryTimeframe})"
            val body = "Entry ${formatPrice(sig.entryPrice)} • Score ${sig.confidenceScore}/100 • TP1 ${formatPrice(sig.tp1)} • SL ${formatPrice(sig.stopLoss)}"
            val builder = NotificationCompat.Builder(context, CHANNEL_FCM_PUSH_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(COLOR_APP_YELLOW)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
            if (largeIcon != null) builder.setLargeIcon(largeIcon)
            return notifySafely(context, ("missed_single_${sig.signalId}").hashCode() and 0x7FFFFFFF, builder.build())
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
            .setColor(COLOR_APP_YELLOW)
            .setContentTitle("${signals.size} Missed Cloud Signals Synced")
            .setContentText("Tap to inspect synced canonical signals & levels")
            .setStyle(inbox)
            .setNumber(signals.size)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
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
        ensureChannels(context)

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_NAVIGATE_SYMBOL, event.symbol)
            putExtra(EXTRA_NAVIGATE_TIMEFRAME, event.timeframeCode)
            putExtra(EXTRA_NAVIGATE_TRADE_ID, event.tradeId)
            putExtra(EXTRA_POSITION_ID, event.tradeId)
            putExtra(EXTRA_SIDE, event.direction.name)
            putExtra(EXTRA_ENTRY_PRICE, event.triggerPrice)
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
        val largeIcon = createCoinLargeIcon(context, event.symbol, tone)

        val expandedBody = buildString {
            append(event.message)
            event.priceSource?.let { append(" • Source: ${it.label}") }
            if (event.isEstimatedPnl) {
                append(" • Tracking Only (Estimated)")
            }
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_TRADE_TRACKER_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(COLOR_APP_YELLOW)
            .setContentTitle(event.title)
            .setContentText(event.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedBody))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
        if (largeIcon != null) {
            builder.setLargeIcon(largeIcon)
        }
        val notification = builder.build()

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

        val builder = NotificationCompat.Builder(context, CHANNEL_MONITOR_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(COLOR_APP_YELLOW)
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
