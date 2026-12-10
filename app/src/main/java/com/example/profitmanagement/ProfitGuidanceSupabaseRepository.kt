package com.example.profitmanagement

import android.content.Context
import com.example.BuildConfig
import com.example.data.FcmTokenRepository
import com.example.model.ExecutionAuditRecord
import com.example.model.GuidanceHistoryItem
import com.example.model.MonitoredPositionState
import com.example.model.PendingConfirmationRecommendation
import com.example.model.ProfitGuidanceNotification
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

data class ProfitLifecycleRowDto(
    @Json(name = "user_id") val userId: String,
    @Json(name = "lifecycle_id") val lifecycleId: String,
    @Json(name = "position_key") val positionKey: String,
    @Json(name = "exchange_environment") val exchangeEnvironment: String,
    @Json(name = "symbol") val symbol: String,
    @Json(name = "side") val side: String,
    @Json(name = "position_idx") val positionIdx: Int,
    @Json(name = "origin_kind") val originKind: String,
    @Json(name = "matched_signal_id") val matchedSignalId: String?,
    @Json(name = "lifecycle_state") val lifecycleState: String,
    @Json(name = "initial_quantity") val initialQuantity: Double,
    @Json(name = "current_quantity") val currentQuantity: Double,
    @Json(name = "executed_partial_qty") val executedPartialQty: Double,
    @Json(name = "weighted_entry_price") val weightedEntryPrice: Double,
    @Json(name = "last_suggested_sl") val lastSuggestedSl: Double?,
    @Json(name = "exchange_stop_loss") val exchangeStopLoss: Double?,
    @Json(name = "exchange_take_profit") val exchangeTakeProfit: Double?,
    @Json(name = "accumulated_realized_pnl_usd") val accumulatedRealizedPnlUsd: Double,
    @Json(name = "primary_action") val primaryAction: String,
    @Json(name = "exchange_updated_at_ms") val exchangeUpdatedAtMs: Long,
    @Json(name = "last_analysis_at_ms") val lastAnalysisAtMs: Long,
    @Json(name = "opened_at_ms") val openedAtMs: Long,
    @Json(name = "closed_at_ms") val closedAtMs: Long?,
    @Json(name = "tp1_completed") val tp1Completed: Boolean = false,
    @Json(name = "tp1_executed_qty") val tp1ExecutedQty: Double = 0.0,
    @Json(name = "runner_state") val runnerState: String? = null,
    @Json(name = "runner_roi_pct") val runnerRoiPct: Double? = null,
    @Json(name = "adaptive_tp1_decision") val adaptiveTp1Decision: String? = null
)

data class ProfitSnapshotRowDto(
    @Json(name = "user_id") val userId: String,
    @Json(name = "lifecycle_id") val lifecycleId: String,
    @Json(name = "position_key") val positionKey: String,
    @Json(name = "symbol") val symbol: String,
    @Json(name = "side") val side: String,
    @Json(name = "reference_price") val referencePrice: Double,
    @Json(name = "gross_unrealized_pnl_usd") val grossUnrealizedPnlUsd: Double,
    @Json(name = "estimated_net_unrealized_pnl_usd") val estimatedNetUnrealizedPnlUsd: Double,
    @Json(name = "net_roe_pct") val netRoePct: Double,
    @Json(name = "current_r_multiple") val currentRMultiple: Double,
    @Json(name = "net_break_even_price") val netBreakEvenPrice: Double?,
    @Json(name = "new_suggested_sl") val newSuggestedSl: Double?,
    @Json(name = "trend_health_score") val trendHealthScore: Int?,
    @Json(name = "reversal_tier") val reversalTier: String?,
    @Json(name = "primary_action") val primaryAction: String,
    @Json(name = "confidence_pct") val confidencePct: Int,
    @Json(name = "headline") val headline: String,
    @Json(name = "explanation") val explanation: String,
    @Json(name = "captured_at_ms") val capturedAtMs: Long,
    @Json(name = "break_even_tier") val breakEvenTier: String? = null,
    @Json(name = "adaptive_tp1_decision") val adaptiveTp1Decision: String? = null,
    @Json(name = "runner_state") val runnerState: String? = null,
    @Json(name = "runner_roi_pct") val runnerRoiPct: Double? = null
)

