package com.example.analysis

import com.example.model.Candle
import com.example.model.MarketStructureAnalysis
import com.example.model.MarketStructureState
import com.example.model.StructureBreakEvent
import com.example.model.StructureBreakType
import com.example.model.StructureConfirmationState
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * Strictly causal Market Structure Engine.
 * - Detects Internal (left=3, right=2) and External (left=5, right=3 + ATR prominence) HH/HL & LH/LL swing sequences.
 * - Tracks chronological causal Break of Structure (BOS) and Change of Character (CHoCH)
 *   only after each swing pivot is confirmed at index (pivotIdx + rightBars), requiring meaningful
 *   closed-candle displacement above/below broken swings to suppress micro-tick noise.
 */
object MarketStructureEngine {

    internal val analysisInvocationCount = AtomicLong(0L)

    data class CausalStructureResult(
        val analysis: MarketStructureAnalysis,
        val pivotHighs: List<Pair<Int, Double>>,
        val pivotLows: List<Pair<Int, Double>>,
        val externalPivotHighs: List<Pair<Int, Double>> = emptyList(),
        val externalPivotLows: List<Pair<Int, Double>> = emptyList()
    )

    private data class StructureRun(
        val state: MarketStructureState,
        val pivotHighs: List<Pair<Int, Double>>,
        val pivotLows: List<Pair<Int, Double>>,
        val lastEvent: StructureBreakEvent?,
        val latestBos: StructureBreakEvent?,
        val latestChoch: StructureBreakEvent?
    )

    fun analyze(
        candles: List<Candle>,
        atr: Double,
        evalIndex: Int = candles.lastIndex,
        leftBars: Int = 3,
        rightBars: Int = 2,
        lookbackBars: Int = 120
    ): CausalStructureResult {
        analysisInvocationCount.incrementAndGet()
        if (candles.isEmpty() || evalIndex < 15 || evalIndex > candles.lastIndex) {
            return CausalStructureResult(
                analysis = MarketStructureAnalysis(
                    state = MarketStructureState.RANGING,
                    lastEvent = null,
                    latestBos = null,
                    latestChoch = null,
                    lastSwingHigh = null,
                    lastSwingLow = null,
                    swingHighCount = 0,
                    swingLowCount = 0,
                    details = listOf("Insufficient closed history for market structure")
                ),
                pivotHighs = emptyList(),
                pivotLows = emptyList()
            )
        }

        val current = candles[evalIndex]
        val safeAtr = atr.coerceAtLeast(current.close * 0.001)
        val minInternalBuffer = max(safeAtr * 0.03, current.close * 0.00015)
        val minExternalBuffer = max(safeAtr * 0.12, current.close * 0.0006)

        val internal = runCausalStructure(
            candles = candles,
            safeAtr = safeAtr,
            evalIndex = evalIndex,
            leftBars = leftBars,
            rightBars = rightBars,
            lookbackBars = lookbackBars,
            minProminenceAtr = 0.0,
            minBreakDisplacement = minInternalBuffer
        )

        val external = runCausalStructure(
            candles = candles,
            safeAtr = safeAtr,
            evalIndex = evalIndex,
            leftBars = max(leftBars + 2, 5),
            rightBars = max(rightBars + 1, 3),
            lookbackBars = max(lookbackBars, 160),
            minProminenceAtr = 0.35,
            minBreakDisplacement = minExternalBuffer
        )

        val effectiveExternalState = if (external.pivotHighs.size >= 2 && external.pivotLows.size >= 2) {
            external.state
        } else {
            internal.state
        }

        val confirmation = evaluateConfirmationState(
            internalState = internal.state,
            externalState = effectiveExternalState,
            internalEvent = internal.lastEvent,
            externalEvent = external.lastEvent
        )

        val details = buildList {
            add("Internal: ${internal.state.label} • External: ${effectiveExternalState.label}")
            internal.lastEvent?.let {
                add("Internal ${it.type.label} @ ${String.format(Locale.US, "%.4f", it.brokenLevel)} (${it.ageBars}b ago)")
            }
            external.lastEvent?.let {
                add("External ${it.type.label} @ ${String.format(Locale.US, "%.4f", it.brokenLevel)} (${it.ageBars}b ago)")
            }
            add("Structure Confirmation: ${confirmation.label}")
        }

        return CausalStructureResult(
            analysis = MarketStructureAnalysis(
                state = internal.state,
                lastEvent = internal.lastEvent,
                latestBos = internal.latestBos,
                latestChoch = internal.latestChoch,
                lastSwingHigh = internal.pivotHighs.lastOrNull()?.second,
                lastSwingLow = internal.pivotLows.lastOrNull()?.second,
                swingHighCount = internal.pivotHighs.size,
                swingLowCount = internal.pivotLows.size,
                details = details,
                externalState = effectiveExternalState,
                internalState = internal.state,
                externalLastEvent = external.lastEvent,
                internalLastEvent = internal.lastEvent,
                structureConfirmation = confirmation,
                externalSwingHigh = external.pivotHighs.lastOrNull()?.second ?: internal.pivotHighs.lastOrNull()?.second,
                externalSwingLow = external.pivotLows.lastOrNull()?.second ?: internal.pivotLows.lastOrNull()?.second,
                minDisplacementAtr = minExternalBuffer / safeAtr
            ),
            pivotHighs = internal.pivotHighs,
            pivotLows = internal.pivotLows,
            externalPivotHighs = external.pivotHighs,
            externalPivotLows = external.pivotLows
        )
    }

