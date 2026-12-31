package com.example.analysis

import com.example.analysis.elliott.ElliottWaveSignalIntegration
import com.example.analysis.elliott.ElliottWaveStructureEngine
import com.example.model.AdaptiveStrategyType
import com.example.model.AnalysisMode
import com.example.model.BotConfig
import com.example.model.BreakoutDirection
import com.example.model.CalibrationBucket
import com.example.model.Candle
import com.example.model.CandlePatternType
import com.example.model.CategoryScore
import com.example.model.DataValidationResult
import com.example.model.ElliottWaveAnalysis
import com.example.model.EntryTriggerType
import com.example.model.FinalSignalOutcome
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracyEvaluation
import com.example.model.HighAccuracySignalState
import com.example.model.HistoricalIntelligenceReport
import com.example.model.InstitutionalAnalysisBundle
import com.example.model.LiquidityAnalysis
import com.example.model.MarketFeedSource
import com.example.model.MarketRegime8
import com.example.model.MarketStructureAnalysis
import com.example.model.MarketStructureState
import com.example.model.MtfProfile
import com.example.model.NetTradePlan
import com.example.model.ObstacleDecision
import com.example.model.PatternDetectionReport
import com.example.model.PatternState
import com.example.model.PersistedReversalStateRecord
import com.example.model.PriceActionSetup
import com.example.model.SignalGateResult
import com.example.model.SignalQuality
import com.example.model.SmartEntryTimingState
import com.example.model.SmartMoneyAnalysis
import com.example.model.SrReactionType
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TimeframeInstitutionalSnapshot
import com.example.model.TimeframeTrendStatus
import com.example.model.TrendBias
import com.example.model.ZoneDirection
import com.example.ui.components.formatPrice
import java.util.Locale
import kotlin.math.abs

object HighAccuracySignalEngine {

    data class MtfTimeframePlan(
        val isIntradayStack: Boolean,
        val macroTimeframe: Timeframe?,
        val mainTrendTimeframe: Timeframe,
        val confirmTimeframe: Timeframe,
        val entryTimeframe: Timeframe,
        val optionalTimingTimeframe: Timeframe?,
        val requiredTimeframes: List<Timeframe>,
        val allTimeframes: List<Timeframe> = (requiredTimeframes + listOfNotNull(optionalTimingTimeframe)).distinct()
    )

    private data class ResolvedMtfStack(
        val isIntradayStack: Boolean,
        val macroTf: Timeframe?,
        val mainTrendTf: Timeframe,
        val confirmTf: Timeframe,
        val entryTf: Timeframe,
        val optionalTimingTf: Timeframe?,
        val roleLabels: Map<Timeframe, String>,
        val requiredTimeframes: List<Timeframe>,
        val allTimeframes: List<Timeframe> = (requiredTimeframes + listOfNotNull(optionalTimingTf)).distinct()
    )

    fun resolveMtfTimeframePlan(
        entryTimeframe: Timeframe,
        candlesByTimeframe: Map<Timeframe, List<Candle>>,
        config: BotConfig
    ): MtfTimeframePlan {
        val stack = resolveMtfStack(entryTimeframe, candlesByTimeframe, config)
        return MtfTimeframePlan(
            isIntradayStack = stack.isIntradayStack,
            macroTimeframe = stack.macroTf,
            mainTrendTimeframe = stack.mainTrendTf,
            confirmTimeframe = stack.confirmTf,
            entryTimeframe = stack.entryTf,
            optionalTimingTimeframe = stack.optionalTimingTf,
            requiredTimeframes = stack.requiredTimeframes,
            allTimeframes = stack.allTimeframes
        )
    }

    private fun resolveMtfStack(
        entryTimeframe: Timeframe,
        candlesByTimeframe: Map<Timeframe, List<Candle>>,
        config: BotConfig
    ): ResolvedMtfStack {
        if (config.mtfProfile == MtfProfile.SWING_4H_15M) {
            val effectiveEntryTf = if (entryTimeframe == Timeframe.M5 || entryTimeframe == Timeframe.M1) {
                Timeframe.M15
            } else {
                entryTimeframe
            }
            val swingTimingTf = if (config.mtfOptionalTimingEnabled) Timeframe.M5 else null
            val roles = linkedMapOf(
                Timeframe.H4 to "Major Trend",
                Timeframe.H1 to "Intermediate Structure",
                effectiveEntryTf to "Setup Execution"
            )
            if (swingTimingTf != null && swingTimingTf != effectiveEntryTf) {
                roles[swingTimingTf] = "Entry Timing (Opt)"
            }
            val required = if (config.mtfOptionalTimingEnabled && swingTimingTf != null) {
                listOfNotNull(Timeframe.H4, Timeframe.H1, effectiveEntryTf, swingTimingTf).distinct()
            } else {
                listOf(Timeframe.H4, Timeframe.H1, effectiveEntryTf).distinct()
            }
            val allTfs = listOfNotNull(Timeframe.H4, Timeframe.H1, effectiveEntryTf, swingTimingTf).distinct()
            return ResolvedMtfStack(
                isIntradayStack = false,
                macroTf = null,
                mainTrendTf = Timeframe.H4,
                confirmTf = Timeframe.H1,
                entryTf = effectiveEntryTf,
                optionalTimingTf = swingTimingTf,
                roleLabels = roles,
                requiredTimeframes = required,
                allTimeframes = allTfs
            )
        }

        val useIntraday = when (config.mtfProfile) {
            MtfProfile.INTRADAY_5M -> true
            MtfProfile.MACRO_15M -> false
            MtfProfile.SWING_4H_15M -> false
            MtfProfile.AUTO -> {
                entryTimeframe == Timeframe.M5 ||
                    entryTimeframe == Timeframe.M1 ||
                    (!candlesByTimeframe.containsKey(Timeframe.D1) &&
                        candlesByTimeframe.containsKey(config.mtfMainTrendTimeframe) &&
                        candlesByTimeframe.containsKey(config.mtfStructureTimeframe) &&
                        candlesByTimeframe.containsKey(config.mtfEntryTimeframe))
            }
        }
        val timingTf = if (config.mtfOptionalTimingEnabled) config.mtfTimingTimeframe else null

        return if (useIntraday) {
            val mainTf = config.mtfMainTrendTimeframe
            val structTf = config.mtfStructureTimeframe
            val effectiveEntryTf = if (config.mtfProfile == MtfProfile.INTRADAY_5M && entryTimeframe == Timeframe.M15) {
                config.mtfEntryTimeframe
            } else {
                entryTimeframe
            }
            val roles = linkedMapOf(
                mainTf to "Main Trend",
                structTf to "Market Structure",
                effectiveEntryTf to "Entry Confirm"
            )
            if (timingTf != null && timingTf != effectiveEntryTf) {
                roles[timingTf] = "Entry Timing (Opt)"
            }
            val required = listOf(mainTf, structTf, effectiveEntryTf).distinct()
            val allTfs = listOfNotNull(mainTf, structTf, effectiveEntryTf, timingTf).distinct()
            ResolvedMtfStack(
                isIntradayStack = true,
                macroTf = null,
                mainTrendTf = mainTf,
                confirmTf = structTf,
                entryTf = effectiveEntryTf,
                optionalTimingTf = timingTf,
                roleLabels = roles,
                requiredTimeframes = required,
                allTimeframes = allTfs
            )
        } else {
            val roles = linkedMapOf(
                Timeframe.D1 to "Macro Context",
                Timeframe.H4 to "Main Trend",
                Timeframe.H1 to "Trend Confirm",
                entryTimeframe to "Entry Setup"
            )
            if (timingTf != null && timingTf != entryTimeframe) {
                roles[timingTf] = "Entry Timing (Opt)"
            }
            val required = listOf(Timeframe.D1, Timeframe.H4, Timeframe.H1, entryTimeframe).distinct()
            val allTfs = listOfNotNull(Timeframe.D1, Timeframe.H4, Timeframe.H1, entryTimeframe, timingTf).distinct()
            ResolvedMtfStack(
                isIntradayStack = false,
                macroTf = Timeframe.D1,
                mainTrendTf = Timeframe.H4,
                confirmTf = Timeframe.H1,
                entryTf = entryTimeframe,
                optionalTimingTf = timingTf,
                roleLabels = roles,
                requiredTimeframes = required,
                allTimeframes = allTfs
            )
        }
    }

