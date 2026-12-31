/**
 * Five-Tier Trend Reversal Intelligence Bridge.
 *
 * Maps existing `smartAdaptive/reversalAndExit.ts` outputs (never replacing them)
 * into institutional-grade reversal states with explicit pullback-vs-reversal
 * evidence, conflicting factors, and structural invalidation condition.
 */

import type { ReversalAssessment, ReversalSeverityTier } from "../smartAdaptive/types.ts";
import type { ReversalIntelligenceSummary, ReversalOutputState } from "./types.ts";

const TIER_MAP: Record<ReversalSeverityTier, { state: ReversalOutputState; rank: 0 | 1 | 2 | 3 | 4 }> = {
    HEALTHY_PULLBACK: { state: "NORMAL_TREND", rank: 0 },
    EARLY_WEAKENING: { state: "TREND_WEAKENING", rank: 1 },
    REVERSAL_WARNING: { state: "EARLY_REVERSAL_WARNING", rank: 2 },
    TREND_EXHAUSTION: { state: "REVERSAL_CONFIRMATION", rank: 3 },
    CONFIRMED_REVERSAL: { state: "TREND_TERMINATION", rank: 4 }
};

export interface ReversalBridgeInput {
    assessment: ReversalAssessment;
    side: "LONG" | "SHORT";
    markPrice: number;
    structuralInvalidationPrice: number | null;
    emaAligned: boolean;
    adx14: number;
    mtfAlignedCount: number;
    totalMtfCount: number;
    reversalRiskScore: number;
    trendStrengthScore: number;
    momentumSlope: number;
}

export function bridgeReversalIntelligence(input: ReversalBridgeInput): ReversalIntelligenceSummary {
    const mapped = TIER_MAP[input.assessment.tier];
    const isShort = input.side === "SHORT";
    const structBroken = input.structuralInvalidationPrice !== null &&
        input.structuralInvalidationPrice > 0 &&
        (isShort
            ? input.markPrice > input.structuralInvalidationPrice
            : input.markPrice < input.structuralInvalidationPrice);

    const supportingEvidence: string[] = [];
    const conflictingEvidence: string[] = [];

    if (structBroken) {
        supportingEvidence.push(`Price breached structural invalidation (${input.structuralInvalidationPrice}).`);
    } else if (input.structuralInvalidationPrice !== null && input.structuralInvalidationPrice > 0) {
        conflictingEvidence.push(`Structural level (${input.structuralInvalidationPrice}) still holds.`);
    }

    if (!input.emaAligned) {
        supportingEvidence.push("EMA ribbon alignment broken against position.");
    } else {
        conflictingEvidence.push("EMA ribbon remains aligned with position.");
    }

    const mtfRatio = input.totalMtfCount > 0 ? input.mtfAlignedCount / input.totalMtfCount : 0.5;
    if (mtfRatio < 0.5) {
        supportingEvidence.push(`Multi-timeframe agreement weakened (${input.mtfAlignedCount}/${input.totalMtfCount}).`);
    } else if (input.totalMtfCount > 0) {
        conflictingEvidence.push(`Multi-timeframe alignment intact (${input.mtfAlignedCount}/${input.totalMtfCount}).`);
    }

    if (input.momentumSlope < -3) {
        supportingEvidence.push(`Momentum slope decelerating sharply (${input.momentumSlope.toFixed(1)}).`);
    } else if (input.momentumSlope > 1.5) {
        conflictingEvidence.push(`Momentum slope supportive (+${input.momentumSlope.toFixed(1)}).`);
    }

    if (input.adx14 < 19) {
        supportingEvidence.push(`Trend strength fading (ADX ${input.adx14.toFixed(1)}).`);
    } else if (input.adx14 >= 25) {
        conflictingEvidence.push(`Trend conviction active (ADX ${input.adx14.toFixed(1)}).`);
    }

    // Pullback vs genuine reversal: requires structural intactness AND manageable reversal risk
    const isPullbackLikely = mapped.rank <= 1 && !structBroken && input.reversalRiskScore < 55;
    const isGenuineReversalSignal = mapped.rank >= 3 || (mapped.rank === 2 && structBroken && !input.emaAligned);

    let recommendedActionHint: ReversalIntelligenceSummary["recommendedActionHint"] = "HOLD";
    if (input.assessment.shouldFullExit || mapped.state === "TREND_TERMINATION") {
        recommendedActionHint = "FULL_EXIT";
    } else if (input.assessment.shouldPartialReduce || mapped.state === "REVERSAL_CONFIRMATION") {
        recommendedActionHint = "PARTIAL_REDUCE";
    } else if (input.assessment.shouldTightenSl || mapped.state === "EARLY_REVERSAL_WARNING" || mapped.state === "TREND_WEAKENING") {
        recommendedActionHint = "DEFENSIVE_TIGHTEN";
    }

    const invalidationCondition = input.structuralInvalidationPrice !== null && input.structuralInvalidationPrice > 0
        ? (isShort
            ? `Reversal invalidated if price closes back below ${input.structuralInvalidationPrice} with MTF realignment.`
            : `Reversal invalidated if price closes back above ${input.structuralInvalidationPrice} with MTF realignment.`)
        : `Reversal state resets when reversal risk drops below 40% and EMA alignment recovers.`;

    return {
        sourceTier: input.assessment.tier,
        state: mapped.state,
        severityRank: mapped.rank,
        isPullbackLikely,
        isGenuineReversalSignal,
        evidenceStrengthPct: input.assessment.confidencePct,
        supportingEvidence,
        conflictingEvidence,
        invalidationCondition,
        recommendedActionHint,
        rationale: input.assessment.rationale
    };
}
