package com.example.analysis

import com.example.model.AdaptiveStrategyType
import com.example.model.ConfirmationStatus
import com.example.model.ConfirmationWeights
import com.example.model.LiquidityAnalysis
import com.example.model.MarketStructureAnalysis
import com.example.model.MarketStructureState
import com.example.model.ModuleConfirmation
import com.example.model.ModuleDataQuality
import com.example.model.ModuleDirection
import com.example.model.OpenInterestAnalysis
import com.example.model.OrderFlowAnalysis
import com.example.model.PriceOiRegime
import com.example.model.StructureConfirmationState
import com.example.model.TechnicalAnalysisExplanation
import com.example.model.Timeframe
import com.example.model.TimeframeTrendStatus
import com.example.model.VwapAnalysis
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Advanced Institutional Confirmation Engine (Modules A–G).
 * - Standardizes module output: { direction, technicalScore (-100..100), confirmationStatus, dataQuality, explanation }.
 * - Dynamically normalizes configurable weights across ONLY valid/live modules so missing/stale feeds
 *   never fabricate bullish/bearish bias.
 * - Avoids double-counting correlated indicators across modules.
 * - Applies Signal Quality Filter to force NO TRADE when core or multiple secondary modules conflict.
 */
object AdvancedConfirmationEngine {

    data class ConfirmationResult(
        val modules: List<ModuleConfirmation>,
        val weightedDirectionalScore: Int,
        val weightedAlignedScore: Int,
        val signalQualityFilterPassed: Boolean,
        val conflictReasons: List<String>,
        val explanation: TechnicalAnalysisExplanation,
        val confirmedOrSupportiveCount: Int = 0,
        val neutralCount: Int = 0,
        val opposingCount: Int = 0,
        val unavailableCount: Int = 0,
        val staleCount: Int = 0,
        val activeModuleCount: Int = 0,
        val minimumThreshold: Int = 45,
        val thresholdPassed: Boolean = true,
        val freshnessSummary: String = "All active modules live"
    )

    fun minimumWeightedThreshold(
        strategyType: AdaptiveStrategyType?,
        regime: com.example.model.MarketRegime8? = null
    ): Int = when (strategyType) {
        AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
        AdaptiveStrategyType.BEARISH_TREND_FOLLOWING -> when (regime) {
            com.example.model.MarketRegime8.STRONG_BULLISH_TREND,
            com.example.model.MarketRegime8.STRONG_BEARISH_TREND -> 48
            com.example.model.MarketRegime8.HIGH_VOLATILITY -> 44
            else -> 42
        }
        AdaptiveStrategyType.BULLISH_REVERSAL,
        AdaptiveStrategyType.BEARISH_REVERSAL -> 36
        AdaptiveStrategyType.RANGE_MARKET -> 35
        AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT -> 38
        AdaptiveStrategyType.HIGH_VOLATILITY -> 42
        null -> 42
    }

