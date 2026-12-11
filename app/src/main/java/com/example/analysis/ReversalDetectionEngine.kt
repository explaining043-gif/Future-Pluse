package com.example.analysis

import com.example.model.Candle
import com.example.model.ConfirmationStatus
import com.example.model.ExhaustionFactor
import com.example.model.FailedBreakoutAnalysis
import com.example.model.FibLevelKind
import com.example.model.FibPriceInteraction
import com.example.model.FibSwingDirection
import com.example.model.FibonacciAnalysis
import com.example.model.LiquidityAnalysis
import com.example.model.MarketStructureAnalysis
import com.example.model.MarketStructureState
import com.example.model.ModuleDataQuality
import com.example.model.ModuleDirection
import com.example.model.PersistedReversalStateRecord
import com.example.model.PriceActionSetup
import com.example.model.ReversalDirection
import com.example.model.ReversalGuidance
import com.example.model.ReversalLifecycleState
import com.example.model.ReversalRiskLevel
import com.example.model.Timeframe
import com.example.model.TimeframeTrendStatus
import com.example.model.TrendReversalAnalysis
import com.example.model.VwapAnalysis
import com.example.ui.components.formatPrice
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * Strictly causal Advanced Reversal Detection Engine (Step 4).
 *
 * Evaluates all 12 multi-indicator dimensions up to [evalIndex] using only confirmed closed candles:
 * 1. Market structure CHoCH / BOS
 * 2. Confirmed swing highs & lows (rejection / LH / HL failure)
 * 3. RSI divergence & overbought/oversold turn exhaustion
 * 4. MACD histogram climax / shift
 * 5. Liquidity sweep traps (BSL / SSL confirmed & unconfirmed)
 * 6. Failed breakouts / bull & bear traps
 * 7. Fibonacci extension / Golden Pocket rejection
 * 8. EMA 9/21/50/200 ribbon cross / failure
 * 9. Volume climax & exhaustion anomaly
 * 10. VWAP sigma stretch & cross / slope shift
 * 11. ATR / volatility spike reversal bar
 * 12. Higher-timeframe MTF disagreement
 *
 * Safety & Anti-Noise Guarantees:
 * - Single-indicator triggers NEVER confirm reversal (requires >= 3 aligned indicators incl. structure/trap, or >= 4 strong confluence).
 * - Correct directionality: Bearish Reversal (bullish trend exhaustion) threatens LONG setups;
 *   Bullish Reversal (bearish trend exhaustion) threatens SHORT setups.
 * - Active trades NEVER auto-close, auto-reverse, or auto-modify SL/TP (advisory warning only).
 */
object ReversalDetectionEngine {

