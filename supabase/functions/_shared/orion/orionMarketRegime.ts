/**
 * ORION Market Regime Classifier (12 regimes), 7-Stage Trend Lifecycle Engine,
 * and Multi-Factor Dual-Direction Exhaustion Detector.
 *
 * Eliminates the legacy 30-candle rolling range blindspot by anchoring lifecycle
 * displacement & swing counts to confirmed structural origins across the full
 * lookback window, while separating healthy momentum from true exhaustion.
 * Zero lookahead — strictly causal over supplied candles[0..N-1].
 */
import {
    type Candle,
    computeAdx,
    computeAtr,
    computeEma,
    computeMacd,
    computeRsi,
    detectSwingRsiDivergence
} from "../indicators.ts";
import type {
    OrionDirection,
    OrionExhaustionSignals,
    OrionLifecycleAssessment,
    OrionMarketRegime,
    OrionRegimeAssessment,
    OrionReversalRiskLevel,
    OrionSmcReport,
    OrionTrendLifecycleStage
} from "./orionTypes.ts";

function lastFinite(values: (number | null)[], fallback = 0): number {
    for (let i = values.length - 1; i >= 0; i--) {
        const v = values[i];
        if (v !== null && Number.isFinite(v)) return v;
    }
    return fallback;
}

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

function computeRollingVwap(candles: Candle[], lookback = 48): number {
    const slice = candles.slice(-Math.min(candles.length, lookback));
    let pv = 0;
    let v = 0;
    for (const c of slice) {
        const typical = (c.high + c.low + c.close) / 3;
        const vol = Math.max(0, c.volume || 0);
        pv += typical * vol;
        v += vol;
    }
    if (v > 0) return pv / v;
    return slice[slice.length - 1]?.close ?? 0;
}

function computeVolumeRatio(candles: Candle[], lookback = 20): number {
    if (candles.length < lookback + 1) return 1.0;
    const recent = candles[candles.length - 1].volume;
    const slice = candles.slice(candles.length - 1 - lookback, candles.length - 1);
    const avg = slice.reduce((acc, c) => acc + c.volume, 0) / Math.max(1, slice.length);
    return avg > 0 ? recent / avg : 1.0;
}

interface PivotExtremum {
    index: number;
    price: number;
    isHigh: boolean;
}

function findCausalPivots(candles: Candle[], radius = 3): PivotExtremum[] {
    const pivots: PivotExtremum[] = [];
    for (let i = radius; i < candles.length - radius; i++) {
        let isHigh = true;
        let isLow = true;
        for (let j = i - radius; j <= i + radius; j++) {
            if (j === i) continue;
            if (candles[j].high >= candles[i].high) isHigh = false;
            if (candles[j].low <= candles[i].low) isLow = false;
        }
        if (isHigh) pivots.push({ index: i, price: candles[i].high, isHigh: true });
        if (isLow) pivots.push({ index: i, price: candles[i].low, isHigh: false });
    }
    return pivots;
}

/**
 * Finds the structural trend origin across the full causal candle window
 * (fixing the legacy 30-candle rolling window reset bug).
 */
