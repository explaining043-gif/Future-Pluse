import type { Candle } from "./indicators.ts";

export const TimeframeCode = {
    M1: "1m",
    M5: "5m",
    M15: "15m",
    H1: "1h",
    H4: "4h",
    D1: "1d"
} as const;
export type TimeframeCode = (typeof TimeframeCode)[keyof typeof TimeframeCode];

export const TIMEFRAME_DURATION_MS: Record<TimeframeCode, number> = {
    "1m": 60 * 1000,
    "5m": 5 * 60 * 1000,
    "15m": 15 * 60 * 1000,
    "1h": 60 * 60 * 1000,
    "4h": 4 * 60 * 60 * 1000,
    "1d": 24 * 60 * 60 * 1000
};

export interface DataValidationResult {
    isValid: boolean;
    symbol: string;
    timeframe: TimeframeCode;
    closedCandles: Candle[];
    latestClosedCandleTimeMillis: number | null;
    issues: string[];
    droppedUnclosedCandle: boolean;
    isOptional?: boolean;
    isStale?: boolean;
}

const MIN_CLOSED_CANDLES = 60;
const CRITICAL_RECENT_WINDOW = 30;
const GAP_TOLERANCE_MS = 2_000;

export function expectedLatestClosedTimeMs(timeframe: TimeframeCode, nowMillis = Date.now()): number {
    const step = TIMEFRAME_DURATION_MS[timeframe];
    const currentOpen = Math.floor(nowMillis / step) * step;
    return currentOpen - 1;
}

export function validateMarketData(
    symbol: string,
    timeframe: TimeframeCode,
    rawCandles: Candle[],
    nowMillis = Date.now(),
    allowStaleHistorical = false,
    isOptional = false
): DataValidationResult {
    const issues: string[] = [];
    const cleanSymbol = symbol.trim().toUpperCase();

    if (!cleanSymbol) {
        issues.push("Empty symbol identifier");
    }

    if (!rawCandles || rawCandles.length === 0) {
        return {
            isValid: false,
            symbol: cleanSymbol,
            timeframe,
            closedCandles: [],
            latestClosedCandleTimeMillis: null,
            issues: [...issues, `No candle data received for ${timeframe}`],
            droppedUnclosedCandle: false,
            isOptional,
            isStale: false
        };
    }

    const sorted = [...rawCandles].sort((a, b) => a.openTime - b.openTime);
    const closedCandles = allowStaleHistorical
        ? sorted
        : sorted.filter((c) => c.closeTime <= nowMillis);

    const droppedUnclosedCandle = sorted.length > closedCandles.length;

    if (!allowStaleHistorical && droppedUnclosedCandle && closedCandles.length > 0) {
        const maxClosedOpen = closedCandles[closedCandles.length - 1].openTime;
        const earlierUnclosed = sorted.some((c) => c.openTime < maxClosedOpen && c.closeTime > nowMillis);
        if (earlierUnclosed) {
            issues.push(`${timeframe} contains unclosed intermediate candles`);
        }
    }

    if (closedCandles.length < MIN_CLOSED_CANDLES) {
        issues.push(`Insufficient closed ${timeframe} history (${closedCandles.length}/${MIN_CLOSED_CANDLES})`);
    }

    let duplicateCount = 0;
    let criticalGapCount = 0;
    let invalidOhlcCount = 0;
    const expectedStep = TIMEFRAME_DURATION_MS[timeframe];
    const criticalStartIdx = Math.max(1, closedCandles.length - CRITICAL_RECENT_WINDOW);

    for (let i = 0; i < closedCandles.length; i++) {
        const c = closedCandles[i];
        if (
            !Number.isFinite(c.open) || !Number.isFinite(c.high) || !Number.isFinite(c.low) ||
            !Number.isFinite(c.close) || !Number.isFinite(c.volume) ||
            c.open <= 0 || c.close <= 0 || c.volume < 0 ||
            c.closeTime < c.openTime ||
            c.high < Math.max(c.open, c.close) || c.low > Math.min(c.open, c.close)
        ) {
            invalidOhlcCount++;
        }
        if (i > 0) {
            const prev = closedCandles[i - 1];
            const delta = c.openTime - prev.openTime;
            if (delta <= 0) {
                duplicateCount++;
            } else if (i >= criticalStartIdx && Math.abs(delta - expectedStep) > GAP_TOLERANCE_MS) {
                criticalGapCount++;
            }
        }
    }

    if (duplicateCount > 0) {
        issues.push(`Detected ${duplicateCount} duplicate/non-monotonic timestamps on ${timeframe}`);
    }
    if (criticalGapCount > 0) {
        issues.push(`Detected ${criticalGapCount} missing-candle gap(s) in recent ${timeframe} window`);
    }
    if (invalidOhlcCount > 0) {
        issues.push(`Detected ${invalidOhlcCount} malformed OHLCV bars on ${timeframe}`);
    }

    const latestClosed = closedCandles.length > 0 ? closedCandles[closedCandles.length - 1] : null;
    let isStale = false;
    if (!allowStaleHistorical && latestClosed !== null) {
        const ageMillis = nowMillis - latestClosed.closeTime;
        const maxAllowedAge = expectedStep * 2 + 120_000;
        if (ageMillis > maxAllowedAge) {
            isStale = true;
            const ageMins = Math.floor(ageMillis / 60_000);
            issues.push(`Stale ${timeframe} feed (${ageMins}m since last candle close)`);
        }
    }

    return {
        isValid: issues.length === 0,
        symbol: cleanSymbol,
        timeframe,
        closedCandles,
        latestClosedCandleTimeMillis: latestClosed ? latestClosed.closeTime : null,
        issues,
        droppedUnclosedCandle,
        isOptional,
        isStale
    };
}
