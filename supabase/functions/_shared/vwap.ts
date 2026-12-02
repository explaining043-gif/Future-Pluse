import type { Candle } from "./indicators.ts";

export interface VwapAnalysis {
    sessionVwap: number;
    anchoredVwap: number | null;
    anchoredLabel: string | null;
    upperBand1Sigma: number;
    lowerBand1Sigma: number;
    upperBand2Sigma: number;
    lowerBand2Sigma: number;
    sigmaDeviation: number;
    priceDistancePct: number;
    vwapSlopeUp: boolean;
    vwapSlopeDown: boolean;
    direction: "BULLISH" | "BEARISH" | "NEUTRAL";
    valid: boolean;
    explanation: string;
}

const DAY_MS = 86_400_000;

function typicalPrice(c: Candle): number {
    return (c.high + c.low + c.close) / 3.0;
}

function computeVwapSeries(candles: Candle[], startIdx: number): (number | null)[] {
    if (startIdx < 0 || startIdx >= candles.length) return [];
    let cumPv = 0.0;
    let cumVol = 0.0;
    const out: (number | null)[] = [];
    for (let i = startIdx; i < candles.length; i++) {
        const c = candles[i];
        const vol = Math.max(0.0, c.volume);
        cumPv += typicalPrice(c) * vol;
        cumVol += vol;
        out.push(cumVol > 0.0 ? cumPv / cumVol : null);
    }
    return out;
}

