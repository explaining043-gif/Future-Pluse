package com.example.data

import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import okio.Buffer
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Query
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class BybitEnvironment(
    val code: String,
    val displayName: String,
    val baseUrl: String,
    val description: String
) {
    DEMO(
        code = "BYBIT_DEMO",
        displayName = "Bybit Demo Trading",
        baseUrl = "https://api-demo.bybit.com/",
        description = "Simulated Unified Trading Account (demo.bybit.com)"
    ),
    TESTNET(
        code = "BYBIT_TESTNET",
        displayName = "Bybit Testnet",
        baseUrl = "https://api-testnet.bybit.com/",
        description = "Public Testnet (testnet.bybit.com)"
    ),
    LIVE(
        code = "BYBIT_LIVE",
        displayName = "Bybit Mainnet Live",
        baseUrl = "https://api.bybit.com/",
        description = "Real money production trading (bybit.com)"
    );

    companion object {
        fun fromExchangeType(type: String?): BybitEnvironment {
            return when (type?.uppercase()?.trim()) {
                "BYBIT_LIVE", "LIVE", "MAINNET" -> LIVE
                "BYBIT_TESTNET", "TESTNET" -> TESTNET
                "BYBIT_DEMO", "DEMO" -> DEMO
                else -> DEMO // Safe default
            }
        }
    }
}

enum class ExchangeOrderStatus(val label: String) {
    REQUEST_ACCEPTED("REQUEST ACCEPTED"),
    ORDER_OPEN("ORDER OPEN"),
    PARTIALLY_FILLED("PARTIALLY FILLED"),
    FULLY_FILLED("FULLY FILLED"),
    CANCELLED("CANCELLED"),
    REJECTED("REJECTED"),
    UNKNOWN("UNKNOWN");

    val isTerminalSuccess: Boolean
        get() = this == FULLY_FILLED

    val isTerminalFailure: Boolean
        get() = this == CANCELLED || this == REJECTED

    companion object {
        fun fromBybitStatus(
            rawOrderStatus: String?,
            cumExecQty: Double?,
            requestedQty: Double?
        ): ExchangeOrderStatus {
            val norm = rawOrderStatus?.trim()?.uppercase(Locale.US)?.replace("_", "") ?: ""
            return when (norm) {
                "FILLED" -> FULLY_FILLED
                "PARTIALLYFILLED" -> PARTIALLY_FILLED
                "PARTIALLYFILLEDCANCELED", "CANCELLED", "CANCELED", "DEACTIVATED" -> CANCELLED
                "REJECTED" -> REJECTED
                "NEW", "CREATED", "UNTRIGGERED" -> {
                    val exec = cumExecQty ?: 0.0
                    val req = requestedQty ?: 0.0
                    when {
                        req > 0.0 && exec >= req * 0.999 -> FULLY_FILLED
                        exec > 0.0 -> PARTIALLY_FILLED
                        else -> ORDER_OPEN
                    }
                }
                else -> {
                    val exec = cumExecQty ?: 0.0
                    val req = requestedQty ?: 0.0
                    when {
                        req > 0.0 && exec >= req * 0.999 -> FULLY_FILLED
                        exec > 0.0 -> PARTIALLY_FILLED
                        else -> UNKNOWN
                    }
                }
            }
        }
    }
}

data class BybitOrderVerificationReport(
    val exchangeOrderStatus: ExchangeOrderStatus,
    val environment: BybitEnvironment,
    val symbol: String,
    val side: String,
    val positionIdx: Int,
    val reduceOnly: Boolean,
    val orderId: String?,
    val orderLinkId: String,
    val requestedQty: Double,
    val formattedQty: String,
    val formattedStopLoss: String?,
    val formattedTakeProfit: String?,
    val filledQty: Double,
    val avgFillPrice: Double?,
    val feeUsd: Double?,
    val verifiedPosition: BybitPositionInfo?,
    val diagnosticMessage: String
)

data class BybitOrderRequest(
    @Json(name = "category") val category: String = "linear",
    @Json(name = "symbol") val symbol: String,
    @Json(name = "side") val side: String, // "Buy" or "Sell"
    @Json(name = "orderType") val orderType: String = "Market",
    @Json(name = "qty") val qty: String,
    @Json(name = "price") val price: String? = null,
    @Json(name = "timeInForce") val timeInForce: String = "GoodTillCancel",
    @Json(name = "positionIdx") val positionIdx: Int = 0,
    @Json(name = "reduceOnly") val reduceOnly: Boolean = false,
    @Json(name = "closeOnTrigger") val closeOnTrigger: Boolean = false,
    @Json(name = "stopLoss") val stopLoss: String? = null,
    @Json(name = "takeProfit") val takeProfit: String? = null,
    @Json(name = "orderLinkId") val orderLinkId: String? = null
)

data class BybitLeverageRequest(
    @Json(name = "category") val category: String = "linear",
    @Json(name = "symbol") val symbol: String,
    @Json(name = "buyLeverage") val buyLeverage: String,
    @Json(name = "sellLeverage") val sellLeverage: String
)

