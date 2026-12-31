package com.example.data

import com.example.BuildConfig
import com.example.model.AutoExchangeEnvironment
import com.example.model.AutoExchangeId
import com.example.model.AutoManagementDashboardState
import com.example.model.AutoManagementEventType
import com.example.model.AutoManagementSettings
import com.example.model.AutoPositionEventItem
import com.example.model.CorrelatedExposureGroupUi
import com.example.model.ExchangeAccountRiskUi
import com.example.model.ExchangeCredentialMetadata
import com.example.model.ExternalAiBrainStatusUi
import com.example.model.GranularTradePermissions
import com.example.model.ManagedPositionItem
import com.example.model.ManagementAuditLogEntry
import com.example.model.MarketEmergencyUi
import com.example.model.PortfolioRiskUi
import com.example.model.SystemHealthComponentUi
import com.example.model.SystemHealthUi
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
 * Authenticated repository communicating exclusively with Supabase Edge Functions:
 *  - `auto-position-manager`
 *  - `exchange-credentials`
 *
 * Security:
 *  - Never stores or logs exchange API secrets on-device.
 *  - Requires a verified Supabase user session JWT.
 *  - Never silently enables Auto Management or Live trading.
 */
class AutoManagementRepository(
    private val authRepository: SupabaseAuthRepository
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(55, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun functionUrl(name: String): String? {
        val base = FcmTokenRepository.cleanConfigValue(BuildConfig.SUPABASE_URL).trimEnd('/')
        if (base.isBlank() || !base.startsWith("http")) return null
        return "$base/functions/v1/$name"
    }

    private fun anonKey(): String =
        FcmTokenRepository.cleanConfigValue(BuildConfig.SUPABASE_ANON_KEY)

    private fun formatFunctionHttpError(functionName: String, code: Int, serverError: String, fallbackAction: String): String {
        if (serverError.contains("exchange_credentials_environment_check", ignoreCase = true)) {
            return "Remote Supabase database does not allow DEMO yet (old constraint). Run supabase/migrations/20261230000000_fix_exchange_credentials_demo_constraint.sql in Supabase SQL Editor, then retry Bybit Demo."
        }
        if (serverError.isNotBlank()) return serverError
        if (code == 404) {
            return "Cloud function '$functionName' is not deployed yet (HTTP 404). Push the latest GitHub Actions deploy workflow (or deploy Supabase Edge Functions) and make sure EXCHANGE_CREDENTIALS_MASTER_KEY is set."
        }
        return "HTTP $code $fallbackAction"
    }

    private suspend fun authorizedRequestBuilder(url: String): Result<Request.Builder> {
        val token = authRepository.getValidAccessToken()
            ?: return Result.failure(IllegalStateException("Sign in to your FuturePlus account to manage cloud Auto Management."))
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

    suspend fun fetchDashboard(): Result<AutoManagementDashboardState> = withContext(Dispatchers.IO) {
        val url = functionUrl("auto-position-manager")
            ?: return@withContext Result.failure(IllegalStateException("Supabase URL not configured."))
        val builder = authorizedRequestBuilder(url).getOrElse { return@withContext Result.failure(it) }

        runCatching {
            val req = builder.get().build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = runCatching { JSONObject(raw).optString("error") }.getOrNull().orEmpty()
                    throw IllegalStateException(formatFunctionHttpError("auto-position-manager", resp.code, err, "loading Auto Management"))
                }
                parseDashboardResponse(JSONObject(raw))
            }
        }
    }

    suspend fun updateSettings(
        globalEnabled: Boolean? = null,
        binanceEnabled: Boolean? = null,
        bybitEnabled: Boolean? = null,
        passiveTrackingEnabled: Boolean? = null,
        environment: AutoExchangeEnvironment? = null,
        trailingMode: String? = null
    ): Result<Unit> = postManagerAction(
        JSONObject().apply {
            put("action", "UPDATE_SETTINGS")
            if (globalEnabled != null) put("globalEnabled", globalEnabled)
            if (binanceEnabled != null) put("binanceEnabled", binanceEnabled)
            if (bybitEnabled != null) put("bybitEnabled", bybitEnabled)
            if (passiveTrackingEnabled != null) put("passiveTrackingEnabled", passiveTrackingEnabled)
            if (environment != null) put("environment", environment.name)
            if (trailingMode != null) put("trailingMode", trailingMode)
        }
    )

    suspend fun togglePosition(positionKey: String, enabled: Boolean): Result<Unit> =
        postManagerAction(
            JSONObject().apply {
                put("action", "TOGGLE_POSITION")
                put("positionKey", positionKey)
                put("enabled", enabled)
            }
        )

    suspend fun updatePositionPermissions(
        positionKey: String,
        permissions: GranularTradePermissions
    ): Result<Unit> = postManagerAction(
        JSONObject().apply {
            put("action", "UPDATE_POSITION_PERMISSIONS")
            put("positionKey", positionKey)
            put("allowPartialTp", permissions.allowPartialTp)
            put("allowSlAdjustment", permissions.allowSlAdjustment)
            put("allowBreakEven", permissions.allowBreakEven)
            put("allowTrailingSl", permissions.allowTrailingSl)
            put("allowFullExit", permissions.allowFullExit)
        }
    )

    suspend fun triggerEmergencyStop(): Result<Unit> =
        postManagerAction(JSONObject().put("action", "EMERGENCY_STOP"))

    suspend fun resetEmergencyStop(): Result<Unit> =
        postManagerAction(JSONObject().put("action", "RESET_EMERGENCY_STOP"))

    suspend fun reconcileNow(): Result<String> = withContext(Dispatchers.IO) {
        val url = functionUrl("auto-position-manager")
            ?: return@withContext Result.failure(IllegalStateException("Supabase URL not configured."))
        val builder = authorizedRequestBuilder(url).getOrElse { return@withContext Result.failure(it) }
        val payload = JSONObject().put("action", "RECONCILE_NOW")
        runCatching {
            val req = builder.post(payload.toString().toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = runCatching { JSONObject(raw).optString("error") }.getOrNull().orEmpty()
                    throw IllegalStateException(formatFunctionHttpError("auto-position-manager", resp.code, err, "reconciling positions"))
                }
                val json = JSONObject(raw)
                val synced = json.optInt("syncedExchanges", 0)
                val detected = json.optInt("totalDetected", 0)
                val executed = json.optInt("totalExecuted", 0)
                val actionsArr = json.optJSONArray("executedActionsSummary")
                val firstActionSummary = actionsArr?.optString(0)?.takeIf { it.isNotBlank() && it != "null" }
                val errs = json.optJSONArray("errors")
                val pushSkip = json.optString("notificationsSkippedReason").takeIf { it.isNotBlank() && it != "null" }
                val pushSuffix = if (pushSkip != null) " • Push paused: $pushSkip" else ""
                when {
                    errs != null && errs.length() > 0 ->
                        "Synced $synced exchange(s) with note: ${errs.optString(0)}$pushSuffix"
                    !firstActionSummary.isNullOrBlank() ->
                        "Reconciled $synced exchange(s) • $executed action(s): $firstActionSummary$pushSuffix"
                    else ->
                        "Reconciled $synced exchange(s) • $detected new position(s) detected.$pushSuffix"
                }
            }
        }
    }

    suspend fun saveServerSideCredentials(
        exchange: AutoExchangeId,
        environment: AutoExchangeEnvironment,
        apiKey: String,
        apiSecret: String,
        tradeOnlyConfirmed: Boolean,
        withdrawalsDisabledConfirmed: Boolean,
        ipWhitelistAck: Boolean,
        migratedFromDevice: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        val url = functionUrl("exchange-credentials")
            ?: return@withContext Result.failure(IllegalStateException("Supabase URL not configured."))
        val builder = authorizedRequestBuilder(url).getOrElse { return@withContext Result.failure(it) }
        val body = JSONObject().apply {
            put("exchange", exchange.name)
            put("environment", environment.name)
            put("apiKey", apiKey.trim())
            put("apiSecret", apiSecret.trim())
            put("tradeOnlyConfirmed", tradeOnlyConfirmed)
            put("withdrawalsDisabledConfirmed", withdrawalsDisabledConfirmed)
            put("ipWhitelistAck", ipWhitelistAck)
            put("migratedFromDevice", migratedFromDevice)
        }
        runCatching {
            val req = builder.post(body.toString().toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrNull() ?: JSONObject()
                if (!resp.isSuccessful || !json.optBoolean("verified", false)) {
                    throw IllegalStateException(
                        formatFunctionHttpError("exchange-credentials", resp.code, json.optString("error"), "saving credentials")
                    )
                }
                val masked = json.optString("apiKeyMasked")
                "${exchange.displayName} (${environment.label}) verified & encrypted server-side ($masked)."
            }
        }
    }

    suspend fun deleteServerSideCredentials(
        exchange: AutoExchangeId,
        environment: AutoExchangeEnvironment
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val base = functionUrl("exchange-credentials")
            ?: return@withContext Result.failure(IllegalStateException("Supabase URL not configured."))
        val url = "$base?exchange=${exchange.name}&environment=${environment.name}"
        val builder = authorizedRequestBuilder(url).getOrElse { return@withContext Result.failure(it) }
        runCatching {
            val req = builder.delete().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val raw = resp.body?.string().orEmpty()
                    val err = runCatching { JSONObject(raw).optString("error") }.getOrNull().orEmpty()
                    throw IllegalStateException(formatFunctionHttpError("exchange-credentials", resp.code, err, "removing credentials"))
                }
            }
        }
    }

    private suspend fun postManagerAction(body: JSONObject): Result<Unit> = withContext(Dispatchers.IO) {
        val url = functionUrl("auto-position-manager")
            ?: return@withContext Result.failure(IllegalStateException("Supabase URL not configured."))
        val builder = authorizedRequestBuilder(url).getOrElse { return@withContext Result.failure(it) }
        runCatching {
            val req = builder.post(body.toString().toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = runCatching { JSONObject(raw).optString("error") }.getOrNull().orEmpty()
                    throw IllegalStateException(formatFunctionHttpError("auto-position-manager", resp.code, err, "updating Auto Management"))
                }
            }
        }
    }

    private fun parseDashboardResponse(json: JSONObject): AutoManagementDashboardState {
        val s = json.optJSONObject("settings") ?: JSONObject()
        val settings = AutoManagementSettings(
            globalEnabled = s.optBoolean("global_enabled", false),
            binanceEnabled = s.optBoolean("binance_enabled", false),
            bybitEnabled = s.optBoolean("bybit_enabled", false),
            emergencyStop = s.optBoolean("emergency_stop", false),
            automationPauseLock = s.optBoolean("automation_pause_lock", false),
            passiveTrackingEnabled = s.optBoolean("passive_tracking_enabled", true),
            environment = AutoExchangeEnvironment.fromRaw(s.optString("environment", "TESTNET")),
            liveTradingAuthorized = s.optBoolean("live_trading_authorized", false),
            testnetValidationPassed = s.optBoolean("testnet_validation_passed", false),
            tp1Pct = s.optDouble("tp1_pct", 30.0),
            tp2Pct = s.optDouble("tp2_pct", 30.0),
            tp3Pct = s.optDouble("tp3_pct", 20.0),
            runnerPct = s.optDouble("runner_pct", 20.0),
            breakEvenTriggerR = s.optDouble("break_even_trigger_r", 1.0),
            trailingMode = s.optString("trailing_mode", "HYBRID")
        )

        val creds = parseCreds(json.optJSONArray("credentials"))
        val positions = parsePositions(json.optJSONArray("positions"))
        val logs = parseAuditLogs(json.optJSONArray("auditLogs"))
        val events = parseEvents(json.optJSONArray("events"))
        val aiObj = json.optJSONObject("externalAiStatus")
        val aiStatus = ExternalAiBrainStatusUi(
            integrationVersion = aiObj?.optString("integrationVersion").orEmpty().ifBlank { "ext-ai-brain-v1.0.0" },
            importStatus = aiObj?.optString("importStatus").orEmpty().ifBlank { "PENDING_EXTERNAL_SOURCE_IMPORT" },
            missingModulesCount = aiObj?.optInt("missingModulesCount", 12) ?: 12,
            notes = aiObj?.optString("notes").orEmpty(),
            geminiKeyConfigured = aiObj?.optBoolean("geminiKeyConfigured", false) ?: false,
            geminiKeySource = aiObj?.optString("geminiKeySource").orEmpty().ifBlank { "NONE" }
        )
        return AutoManagementDashboardState(
            settings = settings,
            credentials = creds,
            positions = positions,
            auditLogs = logs,
            events = events,
            externalAiStatus = aiStatus,
            hostingMode = json.optString("hostingMode", "SCHEDULED_REST_RECONCILIATION_FREE_TIER"),
            portfolioRisk = parsePortfolioRisk(json.optJSONObject("portfolioRisk")),
            marketEmergency = parseMarketEmergency(json.optJSONObject("marketEmergency")),
            systemHealth = parseSystemHealth(json.optJSONObject("systemHealth"))
        )
    }

    private fun parsePortfolioRisk(obj: JSONObject?): PortfolioRiskUi? {
        if (obj == null) return null
        val acctsArr = obj.optJSONArray("accounts")
        val accounts = if (acctsArr != null) {
            (0 until acctsArr.length()).mapNotNull { i ->
                val a = acctsArr.optJSONObject(i) ?: return@mapNotNull null
                ExchangeAccountRiskUi(
                    exchange = AutoExchangeId.fromRaw(a.optString("exchange")),
                    environment = AutoExchangeEnvironment.fromRaw(a.optString("environment")),
                    connected = a.optBoolean("connected", false),
                    openPositionsCount = a.optInt("openPositionsCount", 0),
                    longPositionsCount = a.optInt("longPositionsCount", 0),
                    shortPositionsCount = a.optInt("shortPositionsCount", 0),
                    grossNotionalUsd = a.optDouble("grossNotionalUsd").takeIf { it.isFinite() },
                    accountEquityUsd = if (a.has("accountEquityUsd") && !a.isNull("accountEquityUsd")) a.optDouble("accountEquityUsd").takeIf { it.isFinite() } else null,
                    availableMarginUsd = if (a.has("availableMarginUsd") && !a.isNull("availableMarginUsd")) a.optDouble("availableMarginUsd").takeIf { it.isFinite() } else null,
                    usedMarginUsd = if (a.has("usedMarginUsd") && !a.isNull("usedMarginUsd")) a.optDouble("usedMarginUsd").takeIf { it.isFinite() } else null,
                    avgLeverage = if (a.has("avgLeverage") && !a.isNull("avgLeverage")) a.optDouble("avgLeverage").takeIf { it.isFinite() } else null,
                    maxPositionLeverage = if (a.has("maxPositionLeverage") && !a.isNull("maxPositionLeverage")) a.optDouble("maxPositionLeverage").takeIf { it.isFinite() } else null,
                    unrealizedPnlUsd = if (a.has("unrealizedPnlUsd") && !a.isNull("unrealizedPnlUsd")) a.optDouble("unrealizedPnlUsd").takeIf { it.isFinite() } else null,
                    estimatedDrawdownPct = if (a.has("estimatedDrawdownPct") && !a.isNull("estimatedDrawdownPct")) a.optDouble("estimatedDrawdownPct").takeIf { it.isFinite() } else null,
                    liquidationProximityWarning = a.optBoolean("liquidationProximityWarning", false)
                )
            }
        } else emptyList()
        val corrArr = obj.optJSONArray("correlatedGroups")
        val groups = if (corrArr != null) {
            (0 until corrArr.length()).mapNotNull { i ->
                val g = corrArr.optJSONObject(i) ?: return@mapNotNull null
                val syms = g.optJSONArray("symbols")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: emptyList()
                val exs = g.optJSONArray("exchanges")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: emptyList()
                CorrelatedExposureGroupUi(
                    groupKey = g.optString("groupKey"),
                    symbols = syms,
                    exchanges = exs,
                    direction = g.optString("direction"),
                    positionCount = g.optInt("positionCount", 0),
                    totalNotionalUsd = g.optDouble("totalNotionalUsd", 0.0),
                    warning = g.optString("warning")
                )
            }
        } else emptyList()
        val warnings = obj.optJSONArray("warnings")?.let { arr -> (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() } } ?: emptyList()
        return PortfolioRiskUi(
            accounts = accounts,
            totalOpenPositions = obj.optInt("totalOpenPositions", 0),
            aggregateLongCount = obj.optInt("aggregateLongCount", 0),
            aggregateShortCount = obj.optInt("aggregateShortCount", 0),
            netDirectionalBias = obj.optString("netDirectionalBias", "FLAT"),
            aggregateNotionalUsd = obj.optDouble("aggregateNotionalUsd", 0.0),
            correlatedGroups = groups,
            riskLevel = obj.optString("riskLevel", "NORMAL"),
            blocksNewEntries = obj.optBoolean("blocksNewEntries", false),
            warnings = warnings,
            evaluatedAtMs = obj.optLong("evaluatedAtMs", 0L)
        )
    }

    private fun parseMarketEmergency(obj: JSONObject?): MarketEmergencyUi? {
        if (obj == null) return null
        val triggers = obj.optJSONArray("activeTriggers")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: emptyList()
        val reasons = obj.optJSONArray("reasons")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: emptyList()
        return MarketEmergencyUi(
            level = obj.optString("level", "NORMAL"),
            activeTriggers = triggers,
            suspendNewEntries = obj.optBoolean("suspendNewEntries", false),
            elevateMonitoringPriority = obj.optBoolean("elevateMonitoringPriority", false),
            preserveExistingSlTp = obj.optBoolean("preserveExistingSlTp", true),
            neverAutoCloseWithoutPermission = obj.optBoolean("neverAutoCloseWithoutPermission", true),
            recommendedMonitoringIntervalSec = obj.optInt("recommendedMonitoringIntervalSec", 60),
            summary = obj.optString("summary"),
            reasons = reasons,
            evaluatedAtMs = obj.optLong("evaluatedAtMs", 0L)
        )
    }

    private fun parseSystemHealth(obj: JSONObject?): SystemHealthUi? {
        if (obj == null) return null
        val compsArr = obj.optJSONArray("components")
        val components = if (compsArr != null) {
            (0 until compsArr.length()).mapNotNull { i ->
                val c = compsArr.optJSONObject(i) ?: return@mapNotNull null
                SystemHealthComponentUi(
                    id = c.optString("id"),
                    label = c.optString("label"),
                    status = c.optString("status", "UNKNOWN"),
                    latencyMs = if (c.has("latencyMs") && !c.isNull("latencyMs")) c.optLong("latencyMs") else null,
                    lastCheckedAtMs = if (c.has("lastCheckedAtMs") && !c.isNull("lastCheckedAtMs")) c.optLong("lastCheckedAtMs") else null,
                    lastSuccessAtMs = if (c.has("lastSuccessAtMs") && !c.isNull("lastSuccessAtMs")) c.optLong("lastSuccessAtMs") else null,
                    detail = c.optString("detail"),
                    selfHealingHint = c.optString("selfHealingHint").takeIf { it.isNotBlank() && it != "null" }
                )
            }
        } else emptyList()
        val degraded = obj.optJSONArray("degradedComponents")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: emptyList()
        return SystemHealthUi(
            overallStatus = obj.optString("overallStatus", "UNKNOWN"),
            components = components,
            degradedComponents = degraded,
            evaluatedAtMs = obj.optLong("evaluatedAtMs", 0L)
        )
    }

    private fun parseCreds(arr: JSONArray?): List<ExchangeCredentialMetadata> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            ExchangeCredentialMetadata(
                exchange = AutoExchangeId.fromRaw(o.optString("exchange")),
                environment = AutoExchangeEnvironment.fromRaw(o.optString("environment")),
                apiKeyMasked = o.optString("api_key_masked", "****"),
                connectionStatus = o.optString("connection_status", "UNVERIFIED"),
                positionMode = o.optString("position_mode").takeIf { it.isNotBlank() && it != "null" },
                tradeOnlyConfirmed = o.optBoolean("trade_only_confirmed", false),
                withdrawalsDisabledConfirmed = o.optBoolean("withdrawals_disabled_confirmed", false),
                lastVerifiedAt = o.optString("last_verified_at").takeIf { it.isNotBlank() && it != "null" },
                lastError = o.optString("last_error").takeIf { it.isNotBlank() && it != "null" },
                migratedFromDevice = o.optBoolean("migrated_from_device", false)
            )
        }
    }

    private fun parsePositions(arr: JSONArray?): List<ManagedPositionItem> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            ManagedPositionItem(
                positionKey = o.optString("position_key"),
                exchange = AutoExchangeId.fromRaw(o.optString("exchange")),
                environment = AutoExchangeEnvironment.fromRaw(o.optString("environment")),
                symbol = o.optString("symbol"),
                side = o.optString("side", "LONG"),
                positionIdx = o.optInt("position_idx", 0),
                positionMode = o.optString("position_mode", "ONE_WAY"),
                autoManageEnabled = o.optBoolean("auto_manage_enabled", false),
                lifecycleStatus = o.optString("lifecycle_status", "DETECTED"),
                syncStatus = o.optString("sync_status", "VERIFIED"),
                originalAuthorizedQty = o.optDouble("original_authorized_qty", 0.0),
                confirmedRemainingQty = o.optDouble("confirmed_remaining_qty", 0.0),
                executedPartialQty = o.optDouble("executed_partial_qty", 0.0),
                entryPrice = o.optDouble("entry_price", 0.0),
                markPrice = o.optDouble("mark_price", 0.0),
                leverage = o.optDouble("leverage", 1.0),
                unrealizedPnlUsd = o.optDouble("unrealized_pnl_usd", 0.0),
                realizedPnlUsd = o.optDouble("realized_pnl_usd", 0.0),
                exchangeStopLoss = o.optDouble("exchange_stop_loss").takeIf { it.isFinite() && it > 0.0 },
                exchangeTakeProfit = o.optDouble("exchange_take_profit").takeIf { it.isFinite() && it > 0.0 },
                liquidationPrice = o.optDouble("liquidation_price").takeIf { it.isFinite() && it > 0.0 },
                tp1Completed = o.optBoolean("tp1_completed", false),
                tp2Completed = o.optBoolean("tp2_completed", false),
                tp3Completed = o.optBoolean("tp3_completed", false),
                breakEvenActivated = o.optBoolean("break_even_activated", false),
                netBreakEvenPrice = o.optDouble("net_break_even_price").takeIf { it.isFinite() && it > 0.0 },
                trailingStopPrice = o.optDouble("trailing_stop_price").takeIf { it.isFinite() && it > 0.0 },
                trailingMode = o.optString("trailing_mode", "HYBRID"),
                lastAiAction = o.optString("last_ai_action").takeIf { it.isNotBlank() && it != "null" },
                lastAiConfidencePct = o.optDouble("last_ai_confidence_pct").takeIf { it.isFinite() },
                lastAiStatus = o.optString("last_ai_status").takeIf { it.isNotBlank() && it != "null" },
                lastAiSummary = o.optString("last_ai_summary").takeIf { it.isNotBlank() && it != "null" },
                lastExecutionStatus = o.optString("last_execution_status").takeIf { it.isNotBlank() && it != "null" },
                lastExecutionMessage = o.optString("last_execution_message").takeIf { it.isNotBlank() && it != "null" },
                suggestedSl = o.optDouble("suggested_sl").takeIf { it.isFinite() && it > 0.0 },
                suggestedTp1 = o.optDouble("suggested_tp1").takeIf { it.isFinite() && it > 0.0 },
                suggestedTp2 = o.optDouble("suggested_tp2").takeIf { it.isFinite() && it > 0.0 },
                suggestedTp3 = o.optDouble("suggested_tp3").takeIf { it.isFinite() && it > 0.0 },
                trendBias = o.optString("trend_bias").takeIf { it.isNotBlank() && it != "null" },
                trendStrength = o.optDouble("trend_strength").takeIf { it.isFinite() },
                reversalRisk = o.optDouble("reversal_risk").takeIf { it.isFinite() },
                trendSummary = o.optString("trend_summary").takeIf { it.isNotBlank() && it != "null" },
                closedAtMs = o.optLong("closed_at_ms", 0L).takeIf { it > 0L },
                smartState = o.optString("smart_state").takeIf { it.isNotBlank() && it != "null" },
                currentRoiPct = if (o.has("current_roi_pct") && !o.isNull("current_roi_pct")) o.optDouble("current_roi_pct").takeIf { it.isFinite() } else null,
                maxAchievedRoiPct = if (o.has("max_achieved_roi_pct") && !o.isNull("max_achieved_roi_pct")) o.optDouble("max_achieved_roi_pct").takeIf { it.isFinite() } else null,
                givebackRoiPct = if (o.has("giveback_roi_pct") && !o.isNull("giveback_roi_pct")) o.optDouble("giveback_roi_pct").takeIf { it.isFinite() } else null,
                givebackUsd = if (o.has("giveback_usd") && !o.isNull("giveback_usd")) o.optDouble("giveback_usd").takeIf { it.isFinite() } else null,
                profitProtectionScore = if (o.has("profit_protection_score") && !o.isNull("profit_protection_score")) o.optDouble("profit_protection_score").takeIf { it.isFinite() } else null,
                dataConfidenceScore = if (o.has("data_confidence_score") && !o.isNull("data_confidence_score")) o.optDouble("data_confidence_score").takeIf { it.isFinite() } else null,
                slConfirmed = o.optBoolean("sl_confirmed", o.optDouble("exchange_stop_loss").let { it.isFinite() && it > 0.0 }),
                tpConfirmed = o.optBoolean("tp_confirmed", o.optDouble("exchange_take_profit").let { it.isFinite() && it > 0.0 }),
                profitLockActive = o.optBoolean("profit_lock_active", false),
                protectionFailureReason = o.optString("protection_failure_reason").takeIf { it.isNotBlank() && it != "null" },
                lastReconciledAtMs = o.optLong("last_reconciled_at_ms", 0L).takeIf { it > 0L },
                smartPlanVersion = o.optInt("smart_plan_version", 0),
                lastSmartUpdateAtMs = o.optLong("last_smart_update_at_ms", 0L).takeIf { it > 0L },
                smartTpSource = o.optString("smart_tp_source").takeIf { it.isNotBlank() && it != "null" },
                smartSlSource = o.optString("smart_sl_source").takeIf { it.isNotBlank() && it != "null" },
                lastAiEvaluatedAtMs = o.optLong("last_ai_evaluated_at_ms", 0L).takeIf { it > 0L },
                lastExecutionAtMs = o.optLong("last_execution_at_ms", 0L).takeIf { it > 0L },
                tp1ExecutedQty = o.optDouble("tp1_executed_qty", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                tp2ExecutedQty = o.optDouble("tp2_executed_qty", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                tp3ExecutedQty = o.optDouble("tp3_executed_qty", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                permissions = GranularTradePermissions(
                    allowPartialTp = o.optBoolean("allow_partial_tp", false),
                    allowSlAdjustment = o.optBoolean("allow_sl_adjustment", false),
                    allowBreakEven = o.optBoolean("allow_break_even", false),
                    allowTrailingSl = o.optBoolean("allow_trailing_sl", false),
                    allowFullExit = o.optBoolean("allow_full_exit", false)
                ),
                tradePriority = o.optString("trade_priority").takeIf { it.isNotBlank() && it != "null" },
                reversalState = o.optString("reversal_state").takeIf { it.isNotBlank() && it != "null" },
                activeScenario = o.optString("active_scenario").takeIf { it.isNotBlank() && it != "null" }
            )
        }
    }

    private fun parseAuditLogs(arr: JSONArray?): List<ManagementAuditLogEntry> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            ManagementAuditLogEntry(
                id = o.optString("id", "$i"),
                exchange = o.optString("exchange").takeIf { it.isNotBlank() && it != "null" },
                environment = o.optString("environment").takeIf { it.isNotBlank() && it != "null" },
                symbol = o.optString("symbol").takeIf { it.isNotBlank() && it != "null" },
                side = o.optString("side").takeIf { it.isNotBlank() && it != "null" },
                actionType = o.optString("action_type", "UNKNOWN"),
                outcome = o.optString("outcome", "UNKNOWN"),
                reason = o.optString("reason", ""),
                filledQty = o.optDouble("filled_qty").takeIf { it.isFinite() && it > 0.0 },
                avgFillPrice = o.optDouble("avg_fill_price").takeIf { it.isFinite() && it > 0.0 },
                createdAt = o.optString("created_at", "")
            )
        }
    }

    private fun parseEvents(arr: JSONArray?): List<AutoPositionEventItem> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val evType = AutoManagementEventType.fromRaw(o.optString("event_type")) ?: return@mapNotNull null
            val allowBlankSymbol = evType == AutoManagementEventType.EMERGENCY_STOP_ACTIVATED
            val symbol = o.optString("symbol").trim().uppercase()
            if (symbol.isBlank() && !allowBlankSymbol) return@mapNotNull null
            val payloadObj = o.optJSONObject("payload")
            val closedPct = payloadObj?.optDouble("closedPct")?.takeIf { it.isFinite() && it > 0.0 }
            AutoPositionEventItem(
                id = o.optString("id", "$i"),
                positionKey = o.optString("position_key"),
                dedupKey = o.optString("dedup_key").ifBlank { o.optString("id", "$i") },
                eventType = evType,
                exchange = AutoExchangeId.fromRaw(o.optString("exchange")),
                symbol = symbol,
                title = o.optString("title"),
                body = o.optString("body"),
                closedPct = closedPct,
                occurredAtMs = o.optLong("occurred_at_ms", 0L)
            )
        }
    }
}
