package com.example.analysis

import com.example.model.Candle
import com.example.model.IndicatorSeries
import com.example.model.Timeframe
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Shared, thread-safe indicator bundle computed once per unique closed-candle dataset,
 * symbol, and timeframe. Reuses canonical indicator formulas in [TechnicalAnalyzer] and
 * [MarketIndicators] without altering numerical precision, warm-up periods, or parameters.
 */
data class SharedIndicatorBundle(
    val series: IndicatorSeries,
    val adx14: List<AdxPoint?>?,
    val bbWidthPct: Double,
    val volumeRatio: Double,
    val latestAtr: Double,
    val rsiDivergence: RsiDivergenceType
)

object SharedIndicatorEngine {

    private const val MAX_CACHE_ENTRIES = 256

    private data class CacheKey(
        val symbol: String,
        val timeframe: Timeframe
    )

    private class CacheEntry(
        val candlesSnapshot: List<Candle>,
        val fingerprint: Long,
        val coreBundle: SharedIndicatorBundle,
        @Volatile var adxSeries: List<AdxPoint?>?,
        @Volatile var lastAccessNanos: Long
    )

    private val cache = ConcurrentHashMap<CacheKey, CacheEntry>()
    private val evictionLock = Any()

    internal val coreComputationCount = AtomicLong(0L)
    internal val adxComputationCount = AtomicLong(0L)
    internal val cacheHitCount = AtomicLong(0L)

    internal fun clearCacheForTesting() {
        cache.clear()
    }

    /**
     * Pure, stateless computation of all canonical indicators on [closedCandles].
     * Reuses [TechnicalAnalyzer] formulas and [MarketIndicators.computeAdx] directly.
     */
    fun compute(
        closedCandles: List<Candle>,
        includeAdx: Boolean = true
    ): SharedIndicatorBundle {
        val core = computeCore(closedCandles)
        val adx = if (includeAdx) computeAdxSeries(closedCandles) else null
        return core.copy(adx14 = adx)
    }

    /**
     * Returns cached indicators when ([symbol], [timeframe]) matches the exact [closedCandles]
     * dataset (by length, structural fingerprint, and full OHLCV equality). Recomputes
     * automatically whenever new candles arrive or any historical candle changes.
     */
    fun getOrCompute(
        symbol: String,
        timeframe: Timeframe,
        closedCandles: List<Candle>,
        includeAdx: Boolean = false
    ): SharedIndicatorBundle {
        val cleanSymbol = symbol.trim().uppercase()
        val snapshot = closedCandles.toList()
        if (cleanSymbol.isBlank()) {
            return compute(snapshot, includeAdx = includeAdx)
        }

        val key = CacheKey(cleanSymbol, timeframe)
        val fp = computeDatasetFingerprint(snapshot)
        val existing = cache[key]

        if (existing != null && existing.fingerprint == fp && existing.candlesSnapshot == snapshot) {
            existing.lastAccessNanos = System.nanoTime()
            if (!includeAdx) {
                cacheHitCount.incrementAndGet()
                return existing.coreBundle
            }
            val cachedAdx = existing.adxSeries
            if (cachedAdx != null) {
                cacheHitCount.incrementAndGet()
                return existing.coreBundle.copy(adx14 = cachedAdx)
            }
            val computedAdx = synchronized(existing) {
                existing.adxSeries ?: computeAdxSeries(snapshot).also {
                    existing.adxSeries = it
                }
            }
            cacheHitCount.incrementAndGet()
            return existing.coreBundle.copy(adx14 = computedAdx)
        }

        val core = computeCore(snapshot)
        val adx = if (includeAdx) computeAdxSeries(snapshot) else null
        val newEntry = CacheEntry(
            candlesSnapshot = snapshot,
            fingerprint = fp,
            coreBundle = core,
            adxSeries = adx,
            lastAccessNanos = System.nanoTime()
        )
        cache[key] = newEntry
        evictIfNeeded()
        return if (adx != null) core.copy(adx14 = adx) else core
    }