data class ProfitTargetRowDto(
    @Json(name = "user_id") val userId: String,
    @Json(name = "lifecycle_id") val lifecycleId: String,
    @Json(name = "tp_index") val tpIndex: Int,
    @Json(name = "target_price") val targetPrice: Double,
    @Json(name = "rationale") val rationale: String,
    @Json(name = "net_risk_reward") val netRiskReward: Double,
    @Json(name = "suggested_book_pct") val suggestedBookPct: Double,
    @Json(name = "suggested_book_qty") val suggestedBookQty: Double,
    @Json(name = "confidence_pct") val confidencePct: Int,
    @Json(name = "status") val status: String
)

data class ProfitHistoryRowDto(
    @Json(name = "user_id") val userId: String,
    @Json(name = "lifecycle_id") val lifecycleId: String,
    @Json(name = "history_id") val historyId: String,
    @Json(name = "lifecycle_state") val lifecycleState: String,
    @Json(name = "previous_action") val previousAction: String?,
    @Json(name = "new_action") val newAction: String,
    @Json(name = "trigger_price") val triggerPrice: Double,
    @Json(name = "reason") val reason: String,
    @Json(name = "occurred_at_ms") val occurredAtMs: Long
)

data class ProfitNotificationRowDto(
    @Json(name = "user_id") val userId: String,
    @Json(name = "lifecycle_id") val lifecycleId: String,
    @Json(name = "dedup_key") val dedupKey: String,
    @Json(name = "symbol") val symbol: String,
    @Json(name = "side") val side: String,
    @Json(name = "alert_type") val alertType: String,
    @Json(name = "title") val title: String,
    @Json(name = "body") val body: String,
    @Json(name = "trigger_price") val triggerPrice: Double,
    @Json(name = "created_at_ms") val createdAtMs: Long,
    @Json(name = "acknowledged") val acknowledged: Boolean
)

data class ProfitConfirmationRowDto(
    @Json(name = "user_id") val userId: String,
    @Json(name = "confirmation_id") val confirmationId: String,
    @Json(name = "lifecycle_id") val lifecycleId: String,
    @Json(name = "position_key") val positionKey: String,
    @Json(name = "symbol") val symbol: String,
    @Json(name = "side") val side: String,
    @Json(name = "position_idx") val positionIdx: Int,
    @Json(name = "action_type") val actionType: String,
    @Json(name = "status") val status: String,
    @Json(name = "title") val title: String,
    @Json(name = "reason") val reason: String,
    @Json(name = "proposed_close_pct") val proposedClosePct: Double?,
    @Json(name = "proposed_order_qty") val proposedOrderQty: Double?,
    @Json(name = "remaining_qty_after_action") val remainingQtyAfterAction: Double?,
    @Json(name = "proposed_stop_loss") val proposedStopLoss: Double?,
    @Json(name = "current_exchange_stop_loss") val currentExchangeStopLoss: Double?,
    @Json(name = "net_break_even_price") val netBreakEvenPrice: Double?,
    @Json(name = "trigger_price_at_creation") val triggerPriceAtCreation: Double,
    @Json(name = "estimated_gross_pnl_usd") val estimatedGrossPnlUsd: Double?,
    @Json(name = "estimated_fees_and_funding_usd") val estimatedFeesAndFundingUsd: Double?,
    @Json(name = "estimated_net_pnl_usd") val estimatedNetPnlUsd: Double?,
    @Json(name = "expected_net_rr") val expectedNetRr: Double?,
    @Json(name = "idempotency_key") val idempotencyKey: String,
    @Json(name = "exchange_order_id") val exchangeOrderId: String?,
    @Json(name = "verified_fill_qty") val verifiedFillQty: Double?,
    @Json(name = "verified_fill_price") val verifiedFillPrice: Double?,
    @Json(name = "resolution_note") val resolutionNote: String?,
    @Json(name = "created_at_ms") val createdAtMs: Long,
    @Json(name = "expires_at_ms") val expiresAtMs: Long,
    @Json(name = "resolved_at_ms") val resolvedAtMs: Long?
)

