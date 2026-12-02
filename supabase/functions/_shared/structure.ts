import type { Candle } from "./indicators.ts";

export const MarketStructureState = {
    UPTREND_HH_HL: "UPTREND_HH_HL",
    DOWNTREND_LH_LL: "DOWNTREND_LH_LL",
    RANGING: "RANGING",
    TRANSITION: "TRANSITION"
} as const;
export type MarketStructureState = (typeof MarketStructureState)[keyof typeof MarketStructureState];

export const StructureBreakType = {
    BOS_BULLISH: "BOS_BULLISH",
    BOS_BEARISH: "BOS_BEARISH",
    CHOCH_BULLISH: "CHOCH_BULLISH",
    CHOCH_BEARISH: "CHOCH_BEARISH"
} as const;
export type StructureBreakType = (typeof StructureBreakType)[keyof typeof StructureBreakType];

export const StructureConfirmationState = {
    BULLISH_CONFIRMED: "BULLISH_CONFIRMED",
    BEARISH_CONFIRMED: "BEARISH_CONFIRMED",
    MIXED: "MIXED",
    UNCONFIRMED: "UNCONFIRMED"
} as const;
export type StructureConfirmationState = (typeof StructureConfirmationState)[keyof typeof StructureConfirmationState];

export interface StructureBreakEvent {
    type: StructureBreakType;
    brokenLevel: number;
    barIndex: number;
    ageBars: number;
    closePrice: number;
}

export interface MarketStructureAnalysis {
    state: MarketStructureState;
    lastEvent: StructureBreakEvent | null;
    latestBos: StructureBreakEvent | null;
    latestChoch: StructureBreakEvent | null;
    lastSwingHigh: number | null;
    lastSwingLow: number | null;
    swingHighCount: number;
    swingLowCount: number;
    details: string[];
    externalState: MarketStructureState;
    internalState: MarketStructureState;
    externalLastEvent: StructureBreakEvent | null;
    internalLastEvent: StructureBreakEvent | null;
    structureConfirmation: StructureConfirmationState;
    externalSwingHigh: number | null;
    externalSwingLow: number | null;
    minDisplacementAtr: number;
}

export interface CausalStructureResult {
    analysis: MarketStructureAnalysis;
    pivotHighs: [number, number][]; // [index, price]
    pivotLows: [number, number][];
    externalPivotHighs: [number, number][];
    externalPivotLows: [number, number][];
}

interface StructureRun {
    state: MarketStructureState;
    pivotHighs: [number, number][];
    pivotLows: [number, number][];
    lastEvent: StructureBreakEvent | null;
    latestBos: StructureBreakEvent | null;
    latestChoch: StructureBreakEvent | null;
}

export function classifySwingSequence(
    pivotHighs: [number, number][],
    pivotLows: [number, number][],
    latestClose: number,
    atr: number
): MarketStructureState {
    if (pivotHighs.length < 2 || pivotLows.length < 2) return MarketStructureState.RANGING;
    const h1 = pivotHighs[pivotHighs.length - 2][1];
    const h2 = pivotHighs[pivotHighs.length - 1][1];
    const l1 = pivotLows[pivotLows.length - 2][1];
    const l2 = pivotLows[pivotLows.length - 1][1];

    const hh = h2 > h1 + atr * 0.1;
    const hl = l2 > l1 + atr * 0.1;
    const lh = h2 < h1 - atr * 0.1;
    const ll = l2 < l1 - atr * 0.1;

    if (hh && hl && latestClose >= l2) return MarketStructureState.UPTREND_HH_HL;
    if (lh && ll && latestClose <= h2) return MarketStructureState.DOWNTREND_LH_LL;
    if ((hh && ll) || (lh && hl)) return MarketStructureState.RANGING;
    return MarketStructureState.TRANSITION;
}