function findStructuralOrigin(
    candles: Candle[],
    bias: OrionDirection,
    atr: number
): { originPrice: number; originIndex: number; swingLegsCount: number; extremePrice: number } {
    const lookbackStart = Math.max(0, candles.length - 200);
    const slice = candles.slice(lookbackStart);
    const pivots = findCausalPivots(slice, 3);
    const last = slice[slice.length - 1];

    if (bias === "LONG") {
        const lows = pivots.filter((p) => !p.isHigh);
        const highs = pivots.filter((p) => p.isHigh);
        let originIdx = 0;
        let originPrice = slice[0]?.low ?? last.low;
        // Walk backwards from most recent HL chain while lows keep rising or holding within 0.5 ATR
        if (lows.length >= 2) {
            let cur = lows[lows.length - 1];
            for (let k = lows.length - 2; k >= 0; k--) {
                if (lows[k].price <= cur.price + atr * 0.35) {
                    cur = lows[k];
                } else {
                    break;
                }
            }
            originIdx = cur.index;
            originPrice = cur.price;
        } else {
            for (let i = 0; i < slice.length; i++) {
                if (slice[i].low < originPrice) {
                    originPrice = slice[i].low;
                    originIdx = i;
                }
            }
        }
        const legs = highs.filter((h) => h.index > originIdx).length;
        const extremePrice = Math.max(...slice.slice(originIdx).map((c) => c.high), last.high);
        return { originPrice, originIndex: lookbackStart + originIdx, swingLegsCount: Math.max(1, legs), extremePrice };
    }

    if (bias === "SHORT") {
        const highs = pivots.filter((p) => p.isHigh);
        const lows = pivots.filter((p) => !p.isHigh);
        let originIdx = 0;
        let originPrice = slice[0]?.high ?? last.high;
        if (highs.length >= 2) {
            let cur = highs[highs.length - 1];
            for (let k = highs.length - 2; k >= 0; k--) {
                if (highs[k].price >= cur.price - atr * 0.35) {
                    cur = highs[k];
                } else {
                    break;
                }
            }
            originIdx = cur.index;
            originPrice = cur.price;
        } else {
            for (let i = 0; i < slice.length; i++) {
                if (slice[i].high > originPrice) {
                    originPrice = slice[i].high;
                    originIdx = i;
                }
            }
        }
        const legs = lows.filter((l) => l.index > originIdx).length;
        const extremePrice = Math.min(...slice.slice(originIdx).map((c) => c.low), last.low);
        return { originPrice, originIndex: lookbackStart + originIdx, swingLegsCount: Math.max(1, legs), extremePrice };
    }

    const hi = Math.max(...slice.map((c) => c.high));
    const lo = Math.min(...slice.map((c) => c.low));
    return { originPrice: (hi + lo) / 2, originIndex: lookbackStart, swingLegsCount: 0, extremePrice: last.close };
}

function detectMacdHistogramDivergence(
    candles: Candle[],
    macdHist: (number | null)[],
    atr: number
): "BULLISH" | "BEARISH" | "NONE" {
    if (candles.length < 40 || macdHist.length !== candles.length) return "NONE";
    const pivots = findCausalPivots(candles, 3);
    const recentFloor = candles.length - 36;

    const highs = pivots.filter((p) => p.isHigh && macdHist[p.index] !== null);
    if (highs.length >= 2) {
        const recent = highs[highs.length - 1];
        const older = [...highs.slice(0, -1)].reverse().find((h) => recent.index - h.index >= 5);
        if (older && recent.index >= recentFloor) {
            const hRec = macdHist[recent.index]!;
            const hOld = macdHist[older.index]!;
            if (recent.price - older.price >= Math.max(atr * 0.25, older.price * 0.002) && hOld > 0 && hRec < hOld * 0.72) {
                return "BEARISH";
            }
        }
    }

    const lows = pivots.filter((p) => !p.isHigh && macdHist[p.index] !== null);
    if (lows.length >= 2) {
        const recent = lows[lows.length - 1];
        const older = [...lows.slice(0, -1)].reverse().find((l) => recent.index - l.index >= 5);
        if (older && recent.index >= recentFloor) {
            const hRec = macdHist[recent.index]!;
            const hOld = macdHist[older.index]!;
            if (older.price - recent.price >= Math.max(atr * 0.25, older.price * 0.002) && hOld < 0 && hRec > hOld * 0.72) {
                return "BULLISH";
            }
        }
    }
    return "NONE";
}

