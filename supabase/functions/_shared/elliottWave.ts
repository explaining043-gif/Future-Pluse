import {
    type Candle,
    computeAtr,
    computeMacd,
    computeRsi,
    computeSma
} from "./indicators.ts";
import { analyzeMarketStructure, MarketStructureState, type MarketStructureAnalysis } from "./structure.ts";

export type WaveDirection = "BULLISH" | "BEARISH" | "NEUTRAL";
export type WaveValidityState = "VALID" | "PROVISIONAL" | "INVALID" | "UNAVAILABLE";
export type WaveDegree = "Primary" | "Intermediate" | "Minor" | "Minute" | "Minuette" | "Subminuette";
export type WavePatternType =
    | "IMPULSE"
    | "LEADING_DIAGONAL"
    | "ENDING_DIAGONAL"
    | "ZIGZAG"
    | "FLAT_REGULAR"
    | "FLAT_EXPANDED"
    | "FLAT_RUNNING"
    | "DOUBLE_ZIGZAG"
    | "TRIPLE_ZIGZAG"
    | "DOUBLE_THREE"
    | "TRIPLE_THREE"
    | "TRIANGLE_CONTRACTING"
    | "TRIANGLE_EXPANDING"
    | "UNCLASSIFIED";

export type WaveReversalState = "NONE" | "POTENTIAL" | "CONFIRMED" | "INVALIDATED";

export interface WavePivot {
    index: number;
    timestampMillis: number;
    price: number;
    isHigh: boolean;
    isConfirmed: boolean;
    confirmedAtIndex: number;
    atrProminence: number;
}

export interface WaveLeg {
    label: string;
    startPivot: WavePivot;
    endPivot: WavePivot;
    priceChange: number;
    priceChangePct: number;
    retracementRatio: number | null;
    extensionRatio: number | null;
    isProvisional: boolean;
}

export interface WaveFibonacciTarget {
    label: string;
    ratio: number;
    price: number;
    sourceWave: string;
    isExtension: boolean;
}

export interface WaveRuleCheck {
    ruleName: string;
    passed: boolean;
    isHardRule: boolean;
    detail: string;
}

export interface WaveCountCandidate {
    id: string;
    rank: number;
    patternType: WavePatternType;
    direction: WaveDirection;
    degree: WaveDegree;
    currentWaveLabel: string;
    currentPhaseNote: string;
    validityState: WaveValidityState;
    waveScore: number;
    invalidationLevel: number;
    invalidationReason: string;
    confirmationCondition: string;
    pivots: WavePivot[];
    legs: WaveLeg[];
    fibRetracements: WaveFibonacciTarget[];
    fibExtensions: WaveFibonacciTarget[];
    ruleChecks: WaveRuleCheck[];
    summary: string;
    isAutoInvalidated: boolean;
}

export interface MtfWaveSnapshot {
    timeframe: string;
    degree: WaveDegree;
    primaryDirection: WaveDirection;
    patternType: WavePatternType;
    currentWaveLabel: string;
    validityState: WaveValidityState;
    waveScore: number;
    invalidationLevel: number | null;
    summary: string;
}

export interface MtfWaveAlignment {
    hierarchySnapshots: Record<string, MtfWaveSnapshot>;
    overallWaveBias: WaveDirection;
    alignmentScore: number;
    nestingSummary: string;
    conflicts: string[];
    missingTimeframes: string[];
}

export interface WaveReversalSignal {
    state: WaveReversalState;
    reversalDirection: WaveDirection;
    triggerWave: string;
    exhaustionPrice: number | null;
    confirmationTriggerPrice: number | null;
    invalidationPrice: number | null;
    divergenceDetected: boolean;
    volumeClimaxOrFade: boolean;
    fibTargetConfluence: boolean;
    confluenceFactors: string[];
    reason: string;
}

export interface ElliottWaveSignalImpact {
    confluenceAdjustment: number;
    waveAlignedWithSignal: boolean;
    waveBlocksSignal: boolean;
    blockReason: string | null;
    alignedTargets: WaveFibonacciTarget[];
    tighterInvalidationLevel: number | null;
    summary: string;
}

export interface ElliottWaveAnalysis {
    symbol: string;
    timeframe: string;
    evaluatedAtMillis: number;
    latestClosedCandleTimeMillis: number;
    validityState: WaveValidityState;
    primaryCount: WaveCountCandidate | null;
    alternativeCounts: WaveCountCandidate[];
    mtfAlignment: MtfWaveAlignment;
    reversalSignal: WaveReversalSignal;
    signalImpact: ElliottWaveSignalImpact;
    dataCoverageNote: string;
}

export interface CloudElliottWaveSummary {
    pattern: string | null;
    direction: string | null;
    degree: string | null;
    current_wave: string | null;
    validity: string | null;
    wave_quality_score: number;
    invalidation_price: number | null;
    mtf_alignment: string | null;
    reversal_state: string;
    primary_summary: string | null;
    alt_summary: string | null;
}

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

function isCorrectivePattern(p: WavePatternType): boolean {
    return p !== "IMPULSE" && p !== "LEADING_DIAGONAL" && p !== "ENDING_DIAGONAL";
}

