/**
 * ORION Market Regime Classifier (12 regimes) & Trend Lifecycle Engine (5 stages).
 * Reuses existing pure indicator functions read-only without touching ATLAS.
 */
import {
    type Candle,
    computeAdx,
    computeAtr,
    computeEma,
    computeRsi
} from "../indicators.ts";
import type {
    OrionDirection,
    OrionLifecycleAssessment,
    OrionMarketRegime,
    OrionRegimeAssessment,
    OrionReversalRiskLevel,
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

function computeVolumeRatio(candles: Candle[], lookback = 20): number {
    if (candles.length < lookback + 1) return 1.0;
    const recent = candles[candles.length - 1].volume;
    const slice = candles.slice(candles.length - 1 - lookback, candles.length - 1);
    const avg = slice.reduce((acc, c) => acc + c.volume, 0) / Math.max(1, slice.length);
    return avg > 0 ? recent / avg : 1.0;
}

function detectRsiDivergence(candles: Candle[], rsiValues: (number | null)[]): "BULLISH" | "BEARISH" | "NONE" {
    if (candles.length < 30) return "NONE";
    const end = candles.length - 1;
    const half = end - 14;
    let firstHigh = -Infinity, firstHighRsi = 0;
    let secondHigh = -Infinity, secondHighRsi = 0;
    let firstLow = Infinity, firstLowRsi = 100;
    let secondLow = Infinity, secondLowRsi = 100;

    for (let i = Math.max(0, end - 28); i < half; i++) {
        const r = rsiValues[i];
        if (r === null) continue;
        if (candles[i].high > firstHigh) { firstHigh = candles[i].high; firstHighRsi = r; }
        if (candles[i].low < firstLow) { firstLow = candles[i].low; firstLowRsi = r; }
    }
    for (let i = half; i <= end; i++) {
        const r = rsiValues[i];
        if (r === null) continue;
        if (candles[i].high > secondHigh) { secondHigh = candles[i].high; secondHighRsi = r; }
        if (candles[i].low < secondLow) { secondLow = candles[i].low; secondLowRsi = r; }
    }

    if (secondHigh > firstHigh * 1.001 && secondHighRsi < firstHighRsi - 4.0 && firstHighRsi >= 58) {
        return "BEARISH";
    }
    if (secondLow < firstLow * 0.999 && secondLowRsi > firstLowRsi + 4.0 && firstLowRsi <= 42) {
        return "BULLISH";
    }
    return "NONE";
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
    const rsiArr = computeRsi(closes, 14);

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
    const rsi = lastFinite(rsiArr, 50);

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
    const div = detectRsiDivergence(candles, rsiArr);

    let directionalBias: OrionDirection = "NEUTRAL";
    if (e20 > e50 && plusDi >= minusDi) directionalBias = "LONG";
    else if (e20 < e50 && minusDi >= plusDi) directionalBias = "SHORT";
    else if (emaSlopePct > 0.25) directionalBias = "LONG";
    else if (emaSlopePct < -0.25) directionalBias = "SHORT";

    const bullSlopeStrong = emaSlopePct > 0.55;
    const bearSlopeStrong = emaSlopePct < -0.55;

    let regime: OrionMarketRegime;
    let confidence = 65;

    // 1. Extreme volatility override
    if (volatilityPct >= 4.2) {
        regime = "VOLATILE";
        confidence = 78;
    }
    // 2. Trend exhaustion with RSI divergence or extreme extension + fading slope
    else if (
        (directionalBias === "LONG" && (div === "BEARISH" || (rsi >= 75 && emaSlopePct < 0.35))) ||
        (directionalBias === "SHORT" && (div === "BULLISH" || (rsi <= 25 && emaSlopePct > -0.35)))
    ) {
        regime = "TREND_EXHAUSTION";
        confidence = 74;
    }
    // 3. Early reversal: price crossed EMA20 opposite to EMA50 with momentum shift
    else if (
        (e20 > e50 && price < e20 && emaSlopePct < -0.15 && minusDi > plusDi) ||
        (e20 < e50 && price > e20 && emaSlopePct > 0.15 && plusDi > minusDi)
    ) {
        regime = "EARLY_REVERSAL";
        confidence = 70;
    }
    // 4. Range expansion (breaking out of tight prior range with rising volume)
    else if (priorWidthPct > 0 && rangeWidthPct > priorWidthPct * 1.45 && volRatio >= 1.25) {
        regime = "RANGE_EXPANSION";
        confidence = 76;
    }
    // 5. Low volatility compression
    else if (volatilityPct <= 0.65 && adx < 18) {
        regime = "LOW_VOLATILITY";
        confidence = 74;
    }
    // 6. Strong trends
    else if (adx >= 25 && directionalBias === "LONG" && (bullSlopeStrong || emaSepPct > 0.4)) {
        regime = "STRONG_BULLISH_TREND";
        confidence = clamp(Math.round(68 + adx * 0.55), 70, 94);
    } else if (adx >= 25 && directionalBias === "SHORT" && (bearSlopeStrong || emaSepPct < -0.4)) {
        regime = "STRONG_BEARISH_TREND";
        confidence = clamp(Math.round(68 + adx * 0.55), 70, 94);
    }
    // 7. Accumulation / Distribution (tight range after sustained move + volume behavior)
    else if (adx < 20 && rangeWidthPct <= 5.5 && volRatio >= 1.15) {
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
    }
    // 8. Weak trends
    else if (adx >= 18 && directionalBias === "LONG") {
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
        summary: `${regime} (${directionalBias}) • ADX ${adx.toFixed(1)} • ATR ${volatilityPct.toFixed(2)}% • Slope ${emaSlopePct.toFixed(2)}%`
    };
}

export function classifyOrionTrendLifecycle(
    candles: Candle[],
    regime: OrionRegimeAssessment,
    hasStructuralShift: boolean
): OrionLifecycleAssessment {
    if (candles.length < 30) {
        return {
            stage: "DEVELOPING_TREND",
            extensionAtr: 0,
            moveConsumedPct: 0,
            momentumSlope: 0,
            hasExhaustionDivergence: false,
            hasStructuralShift,
            reversalRisk: "MODERATE",
            blocksContinuation: false,
            summary: "Insufficient candles for trend lifecycle assessment"
        };
    }

    const closes = candles.map((c) => c.close);
    const ema20 = computeEma(closes, 20);
    const atrArr = computeAtr(candles, 14);
    const rsiArr = computeRsi(closes, 14);
    const lastIdx = candles.length - 1;
    const price = closes[lastIdx];
    const e20 = lastFinite(ema20, price);
    const atr = Math.max(price * 0.001, lastFinite(atrArr, price * 0.01));
    const rsi = lastFinite(rsiArr, 50);
    const rsiPrev = lastFinite(rsiArr.slice(0, Math.max(1, lastIdx - 3)), rsi);
    const momentumSlope = Math.round((rsi - rsiPrev) * 10) / 10;

    const extensionAtr = Math.round((Math.abs(price - e20) / atr) * 100) / 100;

    const lookback = candles.slice(-30);
    const swingHigh = Math.max(...lookback.map((c) => c.high));
    const swingLow = Math.min(...lookback.map((c) => c.low));
    const span = Math.max(atr * 0.5, swingHigh - swingLow);
    const moveConsumedPct = regime.directionalBias === "LONG"
        ? clamp(((price - swingLow) / span) * 100, 0, 100)
        : regime.directionalBias === "SHORT"
            ? clamp(((swingHigh - price) / span) * 100, 0, 100)
            : 50;

    const div = detectRsiDivergence(candles, rsiArr);
    const hasExhaustionDivergence =
        (regime.directionalBias === "LONG" && div === "BEARISH") ||
        (regime.directionalBias === "SHORT" && div === "BULLISH");

    // Count consecutive aligned bars to gauge maturity
    const recentBars = candles.slice(-16);
    const alignedBars = recentBars.filter((c) =>
        regime.directionalBias === "LONG" ? c.close > c.open : c.close < c.open
    ).length;

    let stage: OrionTrendLifecycleStage;
    let reversalRisk: OrionReversalRiskLevel;
    let blocksContinuation = false;

    if (regime.regime === "EARLY_REVERSAL" || hasStructuralShift) {
        stage = "REVERSAL_TRANSITION";
        reversalRisk = hasStructuralShift && hasExhaustionDivergence ? "CRITICAL" : "HIGH";
        blocksContinuation = true;
    } else if (
        regime.regime === "TREND_EXHAUSTION" ||
        hasExhaustionDivergence ||
        extensionAtr >= 2.8 ||
        (rsi >= 76 && regime.directionalBias === "LONG") ||
        (rsi <= 24 && regime.directionalBias === "SHORT")
    ) {
        stage = "EXHAUSTING_TREND";
        reversalRisk = hasExhaustionDivergence && extensionAtr >= 2.4 ? "CRITICAL" : "HIGH";
        blocksContinuation = true;
    } else if (extensionAtr >= 1.9 || (moveConsumedPct >= 86 && alignedBars >= 10)) {
        stage = "MATURE_TREND";
        reversalRisk = "MODERATE";
        blocksContinuation = false;
    } else if (regime.adx14 < 23 || alignedBars <= 7 || moveConsumedPct <= 45) {
        stage = "EARLY_TREND";
        reversalRisk = "LOW";
        blocksContinuation = false;
    } else {
        stage = "DEVELOPING_TREND";
        reversalRisk = "LOW";
        blocksContinuation = false;
    }

    return {
        stage,
        extensionAtr,
        moveConsumedPct: Math.round(moveConsumedPct),
        momentumSlope,
        hasExhaustionDivergence,
        hasStructuralShift,
        reversalRisk,
        blocksContinuation,
        summary: `${stage} • Ext ${extensionAtr.toFixed(2)} ATR • Move ${Math.round(moveConsumedPct)}% • RevRisk ${reversalRisk}`
    };
}
