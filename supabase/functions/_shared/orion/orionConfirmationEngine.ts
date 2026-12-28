/**
 * ORION Adaptive Confirmation Engine:
 *  - Context-sensitive Strategy Selector
 *  - Dynamic Weighting with strict Anti-Double-Counting across correlated groups
 *  - Auditable Confidence Calculation (HIGH / MEDIUM / LOW + % + Adaptive Threshold)
 *  - Smart Entry Timing & Late-Entry Prevention
 *  - 15m Adaptive Entry Confirmation (pre-close EARLY_SETUP/MONITORING vs post-close CONFIRMED)
 */
import type {
    OrionConfidenceLevel,
    OrionDetectedPattern,
    OrionDirection,
    OrionElliottWaveContext,
    OrionEntryTimingState,
    OrionEvidenceCategory,
    OrionEvidenceItem,
    OrionLifecycleAssessment,
    OrionPriceActionSignal,
    OrionRegimeAssessment,
    OrionSmcReport,
    OrionStrategyMode,
    OrionWyckoffReport
} from "./orionTypes.ts";

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

export function selectOrionStrategy(
    regime: OrionRegimeAssessment,
    lifecycle: OrionLifecycleAssessment
): OrionStrategyMode {
    if (regime.regime === "VOLATILE" && lifecycle.reversalRisk === "CRITICAL") {
        return "DEFENSIVE_STAND_DOWN";
    }
    if (
        lifecycle.stage === "REVERSAL_TRANSITION" ||
        lifecycle.stage === "EXHAUSTING_TREND" ||
        regime.regime === "EARLY_REVERSAL" ||
        regime.regime === "TREND_EXHAUSTION"
    ) {
        return "REVERSAL_STRUCTURE";
    }
    if (regime.regime === "RANGE_EXPANSION") {
        return "BREAKOUT_RETEST";
    }
    if (regime.regime === "SIDEWAYS" || regime.regime === "ACCUMULATION" || regime.regime === "DISTRIBUTION") {
        return "RANGE_LIQUIDITY";
    }
    if (regime.regime === "LOW_VOLATILITY") {
        return "VOLATILITY_EXPANSION";
    }
    return "TREND_CONTINUATION";
}

export function assessOrionEntryTiming(params: {
    direction: OrionDirection;
    lifecycle: OrionLifecycleAssessment;
    patterns: OrionDetectedPattern[];
    smc15m: OrionSmcReport;
    candle15mClosed: boolean;
}): { state: OrionEntryTimingState; score: number; blocksConfirmed: boolean; reason: string } {
    const { direction, lifecycle, patterns, smc15m, candle15mClosed } = params;
    if (direction === "NEUTRAL") {
        return { state: "UNCONFIRMED", score: 0, blocksConfirmed: true, reason: "No clear directional bias" };
    }

    // Late-entry protection: even if indicators remain directional, reject chasing an extended move
    if (lifecycle.extensionAtr >= 2.7 || lifecycle.moveConsumedPct >= 88) {
        return {
            state: "MISSED_WINDOW",
            score: 18,
            blocksConfirmed: true,
            reason: `Entry window missed (${lifecycle.extensionAtr.toFixed(2)} ATR extended, ${lifecycle.moveConsumedPct}% of swing consumed)`
        };
    }

    if (lifecycle.extensionAtr >= 2.0 || lifecycle.moveConsumedPct >= 78) {
        return {
            state: "EXTENDED_LATE",
            score: 40,
            blocksConfirmed: true,
            reason: `Extended move (${lifecycle.extensionAtr.toFixed(2)} ATR) — wait for pullback or retest`
        };
    }

    const hasRetest = patterns.some((p) => p.direction === direction && p.name === "Breakout Retest" && p.isComplete);
    if (hasRetest) {
        return {
            state: "BREAKOUT_RETEST",
            score: candle15mClosed ? 92 : 76,
            blocksConfirmed: !candle15mClosed,
            reason: "Breakout retest aligned with direction"
        };
    }

    const alignedZone =
        (direction === "LONG" && smc15m.premiumDiscountZone === "DISCOUNT") ||
        (direction === "SHORT" && smc15m.premiumDiscountZone === "PREMIUM");

    if (lifecycle.stage === "EARLY_TREND" && alignedZone) {
        return {
            state: "OPTIMAL_EARLY",
            score: candle15mClosed ? 95 : 80,
            blocksConfirmed: !candle15mClosed,
            reason: `Early trend entry in favorable ${smc15m.premiumDiscountZone} zone`
        };
    }

    if (alignedZone || smc15m.recentSweep !== "NONE") {
        return {
            state: "PULLBACK_WINDOW",
            score: candle15mClosed ? 86 : 70,
            blocksConfirmed: !candle15mClosed,
            reason: "Pullback/sweep offers favorable entry location"
        };
    }

    return {
        state: candle15mClosed ? "PULLBACK_WINDOW" : "UNCONFIRMED",
        score: candle15mClosed ? 68 : 52,
        blocksConfirmed: !candle15mClosed,
        reason: candle15mClosed ? "Acceptable mid-structure entry" : "Awaiting 15m candle close confirmation"
    };
}

