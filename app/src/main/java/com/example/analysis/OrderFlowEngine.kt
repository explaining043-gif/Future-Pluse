package com.example.analysis

import com.example.model.Candle
import com.example.model.ConfirmationStatus
import com.example.model.ExecutedTrade
import com.example.model.MarketFeedSource
import com.example.model.ModuleDataQuality
import com.example.model.ModuleDirection
import com.example.model.OrderBookSnapshot
import com.example.model.OrderFlowAnalysis
import java.util.Locale
import kotlin.math.abs

/**
 * Pure Binance Futures Order Flow Engine.
 * - Resting limit order book depth (Order Book Imbalance, Bid/Ask volume pressure, liquidity delta)
 *   is strictly separated from executed aggressive market trades (!isBuyerMaker vs isBuyerMaker).
 * - Missing, disconnected, or stale feeds are marked UNAVAILABLE / STALE and never fabricated.
 */
object OrderFlowEngine {

    private const val MAX_ORDER_BOOK_AGE_MS = 15_000L
    private const val MAX_EVENT_LAG_MS = 30_000L
    private const val MAX_TRADES_AGE_MS = 30_000L
    private const val DEPTH_LEVELS = 10

    data class OrderFlowInput(
        val orderBook: OrderBookSnapshot? = null,
        val previousOrderBook: OrderBookSnapshot? = null,
        val recentTrades: List<ExecutedTrade> = emptyList()
    )

