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
import { analyzeMarketStructure } from "../supabase/functions/_shared/structure.ts";
import { calculateFrictionMetrics } from "../supabase/functions/_shared/risk.ts";
import { validateMarketData, expectedLatestClosedTimeMs } from "../supabase/functions/_shared/validator.ts";
import { analyzeVwap } from "../supabase/functions/_shared/vwap.ts";
import { analyzeFibonacci } from "../supabase/functions/_shared/fibonacci.ts";
import { analyzePriceAction } from "../supabase/functions/_shared/priceAction.ts";
import { detectFailedBreakouts } from "../supabase/functions/_shared/failedBreakout.ts";
import { assessStructuralObstacles } from "../supabase/functions/_shared/obstacles.ts";
import { evaluateCloudSymbol, evaluateCloudSymbolWithCache } from "../supabase/functions/_shared/mtfEngine.ts";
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

import fs from "node:fs";
import path from "node:path";
import { analyzeReversalDetection } from "../supabase/functions/_shared/reversal.ts";
import { classifyMarketRegime, MarketRegime8 } from "../supabase/functions/_shared/regime.ts";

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
    fcmBuilt.message.android.notification.color === "#F0B90B" &&
    fcmBuilt.message.android.notification.image === "https://bin.bnbstatic.com/static/assets/logos/MOG.png" &&
    fcmBuilt.message.android.notification.notification_priority === "PRIORITY_HIGH" &&
    fcmBuilt.message.data.tab === "CHART" &&
    fcmBuilt.message.data.signal_id === "sig-fcm-1",
    "FCM v1 payload includes system-tray notification + yellow app color + coin image + CHART tap extras"
);

console.log(`Decision (full): ${result.decision}, Score: ${result.confluenceScore}/100, SmartEntry: ${result.smartEntryTiming?.timingState}, AllGatesPassed: ${result.allGatesPassed}`);
console.log(`\n=== PARITY TEST SUMMARY: ${passed} PASSED, ${failed} FAILED ===`);
if (failed > 0) process.exit(1);
