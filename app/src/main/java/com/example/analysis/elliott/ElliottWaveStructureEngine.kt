package com.example.analysis.elliott

import com.example.analysis.MarketStructureEngine
import com.example.analysis.SharedIndicatorEngine
import com.example.model.Candle
import com.example.model.ElliottWaveAnalysis
import com.example.model.ElliottWaveChartOverlay
import com.example.model.ElliottWaveSignalImpact
import com.example.model.MarketStructureAnalysis
import com.example.model.MtfWaveAlignment
import com.example.model.NetTradePlan
import com.example.model.Timeframe
import com.example.model.TrendReversalAnalysis
import com.example.model.WaveCountCandidate
import com.example.model.WaveDirection
import com.example.model.WaveFibonacciTarget
import com.example.model.WaveReversalSignal
import com.example.model.WaveReversalState
import com.example.model.WaveValidityState
import kotlin.math.abs

/**
 * Module 14: Main ElliottWaveStructureEngine orchestrator.
 * Module 15: ElliottWaveSignalIntegration (non-overridable gate & SL-safe integration).
 * Module 16: ElliottWaveVisualizationDataBuilder (chart-ready overlay coordinates).
 */
object ElliottWaveStructureEngine {

    private const val MIN_BARS_REQUIRED = 45

    fun analyze(
        symbol: String,
        entryTimeframe: Timeframe,
        candlesByTimeframe: Map<Timeframe, List<Candle>>,
        nowMillis: Long = System.currentTimeMillis(),
        allowStaleHistorical: Boolean = false,
        evalIndexOverride: Int? = null,
        marketStructureOverride: MarketStructureAnalysis? = null,
        trendReversal: TrendReversalAnalysis? = null,
        candidateIsShort: Boolean? = null,
        netTradePlan: NetTradePlan? = null,
        previousPrimaryId: String? = null,
        previousPrimaryScore: Int? = null
    ): ElliottWaveAnalysis {
        val rawEntry = candlesByTimeframe[entryTimeframe].orEmpty()
        val closedEntry = if (allowStaleHistorical) {
            rawEntry.sortedBy { it.openTime }
        } else {
            rawEntry.filter { it.closeTime <= nowMillis }.sortedBy { it.openTime }
        }

        val evalIndex = (evalIndexOverride ?: closedEntry.lastIndex).coerceAtMost(closedEntry.lastIndex)
        val latestClosedTime = if (evalIndex in closedEntry.indices) closedEntry[evalIndex].closeTime else nowMillis

        if (closedEntry.size < MIN_BARS_REQUIRED || evalIndex < 25) {
            val emptyMtf = MtfWaveAlignment(emptyMap(), WaveDirection.NEUTRAL, 0, "Insufficient closed history", emptyList(), listOf(entryTimeframe))
            return ElliottWaveAnalysis(
                symbol = symbol,
                timeframe = entryTimeframe,
                evaluatedAtMillis = nowMillis,
                latestClosedCandleTimeMillis = latestClosedTime,
                validityState = WaveValidityState.UNAVAILABLE,
                primaryCount = null,
                alternativeCounts = emptyList(),
                mtfAlignment = emptyMtf,
                reversalSignal = WaveReversalSignal(
                    state = WaveReversalState.NONE,
                    reversalDirection = WaveDirection.NEUTRAL,
                    triggerWave = "N/A",
                    exhaustionPrice = null,
                    confirmationTriggerPrice = null,
                    invalidationPrice = null,
                    divergenceDetected = false,
                    volumeClimaxOrFade = false,
                    fibTargetConfluence = false,
                    confluenceFactors = emptyList(),
                    reason = "Insufficient closed bars (${closedEntry.size}/$MIN_BARS_REQUIRED) for Elliott Wave analysis"
                ),
                overlay = ElliottWaveChartOverlay(symbol, entryTimeframe, emptyList(), null),
                signalImpact = ElliottWaveSignalImpact(0, false, false, null, emptyList(), null, "Wave data unavailable"),
                dataCoverageNote = "Closed ${entryTimeframe.label} bars: ${closedEntry.size} (min $MIN_BARS_REQUIRED needed for adaptive zigzag pivots)."
            )
        }

        val series = SharedIndicatorEngine.getOrCompute(symbol, entryTimeframe, closedEntry, includeAdx = false).series
        val atr = (series.atr14.getOrNull(evalIndex) ?: (closedEntry[evalIndex].close * 0.01))
            .coerceAtLeast(closedEntry[evalIndex].close * 0.001)
        val ms = marketStructureOverride ?: MarketStructureEngine.analyze(closedEntry, atr, evalIndex).analysis

        val pivotRes = WavePivotDetector.detectAdaptivePivots(closedEntry, series.atr14, evalIndex)
        val hypotheses = WavePatternDetectors.generateAllHypotheses(closedEntry, pivotRes.pivots, atr, evalIndex)

        if (hypotheses.isEmpty()) {
            val mtfOnly = MultiTimeframeWaveEngine.evaluateHierarchy(symbol, entryTimeframe, null, candlesByTimeframe, nowMillis, allowStaleHistorical)
            return ElliottWaveAnalysis(
                symbol = symbol,
                timeframe = entryTimeframe,
                evaluatedAtMillis = nowMillis,
                latestClosedCandleTimeMillis = latestClosedTime,
                validityState = WaveValidityState.UNAVAILABLE,
                primaryCount = null,
                alternativeCounts = emptyList(),
                mtfAlignment = mtfOnly,
                reversalSignal = WaveReversalSignal(
                    state = WaveReversalState.NONE,
                    reversalDirection = WaveDirection.NEUTRAL,
                    triggerWave = "N/A",
                    exhaustionPrice = null,
                    confirmationTriggerPrice = null,
                    invalidationPrice = null,
                    divergenceDetected = false,
                    volumeClimaxOrFade = false,
                    fibTargetConfluence = false,
                    confluenceFactors = emptyList(),
                    reason = "No clear Elliott impulse/corrective/triangle structure formed in current swing window"
                ),
                overlay = ElliottWaveChartOverlay(symbol, entryTimeframe, emptyList(), null),
                signalImpact = ElliottWaveSignalImpact(0, false, false, null, emptyList(), null, "Neutral / choppy pivot spacing"),
                dataCoverageNote = "${pivotRes.confirmedCount} confirmed pivots detected; awaiting clearer 4+ pivot wave geometry."
            )
        }

        // First-pass MTF evaluation using best geometric hypothesis as anchor
        val bestRaw = hypotheses.maxByOrNull { h ->
            val hardOk = h.ruleChecks.filter { it.isHardRule }.all { it.passed }
            h.structureScoreHint + if (hardOk) 20 else -20
        }!!
        val preAutoInv = WaveInvalidationEngine.checkAutoInvalidation(bestRaw, closedEntry, evalIndex)
        val preValidity = WaveValidationEngine.validate(bestRaw, pivotRes.hasProvisionalPivot, preAutoInv)
        val preFib = FibonacciWaveEngine.evaluate(bestRaw, atr)
        val preDegree = WaveDegreeAnalyzer.classifyDegree(entryTimeframe, bestRaw.pivots)
        val mtfStub = MtfWaveAlignment(emptyMap(), WaveDirection.NEUTRAL, 50, "", emptyList(), emptyList())
        val preBreakdown = WaveConfidenceEngine.score(
            bestRaw, preValidity, preFib.accuracyScorePts, mtfStub, closedEntry, evalIndex,
            series.rsi14, series.macdHist, series.volumeSma20, ms
        )
        val preCandidate = WaveCountCandidate(
            id = bestRaw.id,
            rank = 1,
            patternType = bestRaw.patternType,
            direction = bestRaw.direction,
            degree = preDegree,
            currentWaveLabel = bestRaw.currentWaveLabel,
            currentPhaseNote = bestRaw.currentPhaseNote,
            validityState = preValidity,
            waveScore = preBreakdown.totalScore,
            scoreBreakdown = preBreakdown,
            invalidationLevel = bestRaw.invalidationLevel,
            invalidationReason = bestRaw.invalidationReason,
            confirmationCondition = bestRaw.confirmationCondition,
            pivots = bestRaw.pivots,
            legs = bestRaw.legs,
            fibRetracements = preFib.retracements,
            fibExtensions = preFib.extensions,
            ruleChecks = bestRaw.ruleChecks,
            summary = "${bestRaw.direction.label} ${bestRaw.patternType.label} (${bestRaw.currentWaveLabel})",
            isAutoInvalidated = preAutoInv
        )

        val mtfAlignment = MultiTimeframeWaveEngine.evaluateHierarchy(
            symbol = symbol,
            entryTimeframe = entryTimeframe,
            entryPrimary = preCandidate,
            candlesByTimeframe = candlesByTimeframe,
            nowMillis = nowMillis,
            allowStaleHistorical = allowStaleHistorical
        )

        // Score all candidate hypotheses with complete MTF alignment context
        val scoredCandidates = hypotheses.map { hyp ->
            val autoInv = WaveInvalidationEngine.checkAutoInvalidation(hyp, closedEntry, evalIndex)
            val validity = WaveValidationEngine.validate(hyp, pivotRes.hasProvisionalPivot, autoInv)
            val fib = FibonacciWaveEngine.evaluate(hyp, atr)
            val degree = WaveDegreeAnalyzer.classifyDegree(entryTimeframe, hyp.pivots)
            val breakdown = WaveConfidenceEngine.score(
                hyp, validity, fib.accuracyScorePts, mtfAlignment, closedEntry, evalIndex,
                series.rsi14, series.macdHist, series.volumeSma20, ms
            )
            WaveCountCandidate(
                id = hyp.id,
                rank = 0,
                patternType = hyp.patternType,
                direction = hyp.direction,
                degree = degree,
                currentWaveLabel = hyp.currentWaveLabel,
                currentPhaseNote = hyp.currentPhaseNote,
                validityState = validity,
                waveScore = breakdown.totalScore,
                scoreBreakdown = breakdown,
                invalidationLevel = hyp.invalidationLevel,
                invalidationReason = hyp.invalidationReason,
                confirmationCondition = hyp.confirmationCondition,
                pivots = hyp.pivots,
                legs = hyp.legs,
                fibRetracements = fib.retracements,
                fibExtensions = fib.extensions,
                ruleChecks = hyp.ruleChecks,
                summary = "${hyp.direction.label} ${hyp.patternType.label} • ${hyp.currentWaveLabel} (${breakdown.totalScore}/100)",
                isAutoInvalidated = autoInv
            )
        }

        val (primary, alts) = AlternativeWaveCountEngine.rankAndSelect(
            candidates = scoredCandidates,
            previousPrimaryId = previousPrimaryId,
            previousPrimaryScore = previousPrimaryScore
        )

        val reversalSignal = WaveReversalAnalyzer.analyze(
            primary = primary,
            candles = closedEntry,
            evalIndex = evalIndex,
            atr = atr,
            rsiSeries = series.rsi14,
            macdHistSeries = series.macdHist,
            volSmaSeries = series.volumeSma20,
            marketStructure = ms,
            trendReversal = trendReversal
        )

        val overlay = ElliottWaveVisualizationDataBuilder.build(
            symbol = symbol,
            timeframe = entryTimeframe,
            primary = primary,
            alternatives = alts
        )

        val currentClose = closedEntry[evalIndex].close
        val signalImpact = ElliottWaveSignalIntegration.evaluateImpact(
            primary = primary,
            mtfAlignment = mtfAlignment,
            reversalSignal = reversalSignal,
            candidateIsShort = candidateIsShort,
            currentPrice = currentClose,
            atr = atr,
            netTradePlan = netTradePlan
        )

        val coverageNote = buildString {
            append("${pivotRes.confirmedCount} confirmed pivots")
            if (pivotRes.hasProvisionalPivot) append(" + 1 provisional forming pivot")
            if (mtfAlignment.missingTimeframes.isNotEmpty()) {
                append(" • Missing HTF: ${mtfAlignment.missingTimeframes.joinToString { it.label }}")
            }
        }

        return ElliottWaveAnalysis(
            symbol = symbol,
            timeframe = entryTimeframe,
            evaluatedAtMillis = nowMillis,
            latestClosedCandleTimeMillis = latestClosedTime,
            validityState = primary?.validityState ?: WaveValidityState.UNAVAILABLE,
            primaryCount = primary,
            alternativeCounts = alts,
            mtfAlignment = mtfAlignment,
            reversalSignal = reversalSignal,
            overlay = overlay,
            signalImpact = signalImpact,
            dataCoverageNote = coverageNote
        )
    }
}

