package com.example.analysis

import com.example.model.AdaptiveMtfAssessment
import com.example.model.AdaptiveStrategyType
import com.example.model.AdaptiveWeightEntry
import com.example.model.AdaptiveWeightProfile
import com.example.model.BreakoutDirection
import com.example.model.EntryTriggerType
import com.example.model.FailedBreakoutAnalysis
import com.example.model.FibonacciAnalysis
import com.example.model.HistoricalIntelligenceReport
import com.example.model.LiquidityAnalysis
import com.example.model.MarketRegime8
import com.example.model.MarketRegimeReport
import com.example.model.MarketStructureAnalysis
import com.example.model.MarketStructureState
import com.example.model.ModuleDataQuality
import com.example.model.MomentumVolumeReport
import com.example.model.OpenInterestAnalysis
import com.example.model.OrderFlowAnalysis
import com.example.model.PriceActionSetup
import com.example.model.ReversalDirection
import com.example.model.SmartEntryTimingAnalysis
import com.example.model.StructureBreakType
import com.example.model.TrendLifecycleReport
import com.example.model.VwapAnalysis
import com.example.model.ZoneLiquidityReport
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Dynamic Logic Weighting Engine (Part 8).
 * Replaces one-size-fits-all static indicator weights with strategy-specific, orthogonal weight profiles.
 * - Normalizes weights across available evidence (missing data contributes 0 positive confirmation).
 * - Prevents double-counting BOS, CHoCH, liquidity sweeps, and correlated oscillators.
 * - Initial weights are baseline research weights; never guarantees a fixed win rate without walk-forward tests.
 */
object DynamicWeightingEngine {

