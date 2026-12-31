package com.example.data

import android.content.Context
import com.example.analysis.HighAccuracySignalEngine
import com.example.engine.AndroidEngineRouter
import com.example.engine.EngineId
import com.example.engine.VerifiedEngineSelection
import com.example.orion.OrionDecisionUi
import com.example.analysis.OpenInterestEngine
import com.example.analysis.OrderFlowEngine
import com.example.analysis.ReversalLifecycleTracker
import com.example.analysis.ReversalStatePersistence
import com.example.analysis.SignalStabilityPersistence
import com.example.analysis.SignalStabilityTracker
import com.example.analysis.TechnicalAnalyzer
import com.example.backtest.BacktestEngine
import com.example.model.AnalysisMode
import com.example.model.ApiRequestLog
import com.example.model.BacktestReport
import com.example.model.BotConfig
import com.example.model.CalibrationBucket
import com.example.model.Candle
import com.example.model.ChartAnalysis
import com.example.model.ExecutedTrade
import com.example.model.FeedDiagnosticsState
import com.example.model.FuturesDataOrigin
import com.example.model.LongShortRatioPoint
import com.example.model.MarketFeedSource
import com.example.model.MtfProfile
import com.example.model.OpenInterestPoint
import com.example.model.OrderBookLevel
import com.example.model.OrderBookSnapshot
import com.example.model.PerpContractInfo
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class FuturesRepository(
    private val futuresApi: BinanceFuturesApi = defaultPrimaryApi,
    private val mirrorApi: BinanceVisionMirrorApi = defaultMirrorApi,
    val stabilityTracker: SignalStabilityTracker = SignalStabilityTracker(),
    private val localClockMillis: () -> Long = { System.currentTimeMillis() },
    private val mirrorRecoveryCooldownMillis: Long = FUTURES_RETRY_COOLDOWN_MS,
    streamClient: BinanceFuturesStreamClient? = null,
    secondaryFuturesApi: BinanceFuturesApi? = null,
    private val retryDelayMillis: suspend (Long) -> Unit = { ms -> delay(ms) },
    stabilityStore: SignalStabilityPersistence? = null,
    val reversalTracker: ReversalLifecycleTracker = ReversalLifecycleTracker(),
    reversalStore: ReversalStatePersistence? = null
) {
    init {
        if (stabilityStore != null) {
            stabilityTracker.attachPersistence(stabilityStore)
        }
        if (reversalStore != null) {
            reversalTracker.attachPersistence(reversalStore)
        }
    }

    @Volatile
    private var attachedStreamClient: BinanceFuturesStreamClient? = streamClient

    private val resolvedSecondaryApi: BinanceFuturesApi? = when {
        secondaryFuturesApi != null -> secondaryFuturesApi
        futuresApi === defaultPrimaryApi -> defaultSecondaryApi
        else -> null
    }

    @Volatile
    private var preferMirror = false

    @Volatile
    private var preferSecondaryGateway = false

    @Volatile
    private var mirrorActivatedAtMillis = 0L

    @Volatile
    private var serverTimeOffsetMillis = 0L

    @Volatile
    private var lastTimeSyncLocalMillis = 0L

    @Volatile
    private var cachedPerps: List<PerpContractInfo>? = null

    private data class CachedCandles(
        val candles: List<Candle>,
        val fetchedAtMillis: Long,
        val feedSource: MarketFeedSource
    )

    private data class CachedDepth(val current: OrderBookSnapshot, val previous: OrderBookSnapshot?, val fetchedAtMillis: Long)
    private data class CachedTrades(val trades: List<ExecutedTrade>, val fetchedAtMillis: Long)
    private data class CachedOiHist(val points: List<OpenInterestPoint>, val fetchedAtMillis: Long)
    private data class CachedLsHist(val points: List<LongShortRatioPoint>, val fetchedAtMillis: Long)

    data class CachedRiskInputs(
        val atr14: Double?,
        val swingAnchorLong: Double?,
        val swingAnchorShort: Double?,
        val structuralObstacleLong: Double?,
        val structuralObstacleShort: Double?
    )

    private val htfCandleCache = ConcurrentHashMap<String, CachedCandles>()
    private val calibrationCache = ConcurrentHashMap<String, List<CalibrationBucket>>()
    private val depthCache = ConcurrentHashMap<String, CachedDepth>()
    private val tradesCache = ConcurrentHashMap<String, CachedTrades>()
    private val oiHistCache = ConcurrentHashMap<String, CachedOiHist>()
    private val lsRatioCache = ConcurrentHashMap<String, CachedLsHist>()
    private val riskInputsCache = ConcurrentHashMap<String, CachedRiskInputs>()

    private val logBuffer = ArrayDeque<ApiRequestLog>(MAX_LOG_ENTRIES)
    private val _diagnostics = MutableStateFlow(FeedDiagnosticsState())
    val diagnostics: StateFlow<FeedDiagnosticsState> = _diagnostics.asStateFlow()

    fun getCachedRiskInputs(symbol: String): CachedRiskInputs? =
        riskInputsCache[symbol.trim().uppercase()]

    private fun recordAnalysisRiskInputs(analysis: ChartAnalysis) {
        val clean = analysis.symbol.trim().uppercase()
        val atr = analysis.latestAtr.takeIf { it.isFinite() && it > 0.0 }
        val swingLong = analysis.supportLevels.maxOrNull()
        val swingShort = analysis.resistanceLevels.minOrNull()
        val refPrice = analysis.ticker.lastPrice.takeIf { it > 0.0 }
            ?: analysis.candles.lastOrNull()?.close
            ?: 0.0
        val obstacleLong = analysis.resistanceLevels.filter { it > refPrice }.minOrNull()
        val obstacleShort = analysis.supportLevels.filter { it < refPrice }.maxOrNull()
        riskInputsCache[clean] = CachedRiskInputs(
            atr14 = atr,
            swingAnchorLong = swingLong,
            swingAnchorShort = swingShort,
            structuralObstacleLong = obstacleLong,
            structuralObstacleShort = obstacleShort
        )
    }

    fun attachStreamClient(client: BinanceFuturesStreamClient) {
        attachedStreamClient = client
    }

    fun attachStabilityStore(store: SignalStabilityPersistence) {
        stabilityTracker.attachPersistence(store)
    }

    fun attachReversalStore(store: ReversalStatePersistence) {
        reversalTracker.attachPersistence(store)
    }

    suspend fun ensureStabilityRestored() {
        val now = exchangeNowMillis()
        stabilityTracker.ensureRestored(nowMillis = now)
        reversalTracker.ensureRestored(nowMillis = now)
    }

    suspend fun reloadPersistedStates() {
        val now = exchangeNowMillis()
        stabilityTracker.reloadFromPersistence(nowMillis = now)
        reversalTracker.reloadFromPersistence(nowMillis = now)
    }

    fun isUsingSpotFallback(): Boolean = preferMirror

    fun exchangeNowMillis(): Long = localClockMillis() + serverTimeOffsetMillis

    fun probeFuturesRecovery() {
        if (preferMirror) {
            preferMirror = false
            mirrorActivatedAtMillis = 0L
            clearMarketCaches()
            _diagnostics.value = _diagnostics.value.copy(
                activeFeedSource = MarketFeedSource.BINANCE_FUTURES,
                activeOrigin = if (preferSecondaryGateway && resolvedSecondaryApi != null) {
                    FuturesDataOrigin.BINANCE_FUTURES_FAILOVER
                } else {
                    FuturesDataOrigin.BINANCE_FUTURES_PRIMARY
                }
            )
        }
    }

    private fun clearMarketCaches() {
        htfCandleCache.clear()
        cachedPerps = null
        depthCache.clear()
        tradesCache.clear()
        oiHistCache.clear()
        lsRatioCache.clear()
    }

    private fun shouldUseMirrorNow(): Boolean {
        if (!preferMirror) return false
        val elapsed = localClockMillis() - mirrorActivatedAtMillis
        if (elapsed >= mirrorRecoveryCooldownMillis) {
            // Cooldown elapsed: clear stale Spot caches and probe Futures again
            preferMirror = false
            clearMarketCaches()
            return false
        }
        return true
    }

    private fun activateMirror(reason: String? = null, statusCode: Int? = null) {
        val transitioned = !preferMirror
        preferMirror = true
        mirrorActivatedAtMillis = localClockMillis()
        if (transitioned) {
            clearMarketCaches()
        }
        _diagnostics.value = _diagnostics.value.copy(
            activeFeedSource = MarketFeedSource.BINANCE_VISION_MIRROR,
            activeOrigin = FuturesDataOrigin.BINANCE_VISION_MIRROR,
            lastErrorMessage = reason ?: _diagnostics.value.lastErrorMessage,
            lastHttpStatusCode = statusCode ?: _diagnostics.value.lastHttpStatusCode
        )
    }

    private fun markFuturesHealthy(origin: FuturesDataOrigin) {
        val transitionedFromMirror = preferMirror
        preferMirror = false
        mirrorActivatedAtMillis = 0L
        preferSecondaryGateway = (origin == FuturesDataOrigin.BINANCE_FUTURES_FAILOVER)
        if (transitionedFromMirror) {
            clearMarketCaches()
        }
        _diagnostics.value = _diagnostics.value.copy(
            activeFeedSource = MarketFeedSource.BINANCE_FUTURES,
            activeOrigin = origin,
            lastErrorMessage = null,
            lastHttpStatusCode = 200,
            lastSuccessfulFuturesMillis = localClockMillis(),
            isFeedStale = false
        )
    }

    private fun appendRequestLog(entry: ApiRequestLog) {
        synchronized(logBuffer) {
            if (logBuffer.size >= MAX_LOG_ENTRIES) {
                logBuffer.removeFirst()
            }
            logBuffer.addLast(entry)
            _diagnostics.value = _diagnostics.value.copy(
                recentLogs = logBuffer.toList(),
                lastErrorMessage = if (!entry.succeeded) entry.errorMessage else _diagnostics.value.lastErrorMessage,
                lastHttpStatusCode = entry.httpStatusCode ?: _diagnostics.value.lastHttpStatusCode
            )
        }
    }

    private suspend fun <T> executeFuturesCall(
        endpoint: String,
        call: suspend (BinanceFuturesApi) -> T
    ): T {
        val gateways = buildList {
            if (preferSecondaryGateway && resolvedSecondaryApi != null) {
                add(FuturesDataOrigin.BINANCE_FUTURES_FAILOVER to resolvedSecondaryApi)
                add(FuturesDataOrigin.BINANCE_FUTURES_PRIMARY to futuresApi)
            } else {
                add(FuturesDataOrigin.BINANCE_FUTURES_PRIMARY to futuresApi)
                resolvedSecondaryApi?.let { add(FuturesDataOrigin.BINANCE_FUTURES_FAILOVER to it) }
            }
        }

        var lastError: Throwable? = null

        for ((origin, api) in gateways) {
            for (attempt in 0..MAX_RETRIES_PER_HOST) {
                val reqStart = localClockMillis()
                try {
                    val result = call(api)
                    val latency = (localClockMillis() - reqStart).coerceAtLeast(0L)
                    appendRequestLog(
                        ApiRequestLog(
                            endpoint = endpoint,
                            httpStatusCode = 200,
                            errorMessage = null,
                            requestTimestampMillis = reqStart,
                            retryAttempt = attempt,
                            dataSource = origin,
                            latencyMillis = latency,
                            succeeded = true
                        )
                    )
                    markFuturesHealthy(origin)
                    return result
                } catch (e: CancellationException) {
                    throw e
                } catch (e: HttpException) {
                    val latency = (localClockMillis() - reqStart).coerceAtLeast(0L)
                    val code = e.code()
                    val msg = sanitizeErrorMessage("HTTP $code: ${e.message()}")
                    appendRequestLog(
                        ApiRequestLog(
                            endpoint = endpoint,
                            httpStatusCode = code,
                            errorMessage = msg,
                            requestTimestampMillis = reqStart,
                            retryAttempt = attempt,
                            dataSource = origin,
                            latencyMillis = latency,
                            succeeded = false
                        )
                    )
                    lastError = e
                    val isRetryable = code == 429 || code == 418 || code in 500..599
                    if (isRetryable && attempt < MAX_RETRIES_PER_HOST) {
                        val retryAfterSec = e.response()?.headers()?.get("Retry-After")?.toLongOrNull()
                        val backoffMs = if (retryAfterSec != null && retryAfterSec > 0L) {
                            (retryAfterSec * 1000L).coerceAtMost(5_000L)
                        } else {
                            BASE_RETRY_BACKOFF_MS * (1L shl attempt)
                        }
                        retryDelayMillis(backoffMs)
                        continue
                    }
                    // Break inner retry loop to fail over to secondary Futures gateway (e.g. on 403/451 or exhausted retries)
                    break
                } catch (e: IOException) {
                    val latency = (localClockMillis() - reqStart).coerceAtLeast(0L)
                    val msg = sanitizeErrorMessage("${e::class.java.simpleName}: ${e.message}")
                    appendRequestLog(
                        ApiRequestLog(
                            endpoint = endpoint,
                            httpStatusCode = null,
                            errorMessage = msg,
                            requestTimestampMillis = reqStart,
                            retryAttempt = attempt,
                            dataSource = origin,
                            latencyMillis = latency,
                            succeeded = false
                        )
                    )
                    lastError = e
                    if (attempt < MAX_RETRIES_PER_HOST) {
                        retryDelayMillis(BASE_RETRY_BACKOFF_MS * (1L shl attempt))
                        continue
                    }
                    break
                } catch (e: Exception) {
                    val latency = (localClockMillis() - reqStart).coerceAtLeast(0L)
                    val msg = sanitizeErrorMessage("${e::class.java.simpleName}: ${e.message}")
                    appendRequestLog(
                        ApiRequestLog(
                            endpoint = endpoint,
                            httpStatusCode = null,
                            errorMessage = msg,
                            requestTimestampMillis = reqStart,
                            retryAttempt = attempt,
                            dataSource = origin,
                            latencyMillis = latency,
                            succeeded = false
                        )
                    )
                    lastError = e
                    break
                }
            }
        }

        throw lastError ?: IOException("All USD-M Futures gateways failed for $endpoint")
    }

    private suspend fun <T> executeMirrorCall(
        endpoint: String,
        call: suspend (BinanceVisionMirrorApi) -> T
    ): T {
        val reqStart = localClockMillis()
        try {
            val res = call(mirrorApi)
            val latency = (localClockMillis() - reqStart).coerceAtLeast(0L)
            appendRequestLog(
                ApiRequestLog(
                    endpoint = endpoint,
                    httpStatusCode = 200,
                    errorMessage = null,
                    requestTimestampMillis = reqStart,
                    retryAttempt = 0,
                    dataSource = FuturesDataOrigin.BINANCE_VISION_MIRROR,
                    latencyMillis = latency,
                    succeeded = true
                )
            )
            return res
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpException) {
            val latency = (localClockMillis() - reqStart).coerceAtLeast(0L)
            appendRequestLog(
                ApiRequestLog(
                    endpoint = endpoint,
                    httpStatusCode = e.code(),
                    errorMessage = sanitizeErrorMessage("HTTP ${e.code()}: ${e.message()}"),
                    requestTimestampMillis = reqStart,
                    retryAttempt = 0,
                    dataSource = FuturesDataOrigin.BINANCE_VISION_MIRROR,
                    latencyMillis = latency,
                    succeeded = false
                )
            )
            throw e
        } catch (e: Exception) {
            val latency = (localClockMillis() - reqStart).coerceAtLeast(0L)
            appendRequestLog(
                ApiRequestLog(
                    endpoint = endpoint,
                    httpStatusCode = null,
                    errorMessage = sanitizeErrorMessage("${e::class.java.simpleName}: ${e.message}"),
                    requestTimestampMillis = reqStart,
                    retryAttempt = 0,
                    dataSource = FuturesDataOrigin.BINANCE_VISION_MIRROR,
                    latencyMillis = latency,
                    succeeded = false
                )
            )
            throw e
        }
    }

    suspend fun syncServerTimeIfNeeded(force: Boolean = false) {
        val localNow = localClockMillis()
        if (!force && lastTimeSyncLocalMillis > 0L && localNow - lastTimeSyncLocalMillis < TIME_SYNC_TTL_MS) {
            return
        }
        val usingMirror = shouldUseMirrorNow()
        val serverTime = if (usingMirror) {
            runCatching { executeMirrorCall("api/v3/time") { it.getServerTime().serverTime } }.getOrNull()
        } else {
            runCatching { executeFuturesCall("fapi/v1/time") { it.getServerTime().serverTime } }
                .getOrElse { err ->
                    if (isMirrorTriggerError(err)) {
                        activateMirror(err.message, (err as? HttpException)?.code())
                        runCatching { executeMirrorCall("api/v3/time") { it.getServerTime().serverTime } }.getOrNull()
                    } else {
                        null
                    }
                }
        } ?: return

        val localAfter = localClockMillis()
        serverTimeOffsetMillis = serverTime - localAfter
        lastTimeSyncLocalMillis = localAfter
        _diagnostics.value = _diagnostics.value.copy(
            serverTimeOffsetMillis = serverTimeOffsetMillis,
            lastTimeSyncMillis = localAfter
        )
    }

    suspend fun analyzeSymbol(
        symbol: String,
        timeframe: Timeframe,
        config: BotConfig,
        prefetchedTicker: TickerSnapshot? = null,
        includeMicrostructure: Boolean = false,
        forceFuturesProbe: Boolean = false,
        engineSelection: VerifiedEngineSelection = VerifiedEngineSelection(),
        orionCloudAnalyzer: (suspend (String) -> Result<OrionDecisionUi>)? = null
    ): ChartAnalysis {
        if (forceFuturesProbe) {
            probeFuturesRecovery()
        }
        val cleanSymbol = symbol.trim().uppercase()
        syncServerTimeIfNeeded(force = forceFuturesProbe)
        var (candles, ticker) = fetchCandlesAndTicker(cleanSymbol, timeframe, prefetchedTicker, limit = 250)
        val exchangeNow = exchangeNowMillis()
        val calibrationBuckets = calibrationCache[cleanSymbol].orEmpty()

        val baseAnalysis = withContext(Dispatchers.Default) {
            TechnicalAnalyzer.analyze(
                symbol = cleanSymbol,
                timeframe = timeframe,
                ticker = ticker,
                candles = candles,
                config = config,
                nowMillis = exchangeNow,
                calibrationBuckets = calibrationBuckets
            )
        }

        // Route through authoritative AndroidEngineRouter (ATLAS untouched; ORION & TRITON strictly independent)
        if (engineSelection.activeEngineId == EngineId.TRITON) {
            val (tritonMtfCandles, tritonOfInput, tritonOiInput) = coroutineScope {
                val mtfDeferred = async {
                    fetchMultiTimeframeCandles(
                        symbol = cleanSymbol,
                        entryTimeframe = timeframe,
                        entryCandles = candles,
                        config = config,
                        expectedFeedSource = ticker.feedSource
                    )
                }
                val ofDeferred = async {
                    if (includeMicrostructure && ticker.feedSource == MarketFeedSource.BINANCE_FUTURES) {
                        fetchOrderFlowInput(cleanSymbol)
                    } else null
                }
                val oiDeferred = async {
                    if (includeMicrostructure && ticker.feedSource == MarketFeedSource.BINANCE_FUTURES) {
                        fetchOpenInterestInput(cleanSymbol, timeframe)
                    } else null
                }
                Triple(mtfDeferred.await(), ofDeferred.await(), oiDeferred.await())
            }

            val tritonEffectiveTicker: TickerSnapshot
            val tritonEffectiveOf: OrderFlowEngine.OrderFlowInput?
            val tritonEffectiveOi: OpenInterestEngine.OpenInterestInput?
            val tritonBaseAnalysis: ChartAnalysis
            if (ticker.feedSource == MarketFeedSource.BINANCE_FUTURES && isUsingSpotFallback()) {
                tritonEffectiveTicker = sanitizeSpotTicker(ticker)
                tritonEffectiveOf = null
                tritonEffectiveOi = null
                tritonBaseAnalysis = withContext(Dispatchers.Default) {
                    TechnicalAnalyzer.analyze(
                        symbol = cleanSymbol,
                        timeframe = timeframe,
                        ticker = tritonEffectiveTicker,
                        candles = candles,
                        config = config,
                        nowMillis = exchangeNow,
                        calibrationBuckets = calibrationBuckets
                    )
                }
            } else {
                tritonEffectiveTicker = ticker
                tritonEffectiveOf = tritonOfInput
                tritonEffectiveOi = tritonOiInput
                tritonBaseAnalysis = baseAnalysis
            }

            val tritonEngine = com.example.triton.TritonEngine()
            val ex = if (tritonEffectiveTicker.feedSource.name.contains("BYBIT", ignoreCase = true)) {
                com.example.triton.TritonExchange.BYBIT
            } else {
                com.example.triton.TritonExchange.BINANCE
            }
            return AndroidEngineRouter.routeAnalysis(
                selection = engineSelection,
                baseAnalysisProvider = { tritonBaseAnalysis },
                atlasAnalyzer = { tritonBaseAnalysis },
                orionCloudAnalyzer = { Result.failure(IllegalStateException("ORION unused during TRITON execution.")) },
                tritonAnalyzer = {
                    val decision = tritonEngine.analyze(
                        exchange = ex,
                        symbol = cleanSymbol,
                        timeframe = timeframe,
                        ticker = tritonEffectiveTicker,
                        candles = candles,
                        botConfig = config,
                        nowMillis = exchangeNow,
                        calibrationBuckets = calibrationBuckets
                    )
                    // Full Dec. 13 4-TF MTF analysis (pre-HistoricalIntelligence) — strictly isolated from ATLAS trackers
                    val tritonHa = HighAccuracySignalEngine.evaluate(
                        symbol = cleanSymbol,
                        entryTimeframe = timeframe,
                        candlesByTimeframe = tritonMtfCandles,
                        ticker = tritonEffectiveTicker,
                        config = config,
                        calibrationBuckets = calibrationBuckets,
                        nowMillis = exchangeNow,
                        orderFlowInput = tritonEffectiveOf,
                        openInterestInput = tritonEffectiveOi,
                        previousReversalState = null,
                        historicalReport = null,
                        includeHistoricalIntelligence = false
                    )
                    tritonEngine.toChartAnalysis(
                        baseChart = tritonBaseAnalysis,
                        decision = decision,
                        selection = engineSelection,
                        highAccuracy = tritonHa
                    )
                }
            ).also {
                recordAnalysisRiskInputs(it)
            }
        }
        if (engineSelection.activeEngineId == EngineId.ORION) {
            return AndroidEngineRouter.routeAnalysis(
                selection = engineSelection,
                baseAnalysisProvider = { baseAnalysis },
                atlasAnalyzer = { baseAnalysis },
                orionCloudAnalyzer = {
                    orionCloudAnalyzer?.invoke(cleanSymbol)
                        ?: Result.failure(IllegalStateException("ORION Cloud analyzer not attached."))
                }
            ).also {
                recordAnalysisRiskInputs(it)
            }
        }

        if (config.analysisMode != AnalysisMode.HIGH_ACCURACY) {
            val taggedBase = baseAnalysis.copy(
                engineId = EngineId.ATLAS.name,
                engineVersion = engineSelection.engineVersion,
                configurationVersion = engineSelection.configurationVersion,
                selectionRevision = engineSelection.selectionRevision,
                engineActivationStatus = engineSelection.activationStatus.name
            )
            recordAnalysisRiskInputs(taggedBase)
            return taggedBase
        }

        val (mtfCandles, orderFlowInput, openInterestInput) = coroutineScope {
            val mtfDeferred = async {
                fetchMultiTimeframeCandles(
                    symbol = cleanSymbol,
                    entryTimeframe = timeframe,
                    entryCandles = candles,
                    config = config,
                    expectedFeedSource = ticker.feedSource
                )
            }
            val ofDeferred = async {
                if (includeMicrostructure && ticker.feedSource == MarketFeedSource.BINANCE_FUTURES) {
                    fetchOrderFlowInput(cleanSymbol)
                } else null
            }
            val oiDeferred = async {
                if (includeMicrostructure && ticker.feedSource == MarketFeedSource.BINANCE_FUTURES) {
                    fetchOpenInterestInput(cleanSymbol, timeframe)
                } else null
            }
            Triple(mtfDeferred.await(), ofDeferred.await(), oiDeferred.await())
        }

        // Never mix Spot HTF fallback candles into a Futures-tagged evaluation
        val effectiveTicker: TickerSnapshot
        val effectiveOfInput: OrderFlowEngine.OrderFlowInput?
        val effectiveOiInput: OpenInterestEngine.OpenInterestInput?
        val effectiveBaseAnalysis: ChartAnalysis
        if (ticker.feedSource == MarketFeedSource.BINANCE_FUTURES && isUsingSpotFallback()) {
            effectiveTicker = sanitizeSpotTicker(ticker)
            effectiveOfInput = null
            effectiveOiInput = null
            effectiveBaseAnalysis = withContext(Dispatchers.Default) {
                TechnicalAnalyzer.analyze(
                    symbol = cleanSymbol,
                    timeframe = timeframe,
                    ticker = effectiveTicker,
                    candles = candles,
                    config = config,
                    nowMillis = exchangeNow,
                    calibrationBuckets = calibrationBuckets
                )
            }
        } else {
            effectiveTicker = ticker
            effectiveOfInput = orderFlowInput
            effectiveOiInput = openInterestInput
            effectiveBaseAnalysis = baseAnalysis
        }

        stabilityTracker.ensureRestored(nowMillis = exchangeNow)
        reversalTracker.ensureRestored(nowMillis = exchangeNow)

        return withContext(Dispatchers.Default) {
            val prevRevState = reversalTracker.getState(cleanSymbol, timeframe)
            val rawHa = HighAccuracySignalEngine.evaluate(
                symbol = cleanSymbol,
                entryTimeframe = timeframe,
                candlesByTimeframe = mtfCandles,
                ticker = effectiveTicker,
                config = config,
                calibrationBuckets = calibrationBuckets,
                nowMillis = exchangeNow,
                orderFlowInput = effectiveOfInput,
                openInterestInput = effectiveOiInput,
                previousReversalState = prevRevState
            )
            rawHa.institutionalAnalysis?.trendReversal?.let { rev ->
                reversalTracker.recordEvaluation(rev, nowMillis = exchangeNow)
            }
            val revInvReason = rawHa.institutionalAnalysis?.trendReversal
                ?.takeIf { it.invalidationTriggered }
                ?.invalidationReason
            val mtfPlan = HighAccuracySignalEngine.resolveMtfTimeframePlan(timeframe, mtfCandles, config)
            val mainTrendKey = mtfPlan.mainTrendTimeframe
            val isConfirmedStructuralRev = rawHa.institutionalAnalysis?.trendReversal?.confirmedReversal == true ||
                rawHa.adaptiveReport?.lifecycleReport?.reversalState == com.example.model.ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL ||
                rawHa.adaptiveReport?.lifecycleReport?.reversalState == com.example.model.ReversalProgressionState.NEW_TREND_ESTABLISHED
            val stableHa = stabilityTracker.reconcile(
                candidate = rawHa,
                latestPrice = effectiveTicker.lastPrice.takeIf { it > 0.0 } ?: effectiveBaseAnalysis.candles.last().close,
                h4Trend = rawHa.mtfStatuses[mainTrendKey]?.trend ?: rawHa.mtfStatuses[Timeframe.H4]?.trend,
                config = config,
                nowMillis = exchangeNow,
                reversalInvalidationReason = revInvReason,
                isConfirmedStructuralReversal = isConfirmedStructuralRev
            )
            effectiveBaseAnalysis.copy(
                highAccuracy = stableHa,
                elliottWave = stableHa.elliottWave ?: effectiveBaseAnalysis.elliottWave,
                engineId = EngineId.ATLAS.name,
                engineVersion = engineSelection.engineVersion,
                configurationVersion = engineSelection.configurationVersion,
                selectionRevision = engineSelection.selectionRevision,
                engineActivationStatus = engineSelection.activationStatus.name,
                isShadowMode = false,
                isDataPending = false
            ).also {
                recordAnalysisRiskInputs(it)
            }
        }
    }

    private suspend fun fetchOrderFlowInput(symbol: String): OrderFlowEngine.OrderFlowInput? = coroutineScope {
        if (shouldUseMirrorNow()) return@coroutineScope null
        val localNow = localClockMillis()
        val sc = attachedStreamClient
        val (wsOb, wsPrevOb) = sc?.getOrderBookPair(symbol) ?: (null to null)
        val wsTrades = sc?.getRecentExecutedTrades(symbol, maxAgeMillis = 45_000L, nowMillis = localNow).orEmpty()

        val wsObFresh = wsOb != null && (localNow - wsOb.receivedAtMillis) <= ORDER_FLOW_CACHE_TTL_MS
        val wsTradesFresh = wsTrades.isNotEmpty() && (localNow - wsTrades.maxOf { it.timestampMillis }) <= 25_000L

        val obDeferred = async {
            if (wsObFresh) wsOb to wsPrevOb else getCachedOrFetchDepth(symbol)
        }
        val tradesDeferred = async {
            if (wsTradesFresh) wsTrades else getCachedOrFetchTrades(symbol)
        }
        val (ob, prevOb) = obDeferred.await()
        val trades = tradesDeferred.await()
        if (ob == null && trades.isEmpty()) null
        else OrderFlowEngine.OrderFlowInput(orderBook = ob, previousOrderBook = prevOb, recentTrades = trades)
    }

    private suspend fun getCachedOrFetchDepth(symbol: String): Pair<OrderBookSnapshot?, OrderBookSnapshot?> {
        val now = localClockMillis()
        val cached = depthCache[symbol]
        if (cached != null && now - cached.fetchedAtMillis < ORDER_FLOW_CACHE_TTL_MS) {
            return cached.current to cached.previous
        }
        val dto = runCatching {
            executeFuturesCall("fapi/v1/depth") { it.getDepth(symbol, limit = 20) }
        }.getOrNull() ?: return null to null
        val bids = dto.bids.mapNotNull { row ->
            val p = row.getOrNull(0)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return@mapNotNull null
            val q = row.getOrNull(1)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return@mapNotNull null
            OrderBookLevel(p, q)
        }
        val asks = dto.asks.mapNotNull { row ->
            val p = row.getOrNull(0)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return@mapNotNull null
            val q = row.getOrNull(1)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return@mapNotNull null
            OrderBookLevel(p, q)
        }
        if (bids.isEmpty() || asks.isEmpty()) return null to null
        val snap = OrderBookSnapshot(
            symbol = symbol,
            bids = bids,
            asks = asks,
            eventTimeMillis = dto.eventTime ?: now,
            receivedAtMillis = now,
            source = "REST"
        )
        val prev = cached?.current
        depthCache[symbol] = CachedDepth(snap, prev, now)
        return snap to prev
    }

    private suspend fun getCachedOrFetchTrades(symbol: String): List<ExecutedTrade> {
        val now = localClockMillis()
        val cached = tradesCache[symbol]
        if (cached != null && now - cached.fetchedAtMillis < ORDER_FLOW_CACHE_TTL_MS) {
            return cached.trades
        }
        val raw = runCatching {
            executeFuturesCall("fapi/v1/trades") { it.getRecentTrades(symbol, limit = 100) }
        }.getOrDefault(emptyList())
        val parsed = raw.mapNotNull { dto ->
            val p = dto.price.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return@mapNotNull null
            val q = dto.qty.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return@mapNotNull null
            val qq = dto.quoteQty.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: (p * q)
            ExecutedTrade(p, q, qq, dto.time, dto.isBuyerMaker)
        }
        if (parsed.isNotEmpty()) {
            tradesCache[symbol] = CachedTrades(parsed, now)
        }
        return parsed
    }

    private suspend fun fetchOpenInterestInput(symbol: String, timeframe: Timeframe): OpenInterestEngine.OpenInterestInput? = coroutineScope {
        if (shouldUseMirrorNow()) return@coroutineScope null
        val period = when (timeframe) {
            Timeframe.M1, Timeframe.M5 -> "5m"
            Timeframe.M15 -> "15m"
            Timeframe.H1 -> "1h"
            Timeframe.H4 -> "4h"
            Timeframe.D1 -> "1d"
        }
        val ttl = cacheTtlForTimeframe(timeframe).coerceAtLeast(30_000L)
        val oiDeferred = async { getCachedOrFetchOiHist(symbol, period, ttl) }
        val lsDeferred = async { getCachedOrFetchLsRatio(symbol, period, ttl) }
        val oi = oiDeferred.await()
        val ls = lsDeferred.await()
        if (oi.isEmpty() && ls.isEmpty()) null else OpenInterestEngine.OpenInterestInput(oi, ls)
    }

    private suspend fun getCachedOrFetchOiHist(symbol: String, period: String, ttlMillis: Long): List<OpenInterestPoint> {
        val key = "${symbol}_$period"
        val now = localClockMillis()
        val cached = oiHistCache[key]
        if (cached != null && now - cached.fetchedAtMillis < ttlMillis) {
            return cached.points
        }
        val raw = runCatching {
            executeFuturesCall("futures/data/openInterestHist") {
                it.getOpenInterestHist(symbol, period = period, limit = 24)
            }
        }.getOrDefault(emptyList())
        val parsed = raw.mapNotNull { dto ->
            val oi = dto.sumOpenInterest.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return@mapNotNull null
            val value = dto.sumOpenInterestValue.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
            OpenInterestPoint(symbol, oi, value, dto.timestamp)
        }
        if (parsed.isNotEmpty()) {
            oiHistCache[key] = CachedOiHist(parsed, now)
        }
        return parsed
    }

    private suspend fun getCachedOrFetchLsRatio(symbol: String, period: String, ttlMillis: Long): List<LongShortRatioPoint> {
        val key = "${symbol}_$period"
        val now = localClockMillis()
        val cached = lsRatioCache[key]
        if (cached != null && now - cached.fetchedAtMillis < ttlMillis) {
            return cached.points
        }
        val raw = runCatching {
            executeFuturesCall("futures/data/globalLongShortAccountRatio") {
                it.getGlobalLongShortRatio(symbol, period = period, limit = 12)
            }
        }.getOrDefault(emptyList())
        val parsed = raw.mapNotNull { dto ->
            val ratio = dto.longShortRatio.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return@mapNotNull null
            val longAcc = dto.longAccount.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.5
            val shortAcc = dto.shortAccount.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.5
            LongShortRatioPoint(symbol, ratio, longAcc, shortAcc, dto.timestamp)
        }
        if (parsed.isNotEmpty()) {
            lsRatioCache[key] = CachedLsHist(parsed, now)
        }
        return parsed
    }

    suspend fun scanWatchlist(
        symbols: List<String>,
        timeframe: Timeframe,
        config: BotConfig,
        engineSelection: VerifiedEngineSelection = VerifiedEngineSelection(),
        orionCloudAnalyzer: (suspend (String) -> Result<OrionDecisionUi>)? = null,
        onProgress: ((done: Int, total: Int, latestBatch: List<ChartAnalysis>) -> Unit)? = null
    ): List<ChartAnalysis> = coroutineScope {
        val cleanSymbols = symbols.map { it.trim().uppercase() }.distinct()
        if (cleanSymbols.isEmpty()) return@coroutineScope emptyList()

        syncServerTimeIfNeeded()
        val bulkSnapshots = runCatching { fetchBulkTickerSnapshots() }.getOrDefault(emptyMap())

        val semaphore = Semaphore(4)
        val completed = AtomicInteger(0)
        val total = cleanSymbols.size
        val resultsMap = ConcurrentHashMap<String, ChartAnalysis>()

        cleanSymbols.chunked(12).forEach { chunk ->
            chunk.map { symbol ->
                async {
                    semaphore.withPermit {
                        val result = runCatching {
                            analyzeSymbol(
                                symbol = symbol,
                                timeframe = timeframe,
                                config = config,
                                prefetchedTicker = bulkSnapshots[symbol],
                                engineSelection = engineSelection,
                                orionCloudAnalyzer = orionCloudAnalyzer
                            )
                        }.getOrNull()
                        if (result != null) {
                            resultsMap[symbol] = result
                        }
                        val done = completed.incrementAndGet()
                        val step = if (total > 40) 10 else 4
                        if (done % step == 0 || done == total) {
                            onProgress?.invoke(done, total, resultsMap.values.toList())
                        }
                    }
                }
            }.awaitAll()
        }

        resultsMap.values.toList()
    }

    suspend fun runHistoricalBacktest(
        symbol: String,
        entryTimeframe: Timeframe,
        config: BotConfig
    ): BacktestReport = coroutineScope {
        val cleanSymbol = symbol.trim().uppercase()
        val mtfPlan = HighAccuracySignalEngine.resolveMtfTimeframePlan(
            entryTimeframe = entryTimeframe,
            candlesByTimeframe = emptyMap(),
            config = config
        )
        val effectiveEntryTf = mtfPlan.entryTimeframe
        val entryDeferred = async { fetchPaginatedKlines(cleanSymbol, effectiveEntryTf, totalTarget = 1500) }
        val auxiliaryTimeframes = mtfPlan.requiredTimeframes.filter { it != effectiveEntryTf }
        val auxDeferred = auxiliaryTimeframes.associateWith { tf ->
            val limit = when (tf) {
                Timeframe.D1 -> 250
                Timeframe.H4 -> 300
                else -> 500
            }
            async { fetchKlinesOnly(cleanSymbol, tf, limit) }
        }

        val entryCandles = entryDeferred.await()
        val candlesByTimeframe = buildMap {
            put(effectiveEntryTf, entryCandles)
            auxDeferred.forEach { (tf, deferred) ->
                put(tf, deferred.await())
            }
        }

        val report = withContext(Dispatchers.Default) {
            BacktestEngine.run(
                symbol = cleanSymbol,
                entryTimeframe = effectiveEntryTf,
                candlesByTimeframe = candlesByTimeframe,
                config = config
            )
        }
        if (report.calibrationBuckets.isNotEmpty()) {
            calibrationCache[cleanSymbol] = report.calibrationBuckets
        }
        report
    }

    private suspend fun fetchMultiTimeframeCandles(
        symbol: String,
        entryTimeframe: Timeframe,
        entryCandles: List<Candle>,
        config: BotConfig,
        expectedFeedSource: MarketFeedSource
    ): Map<Timeframe, List<Candle>> = coroutineScope {
        val baseRequired = HighAccuracySignalEngine.resolveMtfTimeframePlan(
            entryTimeframe = entryTimeframe,
            candlesByTimeframe = emptyMap(),
            config = config
        ).allTimeframes

        val deferredByTf = baseRequired.associateWith { tf ->
            async {
                if (tf == entryTimeframe) entryCandles
                else getCachedOrFetchKlines(
                    symbol = symbol,
                    timeframe = tf,
                    ttlMillis = cacheTtlForTimeframe(tf),
                    expectedFeedSource = expectedFeedSource
                )
            }
        }
        deferredByTf.mapValues { (_, deferred) -> deferred.await() }
    }

    private fun cacheTtlForTimeframe(timeframe: Timeframe): Long = when (timeframe) {
        Timeframe.M1 -> 15_000L
        Timeframe.M5 -> 30_000L
        Timeframe.M15 -> 45_000L
        Timeframe.H1 -> 60_000L
        Timeframe.H4 -> 4 * 60_000L
        Timeframe.D1 -> 15 * 60_000L
    }

    private suspend fun getCachedOrFetchKlines(
        symbol: String,
        timeframe: Timeframe,
        ttlMillis: Long,
        expectedFeedSource: MarketFeedSource
    ): List<Candle> {
        val key = "${symbol}_${timeframe.code}"
        val now = localClockMillis()
        val cached = htfCandleCache[key]
        if (cached != null &&
            cached.feedSource == expectedFeedSource &&
            now - cached.fetchedAtMillis < ttlMillis &&
            cached.candles.isNotEmpty()
        ) {
            return cached.candles
        }
        val fresh = runCatching { fetchKlinesOnly(symbol, timeframe, 250) }.getOrDefault(emptyList())
        if (fresh.isNotEmpty()) {
            val actualSource = if (isUsingSpotFallback()) {
                MarketFeedSource.BINANCE_VISION_MIRROR
            } else {
                MarketFeedSource.BINANCE_FUTURES
            }
            htfCandleCache[key] = CachedCandles(fresh, now, actualSource)
        }
        return fresh
    }

    private suspend fun fetchPaginatedKlines(
        symbol: String,
        timeframe: Timeframe,
        totalTarget: Int
    ): List<Candle> {
        val newestBatch = fetchKlinesOnly(symbol, timeframe, limit = minOf(totalTarget, 1000))
        if (newestBatch.isEmpty() || newestBatch.size >= totalTarget || newestBatch.size < 900) {
            return newestBatch
        }
        val oldestOpenTime = newestBatch.first().openTime
        val remaining = (totalTarget - newestBatch.size).coerceIn(1, 1000)
        val olderBatch = runCatching {
            fetchKlinesOnly(symbol, timeframe, limit = remaining, endTime = oldestOpenTime - 1L)
        }.getOrDefault(emptyList())
        return (olderBatch + newestBatch).distinctBy { it.openTime }.sortedBy { it.openTime }
    }

    private suspend fun fetchKlinesOnly(
        symbol: String,
        timeframe: Timeframe,
        limit: Int = 250,
        endTime: Long? = null
    ): List<Candle> {
        val raw = if (!shouldUseMirrorNow()) {
            try {
                executeFuturesCall("fapi/v1/klines") {
                    it.getKlines(symbol, timeframe.code, limit = limit, endTime = endTime)
                }
            } catch (e: HttpException) {
                if (isMirrorTriggerError(e)) {
                    activateMirror(e.message(), e.code())
                    executeMirrorCall("api/v3/klines") {
                        it.getKlines(symbol, timeframe.code, limit = limit, endTime = endTime)
                    }
                } else {
                    throw e
                }
            }
        } else {
            executeMirrorCall("api/v3/klines") {
                it.getKlines(symbol, timeframe.code, limit = limit, endTime = endTime)
            }
        }
        return parseCandles(raw)
    }

    private suspend fun fetchCandlesAndTicker(
        symbol: String,
        timeframe: Timeframe,
        prefetchedTicker: TickerSnapshot?,
        limit: Int = 250
    ): Pair<List<Candle>, TickerSnapshot> {
        return if (!shouldUseMirrorNow()) {
            try {
                fetchFromFutures(symbol, timeframe, prefetchedTicker, limit)
            } catch (e: HttpException) {
                if (isMirrorTriggerError(e)) {
                    activateMirror(e.message(), e.code())
                    fetchFromMirror(symbol, timeframe, prefetchedTicker, limit)
                } else {
                    throw e
                }
            }
        } else {
            fetchFromMirror(symbol, timeframe, prefetchedTicker, limit)
        }
    }

    suspend fun getAllPerpContracts(forceRefresh: Boolean = false): List<PerpContractInfo> {
        if (!forceRefresh) {
            cachedPerps?.let { return it }
        }

        val contracts = runCatching {
            if (!shouldUseMirrorNow()) {
                try {
                    fetchAllFuturesPerpContracts()
                } catch (e: HttpException) {
                    if (isMirrorTriggerError(e)) {
                        activateMirror(e.message(), e.code())
                        fetchAllMirrorPerpContracts()
                    } else {
                        throw e
                    }
                }
            } else {
                fetchAllMirrorPerpContracts()
            }
        }.getOrElse { err ->
            if (isMirrorTriggerError(err)) {
                activateMirror(err.message, (err as? HttpException)?.code())
            }
            runCatching { fetchAllMirrorPerpContracts() }.getOrDefault(emptyList())
        }

        val finalContracts = if (contracts.isNotEmpty()) {
            contracts.sortedByDescending { it.quoteVolume24h }
        } else {
            BotConfig.DEFAULT_WATCHLIST.map { sym ->
                PerpContractInfo(
                    symbol = sym,
                    baseAsset = sym.removeSuffix("USDT"),
                    quoteAsset = "USDT"
                )
            }
        }

        if (contracts.isNotEmpty()) {
            cachedPerps = finalContracts
        }
        return finalContracts
    }

    private suspend fun fetchAllFuturesPerpContracts(): List<PerpContractInfo> = coroutineScope {
        val infoDeferred = async { executeFuturesCall("fapi/v1/exchangeInfo") { it.getExchangeInfo() } }
        val tickersDeferred = async {
            runCatching {
                executeFuturesCall("fapi/v1/ticker/24hr(all)") { it.getAllTickers24hr() }
            }.getOrDefault(emptyList())
        }
        val premiumDeferred = async {
            runCatching {
                executeFuturesCall("fapi/v1/premiumIndex(all)") { it.getAllPremiumIndices() }
            }.getOrDefault(emptyList())
        }

        val info = infoDeferred.await()
        val tickerBySymbol = tickersDeferred.await().associateBy { it.symbol }
        val premiumBySymbol = premiumDeferred.await().associateBy { it.symbol }

        info.symbols
            .filter {
                it.status == "TRADING" &&
                    it.contractType == "PERPETUAL" &&
                    (it.quoteAsset == "USDT" || it.quoteAsset == "USDC")
            }
            .map { sym ->
                val ticker = tickerBySymbol[sym.symbol]
                val prem = premiumBySymbol[sym.symbol]
                val priceFilter = sym.filters?.firstOrNull { it.filterType == "PRICE_FILTER" }
                val lotFilter = sym.filters?.firstOrNull { it.filterType == "LOT_SIZE" }
                PerpContractInfo(
                    symbol = sym.symbol,
                    baseAsset = sym.baseAsset ?: sym.symbol.removeSuffix(sym.quoteAsset),
                    quoteAsset = sym.quoteAsset,
                    lastPrice = ticker?.lastPrice?.toDoubleOrNull() ?: 0.0,
                    priceChangePercent24h = ticker?.priceChangePercent?.toDoubleOrNull() ?: 0.0,
                    quoteVolume24h = ticker?.quoteVolume?.toDoubleOrNull() ?: 0.0,
                    fundingRate = prem?.lastFundingRate?.toDoubleOrNull(),
                    tickSize = priceFilter?.tickSize?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.01,
                    stepSize = lotFilter?.stepSize?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.001,
                    minQty = lotFilter?.minQty?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.001
                )
            }
    }

    private suspend fun fetchAllMirrorPerpContracts(): List<PerpContractInfo> = coroutineScope {
        val infoDeferred = async { executeMirrorCall("api/v3/exchangeInfo") { it.getExchangeInfo() } }
        val tickersDeferred = async {
            runCatching { executeMirrorCall("api/v3/ticker/24hr(all)") { it.getAllTickers24hr() } }.getOrDefault(emptyList())
        }

        val info = infoDeferred.await()
        val tickerBySymbol = tickersDeferred.await().associateBy { it.symbol }

        info.symbols
            .filter {
                it.status == "TRADING" &&
                    (it.quoteAsset == "USDT" || it.quoteAsset == "USDC")
            }
            .map { sym ->
                val ticker = tickerBySymbol[sym.symbol]
                val priceFilter = sym.filters?.firstOrNull { it.filterType == "PRICE_FILTER" }
                val lotFilter = sym.filters?.firstOrNull { it.filterType == "LOT_SIZE" }
                PerpContractInfo(
                    symbol = sym.symbol,
                    baseAsset = sym.baseAsset ?: sym.symbol.removeSuffix(sym.quoteAsset),
                    quoteAsset = sym.quoteAsset,
                    lastPrice = ticker?.lastPrice?.toDoubleOrNull() ?: 0.0,
                    priceChangePercent24h = ticker?.priceChangePercent?.toDoubleOrNull() ?: 0.0,
                    quoteVolume24h = ticker?.quoteVolume?.toDoubleOrNull() ?: 0.0,
                    fundingRate = null,
                    tickSize = priceFilter?.tickSize?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.01,
                    stepSize = lotFilter?.stepSize?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.001,
                    minQty = lotFilter?.minQty?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.001
                )
            }
    }

    suspend fun fetchBulkTickersForTracking(): Map<String, TickerSnapshot> =
        runCatching { fetchBulkTickerSnapshots() }.getOrDefault(emptyMap())

    private suspend fun fetchBulkTickerSnapshots(): Map<String, TickerSnapshot> = coroutineScope {
        if (!shouldUseMirrorNow()) {
            try {
                val tickersDeferred = async {
                    executeFuturesCall("fapi/v1/ticker/24hr(all)") { it.getAllTickers24hr() }
                }
                val premiumDeferred = async {
                    runCatching {
                        executeFuturesCall("fapi/v1/premiumIndex(all)") { it.getAllPremiumIndices() }
                    }.getOrDefault(emptyList())
                }
                val tickers = tickersDeferred.await()
                val premMap = premiumDeferred.await().associateBy { it.symbol }
                tickers.associate { dto ->
                    val prem = premMap[dto.symbol]
                    dto.symbol to TickerSnapshot(
                        symbol = dto.symbol,
                        lastPrice = dto.lastPrice?.toDoubleOrNull() ?: 0.0,
                        priceChangePercent24h = dto.priceChangePercent?.toDoubleOrNull() ?: 0.0,
                        high24h = dto.highPrice?.toDoubleOrNull() ?: 0.0,
                        low24h = dto.lowPrice?.toDoubleOrNull() ?: 0.0,
                        volume24h = dto.volume?.toDoubleOrNull() ?: 0.0,
                        quoteVolume24h = dto.quoteVolume?.toDoubleOrNull() ?: 0.0,
                        markPrice = prem?.markPrice?.toDoubleOrNull(),
                        fundingRate = prem?.lastFundingRate?.toDoubleOrNull(),
                        nextFundingTime = prem?.nextFundingTime,
                        openInterest = null,
                        feedSource = MarketFeedSource.BINANCE_FUTURES
                    )
                }
            } catch (e: HttpException) {
                if (isMirrorTriggerError(e)) {
                    activateMirror(e.message(), e.code())
                    fetchBulkMirrorTickerSnapshots()
                } else emptyMap()
            }
        } else {
            fetchBulkMirrorTickerSnapshots()
        }
    }

    private suspend fun fetchBulkMirrorTickerSnapshots(): Map<String, TickerSnapshot> {
        return executeMirrorCall("api/v3/ticker/24hr(all)") { it.getAllTickers24hr() }.associate { dto ->
            dto.symbol to TickerSnapshot(
                symbol = dto.symbol,
                lastPrice = dto.lastPrice?.toDoubleOrNull() ?: 0.0,
                priceChangePercent24h = dto.priceChangePercent?.toDoubleOrNull() ?: 0.0,
                high24h = dto.highPrice?.toDoubleOrNull() ?: 0.0,
                low24h = dto.lowPrice?.toDoubleOrNull() ?: 0.0,
                volume24h = dto.volume?.toDoubleOrNull() ?: 0.0,
                quoteVolume24h = dto.quoteVolume?.toDoubleOrNull() ?: 0.0,
                markPrice = null,
                fundingRate = null,
                nextFundingTime = null,
                openInterest = null,
                feedSource = MarketFeedSource.BINANCE_VISION_MIRROR
            )
        }
    }

    private suspend fun fetchFromFutures(
        symbol: String,
        timeframe: Timeframe,
        prefetchedTicker: TickerSnapshot?,
        limit: Int = 250
    ): Pair<List<Candle>, TickerSnapshot> = coroutineScope {
        val klinesDeferred = async {
            executeFuturesCall("fapi/v1/klines") { it.getKlines(symbol, timeframe.code, limit = limit) }
        }
        if (prefetchedTicker != null && prefetchedTicker.feedSource == MarketFeedSource.BINANCE_FUTURES) {
            val candles = parseCandles(klinesDeferred.await())
            val ticker = if (prefetchedTicker.lastPrice > 0.0) prefetchedTicker else {
                prefetchedTicker.copy(lastPrice = candles.last().close)
            }
            return@coroutineScope candles to ticker
        }

        val tickerDeferred = async {
            executeFuturesCall("fapi/v1/ticker/24hr") { it.getTicker24hr(symbol) }
        }
        val premiumDeferred = async {
            runCatching {
                executeFuturesCall("fapi/v1/premiumIndex") { it.getPremiumIndex(symbol) }
            }.getOrNull()
        }
        val oiDeferred = async {
            runCatching {
                executeFuturesCall("fapi/v1/openInterest") { it.getOpenInterest(symbol) }
            }.getOrNull()
        }

        val candles = parseCandles(klinesDeferred.await())
        val tickerDto = tickerDeferred.await()
        val premiumDto = premiumDeferred.await()
        val oiDto = oiDeferred.await()

        val snapshot = TickerSnapshot(
            symbol = symbol,
            lastPrice = tickerDto.lastPrice?.toDoubleOrNull() ?: candles.last().close,
            priceChangePercent24h = tickerDto.priceChangePercent?.toDoubleOrNull() ?: 0.0,
            high24h = tickerDto.highPrice?.toDoubleOrNull() ?: candles.maxOf { it.high },
            low24h = tickerDto.lowPrice?.toDoubleOrNull() ?: candles.minOf { it.low },
            volume24h = tickerDto.volume?.toDoubleOrNull() ?: 0.0,
            quoteVolume24h = tickerDto.quoteVolume?.toDoubleOrNull() ?: 0.0,
            markPrice = premiumDto?.markPrice?.toDoubleOrNull(),
            fundingRate = premiumDto?.lastFundingRate?.toDoubleOrNull(),
            nextFundingTime = premiumDto?.nextFundingTime,
            openInterest = oiDto?.openInterest?.toDoubleOrNull(),
            feedSource = MarketFeedSource.BINANCE_FUTURES
        )
        candles to snapshot
    }

    private suspend fun fetchFromMirror(
        symbol: String,
        timeframe: Timeframe,
        prefetchedTicker: TickerSnapshot?,
        limit: Int = 250
    ): Pair<List<Candle>, TickerSnapshot> = coroutineScope {
        val klinesDeferred = async {
            executeMirrorCall("api/v3/klines") { it.getKlines(symbol, timeframe.code, limit = limit) }
        }
        if (prefetchedTicker != null) {
            val candles = parseCandles(klinesDeferred.await())
            val sanitized = sanitizeSpotTicker(prefetchedTicker, fallbackPrice = candles.lastOrNull()?.close ?: 0.0)
            return@coroutineScope candles to sanitized
        }

        val tickerDeferred = async {
            executeMirrorCall("api/v3/ticker/24hr") { it.getTicker24hr(symbol) }
        }
        val candles = parseCandles(klinesDeferred.await())
        val tickerDto = tickerDeferred.await()

        val snapshot = TickerSnapshot(
            symbol = symbol,
            lastPrice = tickerDto.lastPrice?.toDoubleOrNull() ?: candles.last().close,
            priceChangePercent24h = tickerDto.priceChangePercent?.toDoubleOrNull() ?: 0.0,
            high24h = tickerDto.highPrice?.toDoubleOrNull() ?: candles.maxOf { it.high },
            low24h = tickerDto.lowPrice?.toDoubleOrNull() ?: candles.minOf { it.low },
            volume24h = tickerDto.volume?.toDoubleOrNull() ?: 0.0,
            quoteVolume24h = tickerDto.quoteVolume?.toDoubleOrNull() ?: 0.0,
            markPrice = null,
            fundingRate = null,
            nextFundingTime = null,
            openInterest = null,
            feedSource = MarketFeedSource.BINANCE_VISION_MIRROR
        )
        candles to snapshot
    }

    private fun sanitizeSpotTicker(
        ticker: TickerSnapshot,
        fallbackPrice: Double = 0.0
    ): TickerSnapshot = ticker.copy(
        lastPrice = ticker.lastPrice.takeIf { it > 0.0 } ?: fallbackPrice,
        markPrice = null,
        fundingRate = null,
        nextFundingTime = null,
        openInterest = null,
        feedSource = MarketFeedSource.BINANCE_VISION_MIRROR
    )

    private fun isMirrorTriggerError(error: Throwable): Boolean =
        error is HttpException && (error.code() == 451 || error.code() == 403)

    private fun sanitizeErrorMessage(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isBlank()) return "Unknown error"
        return text.replace(Regex("(apikey|token|authorization|secret)=[^&\\s]+", RegexOption.IGNORE_CASE), "$1=[REDACTED]")
            .take(180)
    }

    private fun parseCandles(raw: List<List<Any>>): List<Candle> {
        return raw.mapNotNull { row ->
            if (row.size < 9) return@mapNotNull null
            Candle(
                openTime = asLong(row[0]),
                open = asDouble(row[1]),
                high = asDouble(row[2]),
                low = asDouble(row[3]),
                close = asDouble(row[4]),
                volume = asDouble(row[5]),
                closeTime = asLong(row[6]),
                quoteVolume = asDouble(row[7]),
                trades = asLong(row[8])
            )
        }
    }

    private fun asDouble(value: Any?): Double = when (value) {
        is Number -> value.toDouble()
        is String -> value.toDoubleOrNull() ?: 0.0
        else -> 0.0
    }

    private fun asLong(value: Any?): Long = when (value) {
        is Number -> value.toLong()
        is String -> value.toDoubleOrNull()?.toLong() ?: 0L
        else -> 0L
    }

    companion object {
        private const val FUTURES_RETRY_COOLDOWN_MS = 60_000L
        private const val TIME_SYNC_TTL_MS = 5 * 60_000L
        private const val ORDER_FLOW_CACHE_TTL_MS = 10_000L
        private const val MAX_RETRIES_PER_HOST = 2
        private const val BASE_RETRY_BACKOFF_MS = 350L
        private const val MAX_LOG_ENTRIES = 40

        private val sharedClient: OkHttpClient by lazy {
            val logging = HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.NONE
            }
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .addInterceptor { chain ->
                    val req = chain.request().newBuilder()
                        .header("User-Agent", "FuturesPulse-Android/1.0")
                        .header("Accept", "application/json")
                        .build()
                    chain.proceed(req)
                }
                .addInterceptor(logging)
                .build()
        }

        private val sharedMoshi: Moshi by lazy {
            Moshi.Builder()
                .addLast(KotlinJsonAdapterFactory())
                .build()
        }

        private val defaultPrimaryApi: BinanceFuturesApi by lazy {
            createFuturesApi("https://fapi.binance.com/")
        }

        private val defaultSecondaryApi: BinanceFuturesApi by lazy {
            createFuturesApi("https://www.binance.com/")
        }

        private val defaultMirrorApi: BinanceVisionMirrorApi by lazy {
            createMirrorApi()
        }

        @Volatile
        private var sharedRepository: FuturesRepository? = null

        fun obtainShared(
            streamClient: BinanceFuturesStreamClient? = null,
            context: Context? = null
        ): FuturesRepository {
            val appCtx = context?.applicationContext
            val instance = sharedRepository ?: synchronized(this) {
                sharedRepository ?: FuturesRepository(
                    streamClient = streamClient,
                    stabilityStore = appCtx?.let { SignalStabilityStore(it) },
                    reversalStore = appCtx?.let { ReversalStateStore(it) }
                ).also {
                    sharedRepository = it
                }
            }
            if (streamClient != null) {
                instance.attachStreamClient(streamClient)
            }
            if (appCtx != null) {
                instance.attachStabilityStore(SignalStabilityStore(appCtx))
                instance.attachReversalStore(ReversalStateStore(appCtx))
            }
            return instance
        }

        fun createFuturesApi(baseUrl: String = "https://fapi.binance.com/"): BinanceFuturesApi = Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(sharedClient)
            .addConverterFactory(MoshiConverterFactory.create(sharedMoshi))
            .build()
            .create(BinanceFuturesApi::class.java)

        fun createMirrorApi(): BinanceVisionMirrorApi = Retrofit.Builder()
            .baseUrl("https://data-api.binance.vision/")
            .client(sharedClient)
            .addConverterFactory(MoshiConverterFactory.create(sharedMoshi))
            .build()
            .create(BinanceVisionMirrorApi::class.java)
    }
}
