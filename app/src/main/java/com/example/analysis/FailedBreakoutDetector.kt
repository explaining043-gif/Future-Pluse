package com.example.analysis

import com.example.model.Candle
import com.example.model.ConfirmationStatus
import com.example.model.FailedBreakoutAnalysis
import com.example.model.FailedBreakoutDirection
import com.example.model.FailedBreakoutEvent
import com.example.model.FailedBreakoutType
import com.example.model.LiquidityAnalysis
import com.example.model.ModuleDataQuality
import com.example.model.PriceActionSetup
import com.example.model.Timeframe
import com.example.ui.components.formatPrice
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Strictly causal Failed Breakout & Bull/Bear Trap Detector.
 * - Reuses confirmed pivots from [MarketStructureEngine], S&R zones from [PriceActionEngine],
 *   and sweep context from [LiquidityAnalysisEngine] without duplicate market-structure passes.
 * - Uses strictly closed candles (`<= evalIndex`, `closeTime <= nowMillis`).
 * - Distinguishes genuine breakout failures & traps from minor random wicks through a level.
 * - Handles missing/zero volume data gracefully without failing or fabricating volume.
 * - Deduplicates clustered levels and repeated detections across the same breakout episode.
 */
object FailedBreakoutDetector {

    private const val DEFAULT_LOOKBACK_FAILURE_BARS = 6
    private const val MAX_CACHE_ENTRIES = 256

    private data class CacheKey(
        val symbol: String,
        val timeframe: Timeframe
    )

    private class CacheEntry(
        val candlesSnapshot: List<Candle>,
        val evalIndex: Int,
        val fingerprint: Long,
        val result: FailedBreakoutAnalysis,
        @Volatile var lastAccessNanos: Long
    )

    private val cache = ConcurrentHashMap<CacheKey, CacheEntry>()
    private val evictionLock = Any()

    internal val computationCount = AtomicLong(0L)
    internal val cacheHitCount = AtomicLong(0L)

    internal fun clearCacheForTesting() {
        cache.clear()
    }

    fun getOrCompute(
        symbol: String,
        timeframe: Timeframe,
        candles: List<Candle>,
        marketStructure: MarketStructureEngine.CausalStructureResult,
        atr: Double,
        volumeSma20: List<Double?>,
        evalIndex: Int = candles.lastIndex,
        priceAction: PriceActionSetup? = null,
        liquidity: LiquidityAnalysis? = null,
        nowMillis: Long? = null,
        allowStaleHistorical: Boolean = true,
        lookbackFailureBars: Int = DEFAULT_LOOKBACK_FAILURE_BARS
    ): FailedBreakoutAnalysis {
        val cleanSymbol = symbol.trim().uppercase()
        val effectiveIdx = resolveEffectiveEvalIndex(candles, evalIndex, nowMillis, allowStaleHistorical)
        if (cleanSymbol.isBlank() || effectiveIdx < 0) {
            return analyze(
                candles = candles,
                marketStructure = marketStructure,
                atr = atr,
                volumeSma20 = volumeSma20,
                timeframe = timeframe,
                evalIndex = evalIndex,
                priceAction = priceAction,
                liquidity = liquidity,
                symbol = cleanSymbol,
                nowMillis = nowMillis,
                allowStaleHistorical = allowStaleHistorical,
                lookbackFailureBars = lookbackFailureBars
            )
        }

        val slice = candles.subList(0, effectiveIdx + 1).toList()
        val fp = computeContextFingerprint(slice, marketStructure, atr, priceAction, liquidity, lookbackFailureBars)
        val key = CacheKey(cleanSymbol, timeframe)
        val existing = cache[key]
        if (existing != null &&
            existing.evalIndex == effectiveIdx &&
            existing.fingerprint == fp &&
            existing.candlesSnapshot == slice
        ) {
            existing.lastAccessNanos = System.nanoTime()
            cacheHitCount.incrementAndGet()
            return existing.result
        }

        val result = analyze(
            candles = slice,
            marketStructure = marketStructure,
            atr = atr,
            volumeSma20 = volumeSma20,
            timeframe = timeframe,
            evalIndex = effectiveIdx,
            priceAction = priceAction,
            liquidity = liquidity,
            symbol = cleanSymbol,
            nowMillis = nowMillis,
            allowStaleHistorical = true,
            lookbackFailureBars = lookbackFailureBars
        )
        cache[key] = CacheEntry(
            candlesSnapshot = slice,
            evalIndex = effectiveIdx,
            fingerprint = fp,
            result = result,
            lastAccessNanos = System.nanoTime()
        )
        evictIfNeeded()
        return result
    }