    fun analyze(
        symbol: String,
        timeframe: Timeframe,
        candles: List<Candle>,
        rsi: Double,
        prevRsi: Double,
        macdHist: Double,
        prevMacdHist: Double,
        volumeRatio: Double,
        marketStructure: MarketStructureAnalysis?,
        failedBreakout: FailedBreakoutAnalysis?,
        currentSetupIsShort: Boolean? = null,
        evalIndex: Int = candles.lastIndex,
        atr: Double? = null,
        liquidity: LiquidityAnalysis? = null,
        fibonacci: FibonacciAnalysis? = null,
        vwap: VwapAnalysis? = null,
        entryStatus: TimeframeTrendStatus? = null,
        priceAction: PriceActionSetup? = null,
        mtfStatuses: Map<Timeframe, TimeframeTrendStatus> = emptyMap(),
        rsiDivergence: Int = 0,
        previousState: PersistedReversalStateRecord? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): TrendReversalAnalysis {
        val cleanSymbol = symbol.trim().uppercase()
        if (candles.isEmpty() || evalIndex < 19 || evalIndex > candles.lastIndex) {
            return TrendReversalAnalysis(
                timeframe = timeframe,
                isBullishExhaustion = false,
                isBearishExhaustion = false,
                reversalRiskScore = 0,
                riskLevel = ReversalRiskLevel.LOW,
                confirmedReversal = false,
                invalidationTriggered = false,
                invalidationReason = null,
                exhaustionFactors = emptyList(),
                opposingConfirmationReady = false,
                summary = "Insufficient closed-candle history for reversal analysis.",
                symbol = cleanSymbol,
                lifecycleState = ReversalLifecycleState.NORMAL,
                reversalDirection = ReversalDirection.NONE,
                bullishReversalScore = 0,
                bearishReversalScore = 0,
                supportingEvidence = emptyList(),
                conflictingFactors = emptyList(),
                missingIndicators = listOf("Closed Candles (<20)"),
                confirmationTimeframe = timeframe,
                invalidationPrice = null,
                invalidationCondition = null,
                evaluatedAtCandleMillis = candles.getOrNull(evalIndex.coerceIn(0, (candles.size - 1).coerceAtLeast(0)))?.closeTime ?: 0L,
                evaluatedAtMillis = nowMillis,
                dataQuality = ModuleDataQuality.UNAVAILABLE
            )
        }

        val lastCandle = candles[evalIndex]
        val prevCandle = candles[(evalIndex - 1).coerceAtLeast(0)]
        val candleTime = lastCandle.closeTime
        val causalSlice = if (evalIndex == candles.lastIndex) candles else candles.subList(0, evalIndex + 1)

        // Reuse SharedIndicatorEngine causally up to evalIndex only when caller did not pass precomputed entryStatus / atr
        val computedSeries = if (entryStatus == null || atr == null) {
            SharedIndicatorEngine.getOrCompute(cleanSymbol, timeframe, causalSlice, includeAdx = false).series
        } else null

        val ema9 = entryStatus?.ema9 ?: computedSeries?.ema9?.getOrNull(causalSlice.lastIndex)
        val ema21 = entryStatus?.ema21 ?: computedSeries?.ema21?.getOrNull(causalSlice.lastIndex)
        val ema50 = entryStatus?.ema50 ?: computedSeries?.ema50?.getOrNull(causalSlice.lastIndex)
        val ema200 = entryStatus?.ema200 ?: computedSeries?.ema200?.getOrNull(causalSlice.lastIndex)
        val resolvedAtr = (atr ?: entryStatus?.atr14 ?: computedSeries?.atr14?.getOrNull(causalSlice.lastIndex) ?: 0.0)
            .coerceAtLeast(lastCandle.close * 0.001)

        val factors = mutableListOf<ExhaustionFactor>()
        val missingIndicators = mutableListOf<String>()
        val bullishContinuationNotes = mutableListOf<String>()
        val bearishContinuationNotes = mutableListOf<String>()

        var bearishRevRaw = 0 // Uptrend exhausting -> Bearish reversal (hurts LONG)
        var bullishRevRaw = 0 // Downtrend exhausting -> Bullish reversal (hurts SHORT)
        var bearishCount = 0
        var bullishCount = 0
        var bearishHasStructuralOrTrap = false
        var bullishHasStructuralOrTrap = false
        var bearishHasEmaRibbonBreak = false
        var bullishHasEmaRibbonBreak = false
        var bearishHasHtfDisagreement = false
        var bullishHasHtfDisagreement = false

        // 1. Market Structure CHoCH / BOS
        if (marketStructure == null) {
            missingIndicators += "Market Structure (CHoCH/BOS)"
        } else {
            val latestChoch = marketStructure.latestChoch
            val latestBos = marketStructure.latestBos
            val recentBearishChoch = latestChoch != null && latestChoch.type.isBearish && latestChoch.ageBars <= 4
            val recentBullishChoch = latestChoch != null && latestChoch.type.isBullish && latestChoch.ageBars <= 4
            val recentBearishBos = latestBos != null && latestBos.type.isBearish && latestBos.ageBars <= 3 &&
                marketStructure.internalState == MarketStructureState.DOWNTREND_LH_LL
            val recentBullishBos = latestBos != null && latestBos.type.isBullish && latestBos.ageBars <= 3 &&
                marketStructure.internalState == MarketStructureState.UPTREND_HH_HL

            if (recentBearishChoch) {
                bearishRevRaw += 18
                bearishCount++
                bearishHasStructuralOrTrap = true
                factors += ExhaustionFactor(
                    factorName = "Bearish CHoCH Structure Shift",
                    weightPct = 0.18,
                    isTriggered = true,
                    description = "Bearish CHoCH @ ${formatPrice(latestChoch!!.brokenLevel)} (${latestChoch.ageBars}b ago).",
                    direction = ReversalDirection.BEARISH_REVERSAL,
                    isStructuralOrTrapTrigger = true,
                    category = "Structure"
                )
            } else if (recentBearishBos) {
                bearishRevRaw += 14
                bearishCount++
                bearishHasStructuralOrTrap = true
                factors += ExhaustionFactor(
                    factorName = "Bearish BOS Breakdown",
                    weightPct = 0.14,
                    isTriggered = true,
                    description = "Bearish BOS @ ${formatPrice(latestBos!!.brokenLevel)} (${latestBos.ageBars}b ago).",
                    direction = ReversalDirection.BEARISH_REVERSAL,
                    isStructuralOrTrapTrigger = true,
                    category = "Structure"
                )
            }

            if (recentBullishChoch) {
                bullishRevRaw += 18
                bullishCount++
                bullishHasStructuralOrTrap = true
                factors += ExhaustionFactor(
                    factorName = "Bullish CHoCH Structure Shift",
                    weightPct = 0.18,
                    isTriggered = true,
                    description = "Bullish CHoCH @ ${formatPrice(latestChoch!!.brokenLevel)} (${latestChoch.ageBars}b ago).",
                    direction = ReversalDirection.BULLISH_REVERSAL,
                    isStructuralOrTrapTrigger = true,
                    category = "Structure"
                )
            } else if (recentBullishBos) {
                bullishRevRaw += 14
                bullishCount++
                bullishHasStructuralOrTrap = true
                factors += ExhaustionFactor(
                    factorName = "Bullish BOS Breakout",
                    weightPct = 0.14,
                    isTriggered = true,
                    description = "Bullish BOS @ ${formatPrice(latestBos!!.brokenLevel)} (${latestBos.ageBars}b ago).",
                    direction = ReversalDirection.BULLISH_REVERSAL,
                    isStructuralOrTrapTrigger = true,
                    category = "Structure"
                )
            }

            if (marketStructure.state == MarketStructureState.UPTREND_HH_HL && !recentBearishChoch && !recentBearishBos) {
                bullishContinuationNotes += "Bullish HH/HL market structure remains intact"
            }
            if (marketStructure.state == MarketStructureState.DOWNTREND_LH_LL && !recentBullishChoch && !recentBullishBos) {
                bearishContinuationNotes += "Bearish LH/LL market structure remains intact"
            }
        }

        // 2. Confirmed Swing Highs & Lows rejection / LH / HL failure
        val swingHigh = marketStructure?.lastSwingHigh ?: priceAction?.swingHighs?.maxOrNull()
        val swingLow = marketStructure?.lastSwingLow ?: priceAction?.swingLows?.minOrNull()
        if (swingHigh == null && swingLow == null) {
            missingIndicators += "Confirmed Swing Highs/Lows"
        } else {
            val upperWick = (lastCandle.high - max(lastCandle.open, lastCandle.close)).coerceAtLeast(0.0)
            val lowerWick = (minOf(lastCandle.open, lastCandle.close) - lastCandle.low).coerceAtLeast(0.0)
            if (swingHigh != null &&
                lastCandle.high >= swingHigh - resolvedAtr * 0.25 &&
                lastCandle.close < swingHigh &&
                (!lastCandle.isBullish || upperWick > abs(lastCandle.close - lastCandle.open) * 1.1)
            ) {
                bearishRevRaw += 9
                bearishCount++
                factors += ExhaustionFactor(
                    factorName = "Swing High Rejection",
                    weightPct = 0.09,
                    isTriggered = true,
                    description = "Rejected confirmed swing high ${formatPrice(swingHigh)} with close at ${formatPrice(lastCandle.close)}.",
                    direction = ReversalDirection.BEARISH_REVERSAL,
                    category = "Swing Structure"
                )
            }
            if (swingLow != null &&
                lastCandle.low <= swingLow + resolvedAtr * 0.25 &&
                lastCandle.close > swingLow &&
                (lastCandle.isBullish || lowerWick > abs(lastCandle.close - lastCandle.open) * 1.1)
            ) {
                bullishRevRaw += 9
                bullishCount++
                factors += ExhaustionFactor(
                    factorName = "Swing Low Reclaim Bounce",
                    weightPct = 0.09,
                    isTriggered = true,
                    description = "Reclaimed confirmed swing low ${formatPrice(swingLow)} with close at ${formatPrice(lastCandle.close)}.",
                    direction = ReversalDirection.BULLISH_REVERSAL,
                    category = "Swing Structure"
                )
            }
        }

        // 3. RSI Divergence & Overbought / Oversold Turn Exhaustion
        val rsiOverboughtTurn = rsi >= 72.0 || (prevRsi >= 70.0 && rsi < prevRsi)
        val rsiOversoldTurn = rsi <= 28.0 || (prevRsi <= 30.0 && rsi > prevRsi)
        val bearishRsiDiv = rsiDivergence < 0
        val bullishRsiDiv = rsiDivergence > 0
        if (rsiOverboughtTurn || bearishRsiDiv) {
            val pts = when {
                rsiOverboughtTurn && bearishRsiDiv -> 15
                bearishRsiDiv -> 12
                else -> 11
            }
            bearishRevRaw += pts
            bearishCount++
            factors += ExhaustionFactor(
                factorName = if (bearishRsiDiv) "Bearish RSI Divergence & Overbought" else "RSI Overbought Exhaustion",
                weightPct = pts / 100.0,
                isTriggered = true,
                description = "RSI ${String.format(Locale.US, "%.1f", rsi)} (prev ${String.format(Locale.US, "%.1f", prevRsi)})${if (bearishRsiDiv) " with bearish divergence" else ""}.",
                direction = ReversalDirection.BEARISH_REVERSAL,
                category = "Momentum"
            )
        } else if (rsi in 50.0..66.0) {
            bullishContinuationNotes += "RSI (${String.format(Locale.US, "%.1f", rsi)}) healthy in bullish zone"
        }

        if (rsiOversoldTurn || bullishRsiDiv) {
            val pts = when {
                rsiOversoldTurn && bullishRsiDiv -> 15
                bullishRsiDiv -> 12
                else -> 11
            }
            bullishRevRaw += pts
            bullishCount++
            factors += ExhaustionFactor(
                factorName = if (bullishRsiDiv) "Bullish RSI Divergence & Oversold" else "RSI Oversold Exhaustion",
                weightPct = pts / 100.0,
                isTriggered = true,
                description = "RSI ${String.format(Locale.US, "%.1f", rsi)} (prev ${String.format(Locale.US, "%.1f", prevRsi)})${if (bullishRsiDiv) " with bullish divergence" else ""}.",
                direction = ReversalDirection.BULLISH_REVERSAL,
                category = "Momentum"
            )
        } else if (rsi in 34.0..50.0) {
            bearishContinuationNotes += "RSI (${String.format(Locale.US, "%.1f", rsi)}) healthy in bearish zone"
        }

        // 4. MACD Histogram Climax / Cross Shift
        val macdBearishShift = prevMacdHist > 0.0 && macdHist < prevMacdHist
        val macdBullishShift = prevMacdHist < 0.0 && macdHist > prevMacdHist
        if (macdBearishShift) {
            val crossedNeg = macdHist <= 0.0
            val pts = if (crossedNeg) 11 else 8
            bearishRevRaw += pts
            bearishCount++
            factors += ExhaustionFactor(
                factorName = if (crossedNeg) "MACD Bearish Cross Shift" else "MACD Histogram Peak Contraction",
                weightPct = pts / 100.0,
                isTriggered = true,
                description = "MACD histogram contracting (${String.format(Locale.US, "%.4f", prevMacdHist)} -> ${String.format(Locale.US, "%.4f", macdHist)}).",
                direction = ReversalDirection.BEARISH_REVERSAL,
                category = "Momentum"
            )
        } else if (macdHist > 0.0 && macdHist >= prevMacdHist) {
            bullishContinuationNotes += "MACD histogram expanding positively"
        }

        if (macdBullishShift) {
            val crossedPos = macdHist >= 0.0
            val pts = if (crossedPos) 11 else 8
            bullishRevRaw += pts
            bullishCount++
            factors += ExhaustionFactor(
                factorName = if (crossedPos) "MACD Bullish Cross Shift" else "MACD Histogram Trough Recovery",
                weightPct = pts / 100.0,
                isTriggered = true,
                description = "MACD histogram expanding upward (${String.format(Locale.US, "%.4f", prevMacdHist)} -> ${String.format(Locale.US, "%.4f", macdHist)}).",
                direction = ReversalDirection.BULLISH_REVERSAL,
                category = "Momentum"
            )
        } else if (macdHist < 0.0 && macdHist <= prevMacdHist) {
            bearishContinuationNotes += "MACD histogram expanding negatively"
        }

        // 5. Liquidity Sweep Traps
        if (liquidity == null) {
            missingIndicators += "Liquidity Sweeps"
        } else {
            val sweep = liquidity.latestSweep
            if (sweep != null && sweep.sweepBarAge <= 4) {
                if (!sweep.isBullishReclaim) {
                    val pts = if (sweep.confirmedByClose) 16 else 8
                    bearishRevRaw += pts
                    bearishCount++
                    if (sweep.confirmedByClose) bearishHasStructuralOrTrap = true
                    factors += ExhaustionFactor(
                        factorName = if (sweep.confirmedByClose) "Confirmed Bearish BSL Sweep" else "Unconfirmed Upper Liquidity Sweep",
                        weightPct = pts / 100.0,
                        isTriggered = true,
                        description = "${sweep.poolType.label} swept @ ${formatPrice(sweep.levelPrice)} (${sweep.sweepBarAge}b ago, ${String.format(Locale.US, "%.2f", sweep.wickDepthAtr)}x ATR).",
                        direction = ReversalDirection.BEARISH_REVERSAL,
                        isStructuralOrTrapTrigger = sweep.confirmedByClose,
                        category = "Liquidity"
                    )
                } else {
                    val pts = if (sweep.confirmedByClose) 16 else 8
                    bullishRevRaw += pts
                    bullishCount++
                    if (sweep.confirmedByClose) bullishHasStructuralOrTrap = true
                    factors += ExhaustionFactor(
                        factorName = if (sweep.confirmedByClose) "Confirmed Bullish SSL Reclaim" else "Unconfirmed Lower Liquidity Sweep",
                        weightPct = pts / 100.0,
                        isTriggered = true,
                        description = "${sweep.poolType.label} reclaimed @ ${formatPrice(sweep.levelPrice)} (${sweep.sweepBarAge}b ago, ${String.format(Locale.US, "%.2f", sweep.wickDepthAtr)}x ATR).",
                        direction = ReversalDirection.BULLISH_REVERSAL,
                        isStructuralOrTrapTrigger = sweep.confirmedByClose,
                        category = "Liquidity"
                    )
                }
            }
        }

        // 6. Failed Breakouts / Traps
        if (failedBreakout == null || failedBreakout.dataQuality == ModuleDataQuality.UNAVAILABLE) {
            missingIndicators += "Failed Breakout Detector"
        } else {
            val latestFb = failedBreakout.latestEvent
            val hasBullTrap = failedBreakout.hasActiveBullTrap ||
                (latestFb != null && latestFb.ageBars <= 4 && latestFb.isResistanceBreakoutFailure && latestFb.confirmationStatus == ConfirmationStatus.CONFIRMED)
            val hasBearTrap = failedBreakout.hasActiveBearTrap ||
                (latestFb != null && latestFb.ageBars <= 4 && latestFb.isSupportBreakdownFailure && latestFb.confirmationStatus == ConfirmationStatus.CONFIRMED)

            if (hasBullTrap) {
                bearishRevRaw += 16
                bearishCount++
                bearishHasStructuralOrTrap = true
                factors += ExhaustionFactor(
                    factorName = "Failed Breakout / Bull Trap",
                    weightPct = 0.16,
                    isTriggered = true,
                    description = latestFb?.reason ?: "Confirmed failed resistance breakout (bull trap).",
                    direction = ReversalDirection.BEARISH_REVERSAL,
                    isStructuralOrTrapTrigger = true,
                    category = "Trap"
                )
            }
            if (hasBearTrap) {
                bullishRevRaw += 16
                bullishCount++
                bullishHasStructuralOrTrap = true
                factors += ExhaustionFactor(
                    factorName = "Failed Breakdown / Bear Trap",
                    weightPct = 0.16,
                    isTriggered = true,
                    description = latestFb?.reason ?: "Confirmed failed support breakdown (bear trap).",
                    direction = ReversalDirection.BULLISH_REVERSAL,
                    isStructuralOrTrapTrigger = true,
                    category = "Trap"
                )
            }
        }

        // 7. Fibonacci Extension & Golden Pocket Rejection
        if (fibonacci == null || fibonacci.dataQuality == ModuleDataQuality.UNAVAILABLE) {
            missingIndicators += "Fibonacci Analysis"
        } else {
            val extReject = fibonacci.extensionLevels.firstOrNull {
                it.kind == FibLevelKind.EXTENSION &&
                    (it.interaction == FibPriceInteraction.REJECTING || it.interaction == FibPriceInteraction.TOUCHING)
            }
            val gp = fibonacci.goldenPocket
            val gpReject = gp != null && gp.interaction == FibPriceInteraction.REJECTING

            if ((fibonacci.direction == FibSwingDirection.BULLISH && extReject != null) ||
                (fibonacci.direction == FibSwingDirection.BEARISH && gpReject)
            ) {
                val lvlDesc = extReject?.let { "${it.label} (${formatPrice(it.price)})" }
                    ?: "Golden Pocket (${formatPrice(gp!!.lowerPrice)}–${formatPrice(gp.upperPrice)})"
                bearishRevRaw += 9
                bearishCount++
                factors += ExhaustionFactor(
                    factorName = "Fibonacci Bearish Rejection",
                    weightPct = 0.09,
                    isTriggered = true,
                    description = "Price rejecting bearish resistance at Fib $lvlDesc.",
                    direction = ReversalDirection.BEARISH_REVERSAL,
                    category = "Fibonacci"
                )
            }
            if ((fibonacci.direction == FibSwingDirection.BEARISH && extReject != null) ||
                (fibonacci.direction == FibSwingDirection.BULLISH && gpReject)
            ) {
                val lvlDesc = extReject?.let { "${it.label} (${formatPrice(it.price)})" }
                    ?: "Golden Pocket (${formatPrice(gp!!.lowerPrice)}–${formatPrice(gp.upperPrice)})"
                bullishRevRaw += 9
                bullishCount++
                factors += ExhaustionFactor(
                    factorName = "Fibonacci Bullish Bounce/Rejection",
                    weightPct = 0.09,
                    isTriggered = true,
                    description = "Price reacting bullishly off Fib $lvlDesc.",
                    direction = ReversalDirection.BULLISH_REVERSAL,
                    category = "Fibonacci"
                )
            }
        }

        // 8. EMA 9/21/50/200 Ribbon Shift / Failure
        if (ema9 == null || ema21 == null || ema50 == null) {
            missingIndicators += "EMA Ribbon (9/21/50)"
        } else {
            val bearishEmaBreak = lastCandle.close < ema21 &&
                (ema9 < ema21 || prevCandle.close >= ema21)
            val bullishEmaBreak = lastCandle.close > ema21 &&
                (ema9 > ema21 || prevCandle.close <= ema21)

            if (bearishEmaBreak) {
                val broke50 = lastCandle.close < ema50
                val pts = if (broke50 && ema9 < ema21) 11 else 8
                bearishRevRaw += pts
                bearishCount++
                bearishHasEmaRibbonBreak = true
                factors += ExhaustionFactor(
                    factorName = "Bearish EMA Ribbon Breakdown",
                    weightPct = pts / 100.0,
                    isTriggered = true,
                    description = "Close ${formatPrice(lastCandle.close)} broke below EMA21 ${formatPrice(ema21)}${if (broke50) " & EMA50" else ""}.",
                    direction = ReversalDirection.BEARISH_REVERSAL,
                    category = "Trend Ribbon"
                )
            } else if (lastCandle.close > ema21 && ema9 > ema21 && ema21 > ema50 && (ema200 == null || lastCandle.close > ema200)) {
                bullishContinuationNotes += "EMA 9/21/50${if (ema200 != null) "/200" else ""} bullish ribbon aligned"
            }

            if (bullishEmaBreak) {
                val broke50 = lastCandle.close > ema50
                val pts = if (broke50 && ema9 > ema21) 11 else 8
                bullishRevRaw += pts
                bullishCount++
                bullishHasEmaRibbonBreak = true
                factors += ExhaustionFactor(
                    factorName = "Bullish EMA Ribbon Reclaim",
                    weightPct = pts / 100.0,
                    isTriggered = true,
                    description = "Close ${formatPrice(lastCandle.close)} reclaimed above EMA21 ${formatPrice(ema21)}${if (broke50) " & EMA50" else ""}.",
                    direction = ReversalDirection.BULLISH_REVERSAL,
                    category = "Trend Ribbon"
                )
            } else if (lastCandle.close < ema21 && ema9 < ema21 && ema21 < ema50 && (ema200 == null || lastCandle.close < ema200)) {
                bearishContinuationNotes += "EMA 9/21/50${if (ema200 != null) "/200" else ""} bearish ribbon aligned"
            }
        }

        // 9. Volume Climax Anomaly
        if (volumeRatio >= 2.0) {
            val upperWick = (lastCandle.high - max(lastCandle.open, lastCandle.close)).coerceAtLeast(0.0)
            val lowerWick = (minOf(lastCandle.open, lastCandle.close) - lastCandle.low).coerceAtLeast(0.0)
            val body = abs(lastCandle.close - lastCandle.open).coerceAtLeast(1e-9)

            val bearishClimax = !lastCandle.isBullish && prevCandle.isBullish ||
                (lastCandle.isBullish && (upperWick > body * 1.1 || rsi >= 70.0))
            val bullishClimax = (lastCandle.isBullish && !prevCandle.isBullish) ||
                (!lastCandle.isBullish && (lowerWick > body * 1.1 || rsi <= 30.0))

            if (bearishClimax) {
                bearishRevRaw += 9
                bearishCount++
                factors += ExhaustionFactor(
                    factorName = "Bearish Volume Climax",
                    weightPct = 0.09,
                    isTriggered = true,
                    description = "High volume anomaly (${String.format(Locale.US, "%.2f", volumeRatio)}x SMA) showing buying exhaustion/supply.",
                    direction = ReversalDirection.BEARISH_REVERSAL,
                    category = "Volume"
                )
            }
            if (bullishClimax) {
                bullishRevRaw += 9
                bullishCount++
                factors += ExhaustionFactor(
                    factorName = "Bullish Volume Climax",
                    weightPct = 0.09,
                    isTriggered = true,
                    description = "High volume anomaly (${String.format(Locale.US, "%.2f", volumeRatio)}x SMA) showing selling climax/demand.",
                    direction = ReversalDirection.BULLISH_REVERSAL,
                    category = "Volume"
                )
            }
        }

        // 10. VWAP Cross / Sigma Stretch
        if (vwap == null || vwap.dataQuality == ModuleDataQuality.UNAVAILABLE) {
            missingIndicators += "VWAP Stretch / Cross"
        } else {
            val bearishVwapReject = (vwap.sigmaDeviation >= 1.8 && (!lastCandle.isBullish || vwap.vwapSlopeDown)) ||
                (prevCandle.close >= vwap.sessionVwap && lastCandle.close < vwap.sessionVwap)
            val bullishVwapReclaim = (vwap.sigmaDeviation <= -1.8 && (lastCandle.isBullish || vwap.vwapSlopeUp)) ||
                (prevCandle.close <= vwap.sessionVwap && lastCandle.close > vwap.sessionVwap)

            if (bearishVwapReject) {
                bearishRevRaw += 9
                bearishCount++
                factors += ExhaustionFactor(
                    factorName = "VWAP Sigma Stretch / Bearish Cross",
                    weightPct = 0.09,
                    isTriggered = true,
                    description = "VWAP ${String.format(Locale.US, "%+.2fσ", vwap.sigmaDeviation)} (${formatPrice(vwap.sessionVwap)}) showing mean-reversion/bearish cross.",
                    direction = ReversalDirection.BEARISH_REVERSAL,
                    category = "VWAP"
                )
            } else if (vwap.direction == ModuleDirection.BULLISH && vwap.vwapSlopeUp) {
                bullishContinuationNotes += "Session VWAP supportive & sloping up"
            }

            if (bullishVwapReclaim) {
                bullishRevRaw += 9
                bullishCount++
                factors += ExhaustionFactor(
                    factorName = "VWAP Sigma Stretch / Bullish Reclaim",
                    weightPct = 0.09,
                    isTriggered = true,
                    description = "VWAP ${String.format(Locale.US, "%+.2fσ", vwap.sigmaDeviation)} (${formatPrice(vwap.sessionVwap)}) reclaiming upward.",
                    direction = ReversalDirection.BULLISH_REVERSAL,
                    category = "VWAP"
                )
            } else if (vwap.direction == ModuleDirection.BEARISH && vwap.vwapSlopeDown) {
                bearishContinuationNotes += "Session VWAP overhead & sloping down"
            }
        }

        // 11. ATR / Volatility Spike Reversal Bar
        val barRange = (lastCandle.high - lastCandle.low).coerceAtLeast(0.0)
        val atrSpike = barRange >= resolvedAtr * 1.9
        if (atrSpike) {
            val upperWick = (lastCandle.high - max(lastCandle.open, lastCandle.close)).coerceAtLeast(0.0)
            val lowerWick = (minOf(lastCandle.open, lastCandle.close) - lastCandle.low).coerceAtLeast(0.0)
            if (!lastCandle.isBullish || upperWick >= barRange * 0.40) {
                bearishRevRaw += 7
                bearishCount++
                factors += ExhaustionFactor(
                    factorName = "Volatility Spike Bearish Rejection",
                    weightPct = 0.07,
                    isTriggered = true,
                    description = "Range ${String.format(Locale.US, "%.2f", barRange / resolvedAtr)}x ATR with upper rejection/bearish close.",
                    direction = ReversalDirection.BEARISH_REVERSAL,
                    category = "Volatility"
                )
            }
            if (lastCandle.isBullish || lowerWick >= barRange * 0.40) {
                bullishRevRaw += 7
                bullishCount++
                factors += ExhaustionFactor(
                    factorName = "Volatility Spike Bullish Rejection",
                    weightPct = 0.07,
                    isTriggered = true,
                    description = "Range ${String.format(Locale.US, "%.2f", barRange / resolvedAtr)}x ATR with lower rejection/bullish close.",
                    direction = ReversalDirection.BULLISH_REVERSAL,
                    category = "Volatility"
                )
            }
        }

        // 12. Multi-Timeframe Higher-TF Disagreement
        val higherTfStatuses = mtfStatuses.entries.filter { (tf, _) -> tf.durationMillis > timeframe.durationMillis }
        if (mtfStatuses.isEmpty() || higherTfStatuses.isEmpty()) {
            missingIndicators += "Higher-TF MTF Context"
        } else {
            val bearishHtfCount = higherTfStatuses.count { it.value.trend.isBearish }
            val bullishHtfCount = higherTfStatuses.count { it.value.trend.isBullish }
            if (bearishHtfCount > bullishHtfCount && bearishHtfCount >= 1) {
                val pts = if (bearishHtfCount >= 2) 10 else 7
                bearishRevRaw += pts
                bearishCount++
                bearishHasHtfDisagreement = true
                factors += ExhaustionFactor(
                    factorName = "Higher-TF Bearish Disagreement",
                    weightPct = pts / 100.0,
                    isTriggered = true,
                    description = "$bearishHtfCount higher timeframe(s) flipped bearish against upside continuation.",
                    direction = ReversalDirection.BEARISH_REVERSAL,
                    category = "MTF"
                )
            } else if (bullishHtfCount > bearishHtfCount) {
                bullishContinuationNotes += "$bullishHtfCount higher timeframe(s) remain bullish"
            }

            if (bullishHtfCount > bearishHtfCount && bullishHtfCount >= 1) {
                val pts = if (bullishHtfCount >= 2) 10 else 7
                bullishRevRaw += pts
                bullishCount++
                bullishHasHtfDisagreement = true
                factors += ExhaustionFactor(
                    factorName = "Higher-TF Bullish Disagreement",
                    weightPct = pts / 100.0,
                    isTriggered = true,
                    description = "$bullishHtfCount higher timeframe(s) flipped bullish against downside continuation.",
                    direction = ReversalDirection.BULLISH_REVERSAL,
                    category = "MTF"
                )
            } else if (bearishHtfCount > bullishHtfCount) {
                bearishContinuationNotes += "$bearishHtfCount higher timeframe(s) remain bearish"
            }
        }

        // Apply strict single-indicator non-confirmation cap before scoring
        val cappedBearishScore = capSingleIndicatorScore(bearishRevRaw.coerceIn(0, 100), bearishCount)
        val cappedBullishScore = capSingleIndicatorScore(bullishRevRaw.coerceIn(0, 100), bullishCount)

        // CRITICAL DIRECTIONALITY FIX:
        // - If evaluating a LONG setup (currentSetupIsShort == false): threat is Bearish Reversal (cappedBearishScore).
        // - If evaluating a SHORT setup (currentSetupIsShort == true): threat is Bullish Reversal (cappedBullishScore).
        // - If setup direction is unknown (null): pick dominant reversal threat.
        val activeDirection: ReversalDirection
        val activeScore: Int
        val activeCount: Int
        val activeHasStructOrTrap: Boolean
        val activeHasTrendRibbonAndMtf: Boolean
        when (currentSetupIsShort) {
            false -> {
                activeScore = cappedBearishScore
                activeCount = bearishCount
                activeHasStructOrTrap = bearishHasStructuralOrTrap
                activeHasTrendRibbonAndMtf = bearishHasEmaRibbonBreak && bearishHasHtfDisagreement
                activeDirection = if (activeScore >= 25) ReversalDirection.BEARISH_REVERSAL else ReversalDirection.NONE
            }
            true -> {
                activeScore = cappedBullishScore
                activeCount = bullishCount
                activeHasStructOrTrap = bullishHasStructuralOrTrap
                activeHasTrendRibbonAndMtf = bullishHasEmaRibbonBreak && bullishHasHtfDisagreement
                activeDirection = if (activeScore >= 25) ReversalDirection.BULLISH_REVERSAL else ReversalDirection.NONE
            }
            null -> {
                if (cappedBearishScore >= cappedBullishScore) {
                    activeScore = cappedBearishScore
                    activeCount = bearishCount
                    activeHasStructOrTrap = bearishHasStructuralOrTrap
                    activeHasTrendRibbonAndMtf = bearishHasEmaRibbonBreak && bearishHasHtfDisagreement
                    activeDirection = if (activeScore >= 25) ReversalDirection.BEARISH_REVERSAL else ReversalDirection.NONE
                } else {
                    activeScore = cappedBullishScore
                    activeCount = bullishCount
                    activeHasStructOrTrap = bullishHasStructuralOrTrap
                    activeHasTrendRibbonAndMtf = bullishHasEmaRibbonBreak && bullishHasHtfDisagreement
                    activeDirection = if (activeScore >= 25) ReversalDirection.BULLISH_REVERSAL else ReversalDirection.NONE
                }
            }
        }

        val riskLevel = ReversalRiskLevel.fromScore(activeScore)
        // Pure oscillator/volume/VWAP clusters alone cannot confirm reversal without structure/trap or closed-candle EMA+MTF break
        val confirmedByMultiFactor = activeScore >= 70 && (
            (activeCount >= 3 && activeHasStructOrTrap) ||
                (activeCount >= 4 && activeScore >= 78 && activeHasTrendRibbonAndMtf)
            )

        // Check causal invalidation against prior persisted reversal state if provided
        val priorLifecycle = previousState?.let {
            ReversalLifecycleState.entries.firstOrNull { e -> e.name == it.lifecycleStateName }
        }
        val priorDirection = previousState?.let {
            ReversalDirection.entries.firstOrNull { e -> e.name == it.reversalDirectionName }
        }
        val priorInvPrice = previousState?.invalidationPrice
        val priorWasElevatedOrConfirmed = priorLifecycle == ReversalLifecycleState.REVERSAL_DEVELOPING ||
            priorLifecycle == ReversalLifecycleState.REVERSAL_CONFIRMED
        val priorInvalidatedByPrice = priorWasElevatedOrConfirmed &&
            priorInvPrice != null &&
            when (priorDirection) {
                ReversalDirection.BEARISH_REVERSAL -> lastCandle.close > priorInvPrice
                ReversalDirection.BULLISH_REVERSAL -> lastCandle.close < priorInvPrice
                else -> false
            }
        val priorInvalidatedByDecay = priorWasElevatedOrConfirmed && activeScore < 20

        val lifecycleState = when {
            priorInvalidatedByPrice || priorInvalidatedByDecay -> ReversalLifecycleState.INVALIDATED
            confirmedByMultiFactor -> ReversalLifecycleState.REVERSAL_CONFIRMED
            activeScore >= 50 -> ReversalLifecycleState.REVERSAL_DEVELOPING
            activeScore >= 30 -> ReversalLifecycleState.EARLY_WARNING
            else -> ReversalLifecycleState.NORMAL
        }

        val confirmedReversal = lifecycleState == ReversalLifecycleState.REVERSAL_CONFIRMED
        val invalidationTriggered = confirmedReversal && currentSetupIsShort != null && (
            (currentSetupIsShort == false && activeDirection == ReversalDirection.BEARISH_REVERSAL) ||
                (currentSetupIsShort == true && activeDirection == ReversalDirection.BULLISH_REVERSAL)
            )

        val reversalInvalidationPrice: Double? = when (activeDirection) {
            ReversalDirection.BEARISH_REVERSAL -> maxOf(lastCandle.high, swingHigh ?: lastCandle.high) + resolvedAtr * 0.25
            ReversalDirection.BULLISH_REVERSAL -> (minOf(lastCandle.low, swingLow ?: lastCandle.low) - resolvedAtr * 0.25).coerceAtLeast(0.0)
            ReversalDirection.NONE -> null
        }
        val reversalInvalidationCondition: String? = when (activeDirection) {
            ReversalDirection.BEARISH_REVERSAL ->
                "Bearish reversal invalidated if closed ${timeframe.label} bar reclaims above ${reversalInvalidationPrice?.let { formatPrice(it) } ?: "--"}."
            ReversalDirection.BULLISH_REVERSAL ->
                "Bullish reversal invalidated if closed ${timeframe.label} bar breaks below ${reversalInvalidationPrice?.let { formatPrice(it) } ?: "--"}."
            ReversalDirection.NONE -> null
        }

        val alignedFactors = factors.filter { it.direction == activeDirection || activeDirection == ReversalDirection.NONE }
        val supportingEvidence = alignedFactors.map { "${it.factorName}: ${it.description}" }
        val conflictingFactors = when (activeDirection) {
            ReversalDirection.BEARISH_REVERSAL -> bullishContinuationNotes
            ReversalDirection.BULLISH_REVERSAL -> bearishContinuationNotes
            ReversalDirection.NONE -> (bullishContinuationNotes + bearishContinuationNotes).distinct()
        }

        val setupInvalidationReason = if (invalidationTriggered) {
            if (currentSetupIsShort == false) {
                "Confirmed bearish reversal ($activeScore/100, $activeCount aligned factors) invalidates pending LONG setup."
            } else {
                "Confirmed bullish reversal ($activeScore/100, $activeCount aligned factors) invalidates pending SHORT setup."
            }
        } else null

        val pendingAction = when {
            lifecycleState == ReversalLifecycleState.INVALIDATED ->
                "Prior reversal thesis invalidated; normal directional gate validation applies."
            invalidationTriggered ->
                "Pending setup invalidated ($activeScore/100). Opposing entry allowed only if Adaptive Strategy confirmation, MTF role alignment & cooldowns pass."
            lifecycleState == ReversalLifecycleState.REVERSAL_DEVELOPING ->
                "Caution: Reversal developing (${activeScore}/100). Avoid chasing pending entries until resolved."
            lifecycleState == ReversalLifecycleState.EARLY_WARNING ->
                "Early exhaustion warning (${activeScore}/100). Monitor closely."
            else ->
                "No pending setup reversal block."
        }

        val activeTradeGuidanceText = when {
            confirmedReversal && activeDirection != ReversalDirection.NONE ->
                "WARNING ONLY — ${riskLevel.label} (${activeScore}/100, ${activeDirection.label}). Review SL/TP manually; NO automatic position close or SL/TP change performed."
            lifecycleState == ReversalLifecycleState.REVERSAL_DEVELOPING ->
                "ADVISORY WARNING — Reversal pressure elevated (${activeScore}/100). Monitor active trade manually; tracking remains unchanged."
            else ->
                "Tracking Only — Reversal risk ${riskLevel.label.lowercase(Locale.US)} ($activeScore/100)."
        }
        val activeTradeWarning = if (activeScore >= 50 && activeDirection != ReversalDirection.NONE) {
            activeTradeGuidanceText
        } else null

        val opposingConfirmationReady = confirmedReversal && activeHasStructOrTrap
        val isBullishExhaustionFlag = cappedBearishScore >= 50
        val isBearishExhaustionFlag = cappedBullishScore >= 50

        val summary = buildString {
            append("Reversal Risk: $activeScore/100 (${riskLevel.label} • ${lifecycleState.label}). ")
            if (invalidationTriggered) append("Pending setup invalidated. ")
            if (supportingEvidence.isNotEmpty()) {
                append(supportingEvidence.first())
            } else {
                append("No significant opposing exhaustion cluster.")
            }
        }

        return TrendReversalAnalysis(
            timeframe = timeframe,
            isBullishExhaustion = isBullishExhaustionFlag,
            isBearishExhaustion = isBearishExhaustionFlag,
            reversalRiskScore = activeScore,
            riskLevel = riskLevel,
            confirmedReversal = confirmedReversal,
            invalidationTriggered = invalidationTriggered,
            invalidationReason = setupInvalidationReason,
            exhaustionFactors = factors,
            opposingConfirmationReady = opposingConfirmationReady,
            summary = summary,
            symbol = cleanSymbol,
            lifecycleState = lifecycleState,
            reversalDirection = activeDirection,
            bullishReversalScore = cappedBullishScore,
            bearishReversalScore = cappedBearishScore,
            supportingEvidence = supportingEvidence,
            conflictingFactors = conflictingFactors,
            missingIndicators = missingIndicators.distinct(),
            confirmationTimeframe = timeframe,
            invalidationPrice = reversalInvalidationPrice,
            invalidationCondition = reversalInvalidationCondition,
            evaluatedAtCandleMillis = candleTime,
            evaluatedAtMillis = nowMillis,
            dataQuality = if (missingIndicators.size >= 5) ModuleDataQuality.PARTIAL else ModuleDataQuality.VALID,
            pendingSetupAction = pendingAction,
            activeTradeWarning = activeTradeWarning,
            guidance = ReversalGuidance(
                pendingSetupAction = pendingAction,
                activeTradeGuidance = activeTradeGuidanceText,
                autoModifiedActiveTrade = false
            )
        )
    }

    private fun capSingleIndicatorScore(rawScore: Int, triggeredFactorCount: Int): Int {
        return when {
            triggeredFactorCount <= 0 -> 0
            triggeredFactorCount == 1 -> rawScore.coerceAtMost(45) // Single trigger stays <= MODERATE / EARLY_WARNING
            else -> rawScore.coerceIn(0, 100)
        }
    }
}
