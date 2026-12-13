import type { AdxPoint, Candle } from "./indicators.ts";
import { MarketRegime8, type MarketRegimeReport } from "./regime.ts";
import {
    MarketStructureState,
    StructureBreakType,
    type MarketStructureAnalysis
} from "./structure.ts";
import type { LiquidityAnalysis } from "./zones.ts";
import type { FailedBreakoutAnalysis } from "./failedBreakout.ts";
import { ReversalDirection, type TrendReversalAnalysis } from "./reversal.ts";
import {
    DirectionalBias,
    ReversalProgressionState,
    TrendLifecycleStage,
    type TrendLifecycleReport
} from "./adaptiveModels.ts";

export interface PreviousReversalStateRecord {
    lifecycleStateName: string;
}

export function isStructuralOrSignificantSweepPool(poolType: string, wickDepthAtr: number): boolean {
    if (
        poolType === "BUY_SIDE_EQH" ||
        poolType === "SELL_SIDE_EQL" ||
        poolType === "EQUAL_HIGHS" ||
        poolType === "EQUAL_LOWS" ||
        poolType === "SWING_BSL" ||
        poolType === "SWING_SSL" ||
        poolType === "SWING_LIQUIDITY_HIGH" ||
        poolType === "SWING_LIQUIDITY_LOW" ||
        poolType === "BUY_SIDE_LIQUIDITY" ||
        poolType === "SELL_SIDE_LIQUIDITY"
    ) {
        return true;
    }
    if ((poolType === "PREV_DAY_HIGH" || poolType === "PREV_DAY_LOW") && wickDepthAtr >= 0.2) {
        return true;
    }
    return false;
}

function clampInt(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, Math.trunc(v)));
}