    fun analyze(
        candles: List<Candle>,
        marketStructure: MarketStructureEngine.CausalStructureResult,
        atr: Double,
        volumeSma20: List<Double?>,
        timeframe: Timeframe = Timeframe.M15,
        evalIndex: Int = candles.lastIndex,
        priceAction: PriceActionSetup? = null,
        liquidity: LiquidityAnalysis? = null,
        symbol: String = "",
        nowMillis: Long? = null,
        allowStaleHistorical: Boolean = true,
        lookbackFailureBars: Int = DEFAULT_LOOKBACK_FAILURE_BARS
    ): FailedBreakoutAnalysis {
        computationCount.incrementAndGet()
        val effectiveEvalIndex = resolveEffectiveEvalIndex(candles, evalIndex, nowMillis, allowStaleHistorical)
        if (candles.isEmpty() || effectiveEvalIndex < 15 || effectiveEvalIndex > candles.lastIndex) {
            return FailedBreakoutAnalysis(
                timeframe = timeframe,
                latestEvent = null,
                recentEvents = emptyList(),
                hasActiveBullTrap = false,
                hasActiveBearTrap = false,
                dataQuality = ModuleDataQuality.UNAVAILABLE,
                summary = "Unavailable — insufficient closed history for failed breakout detection"
            )
        }

        val current = candles[effectiveEvalIndex]
        if (!current.close.isFinite() || current.close <= 0.0) {
            return FailedBreakoutAnalysis(
                timeframe = timeframe,
                latestEvent = null,
                recentEvents = emptyList(),
                hasActiveBullTrap = false,
                hasActiveBearTrap = false,
                dataQuality = ModuleDataQuality.UNAVAILABLE,
                summary = "Unavailable — invalid candle close price"
            )
        }

        val safeAtr = atr.takeIf { it.isFinite() && it > 0.0 }?.coerceAtLeast(current.close * 0.001)
            ?: (current.close * 0.005).coerceAtLeast(1e-9)
        val clusterTol = max(current.close * 0.0025, safeAtr * 0.28)
        val cleanSymbol = symbol.trim().uppercase()

        val resistanceLevels = collectCandidateLevels(
            candles = candles,
            effectiveEvalIndex = effectiveEvalIndex,
            isResistance = true,
            marketStructure = marketStructure,
            priceAction = priceAction,
            liquidity = liquidity,
            clusterTol = clusterTol
        )
        val supportLevels = collectCandidateLevels(
            candles = candles,
            effectiveEvalIndex = effectiveEvalIndex,
            isResistance = false,
            marketStructure = marketStructure,
            priceAction = priceAction,
            liquidity = liquidity,
            clusterTol = clusterTol
        )

        val detected = mutableListOf<FailedBreakoutEvent>()
        for (lvl in resistanceLevels) {
            detected += detectFailuresForLevel(
                symbol = cleanSymbol,
                timeframe = timeframe,
                candles = candles,
                volumeSma20 = volumeSma20,
                level = lvl,
                isResistance = true,
                effectiveEvalIndex = effectiveEvalIndex,
                safeAtr = safeAtr,
                clusterTol = clusterTol,
                liquidity = liquidity,
                lookbackFailureBars = lookbackFailureBars
            )
        }
        for (lvl in supportLevels) {
            detected += detectFailuresForLevel(
                symbol = cleanSymbol,
                timeframe = timeframe,
                candles = candles,
                volumeSma20 = volumeSma20,
                level = lvl,
                isResistance = false,
                effectiveEvalIndex = effectiveEvalIndex,
                safeAtr = safeAtr,
                clusterTol = clusterTol,
                liquidity = liquidity,
                lookbackFailureBars = lookbackFailureBars
            )
        }

        // Deduplicate across levels by (direction, failureBarIndex) and (direction, breakoutBarIndex)
        val deduplicated = deduplicateEvents(detected)
        val latest = deduplicated.firstOrNull()
        val hasBullTrap = deduplicated.any { it.isBullTrap && it.ageBars <= 3 }
        val hasBearTrap = deduplicated.any { it.isBearTrap && it.ageBars <= 3 }

        val summary = when {
            latest == null -> "No recent failed breakouts or bull/bear traps detected"
            else -> "${latest.type.label} @ ${formatPrice(latest.levelPrice)} (${latest.confirmationStatus.label}, ${latest.ageBars}b ago)"
        }

        return FailedBreakoutAnalysis(
            timeframe = timeframe,
            latestEvent = latest,
            recentEvents = deduplicated,
            hasActiveBullTrap = hasBullTrap,
            hasActiveBearTrap = hasBearTrap,
            dataQuality = ModuleDataQuality.VALID,
            summary = summary
        )
    }

    private data class CandidateLevel(
        val price: Double,
        val knownAtBar: Int,
        val source: String,
        val priority: Int
    )

