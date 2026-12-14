package com.example.analysis

import com.example.analysis.elliott.ElliottWaveStructureEngine
import com.example.model.AnalysisFactor
import com.example.model.BotConfig
import com.example.model.CalibrationBucket
import com.example.model.Candle
import com.example.model.ChartAnalysis
import com.example.model.IndicatorSeries
import com.example.model.MarketFeedSource
import com.example.model.SignalDirection
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TradePlan
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class RsiDivergenceType {
    BULLISH,
    BEARISH,
    NONE
}

object TechnicalAnalyzer {

    private const val MIN_CALIBRATION_SAMPLE_COUNT = 10
    private const val DIVERGENCE_PIVOT_RADIUS = 3
    private const val DIVERGENCE_MIN_CANDLES = 45
    private const val DIVERGENCE_MIN_RSI_DELTA = 4.0

    fun analyze(
        symbol: String,
        timeframe: Timeframe,
        ticker: TickerSnapshot,
        candles: List<Candle>,
        config: BotConfig,
        nowMillis: Long = System.currentTimeMillis(),
        allowStaleHistorical: Boolean = false,
        calibrationBuckets: List<CalibrationBucket> = emptyList()
    ): ChartAnalysis {
        val sorted = candles.sortedBy { it.openTime }
        val closedCandles = if (allowStaleHistorical) sorted else sorted.filter { it.closeTime <= nowMillis }
        val droppedUnclosedCandle = closedCandles.size < sorted.size

        require(closedCandles.size >= 30) {
            "At least 30 closed candles required for technical analysis (found ${closedCandles.size})."
        }

        val indicatorBundle = SharedIndicatorEngine.getOrCompute(
            symbol = symbol,
            timeframe = timeframe,
            closedCandles = closedCandles,
            includeAdx = false
        )
        val series = indicatorBundle.series
        val ema9 = series.ema9
        val ema21 = series.ema21
        val ema50 = series.ema50
        val ema200 = series.ema200
        val rsi14 = series.rsi14
        val macdLine = series.macdLine
        val macdSignal = series.macdSignal
        val macdHist = series.macdHist
        val bbUpper = series.bbUpper
        val bbMiddle = series.bbMiddle
        val bbLower = series.bbLower
        val atr14 = series.atr14

        val lastIdx = closedCandles.lastIndex
        val prevIdx = lastIdx - 1
        // Evaluate indicators and signal levels strictly against the latest closed bar (never live tick price).
        val signalPrice = closedCandles[lastIdx].close

        val latestEma9 = ema9[lastIdx] ?: signalPrice
        val latestEma21 = ema21[lastIdx] ?: signalPrice
        val latestEma50 = ema50[lastIdx] ?: signalPrice
        val latestEma200 = ema200[lastIdx]
        val prevEma9 = ema9[prevIdx] ?: latestEma9
        val prevEma21 = ema21[prevIdx] ?: latestEma21

        val latestRsi = rsi14[lastIdx] ?: 50.0
        val prevRsi = rsi14[prevIdx] ?: latestRsi
        val latestMacd = macdLine[lastIdx] ?: 0.0
        val latestMacdSig = macdSignal[lastIdx] ?: 0.0
        val latestMacdHist = macdHist[lastIdx] ?: 0.0
        val prevMacdHist = macdHist[prevIdx] ?: latestMacdHist

        val upperBb = bbUpper[lastIdx] ?: signalPrice
        val midBb = bbMiddle[lastIdx] ?: signalPrice
        val lowerBb = bbLower[lastIdx] ?: signalPrice
        val bbWidthPct = indicatorBundle.bbWidthPct

        val latestAtr = indicatorBundle.latestAtr
        val volumeRatio = indicatorBundle.volumeRatio

        val factors = mutableListOf<AnalysisFactor>()
        var score = 0
        var bullishEvidenceCount = 0
        var bearishEvidenceCount = 0

        // 1. EMA Trend Stack & Crossovers (max +/- 32 pts)
        val emaCrossUp = prevEma9 <= prevEma21 && latestEma9 > latestEma21
        val emaCrossDown = prevEma9 >= prevEma21 && latestEma9 < latestEma21
        if (emaCrossUp) {
            score += 22
            bullishEvidenceCount++
            factors += AnalysisFactor(
                title = "EMA 9/21 Golden Cross",
                detail = "Fast EMA 9 crossed above EMA 21 on latest closed candle, triggering short-term bullish momentum.",
                impactScore = 22,
                isBullish = true
            )
        } else if (emaCrossDown) {
            score -= 22
            bearishEvidenceCount++
            factors += AnalysisFactor(
                title = "EMA 9/21 Death Cross",
                detail = "Fast EMA 9 crossed below EMA 21 on latest closed candle, signaling bearish shift.",
                impactScore = -22,
                isBullish = false
            )
        } else if (latestEma9 > latestEma21 && latestEma21 > latestEma50) {
            score += 18
            bullishEvidenceCount++
            factors += AnalysisFactor(
                title = "Bullish EMA Ribbon Stack",
                detail = "EMA 9 > EMA 21 > EMA 50 confirms structured uptrend alignment.",
                impactScore = 18,
                isBullish = true
            )
        } else if (latestEma9 < latestEma21 && latestEma21 < latestEma50) {
            score -= 18
            bearishEvidenceCount++
            factors += AnalysisFactor(
                title = "Bearish EMA Ribbon Stack",
                detail = "EMA 9 < EMA 21 < EMA 50 confirms sustained downtrend pressure.",
                impactScore = -18,
                isBullish = false
            )
        } else {
            val bias = if (signalPrice > latestEma21) 6 else -6
            score += bias
            if (bias > 0) bullishEvidenceCount++ else bearishEvidenceCount++
            factors += AnalysisFactor(
                title = "Mixed EMA Structure",
                detail = "Closed price is ${if (bias > 0) "above" else "below"} EMA 21 while medium-term averages converge.",
                impactScore = bias,
                isBullish = bias > 0
            )
        }

        if (latestEma200 != null) {
            val macroBias = if (signalPrice > latestEma200) 10 else -10
            score += macroBias
            if (macroBias > 0) bullishEvidenceCount++ else bearishEvidenceCount++
            factors += AnalysisFactor(
                title = if (macroBias > 0) "Above EMA 200 Macro Trend" else "Below EMA 200 Macro Trend",
                detail = "Closed price holds ${if (macroBias > 0) "above" else "below"} the 200-period trend baseline.",
                impactScore = macroBias,
                isBullish = macroBias > 0
            )
        }

        // 2. MACD Momentum & Histogram Flip (max +/- 24 pts)
        val histFlipBull = prevMacdHist <= 0.0 && latestMacdHist > 0.0
        val histFlipBear = prevMacdHist >= 0.0 && latestMacdHist < 0.0
        when {
            histFlipBull -> {
                score += 24
                bullishEvidenceCount++
                factors += AnalysisFactor(
                    title = "MACD Bullish Flip",
                    detail = "MACD histogram flipped positive as MACD line crossed above signal.",
                    impactScore = 24,
                    isBullish = true
                )
            }
            histFlipBear -> {
                score -= 24
                bearishEvidenceCount++
                factors += AnalysisFactor(
                    title = "MACD Bearish Flip",
                    detail = "MACD histogram flipped negative as MACD line crossed below signal.",
                    impactScore = -24,
                    isBullish = false
                )
            }
            latestMacd > latestMacdSig && latestMacdHist > prevMacdHist -> {
                score += 14
                bullishEvidenceCount++
                factors += AnalysisFactor(
                    title = "Expanding Bullish MACD",
                    detail = "MACD remains above signal with expanding positive histogram momentum.",
                    impactScore = 14,
                    isBullish = true
                )
            }
            latestMacd < latestMacdSig && latestMacdHist < prevMacdHist -> {
                score -= 14
                bearishEvidenceCount++
                factors += AnalysisFactor(
                    title = "Expanding Bearish MACD",
                    detail = "MACD remains below signal with accelerating downside histogram.",
                    impactScore = -14,
                    isBullish = false
                )
            }
            else -> {
                val mod = if (latestMacd > latestMacdSig) 6 else -6
                score += mod
                if (mod > 0) bullishEvidenceCount++ else bearishEvidenceCount++
                factors += AnalysisFactor(
                    title = "Moderating MACD Impulse",
                    detail = "MACD momentum is decelerating near equilibrium.",
                    impactScore = mod,
                    isBullish = mod > 0
                )
            }
        }

        // 3. RSI(14) Zone & Non-Overlapping Swing Divergence (max +/- 24 pts)
        val divergenceType = indicatorBundle.rsiDivergence
        val rsiDivergence = when (divergenceType) {
            RsiDivergenceType.BULLISH -> 12
            RsiDivergenceType.BEARISH -> -12
            RsiDivergenceType.NONE -> 0
        }
        when {
            latestRsi < 28.0 -> {
                val pts = if (latestRsi > prevRsi) 18 else 12
                score += pts
                bullishEvidenceCount++
                factors += AnalysisFactor(
                    title = "RSI Oversold Zone (${formatOneDec(latestRsi)})",
                    detail = "RSI is compressed below 28, signaling exhaustion and mean-reversion bounce risk.",
                    impactScore = pts,
                    isBullish = true
                )
            }
            latestRsi > 75.0 -> {
                val pts = if (latestRsi < prevRsi) -16 else -10
                score += pts
                bearishEvidenceCount++
                factors += AnalysisFactor(
                    title = "RSI Overbought Zone (${formatOneDec(latestRsi)})",
                    detail = "RSI is stretched above 75, raising pullback or profit-taking risk.",
                    impactScore = pts,
                    isBullish = false
                )
            }
            latestRsi in 52.0..75.0 -> {
                score += 10
                bullishEvidenceCount++
                factors += AnalysisFactor(
                    title = "Healthy Bullish RSI (${formatOneDec(latestRsi)})",
                    detail = "RSI holds constructive bullish momentum above the 50 midline.",
                    impactScore = 10,
                    isBullish = true
                )
            }
            latestRsi in 28.0..48.0 -> {
                score -= 10
                bearishEvidenceCount++
                factors += AnalysisFactor(
                    title = "Bearish RSI Regime (${formatOneDec(latestRsi)})",
                    detail = "RSI tracks below the 50 midline, reflecting seller control.",
                    impactScore = -10,
                    isBullish = false
                )
            }
            else -> {
                factors += AnalysisFactor(
                    title = "Neutral RSI (${formatOneDec(latestRsi)})",
                    detail = "RSI is hovering around the 50 equilibrium level.",
                    impactScore = 0,
                    isBullish = null
                )
            }
        }

        if (rsiDivergence != 0) {
            score += rsiDivergence
            if (rsiDivergence > 0) bullishEvidenceCount++ else bearishEvidenceCount++
            factors += AnalysisFactor(
                title = if (rsiDivergence > 0) "Bullish RSI Divergence" else "Bearish RSI Divergence",
                detail = if (rsiDivergence > 0) {
                    "Price printed a confirmed lower swing low while RSI formed a higher low, warning of upside reversal."
                } else {
                    "Price printed a confirmed higher swing high while RSI formed a lower high, warning of momentum loss."
                },
                impactScore = rsiDivergence,
                isBullish = rsiDivergence > 0
            )
        }

        // 4. Bollinger Bands & Squeeze Breakout (max +/- 14 pts)
        val bbRange = (upperBb - lowerBb).coerceAtLeast(1e-9)
        val bbPercentB = (signalPrice - lowerBb) / bbRange
        when {
            bbWidthPct < 2.2 && signalPrice > midBb -> {
                score += 10
                bullishEvidenceCount++
                factors += AnalysisFactor(
                    title = "Bollinger Volatility Squeeze (Upward)",
                    detail = "Band width tightened to ${formatOneDec(bbWidthPct)}% with closed price pressing upper half.",
                    impactScore = 10,
                    isBullish = true
                )
            }
            bbWidthPct < 2.2 && signalPrice < midBb -> {
                score -= 10
                bearishEvidenceCount++
                factors += AnalysisFactor(
                    title = "Bollinger Volatility Squeeze (Downward)",
                    detail = "Band width tightened to ${formatOneDec(bbWidthPct)}% with closed price pressing lower half.",
                    impactScore = -10,
                    isBullish = false
                )
            }
            bbPercentB <= 0.08 -> {
                score += 12
                bullishEvidenceCount++
                factors += AnalysisFactor(
                    title = "Lower Bollinger Band Rejection",
                    detail = "Closed price is testing the 2σ lower band, historically a high-probability support bounce.",
                    impactScore = 12,
                    isBullish = true
                )
            }
            bbPercentB >= 0.92 -> {
                score -= 10
                bearishEvidenceCount++
                factors += AnalysisFactor(
                    title = "Upper Bollinger Band Extension",
                    detail = "Closed price reached the 2σ upper band; watch for consolidation toward the 20-SMA.",
                    impactScore = -10,
                    isBullish = false
                )
            }
        }

        // 5. Volume Surge & Funding Rate Sentiment (max +/- 12 pts)
        if (volumeRatio >= 1.5) {
            val candleBull = closedCandles[lastIdx].isBullish
            val pts = if (candleBull) 10 else -10
            score += pts
            if (candleBull) bullishEvidenceCount++ else bearishEvidenceCount++
            factors += AnalysisFactor(
                title = "Volume Surge (${formatOneDec(volumeRatio)}x Avg)",
                detail = "${if (candleBull) "Buy-side" else "Sell-side"} volume expanded sharply above 20-period average.",
                impactScore = pts,
                isBullish = candleBull
            )
        }

        val isSpotFallback = ticker.feedSource == MarketFeedSource.BINANCE_VISION_MIRROR
        val funding = if (isSpotFallback) null else ticker.fundingRate
        if (funding != null) {
            when {
                funding >= 0.0005 -> {
                    score -= 6
                    bearishEvidenceCount++
                    factors += AnalysisFactor(
                        title = "Crowded Long Funding (+${String.format(Locale.US, "%.4f", funding * 100)}%)",
                        detail = "Elevated positive perpetual funding warns of long-squeeze vulnerability.",
                        impactScore = -6,
                        isBullish = false
                    )
                }
                funding <= -0.0003 -> {
                    score += 6
                    bullishEvidenceCount++
                    factors += AnalysisFactor(
                        title = "Negative Funding Squeeze Bias (${String.format(Locale.US, "%.4f", funding * 100)}%)",
                        detail = "Negative funding shows crowded shorts, fueling short-squeeze upside potential.",
                        impactScore = 6,
                        isBullish = true
                    )
                }
            }
        }

        val feedWarning = if (isSpotFallback) {
            factors += AnalysisFactor(
                title = "Spot Fallback Active — Futures Signals Disabled",
                detail = "Binance Futures API is temporarily unavailable; using Spot mirror data without Futures funding/open interest.",
                impactScore = 0,
                isBullish = null
            )
            "Spot fallback active (Futures data unavailable; execution trade plan disabled)"
        } else null

        val clampedScore = score.coerceIn(-100, 100)
        val direction = when {
            isSpotFallback -> SignalDirection.NEUTRAL
            clampedScore >= 50 -> SignalDirection.STRONG_LONG
            clampedScore >= 18 -> SignalDirection.LONG
            clampedScore <= -50 -> SignalDirection.STRONG_SHORT
            clampedScore <= -18 -> SignalDirection.SHORT
            else -> SignalDirection.NEUTRAL
        }

        val confidencePct = computeConfidenceScore(
            direction = direction,
            technicalScore = clampedScore,
            bullishEvidenceCount = bullishEvidenceCount,
            bearishEvidenceCount = bearishEvidenceCount,
            volumeRatio = volumeRatio,
            divergenceType = divergenceType
        )

        val (calibratedProb, sampleCount, calibrationStatus) = calibrateWinProbability(
            score = abs(clampedScore),
            calibrationBuckets = calibrationBuckets
        )

        val (supports, resistances) = detectSupportResistance(closedCandles, signalPrice)

        val marketRegime = when {
            bbWidthPct < 2.2 -> "Volatility Squeeze"
            latestEma9 > latestEma21 && latestEma21 > latestEma50 -> "Bullish Expansion"
            latestEma9 < latestEma21 && latestEma21 < latestEma50 -> "Bearish Trend"
            else -> "Range Consolidation"
        }

        // Strict NO TRADE for NEUTRAL or Spot Fallback; dynamically compute fee-adjusted R:R for directional Futures setups
        val tradePlan = if (direction == SignalDirection.NEUTRAL || isSpotFallback) {
            null
        } else {
            buildTradePlan(
                direction = direction,
                entryPrice = signalPrice,
                atr = latestAtr,
                supports = supports,
                resistances = resistances,
                fundingRate = funding,
                config = config
            )
        }

        val histIntel = try {
            HistoricalIntelligenceCoordinator().analyze(
                symbol = symbol,
                timeframe = timeframe.label,
                rawCandles = closedCandles,
                currentBias = when (direction) {
                    SignalDirection.LONG, SignalDirection.STRONG_LONG -> com.example.model.DirectionalBias.BULLISH
                    SignalDirection.SHORT, SignalDirection.STRONG_SHORT -> com.example.model.DirectionalBias.BEARISH
                    else -> com.example.model.DirectionalBias.NEUTRAL
                },
                nowMillis = nowMillis,
                provenance = if (isSpotFallback) "BINANCE_VISION_SPOT_FALLBACK" else "LIVE_BINANCE_FUTURES"
            )
        } catch (_: Exception) {
            null
        }

        val closedTime = closedCandles.last().closeTime
        return ChartAnalysis(
            symbol = symbol,
            timeframe = timeframe,
            ticker = ticker,
            candles = closedCandles,
            indicators = series,
            direction = direction,
            confluenceScore = clampedScore,
            confidencePct = confidencePct,
            latestRsi = latestRsi,
            latestMacdHist = latestMacdHist,
            latestAtr = latestAtr,
            volumeRatio = volumeRatio,
            bbWidthPct = bbWidthPct,
            marketRegime = marketRegime,
            supportLevels = supports,
            resistanceLevels = resistances,
            tradePlan = tradePlan,
            factors = factors.sortedByDescending { abs(it.impactScore) },
            analyzedAtMillis = nowMillis,
            calibratedWinProbabilityPct = calibratedProb,
            calibrationSampleCount = sampleCount,
            calibrationStatus = calibrationStatus,
            confirmedClosedCandleTimeMillis = closedTime,
            droppedUnclosedCandle = droppedUnclosedCandle,
            feedWarning = feedWarning,
            elliottWave = if (config.analysisMode == com.example.model.AnalysisMode.STANDARD) {
                ElliottWaveStructureEngine.analyze(
                    symbol = symbol,
                    entryTimeframe = timeframe,
                    candlesByTimeframe = mapOf(timeframe to closedCandles),
                    nowMillis = nowMillis,
                    allowStaleHistorical = allowStaleHistorical
                )
            } else null,
            historicalIntelligence = histIntel
        )
    }

