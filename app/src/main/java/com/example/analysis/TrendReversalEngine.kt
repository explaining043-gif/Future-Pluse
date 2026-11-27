package com.example.analysis

import com.example.model.Candle
import com.example.model.FailedBreakoutAnalysis
import com.example.model.FibonacciAnalysis
import com.example.model.LiquidityAnalysis
import com.example.model.MarketStructureAnalysis
import com.example.model.PersistedReversalStateRecord
import com.example.model.PriceActionSetup
import com.example.model.Timeframe
import com.example.model.TimeframeTrendStatus
import com.example.model.TrendReversalAnalysis
import com.example.model.VwapAnalysis

/**
 * Facade delegating directly to [ReversalDetectionEngine] to preserve full backward compatibility
 * with existing callers while providing the full Step 4 causal Reversal Detection Engine.
 */
object TrendReversalEngine {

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
        return ReversalDetectionEngine.analyze(
            symbol = symbol,
            timeframe = timeframe,
            candles = candles,
            rsi = rsi,
            prevRsi = prevRsi,
            macdHist = macdHist,
            prevMacdHist = prevMacdHist,
            volumeRatio = volumeRatio,
            marketStructure = marketStructure,
            failedBreakout = failedBreakout,
            currentSetupIsShort = currentSetupIsShort,
            evalIndex = evalIndex,
            atr = atr,
            liquidity = liquidity,
            fibonacci = fibonacci,
            vwap = vwap,
            entryStatus = entryStatus,
            priceAction = priceAction,
            mtfStatuses = mtfStatuses,
            rsiDivergence = rsiDivergence,
            previousState = previousState,
            nowMillis = nowMillis
        )
    }
}
