package com.example.analysis

import com.example.model.AdaptiveMtfAssessment
import com.example.model.AdaptiveMtfMode
import com.example.model.AdaptiveMtfRole
import com.example.model.AdaptiveMtfRoleAssessment
import com.example.model.AdaptiveStrategyType
import com.example.model.MarketStructureAnalysis
import com.example.model.MarketStructureState
import com.example.model.ReversalProgressionState
import com.example.model.StructureBreakType
import com.example.model.Timeframe
import com.example.model.TimeframeInstitutionalSnapshot
import com.example.model.TimeframeTrendStatus
import com.example.model.TrendLifecycleReport
import com.example.model.TrendLifecycleStage
import java.util.Locale

/**
 * Adaptive Role-Based Multi-Timeframe Intelligence (Part 7).
 * Assigns explicit responsibilities to 1D (Macro), 4H (Main Structure), 1H (Short-Term & Reversal),
 * and 15m (Entry & Execution) (plus optional 5m timing) and evaluates separate rules for:
 * - Trend Continuation
 * - Countertrend Reversal
 * - Range Trading
 * - Breakout Trading
 */
object AdaptiveMtfEngine {

    fun modeFor(strategy: AdaptiveStrategyType): AdaptiveMtfMode = when (strategy) {
        AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
        AdaptiveStrategyType.BEARISH_TREND_FOLLOWING,
        AdaptiveStrategyType.HIGH_VOLATILITY -> AdaptiveMtfMode.TREND_CONTINUATION
        AdaptiveStrategyType.BULLISH_REVERSAL,
        AdaptiveStrategyType.BEARISH_REVERSAL -> AdaptiveMtfMode.COUNTERTREND_REVERSAL
        AdaptiveStrategyType.RANGE_MARKET -> AdaptiveMtfMode.RANGE_TRADING
        AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT -> AdaptiveMtfMode.BREAKOUT_TRADING
    }

    fun roleFor(
        tf: Timeframe,
        entryTimeframe: Timeframe,
        mainTrendTimeframe: Timeframe? = null,
        confirmTimeframe: Timeframe? = null
    ): AdaptiveMtfRole = when {
        tf == Timeframe.D1 -> AdaptiveMtfRole.MACRO_CONTEXT_1D
        mainTrendTimeframe != null && tf == mainTrendTimeframe -> AdaptiveMtfRole.MAIN_STRUCTURE_4H
        confirmTimeframe != null && tf == confirmTimeframe -> AdaptiveMtfRole.SHORT_TERM_REVERSAL_1H
        tf == Timeframe.H4 -> AdaptiveMtfRole.MAIN_STRUCTURE_4H
        tf == Timeframe.H1 && entryTimeframe != Timeframe.H1 -> AdaptiveMtfRole.SHORT_TERM_REVERSAL_1H
        tf == entryTimeframe -> AdaptiveMtfRole.ENTRY_EXECUTION_15M
        tf.durationMillis < entryTimeframe.durationMillis -> AdaptiveMtfRole.MICRO_TIMING_5M
        else -> AdaptiveMtfRole.SHORT_TERM_REVERSAL_1H
    }