    fun analyze(
        symbol: String,
        input: OrderFlowInput?,
        candles: List<Candle>,
        volumeSma20: Double?,
        feedSource: MarketFeedSource,
        nowMillis: Long = System.currentTimeMillis()
    ): OrderFlowAnalysis {
        val latestCandle = candles.lastOrNull()
        val volRatio = if (latestCandle != null && volumeSma20 != null && volumeSma20 > 0.0) {
            latestCandle.volume / volumeSma20
        } else {
            1.0
        }
        val volAnomaly = volRatio >= 1.8

        if (feedSource == MarketFeedSource.BINANCE_VISION_MIRROR) {
            return OrderFlowAnalysis(
                orderBookImbalance = null,
                bidVolumeTopLevels = 0.0,
                askVolumeTopLevels = 0.0,
                bidDepthUsd = 0.0,
                askDepthUsd = 0.0,
                spreadPct = null,
                restingLiquidityDeltaPct = null,
                aggressiveBuyVolume = null,
                aggressiveSellVolume = null,
                executedDeltaRatio = null,
                volumeAnomalyRatio = volRatio,
                volumeAnomalyDetected = volAnomaly,
                direction = ModuleDirection.NEUTRAL,
                confirmationStatus = ConfirmationStatus.UNAVAILABLE,
                dataQuality = ModuleDataQuality.UNAVAILABLE,
                staleReason = "Spot fallback active — USD-M Futures order flow unavailable",
                explanation = "Order flow disabled on Spot mirror fallback (no directional bias applied)."
            )
        }

        if (input == null) {
            return OrderFlowAnalysis(
                orderBookImbalance = null,
                bidVolumeTopLevels = 0.0,
                askVolumeTopLevels = 0.0,
                bidDepthUsd = 0.0,
                askDepthUsd = 0.0,
                spreadPct = null,
                restingLiquidityDeltaPct = null,
                aggressiveBuyVolume = null,
                aggressiveSellVolume = null,
                executedDeltaRatio = null,
                volumeAnomalyRatio = volRatio,
                volumeAnomalyDetected = volAnomaly,
                direction = ModuleDirection.NEUTRAL,
                confirmationStatus = ConfirmationStatus.UNAVAILABLE,
                dataQuality = ModuleDataQuality.UNAVAILABLE,
                staleReason = "No live order book or trade feed supplied for $symbol",
                explanation = "Live Futures order book & executed trades unavailable (neutral/unweighted)."
            )
        }

        val ob = input.orderBook
        val obPresent = ob != null && ob.bids.isNotEmpty() && ob.asks.isNotEmpty()
        val obReceivedAge = if (ob != null) nowMillis - ob.receivedAtMillis else Long.MAX_VALUE
        val obEventAge = if (ob != null && ob.eventTimeMillis > 0L) nowMillis - ob.eventTimeMillis else 0L
        val obFresh = obPresent && obReceivedAge in 0L..MAX_ORDER_BOOK_AGE_MS && obEventAge <= MAX_EVENT_LAG_MS
        val obStale = obPresent && !obFresh

        var bidVol = 0.0
        var askVol = 0.0
        var bidUsd = 0.0
        var askUsd = 0.0
        var obi: Double? = null
        var spreadPct: Double? = null
        var liquidityDeltaPct: Double? = null

        if (obFresh && ob != null) {
            val topBids = ob.bids.sortedByDescending { it.price }.take(DEPTH_LEVELS)
            val topAsks = ob.asks.sortedBy { it.price }.take(DEPTH_LEVELS)
            bidVol = topBids.sumOf { it.quantity.coerceAtLeast(0.0) }
            askVol = topAsks.sumOf { it.quantity.coerceAtLeast(0.0) }
            bidUsd = topBids.sumOf { it.price * it.quantity.coerceAtLeast(0.0) }
            askUsd = topAsks.sumOf { it.price * it.quantity.coerceAtLeast(0.0) }
            val totalDepth = bidVol + askVol
            if (totalDepth > 0.0) {
                obi = ((bidVol - askVol) / totalDepth).coerceIn(-1.0, 1.0)
            }
            val bestBid = topBids.firstOrNull()?.price ?: 0.0
            val bestAsk = topAsks.firstOrNull()?.price ?: 0.0
            val mid = (bestBid + bestAsk) / 2.0
            if (bestBid > 0.0 && bestAsk >= bestBid && mid > 0.0) {
                spreadPct = ((bestAsk - bestBid) / mid) * 100.0
            }

            val prev = input.previousOrderBook
            if (prev != null && prev.bids.isNotEmpty() && prev.asks.isNotEmpty()) {
                val prevTotal = prev.bids.take(DEPTH_LEVELS).sumOf { it.quantity } +
                    prev.asks.take(DEPTH_LEVELS).sumOf { it.quantity }
                if (prevTotal > 0.0) {
                    liquidityDeltaPct = ((totalDepth - prevTotal) / prevTotal) * 100.0
                }
            }
        }

        val validTrades = input.recentTrades.filter {
            it.price.isFinite() && it.price > 0.0 && it.quantity.isFinite() && it.quantity > 0.0
        }
        val latestTradeTime = validTrades.maxOfOrNull { it.timestampMillis }
        val tradesFresh = latestTradeTime != null && (nowMillis - latestTradeTime) <= MAX_TRADES_AGE_MS
        val tradesStale = validTrades.isNotEmpty() && !tradesFresh

        var aggBuy: Double? = null
        var aggSell: Double? = null
        var executedDeltaRatio: Double? = null

        if (tradesFresh) {
            val buySum = validTrades.filter { !it.isBuyerMaker }.sumOf { it.quoteQty.takeIf { q -> q > 0.0 } ?: (it.price * it.quantity) }
            val sellSum = validTrades.filter { it.isBuyerMaker }.sumOf { it.quoteQty.takeIf { q -> q > 0.0 } ?: (it.price * it.quantity) }
            aggBuy = buySum
            aggSell = sellSum
            val totalExec = buySum + sellSum
            if (totalExec > 0.0) {
                executedDeltaRatio = ((buySum - sellSum) / totalExec).coerceIn(-1.0, 1.0)
            }
        }

        val staleReason = buildList {
            if (obStale) add("Order book stale (${(obReceivedAge / 1000L).coerceAtLeast(1L)}s old)")
            else if (!obPresent) add("Order book missing")
            if (tradesStale) add("Executed trade stream stale")
            else if (validTrades.isEmpty()) add("Executed trade feed unavailable")
        }.takeIf { it.isNotEmpty() && (!obFresh || !tradesFresh) }?.joinToString("; ")

        val dataQuality = when {
            obFresh && tradesFresh -> ModuleDataQuality.VALID
            obFresh || tradesFresh -> ModuleDataQuality.PARTIAL
            obStale || tradesStale -> ModuleDataQuality.STALE
            else -> ModuleDataQuality.UNAVAILABLE
        }

        if (dataQuality == ModuleDataQuality.UNAVAILABLE || dataQuality == ModuleDataQuality.STALE) {
            return OrderFlowAnalysis(
                orderBookImbalance = null,
                bidVolumeTopLevels = 0.0,
                askVolumeTopLevels = 0.0,
                bidDepthUsd = 0.0,
                askDepthUsd = 0.0,
                spreadPct = null,
                restingLiquidityDeltaPct = null,
                aggressiveBuyVolume = null,
                aggressiveSellVolume = null,
                executedDeltaRatio = null,
                volumeAnomalyRatio = volRatio,
                volumeAnomalyDetected = volAnomaly,
                direction = ModuleDirection.NEUTRAL,
                confirmationStatus = ConfirmationStatus.UNAVAILABLE,
                dataQuality = dataQuality,
                staleReason = staleReason ?: "Order flow stream unavailable",
                explanation = "${dataQuality.label}: ${staleReason ?: "No fresh order book or trade data"}; excluded from directional bias."
            )
        }

        // Combine resting OBI and executed aggressive trade delta without conflating them
        val weightedSignal = when {
            obi != null && executedDeltaRatio != null -> (executedDeltaRatio * 0.62) + (obi * 0.38)
            executedDeltaRatio != null -> executedDeltaRatio
            obi != null -> obi * 0.70 // Resting book alone has capped conviction without tape confirmation
            else -> 0.0
        }

        val obiOpposesTape = obi != null && executedDeltaRatio != null &&
            abs(obi) >= 0.25 && abs(executedDeltaRatio) >= 0.20 &&
            (obi * executedDeltaRatio < 0.0)

        val direction = when {
            obiOpposesTape && abs(executedDeltaRatio ?: 0.0) < 0.35 -> ModuleDirection.NEUTRAL
            weightedSignal >= 0.14 -> ModuleDirection.BULLISH
            weightedSignal <= -0.14 -> ModuleDirection.BEARISH
            else -> ModuleDirection.NEUTRAL
        }

        val status = when {
            direction == ModuleDirection.NEUTRAL -> ConfirmationStatus.NEUTRAL
            dataQuality == ModuleDataQuality.VALID && abs(weightedSignal) >= 0.28 && !obiOpposesTape -> ConfirmationStatus.CONFIRMED
            else -> ConfirmationStatus.SUPPORTIVE
        }

        val explanation = buildString {
            obi?.let {
                append("Resting OBI ${String.format(Locale.US, "%+.0f%%", it * 100.0)}")
                append(" (Bid $${formatUsdCompact(bidUsd)} vs Ask $${formatUsdCompact(askUsd)})")
            } ?: append("Resting OBI unavailable")
            append(" | ")
            executedDeltaRatio?.let {
                append("Executed Delta ${String.format(Locale.US, "%+.0f%%", it * 100.0)}")
            } ?: append("Executed trades unavailable")
            if (volAnomaly) {
                append(" • Vol Anomaly ${String.format(Locale.US, "%.2fx", volRatio)}")
            }
            if (obiOpposesTape) {
                append(" • Divergence: resting wall opposes executed tape")
            }
        }

        return OrderFlowAnalysis(
            orderBookImbalance = obi,
            bidVolumeTopLevels = bidVol,
            askVolumeTopLevels = askVol,
            bidDepthUsd = bidUsd,
            askDepthUsd = askUsd,
            spreadPct = spreadPct,
            restingLiquidityDeltaPct = liquidityDeltaPct,
            aggressiveBuyVolume = aggBuy,
            aggressiveSellVolume = aggSell,
            executedDeltaRatio = executedDeltaRatio,
            volumeAnomalyRatio = volRatio,
            volumeAnomalyDetected = volAnomaly,
            direction = direction,
            confirmationStatus = status,
            dataQuality = dataQuality,
            staleReason = staleReason,
            explanation = explanation
        )
    }

    private fun formatUsdCompact(usd: Double): String = when {
        usd >= 1_000_000.0 -> String.format(Locale.US, "%.2fM", usd / 1_000_000.0)
        usd >= 1_000.0 -> String.format(Locale.US, "%.1fK", usd / 1_000.0)
        else -> String.format(Locale.US, "%.0f", usd)
    }
}