    private fun collectCandidateLevels(
        candles: List<Candle>,
        effectiveEvalIndex: Int,
        isResistance: Boolean,
        marketStructure: MarketStructureEngine.CausalStructureResult,
        priceAction: PriceActionSetup?,
        liquidity: LiquidityAnalysis?,
        clusterTol: Double
    ): List<CandidateLevel> {
        val raw = mutableListOf<CandidateLevel>()
        if (isResistance) {
            marketStructure.externalPivotHighs
                .filter { it.first in 0..(effectiveEvalIndex - 3) }
                .forEach { (idx, price) ->
                    raw += CandidateLevel(price, idx + 3, "External Swing High", priority = 4)
                }
            marketStructure.pivotHighs
                .filter { it.first in 0..(effectiveEvalIndex - 2) }
                .forEach { (idx, price) ->
                    raw += CandidateLevel(price, idx + 2, "Swing High", priority = 3)
                }
            priceAction?.resistanceLevels
                ?.filter { !it.isInvalidated }
                ?.forEach { lvl ->
                    val estKnown = estimatePriorLevelBar(candles, effectiveEvalIndex, lvl.price, clusterTol, lvl.lastReactionAgeBars)
                    if (estKnown < effectiveEvalIndex) {
                        raw += CandidateLevel(lvl.price, estKnown, "Resistance Zone", priority = 2)
                    }
                }
            liquidity?.previousDayHigh?.let { pdh ->
                val estKnown = estimatePriorBucketBar(candles, effectiveEvalIndex, pdh, clusterTol)
                raw += CandidateLevel(pdh, estKnown, "Prev Day High", priority = 4)
            }
            liquidity?.previousSessionHigh?.let { psh ->
                val estKnown = estimatePriorBucketBar(candles, effectiveEvalIndex, psh, clusterTol)
                raw += CandidateLevel(psh, estKnown, "Prev Session High", priority = 3)
            }
            liquidity?.equalHighs?.forEach { eqh ->
                val estKnown = estimatePriorBucketBar(candles, effectiveEvalIndex, eqh.price, clusterTol)
                raw += CandidateLevel(eqh.price, estKnown, "Equal Highs BSL", priority = 3)
            }
        } else {
            marketStructure.externalPivotLows
                .filter { it.first in 0..(effectiveEvalIndex - 3) }
                .forEach { (idx, price) ->
                    raw += CandidateLevel(price, idx + 3, "External Swing Low", priority = 4)
                }
            marketStructure.pivotLows
                .filter { it.first in 0..(effectiveEvalIndex - 2) }
                .forEach { (idx, price) ->
                    raw += CandidateLevel(price, idx + 2, "Swing Low", priority = 3)
                }
            priceAction?.supportLevels
                ?.filter { !it.isInvalidated }
                ?.forEach { lvl ->
                    val estKnown = estimatePriorLevelBar(candles, effectiveEvalIndex, lvl.price, clusterTol, lvl.lastReactionAgeBars)
                    if (estKnown < effectiveEvalIndex) {
                        raw += CandidateLevel(lvl.price, estKnown, "Support Zone", priority = 2)
                    }
                }
            liquidity?.previousDayLow?.let { pdl ->
                val estKnown = estimatePriorBucketBar(candles, effectiveEvalIndex, pdl, clusterTol)
                raw += CandidateLevel(pdl, estKnown, "Prev Day Low", priority = 4)
            }
            liquidity?.previousSessionLow?.let { psl ->
                val estKnown = estimatePriorBucketBar(candles, effectiveEvalIndex, psl, clusterTol)
                raw += CandidateLevel(psl, estKnown, "Prev Session Low", priority = 3)
            }
            liquidity?.equalLows?.forEach { eql ->
                val estKnown = estimatePriorBucketBar(candles, effectiveEvalIndex, eql.price, clusterTol)
                raw += CandidateLevel(eql.price, estKnown, "Equal Lows SSL", priority = 3)
            }
        }

        if (raw.isEmpty()) return emptyList()
        val sorted = raw.filter { it.price.isFinite() && it.price > 0.0 }.sortedBy { it.price }
        val clusters = mutableListOf<MutableList<CandidateLevel>>()
        for (item in sorted) {
            val lastCluster = clusters.lastOrNull()
            if (lastCluster != null && abs(item.price - lastCluster.first().price) <= clusterTol) {
                lastCluster += item
            } else {
                clusters += mutableListOf(item)
            }
        }
        return clusters.map { group ->
            val best = group.maxWith(compareBy<CandidateLevel>({ it.priority }, { -it.knownAtBar }))
            best.copy(knownAtBar = group.minOf { it.knownAtBar })
        }
    }

