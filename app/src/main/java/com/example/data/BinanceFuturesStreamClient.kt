package com.example.data

import com.example.model.Candle
import com.example.model.ExecutedTrade
import com.example.model.LiveKlineUpdate
import com.example.model.MarketPriceTick
import com.example.model.OrderBookLevel
import com.example.model.OrderBookSnapshot
import com.example.model.Timeframe
import com.example.model.TrackingConnectionStatus
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

internal data class WsKlinePayloadDto(
    @Json(name = "t") val openTime: Long? = null,
    @Json(name = "T") val closeTime: Long? = null,
    @Json(name = "s") val symbol: String? = null,
    @Json(name = "i") val interval: String? = null,
    @Json(name = "o") val open: String? = null,
    @Json(name = "c") val close: String? = null,
    @Json(name = "h") val high: String? = null,
    @Json(name = "l") val low: String? = null,
    @Json(name = "v") val volume: String? = null,
    @Json(name = "q") val quoteVolume: String? = null,
    @Json(name = "n") val trades: Long? = null,
    @Json(name = "x") val isClosed: Boolean? = null
)

internal data class WsStreamEnvelopeDto(
    @Json(name = "stream") val stream: String? = null,
    @Json(name = "data") val data: WsStreamPayloadDto? = null,
    @Json(name = "e") val eventType: String? = null,
    @Json(name = "E") val eventTime: Long? = null,
    @Json(name = "s") val symbol: String? = null,
    @Json(name = "p") val markPrice: String? = null,
    @Json(name = "c") val lastPrice: String? = null,
    @Json(name = "b") val bidsShort: List<List<String>>? = null,
    @Json(name = "a") val asksShort: List<List<String>>? = null,
    @Json(name = "bids") val bidsLong: List<List<String>>? = null,
    @Json(name = "asks") val asksLong: List<List<String>>? = null,
    @Json(name = "q") val tradeQty: String? = null,
    @Json(name = "T") val tradeTime: Long? = null,
    @Json(name = "m") val isBuyerMaker: Boolean? = null,
    @Json(name = "k") val kline: WsKlinePayloadDto? = null
)

internal data class WsStreamPayloadDto(
    @Json(name = "e") val eventType: String? = null,
    @Json(name = "E") val eventTime: Long? = null,
    @Json(name = "s") val symbol: String? = null,
    @Json(name = "p") val markPrice: String? = null,
    @Json(name = "c") val lastPrice: String? = null,
    @Json(name = "b") val bidsShort: List<List<String>>? = null,
    @Json(name = "a") val asksShort: List<List<String>>? = null,
    @Json(name = "bids") val bidsLong: List<List<String>>? = null,
    @Json(name = "asks") val asksLong: List<List<String>>? = null,
    @Json(name = "q") val tradeQty: String? = null,
    @Json(name = "T") val tradeTime: Long? = null,
    @Json(name = "m") val isBuyerMaker: Boolean? = null,
    @Json(name = "k") val kline: WsKlinePayloadDto? = null
)

data class WebSocketDiagnostics(
    val connectionStatus: TrackingConnectionStatus = TrackingConnectionStatus.DISCONNECTED,
    val endpointUrl: String? = null,
    val lastMessageReceivedLocalMillis: Long? = null,
    val lastEventServerMillis: Long? = null,
    val reconnectAttempts: Int = 0,
    val lastErrorMessage: String? = null
) {
    fun isStale(nowMillis: Long = System.currentTimeMillis(), maxSilenceMs: Long = 20_000L): Boolean {
        val last = lastMessageReceivedLocalMillis ?: return false
        return (nowMillis - last) > maxSilenceMs
    }
}

internal sealed interface ParsedOrderFlowEvent {
    data class Depth(val snapshot: OrderBookSnapshot) : ParsedOrderFlowEvent
    data class Trade(val symbol: String, val trade: ExecutedTrade) : ParsedOrderFlowEvent
}

class BinanceFuturesStreamClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(true)
        .build(),
    private val localClockMillis: () -> Long = { System.currentTimeMillis() }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _ticks = MutableSharedFlow<MarketPriceTick>(extraBufferCapacity = 64)
    val ticks: SharedFlow<MarketPriceTick> = _ticks.asSharedFlow()

    private val _klineUpdates = MutableSharedFlow<LiveKlineUpdate>(extraBufferCapacity = 32)
    val klineUpdates: SharedFlow<LiveKlineUpdate> = _klineUpdates.asSharedFlow()

    private val _connectionState = MutableStateFlow(TrackingConnectionStatus.DISCONNECTED)
    val connectionState: StateFlow<TrackingConnectionStatus> = _connectionState.asStateFlow()

    private val _diagnostics = MutableStateFlow(WebSocketDiagnostics())
    val diagnostics: StateFlow<WebSocketDiagnostics> = _diagnostics.asStateFlow()

    private var activeSymbols: Set<String> = emptySet()
    private var activeOrderFlowSymbol: String? = null
    private var activeChartTimeframe: Timeframe? = null
    private var webSocket: WebSocket? = null
    private val activeConnectionId = AtomicLong(0L)
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0
    private var shouldBeConnected = false

    private val latestOrderBooks = ConcurrentHashMap<String, OrderBookSnapshot>()
    private val previousOrderBooks = ConcurrentHashMap<String, OrderBookSnapshot>()
    private val recentTradesBySymbol = ConcurrentHashMap<String, ArrayDeque<ExecutedTrade>>()
    private val lastTradeTickEmitMillis = ConcurrentHashMap<String, Long>()

    @Synchronized
    fun updateSubscriptions(symbols: Set<String>) {
        updateAllSubscriptions(symbols, activeOrderFlowSymbol, activeChartTimeframe)
    }

    @Synchronized
    fun setChartOrderFlowSymbol(symbol: String?) {
        setActiveChartStream(symbol, activeChartTimeframe)
    }

    @Synchronized
    fun setActiveChartStream(symbol: String?, timeframe: Timeframe?) {
        val clean = symbol?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
        if (clean != activeOrderFlowSymbol) {
            clearOrderFlowBuffers()
        }
        updateAllSubscriptions(activeSymbols, clean, timeframe)
    }

    @Synchronized
    fun clearChartStreamOnly() {
        if (activeOrderFlowSymbol == null && activeChartTimeframe == null) return
        clearOrderFlowBuffers()
        updateAllSubscriptions(activeSymbols, null, null)
    }

    @Synchronized
    fun ensureConnectedIfSubscribed() {
        if (activeSymbols.isEmpty() && activeOrderFlowSymbol == null) return
        if (webSocket == null && reconnectJob?.isActive != true) {
            shouldBeConnected = true
            connectInternal(activeSymbols, activeOrderFlowSymbol, activeChartTimeframe)
        }
    }

    @Synchronized
    private fun updateAllSubscriptions(
        symbols: Set<String>,
        orderFlowSymbol: String?,
        chartTimeframe: Timeframe?
    ) {
        val normalized = symbols.map { it.trim().uppercase() }.filter { it.isNotBlank() }.toSet()
        val normalizedOf = orderFlowSymbol?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
        if (normalized == activeSymbols &&
            normalizedOf == activeOrderFlowSymbol &&
            chartTimeframe == activeChartTimeframe &&
            ((normalized.isEmpty() && normalizedOf == null) || webSocket != null)
        ) {
            return
        }
        activeSymbols = normalized
        activeOrderFlowSymbol = normalizedOf
        activeChartTimeframe = chartTimeframe
        reconnectAttempt = 0
        reconnectJob?.cancel()
        closeSocketOnly()

        if (normalized.isEmpty() && normalizedOf == null) {
            shouldBeConnected = false
            _connectionState.value = TrackingConnectionStatus.DISCONNECTED
            _diagnostics.value = _diagnostics.value.copy(
                connectionStatus = TrackingConnectionStatus.DISCONNECTED,
                reconnectAttempts = 0
            )
            return
        }
        shouldBeConnected = true
        connectInternal(normalized, normalizedOf, chartTimeframe)
    }

    fun getOrderBookPair(symbol: String): Pair<OrderBookSnapshot?, OrderBookSnapshot?> {
        val clean = symbol.trim().uppercase()
        return latestOrderBooks[clean] to previousOrderBooks[clean]
    }

    fun getRecentExecutedTrades(
        symbol: String,
        maxAgeMillis: Long = 60_000L,
        nowMillis: Long = localClockMillis()
    ): List<ExecutedTrade> {
        val clean = symbol.trim().uppercase()
        val queue = recentTradesBySymbol[clean] ?: return emptyList()
        synchronized(queue) {
            val cutoff = nowMillis - maxAgeMillis
            while (queue.isNotEmpty() && queue.first().timestampMillis < cutoff) {
                queue.removeFirst()
            }
            return queue.toList()
        }
    }

    private fun clearOrderFlowBuffers() {
        latestOrderBooks.clear()
        previousOrderBooks.clear()
        recentTradesBySymbol.clear()
    }

    @Synchronized
    fun disconnect() {
        shouldBeConnected = false
        activeSymbols = emptySet()
        activeOrderFlowSymbol = null
        activeChartTimeframe = null
        clearOrderFlowBuffers()
        reconnectJob?.cancel()
        closeSocketOnly()
        _connectionState.value = TrackingConnectionStatus.DISCONNECTED
        _diagnostics.value = _diagnostics.value.copy(
            connectionStatus = TrackingConnectionStatus.DISCONNECTED,
            reconnectAttempts = 0
        )
    }

    private fun closeSocketOnly() {
        activeConnectionId.incrementAndGet()
        val previous = webSocket
        webSocket = null
        runCatching { previous?.close(1000, "Resubscribe") }
    }

    private fun connectInternal(
        symbols: Set<String>,
        orderFlowSymbol: String?,
        chartTimeframe: Timeframe?
    ) {
        if (!shouldBeConnected || (symbols.isEmpty() && orderFlowSymbol == null)) return
        val tickerSymbols = (symbols + listOfNotNull(orderFlowSymbol)).distinct()
        val priceStreams = tickerSymbols.flatMap { sym ->
            val lower = sym.lowercase()
            listOf("${lower}@markPrice@1s", "${lower}@miniTicker")
        }
        val chartStreams = if (orderFlowSymbol != null) {
            val lower = orderFlowSymbol.lowercase()
            buildList {
                add("${lower}@depth20@500ms")
                add("${lower}@aggTrade")
                if (chartTimeframe != null) {
                    add("${lower}@kline_${chartTimeframe.code}")
                }
            }
        } else {
            emptyList()
        }
        val streams = (priceStreams + chartStreams).distinct().joinToString("/")
        val url = "wss://fstream.binance.com/stream?streams=$streams"

        _connectionState.value = TrackingConnectionStatus.RECONNECTING
        _diagnostics.value = _diagnostics.value.copy(
            connectionStatus = TrackingConnectionStatus.RECONNECTING,
            endpointUrl = url,
            reconnectAttempts = reconnectAttempt
        )

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "FuturesPulse-Android/1.0")
            .build()

        val connId = activeConnectionId.incrementAndGet()
        val createdSocket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    synchronized(this@BinanceFuturesStreamClient) {
                        if (connId != activeConnectionId.get() || !shouldBeConnected) return
                        this@BinanceFuturesStreamClient.webSocket = webSocket
                        if (_connectionState.value == TrackingConnectionStatus.CONNECTED_WS &&
                            reconnectAttempt == 0 &&
                            _diagnostics.value.lastErrorMessage == null
                        ) {
                            return
                        }
                        reconnectAttempt = 0
                        _connectionState.value = TrackingConnectionStatus.CONNECTED_WS
                        _diagnostics.value = _diagnostics.value.copy(
                            connectionStatus = TrackingConnectionStatus.CONNECTED_WS,
                            reconnectAttempts = 0,
                            lastErrorMessage = null
                        )
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (connId != activeConnectionId.get() || !shouldBeConnected) return
                    val now = localClockMillis()
                    if (_connectionState.value != TrackingConnectionStatus.CONNECTED_WS) {
                        _connectionState.value = TrackingConnectionStatus.CONNECTED_WS
                    }

                    val kline = parseKlineStreamMessage(text, now)
                    if (kline != null) {
                        _klineUpdates.tryEmit(kline)
                        _ticks.tryEmit(
                            MarketPriceTick(
                                symbol = kline.symbol,
                                lastPrice = kline.candle.close,
                                markPrice = null,
                                timestampMillis = kline.eventTimeMillis,
                                source = TrackingConnectionStatus.CONNECTED_WS
                            )
                        )
                        updateMessageDiagnostics(now, kline.eventTimeMillis)
                        return
                    }

                    val tick = parseCombinedStreamMessage(text, now)
                    if (tick != null) {
                        _ticks.tryEmit(tick)
                        updateMessageDiagnostics(now, tick.timestampMillis)
                        return
                    }

                    when (val ofEvent = parseOrderFlowStreamMessage(text, now)) {
                        is ParsedOrderFlowEvent.Depth -> {
                            val sym = ofEvent.snapshot.symbol
                            latestOrderBooks[sym]?.let { prev -> previousOrderBooks[sym] = prev }
                            latestOrderBooks[sym] = ofEvent.snapshot
                            updateMessageDiagnostics(now, ofEvent.snapshot.eventTimeMillis)
                        }
                        is ParsedOrderFlowEvent.Trade -> {
                            val queue = recentTradesBySymbol.getOrPut(ofEvent.symbol) { ArrayDeque() }
                            synchronized(queue) {
                                queue.addLast(ofEvent.trade)
                                while (queue.size > 300) {
                                    queue.removeFirst()
                                }
                            }
                            val lastEmit = lastTradeTickEmitMillis[ofEvent.symbol] ?: 0L
                            if (now - lastEmit >= 500L) {
                                lastTradeTickEmitMillis[ofEvent.symbol] = now
                                _ticks.tryEmit(
                                    MarketPriceTick(
                                        symbol = ofEvent.symbol,
                                        lastPrice = ofEvent.trade.price,
                                        markPrice = null,
                                        timestampMillis = ofEvent.trade.timestampMillis,
                                        source = TrackingConnectionStatus.CONNECTED_WS
                                    )
                                )
                            }
                            updateMessageDiagnostics(now, ofEvent.trade.timestampMillis)
                        }
                        null -> updateMessageDiagnostics(now, null)
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    if (connId == activeConnectionId.get()) {
                        runCatching { webSocket.close(1000, null) }
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    synchronized(this@BinanceFuturesStreamClient) {
                        if (connId != activeConnectionId.get()) return
                        handleDisconnect(reason.takeIf { it.isNotBlank() } ?: "WebSocket closed ($code)")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    synchronized(this@BinanceFuturesStreamClient) {
                        if (connId != activeConnectionId.get()) return
                        val err = formatWebSocketFailure(response?.code, t)
                        handleDisconnect(err)
                    }
                }
            }
        )
        if (connId == activeConnectionId.get() && shouldBeConnected) {
            webSocket = createdSocket
        } else {
            runCatching { createdSocket.close(1000, "Stale connection") }
        }
    }

    private fun updateMessageDiagnostics(localNow: Long, eventServerMillis: Long?) {
        _diagnostics.value = _diagnostics.value.copy(
            connectionStatus = TrackingConnectionStatus.CONNECTED_WS,
            lastMessageReceivedLocalMillis = localNow,
            lastEventServerMillis = eventServerMillis ?: _diagnostics.value.lastEventServerMillis,
            lastErrorMessage = null
        )
    }

    private fun handleDisconnect(errorReason: String? = null) {
        activeConnectionId.incrementAndGet()
        webSocket = null
        clearOrderFlowBuffers()
        if (!shouldBeConnected || (activeSymbols.isEmpty() && activeOrderFlowSymbol == null)) {
            _connectionState.value = TrackingConnectionStatus.DISCONNECTED
            _diagnostics.value = _diagnostics.value.copy(
                connectionStatus = TrackingConnectionStatus.DISCONNECTED,
                lastErrorMessage = errorReason
            )
            return
        }
        _connectionState.value = TrackingConnectionStatus.RECONNECTING
        reconnectJob?.cancel()
        val symbolsSnapshot = activeSymbols
        val ofSymbolSnapshot = activeOrderFlowSymbol
        val tfSnapshot = activeChartTimeframe
        val delayMs = min(30_000L, 2_000L * (1L shl reconnectAttempt.coerceAtMost(4)))
        reconnectAttempt += 1
        _diagnostics.value = _diagnostics.value.copy(
            connectionStatus = TrackingConnectionStatus.RECONNECTING,
            reconnectAttempts = reconnectAttempt,
            lastErrorMessage = errorReason
        )
        reconnectJob = scope.launch {
            delay(delayMs)
            synchronized(this@BinanceFuturesStreamClient) {
                if (shouldBeConnected && activeSymbols == symbolsSnapshot &&
                    activeOrderFlowSymbol == ofSymbolSnapshot &&
                    activeChartTimeframe == tfSnapshot &&
                    webSocket == null
                ) {
                    connectInternal(symbolsSnapshot, ofSymbolSnapshot, tfSnapshot)
                }
            }
        }
    }

    companion object {
        private val moshi: Moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
        private val envelopeAdapter = moshi.adapter(WsStreamEnvelopeDto::class.java)

        internal fun formatWebSocketFailure(httpCode: Int?, t: Throwable): String {
            return when {
                httpCode == 451 -> "Binance market stream blocked in this region (HTTP 451); REST fallback active."
                httpCode != null -> "Binance market stream HTTP $httpCode (${t.message ?: "handshake failed"})"
                t is java.net.UnknownHostException -> "Binance market stream DNS unreachable (offline or blocked)."
                t is java.net.SocketTimeoutException -> "Binance market stream timed out; retrying."
                t is javax.net.ssl.SSLException -> "Binance market stream TLS/SSL error (${t.message ?: "proxy/cert"})."
                else -> "Binance market stream error: ${t.message ?: t::class.java.simpleName}"
            }
        }

        fun parseCombinedStreamMessage(
            jsonText: String,
            fallbackTimestampMillis: Long = System.currentTimeMillis()
        ): MarketPriceTick? {
            return runCatching {
                val env = envelopeAdapter.fromJson(jsonText) ?: return@runCatching null
                val eventType = env.data?.eventType ?: env.eventType.orEmpty()
                val symbol = (env.data?.symbol ?: env.symbol).orEmpty().trim().uppercase()
                if (symbol.isBlank()) return@runCatching null
                val rawTime = env.data?.eventTime ?: env.eventTime
                val eventTime = rawTime?.takeIf { it > 0L } ?: fallbackTimestampMillis

                when (eventType) {
                    "markPriceUpdate" -> {
                        val rawMark = env.data?.markPrice ?: env.markPrice
                        val mark = rawMark?.toDoubleOrNull()
                            ?.takeIf { it.isFinite() && it > 0.0 } ?: return@runCatching null
                        MarketPriceTick(
                            symbol = symbol,
                            lastPrice = null,
                            markPrice = mark,
                            timestampMillis = eventTime,
                            source = TrackingConnectionStatus.CONNECTED_WS
                        )
                    }
                    "24hrMiniTicker" -> {
                        val rawLast = env.data?.lastPrice ?: env.lastPrice
                        val last = rawLast?.toDoubleOrNull()
                            ?.takeIf { it.isFinite() && it > 0.0 } ?: return@runCatching null
                        MarketPriceTick(
                            symbol = symbol,
                            lastPrice = last,
                            markPrice = null,
                            timestampMillis = eventTime,
                            source = TrackingConnectionStatus.CONNECTED_WS
                        )
                    }
                    else -> null
                }
            }.getOrNull()
        }

        fun parseKlineStreamMessage(
            jsonText: String,
            fallbackTimestampMillis: Long = System.currentTimeMillis()
        ): LiveKlineUpdate? {
            return runCatching {
                val env = envelopeAdapter.fromJson(jsonText) ?: return@runCatching null
                val eventType = env.data?.eventType ?: env.eventType.orEmpty()
                val streamName = env.stream.orEmpty()
                if (eventType != "kline" && !streamName.contains("@kline_")) return@runCatching null
                val k = env.data?.kline ?: env.kline ?: return@runCatching null
                val symbol = (k.symbol ?: env.data?.symbol ?: env.symbol ?: streamName.substringBefore('@'))
                    .trim()
                    .uppercase()
                if (symbol.isBlank()) return@runCatching null
                val interval = (k.interval ?: streamName.substringAfter("@kline_", "")).trim()
                if (interval.isBlank()) return@runCatching null
                val openTime = k.openTime ?: return@runCatching null
                val closeTime = k.closeTime ?: return@runCatching null
                val open = k.open?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return@runCatching null
                val high = k.high?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return@runCatching null
                val low = k.low?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return@runCatching null
                val close = k.close?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return@runCatching null
                val volume = k.volume?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                val quoteVol = k.quoteVolume?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                val eventTime = (env.data?.eventTime ?: env.eventTime)?.takeIf { it > 0L } ?: fallbackTimestampMillis
                LiveKlineUpdate(
                    symbol = symbol,
                    timeframeCode = interval,
                    candle = Candle(
                        openTime = openTime,
                        open = open,
                        high = high,
                        low = low,
                        close = close,
                        volume = volume,
                        closeTime = closeTime,
                        quoteVolume = quoteVol,
                        trades = k.trades ?: 0L
                    ),
                    isClosed = k.isClosed == true,
                    eventTimeMillis = eventTime
                )
            }.getOrNull()
        }

        internal fun parseOrderFlowStreamMessage(
            jsonText: String,
            fallbackTimestampMillis: Long = System.currentTimeMillis()
        ): ParsedOrderFlowEvent? {
            return runCatching {
                val env = envelopeAdapter.fromJson(jsonText) ?: return@runCatching null
                val streamName = env.stream.orEmpty()
                val eventType = env.data?.eventType ?: env.eventType.orEmpty()
                val symbolFromStream = streamName.substringBefore('@').trim().uppercase()
                val symbol = (env.data?.symbol ?: env.symbol ?: symbolFromStream).trim().uppercase()
                if (symbol.isBlank()) return@runCatching null
                val eventTime = (env.data?.eventTime ?: env.eventTime)?.takeIf { it > 0L } ?: fallbackTimestampMillis

                when {
                    eventType == "depthUpdate" || streamName.contains("@depth") -> {
                        val rawBids = env.data?.bidsShort ?: env.data?.bidsLong ?: env.bidsShort ?: env.bidsLong ?: return@runCatching null
                        val rawAsks = env.data?.asksShort ?: env.data?.asksLong ?: env.asksShort ?: env.asksLong ?: return@runCatching null
                        val bids = rawBids.mapNotNull { parseLevel(it) }
                        val asks = rawAsks.mapNotNull { parseLevel(it) }
                        if (bids.isEmpty() || asks.isEmpty()) return@runCatching null
                        ParsedOrderFlowEvent.Depth(
                            OrderBookSnapshot(
                                symbol = symbol,
                                bids = bids,
                                asks = asks,
                                eventTimeMillis = eventTime,
                                receivedAtMillis = fallbackTimestampMillis,
                                source = "WS"
                            )
                        )
                    }
                    eventType == "aggTrade" || eventType == "trade" || streamName.contains("@aggTrade") -> {
                        val price = (env.data?.markPrice ?: env.markPrice)?.toDoubleOrNull()
                            ?.takeIf { it.isFinite() && it > 0.0 } ?: return@runCatching null
                        val qty = (env.data?.tradeQty ?: env.tradeQty)?.toDoubleOrNull()
                            ?.takeIf { it.isFinite() && it > 0.0 } ?: return@runCatching null
                        val tradeTime = (env.data?.tradeTime ?: env.tradeTime)?.takeIf { it > 0L } ?: eventTime
                        val isBuyerMaker = env.data?.isBuyerMaker ?: env.isBuyerMaker ?: return@runCatching null
                        ParsedOrderFlowEvent.Trade(
                            symbol = symbol,
                            trade = ExecutedTrade(
                                price = price,
                                quantity = qty,
                                quoteQty = price * qty,
                                timestampMillis = tradeTime,
                                isBuyerMaker = isBuyerMaker
                            )
                        )
                    }
                    else -> null
                }
            }.getOrNull()
        }

        private fun parseLevel(pair: List<String>): OrderBookLevel? {
            if (pair.size < 2) return null
            val p = pair[0].toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val q = pair[1].toDoubleOrNull()?.takeIf { it.isFinite() && qPositive(it) } ?: return null
            return OrderBookLevel(price = p, quantity = q)
        }

        private fun qPositive(v: Double): Boolean = v > 0.0
    }
}