    /**
     * Evaluates a multi-timeframe confirmed signal strictly from closed candles across
     * either configurable Intraday (1H Main Trend -> 15M Structure -> 5M Entry -> optional 1M Timing)
     * or Macro (1D Macro -> 4H Main Trend -> 1H Confirm -> Entry).
     */
    fun evaluate(
        symbol: String,
        entryTimeframe: Timeframe = Timeframe.M15,
        candlesByTimeframe: Map<Timeframe, List<Candle>>,
        ticker: TickerSnapshot,
        config: BotConfig,
        calibrationBuckets: List<CalibrationBucket> = emptyList(),
        nowMillis: Long = System.currentTimeMillis(),
        allowStaleHistorical: Boolean = false,
        orderFlowInput: OrderFlowEngine.OrderFlowInput? = null,
        openInterestInput: OpenInterestEngine.OpenInterestInput? = null,
        previousReversalState: PersistedReversalStateRecord? = null,
        historicalReport: HistoricalIntelligenceReport? = null,
        includeHistoricalIntelligence: Boolean = true
    ): HighAccuracyEvaluation {
        val cleanSymbol = symbol.trim().uppercase()
        val stack = resolveMtfStack(entryTimeframe, candlesByTimeframe, config)
        val effectiveEntryTf = stack.entryTf
        val isSpotFallback = ticker.feedSource == MarketFeedSource.BINANCE_VISION_MIRROR

        // Gate 1: Strict closed-candle validation per required timeframe; optional timing TF validated non-blockingly
        val requiredValidations = stack.requiredTimeframes.associateWith { tf ->
            MarketDataValidator.validate(
                symbol = cleanSymbol,
                timeframe = tf,
                rawCandles = candlesByTimeframe[tf].orEmpty(),
                feedSource = ticker.feedSource,
                nowMillis = nowMillis,
                allowStaleHistorical = allowStaleHistorical,
                isOptional = false
            )
        }
        val optionalTimingTf = stack.optionalTimingTf?.takeIf { it !in stack.requiredTimeframes }
        val optionalTimingValidation = optionalTimingTf?.let { tf ->
            MarketDataValidator.validate(
                symbol = cleanSymbol,
                timeframe = tf,
                rawCandles = candlesByTimeframe[tf].orEmpty(),
                feedSource = ticker.feedSource,
                nowMillis = nowMillis,
                allowStaleHistorical = allowStaleHistorical,
                isOptional = true
            )
        }
        val validations = buildMap {
            putAll(requiredValidations)
            if (optionalTimingTf != null && optionalTimingValidation != null) {
                put(optionalTimingTf, optionalTimingValidation)
            }
        }

        val dataIssues = buildList {
            if (isSpotFallback) {
                add("Spot mirror fallback active — USD-M Futures perpetual signals disabled")
            }
            addAll(requiredValidations.values.flatMap { it.issues })
        }
        val entryValidation = requiredValidations[effectiveEntryTf]!!
        val closedEntryCandles = entryValidation.closedCandles

        // If entry timeframe has too few candles to compute indicators, fail cleanly with NO_TRADE
        if (closedEntryCandles.size < 35) {
            val emptyPa = PriceActionSetup(
                confirmedBreakout = BreakoutDirection.NONE,
                breakoutRetest = BreakoutDirection.NONE,
                structure = MarketStructureState.RANGING,
                candlePattern = CandlePatternType.NONE,
                srReaction = SrReactionType.NONE,
                swingHighs = emptyList(),
                swingLows = emptyList(),
                details = listOf("Insufficient closed candles for evaluation")
            )
            val gate1 = SignalGateResult(
                gateNumber = 1,
                name = "Valid Market Data",
                passed = false,
                reason = dataIssues.firstOrNull() ?: "Insufficient closed history"
            )
            return HighAccuracyEvaluation(
                symbol = cleanSymbol,
                entryTimeframe = effectiveEntryTf,
                mode = AnalysisMode.HIGH_ACCURACY,
                decision = HighAccuracyDecision.NO_TRADE,
                signalState = HighAccuracySignalState.PENDING,
                confluenceScore = 0,
                scoreThreshold = config.highAccuracyScoreThreshold,
                signalQuality = SignalQuality.NONE,
                calibratedWinProbabilityPct = null,
                calibrationSampleNote = "Unavailable — incomplete market data",
                categoryScores = emptyList(),
                mtfStatuses = emptyMap(),
                priceAction = emptyPa,
                gates = listOf(gate1),
                rejectionReasons = dataIssues.ifEmpty { listOf("Insufficient market data") },
                netTradePlan = null,
                candleConfirmationTimeMillis = closedEntryCandles.lastOrNull()?.closeTime ?: nowMillis,
                expiresAtMillis = nowMillis + effectiveEntryTf.durationMillis * config.signalExpirationBars,
                adx14 = 0.0,
                bbWidthPct = 0.0,
                volumeRatio = 1.0,
                evaluatedAtMillis = nowMillis,
                calibrationSampleCount = 0,
                spotFallbackBlocked = isSpotFallback,
                finalOutcome = if (isSpotFallback) FinalSignalOutcome.NO_TRADE else FinalSignalOutcome.DATA_UNAVAILABLE,
                lifecycleDecision = if (isSpotFallback) com.example.model.SignalLifecycleDecision.REJECTED else com.example.model.SignalLifecycleDecision.WAIT
            )
        }

        // Compute TimeframeTrendStatus for every available validated/closed TF
        val tfStatusMap = linkedMapOf<Timeframe, TimeframeTrendStatus>()
        val tfPriceActionMap = mutableMapOf<Timeframe, PriceActionSetup>()
        val tfExtraMap = mutableMapOf<Timeframe, TfMetrics>()
        val tfInstMap = linkedMapOf<Timeframe, TfInstitutional>()

        for (tf in stack.allTimeframes) {
            val validation = validations[tf] ?: continue
            val isOptionalTf = tf == optionalTimingTf
            if (isOptionalTf && (!validation.isValid || validation.closedCandles.size < 35)) {
                continue
            }
            val closed = validation.closedCandles
            if (closed.size >= 35) {
                val analyzed = analyzeTimeframe(cleanSymbol, tf, stack.roleLabels[tf] ?: tf.label, closed)
                tfStatusMap[tf] = analyzed.status
                tfPriceActionMap[tf] = analyzed.pa
                tfExtraMap[tf] = analyzed.metrics
                tfInstMap[tf] = analyzed.institutional
            }
        }

        val macroStatus = stack.macroTf?.let { tfStatusMap[it] }
        val mainTrendStatus = tfStatusMap[stack.mainTrendTf]
        val confirmStatus = tfStatusMap[stack.confirmTf]
        val entryStatus = tfStatusMap[effectiveEntryTf]!!
        val timingStatus = stack.optionalTimingTf?.let { tfStatusMap[it] }
        val timingCandles = stack.optionalTimingTf?.let { validations[it]?.closedCandles }
        val entryPa = tfPriceActionMap[effectiveEntryTf]!!
        val entryMetrics = tfExtraMap[effectiveEntryTf]!!
        val entryInst = tfInstMap[effectiveEntryTf]!!

        // Determine candidate direction from Multi-Timeframe Consensus (no override by high confidence score)
        val bullishMtf: Boolean
        val bearishMtf: Boolean
        if (stack.isIntradayStack) {
            val mainBull = mainTrendStatus != null && mainTrendStatus.trend.isBullish
            val confirmBull = confirmStatus != null && confirmStatus.trend.isBullish &&
                confirmStatus.marketStructure != MarketStructureState.DOWNTREND_LH_LL
            val entryNotBear = !entryStatus.trend.isBearish
            val timingOkBull = timingStatus == null || !timingStatus.trend.isBearish

            val mainBear = mainTrendStatus != null && mainTrendStatus.trend.isBearish
            val confirmBear = confirmStatus != null && confirmStatus.trend.isBearish &&
                confirmStatus.marketStructure != MarketStructureState.UPTREND_HH_HL
            val entryNotBull = !entryStatus.trend.isBullish
            val timingOkBear = timingStatus == null || !timingStatus.trend.isBullish

            bullishMtf = mainBull && confirmBull && entryNotBear && timingOkBull
            bearishMtf = mainBear && confirmBear && entryNotBull && timingOkBear
        } else {
            val macroAllowsBull = stack.macroTf == null || (macroStatus != null && !macroStatus.trend.isBearish)
            val macroAllowsBear = stack.macroTf == null || (macroStatus != null && !macroStatus.trend.isBullish)
            bullishMtf = mainTrendStatus != null && confirmStatus != null &&
                mainTrendStatus.trend.isBullish && confirmStatus.trend.isBullish &&
                macroAllowsBull &&
                (timingStatus == null || !timingStatus.trend.isBearish)
            bearishMtf = mainTrendStatus != null && confirmStatus != null &&
                mainTrendStatus.trend.isBearish && confirmStatus.trend.isBearish &&
                macroAllowsBear &&
                (timingStatus == null || !timingStatus.trend.isBullish)
        }

        // Phase 2 Institutional Sub-Engines (direction-agnostic computation first, reused by Adaptive Controller)
        val vwapAnalysis = VwapEngine.analyze(
            candles = closedEntryCandles,
            timeframe = effectiveEntryTf,
            pivotHighs = entryInst.pivotHighs,
            pivotLows = entryInst.pivotLows,
            nowMillis = nowMillis,
            allowStaleHistorical = allowStaleHistorical
        )

        val fibonacciAnalysis = FibonacciEngine.getOrCompute(
            symbol = cleanSymbol,
            timeframe = effectiveEntryTf,
            candles = closedEntryCandles,
            marketStructure = entryInst.causalStructure,
            atr = entryStatus.atr14,
            evalIndex = closedEntryCandles.lastIndex,
            priceAction = entryPa,
            smc = entryInst.smc,
            liquidity = entryInst.liquidity,
            vwap = vwapAnalysis,
            nowMillis = nowMillis,
            allowStaleHistorical = allowStaleHistorical
        )

        // ==================== LAYERED 9-LAYER TA ENGINES ====================
        // Layer 1: 8-Regime Classifier
        val regimeReport = MarketRegimeClassifier.classify(
            closedCandles = closedEntryCandles,
            series = entryInst.bundle.series,
            adxSeries = entryInst.bundle.adx14,
            evalIndex = closedEntryCandles.lastIndex
        )

        // Layer 2: Multi-Timeframe Structure & Trendline Alignment Analyzer
        val closedByTf = stack.requiredTimeframes.associateWith { tf ->
            validations[tf]?.closedCandles.orEmpty()
        }
        val mtfReport = MultiTimeframeStructureAnalyzer.analyze(
            configuredStackLabel = stack.requiredTimeframes.joinToString(" -> ") { it.label },
            majorTimeframe = stack.macroTf ?: stack.mainTrendTf,
            intermediateTimeframe = if (stack.macroTf != null) stack.mainTrendTf else stack.confirmTf,
            setupTimeframe = effectiveEntryTf,
            timingTimeframe = stack.optionalTimingTf,
            orderedTimeframes = stack.requiredTimeframes,
            candlesByTimeframe = closedByTf,
            statusesByTimeframe = tfStatusMap,
            structureByTimeframe = tfInstMap.mapValues { it.value.causalStructure }
        )

        // Layer 3: Unified S/R, Liquidity & Zone Engine
        val zoneReport = UnifiedZoneLiquidityEngine.buildReport(
            entryTimeframe = effectiveEntryTf,
            closedCandles = closedEntryCandles,
            atr = entryStatus.atr14,
            entryPa = entryPa,
            liquidity = entryInst.liquidity,
            smc = entryInst.smc
        )

        // Layer 4: Strictly Causal Chart & Candlestick Patterns
        val detectedCandles = CandlestickPatternDetector.detect(
            candles = closedEntryCandles,
            atr = entryStatus.atr14,
            volumeSma20 = entryInst.volumeSmaSeries,
            evalIndex = closedEntryCandles.lastIndex,
            zoneReport = zoneReport
        )
        val detectedChartPatterns = ChartPatternDetector.detect(
            candles = closedEntryCandles,
            timeframe = effectiveEntryTf,
            atr = entryStatus.atr14,
            volumeSma20 = entryInst.volumeSmaSeries,
            evalIndex = closedEntryCandles.lastIndex
        )
        val provisionalPatternReport = PatternDetectionReport(
            chartPatterns = detectedChartPatterns,
            candlestickPatterns = detectedCandles,
            primaryConfirmedPattern = detectedChartPatterns.firstOrNull {
                it.state == PatternState.CONFIRMED_BREAKOUT || it.state == PatternState.RETESTING_BREAKOUT
            },
            summary = ""
        )

        // Layer 5: EMA 20/50/200 & Momentum/Volume/VWAP Analyzer
        val momentumReport = MomentumVolumeAnalyzer.analyze(
            closedCandles = closedEntryCandles,
            series = entryInst.bundle.series,
            adxSeries = entryInst.bundle.adx14,
            rsiDivergence = entryInst.bundle.rsiDivergence,
            vwap = vwapAnalysis,
            evalIndex = closedEntryCandles.lastIndex
        )

        val orderFlowAnalysis = OrderFlowEngine.analyze(
            symbol = cleanSymbol,
            input = orderFlowInput,
            candles = closedEntryCandles,
            volumeSma20 = entryInst.volumeSmaLast,
            feedSource = ticker.feedSource,
            nowMillis = nowMillis
        )
        val openInterestAnalysis = OpenInterestEngine.analyze(
            input = openInterestInput,
            latestOpenInterest = ticker.openInterest,
            fundingRate = ticker.fundingRate,
            candles = closedEntryCandles,
            volumeRatio = entryMetrics.volumeRatio,
            feedSource = ticker.feedSource
        )
        val failedBreakoutAnalysis = FailedBreakoutDetector.getOrCompute(
            symbol = cleanSymbol,
            timeframe = effectiveEntryTf,
            candles = closedEntryCandles,
            marketStructure = entryInst.causalStructure,
            atr = entryStatus.atr14,
            volumeSma20 = entryInst.volumeSmaSeries,
            evalIndex = closedEntryCandles.lastIndex,
            priceAction = entryPa,
            liquidity = entryInst.liquidity,
            nowMillis = nowMillis,
            allowStaleHistorical = allowStaleHistorical
        )
        val preReversalAnalysis = ReversalDetectionEngine.analyze(
            symbol = cleanSymbol,
            timeframe = effectiveEntryTf,
            candles = closedEntryCandles,
            rsi = entryStatus.rsi14,
            prevRsi = entryMetrics.prevRsi,
            macdHist = entryStatus.macdHist,
            prevMacdHist = entryMetrics.prevMacdHist,
            volumeRatio = entryMetrics.volumeRatio,
            marketStructure = entryInst.structure,
            failedBreakout = failedBreakoutAnalysis,
            currentSetupIsShort = null,
            evalIndex = closedEntryCandles.lastIndex,
            atr = entryStatus.atr14,
            liquidity = entryInst.liquidity,
            fibonacci = fibonacciAnalysis,
            vwap = vwapAnalysis,
            entryStatus = entryStatus,
            priceAction = entryPa,
            mtfStatuses = tfStatusMap,
            rsiDivergence = entryMetrics.rsiDivergence,
            previousState = previousReversalState,
            nowMillis = nowMillis
        )

        // Causal exhaustion check on higher timeframes (reusing existing tfInstMap bundles)
        val exhaustedHtfSet = buildSet {
            for (tf in stack.requiredTimeframes) {
                if (tf == effectiveEntryTf) continue
                val inst = tfInstMap[tf] ?: continue
                val closedTf = closedByTf[tf].orEmpty()
                if (closedTf.size < 35) continue
                val tfRegime = MarketRegimeClassifier.classify(
                    closedCandles = closedTf,
                    series = inst.bundle.series,
                    adxSeries = inst.bundle.adx14,
                    evalIndex = closedTf.lastIndex
                )
                val tfLifecycle = TrendLifecycleEngine.analyze(
                    closedCandles = closedTf,
                    series = inst.bundle.series,
                    adxSeries = inst.bundle.adx14,
                    regimeReport = tfRegime,
                    marketStructure = inst.structure,
                    liquidity = inst.liquidity,
                    failedBreakout = null,
                    trendReversal = null,
                    rsiDivergence = tfExtraMap[tf]?.rsiDivergence ?: 0,
                    previousReversalState = null,
                    evalIndex = closedTf.lastIndex
                )
                val tfSweepPool = inst.liquidity.latestSweep?.takeIf { it.confirmedByClose && it.sweepBarAge <= 5 }?.poolType
                val hasStructuralHtfSweep = tfSweepPool == com.example.model.LiquidityPoolType.BUY_SIDE_EQH ||
                    tfSweepPool == com.example.model.LiquidityPoolType.SELL_SIDE_EQL ||
                    tfSweepPool == com.example.model.LiquidityPoolType.SWING_BSL ||
                    tfSweepPool == com.example.model.LiquidityPoolType.SWING_SSL
                if (tfLifecycle.stage == com.example.model.TrendLifecycleStage.TREND_EXHAUSTION ||
                    tfLifecycle.stage == com.example.model.TrendLifecycleStage.EXHAUSTED_TREND ||
                    tfLifecycle.stage == com.example.model.TrendLifecycleStage.REVERSAL_CONFIRMED ||
                    tfLifecycle.stage == com.example.model.TrendLifecycleStage.REVERSAL_NEW_TREND ||
                    (tfLifecycle.exhaustionScore >= 52 && (tfLifecycle.hasChochShift || tfLifecycle.hasRsiOrMacdDivergence || hasStructuralHtfSweep))
                ) {
                    add(tf)
                }
            }
        }

        val effectiveHistoricalReport = if (!includeHistoricalIntelligence) {
            null
        } else historicalReport ?: if (closedEntryCandles.size >= 60) {
            runCatching {
                HistoricalIntelligenceCoordinator().analyze(
                    symbol = cleanSymbol,
                    timeframe = effectiveEntryTf.label,
                    rawCandles = closedEntryCandles,
                    currentBias = com.example.model.DirectionalBias.NEUTRAL,
                    nowMillis = nowMillis,
                    provenance = if (isSpotFallback) "BINANCE_VISION_SPOT_FALLBACK" else "LIVE_BINANCE_FUTURES"
                )
            }.getOrNull()
        } else {
            null
        }
        val historicalContextForAdaptive = if (config.enableHistoricalEvidenceModifier) {
            effectiveHistoricalReport
        } else {
            null
        }

        // FuturePlus Adaptive Trend Intelligence Coordinator: selects Strategy (A-G) & directional bias
        val adaptivePreResult = AdaptiveTrendIntelligenceController.selectStrategyAndAssess(
            AdaptiveTrendIntelligenceController.ContextInput(
                symbol = cleanSymbol,
                entryTimeframe = effectiveEntryTf,
                orderedTimeframes = stack.requiredTimeframes,
                validations = validations,
                closedEntryCandles = closedEntryCandles,
                statusesByTimeframe = tfStatusMap,
                structuresByTimeframe = tfInstMap.mapValues { it.value.structure },
                liquidityByTimeframe = tfInstMap.mapValues { it.value.liquidity },
                regimeReport = regimeReport,
                entryStructure = entryInst.structure,
                entryLiquidity = entryInst.liquidity,
                entryPa = entryPa,
                momentumReport = momentumReport,
                zoneReport = zoneReport,
                failedBreakout = failedBreakoutAnalysis,
                fibonacci = fibonacciAnalysis,
                vwap = vwapAnalysis,
                orderFlow = orderFlowAnalysis,
                openInterest = openInterestAnalysis,
                preTrendReversal = preReversalAnalysis,
                rsiDivergence = entryMetrics.rsiDivergence,
                previousReversalState = previousReversalState,
                entrySeries = entryInst.bundle.series,
                entryAdxSeries = entryInst.bundle.adx14,
                evalIndex = closedEntryCandles.lastIndex,
                ticker = ticker,
                config = config,
                nowMillis = nowMillis,
                allowStaleHistorical = allowStaleHistorical,
                triggerResolver = { isShortOpt ->
                    SetupValidationAndScoringEngine.resolveEntryTrigger(
                        isShort = isShortOpt,
                        entryPa = entryPa,
                        liquidity = entryInst.liquidity,
                        patternReport = provisionalPatternReport,
                        mtfReport = mtfReport,
                        entryTimeframe = effectiveEntryTf
                    )
                },
                mainTrendTimeframe = stack.mainTrendTf,
                confirmTimeframe = stack.confirmTf,
                exhaustedTimeframes = exhaustedHtfSet,
                historicalReport = historicalContextForAdaptive
            )
        )

        val selectedStrategy = adaptivePreResult.selectedStrategy
        val candidateIsShort = adaptivePreResult.candidateIsShort
        val hasMtfConsensus = (!candidateIsShort && bullishMtf && !bearishMtf) ||
            (candidateIsShort && bearishMtf && !bullishMtf)
        val adaptiveMtfAllows = adaptivePreResult.mtfAssessment.allowsCandidate &&
            !adaptivePreResult.mtfAssessment.conflictBlocksStrategy

        val candidateDecision = if (!candidateIsShort) {
            HighAccuracyDecision.CONFIRMED_LONG
        } else {
            HighAccuracyDecision.CONFIRMED_SHORT
        }

        val primaryConfirmedPattern = detectedChartPatterns.firstOrNull {
            it.directionIsShort == candidateIsShort &&
                (it.state == PatternState.CONFIRMED_BREAKOUT || it.state == PatternState.RETESTING_BREAKOUT)
        } ?: detectedChartPatterns.firstOrNull {
            it.state == PatternState.CONFIRMED_BREAKOUT || it.state == PatternState.RETESTING_BREAKOUT
        }
        val patternReport = PatternDetectionReport(
            chartPatterns = detectedChartPatterns,
            candlestickPatterns = detectedCandles,
            primaryConfirmedPattern = primaryConfirmedPattern,
            summary = buildString {
                if (primaryConfirmedPattern != null) {
                    append(primaryConfirmedPattern.kind.label)
                } else if (detectedChartPatterns.isNotEmpty()) {
                    append("${detectedChartPatterns.first().kind.label} (Forming)")
                } else {
                    append("No Chart Pattern")
                }
                if (detectedCandles.isNotEmpty()) {
                    append(" • ${detectedCandles.first().kind.label}")
                }
            }
        )

        // Legacy pre-category scores kept for PA readiness + trend-continuation parity
        val legacyCategoryScores = computeCategoryScores(
            isShort = candidateIsShort,
            stack = stack,
            macro = macroStatus,
            mainTrend = mainTrendStatus,
            confirm = confirmStatus,
            confirmInst = tfInstMap[stack.confirmTf],
            entry = entryStatus,
            entryPa = entryPa,
            entryMetrics = entryMetrics,
            entryInst = entryInst
        )
        val legacyPriceActionScore = legacyCategoryScores.first { it.category == "Price Action" }.score

        // Layer 8: Structural Risk Plan computed strictly from closed entry candle close
        val entryPrice = closedEntryCandles.last().close
        val structuralInvAnchor = if (!candidateIsShort) {
            entryInst.structure.externalSwingLow ?: entryInst.structure.lastSwingLow
        } else {
            entryInst.structure.externalSwingHigh ?: entryInst.structure.lastSwingHigh
        }
        val idealEntryZone = if (!candidateIsShort) {
            zoneReport.nearestSupportZone?.let { it.lowPrice to it.highPrice }
        } else {
            zoneReport.nearestResistanceZone?.let { it.lowPrice to it.highPrice }
        }

        val preElliottWave = ElliottWaveStructureEngine.analyze(
            symbol = cleanSymbol,
            entryTimeframe = effectiveEntryTf,
            candlesByTimeframe = closedByTf,
            nowMillis = nowMillis,
            allowStaleHistorical = allowStaleHistorical,
            marketStructureOverride = entryInst.structure,
            candidateIsShort = candidateIsShort
        )

        val candidatePlan = if (isSpotFallback) {
            null
        } else {
            RiskManagementEngine.buildLayeredTradePlan(
                decision = candidateDecision,
                entryPrice = entryPrice,
                atr = entryStatus.atr14,
                supports = entryPa.swingLows,
                resistances = entryPa.swingHighs,
                fundingRate = ticker.fundingRate,
                config = config,
                fibonacci = fibonacciAnalysis,
                zoneReport = zoneReport,
                primaryPattern = primaryConfirmedPattern,
                structuralInvalidationLevel = structuralInvAnchor,
                regime = regimeReport.regime,
                idealEntryZone = idealEntryZone,
                elliottWave = preElliottWave
            )
        }

        val obstacleAssessment = StructuralObstacleAssessor.assess(
            isShort = candidateIsShort,
            entryTimeframe = effectiveEntryTf,
            entryClosePrice = entryMetrics.closePrice,
            atr14 = entryStatus.atr14,
            entryVolumeRatio = entryMetrics.volumeRatio,
            candidatePlan = candidatePlan,
            entryPa = entryPa,
            tfPriceActionMap = tfPriceActionMap,
            config = config,
            selectedStrategy = selectedStrategy,
            regime = adaptivePreResult.contextualRegimeReport.regime,
            lifecycleStage = adaptivePreResult.lifecycleReport.stage
        )

        val confirmationResult = AdvancedConfirmationEngine.evaluate(
            candidateIsShort = candidateIsShort,
            hasMtfConsensus = hasMtfConsensus,
            entryTimeframe = effectiveEntryTf,
            structure = entryInst.structure,
            liquidity = entryInst.liquidity,
            orderFlow = orderFlowAnalysis,
            vwap = vwapAnalysis,
            openInterest = openInterestAnalysis,
            entryStatus = entryStatus,
            prevMacdHist = entryMetrics.prevMacdHist,
            rsiDivergence = entryMetrics.rsiDivergence,
            mtfStatuses = tfStatusMap,
            weights = config.confirmationWeights,
            strategyType = selectedStrategy,
            allowContextualCountertrend = adaptiveMtfAllows,
            regime = adaptivePreResult.contextualRegimeReport.regime
        )

        val expectedCandlestickDir = if (!candidateIsShort) {
            com.example.model.CandlestickDirection.BULLISH
        } else {
            com.example.model.CandlestickDirection.BEARISH
        }
        val paConfirmedForTelemetry = legacyPriceActionScore >= 12 ||
            primaryConfirmedPattern != null ||
            detectedCandles.any {
                it.patternState == com.example.model.CandlestickPatternState.CONFIRMED_PATTERN &&
                    it.direction == expectedCandlestickDir &&
                    it.qualityScore >= 72
            } ||
            adaptivePreResult.entryTriggerType != com.example.model.EntryTriggerType.NONE

        val slDistancePct = if (candidatePlan != null && candidatePlan.entryPrice > 0.0) {
            abs(candidatePlan.entryPrice - candidatePlan.stopLoss) / candidatePlan.entryPrice * 100.0
        } else 0.0
        val slValid = candidatePlan != null && slDistancePct in 0.35..5.5
        val minNetRr = config.minNetRiskRewardRatio.coerceAtLeast(1.0)
        val rrOk = candidatePlan != null && if (candidatePlan.supportedTakeProfitCount >= 2) {
            candidatePlan.netRiskRewardTp2 >= minNetRr && candidatePlan.netRiskRewardTp1 >= 1.05
        } else {
            candidatePlan.netRiskRewardTp1 >= minNetRr
        }

        val isTrendFollowing = selectedStrategy == AdaptiveStrategyType.BULLISH_TREND_FOLLOWING ||
            selectedStrategy == AdaptiveStrategyType.BEARISH_TREND_FOLLOWING
        val lifecycleBlocksContinuation = isTrendFollowing &&
            adaptivePreResult.lifecycleReport.blocksNewContinuation
        val obstacleReject = obstacleAssessment.decision == ObstacleDecision.REJECT ||
            (!obstacleAssessment.passed && obstacleAssessment.decision != ObstacleDecision.WAIT)
        val obstacleWait = obstacleAssessment.decision == ObstacleDecision.WAIT

        val timingTf = stack.optionalTimingTf
        val timingLast = timingCandles?.lastOrNull()
        val timingValidation = timingTf?.let { validations[it] }
        val optionalTimingLiveAndValid = timingTf != null &&
            timingTf != effectiveEntryTf &&
            timingValidation?.isValid == true &&
            timingStatus != null &&
            timingLast != null &&
            (allowStaleHistorical || (!timingValidation.isStale && timingLast.closeTime <= nowMillis))
        val optionalTimingNote: String? = when {
            timingTf == null || timingTf == effectiveEntryTf -> null
            !optionalTimingLiveAndValid ->
                "Optional ${timingTf.label} timing unavailable or stale — timing precision degraded (non-blocking)"
            else -> null
        }
        val optionalTimingOk = if (timingTf == null || timingTf == effectiveEntryTf || !optionalTimingLiveAndValid) {
            true
        } else if (!candidateIsShort) {
            !timingStatus!!.trend.isBearish && (timingLast!!.isBullish || timingStatus.macdHist > 0.0) && timingStatus.rsi14 < 76.0
        } else {
            !timingStatus!!.trend.isBullish && (!timingLast!!.isBullish || timingStatus.macdHist < 0.0) && timingStatus.rsi14 > 24.0
        }

        // Read-only 10-item Adaptive & Hard Safety telemetry projection (NO legacy gate override authority)
        val gates = buildAdaptiveSafetyTelemetry(
            isShort = candidateIsShort,
            stack = stack,
            requiredValidations = requiredValidations,
            optionalTimingOk = optionalTimingOk,
            optionalTimingNote = optionalTimingNote,
            entry = entryStatus,
            entryPa = entryPa,
            entryMetrics = entryMetrics,
            entryInst = entryInst,
            closedEntryCandles = closedEntryCandles,
            paConfirmed = paConfirmedForTelemetry,
            candidatePlan = candidatePlan,
            slValid = slValid,
            slDistancePct = slDistancePct,
            rrOk = rrOk,
            minNetRr = minNetRr,
            obstacleAssessment = obstacleAssessment,
            confirmationConflicts = confirmationResult.conflictReasons,
            ticker = ticker,
            nowMillis = nowMillis,
            allowStaleHistorical = allowStaleHistorical,
            adaptivePreResult = adaptivePreResult
        )

        val threshold = config.highAccuracyScoreThreshold.coerceIn(50, 98)

        val trendReversalAnalysis = ReversalDetectionEngine.analyze(
            symbol = cleanSymbol,
            timeframe = effectiveEntryTf,
            candles = closedEntryCandles,
            rsi = entryStatus.rsi14,
            prevRsi = entryMetrics.prevRsi,
            macdHist = entryStatus.macdHist,
            prevMacdHist = entryMetrics.prevMacdHist,
            volumeRatio = entryMetrics.volumeRatio,
            marketStructure = entryInst.structure,
            failedBreakout = failedBreakoutAnalysis,
            currentSetupIsShort = candidateIsShort,
            evalIndex = closedEntryCandles.lastIndex,
            atr = entryStatus.atr14,
            liquidity = entryInst.liquidity,
            fibonacci = fibonacciAnalysis,
            vwap = vwapAnalysis,
            entryStatus = entryStatus,
            priceAction = entryPa,
            mtfStatuses = tfStatusMap,
            rsiDivergence = entryMetrics.rsiDivergence,
            previousState = previousReversalState,
            nowMillis = nowMillis
        )

        val preTimingScoreEstimate = if (isTrendFollowing) {
            legacyCategoryScores.sumOf { it.score }.coerceIn(0, 100)
        } else {
            val adaptiveContextCredit = if (adaptiveMtfAllows &&
                adaptivePreResult.entryTriggerType != EntryTriggerType.NONE
            ) 18 else 0
            maxOf(
                (legacyCategoryScores.sumOf { it.score } + adaptiveContextCredit).coerceIn(0, 100),
                adaptivePreResult.weightProfile.normalizedScore
            ).coerceIn(0, 100)
        }

        val hardSafetyFirewallPassed = !isSpotFallback &&
            dataIssues.isEmpty() &&
            slValid &&
            rrOk &&
            !trendReversalAnalysis.invalidationTriggered &&
            !obstacleReject &&
            !lifecycleBlocksContinuation

        val smartEntryTimingAnalysis = SmartEntryTimingEngine.analyze(
            symbol = cleanSymbol,
            timeframe = effectiveEntryTf,
            candles = closedEntryCandles,
            isShort = candidateIsShort,
            entryPrice = entryPrice,
            atr = entryStatus.atr14,
            fibonacci = fibonacciAnalysis,
            failedBreakout = failedBreakoutAnalysis,
            marketStructure = entryInst.structure,
            smc = entryInst.smc,
            vwap = vwapAnalysis,
            netTradePlan = candidatePlan,
            volumeRatio = entryMetrics.volumeRatio,
            rsi = entryStatus.rsi14,
            macdHist = entryStatus.macdHist,
            nowMillis = nowMillis,
            entryStatus = entryStatus,
            priceAction = entryPa,
            orderFlow = orderFlowAnalysis,
            obstacleAssessment = obstacleAssessment,
            takerFeeRatePct = config.takerFeeRatePct,
            slippagePct = config.slippagePct,
            estimatedFundingCostPct = config.estimatedFundingCostPct,
            highAccuracyGatesPassed = hardSafetyFirewallPassed,
            hasMtfConsensus = hasMtfConsensus,
            highAccuracyScorePassed = (preTimingScoreEstimate >= threshold || obstacleWait) &&
                confirmationResult.signalQualityFilterPassed &&
                !trendReversalAnalysis.invalidationTriggered,
            liquidity = entryInst.liquidity,
            adaptiveStrategy = selectedStrategy,
            adaptiveMtfAllows = adaptiveMtfAllows,
            lifecycleStage = adaptivePreResult.lifecycleReport.stage
        )

        // Layers 6, 7, 9 + Adaptive Quantitative Report
        val prelimScoreEstimate = preTimingScoreEstimate
        val (calibratedProbPrelim, sampleCount, calibrationNote) = TechnicalAnalyzer.calibrateWinProbability(
            score = prelimScoreEstimate,
            calibrationBuckets = calibrationBuckets
        )

        val refinedSignalImpact = ElliottWaveSignalIntegration.evaluateImpact(
            primary = preElliottWave.primaryCount,
            mtfAlignment = preElliottWave.mtfAlignment,
            reversalSignal = preElliottWave.reversalSignal,
            candidateIsShort = candidateIsShort,
            currentPrice = entryPrice,
            atr = entryStatus.atr14,
            netTradePlan = candidatePlan
        )
        val elliottWaveAnalysis = preElliottWave.copy(signalImpact = refinedSignalImpact)

        val scoringBundle = SetupValidationAndScoringEngine.evaluate(
            symbol = cleanSymbol,
            entryTimeframe = effectiveEntryTf,
            evaluatedAtMillis = nowMillis,
            closedEntryCandles = closedEntryCandles,
            candidateIsShort = candidateIsShort,
            isSpotFallback = isSpotFallback,
            hasMtfConsensus = hasMtfConsensus,
            ticker = ticker,
            config = config,
            regimeReport = adaptivePreResult.contextualRegimeReport,
            mtfReport = mtfReport,
            zoneReport = zoneReport,
            patternReport = patternReport,
            momentumReport = momentumReport,
            entryStatus = entryStatus,
            entryPa = entryPa,
            liquidity = entryInst.liquidity,
            smc = entryInst.smc,
            obstacleAssessment = obstacleAssessment,
            orderFlow = orderFlowAnalysis,
            openInterest = openInterestAnalysis,
            failedBreakout = failedBreakoutAnalysis,
            trendReversal = trendReversalAnalysis,
            smartEntryTiming = smartEntryTimingAnalysis,
            confirmationConflicts = confirmationResult.conflictReasons,
            candidatePlan = candidatePlan,
            calibratedProb = calibratedProbPrelim,
            calibrationSampleCount = sampleCount,
            calibrationNote = calibrationNote,
            elliottWave = elliottWaveAnalysis,
            adaptivePreResult = adaptivePreResult,
            dataValid = dataIssues.isEmpty() && !isSpotFallback
        )

        val totalScore = scoringBundle.scoreBreakdown.finalScore
        val categoryScores = scoringBundle.scoreBreakdown.categories
        val scoreGatePassed = totalScore >= threshold
        val (calibratedProb, _, _) = TechnicalAnalyzer.calibrateWinProbability(
            score = totalScore,
            calibrationBuckets = calibrationBuckets
        )
        val finalExplainableReport = if (calibratedProb != calibratedProbPrelim) {
            scoringBundle.report.copy(calibratedWinProbabilityPct = calibratedProb)
        } else {
            scoringBundle.report
        }

        // Exclusive Adaptive Trend Intelligence + Independent Hard Safety Firewall authority (zero legacy gate override)
        val effectiveMtfClear = adaptivePreResult.mtfAssessment.allowsCandidate &&
            !adaptivePreResult.mtfAssessment.conflictBlocksStrategy &&
            !adaptivePreResult.mtfAssessment.requiresWait &&
            optionalTimingOk
        val strategyBlocksClear = adaptivePreResult.strategyConfirmationBlocks.isEmpty() &&
            !lifecycleBlocksContinuation

        val hardSafetyOk = !isSpotFallback &&
            dataIssues.isEmpty() &&
            slValid &&
            rrOk &&
            obstacleAssessment.decision == ObstacleDecision.PASS &&
            confirmationResult.signalQualityFilterPassed &&
            !trendReversalAnalysis.invalidationTriggered &&
            !elliottWaveAnalysis.signalImpact.waveBlocksSignal

        val timingReady = smartEntryTimingAnalysis.timingState == SmartEntryTimingState.ENTER_NOW
        val layeredClear = scoringBundle.scoreBreakdown.hardRejections.isEmpty() &&
            (scoringBundle.finalOutcome == FinalSignalOutcome.CONFIRMED_LONG ||
                scoringBundle.finalOutcome == FinalSignalOutcome.CONFIRMED_SHORT)

        val allPassed = hardSafetyOk &&
            effectiveMtfClear &&
            strategyBlocksClear &&
            scoreGatePassed &&
            timingReady &&
            layeredClear

        val rejectionReasons = buildList {
            scoringBundle.scoreBreakdown.hardRejections.forEach { hr ->
                add("Safety/Reject: ${hr.label}")
            }
            adaptivePreResult.strategyConfirmationBlocks.forEach { block ->
                add("${selectedStrategy.code}. ${selectedStrategy.label}: ${block.message}")
            }
            if (!effectiveMtfClear) {
                add(
                    if (!optionalTimingOk && timingTf != null) {
                        "Optional ${timingTf.label} entry timing disagrees or data unclosed"
                    } else {
                        adaptivePreResult.mtfAssessment.explanation
                    }
                )
            }
            if (lifecycleBlocksContinuation) {
                add("Trend Lifecycle (${adaptivePreResult.lifecycleReport.stage.label}) blocks late continuation entry.")
            }
            if (!obstacleAssessment.passed) {
                add(obstacleAssessment.reason)
            }
            if (!slValid) {
                add(if (candidatePlan == null) "Missing structural Stop-Loss / Trade Plan" else "SL distance ${String.format(Locale.US, "%.2f", slDistancePct)}% outside [0.35%, 5.5%]")
            } else if (!rrOk) {
                add("Net R:R after fees/slippage/funding below ${String.format(Locale.US, "%.1f", minNetRr)}R minimum")
            }
            if (!scoreGatePassed) {
                add("Adaptive Quantitative Score $totalScore/100 below required threshold $threshold/100")
            }
            if (!confirmationResult.signalQualityFilterPassed) {
                confirmationResult.conflictReasons.forEach { conflict ->
                    if (none { it.contains(conflict) }) add(conflict)
                }
            }
            if (trendReversalAnalysis.invalidationTriggered) {
                add(trendReversalAnalysis.invalidationReason ?: "Setup invalidated by confirmed trend reversal")
            }
            if (elliottWaveAnalysis.signalImpact.waveBlocksSignal && elliottWaveAnalysis.signalImpact.blockReason != null) {
                add(elliottWaveAnalysis.signalImpact.blockReason)
            }
            if (!timingReady) {
                add("Smart Entry Timing (${smartEntryTimingAnalysis.timingState.label}, ${smartEntryTimingAnalysis.entryQualityScore}/100): ${smartEntryTimingAnalysis.confirmationCondition ?: smartEntryTimingAnalysis.summary}")
            }
        }.distinct()

        val finalDecision = if (allPassed) candidateDecision else HighAccuracyDecision.NO_TRADE
        val finalOutcome = when {
            finalDecision == HighAccuracyDecision.CONFIRMED_LONG -> FinalSignalOutcome.CONFIRMED_LONG
            finalDecision == HighAccuracyDecision.CONFIRMED_SHORT -> FinalSignalOutcome.CONFIRMED_SHORT
            else -> scoringBundle.finalOutcome.let {
                if (it == FinalSignalOutcome.CONFIRMED_LONG || it == FinalSignalOutcome.CONFIRMED_SHORT) {
                    if ((adaptivePreResult.mtfAssessment.requiresWait || obstacleWait || !timingReady) &&
                        !adaptivePreResult.mtfAssessment.conflictBlocksStrategy &&
                        !obstacleReject &&
                        !isSpotFallback &&
                        dataIssues.isEmpty()
                    ) {
                        FinalSignalOutcome.WAIT
                    } else {
                        FinalSignalOutcome.NO_TRADE
                    }
                } else it
            }
        }
        val signalQuality = when {
            finalDecision == HighAccuracyDecision.NO_TRADE -> SignalQuality.NONE
            totalScore >= 90 -> SignalQuality.ELITE
            totalScore >= 80 -> SignalQuality.HIGH
            totalScore >= 65 -> SignalQuality.MODERATE
            else -> SignalQuality.LOW
        }

        val institutionalBundle = buildInstitutionalBundle(
            isShort = candidateIsShort,
            entryInst = entryInst,
            tfInstMap = tfInstMap,
            orderFlow = orderFlowAnalysis,
            vwap = vwapAnalysis,
            openInterest = openInterestAnalysis,
            confirmationResult = confirmationResult,
            fibonacci = fibonacciAnalysis,
            failedBreakout = failedBreakoutAnalysis,
            smartEntryTiming = smartEntryTimingAnalysis,
            trendReversal = trendReversalAnalysis,
            elliottWave = elliottWaveAnalysis
        )

        val closedTime = closedEntryCandles.last().closeTime
        val adaptiveDecisionReport = AdaptiveTrendIntelligenceController.finalizeDecisionReport(
            preResult = adaptivePreResult,
            isSpotFallback = isSpotFallback,
            noDataIssues = dataIssues.isEmpty(),
            candidatePlan = candidatePlan,
            obstacleAssessment = obstacleAssessment,
            smartEntryTiming = smartEntryTimingAnalysis,
            trendReversal = trendReversalAnalysis,
            confirmationConflicts = confirmationResult.conflictReasons,
            elliottBlocksSignal = elliottWaveAnalysis.signalImpact.waveBlocksSignal,
            elliottBlockReason = elliottWaveAnalysis.signalImpact.blockReason,
            finalOutcome = finalOutcome,
            missingConfirmations = rejectionReasons,
            closedCandleTimeMillis = closedTime,
            entryTimeframe = effectiveEntryTf,
            minNetRr = config.minNetRiskRewardRatio.coerceAtLeast(1.0),
            momentumReport = momentumReport
        )

        val lifecycleDecision = when {
            finalOutcome == FinalSignalOutcome.CONFIRMED_LONG || finalOutcome == FinalSignalOutcome.CONFIRMED_SHORT ->
                com.example.model.SignalLifecycleDecision.CONFIRMED
            trendReversalAnalysis.invalidationTriggered || finalOutcome == FinalSignalOutcome.INVALID_SETUP ->
                com.example.model.SignalLifecycleDecision.INVALIDATED
            finalOutcome == FinalSignalOutcome.WAIT ->
                com.example.model.SignalLifecycleDecision.WAIT
            scoringBundle.scoreBreakdown.hardRejections.isNotEmpty() || obstacleReject || !slValid || !rrOk ->
                com.example.model.SignalLifecycleDecision.REJECTED
            else -> com.example.model.SignalLifecycleDecision.WATCH
        }

        return HighAccuracyEvaluation(
            symbol = cleanSymbol,
            entryTimeframe = effectiveEntryTf,
            mode = AnalysisMode.HIGH_ACCURACY,
            decision = finalDecision,
            signalState = if (finalDecision == HighAccuracyDecision.NO_TRADE) {
                HighAccuracySignalState.PENDING
            } else {
                HighAccuracySignalState.CONFIRMED
            },
            confluenceScore = totalScore,
            scoreThreshold = threshold,
            signalQuality = signalQuality,
            calibratedWinProbabilityPct = calibratedProb,
            calibrationSampleNote = calibrationNote,
            categoryScores = categoryScores,
            mtfStatuses = tfStatusMap,
            priceAction = entryPa,
            gates = gates,
            rejectionReasons = rejectionReasons,
            netTradePlan = if (finalDecision == HighAccuracyDecision.NO_TRADE) null else candidatePlan,
            candleConfirmationTimeMillis = closedTime,
            expiresAtMillis = closedTime + effectiveEntryTf.durationMillis * config.signalExpirationBars.coerceAtLeast(1),
            adx14 = entryStatus.adx14,
            bbWidthPct = entryMetrics.bbWidthPct,
            volumeRatio = entryMetrics.volumeRatio,
            evaluatedAtMillis = nowMillis,
            obstacleAssessment = obstacleAssessment,
            institutionalAnalysis = institutionalBundle,
            calibrationSampleCount = sampleCount,
            spotFallbackBlocked = isSpotFallback,
            finalOutcome = finalOutcome,
            waitCondition = if (finalOutcome == FinalSignalOutcome.WAIT) {
                scoringBundle.waitMissingConfirmation ?: adaptivePreResult.mtfAssessment.explanation
            } else null,
            explainableReport = finalExplainableReport.copy(
                finalOutcome = finalOutcome,
                adaptiveReport = adaptiveDecisionReport
            ),
            elliottWave = elliottWaveAnalysis,
            adaptiveReport = adaptiveDecisionReport,
            lifecycleDecision = lifecycleDecision,
            optionalTimingNote = optionalTimingNote,
            historicalIntelligence = effectiveHistoricalReport,
            historicalEvidenceImpact = adaptiveDecisionReport.historicalEvidenceImpact
        )
    }

