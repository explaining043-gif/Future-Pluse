package com.example.triton

import com.example.analysis.TechnicalAnalyzer
import com.example.model.AnalysisFactor
import com.example.model.BotConfig
import com.example.model.CalibrationBucket
import com.example.model.Candle
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import java.util.Locale
import kotlin.math.abs

/**
 * Full classic TRITON signal-generation pipeline mirroring the in-repo pre-Adaptive / pre-ORION
 * `TechnicalAnalyzer` weighted scoring methodology, thresholds, and decision sequence:
 *
 *  1. EMA 9/21/50 stack & cross (+-22 / +-18 / +-6) + EMA 200 macro bias (+-10)
 *  2. MACD 12/26/9 histogram flip (+-24) / expansion (+-14) / moderation (+-6)
 *  3. RSI(14) oversold/overbought/regime (+18/-16/+-10) + non-overlapping swing divergence (+-12)
 *  4. Bollinger Bands (20, 2σ) volatility squeeze (+-10) & outer band rejection (+12/-10)
 *  5. Volume surge >= 1.5x (+-10) + perpetual funding rate crowding/squeeze (+-6)
 *  6. Direction threshold: >=18 LONG, >=50 STRONG_LONG, <=-18 SHORT, <=-50 STRONG_SHORT
 *  7. Confidence formula strictly separated from raw technical score
 *  8. ATR / S&R SL + 1.5R/2.5R/3.5R TP checked by existing Risk Firewall
 */
object TritonSignalAnalyzer {

