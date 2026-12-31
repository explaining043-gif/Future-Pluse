/**
 * TRITON ENGINE — Independent Classic Baseline Signal Generator (Cloud / TypeScript).
 * Mirrors `app/src/main/java/com/example/triton/TritonSignalAnalyzer.kt` mathematically
 * so Android and Cloud produce consistent decisions without touching ATLAS or ORION.
 */

import type { Candle } from "../indicators.ts";
import {
    DEFAULT_TRITON_CONFIG,
    TRITON_ARCHIVE_STATUS,
    TRITON_CONFIG_VERSION,
    TRITON_ENGINE_ID,
    TRITON_ENGINE_VERSION,
    type TritonConfig,
    type TritonDecisionRecord,
    type TritonDirection,
    type TritonExchange,
    type TritonFactor
} from "./tritonTypes.ts";

function computeEma(values: number[], period: number): Array<number | null> {
    const out: Array<number | null> = new Array(values.length).fill(null);
    if (values.length < period || period <= 0) return out;
    const k = 2 / (period + 1);
    let ema = values.slice(0, period).reduce((a, b) => a + b, 0) / period;
    out[period - 1] = ema;
    for (let i = period; i < values.length; i++) {
        ema = values[i] * k + ema * (1 - k);
        out[i] = ema;
    }
    return out;
}

function computeRsi(closes: number[], period = 14): Array<number | null> {
    const out: Array<number | null> = new Array(closes.length).fill(null);
    if (closes.length <= period) return out;
    let gainSum = 0;
    let lossSum = 0;
    for (let i = 1; i <= period; i++) {
        const diff = closes[i] - closes[i - 1];
        if (diff >= 0) gainSum += diff;
        else lossSum += -diff;
    }
    let avgGain = gainSum / period;
    let avgLoss = lossSum / period;
    out[period] = avgLoss === 0 ? 100 : 100 - 100 / (1 + avgGain / avgLoss);
    for (let i = period + 1; i < closes.length; i++) {
        const diff = closes[i] - closes[i - 1];
        avgGain = (avgGain * (period - 1) + (diff > 0 ? diff : 0)) / period;
        avgLoss = (avgLoss * (period - 1) + (diff < 0 ? -diff : 0)) / period;
        out[i] = avgLoss === 0 ? 100 : 100 - 100 / (1 + avgGain / avgLoss);
    }
    return out;
}

function computeMacd(closes: number[], fast = 12, slow = 26, signalPeriod = 9) {
    const ef = computeEma(closes, fast);
    const es = computeEma(closes, slow);
    const macdLine: Array<number | null> = new Array(closes.length).fill(null);
    const vals: number[] = [];
    const idxs: number[] = [];
    for (let i = 0; i < closes.length; i++) {
        if (ef[i] !== null && es[i] !== null) {
            const m = ef[i]! - es[i]!;
            macdLine[i] = m;
            vals.push(m);
            idxs.push(i);
        }
    }
    const sigLine: Array<number | null> = new Array(closes.length).fill(null);
    const histLine: Array<number | null> = new Array(closes.length).fill(null);
    const sigEma = computeEma(vals, signalPeriod);
    for (let j = 0; j < idxs.length; j++) {
        const idx = idxs[j];
        if (sigEma[j] !== null && macdLine[idx] !== null) {
            sigLine[idx] = sigEma[j]!;
            histLine[idx] = macdLine[idx]! - sigEma[j]!;
        }
    }
    return { macdLine, sigLine, histLine };
}

function computeBollinger(closes: number[], period = 20, mult = 2) {
    const upper: Array<number | null> = new Array(closes.length).fill(null);
    const mid: Array<number | null> = new Array(closes.length).fill(null);
    const lower: Array<number | null> = new Array(closes.length).fill(null);
    if (closes.length < period) return { upper, mid, lower };
    for (let i = period - 1; i < closes.length; i++) {
        const slice = closes.slice(i - period + 1, i + 1);
        const mean = slice.reduce((a, b) => a + b, 0) / period;
        const variance = slice.reduce((a, b) => a + (b - mean) ** 2, 0) / period;
        const sd = Math.sqrt(variance);
        mid[i] = mean;
        upper[i] = mean + mult * sd;
        lower[i] = mean - mult * sd;
    }
    return { upper, mid, lower };
}

