/**
 * ORION Contextual Analysis Modules:
 *  - OrionPatternRecognitionEngine (Reversal, Continuation, Breakout)
 *  - OrionSMCAnalysisEngine (BOS/CHOCH/MSS, BSL/SSL, EQH/EQL, Sweeps, OB, FVG/IFVG, Breaker/Mitigation, Supply/Demand, Premium/Discount)
 *  - OrionWyckoffEngine (Accumulation/Distribution/Re-acc/Re-dist, Spring/Upthrust, SOS/SOW, LPS/LPSY, SC/BC/AR)
 *  - OrionPriceActionEngine (15 candle/price-action patterns in structural & liquidity context)
 *  - OrionElliottWaveEngine (non-forcing adapter wrapping existing elliottWave.ts read-only)
 */
import { type Candle, computeAtr } from "../indicators.ts";
import { evaluateElliottWave } from "../elliottWave.ts";
import type {
    OrionDetectedPattern,
    OrionDirection,
    OrionElliottWaveContext,
    OrionPriceActionSignal,
    OrionSmcReport,
    OrionTimeframe,
    OrionWyckoffEvent,
    OrionWyckoffReport,
    OrionZone
} from "./orionTypes.ts";

interface PivotPoint {
    index: number;
    price: number;
    isHigh: boolean;
}

function findPivots(candles: Candle[], leftRight = 2): PivotPoint[] {
    const pivots: PivotPoint[] = [];
    for (let i = leftRight; i < candles.length - leftRight; i++) {
        let isHigh = true;
        let isLow = true;
        for (let j = i - leftRight; j <= i + leftRight; j++) {
            if (j === i) continue;
            if (candles[j].high >= candles[i].high) isHigh = false;
            if (candles[j].low <= candles[i].low) isLow = false;
        }
        if (isHigh) pivots.push({ index: i, price: candles[i].high, isHigh: true });
        if (isLow) pivots.push({ index: i, price: candles[i].low, isHigh: false });
    }
    return pivots;
}

function avgVolume(candles: Candle[], endIdx: number, len = 20): number {
    const start = Math.max(0, endIdx - len);
    const slice = candles.slice(start, Math.max(start + 1, endIdx));
    if (slice.length === 0) return 0;
    return slice.reduce((a, c) => a + c.volume, 0) / slice.length;
}

function latestAtr(candles: Candle[]): number {
    const arr = computeAtr(candles, 14);
    for (let i = arr.length - 1; i >= 0; i--) {
        if (arr[i] !== null && (arr[i] as number) > 0) return arr[i] as number;
    }
    const last = candles[candles.length - 1];
    return last ? Math.max(last.high - last.low, last.close * 0.005) : 1;
}

function linearSlope(values: number[]): number {
    const n = values.length;
    if (n < 2) return 0;
    const meanX = (n - 1) / 2;
    const meanY = values.reduce((a, b) => a + b, 0) / n;
    let num = 0, den = 0;
    for (let i = 0; i < n; i++) {
        num += (i - meanX) * (values[i] - meanY);
        den += (i - meanX) * (i - meanX);
    }
    return den > 0 ? num / den : 0;
}