export function detectAdaptiveWavePivots(
    candles: Candle[],
    atrSeries: (number | null)[],
    evalIndex: number,
    leftBars = 3,
    rightBars = 3,
    minAtrSwing = 0.85
): { pivots: WavePivot[]; confirmedCount: number; hasProvisionalPivot: boolean } {
    if (evalIndex < leftBars + rightBars + 2 || candles.length === 0) {
        return { pivots: [], confirmedCount: 0, hasProvisionalPivot: false };
    }
    const maxConfirmedCenter = evalIndex - rightBars;
    const raw: WavePivot[] = [];

    for (let i = leftBars; i <= maxConfirmedCenter; i++) {
        const c = candles[i];
        const atr = Math.max(atrSeries[i] ?? c.close * 0.01, c.close * 0.001);
        let isH = true;
        let isL = true;
        for (let k = i - leftBars; k <= i + rightBars; k++) {
            if (k === i) continue;
            if (candles[k].high > c.high) isH = false;
            if (candles[k].low < c.low) isL = false;
        }
        if (isH && !isL) {
            raw.push({
                index: i,
                timestampMillis: c.openTime,
                price: c.high,
                isHigh: true,
                isConfirmed: true,
                confirmedAtIndex: i + rightBars,
                atrProminence: (c.high - c.low) / atr
            });
        } else if (isL && !isH) {
            raw.push({
                index: i,
                timestampMillis: c.openTime,
                price: c.low,
                isHigh: false,
                isConfirmed: true,
                confirmedAtIndex: i + rightBars,
                atrProminence: (c.high - c.low) / atr
            });
        }
    }

    const alternating: WavePivot[] = [];
    for (const cand of raw) {
        if (alternating.length === 0) {
            alternating.push(cand);
            continue;
        }
        const last = alternating[alternating.length - 1];
        if (last.isHigh === cand.isHigh) {
            if ((cand.isHigh && cand.price > last.price) || (!cand.isHigh && cand.price < last.price)) {
                alternating[alternating.length - 1] = cand;
            }
        } else {
            const atr = Math.max(atrSeries[cand.index] ?? cand.price * 0.01, cand.price * 0.001);
            const swingAtr = Math.abs(cand.price - last.price) / atr;
            if (swingAtr >= minAtrSwing || alternating.length < 3) {
                alternating.push({ ...cand, atrProminence: swingAtr });
            }
        }
    }

    const lastConf = alternating[alternating.length - 1];
    let hasProvisional = false;
    if (lastConf && lastConf.index < evalIndex) {
        const tailStart = lastConf.index + 1;
        const tailAtr = Math.max(atrSeries[evalIndex] ?? candles[evalIndex].close * 0.01, candles[evalIndex].close * 0.001);
        let bestIdx = tailStart;
        let bestPrice = lastConf.isHigh ? candles[tailStart].low : candles[tailStart].high;
        for (let k = tailStart + 1; k <= evalIndex; k++) {
            const p = lastConf.isHigh ? candles[k].low : candles[k].high;
            if ((lastConf.isHigh && p < bestPrice) || (!lastConf.isHigh && p > bestPrice)) {
                bestPrice = p;
                bestIdx = k;
            }
        }
        const prom = Math.abs(bestPrice - lastConf.price) / tailAtr;
        if (prom >= minAtrSwing * 0.65) {
            alternating.push({
                index: bestIdx,
                timestampMillis: candles[bestIdx].openTime,
                price: bestPrice,
                isHigh: !lastConf.isHigh,
                isConfirmed: false,
                confirmedAtIndex: evalIndex,
                atrProminence: prom
            });
            hasProvisional = true;
        }
    }

    return {
        pivots: alternating,
        confirmedCount: alternating.filter(p => p.isConfirmed).length,
        hasProvisionalPivot: hasProvisional
    };
}

export function classifyWaveDegree(tf: string, pivots: WavePivot[]): WaveDegree {
    const span = pivots.length >= 2 ? pivots[pivots.length - 1].index - pivots[0].index : 0;
    if (tf === "1d") return span >= 45 ? "Primary" : "Intermediate";
    if (tf === "4h") return span >= 55 ? "Intermediate" : "Minor";
    if (tf === "1h") return span >= 60 ? "Minor" : "Minute";
    if (tf === "15m") return span >= 60 ? "Minute" : "Minuette";
    return "Subminuette";
}

interface RawHyp {
    id: string;
    patternType: WavePatternType;
    direction: WaveDirection;
    currentWaveLabel: string;
    currentPhaseNote: string;
    pivots: WavePivot[];
    legs: WaveLeg[];
    ruleChecks: WaveRuleCheck[];
    invalidationLevel: number;
    invalidationReason: string;
    confirmationCondition: string;
    hintScore: number;
}

function buildLeg(label: string, s: WavePivot, e: WavePivot, ret: number | null = null, ext: number | null = null): WaveLeg {
    return {
        label,
        startPivot: s,
        endPivot: e,
        priceChange: e.price - s.price,
        priceChangePct: s.price > 0 ? ((e.price - s.price) / s.price) * 100 : 0,
        retracementRatio: ret,
        extensionRatio: ext,
        isProvisional: !s.isConfirmed || !e.isConfirmed
    };
}

