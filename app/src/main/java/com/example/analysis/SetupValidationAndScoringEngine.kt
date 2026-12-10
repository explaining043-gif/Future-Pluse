package com.example.analysis

import com.example.model.AdaptiveDecisionReport
import com.example.model.AdaptiveStrategyType
import com.example.model.BotConfig
import com.example.model.BreakoutDirection
import com.example.model.Candle
import com.example.model.CandlePatternType
import com.example.model.CandlestickDirection
import com.example.model.CandlestickPatternState
import com.example.model.CategoryScore
import com.example.model.ElliottWaveAnalysis
import com.example.model.EntryTriggerType
import com.example.model.ExplainableAnalysisReport
import com.example.model.FailedBreakoutAnalysis
import com.example.model.FinalSignalOutcome
import com.example.model.HardRejectionReason
import com.example.model.HighAccuracyDecision
import com.example.model.LayeredScoreBreakdown
import com.example.model.LiquidityAnalysis
import com.example.model.MarketRegime8
import com.example.model.MarketRegimeReport
import com.example.model.MarketStructureState
import com.example.model.MomentumVolumeReport
import com.example.model.MultiTimeframeStructureReport
import com.example.model.NetTradePlan
import com.example.model.ObstacleDecision
import com.example.model.OpenInterestAnalysis
import com.example.model.OrderFlowAnalysis
import com.example.model.PatternDetectionReport
import com.example.model.PatternState
import com.example.model.PriceActionSetup
import com.example.model.ScorePenalty
import com.example.model.SetupCriterionResult
import com.example.model.SetupTier
import com.example.model.SignalGateResult
import com.example.model.SmartEntryTimingAnalysis
import com.example.model.SmartEntryTimingState
import com.example.model.SmartMoneyAnalysis
import com.example.model.SrReactionType
import com.example.model.StrategyPermission
import com.example.model.StructuralObstacleAssessment
import com.example.model.StructuralTargetLevel
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TimeframeTrendStatus
import com.example.model.TrendReversalAnalysis
import com.example.model.ZoneLiquidityReport
import com.example.ui.components.formatPrice
import java.util.Locale
import kotlin.math.abs

/**
 * Layers 6, 7, 9 & Phase 4:
 * - Evaluates 10 Setup Criteria & explicit Closed-Candle Entry Triggers (Layer 6).
 * - Computes 8-category weighted score totaling 100 pts (10, 15, 15, 15, 10, 10, 10, 15)
 *   with explicit penalties & anti-double-counting (Layer 7).
 * - Applies non-overridable Hard Rejection overrides & maps to the 6-state FinalSignalOutcome (Layer 9).
 * - Produces the 16-item ExplainableAnalysisReport directly from computed outputs (Phase 4).
 */
object SetupValidationAndScoringEngine {

    data class EvaluationBundle(
        val entryTriggerType: EntryTriggerType,
        val entryTriggerDetail: String,
        val setupCriteria: List<SetupCriterionResult>,
        val scoreBreakdown: LayeredScoreBreakdown,
        val finalOutcome: FinalSignalOutcome,
        val waitMissingConfirmation: String?,
        val report: ExplainableAnalysisReport
    )