function computeAtr(candles: Candle[], period = 14): Array<number | null> {
    const out: Array<number | null> = new Array(candles.length).fill(null);
    if (candles.length <= period) return out;
    const tr: number[] = new Array(candles.length).fill(0);
    tr[0] = candles[0].high - candles[0].low;
    for (let i = 1; i < candles.length; i++) {
        const c = candles[i];
        const pc = candles[i - 1].close;
        tr[i] = Math.max(c.high - c.low, Math.abs(c.high - pc), Math.abs(c.low - pc));
    }
    let atr = tr.slice(1, period + 1).reduce((a, b) => a + b, 0) / period;
    out[period] = atr;
    for (let i = period + 1; i < candles.length; i++) {
        atr = (atr * (period - 1) + tr[i]) / period;
        out[i] = atr;
    }
    return out;
}

function detectDivergence(
    candles: Candle[],
    rsi: Array<number | null>,
    atr: Array<number | null>,
    cfg: TritonConfig
): "BULLISH" | "BEARISH" | "NONE" {
    if (candles.length < cfg.divergenceMinCandles || rsi.length !== candles.length) return "NONE";
    const r = cfg.divergencePivotRadius;
    const lows: number[] = [];
    const highs: number[] = [];
    const startIdx = Math.min(14, candles.length - r - 1);
    const endIdx = candles.length - r - 1;
    for (let i = startIdx; i <= endIdx; i++) {
        if (rsi[i] === null) continue;
        let isLow = true;
        let isHigh = true;
        for (let k = 1; k <= r; k++) {
            if (!(candles[i].low <= candles[i - k].low && candles[i].low < candles[i + k].low)) isLow = false;
            if (!(candles[i].high >= candles[i - k].high && candles[i].high > candles[i + k].high)) isHigh = false;
        }
        if (isLow) lows.push(i);
        if (isHigh) highs.push(i);
    }
    const cutoff = candles.length - 32;
    let bull = false;
    if (lows.length >= 2) {
        const recent = lows[lows.length - 1];
        const older = [...lows].slice(0, -1).reverse().find((idx) => recent - idx >= 5);
        if (older !== undefined && recent >= cutoff && rsi[recent] !== null && rsi[older] !== null) {
            const refAtr = atr[recent] ?? candles[older].low * 0.005;
            const minDelta = Math.max(refAtr * 0.25, candles[older].low * 0.0025);
            if (candles[older].low - candles[recent].low >= minDelta && rsi[recent]! - rsi[older]! >= cfg.divergenceMinRsiDelta) {
                bull = true;
            }
        }
    }
    let bear = false;
    if (highs.length >= 2) {
        const recent = highs[highs.length - 1];
        const older = [...highs].slice(0, -1).reverse().find((idx) => recent - idx >= 5);
        if (older !== undefined && recent >= cutoff && rsi[recent] !== null && rsi[older] !== null) {
            const refAtr = atr[recent] ?? candles[older].high * 0.005;
            const minDelta = Math.max(refAtr * 0.25, candles[older].high * 0.0025);
            if (candles[recent].high - candles[older].high >= minDelta && rsi[older]! - rsi[recent]! >= cfg.divergenceMinRsiDelta) {
                bear = true;
            }
        }
    }
    if (bull && !bear) return "BULLISH";
    if (bear && !bull) return "BEARISH";
    return "NONE";
}

