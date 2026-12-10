import type { Candle } from "./indicators.ts";
import type { ZoneLiquidityReport } from "./zones.ts";

export const CandlestickConfirmationState = {
    PROVISIONAL: "PROVISIONAL",
    CONFIRMED: "CONFIRMED"
} as const;
export type CandlestickConfirmationState = (typeof CandlestickConfirmationState)[keyof typeof CandlestickConfirmationState];

export interface CandleMetrics {
    open: number;
    high: number;
    low: number;
    close: number;
    body: number;
    upperWick: number;
    lowerWick: number;
    range: number;
    bodyRatio: number;
    upperWickRatio: number;
    lowerWickRatio: number;
    volumeRatio: number;
    isBullish: boolean;
}

export const CandlestickPatternKind = {
    HAMMER: "HAMMER",
    INVERTED_HAMMER: "INVERTED_HAMMER",
    SHOOTING_STAR: "SHOOTING_STAR",
    HANGING_MAN: "HANGING_MAN",
    BULLISH_ENGULFING: "BULLISH_ENGULFING",
    BEARISH_ENGULFING: "BEARISH_ENGULFING",
    MORNING_STAR: "MORNING_STAR",
    EVENING_STAR: "EVENING_STAR",
    PIERCING_PATTERN: "PIERCING_PATTERN",
    DARK_CLOUD_COVER: "DARK_CLOUD_COVER",
    TWEEZER_BOTTOM: "TWEEZER_BOTTOM",
    TWEEZER_TOP: "TWEEZER_TOP",
    THREE_WHITE_SOLDIERS: "THREE_WHITE_SOLDIERS",
    THREE_BLACK_CROWS: "THREE_BLACK_CROWS",
    BULLISH_PIN_BAR: "BULLISH_PIN_BAR",
    BEARISH_PIN_BAR: "BEARISH_PIN_BAR",
    DOJI: "DOJI",
    DRAGONFLY_DOJI: "DRAGONFLY_DOJI",
    GRAVESTONE_DOJI: "GRAVESTONE_DOJI",
    SPINNING_TOP: "SPINNING_TOP",
    INSIDE_BAR: "INSIDE_BAR",
    OUTSIDE_BAR: "OUTSIDE_BAR",
    BULLISH_HARAMI: "BULLISH_HARAMI",
    BEARISH_HARAMI: "BEARISH_HARAMI",
    BULLISH_HARAMI_CROSS: "BULLISH_HARAMI_CROSS",
    BEARISH_HARAMI_CROSS: "BEARISH_HARAMI_CROSS",
    BULLISH_MARUBOZU: "BULLISH_MARUBOZU",
    BEARISH_MARUBOZU: "BEARISH_MARUBOZU"
} as const;
export type CandlestickPatternKind = (typeof CandlestickPatternKind)[keyof typeof CandlestickPatternKind];

export interface DetectedCandlestickPattern {
    kind: CandlestickPatternKind;
    isBullish: boolean;
    barIndex: number;
    closedAtMillis: number;
    contextZoneNote: string | null;
    volumeRatio: number;
    qualityScore: number;
    confirmationState?: CandlestickConfirmationState;
    metrics?: CandleMetrics;
}

export const ChartPatternKind = {
    HEAD_AND_SHOULDERS: "HEAD_AND_SHOULDERS",
    INVERSE_HEAD_AND_SHOULDERS: "INVERSE_HEAD_AND_SHOULDERS",
    DOUBLE_TOP: "DOUBLE_TOP",
    DOUBLE_BOTTOM: "DOUBLE_BOTTOM",
    TRIPLE_TOP: "TRIPLE_TOP",
    TRIPLE_BOTTOM: "TRIPLE_BOTTOM",
    RISING_WEDGE: "RISING_WEDGE",
    FALLING_WEDGE: "FALLING_WEDGE",
    ASCENDING_TRIANGLE: "ASCENDING_TRIANGLE",
    DESCENDING_TRIANGLE: "DESCENDING_TRIANGLE",
    SYMMETRICAL_TRIANGLE: "SYMMETRICAL_TRIANGLE",
    BULL_PENNANT: "BULL_PENNANT",
    BEAR_PENNANT: "BEAR_PENNANT",
    RECTANGLE_CONTINUATION: "RECTANGLE_CONTINUATION",
    DIAMOND_TOP: "DIAMOND_TOP",
    DIAMOND_BOTTOM: "DIAMOND_BOTTOM",
    BULL_FLAG: "BULL_FLAG",
    BEAR_FLAG: "BEAR_FLAG",
    CUP_AND_HANDLE: "CUP_AND_HANDLE",
    ROUNDED_BOTTOM: "ROUNDED_BOTTOM",
    ROUNDED_TOP: "ROUNDED_TOP"
} as const;
export type ChartPatternKind = (typeof ChartPatternKind)[keyof typeof ChartPatternKind];

