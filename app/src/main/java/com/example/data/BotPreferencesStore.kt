package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AlertPreferences
import com.example.model.BotConfig
import com.example.model.CloudScannerHealthSummaryDto
import com.example.model.CloudSyncCursor
import com.example.model.CloudTradingSignalDto
import com.example.model.MtfProfile
import com.example.model.PendingOutboxAck
import com.example.model.ScannerUniverse
import com.example.model.SignalAlertRule
import com.example.model.Timeframe
import com.example.model.TradeNotificationPreferences
import com.example.model.TriggeredAlertEvent
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.botDataStore: DataStore<Preferences> by preferencesDataStore(name = "futures_bot_prefs")

class BotPreferencesStore(private val context: Context) {

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val rulesListType = Types.newParameterizedType(List::class.java, SignalAlertRule::class.java)
    private val rulesAdapter = moshi.adapter<List<SignalAlertRule>>(rulesListType)

    private val eventsListType = Types.newParameterizedType(List::class.java, TriggeredAlertEvent::class.java)
    private val eventsAdapter = moshi.adapter<List<TriggeredAlertEvent>>(eventsListType)

    private val cloudSignalsListType = Types.newParameterizedType(List::class.java, CloudTradingSignalDto::class.java)
    private val cloudSignalsAdapter = moshi.adapter<List<CloudTradingSignalDto>>(cloudSignalsListType)

    private val cloudHealthAdapter = moshi.adapter(CloudScannerHealthSummaryDto::class.java)
    private val tradeNotifPrefsAdapter = moshi.adapter(TradeNotificationPreferences::class.java)

    private val pendingAcksListType = Types.newParameterizedType(List::class.java, PendingOutboxAck::class.java)
    private val pendingAcksAdapter = moshi.adapter<List<PendingOutboxAck>>(pendingAcksListType)

    private val cooldownsMapType = Types.newParameterizedType(
        Map::class.java,
        String::class.java,
        java.lang.Long::class.java
    )
    private val cooldownsAdapter = moshi.adapter<Map<String, Long>>(cooldownsMapType)

    private object Keys {
        val SELECTED_SYMBOL = stringPreferencesKey("selected_symbol")
        val TIMEFRAME = stringPreferencesKey("timeframe")
        val ANALYSIS_MODE = stringPreferencesKey("analysis_mode")
        val SCANNER_UNIVERSE = stringPreferencesKey("scanner_universe")
        val AUTO_SCAN_ENABLED = booleanPreferencesKey("auto_scan_enabled")
        val SCAN_INTERVAL_SEC = intPreferencesKey("scan_interval_sec")
        val MIN_CONFIDENCE_PCT = intPreferencesKey("min_confidence_pct")
        val HA_SCORE_THRESHOLD = intPreferencesKey("ha_score_threshold")
        val MIN_NET_RR = doublePreferencesKey("min_net_rr")
        val TAKER_FEE_PCT = doublePreferencesKey("taker_fee_pct")
        val SLIPPAGE_PCT = doublePreferencesKey("slippage_pct")
        val FUNDING_COST_PCT = doublePreferencesKey("funding_cost_pct")
        val HA_COOLDOWN_MIN = intPreferencesKey("ha_cooldown_min")
        val HA_EXPIRATION_BARS = intPreferencesKey("ha_expiration_bars")
        val BACKTEST_MAX_HOLD_HOURS = intPreferencesKey("backtest_max_hold_hours")
        val ACCOUNT_EQUITY_USD = doublePreferencesKey("account_equity_usd")
        val RISK_PER_TRADE_PCT = doublePreferencesKey("risk_per_trade_pct")
        val LEVERAGE = intPreferencesKey("leverage")
        val ATR_SL_MULTIPLIER = doublePreferencesKey("atr_sl_multiplier")
        val SHOW_EMA = booleanPreferencesKey("show_ema")
        val SHOW_BOLLINGER = booleanPreferencesKey("show_bollinger")
        val SHOW_SR = booleanPreferencesKey("show_sr")
        val SHOW_TRADE_PLAN = booleanPreferencesKey("show_trade_plan")
        val SHOW_VOLUME = booleanPreferencesKey("show_volume")
        val SHOW_ELLIOTT_WAVE = booleanPreferencesKey("show_elliott_wave")
        val WATCHLIST = stringPreferencesKey("watchlist")
        val MTF_PROFILE = stringPreferencesKey("mtf_profile")
        val MTF_MAIN_TREND_TF = stringPreferencesKey("mtf_main_trend_tf")
        val MTF_STRUCTURE_TF = stringPreferencesKey("mtf_structure_tf")
        val MTF_ENTRY_TF = stringPreferencesKey("mtf_entry_tf")
        val MTF_OPTIONAL_TIMING_ENABLED = booleanPreferencesKey("mtf_optional_timing_enabled")
        val MTF_TIMING_TF = stringPreferencesKey("mtf_timing_tf")

        val SMART_RISK_ENABLED = booleanPreferencesKey("smart_risk_enabled")
        val AUTO_BREAK_EVEN_ENABLED = booleanPreferencesKey("auto_break_even_enabled")
        val BREAK_EVEN_TRIGGER_R = doublePreferencesKey("break_even_trigger_r")
        val TRAILING_SL_ENABLED = booleanPreferencesKey("trailing_sl_enabled")
        val TRAILING_SL_ATR_MULTIPLIER = doublePreferencesKey("trailing_sl_atr_multiplier")
        val PROFIT_LOCK_FLOOR_ENABLED = booleanPreferencesKey("profit_lock_floor_enabled")
        val PROFIT_LOCK_TRIGGER_R = doublePreferencesKey("profit_lock_trigger_r")
        val PROFIT_LOCK_FLOOR_PCT = doublePreferencesKey("profit_lock_floor_pct")
        val TRAILING_STOP_TYPE = stringPreferencesKey("trailing_stop_type")
        val PARTIAL_TP_ENABLED = booleanPreferencesKey("partial_tp_enabled")
        val TP1_ALLOCATION_PCT = doublePreferencesKey("tp1_allocation_pct")
        val TP2_ALLOCATION_PCT = doublePreferencesKey("tp2_allocation_pct")
        val TP3_ALLOCATION_PCT = doublePreferencesKey("tp3_allocation_pct")

        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val AUTO_WATCHLIST_ALERTS = booleanPreferencesKey("auto_watchlist_alerts")
        val STRONG_SIGNALS_ONLY = booleanPreferencesKey("strong_signals_only")
        val ALERT_COOLDOWN_MIN = intPreferencesKey("alert_cooldown_min")
        val BACKGROUND_MONITOR_ACTIVE = booleanPreferencesKey("background_monitor_active")
        val ALERT_RULES_JSON = stringPreferencesKey("alert_rules_json")
        val TRIGGERED_ALERTS_JSON = stringPreferencesKey("triggered_alerts_json")
        val ALERT_COOLDOWNS_JSON = stringPreferencesKey("alert_cooldowns_json")

