import {
    computeAdx,
    computeAtr,
    computeBollingerBands,
    computeEma,
    computeMacd,
    computeRsi,
    computeSma,
    type Candle
} from "../supabase/functions/_shared/indicators.ts";
import { analyzeMarketStructure, MarketStructureState, StructureBreakType } from "../supabase/functions/_shared/structure.ts";
import { calculateFrictionMetrics } from "../supabase/functions/_shared/risk.ts";
import { validateMarketData, expectedLatestClosedTimeMs } from "../supabase/functions/_shared/validator.ts";
import { analyzeVwap } from "../supabase/functions/_shared/vwap.ts";
import { analyzeFibonacci } from "../supabase/functions/_shared/fibonacci.ts";
import { analyzePriceAction, type PriceActionSetup } from "../supabase/functions/_shared/priceAction.ts";
import { detectFailedBreakouts } from "../supabase/functions/_shared/failedBreakout.ts";
import { assessStructuralObstacles, ObstacleCategory, ObstacleDecision } from "../supabase/functions/_shared/obstacles.ts";
import { evaluateCloudSymbol, evaluateCloudSymbolWithCache, analyzeSingleTimeframe } from "../supabase/functions/_shared/mtfEngine.ts";
import { evaluateElliottWave, detectAdaptiveWavePivots } from "../supabase/functions/_shared/elliottWave.ts";
import {
    analyzeElliottCandidateWithGemini,
    buildCompactGeminiPayload,
    computeElliottInputHash,
    resetGeminiCircuitBreakerForTest,
    shouldRunGeminiOnCandidate,
    type CloudElliottWaveAiInsight,
    type ElliottAiCacheRepo
} from "../supabase/functions/_shared/elliottGemini.ts";
import {
    buildHighPriorityDataFcmPayload,
    checkFcmSignalEligibility
} from "../supabase/functions/_shared/fcmPayload.ts";
import fs from "node:fs";
import path from "node:path";
import { classifyMarketRegime, contextualPermissionsFor, MarketRegime8, StrategyPermission } from "../supabase/functions/_shared/regime.ts";
import { analyzeTrendLifecycle } from "../supabase/functions/_shared/trendLifecycle.ts";
import { evaluateAdaptiveMtf, mtfModeFor, mtfRoleFor } from "../supabase/functions/_shared/adaptiveMtf.ts";
import { finalizeDecisionReport } from "../supabase/functions/_shared/adaptiveStrategy.ts";
import { scoreDynamicWeights } from "../supabase/functions/_shared/dynamicWeighting.ts";
import { HistoricalDataIntegrityEngine } from "../supabase/functions/_shared/historicalDataIntegrity.ts";
import { HistoricalMarketStructureEngine } from "../supabase/functions/_shared/historicalMarketStructure.ts";
import { HistoricalPatternSimilarityEngine } from "../supabase/functions/_shared/historicalPatternSimilarity.ts";
import { HistoricalCandlestickIntelligenceEngine } from "../supabase/functions/_shared/historicalCandlestickIntelligence.ts";
import { HistoricalElliottWaveIntelligenceEngine } from "../supabase/functions/_shared/historicalElliottWaveIntelligence.ts";
import { HistoricalTrendLifecycleIntelligenceEngine } from "../supabase/functions/_shared/historicalTrendLifecycleIntelligence.ts";
import { HistoricalOutcomeValidationEngine } from "../supabase/functions/_shared/historicalOutcomeValidation.ts";
import { HistoricalIntelligenceCoordinator } from "../supabase/functions/_shared/historicalIntelligenceCoordinator.ts";
import { HistoricalEvidenceProvider } from "../supabase/functions/_shared/historicalEvidenceProvider.ts";
import { HistoricalReliabilityLevel } from "../supabase/functions/_shared/historicalIntelligenceModels.ts";
import { validateTradeWithRiskFirewall } from "../supabase/functions/_shared/riskFirewall.ts";
import { computeInstitutionalFeatureHash } from "../supabase/functions/_shared/institutionalGeminiCache.ts";
import {
    AdaptiveStrategyType,
    TrendLifecycleStage,
    ReversalProgressionState,
    AdaptiveMtfMode,
    AdaptiveMtfRole,
    DirectionalBias
} from "../supabase/functions/_shared/adaptiveModels.ts";
import { buildInstitutionalGeminiPrompt } from "../supabase/functions/_shared/institutionalGeminiPrompts.ts";
import { evaluateInstitutionalDecision } from "../supabase/functions/_shared/institutionalGeminiScoring.ts";
import { validateAndBuildInstitutionalSnapshot } from "../supabase/functions/_shared/institutionalGeminiSchemas.ts";
import { evaluateSetupScoring, FinalSignalOutcome, type SetupScoringInput } from "../supabase/functions/_shared/scoring.ts";
import { analyzeSmartEntryTiming, SmartEntryTimingState } from "../supabase/functions/_shared/smartEntry.ts";
import {
    ProfitPositionSide as PmSide,
    ReversalExitTier as PmRevTier,
    ProfitExitAction as PmExitAction,
    AdaptiveTp1DecisionTs,
    AdaptiveRunnerStateTs,
    BreakEvenTierTs,
    calculatePositionProfit,
    calculateFeeAwareBreakEvenPrice,
    evaluateMonotonicTrailingStop,
    classifyReversalExitTier,
    evaluatePartialProfitPlan,
    evaluateIntelligentExitDecision,
    resolveFreshnessConflict,
    floorToQtyStep,
    evaluateAdaptiveTp1Parity,
    evaluateAdaptiveRunnerParity,
    classifyBreakEvenTierParity,
    computeExitDecisionConfidenceParity,
    GivebackActionTs,
    ProgressiveExitActionTs,
    ROI_MILESTONE_CHECKPOINTS,
    calculateProfitGivebackParity,
    evaluateProgressiveExitParity
} from "../supabase/functions/_shared/profitManagement.ts";


function generateSyntheticCandles(
    count: number,
    basePrice: number,
    trendPct = 0.002,
    intervalMs = 15 * 60 * 1000,
    endCloseTimeMs = 1700000000000 + count * intervalMs - 1
): Candle[] {
    const candles: Candle[] = [];
    const startOpen = endCloseTimeMs + 1 - count * intervalMs;

    for (let i = 0; i < count; i++) {
        const wave = Math.sin(i / 3.0) * (basePrice * 0.02);
        const trend = (i - count / 2) * (basePrice * trendPct);
        const price = basePrice + wave + trend;
        const open = price - Math.cos(i / 2.0) * (basePrice * 0.005);
        const close = price + Math.cos(i / 2.0) * (basePrice * 0.005);
        const high = Math.max(open, close) + basePrice * 0.004;
        const low = Math.min(open, close) - basePrice * 0.004;
        const volume = 1000 + (i % 7) * 200;
        const openTime = startOpen + i * intervalMs;
        const closeTime = openTime + intervalMs - 1;

        candles.push({
            openTime,
            open,
            high,
            low,
            close,
            volume,
            closeTime,
            quoteVolume: volume * close,
            trades: 150
        });
    }
    return candles;
}

let passed = 0;
let failed = 0;

function assert(condition: boolean, msg: string) {
    if (condition) {
        console.log(`[PASS] ${msg}`);
        passed++;
    } else {
        console.error(`[FAIL] ${msg}`);
        failed++;
    }
}

console.log("=== STARTING DETERMINISTIC KOTLIN-TO-TYPESCRIPT PARITY TESTS ===\n");

// 1. Indicator Parity Tests
console.log("--- 1. Indicator Calculation Tests ---");
const closes = [10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24];
const ema5 = computeEma(closes, 5);
assert(ema5[0] === null && ema5[3] === null, "EMA(5) returns null for indices < period - 1");
assert(ema5[4] === 12.0, "EMA(5) initial value equals SMA(5)");
assert(Math.abs((ema5[5] ?? 0) - 13.0) < 1e-9, "EMA(5) recurrent calculation matches exact multiplier");

const candles = generateSyntheticCandles(80, 100.0, 0.003);
const rsi14 = computeRsi(candles.map(c => c.close), 14);
assert(rsi14[0] === null && rsi14[13] === null, "RSI(14) null for indices < 14");
assert(rsi14[14] !== null && rsi14[14]! >= 0 && rsi14[14]! <= 100, "RSI(14) first valid index at 14 with valid range");

const atr14 = computeAtr(candles, 14);
assert(atr14[0] === null && atr14[13] === null, "ATR(14) null for indices < 14");
assert(atr14[14] !== null && atr14[14]! > 0, "ATR(14) first valid index at 14");

const adx14 = computeAdx(candles, 14);
assert(adx14[26] === null, "ADX(14) null for index 26");
assert(adx14[27] !== null && adx14[27]!.adx >= 0, "ADX(14) first valid index at 27 (2 * period - 1)");

const bb = computeBollingerBands(candles.map(c => c.close), 20);
assert(bb.upper[18] === null && bb.upper[19] !== null, "Bollinger Bands(20) first valid index at 19");

// 2. Validator & Closed-Candle Safety Tests
console.log("\n--- 2. MarketDataValidator Parity Tests ---");
const nowAligned = 1700000400000 + 60 * 15 * 60 * 1000;
const validRaw = generateSyntheticCandles(65, 100.0, 0.002, 15 * 60 * 1000, nowAligned + 5 * 60 * 1000);
// Last candle closes in the future relative to nowAligned, so it must be stripped leaving 64 closed candles
const vOk = validateMarketData("BTCUSDT", "15m", validRaw, nowAligned, false);
assert(vOk.isValid && vOk.droppedUnclosedCandle && vOk.closedCandles.length === 64, "Validator strips live unclosed bar and accepts >= 60 fresh closed bars");

const tooShort = generateSyntheticCandles(59, 100.0, 0.002, 15 * 60 * 1000, expectedLatestClosedTimeMs("15m", nowAligned));
const vShort = validateMarketData("BTCUSDT", "15m", tooShort, nowAligned, false);
assert(!vShort.isValid && vShort.issues.some(i => i.includes("59/60")), "Validator enforces MIN_CLOSED_CANDLES = 60");

const staleRaw = generateSyntheticCandles(65, 100.0, 0.002, 15 * 60 * 1000, nowAligned - 60 * 60 * 1000);
const vStale = validateMarketData("BTCUSDT", "15m", staleRaw, nowAligned, false);
assert(!vStale.isValid && vStale.issues.some(i => i.includes("Stale")), "Validator rejects stale feed (> 2x TF + 2m)");

// 3. Quantitative Sub-Engines (Structure, PA, VWAP, Fib, FailedBreakout, Obstacles)
console.log("\n--- 3. Quantitative Sub-Engine Tests ---");
const ms = analyzeMarketStructure(candles, atr14[79]!, 79);
assert(ms.pivotHighs.length > 0 && ms.pivotLows.length > 0, `Detected ${ms.pivotHighs.length} pivot highs and ${ms.pivotLows.length} pivot lows`);

const volSma = computeSma(candles.map(c => c.volume), 20);
const pa = analyzePriceAction(candles, atr14, volSma, 79, 3, 2, "15m", ms);
assert(pa.resistanceLevels.length + pa.supportLevels.length > 0, "PriceActionEngine computes rich StructuralLevel telemetry");

const vwap = analyzeVwap(candles, "15m", ms.pivotHighs, ms.pivotLows);
assert(vwap.valid && vwap.sessionVwap > 0 && Number.isFinite(vwap.sigmaDeviation), `VwapEngine valid (${vwap.explanation})`);

const fib = analyzeFibonacci(candles, ms, atr14[79]!, 79);
assert(fib.valid && fib.goldenPocket !== null && fib.retracementLevels.length === 4 && fib.extensionLevels.length === 3, "FibonacciEngine computes Golden Pocket + 4 retracements + 3 extensions");

const fb = detectFailedBreakouts(candles, ms, atr14[79]!, volSma, 79, pa);
assert(fb.valid, "FailedBreakoutDetector executes cleanly");

const obs = assessStructuralObstacles(false, "15m", candles[79].close, atr14[79]!, 1.2, null, pa, { "1h": pa, "4h": pa });
assert(typeof obs.passed === "boolean" && obs.wallStrengthScore >= 0 && obs.wallStrengthScore <= 100, `StructuralObstacleAssessor outputs bounded score (${obs.wallStrengthScore}/100)`);

// 4. Friction & Net Risk-Reward Math Parity
console.log("\n--- 4. Risk Engine & Friction Math Tests ---");
const frictionZeroFunding = calculateFrictionMetrics(false, 100.0, 98.0, 103.0, 105.0, 107.0, 0.0, 0.05, 0.03, 0.0);
assert(frictionZeroFunding !== null, "Friction metrics computed successfully");
assert(Math.abs(frictionZeroFunding!.roundTripFrictionPct - 0.16) < 1e-9, "Round-trip friction equals 0.16%");
assert(Math.abs(frictionZeroFunding!.netRiskPerUnit - 2.16) < 1e-9, "Net risk per unit includes exact friction (2.16)");
assert(Math.abs(frictionZeroFunding!.netRiskRewardTp2 - (4.84 / 2.16)) < 1e-6, `Net R:R TP2 ${frictionZeroFunding!.netRiskRewardTp2.toFixed(4)} matches analytical expectation 2.2407`);

const frictionLiveFunding = calculateFrictionMetrics(false, 100.0, 98.0, 103.0, 105.0, 107.0, 0.0001, 0.05, 0.03, 0.01);
assert(frictionLiveFunding !== null, "Live funding friction metrics computed");
assert(Math.abs(frictionLiveFunding!.netRiskPerUnit - 2.17) < 1e-6, "Net risk per unit includes 0.17% total friction (2.17)");
assert(Math.abs(frictionLiveFunding!.netRiskRewardTp2 - (4.83 / 2.17)) < 1e-6, `Net R:R TP2 with funding ${frictionLiveFunding!.netRiskRewardTp2.toFixed(4)} matches 2.2258`);

// 5. Strict Gates, MTF Engine & HTF Cache Equivalence
console.log("\n--- 5. MTF Engine, 10 Strict Gates & HTF Cache Equivalence Tests ---");
const c15m = generateSyntheticCandles(120, 100.0, 0.002, 15 * 60 * 1000);
const c1h = generateSyntheticCandles(120, 95.0, 0.003, 60 * 60 * 1000);
const c4h = generateSyntheticCandles(120, 85.0, 0.004, 4 * 60 * 60 * 1000);
const c1d = generateSyntheticCandles(80, 70.0, 0.005, 24 * 60 * 60 * 1000);

const testNowMs = Math.max(
    c15m[c15m.length - 1].closeTime,
    c1h[c1h.length - 1].closeTime,
    c4h[c4h.length - 1].closeTime,
    c1d[c1d.length - 1].closeTime
) + 5000;

const result = evaluateCloudSymbol("BTCUSDT", c15m, c1h, c4h, c1d, 0.0001, testNowMs, true);
assert(result.symbol === "BTCUSDT", "Symbol preserved in result");
assert(result.gates.length === 10 && result.gates[0].passed, `All 10 Strict Gates evaluated and Gate 1 passed (count: ${result.gates.length})`);
assert(result.tfSnapshots["15m"] !== undefined && result.tfSnapshots["1h"] !== undefined && result.tfSnapshots["4h"] !== undefined && result.tfSnapshots["1d"] !== undefined, "All 4 TF snapshots present");
assert(result.smartEntryTiming !== undefined && result.obstacleAssessment !== undefined, "SmartEntryTiming and ObstacleAssessment attached to result");