function detectSr(candles: Candle[], price: number) {
    const win = candles.slice(-Math.min(candles.length, 120));
    const highs: number[] = [];
    const lows: number[] = [];
    for (let i = 3; i < win.length - 3; i++) {
        let pH = true;
        let pL = true;
        for (let k = 1; k <= 3; k++) {
            if (!(win[i].high >= win[i - k].high && win[i].high >= win[i + k].high)) pH = false;
            if (!(win[i].low <= win[i - k].low && win[i].low <= win[i + k].low)) pL = false;
        }
        if (pH) highs.push(win[i].high);
        if (pL) lows.push(win[i].low);
    }
    const tol = price * 0.004;
    const cluster = (levels: number[]) => {
        if (!levels.length) return [];
        const sorted = [...levels].sort((a, b) => a - b);
        const groups: number[][] = [];
        for (const lvl of sorted) {
            const last = groups[groups.length - 1];
            const avg = last ? last.reduce((a, b) => a + b, 0) / last.length : 0;
            if (last && Math.abs(lvl - avg) <= tol) last.push(lvl);
            else groups.push([lvl]);
        }
        return groups.sort((a, b) => b.length - a.length).map((g) => g.reduce((a, b) => a + b, 0) / g.length);
    };
    const supports = cluster(lows.filter((v) => v < price)).sort((a, b) => b - a).slice(0, 2).sort((a, b) => a - b);
    const resistances = cluster(highs.filter((v) => v > price)).sort((a, b) => a - b).slice(0, 2);
    return { supports, resistances };
}

