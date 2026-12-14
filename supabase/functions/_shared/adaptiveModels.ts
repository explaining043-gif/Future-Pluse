import type { MarketRegime8, MarketRegimeReport } from "./regime.ts";
import type { MarketStructureState } from "./structure.ts";
import type { TrendBiasLevel } from "./mtfStructure.ts";
import type { EntryTriggerType, FinalSignalOutcome } from "./scoring.ts";
import type { ReversalDirection, ReversalRiskLevel } from "./reversal.ts";
import type { HistoricalEvidenceImpact } from "./historicalIntelligenceModels.ts";

export const TrendLifecycleStage = {
    EARLY_FORMATION: "EARLY_FORMATION",
    EARLY_EXPANSION: "EARLY_EXPANSION",
    EARLY_TREND: "EARLY_TREND",
    TREND_EXPANSION: "TREND_EXPANSION",
    ACTIVE_TREND: "ACTIVE_TREND",
    MATURE_TREND: "MATURE_TREND",
    TREND_EXHAUSTION: "TREND_EXHAUSTION",
    EXHAUSTED_TREND: "EXHAUSTED_TREND",
    REVERSAL_CONFIRMED: "REVERSAL_CONFIRMED",
    REVERSAL_NEW_TREND: "REVERSAL_NEW_TREND"
} as const;
export type TrendLifecycleStage = (typeof TrendLifecycleStage)[keyof typeof TrendLifecycleStage];

export const ReversalProgressionState = {
    NONE: "NONE",
    EARLY_EXHAUSTION_WARNING: "EARLY_EXHAUSTION_WARNING",
    DEVELOPING_REVERSAL: "DEVELOPING_REVERSAL",
    CONFIRMED_STRUCTURAL_REVERSAL: "CONFIRMED_STRUCTURAL_REVERSAL",
    FAILED_REVERSAL: "FAILED_REVERSAL",
    NEW_TREND_ESTABLISHED: "NEW_TREND_ESTABLISHED"
} as const;
export type ReversalProgressionState = (typeof ReversalProgressionState)[keyof typeof ReversalProgressionState];

export const DirectionalBias = {
    BULLISH: "BULLISH",
    BEARISH: "BEARISH",
    NEUTRAL: "NEUTRAL"
} as const;
export type DirectionalBias = (typeof DirectionalBias)[keyof typeof DirectionalBias];

export const VolatilityCondition = {
    COMPRESSED: "COMPRESSED",
    LOW: "LOW",
    NORMAL: "NORMAL",
    EXPANDING: "EXPANDING",
    EXTREME: "EXTREME"
} as const;
export type VolatilityCondition = (typeof VolatilityCondition)[keyof typeof VolatilityCondition];

export const AdaptiveStrategyType = {
    BULLISH_TREND_FOLLOWING: "BULLISH_TREND_FOLLOWING",
    BEARISH_TREND_FOLLOWING: "BEARISH_TREND_FOLLOWING",
    BULLISH_REVERSAL: "BULLISH_REVERSAL",
    BEARISH_REVERSAL: "BEARISH_REVERSAL",
    RANGE_MARKET: "RANGE_MARKET",
    VOLATILITY_COMPRESSION_BREAKOUT: "VOLATILITY_COMPRESSION_BREAKOUT",
    HIGH_VOLATILITY: "HIGH_VOLATILITY"
} as const;
export type AdaptiveStrategyType = (typeof AdaptiveStrategyType)[keyof typeof AdaptiveStrategyType];

export const ADAPTIVE_STRATEGY_META: Record<
    AdaptiveStrategyType,
    { code: string; label: string; directionIsShort: boolean | null }
> = {
    BULLISH_TREND_FOLLOWING: { code: "A", label: "Bullish Trend Following", directionIsShort: false },
    BEARISH_TREND_FOLLOWING: { code: "B", label: "Bearish Trend Following", directionIsShort: true },
    BULLISH_REVERSAL: { code: "C", label: "Bullish Reversal", directionIsShort: false },
    BEARISH_REVERSAL: { code: "D", label: "Bearish Reversal", directionIsShort: true },
    RANGE_MARKET: { code: "E", label: "Range Market", directionIsShort: null },
    VOLATILITY_COMPRESSION_BREAKOUT: { code: "F", label: "Volatility Compression / Breakout", directionIsShort: null },
    HIGH_VOLATILITY: { code: "G", label: "High Volatility Tactical", directionIsShort: null }
};

export const AdaptiveMtfMode = {
    TREND_CONTINUATION: "TREND_CONTINUATION",
    COUNTERTREND_REVERSAL: "COUNTERTREND_REVERSAL",
    RANGE_TRADING: "RANGE_TRADING",
    BREAKOUT_TRADING: "BREAKOUT_TRADING"
} as const;
export type AdaptiveMtfMode = (typeof AdaptiveMtfMode)[keyof typeof AdaptiveMtfMode];

export const AdaptiveMtfRole = {
    MACRO_CONTEXT_1D: "MACRO_CONTEXT_1D",
    MAIN_STRUCTURE_4H: "MAIN_STRUCTURE_4H",
    SHORT_TERM_REVERSAL_1H: "SHORT_TERM_REVERSAL_1H",
    ENTRY_EXECUTION_15M: "ENTRY_EXECUTION_15M",
    MICRO_TIMING_5M: "MICRO_TIMING_5M"
} as const;
export type AdaptiveMtfRole = (typeof AdaptiveMtfRole)[keyof typeof AdaptiveMtfRole];

