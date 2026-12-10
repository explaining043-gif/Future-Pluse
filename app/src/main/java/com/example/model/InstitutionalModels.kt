package com.example.model

enum class StructureBreakType(val label: String) {
    BOS_BULLISH("Bullish BOS"),
    BOS_BEARISH("Bearish BOS"),
    CHOCH_BULLISH("Bullish CHoCH"),
    CHOCH_BEARISH("Bearish CHoCH"),
    NONE("None");

    val isBullish: Boolean get() = this == BOS_BULLISH || this == CHOCH_BULLISH
    val isBearish: Boolean get() = this == BOS_BEARISH || this == CHOCH_BEARISH
}

data class StructureBreakEvent(
    val type: StructureBreakType,
    val brokenLevel: Double,
    val barIndex: Int,
    val ageBars: Int,
    val closePrice: Double
)

enum class StructureConfirmationState(val label: String) {
    BULLISH_CONFIRMED("Bullish Confirmed"),
    BEARISH_CONFIRMED("Bearish Confirmed"),
    MIXED("Internal/External Conflict"),
    UNCONFIRMED("Unconfirmed")
}

data class MarketStructureAnalysis(
    val state: MarketStructureState,
    val lastEvent: StructureBreakEvent?,
    val latestBos: StructureBreakEvent?,
    val latestChoch: StructureBreakEvent?,
    val lastSwingHigh: Double?,
    val lastSwingLow: Double?,
    val swingHighCount: Int,
    val swingLowCount: Int,
    val details: List<String>,
    val externalState: MarketStructureState = state,
    val internalState: MarketStructureState = state,
    val externalLastEvent: StructureBreakEvent? = lastEvent,
    val internalLastEvent: StructureBreakEvent? = null,
    val structureConfirmation: StructureConfirmationState = StructureConfirmationState.UNCONFIRMED,
    val externalSwingHigh: Double? = lastSwingHigh,
    val externalSwingLow: Double? = lastSwingLow,
    val minDisplacementAtr: Double = 0.0
)

enum class LiquidityPoolType(val label: String) {
    BUY_SIDE_EQH("Buy-Side EQH"),
    SELL_SIDE_EQL("Sell-Side EQL"),
    SWING_BSL("Swing Buy-Side"),
    SWING_SSL("Swing Sell-Side"),
    PREV_DAY_HIGH("Prev Day High"),
    PREV_DAY_LOW("Prev Day Low"),
    PREV_SESSION_HIGH("Prev Session High"),
    PREV_SESSION_LOW("Prev Session Low")
}

data class LiquidityPool(
    val type: LiquidityPoolType,
    val price: Double,
    val touchCount: Int,
    val isSwept: Boolean,
    val sweepAgeBars: Int?,
    val sweepConfirmedByClose: Boolean
)

data class LiquiditySweepEvent(
    val poolType: LiquidityPoolType,
    val levelPrice: Double,
    val isBullishReclaim: Boolean,
    val sweepBarAge: Int,
    val wickDepthAtr: Double,
    val volumeRatio: Double,
    val confirmedByClose: Boolean
)

data class LiquidityAnalysis(
    val buySidePools: List<LiquidityPool>,
    val sellSidePools: List<LiquidityPool>,
    val equalHighs: List<LiquidityPool>,
    val equalLows: List<LiquidityPool>,
    val latestSweep: LiquiditySweepEvent?,
    val summary: String,
    val previousDayHigh: Double? = null,
    val previousDayLow: Double? = null,
    val previousSessionHigh: Double? = null,
    val previousSessionLow: Double? = null,
    val stopHuntDetected: Boolean = false,
    val reclaimConfirmed: Boolean = false
)

enum class ZoneDirection(val label: String) {
    BULLISH("Bullish"),
    BEARISH("Bearish")
}

enum class InstitutionalZoneKind(val label: String) {
    ORDER_BLOCK("Order Block"),
    DEMAND_ZONE("Demand Zone"),
    SUPPLY_ZONE("Supply Zone")
}

enum class DealingRangePosition(val label: String) {
    DISCOUNT("Discount"),
    EQUILIBRIUM("Equilibrium"),
    PREMIUM("Premium")
}

