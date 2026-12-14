import { MarketRegime8, type MarketRegimeReport } from "./regime.ts";
import {
    MarketStructureState,
    StructureBreakType,
    type MarketStructureAnalysis
} from "./structure.ts";
import { BreakoutDirection, SrReactionType, type PriceActionSetup } from "./priceAction.ts";
import type { LiquidityAnalysis, ZoneLiquidityReport } from "./zones.ts";
import type { FailedBreakoutAnalysis } from "./failedBreakout.ts";
import type { FibonacciAnalysis } from "./fibonacci.ts";
import type { VwapAnalysis } from "./vwap.ts";
import { ConfirmationStatus, ModuleDataQuality, ModuleDirection, type OrderFlowAnalysis } from "./orderFlow.ts";
import type { OpenInterestAnalysis } from "./openInterest.ts";
import type { SmartEntryTimingAnalysis } from "./smartEntry.ts";
import { EntryTriggerType } from "./scoring.ts";
import {
    AdaptiveStrategyType,
    type AdaptiveMtfAssessment,
    type AdaptiveWeightEntry,
    type AdaptiveWeightProfile,
    type TrendLifecycleReport
} from "./adaptiveModels.ts";
import { HistoricalEvidenceProvider } from "./historicalEvidenceProvider.ts";
import type { HistoricalIntelligenceReport } from "./historicalIntelligenceModels.ts";

export interface MomentumVolumeSnapshot {
    ema20: number;
    ema50: number;
    rsi14: number;
    macdHist: number;
    prevMacdHist: number;
    volumeRatio: number;
    priceVsEma20Pct: number;
    atrPct: number;
    rsiDivergence: string;
}

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

function isBreakBullish(t: StructureBreakType | undefined): boolean {
    return t === StructureBreakType.BOS_BULLISH || t === StructureBreakType.CHOCH_BULLISH;
}

function isBreakBearish(t: StructureBreakType | undefined): boolean {
    return t === StructureBreakType.BOS_BEARISH || t === StructureBreakType.CHOCH_BEARISH;
}

function computeOrthogonalStructureScore(
    wantBull: boolean,
    structure: MarketStructureAnalysis | null,
    pa: PriceActionSetup,
    missing: string[]
): number {
    if (!structure && pa.swingHighs.length === 0 && pa.swingLows.length === 0) {
        missing.push("Swing Structure");
        return 0;
    }
    const state = structure?.externalState ?? pa.structure;
    const intState = structure?.internalState ?? pa.structure;
    const evt = structure?.lastEvent ?? null;
    let pts = 0;
    if (
        (wantBull && state === MarketStructureState.UPTREND_HH_HL) ||
        (!wantBull && state === MarketStructureState.DOWNTREND_LH_LL)
    ) {
        pts += 55;
    } else if (state === MarketStructureState.TRANSITION) {
        pts += 25;
    }
    if (
        (wantBull && intState === MarketStructureState.UPTREND_HH_HL) ||
        (!wantBull && intState === MarketStructureState.DOWNTREND_LH_LL)
    ) {
        pts += 20;
    }
    if (evt && evt.ageBars <= 8 && ((wantBull && isBreakBullish(evt.type)) || (!wantBull && isBreakBearish(evt.type)))) {
        pts += 25;
    } else if (evt && evt.ageBars <= 5 && ((wantBull && isBreakBearish(evt.type)) || (!wantBull && isBreakBullish(evt.type)))) {
        pts = Math.max(0, pts - 25);
    }
    return clamp(pts, 0, 100);
}

function computeChochBosShiftScore(
    wantBull: boolean,
    structure: MarketStructureAnalysis | null,
    pa: PriceActionSetup,
    missing: string[]
): number {
    if (!structure) {
        missing.push("CHoCH/BOS Structure");
        return 0;
    }
    let pts = 0;
    const choch = structure.latestChoch;
    const bos = structure.latestBos;
    if (
        choch &&
        choch.ageBars <= 8 &&
        ((wantBull && choch.type === StructureBreakType.CHOCH_BULLISH) ||
            (!wantBull && choch.type === StructureBreakType.CHOCH_BEARISH))
    ) {
        pts += 60;
    }
    if (
        bos &&
        bos.ageBars <= 8 &&
        ((wantBull && bos.type === StructureBreakType.BOS_BULLISH) ||
            (!wantBull && bos.type === StructureBreakType.BOS_BEARISH))
    ) {
        pts += 35;
    }
    if (
        (wantBull && structure.internalState === MarketStructureState.UPTREND_HH_HL) ||
        (!wantBull && structure.internalState === MarketStructureState.DOWNTREND_LH_LL)
    ) {
        pts += 15;
    }
    if (
        (wantBull && pa.confirmedBreakout === BreakoutDirection.BULLISH) ||
        (!wantBull && pa.confirmedBreakout === BreakoutDirection.BEARISH)
    ) {
        pts += 15;
    }
    return clamp(pts, 0, 100);
}

