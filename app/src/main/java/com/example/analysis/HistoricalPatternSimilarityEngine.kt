package com.example.analysis

import com.example.model.Candle
import com.example.model.DirectionalBias
import com.example.model.HistoricalPatternFeatureVector
import com.example.model.HistoricalPatternMatch
import com.example.model.HistoricalReliabilityLevel
import com.example.model.HistoricalSimilarityReport
import com.example.model.MarketRegime8
import com.example.model.MarketStructureState
import com.example.model.TrendLifecycleStage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

class HistoricalPatternSimilarityEngine(
    private val horizonBars: Int = 24,
    private val minMatchesRequired: Int = 5
) {

    fun extractFeatureVectors(
        symbol: String,
        timeframe: String,
        candles: List<Candle>,
        regimes: List<MarketRegime8>? = null,
        lifecycles: List<TrendLifecycleStage>? = null,
        biases: List<DirectionalBias>? = null,
        structures: List<MarketStructureState>? = null
    ): List<HistoricalPatternFeatureVector> {
        val n = candles.size
        if (n < 50) return emptyList()

        val closes = candles.map { it.close }
        val ema20 = TechnicalAnalyzer.computeEma(closes, 20)
        val ema50 = TechnicalAnalyzer.computeEma(closes, 50)
        val rsiVals = TechnicalAnalyzer.computeRsi(closes, 14)
        val macdBundle = TechnicalAnalyzer.computeMacd(closes, 12, 26, 9)
        val adxPoints = MarketIndicators.computeAdx(candles, 14)
        val atrs = TechnicalAnalyzer.computeAtr(candles, 14)
        val bb = TechnicalAnalyzer.computeBollingerBands(closes, 20, 2.0)
        val volSma = TechnicalAnalyzer.computeSma(candles.map { it.volume }, 20)

        val vectors = mutableListOf<HistoricalPatternFeatureVector>()

        for (i in 35 until n) {
            val c = candles[i]
            val rsi = rsiVals.getOrNull(i) ?: continue
            val mHist = macdBundle.third.getOrNull(i) ?: continue
            val adx = adxPoints.getOrNull(i)?.adx ?: continue
            val atr = atrs.getOrNull(i) ?: continue
            val bbU = bb.first.getOrNull(i) ?: continue
            val bbL = bb.third.getOrNull(i) ?: continue
            val vSma = volSma.getOrNull(i) ?: continue
            val e20 = ema20.getOrNull(i) ?: c.close
            val e50 = ema50.getOrNull(i) ?: c.close

            if (c.close <= 0.0) continue

            val atrPct = (atr / c.close) * 100.0
            val bbWidthPct = ((bbU - bbL) / c.close) * 100.0
            val volRatio = if (vSma > 0) c.volume / vSma else 1.0
            val mHistNorm = max(-1.0, min(1.0, if (atr > 0) mHist / atr else 0.0))

            val bias = biases?.getOrNull(i) ?: run {
                val prevClose20 = candles.getOrNull(i - 20)?.close ?: c.close
                when {
                    e20 > e50 && c.close > prevClose20 -> DirectionalBias.BULLISH
                    e20 < e50 && c.close < prevClose20 -> DirectionalBias.BEARISH
                    else -> DirectionalBias.NEUTRAL
                }
            }

            val regime = regimes?.getOrNull(i) ?: when {
                bbWidthPct < 1.8 && adx < 18.0 -> MarketRegime8.VOLATILITY_COMPRESSION
                atrPct > 3.5 -> MarketRegime8.HIGH_VOLATILITY
                adx >= 24.0 && e20 > e50 -> MarketRegime8.STRONG_BULLISH_TREND
                adx >= 24.0 && e20 < e50 -> MarketRegime8.STRONG_BEARISH_TREND
                adx < 18.0 -> MarketRegime8.RANGE_BOUND
                abs(e20 - e50) / c.close < 0.0025 -> MarketRegime8.TREND_TRANSITION
                else -> MarketRegime8.WEAK_TREND
            }

            val extAtr = if (atr > 0.0) abs(c.close - e20) / atr else 0.0
            val lifecycle = lifecycles?.getOrNull(i) ?: when {
                rsi > 76.0 || rsi < 24.0 || extAtr > 3.2 -> TrendLifecycleStage.TREND_EXHAUSTION
                extAtr > 2.1 -> TrendLifecycleStage.MATURE_TREND
                abs(e20 - e50) / c.close < 0.004 && adx < 22.0 -> TrendLifecycleStage.EARLY_FORMATION
                adx < 25.0 && abs(mHistNorm) > 0.15 -> TrendLifecycleStage.EARLY_TREND
                else -> TrendLifecycleStage.ACTIVE_TREND
            }

            val structure = structures?.getOrNull(i) ?: run {
                val recentHigh = candles.subList(max(0, i - 10), i).maxOfOrNull { it.high } ?: c.high
                val recentLow = candles.subList(max(0, i - 10), i).minOfOrNull { it.low } ?: c.low
                when {
                    c.close > recentHigh && e20 >= e50 -> MarketStructureState.UPTREND_HH_HL
                    c.close < recentLow && e20 <= e50 -> MarketStructureState.DOWNTREND_LH_LL
                    abs(e20 - e50) / c.close < 0.002 -> MarketStructureState.TRANSITION
                    bias == DirectionalBias.BULLISH -> MarketStructureState.UPTREND_HH_HL
                    bias == DirectionalBias.BEARISH -> MarketStructureState.DOWNTREND_LH_LL
                    else -> MarketStructureState.RANGING
                }
            }

            val fVec = listOf(
                max(0.0, min(1.0, rsi / 100.0)),
                (mHistNorm + 1.0) / 2.0,
                max(0.0, min(1.0, adx / 100.0)),
                min(1.0, atrPct / 5.0),
                min(1.0, bbWidthPct / 10.0),
                min(1.0, volRatio / 3.0),
                regimeToNum(regime),
                lifecycleToNum(lifecycle),
                if (bias == DirectionalBias.BULLISH) 1.0 else if (bias == DirectionalBias.BEARISH) 0.0 else 0.5,
                structureToNum(structure)
            )

            // Forward outcomes
            var fwdMfe: Double? = null
            var fwdMae: Double? = null
            var fwdReturn: Double? = null
            var tp1Hit: Boolean? = null
            var slHit: Boolean? = null
            var barsOut: Int? = null

            if (i + horizonBars < n) {
                var maxH = Double.NEGATIVE_INFINITY
                var minL = Double.POSITIVE_INFINITY
                val endIdx = min(n - 1, i + horizonBars)

                for (k in (i + 1)..endIdx) {
                    if (candles[k].high > maxH) maxH = candles[k].high
                    if (candles[k].low < minL) minL = candles[k].low
                }

                val finalClose = candles[endIdx].close
                val isBull = bias != DirectionalBias.BEARISH

                if (isBull) {
                    fwdMfe = min(25.0, max(0.0, ((maxH - c.close) / c.close) * 100.0))
                    fwdMae = min(25.0, max(0.0, ((c.close - minL) / c.close) * 100.0))
                    fwdReturn = ((finalClose - c.close) / c.close) * 100.0
                } else {
                    fwdMfe = min(25.0, max(0.0, ((c.close - minL) / c.close) * 100.0))
                    fwdMae = min(25.0, max(0.0, ((maxH - c.close) / c.close) * 100.0))
                    fwdReturn = ((c.close - finalClose) / c.close) * 100.0
                }
                val tpDist = atrPct * 1.5
                val slDist = atrPct * 1.5
                tp1Hit = fwdMfe >= tpDist
                slHit = fwdMae >= slDist
                barsOut = endIdx - i
            }

            vectors.add(
                HistoricalPatternFeatureVector(
                    symbol = symbol,
                    timeframe = timeframe,
                    candleTime = c.openTime,
                    closePrice = c.close,
                    regime = regime,
                    lifecycleStage = lifecycle,
                    directionalBias = bias,
                    rsi14 = rsi,
                    macdHist = mHist,
                    adx14 = adx,
                    atrPct = atrPct,
                    bbWidthPct = bbWidthPct,
                    volumeRatio = volRatio,
                    candlePattern = null,
                    structureState = structure,
                    featureVector = fVec,
                    fwdMfePct = fwdMfe,
                    fwdMaePct = fwdMae,
                    fwdReturnPct = fwdReturn,
                    tp1Reached = tp1Hit,
                    slReached = slHit,
                    barsToOutcome = barsOut
                )
            )
        }

        return vectors
    }

    fun findSimilarSituations(
        queryVector: HistoricalPatternFeatureVector,
        historyVectors: List<HistoricalPatternFeatureVector>,
        queryBias: DirectionalBias = DirectionalBias.BULLISH,
        maxMatches: Int = 15
    ): HistoricalSimilarityReport {
        val minGapTime = 24L * 3600 * 1000
        val candidates = mutableListOf<Pair<HistoricalPatternFeatureVector, Double>>()

        for (h in historyVectors) {
            if (abs(h.candleTime - queryVector.candleTime) < minGapTime) continue
            if (h.fwdMfePct == null) continue

            val sim = computeWeightedCosineSimilarity(queryVector.featureVector, h.featureVector)
            if (sim >= 0.70) {
                candidates.add(h to sim)
            }
        }

        candidates.sortByDescending { it.second }
        val top = candidates.take(maxMatches)

        if (top.size < minMatchesRequired) {
            return buildEmptyReport(
                queryVector.symbol,
                queryVector.timeframe,
                queryVector.candleTime,
                partialMatchCount = top.size,
                minRequired = minMatchesRequired
            )
        }

        var totalSim = 0.0
        var bullContCount = 0
        var bearContCount = 0
        var revCount = 0
        var totalMfe = 0.0
        var totalMae = 0.0
        var tp1Hits = 0
        var tp2Hits = 0
        var slHits = 0
        val barsList = mutableListOf<Int>()
        val matches = mutableListOf<HistoricalPatternMatch>()

        for ((v, sim) in top) {
            totalSim += sim
            val mfe = min(25.0, max(0.0, v.fwdMfePct ?: 0.0))
            val mae = min(25.0, max(0.0, v.fwdMaePct ?: 0.0))
            val ret = v.fwdReturnPct ?: 0.0
            totalMfe += mfe
            totalMae += mae
            val barsOut = v.barsToOutcome ?: horizonBars
            barsList.add(barsOut)

            val isCont = ret > 0
            val isRev = ret < 0

            if (isCont) {
                if (queryBias == DirectionalBias.BULLISH) bullContCount++
                else if (queryBias == DirectionalBias.BEARISH) bearContCount++
                else if (v.directionalBias == DirectionalBias.BEARISH) bearContCount++ else bullContCount++
            } else if (isRev) {
                revCount++
            }

            val tp1 = v.tp1Reached ?: (mfe >= 1.5 * v.atrPct)
            val tp2 = mfe >= 3.0 * v.atrPct
            val sl = v.slReached ?: (mae >= 1.5 * v.atrPct)

            if (tp1) tp1Hits++
            if (tp2) tp2Hits++
            if (sl) slHits++

            matches.add(
                HistoricalPatternMatch(
                    matchedCandleTime = v.candleTime,
                    matchedClosePrice = v.closePrice,
                    similarityScore = (sim * 1000.0).roundToLong() / 1000.0,
                    regime = v.regime,
                    lifecycleStage = v.lifecycleStage,
                    candlePattern = v.candlePattern,
                    structureState = v.structureState,
                    subsequentMfePct = (mfe * 100.0).roundToLong() / 100.0,
                    subsequentMaePct = (mae * 100.0).roundToLong() / 100.0,
                    subsequentReturnPct = (ret * 100.0).roundToLong() / 100.0,
                    tp1Hit = tp1,
                    slHit = sl,
                    barsToOutcome = barsOut,
                    isContinuation = isCont,
                    isReversal = isRev
                )
            )
        }

        val count = top.size
        val avgSim = totalSim / count
        val bullContProb = (bullContCount.toDouble() / count) * 100.0
        val bearContProb = (bearContCount.toDouble() / count) * 100.0
        val revProb = (revCount.toDouble() / count) * 100.0
        val avgMfe = totalMfe / count
        val avgMae = totalMae / count
        val tp1Rate = (tp1Hits.toDouble() / count) * 100.0
        val tp2Rate = (tp2Hits.toDouble() / count) * 100.0
        val slRate = (slHits.toDouble() / count) * 100.0
        val expectedRR = if (avgMae > 1e-6) avgMfe / avgMae else 0.0

        val sortedBars = barsList.sorted()
        val medianBars = if (sortedBars.isNotEmpty()) sortedBars[sortedBars.size / 2] else 0

        val p = tp1Hits.toDouble() / count
        val margin = min(35.0, (1.96 * sqrt((p * (1.0 - p)) / count) * 100.0).roundToInt().toDouble())

        val reliability = when {
            count >= 12 && avgSim >= 0.85 -> HistoricalReliabilityLevel.HIGH
            count >= 6 && avgSim >= 0.75 -> HistoricalReliabilityLevel.MEDIUM
            else -> HistoricalReliabilityLevel.LOW
        }

        val summary = "%d historical pattern matches found (Avg similarity %.1f%%). Historical TP1 hit rate: %.1f%%, Expected R:R: %.2f:1.".format(
            count, avgSim * 100.0, tp1Rate, expectedRR
        )

        return HistoricalSimilarityReport(
            symbol = queryVector.symbol,
            timeframe = queryVector.timeframe,
            queryCandleTime = queryVector.candleTime,
            matchesFoundCount = count,
            avgSimilarityScore = (avgSim * 100.0).roundToLong() / 100.0,
            bullishContinuationProbabilityPct = (bullContProb * 10.0).roundToLong() / 10.0,
            bearishContinuationProbabilityPct = (bearContProb * 10.0).roundToLong() / 10.0,
            reversalProbabilityPct = (revProb * 10.0).roundToLong() / 10.0,
            avgMfePct = (avgMfe * 100.0).roundToLong() / 100.0,
            avgMaePct = (avgMae * 100.0).roundToLong() / 100.0,
            expectedRewardToRisk = (expectedRR * 100.0).roundToLong() / 100.0,
            tp1HitRatePct = (tp1Rate * 10.0).roundToLong() / 10.0,
            tp2HitRatePct = (tp2Rate * 10.0).roundToLong() / 10.0,
            slHitRatePct = (slRate * 10.0).roundToLong() / 10.0,
            medianBarsToOutcome = medianBars,
            sampleSize = count,
            confidenceIntervalMarginPct = margin,
            evidenceReliability = reliability,
            summary = summary,
            topMatches = matches,
            insufficientData = false
        )
    }

    private fun computeWeightedCosineSimilarity(a: List<Double>, b: List<Double>): Double {
        if (a.size != b.size || a.isEmpty()) return 0.0
        var dot = 0.0
        var magA = 0.0
        var magB = 0.0
        for (i in a.indices) {
            val w = FEATURE_WEIGHTS.getOrElse(i) { 1.0 }
            val wa = a[i] * w
            val wb = b[i] * w
            dot += wa * wb
            magA += wa * wa
            magB += wb * wb
        }
        if (magA <= 0.0 || magB <= 0.0) return 0.0
        return dot / (sqrt(magA) * sqrt(magB))
    }

    private fun regimeToNum(regime: MarketRegime8): Double {
        return when (regime) {
            MarketRegime8.STRONG_BULLISH_TREND -> 1.0
            MarketRegime8.WEAK_TREND -> 0.7
            MarketRegime8.RANGE_BOUND -> 0.5
            MarketRegime8.VOLATILITY_COMPRESSION -> 0.4
            MarketRegime8.HIGH_VOLATILITY -> 0.3
            MarketRegime8.TREND_TRANSITION -> 0.2
            MarketRegime8.STRONG_BEARISH_TREND -> 0.0
            else -> 0.5
        }
    }

    private fun lifecycleToNum(stage: TrendLifecycleStage): Double {
        return when (stage) {
            TrendLifecycleStage.EARLY_FORMATION -> 0.1
            TrendLifecycleStage.EARLY_EXPANSION -> 0.2
            TrendLifecycleStage.EARLY_TREND -> 0.3
            TrendLifecycleStage.TREND_EXPANSION -> 0.5
            TrendLifecycleStage.ACTIVE_TREND -> 0.7
            TrendLifecycleStage.MATURE_TREND -> 0.85
            TrendLifecycleStage.TREND_EXHAUSTION -> 0.95
            TrendLifecycleStage.EXHAUSTED_TREND -> 1.0
            else -> 0.5
        }
    }

    private fun structureToNum(state: MarketStructureState): Double {
        return when (state) {
            MarketStructureState.UPTREND_HH_HL -> 1.0
            MarketStructureState.TRANSITION -> 0.5
            MarketStructureState.RANGING -> 0.3
            MarketStructureState.DOWNTREND_LH_LL -> 0.0
        }
    }

    private fun buildEmptyReport(
        symbol: String,
        timeframe: String,
        candleTime: Long,
        partialMatchCount: Int = 0,
        minRequired: Int = minMatchesRequired
    ): HistoricalSimilarityReport {
        return HistoricalSimilarityReport(
            symbol = symbol,
            timeframe = timeframe,
            queryCandleTime = candleTime,
            matchesFoundCount = 0,
            avgSimilarityScore = 0.0,
            bullishContinuationProbabilityPct = 0.0,
            bearishContinuationProbabilityPct = 0.0,
            reversalProbabilityPct = 0.0,
            avgMfePct = 0.0,
            avgMaePct = 0.0,
            expectedRewardToRisk = 0.0,
            tp1HitRatePct = 0.0,
            tp2HitRatePct = 0.0,
            slHitRatePct = 0.0,
            medianBarsToOutcome = 0,
            sampleSize = partialMatchCount,
            confidenceIntervalMarginPct = 0.0,
            evidenceReliability = HistoricalReliabilityLevel.INSUFFICIENT_DATA,
            summary = "Insufficient historical pattern matches ($partialMatchCount/$minRequired minimum required).",
            topMatches = emptyList(),
            insufficientData = true
        )
    }

    companion object {
        private val FEATURE_WEIGHTS = doubleArrayOf(1.2, 1.1, 1.2, 0.8, 0.8, 0.7, 1.5, 1.3, 1.2, 1.4)
    }
}