export const PatternState = {
    FORMING_UNCONFIRMED: "FORMING_UNCONFIRMED",
    CONFIRMED_BREAKOUT: "CONFIRMED_BREAKOUT",
    RETESTING_BREAKOUT: "RETESTING_BREAKOUT",
    INVALIDATED: "INVALIDATED"
} as const;
export type PatternState = (typeof PatternState)[keyof typeof PatternState];

export interface DetectedChartPattern {
    kind: ChartPatternKind;
    directionIsShort: boolean;
    state: PatternState;
    timeframe: string;
    startIndex: number;
    endIndex: number;
    confirmedAtMillis: number;
    priorTrendVerified: boolean;
    upperBoundary: number;
    lowerBoundary: number;
    breakoutLevel: number;
    invalidationLevel: number;
    targetProjection: number;
    volumeConfirmed: boolean;
    qualityScore: number;
    summary: string;
}

export interface PatternDetectionReport {
    chartPatterns: DetectedChartPattern[];
    candlestickPatterns: DetectedCandlestickPattern[];
    primaryConfirmedPattern: DetectedChartPattern | null;
    summary: string;
}

export function detectCandlestickPatterns(
    candles: Candle[],
    atr: number,
    volumeSma20: (number | null)[],
    evalIndex = candles.length - 1,
    zoneReport?: ZoneLiquidityReport
): DetectedCandlestickPattern[] {
    if (candles.length < 12 || evalIndex < 10 || evalIndex > candles.length - 1) return [];

    const c = candles[evalIndex];
    const prev = candles[evalIndex - 1];
    const prev2 = candles[evalIndex - 2];
    const safeAtr = Math.max(atr, c.close * 0.001);
    const volSma = volumeSma20[evalIndex] ?? c.volume;
    const volRatio = volSma > 0 ? c.volume / volSma : 1.0;

    const priorStart = Math.max(0, evalIndex - 8);
    const priorDelta = prev.close - candles[priorStart].open;
    const hadDowntrend = priorDelta <= -safeAtr * 0.6;
    const hadUptrend = priorDelta >= safeAtr * 0.6;

    const range = Math.max(1e-9, c.high - c.low);
    const body = Math.abs(c.close - c.open);
    const bodyRatio = body / range;
    const upperWick = c.high - Math.max(c.open, c.close);
    const lowerWick = Math.min(c.open, c.close) - c.low;

    const nearSupport = zoneReport?.nearestSupportZone ? zoneReport.nearestSupportZone.distanceAtr <= 1.0 : false;
    const nearResistance = zoneReport?.nearestResistanceZone ? zoneReport.nearestResistanceZone.distanceAtr <= 1.0 : false;

    function score(base: number, isBullish: boolean): number {
        let s = base;
        if (volRatio >= 1.3) s += 8;
        else if (volRatio >= 1.1) s += 4;
        if ((isBullish && nearSupport) || (!isBullish && nearResistance)) s += 10;
        return Math.max(40, Math.min(96, s));
    }

    const detected: DetectedCandlestickPattern[] = [];
    const isBull = c.close >= c.open;
    const prevIsBull = prev.close >= prev.open;
    const prev2IsBull = prev2.close >= prev2.open;

    // 1. Hammer
    if (hadDowntrend &&
        lowerWick >= Math.max(body * 2.0, safeAtr * 0.40) &&
        upperWick <= range * 0.18 &&
        body > 0 &&
        (c.close - c.low) / range >= 0.62
    ) {
        detected.push({
            kind: CandlestickPatternKind.HAMMER,
            isBullish: true,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearSupport ? "At Support Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(72, true)
        });
    }

    // 2. Inverted Hammer
    if (hadDowntrend &&
        upperWick >= Math.max(body * 2.0, safeAtr * 0.40) &&
        lowerWick <= range * 0.18 &&
        body > 0 &&
        (c.high - c.close) / range >= 0.55
    ) {
        detected.push({
            kind: CandlestickPatternKind.INVERTED_HAMMER,
            isBullish: true,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearSupport ? "At Support Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(64, true)
        });
    }

    // 3. Shooting Star
    if (hadUptrend &&
        upperWick >= Math.max(body * 2.0, safeAtr * 0.40) &&
        lowerWick <= range * 0.18 &&
        body > 0 &&
        (c.high - c.close) / range >= 0.62
    ) {
        detected.push({
            kind: CandlestickPatternKind.SHOOTING_STAR,
            isBullish: false,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearResistance ? "At Resistance Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(72, false)
        });
    }

    // 4. Hanging Man
    if (hadUptrend &&
        lowerWick >= Math.max(body * 2.0, safeAtr * 0.40) &&
        upperWick <= range * 0.18 &&
        body > 0
    ) {
        detected.push({
            kind: CandlestickPatternKind.HANGING_MAN,
            isBullish: false,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearResistance ? "At Resistance Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(62, false)
        });
    }

    // 5. Bullish Engulfing
    const prevBody = Math.abs(prev.close - prev.open);
    if (isBull && !prevIsBull &&
        c.open <= prev.close * 1.001 &&
        c.close >= prev.open &&
        body > prevBody * 1.05 &&
        body >= safeAtr * 0.35
    ) {
        detected.push({
            kind: CandlestickPatternKind.BULLISH_ENGULFING,
            isBullish: true,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearSupport ? "At Support Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(78, true)
        });
    }

    // 6. Bearish Engulfing
    if (!isBull && prevIsBull &&
        c.open >= prev.close * 0.999 &&
        c.close <= prev.open &&
        body > prevBody * 1.05 &&
        body >= safeAtr * 0.35
    ) {
        detected.push({
            kind: CandlestickPatternKind.BEARISH_ENGULFING,
            isBullish: false,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearResistance ? "At Resistance Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(78, false)
        });
    }

    // 7. Morning Star
    const b2 = Math.abs(prev2.close - prev2.open);
    const r1 = Math.max(1e-9, prev.high - prev.low);
    const b1 = Math.abs(prev.close - prev.open);
    const prev2Mid = (prev2.open + prev2.close) * 0.5;
    if (!prev2IsBull && b2 >= safeAtr * 0.45 &&
        b1 <= b2 * 0.45 && (b1 / r1) <= 0.45 &&
        isBull && body >= safeAtr * 0.40 && c.close >= prev2Mid
    ) {
        detected.push({
            kind: CandlestickPatternKind.MORNING_STAR,
            isBullish: true,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearSupport ? "At Support Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(82, true)
        });
    }

    // 8. Evening Star
    if (prev2IsBull && b2 >= safeAtr * 0.45 &&
        b1 <= b2 * 0.45 && (b1 / r1) <= 0.45 &&
        !isBull && body >= safeAtr * 0.40 && c.close <= prev2Mid
    ) {
        detected.push({
            kind: CandlestickPatternKind.EVENING_STAR,
            isBullish: false,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearResistance ? "At Resistance Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(82, false)
        });
    }

    // 9. Three White Soldiers
    if (prev2IsBull && prevIsBull && isBull &&
        prev.close > prev2.close && c.close > prev.close &&
        prev.open >= prev2.open && c.open >= prev.open &&
        b2 >= safeAtr * 0.35 && prevBody >= safeAtr * 0.35 && body >= safeAtr * 0.35 &&
        upperWick <= range * 0.25
    ) {
        detected.push({
            kind: CandlestickPatternKind.THREE_WHITE_SOLDIERS,
            isBullish: true,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearSupport ? "At Support Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(80, true)
        });
    }

    // 10. Three Black Crows
    if (!prev2IsBull && !prevIsBull && !isBull &&
        prev.close < prev2.close && c.close < prev.close &&
        prev.open <= prev2.open && c.open <= prev.open &&
        b2 >= safeAtr * 0.35 && prevBody >= safeAtr * 0.35 && body >= safeAtr * 0.35 &&
        lowerWick <= range * 0.25
    ) {
        detected.push({
            kind: CandlestickPatternKind.THREE_BLACK_CROWS,
            isBullish: false,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearResistance ? "At Resistance Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(80, false)
        });
    }

    // 11. Pin Bar
    if (lowerWick >= Math.max(body * 2.0, safeAtr * 0.45) &&
        upperWick <= range * 0.25 &&
        (c.close - c.low) / range >= 0.60 &&
        !detected.some(d => d.kind === CandlestickPatternKind.HAMMER)
    ) {
        detected.push({
            kind: CandlestickPatternKind.BULLISH_PIN_BAR,
            isBullish: true,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearSupport ? "At Support Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(70, true)
        });
    }
    if (upperWick >= Math.max(body * 2.0, safeAtr * 0.45) &&
        lowerWick <= range * 0.25 &&
        (c.high - c.close) / range >= 0.60 &&
        !detected.some(d => d.kind === CandlestickPatternKind.SHOOTING_STAR)
    ) {
        detected.push({
            kind: CandlestickPatternKind.BEARISH_PIN_BAR,
            isBullish: false,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearResistance ? "At Resistance Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(70, false)
        });
    }

    // 12. Marubozu
    if (isBull && bodyRatio >= 0.72 && body >= safeAtr * 0.85) {
        detected.push({
            kind: CandlestickPatternKind.BULLISH_MARUBOZU,
            isBullish: true,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearSupport ? "At Support Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(74, true)
        });
    } else if (!isBull && bodyRatio >= 0.72 && body >= safeAtr * 0.85) {
        detected.push({
            kind: CandlestickPatternKind.BEARISH_MARUBOZU,
            isBullish: false,
            barIndex: evalIndex,
            closedAtMillis: c.closeTime,
            contextZoneNote: nearResistance ? "At Resistance Zone" : null,
            volumeRatio: volRatio,
            qualityScore: score(74, false)
        });
    }

    return detected.sort((a, b) => b.qualityScore - a.qualityScore);
}

