package com.example.analysis.elliott

import com.example.model.Candle
import com.example.model.WaveDirection
import com.example.model.WaveFibonacciTarget
import com.example.model.WavePatternType
import com.example.model.WaveValidityState
import kotlin.math.abs

/**
 * Module 6: Fibonacci Wave Ratio & Projection Engine.
 * Computes exact wave-specific retracements & extensions (W2, W3, W4, W5, W-C)
 * and evaluates how accurately observed pivot ratios align to canonical Elliott Fib targets.
 */
object FibonacciWaveEngine {

    data class WaveFibAssessment(
        val retracements: List<WaveFibonacciTarget>,
        val extensions: List<WaveFibonacciTarget>,
        val accuracyScorePts: Int, // 0..20
        val summary: String
    )

    fun evaluate(hypothesis: RawWaveHypothesis, atr: Double): WaveFibAssessment {
        val p = hypothesis.pivots
        if (p.size < 3) {
            return WaveFibAssessment(emptyList(), emptyList(), 8, "Insufficient pivots for Wave Fib projections")
        }

        val isBull = hypothesis.direction == WaveDirection.BULLISH
        val retracements = mutableListOf<WaveFibonacciTarget>()
        val extensions = mutableListOf<WaveFibonacciTarget>()
        var accuracy = 10

        when (hypothesis.patternType) {
            WavePatternType.IMPULSE, WavePatternType.LEADING_DIAGONAL, WavePatternType.ENDING_DIAGONAL -> {
                val p0 = p[0].price
                val p1 = p[1].price
                val w1Len = abs(p1 - p0).coerceAtLeast(1e-9)

                // W2 Retracement zones relative to W1
                listOf(0.382, 0.50, 0.618, 0.786).forEach { r ->
                    val lvl = if (isBull) p1 - w1Len * r else p1 + w1Len * r
                    retracements += WaveFibonacciTarget(
                        label = "W2 ${"%.3f".format(r)}",
                        ratio = r,
                        price = lvl,
                        sourceWave = "Wave 1",
                        isExtension = false
                    )
                }

                // Check actual W2 accuracy
                val w2Retrace = hypothesis.legs.getOrNull(1)?.retracementRatio
                if (w2Retrace != null) {
                    val distToIdeal = listOf(0.382, 0.50, 0.618, 0.786).minOf { abs(w2Retrace - it) }
                    accuracy += when {
                        distToIdeal <= 0.045 -> 4
                        distToIdeal <= 0.09 -> 2
                        else -> 0
                    }
                }

                // W3 Extension targets anchored at W2
                if (p.size >= 3) {
                    val p2 = p[2].price
                    listOf(1.618, 2.618).forEach { r ->
                        val lvl = if (isBull) p2 + w1Len * r else p2 - w1Len * r
                        extensions += WaveFibonacciTarget(
                            label = "W3 ${"%.3f".format(r)}",
                            ratio = r,
                            price = lvl,
                            sourceWave = "W1 from W2",
                            isExtension = true
                        )
                    }
                }

                // W4 Retracement + W5 Extension anchored at W4
                if (p.size >= 4) {
                    val w3Len = abs(p[3].price - p[2].price).coerceAtLeast(1e-9)
                    listOf(0.236, 0.382, 0.50).forEach { r ->
                        val lvl = if (isBull) p[3].price - w3Len * r else p[3].price + w3Len * r
                        retracements += WaveFibonacciTarget(
                            label = "W4 ${"%.3f".format(r)}",
                            ratio = r,
                            price = lvl,
                            sourceWave = "Wave 3",
                            isExtension = false
                        )
                    }
                    val w4Retrace = hypothesis.legs.getOrNull(3)?.retracementRatio
                    if (w4Retrace != null) {
                        val dist4 = listOf(0.236, 0.382, 0.50).minOf { abs(w4Retrace - it) }
                        accuracy += when {
                            dist4 <= 0.045 -> 3
                            dist4 <= 0.09 -> 2
                            else -> 0
                        }
                    }
                }

                if (p.size >= 5) {
                    val p4 = p[4].price
                    val w1To3Span = abs(p[3].price - p[0].price)
                    listOf(0.618 to w1Len, 1.000 to w1Len, 0.618 to w1To3Span).forEachIndexed { idx, (r, baseLen) ->
                        val tag = if (idx == 2) "W5 0.618*(W1-3)" else "W5 ${"%.3f".format(r)}"
                        val lvl = if (isBull) p4 + baseLen * r else p4 - baseLen * r
                        extensions += WaveFibonacciTarget(
                            label = tag,
                            ratio = r,
                            price = lvl,
                            sourceWave = if (idx == 2) "W1..W3" else "Wave 1",
                            isExtension = true
                        )
                    }
                    if (p.size >= 6) {
                        val actualW5 = p[5].price
                        val nearTarget = extensions.filter { it.label.startsWith("W5") }
                            .minOfOrNull { abs(actualW5 - it.price) / atr.coerceAtLeast(1e-9) }
                        if (nearTarget != null && nearTarget <= 1.1) accuracy += 3
                        else if (nearTarget != null && nearTarget <= 2.2) accuracy += 1
                    }
                }
            }

            WavePatternType.ZIGZAG, WavePatternType.FLAT_REGULAR,
            WavePatternType.FLAT_EXPANDED, WavePatternType.FLAT_RUNNING -> {
                val p0 = p[0].price
                val p1 = p[1].price
                val p2 = p[2].price
                val aLen = abs(p1 - p0).coerceAtLeast(1e-9)
                listOf(0.50, 0.618, 0.786, 1.00).forEach { r ->
                    val lvl = if (isBull) p1 - aLen * r else p1 + aLen * r
                    retracements += WaveFibonacciTarget("B ${"%.3f".format(r)}", r, lvl, "Wave A", false)
                }
                listOf(1.00, 1.272, 1.618).forEach { r ->
                    val lvl = if (isBull) p2 + aLen * r else p2 - aLen * r
                    extensions += WaveFibonacciTarget("C ${"%.3f".format(r)}", r, lvl, "Wave A from B", true)
                }
                val cRatio = hypothesis.legs.getOrNull(2)?.extensionRatio
                if (cRatio != null) {
                    val distC = listOf(1.00, 1.272, 1.618).minOf { abs(cRatio - it) }
                    accuracy += when {
                        distC <= 0.08 -> 7
                        distC <= 0.16 -> 4
                        else -> 1
                    }
                }
            }

            else -> {
                val baseLen = abs(p[1].price - p[0].price).coerceAtLeast(1e-9)
                val anchor = p.last().price
                listOf(0.618, 1.00).forEach { r ->
                    val lvl = if (isBull) anchor + baseLen * r else anchor - baseLen * r
                    extensions += WaveFibonacciTarget("Thrust ${"%.3f".format(r)}", r, lvl, "Wave A/W", true)
                }
                accuracy = 13
            }
        }

        return WaveFibAssessment(
            retracements = retracements,
            extensions = extensions,
            accuracyScorePts = accuracy.coerceIn(0, 20),
            summary = "${retracements.size} retracement & ${extensions.size} extension targets mapped"
        )
    }
}