function runCausalStructure(
    candles: Candle[],
    safeAtr: number,
    evalIndex: number,
    leftBars: number,
    rightBars: number,
    lookbackBars: number,
    minProminenceAtr: number,
    minBreakDisplacement: number
): StructureRun {
    const current = candles[evalIndex];
    const lookbackStart = Math.max(leftBars, evalIndex - lookbackBars);
    const maxPivotIdx = Math.max(lookbackStart, evalIndex - rightBars);
    const pivotHighs: [number, number][] = [];
    const pivotLows: [number, number][] = [];

    for (let p = lookbackStart; p <= maxPivotIdx; p++) {
        const h = candles[p].high;
        const l = candles[p].low;
        let isHighLeft = true;
        for (let it = 1; it <= leftBars; it++) {
            if (h < candles[p - it].high) {
                isHighLeft = false;
                break;
            }
        }
        let isHighRight = true;
        for (let it = 1; it <= rightBars; it++) {
            if (h <= candles[p + it].high) {
                isHighRight = false;
                break;
            }
        }
        if (isHighLeft && isHighRight) {
            let neighborMinLow = Infinity;
            for (let it = p - leftBars; it <= p + rightBars; it++) {
                if (candles[it].low < neighborMinLow) neighborMinLow = candles[it].low;
            }
            if ((h - neighborMinLow) >= safeAtr * minProminenceAtr) {
                pivotHighs.push([p, h]);
            }
        }

        let isLowLeft = true;
        for (let it = 1; it <= leftBars; it++) {
            if (l > candles[p - it].low) {
                isLowLeft = false;
                break;
            }
        }
        let isLowRight = true;
        for (let it = 1; it <= rightBars; it++) {
            if (l >= candles[p + it].low) {
                isLowRight = false;
                break;
            }
        }
        if (isLowLeft && isLowRight) {
            let neighborMaxHigh = -Infinity;
            for (let it = p - leftBars; it <= p + rightBars; it++) {
                if (candles[it].high > neighborMaxHigh) neighborMaxHigh = candles[it].high;
            }
            if ((neighborMaxHigh - l) >= safeAtr * minProminenceAtr) {
                pivotLows.push([p, l]);
            }
        }
    }

    const state = classifySwingSequence(pivotHighs, pivotLows, current.close, safeAtr);

    // Group pivots by the bar when they are confirmed: (pivotIdx + rightBars)
    const highsByKnownBar = new Map<number, [number, number]>();
    for (const ph of pivotHighs) {
        highsByKnownBar.set(ph[0] + rightBars, ph);
    }
    const lowsByKnownBar = new Map<number, [number, number]>();
    for (const pl of pivotLows) {
        lowsByKnownBar.set(pl[0] + rightBars, pl);
    }

    let activeHigh: [number, number] | null = null;
    let activeHighBroken = false;
    let activeLow: [number, number] | null = null;
    let activeLowBroken = false;
    let bias = 0; // 1 = bullish, -1 = bearish

    let lastEvent: StructureBreakEvent | null = null;
    let latestBos: StructureBreakEvent | null = null;
    let latestChoch: StructureBreakEvent | null = null;

    for (let i = lookbackStart; i <= evalIndex; i++) {
        const newlyHigh = highsByKnownBar.get(i);
        if (newlyHigh) {
            activeHigh = newlyHigh;
            activeHighBroken = false;
        }
        const newlyLow = lowsByKnownBar.get(i);
        if (newlyLow) {
            activeLow = newlyLow;
            activeLowBroken = false;
        }

        const close = candles[i].close;
        if (activeHigh !== null && !activeHighBroken && close > activeHigh[1] + minBreakDisplacement) {
            const eventType = bias === -1 ? StructureBreakType.CHOCH_BULLISH : StructureBreakType.BOS_BULLISH;
            const evt: StructureBreakEvent = {
                type: eventType,
                brokenLevel: activeHigh[1],
                barIndex: i,
                ageBars: evalIndex - i,
                closePrice: close
            };
            lastEvent = evt;
            if (eventType === StructureBreakType.BOS_BULLISH) latestBos = evt;
            else latestChoch = evt;
            activeHighBroken = true;
            bias = 1;
        } else if (activeLow !== null && !activeLowBroken && close < activeLow[1] - minBreakDisplacement) {
            const eventType = bias === 1 ? StructureBreakType.CHOCH_BEARISH : StructureBreakType.BOS_BEARISH;
            const evt: StructureBreakEvent = {
                type: eventType,
                brokenLevel: activeLow[1],
                barIndex: i,
                ageBars: evalIndex - i,
                closePrice: close
            };
            lastEvent = evt;
            if (eventType === StructureBreakType.BOS_BEARISH) latestBos = evt;
            else latestChoch = evt;
            activeLowBroken = true;
            bias = -1;
        }
    }

    return {
        state,
        pivotHighs,
        pivotLows,
        lastEvent,
        latestBos,
        latestChoch
    };
}

