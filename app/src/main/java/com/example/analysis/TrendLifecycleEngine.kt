package com.example.analysis

import com.example.model.Candle
import com.example.model.CandlestickPatternKind
import com.example.model.DirectionalBias
import com.example.model.FailedBreakoutAnalysis
import com.example.model.IndicatorSeries
import com.example.model.LiquidityAnalysis
import com.example.model.MarketRegime8
import com.example.model.MarketRegimeReport
import com.example.model.MarketStructureAnalysis
import com.example.model.MarketStructureState
import com.example.model.PersistedReversalStateRecord
import com.example.model.ReversalDirection
import com.example.model.ReversalLifecycleState
import com.example.model.ReversalProgressionState
import com.example.model.StructureBreakType
import com.example.model.TrendLifecycleReport
import com.example.model.TrendLifecycleStage
import com.example.model.TrendReversalAnalysis
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Separate Trend Lifecycle Intelligence Engine (Part 5).
 * Strictly causal up to [evalIndex]. Reuses precomputed indicator series and structure engines.
 *
 * Distinguishes:
 * - Five trend lifecycle stages: EARLY_TREND, ACTIVE_TREND, MATURE_TREND, EXHAUSTED_TREND, REVERSAL_NEW_TREND
 * - Five reversal progression states (+ NONE): EARLY_EXHAUSTION_WARNING, DEVELOPING_REVERSAL,
 *   CONFIRMED_STRUCTURAL_REVERSAL, FAILED_REVERSAL, NEW_TREND_ESTABLISHED
 * - Never classifies exhaustion by bar age alone; requires multi-factor structural/momentum/volume evidence.
 */
object TrendLifecycleEngine {