    fun evaluate(
        candidateIsShort: Boolean,
        hasMtfConsensus: Boolean,
        entryTimeframe: Timeframe,
        structure: MarketStructureAnalysis,
        liquidity: LiquidityAnalysis,
        orderFlow: OrderFlowAnalysis,
        vwap: VwapAnalysis,
        openInterest: OpenInterestAnalysis,
        entryStatus: TimeframeTrendStatus,
        prevMacdHist: Double,
        rsiDivergence: Int,
        mtfStatuses: Map<Timeframe, TimeframeTrendStatus>,
        weights: ConfirmationWeights,
        strategyType: AdaptiveStrategyType? = null,
        allowContextualCountertrend: Boolean = false,
        regime: com.example.model.MarketRegime8? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): ConfirmationResult {
        val wantDirection = if (candidateIsShort) ModuleDirection.BEARISH else ModuleDirection.BULLISH

        // Module A: Market Structure (External + Internal + BOS/CHoCH)
        val modA = buildMarketStructureModule(wantDirection, structure, weights.marketStructureWeight, strategyType)

        // Module B: Liquidity & Sweeps (BSL/SSL, EQH/EQL, PDH/PDL, Reclaim vs Stop Hunt)
        val modB = buildLiquidityModule(wantDirection, liquidity, structure, weights.liquidityWeight)

        // Module C: Order Flow (Resting OBI + Executed Trade Delta; UNAVAILABLE/STALE contributes 0 weight)
        val modC = buildOrderFlowModule(wantDirection, orderFlow, weights.orderFlowWeight)

        // Module D: Institutional VWAP (Session + Anchored + σ Bands + Slope)
        val modD = buildVwapModule(wantDirection, vwap, weights.vwapWeight)

        // Module E: Open Interest & Futures Positioning (OI Δ% + Regime + Funding + L/S)
        val modE = buildOpenInterestModule(wantDirection, openInterest, weights.openInterestWeight)

        // Module F: Technical Momentum (Non-overlapping RSI + MACD histogram + Swing Divergence)
        val modF = buildMomentumModule(wantDirection, entryStatus, prevMacdHist, rsiDivergence, weights.technicalMomentumWeight)

        // Module G: Multi-Timeframe Alignment
        val modG = buildMtfModule(
            want = wantDirection,
            hasMtfConsensus = hasMtfConsensus,
            mtfStatuses = mtfStatuses,
            weight = weights.mtfAlignmentWeight,
            allowContextualCountertrend = allowContextualCountertrend
        )

        val allModules = listOf(modA, modB, modC, modD, modE, modF, modG)

        // Weighted score computed ONLY over live/valid/partial modules (UNAVAILABLE/STALE never add bias)
        val activeModules = allModules.filter {
            it.dataQuality != ModuleDataQuality.UNAVAILABLE && it.dataQuality != ModuleDataQuality.STALE && it.weight > 0.0
        }
        val activeWeightSum = activeModules.sumOf { it.weight }
        val signedWeighted = if (activeWeightSum > 0.0) {
            activeModules.sumOf { it.technicalScore * (it.weight / activeWeightSum) }.roundToInt().coerceIn(-100, 100)
        } else {
            0
        }
        val alignedWeighted = if (candidateIsShort) (-signedWeighted).coerceIn(0, 100) else signedWeighted.coerceIn(0, 100)

        // Signal Quality Filter: detect structural & multi-module contradictions
        // - Genuine MTF disagreement or high-conviction opposing active module (|score| >= 75, or REJECTED) blocks trade.
        // - Multiple active conflicting/rejected modules (>= 2 across Modules A..F) blocks trade.
        // - Single Internal/External transition (MIXED) penalizes score to 0 & warns, blocking if any other module also conflicts.
        val conflicts = mutableListOf<String>()
        if (modG.confirmationStatus == ConfirmationStatus.CONFLICTING || modG.confirmationStatus == ConfirmationStatus.REJECTED) {
            conflicts += "Multi-Timeframe alignment conflict: ${modG.explanation}"
        }

        val activeCoreOrInstModules = listOf(modA, modB, modC, modD, modE, modF).filter {
            it.dataQuality != ModuleDataQuality.UNAVAILABLE && it.dataQuality != ModuleDataQuality.STALE
        }
        val conflictingOrRejected = activeCoreOrInstModules.filter {
            it.confirmationStatus == ConfirmationStatus.CONFLICTING || it.confirmationStatus == ConfirmationStatus.REJECTED
        }
        val strongRejection = activeCoreOrInstModules.filter {
            it.confirmationStatus == ConfirmationStatus.REJECTED && abs(it.technicalScore) >= 65
        }

        if (strongRejection.isNotEmpty() || conflictingOrRejected.size >= 2) {
            if (structure.structureConfirmation == StructureConfirmationState.MIXED) {
                conflicts += "Internal vs External Market Structure conflict (${structure.internalState.label} vs ${structure.externalState.label})"
            }
            (strongRejection + conflictingOrRejected).distinctBy { it.moduleId }.forEach {
                conflicts += "${it.moduleName} (${it.confirmationStatus.label}): ${it.explanation}"
            }
        }

        val distinctConflicts = conflicts.distinct()
        val confirmedOrSupportiveCount = allModules.count {
            it.confirmationStatus == ConfirmationStatus.CONFIRMED || it.confirmationStatus == ConfirmationStatus.SUPPORTIVE
        }
        val neutralCount = allModules.count { it.confirmationStatus == ConfirmationStatus.NEUTRAL }
        val opposingCount = allModules.count {
            it.confirmationStatus == ConfirmationStatus.CONFLICTING || it.confirmationStatus == ConfirmationStatus.REJECTED
        }
        val staleCount = allModules.count { it.dataQuality == ModuleDataQuality.STALE }
        val unavailableCount = allModules.count {
            it.confirmationStatus == ConfirmationStatus.UNAVAILABLE && it.dataQuality != ModuleDataQuality.STALE
        }
        val staleModules = allModules.filter { it.dataQuality == ModuleDataQuality.STALE }.map { it.moduleName }
        val freshnessSummary = if (staleModules.isEmpty()) {
            "${activeModules.size}/7 active modules fresh (${unavailableCount} unavailable)"
        } else {
            "${activeModules.size}/7 active • Stale: ${staleModules.joinToString(", ")} • Unavailable: $unavailableCount"
        }

        val minThreshold = minimumWeightedThreshold(strategyType, regime)
        val thresholdPassed = activeModules.size >= 2 && alignedWeighted >= minThreshold
        val filterPassed = distinctConflicts.isEmpty() && thresholdPassed
        val allFilterReasons = if (!thresholdPassed) {
            (distinctConflicts + "Institutional weighted confirmation $alignedWeighted/100 below ${strategyType?.label ?: "strategy"} minimum ($minThreshold/100)").distinct()
        } else {
            distinctConflicts
        }

        val headline = buildString {
            val dirText = if (filterPassed) wantDirection.label else "NO TRADE (Confirm Filter)"
            append("$dirText • ${entryTimeframe.label} • Weighted Confirm $alignedWeighted/100 (Min $minThreshold)")
        }
        val verdictReason = if (filterPassed) {
            "$confirmedOrSupportiveCount/${activeModules.size} active modules align (${wantDirection.label}), $neutralCount neutral, $opposingCount opposing, $unavailableCount unavailable, $staleCount stale."
        } else {
            "Confirmation filter blocked: ${allFilterReasons.first()}"
        }

        val explanation = TechnicalAnalysisExplanation(
            headline = headline,
            tradeVerdictReason = verdictReason,
            marketStructureSummary = "${structure.internalState.label} (Int) / ${structure.externalState.label} (Ext) • ${structure.structureConfirmation.label}",
            liquiditySummary = liquidity.summary,
            orderFlowSummary = orderFlow.explanation,
            vwapSummary = vwap.explanation,
            openInterestSummary = openInterest.explanation,
            confirmationSummary = activeModules.joinToString(" | ") { "${it.moduleName}: ${it.confirmationStatus.label}" },
            conflictWarnings = allFilterReasons
        )

        return ConfirmationResult(
            modules = allModules,
            weightedDirectionalScore = signedWeighted,
            weightedAlignedScore = alignedWeighted,
            signalQualityFilterPassed = filterPassed,
            conflictReasons = allFilterReasons,
            explanation = explanation,
            confirmedOrSupportiveCount = confirmedOrSupportiveCount,
            neutralCount = neutralCount,
            opposingCount = opposingCount,
            unavailableCount = unavailableCount,
            staleCount = staleCount,
            activeModuleCount = activeModules.size,
            minimumThreshold = minThreshold,
            thresholdPassed = thresholdPassed,
            freshnessSummary = freshnessSummary
        )
    }

