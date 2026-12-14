import type { AdxPoint, Candle } from "./indicators.ts";
import {
    contextualPermissionsFor,
    MarketRegime8,
    StrategyPermission,
    type MarketRegimeReport
} from "./regime.ts";
import type { MarketStructureAnalysis } from "./structure.ts";
import { BreakoutDirection, SrReactionType, type PriceActionSetup } from "./priceAction.ts";
import { CandlestickDirection, CandlestickPatternState } from "./patterns.ts";
import type { LiquidityAnalysis, ZoneLiquidityReport } from "./zones.ts";
import type { FailedBreakoutAnalysis } from "./failedBreakout.ts";
import type { FibonacciAnalysis } from "./fibonacci.ts";
import type { VwapAnalysis } from "./vwap.ts";
import type { OrderFlowAnalysis } from "./orderFlow.ts";
import type { OpenInterestAnalysis } from "./openInterest.ts";
import type { NetTradePlan } from "./risk.ts";
import type { StructuralObstacleAssessment } from "./obstacles.ts";
import { SmartEntryTimingState, type SmartEntryTimingAnalysis } from "./smartEntry.ts";
import type { TrendReversalAnalysis } from "./reversal.ts";
import { EntryTriggerType, type FinalSignalOutcome } from "./scoring.ts";
import {
    ADAPTIVE_STRATEGY_META,
    AdaptiveStrategyType,
    DirectionalBias,
    ReversalProgressionState,
    SignalBlockCategory,
    TrendLifecycleStage,
    type AdaptiveDecisionReport,
    type AdaptivePreTimingResult,
    type EvaluatedStrategyCandidate,
    type SignalBlockReason,
    type StrategyCandidateReport,
    type TrendLifecycleReport
} from "./adaptiveModels.ts";
import { evaluateAdaptiveMtf, type MtfStatusLite } from "./adaptiveMtf.ts";
import { scoreDynamicWeights, type MomentumVolumeSnapshot } from "./dynamicWeighting.ts";
import { analyzeTrendLifecycle, type PreviousReversalStateRecord } from "./trendLifecycle.ts";
import type { HistoricalIntelligenceReport } from "./historicalIntelligenceModels.ts";

function isBullish(b: string): boolean {
    return b === "BULLISH" || b === "STRONG_BULLISH";
}

function isBearish(b: string): boolean {
    return b === "BEARISH" || b === "STRONG_BEARISH";
}