    private fun runCausalStructure(
        candles: List<Candle>,
        safeAtr: Double,
        evalIndex: Int,
        leftBars: Int,
        rightBars: Int,
        lookbackBars: Int,
        minProminenceAtr: Double,
        minBreakDisplacement: Double
    ): StructureRun {
        val current = candles[evalIndex]
        val lookbackStart = (evalIndex - lookbackBars).coerceAtLeast(leftBars)
        val maxPivotIdx = (evalIndex - rightBars).coerceAtLeast(lookbackStart)
        val pivotHighs = mutableListOf<Pair<Int, Double>>()
        val pivotLows = mutableListOf<Pair<Int, Double>>()

        for (p in lookbackStart..maxPivotIdx) {
            val h = candles[p].high
            val l = candles[p].low
            val isHighLeft = (1..leftBars).all { h >= candles[p - it].high }
            val isHighRight = (1..rightBars).all { h > candles[p + it].high }
            if (isHighLeft && isHighRight) {
                val neighborMinLow = ((p - leftBars)..(p + rightBars)).minOf { candles[it].low }
                if ((h - neighborMinLow) >= safeAtr * minProminenceAtr) {
                    pivotHighs += p to h
                }
            }

            val isLowLeft = (1..leftBars).all { l <= candles[p - it].low }
            val isLowRight = (1..rightBars).all { l < candles[p + it].low }
            if (isLowLeft && isLowRight) {
                val neighborMaxHigh = ((p - leftBars)..(p + rightBars)).maxOf { candles[it].high }
                if ((neighborMaxHigh - l) >= safeAtr * minProminenceAtr) {
                    pivotLows += p to l
                }
            }
        }

        val state = classifySwingSequence(pivotHighs, pivotLows, current.close, safeAtr)

        val highsByKnownBar = pivotHighs.groupBy { it.first + rightBars }
        val lowsByKnownBar = pivotLows.groupBy { it.first + rightBars }

        var activeHigh: Pair<Int, Double>? = null
        var activeHighBroken = false
        var activeLow: Pair<Int, Double>? = null
        var activeLowBroken = false
        var bias = 0

        var lastEvent: StructureBreakEvent? = null
        var latestBos: StructureBreakEvent? = null
        var latestChoch: StructureBreakEvent? = null

        for (i in lookbackStart..evalIndex) {
            highsByKnownBar[i]?.lastOrNull()?.let { newlyConfirmedHigh ->
                activeHigh = newlyConfirmedHigh
                activeHighBroken = false
            }
            lowsByKnownBar[i]?.lastOrNull()?.let { newlyConfirmedLow ->
                activeLow = newlyConfirmedLow
                activeLowBroken = false
            }

            val close = candles[i].close
            val highRef = activeHigh
            val lowRef = activeLow

            if (highRef != null && !activeHighBroken && close > highRef.second + minBreakDisplacement) {
                val eventType = if (bias == -1) {
                    StructureBreakType.CHOCH_BULLISH
                } else {
                    StructureBreakType.BOS_BULLISH
                }
                val evt = StructureBreakEvent(
                    type = eventType,
                    brokenLevel = highRef.second,
                    barIndex = i,
                    ageBars = evalIndex - i,
                    closePrice = close
                )
                lastEvent = evt
                if (eventType == StructureBreakType.BOS_BULLISH) latestBos = evt else latestChoch = evt
                activeHighBroken = true
                bias = 1
            } else if (lowRef != null && !activeLowBroken && close < lowRef.second - minBreakDisplacement) {
                val eventType = if (bias == 1) {
                    StructureBreakType.CHOCH_BEARISH
                } else {
                    StructureBreakType.BOS_BEARISH
                }
                val evt = StructureBreakEvent(
                    type = eventType,
                    brokenLevel = lowRef.second,
                    barIndex = i,
                    ageBars = evalIndex - i,
                    closePrice = close
                )
                lastEvent = evt
                if (eventType == StructureBreakType.BOS_BEARISH) latestBos = evt else latestChoch = evt
                activeLowBroken = true
                bias = -1
            }
        }

        return StructureRun(
            state = state,
            pivotHighs = pivotHighs,
            pivotLows = pivotLows,
            lastEvent = lastEvent,
            latestBos = latestBos,
            latestChoch = latestChoch
        )
    }

