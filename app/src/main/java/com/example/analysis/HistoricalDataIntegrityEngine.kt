package com.example.analysis

import com.example.model.Candle
import com.example.model.HistoricalDataGap
import com.example.model.HistoricalDataIntegrityReport
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class HistoricalIntegrityValidationResult(
    val sanitizedCandles: List<Candle>,
    val report: HistoricalDataIntegrityReport,
    val detectedGaps: List<HistoricalDataGap>
)

class HistoricalDataIntegrityEngine {

    companion object {
        private val TIMEFRAME_STEP_MS: Map<String, Long> = mapOf(
            "5m" to 5L * 60 * 1000,
            "15m" to 15L * 60 * 1000,
            "1h" to 60L * 60 * 1000,
            "4h" to 4L * 60 * 60 * 1000,
            "1d" to 24L * 60 * 60 * 1000
        )

        fun getTimeframeStepMs(timeframe: String): Long {
            return TIMEFRAME_STEP_MS[timeframe.lowercase()] ?: (15L * 60 * 1000)
        }
    }

    fun validateAndSanitize(
        symbol: String,
        timeframe: String,
        rawCandles: List<Candle>,
        nowMillis: Long = System.currentTimeMillis(),
        provenance: String = "LIVE_BINANCE_FUTURES"
    ): HistoricalIntegrityValidationResult {
        val cleanSymbol = symbol.trim().uppercase()
        val stepMs = getTimeframeStepMs(timeframe)
        val issues = mutableListOf<String>()

        if (rawCandles.isEmpty()) {
            return HistoricalIntegrityValidationResult(
                sanitizedCandles = emptyList(),
                report = HistoricalDataIntegrityReport(
                    symbol = cleanSymbol,
                    timeframe = timeframe,
                    totalCandlesChecked = 0,
                    validCandlesCount = 0,
                    corruptCandlesCount = 0,
                    duplicatesRemovedCount = 0,
                    chronologicalOrderValid = true,
                    gapsDetectedCount = 0,
                    earliestCandleTime = null,
                    latestCandleTime = null,
                    dataQualityPct = 0.0,
                    issues = listOf("No historical candle data supplied"),
                    unclosedDroppedCount = 0,
                    missingCandlesCount = 0,
                    provenance = provenance,
                    detectedGaps = emptyList()
                ),
                detectedGaps = emptyList()
            )
        }

        var corruptCount = 0
        var unclosedDropped = 0
        val valid = mutableListOf<Candle>()

        for (c in rawCandles) {
            val hasFinitePrices = c.open.isFinite() && c.open > 0 &&
                c.high.isFinite() && c.high > 0 &&
                c.low.isFinite() && c.low > 0 &&
                c.close.isFinite() && c.close > 0 &&
                c.volume.isFinite() && c.volume >= 0 &&
                c.openTime > 0 && c.closeTime >= c.openTime

            if (!hasFinitePrices) {
                corruptCount++
                continue
            }

            val ohlcValid = c.high >= c.low &&
                c.high >= c.open &&
                c.high >= c.close &&
                c.low <= c.open &&
                c.low <= c.close

            if (!ohlcValid) {
                corruptCount++
                continue
            }

            if (c.closeTime > nowMillis) {
                unclosedDropped++
                continue
            }

            valid.add(c)
        }

        if (unclosedDropped > 0) {
            issues.add("Dropped $unclosedDropped incomplete unclosed candle(s) to guarantee closed-candle integrity")
        }
        if (corruptCount > 0) {
            issues.add("Filtered $corruptCount corrupt or invalid OHLCV record(s)")
        }

        var chronologicalOrderValid = true
        for (i in 1 until valid.size) {
            if (valid[i].openTime < valid[i - 1].openTime) {
                chronologicalOrderValid = false
                break
            }
        }
        if (!chronologicalOrderValid) {
            issues.add("Re-ordered out-of-sequence historical candles chronologically")
        }

        val sorted = valid.sortedBy { it.openTime }
        val unique = mutableListOf<Candle>()
        val seenOpenTimes = HashSet<Long>(sorted.size)
        var duplicatesRemoved = 0
        for (c in sorted) {
            if (seenOpenTimes.add(c.openTime)) {
                unique.add(c)
            } else {
                duplicatesRemoved++
            }
        }
        if (duplicatesRemoved > 0) {
            issues.add("Deduplicated $duplicatesRemoved duplicate timestamp record(s)")
        }

        val detectedGaps = mutableListOf<HistoricalDataGap>()
        val maxAllowedStepDelta = stepMs * 1.5
        for (i in 1 until unique.size) {
            val prev = unique[i - 1]
            val curr = unique[i]
            val delta = curr.openTime - prev.openTime
            if (delta > maxAllowedStepDelta) {
                val missingBars = ((delta.toDouble() / stepMs.toDouble()).roundToInt() - 1).coerceAtLeast(1)
                detectedGaps.add(
                    HistoricalDataGap(
                        symbol = cleanSymbol,
                        timeframe = timeframe,
                        gapStartTime = prev.closeTime + 1L,
                        gapEndTime = curr.openTime - 1L,
                        missingCount = missingBars,
                        isRepaired = false
                    )
                )
            }
        }

        val totalMissingCandles = detectedGaps.sumOf { it.missingCount }
        if (detectedGaps.isNotEmpty()) {
            issues.add("Detected ${detectedGaps.size} historical gap(s) totaling ~$totalMissingCandles missing candle(s)")
        }

        val earliestOpenMs = unique.firstOrNull()?.openTime
        val latestOpenMs = unique.lastOrNull()?.openTime
        val latestCloseMs = unique.lastOrNull()?.closeTime

        val expectedCount = if (earliestOpenMs != null && latestOpenMs != null && latestOpenMs >= earliestOpenMs) {
            max(unique.size, floor((latestOpenMs - earliestOpenMs).toDouble() / stepMs.toDouble()).toInt() + 1)
        } else {
            unique.size
        }

        val rawQualityPct = if (expectedCount > 0) {
            min(100.0, max(0.0, (unique.size.toDouble() / expectedCount.toDouble()) * 100.0))
        } else {
            0.0
        }
        val roundedQualityPct = (rawQualityPct * 100.0).roundToLong() / 100.0

        val report = HistoricalDataIntegrityReport(
            symbol = cleanSymbol,
            timeframe = timeframe,
            totalCandlesChecked = rawCandles.size,
            validCandlesCount = unique.size,
            corruptCandlesCount = corruptCount,
            duplicatesRemovedCount = duplicatesRemoved,
            chronologicalOrderValid = chronologicalOrderValid,
            gapsDetectedCount = detectedGaps.size,
            earliestCandleTime = earliestOpenMs,
            latestCandleTime = latestCloseMs,
            dataQualityPct = roundedQualityPct,
            issues = issues,
            unclosedDroppedCount = unclosedDropped,
            missingCandlesCount = totalMissingCandles,
            provenance = provenance,
            detectedGaps = detectedGaps
        )

        return HistoricalIntegrityValidationResult(
            sanitizedCandles = unique,
            report = report,
            detectedGaps = detectedGaps
        )
    }

    fun sanitizeAndValidate(
        candles: List<Candle>,
        nowMillis: Long = System.currentTimeMillis()
    ): List<Candle> {
        return validateAndSanitize("SYMBOL", "15m", candles, nowMillis).sanitizedCandles
    }

    fun validateIntegrity(
        symbol: String,
        timeframe: String,
        candles: List<Candle>,
        nowMillis: Long = System.currentTimeMillis(),
        provenance: String = "LIVE_BINANCE_FUTURES"
    ): HistoricalDataIntegrityReport {
        return validateAndSanitize(symbol, timeframe, candles, nowMillis, provenance).report
    }
}