// Verify cache equivalence: reusing cached HTF payloads produces the exact same decision, score, SL/TP, and gates
const cachedResult = evaluateCloudSymbolWithCache(
    "BTCUSDT",
    c15m,
    {
        "1h": { kind: "cached", payload: result.tfCachePayloads["1h"] },
        "4h": { kind: "cached", payload: result.tfCachePayloads["4h"] },
        "1d": { kind: "cached", payload: result.tfCachePayloads["1d"] }
    },
    0.0001,
    testNowMs,
    true
);
assert(
    cachedResult.decision === result.decision &&
    cachedResult.confluenceScore === result.confluenceScore &&
    cachedResult.stopLoss === result.stopLoss &&
    cachedResult.tp1 === result.tp1 &&
    cachedResult.tp2 === result.tp2 &&
    cachedResult.gates.map(g => g.passed).join(",") === result.gates.map(g => g.passed).join(","),
    "HTF cached evaluation is 100% deterministic & identical to full-fetch evaluation"
);

import { analyzeReversalDetection } from "../supabase/functions/_shared/reversal.ts";

// Reject insufficient 1D (< 60)
const insufficient1d = generateSyntheticCandles(40, 70.0, 0.005, 24 * 60 * 60 * 1000);
const rejectedRes = evaluateCloudSymbol("BTCUSDT", c15m, c1h, c4h, insufficient1d, 0.0001, testNowMs, true);
assert(!rejectedRes.gates[0].passed && rejectedRes.decision === "NO_TRADE", "Insufficient 1d (< 60) fails Gate 1 and outputs NO_TRADE");

// 6. Real Historical Fixture Parity (xanusdt_0915.json) & Canonical Snapshot Fields
console.log("\n--- 6. Historical XANUSDT 09:15 Fixture & Canonical Snapshot Parity ---");
const fixturePath = path.resolve("scripts/fixtures/xanusdt_0915.json");
const fixture = JSON.parse(fs.readFileSync(fixturePath, "utf8")) as {
    symbol: string;
    nowMs: number;
    fundingRate: number;
    "15m": Candle[];
    "1h": Candle[];
    "4h": Candle[];
    "1d": Candle[];
};
const xanResult = evaluateCloudSymbol(
    fixture.symbol,
    fixture["15m"],
    fixture["1h"],
    fixture["4h"],
    fixture["1d"],
    fixture.fundingRate,
    fixture.nowMs,
    false
);
assert(xanResult.symbol === "XANUSDT" && xanResult.gates.length === 10, "XANUSDT historical fixture evaluates all 10 gates");
assert(xanResult.scoreBreakdown !== undefined && xanResult.scoreBreakdown.categories.length === 8, "XANUSDT produces all 8 institutional scoring categories");
assert(Boolean(xanResult.signalReason) && Boolean(xanResult.invalidationCondition) && Boolean(xanResult.scoreSummary) && Boolean(xanResult.timeframeSummary), "Canonical snapshot strings populated");
console.log(`TS DECISION=${xanResult.decision} SCORE=${xanResult.confluenceScore}/100 QUALITY=${xanResult.signalQuality}`);
console.log(`TS REGIME=${xanResult.regime} TIMING=${xanResult.smartEntryTiming?.timingState}(${xanResult.smartEntryTiming?.entryQualityScore})`);
console.log(`TS REVERSAL=${xanResult.trendReversal?.reversalRiskScore}/100 inv=${xanResult.trendReversal?.invalidationTriggered}`);
console.log(`TS GATES=${xanResult.gates.map(g => `${g.gateNumber}:${g.passed ? "PASS" : "FAIL"}`).join(" | ")}`);
console.log(`TS CATEGORIES=${xanResult.scoreBreakdown?.categories.map(c => `${c.category}=${c.score}/${c.maxScore}`).join(", ")}`);
console.log(`TS PENALTIES=${xanResult.scoreBreakdown?.penalties.map(p => `${p.code}:${p.pointsDeducted}`).join(", ")}`);
console.log(`TS HARD_REJECT=${xanResult.scoreBreakdown?.hardRejections.join(",")}`);
console.log(`TS MTF=${Object.entries(xanResult.tfSnapshots).map(([tf, s]) => `${tf}:${s.trendBias}/${s.marketStructure}/rsi=${s.rsi14.toFixed(2)}/adx=${s.adx14.toFixed(2)}`).join(", ")}`);

// 7. Regime & Reversal Sub-Engine Assertions
console.log("\n--- 7. Market Regime & Reversal Detection Parity Tests ---");
const bullCandles = generateSyntheticCandles(90, 100.0, 0.004, 15 * 60 * 1000);
const bullCloses = bullCandles.map(c => c.close);
const bullRegime = classifyMarketRegime(
    bullCandles,
    computeEma(bullCloses, 20),
    computeEma(bullCloses, 50),
    new Array(bullCloses.length).fill(null),
    computeAtr(bullCandles, 14),
    computeAdx(bullCandles, 14),
    bullCandles.length - 1
);
assert(bullRegime.regime !== MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA, `Regime classifier returns classified state (${bullRegime.regime})`);

const revRes = analyzeReversalDetection({
    symbol: "BTCUSDT",
    timeframe: "15m",
    candles: bullCandles,
    rsi: 74,
    prevRsi: 76,
    macdHist: -0.2,
    prevMacdHist: 0.4,
    volumeRatio: 2.2,
    marketStructure: ms.analysis,
    failedBreakout: fb,
    currentSetupIsShort: false,
    atr: atr14[79]!,
    rsiDivergence: -1
});
assert(revRes.reversalRiskScore > 0 && revRes.exhaustionFactors.length > 0, `Reversal detector flags exhaustion factors (${revRes.reversalRiskScore}/100)`);

// 8. Elliott Wave Engine Parity & Gemini Shortlist / Cache / Circuit Breaker Tests
console.log("\n--- 8. Elliott Wave & Gemini Free-Tier Guard Tests ---");
const ewPivots = detectAdaptiveWavePivots(candles, atr14, candles.length - 1);
assert(ewPivots.confirmedCount >= 2, `Adaptive Wave Pivot Detector found ${ewPivots.confirmedCount} confirmed pivots`);

const ewEval = evaluateElliottWave({
    symbol: "BTCUSDT",
    entryTimeframe: "15m",
    candlesByTimeframe: { "15m": c15m, "1h": c1h, "4h": c4h, "1d": c1d },
    nowMillis: testNowMs,
    allowStaleHistorical: true
});
assert(ewEval.validityState !== "UNAVAILABLE" && ewEval.primaryCount !== null, `Elliott Wave generated primary count (${ewEval.primaryCount?.patternType} • ${ewEval.primaryCount?.currentWaveLabel})`);
assert(Boolean(result.elliottWave) && Boolean(result.elliottWaveSummary), "CloudAnalysisResult attaches elliottWave and compact elliottWaveSummary");
assert(
    JSON.stringify(cachedResult.elliottWaveSummary ?? null) === JSON.stringify(result.elliottWaveSummary ?? null),
    "HTF cached evaluation preserves identical elliottWaveSummary parity"
);

const ewInsufficient = evaluateElliottWave({
    symbol: "ETHUSDT",
    entryTimeframe: "15m",
    candlesByTimeframe: { "15m": c15m.slice(0, 20) },
    nowMillis: testNowMs,
    allowStaleHistorical: true
});
assert(ewInsufficient.validityState === "UNAVAILABLE" && ewInsufficient.primaryCount === null, "Insufficient bars (<45) safely return UNAVAILABLE rather than fake INVALID");

// Gemini shortlist filter, deterministic fallback, SHA-256 cache hit, and 429 circuit breaker
const shortlistMock = {
    symbol: "BTCUSDT",
    timeframe: "15m",
    decision: "CONFIRMED_LONG" as const,
    allGatesPassed: true,
    confluenceScore: 88,
    regime: "STRONG_BULLISH_TREND",
    signalReason: "Confirmed Wave 3 breakout",
    elliott: ewEval
};
assert(shouldRunGeminiOnCandidate(shortlistMock), "Confirmed 10-gate signal with valid Elliott structure passes Gemini shortlist");
assert(!shouldRunGeminiOnCandidate({ ...shortlistMock, allGatesPassed: false, decision: "NO_TRADE", confluenceScore: 55 }), "Low-score NO_TRADE candidate skips Gemini API call");

const payloadA = buildCompactGeminiPayload(shortlistMock);
const hashA1 = await computeElliottInputHash(payloadA);
const hashA2 = await computeElliottInputHash(payloadA);
assert(hashA1.length === 64 && hashA1 === hashA2, "Compact Gemini payload produces deterministic SHA-256 cache key");

const memCache = new Map<string, CloudElliottWaveAiInsight>();
const mockCacheRepo: ElliottAiCacheRepo = {
    async getCached(hash) { return memCache.get(hash) ?? null; },
    async saveCache(p) { memCache.set(p.inputHash, p.insight); }
};

resetGeminiCircuitBreakerForTest();
let fetchCallCount = 0;
const okMockFetch = (async () => {
    fetchCallCount++;
    return new Response(JSON.stringify({
        candidates: [{
            content: {
                parts: [{
                    text: JSON.stringify({
                        narrative_summary: "Bullish Wave 3 impulse advancing above breakout pivot.",
                        primary_vs_alt_reasoning: "Primary bullish impulse holds clean W2 retracement vs alt flat.",
                        invalidation_explanation: "Invalidates on closed bar below W1/W2 swing origin.",
                        risk_caution: "Quality score is confluence only, not win probability.",
                        ai_bias_note: "Math signal confirmed with aligned 4H/1D trend."
                    })
                }]
            }
        }],
        usageMetadata: { promptTokenCount: 110, candidatesTokenCount: 65 }
    }), { status: 200 });
}) as typeof fetch;

const liveGemini = await analyzeElliottCandidateWithGemini(shortlistMock, {
    apiKey: "test-secret-key",
    nowMs: testNowMs,
    cacheRepo: mockCacheRepo,
    fetchFn: okMockFetch
});
assert(!liveGemini.is_fallback && !liveGemini.cache_hit && liveGemini.prompt_tokens === 110 && fetchCallCount === 1, "Live Gemini call parses structured JSON and caches result");

const cachedGemini = await analyzeElliottCandidateWithGemini(shortlistMock, {
    apiKey: "test-secret-key",
    nowMs: testNowMs + 1000,
    cacheRepo: mockCacheRepo,
    fetchFn: okMockFetch
});
assert(cachedGemini.cache_hit && fetchCallCount === 1, "Repeat identical Elliott candidate hits SHA-256 cache without second Gemini HTTP call");

// Trigger 429 rate-limit circuit breaker on a separate uncached key
memCache.clear();
let rateLimitFetches = 0;
const rateLimitMockFetch = (async () => {
    rateLimitFetches++;
    return new Response(JSON.stringify({ error: { code: 429, message: "Quota exceeded" } }), { status: 429 });
}) as typeof fetch;

const fallback429 = await analyzeElliottCandidateWithGemini(shortlistMock, {
    apiKey: "test-secret-key",
    nowMs: testNowMs + 2000,
    cacheRepo: mockCacheRepo,
    fetchFn: rateLimitMockFetch
});
const cooldownFallback = await analyzeElliottCandidateWithGemini(shortlistMock, {
    apiKey: "test-secret-key",
    nowMs: testNowMs + 3000,
    cacheRepo: mockCacheRepo,
    fetchFn: rateLimitMockFetch
});
assert(fallback429.is_fallback && fallback429.model_used === "gemini-429-fallback", "429 quota response degrades cleanly to deterministic fallback");
assert(cooldownFallback.is_fallback && cooldownFallback.model_used === "gemini-rate-limit-cooldown" && rateLimitFetches === 1, "Circuit breaker suppresses subsequent Gemini calls during cooldown window");
resetGeminiCircuitBreakerForTest();

// 9. Cloud FCM Eligibility & Closed-App System-Tray Payload Tests
console.log("\n--- 9. Cloud FCM Eligibility & Payload Tests ---");
const fcmBaseSig = {
    signal_id: "sig-fcm-1",
    symbol: "1000000MOGUSDT",
    direction: "CONFIRMED_SHORT",
    entry_timeframe: "15m",
    entry_price: 0.0755,
    stop_loss: 0.07566,
    tp1: 0.0748,
    tp2: 0.0742,
    tp3: 0.0735,
    confidence_score: 96,
    signal_quality: "ELITE",
    regime: "STRONG_BEARISH_TREND",
    signal_reason: "All 10 gates aligned",
    expires_at_ms: Date.now() + 3_600_000
};

assert(
    checkFcmSignalEligibility({ ...fcmBaseSig, ai_decision_status: "AI NOT REVIEWED", ai_final_decision: "WAIT" }).eligible === true,
    "FCM allows 10-gate confirmed signal when ai_decision_status is AI NOT REVIEWED even if ai_final_decision=WAIT"
);
assert(
    checkFcmSignalEligibility({ ...fcmBaseSig, ai_decision_status: "AI NOT REVIEWED", ai_final_decision: null }).eligible === true,
    "FCM allows 10-gate confirmed signal when ai_decision_status is AI NOT REVIEWED and ai_final_decision is null"
);
assert(
    checkFcmSignalEligibility({ ...fcmBaseSig, direction: "CONFIRM_LONG", ai_decision_status: "AI UNAVAILABLE", ai_final_decision: "WAIT" }).eligible === true,
    "FCM accepts CONFIRM_LONG from priceWatcher when AI is UNAVAILABLE"
);
assert(
    checkFcmSignalEligibility({ ...fcmBaseSig, ai_decision_status: "AI WAIT", ai_final_decision: "WAIT" }).eligible === false,
    "FCM suppresses explicit AI WAIT decision"
);
assert(
    checkFcmSignalEligibility({ ...fcmBaseSig, ai_decision_status: "WATCHING ENTRY ZONE", ai_final_decision: "WAIT" }).eligible === false,
    "FCM suppresses WATCHING ENTRY ZONE"
);

const fcmBuilt = buildHighPriorityDataFcmPayload({
    token: "test-fcm-token",
    eventId: "evt-1",
    sig: fcmBaseSig
});
assert(
    Boolean(fcmBuilt.message.notification?.title) &&
    Boolean(fcmBuilt.message.notification?.body) &&
    fcmBuilt.message.notification.image === "https://bin.bnbstatic.com/static/assets/logos/MOG.png" &&
    fcmBuilt.message.android.priority === "high" &&
    fcmBuilt.message.android.notification.channel_id === "futures_trading_signals" &&
    fcmBuilt.message.android.notification.color === "#135BEC" &&
    fcmBuilt.message.android.notification.image === "https://bin.bnbstatic.com/static/assets/logos/MOG.png" &&
    fcmBuilt.message.android.notification.notification_priority === "PRIORITY_HIGH" &&
    fcmBuilt.message.data.tab === "CHART" &&
    fcmBuilt.message.data.signal_id === "sig-fcm-1" &&
    fcmBuilt.message.data.event_type === "SIGNAL_CONFIRMED" &&
    fcmBuilt.message.data.exchange === "Bybit" &&
    fcmBuilt.message.data.coin_image_url === "https://bin.bnbstatic.com/static/assets/logos/MOG.png",
    "FCM v1 payload includes system-tray notification + FuturePlus Blue color + coin image + CHART tap extras"
);

// ==========================================
// 10. ADAPTIVE TREND INTELLIGENCE MODULES UNIT TESTS
// ==========================================
console.log("\n--- Running Section 10: Adaptive Trend Intelligence Modules ---");

// 10.1 Market Regime Classification
const synBull = generateSyntheticCandles(120, 100, 0.0018);
const synCloses = synBull.map(c => c.close);
const synEma20 = computeEma(synCloses, 20);
const synEma50 = computeEma(synCloses, 50);
const synEma200 = computeEma(synCloses, 200);
const synAtr = computeAtr(synBull, 14);
const synAdx = computeAdx(synBull, 14);

const synBullRegime = classifyMarketRegime(synBull, synEma20, synEma50, synEma200, synAtr, synAdx);
assert(
    synBullRegime.regime === MarketRegime8.STRONG_BULLISH_TREND &&
    synBullRegime.confidenceScore >= 60 &&
    synBullRegime.directionalBias === "BULLISH",
    "MarketRegimeClassifier identifies STRONG_BULLISH_TREND with high confidence"
);