    private data class TfInstitutional(
        val bundle: SharedIndicatorBundle,
        val causalStructure: MarketStructureEngine.CausalStructureResult,
        val structure: MarketStructureAnalysis,
        val liquidity: LiquidityAnalysis,
        val smc: SmartMoneyAnalysis,
        val pivotHighs: List<Pair<Int, Double>> = emptyList(),
        val pivotLows: List<Pair<Int, Double>> = emptyList(),
        val volumeSmaSeries: List<Double?> = emptyList(),
        val volumeSmaLast: Double? = null
    )

    private data class AnalyzedTimeframe(
        val status: TimeframeTrendStatus,
        val pa: PriceActionSetup,
        val metrics: TfMetrics,
        val institutional: TfInstitutional
    )

    private data class TfMetrics(
        val prevMacdHist: Double,
        val prevRsi: Double,
        val bbWidthPct: Double,
        val volumeRatio: Double,
        val rsiDivergence: Int,
        val closePrice: Double
    )

    private fun analyzeTimeframe(
        symbol: String,
        tf: Timeframe,
        roleLabel: String,
        closedCandles: List<Candle>
    ): AnalyzedTimeframe {
        val lastIdx = closedCandles.lastIndex
        val prevIdx = (lastIdx - 1).coerceAtLeast(0)

        val bundle = SharedIndicatorEngine.getOrCompute(
            symbol = symbol,
            timeframe = tf,
            closedCandles = closedCandles,
            includeAdx = true
        )
        val series = bundle.series
        val ema9Series = series.ema9
        val ema21Series = series.ema21
        val ema50Series = series.ema50
        val ema200Series = series.ema200
        val rsiSeries = series.rsi14
        val histSeries = series.macdHist
        val atrSeries = series.atr14
        val adxSeries = bundle.adx14.orEmpty()
        val volSmaSeries = series.volumeSma20

        val closePrice = closedCandles[lastIdx].close
        val ema9 = ema9Series[lastIdx] ?: closePrice
        val ema21 = ema21Series[lastIdx] ?: closePrice
        val ema50 = ema50Series[lastIdx] ?: closePrice
        val ema200 = ema200Series[lastIdx]
        val rsi = rsiSeries[lastIdx] ?: 50.0
        val prevRsi = rsiSeries[prevIdx] ?: rsi
        val macdHist = histSeries[lastIdx] ?: 0.0
        val prevMacdHist = histSeries[prevIdx] ?: macdHist
        val atr = bundle.latestAtr
        val adxPt = adxSeries.getOrNull(lastIdx)
        val adx = adxPt?.adx ?: 0.0
        val plusDi = adxPt?.plusDi ?: 0.0
        val minusDi = adxPt?.minusDi ?: 0.0

        val bbWidthPct = bundle.bbWidthPct
        val volumeRatio = bundle.volumeRatio

        val msResult = MarketStructureEngine.analyze(
            candles = closedCandles,
            atr = atr,
            evalIndex = lastIdx
        )
        val pa = PriceActionEngine.analyze(
            candles = closedCandles,
            atrSeries = atrSeries,
            volumeSma20 = volSmaSeries,
            evalIndex = lastIdx,
            timeframe = tf,
            precomputedStructure = msResult
        )
        val liquidity = LiquidityAnalysisEngine.analyze(
            candles = closedCandles,
            pivotHighs = msResult.pivotHighs,
            pivotLows = msResult.pivotLows,
            atr = atr,
            volumeSma20 = volSmaSeries,
            evalIndex = lastIdx
        )
        val smc = SmartMoneyEngine.analyze(
            candles = closedCandles,
            pivotHighs = msResult.pivotHighs,
            pivotLows = msResult.pivotLows,
            atr = atr,
            evalIndex = lastIdx
        )

        val div = when (bundle.rsiDivergence) {
            RsiDivergenceType.BULLISH -> 12
            RsiDivergenceType.BEARISH -> -12
            RsiDivergenceType.NONE -> 0
        }

        val trend = when {
            closePrice > ema21 && ema9 > ema21 && ema21 > ema50 &&
                (ema200 == null || closePrice > ema200) && adx >= 20.0 && plusDi > minusDi ->
                TrendBias.STRONG_BULLISH
            closePrice > ema21 && ema9 > ema21 &&
                (ema21 >= ema50 || pa.structure == MarketStructureState.UPTREND_HH_HL) ->
                TrendBias.BULLISH
            closePrice < ema21 && ema9 < ema21 && ema21 < ema50 &&
                (ema200 == null || closePrice < ema200) && adx >= 20.0 && minusDi > plusDi ->
                TrendBias.STRONG_BEARISH
            closePrice < ema21 && ema9 < ema21 &&
                (ema21 <= ema50 || pa.structure == MarketStructureState.DOWNTREND_LH_LL) ->
                TrendBias.BEARISH
            else -> TrendBias.NEUTRAL
        }

        val ema20 = (series.ema20.ifEmpty { ema21Series })[lastIdx] ?: ema21
        val status = TimeframeTrendStatus(
            timeframe = tf,
            roleLabel = roleLabel,
            trend = trend,
            ema9 = ema9,
            ema21 = ema21,
            ema50 = ema50,
            ema200 = ema200,
            adx14 = adx,
            plusDi = plusDi,
            minusDi = minusDi,
            rsi14 = rsi,
            macdHist = macdHist,
            atr14 = atr,
            marketStructure = pa.structure,
            closedAtMillis = closedCandles.last().closeTime,
            ema20 = ema20
        )

        return AnalyzedTimeframe(
            status = status,
            pa = pa,
            metrics = TfMetrics(
                prevMacdHist = prevMacdHist,
                prevRsi = prevRsi,
                bbWidthPct = bbWidthPct,
                volumeRatio = volumeRatio,
                rsiDivergence = div,
                closePrice = closePrice
            ),
            institutional = TfInstitutional(
                bundle = bundle,
                causalStructure = msResult,
                structure = msResult.analysis,
                liquidity = liquidity,
                smc = smc,
                pivotHighs = msResult.pivotHighs,
                pivotLows = msResult.pivotLows,
                volumeSmaSeries = volSmaSeries,
                volumeSmaLast = volSmaSeries.lastOrNull()
            )
        )
    }