    private fun buildMarketStructureModule(
        want: ModuleDirection,
        ms: MarketStructureAnalysis,
        weight: Double,
        strategyType: AdaptiveStrategyType? = null
    ): ModuleConfirmation {
        val extBull = ms.externalState == MarketStructureState.UPTREND_HH_HL
        val extBear = ms.externalState == MarketStructureState.DOWNTREND_LH_LL
        val intBull = ms.internalState == MarketStructureState.UPTREND_HH_HL
        val intBear = ms.internalState == MarketStructureState.DOWNTREND_LH_LL
        val recentEventBull = ms.lastEvent?.let { it.ageBars <= 8 && it.type.isBullish } == true
        val recentEventBear = ms.lastEvent?.let { it.ageBars <= 8 && it.type.isBearish } == true
        val isReversalStrategy = strategyType == AdaptiveStrategyType.BULLISH_REVERSAL ||
            strategyType == AdaptiveStrategyType.BEARISH_REVERSAL ||
            strategyType == AdaptiveStrategyType.RANGE_MARKET

        val wantAlignedShift = (want == ModuleDirection.BULLISH && (intBull || recentEventBull)) ||
            (want == ModuleDirection.BEARISH && (intBear || recentEventBear))

        val dir: ModuleDirection
        val rawScore: Int
        when {
            ms.structureConfirmation == StructureConfirmationState.MIXED -> {
                if (isReversalStrategy && wantAlignedShift) {
                    dir = want
                    rawScore = if (want == ModuleDirection.BULLISH) 62 else -62
                } else {
                    dir = ModuleDirection.NEUTRAL
                    rawScore = 0
                }
            }
            ms.structureConfirmation == StructureConfirmationState.BULLISH_CONFIRMED -> {
                dir = ModuleDirection.BULLISH
                rawScore = if (recentEventBull) 90 else 72
            }
            ms.structureConfirmation == StructureConfirmationState.BEARISH_CONFIRMED -> {
                dir = ModuleDirection.BEARISH
                rawScore = if (recentEventBear) -90 else -72
            }
            extBull || intBull || recentEventBull -> {
                dir = ModuleDirection.BULLISH
                rawScore = 45
            }
            extBear || intBear || recentEventBear -> {
                dir = ModuleDirection.BEARISH
                rawScore = -45
            }
            else -> {
                dir = ModuleDirection.NEUTRAL
                rawScore = 0
            }
        }

        val status = when {
            ms.structureConfirmation == StructureConfirmationState.MIXED && isReversalStrategy && wantAlignedShift ->
                ConfirmationStatus.SUPPORTIVE
            ms.structureConfirmation == StructureConfirmationState.MIXED -> ConfirmationStatus.CONFLICTING
            dir == want && abs(rawScore) >= 75 -> ConfirmationStatus.CONFIRMED
            dir == want -> ConfirmationStatus.SUPPORTIVE
            dir == ModuleDirection.NEUTRAL -> ConfirmationStatus.NEUTRAL
            isReversalStrategy && wantAlignedShift -> ConfirmationStatus.SUPPORTIVE
            (want == ModuleDirection.BULLISH && extBear) || (want == ModuleDirection.BEARISH && extBull) ->
                ConfirmationStatus.REJECTED
            else -> ConfirmationStatus.CONFLICTING
        }

        return ModuleConfirmation(
            moduleId = "A",
            moduleName = "Market Structure",
            direction = dir,
            technicalScore = rawScore,
            weight = weight,
            confirmationStatus = status,
            dataQuality = ModuleDataQuality.VALID,
            explanation = ms.details.take(2).joinToString(" • ")
        )
    }

