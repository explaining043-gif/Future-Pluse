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
import retrofit2.http.POST
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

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

data class BybitApiResponse(
    @Json(name = "retCode") val retCode: Int = 0,
    @Json(name = "retMsg") val retMsg: String? = null,
    @Json(name = "result") val result: Any? = null
)

interface BybitTradingApi {
    @POST("v5/position/set-leverage")
    suspend fun setLeverage(@Body request: BybitLeverageRequest): BybitApiResponse

    @POST("v5/order/create")
    suspend fun createOrder(@Body request: BybitOrderRequest): BybitApiResponse
}

class BybitTradingApiClient(
    private val apiKey: String,
    private val apiSecret: String,
    private val isTestnet: Boolean = true
) {
    private val baseUrl: String = if (isTestnet) "https://api-testnet.bybit.com/" else "https://api.bybit.com/"

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .addInterceptor(BybitAuthInterceptor(apiKey, apiSecret))
            .addInterceptor(HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.BODY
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

    suspend fun executeOrder(
        symbol: String,
        isLong: Boolean,
        qty: String,
        leverage: Int,
        stopLoss: Double?,
        takeProfit: Double?
    ): Result<String> = runCatching {
        if (apiKey.isBlank() || apiSecret.isBlank()) {
            throw IllegalArgumentException("Bybit API Key or Secret is missing.")
        }

        // 1. Set Leverage
        val levStr = leverage.toString()
        val levRes = api.setLeverage(
            BybitLeverageRequest(
                symbol = symbol.trim().uppercase(),
                buyLeverage = levStr,
                sellLeverage = levStr
            )
        )
        if (levRes.retCode != 0 && levRes.retCode != 110043) { // 110043 = leverage not modified (already set)
            throw RuntimeException("Bybit Set Leverage failed: [${levRes.retCode}] ${levRes.retMsg}")
        }

        // 2. Create Order
        val side = if (isLong) "Buy" else "Sell"
        val orderRes = api.createOrder(
            BybitOrderRequest(
                symbol = symbol.trim().uppercase(),
                side = side,
                orderType = "Market",
                qty = qty,
                stopLoss = stopLoss?.toString(),
                takeProfit = takeProfit?.toString()
            )
        )
        if (orderRes.retCode != 0) {
            throw RuntimeException("Bybit Create Order failed: [${orderRes.retCode}] ${orderRes.retMsg}")
        }

        "Order successfully placed on Bybit (${if (isTestnet) "Testnet/Demo" else "Mainnet"}): $side $qty $symbol (SL: $stopLoss, TP: $takeProfit)"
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

        val bodyString = original.body?.let { requestBody ->
            val buffer = Buffer()
            requestBody.writeTo(buffer)
            buffer.readString(StandardCharsets.UTF_8)
        } ?: ""

        val payloadToSign = timestamp + apiKey + recvWindow + bodyString
        val signature = hmacSha256(apiSecret, payloadToSign)

        val signedRequest = original.newBuilder()
            .header("X-BAPI-API-KEY", apiKey)
            .header("X-BAPI-TIMESTAMP", timestamp)
            .header("X-BAPI-RECV-WINDOW", recvWindow)
            .header("X-BAPI-SIGN", signature)
            .header("Content-Type", "application/json")
            .build()

        return chain.proceed(signedRequest)
    }

    private fun hmacSha256(secret: String, data: String): String {
        val sha256Hmac = Mac.getInstance("HmacSHA256")
        val secretKey = SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256")
        sha256Hmac.init(secretKey)
        val hash = sha256Hmac.doFinal(data.toByteArray(StandardCharsets.UTF_8))
        return hash.joinToString("") { "%02x".format(it) }
    }
}