function determineCandidateSpecs(params: {
    regimeReport: MarketRegimeReport;
    lifecycleReport: TrendLifecycleReport;
    momentumReport: MomentumVolumeSnapshot;
    entryPa: PriceActionSetup;
    zoneReport: ZoneLiquidityReport;
    liquidity: LiquidityAnalysis;
    failedBreakout: FailedBreakoutAnalysis | null;
    statusesByTimeframe: Record<string, MtfStatusLite | undefined>;
    mainTrendTimeframe?: string | null;
}): Array<[AdaptiveStrategyType, boolean, boolean]> {
    const {
        regimeReport,
        lifecycleReport,
        momentumReport,
        entryPa,
        zoneReport,
        liquidity,
        failedBreakout,
        statusesByTimeframe,
        mainTrendTimeframe = null
    } = params;

    const specs: Array<[AdaptiveStrategyType, boolean, boolean]> = [];
    const regime = regimeReport.regime;
    const mainStatus =
        (mainTrendTimeframe ? statusesByTimeframe[mainTrendTimeframe] : undefined) ??
        statusesByTimeframe["4h"] ??
        statusesByTimeframe["1h"];
    const mainBiasBull = mainStatus ? isBullish(mainStatus.trendBias) : false;
    const mainBiasBear = mainStatus ? isBearish(mainStatus.trendBias) : false;

    const divLower = momentumReport.rsiDivergence.toLowerCase();
    const bullRevEvidence =
        lifecycleReport.reversalDirection === "BULLISH_REVERSAL" ||
        (entryPa.candlePatternDirection === CandlestickDirection.BULLISH &&
            entryPa.candlePatternState === CandlestickPatternState.CONFIRMED_PATTERN) ||
        liquidity.latestSweep?.isBullishReclaim === true ||
        failedBreakout?.hasActiveBearTrap === true ||
        divLower.includes("bull");
    const bearRevEvidence =
        lifecycleReport.reversalDirection === "BEARISH_REVERSAL" ||
        (entryPa.candlePatternDirection === CandlestickDirection.BEARISH &&
            entryPa.candlePatternState === CandlestickPatternState.CONFIRMED_PATTERN) ||
        (liquidity.latestSweep !== null && !liquidity.latestSweep.isBullishReclaim) ||
        failedBreakout?.hasActiveBullTrap === true ||
        divLower.includes("bear");

    const reversalContextActive =
        lifecycleReport.stage === TrendLifecycleStage.TREND_EXHAUSTION ||
        lifecycleReport.stage === TrendLifecycleStage.EXHAUSTED_TREND ||
        lifecycleReport.stage === TrendLifecycleStage.REVERSAL_CONFIRMED ||
        lifecycleReport.stage === TrendLifecycleStage.REVERSAL_NEW_TREND ||
        lifecycleReport.reversalState === ReversalProgressionState.DEVELOPING_REVERSAL ||
        lifecycleReport.reversalState === ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL ||
        lifecycleReport.reversalState === ReversalProgressionState.NEW_TREND_ESTABLISHED ||
        regime === MarketRegime8.TREND_TRANSITION;

    if (regime === MarketRegime8.STRONG_BULLISH_TREND) {
        specs.push([AdaptiveStrategyType.BULLISH_TREND_FOLLOWING, false, !lifecycleReport.blocksNewContinuation]);
        if (reversalContextActive || bearRevEvidence) {
            specs.push([AdaptiveStrategyType.BEARISH_REVERSAL, true, reversalContextActive || bearRevEvidence]);
        }
    } else if (regime === MarketRegime8.STRONG_BEARISH_TREND) {
        specs.push([AdaptiveStrategyType.BEARISH_TREND_FOLLOWING, true, !lifecycleReport.blocksNewContinuation]);
        if (reversalContextActive || bullRevEvidence) {
            specs.push([AdaptiveStrategyType.BULLISH_REVERSAL, false, reversalContextActive || bullRevEvidence]);
        }
    } else if (regime === MarketRegime8.WEAK_TREND) {
        const preferBull = mainBiasBull ? true : mainBiasBear ? false : regimeReport.directionalBias !== "BEARISH";
        specs.push([
            preferBull ? AdaptiveStrategyType.BULLISH_TREND_FOLLOWING : AdaptiveStrategyType.BEARISH_TREND_FOLLOWING,
            !preferBull,
            true
        ]);
        if (bullRevEvidence || lifecycleReport.dominantTrendBias === DirectionalBias.BEARISH) {
            specs.push([AdaptiveStrategyType.BULLISH_REVERSAL, false, reversalContextActive || bullRevEvidence]);
        }
        if (bearRevEvidence || lifecycleReport.dominantTrendBias === DirectionalBias.BULLISH) {
            specs.push([AdaptiveStrategyType.BEARISH_REVERSAL, true, reversalContextActive || bearRevEvidence]);
        }
    } else if (regime === MarketRegime8.TREND_TRANSITION) {
        const preferBull = mainBiasBull ? true : mainBiasBear ? false : momentumReport.macdHist >= 0;
        specs.push([
            preferBull ? AdaptiveStrategyType.BULLISH_TREND_FOLLOWING : AdaptiveStrategyType.BEARISH_TREND_FOLLOWING,
            !preferBull,
            !lifecycleReport.blocksNewContinuation
        ]);
        if (bullRevEvidence || momentumReport.macdHist >= 0 || entryPa.confirmedBreakout === BreakoutDirection.BULLISH) {
            specs.push([AdaptiveStrategyType.BULLISH_REVERSAL, false, true]);
        }
        if (bearRevEvidence || momentumReport.macdHist < 0 || entryPa.confirmedBreakout === BreakoutDirection.BEARISH) {
            specs.push([AdaptiveStrategyType.BEARISH_REVERSAL, true, true]);
        }
    } else if (regime === MarketRegime8.RANGE_BOUND) {
        const distSup = zoneReport.nearestSupportZone?.distanceAtr ?? 99.0;
        const distRes = zoneReport.nearestResistanceZone?.distanceAtr ?? 99.0;
        const preferShort = distRes < distSup || entryPa.srReaction === SrReactionType.RESISTANCE_REJECTION;
        specs.push([AdaptiveStrategyType.RANGE_MARKET, preferShort, true]);
        specs.push([AdaptiveStrategyType.RANGE_MARKET, !preferShort, true]);
        if (bullRevEvidence) specs.push([AdaptiveStrategyType.BULLISH_REVERSAL, false, true]);
        if (bearRevEvidence) specs.push([AdaptiveStrategyType.BEARISH_REVERSAL, true, true]);
    } else if (regime === MarketRegime8.VOLATILITY_COMPRESSION) {
        const bullBo =
            entryPa.confirmedBreakout === BreakoutDirection.BULLISH ||
            entryPa.breakoutRetest === BreakoutDirection.BULLISH ||
            (momentumReport.macdHist >= 0 && momentumReport.rsi14 >= 50);
        specs.push([AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT, !bullBo, true]);
        specs.push([AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT, bullBo, true]);
    } else if (regime === MarketRegime8.HIGH_VOLATILITY) {
        const preferBear =
            bullRevEvidence && !bearRevEvidence
                ? false
                : bearRevEvidence && !bullRevEvidence
                ? true
                : momentumReport.ema20 < momentumReport.ema50;
        specs.push([AdaptiveStrategyType.HIGH_VOLATILITY, preferBear, true]);
        if (bullRevEvidence) specs.push([AdaptiveStrategyType.BULLISH_REVERSAL, false, true]);
        if (bearRevEvidence) specs.push([AdaptiveStrategyType.BEARISH_REVERSAL, true, true]);
    } else {
        specs.push([AdaptiveStrategyType.BULLISH_TREND_FOLLOWING, false, false]);
    }

    const seen = new Set<string>();
    return specs.filter(([st, sh]) => {
        const k = `${st}:${sh}`;
        if (seen.has(k)) return false;
        seen.add(k);
        return true;
    });
}

