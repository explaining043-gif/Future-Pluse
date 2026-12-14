package com.example.analysis

import com.example.model.AdaptiveMtfAssessment
import com.example.model.AdaptiveStrategyType
import com.example.model.AdaptiveWeightProfile
import com.example.model.BreakoutDirection
import com.example.model.DirectionalBias
import com.example.model.EntryTriggerType
import com.example.model.FailedBreakoutAnalysis
import com.example.model.FibonacciAnalysis
import com.example.model.HistoricalIntelligenceReport
import com.example.model.LiquidityAnalysis
import com.example.model.MarketRegime8
import com.example.model.MarketRegimeReport
import com.example.model.MarketStructureAnalysis
import com.example.model.MomentumVolumeReport
import com.example.model.OpenInterestAnalysis
import com.example.model.OrderFlowAnalysis
import com.example.model.PriceActionSetup
import com.example.model.ReversalDirection
import com.example.model.ReversalProgressionState
import com.example.model.SignalBlockCategory
import com.example.model.SignalBlockReason
import com.example.model.SmartEntryTimingAnalysis
import com.example.model.SrReactionType
import com.example.model.StrategyCandidateReport
import com.example.model.StrategyPermission
import com.example.model.Timeframe
import com.example.model.TimeframeTrendStatus
import com.example.model.TrendLifecycleReport
import com.example.model.TrendLifecycleStage
import com.example.model.VwapAnalysis
import com.example.model.ZoneLiquidityReport
import kotlin.math.abs

/**
 * Adaptive Strategy Selector (Part 6).
 * Evaluates all applicable strategies among Strategies A–G given Market Regime, Trend Lifecycle,
 * Multi-Timeframe Context, and Structural/Entry evidence.
 *
 * Key guarantees:
 * - A STRONG_BEARISH_TREND with EXHAUSTED_TREND + bullish CHoCH/sweep/divergence CAN evaluate and select BULLISH_REVERSAL.
 * - Healthy non-exhausted trends reject countertrend reversals unless genuine exhaustion + lower-TF structural shift exists.
 * - High volatility does NOT blindly disable all trading.
 * - Range markets block mid-range trading without a boundary S&R or sweep setup.
 */
object AdaptiveStrategySelector {

    data class EvaluatedCandidate(
        val strategy: AdaptiveStrategyType,
        val candidateIsShort: Boolean,
        val eligibleInContext: Boolean,
        val mtfAssessment: AdaptiveMtfAssessment,
        val weightProfile: AdaptiveWeightProfile,
        val triggerReady: Boolean,
        val blockReasons: List<SignalBlockReason>,
        val rationale: String
    ) {
        fun toReport(): StrategyCandidateReport = StrategyCandidateReport(
            strategyType = strategy,
            candidateIsShort = candidateIsShort,
            eligibleInContext = eligibleInContext,
            normalizedScore = weightProfile.normalizedScore,
            mtfAllows = mtfAssessment.allowsCandidate,
            triggerReady = triggerReady,
            hardSafetyFailed = blockReasons.any { it.category == SignalBlockCategory.HARD_SAFETY_GATE },
            blockReasons = blockReasons,
            rationale = rationale
        )
    }

    data class SelectionOutput(
        val selected: EvaluatedCandidate,
        val allCandidates: List<EvaluatedCandidate>
    )

