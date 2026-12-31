/**
 * Multi-Scenario Intelligence, Hysteresis-Guarded Scenario Switching,
 * and Central AI Decision Arbitration.
 *
 * Principles:
 * - NO naive majority voting across models.
 * - Risk Firewall and hard exchange safety invariants ALWAYS hold final authority.
 * - Confidence values explicitly represent relative evidence strength, never win probability.
 * - Scenario switching enforces hysteresis to prevent noisy flipping.
 */

import type { PositionSide } from "../exchangeTypes.ts";
import type {
    ArbitrationAction,
    ArbitrationDecision,
    ArbitrationEvidenceItem,
    MultiScenarioAnalysis,
    ReversalIntelligenceSummary,
    ScenarioKind,
    ScenarioSnapshot,
    ScenarioTransitionRecord
} from "./types.ts";

const DEFAULT_HYSTERESIS_THRESHOLD = 14; // New scenario needs >= +14 evidence points over active scenario

function clamp100(n: number): number {
    if (!Number.isFinite(n)) return 0;
    return Math.max(0, Math.min(100, Math.round(n)));
}

export interface MultiScenarioInput {
    side: PositionSide;
    trendStrengthScore: number;
    reversalRiskScore: number;
    adx14: number;
    emaAligned: boolean;
    breakoutDetected: boolean;
    inPullback: boolean;
    reversal: ReversalIntelligenceSummary;
    previousScenario?: ScenarioKind | null;
    previousHistory?: ScenarioTransitionRecord[];
    hysteresisThreshold?: number;
    nowMs: number;
}