function computeOrthogonalMomentumScore(
    wantBull: boolean,
    mom: MomentumVolumeSnapshot,
    regime: MarketRegimeReport,
    strategy: AdaptiveStrategyType
): number {
    let pts = 0;
    if ((wantBull && mom.ema20 > mom.ema50) || (!wantBull && mom.ema20 < mom.ema50)) pts += 30;
    if ((wantBull && mom.macdHist > 0) || (!wantBull && mom.macdHist < 0)) pts += 25;
    if ((wantBull && mom.macdHist > mom.prevMacdHist) || (!wantBull && mom.macdHist < mom.prevMacdHist)) pts += 15;
    if (wantBull ? mom.rsi14 >= 45 && mom.rsi14 <= 68 : mom.rsi14 >= 32 && mom.rsi14 <= 55) pts += 20;
    if (strategy === AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT) {
        if (regime.adx14 >= 12 && regime.adx14 <= 28) pts += 10;
    } else if (regime.adx14 >= 20) {
        pts += 10;
    }
    return clamp(pts, 0, 100);
}

function computeDivergenceScore(
    wantBull: boolean,
    mom: MomentumVolumeSnapshot,
    lifecycle: TrendLifecycleReport
): number {
    let pts = 0;
    const divLower = mom.rsiDivergence.toLowerCase();
    const isBullDiv = divLower.includes("bull");
    const isBearDiv = divLower.includes("bear");
    const alignedDiv = (wantBull && isBullDiv) || (!wantBull && isBearDiv);
    const opposingDiv = (wantBull && isBearDiv) || (!wantBull && isBullDiv);
    if (alignedDiv) pts += 45;
    if (opposingDiv) return 0;
    if ((wantBull && mom.macdHist > mom.prevMacdHist) || (!wantBull && mom.macdHist < mom.prevMacdHist)) pts += 25;
    if (wantBull ? mom.rsi14 >= 22 && mom.rsi14 <= 55 : mom.rsi14 >= 45 && mom.rsi14 <= 78) pts += 15;
    pts += clamp(Math.trunc(lifecycle.exhaustionScore * 0.25), 0, 25);
    return clamp(pts, 0, 100);
}

function computeEntryLocationScore(
    wantBull: boolean,
    pa: PriceActionSetup,
    zoneReport: ZoneLiquidityReport,
    fib: FibonacciAnalysis | null,
    vwap: VwapAnalysis | null,
    mom: MomentumVolumeSnapshot,
    timing: SmartEntryTimingAnalysis | null
): number {
    let pts = 0;
    const extPct = Math.abs(mom.priceVsEma20Pct);
    if (extPct <= 0.85) pts += 32;
    else if (extPct <= 1.65) pts += 24;
    else if (extPct <= 2.6) pts += 12;

    const nearZone = wantBull ? zoneReport.nearestSupportZone : zoneReport.nearestResistanceZone;
    if (nearZone && nearZone.distanceAtr <= 1.25) pts += 25;
    if (
        (wantBull && pa.breakoutRetest === BreakoutDirection.BULLISH) ||
        (!wantBull && pa.breakoutRetest === BreakoutDirection.BEARISH)
    ) {
        pts += 22;
    }
    if (fib?.goldenPocket && Math.abs(mom.ema20) > 0 && fib.activeInteraction !== "NONE") {
        pts += 15;
    }
    if (vwap && vwap.valid && ((wantBull && vwap.priceDistancePct >= -1.2) || (!wantBull && vwap.priceDistancePct <= 1.2))) {
        pts += 10;
    }
    if (timing && timing.entryQualityScore >= 70) {
        pts = Math.max(pts, Math.trunc(timing.entryQualityScore * 0.9));
    }
    return clamp(pts, 0, 100);
}