    /**
     * Separate Confidence Score (indicator consensus + conflict penalty) — strictly distinct from
     * raw Technical Score and empirically calibrated Win Probability.
     */
    fun computeConfidenceScore(
        direction: SignalDirection,
        technicalScore: Int,
        bullishEvidenceCount: Int,
        bearishEvidenceCount: Int,
        volumeRatio: Double,
        divergenceType: RsiDivergenceType
    ): Int {
        if (direction == SignalDirection.NEUTRAL) {
            return (15 + (abs(technicalScore) * 0.6).roundToInt()).coerceIn(10, 42)
        }
        val isShort = direction == SignalDirection.SHORT || direction == SignalDirection.STRONG_SHORT
        val totalEvidence = (bullishEvidenceCount + bearishEvidenceCount).coerceAtLeast(1)
        val alignedCount = if (isShort) bearishEvidenceCount else bullishEvidenceCount
        val opposingCount = if (isShort) bullishEvidenceCount else bearishEvidenceCount

        val agreementRatio = alignedCount.toDouble() / totalEvidence.toDouble()
        val strengthFactor = (abs(technicalScore) / 100.0).coerceIn(0.0, 1.0)
        val volumeBonus = when {
            volumeRatio >= 1.5 -> 6.0
            volumeRatio >= 1.15 -> 3.0
            volumeRatio < 0.7 -> -5.0
            else -> 0.0
        }
        val divergenceConflict = (!isShort && divergenceType == RsiDivergenceType.BEARISH) ||
            (isShort && divergenceType == RsiDivergenceType.BULLISH)
        val conflictPenalty = (opposingCount * 5.0) + (if (divergenceConflict) 12.0 else 0.0)

        val rawConfidence = 28.0 + (agreementRatio * 34.0) + (strengthFactor * 22.0) + volumeBonus - conflictPenalty
        return rawConfidence.roundToInt().coerceIn(12, 86)
    }

