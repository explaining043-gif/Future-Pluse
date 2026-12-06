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

data class BybitOrderRequest(
    @Json(name = "category") val category: String = "linear",
    @Json(name = "symbol") val symbol: String,
    @Json(name = "side") val side: String, // "Buy" or "Sell"
    @Json(name = "orderType") val orderType: String = "Market",
    @Json(name = "qty") val qty: String,
    @Json(name = "price") val price: String? = null,
    @Json(name = "timeInForce") val timeInForce: String = "GoodTillCancel",
    @Json(name = "reduceOnly") val reduceOnly: Boolean = false,
    @Json(name = "closeOnTrigger") val closeOnTrigger: Boolean = false,
    @Json(name = "stopLoss") val stopLoss: String? = null,
    @Json(name = "takeProfit") val takeProfit: String? = null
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
    @Json(name = "positionValue") val positionValue: String? = null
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

interface BybitTradingApi {
    @GET("v5/user/query-api")
    suspend fun queryApiKey(): BybitApiResponse<BybitApiKeyInfo>

    @GET("v5/account/wallet-balance")
    suspend fun getWalletBalance(
        @Query("accountType") accountType: String = "UNIFIED"
    ): BybitApiResponse<BybitWalletBalanceResult>

    @GET("v5/position/list")
    suspend fun getPositionList(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String = "BTCUSDT"
    ): BybitApiResponse<BybitPositionListResult>

    @POST("v5/position/set-leverage")
    suspend fun setLeverage(@Body request: BybitLeverageRequest): BybitApiResponse<Any>

    @POST("v5/order/create")
    suspend fun createOrder(@Body request: BybitOrderRequest): BybitApiResponse<Any>
}

class BybitTradingApiClient(
    private val apiKey: String,
    private val apiSecret: String,
    val environment: BybitEnvironment = BybitEnvironment.DEMO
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

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .addInterceptor(BybitAuthInterceptor(apiKey.trim(), apiSecret.trim()))
            .addInterceptor(HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.HEADERS
                redactHeader("X-BAPI-API-KEY")
                redactHeader("X-BAPI-SIGN")
                redactHeader("X-BAPI-TIMESTAMP")
            })
            .build()
    }

    private val api: BybitTradingApi by lazy {
        Retrofit.Builder()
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

        // STAGE 1: Authentication & API Key Query (GET /v5/user/query-api)
        val apiInfoRes = runCatching { api.queryApiKey() }.getOrElse { err ->
            return Result.success(
                BybitDiagnosticReport(
                    isSuccess = false,
                    stage = "Stage 1: API Reachability & Auth",
                    environment = environment,
                    diagnosticSummary = "Failed to connect to ${environment.displayName} (${environment.baseUrl}): ${err.message}",
                    advice = "Check device internet connection and confirm ${environment.baseUrl} is accessible."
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

    suspend fun executeOrder(
        symbol: String,
        isLong: Boolean,
        qty: String,
        leverage: Int,
        stopLoss: Double?,
        takeProfit: Double?
    ): Result<String> = runCatching {
        val cleanKey = apiKey.trim()
        val cleanSecret = apiSecret.trim()
        if (cleanKey.isBlank() || cleanSecret.isBlank()) {
            throw IllegalArgumentException("Bybit API Key or Secret is missing.")
        }

        // 1. Set Leverage
        val levStr = leverage.toString()
        val levRes = api.setLeverage(
            BybitLeverageRequest(
                symbol = symbol.trim().uppercase(Locale.US),
                buyLeverage = levStr,
                sellLeverage = levStr
            )
        )
        // 110043 = leverage not modified (already set to this value)
        if (levRes.retCode != 0 && levRes.retCode != 110043) {
            val diag = diagnoseBybitError(levRes.retCode, levRes.retMsg, environment)
            throw RuntimeException("Bybit Set Leverage failed: $diag")
        }

        // 2. Create Order
        val side = if (isLong) "Buy" else "Sell"
        val orderRes = api.createOrder(
            BybitOrderRequest(
                symbol = symbol.trim().uppercase(Locale.US),
                side = side,
                orderType = "Market",
                qty = qty,
                stopLoss = stopLoss?.takeIf { it > 0 }?.let { "%.4f".format(Locale.US, it) },
                takeProfit = takeProfit?.takeIf { it > 0 }?.let { "%.4f".format(Locale.US, it) }
            )
        )
        if (orderRes.retCode != 0) {
            val diag = diagnoseBybitError(orderRes.retCode, orderRes.retMsg, environment)
            throw RuntimeException("Bybit Create Order failed: $diag")
        }

        "Order successfully placed on ${environment.displayName}: $side $qty $symbol (SL: $stopLoss, TP: $takeProfit)"
    }

    companion object {
        fun diagnoseBybitError(retCode: Int, retMsg: String?, env: BybitEnvironment): String {
            return when (retCode) {
                10003 -> "Error [10003] API key is invalid on ${env.displayName} (${env.baseUrl}). " +
                        "If you created this key in Bybit Demo Trading (demo.bybit.com), ensure 'BYBIT DEMO' is selected. " +
                        "If created on testnet.bybit.com, select 'BYBIT TESTNET'. " +
                        "If created in the main Bybit live app, select 'BYBIT LIVE'. " +
                        "Also verify that the API Key does not contain accidental leading/trailing whitespace."

                10004 -> "Error [10004] Invalid sign. The API Secret does not match this API Key, or system clock is desynchronized. " +
                        "Please re-copy the API Secret from Bybit and verify device time synchronization."

                10002 -> "Error [10002] Request expired. Device timestamp differs from Bybit server time by more than 5,000ms. " +
                        "Please enable 'Set time automatically' in Android system date & time settings."

                10005 -> "Error [10005] Permission denied. This API key does not have required permissions. " +
                        "In Bybit API management, verify that Contract/Derivatives trading permissions ('Orders' and 'Positions') are enabled."

                10010 -> "Error [10010] IP not bound. Your Bybit API key has an IP whitelist restriction configured on Bybit " +
                        "that excludes your current mobile/WiFi IP. In Bybit API settings, choose 'No IP restriction' or add your current IP."

                33004 -> "Error [33004] API Key has expired. Bybit API keys without IP binding expire after 90 days. " +
                        "Please create a new API key on Bybit."

                110007 -> "Error [110007] Insufficient available balance on ${env.displayName} to open this position."

                110043 -> "Leverage not modified (already set to the requested leverage level)."

                else -> "Error [$retCode]: ${retMsg ?: "Unknown Bybit API error"}"
            }
        }
    }
}

private class BybitAuthInterceptor(
    private val apiKey: String,
    private val apiSecret: String
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val timestamp = System.currentTimeMillis().toString()
        val recvWindow = "5000"

        val cleanKey = apiKey.trim()
        val cleanSecret = apiSecret.trim()

        val paramString = if (original.method.equals("POST", ignoreCase = true)) {
            original.body?.let { requestBody ->
                val buffer = Buffer()
                requestBody.writeTo(buffer)
                buffer.readString(StandardCharsets.UTF_8)
            } ?: ""
        } else {
            // For GET queries, Bybit expects the query parameters string without the leading '?'
            original.url.query ?: ""
        }

        val payloadToSign = timestamp + cleanKey + recvWindow + paramString
        val signature = hmacSha256(cleanSecret, payloadToSign)

        val requestBuilder = original.newBuilder()
            .header("X-BAPI-API-KEY", cleanKey)
            .header("X-BAPI-TIMESTAMP", timestamp)
            .header("X-BAPI-RECV-WINDOW", recvWindow)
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