        val CLOUD_SYNC_LAST_CREATED_AT = stringPreferencesKey("cloud_sync_last_created_at")
        val CLOUD_SYNC_LAST_SIGNAL_ID = stringPreferencesKey("cloud_sync_last_signal_id")
        val CLOUD_SIGNALS_CACHE_JSON = stringPreferencesKey("cloud_signals_cache_json")
        val CLOUD_HEALTH_CACHE_JSON = stringPreferencesKey("cloud_health_cache_json")
        val PENDING_OUTBOX_ACKS_JSON = stringPreferencesKey("pending_outbox_acks_json")
        val NOTIFIED_SIGNAL_IDS_JSON = stringPreferencesKey("notified_signal_ids_json")
        val NOTIFIED_EVENT_KEYS_JSON = stringPreferencesKey("notified_event_keys_json")
        val TRADE_NOTIF_PREFS_JSON = stringPreferencesKey("trade_notif_prefs_json")
        val EXCHANGE_TYPE = stringPreferencesKey("exchange_type")
        val EXCHANGE_API_KEY = stringPreferencesKey("exchange_api_key")
        val EXCHANGE_API_SECRET = stringPreferencesKey("exchange_api_secret")
        val EXCHANGE_API_KEY_BYBIT_DEMO = stringPreferencesKey("exchange_api_key_bybit_demo")
        val EXCHANGE_API_SECRET_BYBIT_DEMO = stringPreferencesKey("exchange_api_secret_bybit_demo")
        val EXCHANGE_API_KEY_BYBIT_TESTNET = stringPreferencesKey("exchange_api_key_bybit_testnet")
        val EXCHANGE_API_SECRET_BYBIT_TESTNET = stringPreferencesKey("exchange_api_secret_bybit_testnet")
        val EXCHANGE_API_KEY_BYBIT_LIVE = stringPreferencesKey("exchange_api_key_bybit_live")
        val EXCHANGE_API_SECRET_BYBIT_LIVE = stringPreferencesKey("exchange_api_secret_bybit_live")
        val EXCHANGE_API_KEY_BINANCE_DEMO = stringPreferencesKey("exchange_api_key_binance_demo")
        val EXCHANGE_API_SECRET_BINANCE_DEMO = stringPreferencesKey("exchange_api_secret_binance_demo")
        val EXCHANGE_API_KEY_BINANCE_TESTNET = stringPreferencesKey("exchange_api_key_binance_testnet")
        val EXCHANGE_API_SECRET_BINANCE_TESTNET = stringPreferencesKey("exchange_api_secret_binance_testnet")
        val EXCHANGE_API_KEY_BINANCE_LIVE = stringPreferencesKey("exchange_api_key_binance_live")
        val EXCHANGE_API_SECRET_BINANCE_LIVE = stringPreferencesKey("exchange_api_secret_binance_live")
        val AUTO_TRADING_ENABLED = booleanPreferencesKey("auto_trading_enabled")
        val AUTO_TRADING_TESTNET = booleanPreferencesKey("auto_trading_testnet")
    }

    val configFlow: Flow<BotConfig> = context.botDataStore.data.map { prefs ->
        parseConfig(prefs)
    }

    val savedExchangeCredentialsFlow: Flow<List<com.example.model.SavedBotConfigCredential>> =
        context.botDataStore.data.map { prefs -> parseSavedExchangeCredentials(prefs) }

    suspend fun getAllSavedExchangeCredentials(): List<com.example.model.SavedBotConfigCredential> =
        savedExchangeCredentialsFlow.first()

    private fun parseSavedExchangeCredentials(prefs: Preferences): List<com.example.model.SavedBotConfigCredential> {
        fun mask(key: String): String {
            val clean = key.trim()
            return if (clean.length <= 4) "****" else "••••${clean.takeLast(4)}"
        }
        val candidates = listOf(
            Triple("BYBIT_DEMO", "Bybit Demo", (prefs[Keys.EXCHANGE_API_KEY_BYBIT_DEMO] ?: prefs[Keys.EXCHANGE_API_KEY].takeIf { (prefs[Keys.EXCHANGE_TYPE] ?: "BYBIT_DEMO") == "BYBIT_DEMO" }.orEmpty()) to (prefs[Keys.EXCHANGE_API_SECRET_BYBIT_DEMO] ?: prefs[Keys.EXCHANGE_API_SECRET].takeIf { (prefs[Keys.EXCHANGE_TYPE] ?: "BYBIT_DEMO") == "BYBIT_DEMO" }.orEmpty())),
            Triple("BYBIT_TESTNET", "Bybit Testnet", (prefs[Keys.EXCHANGE_API_KEY_BYBIT_TESTNET].orEmpty()) to (prefs[Keys.EXCHANGE_API_SECRET_BYBIT_TESTNET].orEmpty())),
            Triple("BYBIT_LIVE", "Bybit Live", (prefs[Keys.EXCHANGE_API_KEY_BYBIT_LIVE].orEmpty()) to (prefs[Keys.EXCHANGE_API_SECRET_BYBIT_LIVE].orEmpty())),
            Triple("BINANCE_DEMO", "Binance Demo", (prefs[Keys.EXCHANGE_API_KEY_BINANCE_DEMO].orEmpty()) to (prefs[Keys.EXCHANGE_API_SECRET_BINANCE_DEMO].orEmpty())),
            Triple("BINANCE_TESTNET", "Binance Testnet", (prefs[Keys.EXCHANGE_API_KEY_BINANCE_TESTNET].orEmpty()) to (prefs[Keys.EXCHANGE_API_SECRET_BINANCE_TESTNET].orEmpty())),
            Triple("BINANCE_LIVE", "Binance Live", (prefs[Keys.EXCHANGE_API_KEY_BINANCE_LIVE].orEmpty()) to (prefs[Keys.EXCHANGE_API_SECRET_BINANCE_LIVE].orEmpty()))
        )
        return candidates.mapNotNull { (type, label, pair) ->
            val key = pair.first.trim()
            val secret = pair.second.trim()
            if (key.isBlank() || secret.isBlank()) return@mapNotNull null
            val exchange = if (type.startsWith("BINANCE")) {
                com.example.model.AutoExchangeId.BINANCE
            } else {
                com.example.model.AutoExchangeId.BYBIT
            }
            val env = when {
                type.endsWith("LIVE") -> com.example.model.AutoExchangeEnvironment.LIVE
                type.endsWith("DEMO") -> com.example.model.AutoExchangeEnvironment.DEMO
                else -> com.example.model.AutoExchangeEnvironment.TESTNET
            }
            com.example.model.SavedBotConfigCredential(
                exchangeType = type,
                exchange = exchange,
                environment = env,
                label = label,
                maskedKey = mask(key),
                apiKey = key,
                apiSecret = secret
            )
        }
    }

