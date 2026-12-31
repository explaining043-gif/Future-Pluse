package com.example.model

import com.squareup.moshi.Json

data class CloudScannerCycleDto(
    @Json(name = "cycle_id") val cycleId: String,
    @Json(name = "started_at") val startedAt: String,
    @Json(name = "completed_at") val completedAt: String? = null,
    @Json(name = "heartbeat_at") val heartbeatAt: String? = null,
    @Json(name = "total_symbols") val totalSymbols: Int = 0,
    @Json(name = "universe_count") val universeCount: Int = 0,
    @Json(name = "completed_symbols") val completedSymbols: Int = 0,
    @Json(name = "failed_symbols") val failedSymbols: Int = 0,
    @Json(name = "total_batches") val totalBatches: Int = 0,
    @Json(name = "completed_batches") val completedBatches: Int = 0,
    @Json(name = "failed_batches") val failedBatches: Int = 0,
    @Json(name = "pending_batches") val pendingBatches: Int = 0,
    @Json(name = "trigger_source") val triggerSource: String? = null,
    @Json(name = "engine_version") val engineVersion: String? = null,
    @Json(name = "active_engines") val activeEngines: List<String>? = null,
    @Json(name = "error_summary") val errorSummary: String? = null,
    @Json(name = "status") val status: String
)

data class CloudScannerSymbolDto(
    @Json(name = "symbol") val symbol: String,
    @Json(name = "base_asset") val baseAsset: String,
    @Json(name = "quote_volume_24h") val quoteVolume24h: Double = 0.0,
    @Json(name = "funding_rate") val fundingRate: Double = 0.0,
    @Json(name = "mark_price") val markPrice: Double = 0.0,
    @Json(name = "overall_status") val overallStatus: String,
    @Json(name = "unified_decision") val unifiedDecision: String? = null,
    @Json(name = "unified_score") val unifiedScore: Int? = null,
    @Json(name = "last_scanned_at") val lastScannedAt: String? = null
)

data class CloudTfSnapshotDto(
    @Json(name = "timeframe") val timeframe: String? = null,
    @Json(name = "closePrice") val closePrice: Double? = null,
    @Json(name = "trendBias") val trendBias: String? = null,
    @Json(name = "marketStructure") val marketStructure: String? = null,
    @Json(name = "rsi14") val rsi14: Double? = null,
    @Json(name = "macdHist") val macdHist: Double? = null,
    @Json(name = "atr14") val atr14: Double? = null,
    @Json(name = "adx14") val adx14: Double? = null,
    @Json(name = "bbWidthPct") val bbWidthPct: Double? = null,
    @Json(name = "volumeRatio") val volumeRatio: Double? = null,
    @Json(name = "closedAtMillis") val closedAtMillis: Long? = null
)

data class CloudTimeframeSummaryDto(
    @Json(name = "summary") val summary: String? = null,
    @Json(name = "snapshots") val snapshots: Map<String, CloudTfSnapshotDto>? = null
)

data class CloudElliottWaveSummaryDto(
    @Json(name = "pattern") val pattern: String? = null,
    @Json(name = "direction") val direction: String? = null,
    @Json(name = "degree") val degree: String? = null,
    @Json(name = "current_wave") val currentWave: String? = null,
    @Json(name = "validity") val validity: String? = null,
    @Json(name = "wave_quality_score") val waveQualityScore: Int? = null,
    @Json(name = "invalidation_price") val invalidationPrice: Double? = null,
    @Json(name = "mtf_alignment") val mtfAlignment: String? = null,
    @Json(name = "reversal_state") val reversalState: String? = null,
    @Json(name = "primary_summary") val primarySummary: String? = null,
    @Json(name = "alt_summary") val altSummary: String? = null
)

