package com.example.model

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class CloudScannerCycleDto(
    @Json(name = "cycle_id") val cycleId: String,
    @Json(name = "started_at") val startedAt: String,
    @Json(name = "completed_at") val completedAt: String?,
    @Json(name = "total_symbols") val totalSymbols: Int,
    @Json(name = "completed_symbols") val completedSymbols: Int,
    @Json(name = "failed_symbols") val failedSymbols: Int,
    @Json(name = "status") val status: String
)

@JsonClass(generateAdapter = true)
data class CloudScannerSymbolDto(
    @Json(name = "symbol") val symbol: String,
    @Json(name = "base_asset") val baseAsset: String,
    @Json(name = "quote_volume_24h") val quoteVolume24h: Double,
    @Json(name = "funding_rate") val fundingRate: Double,
    @Json(name = "mark_price") val markPrice: Double,
    @Json(name = "overall_status") val overallStatus: String,
    @Json(name = "unified_decision") val unifiedDecision: String?,
    @Json(name = "unified_score") val unifiedScore: Int?,
    @Json(name = "last_scanned_at") val lastScannedAt: String?
)

@JsonClass(generateAdapter = true)
data class CloudTradingSignalDto(
    @Json(name = "signal_id") val signalId: String,
    @Json(name = "symbol") val symbol: String,
    @Json(name = "direction") val direction: String,
    @Json(name = "entry_timeframe") val entryTimeframe: String,
    @Json(name = "entry_price") val entryPrice: Double,
    @Json(name = "stop_loss") val stopLoss: Double,
    @Json(name = "tp1") val tp1: Double,
    @Json(name = "tp2") val tp2: Double,
    @Json(name = "tp3") val tp3: Double,
    @Json(name = "confidence_score") val confidenceScore: Int,
    @Json(name = "signal_quality") val signalQuality: String,
    @Json(name = "candle_confirmation_time_ms") val candleConfirmationTimeMs: Long,
    @Json(name = "created_at") val createdAt: String
)