data class FairValueGap(
    val direction: ZoneDirection,
    val topPrice: Double,
    val bottomPrice: Double,
    val midpoint: Double,
    val ageBars: Int,
    val isMitigated: Boolean,
    val sizeAtr: Double
)

data class InstitutionalZone(
    val kind: InstitutionalZoneKind,
    val direction: ZoneDirection,
    val highPrice: Double,
    val lowPrice: Double,
    val midpoint: Double,
    val originAgeBars: Int,
    val touchCount: Int,
    val isMitigated: Boolean,
    val hasImpulseConfirmation: Boolean
)

data class PremiumDiscountAnalysis(
    val dealingHigh: Double,
    val dealingLow: Double,
    val equilibrium: Double,
    val rangePositionPct: Double,
    val zone: DealingRangePosition
)

data class SmartMoneyAnalysis(
    val activeFvgs: List<FairValueGap>,
    val activeOrderBlocks: List<InstitutionalZone>,
    val supplyZones: List<InstitutionalZone>,
    val demandZones: List<InstitutionalZone>,
    val premiumDiscount: PremiumDiscountAnalysis?,
    val alignedBullishConfluence: Boolean,
    val alignedBearishConfluence: Boolean,
    val summary: String
)

data class TimeframeInstitutionalSnapshot(
    val timeframe: Timeframe,
    val structureState: MarketStructureState,
    val lastStructureEvent: StructureBreakEvent?,
    val rangePosition: DealingRangePosition?,
    val nearestBsl: Double?,
    val nearestSsl: Double?,
    val latestSweepConfirmed: LiquiditySweepEvent?,
    val activeAlignedZones: Int
)

data class OrderBookLevel(
    val price: Double,
    val quantity: Double
)

data class OrderBookSnapshot(
    val symbol: String,
    val bids: List<OrderBookLevel>,
    val asks: List<OrderBookLevel>,
    val eventTimeMillis: Long,
    val receivedAtMillis: Long,
    val source: String = "REST"
)

data class ExecutedTrade(
    val price: Double,
    val quantity: Double,
    val quoteQty: Double,
    val timestampMillis: Long,
    val isBuyerMaker: Boolean
)

data class OpenInterestPoint(
    val symbol: String,
    val sumOpenInterest: Double,
    val sumOpenInterestValue: Double,
    val timestampMillis: Long
)

data class LongShortRatioPoint(
    val symbol: String,
    val longShortRatio: Double,
    val longAccount: Double,
    val shortAccount: Double,
    val timestampMillis: Long
)

enum class ModuleDirection(val label: String) {
    BULLISH("Bullish"),
    BEARISH("Bearish"),
    NEUTRAL("Neutral")
}

enum class ConfirmationStatus(val label: String) {
    CONFIRMED("Confirmed"),
    SUPPORTIVE("Supportive"),
    NEUTRAL("Neutral"),
    CONFLICTING("Conflicting"),
    REJECTED("Rejected"),
    UNAVAILABLE("Unavailable")
}

enum class ModuleDataQuality(val label: String) {
    VALID("Live/Valid"),
    PARTIAL("Partial"),
    STALE("Stale"),
    UNAVAILABLE("Unavailable")
}

data class ModuleConfirmation(
    val moduleId: String,
    val moduleName: String,
    val direction: ModuleDirection,
    val technicalScore: Int,
    val weight: Double,
    val confirmationStatus: ConfirmationStatus,
    val dataQuality: ModuleDataQuality,
    val explanation: String,
    val freshnessAgeMillis: Long? = null,
    val staleReason: String? = null
)

data class ConfirmationWeights(
    val marketStructureWeight: Double = 0.20,
    val liquidityWeight: Double = 0.16,
    val orderFlowWeight: Double = 0.14,
    val vwapWeight: Double = 0.16,
    val openInterestWeight: Double = 0.12,
    val technicalMomentumWeight: Double = 0.14,
    val mtfAlignmentWeight: Double = 0.08
)

