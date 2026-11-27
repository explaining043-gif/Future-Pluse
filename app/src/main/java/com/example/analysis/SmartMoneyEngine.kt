package com.example.analysis

import com.example.model.Candle
import com.example.model.DealingRangePosition
import com.example.model.FairValueGap
import com.example.model.InstitutionalZone
import com.example.model.InstitutionalZoneKind
import com.example.model.PremiumDiscountAnalysis
import com.example.model.SmartMoneyAnalysis
import com.example.model.ZoneDirection
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Strictly causal Smart Money Concepts (SMC) Engine evaluated over candles[0..evalIndex]:
 * - Fair Value Gaps (FVG) with mitigation tracking
 * - Institutional Order Blocks (OB) preceding impulsive displacement
 * - Supply & Demand Zones with touch & invalidation tracking
 * - Anchored Dealing-Range Premium / Equilibrium / Discount classification
 */
object SmartMoneyEngine {

    fun analyze(
        candles: List<Candle>,
        pivotHighs: List<Pair<Int, Double>>,
        pivotLows: List<Pair<Int, Double>>,
        atr: Double,
        evalIndex: Int = candles.lastIndex
    ): SmartMoneyAnalysis {
        if (candles.isEmpty() || evalIndex < 15 || evalIndex > candles.lastIndex) {
            return SmartMoneyAnalysis(
                activeFvgs = emptyList(),
                activeOrderBlocks = emptyList(),
                supplyZones = emptyList(),
                demandZones = emptyList(),
                premiumDiscount = null,
                alignedBullishConfluence = false,
                alignedBearishConfluence = false,
                summary = "Insufficient history for SMC zones"
            )
        }

        val current = candles[evalIndex]
        val safeAtr = atr.coerceAtLeast(current.close * 0.001)

        // 1. Fair Value Gaps (FVG)
        val fvgs = detectFairValueGaps(candles, safeAtr, evalIndex)

        // 2. Order Blocks & Supply/Demand Zones
        val orderBlocks = detectOrderBlocks(candles, safeAtr, evalIndex)
        val demandZones = buildDemandZones(candles, orderBlocks, pivotLows, safeAtr, evalIndex)
        val supplyZones = buildSupplyZones(candles, orderBlocks, pivotHighs, safeAtr, evalIndex)

        // 3. Premium / Discount Dealing Range
        val premiumDiscount = computePremiumDiscount(
            candles = candles,
            pivotHighs = pivotHighs,
            pivotLows = pivotLows,
            latestClose = current.close,
            safeAtr = safeAtr,
            evalIndex = evalIndex
        )

        val zoneProximityTol = safeAtr * 0.40
        val nearBullFvg = fvgs.any {
            it.direction == ZoneDirection.BULLISH &&
                current.low <= it.topPrice + zoneProximityTol &&
                current.close >= it.bottomPrice - zoneProximityTol
        }
        val nearBearFvg = fvgs.any {
            it.direction == ZoneDirection.BEARISH &&
                current.high >= it.bottomPrice - zoneProximityTol &&
                current.close <= it.topPrice + zoneProximityTol
        }
        val nearDemandOrBullOb = (demandZones + orderBlocks.filter { it.direction == ZoneDirection.BULLISH })
            .any { current.low <= it.highPrice + zoneProximityTol && current.close >= it.lowPrice - zoneProximityTol }
        val nearSupplyOrBearOb = (supplyZones + orderBlocks.filter { it.direction == ZoneDirection.BEARISH })
            .any { current.high >= it.lowPrice - zoneProximityTol && current.close <= it.highPrice + zoneProximityTol }

        val inDiscountOrEq = premiumDiscount.zone == DealingRangePosition.DISCOUNT ||
            premiumDiscount.zone == DealingRangePosition.EQUILIBRIUM
        val inPremiumOrEq = premiumDiscount.zone == DealingRangePosition.PREMIUM ||
            premiumDiscount.zone == DealingRangePosition.EQUILIBRIUM

        val alignedBullish = (nearBullFvg || nearDemandOrBullOb) && inDiscountOrEq
        val alignedBearish = (nearBearFvg || nearSupplyOrBearOb) && inPremiumOrEq

        val summary = buildString {
            append(premiumDiscount.zone.label)
            append(" (${String.format("%.0f", premiumDiscount.rangePositionPct)}%)")
            append(" • FVG ${fvgs.size} • OB ${orderBlocks.size} • S/D ${supplyZones.size}/${demandZones.size}")
        }

        return SmartMoneyAnalysis(
            activeFvgs = fvgs,
            activeOrderBlocks = orderBlocks,
            supplyZones = supplyZones,
            demandZones = demandZones,
            premiumDiscount = premiumDiscount,
            alignedBullishConfluence = alignedBullish,
            alignedBearishConfluence = alignedBearish,
            summary = summary
        )
    }

