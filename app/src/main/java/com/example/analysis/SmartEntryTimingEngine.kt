package com.example.analysis

import com.example.model.AdaptiveStrategyType
import com.example.model.BreakoutDirection
import com.example.model.Candle
import com.example.model.CandlePatternType
import com.example.model.ConfirmationStatus
import com.example.model.DealingRangePosition
import com.example.model.FailedBreakoutAnalysis
import com.example.model.FailedBreakoutDirection
import com.example.model.FibPriceInteraction
import com.example.model.FibSwingDirection
import com.example.model.FibonacciAnalysis
import com.example.model.MarketStructureAnalysis
import com.example.model.MarketStructureState
import com.example.model.ModuleDataQuality
import com.example.model.ModuleDirection
import com.example.model.NetTradePlan
import com.example.model.ObstacleCategory
import com.example.model.ObstacleDecision
import com.example.model.OrderFlowAnalysis
import com.example.model.PriceActionSetup
import com.example.model.ScoreCategoryBreakdown
import com.example.model.ScoreFactorBreakdown
import com.example.model.SmartEntryTimingAnalysis
import com.example.model.SmartEntryTimingState
import com.example.model.SmartMoneyAnalysis
import com.example.model.SrReactionType
import com.example.model.StructuralObstacleAssessment
import com.example.model.Timeframe
import com.example.model.TimeframeTrendStatus
import com.example.model.TrendLifecycleStage
import com.example.model.VwapAnalysis
import com.example.ui.components.formatPrice
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Step 3: Smart Entry Timing Engine & Entry Quality Score Breakdown.
 *
 * Evaluates whether the current closed candle represents an immediate entry (`ENTER_NOW`),
 * an overextended chase requiring retracement (`WAIT_PULLBACK`), a location awaiting confirmation
 * (`WAIT_CONFIRMATION`), or an unviable setup (`NO_TRADE`).
 *
 * Design guarantees:
 * - Uses causal closed-candle & microstructure inputs only (never looks ahead).
 * - Never counts missing/unavailable/stale data as positive confirmation.
 * - Never allows a high Entry Quality Score to override failed High Accuracy gates/consensus.
 * - Avoids double-counting across orthogonal scoring buckets.
 */
object SmartEntryTimingEngine {

    private const val WEIGHT_TREND_MAX = 25
    private const val WEIGHT_LOCATION_MAX = 25
    private const val WEIGHT_MOMENTUM_EXEC_MAX = 30
    private const val WEIGHT_RISK_MAX = 20