    fun evaluate(
        symbol: String,
        entryTimeframe: Timeframe,
        evaluatedAtMillis: Long,
        closedEntryCandles: List<Candle>,
        candidateIsShort: Boolean,
        isSpotFallback: Boolean,
        hasMtfConsensus: Boolean,
        ticker: TickerSnapshot,
        config: BotConfig,
        regimeReport: MarketRegimeReport,
        mtfReport: MultiTimeframeStructureReport,
        zoneReport: ZoneLiquidityReport,
        patternReport: PatternDetectionReport,
        momentumReport: MomentumVolumeReport,
        entryStatus: TimeframeTrendStatus,
        entryPa: PriceActionSetup,
        liquidity: LiquidityAnalysis,
        smc: SmartMoneyAnalysis,
        obstacleAssessment: StructuralObstacleAssessment,
        orderFlow: OrderFlowAnalysis,
        openInterest: OpenInterestAnalysis,
        failedBreakout: FailedBreakoutAnalysis?,
        trendReversal: TrendReversalAnalysis?,
        smartEntryTiming: SmartEntryTimingAnalysis,
        strictGates: List<SignalGateResult> = emptyList(),
        confirmationConflicts: List<String>,
        candidatePlan: NetTradePlan?,
        calibratedProb: Int?,
        calibrationSampleCount: Int,
        calibrationNote: String,
        elliottWave: ElliottWaveAnalysis? = null,
        adaptivePreResult: AdaptiveTrendIntelligenceController.PreTimingPlanResult? = null,
        dataValid: Boolean = !isSpotFallback
    ): EvaluationBundle {
        val (triggerType, triggerDetail) = resolveEntryTrigger(
            isShort = candidateIsShort,
            entryPa = entryPa,
            liquidity = liquidity,
            patternReport = patternReport,
            mtfReport = mtfReport,
            entryTimeframe = entryTimeframe
        )

        val setupDetailForTrigger = mtfReport.timeframeDetails.firstOrNull { it.timeframe == entryTimeframe }
        val isAlignedStrongTrend = (!candidateIsShort && regimeReport.regime == MarketRegime8.STRONG_BULLISH_TREND) ||
            (candidateIsShort && regimeReport.regime == MarketRegime8.STRONG_BEARISH_TREND)
        val isChochEvent = setupDetailForTrigger?.lastStructureEvent?.type?.let {
            it == com.example.model.StructureBreakType.CHOCH_BULLISH ||
                it == com.example.model.StructureBreakType.CHOCH_BEARISH
        } == true

        val selectedAdaptiveStrategy = adaptivePreResult?.selectedStrategy
        val isReversalStrategy = selectedAdaptiveStrategy == AdaptiveStrategyType.BULLISH_REVERSAL ||
            selectedAdaptiveStrategy == AdaptiveStrategyType.BEARISH_REVERSAL
        val isBreakoutStrategy = selectedAdaptiveStrategy == AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT
        val isRangeStrategy = selectedAdaptiveStrategy == AdaptiveStrategyType.RANGE_MARKET

        val inferredStrategy = when {
            isReversalStrategy -> StrategyPermission.REVERSAL_CHOCH_SWEEP
            isBreakoutStrategy -> StrategyPermission.BREAKOUT_CONTINUATION
            isRangeStrategy -> StrategyPermission.MEAN_REVERSION_SR
            else -> when (triggerType) {
                EntryTriggerType.CONFIRMED_BREAKOUT,
                EntryTriggerType.PATTERN_BREAKOUT -> StrategyPermission.BREAKOUT_CONTINUATION
                EntryTriggerType.BREAKOUT_RETEST -> StrategyPermission.TREND_FOLLOWING_PULLBACK
                EntryTriggerType.SR_REJECTION -> if (regimeReport.regime == MarketRegime8.RANGE_BOUND) {
                    StrategyPermission.MEAN_REVERSION_SR
                } else {
                    StrategyPermission.TREND_FOLLOWING_PULLBACK
                }
                EntryTriggerType.LIQUIDITY_SWEEP_CONFIRMATION -> if (isAlignedStrongTrend) {
                    StrategyPermission.TREND_FOLLOWING_PULLBACK
                } else {
                    StrategyPermission.REVERSAL_CHOCH_SWEEP
                }
                EntryTriggerType.BOS_CHOCH_CONFIRMATION -> if (isAlignedStrongTrend && !isChochEvent) {
                    StrategyPermission.TREND_FOLLOWING_PULLBACK
                } else {
                    StrategyPermission.REVERSAL_CHOCH_SWEEP
                }
                EntryTriggerType.NONE -> StrategyPermission.TREND_FOLLOWING_PULLBACK
            }
        }

        val activeRegimePerms = adaptivePreResult?.contextualRegimeReport?.contextualStrategies
            ?: regimeReport.contextualStrategies
        val regimePermits = regimeReport.regime != MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA &&
            (inferredStrategy in activeRegimePerms ||
                ((regimeReport.regime == MarketRegime8.WEAK_TREND ||
                    (regimeReport.regime == MarketRegime8.TREND_TRANSITION && (hasMtfConsensus || adaptivePreResult?.mtfAssessment?.allowsCandidate == true))) &&
                    triggerType != EntryTriggerType.NONE) ||
                selectedAdaptiveStrategy == AdaptiveStrategyType.HIGH_VOLATILITY)

        val isOverextended = abs(momentumReport.priceVsEma20Pct) > 4.5 ||
            (smartEntryTiming.timingState == SmartEntryTimingState.WAIT_PULLBACK && abs(momentumReport.priceVsEma20Pct) > 2.8)
        val noExtremeChasing = !isOverextended

        val minNetRr = config.minNetRiskRewardRatio.coerceAtLeast(1.0)
        val rrPassed = candidatePlan != null && if (candidatePlan.supportedTakeProfitCount >= 2) {
            candidatePlan.netRiskRewardTp2 >= minNetRr && candidatePlan.netRiskRewardTp1 >= 1.0
        } else {
            candidatePlan.netRiskRewardTp1 >= minNetRr
        }

        val slDistancePct = if (candidatePlan != null && candidatePlan.entryPrice > 0.0) {
            abs(candidatePlan.entryPrice - candidatePlan.stopLoss) / candidatePlan.entryPrice * 100.0
        } else 0.0
        val slValid = candidatePlan != null && slDistancePct in 0.35..5.5
        val noDataIssues = dataValid && !isSpotFallback
        val momGateOk = if (isReversalStrategy) {
            if (!candidateIsShort) {
                (momentumReport.macdHist > 0.0 ||
                    momentumReport.macdHist > entryStatus.macdHist ||
                    momentumReport.rsiDivergence.contains("Bull", ignoreCase = true)) &&
                    momentumReport.rsi14 in 24.0..70.0
            } else {
                (momentumReport.macdHist < 0.0 ||
                    momentumReport.macdHist < entryStatus.macdHist ||
                    momentumReport.rsiDivergence.contains("Bear", ignoreCase = true)) &&
                    momentumReport.rsi14 in 30.0..76.0
            }
        } else {
            if (!candidateIsShort) {
                momentumReport.macdHist > 0.0 && momentumReport.rsi14 in 40.0..72.0
            } else {
                momentumReport.macdHist < 0.0 && momentumReport.rsi14 in 28.0..60.0
            }
        }
        val volGateOk = momentumReport.volumeRatio >= 0.85

        val adaptiveMtfAllows = adaptivePreResult?.mtfAssessment?.let {
            it.allowsCandidate && !it.conflictBlocksStrategy
        } ?: false
        val adaptiveMtfConflict = adaptivePreResult?.mtfAssessment?.conflictBlocksStrategy ?: true

        val obstacleReject = obstacleAssessment.decision == ObstacleDecision.REJECT ||
            (!obstacleAssessment.passed && obstacleAssessment.decision != ObstacleDecision.WAIT)
        val obstacleWait = obstacleAssessment.decision == ObstacleDecision.WAIT
        val opposingTrapBlocked = (!candidateIsShort && failedBreakout?.hasActiveBullTrap == true) ||
            (candidateIsShort && failedBreakout?.hasActiveBearTrap == true) ||
            trendReversal?.invalidationTriggered == true
        val structuralConflictsOnly = confirmationConflicts.filter {
            !it.startsWith("Multi-Timeframe") && !it.startsWith("Institutional weighted confirmation")
        }
        val weightedThresholdFailed = confirmationConflicts.any {
            it.startsWith("Institutional weighted confirmation")
        }
        val noContradiction = !obstacleReject &&
            !opposingTrapBlocked &&
            structuralConflictsOnly.isEmpty()

        val setupCriteria = listOf(
            SetupCriterionResult(1, "Market Regime & Strategy Suitability", regimePermits,
                if (regimePermits) "${regimeReport.regime.label} permits ${selectedAdaptiveStrategy?.label ?: inferredStrategy.name}" else "${regimeReport.regime.label} prohibits ${selectedAdaptiveStrategy?.label ?: inferredStrategy.name}"),
            SetupCriterionResult(2, "Adaptive MTF Role Alignment", adaptiveMtfAllows && adaptivePreResult?.mtfAssessment?.requiresWait != true,
                adaptivePreResult?.mtfAssessment?.explanation ?: mtfReport.conflicts.firstOrNull()?.description ?: "MTF bias ${mtfReport.overallStructuralBias.label} aligned"),
            SetupCriterionResult(3, "Market Structure & Lifecycle Shift",
                (!candidateIsShort && entryPa.structure != MarketStructureState.DOWNTREND_LH_LL) ||
                    (candidateIsShort && entryPa.structure != MarketStructureState.UPTREND_HH_HL) ||
                    (isReversalStrategy && adaptivePreResult?.lifecycleReport?.hasChochShift == true),
                "Structure ${entryPa.structure.label} • Lifecycle ${adaptivePreResult?.lifecycleReport?.stage?.label ?: "N/A"}"),
            SetupCriterionResult(4, "Key Level / Liquidity Context",
                zoneReport.nearestSupportZone != null || zoneReport.nearestResistanceZone != null || entryPa.confirmedBreakout != BreakoutDirection.NONE,
                zoneReport.summary),
            SetupCriterionResult(5, "Closed-Candle Entry Trigger", triggerType != EntryTriggerType.NONE,
                triggerDetail),
            SetupCriterionResult(6, "Strategy Momentum Confirmation", momGateOk,
                "RSI ${String.format(Locale.US, "%.1f", momentumReport.rsi14)} • MACD Hist ${String.format(Locale.US, "%.4f", momentumReport.macdHist)}"),
            SetupCriterionResult(7, "Volume Confirmation", volGateOk, momentumReport.volumeState),
            SetupCriterionResult(8, "Anti-Chasing / Lifecycle Extension", noExtremeChasing && !(isTrendFollowingStrategy(selectedAdaptiveStrategy) && adaptivePreResult?.lifecycleReport?.blocksNewContinuation == true),
                "Smart Entry: ${smartEntryTiming.timingState.label} (${String.format(Locale.US, "%.2f", momentumReport.priceVsEma20Pct)}% vs EMA20)"),
            SetupCriterionResult(9, "Structural SL & Net Risk-Reward", slValid && rrPassed,
                if (candidatePlan != null) "Net TP1 ${String.format(Locale.US, "%.2f", candidatePlan.netRiskRewardTp1)}R / TP2 ${String.format(Locale.US, "%.2f", candidatePlan.netRiskRewardTp2)}R" else "Trade plan unavailable"),
            SetupCriterionResult(10, "Structural Obstacle & Trap Check", obstacleAssessment.passed && !opposingTrapBlocked && confirmationConflicts.none { !it.startsWith("Multi-Timeframe") },
                trendReversal?.invalidationReason ?: obstacleAssessment.reason)
        )

        // Exact 8 Weighted Scoring Categories (10 + 15 + 15 + 15 + 10 + 10 + 10 + 15 = 100)
        val cat1Regime = computeRegimeScore(regimeReport, regimePermits) // 10
        val cat2Htf = if (adaptivePreResult != null && !adaptivePreResult.mtfAssessment.conflictBlocksStrategy) {
            val mtfPct = adaptivePreResult.mtfAssessment.alignmentScore
            when {
                hasMtfConsensus && !mtfReport.hasMajorConflict -> computeHtfScore(candidateIsShort, mtfReport, true)
                mtfPct >= 80 -> 13
                mtfPct >= 60 -> 11
                else -> 8
            }
        } else {
            computeHtfScore(candidateIsShort, mtfReport, hasMtfConsensus)
        } // 15
        val cat3Structure = computeStructureScore(candidateIsShort, entryPa, mtfReport, entryTimeframe) // 15
        val cat4ZoneLiq = computeZoneLiquidityScore(candidateIsShort, zoneReport, entryPa, liquidity, smc) // 15
        val rawWaveAdj = elliottWave?.signalImpact?.confluenceAdjustment?.coerceIn(-8, 6) ?: 0
        val waveCatBoost = if (rawWaveAdj > 0) rawWaveAdj else 0
        val cat5PatternBase = computePatternScore(candidateIsShort, patternReport, entryPa) // 10
        val cat5Pattern = (cat5PatternBase + waveCatBoost).coerceIn(0, 10)
        val cat6Momentum = computeMomentumScore(candidateIsShort, momentumReport, entryStatus, isReversalStrategy) // 10
        val cat7Volume = computeVolumeScore(momentumReport.volumeRatio, orderFlow) // 10
        val cat8Trigger = computeTriggerScore(triggerType, smartEntryTiming, regimeReport.regime, isOverextended) // 15

        val patternSummaryWithWave = if (waveCatBoost > 0) "${patternReport.summary} • Wave +$waveCatBoost" else patternReport.summary
        val categories = listOf(
            CategoryScore("Market Regime Suitability", cat1Regime, 10, regimeReport.regime.label),
            CategoryScore("Higher-Timeframe Alignment", cat2Htf, 15, "${mtfReport.overallStructuralBias.label} (${mtfReport.alignmentScore}%)"),
            CategoryScore("Market Structure Quality", cat3Structure, 15, entryPa.structure.label),
            CategoryScore("S&R & Liquidity Quality", cat4ZoneLiq, 15, zoneReport.summary),
            CategoryScore("Chart & Candle Patterns", cat5Pattern, 10, patternSummaryWithWave),
            CategoryScore("Momentum Confirmation", cat6Momentum, 10, "RSI ${String.format(Locale.US, "%.1f", momentumReport.rsi14)} • MACD"),
            CategoryScore("Volume Confirmation", cat7Volume, 10, momentumReport.volumeState),
            CategoryScore("Entry Trigger Quality", cat8Trigger, 15, "${triggerType.label} • ${smartEntryTiming.timingState.label}")
        )

        val rawScore = categories.sumOf { it.score }.coerceIn(0, 100)
        val hasOpposingConfirmedCandle = patternReport.candlestickPatterns.any {
            val opposingDir = if (!candidateIsShort) CandlestickDirection.BEARISH else CandlestickDirection.BULLISH
            it.direction == opposingDir &&
                it.patternState == CandlestickPatternState.CONFIRMED_PATTERN &&
                it.qualityScore >= 70
        }
        val basePenalties = buildPenalties(
            candidateIsShort = candidateIsShort,
            momentumReport = momentumReport,
            mtfReport = mtfReport,
            smartEntryTiming = smartEntryTiming,
            openInterest = openInterest,
            failedBreakout = failedBreakout,
            hasPattern = patternReport.primaryConfirmedPattern != null,
            hasOpposingCandle = hasOpposingConfirmedCandle
        )
        val penalties = if (rawWaveAdj < 0 && elliottWave != null) {
            basePenalties + ScorePenalty(
                code = "ELLIOTT_HEADWIND",
                pointsDeducted = (-rawWaveAdj).coerceIn(1, 8),
                reason = elliottWave.signalImpact.summary
            )
        } else {
            basePenalties
        }
        val totalPenalty = penalties.sumOf { it.pointsDeducted }.coerceIn(0, 35)
        val baseFinalScore = (rawScore - totalPenalty).coerceIn(0, 100)
        val isTrendContinuation = isTrendFollowingStrategy(selectedAdaptiveStrategy)
        val finalScore = if (
            adaptivePreResult != null &&
            !isTrendContinuation &&
            adaptiveMtfAllows &&
            adaptivePreResult.strategyConfirmationBlocks.isEmpty() &&
            triggerType != EntryTriggerType.NONE
        ) {
            maxOf(baseFinalScore, (adaptivePreResult.weightProfile.normalizedScore - (totalPenalty / 2)).coerceIn(0, 100))
        } else {
            baseFinalScore
        }

        val lifecycleBlocksContinuation = isTrendContinuation &&
            adaptivePreResult?.lifecycleReport?.blocksNewContinuation == true

        // Hard Rejection Overrides (Independent Safety Firewall — never bypassed by score)
        val hardRejections = buildList {
            if (!noDataIssues && !isSpotFallback) add(HardRejectionReason.DATA_UNAVAILABLE)
            if (isSpotFallback) add(HardRejectionReason.SPOT_FALLBACK_ACTIVE)
            if (adaptiveMtfConflict) add(HardRejectionReason.MAJOR_HTF_CONFLICT)
            if (!regimePermits) add(HardRejectionReason.REGIME_MISMATCH)
            if (isOverextended) {
                add(HardRejectionReason.EXTREME_OVEREXTENSION)
            }
            if (triggerType == EntryTriggerType.NONE) add(HardRejectionReason.NO_CONFIRMED_TRIGGER)
            if (!slValid || candidatePlan == null) add(HardRejectionReason.MISSING_INVALIDATION_OR_SL)
            if (!rrPassed) add(HardRejectionReason.POOR_NET_RISK_REWARD)
            if (obstacleReject) add(HardRejectionReason.OPPOSING_OBSTACLE_WALL)
            if (trendReversal?.invalidationTriggered == true ||
                elliottWave?.signalImpact?.waveBlocksSignal == true ||
                (!candidateIsShort && failedBreakout?.hasActiveBullTrap == true) ||
                (candidateIsShort && failedBreakout?.hasActiveBearTrap == true) ||
                structuralConflictsOnly.isNotEmpty()
            ) {
                add(HardRejectionReason.TREND_REVERSAL_INVALIDATION)
            }
        }.distinct()

        val threshold = config.highAccuracyScoreThreshold.coerceIn(50, 98)
        val tier = SetupTier.fromScore(
            finalScore,
            hardRejections.isNotEmpty() || obstacleWait || lifecycleBlocksContinuation || weightedThresholdFailed || finalScore < threshold
        )

        val isInvalidated = HardRejectionReason.TREND_REVERSAL_INVALIDATION in hardRejections ||
            HardRejectionReason.OPPOSING_OBSTACLE_WALL in hardRejections

        val isWaitingTrigger = !isSpotFallback &&
            noDataIssues &&
            adaptiveMtfAllows &&
            !adaptiveMtfConflict &&
            !isInvalidated &&
            (adaptivePreResult?.mtfAssessment?.requiresWait == true ||
                obstacleWait ||
                weightedThresholdFailed ||
                lifecycleBlocksContinuation ||
                !adaptivePreResult?.strategyConfirmationBlocks.isNullOrEmpty() ||
                triggerType == EntryTriggerType.NONE ||
                smartEntryTiming.timingState == SmartEntryTimingState.WAIT_PULLBACK ||
                smartEntryTiming.timingState == SmartEntryTimingState.WAIT_CONFIRMATION ||
                regimeReport.regime == MarketRegime8.VOLATILITY_COMPRESSION)

        val adaptiveStrategyReady = if (adaptivePreResult != null) {
            adaptivePreResult.mtfAssessment.allowsCandidate &&
                !adaptivePreResult.mtfAssessment.conflictBlocksStrategy &&
                !adaptivePreResult.mtfAssessment.requiresWait &&
                adaptivePreResult.strategyConfirmationBlocks.isEmpty() &&
                !lifecycleBlocksContinuation &&
                obstacleAssessment.decision == ObstacleDecision.PASS &&
                !weightedThresholdFailed
        } else {
            false
        }

        val allClear = hardRejections.isEmpty() &&
            adaptiveStrategyReady &&
            finalScore >= threshold &&
            smartEntryTiming.timingState == SmartEntryTimingState.ENTER_NOW

        val finalOutcome = when {
            !noDataIssues && !isSpotFallback -> FinalSignalOutcome.DATA_UNAVAILABLE
            isSpotFallback -> FinalSignalOutcome.NO_TRADE
            allClear -> if (!candidateIsShort) FinalSignalOutcome.CONFIRMED_LONG else FinalSignalOutcome.CONFIRMED_SHORT
            isInvalidated -> FinalSignalOutcome.INVALID_SETUP
            isWaitingTrigger && finalScore >= 55 -> FinalSignalOutcome.WAIT
            else -> FinalSignalOutcome.NO_TRADE
        }

        val waitMissing = if (finalOutcome == FinalSignalOutcome.WAIT) {
            when {
                obstacleWait -> obstacleAssessment.reason
                weightedThresholdFailed -> confirmationConflicts.first { it.startsWith("Institutional weighted confirmation") }
                lifecycleBlocksContinuation ->
                    "Trend ${adaptivePreResult?.lifecycleReport?.stage?.label ?: "overextended"}: wait for pullback or structural reset before continuation entry."
                !adaptivePreResult?.strategyConfirmationBlocks.isNullOrEmpty() ->
                    adaptivePreResult!!.strategyConfirmationBlocks.first().message
                adaptivePreResult?.mtfAssessment?.requiresWait == true ->
                    adaptivePreResult.mtfAssessment.explanation
                regimeReport.regime == MarketRegime8.VOLATILITY_COMPRESSION ->
                    "Wait for closed-candle volatility squeeze breakout with >= 1.25x volume"
                triggerType == EntryTriggerType.NONE ->
                    "Wait for closed-bar breakout, retest hold, sweep reclaim, or S&R rejection candle"
                else ->
                    smartEntryTiming.confirmationCondition ?: smartEntryTiming.summary
            }
        } else null

        val scoreBreakdown = LayeredScoreBreakdown(
            categories = categories,
            rawScore = rawScore,
            penalties = penalties,
            totalPenalty = totalPenalty,
            finalScore = finalScore,
            tier = tier,
            hardRejections = hardRejections
        )

        val setupDetail = mtfReport.timeframeDetails.firstOrNull { it.timeframe == entryTimeframe }
        val invText = candidatePlan?.invalidationCondition ?: buildString {
            val invLvl = if (!candidateIsShort) setupDetail?.bullishInvalidationLevel else setupDetail?.bearishInvalidationLevel
            append(if (!candidateIsShort) "Closed bar below swing low " else "Closed bar above swing high ")
            append(invLvl?.let { formatPrice(it) } ?: "structure anchor")
        }

        val supportedTps = if (candidatePlan != null) {
            buildList {
                add(StructuralTargetLevel(1, candidatePlan.takeProfit1, candidatePlan.tp1Rationale.ifBlank { "TP1 target" }))
                if (candidatePlan.supportedTakeProfitCount >= 2 && candidatePlan.tp2Rationale != null) {
                    add(StructuralTargetLevel(2, candidatePlan.takeProfit2, candidatePlan.tp2Rationale))
                }
                if (candidatePlan.supportedTakeProfitCount >= 3 && candidatePlan.tp3Rationale != null) {
                    add(StructuralTargetLevel(3, candidatePlan.takeProfit3, candidatePlan.tp3Rationale))
                }
            }
        } else emptyList()

        val structureSummary = buildString {
            append("${entryPa.structure.label} on ${entryTimeframe.label}")
            setupDetail?.lastStructureEvent?.let {
                append(" • ${it.type.label} @ ${formatPrice(it.brokenLevel)} (${it.ageBars}b ago)")
            }
            setupDetail?.trendlineBreak?.let { append(" • ${it.description}") }
        }

        val report = ExplainableAnalysisReport(
            symbol = symbol,
            entryTimeframe = entryTimeframe,
            evaluatedAtMillis = evaluatedAtMillis,
            closedCandleTimeMillis = closedEntryCandles.lastOrNull()?.closeTime ?: evaluatedAtMillis,
            regimeReport = regimeReport,
            mtfReport = mtfReport,
            structureSummary = structureSummary,
            zoneReport = zoneReport,
            patternReport = patternReport,
            momentumReport = momentumReport,
            entryTriggerType = triggerType,
            entryTriggerDetail = triggerDetail,
            setupCriteria = setupCriteria,
            scoreBreakdown = scoreBreakdown,
            hardRejections = hardRejections,
            finalOutcome = finalOutcome,
            waitMissingConfirmation = waitMissing,
            entryPrice = candidatePlan?.entryPrice,
            entryZoneLow = candidatePlan?.entryZoneLow,
            entryZoneHigh = candidatePlan?.entryZoneHigh,
            entryDeviationPct = candidatePlan?.entryDeviationPct,
            stopLoss = candidatePlan?.stopLoss,
            stopLossRationale = candidatePlan?.stopLossRationale,
            takeProfitTargets = supportedTps,
            grossRiskRewardTp1 = candidatePlan?.grossRiskRewardTp1,
            netRiskRewardTp1 = candidatePlan?.netRiskRewardTp1,
            grossRiskRewardTp2 = if ((candidatePlan?.supportedTakeProfitCount ?: 0) >= 2) candidatePlan?.grossRiskRewardTp2 else null,
            netRiskRewardTp2 = if ((candidatePlan?.supportedTakeProfitCount ?: 0) >= 2) candidatePlan?.netRiskRewardTp2 else null,
            suggestedNotionalUsd = candidatePlan?.notionalUsd,
            requiredMarginUsd = candidatePlan?.requiredMarginUsd,
            riskWarnings = candidatePlan?.riskWarnings ?: emptyList(),
            invalidationCondition = invText,
            calibratedWinProbabilityPct = calibratedProb,
            calibrationSampleCount = calibrationSampleCount,
            calibrationNote = calibrationNote,
            uncertaintyDisclosure = "Setup Score ($finalScore/100) measures structural/indicator confluence—NOT win probability. Futures trading carries liquidation risk."
        )

        return EvaluationBundle(
            entryTriggerType = triggerType,
            entryTriggerDetail = triggerDetail,
            setupCriteria = setupCriteria,
            scoreBreakdown = scoreBreakdown,
            finalOutcome = finalOutcome,
            waitMissingConfirmation = waitMissing,
            report = report
        )
    }

