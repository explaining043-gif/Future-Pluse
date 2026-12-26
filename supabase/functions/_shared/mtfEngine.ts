import {
    type AdxPoint,
    type Candle,
    computeAdx,
    computeAtr,
    computeBollingerBands,
    computeEma,
    computeMacd,
    computeRsi,
    computeSma,
    detectSwingRsiDivergence,
    RsiDivergenceType
} from "./indicators.ts";
import {
    analyzeMarketStructure,
    type CausalStructureResult,
    type MarketStructureAnalysis,
    MarketStructureState,
    StructureBreakType
} from "./structure.ts";
import {
    analyzeLiquidity,
    analyzeSmartMoney,
    buildZoneLiquidityReport,
    type LiquidityAnalysis,
    type SmartMoneyAnalysis,
    type ZoneLiquidityReport
} from "./zones.ts";
import {
    CandlestickDirection,
    CandlestickPatternState,
    detectCandlestickPatterns,
    detectChartPatterns,
    type PatternDetectionReport
} from "./patterns.ts";
import { classifyMarketRegime, type MarketRegimeReport } from "./regime.ts";
import { buildLayeredTradePlan, type NetTradePlan } from "./risk.ts";
import {
    evaluateSetupScoring,
    FinalSignalOutcome,
    resolveEntryTrigger,
    type LayeredScoreBreakdown,
    type MtfStructureSummaryInput
} from "./scoring.ts";
import {
    ADAPTIVE_STRATEGY_META,
    AdaptiveStrategyType,
    DirectionalBias,
    ReversalProgressionState,
    TrendLifecycleStage,
    type AdaptiveDecisionReport,
    type TrendLifecycleReport
} from "./adaptiveModels.ts";
import { HistoricalIntelligenceCoordinator } from "./historicalIntelligenceCoordinator.ts";
import type { HistoricalEvidenceImpact, HistoricalIntelligenceReport } from "./historicalIntelligenceModels.ts";
import { analyzeTrendLifecycle, isStructuralOrSignificantSweepPool, type PreviousReversalStateRecord } from "./trendLifecycle.ts";
import { finalizeDecisionReport, selectStrategyAndAssess } from "./adaptiveStrategy.ts";
import type { MtfStatusLite } from "./adaptiveMtf.ts";
import type { MomentumVolumeSnapshot } from "./dynamicWeighting.ts";
import { validateMarketData, type DataValidationResult, type TimeframeCode } from "./validator.ts";
import {
    analyzePriceAction,
    BreakoutDirection,
    CandlePatternType,
    SrReactionType,
    type PriceActionSetup
} from "./priceAction.ts";
import { analyzeVwap } from "./vwap.ts";
import { analyzeFibonacci } from "./fibonacci.ts";
import { detectFailedBreakouts } from "./failedBreakout.ts";
import { assessStructuralObstacles, ObstacleDecision, type StructuralObstacleAssessment } from "./obstacles.ts";
import { analyzeSmartEntryTiming, SmartEntryTimingState, type SmartEntryTimingAnalysis } from "./smartEntry.ts";
import { analyzeOrderFlow } from "./orderFlow.ts";
import { analyzeOpenInterest } from "./openInterest.ts";
import { evaluateAdvancedConfirmation, type MtfTrendInput } from "./confirmation.ts";
import { analyzeReversalDetection, type TrendReversalAnalysis } from "./reversal.ts";
import {
    analyzeMultiTimeframeStructure,
    detectCausalTrendlineBreak,
    type TrendBiasLevel
} from "./mtfStructure.ts";
import {
    evaluateElliottWave,
    toCloudElliottWaveSummary,
    type CloudElliottWaveSummary,
    type ElliottWaveAnalysis,
    type MtfWaveSnapshot
} from "./elliottWave.ts";
import type { InstitutionalContextMetrics } from "./institutionalGeminiSchemas.ts";

export interface SignalGateResult {
    gateNumber: number;
    name: string;
    passed: boolean;
    reason: string;
}

export interface TimeframeAnalysisSnapshot {
    timeframe: string;
    closePrice: number;
    trendBias: TrendBiasLevel;
    marketStructure: MarketStructureState;
    rsi14: number;
    macdHist: number;
    atr14: number;
    adx14: number;
    bbWidthPct: number;
    volumeRatio: number;
    closedAtMillis: number;
}

export interface TfCachedPayload {
    snapshot: TimeframeAnalysisSnapshot;
    priceAction: PriceActionSetup;
    causalStructure?: CausalStructureResult;
    waveSnapshot?: MtfWaveSnapshot;
    regimeReport?: MarketRegimeReport;
    liquidity?: LiquidityAnalysis;
    lifecycleReport?: TrendLifecycleReport;
}

export type HtfEvaluationSource =
    | { kind: "candles"; candles: Candle[] }
    | { kind: "cached"; payload: TfCachedPayload };

export interface CloudAnalysisResult {
    symbol: string;
    timeframe: string;
    decision: "CONFIRMED_LONG" | "CONFIRMED_SHORT" | "NO_TRADE";
    finalOutcome: FinalSignalOutcome;
    waitCondition: string | null;
    confluenceScore: number;
    signalQuality: "ELITE" | "HIGH" | "MODERATE" | "LOW" | "NONE";
    entryPrice: number;
    stopLoss: number;
    tp1: number;
    tp2: number;
    tp3: number;
    netRrTp1: number;
    netRrTp2: number;
    regime: string;
    allGatesPassed: boolean;
    gates: SignalGateResult[];
    rejectionReasons: string[];
    candleConfirmationTime: number;
    tfSnapshots: Record<string, TimeframeAnalysisSnapshot>;
    tfCachePayloads: Record<string, TfCachedPayload>;
    tradePlan: NetTradePlan | null;
    scoreBreakdown?: LayeredScoreBreakdown;
    obstacleAssessment?: StructuralObstacleAssessment;
    smartEntryTiming?: SmartEntryTimingAnalysis;
    trendReversal?: TrendReversalAnalysis;
    elliottWave?: ElliottWaveAnalysis;
    elliottWaveSummary?: CloudElliottWaveSummary;
    adaptiveReport?: AdaptiveDecisionReport;
    institutionalContext?: InstitutionalContextMetrics;
    entryZoneLow: number | null;
    entryZoneHigh: number | null;
    signalReason: string;
    invalidationCondition: string;
    scoreSummary: string;
    timeframeSummary: string;
    optionalTimingNote?: string | null;
    historicalIntelligence?: HistoricalIntelligenceReport | null;
    historicalEvidenceImpact?: HistoricalEvidenceImpact | null;
}

interface AnalyzedTimeframeFull {
    snapshot: TimeframeAnalysisSnapshot;
    structure: MarketStructureAnalysis;
    causalStructure: CausalStructureResult;
    liquidity: LiquidityAnalysis;
    smc: SmartMoneyAnalysis;
    zoneReport: ZoneLiquidityReport;
    patternReport: PatternDetectionReport;
    regimeReport: MarketRegimeReport;
    lifecycleReport: TrendLifecycleReport;
    priceAction: PriceActionSetup;
    waveSnapshot?: MtfWaveSnapshot;
    rsiDivergence: RsiDivergenceType;
    prevRsi: number;
    prevMacdHist: number;
    ema9Val: number;
    ema20Val: number;
    ema21Val: number;
    ema50Val: number;
    ema200Val: number | null;
    ema20Series: (number | null)[];
    ema50Series: (number | null)[];
    atr14Series: (number | null)[];
    rsi14Series: (number | null)[];
    macdHistSeries: (number | null)[];
    adxSeries: (AdxPoint | null)[];
    volumeSma20: (number | null)[];
    volumeSmaLast: number | null;
}

function isBullishBias(b: TrendBiasLevel): boolean {
    return b === "BULLISH" || b === "STRONG_BULLISH";
}

function isBearishBias(b: TrendBiasLevel): boolean {
    return b === "BEARISH" || b === "STRONG_BEARISH";
}

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

function buildFallbackCausalStructure(pa: PriceActionSetup): CausalStructureResult {
    const swingHigh = pa.swingHighs.length > 0 ? Math.max(...pa.swingHighs) : null;
    const swingLow = pa.swingLows.length > 0 ? Math.min(...pa.swingLows) : null;
    const confirmation =
        pa.structure === MarketStructureState.UPTREND_HH_HL ? "BULLISH_CONFIRMED"
        : pa.structure === MarketStructureState.DOWNTREND_LH_LL ? "BEARISH_CONFIRMED"
        : pa.structure === MarketStructureState.TRANSITION ? "MIXED"
        : "UNCONFIRMED";
    return {
        analysis: {
            state: pa.structure,
            internalState: pa.structure,
            externalState: pa.structure,
            structureConfirmation: confirmation,
            lastEvent: null,
            latestBos: null,
            latestChoch: null,
            lastSwingHigh: swingHigh,
            lastSwingLow: swingLow,
            externalSwingHigh: swingHigh,
            externalSwingLow: swingLow,
            details: pa.details ?? []
        },
        pivotHighs: [],
        pivotLows: []
    };
}

export function compactTfCachedPayload(payload: TfCachedPayload): TfCachedPayload {
    const cs = payload.causalStructure;
    const liq = payload.liquidity;
    const lc = payload.lifecycleReport;
    return {
        snapshot: payload.snapshot,
        priceAction: {
            confirmedBreakout: payload.priceAction.confirmedBreakout,
            breakoutRetest: payload.priceAction.breakoutRetest,
            structure: payload.priceAction.structure,
            candlePattern: payload.priceAction.candlePattern,
            srReaction: payload.priceAction.srReaction,
            swingHighs: payload.priceAction.swingHighs.slice(-4),
            swingLows: payload.priceAction.swingLows.slice(-4),
            details: [],
            resistanceLevels: payload.priceAction.resistanceLevels.filter((l) => !l.isInvalidated),
            supportLevels: payload.priceAction.supportLevels.filter((l) => !l.isInvalidated)
        },
        causalStructure: cs
            ? {
                analysis: {
                    ...cs.analysis,
                    latestBos: null,
                    latestChoch: null,
                    details: []
                },
                pivotHighs: [],
                pivotLows: []
            }
            : undefined,
        waveSnapshot: payload.waveSnapshot,
        liquidity: liq
            ? {
                buySidePools: [],
                sellSidePools: [],
                equalHighs: [],
                equalLows: [],
                sweeps: [],
                latestSweep: liq.latestSweep,
                summary: liq.summary
            }
            : undefined,
        lifecycleReport: lc
            ? {
                ...lc,
                reasons: []
            }
            : undefined
    };
}

