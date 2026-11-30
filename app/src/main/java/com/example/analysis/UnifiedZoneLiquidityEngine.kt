package com.example.analysis

import com.example.model.BreakoutDirection
import com.example.model.Candle
import com.example.model.LiquidityAnalysis
import com.example.model.LiquidityPoolType
import com.example.model.MarketZoneCandidate
import com.example.model.MarketZoneType
import com.example.model.PriceActionSetup
import com.example.model.SmartMoneyAnalysis
import com.example.model.Timeframe
import com.example.model.ZoneDirection
import com.example.model.ZoneFreshness
import com.example.model.ZoneLiquidityReport
import com.example.ui.components.formatPrice
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Layer 3: Unified Support, Resistance, Liquidity & Candidate Zone Engine.
 * Consolidates S/R, breakout-retest, S/D, liquidity pools/sweeps (EQH/EQL/PDH/PDL/PSH/PSL),
 * and OB/FVG candidates into normalized [MarketZoneCandidate] objects with explicit caveats.
 */
object UnifiedZoneLiquidityEngine {

    private const val OB_FVG_CAVEAT =
        "Probability-weighted zone candidate only — not a guaranteed reaction level."

    fun buildReport(
        entryTimeframe: Timeframe,
        closedCandles: List<Candle>,
        atr: Double,
        entryPa: PriceActionSetup,
        liquidity: LiquidityAnalysis,
        smc: SmartMoneyAnalysis
    ): ZoneLiquidityReport {
        if (closedCandles.isEmpty()) {
            return ZoneLiquidityReport(
                zones = emptyList(),
                nearestSupportZone = null,
                nearestResistanceZone = null,
                activeBullishSweeps = emptyList(),
                activeBearishSweeps = emptyList(),
                summary = "Unavailable — no closed candles"
            )
        }

        val lastCandle = closedCandles.last()
        val currentPrice = lastCandle.close
        val safeAtr = atr.coerceAtLeast(currentPrice * 0.001)
        val bandHalfWidth = safeAtr * 0.22
        val tfMs = entryTimeframe.durationMillis
        val zones = mutableListOf<MarketZoneCandidate>()

        fun addZone(
            id: String,
            type: MarketZoneType,
            direction: ZoneDirection,
            low: Double,
            high: Double,
            detectedAtMillis: Long,
            strength: Int,
            interactions: Int,
            invalidation: String,
            isInvalidated: Boolean,
            nonGuaranteeNote: String? = null
        ) {
            if (!low.isFinite() || !high.isFinite() || low <= 0.0 || high <= 0.0) return
            val lo = min(low, high)
            val hi = max(low, high)
            val mid = (lo + hi) * 0.5
            val distPct = ((abs(currentPrice - mid)) / currentPrice.coerceAtLeast(1e-9)) * 100.0
            val distAtr = abs(currentPrice - mid) / safeAtr
            val freshness = when {
                isInvalidated -> ZoneFreshness.INVALIDATED
                interactions <= 0 -> ZoneFreshness.FRESH
                interactions <= 2 -> ZoneFreshness.TESTED
                else -> ZoneFreshness.STALE_OVERWORKED
            }
            zones += MarketZoneCandidate(
                id = id,
                type = type,
                timeframe = entryTimeframe,
                direction = direction,
                lowPrice = lo,
                highPrice = hi,
                midpointPrice = mid,
                detectedAtMillis = detectedAtMillis,
                strengthScore = strength.coerceIn(0, 100),
                interactionCount = interactions.coerceAtLeast(0),
                invalidationCondition = invalidation,
                isInvalidated = isInvalidated,
                freshness = freshness,
                distancePct = distPct,
                distanceAtr = distAtr,
                nonGuaranteeNote = nonGuaranteeNote
            )
        }

        // 1. Structural Support & Resistance Levels
        entryPa.supportLevels.forEachIndexed { idx, lvl ->
            val detTime = lastCandle.closeTime - lvl.lastReactionAgeBars * tfMs
            val strength = (45 + lvl.reactionCount * 12 + (lvl.rejectionStrength * 20).toInt()).coerceIn(30, 96)
            addZone(
                id = "sr_sup_$idx",
                type = MarketZoneType.MAJOR_SUPPORT,
                direction = ZoneDirection.BULLISH,
                low = lvl.price - bandHalfWidth,
                high = lvl.price + bandHalfWidth,
                detectedAtMillis = detTime,
                strength = strength,
                interactions = lvl.reactionCount,
                invalidation = "Closed candle < ${formatPrice(lvl.price - bandHalfWidth)}",
                isInvalidated = lvl.isInvalidated
            )
        }
        entryPa.resistanceLevels.forEachIndexed { idx, lvl ->
            val detTime = lastCandle.closeTime - lvl.lastReactionAgeBars * tfMs
            val strength = (45 + lvl.reactionCount * 12 + (lvl.rejectionStrength * 20).toInt()).coerceIn(30, 96)
            addZone(
                id = "sr_res_$idx",
                type = MarketZoneType.MAJOR_RESISTANCE,
                direction = ZoneDirection.BEARISH,
                low = lvl.price - bandHalfWidth,
                high = lvl.price + bandHalfWidth,
                detectedAtMillis = detTime,
                strength = strength,
                interactions = lvl.reactionCount,
                invalidation = "Closed candle > ${formatPrice(lvl.price + bandHalfWidth)}",
                isInvalidated = lvl.isInvalidated
            )
        }

        // 2. Active Breakout-Retest Flipped Zone
        if (entryPa.breakoutRetest == BreakoutDirection.BULLISH) {
            val anchor = entryPa.supportLevels.firstOrNull()?.price ?: (lastCandle.low + bandHalfWidth)
            addZone(
                id = "retest_bull",
                type = MarketZoneType.BREAKOUT_RETEST_SUPPORT,
                direction = ZoneDirection.BULLISH,
                low = anchor - bandHalfWidth,
                high = anchor + bandHalfWidth,
                detectedAtMillis = lastCandle.closeTime,
                strength = 84,
                interactions = 1,
                invalidation = "Closed candle back below ${formatPrice(anchor - bandHalfWidth)}",
                isInvalidated = false
            )
        } else if (entryPa.breakoutRetest == BreakoutDirection.BEARISH) {
            val anchor = entryPa.resistanceLevels.firstOrNull()?.price ?: (lastCandle.high - bandHalfWidth)
            addZone(
                id = "retest_bear",
                type = MarketZoneType.BREAKOUT_RETEST_RESISTANCE,
                direction = ZoneDirection.BEARISH,
                low = anchor - bandHalfWidth,
                high = anchor + bandHalfWidth,
                detectedAtMillis = lastCandle.closeTime,
                strength = 84,
                interactions = 1,
                invalidation = "Closed candle back above ${formatPrice(anchor + bandHalfWidth)}",
                isInvalidated = false
            )
        }

        // 3. Liquidity Pools & Sweeps
        liquidity.buySidePools.forEachIndexed { idx, pool ->
            val zType = when (pool.type) {
                LiquidityPoolType.BUY_SIDE_EQH -> MarketZoneType.EQUAL_HIGHS
                LiquidityPoolType.PREV_DAY_HIGH -> MarketZoneType.PREV_DAY_HIGH
                LiquidityPoolType.PREV_SESSION_HIGH -> MarketZoneType.PREV_SESSION_HIGH
                else -> MarketZoneType.SWING_LIQUIDITY_HIGH
            }
            addZone(
                id = "liq_bsl_$idx",
                type = zType,
                direction = ZoneDirection.BEARISH,
                low = pool.price - bandHalfWidth * 0.6,
                high = pool.price + bandHalfWidth * 0.6,
                detectedAtMillis = lastCandle.closeTime - (pool.sweepAgeBars ?: 4) * tfMs,
                strength = (55 + pool.touchCount * 12).coerceIn(45, 94),
                interactions = pool.touchCount,
                invalidation = "Impulsive close accepted above ${formatPrice(pool.price + bandHalfWidth)}",
                isInvalidated = pool.isSwept && !pool.sweepConfirmedByClose
            )
        }
        liquidity.sellSidePools.forEachIndexed { idx, pool ->
            val zType = when (pool.type) {
                LiquidityPoolType.SELL_SIDE_EQL -> MarketZoneType.EQUAL_LOWS
                LiquidityPoolType.PREV_DAY_LOW -> MarketZoneType.PREV_DAY_LOW
                LiquidityPoolType.PREV_SESSION_LOW -> MarketZoneType.PREV_SESSION_LOW
                else -> MarketZoneType.SWING_LIQUIDITY_LOW
            }
            addZone(
                id = "liq_ssl_$idx",
                type = zType,
                direction = ZoneDirection.BULLISH,
                low = pool.price - bandHalfWidth * 0.6,
                high = pool.price + bandHalfWidth * 0.6,
                detectedAtMillis = lastCandle.closeTime - (pool.sweepAgeBars ?: 4) * tfMs,
                strength = (55 + pool.touchCount * 12).coerceIn(45, 94),
                interactions = pool.touchCount,
                invalidation = "Impulsive close accepted below ${formatPrice(pool.price - bandHalfWidth)}",
                isInvalidated = pool.isSwept && !pool.sweepConfirmedByClose
            )
        }

        liquidity.latestSweep?.takeIf { it.confirmedByClose }?.let { sw ->
            val zType = if (sw.isBullishReclaim) MarketZoneType.LIQUIDITY_SWEEP_BULLISH else MarketZoneType.LIQUIDITY_SWEEP_BEARISH
            val dir = if (sw.isBullishReclaim) ZoneDirection.BULLISH else ZoneDirection.BEARISH
            addZone(
                id = "liq_sweep_latest",
                type = zType,
                direction = dir,
                low = sw.levelPrice - bandHalfWidth * 0.6,
                high = sw.levelPrice + bandHalfWidth * 0.6,
                detectedAtMillis = lastCandle.closeTime - sw.sweepBarAge * tfMs,
                strength = (78 + (sw.wickDepthAtr * 10).toInt()).coerceIn(72, 96),
                interactions = 1,
                invalidation = if (sw.isBullishReclaim) {
                    "Closed candle < swept SSL ${formatPrice(sw.levelPrice - safeAtr * 0.25)}"
                } else {
                    "Closed candle > swept BSL ${formatPrice(sw.levelPrice + safeAtr * 0.25)}"
                },
                isInvalidated = false
            )
        }

        // 4. Supply/Demand, Order Block Candidates & FVG Candidates (explicitly non-guaranteed)
        smc.demandZones.forEachIndexed { idx, z ->
            addZone(
                id = "smc_demand_$idx",
                type = MarketZoneType.DEMAND_ZONE,
                direction = ZoneDirection.BULLISH,
                low = z.lowPrice,
                high = z.highPrice,
                detectedAtMillis = lastCandle.closeTime - z.originAgeBars * tfMs,
                strength = (55 + (if (z.hasImpulseConfirmation) 18 else 0) - z.touchCount * 6).coerceIn(30, 88),
                interactions = z.touchCount,
                invalidation = "Closed candle < demand low ${formatPrice(z.lowPrice)}",
                isInvalidated = z.isMitigated
            )
        }
        smc.supplyZones.forEachIndexed { idx, z ->
            addZone(
                id = "smc_supply_$idx",
                type = MarketZoneType.SUPPLY_ZONE,
                direction = ZoneDirection.BEARISH,
                low = z.lowPrice,
                high = z.highPrice,
                detectedAtMillis = lastCandle.closeTime - z.originAgeBars * tfMs,
                strength = (55 + (if (z.hasImpulseConfirmation) 18 else 0) - z.touchCount * 6).coerceIn(30, 88),
                interactions = z.touchCount,
                invalidation = "Closed candle > supply high ${formatPrice(z.highPrice)}",
                isInvalidated = z.isMitigated
            )
        }
        smc.activeOrderBlocks.forEachIndexed { idx, ob ->
            val zType = if (ob.direction == ZoneDirection.BULLISH) {
                MarketZoneType.ORDER_BLOCK_CANDIDATE_BULLISH
            } else {
                MarketZoneType.ORDER_BLOCK_CANDIDATE_BEARISH
            }
            addZone(
                id = "smc_ob_$idx",
                type = zType,
                direction = ob.direction,
                low = ob.lowPrice,
                high = ob.highPrice,
                detectedAtMillis = lastCandle.closeTime - ob.originAgeBars * tfMs,
                strength = (58 - ob.touchCount * 8).coerceIn(25, 82),
                interactions = ob.touchCount,
                invalidation = if (ob.direction == ZoneDirection.BULLISH) {
                    "Closed candle < OB low ${formatPrice(ob.lowPrice)}"
                } else {
                    "Closed candle > OB high ${formatPrice(ob.highPrice)}"
                },
                isInvalidated = ob.isMitigated,
                nonGuaranteeNote = OB_FVG_CAVEAT
            )
        }
        smc.activeFvgs.forEachIndexed { idx, fvg ->
            val zType = if (fvg.direction == ZoneDirection.BULLISH) {
                MarketZoneType.FVG_CANDIDATE_BULLISH
            } else {
                MarketZoneType.FVG_CANDIDATE_BEARISH
            }
            addZone(
                id = "smc_fvg_$idx",
                type = zType,
                direction = fvg.direction,
                low = fvg.bottomPrice,
                high = fvg.topPrice,
                detectedAtMillis = lastCandle.closeTime - fvg.ageBars * tfMs,
                strength = (52 + (fvg.sizeAtr * 15).toInt()).coerceIn(25, 78),
                interactions = 0,
                invalidation = if (fvg.direction == ZoneDirection.BULLISH) {
                    "Closed candle < FVG bottom ${formatPrice(fvg.bottomPrice)}"
                } else {
                    "Closed candle > FVG top ${formatPrice(fvg.topPrice)}"
                },
                isInvalidated = fvg.isMitigated,
                nonGuaranteeNote = OB_FVG_CAVEAT
            )
        }

        val sortedZones = zones
            .sortedWith(compareBy<MarketZoneCandidate>({ it.isInvalidated }, { it.distanceAtr }))
            .take(24)

        val nearestSupport = sortedZones.firstOrNull {
            !it.isInvalidated && it.direction == ZoneDirection.BULLISH && it.midpointPrice <= currentPrice * 1.005
        }
        val nearestResistance = sortedZones.firstOrNull {
            !it.isInvalidated && it.direction == ZoneDirection.BEARISH && it.midpointPrice >= currentPrice * 0.995
        }
        val bullSweeps = sortedZones.filter { it.type == MarketZoneType.LIQUIDITY_SWEEP_BULLISH }
        val bearSweeps = sortedZones.filter { it.type == MarketZoneType.LIQUIDITY_SWEEP_BEARISH }

        val summary = buildString {
            append("${sortedZones.count { !it.isInvalidated }} active zones")
            nearestSupport?.let { append(" • Sup ${formatPrice(it.midpointPrice)} (${String.format("%.1f", it.distanceAtr)} ATR)") }
            nearestResistance?.let { append(" • Res ${formatPrice(it.midpointPrice)} (${String.format("%.1f", it.distanceAtr)} ATR)") }
        }

        return ZoneLiquidityReport(
            zones = sortedZones,
            nearestSupportZone = nearestSupport,
            nearestResistanceZone = nearestResistance,
            activeBullishSweeps = bullSweeps,
            activeBearishSweeps = bearSweeps,
            summary = summary
        )
    }
}
