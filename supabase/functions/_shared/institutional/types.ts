/**
 * Shared TypeScript contracts for FuturePlus Institutional AI Trading
 * & Professional Trade Management Layer.
 *
 * Strictly additive: wraps existing Adaptive Trend Intelligence, ORION, ATLAS,
 * TRITON, Smart Adaptive TP/SL, and Execution Firewall without altering them.
 */

import type { ExchangeEnvironment, ExchangeId, PositionSide } from "../exchangeTypes.ts";
import type { ReversalSeverityTier } from "../smartAdaptive/types.ts";

// ---------------------------------------------------------------------------
// 1. Two-Stage Entry Intelligence & Chase Protection
// ---------------------------------------------------------------------------

export type EntryStrategyMode = "EARLY_ENTRY" | "CONFIRMATION_ENTRY" | "PULLBACK_ENTRY";

export type EntryTriggerType =
    | "BREAKOUT"
    | "BREAKOUT_RETEST"
    | "PULLBACK"
    | "MOMENTUM_CONFIRMATION";

export type OpportunityStage =
    | "WATCH"
    | "EARLY_OPPORTUNITY"
    | "CONFIRMED_OPPORTUNITY"
    | "REJECTED";

export type EarlyAlertLifecycle =
    | "ACTIVE"
    | "UPDATED"
    | "WEAKENED"
    | "INVALIDATED"
    | "EXPIRED";

export type ChaseRecommendation = "ENTER" | "WAIT" | "EXPIRE";

export interface EntryEvaluationInput {
    symbol: string;
    exchange: ExchangeId;
    timeframe: string;
    side: PositionSide;
    currentPrice: number;
    idealEntryPrice: number;
    stopLossPrice: number;
    takeProfit1Price: number;
    atr: number;
    confidenceScore: number; // 0-100 evidence strength
    reversalRiskScore: number; // 0-100
    trendStrengthScore: number; // 0-100
    breakoutConfirmed: boolean;
    retestHeld: boolean;
    inPullbackZone: boolean;
    volumeExpansionRatio: number; // e.g., 1.35 = 35% above baseline
    mtfAlignedCount: number;
    totalMtfCount: number;
    riskFirewallApproved: boolean;
    riskFirewallReasons?: string[];
    previousLifecycle?: EarlyAlertLifecycle;
    alertCreatedAtMs?: number;
    nowMs: number;
    maxAlertAgeMs?: number;
    maxChaseAtr?: number;
    minNetRr?: number;
}

export interface ChaseProtectionAssessment {
    distanceFromIdealPrice: number;
    distanceInAtr: number;
    distancePct: number;
    recalculatedRr: number;
    stopDistancePct: number;
    isExtended: boolean;
    recommendation: ChaseRecommendation;
    reason: string;
}

export interface TwoStageEntryAssessment {
    symbol: string;
    exchange: ExchangeId;
    timeframe: string;
    side: PositionSide;
    strategyMode: EntryStrategyMode;
    triggerType: EntryTriggerType;
    stage: OpportunityStage;
    earlyAlertLifecycle: EarlyAlertLifecycle;
    dedupeKey: string;
    chase: ChaseProtectionAssessment;
    confidenceScore: number;
    rationale: string;
    invalidationPrice: number;
    rejectionReasons: string[];
    evaluatedAtMs: number;
}

// ---------------------------------------------------------------------------
// 2. Five-Tier Trend Reversal Intelligence Bridge
// ---------------------------------------------------------------------------

export type ReversalOutputState =
    | "NORMAL_TREND"
    | "TREND_WEAKENING"
    | "EARLY_REVERSAL_WARNING"
    | "REVERSAL_CONFIRMATION"
    | "TREND_TERMINATION";

export interface ReversalIntelligenceSummary {
    sourceTier: ReversalSeverityTier;
    state: ReversalOutputState;
    severityRank: 0 | 1 | 2 | 3 | 4;
    isPullbackLikely: boolean;
    isGenuineReversalSignal: boolean;
    evidenceStrengthPct: number;
    supportingEvidence: string[];
    conflictingEvidence: string[];
    invalidationCondition: string;
    recommendedActionHint: "HOLD" | "DEFENSIVE_TIGHTEN" | "PARTIAL_REDUCE" | "FULL_EXIT";
    rationale: string;
}

// ---------------------------------------------------------------------------
// 3. Multi-Scenario Intelligence & Dynamic Scenario Switching
// ---------------------------------------------------------------------------

export type ScenarioKind =
    | "BULLISH"
    | "BEARISH"
    | "SIDEWAYS"
    | "PULLBACK"
    | "BREAKOUT"
    | "REVERSAL";

export interface ScenarioSnapshot {
    kind: ScenarioKind;
    evidenceScore: number; // 0-100 relative evidence strength (NOT win probability)
    invalidationCondition: string;
    targetDirection: "UP" | "DOWN" | "RANGE";
    summary: string;
}

