import {
    MarketStructureState,
    StructureBreakType,
    type MarketStructureAnalysis
} from "./structure.ts";
import type { LiquidityAnalysis } from "./zones.ts";
import type { TrendBiasLevel } from "./mtfStructure.ts";
import {
    AdaptiveMtfMode,
    AdaptiveMtfRole,
    AdaptiveStrategyType,
    ReversalProgressionState,
    TrendLifecycleStage,
    type AdaptiveMtfAssessment,
    type AdaptiveMtfRoleAssessment,
    type TrendLifecycleReport
} from "./adaptiveModels.ts";

export interface MtfStatusLite {
    trendBias: TrendBiasLevel;
    marketStructure: MarketStructureState;
    rsi14: number;
    macdHist: number;
    adx14: number;
}

const TF_DURATION_MS: Record<string, number> = {
    "1d": 24 * 60 * 60 * 1000,
    "4h": 4 * 60 * 60 * 1000,
    "1h": 60 * 60 * 1000,
    "15m": 15 * 60 * 1000,
    "5m": 5 * 60 * 1000
};

function tfDuration(tf: string): number {
    return TF_DURATION_MS[tf.toLowerCase()] ?? 15 * 60 * 1000;
}

function isBullish(b: TrendBiasLevel): boolean {
    return b === "BULLISH" || b === "STRONG_BULLISH";
}

function isBearish(b: TrendBiasLevel): boolean {
    return b === "BEARISH" || b === "STRONG_BEARISH";
}

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

function isStructuralPoolType(poolType: string): boolean {
    return (
        poolType === "BUY_SIDE_EQH" ||
        poolType === "SELL_SIDE_EQL" ||
        poolType === "EQUAL_HIGHS" ||
        poolType === "EQUAL_LOWS" ||
        poolType === "SWING_BSL" ||
        poolType === "SWING_SSL" ||
        poolType === "SWING_LIQUIDITY_HIGH" ||
        poolType === "SWING_LIQUIDITY_LOW" ||
        poolType === "BUY_SIDE_LIQUIDITY" ||
        poolType === "SELL_SIDE_LIQUIDITY"
    );
}

export function mtfModeFor(strategy: AdaptiveStrategyType): AdaptiveMtfMode {
    switch (strategy) {
        case AdaptiveStrategyType.BULLISH_TREND_FOLLOWING:
        case AdaptiveStrategyType.BEARISH_TREND_FOLLOWING:
        case AdaptiveStrategyType.HIGH_VOLATILITY:
            return AdaptiveMtfMode.TREND_CONTINUATION;
        case AdaptiveStrategyType.BULLISH_REVERSAL:
        case AdaptiveStrategyType.BEARISH_REVERSAL:
            return AdaptiveMtfMode.COUNTERTREND_REVERSAL;
        case AdaptiveStrategyType.RANGE_MARKET:
            return AdaptiveMtfMode.RANGE_TRADING;
        case AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT:
            return AdaptiveMtfMode.BREAKOUT_TRADING;
    }
}

export function mtfRoleFor(
    tf: string,
    entryTimeframe: string,
    mainTrendTimeframe: string | null = null,
    confirmTimeframe: string | null = null
): AdaptiveMtfRole {
    const lowTf = tf.toLowerCase();
    const lowEntry = entryTimeframe.toLowerCase();
    if (lowTf === "1d") return AdaptiveMtfRole.MACRO_CONTEXT_1D;
    if (mainTrendTimeframe && lowTf === mainTrendTimeframe.toLowerCase()) return AdaptiveMtfRole.MAIN_STRUCTURE_4H;
    if (confirmTimeframe && lowTf === confirmTimeframe.toLowerCase()) return AdaptiveMtfRole.SHORT_TERM_REVERSAL_1H;
    if (lowTf === "4h") return AdaptiveMtfRole.MAIN_STRUCTURE_4H;
    if (lowTf === "1h" && lowEntry !== "1h") return AdaptiveMtfRole.SHORT_TERM_REVERSAL_1H;
    if (lowTf === lowEntry) return AdaptiveMtfRole.ENTRY_EXECUTION_15M;
    if (tfDuration(lowTf) < tfDuration(lowEntry)) return AdaptiveMtfRole.MICRO_TIMING_5M;
    return AdaptiveMtfRole.SHORT_TERM_REVERSAL_1H;
}