export interface AdaptiveWeightInputs {
    strategy: OrionStrategyMode;
    candidateDirection: OrionDirection;
    macro1dBias: OrionDirection;
    smc4h: OrionSmcReport;
    regime1h: OrionRegimeAssessment;
    lifecycle1h: OrionLifecycleAssessment;
    smc15m: OrionSmcReport;
    patterns: OrionDetectedPattern[];
    wyckoff: OrionWyckoffReport;
    elliott: OrionElliottWaveContext;
    priceAction15m: OrionPriceActionSignal[];
    volumeConfirmed: boolean;
    timingScore: number;
}

export interface AdaptiveConfirmationOutput {
    confidenceScore: number;
    confidenceLevel: OrionConfidenceLevel;
    adaptiveThreshold: number;
    evidenceItems: OrionEvidenceItem[];
    supportingCount: number;
    conflictingCount: number;
    strongReversalWarning: boolean;
    majorConflictDetected: boolean;
    antiDoubleCountApplied: boolean;
}

export function evaluateOrionAdaptiveConfirmation(input: AdaptiveWeightInputs): AdaptiveConfirmationOutput {
    const {
        strategy,
        candidateDirection: dir,
        macro1dBias,
        smc4h,
        regime1h,
        lifecycle1h,
        smc15m,
        patterns,
        wyckoff,
        elliott,
        priceAction15m,
        volumeConfirmed,
        timingScore
    } = input;

    // Context-sensitive base weights (sum = 100)
    const baseWeights: Record<OrionEvidenceCategory, number> = strategy === "REVERSAL_STRUCTURE"
        ? {
            MACRO_DIRECTION: 6,
            MARKET_STRUCTURE: 18,
            TREND_STRENGTH: 5,
            LIQUIDITY: 14,
            SMC: 14,
            CHART_PATTERNS: 9,
            PRICE_ACTION: 10,
            VOLUME: 8,
            MOMENTUM: 4,
            ELLIOTT_WAVE: 4,
            WYCKOFF: 4,
            ENTRY_TIMING: 4
        }
        : strategy === "RANGE_LIQUIDITY"
            ? {
                MACRO_DIRECTION: 5,
                MARKET_STRUCTURE: 12,
                TREND_STRENGTH: 4,
                LIQUIDITY: 18,
                SMC: 16,
                CHART_PATTERNS: 8,
                PRICE_ACTION: 11,
                VOLUME: 8,
                MOMENTUM: 4,
                ELLIOTT_WAVE: 2,
                WYCKOFF: 6,
                ENTRY_TIMING: 6
            }
            : {
                // TREND_CONTINUATION / BREAKOUT_RETEST / VOLATILITY_EXPANSION
                MACRO_DIRECTION: 14,
                MARKET_STRUCTURE: 16,
                TREND_STRENGTH: 9,
                LIQUIDITY: 8,
                SMC: 10,
                CHART_PATTERNS: 8,
                PRICE_ACTION: 8,
                VOLUME: 8,
                MOMENTUM: 5,
                ELLIOTT_WAVE: 4,
                WYCKOFF: 3,
                ENTRY_TIMING: 7
            };

    const items: OrionEvidenceItem[] = [];
    const pushItem = (
        category: OrionEvidenceCategory,
        group: OrionEvidenceItem["group"],
        itemDir: OrionDirection,
        rawStrength: number,
        label: string,
        detail: string
    ) => {
        items.push({
            category,
            group,
            direction: itemDir,
            rawStrength: clamp(Math.round(rawStrength), 0, 100),
            weightPct: baseWeights[category],
            weightedScore: 0,
            correlatedDamped: false,
            label,
            detail
        });
    };

    const struct4hDir: OrionDirection =
        smc4h.externalStructure === "BULLISH" ? "LONG" : smc4h.externalStructure === "BEARISH" ? "SHORT" : "NEUTRAL";
    const struct15mDir: OrionDirection =
        smc15m.choch === "BULLISH" || smc15m.bos === "BULLISH"
            ? "LONG"
            : smc15m.choch === "BEARISH" || smc15m.bos === "BEARISH"
                ? "SHORT"
                : smc15m.externalStructure === "BULLISH"
                    ? "LONG"
                    : smc15m.externalStructure === "BEARISH"
                        ? "SHORT"
                        : "NEUTRAL";
    const trend1hDir: OrionDirection = regime1h.directionalBias;

    pushItem("MACRO_DIRECTION", "DIRECTION_GROUP", macro1dBias, macro1dBias === dir ? 88 : macro1dBias === "NEUTRAL" ? 45 : 15, "1D Macro", `1D bias: ${macro1dBias}`);
    pushItem("MARKET_STRUCTURE", "STRUCTURE_GROUP", struct4hDir, struct4hDir === dir ? 90 : struct4hDir === "NEUTRAL" ? 45 : 15, "4H Structure", `4H ${smc4h.externalStructure} (BOS:${smc4h.bos}, CHOCH:${smc4h.choch})`);
    pushItem("TREND_STRENGTH", "DIRECTION_GROUP", trend1hDir, clamp(regime1h.adx14 * 2.5, 20, 95), "1H Trend Strength", `ADX ${regime1h.adx14.toFixed(1)} • ${regime1h.regime}`);

    const liqDir: OrionDirection =
        smc15m.recentSweep === "SSL_SWEPT" || smc4h.recentSweep === "SSL_SWEPT"
            ? "LONG"
            : smc15m.recentSweep === "BSL_SWEPT" || smc4h.recentSweep === "BSL_SWEPT"
                ? "SHORT"
                : "NEUTRAL";
    pushItem("LIQUIDITY", "STRUCTURE_GROUP", liqDir, liqDir === dir ? 86 : liqDir === "NEUTRAL" ? 40 : 20, "Liquidity", `Sweep: ${smc15m.recentSweep !== "NONE" ? smc15m.recentSweep : smc4h.recentSweep}`);

    const smcZoneAligned =
        (dir === "LONG" && smc4h.premiumDiscountZone === "DISCOUNT") ||
        (dir === "SHORT" && smc4h.premiumDiscountZone === "PREMIUM");
    pushItem("SMC", "STRUCTURE_GROUP", struct15mDir, smcZoneAligned && struct15mDir === dir ? 90 : struct15mDir === dir ? 72 : 35, "SMC Zones", `Zone ${smc4h.premiumDiscountZone} • ${smc15m.activeZones.length} active zones`);

    const completePattern = patterns.find((p) => p.isComplete && p.direction === dir);
    const opposingPattern = patterns.find((p) => p.isComplete && p.direction !== "NEUTRAL" && p.direction !== dir);
    pushItem(
        "CHART_PATTERNS",
        "PATTERN_GROUP",
        completePattern ? dir : opposingPattern ? opposingPattern.direction : "NEUTRAL",
        completePattern ? (completePattern.volumeConfirmed ? 88 : 70) : opposingPattern ? 15 : 42,
        "Chart Patterns",
        completePattern ? `${completePattern.name} (complete)` : opposingPattern ? `Opposing: ${opposingPattern.name}` : "No completed pattern"
    );

    const bestPa = priceAction15m
        .filter((p) => p.direction === dir)
        .sort((a, b) => b.contextualStrength - a.contextualStrength)[0];
    const oppPa = priceAction15m
        .filter((p) => p.direction !== "NEUTRAL" && p.direction !== dir)
        .sort((a, b) => b.contextualStrength - a.contextualStrength)[0];
    pushItem(
        "PRICE_ACTION",
        "PATTERN_GROUP",
        bestPa ? dir : oppPa ? oppPa.direction : "NEUTRAL",
        bestPa ? Math.round(bestPa.contextualStrength * 100) : oppPa ? 20 : 40,
        "Price Action",
        bestPa ? `${bestPa.name} (${bestPa.candleClosed ? "closed" : "forming"})` : oppPa ? `Opposing ${oppPa.name}` : "No key candle trigger"
    );

    pushItem("VOLUME", "FLOW_GROUP", volumeConfirmed ? dir : "NEUTRAL", volumeConfirmed ? 82 : 42, "Volume", volumeConfirmed ? "Volume confirms move" : "Muted volume participation");
    pushItem(
        "MOMENTUM",
        "DIRECTION_GROUP",
        lifecycle1h.momentumSlope >= 0 ? "LONG" : "SHORT",
        lifecycle1h.hasExhaustionDivergence ? 20 : clamp(55 + (dir === "LONG" ? lifecycle1h.momentumSlope : -lifecycle1h.momentumSlope) * 4, 25, 92),
        "Momentum",
        lifecycle1h.hasExhaustionDivergence ? "Exhaustion divergence warning" : `RSI slope ${lifecycle1h.momentumSlope}`
    );
    pushItem(
        "ELLIOTT_WAVE",
        "PATTERN_GROUP",
        elliott.available ? elliott.direction : "NEUTRAL",
        elliott.available ? Math.round(elliott.reliability * 100) : 45,
        "Elliott Wave",
        elliott.available ? elliott.summary : "Unclear — skipped safely"
    );
    pushItem(
        "WYCKOFF",
        "FLOW_GROUP",
        wyckoff.primaryEvent ? wyckoff.phaseBias : "NEUTRAL",
        wyckoff.primaryEvent ? Math.round(wyckoff.reliability * 100) : 45,
        "Wyckoff",
        wyckoff.primaryEvent ? `${wyckoff.primaryEvent} (${wyckoff.phaseBias})` : "No confirmed phase"
    );
    pushItem("ENTRY_TIMING", "TIMING_GROUP", timingScore >= 60 ? dir : "NEUTRAL", timingScore, "Entry Timing", `Timing score ${timingScore}/100`);

    // Anti-double-counting rule:
    // Within each correlated group, dampen secondary aligned indicators by 0.65
    // so multiple trend/MA metrics cannot artificially inflate confidence.
    let antiDoubleCountApplied = false;
    const seenAlignedByGroup = new Set<string>();
    let totalWeight = 0;
    let totalWeighted = 0;
    let supportingCount = 0;
    let conflictingCount = 0;

    for (const item of items) {
        const aligned = item.direction === dir;
        const opposing = item.direction !== "NEUTRAL" && item.direction !== dir;
        if (aligned) supportingCount++;
        if (opposing) conflictingCount++;

        let effectiveFactor = aligned ? item.rawStrength : opposing ? Math.max(0, 100 - item.rawStrength * 1.1) * 0.25 : 42;
        if (aligned && (item.group === "DIRECTION_GROUP" || item.group === "STRUCTURE_GROUP")) {
            if (seenAlignedByGroup.has(item.group)) {
                effectiveFactor *= 0.65;
                item.correlatedDamped = true;
                antiDoubleCountApplied = true;
            } else {
                seenAlignedByGroup.add(item.group);
            }
        }
        const contrib = (effectiveFactor * item.weightPct) / 100;
        item.weightedScore = Math.round(contrib * 10) / 10;
        totalWeight += item.weightPct;
        totalWeighted += contrib;
    }

    const strongReversalWarning =
        (lifecycle1h.reversalRisk === "HIGH" || lifecycle1h.reversalRisk === "CRITICAL") &&
        strategy !== "REVERSAL_STRUCTURE";

    const majorConflictDetected =
        (macro1dBias !== "NEUTRAL" && macro1dBias !== dir && struct4hDir !== dir) ||
        (conflictingCount >= 4 && conflictingCount >= supportingCount) ||
        Boolean(opposingPattern && !completePattern);

    let confidenceScore = totalWeight > 0 ? Math.round((totalWeighted / totalWeight) * 100) : 0;
    if (strongReversalWarning) confidenceScore = Math.min(confidenceScore, 58);
    if (majorConflictDetected) confidenceScore = Math.min(confidenceScore, 54);
    confidenceScore = clamp(confidenceScore, 0, 100);

    // Adaptive confidence threshold (never a single fixed universal percentage)
    let adaptiveThreshold = 68;
    if (regime1h.regime === "STRONG_BULLISH_TREND" || regime1h.regime === "STRONG_BEARISH_TREND") adaptiveThreshold -= 4;
    if (regime1h.regime === "VOLATILE" || regime1h.regime === "SIDEWAYS") adaptiveThreshold += 8;
    if (lifecycle1h.stage === "EARLY_TREND") adaptiveThreshold -= 2;
    if (lifecycle1h.stage === "MATURE_TREND") adaptiveThreshold += 6;
    if (lifecycle1h.stage === "EXHAUSTING_TREND") adaptiveThreshold += 12;
    if (conflictingCount >= 3) adaptiveThreshold += 5;
    if (lifecycle1h.reversalRisk === "HIGH") adaptiveThreshold += 7;
    if (lifecycle1h.reversalRisk === "CRITICAL") adaptiveThreshold += 12;
    adaptiveThreshold = clamp(Math.round(adaptiveThreshold), 60, 88);

    const confidenceLevel: OrionConfidenceLevel =
        confidenceScore >= 78 ? "HIGH" : confidenceScore >= 58 ? "MEDIUM" : "LOW";

    return {
        confidenceScore,
        confidenceLevel,
        adaptiveThreshold,
        evidenceItems: items,
        supportingCount,
        conflictingCount,
        strongReversalWarning,
        majorConflictDetected,
        antiDoubleCountApplied
    };
}
