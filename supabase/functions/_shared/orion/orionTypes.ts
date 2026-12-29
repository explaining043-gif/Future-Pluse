/**
 * ORION Next-Generation Adaptive AI Trading Engine — Core Domain Types.
 * Strictly isolated from ATLAS (zero imports from ATLAS decision engines).
 * Supports ONLY the 4 canonical ORION timeframes: 1D, 4H, 1H, 15m.
 */
import type { Candle } from "../indicators.ts";

export const ORION_ENGINE_ID = "ORION" as const;
export const ORION_ENGINE_VERSION = "orion-1.2.0" as const;
export const ORION_CONFIG_VERSION = "orion-cfg-1.2.0" as const;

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
    | "TREND_FORMATION"
    | "EARLY_TREND"
    | "DEVELOPING_TREND"
    | "MATURE_TREND"
    | "TREND_EXHAUSTION"
    | "REVERSAL_TRANSITION"
    | "CONFIRMED_REVERSAL"
    | "EXHAUSTING_TREND"; // legacy alias kept in union for backwards-compatible deserialization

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

export type OrionRejectionCode =
    | "LOW_TRADING_VOLUME"
    | "INSUFFICIENT_LIQUIDITY"
    | "EXCESSIVE_SPREAD"
    | "ABNORMAL_VOLUME"
    | "TREND_TOO_MATURE"
    | "TREND_EXHAUSTION"
    | "REVERSAL_RISK_HIGH"
    | "OPPOSITE_STRUCTURE_CONFIRMED"
    | "ENTRY_TOO_EXTENDED"
    | "PULLBACK_REQUIRED"
    | "INSUFFICIENT_REMAINING_MOVE"
    | "INVALID_STOP_LOSS"
    | "INSUFFICIENT_NET_RR"
    | "MARKET_DATA_UNRELIABLE"
    | "MTF_CONFLICT"
    | "UNCLOSED_CANDLE"
    | "GEMINI_VETO"
    | "DATA_PENDING";

export type OrionAiVisionStatus =
    | "NOT_NEEDED"
    | "CACHED"
    | "VERIFIED"
    | "UNCERTAIN"
    | "CONFLICT"
    | "SKIPPED_BUDGET";

export interface OrionOrderBookSnapshot {
    exchange: OrionExchange;
    symbol: string;
    bidDepthUsd: number;
    askDepthUsd: number;
    totalTopDepthUsd: number;
    spreadBps: number | null;
    bidAskImbalance: number; // -1..+1
    liquidityConcentrationTop3Pct: number;
    depthQuality: "DEEP" | "ADEQUATE" | "THIN" | "UNAVAILABLE";
    spoofingRiskNote: string;
}

export interface OrionLiquidityVolumeReport {
    exchange: OrionExchange;
    symbol: string;
    relativeVolume20: number;
    volumeAccelerationRatio: number;
    volumeState: "EXPANSION" | "CONTRACTION" | "NORMAL" | "ABNORMAL_SPIKE";
    isAbnormalSpike: boolean;
    buyingPressurePct: number;
    sellingPressurePct: number;
    aggressiveDeltaRatio: number; // -1..+1
    volumeDivergence: "BULLISH" | "BEARISH" | "NONE";
    volumeSupports:
        | "BULLISH_CONTINUATION"
        | "BEARISH_CONTINUATION"
        | "ACCUMULATION"
        | "DISTRIBUTION"
        | "EXHAUSTION"
        | "POTENTIAL_REVERSAL"
        | "NEUTRAL";
    liquidityScore: number; // 0..100
    volumeScore: number; // 0..100
    orderBook: OrionOrderBookSnapshot;
    summary: string;
}

export interface OrionOiFundingReport {
    exchange: OrionExchange;
    symbol: string;
    openInterestUsd: number | null;
    oiChangePct: number | null;
    priceChangePct: number;
    fundingRate8h: number;
    oiPriceRegime:
        | "PRICE_UP_OI_UP"
        | "PRICE_UP_OI_DOWN"
        | "PRICE_DOWN_OI_UP"
        | "PRICE_DOWN_OI_DOWN"
        | "FLAT_OR_UNAVAILABLE";
    crowdingState: "LONG_CROWDED_FLUSH_RISK" | "SHORT_CROWDED_SQUEEZE_RISK" | "BALANCED";
    participationNote: string;
    supportingForLong: boolean;
    supportingForShort: boolean;
    score: number; // 0..100
}

