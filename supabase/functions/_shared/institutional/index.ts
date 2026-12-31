/**
 * Barrel exports & high-level coordinator for the FuturePlus
 * Institutional AI Trading & Professional Trade Management Layer.
 */

export * from "./types.ts";
export * from "./entryAndChaseEngine.ts";
export * from "./reversalBridge.ts";
export * from "./scenarioAndArbitration.ts";
export * from "./portfolioAndEmergency.ts";

import type { ExchangeId, PositionSide } from "../exchangeTypes.ts";
import type { ReversalAssessment } from "../smartAdaptive/types.ts";
import { bridgeReversalIntelligence } from "./reversalBridge.ts";
import { arbitrateTradeDecision, evaluateMultiScenarios } from "./scenarioAndArbitration.ts";
import { planTradePriorityAndResources } from "./portfolioAndEmergency.ts";
import {
    DEFAULT_ADVISORY_PERMISSIONS,
    describePermissionMode,
    type GranularTradePermissions,
    type InstitutionalTradeIntelligence,
    type MarketEmergencyLevel,
    type PortfolioRiskLevel,
    type ScenarioKind,
    type ScenarioTransitionRecord
} from "./types.ts";

export interface BuildInstitutionalIntelInput {
    positionKey: string;
    symbol: string;
    exchange: ExchangeId;
    side: PositionSide;
    markPrice: number;
    currentRoiPct: number;
    leverage: number;
    hasExchangeStopLoss: boolean;
    structuralInvalidationPrice: number | null;
    emaAligned: boolean;
    adx14: number;
    mtfAlignedCount: number;
    totalMtfCount: number;
    reversalRiskScore: number;
    trendStrengthScore: number;
    momentumSlope: number;
    breakoutDetected: boolean;
    inPullback: boolean;
    reversalAssessment: ReversalAssessment;
    profitProtectionRecommendation: "HOLD" | "MOVE_SL" | "PARTIAL_EXIT" | "FULL_EXIT";
    profitProtectionReason: string;
    exitTimingScore: number;
    portfolioRiskLevel: PortfolioRiskLevel;
    emergencyLevel: MarketEmergencyLevel;
    isMarketDataReliable: boolean;
    exchangeSynced: boolean;
    riskFirewallApproved: boolean;
    riskFirewallReasons?: string[];
    geminiConfigured: boolean;
    lastGeminiCallAgeMs?: number | null;
    previousScenario?: ScenarioKind | null;
    previousScenarioHistory?: ScenarioTransitionRecord[];
    permissions?: GranularTradePermissions;
    nowMs: number;
}

export function buildInstitutionalTradeIntelligence(
    input: BuildInstitutionalIntelInput
): InstitutionalTradeIntelligence {
    const permissions = input.permissions ?? DEFAULT_ADVISORY_PERMISSIONS;

    const reversal = bridgeReversalIntelligence({
        assessment: input.reversalAssessment,
        side: input.side,
        markPrice: input.markPrice,
        structuralInvalidationPrice: input.structuralInvalidationPrice,
        emaAligned: input.emaAligned,
        adx14: input.adx14,
        mtfAlignedCount: input.mtfAlignedCount,
        totalMtfCount: input.totalMtfCount,
        reversalRiskScore: input.reversalRiskScore,
        trendStrengthScore: input.trendStrengthScore,
        momentumSlope: input.momentumSlope
    });

    const scenarios = evaluateMultiScenarios({
        side: input.side,
        trendStrengthScore: input.trendStrengthScore,
        reversalRiskScore: input.reversalRiskScore,
        adx14: input.adx14,
        emaAligned: input.emaAligned,
        breakoutDetected: input.breakoutDetected,
        inPullback: input.inPullback,
        reversal,
        previousScenario: input.previousScenario,
        previousHistory: input.previousScenarioHistory,
        nowMs: input.nowMs
    });

    const arbitration = arbitrateTradeDecision({
        positionSide: input.side,
        currentRoiPct: input.currentRoiPct,
        hasExchangeStopLoss: input.hasExchangeStopLoss,
        reversal,
        scenarios,
        profitProtectionRecommendation: input.profitProtectionRecommendation,
        profitProtectionReason: input.profitProtectionReason,
        exitTimingScore: input.exitTimingScore,
        portfolioRiskLevel: input.portfolioRiskLevel,
        isMarketDataReliable: input.isMarketDataReliable,
        exchangeSynced: input.exchangeSynced,
        riskFirewallApproved: input.riskFirewallApproved,
        riskFirewallReasons: input.riskFirewallReasons,
        nowMs: input.nowMs
    });

    const priority = planTradePriorityAndResources({
        hasExchangeStopLoss: input.hasExchangeStopLoss,
        reversalState: reversal.state,
        currentRoiPct: input.currentRoiPct,
        leverage: input.leverage,
        emergencyLevel: input.emergencyLevel,
        geminiConfigured: input.geminiConfigured,
        significantStateChange: scenarios.switched || reversal.severityRank >= 2,
        lastGeminiCallAgeMs: input.lastGeminiCallAgeMs ?? null
    });

    return {
        positionKey: input.positionKey,
        symbol: input.symbol,
        exchange: input.exchange,
        side: input.side,
        permissionMode: describePermissionMode(permissions),
        permissions,
        reversal,
        scenarios,
        arbitration,
        priority,
        evaluatedAtMs: input.nowMs
    };
}