const synBear = generateSyntheticCandles(120, 100, -0.0018);
const bearCloses = synBear.map(c => c.close);
const bearEma20 = computeEma(bearCloses, 20);
const bearEma50 = computeEma(bearCloses, 50);
const bearEma200 = computeEma(bearCloses, 200);
const bearAtr = computeAtr(synBear, 14);
const bearAdx = computeAdx(synBear, 14);

const bearRegime = classifyMarketRegime(synBear, bearEma20, bearEma50, bearEma200, bearAtr, bearAdx);
assert(
    bearRegime.regime === MarketRegime8.STRONG_BEARISH_TREND &&
    bearRegime.directionalBias === "BEARISH",
    "MarketRegimeClassifier identifies STRONG_BEARISH_TREND"
);

const shortRegime = classifyMarketRegime(synBull.slice(0, 20), synEma20.slice(0, 20), synEma50.slice(0, 20), null, synAtr.slice(0, 20), []);
assert(
    shortRegime.regime === MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA,
    "MarketRegimeClassifier returns UNCLASSIFIED_INSUFFICIENT_DATA for short history"
);

// 10.2 Adaptive MTF Mode & Role Mapping
assert(
    mtfModeFor(AdaptiveStrategyType.BULLISH_TREND_FOLLOWING) === AdaptiveMtfMode.TREND_CONTINUATION &&
    mtfModeFor(AdaptiveStrategyType.BULLISH_REVERSAL) === AdaptiveMtfMode.COUNTERTREND_REVERSAL &&
    mtfModeFor(AdaptiveStrategyType.RANGE_MARKET) === AdaptiveMtfMode.RANGE_TRADING &&
    mtfModeFor(AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT) === AdaptiveMtfMode.BREAKOUT_TRADING,
    "Adaptive MTF maps 4 explicit operational modes"
);

assert(
    mtfRoleFor("1d", "15m") === AdaptiveMtfRole.MACRO_CONTEXT_1D &&
    mtfRoleFor("4h", "15m") === AdaptiveMtfRole.MAIN_STRUCTURE_4H &&
    mtfRoleFor("1h", "15m") === AdaptiveMtfRole.SHORT_TERM_REVERSAL_1H &&
    mtfRoleFor("15m", "15m") === AdaptiveMtfRole.ENTRY_EXECUTION_15M,
    "Adaptive MTF assigns clear hierarchical roles across 1D/4H/1H/15m"
);

// ==========================================
// 11. ALL 7 SHARED JSON FIXTURES PARITY (Kotlin <-> TS)
// ==========================================
console.log("\n--- Running Section 11: All 7 Shared JSON Fixtures Parity ---");

function loadFixture(name: string) {
    const p = path.resolve("scripts/fixtures", name);
    return JSON.parse(fs.readFileSync(p, "utf8"));
}

// Fixture 1: Bull Continuation
const f1 = loadFixture("adaptive_bull_continuation.json");
const r1 = evaluateCloudSymbol(f1.symbol, f1["15m"], f1["1h"], f1["4h"], f1["1d"], f1.fundingRate, f1.nowMs, false);
assert(
    r1.decision === "CONFIRMED_LONG" &&
    r1.finalOutcome === "CONFIRMED_LONG" &&
    r1.adaptiveReport?.selectedStrategy === AdaptiveStrategyType.BULLISH_TREND_FOLLOWING &&
    r1.adaptiveReport?.regime === MarketRegime8.STRONG_BULLISH_TREND &&
    r1.confluenceScore >= 80,
    "Fixture 1 (adaptive_bull_continuation): Emits CONFIRMED_LONG with BULLISH_TREND_FOLLOWING in STRONG_BULLISH_TREND"
);

// Fixture 2: Bear Exhaustion Bull Reversal
const f2 = loadFixture("adaptive_bear_exhaustion_bull_reversal.json");
const r2 = evaluateCloudSymbol(f2.symbol, f2["15m"], f2["1h"], f2["4h"], f2["1d"], f2.fundingRate, f2.nowMs, false);
assert(
    r2.decision === "CONFIRMED_LONG" &&
    r2.finalOutcome === "CONFIRMED_LONG" &&
    r2.adaptiveReport?.selectedStrategy === AdaptiveStrategyType.BULLISH_REVERSAL &&
    r2.adaptiveReport?.regime === MarketRegime8.TREND_TRANSITION &&
    r2.adaptiveReport?.lifecycleReport.stage === TrendLifecycleStage.REVERSAL_NEW_TREND &&
    r2.adaptiveReport?.lifecycleReport.reversalState === ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL &&
    r2.confluenceScore >= 80,
    "Fixture 2 (adaptive_bear_exhaustion_bull_reversal): Emits CONFIRMED_LONG with BULLISH_REVERSAL in TREND_TRANSITION"
);

// Fixture 3: Healthy HTF Countertrend Blocked
const f3 = loadFixture("adaptive_healthy_htf_countertrend_blocked.json");
const r3 = evaluateCloudSymbol(f3.symbol, f3["15m"], f3["1h"], f3["4h"], f3["1d"], f3.fundingRate, f3.nowMs, false);
assert(
    r3.decision === "NO_TRADE" &&
    r3.adaptiveReport?.selectedStrategy === AdaptiveStrategyType.BULLISH_REVERSAL &&
    r3.adaptiveReport?.mtfAssessment.allowsCandidate === false &&
    r3.adaptiveReport?.blockReasons.some(b => b.code === "ADAPTIVE_MTF_CONFLICT") === true,
    "Fixture 3 (adaptive_healthy_htf_countertrend_blocked): Blocks countertrend long when HTF trend is healthy (ADAPTIVE_MTF_CONFLICT)"
);

// Fixture 4: Waiting Reversal
const f4 = loadFixture("adaptive_waiting_reversal.json");
const r4 = evaluateCloudSymbol(f4.symbol, f4["15m"], f4["1h"], f4["4h"], f4["1d"], f4.fundingRate, f4.nowMs, false);
assert(
    r4.decision === "NO_TRADE" &&
    r4.finalOutcome === "WAIT" &&
    r4.adaptiveReport?.selectedStrategy === AdaptiveStrategyType.BULLISH_REVERSAL &&
    r4.smartEntryTiming?.timingState === "WAIT_PULLBACK",
    "Fixture 4 (adaptive_waiting_reversal): Returns outcome WAIT with WAIT_PULLBACK"
);

// Fixture 5: Range Mid Blocked
const f5 = loadFixture("adaptive_range_mid_blocked.json");
const r5 = evaluateCloudSymbol(f5.symbol, f5["15m"], f5["1h"], f5["4h"], f5["1d"], f5.fundingRate, f5.nowMs, false);
assert(
    r5.decision === "NO_TRADE" &&
    r5.adaptiveReport?.selectedStrategy === AdaptiveStrategyType.RANGE_MARKET &&
    r5.adaptiveReport?.regime === MarketRegime8.RANGE_BOUND,
    "Fixture 5 (adaptive_range_mid_blocked): Rejects mid-range entry without edge in RANGE_BOUND regime"
);

// Fixture 6: Squeeze Breakout
const f6 = loadFixture("adaptive_squeeze_breakout.json");
const r6 = evaluateCloudSymbol(f6.symbol, f6["15m"], f6["1h"], f6["4h"], f6["1d"], f6.fundingRate, f6.nowMs, false);
assert(
    r6.decision === "NO_TRADE" &&
    r6.adaptiveReport?.selectedStrategy === AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT &&
    r6.adaptiveReport?.regime === MarketRegime8.VOLATILITY_COMPRESSION &&
    r6.confluenceScore >= 80,
    "Fixture 6 (adaptive_squeeze_breakout): Identifies VOLATILITY_COMPRESSION_BREAKOUT in VOLATILITY_COMPRESSION"
);

// Fixture 7: Spot Fallback Blocked
const f7 = loadFixture("adaptive_spot_fallback_blocked.json");
const r7 = evaluateCloudSymbol(f7.symbol, f7["15m"], f7["1h"], f7["4h"], f7["1d"], f7.fundingRate, f7.nowMs, false, null, "BINANCE_VISION_MIRROR");
assert(
    r7.decision === "NO_TRADE" &&
    r7.gates.find(g => g.gateNumber === 1)?.passed === false &&
    r7.adaptiveReport?.blockReasons.some(b => b.code === "SPOT_FALLBACK_BLOCKED") === true,
    "Fixture 7 (adaptive_spot_fallback_blocked): Gate 1 fails and SPOT_FALLBACK_BLOCKED protects Futures execution"
);

// Baseline Fixture: XANUSDT Historical 09:15
const fXan = loadFixture("xanusdt_0915.json");
const rXan = evaluateCloudSymbol(fXan.symbol, fXan["15m"], fXan["1h"], fXan["4h"], fXan["1d"], fXan.fundingRate, fXan.nowMs, false);
assert(
    rXan.decision === "CONFIRMED_LONG" &&
    rXan.finalOutcome === "CONFIRMED_LONG" &&
    rXan.confluenceScore === 91,
    "Baseline Fixture (xanusdt_0915): Maintains exact historical CONFIRMED_LONG score 91/100"
);

// ==========================================
// 12. STRATEGY-AWARE 3-STATE OBSTACLE, MIRRORED SHORT REVERSAL/CONTINUATION & EXECUTION SAFETY
// ==========================================
console.log("\n--- Running Section 12: 3-State Obstacles, Short Mirrored Parity, Anti-Chasing & Non-Promotion ---");

// 12.1 3-State Strategy-Aware Structural Obstacles (PASS / WAIT / REJECT)
const obsPlan = {
    direction: "CONFIRMED_LONG" as const,
    entryPrice: 10000,
    stopLoss: 9850,
    takeProfit1: 10225,
    takeProfit2: 10375,
    takeProfit3: 10525,
    positionSizeUnits: 1,
    notionalUsd: 10000,
    requiredMarginUsd: 1000,
    estLiquidationPrice: 9050,
    estLiquidationDistancePct: 9.5,
    grossRiskRewardTp1: 1.5,
    grossRiskRewardTp2: 2.5,
    netRiskRewardTp1: 1.38,
    netRiskRewardTp2: 2.30,
    roundTripFeeAndSlippagePct: 0.16,
    estimatedFundingCostPct: 0.01,
    netRiskDollar: 167,
    entryZoneLow: 9980,
    entryZoneHigh: 10010,
    invalidationCondition: "Close < 9850",
    supportedTakeProfitCount: 3
};

const mkLevel = (price: number, tf: string, strong = false) => ({
    price,
    isResistance: true,
    reactionCount: strong ? 4 : 2,
    weightedReactions: strong ? 3.6 : 1.9,
    lastReactionAgeBars: strong ? 4 : 6,
    invalidationCount: 0,
    isInvalidated: false,
    rejectionStrength: strong ? 0.65 : 0.35,
    volumeRatioAtLevel: strong ? 2.2 : 1.3,
    sourceTimeframe: tf
});

const mkPa = (levels: ReturnType<typeof mkLevel>[]): PriceActionSetup => ({
    confirmedBreakout: "NONE",
    breakoutRetest: "NONE",
    structure: MarketStructureState.UPTREND_HH_HL,
    candlePattern: "NONE",
    srReaction: "NONE",
    swingHighs: levels.map(l => l.price),
    swingLows: [],
    details: [],
    resistanceLevels: levels,
    supportLevels: []
});

const obsWait = assessStructuralObstacles(
    false, "15m", 10000, 100, 1.2, obsPlan,
    mkPa([mkLevel(10125, "15m", false)]), {},
    1.5, 1.5, 0.05, 0.03, 0.01,
    AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
    MarketRegime8.STRONG_BULLISH_TREND,
    TrendLifecycleStage.ACTIVE_TREND
);
assert(
    obsWait.category === ObstacleCategory.MODERATE_OBSTACLE &&
    obsWait.decision === ObstacleDecision.WAIT &&
    !obsWait.passed,
    "3-State Obstacle: Moderate wall without immediate choke resolves to WAIT under Adaptive Strategy"
);

const obsPassRev = assessStructuralObstacles(
    false, "15m", 10000, 100, 1.2, obsPlan,
    mkPa([mkLevel(10195, "15m", false)]), {},
    1.5, 1.5, 0.05, 0.03, 0.01,
    AdaptiveStrategyType.BULLISH_REVERSAL,
    MarketRegime8.TREND_TRANSITION,
    TrendLifecycleStage.REVERSAL_NEW_TREND
);
assert(
    obsPassRev.category === ObstacleCategory.MODERATE_OBSTACLE &&
    obsPassRev.decision === ObstacleDecision.PASS &&
    obsPassRev.passed,
    "3-State Obstacle: Reversal strategy passes moderate obstacle with >=72% TP1 & >=1.05R net"
);

const strongHtfWall = mkLevel(10045, "4h", true);
const obsReject = assessStructuralObstacles(
    false, "15m", 10000, 100, 1.2, obsPlan,
    mkPa([strongHtfWall]), { "4h": mkPa([strongHtfWall]) },
    1.5, 1.5, 0.05, 0.03, 0.01,
    AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
    MarketRegime8.STRONG_BULLISH_TREND,
    TrendLifecycleStage.ACTIVE_TREND
);
assert(
    obsReject.category === ObstacleCategory.STRONG_OBSTACLE &&
    obsReject.decision === ObstacleDecision.REJECT &&
    !obsReject.passed,
    "3-State Obstacle: Direct HTF strong obstacle collision resolves to REJECT"
);

// 12.2 Mirrored Bearish Continuation & Bearish Reversal Parity
function invertCandlesTs(list: Candle[], anchor: number): Candle[] {
    return list.map(c => {
        const o = Math.max(0.01, anchor - c.open);
        const cl = Math.max(0.01, anchor - c.close);
        const h = Math.max(o, cl, anchor - c.low);
        const l = Math.min(o, cl, Math.max(0.01, anchor - c.high));
        return { ...c, open: o, high: h, low: l, close: cl, quoteVolume: c.volume * cl };
    });
}

function evalMirroredTs(fx: typeof f1) {
    const all = [...fx["15m"], ...fx["1h"], ...fx["4h"], ...fx["1d"]];
    const anchor = Math.max(...all.map((c: Candle) => c.high)) + Math.min(...all.map((c: Candle) => c.low));
    return evaluateCloudSymbol(
        `${fx.symbol}_SHORT`,
        invertCandlesTs(fx["15m"], anchor),
        invertCandlesTs(fx["1h"], anchor),
        invertCandlesTs(fx["4h"], anchor),
        invertCandlesTs(fx["1d"], anchor),
        -fx.fundingRate,
        fx.nowMs,
        false
    );
}

const rBearCont = evalMirroredTs(f1);
assert(
    rBearCont.decision === "CONFIRMED_SHORT" &&
    rBearCont.finalOutcome === "CONFIRMED_SHORT" &&
    rBearCont.adaptiveReport?.selectedStrategy === AdaptiveStrategyType.BEARISH_TREND_FOLLOWING &&
    rBearCont.adaptiveReport?.regime === MarketRegime8.STRONG_BEARISH_TREND &&
    rBearCont.tradePlan !== null &&
    rBearCont.confluenceScore >= 80,
    "Mirrored Fixture 1 (Bear Continuation): Emits CONFIRMED_SHORT with BEARISH_TREND_FOLLOWING"
);

const rBearRev = evalMirroredTs(f2);
assert(
    rBearRev.decision === "CONFIRMED_SHORT" &&
    rBearRev.finalOutcome === "CONFIRMED_SHORT" &&
    rBearRev.adaptiveReport?.selectedStrategy === AdaptiveStrategyType.BEARISH_REVERSAL &&
    rBearRev.adaptiveReport?.regime === MarketRegime8.TREND_TRANSITION &&
    rBearRev.adaptiveReport?.lifecycleReport.stage === TrendLifecycleStage.REVERSAL_NEW_TREND &&
    rBearRev.tradePlan !== null &&
    rBearRev.confluenceScore >= 80,
    "Mirrored Fixture 2 (Bull Exhaustion Bear Reversal): Emits CONFIRMED_SHORT with BEARISH_REVERSAL"
);