export interface OrionMarketOpportunityScore {
    totalScore: number; // 0..100
    vetoedByCriticalSafety: boolean;
    vetoReasons: OrionRejectionCode[];
    dimensions: {
        liquidityQuality: number;
        trendLifecycle: number;
        trendStrength: number;
        entryLocation: number;
        remainingMoveOpportunity: number;
        reversalSafety: number; // 100 = lowest opposing reversal risk
        volumeStrength: number;
        mtfAlignment: number;
        netRiskRewardQuality: number;
    };
    explanation: string;
}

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
    quoteVolume24h?: number | null;
    spreadBps?: number | null;
    openInterestUsd?: number | null;
    orderBookDepthUsd?: number | null;
    relativeVolume?: number | null;
    liquidityRank?: number | null;
    liquidityScore?: number | null;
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
    orderBook?: OrionOrderBookSnapshot | null;
    openInterestHistoryUsd?: number[] | null;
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

export interface OrionExhaustionSignals {
    longExhaustionScore: number; // 0..100 (risk that an uptrend is exhausted)
    shortExhaustionScore: number; // 0..100 (risk that a downtrend is exhausted)
    activeDirectionExhaustionScore: number; // 0..100 for current trend bias
    rsiDivergence: "BULLISH" | "BEARISH" | "NONE";
    macdHistDivergence: "BULLISH" | "BEARISH" | "NONE";
    momentumDecelerating: boolean;
    volumeClimaxExhaustion: boolean;
    volumeContractingOnExtreme: boolean;
    failedExtremeAttempt: "FAILED_BREAKOUT" | "FAILED_BREAKDOWN" | "NONE";
    liquiditySweepAgainstTrend: boolean;
    repeatedSrRejections: number;
    pressureDeltaBias: "BUYING_ABSORPTION" | "SELLING_ABSORPTION" | "BALANCED";
    oiCrowdingSignal: "LONG_FLUSH_RISK" | "SHORT_SQUEEZE_RISK" | "NEUTRAL";
    triggerReasons: string[];
}