    internal fun resolveEntryTrigger(
        isShort: Boolean,
        entryPa: PriceActionSetup,
        liquidity: LiquidityAnalysis,
        patternReport: PatternDetectionReport,
        mtfReport: MultiTimeframeStructureReport,
        entryTimeframe: Timeframe
    ): Pair<EntryTriggerType, String> {
        val hasRetest = (!isShort && entryPa.breakoutRetest == BreakoutDirection.BULLISH) ||
            (isShort && entryPa.breakoutRetest == BreakoutDirection.BEARISH)
        if (hasRetest) {
            return EntryTriggerType.BREAKOUT_RETEST to "Closed-candle breakout-retest hold on ${entryTimeframe.label}"
        }

        val sweep = liquidity.latestSweep
        val hasBreakout = (!isShort && entryPa.confirmedBreakout == BreakoutDirection.BULLISH) ||
            (isShort && entryPa.confirmedBreakout == BreakoutDirection.BEARISH)

        if (sweep != null && sweep.confirmedByClose && sweep.sweepBarAge == 0 &&
            ((!isShort && sweep.isBullishReclaim) || (isShort && !sweep.isBullishReclaim))
        ) {
            return EntryTriggerType.LIQUIDITY_SWEEP_CONFIRMATION to
                "Confirmed ${sweep.poolType.label} sweep + reclaim close (0b ago)"
        }

        val pat = patternReport.primaryConfirmedPattern
        if (pat != null && pat.directionIsShort == isShort &&
            (pat.state == PatternState.CONFIRMED_BREAKOUT || pat.state == PatternState.RETESTING_BREAKOUT)
        ) {
            return EntryTriggerType.PATTERN_BREAKOUT to
                "Confirmed ${pat.kind.label} breakout close @ ${formatPrice(pat.breakoutLevel)}"
        }

        if (hasBreakout) {
            return EntryTriggerType.CONFIRMED_BREAKOUT to "Closed-candle structural breakout on ${entryTimeframe.label}"
        }

        if (sweep != null && sweep.confirmedByClose && sweep.sweepBarAge <= 3 &&
            ((!isShort && sweep.isBullishReclaim) || (isShort && !sweep.isBullishReclaim))
        ) {
            return EntryTriggerType.LIQUIDITY_SWEEP_CONFIRMATION to
                "Confirmed ${sweep.poolType.label} sweep + reclaim close (${sweep.sweepBarAge}b ago)"
        }

        val hasSr = (!isShort && entryPa.srReaction == SrReactionType.SUPPORT_BOUNCE) ||
            (isShort && entryPa.srReaction == SrReactionType.RESISTANCE_REJECTION)
        val wantCandleDir = if (!isShort) CandlestickDirection.BULLISH else CandlestickDirection.BEARISH
        val hasCandle = entryPa.candlePatternDirection == wantCandleDir &&
            entryPa.candlePatternState == CandlestickPatternState.CONFIRMED_PATTERN
        if (hasSr || hasCandle) {
            return EntryTriggerType.SR_REJECTION to
                "${entryPa.srReaction.label} / ${if (hasCandle) entryPa.candlePattern.label else "S&R close"} closed-bar reaction"
        }

        val setupStruct = mtfReport.timeframeDetails.firstOrNull { it.timeframe == entryTimeframe }
        val evt = setupStruct?.lastStructureEvent
        val tlBreak = setupStruct?.trendlineBreak
        if ((evt != null && evt.ageBars <= 4 && ((!isShort && evt.type.isBullish) || (isShort && evt.type.isBearish))) ||
            (tlBreak != null && tlBreak.brokenAbove == !isShort && tlBreak.barAge <= 3)
        ) {
            return EntryTriggerType.BOS_CHOCH_CONFIRMATION to
                (tlBreak?.description ?: "${evt!!.type.label} @ ${formatPrice(evt.brokenLevel)}")
        }

        return EntryTriggerType.NONE to "Awaiting closed-candle breakout, retest, sweep reclaim, or S&R rejection"
    }

