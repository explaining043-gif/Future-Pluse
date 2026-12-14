package com.example.analysis

import com.example.model.AdaptiveDecisionReport
import com.example.model.AdaptiveMtfAssessment
import com.example.model.AdaptiveStrategyType
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.DataValidationResult
import com.example.model.EntryTriggerType
import com.example.model.FailedBreakoutAnalysis
import com.example.model.FibonacciAnalysis
import com.example.model.FinalSignalOutcome
import com.example.model.HighAccuracyDecision
import com.example.model.HistoricalEvidenceImpact
import com.example.model.HistoricalIntelligenceReport
import com.example.model.LiquidityAnalysis
import com.example.model.MarketRegime8
import com.example.model.MarketRegimeReport
import com.example.model.MarketStructureAnalysis
import com.example.model.MomentumVolumeReport
import com.example.model.NetTradePlan
import com.example.model.OpenInterestAnalysis
import com.example.model.OrderFlowAnalysis
import com.example.model.PersistedReversalStateRecord
import com.example.model.PriceActionSetup
import com.example.model.ReversalRiskLevel
import com.example.model.SignalBlockCategory
import com.example.model.SignalBlockReason
import com.example.model.SmartEntryTimingAnalysis
import com.example.model.SmartEntryTimingState
import com.example.model.StructuralObstacleAssessment
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TimeframeTrendStatus
import com.example.model.TrendLifecycleReport
import com.example.model.TrendLifecycleStage
import com.example.model.TrendReversalAnalysis
import com.example.model.VwapAnalysis
import com.example.model.ZoneLiquidityReport
import java.util.Locale
import kotlin.math.abs

/**
 * FuturePlus Adaptive Trend Intelligence Controller (Part 3).
 *
 * Central decision coordinator uniting:
 * - Market Regime Classifier (8 regimes + hysteresis)
 * - Trend Lifecycle Engine (5 stages + reversal states)
 * - Adaptive Strategy Selector (Strategies A-G)
 * - Role-Based Multi-Timeframe Intelligence
 * - Dynamic Strategy-Specific Weighting Engine
 * - Hard Safety Gates vs Strategy-Specific Confirmation Gates (Protection A & B)
 * - 6-state FinalSignalOutcome coordination
 *
 * Reuses precomputed indicator series and sub-engine outputs without duplicating indicator loops.
 */
object AdaptiveTrendIntelligenceController {

    data class ContextInput(
        val symbol: String,
        val entryTimeframe: Timeframe,
        val orderedTimeframes: List<Timeframe>,
        val validations: Map<Timeframe, DataValidationResult>,
        val closedEntryCandles: List<Candle>,
        val statusesByTimeframe: Map<Timeframe, TimeframeTrendStatus>,
        val structuresByTimeframe: Map<Timeframe, MarketStructureAnalysis>,
        val liquidityByTimeframe: Map<Timeframe, LiquidityAnalysis>,
        val regimeReport: MarketRegimeReport,
        val entryStructure: MarketStructureAnalysis,
        val entryLiquidity: LiquidityAnalysis,
        val entryPa: PriceActionSetup,
        val momentumReport: MomentumVolumeReport,
        val zoneReport: ZoneLiquidityReport,
        val failedBreakout: FailedBreakoutAnalysis?,
        val fibonacci: FibonacciAnalysis?,
        val vwap: VwapAnalysis?,
        val orderFlow: OrderFlowAnalysis?,
        val openInterest: OpenInterestAnalysis?,
        val preTrendReversal: TrendReversalAnalysis?,
        val rsiDivergence: Int,
        val previousReversalState: PersistedReversalStateRecord?,
        val entrySeries: com.example.model.IndicatorSeries,
        val entryAdxSeries: List<AdxPoint?>?,
        val evalIndex: Int,
        val ticker: TickerSnapshot,
        val config: BotConfig,
        val nowMillis: Long,
        val allowStaleHistorical: Boolean,
        val triggerResolver: (Boolean) -> Pair<EntryTriggerType, String>,
        val mainTrendTimeframe: Timeframe? = null,
        val confirmTimeframe: Timeframe? = null,
        val exhaustedTimeframes: Set<Timeframe> = emptySet(),
        val historicalReport: HistoricalIntelligenceReport? = null
    )