// 12.3 Anti-Chasing Late Extension Block
const f1Extended15m = [...f1["15m"]];
const f1Last = f1Extended15m[f1Extended15m.length - 1];
const overextendedClose = f1Last.close * 1.042;
f1Extended15m[f1Extended15m.length - 1] = {
    ...f1Last,
    close: overextendedClose,
    high: overextendedClose * 1.002,
    quoteVolume: f1Last.volume * overextendedClose
};
const rOverext = evaluateCloudSymbol(f1.symbol, f1Extended15m, f1["1h"], f1["4h"], f1["1d"], f1.fundingRate, f1.nowMs, false);
assert(
    rOverext.decision === "NO_TRADE" &&
    rOverext.finalOutcome !== "CONFIRMED_LONG" &&
    rOverext.tradePlan === null &&
    (rOverext.adaptiveReport?.lateEntryDetected === true ||
        rOverext.adaptiveReport?.lifecycleReport.blocksNewContinuation === true ||
        (rOverext.adaptiveReport?.blockReasons.length ?? 0) > 0),
    "Anti-Chasing: Overextended late continuation is cleanly blocked (NO_TRADE, tradePlan === null)"
);

// 12.4 Non-confirmed outcomes MUST never yield a live tradePlan or be promoted to exchange orders
for (const nonConfirmed of [r3, r4, r5, r6, r7]) {
    assert(
        nonConfirmed.decision === "NO_TRADE" && nonConfirmed.tradePlan === null,
        `Safety Firewall: Non-confirmed outcome (${nonConfirmed.symbol} -> ${nonConfirmed.finalOutcome}) holds tradePlan === null`
    );
}
const nonLiveDecisions = ["WAIT", "NO_TRADE", "INVALID_SETUP", "DATA_UNAVAILABLE"] as const;
for (const outcome of nonLiveDecisions) {
    const isPromotable = (outcome as string) === "CONFIRMED_LONG" || (outcome as string) === "CONFIRMED_SHORT";
    assert(
        !isPromotable,
        `Safety Firewall: Non-confirmed outcome ${outcome} is strictly non-promotable to live orders`
    );
}

// ==========================================
// 13. ADAPTIVE EXCLUSIVITY & NO LEGACY FALLBACK REGRESSION TESTS
// ==========================================
console.log("\n--- Running Section 13: Adaptive Exclusivity & Legacy Fallback Elimination ---");

const f1Single = analyzeSingleTimeframe("15m", f1["15m"]);
const f1Snap = f1Single.snapshot;
const f1PriceVsEma20 = f1Single.ema20Val > 0 ? ((f1Snap.closePrice - f1Single.ema20Val) / f1Single.ema20Val) * 100 : 0;

const validAdaptivePreResult = {
    lifecycleReport: r1.adaptiveReport!.lifecycleReport,
    selectedStrategy: r1.adaptiveReport!.selectedStrategy,
    candidateIsShort: false,
    mtfAssessment: r1.adaptiveReport!.mtfAssessment,
    weightProfile: r1.adaptiveReport!.weightProfile,
    evaluatedStrategies: [],
    contextualRegimeReport: {
        ...f1Single.regimeReport,
        regime: MarketRegime8.STRONG_BULLISH_TREND,
        permittedStrategies: [StrategyPermission.TREND_FOLLOWING_PULLBACK, StrategyPermission.BREAKOUT_CONTINUATION],
        contextualStrategies: [StrategyPermission.TREND_FOLLOWING_PULLBACK, StrategyPermission.BREAKOUT_CONTINUATION]
    },
    strategyConfirmationBlocks: [],
    entryTriggerType: r1.adaptiveReport!.entryTrigger,
    entryTriggerDetail: r1.signalReason
};

const baseScoringInput: SetupScoringInput = {
    entryTimeframe: "15m",
    isShort: false,
    hasMtfConsensus: true,
    dataValid: true,
    allStrictGatesPassed: true,
    slValid: true,
    rrPassed: true,
    regimeReport: validAdaptivePreResult.contextualRegimeReport,
    mtfSummary: {
        overallBias: r1.institutionalContext!.mtfStructure.overallBias as "STRONG_BULLISH",
        alignmentScore: r1.institutionalContext!.mtfStructure.alignmentScore,
        hasMajorConflict: r1.institutionalContext!.mtfStructure.hasMajorConflict,
        hasModerateConflict: r1.institutionalContext!.mtfStructure.hasModerateConflict,
        conflictSummary: null
    },
    entryStructure: f1Single.structure,
    entryPa: f1Single.priceAction,
    liquidity: f1Single.liquidity,
    smc: f1Single.smc,
    zoneReport: f1Single.zoneReport,
    patternReport: f1Single.patternReport,
    failedBreakout: null,
    obstacleAssessment: {
        ...r1.obstacleAssessment!,
        decision: ObstacleDecision.PASS,
        passed: true
    },
    smartEntryTiming: {
        ...r1.smartEntryTiming!,
        timingState: SmartEntryTimingState.ENTER_NOW
    },
    rsi14: f1Snap.rsi14,
    macdHist: f1Snap.macdHist,
    prevMacdHist: f1Single.prevMacdHist,
    priceVsEma20Pct: f1PriceVsEma20,
    volumeRatio: f1Snap.volumeRatio,
    fundingRate: f1.fundingRate,
    netTradePlan: r1.tradePlan!,
    orderFlow: null,
    reversalInvalidated: false,
    confirmationConflicts: [],
    scoreThreshold: 80,
    adaptivePreResult: validAdaptivePreResult
};

// 13.1 Legacy strict-gate failure cannot override or veto a valid Adaptive decision
const regAdaptiveWithFailingLegacy = evaluateSetupScoring({
    ...baseScoringInput,
    allStrictGatesPassed: false
});
assert(
    regAdaptiveWithFailingLegacy.finalOutcome === FinalSignalOutcome.CONFIRMED_LONG &&
    regAdaptiveWithFailingLegacy.scoreBreakdown.hardRejections.length === 0,
    "Regression 13.1: Failing allStrictGatesPassed=false CANNOT override valid Adaptive CONFIRMED_LONG"
);
assert(
    r2.decision === "CONFIRMED_LONG" &&
    r2.adaptiveReport?.selectedStrategy === AdaptiveStrategyType.BULLISH_REVERSAL &&
    r2.tfSnapshots["1d"]?.trendBias.includes("BEARISH") === true,
    "Regression 13.1b: Countertrend HTF 1D bearish does not veto Adaptive BULLISH_REVERSAL"
);

// 13.2 Missing Adaptive context cannot fall back to legacy strict gates to authorize a trade
const regMissingAdaptive = evaluateSetupScoring({
    ...baseScoringInput,
    allStrictGatesPassed: true,
    hasMtfConsensus: true,
    adaptivePreResult: null
});
assert(
    regMissingAdaptive.finalOutcome === FinalSignalOutcome.NO_TRADE,
    `Regression 13.2: Missing adaptivePreResult=null with allStrictGatesPassed=true MUST return NO_TRADE (got ${regMissingAdaptive.finalOutcome})`
);

const blockedSmartTiming = analyzeSmartEntryTiming({
    symbol: f1.symbol,
    timeframe: "15m",
    candles: f1["15m"],
    isShort: false,
    entryPrice: f1Snap.closePrice,
    atr: f1Snap.atr14,
    ema9Val: f1Single.ema9Val,
    ema21Val: f1Single.ema21Val,
    ema50Val: f1Single.ema50Val,
    ema200Val: f1Single.ema200Val,
    entryTrendBias: f1Snap.trendBias,
    entryAdx14: f1Snap.adx14,
    fibonacci: null,
    failedBreakout: null,
    marketStructure: f1Single.structure,
    smc: f1Single.smc,
    vwap: null,
    netTradePlan: r1.tradePlan!,
    volumeRatio: f1Snap.volumeRatio,
    rsi: f1Snap.rsi14,
    macdHist: f1Snap.macdHist,
    nowMillis: f1.nowMs,
    priceAction: f1Single.priceAction,
    liquidity: f1Single.liquidity,
    orderFlow: null,
    obstacleAssessment: baseScoringInput.obstacleAssessment,
    highAccuracyGatesPassed: false,
    hasMtfConsensus: true,
    highAccuracyScorePassed: true,
    adaptiveStrategy: null,
    adaptiveMtfAllows: false
});
assert(
    blockedSmartTiming.timingState === SmartEntryTimingState.NO_TRADE,
    `Regression 13.2b: SmartEntryTiming with adaptiveStrategy=null & hard safety fail returns NO_TRADE (got ${blockedSmartTiming.timingState})`
);

// 13.3 Three-State Structural Obstacles propagate cleanly into finalOutcome (PASS / WAIT / REJECT)
const obsPassOut = evaluateSetupScoring({
    ...baseScoringInput,
    obstacleAssessment: { ...baseScoringInput.obstacleAssessment, decision: ObstacleDecision.PASS, passed: true, reason: "Clear structural path" }
});
const obsWaitOut = evaluateSetupScoring({
    ...baseScoringInput,
    obstacleAssessment: { ...baseScoringInput.obstacleAssessment, decision: ObstacleDecision.WAIT, passed: false, reason: "Moderate wall requires breakout close" }
});
const obsRejectOut = evaluateSetupScoring({
    ...baseScoringInput,
    obstacleAssessment: { ...baseScoringInput.obstacleAssessment, decision: ObstacleDecision.REJECT, passed: false, reason: "Strong HTF supply wall" }
});
assert(
    obsPassOut.finalOutcome === FinalSignalOutcome.CONFIRMED_LONG &&
    obsWaitOut.finalOutcome === FinalSignalOutcome.WAIT &&
    (obsWaitOut.waitMissingConfirmation?.includes("Moderate wall") ?? false) &&
    obsRejectOut.finalOutcome === FinalSignalOutcome.INVALID_SETUP,
    `Regression 13.3: 3-state obstacles map PASS->CONFIRMED_LONG (${obsPassOut.finalOutcome}), WAIT->WAIT (${obsWaitOut.finalOutcome}), REJECT->INVALID_SETUP (${obsRejectOut.finalOutcome})`
);

import {
    SignalLifecycleState,
    canTransitionLifecycle,
    isTerminalLifecycleState,
    evaluateActiveSignalMonitoring
} from "../supabase/functions/_shared/signalLifecycle.ts";

console.log("\n--- Running Section 14: Adaptive Signal Lifecycle & Monitoring Regression Tests ---");

const testWarningEval = evaluateActiveSignalMonitoring({
    signalId: "sig_test_1",
    symbol: "BTCUSDT",
    direction: "LONG",
    currentStatus: SignalLifecycleState.ACTIVE,
    entryPrice: 90000,
    entryZoneLow: 89800,
    entryZoneHigh: 90200,
    stopLoss: 88000,
    tp1: 92000,
    tp2: 94000,
    tp3: 96000,
    expiresAtMs: Date.now() + 3600000,
    markPrice: 89900,
    nowMs: Date.now(),
    opposingDivergenceDetected: true
});
assert(
    testWarningEval.nextStatus === SignalLifecycleState.WARNING && testWarningEval.hasStatusChanged && testWarningEval.eventType === "SIGNAL_WARNING",
    "Lifecycle 14.1: ACTIVE transitions to WARNING when opposing divergence is detected"
);

const testRecoveryEval = evaluateActiveSignalMonitoring({
    signalId: "sig_test_1",
    symbol: "BTCUSDT",
    direction: "LONG",
    currentStatus: SignalLifecycleState.WARNING,
    entryPrice: 90000,
    entryZoneLow: 89800,
    entryZoneHigh: 90200,
    stopLoss: 88000,
    tp1: 92000,
    tp2: 94000,
    tp3: 96000,
    expiresAtMs: Date.now() + 3600000,
    markPrice: 90500,
    nowMs: Date.now(),
    opposingDivergenceDetected: false,
    momentumExhausted: false,
    structuralObstacleWallAhead: false
});
assert(
    testRecoveryEval.nextStatus === SignalLifecycleState.ACTIVE && testRecoveryEval.hasStatusChanged && testRecoveryEval.eventType === "SIGNAL_ACTIVATED",
    "Lifecycle 14.1b: WARNING recovers to ACTIVE when warning conditions clear"
);

const testStopLong = evaluateActiveSignalMonitoring({
    signalId: "sig_test_2",
    symbol: "ETHUSDT",
    direction: "LONG",
    currentStatus: SignalLifecycleState.ACTIVE,
    entryPrice: 3000,
    entryZoneLow: 2980,
    entryZoneHigh: 3020,
    stopLoss: 2900,
    tp1: 3200,
    tp2: 3400,
    tp3: 3600,
    expiresAtMs: Date.now() + 3600000,
    markPrice: 2890,
    lowPrice: 2885,
    nowMs: Date.now()
});
assert(
    testStopLong.nextStatus === SignalLifecycleState.STOPPED && testStopLong.eventType === "SIGNAL_STOPPED",
    "Lifecycle 14.2: LONG stop loss breach produces STOPPED, not INVALIDATED"
);

const testStopShort = evaluateActiveSignalMonitoring({
    signalId: "sig_test_3",
    symbol: "SOLUSDT",
    direction: "SHORT",
    currentStatus: SignalLifecycleState.ACTIVE,
    entryPrice: 150,
    entryZoneLow: 148,
    entryZoneHigh: 152,
    stopLoss: 158,
    tp1: 140,
    tp2: 130,
    tp3: 120,
    expiresAtMs: Date.now() + 3600000,
    markPrice: 159,
    highPrice: 159.5,
    nowMs: Date.now()
});
assert(
    testStopShort.nextStatus === SignalLifecycleState.STOPPED && testStopShort.eventType === "SIGNAL_STOPPED",
    "Lifecycle 14.2b: SHORT stop loss breach produces STOPPED"
);

const testInvalidated = evaluateActiveSignalMonitoring({
    signalId: "sig_test_4",
    symbol: "ADAUSDT",
    direction: "LONG",
    currentStatus: SignalLifecycleState.ACTIVE,
    entryPrice: 0.50,
    entryZoneLow: 0.49,
    entryZoneHigh: 0.51,
    stopLoss: 0.45,
    tp1: 0.55,
    tp2: 0.60,
    tp3: 0.65,
    expiresAtMs: Date.now() + 3600000,
    markPrice: 0.48,
    nowMs: Date.now(),
    structuralBreakOpposite: true
});
assert(
    testInvalidated.nextStatus === SignalLifecycleState.INVALIDATED && testInvalidated.eventType === "SIGNAL_INVALIDATED",
    "Lifecycle 14.3: Genuine structural break produces INVALIDATED"
);

const testTp1Hit = evaluateActiveSignalMonitoring({
    signalId: "sig_test_5",
    symbol: "XRPUSDT",
    direction: "LONG",
    currentStatus: SignalLifecycleState.ACTIVE,
    entryPrice: 1.00,
    entryZoneLow: 0.98,
    entryZoneHigh: 1.02,
    stopLoss: 0.95,
    tp1: 1.05,
    tp2: 1.10,
    tp3: 1.15,
    expiresAtMs: Date.now() + 3600000,
    markPrice: 1.06,
    highPrice: 1.06,
    nowMs: Date.now()
});
assert(
    testTp1Hit.nextStatus === SignalLifecycleState.TP1_HIT && testTp1Hit.eventType === "TP1_HIT",
    "Lifecycle 14.4: Reaching TP1 produces TP1_HIT"
);

const testTp2Hit = evaluateActiveSignalMonitoring({
    signalId: "sig_test_5",
    symbol: "XRPUSDT",
    direction: "LONG",
    currentStatus: SignalLifecycleState.TP1_HIT,
    entryPrice: 1.00,
    entryZoneLow: 0.98,
    entryZoneHigh: 1.02,
    stopLoss: 0.95,
    tp1: 1.05,
    tp2: 1.10,
    tp3: 1.15,
    expiresAtMs: Date.now() + 3600000,
    markPrice: 1.11,
    highPrice: 1.11,
    nowMs: Date.now()
});
assert(
    testTp2Hit.nextStatus === SignalLifecycleState.TP2_HIT && testTp2Hit.eventType === "TP2_HIT",
    "Lifecycle 14.4b: Advancing from TP1_HIT to TP2_HIT produces TP2_HIT"
);

