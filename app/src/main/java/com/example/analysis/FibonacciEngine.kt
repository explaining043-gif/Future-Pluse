package com.example.analysis

import com.example.model.Candle
import com.example.model.FibConfluenceZone
import com.example.model.FibGoldenPocket
import com.example.model.FibLevel
import com.example.model.FibLevelKind
import com.example.model.FibPriceInteraction
import com.example.model.FibSwingDirection
import com.example.model.FibonacciAnalysis
import com.example.model.LiquidityAnalysis
import com.example.model.ModuleDataQuality
import com.example.model.PriceActionSetup
import com.example.model.SmartMoneyAnalysis
import com.example.model.Timeframe
import com.example.model.VwapAnalysis
import com.example.ui.components.formatPrice
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Strictly causal Fibonacci Analysis Engine integrated with [MarketStructureEngine].
 * - Uses only confirmed historical swing highs & swing lows (`<= evalIndex - rightBars`).
 * - Never inspects future/unclosed candles; confirmed swing anchors do not repaint while active.
 * - Computes Retracements (0.382, 0.500, 0.618, 0.786), Golden Pocket (0.618-0.650),
 *   Extensions (1.272, 1.618, 2.618), level distances, price interaction states
 *   (Approaching / Touching / Rejecting), and institutional confluence zones.
 */
object FibonacciEngine {

    private val RETRACEMENT_RATIOS = listOf(0.382, 0.500, 0.618, 0.786)
    private val EXTENSION_RATIOS = listOf(1.272, 1.618, 2.618)
    private const val GOLDEN_POCKET_START = 0.618
    private const val GOLDEN_POCKET_END = 0.650
    private const val MAX_CACHE_ENTRIES = 256

    private data class CacheKey(
        val symbol: String,
        val timeframe: Timeframe
    )

