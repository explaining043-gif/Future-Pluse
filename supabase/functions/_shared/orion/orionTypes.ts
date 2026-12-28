/**
 * ORION Next-Generation Adaptive AI Trading Engine — Core Domain Types.
 * Strictly isolated from ATLAS (zero imports from ATLAS decision engines).
 * Supports ONLY the 4 canonical ORION timeframes: 1D, 4H, 1H, 15m.
 */
import type { Candle } from "../indicators.ts";

export const ORION_ENGINE_ID = "ORION" as const;
export const ORION_ENGINE_VERSION = "orion-1.0.0" as const;
export const ORION_CONFIG_VERSION = "orion-cfg-1.0.0" as const;

export type OrionExchange = "BINANCE" | "BYBIT";
export type OrionTimeframe = "1D" | "4H" | "1H" | "15m";
export const ORION_TIMEFRAMES: readonly OrionTimeframe[] = ["1D", "4H", "1H", "15m"] as const;

export const ORION_TF_DURATION_MS: Record<OrionTimeframe, number> = {
    "1D": 86_400_000,
    "4H": 14_400_000,
    "1H": 3_600_000,
    "15m": 900_000
};

export type OrionDirection = "LONG" | "SHORT" | "NEUTRAL";

export type OrionSignalStatus =
    | "EARLY_SETUP"
    | "MONITORING"
    | "CONFIRMED"
    | "WAIT"
    | "REJECTED"
    | "DATA_PENDING";

export type OrionConfidenceLevel = "HIGH" | "MEDIUM" | "LOW";

export type OrionReversalRiskLevel = "LOW" | "MODERATE" | "HIGH" | "CRITICAL";

export type OrionMarketRegime =
    | "STRONG_BULLISH_TREND"
    | "STRONG_BEARISH_TREND"
    | "WEAK_BULLISH_TREND"
    | "WEAK_BEARISH_TREND"
    | "SIDEWAYS"
    | "RANGE_EXPANSION"
    | "VOLATILE"
    | "LOW_VOLATILITY"
    | "ACCUMULATION"
    | "DISTRIBUTION"
    | "EARLY_REVERSAL"
    | "TREND_EXHAUSTION";

export type OrionTrendLifecycleStage =
    | "EARLY_TREND"
    | "DEVELOPING_TREND"
    | "MATURE_TREND"
    | "EXHAUSTING_TREND"
    | "REVERSAL_TRANSITION";

export type OrionStrategyMode =
    | "TREND_CONTINUATION"
    | "BREAKOUT_RETEST"
    | "REVERSAL_STRUCTURE"
    | "RANGE_LIQUIDITY"
    | "VOLATILITY_EXPANSION"
    | "DEFENSIVE_STAND_DOWN";

export type OrionEntryTimingState =
    | "OPTIMAL_EARLY"
    | "PULLBACK_WINDOW"
    | "BREAKOUT_RETEST"
    | "EXTENDED_LATE"
    | "MISSED_WINDOW"
    | "UNCONFIRMED";

export type OrionAiVisionStatus =
    | "NOT_NEEDED"
    | "CACHED"
    | "VERIFIED"
    | "UNCERTAIN"
    | "CONFLICT"
    | "SKIPPED_BUDGET";

export interface OrionExchangeMarketSpec {
    exchange: OrionExchange;
    symbol: string;
    isPerpetual: boolean;
    contractType: "USDT_PERPETUAL";
    pricePrecision: number;
    tickSize: number;
    fundingRate8h: number;
    makerFeePct: number;
    takerFeePct: number;
    defaultSlippagePct: number;
}

export interface OrionNormalizedCandleSet {
    exchange: OrionExchange;
    symbol: string;
    timeframe: OrionTimeframe;
    candles: Candle[];
    latestCandleOpenTime: number;
    latestCandleCloseTime: number;
    latestCandleClosed: boolean;
    fetchedAtMs: number;
    sourceIsPerpetual: boolean;
    isStale: boolean;
    dataIssue: string | null;
}

export interface OrionMtfBundle {
    exchange: OrionExchange;
    symbol: string;
    spec: OrionExchangeMarketSpec;
    frames: Record<OrionTimeframe, OrionNormalizedCandleSet>;
    currentPrice: number;
    dataTimestampMs: number;
}

export interface OrionRegimeAssessment {
    regime: OrionMarketRegime;
    directionalBias: OrionDirection;
    volatilityPct: number;
    adx14: number;
    emaSlopePct: number;
    rangeWidthPct: number;
    confidence: number;
    summary: string;
}

export interface OrionLifecycleAssessment {
    stage: OrionTrendLifecycleStage;
    extensionAtr: number;
    moveConsumedPct: number;
    momentumSlope: number;
    hasExhaustionDivergence: boolean;
    hasStructuralShift: boolean;
    reversalRisk: OrionReversalRiskLevel;
    blocksContinuation: boolean;
    summary: string;
}

