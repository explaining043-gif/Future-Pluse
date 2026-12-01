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

export function computeEma(closes: number[], period: number): (number | null)[] {
    const result: (number | null)[] = new Array(closes.length).fill(null);
    if (closes.length < period) return result;
    
    let sum = 0;
    for (let i = 0; i < period; i++) sum += closes[i];
    let prevEma = sum / period;
    result[period - 1] = prevEma;

    const multiplier = 2 / (period + 1);
    for (let i = period; i < closes.length; i++) {
        prevEma = (closes[i] - prevEma) * multiplier + prevEma;
        result[i] = prevEma;
    }
    return result;
}

export function computeRsi(closes: number[], period: number = 14): (number | null)[] {
    const result: (number | null)[] = new Array(closes.length).fill(null);
    if (closes.length <= period) return result;

    let gainSum = 0;
    let lossSum = 0;
    for (let i = 1; i <= period; i++) {
        const diff = closes[i] - closes[i - 1];
        if (diff >= 0) gainSum += diff;
        else lossSum -= diff;
    }

    let avgGain = gainSum / period;
    let avgLoss = lossSum / period;
    result[period] = avgLoss === 0 ? 100 : 100 - (100 / (1 + (avgGain / avgLoss)));

    for (let i = period + 1; i < closes.length; i++) {
        const diff = closes[i] - closes[i - 1];
        const gain = diff >= 0 ? diff : 0;
        const loss = diff < 0 ? -diff : 0;
        avgGain = (avgGain * (period - 1) + gain) / period;
        avgLoss = (avgLoss * (period - 1) + loss) / period;
        result[i] = avgLoss === 0 ? 100 : 100 - (100 / (1 + (avgGain / avgLoss)));
    }
    return result;
}

export function computeAtr(candles: Candle[], period: number = 14): (number | null)[] {
    const result: (number | null)[] = new Array(candles.length).fill(null);
    if (candles.length < period) return result;

    const trList: number[] = [candles[0].high - candles[0].low];
    for (let i = 1; i < candles.length; i++) {
        const h = candles[i].high;
        const l = candles[i].low;
        const pc = candles[i - 1].close;
        const tr = Math.max(h - l, Math.abs(h - pc), Math.abs(l - pc));
        trList.push(tr);
    }

    let sumTr = 0;
    for (let i = 0; i < period; i++) sumTr += trList[i];
    let prevAtr = sumTr / period;
    result[period - 1] = prevAtr;

    for (let i = period; i < candles.length; i++) {
        prevAtr = (prevAtr * (period - 1) + trList[i]) / period;
        result[i] = prevAtr;
    }
    return result;
}

export function computeMacd(closes: number[], fast = 12, slow = 26, signal = 9) {
    const fastEma = computeEma(closes, fast);
    const slowEma = computeEma(closes, slow);
    const macdLine: (number | null)[] = closes.map((_, i) => {
        const f = fastEma[i];
        const s = slowEma[i];
        return f !== null && s !== null ? f - s : null;
    });

    const validMacd = macdLine.filter((v): v is number => v !== null);
    const validOffset = macdLine.findIndex(v => v !== null);
    const rawSignal = computeEma(validMacd, signal);

    const macdSignal: (number | null)[] = new Array(closes.length).fill(null);
    const macdHist: (number | null)[] = new Array(closes.length).fill(null);

    for (let i = 0; i < rawSignal.length; i++) {
        const targetIdx = validOffset + i;
        const sig = rawSignal[i];
        if (sig !== null) {
            macdSignal[targetIdx] = sig;
            const m = macdLine[targetIdx];
            if (m !== null) macdHist[targetIdx] = m - sig;
        }
    }
    return { macdLine, macdSignal, macdHist };
}