    private class CacheEntry(
        val candlesSnapshot: List<Candle>,
        val evalIndex: Int,
        val fingerprint: Long,
        val result: FibonacciAnalysis,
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
        evalIndex: Int = candles.lastIndex,
        priceAction: PriceActionSetup? = null,
        smc: SmartMoneyAnalysis? = null,
        liquidity: LiquidityAnalysis? = null,
        vwap: VwapAnalysis? = null,
        nowMillis: Long? = null,
        allowStaleHistorical: Boolean = true
    ): FibonacciAnalysis {
        val cleanSymbol = symbol.trim().uppercase()
        val effectiveIdx = resolveEffectiveEvalIndex(candles, evalIndex, nowMillis, allowStaleHistorical)
        if (cleanSymbol.isBlank() || effectiveIdx < 0) {
            return analyze(
                candles = candles,
                marketStructure = marketStructure,
                atr = atr,
                timeframe = timeframe,
                evalIndex = evalIndex,
                priceAction = priceAction,
                smc = smc,
                liquidity = liquidity,
                vwap = vwap,
                nowMillis = nowMillis,
                allowStaleHistorical = allowStaleHistorical
            )
        }

        val slice = candles.subList(0, effectiveIdx + 1).toList()
        val fp = computeContextFingerprint(slice, marketStructure, atr, priceAction, smc, liquidity, vwap)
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
            timeframe = timeframe,
            evalIndex = effectiveIdx,
            priceAction = priceAction,
            smc = smc,
            liquidity = liquidity,
            vwap = vwap,
            nowMillis = nowMillis,
            allowStaleHistorical = true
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
        timeframe: Timeframe = Timeframe.M15,
        evalIndex: Int = candles.lastIndex,
        priceAction: PriceActionSetup? = null,
        smc: SmartMoneyAnalysis? = null,
        liquidity: LiquidityAnalysis? = null,
        vwap: VwapAnalysis? = null,
        nowMillis: Long? = null,
        allowStaleHistorical: Boolean = true
    ): FibonacciAnalysis {
        computationCount.incrementAndGet()
        val effectiveEvalIndex = resolveEffectiveEvalIndex(candles, evalIndex, nowMillis, allowStaleHistorical)
        if (candles.isEmpty() || effectiveEvalIndex < 15 || effectiveEvalIndex > candles.lastIndex) {
            return unavailable(timeframe, "Unavailable — insufficient closed candles for Fibonacci analysis")
        }

        val current = candles[effectiveEvalIndex]
        if (!current.close.isFinite() || current.close <= 0.0) {
            return unavailable(timeframe, "Unavailable — invalid closed price for Fibonacci analysis")
        }
        val prev = candles.getOrNull(effectiveEvalIndex - 1)
        val safeAtr = atr.takeIf { it.isFinite() && it > 0.0 }?.coerceAtLeast(current.close * 0.001)
            ?: (current.close * 0.005).coerceAtLeast(1e-9)
        val minSwingSpan = max(safeAtr * 0.25, current.close * 0.001)

        // Prefer External confirmed swings for non-repainting structural legs; fall back to Internal confirmed swings
        val externalAnchor = selectSwingPair(
            highs = marketStructure.externalPivotHighs.filter { it.first in 0..effectiveEvalIndex },
            lows = marketStructure.externalPivotLows.filter { it.first in 0..effectiveEvalIndex },
            minSwingSpan = minSwingSpan,
            confirmationLagBars = 3
        )
        val anchor = externalAnchor ?: selectSwingPair(
            highs = marketStructure.pivotHighs.filter { it.first in 0..effectiveEvalIndex },
            lows = marketStructure.pivotLows.filter { it.first in 0..effectiveEvalIndex },
            minSwingSpan = minSwingSpan,
            confirmationLagBars = 2
        ) ?: return unavailable(timeframe, "Unavailable — no confirmed swing high/low anchor pair")

        val swingHighPrice = anchor.high.second
        val swingLowPrice = anchor.low.second
        val range = swingHighPrice - swingLowPrice
        if (!range.isFinite() || range <= 0.0) {
            return unavailable(timeframe, "Unavailable — degenerate swing range")
        }

        val direction = anchor.direction
        val evaluatedPrice = current.close
        val touchTol = max(evaluatedPrice * 0.0020, safeAtr * 0.25)
        val approachTol = max(evaluatedPrice * 0.0075, safeAtr * 0.85)
        val confluenceTol = max(evaluatedPrice * 0.0045, safeAtr * 0.55)

        val confluenceTargets = collectConfluenceTargets(
            priceAction = priceAction,
            smc = smc,
            liquidity = liquidity,
            vwap = vwap
        )
        val confluenceZones = mutableListOf<FibConfluenceZone>()

        val retracementLevels = RETRACEMENT_RATIOS.map { ratio ->
            val levelPrice = if (direction == FibSwingDirection.BULLISH) {
                swingHighPrice - range * ratio
            } else {
                swingLowPrice + range * ratio
            }
            val label = formatRatioLabel(ratio)
            val isSupportReaction = direction == FibSwingDirection.BULLISH
            val interaction = classifyLevelInteraction(
                levelPrice = levelPrice,
                current = current,
                prev = prev,
                safeAtr = safeAtr,
                touchTol = touchTol,
                approachTol = approachTol,
                expectBounceUp = isSupportReaction
            )
            val notes = matchConfluence(
                fibLabel = label,
                fibPrice = levelPrice,
                interaction = interaction,
                confluenceTol = confluenceTol,
                safeAtr = safeAtr,
                targets = confluenceTargets,
                outZones = confluenceZones
            )
            FibLevel(
                ratio = ratio,
                label = label,
                kind = FibLevelKind.RETRACEMENT,
                price = levelPrice,
                distancePct = distancePct(evaluatedPrice, levelPrice),
                distanceAtr = abs(evaluatedPrice - levelPrice) / safeAtr,
                interaction = interaction,
                confluenceNotes = notes
            )
        }

        val gp618 = if (direction == FibSwingDirection.BULLISH) {
            swingHighPrice - range * GOLDEN_POCKET_START
        } else {
            swingLowPrice + range * GOLDEN_POCKET_START
        }
        val gp650 = if (direction == FibSwingDirection.BULLISH) {
            swingHighPrice - range * GOLDEN_POCKET_END
        } else {
            swingLowPrice + range * GOLDEN_POCKET_END
        }
        val gpLower = min(gp618, gp650)
        val gpUpper = max(gp618, gp650)
        val gpMid = (gpLower + gpUpper) * 0.5
        val isInGp = evaluatedPrice in gpLower..gpUpper
        val gpDist = when {
            isInGp -> 0.0
            evaluatedPrice < gpLower -> gpLower - evaluatedPrice
            else -> evaluatedPrice - gpUpper
        }
        val prevGpDist = prev?.let {
            when {
                it.close in gpLower..gpUpper -> 0.0
                it.close < gpLower -> gpLower - it.close
                else -> it.close - gpUpper
            }
        }
        val gpInteraction = classifyZoneInteraction(
            zoneLower = gpLower,
            zoneUpper = gpUpper,
            current = current,
            prevDist = prevGpDist,
            currDist = gpDist,
            safeAtr = safeAtr,
            touchTol = touchTol * 0.5,
            approachTol = approachTol,
            expectBounceUp = direction == FibSwingDirection.BULLISH
        )
        val gpNotes = matchZoneConfluence(
            fibLabel = "Golden Pocket (0.618-0.650)",
            zoneLower = gpLower,
            zoneUpper = gpUpper,
            zoneMid = gpMid,
            interaction = gpInteraction,
            confluenceTol = confluenceTol,
            safeAtr = safeAtr,
            targets = confluenceTargets,
            outZones = confluenceZones
        )
        val goldenPocket = FibGoldenPocket(
            lowerPrice = gpLower,
            upperPrice = gpUpper,
            midpoint = gpMid,
            distancePct = (gpDist / evaluatedPrice) * 100.0,
            distanceAtr = gpDist / safeAtr,
            isPriceInside = isInGp,
            interaction = gpInteraction,
            confluenceNotes = gpNotes
        )

        val extensionLevels = EXTENSION_RATIOS.map { ratio ->
            val levelPrice = if (direction == FibSwingDirection.BULLISH) {
                swingLowPrice + range * ratio
            } else {
                swingHighPrice - range * ratio
            }
            val label = formatRatioLabel(ratio)
            // Extensions act as exhaustion / target resistance above bullish swing, support below bearish swing
            val expectBounceUp = direction == FibSwingDirection.BEARISH
            val interaction = classifyLevelInteraction(
                levelPrice = levelPrice,
                current = current,
                prev = prev,
                safeAtr = safeAtr,
                touchTol = touchTol,
                approachTol = approachTol,
                expectBounceUp = expectBounceUp
            )
            val notes = matchConfluence(
                fibLabel = label,
                fibPrice = levelPrice,
                interaction = interaction,
                confluenceTol = confluenceTol,
                safeAtr = safeAtr,
                targets = confluenceTargets,
                outZones = confluenceZones
            )
            FibLevel(
                ratio = ratio,
                label = label,
                kind = FibLevelKind.EXTENSION,
                price = levelPrice,
                distancePct = distancePct(evaluatedPrice, levelPrice),
                distanceAtr = abs(evaluatedPrice - levelPrice) / safeAtr,
                interaction = interaction,
                confluenceNotes = notes
            )
        }

        val allLevels = retracementLevels + extensionLevels
        val nearestLevel = allLevels.minByOrNull { it.distancePct }
        val activeFibLevel = allLevels
            .filter { it.interaction != FibPriceInteraction.NONE }
            .minWithOrNull(compareBy<FibLevel>({ interactionPriority(it.interaction) }, { it.distancePct }))

        val (activeInteraction, activeLabel) = when {
            goldenPocket.interaction == FibPriceInteraction.REJECTING ->
                FibPriceInteraction.REJECTING to "Golden Pocket (0.618-0.650)"
            activeFibLevel?.interaction == FibPriceInteraction.REJECTING ->
                FibPriceInteraction.REJECTING to activeFibLevel.label
            goldenPocket.interaction == FibPriceInteraction.TOUCHING ->
                FibPriceInteraction.TOUCHING to "Golden Pocket (0.618-0.650)"
            activeFibLevel != null ->
                activeFibLevel.interaction to activeFibLevel.label
            goldenPocket.interaction != FibPriceInteraction.NONE ->
                goldenPocket.interaction to "Golden Pocket (0.618-0.650)"
            else -> FibPriceInteraction.NONE to null
        }

        val distinctConfluences = confluenceZones
            .distinctBy { it.fibLabel to it.confluenceWith }
            .sortedBy { abs(it.fibPrice - evaluatedPrice) }
            .take(6)

        val summary = buildString {
            append("${direction.label} Fib (${formatPrice(swingLowPrice)} – ${formatPrice(swingHighPrice)})")
            if (activeLabel != null && activeInteraction != FibPriceInteraction.NONE) {
                append(" • ${activeInteraction.label} $activeLabel")
            } else if (nearestLevel != null) {
                append(" • Nearest ${nearestLevel.label} (${String.format(Locale.US, "%.2f", nearestLevel.distancePct)}%)")
            }
            if (distinctConfluences.isNotEmpty()) {
                append(" • ${distinctConfluences.size} confluence zone(s)")
            }
        }

        return FibonacciAnalysis(
            timeframe = timeframe,
            direction = direction,
            swingHighPrice = swingHighPrice,
            swingLowPrice = swingLowPrice,
            swingHighIndex = anchor.high.first,
            swingLowIndex = anchor.low.first,
            swingHighTimestampMillis = candles.getOrNull(anchor.high.first)?.closeTime,
            swingLowTimestampMillis = candles.getOrNull(anchor.low.first)?.closeTime,
            anchorConfirmedAtIndex = (max(anchor.high.first, anchor.low.first) + anchor.confirmationLagBars)
                .coerceAtMost(effectiveEvalIndex),
            evaluatedPrice = evaluatedPrice,
            retracementLevels = retracementLevels,
            goldenPocket = goldenPocket,
            extensionLevels = extensionLevels,
            nearestLevel = nearestLevel,
            activeInteraction = activeInteraction,
            activeInteractionLevel = activeLabel,
            confluenceZones = distinctConfluences,
            dataQuality = ModuleDataQuality.VALID,
            summary = summary
        )
    }