data class ProfitExecutionRowDto(
    @Json(name = "user_id") val userId: String,
    @Json(name = "audit_id") val auditId: String,
    @Json(name = "confirmation_id") val confirmationId: String,
    @Json(name = "lifecycle_id") val lifecycleId: String,
    @Json(name = "position_key") val positionKey: String,
    @Json(name = "symbol") val symbol: String,
    @Json(name = "side") val side: String,
    @Json(name = "position_idx") val positionIdx: Int,
    @Json(name = "action_type") val actionType: String,
    @Json(name = "idempotency_key") val idempotencyKey: String,
    @Json(name = "requested_qty") val requestedQty: Double?,
    @Json(name = "requested_sl") val requestedSl: Double?,
    @Json(name = "status") val status: String,
    @Json(name = "exchange_order_id") val exchangeOrderId: String?,
    @Json(name = "filled_qty") val filledQty: Double?,
    @Json(name = "avg_fill_price") val avgFillPrice: Double?,
    @Json(name = "realized_pnl_usd") val realizedPnlUsd: Double?,
    @Json(name = "fee_usd") val feeUsd: Double?,
    @Json(name = "failure_reason") val failureReason: String?,
    @Json(name = "created_at_ms") val createdAtMs: Long,
    @Json(name = "verified_at_ms") val verifiedAtMs: Long?
)

interface SupabaseProfitGuidanceApi {
    @GET("rest/v1/profit_guidance_lifecycles")
    suspend fun getLifecycles(
        @Header("apikey") apiKey: String,
        @Header("Authorization") bearerAuth: String,
        @Query("user_id") userIdFilter: String,
        @Query("order") order: String = "exchange_updated_at_ms.desc",
        @Query("limit") limit: Int = 50
    ): List<ProfitLifecycleRowDto>

    @Headers("Prefer: resolution=merge-duplicates,return=minimal")
    @POST("rest/v1/profit_guidance_lifecycles?on_conflict=user_id,lifecycle_id")
    suspend fun upsertLifecycles(
        @Header("apikey") apiKey: String,
        @Header("Authorization") bearerAuth: String,
        @Body rows: List<ProfitLifecycleRowDto>
    )

    @Headers("Prefer: resolution=merge-duplicates,return=minimal")
    @POST("rest/v1/profit_guidance_snapshots?on_conflict=user_id,lifecycle_id")
    suspend fun upsertSnapshots(
        @Header("apikey") apiKey: String,
        @Header("Authorization") bearerAuth: String,
        @Body rows: List<ProfitSnapshotRowDto>
    )

    @Headers("Prefer: resolution=merge-duplicates,return=minimal")
    @POST("rest/v1/profit_guidance_targets?on_conflict=user_id,lifecycle_id,tp_index")
    suspend fun upsertTargets(
        @Header("apikey") apiKey: String,
        @Header("Authorization") bearerAuth: String,
        @Body rows: List<ProfitTargetRowDto>
    )

    @Headers("Prefer: resolution=merge-duplicates,return=minimal")
    @POST("rest/v1/profit_guidance_history?on_conflict=user_id,lifecycle_id,history_id")
    suspend fun upsertHistory(
        @Header("apikey") apiKey: String,
        @Header("Authorization") bearerAuth: String,
        @Body rows: List<ProfitHistoryRowDto>
    )

    @Headers("Prefer: resolution=merge-duplicates,return=minimal")
    @POST("rest/v1/profit_guidance_notifications?on_conflict=user_id,dedup_key")
    suspend fun upsertNotifications(
        @Header("apikey") apiKey: String,
        @Header("Authorization") bearerAuth: String,
        @Body rows: List<ProfitNotificationRowDto>
    )