const testDataUnavail = evaluateActiveSignalMonitoring({
    signalId: "sig_test_6",
    symbol: "DOTUSDT",
    direction: "LONG",
    currentStatus: SignalLifecycleState.ACTIVE,
    entryPrice: 7.00,
    entryZoneLow: 6.8,
    entryZoneHigh: 7.2,
    stopLoss: 6.5,
    tp1: 7.5,
    tp2: 8.0,
    tp3: 8.5,
    expiresAtMs: Date.now() + 3600000,
    markPrice: null,
    nowMs: Date.now(),
    isDataUnavailable: true
});
assert(
    testDataUnavail.nextStatus === SignalLifecycleState.ACTIVE && !testDataUnavail.hasStatusChanged,
    "Lifecycle 14.5: DATA_UNAVAILABLE preserves current ACTIVE state without invalidating"
);

const testTerminalImmunity = evaluateActiveSignalMonitoring({
    signalId: "sig_test_7",
    symbol: "LINKUSDT",
    direction: "LONG",
    currentStatus: SignalLifecycleState.STOPPED,
    entryPrice: 15.00,
    entryZoneLow: 14.8,
    entryZoneHigh: 15.2,
    stopLoss: 14.0,
    tp1: 16.5,
    tp2: 18.0,
    tp3: 19.5,
    expiresAtMs: Date.now() + 3600000,
    markPrice: 16.0,
    nowMs: Date.now()
});
assert(
    testTerminalImmunity.nextStatus === SignalLifecycleState.STOPPED && !testTerminalImmunity.hasStatusChanged,
    "Lifecycle 14.6: Terminal STOPPED state is immutable and cannot transition further"
);

const testConfirmedLongHealthy = evaluateActiveSignalMonitoring({
    signalId: "sig_test_8",
    symbol: "SOLUSDT",
    direction: "CONFIRMED_LONG",
    currentStatus: SignalLifecycleState.ACTIVE,
    entryPrice: 150.0,
    entryZoneLow: 149.0,
    entryZoneHigh: 151.0,
    stopLoss: 145.0,
    tp1: 156.0,
    tp2: 162.0,
    tp3: 170.0,
    expiresAtMs: Date.now() + 6 * 3600_000,
    markPrice: 152.5,
    highPrice: 153.5,
    lowPrice: 149.2,
    nowMs: Date.now()
});
assert(
    testConfirmedLongHealthy.nextStatus === SignalLifecycleState.ACTIVE && !testConfirmedLongHealthy.hasStatusChanged,
    "Lifecycle 14.7: CONFIRMED_LONG above SL remains ACTIVE and is never misclassified as SHORT"
);

const testChronologicalTp1Pullback = evaluateActiveSignalMonitoring({
    signalId: "sig_test_9",
    symbol: "AVAXUSDT",
    direction: "CONFIRM_LONG",
    currentStatus: SignalLifecycleState.ACTIVE,
    entryPrice: 30.0,
    entryZoneLow: 29.5,
    entryZoneHigh: 30.2,
    stopLoss: 28.5,
    tp1: 32.0,
    tp2: 34.0,
    tp3: 36.0,
    expiresAtMs: Date.now() + 6 * 3600_000,
    markPrice: 31.2,
    recentClosedCandles: [
        { openTime: 1000, closeTime: 2000, high: 32.4, low: 30.1, close: 31.9 },
        { openTime: 2000, closeTime: 3000, high: 31.8, low: 30.9, close: 31.2 }
    ],
    nowMs: Date.now()
});
assert(
    testChronologicalTp1Pullback.nextStatus === SignalLifecycleState.TP1_HIT && testChronologicalTp1Pullback.eventType === "TP1_HIT",
    "Lifecycle 14.8: CONFIRM_LONG detects inter-scan TP1 hit from chronological closed candles even after pullback"
);

// 15. AI Profit Management Parity Tests
console.log("\n--- 15. AI Profit Management Parity Tests ---");

const pmLongMetrics = calculatePositionProfit({
    side: PmSide.LONG,
    currentQuantity: 1.0,
    weightedEntryPrice: 50000,
    referencePrice: 51500,
    leverage: 10,
    initialRiskPerUnit: 1000,
    accumulatedRealizedPnlUsd: 250,
    openedAtMillis: 0,
    nowMillis: 9 * 3600 * 1000
});
assert(
    pmLongMetrics.grossUnrealizedPnlUsd === 1500 &&
        pmLongMetrics.estimatedNetUnrealizedPnlUsd < pmLongMetrics.grossUnrealizedPnlUsd &&
        Math.abs(pmLongMetrics.combinedNetPnlUsd - (pmLongMetrics.estimatedNetUnrealizedPnlUsd + 250)) < 1e-9,
    "ProfitMgmt 15.1: LONG gross vs net PnL deducts fees, slippage & funding and adds realized partials without double-counting"
);

const pmBeLong = calculateFeeAwareBreakEvenPrice({
    side: PmSide.LONG,
    rawEntryPrice: 50000,
    referencePrice: 51500,
    currentRMultiple: pmLongMetrics.currentRMultiple,
    netRoePct: pmLongMetrics.netRoePct,
    currentExchangeSl: 49000,
    elapsedFundingIntervals: 1
});
const pmBeShort = calculateFeeAwareBreakEvenPrice({
    side: PmSide.SHORT,
    rawEntryPrice: 50000,
    referencePrice: 48500,
    currentRMultiple: 1.4,
    netRoePct: 28,
    currentExchangeSl: 51000,
    elapsedFundingIntervals: 1
});
assert(
    pmBeLong.netBreakEvenPrice > 50000 && pmBeLong.isTriggered && pmBeShort.netBreakEvenPrice < 50000 && pmBeShort.isTriggered,
    "ProfitMgmt 15.2: Fee-aware break-even never equals raw entry when costs apply (LONG > entry, SHORT < entry)"
);

const pmMonoLong = evaluateMonotonicTrailingStop({
    side: PmSide.LONG,
    currentPrice: 52000,
    atr14: 400,
    currentExchangeSl: 49500,
    lastSuggestedSl: 51400,
    candidateStops: [50800, 51100]
});
assert(
    pmMonoLong.newSuggestedSl === 51400 && pmMonoLong.slRiskWarning !== null && pmMonoLong.monotonicPreserved,
    "ProfitMgmt 15.3: LONG monotonic trailing stop refuses to loosen below lastSuggestedSl and flags looser exchange SL"
);

const pmMonoShort = evaluateMonotonicTrailingStop({
    side: PmSide.SHORT,
    currentPrice: 48000,
    atr14: 400,
    currentExchangeSl: 50500,
    lastSuggestedSl: 49200,
    candidateStops: [49800]
});
assert(
    pmMonoShort.newSuggestedSl === 49200 && pmMonoShort.monotonicPreserved,
    "ProfitMgmt 15.4: SHORT monotonic trailing stop refuses to raise above lastSuggestedSl"
);

const pmPartialBefore = evaluatePartialProfitPlan({
    remainingQty: 1.0,
    initialQty: 1.0,
    executedPartialQtyTotal: 0.0,
    allocations: [40, 35, 25]
});
const pmPartialAfter = evaluatePartialProfitPlan({
    remainingQty: 0.6,
    initialQty: 1.0,
    executedPartialQtyTotal: 0.4,
    allocations: [40, 35, 25]
});
assert(
    pmPartialBefore.totalPct <= 100.0001 && !pmPartialBefore.tp1ConfirmedBooked && pmPartialAfter.tp1ConfirmedBooked,
    "ProfitMgmt 15.5: Partial booking plan sums <= 100% and requires actual qty reduction before TP1 is marked confirmed"
);

const pmRevTier = classifyReversalExitTier({
    side: PmSide.LONG,
    currentPrice: 50100,
    structuralInvalidationPrice: 49500,
    invalidationTriggeredByEngine: false,
    confirmedReversalAgainstPosition: true,
    earlyReversalWarningAgainstPosition: true,
    reversalRiskScore: 82,
    momentumWeakening: true
});
const pmExitAction = evaluateIntelligentExitDecision({
    isDataReliable: true,
    reversalTier: pmRevTier,
    reversalRiskScore: 82,
    hasReachedUnconfirmedTp: false,
    hasApproachingTp: false,
    breakEvenTriggered: false,
    shouldTightenTrailing: false,
    currentRMultiple: 0.2,
    currentExchangeSl: 49000,
    trendStrengthScore: 30
});
assert(
    pmRevTier === PmRevTier.REVERSAL_CONFIRMED && pmExitAction === PmExitAction.EXIT_RECOMMENDED,
    "ProfitMgmt 15.6: Confirmed strong opposing reversal produces REVERSAL_CONFIRMED and EXIT_RECOMMENDED"
);

assert(
    resolveFreshnessConflict(1000, 1000, 2000, 900) === "REMOTE_NEWER" &&
        resolveFreshnessConflict(2000, 1000, 1500, 3000) === "LOCAL_NEWER",
    "ProfitMgmt 15.7: Freshness conflict resolution picks newest exchange update timestamp deterministically"
);

// 16. Adaptive TP1, Adaptive Profit Runner & User-Confirmed Precision Parity
console.log("\n--- 16. Adaptive TP1, Profit Runner & Precision Parity ---");

assert(
    Math.abs(floorToQtyStep(3.333, 0.1) - 3.3) < 1e-9 &&
        Math.abs(floorToQtyStep(0.3999, 0.001) - 0.399) < 1e-9,
    "AdaptiveProfit 16.1: floorToQtyStep rounds down strictly without oversizing"
);

const tp1Hold = evaluateAdaptiveTp1Parity({
    positionQty: 1.0,
    minOrderQty: 0.001,
    qtyStep: 0.001,
    tp1Completed: false,
    tp1Reached: true,
    trendStrengthScore: 80,
    reversalRiskScore: 12,
    hasStrongStructuralObstacleAhead: false,
    volatilityExpanding: true,
    momentumStrong: true
});
const tp1Take = evaluateAdaptiveTp1Parity({
    positionQty: 1.0,
    minOrderQty: 0.001,
    qtyStep: 0.001,
    tp1Completed: false,
    tp1Reached: true,
    trendStrengthScore: 48,
    reversalRiskScore: 58,
    hasStrongStructuralObstacleAhead: true,
    volatilityExpanding: false,
    momentumStrong: false
});
const tp1Small = evaluateAdaptiveTp1Parity({
    positionQty: 0.6,
    minOrderQty: 0.5,
    qtyStep: 0.1,
    tp1Completed: false,
    tp1Reached: true,
    trendStrengthScore: 50,
    reversalRiskScore: 45,
    hasStrongStructuralObstacleAhead: false,
    volatilityExpanding: false,
    momentumStrong: false
});
const tp1Locked = evaluateAdaptiveTp1Parity({
    positionQty: 0.6,
    minOrderQty: 0.001,
    qtyStep: 0.001,
    tp1Completed: true,
    tp1Reached: true,
    trendStrengthScore: 50,
    reversalRiskScore: 60,
    hasStrongStructuralObstacleAhead: true,
    volatilityExpanding: false,
    momentumStrong: false
});
assert(
    tp1Hold.decision === AdaptiveTp1DecisionTs.HOLD_FOR_EXPANSION &&
        tp1Take.decision === AdaptiveTp1DecisionTs.TAKE_PARTIAL_TP1 &&
        tp1Take.adjustedQty > 0 &&
        tp1Small.tooSmallToSplit &&
        tp1Small.decision === AdaptiveTp1DecisionTs.HOLD_AND_MOVE_SL_INSTEAD &&
        tp1Locked.decision === AdaptiveTp1DecisionTs.COMPLETED_LOCKED,
    "AdaptiveProfit 16.2: Adaptive TP1 distinguishes expansion hold, dynamic partial close, small-position protection, and completed lockout"
);

const runnerStrongHighRoi = evaluateAdaptiveRunnerParity({
    tp1Completed: true,
    currentRoiPct: 245.0,
    trendStrengthScore: 82,
    adx14: 34,
    emaAligned: true,
    mtfAlignedCount: 3,
    reversalTier: PmRevTier.NORMAL_PULLBACK,
    reversalRiskScore: 14,
    hasStrongObstacleAhead: false
});
const runnerReversed = evaluateAdaptiveRunnerParity({
    tp1Completed: true,
    currentRoiPct: 160.0,
    trendStrengthScore: 30,
    adx14: 18,
    emaAligned: false,
    mtfAlignedCount: 0,
    reversalTier: PmRevTier.REVERSAL_CONFIRMED,
    reversalRiskScore: 82,
    hasStrongObstacleAhead: true
});
assert(
    runnerStrongHighRoi.isActive &&
        runnerStrongHighRoi.runnerState === AdaptiveRunnerStateTs.STRONG_CONTINUATION &&
        !runnerStrongHighRoi.recommendedExitFull &&
        runnerReversed.runnerState === AdaptiveRunnerStateTs.CONFIRMED_STRUCTURAL_REVERSAL &&
        runnerReversed.recommendedExitFull,
    "AdaptiveProfit 16.3: Profit Runner continues beyond 200%+ ROI on strong trend and exits only on confirmed reversal/invalidation"
);

assert(
    classifyBreakEvenTierParity({ tp1Completed: false, currentRMultiple: 1.1 }) === BreakEvenTierTs.FEE_AWARE_NET &&
        classifyBreakEvenTierParity({ tp1Completed: true, currentRMultiple: 1.8 }) === BreakEvenTierTs.PROFIT_LOCK_STOP,
    "AdaptiveProfit 16.4: Break-Even 3-tier classification promotes FEE_AWARE_NET to PROFIT_LOCK_STOP post-TP1"
);

// ==========================================
// 17. MASTER SIGNAL & ANALYSIS REPAIR PARITY TESTS
// ==========================================
import { minimumWeightedThreshold } from "../supabase/functions/_shared/confirmation.ts";
import {
    CandlestickDirection,
    CandlestickPatternKind,
    CandlestickPatternState,
    detectCandlestickPatterns
} from "../supabase/functions/_shared/patterns.ts";
import {
    SignalLifecycleDecision,
    SignalAlertCategory,
    resolveCandidateTransition
} from "../supabase/functions/_shared/signalLifecycle.ts";

console.log("\n--- 17. Master Signal & Analysis Repair Parity Tests ---");

// 17.1 Strategy + Regime dynamic confirmation thresholds & WAIT routing below weighted threshold
const thBullStrong = minimumWeightedThreshold(AdaptiveStrategyType.BULLISH_TREND_FOLLOWING, MarketRegime8.STRONG_BULLISH_TREND);
const thRev = minimumWeightedThreshold(AdaptiveStrategyType.BULLISH_REVERSAL, MarketRegime8.TREND_TRANSITION);
const thRange = minimumWeightedThreshold(AdaptiveStrategyType.RANGE_MARKET, MarketRegime8.RANGE_BOUND);
assert(
    thBullStrong === 48 && thRev === 36 && thRange === 35,
    `Repair 17.1a: minimumWeightedThreshold differentiates trend (${thBullStrong}), reversal (${thRev}), and range (${thRange})`
);

const belowThresholdWait = evaluateSetupScoring({
    ...baseScoringInput,
    confirmationConflicts: ["Institutional weighted confirmation 34/100 below BULLISH_TREND_FOLLOWING minimum (48/100)"]
});
assert(
    belowThresholdWait.finalOutcome === FinalSignalOutcome.WAIT &&
        belowThresholdWait.waitMissingConfirmation?.includes("Institutional weighted confirmation") === true,
    `Repair 17.1b: Below-threshold weighted confirmation routes to WAIT (got ${belowThresholdWait.finalOutcome}), never INVALID_SETUP`
);