    private fun computeRegimeScore(report: MarketRegimeReport, permitted: Boolean): Int = when {
        report.regime == MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA -> 0
        !permitted -> 2
        report.regime == MarketRegime8.STRONG_BULLISH_TREND ||
            report.regime == MarketRegime8.STRONG_BEARISH_TREND -> 10
        report.regime == MarketRegime8.WEAK_TREND -> 8
        report.regime == MarketRegime8.VOLATILITY_COMPRESSION -> 7
        report.regime == MarketRegime8.RANGE_BOUND -> 6
        else -> 5
    }

    private fun computeHtfScore(
        isShort: Boolean,
        mtfReport: MultiTimeframeStructureReport,
        hasMtfConsensus: Boolean
    ): Int {
        if (!hasMtfConsensus) return 4
        val aligned = if (!isShort) mtfReport.overallStructuralBias.isBullish else mtfReport.overallStructuralBias.isBearish
        return when {
            aligned && !mtfReport.hasMajorConflict && mtfReport.alignmentScore >= 85 -> 15
            aligned && !mtfReport.hasMajorConflict -> 13
            aligned -> 9
            else -> 4
        }
    }

    private fun computeStructureScore(
        isShort: Boolean,
        entryPa: PriceActionSetup,
        mtfReport: MultiTimeframeStructureReport,
        entryTimeframe: Timeframe
    ): Int {
        val setupDetail = mtfReport.timeframeDetails.firstOrNull { it.timeframe == entryTimeframe }
        val structOk = (!isShort && entryPa.structure == MarketStructureState.UPTREND_HH_HL) ||
            (isShort && entryPa.structure == MarketStructureState.DOWNTREND_LH_LL)
        val recentEvt = setupDetail?.lastStructureEvent?.let {
            it.ageBars <= 8 && ((!isShort && it.type.isBullish) || (isShort && it.type.isBearish))
        } == true
        val tlAligned = setupDetail?.trendlineBreak?.let { it.brokenAbove == !isShort } == true
        val hasBreakoutOrRetest = (!isShort && (entryPa.confirmedBreakout == BreakoutDirection.BULLISH || entryPa.breakoutRetest == BreakoutDirection.BULLISH)) ||
            (isShort && (entryPa.confirmedBreakout == BreakoutDirection.BEARISH || entryPa.breakoutRetest == BreakoutDirection.BEARISH))
        return when {
            structOk && (recentEvt || tlAligned) -> 15
            structOk -> 13
            recentEvt || tlAligned -> 10
            hasBreakoutOrRetest -> 7
            entryPa.structure == MarketStructureState.TRANSITION -> 6
            else -> 2
        }
    }

