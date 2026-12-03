package com.example.analysis.elliott

import com.example.analysis.MarketStructureEngine
import com.example.analysis.SharedIndicatorEngine
import com.example.model.Candle
import com.example.model.MarketStructureAnalysis
import com.example.model.MarketStructureState
import com.example.model.MtfWaveAlignment
import com.example.model.MtfWaveSnapshot
import com.example.model.ReversalDirection
import com.example.model.ReversalLifecycleState
import com.example.model.Timeframe
import com.example.model.TrendReversalAnalysis
import com.example.model.WaveCountCandidate
import com.example.model.WaveDirection
import com.example.model.WavePatternType
import com.example.model.WaveReversalSignal
import com.example.model.WaveReversalState
import com.example.model.WaveScoreBreakdown
import com.example.model.WaveValidityState
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Module 8: Multi-Timeframe Wave Engine (1D -> 4H -> 1H -> 15m).
 */
object MultiTimeframeWaveEngine {

    private val HIERARCHY_ORDER = listOf(Timeframe.D1, Timeframe.H4, Timeframe.H1, Timeframe.M15, Timeframe.M5)

    fun evaluateHierarchy(
        symbol: String,
        entryTimeframe: Timeframe,
        entryPrimary: WaveCountCandidate?,
        candlesByTimeframe: Map<Timeframe, List<Candle>>,
        nowMillis: Long,
        allowStaleHistorical: Boolean = false
    ): MtfWaveAlignment {
        val snapshots = linkedMapOf<Timeframe, MtfWaveSnapshot>()
        val missing = mutableListOf<Timeframe>()
        val conflicts = mutableListOf<String>()

        val relevantTfs = HIERARCHY_ORDER.filter { it.durationMillis >= entryTimeframe.durationMillis }
            .ifEmpty { listOf(entryTimeframe) }

        relevantTfs.forEach { tf ->
            if (tf == entryTimeframe && entryPrimary != null) {
                snapshots[tf] = MtfWaveSnapshot(
                    timeframe = tf,
                    degree = entryPrimary.degree,
                    primaryDirection = entryPrimary.direction,
                    patternType = entryPrimary.patternType,
                    currentWaveLabel = entryPrimary.currentWaveLabel,
                    validityState = entryPrimary.validityState,
                    waveScore = entryPrimary.waveScore,
                    invalidationLevel = entryPrimary.invalidationLevel,
                    summary = "${entryPrimary.direction.label} ${entryPrimary.patternType.label} (${entryPrimary.currentWaveLabel})"
                )
                return@forEach
            }

            val raw = candlesByTimeframe[tf]
            val closed = if (raw.isNullOrEmpty()) emptyList()
            else if (allowStaleHistorical) raw.sortedBy { it.openTime }
            else raw.filter { it.closeTime <= nowMillis }.sortedBy { it.openTime }

            if (closed.size < 45) {
                missing += tf
                return@forEach
            }

            val series = SharedIndicatorEngine.getOrCompute(symbol, tf, closed, includeAdx = false).series
            val evalIdx = closed.lastIndex
            val atr = series.atr14.getOrNull(evalIdx) ?: (closed[evalIdx].close * 0.01)
            val pivotRes = WavePivotDetector.detectAdaptivePivots(closed, series.atr14, evalIdx)
            val hyps = WavePatternDetectors.generateAllHypotheses(closed, pivotRes.pivots, atr, evalIdx)
            val best = hyps.map { h ->
                val autoInv = WaveInvalidationEngine.checkAutoInvalidation(h, closed, evalIdx)
                val validity = WaveValidationEngine.validate(h, pivotRes.hasProvisionalPivot, autoInv)
                val fib = FibonacciWaveEngine.evaluate(h, atr)
                val rawRankScore = h.structureScoreHint + fib.accuracyScorePts + if (validity == WaveValidityState.INVALID) -25 else 15
                Triple(h, validity, rawRankScore)
            }.maxByOrNull { it.third }

            if (best == null) {
                missing += tf
                return@forEach
            }

            val (hyp, validity, rankScore) = best
            val degree = WaveDegreeAnalyzer.classifyDegree(tf, hyp.pivots)
            val normalized = ((rankScore / 60.0) * 100.0).roundToInt().coerceIn(20, 95)
            snapshots[tf] = MtfWaveSnapshot(
                timeframe = tf,
                degree = degree,
                primaryDirection = hyp.direction,
                patternType = hyp.patternType,
                currentWaveLabel = hyp.currentWaveLabel,
                validityState = validity,
                waveScore = normalized,
                invalidationLevel = hyp.invalidationLevel,
                summary = "${hyp.direction.label} ${hyp.patternType.label} (${hyp.currentWaveLabel})"
            )
        }

        var bullWeight = 0.0
        var bearWeight = 0.0
        var totalWeight = 0.0
        snapshots.forEach { (tf, snap) ->
            if (snap.validityState == WaveValidityState.INVALID) return@forEach
            val w = when (tf) {
                Timeframe.D1 -> 3.0
                Timeframe.H4 -> 2.5
                Timeframe.H1 -> 2.0
                Timeframe.M15 -> 1.5
                else -> 1.0
            }
            totalWeight += w
            when (snap.primaryDirection) {
                WaveDirection.BULLISH -> bullWeight += w
                WaveDirection.BEARISH -> bearWeight += w
                WaveDirection.NEUTRAL -> {}
            }
        }

        val overallBias = when {
            totalWeight <= 0.0 -> entryPrimary?.direction ?: WaveDirection.NEUTRAL
            bullWeight >= bearWeight * 1.25 && bullWeight > 0 -> WaveDirection.BULLISH
            bearWeight >= bullWeight * 1.25 && bearWeight > 0 -> WaveDirection.BEARISH
            else -> WaveDirection.NEUTRAL
        }

        val dominantWeight = maxOf(bullWeight, bearWeight)
        val alignmentScore = if (totalWeight > 0.0) {
            ((dominantWeight / totalWeight) * 100.0).roundToInt().coerceIn(0, 100)
        } else 50

        // Detect parent-child wave conflicts
        val htfSnap = snapshots[Timeframe.D1] ?: snapshots[Timeframe.H4] ?: snapshots[Timeframe.H1]
        if (htfSnap != null && entryPrimary != null &&
            htfSnap.validityState != WaveValidityState.INVALID &&
            entryPrimary.validityState != WaveValidityState.INVALID &&
            htfSnap.primaryDirection != WaveDirection.NEUTRAL &&
            entryPrimary.direction != WaveDirection.NEUTRAL &&
            htfSnap.primaryDirection != entryPrimary.direction
        ) {
            conflicts += "${htfSnap.timeframe.label} ${htfSnap.primaryDirection.label} (${htfSnap.currentWaveLabel}) opposes ${entryTimeframe.label} ${entryPrimary.direction.label} (${entryPrimary.currentWaveLabel})"
        }

        val nestingSummary = if (snapshots.isEmpty()) {
            "Insufficient multi-timeframe history for parent-child wave nesting"
        } else {
            snapshots.values.joinToString(" -> ") { "${it.timeframe.label}:${it.currentWaveLabel}(${it.primaryDirection.label.take(4)})" }
        }

        return MtfWaveAlignment(
            hierarchySnapshots = snapshots,
            overallWaveBias = overallBias,
            alignmentScore = alignmentScore,
            nestingSummary = nestingSummary,
            conflicts = conflicts,
            missingTimeframes = missing
        )
    }
}

