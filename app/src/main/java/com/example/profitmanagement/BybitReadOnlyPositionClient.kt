package com.example.profitmanagement

import com.example.model.ExchangeClosedPnlRecord
import com.example.model.ExchangeExecutionRecord
import com.example.model.ExchangePositionSnapshot
import com.example.model.ExchangePositionSyncResult
import com.example.model.ProfitPositionSide
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Isolated read-only Bybit environment descriptor for Profit Management.
 * Kept independent of BybitTradingApiClient so zero order-mutation code is reachable.
 */
enum class ReadOnlyBybitEnvironment(
    val code: String,
    val displayName: String,
    val baseUrl: String
) {
    DEMO(
        code = "BYBIT_DEMO",
        displayName = "Bybit Demo",
        baseUrl = "https://api-demo.bybit.com/"
    ),
    TESTNET(
        code = "BYBIT_TESTNET",
        displayName = "Bybit Testnet",
        baseUrl = "https://api-testnet.bybit.com/"
    ),
    LIVE(
        code = "BYBIT_LIVE",
        displayName = "Bybit Live",
        baseUrl = "https://api.bybit.com/"
    );

    companion object {
        fun fromExchangeType(type: String?): ReadOnlyBybitEnvironment {
            return when (type?.uppercase(Locale.US)?.trim()) {
                "BYBIT_LIVE", "LIVE", "MAINNET" -> LIVE
                "BYBIT_TESTNET", "TESTNET" -> TESTNET
                "BYBIT_DEMO", "DEMO" -> DEMO
                else -> DEMO
            }
        }
    }
}

data class ReadOnlyBybitResponse<T>(
    @Json(name = "retCode") val retCode: Int = 0,
    @Json(name = "retMsg") val retMsg: String? = null,
    @Json(name = "result") val result: T? = null,
    @Json(name = "time") val time: Long? = null
)

data class ReadOnlyPositionListResult(
    @Json(name = "category") val category: String? = null,
    @Json(name = "nextPageCursor") val nextPageCursor: String? = null,
    @Json(name = "list") val list: List<ReadOnlyPositionDto>? = null
)

data class ReadOnlyPositionDto(
    @Json(name = "positionIdx") val positionIdx: Int? = 0,
    @Json(name = "symbol") val symbol: String? = null,
    @Json(name = "side") val side: String? = null,
    @Json(name = "size") val size: String? = null,
    @Json(name = "avgPrice") val avgPrice: String? = null,
    @Json(name = "markPrice") val markPrice: String? = null,
    @Json(name = "liqPrice") val liqPrice: String? = null,
    @Json(name = "positionValue") val positionValue: String? = null,
    @Json(name = "unrealisedPnl") val unrealisedPnl: String? = null,
    @Json(name = "curRealisedPnl") val curRealisedPnl: String? = null,
    @Json(name = "cumRealisedPnl") val cumRealisedPnl: String? = null,
    @Json(name = "takeProfit") val takeProfit: String? = null,
    @Json(name = "stopLoss") val stopLoss: String? = null,
    @Json(name = "trailingStop") val trailingStop: String? = null,
    @Json(name = "leverage") val leverage: String? = null,
    @Json(name = "tradeMode") val tradeMode: Int? = 0,
    @Json(name = "positionStatus") val positionStatus: String? = null,
    @Json(name = "createdTime") val createdTime: String? = null,
    @Json(name = "updatedTime") val updatedTime: String? = null
)

data class ReadOnlyClosedPnlListResult(
    @Json(name = "category") val category: String? = null,
    @Json(name = "list") val list: List<ReadOnlyClosedPnlDto>? = null
)

data class ReadOnlyClosedPnlDto(
    @Json(name = "symbol") val symbol: String? = null,
    @Json(name = "side") val side: String? = null,
    @Json(name = "qty") val qty: String? = null,
    @Json(name = "avgEntryPrice") val avgEntryPrice: String? = null,
    @Json(name = "avgExitPrice") val avgExitPrice: String? = null,
    @Json(name = "closedPnl") val closedPnl: String? = null,
    @Json(name = "updatedTime") val updatedTime: String? = null
)

data class ReadOnlyExecutionListResult(
    @Json(name = "category") val category: String? = null,
    @Json(name = "list") val list: List<ReadOnlyExecutionDto>? = null
)

