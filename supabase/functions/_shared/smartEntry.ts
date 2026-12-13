import type { Candle } from "./indicators.ts";
import { BreakoutDirection, CandlePatternType, SrReactionType, type PriceActionSetup } from "./priceAction.ts";
import { CandlestickDirection, CandlestickPatternState } from "./patterns.ts";
import type { MarketStructureAnalysis } from "./structure.ts";
import { MarketStructureState, StructureBreakType } from "./structure.ts";
import type { LiquidityAnalysis, SmartMoneyAnalysis } from "./zones.ts";
import type { FibonacciAnalysis } from "./fibonacci.ts";
import type { FailedBreakoutAnalysis } from "./failedBreakout.ts";
import type { VwapAnalysis } from "./vwap.ts";
import type { NetTradePlan } from "./risk.ts";
import { ObstacleCategory, ObstacleDecision, type StructuralObstacleAssessment } from "./obstacles.ts";
import { ModuleDataQuality, ModuleDirection, type OrderFlowAnalysis } from "./orderFlow.ts";
import type { TrendBiasLevel } from "./mtfStructure.ts";
import { AdaptiveStrategyType, TrendLifecycleStage } from "./adaptiveModels.ts";

export const SmartEntryTimingState = {
    ENTER_NOW: "ENTER_NOW",
    WAIT_PULLBACK: "WAIT_PULLBACK",
    WAIT_CONFIRMATION: "WAIT_CONFIRMATION",
    NO_TRADE: "NO_TRADE"
} as const;
export type SmartEntryTimingState = (typeof SmartEntryTimingState)[keyof typeof SmartEntryTimingState];

export interface SmartEntryTimingAnalysis {
    timeframe: string;
    timingState: SmartEntryTimingState;
    entryQualityScore: number;
    effectiveQualityPct: number;
    qualityRatingLabel: string;
    trendScore: number;
    marketStructureScore: number;
    confluenceScore: number;
    riskRewardScore: number;
    suggestedEntryZoneLower: number | null;
    suggestedEntryZoneUpper: number | null;
    confirmationCondition: string;
    invalidationPrice: number | null;
    invalidationReason: string;
    setupExpiryMillis: number | null;
    positiveFactors: string[];
    negativeFactors: string[];
    missingFactors: string[];
    summary: string;
    isOverextended: boolean;
    isBreakoutAtZone: boolean;
    distanceFromEma21Atr: number | null;
    atrPct: number;
    roundTripFrictionPct: number;
    activeTrapWarning: string | null;
}

export interface SmartEntryTimingInput {
    symbol: string;
    timeframe: string;
    candles: Candle[];
    isShort: boolean;
    entryPrice: number;
    atr: number;
    ema9Val: number | null;
    ema21Val: number | null;
    ema50Val: number | null;
    ema200Val: number | null;
    entryTrendBias: TrendBiasLevel;
    entryAdx14: number;
    fibonacci: FibonacciAnalysis | null;
    failedBreakout: FailedBreakoutAnalysis | null;
    marketStructure: MarketStructureAnalysis | null;
    smc: SmartMoneyAnalysis | null;
    vwap: VwapAnalysis | null;
    netTradePlan: NetTradePlan | null;
    volumeRatio: number;
    rsi: number;
    macdHist: number;
    nowMillis: number;
    priceAction: PriceActionSetup | null;
    liquidity: LiquidityAnalysis | null;
    orderFlow?: OrderFlowAnalysis | null;
    obstacleAssessment: StructuralObstacleAssessment | null;
    takerFeeRatePct?: number;
    slippagePct?: number;
    estimatedFundingCostPct?: number;
    highAccuracyGatesPassed: boolean;
    hasMtfConsensus: boolean;
    highAccuracyScorePassed: boolean;
    minEntryQualityScore?: number;
    timeframeDurationMs?: number;
    adaptiveStrategy?: AdaptiveStrategyType | null;
    adaptiveMtfAllows?: boolean;
    lifecycleStage?: TrendLifecycleStage | null;
}

function isTrendBullish(b: TrendBiasLevel): boolean {
    return b === "BULLISH" || b === "STRONG_BULLISH";
}

function isTrendBearish(b: TrendBiasLevel): boolean {
    return b === "BEARISH" || b === "STRONG_BEARISH";
}

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

function computeSuggestedEntryZone(
    isShort: boolean,
    entryPrice: number,
    safeAtr: number,
    gp: FibonacciAnalysis["goldenPocket"],
    ema21: number | null
): [number | null, number | null] {
    if (gp && gp.lowerPrice > 0 && gp.upperPrice >= gp.lowerPrice && gp.distanceAtr <= 2.8) {
        return [gp.lowerPrice, gp.upperPrice];
    }
    const anchor = ema21 !== null && Math.abs(entryPrice - ema21) <= safeAtr * 2.5 ? ema21 : entryPrice;
    const lower = !isShort ? Math.min(anchor, entryPrice) - safeAtr * 0.25 : anchor - safeAtr * 0.15;
    const upper = !isShort ? anchor + safeAtr * 0.15 : Math.max(anchor, entryPrice) + safeAtr * 0.25;
    return [Math.max(entryPrice * 0.1, Math.min(lower, upper)), Math.max(lower, upper)];
}