function computeSweepTrapScore(
    wantBull: boolean,
    liquidity: LiquidityAnalysis,
    failedBreakout: FailedBreakoutAnalysis | null,
    missing: string[]
): number {
    let pts = 0;
    const sweep = liquidity.latestSweep;
    if (sweep && sweep.confirmedByClose && sweep.sweepBarAge <= 6) {
        if (sweep.isBullishReclaim === wantBull) pts += 55;
        else return 0;
    }
    if (failedBreakout) {
        if (wantBull && failedBreakout.hasActiveBearTrap) pts += 45;
        else if (!wantBull && failedBreakout.hasActiveBullTrap) pts += 45;
        if ((wantBull && failedBreakout.hasActiveBullTrap) || (!wantBull && failedBreakout.hasActiveBearTrap)) {
            return 0;
        }
    } else {
        missing.push("Failed Breakout Detector");
    }
    return clamp(pts, 0, 100);
}

function computeVolumeOrderFlowScore(
    wantBull: boolean,
    mom: MomentumVolumeSnapshot,
    orderFlow: OrderFlowAnalysis | null,
    openInterest: OpenInterestAnalysis | null,
    missing: string[]
): number {
    let pts =
        mom.volumeRatio >= 1.5
            ? 60
            : mom.volumeRatio >= 1.15
            ? 45
            : mom.volumeRatio >= 0.85
            ? 30
            : 10;

    if (orderFlow && orderFlow.dataQuality === ModuleDataQuality.VALID) {
        const alignedOf =
            (wantBull && orderFlow.direction === ModuleDirection.BULLISH) ||
            (!wantBull && orderFlow.direction === ModuleDirection.BEARISH);
        const opposingOf =
            (wantBull && orderFlow.direction === ModuleDirection.BEARISH) ||
            (!wantBull && orderFlow.direction === ModuleDirection.BULLISH);
        if (alignedOf) pts += 25;
        else if (opposingOf && orderFlow.confirmationStatus === ConfirmationStatus.REJECTED) pts = Math.max(0, pts - 20);
    } else {
        missing.push("Live Order Flow");
    }

    if (openInterest && openInterest.dataQuality === ModuleDataQuality.VALID) {
        const oiAligned =
            (wantBull && openInterest.direction === ModuleDirection.BULLISH) ||
            (!wantBull && openInterest.direction === ModuleDirection.BEARISH);
        if (oiAligned) pts += 15;
    }
    return clamp(pts, 0, 100);
}

function computeReversalHeadwindScore(wantBull: boolean, lifecycle: TrendLifecycleReport): number {
    const opposingRev =
        (wantBull && lifecycle.reversalDirection === "BEARISH_REVERSAL") ||
        (!wantBull && lifecycle.reversalDirection === "BULLISH_REVERSAL");
    if (!opposingRev) {
        return clamp(100 - Math.trunc(lifecycle.exhaustionScore / 3), 55, 100);
    }
    return clamp(100 - lifecycle.reversalProgressScore, 0, 100);
}

function computeRangeBoundaryScore(
    wantBull: boolean,
    zoneReport: ZoneLiquidityReport,
    pa: PriceActionSetup,
    vwap: VwapAnalysis | null
): number {
    const zone = wantBull ? zoneReport.nearestSupportZone : zoneReport.nearestResistanceZone;
    let pts = 0;
    if (zone) {
        if (zone.distanceAtr <= 0.6) pts += 60;
        else if (zone.distanceAtr <= 1.2) pts += 42;
        else if (zone.distanceAtr <= 2.0) pts += 20;
    }
    if (
        (wantBull && pa.srReaction === SrReactionType.SUPPORT_BOUNCE) ||
        (!wantBull && pa.srReaction === SrReactionType.RESISTANCE_REJECTION)
    ) {
        pts += 30;
    }
    if (vwap && vwap.valid && Math.abs(vwap.sigmaDeviation) >= 1.2) pts += 10;
    return clamp(pts, 0, 100);
}

function computeSqueezeContractionScore(regime: MarketRegimeReport, mom: MomentumVolumeSnapshot): number {
    let pts = 0;
    if (regime.regime === MarketRegime8.VOLATILITY_COMPRESSION) pts += 55;
    if (regime.bbWidthPercentile <= 25.0) pts += 25;
    if (mom.atrPct <= 1.5) pts += 20;
    return clamp(pts, 0, 100);
}