    private fun estimatePriorLevelBar(
        candles: List<Candle>,
        effectiveEvalIndex: Int,
        price: Double,
        tol: Double,
        reactionAgeBars: Int
    ): Int {
        val rawIdx = (effectiveEvalIndex - max(reactionAgeBars, 2)).coerceAtLeast(1)
        val firstTouch = (1..rawIdx).firstOrNull { idx ->
            candles[idx].high >= price - tol && candles[idx].low <= price + tol
        }
        return firstTouch ?: rawIdx
    }

    private fun estimatePriorBucketBar(
        candles: List<Candle>,
        effectiveEvalIndex: Int,
        price: Double,
        tol: Double
    ): Int {
        val searchEnd = (effectiveEvalIndex - 2).coerceAtLeast(1)
        val touch = (1..searchEnd).firstOrNull { idx ->
            candles[idx].high >= price - tol && candles[idx].low <= price + tol
        }
        return touch ?: 1
    }

    private fun detectFailuresForLevel(
        symbol: String,
        timeframe: Timeframe,
        candles: List<Candle>,
        volumeSma20: List<Double?>,
        level: CandidateLevel,
        isResistance: Boolean,
        effectiveEvalIndex: Int,
        safeAtr: Double,
        clusterTol: Double,
        liquidity: LiquidityAnalysis?,
        lookbackFailureBars: Int
    ): List<FailedBreakoutEvent> {
        val lPrice = level.price
        val breakoutCloseBuffer = max(safeAtr * 0.06, lPrice * 0.0004)
        val reclaimBuffer = max(safeAtr * 0.03, lPrice * 0.0002)
        val minTrapPierce = max(safeAtr * 0.25, lPrice * 0.0020)

        val scanStart = (effectiveEvalIndex - (lookbackFailureBars + 4))
            .coerceAtLeast(level.knownAtBar + 1)
            .coerceAtLeast(1)
        if (scanStart > effectiveEvalIndex) return emptyList()

        val events = mutableListOf<FailedBreakoutEvent>()
        var b = scanStart
        while (b <= effectiveEvalIndex) {
            val prevClose = candles[b - 1].close
            val bar = candles[b]

            if (isResistance) {
                val priorWasIntact = prevClose <= lPrice + breakoutCloseBuffer * 0.5
                if (!priorWasIntact) {
                    b++
                    continue
                }

                // Path 1: Closed-candle breakout above resistance followed by a closed candle back inside
                if (bar.close > lPrice + breakoutCloseBuffer) {
                    val maxFailIdx = min(b + 4, effectiveEvalIndex)
                    val failIdx = ((b + 1)..maxFailIdx).firstOrNull { f ->
                        candles[f].close < lPrice - reclaimBuffer
                    }
                    if (failIdx != null) {
                        val age = effectiveEvalIndex - failIdx
                        if (age <= lookbackFailureBars) {
                            val extremeHigh = (b..failIdx).maxOf { candles[it].high }
                            val pierceAtr = (extremeHigh - lPrice) / safeAtr
                            val maxWickRatio = (b..failIdx).maxOf { upperWickRatio(candles[it]) }
                            val volCtx = evaluateVolumeContext(volumeSma20, candles, b, failIdx)
                            val sweepCorroborated = matchesLiquiditySweep(
                                liquidity = liquidity,
                                levelPrice = lPrice,
                                expectBullishReclaim = false,
                                tol = clusterTol
                            )
                            val failBar = candles[failIdx]
                            val volConfirmed = volCtx.available && (volCtx.ratio ?: 0.0) >= 1.15
                            val decisiveReclaim = failBar.close < lPrice - max(safeAtr * 0.12, reclaimBuffer * 2.0)
                            val wickRejected = maxWickRatio >= 0.25 && pierceAtr >= 0.15
                            val isBullTrap = (wickRejected && pierceAtr >= 0.25) ||
                                (volConfirmed && !failBar.isBullish) ||
                                sweepCorroborated ||
                                (failIdx - b <= 2 && !failBar.isBullish && failBar.close < bar.open)

                            val confirmSignals = listOf(wickRejected, volConfirmed, sweepCorroborated, decisiveReclaim).count { it }
                            val status = if (confirmSignals >= 2 || (!volCtx.available && decisiveReclaim)) {
                                ConfirmationStatus.CONFIRMED
                            } else {
                                ConfirmationStatus.SUPPORTIVE
                            }
                            events += FailedBreakoutEvent(
                                eventKey = buildEventKey(symbol, timeframe, FailedBreakoutDirection.BEARISH_FAILURE, bar.openTime, lPrice),
                                type = FailedBreakoutType.FAILED_RESISTANCE_BREAKOUT,
                                direction = FailedBreakoutDirection.BEARISH_FAILURE,
                                levelPrice = lPrice,
                                levelSource = level.source,
                                confirmationStatus = status,
                                detectionTimestampMillis = failBar.closeTime,
                                breakoutBarIndex = b,
                                failureBarIndex = failIdx,
                                ageBars = age,
                                breakoutExtremePrice = extremeHigh,
                                breakoutClosePrice = bar.close,
                                failureClosePrice = failBar.close,
                                wickRejectionRatio = maxWickRatio,
                                pierceAtr = pierceAtr,
                                volumeRatio = volCtx.ratio,
                                volumeDataAvailable = volCtx.available,
                                corroboratedByLiquiditySweep = sweepCorroborated,
                                closedBackInside = true,
                                isBullTrap = isBullTrap,
                                isBearTrap = false,
                                reason = buildReason(
                                    type = FailedBreakoutType.FAILED_RESISTANCE_BREAKOUT,
                                    level = lPrice,
                                    source = level.source,
                                    barsHeld = failIdx - b,
                                    pierceAtr = pierceAtr,
                                    wickRatio = maxWickRatio,
                                    volCtx = volCtx,
                                    sweepCorroborated = sweepCorroborated
                                )
                            )
                        }
                        b = failIdx + 1
                        continue
                    }
                }

                // Path 2: Single-bar Bull Trap (significant stop-run pierce + strong wick rejection + close inside)
                val age = effectiveEvalIndex - b
                if (age <= lookbackFailureBars &&
                    bar.high >= lPrice + minTrapPierce &&
                    bar.close < lPrice - reclaimBuffer
                ) {
                    val range = (bar.high - bar.low).coerceAtLeast(1e-9)
                    val wickRatio = upperWickRatio(bar)
                    val closePos = (bar.close - bar.low) / range
                    val pierceAtr = (bar.high - lPrice) / safeAtr
                    val volCtx = evaluateVolumeContext(volumeSma20, candles, b, b)
                    val sweepCorroborated = matchesLiquiditySweep(
                        liquidity = liquidity,
                        levelPrice = lPrice,
                        expectBullishReclaim = false,
                        tol = clusterTol
                    )
                    val strongWick = wickRatio >= 0.40 || (!bar.isBullish && closePos <= 0.40 && wickRatio >= 0.28)
                    val contextOk = if (volCtx.available) {
                        (volCtx.ratio ?: 0.0) >= 1.10 || sweepCorroborated || pierceAtr >= 0.55
                    } else {
                        sweepCorroborated || (pierceAtr >= 0.35 && wickRatio >= 0.45)
                    }
                    if (strongWick && contextOk) {
                        val confirmSignals = listOf(
                            strongWick,
                            volCtx.available && (volCtx.ratio ?: 0.0) >= 1.15,
                            sweepCorroborated,
                            pierceAtr >= 0.35
                        ).count { it }
                        events += FailedBreakoutEvent(
                            eventKey = buildEventKey(symbol, timeframe, FailedBreakoutDirection.BEARISH_FAILURE, bar.openTime, lPrice),
                            type = FailedBreakoutType.BULL_TRAP,
                            direction = FailedBreakoutDirection.BEARISH_FAILURE,
                            levelPrice = lPrice,
                            levelSource = level.source,
                            confirmationStatus = if (confirmSignals >= 2) ConfirmationStatus.CONFIRMED else ConfirmationStatus.SUPPORTIVE,
                            detectionTimestampMillis = bar.closeTime,
                            breakoutBarIndex = b,
                            failureBarIndex = b,
                            ageBars = age,
                            breakoutExtremePrice = bar.high,
                            breakoutClosePrice = bar.close,
                            failureClosePrice = bar.close,
                            wickRejectionRatio = wickRatio,
                            pierceAtr = pierceAtr,
                            volumeRatio = volCtx.ratio,
                            volumeDataAvailable = volCtx.available,
                            corroboratedByLiquiditySweep = sweepCorroborated,
                            closedBackInside = true,
                            isBullTrap = true,
                            isBearTrap = false,
                            reason = buildReason(
                                type = FailedBreakoutType.BULL_TRAP,
                                level = lPrice,
                                source = level.source,
                                barsHeld = 0,
                                pierceAtr = pierceAtr,
                                wickRatio = wickRatio,
                                volCtx = volCtx,
                                sweepCorroborated = sweepCorroborated
                            )
                        )
                        b++
                        continue
                    }
                }
            } else {
                val priorWasIntact = prevClose >= lPrice - breakoutCloseBuffer * 0.5
                if (!priorWasIntact) {
                    b++
                    continue
                }

                // Path 1: Closed-candle breakdown below support followed by a closed candle back inside
                if (bar.close < lPrice - breakoutCloseBuffer) {
                    val maxFailIdx = min(b + 4, effectiveEvalIndex)
                    val failIdx = ((b + 1)..maxFailIdx).firstOrNull { f ->
                        candles[f].close > lPrice + reclaimBuffer
                    }
                    if (failIdx != null) {
                        val age = effectiveEvalIndex - failIdx
                        if (age <= lookbackFailureBars) {
                            val extremeLow = (b..failIdx).minOf { candles[it].low }
                            val pierceAtr = (lPrice - extremeLow) / safeAtr
                            val maxWickRatio = (b..failIdx).maxOf { lowerWickRatio(candles[it]) }
                            val volCtx = evaluateVolumeContext(volumeSma20, candles, b, failIdx)
                            val sweepCorroborated = matchesLiquiditySweep(
                                liquidity = liquidity,
                                levelPrice = lPrice,
                                expectBullishReclaim = true,
                                tol = clusterTol
                            )
                            val failBar = candles[failIdx]
                            val volConfirmed = volCtx.available && (volCtx.ratio ?: 0.0) >= 1.15
                            val decisiveReclaim = failBar.close > lPrice + max(safeAtr * 0.12, reclaimBuffer * 2.0)
                            val wickRejected = maxWickRatio >= 0.25 && pierceAtr >= 0.15
                            val isBearTrap = (wickRejected && pierceAtr >= 0.25) ||
                                (volConfirmed && failBar.isBullish) ||
                                sweepCorroborated ||
                                (failIdx - b <= 2 && failBar.isBullish && failBar.close > bar.open)

                            val confirmSignals = listOf(wickRejected, volConfirmed, sweepCorroborated, decisiveReclaim).count { it }
                            val status = if (confirmSignals >= 2 || (!volCtx.available && decisiveReclaim)) {
                                ConfirmationStatus.CONFIRMED
                            } else {
                                ConfirmationStatus.SUPPORTIVE
                            }
                            events += FailedBreakoutEvent(
                                eventKey = buildEventKey(symbol, timeframe, FailedBreakoutDirection.BULLISH_FAILURE, bar.openTime, lPrice),
                                type = FailedBreakoutType.FAILED_SUPPORT_BREAKDOWN,
                                direction = FailedBreakoutDirection.BULLISH_FAILURE,
                                levelPrice = lPrice,
                                levelSource = level.source,
                                confirmationStatus = status,
                                detectionTimestampMillis = failBar.closeTime,
                                breakoutBarIndex = b,
                                failureBarIndex = failIdx,
                                ageBars = age,
                                breakoutExtremePrice = extremeLow,
                                breakoutClosePrice = bar.close,
                                failureClosePrice = failBar.close,
                                wickRejectionRatio = maxWickRatio,
                                pierceAtr = pierceAtr,
                                volumeRatio = volCtx.ratio,
                                volumeDataAvailable = volCtx.available,
                                corroboratedByLiquiditySweep = sweepCorroborated,
                                closedBackInside = true,
                                isBullTrap = false,
                                isBearTrap = isBearTrap,
                                reason = buildReason(
                                    type = FailedBreakoutType.FAILED_SUPPORT_BREAKDOWN,
                                    level = lPrice,
                                    source = level.source,
                                    barsHeld = failIdx - b,
                                    pierceAtr = pierceAtr,
                                    wickRatio = maxWickRatio,
                                    volCtx = volCtx,
                                    sweepCorroborated = sweepCorroborated
                                )
                            )
                        }
                        b = failIdx + 1
                        continue
                    }
                }

                // Path 2: Single-bar Bear Trap (significant stop-run pierce below support + strong lower wick + close inside)
                val age = effectiveEvalIndex - b
                if (age <= lookbackFailureBars &&
                    bar.low <= lPrice - minTrapPierce &&
                    bar.close > lPrice + reclaimBuffer
                ) {
                    val range = (bar.high - bar.low).coerceAtLeast(1e-9)
                    val wickRatio = lowerWickRatio(bar)
                    val closePos = (bar.close - bar.low) / range
                    val pierceAtr = (lPrice - bar.low) / safeAtr
                    val volCtx = evaluateVolumeContext(volumeSma20, candles, b, b)
                    val sweepCorroborated = matchesLiquiditySweep(
                        liquidity = liquidity,
                        levelPrice = lPrice,
                        expectBullishReclaim = true,
                        tol = clusterTol
                    )
                    val strongWick = wickRatio >= 0.40 || (bar.isBullish && closePos >= 0.60 && wickRatio >= 0.28)
                    val contextOk = if (volCtx.available) {
                        (volCtx.ratio ?: 0.0) >= 1.10 || sweepCorroborated || pierceAtr >= 0.55
                    } else {
                        sweepCorroborated || (pierceAtr >= 0.35 && wickRatio >= 0.45)
                    }
                    if (strongWick && contextOk) {
                        val confirmSignals = listOf(
                            strongWick,
                            volCtx.available && (volCtx.ratio ?: 0.0) >= 1.15,
                            sweepCorroborated,
                            pierceAtr >= 0.35
                        ).count { it }
                        events += FailedBreakoutEvent(
                            eventKey = buildEventKey(symbol, timeframe, FailedBreakoutDirection.BULLISH_FAILURE, bar.openTime, lPrice),
                            type = FailedBreakoutType.BEAR_TRAP,
                            direction = FailedBreakoutDirection.BULLISH_FAILURE,
                            levelPrice = lPrice,
                            levelSource = level.source,
                            confirmationStatus = if (confirmSignals >= 2) ConfirmationStatus.CONFIRMED else ConfirmationStatus.SUPPORTIVE,
                            detectionTimestampMillis = bar.closeTime,
                            breakoutBarIndex = b,
                            failureBarIndex = b,
                            ageBars = age,
                            breakoutExtremePrice = bar.low,
                            breakoutClosePrice = bar.close,
                            failureClosePrice = bar.close,
                            wickRejectionRatio = wickRatio,
                            pierceAtr = pierceAtr,
                            volumeRatio = volCtx.ratio,
                            volumeDataAvailable = volCtx.available,
                            corroboratedByLiquiditySweep = sweepCorroborated,
                            closedBackInside = true,
                            isBullTrap = false,
                            isBearTrap = true,
                            reason = buildReason(
                                type = FailedBreakoutType.BEAR_TRAP,
                                level = lPrice,
                                source = level.source,
                                barsHeld = 0,
                                pierceAtr = pierceAtr,
                                wickRatio = wickRatio,
                                volCtx = volCtx,
                                sweepCorroborated = sweepCorroborated
                            )
                        )
                        b++
                        continue
                    }
                }
            }
            b++
        }
        return events
    }