    fun calibrateWinProbability(
        score: Int,
        calibrationBuckets: List<CalibrationBucket>
    ): Triple<Int?, Int, String> {
        val bucket = calibrationBuckets.firstOrNull { score in it.minScore..it.maxScore }
        return if (bucket != null && bucket.totalTrades >= MIN_CALIBRATION_SAMPLE_COUNT) {
            Triple(
                bucket.calibratedProbabilityPct,
                bucket.totalTrades,
                "Empirical OOS rate from ${bucket.totalTrades} historical setups"
            )
        } else {
            val count = bucket?.totalTrades ?: 0
            Triple(
                null,
                count,
                "Uncalibrated (need >=$MIN_CALIBRATION_SAMPLE_COUNT OOS samples, have $count)"
            )
        }
    }

    private fun buildTradePlan(
        direction: SignalDirection,
        entryPrice: Double,
        atr: Double,
        supports: List<Double>,
        resistances: List<Double>,
        fundingRate: Double?,
        config: BotConfig
    ): TradePlan? {
        if (direction == SignalDirection.NEUTRAL || !entryPrice.isFinite() || entryPrice <= 0.0) return null
        val isShort = direction == SignalDirection.SHORT || direction == SignalDirection.STRONG_SHORT
        val safeAtr = atr.takeIf { it.isFinite() && it > 0.0 }?.coerceAtLeast(entryPrice * 0.001)
            ?: (entryPrice * 0.005)
        val slDistBase = safeAtr * config.atrSlMultiplier.coerceIn(0.8, 3.5)

        val stopLoss: Double
        val tp1: Double
        val tp2: Double
        val tp3: Double

        if (!isShort) {
            val nearestSupport = supports.lastOrNull { it < entryPrice - (safeAtr * 0.4) }
            val rawSl = if (nearestSupport != null && (entryPrice - nearestSupport) < slDistBase * 1.6) {
                nearestSupport - (safeAtr * 0.2)
            } else {
                entryPrice - slDistBase
            }
            stopLoss = rawSl.coerceAtLeast(entryPrice * 0.5)
            val risk = (entryPrice - stopLoss).coerceAtLeast(safeAtr * 0.5)
            tp1 = entryPrice + risk * 1.5
            tp2 = entryPrice + risk * 2.5
            tp3 = entryPrice + risk * 3.5
        } else {
            val nearestResistance = resistances.firstOrNull { it > entryPrice + (safeAtr * 0.4) }
            val rawSl = if (nearestResistance != null && (nearestResistance - entryPrice) < slDistBase * 1.6) {
                nearestResistance + (safeAtr * 0.2)
            } else {
                entryPrice + slDistBase
            }
            stopLoss = rawSl
            val risk = (stopLoss - entryPrice).coerceAtLeast(safeAtr * 0.5)
            tp1 = entryPrice - risk * 1.5
            tp2 = entryPrice - risk * 2.5
            tp3 = entryPrice - risk * 3.5
        }

        val metrics = RiskManagementEngine.calculateFrictionMetrics(
            isShort = isShort,
            entryPrice = entryPrice,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            fundingRate = fundingRate,
            config = config
        ) ?: return null

        val leverage = config.leverage.coerceAtLeast(1)
        val riskDollar = config.accountEquityUsd * (config.riskPerTradePct / 100.0)
        val netRiskPct = metrics.netRiskPerUnit / entryPrice.coerceAtLeast(1e-9)
        val notionalUsd = if (netRiskPct > 0.0) {
            (riskDollar / netRiskPct).coerceAtMost(config.accountEquityUsd * leverage)
        } else 0.0
        val marginUsd = notionalUsd / leverage
        val liqDistancePct = (100.0 / leverage) * 0.9

        return TradePlan(
            direction = direction,
            entryPrice = entryPrice,
            stopLoss = stopLoss,
            takeProfit1 = tp1,
            takeProfit2 = tp2,
            takeProfit3 = tp3,
            riskRewardRatio = metrics.netRiskRewardTp2,
            atrValue = safeAtr,
            suggestedPositionNotionalUsd = notionalUsd,
            requiredMarginUsd = marginUsd,
            estLiquidationDistancePct = liqDistancePct,
            grossRiskRewardRatio = metrics.grossRiskRewardTp2,
            netRiskRewardTp1 = metrics.netRiskRewardTp1
        )
    }