export function evaluateAdaptiveMtf(params: {
    strategy: AdaptiveStrategyType;
    candidateIsShort: boolean;
    entryTimeframe: string;
    orderedTimeframes: string[];
    statusesByTimeframe: Record<string, MtfStatusLite | undefined>;
    structuresByTimeframe: Record<string, MarketStructureAnalysis | undefined>;
    liquidityByTimeframe: Record<string, LiquidityAnalysis | undefined>;
    lifecycleReport: TrendLifecycleReport;
    hasEntryTrigger: boolean;
    mainTrendTimeframe?: string | null;
    confirmTimeframe?: string | null;
    exhaustedTimeframes?: Set<string>;
}): AdaptiveMtfAssessment {
    const {
        strategy,
        candidateIsShort,
        entryTimeframe,
        orderedTimeframes,
        statusesByTimeframe,
        structuresByTimeframe,
        liquidityByTimeframe,
        lifecycleReport,
        hasEntryTrigger,
        mainTrendTimeframe = null,
        confirmTimeframe = null,
        exhaustedTimeframes = new Set<string>()
    } = params;

    const mode = mtfModeFor(strategy);
    const wantBull = !candidateIsShort;

    const effectiveMainTf =
        mainTrendTimeframe ??
        (orderedTimeframes.includes("4h")
            ? "4h"
            : tfDuration(entryTimeframe) <= tfDuration("5m") && orderedTimeframes.includes("1h")
            ? "1h"
            : orderedTimeframes.find((tf) => tf.toLowerCase() !== "1d") ?? orderedTimeframes[0] ?? null);

    const effectiveConfirmTf =
        confirmTimeframe ??
        (orderedTimeframes.includes("4h") && orderedTimeframes.includes("1h")
            ? "1h"
            : effectiveMainTf?.toLowerCase() === "1h" && orderedTimeframes.includes("15m")
            ? "15m"
            : orderedTimeframes.find(
                  (tf) =>
                      tf.toLowerCase() !== "1d" &&
                      tf.toLowerCase() !== (effectiveMainTf ?? "").toLowerCase() &&
                      tf.toLowerCase() !== entryTimeframe.toLowerCase()
              ) ?? null);

    const roleAssessments: AdaptiveMtfRoleAssessment[] = [];

    for (const tf of orderedTimeframes) {
        const st = statusesByTimeframe[tf];
        if (!st) continue;
        const ms = structuresByTimeframe[tf];
        const liq = liquidityByTimeframe[tf];
        const role = mtfRoleFor(tf, entryTimeframe, effectiveMainTf, effectiveConfirmTf);

        const latestEvent = ms?.lastEvent ?? null;
        const hasChochToward =
            latestEvent !== null &&
            latestEvent.ageBars <= 8 &&
            ((wantBull && latestEvent.type === StructureBreakType.CHOCH_BULLISH) ||
                (!wantBull && latestEvent.type === StructureBreakType.CHOCH_BEARISH));
        const hasBosToward =
            latestEvent !== null &&
            latestEvent.ageBars <= 8 &&
            ((wantBull && latestEvent.type === StructureBreakType.BOS_BULLISH) ||
                (!wantBull && latestEvent.type === StructureBreakType.BOS_BEARISH));

        const latestSweep = liq?.latestSweep ?? null;
        const sweep = latestSweep && latestSweep.confirmedByClose && latestSweep.sweepBarAge <= 6 ? latestSweep : null;
        const hasSweepToward = sweep !== null && sweep.isBullishReclaim === wantBull;

        const tfOverbought = st.rsi14 >= 75.0;
        const tfOversold = st.rsi14 <= 25.0;
        const tfOpposingTrend = (wantBull && isBearish(st.trendBias)) || (!wantBull && isBullish(st.trendBias));

        let tfExhScore = 0;
        if (tfOpposingTrend) {
            if ((wantBull && tfOversold) || (!wantBull && tfOverbought)) tfExhScore += 22;
            if ((wantBull && st.macdHist > 0.0 && st.rsi14 <= 36.0) || (!wantBull && st.macdHist < 0.0 && st.rsi14 >= 64.0)) {
                tfExhScore += 18;
            }
            if (hasChochToward) tfExhScore += 35;
            if (hasSweepToward && sweep) {
                tfExhScore += isStructuralPoolType(String(sweep.poolType)) ? 28 : 14;
            }
            if (st.marketStructure === MarketStructureState.TRANSITION) tfExhScore += 22;
            if (exhaustedTimeframes.has(tf)) tfExhScore = Math.max(tfExhScore, 60);
            if (tf === entryTimeframe) tfExhScore = Math.max(tfExhScore, lifecycleReport.exhaustionScore);
        }

        const tfIsExhausted =
            exhaustedTimeframes.has(tf) || tfExhScore >= (tf === entryTimeframe ? 48 : 55);

        const parts = [`${tf} [${st.trendBias}, ${st.marketStructure}]`];
        if (tfIsExhausted) parts.push(`(Exhaustion ${tfExhScore}/100)`);
        if (hasChochToward) parts.push("+CHoCH");
        if (hasBosToward) parts.push("+BOS");
        if (hasSweepToward) parts.push("+Sweep");

        roleAssessments.push({
            timeframe: tf,
            role,
            trendBias: st.trendBias,
            structureState: st.marketStructure,
            isExhausted: tfIsExhausted,
            exhaustionScore: clamp(tfExhScore, 0, 100),
            hasChochTowardCandidate: hasChochToward,
            hasBosTowardCandidate: hasBosToward,
            hasSweepOrTrapTowardCandidate: hasSweepToward,
            summary: parts.join(" ")
        });
    }

    const missingCount = orderedTimeframes.filter((tf) => !statusesByTimeframe[tf]).length;

    if (roleAssessments.length === 0) {
        return {
            mode,
            roleAssessments: [],
            alignmentScore: 0,
            contextualConflictPresent: true,
            conflictBlocksStrategy: true,
            allowsCandidate: false,
            requiresWait: false,
            explanation: "No valid multi-timeframe assessments available.",
            alignedCount: 0,
            neutralCount: 0,
            opposingCount: 0,
            missingCount
        };
    }

    const strictAlignedCount = roleAssessments.filter(
        (r) => (wantBull && isBullish(r.trendBias)) || (!wantBull && isBearish(r.trendBias))
    ).length;
    const neutralTfCount = roleAssessments.filter((r) => r.trendBias === "NEUTRAL").length;
    const opposingTfCount = roleAssessments.filter(
        (r) => (wantBull && isBearish(r.trendBias)) || (!wantBull && isBullish(r.trendBias))
    ).length;

    const macroRole = roleAssessments.find((r) => r.role === AdaptiveMtfRole.MACRO_CONTEXT_1D) ?? null;
    const mainRole = roleAssessments.find((r) => r.role === AdaptiveMtfRole.MAIN_STRUCTURE_4H) ?? roleAssessments[0];
    const shortTermRole =
        roleAssessments.find((r) => r.role === AdaptiveMtfRole.SHORT_TERM_REVERSAL_1H) ??
        roleAssessments[1] ??
        mainRole;
    const entryRole =
        roleAssessments.find((r) => r.role === AdaptiveMtfRole.ENTRY_EXECUTION_15M) ??
        roleAssessments[roleAssessments.length - 1];

    const macroOpposes =
        macroRole !== null && ((wantBull && isBearish(macroRole.trendBias)) || (!wantBull && isBullish(macroRole.trendBias)));
    const mainOpposes = (wantBull && isBearish(mainRole.trendBias)) || (!wantBull && isBullish(mainRole.trendBias));
    const shortTermOpposes =
        (wantBull && isBearish(shortTermRole.trendBias)) || (!wantBull && isBullish(shortTermRole.trendBias));

    const shortTermAlignedOrTransition =
        (wantBull && isBullish(shortTermRole.trendBias)) ||
        (!wantBull && isBearish(shortTermRole.trendBias)) ||
        shortTermRole.hasChochTowardCandidate ||
        shortTermRole.hasBosTowardCandidate ||
        shortTermRole.structureState === MarketStructureState.TRANSITION;

    const entryAlignedOrShift =
        (wantBull && isBullish(entryRole.trendBias)) ||
        (!wantBull && isBearish(entryRole.trendBias)) ||
        entryRole.hasChochTowardCandidate ||
        entryRole.hasBosTowardCandidate;

    if (mode === AdaptiveMtfMode.TREND_CONTINUATION) {
        const mainAligned = (wantBull && isBullish(mainRole.trendBias)) || (!wantBull && isBearish(mainRole.trendBias));
        const macroSupportsOrNeutral = !macroOpposes;
        const isEarlyLifecycle =
            lifecycleReport.stage === TrendLifecycleStage.EARLY_FORMATION ||
            lifecycleReport.stage === TrendLifecycleStage.EARLY_EXPANSION ||
            lifecycleReport.stage === TrendLifecycleStage.EARLY_TREND;
        const shortTermAlignedStrict =
            (wantBull && isBullish(shortTermRole.trendBias)) || (!wantBull && isBearish(shortTermRole.trendBias));
        const earlyMainNeutralTransition =
            isEarlyLifecycle &&
            !mainOpposes &&
            !macroOpposes &&
            !shortTermOpposes &&
            shortTermAlignedStrict &&
            (mainRole.hasBosTowardCandidate ||
                mainRole.hasChochTowardCandidate ||
                mainRole.structureState === MarketStructureState.TRANSITION ||
                shortTermRole.hasBosTowardCandidate ||
                shortTermRole.hasChochTowardCandidate);
        const conflict = !mainAligned || !macroSupportsOrNeutral || shortTermOpposes;
        const alignPct = clamp(
            Math.trunc(((strictAlignedCount + neutralTfCount * 0.25) / roleAssessments.length) * 100.0),
            0,
            100
        );
        const highVolTolerance = strategy === AdaptiveStrategyType.HIGH_VOLATILITY && mainAligned && !macroOpposes;

        const blocks = highVolTolerance
            ? !mainAligned || !macroSupportsOrNeutral
            : earlyMainNeutralTransition
            ? false
            : conflict;
        const allows = !blocks && (shortTermAlignedOrTransition || entryAlignedOrShift);
        const requiresWait = !blocks && allows && !hasEntryTrigger;

        return {
            mode,
            roleAssessments,
            alignmentScore: alignPct,
            contextualConflictPresent: conflict,
            conflictBlocksStrategy: blocks,
            allowsCandidate: allows,
            requiresWait,
            explanation: !blocks
                ? earlyMainNeutralTransition && !mainAligned
                    ? `Early trend formation aligned across ${shortTermRole.timeframe}/${entryRole.timeframe} with non-opposing ${mainRole.timeframe} (${strictAlignedCount} aligned, ${neutralTfCount} neutral).`
                    : `Trend continuation aligned across ${mainRole.timeframe} main structure and ${shortTermRole.timeframe} context (${strictAlignedCount} aligned, ${neutralTfCount} neutral, ${opposingTfCount} opposing).`
                : `HTF trend continuation conflict: 1D=${macroRole?.trendBias ?? "N/A"}, ${mainRole.timeframe}=${mainRole.trendBias}, ${shortTermRole.timeframe}=${shortTermRole.trendBias}.`,
            alignedCount: strictAlignedCount,
            neutralCount: neutralTfCount,
            opposingCount: opposingTfCount,
            missingCount
        };
    }

    if (mode === AdaptiveMtfMode.COUNTERTREND_REVERSAL) {
        let opposingHtfIsHealthy = false;
        if (mainOpposes || macroOpposes) {
            const mainGenuineExhaustion =
                !mainOpposes ||
                mainRole.isExhausted ||
                exhaustedTimeframes.has(mainRole.timeframe) ||
                mainRole.hasChochTowardCandidate ||
                mainRole.hasSweepOrTrapTowardCandidate ||
                (mainRole.structureState === MarketStructureState.TRANSITION && shortTermRole.hasChochTowardCandidate);
            const macroGenuineExhaustion =
                macroRole === null ||
                !macroOpposes ||
                macroRole.isExhausted ||
                exhaustedTimeframes.has(macroRole.timeframe) ||
                (mainRole.isExhausted && (mainRole.hasChochTowardCandidate || exhaustedTimeframes.has(mainRole.timeframe)));
            opposingHtfIsHealthy = !(mainGenuineExhaustion && macroGenuineExhaustion);
        }

        const htfExhausted =
            !opposingHtfIsHealthy &&
            (mainRole.isExhausted ||
                exhaustedTimeframes.has(mainRole.timeframe) ||
                macroRole?.isExhausted === true ||
                (macroRole !== null && exhaustedTimeframes.has(macroRole.timeframe)) ||
                (!mainOpposes &&
                    !macroOpposes &&
                    (lifecycleReport.stage === TrendLifecycleStage.TREND_EXHAUSTION ||
                        lifecycleReport.stage === TrendLifecycleStage.EXHAUSTED_TREND ||
                        lifecycleReport.stage === TrendLifecycleStage.REVERSAL_CONFIRMED ||
                        lifecycleReport.stage === TrendLifecycleStage.REVERSAL_NEW_TREND ||
                        lifecycleReport.exhaustionScore >= 42)));

        const entryOpposes = (wantBull && isBearish(entryRole.trendBias)) || (!wantBull && isBullish(entryRole.trendBias));
        const revAlignedConfirm =
            (wantBull && lifecycleReport.reversalDirection === "BULLISH_REVERSAL") ||
            (!wantBull && lifecycleReport.reversalDirection === "BEARISH_REVERSAL");

        const entryLatestEvent = structuresByTimeframe[entryRole.timeframe]?.lastEvent ?? null;
        const entryDirChochOrBos =
            entryLatestEvent !== null &&
            entryLatestEvent.ageBars <= 8 &&
            ((wantBull &&
                (entryLatestEvent.type === StructureBreakType.CHOCH_BULLISH ||
                    entryLatestEvent.type === StructureBreakType.BOS_BULLISH)) ||
                (!wantBull &&
                    (entryLatestEvent.type === StructureBreakType.CHOCH_BEARISH ||
                        entryLatestEvent.type === StructureBreakType.BOS_BEARISH)));

        const hasMeaningfulShift =
            shortTermRole.hasChochTowardCandidate ||
            shortTermRole.hasBosTowardCandidate ||
            shortTermRole.hasSweepOrTrapTowardCandidate ||
            entryRole.hasChochTowardCandidate ||
            entryRole.hasBosTowardCandidate ||
            entryRole.hasSweepOrTrapTowardCandidate ||
            entryDirChochOrBos ||
            (revAlignedConfirm &&
                (lifecycleReport.hasChochShift ||
                    lifecycleReport.hasLiquiditySweep ||
                    lifecycleReport.hasFailedBreakout ||
                    lifecycleReport.reversalState === ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL ||
                    lifecycleReport.reversalState === ReversalProgressionState.NEW_TREND_ESTABLISHED));

        const strongConfirmedShift =
            (revAlignedConfirm &&
                (lifecycleReport.reversalState === ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL ||
                    lifecycleReport.reversalState === ReversalProgressionState.NEW_TREND_ESTABLISHED)) ||
            ((shortTermRole.hasChochTowardCandidate || shortTermRole.hasBosTowardCandidate || shortTermAlignedOrTransition) &&
                (entryRole.hasChochTowardCandidate ||
                    entryRole.hasBosTowardCandidate ||
                    entryRole.hasSweepOrTrapTowardCandidate ||
                    hasEntryTrigger));

        const shortTermAndEntryStronglyOppose =
            shortTermOpposes &&
            entryOpposes &&
            !shortTermRole.hasChochTowardCandidate &&
            !shortTermRole.hasSweepOrTrapTowardCandidate &&
            !entryRole.hasChochTowardCandidate &&
            !entryRole.hasSweepOrTrapTowardCandidate &&
            !entryDirChochOrBos;

        const shortTermConflictWithoutEntryShift =
            shortTermOpposes &&
            !shortTermRole.hasChochTowardCandidate &&
            !shortTermRole.hasSweepOrTrapTowardCandidate &&
            !entryRole.hasChochTowardCandidate &&
            !entryRole.hasSweepOrTrapTowardCandidate;

        const bothLowerOpposeWithSameDirectionHtf = !mainOpposes && !macroOpposes && shortTermOpposes && entryOpposes;
        const contextualConflict =
            macroOpposes ||
            mainOpposes ||
            shortTermAndEntryStronglyOppose ||
            shortTermConflictWithoutEntryShift ||
            bothLowerOpposeWithSameDirectionHtf;

        const genuineExhaustionOrShift =
            htfExhausted &&
            (hasMeaningfulShift || revAlignedConfirm) &&
            !shortTermAndEntryStronglyOppose &&
            !shortTermConflictWithoutEntryShift &&
            !bothLowerOpposeWithSameDirectionHtf;

        const blocks =
            mainOpposes || macroOpposes
                ? !genuineExhaustionOrShift
                : bothLowerOpposeWithSameDirectionHtf ||
                  shortTermAndEntryStronglyOppose ||
                  shortTermConflictWithoutEntryShift ||
                  !hasMeaningfulShift;

        const waitNeeded = !blocks && (!strongConfirmedShift || !hasEntryTrigger);
        const allows = !blocks;

        let score = htfExhausted ? 35 : 10;
        if (shortTermRole.hasChochTowardCandidate || shortTermAlignedOrTransition) score += 30;
        if (entryRole.hasChochTowardCandidate || entryRole.hasSweepOrTrapTowardCandidate || hasEntryTrigger) score += 25;
        if (!macroOpposes) score += 10;

        return {
            mode,
            roleAssessments,
            alignmentScore: clamp(score, 0, 100),
            contextualConflictPresent: contextualConflict,
            conflictBlocksStrategy: blocks,
            allowsCandidate: allows,
            requiresWait: waitNeeded,
            explanation: blocks
                ? `Countertrend ${wantBull ? "bullish" : "bearish"} reversal blocked: ${mainRole.timeframe}/${macroRole?.timeframe ?? ""} prior trend shows no exhaustion/CHoCH shift (Exhaustion ${lifecycleReport.exhaustionScore}/100).`
                : waitNeeded
                ? `Contextual HTF opposition noted (${macroRole?.trendBias ?? mainRole.trendBias}) with exhaustion (${lifecycleReport.exhaustionScore}/100); waiting for closed ${entryRole.timeframe} reversal confirmation/retest.`
                : `Countertrend reversal permitted: prior HTF trend exhausted while ${shortTermRole.timeframe}/${entryRole.timeframe} structural shift confirmed.`,
            alignedCount: strictAlignedCount,
            neutralCount: neutralTfCount,
            opposingCount: opposingTfCount,
            missingCount
        };
    }

    if (mode === AdaptiveMtfMode.RANGE_TRADING) {
        const mainAdx = statusesByTimeframe[mainRole.timeframe]?.adx14 ?? 25.0;
        const mainRangingOrLowTrend =
            mainRole.structureState === MarketStructureState.RANGING ||
            mainRole.structureState === MarketStructureState.TRANSITION ||
            mainAdx < 22.0;
        const blocks = !mainRangingOrLowTrend && !mainRole.isExhausted;
        const allows = !blocks;
        const requiresWait = allows && !hasEntryTrigger;
        return {
            mode,
            roleAssessments,
            alignmentScore: mainRangingOrLowTrend ? 78 : 42,
            contextualConflictPresent: macroOpposes || mainOpposes,
            conflictBlocksStrategy: blocks,
            allowsCandidate: allows,
            requiresWait,
            explanation: allows
                ? `Range trading context validated on ${mainRole.timeframe}; trading boundary S/R or sweep reclaims.`
                : `Range trading blocked: ${mainRole.timeframe} exhibits active directional trend (${mainRole.trendBias}).`,
            alignedCount: strictAlignedCount,
            neutralCount: neutralTfCount,
            opposingCount: opposingTfCount,
            missingCount
        };
    }

    // BREAKOUT_TRADING
    const mainAdx = statusesByTimeframe[mainRole.timeframe]?.adx14 ?? 0.0;
    const strongOpposingMain =
        mainOpposes && mainAdx >= 20.0 && !mainRole.isExhausted && !exhaustedTimeframes.has(mainRole.timeframe);
    const blocks = strongOpposingMain || (macroOpposes && mainOpposes && !mainRole.isExhausted);
    const allows = !blocks;
    const requiresWait = allows && !hasEntryTrigger;
    const score = !macroOpposes && !mainOpposes ? 90 : !strongOpposingMain ? 74 : 40;

    return {
        mode,
        roleAssessments,
        alignmentScore: score,
        contextualConflictPresent: macroOpposes || mainOpposes,
        conflictBlocksStrategy: blocks,
        allowsCandidate: allows,
        requiresWait,
        explanation: allows
            ? `Volatility compression breakout evaluated against ${mainRole.timeframe} boundary without blocking HTF impulse.`
            : `Breakout blocked by non-exhausted opposing ${mainRole.timeframe} trend (${mainRole.trendBias}).`,
        alignedCount: strictAlignedCount,
        neutralCount: neutralTfCount,
        opposingCount: opposingTfCount,
        missingCount
    };
}