    private fun evaluateConfirmationState(
        internalState: MarketStructureState,
        externalState: MarketStructureState,
        internalEvent: StructureBreakEvent?,
        externalEvent: StructureBreakEvent?
    ): StructureConfirmationState {
        val extBull = externalState == MarketStructureState.UPTREND_HH_HL ||
            (externalEvent?.type?.isBullish == true && externalState != MarketStructureState.DOWNTREND_LH_LL)
        val extBear = externalState == MarketStructureState.DOWNTREND_LH_LL ||
            (externalEvent?.type?.isBearish == true && externalState != MarketStructureState.UPTREND_HH_HL)

        val intBull = internalState == MarketStructureState.UPTREND_HH_HL ||
            (internalEvent?.type?.isBullish == true && internalState != MarketStructureState.DOWNTREND_LH_LL)
        val intBear = internalState == MarketStructureState.DOWNTREND_LH_LL ||
            (internalEvent?.type?.isBearish == true && internalState != MarketStructureState.UPTREND_HH_HL)

        return when {
            (extBull && intBear) || (extBear && intBull) -> StructureConfirmationState.MIXED
            extBull && intBull -> StructureConfirmationState.BULLISH_CONFIRMED
            extBear && intBear -> StructureConfirmationState.BEARISH_CONFIRMED
            internalState == MarketStructureState.UPTREND_HH_HL && externalState != MarketStructureState.DOWNTREND_LH_LL ->
                StructureConfirmationState.BULLISH_CONFIRMED
            internalState == MarketStructureState.DOWNTREND_LH_LL && externalState != MarketStructureState.UPTREND_HH_HL ->
                StructureConfirmationState.BEARISH_CONFIRMED
            else -> StructureConfirmationState.UNCONFIRMED
        }
    }

    fun classifySwingSequence(
        pivotHighs: List<Pair<Int, Double>>,
        pivotLows: List<Pair<Int, Double>>,
        latestClose: Double,
        atr: Double
    ): MarketStructureState {
        if (pivotHighs.size < 2 || pivotLows.size < 2) return MarketStructureState.RANGING
        val h1 = pivotHighs[pivotHighs.size - 2].second
        val h2 = pivotHighs.last().second
        val l1 = pivotLows[pivotLows.size - 2].second
        val l2 = pivotLows.last().second

        val hh = h2 > h1 + atr * 0.1
        val hl = l2 > l1 + atr * 0.1
        val lh = h2 < h1 - atr * 0.1
        val ll = l2 < l1 - atr * 0.1

        return when {
            hh && hl && latestClose >= l2 -> MarketStructureState.UPTREND_HH_HL
            lh && ll && latestClose <= h2 -> MarketStructureState.DOWNTREND_LH_LL
            (hh && ll) || (lh && hl) -> MarketStructureState.RANGING
            else -> MarketStructureState.TRANSITION
        }
    }
}