function requiredPermissionFor(strategy: AdaptiveStrategyType): StrategyPermission {
    switch (strategy) {
        case AdaptiveStrategyType.BULLISH_TREND_FOLLOWING:
        case AdaptiveStrategyType.BEARISH_TREND_FOLLOWING:
        case AdaptiveStrategyType.HIGH_VOLATILITY:
            return StrategyPermission.TREND_FOLLOWING_PULLBACK;
        case AdaptiveStrategyType.BULLISH_REVERSAL:
        case AdaptiveStrategyType.BEARISH_REVERSAL:
            return StrategyPermission.REVERSAL_CHOCH_SWEEP;
        case AdaptiveStrategyType.RANGE_MARKET:
            return StrategyPermission.MEAN_REVERSION_SR;
        case AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT:
            return StrategyPermission.BREAKOUT_CONTINUATION;
    }
}

export function selectStrategyAndAssess(params: {
    entryTimeframe: string;
    orderedTimeframes: string[];
    closedEntryCandles: Candle[];
    ema20: (number | null)[];
    ema50: (number | null)[];
    atr14: (number | null)[];
    rsi14: (number | null)[];
    macdHist: (number | null)[];
    volumeSma20: (number | null)[];
    adxSeries: (AdxPoint | null)[] | null;
    evalIndex?: number;
    statusesByTimeframe: Record<string, MtfStatusLite | undefined>;
    structuresByTimeframe: Record<string, MarketStructureAnalysis | undefined>;
    liquidityByTimeframe: Record<string, LiquidityAnalysis | undefined>;
    regimeReport: MarketRegimeReport;
    entryStructure: MarketStructureAnalysis;
    entryLiquidity: LiquidityAnalysis;
    entryPa: PriceActionSetup;
    momentumReport: MomentumVolumeSnapshot;
    zoneReport: ZoneLiquidityReport;
    failedBreakout: FailedBreakoutAnalysis | null;
    fibonacci: FibonacciAnalysis | null;
    vwap: VwapAnalysis | null;
    orderFlow: OrderFlowAnalysis | null;
    openInterest: OpenInterestAnalysis | null;
    preTrendReversal: TrendReversalAnalysis | null;
    rsiDivergence: number;
    previousReversalState?: PreviousReversalStateRecord | null;
    triggerResolver: (candidateIsShort: boolean) => { triggerType: EntryTriggerType; detail: string };
    mainTrendTimeframe?: string | null;
    confirmTimeframe?: string | null;
    exhaustedTimeframes?: Set<string>;
    historicalReport?: HistoricalIntelligenceReport | null;
}): AdaptivePreTimingResult {
    const evalIndex = params.evalIndex ?? params.closedEntryCandles.length - 1;

    const lifecycleReport = analyzeTrendLifecycle({
        closedCandles: params.closedEntryCandles,
        ema20: params.ema20,
        ema50: params.ema50,
        atr14: params.atr14,
        rsi14: params.rsi14,
        macdHist: params.macdHist,
        volumeSma20: params.volumeSma20,
        adxSeries: params.adxSeries,
        regimeReport: params.regimeReport,
        marketStructure: params.entryStructure,
        liquidity: params.entryLiquidity,
        failedBreakout: params.failedBreakout,
        trendReversal: params.preTrendReversal,
        rsiDivergence: params.rsiDivergence,
        previousReversalState: params.previousReversalState ?? null,
        evalIndex
    });

    const contextualPermissions = contextualPermissionsFor(
        params.regimeReport.regime,
        lifecycleReport.stage,
        lifecycleReport.reversalState
    );
    const contextualRegimeReport: MarketRegimeReport = {
        ...params.regimeReport,
        contextualStrategies: contextualPermissions
    };

    const candidateSpecs = determineCandidateSpecs({
        regimeReport: contextualRegimeReport,
        lifecycleReport,
        momentumReport: params.momentumReport,
        entryPa: params.entryPa,
        zoneReport: params.zoneReport,
        liquidity: params.entryLiquidity,
        failedBreakout: params.failedBreakout,
        statusesByTimeframe: params.statusesByTimeframe,
        mainTrendTimeframe: params.mainTrendTimeframe
    });

    const evaluated: EvaluatedStrategyCandidate[] = candidateSpecs.map(([strategy, isShort, eligible]) => {
        const { triggerType } = params.triggerResolver(isShort);
        const triggerReady = triggerType !== EntryTriggerType.NONE;
        const mtfAssessment = evaluateAdaptiveMtf({
            strategy,
            candidateIsShort: isShort,
            entryTimeframe: params.entryTimeframe,
            orderedTimeframes: params.orderedTimeframes,
            statusesByTimeframe: params.statusesByTimeframe,
            structuresByTimeframe: params.structuresByTimeframe,
            liquidityByTimeframe: params.liquidityByTimeframe,
            lifecycleReport,
            hasEntryTrigger: triggerReady,
            mainTrendTimeframe: params.mainTrendTimeframe,
            confirmTimeframe: params.confirmTimeframe,
            exhaustedTimeframes: params.exhaustedTimeframes
        });
        const weightProfile = scoreDynamicWeights({
            strategy,
            candidateIsShort: isShort,
            regimeReport: contextualRegimeReport,
            lifecycleReport,
            mtfAssessment,
            momentumReport: params.momentumReport,
            structure: params.entryStructure,
            priceAction: params.entryPa,
            zoneReport: params.zoneReport,
            liquidity: params.entryLiquidity,
            failedBreakout: params.failedBreakout,
            fibonacci: params.fibonacci,
            vwap: params.vwap,
            orderFlow: params.orderFlow,
            openInterest: params.openInterest,
            smartEntryTiming: null,
            triggerType,
            historicalReport: params.historicalReport ?? null
        });

        const blocks: SignalBlockReason[] = [];
        const meta = ADAPTIVE_STRATEGY_META[strategy];
        if (!eligible) {
            blocks.push({
                code: "STRATEGY_REGIME_MISMATCH",
                category: SignalBlockCategory.STRATEGY_CONFIRMATION_GATE,
                message: `${meta.label} is not permitted in ${contextualRegimeReport.regime} (${lifecycleReport.stage}).`
            });
        }
        if (mtfAssessment.conflictBlocksStrategy) {
            blocks.push({
                code: "ADAPTIVE_MTF_CONFLICT",
                category: SignalBlockCategory.STRATEGY_CONFIRMATION_GATE,
                message: mtfAssessment.explanation
            });
        }
        if (
            (strategy === AdaptiveStrategyType.BULLISH_TREND_FOLLOWING ||
                strategy === AdaptiveStrategyType.BEARISH_TREND_FOLLOWING) &&
            lifecycleReport.blocksNewContinuation
        ) {
            blocks.push({
                code: "EXHAUSTED_CONTINUATION_BLOCKED",
                category: SignalBlockCategory.QUALITY_CONTROL,
                message: `Trend lifecycle is ${lifecycleReport.stage}; fresh trend continuation blocked without structural reset.`
            });
        }
        if (strategy === AdaptiveStrategyType.RANGE_MARKET) {
            const nearZone = !isShort ? params.zoneReport.nearestSupportZone : params.zoneReport.nearestResistanceZone;
            const midRange = !nearZone || nearZone.distanceAtr > 1.8;
            if (midRange && params.entryPa.srReaction === SrReactionType.NONE) {
                blocks.push({
                    code: "MID_RANGE_NO_EDGE",
                    category: SignalBlockCategory.QUALITY_CONTROL,
                    message: "Price is near middle of range without boundary S&R reaction or liquidity sweep."
                });
            }
        }

        const requiredPerm = requiredPermissionFor(strategy);
        if (strategy !== AdaptiveStrategyType.HIGH_VOLATILITY && !contextualPermissions.includes(requiredPerm)) {
            blocks.push({
                code: "CONTEXTUAL_PERMISSION_DENIED",
                category: SignalBlockCategory.STRATEGY_CONFIRMATION_GATE,
                message: `${contextualRegimeReport.regime} (${lifecycleReport.stage}) restricts ${meta.label}.`
            });
        }

        const histImpact = weightProfile.historicalEvidenceImpact;
        const histNote = histImpact?.available
            ? ` • Hist ${histImpact.scoreAdjustment >= 0 ? "+" : ""}${histImpact.scoreAdjustment.toFixed(2)}`
            : "";
        const rationale = `${meta.code}. ${meta.label} (${isShort ? "SHORT" : "LONG"}) • Score ${weightProfile.normalizedScore}/100 • ${mtfAssessment.mode}${histNote}${blocks.length > 0 ? ` • Blocked: ${blocks[0].code}` : ""}`;

        return {
            strategy,
            candidateIsShort: isShort,
            eligibleInContext: eligible && !blocks.some((b) => b.code === "CONTEXTUAL_PERMISSION_DENIED"),
            mtfAssessment,
            weightProfile,
            triggerReady,
            blockReasons: blocks,
            rationale
        };
    });

    const trendNotExhausted =
        !lifecycleReport.blocksNewContinuation &&
        lifecycleReport.stage !== TrendLifecycleStage.TREND_EXHAUSTION &&
        lifecycleReport.stage !== TrendLifecycleStage.EXHAUSTED_TREND &&
        lifecycleReport.stage !== TrendLifecycleStage.REVERSAL_CONFIRMED &&
        lifecycleReport.stage !== TrendLifecycleStage.REVERSAL_NEW_TREND &&
        lifecycleReport.reversalState !== ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL &&
        lifecycleReport.reversalState !== ReversalProgressionState.NEW_TREND_ESTABLISHED;

    const ranked = [...evaluated].sort((a, b) => {
        const boolCmp = (va: boolean, vb: boolean) => (vb ? 1 : 0) - (va ? 1 : 0);
        const isTf = (s: AdaptiveStrategyType) =>
            s === AdaptiveStrategyType.BULLISH_TREND_FOLLOWING || s === AdaptiveStrategyType.BEARISH_TREND_FOLLOWING;

        return (
            boolCmp(a.blockReasons.length === 0 && a.triggerReady, b.blockReasons.length === 0 && b.triggerReady) ||
            boolCmp(
                a.blockReasons.length === 0 && !a.mtfAssessment.requiresWait,
                b.blockReasons.length === 0 && !b.mtfAssessment.requiresWait
            ) ||
            boolCmp(a.blockReasons.length === 0, b.blockReasons.length === 0) ||
            boolCmp(
                trendNotExhausted && isTf(a.strategy) && a.blockReasons.length === 0,
                trendNotExhausted && isTf(b.strategy) && b.blockReasons.length === 0
            ) ||
            boolCmp(
                a.eligibleInContext && a.mtfAssessment.allowsCandidate,
                b.eligibleInContext && b.mtfAssessment.allowsCandidate
            ) ||
            boolCmp(
                isTf(a.strategy) && a.mtfAssessment.allowsCandidate,
                isTf(b.strategy) && b.mtfAssessment.allowsCandidate
            ) ||
            boolCmp(a.mtfAssessment.allowsCandidate, b.mtfAssessment.allowsCandidate) ||
            b.weightProfile.normalizedScore - a.weightProfile.normalizedScore
        );
    });

    const sel = ranked[0];
    const { triggerType, detail: triggerDetail } = params.triggerResolver(sel.candidateIsShort);

    return {
        lifecycleReport,
        selectedStrategy: sel.strategy,
        candidateIsShort: sel.candidateIsShort,
        mtfAssessment: sel.mtfAssessment,
        weightProfile: sel.weightProfile,
        evaluatedStrategies: evaluated,
        contextualRegimeReport,
        strategyConfirmationBlocks: sel.blockReasons,
        entryTriggerType: triggerType,
        entryTriggerDetail: triggerDetail
    };
}