    fun score(
        strategy: AdaptiveStrategyType,
        candidateIsShort: Boolean,
        regimeReport: MarketRegimeReport,
        lifecycleReport: TrendLifecycleReport,
        mtfAssessment: AdaptiveMtfAssessment,
        momentumReport: MomentumVolumeReport,
        structure: MarketStructureAnalysis?,
        priceAction: PriceActionSetup,
        zoneReport: ZoneLiquidityReport,
        liquidity: LiquidityAnalysis,
        failedBreakout: FailedBreakoutAnalysis?,
        fibonacci: FibonacciAnalysis?,
        vwap: VwapAnalysis?,
        orderFlow: OrderFlowAnalysis?,
        openInterest: OpenInterestAnalysis?,
        smartEntryTiming: SmartEntryTimingAnalysis?,
        triggerType: EntryTriggerType,
        historicalReport: HistoricalIntelligenceReport? = null
    ): AdaptiveWeightProfile {
        val wantBull = !candidateIsShort
        val missingFactors = mutableListOf<String>()

        // Orthogonal building blocks (each computes a 0..100 raw strength strictly from its own domain)
        val structureScore = computeOrthogonalStructureScore(wantBull, structure, priceAction, missingFactors)
        val chochBosShiftScore = computeChochBosShiftScore(wantBull, structure, priceAction, missingFactors)
        val momentumTrendScore = computeOrthogonalMomentumScore(wantBull, momentumReport, regimeReport, strategy)
        val divergenceScore = computeDivergenceScore(wantBull, momentumReport, lifecycleReport)
        val entryLocationScore = computeEntryLocationScore(wantBull, priceAction, zoneReport, fibonacci, vwap, momentumReport, smartEntryTiming)
        val sweepTrapScore = computeSweepTrapScore(wantBull, liquidity, failedBreakout, missingFactors)
        val volumeOrderFlowScore = computeVolumeOrderFlowScore(wantBull, momentumReport, orderFlow, openInterest, missingFactors)
        val reversalSafetyScore = computeReversalHeadwindScore(wantBull, lifecycleReport)
        val rangeBoundaryScore = computeRangeBoundaryScore(wantBull, zoneReport, priceAction, vwap, momentumReport)
        val squeezeScore = computeSqueezeContractionScore(regimeReport, momentumReport)
        val breakoutConfirmScore = computeBreakoutConfirmScore(wantBull, priceAction, triggerType, momentumReport)
        val volControlScore = computeVolatilityControlScore(regimeReport, momentumReport, lifecycleReport)

        val rawBuckets: List<Triple<String, Double, Pair<Int, String>>> = when (strategy) {
            AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
            AdaptiveStrategyType.BEARISH_TREND_FOLLOWING -> listOf(
                Triple("Market Structure", 30.0, structureScore to "HH/HL or LH/LL + BOS alignment"),
                Triple("Trend Momentum", 25.0, momentumTrendScore to "EMA stack + RSI/MACD trend impulse"),
                Triple("Entry Location & Pullback", 20.0, entryLocationScore to "EMA20/GP/S&R pullback discipline"),
                Triple("Volume / Order Flow", 15.0, volumeOrderFlowScore to "Relative volume + order-flow confirmation"),
                Triple("Reversal Headwind Safety", 10.0, reversalSafetyScore to "Absence of opposing trend exhaustion")
            )

            AdaptiveStrategyType.BULLISH_REVERSAL,
            AdaptiveStrategyType.BEARISH_REVERSAL -> listOf(
                Triple("CHoCH / BOS Shift", 25.0, chochBosShiftScore to "Structural break against prior trend"),
                Triple("Liquidity Sweep / Failed Breakout", 20.0, sweepTrapScore to "Stop-hunt reclaim or failed breakout trap"),
                Triple("Momentum Divergence & Exhaustion", 20.0, divergenceScore to "RSI/MACD divergence & prior move fatigue"),
                Triple("Retest / Entry Location", 20.0, entryLocationScore to "Demand/supply, VWAP/GP zone & trigger location"),
                Triple("Volume / Order Flow", 15.0, volumeOrderFlowScore to "Reversal displacement volume & flow")
            )

            AdaptiveStrategyType.RANGE_MARKET -> listOf(
                Triple("Range S&R Boundary", 30.0, rangeBoundaryScore to "Proximity & reaction at range high/low"),
                Triple("Liquidity Sweep / False Breakout", 25.0, sweepTrapScore to "Range-edge sweep or failed breakout"),
                Triple("Mean-Reversion Momentum", 20.0, divergenceScore to "Non-trending oscillator stretch & turn"),
                Triple("Entry Confirmation", 15.0, entryLocationScore to "Closed candle rejection / reclaim trigger"),
                Triple("Volume / Order Flow", 10.0, volumeOrderFlowScore to "Absorption / delta reaction")
            )

            AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT -> listOf(
                Triple("Volatility Compression", 25.0, squeezeScore to "Bollinger squeeze & ATR contraction base"),
                Triple("Confirmed Breakout Close", 25.0, breakoutConfirmScore to "Closed-candle breakout outside compression"),
                Triple("Volume Expansion", 20.0, volumeOrderFlowScore to "Breakout volume participation & flow"),
                Triple("Breakout Retest / Location", 15.0, entryLocationScore to "Clean breakout clearance without chasing"),
                Triple("MTF & Structural Alignment", 15.0, ((mtfAssessment.alignmentScore + structureScore) / 2) to "Boundary & timeframe room")
            )

            AdaptiveStrategyType.HIGH_VOLATILITY -> listOf(
                Triple("Structural Integrity", 30.0, structureScore to "Clean higher/lower swing structure in wide tape"),
                Triple("Volatility & Risk Control", 20.0, volControlScore to "Bounded ATR extension & spread stability"),
                Triple("Liquidity / Sweep Confirmation", 20.0, sweepTrapScore to "Sweep or trap confirmation around key pools"),
                Triple("Momentum Alignment", 15.0, momentumTrendScore to "Impulse direction without extreme chasing"),
                Triple("Volume / Order Flow", 15.0, volumeOrderFlowScore to "Active Futures participation")
            )
        }

        // Missing-data discipline: only subtract/exclude non-applicable microstructure bonus when strictly marked unavailable;
        // missing evidence never grants positive points (0 normalized score).
        var weightedSum = 0.0
        val entries = rawBuckets.map { (name, weightPct, pair) ->
            val (rawScore, detail) = pair
            val clamped = rawScore.coerceIn(0, 100)
            val contrib = clamped * (weightPct / 100.0)
            weightedSum += contrib
            AdaptiveWeightEntry(
                factorName = name,
                rawNormalizedScore = clamped,
                weightPct = weightPct,
                weightedContribution = contrib,
                evidencePresent = clamped > 0,
                detail = "$detail ($clamped/100 @ ${weightPct.toInt()}%)"
            )
        }

        val historicalImpact = historicalReport?.let {
            HistoricalEvidenceProvider.evaluateImpact(
                report = it,
                candidateIsShort = candidateIsShort
            )
        }
        if (historicalImpact != null && historicalImpact.available) {
            weightedSum += historicalImpact.scoreAdjustment
        }

        return AdaptiveWeightProfile(
            strategyType = strategy,
            normalizedScore = weightedSum.roundToInt().coerceIn(0, 100),
            entries = entries,
            missingFactors = missingFactors.distinct(),
            historicalEvidenceImpact = historicalImpact
        )
    }

