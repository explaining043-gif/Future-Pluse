package com.example.orion

import com.example.BuildConfig
import com.example.data.FcmTokenRepository
import com.example.data.SupabaseAuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Authenticated repository for the isolated `orion-engine` Supabase Edge Function.
 * Never touches ATLAS endpoints, never places orders, and never fabricates results.
 */
class OrionCloudRepository(
    private val authRepository: SupabaseAuthRepository
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .callTimeout(22, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun functionUrl(): String? {
        val base = FcmTokenRepository.cleanConfigValue(BuildConfig.SUPABASE_URL).trimEnd('/')
        if (base.isBlank() || !base.startsWith("http")) return null
        return "$base/functions/v1/orion-engine"
    }

    private fun anonKey(): String = FcmTokenRepository.cleanConfigValue(BuildConfig.SUPABASE_ANON_KEY)

    private fun formatError(code: Int, serverErr: String, fallback: String): String {
        if (serverErr.isNotBlank()) return serverErr
        if (code == 404) {
            return "Cloud function 'orion-engine' is not deployed yet (HTTP 404). Push the latest commit so GitHub Actions deploys the migration and orion-engine function."
        }
        return "HTTP $code $fallback"
    }

    private suspend fun authorizedBuilder(url: String): Result<Request.Builder> {
        val token = authRepository.getValidAccessToken()
            ?: return Result.failure(IllegalStateException("Sign in to your FuturePlus account to view ORION Cloud Shadow Mode."))
        val apiKey = anonKey()
        if (apiKey.isBlank()) {
            return Result.failure(IllegalStateException("Supabase configuration missing."))
        }
        return Result.success(
            Request.Builder()
                .url(url)
                .addHeader("apikey", apiKey)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Content-Type", "application/json")
        )
    }

    suspend fun fetchDashboard(): Result<OrionDashboardState> = withContext(Dispatchers.IO) {
        val url = functionUrl() ?: return@withContext Result.failure(IllegalStateException("Supabase URL not configured."))
        val builder = authorizedBuilder(url).getOrElse { return@withContext Result.failure(it) }
        runCatching {
            client.newCall(builder.get().build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = runCatching { JSONObject(raw).optString("error") }.getOrNull().orEmpty()
                    throw IllegalStateException(formatError(resp.code, err, "loading ORION dashboard"))
                }
                parseDashboard(JSONObject(raw))
            }
        }
    }

    suspend fun analyzeSymbol(exchange: OrionExchangeId, symbol: String): Result<OrionDecisionUi> =
        withContext(Dispatchers.IO) {
            val url = functionUrl() ?: return@withContext Result.failure(IllegalStateException("Supabase URL not configured."))
            val builder = authorizedBuilder(url).getOrElse { return@withContext Result.failure(it) }
            val payload = JSONObject()
                .put("action", "analyze")
                .put("exchange", exchange.name)
                .put("symbol", symbol.trim().uppercase())
                .toString()
            runCatching {
                client.newCall(builder.post(payload.toRequestBody(jsonMedia)).build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val err = runCatching { JSONObject(raw).optString("error") }.getOrNull().orEmpty()
                        throw IllegalStateException(formatError(resp.code, err, "running ORION analysis"))
                    }
                    parseDecision(JSONObject(raw).getJSONObject("decision"))
                }
            }
        }

    suspend fun runBacktest(exchange: OrionExchangeId, symbol: String): Result<OrionBacktestRunUi> =
        withContext(Dispatchers.IO) {
            val url = functionUrl() ?: return@withContext Result.failure(IllegalStateException("Supabase URL not configured."))
            val builder = authorizedBuilder(url).getOrElse { return@withContext Result.failure(it) }
            val payload = JSONObject()
                .put("action", "run_backtest")
                .put("exchange", exchange.name)
                .put("symbol", symbol.trim().uppercase())
                .toString()
            runCatching {
                client.newCall(builder.post(payload.toRequestBody(jsonMedia)).build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val err = runCatching { JSONObject(raw).optString("error") }.getOrNull().orEmpty()
                        throw IllegalStateException(formatError(resp.code, err, "running ORION backtest"))
                    }
                    val m = JSONObject(raw).getJSONObject("metrics")
                    OrionBacktestRunUi(
                        exchange = m.optString("exchange", exchange.name),
                        symbol = m.optString("symbol", symbol),
                        totalTrades = m.optInt("totalTrades", 0),
                        winRatePct = m.optDouble("winRatePct", 0.0),
                        netProfitPctAfterCosts = m.optDouble("netProfitPctAfterCosts", 0.0),
                        profitFactor = m.optDouble("profitFactor", 0.0),
                        maxDrawdownPct = m.optDouble("maxDrawdownPct", 0.0),
                        avgNetRr = m.optDouble("avgNetRr", 0.0),
                        expectancyR = m.optDouble("expectancyR", 0.0),
                        lateEntryCount = m.optInt("lateEntryCount", 0),
                        feePctRoundTrip = m.optDouble("feeRoundTripPct", 0.10),
                        slippagePctRoundTrip = m.optDouble("slippageRoundTripPct", 0.06),
                        fundingPct = m.optDouble("fundingCostAssumptionPct", 0.01)
                    )
                }
            }
        }

    suspend fun toggleShadowMode(enabled: Boolean): Result<OrionEnginePreferences> = withContext(Dispatchers.IO) {
        val url = functionUrl() ?: return@withContext Result.failure(IllegalStateException("Supabase URL not configured."))
        val builder = authorizedBuilder(url).getOrElse { return@withContext Result.failure(it) }
        val payload = JSONObject()
            .put("action", "update_preferences")
            .put("orion_shadow_mode_enabled", enabled)
            .toString()
        runCatching {
            client.newCall(builder.post(payload.toRequestBody(jsonMedia)).build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = runCatching { JSONObject(raw).optString("error") }.getOrNull().orEmpty()
                    throw IllegalStateException(formatError(resp.code, err, "updating ORION preferences"))
                }
                parsePreferences(JSONObject(raw).getJSONObject("preferences"))
            }
        }
    }

    suspend fun switchActiveEngine(
        targetEngine: String,
        explicitUserApproval: Boolean
    ): Result<OrionEnginePreferences> = withContext(Dispatchers.IO) {
        val normalized = targetEngine.trim().uppercase()
        if (normalized != "ATLAS" && normalized != "ORION") {
            return@withContext Result.failure(IllegalArgumentException("Engine must be ATLAS or ORION"))
        }
        val url = functionUrl() ?: return@withContext Result.failure(IllegalStateException("Supabase URL not configured."))
        val builder = authorizedBuilder(url).getOrElse { return@withContext Result.failure(it) }
        val payload = JSONObject()
            .put("action", "update_preferences")
            .put("active_engine", normalized)
            .put("explicit_user_approval", explicitUserApproval)
            .toString()
        runCatching {
            client.newCall(builder.post(payload.toRequestBody(jsonMedia)).build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = runCatching { JSONObject(raw).optString("error") }.getOrNull().orEmpty()
                    throw IllegalStateException(formatError(resp.code, err, "switching active engine"))
                }
                parsePreferences(JSONObject(raw).getJSONObject("preferences"))
            }
        }
    }

    private fun parsePreferences(obj: JSONObject?): OrionEnginePreferences {
        if (obj == null) return OrionEnginePreferences()
        return OrionEnginePreferences(
            activeEngine = obj.optString("active_engine", "ATLAS"),
            orionShadowModeEnabled = obj.optBoolean("orion_shadow_mode_enabled", true),
            orionProductionApproved = obj.optBoolean("orion_production_approved", false),
            liveAutoTradingEnabled = obj.optBoolean("live_auto_trading_enabled", false),
            configVersion = obj.optString("engine_config_version", "orion-cfg-1.0.0"),
            selectionRevision = obj.optLong("selection_revision", 1L)
        )
    }

    private fun parseDashboard(root: JSONObject): OrionDashboardState {
        val prefs = parsePreferences(root.optJSONObject("preferences"))
        val decisionsArr = root.optJSONArray("decisions") ?: JSONArray()
        val decisions = buildList {
            for (i in 0 until decisionsArr.length()) {
                val obj = decisionsArr.optJSONObject(i) ?: continue
                val d = parseDecision(obj)
                if (OrionCloudFirstAuthority.isStrictOrionDecision(d.engineId)) add(d)
            }
        }
        val shadowArr = root.optJSONArray("shadow_evaluations") ?: JSONArray()
        val shadows = buildList {
            for (i in 0 until shadowArr.length()) {
                val obj = shadowArr.optJSONObject(i) ?: continue
                add(
                    OrionShadowEvalUi(
                        signalId = obj.optString("signal_id"),
                        exchange = obj.optString("exchange", "BINANCE"),
                        symbol = obj.optString("symbol"),
                        direction = obj.optString("direction", "LONG"),
                        hypotheticalEntry = obj.optDouble("hypothetical_entry", 0.0),
                        hypotheticalSl = obj.optDouble("hypothetical_sl", 0.0),
                        hypotheticalTp1 = obj.optDouble("hypothetical_tp1", 0.0),
                        outcomeStatus = obj.optString("outcome_status", "OPEN"),
                        mfePct = obj.optDouble("max_favorable_excursion_pct", 0.0),
                        maePct = obj.optDouble("max_adverse_excursion_pct", 0.0),
                        netPnlPctAfterCosts = if (obj.isNull("net_pnl_pct_after_costs")) null else obj.optDouble("net_pnl_pct_after_costs"),
                        wasLateEntry = obj.optBoolean("was_late_entry", false),
                        wasFalseConfirmation = obj.optBoolean("was_false_confirmation", false)
                    )
                )
            }
        }
        val btArr = root.optJSONArray("backtest_runs") ?: JSONArray()
        val backtests = buildList {
            for (i in 0 until btArr.length()) {
                val obj = btArr.optJSONObject(i) ?: continue
                add(
                    OrionBacktestRunUi(
                        exchange = obj.optString("exchange", "BINANCE"),
                        symbol = obj.optString("symbol"),
                        totalTrades = obj.optInt("total_trades", 0),
                        winRatePct = obj.optDouble("win_rate_pct", 0.0),
                        netProfitPctAfterCosts = obj.optDouble("net_profit_pct_after_costs", 0.0),
                        profitFactor = obj.optDouble("profit_factor", 0.0),
                        maxDrawdownPct = obj.optDouble("max_drawdown_pct", 0.0),
                        avgNetRr = obj.optDouble("avg_net_rr", 0.0),
                        expectancyR = obj.optDouble("expectancy_r", 0.0),
                        lateEntryCount = obj.optInt("late_entry_count", 0),
                        feePctRoundTrip = obj.optDouble("fee_pct_round_trip", 0.10),
                        slippagePctRoundTrip = obj.optDouble("slippage_pct_round_trip", 0.06),
                        fundingPct = obj.optDouble("funding_cost_assumption_pct", 0.01)
                    )
                )
            }
        }
        return OrionDashboardState(
            preferences = prefs,
            decisions = decisions,
            shadowEvaluations = shadows,
            backtestRuns = backtests
        )
    }

    private fun parseDecision(obj: JSONObject): OrionDecisionUi {
        val evObj = obj.optJSONObject("evidence_breakdown")
        val headlineArr = evObj?.optJSONArray("headlineSummary") ?: JSONArray()
        val headlines = buildList {
            for (i in 0 until headlineArr.length()) {
                val s = headlineArr.optString(i)
                if (s.isNotBlank()) add(s)
            }
        }
        val itemsArr = evObj?.optJSONArray("items") ?: JSONArray()
        val evItems = buildList {
            for (i in 0 until itemsArr.length()) {
                val x = itemsArr.optJSONObject(i) ?: continue
                add(
                    OrionEvidenceEntry(
                        category = x.optString("category"),
                        label = x.optString("label"),
                        direction = x.optString("direction", "NEUTRAL"),
                        rawStrength = x.optInt("rawStrength", 0),
                        weightPct = x.optInt("weightPct", 0),
                        weightedScore = x.optDouble("weightedScore", 0.0),
                        correlatedDamped = x.optBoolean("correlatedDamped", false),
                        detail = x.optString("detail")
                    )
                )
            }
        }
        val mtfObj = obj.optJSONObject("mtf_matrix")
        val mtfRows = listOf("1D", "4H", "1H", "15m").mapNotNull { tf ->
            val m = mtfObj?.optJSONObject(tf) ?: return@mapNotNull null
            OrionMtfRow(
                timeframe = tf,
                role = m.optString("role"),
                bias = m.optString("bias", "NEUTRAL"),
                structure = m.optString("structure"),
                summary = m.optString("summary"),
                closed = m.optBoolean("closed", false),
                stale = m.optBoolean("stale", false)
            )
        }
        val annArr = obj.optJSONArray("annotations_json") ?: JSONArray()
        val anns = buildList {
            for (i in 0 until annArr.length()) {
                val a = annArr.optJSONObject(i) ?: continue
                add(
                    OrionAnnotationItem(
                        id = a.optString("id"),
                        type = a.optString("type"),
                        timeframe = a.optString("timeframe"),
                        label = a.optString("label"),
                        priceLow = a.optDouble("priceLow", 0.0),
                        priceHigh = a.optDouble("priceHigh", 0.0),
                        relevanceScore = a.optInt("relevanceScore", 0),
                        direction = a.optString("direction", "NEUTRAL")
                    )
                )
            }
        }
        val tpArr = obj.optJSONArray("take_profit_levels") ?: JSONArray()
        val tps = buildList {
            for (i in 0 until tpArr.length()) {
                val v = tpArr.optDouble(i)
                if (v.isFinite() && v > 0) add(v)
            }
        }

        return OrionDecisionUi(
            signalId = obj.optString("signal_id"),
            exchange = obj.optString("exchange", "BINANCE"),
            symbol = obj.optString("symbol"),
            engineId = obj.optString("engine_id", "ORION"),
            engineVersion = obj.optString("engine_version", "orion-1.0.0"),
            configurationVersion = obj.optString("configuration_version", "orion-cfg-1.0.0"),
            timeframe = obj.optString("timeframe", "15m"),
            candleTimestamp = obj.optLong("candle_timestamp", 0L),
            candleClosed = obj.optBoolean("candle_closed", false),
            direction = obj.optString("direction", "NEUTRAL"),
            status = OrionStatus.fromRaw(obj.optString("status")),
            confidenceLevel = OrionConfidenceLevel.fromRaw(obj.optString("confidence_level")),
            confidenceScore = obj.optDouble("confidence_score", 0.0).toInt(),
            adaptiveThreshold = obj.optDouble("adaptive_threshold", 70.0).toInt(),
            marketRegime = obj.optString("market_regime", "SIDEWAYS"),
            trendLifecycle = obj.optString("trend_lifecycle", "DEVELOPING_TREND"),
            selectedStrategy = obj.optString("selected_strategy", "DEFENSIVE_STAND_DOWN"),
            entryTimingState = obj.optString("entry_timing_state", "UNCONFIRMED"),
            reversalRiskLevel = obj.optString("reversal_risk_level", "MODERATE"),
            headlineEvidence = headlines,
            evidenceItems = evItems,
            mtfRows = mtfRows,
            annotations = anns,
            entryPrice = if (obj.isNull("entry_price")) null else obj.optDouble("entry_price"),
            stopLoss = if (obj.isNull("stop_loss")) null else obj.optDouble("stop_loss"),
            takeProfitLevels = tps,
            netRiskReward = if (obj.isNull("net_risk_reward")) null else obj.optDouble("net_risk_reward"),
            estimatedCostPct = if (obj.isNull("estimated_fee_slippage_pct")) null else obj.optDouble("estimated_fee_slippage_pct"),
            invalidationReason = obj.optString("invalidation_reason").takeIf { it.isNotBlank() && it != "null" },
            statusTransitionReason = obj.optString("status_transition_reason"),
            aiVisionStatus = obj.optString("ai_vision_status", "NOT_NEEDED"),
            isShadowMode = obj.optBoolean("is_shadow_mode", true),
            decisionTimestamp = obj.optString("decision_timestamp")
        )
    }
}