data class CloudElliottWaveAiInsightDto(
    @Json(name = "model_used") val modelUsed: String? = null,
    @Json(name = "narrative_summary") val narrativeSummary: String? = null,
    @Json(name = "primary_vs_alt_reasoning") val primaryVsAltReasoning: String? = null,
    @Json(name = "invalidation_explanation") val invalidationExplanation: String? = null,
    @Json(name = "risk_caution") val riskCaution: String? = null,
    @Json(name = "ai_bias_note") val aiBiasNote: String? = null,
    @Json(name = "cache_hit") val cacheHit: Boolean? = null,
    @Json(name = "is_fallback") val isFallback: Boolean? = null,
    @Json(name = "generated_at_ms") val generatedAtMs: Long? = null
)

data class CloudInstitutionalMtfAssessmentDto(
    @Json(name = "daily") val daily: String? = null,
    @Json(name = "four_hour") val fourHour: String? = null,
    @Json(name = "one_hour") val oneHour: String? = null,
    @Json(name = "fifteen_minute") val fifteenMinute: String? = null
)

data class CloudInstitutionalScenarioDto(
    @Json(name = "direction") val direction: String? = null,
    @Json(name = "confirmation") val confirmation: String? = null,
    @Json(name = "invalidation") val invalidation: String? = null
)

data class CloudInstitutionalAiSummaryDto(
    @Json(name = "symbol") val symbol: String? = null,
    @Json(name = "ai_execution_status") val aiExecutionStatus: String? = null,
    @Json(name = "quantitative_status") val quantitativeStatus: String? = null,
    @Json(name = "ai_display_status") val aiDisplayStatus: String? = null,
    @Json(name = "final_decision") val finalDecision: String? = null,
    @Json(name = "gemini_decision") val geminiDecision: String? = null,
    @Json(name = "market_bias") val marketBias: String? = null,
    @Json(name = "trend_maturity") val trendMaturity: String? = null,
    @Json(name = "market_regime") val marketRegime: String? = null,
    @Json(name = "mtf_alignment") val mtfAlignment: String? = null,
    @Json(name = "mtf_assessment") val mtfAssessment: CloudInstitutionalMtfAssessmentDto? = null,
    @Json(name = "entry_timing") val entryTiming: String? = null,
    @Json(name = "entry_quality") val entryQuality: String? = null,
    @Json(name = "preferred_action") val preferredAction: String? = null,
    @Json(name = "reversal_risk") val reversalRisk: String? = null,
    @Json(name = "reversal_direction") val reversalDirection: String? = null,
    @Json(name = "trend_exhaustion_detected") val trendExhaustionDetected: Boolean? = null,
    @Json(name = "bullish_scenario") val bullishScenario: String? = null,
    @Json(name = "bearish_scenario") val bearishScenario: String? = null,
    @Json(name = "primary_scenario") val primaryScenario: CloudInstitutionalScenarioDto? = null,
    @Json(name = "alternative_scenario") val alternativeScenario: CloudInstitutionalScenarioDto? = null,
    @Json(name = "counter_argument") val counterArgument: String? = null,
    @Json(name = "reasoning") val reasoning: String? = null,
    @Json(name = "reason_codes") val reasonCodes: List<String>? = null,
    @Json(name = "model_used") val modelUsed: String? = null,
    @Json(name = "prompt_version") val promptVersion: String? = null,
    @Json(name = "feature_hash") val featureHash: String? = null,
    @Json(name = "cache_hit") val cacheHit: Boolean? = null,
    @Json(name = "analyzed_at_ms") val analyzedAtMs: Long? = null
)