    fun analyze(
        symbol: String,
        timeframe: Timeframe,
        candles: List<Candle>,
        isShort: Boolean,
        entryPrice: Double,
        atr: Double,
        fibonacci: FibonacciAnalysis?,
        failedBreakout: FailedBreakoutAnalysis?,
        marketStructure: MarketStructureAnalysis?,
        smc: SmartMoneyAnalysis?,
        vwap: VwapAnalysis?,
        netTradePlan: NetTradePlan?,
        volumeRatio: Double,
        rsi: Double,
        macdHist: Double,
        nowMillis: Long = System.currentTimeMillis(),
        entryStatus: TimeframeTrendStatus? = null,
        priceAction: PriceActionSetup? = null,
        orderFlow: OrderFlowAnalysis? = null,
        obstacleAssessment: StructuralObstacleAssessment? = null,
        takerFeeRatePct: Double = 0.05,
        slippagePct: Double = 0.03,
        estimatedFundingCostPct: Double = 0.01,
        highAccuracyGatesPassed: Boolean = true,
        hasMtfConsensus: Boolean = true,
        highAccuracyScorePassed: Boolean = true,
        minEntryQualityScore: Int = 70,
        liquidity: com.example.model.LiquidityAnalysis? = null,
        adaptiveStrategy: AdaptiveStrategyType? = null,
        adaptiveMtfAllows: Boolean = false,
        lifecycleStage: TrendLifecycleStage? = null
    ): SmartEntryTimingAnalysis {
        val lastCandle = candles.lastOrNull()
        if (candles.size < 20 || lastCandle == null || !entryPrice.isFinite() || entryPrice <= 0.0 || !atr.isFinite() || atr <= 0.0) {
            return SmartEntryTimingAnalysis(
                timeframe = timeframe,
                timingState = SmartEntryTimingState.NO_TRADE,
                entryQualityScore = 0,
                qualityRatingLabel = "Poor",
                trendScore = 0,
                marketStructureScore = 0,
                confluenceScore = 0,
                riskRewardScore = 0,
                suggestedEntryZoneLower = null,
                suggestedEntryZoneUpper = null,
                confirmationCondition = "Insufficient closed candle history or invalid ATR/price.",
                invalidationPrice = null,
                invalidationReason = "Insufficient history or invalid ATR/price",
                setupExpiryMillis = null,
                categoryBreakdowns = emptyList(),
                positiveFactors = emptyList(),
                negativeFactors = listOf("Insufficient closed candle history"),
                missingFactors = listOf("All timing indicators"),
                summary = "Smart Entry Timing unavailable for $symbol (${timeframe.label}) due to insufficient market data."
            )
        }

        val cleanSymbol = symbol.trim().uppercase().ifBlank { "SYMBOL" }
        val safeAtr = atr.coerceAtLeast(entryPrice * 0.0005)
        val atrPct = (safeAtr / entryPrice) * 100.0

        // Derive EMAs cleanly from passed entryStatus or shared indicator calculation (no duplicate custom formulas)
        val closes = candles.map { it.close }
        val ema9Val = entryStatus?.ema9 ?: TechnicalAnalyzer.computeEma(closes, 9).lastOrNull()
        val ema21Val = entryStatus?.ema21 ?: TechnicalAnalyzer.computeEma(closes, 21).lastOrNull()
        val ema50Val = entryStatus?.ema50 ?: TechnicalAnalyzer.computeEma(closes, 50).lastOrNull()
        val ema200Val = entryStatus?.ema200 ?: if (candles.size >= 200) {
            TechnicalAnalyzer.computeEma(closes, 200).lastOrNull()
        } else null

        val isTrendFollowingStrategy = adaptiveStrategy == AdaptiveStrategyType.BULLISH_TREND_FOLLOWING ||
            adaptiveStrategy == AdaptiveStrategyType.BEARISH_TREND_FOLLOWING
        val isEarlyLifecycle = lifecycleStage == TrendLifecycleStage.EARLY_FORMATION ||
            lifecycleStage == TrendLifecycleStage.EARLY_EXPANSION ||
            lifecycleStage == TrendLifecycleStage.EARLY_TREND
        val isMatureLifecycle = lifecycleStage == TrendLifecycleStage.MATURE_TREND
        val isExhaustedLifecycle = lifecycleStage == TrendLifecycleStage.TREND_EXHAUSTION ||
            lifecycleStage == TrendLifecycleStage.EXHAUSTED_TREND

        // =========================================================================
        // CATEGORY 1: TREND & STRUCTURE ALIGNMENT (0..25 pts)
        // =========================================================================
        // Factor 1A: EMA 9/21/50/200 Alignment (max 13)
        val emaPos = mutableListOf<String>()
        val emaNeg = mutableListOf<String>()
        val emaMissing = mutableListOf<String>()
        val emaScore = if (ema9Val != null && ema21Val != null && ema50Val != null) {
            val fastStack = if (!isShort) {
                entryPrice > ema21Val && ema9Val > ema21Val && ema21Val > ema50Val
            } else {
                entryPrice < ema21Val && ema9Val < ema21Val && ema21Val < ema50Val
            }
            val partialStack = if (!isShort) {
                entryPrice > ema21Val && ema9Val > ema21Val
            } else {
                entryPrice < ema21Val && ema9Val < ema21Val
            }
            val ema200Aligned = if (ema200Val != null) {
                if (!isShort) entryPrice > ema200Val else entryPrice < ema200Val
            } else {
                emaMissing.add("EMA 200 (<200 bars)")
                null
            }
            val isAdaptiveCountertrend = adaptiveStrategy == AdaptiveStrategyType.BULLISH_REVERSAL ||
                adaptiveStrategy == AdaptiveStrategyType.BEARISH_REVERSAL ||
                adaptiveStrategy == AdaptiveStrategyType.RANGE_MARKET
            val reclaimedFastEma = (!isShort && entryPrice > ema21Val) || (isShort && entryPrice < ema21Val)
            val baseEmaPts = when {
                fastStack -> {
                    emaPos.add("EMA 9/21/50 ribbon aligned ${if (isShort) "bearish" else "bullish"}")
                    10
                }
                partialStack -> {
                    emaPos.add("Price & EMA 9/21 aligned ${if (isShort) "below" else "above"} EMA 21")
                    7
                }
                isAdaptiveCountertrend && reclaimedFastEma -> {
                    emaPos.add("Reversal price reclaimed EMA21 prior to ribbon cross")
                    7
                }
                (!isShort && entryPrice >= ema50Val) || (isShort && entryPrice <= ema50Val) -> {
                    emaNeg.add("EMA 9/21 ribbon not cleanly stacked")
                    3
                }
                isAdaptiveCountertrend -> {
                    emaNeg.add("Early reversal approaching EMA21/50 transition zone")
                    3
                }
                else -> {
                    emaNeg.add("Price trading against EMA 9/21/50 trend stack")
                    0
                }
            }
            val macroBonus = when (ema200Aligned) {
                true -> {
                    emaPos.add("Price holds ${if (isShort) "below" else "above"} EMA 200 macro baseline")
                    3
                }
                false -> {
                    if (isAdaptiveCountertrend) {
                        emaNeg.add("Countertrend vs EMA200 baseline (expected for early reversal)")
                        0
                    } else if ((lifecycleStage == TrendLifecycleStage.EARLY_FORMATION ||
                            lifecycleStage == TrendLifecycleStage.EARLY_EXPANSION) &&
                        (partialStack || reclaimedFastEma)
                    ) {
                        emaPos.add("Early trend formation reclaiming EMA21 ahead of EMA 200 baseline")
                        0
                    } else {
                        emaNeg.add("Price counter to EMA 200 macro baseline")
                        -2
                    }
                }
                null -> 0
            }
            (baseEmaPts + macroBonus).coerceIn(0, 13)
        } else {
            emaMissing.add("EMA 9/21/50/200 series")
            0
        }
        val emaFactor = ScoreFactorBreakdown(
            factorName = "EMA Ribbon (9/21/50/200)",
            score = emaScore,
            maxScore = 13,
            weightPct = 13.0,
            positiveFactors = emaPos,
            negativeFactors = emaNeg,
            missingOrUnavailable = emaMissing,
            summary = if (emaMissing.isNotEmpty() && emaScore == 0) {
                "EMA ribbon unavailable"
            } else {
                "EMA alignment scored $emaScore/13"
            }
        )

        // Factor 1B: Market Structure & BOS/CHoCH (max 12)
        val msPos = mutableListOf<String>()
        val msNeg = mutableListOf<String>()
        val msMissing = mutableListOf<String>()
        val strongEntryTrendAligned = entryStatus != null && (
            (!isShort && entryStatus.trend.isBullish && entryStatus.adx14 >= 18.0) ||
                (isShort && entryStatus.trend.isBearish && entryStatus.adx14 >= 18.0)
            )
        val msScore = if (marketStructure == null && priceAction == null) {
            msMissing.add("Market Structure & BOS/CHoCH")
            0
        } else {
            val evt = marketStructure?.lastEvent
            val recentAlignedEvent = evt != null && evt.ageBars <= 8 &&
                ((!isShort && evt.type.isBullish) || (isShort && evt.type.isBearish))
            val recentOpposingEvent = evt != null && evt.ageBars <= 4 &&
                ((!isShort && evt.type.isBearish) || (isShort && evt.type.isBullish))
            val extAligned = marketStructure?.let {
                (!isShort && it.externalState == MarketStructureState.UPTREND_HH_HL) ||
                    (isShort && it.externalState == MarketStructureState.DOWNTREND_LH_LL)
            } ?: priceAction?.let {
                (!isShort && it.structure == MarketStructureState.UPTREND_HH_HL) ||
                    (isShort && it.structure == MarketStructureState.DOWNTREND_LH_LL)
            } ?: false
            val intAligned = marketStructure?.let {
                (!isShort && it.internalState == MarketStructureState.UPTREND_HH_HL) ||
                    (isShort && it.internalState == MarketStructureState.DOWNTREND_LH_LL)
            } ?: false
            val opposingExt = marketStructure?.let {
                (!isShort && it.externalState == MarketStructureState.DOWNTREND_LH_LL) ||
                    (isShort && it.externalState == MarketStructureState.UPTREND_HH_HL)
            } ?: priceAction?.let {
                (!isShort && it.structure == MarketStructureState.DOWNTREND_LH_LL) ||
                    (isShort && it.structure == MarketStructureState.UPTREND_HH_HL)
            } ?: false

            val isAdaptiveCountertrend = adaptiveStrategy == AdaptiveStrategyType.BULLISH_REVERSAL ||
                adaptiveStrategy == AdaptiveStrategyType.BEARISH_REVERSAL
            var pts = 4
            if (extAligned) {
                pts += 4
                msPos.add("External market structure ${if (isShort) "LH/LL" else "HH/HL"} aligned")
            } else if (opposingExt) {
                if (isAdaptiveCountertrend && recentAlignedEvent) {
                    pts += 2
                    msPos.add("Reversal ${evt.type.label} shifting against legacy external structure")
                } else {
                    pts -= 3
                    msNeg.add("External market structure opposes setup direction")
                }
            } else if (entryStatus != null &&
                ((!isShort && entryStatus.trend.isBullish && entryStatus.adx14 >= 18.0) ||
                    (isShort && entryStatus.trend.isBearish && entryStatus.adx14 >= 18.0))
            ) {
                pts += 3
                msPos.add("${entryStatus.trend.label} expansion from consolidating base")
            } else {
                msNeg.add("Structure in transition/range")
            }
            if (recentAlignedEvent) {
                pts += if (isAdaptiveCountertrend) 6 else 4
                msPos.add("Recent ${evt.type.label} (${evt.ageBars}b ago)")
            } else if (intAligned) {
                pts += 2
                msPos.add("Internal swing structure aligned")
            }
            if (recentOpposingEvent) {
                pts -= 4
                msNeg.add("Recent opposing ${evt.type.label} (${evt.ageBars}b ago)")
            }
            pts.coerceIn(0, 12)
        }
        val msFactor = ScoreFactorBreakdown(
            factorName = "Market Structure & BOS/CHoCH",
            score = msScore,
            maxScore = 12,
            weightPct = 12.0,
            positiveFactors = msPos,
            negativeFactors = msNeg,
            missingOrUnavailable = msMissing,
            summary = if (msMissing.isNotEmpty()) "Structure unavailable" else "Structure & breaks scored $msScore/12"
        )
        val trendScore = (emaScore + msScore).coerceIn(0, WEIGHT_TREND_MAX)

        // =========================================================================
        // CATEGORY 2: LOCATION, FIBONACCI, S&R/SMC & VWAP (0..25 pts)
        // =========================================================================
        val fibPos = mutableListOf<String>()
        val fibNeg = mutableListOf<String>()
        val fibMissing = mutableListOf<String>()
        val gp = fibonacci?.goldenPocket
        val swingHighAnchor = fibonacci?.swingHighPrice
        val swingLowAnchor = fibonacci?.swingLowPrice
        val fibValid = fibonacci != null &&
            fibonacci.dataQuality != ModuleDataQuality.UNAVAILABLE &&
            swingHighAnchor != null &&
            swingLowAnchor != null

        val hasPaBreakoutOrRetest = priceAction != null && (
            (!isShort && (priceAction.confirmedBreakout == BreakoutDirection.BULLISH || priceAction.breakoutRetest == BreakoutDirection.BULLISH)) ||
                (isShort && (priceAction.confirmedBreakout == BreakoutDirection.BEARISH || priceAction.breakoutRetest == BreakoutDirection.BEARISH))
            )
        val latestSweep = liquidity?.latestSweep
        val hasAlignedSweep = latestSweep != null &&
            latestSweep.confirmedByClose &&
            latestSweep.sweepBarAge <= 3 &&
            ((!isShort && latestSweep.isBullishReclaim) || (isShort && !latestSweep.isBullishReclaim))

        var fibOverextended = false
        var breakoutAtZone = false
        val fibScore = if (!fibValid || gp == null) {
            fibMissing.add("Fibonacci Golden Pocket")
            0
        } else {
            val fibDirectionAligned = (!isShort && fibonacci.direction == FibSwingDirection.BULLISH) ||
                (isShort && fibonacci.direction == FibSwingDirection.BEARISH)
            val isAtExtensionExhaustion = fibonacci.extensionLevels.any {
                it.distanceAtr <= 0.45 && it.interaction == FibPriceInteraction.REJECTING
            }
            val nearRetracement = fibonacci.retracementLevels.minByOrNull { it.distanceAtr }
            val distPastSwingAtr = if (!isShort) {
                max(0.0, (entryPrice - swingHighAnchor) / safeAtr)
            } else {
                max(0.0, (swingLowAnchor - entryPrice) / safeAtr)
            }
            val atFreshBreakout = (hasPaBreakoutOrRetest || hasAlignedSweep) && distPastSwingAtr in 0.0..1.65

            when {
                isAtExtensionExhaustion -> {
                    fibNeg.add("Price rejecting Fib extension (${fibonacci.activeInteractionLevel ?: "Extension"})")
                    fibOverextended = true
                    0
                }
                gp.isPriceInside || gp.distanceAtr <= 0.65 -> {
                    val dirNote = if (fibDirectionAligned) "aligned " else ""
                    fibPos.add("Price in/near ${dirNote}Golden Pocket (${formatPrice(gp.lowerPrice)}–${formatPrice(gp.upperPrice)})")
                    if (fibDirectionAligned) 10 else 8
                }
                atFreshBreakout -> {
                    breakoutAtZone = true
                    fibPos.add("Fresh breakout/sweep zone confirmation (${String.format(Locale.US, "%.2f", distPastSwingAtr)}x ATR beyond swing)")
                    8
                }
                nearRetracement != null && nearRetracement.distanceAtr <= 0.65 -> {
                    fibPos.add("Price reacting near ${nearRetracement.label} Fib (${String.format(Locale.US, "%.2f", nearRetracement.distanceAtr)}x ATR)")
                    8
                }
                distPastSwingAtr > 1.75 || (distPastSwingAtr > 1.15 && gp.distanceAtr > 2.4 && !hasPaBreakoutOrRetest && !hasAlignedSweep) -> {
                    fibOverextended = true
                    fibNeg.add("Price overextended ${String.format(Locale.US, "%.2f", gp.distanceAtr)}x ATR beyond Fibonacci Golden Pocket")
                    1
                }
                (isMatureLifecycle || isExhaustedLifecycle) && isTrendFollowingStrategy &&
                    distPastSwingAtr > 1.35 && !gp.isPriceInside && gp.distanceAtr > 1.8 -> {
                    fibOverextended = true
                    fibNeg.add("Late-trend Fib extension chase (${String.format(Locale.US, "%.2f", gp.distanceAtr)}x ATR from GP)")
                    1
                }
                else -> {
                    fibPos.add("Price within controlled Fib trend corridor (${String.format(Locale.US, "%.2f", gp.distanceAtr)}x ATR from GP)")
                    6
                }
            }
        }
        val fibFactor = ScoreFactorBreakdown(
            factorName = "Fibonacci & Golden Pocket",
            score = fibScore,
            maxScore = 10,
            weightPct = 10.0,
            positiveFactors = fibPos,
            negativeFactors = fibNeg,
            missingOrUnavailable = fibMissing,
            summary = if (fibMissing.isNotEmpty()) "Fibonacci unavailable" else "Fibonacci location scored $fibScore/10"
        )

        // Factor 2B: S&R Reaction, Liquidity Sweep & SMC Confluence (max 9)
        val locPos = mutableListOf<String>()
        val locNeg = mutableListOf<String>()
        val locMissing = mutableListOf<String>()
        val locScore = if (priceAction == null && smc == null) {
            locMissing.add("Price Action S&R & SMC Zones")
            0
        } else {
            val hasRetest = priceAction != null && ((!isShort && priceAction.breakoutRetest == BreakoutDirection.BULLISH) ||
                (isShort && priceAction.breakoutRetest == BreakoutDirection.BEARISH))
            val hasBreakout = priceAction != null && ((!isShort && priceAction.confirmedBreakout == BreakoutDirection.BULLISH) ||
                (isShort && priceAction.confirmedBreakout == BreakoutDirection.BEARISH))
            val hasSrBounce = priceAction != null && ((!isShort && priceAction.srReaction == SrReactionType.SUPPORT_BOUNCE) ||
                (isShort && priceAction.srReaction == SrReactionType.RESISTANCE_REJECTION))
            val expectedCandleDir = if (!isShort) {
                com.example.model.CandlestickDirection.BULLISH
            } else {
                com.example.model.CandlestickDirection.BEARISH
            }
            val hasCandlePattern = priceAction != null &&
                !priceAction.candlePattern.isNeutral &&
                priceAction.candlePatternDirection == expectedCandleDir &&
                priceAction.candlePatternState == com.example.model.CandlestickPatternState.CONFIRMED_PATTERN
            val pd = smc?.premiumDiscount
            val pdFavorable = pd != null && ((!isShort && pd.zone == DealingRangePosition.DISCOUNT) ||
                (isShort && pd.zone == DealingRangePosition.PREMIUM))
            val pdUnfavorable = pd != null && ((!isShort && pd.zone == DealingRangePosition.PREMIUM) ||
                (isShort && pd.zone == DealingRangePosition.DISCOUNT))
            val smcAligned = smc != null && ((!isShort && smc.alignedBullishConfluence) ||
                (isShort && smc.alignedBearishConfluence))
            val msTrendAligned = marketStructure != null && (
                (!isShort && marketStructure.externalState == MarketStructureState.UPTREND_HH_HL) ||
                    (isShort && marketStructure.externalState == MarketStructureState.DOWNTREND_LH_LL)
                )

            var pts = 3
            when {
                hasRetest -> {
                    pts += 4
                    locPos.add("Confirmed breakout retest trigger")
                }
                hasAlignedSweep -> {
                    pts += 4
                    breakoutAtZone = true
                    locPos.add("Confirmed institutional liquidity sweep reclaim (${latestSweep.poolType.label})")
                }
                hasSrBounce -> {
                    pts += 3
                    locPos.add("${priceAction.srReaction.label} at structural zone")
                }
                hasBreakout -> {
                    pts += 3
                    locPos.add("Confirmed directional breakout close")
                }
                hasCandlePattern -> {
                    pts += 2
                    locPos.add("${priceAction.candlePattern.label} candle confirmation")
                }
            }
            if (smcAligned || pdFavorable) {
                pts += 2
                locPos.add(
                    if (pdFavorable) "Favorable institutional ${pd.zone.label} zone"
                    else "Aligned SMC Order Block / FVG confluence"
                )
            } else if (pdUnfavorable && !hasBreakout && !hasRetest && !hasAlignedSweep && !msTrendAligned && !strongEntryTrendAligned) {
                pts -= 2
                locNeg.add("Unfavorable ${pd.zone.label} range position for immediate ${if (isShort) "short" else "long"}")
            }
            if (priceAction == null) locMissing.add("Price Action S&R setup")
            if (smc == null) locMissing.add("SMC Order Blocks / FVG")
            pts.coerceIn(0, 9)
        }
        val locFactor = ScoreFactorBreakdown(
            factorName = "S&R Trigger & SMC Location",
            score = locScore,
            maxScore = 9,
            weightPct = 9.0,
            positiveFactors = locPos,
            negativeFactors = locNeg,
            missingOrUnavailable = locMissing,
            summary = if (locMissing.size == 2) "S&R / SMC unavailable" else "Location trigger scored $locScore/9"
        )

        // Factor 2C: VWAP Alignment & Overextension (max 6) — NEVER award points if missing/stale
        val vwapPos = mutableListOf<String>()
        val vwapNeg = mutableListOf<String>()
        val vwapMissing = mutableListOf<String>()
        var vwapOverextended = false
        val vwapValid = vwap != null && (vwap.dataQuality == ModuleDataQuality.VALID || vwap.dataQuality == ModuleDataQuality.PARTIAL)
        val distFromEma21Atr = ema21Val?.let { e21 ->
            if (!isShort) (entryPrice - e21) / safeAtr else (e21 - entryPrice) / safeAtr
        }
        val vwapScore = if (!vwapValid) {
            vwapMissing.add("Session/Anchored VWAP (${vwap?.dataQuality?.label ?: "Unavailable"})")
            0
        } else {
            val sideOk = (!isShort && entryPrice >= vwap.sessionVwap) || (isShort && entryPrice <= vwap.sessionVwap)
            val vwapSigmaSecondary = if ((isMatureLifecycle || isExhaustedLifecycle) && isTrendFollowingStrategy) 1.95 else 2.2
            val vwapEmaSecondary = if ((isMatureLifecycle || isExhaustedLifecycle) && isTrendFollowingStrategy) 1.55 else 1.85
            val extAgainstTrend = (!isShort && vwap.sigmaDeviation > 2.60) ||
                (isShort && vwap.sigmaDeviation < -2.60) ||
                (((!isShort && vwap.sigmaDeviation > vwapSigmaSecondary) || (isShort && vwap.sigmaDeviation < -vwapSigmaSecondary)) &&
                    !breakoutAtZone && (distFromEma21Atr ?: 0.0) > vwapEmaSecondary)
            val idealZone = (!isShort && vwap.sigmaDeviation in -0.6..1.7) || (isShort && vwap.sigmaDeviation in -1.7..0.6)
            when {
                extAgainstTrend -> {
                    vwapOverextended = true
                    vwapNeg.add("Price stretched ${String.format(Locale.US, "%+.2fσ", vwap.sigmaDeviation)} from Session VWAP")
                    1
                }
                sideOk && idealZone -> {
                    vwapPos.add("Price aligned near Session VWAP (${String.format(Locale.US, "%+.2fσ", vwap.sigmaDeviation)})")
                    6
                }
                sideOk -> {
                    vwapPos.add("Price holds ${if (isShort) "below" else "above"} Session VWAP")
                    4
                }
                abs(vwap.sigmaDeviation) <= 0.75 -> {
                    vwapNeg.add("Price testing Session VWAP equilibrium")
                    3
                }
                else -> {
                    vwapNeg.add("Price trading on opposing side of Session VWAP (${String.format(Locale.US, "%+.2fσ", vwap.sigmaDeviation)})")
                    1
                }
            }
        }
        val vwapFactor = ScoreFactorBreakdown(
            factorName = "VWAP Alignment",
            score = vwapScore,
            maxScore = 6,
            weightPct = 6.0,
            positiveFactors = vwapPos,
            negativeFactors = vwapNeg,
            missingOrUnavailable = vwapMissing,
            summary = if (vwapMissing.isNotEmpty()) "VWAP unavailable (0 pts)" else "VWAP scored $vwapScore/6"
        )
        val locationScore = (fibScore + locScore + vwapScore).coerceIn(0, WEIGHT_LOCATION_MAX)

        // =========================================================================
        // CATEGORY 3: MOMENTUM, VOLATILITY, VOLUME & EXECUTION FRICTION (0..30 pts)
        // =========================================================================
        // Factor 3A: RSI & MACD Momentum Confirmation (max 10)
        val momPos = mutableListOf<String>()
        val momNeg = mutableListOf<String>()
        val rsiExhausted = if (!isShort) rsi >= 72.0 else rsi <= 28.0
        val isReversalOrRange = adaptiveStrategy == AdaptiveStrategyType.BULLISH_REVERSAL ||
            adaptiveStrategy == AdaptiveStrategyType.BEARISH_REVERSAL ||
            adaptiveStrategy == AdaptiveStrategyType.RANGE_MARKET
        val momentumAligned = if (!isShort) {
            if (isReversalOrRange) {
                macdHist > 0.0 && rsi in 26.0..68.0
            } else {
                macdHist > 0.0 && rsi in 42.0..70.0
            }
        } else {
            if (isReversalOrRange) {
                macdHist < 0.0 && rsi in 32.0..74.0
            } else {
                macdHist < 0.0 && rsi in 30.0..58.0
            }
        }
        val momIdeal = if (!isShort) macdHist > 0.0 && rsi in 46.0..66.0 else macdHist < 0.0 && rsi in 34.0..54.0
        val momScore = when {
            rsiExhausted -> {
                momNeg.add("RSI exhausted (${String.format(Locale.US, "%.1f", rsi)}) — chase risk elevated")
                1
            }
            momIdeal -> {
                momPos.add("MACD hist aligned & RSI healthy (${String.format(Locale.US, "%.1f", rsi)})")
                10
            }
            momentumAligned -> {
                momPos.add("MACD & RSI directionally aligned (${String.format(Locale.US, "%.1f", rsi)})")
                8
            }
            (!isShort && macdHist > 0.0) || (isShort && macdHist < 0.0) -> {
                momNeg.add("MACD aligned but RSI outside ideal zone (${String.format(Locale.US, "%.1f", rsi)})")
                4
            }
            else -> {
                momNeg.add("MACD momentum opposes setup or lacks follow-through")
                1
            }
        }
        val momFactor = ScoreFactorBreakdown(
            factorName = "RSI & MACD Momentum",
            score = momScore,
            maxScore = 10,
            weightPct = 10.0,
            positiveFactors = momPos,
            negativeFactors = momNeg,
            missingOrUnavailable = emptyList(),
            summary = "RSI ${String.format(Locale.US, "%.1f", rsi)} & MACD momentum $momScore/10"
        )

        // Factor 3B: ATR Volatility & Extension / Anti-Chase (max 7)
        val volAtrPos = mutableListOf<String>()
        val volAtrNeg = mutableListOf<String>()
        val volAtrMissing = mutableListOf<String>()
        val atrHealthy = atrPct in 0.10..5.0
        val hasStructuralBreakTrigger = breakoutAtZone || hasPaBreakoutOrRetest || hasAlignedSweep

        val emaChaseLimit = when {
            isExhaustedLifecycle && isTrendFollowingStrategy -> 1.35
            isMatureLifecycle && isTrendFollowingStrategy ->
                if (hasStructuralBreakTrigger && !rsiExhausted && !fibOverextended && !vwapOverextended) 2.75 else 1.85
            hasStructuralBreakTrigger && !rsiExhausted && !fibOverextended && !vwapOverextended -> 3.40
            else -> 2.15
        }
        val emaOverextended = distFromEma21Atr != null && distFromEma21Atr > emaChaseLimit
        val atrExtScore = run {
            var pts = 0
            if (atrHealthy) {
                pts += 3
                volAtrPos.add("ATR volatility healthy (${String.format(Locale.US, "%.2f", atrPct)}%)")
            } else {
                volAtrNeg.add("Abnormal ATR volatility (${String.format(Locale.US, "%.2f", atrPct)}%)")
            }
            if (distFromEma21Atr != null) {
                when {
                    distFromEma21Atr in -0.5..1.65 -> {
                        pts += 4
                        volAtrPos.add("Price near dynamic EMA21 entry (${String.format(Locale.US, "%.2f", distFromEma21Atr)}x ATR)")
                    }
                    distFromEma21Atr <= emaChaseLimit -> {
                        pts += 3
                        volAtrPos.add("Breakout distance controlled (${String.format(Locale.US, "%.2f", distFromEma21Atr)}x ATR from EMA21)")
                    }
                    else -> {
                        volAtrNeg.add("Chasing price ${String.format(Locale.US, "%.2f", distFromEma21Atr)}x ATR from EMA21")
                    }
                }
            } else {
                volAtrMissing.add("EMA 21 extension check")
            }
            if (isEarlyLifecycle && distFromEma21Atr != null && distFromEma21Atr in -0.5..1.35 && !emaOverextended && !rsiExhausted) {
                volAtrPos.add("Early trend stage (${lifecycleStage!!.label}) offers favorable entry asymmetry")
            }
            if (isExhaustedLifecycle && isTrendFollowingStrategy) {
                volAtrNeg.add("Late ${lifecycleStage!!.label} trend exhaustion — chasing continuation prohibited")
            }
            pts.coerceIn(0, 7)
        }
        val isChasingPrice = fibOverextended || vwapOverextended || emaOverextended || rsiExhausted
        val atrExtFactor = ScoreFactorBreakdown(
            factorName = "ATR Volatility & Extension",
            score = atrExtScore,
            maxScore = 7,
            weightPct = 7.0,
            positiveFactors = volAtrPos,
            negativeFactors = volAtrNeg,
            missingOrUnavailable = volAtrMissing,
            summary = "ATR ${String.format(Locale.US, "%.2f", atrPct)}% & extension $atrExtScore/7"
        )

        // Factor 3C: Volume & Failed Breakout / Trap Alignment (max 7)
        val volTrapPos = mutableListOf<String>()
        val volTrapNeg = mutableListOf<String>()
        val volTrapMissing = mutableListOf<String>()
        val recentTrap = failedBreakout?.latestEvent?.takeIf { it.ageBars <= 4 }
        val opposingTrap = when {
            failedBreakout == null -> false
            !isShort -> failedBreakout.hasActiveBullTrap ||
                (recentTrap != null && recentTrap.direction == FailedBreakoutDirection.BEARISH_FAILURE)
            else -> failedBreakout.hasActiveBearTrap ||
                (recentTrap != null && recentTrap.direction == FailedBreakoutDirection.BULLISH_FAILURE)
        }
        val confirmedOpposingTrap = opposingTrap && (
            recentTrap?.confirmationStatus == ConfirmationStatus.CONFIRMED ||
                recentTrap?.ageBars == 0
            )
        val alignedTrap = recentTrap != null && (
            (!isShort && recentTrap.direction == FailedBreakoutDirection.BULLISH_FAILURE) ||
                (isShort && recentTrap.direction == FailedBreakoutDirection.BEARISH_FAILURE)
            ) && recentTrap.confirmationStatus == ConfirmationStatus.CONFIRMED

        var activeTrapWarning: String? = null
        val volTrapScore = run {
            var pts = when {
                volumeRatio >= 1.50 -> {
                    volTrapPos.add("Strong volume surge (${String.format(Locale.US, "%.2f", volumeRatio)}x 20-SMA)")
                    5
                }
                volumeRatio >= 1.15 -> {
                    volTrapPos.add("Above-average volume (${String.format(Locale.US, "%.2f", volumeRatio)}x)")
                    4
                }
                volumeRatio >= 0.85 -> {
                    2
                }
                else -> {
                    volTrapNeg.add("Subdued relative volume (${String.format(Locale.US, "%.2f", volumeRatio)}x)")
                    0
                }
            }
            when {
                failedBreakout == null || failedBreakout.dataQuality == ModuleDataQuality.UNAVAILABLE -> {
                    volTrapMissing.add("Failed Breakout / Trap detector")
                }
                opposingTrap -> {
                    val trapLabel = recentTrap?.type?.label ?: if (!isShort) "Bull Trap" else "Bear Trap"
                    val warning = "$trapLabel active against ${if (isShort) "SHORT" else "LONG"} setup"
                    activeTrapWarning = warning
                    volTrapNeg.add(warning)
                    pts = 0
                }
                alignedTrap -> {
                    pts = (pts + 2).coerceAtMost(7)
                    volTrapPos.add("Aligned ${recentTrap.type.label} trap reclaim supports entry")
                }
                else -> {
                    pts = (pts + 1).coerceAtMost(7) // Clean: no active trap blocking
                }
            }
            pts.coerceIn(0, 7)
        }
        val volTrapFactor = ScoreFactorBreakdown(
            factorName = "Volume & Trap Filter",
            score = volTrapScore,
            maxScore = 7,
            weightPct = 7.0,
            positiveFactors = volTrapPos,
            negativeFactors = volTrapNeg,
            missingOrUnavailable = volTrapMissing,
            summary = "Volume ${String.format(Locale.US, "%.2f", volumeRatio)}x & trap filter $volTrapScore/7"
        )

        // Factor 3D: Order Flow, Spread & Slippage Friction (max 6) — NEVER positive when Order Flow missing
        val ofPos = mutableListOf<String>()
        val ofNeg = mutableListOf<String>()
        val ofMissing = mutableListOf<String>()
        val frictionPct = netTradePlan?.let {
            it.roundTripFeeAndSlippagePct + it.estimatedFundingCostPct
        } ?: (2.0 * takerFeeRatePct + 2.0 * slippagePct + estimatedFundingCostPct)
        val frictionPts = when {
            frictionPct <= 0.25 -> {
                ofPos.add("Low round-trip cost friction (${String.format(Locale.US, "%.2f", frictionPct)}%)")
                2
            }
            frictionPct <= 0.45 -> 1
            else -> {
                ofNeg.add("Elevated fee/slippage friction (${String.format(Locale.US, "%.2f", frictionPct)}%)")
                0
            }
        }
        val ofValid = orderFlow != null && (orderFlow.dataQuality == ModuleDataQuality.VALID || orderFlow.dataQuality == ModuleDataQuality.PARTIAL)
        val spreadPct = if (ofValid) orderFlow.spreadPct else null
        var wideSpreadBlocked = false
        var orderFlowOpposes = false
        val ofPts = if (!ofValid) {
            ofMissing.add("Live Order Flow & Bid/Ask Spread (${orderFlow?.dataQuality?.label ?: "Unavailable"})")
            0
        } else {
            val spreadOk = spreadPct == null || spreadPct <= 0.10
            if (spreadPct != null && spreadPct > 0.18) {
                wideSpreadBlocked = true
                ofNeg.add("Wide bid/ask spread (${String.format(Locale.US, "%.3f", spreadPct)}%)")
            } else if (spreadPct != null) {
                ofPos.add("Tight spread (${String.format(Locale.US, "%.3f", spreadPct)}%)")
            }
            val dirAligned = (!isShort && orderFlow.direction == ModuleDirection.BULLISH) ||
                (isShort && orderFlow.direction == ModuleDirection.BEARISH)
            val dirOpposes = (!isShort && orderFlow.direction == ModuleDirection.BEARISH) ||
                (isShort && orderFlow.direction == ModuleDirection.BULLISH)
            when {
                wideSpreadBlocked -> 0
                dirOpposes -> {
                    orderFlowOpposes = true
                    ofNeg.add("Live order flow opposes entry direction")
                    0
                }
                dirAligned && spreadOk -> {
                    ofPos.add("Live Futures order flow & tape aligned")
                    4
                }
                spreadOk -> {
                    2
                }
                else -> 1
            }
        }
        val ofFrictionScore = (frictionPts + ofPts).coerceIn(0, 6)
        val ofFactor = ScoreFactorBreakdown(
            factorName = "Order Flow & Execution Friction",
            score = ofFrictionScore,
            maxScore = 6,
            weightPct = 6.0,
            positiveFactors = ofPos,
            negativeFactors = ofNeg,
            missingOrUnavailable = ofMissing,
            summary = if (ofMissing.isNotEmpty()) {
                "Cost friction $frictionPts/2; live Order Flow missing (0/4)"
            } else {
                "Order flow & friction $ofFrictionScore/6"
            }
        )
        val confluenceScore = (momScore + atrExtScore + volTrapScore + ofFrictionScore)
            .coerceIn(0, WEIGHT_MOMENTUM_EXEC_MAX)

        // =========================================================================
        // CATEGORY 4: NET RISK/REWARD & STRUCTURAL OBSTACLES (0..20 pts)
        // =========================================================================
        val rrPos = mutableListOf<String>()
        val rrNeg = mutableListOf<String>()
        val rrMissing = mutableListOf<String>()
        val netRrTp2 = netTradePlan?.netRiskRewardTp2
        val rrPts = if (netTradePlan == null || netRrTp2 == null) {
            rrMissing.add("Net Risk-to-Reward Plan")
            0
        } else {
            when {
                netRrTp2 >= 2.2 && netTradePlan.netRiskRewardTp1 >= 1.15 -> {
                    rrPos.add("Strong net R:R (TP1 ${String.format(Locale.US, "%.2f", netTradePlan.netRiskRewardTp1)}R, TP2 ${String.format(Locale.US, "%.2f", netRrTp2)}R)")
                    12
                }
                netRrTp2 >= 1.8 -> {
                    rrPos.add("Favorable net R:R (TP2 ${String.format(Locale.US, "%.2f", netRrTp2)}R)")
                    10
                }
                netRrTp2 >= 1.45 -> {
                    rrPos.add("Acceptable net R:R (TP2 ${String.format(Locale.US, "%.2f", netRrTp2)}R)")
                    8
                }
                netRrTp2 >= 1.1 -> {
                    rrNeg.add("Tight net R:R (${String.format(Locale.US, "%.2f", netRrTp2)}R)")
                    4
                }
                else -> {
                    rrNeg.add("Poor net R:R after costs (${String.format(Locale.US, "%.2f", netRrTp2)}R)")
                    0
                }
            }
        }
        val rrFactor = ScoreFactorBreakdown(
            factorName = "Net Risk-to-Reward",
            score = rrPts,
            maxScore = 12,
            weightPct = 12.0,
            positiveFactors = rrPos,
            negativeFactors = rrNeg,
            missingOrUnavailable = rrMissing,
            summary = if (rrMissing.isNotEmpty()) "Trade plan unavailable" else "Net R:R scored $rrPts/12"
        )

        val obsPos = mutableListOf<String>()
        val obsNeg = mutableListOf<String>()
        val obsMissing = mutableListOf<String>()
        val obsPts = if (obstacleAssessment == null) {
            obsMissing.add("Structural Obstacle Assessment")
            0
        } else {
            when {
                !obstacleAssessment.passed -> {
                    obsNeg.add("Blocking ${obstacleAssessment.category.label}: ${obstacleAssessment.reason}")
                    0
                }
                obstacleAssessment.category == ObstacleCategory.NO_SIGNIFICANT_OBSTACLE -> {
                    obsPos.add("Clear structural runway before TP1/TP2")
                    8
                }
                obstacleAssessment.category == ObstacleCategory.WEAK_OBSTACLE -> {
                    obsPos.add("Minor structural obstacle cleared")
                    6
                }
                obstacleAssessment.category == ObstacleCategory.MODERATE_OBSTACLE -> {
                    obsPos.add("Moderate obstacle has adequate R:R runway")
                    4
                }
                else -> {
                    obsNeg.add("Distant strong S&R overhead")
                    2
                }
            }
        }
        val obsFactor = ScoreFactorBreakdown(
            factorName = "Structural Obstacle Clearance",
            score = obsPts,
            maxScore = 8,
            weightPct = 8.0,
            positiveFactors = obsPos,
            negativeFactors = obsNeg,
            missingOrUnavailable = obsMissing,
            summary = if (obsMissing.isNotEmpty()) "Obstacle assessment unavailable" else "Obstacle clearance $obsPts/8"
        )
        val riskRewardScore = (rrPts + obsPts).coerceIn(0, WEIGHT_RISK_MAX)

        val totalScore = (trendScore + locationScore + confluenceScore + riskRewardScore).coerceIn(0, 100)

        var unavailableMaxPoints = 0
        if (ema9Val == null || ema21Val == null || ema50Val == null) {
            unavailableMaxPoints += 13
        } else if (ema200Val == null) {
            unavailableMaxPoints += 3
        }
        if (msFactor.missingOrUnavailable.isNotEmpty()) unavailableMaxPoints += 12
        if (fibFactor.missingOrUnavailable.isNotEmpty()) unavailableMaxPoints += 10
        if (priceAction == null && smc == null) {
            unavailableMaxPoints += 9
        } else {
            if (smc == null) unavailableMaxPoints += 2
            if (priceAction == null) unavailableMaxPoints += 4
        }
        if (vwapFactor.missingOrUnavailable.isNotEmpty()) unavailableMaxPoints += 6
        if (volTrapFactor.missingOrUnavailable.isNotEmpty()) unavailableMaxPoints += 1
        if (ofFactor.missingOrUnavailable.isNotEmpty()) unavailableMaxPoints += 4
        if (rrFactor.missingOrUnavailable.isNotEmpty()) unavailableMaxPoints += 12
        if (obsFactor.missingOrUnavailable.isNotEmpty()) unavailableMaxPoints += 8

        val availableMaxPoints = (100 - unavailableMaxPoints).coerceAtLeast(1)
        val coreInputsPresent = netTradePlan != null &&
            (marketStructure != null || priceAction != null) &&
            ema21Val != null &&
            availableMaxPoints >= 65
        val effectiveQualityPct = if (coreInputsPresent && availableMaxPoints < 100) {
            ((totalScore * 100.0) / availableMaxPoints).toInt().coerceIn(0, 100)
        } else {
            totalScore
        }

        val qualityLabel = when {
            effectiveQualityPct >= 90 -> "Excellent"
            effectiveQualityPct >= 80 -> "Strong"
            effectiveQualityPct >= 70 -> "Moderate"
            effectiveQualityPct >= 50 -> "Weak"
            else -> "Poor"
        }

        val allPositive = emaPos + msPos + fibPos + locPos + vwapPos + momPos + volAtrPos + volTrapPos + ofPos + rrPos + obsPos
        val allNegative = emaNeg + msNeg + fibNeg + locNeg + vwapNeg + momNeg + volAtrNeg + volTrapNeg + ofNeg + rrNeg + obsNeg
        val allMissing = (emaMissing + msMissing + fibMissing + locMissing + vwapMissing + volAtrMissing + volTrapMissing + ofMissing + rrMissing + obsMissing).distinct()

        // Suggested Entry Zone (respecting Long vs Short geometry)
        val (zoneLower, zoneUpper) = computeSuggestedEntryZone(
            isShort = isShort,
            entryPrice = entryPrice,
            safeAtr = safeAtr,
            gp = gp,
            ema21 = ema21Val
        )

        // =========================================================================
        // TIMING STATE CLASSIFICATION (Adaptive MTF & 3-state Obstacle aware)
        // =========================================================================
        val obstacleReject = obstacleAssessment != null &&
            (obstacleAssessment.decision == ObstacleDecision.REJECT ||
                (!obstacleAssessment.passed && obstacleAssessment.decision != ObstacleDecision.WAIT))
        val obstacleWait = obstacleAssessment?.decision == ObstacleDecision.WAIT
        val poorRr = netTradePlan != null && netTradePlan.netRiskRewardTp2 < 1.15
        val volumeTooWeak = volumeRatio < 0.75

        val effectiveMtfOk = if (adaptiveStrategy != null) adaptiveMtfAllows else hasMtfConsensus
        val hardSafetyBlocked = adaptiveStrategy == null && !highAccuracyGatesPassed

        val exhaustedContinuationBlock = isTrendFollowingStrategy && isExhaustedLifecycle
        val timingState = when {
            !effectiveMtfOk || !coreInputsPresent || obstacleReject || wideSpreadBlocked || poorRr || confirmedOpposingTrap || hardSafetyBlocked -> {
                SmartEntryTimingState.NO_TRADE
            }
            !highAccuracyScorePassed && !obstacleWait -> {
                SmartEntryTimingState.NO_TRADE
            }
            totalScore < 50 -> SmartEntryTimingState.NO_TRADE
            exhaustedContinuationBlock -> if (isChasingPrice) SmartEntryTimingState.WAIT_PULLBACK else SmartEntryTimingState.NO_TRADE
            obstacleWait -> SmartEntryTimingState.WAIT_CONFIRMATION
            isChasingPrice -> SmartEntryTimingState.WAIT_PULLBACK
            opposingTrap || !momentumAligned || volumeTooWeak || orderFlowOpposes || effectiveQualityPct < minEntryQualityScore -> {
                SmartEntryTimingState.WAIT_CONFIRMATION
            }
            else -> SmartEntryTimingState.ENTER_NOW
        }

        val confirmationCondition = when (timingState) {
            SmartEntryTimingState.ENTER_NOW ->
                "All entry gates, structure, momentum, and location checks aligned for immediate execution."
            SmartEntryTimingState.WAIT_PULLBACK -> {
                val zoneText = if (zoneLower != null && zoneUpper != null) {
                    "${formatPrice(zoneLower)} – ${formatPrice(zoneUpper)}"
                } else {
                    "dynamic EMA21/S&R support"
                }
                if (!isShort) {
                    "Price is overextended (${allNegative.firstOrNull() ?: "stretched"}). Wait for pullback into $zoneText."
                } else {
                    "Price is overextended lower. Wait for bounce into supply/retracement zone $zoneText."
                }
            }
            SmartEntryTimingState.WAIT_CONFIRMATION -> when {
                obstacleWait -> obstacleAssessment?.reason
                    ?: "Wait for breakout close through opposing structural level or pullback restoring Net R:R."
                opposingTrap -> "Opposing trap detected ($activeTrapWarning). Wait for clean structural reclaim before entry."
                orderFlowOpposes -> "Wait for live Futures order flow & executed delta to align with trade direction."
                !momentumAligned -> "Wait for MACD histogram & RSI momentum confirmation on a closed ${timeframe.label} bar."
                volumeTooWeak -> "Wait for volume expansion (>= 0.85x SMA20) on a confirming ${timeframe.label} candle."
                else -> "Setup location is valid ($totalScore/$availableMaxPoints available • $effectiveQualityPct% < $minEntryQualityScore% min). Wait for additional confirmation."
            }
            SmartEntryTimingState.NO_TRADE -> {
                allNegative.firstOrNull()
                    ?: "Adaptive confirmation or risk parameters not satisfied."
            }
        }

        val invalidationPrice = if (!isShort) {
            listOfNotNull(
                netTradePlan?.stopLoss,
                marketStructure?.lastSwingLow,
                gp?.lowerPrice?.minus(safeAtr * 0.4)
            ).maxOrNull() ?: (entryPrice - 2.0 * safeAtr)
        } else {
            listOfNotNull(
                netTradePlan?.stopLoss,
                marketStructure?.lastSwingHigh,
                gp?.upperPrice?.plus(safeAtr * 0.4)
            ).minOrNull() ?: (entryPrice + 2.0 * safeAtr)
        }

        val invalidationReason = if (!isShort) {
            "Closed ${timeframe.label} candle below ${formatPrice(invalidationPrice)} invalidates bullish entry setup."
        } else {
            "Closed ${timeframe.label} candle above ${formatPrice(invalidationPrice)} invalidates bearish entry setup."
        }

        val expiryMillis = nowMillis + timeframe.durationMillis * 3L

        val categoryBreakdowns = listOf(
            ScoreCategoryBreakdown(
                categoryName = "Trend & Structure",
                score = trendScore,
                maxScore = WEIGHT_TREND_MAX,
                factors = listOf(emaFactor, msFactor),
                explanation = "Evaluates EMA 9/21/50/200 stack alignment and causal BOS/CHoCH swing structure."
            ),
            ScoreCategoryBreakdown(
                categoryName = "Location, Fib & VWAP",
                score = locationScore,
                maxScore = WEIGHT_LOCATION_MAX,
                factors = listOf(fibFactor, locFactor, vwapFactor),
                explanation = "Measures Fibonacci Golden Pocket proximity, S&R/SMC zones, and Session VWAP positioning."
            ),
            ScoreCategoryBreakdown(
                categoryName = "Momentum, Vol & Microstructure",
                score = confluenceScore,
                maxScore = WEIGHT_MOMENTUM_EXEC_MAX,
                factors = listOf(momFactor, atrExtFactor, volTrapFactor, ofFactor),
                explanation = "Assesses RSI/MACD momentum, ATR extension anti-chase, trap/volume filters, and spread/order-flow friction."
            ),
            ScoreCategoryBreakdown(
                categoryName = "Risk, Reward & Obstacles",
                score = riskRewardScore,
                maxScore = WEIGHT_RISK_MAX,
                factors = listOf(rrFactor, obsFactor),
                explanation = "Checks post-cost net Risk-to-Reward ratio and opposing structural obstacle clearance."
            )
        )

        val summary = buildString {
            append("$cleanSymbol ${timeframe.label} Timing: ${timingState.label} ($totalScore/100 • $qualityLabel). ")
            append(confirmationCondition)
        }

        return SmartEntryTimingAnalysis(
            timeframe = timeframe,
            timingState = timingState,
            entryQualityScore = totalScore,
            qualityRatingLabel = qualityLabel,
            trendScore = trendScore,
            marketStructureScore = locationScore,
            confluenceScore = confluenceScore,
            riskRewardScore = riskRewardScore,
            suggestedEntryZoneLower = zoneLower,
            suggestedEntryZoneUpper = zoneUpper,
            confirmationCondition = confirmationCondition,
            invalidationPrice = invalidationPrice,
            invalidationReason = invalidationReason,
            setupExpiryMillis = expiryMillis,
            categoryBreakdowns = categoryBreakdowns,
            positiveFactors = allPositive,
            negativeFactors = allNegative,
            missingFactors = allMissing,
            summary = summary,
            isOverextended = isChasingPrice,
            isBreakoutAtZone = breakoutAtZone,
            distanceFromEma21Atr = distFromEma21Atr,
            atrPct = atrPct,
            spreadPct = spreadPct,
            roundTripFrictionPct = frictionPct,
            activeTrapWarning = activeTrapWarning
        )
    }

    private fun computeSuggestedEntryZone(
        isShort: Boolean,
        entryPrice: Double,
        safeAtr: Double,
        gp: com.example.model.FibGoldenPocket?,
        ema21: Double?
    ): Pair<Double?, Double?> {
        if (gp != null && gp.lowerPrice > 0.0 && gp.upperPrice >= gp.lowerPrice && gp.distanceAtr <= 2.8) {
            return gp.lowerPrice to gp.upperPrice
        }
        val anchor = ema21?.takeIf { abs(entryPrice - it) <= safeAtr * 2.5 } ?: entryPrice
        val lower = if (!isShort) min(anchor, entryPrice) - safeAtr * 0.25 else anchor - safeAtr * 0.15
        val upper = if (!isShort) anchor + safeAtr * 0.15 else max(anchor, entryPrice) + safeAtr * 0.25
        return min(lower, upper).coerceAtLeast(entryPrice * 0.1) to max(lower, upper)
    }
}