function priorMovePct(candles: Candle[], anchorIdx: number): number {
    const lookback = Math.max(0, anchorIdx - 14);
    const base = candles[lookback].close;
    if (base <= 0.0 || anchorIdx <= lookback) return 0.0;
    return (candles[anchorIdx].close - base) / base;
}

interface FlagCandidate {
    isShort: boolean;
    poleStart: number;
    poleStartPrice: number;
    polePeakIdx: number;
    polePeakPrice: number;
    upperBound: number;
    lowerBound: number;
}

function detectFlagPattern(candles: Candle[], evalIndex: number, safeAtr: number): FlagCandidate | null {
    if (evalIndex < 16) return null;
    const flagBars = 6;
    const poleLen = 6;
    const flagStart = evalIndex - flagBars;
    const poleStart = Math.max(0, flagStart - poleLen);
    const poleSlice = candles.slice(poleStart, flagStart + 1);
    const flagSlice = candles.slice(flagStart, evalIndex + 1);

    const poleLow = Math.min(...poleSlice.map(c => c.low));
    const poleHigh = Math.max(...poleSlice.map(c => c.high));
    const poleSpan = poleHigh - poleLow;
    if (poleSpan < safeAtr * 2.2) return null;

    const flagWithoutLast = flagSlice.slice(0, -1);
    const flagHigh = Math.max(...flagWithoutLast.map(c => c.high));
    const flagLow = Math.min(...flagWithoutLast.map(c => c.low));
    const flagSpan = flagHigh - flagLow;
    if (flagSpan > poleSpan * 0.55) return null;

    const isBullPole = candles[flagStart].close > candles[poleStart].open + safeAtr * 1.6 &&
        flagLow >= poleLow + poleSpan * 0.45;
    const isBearPole = candles[flagStart].close < candles[poleStart].open - safeAtr * 1.6 &&
        flagHigh <= poleHigh - poleSpan * 0.45;

    if (isBullPole) {
        return {
            isShort: false,
            poleStart,
            poleStartPrice: poleLow,
            polePeakIdx: flagStart,
            polePeakPrice: poleHigh,
            upperBound: flagHigh,
            lowerBound: flagLow
        };
    }
    if (isBearPole) {
        return {
            isShort: true,
            poleStart,
            poleStartPrice: poleHigh,
            polePeakIdx: flagStart,
            polePeakPrice: poleLow,
            upperBound: flagHigh,
            lowerBound: flagLow
        };
    }
    return null;
}