    private fun buildLiquidityModule(
        want: ModuleDirection,
        liq: LiquidityAnalysis,
        ms: MarketStructureAnalysis,
        weight: Double
    ): ModuleConfirmation {
        val sweep = liq.latestSweep
        val hasRecentStructureFollowThrough = ms.lastEvent?.let { evt ->
            evt.ageBars <= 5 && ((want == ModuleDirection.BULLISH && evt.type.isBullish) ||
                (want == ModuleDirection.BEARISH && evt.type.isBearish))
        } == true

        if (sweep == null) {
            return ModuleConfirmation(
                moduleId = "B",
                moduleName = "Liquidity & Sweeps",
                direction = ModuleDirection.NEUTRAL,
                technicalScore = 0,
                weight = weight,
                confirmationStatus = ConfirmationStatus.NEUTRAL,
                dataQuality = ModuleDataQuality.VALID,
                explanation = liq.summary
            )
        }

        val sweepDir = if (sweep.isBullishReclaim) ModuleDirection.BULLISH else ModuleDirection.BEARISH
        // Sweeps require reclaim close + either fresh displacement or structure confirmation; recent reclaims (3..4 bars) remain supportive.
        val confirmedWithStructure = sweep.confirmedByClose && (sweep.sweepBarAge <= 2 || hasRecentStructureFollowThrough)
        val recentConfirmedReclaim = sweep.confirmedByClose && sweep.sweepBarAge <= 4
        val rawScore = when {
            !sweep.confirmedByClose -> 0
            sweepDir == ModuleDirection.BULLISH && confirmedWithStructure -> 80
            sweepDir == ModuleDirection.BEARISH && confirmedWithStructure -> -80
            sweepDir == ModuleDirection.BULLISH && recentConfirmedReclaim -> 55
            sweepDir == ModuleDirection.BEARISH && recentConfirmedReclaim -> -55
            else -> 0
        }

        val status = when {
            !sweep.confirmedByClose -> ConfirmationStatus.NEUTRAL
            sweepDir == want && confirmedWithStructure -> ConfirmationStatus.CONFIRMED
            sweepDir == want && recentConfirmedReclaim -> ConfirmationStatus.SUPPORTIVE
            sweepDir != want && sweep.confirmedByClose && sweep.sweepBarAge <= 2 -> ConfirmationStatus.REJECTED
            sweepDir != want && sweep.confirmedByClose -> ConfirmationStatus.CONFLICTING
            else -> ConfirmationStatus.NEUTRAL
        }

        return ModuleConfirmation(
            moduleId = "B",
            moduleName = "Liquidity & Sweeps",
            direction = if (sweep.confirmedByClose) sweepDir else ModuleDirection.NEUTRAL,
            technicalScore = rawScore,
            weight = weight,
            confirmationStatus = status,
            dataQuality = ModuleDataQuality.VALID,
            explanation = liq.summary
        )
    }