    private data class VolumeContext(
        val available: Boolean,
        val ratio: Double?
    )

    private fun evaluateVolumeContext(
        volumeSma20: List<Double?>,
        candles: List<Candle>,
        breakoutIdx: Int,
        failIdx: Int
    ): VolumeContext {
        val peakVol = (breakoutIdx..failIdx).maxOf { candles[it].volume }
        val sma = volumeSma20.getOrNull(failIdx) ?: volumeSma20.getOrNull(breakoutIdx)
        val validSma = sma?.takeIf { it.isFinite() && it > 0.0 }
        return if (validSma != null && peakVol.isFinite() && peakVol > 0.0) {
            VolumeContext(available = true, ratio = peakVol / validSma)
        } else {
            VolumeContext(available = false, ratio = null)
        }
    }

    private fun matchesLiquiditySweep(
        liquidity: LiquidityAnalysis?,
        levelPrice: Double,
        expectBullishReclaim: Boolean,
        tol: Double
    ): Boolean {
        val sweep = liquidity?.latestSweep ?: return false
        return sweep.isBullishReclaim == expectBullishReclaim &&
            abs(sweep.levelPrice - levelPrice) <= tol * 1.5
    }

    private fun levelSourcePriority(source: String): Int = when {
        source.startsWith("External Swing") || source.startsWith("Prev Day") -> 4
        source.startsWith("Swing ") || source.startsWith("Equal ") || source.startsWith("Prev Session") -> 3
        else -> 2
    }