export type OrionPatternCategory = "REVERSAL" | "CONTINUATION" | "BREAKOUT";

export interface OrionDetectedPattern {
    name: string;
    category: OrionPatternCategory;
    direction: OrionDirection;
    timeframe: OrionTimeframe;
    completeness: number; // 0..1
    isComplete: boolean;
    volumeConfirmed: boolean;
    breakoutConfirmed: boolean;
    invalidationLevel: number | null;
    expectedRr: number | null;
    lateEntryRisk: "LOW" | "MODERATE" | "HIGH";
    detail: string;
}

export interface OrionZone {
    id: string;
    kind:
        | "BULLISH_OB"
        | "BEARISH_OB"
        | "FVG_BULL"
        | "FVG_BEAR"
        | "IFVG_BULL"
        | "IFVG_BEAR"
        | "BREAKER_BULL"
        | "BREAKER_BEAR"
        | "MITIGATION_BULL"
        | "MITIGATION_BEAR"
        | "SUPPLY"
        | "DEMAND";
    timeframe: OrionTimeframe;
    low: number;
    high: number;
    midpoint: number;
    createdAtMs: number;
    freshness: number; // 0..1
    mitigated: boolean;
    invalidated: boolean;
    displacementConfirmed: boolean;
}

export interface OrionSmcReport {
    timeframe: OrionTimeframe;
    externalStructure: "BULLISH" | "BEARISH" | "RANGING";
    internalStructure: "BULLISH" | "BEARISH" | "RANGING";
    bos: "BULLISH" | "BEARISH" | "NONE";
    choch: "BULLISH" | "BEARISH" | "NONE";
    mss: "BULLISH" | "BEARISH" | "NONE";
    swingHighs: number[];
    swingLows: number[];
    bslLevels: number[];
    sslLevels: number[];
    equalHighs: number[];
    equalLows: number[];
    recentSweep: "BSL_SWEPT" | "SSL_SWEPT" | "NONE";
    stopHuntDetected: boolean;
    inducementDetected: boolean;
    premiumDiscountZone: "PREMIUM" | "DISCOUNT" | "EQUILIBRIUM";
    activeZones: OrionZone[];
    summary: string;
}

export type OrionWyckoffEvent =
    | "ACCUMULATION"
    | "DISTRIBUTION"
    | "RE_ACCUMULATION"
    | "RE_DISTRIBUTION"
    | "SPRING"
    | "UPTHRUST"
    | "SOS"
    | "SOW"
    | "LPS"
    | "LPSY"
    | "SELLING_CLIMAX"
    | "BUYING_CLIMAX"
    | "AUTOMATIC_RALLY"
    | "AUTOMATIC_REACTION";

export interface OrionWyckoffReport {
    timeframe: OrionTimeframe;
    phaseBias: OrionDirection;
    primaryEvent: OrionWyckoffEvent | null;
    events: OrionWyckoffEvent[];
    volumeConfirmed: boolean;
    structureConfirmed: boolean;
    reliability: number; // 0..1
    summary: string;
}

export interface OrionPriceActionSignal {
    name: string;
    direction: OrionDirection;
    timeframe: OrionTimeframe;
    bodyToWickRatio: number;
    atKeyLiquidityOrSr: boolean;
    volumeConfirmed: boolean;
    candleClosed: boolean;
    contextualStrength: number; // 0..1
    detail: string;
}

export interface OrionElliottWaveContext {
    available: boolean;
    direction: OrionDirection;
    patternType: string;
    currentWave: string | null;
    reliability: number; // 0..1
    invalidationLevel: number | null;
    fibConfluence: boolean;
    alternativeCountNote: string | null;
    forcedCountAvoided: boolean;
    summary: string;
}

export type OrionEvidenceCategory =
    | "MACRO_DIRECTION"
    | "MARKET_STRUCTURE"
    | "TREND_STRENGTH"
    | "LIQUIDITY"
    | "SMC"
    | "CHART_PATTERNS"
    | "PRICE_ACTION"
    | "VOLUME"
    | "MOMENTUM"
    | "ELLIOTT_WAVE"
    | "WYCKOFF"
    | "ENTRY_TIMING";

export interface OrionEvidenceItem {
    category: OrionEvidenceCategory;
    group: "DIRECTION_GROUP" | "STRUCTURE_GROUP" | "FLOW_GROUP" | "PATTERN_GROUP" | "TIMING_GROUP";
    direction: OrionDirection;
    rawStrength: number; // 0..100
    weightPct: number;
    weightedScore: number;
    correlatedDamped: boolean;
    label: string;
    detail: string;
}