data class BybitApiResponse<T>(
    @Json(name = "retCode") val retCode: Int = 0,
    @Json(name = "retMsg") val retMsg: String? = null,
    @Json(name = "result") val result: T? = null,
    @Json(name = "time") val time: Long? = null
)

data class BybitCreateOrderData(
    @Json(name = "orderId") val orderId: String? = null,
    @Json(name = "orderLinkId") val orderLinkId: String? = null
)

data class BybitOrderQueryResult(
    @Json(name = "category") val category: String? = null,
    @Json(name = "list") val list: List<BybitOrderRecord>? = null
)

data class BybitOrderRecord(
    @Json(name = "orderId") val orderId: String? = null,
    @Json(name = "orderLinkId") val orderLinkId: String? = null,
    @Json(name = "symbol") val symbol: String? = null,
    @Json(name = "orderStatus") val orderStatus: String? = null,
    @Json(name = "qty") val qty: String? = null,
    @Json(name = "cumExecQty") val cumExecQty: String? = null,
    @Json(name = "avgPrice") val avgPrice: String? = null,
    @Json(name = "cumExecFee") val cumExecFee: String? = null,
    @Json(name = "rejectReason") val rejectReason: String? = null,
    @Json(name = "positionIdx") val positionIdx: Int? = null
)

data class BybitExecutionQueryResult(
    @Json(name = "category") val category: String? = null,
    @Json(name = "list") val list: List<BybitExecutionRecord>? = null
)

data class BybitExecutionRecord(
    @Json(name = "execId") val execId: String? = null,
    @Json(name = "orderId") val orderId: String? = null,
    @Json(name = "orderLinkId") val orderLinkId: String? = null,
    @Json(name = "symbol") val symbol: String? = null,
    @Json(name = "execQty") val execQty: String? = null,
    @Json(name = "execPrice") val execPrice: String? = null,
    @Json(name = "execFee") val execFee: String? = null
)

data class BybitMarketInstrumentsResult(
    @Json(name = "category") val category: String? = null,
    @Json(name = "list") val list: List<BybitMarketInstrumentItem>? = null
)

data class BybitMarketInstrumentItem(
    @Json(name = "symbol") val symbol: String? = null,
    @Json(name = "priceFilter") val priceFilter: BybitPriceFilterItem? = null,
    @Json(name = "lotSizeFilter") val lotSizeFilter: BybitLotSizeFilterItem? = null
)

data class BybitPriceFilterItem(
    @Json(name = "tickSize") val tickSize: String? = null
)

data class BybitLotSizeFilterItem(
    @Json(name = "qtyStep") val qtyStep: String? = null,
    @Json(name = "minOrderQty") val minOrderQty: String? = null,
    @Json(name = "maxOrderQty") val maxOrderQty: String? = null
)

data class BybitApiKeyInfo(
    @Json(name = "id") val id: String? = null,
    @Json(name = "note") val note: String? = null,
    @Json(name = "apiKey") val apiKey: String? = null,
    @Json(name = "readOnly") val readOnly: Int? = 0, // 0: Read and Write, 1: Read only
    @Json(name = "permissions") val permissions: Map<String, List<String>>? = null,
    @Json(name = "ips") val ips: List<String>? = null,
    @Json(name = "type") val type: Int? = null,
    @Json(name = "isMaster") val isMaster: Boolean? = null
)

data class BybitWalletBalanceResult(
    @Json(name = "list") val list: List<BybitAccountBalance>? = null
)

data class BybitAccountBalance(
    @Json(name = "totalEquity") val totalEquity: String? = null,
    @Json(name = "totalWalletBalance") val totalWalletBalance: String? = null,
    @Json(name = "totalAvailableBalance") val totalAvailableBalance: String? = null,
    @Json(name = "accountType") val accountType: String? = null,
    @Json(name = "coin") val coin: List<BybitCoinBalance>? = null
)

data class BybitCoinBalance(
    @Json(name = "coin") val coin: String? = null,
    @Json(name = "walletBalance") val walletBalance: String? = null,
    @Json(name = "equity") val equity: String? = null
)

data class BybitPositionListResult(
    @Json(name = "category") val category: String? = null,
    @Json(name = "list") val list: List<BybitPositionInfo>? = null
)

data class BybitPositionInfo(
    @Json(name = "symbol") val symbol: String? = null,
    @Json(name = "side") val side: String? = null,
    @Json(name = "size") val size: String? = null,
    @Json(name = "leverage") val leverage: String? = null,
    @Json(name = "positionValue") val positionValue: String? = null,
    @Json(name = "positionIdx") val positionIdx: Int? = null,
    @Json(name = "avgPrice") val avgPrice: String? = null
)

data class BybitDiagnosticReport(
    val isSuccess: Boolean,
    val stage: String,
    val environment: BybitEnvironment,
    val retCode: Int? = null,
    val rawRetMsg: String? = null,
    val diagnosticSummary: String,
    val accountType: String? = null,
    val isReadOnly: Boolean? = null,
    val permissions: List<String> = emptyList(),
    val totalEquityUsdt: String? = null,
    val availableBalanceUsdt: String? = null,
    val leverageVerified: Boolean = false,
    val advice: String? = null
)

data class BybitServerTimeResult(
    @Json(name = "timeSecond") val timeSecond: String? = null,
    @Json(name = "timeNano") val timeNano: String? = null
)

