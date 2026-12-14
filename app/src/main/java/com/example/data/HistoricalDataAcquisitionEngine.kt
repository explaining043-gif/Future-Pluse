package com.example.data

import com.example.analysis.HistoricalDataIntegrityEngine
import com.example.model.Candle
import com.example.model.HistoricalDataGap
import com.example.model.HistoricalDataIntegrityReport
import com.example.model.HistoricalSyncStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import retrofit2.HttpException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.random.Random

data class HistoricalSyncResult(
    val candles: List<Candle>,
    val syncStatus: HistoricalSyncStatus,
    val integrityReport: HistoricalDataIntegrityReport,
    val detectedGaps: List<HistoricalDataGap>,
    val gapsRepairedCount: Int = 0
)

class HistoricalDataAcquisitionEngine(
    private val binanceFuturesApi: BinanceFuturesApi,
    private val dataStore: HistoricalDataStore? = null,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val delayProvider: suspend (Long) -> Unit = { ms -> delay(ms) }
) {
    private val integrityEngine = HistoricalDataIntegrityEngine()
    private val historicalCache = ConcurrentHashMap<String, List<Candle>>()
    private val syncStatuses = ConcurrentHashMap<String, HistoricalSyncStatus>()
    private val integrityReports = ConcurrentHashMap<String, HistoricalDataIntegrityReport>()
    private val requestSemaphore = Semaphore(MAX_CONCURRENT_REQUESTS)

    private suspend fun <T> withRetry(
        maxAttempts: Int = 3,
        block: suspend () -> T
    ): T {
        var lastError: Throwable? = null
        for (attempt in 0 until maxAttempts) {
            try {
                return requestSemaphore.withPermit { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                lastError = e
                val retryable = e.code() == 429 || e.code() == 418 || e.code() in 500..599
                if (!retryable || attempt >= maxAttempts - 1) throw e
                val retryAfterSec = e.response()?.headers()?.get("Retry-After")?.toLongOrNull()
                val baseMs = if (retryAfterSec != null && retryAfterSec > 0L) {
                    min(10_000L, retryAfterSec * 1000L)
                } else {
                    (600L * (1L shl attempt)) + Random.nextLong(50L, 350L)
                }
                delayProvider(baseMs)
            } catch (e: IOException) {
                lastError = e
                if (attempt >= maxAttempts - 1) throw e
                delayProvider((500L * (1L shl attempt)) + Random.nextLong(50L, 250L))
            }
        }
        throw lastError ?: IOException("Historical Binance Futures fetch failed")
    }

    suspend fun discoverListingDate(symbol: String): Long? {
        val cleanSymbol = symbol.trim().uppercase()
        return runCatching {
            withRetry {
                val res = binanceFuturesApi.getKlinesWithStart(
                    symbol = cleanSymbol,
                    interval = "1d",
                    limit = 5,
                    startTime = BINANCE_FUTURES_EPOCH_MS
                )
                if (res.isNotEmpty() && res[0].isNotEmpty()) {
                    parseLong(res[0][0])?.takeIf { it > 0L }
                } else null
            }
        }.getOrNull()
    }

    suspend fun fetchHistoricalSlice(
        symbol: String,
        timeframe: String,
        startTime: Long? = null,
        endTime: Long? = null,
        limit: Int = 1000
    ): List<Candle> {
        val cleanSymbol = symbol.trim().uppercase()
        val raw = withRetry {
            binanceFuturesApi.getKlinesWithStart(
                symbol = cleanSymbol,
                interval = timeframe,
                limit = limit.coerceIn(5, 1500),
                endTime = endTime,
                startTime = startTime
            )
        }
        return raw.mapNotNull { row -> parseKlineRow(row) }
    }

    suspend fun syncHistoricalData(
        symbol: String,
        timeframe: String,
        maxWindows: Int = 6,
        repairGaps: Boolean = true,
        maxGapRepairs: Int = 3
    ): List<Candle> = syncHistoricalDataDetailed(symbol, timeframe, maxWindows, repairGaps, maxGapRepairs).candles

    suspend fun syncHistoricalDataDetailed(
        symbol: String,
        timeframe: String,
        maxWindows: Int = 6,
        repairGaps: Boolean = true,
        maxGapRepairs: Int = 3
    ): HistoricalSyncResult {
        val cleanSymbol = symbol.trim().uppercase()
        val tfLower = timeframe.trim().lowercase()
        val key = "${cleanSymbol}_$tfLower"
        val nowMs = clockMillis()
        val stepMs = HistoricalDataIntegrityEngine.getTimeframeStepMs(tfLower)

        val persisted = if (historicalCache[key] == null) dataStore?.loadSeries(cleanSymbol, tfLower) else null
        val existing = historicalCache[key] ?: persisted?.candles ?: emptyList()

        return try {
            val listingTime = persisted?.syncStatus?.listingTime ?: discoverListingDate(cleanSymbol)
            var currentCursor = when {
                existing.isNotEmpty() -> existing.last().closeTime + 1L
                listingTime != null -> listingTime
                else -> nowMs - fallbackWindowMs(tfLower)
            }

            val collected = existing.toMutableList()
            var windowsFetched = 0

            while (windowsFetched < maxWindows && currentCursor < nowMs - stepMs) {
                val slice = fetchHistoricalSlice(
                    symbol = cleanSymbol,
                    timeframe = tfLower,
                    startTime = currentCursor,
                    endTime = nowMs,
                    limit = 1000
                )
                if (slice.isEmpty()) break

                collected.addAll(slice)
                windowsFetched++

                val lastClose = slice.maxOf { it.closeTime }
                if (lastClose + 1L <= currentCursor) break
                currentCursor = lastClose + 1L

                if (slice.size < 950 || lastClose >= nowMs - stepMs) {
                    break
                }
                delayProvider(120L)
            }

            var validation = integrityEngine.validateAndSanitize(
                symbol = cleanSymbol,
                timeframe = tfLower,
                rawCandles = collected,
                nowMillis = nowMs,
                provenance = "LIVE_BINANCE_FUTURES"
            )

            var gapsRepairedCount = 0
            if (repairGaps && validation.detectedGaps.isNotEmpty()) {
                val merged = validation.sanitizedCandles.toMutableList()
                for (gap in validation.detectedGaps.take(maxGapRepairs)) {
                    val repairedSlice = runCatching {
                        fetchHistoricalSlice(
                            symbol = cleanSymbol,
                            timeframe = tfLower,
                            startTime = gap.gapStartTime,
                            endTime = gap.gapEndTime,
                            limit = (gap.missingCount + 5).coerceIn(5, 1500)
                        )
                    }.getOrDefault(emptyList())
                    if (repairedSlice.isNotEmpty()) {
                        merged.addAll(repairedSlice)
                        gapsRepairedCount++
                    }
                }
                if (gapsRepairedCount > 0) {
                    validation = integrityEngine.validateAndSanitize(
                        symbol = cleanSymbol,
                        timeframe = tfLower,
                        rawCandles = merged,
                        nowMillis = nowMs,
                        provenance = "LIVE_BINANCE_FUTURES"
                    )
                }
            }

            val sanitized = validation.sanitizedCandles
            val report = validation.report
            val latestClose = sanitized.lastOrNull()?.closeTime
            val reachedLiveEdge = latestClose != null && latestClose >= nowMs - (stepMs * 2L)
            val isComplete = sanitized.isNotEmpty() && report.gapsDetectedCount == 0 && reachedLiveEdge

            val status = HistoricalSyncStatus(
                symbol = cleanSymbol,
                timeframe = tfLower,
                earliestCandleTime = report.earliestCandleTime,
                latestCandleTime = report.latestCandleTime,
                totalCandles = sanitized.size,
                isComplete = isComplete,
                lastSyncedAtMillis = nowMs,
                gapCount = report.gapsDetectedCount,
                syncCursor = currentCursor,
                listingTime = listingTime,
                dataQualityPct = report.dataQualityPct,
                provenance = "LIVE_BINANCE_FUTURES",
                corruptCandlesCount = report.corruptCandlesCount,
                unclosedDroppedCount = report.unclosedDroppedCount
            )

            historicalCache[key] = sanitized
            syncStatuses[key] = status
            integrityReports[key] = report
            dataStore?.saveSeries(cleanSymbol, tfLower, sanitized, status, validation.detectedGaps)

            HistoricalSyncResult(
                candles = sanitized,
                syncStatus = status,
                integrityReport = report,
                detectedGaps = validation.detectedGaps,
                gapsRepairedCount = gapsRepairedCount
            )
        } catch (_: Exception) {
            val validation = integrityEngine.validateAndSanitize(
                symbol = cleanSymbol,
                timeframe = tfLower,
                rawCandles = existing,
                nowMillis = nowMs,
                provenance = if (existing.isNotEmpty()) "LOCAL_DISK_CACHE" else "UNAVAILABLE"
            )
            val fallbackStatus = HistoricalSyncStatus(
                symbol = cleanSymbol,
                timeframe = tfLower,
                earliestCandleTime = validation.report.earliestCandleTime,
                latestCandleTime = validation.report.latestCandleTime,
                totalCandles = validation.sanitizedCandles.size,
                isComplete = false,
                lastSyncedAtMillis = nowMs,
                gapCount = validation.report.gapsDetectedCount,
                syncCursor = persisted?.syncStatus?.syncCursor,
                listingTime = persisted?.syncStatus?.listingTime,
                dataQualityPct = validation.report.dataQualityPct,
                provenance = validation.report.provenance,
                corruptCandlesCount = validation.report.corruptCandlesCount,
                unclosedDroppedCount = validation.report.unclosedDroppedCount
            )
            historicalCache[key] = validation.sanitizedCandles
            syncStatuses[key] = fallbackStatus
            integrityReports[key] = validation.report

            HistoricalSyncResult(
                candles = validation.sanitizedCandles,
                syncStatus = fallbackStatus,
                integrityReport = validation.report,
                detectedGaps = validation.detectedGaps,
                gapsRepairedCount = 0
            )
        }
    }

    suspend fun syncAllSupportedTimeframes(
        symbol: String,
        timeframes: List<String> = SUPPORTED_TIMEFRAMES,
        maxWindowsPerTimeframe: Int = 4
    ): Map<String, HistoricalSyncResult> = coroutineScope {
        val semaphore = Semaphore(MAX_CONCURRENT_TIMEFRAMES)
        timeframes.distinct().map { tf ->
            async {
                semaphore.withPermit {
                    tf to syncHistoricalDataDetailed(symbol, tf, maxWindows = maxWindowsPerTimeframe)
                }
            }
        }.awaitAll().toMap()
    }

    fun getCachedCandles(symbol: String, timeframe: String): List<Candle> {
        val key = "${symbol.trim().uppercase()}_${timeframe.trim().lowercase()}"
        return historicalCache[key] ?: emptyList()
    }

    fun getSyncStatus(symbol: String, timeframe: String): HistoricalSyncStatus? {
        val key = "${symbol.trim().uppercase()}_${timeframe.trim().lowercase()}"
        return syncStatuses[key]
    }

    fun getIntegrityReport(symbol: String, timeframe: String): HistoricalDataIntegrityReport? {
        val key = "${symbol.trim().uppercase()}_${timeframe.trim().lowercase()}"
        return integrityReports[key]
    }

    private fun fallbackWindowMs(timeframe: String): Long = when (timeframe.lowercase()) {
        "5m" -> 14L * 86400L * 1000L
        "15m" -> 30L * 86400L * 1000L
        "1h" -> 90L * 86400L * 1000L
        "4h" -> 180L * 86400L * 1000L
        else -> 365L * 86400L * 1000L
    }

    private fun parseKlineRow(row: List<Any>): Candle? {
        if (row.size < 9) return null
        val openTime = parseLong(row[0]) ?: return null
        val open = parseDouble(row[1]) ?: return null
        val high = parseDouble(row[2]) ?: return null
        val low = parseDouble(row[3]) ?: return null
        val close = parseDouble(row[4]) ?: return null
        val volume = parseDouble(row[5]) ?: return null
        val closeTime = parseLong(row[6]) ?: return null
        val quoteVolume = parseDouble(row[7]) ?: 0.0
        val trades = parseLong(row[8]) ?: 0L
        return Candle(
            openTime = openTime,
            open = open,
            high = high,
            low = low,
            close = close,
            volume = volume,
            closeTime = closeTime,
            quoteVolume = quoteVolume,
            trades = trades
        )
    }

    private fun parseDouble(value: Any?): Double? = when (value) {
        is Number -> value.toDouble().takeIf { it.isFinite() }
        is String -> value.toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }

    private fun parseLong(value: Any?): Long? = when (value) {
        is Number -> value.toLong()
        is String -> value.toDoubleOrNull()?.toLong()
        else -> null
    }

    companion object {
        const val BINANCE_FUTURES_EPOCH_MS = 1567296000000L
        const val MAX_CONCURRENT_REQUESTS = 3
        const val MAX_CONCURRENT_TIMEFRAMES = 3
        val SUPPORTED_TIMEFRAMES = listOf("5m", "15m", "1h", "4h", "1d")
    }
}