    data class PreTimingPlanResult(
        val lifecycleReport: TrendLifecycleReport,
        val selectedStrategy: AdaptiveStrategyType,
        val candidateIsShort: Boolean,
        val mtfAssessment: AdaptiveMtfAssessment,
        val weightProfile: com.example.model.AdaptiveWeightProfile,
        val evaluatedStrategies: List<AdaptiveStrategySelector.EvaluatedCandidate>,
        val contextualRegimeReport: MarketRegimeReport,
        val strategyConfirmationBlocks: List<SignalBlockReason>,
        val entryTriggerType: EntryTriggerType,
        val entryTriggerDetail: String,
        val historicalEvidenceImpact: HistoricalEvidenceImpact? = null
    )

    fun selectStrategyAndAssess(input: ContextInput): PreTimingPlanResult {
        val lifecycleReport = TrendLifecycleEngine.analyze(
            closedCandles = input.closedEntryCandles,
            series = input.entrySeries,
            adxSeries = input.entryAdxSeries,
            regimeReport = input.regimeReport,
            marketStructure = input.entryStructure,
            liquidity = input.entryLiquidity,
            failedBreakout = input.failedBreakout,
            trendReversal = input.preTrendReversal,
            rsiDivergence = input.rsiDivergence,
            previousReversalState = input.previousReversalState,
            evalIndex = input.evalIndex
        )

        val contextualPermissions = MarketRegimeClassifier.contextualPermissionsFor(
            regime = input.regimeReport.regime,
            lifecycleStage = lifecycleReport.stage,
            reversalState = lifecycleReport.reversalState
        )
        val contextualRegime = input.regimeReport.copy(
            contextualStrategies = contextualPermissions
        )

        val selection = AdaptiveStrategySelector.selectBestStrategy(
            entryTimeframe = input.entryTimeframe,
            orderedTimeframes = input.orderedTimeframes,
            statusesByTimeframe = input.statusesByTimeframe,
            structuresByTimeframe = input.structuresByTimeframe,
            liquidityByTimeframe = input.liquidityByTimeframe,
            regimeReport = contextualRegime,
            lifecycleReport = lifecycleReport,
            momentumReport = input.momentumReport,
            entryStructure = input.entryStructure,
            entryPa = input.entryPa,
            zoneReport = input.zoneReport,
            liquidity = input.entryLiquidity,
            failedBreakout = input.failedBreakout,
            fibonacci = input.fibonacci,
            vwap = input.vwap,
            orderFlow = input.orderFlow,
            openInterest = input.openInterest,
            triggerResolver = input.triggerResolver,
            mainTrendTimeframe = input.mainTrendTimeframe,
            confirmTimeframe = input.confirmTimeframe,
            exhaustedTimeframes = input.exhaustedTimeframes,
            historicalReport = input.historicalReport
        )

        val sel = selection.selected
        val (triggerType, triggerDetail) = input.triggerResolver(sel.candidateIsShort)

        return PreTimingPlanResult(
            lifecycleReport = lifecycleReport,
            selectedStrategy = sel.strategy,
            candidateIsShort = sel.candidateIsShort,
            mtfAssessment = sel.mtfAssessment,
            weightProfile = sel.weightProfile,
            evaluatedStrategies = selection.allCandidates,
            contextualRegimeReport = contextualRegime,
            strategyConfirmationBlocks = sel.blockReasons,
            entryTriggerType = triggerType,
            entryTriggerDetail = triggerDetail,
            historicalEvidenceImpact = sel.weightProfile.historicalEvidenceImpact
        )
    }