export interface ScenarioTransitionRecord {
    fromScenario: ScenarioKind;
    toScenario: ScenarioKind;
    reason: string;
    evidenceDelta: number;
    transitionedAtMs: number;
}

export interface MultiScenarioAnalysis {
    activeScenario: ScenarioKind;
    previousScenario: ScenarioKind | null;
    switched: boolean;
    switchReason: string | null;
    scenarios: ScenarioSnapshot[];
    alternatives: ScenarioSnapshot[];
    hysteresisThreshold: number;
    history: ScenarioTransitionRecord[];
}

// ---------------------------------------------------------------------------
// 4. Central AI Decision Arbitration
// ---------------------------------------------------------------------------

export type ArbitrationAction =
    | "HOLD"
    | "MOVE_SL"
    | "PARTIAL_EXIT"
    | "FULL_EXIT";

export type EvidenceDomain =
    | "TREND_INTELLIGENCE"
    | "REVERSAL_INTELLIGENCE"
    | "SCENARIO_MODEL"
    | "PROFIT_PROTECTION"
    | "EXIT_TIMING"
    | "PORTFOLIO_RISK"
    | "MARKET_DATA"
    | "EXCHANGE_STATE"
    | "RISK_FIREWALL";

export interface ArbitrationEvidenceItem {
    domain: EvidenceDomain;
    signal: ArbitrationAction | "CAUTION" | "BLOCK";
    authorityWeight: number; // Structural / Risk Firewall outrank opinion indicators
    strengthPct: number; // 0-100
    summary: string;
    isCriticalConflict?: boolean;
}

export interface ArbitrationDecision {
    recommendedAction: ArbitrationAction;
    finalAction: ArbitrationAction;
    overriddenByRiskFirewall: boolean;
    firewallVetoReasons: string[];
    evidenceStrengthPct: number; // Explicitly evidence strength, NOT win probability
    confidenceLabel: "LOW" | "MODERATE" | "HIGH" | "CRITICAL";
    hasMaterialConflict: boolean;
    supportingEvidence: ArbitrationEvidenceItem[];
    conflictingEvidence: ArbitrationEvidenceItem[];
    alternativeScenarios: ScenarioKind[];
    selectedScenario: ScenarioKind;
    reversalState: ReversalOutputState;
    rationale: string;
    decidedAtMs: number;
}

// ---------------------------------------------------------------------------
// 5. Granular Per-Trade Auto Management Permissions (Default: Advisory Only)
// ---------------------------------------------------------------------------

export interface GranularTradePermissions {
    allowPartialTp: boolean;
    allowSlAdjustment: boolean;
    allowBreakEven: boolean;
    allowTrailingSl: boolean;
    allowFullExit: boolean;
}

export const DEFAULT_ADVISORY_PERMISSIONS: GranularTradePermissions = {
    allowPartialTp: false,
    allowSlAdjustment: false,
    allowBreakEven: false,
    allowTrailingSl: false,
    allowFullExit: false
};

export function hasAnyAutoPermission(p: GranularTradePermissions | null | undefined): boolean {
    if (!p) return false;
    return p.allowPartialTp || p.allowSlAdjustment || p.allowBreakEven || p.allowTrailingSl || p.allowFullExit;
}

export function describePermissionMode(p: GranularTradePermissions | null | undefined): "ADVISORY_ONLY" | "PARTIAL_AUTO" | "FULL_AUTO" {
    if (!p || !hasAnyAutoPermission(p)) return "ADVISORY_ONLY";
    if (p.allowPartialTp && p.allowSlAdjustment && p.allowBreakEven && p.allowTrailingSl && p.allowFullExit) {
        return "FULL_AUTO";
    }
    return "PARTIAL_AUTO";
}

// ---------------------------------------------------------------------------
// 6. Cross-Exchange Portfolio Risk Governance
// ---------------------------------------------------------------------------

export interface ExchangeAccountRiskSummary {
    exchange: ExchangeId;
    environment: ExchangeEnvironment;
    connected: boolean;
    openPositionsCount: number;
    longPositionsCount: number;
    shortPositionsCount: number;
    grossNotionalUsd: number | null;
    accountEquityUsd: number | null; // Never merged across exchanges
    availableMarginUsd: number | null; // Never merged across exchanges
    usedMarginUsd: number | null;
    avgLeverage: number | null;
    maxPositionLeverage: number | null;
    unrealizedPnlUsd: number | null;
    estimatedDrawdownPct: number | null;
    liquidationProximityWarning: boolean;
}

export type PortfolioRiskLevel = "NORMAL" | "ELEVATED" | "HIGH" | "CRITICAL";

