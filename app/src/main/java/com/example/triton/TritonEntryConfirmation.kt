package com.example.triton

import com.example.model.Candle
import com.example.model.MarketFeedSource
import com.example.model.TickerSnapshot

/**
 * Classic TRITON entry confirmation and data freshness gate.
 * Rejects stale, incomplete, non-finite, or spot-fallback data before scoring runs.
 */
object TritonEntryConfirmation {

    fun validateInput(
        symbol: String,
        ticker: TickerSnapshot,
        rawCandles: List<Candle>,
        nowMillis: Long,
        allowStaleHistorical: Boolean,
        config: TritonConfiguration = TritonConfiguration.DEFAULT
    ): Pair<List<Candle>, TritonEntryGateResult> {
        if (symbol.isBlank() || !ticker.lastPrice.isFinite() || ticker.lastPrice <= 0.0) {
            return emptyList<Candle>() to TritonEntryGateResult(
                allowed = false,
                rejectionStatus = TritonSignalStatus.REJECTED_DATA_INVALID,
                reason = "Invalid symbol or ticker price for $symbol."
            )
        }
        val sorted = rawCandles
            .filter {
                it.open.isFinite() && it.high.isFinite() && it.low.isFinite() && it.close.isFinite() &&
                    it.close > 0.0 && it.high >= it.low
            }
            .sortedBy { it.openTime }
        val closed = if (allowStaleHistorical) sorted else sorted.filter { it.closeTime <= nowMillis }

        if (closed.size < config.minClosedCandles) {
            return closed to TritonEntryGateResult(
                allowed = false,
                rejectionStatus = TritonSignalStatus.REJECTED_DATA_INVALID,
                reason = "Need >= ${config.minClosedCandles} closed candles for TRITON (found ${closed.size})."
            )
        }
        if (!allowStaleHistorical) {
            val ageMs = nowMillis - closed.last().closeTime
            if (ageMs > config.maxCandleAgeMs) {
                return closed to TritonEntryGateResult(
                    allowed = false,
                    rejectionStatus = TritonSignalStatus.REJECTED_DATA_INVALID,
                    reason = "Market data is stale (${ageMs / 60_000L}m old)."
                )
            }
        }
        if (ticker.feedSource == MarketFeedSource.BINANCE_VISION_MIRROR) {
            return closed to TritonEntryGateResult(
                allowed = false,
                rejectionStatus = TritonSignalStatus.REJECTED_SPOT_FALLBACK,
                reason = "Spot fallback mirror active — TRITON Futures signals disabled."
            )
        }
        return closed to TritonEntryGateResult(allowed = true)
    }

    fun classifyDirection(
        clampedScore: Int,
        config: TritonConfiguration = TritonConfiguration.DEFAULT
    ): TritonDirection = when {
        clampedScore >= config.strongDirectionalScoreThreshold -> TritonDirection.STRONG_LONG
        clampedScore >= config.directionalScoreThreshold -> TritonDirection.LONG
        clampedScore <= -config.strongDirectionalScoreThreshold -> TritonDirection.STRONG_SHORT
        clampedScore <= -config.directionalScoreThreshold -> TritonDirection.SHORT
        else -> TritonDirection.NEUTRAL
    }
}
