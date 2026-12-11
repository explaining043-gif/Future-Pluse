import type { Candle } from "./indicators.ts";
import { MarketStructureState, StructureBreakType, type MarketStructureAnalysis } from "./structure.ts";
import type { FailedBreakoutAnalysis } from "./failedBreakout.ts";
import type { LiquidityAnalysis } from "./zones.ts";
import type { FibonacciAnalysis } from "./fibonacci.ts";
import type { VwapAnalysis } from "./vwap.ts";
import type { PriceActionSetup } from "./priceAction.ts";
import type { MtfTrendInput } from "./confirmation.ts";

export const ReversalDirection = {
    BULLISH_REVERSAL: "BULLISH_REVERSAL",
    BEARISH_REVERSAL: "BEARISH_REVERSAL",
    NONE: "NONE"
} as const;
export type ReversalDirection = (typeof ReversalDirection)[keyof typeof ReversalDirection];

export const ReversalRiskLevel = {
    LOW: "LOW",
    MODERATE: "MODERATE",
    HIGH: "HIGH",
    EXTREME: "EXTREME"
} as const;
export type ReversalRiskLevel = (typeof ReversalRiskLevel)[keyof typeof ReversalRiskLevel];

export const ReversalLifecycleState = {
    NORMAL: "NORMAL",
    EARLY_WARNING: "EARLY_WARNING",
    REVERSAL_DEVELOPING: "REVERSAL_DEVELOPING",
    REVERSAL_CONFIRMED: "REVERSAL_CONFIRMED",
    INVALIDATED: "INVALIDATED"
} as const;
export type ReversalLifecycleState = (typeof ReversalLifecycleState)[keyof typeof ReversalLifecycleState];

export interface ExhaustionFactor {
    factorName: string;
    weightPct: number;
    isTriggered: boolean;
    description: string;
    direction: ReversalDirection;
    isStructuralOrTrapTrigger: boolean;
    category: string;
}

export interface TrendReversalAnalysis {
    timeframe: string;
    isBullishExhaustion: boolean;
    isBearishExhaustion: boolean;
    reversalRiskScore: number;
    riskLevel: ReversalRiskLevel;
    confirmedReversal: boolean;
    invalidationTriggered: boolean;
    invalidationReason: string | null;
    exhaustionFactors: ExhaustionFactor[];
    opposingConfirmationReady: boolean;
    summary: string;
    lifecycleState: ReversalLifecycleState;
    reversalDirection: ReversalDirection;
    bullishReversalScore: number;
    bearishReversalScore: number;
    supportingEvidence: string[];
    conflictingFactors: string[];
    invalidationPrice: number | null;
    invalidationCondition: string | null;
}

const TF_DURATION_MS: Record<string, number> = {
    "1m": 60_000,
    "5m": 5 * 60_000,
    "15m": 15 * 60_000,
    "1h": 60 * 60_000,
    "4h": 4 * 60 * 60_000,
    "1d": 24 * 60 * 60_000
};

function capSingleIndicatorScore(rawScore: number, triggeredFactorCount: number): number {
    if (triggeredFactorCount <= 0) return 0;
    if (triggeredFactorCount === 1) return Math.min(45, rawScore);
    return Math.max(0, Math.min(100, rawScore));
}

function riskFromScore(score: number): ReversalRiskLevel {
    if (score >= 75) return ReversalRiskLevel.EXTREME;
    if (score >= 55) return ReversalRiskLevel.HIGH;
    if (score >= 30) return ReversalRiskLevel.MODERATE;
    return ReversalRiskLevel.LOW;
}

function isBreakBull(t: StructureBreakType | undefined): boolean {
    return t === StructureBreakType.BOS_BULLISH || t === StructureBreakType.CHOCH_BULLISH;
}

function isBreakBear(t: StructureBreakType | undefined): boolean {
    return t === StructureBreakType.BOS_BEARISH || t === StructureBreakType.CHOCH_BEARISH;
}