export const SignalBlockCategory = {
    HARD_SAFETY_GATE: "HARD_SAFETY_GATE",
    STRATEGY_CONFIRMATION_GATE: "STRATEGY_CONFIRMATION_GATE",
    QUALITY_CONTROL: "QUALITY_CONTROL"
} as const;
export type SignalBlockCategory = (typeof SignalBlockCategory)[keyof typeof SignalBlockCategory];

export interface SignalBlockReason {
    code: string;
    category: SignalBlockCategory;
    message: string;
}

export interface AdaptiveMtfRoleAssessment {
    timeframe: string;
    role: AdaptiveMtfRole;
    trendBias: TrendBiasLevel;
    structureState: MarketStructureState;
    isExhausted: boolean;
    exhaustionScore: number;
    hasChochTowardCandidate: boolean;
    hasBosTowardCandidate: boolean;
    hasSweepOrTrapTowardCandidate: boolean;
    summary: string;
}

export interface AdaptiveMtfAssessment {
    mode: AdaptiveMtfMode;
    roleAssessments: AdaptiveMtfRoleAssessment[];
    alignmentScore: number;
    contextualConflictPresent: boolean;
    conflictBlocksStrategy: boolean;
    allowsCandidate: boolean;
    requiresWait: boolean;
    explanation: string;
    alignedCount?: number;
    neutralCount?: number;
    opposingCount?: number;
    missingCount?: number;
}

export interface AdaptiveWeightEntry {
    factorName: string;
    rawNormalizedScore: number;
    weightPct: number;
    weightedContribution: number;
    evidencePresent: boolean;
    detail: string;
}

export interface AdaptiveWeightProfile {
    strategyType: AdaptiveStrategyType;
    normalizedScore: number;
    entries: AdaptiveWeightEntry[];
    missingFactors: string[];
    antiDoubleCountNote: string;
    historicalEvidenceImpact?: HistoricalEvidenceImpact | null;
}

export interface TrendLifecycleReport {
    stage: TrendLifecycleStage;
    dominantTrendBias: DirectionalBias;
    reversalState: ReversalProgressionState;
    reversalDirection: ReversalDirection;
    exhaustionScore: number;
    reversalProgressScore: number;
    extensionAtr: number;
    pullbackDepthPct: number;
    emaSlopePct: number;
    emaSeparationPct: number;
    adx14: number;
    adxDelta5: number;
    trendPersistencePct: number;
    hasRsiOrMacdDivergence: boolean;
    hasLiquiditySweep: boolean;
    hasFailedBreakout: boolean;
    hasChochShift: boolean;
    hasBosShift: boolean;
    isOverextended: boolean;
    blocksNewContinuation: boolean;
    evidence: string[];
    summary: string;
}

export interface StrategyCandidateReport {
    strategyType: AdaptiveStrategyType;
    candidateIsShort: boolean;
    eligibleInContext: boolean;
    normalizedScore: number;
    mtfAllows: boolean;
    triggerReady: boolean;
    hardSafetyFailed: boolean;
    blockReasons: SignalBlockReason[];
    rationale: string;
}

export interface AdaptiveDecisionReport {
    selectedStrategy: AdaptiveStrategyType;
    candidateDirection: "CONFIRMED_LONG" | "CONFIRMED_SHORT";
    finalOutcome: FinalSignalOutcome;
    regime: MarketRegime8;
    regimeConfidence: number;
    directionalBias: DirectionalBias;
    volatilityCondition: VolatilityCondition;
    trendStrength: number;
    lifecycleReport: TrendLifecycleReport;
    mtfAssessment: AdaptiveMtfAssessment;
    weightProfile: AdaptiveWeightProfile;
    strategyConfidence: number;
    entryQuality: number;
    entryTrigger: EntryTriggerType;
    entryPrice: number | null;
    stopLoss: number | null;
    takeProfits: number[];
    netRiskReward: number | null;
    lateEntryDetected: boolean;
    lateEntryWarning: string | null;
    reversalRiskLevel: ReversalRiskLevel;
    blockReasons: SignalBlockReason[];
    missingConfirmations: string[];
    evaluatedStrategies: StrategyCandidateReport[];
    timestampMillis: number;
    timeframe: string;
    summary: string;
    historicalEvidenceImpact?: HistoricalEvidenceImpact | null;
}

export interface EvaluatedStrategyCandidate {
    strategy: AdaptiveStrategyType;
    candidateIsShort: boolean;
    eligibleInContext: boolean;
    mtfAssessment: AdaptiveMtfAssessment;
    weightProfile: AdaptiveWeightProfile;
    triggerReady: boolean;
    blockReasons: SignalBlockReason[];
    rationale: string;
}

export interface AdaptivePreTimingResult {
    lifecycleReport: TrendLifecycleReport;
    selectedStrategy: AdaptiveStrategyType;
    candidateIsShort: boolean;
    mtfAssessment: AdaptiveMtfAssessment;
    weightProfile: AdaptiveWeightProfile;
    evaluatedStrategies: EvaluatedStrategyCandidate[];
    contextualRegimeReport: MarketRegimeReport;
    strategyConfirmationBlocks: SignalBlockReason[];
    entryTriggerType: EntryTriggerType;
    entryTriggerDetail: string;
}