function computeBreakoutConfirmScore(
    wantBull: boolean,
    pa: PriceActionSetup,
    triggerType: EntryTriggerType,
    mom: MomentumVolumeSnapshot
): number {
    let pts = 0;
    if (
        (wantBull && pa.confirmedBreakout === BreakoutDirection.BULLISH) ||
        (!wantBull && pa.confirmedBreakout === BreakoutDirection.BEARISH)
    ) {
        pts += 60;
    } else if (
        (wantBull && pa.breakoutRetest === BreakoutDirection.BULLISH) ||
        (!wantBull && pa.breakoutRetest === BreakoutDirection.BEARISH)
    ) {
        pts += 55;
    }
    if (
        triggerType === EntryTriggerType.CONFIRMED_BREAKOUT ||
        triggerType === EntryTriggerType.PATTERN_BREAKOUT ||
        triggerType === EntryTriggerType.BREAKOUT_RETEST
    ) {
        pts += 25;
    }
    if (mom.volumeRatio >= 1.25) pts += 15;
    return clamp(pts, 0, 100);
}

function computeVolatilityControlScore(
    regime: MarketRegimeReport,
    mom: MomentumVolumeSnapshot,
    lifecycle: TrendLifecycleReport
): number {
    let pts = 50;
    const absExt = Math.abs(lifecycle.extensionAtr);
    if (absExt <= 1.6) pts += 30;
    else if (absExt >= 2.2) pts -= 30;
    if (mom.atrPct <= 4.0) pts += 20;
    if (regime.volumeRatio >= 1.0) pts += 10;
    return clamp(pts, 0, 100);
}