    private fun detectSupportResistance(
        candles: List<Candle>,
        currentPrice: Double
    ): Pair<List<Double>, List<Double>> {
        val window = candles.takeLast(min(candles.size, 120))
        val swingHighs = mutableListOf<Double>()
        val swingLows = mutableListOf<Double>()

        for (i in 3 until window.size - 3) {
            val h = window[i].high
            val l = window[i].low
            val isPivotHigh = (1..3).all { h >= window[i - it].high && h >= window[i + it].high }
            val isPivotLow = (1..3).all { l <= window[i - it].low && l <= window[i + it].low }
            if (isPivotHigh) swingHighs += h
            if (isPivotLow) swingLows += l
        }

        val tolerance = currentPrice * 0.004
        val clusteredSupports = clusterLevels(swingLows.filter { it < currentPrice }, tolerance)
            .sortedDescending()
            .take(2)
            .sorted()
        val clusteredResistances = clusterLevels(swingHighs.filter { it > currentPrice }, tolerance)
            .sorted()
            .take(2)

        return clusteredSupports to clusteredResistances
    }

    private fun clusterLevels(levels: List<Double>, tolerance: Double): List<Double> {
        if (levels.isEmpty()) return emptyList()
        val sorted = levels.sorted()
        val clusters = mutableListOf<MutableList<Double>>()
        for (lvl in sorted) {
            val lastCluster = clusters.lastOrNull()
            if (lastCluster != null && abs(lvl - lastCluster.average()) <= tolerance) {
                lastCluster += lvl
            } else {
                clusters += mutableListOf(lvl)
            }
        }
        return clusters.sortedByDescending { it.size }.map { it.average() }
    }

