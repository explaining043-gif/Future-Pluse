package com.example.model

enum class Timeframe(val code: String, val label: String, val durationMillis: Long) {
    M1("1m", "1m", 60_000L),
    M5("5m", "5m", 5 * 60_000L),
    M15("15m", "15m", 15 * 60_000L),
    H1("1h", "1H", 60 * 60_000L),
    H4("4h", "4H", 4 * 60 * 60_000L),
    D1("1d", "1D", 24 * 60 * 60_000L);

    companion object {
        fun fromCode(code: String): Timeframe =
            entries.firstOrNull { it.code == code } ?: M15
    }
}

enum class AnalysisMode(val label: String, val shortLabel: String) {
    HIGH_ACCURACY("High Accuracy Mode", "HIGH ACC"),
    STANDARD("Standard Heuristic Mode", "STANDARD");

    companion object {
        fun fromName(name: String?): AnalysisMode =
            entries.firstOrNull { it.name == name } ?: HIGH_ACCURACY
    }
}

enum class MarketFeedSource(val displayLabel: String) {
    BINANCE_FUTURES("LIVE • BINANCE FUTURES"),
    BINANCE_VISION_MIRROR("SPOT FALLBACK • FUTURES DISABLED")
}

enum class FuturesDataOrigin(val label: String) {
    BINANCE_FUTURES_PRIMARY("Binance USD-M Futures (fapi)"),
    BINANCE_FUTURES_FAILOVER("Binance USD-M Futures (www gateway)"),
    BINANCE_VISION_MIRROR("Spot Mirror Fallback (data-api)")
}

data class ApiRequestLog(
    val endpoint: String,
    val httpStatusCode: Int?,
    val errorMessage: String?,
    val requestTimestampMillis: Long,
    val retryAttempt: Int,
    val dataSource: FuturesDataOrigin,
    val latencyMillis: Long,
    val succeeded: Boolean
)

data class FeedDiagnosticsState(
    val activeFeedSource: MarketFeedSource = MarketFeedSource.BINANCE_FUTURES,
    val activeOrigin: FuturesDataOrigin = FuturesDataOrigin.BINANCE_FUTURES_PRIMARY,
    val lastErrorMessage: String? = null,
    val lastHttpStatusCode: Int? = null,
    val lastSuccessfulFuturesMillis: Long? = null,
    val serverTimeOffsetMillis: Long = 0L,
    val lastTimeSyncMillis: Long? = null,
    val isFeedStale: Boolean = false,
    val recentLogs: List<ApiRequestLog> = emptyList()
)

data class LiveKlineUpdate(
    val symbol: String,
    val timeframeCode: String,
    val candle: Candle,
    val isClosed: Boolean,
    val eventTimeMillis: Long
)

enum class MtfProfile(val label: String) {
    AUTO("Auto (5m Intraday / 15m+ Macro)"),
    INTRADAY_5M("1H -> 15M -> 5M (+opt 1M)"),
    MACRO_15M("1D -> 4H -> 1H -> Entry"),
    SWING_4H_15M("4H -> 1H -> 15M (+opt 5M)");

    companion object {
        fun fromName(name: String?): MtfProfile =
            entries.firstOrNull { it.name == name } ?: AUTO
    }
}

enum class ScannerUniverse(val label: String) {
    WATCHLIST("Watchlist"),
    TOP_30("Top 30 Vol"),
    ALL_PERPS("All Perps");

    companion object {
        fun fromName(name: String?): ScannerUniverse =
            entries.firstOrNull { it.name == name } ?: WATCHLIST
    }
}

data class PerpContractInfo(
    val symbol: String,
    val baseAsset: String,
    val quoteAsset: String,
    val lastPrice: Double = 0.0,
    val priceChangePercent24h: Double = 0.0,
    val quoteVolume24h: Double = 0.0,
    val fundingRate: Double? = null,
    val tickSize: Double = 0.01,
    val stepSize: Double = 0.001,
    val minQty: Double = 0.001
)