    private fun detectFairValueGaps(
        candles: List<Candle>,
        safeAtr: Double,
        evalIndex: Int
    ): List<FairValueGap> {
        val start = (evalIndex - 60).coerceAtLeast(2)
        val minGap = safeAtr * 0.15
        val currentClose = candles[evalIndex].close
        val result = mutableListOf<FairValueGap>()

        for (i in start..evalIndex) {
            val c0 = candles[i - 2]
            val c1 = candles[i - 1]
            val c2 = candles[i]

            if (c0.high < c2.low && (c2.low - c0.high) >= minGap && c1.isBullish) {
                val bottom = c0.high
                val top = c2.low
                val span = top - bottom
                val mitigated = ((i + 1)..evalIndex).any { m ->
                    candles[m].close < bottom || candles[m].low <= bottom + span * 0.15
                }
                if (!mitigated) {
                    result += FairValueGap(
                        direction = ZoneDirection.BULLISH,
                        topPrice = top,
                        bottomPrice = bottom,
                        midpoint = (top + bottom) * 0.5,
                        ageBars = evalIndex - i,
                        isMitigated = false,
                        sizeAtr = span / safeAtr
                    )
                }
            } else if (c0.low > c2.high && (c0.low - c2.high) >= minGap && !c1.isBullish) {
                val top = c0.low
                val bottom = c2.high
                val span = top - bottom
                val mitigated = ((i + 1)..evalIndex).any { m ->
                    candles[m].close > top || candles[m].high >= top - span * 0.15
                }
                if (!mitigated) {
                    result += FairValueGap(
                        direction = ZoneDirection.BEARISH,
                        topPrice = top,
                        bottomPrice = bottom,
                        midpoint = (top + bottom) * 0.5,
                        ageBars = evalIndex - i,
                        isMitigated = false,
                        sizeAtr = span / safeAtr
                    )
                }
            }
        }

        return result
            .sortedBy { abs(it.midpoint - currentClose) }
            .take(6)
    }

    private fun detectOrderBlocks(
        candles: List<Candle>,
        safeAtr: Double,
        evalIndex: Int
    ): List<InstitutionalZone> {
        val start = (evalIndex - 70).coerceAtLeast(3)
        val maxIdx = (evalIndex - 2).coerceAtLeast(start)
        val currentClose = candles[evalIndex].close
        val list = mutableListOf<InstitutionalZone>()

        for (i in start..maxIdx) {
            val origin = candles[i]
            // Look for impulsive displacement in next 1..3 closed candles strictly <= evalIndex
            val endCheck = min(evalIndex, i + 3)

            if (!origin.isBullish) {
                val impulseIdx = ((i + 1)..endCheck).firstOrNull { d ->
                    val dc = candles[d]
                    dc.isBullish && (dc.close - dc.open) >= safeAtr * 0.85 && dc.close > origin.high
                }
                if (impulseIdx != null) {
                    val zoneLow = origin.low
                    val zoneHigh = max(origin.open, origin.close)
                    var mitigated = false
                    var touches = 0
                    for (k in (impulseIdx + 1)..evalIndex) {
                        val ck = candles[k]
                        if (ck.close < zoneLow) {
                            mitigated = true
                            break
                        }
                        if (ck.low <= zoneHigh && ck.close >= zoneLow) {
                            touches++
                        }
                    }
                    if (!mitigated) {
                        list += InstitutionalZone(
                            kind = InstitutionalZoneKind.ORDER_BLOCK,
                            direction = ZoneDirection.BULLISH,
                            highPrice = zoneHigh,
                            lowPrice = zoneLow,
                            midpoint = (zoneHigh + zoneLow) * 0.5,
                            originAgeBars = evalIndex - i,
                            touchCount = touches,
                            isMitigated = false,
                            hasImpulseConfirmation = true
                        )
                    }
                }
            } else {
                val impulseIdx = ((i + 1)..endCheck).firstOrNull { d ->
                    val dc = candles[d]
                    !dc.isBullish && (dc.open - dc.close) >= safeAtr * 0.85 && dc.close < origin.low
                }
                if (impulseIdx != null) {
                    val zoneHigh = origin.high
                    val zoneLow = min(origin.open, origin.close)
                    var mitigated = false
                    var touches = 0
                    for (k in (impulseIdx + 1)..evalIndex) {
                        val ck = candles[k]
                        if (ck.close > zoneHigh) {
                            mitigated = true
                            break
                        }
                        if (ck.high >= zoneLow && ck.close <= zoneHigh) {
                            touches++
                        }
                    }
                    if (!mitigated) {
                        list += InstitutionalZone(
                            kind = InstitutionalZoneKind.ORDER_BLOCK,
                            direction = ZoneDirection.BEARISH,
                            highPrice = zoneHigh,
                            lowPrice = zoneLow,
                            midpoint = (zoneHigh + zoneLow) * 0.5,
                            originAgeBars = evalIndex - i,
                            touchCount = touches,
                            isMitigated = false,
                            hasImpulseConfirmation = true
                        )
                    }
                }
            }
        }

        return list
            .sortedBy { abs(it.midpoint - currentClose) }
            .take(6)
    }

