package com.example.data

import com.squareup.moshi.Json
import retrofit2.http.GET
import retrofit2.http.Query

data class ServerTimeDto(
    @Json(name = "serverTime") val serverTime: Long
)

data class FuturesTicker24hDto(
    @Json(name = "symbol") val symbol: String,
    @Json(name = "priceChangePercent") val priceChangePercent: String? = null,
    @Json(name = "lastPrice") val lastPrice: String? = null,
    @Json(name = "highPrice") val highPrice: String? = null,
    @Json(name = "lowPrice") val lowPrice: String? = null,
    @Json(name = "volume") val volume: String? = null,
    @Json(name = "quoteVolume") val quoteVolume: String? = null
)

data class PremiumIndexDto(
    @Json(name = "symbol") val symbol: String,
    @Json(name = "markPrice") val markPrice: String? = null,
    @Json(name = "indexPrice") val indexPrice: String? = null,
    @Json(name = "lastFundingRate") val lastFundingRate: String? = null,
    @Json(name = "nextFundingTime") val nextFundingTime: Long? = null
)

data class OpenInterestDto(
    @Json(name = "symbol") val symbol: String,
    @Json(name = "openInterest") val openInterest: String? = null
)

data class ExchangeInfoDto(
    @Json(name = "symbols") val symbols: List<ExchangeSymbolDto> = emptyList()
)

data class SymbolFilterDto(
    @Json(name = "filterType") val filterType: String,
    @Json(name = "tickSize") val tickSize: String? = null,
    @Json(name = "stepSize") val stepSize: String? = null,
    @Json(name = "minQty") val minQty: String? = null
)

data class ExchangeSymbolDto(
    @Json(name = "symbol") val symbol: String,
    @Json(name = "status") val status: String,
    @Json(name = "baseAsset") val baseAsset: String? = null,
    @Json(name = "quoteAsset") val quoteAsset: String,
    @Json(name = "contractType") val contractType: String? = null,
    @Json(name = "filters") val filters: List<SymbolFilterDto>? = null
)

data class DepthSnapshotDto(
    @Json(name = "lastUpdateId") val lastUpdateId: Long = 0L,
    @Json(name = "E") val eventTime: Long? = null,
    @Json(name = "bids") val bids: List<List<String>> = emptyList(),
    @Json(name = "asks") val asks: List<List<String>> = emptyList()
)

data class FuturesTradeDto(
    @Json(name = "id") val id: Long = 0L,
    @Json(name = "price") val price: String = "0",
    @Json(name = "qty") val qty: String = "0",
    @Json(name = "quoteQty") val quoteQty: String = "0",
    @Json(name = "time") val time: Long = 0L,
    @Json(name = "isBuyerMaker") val isBuyerMaker: Boolean = false
)

data class OpenInterestHistDto(
    @Json(name = "symbol") val symbol: String = "",
    @Json(name = "sumOpenInterest") val sumOpenInterest: String = "0",
    @Json(name = "sumOpenInterestValue") val sumOpenInterestValue: String = "0",
    @Json(name = "timestamp") val timestamp: Long = 0L
)

data class LongShortRatioDto(
    @Json(name = "symbol") val symbol: String = "",
    @Json(name = "longShortRatio") val longShortRatio: String = "1.0",
    @Json(name = "longAccount") val longAccount: String = "0.5",
    @Json(name = "shortAccount") val shortAccount: String = "0.5",
    @Json(name = "timestamp") val timestamp: Long = 0L
)

interface BinanceFuturesApi {
    @GET("fapi/v1/klines")
    suspend fun getKlines(
        @Query("symbol") symbol: String,
        @Query("interval") interval: String,
        @Query("limit") limit: Int = 250,
        @Query("endTime") endTime: Long? = null
    ): List<List<Any>>

    @GET("fapi/v1/klines")
    suspend fun getKlinesWithStart(
        @Query("symbol") symbol: String,
        @Query("interval") interval: String,
        @Query("limit") limit: Int = 250,
        @Query("endTime") endTime: Long? = null,
        @Query("startTime") startTime: Long? = null
    ): List<List<Any>> = getKlines(symbol, interval, limit, endTime)

    @GET("fapi/v1/ticker/24hr")
    suspend fun getTicker24hr(
        @Query("symbol") symbol: String
    ): FuturesTicker24hDto

    @GET("fapi/v1/ticker/24hr")
    suspend fun getAllTickers24hr(): List<FuturesTicker24hDto>

    @GET("fapi/v1/premiumIndex")
    suspend fun getPremiumIndex(
        @Query("symbol") symbol: String
    ): PremiumIndexDto

    @GET("fapi/v1/premiumIndex")
    suspend fun getAllPremiumIndices(): List<PremiumIndexDto>

    @GET("fapi/v1/openInterest")
    suspend fun getOpenInterest(
        @Query("symbol") symbol: String
    ): OpenInterestDto

    @GET("fapi/v1/exchangeInfo")
    suspend fun getExchangeInfo(): ExchangeInfoDto

    @GET("fapi/v1/time")
    suspend fun getServerTime(): ServerTimeDto

    @GET("fapi/v1/depth")
    suspend fun getDepth(
        @Query("symbol") symbol: String,
        @Query("limit") limit: Int = 20
    ): DepthSnapshotDto = DepthSnapshotDto()

    @GET("fapi/v1/trades")
    suspend fun getRecentTrades(
        @Query("symbol") symbol: String,
        @Query("limit") limit: Int = 100
    ): List<FuturesTradeDto> = emptyList()

    @GET("futures/data/openInterestHist")
    suspend fun getOpenInterestHist(
        @Query("symbol") symbol: String,
        @Query("period") period: String = "15m",
        @Query("limit") limit: Int = 24
    ): List<OpenInterestHistDto> = emptyList()

    @GET("futures/data/globalLongShortAccountRatio")
    suspend fun getGlobalLongShortRatio(
        @Query("symbol") symbol: String,
        @Query("period") period: String = "15m",
        @Query("limit") limit: Int = 12
    ): List<LongShortRatioDto> = emptyList()
}

interface BinanceVisionMirrorApi {
    @GET("api/v3/klines")
    suspend fun getKlines(
        @Query("symbol") symbol: String,
        @Query("interval") interval: String,
        @Query("limit") limit: Int = 250,
        @Query("endTime") endTime: Long? = null
    ): List<List<Any>>

    @GET("api/v3/klines")
    suspend fun getKlinesWithStart(
        @Query("symbol") symbol: String,
        @Query("interval") interval: String,
        @Query("limit") limit: Int = 250,
        @Query("endTime") endTime: Long? = null,
        @Query("startTime") startTime: Long? = null
    ): List<List<Any>> = getKlines(symbol, interval, limit, endTime)

    @GET("api/v3/ticker/24hr")
    suspend fun getTicker24hr(
        @Query("symbol") symbol: String
    ): FuturesTicker24hDto

    @GET("api/v3/ticker/24hr")
    suspend fun getAllTickers24hr(): List<FuturesTicker24hDto>

    @GET("api/v3/exchangeInfo")
    suspend fun getExchangeInfo(): ExchangeInfoDto

    @GET("api/v3/time")
    suspend fun getServerTime(): ServerTimeDto
}
