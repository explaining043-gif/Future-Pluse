package com.example.data

import com.example.model.CloudScannerCycleDto
import com.example.model.CloudScannerSymbolDto
import com.example.model.CloudTradingSignalDto
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Query

interface SupabaseScannerApi {
    @GET("rest/v1/scanner_cycles")
    suspend fun getLatestCycles(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Query("order") order: String = "started_at.desc",
        @Query("limit") limit: Int = 1
    ): List<CloudScannerCycleDto>

    @GET("rest/v1/scanner_symbols")
    suspend fun getScannerSymbols(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Query("order") order: String = "quote_volume_24h.desc"
    ): List<CloudScannerSymbolDto>

    @GET("rest/v1/trading_signals")
    suspend fun getTradingSignals(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Query("order") order: String = "created_at.desc",
        @Query("limit") limit: Int = 50
    ): List<CloudTradingSignalDto>
}