    val alertPreferencesFlow: Flow<AlertPreferences> = context.botDataStore.data.map { prefs ->
        parseAlertPrefs(prefs)
    }

    val alertRulesFlow: Flow<List<SignalAlertRule>> = context.botDataStore.data.map { prefs ->
        val raw = prefs[Keys.ALERT_RULES_JSON]
        if (raw.isNullOrBlank()) emptyList()
        else runCatching { rulesAdapter.fromJson(raw) }.getOrNull().orEmpty()
    }

    val triggeredAlertsFlow: Flow<List<TriggeredAlertEvent>> = context.botDataStore.data.map { prefs ->
        val raw = prefs[Keys.TRIGGERED_ALERTS_JSON]
        if (raw.isNullOrBlank()) emptyList()
        else runCatching { eventsAdapter.fromJson(raw) }.getOrNull().orEmpty()
    }

    val cooldownsFlow: Flow<Map<String, Long>> = context.botDataStore.data.map { prefs ->
        val raw = prefs[Keys.ALERT_COOLDOWNS_JSON]
        if (raw.isNullOrBlank()) emptyMap()
        else runCatching { cooldownsAdapter.fromJson(raw) }.getOrNull().orEmpty()
    }

    val cloudSignalsCacheFlow: Flow<List<CloudTradingSignalDto>> = context.botDataStore.data.map { prefs ->
        val raw = prefs[Keys.CLOUD_SIGNALS_CACHE_JSON]
        if (raw.isNullOrBlank()) emptyList()
        else runCatching { cloudSignalsAdapter.fromJson(raw) }.getOrNull().orEmpty()
    }

    val cloudHealthCacheFlow: Flow<CloudScannerHealthSummaryDto?> = context.botDataStore.data.map { prefs ->
        val raw = prefs[Keys.CLOUD_HEALTH_CACHE_JSON]
        if (raw.isNullOrBlank()) null
        else runCatching { cloudHealthAdapter.fromJson(raw) }.getOrNull()
    }

    val tradeNotificationPrefsFlow: Flow<TradeNotificationPreferences> = context.botDataStore.data.map { prefs ->
        val raw = prefs[Keys.TRADE_NOTIF_PREFS_JSON]
        if (raw.isNullOrBlank()) TradeNotificationPreferences()
        else runCatching { tradeNotifPrefsAdapter.fromJson(raw) }.getOrNull() ?: TradeNotificationPreferences()
    }

    private fun parseConfig(prefs: Preferences): BotConfig {
        val rawWatchlist = prefs[Keys.WATCHLIST]
        val parsedWatchlist = if (!rawWatchlist.isNullOrBlank()) {
            rawWatchlist.split(",").map { it.trim().uppercase() }.filter { it.isNotBlank() }.distinct()
        } else {
            BotConfig.DEFAULT_WATCHLIST
        }

        val exType = prefs[Keys.EXCHANGE_TYPE] ?: "BYBIT_DEMO"
        val activeApiKey = when (exType) {
            "BYBIT_DEMO" -> prefs[Keys.EXCHANGE_API_KEY_BYBIT_DEMO] ?: prefs[Keys.EXCHANGE_API_KEY] ?: ""
            "BYBIT_TESTNET" -> prefs[Keys.EXCHANGE_API_KEY_BYBIT_TESTNET] ?: ""
            "BYBIT_LIVE" -> prefs[Keys.EXCHANGE_API_KEY_BYBIT_LIVE] ?: ""
            "BINANCE_DEMO" -> prefs[Keys.EXCHANGE_API_KEY_BINANCE_DEMO] ?: ""
            "BINANCE_TESTNET" -> prefs[Keys.EXCHANGE_API_KEY_BINANCE_TESTNET] ?: ""
            "BINANCE_LIVE" -> prefs[Keys.EXCHANGE_API_KEY_BINANCE_LIVE] ?: ""
            else -> prefs[Keys.EXCHANGE_API_KEY] ?: ""
        }
        val activeApiSecret = when (exType) {
            "BYBIT_DEMO" -> prefs[Keys.EXCHANGE_API_SECRET_BYBIT_DEMO] ?: prefs[Keys.EXCHANGE_API_SECRET] ?: ""
            "BYBIT_TESTNET" -> prefs[Keys.EXCHANGE_API_SECRET_BYBIT_TESTNET] ?: ""
            "BYBIT_LIVE" -> prefs[Keys.EXCHANGE_API_SECRET_BYBIT_LIVE] ?: ""
            "BINANCE_DEMO" -> prefs[Keys.EXCHANGE_API_SECRET_BINANCE_DEMO] ?: ""
            "BINANCE_TESTNET" -> prefs[Keys.EXCHANGE_API_SECRET_BINANCE_TESTNET] ?: ""
            "BINANCE_LIVE" -> prefs[Keys.EXCHANGE_API_SECRET_BINANCE_LIVE] ?: ""
            else -> prefs[Keys.EXCHANGE_API_SECRET] ?: ""
        }

        return BotConfig(
            selectedSymbol = prefs[Keys.SELECTED_SYMBOL] ?: "BTCUSDT",
            timeframe = Timeframe.fromCode(prefs[Keys.TIMEFRAME] ?: "15m"),
            analysisMode = com.example.model.AnalysisMode.fromName(prefs[Keys.ANALYSIS_MODE]),
            scannerUniverse = ScannerUniverse.fromName(prefs[Keys.SCANNER_UNIVERSE]),
            autoScanEnabled = prefs[Keys.AUTO_SCAN_ENABLED] ?: true,
            scanIntervalSeconds = prefs[Keys.SCAN_INTERVAL_SEC] ?: 20,
            minConfidencePct = prefs[Keys.MIN_CONFIDENCE_PCT] ?: 55,
            highAccuracyScoreThreshold = prefs[Keys.HA_SCORE_THRESHOLD] ?: 80,
            minNetRiskRewardRatio = prefs[Keys.MIN_NET_RR] ?: 1.5,
            takerFeeRatePct = prefs[Keys.TAKER_FEE_PCT] ?: 0.05,
            slippagePct = prefs[Keys.SLIPPAGE_PCT] ?: 0.03,
            estimatedFundingCostPct = prefs[Keys.FUNDING_COST_PCT] ?: 0.01,
            signalCooldownMinutes = prefs[Keys.HA_COOLDOWN_MIN] ?: 30,
            signalExpirationBars = prefs[Keys.HA_EXPIRATION_BARS] ?: 4,
            backtestMaxHoldHours = prefs[Keys.BACKTEST_MAX_HOLD_HOURS] ?: 24,
            accountEquityUsd = prefs[Keys.ACCOUNT_EQUITY_USD] ?: 2500.0,
            riskPerTradePct = prefs[Keys.RISK_PER_TRADE_PCT] ?: 1.5,
            leverage = prefs[Keys.LEVERAGE] ?: 10,
            atrSlMultiplier = prefs[Keys.ATR_SL_MULTIPLIER] ?: 1.5,
            showEma = prefs[Keys.SHOW_EMA] ?: true,
            showBollinger = prefs[Keys.SHOW_BOLLINGER] ?: true,
            showSupportResistance = prefs[Keys.SHOW_SR] ?: true,
            showTradePlan = prefs[Keys.SHOW_TRADE_PLAN] ?: true,
            showVolume = prefs[Keys.SHOW_VOLUME] ?: true,
            showElliottWave = prefs[Keys.SHOW_ELLIOTT_WAVE] ?: true,
            watchlist = parsedWatchlist.ifEmpty { BotConfig.DEFAULT_WATCHLIST },
            mtfProfile = MtfProfile.fromName(prefs[Keys.MTF_PROFILE]),
            mtfMainTrendTimeframe = Timeframe.fromCode(prefs[Keys.MTF_MAIN_TREND_TF] ?: Timeframe.H1.code),
            mtfStructureTimeframe = Timeframe.fromCode(prefs[Keys.MTF_STRUCTURE_TF] ?: Timeframe.M15.code),
            mtfEntryTimeframe = Timeframe.fromCode(prefs[Keys.MTF_ENTRY_TF] ?: Timeframe.M5.code),
            mtfOptionalTimingEnabled = prefs[Keys.MTF_OPTIONAL_TIMING_ENABLED] ?: false,
            mtfTimingTimeframe = Timeframe.fromCode(prefs[Keys.MTF_TIMING_TF] ?: Timeframe.M1.code),
            smartRiskManagementEnabled = prefs[Keys.SMART_RISK_ENABLED] ?: true,
            autoBreakEvenEnabled = prefs[Keys.AUTO_BREAK_EVEN_ENABLED] ?: true,
            breakEvenTriggerR = prefs[Keys.BREAK_EVEN_TRIGGER_R] ?: 1.0,
            trailingSlEnabled = prefs[Keys.TRAILING_SL_ENABLED] ?: true,
            trailingSlAtrMultiplier = prefs[Keys.TRAILING_SL_ATR_MULTIPLIER] ?: 2.0,
            profitLockFloorEnabled = prefs[Keys.PROFIT_LOCK_FLOOR_ENABLED] ?: true,
            profitLockTriggerR = prefs[Keys.PROFIT_LOCK_TRIGGER_R] ?: 1.5,
            profitLockFloorPct = prefs[Keys.PROFIT_LOCK_FLOOR_PCT] ?: 50.0,
            trailingStopType = prefs[Keys.TRAILING_STOP_TYPE]?.let { runCatching { com.example.model.TrailingStopType.valueOf(it) }.getOrNull() } ?: com.example.model.TrailingStopType.ATR_AND_SWING,
            partialTpEnabled = prefs[Keys.PARTIAL_TP_ENABLED] ?: true,
            tp1AllocationPct = prefs[Keys.TP1_ALLOCATION_PCT] ?: 40.0,
            tp2AllocationPct = prefs[Keys.TP2_ALLOCATION_PCT] ?: 40.0,
            tp3AllocationPct = prefs[Keys.TP3_ALLOCATION_PCT] ?: 20.0,
            exchangeType = exType,
            exchangeApiKey = activeApiKey,
            exchangeApiSecret = activeApiSecret,
            autoTradingEnabled = false,
            autoTradingTestnet = prefs[Keys.AUTO_TRADING_TESTNET] ?: true
        )
    }