    private fun buildOrderFlowModule(
        want: ModuleDirection,
        of: OrderFlowAnalysis,
        weight: Double
    ): ModuleConfirmation {
        if (of.dataQuality == ModuleDataQuality.UNAVAILABLE || of.dataQuality == ModuleDataQuality.STALE) {
            return ModuleConfirmation(
                moduleId = "C",
                moduleName = "Order Flow",
                direction = ModuleDirection.NEUTRAL,
                technicalScore = 0,
                weight = weight,
                confirmationStatus = ConfirmationStatus.UNAVAILABLE,
                dataQuality = of.dataQuality,
                explanation = of.staleReason ?: of.explanation,
                staleReason = of.staleReason
            )
        }

        val tape = of.executedDeltaRatio ?: 0.0
        val obi = of.orderBookImbalance ?: 0.0
        val mag = when {
            of.executedDeltaRatio != null && of.orderBookImbalance != null -> (abs(tape) * 0.65 + abs(obi) * 0.35)
            of.executedDeltaRatio != null -> abs(tape)
            else -> abs(obi) * 0.65
        }
        val signedScore = when (of.direction) {
            ModuleDirection.BULLISH -> (mag * 100.0).roundToInt().coerceIn(25, 95)
            ModuleDirection.BEARISH -> -(mag * 100.0).roundToInt().coerceIn(25, 95)
            ModuleDirection.NEUTRAL -> 0
        }

        val status = when {
            of.direction == ModuleDirection.NEUTRAL -> ConfirmationStatus.NEUTRAL
            of.direction == want && abs(signedScore) >= 55 -> ConfirmationStatus.CONFIRMED
            of.direction == want -> ConfirmationStatus.SUPPORTIVE
            abs(signedScore) >= 65 -> ConfirmationStatus.REJECTED
            else -> ConfirmationStatus.CONFLICTING
        }

        return ModuleConfirmation(
            moduleId = "C",
            moduleName = "Order Flow",
            direction = of.direction,
            technicalScore = signedScore,
            weight = weight,
            confirmationStatus = status,
            dataQuality = of.dataQuality,
            explanation = of.explanation
        )
    }