    fun selectBestStrategy(
        entryTimeframe: Timeframe,
        orderedTimeframes: List<Timeframe>,
        statusesByTimeframe: Map<Timeframe, TimeframeTrendStatus>,
        structuresByTimeframe: Map<Timeframe, MarketStructureAnalysis>,
        liquidityByTimeframe: Map<Timeframe, LiquidityAnalysis>,
        regimeReport: MarketRegimeReport,
        lifecycleReport: TrendLifecycleReport,
        momentumReport: MomentumVolumeReport,
        entryStructure: MarketStructureAnalysis,
        entryPa: PriceActionSetup,
        zoneReport: ZoneLiquidityReport,
        liquidity: LiquidityAnalysis,
        failedBreakout: FailedBreakoutAnalysis?,
        fibonacci: FibonacciAnalysis?,
        vwap: VwapAnalysis?,
        orderFlow: OrderFlowAnalysis?,
        openInterest: OpenInterestAnalysis?,
        triggerResolver: (Boolean) -> Pair<EntryTriggerType, String>,
        mainTrendTimeframe: Timeframe? = null,
        confirmTimeframe: Timeframe? = null,
        exhaustedTimeframes: Set<Timeframe> = emptySet(),
        historicalReport: HistoricalIntelligenceReport? = null
    ): SelectionOutput {
        val candidateSpecs = determineCandidateSpecs(
            regimeReport = regimeReport,
            lifecycleReport = lifecycleReport,
            momentumReport = momentumReport,
            entryPa = entryPa,
            zoneReport = zoneReport,
            liquidity = liquidity,
            failedBreakout = failedBreakout,
            statusesByTimeframe = statusesByTimeframe,
            mainTrendTimeframe = mainTrendTimeframe
        )

        val contextualPermissions = MarketRegimeClassifier.contextualPermissionsFor(
            regime = regimeReport.regime,
            lifecycleStage = lifecycleReport.stage,
            reversalState = lifecycleReport.reversalState
        )

        val evaluated = candidateSpecs.map { (strategy, isShort, eligible) ->
            val (triggerType, _) = triggerResolver(isShort)
            val triggerReady = triggerType != EntryTriggerType.NONE
            val mtfAssessment = AdaptiveMtfEngine.evaluate(
                strategy = strategy,
                candidateIsShort = isShort,
                entryTimeframe = entryTimeframe,
                orderedTimeframes = orderedTimeframes,
                statusesByTimeframe = statusesByTimeframe,
                structuresByTimeframe = structuresByTimeframe,
                liquidityByTimeframe = liquidityByTimeframe,
                lifecycleReport = lifecycleReport,
                hasEntryTrigger = triggerReady,
                mainTrendTimeframe = mainTrendTimeframe,
                confirmTimeframe = confirmTimeframe,
                exhaustedTimeframes = exhaustedTimeframes
            )
            val weightProfile = DynamicWeightingEngine.score(
                strategy = strategy,
                candidateIsShort = isShort,
                regimeReport = regimeReport,
                lifecycleReport = lifecycleReport,
                mtfAssessment = mtfAssessment,
                momentumReport = momentumReport,
                structure = entryStructure,
                priceAction = entryPa,
                zoneReport = zoneReport,
                liquidity = liquidity,
                failedBreakout = failedBreakout,
                fibonacci = fibonacci,
                vwap = vwap,
                orderFlow = orderFlow,
                openInterest = openInterest,
                smartEntryTiming = null,
                triggerType = triggerType,
                historicalReport = historicalReport
            )

            val blocks = mutableListOf<SignalBlockReason>()
            if (!eligible) {
                blocks += SignalBlockReason(
                    code = "STRATEGY_REGIME_MISMATCH",
                    category = SignalBlockCategory.STRATEGY_CONFIRMATION_GATE,
                    message = "${strategy.label} is not permitted in ${regimeReport.regime.label} (${lifecycleReport.stage.label})."
                )
            }
            if (mtfAssessment.conflictBlocksStrategy) {
                blocks += SignalBlockReason(
                    code = "ADAPTIVE_MTF_CONFLICT",
                    category = SignalBlockCategory.STRATEGY_CONFIRMATION_GATE,
                    message = mtfAssessment.explanation
                )
            }
            if ((strategy == AdaptiveStrategyType.BULLISH_TREND_FOLLOWING || strategy == AdaptiveStrategyType.BEARISH_TREND_FOLLOWING) &&
                lifecycleReport.blocksNewContinuation
            ) {
                blocks += SignalBlockReason(
                    code = "EXHAUSTED_CONTINUATION_BLOCKED",
                    category = SignalBlockCategory.QUALITY_CONTROL,
                    message = "Trend lifecycle is ${lifecycleReport.stage.label}; fresh trend continuation blocked without structural reset."
                )
            }
            if (strategy == AdaptiveStrategyType.RANGE_MARKET) {
                val nearZone = if (!isShort) zoneReport.nearestSupportZone else zoneReport.nearestResistanceZone
                val midRange = nearZone == null || nearZone.distanceAtr > 1.8
                if (midRange && entryPa.srReaction == SrReactionType.NONE) {
                    blocks += SignalBlockReason(
                        code = "MID_RANGE_NO_EDGE",
                        category = SignalBlockCategory.QUALITY_CONTROL,
                        message = "Price is near middle of range without boundary S&R reaction or liquidity sweep."
                    )
                }
            }
            // Check contextual permission alignment
            val requiredPerm = when (strategy) {
                AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
                AdaptiveStrategyType.BEARISH_TREND_FOLLOWING -> StrategyPermission.TREND_FOLLOWING_PULLBACK
                AdaptiveStrategyType.BULLISH_REVERSAL,
                AdaptiveStrategyType.BEARISH_REVERSAL -> StrategyPermission.REVERSAL_CHOCH_SWEEP
                AdaptiveStrategyType.RANGE_MARKET -> StrategyPermission.MEAN_REVERSION_SR
                AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT -> StrategyPermission.BREAKOUT_CONTINUATION
                AdaptiveStrategyType.HIGH_VOLATILITY -> StrategyPermission.TREND_FOLLOWING_PULLBACK
            }
            if (requiredPerm !in contextualPermissions && strategy != AdaptiveStrategyType.HIGH_VOLATILITY) {
                blocks += SignalBlockReason(
                    code = "CONTEXTUAL_PERMISSION_DENIED",
                    category = SignalBlockCategory.STRATEGY_CONFIRMATION_GATE,
                    message = "${regimeReport.regime.label} (${lifecycleReport.stage.label}) restricts ${strategy.label}."
                )
            }

            val rationale = buildString {
                append("${strategy.code}. ${strategy.label} (${if (isShort) "SHORT" else "LONG"})")
                append(" • Score ${weightProfile.normalizedScore}/100")
                append(" • ${mtfAssessment.mode.label}")
                val histImpact = weightProfile.historicalEvidenceImpact
                if (histImpact != null && histImpact.available) {
                    val sign = if (histImpact.scoreAdjustment >= 0) "+" else ""
                    append(" • Hist $sign${String.format(java.util.Locale.US, "%.2f", histImpact.scoreAdjustment)}")
                }
                if (blocks.isNotEmpty()) append(" • Blocked: ${blocks.first().code}")
            }

            EvaluatedCandidate(
                strategy = strategy,
                candidateIsShort = isShort,
                eligibleInContext = eligible && blocks.none { it.code == "CONTEXTUAL_PERMISSION_DENIED" },
                mtfAssessment = mtfAssessment,
                weightProfile = weightProfile,
                triggerReady = triggerReady,
                blockReasons = blocks,
                rationale = rationale
            )
        }

        // Priority ranking:
        // 1) Fully unblocked & triggerReady, highest priority:
        //    When prior trend is NOT exhausted/reversed and a Trend Following strategy is unblocked with MTF agreement,
        //    prefer Trend Following over speculative reversal in TREND_TRANSITION / WEAK_TREND.
        // 2) Fully unblocked & wait-eligible (valid reversal/breakout setting up)
        // 3) Highest normalized score among contextual candidates for transparent reporting
        val trendNotExhausted = !lifecycleReport.blocksNewContinuation &&
            lifecycleReport.stage != TrendLifecycleStage.TREND_EXHAUSTION &&
            lifecycleReport.stage != TrendLifecycleStage.EXHAUSTED_TREND &&
            lifecycleReport.stage != TrendLifecycleStage.REVERSAL_CONFIRMED &&
            lifecycleReport.stage != TrendLifecycleStage.REVERSAL_NEW_TREND &&
            lifecycleReport.reversalState != ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL &&
            lifecycleReport.reversalState != ReversalProgressionState.NEW_TREND_ESTABLISHED

        val ranked = evaluated.sortedWith(
            compareByDescending<EvaluatedCandidate> { it.blockReasons.isEmpty() && it.triggerReady }
                .thenByDescending { it.blockReasons.isEmpty() && !it.mtfAssessment.requiresWait }
                .thenByDescending { it.blockReasons.isEmpty() }
                .thenByDescending { c ->
                    trendNotExhausted &&
                        (c.strategy == AdaptiveStrategyType.BULLISH_TREND_FOLLOWING ||
                            c.strategy == AdaptiveStrategyType.BEARISH_TREND_FOLLOWING) &&
                        c.blockReasons.isEmpty()
                }
                .thenByDescending { it.eligibleInContext && it.mtfAssessment.allowsCandidate }
                .thenByDescending { c ->
                    (c.strategy == AdaptiveStrategyType.BULLISH_TREND_FOLLOWING ||
                        c.strategy == AdaptiveStrategyType.BEARISH_TREND_FOLLOWING) &&
                        c.mtfAssessment.allowsCandidate
                }
                .thenByDescending { it.mtfAssessment.allowsCandidate }
                .thenByDescending { it.weightProfile.normalizedScore }
        )

        return SelectionOutput(
            selected = ranked.first(),
            allCandidates = evaluated
        )
    }

