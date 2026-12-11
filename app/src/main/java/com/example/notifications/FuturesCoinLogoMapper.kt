package com.example.notifications

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Maps exchange perp/spot trading symbols to their true underlying cryptocurrency base asset,
 * fetches transparent coin logos with memory + disk caching, and renders neutral fallback icons
 * without colored square/red/green backdrops.
 */
object FuturesCoinLogoMapper {

    private val NUMERIC_PREFIX_REGEX = Regex("^(1000000|100000|10000|1000)")
    private val SUFFIX_TAGS = listOf("-PERP", "_PERP", "PERP", ".P", "-SWAP", "_SWAP")
    private val QUOTE_ASSETS = listOf("USDT", "USDC", "BUSD", "FDUSD", "TUSD", "USD", "DAI", "EUR")

    // Disambiguate exchange-specific perp ticker aliases to canonical coin logo symbols.
    private val TOKEN_ALIASES = mapOf(
        "XBT" to "BTC",
        "NEIROETH" to "NEIRO",
        "RAYSOL" to "RAY",
        "LUNA2" to "LUNA",
        "RONIN" to "RON",
        "BTCDOM" to "BTC",
        "BCHABC" to "BCH",
        "USDTS" to "USDT"
    )

    private val rawCoinBitmapCache = ConcurrentHashMap<String, Bitmap>()
    private val neutralFallbackCache = ConcurrentHashMap<String, Bitmap>()