    private fun buildVwapModule(
        want: ModuleDirection,
        vwap: VwapAnalysis,
        weight: Double
    ): ModuleConfirmation {
        if (vwap.dataQuality == ModuleDataQuality.UNAVAILABLE) {
            return ModuleConfirmation(
                moduleId = "D",
                moduleName = "Institutional VWAP",
                direction = ModuleDirection.NEUTRAL,
                technicalScore = 0,
                weight = weight,
                confirmationStatus = ConfirmationStatus.UNAVAILABLE,
                dataQuality = ModuleDataQuality.UNAVAILABLE,
                explanation = vwap.explanation
            )
        }

        val signedScore = when (vwap.direction) {
            ModuleDirection.BULLISH -> if (vwap.vwapSlopeUp) 82 else 55
            ModuleDirection.BEARISH -> if (vwap.vwapSlopeDown) -82 else -55
            ModuleDirection.NEUTRAL -> 0
        }
        val status = when {
            vwap.direction == want && ((want == ModuleDirection.BULLISH && vwap.vwapSlopeUp) ||
                (want == ModuleDirection.BEARISH && vwap.vwapSlopeDown)) -> ConfirmationStatus.CONFIRMED
            vwap.direction == want -> ConfirmationStatus.SUPPORTIVE
            vwap.direction == ModuleDirection.NEUTRAL -> ConfirmationStatus.NEUTRAL
            (want == ModuleDirection.BULLISH && vwap.vwapSlopeDown && vwap.sigmaDeviation < -0.5) ||
                (want == ModuleDirection.BEARISH && vwap.vwapSlopeUp && vwap.sigmaDeviation > 0.5) -> ConfirmationStatus.REJECTED
            else -> ConfirmationStatus.CONFLICTING
        }

        return ModuleConfirmation(
            moduleId = "D",
            moduleName = "Institutional VWAP",
            direction = vwap.direction,
            technicalScore = signedScore,
            weight = weight,
            confirmationStatus = status,
            dataQuality = vwap.dataQuality,
            explanation = vwap.explanation
        )
    }

    private fun buildOpenInterestModule(
        want: ModuleDirection,
        oi: OpenInterestAnalysis,
        weight: Double
    ): ModuleConfirmation {
        if (oi.dataQuality == ModuleDataQuality.UNAVAILABLE ||
            (oi.regime == PriceOiRegime.UNAVAILABLE && oi.direction == ModuleDirection.NEUTRAL)
        ) {
            return ModuleConfirmation(
                moduleId = "E",
                moduleName = "Open Interest",
                direction = ModuleDirection.NEUTRAL,
                technicalScore = 0,
                weight = weight,
                confirmationStatus = ConfirmationStatus.UNAVAILABLE,
                dataQuality = oi.dataQuality,
                explanation = oi.explanation
            )
        }

        val signedScore = when (oi.direction) {
            ModuleDirection.BULLISH -> if (oi.confirmationStatus == ConfirmationStatus.CONFIRMED) 78 else 50
            ModuleDirection.BEARISH -> if (oi.confirmationStatus == ConfirmationStatus.CONFIRMED) -78 else -50
            ModuleDirection.NEUTRAL -> 0
        }

        val status = when {
            oi.direction == ModuleDirection.NEUTRAL -> ConfirmationStatus.NEUTRAL
            oi.direction == want && oi.confirmationStatus == ConfirmationStatus.CONFIRMED -> ConfirmationStatus.CONFIRMED
            oi.direction == want -> ConfirmationStatus.SUPPORTIVE
            abs(signedScore) >= 65 -> ConfirmationStatus.REJECTED
            else -> ConfirmationStatus.CONFLICTING
        }

        return ModuleConfirmation(
            moduleId = "E",
            moduleName = "Open Interest",
            direction = oi.direction,
            technicalScore = signedScore,
            weight = weight,
            confirmationStatus = status,
            dataQuality = oi.dataQuality,
            explanation = oi.explanation
        )
    }