    private fun determineCandidateSpecs(
        regimeReport: MarketRegimeReport,
        lifecycleReport: TrendLifecycleReport,
        momentumReport: MomentumVolumeReport,
        entryPa: PriceActionSetup,
        zoneReport: ZoneLiquidityReport,
        liquidity: LiquidityAnalysis,
        failedBreakout: FailedBreakoutAnalysis?,
        statusesByTimeframe: Map<Timeframe, TimeframeTrendStatus>,
        mainTrendTimeframe: Timeframe? = null
    ): List<Triple<AdaptiveStrategyType, Boolean, Boolean>> {
        val specs = mutableListOf<Triple<AdaptiveStrategyType, Boolean, Boolean>>()
        val regime = regimeReport.regime

        val mainStatus = mainTrendTimeframe?.let { statusesByTimeframe[it] }
            ?: statusesByTimeframe[Timeframe.H4]
            ?: statusesByTimeframe[Timeframe.H1]
        val mainBiasBull = mainStatus?.trend?.isBullish == true
        val mainBiasBear = mainStatus?.trend?.isBearish == true

        val bullRevEvidence = lifecycleReport.reversalDirection == ReversalDirection.BULLISH_REVERSAL ||
            (!entryPa.candlePattern.isNeutral &&
                entryPa.candlePatternDirection == com.example.model.CandlestickDirection.BULLISH &&
                entryPa.candlePatternState == com.example.model.CandlestickPatternState.CONFIRMED_PATTERN) ||
            liquidity.latestSweep?.isBullishReclaim == true ||
            failedBreakout?.hasActiveBearTrap == true ||
            momentumReport.rsiDivergence.contains("Bull", ignoreCase = true)
        val bearRevEvidence = lifecycleReport.reversalDirection == ReversalDirection.BEARISH_REVERSAL ||
            (!entryPa.candlePattern.isNeutral &&
                entryPa.candlePatternDirection == com.example.model.CandlestickDirection.BEARISH &&
                entryPa.candlePatternState == com.example.model.CandlestickPatternState.CONFIRMED_PATTERN) ||
            (liquidity.latestSweep != null && !liquidity.latestSweep.isBullishReclaim) ||
            failedBreakout?.hasActiveBullTrap == true ||
            momentumReport.rsiDivergence.contains("Bear", ignoreCase = true)

        val reversalContextActive = lifecycleReport.stage == TrendLifecycleStage.TREND_EXHAUSTION ||
            lifecycleReport.stage == TrendLifecycleStage.EXHAUSTED_TREND ||
            lifecycleReport.stage == TrendLifecycleStage.REVERSAL_CONFIRMED ||
            lifecycleReport.stage == TrendLifecycleStage.REVERSAL_NEW_TREND ||
            lifecycleReport.reversalState == ReversalProgressionState.DEVELOPING_REVERSAL ||
            lifecycleReport.reversalState == ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL ||
            lifecycleReport.reversalState == ReversalProgressionState.NEW_TREND_ESTABLISHED ||
            regime == MarketRegime8.TREND_TRANSITION

        when (regime) {
            MarketRegime8.STRONG_BULLISH_TREND -> {
                specs += Triple(AdaptiveStrategyType.BULLISH_TREND_FOLLOWING, false, !lifecycleReport.blocksNewContinuation)
                if (reversalContextActive || bearRevEvidence) {
                    specs += Triple(AdaptiveStrategyType.BEARISH_REVERSAL, true, reversalContextActive || bearRevEvidence)
                }
            }

            MarketRegime8.STRONG_BEARISH_TREND -> {
                specs += Triple(AdaptiveStrategyType.BEARISH_TREND_FOLLOWING, true, !lifecycleReport.blocksNewContinuation)
                if (reversalContextActive || bullRevEvidence) {
                    specs += Triple(AdaptiveStrategyType.BULLISH_REVERSAL, false, reversalContextActive || bullRevEvidence)
                }
            }

            MarketRegime8.WEAK_TREND -> {
                val preferBull = when {
                    mainBiasBull -> true
                    mainBiasBear -> false
                    else -> regimeReport.directionalBias != DirectionalBias.BEARISH
                }
                specs += Triple(
                    if (preferBull) AdaptiveStrategyType.BULLISH_TREND_FOLLOWING else AdaptiveStrategyType.BEARISH_TREND_FOLLOWING,
                    !preferBull,
                    true
                )
                if (bullRevEvidence || lifecycleReport.dominantTrendBias == DirectionalBias.BEARISH) {
                    specs += Triple(AdaptiveStrategyType.BULLISH_REVERSAL, false, reversalContextActive || bullRevEvidence)
                }
                if (bearRevEvidence || lifecycleReport.dominantTrendBias == DirectionalBias.BULLISH) {
                    specs += Triple(AdaptiveStrategyType.BEARISH_REVERSAL, true, reversalContextActive || bearRevEvidence)
                }
            }

            MarketRegime8.TREND_TRANSITION -> {
                val preferBull = when {
                    mainBiasBull -> true
                    mainBiasBear -> false
                    else -> momentumReport.macdHist >= 0.0
                }
                specs += Triple(
                    if (preferBull) AdaptiveStrategyType.BULLISH_TREND_FOLLOWING else AdaptiveStrategyType.BEARISH_TREND_FOLLOWING,
                    !preferBull,
                    !lifecycleReport.blocksNewContinuation
                )
                if (bullRevEvidence || momentumReport.macdHist >= 0.0 || entryPa.confirmedBreakout == BreakoutDirection.BULLISH) {
                    specs += Triple(AdaptiveStrategyType.BULLISH_REVERSAL, false, true)
                }
                if (bearRevEvidence || momentumReport.macdHist < 0.0 || entryPa.confirmedBreakout == BreakoutDirection.BEARISH) {
                    specs += Triple(AdaptiveStrategyType.BEARISH_REVERSAL, true, true)
                }
            }

            MarketRegime8.RANGE_BOUND -> {
                val distSup = zoneReport.nearestSupportZone?.distanceAtr ?: 99.0
                val distRes = zoneReport.nearestResistanceZone?.distanceAtr ?: 99.0
                val preferShort = distRes < distSup || entryPa.srReaction == SrReactionType.RESISTANCE_REJECTION
                specs += Triple(AdaptiveStrategyType.RANGE_MARKET, preferShort, true)
                specs += Triple(AdaptiveStrategyType.RANGE_MARKET, !preferShort, true)
                if (bullRevEvidence) specs += Triple(AdaptiveStrategyType.BULLISH_REVERSAL, false, true)
                if (bearRevEvidence) specs += Triple(AdaptiveStrategyType.BEARISH_REVERSAL, true, true)
            }

            MarketRegime8.VOLATILITY_COMPRESSION -> {
                val bullBo = entryPa.confirmedBreakout == BreakoutDirection.BULLISH ||
                    entryPa.breakoutRetest == BreakoutDirection.BULLISH ||
                    (momentumReport.macdHist >= 0.0 && momentumReport.rsi14 >= 50.0)
                specs += Triple(AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT, !bullBo, true)
                specs += Triple(AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT, bullBo, true)
            }

            MarketRegime8.HIGH_VOLATILITY -> {
                val preferBear = when {
                    bullRevEvidence && !bearRevEvidence -> false
                    bearRevEvidence && !bullRevEvidence -> true
                    else -> momentumReport.ema20 < momentumReport.ema50
                }
                specs += Triple(AdaptiveStrategyType.HIGH_VOLATILITY, preferBear, true)
                if (bullRevEvidence) specs += Triple(AdaptiveStrategyType.BULLISH_REVERSAL, false, true)
                if (bearRevEvidence) specs += Triple(AdaptiveStrategyType.BEARISH_REVERSAL, true, true)
            }

            MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA -> {
                specs += Triple(AdaptiveStrategyType.BULLISH_TREND_FOLLOWING, false, false)
            }
        }

        return specs.distinctBy { it.first to it.second }
    }
}