    private fun deduplicateEvents(events: List<FailedBreakoutEvent>): List<FailedBreakoutEvent> {
        if (events.size <= 1) return events.sortedByDescending { it.failureBarIndex }
        val eventComparator = compareBy<FailedBreakoutEvent>(
            { it.confirmationStatus == ConfirmationStatus.CONFIRMED },
            { it.corroboratedByLiquiditySweep },
            { levelSourcePriority(it.levelSource) },
            { if (it.direction == FailedBreakoutDirection.BEARISH_FAILURE) it.levelPrice else -it.levelPrice },
            { it.pierceAtr }
        )
        val byFailureBar = events
            .groupBy { Triple(it.direction, it.failureBarIndex, it.type) }
            .values
            .map { group -> group.maxWith(eventComparator) }
        val byBreakoutCycle = byFailureBar
            .groupBy { it.direction to it.breakoutBarIndex }
            .values
            .map { group -> group.maxWith(eventComparator) }
        return byBreakoutCycle.sortedWith(
            compareByDescending<FailedBreakoutEvent> { it.failureBarIndex }
                .thenByDescending { levelSourcePriority(it.levelSource) }
                .thenByDescending { it.pierceAtr }
        )
    }

    private fun upperWickRatio(c: Candle): Double {
        val range = (c.high - c.low).coerceAtLeast(1e-9)
        return ((c.high - max(c.open, c.close)) / range).coerceIn(0.0, 1.0)
    }

