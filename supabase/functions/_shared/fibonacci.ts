import type { Candle } from "./indicators.ts";
import type { CausalStructureResult } from "./structure.ts";

export interface FibLevel {
    ratio: number;
    label: string;
    price: number;
    distanceAtr: number;
    rejecting: boolean;
}

export interface FibGoldenPocket {
    lowerPrice: number;
    upperPrice: number;
    midpoint: number;
    distanceAtr: number;
    isPriceInside: boolean;
}

export interface FibonacciAnalysis {
    valid: boolean;
    direction: "BULLISH" | "BEARISH";
    swingHighPrice: number | null;
    swingLowPrice: number | null;
    goldenPocket: FibGoldenPocket | null;
    retracementLevels: FibLevel[];
    extensionLevels: FibLevel[];
}

const RETRACEMENT_RATIOS = [0.382, 0.5, 0.618, 0.786];
const EXTENSION_RATIOS = [1.272, 1.618, 2.618];
const GOLDEN_POCKET_START = 0.618;
const GOLDEN_POCKET_END = 0.65;

interface SelectedSwingAnchor {
    low: [number, number];
    high: [number, number];
    direction: "BULLISH" | "BEARISH";
}

function selectSwingPair(
    highs: [number, number][],
    lows: [number, number][],
    minSwingSpan: number
): SelectedSwingAnchor | null {
    if (highs.length === 0 || lows.length === 0) return null;
    const lastHigh = highs[highs.length - 1];
    const lastLow = lows[lows.length - 1];

    if (lastHigh[0] > lastLow[0]) {
        let validLow: [number, number] | null = null;
        if (lastHigh[1] - lastLow[1] >= minSwingSpan) {
            validLow = lastLow;
        } else {
            for (let i = lows.length - 1; i >= 0; i--) {
                if (lows[i][0] < lastHigh[0] && (lastHigh[1] - lows[i][1]) >= minSwingSpan) {
                    validLow = lows[i];
                    break;
                }
            }
        }
        if (validLow) {
            return { low: validLow, high: lastHigh, direction: "BULLISH" };
        }
        for (let i = highs.length - 1; i >= 0; i--) {
            if (highs[i][0] < lastLow[0] && (highs[i][1] - lastLow[1]) >= minSwingSpan) {
                return { low: lastLow, high: highs[i], direction: "BEARISH" };
            }
        }
        return null;
    } else if (lastLow[0] > lastHigh[0]) {
        let validHigh: [number, number] | null = null;
        if (lastHigh[1] - lastLow[1] >= minSwingSpan) {
            validHigh = lastHigh;
        } else {
            for (let i = highs.length - 1; i >= 0; i--) {
                if (highs[i][0] < lastLow[0] && (highs[i][1] - lastLow[1]) >= minSwingSpan) {
                    validHigh = highs[i];
                    break;
                }
            }
        }
        if (validHigh) {
            return { low: lastLow, high: validHigh, direction: "BEARISH" };
        }
        for (let i = lows.length - 1; i >= 0; i--) {
            if (lows[i][0] < lastHigh[0] && (lastHigh[1] - lows[i][1]) >= minSwingSpan) {
                return { low: lows[i], high: lastHigh, direction: "BULLISH" };
            }
        }
        return null;
    }
    return null;
}

function isRejectingLevel(levelPrice: number, current: Candle, touchTol: number, expectBounceUp: boolean): boolean {
    const touched = current.low <= levelPrice + touchTol && current.high >= levelPrice - touchTol;
    if (!touched) return false;
    return expectBounceUp ? current.close > levelPrice : current.close < levelPrice;
}