export function analyzeSingleTimeframe(
    timeframe: string,
    candles: Candle[]
): AnalyzedTimeframeFull {
    const lastIdx = candles.length - 1;
    const prevIdx = Math.max(0, lastIdx - 1);
    const closes = candles.map(c => c.close);
    const volumes = candles.map(c => c.volume);

    const ema9 = computeEma(closes, 9);
    const ema20 = computeEma(closes, 20);
    const ema21 = computeEma(closes, 21);
    const ema50 = computeEma(closes, 50);
    const ema200 = closes.length >= 200 ? computeEma(closes, 200) : new Array(closes.length).fill(null);
    const rsi = computeRsi(closes, 14);
    const atr = computeAtr(candles, 14);
    const macd = computeMacd(closes);
    const adx = computeAdx(candles, 14);
    const volSma = computeSma(volumes, 20);
    const bb = computeBollingerBands(closes, 20, 2.0);

    const closePrice = candles[lastIdx].close;
    const curEma9 = ema9[lastIdx] ?? closePrice;
    const curEma20 = ema20[lastIdx] ?? ema21[lastIdx] ?? closePrice;
    const curEma21 = ema21[lastIdx] ?? closePrice;
    const curEma50 = ema50[lastIdx] ?? closePrice;
    const curEma200 = ema200[lastIdx] ?? null;
    const curRsi = rsi[lastIdx] ?? 50;
    const prevRsi = rsi[prevIdx] ?? curRsi;
    const curHist = macd.macdHist[lastIdx] ?? 0;
    const prevMacdHist = macd.macdHist[prevIdx] ?? curHist;
    const curAtr = atr[lastIdx] ?? (closePrice * 0.01);
    const curAdx = adx[lastIdx]?.adx ?? 0;
    const curPlusDi = adx[lastIdx]?.plusDi ?? 0;
    const curMinusDi = adx[lastIdx]?.minusDi ?? 0;

    const curVolSma = volSma[lastIdx] ?? candles[lastIdx].volume;
    const volumeRatio = curVolSma > 0 ? candles[lastIdx].volume / curVolSma : 1.0;

    const u = bb.upper[lastIdx];
    const m = bb.middle[lastIdx];
    const l = bb.lower[lastIdx];
    const bbWidthPct = (u !== null && m !== null && l !== null && m > 0) ? ((u - l) / m) * 100 : 0;

    // Causal Market Structure
    const msResult = analyzeMarketStructure(candles, curAtr, lastIdx);

    // Price Action Setup (includes StructuralLevel[] for HTF obstacle detection)
    const priceAction = analyzePriceAction(
        candles,
        atr,
        volSma,
        lastIdx,
        3,
        2,
        timeframe,
        msResult
    );

    // Liquidity & SMC
    const liquidity = analyzeLiquidity(candles, msResult.pivotHighs, msResult.pivotLows, curAtr, lastIdx, volSma);
    const smc = analyzeSmartMoney(candles, msResult.pivotHighs, msResult.pivotLows, curAtr, lastIdx);
    const zoneReport = buildZoneLiquidityReport(candles, curAtr, liquidity, smc, lastIdx, priceAction);

    // Candlestick & Chart Patterns
    const candlePatterns = detectCandlestickPatterns(candles, curAtr, volSma, lastIdx, zoneReport);
    const chartPatterns = detectChartPatterns(candles, timeframe, curAtr, volSma, msResult.pivotHighs, msResult.pivotLows, lastIdx);
    const primaryChart = chartPatterns.find(p => p.state === "CONFIRMED_BREAKOUT" || p.state === "RETESTING_BREAKOUT") || null;
    const patternReport: PatternDetectionReport = {
        chartPatterns,
        candlestickPatterns: candlePatterns,
        primaryConfirmedPattern: primaryChart,
        summary: primaryChart
            ? primaryChart.kind
            : chartPatterns.length > 0
            ? `${chartPatterns[0].kind} (Forming)`
            : "No Chart Pattern"
    };
    if (candlePatterns.length > 0) {
        patternReport.summary += ` • ${candlePatterns[0].kind}`;
    }

    // Market Regime (8 regimes)
    const regimeReport = classifyMarketRegime(candles, ema20, ema50, ema200, atr, adx, lastIdx);

    // RSI Divergence
    const rsiDivergence = detectSwingRsiDivergence(candles, rsi, atr);
    const rsiDivNumeric = rsiDivergence === RsiDivergenceType.BULLISH ? 12
        : rsiDivergence === RsiDivergenceType.BEARISH ? -12
        : 0;

    // Trend Lifecycle per TF (causal on closed candles)
    const lifecycleReport = analyzeTrendLifecycle({
        closedCandles: candles,
        ema20,
        ema50,
        atr14: atr,
        rsi14: rsi,
        macdHist: macd.macdHist,
        volumeSma20: volSma,
        adxSeries: adx,
        regimeReport,
        marketStructure: msResult.analysis,
        liquidity,
        failedBreakout: null,
        trendReversal: null,
        rsiDivergence: rsiDivNumeric,
        previousReversalState: null,
        evalIndex: lastIdx
    });

    // Trend determination (exact 5-level match to HighAccuracySignalEngine.analyzeTimeframe lines 928-942)
    let trendBias: TrendBiasLevel = "NEUTRAL";
    if (
        closePrice > curEma21 && curEma9 > curEma21 && curEma21 > curEma50 &&
        (curEma200 === null || closePrice > curEma200) && curAdx >= 20 && curPlusDi > curMinusDi
    ) {
        trendBias = "STRONG_BULLISH";
    } else if (
        closePrice > curEma21 && curEma9 > curEma21 &&
        (curEma21 >= curEma50 || priceAction.structure === MarketStructureState.UPTREND_HH_HL)
    ) {
        trendBias = "BULLISH";
    } else if (
        closePrice < curEma21 && curEma9 < curEma21 && curEma21 < curEma50 &&
        (curEma200 === null || closePrice < curEma200) && curAdx >= 20 && curMinusDi > curPlusDi
    ) {
        trendBias = "STRONG_BEARISH";
    } else if (
        closePrice < curEma21 && curEma9 < curEma21 &&
        (curEma21 <= curEma50 || priceAction.structure === MarketStructureState.DOWNTREND_LH_LL)
    ) {
        trendBias = "BEARISH";
    }

    const snapshot: TimeframeAnalysisSnapshot = {
        timeframe,
        closePrice,
        trendBias,
        marketStructure: priceAction.structure,
        rsi14: curRsi,
        macdHist: curHist,
        atr14: curAtr,
        adx14: curAdx,
        bbWidthPct,
        volumeRatio,
        closedAtMillis: candles[lastIdx].closeTime
    };

    const waveRes = candles.length >= 45
        ? evaluateElliottWave({
            symbol: timeframe,
            entryTimeframe: timeframe,
            candlesByTimeframe: { [timeframe]: candles },
            nowMillis: candles[lastIdx].closeTime,
            allowStaleHistorical: true,
            marketStructureOverride: msResult.analysis,
            htfWaveSnapshots: {}
        })
        : null;
    const waveSnapshot = waveRes?.mtfAlignment.hierarchySnapshots[timeframe];

    return {
        snapshot,
        structure: msResult.analysis,
        causalStructure: msResult,
        liquidity,
        smc,
        zoneReport,
        patternReport,
        regimeReport,
        lifecycleReport,
        priceAction,
        waveSnapshot,
        rsiDivergence,
        prevRsi,
        prevMacdHist,
        ema9Val: curEma9,
        ema20Val: curEma20,
        ema21Val: curEma21,
        ema50Val: curEma50,
        ema200Val: curEma200,
        ema20Series: ema20,
        ema50Series: ema50,
        atr14Series: atr,
        rsi14Series: rsi,
        macdHistSeries: macd.macdHist,
        adxSeries: adx,
        volumeSma20: volSma,
        volumeSmaLast: volSma[lastIdx] ?? null
    };
}