    private fun buildDemandZones(
        candles: List<Candle>,
        orderBlocks: List<InstitutionalZone>,
        pivotLows: List<Pair<Int, Double>>,
        safeAtr: Double,
        evalIndex: Int
    ): List<InstitutionalZone> {
        val currentClose = candles[evalIndex].close
        val zones = orderBlocks
            .filter { it.direction == ZoneDirection.BULLISH }
            .map { it.copy(kind = InstitutionalZoneKind.DEMAND_ZONE) }
            .toMutableList()

        for ((pIdx, lowPrice) in pivotLows) {
            if (pIdx !in candles.indices) continue
            val c = candles[pIdx]
            val zoneHigh = max(lowPrice + safeAtr * 0.25, min(c.open, c.close))
            if (zoneHigh <= currentClose * 1.01) {
                val alreadyCovered = zones.any { abs(it.midpoint - lowPrice) <= safeAtr * 0.45 }
                if (!alreadyCovered) {
                    val broken = ((pIdx + 3)..evalIndex).any { k -> candles[k].close < lowPrice }
                    if (!broken) {
                        val touches = ((pIdx + 3)..evalIndex).count { k ->
                            candles[k].low <= zoneHigh && candles[k].close >= lowPrice
                        }
                        zones += InstitutionalZone(
                            kind = InstitutionalZoneKind.DEMAND_ZONE,
                            direction = ZoneDirection.BULLISH,
                            highPrice = zoneHigh,
                            lowPrice = lowPrice,
                            midpoint = (zoneHigh + lowPrice) * 0.5,
                            originAgeBars = evalIndex - pIdx,
                            touchCount = touches,
                            isMitigated = false,
                            hasImpulseConfirmation = false
                        )
                    }
                }
            }
        }

        return zones
            .sortedBy { abs(currentClose - it.midpoint) }
            .take(5)
    }

    private fun buildSupplyZones(
        candles: List<Candle>,
        orderBlocks: List<InstitutionalZone>,
        pivotHighs: List<Pair<Int, Double>>,
        safeAtr: Double,
        evalIndex: Int
    ): List<InstitutionalZone> {
        val currentClose = candles[evalIndex].close
        val zones = orderBlocks
            .filter { it.direction == ZoneDirection.BEARISH }
            .map { it.copy(kind = InstitutionalZoneKind.SUPPLY_ZONE) }
            .toMutableList()

        for ((pIdx, highPrice) in pivotHighs) {
            if (pIdx !in candles.indices) continue
            val c = candles[pIdx]
            val zoneLow = min(highPrice - safeAtr * 0.25, max(c.open, c.close))
            if (zoneLow >= currentClose * 0.99) {
                val alreadyCovered = zones.any { abs(it.midpoint - highPrice) <= safeAtr * 0.45 }
                if (!alreadyCovered) {
                    val broken = ((pIdx + 3)..evalIndex).any { k -> candles[k].close > highPrice }
                    if (!broken) {
                        val touches = ((pIdx + 3)..evalIndex).count { k ->
                            candles[k].high >= zoneLow && candles[k].close <= highPrice
                        }
                        zones += InstitutionalZone(
                            kind = InstitutionalZoneKind.SUPPLY_ZONE,
                            direction = ZoneDirection.BEARISH,
                            highPrice = highPrice,
                            lowPrice = zoneLow,
                            midpoint = (highPrice + zoneLow) * 0.5,
                            originAgeBars = evalIndex - pIdx,
                            touchCount = touches,
                            isMitigated = false,
                            hasImpulseConfirmation = false
                        )
                    }
                }
            }
        }

        return zones
            .sortedBy { abs(it.midpoint - currentClose) }
            .take(5)
    }

    private fun computePremiumDiscount(
        candles: List<Candle>,
        pivotHighs: List<Pair<Int, Double>>,
        pivotLows: List<Pair<Int, Double>>,
        latestClose: Double,
        safeAtr: Double,
        evalIndex: Int
    ): PremiumDiscountAnalysis {
        val minIdx = (evalIndex - 80).coerceAtLeast(0)
        val recentHighs = pivotHighs.filter { it.first >= minIdx }.map { it.second }
        val recentLows = pivotLows.filter { it.first >= minIdx }.map { it.second }

        val windowSlice = candles.subList((evalIndex - 40).coerceAtLeast(0), evalIndex + 1)
        val dealingHigh = max(
            recentHighs.maxOrNull() ?: windowSlice.maxOf { it.high },
            candles[evalIndex].high
        )
        val dealingLow = min(
            recentLows.minOrNull() ?: windowSlice.minOf { it.low },
            candles[evalIndex].low
        )

        val span = (dealingHigh - dealingLow).coerceAtLeast(safeAtr)
        val eq = (dealingHigh + dealingLow) * 0.5
        val posPct = (((latestClose - dealingLow) / span) * 100.0).coerceIn(0.0, 100.0)
        val zone = when {
            posPct < 45.0 -> DealingRangePosition.DISCOUNT
            posPct > 55.0 -> DealingRangePosition.PREMIUM
            else -> DealingRangePosition.EQUILIBRIUM
        }
        return PremiumDiscountAnalysis(
            dealingHigh = dealingHigh,
            dealingLow = dealingLow,
            equilibrium = eq,
            rangePositionPct = posPct,
            zone = zone
        )
    }
}