export interface CorrelatedExposureGroup {
    groupKey: string; // e.g., "BTC_BETA_LONG"
    symbols: string[];
    exchanges: ExchangeId[];
    direction: PositionSide;
    positionCount: number;
    totalNotionalUsd: number;
    warning: string;
}

export interface PortfolioRiskReport {
    /** Strictly isolated per exchange + environment — balances & margins are never merged. */
    accounts: ExchangeAccountRiskSummary[];
    totalOpenPositions: number;
    aggregateLongCount: number;
    aggregateShortCount: number;
    netDirectionalBias: "BALANCED" | "LONG_HEAVY" | "SHORT_HEAVY" | "FLAT";
    aggregateNotionalUsd: number;
    correlatedGroups: CorrelatedExposureGroup[];
    riskLevel: PortfolioRiskLevel;
    blocksNewEntries: boolean;
    warnings: string[];
    evaluatedAtMs: number;
}

// ---------------------------------------------------------------------------
// 7. Global Market Emergency Intelligence
// ---------------------------------------------------------------------------

export type MarketEmergencyLevel = "NORMAL" | "ELEVATED" | "HIGH" | "EMERGENCY";

export type EmergencyTriggerCode =
    | "BTC_SHOCK_MOVE"
    | "EXTREME_VOLATILITY_SPIKE"
    | "LIQUIDITY_DROP"
    | "EXCHANGE_API_OUTAGE"
    | "SIMULTANEOUS_REVERSAL_RISK"
    | "DATA_STALENESS";

export interface GlobalEmergencyInput {
    btc15mChangePct?: number | null;
    btc1hChangePct?: number | null;
    volatilityRatio?: number | null; // current ATR / baseline ATR
    liquidityDropPct?: number | null;
    binanceApiHealthy: boolean;
    bybitApiHealthy: boolean;
    stalePositionCount: number;
    simultaneousReversalCount: number;
    totalOpenPositions: number;
    nowMs: number;
}

export interface GlobalEmergencyReport {
    level: MarketEmergencyLevel;
    activeTriggers: EmergencyTriggerCode[];
    suspendNewEntries: boolean;
    elevateMonitoringPriority: boolean;
    preserveExistingSlTp: true; // Hard invariant: emergency mode never cancels SL/TP
    neverAutoCloseWithoutPermission: true; // Hard invariant
    recommendedMonitoringIntervalSec: number;
    summary: string;
    reasons: string[];
    evaluatedAtMs: number;
}

// ---------------------------------------------------------------------------
// 8. Dynamic Trade Priority & Adaptive Resource Optimization
// ---------------------------------------------------------------------------

export type TradePriorityLevel = "CRITICAL" | "HIGH" | "NORMAL" | "LOW";

export interface ResourceOptimizationPlan {
    priority: TradePriorityLevel;
    monitoringIntervalSec: number;
    shouldInvokeGemini: boolean;
    geminiGateReason: string;
    deterministicProtectionActive: true; // Never gated on Gemini
    reasons: string[];
}

// ---------------------------------------------------------------------------
// 9. Institutional System Health & Self-Healing Telemetry
// ---------------------------------------------------------------------------

export type HealthComponentId =
    | "BINANCE_API"
    | "BYBIT_API"
    | "GEMINI_AI"
    | "CLOUD_FUNCTIONS"
    | "DATABASE"
    | "CLOUD_SCANNER"
    | "POSITION_SYNC"
    | "FCM_NOTIFICATIONS"
    | "AI_ENGINES";

export type HealthStatus = "HEALTHY" | "DEGRADED" | "DOWN" | "NOT_CONFIGURED" | "UNKNOWN";

export interface ComponentHealthEntry {
    id: HealthComponentId;
    label: string;
    status: HealthStatus;
    latencyMs: number | null; // Strictly null when not measured (never fabricated)
    lastCheckedAtMs: number | null;
    lastSuccessAtMs: number | null;
    detail: string;
    selfHealingHint: string | null;
}

export interface SystemHealthSnapshot {
    overallStatus: HealthStatus;
    components: ComponentHealthEntry[];
    degradedComponents: HealthComponentId[];
    evaluatedAtMs: number;
}

// ---------------------------------------------------------------------------
// 10. Unified Per-Trade Institutional Intelligence Bundle
// ---------------------------------------------------------------------------

export interface InstitutionalTradeIntelligence {
    positionKey: string;
    symbol: string;
    exchange: ExchangeId;
    side: PositionSide;
    permissionMode: "ADVISORY_ONLY" | "PARTIAL_AUTO" | "FULL_AUTO";
    permissions: GranularTradePermissions;
    reversal: ReversalIntelligenceSummary;
    scenarios: MultiScenarioAnalysis;
    arbitration: ArbitrationDecision;
    priority: ResourceOptimizationPlan;
    evaluatedAtMs: number;
}