    @Headers("Prefer: resolution=merge-duplicates,return=minimal")
    @POST("rest/v1/profit_guidance_confirmations?on_conflict=user_id,confirmation_id")
    suspend fun upsertConfirmations(
        @Header("apikey") apiKey: String,
        @Header("Authorization") bearerAuth: String,
        @Body rows: List<ProfitConfirmationRowDto>
    )

    @Headers("Prefer: resolution=merge-duplicates,return=minimal")
    @POST("rest/v1/profit_guidance_executions?on_conflict=user_id,audit_id")
    suspend fun upsertExecutions(
        @Header("apikey") apiKey: String,
        @Header("Authorization") bearerAuth: String,
        @Body rows: List<ProfitExecutionRowDto>
    )
}

/**
 * Best-effort optional Supabase persistence for AI Profit Management.
 * Uses only isolated profit_guidance_* tables and NEVER stores Bybit API secrets.
 */
class ProfitGuidanceSupabaseRepository(
    @Suppress("UNUSED_PARAMETER") context: Context,
    private val injectedApi: SupabaseProfitGuidanceApi? = null,
    private val supabaseUrlOverride: String? = null,
    private val supabaseAnonKeyOverride: String? = null
) {
    private val anonKey: String
        get() = FcmTokenRepository.cleanConfigValue(supabaseAnonKeyOverride ?: BuildConfig.SUPABASE_ANON_KEY)

    private val isConfigured: Boolean
        get() {
            val url = FcmTokenRepository.cleanConfigValue(supabaseUrlOverride ?: BuildConfig.SUPABASE_URL)
            return url.isNotBlank() && anonKey.isNotBlank() && !url.contains("placeholder.supabase.co")
        }

    private val api: SupabaseProfitGuidanceApi by lazy {
        injectedApi ?: run {
            val client = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            val moshi = Moshi.Builder()
                .addLast(KotlinJsonAdapterFactory())
                .build()
            val baseUrl = FcmTokenRepository.normalizeBaseUrl(
                FcmTokenRepository.cleanConfigValue(supabaseUrlOverride ?: BuildConfig.SUPABASE_URL)
                    .ifBlank { "https://placeholder.supabase.co" }
            )
            Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(client)
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build()
                .create(SupabaseProfitGuidanceApi::class.java)
        }
    }

    suspend fun syncToCloud(
        userId: String?,
        userAccessToken: String?,
        positions: List<MonitoredPositionState>,
        notifications: List<ProfitGuidanceNotification>,
        confirmations: List<PendingConfirmationRecommendation> = emptyList(),
        executions: List<ExecutionAuditRecord> = emptyList()
    ): Result<Int> = runCatching {
        if (!isConfigured || userId.isNullOrBlank() || userAccessToken.isNullOrBlank()) {
            return@runCatching 0
        }
        val bearer = "Bearer $userAccessToken"
        if (positions.isEmpty() && notifications.isEmpty() && confirmations.isEmpty() && executions.isEmpty()) {
            return@runCatching 0
        }

        if (positions.isNotEmpty()) {
            val lifecycleRows = positions.map { pos ->
                ProfitLifecycleRowDto(
                    userId = userId,
                    lifecycleId = pos.lifecycleId,
                    positionKey = pos.positionKey,
                    exchangeEnvironment = pos.exchangeEnvironmentCode,
                    symbol = pos.symbol,
                    side = pos.side.name,
                    positionIdx = pos.positionIdx,
                    originKind = pos.originKind.name,
                    matchedSignalId = pos.matchedSignalId,
                    lifecycleState = pos.lifecycleState.name,
                    initialQuantity = pos.initialQuantity,
                    currentQuantity = pos.snapshot.size,
                    executedPartialQty = pos.executedPartialQtyTotal,
                    weightedEntryPrice = pos.snapshot.avgEntryPrice,
                    lastSuggestedSl = pos.lastSuggestedSl,
                    exchangeStopLoss = pos.snapshot.exchangeStopLoss,
                    exchangeTakeProfit = pos.snapshot.exchangeTakeProfit,
                    accumulatedRealizedPnlUsd = pos.accumulatedRealizedPnlUsd,
                    primaryAction = pos.exitDecision.primaryAction.name,
                    exchangeUpdatedAtMs = pos.exchangeUpdatedTimeMillis,
                    lastAnalysisAtMs = pos.lastAnalysisTimestampMillis,
                    openedAtMs = pos.openedAtMillis,
                    closedAtMs = pos.closedAtMillis,
                    tp1Completed = pos.tp1Completed,
                    tp1ExecutedQty = pos.tp1ExecutedQty,
                    runnerState = pos.adaptiveRunnerAssessment?.runnerState?.name,
                    runnerRoiPct = pos.adaptiveRunnerAssessment?.currentRoiPct,
                    adaptiveTp1Decision = pos.adaptiveTp1Assessment?.decision?.name
                )
            }
            api.upsertLifecycles(anonKey, bearer, lifecycleRows)

            val snapshotRows = positions.map { pos ->
                ProfitSnapshotRowDto(
                    userId = userId,
                    lifecycleId = pos.lifecycleId,
                    positionKey = pos.positionKey,
                    symbol = pos.symbol,
                    side = pos.side.name,
                    referencePrice = pos.snapshot.effectiveMarketPrice,
                    grossUnrealizedPnlUsd = pos.metrics.grossUnrealizedPnlUsd,
                    estimatedNetUnrealizedPnlUsd = pos.metrics.estimatedNetUnrealizedPnlUsd,
                    netRoePct = pos.metrics.netRoePct,
                    currentRMultiple = pos.metrics.currentRMultiple,
                    netBreakEvenPrice = pos.breakEvenAdvice?.netBreakEvenPrice,
                    newSuggestedSl = pos.trailingStopAdvice?.newSuggestedSl,
                    trendHealthScore = pos.trendHealth?.trendStrengthScore,
                    reversalTier = pos.reversalAssessment?.tier?.name,
                    primaryAction = pos.exitDecision.primaryAction.name,
                    confidencePct = pos.exitDecision.confidencePct,
                    headline = pos.exitDecision.headline,
                    explanation = pos.exitDecision.explanation,
                    capturedAtMs = pos.lastAnalysisTimestampMillis,
                    breakEvenTier = pos.breakEvenAdvice?.tier?.name,
                    adaptiveTp1Decision = pos.adaptiveTp1Assessment?.decision?.name,
                    runnerState = pos.adaptiveRunnerAssessment?.runnerState?.name,
                    runnerRoiPct = pos.adaptiveRunnerAssessment?.currentRoiPct
                )
            }
            api.upsertSnapshots(anonKey, bearer, snapshotRows)

            val targetRows = positions.flatMap { pos ->
                pos.targets.map { t ->
                    ProfitTargetRowDto(
                        userId = userId,
                        lifecycleId = pos.lifecycleId,
                        tpIndex = t.tpIndex,
                        targetPrice = t.targetPrice,
                        rationale = t.rationale,
                        netRiskReward = t.netRiskReward,
                        suggestedBookPct = t.suggestedBookPct,
                        suggestedBookQty = t.suggestedBookQty,
                        confidencePct = t.confidencePct,
                        status = t.status.name
                    )
                }
            }
            if (targetRows.isNotEmpty()) {
                api.upsertTargets(anonKey, bearer, targetRows)
            }

            val historyRows = positions.flatMap { pos ->
                pos.guidanceHistory.take(25).map { h: GuidanceHistoryItem ->
                    ProfitHistoryRowDto(
                        userId = userId,
                        lifecycleId = pos.lifecycleId,
                        historyId = h.id,
                        lifecycleState = h.lifecycleState.name,
                        previousAction = h.previousAction?.name,
                        newAction = h.newAction.name,
                        triggerPrice = h.triggerPrice,
                        reason = h.reason,
                        occurredAtMs = h.timestampMillis
                    )
                }
            }
            if (historyRows.isNotEmpty()) {
                api.upsertHistory(anonKey, bearer, historyRows)
            }
        }

        if (notifications.isNotEmpty()) {
            val notifRows = notifications.take(50).map { n ->
                ProfitNotificationRowDto(
                    userId = userId,
                    lifecycleId = n.lifecycleId,
                    dedupKey = n.dedupKey,
                    symbol = n.symbol,
                    side = n.side.name,
                    alertType = n.alertType.name,
                    title = n.title,
                    body = n.body,
                    triggerPrice = n.triggerPrice,
                    createdAtMs = n.createdAtMillis,
                    acknowledged = n.acknowledged
                )
            }
            api.upsertNotifications(anonKey, bearer, notifRows)
        }

        if (confirmations.isNotEmpty()) {
            val confRows = confirmations.take(40).map { c ->
                ProfitConfirmationRowDto(
                    userId = userId,
                    confirmationId = c.confirmationId,
                    lifecycleId = c.lifecycleId,
                    positionKey = c.positionKey,
                    symbol = c.symbol,
                    side = c.side.name,
                    positionIdx = c.positionIdx,
                    actionType = c.actionType.name,
                    status = c.status.name,
                    title = c.title,
                    reason = c.reason,
                    proposedClosePct = c.proposedClosePct,
                    proposedOrderQty = c.proposedOrderQty,
                    remainingQtyAfterAction = c.remainingQtyAfterAction,
                    proposedStopLoss = c.proposedStopLoss,
                    currentExchangeStopLoss = c.currentExchangeStopLoss,
                    netBreakEvenPrice = c.netBreakEvenPrice,
                    triggerPriceAtCreation = c.triggerPriceAtCreation,
                    estimatedGrossPnlUsd = c.estimatedGrossPnlUsd,
                    estimatedFeesAndFundingUsd = c.estimatedFeesAndFundingUsd,
                    estimatedNetPnlUsd = c.estimatedNetPnlUsd,
                    expectedNetRr = c.expectedNetRr,
                    idempotencyKey = c.idempotencyKey,
                    exchangeOrderId = c.exchangeOrderId,
                    verifiedFillQty = c.verifiedFillQty,
                    verifiedFillPrice = c.verifiedFillPrice,
                    resolutionNote = c.resolutionNote,
                    createdAtMs = c.createdAtMillis,
                    expiresAtMs = c.expiresAtMillis,
                    resolvedAtMs = c.resolvedAtMillis
                )
            }
            api.upsertConfirmations(anonKey, bearer, confRows)
        }

        if (executions.isNotEmpty()) {
            val execRows = executions.take(40).map { e ->
                ProfitExecutionRowDto(
                    userId = userId,
                    auditId = e.auditId,
                    confirmationId = e.confirmationId,
                    lifecycleId = e.lifecycleId,
                    positionKey = e.positionKey,
                    symbol = e.symbol,
                    side = e.side.name,
                    positionIdx = e.positionIdx,
                    actionType = e.actionType.name,
                    idempotencyKey = e.idempotencyKey,
                    requestedQty = e.requestedQty,
                    requestedSl = e.requestedSl,
                    status = e.status.name,
                    exchangeOrderId = e.exchangeOrderId,
                    filledQty = e.filledQty,
                    avgFillPrice = e.avgFillPrice,
                    realizedPnlUsd = e.realizedPnlUsd,
                    feeUsd = e.feeUsd,
                    failureReason = e.failureReason,
                    createdAtMs = e.createdAtMillis,
                    verifiedAtMs = e.verifiedAtMillis
                )
            }
            api.upsertExecutions(anonKey, bearer, execRows)
        }

        positions.size
    }

    suspend fun fetchRemoteLifecycles(
        userId: String?,
        userAccessToken: String?
    ): List<ProfitLifecycleRowDto> {
        if (!isConfigured || userId.isNullOrBlank() || userAccessToken.isNullOrBlank()) {
            return emptyList()
        }
        return runCatching {
            api.getLifecycles(
                apiKey = anonKey,
                bearerAuth = "Bearer $userAccessToken",
                userIdFilter = "eq.$userId"
            )
        }.getOrDefault(emptyList())
    }
}