/**
 * Module 11: Wave Confidence & Quality Scoring Engine (0..100 Wave Quality Score).
 * Weights: Structure 25% + Fib 20% + MTF 20% + Momentum 10% + Volume 10% + MarketStructure 10% + PivotClarity 5%.
 */
object WaveConfidenceEngine {

    fun score(
        hypothesis: RawWaveHypothesis,
        validityState: WaveValidityState,
        fibScorePts: Int, // 0..20
        mtfAlignment: MtfWaveAlignment,
        candles: List<Candle>,
        evalIndex: Int,
        rsiSeries: List<Double?>,
        macdHistSeries: List<Double?>,
        volSmaSeries: List<Double?>,
        marketStructure: MarketStructureAnalysis?
    ): WaveScoreBreakdown {
        val isBull = hypothesis.direction == WaveDirection.BULLISH
        val structPts = if (validityState == WaveValidityState.INVALID) {
            hypothesis.structureScoreHint.coerceAtMost(8)
        } else {
            hypothesis.structureScoreHint.coerceIn(0, 25)
        }

        val fibPts = fibScorePts.coerceIn(0, 20)

        // MTF Wave Alignment (0..20), normalized honestly if HTFs are absent
        val availableMtfCount = mtfAlignment.hierarchySnapshots.size
        val mtfPts: Int
        val mtfAvailable: Boolean
        if (availableMtfCount >= 2) {
            mtfAvailable = true
            val alignedWithOverall = mtfAlignment.overallWaveBias == hypothesis.direction
            mtfPts = when {
                alignedWithOverall && mtfAlignment.conflicts.isEmpty() ->
                    ((mtfAlignment.alignmentScore / 100.0) * 20.0).roundToInt().coerceIn(8, 20)
                alignedWithOverall -> 12
                mtfAlignment.overallWaveBias == WaveDirection.NEUTRAL -> 9
                else -> 4
            }
        } else {
            mtfAvailable = false
            mtfPts = 0
        }

        // Momentum Alignment (0..10)
        val rsi = rsiSeries.getOrNull(evalIndex)
        val macdH = macdHistSeries.getOrNull(evalIndex)
        val momAvailable = rsi != null && macdH != null
        val momPts = if (momAvailable) {
            val isTerminalW5 = hypothesis.currentWaveLabel.contains("5") || hypothesis.patternType == WavePatternType.ENDING_DIAGONAL
            when {
                isBull && macdH!! > 0.0 && rsi!! in 48.0..72.0 -> 10
                !isBull && macdH!! < 0.0 && rsi!! in 28.0..52.0 -> 10
                isTerminalW5 -> 6 // Wave 5 often transitions/diverges honestly
                (isBull && macdH!! > 0.0) || (!isBull && macdH!! < 0.0) -> 7
                else -> 3
            }
        } else 0

        // Volume Behavior (0..10): impulsive legs expand volume, corrective legs compress volume
        val volSma = volSmaSeries.getOrNull(evalIndex)
        val latestVol = candles.getOrNull(evalIndex)?.volume
        val volAvailable = volSma != null && volSma > 0.0 && latestVol != null
        val volPts = if (volAvailable) {
            val ratio = latestVol!! / volSma!!
            if (!hypothesis.patternType.isCorrective) {
                when {
                    ratio >= 1.35 -> 10
                    ratio >= 1.05 -> 8
                    ratio >= 0.80 -> 6
                    else -> 3
                }
            } else {
                when {
                    ratio <= 1.05 -> 9 // healthy lighter corrective pullback volume
                    ratio <= 1.40 -> 7
                    else -> 4
                }
            }
        } else 0

        // Market Structure Alignment (0..10)
        val msAvailable = marketStructure != null
        val msPts = if (marketStructure != null) {
            when {
                isBull && marketStructure.state == MarketStructureState.UPTREND_HH_HL -> 10
                !isBull && marketStructure.state == MarketStructureState.DOWNTREND_LH_LL -> 10
                isBull && marketStructure.lastEvent?.type?.isBullish == true -> 8
                !isBull && marketStructure.lastEvent?.type?.isBearish == true -> 8
                marketStructure.state == MarketStructureState.TRANSITION -> 5
                else -> 3
            }
        } else 0

        // Pivot Clarity (0..5)
        val confirmedRatio = if (hypothesis.pivots.isNotEmpty()) {
            hypothesis.pivots.count { it.isConfirmed }.toDouble() / hypothesis.pivots.size.toDouble()
        } else 0.0
        val avgProm = if (hypothesis.pivots.isNotEmpty()) hypothesis.pivots.map { it.atrProminence }.average() else 0.0
        val clarityPts = ((confirmedRatio * 3.0) + (if (avgProm >= 1.3) 2.0 else if (avgProm >= 0.9) 1.0 else 0.0))
            .roundToInt().coerceIn(0, 5)

        // Normalize for available weight coverage (never zero out a valid single-TF setup because HTF is absent)
        val activeMax = 25 + 20 + 5 +
            (if (mtfAvailable) 20 else 0) +
            (if (momAvailable) 10 else 0) +
            (if (volAvailable) 10 else 0) +
            (if (msAvailable) 10 else 0)

        val earned = structPts + fibPts + clarityPts + mtfPts + momPts + volPts + msPts
        var normalized = if (activeMax > 0) ((earned.toDouble() / activeMax.toDouble()) * 100.0).roundToInt() else 0
        if (validityState == WaveValidityState.INVALID) {
            normalized = normalized.coerceAtMost(35)
        } else if (validityState == WaveValidityState.PROVISIONAL) {
            normalized = normalized.coerceAtMost(89)
        }

        return WaveScoreBreakdown(
            structureValidityPts = structPts,
            fibonacciAccuracyPts = fibPts,
            mtfAlignmentPts = mtfPts,
            momentumAlignmentPts = momPts,
            volumeBehaviorPts = volPts,
            marketStructurePts = msPts,
            pivotClarityPts = clarityPts,
            coveragePct = activeMax,
            totalScore = normalized.coerceIn(0, 100)
        )
    }
}