export function evaluateOrionExhaustion(params: {
    candles: Candle[];
    bias: OrionDirection;
    smc?: OrionSmcReport | null;
    fundingRate8h?: number | null;
}): OrionExhaustionSignals {
    const { candles, bias, smc, fundingRate8h } = params;
    const empty: OrionExhaustionSignals = {
        longExhaustionScore: 0,
        shortExhaustionScore: 0,
        activeDirectionExhaustionScore: 0,
        rsiDivergence: "NONE",
        macdHistDivergence: "NONE",
        momentumDecelerating: false,
        volumeClimaxExhaustion: false,
        volumeContractingOnExtreme: false,
        failedExtremeAttempt: "NONE",
        liquiditySweepAgainstTrend: false,
        repeatedSrRejections: 0,
        pressureDeltaBias: "BALANCED",
        oiCrowdingSignal: "NEUTRAL",
        triggerReasons: []
    };
    if (candles.length < 35) return empty;

    const closes = candles.map((c) => c.close);
    const atrArr = computeAtr(candles, 14);
    const rsiArr = computeRsi(closes, 14);
    const { macdHist } = computeMacd(closes, 12, 26, 9);
    const ema20 = computeEma(closes, 20);

    const lastIdx = candles.length - 1;
    const last = candles[lastIdx];
    const atr = Math.max(last.close * 0.001, lastFinite(atrArr, last.close * 0.01));
    const e20 = lastFinite(ema20, last.close);
    const rsi = lastFinite(rsiArr, 50);
    const volRatio = computeVolumeRatio(candles, 20);

    const rsiDiv = detectSwingRsiDivergence(candles, rsiArr, atrArr);
    const macdDiv = detectMacdHistogramDivergence(candles, macdHist, atr);

    // Rate of change / MACD histogram deceleration check
    const histTail = macdHist.slice(-5).filter((x): x is number => x !== null);
    const histShrinkingBull = histTail.length >= 3 && histTail[histTail.length - 1] > 0 &&
        Math.abs(histTail[histTail.length - 1]) < Math.abs(histTail[histTail.length - 2]) &&
        Math.abs(histTail[histTail.length - 2]) < Math.abs(histTail[histTail.length - 3]);
    const histShrinkingBear = histTail.length >= 3 && histTail[histTail.length - 1] < 0 &&
        Math.abs(histTail[histTail.length - 1]) < Math.abs(histTail[histTail.length - 2]) &&
        Math.abs(histTail[histTail.length - 2]) < Math.abs(histTail[histTail.length - 3]);

    const rocRecent = Math.abs(candles[lastIdx].close - candles[Math.max(0, lastIdx - 4)].close);
    const rocPrior = Math.abs(candles[Math.max(0, lastIdx - 4)].close - candles[Math.max(0, lastIdx - 9)].close);
    const speedDecel = rocPrior > atr * 1.2 && rocRecent < rocPrior * 0.52;

    // Candle buying/selling pressure delta over last 4 bars
    let netDeltaScore = 0;
    const tail4 = candles.slice(-4);
    for (const c of tail4) {
        const range = Math.max(1e-9, c.high - c.low);
        const buyPress = (c.close - c.low) / range;
        const sellPress = (c.high - c.close) / range;
        netDeltaScore += (buyPress - sellPress) * (c.volume > 0 ? Math.min(3, c.volume / Math.max(1, last.volume)) : 1);
    }
    const avgTailVol = tail4.reduce((a, c) => a + c.volume, 0) / Math.max(1, tail4.length);
    const pressureDeltaBias: OrionExhaustionSignals["pressureDeltaBias"] =
        netDeltaScore >= 1.1 ? "BUYING_ABSORPTION" : netDeltaScore <= -1.1 ? "SELLING_ABSORPTION" : "BALANCED";

    // Prior 20-bar range checks for failed breakout/breakdown & repeated S/R rejections
    const prior20 = candles.slice(-23, -3);
    const priorHi = prior20.length > 0 ? Math.max(...prior20.map((c) => c.high)) : last.high;
    const priorLo = prior20.length > 0 ? Math.min(...prior20.map((c) => c.low)) : last.low;
    const recent3 = candles.slice(-3);

    const failedBreakout = recent3.some((c) => c.high > priorHi && c.close < priorHi) ||
        smc?.recentSweep === "BSL_SWEPT";
    const failedBreakdown = recent3.some((c) => c.low < priorLo && c.close > priorLo) ||
        smc?.recentSweep === "SSL_SWEPT";
    const failedExtremeAttempt: OrionExhaustionSignals["failedExtremeAttempt"] =
        failedBreakout && !failedBreakdown ? "FAILED_BREAKOUT" :
        failedBreakdown && !failedBreakout ? "FAILED_BREAKDOWN" :
        failedBreakout ? "FAILED_BREAKOUT" : "NONE";

    // Count rejection wicks near upper or lower extremes in last 10 candles
    const recent10 = candles.slice(-10);
    const upperBand = Math.max(...recent10.map((c) => c.high)) - atr * 0.45;
    const lowerBand = Math.min(...recent10.map((c) => c.low)) + atr * 0.45;
    let upperRejections = 0;
    let lowerRejections = 0;
    for (const c of recent10) {
        const range = Math.max(1e-9, c.high - c.low);
        const upperWick = c.high - Math.max(c.open, c.close);
        const lowerWick = Math.min(c.open, c.close) - c.low;
        if (c.high >= upperBand && upperWick / range >= 0.42 && c.close < upperBand) upperRejections++;
        if (c.low <= lowerBand && lowerWick / range >= 0.42 && c.close > lowerBand) lowerRejections++;
    }

    // Climax bar detection (spike volume + exhaustion wick or small net body)
    const lastRange = Math.max(1e-9, last.high - last.low);
    const lastBody = Math.abs(last.close - last.open);
    const lastUpperWick = last.high - Math.max(last.open, last.close);
    const lastLowerWick = Math.min(last.open, last.close) - last.low;
    const climaxBullTop = volRatio >= 1.65 && (lastUpperWick / lastRange >= 0.44 || (lastBody / lastRange <= 0.28 && last.high >= priorHi));
    const climaxBearBottom = volRatio >= 1.65 && (lastLowerWick / lastRange >= 0.44 || (lastBody / lastRange <= 0.28 && last.low <= priorLo));

    // Contracting volume while making new price push
    const priorAvgVol = candles.slice(-20, -4).reduce((a, c) => a + c.volume, 0) / 16;
    const volumeContractingOnExtreme = priorAvgVol > 0 && avgTailVol < priorAvgVol * 0.82 &&
        (last.close >= priorHi * 0.998 || last.close <= priorLo * 1.002);

    const extAtrSigned = (last.close - e20) / atr;
    const fund = Number(fundingRate8h ?? 0) || 0;
    const oiCrowdingSignal: OrionExhaustionSignals["oiCrowdingSignal"] =
        fund >= 0.0006 && extAtrSigned > 1.2 ? "LONG_FLUSH_RISK" :
        fund <= -0.0006 && extAtrSigned < -1.2 ? "SHORT_SQUEEZE_RISK" : "NEUTRAL";

    // Compute LONG (bullish trend top) exhaustion score (0..100)
    let longScore = 0;
    const longReasons: string[] = [];
    if (rsiDiv === "BEARISH") { longScore += 26; longReasons.push("Bearish pivot RSI divergence"); }
    if (macdDiv === "BEARISH") { longScore += 24; longReasons.push("Bearish MACD histogram divergence"); }
    if (histShrinkingBull || speedDecel) { longScore += 14; longReasons.push("Upward momentum decelerating"); }
    if (failedBreakout) { longScore += 20; longReasons.push("Failed breakout / BSL sweep rejection"); }
    if (climaxBullTop) { longScore += 18; longReasons.push("Climax volume absorption at highs"); }
    if (upperRejections >= 2) { longScore += 14; longReasons.push(`Repeated resistance rejections (${upperRejections}x)`); }
    if (pressureDeltaBias === "SELLING_ABSORPTION" && extAtrSigned > 0.8) { longScore += 12; longReasons.push("Selling pressure absorbing highs"); }
    if (volumeContractingOnExtreme && extAtrSigned > 1.3) { longScore += 10; longReasons.push("Volume waning on high extension"); }
    if (extAtrSigned >= 2.2) { longScore += 12; longReasons.push(`Extended +${extAtrSigned.toFixed(1)} ATR above EMA20`); }
    if (oiCrowdingSignal === "LONG_FLUSH_RISK") { longScore += 8; longReasons.push("Crowded long funding"); }
    // Crucial guardrail: RSI > 70 alone without supporting exhaustion cues stays below warning
    if (rsi >= 75 && longScore >= 14) { longScore += 8; }

    // Compute SHORT (bearish trend bottom) exhaustion score (0..100)
    let shortScore = 0;
    const shortReasons: string[] = [];
    if (rsiDiv === "BULLISH") { shortScore += 26; shortReasons.push("Bullish pivot RSI divergence"); }
    if (macdDiv === "BULLISH") { shortScore += 24; shortReasons.push("Bullish MACD histogram divergence"); }
    if (histShrinkingBear || speedDecel) { shortScore += 14; shortReasons.push("Downward momentum decelerating"); }
    if (failedBreakdown) { shortScore += 20; shortReasons.push("Failed breakdown / SSL sweep reclaim"); }
    if (climaxBearBottom) { shortScore += 18; shortReasons.push("Selling climax absorption at lows"); }
    if (lowerRejections >= 2) { shortScore += 14; shortReasons.push(`Repeated support rejections (${lowerRejections}x)`); }
    if (pressureDeltaBias === "BUYING_ABSORPTION" && extAtrSigned < -0.8) { shortScore += 12; shortReasons.push("Buying absorption at lows"); }
    if (volumeContractingOnExtreme && extAtrSigned < -1.3) { shortScore += 10; shortReasons.push("Sell volume waning at lows"); }
    if (extAtrSigned <= -2.2) { shortScore += 12; shortReasons.push(`Extended ${extAtrSigned.toFixed(1)} ATR below EMA20`); }
    if (oiCrowdingSignal === "SHORT_SQUEEZE_RISK") { shortScore += 8; shortReasons.push("Crowded short funding"); }
    if (rsi <= 25 && shortScore >= 14) { shortScore += 8; }

    longScore = clamp(Math.round(longScore), 0, 100);
    shortScore = clamp(Math.round(shortScore), 0, 100);

    const activeDirectionExhaustionScore =
        bias === "LONG" ? longScore :
        bias === "SHORT" ? shortScore :
        Math.max(longScore, shortScore);

    const triggerReasons = bias === "LONG" ? longReasons : bias === "SHORT" ? shortReasons : [...longReasons, ...shortReasons];

    return {
        longExhaustionScore: longScore,
        shortExhaustionScore: shortScore,
        activeDirectionExhaustionScore,
        rsiDivergence: rsiDiv,
        macdHistDivergence: macdDiv,
        momentumDecelerating: (bias === "LONG" ? histShrinkingBull : bias === "SHORT" ? histShrinkingBear : (histShrinkingBull || histShrinkingBear)) || speedDecel,
        volumeClimaxExhaustion: bias === "LONG" ? climaxBullTop : bias === "SHORT" ? climaxBearBottom : (climaxBullTop || climaxBearBottom),
        volumeContractingOnExtreme,
        failedExtremeAttempt,
        liquiditySweepAgainstTrend: (bias === "LONG" && smc?.recentSweep === "BSL_SWEPT") || (bias === "SHORT" && smc?.recentSweep === "SSL_SWEPT"),
        repeatedSrRejections: bias === "LONG" ? upperRejections : bias === "SHORT" ? lowerRejections : Math.max(upperRejections, lowerRejections),
        pressureDeltaBias,
        oiCrowdingSignal,
        triggerReasons: [...new Set(triggerReasons)]
    };
}