    private fun computeZoneLiquidityScore(
        isShort: Boolean,
        zoneReport: ZoneLiquidityReport,
        entryPa: PriceActionSetup,
        liquidity: LiquidityAnalysis,
        smc: SmartMoneyAnalysis
    ): Int {
        val sweep = liquidity.latestSweep?.takeIf {
            it.confirmedByClose && it.sweepBarAge <= 4 &&
                ((!isShort && it.isBullishReclaim) || (isShort && !it.isBullishReclaim))
        }
        val hasRetest = (!isShort && entryPa.breakoutRetest == BreakoutDirection.BULLISH) ||
            (isShort && entryPa.breakoutRetest == BreakoutDirection.BEARISH)
        val hasBreakout = (!isShort && entryPa.confirmedBreakout == BreakoutDirection.BULLISH) ||
            (isShort && entryPa.confirmedBreakout == BreakoutDirection.BEARISH)
        val smcAligned = (!isShort && smc.alignedBullishConfluence) || (isShort && smc.alignedBearishConfluence)
        val nearZone = if (!isShort) {
            zoneReport.nearestSupportZone?.let { it.distanceAtr <= 1.2 } == true
        } else {
            zoneReport.nearestResistanceZone?.let { it.distanceAtr <= 1.2 } == true
        }

        return when {
            sweep != null && (nearZone || smcAligned) -> 15
            hasRetest -> 15
            hasBreakout || sweep != null -> 13
            nearZone && smcAligned -> 12
            nearZone || smcAligned -> 10
            else -> 5
        }
    }