export function analyzeSmartEntryTiming(input: SmartEntryTimingInput): SmartEntryTimingAnalysis {
    const {
        symbol,
        timeframe,
        candles,
        isShort,
        entryPrice,
        atr,
        ema9Val,
        ema21Val,
        ema50Val,
        ema200Val,
        entryTrendBias,
        entryAdx14,
        fibonacci,
        failedBreakout,
        marketStructure,
        smc,
        vwap,
        netTradePlan,
        volumeRatio,
        rsi,
        macdHist,
        nowMillis,
        priceAction,
        liquidity,
        orderFlow = null,
        obstacleAssessment,
        takerFeeRatePct = 0.05,
        slippagePct = 0.03,
        estimatedFundingCostPct = 0.01,
        highAccuracyGatesPassed,
        hasMtfConsensus,
        highAccuracyScorePassed,
        minEntryQualityScore = 70,
        timeframeDurationMs = 15 * 60 * 1000,
        adaptiveStrategy = null,
        adaptiveMtfAllows = false,
        lifecycleStage = null
    } = input;

    const lastCandle = candles[candles.length - 1];
    if (
        candles.length < 20 ||
        !lastCandle ||
        !Number.isFinite(entryPrice) ||
        entryPrice <= 0 ||
        !Number.isFinite(atr) ||
        atr <= 0
    ) {
        return {
            timeframe,
            timingState: SmartEntryTimingState.NO_TRADE,
            entryQualityScore: 0,
            effectiveQualityPct: 0,
            qualityRatingLabel: "Poor",
            trendScore: 0,
            marketStructureScore: 0,
            confluenceScore: 0,
            riskRewardScore: 0,
            suggestedEntryZoneLower: null,
            suggestedEntryZoneUpper: null,
            confirmationCondition: "Insufficient closed candle history or invalid ATR/price.",
            invalidationPrice: null,
            invalidationReason: "Insufficient history or invalid ATR/price",
            setupExpiryMillis: null,
            positiveFactors: [],
            negativeFactors: ["Insufficient closed candle history"],
            missingFactors: ["All timing indicators"],
            summary: `Smart Entry Timing unavailable for ${symbol} (${timeframe}) due to insufficient market data.`,
            isOverextended: false,
            isBreakoutAtZone: false,
            distanceFromEma21Atr: null,
            atrPct: 0,
            roundTripFrictionPct: 0,
            activeTrapWarning: null
        };
    }

    const cleanSymbol = symbol.trim().toUpperCase() || "SYMBOL";
    const safeAtr = Math.max(atr, entryPrice * 0.0005);
    const atrPct = (safeAtr / entryPrice) * 100.0;

    const isTrendFollowingStrategy =
        adaptiveStrategy === AdaptiveStrategyType.BULLISH_TREND_FOLLOWING ||
        adaptiveStrategy === AdaptiveStrategyType.BEARISH_TREND_FOLLOWING;
    const isEarlyLifecycle =
        lifecycleStage === TrendLifecycleStage.EARLY_FORMATION ||
        lifecycleStage === TrendLifecycleStage.EARLY_EXPANSION ||
        lifecycleStage === TrendLifecycleStage.EARLY_TREND;
    const isMatureLifecycle = lifecycleStage === TrendLifecycleStage.MATURE_TREND;
    const isExhaustedLifecycle =
        lifecycleStage === TrendLifecycleStage.TREND_EXHAUSTION ||
        lifecycleStage === TrendLifecycleStage.EXHAUSTED_TREND;

    // 1A: EMA Ribbon (0..13)
    const emaPos: string[] = [];
    const emaNeg: string[] = [];
    const emaMissing: string[] = [];
    let emaScore = 0;
    if (ema9Val !== null && ema21Val !== null && ema50Val !== null) {
        const fastStack = !isShort
            ? entryPrice > ema21Val && ema9Val > ema21Val && ema21Val > ema50Val
            : entryPrice < ema21Val && ema9Val < ema21Val && ema21Val < ema50Val;
        const partialStack = !isShort
            ? entryPrice > ema21Val && ema9Val > ema21Val
            : entryPrice < ema21Val && ema9Val < ema21Val;
        let ema200Aligned: boolean | null = null;
        if (ema200Val !== null) {
            ema200Aligned = !isShort ? entryPrice > ema200Val : entryPrice < ema200Val;
        } else {
            emaMissing.push("EMA 200 (<200 bars)");
        }
        const isAdaptiveCountertrendEma = adaptiveStrategy === AdaptiveStrategyType.BULLISH_REVERSAL ||
            adaptiveStrategy === AdaptiveStrategyType.BEARISH_REVERSAL ||
            adaptiveStrategy === AdaptiveStrategyType.RANGE_MARKET;
        const reclaimedFastEma = (!isShort && entryPrice > ema21Val) || (isShort && entryPrice < ema21Val);
        let baseEmaPts = 0;
        if (fastStack) {
            emaPos.push(`EMA 9/21/50 ribbon aligned ${isShort ? "bearish" : "bullish"}`);
            baseEmaPts = 10;
        } else if (partialStack) {
            emaPos.push(`Price & EMA 9/21 aligned ${isShort ? "below" : "above"} EMA 21`);
            baseEmaPts = 7;
        } else if (isAdaptiveCountertrendEma && reclaimedFastEma) {
            emaPos.push("Reversal price reclaimed EMA21 prior to ribbon cross");
            baseEmaPts = 7;
        } else if ((!isShort && entryPrice >= ema50Val) || (isShort && entryPrice <= ema50Val)) {
            emaNeg.push("EMA 9/21 ribbon not cleanly stacked");
            baseEmaPts = 3;
        } else if (isAdaptiveCountertrendEma) {
            emaNeg.push("Early reversal approaching EMA21/50 transition zone");
            baseEmaPts = 3;
        } else {
            emaNeg.push("Price trading against EMA 9/21/50 trend stack");
            baseEmaPts = 0;
        }
        let macroBonus = 0;
        if (ema200Aligned === true) {
            emaPos.push(`Price holds ${isShort ? "below" : "above"} EMA 200 macro baseline`);
            macroBonus = 3;
        } else if (ema200Aligned === false) {
            if (isAdaptiveCountertrendEma) {
                emaNeg.push("Countertrend vs EMA200 baseline (expected for early reversal)");
                macroBonus = 0;
            } else if (
                (lifecycleStage === TrendLifecycleStage.EARLY_FORMATION ||
                    lifecycleStage === TrendLifecycleStage.EARLY_EXPANSION) &&
                (partialStack || reclaimedFastEma)
            ) {
                emaPos.push("Early trend formation reclaiming EMA21 ahead of EMA 200 baseline");
                macroBonus = 0;
            } else {
                emaNeg.push("Price counter to EMA 200 macro baseline");
                macroBonus = -2;
            }
        }
        emaScore = clamp(baseEmaPts + macroBonus, 0, 13);
    } else {
        emaMissing.push("EMA 9/21/50/200 series");
    }

    // 1B: Market Structure & BOS/CHoCH (0..12)
    const msPos: string[] = [];
    const msNeg: string[] = [];
    const msMissing: string[] = [];
    const strongEntryTrendAligned =
        (!isShort && isTrendBullish(entryTrendBias) && entryAdx14 >= 18.0) ||
        (isShort && isTrendBearish(entryTrendBias) && entryAdx14 >= 18.0);
    let msScore = 0;
    if (!marketStructure && !priceAction) {
        msMissing.push("Market Structure & BOS/CHoCH");
    } else {
        const evt = marketStructure?.lastEvent ?? null;
        const isEvtBull = evt?.type === StructureBreakType.BOS_BULLISH || evt?.type === StructureBreakType.CHOCH_BULLISH;
        const isEvtBear = evt?.type === StructureBreakType.BOS_BEARISH || evt?.type === StructureBreakType.CHOCH_BEARISH;
        const recentAlignedEvent = evt !== null && evt.ageBars <= 8 && ((!isShort && isEvtBull) || (isShort && isEvtBear));
        const recentOpposingEvent = evt !== null && evt.ageBars <= 4 && ((!isShort && isEvtBear) || (isShort && isEvtBull));

        const extAligned = marketStructure
            ? ((!isShort && marketStructure.externalState === MarketStructureState.UPTREND_HH_HL) ||
                (isShort && marketStructure.externalState === MarketStructureState.DOWNTREND_LH_LL))
            : priceAction
            ? ((!isShort && priceAction.structure === MarketStructureState.UPTREND_HH_HL) ||
                (isShort && priceAction.structure === MarketStructureState.DOWNTREND_LH_LL))
            : false;

        const intAligned = marketStructure
            ? ((!isShort && marketStructure.internalState === MarketStructureState.UPTREND_HH_HL) ||
                (isShort && marketStructure.internalState === MarketStructureState.DOWNTREND_LH_LL))
            : false;

        const opposingExt = marketStructure
            ? ((!isShort && marketStructure.externalState === MarketStructureState.DOWNTREND_LH_LL) ||
                (isShort && marketStructure.externalState === MarketStructureState.UPTREND_HH_HL))
            : priceAction
            ? ((!isShort && priceAction.structure === MarketStructureState.DOWNTREND_LH_LL) ||
                (isShort && priceAction.structure === MarketStructureState.UPTREND_HH_HL))
            : false;

        const isAdaptiveCountertrendMs = adaptiveStrategy === AdaptiveStrategyType.BULLISH_REVERSAL ||
            adaptiveStrategy === AdaptiveStrategyType.BEARISH_REVERSAL;
        let pts = 4;
        if (extAligned) {
            pts += 4;
            msPos.push(`External market structure ${isShort ? "LH/LL" : "HH/HL"} aligned`);
        } else if (opposingExt) {
            if (isAdaptiveCountertrendMs && recentAlignedEvent && evt) {
                pts += 2;
                msPos.push(`Reversal ${evt.type} shifting against legacy external structure`);
            } else {
                pts -= 3;
                msNeg.push("External market structure opposes setup direction");
            }
        } else if (strongEntryTrendAligned) {
            pts += 3;
            msPos.push(`${entryTrendBias} expansion from consolidating base`);
        } else {
            msNeg.push("Structure in transition/range");
        }
        if (recentAlignedEvent && evt) {
            pts += isAdaptiveCountertrendMs ? 6 : 4;
            msPos.push(`Recent ${evt.type} (${evt.ageBars}b ago)`);
        } else if (intAligned) {
            pts += 2;
            msPos.push("Internal swing structure aligned");
        }
        if (recentOpposingEvent && evt) {
            pts -= 4;
            msNeg.push(`Recent opposing ${evt.type} (${evt.ageBars}b ago)`);
        }
        msScore = clamp(pts, 0, 12);
    }
    const trendScore = clamp(emaScore + msScore, 0, 25);

    // 2A: Fibonacci & Golden Pocket (0..10)
    const fibPos: string[] = [];
    const fibNeg: string[] = [];
    const fibMissing: string[] = [];
    const gp = fibonacci?.goldenPocket ?? null;
    const swingHighAnchor = fibonacci?.swingHighPrice ?? null;
    const swingLowAnchor = fibonacci?.swingLowPrice ?? null;
    const fibValid = fibonacci !== null && fibonacci.valid && swingHighAnchor !== null && swingLowAnchor !== null;

    const hasPaBreakoutOrRetest = priceAction !== null && (
        (!isShort && (priceAction.confirmedBreakout === BreakoutDirection.BULLISH || priceAction.breakoutRetest === BreakoutDirection.BULLISH)) ||
        (isShort && (priceAction.confirmedBreakout === BreakoutDirection.BEARISH || priceAction.breakoutRetest === BreakoutDirection.BEARISH))
    );
    const latestSweep = liquidity?.latestSweep ?? null;
    const hasAlignedSweep = latestSweep !== null &&
        latestSweep.confirmedByClose &&
        latestSweep.sweepBarAge <= 3 &&
        ((!isShort && latestSweep.isBullishReclaim) || (isShort && !latestSweep.isBullishReclaim));

    let fibOverextended = false;
    let breakoutAtZone = false;
    let fibScore = 0;

    if (!fibValid || !gp || !fibonacci) {
        fibMissing.push("Fibonacci Golden Pocket");
    } else {
        const fibDirectionAligned = (!isShort && fibonacci.direction === "BULLISH") || (isShort && fibonacci.direction === "BEARISH");
        const isAtExtensionExhaustion = fibonacci.extensionLevels.some(
            (ext) => ext.distanceAtr <= 0.45 && ext.rejecting
        );
        const nearRetracement = fibonacci.retracementLevels.length > 0
            ? fibonacci.retracementLevels.reduce((min, r) => (r.distanceAtr < min.distanceAtr ? r : min), fibonacci.retracementLevels[0])
            : null;
        const distPastSwingAtr = !isShort
            ? Math.max(0, (entryPrice - swingHighAnchor!) / safeAtr)
            : Math.max(0, (swingLowAnchor! - entryPrice) / safeAtr);
        const atFreshBreakout = (hasPaBreakoutOrRetest || hasAlignedSweep) && distPastSwingAtr >= 0 && distPastSwingAtr <= 1.65;

        if (isAtExtensionExhaustion) {
            fibNeg.push("Price rejecting Fib extension");
            fibOverextended = true;
            fibScore = 0;
        } else if (gp.isPriceInside || gp.distanceAtr <= 0.65) {
            const dirNote = fibDirectionAligned ? "aligned " : "";
            fibPos.push(`Price in/near ${dirNote}Golden Pocket (${gp.lowerPrice.toFixed(4)}–${gp.upperPrice.toFixed(4)})`);
            fibScore = fibDirectionAligned ? 10 : 8;
        } else if (atFreshBreakout) {
            breakoutAtZone = true;
            fibPos.push(`Fresh breakout/sweep zone confirmation (${distPastSwingAtr.toFixed(2)}x ATR beyond swing)`);
            fibScore = 8;
        } else if (nearRetracement && nearRetracement.distanceAtr <= 0.65) {
            fibPos.push(`Price reacting near ${nearRetracement.label} Fib (${nearRetracement.distanceAtr.toFixed(2)}x ATR)`);
            fibScore = 8;
        } else if (distPastSwingAtr > 1.75 || (distPastSwingAtr > 1.15 && gp.distanceAtr > 2.4 && !hasPaBreakoutOrRetest && !hasAlignedSweep)) {
            fibOverextended = true;
            fibNeg.push(`Price overextended ${gp.distanceAtr.toFixed(2)}x ATR beyond Fibonacci Golden Pocket`);
            fibScore = 1;
        } else if (
            (isMatureLifecycle || isExhaustedLifecycle) &&
            isTrendFollowingStrategy &&
            distPastSwingAtr > 1.35 &&
            !gp.isPriceInside &&
            gp.distanceAtr > 1.8
        ) {
            fibOverextended = true;
            fibNeg.push(`Late-trend Fib extension chase (${gp.distanceAtr.toFixed(2)}x ATR from GP)`);
            fibScore = 1;
        } else {
            fibPos.push(`Price within controlled Fib trend corridor (${gp.distanceAtr.toFixed(2)}x ATR from GP)`);
            fibScore = 6;
        }
    }

    // 2B: S&R Trigger & SMC Location (0..9)
    const locPos: string[] = [];
    const locNeg: string[] = [];
    const locMissing: string[] = [];
    let locScore = 0;
    if (!priceAction && !smc) {
        locMissing.push("Price Action S&R & SMC Zones");
    } else {
        const hasRetest = priceAction !== null && (
            (!isShort && priceAction.breakoutRetest === BreakoutDirection.BULLISH) ||
            (isShort && priceAction.breakoutRetest === BreakoutDirection.BEARISH)
        );
        const hasBreakout = priceAction !== null && (
            (!isShort && priceAction.confirmedBreakout === BreakoutDirection.BULLISH) ||
            (isShort && priceAction.confirmedBreakout === BreakoutDirection.BEARISH)
        );
        const hasSrBounce = priceAction !== null && (
            (!isShort && priceAction.srReaction === SrReactionType.SUPPORT_BOUNCE) ||
            (isShort && priceAction.srReaction === SrReactionType.RESISTANCE_REJECTION)
        );
        const wantCandleDir = !isShort ? CandlestickDirection.BULLISH : CandlestickDirection.BEARISH;
        const hasCandlePattern = priceAction !== null &&
            priceAction.candlePatternDirection === wantCandleDir &&
            priceAction.candlePatternState === CandlestickPatternState.CONFIRMED_PATTERN &&
            (!isShort
                ? (priceAction.candlePattern === CandlePatternType.BULLISH_ENGULFING ||
                    priceAction.candlePattern === CandlePatternType.BULLISH_PIN_BAR ||
                    priceAction.candlePattern === CandlePatternType.STRONG_BULL_MARUBOZU)
                : (priceAction.candlePattern === CandlePatternType.BEARISH_ENGULFING ||
                    priceAction.candlePattern === CandlePatternType.BEARISH_PIN_BAR ||
                    priceAction.candlePattern === CandlePatternType.STRONG_BEAR_MARUBOZU));

        const pd = smc?.premiumDiscount ?? null;
        const pdFavorable = pd !== null && ((!isShort && pd.zone === "DISCOUNT") || (isShort && pd.zone === "PREMIUM"));
        const pdUnfavorable = pd !== null && ((!isShort && pd.zone === "PREMIUM") || (isShort && pd.zone === "DISCOUNT"));
        const smcAligned = smc !== null && ((!isShort && smc.alignedBullishConfluence) || (isShort && smc.alignedBearishConfluence));
        const msTrendAligned = marketStructure !== null && (
            (!isShort && marketStructure.externalState === MarketStructureState.UPTREND_HH_HL) ||
            (isShort && marketStructure.externalState === MarketStructureState.DOWNTREND_LH_LL)
        );

        let pts = 3;
        if (hasRetest) {
            pts += 4;
            locPos.push("Confirmed breakout retest trigger");
        } else if (hasAlignedSweep && latestSweep) {
            pts += 4;
            breakoutAtZone = true;
            locPos.push(`Confirmed institutional liquidity sweep reclaim (${latestSweep.poolType})`);
        } else if (hasSrBounce && priceAction) {
            pts += 3;
            locPos.push(`${priceAction.srReaction} at structural zone`);
        } else if (hasBreakout) {
            pts += 3;
            locPos.push("Confirmed directional breakout close");
        } else if (hasCandlePattern && priceAction) {
            pts += 2;
            locPos.push(`${priceAction.candlePattern} candle confirmation`);
        }

        if (smcAligned || pdFavorable) {
            pts += 2;
            locPos.push(pdFavorable && pd ? `Favorable institutional ${pd.zone} zone` : "Aligned SMC Order Block / FVG confluence");
        } else if (pdUnfavorable && pd && !hasBreakout && !hasRetest && !hasAlignedSweep && !msTrendAligned && !strongEntryTrendAligned) {
            pts -= 2;
            locNeg.push(`Unfavorable ${pd.zone} range position for immediate ${isShort ? "short" : "long"}`);
        }

        if (!priceAction) locMissing.push("Price Action S&R setup");
        if (!smc) locMissing.push("SMC Order Blocks / FVG");
        locScore = clamp(pts, 0, 9);
    }

    // 2C: VWAP Alignment (0..6)
    const vwapPos: string[] = [];
    const vwapNeg: string[] = [];
    const vwapMissing: string[] = [];
    let vwapOverextended = false;
    const vwapValid = vwap !== null && vwap.valid;
    const distFromEma21Atr = ema21Val !== null
        ? (!isShort ? (entryPrice - ema21Val) / safeAtr : (ema21Val - entryPrice) / safeAtr)
        : null;
    let vwapScore = 0;

    if (!vwapValid || !vwap) {
        vwapMissing.push("Session/Anchored VWAP (Unavailable)");
    } else {
        const sideOk = (!isShort && entryPrice >= vwap.sessionVwap) || (isShort && entryPrice <= vwap.sessionVwap);
        const vwapSigmaSecondary = (isMatureLifecycle || isExhaustedLifecycle) && isTrendFollowingStrategy ? 1.95 : 2.2;
        const vwapEmaSecondary = (isMatureLifecycle || isExhaustedLifecycle) && isTrendFollowingStrategy ? 1.55 : 1.85;
        const extAgainstTrend = (!isShort && vwap.sigmaDeviation > 2.60) ||
            (isShort && vwap.sigmaDeviation < -2.60) ||
            (((!isShort && vwap.sigmaDeviation > vwapSigmaSecondary) || (isShort && vwap.sigmaDeviation < -vwapSigmaSecondary)) &&
                !breakoutAtZone && (distFromEma21Atr ?? 0.0) > vwapEmaSecondary);
        const idealZone = (!isShort && vwap.sigmaDeviation >= -0.6 && vwap.sigmaDeviation <= 1.7) ||
            (isShort && vwap.sigmaDeviation >= -1.7 && vwap.sigmaDeviation <= 0.6);

        if (extAgainstTrend) {
            vwapOverextended = true;
            vwapNeg.push(`Price stretched ${vwap.sigmaDeviation.toFixed(2)}σ from Session VWAP`);
            vwapScore = 1;
        } else if (sideOk && idealZone) {
            vwapPos.push(`Price aligned near Session VWAP (${vwap.sigmaDeviation.toFixed(2)}σ)`);
            vwapScore = 6;
        } else if (sideOk) {
            vwapPos.push(`Price holds ${isShort ? "below" : "above"} Session VWAP`);
            vwapScore = 4;
        } else if (Math.abs(vwap.sigmaDeviation) <= 0.75) {
            vwapNeg.push("Price testing Session VWAP equilibrium");
            vwapScore = 3;
        } else {
            vwapNeg.push(`Price trading on opposing side of Session VWAP (${vwap.sigmaDeviation.toFixed(2)}σ)`);
            vwapScore = 1;
        }
    }
    const locationScore = clamp(fibScore + locScore + vwapScore, 0, 25);

    // 3A: RSI & MACD Momentum (0..10)
    const momPos: string[] = [];
    const momNeg: string[] = [];
    const rsiExhausted = !isShort ? rsi >= 72.0 : rsi <= 28.0;
    const isReversalOrRange = adaptiveStrategy === AdaptiveStrategyType.BULLISH_REVERSAL ||
        adaptiveStrategy === AdaptiveStrategyType.BEARISH_REVERSAL ||
        adaptiveStrategy === AdaptiveStrategyType.RANGE_MARKET;
    const momentumAligned = !isShort
        ? (isReversalOrRange ? (macdHist > 0.0 && rsi >= 26.0 && rsi <= 68.0) : (macdHist > 0.0 && rsi >= 42.0 && rsi <= 70.0))
        : (isReversalOrRange ? (macdHist < 0.0 && rsi >= 32.0 && rsi <= 74.0) : (macdHist < 0.0 && rsi >= 30.0 && rsi <= 58.0));
    const momIdeal = !isShort
        ? macdHist > 0.0 && rsi >= 46.0 && rsi <= 66.0
        : macdHist < 0.0 && rsi >= 34.0 && rsi <= 54.0;
    let momScore = 1;
    if (rsiExhausted) {
        momNeg.push(`RSI exhausted (${rsi.toFixed(1)}) — chase risk elevated`);
        momScore = 1;
    } else if (momIdeal) {
        momPos.push(`MACD hist aligned & RSI healthy (${rsi.toFixed(1)})`);
        momScore = 10;
    } else if (momentumAligned) {
        momPos.push(`MACD & RSI directionally aligned (${rsi.toFixed(1)})`);
        momScore = 8;
    } else if ((!isShort && macdHist > 0.0) || (isShort && macdHist < 0.0)) {
        momNeg.push(`MACD aligned but RSI outside ideal zone (${rsi.toFixed(1)})`);
        momScore = 4;
    } else {
        momNeg.push("MACD momentum opposes setup or lacks follow-through");
        momScore = 1;
    }

    // 3B: ATR Volatility & Extension / Anti-Chase (0..7)
    const volAtrPos: string[] = [];
    const volAtrNeg: string[] = [];
    const volAtrMissing: string[] = [];
    const atrHealthy = atrPct >= 0.10 && atrPct <= 5.0;
    const hasStructuralBreakTrigger = breakoutAtZone || hasPaBreakoutOrRetest || hasAlignedSweep;
    const emaChaseLimit =
        isExhaustedLifecycle && isTrendFollowingStrategy
            ? 1.35
            : isMatureLifecycle && isTrendFollowingStrategy
            ? hasStructuralBreakTrigger && !rsiExhausted && !fibOverextended && !vwapOverextended
                ? 2.75
                : 1.85
            : hasStructuralBreakTrigger && !rsiExhausted && !fibOverextended && !vwapOverextended
            ? 3.40
            : 2.15;
    const emaOverextended = distFromEma21Atr !== null && distFromEma21Atr > emaChaseLimit;
    let atrExtPts = 0;
    if (atrHealthy) {
        atrExtPts += 3;
        volAtrPos.push(`ATR volatility healthy (${atrPct.toFixed(2)}%)`);
    } else {
        volAtrNeg.push(`Abnormal ATR volatility (${atrPct.toFixed(2)}%)`);
    }
    if (distFromEma21Atr !== null) {
        if (distFromEma21Atr >= -0.5 && distFromEma21Atr <= 1.65) {
            atrExtPts += 4;
            volAtrPos.push(`Price near dynamic EMA21 entry (${distFromEma21Atr.toFixed(2)}x ATR)`);
        } else if (distFromEma21Atr <= emaChaseLimit) {
            atrExtPts += 3;
            volAtrPos.push(`Breakout distance controlled (${distFromEma21Atr.toFixed(2)}x ATR from EMA21)`);
        } else {
            volAtrNeg.push(`Chasing price ${distFromEma21Atr.toFixed(2)}x ATR from EMA21`);
        }
    } else {
        volAtrMissing.push("EMA 21 extension check");
    }
    if (
        isEarlyLifecycle &&
        distFromEma21Atr !== null &&
        distFromEma21Atr >= -0.5 &&
        distFromEma21Atr <= 1.35 &&
        !emaOverextended &&
        !rsiExhausted
    ) {
        volAtrPos.push(`Early trend stage (${lifecycleStage}) offers favorable entry asymmetry`);
    }
    if (isExhaustedLifecycle && isTrendFollowingStrategy) {
        volAtrNeg.push(`Late ${lifecycleStage} trend exhaustion — chasing continuation prohibited`);
    }
    const atrExtScore = clamp(atrExtPts, 0, 7);
    const isChasingPrice = fibOverextended || vwapOverextended || emaOverextended || rsiExhausted;

    // 3C: Volume & Trap Filter (0..7)
    const volTrapPos: string[] = [];
    const volTrapNeg: string[] = [];
    const volTrapMissing: string[] = [];
    const recentTrap = failedBreakout?.latestEvent && failedBreakout.latestEvent.ageBars <= 4
        ? failedBreakout.latestEvent
        : null;
    const opposingTrap = failedBreakout === null
        ? false
        : !isShort
        ? failedBreakout.hasActiveBullTrap || (recentTrap !== null && recentTrap.direction === "BEARISH_FAILURE")
        : failedBreakout.hasActiveBearTrap || (recentTrap !== null && recentTrap.direction === "BULLISH_FAILURE");
    const confirmedOpposingTrap = opposingTrap && (recentTrap?.confirmed === true || recentTrap?.ageBars === 0);
    const alignedTrap = recentTrap !== null && (
        (!isShort && recentTrap.direction === "BULLISH_FAILURE") ||
        (isShort && recentTrap.direction === "BEARISH_FAILURE")
    ) && recentTrap.confirmed;

    let activeTrapWarning: string | null = null;
    let volTrapPts = 0;
    if (volumeRatio >= 1.50) {
        volTrapPos.push(`Strong volume surge (${volumeRatio.toFixed(2)}x 20-SMA)`);
        volTrapPts = 5;
    } else if (volumeRatio >= 1.15) {
        volTrapPos.push(`Above-average volume (${volumeRatio.toFixed(2)}x)`);
        volTrapPts = 4;
    } else if (volumeRatio >= 0.85) {
        volTrapPts = 2;
    } else {
        volTrapNeg.push(`Subdued relative volume (${volumeRatio.toFixed(2)}x)`);
        volTrapPts = 0;
    }

    if (!failedBreakout || !failedBreakout.valid) {
        volTrapMissing.push("Failed Breakout / Trap detector");
    } else if (opposingTrap) {
        const trapLabel = recentTrap?.type ?? (!isShort ? "Bull Trap" : "Bear Trap");
        const warning = `${trapLabel} active against ${isShort ? "SHORT" : "LONG"} setup`;
        activeTrapWarning = warning;
        volTrapNeg.push(warning);
        volTrapPts = 0;
    } else if (alignedTrap && recentTrap) {
        volTrapPts = Math.min(7, volTrapPts + 2);
        volTrapPos.push(`Aligned ${recentTrap.type} trap reclaim supports entry`);
    } else {
        volTrapPts = Math.min(7, volTrapPts + 1);
    }
    const volTrapScore = clamp(volTrapPts, 0, 7);

    // 3D: Order Flow, Spread & Slippage Friction (0..6)
    const ofPos: string[] = [];
    const ofNeg: string[] = [];
    const ofMissing: string[] = [];
    const frictionPct = netTradePlan
        ? (netTradePlan.roundTripFeeAndSlippagePct + netTradePlan.estimatedFundingCostPct)
        : (2.0 * takerFeeRatePct + 2.0 * slippagePct + estimatedFundingCostPct);
    let frictionPts = 0;
    if (frictionPct <= 0.25) {
        ofPos.push(`Low round-trip cost friction (${frictionPct.toFixed(2)}%)`);
        frictionPts = 2;
    } else if (frictionPct <= 0.45) {
        frictionPts = 1;
    } else {
        ofNeg.push(`Elevated fee/slippage friction (${frictionPct.toFixed(2)}%)`);
    }

    const ofValid = orderFlow !== null &&
        (orderFlow.dataQuality === ModuleDataQuality.VALID || orderFlow.dataQuality === ModuleDataQuality.PARTIAL);
    const spreadPct = ofValid ? orderFlow!.spreadPct : null;
    let wideSpreadBlocked = false;
    let orderFlowOpposes = false;
    let ofPts = 0;
    if (!ofValid || !orderFlow) {
        ofMissing.push(`Live Order Flow & Bid/Ask Spread (${orderFlow?.dataQuality ?? "Unavailable"})`);
        ofPts = 0;
    } else {
        const spreadOk = spreadPct === null || spreadPct <= 0.10;
        if (spreadPct !== null && spreadPct > 0.18) {
            wideSpreadBlocked = true;
            ofNeg.push(`Wide bid/ask spread (${spreadPct.toFixed(3)}%)`);
        } else if (spreadPct !== null) {
            ofPos.push(`Tight spread (${spreadPct.toFixed(3)}%)`);
        }
        const dirAligned = (!isShort && orderFlow.direction === ModuleDirection.BULLISH) ||
            (isShort && orderFlow.direction === ModuleDirection.BEARISH);
        const dirOpposes = (!isShort && orderFlow.direction === ModuleDirection.BEARISH) ||
            (isShort && orderFlow.direction === ModuleDirection.BULLISH);
        if (wideSpreadBlocked) {
            ofPts = 0;
        } else if (dirOpposes) {
            orderFlowOpposes = true;
            ofNeg.push("Live order flow opposes entry direction");
            ofPts = 0;
        } else if (dirAligned && spreadOk) {
            ofPos.push("Live Futures order flow & tape aligned");
            ofPts = 4;
        } else if (spreadOk) {
            ofPts = 2;
        } else {
            ofPts = 1;
        }
    }
    const ofFrictionScore = clamp(frictionPts + ofPts, 0, 6);
    const confluenceScore = clamp(momScore + atrExtScore + volTrapScore + ofFrictionScore, 0, 30);

    // 4: Net R:R & Structural Obstacles (0..20)
    const rrPos: string[] = [];
    const rrNeg: string[] = [];
    const rrMissing: string[] = [];
    let rrPts = 0;
    if (!netTradePlan) {
        rrMissing.push("Net Risk-to-Reward Plan");
    } else {
        const netRrTp2 = netTradePlan.netRiskRewardTp2;
        if (netRrTp2 >= 2.2 && netTradePlan.netRiskRewardTp1 >= 1.15) {
            rrPos.push(`Strong net R:R (TP1 ${netTradePlan.netRiskRewardTp1.toFixed(2)}R, TP2 ${netRrTp2.toFixed(2)}R)`);
            rrPts = 12;
        } else if (netRrTp2 >= 1.8) {
            rrPos.push(`Favorable net R:R (TP2 ${netRrTp2.toFixed(2)}R)`);
            rrPts = 10;
        } else if (netRrTp2 >= 1.45) {
            rrPos.push(`Acceptable net R:R (TP2 ${netRrTp2.toFixed(2)}R)`);
            rrPts = 8;
        } else if (netRrTp2 >= 1.1) {
            rrNeg.push(`Tight net R:R (${netRrTp2.toFixed(2)}R)`);
            rrPts = 4;
        } else {
            rrNeg.push(`Poor net R:R after costs (${netRrTp2.toFixed(2)}R)`);
            rrPts = 0;
        }
    }

    const obsPos: string[] = [];
    const obsNeg: string[] = [];
    const obsMissing: string[] = [];
    let obsPts = 0;
    if (!obstacleAssessment) {
        obsMissing.push("Structural Obstacle Assessment");
    } else if (!obstacleAssessment.passed) {
        obsNeg.push(`Blocking ${obstacleAssessment.category}: ${obstacleAssessment.reason}`);
        obsPts = 0;
    } else if (obstacleAssessment.category === ObstacleCategory.NO_SIGNIFICANT_OBSTACLE) {
        obsPos.push("Clear structural runway before TP1/TP2");
        obsPts = 8;
    } else if (obstacleAssessment.category === ObstacleCategory.WEAK_OBSTACLE) {
        obsPos.push("Minor structural obstacle cleared");
        obsPts = 6;
    } else if (obstacleAssessment.category === ObstacleCategory.MODERATE_OBSTACLE) {
        obsPos.push("Moderate obstacle has adequate R:R runway");
        obsPts = 4;
    } else {
        obsNeg.push("Distant strong S&R overhead");
        obsPts = 2;
    }
    const riskRewardScore = clamp(rrPts + obsPts, 0, 20);
    const totalScore = clamp(trendScore + locationScore + confluenceScore + riskRewardScore, 0, 100);

    let unavailableMaxPoints = 0;
    if (ema9Val === null || ema21Val === null || ema50Val === null) unavailableMaxPoints += 13;
    else if (ema200Val === null) unavailableMaxPoints += 3;
    if (msMissing.length > 0) unavailableMaxPoints += 12;
    if (fibMissing.length > 0) unavailableMaxPoints += 10;
    if (!priceAction && !smc) unavailableMaxPoints += 9;
    else {
        if (!smc) unavailableMaxPoints += 2;
        if (!priceAction) unavailableMaxPoints += 4;
    }
    if (vwapMissing.length > 0) unavailableMaxPoints += 6;
    if (volTrapMissing.length > 0) unavailableMaxPoints += 1;
    if (ofMissing.length > 0) unavailableMaxPoints += 4;
    if (rrMissing.length > 0) unavailableMaxPoints += 12;
    if (obsMissing.length > 0) unavailableMaxPoints += 8;

    const availableMaxPoints = Math.max(1, 100 - unavailableMaxPoints);
    const coreInputsPresent = netTradePlan !== null &&
        (marketStructure !== null || priceAction !== null) &&
        ema21Val !== null &&
        availableMaxPoints >= 65;
    const effectiveQualityPct = coreInputsPresent && availableMaxPoints < 100
        ? clamp(Math.floor((totalScore * 100.0) / availableMaxPoints), 0, 100)
        : totalScore;

    const qualityRatingLabel =
        effectiveQualityPct >= 90 ? "Excellent"
        : effectiveQualityPct >= 80 ? "Strong"
        : effectiveQualityPct >= 70 ? "Moderate"
        : effectiveQualityPct >= 50 ? "Weak"
        : "Poor";

    const allPositive = [...emaPos, ...msPos, ...fibPos, ...locPos, ...vwapPos, ...momPos, ...volAtrPos, ...volTrapPos, ...ofPos, ...rrPos, ...obsPos];
    const allNegative = [...emaNeg, ...msNeg, ...fibNeg, ...locNeg, ...vwapNeg, ...momNeg, ...volAtrNeg, ...volTrapNeg, ...ofNeg, ...rrNeg, ...obsNeg];
    const allMissing = Array.from(new Set([...emaMissing, ...msMissing, ...fibMissing, ...locMissing, ...vwapMissing, ...volAtrMissing, ...volTrapMissing, ...ofMissing, ...rrMissing, ...obsMissing]));

    const [zoneLower, zoneUpper] = computeSuggestedEntryZone(isShort, entryPrice, safeAtr, gp, ema21Val);

    const obstacleReject = obstacleAssessment !== null &&
        (obstacleAssessment.decision === ObstacleDecision.REJECT ||
            (!obstacleAssessment.passed && obstacleAssessment.decision !== ObstacleDecision.WAIT));
    const obstacleWait = obstacleAssessment?.decision === ObstacleDecision.WAIT;
    const poorRr = netTradePlan !== null && netTradePlan.netRiskRewardTp2 < 1.15;
    const volumeTooWeak = volumeRatio < 0.75;

    const effectiveMtfOk = adaptiveStrategy !== null ? adaptiveMtfAllows : hasMtfConsensus;
    const hardSafetyBlocked = adaptiveStrategy === null && !highAccuracyGatesPassed;

    const exhaustedContinuationBlock = isTrendFollowingStrategy && isExhaustedLifecycle;
    let timingState: SmartEntryTimingState;
    if (!effectiveMtfOk || !coreInputsPresent || obstacleReject || wideSpreadBlocked || poorRr || confirmedOpposingTrap || hardSafetyBlocked) {
        timingState = SmartEntryTimingState.NO_TRADE;
    } else if (!highAccuracyScorePassed && !obstacleWait) {
        timingState = SmartEntryTimingState.NO_TRADE;
    } else if (totalScore < 50) {
        timingState = SmartEntryTimingState.NO_TRADE;
    } else if (exhaustedContinuationBlock) {
        timingState = isChasingPrice ? SmartEntryTimingState.WAIT_PULLBACK : SmartEntryTimingState.NO_TRADE;
    } else if (obstacleWait) {
        timingState = SmartEntryTimingState.WAIT_CONFIRMATION;
    } else if (isChasingPrice) {
        timingState = SmartEntryTimingState.WAIT_PULLBACK;
    } else if (opposingTrap || !momentumAligned || volumeTooWeak || orderFlowOpposes || effectiveQualityPct < minEntryQualityScore) {
        timingState = SmartEntryTimingState.WAIT_CONFIRMATION;
    } else {
        timingState = SmartEntryTimingState.ENTER_NOW;
    }

    let confirmationCondition: string;
    if (timingState === SmartEntryTimingState.ENTER_NOW) {
        confirmationCondition = "All entry gates, structure, momentum, and location checks aligned for immediate execution.";
    } else if (timingState === SmartEntryTimingState.WAIT_PULLBACK) {
        const zoneText = zoneLower !== null && zoneUpper !== null
            ? `${zoneLower.toFixed(4)} – ${zoneUpper.toFixed(4)}`
            : "dynamic EMA21/S&R support";
        confirmationCondition = !isShort
            ? `Price is overextended (${allNegative[0] ?? "stretched"}). Wait for pullback into ${zoneText}.`
            : `Price is overextended lower. Wait for bounce into supply/retracement zone ${zoneText}.`;
    } else if (timingState === SmartEntryTimingState.WAIT_CONFIRMATION) {
        if (obstacleWait) {
            confirmationCondition = obstacleAssessment?.reason ??
                "Wait for breakout close through opposing structural level or pullback restoring Net R:R.";
        } else if (opposingTrap) {
            confirmationCondition = `Opposing trap detected (${activeTrapWarning}). Wait for clean structural reclaim before entry.`;
        } else if (orderFlowOpposes) {
            confirmationCondition = "Wait for live Futures order flow & executed delta to align with trade direction.";
        } else if (!momentumAligned) {
            confirmationCondition = `Wait for MACD histogram & RSI momentum confirmation on a closed ${timeframe} bar.`;
        } else if (volumeTooWeak) {
            confirmationCondition = `Wait for volume expansion (>= 0.85x SMA20) on a confirming ${timeframe} candle.`;
        } else {
            confirmationCondition = `Setup location is valid (${totalScore}/${availableMaxPoints} available • ${effectiveQualityPct}% < ${minEntryQualityScore}% min). Wait for additional confirmation.`;
        }
    } else {
        confirmationCondition = allNegative[0] ?? "Adaptive confirmation or risk parameters not satisfied.";
    }

    let invalidationPrice: number;
    if (!isShort) {
        const candidates = [
            netTradePlan?.stopLoss ?? null,
            marketStructure?.lastSwingLow ?? null,
            gp ? gp.lowerPrice - safeAtr * 0.4 : null
        ].filter((v): v is number => v !== null && Number.isFinite(v));
        invalidationPrice = candidates.length > 0 ? Math.max(...candidates) : entryPrice - 2.0 * safeAtr;
    } else {
        const candidates = [
            netTradePlan?.stopLoss ?? null,
            marketStructure?.lastSwingHigh ?? null,
            gp ? gp.upperPrice + safeAtr * 0.4 : null
        ].filter((v): v is number => v !== null && Number.isFinite(v));
        invalidationPrice = candidates.length > 0 ? Math.min(...candidates) : entryPrice + 2.0 * safeAtr;
    }

    const invalidationReason = !isShort
        ? `Closed ${timeframe} candle below ${invalidationPrice.toFixed(4)} invalidates bullish entry setup.`
        : `Closed ${timeframe} candle above ${invalidationPrice.toFixed(4)} invalidates bearish entry setup.`;

    return {
        timeframe,
        timingState,
        entryQualityScore: totalScore,
        effectiveQualityPct,
        qualityRatingLabel,
        trendScore,
        marketStructureScore: locationScore,
        confluenceScore,
        riskRewardScore,
        suggestedEntryZoneLower: zoneLower,
        suggestedEntryZoneUpper: zoneUpper,
        confirmationCondition,
        invalidationPrice,
        invalidationReason,
        setupExpiryMillis: nowMillis + timeframeDurationMs * 3,
        positiveFactors: allPositive,
        negativeFactors: allNegative,
        missingFactors: allMissing,
        summary: `${cleanSymbol} ${timeframe} Timing: ${timingState} (${totalScore}/100 • ${qualityRatingLabel}). ${confirmationCondition}`,
        isOverextended: isChasingPrice,
        isBreakoutAtZone: breakoutAtZone,
        distanceFromEma21Atr: distFromEma21Atr,
        atrPct,
        roundTripFrictionPct: frictionPct,
        activeTrapWarning
    };
}
