package com.example.analysis

import android.content.Context
import android.util.Log
import com.example.ai.AppCheckDiagnostics
import com.example.ai.ensureFirebaseApp
import com.example.model.ChartAnalysis
import com.example.model.CloudInstitutionalAiSummaryDto
import com.example.model.CloudInstitutionalMtfAssessmentDto
import com.example.model.CloudInstitutionalScenarioDto
import com.example.model.ElliottWaveAiInsight
import com.example.model.FinalSignalOutcome
import com.example.model.HighAccuracyDecision
import com.example.model.HistoricalReliabilityLevel
import com.example.model.SignalBlockCategory
import com.example.model.Timeframe
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.UnknownException
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

private const val TAG = "GeminiInstitutionalAi"
private const val PRIMARY_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

data class LiveGeminiAiBriefing(
    val symbol: String,
    val timeframe: Timeframe,
    val candleTimeMillis: Long,
    val summary: CloudInstitutionalAiSummaryDto,
    val elliottInsight: ElliottWaveAiInsight,
    val modelUsed: String,
    val generatedAtMillis: Long,
    val entryPrice: Double?,
    val entryZoneLow: Double?,
    val entryZoneHigh: Double?,
    val stopLoss: Double?,
    val tp1: Double?,
    val netRrTp1: Double?,
    val invalidationCondition: String?,
    val tp2: Double? = null,
    val tp3: Double? = null,
    val isSignalConfirmed: Boolean = false,
    val completionStatusBadge: String = "AI ANALYSIS COMPLETED",
    val entryStatusLabel: String = "WAITING FOR ENTRY",
    val aiErrorDetail: String? = null
)

sealed interface GeminiAiUiState {
    data object Idle : GeminiAiUiState
    data class Loading(val symbol: String, val timeframe: Timeframe) : GeminiAiUiState
    data class Streaming(val symbol: String, val timeframe: Timeframe, val charsReceived: Int) : GeminiAiUiState
    data class Success(val briefing: LiveGeminiAiBriefing) : GeminiAiUiState
    data class Error(val symbol: String, val timeframe: Timeframe, val message: String) : GeminiAiUiState
}

class GeminiInstitutionalAiClient(context: Context) {

    private val appContext: Context = context.applicationContext ?: context

    private fun ensureFirebaseInitialized(): FirebaseApp {
        return ensureFirebaseApp(appContext)
    }