function generateRawHypotheses(candles: Candle[], pivots: WavePivot[], atr: number, evalIndex: number): RawHyp[] {
    const hyps: RawHyp[] = [];
    const safeAtr = Math.max(atr, candles[evalIndex].close * 0.001);
    const wickTol = safeAtr * 0.15;

    // 1. Completed 6-pivot Impulse (0-1-2-3-4-5)
    for (let start = Math.max(0, pivots.length - 8); start <= pivots.length - 6; start++) {
        const w = pivots.slice(start, start + 6);
        const [p0, p1, p2, p3, p4, p5] = w;
        if (!p0.isHigh && p1.isHigh && !p2.isHigh && p3.isHigh && !p4.isHigh && p5.isHigh) {
            const l1 = p1.price - p0.price;
            const l3 = p3.price - p2.price;
            const l5 = p5.price - p4.price;
            const r2 = l1 > 0 ? (p1.price - p2.price) / l1 : 99;
            const r4 = l3 > 0 ? (p3.price - p4.price) / l3 : 99;
            const w2Ok = p2.price > p0.price;
            const w3NotShortest = l3 >= Math.min(l1, l5) * 0.99 && l3 > l1 * 0.6;
            const w4CloseSafe = candles.slice(p3.index, p5.index + 1).every(c => c.close >= p1.price - 1e-9);
            const w4NonOverlap = p4.price > p1.price || (p4.price >= p1.price - wickTol && w4CloseSafe);
            const rules: WaveRuleCheck[] = [
                { ruleName: "W2 Origin Rule", passed: w2Ok, isHardRule: true, detail: `W2 retraced ${(r2 * 100).toFixed(1)}%` },
                { ruleName: "W3 Never Shortest", passed: w3NotShortest, isHardRule: true, detail: `W3=${l3.toFixed(4)} vs W1=${l1.toFixed(4)} W5=${l5.toFixed(4)}` },
                { ruleName: "W4-W1 Non-Overlap", passed: w4NonOverlap, isHardRule: true, detail: `W4 low ${p4.price.toFixed(4)} vs W1 ${p1.price.toFixed(4)}` },
                { ruleName: "Alternation (W2 vs W4)", passed: Math.abs(r2 - r4) >= 0.12, isHardRule: false, detail: `W2=${(r2 * 100).toFixed(0)}% W4=${(r4 * 100).toFixed(0)}%` }
            ];
            hyps.push({
                id: `IMP_BULL_6_${p0.index}_${p5.index}`,
                patternType: "IMPULSE",
                direction: "BULLISH",
                currentWaveLabel: p5.index >= evalIndex - 3 ? "Wave 5 Terminal" : "Post-Wave 5",
                currentPhaseNote: "Completed bullish 5-wave impulse",
                pivots: w,
                legs: [
                    buildLeg("W1", p0, p1),
                    buildLeg("W2", p1, p2, r2),
                    buildLeg("W3", p2, p3, null, l1 > 0 ? l3 / l1 : null),
                    buildLeg("W4", p3, p4, r4),
                    buildLeg("W5", p4, p5, null, l1 > 0 ? l5 / l1 : null)
                ],
                ruleChecks: rules,
                invalidationLevel: p4.price,
                invalidationReason: `Closed bar below W4 low (${p4.price.toFixed(4)})`,
                confirmationCondition: `Hold above ${p4.price.toFixed(4)} or break W5 high`,
                hintScore: (w2Ok && w3NotShortest && w4NonOverlap ? 72 : 28) + (p5.index >= evalIndex - 4 ? 10 : 0)
            });
        } else if (p0.isHigh && !p1.isHigh && p2.isHigh && !p3.isHigh && p4.isHigh && !p5.isHigh) {
            const l1 = p0.price - p1.price;
            const l3 = p2.price - p3.price;
            const l5 = p4.price - p5.price;
            const r2 = l1 > 0 ? (p2.price - p1.price) / l1 : 99;
            const r4 = l3 > 0 ? (p4.price - p3.price) / l3 : 99;
            const w2Ok = p2.price < p0.price;
            const w3NotShortest = l3 >= Math.min(l1, l5) * 0.99 && l3 > l1 * 0.6;
            const w4CloseSafe = candles.slice(p3.index, p5.index + 1).every(c => c.close <= p1.price + 1e-9);
            const w4NonOverlap = p4.price < p1.price || (p4.price <= p1.price + wickTol && w4CloseSafe);
            const rules: WaveRuleCheck[] = [
                { ruleName: "W2 Origin Rule", passed: w2Ok, isHardRule: true, detail: `W2 retraced ${(r2 * 100).toFixed(1)}%` },
                { ruleName: "W3 Never Shortest", passed: w3NotShortest, isHardRule: true, detail: `W3=${l3.toFixed(4)} vs W1=${l1.toFixed(4)} W5=${l5.toFixed(4)}` },
                { ruleName: "W4-W1 Non-Overlap", passed: w4NonOverlap, isHardRule: true, detail: `W4 high ${p4.price.toFixed(4)} vs W1 ${p1.price.toFixed(4)}` },
                { ruleName: "Alternation (W2 vs W4)", passed: Math.abs(r2 - r4) >= 0.12, isHardRule: false, detail: `W2=${(r2 * 100).toFixed(0)}% W4=${(r4 * 100).toFixed(0)}%` }
            ];
            hyps.push({
                id: `IMP_BEAR_6_${p0.index}_${p5.index}`,
                patternType: "IMPULSE",
                direction: "BEARISH",
                currentWaveLabel: p5.index >= evalIndex - 3 ? "Wave 5 Terminal" : "Post-Wave 5",
                currentPhaseNote: "Completed bearish 5-wave impulse",
                pivots: w,
                legs: [
                    buildLeg("W1", p0, p1),
                    buildLeg("W2", p1, p2, r2),
                    buildLeg("W3", p2, p3, null, l1 > 0 ? l3 / l1 : null),
                    buildLeg("W4", p3, p4, r4),
                    buildLeg("W5", p4, p5, null, l1 > 0 ? l5 / l1 : null)
                ],
                ruleChecks: rules,
                invalidationLevel: p4.price,
                invalidationReason: `Closed bar above W4 high (${p4.price.toFixed(4)})`,
                confirmationCondition: `Hold below ${p4.price.toFixed(4)} or break W5 low`,
                hintScore: (w2Ok && w3NotShortest && w4NonOverlap ? 72 : 28) + (p5.index >= evalIndex - 4 ? 10 : 0)
            });
        }
    }

    // 2. Developing Impulse 5 pivots (Wave 4 -> Wave 5)
    if (pivots.length >= 5) {
        const w = pivots.slice(-5);
        const [p0, p1, p2, p3, p4] = w;
        if (!p0.isHigh && p1.isHigh && !p2.isHigh && p3.isHigh && !p4.isHigh) {
            const l1 = p1.price - p0.price;
            const l3 = p3.price - p2.price;
            const r2 = l1 > 0 ? (p1.price - p2.price) / l1 : 99;
            const r4 = l3 > 0 ? (p3.price - p4.price) / l3 : 99;
            const w2Ok = p2.price > p0.price;
            const w3Strong = l3 > l1 * 0.9;
            const w4CloseSafe = candles.slice(p3.index, evalIndex + 1).every(c => c.close >= p1.price - 1e-9);
            const w4Ok = p4.price > p1.price || (p4.price >= p1.price - wickTol && w4CloseSafe);
            hyps.push({
                id: `IMP_BULL_5_${p0.index}_${p4.index}`,
                patternType: "IMPULSE",
                direction: "BULLISH",
                currentWaveLabel: "Wave 4 -> 5",
                currentPhaseNote: "Developing Wave 5 upside continuation after W4 pullback",
                pivots: w,
                legs: [
                    buildLeg("W1", p0, p1),
                    buildLeg("W2", p1, p2, r2),
                    buildLeg("W3", p2, p3, null, l1 > 0 ? l3 / l1 : null),
                    buildLeg("W4", p3, p4, r4)
                ],
                ruleChecks: [
                    { ruleName: "W2 Origin Rule", passed: w2Ok, isHardRule: true, detail: `W2 retraced ${(r2 * 100).toFixed(1)}%` },
                    { ruleName: "W3 Expansion Strength", passed: w3Strong, isHardRule: true, detail: `W3/W1 = ${(l1 > 0 ? l3 / l1 : 0).toFixed(2)}x` },
                    { ruleName: "W4-W1 Non-Overlap", passed: w4Ok, isHardRule: true, detail: `W4 low ${p4.price.toFixed(4)} vs W1 ${p1.price.toFixed(4)}` }
                ],
                invalidationLevel: p1.price,
                invalidationReason: `Closed candle below W1 peak (${p1.price.toFixed(4)})`,
                confirmationCondition: `Closed breakout above W3 high (${p3.price.toFixed(4)})`,
                hintScore: w2Ok && w3Strong && w4Ok ? 76 : 30
            });
        } else if (p0.isHigh && !p1.isHigh && p2.isHigh && !p3.isHigh && p4.isHigh) {
            const l1 = p0.price - p1.price;
            const l3 = p2.price - p3.price;
            const r2 = l1 > 0 ? (p2.price - p1.price) / l1 : 99;
            const r4 = l3 > 0 ? (p4.price - p3.price) / l3 : 99;
            const w2Ok = p2.price < p0.price;
            const w3Strong = l3 > l1 * 0.9;
            const w4CloseSafe = candles.slice(p3.index, evalIndex + 1).every(c => c.close <= p1.price + 1e-9);
            const w4Ok = p4.price < p1.price || (p4.price <= p1.price + wickTol && w4CloseSafe);
            hyps.push({
                id: `IMP_BEAR_5_${p0.index}_${p4.index}`,
                patternType: "IMPULSE",
                direction: "BEARISH",
                currentWaveLabel: "Wave 4 -> 5",
                currentPhaseNote: "Developing Wave 5 downside continuation after W4 bounce",
                pivots: w,
                legs: [
                    buildLeg("W1", p0, p1),
                    buildLeg("W2", p1, p2, r2),
                    buildLeg("W3", p2, p3, null, l1 > 0 ? l3 / l1 : null),
                    buildLeg("W4", p3, p4, r4)
                ],
                ruleChecks: [
                    { ruleName: "W2 Origin Rule", passed: w2Ok, isHardRule: true, detail: `W2 retraced ${(r2 * 100).toFixed(1)}%` },
                    { ruleName: "W3 Expansion Strength", passed: w3Strong, isHardRule: true, detail: `W3/W1 = ${(l1 > 0 ? l3 / l1 : 0).toFixed(2)}x` },
                    { ruleName: "W4-W1 Non-Overlap", passed: w4Ok, isHardRule: true, detail: `W4 high ${p4.price.toFixed(4)} vs W1 ${p1.price.toFixed(4)}` }
                ],
                invalidationLevel: p1.price,
                invalidationReason: `Closed candle above W1 trough (${p1.price.toFixed(4)})`,
                confirmationCondition: `Closed breakdown below W3 low (${p3.price.toFixed(4)})`,
                hintScore: w2Ok && w3Strong && w4Ok ? 76 : 30
            });
        }
    }

    // 3. Corrective ABC (Zigzag or Flat) on last 4 pivots
    if (pivots.length >= 4) {
        const w = pivots.slice(-4);
        const [p0, pA, pB, pC] = w;
        if (p0.isHigh && !pA.isHigh && pB.isHigh && !pC.isHigh) {
            const lenA = p0.price - pA.price;
            const lenC = pB.price - pC.price;
            const retB = lenA > 0 ? (pB.price - pA.price) / lenA : 0;
            const isFlat = retB >= 0.85;
            const pat: WavePatternType = !isFlat ? "ZIGZAG" : pB.price > p0.price && pC.price < pA.price ? "FLAT_EXPANDED" : pC.price > pA.price ? "FLAT_RUNNING" : "FLAT_REGULAR";
            const bValid = isFlat ? retB <= 1.382 : retB < 0.90;
            hyps.push({
                id: `CORR_DOWN_${pat}_${p0.index}_${pC.index}`,
                patternType: pat,
                direction: "BEARISH",
                currentWaveLabel: pC.index >= evalIndex - 3 ? "Wave C Terminal" : "Wave C",
                currentPhaseNote: "Downward ABC correction completing",
                pivots: w,
                legs: [buildLeg("A", p0, pA), buildLeg("B", pA, pB, retB), buildLeg("C", pB, pC, null, lenA > 0 ? lenC / lenA : null)],
                ruleChecks: [{ ruleName: "Wave B Retracement Cap", passed: bValid, isHardRule: true, detail: `B=${(retB * 100).toFixed(1)}%` }],
                invalidationLevel: pB.price,
                invalidationReason: `Closed bar above Wave B (${pB.price.toFixed(4)})`,
                confirmationCondition: `Break below A (${pA.price.toFixed(4)}) or reversal reclaim`,
                hintScore: bValid ? 66 : 32
            });
        } else if (!p0.isHigh && pA.isHigh && !pB.isHigh && pC.isHigh) {
            const lenA = pA.price - p0.price;
            const lenC = pC.price - pB.price;
            const retB = lenA > 0 ? (pA.price - pB.price) / lenA : 0;
            const isFlat = retB >= 0.85;
            const pat: WavePatternType = !isFlat ? "ZIGZAG" : pB.price < p0.price && pC.price > pA.price ? "FLAT_EXPANDED" : pC.price < pA.price ? "FLAT_RUNNING" : "FLAT_REGULAR";
            const bValid = isFlat ? retB <= 1.382 : retB < 0.90;
            hyps.push({
                id: `CORR_UP_${pat}_${p0.index}_${pC.index}`,
                patternType: pat,
                direction: "BULLISH",
                currentWaveLabel: pC.index >= evalIndex - 3 ? "Wave C Terminal" : "Wave C",
                currentPhaseNote: "Upward ABC recovery / counter-trend wave",
                pivots: w,
                legs: [buildLeg("A", p0, pA), buildLeg("B", pA, pB, retB), buildLeg("C", pB, pC, null, lenA > 0 ? lenC / lenA : null)],
                ruleChecks: [{ ruleName: "Wave B Retracement Cap", passed: bValid, isHardRule: true, detail: `B=${(retB * 100).toFixed(1)}%` }],
                invalidationLevel: pB.price,
                invalidationReason: `Closed bar below Wave B (${pB.price.toFixed(4)})`,
                confirmationCondition: `Break above A (${pA.price.toFixed(4)}) or exhaustion turn`,
                hintScore: bValid ? 66 : 32
            });
        }
    }

    // 4. Contracting Triangle & Ending Diagonal on last 6 pivots
    if (pivots.length >= 6) {
        const w = pivots.slice(-6);
        const [p0, p1, p2, p3, p4, p5] = w;
        const upWedge = !p0.isHigh && p1.isHigh && !p2.isHigh && p3.isHigh && !p4.isHigh && p5.isHigh;
        const dnWedge = p0.isHigh && !p1.isHigh && p2.isHigh && !p3.isHigh && p4.isHigh && !p5.isHigh;
        if (upWedge || dnWedge) {
            const l1 = Math.abs(p1.price - p0.price);
            const l3 = Math.abs(p3.price - p2.price);
            const l5 = Math.abs(p5.price - p4.price);
            const contracting = l1 > l3 && l3 > l5;
            const overlaps = upWedge ? p4.price < p1.price : p4.price > p1.price;
            if (contracting && overlaps) {
                hyps.push({
                    id: `DIAG_END_${p0.index}_${p5.index}`,
                    patternType: "ENDING_DIAGONAL",
                    direction: upWedge ? "BULLISH" : "BEARISH",
                    currentWaveLabel: "Diagonal W5",
                    currentPhaseNote: "Converging wedge ending diagonal",
                    pivots: w,
                    legs: [buildLeg("W1", p0, p1), buildLeg("W2", p1, p2), buildLeg("W3", p2, p3), buildLeg("W4", p3, p4), buildLeg("W5", p4, p5)],
                    ruleChecks: [
                        { ruleName: "Converging Contraction", passed: true, isHardRule: true, detail: "W1 > W3 > W5 contraction" },
                        { ruleName: "W4-W1 Diagonal Overlap", passed: true, isHardRule: false, detail: "Valid 3-3-3-3-3 diagonal overlap" }
                    ],
                    invalidationLevel: p4.price,
                    invalidationReason: `Closed break past W4 (${p4.price.toFixed(4)}) confirms diagonal reversal`,
                    confirmationCondition: "Post-W5 sharp reversal toward W2 origin",
                    hintScore: 68
                });
            }
        }
        const aRange = Math.abs(p1.price - p0.price);
        const bRange = Math.abs(p2.price - p1.price);
        const cRange = Math.abs(p3.price - p2.price);
        const dRange = Math.abs(p4.price - p3.price);
        const eRange = Math.abs(p5.price - p4.price);
        if (bRange < aRange && cRange < bRange && dRange < cRange && eRange <= dRange * 1.05) {
            hyps.push({
                id: `TRI_CONT_${p0.index}_${p5.index}`,
                patternType: "TRIANGLE_CONTRACTING",
                direction: "NEUTRAL",
                currentWaveLabel: "Wave E Breakout Watch",
                currentPhaseNote: "Contracting ABCDE compression",
                pivots: w,
                legs: [buildLeg("A", p0, p1), buildLeg("B", p1, p2), buildLeg("C", p2, p3), buildLeg("D", p3, p4), buildLeg("E", p4, p5)],
                ruleChecks: [{ ruleName: "Contracting Bounds", passed: true, isHardRule: true, detail: "Successive swings compress A->E" }],
                invalidationLevel: p3.price,
                invalidationReason: `Break past Wave C/D (${p3.price.toFixed(4)}) invalidates compression`,
                confirmationCondition: `Thrust break outside B/D (${p4.price.toFixed(4)})`,
                hintScore: 64
            });
        }
    }

    return hyps;
}