    private fun parseAlertPrefs(prefs: Preferences): AlertPreferences = AlertPreferences(
        notificationsEnabled = prefs[Keys.NOTIFICATIONS_ENABLED] ?: true,
        autoWatchlistAlerts = prefs[Keys.AUTO_WATCHLIST_ALERTS] ?: true,
        strongSignalsOnly = prefs[Keys.STRONG_SIGNALS_ONLY] ?: false,
        cooldownMinutes = prefs[Keys.ALERT_COOLDOWN_MIN] ?: 15,
        backgroundMonitorActive = prefs[Keys.BACKGROUND_MONITOR_ACTIVE] ?: false
    )

    suspend fun updateConfig(transform: (BotConfig) -> BotConfig) {
        context.botDataStore.edit { prefs ->
            val current = parseConfig(prefs)
            val updated = transform(current)
            prefs[Keys.SELECTED_SYMBOL] = updated.selectedSymbol
            prefs[Keys.TIMEFRAME] = updated.timeframe.code
            prefs[Keys.ANALYSIS_MODE] = updated.analysisMode.name
            prefs[Keys.SCANNER_UNIVERSE] = updated.scannerUniverse.name
            prefs[Keys.AUTO_SCAN_ENABLED] = updated.autoScanEnabled
            prefs[Keys.SCAN_INTERVAL_SEC] = updated.scanIntervalSeconds
            prefs[Keys.MIN_CONFIDENCE_PCT] = updated.minConfidencePct
            prefs[Keys.HA_SCORE_THRESHOLD] = updated.highAccuracyScoreThreshold
            prefs[Keys.MIN_NET_RR] = updated.minNetRiskRewardRatio
            prefs[Keys.TAKER_FEE_PCT] = updated.takerFeeRatePct
            prefs[Keys.SLIPPAGE_PCT] = updated.slippagePct
            prefs[Keys.FUNDING_COST_PCT] = updated.estimatedFundingCostPct
            prefs[Keys.HA_COOLDOWN_MIN] = updated.signalCooldownMinutes
            prefs[Keys.HA_EXPIRATION_BARS] = updated.signalExpirationBars
            prefs[Keys.BACKTEST_MAX_HOLD_HOURS] = updated.backtestMaxHoldHours
            prefs[Keys.ACCOUNT_EQUITY_USD] = updated.accountEquityUsd
            prefs[Keys.RISK_PER_TRADE_PCT] = updated.riskPerTradePct
            prefs[Keys.LEVERAGE] = updated.leverage
            prefs[Keys.ATR_SL_MULTIPLIER] = updated.atrSlMultiplier
            prefs[Keys.SHOW_EMA] = updated.showEma
            prefs[Keys.SHOW_BOLLINGER] = updated.showBollinger
            prefs[Keys.SHOW_SR] = updated.showSupportResistance
            prefs[Keys.SHOW_TRADE_PLAN] = updated.showTradePlan
            prefs[Keys.SHOW_VOLUME] = updated.showVolume
            prefs[Keys.SHOW_ELLIOTT_WAVE] = updated.showElliottWave
            prefs[Keys.WATCHLIST] = updated.watchlist.joinToString(",")
            prefs[Keys.MTF_PROFILE] = updated.mtfProfile.name
            prefs[Keys.MTF_MAIN_TREND_TF] = updated.mtfMainTrendTimeframe.code
            prefs[Keys.MTF_STRUCTURE_TF] = updated.mtfStructureTimeframe.code
            prefs[Keys.MTF_ENTRY_TF] = updated.mtfEntryTimeframe.code
            prefs[Keys.MTF_OPTIONAL_TIMING_ENABLED] = updated.mtfOptionalTimingEnabled
            prefs[Keys.MTF_TIMING_TF] = updated.mtfTimingTimeframe.code
            prefs[Keys.SMART_RISK_ENABLED] = updated.smartRiskManagementEnabled
            prefs[Keys.AUTO_BREAK_EVEN_ENABLED] = updated.autoBreakEvenEnabled
            prefs[Keys.BREAK_EVEN_TRIGGER_R] = updated.breakEvenTriggerR
            prefs[Keys.TRAILING_SL_ENABLED] = updated.trailingSlEnabled
            prefs[Keys.TRAILING_SL_ATR_MULTIPLIER] = updated.trailingSlAtrMultiplier
            prefs[Keys.PROFIT_LOCK_FLOOR_ENABLED] = updated.profitLockFloorEnabled
            prefs[Keys.PROFIT_LOCK_TRIGGER_R] = updated.profitLockTriggerR
            prefs[Keys.PROFIT_LOCK_FLOOR_PCT] = updated.profitLockFloorPct
            prefs[Keys.TRAILING_STOP_TYPE] = updated.trailingStopType.name
            prefs[Keys.PARTIAL_TP_ENABLED] = updated.partialTpEnabled
            prefs[Keys.TP1_ALLOCATION_PCT] = updated.tp1AllocationPct
            prefs[Keys.TP2_ALLOCATION_PCT] = updated.tp2AllocationPct
            prefs[Keys.TP3_ALLOCATION_PCT] = updated.tp3AllocationPct
            val cleanKey = updated.exchangeApiKey.trim()
            val cleanSecret = updated.exchangeApiSecret.trim()
            prefs[Keys.EXCHANGE_TYPE] = updated.exchangeType
            prefs[Keys.EXCHANGE_API_KEY] = cleanKey
            prefs[Keys.EXCHANGE_API_SECRET] = cleanSecret
            when (updated.exchangeType) {
                "BYBIT_DEMO" -> {
                    prefs[Keys.EXCHANGE_API_KEY_BYBIT_DEMO] = cleanKey
                    prefs[Keys.EXCHANGE_API_SECRET_BYBIT_DEMO] = cleanSecret
                }
                "BYBIT_TESTNET" -> {
                    prefs[Keys.EXCHANGE_API_KEY_BYBIT_TESTNET] = cleanKey
                    prefs[Keys.EXCHANGE_API_SECRET_BYBIT_TESTNET] = cleanSecret
                }
                "BYBIT_LIVE" -> {
                    prefs[Keys.EXCHANGE_API_KEY_BYBIT_LIVE] = cleanKey
                    prefs[Keys.EXCHANGE_API_SECRET_BYBIT_LIVE] = cleanSecret
                }
                "BINANCE_DEMO" -> {
                    prefs[Keys.EXCHANGE_API_KEY_BINANCE_DEMO] = cleanKey
                    prefs[Keys.EXCHANGE_API_SECRET_BINANCE_DEMO] = cleanSecret
                }
                "BINANCE_TESTNET" -> {
                    prefs[Keys.EXCHANGE_API_KEY_BINANCE_TESTNET] = cleanKey
                    prefs[Keys.EXCHANGE_API_SECRET_BINANCE_TESTNET] = cleanSecret
                }
                "BINANCE_LIVE" -> {
                    prefs[Keys.EXCHANGE_API_KEY_BINANCE_LIVE] = cleanKey
                    prefs[Keys.EXCHANGE_API_SECRET_BINANCE_LIVE] = cleanSecret
                }
            }
            prefs[Keys.AUTO_TRADING_ENABLED] = updated.autoTradingEnabled
            prefs[Keys.AUTO_TRADING_TESTNET] = updated.autoTradingTestnet
        }
    }