// ---------------------------------------------------------------------------
// 1. SMART MONEY CONCEPTS (SMC)
// ---------------------------------------------------------------------------
export function analyzeOrionSmc(candles: Candle[], timeframe: OrionTimeframe): OrionSmcReport {
    const empty: OrionSmcReport = {
        timeframe,
        externalStructure: "RANGING",
        internalStructure: "RANGING",
        bos: "NONE",
        choch: "NONE",
        mss: "NONE",
        swingHighs: [],
        swingLows: [],
        bslLevels: [],
        sslLevels: [],
        equalHighs: [],
        equalLows: [],
        recentSweep: "NONE",
        stopHuntDetected: false,
        inducementDetected: false,
        premiumDiscountZone: "EQUILIBRIUM",
        activeZones: [],
        summary: "Insufficient candles for SMC analysis"
    };
    if (candles.length < 24) return empty;

    const atr = latestAtr(candles);
    const last = candles[candles.length - 1];
    const extPivots = findPivots(candles, 3);
    const intPivots = findPivots(candles.slice(-40), 2);

    const swingHighs = extPivots.filter((p) => p.isHigh).slice(-6).map((p) => p.price);
    const swingLows = extPivots.filter((p) => !p.isHigh).slice(-6).map((p) => p.price);

    const classifyStruct = (highs: number[], lows: number[]): "BULLISH" | "BEARISH" | "RANGING" => {
        if (highs.length < 2 || lows.length < 2) return "RANGING";
        const hh = highs[highs.length - 1] > highs[highs.length - 2];
        const hl = lows[lows.length - 1] > lows[lows.length - 2];
        const lh = highs[highs.length - 1] < highs[highs.length - 2];
        const ll = lows[lows.length - 1] < lows[lows.length - 2];
        if (hh && hl) return "BULLISH";
        if (lh && ll) return "BEARISH";
        return "RANGING";
    };

    const externalStructure = classifyStruct(swingHighs, swingLows);
    const intHighs = intPivots.filter((p) => p.isHigh).slice(-4).map((p) => p.price);
    const intLows = intPivots.filter((p) => !p.isHigh).slice(-4).map((p) => p.price);
    const internalStructure = classifyStruct(intHighs, intLows);

    const prevExtHigh = swingHighs[swingHighs.length - 1] ?? null;
    const prevExtLow = swingLows[swingLows.length - 1] ?? null;
    const prevIntHigh = intHighs[intHighs.length - 1] ?? null;
    const prevIntLow = intLows[intLows.length - 1] ?? null;

    let bos: "BULLISH" | "BEARISH" | "NONE" = "NONE";
    let choch: "BULLISH" | "BEARISH" | "NONE" = "NONE";
    let mss: "BULLISH" | "BEARISH" | "NONE" = "NONE";

    if (prevExtHigh !== null && last.close > prevExtHigh) {
        if (externalStructure === "BEARISH") {
            choch = "BULLISH";
            mss = "BULLISH";
        } else {
            bos = "BULLISH";
        }
    } else if (prevExtLow !== null && last.close < prevExtLow) {
        if (externalStructure === "BULLISH") {
            choch = "BEARISH";
            mss = "BEARISH";
        } else {
            bos = "BEARISH";
        }
    }

    // Equal Highs / Lows (liquidity pools)
    const eqTol = Math.max(atr * 0.25, last.close * 0.0018);
    const equalHighs: number[] = [];
    for (let i = 0; i < swingHighs.length; i++) {
        for (let j = i + 1; j < swingHighs.length; j++) {
            if (Math.abs(swingHighs[i] - swingHighs[j]) <= eqTol) {
                equalHighs.push((swingHighs[i] + swingHighs[j]) / 2);
            }
        }
    }
    const equalLows: number[] = [];
    for (let i = 0; i < swingLows.length; i++) {
        for (let j = i + 1; j < swingLows.length; j++) {
            if (Math.abs(swingLows[i] - swingLows[j]) <= eqTol) {
                equalLows.push((swingLows[i] + swingLows[j]) / 2);
            }
        }
    }

    const bslLevels = [...new Set([...equalHighs, ...(prevExtHigh !== null ? [prevExtHigh] : [])])].slice(-4);
    const sslLevels = [...new Set([...equalLows, ...(prevExtLow !== null ? [prevExtLow] : [])])].slice(-4);

    // Liquidity sweeps & stop hunts (wick beyond level, close back inside)
    let recentSweep: "BSL_SWEPT" | "SSL_SWEPT" | "NONE" = "NONE";
    let stopHuntDetected = false;
    const recent3 = candles.slice(-3);
    for (const c of recent3) {
        if (prevExtHigh !== null && c.high > prevExtHigh && c.close < prevExtHigh) {
            recentSweep = "BSL_SWEPT";
            if ((c.high - Math.max(c.open, c.close)) > atr * 0.35) stopHuntDetected = true;
        }
        if (prevExtLow !== null && c.low < prevExtLow && c.close > prevExtLow) {
            recentSweep = "SSL_SWEPT";
            if ((Math.min(c.open, c.close) - c.low) > atr * 0.35) stopHuntDetected = true;
        }
    }

    const inducementDetected =
        (externalStructure === "BULLISH" && prevIntLow !== null && recent3.some((c) => c.low < prevIntLow && c.close > prevIntLow)) ||
        (externalStructure === "BEARISH" && prevIntHigh !== null && recent3.some((c) => c.high > prevIntHigh && c.close < prevIntHigh));

    // Premium / Discount relative to recent external swing range
    const rangeHi = Math.max(...candles.slice(-40).map((c) => c.high));
    const rangeLo = Math.min(...candles.slice(-40).map((c) => c.low));
    const rangeSpan = Math.max(1e-9, rangeHi - rangeLo);
    const posPct = (last.close - rangeLo) / rangeSpan;
    const premiumDiscountZone: "PREMIUM" | "DISCOUNT" | "EQUILIBRIUM" =
        posPct >= 0.62 ? "PREMIUM" : posPct <= 0.38 ? "DISCOUNT" : "EQUILIBRIUM";

    // Institutional zones: Order Blocks, FVG / IFVG, Breaker/Mitigation, Supply/Demand
    const activeZones: OrionZone[] = [];
    const scanStart = Math.max(2, candles.length - 40);
    for (let i = scanStart; i < candles.length - 1; i++) {
        const c0 = candles[i - 2];
        const c1 = candles[i - 1];
        const c2 = candles[i];
        const body1 = Math.abs(c1.close - c1.open);
        const displacement = body1 >= atr * 1.1;

        // Bullish / Bearish FVG & IFVG
        if (c2.low > c0.high && (c2.low - c0.high) >= atr * 0.15) {
            const mitigated = candles.slice(i + 1).some((x) => x.low <= (c0.high + c2.low) / 2);
            const invalidated = candles.slice(i + 1).some((x) => x.close < c0.high);
            activeZones.push({
                id: `${timeframe}_fvg_b_${c2.openTime}`,
                kind: invalidated ? "IFVG_BEAR" : "FVG_BULL",
                timeframe,
                low: c0.high,
                high: c2.low,
                midpoint: (c0.high + c2.low) / 2,
                createdAtMs: c2.openTime,
                freshness: mitigated ? 0.45 : 1.0,
                mitigated,
                invalidated: false,
                displacementConfirmed: displacement
            });
        } else if (c2.high < c0.low && (c0.low - c2.high) >= atr * 0.15) {
            const mitigated = candles.slice(i + 1).some((x) => x.high >= (c0.low + c2.high) / 2);
            const invalidated = candles.slice(i + 1).some((x) => x.close > c0.low);
            activeZones.push({
                id: `${timeframe}_fvg_s_${c2.openTime}`,
                kind: invalidated ? "IFVG_BULL" : "FVG_BEAR",
                timeframe,
                low: c2.high,
                high: c0.low,
                midpoint: (c0.low + c2.high) / 2,
                createdAtMs: c2.openTime,
                freshness: mitigated ? 0.45 : 1.0,
                mitigated,
                invalidated: false,
                displacementConfirmed: displacement
            });
        }

        // Order Blocks (last opposing candle before displacement)
        if (displacement && c1.close > c1.open && c0.close < c0.open) {
            const broken = candles.slice(i + 1).some((x) => x.close < c0.low);
            const mitigated = candles.slice(i + 1).some((x) => x.low <= c0.high);
            activeZones.push({
                id: `${timeframe}_ob_b_${c0.openTime}`,
                kind: broken ? "BREAKER_BEAR" : mitigated ? "MITIGATION_BULL" : "BULLISH_OB",
                timeframe,
                low: c0.low,
                high: c0.high,
                midpoint: (c0.low + c0.high) / 2,
                createdAtMs: c0.openTime,
                freshness: broken ? 0.5 : mitigated ? 0.6 : 1.0,
                mitigated,
                invalidated: false,
                displacementConfirmed: true
            });
        } else if (displacement && c1.close < c1.open && c0.close > c0.open) {
            const broken = candles.slice(i + 1).some((x) => x.close > c0.high);
            const mitigated = candles.slice(i + 1).some((x) => x.high >= c0.low);
            activeZones.push({
                id: `${timeframe}_ob_s_${c0.openTime}`,
                kind: broken ? "BREAKER_BULL" : mitigated ? "MITIGATION_BEAR" : "BEARISH_OB",
                timeframe,
                low: c0.low,
                high: c0.high,
                midpoint: (c0.low + c0.high) / 2,
                createdAtMs: c0.openTime,
                freshness: broken ? 0.5 : mitigated ? 0.6 : 1.0,
                mitigated,
                invalidated: false,
                displacementConfirmed: true
            });
        }
    }

    // Add major Supply & Demand zones from range extremes
    activeZones.push({
        id: `${timeframe}_demand`,
        kind: "DEMAND",
        timeframe,
        low: rangeLo,
        high: rangeLo + rangeSpan * 0.14,
        midpoint: rangeLo + rangeSpan * 0.07,
        createdAtMs: last.openTime,
        freshness: 0.75,
        mitigated: false,
        invalidated: false,
        displacementConfirmed: false
    });
    activeZones.push({
        id: `${timeframe}_supply`,
        kind: "SUPPLY",
        timeframe,
        low: rangeHi - rangeSpan * 0.14,
        high: rangeHi,
        midpoint: rangeHi - rangeSpan * 0.07,
        createdAtMs: last.openTime,
        freshness: 0.75,
        mitigated: false,
        invalidated: false,
        displacementConfirmed: false
    });

    const trimmedZones = activeZones
        .filter((z) => !z.invalidated)
        .sort((a, b) => Math.abs(a.midpoint - last.close) - Math.abs(b.midpoint - last.close))
        .slice(0, 10);

    return {
        timeframe,
        externalStructure,
        internalStructure,
        bos,
        choch,
        mss,
        swingHighs,
        swingLows,
        bslLevels,
        sslLevels,
        equalHighs,
        equalLows,
        recentSweep,
        stopHuntDetected,
        inducementDetected,
        premiumDiscountZone,
        activeZones: trimmedZones,
        summary: `Ext:${externalStructure} Int:${internalStructure} BOS:${bos} CHOCH:${choch} Sweep:${recentSweep} Zone:${premiumDiscountZone}`
    };
}