interface BybitTradingApi {
    @GET("v5/market/time")
    suspend fun getServerTime(): BybitApiResponse<BybitServerTimeResult>

    @GET("v5/user/query-api")
    suspend fun queryApiKey(): BybitApiResponse<BybitApiKeyInfo>

    @GET("v5/account/wallet-balance")
    suspend fun getWalletBalance(
        @Query("accountType") accountType: String = "UNIFIED"
    ): BybitApiResponse<BybitWalletBalanceResult>

    @GET("v5/market/instruments-info")
    suspend fun getInstrumentsInfo(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String
    ): BybitApiResponse<BybitMarketInstrumentsResult>

    @GET("v5/position/list")
    suspend fun getPositionList(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String = "BTCUSDT"
    ): BybitApiResponse<BybitPositionListResult>

    @POST("v5/position/set-leverage")
    suspend fun setLeverage(@Body request: BybitLeverageRequest): BybitApiResponse<Any>

    @POST("v5/order/create")
    suspend fun createOrder(@Body request: BybitOrderRequest): BybitApiResponse<BybitCreateOrderData>

    @GET("v5/order/realtime")
    suspend fun getRealtimeOrders(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String,
        @Query("orderLinkId") orderLinkId: String? = null,
        @Query("orderId") orderId: String? = null
    ): BybitApiResponse<BybitOrderQueryResult>

    @GET("v5/order/history")
    suspend fun getOrderHistory(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String,
        @Query("orderLinkId") orderLinkId: String? = null,
        @Query("orderId") orderId: String? = null,
        @Query("limit") limit: Int = 20
    ): BybitApiResponse<BybitOrderQueryResult>

    @GET("v5/execution/list")
    suspend fun getExecutionList(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String,
        @Query("orderId") orderId: String? = null,
        @Query("orderLinkId") orderLinkId: String? = null,
        @Query("limit") limit: Int = 20
    ): BybitApiResponse<BybitExecutionQueryResult>
}