    private fun computePatternScore(
        isShort: Boolean,
        patternReport: PatternDetectionReport,
        entryPa: PriceActionSetup
    ): Int {
        val targetDir = if (!isShort) CandlestickDirection.BULLISH else CandlestickDirection.BEARISH
        val opposingDir = if (!isShort) CandlestickDirection.BEARISH else CandlestickDirection.BULLISH

        val confirmedChart = patternReport.chartPatterns.firstOrNull {
            it.directionIsShort == isShort &&
                (it.state == PatternState.CONFIRMED_BREAKOUT || it.state == PatternState.RETESTING_BREAKOUT)
        }
        val alignedCandle = patternReport.candlestickPatterns.firstOrNull {
            it.direction == targetDir && it.patternState == CandlestickPatternState.CONFIRMED_PATTERN
        }
        val opposingCandle = patternReport.candlestickPatterns.firstOrNull {
            it.direction == opposingDir && it.patternState == CandlestickPatternState.CONFIRMED_PATTERN
        }
        val paAlignedCandle = entryPa.candlePatternDirection == targetDir &&
            entryPa.candlePatternState == CandlestickPatternState.CONFIRMED_PATTERN
        val hasBreakoutOrRetest = (!isShort && (entryPa.confirmedBreakout == BreakoutDirection.BULLISH || entryPa.breakoutRetest == BreakoutDirection.BULLISH)) ||
            (isShort && (entryPa.confirmedBreakout == BreakoutDirection.BEARISH || entryPa.breakoutRetest == BreakoutDirection.BEARISH))

        val base = when {
            confirmedChart != null && alignedCandle != null -> 10
            confirmedChart != null -> 9
            alignedCandle != null && alignedCandle.qualityScore >= 75 -> 8
            alignedCandle != null -> 7
            paAlignedCandle -> 6
            hasBreakoutOrRetest -> 6
            patternReport.chartPatterns.any { it.directionIsShort == isShort } -> 5
            else -> 3
        }
        return if (opposingCandle != null && alignedCandle == null && !paAlignedCandle) {
            (base - 3).coerceAtLeast(0)
        } else {
            base
        }
    }