function evaluateFibs(hyp: RawHyp, atr: number): { retracements: WaveFibonacciTarget[]; extensions: WaveFibonacciTarget[]; fibScorePts: number } {
    const ret: WaveFibonacciTarget[] = [];
    const ext: WaveFibonacciTarget[] = [];
    let pts = 8;
    const isBull = hyp.direction === "BULLISH";
    if (!isCorrectivePattern(hyp.patternType) && hyp.pivots.length >= 4) {
        const [p0, p1, p2, p3] = hyp.pivots;
        const w1Len = Math.abs(p1.price - p0.price);
        if (w1Len > atr * 0.2) {
            for (const r of [0.382, 0.5, 0.618, 0.786]) {
                ret.push({
                    label: `W2 ${(r * 100).toFixed(1)}%`,
                    ratio: r,
                    price: isBull ? p1.price - w1Len * r : p1.price + w1Len * r,
                    sourceWave: "W1",
                    isExtension: false
                });
            }
            const actualW2 = Math.abs(p2.price - p1.price) / w1Len;
            if (actualW2 >= 0.35 && actualW2 <= 0.79) pts += 6;
            const actualW3 = Math.abs(p3.price - p2.price) / w1Len;
            if (actualW3 >= 1.25 && actualW3 <= 2.65) pts += 6;
            for (const r of [1.272, 1.618, 2.0]) {
                ext.push({
                    label: `W3 ${(r * 100).toFixed(1)}%`,
                    ratio: r,
                    price: isBull ? p2.price + w1Len * r : p2.price - w1Len * r,
                    sourceWave: "W1",
                    isExtension: true
                });
            }
        }
    } else if (hyp.pivots.length >= 3) {
        const [p0, pA, pB] = hyp.pivots;
        const lenA = Math.abs(pA.price - p0.price);
        if (lenA > atr * 0.2) {
            for (const r of [0.382, 0.5, 0.618]) {
                ret.push({
                    label: `B ${(r * 100).toFixed(1)}%`,
                    ratio: r,
                    price: pA.price < p0.price ? pA.price + lenA * r : pA.price - lenA * r,
                    sourceWave: "A",
                    isExtension: false
                });
            }
            for (const r of [1.0, 1.272, 1.618]) {
                ext.push({
                    label: `C ${(r * 100).toFixed(1)}%`,
                    ratio: r,
                    price: pA.price < p0.price ? pB.price - lenA * r : pB.price + lenA * r,
                    sourceWave: "A",
                    isExtension: true
                });
            }
            pts += 6;
        }
    }
    return { retracements: ret, extensions: ext, fibScorePts: clamp(pts, 0, 20) };
}

