import {
    MarketRegime8,
    StrategyPermission,
    type MarketRegimeReport
} from "./regime.ts";
import {
    MarketStructureState,
    StructureBreakType,
    type MarketStructureAnalysis,
    type StructureBreakEvent
} from "./structure.ts";
import {
    BreakoutDirection,
    CandlePatternType,
    SrReactionType,
    type PriceActionSetup
} from "./priceAction.ts";
import type { LiquidityAnalysis, SmartMoneyAnalysis, ZoneLiquidityReport } from "./zones.ts";
import { CandlestickDirection, CandlestickPatternState, PatternState, type PatternDetectionReport } from "./patterns.ts";
import type { NetTradePlan } from "./risk.ts";
import type { FailedBreakoutAnalysis } from "./failedBreakout.ts";
import { ObstacleDecision, type StructuralObstacleAssessment } from "./obstacles.ts";
import { SmartEntryTimingState, type SmartEntryTimingAnalysis } from "./smartEntry.ts";
import type { OrderFlowAnalysis } from "./orderFlow.ts";
import {
    AdaptiveStrategyType,
    type AdaptivePreTimingResult
} from "./adaptiveModels.ts";

export const FinalSignalOutcome = {
    CONFIRMED_LONG: "CONFIRMED_LONG",
    CONFIRMED_SHORT: "CONFIRMED_SHORT",
    WAIT: "WAIT",
    INVALID_SETUP: "INVALID_SETUP",
    NO_TRADE: "NO_TRADE",
    DATA_UNAVAILABLE: "DATA_UNAVAILABLE"
} as const;
export type FinalSignalOutcome = (typeof FinalSignalOutcome)[keyof typeof FinalSignalOutcome];

export const EntryTriggerType = {
    BREAKOUT_RETEST: "BREAKOUT_RETEST",
    LIQUIDITY_SWEEP_CONFIRMATION: "LIQUIDITY_SWEEP_CONFIRMATION",
    PATTERN_BREAKOUT: "PATTERN_BREAKOUT",
    CONFIRMED_BREAKOUT: "CONFIRMED_BREAKOUT",
    SR_REJECTION: "SR_REJECTION",
    BOS_CHOCH_CONFIRMATION: "BOS_CHOCH_CONFIRMATION",
    NONE: "NONE"
} as const;
export type EntryTriggerType = (typeof EntryTriggerType)[keyof typeof EntryTriggerType];

export const HardRejectionReason = {
    DATA_UNAVAILABLE: "DATA_UNAVAILABLE",
    SPOT_FALLBACK_ACTIVE: "SPOT_FALLBACK_ACTIVE",
    MAJOR_HTF_CONFLICT: "MAJOR_HTF_CONFLICT",
    REGIME_MISMATCH: "REGIME_MISMATCH",
    EXTREME_OVEREXTENSION: "EXTREME_OVEREXTENSION",
    NO_CONFIRMED_TRIGGER: "NO_CONFIRMED_TRIGGER",
    MISSING_INVALIDATION_OR_SL: "MISSING_INVALIDATION_OR_SL",
    POOR_NET_RISK_REWARD: "POOR_NET_RISK_REWARD",
    OPPOSING_OBSTACLE_WALL: "OPPOSING_OBSTACLE_WALL",
    TREND_REVERSAL_INVALIDATION: "TREND_REVERSAL_INVALIDATION"
} as const;
export type HardRejectionReason = (typeof HardRejectionReason)[keyof typeof HardRejectionReason];

export interface CategoryScore {
    category: string;
    score: number;
    maxScore: number;
    summary: string;
}

export interface ScorePenalty {
    code: string;
    pointsDeducted: number;
    reason: string;
}

export interface LayeredScoreBreakdown {
    categories: CategoryScore[];
    rawScore: number;
    penalties: ScorePenalty[];
    totalPenalty: number;
    finalScore: number;
    hardRejections: HardRejectionReason[];
}

export interface MtfStructureSummaryInput {
    overallBias: "STRONG_BULLISH" | "BULLISH" | "NEUTRAL" | "BEARISH" | "STRONG_BEARISH";
    alignmentScore: number;
    hasMajorConflict: boolean;
    hasModerateConflict: boolean;
    conflictSummary: string | null;
}