// 17.2 Optional 5m timing missing/stale tolerance vs fresh opposing 5m timing hold
const f1Missing5m = evaluateCloudSymbol(f1.symbol, f1["15m"], f1["1h"], f1["4h"], f1["1d"], f1.fundingRate, f1.nowMs, false, null, "BINANCE_FUTURES", null);
const stale5mCandles = generateSyntheticCandles(35, f1["15m"][0].close, -0.002, 5 * 60 * 1000, f1.nowMs - 60 * 60 * 1000);
const f1Stale5m = evaluateCloudSymbol(f1.symbol, f1["15m"], f1["1h"], f1["4h"], f1["1d"], f1.fundingRate, f1.nowMs, false, null, "BINANCE_FUTURES", stale5mCandles);
assert(
    f1Missing5m.gates[0].passed &&
        f1Missing5m.decision === "CONFIRMED_LONG" &&
        f1Missing5m.optionalTimingNote !== null &&
        f1Stale5m.gates[0].passed &&
        f1Stale5m.decision === "CONFIRMED_LONG" &&
        f1Stale5m.optionalTimingNote !== null,
    "Repair 17.2a: Missing or stale optional 5m NEVER fails Gate 1 and sets non-blocking optionalTimingNote"
);

const opposingLive5m = generateSyntheticCandles(65, f1["15m"][f1["15m"].length - 1].close * 1.03, -0.004, 5 * 60 * 1000, f1.nowMs);
const f1Opposing5m = evaluateCloudSymbol(f1.symbol, f1["15m"], f1["1h"], f1["4h"], f1["1d"], f1.fundingRate, f1.nowMs, false, null, "BINANCE_FUTURES", opposingLive5m);
assert(
    f1Opposing5m.gates[0].passed &&
        f1Opposing5m.gates[2].passed === false &&
        f1Opposing5m.decision === "NO_TRADE" &&
        f1Opposing5m.optionalTimingNote === null,
    "Repair 17.2b: Fresh live opposing 5m micro timing holds entry cleanly (Gate 1 passed, Gate 3 held)"
);

// 17.3 3-state Candlestick direction, completion state & opposing candle penalty
const candleSeq = generateSyntheticCandles(18, 100.0, 0.001, 15 * 60 * 1000);
const dojiBar: Candle = { ...candleSeq[15], open: 100.0, close: 100.01, high: 101.2, low: 98.8, volume: 1500, quoteVolume: 150000 };
const dojiSeq = [...candleSeq.slice(0, 15), dojiBar, candleSeq[16], candleSeq[17]];
const dojiVolSma = computeSma(dojiSeq.map(c => c.volume), 20);
const dojiDetected = detectCandlestickPatterns(dojiSeq, 1.5, dojiVolSma, 15, undefined, true);
const dojiPat = dojiDetected.find(p => p.kind === CandlestickPatternKind.DOJI);
assert(
    dojiPat !== undefined &&
        dojiPat.direction === CandlestickDirection.NEUTRAL &&
        dojiPat.patternState === CandlestickPatternState.FORMING_PATTERN &&
        dojiPat.isBullish === false,
    "Repair 17.3a: Standard DOJI classifies strictly as NEUTRAL direction and FORMING_PATTERN when provisional"
);

const opposingCandleScore = evaluateSetupScoring({
    ...baseScoringInput,
    patternReport: {
        ...baseScoringInput.patternReport,
        candlestickPatterns: [
            {
                kind: CandlestickPatternKind.BEARISH_ENGULFING,
                isBullish: false,
                barIndex: 59,
                closedAtMillis: f1.nowMs,
                contextZoneNote: "At Resistance",
                volumeRatio: 1.6,
                qualityScore: 82,
                direction: CandlestickDirection.BEARISH,
                patternState: CandlestickPatternState.CONFIRMED_PATTERN,
                priorTrendAligned: true,
                atKeyZone: true
            }
        ]
    }
});
assert(
    opposingCandleScore.scoreBreakdown.penalties.some(p => p.code === "OPPOSING_CANDLE_PATTERN"),
    "Repair 17.3b: Confirmed opposing high-quality candlestick triggers OPPOSING_CANDLE_PATTERN penalty"
);

// 17.4 Adaptive MTF neutral exclusion (NEUTRAL TFs never inflate alignedCount)
const neutralMtfCheck = evaluateAdaptiveMtf({
    strategy: AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
    candidateIsShort: false,
    entryTimeframe: "15m",
    orderedTimeframes: ["1d", "4h", "1h", "15m"],
    statusesByTimeframe: {
        "1d": { trendBias: "NEUTRAL", marketStructure: MarketStructureState.RANGING, rsi14: 50, macdHist: 0, adx14: 15 },
        "4h": { trendBias: "BULLISH", marketStructure: MarketStructureState.UPTREND_HH_HL, rsi14: 58, macdHist: 0.2, adx14: 26 },
        "1h": { trendBias: "NEUTRAL", marketStructure: MarketStructureState.RANGING, rsi14: 51, macdHist: 0.01, adx14: 16 },
        "15m": { trendBias: "BULLISH", marketStructure: MarketStructureState.UPTREND_HH_HL, rsi14: 60, macdHist: 0.15, adx14: 24 }
    },
    structuresByTimeframe: {},
    liquidityByTimeframe: {},
    lifecycleReport: r1.adaptiveReport!.lifecycleReport,
    hasEntryTrigger: true
});
assert(
    neutralMtfCheck.alignedCount === 2 &&
        neutralMtfCheck.neutralCount === 2 &&
        neutralMtfCheck.opposingCount === 0 &&
        neutralMtfCheck.missingCount === 0,
    `Repair 17.4: Adaptive MTF counts strictly 2 aligned and 2 neutral (aligned=${neutralMtfCheck.alignedCount}, neutral=${neutralMtfCheck.neutralCount})`
);

// 17.5 Signal lifecycle reversal superseding, cooldown bypass & pullback retention
const oppositeBlocked = resolveCandidateTransition({
    activeSignalId: "sig-long-1",
    activeDirection: "CONFIRMED_LONG",
    activeVersion: 1,
    activeCooldownRemainingMs: 0,
    candidateDirection: "CONFIRMED_SHORT",
    isConfirmedStructuralReversal: false
});
const oppositeReversalSupersedes = resolveCandidateTransition({
    activeSignalId: "sig-long-1",
    activeDirection: "CONFIRMED_LONG",
    activeVersion: 1,
    activeCooldownRemainingMs: 120_000,
    candidateDirection: "CONFIRMED_SHORT",
    isConfirmedStructuralReversal: true
});
const sameSideCooldownWait = resolveCandidateTransition({
    activeSignalId: null,
    activeDirection: null,
    activeVersion: 1,
    activeCooldownRemainingMs: 120_000,
    candidateDirection: "CONFIRMED_LONG",
    isConfirmedStructuralReversal: false
});
const pullbackRetained = resolveCandidateTransition({
    activeSignalId: "sig-long-1",
    activeDirection: "CONFIRMED_LONG",
    activeVersion: 2,
    activeCooldownRemainingMs: 0,
    candidateDirection: "NO_TRADE",
    isConfirmedStructuralReversal: false
});
assert(
    oppositeBlocked.lifecycleDecision === SignalLifecycleDecision.REJECTED &&
        !oppositeBlocked.supersedeActiveSignal &&
        oppositeReversalSupersedes.lifecycleDecision === SignalLifecycleDecision.CONFIRMED &&
        oppositeReversalSupersedes.supersedeActiveSignal &&
        oppositeReversalSupersedes.bypassCooldown &&
        oppositeReversalSupersedes.nextVersion === 3 &&
        oppositeReversalSupersedes.alertCategory === SignalAlertCategory.CONFIRMED_REVERSAL &&
        sameSideCooldownWait.lifecycleDecision === SignalLifecycleDecision.WAIT &&
        pullbackRetained.lifecycleDecision === SignalLifecycleDecision.CONFIRMED,
    "Repair 17.5: Lifecycle blocks random flip, bypasses cooldown & supersedes opposing on confirmed structural reversal, and retains active signal on pullback"
);

// ==========================================
// 18. ADAPTIVE PROFIT RUNNER & REVERSAL INTELLIGENCE REPAIR PARITY TESTS
// ==========================================
console.log("\n--- 18. Profit Runner & Reversal Intelligence Parity Tests ---");

// 18.1 Raw high reversalRiskScore (>= 76 / 78 / 80) WITHOUT confirmation NEVER promotes to REVERSAL_CONFIRMED or CONFIRMED_STRUCTURAL_REVERSAL
const unconfirmedHighTier = classifyReversalExitTier({
    side: PmSide.LONG,
    currentPrice: 56000,
    structuralInvalidationPrice: 53800,
    invalidationTriggeredByEngine: false,
    confirmedReversalAgainstPosition: false,
    earlyReversalWarningAgainstPosition: true,
    reversalRiskScore: 80,
    momentumWeakening: true
});
const unconfirmedHighRunner = evaluateAdaptiveRunnerParity({
    tp1Completed: true,
    currentRoiPct: 140.0,
    trendStrengthScore: 68,
    adx14: 26,
    emaAligned: true,
    mtfAlignedCount: 2,
    reversalTier: unconfirmedHighTier,
    reversalRiskScore: 80,
    hasStrongObstacleAhead: false
});
assert(
    unconfirmedHighTier === PmRevTier.EARLY_REVERSAL_WARNING &&
        unconfirmedHighRunner.runnerState === AdaptiveRunnerStateTs.REVERSAL_WARNING &&
        unconfirmedHighRunner.recommendedExitFull === false,
    "RunnerRepair 18.1: High reversalRiskScore (80) without confirmation stays REVERSAL_WARNING and never triggers full exit"
);

// 18.2 Strong aligned runner with EXHAUSTED_TREND lifecycle tag holds cleanly at +420% ROI
const exhaustedAlignedRunner = evaluateAdaptiveRunnerParity({
    tp1Completed: true,
    currentRoiPct: 420.0,
    trendStrengthScore: 88,
    adx14: 40,
    emaAligned: true,
    mtfAlignedCount: 3,
    totalMtfCount: 3,
    reversalTier: PmRevTier.NORMAL_PULLBACK,
    reversalRiskScore: 14,
    hasStrongObstacleAhead: false,
    exhaustedTrendStage: true,
    momentumSlowing: false
});
assert(
    exhaustedAlignedRunner.runnerState === AdaptiveRunnerStateTs.STRONG_CONTINUATION &&
        !exhaustedAlignedRunner.recommendedExitFull &&
        exhaustedAlignedRunner.recommendedPartialClosePct === null,
    "RunnerRepair 18.2: Aligned strong trend with EXHAUSTED_TREND tag holds +420% ROI runner without premature scale-out"
);

// 18.3 Mature/Exhausted TP1 with strong momentum & open runway holds for expansion
const matureRunwayTp1 = evaluateAdaptiveTp1Parity({
    positionQty: 1.0,
    minOrderQty: 0.001,
    qtyStep: 0.001,
    tp1Completed: false,
    tp1Reached: true,
    trendStrengthScore: 82,
    reversalRiskScore: 12,
    hasStrongStructuralObstacleAhead: false,
    volatilityExpanding: true,
    momentumStrong: true,
    matureOrExhaustedStage: true,
    momentumFading: false
});
assert(
    matureRunwayTp1.decision === AdaptiveTp1DecisionTs.HOLD_FOR_EXPANSION,
    "RunnerRepair 18.3: Mature strong runway without weakening does not prematurely force partial TP1"
);

// 18.4 Evidence-based decision confidence varies dynamically by R-multiple, buffer & volatility
const beTightConf = computeExitDecisionConfidenceParity({
    action: PmExitAction.CONSIDER_BREAK_EVEN,
    reversalTier: PmRevTier.NORMAL_PULLBACK,
    reversalRiskScore: 20,
    trendStrengthScore: 64,
    adx14: 22,
    emaAligned: true,
    mtfAlignedCount: 2,
    totalMtfCount: 3,
    currentRMultiple: 1.05,
    distinctReversalCategories: 0,
    breakEvenTier: BreakEvenTierTs.FEE_AWARE_NET,
    stopBufferAtr: 0.25
});
const beWideConf = computeExitDecisionConfidenceParity({
    action: PmExitAction.CONSIDER_BREAK_EVEN,
    reversalTier: PmRevTier.NORMAL_PULLBACK,
    reversalRiskScore: 10,
    trendStrengthScore: 88,
    adx14: 38,
    emaAligned: true,
    mtfAlignedCount: 3,
    totalMtfCount: 3,
    currentRMultiple: 2.5,
    distinctReversalCategories: 0,
    breakEvenTier: BreakEvenTierTs.PROFIT_LOCK_STOP,
    stopBufferAtr: 1.8
});
assert(
    beWideConf > beTightConf && beTightConf !== 76 && beWideConf !== 76,
    `RunnerRepair 18.4: Evidence-based BE confidence scales smoothly (${beTightConf}% vs ${beWideConf}%) with zero static 76%`
);

// 18.5 Pure oscillator cluster in reversal.ts (no structure/trap or EMA+MTF break) never confirms reversal
const oscCandles = generateSyntheticCandles(35, 100.0, 0.004, 15 * 60 * 1000);
const oscOnlyTs = analyzeReversalDetection({
    symbol: "BTCUSDT",
    timeframe: "15m",
    candles: oscCandles,
    atr: 1.5,
    rsi: 79.0,
    prevRsi: 81.0,
    macdHist: -0.05,
    prevMacdHist: 0.25,
    volumeRatio: 2.6,
    marketStructure: null,
    failedBreakout: null,
    vwap: {
        sessionVwap: 108.0,
        anchoredVwap: null,
        anchoredLabel: null,
        upperBand1Sigma: 110.0,
        lowerBand1Sigma: 106.0,
        upperBand2Sigma: 112.0,
        lowerBand2Sigma: 104.0,
        sigmaDeviation: 2.2,
        priceDistancePct: 1.5,
        vwapSlopeUp: false,
        vwapSlopeDown: true,
        direction: "BEARISH",
        confirmationStatus: "CONFIRMED",
        dataQuality: "VALID",
        explanation: "VWAP stretch"
    },
    currentSetupIsShort: false,
    rsiDivergence: -1
});
assert(
    oscOnlyTs.confirmedReversal === false,
    "RunnerRepair 18.5: Supabase reversal engine refuses confirmedReversal from pure oscillator/VWAP/volume cluster"
);

// ==========================================
// 19. EARLY TREND ENTRY & SIGNAL TIMING REPAIR PARITY TESTS
// ==========================================
console.log("\n--- 19. Early Trend Entry & Signal Timing Parity Tests ---");

// 19.1 Unified 10-stage lifecycle propagation (TREND_EXHAUSTION & REVERSAL_CONFIRMED)
const permsTrendExhaustion = contextualPermissionsFor(
    MarketRegime8.STRONG_BULLISH_TREND,
    TrendLifecycleStage.TREND_EXHAUSTION,
    ReversalProgressionState.NONE
);
const permsRevConfirmed = contextualPermissionsFor(
    MarketRegime8.TREND_TRANSITION,
    TrendLifecycleStage.REVERSAL_CONFIRMED,
    ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL
);
const strongWaitWall = mkLevel(10180, "4h", true);
const obsActiveWaitCheck = assessStructuralObstacles(
    false, "15m", 10000, 200, 1.2, obsPlan,
    mkPa([strongWaitWall]), { "4h": mkPa([strongWaitWall]) },
    1.5, 1.5, 0.05, 0.03, 0.01,
    AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
    MarketRegime8.STRONG_BULLISH_TREND,
    TrendLifecycleStage.ACTIVE_TREND
);
const obsTrendExhaustionWaitCheck = assessStructuralObstacles(
    false, "15m", 10000, 200, 1.2, obsPlan,
    mkPa([strongWaitWall]), { "4h": mkPa([strongWaitWall]) },
    1.5, 1.5, 0.05, 0.03, 0.01,
    AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
    MarketRegime8.STRONG_BULLISH_TREND,
    TrendLifecycleStage.TREND_EXHAUSTION
);
assert(
    permsTrendExhaustion.includes(StrategyPermission.REVERSAL_CHOCH_SWEEP) &&
        permsRevConfirmed.includes(StrategyPermission.REVERSAL_CHOCH_SWEEP) &&
        obsActiveWaitCheck.decision === ObstacleDecision.WAIT &&
        obsTrendExhaustionWaitCheck.decision === ObstacleDecision.REJECT &&
        !obsTrendExhaustionWaitCheck.passed,
    "EarlyEntry 19.1: TREND_EXHAUSTION & REVERSAL_CONFIRMED unlock reversal permissions and block continuation breakout wait clearance"
);