export function evaluateMultiScenarios(input: MultiScenarioInput): MultiScenarioAnalysis {
    const hysteresis = input.hysteresisThreshold ?? DEFAULT_HYSTERESIS_THRESHOLD;
    const isLong = input.side === "LONG";

    const bullScore = isLong
        ? clamp100(input.trendStrengthScore * 0.7 + (input.emaAligned ? 18 : 0) + (input.adx14 >= 22 ? 12 : 0) - input.reversalRiskScore * 0.35)
        : clamp100(input.reversalRiskScore * 0.75 + (!input.emaAligned ? 15 : 0) - input.trendStrengthScore * 0.25);

    const bearScore = !isLong
        ? clamp100(input.trendStrengthScore * 0.7 + (input.emaAligned ? 18 : 0) + (input.adx14 >= 22 ? 12 : 0) - input.reversalRiskScore * 0.35)
        : clamp100(input.reversalRiskScore * 0.75 + (!input.emaAligned ? 15 : 0) - input.trendStrengthScore * 0.25);

    const sidewaysScore = clamp100((input.adx14 < 18 ? 65 : Math.max(10, 48 - input.adx14)) + (input.reversalRiskScore < 45 ? 15 : 0));
    const pullbackScore = clamp100(
        (input.inPullback ? 42 : 12) +
        (input.reversal.isPullbackLikely ? 32 : 0) +
        (input.emaAligned ? 12 : 0) -
        (input.reversal.severityRank >= 3 ? 40 : 0)
    );
    const breakoutScore = clamp100(
        (input.breakoutDetected ? 58 : 10) +
        (input.adx14 >= 24 ? 22 : 5) +
        (input.emaAligned ? 14 : 0) -
        (input.reversalRiskScore * 0.2)
    );
    const reversalScore = clamp100(
        input.reversalRiskScore * 0.65 +
        input.reversal.severityRank * 10 +
        (input.reversal.isGenuineReversalSignal ? 12 : 0)
    );

    const scenarios: ScenarioSnapshot[] = [
        {
            kind: "BULLISH",
            evidenceScore: bullScore,
            targetDirection: "UP",
            invalidationCondition: "Higher-low structure breaks and EMA alignment turns bearish.",
            summary: isLong ? "Continuation higher favored by intact structure." : "Counter-trend upside pressure building."
        },
        {
            kind: "BEARISH",
            evidenceScore: bearScore,
            targetDirection: "DOWN",
            invalidationCondition: "Lower-high structure reclaimed with bullish MTF flip.",
            summary: !isLong ? "Continuation lower favored by intact structure." : "Counter-trend downside pressure building."
        },
        {
            kind: "SIDEWAYS",
            evidenceScore: sidewaysScore,
            targetDirection: "RANGE",
            invalidationCondition: "Decisive close outside range with ADX rising above 22.",
            summary: "Low-conviction compression; avoid aggressive target expansion."
        },
        {
            kind: "PULLBACK",
            evidenceScore: pullbackScore,
            targetDirection: isLong ? "UP" : "DOWN",
            invalidationCondition: "Pullback breaks structural invalidation with rising reversal risk.",
            summary: "Controlled retracement within broader trend structure."
        },
        {
            kind: "BREAKOUT",
            evidenceScore: breakoutScore,
            targetDirection: isLong ? "UP" : "DOWN",
            invalidationCondition: "Failed close back inside prior range.",
            summary: "Range expansion momentum confirmed by trend strength."
        },
        {
            kind: "REVERSAL",
            evidenceScore: reversalScore,
            targetDirection: isLong ? "DOWN" : "UP",
            invalidationCondition: input.reversal.invalidationCondition,
            summary: input.reversal.isGenuineReversalSignal
                ? "Structural reversal evidence outweighing trend continuation."
                : "Reversal risk monitored but not yet structurally confirmed."
        }
    ].sort((a, b) => b.evidenceScore - a.evidenceScore);

    const leader = scenarios[0];
    const previous = input.previousScenario ?? null;
    const prevSnapshot = previous ? scenarios.find((s) => s.kind === previous) : null;
    const history: ScenarioTransitionRecord[] = [...(input.previousHistory ?? [])].slice(-19);

    let activeScenario: ScenarioKind = leader.kind;
    let switched = false;
    let switchReason: string | null = null;

    if (previous && prevSnapshot && previous !== leader.kind) {
        const delta = leader.evidenceScore - prevSnapshot.evidenceScore;
        const emergencyOverride = leader.kind === "REVERSAL" && input.reversal.severityRank >= 4;
        if (emergencyOverride || delta >= hysteresis) {
            activeScenario = leader.kind;
            switched = true;
            switchReason = emergencyOverride
                ? "Emergency switch: trend termination confirmed."
                : `${leader.kind} exceeded ${previous} by +${delta} evidence points (hysteresis ${hysteresis}).`;
            history.push({
                fromScenario: previous,
                toScenario: leader.kind,
                reason: switchReason,
                evidenceDelta: delta,
                transitionedAtMs: input.nowMs
            });
        } else {
            // Stay on previous scenario to avoid noisy flipping
            activeScenario = previous;
            switchReason = `Held ${previous}; ${leader.kind} lead (+${delta}) below hysteresis threshold (${hysteresis}).`;
        }
    }

    const alternatives = scenarios.filter((s) => s.kind !== activeScenario).slice(0, 3);

    return {
        activeScenario,
        previousScenario: previous,
        switched,
        switchReason,
        scenarios,
        alternatives,
        hysteresisThreshold: hysteresis,
        history
    };
}

export interface ArbitrationInput {
    positionSide: PositionSide;
    currentRoiPct: number;
    hasExchangeStopLoss: boolean;
    reversal: ReversalIntelligenceSummary;
    scenarios: MultiScenarioAnalysis;
    profitProtectionRecommendation: "HOLD" | "MOVE_SL" | "PARTIAL_EXIT" | "FULL_EXIT";
    profitProtectionReason: string;
    exitTimingScore: number; // 0-100 urgency to harvest profit/cut risk
    portfolioRiskLevel: "NORMAL" | "ELEVATED" | "HIGH" | "CRITICAL";
    isMarketDataReliable: boolean;
    exchangeSynced: boolean;
    riskFirewallApproved: boolean;
    riskFirewallReasons?: string[];
    nowMs: number;
}

/**
 * Authority-weighted arbitration (NO majority voting).
 * Hard authority hierarchy:
 * 1. Exchange/Data integrity & Risk Firewall (veto/safety override)
 * 2. Structural Reversal Termination
 * 3. Portfolio Risk Governance
 * 4. Profit Protection & Exit Timing
 * 5. Trend & Scenario Context
 */
