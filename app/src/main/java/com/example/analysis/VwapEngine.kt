package com.example.analysis

import com.example.model.Candle
import com.example.model.ConfirmationStatus
import com.example.model.ModuleDataQuality
import com.example.model.ModuleDirection
import com.example.model.Timeframe
import com.example.model.VwapAnalysis
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Institutional VWAP Engine strictly computed over CLOSED candles.
 * - Session VWAP anchored to the current UTC day (or 20-bar rolling on D1 / early UTC session).
 * - Anchored VWAP anchored to the most recent structural swing pivot.
 * - 1σ and 2σ volume-weighted deviation bands, distance %, and slope confirmation.
 */
object VwapEngine {

    private const val DAY_MS = 86_400_000L

    fun analyze(
        candles: List<Candle>,
        timeframe: Timeframe,
        pivotHighs: List<Pair<Int, Double>> = emptyList(),
        pivotLows: List<Pair<Int, Double>> = emptyList(),
        nowMillis: Long = System.currentTimeMillis(),
        allowStaleHistorical: Boolean = true
    ): VwapAnalysis {
        val closedCandles = candles
            .sortedBy { it.openTime }
            .let { list -> if (allowStaleHistorical) list else list.filter { it.closeTime <= nowMillis } }

        if (closedCandles.size < 5) {
            return unavailableVwap("Insufficient closed candles for VWAP calculation")
        }

        val lastIdx = closedCandles.lastIndex
        val latest = closedCandles[lastIdx]
        val latestDay = latest.openTime / DAY_MS

        val dayStartIdx = if (timeframe == Timeframe.D1) {
            (lastIdx - 19).coerceAtLeast(0)
        } else {
            val firstToday = closedCandles.indexOfFirst { (it.openTime / DAY_MS) == latestDay }
            val countToday = if (firstToday >= 0) (lastIdx - firstToday + 1) else 0
            if (firstToday >= 0 && countToday >= 4) {
                firstToday
            } else {
                // Early UTC day (< 4 closed bars): anchor to previous UTC session start to keep σ bands meaningful
                val prevDayStart = closedCandles.indexOfFirst { (it.openTime / DAY_MS) >= latestDay - 1L }
                if (prevDayStart >= 0 && (lastIdx - prevDayStart + 1) >= 4) prevDayStart else (lastIdx - 23).coerceAtLeast(0)
            }
        }

        val sessionSeries = computeVwapSeries(closedCandles, dayStartIdx)
        val sessionVwap = sessionSeries.lastOrNull()
        if (sessionVwap == null || !sessionVwap.isFinite() || sessionVwap <= 0.0) {
            return unavailableVwap("Zero or invalid closed candle volume for Session VWAP")
        }

        val sessionSlice = closedCandles.subList(dayStartIdx, lastIdx + 1)
        val totalVol = sessionSlice.sumOf { it.volume.coerceAtLeast(0.0) }
        val stdDev = if (totalVol > 0.0) {
            val variance = sessionSlice.sumOf { c ->
                val tp = typicalPrice(c)
                c.volume.coerceAtLeast(0.0) * (tp - sessionVwap) * (tp - sessionVwap)
            } / totalVol
            sqrt(variance.coerceAtLeast(0.0))
        } else {
            0.0
        }
        val safeSigma = max(stdDev, sessionVwap * 0.0015)

        val upper1 = sessionVwap + safeSigma
        val lower1 = (sessionVwap - safeSigma).coerceAtLeast(0.0)
        val upper2 = sessionVwap + 2.0 * safeSigma
        val lower2 = (sessionVwap - 2.0 * safeSigma).coerceAtLeast(0.0)

        val sigmaDeviation = (latest.close - sessionVwap) / safeSigma
        val distancePct = ((latest.close - sessionVwap) / sessionVwap) * 100.0

        val prevSlopeRefIdx = (sessionSeries.lastIndex - 2).coerceAtLeast(0)
        val prevVwap = sessionSeries[prevSlopeRefIdx] ?: sessionVwap
        val slopeDiffPct = ((sessionVwap - prevVwap) / sessionVwap) * 100.0
        val slopeUp = slopeDiffPct > 0.015
        val slopeDown = slopeDiffPct < -0.015

        // Anchored VWAP from most recent confirmed structural pivot
        val lastHighPivot = pivotHighs.lastOrNull()?.first
        val lastLowPivot = pivotLows.lastOrNull()?.first
        val anchorIdx: Int
        val anchorLabel: String
        when {
            lastHighPivot != null && lastLowPivot != null -> {
                if (lastLowPivot >= lastHighPivot) {
                    anchorIdx = lastLowPivot.coerceIn(0, lastIdx - 1)
                    anchorLabel = "Swing Low"
                } else {
                    anchorIdx = lastHighPivot.coerceIn(0, lastIdx - 1)
                    anchorLabel = "Swing High"
                }
            }
            lastLowPivot != null -> {
                anchorIdx = lastLowPivot.coerceIn(0, lastIdx - 1)
                anchorLabel = "Swing Low"
            }
            lastHighPivot != null -> {
                anchorIdx = lastHighPivot.coerceIn(0, lastIdx - 1)
                anchorLabel = "Swing High"
            }
            else -> {
                anchorIdx = (lastIdx - 29).coerceAtLeast(0)
                anchorLabel = "30-Bar Anchor"
            }
        }
        val anchoredVwap = computeVwapSeries(closedCandles, anchorIdx).lastOrNull()

        val aboveSession = latest.close > sessionVwap
        val aboveAnchored = anchoredVwap == null || latest.close >= anchoredVwap
        val belowAnchored = anchoredVwap == null || latest.close <= anchoredVwap

        val direction = when {
            aboveSession && !slopeDown && aboveAnchored -> ModuleDirection.BULLISH
            !aboveSession && !slopeUp && belowAnchored -> ModuleDirection.BEARISH
            else -> ModuleDirection.NEUTRAL
        }

        val status = when {
            direction == ModuleDirection.BULLISH && slopeUp -> ConfirmationStatus.CONFIRMED
            direction == ModuleDirection.BEARISH && slopeDown -> ConfirmationStatus.CONFIRMED
            direction != ModuleDirection.NEUTRAL -> ConfirmationStatus.SUPPORTIVE
            else -> ConfirmationStatus.NEUTRAL
        }

        val stretchNote = if (abs(sigmaDeviation) >= 2.0) " (Extended ${String.format(Locale.US, "%+.1fσ", sigmaDeviation)})" else ""
        val explanation = buildString {
            append("Session VWAP ${String.format(Locale.US, "%.2f", sessionVwap)}")
            append(" (${String.format(Locale.US, "%+.2f%%", distancePct)}, ${String.format(Locale.US, "%+.2fσ", sigmaDeviation)})")
            if (anchoredVwap != null) {
                append(" • Anchored ($anchorLabel): ${String.format(Locale.US, "%.2f", anchoredVwap)}")
            }
            append(stretchNote)
        }

        return VwapAnalysis(
            sessionVwap = sessionVwap,
            anchoredVwap = anchoredVwap,
            anchoredLabel = anchorLabel,
            upperBand1Sigma = upper1,
            lowerBand1Sigma = lower1,
            upperBand2Sigma = upper2,
            lowerBand2Sigma = lower2,
            sigmaDeviation = sigmaDeviation,
            priceDistancePct = distancePct,
            vwapSlopeUp = slopeUp,
            vwapSlopeDown = slopeDown,
            direction = direction,
            confirmationStatus = status,
            dataQuality = ModuleDataQuality.VALID,
            explanation = explanation
        )
    }