interface SaucerCandidate {
    kind: ChartPatternKind;
    isShort: boolean;
    startIdx: number;
    midIdx: number;
    midPrice: number;
    rimA: number;
    upperBound: number;
    lowerBound: number;
    breakoutLevel: number;
    invalidationLevel: number;
}

function detectSaucerOrCupPattern(candles: Candle[], evalIndex: number, safeAtr: number): SaucerCandidate | null {
    if (evalIndex < 30) return null;
    const start = Math.max(0, evalIndex - 32);
    const slice = candles.slice(start, evalIndex + 1);
    const q1 = slice.slice(0, 8);
    const mid = slice.slice(8, slice.length - 8);
    const q3 = slice.slice(-8);
    if (mid.length === 0) return null;

    const rimLeftHigh = Math.max(...q1.map(c => c.high));
    const q3WithoutLast = q3.slice(0, -1);
    const rimRightHigh = Math.max(...q3WithoutLast.map(c => c.high));
    const midLow = Math.min(...mid.map(c => c.low));
    const tol = safeAtr * 0.85;

    if (Math.abs(rimLeftHigh - rimRightHigh) <= tol &&
        Math.min(rimLeftHigh, rimRightHigh) - midLow >= safeAtr * 1.8 &&
        candles[evalIndex].close >= rimRightHigh * 0.992
    ) {
        const rim = Math.max(rimLeftHigh, rimRightHigh);
        const q3MinLow = Math.min(...q3WithoutLast.map(c => c.low));
        const hasHandle = q3MinLow < rim - safeAtr * 0.35 &&
            q3MinLow > midLow + (rim - midLow) * 0.45;
        return {
            kind: hasHandle ? ChartPatternKind.CUP_AND_HANDLE : ChartPatternKind.ROUNDED_BOTTOM,
            isShort: false,
            startIdx: start,
            midIdx: start + 16,
            midPrice: midLow,
            rimA: rimLeftHigh,
            upperBound: rim,
            lowerBound: midLow,
            breakoutLevel: rim,
            invalidationLevel: hasHandle ? q3MinLow - safeAtr * 0.2 : midLow
        };
    }

    const rimLeftLow = Math.min(...q1.map(c => c.low));
    const rimRightLow = Math.min(...q3WithoutLast.map(c => c.low));
    const midHigh = Math.max(...mid.map(c => c.high));
    if (Math.abs(rimLeftLow - rimRightLow) <= tol &&
        midHigh - Math.max(rimLeftLow, rimRightLow) >= safeAtr * 1.8 &&
        candles[evalIndex].close <= rimRightLow * 1.008
    ) {
        const rim = Math.min(rimLeftLow, rimRightLow);
        return {
            kind: ChartPatternKind.ROUNDED_TOP,
            isShort: true,
            startIdx: start,
            midIdx: start + 16,
            midPrice: midHigh,
            rimA: rimLeftLow,
            upperBound: midHigh,
            lowerBound: rim,
            breakoutLevel: rim,
            invalidationLevel: midHigh
        };
    }
    return null;
}