/**
 * Module 9: Balanced Wave Validation Engine (`VALID`, `PROVISIONAL`, `INVALID`).
 * Missing/insufficient data is never mapped to `INVALID`.
 */
object WaveValidationEngine {
    fun validate(
        hypothesis: RawWaveHypothesis,
        hasProvisionalTail: Boolean,
        autoInvalidated: Boolean
    ): WaveValidityState {
        if (autoInvalidated) return WaveValidityState.INVALID
        val hardFailures = hypothesis.ruleChecks.count { it.isHardRule && !it.passed }
        if (hardFailures > 0) return WaveValidityState.INVALID

        val hasUnconfirmedPivot = hypothesis.pivots.any { !it.isConfirmed }
        return if (hasUnconfirmedPivot || hasProvisionalTail || hypothesis.currentWaveLabel.contains("→")) {
            WaveValidityState.PROVISIONAL
        } else {
            WaveValidityState.VALID
        }
    }
}

/**
 * Module 10: Structural Wave Invalidation Engine.
 * Checks strictly on closed candles [0..evalIndex] whether price closed beyond structural invalidation.
 */
object WaveInvalidationEngine {

    fun checkAutoInvalidation(
        hypothesis: RawWaveHypothesis,
        candles: List<Candle>,
        evalIndex: Int
    ): Boolean {
        if (candles.isEmpty() || evalIndex !in candles.indices) return false
        val lastPivotIdx = hypothesis.pivots.lastOrNull()?.index ?: return false
        val isBull = hypothesis.direction == WaveDirection.BULLISH
        val inv = hypothesis.invalidationLevel

        // Check closed candles formed strictly AFTER the invalidation anchor
        val checkStart = (lastPivotIdx).coerceAtMost(evalIndex)
        for (i in checkStart..evalIndex) {
            val close = candles[i].close
            if (isBull && close < inv) return true
            if (!isBull && close > inv) return true
        }
        return false
    }
}
