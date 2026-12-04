package com.example.data

import com.squareup.moshi.Json
import retrofit2.http.GET
import retrofit2.http.Query

data class BybitTickerItemDto(
    @Json(name = "symbol") val symbol: String,
    @Json(name = "lastPrice") val lastPrice: String? = null,
    @Json(name = "highPrice24h") val highPrice24h: String? = null,
    @Json(name = "lowPrice24h") val lowPrice24h: String? = null,
    @Json(name = "turnover24h") val turnover24h: String? = null,
    @Json(name = "volume24h") val volume24h: String? = null,
    @Json(name = "fundingRate") val fundingRate: String? = null
)

data class BybitTickerResultDto(
    @Json(name = "category") val category: String? = null,
    @Json(name = "list") val list: List<BybitTickerItemDto> = emptyList()
)

data class BybitTickerResponseDto(
    @Json(name = "retCode") val retCode: Int = 0,
    @Json(name = "retMsg") val retMsg: String? = null,
    @Json(name = "result") val result: BybitTickerResultDto? = null
)

data class BybitKlineResponseDto(
    @Json(name = "retCode") val retCode: Int = 0,
    @Json(name = "retMsg") val retMsg: String? = null,
    @Json(name = "result") val result: BybitKlineResultDto? = null
)

data class BybitKlineResultDto(
    @Json(name = "symbol") val symbol: String? = null,
    @Json(name = "category") val category: String? = null,
    @Json(name = "list") val list: List<List<String>> = emptyList()
)

interface BybitFuturesApi {
    @GET("v5/market/tickers")
    suspend fun getTickers(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String? = null
    ): BybitTickerResponseDto

    @GET("v5/market/kline")
    suspend fun getKlines(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String,
        @Query("interval") interval: String,
        @Query("limit") limit: Int = 200
    ): BybitKlineResponseDto
}