    private fun computeOrthogonalStructureScore(
        wantBull: Boolean,
        structure: MarketStructureAnalysis?,
        pa: PriceActionSetup,
        missing: MutableList<String>
    ): Int {
        if (structure == null && pa.swingHighs.isEmpty() && pa.swingLows.isEmpty()) {
            missing += "Swing Structure"
            return 0
        }
        val state = structure?.externalState ?: pa.structure
        val intState = structure?.internalState ?: pa.structure
        val evt = structure?.lastEvent
        var pts = 0
        if ((wantBull && state == MarketStructureState.UPTREND_HH_HL) ||
            (!wantBull && state == MarketStructureState.DOWNTREND_LH_LL)
        ) {
            pts += 55
        } else if (state == MarketStructureState.TRANSITION) {
            pts += 25
        }
        if ((wantBull && intState == MarketStructureState.UPTREND_HH_HL) ||
            (!wantBull && intState == MarketStructureState.DOWNTREND_LH_LL)
        ) {
            pts += 20
        }
        if (evt != null && evt.ageBars <= 8 && ((wantBull && evt.type.isBullish) || (!wantBull && evt.type.isBearish))) {
            pts += 25
        } else if (evt != null && evt.ageBars <= 5 && ((wantBull && evt.type.isBearish) || (!wantBull && evt.type.isBullish))) {
            pts = (pts - 25).coerceAtLeast(0)
        }
        return pts.coerceIn(0, 100)
    }

    private fun computeChochBosShiftScore(
        wantBull: Boolean,
        structure: MarketStructureAnalysis?,
        pa: PriceActionSetup,
        missing: MutableList<String>
    ): Int {
        if (structure == null) {
            missing += "CHoCH/BOS Structure"
            return 0
        }
        var pts = 0
        val choch = structure.latestChoch
        val bos = structure.latestBos
        if (choch != null && choch.ageBars <= 8 &&
            ((wantBull && choch.type == StructureBreakType.CHOCH_BULLISH) ||
                (!wantBull && choch.type == StructureBreakType.CHOCH_BEARISH))
        ) {
            pts += 60
        }
        if (bos != null && bos.ageBars <= 8 &&
            ((wantBull && bos.type == StructureBreakType.BOS_BULLISH) ||
                (!wantBull && bos.type == StructureBreakType.BOS_BEARISH))
        ) {
            pts += 35
        }
        if ((wantBull && structure.internalState == MarketStructureState.UPTREND_HH_HL) ||
            (!wantBull && structure.internalState == MarketStructureState.DOWNTREND_LH_LL)
        ) {
            pts += 15
        }
        if ((wantBull && pa.confirmedBreakout == BreakoutDirection.BULLISH) ||
            (!wantBull && pa.confirmedBreakout == BreakoutDirection.BEARISH)
        ) {
            pts += 15
        }
        return pts.coerceIn(0, 100)
    }

    private fun computeOrthogonalMomentumScore(
        wantBull: Boolean,
        mom: MomentumVolumeReport,
        regime: MarketRegimeReport,
        strategy: AdaptiveStrategyType
    ): Int {
        var pts = 0
        val emaOk = (wantBull && mom.ema20 > mom.ema50) || (!wantBull && mom.ema20 < mom.ema50)
        if (emaOk) pts += 30
        val macdAligned = (wantBull && mom.macdHist > 0.0) || (!wantBull && mom.macdHist < 0.0)
        val macdAccelerating = (wantBull && mom.macdHist > mom.prevMacdHist) || (!wantBull && mom.macdHist < mom.prevMacdHist)
        if (macdAligned) pts += 25
        if (macdAccelerating) pts += 15
        val rsiOk = if (wantBull) mom.rsi14 in 45.0..68.0 else mom.rsi14 in 32.0..55.0
        if (rsiOk) pts += 20
        val adxBoost = when (strategy) {
            AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT -> if (regime.adx14 in 12.0..28.0) 10 else 0
            else -> if (regime.adx14 >= 20.0) 10 else 0
        }
        pts += adxBoost
        return pts.coerceIn(0, 100)
    }

