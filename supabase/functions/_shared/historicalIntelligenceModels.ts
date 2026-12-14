import type { Candle } from "./indicators.ts";
import { MarketRegime8 } from "./regime.ts";
import { TrendLifecycleStage, AdaptiveStrategyType, DirectionalBias } from "./adaptiveModels.ts";
import { MarketStructureState } from "./structure.ts";

export const HistoricalReliabilityLevel = {
    HIGH: "HIGH",
    MEDIUM: "MEDIUM",
    LOW: "LOW",
    INSUFFICIENT_DATA: "INSUFFICIENT_DATA"
} as const;
export type HistoricalReliabilityLevel = (typeof HistoricalReliabilityLevel)[keyof typeof HistoricalReliabilityLevel];

export const HistoricalStructureType = {
    SWING_HIGH: "SWING_HIGH",
    SWING_LOW: "SWING_LOW",
    BOS_BULLISH: "BOS_BULLISH",
    BOS_BEARISH: "BOS_BEARISH",
    CHOCH_BULLISH: "CHOCH_BULLISH",
    CHOCH_BEARISH: "CHOCH_BEARISH",
    ORDER_BLOCK: "ORDER_BLOCK",
    FVG: "FVG",
    LIQUIDITY_POOL: "LIQUIDITY_POOL",
    LIQUIDITY_SWEEP: "LIQUIDITY_SWEEP"
} as const;
export type HistoricalStructureType = (typeof HistoricalStructureType)[keyof typeof HistoricalStructureType];

export interface HistoricalSyncStatus {
    symbol: string;
    timeframe: string;
    earliestCandleTime: number | null;
    latestCandleTime: number | null;
    totalCandles: number;
    isComplete: boolean;
    lastSyncedAtMillis: number;
    gapCount: number;
    syncCursor: number | null;
    listingTime: number | null;
    dataQualityPct: number;
    provenance?: string;
    corruptCandlesCount?: number;
    unclosedDroppedCount?: number;
}

export interface HistoricalDataGap {
    symbol: string;
    timeframe: string;
    gapStartTime: number;
    gapEndTime: number;
    missingCount: number;
    isRepaired: boolean;
}

export interface HistoricalDataIntegrityReport {
    symbol: string;
    timeframe: string;
    totalCandlesChecked: number;
    validCandlesCount: number;
    corruptCandlesCount: number;
    duplicatesRemovedCount: number;
    chronologicalOrderValid: boolean;
    gapsDetectedCount: number;
    earliestCandleTime: number | null;
    latestCandleTime: number | null;
    dataQualityPct: number;
    issues: string[];
    unclosedDroppedCount?: number;
    missingCandlesCount?: number;
    provenance?: string;
    detectedGaps?: HistoricalDataGap[];
}

export interface HistoricalPatternFeatureVector {
    symbol: string;
    timeframe: string;
    candleTime: number;
    closePrice: number;
    regime: MarketRegime8;
    lifecycleStage: TrendLifecycleStage;
    directionalBias: DirectionalBias;
    rsi14: number;
    macdHist: number;
    adx14: number;
    atrPct: number;
    bbWidthPct: number;
    volumeRatio: number;
    candlePattern: string | null;
    structureState: MarketStructureState;
    hasSweep: boolean;
    hasBreakout: boolean;
    featureVector: number[];
    fwdMfePct?: number | null;
    fwdMaePct?: number | null;
    fwdReturnPct?: number | null;
    tp1Reached?: boolean | null;
    slReached?: boolean | null;
    barsToOutcome?: number | null;
}

export interface HistoricalPatternMatch {
    matchedCandleTime: number;
    matchedClosePrice: number;
    similarityScore: number;
    regime: MarketRegime8;
    lifecycleStage: TrendLifecycleStage;
    candlePattern: string | null;
    structureState: MarketStructureState;
    subsequentMfePct: number;
    subsequentMaePct: number;
    subsequentReturnPct: number;
    tp1Hit: boolean;
    slHit: boolean;
    barsToOutcome: number;
    isContinuation: boolean;
    isReversal: boolean;
}