    suspend fun clearExchangeCredentials(exchangeType: String) {
        context.botDataStore.edit { prefs ->
            prefs[Keys.EXCHANGE_API_KEY] = ""
            prefs[Keys.EXCHANGE_API_SECRET] = ""
            when (exchangeType) {
                "BYBIT_DEMO" -> {
                    prefs[Keys.EXCHANGE_API_KEY_BYBIT_DEMO] = ""
                    prefs[Keys.EXCHANGE_API_SECRET_BYBIT_DEMO] = ""
                }
                "BYBIT_TESTNET" -> {
                    prefs[Keys.EXCHANGE_API_KEY_BYBIT_TESTNET] = ""
                    prefs[Keys.EXCHANGE_API_SECRET_BYBIT_TESTNET] = ""
                }
                "BYBIT_LIVE" -> {
                    prefs[Keys.EXCHANGE_API_KEY_BYBIT_LIVE] = ""
                    prefs[Keys.EXCHANGE_API_SECRET_BYBIT_LIVE] = ""
                }
                "BINANCE_DEMO" -> {
                    prefs[Keys.EXCHANGE_API_KEY_BINANCE_DEMO] = ""
                    prefs[Keys.EXCHANGE_API_SECRET_BINANCE_DEMO] = ""
                }
                "BINANCE_TESTNET" -> {
                    prefs[Keys.EXCHANGE_API_KEY_BINANCE_TESTNET] = ""
                    prefs[Keys.EXCHANGE_API_SECRET_BINANCE_TESTNET] = ""
                }
                "BINANCE_LIVE" -> {
                    prefs[Keys.EXCHANGE_API_KEY_BINANCE_LIVE] = ""
                    prefs[Keys.EXCHANGE_API_SECRET_BINANCE_LIVE] = ""
                }
            }
        }
    }

    suspend fun updateAlertPreferences(transform: (AlertPreferences) -> AlertPreferences) {
        context.botDataStore.edit { prefs ->
            val updated = transform(parseAlertPrefs(prefs))
            prefs[Keys.NOTIFICATIONS_ENABLED] = updated.notificationsEnabled
            prefs[Keys.AUTO_WATCHLIST_ALERTS] = updated.autoWatchlistAlerts
            prefs[Keys.STRONG_SIGNALS_ONLY] = updated.strongSignalsOnly
            prefs[Keys.ALERT_COOLDOWN_MIN] = updated.cooldownMinutes
            prefs[Keys.BACKGROUND_MONITOR_ACTIVE] = updated.backgroundMonitorActive
        }
    }

    suspend fun updateAlertRules(transform: (List<SignalAlertRule>) -> List<SignalAlertRule>) {
        context.botDataStore.edit { prefs ->
            val raw = prefs[Keys.ALERT_RULES_JSON]
            val current = if (raw.isNullOrBlank()) emptyList()
            else runCatching { rulesAdapter.fromJson(raw) }.getOrNull().orEmpty()
            val updated = transform(current)
            prefs[Keys.ALERT_RULES_JSON] = rulesAdapter.toJson(updated)
        }
    }