/**
 * Module 12: Alternative Wave Count & Hysteresis Switcher (Primary + Alt 1 + Alt 2).
 */
object AlternativeWaveCountEngine {

    private const val HYSTERESIS_MARGIN_PTS = 6

    fun rankAndSelect(
        candidates: List<WaveCountCandidate>,
        previousPrimaryId: String? = null,
        previousPrimaryScore: Int? = null
    ): Pair<WaveCountCandidate?, List<WaveCountCandidate>> {
        if (candidates.isEmpty()) return null to emptyList()

        val sorted = candidates.sortedWith(
            compareByDescending<WaveCountCandidate> {
                when (it.validityState) {
                    WaveValidityState.VALID -> 3
                    WaveValidityState.PROVISIONAL -> 2
                    WaveValidityState.INVALID -> 0
                    WaveValidityState.UNAVAILABLE -> 0
                }
            }.thenByDescending { it.waveScore }
                .thenByDescending { it.pivots.size }
        )

        var chosenPrimary = sorted.first()
        // Hysteresis stability: avoid flip-flopping on minor 1-5pt noise unless previous primary broke
        if (previousPrimaryId != null && previousPrimaryScore != null) {
            val prevStillPresent = sorted.firstOrNull { it.id == previousPrimaryId }
            if (prevStillPresent != null &&
                prevStillPresent.validityState != WaveValidityState.INVALID &&
                prevStillPresent.id != chosenPrimary.id &&
                (chosenPrimary.waveScore - prevStillPresent.waveScore) < HYSTERESIS_MARGIN_PTS
            ) {
                chosenPrimary = prevStillPresent
            }
        }

        val rankedPrimary = chosenPrimary.copy(rank = 1)
        val remaining = sorted.filterNot { it.id == rankedPrimary.id }

        // Select diverse informative alternatives (prefer differing patternType or direction)
        val pickedAlts = mutableListOf<WaveCountCandidate>()
        for (c in remaining) {
            if (pickedAlts.size >= 2) break
            val redundant = pickedAlts.any { it.patternType == c.patternType && it.direction == c.direction }
            if (!redundant) pickedAlts += c.copy(rank = pickedAlts.size + 2)
        }
        if (pickedAlts.size < 2) {
            for (c in remaining) {
                if (pickedAlts.size >= 2) break
                if (pickedAlts.none { it.id == c.id }) {
                    pickedAlts += c.copy(rank = pickedAlts.size + 2)
                }
            }
        }

        return rankedPrimary to pickedAlts
    }
}