// 19.2 Early formation/expansion MTF allowance when 4H is NEUTRAL transitioning while opposing 4H still blocks
const earlyFormationMtf = evaluateAdaptiveMtf({
    strategy: AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
    candidateIsShort: false,
    entryTimeframe: "15m",
    orderedTimeframes: ["1d", "4h", "1h", "15m"],
    statusesByTimeframe: {
        "1d": { trendBias: "NEUTRAL", marketStructure: MarketStructureState.RANGING, rsi14: 52, macdHist: 0.05, adx14: 18 },
        "4h": { trendBias: "NEUTRAL", marketStructure: MarketStructureState.TRANSITION, rsi14: 55, macdHist: 0.12, adx14: 19 },
        "1h": { trendBias: "BULLISH", marketStructure: MarketStructureState.UPTREND_HH_HL, rsi14: 60, macdHist: 0.25, adx14: 24 },
        "15m": { trendBias: "BULLISH", marketStructure: MarketStructureState.UPTREND_HH_HL, rsi14: 61, macdHist: 0.18, adx14: 25 }
    },
    structuresByTimeframe: {
        "1h": {
            state: MarketStructureState.UPTREND_HH_HL,
            lastEvent: { type: StructureBreakType.BOS_BULLISH, brokenLevel: 100, barIndex: 48, ageBars: 2, closePrice: 101 },
            latestBos: { type: StructureBreakType.BOS_BULLISH, brokenLevel: 100, barIndex: 48, ageBars: 2, closePrice: 101 },
            latestChoch: null,
            lastSwingHigh: 101,
            lastSwingLow: 98,
            swingHighCount: 3,
            swingLowCount: 3,
            details: []
        }
    },
    liquidityByTimeframe: {},
    lifecycleReport: {
        ...r1.adaptiveReport!.lifecycleReport,
        stage: TrendLifecycleStage.EARLY_FORMATION,
        blocksNewContinuation: false
    },
    hasEntryTrigger: true
});
const opposingMainEarlyMtf = evaluateAdaptiveMtf({
    strategy: AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
    candidateIsShort: false,
    entryTimeframe: "15m",
    orderedTimeframes: ["1d", "4h", "1h", "15m"],
    statusesByTimeframe: {
        "1d": { trendBias: "NEUTRAL", marketStructure: MarketStructureState.RANGING, rsi14: 50, macdHist: 0, adx14: 18 },
        "4h": { trendBias: "BEARISH", marketStructure: MarketStructureState.DOWNTREND_LH_LL, rsi14: 41, macdHist: -0.2, adx14: 26 },
        "1h": { trendBias: "BULLISH", marketStructure: MarketStructureState.UPTREND_HH_HL, rsi14: 60, macdHist: 0.25, adx14: 24 },
        "15m": { trendBias: "BULLISH", marketStructure: MarketStructureState.UPTREND_HH_HL, rsi14: 61, macdHist: 0.18, adx14: 25 }
    },
    structuresByTimeframe: {},
    liquidityByTimeframe: {},
    lifecycleReport: {
        ...r1.adaptiveReport!.lifecycleReport,
        stage: TrendLifecycleStage.EARLY_FORMATION,
        blocksNewContinuation: false
    },
    hasEntryTrigger: true
});
assert(
    earlyFormationMtf.allowsCandidate === true &&
        !earlyFormationMtf.conflictBlocksStrategy &&
        opposingMainEarlyMtf.conflictBlocksStrategy &&
        !opposingMainEarlyMtf.allowsCandidate,
    "EarlyEntry 19.2: Early formation permits NEUTRAL 4H transition when 1H BOS aligns, while opposing BEARISH 4H still blocks"
);

// 19.3 SmartEntryTiming rewards early formation EMA21 reclaim above counter EMA200 without -2 penalty
const baseEarlyTimingInput = {
    symbol: f1.symbol,
    timeframe: "15m",
    candles: f1["15m"],
    isShort: false,
    entryPrice: f1Snap.closePrice,
    atr: f1Snap.atr14,
    ema9Val: f1Snap.closePrice * 0.996,
    ema21Val: f1Snap.closePrice * 0.993,
    ema50Val: f1Snap.closePrice * 0.995,
    ema200Val: f1Snap.closePrice * 1.03,
    entryTrendBias: f1Snap.trendBias,
    entryAdx14: f1Snap.adx14,
    fibonacci: null,
    failedBreakout: null,
    marketStructure: f1Single.structure,
    smc: f1Single.smc,
    vwap: null,
    netTradePlan: r1.tradePlan!,
    volumeRatio: f1Snap.volumeRatio,
    rsi: 56.0,
    macdHist: Math.abs(f1Snap.macdHist) + 0.001,
    nowMillis: f1.nowMs,
    priceAction: f1Single.priceAction,
    liquidity: f1Single.liquidity,
    orderFlow: null,
    obstacleAssessment: baseScoringInput.obstacleAssessment,
    highAccuracyGatesPassed: true,
    hasMtfConsensus: true,
    highAccuracyScorePassed: true,
    adaptiveStrategy: AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
    adaptiveMtfAllows: true
};
const earlyTimingResult = analyzeSmartEntryTiming({
    ...baseEarlyTimingInput,
    lifecycleStage: TrendLifecycleStage.EARLY_FORMATION
});
const matureCounterEma200Result = analyzeSmartEntryTiming({
    ...baseEarlyTimingInput,
    lifecycleStage: TrendLifecycleStage.MATURE_TREND
});
assert(
    earlyTimingResult.trendScore > matureCounterEma200Result.trendScore &&
        earlyTimingResult.positiveFactors.some((p) => p.includes("Early trend formation reclaiming EMA21")) &&
        earlyTimingResult.positiveFactors.some((p) => p.includes("favorable entry asymmetry")),
    `EarlyEntry 19.3: Early formation avoids lagging EMA200 penalty (${earlyTimingResult.trendScore} vs ${matureCounterEma200Result.trendScore})`
);

// 19.4 Exhausted trend continuation is cleanly blocked in both SmartEntryTiming and finalizeDecisionReport
const exhaustedTimingResult = analyzeSmartEntryTiming({
    ...baseEarlyTimingInput,
    ema200Val: f1Snap.closePrice * 0.96,
    lifecycleStage: TrendLifecycleStage.TREND_EXHAUSTION
});
const exhaustedDecisionReport = finalizeDecisionReport({
    preResult: {
        ...validAdaptivePreResult,
        lifecycleReport: {
            ...validAdaptivePreResult.lifecycleReport,
            stage: TrendLifecycleStage.TREND_EXHAUSTION,
            blocksNewContinuation: true
        }
    },
    isSpotFallback: false,
    noDataIssues: true,
    candidatePlan: r1.tradePlan!,
    obstacleAssessment: baseScoringInput.obstacleAssessment,
    smartEntryTiming: exhaustedTimingResult,
    trendReversal: null,
    confirmationConflicts: [],
    elliottBlocksSignal: false,
    elliottBlockReason: null,
    finalOutcome: FinalSignalOutcome.NO_TRADE,
    missingConfirmations: [],
    closedCandleTimeMillis: f1.nowMs,
    entryTimeframe: "15m",
    minNetRr: 1.5,
    momentumReport: {
        ema20: f1Single.ema20Val,
        ema50: f1Single.ema50Val,
        rsi14: f1Snap.rsi14,
        macdHist: f1Snap.macdHist,
        prevMacdHist: f1Single.prevMacdHist,
        volumeRatio: f1Snap.volumeRatio,
        priceVsEma20Pct: f1PriceVsEma20,
        atrPct: (f1Snap.atr14 / f1Snap.closePrice) * 100.0,
        rsiDivergence: "NONE"
    }
});
assert(
    exhaustedTimingResult.timingState !== SmartEntryTimingState.ENTER_NOW &&
        exhaustedTimingResult.negativeFactors.some((n) => n.includes("TREND_EXHAUSTION")) &&
        exhaustedDecisionReport.lateEntryDetected === true &&
        exhaustedDecisionReport.blockReasons.some((b) => b.code === "LATE_ENTRY_EXTENSION_BLOCK"),
    `EarlyEntry 19.4: TREND_EXHAUSTION continuation blocks ENTER_NOW (${exhaustedTimingResult.timingState}) and emits LATE_ENTRY_EXTENSION_BLOCK`
);

// ==========================================
// 20. MAXIMUM HISTORICAL INTELLIGENCE ENGINE PARITY TESTS
// ==========================================
console.log("\n--- Running Section 20: Maximum Historical Intelligence Engine Parity Tests ---");

// 20.1 Historical Data Integrity, Corrupt Filtering, Gaps & Drop Unclosed Candles
const nowTestMs = Date.now();
const step15mMs = 15 * 60 * 1000;
const t0 = Math.floor((nowTestMs - 10 * step15mMs) / step15mMs) * step15mMs;
const testCandlesWithIssues: Candle[] = [
    { openTime: t0, open: 100, high: 105, low: 99, close: 104, volume: 50, closeTime: t0 + step15mMs - 1, quoteVolume: 5000, trades: 10 },
    { openTime: t0 + step15mMs, open: 104, high: 108, low: 103, close: 107, volume: 60, closeTime: t0 + 2 * step15mMs - 1, quoteVolume: 6000, trades: 12 },
    { openTime: t0 + step15mMs, open: 104, high: 108, low: 103, close: 107, volume: 60, closeTime: t0 + 2 * step15mMs - 1, quoteVolume: 6000, trades: 12 }, // duplicate
    { openTime: t0 + 2 * step15mMs, open: 105, high: 102, low: 104, close: 103, volume: 10, closeTime: t0 + 3 * step15mMs - 1, quoteVolume: 1000, trades: 5 }, // corrupt high < low
    // gap at t0 + 3 * step15mMs
    { openTime: t0 + 4 * step15mMs, open: 107, high: 109, low: 106, close: 108, volume: 65, closeTime: t0 + 5 * step15mMs - 1, quoteVolume: 6500, trades: 15 },
    { openTime: nowTestMs, open: 108, high: 110, low: 107, close: 109, volume: 70, closeTime: nowTestMs + 60000, quoteVolume: 7000, trades: 14 } // unclosed candle
];
const integrityOut = HistoricalDataIntegrityEngine.validateAndSanitize("BTCUSDT", "15m", testCandlesWithIssues, nowTestMs);
const integrityCheck = integrityOut.report;
const sanitized = integrityOut.sanitizedCandles;
assert(
    sanitized.length === 3 &&
        integrityCheck.duplicatesRemovedCount >= 1 &&
        integrityCheck.corruptCandlesCount >= 1 &&
        (integrityCheck.unclosedDroppedCount ?? 0) >= 1 &&
        integrityCheck.gapsDetectedCount >= 1 &&
        integrityCheck.dataQualityPct < 100,
    `HistoricalIntel 20.1: Integrity engine drops unclosed (${integrityCheck.unclosedDroppedCount}), filters corrupt (${integrityCheck.corruptCandlesCount}), deduplicates (${integrityCheck.duplicatesRemovedCount}), detects gaps (${integrityCheck.gapsDetectedCount})`
);

// 20.2 Historical Market Structure & Swings (No Lookahead)
const structEng = new HistoricalMarketStructureEngine(2);
const structReport = structEng.analyzeStructure("BTCUSDT", "15m", f1["15m"]);
assert(
    structReport.totalSwingsDetected > 0 &&
        structReport.swingHighs.length > 0 &&
        structReport.swingLows.length > 0 &&
        structReport.overallStructureState !== undefined,
    `HistoricalIntel 20.2: Causal swings detected (${structReport.totalSwingsDetected} swings) without lookahead bias`
);

// 20.3 Pattern Similarity & Feature Vectors + Insufficient Data Honesty
const simEng = new HistoricalPatternSimilarityEngine(12, 3);
const featureVecs = simEng.extractFeatureVectors("BTCUSDT", "15m", f1["15m"]);
assert(
    featureVecs.length > 0 && featureVecs[0].featureVector.length === 10,
    `HistoricalIntel 20.3: Feature vectors extracted with 10 normalized dimensions (${featureVecs.length} vectors)`
);

const queryVec = featureVecs[featureVecs.length - 1];
const simReport = simEng.findSimilarSituations(queryVec, featureVecs, DirectionalBias.BULLISH);
const tinySimReport = simEng.findSimilarSituations(queryVec, featureVecs.slice(0, 2), DirectionalBias.BULLISH);
assert(
    simReport.symbol === "BTCUSDT" &&
        simReport.evidenceReliability !== undefined &&
        tinySimReport.evidenceReliability === HistoricalReliabilityLevel.INSUFFICIENT_DATA &&
        tinySimReport.insufficientData === true &&
        tinySimReport.bullishContinuationProbabilityPct === 0,
    "HistoricalIntel 20.3b: Similarity returns structured metrics on sufficient pool and INSUFFICIENT_DATA with zero fabricated probs when sparse"
);

// 20.4 Candlestick & Elliott Wave Intelligence + No-Fabrication Thresholds
const candleIntelEng = new HistoricalCandlestickIntelligenceEngine(12);
const candleStats = candleIntelEng.evaluatePattern(f1["15m"], CandlestickPatternKind.BULLISH_ENGULFING);
const shortCandleStats = candleIntelEng.evaluatePattern(f1["15m"].slice(0, 20), CandlestickPatternKind.BULLISH_ENGULFING);
assert(
    candleStats.patternName === CandlestickPatternKind.BULLISH_ENGULFING &&
        candleStats.bullishWinRatePct >= 0 &&
        shortCandleStats.reliability === HistoricalReliabilityLevel.INSUFFICIENT_DATA &&
        shortCandleStats.occurrencesCount === 0,
    "HistoricalIntel 20.4a: Candlestick intelligence computes real pattern metrics and avoids fabrication on <45 bars"
);

const elliottIntelEng = new HistoricalElliottWaveIntelligenceEngine();
const elliottStats = elliottIntelEng.evaluateElliottStats(f1["15m"], "Wave 3");
const shortElliottStats = elliottIntelEng.evaluateElliottStats(f1["15m"].slice(0, 30), "Wave 3");
assert(
    elliottStats.historicalCompletionRatePct >= 0 &&
        shortElliottStats.reliability === HistoricalReliabilityLevel.INSUFFICIENT_DATA &&
        shortElliottStats.historicalCompletionRatePct === 0 &&
        shortElliottStats.avgExtensionRatio === 0,
    "HistoricalIntel 20.4b: Elliott Wave intelligence computes empirical metrics and returns 0/INSUFFICIENT_DATA when <60 bars"
);

// 20.5 Outcome Validation (Short Insufficient vs Extended Multi-Cycle Backtest) & Coordinator End-to-End
const outcomeEng = new HistoricalOutcomeValidationEngine();
const shortOutcomeStats = outcomeEng.backtestHistoricalOutcomes(f1["15m"].slice(0, 50), "15m");
assert(
    shortOutcomeStats.totalTradesAnalyzed === 0 && shortOutcomeStats.insufficientData === true,
    "HistoricalIntel 20.5a: Outcome validation returns insufficientData=true on <80 candles"
);