    private fun computeCategoryScores(
        isShort: Boolean,
        stack: ResolvedMtfStack,
        macro: TimeframeTrendStatus?,
        mainTrend: TimeframeTrendStatus?,
        confirm: TimeframeTrendStatus?,
        confirmInst: TfInstitutional?,
        entry: TimeframeTrendStatus,
        entryPa: PriceActionSetup,
        entryMetrics: TfMetrics,
        entryInst: TfInstitutional
    ): List<CategoryScore> {
        // 1. Trend Alignment (0..25 pts)
        val d1Pts: Int
        val h4Pts: Int
        val h1Pts: Int
        val trendBreakdownLabel: String
        if (stack.isIntradayStack) {
            val mainPts = when {
                mainTrend == null -> 0
                (!isShort && mainTrend.trend == TrendBias.STRONG_BULLISH) || (isShort && mainTrend.trend == TrendBias.STRONG_BEARISH) -> 10
                (!isShort && mainTrend.trend == TrendBias.BULLISH) || (isShort && mainTrend.trend == TrendBias.BEARISH) -> 8
                else -> 0
            }
            val structPts = when {
                confirm == null -> 0
                (!isShort && confirm.trend == TrendBias.STRONG_BULLISH) || (isShort && confirm.trend == TrendBias.STRONG_BEARISH) -> 9
                (!isShort && confirm.trend == TrendBias.BULLISH) || (isShort && confirm.trend == TrendBias.BEARISH) -> 7
                else -> 0
            }
            val entryTrendPts = when {
                (!isShort && entry.trend == TrendBias.STRONG_BULLISH) || (isShort && entry.trend == TrendBias.STRONG_BEARISH) -> 6
                (!isShort && entry.trend == TrendBias.BULLISH) || (isShort && entry.trend == TrendBias.BEARISH) -> 5
                entry.trend == TrendBias.NEUTRAL -> 2
                else -> 0
            }
            d1Pts = mainPts
            h4Pts = structPts
            h1Pts = entryTrendPts
            trendBreakdownLabel = "${stack.mainTrendTf.label} ($mainPts/10) • ${stack.confirmTf.label} ($structPts/9) • ${entry.timeframe.label} ($entryTrendPts/6)"
        } else {
            d1Pts = when {
                macro == null -> 0
                (!isShort && macro.trend == TrendBias.STRONG_BULLISH) || (isShort && macro.trend == TrendBias.STRONG_BEARISH) -> 8
                (!isShort && macro.trend == TrendBias.BULLISH) || (isShort && macro.trend == TrendBias.BEARISH) -> 6
                macro.trend == TrendBias.NEUTRAL -> 3
                else -> 0
            }
            h4Pts = when {
                mainTrend == null -> 0
                (!isShort && mainTrend.trend == TrendBias.STRONG_BULLISH) || (isShort && mainTrend.trend == TrendBias.STRONG_BEARISH) -> 9
                (!isShort && mainTrend.trend == TrendBias.BULLISH) || (isShort && mainTrend.trend == TrendBias.BEARISH) -> 7
                else -> 0
            }
            h1Pts = when {
                confirm == null -> 0
                (!isShort && confirm.trend == TrendBias.STRONG_BULLISH) || (isShort && confirm.trend == TrendBias.STRONG_BEARISH) -> 8
                (!isShort && confirm.trend == TrendBias.BULLISH) || (isShort && confirm.trend == TrendBias.BEARISH) -> 6
                else -> 0
            }
            trendBreakdownLabel = "1D ($d1Pts/8) • 4H ($h4Pts/9) • 1H ($h1Pts/8)"
        }
        val trendScore = (d1Pts + h4Pts + h1Pts).coerceIn(0, 25)

        // 2. Momentum (0..20 pts) - strictly non-overlapping MACD impulse (10) + RSI healthy zone (10)
        val macdPts = if (!isShort) {
            when {
                entry.macdHist > 0.0 && entry.macdHist > entryMetrics.prevMacdHist -> 10
                entry.macdHist > 0.0 -> 7
                entry.macdHist > entryMetrics.prevMacdHist -> 4
                else -> 0
            }
        } else {
            when {
                entry.macdHist < 0.0 && entry.macdHist < entryMetrics.prevMacdHist -> 10
                entry.macdHist < 0.0 -> 7
                entry.macdHist < entryMetrics.prevMacdHist -> 4
                else -> 0
            }
        }
        val rsiPts = if (!isShort) {
            when {
                entry.rsi14 in 48.0..66.0 && (confirm == null || confirm.rsi14 >= 48.0) -> 10
                entry.rsi14 in 42.0..70.0 -> 7
                else -> 0
            }
        } else {
            when {
                entry.rsi14 in 34.0..52.0 && (confirm == null || confirm.rsi14 <= 52.0) -> 10
                entry.rsi14 in 30.0..58.0 -> 7
                else -> 0
            }
        }
        val momentumScore = (macdPts + rsiPts).coerceIn(0, 20)

        // 3. Price Action (0..20 pts) — Deduplicated max over correlated displacement/reaction triggers
        val hasRetest = (!isShort && entryPa.breakoutRetest == BreakoutDirection.BULLISH) ||
            (isShort && entryPa.breakoutRetest == BreakoutDirection.BEARISH)
        val hasBreakout = (!isShort && entryPa.confirmedBreakout == BreakoutDirection.BULLISH) ||
            (isShort && entryPa.confirmedBreakout == BreakoutDirection.BEARISH)
        val hasSr = (!isShort && entryPa.srReaction == SrReactionType.SUPPORT_BOUNCE) ||
            (isShort && entryPa.srReaction == SrReactionType.RESISTANCE_REJECTION)
        val expectedCandleDir = if (!isShort) {
            com.example.model.CandlestickDirection.BULLISH
        } else {
            com.example.model.CandlestickDirection.BEARISH
        }
        val hasPattern = entryPa.candlePattern != CandlePatternType.NONE &&
            !entryPa.candlePattern.isNeutral &&
            entryPa.candlePatternDirection == expectedCandleDir &&
            entryPa.candlePatternState == com.example.model.CandlestickPatternState.CONFIRMED_PATTERN
        val sweep = entryInst.liquidity.latestSweep
        val hasConfirmedSweep = sweep != null && sweep.confirmedByClose &&
            sweep.sweepBarAge <= 3 && ((!isShort && sweep.isBullishReclaim) || (isShort && !sweep.isBullishReclaim))
        val hasAlignedSmcZone = (!isShort && entryInst.smc.alignedBullishConfluence) ||
            (isShort && entryInst.smc.alignedBearishConfluence)

        val basePaScore = when {
            hasRetest -> 20
            hasConfirmedSweep && (hasPattern || hasAlignedSmcZone) -> 19
            hasConfirmedSweep -> 18
            hasBreakout -> 17
            hasSr && hasPattern -> 16
            hasAlignedSmcZone && hasPattern -> 16
            hasSr || hasPattern || hasAlignedSmcZone -> 13
            (!isShort && entry.trend.isBullish && entryPa.structure == MarketStructureState.UPTREND_HH_HL) ||
                (isShort && entry.trend.isBearish && entryPa.structure == MarketStructureState.DOWNTREND_LH_LL) -> 9
            else -> 0
        }
        val locationBonus = if (basePaScore in 13..18 && hasAlignedSmcZone && !hasBreakout) 1 else 0
        val paScore = (basePaScore + locationBonus).coerceIn(0, 20)

        // 4. Volume Confirmation (0..15 pts)
        val volScore = when {
            entryMetrics.volumeRatio >= 1.5 -> 15
            entryMetrics.volumeRatio >= 1.2 -> 12
            entryMetrics.volumeRatio >= 1.0 -> 8
            entryMetrics.volumeRatio >= 0.75 -> 4
            else -> 0
        }

        // 5. Market Structure (0..10 pts) — Swing HH/HL or LH/LL + causal BOS/CHoCH alignment
        val recentBosOrChochAligned = entryInst.structure.lastEvent?.let { evt ->
            evt.ageBars <= 8 && ((!isShort && evt.type.isBullish) || (isShort && evt.type.isBearish))
        } == true
        val entryStructAligned = (!isShort && (entryPa.structure == MarketStructureState.UPTREND_HH_HL ||
            (entryPa.structure != MarketStructureState.DOWNTREND_LH_LL && recentBosOrChochAligned))) ||
            (isShort && (entryPa.structure == MarketStructureState.DOWNTREND_LH_LL ||
                (entryPa.structure != MarketStructureState.UPTREND_HH_HL && recentBosOrChochAligned)))

        val confirmRecentBreakAligned = confirmInst?.structure?.lastEvent?.let { evt ->
            evt.ageBars <= 8 && ((!isShort && evt.type.isBullish) || (isShort && evt.type.isBearish))
        } == true
        val confirmStructAligned = confirm != null && (
            (!isShort && (confirm.marketStructure == MarketStructureState.UPTREND_HH_HL ||
                (confirm.marketStructure != MarketStructureState.DOWNTREND_LH_LL && confirmRecentBreakAligned))) ||
                (isShort && (confirm.marketStructure == MarketStructureState.DOWNTREND_LH_LL ||
                    (confirm.marketStructure != MarketStructureState.UPTREND_HH_HL && confirmRecentBreakAligned)))
            )
        val structureScore = when {
            entryStructAligned && confirmStructAligned -> 10
            entryStructAligned || confirmStructAligned -> 6
            else -> 0
        }

        // 6. Volatility Conditions (0..10 pts)
        val volCondScore = when {
            entry.adx14 >= 24.0 && entryMetrics.bbWidthPct in 1.8..9.0 -> 10
            entry.adx14 >= 18.0 && entryMetrics.bbWidthPct in 1.2..11.0 -> 7
            entry.adx14 >= 15.0 -> 3
            else -> 0
        }

        val paDetailSummary = buildString {
            append(entryPa.details.take(2).joinToString(" • "))
            if (hasConfirmedSweep) append(" • Liquidity Sweep Confirmed")
            else if (hasAlignedSmcZone) append(" • ${entryInst.smc.premiumDiscount?.zone?.label ?: "SMC"} Zone")
        }
        val structDetailSummary = buildString {
            append(entryPa.structure.label)
            entryInst.structure.lastEvent?.let { append(" • ${it.type.label}") }
        }

        return listOf(
            CategoryScore("Trend Alignment", trendScore, 25, trendBreakdownLabel),
            CategoryScore("Momentum", momentumScore, 20, "MACD ($macdPts/10) • RSI Zone ($rsiPts/10)"),
            CategoryScore("Price Action", paScore, 20, paDetailSummary),
            CategoryScore("Volume Confirmation", volScore, 15, "${String.format(Locale.US, "%.2f", entryMetrics.volumeRatio)}x 20-SMA"),
            CategoryScore("Market Structure", structureScore, 10, structDetailSummary),
            CategoryScore("Volatility Conditions", volCondScore, 10, "ADX ${String.format(Locale.US, "%.1f", entry.adx14)} • BBW ${String.format(Locale.US, "%.1f", entryMetrics.bbWidthPct)}%")
        )
    }

