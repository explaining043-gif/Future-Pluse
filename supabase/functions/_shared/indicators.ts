export interface Candle {
    openTime: number;
    open: number;
    high: number;
    low: number;
    close: number;
    volume: number;
    closeTime: number;
    quoteVolume: number;
    trades: number;
}

export interface AdxPoint {
    adx: number;
    plusDi: number;
    minusDi: number;
}

export const RsiDivergenceType = {
    BULLISH: "BULLISH",
    BEARISH: "BEARISH",
    NONE: "NONE"
} as const;
export type RsiDivergenceType = (typeof RsiDivergenceType)[keyof typeof RsiDivergenceType];

export function computeEma(values: number[], period: number): (number | null)[] {
    const result: (number | null)[] = new Array(values.length).fill(null);
    if (values.length < period) return result;
    const k = 2.0 / (period + 1);
    let sum = 0.0;
    for (let i = 0; i < period; i++) sum += values[i];
    let ema = sum / period;
    result[period - 1] = ema;
    for (let i = period; i < values.length; i++) {
        ema = values[i] * k + ema * (1.0 - k);
        result[i] = ema;
    }
    return result;
}

export function computeSma(values: number[], period: number): (number | null)[] {
    const result: (number | null)[] = new Array(values.length).fill(null);
    if (values.length < period) return result;
    let sum = 0.0;
    for (let i = 0; i < values.length; i++) {
        sum += values[i];
        if (i >= period) sum -= values[i - period];
        if (i >= period - 1) result[i] = sum / period;
    }
    return result;
}

export function computeRsi(closes: number[], period = 14): (number | null)[] {
    const result: (number | null)[] = new Array(closes.length).fill(null);
    if (closes.length <= period) return result;

    let gainSum = 0.0;
    let lossSum = 0.0;
    for (let i = 1; i <= period; i++) {
        const diff = closes[i] - closes[i - 1];
        if (diff >= 0) gainSum += diff;
        else lossSum += -diff;
    }
    let avgGain = gainSum / period;
    let avgLoss = lossSum / period;
    result[period] = avgLoss === 0.0 ? 100.0 : 100.0 - (100.0 / (1.0 + avgGain / avgLoss));

    for (let i = period + 1; i < closes.length; i++) {
        const diff = closes[i] - closes[i - 1];
        const gain = diff > 0 ? diff : 0.0;
        const loss = diff < 0 ? -diff : 0.0;
        avgGain = (avgGain * (period - 1) + gain) / period;
        avgLoss = (avgLoss * (period - 1) + loss) / period;
        result[i] = avgLoss === 0.0 ? 100.0 : 100.0 - (100.0 / (1.0 + avgGain / avgLoss));
    }
    return result;
}

export function computeMacd(
    closes: number[],
    fast = 12,
    slow = 26,
    signalPeriod = 9
): { macdLine: (number | null)[]; macdSignal: (number | null)[]; macdHist: (number | null)[] } {
    const emaFast = computeEma(closes, fast);
    const emaSlow = computeEma(closes, slow);
    const macdLine: (number | null)[] = new Array(closes.length).fill(null);

    const validMacdValues: number[] = [];
    const validIndices: number[] = [];

    for (let i = 0; i < closes.length; i++) {
        const f = emaFast[i];
        const s = emaSlow[i];
        if (f !== null && s !== null) {
            const m = f - s;
            macdLine[i] = m;
            validMacdValues.push(m);
            validIndices.push(i);
        }
    }

    const macdSignal: (number | null)[] = new Array(closes.length).fill(null);
    const macdHist: (number | null)[] = new Array(closes.length).fill(null);
    const signalEma = computeEma(validMacdValues, signalPeriod);

    for (let j = 0; j < validIndices.length; j++) {
        const idx = validIndices[j];
        const sig = signalEma[j];
        const macd = macdLine[idx];
        if (sig !== null && macd !== null) {
            macdSignal[idx] = sig;
            macdHist[idx] = macd - sig;
        }
    }
    return { macdLine, macdSignal, macdHist };
}