export function analyzeReversalDetection(params: {
    symbol: string;
    timeframe: string;
    candles: Candle[];
    rsi: number;
    prevRsi: number;
    macdHist: number;
    prevMacdHist: number;
    volumeRatio: number;
    marketStructure: MarketStructureAnalysis | null;
    failedBreakout: FailedBreakoutAnalysis | null;
    currentSetupIsShort: boolean | null;
    evalIndex?: number;
    atr: number;
    ema9?: number | null;
    ema21?: number | null;
    ema50?: number | null;
    ema200?: number | null;
    liquidity?: LiquidityAnalysis | null;
    fibonacci?: FibonacciAnalysis | null;
    vwap?: VwapAnalysis | null;
    priceAction?: PriceActionSetup | null;
    mtfStatuses?: Record<string, MtfTrendInput>;
    rsiDivergence?: number;
}): TrendReversalAnalysis {
    const {
        timeframe,
        candles,
        rsi,
        prevRsi,
        macdHist,
        prevMacdHist,
        volumeRatio,
        marketStructure,
        failedBreakout,
        currentSetupIsShort,
        evalIndex = candles.length - 1,
        atr,
        ema9 = null,
        ema21 = null,
        ema50 = null,
        ema200 = null,
        liquidity = null,
        fibonacci = null,
        vwap = null,
        priceAction = null,
        mtfStatuses = {},
        rsiDivergence = 0
    } = params;

    if (candles.length === 0 || evalIndex < 19 || evalIndex > candles.length - 1) {
        return {
            timeframe,
            isBullishExhaustion: false,
            isBearishExhaustion: false,
            reversalRiskScore: 0,
            riskLevel: ReversalRiskLevel.LOW,
            confirmedReversal: false,
            invalidationTriggered: false,
            invalidationReason: null,
            exhaustionFactors: [],
            opposingConfirmationReady: false,
            summary: "Insufficient closed-candle history for reversal analysis.",
            lifecycleState: ReversalLifecycleState.NORMAL,
            reversalDirection: ReversalDirection.NONE,
            bullishReversalScore: 0,
            bearishReversalScore: 0,
            supportingEvidence: [],
            conflictingFactors: [],
            invalidationPrice: null,
            invalidationCondition: null
        };
    }

    const lastCandle = candles[evalIndex];
    const prevCandle = candles[Math.max(0, evalIndex - 1)];
    const lastIsBull = lastCandle.close >= lastCandle.open;
    const prevIsBull = prevCandle.close >= prevCandle.open;
    const resolvedAtr = Math.max(atr, lastCandle.close * 0.001);

    const factors: ExhaustionFactor[] = [];
    const bullishContinuationNotes: string[] = [];
    const bearishContinuationNotes: string[] = [];

    let bearishRevRaw = 0;
    let bullishRevRaw = 0;
    let bearishCount = 0;
    let bullishCount = 0;
    let bearishHasStructOrTrap = false;
    let bullishHasStructOrTrap = false;
    let bearishHasEmaRibbonBreak = false;
    let bullishHasEmaRibbonBreak = false;
    let bearishHasHtfDisagreement = false;
    let bullishHasHtfDisagreement = false;

    // 1. Market Structure CHoCH / BOS
    if (marketStructure !== null) {
        const latestChoch = marketStructure.latestChoch;
        const latestBos = marketStructure.latestBos;
        const recentBearishChoch = latestChoch !== null && isBreakBear(latestChoch.type) && latestChoch.ageBars <= 4;
        const recentBullishChoch = latestChoch !== null && isBreakBull(latestChoch.type) && latestChoch.ageBars <= 4;
        const recentBearishBos = latestBos !== null && isBreakBear(latestBos.type) && latestBos.ageBars <= 3 &&
            marketStructure.internalState === MarketStructureState.DOWNTREND_LH_LL;
        const recentBullishBos = latestBos !== null && isBreakBull(latestBos.type) && latestBos.ageBars <= 3 &&
            marketStructure.internalState === MarketStructureState.UPTREND_HH_HL;

        if (recentBearishChoch && latestChoch) {
            bearishRevRaw += 18;
            bearishCount++;
            bearishHasStructOrTrap = true;
            factors.push({
                factorName: "Bearish CHoCH Structure Shift",
                weightPct: 0.18,
                isTriggered: true,
                description: `Bearish CHoCH @ ${latestChoch.brokenLevel.toFixed(4)} (${latestChoch.ageBars}b ago).`,
                direction: ReversalDirection.BEARISH_REVERSAL,
                isStructuralOrTrapTrigger: true,
                category: "Structure"
            });
        } else if (recentBearishBos && latestBos) {
            bearishRevRaw += 14;
            bearishCount++;
            bearishHasStructOrTrap = true;
            factors.push({
                factorName: "Bearish BOS Breakdown",
                weightPct: 0.14,
                isTriggered: true,
                description: `Bearish BOS @ ${latestBos.brokenLevel.toFixed(4)} (${latestBos.ageBars}b ago).`,
                direction: ReversalDirection.BEARISH_REVERSAL,
                isStructuralOrTrapTrigger: true,
                category: "Structure"
            });
        }

        if (recentBullishChoch && latestChoch) {
            bullishRevRaw += 18;
            bullishCount++;
            bullishHasStructOrTrap = true;
            factors.push({
                factorName: "Bullish CHoCH Structure Shift",
                weightPct: 0.18,
                isTriggered: true,
                description: `Bullish CHoCH @ ${latestChoch.brokenLevel.toFixed(4)} (${latestChoch.ageBars}b ago).`,
                direction: ReversalDirection.BULLISH_REVERSAL,
                isStructuralOrTrapTrigger: true,
                category: "Structure"
            });
        } else if (recentBullishBos && latestBos) {
            bullishRevRaw += 14;
            bullishCount++;
            bullishHasStructOrTrap = true;
            factors.push({
                factorName: "Bullish BOS Breakout",
                weightPct: 0.14,
                isTriggered: true,
                description: `Bullish BOS @ ${latestBos.brokenLevel.toFixed(4)} (${latestBos.ageBars}b ago).`,
                direction: ReversalDirection.BULLISH_REVERSAL,
                isStructuralOrTrapTrigger: true,
                category: "Structure"
            });
        }

        if (marketStructure.state === MarketStructureState.UPTREND_HH_HL && !recentBearishChoch && !recentBearishBos) {
            bullishContinuationNotes.push("Bullish HH/HL market structure remains intact");
        }
        if (marketStructure.state === MarketStructureState.DOWNTREND_LH_LL && !recentBullishChoch && !recentBullishBos) {
            bearishContinuationNotes.push("Bearish LH/LL market structure remains intact");
        }
    }

    // 2. Swing High / Low Rejection
    const swingHigh = marketStructure?.lastSwingHigh ??
        (priceAction && priceAction.swingHighs.length > 0 ? Math.max(...priceAction.swingHighs) : null);
    const swingLow = marketStructure?.lastSwingLow ??
        (priceAction && priceAction.swingLows.length > 0 ? Math.min(...priceAction.swingLows) : null);

    if (swingHigh !== null || swingLow !== null) {
        const upperWick = Math.max(0, lastCandle.high - Math.max(lastCandle.open, lastCandle.close));
        const lowerWick = Math.max(0, Math.min(lastCandle.open, lastCandle.close) - lastCandle.low);
        const bodyAbs = Math.abs(lastCandle.close - lastCandle.open);
        if (
            swingHigh !== null &&
            lastCandle.high >= swingHigh - resolvedAtr * 0.25 &&
            lastCandle.close < swingHigh &&
            (!lastIsBull || upperWick > bodyAbs * 1.1)
        ) {
            bearishRevRaw += 9;
            bearishCount++;
            factors.push({
                factorName: "Swing High Rejection",
                weightPct: 0.09,
                isTriggered: true,
                description: `Rejected confirmed swing high ${swingHigh.toFixed(4)} with close at ${lastCandle.close.toFixed(4)}.`,
                direction: ReversalDirection.BEARISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "Swing Structure"
            });
        }
        if (
            swingLow !== null &&
            lastCandle.low <= swingLow + resolvedAtr * 0.25 &&
            lastCandle.close > swingLow &&
            (lastIsBull || lowerWick > bodyAbs * 1.1)
        ) {
            bullishRevRaw += 9;
            bullishCount++;
            factors.push({
                factorName: "Swing Low Reclaim Bounce",
                weightPct: 0.09,
                isTriggered: true,
                description: `Reclaimed confirmed swing low ${swingLow.toFixed(4)} with close at ${lastCandle.close.toFixed(4)}.`,
                direction: ReversalDirection.BULLISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "Swing Structure"
            });
        }
    }

    // 3. RSI Divergence & Exhaustion
    const rsiOverboughtTurn = rsi >= 72.0 || (prevRsi >= 70.0 && rsi < prevRsi);
    const rsiOversoldTurn = rsi <= 28.0 || (prevRsi <= 30.0 && rsi > prevRsi);
    const bearishRsiDiv = rsiDivergence < 0;
    const bullishRsiDiv = rsiDivergence > 0;
    if (rsiOverboughtTurn || bearishRsiDiv) {
        const pts = rsiOverboughtTurn && bearishRsiDiv ? 15 : bearishRsiDiv ? 12 : 11;
        bearishRevRaw += pts;
        bearishCount++;
        factors.push({
            factorName: bearishRsiDiv ? "Bearish RSI Divergence & Overbought" : "RSI Overbought Exhaustion",
            weightPct: pts / 100.0,
            isTriggered: true,
            description: `RSI ${rsi.toFixed(1)} (prev ${prevRsi.toFixed(1)})${bearishRsiDiv ? " with bearish divergence" : ""}.`,
            direction: ReversalDirection.BEARISH_REVERSAL,
            isStructuralOrTrapTrigger: false,
            category: "Momentum"
        });
    } else if (rsi >= 50.0 && rsi <= 66.0) {
        bullishContinuationNotes.push(`RSI (${rsi.toFixed(1)}) healthy in bullish zone`);
    }

    if (rsiOversoldTurn || bullishRsiDiv) {
        const pts = rsiOversoldTurn && bullishRsiDiv ? 15 : bullishRsiDiv ? 12 : 11;
        bullishRevRaw += pts;
        bullishCount++;
        factors.push({
            factorName: bullishRsiDiv ? "Bullish RSI Divergence & Oversold" : "RSI Oversold Exhaustion",
            weightPct: pts / 100.0,
            isTriggered: true,
            description: `RSI ${rsi.toFixed(1)} (prev ${prevRsi.toFixed(1)})${bullishRsiDiv ? " with bullish divergence" : ""}.`,
            direction: ReversalDirection.BULLISH_REVERSAL,
            isStructuralOrTrapTrigger: false,
            category: "Momentum"
        });
    } else if (rsi >= 34.0 && rsi <= 50.0) {
        bearishContinuationNotes.push(`RSI (${rsi.toFixed(1)}) healthy in bearish zone`);
    }

    // 4. MACD Histogram Shift
    const macdBearishShift = prevMacdHist > 0 && macdHist < prevMacdHist;
    const macdBullishShift = prevMacdHist < 0 && macdHist > prevMacdHist;
    if (macdBearishShift) {
        const pts = macdHist <= 0 ? 11 : 8;
        bearishRevRaw += pts;
        bearishCount++;
        factors.push({
            factorName: macdHist <= 0 ? "MACD Bearish Cross Shift" : "MACD Histogram Peak Contraction",
            weightPct: pts / 100.0,
            isTriggered: true,
            description: `MACD histogram contracting (${prevMacdHist.toFixed(4)} -> ${macdHist.toFixed(4)}).`,
            direction: ReversalDirection.BEARISH_REVERSAL,
            isStructuralOrTrapTrigger: false,
            category: "Momentum"
        });
    } else if (macdHist > 0 && macdHist >= prevMacdHist) {
        bullishContinuationNotes.push("MACD histogram expanding positively");
    }

    if (macdBullishShift) {
        const pts = macdHist >= 0 ? 11 : 8;
        bullishRevRaw += pts;
        bullishCount++;
        factors.push({
            factorName: macdHist >= 0 ? "MACD Bullish Cross Shift" : "MACD Histogram Trough Recovery",
            weightPct: pts / 100.0,
            isTriggered: true,
            description: `MACD histogram expanding upward (${prevMacdHist.toFixed(4)} -> ${macdHist.toFixed(4)}).`,
            direction: ReversalDirection.BULLISH_REVERSAL,
            isStructuralOrTrapTrigger: false,
            category: "Momentum"
        });
    } else if (macdHist < 0 && macdHist <= prevMacdHist) {
        bearishContinuationNotes.push("MACD histogram expanding negatively");
    }

    // 5. Liquidity Sweep Traps
    if (liquidity !== null && liquidity.latestSweep !== null && liquidity.latestSweep.sweepBarAge <= 4) {
        const sweep = liquidity.latestSweep;
        const pts = sweep.confirmedByClose ? 16 : 8;
        if (!sweep.isBullishReclaim) {
            bearishRevRaw += pts;
            bearishCount++;
            if (sweep.confirmedByClose) bearishHasStructOrTrap = true;
            factors.push({
                factorName: sweep.confirmedByClose ? "Confirmed Bearish BSL Sweep" : "Unconfirmed Upper Liquidity Sweep",
                weightPct: pts / 100.0,
                isTriggered: true,
                description: `${sweep.poolType} swept @ ${sweep.levelPrice.toFixed(4)} (${sweep.sweepBarAge}b ago, ${sweep.wickDepthAtr.toFixed(2)}x ATR).`,
                direction: ReversalDirection.BEARISH_REVERSAL,
                isStructuralOrTrapTrigger: sweep.confirmedByClose,
                category: "Liquidity"
            });
        } else {
            bullishRevRaw += pts;
            bullishCount++;
            if (sweep.confirmedByClose) bullishHasStructOrTrap = true;
            factors.push({
                factorName: sweep.confirmedByClose ? "Confirmed Bullish SSL Reclaim" : "Unconfirmed Lower Liquidity Sweep",
                weightPct: pts / 100.0,
                isTriggered: true,
                description: `${sweep.poolType} reclaimed @ ${sweep.levelPrice.toFixed(4)} (${sweep.sweepBarAge}b ago, ${sweep.wickDepthAtr.toFixed(2)}x ATR).`,
                direction: ReversalDirection.BULLISH_REVERSAL,
                isStructuralOrTrapTrigger: sweep.confirmedByClose,
                category: "Liquidity"
            });
        }
    }

    // 6. Failed Breakouts / Traps
    if (failedBreakout !== null && failedBreakout.valid) {
        const latestFb = failedBreakout.latestEvent;
        const hasBullTrap =
            failedBreakout.hasActiveBullTrap ||
            (latestFb !== null && latestFb.ageBars <= 4 && latestFb.direction === "BEARISH_FAILURE" && latestFb.confirmed);
        const hasBearTrap =
            failedBreakout.hasActiveBearTrap ||
            (latestFb !== null && latestFb.ageBars <= 4 && latestFb.direction === "BULLISH_FAILURE" && latestFb.confirmed);
        if (hasBullTrap) {
            bearishRevRaw += 16;
            bearishCount++;
            bearishHasStructOrTrap = true;
            factors.push({
                factorName: "Failed Breakout / Bull Trap",
                weightPct: 0.16,
                isTriggered: true,
                description: latestFb?.reason ?? "Confirmed failed resistance breakout (bull trap).",
                direction: ReversalDirection.BEARISH_REVERSAL,
                isStructuralOrTrapTrigger: true,
                category: "Trap"
            });
        }
        if (hasBearTrap) {
            bullishRevRaw += 16;
            bullishCount++;
            bullishHasStructOrTrap = true;
            factors.push({
                factorName: "Failed Breakdown / Bear Trap",
                weightPct: 0.16,
                isTriggered: true,
                description: latestFb?.reason ?? "Confirmed failed support breakdown (bear trap).",
                direction: ReversalDirection.BULLISH_REVERSAL,
                isStructuralOrTrapTrigger: true,
                category: "Trap"
            });
        }
    }

    // 7. Fibonacci Extension & Golden Pocket Rejection
    if (fibonacci !== null && fibonacci.valid) {
        const extReject = fibonacci.extensionLevels.find((e) => e.rejecting || e.distanceAtr <= 0.25) ?? null;
        const gp = fibonacci.goldenPocket;
        const gpReject = gp !== null && gp.distanceAtr <= 0.35 && !gp.isPriceInside;

        if ((fibonacci.direction === "BULLISH" && extReject !== null) || (fibonacci.direction === "BEARISH" && gpReject)) {
            bearishRevRaw += 9;
            bearishCount++;
            factors.push({
                factorName: "Fibonacci Bearish Rejection",
                weightPct: 0.09,
                isTriggered: true,
                description: "Price rejecting bearish resistance at Fib level.",
                direction: ReversalDirection.BEARISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "Fibonacci"
            });
        }
        if ((fibonacci.direction === "BEARISH" && extReject !== null) || (fibonacci.direction === "BULLISH" && gpReject)) {
            bullishRevRaw += 9;
            bullishCount++;
            factors.push({
                factorName: "Fibonacci Bullish Bounce/Rejection",
                weightPct: 0.09,
                isTriggered: true,
                description: "Price reacting bullishly off Fib level.",
                direction: ReversalDirection.BULLISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "Fibonacci"
            });
        }
    }

    // 8. EMA 9/21/50/200 Ribbon Shift
    if (ema9 !== null && ema21 !== null && ema50 !== null) {
        const bearishEmaBreak = lastCandle.close < ema21 && (ema9 < ema21 || prevCandle.close >= ema21);
        const bullishEmaBreak = lastCandle.close > ema21 && (ema9 > ema21 || prevCandle.close <= ema21);
        if (bearishEmaBreak) {
            const broke50 = lastCandle.close < ema50;
            const pts = broke50 && ema9 < ema21 ? 11 : 8;
            bearishRevRaw += pts;
            bearishCount++;
            bearishHasEmaRibbonBreak = true;
            factors.push({
                factorName: "Bearish EMA Ribbon Breakdown",
                weightPct: pts / 100.0,
                isTriggered: true,
                description: `Close ${lastCandle.close.toFixed(4)} broke below EMA21 ${ema21.toFixed(4)}${broke50 ? " & EMA50" : ""}.`,
                direction: ReversalDirection.BEARISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "Trend Ribbon"
            });
        } else if (lastCandle.close > ema21 && ema9 > ema21 && ema21 > ema50 && (ema200 === null || lastCandle.close > ema200)) {
            bullishContinuationNotes.push("EMA 9/21/50 bullish ribbon aligned");
        }

        if (bullishEmaBreak) {
            const broke50 = lastCandle.close > ema50;
            const pts = broke50 && ema9 > ema21 ? 11 : 8;
            bullishRevRaw += pts;
            bullishCount++;
            bullishHasEmaRibbonBreak = true;
            factors.push({
                factorName: "Bullish EMA Ribbon Reclaim",
                weightPct: pts / 100.0,
                isTriggered: true,
                description: `Close ${lastCandle.close.toFixed(4)} reclaimed above EMA21 ${ema21.toFixed(4)}${broke50 ? " & EMA50" : ""}.`,
                direction: ReversalDirection.BULLISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "Trend Ribbon"
            });
        } else if (lastCandle.close < ema21 && ema9 < ema21 && ema21 < ema50 && (ema200 === null || lastCandle.close < ema200)) {
            bearishContinuationNotes.push("EMA 9/21/50 bearish ribbon aligned");
        }
    }

    // 9. Volume Climax Anomaly
    if (volumeRatio >= 2.0) {
        const upperWick = Math.max(0, lastCandle.high - Math.max(lastCandle.open, lastCandle.close));
        const lowerWick = Math.max(0, Math.min(lastCandle.open, lastCandle.close) - lastCandle.low);
        const body = Math.max(1e-9, Math.abs(lastCandle.close - lastCandle.open));
        const bearishClimax = (!lastIsBull && prevIsBull) || (lastIsBull && (upperWick > body * 1.1 || rsi >= 70.0));
        const bullishClimax = (lastIsBull && !prevIsBull) || (!lastIsBull && (lowerWick > body * 1.1 || rsi <= 30.0));

        if (bearishClimax) {
            bearishRevRaw += 9;
            bearishCount++;
            factors.push({
                factorName: "Bearish Volume Climax",
                weightPct: 0.09,
                isTriggered: true,
                description: `High volume anomaly (${volumeRatio.toFixed(2)}x SMA) showing buying exhaustion/supply.`,
                direction: ReversalDirection.BEARISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "Volume"
            });
        }
        if (bullishClimax) {
            bullishRevRaw += 9;
            bullishCount++;
            factors.push({
                factorName: "Bullish Volume Climax",
                weightPct: 0.09,
                isTriggered: true,
                description: `High volume anomaly (${volumeRatio.toFixed(2)}x SMA) showing selling climax/demand.`,
                direction: ReversalDirection.BULLISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "Volume"
            });
        }
    }

    // 10. VWAP Stretch / Cross
    if (vwap !== null && vwap.valid) {
        const bearishVwapReject =
            (vwap.sigmaDeviation >= 1.8 && (!lastIsBull || vwap.vwapSlopeDown)) ||
            (prevCandle.close >= vwap.sessionVwap && lastCandle.close < vwap.sessionVwap);
        const bullishVwapReclaim =
            (vwap.sigmaDeviation <= -1.8 && (lastIsBull || vwap.vwapSlopeUp)) ||
            (prevCandle.close <= vwap.sessionVwap && lastCandle.close > vwap.sessionVwap);
        if (bearishVwapReject) {
            bearishRevRaw += 9;
            bearishCount++;
            factors.push({
                factorName: "VWAP Sigma Stretch / Bearish Cross",
                weightPct: 0.09,
                isTriggered: true,
                description: `VWAP ${vwap.sigmaDeviation.toFixed(2)}σ showing bearish cross/reversion.`,
                direction: ReversalDirection.BEARISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "VWAP"
            });
        } else if (vwap.direction === "BULLISH" && vwap.vwapSlopeUp) {
            bullishContinuationNotes.push("Session VWAP supportive & sloping up");
        }
        if (bullishVwapReclaim) {
            bullishRevRaw += 9;
            bullishCount++;
            factors.push({
                factorName: "VWAP Sigma Stretch / Bullish Reclaim",
                weightPct: 0.09,
                isTriggered: true,
                description: `VWAP ${vwap.sigmaDeviation.toFixed(2)}σ reclaiming upward.`,
                direction: ReversalDirection.BULLISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "VWAP"
            });
        } else if (vwap.direction === "BEARISH" && vwap.vwapSlopeDown) {
            bearishContinuationNotes.push("Session VWAP overhead & sloping down");
        }
    }

    // 11. ATR Spike Reversal Bar
    const barRange = Math.max(0, lastCandle.high - lastCandle.low);
    if (barRange >= resolvedAtr * 1.9) {
        const upperWick = Math.max(0, lastCandle.high - Math.max(lastCandle.open, lastCandle.close));
        const lowerWick = Math.max(0, Math.min(lastCandle.open, lastCandle.close) - lastCandle.low);
        if (!lastIsBull || upperWick >= barRange * 0.40) {
            bearishRevRaw += 7;
            bearishCount++;
            factors.push({
                factorName: "Volatility Spike Bearish Rejection",
                weightPct: 0.07,
                isTriggered: true,
                description: `Range ${(barRange / resolvedAtr).toFixed(2)}x ATR with upper rejection.`,
                direction: ReversalDirection.BEARISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "Volatility"
            });
        }
        if (lastIsBull || lowerWick >= barRange * 0.40) {
            bullishRevRaw += 7;
            bullishCount++;
            factors.push({
                factorName: "Volatility Spike Bullish Rejection",
                weightPct: 0.07,
                isTriggered: true,
                description: `Range ${(barRange / resolvedAtr).toFixed(2)}x ATR with lower rejection.`,
                direction: ReversalDirection.BULLISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "Volatility"
            });
        }
    }

    // 12. Higher-TF Disagreement
    const entryDur = TF_DURATION_MS[timeframe] ?? 15 * 60_000;
    const htfEntries = Object.entries(mtfStatuses).filter(([tf]) => (TF_DURATION_MS[tf] ?? 0) > entryDur);
    if (htfEntries.length > 0) {
        const bearishHtfCount = htfEntries.filter(([, s]) => s.trendBias === "BEARISH" || s.trendBias === "STRONG_BEARISH").length;
        const bullishHtfCount = htfEntries.filter(([, s]) => s.trendBias === "BULLISH" || s.trendBias === "STRONG_BULLISH").length;
        if (bearishHtfCount > bullishHtfCount && bearishHtfCount >= 1) {
            const pts = bearishHtfCount >= 2 ? 10 : 7;
            bearishRevRaw += pts;
            bearishCount++;
            bearishHasHtfDisagreement = true;
            factors.push({
                factorName: "Higher-TF Bearish Disagreement",
                weightPct: pts / 100.0,
                isTriggered: true,
                description: `${bearishHtfCount} higher timeframe(s) flipped bearish.`,
                direction: ReversalDirection.BEARISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "MTF"
            });
        } else if (bullishHtfCount > bearishHtfCount) {
            bullishContinuationNotes.push(`${bullishHtfCount} higher timeframe(s) remain bullish`);
        }

        if (bullishHtfCount > bearishHtfCount && bullishHtfCount >= 1) {
            const pts = bullishHtfCount >= 2 ? 10 : 7;
            bullishRevRaw += pts;
            bullishCount++;
            bullishHasHtfDisagreement = true;
            factors.push({
                factorName: "Higher-TF Bullish Disagreement",
                weightPct: pts / 100.0,
                isTriggered: true,
                description: `${bullishHtfCount} higher timeframe(s) flipped bullish.`,
                direction: ReversalDirection.BULLISH_REVERSAL,
                isStructuralOrTrapTrigger: false,
                category: "MTF"
            });
        } else if (bearishHtfCount > bullishHtfCount) {
            bearishContinuationNotes.push(`${bearishHtfCount} higher timeframe(s) remain bearish`);
        }
    }

    const cappedBearishScore = capSingleIndicatorScore(Math.max(0, Math.min(100, bearishRevRaw)), bearishCount);
    const cappedBullishScore = capSingleIndicatorScore(Math.max(0, Math.min(100, bullishRevRaw)), bullishCount);

    let activeDirection: ReversalDirection;
    let activeScore: number;
    let activeCount: number;
    let activeHasStructOrTrap: boolean;
    let activeHasTrendRibbonAndMtf: boolean;

    if (currentSetupIsShort === false) {
        activeScore = cappedBearishScore;
        activeCount = bearishCount;
        activeHasStructOrTrap = bearishHasStructOrTrap;
        activeHasTrendRibbonAndMtf = bearishHasEmaRibbonBreak && bearishHasHtfDisagreement;
        activeDirection = activeScore >= 25 ? ReversalDirection.BEARISH_REVERSAL : ReversalDirection.NONE;
    } else if (currentSetupIsShort === true) {
        activeScore = cappedBullishScore;
        activeCount = bullishCount;
        activeHasStructOrTrap = bullishHasStructOrTrap;
        activeHasTrendRibbonAndMtf = bullishHasEmaRibbonBreak && bullishHasHtfDisagreement;
        activeDirection = activeScore >= 25 ? ReversalDirection.BULLISH_REVERSAL : ReversalDirection.NONE;
    } else if (cappedBearishScore >= cappedBullishScore) {
        activeScore = cappedBearishScore;
        activeCount = bearishCount;
        activeHasStructOrTrap = bearishHasStructOrTrap;
        activeHasTrendRibbonAndMtf = bearishHasEmaRibbonBreak && bearishHasHtfDisagreement;
        activeDirection = activeScore >= 25 ? ReversalDirection.BEARISH_REVERSAL : ReversalDirection.NONE;
    } else {
        activeScore = cappedBullishScore;
        activeCount = bullishCount;
        activeHasStructOrTrap = bullishHasStructOrTrap;
        activeHasTrendRibbonAndMtf = bullishHasEmaRibbonBreak && bullishHasHtfDisagreement;
        activeDirection = activeScore >= 25 ? ReversalDirection.BULLISH_REVERSAL : ReversalDirection.NONE;
    }

    const riskLevel = riskFromScore(activeScore);
    const confirmedByMultiFactor =
        activeScore >= 70 &&
        ((activeCount >= 3 && activeHasStructOrTrap) ||
            (activeCount >= 4 && activeScore >= 78 && activeHasTrendRibbonAndMtf));

    const lifecycleState: ReversalLifecycleState =
        confirmedByMultiFactor ? ReversalLifecycleState.REVERSAL_CONFIRMED
        : activeScore >= 50 ? ReversalLifecycleState.REVERSAL_DEVELOPING
        : activeScore >= 30 ? ReversalLifecycleState.EARLY_WARNING
        : ReversalLifecycleState.NORMAL;

    const confirmedReversal = lifecycleState === ReversalLifecycleState.REVERSAL_CONFIRMED;
    const invalidationTriggered =
        confirmedReversal &&
        currentSetupIsShort !== null &&
        ((currentSetupIsShort === false && activeDirection === ReversalDirection.BEARISH_REVERSAL) ||
            (currentSetupIsShort === true && activeDirection === ReversalDirection.BULLISH_REVERSAL));

    const invalidationPrice: number | null =
        activeDirection === ReversalDirection.BEARISH_REVERSAL
            ? Math.max(lastCandle.high, swingHigh ?? lastCandle.high) + resolvedAtr * 0.25
        : activeDirection === ReversalDirection.BULLISH_REVERSAL
            ? Math.max(0, Math.min(lastCandle.low, swingLow ?? lastCandle.low) - resolvedAtr * 0.25)
        : null;

    const invalidationCondition: string | null =
        activeDirection === ReversalDirection.BEARISH_REVERSAL
            ? `Bearish reversal invalidated if closed ${timeframe} bar reclaims above ${invalidationPrice?.toFixed(4) ?? "--"}.`
        : activeDirection === ReversalDirection.BULLISH_REVERSAL
            ? `Bullish reversal invalidated if closed ${timeframe} bar breaks below ${invalidationPrice?.toFixed(4) ?? "--"}.`
        : null;

    const alignedFactors = factors.filter((f) => f.direction === activeDirection || activeDirection === ReversalDirection.NONE);
    const supportingEvidence = alignedFactors.map((f) => `${f.factorName}: ${f.description}`);
    const conflictingFactors =
        activeDirection === ReversalDirection.BEARISH_REVERSAL ? bullishContinuationNotes
        : activeDirection === ReversalDirection.BULLISH_REVERSAL ? bearishContinuationNotes
        : Array.from(new Set([...bullishContinuationNotes, ...bearishContinuationNotes]));

    const invalidationReason = invalidationTriggered
        ? currentSetupIsShort === false
            ? `Confirmed bearish reversal (${activeScore}/100, ${activeCount} aligned factors) invalidates pending LONG setup.`
            : `Confirmed bullish reversal (${activeScore}/100, ${activeCount} aligned factors) invalidates pending SHORT setup.`
        : null;

    let summary = `Reversal Risk: ${activeScore}/100 (${riskLevel} • ${lifecycleState}). `;
    if (invalidationTriggered) summary += "Pending setup invalidated. ";
    summary += supportingEvidence[0] ?? "No significant opposing exhaustion cluster.";

    return {
        timeframe,
        isBullishExhaustion: cappedBearishScore >= 50,
        isBearishExhaustion: cappedBullishScore >= 50,
        reversalRiskScore: activeScore,
        riskLevel,
        confirmedReversal,
        invalidationTriggered,
        invalidationReason,
        exhaustionFactors: factors,
        opposingConfirmationReady: confirmedReversal && activeHasStructOrTrap,
        summary,
        lifecycleState,
        reversalDirection: activeDirection,
        bullishReversalScore: cappedBullishScore,
        bearishReversalScore: cappedBearishScore,
        supportingEvidence,
        conflictingFactors,
        invalidationPrice,
        invalidationCondition
    };
}