export function classifyOrionMarketRegime(candles: Candle[]): OrionRegimeAssessment {
    if (candles.length < 30) {
        return {
            regime: "SIDEWAYS",
            directionalBias: "NEUTRAL",
            volatilityPct: 0,
            adx14: 0,
            emaSlopePct: 0,
            rangeWidthPct: 0,
            confidence: 20,
            summary: "Insufficient candles for full regime classification"
        };
    }

    const closes = candles.map((c) => c.close);
    const ema20 = computeEma(closes, 20);
    const ema50 = computeEma(closes, 50);
    const atr14 = computeAtr(candles, 14);
    const adxArr = computeAdx(candles, 14);

    const lastIdx = candles.length - 1;
    const price = closes[lastIdx];
    const e20 = lastFinite(ema20, price);
    const e20Prev = lastFinite(ema20.slice(0, Math.max(1, lastIdx - 4)), e20);
    const e50 = lastFinite(ema50, e20);
    const atr = lastFinite(atr14, price * 0.01);
    const adxPoint = [...adxArr].reverse().find((p) => p !== null) ?? null;
    const adx = adxPoint?.adx ?? 18;
    const plusDi = adxPoint?.plusDi ?? 20;
    const minusDi = adxPoint?.minusDi ?? 20;

    const volatilityPct = price > 0 ? (atr / price) * 100 : 0;
    const emaSlopePct = e20Prev > 0 ? ((e20 - e20Prev) / e20Prev) * 100 : 0;
    const emaSepPct = e50 > 0 ? ((e20 - e50) / e50) * 100 : 0;

    const lookback20 = candles.slice(-20);
    const hi20 = Math.max(...lookback20.map((c) => c.high));
    const lo20 = Math.min(...lookback20.map((c) => c.low));
    const rangeWidthPct = price > 0 ? ((hi20 - lo20) / price) * 100 : 0;

    const priorLookback = candles.slice(-40, -10);
    const priorHi = priorLookback.length > 0 ? Math.max(...priorLookback.map((c) => c.high)) : hi20;
    const priorLo = priorLookback.length > 0 ? Math.min(...priorLookback.map((c) => c.low)) : lo20;
    const priorWidthPct = price > 0 ? ((priorHi - priorLo) / price) * 100 : rangeWidthPct;

    const volRatio = computeVolumeRatio(candles, 20);

    let directionalBias: OrionDirection = "NEUTRAL";
    if (e20 > e50 && plusDi >= minusDi) directionalBias = "LONG";
    else if (e20 < e50 && minusDi >= plusDi) directionalBias = "SHORT";
    else if (emaSlopePct > 0.25) directionalBias = "LONG";
    else if (emaSlopePct < -0.25) directionalBias = "SHORT";

    const exhaustion = evaluateOrionExhaustion({ candles, bias: directionalBias });

    const bullSlopeStrong = emaSlopePct > 0.52;
    const bearSlopeStrong = emaSlopePct < -0.52;

    let regime: OrionMarketRegime;
    let confidence = 65;

    if (volatilityPct >= 4.2) {
        regime = "VOLATILE";
        confidence = 78;
    } else if (
        (directionalBias === "LONG" && exhaustion.longExhaustionScore >= 58) ||
        (directionalBias === "SHORT" && exhaustion.shortExhaustionScore >= 58)
    ) {
        regime = "TREND_EXHAUSTION";
        confidence = clamp(68 + Math.round(exhaustion.activeDirectionExhaustionScore * 0.25), 72, 92);
    } else if (
        (e20 > e50 && price < e20 && emaSlopePct < -0.15 && minusDi > plusDi) ||
        (e20 < e50 && price > e20 && emaSlopePct > 0.15 && plusDi > minusDi)
    ) {
        regime = "EARLY_REVERSAL";
        confidence = 72;
    } else if (priorWidthPct > 0 && rangeWidthPct > priorWidthPct * 1.45 && volRatio >= 1.25) {
        regime = "RANGE_EXPANSION";
        confidence = 76;
    } else if (volatilityPct <= 0.65 && adx < 18) {
        regime = "LOW_VOLATILITY";
        confidence = 74;
    } else if (adx >= 25 && directionalBias === "LONG" && (bullSlopeStrong || emaSepPct > 0.4)) {
        regime = "STRONG_BULLISH_TREND";
        confidence = clamp(Math.round(68 + adx * 0.55), 70, 94);
    } else if (adx >= 25 && directionalBias === "SHORT" && (bearSlopeStrong || emaSepPct < -0.4)) {
        regime = "STRONG_BEARISH_TREND";
        confidence = clamp(Math.round(68 + adx * 0.55), 70, 94);
    } else if (adx < 20 && rangeWidthPct <= 5.5 && volRatio >= 1.15) {
        const earlierPrice = candles[Math.max(0, lastIdx - 35)].close;
        const priorDrop = earlierPrice > price * 1.03;
        const priorRally = price > earlierPrice * 1.03;
        if (priorDrop && price >= lo20 + (hi20 - lo20) * 0.45) {
            regime = "ACCUMULATION";
            confidence = 67;
        } else if (priorRally && price <= lo20 + (hi20 - lo20) * 0.55) {
            regime = "DISTRIBUTION";
            confidence = 67;
        } else {
            regime = "SIDEWAYS";
            confidence = 64;
        }
    } else if (adx >= 18 && directionalBias === "LONG") {
        regime = "WEAK_BULLISH_TREND";
        confidence = 66;
    } else if (adx >= 18 && directionalBias === "SHORT") {
        regime = "WEAK_BEARISH_TREND";
        confidence = 66;
    } else {
        regime = "SIDEWAYS";
        confidence = 62;
    }

    return {
        regime,
        directionalBias,
        volatilityPct: Math.round(volatilityPct * 100) / 100,
        adx14: Math.round(adx * 10) / 10,
        emaSlopePct: Math.round(emaSlopePct * 100) / 100,
        rangeWidthPct: Math.round(rangeWidthPct * 100) / 100,
        confidence,
        summary: `${regime} (${directionalBias}) • ADX ${adx.toFixed(1)} • ATR ${volatilityPct.toFixed(2)}% • Exhaustion ${exhaustion.activeDirectionExhaustionScore}/100`
    };
}

