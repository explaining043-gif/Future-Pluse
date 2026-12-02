import {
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
import { analyzeMarketStructure, type MarketStructureAnalysis, MarketStructureState } from "./structure.ts";
import {
    analyzeLiquidity,
    analyzeSmartMoney,
    buildZoneLiquidityReport,
    type LiquidityAnalysis,
    type SmartMoneyAnalysis,
    type ZoneLiquidityReport
} from "./zones.ts";
import {
    detectCandlestickPatterns,
    detectChartPatterns,
    type PatternDetectionReport
} from "./patterns.ts";
import { classifyMarketRegime, type MarketRegimeReport } from "./regime.ts";
import { buildLayeredTradePlan, type NetTradePlan } from "./risk.ts";
import {
    evaluateSetupScoring,
    type LayeredScoreBreakdown,
    type MtfStructureSummaryInput
} from "./scoring.ts";
import { validateMarketData, type DataValidationResult, type TimeframeCode } from "./validator.ts";
import { analyzePriceAction, BreakoutDirection, type PriceActionSetup } from "./priceAction.ts";
import { analyzeVwap, type VwapAnalysis } from "./vwap.ts";
import { analyzeFibonacci, type FibonacciAnalysis } from "./fibonacci.ts";
import { detectFailedBreakouts, type FailedBreakoutAnalysis } from "./failedBreakout.ts";
import { assessStructuralObstacles, type StructuralObstacleAssessment } from "./obstacles.ts";
import { analyzeSmartEntryTiming, SmartEntryTimingState, type SmartEntryTimingAnalysis } from "./smartEntry.ts";

export interface SignalGateResult {
    gateNumber: number;
    name: string;
    passed: boolean;
    reason: string;
}

export interface TimeframeAnalysisSnapshot {
    timeframe: string;
    closePrice: number;
    trendBias: "BULLISH" | "BEARISH" | "NEUTRAL";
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
}

export type HtfEvaluationSource =
    | { kind: "candles"; candles: Candle[] }
    | { kind: "cached"; payload: TfCachedPayload };

export interface CloudAnalysisResult {
    symbol: string;
    timeframe: string;
    decision: "CONFIRMED_LONG" | "CONFIRMED_SHORT" | "NO_TRADE";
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
}

interface AnalyzedTimeframeFull {
    snapshot: TimeframeAnalysisSnapshot;
    structure: MarketStructureAnalysis;
    causalStructure: ReturnType<typeof analyzeMarketStructure>;
    liquidity: LiquidityAnalysis;
    smc: SmartMoneyAnalysis;
    zoneReport: ZoneLiquidityReport;
    patternReport: PatternDetectionReport;
    regimeReport: MarketRegimeReport;
    priceAction: PriceActionSetup;
    rsiDivergence: RsiDivergenceType;
    prevRsi: number;
    prevMacdHist: number;
    ema9Val: number;
    ema20Val: number;
    ema21Val: number;
    ema50Val: number;
    ema200Val: number | null;
    volumeSma20: (number | null)[];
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
    const liquidity = analyzeLiquidity(candles, msResult.pivotHighs, msResult.pivotLows, curAtr, lastIdx);
    const smc = analyzeSmartMoney(candles, msResult.pivotHighs, msResult.pivotLows, curAtr, lastIdx);
    const zoneReport = buildZoneLiquidityReport(candles, curAtr, liquidity, smc, lastIdx);

    // Candlestick & Chart Patterns
    const candlePatterns = detectCandlestickPatterns(candles, curAtr, volSma, lastIdx, zoneReport);
    const chartPatterns = detectChartPatterns(candles, timeframe, curAtr, volSma, msResult.pivotHighs, msResult.pivotLows, lastIdx);
    const primaryChart = chartPatterns.find(p => p.state === "CONFIRMED_BREAKOUT" || p.state === "RETESTING_BREAKOUT") || null;
    const patternReport: PatternDetectionReport = {
        chartPatterns,
        candlestickPatterns: candlePatterns,
        primaryConfirmedPattern: primaryChart,
        summary: primaryChart ? primaryChart.summary : (candlePatterns[0] ? candlePatterns[0].kind : "No Confirmed Pattern")
    };

    // Market Regime (8 regimes)
    const regimeReport = classifyMarketRegime(candles, ema20, ema50, ema200, atr, adx, lastIdx);

    // RSI Divergence
    const rsiDivergence = detectSwingRsiDivergence(candles, rsi, atr);

    // Trend determination (exact match to HighAccuracySignalEngine.analyzeTimeframe)
    let trendBias: "BULLISH" | "BEARISH" | "NEUTRAL" = "NEUTRAL";
    if (closePrice > curEma21 && curEma9 > curEma21 && curEma21 > curEma50 &&
        (curEma200 === null || closePrice > curEma200) && curAdx >= 20 && curPlusDi > curMinusDi) {
        trendBias = "BULLISH";
    } else if (closePrice > curEma21 && curEma9 > curEma21 &&
        (curEma21 >= curEma50 || priceAction.structure === MarketStructureState.UPTREND_HH_HL)) {
        trendBias = "BULLISH";
    } else if (closePrice < curEma21 && curEma9 < curEma21 && curEma21 < curEma50 &&
        (curEma200 === null || closePrice < curEma200) && curAdx >= 20 && curMinusDi > curPlusDi) {
        trendBias = "BEARISH";
    } else if (closePrice < curEma21 && curEma9 < curEma21 &&
        (curEma21 <= curEma50 || priceAction.structure === MarketStructureState.DOWNTREND_LH_LL)) {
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

    return {
        snapshot,
        structure: msResult.analysis,
        causalStructure: msResult,
        liquidity,
        smc,
        zoneReport,
        patternReport,
        regimeReport,
        priceAction,
        rsiDivergence,
        prevRsi,
        prevMacdHist,
        ema9Val: curEma9,
        ema20Val: curEma20,
        ema21Val: curEma21,
        ema50Val: curEma50,
        ema200Val: curEma200,
        volumeSma20: volSma
    };
}

function detectCausalTrendlineBreak15m(
    candles: Candle[],
    pivotHighs: [number, number][],
    pivotLows: [number, number][],
    atr: number,
    rightBars = 2
): { brokenAbove: boolean; barAge: number; description: string } | null {
    const evalIndex = candles.length - 1;
    if (evalIndex < 20) return null;
    const safeAtr = Math.max(atr, candles[evalIndex].close * 0.001);
    const confirmedHighs = pivotHighs.filter((p) => p[0] + rightBars <= evalIndex);
    const confirmedLows = pivotLows.filter((p) => p[0] + rightBars <= evalIndex);

    if (confirmedHighs.length >= 2) {
        const h1 = confirmedHighs[confirmedHighs.length - 2];
        const h2 = confirmedHighs[confirmedHighs.length - 1];
        const dx = h2[0] - h1[0];
        if (dx >= 4 && h2[1] < h1[1] - safeAtr * 0.15) {
            const slope = (h2[1] - h1[1]) / dx;
            const startScan = Math.max(h2[0] + rightBars, evalIndex - 4);
            for (let bar = evalIndex; bar >= startScan; bar--) {
                const lineAtBar = h2[1] + slope * (bar - h2[0]);
                const linePrev = h2[1] + slope * (bar - 1 - h2[0]);
                if (lineAtBar > 0 && candles[bar - 1].close <= linePrev + safeAtr * 0.05 && candles[bar].close > lineAtBar + safeAtr * 0.10) {
                    const age = evalIndex - bar;
                    return {
                        brokenAbove: true,
                        barAge: age,
                        description: `15m descending resistance broken upward (${age}b ago)`
                    };
                }
            }
        }
    }

    if (confirmedLows.length >= 2) {
        const l1 = confirmedLows[confirmedLows.length - 2];
        const l2 = confirmedLows[confirmedLows.length - 1];
        const dx = l2[0] - l1[0];
        if (dx >= 4 && l2[1] > l1[1] + safeAtr * 0.15) {
            const slope = (l2[1] - l1[1]) / dx;
            const startScan = Math.max(l2[0] + rightBars, evalIndex - 4);
            for (let bar = evalIndex; bar >= startScan; bar--) {
                const lineAtBar = l2[1] + slope * (bar - l2[0]);
                const linePrev = l2[1] + slope * (bar - 1 - l2[0]);
                if (lineAtBar > 0 && candles[bar - 1].close >= linePrev - safeAtr * 0.05 && candles[bar].close < lineAtBar - safeAtr * 0.10) {
                    const age = evalIndex - bar;
                    return {
                        brokenAbove: false,
                        barAge: age,
                        description: `15m ascending support broken downward (${age}b ago)`
                    };
                }
            }
        }
    }
    return null;
}

function buildMtfSummary(
    snaps: Record<string, TimeframeAnalysisSnapshot>
): MtfStructureSummaryInput {
    const s1d = snaps["1d"];
    const s4h = snaps["4h"];
    const s1h = snaps["1h"];
    const s15m = snaps["15m"];

    const biasVal = (b: "BULLISH" | "BEARISH" | "NEUTRAL"): number =>
        b === "BULLISH" ? 1 : b === "BEARISH" ? -1 : 0;

    const score =
        (s1d ? biasVal(s1d.trendBias) * 3 : 0) +
        (s4h ? biasVal(s4h.trendBias) * 2 : 0) +
        (s15m ? biasVal(s15m.trendBias) : 0);

    const overallBias: MtfStructureSummaryInput["overallBias"] =
        score >= 5 ? "STRONG_BULLISH"
        : score >= 2 ? "BULLISH"
        : score <= -5 ? "STRONG_BEARISH"
        : score <= -2 ? "BEARISH"
        : "NEUTRAL";

    const isOpposing = (h: TimeframeAnalysisSnapshot | undefined, l: TimeframeAnalysisSnapshot | undefined): boolean => {
        if (!h || !l) return false;
        const hBull = h.trendBias === "BULLISH" || h.marketStructure === MarketStructureState.UPTREND_HH_HL;
        const hBear = h.trendBias === "BEARISH" || h.marketStructure === MarketStructureState.DOWNTREND_LH_LL;
        const lBull = l.trendBias === "BULLISH" || l.marketStructure === MarketStructureState.UPTREND_HH_HL;
        const lBear = l.trendBias === "BEARISH" || l.marketStructure === MarketStructureState.DOWNTREND_LH_LL;
        return (h.trendBias === "BULLISH" && l.trendBias === "BEARISH") ||
            (h.trendBias === "BEARISH" && l.trendBias === "BULLISH") ||
            (hBull && !hBear && l.marketStructure === MarketStructureState.DOWNTREND_LH_LL && !lBull) ||
            (hBear && !hBull && l.marketStructure === MarketStructureState.UPTREND_HH_HL && !lBear);
    };

    const hasMajorConflict = isOpposing(s1d, s15m) || isOpposing(s1d, s4h);
    const hasModerateConflict = isOpposing(s4h, s15m);

    const detailsList = [s1d, s4h, s1h, s15m].filter((x): x is TimeframeAnalysisSnapshot => Boolean(x));
    let alignmentScore = 35;
    if (detailsList.length > 0 && overallBias !== "NEUTRAL") {
        const targetBull = overallBias === "STRONG_BULLISH" || overallBias === "BULLISH";
        const aligned = detailsList.filter((d) =>
            (targetBull && d.trendBias === "BULLISH") || (!targetBull && d.trendBias === "BEARISH")
        ).length;
        const base = Math.floor((aligned / detailsList.length) * 100);
        const pen = (hasMajorConflict ? 22 : 0) + (hasModerateConflict ? 10 : 0);
        alignmentScore = Math.max(0, Math.min(100, base - pen));
    }

    return {
        overallBias,
        alignmentScore,
        hasMajorConflict,
        hasModerateConflict,
        conflictSummary: hasMajorConflict ? "Major 1D vs lower TF conflict" : hasModerateConflict ? "Moderate 4H vs 15m conflict" : null
    };
}

export function evaluateCloudSymbol(
    symbol: string,
    candles15m: Candle[],
    candles1h: Candle[],
    candles4h: Candle[],
    candles1d: Candle[],
    fundingRate: number | null = null,
    nowMillis = Date.now(),
    allowStaleHistorical = false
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
        allowStaleHistorical
    );
}

export function evaluateCloudSymbolWithCache(
    symbol: string,
    candles15mRaw: Candle[],
    htfSources: Partial<Record<"1h" | "4h" | "1d", HtfEvaluationSource>>,
    fundingRate: number | null = null,
    nowMillis = Date.now(),
    allowStaleHistorical = false
): CloudAnalysisResult {
    const cleanSymbol = symbol.trim().toUpperCase();
    const v15m = validateMarketData(cleanSymbol, "15m", candles15mRaw, nowMillis, allowStaleHistorical);

    const htfValidations: DataValidationResult[] = [v15m];
    const htfSnapshots: Partial<Record<"1h" | "4h" | "1d", TimeframeAnalysisSnapshot>> = {};
    const htfPriceActions: Partial<Record<"1h" | "4h" | "1d", PriceActionSetup>> = {};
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
        } else {
            const v = validateMarketData(cleanSymbol, tf as TimeframeCode, src.candles, nowMillis, allowStaleHistorical);
            htfValidations.push(v);
            if (v.closedCandles.length >= 35) {
                const analyzed = analyzeSingleTimeframe(tf, v.closedCandles);
                htfSnapshots[tf] = analyzed.snapshot;
                htfPriceActions[tf] = analyzed.priceAction;
                freshCachePayloads[tf] = {
                    snapshot: analyzed.snapshot,
                    priceAction: analyzed.priceAction
                };
            }
        }
    }

    const allDataIssues = htfValidations.flatMap((v) => v.issues);
    const closedEntryCandles = v15m.closedCandles;

    if (closedEntryCandles.length < 35) {
        return {
            symbol: cleanSymbol,
            timeframe: "15m",
            decision: "NO_TRADE",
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
                reason: allDataIssues[0] ?? "Insufficient closed 15m candles"
            }],
            rejectionReasons: allDataIssues.length > 0 ? allDataIssues : ["Insufficient closed 15m candles"],
            candleConfirmationTime: closedEntryCandles[closedEntryCandles.length - 1]?.closeTime ?? nowMillis,
            tfSnapshots: htfSnapshots as Record<string, TimeframeAnalysisSnapshot>,
            tfCachePayloads: freshCachePayloads,
            tradePlan: null
        };
    }

    // Analyze 15m strictly on closed candles
    const a15m = analyzeSingleTimeframe("15m", closedEntryCandles);
    freshCachePayloads["15m"] = { snapshot: a15m.snapshot, priceAction: a15m.priceAction };

    const tfSnapshots: Record<string, TimeframeAnalysisSnapshot> = {
        "15m": a15m.snapshot
    };
    if (htfSnapshots["1h"]) tfSnapshots["1h"] = htfSnapshots["1h"]!;
    if (htfSnapshots["4h"]) tfSnapshots["4h"] = htfSnapshots["4h"]!;
    if (htfSnapshots["1d"]) tfSnapshots["1d"] = htfSnapshots["1d"]!;

    const s1d = htfSnapshots["1d"] ?? null;
    const s4h = htfSnapshots["4h"] ?? null;
    const s1h = htfSnapshots["1h"] ?? null;

    // Macro Stack Consensus: 1D Macro -> 4H Main -> 1H Confirm -> 15m Entry
    const macroAllowsBull = s1d !== null && s1d.trendBias !== "BEARISH";
    const macroAllowsBear = s1d !== null && s1d.trendBias !== "BULLISH";
    const bullishMtf = s4h !== null && s1h !== null && s4h.trendBias === "BULLISH" && s1h.trendBias === "BULLISH" && macroAllowsBull;
    const bearishMtf = s4h !== null && s1h !== null && s4h.trendBias === "BEARISH" && s1h.trendBias === "BEARISH" && macroAllowsBear;

    let candidateIsShort = false;
    let hasMtfConsensus = false;
    if (bullishMtf && !bearishMtf) {
        candidateIsShort = false;
        hasMtfConsensus = true;
    } else if (bearishMtf && !bullishMtf) {
        candidateIsShort = true;
        hasMtfConsensus = true;
    } else {
        if (s4h && s4h.trendBias !== "NEUTRAL") candidateIsShort = s4h.trendBias === "BEARISH";
        else if (s1h && s1h.trendBias !== "NEUTRAL") candidateIsShort = s1h.trendBias === "BEARISH";
        else candidateIsShort = a15m.snapshot.trendBias === "BEARISH";
        hasMtfConsensus = false;
    }

    // VWAP, Fibonacci, Failed Breakout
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
    const supports = a15m.priceAction.swingLows.length > 0
        ? a15m.priceAction.swingLows
        : a15m.liquidity.sellSidePools.map(p => p.price);
    const resistances = a15m.priceAction.swingHighs.length > 0
        ? a15m.priceAction.swingHighs
        : a15m.liquidity.buySidePools.map(p => p.price);
    const invAnchor = !candidateIsShort
        ? a15m.structure.externalSwingLow ?? a15m.structure.lastSwingLow
        : a15m.structure.externalSwingHigh ?? a15m.structure.lastSwingHigh;

    const candidatePlan = buildLayeredTradePlan(
        !candidateIsShort ? "CONFIRMED_LONG" : "CONFIRMED_SHORT",
        entryPrice,
        a15m.snapshot.atr14,
        supports,
        resistances,
        fundingRate,
        1.5,
        1.5,
        a15m.zoneReport.zones,
        a15m.patternReport.primaryConfirmedPattern,
        invAnchor,
        a15m.regimeReport.regime,
        fibonacci
    );

    const tfPriceActionMap: Record<string, PriceActionSetup> = {};
    if (htfPriceActions["1h"]) tfPriceActionMap["1h"] = htfPriceActions["1h"]!;
    if (htfPriceActions["4h"]) tfPriceActionMap["4h"] = htfPriceActions["4h"]!;
    if (htfPriceActions["1d"]) tfPriceActionMap["1d"] = htfPriceActions["1d"]!;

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
        1.5
    );

    // Evaluate 10 Strict Gates (exact parity with HighAccuracySignalEngine.evaluateStrictGates)
    const gates: SignalGateResult[] = [];

    // Gate 1: Valid Market Data & Futures Feed
    const gate1Passed = allDataIssues.length === 0;
    gates.push({
        gateNumber: 1,
        name: "Valid Market Data & Futures Feed",
        passed: gate1Passed,
        reason: gate1Passed ? "All 4 timeframes passed closed-bar/gap/freshness checks" : allDataIssues[0]
    });

    // Gate 2: Higher TF Agreement (1D / 4H)
    const gate2Passed = s1d !== null && s4h !== null && (
        !candidateIsShort
            ? (s1d.trendBias !== "BEARISH" && s4h.trendBias === "BULLISH")
            : (s1d.trendBias !== "BULLISH" && s4h.trendBias === "BEARISH")
    );
    gates.push({
        gateNumber: 2,
        name: "Higher TF Agreement (1D / 4H)",
        passed: gate2Passed,
        reason: gate2Passed
            ? `1D ${s1d!.trendBias} supports 4H ${s4h!.trendBias}`
            : `MTF conflict: 1D ${s1d?.trendBias ?? "Missing"} vs 4H ${s4h?.trendBias ?? "Missing"}`
    });

    // Gate 3: Main Trend Confirm (4H & 1H)
    const mainTrendOk = s4h !== null && s1h !== null && (
        !candidateIsShort
            ? (s4h.trendBias === "BULLISH" && s1h.trendBias === "BULLISH" && s4h.adx14 >= 18.0)
            : (s4h.trendBias === "BEARISH" && s1h.trendBias === "BEARISH" && s4h.adx14 >= 18.0)
    );
    gates.push({
        gateNumber: 3,
        name: "Main Trend Confirm (4H & 1H)",
        passed: mainTrendOk,
        reason: mainTrendOk
            ? `4H & 1H aligned with 4H ADX ${s4h!.adx14.toFixed(1)}`
            : `4H (${s4h?.trendBias ?? "Missing"}, ADX ${s4h?.adx14.toFixed(1) ?? "0.0"}) / 1H (${s1h?.trendBias ?? "Missing"}) unconfirmed`
    });

    // Gate 4: Closed 15m Confirmation
    const last15mCandle = closedEntryCandles[closedEntryCandles.length - 1];
    const candleClosedOk = allowStaleHistorical || last15mCandle.closeTime <= nowMillis;
    const isBullBar = last15mCandle.close >= last15mCandle.open;
    const directionalClose = !candidateIsShort
        ? (isBullBar || entryPrice > a15m.ema21Val)
        : (!isBullBar || entryPrice < a15m.ema21Val);
    gates.push({
        gateNumber: 4,
        name: "Closed 15m Confirmation",
        passed: candleClosedOk && directionalClose,
        reason: !candleClosedOk
            ? "Latest 15m candle has not closed"
            : directionalClose
            ? "Evaluated strictly on closed 15m bar"
            : "Closed 15m bar failed directional close filter"
    });

    // Gate 5: Momentum Confirmation
    const momOk = !candidateIsShort
        ? (a15m.snapshot.macdHist > 0 && a15m.snapshot.rsi14 >= 42 && a15m.snapshot.rsi14 <= 70)
        : (a15m.snapshot.macdHist < 0 && a15m.snapshot.rsi14 >= 30 && a15m.snapshot.rsi14 <= 58);
    gates.push({
        gateNumber: 5,
        name: "Momentum Confirmation",
        passed: momOk,
        reason: momOk
            ? `MACD Hist aligned & RSI ${a15m.snapshot.rsi14.toFixed(1)} in non-exhausted zone`
            : `Weak or exhausted momentum (RSI ${a15m.snapshot.rsi14.toFixed(1)}, MACD Hist ${a15m.snapshot.macdHist.toFixed(4)})`
    });

    // Gate 6: Price Action Confirmation (deduplicated basePaScore >= 12 || primaryPattern || candle >= 72)
    const hasRetest = (!candidateIsShort && a15m.priceAction.breakoutRetest === BreakoutDirection.BULLISH) ||
        (candidateIsShort && a15m.priceAction.breakoutRetest === BreakoutDirection.BEARISH);
    const hasBreakout = (!candidateIsShort && a15m.priceAction.confirmedBreakout === BreakoutDirection.BULLISH) ||
        (candidateIsShort && a15m.priceAction.confirmedBreakout === BreakoutDirection.BEARISH);
    const hasSr = (!candidateIsShort && a15m.priceAction.srReaction === "SUPPORT_BOUNCE") ||
        (candidateIsShort && a15m.priceAction.srReaction === "RESISTANCE_REJECTION");
    const hasPaCandle = !candidateIsShort
        ? (a15m.priceAction.candlePattern === "BULLISH_ENGULFING" || a15m.priceAction.candlePattern === "BULLISH_PIN_BAR" || a15m.priceAction.candlePattern === "STRONG_BULL_MARUBOZU")
        : (a15m.priceAction.candlePattern === "BEARISH_ENGULFING" || a15m.priceAction.candlePattern === "BEARISH_PIN_BAR" || a15m.priceAction.candlePattern === "STRONG_BEAR_MARUBOZU");
    const sweep = a15m.liquidity.latestSweep;
    const hasConfirmedSweep = sweep !== null && sweep.confirmedByClose && sweep.sweepBarAge <= 3 &&
        ((!candidateIsShort && sweep.isBullishReclaim) || (candidateIsShort && !sweep.isBullishReclaim));
    const hasAlignedSmc = (!candidateIsShort && a15m.smc.alignedBullishConfluence) ||
        (candidateIsShort && a15m.smc.alignedBearishConfluence);
    const basePaScore = hasRetest ? 20
        : hasConfirmedSweep && (hasPaCandle || hasAlignedSmc) ? 19
        : hasConfirmedSweep ? 18
        : hasBreakout ? 17
        : (hasSr && hasPaCandle) || (hasAlignedSmc && hasPaCandle) ? 16
        : (hasSr || hasPaCandle || hasAlignedSmc) ? 13
        : 0;
    const paConfirmed = basePaScore >= 12 ||
        a15m.patternReport.primaryConfirmedPattern !== null ||
        a15m.patternReport.candlestickPatterns.some(p => p.isBullish === !candidateIsShort && p.qualityScore >= 72);

    gates.push({
        gateNumber: 6,
        name: "Price Action Confirmation",
        passed: paConfirmed,
        reason: paConfirmed ? (a15m.priceAction.details[1] ?? "Confirmed PA / pattern trigger") : "No confirmed breakout, retest, S&R reaction, or reversal candle"
    });

    // Gate 7: Volatility & Trend Clarity
    const atrPct = (a15m.snapshot.atr14 / entryPrice) * 100;
    const volClarityOk = a15m.snapshot.adx14 >= 18.0 &&
        a15m.snapshot.bbWidthPct >= 1.2 && a15m.snapshot.bbWidthPct <= 12.0 &&
        atrPct >= 0.15 && atrPct <= 5.0;
    gates.push({
        gateNumber: 7,
        name: "Volatility & Trend Clarity",
        passed: volClarityOk,
        reason: volClarityOk
            ? `ADX ${a15m.snapshot.adx14.toFixed(1)}, BBW ${a15m.snapshot.bbWidthPct.toFixed(1)}%, ATR ${atrPct.toFixed(2)}%`
            : `Choppy/extreme market (ADX ${a15m.snapshot.adx14.toFixed(1)}, BBW ${a15m.snapshot.bbWidthPct.toFixed(1)}%, ATR ${atrPct.toFixed(2)}%)`
    });

    // Gate 8: Valid Stop-Loss Placement
    const slDistPct = candidatePlan && candidatePlan.entryPrice > 0
        ? (Math.abs(candidatePlan.entryPrice - candidatePlan.stopLoss) / candidatePlan.entryPrice) * 100
        : 0;
    const slValid = candidatePlan !== null && slDistPct >= 0.35 && slDistPct <= 5.5;
    gates.push({
        gateNumber: 8,
        name: "Valid Stop-Loss Placement",
        passed: slValid,
        reason: slValid
            ? `SL distance ${slDistPct.toFixed(2)}% within [0.35%, 5.5%]`
            : (candidatePlan === null ? "Trade plan unavailable or geometrically invalid" : `SL distance ${slDistPct.toFixed(2)}% violates structural bounds`)
    });

    // Gate 9: Minimum Net Risk-to-Reward
    const minNetRr = 1.5;
    const rrOk = candidatePlan !== null && (
        candidatePlan.supportedTakeProfitCount >= 2
            ? (candidatePlan.netRiskRewardTp2 >= minNetRr && candidatePlan.netRiskRewardTp1 >= 1.05)
            : candidatePlan.netRiskRewardTp1 >= minNetRr
    );
    gates.push({
        gateNumber: 9,
        name: "Minimum Net Risk-to-Reward",
        passed: rrOk,
        reason: rrOk
            ? `Net TP1 ${candidatePlan!.netRiskRewardTp1.toFixed(2)}R • TP2 ${candidatePlan!.netRiskRewardTp2.toFixed(2)}R >= ${minNetRr.toFixed(1)}R`
            : `Net TP1 ${candidatePlan?.netRiskRewardTp1.toFixed(2) ?? "0.00"}R / TP2 ${candidatePlan?.netRiskRewardTp2.toFixed(2) ?? "0.00"}R insufficient after fees/slippage`
    });

    // Gate 10: No Contradictory Condition (includes StructuralObstacleAssessor + sweep age <= 2)
    const divConflict = (!candidateIsShort && a15m.rsiDivergence === RsiDivergenceType.BEARISH) ||
        (candidateIsShort && a15m.rsiDivergence === RsiDivergenceType.BULLISH);
    const fundingConflict = fundingRate !== null && (
        (!candidateIsShort && fundingRate >= 0.0008) ||
        (candidateIsShort && fundingRate <= -0.0008)
    );
    const opposingSweepTrap = sweep !== null &&
        sweep.confirmedByClose &&
        sweep.sweepBarAge <= 2 &&
        ((!candidateIsShort && !sweep.isBullishReclaim) || (candidateIsShort && sweep.isBullishReclaim));
    const noContradiction = !divConflict && !fundingConflict && !opposingSweepTrap && obstacleAssessment.passed;
    gates.push({
        gateNumber: 10,
        name: "No Contradictory Condition",
        passed: noContradiction,
        reason: divConflict ? "Opposing RSI divergence detected on 15m"
            : fundingConflict ? "Extreme crowded perpetual funding rate against direction"
            : opposingSweepTrap ? `Confirmed opposing ${sweep!.poolType} sweep trap`
            : !obstacleAssessment.passed ? obstacleAssessment.reason
            : `No divergence/funding/liquidity-trap conflict • ${obstacleAssessment.reason}`
    });

    const allStrictGatesPassed = gates.every(g => g.passed);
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
        obstacleAssessment,
        highAccuracyGatesPassed: allStrictGatesPassed,
        hasMtfConsensus,
        highAccuracyScorePassed: true
    });

    const mtfSummary = buildMtfSummary(tfSnapshots);
    const tlBreak = detectCausalTrendlineBreak15m(
        closedEntryCandles,
        a15m.causalStructure.pivotHighs,
        a15m.causalStructure.pivotLows,
        a15m.snapshot.atr14
    );
    const hasTrendlineBreakAligned = tlBreak !== null && tlBreak.brokenAbove === !candidateIsShort && tlBreak.barAge <= 3;
    const priceVsEma20Pct = a15m.ema20Val > 0 ? ((entryPrice - a15m.ema20Val) / a15m.ema20Val) * 100.0 : 0.0;

    const scoringResult = evaluateSetupScoring({
        entryTimeframe: "15m",
        isShort: candidateIsShort,
        hasMtfConsensus,
        dataValid: gate1Passed,
        allStrictGatesPassed,
        slValid,
        rrPassed: rrOk,
        regimeReport: a15m.regimeReport,
        mtfSummary,
        entryStructure: a15m.structure,
        entryPa: a15m.priceAction,
        liquidity: a15m.liquidity,
        smc: a15m.smc,
        zoneReport: a15m.zoneReport,
        patternReport: a15m.patternReport,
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
        hasTrendlineBreakAligned,
        trendlineBreakDescription: tlBreak?.description ?? null,
        scoreThreshold: 80
    });

    const totalScore = scoringResult.scoreBreakdown.finalScore;
    const timingReady = smartEntryTiming.timingState === SmartEntryTimingState.ENTER_NOW;
    const allGatesPassed = allStrictGatesPassed &&
        hasMtfConsensus &&
        timingReady &&
        scoringResult.scoreBreakdown.hardRejections.length === 0 &&
        totalScore >= 80;

    const rejectionReasons: string[] = [];
    if (!allGatesPassed) {
        scoringResult.scoreBreakdown.hardRejections.forEach(hr => rejectionReasons.push(`Hard Reject: ${hr}`));
        gates.filter(g => !g.passed).forEach(g => rejectionReasons.push(`Gate ${g.gateNumber} (${g.name}): ${g.reason}`));
        if (totalScore < 80) rejectionReasons.push(`Technical Confluence Score ${totalScore}/100 below 80 threshold`);
        if (!timingReady) rejectionReasons.push(`Smart Entry Timing (${smartEntryTiming.timingState}, ${smartEntryTiming.entryQualityScore}/100): ${smartEntryTiming.confirmationCondition}`);
    }

    const decision = allGatesPassed
        ? (!candidateIsShort ? "CONFIRMED_LONG" : "CONFIRMED_SHORT")
        : "NO_TRADE";

    const signalQuality: "ELITE" | "HIGH" | "MODERATE" | "LOW" | "NONE" =
        decision === "NO_TRADE" ? "NONE"
        : totalScore >= 90 ? "ELITE"
        : totalScore >= 80 ? "HIGH"
        : totalScore >= 65 ? "MODERATE"
        : "LOW";

    return {
        symbol: cleanSymbol,
        timeframe: "15m",
        decision,
        confluenceScore: totalScore,
        signalQuality,
        entryPrice,
        stopLoss: candidatePlan?.stopLoss ?? 0,
        tp1: candidatePlan?.takeProfit1 ?? 0,
        tp2: candidatePlan?.takeProfit2 ?? 0,
        tp3: candidatePlan?.takeProfit3 ?? 0,
        netRrTp1: candidatePlan?.netRiskRewardTp1 ?? 0,
        netRrTp2: candidatePlan?.netRiskRewardTp2 ?? 0,
        regime: a15m.regimeReport.regime,
        allGatesPassed,
        gates,
        rejectionReasons,
        candleConfirmationTime: last15mCandle.closeTime,
        tfSnapshots,
        tfCachePayloads: freshCachePayloads,
        tradePlan: decision === "NO_TRADE" ? null : candidatePlan,
        scoreBreakdown: scoringResult.scoreBreakdown,
        obstacleAssessment,
        smartEntryTiming
    };
}