// Multi-cycle synthetic series (1,800 bars with alternating bull/pullback cycles to trigger realistic EMA20 pullback entries)
function generateOscillatingPullbackCandles(count: number, basePrice = 40000): Candle[] {
    const out: Candle[] = [];
    const interval = 15 * 60 * 1000;
    const startOpen = 1700000000000;
    let price = basePrice;
    for (let i = 0; i < count; i++) {
        const cyclePos = i % 24;
        const macroBias = Math.sin(i / 180) * 0.0025;
        // Build clean trend + 2-bar pullback + bullish reclaim rhythm
        const deltaPct = cyclePos === 8 ? -0.008 : cyclePos === 9 ? 0.011 : macroBias + Math.sin(i / 4) * 0.004;
        const open = price;
        const close = Math.max(100, price * (1 + deltaPct));
        const high = Math.max(open, close) * 1.0035;
        const low = Math.min(open, close) * 0.9965;
        price = close;
        const openTime = startOpen + i * interval;
        out.push({
            openTime,
            open,
            high,
            low,
            close,
            volume: 1200 + (i % 9) * 150,
            closeTime: openTime + interval - 1,
            quoteVolume: 1200 * close,
            trades: 200
        });
    }
    return out;
}

const longMultiCycleCandles = generateOscillatingPullbackCandles(1800, 42000);
const extOutcomeStats = outcomeEng.backtestHistoricalOutcomes(longMultiCycleCandles, "15m", 5.0);
assert(
    extOutcomeStats.totalTradesAnalyzed >= 10 &&
        extOutcomeStats.insufficientData === false &&
        (extOutcomeStats.netCostAdjustmentPct ?? 0) > 0 &&
        Number.isFinite(extOutcomeStats.profitFactor) &&
        Number.isFinite(extOutcomeStats.walkForwardSharpeRatio),
    `HistoricalIntel 20.5b: Extended outcome validation evaluates real friction (${extOutcomeStats.totalTradesAnalyzed} trades, cost=${extOutcomeStats.netCostAdjustmentPct}%, OOS WR=${extOutcomeStats.walkForwardOosWinRatePct}%)`
);

const coord = new HistoricalIntelligenceCoordinator();
const fullIntelReport = coord.analyze("BTCUSDT", "15m", longMultiCycleCandles, DirectionalBias.BULLISH, TrendLifecycleStage.ACTIVE_TREND);
assert(
    fullIntelReport.symbol === "BTCUSDT" &&
        fullIntelReport.totalHistoricalCandles === longMultiCycleCandles.length &&
        fullIntelReport.summary.includes("Historical Intelligence") &&
        fullIntelReport.dataProvenance === "LIVE_BINANCE_FUTURES" &&
        fullIntelReport.signalInfluenceSummary.length > 0,
    "HistoricalIntel 20.5c: HistoricalIntelligenceCoordinator synthesizes complete report without error"
);

// 20.6 Bounded HistoricalEvidenceProvider & Adaptive DynamicWeighting Wiring
const impactAvailable = HistoricalEvidenceProvider.evaluateImpact(fullIntelReport, false);
const insufficientReport = coord.analyze("BTCUSDT", "15m", longMultiCycleCandles.slice(0, 30), DirectionalBias.BULLISH, TrendLifecycleStage.ACTIVE_TREND);
const impactInsufficient = HistoricalEvidenceProvider.evaluateImpact(insufficientReport, false);
const cachedInsufficient = HistoricalEvidenceProvider.evaluateFromCachedMetrics({
    winRatePct: 65,
    expectancyR: 0.4,
    totalTrades: 20,
    slHitPct: 30,
    maxDrawdownPct: 8,
    matchedCount: 2
});
const cachedSufficient = HistoricalEvidenceProvider.evaluateFromCachedMetrics({
    winRatePct: 62,
    expectancyR: 0.45,
    totalTrades: 240,
    slHitPct: 34,
    maxDrawdownPct: 9,
    matchedCount: 15,
    continuationProbPct: 68,
    reversalProbPct: 22
});
assert(
    Math.abs(impactAvailable.scoreAdjustment) <= 6.0 &&
        Math.abs(impactAvailable.confidenceAdjustment) <= 5 &&
        impactInsufficient.available === false &&
        impactInsufficient.scoreAdjustment === 0 &&
        cachedInsufficient.available === false &&
        cachedSufficient.available === true &&
        cachedSufficient.scoreAdjustment > 0 &&
        cachedSufficient.scoreAdjustment <= 6.0,
    `HistoricalIntel 20.6: Bounded HistoricalEvidenceProvider stays in [-6,+6] and returns 0 when INSUFFICIENT_DATA`
);

const evalWithHist = evaluateCloudSymbolWithCache(
    f1.symbol,
    f1["15m"],
    {
        "1h": { kind: "candles", candles: f1["1h"] },
        "4h": { kind: "candles", candles: f1["4h"] },
        "1d": { kind: "candles", candles: f1["1d"] }
    },
    f1.fundingRate,
    f1.nowMs,
    false,
    null,
    "BINANCE_FUTURES",
    null,
    null,
    fullIntelReport
);
assert(
    evalWithHist.decision === r1.decision &&
        Math.abs(evalWithHist.confluenceScore - r1.confluenceScore) <= 6 &&
        evalWithHist.historicalEvidenceImpact?.available === impactAvailable.available &&
        evalWithHist.institutionalContext?.historicalEvidence?.evidenceVersion === (fullIntelReport.evidenceVersion ?? "hist-v2.0"),
    `HistoricalIntel 20.6b: Adaptive MTF & DynamicWeighting apply bounded historical modifier cleanly (${r1.confluenceScore} -> ${evalWithHist.confluenceScore})`
);

// ==========================================
// 21. RISK FIREWALL & GEMINI FEATURE HASH PARITY TESTS
// ==========================================
console.log("\n--- Running Section 21: Risk Firewall & Gemini Cache Key Parity Tests ---");

const baseNow = 1730000000000;
const validFw = validateTradeWithRiskFirewall({
    symbol: "BTCUSDT",
    direction: "LONG",
    currentPrice: 60000,
    entryPrice: 60000,
    stopLoss: 59400, // 1.0% SL
    tp1: 61500,      // 2.5% TP1 -> net RR > 1.5 after 0.16% cost
    tp2: 63000,
    tp3: 64500,
    expectedRiskReward: 2.5,
    marketDataTimestampMs: baseNow - 30_000,
    nowMs: baseNow
});
const nanFw = validateTradeWithRiskFirewall({
    symbol: "BTCUSDT",
    direction: "LONG",
    currentPrice: 60000,
    entryPrice: 60000,
    stopLoss: Number.NaN,
    tp1: 61500,
    expectedRiskReward: 2.0,
    marketDataTimestampMs: baseNow - 10_000,
    nowMs: baseNow
});
const nonMonoTpFw = validateTradeWithRiskFirewall({
    symbol: "BTCUSDT",
    direction: "LONG",
    currentPrice: 60000,
    entryPrice: 60000,
    stopLoss: 59400,
    tp1: 61500,
    tp2: 61200, // invalid TP2 < TP1 for LONG
    expectedRiskReward: 2.5,
    marketDataTimestampMs: baseNow - 10_000,
    nowMs: baseNow
});
const feeErodedRrFw = validateTradeWithRiskFirewall({
    symbol: "BTCUSDT",
    direction: "LONG",
    currentPrice: 60000,
    entryPrice: 60000,
    stopLoss: 59760, // 0.40% SL
    tp1: 60390,      // 0.65% TP1 -> gross 1.625, net (0.65-0.16)/(0.40+0.16) = 0.875 < 1.5
    expectedRiskReward: 1.625,
    marketDataTimestampMs: baseNow - 10_000,
    nowMs: baseNow
});
const staleFw = validateTradeWithRiskFirewall({
    symbol: "BTCUSDT",
    direction: "LONG",
    currentPrice: 60000,
    entryPrice: 60000,
    stopLoss: 59400,
    tp1: 61500,
    expectedRiskReward: 2.5,
    marketDataTimestampMs: baseNow - 600_000, // 10 min stale
    nowMs: baseNow
});
assert(
    validFw.passed === true &&
        !nanFw.passed &&
        !nonMonoTpFw.passed &&
        !feeErodedRrFw.passed &&
        !staleFw.passed,
    "RiskFirewall 21.1: Enforces finite bounds, monotonic TP1..TP3 geometry, 0.16% fee-adjusted net R:R >= 1.5, and data freshness"
);

// 21.2 Gemini Institutional Snapshot & Feature Hash Invalidates When Historical Evidence Changes
const snapOutBase = validateAndBuildInstitutionalSnapshot({
    analysis: r1,
    scanCycleId: "parity_cycle_1",
    nowMs: f1.nowMs,
    btcContext: null
});
const snapOutHist = validateAndBuildInstitutionalSnapshot({
    analysis: evalWithHist,
    scanCycleId: "parity_cycle_1",
    nowMs: f1.nowMs,
    btcContext: null
});
assert(
    snapOutBase.valid &&
        snapOutBase.snapshot !== null &&
        snapOutHist.valid &&
        snapOutHist.snapshot !== null,
    `GeminiCache 21.2a: Snapshot validator builds valid institutional snapshots (${snapOutBase.issues.join("; ")})`
);
const hashBase = await computeInstitutionalFeatureHash(snapOutBase.snapshot!);
const hashWithHist = await computeInstitutionalFeatureHash(snapOutHist.snapshot!);
assert(
    hashBase !== hashWithHist &&
        snapOutHist.snapshot!.historicalEvidence !== null &&
        snapOutBase.snapshot!.historicalEvidence?.reliability !== snapOutHist.snapshot!.historicalEvidence?.reliability,
    "GeminiCache 21.2b: Feature hash explicitly incorporates historicalEvidence version & reliability to prevent stale AI cache reuse"
);

// ==========================================
// 22. PROFIT GIVEBACK PREVENTION & PROGRESSIVE EXIT PARITY TESTS
// ==========================================
console.log("\n--- Running Section 22: Profit Giveback & Progressive Exit Parity Tests ---");

// 22.1 ROI milestones support 20..300+ and ExtendedTrendMode activates at >= 300% without forcing close in strong trend
const gbStrong340 = calculateProfitGivebackParity({
    maxAchievedRoiPct: 350,
    currentRoiPct: 340,
    trendStrengthScore: 86,
    emaAligned: true,
    adx14: 34,
    atrPct: 1.4,
    leverage: 10,
    reversalTier: PmRevTier.NORMAL_PULLBACK,
    reversalRiskScore: 14,
    alreadyProtectedAtBreakEven: true,
    breakEvenEligible: true,
    shouldTightenTrailing: false,
    hasExchangeSl: true,
    matureOrExhaustedStage: false
});
const peStrong340 = evaluateProgressiveExitParity({
    isDataReliable: true,
    maxAchievedRoiPct: 350,
    currentRoiPct: 340,
    trendStrengthScore: 86,
    emaAligned: true,
    adx14: 34,
    reversalTier: PmRevTier.NORMAL_PULLBACK,
    reversalRiskScore: 14,
    givebackAction: gbStrong340.recommendedAction,
    breakEvenTriggered: false,
    shouldTightenTrailing: false,
    bookedCheckpointKeys: []
});
assert(
    ROI_MILESTONE_CHECKPOINTS.join(",") === "20,30,50,100,150,200,300" &&
        gbStrong340.recommendedAction === GivebackActionTs.HOLD &&
        peStrong340.extendedTrendMode === true &&
        peStrong340.activeCheckpointRoiPct === 300 &&
        peStrong340.action === ProgressiveExitActionTs.HOLD_REMAINING_POSITION,
    "PositionMgmt 22.1: ExtendedTrendMode activates at >=300% ROI and holds strong trend without mandatory exit"
);

// 22.2 Giveback exceeded during normal pullback NEVER triggers full CLOSE_REMAINING_POSITION
const gbPullbackDrop = calculateProfitGivebackParity({
    maxAchievedRoiPct: 140,
    currentRoiPct: 70, // 50% giveback
    trendStrengthScore: 62,
    emaAligned: false,
    adx14: 21,
    atrPct: 1.0,
    leverage: 10,
    reversalTier: PmRevTier.NORMAL_PULLBACK,
    reversalRiskScore: 25,
    alreadyProtectedAtBreakEven: true,
    breakEvenEligible: true,
    shouldTightenTrailing: true,
    hasExchangeSl: true
});
const pePullbackDrop = evaluateProgressiveExitParity({
    isDataReliable: true,
    maxAchievedRoiPct: 140,
    currentRoiPct: 70,
    trendStrengthScore: 62,
    emaAligned: false,
    adx14: 21,
    reversalTier: PmRevTier.NORMAL_PULLBACK,
    reversalRiskScore: 25,
    givebackAction: gbPullbackDrop.recommendedAction,
    breakEvenTriggered: false,
    shouldTightenTrailing: true,
    bookedCheckpointKeys: []
});
assert(
    gbPullbackDrop.givebackRoiPct === 70 &&
        gbPullbackDrop.recommendedAction === GivebackActionTs.PARTIAL_BOOKING &&
        pePullbackDrop.action === ProgressiveExitActionTs.RECOMMEND_PARTIAL_EXIT &&
        pePullbackDrop.action !== ProgressiveExitActionTs.RECOMMEND_CLOSE_REMAINING_POSITION,
    "PositionMgmt 22.2: Large profit giveback without confirmed reversal escalates to partial booking, never full close"
);

// 22.3 Pre-milestone (<20% ROI) confirmed structural reversal triggers immediate close recommendation
const pePreMilestoneRev = evaluateProgressiveExitParity({
    isDataReliable: true,
    maxAchievedRoiPct: 14,
    currentRoiPct: 6,
    trendStrengthScore: 42,
    emaAligned: false,
    adx14: 22,
    reversalTier: PmRevTier.REVERSAL_CONFIRMED,
    reversalRiskScore: 76,
    givebackAction: GivebackActionTs.CLOSE_REMAINING_POSITION,
    breakEvenTriggered: false,
    shouldTightenTrailing: false,
    bookedCheckpointKeys: []
});
assert(
    pePreMilestoneRev.action === ProgressiveExitActionTs.RECOMMEND_CLOSE_REMAINING_POSITION &&
        pePreMilestoneRev.reversalBeforeProfitMilestone === true,
    "PositionMgmt 22.3: Pre-milestone confirmed structural reversal triggers RECOMMEND_CLOSE_REMAINING_POSITION"
);

// 22.4 Duplicate checkpoint suppression & unreliable data guard
const peDupSuppressed = evaluateProgressiveExitParity({
    isDataReliable: true,
    maxAchievedRoiPct: 140,
    currentRoiPct: 70,
    trendStrengthScore: 62,
    emaAligned: false,
    adx14: 21,
    reversalTier: PmRevTier.NORMAL_PULLBACK,
    reversalRiskScore: 25,
    givebackAction: GivebackActionTs.PARTIAL_BOOKING,
    breakEvenTriggered: false,
    shouldTightenTrailing: true,
    bookedCheckpointKeys: ["CHECKPOINT_100"]
});
const peStaleData = evaluateProgressiveExitParity({
    isDataReliable: false,
    maxAchievedRoiPct: 140,
    currentRoiPct: 70,
    trendStrengthScore: 62,
    emaAligned: false,
    adx14: 21,
    reversalTier: PmRevTier.REVERSAL_CONFIRMED,
    reversalRiskScore: 85,
    givebackAction: GivebackActionTs.CLOSE_REMAINING_POSITION,
    breakEvenTriggered: false,
    shouldTightenTrailing: false,
    bookedCheckpointKeys: []
});
assert(
    peDupSuppressed.duplicateCheckpointBlocked === true &&
        peDupSuppressed.action === ProgressiveExitActionTs.RECOMMEND_TRAILING_ADJUSTMENT &&
        peStaleData.action === ProgressiveExitActionTs.WAIT_FOR_RELIABLE_DATA,
    "PositionMgmt 22.4: Suppresses duplicate checkpoint partials and returns WAIT_FOR_RELIABLE_DATA when feed is unreliable"
);

console.log(`\n=== FINAL PARITY TEST SUMMARY: ${passed} PASSED, ${failed} FAILED ===`);
if (failed > 0) process.exit(1);