    private val iconHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(1_000, TimeUnit.MILLISECONDS)
            .readTimeout(1_000, TimeUnit.MILLISECONDS)
            .callTimeout(1_200, TimeUnit.MILLISECONDS)
            .build()
    }

    fun extractBaseCoinSymbol(pairSymbol: String): String {
        var coin = pairSymbol.trim().uppercase(Locale.US)
        if (coin.isBlank()) return ""

        for (tag in SUFFIX_TAGS) {
            if (coin.endsWith(tag) && coin.length > tag.length) {
                coin = coin.removeSuffix(tag)
                break
            }
        }
        coin = coin.trimEnd('/', '-', '_', ' ')

        for (quote in QUOTE_ASSETS) {
            if (coin.endsWith(quote) && coin.length > quote.length) {
                val candidate = coin.removeSuffix(quote).trimEnd('/', '-', '_', ' ')
                if (candidate.isNotEmpty()) {
                    coin = candidate
                    break
                }
            }
        }
        coin = coin.trimEnd('/', '-', '_', ' ')

        val stripped = coin.replaceFirst(NUMERIC_PREFIX_REGEX, "")
        if (stripped.isNotEmpty()) {
            coin = stripped
        }
        return TOKEN_ALIASES[coin] ?: coin
    }

    fun buildCryptoIconFallbackUrls(pairSymbol: String, explicitImageUrl: String? = null): List<String> {
        val upper = extractBaseCoinSymbol(pairSymbol)
        if (upper.isBlank() && explicitImageUrl.isNullOrBlank()) return emptyList()
        val urls = mutableListOf<String>()
        explicitImageUrl?.trim()?.takeIf { it.startsWith("http") }?.let { urls += it }
        if (upper.isNotBlank()) {
            val lower = upper.lowercase(Locale.US)
            urls += "https://bin.bnbstatic.com/static/assets/logos/$upper.png"
            urls += "https://assets.coincap.io/assets/icons/$lower@2x.png"
            urls += "https://cdn.jsdelivr.net/gh/spothq/cryptocurrency-icons@master/128/color/$lower.png"
            urls += "https://raw.githubusercontent.com/spothq/cryptocurrency-icons/master/128/color/$lower.png"
        }
        return urls.distinct()
    }

    suspend fun prefetchCoinIcon(context: Context, symbol: String?, explicitUrl: String? = null) {
        val cleanSymbol = symbol?.trim().orEmpty()
        if (cleanSymbol.isBlank()) return
        val baseCoin = extractBaseCoinSymbol(cleanSymbol)
        if (baseCoin.isBlank()) return
        if (rawCoinBitmapCache[baseCoin]?.takeIf { !it.isRecycled } != null) return

        withTimeoutOrNull(2_000L) {
            withContext(Dispatchers.IO) {
                fetchAndCacheRawCoinBitmap(context.applicationContext ?: context, cleanSymbol, explicitUrl)
            }
        }
    }

    private fun coinCacheFile(context: Context, baseCoin: String): File {
        val safeName = baseCoin.replace(Regex("[^A-Z0-9_-]"), "_")
        val dir = File(context.cacheDir, "notif_coin_icons")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$safeName.png")
    }

    fun fetchAndCacheRawCoinBitmap(
        context: Context,
        symbol: String,
        explicitUrl: String? = null
    ): Bitmap? {
        val baseCoin = extractBaseCoinSymbol(symbol)
        if (baseCoin.isBlank()) return null

        rawCoinBitmapCache[baseCoin]?.takeIf { !it.isRecycled }?.let { return it }

        val cacheFile = coinCacheFile(context, baseCoin)
        if (cacheFile.isFile && cacheFile.length() > 0L) {
            runCatching {
                BitmapFactory.decodeFile(cacheFile.absolutePath)
            }.getOrNull()?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }?.let { cached ->
                val clean = normalizeTransparentCoinBitmap(cached)
                rawCoinBitmapCache[baseCoin] = clean
                return clean
            }
        }

        // Never execute network calls synchronously on the Android main thread.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return null
        }

        val urls = buildCryptoIconFallbackUrls(symbol, explicitUrl)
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
                    val normalized = normalizeTransparentCoinBitmap(bmp)
                    if (normalized !== bmp) bmp.recycle()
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

    /**
     * Returns a clean transparent coin bitmap suitable for inline display alongside notification
     * headers or as an undecorated coin emblem. Never paints a red or green square box behind it.
     */
    fun resolveTransparentCoinBitmapOrNeutralFallback(
        context: Context,
        symbol: String?,
        sizePx: Int = 96,
        explicitUrl: String? = null
    ): Bitmap {
        val cleanSymbol = symbol?.trim().orEmpty()
        val baseCoin = extractBaseCoinSymbol(cleanSymbol)
        if (baseCoin.isNotBlank()) {
            val fetched = fetchAndCacheRawCoinBitmap(context, cleanSymbol, explicitUrl)
            if (fetched != null && !fetched.isRecycled) {
                return if (fetched.width == sizePx && fetched.height == sizePx) {
                    fetched
                } else {
                    Bitmap.createScaledBitmap(fetched, sizePx, sizePx, true)
                }
            }
        }
        return createNeutralCoinFallbackBitmap(baseCoin = baseCoin, sizePx = sizePx)
    }

    /**
     * Ensures opaque square assets are cleanly circular-masked onto a transparent canvas while
     * leaving naturally transparent PNG bitmaps completely intact.
     */
    internal fun normalizeTransparentCoinBitmap(source: Bitmap, targetSizePx: Int = 128): Bitmap {
        val scaled = if (source.width > targetSizePx * 2 || source.height > targetSizePx * 2) {
            Bitmap.createScaledBitmap(source, targetSizePx, targetSizePx, true)
        } else {
            source
        }
        val w = scaled.width.coerceAtLeast(1)
        val h = scaled.height.coerceAtLeast(1)
        val cornerTransparent = listOf(
            scaled.getPixel(0, 0),
            scaled.getPixel(w - 1, 0),
            scaled.getPixel(0, h - 1),
            scaled.getPixel(w - 1, h - 1)
        ).any { Color.alpha(it) < 32 }

        if (cornerTransparent) {
            if (scaled.config == Bitmap.Config.ARGB_8888) return scaled
            val copy = scaled.copy(Bitmap.Config.ARGB_8888, false)
            if (scaled !== source) scaled.recycle()
            return copy ?: scaled
        }

        val outSize = minOf(maxOf(w, h), targetSizePx).coerceAtLeast(32)
        val out = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(out)
        val center = outSize / 2f
        val clipPath = Path().apply {
            addCircle(center, center, center - 2f, Path.Direction.CW)
        }
        val saveCount = canvas.save()
        canvas.clipPath(clipPath)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(scaled, null, RectF(0f, 0f, outSize.toFloat(), outSize.toFloat()), paint)
        canvas.restoreToCount(saveCount)
        if (scaled !== source) scaled.recycle()
        return out
    }

    /**
     * Neutral metallic gray generic coin emblem rendered purely on a transparent canvas.
     * Distinct per ticker label, never reuses another coin's bitmap, zero red/green squares.
     */
    fun createNeutralCoinFallbackBitmap(baseCoin: String, sizePx: Int = 96): Bitmap {
        val cleanTicker = baseCoin.trim().uppercase(Locale.US)
        val cacheKey = "${cleanTicker.ifBlank { "COIN" }}_$sizePx"
        neutralFallbackCache[cacheKey]?.takeIf { !it.isRecycled }?.let { return it }

        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(bitmap)
        val center = sizePx / 2f
        val radius = sizePx * 0.44f

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF334155.toInt() // Neutral Slate 700
            style = Paint.Style.FILL
        }
        canvas.drawCircle(center, center, radius, fillPaint)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF64748B.toInt() // Neutral Slate 500 ring
            style = Paint.Style.STROKE
            strokeWidth = (sizePx * 0.04f).coerceAtLeast(2f)
        }
        canvas.drawCircle(center, center, radius - ringPaint.strokeWidth * 0.5f, ringPaint)

        val label = cleanTicker.take(4).ifBlank { "FX" }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF8FAFC.toInt()
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = when {
                label.length <= 2 -> sizePx * 0.34f
                label.length == 3 -> sizePx * 0.27f
                else -> sizePx * 0.21f
            }
        }
        val fm = textPaint.fontMetrics
        val textY = center - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, center, textY, textPaint)

        if (neutralFallbackCache.size > 150) {
            neutralFallbackCache.clear()
        }
        neutralFallbackCache[cacheKey] = bitmap
        return bitmap
    }

    internal fun clearCacheForTesting() {
        rawCoinBitmapCache.clear()
        neutralFallbackCache.clear()
    }
}