    /**
     * Detects non-overlapping confirmed swing-pivot RSI divergence.
     * - Enforces minimum candle history (>= 45)
     * - Requires confirmed local pivots separated chronologically with zero overlap
     * - Enforces ATR/percentage swing magnitude threshold & minimum RSI delta (>= 4.0)
     * - Returns NONE when signals conflict or noise dominates
     */
    fun detectSwingRsiDivergence(
        candles: List<Candle>,
        rsi: List<Double?>,
        atr: List<Double?>? = null
    ): RsiDivergenceType {
        if (candles.size < DIVERGENCE_MIN_CANDLES || rsi.size != candles.size) return RsiDivergenceType.NONE

        val pivotLows = mutableListOf<Int>()
        val pivotHighs = mutableListOf<Int>()
        val startIdx = 14.coerceAtMost(candles.size - DIVERGENCE_PIVOT_RADIUS - 1)
        val endIdx = candles.size - DIVERGENCE_PIVOT_RADIUS - 1

        for (i in startIdx..endIdx) {
            if (rsi[i] == null) continue
            val low = candles[i].low
            val high = candles[i].high
            val isPivotLow = (1..DIVERGENCE_PIVOT_RADIUS).all { offset ->
                low <= candles[i - offset].low && low < candles[i + offset].low
            }
            val isPivotHigh = (1..DIVERGENCE_PIVOT_RADIUS).all { offset ->
                high >= candles[i - offset].high && high > candles[i + offset].high
            }
            if (isPivotLow) pivotLows += i
            if (isPivotHigh) pivotHighs += i
        }

        val recentCutoff = candles.size - 32
        var bullishDetected = false
        if (pivotLows.size >= 2) {
            val recentIdx = pivotLows.last()
            val olderIdx = pivotLows.dropLast(1).lastOrNull { recentIdx - it >= 5 }
            if (olderIdx != null && recentIdx >= recentCutoff) {
                val rRecent = rsi[recentIdx]
                val rOlder = rsi[olderIdx]
                val recentLow = candles[recentIdx].low
                val olderLow = candles[olderIdx].low
                val refAtr = atr?.getOrNull(recentIdx) ?: (olderLow * 0.005)
                val minPriceDelta = max(refAtr * 0.25, olderLow * 0.0025)
                if (rRecent != null && rOlder != null &&
                    (olderLow - recentLow) >= minPriceDelta &&
                    (rRecent - rOlder) >= DIVERGENCE_MIN_RSI_DELTA
                ) {
                    bullishDetected = true
                }
            }
        }

        var bearishDetected = false
        if (pivotHighs.size >= 2) {
            val recentIdx = pivotHighs.last()
            val olderIdx = pivotHighs.dropLast(1).lastOrNull { recentIdx - it >= 5 }
            if (olderIdx != null && recentIdx >= recentCutoff) {
                val rRecent = rsi[recentIdx]
                val rOlder = rsi[olderIdx]
                val recentHigh = candles[recentIdx].high
                val olderHigh = candles[olderIdx].high
                val refAtr = atr?.getOrNull(recentIdx) ?: (olderHigh * 0.005)
                val minPriceDelta = max(refAtr * 0.25, olderHigh * 0.0025)
                if (rRecent != null && rOlder != null &&
                    (recentHigh - olderHigh) >= minPriceDelta &&
                    (rOlder - rRecent) >= DIVERGENCE_MIN_RSI_DELTA
                ) {
                    bearishDetected = true
                }
            }
        }

        return when {
            bullishDetected && !bearishDetected -> RsiDivergenceType.BULLISH
            bearishDetected && !bullishDetected -> RsiDivergenceType.BEARISH
            else -> RsiDivergenceType.NONE
        }
    }