    private fun computeDivergenceScore(
        wantBull: Boolean,
        mom: MomentumVolumeReport,
        lifecycle: TrendLifecycleReport
    ): Int {
        var pts = 0
        val isBullDiv = mom.rsiDivergence.contains("Bull", ignoreCase = true)
        val isBearDiv = mom.rsiDivergence.contains("Bear", ignoreCase = true)
        val alignedDiv = (wantBull && isBullDiv) || (!wantBull && isBearDiv)
        val opposingDiv = (wantBull && isBearDiv) || (!wantBull && isBullDiv)
        if (alignedDiv) pts += 45
        if (opposingDiv) return 0
        val macdLifting = (wantBull && mom.macdHist > mom.prevMacdHist) || (!wantBull && mom.macdHist < mom.prevMacdHist)
        if (macdLifting) pts += 25
        val rsiZone = if (wantBull) mom.rsi14 in 22.0..55.0 else mom.rsi14 in 45.0..78.0
        if (rsiZone) pts += 15
        pts += (lifecycle.exhaustionScore * 0.25).toInt().coerceIn(0, 25)
        return pts.coerceIn(0, 100)
    }

    private fun computeEntryLocationScore(
        wantBull: Boolean,
        pa: PriceActionSetup,
        zoneReport: ZoneLiquidityReport,
        fib: FibonacciAnalysis?,
        vwap: VwapAnalysis?,
        mom: MomentumVolumeReport,
        timing: SmartEntryTimingAnalysis?
    ): Int {
        var pts = 0
        val extPct = abs(mom.priceVsEma20Pct)
        pts += when {
            extPct <= 0.85 -> 32
            extPct <= 1.65 -> 24
            extPct <= 2.6 -> 12
            else -> 0
        }
        val nearZone = if (wantBull) zoneReport.nearestSupportZone else zoneReport.nearestResistanceZone
        if (nearZone != null && nearZone.distanceAtr <= 1.25) pts += 25
        if ((wantBull && pa.candlePattern.isBullish) || (!wantBull && pa.candlePattern.isBearish)) {
            pts += 20
        }
        if ((wantBull && pa.breakoutRetest == BreakoutDirection.BULLISH) ||
            (!wantBull && pa.breakoutRetest == BreakoutDirection.BEARISH)
        ) {
            pts += 22
        }
        val fibGp = fib?.goldenPocket
        if (fibGp != null && abs(mom.ema20) > 0.0 && fib.activeInteraction != com.example.model.FibPriceInteraction.NONE) {
            pts += 15
        }
        if (vwap != null && ((wantBull && vwap.priceDistancePct >= -1.2) || (!wantBull && vwap.priceDistancePct <= 1.2))) {
            pts += 10
        }
        if (timing != null && timing.entryQualityScore >= 70) pts = maxOf(pts, (timing.entryQualityScore * 0.9).toInt())
        return pts.coerceIn(0, 100)
    }

    private fun computeSweepTrapScore(
        wantBull: Boolean,
        liquidity: LiquidityAnalysis,
        failedBreakout: FailedBreakoutAnalysis?,
        missing: MutableList<String>
    ): Int {
        var pts = 0
        val sweep = liquidity.latestSweep
        if (sweep != null && sweep.confirmedByClose && sweep.sweepBarAge <= 6) {
            if (sweep.isBullishReclaim == wantBull) {
                pts += 55
            } else {
                return 0 // Opposing trap negates sweep score
            }
        }
        if (failedBreakout != null) {
            if (wantBull && failedBreakout.hasActiveBearTrap) pts += 45
            else if (!wantBull && failedBreakout.hasActiveBullTrap) pts += 45
            if ((wantBull && failedBreakout.hasActiveBullTrap) || (!wantBull && failedBreakout.hasActiveBearTrap)) {
                return 0
            }
        } else {
            missing += "Failed Breakout Detector"
        }
        return pts.coerceIn(0, 100)
    }

    private fun computeVolumeOrderFlowScore(
        wantBull: Boolean,
        mom: MomentumVolumeReport,
        orderFlow: OrderFlowAnalysis?,
        openInterest: OpenInterestAnalysis?,
        missing: MutableList<String>
    ): Int {
        var pts = when {
            mom.volumeRatio >= 1.5 -> 60
            mom.volumeRatio >= 1.15 -> 45
            mom.volumeRatio >= 0.85 -> 30
            else -> 10
        }
        if (orderFlow != null && orderFlow.dataQuality == ModuleDataQuality.VALID) {
            val alignedOf = (wantBull && orderFlow.direction == com.example.model.ModuleDirection.BULLISH) ||
                (!wantBull && orderFlow.direction == com.example.model.ModuleDirection.BEARISH)
            val opposingOf = (wantBull && orderFlow.direction == com.example.model.ModuleDirection.BEARISH) ||
                (!wantBull && orderFlow.direction == com.example.model.ModuleDirection.BULLISH)
            if (alignedOf) pts += 25
            else if (opposingOf && orderFlow.confirmationStatus == com.example.model.ConfirmationStatus.REJECTED) pts = (pts - 20).coerceAtLeast(0)
        } else {
            missing += "Live Order Flow"
        }
        if (openInterest != null && openInterest.dataQuality == ModuleDataQuality.VALID) {
            val oiAligned = (wantBull && openInterest.direction == com.example.model.ModuleDirection.BULLISH) ||
                (!wantBull && openInterest.direction == com.example.model.ModuleDirection.BEARISH)
            if (oiAligned) pts += 15
        }
        return pts.coerceIn(0, 100)
    }