    fun analyze(
        closedCandles: List<Candle>,
        series: IndicatorSeries,
        adxSeries: List<AdxPoint?>?,
        regimeReport: MarketRegimeReport,
        marketStructure: MarketStructureAnalysis?,
        liquidity: LiquidityAnalysis?,
        failedBreakout: FailedBreakoutAnalysis?,
        trendReversal: TrendReversalAnalysis?,
        rsiDivergence: Int = 0,
        previousReversalState: PersistedReversalStateRecord? = null,
        evalIndex: Int = closedCandles.lastIndex
    ): TrendLifecycleReport {
        if (closedCandles.size < 25 || evalIndex < 24 || evalIndex > closedCandles.lastIndex) {
            return TrendLifecycleReport(
                stage = TrendLifecycleStage.EARLY_TREND,
                dominantTrendBias = DirectionalBias.NEUTRAL,
                reversalState = ReversalProgressionState.NONE,
                reversalDirection = ReversalDirection.NONE,
                exhaustionScore = 0,
                reversalProgressScore = 0,
                extensionAtr = 0.0,
                pullbackDepthPct = 0.0,
                emaSlopePct = 0.0,
                emaSeparationPct = 0.0,
                adx14 = 0.0,
                adxDelta5 = 0.0,
                trendPersistencePct = 0.0,
                hasRsiOrMacdDivergence = false,
                hasLiquiditySweep = false,
                hasFailedBreakout = false,
                hasChochShift = false,
                hasBosShift = false,
                isOverextended = false,
                blocksNewContinuation = false,
                evidence = listOf("Insufficient closed candle history (<25 bars)"),
                summary = "Trend lifecycle initialized (insufficient history)."
            )
        }

        val current = closedCandles[evalIndex]
        val close = current.close
        val ema20Series = series.ema20.ifEmpty { series.ema21 }
        val ema20 = ema20Series.getOrNull(evalIndex) ?: close
        val ema50 = series.ema50.getOrNull(evalIndex) ?: ema20
        val ema20Prev3 = ema20Series.getOrNull(max(0, evalIndex - 3)) ?: ema20
        val ema20Slope3 = if (ema20Prev3 > 0.0) ((ema20 - ema20Prev3) / ema20Prev3) * 100.0 else 0.0
        val emaSeparationPct = if (close > 0.0) (abs(ema20 - ema50) / close) * 100.0 else 0.0

        val atr14 = (series.atr14.getOrNull(evalIndex) ?: regimeReport.atrPct / 100.0 * close)
            .coerceAtLeast(close * 0.0005)
        val extensionAtr = (close - ema20) / atr14
        val absExtensionAtr = abs(extensionAtr)

        val adx14 = adxSeries?.getOrNull(evalIndex)?.adx ?: regimeReport.adx14
        val adxPrev5 = adxSeries?.getOrNull(max(0, evalIndex - 5))?.adx ?: adx14
        val adxDelta5 = adx14 - adxPrev5

        val rsi = series.rsi14.getOrNull(evalIndex) ?: 50.0
        val macdHist = series.macdHist.getOrNull(evalIndex) ?: 0.0
        val macdHistPrev1 = series.macdHist.getOrNull(max(0, evalIndex - 1)) ?: macdHist
        val macdHistPrev3 = series.macdHist.getOrNull(max(0, evalIndex - 3)) ?: macdHist

        val volSma = series.volumeSma20.getOrNull(evalIndex) ?: current.volume
        val volRatio = if (volSma > 0.0) current.volume / volSma else 1.0

        // Recent 24-bar high/low pullback depth
        val winStart = max(0, evalIndex - 23)
        var winHigh = Double.NEGATIVE_INFINITY
        var winLow = Double.POSITIVE_INFINITY
        for (i in winStart..evalIndex) {
            winHigh = max(winHigh, closedCandles[i].high)
            winLow = min(winLow, closedCandles[i].low)
        }

        // Dominant prior trend bias: look at regime, EMA50, external structure, and 24-bar trend context
        val extState = marketStructure?.externalState ?: MarketStructureState.RANGING
        val intState = marketStructure?.internalState ?: extState
        val dominantBias = when {
            regimeReport.regime == MarketRegime8.STRONG_BULLISH_TREND -> DirectionalBias.BULLISH
            regimeReport.regime == MarketRegime8.STRONG_BEARISH_TREND -> DirectionalBias.BEARISH
            extState == MarketStructureState.UPTREND_HH_HL && ema20 >= ema50 * 0.996 -> DirectionalBias.BULLISH
            extState == MarketStructureState.DOWNTREND_LH_LL && ema20 <= ema50 * 1.004 -> DirectionalBias.BEARISH
            regimeReport.directionalBias != DirectionalBias.NEUTRAL -> regimeReport.directionalBias
            ema20 > ema50 && regimeReport.ema50SlopePct > 0.0 -> DirectionalBias.BULLISH
            ema20 < ema50 && regimeReport.ema50SlopePct < 0.0 -> DirectionalBias.BEARISH
            else -> DirectionalBias.NEUTRAL
        }

        val pullbackDepthPct = when (dominantBias) {
            DirectionalBias.BULLISH -> if (winHigh > 0.0) ((winHigh - close) / winHigh).coerceAtLeast(0.0) * 100.0 else 0.0
            DirectionalBias.BEARISH -> if (winLow > 0.0) ((close - winLow) / winLow).coerceAtLeast(0.0) * 100.0 else 0.0
            DirectionalBias.NEUTRAL -> 0.0
        }

        // Opposing reversal direction relative to dominant prior trend
        val counterIsBullish = dominantBias == DirectionalBias.BEARISH
        val counterIsBearish = dominantBias == DirectionalBias.BULLISH

        val sweep = liquidity?.latestSweep?.takeIf { it.confirmedByClose && it.sweepBarAge <= 5 }
        val isStructuralOrSignificantSweep = sweep != null && (
            sweep.poolType == com.example.model.LiquidityPoolType.BUY_SIDE_EQH ||
                sweep.poolType == com.example.model.LiquidityPoolType.SELL_SIDE_EQL ||
                sweep.poolType == com.example.model.LiquidityPoolType.SWING_BSL ||
                sweep.poolType == com.example.model.LiquidityPoolType.SWING_SSL ||
                ((sweep.poolType == com.example.model.LiquidityPoolType.PREV_DAY_HIGH ||
                    sweep.poolType == com.example.model.LiquidityPoolType.PREV_DAY_LOW) &&
                    sweep.wickDepthAtr >= 0.20)
            )
        val bullSweep = isStructuralOrSignificantSweep && sweep.isBullishReclaim
        val bearSweep = isStructuralOrSignificantSweep && !sweep.isBullishReclaim
        val bullTrap = failedBreakout?.hasActiveBullTrap == true
        val bearTrap = failedBreakout?.hasActiveBearTrap == true

        val latestChoch = marketStructure?.latestChoch
        val latestBos = marketStructure?.latestBos
        val bosBull = latestBos != null && latestBos.type == StructureBreakType.BOS_BULLISH && latestBos.ageBars <= 5
        val bosBear = latestBos != null && latestBos.type == StructureBreakType.BOS_BEARISH && latestBos.ageBars <= 5
        val rawChochBull = latestChoch != null && latestChoch.type == StructureBreakType.CHOCH_BULLISH && latestChoch.ageBars <= 6
        val rawChochBear = latestChoch != null && latestChoch.type == StructureBreakType.CHOCH_BEARISH && latestChoch.ageBars <= 6
        val bearChochReclaimed = rawChochBear && (
            (bosBull && latestBos.ageBars < latestChoch.ageBars) ||
                (bullSweep && sweep.sweepBarAge < latestChoch.ageBars && close > ema20 && macdHist > 0.0)
            )
        val bullChochReclaimed = rawChochBull && (
            (bosBear && latestBos.ageBars < latestChoch.ageBars) ||
                (bearSweep && sweep.sweepBarAge < latestChoch.ageBars && close < ema20 && macdHist < 0.0)
            )
        val chochBull = rawChochBull && !bullChochReclaimed
        val chochBear = rawChochBear && !bearChochReclaimed

        // Multi-factor MACD histogram deceleration against dominant trend (ignore tiny convergence dust)
        val significantMacdThreshold = close * 0.00005
        val bullMomentumFading = macdHist > significantMacdThreshold &&
            macdHist < macdHistPrev1 * 0.96 &&
            macdHistPrev1 <= macdHistPrev3
        val bearMomentumFading = macdHist < -significantMacdThreshold &&
            macdHist > macdHistPrev1 * 0.96 &&
            macdHistPrev1 >= macdHistPrev3

        val rsiPrev3 = series.rsi14.getOrNull(max(0, evalIndex - 3)) ?: rsi
        val bullDivPresent = rsiDivergence > 0 || (dominantBias == DirectionalBias.BEARISH && rsi <= 30.0 && rsi > rsiPrev3 && macdHist > macdHistPrev3 && macdHistPrev3 < 0.0)
        val bearDivPresent = rsiDivergence < 0 || (dominantBias == DirectionalBias.BULLISH && rsi >= 72.0 && rsi < rsiPrev3 && macdHist < macdHistPrev3 && macdHistPrev3 > 0.0)

        val detectedCandlePatterns = CandlestickPatternDetector.detect(
            candles = closedCandles,
            atr = atr14,
            volumeSma20 = series.volumeSma20,
            evalIndex = evalIndex,
            zoneReport = null
        )
        val hasBearCandleReversal = detectedCandlePatterns.any {
            !it.kind.isBullish && (it.kind == CandlestickPatternKind.SHOOTING_STAR ||
                it.kind == CandlestickPatternKind.EVENING_STAR ||
                it.kind == CandlestickPatternKind.BEARISH_PIN_BAR ||
                it.kind == CandlestickPatternKind.DARK_CLOUD_COVER ||
                it.kind == CandlestickPatternKind.TWEEZER_TOP ||
                it.kind == CandlestickPatternKind.BEARISH_ENGULFING)
        }
        val hasBullCandleReversal = detectedCandlePatterns.any {
            it.kind.isBullish && (it.kind == CandlestickPatternKind.HAMMER ||
                it.kind == CandlestickPatternKind.MORNING_STAR ||
                it.kind == CandlestickPatternKind.BULLISH_PIN_BAR ||
                it.kind == CandlestickPatternKind.PIERCING_PATTERN ||
                it.kind == CandlestickPatternKind.TWEEZER_BOTTOM ||
                it.kind == CandlestickPatternKind.BULLISH_ENGULFING)
        }

        val macdClimaxFlipBull = macdHist > 0.0 && macdHistPrev3 < 0.0
        val macdClimaxFlipBear = macdHist < 0.0 && macdHistPrev3 > 0.0

        val acceleratingAlignedMomentum = (dominantBias == DirectionalBias.BULLISH &&
            macdHist > 0.0 && macdHist >= macdHistPrev1 * 0.98 && close > ema20 && !chochBear && !bearSweep && !bullTrap && !bearDivPresent && !hasBearCandleReversal) ||
            (dominantBias == DirectionalBias.BEARISH &&
                macdHist < 0.0 && macdHist <= macdHistPrev1 * 0.98 && close < ema20 && !chochBull && !bullSweep && !bearTrap && !bullDivPresent && !hasBullCandleReversal)

        val evidence = mutableListOf<String>()
        var exhaustionScore = 0

        // Multi-factor Exhaustion Score (0..100) — NEVER trend age alone
        when (dominantBias) {
            DirectionalBias.BULLISH -> {
                if (extensionAtr >= 1.9) {
                    exhaustionScore += 18
                    evidence += "Extended upside distance (+${String.format(Locale.US, "%.2f", extensionAtr)}x ATR vs EMA20)"
                } else if (extensionAtr >= 1.35) {
                    exhaustionScore += 8
                }
                if (rsi >= 72.0) {
                    exhaustionScore += 14
                    evidence += "Overbought RSI ${String.format(Locale.US, "%.1f", rsi)}"
                } else if (rsi >= 66.0 && bearDivPresent) {
                    exhaustionScore += 10
                }
                if (bearDivPresent) {
                    exhaustionScore += 18
                    evidence += "Bearish RSI/MACD divergence present"
                }
                if (hasBearCandleReversal) {
                    exhaustionScore += 16
                    evidence += "Bearish reversal candlestick (${detectedCandlePatterns.first { !it.kind.isBullish }.kind.label})"
                }
                if (bullMomentumFading || macdClimaxFlipBear) {
                    exhaustionScore += 12
                    evidence += "Bullish momentum decelerating / rolling over"
                }
                if (adxDelta5 <= -2.5 && adx14 >= 20.0) {
                    exhaustionScore += 10
                    evidence += "ADX rolling over (${String.format(Locale.US, "%+.1f", adxDelta5)} /5b)"
                }
                val ema20Rate3 = ema20Slope3 / 3.0
                val ema20Rate5 = regimeReport.ema20SlopePct / 5.0
                if (ema20Rate5 > 0.015 && ema20Rate3 < ema20Rate5 * 0.55) {
                    exhaustionScore += 8
                    evidence += "EMA20 slope flattening"
                }
                if (emaSeparationPct >= 2.2) {
                    exhaustionScore += 8
                    evidence += "Wide EMA20/50 stretch (${String.format(Locale.US, "%.2f", emaSeparationPct)}%)"
                }
                if ((volRatio >= 2.1 && abs(current.close - current.open) < (current.high - current.low) * 0.45) ||
                    (volRatio < 0.70 && close >= ema20 && macdHist < macdHistPrev1)
                ) {
                    exhaustionScore += 12
                    evidence += "Climax/drying volume exhaustion (${String.format(Locale.US, "%.2f", volRatio)}x SMA20)"
                }
                if (bearSweep || bullTrap) {
                    exhaustionScore += 16
                    evidence += if (bearSweep) "Confirmed BSL bearish liquidity sweep" else "Active failed upside breakout (bull trap)"
                }
                if (chochBear) {
                    exhaustionScore += 20
                    evidence += "Bearish CHoCH (${latestChoch.ageBars}b ago)"
                }
            }
            DirectionalBias.BEARISH -> {
                if (extensionAtr <= -1.9) {
                    exhaustionScore += 18
                    evidence += "Extended downside distance (${String.format(Locale.US, "%.2f", extensionAtr)}x ATR vs EMA20)"
                } else if (extensionAtr <= -1.35) {
                    exhaustionScore += 8
                }
                if (rsi <= 28.0) {
                    exhaustionScore += 14
                    evidence += "Oversold RSI ${String.format(Locale.US, "%.1f", rsi)}"
                } else if (rsi <= 34.0 && bullDivPresent) {
                    exhaustionScore += 10
                }
                if (bullDivPresent) {
                    exhaustionScore += 18
                    evidence += "Bullish RSI/MACD divergence present"
                }
                if (hasBullCandleReversal) {
                    exhaustionScore += 16
                    evidence += "Bullish reversal candlestick (${detectedCandlePatterns.first { it.kind.isBullish }.kind.label})"
                }
                if (bearMomentumFading || macdClimaxFlipBull) {
                    exhaustionScore += 12
                    evidence += "Bearish downside momentum decelerating / lifting"
                }
                if (adxDelta5 <= -2.5 && adx14 >= 20.0) {
                    exhaustionScore += 10
                    evidence += "ADX rolling over (${String.format(Locale.US, "%+.1f", adxDelta5)} /5b)"
                }
                val ema20Rate3 = ema20Slope3 / 3.0
                val ema20Rate5 = regimeReport.ema20SlopePct / 5.0
                if (ema20Rate5 < -0.015 && ema20Rate3 > ema20Rate5 * 0.55) {
                    exhaustionScore += 8
                    evidence += "EMA20 downtrend slope flattening"
                }
                if (emaSeparationPct >= 2.2) {
                    exhaustionScore += 8
                    evidence += "Wide EMA20/50 stretch (${String.format(Locale.US, "%.2f", emaSeparationPct)}%)"
                }
                if ((volRatio >= 2.1 && abs(current.close - current.open) < (current.high - current.low) * 0.45) ||
                    (volRatio < 0.70 && close <= ema20 && macdHist > macdHistPrev1)
                ) {
                    exhaustionScore += 12
                    evidence += "Selling climax/drying volume exhaustion (${String.format(Locale.US, "%.2f", volRatio)}x SMA20)"
                }
                if (bullSweep || bearTrap) {
                    exhaustionScore += 16
                    evidence += if (bullSweep) "Confirmed SSL bullish liquidity sweep" else "Active failed breakdown (bear trap)"
                }
                if (chochBull) {
                    exhaustionScore += 20
                    evidence += "Bullish CHoCH (${latestChoch.ageBars}b ago)"
                }
            }
            DirectionalBias.NEUTRAL -> {
                if (chochBull || bullSweep || bearTrap || hasBullCandleReversal) {
                    exhaustionScore += 24
                    evidence += "Range-low reversal cluster (CHoCH/sweep/trap/candle)"
                }
                if (chochBear || bearSweep || bullTrap || hasBearCandleReversal) {
                    exhaustionScore += 24
                    evidence += "Range-high reversal cluster (CHoCH/sweep/trap/candle)"
                }
            }
        }

        val totalWindowRangeAtr = if (atr14 > 0.0) (winHigh - winLow) / atr14 else 0.0
        val isLateStageTrend = totalWindowRangeAtr >= 3.2 || absExtensionAtr >= 1.6 || (adx14 >= 36.0 && adxDelta5 < 0.0)

        val freshBreakoutReset = !isLateStageTrend &&
            ((dominantBias == DirectionalBias.BULLISH && close > ema20 && macdHist > 0.0 && rsi < 78.0 && (bosBull || pullbackDepthPct in 0.4..3.5)) ||
            (dominantBias == DirectionalBias.BEARISH && close < ema20 && macdHist < 0.0 && rsi > 22.0 && (bosBear || pullbackDepthPct in 0.4..3.5))) &&
            !chochBull && !chochBear && !bullSweep && !bearSweep && !bullTrap && !bearTrap && !bullDivPresent && !bearDivPresent &&
            !hasBullCandleReversal && !hasBearCandleReversal

        // Integrate existing ReversalDetectionEngine scores without letting a strong active breakout be misclassified as exhausted
        val bullRevEngineScore = trendReversal?.bullishReversalScore ?: 0
        val bearRevEngineScore = trendReversal?.bearishReversalScore ?: 0
        val relevantEngineRevScore = when (dominantBias) {
            DirectionalBias.BEARISH -> bullRevEngineScore
            DirectionalBias.BULLISH -> bearRevEngineScore
            DirectionalBias.NEUTRAL -> max(bullRevEngineScore, bearRevEngineScore)
        }
        val blendedScore = if (acceleratingAlignedMomentum || freshBreakoutReset) {
            exhaustionScore
        } else {
            max(exhaustionScore, (relevantEngineRevScore * 0.85).toInt())
        }
        val cappedExhaustion = blendedScore.coerceIn(0, 100)

        // Determine Reversal Direction & Progression State cleanly
        val reversalDirection = when {
            dominantBias == DirectionalBias.BEARISH && (bullRevEngineScore >= 25 || chochBull || bullSweep || bearTrap || hasBullCandleReversal || cappedExhaustion >= 32) ->
                ReversalDirection.BULLISH_REVERSAL
            dominantBias == DirectionalBias.BULLISH && (bearRevEngineScore >= 25 || chochBear || bearSweep || bullTrap || hasBearCandleReversal || cappedExhaustion >= 32) ->
                ReversalDirection.BEARISH_REVERSAL
            bullRevEngineScore > bearRevEngineScore + 10 || chochBull || hasBullCandleReversal -> ReversalDirection.BULLISH_REVERSAL
            bearRevEngineScore > bullRevEngineScore + 10 || chochBear || hasBearCandleReversal -> ReversalDirection.BEARISH_REVERSAL
            else -> trendReversal?.reversalDirection ?: ReversalDirection.NONE
        }

        val reversalIsBull = reversalDirection == ReversalDirection.BULLISH_REVERSAL
        val reversalIsBear = reversalDirection == ReversalDirection.BEARISH_REVERSAL
        val hasCounterChoch = (reversalIsBull && chochBull) || (reversalIsBear && chochBear)
        val hasCounterBos = (reversalIsBull && bosBull) || (reversalIsBear && bosBear)
        val hasCounterSweep = (reversalIsBull && (bullSweep || bearTrap)) || (reversalIsBear && (bearSweep || bullTrap))
        val hasCounterDiv = (reversalIsBull && bullDivPresent) || (reversalIsBear && bearDivPresent)
        val structuralTriggerCount = listOf(
            hasCounterChoch,
            hasCounterBos,
            hasCounterSweep,
            hasCounterDiv,
            (reversalIsBull && hasBullCandleReversal) || (reversalIsBear && hasBearCandleReversal),
            (reversalIsBull && macdHist > 0.0 && close > ema20) || (reversalIsBear && macdHist < 0.0 && close < ema20)
        ).count { it }

        val reversalProgressScore = max(relevantEngineRevScore, cappedExhaustion).coerceIn(0, 100)

        // Failed reversal detection: previous warning/developing reversal abandoned as price resumes dominant trend
        val prevWasReversalWatch = previousReversalState != null &&
            (previousReversalState.lifecycleStateName == ReversalLifecycleState.EARLY_WARNING.name ||
                previousReversalState.lifecycleStateName == ReversalLifecycleState.REVERSAL_DEVELOPING.name ||
                previousReversalState.lifecycleStateName == ReversalLifecycleState.REVERSAL_CONFIRMED.name)
        val dominantResumedBull = dominantBias == DirectionalBias.BULLISH &&
            close > ema20 && ema20 > ema50 && macdHist > 0.0 && !chochBear && !bearSweep && !bullTrap
        val dominantResumedBear = dominantBias == DirectionalBias.BEARISH &&
            close < ema20 && ema20 < ema50 && macdHist < 0.0 && !chochBull && !bullSweep && !bearTrap
        val failedReversal = prevWasReversalWatch &&
            trendReversal?.confirmedReversal != true &&
            (dominantResumedBull || dominantResumedBear) &&
            structuralTriggerCount <= 1

        val newTrendEstablished = ((dominantBias == DirectionalBias.BEARISH &&
            intState == MarketStructureState.UPTREND_HH_HL &&
            bosBull &&
            close > ema20 &&
            macdHist > 0.0) ||
            (dominantBias == DirectionalBias.BULLISH &&
                intState == MarketStructureState.DOWNTREND_LH_LL &&
                bosBear &&
                close < ema20 &&
                macdHist < 0.0))

        val confirmedStructuralRev = !failedReversal && !acceleratingAlignedMomentum && !freshBreakoutReset && (
            (hasCounterChoch && (hasCounterSweep || hasCounterDiv || hasCounterBos || trendReversal?.confirmedReversal == true) && reversalProgressScore >= 52) ||
                (hasCounterBos && hasCounterSweep && structuralTriggerCount >= 3) ||
                (trendReversal?.confirmedReversal == true && (hasCounterChoch || hasCounterBos))
            )

        val developingReversal = !failedReversal && !acceleratingAlignedMomentum && !freshBreakoutReset && !confirmedStructuralRev && (
            hasCounterChoch ||
                (hasCounterSweep && (hasCounterDiv || structuralTriggerCount >= 2)) ||
                (cappedExhaustion >= 50 && structuralTriggerCount >= 2)
            )

        val reversalState = when {
            failedReversal -> ReversalProgressionState.FAILED_REVERSAL
            newTrendEstablished -> ReversalProgressionState.NEW_TREND_ESTABLISHED
            confirmedStructuralRev -> ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL
            developingReversal -> ReversalProgressionState.DEVELOPING_REVERSAL
            cappedExhaustion >= 32 && !freshBreakoutReset -> ReversalProgressionState.EARLY_EXHAUSTION_WARNING
            else -> ReversalProgressionState.NONE
        }

        val isEarlyTrend = (adx14 < 22.0 && absExtensionAtr < 1.2) || regimeReport.regime == MarketRegime8.TREND_TRANSITION

        val isEarlyFormation = dominantBias != DirectionalBias.NEUTRAL &&
            emaSeparationPct < 1.35 &&
            ((adx14 in 11.0..23.5 && adxDelta5 >= -0.5) || (chochBull || chochBear || bullSweep || bearSweep || bosBull || bosBear) && absExtensionAtr < 1.1) &&
            absExtensionAtr < 1.1 &&
            cappedExhaustion < 24

        val isEarlyExpansion = dominantBias != DirectionalBias.NEUTRAL &&
            (adx14 in 20.0..29.0 && adxDelta5 >= 0.0) &&
            absExtensionAtr in 0.4..1.6 &&
            emaSeparationPct in 0.4..1.5 &&
            cappedExhaustion < 28

        val hasStructuralOrTrapClue = hasCounterChoch || hasCounterSweep || hasCounterDiv ||
            (dominantBias == DirectionalBias.BULLISH && bullTrap) ||
            (dominantBias == DirectionalBias.BEARISH && bearTrap)
        val hasRealExhaustionClue = hasStructuralOrTrapClue ||
            (dominantBias == DirectionalBias.BULLISH && (bullMomentumFading || macdClimaxFlipBear)) ||
            (dominantBias == DirectionalBias.BEARISH && (bearMomentumFading || macdClimaxFlipBull))

        val stage = when {
            reversalState == ReversalProgressionState.NEW_TREND_ESTABLISHED ||
                reversalState == ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL ->
                TrendLifecycleStage.REVERSAL_NEW_TREND
            !acceleratingAlignedMomentum && !freshBreakoutReset && (
                (hasStructuralOrTrapClue && cappedExhaustion >= 48) ||
                    (hasRealExhaustionClue && cappedExhaustion >= 62)
                ) ->
                TrendLifecycleStage.TREND_EXHAUSTION
            reversalState == ReversalProgressionState.DEVELOPING_REVERSAL ||
                cappedExhaustion >= 32 ||
                (regimeReport.trendPersistencePct >= 78.0 && adx14 >= 26.0 && emaSeparationPct >= 1.2) ->
                TrendLifecycleStage.MATURE_TREND
            isEarlyFormation -> TrendLifecycleStage.EARLY_FORMATION
            isEarlyExpansion -> TrendLifecycleStage.EARLY_EXPANSION
            isEarlyTrend || regimeReport.regime == MarketRegime8.TREND_TRANSITION ->
                TrendLifecycleStage.EARLY_TREND
            adx14 >= 28.0 && absExtensionAtr >= 1.2 -> TrendLifecycleStage.TREND_EXPANSION
            else -> TrendLifecycleStage.ACTIVE_TREND
        }

        val isOverextended = absExtensionAtr >= 2.25 ||
            (dominantBias == DirectionalBias.BULLISH && rsi >= 75.0 && absExtensionAtr >= 1.65) ||
            (dominantBias == DirectionalBias.BEARISH && rsi <= 25.0 && absExtensionAtr >= 1.65)

        val freshBreakoutOrPullbackReset = freshBreakoutReset

        val blocksNewContinuation = (stage == TrendLifecycleStage.TREND_EXHAUSTION ||
            stage == TrendLifecycleStage.EXHAUSTED_TREND ||
            stage == TrendLifecycleStage.REVERSAL_CONFIRMED ||
            stage == TrendLifecycleStage.REVERSAL_NEW_TREND) &&
            !freshBreakoutOrPullbackReset &&
            !acceleratingAlignedMomentum

        if (evidence.isEmpty()) {
            evidence += "${dominantBias.label} trend (${stage.label}) • ADX ${String.format(Locale.US, "%.1f", adx14)} (${String.format(Locale.US, "%+.1f", adxDelta5)}) • Ext ${String.format(Locale.US, "%.2f", extensionAtr)}x ATR"
        }

        val summary = buildString {
            append("${stage.label} (${dominantBias.label})")
            if (reversalState != ReversalProgressionState.NONE) {
                append(" • ${reversalState.label} [${reversalDirection.label}]")
            }
            append(" • Exhaustion $cappedExhaustion/100")
            append(" • Ext ${String.format(Locale.US, "%.2f", extensionAtr)}x ATR")
        }

        return TrendLifecycleReport(
            stage = stage,
            dominantTrendBias = dominantBias,
            reversalState = reversalState,
            reversalDirection = reversalDirection,
            exhaustionScore = cappedExhaustion,
            reversalProgressScore = reversalProgressScore,
            extensionAtr = extensionAtr,
            pullbackDepthPct = pullbackDepthPct,
            emaSlopePct = regimeReport.ema20SlopePct,
            emaSeparationPct = emaSeparationPct,
            adx14 = adx14,
            adxDelta5 = adxDelta5,
            trendPersistencePct = regimeReport.trendPersistencePct,
            hasRsiOrMacdDivergence = bullDivPresent || bearDivPresent,
            hasLiquiditySweep = bullSweep || bearSweep,
            hasFailedBreakout = bullTrap || bearTrap,
            hasChochShift = chochBull || chochBear,
            hasBosShift = bosBull || bosBear,
            isOverextended = isOverextended,
            blocksNewContinuation = blocksNewContinuation,
            evidence = evidence,
            summary = summary
        )
    }
}