function computeLegacyCategoryTotalAndPaScore(params: {
    isShort: boolean;
    macro: TimeframeAnalysisSnapshot | null;
    mainTrend: TimeframeAnalysisSnapshot | null;
    confirm: TimeframeAnalysisSnapshot | null;
    confirmStructure: MarketStructureAnalysis | null;
    entry: AnalyzedTimeframeFull;
}): { totalScore: number; paScore: number } {
    const { isShort, macro, mainTrend, confirm, confirmStructure, entry } = params;
    const entrySnap = entry.snapshot;
    const entryPa = entry.priceAction;

    // 1. Trend Alignment (0..25 pts) — matches HighAccuracySignalEngine.computeCategoryScores (4-TF stack)
    const d1Pts =
        macro === null ? 0
        : ((!isShort && macro.trendBias === "STRONG_BULLISH") || (isShort && macro.trendBias === "STRONG_BEARISH")) ? 8
        : ((!isShort && macro.trendBias === "BULLISH") || (isShort && macro.trendBias === "BEARISH")) ? 6
        : macro.trendBias === "NEUTRAL" ? 3
        : 0;
    const h4Pts =
        mainTrend === null ? 0
        : ((!isShort && mainTrend.trendBias === "STRONG_BULLISH") || (isShort && mainTrend.trendBias === "STRONG_BEARISH")) ? 9
        : ((!isShort && mainTrend.trendBias === "BULLISH") || (isShort && mainTrend.trendBias === "BEARISH")) ? 7
        : 0;
    const h1Pts =
        confirm === null ? 0
        : ((!isShort && confirm.trendBias === "STRONG_BULLISH") || (isShort && confirm.trendBias === "STRONG_BEARISH")) ? 8
        : ((!isShort && confirm.trendBias === "BULLISH") || (isShort && confirm.trendBias === "BEARISH")) ? 6
        : 0;
    const trendScore = clamp(d1Pts + h4Pts + h1Pts, 0, 25);

    // 2. Momentum (0..20 pts)
    const macdPts = !isShort
        ? (entrySnap.macdHist > 0 && entrySnap.macdHist > entry.prevMacdHist ? 10 : entrySnap.macdHist > 0 ? 7 : entrySnap.macdHist > entry.prevMacdHist ? 4 : 0)
        : (entrySnap.macdHist < 0 && entrySnap.macdHist < entry.prevMacdHist ? 10 : entrySnap.macdHist < 0 ? 7 : entrySnap.macdHist < entry.prevMacdHist ? 4 : 0);
    const rsiPts = !isShort
        ? (entrySnap.rsi14 >= 48 && entrySnap.rsi14 <= 66 && (confirm === null || confirm.rsi14 >= 48) ? 10 : entrySnap.rsi14 >= 42 && entrySnap.rsi14 <= 70 ? 7 : 0)
        : (entrySnap.rsi14 >= 34 && entrySnap.rsi14 <= 52 && (confirm === null || confirm.rsi14 <= 52) ? 10 : entrySnap.rsi14 >= 30 && entrySnap.rsi14 <= 58 ? 7 : 0);
    const momentumScore = clamp(macdPts + rsiPts, 0, 20);

    // 3. Price Action (0..20 pts)
    const hasRetest = (!isShort && entryPa.breakoutRetest === BreakoutDirection.BULLISH) ||
        (isShort && entryPa.breakoutRetest === BreakoutDirection.BEARISH);
    const hasBreakout = (!isShort && entryPa.confirmedBreakout === BreakoutDirection.BULLISH) ||
        (isShort && entryPa.confirmedBreakout === BreakoutDirection.BEARISH);
    const hasSr = (!isShort && entryPa.srReaction === SrReactionType.SUPPORT_BOUNCE) ||
        (isShort && entryPa.srReaction === SrReactionType.RESISTANCE_REJECTION);
    const wantCandleDir = !isShort ? CandlestickDirection.BULLISH : CandlestickDirection.BEARISH;
    const hasPattern = entryPa.candlePatternDirection === wantCandleDir &&
        entryPa.candlePatternState === CandlestickPatternState.CONFIRMED_PATTERN &&
        (!isShort
            ? (entryPa.candlePattern === CandlePatternType.BULLISH_ENGULFING ||
                entryPa.candlePattern === CandlePatternType.BULLISH_PIN_BAR ||
                entryPa.candlePattern === CandlePatternType.STRONG_BULL_MARUBOZU)
            : (entryPa.candlePattern === CandlePatternType.BEARISH_ENGULFING ||
                entryPa.candlePattern === CandlePatternType.BEARISH_PIN_BAR ||
                entryPa.candlePattern === CandlePatternType.STRONG_BEAR_MARUBOZU));
    const sweep = entry.liquidity.latestSweep;
    const hasConfirmedSweep = sweep !== null && sweep.confirmedByClose && sweep.sweepBarAge <= 3 &&
        ((!isShort && sweep.isBullishReclaim) || (isShort && !sweep.isBullishReclaim));
    const hasAlignedSmcZone = (!isShort && entry.smc.alignedBullishConfluence) ||
        (isShort && entry.smc.alignedBearishConfluence);

    const basePaScore = hasRetest ? 20
        : hasConfirmedSweep && (hasPattern || hasAlignedSmcZone) ? 19
        : hasConfirmedSweep ? 18
        : hasBreakout ? 17
        : (hasSr && hasPattern) || (hasAlignedSmcZone && hasPattern) ? 16
        : (hasSr || hasPattern || hasAlignedSmcZone) ? 13
        : ((!isShort && isBullishBias(entrySnap.trendBias) && entryPa.structure === MarketStructureState.UPTREND_HH_HL) ||
            (isShort && isBearishBias(entrySnap.trendBias) && entryPa.structure === MarketStructureState.DOWNTREND_LH_LL)) ? 9
        : 0;
    const locationBonus = (basePaScore >= 13 && basePaScore <= 18 && hasAlignedSmcZone && !hasBreakout) ? 1 : 0;
    const paScore = clamp(basePaScore + locationBonus, 0, 20);

    // 4. Volume Confirmation (0..15 pts)
    const volScore = entrySnap.volumeRatio >= 1.5 ? 15
        : entrySnap.volumeRatio >= 1.2 ? 12
        : entrySnap.volumeRatio >= 1.0 ? 8
        : entrySnap.volumeRatio >= 0.75 ? 4
        : 0;

    // 5. Market Structure (0..10 pts)
    const isEvtBull = (t: StructureBreakType | undefined) => t === StructureBreakType.BOS_BULLISH || t === StructureBreakType.CHOCH_BULLISH;
    const isEvtBear = (t: StructureBreakType | undefined) => t === StructureBreakType.BOS_BEARISH || t === StructureBreakType.CHOCH_BEARISH;
    const recentEntryEvt = entry.structure.lastEvent !== null && entry.structure.lastEvent.ageBars <= 8 &&
        ((!isShort && isEvtBull(entry.structure.lastEvent.type)) || (isShort && isEvtBear(entry.structure.lastEvent.type)));
    const entryStructAligned = (!isShort && (entryPa.structure === MarketStructureState.UPTREND_HH_HL ||
        (entryPa.structure !== MarketStructureState.DOWNTREND_LH_LL && recentEntryEvt))) ||
        (isShort && (entryPa.structure === MarketStructureState.DOWNTREND_LH_LL ||
            (entryPa.structure !== MarketStructureState.UPTREND_HH_HL && recentEntryEvt)));

    const confirmRecentEvt = confirmStructure?.lastEvent != null && confirmStructure.lastEvent.ageBars <= 8 &&
        ((!isShort && isEvtBull(confirmStructure.lastEvent.type)) || (isShort && isEvtBear(confirmStructure.lastEvent.type)));
    const confirmStructAligned = confirm !== null && (
        (!isShort && (confirm.marketStructure === MarketStructureState.UPTREND_HH_HL ||
            (confirm.marketStructure !== MarketStructureState.DOWNTREND_LH_LL && confirmRecentEvt))) ||
        (isShort && (confirm.marketStructure === MarketStructureState.DOWNTREND_LH_LL ||
            (confirm.marketStructure !== MarketStructureState.UPTREND_HH_HL && confirmRecentEvt)))
    );
    const structureScore = entryStructAligned && confirmStructAligned ? 10 : (entryStructAligned || confirmStructAligned) ? 6 : 0;

    // 6. Volatility Conditions (0..10 pts)
    const volCondScore = entrySnap.adx14 >= 24.0 && entrySnap.bbWidthPct >= 1.8 && entrySnap.bbWidthPct <= 9.0 ? 10
        : entrySnap.adx14 >= 18.0 && entrySnap.bbWidthPct >= 1.2 && entrySnap.bbWidthPct <= 11.0 ? 7
        : entrySnap.adx14 >= 15.0 ? 3
        : 0;

    const totalScore = clamp(trendScore + momentumScore + paScore + volScore + structureScore + volCondScore, 0, 100);
    return { totalScore, paScore };
}

export function evaluateCloudSymbol(
    symbol: string,
    candles15m: Candle[],
    candles1h: Candle[],
    candles4h: Candle[],
    candles1d: Candle[],
    fundingRate: number | null = null,
    nowMillis = Date.now(),
    allowStaleHistorical = false,
    openInterest: number | null = null,
    feedSource: "BINANCE_FUTURES" | "BINANCE_VISION_MIRROR" = "BINANCE_FUTURES",
    optionalCandles5m: Candle[] | null = null
): CloudAnalysisResult {
    return evaluateCloudSymbolWithCache(
        symbol,
        candles15m,
        {
            "1h": { kind: "candles", candles: candles1h },
            "4h": { kind: "candles", candles: candles4h },
            "1d": { kind: "candles", candles: candles1d }
        },
        fundingRate,
        nowMillis,
        allowStaleHistorical,
        openInterest,
        feedSource,
        null,
        optionalCandles5m
    );
}