    suspend fun appendTriggeredAlerts(newEvents: List<TriggeredAlertEvent>) {
        appendTriggeredAlertsReturningAdded(newEvents)
    }

    suspend fun appendTriggeredAlertsReturningAdded(newEvents: List<TriggeredAlertEvent>): List<TriggeredAlertEvent> {
        val maxAgeMillis = 24L * 60L * 60L * 1000L
        val now = System.currentTimeMillis()
        if (newEvents.isEmpty()) return emptyList()
        var addedList: List<TriggeredAlertEvent> = emptyList()
        context.botDataStore.edit { prefs ->
            val raw = prefs[Keys.TRIGGERED_ALERTS_JSON]
            val current = if (raw.isNullOrBlank()) emptyList()
            else runCatching { eventsAdapter.fromJson(raw) }.getOrNull().orEmpty()

            val validCurrent = current.filter { (now - it.triggeredAtMillis) <= maxAgeMillis }

            val existingKeys = validCurrent.flatMap { e ->
                listOfNotNull(e.id, e.signalId?.let { "sig:$it" })
            }.toHashSet()

            val incomingFiltered = newEvents
                .filter { (now - it.triggeredAtMillis) <= maxAgeMillis }
                .distinctBy { it.signalId?.let { sid -> "sig:$sid" } ?: it.id }
                .filter { e ->
                    val idPresent = e.id in existingKeys
                    val sigPresent = e.signalId?.let { "sig:$it" in existingKeys } == true
                    !idPresent && !sigPresent
                }
            addedList = incomingFiltered

            val combined = (incomingFiltered + validCurrent)
                .sortedByDescending { it.triggeredAtMillis }
            prefs[Keys.TRIGGERED_ALERTS_JSON] = eventsAdapter.toJson(combined)
        }
        return addedList
    }

    suspend fun clearTriggeredAlerts() {
        context.botDataStore.edit { prefs ->
            prefs[Keys.TRIGGERED_ALERTS_JSON] = "[]"
        }
    }

    suspend fun saveCooldowns(cooldowns: Map<String, Long>) {
        context.botDataStore.edit { prefs ->
            prefs[Keys.ALERT_COOLDOWNS_JSON] = cooldownsAdapter.toJson(cooldowns)
        }
    }

    suspend fun getCloudSyncCursor(): CloudSyncCursor? = getCloudSyncCursorForEngine("ATLAS")

    suspend fun saveCloudSyncCursor(cursor: CloudSyncCursor) = saveCloudSyncCursorForEngine("ATLAS", cursor)

    suspend fun getCloudSyncCursorForEngine(engineId: String): CloudSyncCursor? {
        val norm = when (engineId.trim().uppercase()) {
            "ORION" -> "ORION"
            "TRITON" -> "TRITON"
            else -> "ATLAS"
        }
        val prefs = context.botDataStore.data.first()
        val createdKey = when (norm) {
            "ORION" -> androidx.datastore.preferences.core.stringPreferencesKey("cloud_sync_last_created_at_orion")
            "TRITON" -> androidx.datastore.preferences.core.stringPreferencesKey("cloud_sync_last_created_at_triton")
            else -> Keys.CLOUD_SYNC_LAST_CREATED_AT
        }
        val signalKey = when (norm) {
            "ORION" -> androidx.datastore.preferences.core.stringPreferencesKey("cloud_sync_last_signal_id_orion")
            "TRITON" -> androidx.datastore.preferences.core.stringPreferencesKey("cloud_sync_last_signal_id_triton")
            else -> Keys.CLOUD_SYNC_LAST_SIGNAL_ID
        }
        val createdAt = prefs[createdKey]?.takeIf { it.isNotBlank() } ?: return null
        val signalId = prefs[signalKey]?.takeIf { it.isNotBlank() } ?: return null
        return CloudSyncCursor(lastCreatedAt = createdAt, lastSignalId = signalId)
    }

    suspend fun saveCloudSyncCursorForEngine(engineId: String, cursor: CloudSyncCursor) {
        val norm = when (engineId.trim().uppercase()) {
            "ORION" -> "ORION"
            "TRITON" -> "TRITON"
            else -> "ATLAS"
        }
        val createdKey = when (norm) {
            "ORION" -> androidx.datastore.preferences.core.stringPreferencesKey("cloud_sync_last_created_at_orion")
            "TRITON" -> androidx.datastore.preferences.core.stringPreferencesKey("cloud_sync_last_created_at_triton")
            else -> Keys.CLOUD_SYNC_LAST_CREATED_AT
        }
        val signalKey = when (norm) {
            "ORION" -> androidx.datastore.preferences.core.stringPreferencesKey("cloud_sync_last_signal_id_orion")
            "TRITON" -> androidx.datastore.preferences.core.stringPreferencesKey("cloud_sync_last_signal_id_triton")
            else -> Keys.CLOUD_SYNC_LAST_SIGNAL_ID
        }
        context.botDataStore.edit { prefs ->
            prefs[createdKey] = cursor.lastCreatedAt
            prefs[signalKey] = cursor.lastSignalId
        }
    }

    suspend fun getCloudSignalsCacheSnapshot(): List<CloudTradingSignalDto> = cloudSignalsCacheFlow.first()

    suspend fun mergeAndSaveCloudSignalsCache(incoming: List<CloudTradingSignalDto>): List<CloudTradingSignalDto> {
        val maxAgeMillis = 7L * 24L * 60L * 60L * 1000L // Retain archive for 7 days
        val now = System.currentTimeMillis()
        var mergedResult: List<CloudTradingSignalDto> = emptyList()
        context.botDataStore.edit { prefs ->
            val raw = prefs[Keys.CLOUD_SIGNALS_CACHE_JSON]
            val existing = if (raw.isNullOrBlank()) emptyList()
            else runCatching { cloudSignalsAdapter.fromJson(raw) }.getOrNull().orEmpty()

            val validExisting = existing.filter { item ->
                val t = if (item.candleConfirmationTimeMs > 0L) item.candleConfirmationTimeMs else now
                (now - t) <= maxAgeMillis
            }
            val validIncoming = incoming.filter { item ->
                val t = if (item.candleConfirmationTimeMs > 0L) item.candleConfirmationTimeMs else now
                (now - t) <= maxAgeMillis
            }

            val byId = LinkedHashMap<String, CloudTradingSignalDto>()
            for (item in validExisting) {
                byId[item.signalId] = item
            }
            for (item in validIncoming) {
                val prev = byId[item.signalId]
                // Merge lifecycle state and preserve outbox states
                val resolvedLifecycle = item.lifecycleStatus?.takeIf { it.isNotBlank() } ?: prev?.lifecycleStatus ?: "ACTIVE"
                val mergedItem = item.copy(lifecycleStatus = resolvedLifecycle)

                byId[item.signalId] = if (prev != null && mergedItem.outboxEventId == null && prev.outboxEventId != null) {
                    mergedItem.copy(outboxEventId = prev.outboxEventId, outboxStatus = prev.outboxStatus)
                } else {
                    mergedItem
                }
            }
            val sorted = byId.values.sortedWith(
                compareByDescending<CloudTradingSignalDto> { it.isLiveActive(now) }
                    .thenByDescending { it.candleConfirmationTimeMs }
                    .thenByDescending { it.createdAt }
            )
            mergedResult = sorted
            prefs[Keys.CLOUD_SIGNALS_CACHE_JSON] = cloudSignalsAdapter.toJson(sorted)
        }
        return mergedResult
    }