data class CloudTradingSignalDto(
    @Json(name = "signal_id") val signalId: String,
    @Json(name = "symbol") val symbol: String,
    @Json(name = "direction") val direction: String,
    @Json(name = "entry_timeframe") val entryTimeframe: String,
    @Json(name = "entry_price") val entryPrice: Double,
    @Json(name = "entry_zone_low") val entryZoneLow: Double? = null,
    @Json(name = "entry_zone_high") val entryZoneHigh: Double? = null,
    @Json(name = "stop_loss") val stopLoss: Double,
    @Json(name = "tp1") val tp1: Double,
    @Json(name = "tp2") val tp2: Double,
    @Json(name = "tp3") val tp3: Double,
    @Json(name = "net_rr_tp1") val netRrTp1: Double? = null,
    @Json(name = "net_rr_tp2") val netRrTp2: Double? = null,
    @Json(name = "confidence_score") val confidenceScore: Int,
    @Json(name = "signal_quality") val signalQuality: String,
    @Json(name = "regime") val regime: String? = null,
    @Json(name = "engine_id") val engineId: String? = "ATLAS",
    @Json(name = "engine_version") val engineVersion: String? = null,
    @Json(name = "configuration_version") val configurationVersion: String? = "atlas-cfg-1.0.0",
    @Json(name = "selection_revision") val selectionRevision: Long? = 1L,
    @Json(name = "signal_reason") val signalReason: String? = null,
    @Json(name = "invalidation_condition") val invalidationCondition: String? = null,
    @Json(name = "score_summary") val scoreSummary: String? = null,
    @Json(name = "timeframe_summary") val timeframeSummary: CloudTimeframeSummaryDto? = null,
    @Json(name = "elliott_wave_summary") val elliottWaveSummary: CloudElliottWaveSummaryDto? = null,
    @Json(name = "elliott_ai_insight") val elliottAiInsight: CloudElliottWaveAiInsightDto? = null,
    @Json(name = "institutional_ai_summary") val institutionalAiSummary: CloudInstitutionalAiSummaryDto? = null,
    @Json(name = "ai_decision_status") val aiDecisionStatus: String? = null,
    @Json(name = "ai_final_decision") val aiFinalDecision: String? = null,
    @Json(name = "candle_confirmation_time_ms") val candleConfirmationTimeMs: Long = 0L,
    @Json(name = "expires_at_ms") val expiresAtMs: Long = 0L,
    @Json(name = "lifecycle_status") val lifecycleStatus: String? = null,
    @Json(name = "expired_at") val expiredAt: String? = null,
    @Json(name = "invalidated_at") val invalidatedAt: String? = null,
    @Json(name = "completed_at") val completedAt: String? = null,
    @Json(name = "setup_fingerprint") val setupFingerprint: String? = null,
    @Json(name = "warning_reason") val warningReason: String? = null,
    @Json(name = "warning_at") val warningAt: String? = null,
    @Json(name = "tp1_hit_at") val tp1HitAt: String? = null,
    @Json(name = "tp2_hit_at") val tp2HitAt: String? = null,
    @Json(name = "tp3_hit_at") val tp3HitAt: String? = null,
    @Json(name = "stopped_at") val stoppedAt: String? = null,
    @Json(name = "monitoring_status") val monitoringStatus: String? = null,
    @Json(name = "updated_at") val updatedAt: String? = null,
    @Json(name = "created_at") val createdAt: String,
    @Json(name = "outbox_event_id") val outboxEventId: String? = null,
    @Json(name = "outbox_status") val outboxStatus: String? = null,
    @Json(name = "outbox_event_type") val outboxEventType: String? = null
) {
    fun parsedLifecycleState(): HighAccuracySignalState =
        try {
            if (lifecycleStatus.isNullOrBlank()) HighAccuracySignalState.CONFIRMED
            else HighAccuracySignalState.valueOf(lifecycleStatus.trim().uppercase())
        } catch (_: Exception) {
            HighAccuracySignalState.CONFIRMED
        }

    fun hasWarning(): Boolean =
        parsedLifecycleState() == HighAccuracySignalState.WARNING || !warningReason.isNullOrBlank()

    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val state = parsedLifecycleState()
        if (state.isTerminal) {
            return true
        }
        if (expiresAtMs <= 0L) return false
        return nowMillis >= expiresAtMs
    }

    fun isLiveActive(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val state = parsedLifecycleState()
        if (state.isTerminal) return false
        if (expiresAtMs > 0L && nowMillis >= expiresAtMs && (state == HighAccuracySignalState.CONFIRMED || state == HighAccuracySignalState.WARNING)) {
            return false
        }
        return state.isLiveActive
    }

    fun resolvedLifecycleLabel(nowMillis: Long = System.currentTimeMillis()): String {
        val state = parsedLifecycleState()
        return when (state) {
            HighAccuracySignalState.CONFIRMED ->
                if (expiresAtMs > 0L && nowMillis >= expiresAtMs) "EXPIRED" else "ACTIVE"
            HighAccuracySignalState.WARNING ->
                if (expiresAtMs > 0L && nowMillis >= expiresAtMs) "EXPIRED" else "WARNING"
            HighAccuracySignalState.TP1_HIT -> "TP1 HIT"
            HighAccuracySignalState.TP2_HIT -> "TP2 HIT"
            HighAccuracySignalState.TP3_HIT -> "TP3 HIT"
            HighAccuracySignalState.STOPPED -> "STOPPED"
            HighAccuracySignalState.INVALIDATED -> "INVALIDATED"
            HighAccuracySignalState.EXPIRED -> "EXPIRED"
            HighAccuracySignalState.CANCELLED -> "CANCELLED"
            HighAccuracySignalState.PENDING -> "PENDING"
        }
    }

    fun resolvedAiDisplayStatus(): String =
        institutionalAiSummary?.aiDisplayStatus
            ?: aiDecisionStatus
            ?: "AI NOT REVIEWED"

    fun isTradeNotificationEligible(nowMillis: Long = System.currentTimeMillis()): Boolean {
        if (isExpired(nowMillis)) return false
        val dir = resolvedDirection()
        if (dir == SignalDirection.NEUTRAL) return false
        val aiDecision = (aiFinalDecision ?: institutionalAiSummary?.finalDecision).orEmpty().trim().uppercase()
        val aiStatus = resolvedAiDisplayStatus().trim().uppercase().replace('_', ' ')
        if (aiDecision in setOf("WAIT", "REJECT", "INSUFFICIENT_DATA") &&
            aiStatus !in setOf("", "AI UNAVAILABLE", "AI NOT REVIEWED")
        ) {
            return false
        }
        if (aiStatus in setOf("WATCHING ENTRY ZONE", "ZONE REACHED", "CONFIRMING", "ANALYZING", "REJECTED", "INVALIDATED", "EXPIRED")) {
            return false
        }
        return true
    }

    fun resolvedDirection(): SignalDirection = when {
        direction.equals("CONFIRMED_LONG", ignoreCase = true) ||
            direction.equals("CONFIRM_LONG", ignoreCase = true) ||
            direction.equals("STRONG_LONG", ignoreCase = true) -> SignalDirection.STRONG_LONG
        direction.equals("CONFIRMED_SHORT", ignoreCase = true) ||
            direction.equals("CONFIRM_SHORT", ignoreCase = true) ||
            direction.equals("STRONG_SHORT", ignoreCase = true) -> SignalDirection.STRONG_SHORT
        direction.contains("LONG", ignoreCase = true) -> SignalDirection.LONG
        direction.contains("SHORT", ignoreCase = true) -> SignalDirection.SHORT
        else -> SignalDirection.NEUTRAL
    }

    fun toTriggeredAlertEvent(isMissedSync: Boolean = false): TriggeredAlertEvent {
        val mappedDir = resolvedDirection()
        val dirShort = if (mappedDir == SignalDirection.LONG || mappedDir == SignalDirection.STRONG_LONG) "LONG" else "SHORT"
        val resolvedEngineId = when (engineId?.trim()?.uppercase()) {
            "ORION" -> "ORION"
            "TRITON" -> "TRITON"
            else -> "ATLAS"
        }
        val prefix = if (isMissedSync) "[MISSED SYNC] " else ""
        return TriggeredAlertEvent(
            id = "cloud_$signalId",
            symbol = symbol,
            timeframeCode = entryTimeframe,
            title = "[$resolvedEngineId] $prefix$dirShort • $symbol ($entryTimeframe) • $confidenceScore/100",
            message = signalReason?.takeIf { it.isNotBlank() }
                ?: "${signalQuality} setup • ${regime ?: "Cloud MTF Parity"}",
            directionName = mappedDir.name,
            triggerPrice = entryPrice,
            stopLoss = stopLoss,
            takeProfit1 = tp1,
            confidencePct = confidenceScore,
            triggeredAtMillis = candleConfirmationTimeMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
            signalId = signalId,
            outboxEventId = outboxEventId,
            entryZoneLow = entryZoneLow,
            entryZoneHigh = entryZoneHigh,
            takeProfit2 = tp2,
            takeProfit3 = tp3,
            signalReason = signalReason,
            invalidationCondition = invalidationCondition,
            scoreSummary = scoreSummary,
            timeframeSummaryText = timeframeSummary?.summary,
            expiresAtMillis = expiresAtMs.takeIf { it > 0L },
            isMissedSync = isMissedSync,
            eventType = outboxEventType ?: "SIGNAL_CONFIRMED",
            eventVersion = 1,
            exchange = "Bybit",
            engineId = resolvedEngineId,
            engineVersion = engineVersion ?: when (resolvedEngineId) {
                "ORION" -> "orion-1.0.0"
                "TRITON" -> "triton-dec13-verified-1.0.0"
                else -> "v4-adaptive-persistence"
            },
            configurationVersion = configurationVersion ?: when (resolvedEngineId) {
                "ORION" -> "orion-cfg-1.0.0"
                "TRITON" -> "triton-cfg-1.0.0"
                else -> "atlas-cfg-1.0.0"
            },
            selectionRevision = selectionRevision ?: 1L
        )
    }
}