    /**
     * Read-only Adaptive & Hard Safety Telemetry projection (`gates[0..9]`).
     * Retires legacy 10-Gate decision logic: this NEVER overrides [AdaptiveTrendIntelligenceController]
     * and only projects adaptive/safety check status for telemetry & schema compatibility.
     */
    private fun buildAdaptiveSafetyTelemetry(
        isShort: Boolean,
        stack: ResolvedMtfStack,
        requiredValidations: Map<Timeframe, DataValidationResult>,
        optionalTimingOk: Boolean,
        optionalTimingNote: String?,
        entry: TimeframeTrendStatus,
        entryPa: PriceActionSetup,
        entryMetrics: TfMetrics,
        entryInst: TfInstitutional,
        closedEntryCandles: List<Candle>,
        paConfirmed: Boolean,
        candidatePlan: NetTradePlan?,
        slValid: Boolean,
        slDistancePct: Double,
        rrOk: Boolean,
        minNetRr: Double,
        obstacleAssessment: com.example.model.StructuralObstacleAssessment,
        confirmationConflicts: List<String>,
        ticker: TickerSnapshot,
        nowMillis: Long,
        allowStaleHistorical: Boolean,
        adaptivePreResult: AdaptiveTrendIntelligenceController.PreTimingPlanResult
    ): List<SignalGateResult> {
        val selectedStrategy = adaptivePreResult.selectedStrategy
        val isCountertrendStrategy = selectedStrategy == AdaptiveStrategyType.BULLISH_REVERSAL ||
            selectedStrategy == AdaptiveStrategyType.BEARISH_REVERSAL
        val isTrendContinuation = selectedStrategy == AdaptiveStrategyType.BULLISH_TREND_FOLLOWING ||
            selectedStrategy == AdaptiveStrategyType.BEARISH_TREND_FOLLOWING
        val mtfOk = adaptivePreResult.mtfAssessment.allowsCandidate &&
            !adaptivePreResult.mtfAssessment.conflictBlocksStrategy &&
            !adaptivePreResult.mtfAssessment.requiresWait

        val isSpotFallback = ticker.feedSource == MarketFeedSource.BINANCE_VISION_MIRROR
        val allDataIssues = requiredValidations.values.flatMap { it.issues }
        val gate1Passed = !isSpotFallback && allDataIssues.isEmpty()
        val gate1 = SignalGateResult(
            gateNumber = 1,
            name = "Market Data & Futures Feed (Hard Safety)",
            passed = gate1Passed,
            reason = when {
                isSpotFallback -> "Spot mirror fallback active — USD-M Futures perpetual signals disabled"
                allDataIssues.isNotEmpty() -> allDataIssues.first()
                optionalTimingNote != null -> "Required ${stack.requiredTimeframes.size} timeframes valid ($optionalTimingNote)"
                else -> "All ${stack.requiredTimeframes.size} required timeframes passed closed-bar/gap/freshness checks"
            }
        )

        val regimeOk = adaptivePreResult.contextualRegimeReport.regime != MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA &&
            !(isTrendContinuation && adaptivePreResult.lifecycleReport.blocksNewContinuation)
        val gate2 = SignalGateResult(
            gateNumber = 2,
            name = "Market Regime & Lifecycle (${adaptivePreResult.contextualRegimeReport.regime.label})",
            passed = regimeOk,
            reason = if (regimeOk) {
                "${selectedStrategy.code}. ${selectedStrategy.label} in ${adaptivePreResult.lifecycleReport.stage.label}"
            } else {
                "Regime/Lifecycle (${adaptivePreResult.lifecycleReport.stage.label}) restricts new continuation"
            }
        )

        val strategyAligned = mtfOk && adaptivePreResult.strategyConfirmationBlocks.isEmpty()
        val gate3 = SignalGateResult(
            gateNumber = 3,
            name = "Adaptive MTF Role Hierarchy (${selectedStrategy.code})",
            passed = strategyAligned,
            reason = if (strategyAligned) {
                adaptivePreResult.mtfAssessment.explanation
            } else {
                adaptivePreResult.strategyConfirmationBlocks.firstOrNull()?.message
                    ?: adaptivePreResult.mtfAssessment.explanation
            }
        )

        val lastClosed = closedEntryCandles.last()
        val candleClosedOk = allowStaleHistorical || lastClosed.closeTime <= nowMillis
        val isStrictBullBar = lastClosed.close > lastClosed.open
        val isStrictBearBar = lastClosed.close < lastClosed.open
        val directionalClose = if (!isShort) isStrictBullBar || entryMetrics.closePrice > entry.ema21
        else isStrictBearBar || entryMetrics.closePrice < entry.ema21
        val timingTf = stack.optionalTimingTf

        val gate4 = SignalGateResult(
            gateNumber = 4,
            name = "Closed ${entry.timeframe.label} Timing Integrity (Hard Safety)",
            passed = candleClosedOk && directionalClose && optionalTimingOk,
            reason = when {
                !candleClosedOk -> "Latest ${entry.timeframe.label} candle has not closed"
                !directionalClose -> "Closed ${entry.timeframe.label} bar failed directional close filter"
                !optionalTimingOk -> "Optional ${timingTf?.label} entry timing disagrees"
                optionalTimingNote != null -> optionalTimingNote
                else -> "Evaluated strictly on closed ${entry.timeframe.label} candle"
            }
        )

        val reversalMomentumLift = isCountertrendStrategy && if (!isShort) {
            (entry.macdHist > 0.0 || (entry.macdHist > entryMetrics.prevMacdHist && entryMetrics.rsiDivergence > 0)) &&
                entry.rsi14 in 24.0..68.0
        } else {
            (entry.macdHist < 0.0 || (entry.macdHist < entryMetrics.prevMacdHist && entryMetrics.rsiDivergence < 0)) &&
                entry.rsi14 in 32.0..76.0
        }
        val momentumOk = reversalMomentumLift || if (!isShort) {
            entry.macdHist > 0.0 && entry.rsi14 in 42.0..70.0
        } else {
            entry.macdHist < 0.0 && entry.rsi14 in 30.0..58.0
        }
        val gate5 = SignalGateResult(
            gateNumber = 5,
            name = "Strategy Momentum & Weighting",
            passed = momentumOk,
            reason = if (momentumOk) {
                "MACD Hist aligned & RSI ${String.format(Locale.US, "%.1f", entry.rsi14)} • Adaptive score ${adaptivePreResult.weightProfile.normalizedScore}/100"
            } else {
                "Weak or exhausted momentum (RSI ${String.format(Locale.US, "%.1f", entry.rsi14)}, MACD Hist ${String.format(Locale.US, "%.4f", entry.macdHist)})"
            }
        )

        val gate6 = SignalGateResult(
            gateNumber = 6,
            name = "Entry Trigger & Price Action",
            passed = paConfirmed,
            reason = if (paConfirmed) {
                adaptivePreResult.entryTriggerDetail.takeIf { it.isNotBlank() }
                    ?: entryPa.details.drop(1).firstOrNull()
                    ?: "Confirmed PA / structure trigger"
            } else {
                "No confirmed breakout, retest, sweep reclaim, or S&R rejection"
            }
        )

        val atrPct = if (entryMetrics.closePrice > 0.0) (entry.atr14 / entryMetrics.closePrice) * 100.0 else 0.0
        val extBlockedByLifecycle = (isTrendContinuation && adaptivePreResult.lifecycleReport.blocksNewContinuation) ||
            ((adaptivePreResult.lifecycleReport.stage == com.example.model.TrendLifecycleStage.TREND_EXHAUSTION ||
                adaptivePreResult.lifecycleReport.stage == com.example.model.TrendLifecycleStage.EXHAUSTED_TREND ||
                adaptivePreResult.lifecycleReport.stage == com.example.model.TrendLifecycleStage.MATURE_TREND) &&
                abs(adaptivePreResult.lifecycleReport.extensionAtr) >= 2.2)
        val extAcceptable = !extBlockedByLifecycle && atrPct in 0.15..6.5 && entryMetrics.bbWidthPct <= 14.0
        val gate7 = SignalGateResult(
            gateNumber = 7,
            name = "Volatility & Lifecycle Extension",
            passed = extAcceptable,
            reason = if (extAcceptable) {
                "ADX ${String.format(Locale.US, "%.1f", entry.adx14)}, ATR ${String.format(Locale.US, "%.2f", atrPct)}%, Ext ${String.format(Locale.US, "%.2f", abs(adaptivePreResult.lifecycleReport.extensionAtr))}x ATR"
            } else {
                "Overextended ${String.format(Locale.US, "%.2f", abs(adaptivePreResult.lifecycleReport.extensionAtr))}x ATR in ${adaptivePreResult.lifecycleReport.stage.label}"
            }
        )

        val gate8 = SignalGateResult(
            gateNumber = 8,
            name = "Structural Stop-Loss Bounds (Hard Safety)",
            passed = slValid,
            reason = when {
                candidatePlan == null -> "Trade plan unavailable or geometrically invalid"
                slValid -> "SL distance ${String.format(Locale.US, "%.2f", slDistancePct)}% within [0.35%, 5.5%]"
                else -> "SL distance ${String.format(Locale.US, "%.2f", slDistancePct)}% violates [0.35%, 5.5%] bounds"
            }
        )

        val gate9 = SignalGateResult(
            gateNumber = 9,
            name = "Minimum Net Risk-to-Reward (Hard Safety)",
            passed = rrOk,
            reason = if (rrOk) {
                if (candidatePlan!!.supportedTakeProfitCount >= 2) {
                    "Net TP1 ${String.format(Locale.US, "%.2f", candidatePlan.netRiskRewardTp1)}R • TP2 ${String.format(Locale.US, "%.2f", candidatePlan.netRiskRewardTp2)}R >= ${String.format(Locale.US, "%.1f", minNetRr)}R"
                } else {
                    "Net TP1 ${String.format(Locale.US, "%.2f", candidatePlan.netRiskRewardTp1)}R >= ${String.format(Locale.US, "%.1f", minNetRr)}R"
                }
            } else {
                "Net TP1 ${String.format(Locale.US, "%.2f", candidatePlan?.netRiskRewardTp1 ?: 0.0)}R / TP2 ${String.format(Locale.US, "%.2f", candidatePlan?.netRiskRewardTp2 ?: 0.0)}R (min ${String.format(Locale.US, "%.1f", minNetRr)}R) insufficient after fees/slippage/funding"
            }
        )

        val divConflict = !isCountertrendStrategy && (
            (!isShort && entryMetrics.rsiDivergence < 0) ||
                (isShort && entryMetrics.rsiDivergence > 0)
            )
        val fundingConflict = !isSpotFallback && ticker.fundingRate != null && (
            (!isShort && ticker.fundingRate >= 0.0008) ||
                (isShort && ticker.fundingRate <= -0.0008)
            )
        val latestSweep = entryInst.liquidity.latestSweep
        val opposingSweepTrap = latestSweep != null &&
            latestSweep.confirmedByClose &&
            latestSweep.sweepBarAge <= 2 &&
            ((!isShort && !latestSweep.isBullishReclaim) || (isShort && latestSweep.isBullishReclaim))

        val primaryConflict = confirmationConflicts.firstOrNull {
            !it.startsWith("Multi-Timeframe alignment")
        }
        val noContradiction = !divConflict &&
            !fundingConflict &&
            !opposingSweepTrap &&
            obstacleAssessment.passed &&
            primaryConflict == null
        val gate10 = SignalGateResult(
            gateNumber = 10,
            name = "Structural Obstacle & Trap Check",
            passed = noContradiction,
            reason = when {
                divConflict -> "Opposing RSI divergence detected on ${entry.timeframe.label}"
                fundingConflict -> "Extreme crowded perpetual funding rate against direction"
                opposingSweepTrap -> "Confirmed opposing ${latestSweep!!.poolType.label} sweep trap @ ${formatPrice(latestSweep.levelPrice)} (${latestSweep.sweepBarAge}b ago, ${String.format(Locale.US, "%.2f", latestSweep.wickDepthAtr)}x ATR wick)"
                !obstacleAssessment.passed -> obstacleAssessment.reason
                primaryConflict != null -> primaryConflict
                else -> "Clear (${obstacleAssessment.decision.label}) • ${obstacleAssessment.reason}"
            }
        )

        return listOf(gate1, gate2, gate3, gate4, gate5, gate6, gate7, gate8, gate9, gate10)
    }