    fun computeEma(values: List<Double>, period: Int): List<Double?> {
        val result = MutableList<Double?>(values.size) { null }
        if (values.size < period) return result
        val k = 2.0 / (period + 1)
        var ema = values.subList(0, period).average()
        result[period - 1] = ema
        for (i in period until values.size) {
            ema = values[i] * k + ema * (1.0 - k)
            result[i] = ema
        }
        return result
    }

    fun computeSma(values: List<Double>, period: Int): List<Double?> {
        val result = MutableList<Double?>(values.size) { null }
        if (values.size < period) return result
        var sum = 0.0
        for (i in values.indices) {
            sum += values[i]
            if (i >= period) sum -= values[i - period]
            if (i >= period - 1) result[i] = sum / period
        }
        return result
    }

    fun computeRsi(closes: List<Double>, period: Int = 14): List<Double?> {
        val result = MutableList<Double?>(closes.size) { null }
        if (closes.size <= period) return result

        var gainSum = 0.0
        var lossSum = 0.0
        for (i in 1..period) {
            val diff = closes[i] - closes[i - 1]
            if (diff >= 0) gainSum += diff else lossSum += -diff
        }
        var avgGain = gainSum / period
        var avgLoss = lossSum / period
        result[period] = if (avgLoss == 0.0) 100.0 else 100.0 - (100.0 / (1.0 + avgGain / avgLoss))

        for (i in (period + 1) until closes.size) {
            val diff = closes[i] - closes[i - 1]
            val gain = if (diff > 0) diff else 0.0
            val loss = if (diff < 0) -diff else 0.0
            avgGain = (avgGain * (period - 1) + gain) / period
            avgLoss = (avgLoss * (period - 1) + loss) / period
            result[i] = if (avgLoss == 0.0) 100.0 else 100.0 - (100.0 / (1.0 + avgGain / avgLoss))
        }
        return result
    }