    suspend fun saveCloudHealthCache(health: CloudScannerHealthSummaryDto) {
        context.botDataStore.edit { prefs ->
            prefs[Keys.CLOUD_HEALTH_CACHE_JSON] = cloudHealthAdapter.toJson(health)
        }
    }

    suspend fun getCloudHealthCacheSnapshot(): CloudScannerHealthSummaryDto? = cloudHealthCacheFlow.first()

    suspend fun getPendingOutboxAcksSnapshot(): List<PendingOutboxAck> {
        val raw = context.botDataStore.data.first()[Keys.PENDING_OUTBOX_ACKS_JSON]
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { pendingAcksAdapter.fromJson(raw) }.getOrNull().orEmpty()
    }

    suspend fun enqueuePendingOutboxAcks(acks: List<PendingOutboxAck>) {
        if (acks.isEmpty()) return
        context.botDataStore.edit { prefs ->
            val raw = prefs[Keys.PENDING_OUTBOX_ACKS_JSON]
            val current = if (raw.isNullOrBlank()) emptyList()
            else runCatching { pendingAcksAdapter.fromJson(raw) }.getOrNull().orEmpty()
            val byEvent = LinkedHashMap<String, PendingOutboxAck>()
            current.forEach { byEvent[it.eventId] = it }
            acks.forEach { incoming ->
                val prev = byEvent[incoming.eventId]
                if (prev == null || incoming.status == "ACKNOWLEDGED") {
                    byEvent[incoming.eventId] = incoming
                }
            }
            prefs[Keys.PENDING_OUTBOX_ACKS_JSON] = pendingAcksAdapter.toJson(byEvent.values.toList())
        }
    }

    suspend fun removePendingOutboxAcks(eventIds: Set<String>) {
        if (eventIds.isEmpty()) return
        context.botDataStore.edit { prefs ->
            val raw = prefs[Keys.PENDING_OUTBOX_ACKS_JSON]
            val current = if (raw.isNullOrBlank()) emptyList()
            else runCatching { pendingAcksAdapter.fromJson(raw) }.getOrNull().orEmpty()
            val remaining = current.filterNot { it.eventId in eventIds }
            prefs[Keys.PENDING_OUTBOX_ACKS_JSON] = pendingAcksAdapter.toJson(remaining)
        }
    }

    suspend fun getNotifiedSignalIdsSnapshot(nowMillis: Long = System.currentTimeMillis()): Set<String> {
        val maxAgeMillis = 24L * 60L * 60L * 1000L
        val raw = context.botDataStore.data.first()[Keys.NOTIFIED_SIGNAL_IDS_JSON]
        if (raw.isNullOrBlank()) return emptySet()
        val map = runCatching { cooldownsAdapter.fromJson(raw) }.getOrNull().orEmpty()
        return map.filterValues { (nowMillis - it) <= maxAgeMillis }.keys
    }

    suspend fun markSignalsNotified(signalIds: Collection<String>, nowMillis: Long = System.currentTimeMillis()) {
        val cleanIds = signalIds.map { it.trim() }.filter { it.isNotBlank() }
        if (cleanIds.isEmpty()) return
        val maxAgeMillis = 24L * 60L * 60L * 1000L
        context.botDataStore.edit { prefs ->
            val raw = prefs[Keys.NOTIFIED_SIGNAL_IDS_JSON]
            val current = if (raw.isNullOrBlank()) emptyMap()
            else runCatching { cooldownsAdapter.fromJson(raw) }.getOrNull().orEmpty()
            val valid = current
                .filterValues { (nowMillis - it) <= maxAgeMillis }
                .toMutableMap()
            cleanIds.forEach { id -> valid[id] = nowMillis }
            val trimmed = if (valid.size > 500) {
                valid.entries.sortedByDescending { it.value }.take(500).associate { it.key to it.value }
            } else {
                valid
            }
            prefs[Keys.NOTIFIED_SIGNAL_IDS_JSON] = cooldownsAdapter.toJson(trimmed)
        }
    }

    suspend fun getNotifiedEventKeysSnapshot(nowMillis: Long = System.currentTimeMillis()): Set<String> {
        val maxAgeMillis = 24L * 60L * 60L * 1000L
        val raw = context.botDataStore.data.first()[Keys.NOTIFIED_EVENT_KEYS_JSON]
        if (raw.isNullOrBlank()) return emptySet()
        val map = runCatching { cooldownsAdapter.fromJson(raw) }.getOrNull().orEmpty()
        return map.filterValues { (nowMillis - it) <= maxAgeMillis }.keys
    }

    suspend fun markSignalEventsNotified(eventKeys: Collection<String>, nowMillis: Long = System.currentTimeMillis()) {
        val cleanKeys = eventKeys.map { it.trim() }.filter { it.isNotBlank() }
        if (cleanKeys.isEmpty()) return
        val maxAgeMillis = 24L * 60L * 60L * 1000L
        context.botDataStore.edit { prefs ->
            val raw = prefs[Keys.NOTIFIED_EVENT_KEYS_JSON]
            val current = if (raw.isNullOrBlank()) emptyMap()
            else runCatching { cooldownsAdapter.fromJson(raw) }.getOrNull().orEmpty()
            val valid = current
                .filterValues { (nowMillis - it) <= maxAgeMillis }
                .toMutableMap()
            cleanKeys.forEach { key -> valid[key] = nowMillis }
            val trimmed = if (valid.size > 1000) {
                valid.entries.sortedByDescending { it.value }.take(1000).associate { it.key to it.value }
            } else {
                valid
            }
            prefs[Keys.NOTIFIED_EVENT_KEYS_JSON] = cooldownsAdapter.toJson(trimmed)
        }
    }

    suspend fun getConfigSnapshot(): BotConfig = configFlow.first()

    suspend fun getAlertPreferencesSnapshot(): AlertPreferences = alertPreferencesFlow.first()

    suspend fun getAlertRulesSnapshot(): List<SignalAlertRule> = alertRulesFlow.first()

    suspend fun getTriggeredAlertsSnapshot(): List<TriggeredAlertEvent> = triggeredAlertsFlow.first()

    suspend fun getCooldownsSnapshot(): Map<String, Long> = cooldownsFlow.first()