    private val institutionalResponseSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "finalDecision" to Schema.enumeration(
                    values = listOf("APPROVE", "WAIT", "REJECT"),
                    description = "Institutional execution decision based on closed-candle structure and R:R."
                ),
                "preferredAction" to Schema.enumeration(
                    values = listOf("EXECUTE_CONFIRMED_SETUP", "WAIT_FOR_CONFIRMATION", "SKIP_TRADE"),
                    description = "Recommended operator action."
                ),
                "marketBias" to Schema.string(description = "Concise bias e.g. BULLISH, BEARISH, or CONFLICTED"),
                "trendMaturity" to Schema.string(description = "Trend phase e.g. EARLY, MID, LATE, or EXHAUSTED"),
                "marketRegime" to Schema.string(description = "Regime classification e.g. TRENDING, RANGING, VOLATILE"),
                "mtfAlignment" to Schema.string(description = "Alignment summary across 1D, 4H, 1H, 15m"),
                "mtfDaily" to Schema.string(description = "1D bias and key context in <= 10 words"),
                "mtfFourHour" to Schema.string(description = "4H bias and key context in <= 10 words"),
                "mtfOneHour" to Schema.string(description = "1H bias and key context in <= 10 words"),
                "mtfFifteenMinute" to Schema.string(description = "15m structure and momentum in <= 10 words"),
                "entryTiming" to Schema.string(description = "Entry timing e.g. ENTER_NOW, WAIT_PULLBACK, AVOID_CHASE"),
                "entryQuality" to Schema.string(description = "Entry quality tier e.g. STRONG, MODERATE, POOR"),
                "reversalRisk" to Schema.string(description = "Reversal risk level e.g. LOW, ELEVATED, HIGH"),
                "reversalDirection" to Schema.string(description = "NONE, BULLISH_REVERSAL, or BEARISH_REVERSAL"),
                "trendExhaustionDetected" to Schema.boolean(description = "True if exhaustion signals are active"),
                "bullishScenario" to Schema.string(description = "Objective bullish path with key trigger and target"),
                "bearishScenario" to Schema.string(description = "Objective bearish path with key trigger and target"),
                "primaryDirection" to Schema.enumeration(listOf("LONG", "SHORT", "NEUTRAL")),
                "primaryConfirmation" to Schema.string(description = "Exact confirmation trigger for primary scenario"),
                "primaryInvalidation" to Schema.string(description = "Exact invalidation level/condition for primary scenario"),
                "alternativeDirection" to Schema.enumeration(listOf("LONG", "SHORT", "NEUTRAL")),
                "alternativeConfirmation" to Schema.string(description = "Exact confirmation trigger for alternative scenario"),
                "alternativeInvalidation" to Schema.string(description = "Exact invalidation level/condition for alternative scenario"),
                "counterArgument" to Schema.string(description = "Strongest opposing evidence against the primary setup"),
                "reasoning" to Schema.string(description = "Concise institutional desk synthesis referencing metrics"),
                "elliottNarrative" to Schema.string(description = "Elliott Wave primary count interpretation"),
                "elliottPrimaryVsAlt" to Schema.string(description = "Comparison of primary wave count vs alternative count"),
                "elliottInvalidationNote" to Schema.string(description = "Closed-candle Elliott invalidation price rule"),
                "elliottRiskCaution" to Schema.string(description = "Key wave risk note without claiming win probability"),
                "elliottBiasNote" to Schema.string(description = "Short MTF wave bias tag"),
                "reasonCodes" to Schema.array(
                    items = Schema.string(),
                    description = "2 to 5 uppercase diagnostic codes e.g. MTF_ALIGNED"
                )
            ),
            optionalProperties = listOf("reasonCodes")
        )
    }

    private val analystSystemInstruction by lazy {
        content {
            text(
                "You are the Chief Institutional Crypto Futures Analyst for FuturesPulse. " +
                    "Analyze closed-candle Binance USDT-M perpetual data, Adaptive Trend Intelligence (Strategy A-G), " +
                    "Trend Lifecycle stage, MTF Role Assessment, Smart Entry Timing, reversal risk, and Elliott Wave counts. " +
                    "Never invent prices not grounded in the provided data, never override deterministic SL/invalidation or Hard Safety Gates, " +
                    "and never claim Wave Quality Score or confluence equals win probability. " +
                    "Keep every field concise, concrete, and under 2 sentences."
            )
        }
    }

    private fun buildModel(modelName: String, level: ThinkingLevel): GenerativeModel {
        val firebaseApp = ensureFirebaseInitialized()
        return Firebase.ai(app = firebaseApp).generativeModel(
            modelName = modelName,
            systemInstruction = analystSystemInstruction,
            generationConfig = generationConfig {
                temperature = 0.2f
                responseMimeType = "application/json"
                responseSchema = institutionalResponseSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )
    }

    private val primaryModel by lazy {
        // gemini-4-hydrogen defaults to HIGH and rejects MINIMAL with HTTP 400; LOW minimizes latency safely.
        buildModel(PRIMARY_MODEL, ThinkingLevel.LOW)
    }

    private val fallbackModel by lazy {
        // Ultra-fast fallback model with MINIMAL thinking.
        buildModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL)
    }

    internal companion object {
        internal fun collectCauseChainMessages(t: Throwable): String {
            val parts = mutableListOf<String>()
            var cur: Throwable? = t
            var depth = 0
            while (cur != null && depth < 6) {
                val msg = cur.message?.trim().orEmpty()
                val label = if (msg.isNotBlank()) "${cur::class.java.simpleName}: $msg" else cur::class.java.simpleName
                parts.add(label)
                cur = cur.cause
                depth++
            }
            return parts.joinToString(" <- ")
        }

        internal fun hasCauseOfType(t: Throwable, vararg classes: Class<out Throwable>): Boolean {
            var cur: Throwable? = t
            var depth = 0
            while (cur != null && depth < 6) {
                if (classes.any { cls -> cls.isInstance(cur) }) return true
                cur = cur.cause
                depth++
            }
            return false
        }

        internal fun isTransientAiFailure(e: Exception): Boolean {
            if (e is RequestTimeoutException || e is QuotaExceededException) {
                return true
            }
            val combinedLower = collectCauseChainMessages(e).lowercase(Locale.US)
            if ("app check" in combinedLower ||
                "attestation" in combinedLower ||
                NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(combinedLower)
            ) {
                return false
            }
            if (e is ServerException) {
                return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(combinedLower) ||
                    TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in combinedLower }
            }
            if (e is UnknownException) {
                return hasCauseOfType(e, IOException::class.java) ||
                    "eof" in combinedLower ||
                    "json" in combinedLower ||
                    "stream" in combinedLower ||
                    TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(combinedLower) ||
                    TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in combinedLower }
            }
            if ("eof" in combinedLower || "json" in combinedLower || "stream" in combinedLower) {
                return true
            }
            return false
        }

        internal fun formatUserFacingError(e: Exception): String {
            val rawMessage = e.localizedMessage?.trim().orEmpty()
            val causesAfterSelf = generateSequence(e.cause) { it.cause }.take(5).toList()
            val deepestCauseMsg = causesAfterSelf
                .lastOrNull { !it.localizedMessage.isNullOrBlank() }
                ?.localizedMessage
                ?.trim()
                .orEmpty()
            val combinedLower = collectCauseChainMessages(e).lowercase(Locale.US)

            return when {
                "app check" in combinedLower || "attestation" in combinedLower -> {
                    val status = AppCheckDiagnostics.lastStatus
                    if (status.buildMode == "DEBUG" && !status.intentDebugTokenPresent) {
                        "App Check debug token is not registered on this device (DEBUG build). Using Quantitative fallback until this device's debug token is added in Firebase Console or a signed release build is used."
                    } else {
                        val detail = deepestCauseMsg.ifBlank { rawMessage }.take(180)
                        val diag = AppCheckDiagnostics.formatSummary()
                        if (detail.isNotBlank()) {
                            "Firebase App Check verification failed ($diag): $detail"
                        } else {
                            "Firebase App Check verification failed ($diag). Ensure Firebase AI Logic is active for this app."
                        }
                    }
                }
                hasCauseOfType(e, IOException::class.java) ->
                    "Network error contacting Gemini AI${if (deepestCauseMsg.isNotBlank()) ": $deepestCauseMsg" else ". Check internet connection and retry."}"
                e is UnknownException && deepestCauseMsg.isNotBlank() && !deepestCauseMsg.equals(rawMessage, ignoreCase = true) ->
                    "Gemini AI error: $deepestCauseMsg"
                rawMessage.isNotBlank() -> rawMessage
                else -> "Gemini AI analysis failed."
            }
        }
    }

    private suspend fun <T> runWithFallback(
        block: suspend (model: GenerativeModel, modelName: String) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel, PRIMARY_MODEL) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back to $FALLBACK_MODEL", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(
                TAG,
                "Primary model ($PRIMARY_MODEL) hit transient failure; falling back to $FALLBACK_MODEL: ${collectCauseChainMessages(e)}",
                e
            )
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel, FALLBACK_MODEL) }
    }

    suspend fun analyzeChart(
        analysis: ChartAnalysis,
        onStreamingChars: (Int) -> Unit = {}
    ): LiveGeminiAiBriefing {
        return try {
            ensureFirebaseInitialized()
            val prompt = buildCompactPrompt(analysis)
            val (jsonString, usedModel) = runWithFallback { model, modelName ->
                val buffer = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                        onStreamingChars(buffer.length)
                    }
                }
                buffer.toString() to modelName
            }

            if (jsonString.isBlank()) {
                Log.w(TAG, "Gemini AI returned empty response; falling back to local Adaptive Intelligence synthesis.")
                return generateLocalFallbackBriefing(analysis, IllegalStateException("Empty response from AI"))
            }

            val nowMs = System.currentTimeMillis()
            parseBriefingJson(
                rawJson = jsonString,
                analysis = analysis,
                modelUsed = usedModel,
                nowMs = nowMs
            )
        } catch (e: Exception) {
            Log.w(TAG, "Gemini AI analysis unavailable (${collectCauseChainMessages(e)}); activating local Adaptive Intelligence synthesis.", e)
            generateLocalFallbackBriefing(analysis, e)
        }
    }

    internal fun generateLocalFallbackBriefing(analysis: ChartAnalysis, e: Throwable): LiveGeminiAiBriefing {
        val nowMs = System.currentTimeMillis()
        val ha = analysis.highAccuracy
        val adaptive = ha?.adaptiveReport ?: ha?.explainableReport?.adaptiveReport
        val plan = ha?.netTradePlan
        val stdPlan = analysis.tradePlan
        val isConfirmedSetup = if (ha != null) {
            ha.decision == HighAccuracyDecision.CONFIRMED_LONG || ha.decision == HighAccuracyDecision.CONFIRMED_SHORT
        } else {
            analysis.direction != com.example.model.SignalDirection.NEUTRAL && stdPlan != null
        }

        val outcome = ha?.finalOutcome
        val decision = when {
            outcome == FinalSignalOutcome.DATA_UNAVAILABLE -> "INSUFFICIENT_DATA"
            outcome == FinalSignalOutcome.INVALID_SETUP -> "REJECT"
            isConfirmedSetup -> "APPROVE"
            else -> "WAIT"
        }
        val preferredAction = when {
            isConfirmedSetup -> "EXECUTE_CONFIRMED_SETUP"
            outcome == FinalSignalOutcome.INVALID_SETUP || outcome == FinalSignalOutcome.DATA_UNAVAILABLE -> "SKIP_TRADE"
            else -> "WAIT_FOR_CONFIRMATION"
        }
        val displayStatus = when {
            outcome == FinalSignalOutcome.DATA_UNAVAILABLE -> "DATA UNAVAILABLE"
            outcome == FinalSignalOutcome.INVALID_SETUP -> "SIGNAL INVALIDATED"
            isConfirmedSetup -> "SIGNAL CONFIRMED"
            outcome == FinalSignalOutcome.WAIT -> "WAITING FOR ENTRY"
            else -> "SIGNAL NOT CONFIRMED"
        }
        val entryStatusLabel = when {
            outcome == FinalSignalOutcome.DATA_UNAVAILABLE -> "DATA UNAVAILABLE"
            outcome == FinalSignalOutcome.INVALID_SETUP -> "SIGNAL INVALIDATED"
            isConfirmedSetup -> "SIGNAL CONFIRMED"
            outcome == FinalSignalOutcome.WAIT -> "WAITING FOR ENTRY"
            else -> "SIGNAL NOT CONFIRMED"
        }
        val completionBadge = when (outcome) {
            FinalSignalOutcome.DATA_UNAVAILABLE -> "DATA UNAVAILABLE"
            FinalSignalOutcome.INVALID_SETUP -> "SIGNAL INVALIDATED"
            else -> "QUANTITATIVE COMPLETED"
        }
        val errorDetail = runCatching {
            formatUserFacingError((e as? Exception) ?: Exception(e.message ?: "AI unavailable", e))
        }.getOrDefault(e.localizedMessage ?: "Cloud Gemini AI unavailable.")

        val biasLabel = adaptive?.directionalBias?.label ?: analysis.direction.label
        val timingLabel = ha?.institutionalAnalysis?.smartEntryTiming?.timingState?.name ?: if (isConfirmedSetup) "ENTER_NOW" else "WAIT_PULLBACK"
        val timingQuality = ha?.institutionalAnalysis?.smartEntryTiming?.qualityRatingLabel ?: "MODERATE"
        val revLevel = adaptive?.reversalRiskLevel?.name ?: "LOW"
        val revDir = adaptive?.lifecycleReport?.reversalDirection?.name ?: "NONE"
        val mtfSummaryText = adaptive?.mtfAssessment?.mode?.label ?: (ha?.mtfStatuses?.let { "${it.size} TF evaluated" } ?: "MIXED")

        val isOrion = analysis.engineId.equals("ORION", ignoreCase = true)
        val fallbackModelId = if (isOrion) "orion-quantitative-fallback" else "futurespulse-adaptive-fallback"
        val fallbackEngineNote = if (isOrion) {
            "Quantitative verdict verified via ORION Cloud Engine while ORION Gemini AI is unavailable."
        } else {
            "Quantitative verdict verified via FuturesPulse Adaptive Trend Intelligence Engine while Cloud Gemini AI is unavailable."
        }
        val summary = CloudInstitutionalAiSummaryDto(
            symbol = analysis.symbol,
            aiExecutionStatus = if (isOrion) "ORION_QUANT_FALLBACK" else "LOCAL_FALLBACK_ACTIVE",
            quantitativeStatus = "${ha?.decision?.name ?: analysis.direction.name} (${ha?.confluenceScore ?: analysis.confluenceScore}%)",
            aiDisplayStatus = displayStatus,
            finalDecision = decision,
            geminiDecision = decision,
            marketBias = biasLabel,
            trendMaturity = adaptive?.lifecycleReport?.stage?.name ?: "MID",
            marketRegime = adaptive?.regime?.label ?: analysis.marketRegime,
            mtfAlignment = mtfSummaryText,
            mtfAssessment = CloudInstitutionalMtfAssessmentDto(
                daily = ha?.mtfStatuses?.get(Timeframe.D1)?.let { "${it.trend.label} (ADX ${fmt2(it.adx14)})" } ?: "1D ${analysis.direction.label} context",
                fourHour = ha?.mtfStatuses?.get(Timeframe.H4)?.let { "${it.trend.label} (ADX ${fmt2(it.adx14)})" } ?: "4H structure",
                oneHour = ha?.mtfStatuses?.get(Timeframe.H1)?.let { "${it.trend.label} (ADX ${fmt2(it.adx14)})" } ?: "1H trend",
                fifteenMinute = ha?.mtfStatuses?.get(Timeframe.M15)?.let { "${it.trend.label} (RSI ${fmt2(it.rsi14)})" } ?: "15m execution"
            ),
            entryTiming = timingLabel,
            entryQuality = timingQuality,
            preferredAction = preferredAction,
            reversalRisk = revLevel,
            reversalDirection = revDir,
            trendExhaustionDetected = (adaptive?.lifecycleReport?.exhaustionScore ?: 0) >= 55,
            bullishScenario = "Bullish continuation requires closed-candle structure above EMA support and positive MTF alignment.",
            bearishScenario = "Bearish continuation or rejection occurs on breakdown below structural support with confirming volume.",
            primaryScenario = CloudInstitutionalScenarioDto(
                direction = if (isConfirmedSetup) (plan?.direction?.name ?: analysis.direction.name) else biasLabel,
                confirmation = ha?.waitCondition ?: "Volume and closed-candle alignment across required MTF roles",
                invalidation = plan?.invalidationCondition ?: "Closed candle past structural invalidation"
            ),
            alternativeScenario = CloudInstitutionalScenarioDto(
                direction = if (analysis.direction.name.contains("LONG")) "SHORT" else "LONG",
                confirmation = "Confirmed structural reversal on 1H/15m",
                invalidation = "Immediate reclaim of broken pivot"
            ),
            counterArgument = adaptive?.blockReasons?.firstOrNull()?.message
                ?: ha?.rejectionReasons?.firstOrNull()
                ?: "Counter-trend liquidity sweeps or chop may invalidate marginal setups.",
            reasoning = ha?.adaptiveReport?.summary?.takeIf { it.isNotBlank() }
                ?: ha?.waitCondition?.let { "Setup waiting on confirmation: $it." }
                ?: fallbackEngineNote,
            reasonCodes = mutableListOf(
                if (isOrion) "ORION_QUANT_FALLBACK" else "LOCAL_FALLBACK_ACTIVE",
                if (isOrion) "ORION_ENGINE_VERIFIED" else "ADAPTIVE_ENGINE_VERIFIED"
            ),
            modelUsed = fallbackModelId,
            promptVersion = if (isOrion) "orion-fallback-v1" else "local-fallback-v1.2-historical",
            cacheHit = false,
            analyzedAtMs = nowMs
        )

        val elliottInsight = ElliottWaveAiInsight(
            preferredCountId = analysis.elliottWave?.primaryCount?.id,
            marketContextAlignment = if (isOrion) "ORION MTF wave structure reflects deterministic cloud state." else "Local adaptive wave structure reflects deterministic MTF trend state.",
            alternativeCountRisk = "Alternative count remains secondary until structural invalidation breaks.",
            invalidationRiskNote = "Strict risk adherence enforced via deterministic closed-candle stops.",
            confirmationTrigger = ha?.waitCondition ?: "Closed-candle confirmation on entry timeframe.",
            uncertaintyExplanation = "${if (isOrion) "ORION" else "Cloud"} Gemini AI unavailable ($errorDetail); deterministic engine active.",
            confidenceAdjustmentNote = "Confluence reflects quantitative MTF & structure scoring only.",
            modelUsed = fallbackModelId,
            generatedAtMillis = nowMs,
            fromCache = false,
            isFallback = true
        )

        return LiveGeminiAiBriefing(
            symbol = analysis.symbol,
            timeframe = analysis.timeframe,
            candleTimeMillis = analysis.confirmedClosedCandleTimeMillis,
            summary = summary,
            elliottInsight = elliottInsight,
            modelUsed = fallbackModelId,
            generatedAtMillis = nowMs,
            entryPrice = if (isConfirmedSetup) (plan?.entryPrice ?: stdPlan?.entryPrice) else null,
            entryZoneLow = if (isConfirmedSetup) plan?.entryZoneLow else null,
            entryZoneHigh = if (isConfirmedSetup) plan?.entryZoneHigh else null,
            stopLoss = if (isConfirmedSetup) (plan?.stopLoss ?: stdPlan?.stopLoss) else null,
            tp1 = if (isConfirmedSetup) (plan?.takeProfit1 ?: stdPlan?.takeProfit1) else null,
            netRrTp1 = if (isConfirmedSetup) (plan?.netRiskRewardTp1 ?: stdPlan?.netRiskRewardTp1) else null,
            invalidationCondition = plan?.invalidationCondition ?: "Structure invalidation level",
            tp2 = if (isConfirmedSetup) (plan?.takeProfit2 ?: stdPlan?.takeProfit2) else null,
            tp3 = if (isConfirmedSetup) (plan?.takeProfit3 ?: stdPlan?.takeProfit3) else null,
            isSignalConfirmed = isConfirmedSetup,
            completionStatusBadge = completionBadge,
            entryStatusLabel = entryStatusLabel,
            aiErrorDetail = errorDetail
        )
    }

    internal fun parseBriefingJson(
        rawJson: String,
        analysis: ChartAnalysis,
        modelUsed: String,
        nowMs: Long
    ): LiveGeminiAiBriefing {
        val obj = JSONObject(rawJson)
        val ha = analysis.highAccuracy
        val ew = ha?.elliottWave ?: analysis.elliottWave
        val plan = ha?.netTradePlan
        val stdPlan = analysis.tradePlan

        val adaptive = ha?.adaptiveReport ?: ha?.explainableReport?.adaptiveReport
        val firewallBlocked = if (plan != null && (ha?.decision == HighAccuracyDecision.CONFIRMED_LONG || ha?.decision == HighAccuracyDecision.CONFIRMED_SHORT)) {
            !RiskManagementEngine.validateAiTradeProposal(
                RiskManagementEngine.RiskFirewallValidationRequest(
                    symbol = analysis.symbol,
                    direction = if (ha.decision == HighAccuracyDecision.CONFIRMED_SHORT) "SHORT" else "LONG",
                    currentPrice = analysis.ticker.lastPrice,
                    entryPrice = plan.entryPrice,
                    stopLoss = plan.stopLoss,
                    tp1 = plan.takeProfit1,
                    tp2 = plan.takeProfit2.takeIf { plan.supportedTakeProfitCount >= 2 && it > 0.0 },
                    tp3 = plan.takeProfit3.takeIf { plan.supportedTakeProfitCount >= 3 && it > 0.0 },
                    expectedRiskReward = plan.netRiskRewardTp1,
                    marketDataTimestampMillis = analysis.confirmedClosedCandleTimeMillis,
                    nowMillis = nowMs
                )
            ).passed
        } else {
            false
        }
        val hardSafetyBlocked = adaptive?.blockReasons?.any { it.category == SignalBlockCategory.HARD_SAFETY_GATE } == true ||
            ha?.finalOutcome == FinalSignalOutcome.DATA_UNAVAILABLE ||
            ha?.finalOutcome == FinalSignalOutcome.INVALID_SETUP ||
            firewallBlocked
        val rawFinalDecision = obj.optString("finalDecision", "WAIT").uppercase(Locale.US)
        val rawPreferredAction = obj.optString("preferredAction", "WAIT_FOR_CONFIRMATION").uppercase(Locale.US)
        // AI cannot override deterministic Hard Safety Gates, Risk Firewall, or non-confirmed outcomes
        val finalDecision = when {
            hardSafetyBlocked -> "REJECT"
            (ha?.finalOutcome == FinalSignalOutcome.WAIT || ha?.finalOutcome == FinalSignalOutcome.NO_TRADE) &&
                rawFinalDecision == "APPROVE" -> "WAIT"
            else -> rawFinalDecision
        }
        val preferredAction = when {
            hardSafetyBlocked -> "SKIP_TRADE"
            (ha?.finalOutcome == FinalSignalOutcome.WAIT || ha?.finalOutcome == FinalSignalOutcome.NO_TRADE) &&
                rawPreferredAction == "EXECUTE_CONFIRMED_SETUP" -> "WAIT_FOR_CONFIRMATION"
            else -> rawPreferredAction
        }
        val marketBias = obj.optString("marketBias", analysis.direction.label)
        val trendMaturity = obj.optString("trendMaturity", adaptive?.lifecycleReport?.stage?.name ?: "MID")
        val marketRegime = obj.optString("marketRegime", adaptive?.regime?.label ?: analysis.marketRegime)
        val mtfAlignment = obj.optString("mtfAlignment", adaptive?.mtfAssessment?.mode?.label ?: "MIXED")
        val entryTiming = obj.optString("entryTiming", "WAIT_PULLBACK")
        val entryQuality = obj.optString("entryQuality", "MODERATE")
        val reversalRisk = obj.optString("reversalRisk", adaptive?.reversalRiskLevel?.name ?: "LOW")
        val reversalDirection = obj.optString("reversalDirection", adaptive?.lifecycleReport?.reversalDirection?.name ?: "NONE")
        val trendExhaustion = obj.optBoolean("trendExhaustionDetected", false) ||
            (adaptive?.lifecycleReport?.exhaustionScore ?: 0) >= 55
        val bullishScenario = obj.optString("bullishScenario", "")
        val bearishScenario = obj.optString("bearishScenario", "")
        val primaryDir = obj.optString("primaryDirection", "NEUTRAL")
        val primaryConf = obj.optString("primaryConfirmation", "")
        val primaryInv = obj.optString("primaryInvalidation", "")
        val altDir = obj.optString("alternativeDirection", "NEUTRAL")
        val altConf = obj.optString("alternativeConfirmation", "")
        val altInv = obj.optString("alternativeInvalidation", "")
        val counterArgument = obj.optString("counterArgument", "")
        val reasoning = obj.optString("reasoning", "")

        val reasonCodesArr = obj.optJSONArray("reasonCodes")
        val reasonCodes = if (reasonCodesArr != null) {
            (0 until reasonCodesArr.length()).mapNotNull { idx ->
                reasonCodesArr.optString(idx).takeIf { it.isNotBlank() }
            }.toMutableList()
        } else {
            mutableListOf()
        }
        if (hardSafetyBlocked && "HARD_SAFETY_VETO" !in reasonCodes) {
            reasonCodes.add(0, "HARD_SAFETY_VETO")
        }

        val isConfirmedSetup = if (ha != null) {
            ha.decision == HighAccuracyDecision.CONFIRMED_LONG || ha.decision == HighAccuracyDecision.CONFIRMED_SHORT
        } else {
            analysis.direction != com.example.model.SignalDirection.NEUTRAL && stdPlan != null
        }

        val displayStatus = when {
            ha?.finalOutcome == FinalSignalOutcome.DATA_UNAVAILABLE -> "DATA UNAVAILABLE"
            ha?.finalOutcome == FinalSignalOutcome.INVALID_SETUP -> "SIGNAL INVALIDATED"
            hardSafetyBlocked -> "SIGNAL INVALIDATED"
            finalDecision == "APPROVE" && ha?.decision == HighAccuracyDecision.CONFIRMED_LONG -> "SIGNAL CONFIRMED"
            finalDecision == "APPROVE" && ha?.decision == HighAccuracyDecision.CONFIRMED_SHORT -> "SIGNAL CONFIRMED"
            finalDecision == "APPROVE" && isConfirmedSetup -> "SIGNAL CONFIRMED"
            ha?.finalOutcome == FinalSignalOutcome.WAIT || finalDecision == "WAIT" -> "WAITING FOR ENTRY"
            else -> "SIGNAL NOT CONFIRMED"
        }
        val entryStatusLabel = when {
            ha?.finalOutcome == FinalSignalOutcome.DATA_UNAVAILABLE -> "DATA UNAVAILABLE"
            ha?.finalOutcome == FinalSignalOutcome.INVALID_SETUP || hardSafetyBlocked -> "SIGNAL INVALIDATED"
            isConfirmedSetup && finalDecision == "APPROVE" -> "SIGNAL CONFIRMED"
            ha?.finalOutcome == FinalSignalOutcome.WAIT || finalDecision == "WAIT" -> "WAITING FOR ENTRY"
            else -> "SIGNAL NOT CONFIRMED"
        }
        val completionBadge = when (ha?.finalOutcome) {
            FinalSignalOutcome.DATA_UNAVAILABLE -> "DATA UNAVAILABLE"
            FinalSignalOutcome.INVALID_SETUP -> "SIGNAL INVALIDATED"
            else -> "AI ANALYSIS COMPLETED"
        }

        val quantStatus = if (ha != null) {
            "${ha.decision.name} (${ha.confluenceScore}/${ha.scoreThreshold})"
        } else {
            "${analysis.direction.name} (${analysis.confidencePct}%)"
        }

        val summary = CloudInstitutionalAiSummaryDto(
            symbol = analysis.symbol,
            aiExecutionStatus = "GEMINI_COMPLETED",
            quantitativeStatus = quantStatus,
            aiDisplayStatus = displayStatus,
            finalDecision = finalDecision,
            geminiDecision = finalDecision,
            marketBias = marketBias,
            trendMaturity = trendMaturity,
            marketRegime = marketRegime,
            mtfAlignment = mtfAlignment,
            mtfAssessment = CloudInstitutionalMtfAssessmentDto(
                daily = obj.optString("mtfDaily").takeIf { it.isNotBlank() },
                fourHour = obj.optString("mtfFourHour").takeIf { it.isNotBlank() },
                oneHour = obj.optString("mtfOneHour").takeIf { it.isNotBlank() },
                fifteenMinute = obj.optString("mtfFifteenMinute").takeIf { it.isNotBlank() }
            ),
            entryTiming = entryTiming,
            entryQuality = entryQuality,
            preferredAction = preferredAction,
            reversalRisk = reversalRisk,
            reversalDirection = reversalDirection,
            trendExhaustionDetected = trendExhaustion,
            bullishScenario = bullishScenario,
            bearishScenario = bearishScenario,
            primaryScenario = CloudInstitutionalScenarioDto(
                direction = primaryDir,
                confirmation = primaryConf,
                invalidation = primaryInv
            ),
            alternativeScenario = CloudInstitutionalScenarioDto(
                direction = altDir,
                confirmation = altConf,
                invalidation = altInv
            ),
            counterArgument = counterArgument,
            reasoning = reasoning,
            reasonCodes = reasonCodes,
            modelUsed = modelUsed,
            promptVersion = "firebase-ai-live-v1.2-historical",
            cacheHit = false,
            analyzedAtMs = nowMs
        )

        val elliottInsight = ElliottWaveAiInsight(
            preferredCountId = ew?.primaryCount?.id,
            marketContextAlignment = obj.optString("elliottNarrative").ifBlank { reasoning },
            alternativeCountRisk = obj.optString("elliottPrimaryVsAlt").ifBlank { counterArgument },
            invalidationRiskNote = obj.optString("elliottInvalidationNote").ifBlank { primaryInv },
            confirmationTrigger = primaryConf,
            uncertaintyExplanation = obj.optString("elliottRiskCaution"),
            confidenceAdjustmentNote = obj.optString("elliottBiasNote"),
            modelUsed = modelUsed,
            generatedAtMillis = nowMs,
            fromCache = false,
            isFallback = modelUsed == FALLBACK_MODEL
        )

        val confirmedEntryAvailable = isConfirmedSetup && finalDecision != "REJECT"
        return LiveGeminiAiBriefing(
            symbol = analysis.symbol,
            timeframe = analysis.timeframe,
            candleTimeMillis = analysis.confirmedClosedCandleTimeMillis,
            summary = summary,
            elliottInsight = elliottInsight,
            modelUsed = modelUsed,
            generatedAtMillis = nowMs,
            entryPrice = if (confirmedEntryAvailable) (plan?.entryPrice ?: stdPlan?.entryPrice) else null,
            entryZoneLow = if (confirmedEntryAvailable) plan?.entryZoneLow else null,
            entryZoneHigh = if (confirmedEntryAvailable) plan?.entryZoneHigh else null,
            stopLoss = if (confirmedEntryAvailable) (plan?.stopLoss ?: stdPlan?.stopLoss) else null,
            tp1 = if (confirmedEntryAvailable) (plan?.takeProfit1 ?: stdPlan?.takeProfit1) else null,
            netRrTp1 = if (confirmedEntryAvailable) (plan?.netRiskRewardTp1 ?: stdPlan?.netRiskRewardTp1) else null,
            invalidationCondition = plan?.invalidationCondition ?: primaryInv.takeIf { it.isNotBlank() },
            tp2 = if (confirmedEntryAvailable) (plan?.takeProfit2 ?: stdPlan?.takeProfit2) else null,
            tp3 = if (confirmedEntryAvailable) (plan?.takeProfit3 ?: stdPlan?.takeProfit3) else null,
            isSignalConfirmed = confirmedEntryAvailable,
            completionStatusBadge = completionBadge,
            entryStatusLabel = entryStatusLabel,
            aiErrorDetail = null
        )
    }

    internal fun buildCompactPrompt(analysis: ChartAnalysis): String {
        val ha = analysis.highAccuracy
        val inst = ha?.institutionalAnalysis
        val ew = ha?.elliottWave ?: analysis.elliottWave
        val plan = ha?.netTradePlan
        val stdPlan = analysis.tradePlan
        val hist = analysis.historicalIntelligence ?: ha?.historicalIntelligence
        val histImpact = ha?.historicalEvidenceImpact ?: ha?.adaptiveReport?.historicalEvidenceImpact

        return buildString {
            appendLine("Analyze this Binance USD-M Perpetual live setup and return strict JSON.")
            appendLine("[SECTION 1: LIVE QUANTITATIVE FACTS]")
            appendLine("Symbol: ${analysis.symbol} | EntryTF: ${analysis.timeframe.code} | Last: ${fmt(analysis.ticker.lastPrice)} | Mark: ${fmt(analysis.ticker.markPrice ?: analysis.ticker.lastPrice)}")
            appendLine("24h Change: ${fmt2(analysis.ticker.priceChangePercent24h)}% | Funding: ${analysis.ticker.fundingRate?.let { fmt4(it * 100) + "%" } ?: "N/A"} | Regime: ${analysis.marketRegime}")
            appendLine("Closed-Bar TA: RSI14=${fmt2(analysis.latestRsi)}, MACD_Hist=${fmt4(analysis.latestMacdHist)}, ATR14=${fmt(analysis.latestAtr)}, VolRatio=${fmt2(ha?.volumeRatio ?: analysis.volumeRatio)}x, BBWidth=${fmt2(ha?.bbWidthPct ?: analysis.bbWidthPct)}%")
            if (analysis.supportLevels.isNotEmpty() || analysis.resistanceLevels.isNotEmpty()) {
                appendLine("S/R: Supports=${analysis.supportLevels.take(3).joinToString(",") { fmt(it) }} | Resistances=${analysis.resistanceLevels.take(3).joinToString(",") { fmt(it) }}")
            }

            if (ha != null) {
                appendLine("HighAccuracy Verdict: ${ha.decision.name} | State=${ha.signalState.name} | Score=${ha.confluenceScore}/${ha.scoreThreshold} (${ha.signalQuality.label}) | ADX14=${fmt2(ha.adx14)}")
                val failedGates = ha.gates.filter { !it.passed }.joinToString("; ") { "G${it.gateNumber}:${it.name}(${it.reason})" }
                if (failedGates.isNotBlank()) {
                    appendLine("Blocked Gates: $failedGates")
                }
                if (ha.mtfStatuses.isNotEmpty()) {
                    val mtfLine = ha.mtfStatuses.entries.joinToString(" | ") { (tf, st) ->
                        "${tf.code}:${st.trend.name}(RSI=${fmt2(st.rsi14)},ADX=${fmt2(st.adx14)},MS=${st.marketStructure.name})"
                    }
                    appendLine("MTF Snapshot: $mtfLine")
                }
            } else {
                appendLine("Standard Verdict: ${analysis.direction.name} | Confidence=${analysis.confidencePct}% | Confluence=${analysis.confluenceScore}")
            }

            (ha?.adaptiveReport ?: ha?.explainableReport?.adaptiveReport)?.let { ad ->
                appendLine(
                    "AdaptiveIntelligence: Strategy=${ad.selectedStrategy.name} (${ad.selectedStrategy.label}) | " +
                        "Outcome=${ad.finalOutcome.name} | Regime=${ad.regime.name} (conf=${ad.regimeConfidence}, dir=${ad.directionalBias.name}, vol=${ad.volatilityCondition.name}) | " +
                        "Lifecycle=${ad.lifecycleReport.stage.name} | RevState=${ad.lifecycleReport.reversalState.name} (exhaustion=${ad.lifecycleReport.exhaustionScore}/100, ext=${fmt2(ad.lifecycleReport.extensionAtr)}ATR)"
                )
                appendLine(
                    "AdaptiveMTF: Mode=${ad.mtfAssessment.mode.name} | AlignScore=${ad.mtfAssessment.alignmentScore} | Allows=${ad.mtfAssessment.allowsCandidate} | Summary=${ad.mtfAssessment.explanation}"
                )
                if (ad.lateEntryDetected && !ad.lateEntryWarning.isNullOrBlank()) {
                    appendLine("LateEntryWarning: ${ad.lateEntryWarning}")
                }
                if (ad.blockReasons.isNotEmpty()) {
                    val blkStr = ad.blockReasons.joinToString("; ") { "${it.category.name}:${it.code}(${it.message})" }
                    appendLine("AdaptiveBlocks: $blkStr")
                }
            }

            inst?.smartEntryTiming?.let { timing ->
                val zoneText = if (timing.suggestedEntryZoneLower != null && timing.suggestedEntryZoneUpper != null) {
                    "[${fmt(timing.suggestedEntryZoneLower)}-${fmt(timing.suggestedEntryZoneUpper)}]"
                } else {
                    "N/A"
                }
                val distEma = timing.distanceFromEma21Atr?.let { "${fmt2(it)}ATR" } ?: "N/A"
                appendLine("SmartEntry: ${timing.timingState.name} | Quality=${timing.entryQualityScore}/100 (${timing.qualityRatingLabel}) | DistEMA21=$distEma | Extended=${timing.isOverextended} | Zone=$zoneText")
            }
            inst?.trendReversal?.let { rev ->
                appendLine("ReversalDetector: State=${rev.lifecycleState.name} | RiskScore=${rev.reversalRiskScore}/100 | Dir=${rev.reversalDirection.name} | Reason=${rev.summary}")
            }

            if (plan != null) {
                appendLine("TradePlan: Dir=${plan.direction.name}, Entry=${fmt(plan.entryPrice)}, SL=${fmt(plan.stopLoss)}, TP1=${fmt(plan.takeProfit1)}, TP2=${fmt(plan.takeProfit2)}, TP3=${fmt(plan.takeProfit3)}, NetRR_TP1=${fmt2(plan.netRiskRewardTp1)}R")
            } else if (stdPlan != null) {
                appendLine("TradePlan: Dir=${stdPlan.direction.name}, Entry=${fmt(stdPlan.entryPrice)}, SL=${fmt(stdPlan.stopLoss)}, TP1=${fmt(stdPlan.takeProfit1)}, TP2=${fmt(stdPlan.takeProfit2)}, NetRR=${fmt2(stdPlan.riskRewardRatio)}R")
            }

            ew?.primaryCount?.let { pc ->
                appendLine("ElliottWave Primary: ${pc.patternType.name} | Dir=${pc.direction.name} | Wave=${pc.currentWaveLabel} | Validity=${pc.validityState.name} | WaveScore=${pc.waveScore}/100 | Inval=${fmt(pc.invalidationLevel)}")
                val alt = ew.alternativeCounts.firstOrNull()
                if (alt != null) {
                    appendLine("ElliottWave Alt1: ${alt.patternType.name} | Dir=${alt.direction.name} | Wave=${alt.currentWaveLabel} | Score=${alt.waveScore}/100")
                }
                appendLine("Elliott MTF Alignment: ${ew.mtfAlignment.overallWaveBias.name} (${ew.mtfAlignment.alignmentScore}/100) | Conflicts=${ew.mtfAlignment.conflicts.take(2).joinToString("; ")}")
            }

            appendLine("[SECTION 2: VERIFIED HISTORICAL EVIDENCE (NOT LIVE PRICE)]")
            if (hist == null || hist.evidenceReliability == HistoricalReliabilityLevel.INSUFFICIENT_DATA) {
                val usable = hist?.totalHistoricalCandles ?: 0
                val gaps = hist?.gapsDetectedCount ?: 0
                appendLine("HistoricalEvidence: INSUFFICIENT_DATA (usableCandles=$usable, gaps=$gaps) — Do NOT claim historical win rate or statistical edge.")
            } else {
                val sim = hist.patternSimilarity
                val out = hist.outcomeValidation
                appendLine(
                    "HistoricalDataset: Reliability=${hist.evidenceReliability.name} | Provenance=${hist.dataProvenance} | " +
                        "Candles=${hist.totalHistoricalCandles} (${hist.coverageDays}d) | Gaps=${hist.gapsDetectedCount} | CorruptFiltered=${hist.corruptCandlesFiltered}"
                )
                if (!sim.insufficientData && sim.sampleSize > 0) {
                    appendLine(
                        "PatternSimilarity: Matches=${sim.sampleSize} (95% CI ±${fmt2(sim.confidenceIntervalMarginPct)}%) | " +
                            "BullCont=${fmt2(sim.bullishContinuationProbabilityPct)}% | BearCont=${fmt2(sim.bearishContinuationProbabilityPct)}% | Rev=${fmt2(sim.reversalProbabilityPct)}%"
                    )
                }
                if (out != null && !out.insufficientData && out.totalTradesAnalyzed > 0) {
                    appendLine(
                        "WalkForwardOutcomes: Trades=${out.totalTradesAnalyzed} | NetWR=${fmt2(out.winRatePct)}% | Exp=${fmt2(out.expectancyR)}R | PF=${fmt2(out.profitFactor)} | MaxDD=${fmt2(out.maxDrawdownPct)}%"
                    )
                }
                if (histImpact != null && histImpact.available) {
                    appendLine("BoundedModifier: Adj=${fmt2(histImpact.scoreAdjustment)}pts | Caution=${histImpact.riskCautionFlag} | ${histImpact.explanation}")
                }
            }
            appendLine("[SECTION 3: PROBABILISTIC FORECAST MANDATE — Ground scenarios/invalidation in Section 1 & Section 2 only.]")
        }
    }

    private fun fmt(v: Double): String = when {
        v >= 1000.0 -> String.format(Locale.US, "%.2f", v)
        v >= 1.0 -> String.format(Locale.US, "%.4f", v)
        else -> String.format(Locale.US, "%.6f", v)
    }

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
    private fun fmt4(v: Double): String = String.format(Locale.US, "%.4f", v)
}