export function computeBollingerBands(
    closes: number[],
    period = 20,
    stdDevMult = 2.0
): { upper: (number | null)[]; middle: (number | null)[]; lower: (number | null)[] } {
    const upper: (number | null)[] = new Array(closes.length).fill(null);
    const middle: (number | null)[] = new Array(closes.length).fill(null);
    const lower: (number | null)[] = new Array(closes.length).fill(null);
    if (closes.length < period) return { upper, middle, lower };

    for (let i = period - 1; i < closes.length; i++) {
        const slice = closes.slice(i - period + 1, i + 1);
        let sum = 0.0;
        for (const v of slice) sum += v;
        const mean = sum / period;
        let varSum = 0.0;
        for (const v of slice) varSum += (v - mean) * (v - mean);
        const stdDev = Math.sqrt(varSum / period);
        middle[i] = mean;
        upper[i] = mean + stdDevMult * stdDev;
        lower[i] = mean - stdDevMult * stdDev;
    }
    return { upper, middle, lower };
}

export function computeAtr(candles: Candle[], period = 14): (number | null)[] {
    const result: (number | null)[] = new Array(candles.length).fill(null);
    if (candles.length <= period) return result;

    const trueRanges: number[] = new Array(candles.length).fill(0);
    trueRanges[0] = candles[0].high - candles[0].low;
    for (let i = 1; i < candles.length; i++) {
        const c = candles[i];
        const prevClose = candles[i - 1].close;
        const tr = Math.max(
            c.high - c.low,
            Math.max(Math.abs(c.high - prevClose), Math.abs(c.low - prevClose))
        );
        trueRanges[i] = tr;
    }

    let sumTr = 0.0;
    for (let i = 1; i <= period; i++) sumTr += trueRanges[i];
    let atr = sumTr / period;
    result[period] = atr;

    for (let i = period + 1; i < candles.length; i++) {
        atr = (atr * (period - 1) + trueRanges[i]) / period;
        result[i] = atr;
    }
    return result;
}

export function computeAdx(candles: Candle[], period = 14): (AdxPoint | null)[] {
    const result: (AdxPoint | null)[] = new Array(candles.length).fill(null);
    if (candles.size < period * 2 && candles.length < period * 2) return result;

    const tr: number[] = new Array(candles.length).fill(0);
    const plusDm: number[] = new Array(candles.length).fill(0);
    const minusDm: number[] = new Array(candles.length).fill(0);

    for (let i = 1; i < candles.length; i++) {
        const curr = candles[i];
        const prev = candles[i - 1];
        tr[i] = Math.max(
            curr.high - curr.low,
            Math.max(Math.abs(curr.high - prev.close), Math.abs(curr.low - prev.close))
        );
        const upMove = curr.high - prev.high;
        const downMove = prev.low - curr.low;
        plusDm[i] = upMove > downMove && upMove > 0.0 ? upMove : 0.0;
        minusDm[i] = downMove > upMove && downMove > 0.0 ? downMove : 0.0;
    }

    let smoothTr = 0.0;
    let smoothPlusDm = 0.0;
    let smoothMinusDm = 0.0;
    for (let i = 1; i <= period; i++) {
        smoothTr += tr[i];
        smoothPlusDm += plusDm[i];
        smoothMinusDm += minusDm[i];
    }

    const dxValues: number[] = new Array(candles.length).fill(0);
    const plusDiArr: number[] = new Array(candles.length).fill(0);
    const minusDiArr: number[] = new Array(candles.length).fill(0);

    for (let i = period; i < candles.length; i++) {
        if (i > period) {
            smoothTr = smoothTr - (smoothTr / period) + tr[i];
            smoothPlusDm = smoothPlusDm - (smoothPlusDm / period) + plusDm[i];
            smoothMinusDm = smoothMinusDm - (smoothMinusDm / period) + minusDm[i];
        }
        const pDi = smoothTr > 0.0 ? (smoothPlusDm / smoothTr) * 100.0 : 0.0;
        const mDi = smoothTr > 0.0 ? (smoothMinusDm / smoothTr) * 100.0 : 0.0;
        plusDiArr[i] = pDi;
        minusDiArr[i] = mDi;
        const diSum = pDi + mDi;
        dxValues[i] = diSum > 0.0 ? (Math.abs(pDi - mDi) / diSum) * 100.0 : 0.0;
    }

    const firstAdxIdx = period * 2 - 1;
    let sumDx = 0.0;
    for (let i = period; i <= firstAdxIdx; i++) sumDx += dxValues[i];
    let adx = sumDx / period;
    result[firstAdxIdx] = {
        adx,
        plusDi: plusDiArr[firstAdxIdx],
        minusDi: minusDiArr[firstAdxIdx]
    };

    for (let i = firstAdxIdx + 1; i < candles.length; i++) {
        adx = ((adx * (period - 1)) + dxValues[i]) / period;
        result[i] = {
            adx,
            plusDi: plusDiArr[i],
            minusDi: minusDiArr[i]
        };
    }
    return result;
}