/**
 * Module 13: Wave Exhaustion & Reversal Analyzer (`NONE`, `POTENTIAL`, `CONFIRMED`, `INVALIDATED`).
 */
object WaveReversalAnalyzer {

    fun analyze(
        primary: WaveCountCandidate?,
        candles: List<Candle>,
        evalIndex: Int,
        atr: Double,
        rsiSeries: List<Double?>,
        macdHistSeries: List<Double?>,
        volSmaSeries: List<Double?>,
        marketStructure: MarketStructureAnalysis?,
        trendReversal: TrendReversalAnalysis?
    ): WaveReversalSignal {
        if (primary == null || candles.isEmpty() || evalIndex !in candles.indices) {
            return WaveReversalSignal(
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
                reason = "No active Elliott wave structure for reversal timing"
            )
        }

        val isTerminalWave = primary.currentWaveLabel.contains("5") ||
            primary.patternType == WavePatternType.ENDING_DIAGONAL ||
            primary.currentWaveLabel == "Wave C" ||
            primary.currentWaveLabel == "Wave Z"

        if (!isTerminalWave) {
            return WaveReversalSignal(
                state = WaveReversalState.NONE,
                reversalDirection = WaveDirection.NEUTRAL,
                triggerWave = primary.currentWaveLabel,
                exhaustionPrice = null,
                confirmationTriggerPrice = null,
                invalidationPrice = primary.invalidationLevel,
                divergenceDetected = false,
                volumeClimaxOrFade = false,
                fibTargetConfluence = false,
                confluenceFactors = emptyList(),
                reason = "${primary.currentWaveLabel} in progression — no terminal Wave 5 / C exhaustion"
            )
        }

        val bullWave = primary.direction == WaveDirection.BULLISH
        val revDir = if (bullWave) WaveDirection.BEARISH else WaveDirection.BULLISH
        val lastPivot = primary.pivots.lastOrNull()
        val prevSameSide = primary.pivots.getOrNull(primary.pivots.size - 3)

        // Divergence between W3 and W5 (or A and C) RSI
        var divDetected = false
        if (lastPivot != null && prevSameSide != null) {
            val rsiLast = rsiSeries.getOrNull(lastPivot.index)
            val rsiPrev = rsiSeries.getOrNull(prevSameSide.index)
            val macdLast = macdHistSeries.getOrNull(lastPivot.index)
            val macdPrev = macdHistSeries.getOrNull(prevSameSide.index)
            if (rsiLast != null && rsiPrev != null) {
                divDetected = if (bullWave) {
                    lastPivot.price >= prevSameSide.price && rsiLast < rsiPrev - 3.0
                } else {
                    lastPivot.price <= prevSameSide.price && rsiLast > rsiPrev + 3.0
                }
            }
            if (!divDetected && macdLast != null && macdPrev != null) {
                divDetected = if (bullWave) {
                    lastPivot.price >= prevSameSide.price && macdLast < macdPrev * 0.75
                } else {
                    lastPivot.price <= prevSameSide.price && macdLast > macdPrev * 0.75
                }
            }
        }

        // Volume climax or fading momentum on W5
        val volSma = volSmaSeries.getOrNull(evalIndex)
        val curVol = candles[evalIndex].volume
        val volRatio = if (volSma != null && volSma > 0.0) curVol / volSma else 1.0
        val volSignal = volRatio >= 1.6 || (lastPivot != null && prevSameSide != null && candles[lastPivot.index].volume < candles[prevSameSide.index].volume * 0.80)

        // Fib extension target cluster near last pivot
        val nearFib = lastPivot != null && primary.fibExtensions.any {
            abs(lastPivot.price - it.price) <= atr.coerceAtLeast(1e-9) * 0.85
        }

        // Closed-bar CHoCH/BOS opposing confirmation
        val lastEvent = marketStructure?.lastEvent
        val hasRecentOpposingBreak = lastEvent != null && lastEvent.ageBars <= 2 &&
            ((bullWave && lastEvent.type.isBearish) || (!bullWave && lastEvent.type.isBullish))
        val brokeW4 = primary.pivots.getOrNull(primary.pivots.size - 2)?.let { w4 ->
            val close = candles[evalIndex].close
            if (bullWave) close < w4.price else close > w4.price
        } == true
        val existingRevConfirmed = (trendReversal?.lifecycleState == ReversalLifecycleState.REVERSAL_CONFIRMED ||
            trendReversal?.confirmedReversal == true) &&
            trendReversal?.reversalDirection == if (bullWave) ReversalDirection.BEARISH_REVERSAL else ReversalDirection.BULLISH_REVERSAL

        val factors = buildList {
            if (primary.patternType == WavePatternType.ENDING_DIAGONAL) add("Ending Diagonal terminal wedge")
            if (divDetected) add("Momentum divergence at ${primary.currentWaveLabel}")
            if (nearFib) add("Wave Fibonacci extension target zone reached")
            if (volSignal) add("Volume exhaustion / climax behavior")
            if (hasRecentOpposingBreak) add("Closed-bar ${lastEvent!!.type.label}")
            if (brokeW4) add("Closed bar broke prior Wave 4 / Wave B boundary")
        }

        val lastPivotConfirmed = lastPivot?.isConfirmed == true
        val state = when {
            primary.isAutoInvalidated && trendReversal?.invalidationTriggered == true -> WaveReversalState.INVALIDATED
            lastPivotConfirmed &&
                (brokeW4 || existingRevConfirmed || (hasRecentOpposingBreak && brokeW4)) &&
                (divDetected || nearFib || primary.patternType == WavePatternType.ENDING_DIAGONAL) ->
                WaveReversalState.CONFIRMED
            divDetected || nearFib || primary.patternType == WavePatternType.ENDING_DIAGONAL ->
                WaveReversalState.POTENTIAL
            else -> WaveReversalState.NONE
        }

        return WaveReversalSignal(
            state = state,
            reversalDirection = if (state == WaveReversalState.NONE) WaveDirection.NEUTRAL else revDir,
            triggerWave = primary.currentWaveLabel,
            exhaustionPrice = lastPivot?.price,
            confirmationTriggerPrice = primary.pivots.getOrNull(primary.pivots.size - 2)?.price,
            invalidationPrice = lastPivot?.price,
            divergenceDetected = divDetected,
            volumeClimaxOrFade = volSignal,
            fibTargetConfluence = nearFib,
            confluenceFactors = factors,
            reason = if (factors.isEmpty()) "Terminal wave monitored; no exhaustion confluence yet"
            else "${state.label}: ${factors.joinToString(" • ")}"
        )
    }
}
