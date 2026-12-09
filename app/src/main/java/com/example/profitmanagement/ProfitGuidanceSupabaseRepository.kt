package com.example.profitmanagement

import android.content.Context
import com.example.BuildConfig
import com.example.data.FcmTokenRepository
import com.example.model.GuidanceHistoryItem
import com.example.model.MonitoredPositionState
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
    @Json(name = "closed_at_ms") val closedAtMs: Long?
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
    @Json(name = "captured_at_ms") val capturedAtMs: Long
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
        notifications: List<ProfitGuidanceNotification>
    ): Result<Int> = runCatching {
        if (!isConfigured || userId.isNullOrBlank() || userAccessToken.isNullOrBlank()) {
            return@runCatching 0
        }
        val bearer = "Bearer $userAccessToken"
        if (positions.isEmpty() && notifications.isEmpty()) return@runCatching 0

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
                    closedAtMs = pos.closedAtMillis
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
                    capturedAtMs = pos.lastAnalysisTimestampMillis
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