    private fun computeCore(closedCandles: List<Candle>): SharedIndicatorBundle {
        coreComputationCount.incrementAndGet()
        if (closedCandles.isEmpty()) {
            return SharedIndicatorBundle(
                series = IndicatorSeries(
                    ema9 = emptyList(),
                    ema21 = emptyList(),
                    ema50 = emptyList(),
                    ema200 = emptyList(),
                    rsi14 = emptyList(),
                    macdLine = emptyList(),
                    macdSignal = emptyList(),
                    macdHist = emptyList(),
                    bbUpper = emptyList(),
                    bbMiddle = emptyList(),
                    bbLower = emptyList(),
                    atr14 = emptyList(),
                    volumeSma20 = emptyList(),
                    ema20 = emptyList()
                ),
                adx14 = null,
                bbWidthPct = 0.0,
                volumeRatio = 1.0,
                latestAtr = 0.0,
                rsiDivergence = RsiDivergenceType.NONE
            )
        }

        val closes = closedCandles.map { it.close }
        val volumes = closedCandles.map { it.volume }

        val ema9 = TechnicalAnalyzer.computeEma(closes, 9)
        val ema20 = TechnicalAnalyzer.computeEma(closes, 20)
        val ema21 = TechnicalAnalyzer.computeEma(closes, 21)
        val ema50 = TechnicalAnalyzer.computeEma(closes, 50)
        val ema200 = TechnicalAnalyzer.computeEma(closes, 200)
        val rsi14 = TechnicalAnalyzer.computeRsi(closes, 14)
        val (macdLine, macdSignal, macdHist) = TechnicalAnalyzer.computeMacd(closes, 12, 26, 9)
        val (bbUpper, bbMiddle, bbLower) = TechnicalAnalyzer.computeBollingerBands(closes, 20, 2.0)
        val atr14 = TechnicalAnalyzer.computeAtr(closedCandles, 14)
        val volSma20 = TechnicalAnalyzer.computeSma(volumes, 20)

        val lastIdx = closedCandles.lastIndex
        val lastClose = closes[lastIdx]
        val upperBb = bbUpper[lastIdx] ?: lastClose
        val midBb = bbMiddle[lastIdx] ?: lastClose
        val lowerBb = bbLower[lastIdx] ?: lastClose
        val bbWidthPct = if (midBb > 0.0) ((upperBb - lowerBb) / midBb) * 100.0 else 0.0

        val latestAtr = (atr14[lastIdx] ?: (lastClose * 0.01)).coerceAtLeast(lastClose * 0.001)
        val latestVolSma = volSma20[lastIdx] ?: volumes[lastIdx]
        val volumeRatio = if (latestVolSma > 0.0) volumes[lastIdx] / latestVolSma else 1.0
        val rsiDivergence = TechnicalAnalyzer.detectSwingRsiDivergence(closedCandles, rsi14, atr14)

        val series = IndicatorSeries(
            ema9 = ema9,
            ema21 = ema21,
            ema50 = ema50,
            ema200 = ema200,
            rsi14 = rsi14,
            macdLine = macdLine,
            macdSignal = macdSignal,
            macdHist = macdHist,
            bbUpper = bbUpper,
            bbMiddle = bbMiddle,
            bbLower = bbLower,
            atr14 = atr14,
            volumeSma20 = volSma20,
            ema20 = ema20
        )

        return SharedIndicatorBundle(
            series = series,
            adx14 = null,
            bbWidthPct = bbWidthPct,
            volumeRatio = volumeRatio,
            latestAtr = latestAtr,
            rsiDivergence = rsiDivergence
        )
    }

    private fun computeAdxSeries(closedCandles: List<Candle>): List<AdxPoint?> {
        adxComputationCount.incrementAndGet()
        return MarketIndicators.computeAdx(closedCandles, 14)
    }

    private fun computeDatasetFingerprint(candles: List<Candle>): Long {
        var hash = (0x9E3779B97F4A7C15UL.toLong()) xor candles.size.toLong()
        val m1 = 0x9E3779B97F4A7C15UL.toLong()
        val m2 = 0xBF58476D1CE4E5B9UL.toLong()
        val m3 = 0x94D049BB133111EBUL.toLong()
        for (c in candles) {
            hash = (hash * m1) xor c.openTime
            hash = (hash * m2) xor c.closeTime
            hash = (hash * m3) xor c.open.toRawBits()
            hash = (hash * m1) xor c.high.toRawBits()
            hash = (hash * m2) xor c.low.toRawBits()
            hash = (hash * m3) xor c.close.toRawBits()
            hash = (hash * m1) xor c.volume.toRawBits()
        }
        return hash
    }

    private fun evictIfNeeded() {
        if (cache.size <= MAX_CACHE_ENTRIES) return
        synchronized(evictionLock) {
            val snapshot = cache.entries.map { it.key to it.value.lastAccessNanos }
            if (snapshot.size <= MAX_CACHE_ENTRIES) return
            val excess = snapshot.size - MAX_CACHE_ENTRIES
            snapshot.sortedBy { it.second }
                .take(excess)
                .forEach { (victimKey, _) -> cache.remove(victimKey) }
        }
    }
}