export function arbitrateTradeDecision(input: ArbitrationInput): ArbitrationDecision {
    const items: ArbitrationEvidenceItem[] = [];

    // Market data & exchange state
    items.push({
        domain: "MARKET_DATA",
        signal: input.isMarketDataReliable ? "HOLD" : "BLOCK",
        authorityWeight: 100,
        strengthPct: input.isMarketDataReliable ? 90 : 100,
        summary: input.isMarketDataReliable ? "Live market data validated." : "Market data unreliable — freeze discretionary actions.",
        isCriticalConflict: !input.isMarketDataReliable
    });

    items.push({
        domain: "EXCHANGE_STATE",
        signal: input.exchangeSynced && input.hasExchangeStopLoss ? "HOLD" : input.exchangeSynced ? "MOVE_SL" : "BLOCK",
        authorityWeight: 95,
        strengthPct: input.exchangeSynced ? (input.hasExchangeStopLoss ? 90 : 95) : 100,
        summary: !input.exchangeSynced
            ? "Exchange position sync lost — block discretionary execution."
            : input.hasExchangeStopLoss
                ? "Exchange position verified with active Stop-Loss."
                : "Position lacks confirmed exchange Stop-Loss — SL protection priority.",
        isCriticalConflict: !input.exchangeSynced || !input.hasExchangeStopLoss
    });

    // Reversal intelligence
    const revSignal: ArbitrationAction =
        input.reversal.recommendedActionHint === "FULL_EXIT" ? "FULL_EXIT"
            : input.reversal.recommendedActionHint === "PARTIAL_REDUCE" ? "PARTIAL_EXIT"
                : input.reversal.recommendedActionHint === "DEFENSIVE_TIGHTEN" ? "MOVE_SL"
                    : "HOLD";
    items.push({
        domain: "REVERSAL_INTELLIGENCE",
        signal: revSignal,
        authorityWeight: 90,
        strengthPct: input.reversal.evidenceStrengthPct,
        summary: `${input.reversal.state}: ${input.reversal.rationale}`
    });

    // Portfolio risk governance
    items.push({
        domain: "PORTFOLIO_RISK",
        signal: input.portfolioRiskLevel === "CRITICAL"
            ? "PARTIAL_EXIT"
            : input.portfolioRiskLevel === "HIGH"
                ? "MOVE_SL"
                : "HOLD",
        authorityWeight: 82,
        strengthPct: input.portfolioRiskLevel === "CRITICAL" ? 90 : input.portfolioRiskLevel === "HIGH" ? 74 : 60,
        summary: `Portfolio risk level is ${input.portfolioRiskLevel}.`
    });

    // Profit protection
    items.push({
        domain: "PROFIT_PROTECTION",
        signal: input.profitProtectionRecommendation,
        authorityWeight: 78,
        strengthPct: input.currentRoiPct >= 20 ? 85 : input.currentRoiPct >= 10 ? 72 : 55,
        summary: input.profitProtectionReason
    });

    // Exit timing
    items.push({
        domain: "EXIT_TIMING",
        signal: input.exitTimingScore >= 80 ? "FULL_EXIT" : input.exitTimingScore >= 60 ? "PARTIAL_EXIT" : "HOLD",
        authorityWeight: 65,
        strengthPct: clamp100(input.exitTimingScore),
        summary: `Exit timing urgency score ${clamp100(input.exitTimingScore)}/100.`
    });

    // Scenario & trend context
    const activeSnap = input.scenarios.scenarios.find((s) => s.kind === input.scenarios.activeScenario) ?? input.scenarios.scenarios[0];
    items.push({
        domain: "SCENARIO_MODEL",
        signal: activeSnap.kind === "REVERSAL" ? "MOVE_SL" : "HOLD",
        authorityWeight: 60,
        strengthPct: activeSnap.evidenceScore,
        summary: `Active scenario ${activeSnap.kind} (evidence ${activeSnap.evidenceScore}/100).`
    });

    // Risk Firewall (final authority)
    const firewallReasons = input.riskFirewallReasons ?? [];
    items.push({
        domain: "RISK_FIREWALL",
        signal: input.riskFirewallApproved ? "HOLD" : "BLOCK",
        authorityWeight: 120,
        strengthPct: 100,
        summary: input.riskFirewallApproved ? "Risk Firewall cleared action envelope." : `Risk Firewall veto: ${firewallReasons.join("; ") || "Safety gate active"}`
    });

    // Determine recommended action by highest-authority weighted signal (NOT vote count)
    const actionScores: Record<ArbitrationAction, number> = {
        HOLD: 0,
        MOVE_SL: 0,
        PARTIAL_EXIT: 0,
        FULL_EXIT: 0
    };

    for (const item of items) {
        if (item.signal === "BLOCK" || item.signal === "CAUTION") continue;
        actionScores[item.signal] += (item.authorityWeight * item.strengthPct) / 100;
    }

    let recommendedAction: ArbitrationAction = "HOLD";
    if (!input.hasExchangeStopLoss && input.exchangeSynced && input.isMarketDataReliable) {
        recommendedAction = "MOVE_SL";
    } else if (input.reversal.state === "TREND_TERMINATION") {
        recommendedAction = "FULL_EXIT";
    } else if (input.reversal.state === "REVERSAL_CONFIRMATION" && input.currentRoiPct >= 10) {
        recommendedAction = "PARTIAL_EXIT";
    } else {
        let best = -1;
        for (const key of ["FULL_EXIT", "PARTIAL_EXIT", "MOVE_SL", "HOLD"] as ArbitrationAction[]) {
            if (actionScores[key] > best) {
                best = actionScores[key];
                recommendedAction = key;
            }
        }
    }

    const blockedByIntegrity = !input.isMarketDataReliable || !input.exchangeSynced;
    const overriddenByRiskFirewall = recommendedAction !== "HOLD" && (!input.riskFirewallApproved || blockedByIntegrity);
    const finalAction: ArbitrationAction = overriddenByRiskFirewall ? "HOLD" : recommendedAction;

    const supportingEvidence = items.filter((i) => i.signal === recommendedAction);
    const conflictingEvidence = items.filter((i) =>
        i.signal !== recommendedAction && i.signal !== "HOLD" || (recommendedAction !== "HOLD" && i.signal === "HOLD" && i.domain !== "RISK_FIREWALL")
    );
    const hasMaterialConflict = conflictingEvidence.some((i) => i.authorityWeight >= 70 && i.strengthPct >= 65) || overriddenByRiskFirewall;

    const totalWeight = items.filter((i) => i.signal !== "BLOCK").reduce((acc, i) => acc + i.authorityWeight, 0);
    const alignedWeight = supportingEvidence.reduce((acc, i) => acc + i.authorityWeight * (i.strengthPct / 100), 0);
    const evidenceStrengthPct = totalWeight > 0 ? clamp100((alignedWeight / totalWeight) * 100 + 25) : 0;

    const confidenceLabel: ArbitrationDecision["confidenceLabel"] =
        evidenceStrengthPct >= 80 ? "CRITICAL"
            : evidenceStrengthPct >= 65 ? "HIGH"
                : evidenceStrengthPct >= 45 ? "MODERATE"
                    : "LOW";

    const rationale = overriddenByRiskFirewall
        ? `Recommended ${recommendedAction} blocked by ${blockedByIntegrity ? "market/exchange integrity guard" : "Risk Firewall"} — holding without blind execution.`
        : `${finalAction} selected by authority-weighted arbitration (${activeSnap.kind} / ${input.reversal.state}). ${hasMaterialConflict ? "Conflicting signals noted; conservative protection favored." : "Cross-domain evidence aligned."}`;

    return {
        recommendedAction,
        finalAction,
        overriddenByRiskFirewall,
        firewallVetoReasons: firewallReasons,
        evidenceStrengthPct,
        confidenceLabel,
        hasMaterialConflict,
        supportingEvidence,
        conflictingEvidence,
        alternativeScenarios: input.scenarios.alternatives.map((a) => a.kind),
        selectedScenario: activeSnap.kind,
        reversalState: input.reversal.state,
        rationale,
        decidedAtMs: input.nowMs
    };
}
