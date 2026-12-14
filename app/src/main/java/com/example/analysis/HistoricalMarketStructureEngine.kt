package com.example.analysis

import com.example.model.Candle
import com.example.model.HistoricalStructureItem
import com.example.model.HistoricalStructureType
import com.example.model.MarketStructureState
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class HistoricalMarketStructureReport(
    val symbol: String,
    val timeframe: String,
    val totalSwingsDetected: Int,
    val swingHighs: List<HistoricalStructureItem>,
    val swingLows: List<HistoricalStructureItem>,
    val bosEvents: List<HistoricalStructureItem>,
    val chochEvents: List<HistoricalStructureItem>,
    val orderBlocks: List<HistoricalStructureItem>,
    val fvgs: List<HistoricalStructureItem>,
    val liquiditySweeps: List<HistoricalStructureItem>,
    val unmitigatedOrderBlocks: List<HistoricalStructureItem>,
    val unfilledFvgs: List<HistoricalStructureItem>,
    val activeLiquidityPools: List<HistoricalStructureItem>,
    val overallStructureState: MarketStructureState
)

class HistoricalMarketStructureEngine(private val swingPivotBars: Int = 3) {

    fun analyzeStructure(
        symbol: String,
        timeframe: String,
        candles: List<Candle>
    ): HistoricalMarketStructureReport {
        val p = max(2, swingPivotBars)
        val n = candles.size
        if (n < p * 2 + 1) {
            return emptyReport(symbol, timeframe)
        }

        val swingHighs = mutableListOf<HistoricalStructureItem>()
        val swingLows = mutableListOf<HistoricalStructureItem>()
        val bosEvents = mutableListOf<HistoricalStructureItem>()
        val chochEvents = mutableListOf<HistoricalStructureItem>()
        val orderBlocks = mutableListOf<HistoricalStructureItem>()
        val fvgs = mutableListOf<HistoricalStructureItem>()
        val liquiditySweeps = mutableListOf<HistoricalStructureItem>()

        var lastHigh: HistoricalStructureItem? = null
        var lastLow: HistoricalStructureItem? = null
        var currentBias = "RANGING"

        // 1. Detect Swings with causal confirmation window
        for (i in p until (n - p)) {
            val c = candles[i]
            var isHigh = true
            var isLow = true

            for (j in 1..p) {
                if (candles[i - j].high >= c.high || candles[i + j].high > c.high) isHigh = false
                if (candles[i - j].low <= c.low || candles[i + j].low < c.low) isLow = false
            }

            if (isHigh) {
                val highItem = HistoricalStructureItem(
                    type = HistoricalStructureType.SWING_HIGH,
                    candleTime = c.openTime,
                    priceLevel = c.high,
                    barIndex = i,
                    isMitigated = false,
                    volumeWeight = c.volume,
                    description = "Swing High at %.4f".format(c.high)
                )
                swingHighs.add(highItem)

                // Liquidity Sweep check
                lastHigh?.let { lh ->
                    if (c.high > lh.priceLevel && c.close < lh.priceLevel) {
                        liquiditySweeps.add(
                            HistoricalStructureItem(
                                type = HistoricalStructureType.LIQUIDITY_SWEEP,
                                candleTime = c.openTime,
                                priceLevel = c.high,
                                secondaryPriceLevel = lh.priceLevel,
                                barIndex = i,
                                isMitigated = true,
                                volumeWeight = c.volume,
                                description = "Bearish Liquidity Sweep of Swing High %.4f".format(lh.priceLevel)
                            )
                        )
                    }
                }
                lastHigh = highItem
            }

            if (isLow) {
                val lowItem = HistoricalStructureItem(
                    type = HistoricalStructureType.SWING_LOW,
                    candleTime = c.openTime,
                    priceLevel = c.low,
                    barIndex = i,
                    isMitigated = false,
                    volumeWeight = c.volume,
                    description = "Swing Low at %.4f".format(c.low)
                )
                swingLows.add(lowItem)

                // Liquidity Sweep check
                lastLow?.let { ll ->
                    if (c.low < ll.priceLevel && c.close > ll.priceLevel) {
                        liquiditySweeps.add(
                            HistoricalStructureItem(
                                type = HistoricalStructureType.LIQUIDITY_SWEEP,
                                candleTime = c.openTime,
                                priceLevel = c.low,
                                secondaryPriceLevel = ll.priceLevel,
                                barIndex = i,
                                isMitigated = true,
                                volumeWeight = c.volume,
                                description = "Bullish Liquidity Sweep of Swing Low %.4f".format(ll.priceLevel)
                            )
                        )
                    }
                }
                lastLow = lowItem
            }
        }

        // 2. Identify BOS, CHoCH, Order Blocks, and FVGs across bars
        for (i in 2 until n) {
            val c = candles[i]
            val prev = candles[i - 1]
            val barAtr = c.high - c.low

            // FVG checks
            val bar0 = candles[i - 2]
            if (c.low > bar0.high && barAtr > 0 && (c.low - bar0.high) >= 0.15 * barAtr) {
                fvgs.add(
                    HistoricalStructureItem(
                        type = HistoricalStructureType.FVG,
                        candleTime = prev.openTime,
                        priceLevel = bar0.high,
                        secondaryPriceLevel = c.low,
                        barIndex = i - 1,
                        isMitigated = false,
                        volumeWeight = prev.volume,
                        description = "Bullish FVG between %.4f and %.4f".format(bar0.high, c.low)
                    )
                )
            }
            if (c.high < bar0.low && barAtr > 0 && (bar0.low - c.high) >= 0.15 * barAtr) {
                fvgs.add(
                    HistoricalStructureItem(
                        type = HistoricalStructureType.FVG,
                        candleTime = prev.openTime,
                        priceLevel = c.high,
                        secondaryPriceLevel = bar0.low,
                        barIndex = i - 1,
                        isMitigated = false,
                        volumeWeight = prev.volume,
                        description = "Bearish FVG between %.4f and %.4f".format(c.high, bar0.low)
                    )
                )
            }

            // BOS & CHoCH checks strictly against causally confirmed swings (barIndex + p <= i)
            val priorHighs = swingHighs.filter { it.barIndex + p <= i }
            val priorLows = swingLows.filter { it.barIndex + p <= i }

            if (priorHighs.isNotEmpty()) {
                val recentHigh = priorHighs.last()
                if (prev.close <= recentHigh.priceLevel && c.close > recentHigh.priceLevel) {
                    val isChoch = currentBias == "BEARISH"
                    val eventType = if (isChoch) HistoricalStructureType.CHOCH_BULLISH else HistoricalStructureType.BOS_BULLISH
                    val event = HistoricalStructureItem(
                        type = eventType,
                        candleTime = c.openTime,
                        priceLevel = recentHigh.priceLevel,
                        barIndex = i,
                        isMitigated = false,
                        volumeWeight = c.volume,
                        description = "%s breaking %.4f".format(if (isChoch) "Bullish CHoCH" else "Bullish BOS", recentHigh.priceLevel)
                    )
                    if (isChoch) chochEvents.add(event) else bosEvents.add(event)
                    currentBias = "BULLISH"

                    // Order block: last bearish candle
                    for (k in (i - 1) downTo max(0, i - 6)) {
                        if (candles[k].close < candles[k].open) {
                            orderBlocks.add(
                                HistoricalStructureItem(
                                    type = HistoricalStructureType.ORDER_BLOCK,
                                    candleTime = candles[k].openTime,
                                    priceLevel = candles[k].low,
                                    secondaryPriceLevel = candles[k].high,
                                    barIndex = k,
                                    isMitigated = false,
                                    volumeWeight = candles[k].volume,
                                    description = "Bullish Order Block [%.4f - %.4f]".format(candles[k].low, candles[k].high)
                                )
                            )
                            break
                        }
                    }
                }
            }

            if (priorLows.isNotEmpty()) {
                val recentLow = priorLows.last()
                if (prev.close >= recentLow.priceLevel && c.close < recentLow.priceLevel) {
                    val isChoch = currentBias == "BULLISH"
                    val eventType = if (isChoch) HistoricalStructureType.CHOCH_BEARISH else HistoricalStructureType.BOS_BEARISH
                    val event = HistoricalStructureItem(
                        type = eventType,
                        candleTime = c.openTime,
                        priceLevel = recentLow.priceLevel,
                        barIndex = i,
                        isMitigated = false,
                        volumeWeight = c.volume,
                        description = "%s breaking %.4f".format(if (isChoch) "Bearish CHoCH" else "Bearish BOS", recentLow.priceLevel)
                    )
                    if (isChoch) chochEvents.add(event) else bosEvents.add(event)
                    currentBias = "BEARISH"

                    // Order block: last bullish candle
                    for (k in (i - 1) downTo max(0, i - 6)) {
                        if (candles[k].close > candles[k].open) {
                            orderBlocks.add(
                                HistoricalStructureItem(
                                    type = HistoricalStructureType.ORDER_BLOCK,
                                    candleTime = candles[k].openTime,
                                    priceLevel = candles[k].low,
                                    secondaryPriceLevel = candles[k].high,
                                    barIndex = k,
                                    isMitigated = false,
                                    volumeWeight = candles[k].volume,
                                    description = "Bearish Order Block [%.4f - %.4f]".format(candles[k].low, candles[k].high)
                                )
                            )
                            break
                        }
                    }
                }
            }
        }

        // 3. Mitigation checks
        val mitigatedOBs = orderBlocks.map { ob ->
            val highZ = ob.secondaryPriceLevel ?: ob.priceLevel
            val lowZ = ob.priceLevel
            var isMitigated = false
            for (i in (ob.barIndex + 1) until n) {
                if (candles[i].low <= highZ && candles[i].high >= lowZ) {
                    isMitigated = true
                    break
                }
            }
            ob.copy(isMitigated = isMitigated)
        }

        val mitigatedFvgs = fvgs.map { f ->
            val lowZ = min(f.priceLevel, f.secondaryPriceLevel ?: f.priceLevel)
            val highZ = max(f.priceLevel, f.secondaryPriceLevel ?: f.priceLevel)
            var isMitigated = false
            for (i in (f.barIndex + 1) until n) {
                if (candles[i].low <= lowZ && candles[i].high >= highZ) {
                    isMitigated = true
                    break
                }
            }
            f.copy(isMitigated = isMitigated)
        }

        // 4. Liquidity Pools (Equal Highs and Equal Lows within 0.15%)
        val liquidityPools = mutableListOf<HistoricalStructureItem>()
        for (i in swingHighs.indices) {
            val basePrice = swingHighs[i].priceLevel
            if (basePrice <= 0.0) continue
            for (j in (i + 1) until swingHighs.size) {
                val diff = abs(basePrice - swingHighs[j].priceLevel) / basePrice
                if (diff < 0.0015) {
                    liquidityPools.add(
                        HistoricalStructureItem(
                            type = HistoricalStructureType.LIQUIDITY_POOL,
                            candleTime = swingHighs[j].candleTime,
                            priceLevel = max(basePrice, swingHighs[j].priceLevel),
                            barIndex = swingHighs[j].barIndex,
                            isMitigated = false,
                            volumeWeight = (swingHighs[i].volumeWeight + swingHighs[j].volumeWeight) / 2.0,
                            description = "Equal Highs Liquidity Pool at %.4f".format(swingHighs[j].priceLevel)
                        )
                    )
                }
            }
        }
        for (i in swingLows.indices) {
            val basePrice = swingLows[i].priceLevel
            if (basePrice <= 0.0) continue
            for (j in (i + 1) until swingLows.size) {
                val diff = abs(basePrice - swingLows[j].priceLevel) / basePrice
                if (diff < 0.0015) {
                    liquidityPools.add(
                        HistoricalStructureItem(
                            type = HistoricalStructureType.LIQUIDITY_POOL,
                            candleTime = swingLows[j].candleTime,
                            priceLevel = min(basePrice, swingLows[j].priceLevel),
                            barIndex = swingLows[j].barIndex,
                            isMitigated = false,
                            volumeWeight = (swingLows[i].volumeWeight + swingLows[j].volumeWeight) / 2.0,
                            description = "Equal Lows Liquidity Pool at %.4f".format(swingLows[j].priceLevel)
                        )
                    )
                }
            }
        }

        val unmitigatedOBs = mitigatedOBs.filter { !it.isMitigated }
        val unfilledFvgs = mitigatedFvgs.filter { !it.isMitigated }
        val activePools = liquidityPools.filter { !it.isMitigated }

        val overallState = when (currentBias) {
            "BULLISH" -> MarketStructureState.UPTREND_HH_HL
            "BEARISH" -> MarketStructureState.DOWNTREND_LH_LL
            else -> MarketStructureState.RANGING
        }

        return HistoricalMarketStructureReport(
            symbol = symbol,
            timeframe = timeframe,
            totalSwingsDetected = swingHighs.size + swingLows.size,
            swingHighs = swingHighs,
            swingLows = swingLows,
            bosEvents = bosEvents,
            chochEvents = chochEvents,
            orderBlocks = mitigatedOBs,
            fvgs = mitigatedFvgs,
            liquiditySweeps = liquiditySweeps,
            unmitigatedOrderBlocks = unmitigatedOBs.takeLast(10),
            unfilledFvgs = unfilledFvgs.takeLast(10),
            activeLiquidityPools = activePools.takeLast(10),
            overallStructureState = overallState
        )
    }

    private fun emptyReport(symbol: String, timeframe: String): HistoricalMarketStructureReport {
        return HistoricalMarketStructureReport(
            symbol = symbol,
            timeframe = timeframe,
            totalSwingsDetected = 0,
            swingHighs = emptyList(),
            swingLows = emptyList(),
            bosEvents = emptyList(),
            chochEvents = emptyList(),
            orderBlocks = emptyList(),
            fvgs = emptyList(),
            liquiditySweeps = emptyList(),
            unmitigatedOrderBlocks = emptyList(),
            unfilledFvgs = emptyList(),
            activeLiquidityPools = emptyList(),
            overallStructureState = MarketStructureState.RANGING
        )
    }
}