export function detectSwingRsiDivergence(
    candles: Candle[],
    rsi: (number | null)[],
    atr: (number | null)[] | null = null
): RsiDivergenceType {
    const DIVERGENCE_MIN_CANDLES = 45;
    const DIVERGENCE_PIVOT_RADIUS = 3;
    const DIVERGENCE_MIN_RSI_DELTA = 4.0;

    if (candles.length < DIVERGENCE_MIN_CANDLES || rsi.length !== candles.length) {
        return RsiDivergenceType.NONE;
    }

    const pivotLows: number[] = [];
    const pivotHighs: number[] = [];
    const startIdx = Math.min(14, candles.length - DIVERGENCE_PIVOT_RADIUS - 1);
    const endIdx = candles.length - DIVERGENCE_PIVOT_RADIUS - 1;

    for (let i = startIdx; i <= endIdx; i++) {
        if (rsi[i] === null) continue;
        const low = candles[i].low;
        const high = candles[i].high;
        let isPivotLow = true;
        let isPivotHigh = true;
        for (let offset = 1; offset <= DIVERGENCE_PIVOT_RADIUS; offset++) {
            if (!(low <= candles[i - offset].low && low < candles[i + offset].low)) {
                isPivotLow = false;
            }
            if (!(high >= candles[i - offset].high && high > candles[i + offset].high)) {
                isPivotHigh = false;
            }
        }
        if (isPivotLow) pivotLows.push(i);
        if (isPivotHigh) pivotHighs.push(i);
    }

    const recentCutoff = candles.length - 32;
    let bullishDetected = false;
    if (pivotLows.length >= 2) {
        const recentIdx = pivotLows[pivotLows.length - 1];
        const priorLows = pivotLows.slice(0, -1);
        let olderIdx: number | null = null;
        for (let k = priorLows.length - 1; k >= 0; k--) {
            if (recentIdx - priorLows[k] >= 5) {
                olderIdx = priorLows[k];
                break;
            }
        }
        if (olderIdx !== null && recentIdx >= recentCutoff) {
            const rRecent = rsi[recentIdx];
            const rOlder = rsi[olderIdx];
            const recentLow = candles[recentIdx].low;
            const olderLow = candles[olderIdx].low;
            const refAtr = (atr && atr[recentIdx]) ? atr[recentIdx]! : (olderLow * 0.005);
            const minPriceDelta = Math.max(refAtr * 0.25, olderLow * 0.0025);
            if (
                rRecent !== null && rOlder !== null &&
                (olderLow - recentLow) >= minPriceDelta &&
                (rRecent - rOlder) >= DIVERGENCE_MIN_RSI_DELTA
            ) {
                bullishDetected = true;
            }
        }
    }

    let bearishDetected = false;
    if (pivotHighs.length >= 2) {
        const recentIdx = pivotHighs[pivotHighs.length - 1];
        const priorHighs = pivotHighs.slice(0, -1);
        let olderIdx: number | null = null;
        for (let k = priorHighs.length - 1; k >= 0; k--) {
            if (recentIdx - priorHighs[k] >= 5) {
                olderIdx = priorHighs[k];
                break;
            }
        }
        if (olderIdx !== null && recentIdx >= recentCutoff) {
            const rRecent = rsi[recentIdx];
            const rOlder = rsi[olderIdx];
            const recentHigh = candles[recentIdx].high;
            const olderHigh = candles[olderIdx].high;
            const refAtr = (atr && atr[recentIdx]) ? atr[recentIdx]! : (olderHigh * 0.005);
            const minPriceDelta = Math.max(refAtr * 0.25, olderHigh * 0.0025);
            if (
                rRecent !== null && rOlder !== null &&
                (recentHigh - olderHigh) >= minPriceDelta &&
                (rOlder - rRecent) >= DIVERGENCE_MIN_RSI_DELTA
            ) {
                bearishDetected = true;
            }
        }
    }

    if (bullishDetected && !bearishDetected) return RsiDivergenceType.BULLISH;
    if (bearishDetected && !bullishDetected) return RsiDivergenceType.BEARISH;
    return RsiDivergenceType.NONE;
}
