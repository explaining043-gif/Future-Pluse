package com.example.analysis

import android.content.Context
import android.util.Log
import com.example.ai.ensureFirebaseApp
import com.example.model.GeminiPositionAnalysis
import com.example.model.GivebackAction
import com.example.model.MonitoredPositionState
import com.example.model.PositionMarketContext
import com.example.model.ProfitExitAction
import com.example.model.ProgressiveExitAction
import com.example.model.ReversalExitTier
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private const val POS_TAG = "GeminiPositionAnalyst"
private const val POS_PRIMARY_MODEL = "gemini-4-hydrogen"
private const val POS_FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val POS_PRIMARY_TIMEOUT_MS = 20_000L
private const val POS_FALLBACK_TIMEOUT_MS = 30_000L

/**
 * Gemini AI Position Analyst:
 * Evaluates live monitored positions (Manual Open Positions & Bybit-Synced Positions) using
 * structured market metrics, Progressive Exit checkpoints, Profit Giveback Prevention, and
 * Adaptive Trend Intelligence outputs.
 *
 * Strictly advisory only:
 * - Never executes, opens, modifies, or closes positions automatically.
 * - Never overrides monotonic SL rules or structural risk protections.
 * - Returns WAIT_FOR_RELIABLE_DATA whenever market data is stale or incomplete.
 */
class GeminiPositionAnalystClient(context: Context) {

    private val appContext: Context = context.applicationContext ?: context
    private val responseCache = ConcurrentHashMap<String, GeminiPositionAnalysis>()

    private fun ensureFirebaseInitialized(): FirebaseApp = ensureFirebaseApp(appContext)