    private fun computeMomentumScore(
        isShort: Boolean,
        mom: MomentumVolumeReport,
        entryStatus: TimeframeTrendStatus,
        isReversalStrategy: Boolean = false
    ): Int {
        val macdPts = if (!isShort) {
            when {
                mom.macdHist > 0.0 && mom.macdHist > mom.prevMacdHist -> 5
                mom.macdHist > 0.0 -> 4
                mom.macdHist > mom.prevMacdHist -> if (isReversalStrategy) 3 else 2
                else -> 0
            }
        } else {
            when {
                mom.macdHist < 0.0 && mom.macdHist < mom.prevMacdHist -> 5
                mom.macdHist < 0.0 -> 4
                mom.macdHist < mom.prevMacdHist -> if (isReversalStrategy) 3 else 2
                else -> 0
            }
        }
        val rsiPts = if (!isShort) {
            when {
                entryStatus.rsi14 in 48.0..66.0 -> 5
                isReversalStrategy && entryStatus.rsi14 in 28.0..68.0 -> 4
                entryStatus.rsi14 in 42.0..70.0 -> 4
                else -> 0
            }
        } else {
            when {
                entryStatus.rsi14 in 34.0..52.0 -> 5
                isReversalStrategy && entryStatus.rsi14 in 32.0..72.0 -> 4
                entryStatus.rsi14 in 30.0..58.0 -> 4
                else -> 0
            }
        }
        return (macdPts + rsiPts).coerceIn(0, 10)
    }