data class ReadOnlyExecutionDto(
    @Json(name = "execId") val execId: String? = null,
    @Json(name = "symbol") val symbol: String? = null,
    @Json(name = "side") val side: String? = null,
    @Json(name = "execQty") val execQty: String? = null,
    @Json(name = "execPrice") val execPrice: String? = null,
    @Json(name = "execFee") val execFee: String? = null,
    @Json(name = "isMaker") val isMaker: Boolean? = null,
    @Json(name = "execType") val execType: String? = null,
    @Json(name = "leavesQty") val leavesQty: String? = null,
    @Json(name = "execTime") val execTime: String? = null
)

data class ReadOnlyFeeRateListResult(
    @Json(name = "list") val list: List<ReadOnlyFeeRateDto>? = null
)

data class ReadOnlyFeeRateDto(
    @Json(name = "symbol") val symbol: String? = null,
    @Json(name = "takerFeeRate") val takerFeeRate: String? = null,
    @Json(name = "makerFeeRate") val makerFeeRate: String? = null
)

/**
 * STRICT MODE A RETROFIT INTERFACE:
 * Contains ONLY @GET endpoints. Zero @POST / @PUT / @DELETE / @PATCH endpoints exist.
 */
interface BybitReadOnlyApi {
    @GET("v5/position/list")
    suspend fun getPositions(
        @Query("category") category: String = "linear",
        @Query("settleCoin") settleCoin: String = "USDT",
        @Query("limit") limit: Int = 200
    ): ReadOnlyBybitResponse<ReadOnlyPositionListResult>

    @GET("v5/position/closed-pnl")
    suspend fun getClosedPnl(
        @Query("category") category: String = "linear",
        @Query("limit") limit: Int = 50
    ): ReadOnlyBybitResponse<ReadOnlyClosedPnlListResult>

    @GET("v5/execution/list")
    suspend fun getExecutions(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String? = null,
        @Query("limit") limit: Int = 50
    ): ReadOnlyBybitResponse<ReadOnlyExecutionListResult>

    @GET("v5/account/fee-rate")
    suspend fun getFeeRate(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String? = null
    ): ReadOnlyBybitResponse<ReadOnlyFeeRateListResult>
}

interface ExchangePositionReader {
    suspend fun fetchLivePositions(
        apiKey: String,
        apiSecret: String,
        exchangeType: String,
        nowMillis: Long = System.currentTimeMillis()
    ): ExchangePositionSyncResult

    suspend fun fetchRecentExecutions(
        apiKey: String,
        apiSecret: String,
        exchangeType: String,
        symbol: String
    ): List<ExchangeExecutionRecord> = emptyList()
}