export interface SetupScoringInput {
    entryTimeframe: string;
    isShort: boolean;
    hasMtfConsensus: boolean;
    dataValid: boolean;
    allStrictGatesPassed?: boolean;
    slValid: boolean;
    rrPassed: boolean;
    regimeReport: MarketRegimeReport;
    mtfSummary: MtfStructureSummaryInput;
    entryStructure: MarketStructureAnalysis;
    entryPa: PriceActionSetup;
    liquidity: LiquidityAnalysis;
    smc: SmartMoneyAnalysis;
    zoneReport: ZoneLiquidityReport;
    patternReport: PatternDetectionReport;
    failedBreakout: FailedBreakoutAnalysis | null;
    obstacleAssessment: StructuralObstacleAssessment;
    smartEntryTiming: SmartEntryTimingAnalysis;
    rsi14: number;
    macdHist: number;
    prevMacdHist: number;
    priceVsEma20Pct: number;
    volumeRatio: number;
    fundingRate: number | null;
    netTradePlan: NetTradePlan | null;
    orderFlow?: OrderFlowAnalysis | null;
    reversalInvalidated?: boolean;
    hasTrendlineBreakAligned?: boolean;
    hasTrendlineBreakStructure?: boolean;
    trendlineBreakDescription?: string | null;
    confirmationConflicts?: string[];
    scoreThreshold?: number;
    waveConfluenceAdjustment?: number;
    waveBlocksSignal?: boolean;
    adaptivePreResult?: AdaptivePreTimingResult | null;
}

export interface SetupScoringResult {
    entryTriggerType: EntryTriggerType;
    entryTriggerDetail: string;
    scoreBreakdown: LayeredScoreBreakdown;
    finalOutcome: FinalSignalOutcome;
    waitMissingConfirmation: string | null;
}

function isBreakBullish(evt: StructureBreakEvent | null): boolean {
    return evt?.type === StructureBreakType.BOS_BULLISH || evt?.type === StructureBreakType.CHOCH_BULLISH;
}

function isBreakBearish(evt: StructureBreakEvent | null): boolean {
    return evt?.type === StructureBreakType.BOS_BEARISH || evt?.type === StructureBreakType.CHOCH_BEARISH;
}

export function resolveEntryTrigger(
    isShort: boolean,
    entryPa: PriceActionSetup,
    liquidity: LiquidityAnalysis,
    patternReport: PatternDetectionReport,
    entryStructure: MarketStructureAnalysis,
    entryTimeframe: string,
    hasTrendlineBreakAligned = false,
    trendlineBreakDescription: string | null = null
): { triggerType: EntryTriggerType; detail: string } {
    const hasRetest = (!isShort && entryPa.breakoutRetest === BreakoutDirection.BULLISH) ||
        (isShort && entryPa.breakoutRetest === BreakoutDirection.BEARISH);
    if (hasRetest) {
        return {
            triggerType: EntryTriggerType.BREAKOUT_RETEST,
            detail: `Closed-candle breakout-retest hold on ${entryTimeframe}`
        };
    }

    const sweep = liquidity.latestSweep;
    const hasBreakout = (!isShort && entryPa.confirmedBreakout === BreakoutDirection.BULLISH) ||
        (isShort && entryPa.confirmedBreakout === BreakoutDirection.BEARISH);

    if (sweep && sweep.confirmedByClose && sweep.sweepBarAge === 0 &&
        ((!isShort && sweep.isBullishReclaim) || (isShort && !sweep.isBullishReclaim))
    ) {
        return {
            triggerType: EntryTriggerType.LIQUIDITY_SWEEP_CONFIRMATION,
            detail: `Confirmed ${sweep.poolType} sweep + reclaim close (0b ago)`
        };
    }

    const pat = patternReport.primaryConfirmedPattern;
    if (pat && pat.directionIsShort === isShort &&
        (pat.state === PatternState.CONFIRMED_BREAKOUT || pat.state === PatternState.RETESTING_BREAKOUT)
    ) {
        return {
            triggerType: EntryTriggerType.PATTERN_BREAKOUT,
            detail: `Confirmed ${pat.kind} breakout close @ ${pat.breakoutLevel.toFixed(4)}`
        };
    }

    if (hasBreakout) {
        return {
            triggerType: EntryTriggerType.CONFIRMED_BREAKOUT,
            detail: `Closed-candle structural breakout on ${entryTimeframe}`
        };
    }

    if (sweep && sweep.confirmedByClose && sweep.sweepBarAge <= 3 &&
        ((!isShort && sweep.isBullishReclaim) || (isShort && !sweep.isBullishReclaim))
    ) {
        return {
            triggerType: EntryTriggerType.LIQUIDITY_SWEEP_CONFIRMATION,
            detail: `Confirmed ${sweep.poolType} sweep + reclaim close (${sweep.sweepBarAge}b ago)`
        };
    }

    const hasSr = (!isShort && entryPa.srReaction === SrReactionType.SUPPORT_BOUNCE) ||
        (isShort && entryPa.srReaction === SrReactionType.RESISTANCE_REJECTION);
    const wantCandleDir = !isShort ? CandlestickDirection.BULLISH : CandlestickDirection.BEARISH;
    const hasCandle = entryPa.candlePatternDirection === wantCandleDir &&
        entryPa.candlePatternState === CandlestickPatternState.CONFIRMED_PATTERN;
    if (hasSr || hasCandle) {
        return {
            triggerType: EntryTriggerType.SR_REJECTION,
            detail: `${entryPa.srReaction} / ${hasCandle ? entryPa.candlePattern : "S&R close"} closed-bar reaction`
        };
    }

    const evt = entryStructure.lastEvent;
    if ((evt && evt.ageBars <= 4 && ((!isShort && isBreakBullish(evt)) || (isShort && isBreakBearish(evt)))) ||
        hasTrendlineBreakAligned
    ) {
        return {
            triggerType: EntryTriggerType.BOS_CHOCH_CONFIRMATION,
            detail: trendlineBreakDescription ?? `${evt!.type} @ ${evt!.brokenLevel.toFixed(4)}`
        };
    }

    return {
        triggerType: EntryTriggerType.NONE,
        detail: "Awaiting closed-candle breakout, retest, sweep reclaim, or S&R rejection"
    };
}