export function finalizeDecisionReport(params: {
    preResult: AdaptivePreTimingResult;
    isSpotFallback: boolean;
    noDataIssues: boolean;
    candidatePlan: NetTradePlan | null;
    obstacleAssessment: StructuralObstacleAssessment;
    smartEntryTiming: SmartEntryTimingAnalysis;
    trendReversal: TrendReversalAnalysis | null;
    confirmationConflicts: string[];
    elliottBlocksSignal: boolean;
    elliottBlockReason: string | null;
    finalOutcome: FinalSignalOutcome;
    missingConfirmations: string[];
    closedCandleTimeMillis: number;
    entryTimeframe: string;
    minNetRr: number;
    momentumReport: MomentumVolumeSnapshot;
}): AdaptiveDecisionReport {
    const {
        preResult,
        isSpotFallback,
        noDataIssues,
        candidatePlan,
        obstacleAssessment,
        smartEntryTiming,
        trendReversal,
        confirmationConflicts,
        elliottBlocksSignal,
        elliottBlockReason,
        finalOutcome,
        missingConfirmations,
        closedCandleTimeMillis,
        entryTimeframe,
        minNetRr,
        momentumReport
    } = params;

    const blockReasons: SignalBlockReason[] = [...preResult.strategyConfirmationBlocks];

    if (!noDataIssues) {
        blockReasons.push({
            code: "INVALID_OR_STALE_DATA",
            category: SignalBlockCategory.HARD_SAFETY_GATE,
            message: "Closed-candle market data failed validation or freshness checks."
        });
    }
    if (isSpotFallback) {
        blockReasons.push({
            code: "SPOT_FALLBACK_BLOCKED",
            category: SignalBlockCategory.HARD_SAFETY_GATE,
            message: "Spot mirror fallback active; Futures perpetual execution disabled."
        });
    }
    if (!candidatePlan) {
        blockReasons.push({
            code: "MISSING_SL_OR_TRADE_PLAN",
            category: SignalBlockCategory.HARD_SAFETY_GATE,
            message: "Valid structural stop-loss / trade plan could not be constructed."
        });
    } else {
        const slDistPct =
            candidatePlan.entryPrice > 0
                ? (Math.abs(candidatePlan.entryPrice - candidatePlan.stopLoss) / candidatePlan.entryPrice) * 100.0
                : 0.0;
        if (slDistPct < 0.35 || slDistPct > 5.5) {
            blockReasons.push({
                code: "INVALID_SL_BOUNDS",
                category: SignalBlockCategory.HARD_SAFETY_GATE,
                message: `Stop-loss distance ${slDistPct.toFixed(2)}% outside [0.35%, 5.5%].`
            });
        }
        const rrOk =
            candidatePlan.supportedTakeProfitCount >= 2
                ? candidatePlan.netRiskRewardTp2 >= minNetRr && candidatePlan.netRiskRewardTp1 >= 1.0
                : candidatePlan.netRiskRewardTp1 >= minNetRr;
        if (!rrOk) {
            blockReasons.push({
                code: "POOR_NET_RISK_REWARD",
                category: SignalBlockCategory.HARD_SAFETY_GATE,
                message: `Net R:R after fees/slippage/funding below ${minNetRr.toFixed(1)}R.`
            });
        }
    }

    if (!obstacleAssessment.passed) {
        blockReasons.push({
            code: "OPPOSING_OBSTACLE_WALL",
            category: SignalBlockCategory.QUALITY_CONTROL,
            message: obstacleAssessment.reason
        });
    }
    if (trendReversal?.invalidationTriggered) {
        blockReasons.push({
            code: "ACTIVE_STRUCTURAL_INVALIDATION",
            category: SignalBlockCategory.HARD_SAFETY_GATE,
            message: trendReversal.invalidationReason ?? "Confirmed structural invalidation against setup."
        });
    }
    if (elliottBlocksSignal && elliottBlockReason) {
        blockReasons.push({
            code: "ELLIOTT_INVALIDATION_BLOCK",
            category: SignalBlockCategory.QUALITY_CONTROL,
            message: elliottBlockReason
        });
    }
    for (const msg of confirmationConflicts) {
        if (!msg.startsWith("Multi-Timeframe")) {
            blockReasons.push({
                code: "INSTITUTIONAL_CONFLICT",
                category: SignalBlockCategory.QUALITY_CONTROL,
                message: msg
            });
        }
    }

    const absExtAtr = Math.abs(preResult.lifecycleReport.extensionAtr);
    const lcStage = preResult.lifecycleReport.stage;
    const isTrendFollowing =
        preResult.selectedStrategy === AdaptiveStrategyType.BULLISH_TREND_FOLLOWING ||
        preResult.selectedStrategy === AdaptiveStrategyType.BEARISH_TREND_FOLLOWING;
    const lateEntryDetected =
        smartEntryTiming.timingState === SmartEntryTimingState.WAIT_PULLBACK ||
        (isTrendFollowing &&
            (lcStage === TrendLifecycleStage.TREND_EXHAUSTION || lcStage === TrendLifecycleStage.EXHAUSTED_TREND)) ||
        (absExtAtr >= 2.4 && Math.abs(momentumReport.priceVsEma20Pct) >= 2.0) ||
        Math.abs(momentumReport.priceVsEma20Pct) >= 3.2;
    const lateEntryWarning = lateEntryDetected
        ? `Late/extended entry warning: price ${absExtAtr.toFixed(2)}x ATR (${momentumReport.priceVsEma20Pct >= 0 ? "+" : ""}${momentumReport.priceVsEma20Pct.toFixed(2)}%) from EMA20 [${lcStage}].`
        : null;

    if (lateEntryDetected && isTrendFollowing) {
        blockReasons.push({
            code: "LATE_ENTRY_EXTENSION_BLOCK",
            category: SignalBlockCategory.QUALITY_CONTROL,
            message: lateEntryWarning ?? "Price overextended away from EMA20/structure."
        });
    }

    const seenBlocks = new Set<string>();
    const distinctBlocks = blockReasons.filter((b) => {
        const k = `${b.code}:${b.message}`;
        if (seenBlocks.has(k)) return false;
        seenBlocks.add(k);
        return true;
    });

    const candidateDirection = !preResult.candidateIsShort ? "CONFIRMED_LONG" : "CONFIRMED_SHORT";
    const tps: number[] = candidatePlan
        ? [
              candidatePlan.takeProfit1,
              ...(candidatePlan.supportedTakeProfitCount >= 2 ? [candidatePlan.takeProfit2] : []),
              ...(candidatePlan.supportedTakeProfitCount >= 3 ? [candidatePlan.takeProfit3] : [])
          ]
        : [];

    const evaluatedStrategies: StrategyCandidateReport[] = preResult.evaluatedStrategies.map((c) => ({
        strategyType: c.strategy,
        candidateIsShort: c.candidateIsShort,
        eligibleInContext: c.eligibleInContext,
        normalizedScore: c.weightProfile.normalizedScore,
        mtfAllows: c.mtfAssessment.allowsCandidate,
        triggerReady: c.triggerReady,
        hardSafetyFailed: c.blockReasons.some((b) => b.category === SignalBlockCategory.HARD_SAFETY_GATE),
        blockReasons: c.blockReasons,
        rationale: c.rationale
    }));

    const summary = `${ADAPTIVE_STRATEGY_META[preResult.selectedStrategy].label} -> ${finalOutcome} | ${preResult.contextualRegimeReport.regime} | ${preResult.lifecycleReport.stage} | Score ${preResult.weightProfile.normalizedScore}/100${distinctBlocks.length > 0 ? ` | Block: ${distinctBlocks[0].code}` : ""}`;

    return {
        selectedStrategy: preResult.selectedStrategy,
        candidateDirection,
        finalOutcome,
        regime: preResult.contextualRegimeReport.regime,
        regimeConfidence: preResult.contextualRegimeReport.confidenceScore,
        directionalBias: preResult.contextualRegimeReport.directionalBias,
        volatilityCondition: preResult.contextualRegimeReport.volatilityCondition,
        trendStrength: preResult.contextualRegimeReport.trendStrength,
        lifecycleReport: preResult.lifecycleReport,
        mtfAssessment: preResult.mtfAssessment,
        weightProfile: preResult.weightProfile,
        strategyConfidence: preResult.weightProfile.normalizedScore,
        entryQuality: smartEntryTiming.entryQualityScore,
        entryTrigger: preResult.entryTriggerType,
        entryPrice: candidatePlan?.entryPrice ?? null,
        stopLoss: candidatePlan?.stopLoss ?? null,
        takeProfits: tps,
        netRiskReward: candidatePlan?.netRiskRewardTp2 ?? candidatePlan?.netRiskRewardTp1 ?? null,
        lateEntryDetected,
        lateEntryWarning,
        reversalRiskLevel: trendReversal?.riskLevel ?? "LOW",
        blockReasons: distinctBlocks,
        missingConfirmations,
        evaluatedStrategies,
        timestampMillis: closedCandleTimeMillis,
        timeframe: entryTimeframe,
        summary,
        historicalEvidenceImpact: preResult.weightProfile.historicalEvidenceImpact ?? null
    };
}