export function analyzeVwap(
    closedCandles: Candle[],
    timeframe: string,
    pivotHighs: [number, number][] = [],
    pivotLows: [number, number][] = []
): VwapAnalysis {
    if (closedCandles.length < 5) {
        return {
            sessionVwap: 0,
            anchoredVwap: null,
            anchoredLabel: null,
            upperBand1Sigma: 0,
            lowerBand1Sigma: 0,
            upperBand2Sigma: 0,
            lowerBand2Sigma: 0,
            sigmaDeviation: 0,
            priceDistancePct: 0,
            vwapSlopeUp: false,
            vwapSlopeDown: false,
            direction: "NEUTRAL",
            valid: false,
            explanation: "Insufficient closed candles for VWAP calculation"
        };
    }

    const lastIdx = closedCandles.length - 1;
    const latest = closedCandles[lastIdx];
    const latestDay = Math.floor(latest.openTime / DAY_MS);

    let dayStartIdx: number;
    if (timeframe === "1d") {
        dayStartIdx = Math.max(0, lastIdx - 19);
    } else {
        const firstToday = closedCandles.findIndex((c) => Math.floor(c.openTime / DAY_MS) === latestDay);
        const countToday = firstToday >= 0 ? (lastIdx - firstToday + 1) : 0;
        if (firstToday >= 0 && countToday >= 4) {
            dayStartIdx = firstToday;
        } else {
            const prevDayStart = closedCandles.findIndex((c) => Math.floor(c.openTime / DAY_MS) >= latestDay - 1);
            if (prevDayStart >= 0 && (lastIdx - prevDayStart + 1) >= 4) {
                dayStartIdx = prevDayStart;
            } else {
                dayStartIdx = Math.max(0, lastIdx - 23);
            }
        }
    }

    const sessionSeries = computeVwapSeries(closedCandles, dayStartIdx);
    const sessionVwap = sessionSeries.length > 0 ? sessionSeries[sessionSeries.length - 1] : null;
    if (sessionVwap === null || !Number.isFinite(sessionVwap) || sessionVwap <= 0.0) {
        return {
            sessionVwap: 0,
            anchoredVwap: null,
            anchoredLabel: null,
            upperBand1Sigma: 0,
            lowerBand1Sigma: 0,
            upperBand2Sigma: 0,
            lowerBand2Sigma: 0,
            sigmaDeviation: 0,
            priceDistancePct: 0,
            vwapSlopeUp: false,
            vwapSlopeDown: false,
            direction: "NEUTRAL",
            valid: false,
            explanation: "Zero or invalid closed candle volume for Session VWAP"
        };
    }

    const sessionSlice = closedCandles.slice(dayStartIdx, lastIdx + 1);
    const totalVol = sessionSlice.reduce((s, c) => s + Math.max(0, c.volume), 0);
    let stdDev = 0.0;
    if (totalVol > 0.0) {
        const variance = sessionSlice.reduce((s, c) => {
            const tp = typicalPrice(c);
            return s + Math.max(0, c.volume) * (tp - sessionVwap) * (tp - sessionVwap);
        }, 0) / totalVol;
        stdDev = Math.sqrt(Math.max(0, variance));
    }
    const safeSigma = Math.max(stdDev, sessionVwap * 0.0015);

    const upper1 = sessionVwap + safeSigma;
    const lower1 = Math.max(0, sessionVwap - safeSigma);
    const upper2 = sessionVwap + 2.0 * safeSigma;
    const lower2 = Math.max(0, sessionVwap - 2.0 * safeSigma);

    const sigmaDeviation = (latest.close - sessionVwap) / safeSigma;
    const distancePct = ((latest.close - sessionVwap) / sessionVwap) * 100.0;

    const prevSlopeRefIdx = Math.max(0, sessionSeries.length - 1 - 2);
    const prevVwap = sessionSeries[prevSlopeRefIdx] ?? sessionVwap;
    const slopeDiffPct = ((sessionVwap - prevVwap) / sessionVwap) * 100.0;
    const slopeUp = slopeDiffPct > 0.015;
    const slopeDown = slopeDiffPct < -0.015;

    const lastHighPivot = pivotHighs.length > 0 ? pivotHighs[pivotHighs.length - 1][0] : null;
    const lastLowPivot = pivotLows.length > 0 ? pivotLows[pivotLows.length - 1][0] : null;
    let anchorIdx: number;
    let anchorLabel: string;
    if (lastHighPivot !== null && lastLowPivot !== null) {
        if (lastLowPivot >= lastHighPivot) {
            anchorIdx = Math.max(0, Math.min(lastIdx - 1, lastLowPivot));
            anchorLabel = "Swing Low";
        } else {
            anchorIdx = Math.max(0, Math.min(lastIdx - 1, lastHighPivot));
            anchorLabel = "Swing High";
        }
    } else if (lastLowPivot !== null) {
        anchorIdx = Math.max(0, Math.min(lastIdx - 1, lastLowPivot));
        anchorLabel = "Swing Low";
    } else if (lastHighPivot !== null) {
        anchorIdx = Math.max(0, Math.min(lastIdx - 1, lastHighPivot));
        anchorLabel = "Swing High";
    } else {
        anchorIdx = Math.max(0, lastIdx - 29);
        anchorLabel = "30-Bar Anchor";
    }
    const anchoredSeries = computeVwapSeries(closedCandles, anchorIdx);
    const anchoredVwap = anchoredSeries.length > 0 ? anchoredSeries[anchoredSeries.length - 1] : null;

    const aboveSession = latest.close > sessionVwap;
    const aboveAnchored = anchoredVwap === null || latest.close >= anchoredVwap;
    const belowAnchored = anchoredVwap === null || latest.close <= anchoredVwap;

    const direction: "BULLISH" | "BEARISH" | "NEUTRAL" =
        (aboveSession && !slopeDown && aboveAnchored) ? "BULLISH" :
        (!aboveSession && !slopeUp && belowAnchored) ? "BEARISH" :
        "NEUTRAL";

    return {
        sessionVwap,
        anchoredVwap,
        anchoredLabel: anchorLabel,
        upperBand1Sigma: upper1,
        lowerBand1Sigma: lower1,
        upperBand2Sigma: upper2,
        lowerBand2Sigma: lower2,
        sigmaDeviation,
        priceDistancePct: distancePct,
        vwapSlopeUp: slopeUp,
        vwapSlopeDown: slopeDown,
        direction,
        valid: true,
        explanation: `Session VWAP ${sessionVwap.toFixed(4)} (${distancePct.toFixed(2)}%, ${sigmaDeviation.toFixed(2)}σ)`
    };
}