    private data class SelectedSwingAnchor(
        val low: Pair<Int, Double>,
        val high: Pair<Int, Double>,
        val direction: FibSwingDirection,
        val confirmationLagBars: Int
    )

    private fun selectSwingPair(
        highs: List<Pair<Int, Double>>,
        lows: List<Pair<Int, Double>>,
        minSwingSpan: Double,
        confirmationLagBars: Int
    ): SelectedSwingAnchor? {
        if (highs.isEmpty() || lows.isEmpty()) return null
        val lastHigh = highs.last()
        val lastLow = lows.last()

        return if (lastHigh.first > lastLow.first) {
            val validLow = if (lastHigh.second - lastLow.second >= minSwingSpan) {
                lastLow
            } else {
                lows.lastOrNull { it.first < lastHigh.first && (lastHigh.second - it.second) >= minSwingSpan }
            }
            if (validLow != null) {
                SelectedSwingAnchor(
                    low = validLow,
                    high = lastHigh,
                    direction = FibSwingDirection.BULLISH,
                    confirmationLagBars = confirmationLagBars
                )
            } else {
                val earlierHigh = highs.lastOrNull { it.first < lastLow.first && (it.second - lastLow.second) >= minSwingSpan }
                earlierHigh?.let {
                    SelectedSwingAnchor(
                        low = lastLow,
                        high = it,
                        direction = FibSwingDirection.BEARISH,
                        confirmationLagBars = confirmationLagBars
                    )
                }
            }
        } else if (lastLow.first > lastHigh.first) {
            val validHigh = if (lastHigh.second - lastLow.second >= minSwingSpan) {
                lastHigh
            } else {
                highs.lastOrNull { it.first < lastLow.first && (it.second - lastLow.second) >= minSwingSpan }
            }
            if (validHigh != null) {
                SelectedSwingAnchor(
                    low = lastLow,
                    high = validHigh,
                    direction = FibSwingDirection.BEARISH,
                    confirmationLagBars = confirmationLagBars
                )
            } else {
                val earlierLow = lows.lastOrNull { it.first < lastHigh.first && (lastHigh.second - it.second) >= minSwingSpan }
                earlierLow?.let {
                    SelectedSwingAnchor(
                        low = it,
                        high = lastHigh,
                        direction = FibSwingDirection.BULLISH,
                        confirmationLagBars = confirmationLagBars
                    )
                }
            }
        } else {
            null
        }
    }