    fun analyze(
        exchange: TritonExchange,
        symbol: String,
        timeframe: Timeframe,
        ticker: TickerSnapshot,
        candles: List<Candle>,
        botConfig: BotConfig,
        tritonConfig: TritonConfiguration = TritonConfiguration.DEFAULT,
        nowMillis: Long = System.currentTimeMillis(),
        allowStaleHistorical: Boolean = false,
        calibrationBuckets: List<CalibrationBucket> = emptyList()
    ): TritonDecision {
        val (closedCandles, gate) = TritonEntryConfirmation.validateInput(
            symbol = symbol,
            ticker = ticker,
            rawCandles = candles,
            nowMillis = nowMillis,
            allowStaleHistorical = allowStaleHistorical,
            config = tritonConfig
        )
        val droppedUnclosed = closedCandles.size < candles.size
        val candleCloseMs = closedCandles.lastOrNull()?.closeTime ?: nowMillis
        val signalId = "TRITON_${exchange.name}_${symbol}_${timeframe.code}_$candleCloseMs"

        if (!gate.allowed) {
            return TritonDecision(
                signalId = signalId,
                engineVersion = tritonConfig.engineVersion,
                configVersion = tritonConfig.configVersion,
                exchange = exchange,
                symbol = symbol,
                timeframe = timeframe,
                direction = TritonDirection.NEUTRAL,
                status = gate.rejectionStatus ?: TritonSignalStatus.REJECTED_DATA_INVALID,
                rawTechnicalScore = 0,
                confidenceScore = 0,
                marketRegime = "Data Unavailable",
                tradeLevels = null,
                factors = listOf(
                    AnalysisFactor(
                        title = "TRITON Data Gate Rejected",
                        detail = gate.reason ?: "Invalid market data.",
                        impactScore = 0,
                        isBullish = null
                    )
                ),
                supports = emptyList(),
                resistances = emptyList(),
                explanation = gate.reason ?: "Signal rejected by TRITON data validation gate.",
                rejectionReason = gate.reason,
                candleCloseTimeMs = candleCloseMs,
                createdAtMs = nowMillis,
                droppedUnclosedCandle = droppedUnclosed,
                sourceArchiveStatus = tritonConfig.sourceArchiveStatus
            )
        }

        val ind = TritonTechnicalAnalyzer.computeSnapshot(closedCandles, tritonConfig)
        val structure = TritonMarketStructureAnalyzer.analyze(closedCandles, ind, tritonConfig)
        val factors = mutableListOf<AnalysisFactor>()
        var score = 0
        var bullCount = 0
        var bearCount = 0

        // 1. EMA Trend Stack & Crossovers
        val emaCrossUp = ind.prevEma9 <= ind.prevEma21 && ind.latestEma9 > ind.latestEma21
        val emaCrossDown = ind.prevEma9 >= ind.prevEma21 && ind.latestEma9 < ind.latestEma21
        when {
            emaCrossUp -> {
                score += 22; bullCount++
                factors += AnalysisFactor("EMA 9/21 Golden Cross", "Fast EMA 9 crossed above EMA 21 on latest closed candle.", 22, true)
            }
            emaCrossDown -> {
                score -= 22; bearCount++
                factors += AnalysisFactor("EMA 9/21 Death Cross", "Fast EMA 9 crossed below EMA 21 on latest closed candle.", -22, false)
            }
            ind.latestEma9 > ind.latestEma21 && ind.latestEma21 > ind.latestEma50 -> {
                score += 18; bullCount++
                factors += AnalysisFactor("Bullish EMA Ribbon Stack", "EMA 9 > EMA 21 > EMA 50 confirms uptrend alignment.", 18, true)
            }
            ind.latestEma9 < ind.latestEma21 && ind.latestEma21 < ind.latestEma50 -> {
                score -= 18; bearCount++
                factors += AnalysisFactor("Bearish EMA Ribbon Stack", "EMA 9 < EMA 21 < EMA 50 confirms downtrend alignment.", -18, false)
            }
            else -> {
                val bias = if (ind.signalPrice > ind.latestEma21) 6 else -6
                score += bias
                if (bias > 0) bullCount++ else bearCount++
                factors += AnalysisFactor("Mixed EMA Structure", "Closed price sits ${if (bias > 0) "above" else "below"} EMA 21.", bias, bias > 0)
            }
        }

        if (ind.latestEma200 != null) {
            val macroBias = if (ind.signalPrice > ind.latestEma200) 10 else -10
            score += macroBias
            if (macroBias > 0) bullCount++ else bearCount++
            factors += AnalysisFactor(
                if (macroBias > 0) "Above EMA 200 Macro Trend" else "Below EMA 200 Macro Trend",
                "Closed price holds ${if (macroBias > 0) "above" else "below"} the 200-period baseline.",
                macroBias,
                macroBias > 0
            )
        }

        // 2. MACD Momentum & Histogram Flip
        val histFlipBull = ind.prevMacdHist <= 0.0 && ind.latestMacdHist > 0.0
        val histFlipBear = ind.prevMacdHist >= 0.0 && ind.latestMacdHist < 0.0
        when {
            histFlipBull -> {
                score += 24; bullCount++
                factors += AnalysisFactor("MACD Bullish Flip", "MACD histogram flipped positive above signal line.", 24, true)
            }
            histFlipBear -> {
                score -= 24; bearCount++
                factors += AnalysisFactor("MACD Bearish Flip", "MACD histogram flipped negative below signal line.", -24, false)
            }
            ind.latestMacd > ind.latestMacdSignal && ind.latestMacdHist > ind.prevMacdHist -> {
                score += 14; bullCount++
                factors += AnalysisFactor("Expanding Bullish MACD", "MACD remains above signal with rising positive histogram.", 14, true)
            }
            ind.latestMacd < ind.latestMacdSignal && ind.latestMacdHist < ind.prevMacdHist -> {
                score -= 14; bearCount++
                factors += AnalysisFactor("Expanding Bearish MACD", "MACD remains below signal with accelerating downside histogram.", -14, false)
            }
            else -> {
                val mod = if (ind.latestMacd > ind.latestMacdSignal) 6 else -6
                score += mod
                if (mod > 0) bullCount++ else bearCount++
                factors += AnalysisFactor("Moderating MACD Impulse", "MACD momentum decelerating near equilibrium.", mod, mod > 0)
            }
        }

        // 3. RSI(14) Zone & Divergence
        val rsiFmt = String.format(Locale.US, "%.1f", ind.latestRsi)
        when {
            ind.latestRsi < 28.0 -> {
                val pts = if (ind.latestRsi > ind.prevRsi) 18 else 12
                score += pts; bullCount++
                factors += AnalysisFactor("RSI Oversold Zone ($rsiFmt)", "RSI compressed below 28; bounce exhaustion risk.", pts, true)
            }
            ind.latestRsi > 75.0 -> {
                val pts = if (ind.latestRsi < ind.prevRsi) -16 else -10
                score += pts; bearCount++
                factors += AnalysisFactor("RSI Overbought Zone ($rsiFmt)", "RSI stretched above 75; pullback risk rising.", pts, false)
            }
            ind.latestRsi in 52.0..75.0 -> {
                score += 10; bullCount++
                factors += AnalysisFactor("Healthy Bullish RSI ($rsiFmt)", "RSI holds constructive momentum above 50.", 10, true)
            }
            ind.latestRsi in 28.0..48.0 -> {
                score -= 10; bearCount++
                factors += AnalysisFactor("Bearish RSI Regime ($rsiFmt)", "RSI tracks below 50 midline.", -10, false)
            }
            else -> {
                factors += AnalysisFactor("Neutral RSI ($rsiFmt)", "RSI hovering near 50 equilibrium.", 0, null)
            }
        }

        when (ind.rsiDivergence) {
            TritonRsiDivergence.BULLISH -> {
                score += 12; bullCount++
                factors += AnalysisFactor("Bullish RSI Divergence", "Lower swing low in price with higher RSI low.", 12, true)
            }
            TritonRsiDivergence.BEARISH -> {
                score -= 12; bearCount++
                factors += AnalysisFactor("Bearish RSI Divergence", "Higher swing high in price with lower RSI high.", -12, false)
            }
            TritonRsiDivergence.NONE -> Unit
        }

        // 4. Bollinger Bands & Squeeze Breakout
        val bbRange = (ind.bbUpper - ind.bbLower).coerceAtLeast(1e-9)
        val bbPercentB = (ind.signalPrice - ind.bbLower) / bbRange
        val bbFmt = String.format(Locale.US, "%.1f", ind.bbWidthPct)
        when {
            ind.bbWidthPct < tritonConfig.bbSqueezeWidthPctThreshold && ind.signalPrice > ind.bbMiddle -> {
                score += 10; bullCount++
                factors += AnalysisFactor("Bollinger Squeeze (Upward)", "Band width tightened to $bbFmt% above midline.", 10, true)
            }
            ind.bbWidthPct < tritonConfig.bbSqueezeWidthPctThreshold && ind.signalPrice < ind.bbMiddle -> {
                score -= 10; bearCount++
                factors += AnalysisFactor("Bollinger Squeeze (Downward)", "Band width tightened to $bbFmt% below midline.", -10, false)
            }
            bbPercentB <= 0.08 -> {
                score += 12; bullCount++
                factors += AnalysisFactor("Lower Bollinger Rejection", "Closed price testing lower 2σ support band.", 12, true)
            }
            bbPercentB >= 0.92 -> {
                score -= 10; bearCount++
                factors += AnalysisFactor("Upper Bollinger Extension", "Closed price reached upper 2σ resistance band.", -10, false)
            }
        }

        // 5. Volume Surge & Funding Rate Sentiment
        if (ind.volumeRatio >= tritonConfig.volumeSurgeRatioThreshold) {
            val candleBull = closedCandles.last().isBullish
            val pts = if (candleBull) 10 else -10
            score += pts
            if (candleBull) bullCount++ else bearCount++
            factors += AnalysisFactor(
                "Volume Surge (${String.format(Locale.US, "%.1f", ind.volumeRatio)}x Avg)",
                "${if (candleBull) "Buy-side" else "Sell-side"} volume expanded above 20-period average.",
                pts,
                candleBull
            )
        }

        val funding = ticker.fundingRate
        if (funding != null) {
            when {
                funding >= tritonConfig.crowdedLongFundingThreshold -> {
                    score -= 6; bearCount++
                    factors += AnalysisFactor(
                        "Crowded Long Funding (+${String.format(Locale.US, "%.4f", funding * 100)}%)",
                        "Elevated positive funding warns of long-squeeze risk.",
                        -6,
                        false
                    )
                }
                funding <= tritonConfig.negativeFundingThreshold -> {
                    score += 6; bullCount++
                    factors += AnalysisFactor(
                        "Negative Funding Squeeze (${String.format(Locale.US, "%.4f", funding * 100)}%)",
                        "Negative funding signals crowded shorts.",
                        6,
                        true
                    )
                }
            }
        }

        val clampedScore = score.coerceIn(-100, 100)
        val direction = TritonEntryConfirmation.classifyDirection(clampedScore, tritonConfig)
        val confidence = TritonSignalConfidence.compute(
            direction = direction,
            technicalScore = clampedScore,
            bullishEvidenceCount = bullCount,
            bearishEvidenceCount = bearCount,
            volumeRatio = ind.volumeRatio,
            divergence = ind.rsiDivergence
        )
        val (calibratedProb, sampleCount, calibrationStatus) = TechnicalAnalyzer.calibrateWinProbability(
            score = abs(clampedScore),
            calibrationBuckets = calibrationBuckets
        )

        val riskEval = TritonRiskAdapter.evaluate(
            direction = direction,
            exchange = exchange,
            entryPrice = ind.signalPrice,
            atr = ind.latestAtr,
            supports = structure.supports,
            resistances = structure.resistances,
            fundingRate = funding,
            botConfig = botConfig,
            tritonConfig = tritonConfig
        )

        val meetsConfidenceGate = confidence > tritonConfig.minConfirmedConfidenceExclusive
        val status = when {
            direction == TritonDirection.NEUTRAL -> TritonSignalStatus.WAIT
            !meetsConfidenceGate -> TritonSignalStatus.WAIT
            riskEval.approved -> TritonSignalStatus.CONFIRMED
            else -> TritonSignalStatus.REJECTED_RISK_FIREWALL
        }

        val sortedFactors = factors.sortedByDescending { abs(it.impactScore) }
        val topReasons = sortedFactors.take(3).joinToString(" | ") { it.title }
        val effectiveRejectionReason = when {
            direction != TritonDirection.NEUTRAL && !meetsConfidenceGate ->
                "Confidence $confidence% must be > ${tritonConfig.minConfirmedConfidenceExclusive}% to confirm."
            else -> riskEval.rejectionReason
        }
        val explanation = when {
            status == TritonSignalStatus.CONFIRMED ->
                "TRITON ${direction.name} (${timeframe.code}, score=$clampedScore, conf=$confidence%) • $topReasons"
            direction != TritonDirection.NEUTRAL && !meetsConfidenceGate ->
                "TRITON WAIT (conf=$confidence% <= ${tritonConfig.minConfirmedConfidenceExclusive}%, score=$clampedScore) • $topReasons"
            status == TritonSignalStatus.REJECTED_RISK_FIREWALL ->
                "TRITON raw ${direction.name} (score=$clampedScore) blocked by Risk Firewall: ${riskEval.rejectionReason}"
            else ->
                "TRITON WAIT (score=$clampedScore inside ±${tritonConfig.directionalScoreThreshold}) • $topReasons"
        }

        return TritonDecision(
            signalId = signalId,
            engineVersion = tritonConfig.engineVersion,
            configVersion = tritonConfig.configVersion,
            exchange = exchange,
            symbol = symbol,
            timeframe = timeframe,
            direction = if (status == TritonSignalStatus.CONFIRMED) direction else TritonDirection.NEUTRAL,
            status = status,
            rawTechnicalScore = clampedScore,
            confidenceScore = confidence,
            marketRegime = structure.marketRegime,
            tradeLevels = if (status == TritonSignalStatus.CONFIRMED) riskEval.levels else null,
            factors = sortedFactors,
            supports = structure.supports,
            resistances = structure.resistances,
            explanation = explanation,
            rejectionReason = effectiveRejectionReason,
            candleCloseTimeMs = candleCloseMs,
            createdAtMs = nowMillis,
            droppedUnclosedCandle = droppedUnclosed,
            sourceArchiveStatus = tritonConfig.sourceArchiveStatus,
            calibratedWinProbabilityPct = calibratedProb,
            calibrationSampleCount = sampleCount,
            calibrationStatus = calibrationStatus
        )
    }
}