    private val positionSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "recommendedAction" to Schema.enumeration(
                    values = listOf(
                        "HOLD_REMAINING_POSITION",
                        "PROTECT_PROFIT",
                        "PARTIAL_PROFIT_BOOKING",
                        "MOVE_BREAK_EVEN",
                        "TIGHTEN_TRAILING_STOP",
                        "CLOSE_REMAINING_POSITION",
                        "WAIT_FOR_RELIABLE_DATA"
                    ),
                    description = "Single coherent manual recommendation aligned with quantitative risk rules."
                ),
                "confidencePct" to Schema.integer(
                    description = "Confidence percentage between 0 and 100."
                ),
                "pullbackClassification" to Schema.enumeration(
                    values = listOf(
                        "HEALTHY_EXPANSION",
                        "NORMAL_PULLBACK",
                        "MOMENTUM_WEAKENING",
                        "TREND_EXHAUSTION",
                        "CONFIRMED_REVERSAL"
                    ),
                    description = "Whether price action represents normal pullback, weakening, exhaustion, reversal, or expansion."
                ),
                "summary" to Schema.string(
                    description = "Concise 1-2 sentence reasoning explaining hold/partial/BE/trailing/reversal guidance."
                ),
                "riskWarning" to Schema.string(
                    description = "Optional short warning when giveback, wall resistance, or reversal risk is elevated."
                )
            ),
            optionalProperties = listOf("riskWarning")
        )
    }

    private val systemInstruction by lazy {
        content {
            text(
                "You are the FuturePlus AI Position Risk & Profit Management Analyst. " +
                    "Analyze live open Binance USDT-M / Bybit futures positions with progressive ROI checkpoints, " +
                    "peak-profit giveback metrics, fee-aware break-even, monotonic trailing stops, and MTF trend structure. " +
                    "Distinguish carefully between healthy normal pullbacks, momentum weakening, trend exhaustion, and confirmed reversals. " +
                    "Never recommend auto-executing orders, never suggest widening stop loss, and keep reasoning concise (1-2 sentences)."
            )
        }
    }

    private fun buildModel(modelName: String, level: ThinkingLevel): GenerativeModel {
        val firebaseApp = ensureFirebaseInitialized()
        return Firebase.ai(app = firebaseApp).generativeModel(
            modelName = modelName,
            systemInstruction = systemInstruction,
            generationConfig = generationConfig {
                temperature = 0.2f
                responseMimeType = "application/json"
                responseSchema = positionSchema
                maxOutputTokens = 1024
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )
    }

    private val primaryModel by lazy { buildModel(POS_PRIMARY_MODEL, ThinkingLevel.LOW) }
    private val fallbackModel by lazy { buildModel(POS_FALLBACK_MODEL, ThinkingLevel.MINIMAL) }

    fun buildCacheKey(position: MonitoredPositionState): String {
        val progAction = position.progressiveExitAssessment?.action?.name ?: "NONE"
        val gbAction = position.givebackAssessment?.recommendedAction?.name ?: "NONE"
        return "${position.positionKey}|${position.exitDecision.primaryAction.name}|$progAction|$gbAction|${position.marketCandleTimestampMillis}"
    }

    suspend fun analyzePosition(
        position: MonitoredPositionState,
        marketContext: PositionMarketContext?,
        forceRefresh: Boolean = false,
        nowMillis: Long = System.currentTimeMillis()
    ): GeminiPositionAnalysis {
        val cacheKey = buildCacheKey(position)

        // Safety gate: never fabricate commentary on stale or unreliable market data
        if (marketContext == null || !marketContext.isDataReliable || !position.exitDecision.isReliableData ||
            !position.metrics.netRoePct.isFinite() || !position.metrics.weightedEntryPrice.isFinite()
        ) {
            return buildReliableDataWaitResult(
                reason = marketContext?.dataIssueReason ?: position.staleReason ?: position.exitDecision.staleReason,
                nowMillis = nowMillis,
                cacheKey = cacheKey
            )
        }

        if (!forceRefresh) {
            val cached = responseCache[cacheKey]
            if (cached != null && (nowMillis - cached.generatedAtMillis) < 90_000L) {
                return cached
            }
        }

        val result = try {
            ensureFirebaseInitialized()
            val prompt = buildPrompt(position, marketContext)
            val (rawJson, usedModel) = runWithFallback { model, modelName ->
                val resp = model.generateContent(prompt)
                (resp.text ?: "") to modelName
            }
            if (rawJson.isBlank()) {
                generateFallbackAnalysis(position, marketContext, nowMillis, cacheKey)
            } else {
                parseJsonAnalysis(
                    rawJson = rawJson,
                    position = position,
                    marketContext = marketContext,
                    modelName = usedModel,
                    nowMillis = nowMillis,
                    cacheKey = cacheKey
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(POS_TAG, "Gemini position insight unavailable (${GeminiInstitutionalAiClient.collectCauseChainMessages(e)}); using quantitative synthesis.")
            generateFallbackAnalysis(position, marketContext, nowMillis, cacheKey)
        }

        responseCache[cacheKey] = result
        return result
    }

    private suspend fun <T> runWithFallback(
        block: suspend (model: GenerativeModel, modelName: String) -> T
    ): T {
        try {
            return withTimeout(POS_PRIMARY_TIMEOUT_MS) { block(primaryModel, POS_PRIMARY_MODEL) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(POS_TAG, "Primary model timed out; trying fallback")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!GeminiInstitutionalAiClient.isTransientAiFailure(e)) {
                throw e
            }
        }
        return withTimeout(POS_FALLBACK_TIMEOUT_MS) { block(fallbackModel, POS_FALLBACK_MODEL) }
    }

    internal fun parseJsonAnalysis(
        rawJson: String,
        position: MonitoredPositionState,
        marketContext: PositionMarketContext,
        modelName: String,
        nowMillis: Long,
        cacheKey: String
    ): GeminiPositionAnalysis {
        val obj = JSONObject(rawJson)
        val rawAction = obj.optString("recommendedAction", mapEngineActionLabel(position))
            .trim()
            .uppercase(Locale.US)
        val conf = obj.optInt("confidencePct", position.exitDecision.confidencePct).coerceIn(5, 98)
        val pullback = obj.optString("pullbackClassification", inferPullbackClassification(position))
            .trim()
            .uppercase(Locale.US)
        val summary = obj.optString("summary", position.exitDecision.explanation)
            .ifBlank { position.exitDecision.explanation }
        val riskWarning = obj.optString("riskWarning", "").takeIf { it.isNotBlank() }

        // Enforce deterministic risk invariant: AI must never override a confirmed full reversal / invalidation exit
        val deterministicAction = position.exitDecision.primaryAction
        val safeAction = when {
            deterministicAction == ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE -> "WAIT_FOR_RELIABLE_DATA"
            deterministicAction == ProfitExitAction.EXIT_RECOMMENDED -> "CLOSE_REMAINING_POSITION"
            position.progressiveExitAssessment?.action == ProgressiveExitAction.RECOMMEND_CLOSE_REMAINING_POSITION -> "CLOSE_REMAINING_POSITION"
            else -> rawAction
        }

        return GeminiPositionAnalysis(
            recommendedAction = safeAction,
            confidencePct = conf,
            pullbackClassification = pullback,
            summary = summary,
            riskWarning = riskWarning ?: position.trailingStopAdvice?.slRiskWarning,
            shouldWaitForReliableData = safeAction == "WAIT_FOR_RELIABLE_DATA",
            modelName = modelName,
            generatedAtMillis = nowMillis,
            cacheKey = cacheKey
        )
    }

    internal fun generateFallbackAnalysis(
        position: MonitoredPositionState,
        marketContext: PositionMarketContext?,
        nowMillis: Long,
        cacheKey: String
    ): GeminiPositionAnalysis {
        if (marketContext == null || !marketContext.isDataReliable || !position.exitDecision.isReliableData) {
            return buildReliableDataWaitResult(
                reason = marketContext?.dataIssueReason ?: position.staleReason,
                nowMillis = nowMillis,
                cacheKey = cacheKey
            )
        }

        val actionLabel = mapEngineActionLabel(position)
        val pullbackClass = inferPullbackClassification(position)
        val gb = position.givebackAssessment
        val prog = position.progressiveExitAssessment
        val roiText = String.format(Locale.US, "%+.1f%%", position.metrics.netRoePct)
        val maxRoiText = String.format(Locale.US, "%+.1f%%", position.highestObservedRoiPct)

        val summary = buildString {
            append("${position.symbol} ${position.side.label} is at $roiText ROI (max $maxRoiText). ")
            when {
                prog?.action == ProgressiveExitAction.RECOMMEND_CLOSE_REMAINING_POSITION ->
                    append("Confirmed opposing reversal detected; full close of remaining qty is advised to preserve capital.")
                prog?.action == ProgressiveExitAction.RECOMMEND_PARTIAL_EXIT ->
                    append("${prog.checkpointTierLabel} checkpoint active (${prog.recommendedPartialPct?.toInt() ?: 30}% suggested partial booking on remaining qty).")
                gb != null && gb.recommendedAction == GivebackAction.PARTIAL_BOOKING ->
                    append("Profit giveback reached ${String.format(Locale.US, "%.1f", gb.givebackRoiPct)}% from peak; partial profit lock helps defend gains without forcing full exit.")
                position.extendedTrendMode ->
                    append("Extended Trend Mode (>=300% ROI) is active; trail stop loss behind structure while holding the runner.")
                pullbackClass == "NORMAL_PULLBACK" ->
                    append("Pullback stays orderly inside trend structure; maintain discipline on trailing protection.")
                else ->
                    append(position.exitDecision.explanation)
            }
        }.trim()

        val warning = when {
            gb != null && gb.givebackRiskScore >= 65 ->
                "Giveback risk elevated (${gb.givebackRiskScore}/100, peak ${maxRoiText}). Consider confirming profit protection."
            position.reversalAssessment?.againstPosition == true && position.reversalAssessment.tier.severityRank >= 3 ->
                position.reversalAssessment.summary
            else -> position.trailingStopAdvice?.slRiskWarning
        }

        return GeminiPositionAnalysis(
            recommendedAction = actionLabel,
            confidencePct = position.exitDecision.confidencePct,
            pullbackClassification = pullbackClass,
            summary = summary,
            riskWarning = warning,
            shouldWaitForReliableData = false,
            modelName = "futurespulse-position-synthesis",
            generatedAtMillis = nowMillis,
            cacheKey = cacheKey
        )
    }

    private fun buildReliableDataWaitResult(
        reason: String?,
        nowMillis: Long,
        cacheKey: String
    ): GeminiPositionAnalysis {
        return GeminiPositionAnalysis(
            recommendedAction = "WAIT_FOR_RELIABLE_DATA",
            confidencePct = 0,
            pullbackClassification = "NORMAL_PULLBACK",
            summary = "Market feed is temporarily stale or incomplete (${reason ?: "missing closed candles"}). Wait for fresh data before taking manual position action.",
            riskWarning = reason ?: "Market data unreliable — wait for synchronization.",
            shouldWaitForReliableData = true,
            modelName = "safety-data-guard",
            generatedAtMillis = nowMillis,
            cacheKey = cacheKey
        )
    }

    internal fun buildPrompt(
        position: MonitoredPositionState,
        context: PositionMarketContext
    ): String {
        val m = position.metrics
        val gb = position.givebackAssessment
        val prog = position.progressiveExitAssessment
        val rev = position.reversalAssessment
        return buildString {
            appendLine("Evaluate this open futures position and output strict JSON.")
            appendLine("Position: ${position.symbol} ${position.side.label} ${position.snapshot.leverage.toInt()}x (${position.originKind.label})")
            appendLine(
                "Prices & Qty: Entry=${fmt(m.weightedEntryPrice)}, Current=${fmt(m.referencePrice)}, " +
                    "Qty=${fmt4(m.quantity)}/${fmt4(m.initialQuantity)}, SL=${position.snapshot.exchangeStopLoss?.let { fmt(it) } ?: "None"}, " +
                    "NetBE=${position.breakEvenAdvice?.netBreakEvenPrice?.let { fmt(it) } ?: "N/A"}, " +
                    "SuggestedTrailSL=${position.trailingStopAdvice?.newSuggestedSl?.let { fmt(it) } ?: "N/A"}"
            )
            appendLine(
                "PnL & ROI: CurrentROI=${fmt2(m.netRoePct)}%, MaxROI=${fmt2(position.highestObservedRoiPct)}%, " +
                    "NetUnrealized=${fmt2(m.estimatedNetUnrealizedPnlUsd)} USD, Realized=${fmt2(m.realizedPartialPnlUsd)} USD, " +
                    "CurrentR=${fmt2(m.currentRMultiple)}R, ExtendedTrendMode=${position.extendedTrendMode}"
            )
            if (gb != null) {
                appendLine(
                    "ProfitGiveback: Action=${gb.recommendedAction.name}, GivebackROI=${fmt2(gb.givebackRoiPct)}%, " +
                        "GivebackRatio=${fmt2(gb.givebackRatioPct)}%, AdaptiveTolROI=${fmt2(gb.adaptiveToleranceRoiPct)}%, RiskScore=${gb.givebackRiskScore}/100"
                )
            }
            if (prog != null) {
                appendLine(
                    "ProgressiveExit: Action=${prog.action.name}, Tier=${prog.checkpointTierLabel}, " +
                        "SuggestedPartialPct=${prog.recommendedPartialPct ?: 0.0}%, Label=${prog.pullbackVsReversalLabel}"
                )
            }
            appendLine(
                "EngineDecision: Primary=${position.exitDecision.primaryAction.name} (${position.exitDecision.confidencePct}%), " +
                    "ReversalTier=${rev?.tier?.name ?: "UNKNOWN"} (Score=${rev?.reversalRiskScore ?: 0}/100, Against=${rev?.againstPosition ?: false})"
            )
            appendLine(
                "MarketContext: Regime=${context.marketRegimeLabel}, Lifecycle=${context.trendLifecycleStage?.name ?: "UNKNOWN"}, " +
                    "Volatility=${context.volatilityCondition}, ATR14=${fmt(context.atr14)}, ADX14=${fmt2(context.adx14)}, " +
                    "RSI14=${fmt2(context.rsi14)}, MACD_Hist=${fmt4(context.macdHistogram)}"
            )
            if (context.mtfConditions.isNotEmpty()) {
                appendLine(
                    "MTF: " + context.mtfConditions.joinToString(" | ") {
                        "${it.timeframeCode}:${if (it.isAlignedWithPosition) "ALIGNED" else "OPPOSING"}(${it.trendLabel})"
                    }
                )
            }
            appendLine("Rule: Manual confirmation only. Never propose widening Stop Loss.")
        }
    }

    private fun mapEngineActionLabel(position: MonitoredPositionState): String {
        val prog = position.progressiveExitAssessment?.action
        if (prog == ProgressiveExitAction.RECOMMEND_CLOSE_REMAINING_POSITION) return "CLOSE_REMAINING_POSITION"
        if (prog == ProgressiveExitAction.RECOMMEND_PARTIAL_EXIT) return "PARTIAL_PROFIT_BOOKING"
        if (prog == ProgressiveExitAction.HOLD_REMAINING_POSITION && position.extendedTrendMode) return "HOLD_REMAINING_POSITION"

        return when (position.exitDecision.primaryAction) {
            ProfitExitAction.HOLD, ProfitExitAction.HOLD_WITH_CAUTION -> "HOLD_REMAINING_POSITION"
            ProfitExitAction.PREPARE_PARTIAL_PROFIT, ProfitExitAction.BOOK_PARTIAL_PROFIT -> "PARTIAL_PROFIT_BOOKING"
            ProfitExitAction.PROTECT_PROFIT -> "PROTECT_PROFIT"
            ProfitExitAction.CONSIDER_BREAK_EVEN -> "MOVE_BREAK_EVEN"
            ProfitExitAction.CONSIDER_TRAILING_STOP -> "TIGHTEN_TRAILING_STOP"
            ProfitExitAction.REVERSAL_WARNING -> "PROTECT_PROFIT"
            ProfitExitAction.CONSIDER_EXIT, ProfitExitAction.EXIT_RECOMMENDED -> "CLOSE_REMAINING_POSITION"
            ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE -> "WAIT_FOR_RELIABLE_DATA"
        }
    }

    private fun inferPullbackClassification(position: MonitoredPositionState): String {
        val rev = position.reversalAssessment
        if (rev != null) {
            return when (rev.tier) {
                ReversalExitTier.NORMAL_PULLBACK ->
                    if (position.metrics.netRoePct >= 100.0 && (position.givebackAssessment?.givebackRatioPct ?: 0.0) < 12.0) {
                        "HEALTHY_EXPANSION"
                    } else {
                        "NORMAL_PULLBACK"
                    }
                ReversalExitTier.MOMENTUM_WEAKENING -> "MOMENTUM_WEAKENING"
                ReversalExitTier.EARLY_REVERSAL_WARNING -> "TREND_EXHAUSTION"
                ReversalExitTier.REVERSAL_CONFIRMED,
                ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED -> "CONFIRMED_REVERSAL"
            }
        }
        return if (position.extendedTrendMode) "HEALTHY_EXPANSION" else "NORMAL_PULLBACK"
    }

    private fun fmt(v: Double): String = when {
        v >= 1000.0 -> String.format(Locale.US, "%.2f", v)
        v >= 1.0 -> String.format(Locale.US, "%.4f", v)
        else -> String.format(Locale.US, "%.6f", v)
    }

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
    private fun fmt4(v: Double): String = String.format(Locale.US, "%.4f", v)
}