data class Candle(
    val openTime: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val closeTime: Long,
    val quoteVolume: Double,
    val trades: Long
) {
    val isBullish: Boolean get() = close >= open
}

data class TickerSnapshot(
    val symbol: String,
    val lastPrice: Double,
    val priceChangePercent24h: Double,
    val high24h: Double,
    val low24h: Double,
    val volume24h: Double,
    val quoteVolume24h: Double,
    val markPrice: Double?,
    val fundingRate: Double?,
    val nextFundingTime: Long?,
    val openInterest: Double?,
    val feedSource: MarketFeedSource
)

data class IndicatorSeries(
    val ema9: List<Double?>,
    val ema21: List<Double?>,
    val ema50: List<Double?>,
    val ema200: List<Double?>,
    val rsi14: List<Double?>,
    val macdLine: List<Double?>,
    val macdSignal: List<Double?>,
    val macdHist: List<Double?>,
    val bbUpper: List<Double?>,
    val bbMiddle: List<Double?>,
    val bbLower: List<Double?>,
    val atr14: List<Double?>,
    val volumeSma20: List<Double?>,
    val ema20: List<Double?> = emptyList()
)

enum class SignalDirection(val label: String, val shortLabel: String) {
    STRONG_LONG("STRONG LONG", "S.LONG"),
    LONG("LONG BIAS", "LONG"),
    NEUTRAL("NEUTRAL / WAIT", "NEUTRAL"),
    SHORT("SHORT BIAS", "SHORT"),
    STRONG_SHORT("STRONG SHORT", "S.SHORT")
}

enum class OscillatorType(val label: String) {
    RSI("RSI (14)"),
    MACD("MACD (12,26,9)")
}

data class AnalysisFactor(
    val title: String,
    val detail: String,
    val impactScore: Int,
    val isBullish: Boolean?
)

data class TradePlan(
    val direction: SignalDirection,
    val entryPrice: Double,
    val stopLoss: Double,
    val takeProfit1: Double,
    val takeProfit2: Double,
    val takeProfit3: Double,
    val riskRewardRatio: Double,
    val atrValue: Double,
    val suggestedPositionNotionalUsd: Double,
    val requiredMarginUsd: Double,
    val estLiquidationDistancePct: Double,
    val grossRiskRewardRatio: Double = riskRewardRatio,
    val netRiskRewardTp1: Double = 0.0
)

data class ChartAnalysis(
    val symbol: String,
    val timeframe: Timeframe,
    val ticker: TickerSnapshot,
    val candles: List<Candle>,
    val indicators: IndicatorSeries,
    val direction: SignalDirection,
    val confluenceScore: Int,
    val confidencePct: Int,
    val latestRsi: Double,
    val latestMacdHist: Double,
    val latestAtr: Double,
    val volumeRatio: Double,
    val bbWidthPct: Double,
    val marketRegime: String,
    val supportLevels: List<Double>,
    val resistanceLevels: List<Double>,
    val tradePlan: TradePlan?,
    val factors: List<AnalysisFactor>,
    val analyzedAtMillis: Long,
    val highAccuracy: HighAccuracyEvaluation? = null,
    val calibratedWinProbabilityPct: Int? = null,
    val calibrationSampleCount: Int = 0,
    val calibrationStatus: String = "Uncalibrated (insufficient sample)",
    val confirmedClosedCandleTimeMillis: Long = candles.lastOrNull()?.closeTime ?: analyzedAtMillis,
    val droppedUnclosedCandle: Boolean = false,
    val feedWarning: String? = null,
    val elliottWave: ElliottWaveAnalysis? = null,
    val historicalIntelligence: HistoricalIntelligenceReport? = null,
    val engineId: String = "ATLAS",
    val engineVersion: String = "v4-adaptive-persistence",
    val configurationVersion: String = "atlas-cfg-1.0.0",
    val selectionRevision: Long = 1L,
    val engineActivationStatus: String = "ACTIVE",
    val cloudDiscrepancyNote: String? = null,
    val isShadowMode: Boolean = false,
    val isDataPending: Boolean = false
)