    fun finalizeDecisionReport(
        preResult: PreTimingPlanResult,
        isSpotFallback: Boolean,
        noDataIssues: Boolean,
        candidatePlan: NetTradePlan?,
        obstacleAssessment: StructuralObstacleAssessment,
        smartEntryTiming: SmartEntryTimingAnalysis,
        trendReversal: TrendReversalAnalysis?,
        confirmationConflicts: List<String>,
        elliottBlocksSignal: Boolean,
        elliottBlockReason: String?,
        finalOutcome: FinalSignalOutcome,
        missingConfirmations: List<String>,
        closedCandleTimeMillis: Long,
        entryTimeframe: Timeframe,
        minNetRr: Double,
        momentumReport: MomentumVolumeReport
    ): AdaptiveDecisionReport {
        val blockReasons = mutableListOf<SignalBlockReason>()
        blockReasons += preResult.strategyConfirmationBlocks

        if (!noDataIssues) {
            blockReasons += SignalBlockReason(
                code = "INVALID_OR_STALE_DATA",
                category = SignalBlockCategory.HARD_SAFETY_GATE,
                message = "Closed-candle market data failed validation or freshness checks."
            )
        }
        if (isSpotFallback) {
            blockReasons += SignalBlockReason(
                code = "SPOT_FALLBACK_BLOCKED",
                category = SignalBlockCategory.HARD_SAFETY_GATE,
                message = "Spot mirror fallback active; Futures perpetual execution disabled."
            )
        }
        if (candidatePlan == null) {
            blockReasons += SignalBlockReason(
                code = "MISSING_SL_OR_TRADE_PLAN",
                category = SignalBlockCategory.HARD_SAFETY_GATE,
                message = "Valid structural stop-loss / trade plan could not be constructed."
            )
        } else {
            val slDistPct = if (candidatePlan.entryPrice > 0.0) {
                abs(candidatePlan.entryPrice - candidatePlan.stopLoss) / candidatePlan.entryPrice * 100.0
            } else 0.0
            if (slDistPct !in 0.35..5.5) {
                blockReasons += SignalBlockReason(
                    code = "INVALID_SL_BOUNDS",
                    category = SignalBlockCategory.HARD_SAFETY_GATE,
                    message = "Stop-loss distance ${String.format(Locale.US, "%.2f", slDistPct)}% outside [0.35%, 5.5%]."
                )
            }
            val rrOk = if (candidatePlan.supportedTakeProfitCount >= 2) {
                candidatePlan.netRiskRewardTp2 >= minNetRr && candidatePlan.netRiskRewardTp1 >= 1.0
            } else {
                candidatePlan.netRiskRewardTp1 >= minNetRr
            }
            if (!rrOk) {
                blockReasons += SignalBlockReason(
                    code = "POOR_NET_RISK_REWARD",
                    category = SignalBlockCategory.HARD_SAFETY_GATE,
                    message = "Net R:R after fees/slippage/funding below ${String.format(Locale.US, "%.1f", minNetRr)}R."
                )
            }
        }
        if (!obstacleAssessment.passed) {
            blockReasons += SignalBlockReason(
                code = "OPPOSING_OBSTACLE_WALL",
                category = SignalBlockCategory.QUALITY_CONTROL,
                message = obstacleAssessment.reason
            )
        }
        if (trendReversal?.invalidationTriggered == true) {
            blockReasons += SignalBlockReason(
                code = "ACTIVE_STRUCTURAL_INVALIDATION",
                category = SignalBlockCategory.HARD_SAFETY_GATE,
                message = trendReversal.invalidationReason ?: "Confirmed structural invalidation against setup."
            )
        }
        if (elliottBlocksSignal && elliottBlockReason != null) {
            blockReasons += SignalBlockReason(
                code = "ELLIOTT_INVALIDATION_BLOCK",
                category = SignalBlockCategory.QUALITY_CONTROL,
                message = elliottBlockReason
            )
        }
        confirmationConflicts.forEach { msg ->
            if (!msg.startsWith("Multi-Timeframe")) {
                blockReasons += SignalBlockReason(
                    code = "INSTITUTIONAL_CONFLICT",
                    category = SignalBlockCategory.QUALITY_CONTROL,
                    message = msg
                )
            }
        }

        val absExtAtr = abs(preResult.lifecycleReport.extensionAtr)
        val lcStage = preResult.lifecycleReport.stage
        val isTrendFollowing = preResult.selectedStrategy == AdaptiveStrategyType.BULLISH_TREND_FOLLOWING ||
            preResult.selectedStrategy == AdaptiveStrategyType.BEARISH_TREND_FOLLOWING
        val lateEntryDetected = smartEntryTiming.timingState == SmartEntryTimingState.WAIT_PULLBACK ||
            (isTrendFollowing && (lcStage == TrendLifecycleStage.TREND_EXHAUSTION || lcStage == TrendLifecycleStage.EXHAUSTED_TREND)) ||
            (absExtAtr >= 2.4 && abs(momentumReport.priceVsEma20Pct) >= 2.0) ||
            abs(momentumReport.priceVsEma20Pct) >= 3.2
        val lateEntryWarning = if (lateEntryDetected) {
            "Late/extended entry warning: price ${String.format(Locale.US, "%.2f", absExtAtr)}x ATR (${String.format(Locale.US, "%+.2f", momentumReport.priceVsEma20Pct)}%) from EMA20 [${lcStage.label}]."
        } else null

        if (lateEntryDetected && isTrendFollowing) {
            blockReasons += SignalBlockReason(
                code = "LATE_ENTRY_EXTENSION_BLOCK",
                category = SignalBlockCategory.QUALITY_CONTROL,
                message = lateEntryWarning ?: "Price overextended away from EMA20/structure."
            )
        }

        val distinctBlocks = blockReasons.distinctBy { it.code + ":" + it.message }
        val candidateDirection = if (!preResult.candidateIsShort) {
            HighAccuracyDecision.CONFIRMED_LONG
        } else {
            HighAccuracyDecision.CONFIRMED_SHORT
        }
        val tps = candidatePlan?.let { p ->
            buildList {
                add(p.takeProfit1)
                if (p.supportedTakeProfitCount >= 2) add(p.takeProfit2)
                if (p.supportedTakeProfitCount >= 3) add(p.takeProfit3)
            }
        } ?: emptyList()

        val summary = buildString {
            append("${preResult.selectedStrategy.label} -> ${finalOutcome.label}")
            append(" | ${preResult.contextualRegimeReport.regime.label}")
            append(" | ${preResult.lifecycleReport.stage.label}")
            append(" | Score ${preResult.weightProfile.normalizedScore}/100")
            if (distinctBlocks.isNotEmpty()) append(" | Block: ${distinctBlocks.first().code}")
        }

        return AdaptiveDecisionReport(
            selectedStrategy = preResult.selectedStrategy,
            candidateDirection = candidateDirection,
            finalOutcome = finalOutcome,
            regime = preResult.contextualRegimeReport.regime,
            regimeConfidence = preResult.contextualRegimeReport.confidenceScore,
            directionalBias = preResult.contextualRegimeReport.directionalBias,
            volatilityCondition = preResult.contextualRegimeReport.volatilityCondition,
            trendStrength = preResult.contextualRegimeReport.trendStrength,
            lifecycleReport = preResult.lifecycleReport,
            mtfAssessment = preResult.mtfAssessment,
            weightProfile = preResult.weightProfile,
            strategyConfidence = preResult.weightProfile.normalizedScore,
            entryQuality = smartEntryTiming.entryQualityScore,
            entryTrigger = preResult.entryTriggerType,
            entryPrice = candidatePlan?.entryPrice,
            stopLoss = candidatePlan?.stopLoss,
            takeProfits = tps,
            netRiskReward = candidatePlan?.netRiskRewardTp2 ?: candidatePlan?.netRiskRewardTp1,
            lateEntryDetected = lateEntryDetected,
            lateEntryWarning = lateEntryWarning,
            reversalRiskLevel = trendReversal?.riskLevel ?: ReversalRiskLevel.LOW,
            blockReasons = distinctBlocks,
            missingConfirmations = missingConfirmations,
            evaluatedStrategies = preResult.evaluatedStrategies.map { it.toReport() },
            timestampMillis = closedCandleTimeMillis,
            timeframe = entryTimeframe,
            summary = summary,
            historicalEvidenceImpact = preResult.historicalEvidenceImpact
        )
    }
}