function evaluateConfirmationState(
    internalState: MarketStructureState,
    externalState: MarketStructureState,
    internalEvent: StructureBreakEvent | null,
    externalEvent: StructureBreakEvent | null
): StructureConfirmationState {
    const extEventBull = externalEvent?.type === StructureBreakType.BOS_BULLISH || externalEvent?.type === StructureBreakType.CHOCH_BULLISH;
    const extEventBear = externalEvent?.type === StructureBreakType.BOS_BEARISH || externalEvent?.type === StructureBreakType.CHOCH_BEARISH;
    const intEventBull = internalEvent?.type === StructureBreakType.BOS_BULLISH || internalEvent?.type === StructureBreakType.CHOCH_BULLISH;
    const intEventBear = internalEvent?.type === StructureBreakType.BOS_BEARISH || internalEvent?.type === StructureBreakType.CHOCH_BEARISH;

    const extBull = externalState === MarketStructureState.UPTREND_HH_HL ||
        (extEventBull && externalState !== MarketStructureState.DOWNTREND_LH_LL);
    const extBear = externalState === MarketStructureState.DOWNTREND_LH_LL ||
        (extEventBear && externalState !== MarketStructureState.UPTREND_HH_HL);

    const intBull = internalState === MarketStructureState.UPTREND_HH_HL ||
        (intEventBull && internalState !== MarketStructureState.DOWNTREND_LH_LL);
    const intBear = internalState === MarketStructureState.DOWNTREND_LH_LL ||
        (intEventBear && internalState !== MarketStructureState.UPTREND_HH_HL);

    if ((extBull && intBear) || (extBear && intBull)) return StructureConfirmationState.MIXED;
    if (extBull && intBull) return StructureConfirmationState.BULLISH_CONFIRMED;
    if (extBear && intBear) return StructureConfirmationState.BEARISH_CONFIRMED;
    if (intBull && externalState !== MarketStructureState.DOWNTREND_LH_LL) return StructureConfirmationState.BULLISH_CONFIRMED;
    if (intBear && externalState !== MarketStructureState.UPTREND_HH_HL) return StructureConfirmationState.BEARISH_CONFIRMED;
    return StructureConfirmationState.UNCONFIRMED;
}

export function analyzeMarketStructure(
    candles: Candle[],
    atr: number,
    evalIndex = candles.length - 1,
    leftBars = 3,
    rightBars = 2,
    lookbackBars = 120
): CausalStructureResult {
    if (candles.length === 0 || evalIndex < 15 || evalIndex > candles.length - 1) {
        return {
            analysis: {
                state: MarketStructureState.RANGING,
                lastEvent: null,
                latestBos: null,
                latestChoch: null,
                lastSwingHigh: null,
                lastSwingLow: null,
                swingHighCount: 0,
                swingLowCount: 0,
                details: ["Insufficient closed history for market structure"],
                externalState: MarketStructureState.RANGING,
                internalState: MarketStructureState.RANGING,
                externalLastEvent: null,
                internalLastEvent: null,
                structureConfirmation: StructureConfirmationState.UNCONFIRMED,
                externalSwingHigh: null,
                externalSwingLow: null,
                minDisplacementAtr: 0.12
            },
            pivotHighs: [],
            pivotLows: [],
            externalPivotHighs: [],
            externalPivotLows: []
        };
    }

    const current = candles[evalIndex];
    const safeAtr = Math.max(atr, current.close * 0.001);
    const minInternalBuffer = Math.max(safeAtr * 0.05, current.close * 0.0003);
    const minExternalBuffer = Math.max(safeAtr * 0.12, current.close * 0.0006);

    const internal = runCausalStructure(
        candles,
        safeAtr,
        evalIndex,
        leftBars,
        rightBars,
        lookbackBars,
        0.0,
        minInternalBuffer
    );

    const external = runCausalStructure(
        candles,
        safeAtr,
        evalIndex,
        Math.max(leftBars + 2, 5),
        Math.max(rightBars + 1, 3),
        Math.max(lookbackBars, 160),
        0.35,
        minExternalBuffer
    );

    const effectiveExternalState = (external.pivotHighs.length >= 2 && external.pivotLows.length >= 2)
        ? external.state
        : internal.state;

    const confirmation = evaluateConfirmationState(
        internal.state,
        effectiveExternalState,
        internal.lastEvent,
        external.lastEvent
    );

    const lastSwingHigh = internal.pivotHighs.length > 0 ? internal.pivotHighs[internal.pivotHighs.length - 1][1] : null;
    const lastSwingLow = internal.pivotLows.length > 0 ? internal.pivotLows[internal.pivotLows.length - 1][1] : null;
    const externalSwingHigh = external.pivotHighs.length > 0
        ? external.pivotHighs[external.pivotHighs.length - 1][1]
        : lastSwingHigh;
    const externalSwingLow = external.pivotLows.length > 0
        ? external.pivotLows[external.pivotLows.length - 1][1]
        : lastSwingLow;

    const details: string[] = [
        `Internal: ${internal.state} • External: ${effectiveExternalState}`,
        `Structure Confirmation: ${confirmation}`
    ];

    return {
        analysis: {
            state: internal.state,
            lastEvent: internal.lastEvent,
            latestBos: internal.latestBos,
            latestChoch: internal.latestChoch,
            lastSwingHigh,
            lastSwingLow,
            swingHighCount: internal.pivotHighs.length,
            swingLowCount: internal.pivotLows.length,
            details,
            externalState: effectiveExternalState,
            internalState: internal.state,
            externalLastEvent: external.lastEvent,
            internalLastEvent: internal.lastEvent,
            structureConfirmation: confirmation,
            externalSwingHigh,
            externalSwingLow,
            minDisplacementAtr: minExternalBuffer / safeAtr
        },
        pivotHighs: internal.pivotHighs,
        pivotLows: internal.pivotLows,
        externalPivotHighs: external.pivotHighs,
        externalPivotLows: external.pivotLows
    };
}