class BybitReadOnlyPositionClient(
    private val customBaseUrl: String? = null
) : ExchangePositionReader {

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private fun buildApi(apiKey: String, apiSecret: String, env: ReadOnlyBybitEnvironment): BybitReadOnlyApi {
        val client = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .addInterceptor(ReadOnlyBybitAuthInterceptor(apiKey.trim(), apiSecret.trim()))
            .addInterceptor(HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.NONE
                redactHeader("X-BAPI-API-KEY")
                redactHeader("X-BAPI-SIGN")
            })
            .build()

        return Retrofit.Builder()
            .baseUrl(customBaseUrl ?: env.baseUrl)
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(BybitReadOnlyApi::class.java)
    }

    override suspend fun fetchLivePositions(
        apiKey: String,
        apiSecret: String,
        exchangeType: String,
        nowMillis: Long
    ): ExchangePositionSyncResult {
        val cleanKey = apiKey.trim()
        val cleanSecret = apiSecret.trim()
        if (cleanKey.isBlank() || cleanSecret.isBlank()) {
            return ExchangePositionSyncResult(
                isConnected = false,
                hasCredentials = false,
                errorMessage = "Bybit API key and secret are not configured.",
                syncedAtMillis = nowMillis
            )
        }

        val env = ReadOnlyBybitEnvironment.fromExchangeType(exchangeType)
        val api = buildApi(cleanKey, cleanSecret, env)

        return try {
            val usdtRes = api.getPositions(category = "linear", settleCoin = "USDT", limit = 200)
            if (usdtRes.retCode != 0) {
                val hint = when (usdtRes.retCode) {
                    10002 -> "Device clock out of sync — enable Automatic Date & Time."
                    10003 -> "Invalid key for ${env.displayName}. Verify DEMO vs TESTNET vs LIVE selection."
                    10004 -> "Signature mismatch — re-check API Secret."
                    10005 -> "Permission denied — enable Contract Read permissions."
                    10010 -> "IP restriction mismatch — allow your IP or remove IP restriction."
                    else -> usdtRes.retMsg ?: "Unknown error"
                }
                return ExchangePositionSyncResult(
                    isConnected = false,
                    hasCredentials = true,
                    errorMessage = "Bybit [${usdtRes.retCode}]: $hint",
                    syncedAtMillis = nowMillis
                )
            }

            // Also best-effort check USDC settled perpetuals without failing USDT positions
            val usdcList = runCatching {
                val res = api.getPositions(category = "linear", settleCoin = "USDC", limit = 100)
                if (res.retCode == 0) res.result?.list.orEmpty() else emptyList()
            }.getOrDefault(emptyList())

            val rawPositions = usdtRes.result?.list.orEmpty() + usdcList
            val mapped = rawPositions.mapNotNull { dto -> mapPositionDto(dto, env.code, nowMillis) }

            val closedPnlRecords = runCatching {
                val closedRes = api.getClosedPnl(category = "linear", limit = 50)
                if (closedRes.retCode == 0) {
                    closedRes.result?.list.orEmpty().mapNotNull { mapClosedPnlDto(it) }
                } else emptyList()
            }.getOrDefault(emptyList())

            val takerFeePct = runCatching {
                val feeRes = api.getFeeRate(category = "linear", symbol = mapped.firstOrNull()?.symbol ?: "BTCUSDT")
                val rate = feeRes.result?.list?.firstOrNull()?.takerFeeRate?.toDoubleOrNull()
                rate?.takeIf { it.isFinite() && it >= 0.0 }?.times(100.0)
            }.getOrNull()

            ExchangePositionSyncResult(
                isConnected = true,
                hasCredentials = true,
                positions = mapped,
                closedPnlRecords = closedPnlRecords,
                feeRateTakerPct = takerFeePct,
                errorMessage = null,
                syncedAtMillis = nowMillis
            )
        } catch (e: Exception) {
            val friendly = when (e) {
                is java.net.UnknownHostException -> "Cannot resolve ${env.baseUrl} (DNS/offline/blocked)."
                is java.net.SocketTimeoutException -> "Timed out reaching ${env.displayName}."
                is javax.net.ssl.SSLException -> "TLS/SSL error reaching ${env.displayName}."
                else -> e.localizedMessage ?: "Failed to read Bybit positions"
            }
            ExchangePositionSyncResult(
                isConnected = false,
                hasCredentials = true,
                errorMessage = friendly,
                syncedAtMillis = nowMillis
            )
        }
    }

    override suspend fun fetchRecentExecutions(
        apiKey: String,
        apiSecret: String,
        exchangeType: String,
        symbol: String
    ): List<ExchangeExecutionRecord> {
        val cleanKey = apiKey.trim()
        val cleanSecret = apiSecret.trim()
        if (cleanKey.isBlank() || cleanSecret.isBlank()) return emptyList()
        val env = ReadOnlyBybitEnvironment.fromExchangeType(exchangeType)
        val api = buildApi(cleanKey, cleanSecret, env)
        return runCatching {
            val res = api.getExecutions(category = "linear", symbol = symbol.trim().uppercase(Locale.US), limit = 50)
            if (res.retCode != 0) return emptyList()
            res.result?.list.orEmpty().mapNotNull { dto ->
                val sym = dto.symbol?.trim()?.uppercase(Locale.US) ?: return@mapNotNull null
                val qty = dto.execQty?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: return@mapNotNull null
                val price = dto.execPrice?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: return@mapNotNull null
                val fee = dto.execFee?.toDoubleOrNull() ?: 0.0
                val time = dto.execTime?.toLongOrNull() ?: 0L
                ExchangeExecutionRecord(
                    execId = dto.execId ?: "${sym}_${time}_${qty}",
                    symbol = sym,
                    side = dto.side ?: "",
                    execQty = qty,
                    execPrice = price,
                    execFeeUsd = fee,
                    isReduceOnly = false,
                    execTimeMillis = time
                )
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        internal fun mapPositionDto(
            dto: ReadOnlyPositionDto,
            exchangeCode: String,
            nowMillis: Long
        ): ExchangePositionSnapshot? {
            val cleanSymbol = dto.symbol?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return null
            val size = dto.size?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val side = when (dto.side?.trim()?.lowercase(Locale.US)) {
                "buy", "long" -> ProfitPositionSide.LONG
                "sell", "short" -> ProfitPositionSide.SHORT
                else -> return null
            }
            val posIdx = dto.positionIdx ?: 0
            val avgPrice = dto.avgPrice?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val markPrice = dto.markPrice?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: avgPrice
            val liqPrice = dto.liqPrice?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            val posValue = dto.positionValue?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: (size * markPrice)
            val unrealised = dto.unrealisedPnl?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
            val curRealised = dto.curRealisedPnl?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
            val cumRealised = dto.cumRealisedPnl?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
            val sl = dto.stopLoss?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            val tp = dto.takeProfit?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            val trailing = dto.trailingStop?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            val leverage = dto.leverage?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
            val created = dto.createdTime?.toLongOrNull() ?: nowMillis
            val updated = dto.updatedTime?.toLongOrNull() ?: nowMillis

            val positionKey = "${exchangeCode}:${cleanSymbol}:${posIdx}:${side.name}"

            return ExchangePositionSnapshot(
                positionKey = positionKey,
                exchangeEnvironmentCode = exchangeCode,
                symbol = cleanSymbol,
                side = side,
                positionIdx = posIdx,
                size = size,
                avgEntryPrice = avgPrice,
                markPrice = markPrice,
                lastPrice = markPrice,
                liqPrice = liqPrice,
                positionValueUsd = posValue,
                unrealisedPnlUsd = unrealised,
                exchangeCurRealisedPnlUsd = curRealised,
                exchangeCumRealisedPnlUsd = cumRealised,
                exchangeStopLoss = sl,
                exchangeTakeProfit = tp,
                exchangeTrailingStop = trailing,
                leverage = leverage,
                tradeMode = dto.tradeMode ?: 0,
                positionStatus = dto.positionStatus ?: "Normal",
                createdTimeMillis = created,
                updatedTimeMillis = updated,
                fetchedAtMillis = nowMillis
            )
        }

        private fun mapClosedPnlDto(dto: ReadOnlyClosedPnlDto): ExchangeClosedPnlRecord? {
            val sym = dto.symbol?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return null
            val side = when (dto.side?.trim()?.lowercase(Locale.US)) {
                "buy", "long" -> ProfitPositionSide.LONG
                "sell", "short" -> ProfitPositionSide.SHORT
                else -> return null
            }
            val qty = dto.qty?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val entry = dto.avgEntryPrice?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val exit = dto.avgExitPrice?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val pnl = dto.closedPnl?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
            val updated = dto.updatedTime?.toLongOrNull() ?: 0L
            return ExchangeClosedPnlRecord(
                symbol = sym,
                side = side,
                qty = qty,
                avgEntryPrice = entry,
                avgExitPrice = exit,
                closedPnlUsd = pnl,
                updatedTimeMillis = updated
            )
        }
    }
}

private class ReadOnlyBybitAuthInterceptor(
    private val apiKey: String,
    private val apiSecret: String
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (!original.method.equals("GET", ignoreCase = true)) {
            throw SecurityException("MODE A Read-Only Violation: Non-GET method '${original.method}' blocked in Profit Management.")
        }

        val timestamp = System.currentTimeMillis().toString()
        val recvWindow = "10000"
        val queryString = original.url.encodedQuery ?: ""
        val payloadToSign = timestamp + apiKey + recvWindow + queryString
        val signature = hmacSha256(apiSecret, payloadToSign)

        val request = original.newBuilder()
            .header("X-BAPI-API-KEY", apiKey)
            .header("X-BAPI-TIMESTAMP", timestamp)
            .header("X-BAPI-RECV-WINDOW", recvWindow)
            .header("X-BAPI-SIGN-TYPE", "2")
            .header("X-BAPI-SIGN", signature)
            .build()

        return chain.proceed(request)
    }

    private fun hmacSha256(secret: String, data: String): String {
        val sha256Hmac = Mac.getInstance("HmacSHA256")
        val secretKey = SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256")
        sha256Hmac.init(secretKey)
        val hash = sha256Hmac.doFinal(data.toByteArray(StandardCharsets.UTF_8))
        return hash.joinToString("") { "%02x".format(it) }
    }
}
