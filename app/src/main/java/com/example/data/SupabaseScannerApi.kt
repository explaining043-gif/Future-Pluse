package com.example.data

import com.example.model.AckNotificationOutboxRequestDto
import com.example.model.CloudScannerCycleDto
import com.example.model.CloudScannerHealthSummaryDto
import com.example.model.CloudScannerSymbolDto
import com.example.model.CloudTradingSignalDto
import com.example.model.SyncCloudSignalsCursorRequestDto
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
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
        @Query("order") order: String = "quote_volume_24h.desc",
        @Query("limit") limit: Int = 1000
    ): List<CloudScannerSymbolDto>

    @GET("rest/v1/trading_signals")
    suspend fun getTradingSignals(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Query("order") order: String = "created_at.desc",
        @Query("limit") limit: Int = 200
    ): List<CloudTradingSignalDto>

    @POST("rest/v1/rpc/sync_cloud_signals_cursor")
    suspend fun syncCloudSignalsCursor(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Body body: SyncCloudSignalsCursorRequestDto
    ): List<CloudTradingSignalDto>

    @POST("rest/v1/rpc/ack_notification_outbox")
    suspend fun ackNotificationOutbox(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Body body: AckNotificationOutboxRequestDto
    ): Response<Int>

    @POST("rest/v1/rpc/get_scanner_health_summary")
    suspend fun getScannerHealthSummary(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null
    ): List<CloudScannerHealthSummaryDto>

    @POST("functions/v1/scanner-dispatcher")
    suspend fun triggerScannerDispatcher(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Body body: Map<String, Boolean> = emptyMap()
    ): Response<Map<String, Any?>>

    @POST("rest/v1/rpc/recover_stalled_scanner_cycle")
    suspend fun recoverStalledScannerCycle(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Body body: Map<String, String> = emptyMap()
    ): Response<Map<String, Any?>>
}