    private fun classifyLevelInteraction(
        levelPrice: Double,
        current: Candle,
        prev: Candle?,
        safeAtr: Double,
        touchTol: Double,
        approachTol: Double,
        expectBounceUp: Boolean
    ): FibPriceInteraction {
        val lowerWick = min(current.open, current.close) - current.low
        val upperWick = current.high - max(current.open, current.close)
        val minRejWick = safeAtr * 0.15

        val rejecting = if (expectBounceUp) {
            current.low <= levelPrice + touchTol &&
                current.close > levelPrice &&
                (lowerWick >= minRejWick || current.isBullish)
        } else {
            current.high >= levelPrice - touchTol &&
                current.close < levelPrice &&
                (upperWick >= minRejWick || !current.isBullish)
        }
        if (rejecting) return FibPriceInteraction.REJECTING

        val touching = abs(current.close - levelPrice) <= touchTol ||
            (current.low <= levelPrice + touchTol * 0.5 && current.high >= levelPrice - touchTol * 0.5)
        if (touching) return FibPriceInteraction.TOUCHING

        val currDist = abs(current.close - levelPrice)
        val prevDist = prev?.let { abs(it.close - levelPrice) }
        val approaching = currDist <= approachTol &&
            (prevDist == null || currDist <= prevDist + safeAtr * 0.10)
        if (approaching) return FibPriceInteraction.APPROACHING

        return FibPriceInteraction.NONE
    }