export function evaluateTritonDecision(params: {
    symbol: string;
    timeframe?: string;
    exchange?: TritonExchange;
    candles: Candle[];
    fundingRate?: number | null;
    nowMs?: number;
    isShadowMode?: boolean;
    config?: TritonConfig;
    closedCandlesOnly?: boolean;
}): TritonDecisionRecord {
    const cfg = params.config ?? DEFAULT_TRITON_CONFIG;
    const exchange: TritonExchange = params.exchange ?? "BINANCE";
    const timeframe = params.timeframe ?? "15m";
    const nowMs = params.nowMs ?? Date.now();
    const isShadow = params.isShadowMode ?? false;
    const closedOnly = params.closedCandlesOnly ?? true;

    const valid = params.candles
        .filter((c) => Number.isFinite(c.open) && Number.isFinite(c.high) && Number.isFinite(c.low) && Number.isFinite(c.close) && c.close > 0 && c.high >= c.low)
        .sort((a, b) => a.openTime - b.openTime);

    const closed = closedOnly ? valid.filter((c) => (c.closeTime > c.openTime ? c.closeTime : c.openTime) <= nowMs) : valid;
    const candleTimestamp = closed.length > 0 ? (closed[closed.length - 1].closeTime || closed[closed.length - 1].openTime) : nowMs;
    const signalId = `TRITON_${exchange}_${params.symbol}_${timeframe}_${candleTimestamp}`;

    if (closed.length < cfg.minClosedCandles) {
        return {
            signal_id: signalId,
            engine_id: TRITON_ENGINE_ID,
            engine_version: TRITON_ENGINE_VERSION,
            configuration_version: TRITON_CONFIG_VERSION,
            exchange,
            symbol: params.symbol,
            timeframe,
            direction: "NEUTRAL",
            status: "REJECTED_DATA_INVALID",
            raw_technical_score: 0,
            confidence_score: 0,
            market_regime: "Data Unavailable",
            entry_price: null,
            stop_loss: null,
            tp1: null,
            tp2: null,
            tp3: null,
            gross_rr_tp1: null,
            net_rr_tp1: null,
            net_rr_tp2: null,
            supports: [],
            resistances: [],
            factors: [],
            explanation: `Need >= ${cfg.minClosedCandles} closed candles for TRITON (found ${closed.length}).`,
            rejection_reason: "Insufficient closed candles",
            candle_timestamp: candleTimestamp,
            candle_closed: closedOnly,
            is_shadow_mode: isShadow,
            source_archive_status: TRITON_ARCHIVE_STATUS
        };
    }

    const closes = closed.map((c) => c.close);
    const lastIdx = closed.length - 1;
    const prevIdx = Math.max(0, lastIdx - 1);
    const price = closed[lastIdx].close;

    const ema9 = computeEma(closes, 9);
    const ema21 = computeEma(closes, 21);
    const ema50 = computeEma(closes, 50);
    const ema200 = computeEma(closes, 200);
    const rsi14 = computeRsi(closes, 14);
    const { macdLine, sigLine, histLine } = computeMacd(closes, 12, 26, 9);
    const { upper: bbU, mid: bbM, lower: bbL } = computeBollinger(closes, 20, 2);
    const atr14 = computeAtr(closed, 14);

    const e9 = ema9[lastIdx] ?? price;
    const e21 = ema21[lastIdx] ?? price;
    const e50 = ema50[lastIdx] ?? price;
    const e200 = ema200[lastIdx];
    const pe9 = ema9[prevIdx] ?? e9;
    const pe21 = ema21[prevIdx] ?? e21;
    const rsi = rsi14[lastIdx] ?? 50;
    const prsi = rsi14[prevIdx] ?? rsi;
    const macd = macdLine[lastIdx] ?? 0;
    const msig = sigLine[lastIdx] ?? 0;
    const mhist = histLine[lastIdx] ?? 0;
    const pmhist = histLine[prevIdx] ?? mhist;
    const ubb = bbU[lastIdx] ?? price;
    const mbb = bbM[lastIdx] ?? price;
    const lbb = bbL[lastIdx] ?? price;
    const bbWidthPct = mbb > 0 ? ((ubb - lbb) / mbb) * 100 : 0;
    const atr = atr14[lastIdx] && atr14[lastIdx]! > 0 ? atr14[lastIdx]! : price * 0.005;
    const volWin = closed.slice(-21, -1);
    const avgVol = volWin.length ? volWin.reduce((a, b) => a + b.volume, 0) / volWin.length : closed[lastIdx].volume;
    const volRatio = avgVol > 0 ? closed[lastIdx].volume / avgVol : 1;
    const div = detectDivergence(closed, rsi14, atr14, cfg);
    const { supports, resistances } = detectSr(closed, price);

    const factors: TritonFactor[] = [];
    let score = 0;
    let bullCount = 0;
    let bearCount = 0;

    if (pe9 <= pe21 && e9 > e21) {
        score += 22; bullCount++;
        factors.push({ title: "EMA 9/21 Golden Cross", detail: "EMA 9 crossed above EMA 21.", impactScore: 22, isBullish: true });
    } else if (pe9 >= pe21 && e9 < e21) {
        score -= 22; bearCount++;
        factors.push({ title: "EMA 9/21 Death Cross", detail: "EMA 9 crossed below EMA 21.", impactScore: -22, isBullish: false });
    } else if (e9 > e21 && e21 > e50) {
        score += 18; bullCount++;
        factors.push({ title: "Bullish EMA Ribbon Stack", detail: "EMA 9 > 21 > 50.", impactScore: 18, isBullish: true });
    } else if (e9 < e21 && e21 < e50) {
        score -= 18; bearCount++;
        factors.push({ title: "Bearish EMA Ribbon Stack", detail: "EMA 9 < 21 < 50.", impactScore: -18, isBullish: false });
    } else {
        const bias = price > e21 ? 6 : -6;
        score += bias;
        if (bias > 0) bullCount++; else bearCount++;
        factors.push({ title: "Mixed EMA Structure", detail: `Close ${bias > 0 ? "above" : "below"} EMA 21.`, impactScore: bias, isBullish: bias > 0 });
    }

    if (e200 !== null) {
        const mb = price > e200 ? 10 : -10;
        score += mb;
        if (mb > 0) bullCount++; else bearCount++;
        factors.push({ title: mb > 0 ? "Above EMA 200 Macro Trend" : "Below EMA 200 Macro Trend", detail: "Macro baseline.", impactScore: mb, isBullish: mb > 0 });
    }

    if (pmhist <= 0 && mhist > 0) {
        score += 24; bullCount++;
        factors.push({ title: "MACD Bullish Flip", detail: "Histogram flipped positive.", impactScore: 24, isBullish: true });
    } else if (pmhist >= 0 && mhist < 0) {
        score -= 24; bearCount++;
        factors.push({ title: "MACD Bearish Flip", detail: "Histogram flipped negative.", impactScore: -24, isBullish: false });
    } else if (macd > msig && mhist > pmhist) {
        score += 14; bullCount++;
        factors.push({ title: "Expanding Bullish MACD", detail: "Positive expanding histogram.", impactScore: 14, isBullish: true });
    } else if (macd < msig && mhist < pmhist) {
        score -= 14; bearCount++;
        factors.push({ title: "Expanding Bearish MACD", detail: "Accelerating negative histogram.", impactScore: -14, isBullish: false });
    } else {
        const mod = macd > msig ? 6 : -6;
        score += mod;
        if (mod > 0) bullCount++; else bearCount++;
        factors.push({ title: "Moderating MACD Impulse", detail: "Near equilibrium.", impactScore: mod, isBullish: mod > 0 });
    }

    if (rsi < 28) {
        const pts = rsi > prsi ? 18 : 12;
        score += pts; bullCount++;
        factors.push({ title: `RSI Oversold (${rsi.toFixed(1)})`, detail: "Compressed below 28.", impactScore: pts, isBullish: true });
    } else if (rsi > 75) {
        const pts = rsi < prsi ? -16 : -10;
        score += pts; bearCount++;
        factors.push({ title: `RSI Overbought (${rsi.toFixed(1)})`, detail: "Stretched above 75.", impactScore: pts, isBullish: false });
    } else if (rsi >= 52 && rsi <= 75) {
        score += 10; bullCount++;
        factors.push({ title: `Healthy Bullish RSI (${rsi.toFixed(1)})`, detail: "Above 50 midline.", impactScore: 10, isBullish: true });
    } else if (rsi >= 28 && rsi <= 48) {
        score -= 10; bearCount++;
        factors.push({ title: `Bearish RSI (${rsi.toFixed(1)})`, detail: "Below 50 midline.", impactScore: -10, isBullish: false });
    }

    if (div === "BULLISH") {
        score += 12; bullCount++;
        factors.push({ title: "Bullish RSI Divergence", detail: "Lower price low, higher RSI low.", impactScore: 12, isBullish: true });
    } else if (div === "BEARISH") {
        score -= 12; bearCount++;
        factors.push({ title: "Bearish RSI Divergence", detail: "Higher price high, lower RSI high.", impactScore: -12, isBullish: false });
    }

    const bbPctB = (price - lbb) / Math.max(ubb - lbb, 1e-9);
    if (bbWidthPct < cfg.bbSqueezeWidthPctThreshold && price > mbb) {
        score += 10; bullCount++;
        factors.push({ title: "Bollinger Squeeze (Upward)", detail: `Width ${bbWidthPct.toFixed(1)}%.`, impactScore: 10, isBullish: true });
    } else if (bbWidthPct < cfg.bbSqueezeWidthPctThreshold && price < mbb) {
        score -= 10; bearCount++;
        factors.push({ title: "Bollinger Squeeze (Downward)", detail: `Width ${bbWidthPct.toFixed(1)}%.`, impactScore: -10, isBullish: false });
    } else if (bbPctB <= 0.08) {
        score += 12; bullCount++;
        factors.push({ title: "Lower Bollinger Rejection", detail: "Testing 2σ lower band.", impactScore: 12, isBullish: true });
    } else if (bbPctB >= 0.92) {
        score -= 10; bearCount++;
        factors.push({ title: "Upper Bollinger Extension", detail: "Testing 2σ upper band.", impactScore: -10, isBullish: false });
    }

    if (volRatio >= cfg.volumeSurgeRatioThreshold) {
        const bullCandle = closed[lastIdx].close >= closed[lastIdx].open;
        const pts = bullCandle ? 10 : -10;
        score += pts;
        if (bullCandle) bullCount++; else bearCount++;
        factors.push({ title: `Volume Surge (${volRatio.toFixed(1)}x)`, detail: bullCandle ? "Buy-side expansion." : "Sell-side expansion.", impactScore: pts, isBullish: bullCandle });
    }

    const funding = params.fundingRate ?? null;
    if (funding !== null && Number.isFinite(funding)) {
        if (funding >= cfg.crowdedLongFundingThreshold) {
            score -= 6; bearCount++;
            factors.push({ title: "Crowded Long Funding", detail: `Funding ${(funding * 100).toFixed(4)}%.`, impactScore: -6, isBullish: false });
        } else if (funding <= cfg.negativeFundingThreshold) {
            score += 6; bullCount++;
            factors.push({ title: "Negative Funding Squeeze", detail: `Funding ${(funding * 100).toFixed(4)}%.`, impactScore: 6, isBullish: true });
        }
    }

    const clamped = Math.max(-100, Math.min(100, score));
    const rawDir: TritonDirection =
        clamped >= cfg.strongDirectionalScoreThreshold ? "STRONG_LONG"
            : clamped >= cfg.directionalScoreThreshold ? "LONG"
                : clamped <= -cfg.strongDirectionalScoreThreshold ? "STRONG_SHORT"
                    : clamped <= -cfg.directionalScoreThreshold ? "SHORT"
                        : "NEUTRAL";

    const isShort = rawDir === "SHORT" || rawDir === "STRONG_SHORT";
    let confidence = 15 + Math.round(Math.abs(clamped) * 0.6);
    if (rawDir !== "NEUTRAL") {
        const total = Math.max(1, bullCount + bearCount);
        const aligned = isShort ? bearCount : bullCount;
        const opposing = isShort ? bullCount : bearCount;
        const volBonus = volRatio >= 1.5 ? 6 : volRatio >= 1.15 ? 3 : volRatio < 0.7 ? -5 : 0;
        const divConflict = (!isShort && div === "BEARISH") || (isShort && div === "BULLISH");
        const penalty = opposing * 5 + (divConflict ? 12 : 0);
        const rawConf = 28 + (aligned / total) * 34 + (Math.abs(clamped) / 100) * 22 + volBonus - penalty;
        confidence = Math.max(12, Math.min(86, Math.round(rawConf)));
    } else {
        confidence = Math.max(10, Math.min(42, confidence));
    }

    const regime = bbWidthPct < cfg.bbSqueezeWidthPctThreshold
        ? "Volatility Squeeze"
        : e9 > e21 && e21 > e50
            ? "Bullish Expansion"
            : e9 < e21 && e21 < e50
                ? "Bearish Trend"
                : "Range Consolidation";

    let sl: number | null = null;
    let tp1: number | null = null;
    let tp2: number | null = null;
    let tp3: number | null = null;
    let grossRr1: number | null = null;
    let netRr1: number | null = null;
    let netRr2: number | null = null;
    let rejection: string | null = null;
    let status: TritonDecisionRecord["status"] = "WAIT";

    if (rawDir !== "NEUTRAL") {
        const safeAtr = Math.max(atr, price * 0.001);
        const slBase = safeAtr * cfg.defaultAtrSlMultiplier;
        if (!isShort) {
            const sup = [...supports].reverse().find((s) => s < price - safeAtr * 0.4);
            sl = Math.max(price * 0.5, sup !== undefined && price - sup < slBase * 1.6 ? sup - safeAtr * 0.2 : price - slBase);
            const risk = Math.max(price - sl, safeAtr * 0.5);
            tp1 = price + risk * cfg.tp1RMultiple;
            tp2 = price + risk * cfg.tp2RMultiple;
            tp3 = price + risk * cfg.tp3RMultiple;
            const grossR = price - sl;
            const frictionPct = ((exchange === "BYBIT" ? cfg.bybitTakerFeePct : cfg.binanceTakerFeePct) * 2 + cfg.defaultSlippagePct * 2) / 100;
            const friction = price * frictionPct;
            grossRr1 = grossR > 0 ? (tp1 - price) / grossR : 0;
            netRr1 = (grossR + friction) > 0 ? (tp1 - price - friction) / (grossR + friction) : 0;
            netRr2 = (grossR + friction) > 0 ? (tp2 - price - friction) / (grossR + friction) : 0;
        } else {
            const res = resistances.find((r) => r > price + safeAtr * 0.4);
            sl = res !== undefined && res - price < slBase * 1.6 ? res + safeAtr * 0.2 : price + slBase;
            const risk = Math.max(sl - price, safeAtr * 0.5);
            tp1 = price - risk * cfg.tp1RMultiple;
            tp2 = price - risk * cfg.tp2RMultiple;
            tp3 = price - risk * cfg.tp3RMultiple;
            const grossR = sl - price;
            const frictionPct = ((exchange === "BYBIT" ? cfg.bybitTakerFeePct : cfg.binanceTakerFeePct) * 2 + cfg.defaultSlippagePct * 2) / 100;
            const friction = price * frictionPct;
            grossRr1 = grossR > 0 ? (price - tp1) / grossR : 0;
            netRr1 = (grossR + friction) > 0 ? (price - tp1 - friction) / (grossR + friction) : 0;
            netRr2 = (grossR + friction) > 0 ? (price - tp2 - friction) / (grossR + friction) : 0;
        }
        if (confidence <= cfg.minConfirmedConfidenceExclusive) {
            status = "WAIT";
            rejection = `Confidence ${confidence}% must be > ${cfg.minConfirmedConfidenceExclusive}% to confirm`;
        } else if ((netRr1 ?? 0) >= cfg.minNetRrTp1) {
            status = "CONFIRMED";
        } else {
            status = "REJECTED_RISK_FIREWALL";
            rejection = `Risk Firewall rejected: net TP1 R:R ${(netRr1 ?? 0).toFixed(2)} < ${cfg.minNetRrTp1}`;
        }
    }

    const sortedFactors = [...factors].sort((a, b) => Math.abs(b.impactScore) - Math.abs(a.impactScore));
    return {
        signal_id: signalId,
        engine_id: TRITON_ENGINE_ID,
        engine_version: TRITON_ENGINE_VERSION,
        configuration_version: TRITON_CONFIG_VERSION,
        exchange,
        symbol: params.symbol,
        timeframe,
        direction: status === "CONFIRMED" ? rawDir : "NEUTRAL",
        status,
        raw_technical_score: clamped,
        confidence_score: confidence,
        market_regime: regime,
        entry_price: status === "CONFIRMED" ? price : null,
        stop_loss: status === "CONFIRMED" ? sl : null,
        tp1: status === "CONFIRMED" ? tp1 : null,
        tp2: status === "CONFIRMED" ? tp2 : null,
        tp3: status === "CONFIRMED" ? tp3 : null,
        gross_rr_tp1: grossRr1,
        net_rr_tp1: netRr1,
        net_rr_tp2: netRr2,
        supports,
        resistances,
        factors: sortedFactors,
        explanation: `${TRITON_ENGINE_ID} ${status} (score=${clamped}, conf=${confidence}%) • ${sortedFactors.slice(0, 3).map((f) => f.title).join(" | ")}`,
        rejection_reason: rejection,
        candle_timestamp: candleTimestamp,
        candle_closed: closedOnly,
        is_shadow_mode: isShadow,
        source_archive_status: TRITON_ARCHIVE_STATUS
    };
}