    suspend fun getTradeNotificationPreferencesSnapshot(): TradeNotificationPreferences =
        tradeNotificationPrefsFlow.first()

    suspend fun updateTradeNotificationPreferences(
        transform: (TradeNotificationPreferences) -> TradeNotificationPreferences
    ) {
        context.botDataStore.edit { prefs ->
            val raw = prefs[Keys.TRADE_NOTIF_PREFS_JSON]
            val current = if (raw.isNullOrBlank()) TradeNotificationPreferences()
            else runCatching { tradeNotifPrefsAdapter.fromJson(raw) }.getOrNull() ?: TradeNotificationPreferences()
            val updated = transform(current)
            prefs[Keys.TRADE_NOTIF_PREFS_JSON] = tradeNotifPrefsAdapter.toJson(updated)
        }
    }

    suspend fun restoreTradeNotificationPreferences(updated: TradeNotificationPreferences) {
        context.botDataStore.edit { prefs ->
            prefs[Keys.TRADE_NOTIF_PREFS_JSON] = tradeNotifPrefsAdapter.toJson(updated)
        }
    }

    suspend fun restoreSnapshot(
        config: BotConfig,
        alertPreferences: AlertPreferences,
        alertRules: List<SignalAlertRule>,
        triggeredAlerts: List<TriggeredAlertEvent>,
        cooldowns: Map<String, Long>
    ) {
        context.botDataStore.edit { prefs ->
            prefs[Keys.SELECTED_SYMBOL] = config.selectedSymbol
            prefs[Keys.TIMEFRAME] = config.timeframe.code
            prefs[Keys.ANALYSIS_MODE] = config.analysisMode.name
            prefs[Keys.SCANNER_UNIVERSE] = config.scannerUniverse.name
            prefs[Keys.AUTO_SCAN_ENABLED] = config.autoScanEnabled
            prefs[Keys.SCAN_INTERVAL_SEC] = config.scanIntervalSeconds
            prefs[Keys.MIN_CONFIDENCE_PCT] = config.minConfidencePct
            prefs[Keys.HA_SCORE_THRESHOLD] = config.highAccuracyScoreThreshold
            prefs[Keys.MIN_NET_RR] = config.minNetRiskRewardRatio
            prefs[Keys.TAKER_FEE_PCT] = config.takerFeeRatePct
            prefs[Keys.SLIPPAGE_PCT] = config.slippagePct
            prefs[Keys.FUNDING_COST_PCT] = config.estimatedFundingCostPct
            prefs[Keys.HA_COOLDOWN_MIN] = config.signalCooldownMinutes
            prefs[Keys.HA_EXPIRATION_BARS] = config.signalExpirationBars
            prefs[Keys.BACKTEST_MAX_HOLD_HOURS] = config.backtestMaxHoldHours
            prefs[Keys.ACCOUNT_EQUITY_USD] = config.accountEquityUsd
            prefs[Keys.RISK_PER_TRADE_PCT] = config.riskPerTradePct
            prefs[Keys.LEVERAGE] = config.leverage
            prefs[Keys.ATR_SL_MULTIPLIER] = config.atrSlMultiplier
            prefs[Keys.SHOW_EMA] = config.showEma
            prefs[Keys.SHOW_BOLLINGER] = config.showBollinger
            prefs[Keys.SHOW_SR] = config.showSupportResistance
            prefs[Keys.SHOW_TRADE_PLAN] = config.showTradePlan
            prefs[Keys.SHOW_VOLUME] = config.showVolume
            prefs[Keys.SHOW_ELLIOTT_WAVE] = config.showElliottWave
            prefs[Keys.WATCHLIST] = config.watchlist.joinToString(",")
            prefs[Keys.MTF_PROFILE] = config.mtfProfile.name
            prefs[Keys.MTF_MAIN_TREND_TF] = config.mtfMainTrendTimeframe.code
            prefs[Keys.MTF_STRUCTURE_TF] = config.mtfStructureTimeframe.code
            prefs[Keys.MTF_ENTRY_TF] = config.mtfEntryTimeframe.code
            prefs[Keys.MTF_OPTIONAL_TIMING_ENABLED] = config.mtfOptionalTimingEnabled
            prefs[Keys.MTF_TIMING_TF] = config.mtfTimingTimeframe.code
            prefs[Keys.SMART_RISK_ENABLED] = config.smartRiskManagementEnabled
            prefs[Keys.AUTO_BREAK_EVEN_ENABLED] = config.autoBreakEvenEnabled
            prefs[Keys.BREAK_EVEN_TRIGGER_R] = config.breakEvenTriggerR
            prefs[Keys.TRAILING_SL_ENABLED] = config.trailingSlEnabled
            prefs[Keys.TRAILING_SL_ATR_MULTIPLIER] = config.trailingSlAtrMultiplier
            prefs[Keys.PROFIT_LOCK_FLOOR_ENABLED] = config.profitLockFloorEnabled
            prefs[Keys.PROFIT_LOCK_TRIGGER_R] = config.profitLockTriggerR
            prefs[Keys.PROFIT_LOCK_FLOOR_PCT] = config.profitLockFloorPct
            prefs[Keys.TRAILING_STOP_TYPE] = config.trailingStopType.name
            prefs[Keys.PARTIAL_TP_ENABLED] = config.partialTpEnabled
            prefs[Keys.TP1_ALLOCATION_PCT] = config.tp1AllocationPct
            prefs[Keys.TP2_ALLOCATION_PCT] = config.tp2AllocationPct
            prefs[Keys.TP3_ALLOCATION_PCT] = config.tp3AllocationPct
            prefs[Keys.EXCHANGE_TYPE] = config.exchangeType
            prefs[Keys.EXCHANGE_API_KEY] = config.exchangeApiKey
            prefs[Keys.EXCHANGE_API_SECRET] = config.exchangeApiSecret
            prefs[Keys.AUTO_TRADING_ENABLED] = config.autoTradingEnabled
            prefs[Keys.AUTO_TRADING_TESTNET] = config.autoTradingTestnet

            prefs[Keys.NOTIFICATIONS_ENABLED] = alertPreferences.notificationsEnabled
            prefs[Keys.AUTO_WATCHLIST_ALERTS] = alertPreferences.autoWatchlistAlerts
            prefs[Keys.STRONG_SIGNALS_ONLY] = alertPreferences.strongSignalsOnly
            prefs[Keys.ALERT_COOLDOWN_MIN] = alertPreferences.cooldownMinutes
            prefs[Keys.BACKGROUND_MONITOR_ACTIVE] = alertPreferences.backgroundMonitorActive

            prefs[Keys.ALERT_RULES_JSON] = rulesAdapter.toJson(alertRules)
            prefs[Keys.TRIGGERED_ALERTS_JSON] = eventsAdapter.toJson(triggeredAlerts)
            prefs[Keys.ALERT_COOLDOWNS_JSON] = cooldownsAdapter.toJson(cooldowns)
        }
    }
}