    private fun lowerWickRatio(c: Candle): Double {
        val range = (c.high - c.low).coerceAtLeast(1e-9)
        return ((min(c.open, c.close) - c.low) / range).coerceIn(0.0, 1.0)
    }

    private fun buildEventKey(
        symbol: String,
        timeframe: Timeframe,
        direction: FailedBreakoutDirection,
        breakoutOpenTimeMillis: Long,
        level: Double
    ): String {
        val prefix = if (symbol.isBlank()) "GLOBAL" else symbol
        return "${prefix}_${timeframe.code}_${direction.name}_${breakoutOpenTimeMillis}_${String.format(Locale.US, "%.4f", level)}"
    }

    private fun buildReason(
        type: FailedBreakoutType,
        level: Double,
        source: String,
        barsHeld: Int,
        pierceAtr: Double,
        wickRatio: Double,
        volCtx: VolumeContext,
        sweepCorroborated: Boolean
    ): String = buildString {
        append("${type.label} at $source @ ${formatPrice(level)}")
        if (barsHeld == 0) {
            append(" (single-bar stop-run reclaim")
        } else {
            append(" (closed back inside after ${barsHeld}b")
        }
        append(" • ${String.format(Locale.US, "%.2f", pierceAtr)}x ATR pierce")
        append(" • ${String.format(Locale.US, "%.0f", wickRatio * 100)}% wick rejection")
        if (volCtx.available && volCtx.ratio != null) {
            append(" • ${String.format(Locale.US, "%.2f", volCtx.ratio)}x vol")
        } else {
            append(" • vol N/A")
        }
        if (sweepCorroborated) {
            append(" • Liquidity Sweep matched")
        }
        append(")")
    }