data class CloudScannerHealthSummaryDto(
    @Json(name = "health_status") val healthStatus: String = "STALLED",
    @Json(name = "latest_cycle_id") val latestCycleId: String? = null,
    @Json(name = "latest_cycle_status") val latestCycleStatus: String? = null,
    @Json(name = "started_at") val startedAt: String? = null,
    @Json(name = "completed_at") val completedAt: String? = null,
    @Json(name = "heartbeat_at") val heartbeatAt: String? = null,
    @Json(name = "total_symbols") val totalSymbols: Int = 0,
    @Json(name = "completed_symbols") val completedSymbols: Int = 0,
    @Json(name = "failed_symbols") val failedSymbols: Int = 0,
    @Json(name = "total_batches") val totalBatches: Int = 0,
    @Json(name = "completed_batches") val completedBatches: Int = 0,
    @Json(name = "failed_batches") val failedBatches: Int = 0,
    @Json(name = "pending_batches") val pendingBatches: Int = 0,
    @Json(name = "active_symbol_count") val activeSymbolCount: Int = 0,
    @Json(name = "active_device_count") val activeDeviceCount: Int = 0,
    @Json(name = "outbox_pending_count") val outboxPendingCount: Int = 0,
    @Json(name = "outbox_sent_count") val outboxSentCount: Int = 0,
    @Json(name = "outbox_delivered_count") val outboxDeliveredCount: Int = 0,
    @Json(name = "outbox_failed_count") val outboxFailedCount: Int = 0,
    @Json(name = "server_now") val serverNow: String? = null
)

data class SyncCloudSignalsCursorRequestDto(
    @Json(name = "p_device_id") val deviceId: String?,
    @Json(name = "p_after_created_at") val afterCreatedAt: String?,
    @Json(name = "p_after_signal_id") val afterSignalId: String?,
    @Json(name = "p_limit") val limit: Int = 150,
    @Json(name = "p_engine_id") val engineId: String? = null
)

data class AckNotificationOutboxRequestDto(
    @Json(name = "p_device_id") val deviceId: String,
    @Json(name = "p_event_ids") val eventIds: List<String>,
    @Json(name = "p_status") val status: String
)

data class CloudSyncCursor(
    val lastCreatedAt: String,
    val lastSignalId: String
)

data class PendingOutboxAck(
    val eventId: String,
    val status: String,
    val queuedAtMillis: Long = System.currentTimeMillis()
)