export interface HistoricalSimilarityReport {
    symbol: string;
    timeframe: string;
    queryCandleTime: number;
    matchesFoundCount: number;
    avgSimilarityScore: number;
    bullishContinuationProbabilityPct: number;
    bearishContinuationProbabilityPct: number;
    reversalProbabilityPct: number;
    avgMfePct: number;
    avgMaePct: number;
    expectedRewardToRisk: number;
    tp1HitRatePct: number;
    tp2HitRatePct: number;
    slHitRatePct: number;
    medianBarsToOutcome: number;
    sampleSize: number;
    confidenceIntervalMarginPct: number;
    evidenceReliability: HistoricalReliabilityLevel;
    summary: string;
    topMatches: HistoricalPatternMatch[];
    insufficientData?: boolean;
}

export interface HistoricalCandlestickStats {
    patternName: string;
    occurrencesCount: number;
    bullishWinRatePct: number;
    bearishWinRatePct: number;
    continuationRatePct: number;
    reversalRatePct: number;
    avgMfePct: number;
    avgMaePct: number;
    avgBarsHeld: number;
    volumeConfirmationAdvantagePct: number;
    structuralConfluenceAdvantagePct: number;
    reliability: HistoricalReliabilityLevel;
}

export interface HistoricalElliottWaveStats {
    currentWaveLabel: string;
    historicalCompletionRatePct: number;
    avgExtensionRatio: number;
    invalidationRatePct: number;
    typicalRetracementFib: number;
    sampleCount: number;
    structuralConfidencePct: number;
    reliability?: HistoricalReliabilityLevel;
}

export interface HistoricalTrendLifecycleStats {
    currentStage: TrendLifecycleStage;
    avgStageDurationBars: number;
    exhaustionProgressionProbabilityPct: number;
    freshContinuationProbabilityPct: number;
    typicalAtrExtensionAtExhaustion: number;
    historicalChochFollowthroughPct: number;
    historicalSampleCount: number;
    reliability?: HistoricalReliabilityLevel;
}

export interface HistoricalOutcomeStats {
    totalTradesAnalyzed: number;
    winRatePct: number;
    profitFactor: number;
    expectancyR: number;
    maxDrawdownPct: number;
    avgFavorableExcursionR: number;
    avgAdverseExcursionR: number;
    tp1AchievementPct: number;
    tp2AchievementPct: number;
    tp3AchievementPct: number;
    slHitPct: number;
    medianBarsHeld: number;
    walkForwardSharpeRatio: number;
    ambiguousSameCandleCount?: number;
    breakevenCount?: number;
    sortinoRatio?: number;
    walkForwardOosWinRatePct?: number;
    walkForwardOosExpectancyR?: number;
    netCostAdjustmentPct?: number;
    liquidationEventsCount?: number;
    insufficientData?: boolean;
}

export interface HistoricalEvidenceImpact {
    available: boolean;
    evidenceReliability: HistoricalReliabilityLevel;
    scoreAdjustment: number;
    confidenceAdjustment: number;
    riskCautionFlag: boolean;
    continuationProbabilityPct: number;
    reversalProbabilityPct: number;
    historicalWinRatePct: number;
    sampleSize: number;
    explanation: string;
}

export interface HistoricalIntelligenceReport {
    symbol: string;
    timeframe: string;
    earliestDataAvailableMs: number | null;
    latestSynchronizedAtMs: number | null;
    totalHistoricalCandles: number;
    coverageDays: number;
    dataCompletenessPct: number;
    trendContext: DirectionalBias;
    patternSimilarity: HistoricalSimilarityReport;
    candlestickIntelligence: HistoricalCandlestickStats | null;
    elliottWaveIntelligence: HistoricalElliottWaveStats | null;
    trendLifecycleIntelligence: HistoricalTrendLifecycleStats | null;
    outcomeValidation: HistoricalOutcomeStats | null;
    evidenceReliability: HistoricalReliabilityLevel;
    summary: string;
    signalInfluenceSummary: string;
    evidenceVersion?: string;
    dataProvenance?: string;
    corruptCandlesFiltered?: number;
    unclosedCandlesDropped?: number;
    duplicatesRemoved?: number;
    gapsDetectedCount?: number;
    missingCandlesCount?: number;
    detectedGaps?: HistoricalDataGap[];
    evidenceImpact?: HistoricalEvidenceImpact | null;
}