export function analyzeFibonacci(
    candles: Candle[],
    marketStructure: CausalStructureResult,
    atr: number,
    evalIndex = candles.length - 1
): FibonacciAnalysis {
    if (candles.length === 0 || evalIndex < 15 || evalIndex > candles.length - 1) {
        return {
            valid: false,
            direction: "BULLISH",
            swingHighPrice: null,
            swingLowPrice: null,
            goldenPocket: null,
            retracementLevels: [],
            extensionLevels: []
        };
    }

    const current = candles[evalIndex];
    if (!Number.isFinite(current.close) || current.close <= 0) {
        return {
            valid: false,
            direction: "BULLISH",
            swingHighPrice: null,
            swingLowPrice: null,
            goldenPocket: null,
            retracementLevels: [],
            extensionLevels: []
        };
    }

    const safeAtr = Math.max(Number.isFinite(atr) && atr > 0 ? atr : current.close * 0.005, current.close * 0.001);
    const minSwingSpan = Math.max(safeAtr * 0.25, current.close * 0.001);

    const extAnchor = selectSwingPair(
        marketStructure.externalPivotHighs.filter((p) => p[0] >= 0 && p[0] <= evalIndex),
        marketStructure.externalPivotLows.filter((p) => p[0] >= 0 && p[0] <= evalIndex),
        minSwingSpan
    );
    const anchor = extAnchor ?? selectSwingPair(
        marketStructure.pivotHighs.filter((p) => p[0] >= 0 && p[0] <= evalIndex),
        marketStructure.pivotLows.filter((p) => p[0] >= 0 && p[0] <= evalIndex),
        minSwingSpan
    );

    if (!anchor) {
        return {
            valid: false,
            direction: "BULLISH",
            swingHighPrice: null,
            swingLowPrice: null,
            goldenPocket: null,
            retracementLevels: [],
            extensionLevels: []
        };
    }

    const swingHighPrice = anchor.high[1];
    const swingLowPrice = anchor.low[1];
    const range = swingHighPrice - swingLowPrice;
    if (!Number.isFinite(range) || range <= 0) {
        return {
            valid: false,
            direction: anchor.direction,
            swingHighPrice: null,
            swingLowPrice: null,
            goldenPocket: null,
            retracementLevels: [],
            extensionLevels: []
        };
    }

    const evaluatedPrice = current.close;
    const touchTol = Math.max(evaluatedPrice * 0.0020, safeAtr * 0.25);

    const retracementLevels: FibLevel[] = RETRACEMENT_RATIOS.map((ratio) => {
        const price = anchor.direction === "BULLISH"
            ? swingHighPrice - range * ratio
            : swingLowPrice + range * ratio;
        return {
            ratio,
            label: ratio.toFixed(3),
            price,
            distanceAtr: Math.abs(evaluatedPrice - price) / safeAtr,
            rejecting: isRejectingLevel(price, current, touchTol, anchor.direction === "BULLISH")
        };
    });

    const gp618 = anchor.direction === "BULLISH"
        ? swingHighPrice - range * GOLDEN_POCKET_START
        : swingLowPrice + range * GOLDEN_POCKET_START;
    const gp650 = anchor.direction === "BULLISH"
        ? swingHighPrice - range * GOLDEN_POCKET_END
        : swingLowPrice + range * GOLDEN_POCKET_END;
    const gpLower = Math.min(gp618, gp650);
    const gpUpper = Math.max(gp618, gp650);
    const isInGp = evaluatedPrice >= gpLower && evaluatedPrice <= gpUpper;
    const gpDist = isInGp ? 0 : evaluatedPrice < gpLower ? gpLower - evaluatedPrice : evaluatedPrice - gpUpper;

    const goldenPocket: FibGoldenPocket = {
        lowerPrice: gpLower,
        upperPrice: gpUpper,
        midpoint: (gpLower + gpUpper) * 0.5,
        distanceAtr: gpDist / safeAtr,
        isPriceInside: isInGp
    };

    const extensionLevels: FibLevel[] = EXTENSION_RATIOS.map((ratio) => {
        const price = anchor.direction === "BULLISH"
            ? swingLowPrice + range * ratio
            : swingHighPrice - range * ratio;
        return {
            ratio,
            label: ratio.toFixed(3),
            price,
            distanceAtr: Math.abs(evaluatedPrice - price) / safeAtr,
            rejecting: isRejectingLevel(price, current, touchTol, anchor.direction === "BEARISH")
        };
    });

    return {
        valid: true,
        direction: anchor.direction,
        swingHighPrice,
        swingLowPrice,
        goldenPocket,
        retracementLevels,
        extensionLevels
    };
}