    private fun buildInstitutionalBundle(
        isShort: Boolean,
        entryInst: TfInstitutional,
        tfInstMap: Map<Timeframe, TfInstitutional>,
        orderFlow: com.example.model.OrderFlowAnalysis,
        vwap: com.example.model.VwapAnalysis,
        openInterest: com.example.model.OpenInterestAnalysis,
        confirmationResult: AdvancedConfirmationEngine.ConfirmationResult,
        fibonacci: com.example.model.FibonacciAnalysis?,
        failedBreakout: com.example.model.FailedBreakoutAnalysis?,
        smartEntryTiming: com.example.model.SmartEntryTimingAnalysis?,
        trendReversal: com.example.model.TrendReversalAnalysis?,
        elliottWave: ElliottWaveAnalysis? = null
    ): InstitutionalAnalysisBundle {
        val targetDir = if (!isShort) ZoneDirection.BULLISH else ZoneDirection.BEARISH
        val snapshots = tfInstMap.mapValues { (tf, inst) ->
            val alignedZones = inst.smc.activeOrderBlocks.count { it.direction == targetDir } +
                inst.smc.activeFvgs.count { it.direction == targetDir }
            TimeframeInstitutionalSnapshot(
                timeframe = tf,
                structureState = inst.structure.state,
                lastStructureEvent = inst.structure.lastEvent,
                rangePosition = inst.smc.premiumDiscount?.zone,
                nearestBsl = inst.liquidity.buySidePools.firstOrNull()?.price,
                nearestSsl = inst.liquidity.sellSidePools.firstOrNull()?.price,
                latestSweepConfirmed = inst.liquidity.latestSweep?.takeIf { it.confirmedByClose },
                activeAlignedZones = alignedZones
            )
        }
        return InstitutionalAnalysisBundle(
            entryStructure = entryInst.structure,
            liquidity = entryInst.liquidity,
            smc = entryInst.smc,
            mtfSnapshots = snapshots,
            orderFlow = orderFlow,
            vwap = vwap,
            openInterest = openInterest,
            moduleConfirmations = confirmationResult.modules,
            weightedConfirmationScore = confirmationResult.weightedAlignedScore,
            signalQualityFilterPassed = confirmationResult.signalQualityFilterPassed,
            explanation = confirmationResult.explanation,
            fibonacci = fibonacci,
            failedBreakout = failedBreakout,
            smartEntryTiming = smartEntryTiming,
            trendReversal = trendReversal,
            elliottWave = elliottWave
        )
    }
}