export function detectChartPatterns(
    candles: Candle[],
    timeframe: string,
    atr: number,
    volumeSma20: (number | null)[],
    _pivotHighs: [number, number][] = [],
    _pivotLows: [number, number][] = [],
    evalIndex = candles.length - 1
): DetectedChartPattern[] {
    if (candles.length < 35 || evalIndex < 34 || evalIndex > candles.length - 1) return [];

    const LEFT_BARS = 3;
    const RIGHT_BARS = 2;
    const safeAtr = Math.max(atr, candles[evalIndex].close * 0.001);
    const lookbackStart = Math.max(LEFT_BARS, evalIndex - 110);
    const maxPivotIdx = Math.max(lookbackStart, evalIndex - RIGHT_BARS);

    const pivotHighs: [number, number][] = [];
    const pivotLows: [number, number][] = [];
    for (let p = lookbackStart; p <= maxPivotIdx; p++) {
        const h = candles[p].high;
        const l = candles[p].low;
        let isHigh = true;
        let isLow = true;
        for (let k = 1; k <= LEFT_BARS; k++) {
            if (h < candles[p - k].high) isHigh = false;
            if (l > candles[p - k].low) isLow = false;
        }
        for (let k = 1; k <= RIGHT_BARS; k++) {
            if (h <= candles[p + k].high) isHigh = false;
            if (l >= candles[p + k].low) isLow = false;
        }
        if (isHigh) pivotHighs.push([p, h]);
        if (isLow) pivotLows.push([p, l]);
    }

    const patterns: DetectedChartPattern[] = [];
    const currentClose = candles[evalIndex].close;
    const volSma = volumeSma20[evalIndex] ?? candles[evalIndex].volume;
    const breakVolRatio = volSma > 0 ? candles[evalIndex].volume / volSma : 1.0;

    function buildPattern(
        kind: ChartPatternKind,
        isShort: boolean,
        startIndex: number,
        upperBound: number,
        lowerBound: number,
        breakoutLevel: number,
        invalidationLevel: number,
        height: number,
        priorTrendOk: boolean,
        rawQuality: number
    ): DetectedChartPattern {
        const confirmedBreak = !isShort
            ? currentClose > breakoutLevel + safeAtr * 0.08
            : currentClose < breakoutLevel - safeAtr * 0.08;
        const invalidated = !isShort
            ? currentClose < invalidationLevel
            : currentClose > invalidationLevel;
        const state = invalidated
            ? PatternState.INVALIDATED
            : confirmedBreak
            ? PatternState.CONFIRMED_BREAKOUT
            : PatternState.FORMING_UNCONFIRMED;
        const target = !isShort
            ? breakoutLevel + Math.max(height, safeAtr * 1.2)
            : Math.max(breakoutLevel * 0.2, breakoutLevel - Math.max(height, safeAtr * 1.2));
        const volOk = breakVolRatio >= 1.15;
        const q = Math.max(25, Math.min(97, rawQuality + (priorTrendOk ? 12 : -10) + (volOk && confirmedBreak ? 10 : 0) + (confirmedBreak ? 8 : 0)));

        return {
            kind,
            directionIsShort: isShort,
            state,
            timeframe,
            startIndex: Math.max(0, startIndex),
            endIndex: evalIndex,
            confirmedAtMillis: candles[evalIndex].closeTime,
            priorTrendVerified: priorTrendOk,
            upperBoundary: upperBound,
            lowerBoundary: lowerBound,
            breakoutLevel,
            invalidationLevel,
            targetProjection: target,
            volumeConfirmed: volOk,
            qualityScore: q,
            summary: `${kind} (${state}, Q:${q}/100)`
        };
    }

    // 1. Head & Shoulders / Triple Top / Double Top
    if (pivotHighs.length >= 3) {
        const h1 = pivotHighs[pivotHighs.length - 3];
        const h2 = pivotHighs[pivotHighs.length - 2];
        const h3 = pivotHighs[pivotHighs.length - 1];
        const tol = Math.max(safeAtr * 0.6, h2[1] * 0.008);
        const lBetween1 = pivotLows.filter(p => p[0] >= h1[0] && p[0] <= h2[0]).sort((a, b) => a[1] - b[1])[0] ?? null;
        const lBetween2 = pivotLows.filter(p => p[0] >= h2[0] && p[0] <= h3[0]).sort((a, b) => a[1] - b[1])[0] ?? null;
        const neckline = (lBetween1 && lBetween2)
            ? (lBetween1[1] + lBetween2[1]) * 0.5
            : Math.min(...candles.slice(h1[0], h3[0] + 1).map(c => c.low));
        const priorUp = priorMovePct(candles, h1[0]) > 0.008;

        if (h2[1] > h1[1] + tol * 0.5 && h2[1] > h3[1] + tol * 0.5 && Math.abs(h1[1] - h3[1]) <= tol * 2.2) {
            const height = Math.max(safeAtr, h2[1] - neckline);
            patterns.push(buildPattern(
                ChartPatternKind.HEAD_AND_SHOULDERS,
                true,
                h1[0],
                h2[1],
                neckline,
                neckline,
                h3[1] + safeAtr * 0.25,
                height,
                priorUp,
                70
            ));
        } else if (Math.abs(h1[1] - h2[1]) <= tol && Math.abs(h2[1] - h3[1]) <= tol && (Math.max(h1[1], h3[1]) - neckline) >= safeAtr * 1.2) {
            const topMax = Math.max(h1[1], h2[1], h3[1]);
            patterns.push(buildPattern(
                ChartPatternKind.TRIPLE_TOP,
                true,
                h1[0],
                topMax,
                neckline,
                neckline,
                topMax + safeAtr * 0.25,
                topMax - neckline,
                priorUp,
                68
            ));
        }
    }
    if (pivotHighs.length >= 2) {
        const h1 = pivotHighs[pivotHighs.length - 2];
        const h2 = pivotHighs[pivotHighs.length - 1];
        const tol = Math.max(safeAtr * 0.5, h1[1] * 0.006);
        if (h2[0] - h1[0] >= 5 && Math.abs(h1[1] - h2[1]) <= tol) {
            const neckline = Math.min(...candles.slice(h1[0], h2[0] + 1).map(c => c.low));
            const topMax = Math.max(h1[1], h2[1]);
            if (topMax - neckline >= safeAtr * 1.1) {
                const priorUp = priorMovePct(candles, h1[0]) > 0.006;
                patterns.push(buildPattern(
                    ChartPatternKind.DOUBLE_TOP,
                    true,
                    h1[0],
                    topMax,
                    neckline,
                    neckline,
                    topMax + safeAtr * 0.25,
                    topMax - neckline,
                    priorUp,
                    66
                ));
            }
        }
    }

    // 2. Inverse Head & Shoulders / Triple Bottom / Double Bottom
    if (pivotLows.length >= 3) {
        const l1 = pivotLows[pivotLows.length - 3];
        const l2 = pivotLows[pivotLows.length - 2];
        const l3 = pivotLows[pivotLows.length - 1];
        const tol = Math.max(safeAtr * 0.6, l2[1] * 0.008);
        const hBetween1 = pivotHighs.filter(p => p[0] >= l1[0] && p[0] <= l2[0]).sort((a, b) => b[1] - a[1])[0] ?? null;
        const hBetween2 = pivotHighs.filter(p => p[0] >= l2[0] && p[0] <= l3[0]).sort((a, b) => b[1] - a[1])[0] ?? null;
        const neckline = (hBetween1 && hBetween2)
            ? (hBetween1[1] + hBetween2[1]) * 0.5
            : Math.max(...candles.slice(l1[0], l3[0] + 1).map(c => c.high));
        const priorDown = priorMovePct(candles, l1[0]) < -0.008;

        if (l2[1] < l1[1] - tol * 0.5 && l2[1] < l3[1] - tol * 0.5 && Math.abs(l1[1] - l3[1]) <= tol * 2.2) {
            const height = Math.max(safeAtr, neckline - l2[1]);
            patterns.push(buildPattern(
                ChartPatternKind.INVERSE_HEAD_AND_SHOULDERS,
                false,
                l1[0],
                neckline,
                l2[1],
                neckline,
                l3[1] - safeAtr * 0.25,
                height,
                priorDown,
                70
            ));
        } else if (Math.abs(l1[1] - l2[1]) <= tol && Math.abs(l2[1] - l3[1]) <= tol && (neckline - Math.min(l1[1], l3[1])) >= safeAtr * 1.2) {
            const botMin = Math.min(l1[1], l2[1], l3[1]);
            patterns.push(buildPattern(
                ChartPatternKind.TRIPLE_BOTTOM,
                false,
                l1[0],
                neckline,
                botMin,
                neckline,
                botMin - safeAtr * 0.25,
                neckline - botMin,
                priorDown,
                68
            ));
        }
    }
    if (pivotLows.length >= 2) {
        const l1 = pivotLows[pivotLows.length - 2];
        const l2 = pivotLows[pivotLows.length - 1];
        const tol = Math.max(safeAtr * 0.5, l1[1] * 0.006);
        if (l2[0] - l1[0] >= 5 && Math.abs(l1[1] - l2[1]) <= tol) {
            const neckline = Math.max(...candles.slice(l1[0], l2[0] + 1).map(c => c.high));
            const botMin = Math.min(l1[1], l2[1]);
            if (neckline - botMin >= safeAtr * 1.1) {
                const priorDown = priorMovePct(candles, l1[0]) < -0.006;
                patterns.push(buildPattern(
                    ChartPatternKind.DOUBLE_BOTTOM,
                    false,
                    l1[0],
                    neckline,
                    botMin,
                    neckline,
                    botMin - safeAtr * 0.25,
                    neckline - botMin,
                    priorDown,
                    66
                ));
            }
        }
    }

    // 3. Triangles, Wedges, Rectangles & Diamonds
    if (pivotHighs.length >= 2 && pivotLows.length >= 2) {
        const h1 = pivotHighs[pivotHighs.length - 2];
        const h2 = pivotHighs[pivotHighs.length - 1];
        const l1 = pivotLows[pivotLows.length - 2];
        const l2 = pivotLows[pivotLows.length - 1];
        const startIdx = Math.min(h1[0], l1[0]);
        const dxH = Math.max(1, h2[0] - h1[0]);
        const dxL = Math.max(1, l2[0] - l1[0]);

        const upperSlope = (h2[1] - h1[1]) / dxH;
        const lowerSlope = (l2[1] - l1[1]) / dxL;
        const upperNow = h2[1] + upperSlope * (evalIndex - h2[0]);
        const lowerNow = l2[1] + lowerSlope * (evalIndex - l2[0]);
        const flatThresh = (safeAtr * 0.08) / Math.max(dxH, dxL);
        const patternHeight = Math.max(h1[1], h2[1]) - Math.min(l1[1], l2[1]);

        if (patternHeight >= safeAtr * 0.9 && upperNow > lowerNow) {
            const upperFlat = Math.abs(upperSlope) <= flatThresh;
            const lowerFlat = Math.abs(lowerSlope) <= flatThresh;
            const upperUp = upperSlope > flatThresh;
            const upperDown = upperSlope < -flatThresh;
            const lowerUp = lowerSlope > flatThresh;
            const lowerDown = lowerSlope < -flatThresh;
            const priorMove = priorMovePct(candles, startIdx);

            if (upperFlat && lowerUp) {
                const res = Math.max(h1[1], h2[1]);
                patterns.push(buildPattern(
                    ChartPatternKind.ASCENDING_TRIANGLE,
                    false,
                    startIdx,
                    res,
                    lowerNow,
                    res,
                    l2[1] - safeAtr * 0.25,
                    patternHeight,
                    priorMove >= 0.0,
                    70
                ));
            } else if (upperDown && lowerFlat) {
                const sup = Math.min(l1[1], l2[1]);
                patterns.push(buildPattern(
                    ChartPatternKind.DESCENDING_TRIANGLE,
                    true,
                    startIdx,
                    upperNow,
                    sup,
                    sup,
                    h2[1] + safeAtr * 0.25,
                    patternHeight,
                    priorMove <= 0.0,
                    70
                ));
            } else if (upperUp && lowerUp && lowerSlope > upperSlope * 1.15) {
                patterns.push(buildPattern(
                    ChartPatternKind.RISING_WEDGE,
                    true,
                    startIdx,
                    upperNow,
                    lowerNow,
                    lowerNow,
                    Math.max(h2[1], upperNow) + safeAtr * 0.2,
                    patternHeight,
                    priorMove > 0.005,
                    67
                ));
            } else if (upperDown && lowerDown && Math.abs(upperSlope) > Math.abs(lowerSlope) * 1.15) {
                patterns.push(buildPattern(
                    ChartPatternKind.FALLING_WEDGE,
                    false,
                    startIdx,
                    upperNow,
                    lowerNow,
                    upperNow,
                    Math.min(l2[1], lowerNow) - safeAtr * 0.2,
                    patternHeight,
                    priorMove < -0.005,
                    67
                ));
            } else if (upperDown && lowerUp) {
                const bullBreak = currentClose > upperNow + safeAtr * 0.08;
                const bearBreak = currentClose < lowerNow - safeAtr * 0.08;
                const isShort = bullBreak ? false : bearBreak ? true : priorMove < 0.0;
                const spanBars = evalIndex - startIdx;
                const isPennant = spanBars <= 18 && Math.abs(priorMove) >= 0.015;
                const kind = isPennant && !isShort
                    ? ChartPatternKind.BULL_PENNANT
                    : isPennant && isShort
                    ? ChartPatternKind.BEAR_PENNANT
                    : ChartPatternKind.SYMMETRICAL_TRIANGLE;
                patterns.push(buildPattern(
                    kind,
                    isShort,
                    startIdx,
                    upperNow,
                    lowerNow,
                    !isShort ? upperNow : lowerNow,
                    !isShort ? l2[1] - safeAtr * 0.2 : h2[1] + safeAtr * 0.2,
                    patternHeight,
                    Math.abs(priorMove) > 0.004,
                    isPennant ? 71 : 65
                ));
            } else if (upperFlat && lowerFlat) {
                const top = Math.max(h1[1], h2[1]);
                const bot = Math.min(l1[1], l2[1]);
                const isShort = currentClose < bot || (currentClose <= top && priorMove < 0.0);
                patterns.push(buildPattern(
                    ChartPatternKind.RECTANGLE_CONTINUATION,
                    isShort,
                    startIdx,
                    top,
                    bot,
                    !isShort ? top : bot,
                    !isShort ? bot - safeAtr * 0.2 : top + safeAtr * 0.2,
                    top - bot,
                    Math.abs(priorMove) > 0.004,
                    64
                ));
            }
        }

        if (pivotHighs.length >= 3 && pivotLows.length >= 3) {
            const ph = pivotHighs.slice(-3);
            const pl = pivotLows.slice(-3);
            const midSpan = ph[1][1] - pl[1][1];
            const firstSpan = ph[0][1] - pl[0][1];
            const lastSpan = ph[2][1] - pl[2][1];
            if (midSpan > firstSpan * 1.15 && midSpan > lastSpan * 1.15) {
                const priorMove = priorMovePct(candles, Math.min(ph[0][0], pl[0][0]));
                const isTop = priorMove > 0.008;
                const top = ph[1][1];
                const bot = pl[1][1];
                patterns.push(buildPattern(
                    isTop ? ChartPatternKind.DIAMOND_TOP : ChartPatternKind.DIAMOND_BOTTOM,
                    isTop,
                    Math.min(ph[0][0], pl[0][0]),
                    top,
                    bot,
                    isTop ? pl[2][1] : ph[2][1],
                    isTop ? top + safeAtr * 0.2 : bot - safeAtr * 0.2,
                    top - bot,
                    Math.abs(priorMove) > 0.008,
                    62
                ));
            }
        }
    }

    // 4. Bull Flag & Bear Flag
    const flag = detectFlagPattern(candles, evalIndex, safeAtr);
    if (flag) {
        patterns.push(buildPattern(
            flag.isShort ? ChartPatternKind.BEAR_FLAG : ChartPatternKind.BULL_FLAG,
            flag.isShort,
            flag.poleStart,
            flag.upperBound,
            flag.lowerBound,
            flag.isShort ? flag.lowerBound : flag.upperBound,
            flag.isShort ? flag.upperBound + safeAtr * 0.2 : flag.lowerBound - safeAtr * 0.2,
            Math.abs(flag.polePeakPrice - flag.poleStartPrice),
            true,
            72
        ));
    }

    // 5. Rounded Bottom / Top & Cup & Handle
    const saucer = detectSaucerOrCupPattern(candles, evalIndex, safeAtr);
    if (saucer) {
        patterns.push(buildPattern(
            saucer.kind,
            saucer.isShort,
            saucer.startIdx,
            saucer.upperBound,
            saucer.lowerBound,
            saucer.breakoutLevel,
            saucer.invalidationLevel,
            Math.abs(saucer.upperBound - saucer.lowerBound),
            true,
            65
        ));
    }

    const seenKinds = new Set<ChartPatternKind>();
    const deduped: DetectedChartPattern[] = [];
    for (const p of patterns) {
        if (!seenKinds.has(p.kind)) {
            seenKinds.add(p.kind);
            deduped.push(p);
        }
    }

    return deduped.sort((a, b) => {
        const invDiff = (a.state === PatternState.INVALIDATED ? 1 : 0) - (b.state === PatternState.INVALIDATED ? 1 : 0);
        if (invDiff !== 0) return invDiff;
        const aUnconf = a.state !== PatternState.CONFIRMED_BREAKOUT && a.state !== PatternState.RETESTING_BREAKOUT ? 1 : 0;
        const bUnconf = b.state !== PatternState.CONFIRMED_BREAKOUT && b.state !== PatternState.RETESTING_BREAKOUT ? 1 : 0;
        if (aUnconf !== bUnconf) return aUnconf - bUnconf;
        return b.qualityScore - a.qualityScore;
    });
}