data class OrderFlowAnalysis(
    val orderBookImbalance: Double?,
    val bidVolumeTopLevels: Double,
    val askVolumeTopLevels: Double,
    val bidDepthUsd: Double,
    val askDepthUsd: Double,
    val spreadPct: Double?,
    val restingLiquidityDeltaPct: Double?,
    val aggressiveBuyVolume: Double?,
    val aggressiveSellVolume: Double?,
    val executedDeltaRatio: Double?,
    val volumeAnomalyRatio: Double,
    val volumeAnomalyDetected: Boolean,
    val direction: ModuleDirection,
    val confirmationStatus: ConfirmationStatus,
    val dataQuality: ModuleDataQuality,
    val staleReason: String? = null,
    val restingVsExecutedNote: String = "Resting order book depth is distinct from executed aggressive market trades.",
    val explanation: String
)

data class VwapAnalysis(
    val sessionVwap: Double,
    val anchoredVwap: Double?,
    val anchoredLabel: String?,
    val upperBand1Sigma: Double,
    val lowerBand1Sigma: Double,
    val upperBand2Sigma: Double,
    val lowerBand2Sigma: Double,
    val sigmaDeviation: Double,
    val priceDistancePct: Double,
    val vwapSlopeUp: Boolean,
    val vwapSlopeDown: Boolean,
    val direction: ModuleDirection,
    val confirmationStatus: ConfirmationStatus,
    val dataQuality: ModuleDataQuality,
    val explanation: String
)

enum class PriceOiRegime(val label: String) {
    PRICE_UP_OI_UP("Price ↑ + OI ↑ (Expansion)"),
    PRICE_UP_OI_DOWN("Price ↑ + OI ↓ (Short Covering / Unwind)"),
    PRICE_DOWN_OI_UP("Price ↓ + OI ↑ (Short Build / Press)"),
    PRICE_DOWN_OI_DOWN("Price ↓ + OI ↓ (Long Unwind / Deleveraging)"),
    NEUTRAL_RANGE("Flat Price / OI Range"),
    UNAVAILABLE("OI History Unavailable")
}

data class OpenInterestAnalysis(
    val latestOpenInterest: Double?,
    val oiChangePct: Double?,
    val regime: PriceOiRegime,
    val fundingRate: Double?,
    val longShortAccountRatio: Double?,
    val longAccountPct: Double?,
    val shortAccountPct: Double?,
    val futuresVolumeRatio: Double,
    val direction: ModuleDirection,
    val confirmationStatus: ConfirmationStatus,
    val dataQuality: ModuleDataQuality,
    val nonAssumptionCaveat: String = "Price+OI reflects net contract change only; liquidation triggers or intent are not assumed.",
    val explanation: String
)

enum class FibSwingDirection(val label: String) {
    BULLISH("Bullish Upswing"),
    BEARISH("Bearish Downswing"),
    NONE("Unavailable")
}

enum class FibLevelKind(val label: String) {
    RETRACEMENT("Retracement"),
    GOLDEN_POCKET("Golden Pocket"),
    EXTENSION("Extension")
}

enum class FibPriceInteraction(val label: String) {
    APPROACHING("Approaching"),
    TOUCHING("Touching"),
    REJECTING("Rejecting"),
    NONE("Neutral")
}

data class FibLevel(
    val ratio: Double,
    val label: String,
    val kind: FibLevelKind,
    val price: Double,
    val distancePct: Double,
    val distanceAtr: Double,
    val interaction: FibPriceInteraction,
    val confluenceNotes: List<String> = emptyList()
)

data class FibGoldenPocket(
    val lowerPrice: Double,
    val upperPrice: Double,
    val midpoint: Double,
    val distancePct: Double,
    val distanceAtr: Double,
    val isPriceInside: Boolean,
    val interaction: FibPriceInteraction,
    val confluenceNotes: List<String> = emptyList()
)

data class FibConfluenceZone(
    val fibLabel: String,
    val fibPrice: Double,
    val confluenceWith: String,
    val zonePrice: Double,
    val spreadAtr: Double,
    val interaction: FibPriceInteraction
)