class BybitTradingApiClient(
    private val apiKey: String,
    private val apiSecret: String,
    val environment: BybitEnvironment = BybitEnvironment.DEMO,
    private val injectedApiProvider: ((String, String, BybitEnvironment) -> BybitTradingApi)? = null
) {
    // Secondary constructor for backward compatibility with boolean flag
    constructor(apiKey: String, apiSecret: String, isTestnet: Boolean) : this(
        apiKey,
        apiSecret,
        if (isTestnet) BybitEnvironment.DEMO else BybitEnvironment.LIVE
    )

    // Secondary constructor accepting string exchangeType e.g. "BYBIT_DEMO"
    constructor(apiKey: String, apiSecret: String, exchangeType: String) : this(
        apiKey,
        apiSecret,
        BybitEnvironment.fromExchangeType(exchangeType)
    )

    val baseUrl: String = environment.baseUrl

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    @Volatile
    private var serverTimeOffsetMs: Long = 0L

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .addInterceptor(BybitAuthInterceptor(apiKey.trim(), apiSecret.trim()) { serverTimeOffsetMs })
            .addInterceptor(HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.HEADERS
                redactHeader("X-BAPI-API-KEY")
                redactHeader("X-BAPI-SIGN")
                redactHeader("X-BAPI-TIMESTAMP")
            })
            .build()
    }

    private val api: BybitTradingApi by lazy {
        injectedApiProvider?.invoke(apiKey.trim(), apiSecret.trim(), environment)
            ?: Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(client)
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build()
                .create(BybitTradingApi::class.java)
    }

    suspend fun testConnection(leverageToTest: Int = 10): Result<BybitDiagnosticReport> = runCatching {
        val cleanKey = apiKey.trim()
        val cleanSecret = apiSecret.trim()
        if (cleanKey.isBlank() || cleanSecret.isBlank()) {
            return Result.success(
                BybitDiagnosticReport(
                    isSuccess = false,
                    stage = "Credential Validation",
                    environment = environment,
                    diagnosticSummary = "API Key and Secret must not be blank.",
                    advice = "Please paste your Bybit API Key and Secret into the configuration."
                )
            )
        }

        // STAGE 0: Best-effort server time sync (prevents Error 10002 clock drift)
        runCatching { api.getServerTime() }.getOrNull()?.let { timeRes ->
            val serverMs = timeRes.time
                ?: timeRes.result?.timeNano?.toLongOrNull()?.div(1_000_000L)
                ?: timeRes.result?.timeSecond?.toLongOrNull()?.times(1_000L)
            if (serverMs != null && serverMs > 0L) {
                serverTimeOffsetMs = serverMs - System.currentTimeMillis()
            }
        }

        // STAGE 1: Authentication & API Key Query (GET /v5/user/query-api)
        val apiInfoRes = runCatching { api.queryApiKey() }.getOrElse { err ->
            val netDiag = diagnoseBybitNetworkError(err, environment)
            return Result.success(
                BybitDiagnosticReport(
                    isSuccess = false,
                    stage = "Stage 1: API Reachability & Auth",
                    environment = environment,
                    diagnosticSummary = netDiag,
                    advice = "Check device internet/VPN/firewall and confirm ${environment.baseUrl} is reachable. If your ISP blocks Bybit, try another network or VPN."
                )
            )
        }

        if (apiInfoRes.retCode != 0) {
            val diag = diagnoseBybitError(apiInfoRes.retCode, apiInfoRes.retMsg, environment)
            return Result.success(
                BybitDiagnosticReport(
                    isSuccess = false,
                    stage = "Stage 1: Authentication",
                    environment = environment,
                    retCode = apiInfoRes.retCode,
                    rawRetMsg = apiInfoRes.retMsg,
                    diagnosticSummary = diag,
                    advice = if (apiInfoRes.retCode == 10003) {
                        "Your key was rejected by ${environment.displayName}. If you generated this key inside Bybit Demo Trading, make sure BYBIT_DEMO is selected. If generated on testnet.bybit.com, select BYBIT_TESTNET."
                    } else null
                )
            )
        }

        val keyInfo = apiInfoRes.result
        val isReadOnly = keyInfo?.readOnly == 1
        val permsList = keyInfo?.permissions?.entries?.flatMap { entry ->
            entry.value.map { "${entry.key}:$it" }
        } ?: emptyList()

        // STAGE 2: Wallet Balance Query (GET /v5/account/wallet-balance)
        var totalEquity = "Unknown"
        var availBalance = "Unknown"
        var accountType = "Unified Trading Account (UTA)"

        val walletRes = runCatching { api.getWalletBalance("UNIFIED") }.getOrNull()
        if (walletRes != null && walletRes.retCode == 0) {
            val acct = walletRes.result?.list?.firstOrNull()
            if (acct != null) {
                totalEquity = acct.totalEquity ?: acct.totalWalletBalance ?: "0.00"
                availBalance = acct.totalAvailableBalance ?: acct.totalWalletBalance ?: "0.00"
                accountType = acct.accountType ?: "UNIFIED"
            }
        } else {
            val contractRes = runCatching { api.getWalletBalance("CONTRACT") }.getOrNull()
            if (contractRes != null && contractRes.retCode == 0) {
                val acct = contractRes.result?.list?.firstOrNull()
                if (acct != null) {
                    totalEquity = acct.totalEquity ?: acct.totalWalletBalance ?: "0.00"
                    availBalance = acct.totalAvailableBalance ?: acct.totalWalletBalance ?: "0.00"
                    accountType = "CONTRACT"
                }
            }
        }

        // STAGE 3: Leverage & Derivatives Permissions (POST /v5/position/set-leverage)
        val levStr = leverageToTest.toString()
        val levRes = runCatching {
            api.setLeverage(
                BybitLeverageRequest(
                    symbol = "BTCUSDT",
                    buyLeverage = levStr,
                    sellLeverage = levStr
                )
            )
        }.getOrNull()

        val levVerified = levRes?.retCode == 0 || levRes?.retCode == 110043
        val levNote = when {
            levVerified -> "Leverage ${leverageToTest}x confirmed for BTCUSDT (No order placed)."
            levRes != null -> "Leverage probe returned [${levRes.retCode}]: ${levRes.retMsg}"
            else -> "Leverage test skipped (read-only verification complete)."
        }

        val summary = buildString {
            append("✓ ${environment.displayName} Connected Successfully!\n")
            append("• Target Endpoint: ${environment.baseUrl}\n")
            append("• Account Mode: $accountType\n")
            if (isReadOnly) {
                append("⚠ Warning: Key is READ-ONLY. Auto-execution requires 'Read-Write' permissions.\n")
            } else {
                append("• Permissions: Read-Write (Derivatives Orders & Positions ready)\n")
            }
            if (totalEquity != "Unknown") {
                append("• Total Equity: $totalEquity USDT (Available: $availBalance USDT)\n")
            }
            append("• Derivatives Setup: $levNote")
        }

        BybitDiagnosticReport(
            isSuccess = !isReadOnly,
            stage = "Verified",
            environment = environment,
            retCode = 0,
            rawRetMsg = "OK",
            diagnosticSummary = summary,
            accountType = accountType,
            isReadOnly = isReadOnly,
            permissions = permsList,
            totalEquityUsdt = totalEquity,
            availableBalanceUsdt = availBalance,
            leverageVerified = levVerified,
            advice = if (isReadOnly) "Change key permissions to Read-Write in Bybit API Management to enable auto-trading." else null
        )
    }

    suspend fun fetchInstrumentRules(
        symbol: String,
        nowMillis: Long = System.currentTimeMillis()
    ): com.example.model.InstrumentTradingRules {
        val cleanSymbol = symbol.trim().uppercase(Locale.US)
        val cacheKey = "${environment.code}:$cleanSymbol"
        val cached = rulesCache[cacheKey]
        if (cached != null && (nowMillis - cached.fetchedAtMillis) < 30L * 60L * 1000L) {
            return cached
        }
        val fetched = retryOnTransient {
            api.getInstrumentsInfo(category = "linear", symbol = cleanSymbol)
        }.getOrNull()?.takeIf { it.retCode == 0 }?.result?.list?.firstOrNull()?.let { item ->
            com.example.model.InstrumentTradingRules(
                symbol = cleanSymbol,
                tickSize = item.priceFilter?.tickSize?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.01,
                qtyStep = item.lotSizeFilter?.qtyStep?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.001,
                minOrderQty = item.lotSizeFilter?.minOrderQty?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.001,
                maxOrderQty = item.lotSizeFilter?.maxOrderQty?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 100_000.0,
                fetchedAtMillis = nowMillis
            )
        } ?: (cached ?: com.example.model.InstrumentTradingRules(symbol = cleanSymbol, fetchedAtMillis = nowMillis))

        rulesCache[cacheKey] = fetched
        return fetched
    }

    suspend fun executeOrder(
        symbol: String,
        isLong: Boolean,
        qty: String,
        leverage: Int,
        stopLoss: Double?,
        takeProfit: Double?,
        reduceOnly: Boolean = false,
        explicitPositionIdx: Int? = null,
        orderLinkId: String? = null
    ): Result<String> {
        return executeOrderVerified(
            symbol = symbol,
            isLong = isLong,
            qty = qty,
            leverage = leverage,
            stopLoss = stopLoss,
            takeProfit = takeProfit,
            reduceOnly = reduceOnly,
            explicitPositionIdx = explicitPositionIdx,
            orderLinkId = orderLinkId
        ).mapCatching { report ->
            if (report.exchangeOrderStatus.isTerminalFailure) {
                throw RuntimeException(report.diagnosticMessage)
            }
            report.diagnosticMessage
        }
    }

    suspend fun executeOrderVerified(
        symbol: String,
        isLong: Boolean,
        qty: String,
        leverage: Int,
        stopLoss: Double?,
        takeProfit: Double?,
        reduceOnly: Boolean = false,
        explicitPositionIdx: Int? = null,
        orderLinkId: String? = null
    ): Result<BybitOrderVerificationReport> = runCatching {
        val cleanKey = apiKey.trim()
        val cleanSecret = apiSecret.trim()
        if (cleanKey.isBlank() || cleanSecret.isBlank()) {
            throw IllegalArgumentException("Bybit API Key or Secret is missing.")
        }

        val cleanSymbol = symbol.trim().uppercase(Locale.US)
        val rawQty = qty.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            ?: throw IllegalArgumentException("Invalid order quantity '$qty' for $cleanSymbol.")

        // 1. Fetch exchange precision rules (/v5/market/instruments-info) & format qty/SL/TP
        val rules = fetchInstrumentRules(cleanSymbol)
        val roundedQty = com.example.profitmanagement.ExchangePrecisionHelper.roundQtyDownToStep(rawQty, rules.qtyStep)
        if (roundedQty < rules.minOrderQty) {
            throw IllegalArgumentException(
                "Order qty ${com.example.profitmanagement.ExchangePrecisionHelper.formatByStep(roundedQty, rules.qtyStep)} " +
                    "is below Bybit minOrderQty (${com.example.profitmanagement.ExchangePrecisionHelper.formatByStep(rules.minOrderQty, rules.qtyStep)}) for $cleanSymbol."
            )
        }
        val formattedQty = com.example.profitmanagement.ExchangePrecisionHelper.formatByStep(roundedQty, rules.qtyStep)

        // Note: price rounding respects SL vs TP direction if closing risk bounds; neutral HALF_UP or directional tick
        val formattedSl = stopLoss?.takeIf { it.isFinite() && it > 0.0 }?.let { rawSl ->
            val roundedSl = com.example.profitmanagement.ExchangePrecisionHelper.roundPriceToTick(
                price = rawSl,
                tickSize = rules.tickSize,
                isShort = !isLong
            )
            com.example.profitmanagement.ExchangePrecisionHelper.formatByStep(roundedSl, rules.tickSize)
        }
        val formattedTp = takeProfit?.takeIf { it.isFinite() && it > 0.0 }?.let { rawTp ->
            val roundedTp = com.example.profitmanagement.ExchangePrecisionHelper.roundPriceToTick(
                price = rawTp,
                tickSize = rules.tickSize,
                isShort = null
            )
            com.example.profitmanagement.ExchangePrecisionHelper.formatByStep(roundedTp, rules.tickSize)
        }

        // 2. Query /v5/position/list before order submit to detect One-Way (0) vs Hedge Mode (1 Long / 2 Short)
        val prePositions = retryOnTransient {
            api.getPositionList(category = "linear", symbol = cleanSymbol)
        }.getOrNull()?.takeIf { it.retCode == 0 }?.result?.list.orEmpty()

        val resolvedPositionIdx = explicitPositionIdx ?: resolvePositionIdx(
            positions = prePositions,
            isLongSideForPosition = if (reduceOnly) !isLong else isLong
        )

        // 3. Set Leverage (skip if reduceOnly closing order)
        if (!reduceOnly && leverage > 0) {
            val levStr = leverage.toString()
            val levRes = retryOnTransient {
                api.setLeverage(
                    BybitLeverageRequest(
                        symbol = cleanSymbol,
                        buyLeverage = levStr,
                        sellLeverage = levStr
                    )
                )
            }.getOrElse { err ->
                throw RuntimeException("Bybit Set Leverage failed for $cleanSymbol: ${err.message}", err)
            }
            if (levRes.retCode != 0 && levRes.retCode != 110043) {
                val diag = diagnoseBybitError(levRes.retCode, levRes.retMsg, environment)
                throw RuntimeException("Bybit Set Leverage failed: $diag")
            }
        }

        // 4. Submit order with unique idempotent orderLinkId (<= 36 chars)
        val side = if (isLong) "Buy" else "Sell"
        val linkId = (orderLinkId?.trim()?.takeIf { it.isNotBlank() }
            ?: generateOrderLinkId(cleanSymbol, side)).take(36)

        val existing = findOrderRecord(cleanSymbol, linkId, null)
        val acceptedOrderId: String?
        if (existing != null) {
            acceptedOrderId = existing.orderId
        } else {
            val createRes = retryOnTransient {
                api.createOrder(
                    BybitOrderRequest(
                        symbol = cleanSymbol,
                        side = side,
                        orderType = "Market",
                        qty = formattedQty,
                        positionIdx = resolvedPositionIdx,
                        reduceOnly = reduceOnly,
                        closeOnTrigger = false,
                        stopLoss = formattedSl,
                        takeProfit = formattedTp,
                        orderLinkId = linkId
                    )
                )
            }.getOrElse { err ->
                // Check by orderLinkId whether the order actually landed on Bybit before timeout/transient error
                val recovered = findOrderRecord(cleanSymbol, linkId, null)
                    ?: throw RuntimeException("Bybit Create Order failed for $cleanSymbol: ${err.message}", err)
                BybitApiResponse(
                    retCode = 0,
                    retMsg = "OK",
                    result = BybitCreateOrderData(recovered.orderId, recovered.orderLinkId)
                )
            }

            if (createRes.retCode != 0) {
                val diag = diagnoseBybitError(createRes.retCode, createRes.retMsg, environment)
                throw RuntimeException("Bybit Create Order failed: $diag")
            }
            acceptedOrderId = createRes.result?.orderId
        }

        // 5. Post-submit verification: never treat retCode == 0 alone as filled!
        var verifiedOrder: BybitOrderRecord? = null
        for (attempt in 0..2) {
            verifiedOrder = findOrderRecord(cleanSymbol, linkId, acceptedOrderId)
            val mappedStatus = ExchangeOrderStatus.fromBybitStatus(
                rawOrderStatus = verifiedOrder?.orderStatus,
                cumExecQty = verifiedOrder?.cumExecQty?.toDoubleOrNull(),
                requestedQty = roundedQty
            )
            if (mappedStatus == ExchangeOrderStatus.FULLY_FILLED || mappedStatus.isTerminalFailure) {
                break
            }
            if (attempt < 2) kotlinx.coroutines.delay(250L)
        }

        val execRes = runCatching {
            retryOnTransient {
                api.getExecutionList(
                    category = "linear",
                    symbol = cleanSymbol,
                    orderId = verifiedOrder?.orderId ?: acceptedOrderId,
                    orderLinkId = linkId
                )
            }.getOrNull()
        }.getOrNull()
        val matchingExecs = execRes?.takeIf { it.retCode == 0 }?.result?.list.orEmpty()
            .filter {
                (it.orderLinkId != null && it.orderLinkId == linkId) ||
                    ((verifiedOrder?.orderId ?: acceptedOrderId) != null && it.orderId == (verifiedOrder?.orderId ?: acceptedOrderId))
            }

        val execListQty = matchingExecs.sumOf { it.execQty?.toDoubleOrNull() ?: 0.0 }
        val execListNotional = matchingExecs.sumOf {
            val q = it.execQty?.toDoubleOrNull() ?: 0.0
            val p = it.execPrice?.toDoubleOrNull() ?: 0.0
            q * p
        }
        val execListAvgPrice = if (execListQty > 0.0) execListNotional / execListQty else null
        val execListFee = matchingExecs.sumOf { it.execFee?.toDoubleOrNull() ?: 0.0 }
            .takeIf { matchingExecs.isNotEmpty() }

        val orderQtyFilled = verifiedOrder?.cumExecQty?.toDoubleOrNull()
        val effectiveFilledQty = maxOf(orderQtyFilled ?: 0.0, execListQty)
        val effectiveAvgPrice = verifiedOrder?.avgPrice?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: execListAvgPrice
        val effectiveFee = verifiedOrder?.cumExecFee?.toDoubleOrNull() ?: execListFee

        val rawStatusStatus = ExchangeOrderStatus.fromBybitStatus(
            rawOrderStatus = verifiedOrder?.orderStatus,
            cumExecQty = effectiveFilledQty,
            requestedQty = roundedQty
        )
        val finalStatus = when {
            rawStatusStatus != ExchangeOrderStatus.UNKNOWN -> rawStatusStatus
            effectiveFilledQty >= roundedQty * 0.999 -> ExchangeOrderStatus.FULLY_FILLED
            effectiveFilledQty > 0.0 -> ExchangeOrderStatus.PARTIALLY_FILLED
            acceptedOrderId != null -> ExchangeOrderStatus.REQUEST_ACCEPTED
            else -> ExchangeOrderStatus.REQUEST_ACCEPTED
        }

        val postPositions = retryOnTransient {
            api.getPositionList(category = "linear", symbol = cleanSymbol)
        }.getOrNull()?.takeIf { it.retCode == 0 }?.result?.list.orEmpty()
        val verifiedPos = postPositions.firstOrNull {
            it.symbol.equals(cleanSymbol, ignoreCase = true) &&
                (it.positionIdx == null || it.positionIdx == resolvedPositionIdx) &&
                (it.size?.toDoubleOrNull() ?: 0.0) > 0.0
        } ?: postPositions.firstOrNull { it.symbol.equals(cleanSymbol, ignoreCase = true) }

        val finalOrderId = verifiedOrder?.orderId ?: acceptedOrderId
        val msg = when (finalStatus) {
            ExchangeOrderStatus.FULLY_FILLED ->
                "Order FULLY FILLED on ${environment.displayName}: $side $formattedQty $cleanSymbol" +
                    (effectiveAvgPrice?.let { " @ ${com.example.profitmanagement.ExchangePrecisionHelper.formatByStep(it, rules.tickSize)}" } ?: "") +
                    " (orderId=$finalOrderId, idx=$resolvedPositionIdx)"
            ExchangeOrderStatus.PARTIALLY_FILLED ->
                "Order PARTIALLY FILLED on ${environment.displayName}: $effectiveFilledQty/$formattedQty $cleanSymbol (orderId=$finalOrderId)"
            ExchangeOrderStatus.ORDER_OPEN, ExchangeOrderStatus.REQUEST_ACCEPTED ->
                "Order ${finalStatus.label} (awaiting fill) on ${environment.displayName}: $side $formattedQty $cleanSymbol (orderId=$finalOrderId)"
            ExchangeOrderStatus.REJECTED, ExchangeOrderStatus.CANCELLED ->
                "Exchange ${finalStatus.label} order $finalOrderId for $cleanSymbol: ${verifiedOrder?.rejectReason ?: "No fill"}"
            ExchangeOrderStatus.UNKNOWN ->
                "Order submitted (status UNKNOWN) on ${environment.displayName}: $side $formattedQty $cleanSymbol (orderId=$finalOrderId)"
        }

        BybitOrderVerificationReport(
            exchangeOrderStatus = finalStatus,
            environment = environment,
            symbol = cleanSymbol,
            side = side,
            positionIdx = resolvedPositionIdx,
            reduceOnly = reduceOnly,
            orderId = finalOrderId,
            orderLinkId = linkId,
            requestedQty = roundedQty,
            formattedQty = formattedQty,
            formattedStopLoss = formattedSl,
            formattedTakeProfit = formattedTp,
            filledQty = effectiveFilledQty,
            avgFillPrice = effectiveAvgPrice,
            feeUsd = effectiveFee,
            verifiedPosition = verifiedPos,
            diagnosticMessage = msg
        )
    }

    private suspend fun findOrderRecord(
        symbol: String,
        orderLinkId: String,
        orderId: String?
    ): BybitOrderRecord? {
        val rt = runCatching {
            retryOnTransient {
                api.getRealtimeOrders(category = "linear", symbol = symbol, orderLinkId = orderLinkId, orderId = orderId)
            }.getOrNull()
        }.getOrNull()
        val rtMatch = rt?.takeIf { it.retCode == 0 }?.result?.list?.firstOrNull()
        if (rtMatch != null) return rtMatch

        val hist = runCatching {
            retryOnTransient {
                api.getOrderHistory(category = "linear", symbol = symbol, orderLinkId = orderLinkId, orderId = orderId)
            }.getOrNull()
        }.getOrNull()
        return hist?.takeIf { it.retCode == 0 }?.result?.list?.firstOrNull()
    }

    private suspend fun <T> retryOnTransient(
        maxAttempts: Int = 3,
        block: suspend () -> BybitApiResponse<T>
    ): Result<BybitApiResponse<T>> {
        var lastErr: Throwable? = null
        for (attempt in 1..maxAttempts) {
            try {
                val res = block()
                if (res.retCode == 10006 && attempt < maxAttempts) {
                    kotlinx.coroutines.delay(350L * attempt)
                    continue
                }
                return Result.success(res)
            } catch (httpErr: retrofit2.HttpException) {
                lastErr = httpErr
                if ((httpErr.code() == 429 || httpErr.code() >= 500) && attempt < maxAttempts) {
                    kotlinx.coroutines.delay(400L * attempt)
                    continue
                }
                return Result.failure(httpErr)
            } catch (t: Throwable) {
                lastErr = t
                if (attempt < maxAttempts) {
                    kotlinx.coroutines.delay(300L * attempt)
                }
            }
        }
        return Result.failure(lastErr ?: RuntimeException("Bybit API request failed"))
    }

    companion object {
        private val rulesCache = java.util.concurrent.ConcurrentHashMap<String, com.example.model.InstrumentTradingRules>()

        internal fun resolvePositionIdx(
            positions: List<BybitPositionInfo>,
            isLongSideForPosition: Boolean
        ): Int {
            val isHedgeMode = positions.any { (it.positionIdx ?: 0) in 1..2 } || positions.size >= 2
            return if (isHedgeMode) {
                if (isLongSideForPosition) 1 else 2
            } else {
                0
            }
        }

        internal fun generateOrderLinkId(symbol: String, side: String): String {
            val symPart = symbol.trim().uppercase(Locale.US).take(10)
            val sidePart = if (side.equals("Buy", ignoreCase = true)) "B" else "S"
            val randPart = java.util.UUID.randomUUID().toString().replace("-", "").take(18)
            return "fp_${symPart}_${sidePart}_${randPart}".take(36)
        }

        fun diagnoseBybitError(retCode: Int, retMsg: String?, env: BybitEnvironment): String {
            return when (retCode) {
                10003 -> "Error [10003] API key is invalid on ${env.displayName} (${env.baseUrl}). " +
                        "If you created this key in Bybit Demo Trading (demo.bybit.com), ensure 'BYBIT DEMO' is selected. " +
                        "If created on testnet.bybit.com, select 'BYBIT TESTNET'. " +
                        "If created in the main Bybit live app, select 'BYBIT LIVE'. " +
                        "Also verify that the API Key does not contain accidental leading/trailing whitespace."

                10004 -> "Error [10004] Invalid sign. The API Secret does not match this API Key, or system clock is desynchronized. " +
                        "Please re-copy the API Secret from Bybit and verify device time synchronization."

                10002 -> "Error [10002] Request expired. Device timestamp differs from Bybit server time. " +
                        "Please enable 'Set time automatically' in Android system date & time settings."

                10005 -> "Error [10005] Permission denied. This API key does not have required permissions. " +
                        "In Bybit API management, verify that Contract/Derivatives trading permissions ('Orders' and 'Positions') are enabled."

                10006 -> "Error [10006] Bybit API rate limit exceeded. Automatic backoff retry was applied; please retry shortly if persistent."

                10010 -> "Error [10010] IP not bound. Your Bybit API key has an IP whitelist restriction configured on Bybit " +
                        "that excludes your current mobile/WiFi IP. In Bybit API settings, choose 'No IP restriction' or add your current IP."

                33004 -> "Error [33004] API Key has expired. Bybit API keys without IP binding expire after 90 days. " +
                        "Please create a new API key on Bybit."

                110007 -> "Error [110007] Insufficient available balance on ${env.displayName} to open this position."

                110043 -> "Leverage not modified (already set to the requested leverage level)."

                else -> "Error [$retCode]: ${retMsg ?: "Unknown Bybit API error"}"
            }
        }

        fun diagnoseBybitNetworkError(err: Throwable, env: BybitEnvironment): String {
            val detail = when (err) {
                is java.net.UnknownHostException -> "DNS lookup failed — cannot resolve ${env.baseUrl}. Check internet or ISP/DNS blocking."
                is java.net.SocketTimeoutException -> "Connection timed out reaching ${env.baseUrl}. Mobile network latency or firewall may be blocking Bybit."
                is javax.net.ssl.SSLException -> "TLS/SSL handshake failed reaching ${env.baseUrl} (${err.message ?: "certificate/proxy issue"})."
                is java.net.ConnectException -> "Connection refused reaching ${env.baseUrl} (${err.message ?: "blocked by network/proxy"})."
                else -> err.message ?: err::class.java.simpleName
            }
            return "Failed to connect to ${env.displayName} (${env.baseUrl}): $detail"
        }
    }
}