    private fun classifyZoneInteraction(
        zoneLower: Double,
        zoneUpper: Double,
        current: Candle,
        prevDist: Double?,
        currDist: Double,
        safeAtr: Double,
        touchTol: Double,
        approachTol: Double,
        expectBounceUp: Boolean
    ): FibPriceInteraction {
        val lowerWick = min(current.open, current.close) - current.low
        val upperWick = current.high - max(current.open, current.close)
        val minRejWick = safeAtr * 0.15

        val rejecting = if (expectBounceUp) {
            current.low <= zoneUpper + touchTol &&
                current.close > zoneUpper &&
                (lowerWick >= minRejWick || current.isBullish)
        } else {
            current.high >= zoneLower - touchTol &&
                current.close < zoneLower &&
                (upperWick >= minRejWick || !current.isBullish)
        }
        if (rejecting) return FibPriceInteraction.REJECTING

        val overlapping = current.close in zoneLower..zoneUpper ||
            (current.low <= zoneUpper + touchTol && current.high >= zoneLower - touchTol)
        if (overlapping) return FibPriceInteraction.TOUCHING

        val approaching = currDist <= approachTol &&
            (prevDist == null || currDist <= prevDist + safeAtr * 0.10)
        if (approaching) return FibPriceInteraction.APPROACHING

        return FibPriceInteraction.NONE
    }

    private data class ConfluenceTarget(
        val label: String,
        val lower: Double,
        val upper: Double,
        val midpoint: Double
    )