export function scoreDynamicWeights(params: {
    strategy: AdaptiveStrategyType;
    candidateIsShort: boolean;
    regimeReport: MarketRegimeReport;
    lifecycleReport: TrendLifecycleReport;
    mtfAssessment: AdaptiveMtfAssessment;
    momentumReport: MomentumVolumeSnapshot;
    structure: MarketStructureAnalysis | null;
    priceAction: PriceActionSetup;
    zoneReport: ZoneLiquidityReport;
    liquidity: LiquidityAnalysis;
    failedBreakout: FailedBreakoutAnalysis | null;
    fibonacci: FibonacciAnalysis | null;
    vwap: VwapAnalysis | null;
    orderFlow: OrderFlowAnalysis | null;
    openInterest: OpenInterestAnalysis | null;
    smartEntryTiming: SmartEntryTimingAnalysis | null;
    triggerType: EntryTriggerType;
    historicalReport?: HistoricalIntelligenceReport | null;
}): AdaptiveWeightProfile {
    const {
        strategy,
        candidateIsShort,
        regimeReport,
        lifecycleReport,
        mtfAssessment,
        momentumReport,
        structure,
        priceAction,
        zoneReport,
        liquidity,
        failedBreakout,
        fibonacci,
        vwap,
        orderFlow,
        openInterest,
        smartEntryTiming,
        triggerType,
        historicalReport = null
    } = params;

    const wantBull = !candidateIsShort;
    const missingFactors: string[] = [];

    const structureScore = computeOrthogonalStructureScore(wantBull, structure, priceAction, missingFactors);
    const chochBosShiftScore = computeChochBosShiftScore(wantBull, structure, priceAction, missingFactors);
    const momentumTrendScore = computeOrthogonalMomentumScore(wantBull, momentumReport, regimeReport, strategy);
    const divergenceScore = computeDivergenceScore(wantBull, momentumReport, lifecycleReport);
    const entryLocationScore = computeEntryLocationScore(
        wantBull,
        priceAction,
        zoneReport,
        fibonacci,
        vwap,
        momentumReport,
        smartEntryTiming
    );
    const sweepTrapScore = computeSweepTrapScore(wantBull, liquidity, failedBreakout, missingFactors);
    const volumeOrderFlowScore = computeVolumeOrderFlowScore(
        wantBull,
        momentumReport,
        orderFlow,
        openInterest,
        missingFactors
    );
    const reversalSafetyScore = computeReversalHeadwindScore(wantBull, lifecycleReport);
    const rangeBoundaryScore = computeRangeBoundaryScore(wantBull, zoneReport, priceAction, vwap);
    const squeezeScore = computeSqueezeContractionScore(regimeReport, momentumReport);
    const breakoutConfirmScore = computeBreakoutConfirmScore(wantBull, priceAction, triggerType, momentumReport);
    const volControlScore = computeVolatilityControlScore(regimeReport, momentumReport, lifecycleReport);

    let buckets: Array<[string, number, number, string]>;
    if (
        strategy === AdaptiveStrategyType.BULLISH_TREND_FOLLOWING ||
        strategy === AdaptiveStrategyType.BEARISH_TREND_FOLLOWING
    ) {
        buckets = [
            ["Market Structure", 30, structureScore, "HH/HL or LH/LL + BOS alignment"],
            ["Trend Momentum", 25, momentumTrendScore, "EMA stack + RSI/MACD trend impulse"],
            ["Entry Location & Pullback", 20, entryLocationScore, "EMA20/GP/S&R pullback discipline"],
            ["Volume / Order Flow", 15, volumeOrderFlowScore, "Relative volume + order-flow confirmation"],
            ["Reversal Headwind Safety", 10, reversalSafetyScore, "Absence of opposing trend exhaustion"]
        ];
    } else if (
        strategy === AdaptiveStrategyType.BULLISH_REVERSAL ||
        strategy === AdaptiveStrategyType.BEARISH_REVERSAL
    ) {
        buckets = [
            ["CHoCH / BOS Shift", 25, chochBosShiftScore, "Structural break against prior trend"],
            ["Liquidity Sweep / Failed Breakout", 20, sweepTrapScore, "Stop-hunt reclaim or failed breakout trap"],
            ["Momentum Divergence & Exhaustion", 20, divergenceScore, "RSI/MACD divergence & prior move fatigue"],
            ["Retest / Entry Location", 20, entryLocationScore, "Demand/supply, VWAP/GP zone & trigger location"],
            ["Volume / Order Flow", 15, volumeOrderFlowScore, "Reversal displacement volume & flow"]
        ];
    } else if (strategy === AdaptiveStrategyType.RANGE_MARKET) {
        buckets = [
            ["Range S&R Boundary", 30, rangeBoundaryScore, "Proximity & reaction at range high/low"],
            ["Liquidity Sweep / False Breakout", 25, sweepTrapScore, "Range-edge sweep or failed breakout"],
            ["Mean-Reversion Momentum", 20, divergenceScore, "Non-trending oscillator stretch & turn"],
            ["Entry Confirmation", 15, entryLocationScore, "Closed candle rejection / reclaim trigger"],
            ["Volume / Order Flow", 10, volumeOrderFlowScore, "Absorption / delta reaction"]
        ];
    } else if (strategy === AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT) {
        buckets = [
            ["Volatility Compression", 25, squeezeScore, "Bollinger squeeze & ATR contraction base"],
            ["Confirmed Breakout Close", 25, breakoutConfirmScore, "Closed-candle breakout outside compression"],
            ["Volume Expansion", 20, volumeOrderFlowScore, "Breakout volume participation & flow"],
            ["Breakout Retest / Location", 15, entryLocationScore, "Clean breakout clearance without chasing"],
            [
                "MTF & Structural Alignment",
                15,
                Math.trunc((mtfAssessment.alignmentScore + structureScore) / 2),
                "Boundary & timeframe room"
            ]
        ];
    } else {
        buckets = [
            ["Structural Integrity", 30, structureScore, "Clean higher/lower swing structure in wide tape"],
            ["Volatility & Risk Control", 20, volControlScore, "Bounded ATR extension & spread stability"],
            ["Liquidity / Sweep Confirmation", 20, sweepTrapScore, "Sweep or trap confirmation around key pools"],
            ["Momentum Alignment", 15, momentumTrendScore, "Impulse direction without extreme chasing"],
            ["Volume / Order Flow", 15, volumeOrderFlowScore, "Active Futures participation"]
        ];
    }

    let weightedSum = 0;
    const entries: AdaptiveWeightEntry[] = buckets.map(([factorName, weightPct, rawScore, detail]) => {
        const clamped = clamp(Math.trunc(rawScore), 0, 100);
        const contrib = clamped * (weightPct / 100.0);
        weightedSum += contrib;
        return {
            factorName,
            rawNormalizedScore: clamped,
            weightPct,
            weightedContribution: contrib,
            evidencePresent: clamped > 0,
            detail: `${detail} (${clamped}/100 @ ${Math.trunc(weightPct)}%)`
        };
    });

    const historicalImpact = historicalReport
        ? HistoricalEvidenceProvider.evaluateImpact(historicalReport, candidateIsShort)
        : null;
    if (historicalImpact && historicalImpact.available) {
        weightedSum += historicalImpact.scoreAdjustment;
    }

    return {
        strategyType: strategy,
        normalizedScore: clamp(Math.round(weightedSum), 0, 100),
        entries,
        missingFactors: Array.from(new Set(missingFactors)),
        antiDoubleCountNote:
            "Orthogonal buckets prevent double-counting overlapping BOS, sweep, and momentum signals; missing feeds contribute 0 positive score.",
        historicalEvidenceImpact: historicalImpact
    };
}