export function evaluateElliottWave(params: {
    symbol: string;
    entryTimeframe: string;
    candlesByTimeframe: Record<string, Candle[]>;
    nowMillis: number;
    allowStaleHistorical?: boolean;
    evalIndexOverride?: number;
    marketStructureOverride?: MarketStructureAnalysis;
    candidateIsShort?: boolean;
    netRrStopLoss?: number | null;
    htfWaveSnapshots?: Record<string, MtfWaveSnapshot>;
}): ElliottWaveAnalysis {
    const { symbol, entryTimeframe, candlesByTimeframe, nowMillis, allowStaleHistorical = false } = params;
    const rawEntry = candlesByTimeframe[entryTimeframe] ?? [];
    const closed = allowStaleHistorical
        ? [...rawEntry].sort((a, b) => a.openTime - b.openTime)
        : rawEntry.filter(c => c.closeTime <= nowMillis).sort((a, b) => a.openTime - b.openTime);

    const evalIndex = Math.min(params.evalIndexOverride ?? closed.length - 1, closed.length - 1);
    const latestClosedTime = evalIndex >= 0 ? closed[evalIndex].closeTime : nowMillis;

    if (closed.length < 45 || evalIndex < 25) {
        return {
            symbol,
            timeframe: entryTimeframe,
            evaluatedAtMillis: nowMillis,
            latestClosedCandleTimeMillis: latestClosedTime,
            validityState: "UNAVAILABLE",
            primaryCount: null,
            alternativeCounts: [],
            mtfAlignment: {
                hierarchySnapshots: {},
                overallWaveBias: "NEUTRAL",
                alignmentScore: 0,
                nestingSummary: "Insufficient closed bars",
                conflicts: [],
                missingTimeframes: [entryTimeframe]
            },
            reversalSignal: {
                state: "NONE",
                reversalDirection: "NEUTRAL",
                triggerWave: "N/A",
                exhaustionPrice: null,
                confirmationTriggerPrice: null,
                invalidationPrice: null,
                divergenceDetected: false,
                volumeClimaxOrFade: false,
                fibTargetConfluence: false,
                confluenceFactors: [],
                reason: `Insufficient closed bars (${closed.length}/45)`
            },
            signalImpact: {
                confluenceAdjustment: 0,
                waveAlignedWithSignal: false,
                waveBlocksSignal: false,
                blockReason: null,
                alignedTargets: [],
                tighterInvalidationLevel: null,
                summary: "Wave data unavailable"
            },
            dataCoverageNote: `Closed ${entryTimeframe} bars: ${closed.length} (min 45 needed)`
        };
    }

    const closes = closed.map(c => c.close);
    const atrSeries = computeAtr(closed, 14);
    const rsiSeries = computeRsi(closes, 14);
    const macd = computeMacd(closes);
    const volSma = computeSma(closed.map(c => c.volume), 20);
    const atr = Math.max(atrSeries[evalIndex] ?? closed[evalIndex].close * 0.01, closed[evalIndex].close * 0.001);
    const ms = params.marketStructureOverride ?? analyzeMarketStructure(closed, atr, evalIndex).analysis;

    const pivotRes = detectAdaptiveWavePivots(closed, atrSeries, evalIndex);
    const rawHyps = generateRawHypotheses(closed, pivotRes.pivots, atr, evalIndex);

    if (rawHyps.length === 0) {
        return {
            symbol,
            timeframe: entryTimeframe,
            evaluatedAtMillis: nowMillis,
            latestClosedCandleTimeMillis: latestClosedTime,
            validityState: "UNAVAILABLE",
            primaryCount: null,
            alternativeCounts: [],
            mtfAlignment: {
                hierarchySnapshots: params.htfWaveSnapshots ?? {},
                overallWaveBias: "NEUTRAL",
                alignmentScore: 0,
                nestingSummary: "Awaiting clearer wave pivots",
                conflicts: [],
                missingTimeframes: []
            },
            reversalSignal: {
                state: "NONE",
                reversalDirection: "NEUTRAL",
                triggerWave: "N/A",
                exhaustionPrice: null,
                confirmationTriggerPrice: null,
                invalidationPrice: null,
                divergenceDetected: false,
                volumeClimaxOrFade: false,
                fibTargetConfluence: false,
                confluenceFactors: [],
                reason: "No clear Elliott structure in current window"
            },
            signalImpact: {
                confluenceAdjustment: 0,
                waveAlignedWithSignal: false,
                waveBlocksSignal: false,
                blockReason: null,
                alignedTargets: [],
                tighterInvalidationLevel: null,
                summary: "Neutral / choppy pivots"
            },
            dataCoverageNote: `${pivotRes.confirmedCount} confirmed pivots; awaiting 4+ pivot geometry.`
        };
    }

    // MTF snapshots
    const snapshots: Record<string, MtfWaveSnapshot> = { ...(params.htfWaveSnapshots ?? {}) };
    const missing: string[] = [];
    for (const htf of ["1d", "4h", "1h"]) {
        if (htf === entryTimeframe) continue;
        if (!snapshots[htf]) {
            const c = candlesByTimeframe[htf];
            if (c && c.length >= 45) {
                const sub = evaluateElliottWave({
                    symbol,
                    entryTimeframe: htf,
                    candlesByTimeframe: { [htf]: c },
                    nowMillis,
                    allowStaleHistorical,
                    htfWaveSnapshots: {}
                });
                if (sub.primaryCount) {
                    snapshots[htf] = {
                        timeframe: htf,
                        degree: sub.primaryCount.degree,
                        primaryDirection: sub.primaryCount.direction,
                        patternType: sub.primaryCount.patternType,
                        currentWaveLabel: sub.primaryCount.currentWaveLabel,
                        validityState: sub.primaryCount.validityState,
                        waveScore: sub.primaryCount.waveScore,
                        invalidationLevel: sub.primaryCount.invalidationLevel,
                        summary: sub.primaryCount.summary
                    };
                }
            } else if (entryTimeframe === "15m") {
                missing.push(htf);
            }
        }
    }

    const curClose = closed[evalIndex].close;
    const scored: WaveCountCandidate[] = rawHyps.map((hyp) => {
        const tailStart = Math.max(0, (hyp.pivots[hyp.pivots.length - 1]?.index ?? 0) + 1);
        let autoInv = false;
        if (tailStart <= evalIndex && hyp.invalidationLevel > 0) {
            for (let idx = tailStart; idx <= evalIndex; idx++) {
                if (hyp.direction === "BULLISH" && closed[idx].close < hyp.invalidationLevel) { autoInv = true; break; }
                if (hyp.direction === "BEARISH" && closed[idx].close > hyp.invalidationLevel) { autoInv = true; break; }
            }
        }
        const hardOk = hyp.ruleChecks.filter(r => r.isHardRule).every(r => r.passed);
        const validity: WaveValidityState = (!hardOk || autoInv)
            ? "INVALID"
            : (pivotRes.hasProvisionalPivot ? "PROVISIONAL" : "VALID");

        const fib = evaluateFibs(hyp, atr);
        const deg = classifyWaveDegree(entryTimeframe, hyp.pivots);
        const structPts = validity === "INVALID" ? 6 : validity === "VALID" ? 23 : 19;

        const mtfDirs = Object.values(snapshots).map(s => s.primaryDirection).filter(d => d !== "NEUTRAL");
        const mtfAgreeCount = mtfDirs.filter(d => d === hyp.direction).length;
        const mtfPts = mtfDirs.length === 0 ? 10 : clamp(Math.round((mtfAgreeCount / mtfDirs.length) * 20), 4, 20);

        const rsiVal = rsiSeries[evalIndex] ?? 50;
        const macdH = macd.macdHist[evalIndex] ?? 0;
        const momPts = hyp.direction === "BULLISH"
            ? (macdH > 0 && rsiVal >= 45 && rsiVal <= 76 ? 9 : 4)
            : hyp.direction === "BEARISH"
            ? (macdH < 0 && rsiVal >= 24 && rsiVal <= 55 ? 9 : 4)
            : 5;

        const vAvg = volSma[evalIndex] ?? closed[evalIndex].volume;
        const vRat = vAvg > 0 ? closed[evalIndex].volume / vAvg : 1;
        const volPts = vRat >= 1.1 ? 8 : 5;
        const msPts = (hyp.direction === "BULLISH" && ms.state === MarketStructureState.UPTREND_HH_HL) ||
            (hyp.direction === "BEARISH" && ms.state === MarketStructureState.DOWNTREND_LH_LL) ? 9 : 5;
        const clarityPts = hyp.pivots.every(p => p.isConfirmed) ? 5 : 4;

        let total = structPts + fib.fibScorePts + mtfPts + momPts + volPts + msPts + clarityPts;
        if (validity === "INVALID") total = Math.min(total, 35);
        else if (validity === "PROVISIONAL") total = Math.min(total, 89);

        return {
            id: hyp.id,
            rank: 0,
            patternType: hyp.patternType,
            direction: hyp.direction,
            degree: deg,
            currentWaveLabel: hyp.currentWaveLabel,
            currentPhaseNote: hyp.currentPhaseNote,
            validityState: validity,
            waveScore: clamp(total, 0, 100),
            invalidationLevel: hyp.invalidationLevel,
            invalidationReason: hyp.invalidationReason,
            confirmationCondition: hyp.confirmationCondition,
            pivots: hyp.pivots,
            legs: hyp.legs,
            fibRetracements: fib.retracements,
            fibExtensions: fib.extensions,
            ruleChecks: hyp.ruleChecks,
            summary: `${hyp.direction} ${hyp.patternType} • ${hyp.currentWaveLabel} (${clamp(total, 0, 100)}/100)`,
            isAutoInvalidated: autoInv
        };
    });

    const sorted = [...scored].sort((a, b) => {
        const pA = a.validityState === "VALID" ? 2 : a.validityState === "PROVISIONAL" ? 1 : 0;
        const pB = b.validityState === "VALID" ? 2 : b.validityState === "PROVISIONAL" ? 1 : 0;
        if (pB !== pA) return pB - pA;
        return b.waveScore - a.waveScore;
    });

    const primary = sorted[0] ? { ...sorted[0], rank: 1 } : null;
    const alts = sorted
        .filter(c => primary && c.id !== primary.id && c.validityState !== "INVALID")
        .slice(0, 2)
        .map((c, idx) => ({ ...c, rank: idx + 2 }));

    if (primary) {
        snapshots[entryTimeframe] = {
            timeframe: entryTimeframe,
            degree: primary.degree,
            primaryDirection: primary.direction,
            patternType: primary.patternType,
            currentWaveLabel: primary.currentWaveLabel,
            validityState: primary.validityState,
            waveScore: primary.waveScore,
            invalidationLevel: primary.invalidationLevel,
            summary: primary.summary
        };
    }

    const bullW = Object.values(snapshots).filter(s => s.primaryDirection === "BULLISH").length;
    const bearW = Object.values(snapshots).filter(s => s.primaryDirection === "BEARISH").length;
    const overallBias: WaveDirection = bullW > bearW ? "BULLISH" : bearW > bullW ? "BEARISH" : (primary?.direction ?? "NEUTRAL");
    const conflicts: string[] = [];
    const s4h = snapshots["4h"];
    const s1d = snapshots["1d"];
    if (primary && s4h && s4h.primaryDirection !== "NEUTRAL" && primary.direction !== "NEUTRAL" && s4h.primaryDirection !== primary.direction) {
        conflicts.push(`Entry ${entryTimeframe} ${primary.direction} opposes 4H ${s4h.primaryDirection} (${s4h.currentWaveLabel})`);
    }
    if (primary && s1d && s1d.primaryDirection !== "NEUTRAL" && primary.direction !== "NEUTRAL" && s1d.primaryDirection !== primary.direction) {
        conflicts.push(`Entry ${entryTimeframe} ${primary.direction} opposes 1D ${s1d.primaryDirection}`);
    }

    const alignmentScore = clamp(
        Math.round((Math.max(bullW, bearW) / Math.max(1, Object.keys(snapshots).length)) * 100) - conflicts.length * 15,
        0,
        100
    );

    // Exhaustion Reversal Analyzer
    let revState: WaveReversalState = "NONE";
    let revDir: WaveDirection = "NEUTRAL";
    let revReason = "No terminal wave reversal trigger active";
    const factors: string[] = [];
    if (primary && (primary.currentWaveLabel.includes("Wave 5") || primary.currentWaveLabel.includes("Wave C") || primary.patternType === "ENDING_DIAGONAL")) {
        const revIsBull = primary.direction === "BEARISH";
        const prevR = rsiSeries[Math.max(0, evalIndex - 1)] ?? 50;
        const curR = rsiSeries[evalIndex] ?? 50;
        const rsiExt = revIsBull ? curR <= 35 : curR >= 65;
        if (rsiExt || (revIsBull ? curR > prevR : curR < prevR)) factors.push(`RSI ${curR.toFixed(1)}`);
        const fibHit = primary.fibExtensions.some(f => Math.abs(curClose - f.price) <= atr * 0.9);
        if (fibHit) factors.push("Fib extension zone");
        const brokeInv = revIsBull ? curClose > primary.invalidationLevel : curClose < primary.invalidationLevel;
        if (brokeInv && factors.length >= 1) {
            revState = "CONFIRMED";
            revDir = revIsBull ? "BULLISH" : "BEARISH";
            revReason = `Confirmed ${primary.currentWaveLabel} exhaustion reversal past ${primary.invalidationLevel.toFixed(4)}`;
        } else if (factors.length >= 2) {
            revState = "POTENTIAL";
            revDir = revIsBull ? "BULLISH" : "BEARISH";
            revReason = `Potential ${primary.currentWaveLabel} exhaustion watch (${factors.join(", ")})`;
        }
    }

    // Signal Impact (bounded -8..+6)
    let impactAdj = 0;
    let waveAligned = false;
    let waveBlocks = false;
    let blockReason: string | null = null;
    let alignedTargets: WaveFibonacciTarget[] = [];
    let tighterInv: number | null = null;
    let impactSummary = "Neutral wave context";

    if (primary && params.candidateIsShort !== undefined && primary.validityState !== "UNAVAILABLE") {
        const candDir: WaveDirection = params.candidateIsShort ? "BEARISH" : "BULLISH";
        if (primary.validityState === "INVALID") {
            impactAdj = -2;
            impactSummary = "Primary wave count INVALID (-2 pts)";
        } else if (revState === "CONFIRMED" && revDir !== candDir && primary.validityState === "VALID" && primary.waveScore >= 72) {
            impactAdj = -8;
            waveBlocks = true;
            blockReason = `Confirmed Elliott ${primary.currentWaveLabel} reversal opposes ${candDir} setup`;
            impactSummary = blockReason;
        } else if (primary.direction !== "NEUTRAL" && primary.direction !== candDir && !isCorrectivePattern(primary.patternType) && primary.validityState === "VALID" && primary.waveScore >= 75) {
            impactAdj = -6;
            impactSummary = `Headwind: ${primary.direction} ${primary.currentWaveLabel} opposes ${candDir} (-6 pts)`;
        } else if (primary.direction === candDir) {
            waveAligned = true;
            impactAdj = primary.validityState === "VALID" && primary.waveScore >= 78 && conflicts.length === 0 ? 5
                : primary.validityState === "VALID" && primary.waveScore >= 65 ? 3 : 2;
            alignedTargets = primary.fibExtensions.filter(t =>
                !params.candidateIsShort ? t.price > curClose + atr * 0.6 : t.price < curClose - atr * 0.6 && t.price > 0
            ).slice(0, 3);
            if (params.netRrStopLoss !== null && params.netRrStopLoss !== undefined) {
                if (!params.candidateIsShort && primary.invalidationLevel < curClose - atr * 0.4 && primary.invalidationLevel > params.netRrStopLoss) {
                    tighterInv = primary.invalidationLevel;
                } else if (params.candidateIsShort && primary.invalidationLevel > curClose + atr * 0.4 && primary.invalidationLevel < params.netRrStopLoss) {
                    tighterInv = primary.invalidationLevel;
                }
            }
            impactSummary = `+${impactAdj} wave confluence (${primary.patternType} • ${primary.currentWaveLabel})`;
        }
    }

    return {
        symbol,
        timeframe: entryTimeframe,
        evaluatedAtMillis: nowMillis,
        latestClosedCandleTimeMillis: latestClosedTime,
        validityState: primary?.validityState ?? "UNAVAILABLE",
        primaryCount: primary,
        alternativeCounts: alts,
        mtfAlignment: {
            hierarchySnapshots: snapshots,
            overallWaveBias: overallBias,
            alignmentScore,
            nestingSummary: Object.entries(snapshots).map(([tf, s]) => `${tf}:${s.currentWaveLabel}`).join(" | "),
            conflicts,
            missingTimeframes: missing
        },
        reversalSignal: {
            state: revState,
            reversalDirection: revDir,
            triggerWave: primary?.currentWaveLabel ?? "N/A",
            exhaustionPrice: primary?.pivots[primary.pivots.length - 1]?.price ?? null,
            confirmationTriggerPrice: primary?.invalidationLevel ?? null,
            invalidationPrice: primary?.pivots[primary.pivots.length - 1]?.price ?? null,
            divergenceDetected: false,
            volumeClimaxOrFade: false,
            fibTargetConfluence: factors.includes("Fib extension zone"),
            confluenceFactors: factors,
            reason: revReason
        },
        signalImpact: {
            confluenceAdjustment: clamp(impactAdj, -8, 6),
            waveAlignedWithSignal: waveAligned,
            waveBlocksSignal: waveBlocks,
            blockReason,
            alignedTargets,
            tighterInvalidationLevel: tighterInv,
            summary: impactSummary
        },
        dataCoverageNote: `${pivotRes.confirmedCount} confirmed pivots${pivotRes.hasProvisionalPivot ? " + 1 provisional" : ""}`
    };
}

export function toCloudElliottWaveSummary(ew: ElliottWaveAnalysis): CloudElliottWaveSummary {
    const p = ew.primaryCount;
    const alt = ew.alternativeCounts[0];
    return {
        pattern: p?.patternType ?? null,
        direction: p?.direction ?? null,
        degree: p?.degree ?? null,
        current_wave: p?.currentWaveLabel ?? null,
        validity: ew.validityState,
        wave_quality_score: p?.waveScore ?? 0,
        invalidation_price: p?.invalidationLevel ?? null,
        mtf_alignment: ew.mtfAlignment.nestingSummary || null,
        reversal_state: ew.reversalSignal.state,
        primary_summary: p?.summary ?? null,
        alt_summary: alt?.summary ?? null
    };
}