    fun evaluate(
        strategy: AdaptiveStrategyType,
        candidateIsShort: Boolean,
        entryTimeframe: Timeframe,
        orderedTimeframes: List<Timeframe>,
        statusesByTimeframe: Map<Timeframe, TimeframeTrendStatus>,
        structuresByTimeframe: Map<Timeframe, MarketStructureAnalysis>,
        liquidityByTimeframe: Map<Timeframe, com.example.model.LiquidityAnalysis>,
        lifecycleReport: TrendLifecycleReport,
        hasEntryTrigger: Boolean,
        mainTrendTimeframe: Timeframe? = null,
        confirmTimeframe: Timeframe? = null,
        exhaustedTimeframes: Set<Timeframe> = emptySet()
    ): AdaptiveMtfAssessment {
        val mode = modeFor(strategy)
        val wantBull = !candidateIsShort

        // Infer intraday stack cleanly even if mainTrendTimeframe/confirmTimeframe were not explicitly passed
        val effectiveMainTf = mainTrendTimeframe ?: when {
            Timeframe.H4 in orderedTimeframes -> Timeframe.H4
            entryTimeframe.durationMillis <= Timeframe.M5.durationMillis && Timeframe.H1 in orderedTimeframes -> Timeframe.H1
            else -> orderedTimeframes.firstOrNull { it != Timeframe.D1 } ?: orderedTimeframes.firstOrNull()
        }
        val effectiveConfirmTf = confirmTimeframe ?: when {
            Timeframe.H4 in orderedTimeframes && Timeframe.H1 in orderedTimeframes -> Timeframe.H1
            effectiveMainTf == Timeframe.H1 && Timeframe.M15 in orderedTimeframes -> Timeframe.M15
            else -> orderedTimeframes.firstOrNull { it != Timeframe.D1 && it != effectiveMainTf && it != entryTimeframe }
        }

        val roleAssessments = orderedTimeframes.mapNotNull { tf ->
            val st = statusesByTimeframe[tf] ?: return@mapNotNull null
            val ms = structuresByTimeframe[tf]
            val liq = liquidityByTimeframe[tf]
            val role = roleFor(tf, entryTimeframe, effectiveMainTf, effectiveConfirmTf)

            val latestEvent = ms?.lastEvent
            val hasChochToward = latestEvent != null && latestEvent.ageBars <= 8 &&
                ((wantBull && latestEvent.type == StructureBreakType.CHOCH_BULLISH) ||
                    (!wantBull && latestEvent.type == StructureBreakType.CHOCH_BEARISH))
            val hasBosToward = latestEvent != null && latestEvent.ageBars <= 8 &&
                ((wantBull && latestEvent.type == StructureBreakType.BOS_BULLISH) ||
                    (!wantBull && latestEvent.type == StructureBreakType.BOS_BEARISH))
            val sweep = liq?.latestSweep?.takeIf { it.confirmedByClose && it.sweepBarAge <= 6 }
            val hasSweepToward = sweep != null && sweep.isBullishReclaim == wantBull

            // Approximate HTF exhaustion signal strictly from genuine extremes + structural/momentum shifts
            val tfOverbought = st.rsi14 >= 75.0
            val tfOversold = st.rsi14 <= 25.0
            val tfOpposingTrend = (wantBull && st.trend.isBearish) || (!wantBull && st.trend.isBullish)
            var tfExhScore = 0
            if (tfOpposingTrend) {
                if ((wantBull && tfOversold) || (!wantBull && tfOverbought)) tfExhScore += 22
                if ((wantBull && st.macdHist > 0.0 && st.rsi14 <= 36.0) || (!wantBull && st.macdHist < 0.0 && st.rsi14 >= 64.0)) tfExhScore += 18
                if (hasChochToward) tfExhScore += 35
                if (hasSweepToward) {
                    val isStructuralPool = sweep.poolType == com.example.model.LiquidityPoolType.BUY_SIDE_EQH ||
                        sweep.poolType == com.example.model.LiquidityPoolType.SELL_SIDE_EQL ||
                        sweep.poolType == com.example.model.LiquidityPoolType.SWING_BSL ||
                        sweep.poolType == com.example.model.LiquidityPoolType.SWING_SSL
                    tfExhScore += if (isStructuralPool) 28 else 14
                }
                if (st.marketStructure == MarketStructureState.TRANSITION) tfExhScore += 22
                if (tf in exhaustedTimeframes) tfExhScore = maxOf(tfExhScore, 60)
                if (tf == entryTimeframe) tfExhScore = maxOf(tfExhScore, lifecycleReport.exhaustionScore)
            }
            val tfIsExhausted = (tf in exhaustedTimeframes) || tfExhScore >= if (tf == entryTimeframe) 48 else 55

            val summary = buildString {
                append("${tf.label} [${st.trend.label}, ${st.marketStructure.label}]")
                if (tfIsExhausted) append(" (Exhaustion $tfExhScore/100)")
                if (hasChochToward) append(" +CHoCH")
                if (hasBosToward) append(" +BOS")
                if (hasSweepToward) append(" +Sweep")
            }

            AdaptiveMtfRoleAssessment(
                timeframe = tf,
                role = role,
                trendBias = st.trend,
                structureState = st.marketStructure,
                isExhausted = tfIsExhausted,
                exhaustionScore = tfExhScore.coerceIn(0, 100),
                hasChochTowardCandidate = hasChochToward,
                hasBosTowardCandidate = hasBosToward,
                hasSweepOrTrapTowardCandidate = hasSweepToward,
                summary = summary
            )
        }

        if (roleAssessments.isEmpty()) {
            return AdaptiveMtfAssessment(
                mode = mode,
                roleAssessments = emptyList(),
                alignmentScore = 0,
                contextualConflictPresent = true,
                conflictBlocksStrategy = true,
                allowsCandidate = false,
                requiresWait = false,
                explanation = "No valid multi-timeframe assessments available."
            )
        }

        val macroRole = roleAssessments.firstOrNull { it.role == AdaptiveMtfRole.MACRO_CONTEXT_1D }
        val mainRole = roleAssessments.firstOrNull { it.role == AdaptiveMtfRole.MAIN_STRUCTURE_4H }
            ?: roleAssessments.first()
        val shortTermRole = roleAssessments.firstOrNull { it.role == AdaptiveMtfRole.SHORT_TERM_REVERSAL_1H }
            ?: roleAssessments.getOrElse(1) { mainRole }
        val entryRole = roleAssessments.firstOrNull { it.role == AdaptiveMtfRole.ENTRY_EXECUTION_15M }
            ?: roleAssessments.last()

        val macroOpposes = macroRole != null &&
            ((wantBull && macroRole.trendBias.isBearish) || (!wantBull && macroRole.trendBias.isBullish))
        val mainOpposes = (wantBull && mainRole.trendBias.isBearish) ||
            (!wantBull && mainRole.trendBias.isBullish)
        val shortTermOpposes = (wantBull && shortTermRole.trendBias.isBearish) ||
            (!wantBull && shortTermRole.trendBias.isBullish)
        val shortTermAlignedOrTransition = ((wantBull && shortTermRole.trendBias.isBullish) ||
            (!wantBull && shortTermRole.trendBias.isBearish) ||
            shortTermRole.hasChochTowardCandidate ||
            shortTermRole.hasBosTowardCandidate ||
            shortTermRole.structureState == MarketStructureState.TRANSITION)
        val entryAlignedOrShift = ((wantBull && entryRole.trendBias.isBullish) ||
            (!wantBull && entryRole.trendBias.isBearish) ||
            entryRole.hasChochTowardCandidate ||
            entryRole.hasBosTowardCandidate)

        val expectedTfCount = orderedTimeframes.size.coerceAtLeast(1)
        val missingCount = (expectedTfCount - roleAssessments.size).coerceAtLeast(0)
        val alignedCountExact = roleAssessments.count { r ->
            (wantBull && r.trendBias.isBullish) || (!wantBull && r.trendBias.isBearish)
        }
        val neutralCountExact = roleAssessments.count { r -> r.trendBias == com.example.model.TrendBias.NEUTRAL }
        val opposingCountExact = roleAssessments.count { r ->
            (wantBull && r.trendBias.isBearish) || (!wantBull && r.trendBias.isBullish)
        }

        return when (mode) {
            AdaptiveMtfMode.TREND_CONTINUATION -> {
                val mainAligned = (wantBull && mainRole.trendBias.isBullish) || (!wantBull && mainRole.trendBias.isBearish)
                val macroSupportsOrNeutral = !macroOpposes
                val isEarlyLifecycle = lifecycleReport.stage == TrendLifecycleStage.EARLY_FORMATION ||
                    lifecycleReport.stage == TrendLifecycleStage.EARLY_EXPANSION ||
                    lifecycleReport.stage == TrendLifecycleStage.EARLY_TREND
                val shortTermAlignedStrict = (wantBull && shortTermRole.trendBias.isBullish) ||
                    (!wantBull && shortTermRole.trendBias.isBearish)
                val earlyMainNeutralTransition = isEarlyLifecycle &&
                    !mainOpposes &&
                    !macroOpposes &&
                    !shortTermOpposes &&
                    shortTermAlignedStrict &&
                    (mainRole.hasBosTowardCandidate ||
                        mainRole.hasChochTowardCandidate ||
                        mainRole.structureState == MarketStructureState.TRANSITION ||
                        shortTermRole.hasBosTowardCandidate ||
                        shortTermRole.hasChochTowardCandidate)
                val conflict = !mainAligned || !macroSupportsOrNeutral || shortTermOpposes
                val alignPct = ((alignedCountExact.toDouble() / roleAssessments.size) * 100.0).toInt().coerceIn(0, 100)
                val highVolTolerance = strategy == AdaptiveStrategyType.HIGH_VOLATILITY && mainAligned && !macroOpposes

                val blocks = when {
                    highVolTolerance -> !mainAligned || !macroSupportsOrNeutral
                    earlyMainNeutralTransition -> false
                    else -> conflict
                }
                val allows = !blocks && (shortTermAlignedOrTransition || entryAlignedOrShift)
                val requiresWait = !blocks && allows && !hasEntryTrigger

                AdaptiveMtfAssessment(
                    mode = mode,
                    roleAssessments = roleAssessments,
                    alignmentScore = alignPct,
                    contextualConflictPresent = conflict,
                    conflictBlocksStrategy = blocks,
                    allowsCandidate = allows,
                    requiresWait = requiresWait,
                    explanation = if (!blocks) {
                        if (earlyMainNeutralTransition && !mainAligned) {
                            "Early trend formation aligned across ${shortTermRole.timeframe.label}/${entryRole.timeframe.label} with non-opposing ${mainRole.timeframe.label} ($alignedCountExact aligned, $neutralCountExact neutral)."
                        } else {
                            "Trend continuation aligned ($alignedCountExact aligned, $neutralCountExact neutral, $opposingCountExact opposing) across ${mainRole.timeframe.label} main structure and ${shortTermRole.timeframe.label} context."
                        }
                    } else {
                        "HTF trend continuation conflict: 1D=${macroRole?.trendBias?.label ?: "N/A"}, ${mainRole.timeframe.label}=${mainRole.trendBias.label}, ${shortTermRole.timeframe.label}=${shortTermRole.trendBias.label}."
                    },
                    alignedCount = alignedCountExact,
                    neutralCount = neutralCountExact,
                    opposingCount = opposingCountExact,
                    missingCount = missingCount
                )
            }

            AdaptiveMtfMode.COUNTERTREND_REVERSAL -> {
                // Countertrend Reversal:
                // 1) HTF disagreement (e.g. 1D=BEARISH, 4H=BEARISH) is contextual, NOT an automatic block IF opposing HTF itself is exhausted/transitioning.
                // 2) However, if opposing HTF (4H/1D) is a healthy non-exhausted trend, DO block premature entry-TF countertrend calls!
                val opposingHtfIsHealthy = if (!mainOpposes && !macroOpposes) {
                    false
                } else {
                    val mainGenuineExhaustion = !mainOpposes ||
                        mainRole.isExhausted ||
                        mainRole.timeframe in exhaustedTimeframes ||
                        mainRole.hasChochTowardCandidate ||
                        mainRole.hasSweepOrTrapTowardCandidate ||
                        (mainRole.structureState == MarketStructureState.TRANSITION && shortTermRole.hasChochTowardCandidate)
                    val macroGenuineExhaustion = macroRole == null ||
                        !macroOpposes ||
                        macroRole.isExhausted ||
                        macroRole.timeframe in exhaustedTimeframes ||
                        (mainRole.isExhausted && (mainRole.hasChochTowardCandidate || mainRole.timeframe in exhaustedTimeframes))
                    !(mainGenuineExhaustion && macroGenuineExhaustion)
                }

                val htfExhausted = !opposingHtfIsHealthy && (
                    mainRole.isExhausted ||
                        mainRole.timeframe in exhaustedTimeframes ||
                        (macroRole?.isExhausted == true) ||
                        (macroRole?.timeframe in exhaustedTimeframes) ||
                        (!mainOpposes && !macroOpposes &&
                            (lifecycleReport.stage == TrendLifecycleStage.TREND_EXHAUSTION ||
                                lifecycleReport.stage == TrendLifecycleStage.EXHAUSTED_TREND ||
                                lifecycleReport.stage == TrendLifecycleStage.REVERSAL_CONFIRMED ||
                                lifecycleReport.stage == TrendLifecycleStage.REVERSAL_NEW_TREND ||
                                lifecycleReport.exhaustionScore >= 42))
                    )

                val entryOpposes = (wantBull && entryRole.trendBias.isBearish) || (!wantBull && entryRole.trendBias.isBullish)
                val revAlignedConfirm = ((wantBull && lifecycleReport.reversalDirection == com.example.model.ReversalDirection.BULLISH_REVERSAL) ||
                    (!wantBull && lifecycleReport.reversalDirection == com.example.model.ReversalDirection.BEARISH_REVERSAL))
                val entryLatestEvent = structuresByTimeframe[entryRole.timeframe]?.lastEvent
                val entryDirChochOrBos = entryLatestEvent != null && entryLatestEvent.ageBars <= 8 &&
                    ((wantBull && (entryLatestEvent.type == StructureBreakType.CHOCH_BULLISH || entryLatestEvent.type == StructureBreakType.BOS_BULLISH)) ||
                        (!wantBull && (entryLatestEvent.type == StructureBreakType.CHOCH_BEARISH || entryLatestEvent.type == StructureBreakType.BOS_BEARISH)))

                val hasMeaningfulShift = shortTermRole.hasChochTowardCandidate ||
                    shortTermRole.hasBosTowardCandidate ||
                    shortTermRole.hasSweepOrTrapTowardCandidate ||
                    entryRole.hasChochTowardCandidate ||
                    entryRole.hasBosTowardCandidate ||
                    entryRole.hasSweepOrTrapTowardCandidate ||
                    entryDirChochOrBos ||
                    (revAlignedConfirm && (lifecycleReport.hasChochShift || lifecycleReport.hasLiquiditySweep || lifecycleReport.hasFailedBreakout ||
                        lifecycleReport.reversalState == ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL ||
                        lifecycleReport.reversalState == ReversalProgressionState.NEW_TREND_ESTABLISHED))

                val strongConfirmedShift = (revAlignedConfirm &&
                    (lifecycleReport.reversalState == ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL ||
                        lifecycleReport.reversalState == ReversalProgressionState.NEW_TREND_ESTABLISHED)) ||
                    ((shortTermRole.hasChochTowardCandidate || shortTermRole.hasBosTowardCandidate || shortTermAlignedOrTransition) &&
                        (entryRole.hasChochTowardCandidate || entryRole.hasBosTowardCandidate || entryRole.hasSweepOrTrapTowardCandidate || hasEntryTrigger))

                val shortTermAndEntryStronglyOppose = shortTermOpposes && entryOpposes &&
                    !shortTermRole.hasChochTowardCandidate && !shortTermRole.hasSweepOrTrapTowardCandidate &&
                    !entryRole.hasChochTowardCandidate && !entryRole.hasSweepOrTrapTowardCandidate && !entryDirChochOrBos
                val shortTermConflictWithoutEntryShift = shortTermOpposes &&
                    !shortTermRole.hasChochTowardCandidate && !shortTermRole.hasSweepOrTrapTowardCandidate &&
                    !entryRole.hasChochTowardCandidate && !entryRole.hasSweepOrTrapTowardCandidate

                val bothLowerOpposeWithSameDirectionHtf = !mainOpposes && !macroOpposes && shortTermOpposes && entryOpposes
                val contextualConflict = macroOpposes || mainOpposes || shortTermAndEntryStronglyOppose || shortTermConflictWithoutEntryShift || bothLowerOpposeWithSameDirectionHtf
                val genuineExhaustionOrShift = htfExhausted && (hasMeaningfulShift || revAlignedConfirm) && !shortTermAndEntryStronglyOppose && !shortTermConflictWithoutEntryShift && !bothLowerOpposeWithSameDirectionHtf
                val blocks = if (mainOpposes || macroOpposes) {
                    !genuineExhaustionOrShift
                } else {
                    bothLowerOpposeWithSameDirectionHtf || shortTermAndEntryStronglyOppose || shortTermConflictWithoutEntryShift || !hasMeaningfulShift
                }
                val waitNeeded = !blocks && (!strongConfirmedShift || !hasEntryTrigger)
                val allows = !blocks

                val score = buildList {
                    if (htfExhausted) add(35) else add(10)
                    if (shortTermRole.hasChochTowardCandidate || shortTermAlignedOrTransition) add(30)
                    if (entryRole.hasChochTowardCandidate || entryRole.hasSweepOrTrapTowardCandidate || hasEntryTrigger) add(25)
                    if (!macroOpposes) add(10)
                }.sum().coerceIn(0, 100)

                AdaptiveMtfAssessment(
                    mode = mode,
                    roleAssessments = roleAssessments,
                    alignmentScore = score,
                    contextualConflictPresent = contextualConflict,
                    conflictBlocksStrategy = blocks,
                    allowsCandidate = allows,
                    requiresWait = waitNeeded,
                    explanation = when {
                        blocks -> "Countertrend ${if (wantBull) "bullish" else "bearish"} reversal blocked: ${mainRole.timeframe.label}/${macroRole?.timeframe?.label ?: ""} prior trend shows no exhaustion/CHoCH shift (Exhaustion ${lifecycleReport.exhaustionScore}/100)."
                        waitNeeded -> "Contextual HTF opposition noted (${macroRole?.trendBias?.label ?: mainRole.trendBias.label}) with exhaustion (${lifecycleReport.exhaustionScore}/100); waiting for closed ${entryRole.timeframe.label} reversal confirmation/retest."
                        else -> "Countertrend reversal permitted: prior HTF trend exhausted while ${shortTermRole.timeframe.label}/${entryRole.timeframe.label} structural shift confirmed."
                    },
                    alignedCount = alignedCountExact,
                    neutralCount = neutralCountExact,
                    opposingCount = opposingCountExact,
                    missingCount = missingCount
                )
            }

            AdaptiveMtfMode.RANGE_TRADING -> {
                val mainRangingOrLowTrend = mainRole.structureState == MarketStructureState.RANGING ||
                    mainRole.structureState == MarketStructureState.TRANSITION ||
                    (statusesByTimeframe[mainRole.timeframe]?.adx14 ?: 25.0) < 22.0
                val blocks = !mainRangingOrLowTrend && !mainRole.isExhausted
                val allows = !blocks
                val requiresWait = allows && !hasEntryTrigger
                val score = if (mainRangingOrLowTrend) 78 else 42

                AdaptiveMtfAssessment(
                    mode = mode,
                    roleAssessments = roleAssessments,
                    alignmentScore = score,
                    contextualConflictPresent = macroOpposes || mainOpposes,
                    conflictBlocksStrategy = blocks,
                    allowsCandidate = allows,
                    requiresWait = requiresWait,
                    explanation = if (allows) {
                        "Range trading context validated on ${mainRole.timeframe.label}; trading boundary S/R or sweep reclaims."
                    } else {
                        "Range trading blocked: ${mainRole.timeframe.label} exhibits active directional trend (${mainRole.trendBias.label})."
                    },
                    alignedCount = alignedCountExact,
                    neutralCount = neutralCountExact,
                    opposingCount = opposingCountExact,
                    missingCount = missingCount
                )
            }

            AdaptiveMtfMode.BREAKOUT_TRADING -> {
                // Squeeze breakout does not require all HTFs already trending in breakout direction;
                // however it must block if the non-exhausted main HTF is in an active opposing trend.
                val strongOpposingMain = mainOpposes &&
                    (statusesByTimeframe[mainRole.timeframe]?.adx14 ?: 0.0) >= 20.0 &&
                    !mainRole.isExhausted &&
                    mainRole.timeframe !in exhaustedTimeframes
                val blocks = strongOpposingMain || (macroOpposes && mainOpposes && !mainRole.isExhausted)
                val allows = !blocks
                val requiresWait = allows && !hasEntryTrigger
                val score = when {
                    !macroOpposes && !mainOpposes -> 90
                    !strongOpposingMain -> 74
                    else -> 40
                }
                AdaptiveMtfAssessment(
                    mode = mode,
                    roleAssessments = roleAssessments,
                    alignmentScore = score,
                    contextualConflictPresent = macroOpposes || mainOpposes,
                    conflictBlocksStrategy = blocks,
                    allowsCandidate = allows,
                    requiresWait = requiresWait,
                    explanation = if (allows) {
                        "Volatility compression breakout evaluated against ${mainRole.timeframe.label} boundary without blocking HTF impulse."
                    } else {
                        "Breakout blocked by non-exhausted opposing ${mainRole.timeframe.label} trend (${mainRole.trendBias.label})."
                    },
                    alignedCount = alignedCountExact,
                    neutralCount = neutralCountExact,
                    opposingCount = opposingCountExact,
                    missingCount = missingCount
                )
            }
        }
    }
}