    private fun buildMomentumModule(
        want: ModuleDirection,
        entry: TimeframeTrendStatus,
        prevMacdHist: Double,
        rsiDivergence: Int,
        weight: Double
    ): ModuleConfirmation {
        val macdBull = entry.macdHist > 0.0
        val macdBear = entry.macdHist < 0.0
        val divOpposes = (want == ModuleDirection.BULLISH && rsiDivergence < 0) ||
            (want == ModuleDirection.BEARISH && rsiDivergence > 0)

        val dir = when {
            macdBull && entry.rsi14 >= 48.0 -> ModuleDirection.BULLISH
            macdBear && entry.rsi14 <= 52.0 -> ModuleDirection.BEARISH
            else -> ModuleDirection.NEUTRAL
        }

        val rawScore = when (dir) {
            ModuleDirection.BULLISH -> if (entry.macdHist > prevMacdHist && entry.rsi14 in 48.0..68.0) 80 else 55
            ModuleDirection.BEARISH -> if (entry.macdHist < prevMacdHist && entry.rsi14 in 32.0..52.0) -80 else -55
            ModuleDirection.NEUTRAL -> 0
        }

        val status = when {
            divOpposes -> ConfirmationStatus.REJECTED
            dir == want && abs(rawScore) >= 75 -> ConfirmationStatus.CONFIRMED
            dir == want -> ConfirmationStatus.SUPPORTIVE
            dir == ModuleDirection.NEUTRAL -> ConfirmationStatus.NEUTRAL
            else -> ConfirmationStatus.CONFLICTING
        }

        return ModuleConfirmation(
            moduleId = "F",
            moduleName = "Momentum (RSI/MACD)",
            direction = dir,
            technicalScore = if (divOpposes) (if (want == ModuleDirection.BULLISH) -70 else 70) else rawScore,
            weight = weight,
            confirmationStatus = status,
            dataQuality = ModuleDataQuality.VALID,
            explanation = "RSI ${String.format(Locale.US, "%.1f", entry.rsi14)} • MACD Hist ${String.format(Locale.US, "%+.4f", entry.macdHist)}" +
                if (divOpposes) " • Opposing Swing RSI Divergence" else ""
        )
    }

    private fun buildMtfModule(
        want: ModuleDirection,
        hasMtfConsensus: Boolean,
        mtfStatuses: Map<Timeframe, TimeframeTrendStatus>,
        weight: Double,
        allowContextualCountertrend: Boolean = false
    ): ModuleConfirmation {
        val bullCount = mtfStatuses.values.count { it.trend.isBullish }
        val bearCount = mtfStatuses.values.count { it.trend.isBearish }
        val total = mtfStatuses.size.coerceAtLeast(1)

        val dir = when {
            bullCount > bearCount && hasMtfConsensus -> ModuleDirection.BULLISH
            bearCount > bullCount && hasMtfConsensus -> ModuleDirection.BEARISH
            bullCount > bearCount -> ModuleDirection.BULLISH
            bearCount > bullCount -> ModuleDirection.BEARISH
            else -> ModuleDirection.NEUTRAL
        }
        val rawScore = when (dir) {
            ModuleDirection.BULLISH -> ((bullCount.toDouble() / total) * 100.0).roundToInt()
            ModuleDirection.BEARISH -> -((bearCount.toDouble() / total) * 100.0).roundToInt()
            ModuleDirection.NEUTRAL -> 0
        }
        val status = when {
            hasMtfConsensus && dir == want -> ConfirmationStatus.CONFIRMED
            dir == want -> ConfirmationStatus.SUPPORTIVE
            allowContextualCountertrend -> ConfirmationStatus.NEUTRAL
            !hasMtfConsensus -> ConfirmationStatus.CONFLICTING
            else -> ConfirmationStatus.REJECTED
        }
        return ModuleConfirmation(
            moduleId = "G",
            moduleName = "MTF Alignment",
            direction = dir,
            technicalScore = rawScore,
            weight = weight,
            confirmationStatus = status,
            dataQuality = ModuleDataQuality.VALID,
            explanation = "$bullCount/${mtfStatuses.size} Bullish vs $bearCount/${mtfStatuses.size} Bearish across TFs"
        )
    }
}