export interface OrionLifecycleAssessment {
    stage: OrionTrendLifecycleStage;
    extensionAtr: number;
    extensionFromVwapAtr: number;
    moveConsumedPct: number;
    impulseDisplacementAtr: number;
    swingLegsCount: number;
    momentumSlope: number;
    hasExhaustionDivergence: boolean;
    hasStructuralShift: boolean;
    exhaustion: OrionExhaustionSignals;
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

export interface OrionEntryLocationAssessment {
    state: OrionEntryTimingState;
    score: number; // 0..100
    blocksConfirmed: boolean;
    requiresPullback: boolean;
    reason: string;
    rejectionCodes: OrionRejectionCode[];
    vwapPrice: number;
    distanceFromVwapAtr: number;
    distanceFromEma20Atr: number;
    fibRetracementRatio: number | null;
    inGoldenPullbackZone: boolean;
    atLiquidityOrZone: boolean;
    opposingBarrierPrice: number | null;
    remainingMovePct: number | null;
    remainingMoveAtr: number | null;
    remainingMoveScore: number; // 0..100
}

export interface OrionProbabilityBreakdown {
    continuationProbability: number; // 0..100
    exhaustionProbability: number; // 0..100
    reversalProbability: number; // 0..100
    entryQualityScore: number; // 0..100
    remainingMoveScore: number; // 0..100
}

export interface OrionCandidateDiagnostic {
    exchange: OrionExchange;
    symbol: string;
    liquidityRank: number | null;
    quoteVolume24h: number | null;
    spreadBps: number | null;
    trendDirection: OrionDirection;
    lifecycleStage: OrionTrendLifecycleStage;
    exhaustionScore: number;
    reversalRiskLevel: OrionReversalRiskLevel;
    entryQualityScore: number;
    remainingMoveAtr: number | null;
    netRiskReward: number | null;
    passedAllGates: boolean;
    rejectionCodes: OrionRejectionCode[];
    summary: string;
}

export interface OrionRiskPlan {
    passed: boolean;
    entryPrice: number;
    stopLoss: number;
    takeProfitLevels: number[];
    grossRiskReward: number;
    netRiskReward: number;
    slDistancePct: number;
    slAtrMultiple: number;
    slIntegrityValid: boolean;
    estimatedRoundTripCostPct: number;
    fundingAdjustmentPct: number;
    maxLeveragePermitted: number;
    atrValue: number;
    swingInvalidationPrice: number | null;
    opposingBarrierPrice: number | null;
    roomToBarrierR: number | null;
    rejectionCodes: OrionRejectionCode[];
    rejectionReasons: string[];
}

export interface OrionAiVisionDecision {
    shouldInvoke: boolean;
    status: OrionAiVisionStatus;
    cacheKey: string;
    reason: string;
    confidenceAdjustment: number;
    rawConflictDetected: boolean;
    geminiDecision?: "LONG" | "SHORT" | "WAIT" | "REJECT" | null;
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
        probabilities?: OrionProbabilityBreakdown;
        exhaustion?: OrionExhaustionSignals;
        liquidityVolume?: OrionLiquidityVolumeReport;
        oiFunding?: OrionOiFundingReport;
        opportunityScore?: OrionMarketOpportunityScore;
        diagnostic?: OrionCandidateDiagnostic;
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

export interface OrionBacktestSliceStats {
    trades: number;
    wins: number;
    losses: number;
    winRatePct: number;
    slHitRatePct: number;
    tp1HitRatePct: number;
    tp2HitRatePct: number;
    tp3HitRatePct: number;
    netProfitPctAfterCosts: number;
    profitFactor: number;
    maxDrawdownPct: number;
    expectancyR: number;
    avgMaePct: number;
    avgMfePct: number;
    lateEntryCount: number;
    lateEntryFreqPct: number;
}

export interface OrionPerformanceDiagnosticsReport {
    totalDecisionsEvaluated: number;
    confirmedSignalsCount: number;
    rejectedSignalsCount: number;
    waitSignalsCount: number;
    byRegime: Record<string, { trades: number; wins: number; slHits: number; avgNetPnlPct: number }>;
    byEntryTiming: Record<string, { trades: number; wins: number; slHits: number; avgNetPnlPct: number }>;
    longVsShort: {
        long: { trades: number; winRatePct: number; slHitRatePct: number };
        short: { trades: number; winRatePct: number; slHitRatePct: number };
    };
    slAssociatedExhaustionAvg: number;
    winAssociatedExhaustionAvg: number;
    underperformingCoins: Array<{ exchange: OrionExchange; symbol: string; trades: number; slHits: number; netPnlPct: number }>;
    topRejectionReasons: Array<{ code: string; count: number }>;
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
    avgMaePct?: number;
    avgMfePct?: number;
    slHitRatePct?: number;
    tp1HitRatePct?: number;
    tp2HitRatePct?: number;
    tp3HitRatePct?: number;
    lateEntryFreqPct?: number;
    exhaustionRejectionsCount?: number;
    exhaustionRejectionAccuracyPct?: number;
    reversalSignalsCount?: number;
    reversalAccuracyPct?: number;
    missedOpportunityRatePct?: number;
    pullbackEntryPerformance?: OrionBacktestSliceStats;
    performanceByRegime?: Record<string, OrionBacktestSliceStats>;
    directionBreakdown?: {
        long: OrionBacktestSliceStats;
        short: OrionBacktestSliceStats;
    };
    splitMetrics?: {
        train: OrionBacktestSliceStats;
        validation: OrionBacktestSliceStats;
        test: OrionBacktestSliceStats;
    };
    baselineComparison?: {
        baselineTrades: number;
        baselineWinRatePct: number;
        baselineSlHitRatePct: number;
        baselineNetProfitPct: number;
        baselineProfitFactor: number;
        baselineMaxDrawdownPct: number;
        baselineLateEntryCount: number;
        baselineLateEntryFreqPct: number;
        winRateDeltaPct: number;
        slHitRateReductionPct: number;
        lateEntryReductionPct: number;
        netProfitDeltaPct: number;
    };
}