export function evaluateCloudSymbolWithCache(
    symbol: string,
    candles15mRaw: Candle[],
    htfSources: Partial<Record<"1h" | "4h" | "1d", HtfEvaluationSource>>,
    fundingRate: number | null = null,
    nowMillis = Date.now(),
    allowStaleHistorical = false,
    openInterest: number | null = null,
    feedSource: "BINANCE_FUTURES" | "BINANCE_VISION_MIRROR" = "BINANCE_FUTURES",
    previousReversalState: PreviousReversalStateRecord | null = null,
    optionalCandles5mRaw: Candle[] | null = null,
    historicalReport: HistoricalIntelligenceReport | null = null
): CloudAnalysisResult {
    const cleanSymbol = symbol.trim().toUpperCase();
    const isSpotFallback = feedSource === "BINANCE_VISION_MIRROR";
    const v15m = validateMarketData(cleanSymbol, "15m", candles15mRaw, nowMillis, allowStaleHistorical);

    const htfValidations: DataValidationResult[] = [v15m];
    const htfSnapshots: Partial<Record<"1h" | "4h" | "1d", TimeframeAnalysisSnapshot>> = {};
    const htfPriceActions: Partial<Record<"1h" | "4h" | "1d", PriceActionSetup>> = {};
    const htfCausalStructures: Partial<Record<"1h" | "4h" | "1d", CausalStructureResult>> = {};
    const htfLiquidities: Partial<Record<"1h" | "4h" | "1d", LiquidityAnalysis>> = {};
    const htfLifecycles: Partial<Record<"1h" | "4h" | "1d", TrendLifecycleReport>> = {};
    const htfWaveSnapshots: Record<string, MtfWaveSnapshot> = {};
    const htfClosedCandles: Partial<Record<"1h" | "4h" | "1d", Candle[]>> = {};
    const freshCachePayloads: Record<string, TfCachedPayload> = {};

    for (const tf of ["1h", "4h", "1d"] as const) {
        const src = htfSources[tf];
        if (!src) {
            htfValidations.push({
                isValid: false,
                symbol: cleanSymbol,
                timeframe: tf,
                closedCandles: [],
                latestClosedCandleTimeMillis: null,
                issues: [`Missing ${tf} candle or cached state`],
                droppedUnclosedCandle: false
            });
            continue;
        }
        if (src.kind === "cached") {
            htfSnapshots[tf] = src.payload.snapshot;
            htfPriceActions[tf] = src.payload.priceAction;
            htfCausalStructures[tf] = src.payload.causalStructure ?? buildFallbackCausalStructure(src.payload.priceAction);
            if (src.payload.liquidity) htfLiquidities[tf] = src.payload.liquidity;
            if (src.payload.lifecycleReport) htfLifecycles[tf] = src.payload.lifecycleReport;
            if (src.payload.waveSnapshot) htfWaveSnapshots[tf] = src.payload.waveSnapshot;
            freshCachePayloads[tf] = src.payload;
        } else {
            const v = validateMarketData(cleanSymbol, tf as TimeframeCode, src.candles, nowMillis, allowStaleHistorical);
            htfValidations.push(v);
            if (v.closedCandles.length >= 35) {
                htfClosedCandles[tf] = v.closedCandles;
                const analyzed = analyzeSingleTimeframe(tf, v.closedCandles);
                htfSnapshots[tf] = analyzed.snapshot;
                htfPriceActions[tf] = analyzed.priceAction;
                htfCausalStructures[tf] = analyzed.causalStructure;
                htfLiquidities[tf] = analyzed.liquidity;
                htfLifecycles[tf] = analyzed.lifecycleReport;
                if (analyzed.waveSnapshot) htfWaveSnapshots[tf] = analyzed.waveSnapshot;
                freshCachePayloads[tf] = compactTfCachedPayload({
                    snapshot: analyzed.snapshot,
                    priceAction: analyzed.priceAction,
                    causalStructure: analyzed.causalStructure,
                    waveSnapshot: analyzed.waveSnapshot,
                    liquidity: analyzed.liquidity,
                    lifecycleReport: analyzed.lifecycleReport
                });
            }
        }
    }

    const allDataIssues = htfValidations.flatMap((v) => v.issues);
    const closedEntryCandles = v15m.closedCandles;

    if (closedEntryCandles.length < 35) {
        const reason = isSpotFallback
            ? "Spot mirror fallback active — USD-M Futures perpetual signals disabled"
            : allDataIssues[0] ?? "Insufficient closed 15m candles";
        return {
            symbol: cleanSymbol,
            timeframe: "15m",
            decision: "NO_TRADE",
            finalOutcome: isSpotFallback ? FinalSignalOutcome.NO_TRADE : FinalSignalOutcome.DATA_UNAVAILABLE,
            waitCondition: null,
            confluenceScore: 0,
            signalQuality: "NONE",
            entryPrice: closedEntryCandles[closedEntryCandles.length - 1]?.close ?? 0,
            stopLoss: 0,
            tp1: 0,
            tp2: 0,
            tp3: 0,
            netRrTp1: 0,
            netRrTp2: 0,
            regime: "INSUFFICIENT_DATA",
            allGatesPassed: false,
            gates: [{
                gateNumber: 1,
                name: "Valid Market Data & Futures Feed",
                passed: false,
                reason
            }],
            rejectionReasons: isSpotFallback ? [reason] : (allDataIssues.length > 0 ? allDataIssues : [reason]),
            candleConfirmationTime: closedEntryCandles[closedEntryCandles.length - 1]?.closeTime ?? nowMillis,
            tfSnapshots: htfSnapshots as Record<string, TimeframeAnalysisSnapshot>,
            tfCachePayloads: freshCachePayloads,
            tradePlan: null,
            entryZoneLow: null,
            entryZoneHigh: null,
            signalReason: reason,
            invalidationCondition: "Insufficient closed candle history",
            scoreSummary: "Score 0/100 • Data Unavailable",
            timeframeSummary: "15m data unavailable"
        };
    }

    // Analyze 15m strictly on closed candles (15m cache is never persisted to scanner_tf_state)
    const a15m = analyzeSingleTimeframe("15m", closedEntryCandles);

    const tfSnapshots: Record<string, TimeframeAnalysisSnapshot> = {};
    if (htfSnapshots["1d"]) tfSnapshots["1d"] = htfSnapshots["1d"]!;
    if (htfSnapshots["4h"]) tfSnapshots["4h"] = htfSnapshots["4h"]!;
    if (htfSnapshots["1h"]) tfSnapshots["1h"] = htfSnapshots["1h"]!;
    tfSnapshots["15m"] = a15m.snapshot;

    const s1d = htfSnapshots["1d"] ?? null;
    const s4h = htfSnapshots["4h"] ?? null;
    const s1h = htfSnapshots["1h"] ?? null;

    // Macro Stack Consensus: 1D Macro -> 4H Main -> 1H Confirm -> 15m Entry
    const macroAllowsBull = s1d !== null && !isBearishBias(s1d.trendBias);
    const macroAllowsBear = s1d !== null && !isBullishBias(s1d.trendBias);
    const bullishMtf = s4h !== null && s1h !== null && isBullishBias(s4h.trendBias) && isBullishBias(s1h.trendBias) && macroAllowsBull;
    const bearishMtf = s4h !== null && s1h !== null && isBearishBias(s4h.trendBias) && isBearishBias(s1h.trendBias) && macroAllowsBear;

    let provisionalIsShort = false;
    if (bullishMtf && !bearishMtf) {
        provisionalIsShort = false;
    } else if (bearishMtf && !bullishMtf) {
        provisionalIsShort = true;
    } else {
        if (s4h && s4h.trendBias !== "NEUTRAL") provisionalIsShort = isBearishBias(s4h.trendBias);
        else if (s1h && s1h.trendBias !== "NEUTRAL") provisionalIsShort = isBearishBias(s1h.trendBias);
        else provisionalIsShort = isBearishBias(a15m.snapshot.trendBias);
    }

    // Multi-Timeframe Structure Analyzer
    const orderedTfs = ["1d", "4h", "1h", "15m"];
    const candlesByTf: Record<string, Candle[]> = { "15m": closedEntryCandles };
    if (htfClosedCandles["1h"]) candlesByTf["1h"] = htfClosedCandles["1h"]!;
    if (htfClosedCandles["4h"]) candlesByTf["4h"] = htfClosedCandles["4h"]!;
    if (htfClosedCandles["1d"]) candlesByTf["1d"] = htfClosedCandles["1d"]!;

    const statusesByTf: Record<string, { trendBias: TrendBiasLevel; marketStructure: MarketStructureState; atr14: number; adx14: number }> = {};
    const statusesForAdaptive: Record<string, MtfStatusLite> = {};
    const structureByTf: Record<string, CausalStructureResult> = { "15m": a15m.causalStructure };
    const marketStructuresMap: Record<string, MarketStructureAnalysis> = { "15m": a15m.structure };
    const liquidityByTf: Record<string, LiquidityAnalysis> = { "15m": a15m.liquidity };

    for (const tf of orderedTfs) {
        const snap = tfSnapshots[tf];
        if (snap) {
            statusesByTf[tf] = {
                trendBias: snap.trendBias,
                marketStructure: snap.marketStructure,
                atr14: snap.atr14,
                adx14: snap.adx14
            };
            statusesForAdaptive[tf] = {
                timeframe: tf,
                trendBias: snap.trendBias,
                marketStructure: snap.marketStructure,
                rsi14: snap.rsi14,
                macdHist: snap.macdHist,
                atr14: snap.atr14,
                adx14: snap.adx14
            };
        }
        if (tf !== "15m") {
            const htfCausal = htfCausalStructures[tf as "1h" | "4h" | "1d"];
            if (htfCausal) {
                structureByTf[tf] = htfCausal;
                marketStructuresMap[tf] = htfCausal.analysis;
            }
            const htfLiq = htfLiquidities[tf as "1h" | "4h" | "1d"];
            if (htfLiq) liquidityByTf[tf] = htfLiq;
        }
    }

    const mtfReport = analyzeMultiTimeframeStructure({
        majorTimeframe: "1d",
        intermediateTimeframe: "4h",
        setupTimeframe: "15m",
        orderedTimeframes: orderedTfs,
        candlesByTimeframe: candlesByTf,
        statusesByTimeframe: statusesByTf,
        structureByTimeframe: structureByTf
    });

    const mtfSummary: MtfStructureSummaryInput = {
        overallBias: mtfReport.overallStructuralBias,
        alignmentScore: mtfReport.alignmentScore,
        hasMajorConflict: mtfReport.hasMajorConflict,
        hasModerateConflict: mtfReport.hasModerateConflict,
        conflictSummary: mtfReport.conflicts[0]?.description ?? null
    };

    // VWAP, Fibonacci, Failed Breakout, Order Flow, Open Interest
    const vwap = analyzeVwap(closedEntryCandles, "15m", a15m.causalStructure.pivotHighs, a15m.causalStructure.pivotLows);
    const fibonacci = analyzeFibonacci(closedEntryCandles, a15m.causalStructure, a15m.snapshot.atr14);
    const failedBreakout = detectFailedBreakouts(
        closedEntryCandles,
        a15m.causalStructure,
        a15m.snapshot.atr14,
        a15m.volumeSma20,
        closedEntryCandles.length - 1,
        a15m.priceAction,
        a15m.liquidity
    );

    const entryPrice = a15m.snapshot.closePrice;
    const orderFlowAnalysis = analyzeOrderFlow({
        symbol: cleanSymbol,
        input: null,
        candles: closedEntryCandles,
        volumeSma20: a15m.volumeSmaLast,
        feedSource,
        nowMillis
    });
    const openInterestAnalysis = analyzeOpenInterest({
        input: null,
        latestOpenInterest: openInterest,
        fundingRate,
        candles: closedEntryCandles,
        volumeRatio: a15m.snapshot.volumeRatio,
        feedSource
    });

    const mtfStatusesForConf: Record<string, MtfTrendInput> = {};
    for (const [tf, snap] of Object.entries(tfSnapshots)) {
        mtfStatusesForConf[tf] = {
            trendBias: snap.trendBias,
            rsi14: snap.rsi14,
            macdHist: snap.macdHist
        };
    }

    const rsiDivNumeric = a15m.rsiDivergence === RsiDivergenceType.BULLISH ? 12
        : a15m.rsiDivergence === RsiDivergenceType.BEARISH ? -12
        : 0;

    const preReversalAnalysis = analyzeReversalDetection({
        symbol: cleanSymbol,
        timeframe: "15m",
        candles: closedEntryCandles,
        rsi: a15m.snapshot.rsi14,
        prevRsi: a15m.prevRsi,
        macdHist: a15m.snapshot.macdHist,
        prevMacdHist: a15m.prevMacdHist,
        volumeRatio: a15m.snapshot.volumeRatio,
        marketStructure: a15m.structure,
        failedBreakout,
        currentSetupIsShort: provisionalIsShort,
        evalIndex: closedEntryCandles.length - 1,
        atr: a15m.snapshot.atr14,
        ema9: a15m.ema9Val,
        ema21: a15m.ema21Val,
        ema50: a15m.ema50Val,
        ema200: a15m.ema200Val,
        liquidity: a15m.liquidity,
        fibonacci,
        vwap,
        priceAction: a15m.priceAction,
        mtfStatuses: mtfStatusesForConf,
        rsiDivergence: a15m.rsiDivergence
    });

    // Causal exhaustion set on higher timeframes (1h, 4h, 1d)
    const exhaustedTimeframes = new Set<string>();
    for (const tf of ["1h", "4h", "1d"] as const) {
        const lc = htfLifecycles[tf];
        const liq = htfLiquidities[tf];
        if (!lc) continue;
        const sweep = liq?.latestSweep;
        const hasStructuralHtfSweep = sweep && sweep.confirmedByClose && sweep.sweepBarAge <= 5 &&
            isStructuralOrSignificantSweepPool(String(sweep.poolType), sweep.wickDepthAtr);
        if (
            lc.stage === TrendLifecycleStage.TREND_EXHAUSTION ||
            lc.stage === TrendLifecycleStage.EXHAUSTED_TREND ||
            lc.stage === TrendLifecycleStage.REVERSAL_CONFIRMED ||
            lc.stage === TrendLifecycleStage.REVERSAL_NEW_TREND ||
            (lc.exhaustionScore >= 52 && (lc.hasChochShift || lc.hasRsiOrMacdDivergence || hasStructuralHtfSweep))
        ) {
            exhaustedTimeframes.add(tf);
        }
    }

    const tlBreak = detectCausalTrendlineBreak(
        "15m",
        closedEntryCandles,
        a15m.causalStructure.pivotHighs,
        a15m.causalStructure.pivotLows,
        a15m.snapshot.atr14
    );
    const priceVsEma20Pct = a15m.ema20Val > 0 ? ((entryPrice - a15m.ema20Val) / a15m.ema20Val) * 100.0 : 0.0;
    const momentumSnapshot: MomentumVolumeSnapshot = {
        rsi14: a15m.snapshot.rsi14,
        macdHist: a15m.snapshot.macdHist,
        prevMacdHist: a15m.prevMacdHist,
        priceVsEma20Pct,
        volumeRatio: a15m.snapshot.volumeRatio,
        rsiDivergence: String(a15m.rsiDivergence)
    };

    let effectiveHistoricalReport: HistoricalIntelligenceReport | null = historicalReport;
    if (!effectiveHistoricalReport && closedEntryCandles.length >= 60) {
        try {
            effectiveHistoricalReport = new HistoricalIntelligenceCoordinator().analyze(
                cleanSymbol,
                "15m",
                closedEntryCandles,
                DirectionalBias.NEUTRAL,
                TrendLifecycleStage.ACTIVE_TREND,
                undefined,
                nowMillis,
                isSpotFallback ? "BINANCE_VISION_SPOT_FALLBACK" : "LIVE_BINANCE_FUTURES"
            );
        } catch {
            effectiveHistoricalReport = null;
        }
    }

    const chartPatterns = a15m.patternReport.chartPatterns;
    const adaptivePreResult = selectStrategyAndAssess({
        entryTimeframe: "15m",
        orderedTimeframes: orderedTfs,
        closedEntryCandles,
        ema20: a15m.ema20Series,
        ema50: a15m.ema50Series,
        atr14: a15m.atr14Series,
        rsi14: a15m.rsi14Series,
        macdHist: a15m.macdHistSeries,
        volumeSma20: a15m.volumeSma20,
        adxSeries: a15m.adxSeries,
        evalIndex: closedEntryCandles.length - 1,
        statusesByTimeframe: statusesForAdaptive,
        structuresByTimeframe: marketStructuresMap,
        liquidityByTimeframe: liquidityByTf,
        regimeReport: a15m.regimeReport,
        entryStructure: a15m.structure,
        entryLiquidity: a15m.liquidity,
        entryPa: a15m.priceAction,
        momentumReport: momentumSnapshot,
        zoneReport: a15m.zoneReport,
        failedBreakout,
        fibonacci,
        vwap,
        orderFlow: orderFlowAnalysis,
        openInterest: openInterestAnalysis,
        preTrendReversal: preReversalAnalysis,
        rsiDivergence: rsiDivNumeric,
        previousReversalState,
        triggerResolver: (isShortOpt) => {
            const optChart =
                chartPatterns.find(p => p.directionIsShort === isShortOpt && (p.state === "CONFIRMED_BREAKOUT" || p.state === "RETESTING_BREAKOUT")) ??
                chartPatterns.find(p => p.state === "CONFIRMED_BREAKOUT" || p.state === "RETESTING_BREAKOUT") ??
                null;
            const optPatternReport: PatternDetectionReport = {
                ...a15m.patternReport,
                primaryConfirmedPattern: optChart
            };
            const optTlStructure = tlBreak !== null && tlBreak.brokenAbove === !isShortOpt;
            const optTlAligned = optTlStructure && tlBreak!.barAge <= 3;
            return resolveEntryTrigger(
                isShortOpt,
                a15m.priceAction,
                a15m.liquidity,
                optPatternReport,
                a15m.structure,
                "15m",
                optTlAligned,
                tlBreak?.description ?? null
            );
        },
        mainTrendTimeframe: "4h",
        confirmTimeframe: "1h",
        exhaustedTimeframes,
        historicalReport: effectiveHistoricalReport
    });

    const selectedStrategy = adaptivePreResult.selectedStrategy;
    const candidateIsShort = adaptivePreResult.candidateIsShort;
    const hasMtfConsensus = (!candidateIsShort && bullishMtf && !bearishMtf) ||
        (candidateIsShort && bearishMtf && !bullishMtf);
    const adaptiveMtfAllows = adaptivePreResult.mtfAssessment.allowsCandidate &&
        !adaptivePreResult.mtfAssessment.conflictBlocksStrategy;

    const primaryConfirmedPattern =
        chartPatterns.find(p => p.directionIsShort === candidateIsShort && (p.state === "CONFIRMED_BREAKOUT" || p.state === "RETESTING_BREAKOUT")) ??
        chartPatterns.find(p => p.state === "CONFIRMED_BREAKOUT" || p.state === "RETESTING_BREAKOUT") ??
        null;
    const patternReport: PatternDetectionReport = {
        ...a15m.patternReport,
        primaryConfirmedPattern
    };

    const { totalScore: legacyTotalScore, paScore: legacyPriceActionScore } = computeLegacyCategoryTotalAndPaScore({
        isShort: candidateIsShort,
        macro: s1d,
        mainTrend: s4h,
        confirm: s1h,
        confirmStructure: htfCausalStructures["1h"]?.analysis ?? null,
        entry: a15m
    });

    const supports = a15m.priceAction.swingLows.length > 0
        ? a15m.priceAction.swingLows
        : a15m.liquidity.sellSidePools.map(p => p.price);
    const resistances = a15m.priceAction.swingHighs.length > 0
        ? a15m.priceAction.swingHighs
        : a15m.liquidity.buySidePools.map(p => p.price);
    const invAnchor = !candidateIsShort
        ? a15m.structure.externalSwingLow ?? a15m.structure.lastSwingLow
        : a15m.structure.externalSwingHigh ?? a15m.structure.lastSwingHigh;
    const idealEntryZone: [number, number] | null = !candidateIsShort
        ? (a15m.zoneReport.nearestSupportZone ? [a15m.zoneReport.nearestSupportZone.lowPrice, a15m.zoneReport.nearestSupportZone.highPrice] : null)
        : (a15m.zoneReport.nearestResistanceZone ? [a15m.zoneReport.nearestResistanceZone.lowPrice, a15m.zoneReport.nearestResistanceZone.highPrice] : null);

    const candidatePlan = isSpotFallback
        ? null
        : buildLayeredTradePlan(
            !candidateIsShort ? "CONFIRMED_LONG" : "CONFIRMED_SHORT",
            entryPrice,
            a15m.snapshot.atr14,
            supports,
            resistances,
            fundingRate,
            1.5,
            1.5,
            a15m.zoneReport.zones,
            primaryConfirmedPattern,
            invAnchor,
            adaptivePreResult.contextualRegimeReport.regime,
            fibonacci,
            idealEntryZone
        );

    const tfPriceActionMap: Record<string, PriceActionSetup> = {};
    if (htfPriceActions["1h"]) tfPriceActionMap["1h"] = htfPriceActions["1h"]!;
    if (htfPriceActions["4h"]) tfPriceActionMap["4h"] = htfPriceActions["4h"]!;
    if (htfPriceActions["1d"]) tfPriceActionMap["1d"] = htfPriceActions["1d"]!;

    const isTrendFollowing = selectedStrategy === AdaptiveStrategyType.BULLISH_TREND_FOLLOWING ||
        selectedStrategy === AdaptiveStrategyType.BEARISH_TREND_FOLLOWING;

    const obstacleAssessment = assessStructuralObstacles(
        candidateIsShort,
        "15m",
        entryPrice,
        a15m.snapshot.atr14,
        a15m.snapshot.volumeRatio,
        candidatePlan,
        a15m.priceAction,
        tfPriceActionMap,
        1.5,
        1.5,
        0.05,
        0.03,
        0.01,
        selectedStrategy,
        adaptivePreResult.contextualRegimeReport.regime,
        adaptivePreResult.lifecycleReport.stage
    );

    const confirmationResult = evaluateAdvancedConfirmation({
        candidateIsShort,
        hasMtfConsensus,
        entryTimeframe: "15m",
        structure: a15m.structure,
        liquidity: a15m.liquidity,
        orderFlow: orderFlowAnalysis,
        vwap,
        openInterest: openInterestAnalysis,
        entryStatus: mtfStatusesForConf["15m"],
        prevMacdHist: a15m.prevMacdHist,
        rsiDivergence: a15m.rsiDivergence,
        mtfStatuses: mtfStatusesForConf,
        strategyType: selectedStrategy,
        allowContextualCountertrend: adaptiveMtfAllows,
        regime: adaptivePreResult.contextualRegimeReport.regime
    });

    const v5m = optionalCandles5mRaw
        ? validateMarketData(cleanSymbol, "5m", optionalCandles5mRaw, nowMillis, allowStaleHistorical, true)
        : null;
    const optionalTimingLiveAndValid = Boolean(
        v5m &&
        v5m.isValid &&
        !v5m.isStale &&
        v5m.closedCandles.length >= 25
    );
    const a5m = optionalTimingLiveAndValid ? analyzeSingleTimeframe("5m", v5m!.closedCandles) : null;
    const optionalTimingNote: string | null = !optionalTimingLiveAndValid
        ? "Optional 5m timing unavailable or stale — timing precision degraded (non-blocking)"
        : null;
    const optionalTimingOk = !a5m
        ? true
        : !candidateIsShort
        ? (!isBearishBias(a5m.snapshot.trendBias) &&
            (v5m!.closedCandles[v5m!.closedCandles.length - 1].close >= v5m!.closedCandles[v5m!.closedCandles.length - 1].open || a5m.snapshot.macdHist > 0) &&
            a5m.snapshot.rsi14 < 76)
        : (!isBullishBias(a5m.snapshot.trendBias) &&
            (v5m!.closedCandles[v5m!.closedCandles.length - 1].close <= v5m!.closedCandles[v5m!.closedCandles.length - 1].open || a5m.snapshot.macdHist < 0) &&
            a5m.snapshot.rsi14 > 24);

    const slDistPct = candidatePlan && candidatePlan.entryPrice > 0
        ? (Math.abs(candidatePlan.entryPrice - candidatePlan.stopLoss) / candidatePlan.entryPrice) * 100
        : 0;
    const slValid = candidatePlan !== null && slDistPct >= 0.35 && slDistPct <= 5.5;
    const minNetRr = 1.5;
    const rrOk = candidatePlan !== null && (
        candidatePlan.supportedTakeProfitCount >= 2
            ? (candidatePlan.netRiskRewardTp2 >= minNetRr && candidatePlan.netRiskRewardTp1 >= 1.05)
            : candidatePlan.netRiskRewardTp1 >= minNetRr
    );
    const lifecycleBlocksContinuation = isTrendFollowing && adaptivePreResult.lifecycleReport.blocksNewContinuation;
    const obstacleReject = obstacleAssessment.decision === ObstacleDecision.REJECT ||
        (!obstacleAssessment.passed && obstacleAssessment.decision !== ObstacleDecision.WAIT);
    const obstacleWait = obstacleAssessment.decision === ObstacleDecision.WAIT;

    // Read-only Adaptive & Hard Safety Telemetry projection (NO legacy strict gate overrides)
    const gates: SignalGateResult[] = [];
    const isCountertrendStrategy = selectedStrategy === AdaptiveStrategyType.BULLISH_REVERSAL ||
        selectedStrategy === AdaptiveStrategyType.BEARISH_REVERSAL;
    const adaptiveMtfStrictAllows = adaptiveMtfAllows && !adaptivePreResult.mtfAssessment.requiresWait;

    const gate1Passed = !isSpotFallback && allDataIssues.length === 0;
    gates.push({
        gateNumber: 1,
        name: "Market Data & Futures Feed (Hard Safety)",
        passed: gate1Passed,
        reason: isSpotFallback
            ? "Spot mirror fallback active — USD-M Futures perpetual signals disabled"
            : gate1Passed
            ? "All 4 timeframes passed closed-bar/gap/freshness checks"
            : allDataIssues[0]
    });

    const regimeOk = adaptivePreResult.contextualRegimeReport.regime !== "UNCLASSIFIED_INSUFFICIENT_DATA" &&
        !lifecycleBlocksContinuation;
    gates.push({
        gateNumber: 2,
        name: `Market Regime & Lifecycle (${adaptivePreResult.contextualRegimeReport.regime})`,
        passed: regimeOk,
        reason: regimeOk
            ? `${ADAPTIVE_STRATEGY_META[selectedStrategy].label} in ${adaptivePreResult.lifecycleReport.stage}`
            : `Regime/Lifecycle (${adaptivePreResult.lifecycleReport.stage}) restricts new continuation`
    });

    const strategyAligned = adaptiveMtfStrictAllows && adaptivePreResult.strategyConfirmationBlocks.length === 0 && optionalTimingOk;
    gates.push({
        gateNumber: 3,
        name: `Adaptive MTF Role Hierarchy (${ADAPTIVE_STRATEGY_META[selectedStrategy].code})`,
        passed: strategyAligned,
        reason: strategyAligned
            ? (optionalTimingNote
                ? `${adaptivePreResult.mtfAssessment.explanation} (${optionalTimingNote})`
                : adaptivePreResult.mtfAssessment.explanation)
            : (!optionalTimingOk
                ? "Optional 5m entry timing disagrees with setup direction"
                : (adaptivePreResult.strategyConfirmationBlocks[0]?.message ?? adaptivePreResult.mtfAssessment.explanation))
    });

    const last15mCandle = closedEntryCandles[closedEntryCandles.length - 1];
    const candleClosedOk = allowStaleHistorical || last15mCandle.closeTime <= nowMillis;
    const isStrictBullBar = last15mCandle.close > last15mCandle.open;
    const isStrictBearBar = last15mCandle.close < last15mCandle.open;
    const directionalClose = !candidateIsShort
        ? (isStrictBullBar || entryPrice > a15m.ema21Val)
        : (isStrictBearBar || entryPrice < a15m.ema21Val);
    gates.push({
        gateNumber: 4,
        name: "Closed 15m Timing Integrity (Hard Safety)",
        passed: candleClosedOk && directionalClose,
        reason: !candleClosedOk
            ? "Latest 15m candle has not closed"
            : directionalClose
            ? "Evaluated strictly on closed 15m candle"
            : "Closed 15m bar failed directional close filter"
    });

    const reversalMomentumLift = isCountertrendStrategy && (
        !candidateIsShort
            ? ((a15m.snapshot.macdHist > 0 || (a15m.snapshot.macdHist > a15m.prevMacdHist && a15m.rsiDivergence === RsiDivergenceType.BULLISH)) &&
                a15m.snapshot.rsi14 >= 24 && a15m.snapshot.rsi14 <= 68)
            : ((a15m.snapshot.macdHist < 0 || (a15m.snapshot.macdHist < a15m.prevMacdHist && a15m.rsiDivergence === RsiDivergenceType.BEARISH)) &&
                a15m.snapshot.rsi14 >= 32 && a15m.snapshot.rsi14 <= 76)
    );
    const momOk = reversalMomentumLift || (
        !candidateIsShort
            ? (a15m.snapshot.macdHist > 0 && a15m.snapshot.rsi14 >= 42 && a15m.snapshot.rsi14 <= 70)
            : (a15m.snapshot.macdHist < 0 && a15m.snapshot.rsi14 >= 30 && a15m.snapshot.rsi14 <= 58)
    );
    gates.push({
        gateNumber: 5,
        name: "Strategy Momentum & Weighting",
        passed: momOk,
        reason: momOk
            ? `MACD Hist aligned & RSI ${a15m.snapshot.rsi14.toFixed(1)} • Adaptive score ${adaptivePreResult.weightProfile.normalizedScore}/100`
            : `Weak or exhausted momentum (RSI ${a15m.snapshot.rsi14.toFixed(1)}, MACD Hist ${a15m.snapshot.macdHist.toFixed(4)})`
    });

    const sweep = a15m.liquidity.latestSweep;
    const expectedCandleDir = !candidateIsShort ? CandlestickDirection.BULLISH : CandlestickDirection.BEARISH;
    const paConfirmed = legacyPriceActionScore >= 12 ||
        primaryConfirmedPattern !== null ||
        patternReport.candlestickPatterns.some(
            p => p.patternState === CandlestickPatternState.CONFIRMED_PATTERN && p.direction === expectedCandleDir && p.qualityScore >= 72
        ) ||
        adaptivePreResult.entryTriggerType !== "NONE";

    gates.push({
        gateNumber: 6,
        name: "Entry Trigger & Price Action",
        passed: paConfirmed,
        reason: paConfirmed
            ? (adaptivePreResult.entryTriggerDetail || a15m.priceAction.details[1] || "Confirmed PA / structure trigger")
            : "No confirmed breakout, retest, sweep reclaim, or S&R rejection"
    });

    const atrPct = (a15m.snapshot.atr14 / entryPrice) * 100;
    const lcStage = adaptivePreResult.lifecycleReport.stage;
    const extBlockedByLifecycle = lifecycleBlocksContinuation ||
        ((lcStage === TrendLifecycleStage.TREND_EXHAUSTION ||
            lcStage === TrendLifecycleStage.EXHAUSTED_TREND ||
            lcStage === TrendLifecycleStage.MATURE_TREND) &&
            Math.abs(adaptivePreResult.lifecycleReport.extensionAtr) >= 2.2);
    const extAcceptable = !extBlockedByLifecycle && atrPct >= 0.15 && atrPct <= 6.5 && a15m.bbWidthPct <= 14.0;
    gates.push({
        gateNumber: 7,
        name: "Volatility & Lifecycle Extension",
        passed: extAcceptable,
        reason: extAcceptable
            ? `ADX ${a15m.snapshot.adx14.toFixed(1)}, ATR ${atrPct.toFixed(2)}%, Ext ${Math.abs(adaptivePreResult.lifecycleReport.extensionAtr).toFixed(2)}x ATR`
            : `Overextended ${Math.abs(adaptivePreResult.lifecycleReport.extensionAtr).toFixed(2)}x ATR in ${adaptivePreResult.lifecycleReport.stage}`
    });

    gates.push({
        gateNumber: 8,
        name: "Structural Stop-Loss Bounds (Hard Safety)",
        passed: slValid,
        reason: slValid
            ? `SL distance ${slDistPct.toFixed(2)}% within [0.35%, 5.5%]`
            : (candidatePlan === null ? "Trade plan unavailable or geometrically invalid" : `SL distance ${slDistPct.toFixed(2)}% violates [0.35%, 5.5%] bounds`)
    });

    gates.push({
        gateNumber: 9,
        name: "Minimum Net Risk-to-Reward (Hard Safety)",
        passed: rrOk,
        reason: rrOk
            ? `Net TP1 ${candidatePlan!.netRiskRewardTp1.toFixed(2)}R • TP2 ${candidatePlan!.netRiskRewardTp2.toFixed(2)}R >= ${minNetRr.toFixed(1)}R`
            : `Net TP1 ${candidatePlan?.netRiskRewardTp1.toFixed(2) ?? "0.00"}R / TP2 ${candidatePlan?.netRiskRewardTp2.toFixed(2) ?? "0.00"}R (min ${minNetRr.toFixed(1)}R) insufficient after fees/slippage/funding`
    });

    const divConflict = !isCountertrendStrategy && (
        (!candidateIsShort && a15m.rsiDivergence === RsiDivergenceType.BEARISH) ||
        (candidateIsShort && a15m.rsiDivergence === RsiDivergenceType.BULLISH)
    );
    const fundingConflict = !isSpotFallback && fundingRate !== null && (
        (!candidateIsShort && fundingRate >= 0.0008) ||
        (candidateIsShort && fundingRate <= -0.0008)
    );
    const opposingSweepTrap = sweep !== null &&
        sweep.confirmedByClose &&
        sweep.sweepBarAge <= 2 &&
        ((!candidateIsShort && !sweep.isBullishReclaim) || (candidateIsShort && sweep.isBullishReclaim));
    const primaryConflict = confirmationResult.conflictReasons.find(
        (c) => !c.startsWith("Multi-Timeframe alignment") && !c.startsWith("Institutional weighted confirmation")
    ) ?? null;
    const noContradiction = !divConflict && !fundingConflict && !opposingSweepTrap && obstacleAssessment.passed && primaryConflict === null;
    gates.push({
        gateNumber: 10,
        name: "Structural Obstacle & Trap Check",
        passed: noContradiction,
        reason: divConflict ? "Opposing RSI divergence detected on 15m"
            : fundingConflict ? "Extreme crowded perpetual funding rate against direction"
            : opposingSweepTrap ? `Confirmed opposing ${sweep!.poolType} sweep trap`
            : !obstacleAssessment.passed ? obstacleAssessment.reason
            : primaryConflict !== null ? primaryConflict
            : `Clear (${obstacleAssessment.decision}) • ${obstacleAssessment.reason}`
    });

    const trendReversal = analyzeReversalDetection({
        symbol: cleanSymbol,
        timeframe: "15m",
        candles: closedEntryCandles,
        rsi: a15m.snapshot.rsi14,
        prevRsi: a15m.prevRsi,
        macdHist: a15m.snapshot.macdHist,
        prevMacdHist: a15m.prevMacdHist,
        volumeRatio: a15m.snapshot.volumeRatio,
        marketStructure: a15m.structure,
        failedBreakout,
        currentSetupIsShort: candidateIsShort,
        evalIndex: closedEntryCandles.length - 1,
        atr: a15m.snapshot.atr14,
        ema9: a15m.ema9Val,
        ema21: a15m.ema21Val,
        ema50: a15m.ema50Val,
        ema200: a15m.ema200Val,
        liquidity: a15m.liquidity,
        fibonacci,
        vwap,
        priceAction: a15m.priceAction,
        mtfStatuses: mtfStatusesForConf,
        rsiDivergence: a15m.rsiDivergence
    });

    const preTimingScoreEstimate = isTrendFollowing
        ? clamp(legacyTotalScore, 0, 100)
        : clamp(
            Math.max(
                clamp(
                    legacyTotalScore + (adaptiveMtfAllows && adaptivePreResult.entryTriggerType !== "NONE" ? 18 : 0),
                    0,
                    100
                ),
                adaptivePreResult.weightProfile.normalizedScore
            ),
            0,
            100
        );

    const hardSafetyFirewallPassed = !isSpotFallback &&
        allDataIssues.length === 0 &&
        slValid &&
        rrOk &&
        !trendReversal.invalidationTriggered &&
        !obstacleReject &&
        !lifecycleBlocksContinuation;

    const highAccuracyScorePassed = (preTimingScoreEstimate >= 80 || obstacleWait) &&
        confirmationResult.signalQualityFilterPassed &&
        !trendReversal.invalidationTriggered;

    const smartEntryTiming = analyzeSmartEntryTiming({
        symbol: cleanSymbol,
        timeframe: "15m",
        candles: closedEntryCandles,
        isShort: candidateIsShort,
        entryPrice,
        atr: a15m.snapshot.atr14,
        ema9Val: a15m.ema9Val,
        ema21Val: a15m.ema21Val,
        ema50Val: a15m.ema50Val,
        ema200Val: a15m.ema200Val,
        entryTrendBias: a15m.snapshot.trendBias,
        entryAdx14: a15m.snapshot.adx14,
        fibonacci,
        failedBreakout,
        marketStructure: a15m.structure,
        smc: a15m.smc,
        vwap,
        netTradePlan: candidatePlan,
        volumeRatio: a15m.snapshot.volumeRatio,
        rsi: a15m.snapshot.rsi14,
        macdHist: a15m.snapshot.macdHist,
        nowMillis,
        priceAction: a15m.priceAction,
        liquidity: a15m.liquidity,
        orderFlow: orderFlowAnalysis,
        obstacleAssessment,
        highAccuracyGatesPassed: hardSafetyFirewallPassed,
        hasMtfConsensus,
        highAccuracyScorePassed,
        adaptiveStrategy: selectedStrategy,
        adaptiveMtfAllows,
        lifecycleStage: adaptivePreResult.lifecycleReport.stage
    });

    const hasTrendlineBreakStructure = tlBreak !== null && tlBreak.brokenAbove === !candidateIsShort;
    const hasTrendlineBreakAligned = hasTrendlineBreakStructure && tlBreak!.barAge <= 3;

    const elliottWave = evaluateElliottWave({
        symbol: cleanSymbol,
        entryTimeframe: "15m",
        candlesByTimeframe: { "15m": closedEntryCandles },
        nowMillis,
        allowStaleHistorical,
        marketStructureOverride: a15m.structure,
        htfWaveSnapshots,
        candidateIsShort,
        netRrStopLoss: candidatePlan?.stopLoss ?? null
    });
    const elliottWaveSummary = toCloudElliottWaveSummary(elliottWave);

    const scoringResult = evaluateSetupScoring({
        entryTimeframe: "15m",
        isShort: candidateIsShort,
        hasMtfConsensus,
        dataValid: gate1Passed,
        slValid,
        rrPassed: rrOk,
        regimeReport: adaptivePreResult.contextualRegimeReport,
        mtfSummary,
        entryStructure: a15m.structure,
        entryPa: a15m.priceAction,
        liquidity: a15m.liquidity,
        smc: a15m.smc,
        zoneReport: a15m.zoneReport,
        patternReport,
        failedBreakout,
        obstacleAssessment,
        smartEntryTiming,
        rsi14: a15m.snapshot.rsi14,
        macdHist: a15m.snapshot.macdHist,
        prevMacdHist: a15m.prevMacdHist,
        priceVsEma20Pct,
        volumeRatio: a15m.snapshot.volumeRatio,
        fundingRate,
        netTradePlan: candidatePlan,
        orderFlow: orderFlowAnalysis,
        reversalInvalidated: trendReversal.invalidationTriggered,
        hasTrendlineBreakAligned,
        hasTrendlineBreakStructure,
        trendlineBreakDescription: tlBreak?.description ?? null,
        confirmationConflicts: confirmationResult.conflictReasons,
        scoreThreshold: 80,
        waveConfluenceAdjustment: elliottWave.signalImpact.confluenceAdjustment,
        waveBlocksSignal: elliottWave.signalImpact.waveBlocksSignal,
        adaptivePreResult
    });

    const totalScore = scoringResult.scoreBreakdown.finalScore;
    const effectiveMtfClear = adaptivePreResult.mtfAssessment.allowsCandidate &&
        !adaptivePreResult.mtfAssessment.conflictBlocksStrategy &&
        !adaptivePreResult.mtfAssessment.requiresWait &&
        optionalTimingOk;
    const strategyBlocksClear = adaptivePreResult.strategyConfirmationBlocks.length === 0 &&
        !lifecycleBlocksContinuation;

    const hardSafetyOk = !isSpotFallback &&
        allDataIssues.length === 0 &&
        slValid &&
        rrOk &&
        obstacleAssessment.decision === ObstacleDecision.PASS &&
        confirmationResult.signalQualityFilterPassed &&
        !trendReversal.invalidationTriggered &&
        !elliottWave.signalImpact.waveBlocksSignal;

    const timingReady = smartEntryTiming.timingState === SmartEntryTimingState.ENTER_NOW;
    const layeredClear = scoringResult.scoreBreakdown.hardRejections.length === 0 &&
        (scoringResult.finalOutcome === FinalSignalOutcome.CONFIRMED_LONG ||
            scoringResult.finalOutcome === FinalSignalOutcome.CONFIRMED_SHORT);

    const allGatesPassed = hardSafetyOk &&
        effectiveMtfClear &&
        strategyBlocksClear &&
        totalScore >= 80 &&
        timingReady &&
        layeredClear;

    const rejectionReasons: string[] = [];
    if (!allGatesPassed) {
        scoringResult.scoreBreakdown.hardRejections.forEach(hr => rejectionReasons.push(`Safety/Reject: ${hr}`));
        adaptivePreResult.strategyConfirmationBlocks.forEach(b => rejectionReasons.push(`${selectedStrategy}: ${b.message}`));
        if (!effectiveMtfClear) {
            rejectionReasons.push(adaptivePreResult.mtfAssessment.explanation);
        }
        if (lifecycleBlocksContinuation) {
            rejectionReasons.push(`Trend Lifecycle (${adaptivePreResult.lifecycleReport.stage}) blocks late continuation entry.`);
        }
        if (!obstacleAssessment.passed) {
            rejectionReasons.push(obstacleAssessment.reason);
        }
        if (!slValid) {
            rejectionReasons.push(candidatePlan === null ? "Missing structural Stop-Loss / Trade Plan" : `SL distance ${slDistPct.toFixed(2)}% outside [0.35%, 5.5%]`);
        } else if (!rrOk) {
            rejectionReasons.push(`Net R:R after fees/slippage/funding below ${minNetRr.toFixed(1)}R minimum`);
        }
        if (totalScore < 80) rejectionReasons.push(`Adaptive Quantitative Score ${totalScore}/100 below 80 threshold`);
        if (!confirmationResult.signalQualityFilterPassed) {
            confirmationResult.conflictReasons.forEach(c => {
                if (!rejectionReasons.some(r => r.includes(c))) rejectionReasons.push(c);
            });
        }
        if (trendReversal.invalidationTriggered) {
            rejectionReasons.push(trendReversal.invalidationReason ?? "Setup invalidated by confirmed trend reversal");
        }
        if (elliottWave.signalImpact.waveBlocksSignal && elliottWave.signalImpact.blockReason) {
            rejectionReasons.push(elliottWave.signalImpact.blockReason);
        }
        if (!timingReady) {
            rejectionReasons.push(`Smart Entry Timing (${smartEntryTiming.timingState}, ${smartEntryTiming.entryQualityScore}/100): ${smartEntryTiming.confirmationCondition}`);
        }
    }

    const decision: "CONFIRMED_LONG" | "CONFIRMED_SHORT" | "NO_TRADE" = allGatesPassed
        ? (!candidateIsShort ? "CONFIRMED_LONG" : "CONFIRMED_SHORT")
        : "NO_TRADE";

    const finalOutcome: FinalSignalOutcome =
        decision === "CONFIRMED_LONG" ? FinalSignalOutcome.CONFIRMED_LONG
        : decision === "CONFIRMED_SHORT" ? FinalSignalOutcome.CONFIRMED_SHORT
        : (scoringResult.finalOutcome === FinalSignalOutcome.CONFIRMED_LONG || scoringResult.finalOutcome === FinalSignalOutcome.CONFIRMED_SHORT)
        ? ((adaptivePreResult.mtfAssessment.requiresWait || obstacleWait || !timingReady) &&
            !adaptivePreResult.mtfAssessment.conflictBlocksStrategy &&
            !obstacleReject &&
            !isSpotFallback &&
            allDataIssues.length === 0
            ? FinalSignalOutcome.WAIT
            : FinalSignalOutcome.NO_TRADE)
        : scoringResult.finalOutcome;

    const waitCondition = finalOutcome === FinalSignalOutcome.WAIT
        ? (scoringResult.waitMissingConfirmation ??
            (obstacleWait ? obstacleAssessment.reason : adaptivePreResult.mtfAssessment.requiresWait ? adaptivePreResult.mtfAssessment.explanation : smartEntryTiming.confirmationCondition))
        : null;

    const signalQuality: "ELITE" | "HIGH" | "MODERATE" | "LOW" | "NONE" =
        decision === "NO_TRADE" ? "NONE"
        : totalScore >= 90 ? "ELITE"
        : totalScore >= 80 ? "HIGH"
        : totalScore >= 65 ? "MODERATE"
        : "LOW";

    const invalidationCondition = candidatePlan?.invalidationCondition ??
        `${!candidateIsShort ? "Closed bar below swing low" : "Closed bar above swing high"} ${invAnchor ? invAnchor.toFixed(4) : "structure anchor"}`;

    const signalReason = decision !== "NO_TRADE"
        ? `${scoringResult.entryTriggerDetail} • ${ADAPTIVE_STRATEGY_META[selectedStrategy].label} • ${confirmationResult.explanation.tradeVerdictReason}`
        : (waitCondition ?? rejectionReasons[0] ?? "Setup conditions not satisfied");

    const scoreSummary = `${totalScore}/100 (raw ${scoringResult.scoreBreakdown.rawScore} - ${scoringResult.scoreBreakdown.totalPenalty} pen) • ${scoringResult.scoreBreakdown.categories.map(c => `${c.category}:${c.score}/${c.maxScore}`).join(" | ")}`;

    const timeframeSummary = (["1d", "4h", "1h", "15m"] as const)
        .filter(tf => Boolean(tfSnapshots[tf]))
        .map(tf => `${tf}:${tfSnapshots[tf]!.trendBias}/${tfSnapshots[tf]!.marketStructure}`)
        .join(" | ");

    const adaptiveReport = finalizeDecisionReport({
        preResult: adaptivePreResult,
        isSpotFallback,
        noDataIssues: allDataIssues.length === 0,
        candidatePlan,
        obstacleAssessment,
        smartEntryTiming,
        trendReversal,
        confirmationConflicts: confirmationResult.conflictReasons,
        elliottBlocksSignal: elliottWave.signalImpact.waveBlocksSignal,
        elliottBlockReason: elliottWave.signalImpact.blockReason,
        finalOutcome,
        missingConfirmations: rejectionReasons.slice(0, 6),
        closedCandleTimeMillis: last15mCandle.closeTime,
        entryTimeframe: "15m",
        minNetRr,
        momentumReport: momentumSnapshot
    });

    const institutionalContext: InstitutionalContextMetrics = {
        closedCandleTimesMs: {
            ...(tfSnapshots["1d"] ? { "1d": tfSnapshots["1d"]!.closedAtMillis } : {}),
            ...(tfSnapshots["4h"] ? { "4h": tfSnapshots["4h"]!.closedAtMillis } : {}),
            ...(tfSnapshots["1h"] ? { "1h": tfSnapshots["1h"]!.closedAtMillis } : {}),
            "15m": a15m.snapshot.closedAtMillis
        },
        emaAlignmentByTf: {
            "15m": {
                ema9: a15m.ema9Val,
                ema20: a15m.ema20Val,
                ema21: a15m.ema21Val,
                ema50: a15m.ema50Val,
                ema200: a15m.ema200Val
            }
        },
        rsiDivergence15m: String(a15m.rsiDivergence),
        mtfStructure: {
            overallBias: mtfReport.overallStructuralBias,
            alignmentScore: mtfReport.alignmentScore,
            hasMajorConflict: mtfReport.hasMajorConflict,
            hasModerateConflict: mtfReport.hasModerateConflict,
            conflicts: mtfReport.conflicts.slice(0, 3).map(c => c.description)
        },
        liquidity: {
            buySidePools: a15m.liquidity.buySidePools.slice(0, 3).map(p => p.price),
            sellSidePools: a15m.liquidity.sellSidePools.slice(0, 3).map(p => p.price),
            equalHighsCount: a15m.liquidity.equalHighs.length,
            equalLowsCount: a15m.liquidity.equalLows.length,
            latestSweep: a15m.liquidity.latestSweep
                ? {
                    poolType: String(a15m.liquidity.latestSweep.poolType),
                    isBullishReclaim: a15m.liquidity.latestSweep.isBullishReclaim,
                    confirmedByClose: a15m.liquidity.latestSweep.confirmedByClose,
                    barAge: a15m.liquidity.latestSweep.sweepBarAge
                }
                : null
        },
        smc: {
            orderBlocksSummary: a15m.smc.activeOrderBlocks.slice(0, 3).map(ob => `${ob.direction} OB [${ob.lowPrice.toFixed(4)}..${ob.highPrice.toFixed(4)}]`),
            fvgSummary: a15m.smc.activeFvgs.slice(0, 3).map(f => `${f.direction} FVG [${f.lowPrice.toFixed(4)}..${f.highPrice.toFixed(4)}]`),
            supplyDemandSummary: [
                ...a15m.smc.demandZones.slice(0, 2).map(z => `DEMAND [${z.lowPrice.toFixed(4)}..${z.highPrice.toFixed(4)}]`),
                ...a15m.smc.supplyZones.slice(0, 2).map(z => `SUPPLY [${z.lowPrice.toFixed(4)}..${z.highPrice.toFixed(4)}]`)
            ]
        },
        vwap: {
            priceVsVwapPct: vwap.valid ? vwap.priceDistancePct : null,
            reaction: vwap.valid ? vwap.explanation : null
        },
        orderFlow: {
            direction: orderFlowAnalysis.direction,
            dataQuality: orderFlowAnalysis.dataQuality,
            summary: orderFlowAnalysis.explanation
        },
        openInterest: {
            latestOi: openInterestAnalysis.latestOpenInterest,
            fundingRate,
            trend: openInterestAnalysis.regime
        },
        failedBreakout: {
            detected: failedBreakout.latestEvent !== null,
            type: failedBreakout.latestEvent?.type ?? null,
            barAge: failedBreakout.latestEvent?.ageBars ?? null
        },
        structure15m: {
            state: a15m.structure.state,
            latestBos: a15m.structure.latestBos?.type ?? null,
            latestChoch: a15m.structure.latestChoch?.type ?? null,
            lastSwingHigh: a15m.structure.lastSwingHigh,
            lastSwingLow: a15m.structure.lastSwingLow,
            supports: supports.slice(0, 4),
            resistances: resistances.slice(0, 4)
        },
        btcContext: null,
        adaptiveIntelligence: {
            selectedStrategy: adaptiveReport.selectedStrategy,
            regime: adaptiveReport.regime,
            regimeConfidence: adaptiveReport.regimeConfidence,
            directionalBias: adaptiveReport.directionalBias,
            volatilityCondition: adaptiveReport.volatilityCondition,
            trendStrength: adaptiveReport.trendStrength,
            lifecycleStage: adaptiveReport.lifecycleReport.stage,
            reversalState: adaptiveReport.lifecycleReport.reversalState,
            exhaustionScore: adaptiveReport.lifecycleReport.exhaustionScore,
            mtfMode: adaptiveReport.mtfAssessment.mode,
            mtfAllowsCandidate: adaptiveReport.mtfAssessment.allowsCandidate,
            mtfRequiresWait: adaptiveReport.mtfAssessment.requiresWait,
            strategyConfidence: adaptiveReport.strategyConfidence,
            lateEntryDetected: adaptiveReport.lateEntryDetected,
            blockCodes: adaptiveReport.blockReasons.map(b => b.code),
            summary: adaptiveReport.summary
        },
        historicalEvidence: effectiveHistoricalReport
            ? (() => {
                const sim = effectiveHistoricalReport.patternSimilarity;
                const out = effectiveHistoricalReport.outcomeValidation ?? null;
                const impact = adaptiveReport.historicalEvidenceImpact ?? null;
                const insuf = effectiveHistoricalReport.evidenceReliability === "INSUFFICIENT_DATA";
                const outValid = out !== null && !(out.insufficientData ?? out.totalTradesAnalyzed <= 0) && out.totalTradesAnalyzed > 0;
                const simValid = !(sim.insufficientData ?? false) && sim.sampleSize > 0;
                return {
                    evidenceVersion: effectiveHistoricalReport.evidenceVersion ?? "hist-v2.0",
                    provenance: effectiveHistoricalReport.dataProvenance ?? "LIVE_BINANCE_FUTURES",
                    reliability: effectiveHistoricalReport.evidenceReliability,
                    validatedCandlesCount: effectiveHistoricalReport.totalHistoricalCandles,
                    coverageDays: effectiveHistoricalReport.coverageDays,
                    gapsDetectedCount: effectiveHistoricalReport.gapsDetectedCount ?? 0,
                    missingCandlesCount: effectiveHistoricalReport.missingCandlesCount ?? 0,
                    corruptCandlesFiltered: effectiveHistoricalReport.corruptCandlesFiltered ?? 0,
                    sampleSize: outValid && out ? Math.max(sim.sampleSize, out.totalTradesAnalyzed) : sim.sampleSize,
                    bullishContinuationProbPct: simValid ? sim.bullishContinuationProbabilityPct : null,
                    bearishContinuationProbPct: simValid ? sim.bearishContinuationProbabilityPct : null,
                    reversalProbPct: simValid ? sim.reversalProbabilityPct : null,
                    outcomeWinRatePct: outValid && out ? out.winRatePct : null,
                    outcomeExpectancyR: outValid && out ? out.expectancyR : null,
                    scoreAdjustment: impact ? impact.scoreAdjustment : null,
                    riskCautionFlag: Boolean(impact?.riskCautionFlag),
                    insufficientData: insuf || (!simValid && !outValid)
                };
            })()
            : null
    };

    return {
        symbol: cleanSymbol,
        timeframe: "15m",
        decision,
        finalOutcome,
        waitCondition,
        confluenceScore: totalScore,
        signalQuality,
        entryPrice,
        stopLoss: candidatePlan?.stopLoss ?? 0,
        tp1: candidatePlan?.takeProfit1 ?? 0,
        tp2: candidatePlan?.takeProfit2 ?? 0,
        tp3: candidatePlan?.takeProfit3 ?? 0,
        netRrTp1: candidatePlan?.netRiskRewardTp1 ?? 0,
        netRrTp2: candidatePlan?.netRiskRewardTp2 ?? 0,
        regime: adaptivePreResult.contextualRegimeReport.regime,
        allGatesPassed,
        gates,
        rejectionReasons: Array.from(new Set(rejectionReasons)),
        candleConfirmationTime: last15mCandle.closeTime,
        tfSnapshots,
        tfCachePayloads: freshCachePayloads,
        tradePlan: decision === "NO_TRADE" ? null : candidatePlan,
        scoreBreakdown: scoringResult.scoreBreakdown,
        obstacleAssessment,
        smartEntryTiming,
        trendReversal,
        elliottWave,
        elliottWaveSummary,
        adaptiveReport,
        institutionalContext,
        entryZoneLow: candidatePlan?.entryZoneLow ?? null,
        entryZoneHigh: candidatePlan?.entryZoneHigh ?? null,
        signalReason,
        invalidationCondition,
        scoreSummary,
        timeframeSummary,
        optionalTimingNote,
        historicalIntelligence: effectiveHistoricalReport,
        historicalEvidenceImpact: adaptiveReport.historicalEvidenceImpact ?? null
    };
}