    private fun resolveEffectiveEvalIndex(
        candles: List<Candle>,
        evalIndex: Int,
        nowMillis: Long?,
        allowStaleHistorical: Boolean
    ): Int {
        if (candles.isEmpty()) return -1
        val clamped = evalIndex.coerceAtMost(candles.lastIndex)
        if (clamped < 0) return -1
        if (nowMillis == null || allowStaleHistorical) return clamped
        var idx = clamped
        while (idx >= 0 && candles[idx].closeTime > nowMillis) {
            idx--
        }
        return idx
    }

    private fun computeContextFingerprint(
        candles: List<Candle>,
        ms: MarketStructureEngine.CausalStructureResult,
        atr: Double,
        pa: PriceActionSetup?,
        liq: LiquidityAnalysis?,
        lookbackFailureBars: Int
    ): Long {
        var h = 0x9E3779B97F4A7C15UL.toLong() xor candles.size.toLong() xor lookbackFailureBars.toLong()
        val m1 = 0x9E3779B97F4A7C15UL.toLong()
        val m2 = 0xBF58476D1CE4E5B9UL.toLong()
        for (c in candles) {
            h = (h * m1) xor c.openTime
            h = (h * m2) xor c.closeTime
            h = (h * m1) xor c.high.toRawBits()
            h = (h * m2) xor c.low.toRawBits()
            h = (h * m1) xor c.close.toRawBits()
            h = (h * m2) xor c.volume.toRawBits()
        }
        h = (h * m1) xor atr.toRawBits()
        ms.externalPivotHighs.lastOrNull()?.let { h = (h * m2) xor it.first.toLong() xor it.second.toRawBits() }
        ms.externalPivotLows.lastOrNull()?.let { h = (h * m2) xor it.first.toLong() xor it.second.toRawBits() }
        ms.pivotHighs.lastOrNull()?.let { h = (h * m1) xor it.first.toLong() xor it.second.toRawBits() }
        ms.pivotLows.lastOrNull()?.let { h = (h * m1) xor it.first.toLong() xor it.second.toRawBits() }
        pa?.resistanceLevels?.firstOrNull()?.let { h = (h * m2) xor it.price.toRawBits() }
        pa?.supportLevels?.firstOrNull()?.let { h = (h * m2) xor it.price.toRawBits() }
        liq?.latestSweep?.let { h = (h * m1) xor it.levelPrice.toRawBits() xor it.sweepBarAge.toLong() }
        return h
    }

    private fun evictIfNeeded() {
        if (cache.size <= MAX_CACHE_ENTRIES) return
        synchronized(evictionLock) {
            val snapshot = cache.entries.map { it.key to it.value.lastAccessNanos }
            if (snapshot.size <= MAX_CACHE_ENTRIES) return
            val excess = snapshot.size - MAX_CACHE_ENTRIES
            snapshot.sortedBy { it.second }
                .take(excess)
                .forEach { (victimKey, _) -> cache.remove(victimKey) }
        }
    }
}