export function classifyOrionTrendLifecycle(
    candles: Candle[],
    regime: OrionRegimeAssessment,
    hasStructuralShift: boolean,
    options: {
        smc?: OrionSmcReport | null;
        fundingRate8h?: number | null;
        hasConfirmedOppositeBreak?: boolean;
    } = {}
): OrionLifecycleAssessment {
    const emptyExhaustion = evaluateOrionExhaustion({
        candles,
        bias: regime.directionalBias,
        smc: options.smc,
        fundingRate8h: options.fundingRate8h
    });

    if (candles.length < 30) {
        return {
            stage: "TREND_FORMATION",
            extensionAtr: 0,
            extensionFromVwapAtr: 0,
            moveConsumedPct: 0,
            impulseDisplacementAtr: 0,
            swingLegsCount: 0,
            momentumSlope: 0,
            hasExhaustionDivergence: false,
            hasStructuralShift,
            exhaustion: emptyExhaustion,
            reversalRisk: "MODERATE",
            blocksContinuation: false,
            summary: "Insufficient candles for full trend lifecycle assessment"
        };
    }

    const closes = candles.map((c) => c.close);
    const ema20 = computeEma(closes, 20);
    const ema50 = computeEma(closes, 50);
    const atrArr = computeAtr(candles, 14);
    const rsiArr = computeRsi(closes, 14);
    const lastIdx = candles.length - 1;
    const price = closes[lastIdx];
    const e20 = lastFinite(ema20, price);
    const e50 = lastFinite(ema50, e20);
    const atr = Math.max(price * 0.001, lastFinite(atrArr, price * 0.01));
    const vwap = computeRollingVwap(candles, 48);
    const rsi = lastFinite(rsiArr, 50);
    const rsiPrev = lastFinite(rsiArr.slice(0, Math.max(1, lastIdx - 3)), rsi);
    const momentumSlope = Math.round((rsi - rsiPrev) * 10) / 10;

    const extensionAtr = Math.round((Math.abs(price - e20) / atr) * 100) / 100;
    const extensionFromVwapAtr = Math.round((Math.abs(price - vwap) / atr) * 100) / 100;

    // Anchor lifecycle consumption on TRUE structural origin across full causal history
    const origin = findStructuralOrigin(candles, regime.directionalBias, atr);
    const impulseDisplacementAtr = Math.round((Math.abs(price - origin.originPrice) / atr) * 100) / 100;

    // Combine structural range traversal + ATR-normalized leg maturity + recent extreme pressure
    const fullWindow = candles.slice(-120);
    const fullHi = Math.max(...fullWindow.map((c) => c.high));
    const fullLo = Math.min(...fullWindow.map((c) => c.low));
    const fullSpan = Math.max(atr * 4.0, fullHi - fullLo);

    const originSpanPos = regime.directionalBias === "LONG"
        ? clamp(((price - origin.originPrice) / Math.max(atr * 5.0, origin.extremePrice - origin.originPrice)) * 100, 0, 100)
        : regime.directionalBias === "SHORT"
            ? clamp(((origin.originPrice - price) / Math.max(atr * 5.0, origin.originPrice - origin.extremePrice)) * 100, 0, 100)
            : 50;

    const windowSpanPos = regime.directionalBias === "LONG"
        ? clamp(((price - fullLo) / fullSpan) * 100, 0, 100)
        : regime.directionalBias === "SHORT"
            ? clamp(((fullHi - price) / fullSpan) * 100, 0, 100)
            : 50;

    const atrDurationMaturity = clamp((impulseDisplacementAtr / 7.5) * 100, 0, 100);
    const moveConsumedPct = regime.directionalBias === "NEUTRAL"
        ? 50
        : Math.round(clamp(originSpanPos * 0.45 + windowSpanPos * 0.30 + atrDurationMaturity * 0.25, 0, 100));

    const exh = emptyExhaustion;
    const hasExhaustionDivergence =
        (regime.directionalBias === "LONG" && (exh.rsiDivergence === "BEARISH" || exh.macdHistDivergence === "BEARISH")) ||
        (regime.directionalBias === "SHORT" && (exh.rsiDivergence === "BULLISH" || exh.macdHistDivergence === "BULLISH"));

    const emaSpreadPct = e50 > 0 ? Math.abs((e20 - e50) / e50) * 100 : 0;
    const recentBars = candles.slice(-16);
    const alignedBars = recentBars.filter((c) =>
        regime.directionalBias === "LONG" ? c.close > c.open : c.close < c.open
    ).length;

    const confirmedReversal = Boolean(options.hasConfirmedOppositeBreak) &&
        (hasStructuralShift || regime.regime === "EARLY_REVERSAL") &&
        (exh.activeDirectionExhaustionScore >= 42 || hasExhaustionDivergence);

    let stage: OrionTrendLifecycleStage;
    let reversalRisk: OrionReversalRiskLevel;
    let blocksContinuation = false;

    if (confirmedReversal) {
        stage = "CONFIRMED_REVERSAL";
        reversalRisk = "CRITICAL";
        blocksContinuation = true;
    } else if (regime.regime === "EARLY_REVERSAL" || hasStructuralShift) {
        stage = "REVERSAL_TRANSITION";
        reversalRisk = (exh.activeDirectionExhaustionScore >= 55 || hasExhaustionDivergence) ? "CRITICAL" : "HIGH";
        blocksContinuation = true;
    } else if (
        regime.regime === "TREND_EXHAUSTION" ||
        exh.activeDirectionExhaustionScore >= 56 ||
        (hasExhaustionDivergence && (moveConsumedPct >= 60 || extensionAtr >= 1.45)) ||
        (extensionAtr >= 2.65 && (exh.momentumDecelerating || exh.activeDirectionExhaustionScore >= 36))
    ) {
        stage = "TREND_EXHAUSTION";
        reversalRisk = (exh.activeDirectionExhaustionScore >= 72 || (hasExhaustionDivergence && extensionAtr >= 1.9))
            ? "CRITICAL"
            : "HIGH";
        blocksContinuation = true;
    } else if (
        moveConsumedPct >= 72 ||
        origin.swingLegsCount >= 4 ||
        impulseDisplacementAtr >= 5.8 ||
        extensionAtr >= 1.85 ||
        (exh.activeDirectionExhaustionScore >= 40 && moveConsumedPct >= 58)
    ) {
        stage = "MATURE_TREND";
        reversalRisk = exh.activeDirectionExhaustionScore >= 45 ? "HIGH" : "MODERATE";
        blocksContinuation = exh.activeDirectionExhaustionScore >= 48;
    } else if (
        emaSpreadPct <= 0.35 &&
        regime.adx14 <= 22 &&
        moveConsumedPct <= 35 &&
        origin.swingLegsCount <= 1
    ) {
        stage = "TREND_FORMATION";
        reversalRisk = "LOW";
        blocksContinuation = false;
    } else if (moveConsumedPct <= 52 && origin.swingLegsCount <= 2 && exh.activeDirectionExhaustionScore < 35) {
        stage = "EARLY_TREND";
        reversalRisk = "LOW";
        blocksContinuation = false;
    } else {
        stage = "DEVELOPING_TREND";
        reversalRisk = exh.activeDirectionExhaustionScore >= 35 ? "MODERATE" : "LOW";
        blocksContinuation = false;
    }

    // Extra maturity context if strong consecutive bars stretched far without pullback
    if (stage === "DEVELOPING_TREND" && alignedBars >= 12 && extensionAtr >= 1.65) {
        stage = "MATURE_TREND";
        reversalRisk = "MODERATE";
    }

    return {
        stage,
        extensionAtr,
        extensionFromVwapAtr,
        moveConsumedPct,
        impulseDisplacementAtr,
        swingLegsCount: origin.swingLegsCount,
        momentumSlope,
        hasExhaustionDivergence,
        hasStructuralShift,
        exhaustion: exh,
        reversalRisk,
        blocksContinuation,
        summary: `${stage} • Origin ${impulseDisplacementAtr.toFixed(1)} ATR (${origin.swingLegsCount} legs) • Move ${moveConsumedPct}% • Exh ${exh.activeDirectionExhaustionScore}/100 • RevRisk ${reversalRisk}`
    };
}