    private fun computeVolumeScore(volumeRatio: Double, orderFlow: OrderFlowAnalysis): Int {
        val base = when {
            volumeRatio >= 1.5 -> 9
            volumeRatio >= 1.2 -> 8
            volumeRatio >= 1.0 -> 6
            volumeRatio >= 0.75 -> 4
            else -> 1
        }
        val ofBonus = if (orderFlow.volumeAnomalyDetected || (orderFlow.executedDeltaRatio != null && abs(orderFlow.executedDeltaRatio) > 0.15)) 1 else 0
        return (base + ofBonus).coerceIn(0, 10)
    }

    private fun computeTriggerScore(
        triggerType: EntryTriggerType,
        timing: SmartEntryTimingAnalysis,
        regime: MarketRegime8,
        isOverextended: Boolean
    ): Int = when {
        triggerType == EntryTriggerType.NONE -> 0
        isOverextended || timing.timingState == SmartEntryTimingState.WAIT_PULLBACK -> 7
        triggerType == EntryTriggerType.BREAKOUT_RETEST ||
            triggerType == EntryTriggerType.LIQUIDITY_SWEEP_CONFIRMATION -> 15
        triggerType == EntryTriggerType.PATTERN_BREAKOUT ||
            triggerType == EntryTriggerType.CONFIRMED_BREAKOUT -> if (regime == MarketRegime8.HIGH_VOLATILITY) 12 else 14
        triggerType == EntryTriggerType.SR_REJECTION ||
            triggerType == EntryTriggerType.BOS_CHOCH_CONFIRMATION -> 12
        else -> 9
    }

    private fun buildPenalties(
        candidateIsShort: Boolean,
        momentumReport: MomentumVolumeReport,
        mtfReport: MultiTimeframeStructureReport,
        smartEntryTiming: SmartEntryTimingAnalysis,
        openInterest: OpenInterestAnalysis,
        failedBreakout: FailedBreakoutAnalysis?,
        hasPattern: Boolean,
        hasOpposingCandle: Boolean = false
    ): List<ScorePenalty> = buildList {
        val ext = abs(momentumReport.priceVsEma20Pct)
        if (ext in 2.2..4.5) {
            add(ScorePenalty("EXT_EMA20", 6, "Price extended ${String.format(Locale.US, "%.2f", ext)}% from EMA 20"))
        }
        if (mtfReport.conflicts.any { it.severity == "MODERATE" }) {
            add(ScorePenalty("MOD_TF_CONFLICT", 5, "Intermediate vs setup timeframe structure conflict"))
        }
        if (smartEntryTiming.timingState == SmartEntryTimingState.WAIT_PULLBACK) {
            add(ScorePenalty("WAIT_PULLBACK", 6, "Pullback timing advises awaiting cleaner entry"))
        }
        if ((!candidateIsShort && (openInterest.fundingRate ?: 0.0) >= 0.0005) ||
            (candidateIsShort && (openInterest.fundingRate ?: 0.0) <= -0.0005)
        ) {
            add(ScorePenalty("CROWDED_FUNDING", 5, "Elevated funding rate leaning against crowded side"))
        }
        if (failedBreakout?.latestEvent != null && failedBreakout.latestEvent.ageBars <= 4 && !hasPattern) {
            add(ScorePenalty("RECENT_FAKEOUT", 6, "Recent failed breakout whip within 4 bars"))
        }
        if (hasOpposingCandle) {
            add(ScorePenalty("OPPOSING_CANDLE_PATTERN", 5, "Opposing confirmed candlestick pattern against trade direction"))
        }
    }

    private fun isTrendFollowingStrategy(strategy: AdaptiveStrategyType?): Boolean =
        strategy == AdaptiveStrategyType.BULLISH_TREND_FOLLOWING ||
            strategy == AdaptiveStrategyType.BEARISH_TREND_FOLLOWING
}