    private fun collectConfluenceTargets(
        priceAction: PriceActionSetup?,
        smc: SmartMoneyAnalysis?,
        liquidity: LiquidityAnalysis?,
        vwap: VwapAnalysis?
    ): List<ConfluenceTarget> = buildList {
        priceAction?.resistanceLevels?.filter { !it.isInvalidated }?.forEach {
            add(ConfluenceTarget("Resistance (${it.sourceTimeframe.label})", it.price, it.price, it.price))
        }
        priceAction?.supportLevels?.filter { !it.isInvalidated }?.forEach {
            add(ConfluenceTarget("Support (${it.sourceTimeframe.label})", it.price, it.price, it.price))
        }
        if (priceAction != null && priceAction.resistanceLevels.isEmpty()) {
            priceAction.swingHighs.forEach { add(ConfluenceTarget("Swing High Resistance", it, it, it)) }
        }
        if (priceAction != null && priceAction.supportLevels.isEmpty()) {
            priceAction.swingLows.forEach { add(ConfluenceTarget("Swing Low Support", it, it, it)) }
        }
        smc?.activeOrderBlocks?.forEach {
            add(ConfluenceTarget("${it.direction.label} Order Block", it.lowPrice, it.highPrice, it.midpoint))
        }
        smc?.activeFvgs?.forEach {
            add(ConfluenceTarget("${it.direction.label} FVG", it.bottomPrice, it.topPrice, it.midpoint))
        }
        smc?.demandZones?.forEach {
            add(ConfluenceTarget("Demand Zone", it.lowPrice, it.highPrice, it.midpoint))
        }
        smc?.supplyZones?.forEach {
            add(ConfluenceTarget("Supply Zone", it.lowPrice, it.highPrice, it.midpoint))
        }
        liquidity?.previousDayHigh?.let { add(ConfluenceTarget("Prev Day High", it, it, it)) }
        liquidity?.previousDayLow?.let { add(ConfluenceTarget("Prev Day Low", it, it, it)) }
        liquidity?.previousSessionHigh?.let { add(ConfluenceTarget("Prev Session High", it, it, it)) }
        liquidity?.previousSessionLow?.let { add(ConfluenceTarget("Prev Session Low", it, it, it)) }
        liquidity?.equalHighs?.forEach { add(ConfluenceTarget("Equal Highs BSL", it.price, it.price, it.price)) }
        liquidity?.equalLows?.forEach { add(ConfluenceTarget("Equal Lows SSL", it.price, it.price, it.price)) }
        if (vwap != null && vwap.dataQuality != ModuleDataQuality.UNAVAILABLE) {
            add(ConfluenceTarget("Session VWAP", vwap.sessionVwap, vwap.sessionVwap, vwap.sessionVwap))
            vwap.anchoredVwap?.let { add(ConfluenceTarget("Anchored VWAP", it, it, it)) }
        }
    }

    private fun matchConfluence(
        fibLabel: String,
        fibPrice: Double,
        interaction: FibPriceInteraction,
        confluenceTol: Double,
        safeAtr: Double,
        targets: List<ConfluenceTarget>,
        outZones: MutableList<FibConfluenceZone>
    ): List<String> {
        val notes = mutableListOf<String>()
        for (target in targets) {
            val gap = when {
                fibPrice in target.lower..target.upper -> 0.0
                fibPrice < target.lower -> target.lower - fibPrice
                else -> fibPrice - target.upper
            }
            if (gap <= confluenceTol) {
                notes += target.label
                outZones += FibConfluenceZone(
                    fibLabel = fibLabel,
                    fibPrice = fibPrice,
                    confluenceWith = target.label,
                    zonePrice = (fibPrice + target.midpoint) * 0.5,
                    spreadAtr = gap / safeAtr,
                    interaction = interaction
                )
            }
        }
        return notes.distinct()
    }

    private fun matchZoneConfluence(
        fibLabel: String,
        zoneLower: Double,
        zoneUpper: Double,
        zoneMid: Double,
        interaction: FibPriceInteraction,
        confluenceTol: Double,
        safeAtr: Double,
        targets: List<ConfluenceTarget>,
        outZones: MutableList<FibConfluenceZone>
    ): List<String> {
        val notes = mutableListOf<String>()
        for (target in targets) {
            val overlaps = target.upper >= zoneLower - confluenceTol && target.lower <= zoneUpper + confluenceTol
            if (overlaps) {
                val gap = when {
                    target.midpoint in zoneLower..zoneUpper -> 0.0
                    target.midpoint < zoneLower -> zoneLower - target.midpoint
                    else -> target.midpoint - zoneUpper
                }
                notes += target.label
                outZones += FibConfluenceZone(
                    fibLabel = fibLabel,
                    fibPrice = zoneMid,
                    confluenceWith = target.label,
                    zonePrice = (zoneMid + target.midpoint) * 0.5,
                    spreadAtr = gap / safeAtr,
                    interaction = interaction
                )
            }
        }
        return notes.distinct()
    }