export function analyzeTrendLifecycle(params: {
    closedCandles: Candle[];
    ema20: (number | null)[];
    ema50: (number | null)[];
    atr14: (number | null)[];
    rsi14: (number | null)[];
    macdHist: (number | null)[];
    volumeSma20: (number | null)[];
    adxSeries: (AdxPoint | null)[] | null;
    regimeReport: MarketRegimeReport;
    marketStructure: MarketStructureAnalysis | null;
    liquidity: LiquidityAnalysis | null;
    failedBreakout: FailedBreakoutAnalysis | null;
    trendReversal: TrendReversalAnalysis | null;
    rsiDivergence?: number;
    previousReversalState?: PreviousReversalStateRecord | null;
    evalIndex?: number;
}): TrendLifecycleReport {
    const {
        closedCandles,
        ema20: ema20Series,
        ema50: ema50Series,
        atr14: atrSeries,
        rsi14: rsiSeries,
        macdHist: macdHistSeries,
        volumeSma20,
        adxSeries,
        regimeReport,
        marketStructure,
        liquidity,
        failedBreakout,
        trendReversal,
        rsiDivergence = 0,
        previousReversalState = null,
        evalIndex = closedCandles.length - 1
    } = params;

    if (closedCandles.length < 25 || evalIndex < 24 || evalIndex > closedCandles.length - 1) {
        return {
            stage: TrendLifecycleStage.EARLY_TREND,
            dominantTrendBias: DirectionalBias.NEUTRAL,
            reversalState: ReversalProgressionState.NONE,
            reversalDirection: ReversalDirection.NONE,
            exhaustionScore: 0,
            reversalProgressScore: 0,
            extensionAtr: 0,
            pullbackDepthPct: 0,
            emaSlopePct: 0,
            emaSeparationPct: 0,
            adx14: 0,
            adxDelta5: 0,
            trendPersistencePct: 0,
            hasRsiOrMacdDivergence: false,
            hasLiquiditySweep: false,
            hasFailedBreakout: false,
            hasChochShift: false,
            hasBosShift: false,
            isOverextended: false,
            blocksNewContinuation: false,
            evidence: ["Insufficient closed candle history (<25 bars)"],
            summary: "Trend lifecycle initialized (insufficient history)."
        };
    }

    const current = closedCandles[evalIndex];
    const close = current.close;
    const curEma20 = ema20Series[evalIndex] ?? close;
    const curEma50 = ema50Series[evalIndex] ?? curEma20;
    const ema20Prev3 = ema20Series[Math.max(0, evalIndex - 3)] ?? curEma20;
    const ema20Slope3 = ema20Prev3 > 0 ? ((curEma20 - ema20Prev3) / ema20Prev3) * 100.0 : 0.0;
    const emaSeparationPct = close > 0 ? (Math.abs(curEma20 - curEma50) / close) * 100.0 : 0.0;

    const curAtr14 = Math.max(
        atrSeries[evalIndex] ?? (regimeReport.atrPct / 100.0) * close,
        close * 0.0005
    );
    const extensionAtr = (close - curEma20) / curAtr14;
    const absExtensionAtr = Math.abs(extensionAtr);

    const adx14 = adxSeries?.[evalIndex]?.adx ?? regimeReport.adx14;
    const adxPrev5 = adxSeries?.[Math.max(0, evalIndex - 5)]?.adx ?? adx14;
    const adxDelta5 = adx14 - adxPrev5;

    const rsi = rsiSeries[evalIndex] ?? 50.0;
    const curMacdHist = macdHistSeries[evalIndex] ?? 0.0;
    const macdHistPrev1 = macdHistSeries[Math.max(0, evalIndex - 1)] ?? curMacdHist;
    const macdHistPrev3 = macdHistSeries[Math.max(0, evalIndex - 3)] ?? curMacdHist;

    const volSma = volumeSma20[evalIndex] ?? current.volume;
    const volRatio = volSma > 0 ? current.volume / volSma : 1.0;

    const winStart = Math.max(0, evalIndex - 23);
    let winHigh = -Infinity;
    let winLow = Infinity;
    for (let i = winStart; i <= evalIndex; i++) {
        if (closedCandles[i].high > winHigh) winHigh = closedCandles[i].high;
        if (closedCandles[i].low < winLow) winLow = closedCandles[i].low;
    }

    const extState = marketStructure?.externalState ?? MarketStructureState.RANGING;
    const intState = marketStructure?.internalState ?? extState;

    let dominantBias: DirectionalBias = DirectionalBias.NEUTRAL;
    if (regimeReport.regime === MarketRegime8.STRONG_BULLISH_TREND) {
        dominantBias = DirectionalBias.BULLISH;
    } else if (regimeReport.regime === MarketRegime8.STRONG_BEARISH_TREND) {
        dominantBias = DirectionalBias.BEARISH;
    } else if (extState === MarketStructureState.UPTREND_HH_HL && curEma20 >= curEma50 * 0.996) {
        dominantBias = DirectionalBias.BULLISH;
    } else if (extState === MarketStructureState.DOWNTREND_LH_LL && curEma20 <= curEma50 * 1.004) {
        dominantBias = DirectionalBias.BEARISH;
    } else if (regimeReport.directionalBias !== "NEUTRAL") {
        dominantBias = regimeReport.directionalBias;
    } else if (curEma20 > curEma50 && regimeReport.ema50SlopePct > 0.0) {
        dominantBias = DirectionalBias.BULLISH;
    } else if (curEma20 < curEma50 && regimeReport.ema50SlopePct < 0.0) {
        dominantBias = DirectionalBias.BEARISH;
    }

    const pullbackDepthPct =
        dominantBias === DirectionalBias.BULLISH
            ? (winHigh > 0 ? Math.max(0.0, (winHigh - close) / winHigh) * 100.0 : 0.0)
            : dominantBias === DirectionalBias.BEARISH
            ? (winLow > 0 ? Math.max(0.0, (close - winLow) / winLow) * 100.0 : 0.0)
            : 0.0;

    const latestSweep = liquidity?.latestSweep ?? null;
    const sweep = latestSweep && latestSweep.confirmedByClose && latestSweep.sweepBarAge <= 5 ? latestSweep : null;
    const isStructuralOrSigSweep =
        sweep !== null && isStructuralOrSignificantSweepPool(String(sweep.poolType), sweep.wickDepthAtr);
    const bullSweep = isStructuralOrSigSweep && sweep!.isBullishReclaim;
    const bearSweep = isStructuralOrSigSweep && !sweep!.isBullishReclaim;
    const bullTrap = failedBreakout?.hasActiveBullTrap === true;
    const bearTrap = failedBreakout?.hasActiveBearTrap === true;

    const latestChoch = marketStructure?.latestChoch ?? null;
    const latestBos = marketStructure?.latestBos ?? null;
    const bosBull = latestBos !== null && latestBos.type === StructureBreakType.BOS_BULLISH && latestBos.ageBars <= 5;
    const bosBear = latestBos !== null && latestBos.type === StructureBreakType.BOS_BEARISH && latestBos.ageBars <= 5;
    const rawChochBull = latestChoch !== null && latestChoch.type === StructureBreakType.CHOCH_BULLISH && latestChoch.ageBars <= 6;
    const rawChochBear = latestChoch !== null && latestChoch.type === StructureBreakType.CHOCH_BEARISH && latestChoch.ageBars <= 6;
    const bearChochReclaimed = rawChochBear && latestChoch !== null && (
        (bosBull && latestBos !== null && latestBos.ageBars < latestChoch.ageBars) ||
            (bullSweep && sweep !== null && sweep.sweepBarAge < latestChoch.ageBars && close > curEma20 && curMacdHist > 0.0)
    );
    const bullChochReclaimed = rawChochBull && latestChoch !== null && (
        (bosBear && latestBos !== null && latestBos.ageBars < latestChoch.ageBars) ||
            (bearSweep && sweep !== null && sweep.sweepBarAge < latestChoch.ageBars && close < curEma20 && curMacdHist < 0.0)
    );
    const chochBull = rawChochBull && !bullChochReclaimed;
    const chochBear = rawChochBear && !bearChochReclaimed;

    const significantMacdThreshold = close * 0.00005;
    const bullMomentumFading =
        curMacdHist > significantMacdThreshold &&
        curMacdHist < macdHistPrev1 * 0.96 &&
        macdHistPrev1 <= macdHistPrev3;
    const bearMomentumFading =
        curMacdHist < -significantMacdThreshold &&
        curMacdHist > macdHistPrev1 * 0.96 &&
        macdHistPrev1 >= macdHistPrev3;

    const rsiPrev3 = rsiSeries[Math.max(0, evalIndex - 3)] ?? rsi;
    const bullDivPresent =
        rsiDivergence > 0 ||
        (dominantBias === DirectionalBias.BEARISH &&
            rsi <= 30.0 &&
            rsi > rsiPrev3 &&
            curMacdHist > macdHistPrev3 &&
            macdHistPrev3 < 0.0);
    const bearDivPresent =
        rsiDivergence < 0 ||
        (dominantBias === DirectionalBias.BULLISH &&
            rsi >= 72.0 &&
            rsi < rsiPrev3 &&
            curMacdHist < macdHistPrev3 &&
            macdHistPrev3 > 0.0);

    const macdClimaxFlipBull = curMacdHist > 0.0 && macdHistPrev3 < 0.0;
    const macdClimaxFlipBear = curMacdHist < 0.0 && macdHistPrev3 > 0.0;

    const acceleratingAlignedMomentum =
        (dominantBias === DirectionalBias.BULLISH &&
            curMacdHist > 0.0 &&
            curMacdHist >= macdHistPrev1 * 0.98 &&
            close > curEma20 &&
            !chochBear &&
            !bearSweep &&
            !bullTrap &&
            !bearDivPresent) ||
        (dominantBias === DirectionalBias.BEARISH &&
            curMacdHist < 0.0 &&
            curMacdHist <= macdHistPrev1 * 0.98 &&
            close < curEma20 &&
            !chochBull &&
            !bullSweep &&
            !bearTrap &&
            !bullDivPresent);

    const evidence: string[] = [];
    let exhaustionScore = 0;

    if (dominantBias === DirectionalBias.BULLISH) {
        if (extensionAtr >= 1.9) {
            exhaustionScore += 18;
            evidence.push(`Extended upside distance (+${extensionAtr.toFixed(2)}x ATR vs EMA20)`);
        } else if (extensionAtr >= 1.35) {
            exhaustionScore += 8;
        }
        if (rsi >= 72.0) {
            exhaustionScore += 14;
            evidence.push(`Overbought RSI ${rsi.toFixed(1)}`);
        } else if (rsi >= 66.0 && bearDivPresent) {
            exhaustionScore += 10;
        }
        if (bearDivPresent) {
            exhaustionScore += 18;
            evidence.push("Bearish RSI/MACD divergence present");
        }
        if (bullMomentumFading || macdClimaxFlipBear) {
            exhaustionScore += 12;
            evidence.push("Bullish momentum decelerating / rolling over");
        }
        if (adxDelta5 <= -2.5 && adx14 >= 20.0) {
            exhaustionScore += 10;
            evidence.push(`ADX rolling over (${adxDelta5 >= 0 ? "+" : ""}${adxDelta5.toFixed(1)} /5b)`);
        }
        const ema20Rate3 = ema20Slope3 / 3.0;
        const ema20Rate5 = regimeReport.ema20SlopePct / 5.0;
        if (ema20Rate5 > 0.015 && ema20Rate3 < ema20Rate5 * 0.55) {
            exhaustionScore += 8;
            evidence.push("EMA20 slope flattening");
        }
        if (emaSeparationPct >= 2.2) {
            exhaustionScore += 8;
            evidence.push(`Wide EMA20/50 stretch (${emaSeparationPct.toFixed(2)}%)`);
        }
        if (
            (volRatio >= 2.1 && Math.abs(current.close - current.open) < (current.high - current.low) * 0.45) ||
            (volRatio < 0.7 && close >= curEma20 && curMacdHist < macdHistPrev1)
        ) {
            exhaustionScore += 12;
            evidence.push(`Climax/drying volume exhaustion (${volRatio.toFixed(2)}x SMA20)`);
        }
        if (bearSweep || bullTrap) {
            exhaustionScore += 16;
            evidence.push(bearSweep ? "Confirmed BSL bearish liquidity sweep" : "Active failed upside breakout (bull trap)");
        }
        if (chochBear && latestChoch) {
            exhaustionScore += 20;
            evidence.push(`Bearish CHoCH (${latestChoch.ageBars}b ago)`);
        }
    } else if (dominantBias === DirectionalBias.BEARISH) {
        if (extensionAtr <= -1.9) {
            exhaustionScore += 18;
            evidence.push(`Extended downside distance (${extensionAtr.toFixed(2)}x ATR vs EMA20)`);
        } else if (extensionAtr <= -1.35) {
            exhaustionScore += 8;
        }
        if (rsi <= 28.0) {
            exhaustionScore += 14;
            evidence.push(`Oversold RSI ${rsi.toFixed(1)}`);
        } else if (rsi <= 34.0 && bullDivPresent) {
            exhaustionScore += 10;
        }
        if (bullDivPresent) {
            exhaustionScore += 18;
            evidence.push("Bullish RSI/MACD divergence present");
        }
        if (bearMomentumFading || macdClimaxFlipBull) {
            exhaustionScore += 12;
            evidence.push("Bearish downside momentum decelerating / lifting");
        }
        if (adxDelta5 <= -2.5 && adx14 >= 20.0) {
            exhaustionScore += 10;
            evidence.push(`ADX rolling over (${adxDelta5 >= 0 ? "+" : ""}${adxDelta5.toFixed(1)} /5b)`);
        }
        const ema20Rate3 = ema20Slope3 / 3.0;
        const ema20Rate5 = regimeReport.ema20SlopePct / 5.0;
        if (ema20Rate5 < -0.015 && ema20Rate3 > ema20Rate5 * 0.55) {
            exhaustionScore += 8;
            evidence.push("EMA20 downtrend slope flattening");
        }
        if (emaSeparationPct >= 2.2) {
            exhaustionScore += 8;
            evidence.push(`Wide EMA20/50 stretch (${emaSeparationPct.toFixed(2)}%)`);
        }
        if (
            (volRatio >= 2.1 && Math.abs(current.close - current.open) < (current.high - current.low) * 0.45) ||
            (volRatio < 0.7 && close <= curEma20 && curMacdHist > macdHistPrev1)
        ) {
            exhaustionScore += 12;
            evidence.push(`Selling climax/drying volume exhaustion (${volRatio.toFixed(2)}x SMA20)`);
        }
        if (bullSweep || bearTrap) {
            exhaustionScore += 16;
            evidence.push(bullSweep ? "Confirmed SSL bullish liquidity sweep" : "Active failed breakdown (bear trap)");
        }
        if (chochBull && latestChoch) {
            exhaustionScore += 20;
            evidence.push(`Bullish CHoCH (${latestChoch.ageBars}b ago)`);
        }
    } else {
        if (chochBull || bullSweep || bearTrap) {
            exhaustionScore += 24;
            evidence.push("Range-low reversal cluster (CHoCH/sweep/trap)");
        }
        if (chochBear || bearSweep || bullTrap) {
            exhaustionScore += 24;
            evidence.push("Range-high reversal cluster (CHoCH/sweep/trap)");
        }
    }

    const totalWindowRangeAtr = curAtr14 > 0.0 ? (winHigh - winLow) / curAtr14 : 0.0;
    const isLateStageTrend = totalWindowRangeAtr >= 3.2 || absExtensionAtr >= 1.6 || (adx14 >= 36.0 && adxDelta5 < 0.0);

    const freshBreakoutReset =
        !isLateStageTrend &&
        ((dominantBias === DirectionalBias.BULLISH &&
            close > curEma20 &&
            curMacdHist > 0.0 &&
            rsi < 78.0 &&
            (bosBull || (pullbackDepthPct >= 0.4 && pullbackDepthPct <= 3.5))) ||
            (dominantBias === DirectionalBias.BEARISH &&
                close < curEma20 &&
                curMacdHist < 0.0 &&
                rsi > 22.0 &&
                (bosBear || (pullbackDepthPct >= 0.4 && pullbackDepthPct <= 3.5)))) &&
        !chochBull &&
        !chochBear &&
        !bullSweep &&
        !bearSweep &&
        !bullTrap &&
        !bearTrap &&
        !bullDivPresent &&
        !bearDivPresent;

    const bullRevEngineScore = trendReversal?.bullishReversalScore ?? 0;
    const bearRevEngineScore = trendReversal?.bearishReversalScore ?? 0;
    const relevantEngineRevScore =
        dominantBias === DirectionalBias.BEARISH
            ? bullRevEngineScore
            : dominantBias === DirectionalBias.BULLISH
            ? bearRevEngineScore
            : Math.max(bullRevEngineScore, bearRevEngineScore);

    const blendedScore =
        acceleratingAlignedMomentum || freshBreakoutReset
            ? exhaustionScore
            : Math.max(exhaustionScore, Math.trunc(relevantEngineRevScore * 0.85));
    const cappedExhaustion = clampInt(blendedScore, 0, 100);

    let reversalDirection: ReversalDirection = trendReversal?.reversalDirection ?? ReversalDirection.NONE;
    if (
        dominantBias === DirectionalBias.BEARISH &&
        (bullRevEngineScore >= 25 || chochBull || bullSweep || bearTrap || cappedExhaustion >= 32)
    ) {
        reversalDirection = ReversalDirection.BULLISH_REVERSAL;
    } else if (
        dominantBias === DirectionalBias.BULLISH &&
        (bearRevEngineScore >= 25 || chochBear || bearSweep || bullTrap || cappedExhaustion >= 32)
    ) {
        reversalDirection = ReversalDirection.BEARISH_REVERSAL;
    } else if (bullRevEngineScore > bearRevEngineScore + 10 || chochBull) {
        reversalDirection = ReversalDirection.BULLISH_REVERSAL;
    } else if (bearRevEngineScore > bullRevEngineScore + 10 || chochBear) {
        reversalDirection = ReversalDirection.BEARISH_REVERSAL;
    }

    const reversalIsBull = reversalDirection === ReversalDirection.BULLISH_REVERSAL;
    const reversalIsBear = reversalDirection === ReversalDirection.BEARISH_REVERSAL;
    const hasCounterChoch = (reversalIsBull && chochBull) || (reversalIsBear && chochBear);
    const hasCounterBos = (reversalIsBull && bosBull) || (reversalIsBear && bosBear);
    const hasCounterSweep = (reversalIsBull && (bullSweep || bearTrap)) || (reversalIsBear && (bearSweep || bullTrap));
    const hasCounterDiv = (reversalIsBull && bullDivPresent) || (reversalIsBear && bearDivPresent);
    const momentumFlipOk =
        (reversalIsBull && curMacdHist > 0.0 && close > curEma20) ||
        (reversalIsBear && curMacdHist < 0.0 && close < curEma20);
    const structuralTriggerCount = [
        hasCounterChoch,
        hasCounterBos,
        hasCounterSweep,
        hasCounterDiv,
        momentumFlipOk
    ].filter(Boolean).length;

    const reversalProgressScore = clampInt(Math.max(relevantEngineRevScore, cappedExhaustion), 0, 100);

    const prevWasReversalWatch =
        previousReversalState !== null &&
        (previousReversalState.lifecycleStateName === "EARLY_WARNING" ||
            previousReversalState.lifecycleStateName === "REVERSAL_DEVELOPING" ||
            previousReversalState.lifecycleStateName === "REVERSAL_CONFIRMED");

    const dominantResumedBull =
        dominantBias === DirectionalBias.BULLISH &&
        close > curEma20 &&
        curEma20 > curEma50 &&
        curMacdHist > 0.0 &&
        !chochBear &&
        !bearSweep &&
        !bullTrap;
    const dominantResumedBear =
        dominantBias === DirectionalBias.BEARISH &&
        close < curEma20 &&
        curEma20 < curEma50 &&
        curMacdHist < 0.0 &&
        !chochBull &&
        !bullSweep &&
        !bearTrap;

    const failedReversal =
        prevWasReversalWatch &&
        trendReversal?.confirmedReversal !== true &&
        (dominantResumedBull || dominantResumedBear) &&
        structuralTriggerCount <= 1;

    const newTrendEstablished =
        (dominantBias === DirectionalBias.BEARISH &&
            intState === MarketStructureState.UPTREND_HH_HL &&
            bosBull &&
            close > curEma20 &&
            curMacdHist > 0.0) ||
        (dominantBias === DirectionalBias.BULLISH &&
            intState === MarketStructureState.DOWNTREND_LH_LL &&
            bosBear &&
            close < curEma20 &&
            curMacdHist < 0.0);

    const confirmedStructuralRev =
        !failedReversal &&
        !acceleratingAlignedMomentum &&
        !freshBreakoutReset &&
        ((hasCounterChoch &&
            (hasCounterSweep || hasCounterDiv || hasCounterBos || trendReversal?.confirmedReversal === true) &&
            reversalProgressScore >= 52) ||
            (hasCounterBos && hasCounterSweep && structuralTriggerCount >= 3) ||
            (trendReversal?.confirmedReversal === true && (hasCounterChoch || hasCounterBos)));

    const developingReversal =
        !failedReversal &&
        !acceleratingAlignedMomentum &&
        !freshBreakoutReset &&
        !confirmedStructuralRev &&
        (hasCounterChoch ||
            (hasCounterSweep && (hasCounterDiv || structuralTriggerCount >= 2)) ||
            (cappedExhaustion >= 50 && structuralTriggerCount >= 2));

    let reversalState: ReversalProgressionState = ReversalProgressionState.NONE;
    if (failedReversal) reversalState = ReversalProgressionState.FAILED_REVERSAL;
    else if (newTrendEstablished) reversalState = ReversalProgressionState.NEW_TREND_ESTABLISHED;
    else if (confirmedStructuralRev) reversalState = ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL;
    else if (developingReversal) reversalState = ReversalProgressionState.DEVELOPING_REVERSAL;
    else if (cappedExhaustion >= 32 && !freshBreakoutReset) reversalState = ReversalProgressionState.EARLY_EXHAUSTION_WARNING;

    const isEarlyTrend = (adx14 < 22.0 && absExtensionAtr < 1.2) || regimeReport.regime === MarketRegime8.TREND_TRANSITION;

    const isEarlyFormation =
        dominantBias !== DirectionalBias.NEUTRAL &&
        emaSeparationPct < 1.35 &&
        ((adx14 >= 11.0 && adx14 <= 23.5 && adxDelta5 >= -0.5) || (chochBull || chochBear || bullSweep || bearSweep || bosBull || bosBear) && absExtensionAtr < 1.1) &&
        absExtensionAtr < 1.1 &&
        cappedExhaustion < 24;

    const isEarlyExpansion =
        dominantBias !== DirectionalBias.NEUTRAL &&
        adx14 >= 20.0 &&
        adx14 <= 29.0 &&
        adxDelta5 >= 0.0 &&
        absExtensionAtr >= 0.4 &&
        absExtensionAtr <= 1.6 &&
        emaSeparationPct >= 0.4 &&
        emaSeparationPct <= 1.5 &&
        cappedExhaustion < 28;

    const hasStructuralOrTrapClue =
        hasCounterChoch ||
        hasCounterSweep ||
        hasCounterDiv ||
        (dominantBias === DirectionalBias.BULLISH && bullTrap) ||
        (dominantBias === DirectionalBias.BEARISH && bearTrap);
    const hasRealExhaustionClue =
        hasStructuralOrTrapClue ||
        (dominantBias === DirectionalBias.BULLISH && (bullMomentumFading || macdClimaxFlipBear)) ||
        (dominantBias === DirectionalBias.BEARISH && (bearMomentumFading || macdClimaxFlipBull));

    let stage: TrendLifecycleStage = TrendLifecycleStage.ACTIVE_TREND;
    if (
        reversalState === ReversalProgressionState.NEW_TREND_ESTABLISHED ||
        reversalState === ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL
    ) {
        stage = TrendLifecycleStage.REVERSAL_NEW_TREND;
    } else if (
        !acceleratingAlignedMomentum &&
        !freshBreakoutReset &&
        ((hasStructuralOrTrapClue && cappedExhaustion >= 48) || (hasRealExhaustionClue && cappedExhaustion >= 62))
    ) {
        stage = TrendLifecycleStage.TREND_EXHAUSTION;
    } else if (
        reversalState === ReversalProgressionState.DEVELOPING_REVERSAL ||
        cappedExhaustion >= 32 ||
        (regimeReport.dominantPersistencePct >= 78.0 && adx14 >= 26.0 && emaSeparationPct >= 1.2)
    ) {
        stage = TrendLifecycleStage.MATURE_TREND;
    } else if (isEarlyFormation) {
        stage = TrendLifecycleStage.EARLY_FORMATION;
    } else if (isEarlyExpansion) {
        stage = TrendLifecycleStage.EARLY_EXPANSION;
    } else if (isEarlyTrend || regimeReport.regime === MarketRegime8.TREND_TRANSITION) {
        stage = TrendLifecycleStage.EARLY_TREND;
    } else if (adx14 >= 28.0 && absExtensionAtr >= 1.2) {
        stage = TrendLifecycleStage.TREND_EXPANSION;
    }

    const isOverextended =
        absExtensionAtr >= 2.25 ||
        (dominantBias === DirectionalBias.BULLISH && rsi >= 75.0 && absExtensionAtr >= 1.65) ||
        (dominantBias === DirectionalBias.BEARISH && rsi <= 25.0 && absExtensionAtr >= 1.65);

    const blocksNewContinuation =
        (stage === TrendLifecycleStage.TREND_EXHAUSTION ||
            stage === TrendLifecycleStage.EXHAUSTED_TREND ||
            stage === TrendLifecycleStage.REVERSAL_CONFIRMED ||
            stage === TrendLifecycleStage.REVERSAL_NEW_TREND) &&
        !freshBreakoutReset &&
        !acceleratingAlignedMomentum;

    if (evidence.length === 0) {
        evidence.push(
            `${dominantBias} trend (${stage}) • ADX ${adx14.toFixed(1)} (${adxDelta5 >= 0 ? "+" : ""}${adxDelta5.toFixed(1)}) • Ext ${extensionAtr.toFixed(2)}x ATR`
        );
    }

    const summaryParts = [`${stage} (${dominantBias})`];
    if (reversalState !== ReversalProgressionState.NONE) {
        summaryParts.push(`${reversalState} [${reversalDirection}]`);
    }
    summaryParts.push(`Exhaustion ${cappedExhaustion}/100`);
    summaryParts.push(`Ext ${extensionAtr.toFixed(2)}x ATR`);

    return {
        stage,
        dominantTrendBias: dominantBias,
        reversalState,
        reversalDirection,
        exhaustionScore: cappedExhaustion,
        reversalProgressScore,
        extensionAtr,
        pullbackDepthPct,
        emaSlopePct: regimeReport.ema20SlopePct,
        emaSeparationPct,
        adx14,
        adxDelta5,
        trendPersistencePct: regimeReport.dominantPersistencePct,
        hasRsiOrMacdDivergence: bullDivPresent || bearDivPresent,
        hasLiquiditySweep: bullSweep || bearSweep,
        hasFailedBreakout: bullTrap || bearTrap,
        hasChochShift: chochBull || chochBear,
        hasBosShift: bosBull || bosBear,
        isOverextended,
        blocksNewContinuation,
        evidence,
        summary: summaryParts.join(" • ")
    };
}