data class FibonacciAnalysis(
    val timeframe: Timeframe,
    val direction: FibSwingDirection,
    val swingHighPrice: Double?,
    val swingLowPrice: Double?,
    val swingHighIndex: Int?,
    val swingLowIndex: Int?,
    val swingHighTimestampMillis: Long?,
    val swingLowTimestampMillis: Long?,
    val anchorConfirmedAtIndex: Int?,
    val evaluatedPrice: Double?,
    val retracementLevels: List<FibLevel>,
    val goldenPocket: FibGoldenPocket?,
    val extensionLevels: List<FibLevel>,
    val nearestLevel: FibLevel?,
    val activeInteraction: FibPriceInteraction,
    val activeInteractionLevel: String?,
    val confluenceZones: List<FibConfluenceZone>,
    val dataQuality: ModuleDataQuality,
    val summary: String
)

enum class FailedBreakoutType(val label: String) {
    FAILED_RESISTANCE_BREAKOUT("Failed Resistance Breakout"),
    FAILED_SUPPORT_BREAKDOWN("Failed Support Breakdown"),
    BULL_TRAP("Bull Trap"),
    BEAR_TRAP("Bear Trap"),
    NONE("None")
}

enum class FailedBreakoutDirection(val label: String) {
    BEARISH_FAILURE("Bearish (Upside Breakout Failed)"),
    BULLISH_FAILURE("Bullish (Downside Breakdown Failed)"),
    NONE("None")
}

data class FailedBreakoutEvent(
    val eventKey: String,
    val type: FailedBreakoutType,
    val direction: FailedBreakoutDirection,
    val levelPrice: Double,
    val levelSource: String,
    val confirmationStatus: ConfirmationStatus,
    val detectionTimestampMillis: Long,
    val breakoutBarIndex: Int,
    val failureBarIndex: Int,
    val ageBars: Int,
    val breakoutExtremePrice: Double,
    val breakoutClosePrice: Double,
    val failureClosePrice: Double,
    val wickRejectionRatio: Double,
    val pierceAtr: Double,
    val volumeRatio: Double?,
    val volumeDataAvailable: Boolean,
    val corroboratedByLiquiditySweep: Boolean,
    val closedBackInside: Boolean,
    val isBullTrap: Boolean,
    val isBearTrap: Boolean,
    val reason: String
) {
    val isResistanceBreakoutFailure: Boolean
        get() = direction == FailedBreakoutDirection.BEARISH_FAILURE
    val isSupportBreakdownFailure: Boolean
        get() = direction == FailedBreakoutDirection.BULLISH_FAILURE
}

data class FailedBreakoutAnalysis(
    val timeframe: Timeframe,
    val latestEvent: FailedBreakoutEvent?,
    val recentEvents: List<FailedBreakoutEvent>,
    val hasActiveBullTrap: Boolean,
    val hasActiveBearTrap: Boolean,
    val dataQuality: ModuleDataQuality,
    val summary: String
)

data class TechnicalAnalysisExplanation(
    val headline: String,
    val tradeVerdictReason: String,
    val marketStructureSummary: String,
    val liquiditySummary: String,
    val orderFlowSummary: String,
    val vwapSummary: String,
    val openInterestSummary: String,
    val confirmationSummary: String,
    val conflictWarnings: List<String> = emptyList()
)

data class InstitutionalAnalysisBundle(
    val entryStructure: MarketStructureAnalysis,
    val liquidity: LiquidityAnalysis,
    val smc: SmartMoneyAnalysis,
    val mtfSnapshots: Map<Timeframe, TimeframeInstitutionalSnapshot>,
    val orderFlow: OrderFlowAnalysis? = null,
    val vwap: VwapAnalysis? = null,
    val openInterest: OpenInterestAnalysis? = null,
    val moduleConfirmations: List<ModuleConfirmation> = emptyList(),
    val weightedConfirmationScore: Int = 0,
    val signalQualityFilterPassed: Boolean = true,
    val explanation: TechnicalAnalysisExplanation? = null,
    val fibonacci: FibonacciAnalysis? = null,
    val failedBreakout: FailedBreakoutAnalysis? = null,
    val smartEntryTiming: SmartEntryTimingAnalysis? = null,
    val trendReversal: TrendReversalAnalysis? = null,
    val elliottWave: ElliottWaveAnalysis? = null
)