// ---------------------------------------------------------------------------
// 2. CLASSICAL CHART PATTERN RECOGNITION (Reversal / Continuation / Breakout)
// ---------------------------------------------------------------------------
export function detectOrionChartPatterns(candles: Candle[], timeframe: OrionTimeframe): OrionDetectedPattern[] {
    if (candles.length < 30) return [];
    const patterns: OrionDetectedPattern[] = [];
    const atr = latestAtr(candles);
    const last = candles[candles.length - 1];
    const volAvg = avgVolume(candles, candles.length - 1, 20);
    const volConfirmed = volAvg > 0 && last.volume >= volAvg * 1.15;

    const pivots = findPivots(candles.slice(-60), 2);
    const highs = pivots.filter((p) => p.isHigh).slice(-4);
    const lows = pivots.filter((p) => !p.isHigh).slice(-4);
    const tol = Math.max(atr * 0.65, last.close * 0.004);

    // Double Top / Double Bottom
    if (highs.length >= 2) {
        const [h1, h2] = highs.slice(-2);
        const valley = lows.filter((l) => l.index > h1.index && l.index < h2.index)[0];
        if (valley && Math.abs(h1.price - h2.price) <= tol && h1.price > valley.price + atr * 0.8) {
            const broken = last.close < valley.price;
            patterns.push({
                name: "Double Top",
                category: "REVERSAL",
                direction: "SHORT",
                timeframe,
                completeness: broken ? 1.0 : 0.72,
                isComplete: broken,
                volumeConfirmed: volConfirmed,
                breakoutConfirmed: broken,
                invalidationLevel: Math.max(h1.price, h2.price),
                expectedRr: 2.0,
                lateEntryRisk: broken && last.close < valley.price - atr * 1.2 ? "HIGH" : "LOW",
                detail: broken ? "Neckline broken downward" : "Forming M-top; awaiting neckline close"
            });
        }
    }
    if (lows.length >= 2) {
        const [l1, l2] = lows.slice(-2);
        const peak = highs.filter((h) => h.index > l1.index && h.index < l2.index)[0];
        if (peak && Math.abs(l1.price - l2.price) <= tol && peak.price > l1.price + atr * 0.8) {
            const broken = last.close > peak.price;
            patterns.push({
                name: "Double Bottom",
                category: "REVERSAL",
                direction: "LONG",
                timeframe,
                completeness: broken ? 1.0 : 0.72,
                isComplete: broken,
                volumeConfirmed: volConfirmed,
                breakoutConfirmed: broken,
                invalidationLevel: Math.min(l1.price, l2.price),
                expectedRr: 2.0,
                lateEntryRisk: broken && last.close > peak.price + atr * 1.2 ? "HIGH" : "LOW",
                detail: broken ? "Neckline broken upward" : "Forming W-bottom; awaiting neckline close"
            });
        }
    }

    // Head & Shoulders / Inverse H&S
    if (highs.length >= 3) {
        const [lSh, head, rSh] = highs.slice(-3);
        if (head.price > lSh.price + atr * 0.5 && head.price > rSh.price + atr * 0.5 && Math.abs(lSh.price - rSh.price) <= tol * 1.6) {
            const neck = lows.length > 0 ? lows[lows.length - 1].price : last.low;
            const broken = last.close < neck;
            patterns.push({
                name: "Head and Shoulders",
                category: "REVERSAL",
                direction: "SHORT",
                timeframe,
                completeness: broken ? 1.0 : 0.78,
                isComplete: broken,
                volumeConfirmed: volConfirmed,
                breakoutConfirmed: broken,
                invalidationLevel: Math.max(head.price, rSh.price),
                expectedRr: 2.4,
                lateEntryRisk: broken && last.close < neck - atr * 1.3 ? "HIGH" : "LOW",
                detail: "3-peak distribution top structure"
            });
        }
    }
    if (lows.length >= 3) {
        const [lSh, head, rSh] = lows.slice(-3);
        if (head.price < lSh.price - atr * 0.5 && head.price < rSh.price - atr * 0.5 && Math.abs(lSh.price - rSh.price) <= tol * 1.6) {
            const neck = highs.length > 0 ? highs[highs.length - 1].price : last.high;
            const broken = last.close > neck;
            patterns.push({
                name: "Inverse Head and Shoulders",
                category: "REVERSAL",
                direction: "LONG",
                timeframe,
                completeness: broken ? 1.0 : 0.78,
                isComplete: broken,
                volumeConfirmed: volConfirmed,
                breakoutConfirmed: broken,
                invalidationLevel: Math.min(head.price, rSh.price),
                expectedRr: 2.4,
                lateEntryRisk: broken && last.close > neck + atr * 1.3 ? "HIGH" : "LOW",
                detail: "3-trough accumulation bottom structure"
            });
        }
    }

    // Triple Top / Triple Bottom
    if (highs.length >= 3) {
        const [a, b, c] = highs.slice(-3);
        if (Math.abs(a.price - b.price) <= tol && Math.abs(b.price - c.price) <= tol) {
            const neck = lows.length > 0 ? Math.min(...lows.slice(-2).map((x) => x.price)) : last.low;
            const broken = last.close < neck;
            patterns.push({
                name: "Triple Top",
                category: "REVERSAL",
                direction: "SHORT",
                timeframe,
                completeness: broken ? 1.0 : 0.75,
                isComplete: broken,
                volumeConfirmed: volConfirmed,
                breakoutConfirmed: broken,
                invalidationLevel: Math.max(a.price, b.price, c.price),
                expectedRr: 2.2,
                lateEntryRisk: broken ? "MODERATE" : "LOW",
                detail: "Three tests of resistance ceiling"
            });
        }
    }

    // Triangles & Wedges & Channels via slope of highs/lows
    if (highs.length >= 3 && lows.length >= 3) {
        const hiSlope = linearSlope(highs.slice(-3).map((h) => h.price));
        const loSlope = linearSlope(lows.slice(-3).map((l) => l.price));
        const flatTol = atr * 0.08;
        const lastHi = highs[highs.length - 1].price;
        const lastLo = lows[lows.length - 1].price;

        if (Math.abs(hiSlope) <= flatTol && loSlope > flatTol) {
            const broken = last.close > lastHi;
            patterns.push({
                name: "Ascending Triangle",
                category: "CONTINUATION",
                direction: "LONG",
                timeframe,
                completeness: broken ? 1.0 : 0.76,
                isComplete: broken,
                volumeConfirmed: volConfirmed,
                breakoutConfirmed: broken,
                invalidationLevel: lastLo,
                expectedRr: 2.1,
                lateEntryRisk: broken && last.close > lastHi + atr ? "HIGH" : "LOW",
                detail: "Flat resistance with rising lows"
            });
        } else if (hiSlope < -flatTol && Math.abs(loSlope) <= flatTol) {
            const broken = last.close < lastLo;
            patterns.push({
                name: "Descending Triangle",
                category: "CONTINUATION",
                direction: "SHORT",
                timeframe,
                completeness: broken ? 1.0 : 0.76,
                isComplete: broken,
                volumeConfirmed: volConfirmed,
                breakoutConfirmed: broken,
                invalidationLevel: lastHi,
                expectedRr: 2.1,
                lateEntryRisk: broken && last.close < lastLo - atr ? "HIGH" : "LOW",
                detail: "Flat support with lower highs"
            });
        } else if (hiSlope < -flatTol && loSlope > flatTol) {
            const bullBreak = last.close > lastHi;
            const bearBreak = last.close < lastLo;
            patterns.push({
                name: "Symmetrical Triangle",
                category: "CONTINUATION",
                direction: bullBreak ? "LONG" : bearBreak ? "SHORT" : "NEUTRAL",
                timeframe,
                completeness: bullBreak || bearBreak ? 0.95 : 0.65,
                isComplete: bullBreak || bearBreak,
                volumeConfirmed: volConfirmed,
                breakoutConfirmed: bullBreak || bearBreak,
                invalidationLevel: bullBreak ? lastLo : lastHi,
                expectedRr: 2.0,
                lateEntryRisk: "LOW",
                detail: "Converging range apex"
            });
        } else if (hiSlope > flatTol && loSlope > flatTol * 1.4 && loSlope > hiSlope) {
            patterns.push({
                name: "Rising Wedge",
                category: "REVERSAL",
                direction: "SHORT",
                timeframe,
                completeness: last.close < lastLo ? 1.0 : 0.7,
                isComplete: last.close < lastLo,
                volumeConfirmed: volConfirmed,
                breakoutConfirmed: last.close < lastLo,
                invalidationLevel: lastHi,
                expectedRr: 2.0,
                lateEntryRisk: "LOW",
                detail: "Upward contracting wedge warning bearish break"
            });
        } else if (hiSlope < -flatTol * 1.4 && loSlope < -flatTol && Math.abs(hiSlope) > Math.abs(loSlope)) {
            patterns.push({
                name: "Falling Wedge",
                category: "REVERSAL",
                direction: "LONG",
                timeframe,
                completeness: last.close > lastHi ? 1.0 : 0.7,
                isComplete: last.close > lastHi,
                volumeConfirmed: volConfirmed,
                breakoutConfirmed: last.close > lastHi,
                invalidationLevel: lastLo,
                expectedRr: 2.0,
                lateEntryRisk: "LOW",
                detail: "Downward contracting wedge favoring bullish break"
            });
        }
    }

    // Bull / Bear Flags & Breakout / False Breakout / Retest
    const priorRange = candles.slice(-21, -1);
    const prHi = Math.max(...priorRange.map((c) => c.high));
    const prLo = Math.min(...priorRange.map((c) => c.low));
    const poleStart = candles[candles.length - 16].close;
    const poleMid = candles[candles.length - 6].close;
    const poleGainPct = poleStart > 0 ? ((poleMid - poleStart) / poleStart) * 100 : 0;

    if (poleGainPct >= 2.2 && last.close >= prHi * 0.992 && last.close <= prHi * 1.015) {
        const broken = last.close > prHi;
        patterns.push({
            name: "Bull Flag",
            category: "CONTINUATION",
            direction: "LONG",
            timeframe,
            completeness: broken ? 0.95 : 0.72,
            isComplete: broken,
            volumeConfirmed: volConfirmed,
            breakoutConfirmed: broken,
            invalidationLevel: Math.min(...candles.slice(-6).map((c) => c.low)),
            expectedRr: 2.2,
            lateEntryRisk: "LOW",
            detail: `Bullish flagpole +${poleGainPct.toFixed(1)}% with tight consolidation`
        });
    } else if (poleGainPct <= -2.2 && last.close <= prLo * 1.008 && last.close >= prLo * 0.985) {
        const broken = last.close < prLo;
        patterns.push({
            name: "Bear Flag",
            category: "CONTINUATION",
            direction: "SHORT",
            timeframe,
            completeness: broken ? 0.95 : 0.72,
            isComplete: broken,
            volumeConfirmed: volConfirmed,
            breakoutConfirmed: broken,
            invalidationLevel: Math.max(...candles.slice(-6).map((c) => c.high)),
            expectedRr: 2.2,
            lateEntryRisk: "LOW",
            detail: `Bearish flagpole ${poleGainPct.toFixed(1)}% with tight consolidation`
        });
    }

    // Breakout / Breakdown / False Breakout / Failed Breakdown
    if (last.high > prHi && last.close < prHi) {
        patterns.push({
            name: "False Breakout",
            category: "BREAKOUT",
            direction: "SHORT",
            timeframe,
            completeness: 0.9,
            isComplete: true,
            volumeConfirmed: volConfirmed,
            breakoutConfirmed: true,
            invalidationLevel: last.high,
            expectedRr: 1.9,
            lateEntryRisk: "LOW",
            detail: "Wicked above 20-bar high and rejected back inside range"
        });
    } else if (last.low < prLo && last.close > prLo) {
        patterns.push({
            name: "Failed Breakdown",
            category: "BREAKOUT",
            direction: "LONG",
            timeframe,
            completeness: 0.9,
            isComplete: true,
            volumeConfirmed: volConfirmed,
            breakoutConfirmed: true,
            invalidationLevel: last.low,
            expectedRr: 1.9,
            lateEntryRisk: "LOW",
            detail: "Wicked below 20-bar low and reclaimed range"
        });
    } else if (last.close > prHi) {
        const prev = candles[candles.length - 2];
        const isRetest = prev.low <= prHi * 1.003 && last.close > prHi;
        patterns.push({
            name: isRetest ? "Breakout Retest" : "Breakout",
            category: "BREAKOUT",
            direction: "LONG",
            timeframe,
            completeness: volConfirmed ? 0.95 : 0.7,
            isComplete: volConfirmed,
            volumeConfirmed: volConfirmed,
            breakoutConfirmed: true,
            invalidationLevel: prHi - atr * 0.4,
            expectedRr: 2.0,
            lateEntryRisk: last.close > prHi + atr * 1.3 ? "HIGH" : "LOW",
            detail: isRetest ? "Confirmed breakout + retest above resistance" : "Closed above 20-bar range high"
        });
    } else if (last.close < prLo) {
        patterns.push({
            name: "Breakdown",
            category: "BREAKOUT",
            direction: "SHORT",
            timeframe,
            completeness: volConfirmed ? 0.95 : 0.7,
            isComplete: volConfirmed,
            volumeConfirmed: volConfirmed,
            breakoutConfirmed: true,
            invalidationLevel: prLo + atr * 0.4,
            expectedRr: 2.0,
            lateEntryRisk: last.close < prLo - atr * 1.3 ? "HIGH" : "LOW",
            detail: "Closed below 20-bar range low"
        });
    }

    return patterns;
}