/**
 * Module 15: Safe Institutional Signal & Risk Integration.
 * - Bounded additive confluence adjustment (-8..+6).
 * - NEVER boosts INVALID wave counts or turns NO_TRADE into CONFIRMED on its own.
 * - NEVER widens Stop-Loss beyond RiskManagementEngine structural bounds.
 */
object ElliottWaveSignalIntegration {

    fun evaluateImpact(
        primary: WaveCountCandidate?,
        mtfAlignment: MtfWaveAlignment,
        reversalSignal: WaveReversalSignal,
        candidateIsShort: Boolean?,
        currentPrice: Double,
        atr: Double,
        netTradePlan: NetTradePlan?
    ): ElliottWaveSignalImpact {
        if (primary == null || candidateIsShort == null || primary.validityState == WaveValidityState.UNAVAILABLE) {
            return ElliottWaveSignalImpact(0, false, false, null, emptyList(), null, "Neutral — no wave bias applied")
        }

        if (primary.validityState == WaveValidityState.INVALID) {
            return ElliottWaveSignalImpact(
                confluenceAdjustment = -2,
                waveAlignedWithSignal = false,
                waveBlocksSignal = false,
                blockReason = null,
                alignedTargets = emptyList(),
                tighterInvalidationLevel = null,
                summary = "Primary wave count INVALID — no positive confluence granted"
            )
        }

        val candidateDir = if (candidateIsShort) WaveDirection.BEARISH else WaveDirection.BULLISH
        val isAligned = primary.direction == candidateDir
        val isOpposing = primary.direction != WaveDirection.NEUTRAL && primary.direction != candidateDir

        // Check confirmed high-quality wave exhaustion reversal opposing the signal
        if (reversalSignal.state == WaveReversalState.CONFIRMED &&
            reversalSignal.reversalDirection != candidateDir &&
            primary.validityState == WaveValidityState.VALID &&
            primary.waveScore >= 72
        ) {
            return ElliottWaveSignalImpact(
                confluenceAdjustment = -8,
                waveAlignedWithSignal = false,
                waveBlocksSignal = true,
                blockReason = "Confirmed Elliott ${reversalSignal.triggerWave} reversal opposes ${candidateDir.label} setup",
                alignedTargets = emptyList(),
                tighterInvalidationLevel = null,
                summary = "Blocked by confirmed ${reversalSignal.triggerWave} exhaustion reversal"
            )
        }

        // Check strong opposing higher-degree Impulse (not corrective noise)
        if (isOpposing &&
            !primary.patternType.isCorrective &&
            primary.validityState == WaveValidityState.VALID &&
            primary.waveScore >= 75 &&
            mtfAlignment.overallWaveBias != candidateDir
        ) {
            return ElliottWaveSignalImpact(
                confluenceAdjustment = -6,
                waveAlignedWithSignal = false,
                waveBlocksSignal = false,
                blockReason = null,
                alignedTargets = emptyList(),
                tighterInvalidationLevel = null,
                summary = "Headwind: ${primary.direction.label} ${primary.currentWaveLabel} opposes ${candidateDir.label} entry (-6 pts)"
            )
        }

        // Entering in direction of potential terminal exhaustion -> small caution penalty
        if (isAligned && reversalSignal.state == WaveReversalState.POTENTIAL && primary.currentWaveLabel.contains("5")) {
            return ElliottWaveSignalImpact(
                confluenceAdjustment = -3,
                waveAlignedWithSignal = true,
                waveBlocksSignal = false,
                blockReason = null,
                alignedTargets = emptyList(),
                tighterInvalidationLevel = null,
                summary = "Late-cycle Wave 5 exhaustion watch (-3 pts)"
            )
        }

        if (isAligned) {
            val boost = when {
                primary.validityState == WaveValidityState.VALID && primary.waveScore >= 78 && mtfAlignment.conflicts.isEmpty() -> 5
                primary.validityState == WaveValidityState.VALID && primary.waveScore >= 65 -> 3
                primary.waveScore >= 60 -> 2
                else -> 1
            }.coerceIn(0, 6)

            val alignedTargets = primary.fibExtensions.filter { t ->
                if (!candidateIsShort) t.price > currentPrice + atr * 0.6 else t.price in 0.000001..(currentPrice - atr * 0.6)
            }.sortedBy { abs(it.price - currentPrice) }.take(3)

            // Only suggest tighter invalidation if strictly safer (closer to entry) than existing SL
            val tighterInv = if (netTradePlan != null) {
                val inv = primary.invalidationLevel
                if (!candidateIsShort && inv < currentPrice - atr * 0.4 && inv > netTradePlan.stopLoss) inv
                else if (candidateIsShort && inv > currentPrice + atr * 0.4 && inv < netTradePlan.stopLoss) inv
                else null
            } else null

            return ElliottWaveSignalImpact(
                confluenceAdjustment = boost,
                waveAlignedWithSignal = true,
                waveBlocksSignal = false,
                blockReason = null,
                alignedTargets = alignedTargets,
                tighterInvalidationLevel = tighterInv,
                summary = "+$boost wave confluence (${primary.patternType.label} • ${primary.currentWaveLabel})"
            )
        }

        return ElliottWaveSignalImpact(0, false, false, null, emptyList(), null, "Neutral wave context")
    }
}

/**
 * Module 16: Chart Overlay Coordinate Builder.
 */
object ElliottWaveVisualizationDataBuilder {
    fun build(
        symbol: String,
        timeframe: Timeframe,
        primary: WaveCountCandidate?,
        alternatives: List<WaveCountCandidate>
    ): ElliottWaveChartOverlay {
        val list = buildList {
            if (primary != null) add(primary)
            addAll(alternatives)
        }
        return ElliottWaveChartOverlay(
            symbol = symbol,
            timeframe = timeframe,
            counts = list,
            activeCountId = primary?.id
        )
    }
}
