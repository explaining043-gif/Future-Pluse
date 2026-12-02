import type { Candle } from "./indicators.ts";
import type { ZoneLiquidityReport } from "./zones.ts";

export const CandlestickPatternKind = {
    HAMMER: "HAMMER",
    INVERTED_HAMMER: "INVERTED_HAMMER",
    SHOOTING_STAR: "SHOOTING_STAR",
    HANGING_MAN: "HANGING_MAN",
    BULLISH_ENGULFING: "BULLISH_ENGULFING",
    BEARISH_ENGULFING: "BEARISH_ENGULFING",
    MORNING_STAR: "MORNING_STAR",
    EVENING_STAR: "EVENING_STAR",
    THREE_WHITE_SOLDIERS: "THREE_WHITE_SOLDIERS",
    THREE_BLACK_CROWS: "THREE_BLACK_CROWS",
    BULLISH_PIN_BAR: "BULLISH_PIN_BAR",
    BEARISH_PIN_BAR: "BEARISH_PIN_BAR",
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
    BULL_FLAG: "BULL_FLAG",
    BEAR_FLAG: "BEAR_FLAG"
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

export function detectChartPatterns(
    candles: Candle[],
    timeframe: string,
    atr: number,
    volumeSma20: (number | null)[],
    pivotHighs: [number, number][],
    pivotLows: [number, number][],
    evalIndex = candles.length - 1
): DetectedChartPattern[] {
    if (candles.length < 35 || evalIndex < 34 || evalIndex > candles.length - 1) return [];

    const safeAtr = Math.max(atr, candles[evalIndex].close * 0.001);
    const patterns: DetectedChartPattern[] = [];
    const currentClose = candles[evalIndex].close;
    const volSma = volumeSma20[evalIndex] ?? candles[evalIndex].volume;
    const breakVolRatio = volSma > 0 ? candles[evalIndex].volume / volSma : 1.0;

    function buildPattern(
        kind: ChartPatternKind,
        isShort: boolean,
        startIndex: number,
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
            breakoutLevel,
            invalidationLevel,
            targetProjection: target,
            volumeConfirmed: volOk,
            qualityScore: q,
            summary: `${kind} (${state}, Q:${q}/100)`
        };
    }

    // Double Top
    if (pivotHighs.length >= 2) {
        const h1 = pivotHighs[pivotHighs.length - 2];
        const h2 = pivotHighs[pivotHighs.length - 1];
        const tol = Math.max(safeAtr * 0.45, h1[1] * 0.005);
        if (Math.abs(h1[1] - h2[1]) <= tol) {
            let valley = Infinity;
            for (let i = h1[0]; i <= h2[0]; i++) {
                if (candles[i].low < valley) valley = candles[i].low;
            }
            if (valley < h1[1] - safeAtr * 0.6) {
                patterns.push(buildPattern(
                    ChartPatternKind.DOUBLE_TOP,
                    true,
                    h1[0],
                    valley,
                    Math.max(h1[1], h2[1]) + safeAtr * 0.2,
                    h1[1] - valley,
                    true,
                    74
                ));
            }
        }
    }

    // Double Bottom
    if (pivotLows.length >= 2) {
        const l1 = pivotLows[pivotLows.length - 2];
        const l2 = pivotLows[pivotLows.length - 1];
        const tol = Math.max(safeAtr * 0.45, l1[1] * 0.005);
        if (Math.abs(l1[1] - l2[1]) <= tol) {
            let peak = -Infinity;
            for (let i = l1[0]; i <= l2[0]; i++) {
                if (candles[i].high > peak) peak = candles[i].high;
            }
            if (peak > l1[1] + safeAtr * 0.6) {
                patterns.push(buildPattern(
                    ChartPatternKind.DOUBLE_BOTTOM,
                    false,
                    l1[0],
                    peak,
                    Math.min(l1[1], l2[1]) - safeAtr * 0.2,
                    peak - l1[1],
                    true,
                    74
                ));
            }
        }
    }

    return patterns.sort((a, b) => b.qualityScore - a.qualityScore);
}