// ---------------------------------------------------------------------------
// 3. WYCKOFF MARKET ANALYSIS (Never labels arbitrary ranges without evidence)
// ---------------------------------------------------------------------------
export function analyzeOrionWyckoff(
    candles: Candle[],
    timeframe: OrionTimeframe,
    smc: OrionSmcReport
): OrionWyckoffReport {
    if (candles.length < 40) {
        return {
            timeframe,
            phaseBias: "NEUTRAL",
            primaryEvent: null,
            events: [],
            volumeConfirmed: false,
            structureConfirmed: false,
            reliability: 0,
            summary: "Insufficient candles for Wyckoff evaluation"
        };
    }

    const window = candles.slice(-30);
    const rangeHi = Math.max(...window.slice(0, -2).map((c) => c.high));
    const rangeLo = Math.min(...window.slice(0, -2).map((c) => c.low));
    const atr = latestAtr(candles);
    const last = candles[candles.length - 1];
    const volAvg = avgVolume(candles, candles.length - 1, 20);
    const volSpike = volAvg > 0 && last.volume >= volAvg * 1.35;
    const priorClose = candles[candles.length - 40].close;
    const priorTrendDown = priorClose > rangeHi * 1.02;
    const priorTrendUp = priorClose < rangeLo * 0.98;

    const events: OrionWyckoffEvent[] = [];
    if (last.low < rangeLo && last.close > rangeLo && (smc.recentSweep === "SSL_SWEPT" || volSpike)) {
        events.push("SPRING");
    }
    if (last.high > rangeHi && last.close < rangeHi && (smc.recentSweep === "BSL_SWEPT" || volSpike)) {
        events.push("UPTHRUST");
    }
    if (last.close > rangeHi && volSpike && smc.bos === "BULLISH") {
        events.push("SOS");
    }
    if (last.close < rangeLo && volSpike && smc.bos === "BEARISH") {
        events.push("SOW");
    }
    if (events.includes("SOS") && last.low >= rangeHi * 0.992) events.push("LPS");
    if (events.includes("SOW") && last.high <= rangeLo * 1.008) events.push("LPSY");

    // Climax bars
    const rangeBar = last.high - last.low;
    if (rangeBar >= atr * 2.0 && volSpike && last.close < last.open && priorTrendDown) {
        events.push("SELLING_CLIMAX");
    }
    if (rangeBar >= atr * 2.0 && volSpike && last.close > last.open && priorTrendUp) {
        events.push("BUYING_CLIMAX");
    }

    // Only assign Accumulation/Distribution if volume AND structure support it (never arbitrary sideways)
    const structureConfirmed = smc.choch !== "NONE" || smc.bos !== "NONE" || smc.recentSweep !== "NONE";
    const volumeConfirmed = volSpike || events.length > 0;
    let phaseBias: OrionDirection = "NEUTRAL";
    let primaryEvent: OrionWyckoffEvent | null = events[0] ?? null;

    if (structureConfirmed && volumeConfirmed) {
        if (events.includes("SPRING") || events.includes("SOS") || events.includes("SELLING_CLIMAX")) {
            primaryEvent = priorTrendUp ? "RE_ACCUMULATION" : "ACCUMULATION";
            phaseBias = "LONG";
            events.unshift(primaryEvent);
        } else if (events.includes("UPTHRUST") || events.includes("SOW") || events.includes("BUYING_CLIMAX")) {
            primaryEvent = priorTrendDown ? "RE_DISTRIBUTION" : "DISTRIBUTION";
            phaseBias = "SHORT";
            events.unshift(primaryEvent);
        }
    }

    const reliability = primaryEvent ? Math.min(0.92, 0.45 + (volumeConfirmed ? 0.2 : 0) + (structureConfirmed ? 0.2 : 0)) : 0;
    return {
        timeframe,
        phaseBias,
        primaryEvent,
        events: [...new Set(events)],
        volumeConfirmed,
        structureConfirmed,
        reliability,
        summary: primaryEvent
            ? `Wyckoff ${primaryEvent} (${phaseBias}) • Events: ${events.join(", ")}`
            : "No confirmed Wyckoff phase (avoided forced range label)"
    };
}

