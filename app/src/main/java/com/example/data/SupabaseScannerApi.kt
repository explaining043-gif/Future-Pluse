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
    @GET("rest/v1/scanner_cycles?select=cycle_id,started_at,completed_at,heartbeat_at,total_symbols,universe_count,completed_symbols,failed_symbols,total_batches,completed_batches,failed_batches,pending_batches,trigger_source,engine_version,active_engines,error_summary,status")
    suspend fun getLatestCycles(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Query("order") order: String = "started_at.desc",
        @Query("limit") limit: Int = 1
    ): List<CloudScannerCycleDto>

    @GET("rest/v1/scanner_cycles?select=cycle_id,started_at,completed_at,heartbeat_at,total_symbols,universe_count,completed_symbols,failed_symbols,total_batches,completed_batches,failed_batches,pending_batches,trigger_source,engine_version,error_summary,status")
    suspend fun getLatestCyclesLegacy(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Query("order") order: String = "started_at.desc",
        @Query("limit") limit: Int = 1
    ): List<CloudScannerCycleDto>

    @GET("rest/v1/scanner_symbols?select=symbol,base_asset,quote_volume_24h,funding_rate,mark_price,overall_status,unified_decision,unified_score,last_scanned_at")
    suspend fun getScannerSymbols(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Query("order") order: String = "quote_volume_24h.desc",
        @Query("limit") limit: Int = 1000
    ): List<CloudScannerSymbolDto>

    @GET("rest/v1/trading_signals?select=signal_id,symbol,direction,entry_timeframe,entry_price,entry_zone_low,entry_zone_high,stop_loss,tp1,tp2,tp3,net_rr_tp1,net_rr_tp2,confidence_score,signal_quality,regime,engine_id,engine_version,configuration_version,selection_revision,signal_reason,invalidation_condition,score_summary,timeframe_summary,elliott_wave_summary,elliott_ai_insight,institutional_ai_summary,ai_decision_status,ai_final_decision,candle_confirmation_time_ms,expires_at_ms,lifecycle_status,expired_at,invalidated_at,completed_at,setup_fingerprint,warning_reason,warning_at,tp1_hit_at,tp2_hit_at,tp3_hit_at,stopped_at,monitoring_status,updated_at,created_at")
    suspend fun getTradingSignals(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Query("engine_id") engineIdFilter: String? = null,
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
}