    private fun computeReversalHeadwindScore(
        wantBull: Boolean,
        lifecycle: TrendLifecycleReport
    ): Int {
        val opposingRev = (wantBull && lifecycle.reversalDirection == ReversalDirection.BEARISH_REVERSAL) ||
            (!wantBull && lifecycle.reversalDirection == ReversalDirection.BULLISH_REVERSAL)
        return if (!opposingRev) {
            (100 - (lifecycle.exhaustionScore / 3)).coerceIn(55, 100)
        } else {
            (100 - lifecycle.reversalProgressScore).coerceIn(0, 100)
        }
    }

    private fun computeRangeBoundaryScore(
        wantBull: Boolean,
        zoneReport: ZoneLiquidityReport,
        pa: PriceActionSetup,
        vwap: VwapAnalysis?,
        mom: MomentumVolumeReport
    ): Int {
        val zone = if (wantBull) zoneReport.nearestSupportZone else zoneReport.nearestResistanceZone
        var pts = 0
        if (zone != null) {
            pts += when {
                zone.distanceAtr <= 0.6 -> 60
                zone.distanceAtr <= 1.2 -> 42
                zone.distanceAtr <= 2.0 -> 20
                else -> 0 // Middle of range: never trade without boundary edge!
            }
        }
        if ((wantBull && pa.srReaction == com.example.model.SrReactionType.SUPPORT_BOUNCE) ||
            (!wantBull && pa.srReaction == com.example.model.SrReactionType.RESISTANCE_REJECTION)
        ) {
            pts += 30
        }
        if (vwap != null && abs(vwap.sigmaDeviation) >= 1.2) pts += 10
        return pts.coerceIn(0, 100)
    }

    private fun computeSqueezeContractionScore(
        regime: MarketRegimeReport,
        mom: MomentumVolumeReport
    ): Int {
        var pts = 0
        if (regime.regime == MarketRegime8.VOLATILITY_COMPRESSION) pts += 55
        if (regime.bbWidthPercentile <= 25.0) pts += 25
        if (mom.atrPct <= 1.5) pts += 20
        return pts.coerceIn(0, 100)
    }

    private fun computeBreakoutConfirmScore(
        wantBull: Boolean,
        pa: PriceActionSetup,
        triggerType: EntryTriggerType,
        mom: MomentumVolumeReport
    ): Int {
        var pts = 0
        if ((wantBull && pa.confirmedBreakout == BreakoutDirection.BULLISH) ||
            (!wantBull && pa.confirmedBreakout == BreakoutDirection.BEARISH)
        ) {
            pts += 60
        } else if ((wantBull && pa.breakoutRetest == BreakoutDirection.BULLISH) ||
            (!wantBull && pa.breakoutRetest == BreakoutDirection.BEARISH)
        ) {
            pts += 55
        }
        if (triggerType == EntryTriggerType.CONFIRMED_BREAKOUT ||
            triggerType == EntryTriggerType.PATTERN_BREAKOUT ||
            triggerType == EntryTriggerType.BREAKOUT_RETEST
        ) {
            pts += 25
        }
        if (mom.volumeRatio >= 1.25) pts += 15
        return pts.coerceIn(0, 100)
    }

    private fun computeVolatilityControlScore(
        regime: MarketRegimeReport,
        mom: MomentumVolumeReport,
        lifecycle: TrendLifecycleReport
    ): Int {
        var pts = 50
        if (abs(lifecycle.extensionAtr) <= 1.6) pts += 30
        else if (abs(lifecycle.extensionAtr) >= 2.2) pts -= 30
        if (mom.atrPct <= 4.0) pts += 20
        if (regime.volumeRatio >= 1.0) pts += 10
        return pts.coerceIn(0, 100)
    }
}