// ---------------------------------------------------------------------------
// 4. ADVANCED PRICE ACTION (15 patterns evaluated in context)
// ---------------------------------------------------------------------------
export function detectOrionPriceAction(
    candles: Candle[],
    timeframe: OrionTimeframe,
    candleClosed: boolean,
    smc: OrionSmcReport
): OrionPriceActionSignal[] {
    if (candles.length < 5) return [];
    const signals: OrionPriceActionSignal[] = [];
    const c = candles[candles.length - 1];
    const p = candles[candles.length - 2];
    const p2 = candles[candles.length - 3];
    const atr = latestAtr(candles);
    const volAvg = avgVolume(candles, candles.length - 1, 20);
    const volConfirmed = volAvg > 0 && c.volume >= volAvg * 1.1;

    const body = Math.abs(c.close - c.open);
    const range = Math.max(1e-9, c.high - c.low);
    const upperWick = c.high - Math.max(c.open, c.close);
    const lowerWick = Math.min(c.open, c.close) - c.low;
    const bodyRatio = body / range;
    const isBull = c.close > c.open;
    const isBear = c.close < c.open;

    const atLiquidityOrSr =
        smc.recentSweep !== "NONE" ||
        smc.activeZones.some((z) => c.low <= z.high * 1.003 && c.high >= z.low * 0.997);

    const add = (name: string, direction: OrionDirection, baseStrength: number, detail: string) => {
        const ctxBoost = (atLiquidityOrSr ? 0.2 : 0) + (volConfirmed ? 0.15 : 0) + (candleClosed ? 0.1 : -0.15);
        const contextualStrength = Math.max(0.1, Math.min(1.0, baseStrength + ctxBoost));
        signals.push({
            name,
            direction,
            timeframe,
            bodyToWickRatio: Math.round(bodyRatio * 100) / 100,
            atKeyLiquidityOrSr: atLiquidityOrSr,
            volumeConfirmed: volConfirmed,
            candleClosed,
            contextualStrength: Math.round(contextualStrength * 100) / 100,
            detail
        });
    };

    // Engulfing
    if (isBull && p.close < p.open && c.close >= p.open && c.open <= p.close && body > Math.abs(p.close - p.open)) {
        add("Bullish Engulfing", "LONG", 0.55, "Engulfs prior bearish body");
    }
    if (isBear && p.close > p.open && c.close <= p.open && c.open >= p.close && body > Math.abs(p.close - p.open)) {
        add("Bearish Engulfing", "SHORT", 0.55, "Engulfs prior bullish body");
    }
    // Hammer / Hanging Man / Pin Bar
    if (lowerWick >= body * 2.0 && upperWick <= body * 0.6 && bodyRatio <= 0.35) {
        const name = smc.premiumDiscountZone === "PREMIUM" ? "Hanging Man" : "Hammer";
        add(name, name === "Hammer" ? "LONG" : "SHORT", 0.5, "Long lower rejection wick");
        add("Pin Bar", name === "Hammer" ? "LONG" : "SHORT", 0.48, "Lower wick pin rejection");
    }
    // Shooting Star / Inverted Hammer
    if (upperWick >= body * 2.0 && lowerWick <= body * 0.6 && bodyRatio <= 0.35) {
        const name = smc.premiumDiscountZone === "DISCOUNT" ? "Inverted Hammer" : "Shooting Star";
        add(name, name === "Shooting Star" ? "SHORT" : "LONG", 0.5, "Long upper rejection wick");
        add("Pin Bar", name === "Shooting Star" ? "SHORT" : "LONG", 0.48, "Upper wick pin rejection");
    }
    // Morning / Evening Star
    if (p2.close < p2.open && Math.abs(p.close - p.open) <= (p.high - p.low) * 0.3 && isBull && c.close > (p2.open + p2.close) / 2) {
        add("Morning Star", "LONG", 0.58, "3-candle bullish reversal formation");
    }
    if (p2.close > p2.open && Math.abs(p.close - p.open) <= (p.high - p.low) * 0.3 && isBear && c.close < (p2.open + p2.close) / 2) {
        add("Evening Star", "SHORT", 0.58, "3-candle bearish reversal formation");
    }
    // Inside / Outside Bar
    if (c.high <= p.high && c.low >= p.low) add("Inside Bar", "NEUTRAL", 0.35, "Volatility contraction inside prior bar");
    if (c.high > p.high && c.low < p.low) add("Outside Bar", isBull ? "LONG" : "SHORT", 0.45, "Range expansion engulfing high & low");
    // Doji
    if (bodyRatio <= 0.12) add("Doji", "NEUTRAL", 0.3, "Indecision close near open");
    // Displacement / Strong Momentum
    if (body >= atr * 1.45 && bodyRatio >= 0.7) {
        add("Displacement Candle", isBull ? "LONG" : "SHORT", 0.62, "Institutional displacement body > 1.45 ATR");
        add("Strong Momentum Candle", isBull ? "LONG" : "SHORT", 0.58, "Clean directional close with small wicks");
    }
    // Generic Rejection Candle
    if (Math.max(upperWick, lowerWick) / range >= 0.58 && signals.every((s) => !s.name.includes("Hammer") && s.name !== "Shooting Star")) {
        add("Rejection Candle", lowerWick > upperWick ? "LONG" : "SHORT", 0.45, "Strong wick rejection at price extreme");
    }

    return signals;
}