    fun computeMacd(
        closes: List<Double>,
        fast: Int = 12,
        slow: Int = 26,
        signalPeriod: Int = 9
    ): Triple<List<Double?>, List<Double?>, List<Double?>> {
        val emaFast = computeEma(closes, fast)
        val emaSlow = computeEma(closes, slow)
        val macdLine = MutableList<Double?>(closes.size) { null }

        val validMacdValues = mutableListOf<Double>()
        val validIndices = mutableListOf<Int>()
        for (i in closes.indices) {
            val f = emaFast[i]
            val s = emaSlow[i]
            if (f != null && s != null) {
                val m = f - s
                macdLine[i] = m
                validMacdValues += m
                validIndices += i
            }
        }

        val signalLine = MutableList<Double?>(closes.size) { null }
        val histLine = MutableList<Double?>(closes.size) { null }
        val signalEma = computeEma(validMacdValues, signalPeriod)
        for (j in validIndices.indices) {
            val idx = validIndices[j]
            val sig = signalEma[j]
            val macd = macdLine[idx]
            if (sig != null && macd != null) {
                signalLine[idx] = sig
                histLine[idx] = macd - sig
            }
        }
        return Triple(macdLine, signalLine, histLine)
    }

    fun computeBollingerBands(
        closes: List<Double>,
        period: Int = 20,
        stdDevMult: Double = 2.0
    ): Triple<List<Double?>, List<Double?>, List<Double?>> {
        val upper = MutableList<Double?>(closes.size) { null }
        val middle = MutableList<Double?>(closes.size) { null }
        val lower = MutableList<Double?>(closes.size) { null }
        if (closes.size < period) return Triple(upper, middle, lower)

        for (i in (period - 1) until closes.size) {
            val slice = closes.subList(i - period + 1, i + 1)
            val mean = slice.average()
            val variance = slice.sumOf { (it - mean) * (it - mean) } / period
            val stdDev = sqrt(variance)
            middle[i] = mean
            upper[i] = mean + stdDevMult * stdDev
            lower[i] = mean - stdDevMult * stdDev
        }
        return Triple(upper, middle, lower)
    }

    fun computeAtr(candles: List<Candle>, period: Int = 14): List<Double?> {
        val result = MutableList<Double?>(candles.size) { null }
        if (candles.size <= period) return result

        val trueRanges = DoubleArray(candles.size)
        trueRanges[0] = candles[0].high - candles[0].low
        for (i in 1 until candles.size) {
            val c = candles[i]
            val prevClose = candles[i - 1].close
            val tr = max(
                c.high - c.low,
                max(abs(c.high - prevClose), abs(c.low - prevClose))
            )
            trueRanges[i] = tr
        }

        var atr = (1..period).sumOf { trueRanges[it] } / period
        result[period] = atr
        for (i in (period + 1) until candles.size) {
            atr = (atr * (period - 1) + trueRanges[i]) / period
            result[i] = atr
        }
        return result
    }

    private fun formatOneDec(value: Double): String = String.format("%.1f", value)
}