export interface OrionChartAnnotation {
    id: string;
    type:
        | "SUPPORT_RESISTANCE"
        | "ORDER_BLOCK"
        | "FVG"
        | "LIQUIDITY_SWEEP"
        | "BSL_SSL"
        | "STRUCTURE_EVENT"
        | "FIBONACCI"
        | "ELLIOTT_WAVE"
        | "CHART_PATTERN"
        | "TRENDLINE"
        | "ENTRY_SL_TP";
    timeframe: OrionTimeframe;
    label: string;
    priceLow: number;
    priceHigh: number;
    relevanceScore: number;
    active: boolean;
    direction: OrionDirection;
}

export interface OrionRiskPlan {
    passed: boolean;
    entryPrice: number;
    stopLoss: number;
    takeProfitLevels: number[];
    grossRiskReward: number;
    netRiskReward: number;
    slDistancePct: number;
    estimatedRoundTripCostPct: number;
    fundingAdjustmentPct: number;
    maxLeveragePermitted: number;
    atrValue: number;
    swingInvalidationPrice: number | null;
    rejectionReasons: string[];
}

export interface OrionAiVisionDecision {
    shouldInvoke: boolean;
    status: OrionAiVisionStatus;
    cacheKey: string;
    reason: string;
    confidenceAdjustment: number;
    rawConflictDetected: boolean;
}

export interface OrionDecisionRecord {
    signal_id: string;
    user_id: string | null;
    exchange: OrionExchange;
    symbol: string;
    engine_id: typeof ORION_ENGINE_ID;
    engine_version: typeof ORION_ENGINE_VERSION;
    configuration_version: typeof ORION_CONFIG_VERSION;
    timeframe: OrionTimeframe;
    candle_timestamp: number;
    candle_closed: boolean;
    direction: OrionDirection;
    status: OrionSignalStatus;
    confidence_level: OrionConfidenceLevel;
    confidence_score: number;
    adaptive_threshold: number;
    market_regime: OrionMarketRegime;
    trend_lifecycle: OrionTrendLifecycleStage;
    selected_strategy: OrionStrategyMode;
    entry_timing_state: OrionEntryTimingState;
    reversal_risk_level: OrionReversalRiskLevel;
    evidence_breakdown: {
        items: OrionEvidenceItem[];
        supportingCount: number;
        conflictingCount: number;
        antiDoubleCountApplied: boolean;
        headlineSummary: string[];
    };
    mtf_matrix: Record<OrionTimeframe, {
        role: string;
        bias: OrionDirection;
        structure: string;
        summary: string;
        closed: boolean;
        stale: boolean;
    }>;
    annotations_json: OrionChartAnnotation[];
    entry_price: number | null;
    stop_loss: number | null;
    take_profit_levels: number[];
    net_risk_reward: number | null;
    estimated_fee_slippage_pct: number | null;
    invalidation_reason: string | null;
    status_transition_reason: string;
    ai_vision_status: OrionAiVisionStatus;
    is_shadow_mode: boolean;
    decision_timestamp: string;
    idempotency_key: string;
    previous_status: OrionSignalStatus | null;
}

export interface OrionShadowEvaluation {
    signal_id: string;
    exchange: OrionExchange;
    symbol: string;
    direction: "LONG" | "SHORT";
    hypothetical_entry: number;
    hypothetical_sl: number;
    hypothetical_tp1: number;
    hypothetical_tp2: number | null;
    hypothetical_tp3: number | null;
    outcome_status: "OPEN" | "TP1_HIT" | "TP2_HIT" | "TP3_HIT" | "SL_HIT" | "EXPIRED" | "INVALIDATED";
    max_favorable_excursion_pct: number;
    max_adverse_excursion_pct: number;
    net_pnl_pct_after_costs: number | null;
    was_late_entry: boolean;
    was_false_confirmation: boolean;
}

export interface OrionBacktestMetrics {
    exchange: OrionExchange;
    symbol: string;
    startCandleTs: number;
    endCandleTs: number;
    totalTrades: number;
    wins: number;
    losses: number;
    winRatePct: number;
    lossRatePct: number;
    grossProfitPct: number;
    netProfitPctAfterCosts: number;
    profitFactor: number;
    maxDrawdownPct: number;
    avgNetRr: number;
    expectancyR: number;
    lateEntryCount: number;
    stopLossCount: number;
    signalCount: number;
    feeRoundTripPct: number;
    slippageRoundTripPct: number;
    fundingCostAssumptionPct: number;
    calibrationBuckets: Array<{
        bucket: "LOW" | "MEDIUM" | "HIGH";
        trades: number;
        winRatePct: number;
    }>;
    lookaheadFreeVerified: boolean;
}