private class BybitAuthInterceptor(
    private val apiKey: String,
    private val apiSecret: String,
    private val timeOffsetMsProvider: () -> Long = { 0L }
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val timestamp = (System.currentTimeMillis() + timeOffsetMsProvider()).toString()
        val recvWindow = "10000"

        val cleanKey = apiKey.trim()
        val cleanSecret = apiSecret.trim()

        val paramString = if (original.method.equals("POST", ignoreCase = true)) {
            original.body?.let { requestBody ->
                val buffer = Buffer()
                requestBody.writeTo(buffer)
                buffer.readString(StandardCharsets.UTF_8)
            } ?: ""
        } else {
            // For GET queries, Bybit expects the URL-encoded query parameters string without the leading '?'
            original.url.encodedQuery ?: ""
        }

        val payloadToSign = timestamp + cleanKey + recvWindow + paramString
        val signature = hmacSha256(cleanSecret, payloadToSign)

        val requestBuilder = original.newBuilder()
            .header("X-BAPI-API-KEY", cleanKey)
            .header("X-BAPI-TIMESTAMP", timestamp)
            .header("X-BAPI-RECV-WINDOW", recvWindow)
            .header("X-BAPI-SIGN-TYPE", "2")
            .header("X-BAPI-SIGN", signature)

        if (original.method.equals("POST", ignoreCase = true) || original.body != null) {
            requestBuilder.header("Content-Type", "application/json")
        }

        return chain.proceed(requestBuilder.build())
    }

    private fun hmacSha256(secret: String, data: String): String {
        val sha256Hmac = Mac.getInstance("HmacSHA256")
        val secretKey = SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256")
        sha256Hmac.init(secretKey)
        val hash = sha256Hmac.doFinal(data.toByteArray(StandardCharsets.UTF_8))
        return hash.joinToString("") { "%02x".format(it) }
    }
}