    private fun interactionPriority(interaction: FibPriceInteraction): Int = when (interaction) {
        FibPriceInteraction.REJECTING -> 0
        FibPriceInteraction.TOUCHING -> 1
        FibPriceInteraction.APPROACHING -> 2
        FibPriceInteraction.NONE -> 3
    }

    private fun formatRatioLabel(ratio: Double): String = String.format(Locale.US, "%.3f", ratio)

    private fun distancePct(price: Double, level: Double): Double =
        (abs(price - level) / price.coerceAtLeast(1e-9)) * 100.0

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

    private fun unavailable(timeframe: Timeframe, reason: String) = FibonacciAnalysis(
        timeframe = timeframe,
        direction = FibSwingDirection.NONE,
        swingHighPrice = null,
        swingLowPrice = null,
        swingHighIndex = null,
        swingLowIndex = null,
        swingHighTimestampMillis = null,
        swingLowTimestampMillis = null,
        anchorConfirmedAtIndex = null,
        evaluatedPrice = null,
        retracementLevels = emptyList(),
        goldenPocket = null,
        extensionLevels = emptyList(),
        nearestLevel = null,
        activeInteraction = FibPriceInteraction.NONE,
        activeInteractionLevel = null,
        confluenceZones = emptyList(),
        dataQuality = ModuleDataQuality.UNAVAILABLE,
        summary = reason
    )

    private fun computeContextFingerprint(
        candles: List<Candle>,
        ms: MarketStructureEngine.CausalStructureResult,
        atr: Double,
        pa: PriceActionSetup?,
        smc: SmartMoneyAnalysis?,
        liq: LiquidityAnalysis?,
        vwap: VwapAnalysis?
    ): Long {
        var h = 0x9E3779B97F4A7C15UL.toLong() xor candles.size.toLong()
        val m1 = 0x9E3779B97F4A7C15UL.toLong()
        val m2 = 0xBF58476D1CE4E5B9UL.toLong()
        for (c in candles) {
            h = (h * m1) xor c.openTime
            h = (h * m2) xor c.closeTime
            h = (h * m1) xor c.high.toRawBits()
            h = (h * m2) xor c.low.toRawBits()
            h = (h * m1) xor c.close.toRawBits()
        }
        h = (h * m1) xor atr.toRawBits()
        ms.externalPivotHighs.lastOrNull()?.let { h = (h * m2) xor it.first.toLong() xor it.second.toRawBits() }
        ms.externalPivotLows.lastOrNull()?.let { h = (h * m2) xor it.first.toLong() xor it.second.toRawBits() }
        ms.pivotHighs.lastOrNull()?.let { h = (h * m1) xor it.first.toLong() xor it.second.toRawBits() }
        ms.pivotLows.lastOrNull()?.let { h = (h * m1) xor it.first.toLong() xor it.second.toRawBits() }
        pa?.resistanceLevels?.firstOrNull()?.let { h = (h * m2) xor it.price.toRawBits() }
        pa?.supportLevels?.firstOrNull()?.let { h = (h * m2) xor it.price.toRawBits() }
        smc?.activeOrderBlocks?.firstOrNull()?.let { h = (h * m1) xor it.midpoint.toRawBits() }
        smc?.activeFvgs?.firstOrNull()?.let { h = (h * m1) xor it.midpoint.toRawBits() }
        liq?.latestSweep?.let { h = (h * m2) xor it.levelPrice.toRawBits() }
        vwap?.sessionVwap?.let { h = (h * m1) xor it.toRawBits() }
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