export function evaluateSetupScoring(input: SetupScoringInput): SetupScoringResult {
    const {
        entryTimeframe,
        isShort,
        hasMtfConsensus,
        dataValid,
        slValid,
        rrPassed,
        regimeReport,
        mtfSummary,
        entryStructure,
        entryPa,
        liquidity,
        smc,
        zoneReport,
        patternReport,
        failedBreakout,
        obstacleAssessment,
        smartEntryTiming,
        rsi14,
        macdHist,
        prevMacdHist,
        priceVsEma20Pct,
        volumeRatio,
        fundingRate,
        netTradePlan,
        orderFlow = null,
        reversalInvalidated = false,
        hasTrendlineBreakAligned = false,
        hasTrendlineBreakStructure = hasTrendlineBreakAligned,
        trendlineBreakDescription = null,
        confirmationConflicts = [],
        scoreThreshold = 80,
        waveConfluenceAdjustment = 0,
        waveBlocksSignal = false,
        adaptivePreResult = null
    } = input;

    const { triggerType, detail: triggerDetail } = resolveEntryTrigger(
        isShort,
        entryPa,
        liquidity,
        patternReport,
        entryStructure,
        entryTimeframe,
        hasTrendlineBreakAligned,
        trendlineBreakDescription
    );

    const isAlignedStrongTrend = (!isShort && regimeReport.regime === MarketRegime8.STRONG_BULLISH_TREND) ||
        (isShort && regimeReport.regime === MarketRegime8.STRONG_BEARISH_TREND);
    const isChochEvent = entryStructure.lastEvent?.type === StructureBreakType.CHOCH_BULLISH ||
        entryStructure.lastEvent?.type === StructureBreakType.CHOCH_BEARISH;

    const selectedAdaptiveStrategy = adaptivePreResult?.selectedStrategy ?? null;
    const isReversalStrategy = selectedAdaptiveStrategy === AdaptiveStrategyType.BULLISH_REVERSAL ||
        selectedAdaptiveStrategy === AdaptiveStrategyType.BEARISH_REVERSAL;
    const isBreakoutStrategy = selectedAdaptiveStrategy === AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT;
    const isRangeStrategy = selectedAdaptiveStrategy === AdaptiveStrategyType.RANGE_MARKET;

    let inferredStrategy: StrategyPermission;
    if (isReversalStrategy) {
        inferredStrategy = StrategyPermission.REVERSAL_CHOCH_SWEEP;
    } else if (isBreakoutStrategy) {
        inferredStrategy = StrategyPermission.BREAKOUT_CONTINUATION;
    } else if (isRangeStrategy) {
        inferredStrategy = StrategyPermission.MEAN_REVERSION_SR;
    } else {
        switch (triggerType) {
            case EntryTriggerType.CONFIRMED_BREAKOUT:
            case EntryTriggerType.PATTERN_BREAKOUT:
                inferredStrategy = StrategyPermission.BREAKOUT_CONTINUATION;
                break;
            case EntryTriggerType.BREAKOUT_RETEST:
                inferredStrategy = StrategyPermission.TREND_FOLLOWING_PULLBACK;
                break;
            case EntryTriggerType.SR_REJECTION:
                inferredStrategy = regimeReport.regime === MarketRegime8.RANGE_BOUND
                    ? StrategyPermission.MEAN_REVERSION_SR
                    : StrategyPermission.TREND_FOLLOWING_PULLBACK;
                break;
            case EntryTriggerType.LIQUIDITY_SWEEP_CONFIRMATION:
                inferredStrategy = isAlignedStrongTrend
                    ? StrategyPermission.TREND_FOLLOWING_PULLBACK
                    : StrategyPermission.REVERSAL_CHOCH_SWEEP;
                break;
            case EntryTriggerType.BOS_CHOCH_CONFIRMATION:
                inferredStrategy = isAlignedStrongTrend && !isChochEvent
                    ? StrategyPermission.TREND_FOLLOWING_PULLBACK
                    : StrategyPermission.REVERSAL_CHOCH_SWEEP;
                break;
            case EntryTriggerType.NONE:
            default:
                inferredStrategy = StrategyPermission.TREND_FOLLOWING_PULLBACK;
                break;
        }
    }

    const activeRegimePerms = adaptivePreResult?.contextualRegimeReport.contextualStrategies ??
        regimeReport.contextualStrategies ??
        regimeReport.permittedStrategies;
    const regimePermits = regimeReport.regime !== MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA && (
        activeRegimePerms.includes(inferredStrategy) ||
        ((regimeReport.regime === MarketRegime8.WEAK_TREND ||
            (regimeReport.regime === MarketRegime8.TREND_TRANSITION && (hasMtfConsensus || adaptivePreResult?.mtfAssessment.allowsCandidate === true))) &&
            triggerType !== EntryTriggerType.NONE) ||
        selectedAdaptiveStrategy === AdaptiveStrategyType.HIGH_VOLATILITY
    );

    const isOverextended = Math.abs(priceVsEma20Pct) > 4.5 ||
        (smartEntryTiming.timingState === SmartEntryTimingState.WAIT_PULLBACK && Math.abs(priceVsEma20Pct) > 2.8);

    // 1. Market Regime Suitability (0..10 pts)
    let cat1Regime = 5;
    if (regimeReport.regime === MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA) cat1Regime = 0;
    else if (!regimePermits) cat1Regime = 2;
    else if (regimeReport.regime === MarketRegime8.STRONG_BULLISH_TREND || regimeReport.regime === MarketRegime8.STRONG_BEARISH_TREND) cat1Regime = 10;
    else if (regimeReport.regime === MarketRegime8.WEAK_TREND) cat1Regime = 8;
    else if (regimeReport.regime === MarketRegime8.VOLATILITY_COMPRESSION) cat1Regime = 7;
    else if (regimeReport.regime === MarketRegime8.RANGE_BOUND) cat1Regime = 6;

    // 2. Higher-Timeframe Alignment (0..15 pts)
    let cat2Htf = 4;
    if (adaptivePreResult && !adaptivePreResult.mtfAssessment.conflictBlocksStrategy) {
        if (hasMtfConsensus && !mtfSummary.hasMajorConflict) {
            const biasAligned = !isShort
                ? (mtfSummary.overallBias === "STRONG_BULLISH" || mtfSummary.overallBias === "BULLISH")
                : (mtfSummary.overallBias === "STRONG_BEARISH" || mtfSummary.overallBias === "BEARISH");
            if (biasAligned && mtfSummary.alignmentScore >= 85) cat2Htf = 15;
            else if (biasAligned) cat2Htf = 13;
            else cat2Htf = 9;
        } else {
            const mtfPct = adaptivePreResult.mtfAssessment.alignmentScore;
            cat2Htf = mtfPct >= 80 ? 13 : mtfPct >= 60 ? 11 : 8;
        }
    } else if (hasMtfConsensus) {
        const biasAligned = !isShort
            ? (mtfSummary.overallBias === "STRONG_BULLISH" || mtfSummary.overallBias === "BULLISH")
            : (mtfSummary.overallBias === "STRONG_BEARISH" || mtfSummary.overallBias === "BEARISH");
        if (biasAligned && !mtfSummary.hasMajorConflict && mtfSummary.alignmentScore >= 85) cat2Htf = 15;
        else if (biasAligned && !mtfSummary.hasMajorConflict) cat2Htf = 13;
        else if (biasAligned) cat2Htf = 9;
    }

    // 3. Market Structure Quality (0..15 pts)
    const structOk = (!isShort && entryPa.structure === MarketStructureState.UPTREND_HH_HL) ||
        (isShort && entryPa.structure === MarketStructureState.DOWNTREND_LH_LL);
    const recentEvt = entryStructure.lastEvent !== null && entryStructure.lastEvent.ageBars <= 8 &&
        ((!isShort && isBreakBullish(entryStructure.lastEvent)) || (isShort && isBreakBearish(entryStructure.lastEvent)));
    const hasBreakoutOrRetest = (!isShort && (entryPa.confirmedBreakout === BreakoutDirection.BULLISH || entryPa.breakoutRetest === BreakoutDirection.BULLISH)) ||
        (isShort && (entryPa.confirmedBreakout === BreakoutDirection.BEARISH || entryPa.breakoutRetest === BreakoutDirection.BEARISH));
    let cat3Structure = 2;
    if (structOk && (recentEvt || hasTrendlineBreakStructure)) cat3Structure = 15;
    else if (structOk) cat3Structure = 13;
    else if (recentEvt || hasTrendlineBreakStructure) cat3Structure = 10;
    else if (hasBreakoutOrRetest) cat3Structure = 7;
    else if (entryPa.structure === MarketStructureState.TRANSITION) cat3Structure = 6;

    // 4. S&R & Liquidity Quality (0..15 pts)
    const sweep = liquidity.latestSweep &&
        liquidity.latestSweep.confirmedByClose &&
        liquidity.latestSweep.sweepBarAge <= 4 &&
        ((!isShort && liquidity.latestSweep.isBullishReclaim) || (isShort && !liquidity.latestSweep.isBullishReclaim))
        ? liquidity.latestSweep
        : null;
    const hasRetest = (!isShort && entryPa.breakoutRetest === BreakoutDirection.BULLISH) ||
        (isShort && entryPa.breakoutRetest === BreakoutDirection.BEARISH);
    const hasBreakout = (!isShort && entryPa.confirmedBreakout === BreakoutDirection.BULLISH) ||
        (isShort && entryPa.confirmedBreakout === BreakoutDirection.BEARISH);
    const smcAligned = (!isShort && smc.alignedBullishConfluence) || (isShort && smc.alignedBearishConfluence);
    const nearZone = !isShort
        ? (zoneReport.nearestSupportZone !== null && zoneReport.nearestSupportZone.distanceAtr <= 1.2)
        : (zoneReport.nearestResistanceZone !== null && zoneReport.nearestResistanceZone.distanceAtr <= 1.2);

    let cat4Zone = 5;
    if (sweep && (nearZone || smcAligned)) cat4Zone = 15;
    else if (hasRetest) cat4Zone = 15;
    else if (hasBreakout || sweep) cat4Zone = 13;
    else if (nearZone && smcAligned) cat4Zone = 12;
    else if (nearZone || smcAligned) cat4Zone = 10;

    // 5. Chart & Candle Patterns (0..10 pts)
    const targetDir = !isShort ? CandlestickDirection.BULLISH : CandlestickDirection.BEARISH;
    const opposingDir = !isShort ? CandlestickDirection.BEARISH : CandlestickDirection.BULLISH;
    const confirmedChart = patternReport.chartPatterns.find(p =>
        p.directionIsShort === isShort &&
        (p.state === PatternState.CONFIRMED_BREAKOUT || p.state === PatternState.RETESTING_BREAKOUT)
    ) ?? null;
    const alignedCandle = patternReport.candlestickPatterns.find(p =>
        p.direction === targetDir && p.patternState === CandlestickPatternState.CONFIRMED_PATTERN
    ) ?? null;
    const opposingCandle = patternReport.candlestickPatterns.find(p =>
        p.direction === opposingDir && p.patternState === CandlestickPatternState.CONFIRMED_PATTERN
    ) ?? null;
    const paAlignedCandle = entryPa.candlePatternDirection === targetDir &&
        entryPa.candlePatternState === CandlestickPatternState.CONFIRMED_PATTERN;
    const waveAdj = Math.max(-8, Math.min(6, Math.round(waveConfluenceAdjustment)));
    const waveCatBoost = waveAdj > 0 ? waveAdj : 0;
    let cat5Pattern = 3;
    if (confirmedChart && alignedCandle) cat5Pattern = 10;
    else if (confirmedChart) cat5Pattern = 9;
    else if (alignedCandle && alignedCandle.qualityScore >= 75) cat5Pattern = 8;
    else if (alignedCandle) cat5Pattern = 7;
    else if (paAlignedCandle) cat5Pattern = 6;
    else if (hasBreakoutOrRetest) cat5Pattern = 6;
    else if (patternReport.chartPatterns.some(p => p.directionIsShort === isShort)) cat5Pattern = 5;
    if (opposingCandle && !alignedCandle && !paAlignedCandle) {
        cat5Pattern = Math.max(0, cat5Pattern - 3);
    }
    cat5Pattern = Math.max(0, Math.min(10, cat5Pattern + waveCatBoost));

    // 6. Momentum Confirmation (0..10 pts)
    let macdPts = 0;
    if (!isShort) {
        if (macdHist > 0.0 && macdHist > prevMacdHist) macdPts = 5;
        else if (macdHist > 0.0) macdPts = 4;
        else if (macdHist > prevMacdHist) macdPts = isReversalStrategy ? 3 : 2;
    } else {
        if (macdHist < 0.0 && macdHist < prevMacdHist) macdPts = 5;
        else if (macdHist < 0.0) macdPts = 4;
        else if (macdHist < prevMacdHist) macdPts = isReversalStrategy ? 3 : 2;
    }
    let rsiPts = 0;
    if (!isShort) {
        if (rsi14 >= 48.0 && rsi14 <= 66.0) rsiPts = 5;
        else if (isReversalStrategy && rsi14 >= 28.0 && rsi14 <= 68.0) rsiPts = 4;
        else if (rsi14 >= 42.0 && rsi14 <= 70.0) rsiPts = 4;
    } else {
        if (rsi14 >= 34.0 && rsi14 <= 52.0) rsiPts = 5;
        else if (isReversalStrategy && rsi14 >= 32.0 && rsi14 <= 72.0) rsiPts = 4;
        else if (rsi14 >= 30.0 && rsi14 <= 58.0) rsiPts = 4;
    }
    const cat6Momentum = Math.max(0, Math.min(10, macdPts + rsiPts));

    // 7. Volume Confirmation (0..10 pts)
    let cat7VolumeBase = 1;
    if (volumeRatio >= 1.5) cat7VolumeBase = 9;
    else if (volumeRatio >= 1.2) cat7VolumeBase = 8;
    else if (volumeRatio >= 1.0) cat7VolumeBase = 6;
    else if (volumeRatio >= 0.75) cat7VolumeBase = 4;
    const ofVolBonus = orderFlow && (orderFlow.volumeAnomalyDetected || (orderFlow.executedDeltaRatio !== null && Math.abs(orderFlow.executedDeltaRatio) > 0.15)) ? 1 : 0;
    const cat7Volume = Math.max(0, Math.min(10, cat7VolumeBase + ofVolBonus));

    // 8. Entry Trigger Quality (0..15 pts)
    let cat8Trigger = 9;
    if (triggerType === EntryTriggerType.NONE) cat8Trigger = 0;
    else if (isOverextended || smartEntryTiming.timingState === SmartEntryTimingState.WAIT_PULLBACK) cat8Trigger = 7;
    else if (triggerType === EntryTriggerType.BREAKOUT_RETEST || triggerType === EntryTriggerType.LIQUIDITY_SWEEP_CONFIRMATION) cat8Trigger = 15;
    else if (triggerType === EntryTriggerType.PATTERN_BREAKOUT || triggerType === EntryTriggerType.CONFIRMED_BREAKOUT) {
        cat8Trigger = regimeReport.regime === MarketRegime8.HIGH_VOLATILITY ? 12 : 14;
    } else if (triggerType === EntryTriggerType.SR_REJECTION || triggerType === EntryTriggerType.BOS_CHOCH_CONFIRMATION) {
        cat8Trigger = 12;
    }

    const categories: CategoryScore[] = [
        { category: "Market Regime Suitability", score: cat1Regime, maxScore: 10, summary: regimeReport.regime },
        { category: "Higher-Timeframe Alignment", score: cat2Htf, maxScore: 15, summary: `${mtfSummary.overallBias} (${mtfSummary.alignmentScore}%)` },
        { category: "Market Structure Quality", score: cat3Structure, maxScore: 15, summary: entryPa.structure },
        { category: "S&R & Liquidity Quality", score: cat4Zone, maxScore: 15, summary: zoneReport.summary },
        { category: "Chart & Candle Patterns", score: cat5Pattern, maxScore: 10, summary: patternReport.summary },
        { category: "Momentum Confirmation", score: cat6Momentum, maxScore: 10, summary: `RSI ${rsi14.toFixed(1)}, MACD ${macdHist.toFixed(4)}` },
        { category: "Volume Confirmation", score: cat7Volume, maxScore: 10, summary: `${volumeRatio.toFixed(2)}x 20-SMA` },
        { category: "Entry Trigger Quality", score: cat8Trigger, maxScore: 15, summary: `${triggerType} (${smartEntryTiming.timingState})` }
    ];

    const rawScore = Math.max(0, Math.min(100, categories.reduce((sum, c) => sum + c.score, 0)));

    const penalties: ScorePenalty[] = [];
    const ext = Math.abs(priceVsEma20Pct);
    if (ext >= 2.2 && ext <= 4.5) {
        penalties.push({ code: "EXT_EMA20", pointsDeducted: 6, reason: `Price extended ${ext.toFixed(2)}% from EMA 20` });
    }
    if (mtfSummary.hasModerateConflict) {
        penalties.push({ code: "MOD_TF_CONFLICT", pointsDeducted: 5, reason: "Intermediate vs setup timeframe structure conflict" });
    }
    if (smartEntryTiming.timingState === SmartEntryTimingState.WAIT_PULLBACK) {
        penalties.push({ code: "WAIT_PULLBACK", pointsDeducted: 6, reason: "Pullback timing advises awaiting cleaner entry" });
    }
    if ((!isShort && (fundingRate ?? 0) >= 0.0005) || (isShort && (fundingRate ?? 0) <= -0.0005)) {
        penalties.push({ code: "CROWDED_FUNDING", pointsDeducted: 5, reason: "Elevated funding rate leaning against crowded side" });
    }
    if (failedBreakout?.latestEvent && failedBreakout.latestEvent.ageBars <= 4 && !patternReport.primaryConfirmedPattern) {
        penalties.push({ code: "RECENT_FAKEOUT", pointsDeducted: 6, reason: "Recent failed breakout whip within 4 bars" });
    }
    if (waveAdj < 0) {
        penalties.push({ code: "ELLIOTT_HEADWIND", pointsDeducted: Math.min(8, Math.abs(waveAdj)), reason: "Opposing Elliott wave context" });
    }
    const hasOpposingConfirmedCandle = patternReport.candlestickPatterns.some(p =>
        p.direction === opposingDir &&
        p.patternState === CandlestickPatternState.CONFIRMED_PATTERN &&
        p.qualityScore >= 70
    );
    if (hasOpposingConfirmedCandle) {
        penalties.push({
            code: "OPPOSING_CANDLE_PATTERN",
            pointsDeducted: 5,
            reason: "Opposing confirmed candlestick pattern against trade direction"
        });
    }

    const totalPenalty = Math.max(0, Math.min(35, penalties.reduce((sum, p) => sum + p.pointsDeducted, 0)));
    const baseFinalScore = Math.max(0, Math.min(100, rawScore - totalPenalty));

    const adaptiveMtfAllows = adaptivePreResult
        ? (adaptivePreResult.mtfAssessment.allowsCandidate && !adaptivePreResult.mtfAssessment.conflictBlocksStrategy)
        : false;
    const adaptiveMtfConflict = adaptivePreResult
        ? adaptivePreResult.mtfAssessment.conflictBlocksStrategy
        : true;

    const isTrendContinuation = selectedAdaptiveStrategy === AdaptiveStrategyType.BULLISH_TREND_FOLLOWING ||
        selectedAdaptiveStrategy === AdaptiveStrategyType.BEARISH_TREND_FOLLOWING;
    const finalScore = (
        adaptivePreResult &&
        !isTrendContinuation &&
        adaptiveMtfAllows &&
        adaptivePreResult.strategyConfirmationBlocks.length === 0 &&
        triggerType !== EntryTriggerType.NONE
    )
        ? Math.max(baseFinalScore, Math.max(0, Math.min(100, adaptivePreResult.weightProfile.normalizedScore - Math.trunc(totalPenalty / 2))))
        : baseFinalScore;

    const lifecycleBlocksContinuation = isTrendContinuation &&
        Boolean(adaptivePreResult?.lifecycleReport.blocksNewContinuation);

    const obstacleReject = obstacleAssessment.decision === ObstacleDecision.REJECT ||
        (!obstacleAssessment.passed && obstacleAssessment.decision !== ObstacleDecision.WAIT);
    const obstacleWait = obstacleAssessment.decision === ObstacleDecision.WAIT;

    const structuralConflictsOnly = confirmationConflicts.filter(
        (c) => !c.startsWith("Multi-Timeframe") && !c.startsWith("Institutional weighted confirmation")
    );
    const weightedThresholdFailed = confirmationConflicts.some(
        (c) => c.startsWith("Institutional weighted confirmation")
    );

    const hardRejections: HardRejectionReason[] = [];
    if (!dataValid) hardRejections.push(HardRejectionReason.DATA_UNAVAILABLE);
    if (adaptiveMtfConflict) hardRejections.push(HardRejectionReason.MAJOR_HTF_CONFLICT);
    if (!regimePermits) hardRejections.push(HardRejectionReason.REGIME_MISMATCH);
    if (isOverextended) hardRejections.push(HardRejectionReason.EXTREME_OVEREXTENSION);
    if (triggerType === EntryTriggerType.NONE) hardRejections.push(HardRejectionReason.NO_CONFIRMED_TRIGGER);
    if (!slValid || !netTradePlan) hardRejections.push(HardRejectionReason.MISSING_INVALIDATION_OR_SL);
    if (!rrPassed) hardRejections.push(HardRejectionReason.POOR_NET_RISK_REWARD);
    if (obstacleReject) hardRejections.push(HardRejectionReason.OPPOSING_OBSTACLE_WALL);
    if (
        reversalInvalidated ||
        waveBlocksSignal ||
        (!isShort && failedBreakout?.hasActiveBullTrap) ||
        (isShort && failedBreakout?.hasActiveBearTrap) ||
        structuralConflictsOnly.length > 0
    ) {
        hardRejections.push(HardRejectionReason.TREND_REVERSAL_INVALIDATION);
    }

    const isInvalidated = hardRejections.includes(HardRejectionReason.TREND_REVERSAL_INVALIDATION) ||
        hardRejections.includes(HardRejectionReason.OPPOSING_OBSTACLE_WALL);

    const isWaitingTrigger = dataValid &&
        adaptiveMtfAllows &&
        !adaptiveMtfConflict &&
        !isInvalidated &&
        (adaptivePreResult?.mtfAssessment.requiresWait === true ||
            obstacleWait ||
            weightedThresholdFailed ||
            lifecycleBlocksContinuation ||
            (adaptivePreResult?.strategyConfirmationBlocks.length ?? 0) > 0 ||
            triggerType === EntryTriggerType.NONE ||
            smartEntryTiming.timingState === SmartEntryTimingState.WAIT_PULLBACK ||
            smartEntryTiming.timingState === SmartEntryTimingState.WAIT_CONFIRMATION ||
            regimeReport.regime === MarketRegime8.VOLATILITY_COMPRESSION);

    const adaptiveStrategyReady = adaptivePreResult
        ? (adaptivePreResult.mtfAssessment.allowsCandidate &&
            !adaptivePreResult.mtfAssessment.conflictBlocksStrategy &&
            !adaptivePreResult.mtfAssessment.requiresWait &&
            adaptivePreResult.strategyConfirmationBlocks.length === 0 &&
            !lifecycleBlocksContinuation &&
            obstacleAssessment.decision === ObstacleDecision.PASS &&
            !weightedThresholdFailed)
        : false;

    const allClear = hardRejections.length === 0 &&
        adaptiveStrategyReady &&
        finalScore >= scoreThreshold &&
        smartEntryTiming.timingState === SmartEntryTimingState.ENTER_NOW;

    let finalOutcome: FinalSignalOutcome;
    if (!dataValid) {
        finalOutcome = FinalSignalOutcome.DATA_UNAVAILABLE;
    } else if (allClear) {
        finalOutcome = !isShort ? FinalSignalOutcome.CONFIRMED_LONG : FinalSignalOutcome.CONFIRMED_SHORT;
    } else if (isInvalidated) {
        finalOutcome = FinalSignalOutcome.INVALID_SETUP;
    } else if (isWaitingTrigger && finalScore >= 55) {
        finalOutcome = FinalSignalOutcome.WAIT;
    } else {
        finalOutcome = FinalSignalOutcome.NO_TRADE;
    }

    const waitMissing = finalOutcome === FinalSignalOutcome.WAIT
        ? (obstacleWait
            ? obstacleAssessment.reason
            : weightedThresholdFailed
            ? confirmationConflicts.find((c) => c.startsWith("Institutional weighted confirmation")) ?? null
            : lifecycleBlocksContinuation
            ? `Trend ${adaptivePreResult?.lifecycleReport.stage ?? "overextended"}: wait for pullback or structural reset before continuation entry.`
            : (adaptivePreResult?.strategyConfirmationBlocks.length ?? 0) > 0
            ? adaptivePreResult!.strategyConfirmationBlocks[0].message
            : adaptivePreResult?.mtfAssessment.requiresWait === true
            ? adaptivePreResult.mtfAssessment.explanation
            : regimeReport.regime === MarketRegime8.VOLATILITY_COMPRESSION
            ? "Wait for closed-candle volatility squeeze breakout with >= 1.25x volume"
            : triggerType === EntryTriggerType.NONE
            ? "Wait for closed-bar breakout, retest hold, sweep reclaim, or S&R rejection candle"
            : smartEntryTiming.confirmationCondition)
        : null;

    return {
        entryTriggerType: triggerType,
        entryTriggerDetail: triggerDetail,
        scoreBreakdown: {
            categories,
            rawScore,
            penalties,
            totalPenalty,
            finalScore,
            hardRejections: Array.from(new Set(hardRejections))
        },
        finalOutcome,
        waitMissingConfirmation: waitMissing
    };
}