data class BotConfig(
    val selectedSymbol: String = "BTCUSDT",
    val timeframe: Timeframe = Timeframe.M15,
    val analysisMode: AnalysisMode = AnalysisMode.HIGH_ACCURACY,
    val scannerUniverse: ScannerUniverse = ScannerUniverse.WATCHLIST,
    val autoScanEnabled: Boolean = true,
    val scanIntervalSeconds: Int = 20,
    val minConfidencePct: Int = 55,
    val highAccuracyScoreThreshold: Int = 80,
    val minNetRiskRewardRatio: Double = 1.5,
    val takerFeeRatePct: Double = 0.05,
    val slippagePct: Double = 0.03,
    val estimatedFundingCostPct: Double = 0.01,
    val signalCooldownMinutes: Int = 30,
    val signalExpirationBars: Int = 4,
    val backtestMaxHoldHours: Int = 24,
    val accountEquityUsd: Double = 2500.0,
    val riskPerTradePct: Double = 1.5,
    val leverage: Int = 10,
    val atrSlMultiplier: Double = 1.5,
    val showEma: Boolean = true,
    val showBollinger: Boolean = true,
    val showSupportResistance: Boolean = true,
    val showTradePlan: Boolean = true,
    val showVolume: Boolean = true,
    val showElliottWave: Boolean = true,
    val watchlist: List<String> = DEFAULT_WATCHLIST,
    val mtfProfile: MtfProfile = MtfProfile.AUTO,
    val mtfMainTrendTimeframe: Timeframe = Timeframe.H1,
    val mtfStructureTimeframe: Timeframe = Timeframe.M15,
    val mtfEntryTimeframe: Timeframe = Timeframe.M5,
    val mtfOptionalTimingEnabled: Boolean = false,
    val mtfTimingTimeframe: Timeframe = Timeframe.M1,
    val confirmationWeights: ConfirmationWeights = ConfirmationWeights(),
    val smartRiskManagementEnabled: Boolean = true,
    val autoBreakEvenEnabled: Boolean = true,
    val breakEvenTriggerR: Double = 1.0,
    val trailingSlEnabled: Boolean = true,
    val trailingSlAtrMultiplier: Double = 2.0,
    val profitLockFloorEnabled: Boolean = true,
    val profitLockTriggerR: Double = 1.5,
    val profitLockFloorPct: Double = 50.0,
    val trailingStopType: TrailingStopType = TrailingStopType.ATR_AND_SWING,
    val partialTpEnabled: Boolean = true,
    val tp1AllocationPct: Double = 40.0,
    val tp2AllocationPct: Double = 40.0,
    val tp3AllocationPct: Double = 20.0,
    val exchangeType: String = "BYBIT_DEMO",
    val exchangeApiKey: String = "",
    val exchangeApiSecret: String = "",
    val autoTradingEnabled: Boolean = false,
    val autoTradingTestnet: Boolean = true,
    val enableHistoricalEvidenceModifier: Boolean = true
) {
    companion object {
        val DEFAULT_WATCHLIST = listOf(
            "BTCUSDT",
            "ETHUSDT",
            "SOLUSDT",
            "BNBUSDT",
            "XRPUSDT",
            "DOGEUSDT",
            "AVAXUSDT",
            "LINKUSDT",
            "ADAUSDT",
            "SUIUSDT"
        )
    }
}

enum class ScannerFilter(val label: String) {
    ALL("All"),
    LONGS("Longs"),
    SHORTS("Shorts"),
    HIGH_CONF("High Conf.")
}

enum class ScannerSort(val label: String) {
    CONFIDENCE("Confluence"),
    CHANGE_24H("24h %"),
    VOLUME("Volume")
}

enum class TrailingStopType(val label: String) {
    ATR_ONLY("ATR Only"),
    SWING_STRUCTURE("Swing & Structure"),
    ATR_AND_SWING("ATR + Swing Confluence")
}