    private fun computeVwapSeries(candles: List<Candle>, startIdx: Int): List<Double?> {
        if (startIdx !in candles.indices) return emptyList()
        var cumPv = 0.0
        var cumVol = 0.0
        val out = mutableListOf<Double?>()
        for (i in startIdx..candles.lastIndex) {
            val c = candles[i]
            val vol = c.volume.coerceAtLeast(0.0)
            cumPv += typicalPrice(c) * vol
            cumVol += vol
            out += if (cumVol > 0.0) cumPv / cumVol else null
        }
        return out
    }

    private fun typicalPrice(c: Candle): Double = (c.high + c.low + c.close) / 3.0

    private fun unavailableVwap(reason: String) = VwapAnalysis(
        sessionVwap = 0.0,
        anchoredVwap = null,
        anchoredLabel = null,
        upperBand1Sigma = 0.0,
        lowerBand1Sigma = 0.0,
        upperBand2Sigma = 0.0,
        lowerBand2Sigma = 0.0,
        sigmaDeviation = 0.0,
        priceDistancePct = 0.0,
        vwapSlopeUp = false,
        vwapSlopeDown = false,
        direction = ModuleDirection.NEUTRAL,
        confirmationStatus = ConfirmationStatus.UNAVAILABLE,
        dataQuality = ModuleDataQuality.UNAVAILABLE,
        explanation = reason
    )
}