// ---------------------------------------------------------------------------
// 5. ELLIOTT WAVE CONTEXTUAL ADAPTER (Wraps existing elliottWave.ts read-only)
// ---------------------------------------------------------------------------
export function analyzeOrionElliottWave(
    symbol: string,
    timeframe: OrionTimeframe,
    candles: Candle[]
): OrionElliottWaveContext {
    if (candles.length < 40) {
        return {
            available: false,
            direction: "NEUTRAL",
            patternType: "UNAVAILABLE",
            currentWave: null,
            reliability: 0,
            invalidationLevel: null,
            fibConfluence: false,
            alternativeCountNote: null,
            forcedCountAvoided: true,
            summary: "Insufficient candles for Elliott Wave context"
        };
    }

    try {
        const tfKey = timeframe.toLowerCase();
        const latestCloseMs = candles[candles.length - 1]?.closeTime ?? Date.now();
        const res = evaluateElliottWave({
            symbol,
            entryTimeframe: tfKey,
            candlesByTimeframe: { [tfKey]: candles },
            nowMillis: latestCloseMs + 1,
            allowStaleHistorical: true
        });
        const primary = res.primaryCount;
        if (!primary || primary.validityState === "INVALID" || primary.validityState === "UNAVAILABLE" || primary.waveScore < 52) {
            return {
                available: false,
                direction: "NEUTRAL",
                patternType: primary?.patternType ?? "UNCLASSIFIED",
                currentWave: primary?.currentWaveLabel ?? null,
                reliability: 0,
                invalidationLevel: primary?.invalidationLevel ?? null,
                fibConfluence: false,
                alternativeCountNote: res.alternativeCounts[0]?.summary ?? null,
                forcedCountAvoided: true,
                summary: "Wave structure unclear — forced count avoided"
            };
        }
        return {
            available: true,
            direction: primary.direction === "BULLISH" ? "LONG" : primary.direction === "BEARISH" ? "SHORT" : "NEUTRAL",
            patternType: primary.patternType,
            currentWave: primary.currentWaveLabel,
            reliability: Math.min(1, Math.max(0, primary.waveScore / 100)),
            invalidationLevel: Number.isFinite(primary.invalidationLevel) ? primary.invalidationLevel : null,
            fibConfluence: primary.fibRetracements.length > 0 || primary.fibExtensions.length > 0,
            alternativeCountNote: res.alternativeCounts[0]?.summary ?? null,
            forcedCountAvoided: false,
            summary: `${primary.patternType} ${primary.direction} (Wave ${primary.currentWaveLabel}, score ${primary.waveScore})`
        };
    } catch {
        return {
            available: false,
            direction: "NEUTRAL",
            patternType: "UNAVAILABLE",
            currentWave: null,
            reliability: 0,
            invalidationLevel: null,
            fibConfluence: false,
            alternativeCountNote: null,
            forcedCountAvoided: true,
            summary: "Elliott Wave engine skipped safely"
        };
    }
}
