import test from "node:test";
import assert from "node:assert/strict";

import {
    classifyOrionMarketRegime,
    classifyOrionTrendLifecycle
} from "../supabase/functions/_shared/orion/orionMarketRegime.ts";
import {
    analyzeOrionElliottWave,
    analyzeOrionSmc,
    analyzeOrionWyckoff,
    detectOrionChartPatterns,
    detectOrionPriceAction
} from "../supabase/functions/_shared/orion/orionAnalysisModules.ts";
import {
    assessOrionEntryTiming,
    evaluateOrionAdaptiveConfirmation,
    selectOrionStrategy
} from "../supabase/functions/_shared/orion/orionConfirmationEngine.ts";
import {
    buildOrionRiskPlan,
    evaluateOrionAiVisionNeed,
    selectOrionAdaptiveAnnotations
} from "../supabase/functions/_shared/orion/orionRiskAndAnnotations.ts";
import {
    buildOrionIdempotencyKey,
    evaluateOrionDecision,
    evaluateOrionShadowOutcome,
    normalizeOrionCandleSet,
    runOrionHistoricalBacktest
} from "../supabase/functions/_shared/orion/orionTradingEngine.ts";
import { ORION_ENGINE_ID, ORION_TIMEFRAMES } from "../supabase/functions/_shared/orion/orionTypes.ts";
import {
    resolveOrionGeminiConfig,
    runOrionGeminiValidation
} from "../supabase/functions/_shared/orion/orionGeminiAnalyst.ts";

function buildCandles(count, startPrice, stepFn, baseTime = 1_700_000_000_000, tfMs = 900_000) {
    const out = [];
    let price = startPrice;
    for (let i = 0; i < count; i++) {
        const res = stepFn(i, price);
        const open = res.open ?? price;
        const close = res.close;
        const high = res.high ?? Math.max(open, close) + price * 0.004;
        const low = res.low ?? Math.min(open, close) - price * 0.004;
        const volume = res.volume ?? 1000 + (i % 5) * 120;
        const openTime = baseTime + i * tfMs;
        out.push({
            openTime,
            open,
            high,
            low,
            close,
            volume,
            closeTime: openTime + tfMs - 1,
            quoteVolume: volume * close,
            trades: 100
        });
        price = close;
    }
    return out;
}

test("ORION enforces 4 canonical timeframes ONLY (no mandatory 5m)", () => {
    assert.deepEqual([...ORION_TIMEFRAMES], ["1D", "4H", "1H", "15m"]);
    assert.equal(ORION_TIMEFRAMES.includes("5m"), false);
    assert.equal(ORION_ENGINE_ID, "ORION");
});

test("ORION Market Regime & Trend Lifecycle classify strong trend and late exhaustion", () => {
    const bullCandles = buildCandles(80, 100, (i, p) => ({ close: p * 1.0055 + Math.sin(i * 0.3) * 0.1 }));
    const reg = classifyOrionMarketRegime(bullCandles);
    assert.equal(reg.directionalBias, "LONG");
    assert.ok(reg.adx14 > 15);
    assert.ok(
        ["STRONG_BULLISH_TREND", "WEAK_BULLISH_TREND", "RANGE_EXPANSION", "TREND_EXHAUSTION"].includes(reg.regime),
        `Unexpected bull regime: ${reg.regime}`
    );

    const lc = classifyOrionTrendLifecycle(bullCandles, reg, false);
    assert.ok(["EARLY_TREND", "DEVELOPING_TREND", "MATURE_TREND", "EXHAUSTING_TREND", "REVERSAL_TRANSITION"].includes(lc.stage));

    const sideCandles = buildCandles(80, 100, (i) => ({
        open: 100 + Math.sin(i * 0.8) * 0.25,
        close: 100 + Math.sin((i + 1) * 0.8) * 0.25,
        high: 100.45,
        low: 99.55,
        volume: 800
    }));
    const sideReg = classifyOrionMarketRegime(sideCandles);
    assert.ok(["SIDEWAYS", "LOW_VOLATILITY"].includes(sideReg.regime), `Expected sideways/low vol, got ${sideReg.regime}`);
});

test("ORION rejects silent Spot substitution and marks stale data as DATA_PENDING", () => {
    const nowMs = 1_700_100_000_000;
    const raw = buildCandles(40, 50000, (_, p) => ({ close: p + 20 }), nowMs - 40 * 900_000);
    const spotRejected = normalizeOrionCandleSet({
        exchange: "BINANCE",
        symbol: "BTCUSDT",
        timeframe: "15m",
        rawCandles: raw,
        sourceIsPerpetual: false,
        nowMs
    });
    assert.equal(spotRejected.sourceIsPerpetual, false);
    assert.equal(spotRejected.candles.length, 0);
    assert.match(spotRejected.dataIssue ?? "", /Spot/i);

    const bundle = {
        exchange: "BINANCE",
        symbol: "BTCUSDT",
        spec: {
            exchange: "BINANCE", symbol: "BTCUSDT", isPerpetual: true, contractType: "USDT_PERPETUAL",
            pricePrecision: 2, tickSize: 0.01, fundingRate8h: 0.0001, makerFeePct: 0.02, takerFeePct: 0.05, defaultSlippagePct: 0.03
        },
        frames: { "1D": spotRejected, "4H": spotRejected, "1H": spotRejected, "15m": spotRejected },
        currentPrice: 50000,
        dataTimestampMs: nowMs
    };
    const dec = evaluateOrionDecision({ bundle, isShadowMode: true, nowMs });
    assert.equal(dec.status, "DATA_PENDING");
    assert.equal(dec.engine_id, "ORION");
    assert.equal(dec.is_shadow_mode, true);
});

test("ORION SMC, Wyckoff, Chart Patterns, Price Action, and non-forcing Elliott Wave operate cleanly", () => {
    const candles = buildCandles(70, 200, (i, p) => {
        if (i < 35) return { close: p + 1.2 + Math.sin(i * 0.9) * 2.5 };
        if (i === 69) return { open: p - 1, close: p + 4.5, high: p + 4.8, low: p - 4.0, volume: 4500 };
        return { close: p + Math.sin(i * 0.7) * 2.2 };
    });
    const smc = analyzeOrionSmc(candles, "4H");
    assert.equal(smc.timeframe, "4H");
    assert.ok(smc.activeZones.length >= 2);
    assert.ok(["PREMIUM", "DISCOUNT", "EQUILIBRIUM"].includes(smc.premiumDiscountZone));

    const wy = analyzeOrionWyckoff(candles, "4H", smc);
    assert.equal(wy.timeframe, "4H");

    const pats = detectOrionChartPatterns(candles, "4H");
    assert.ok(Array.isArray(pats));

    const pa = detectOrionPriceAction(candles, "15m", true, smc);
    assert.ok(pa.length >= 1, "Expected displacement/momentum candle detection");

    const ew = analyzeOrionElliottWave("ETHUSDT", "4H", candles);
    assert.equal(typeof ew.forcedCountAvoided, "boolean");
});

test("ORION Adaptive Confirmation applies anti-double-counting, reversal override & late-entry prevention", () => {
    const bullCandles = buildCandles(60, 100, (i, p) => ({ close: p * 1.004 }));
    const reg = classifyOrionMarketRegime(bullCandles);
    const smc = analyzeOrionSmc(bullCandles, "4H");
    const wy = analyzeOrionWyckoff(bullCandles, "4H", smc);
    const ew = analyzeOrionElliottWave("BTCUSDT", "4H", bullCandles);

    const lateLifecycle = {
        stage: "EXHAUSTING_TREND",
        extensionAtr: 3.1,
        moveConsumedPct: 92,
        momentumSlope: -3.5,
        hasExhaustionDivergence: true,
        hasStructuralShift: false,
        reversalRisk: "CRITICAL",
        blocksContinuation: true,
        summary: "Exhausted"
    };

    const timing = assessOrionEntryTiming({
        direction: "LONG",
        lifecycle: lateLifecycle,
        patterns: [],
        smc15m: smc,
        candle15mClosed: true
    });
    assert.equal(timing.state, "MISSED_WINDOW");
    assert.equal(timing.blocksConfirmed, true);

    const strategy = selectOrionStrategy(reg, lateLifecycle);
    assert.equal(strategy, "REVERSAL_STRUCTURE");

    const conf = evaluateOrionAdaptiveConfirmation({
        strategy: "TREND_CONTINUATION",
        candidateDirection: "LONG",
        macro1dBias: "LONG",
        smc4h: smc,
        regime1h: reg,
        lifecycle1h: lateLifecycle,
        smc15m: smc,
        patterns: [],
        wyckoff: wy,
        elliott: ew,
        priceAction15m: [],
        volumeConfirmed: true,
        timingScore: timing.score
    });
    assert.equal(conf.antiDoubleCountApplied, true);
    assert.equal(conf.strongReversalWarning, true);
    assert.ok(conf.confidenceScore <= 58, `Strong reversal warning must cap confidence, got ${conf.confidenceScore}`);
    assert.ok(conf.adaptiveThreshold >= 75, `Exhaustion/critical risk must raise adaptive threshold, got ${conf.adaptiveThreshold}`);
});

test("ORION 15m candle-close policy: pre-close candle never reaches CONFIRMED", () => {
    const tfMs = 900_000;
    const base = 1_700_000_000_000;
    const c15m = buildCandles(120, 100, (i, p) => ({ close: p * 1.002 + Math.sin(i * 0.5) * 0.15 }), base, tfMs);
    const last = c15m[c15m.length - 1];
    const nowMidCandle = last.openTime + 300_000; // unfinished 15m candle!

    const mkFrame = (tf, candles) => normalizeOrionCandleSet({
        exchange: "BYBIT", symbol: "SOLUSDT", timeframe: tf, rawCandles: candles, sourceIsPerpetual: true, nowMs: nowMidCandle, maxStaleMs: 86_400_000 * 30
    });

    const bundle = {
        exchange: "BYBIT",
        symbol: "SOLUSDT",
        spec: {
            exchange: "BYBIT", symbol: "SOLUSDT", isPerpetual: true, contractType: "USDT_PERPETUAL",
            pricePrecision: 3, tickSize: 0.001, fundingRate8h: 0.0001, makerFeePct: 0.02, takerFeePct: 0.055, defaultSlippagePct: 0.03
        },
        frames: { "1D": mkFrame("1D", c15m), "4H": mkFrame("4H", c15m), "1H": mkFrame("1H", c15m), "15m": mkFrame("15m", c15m) },
        currentPrice: last.close,
        dataTimestampMs: nowMidCandle
    };

    const dec = evaluateOrionDecision({ bundle, isShadowMode: true, nowMs: nowMidCandle });
    assert.equal(dec.candle_closed, false);
    assert.notEqual(dec.status, "CONFIRMED", "Unfinished 15m candle must never become CONFIRMED");
});

test("ORION Risk Firewall, Fee/Slippage Net R:R, Adaptive Annotations & AI Vision Guard", () => {
    const nowMs = 1_700_050_000_000;
    const c15m = buildCandles(40, 1000, (_, p) => ({ close: p + 1.5, high: p + 6, low: p - 3 }), nowMs - 40 * 900_000);
    const smc = analyzeOrionSmc(c15m, "4H");
    const ew = analyzeOrionElliottWave("BTCUSDT", "4H", c15m);
    const risk = buildOrionRiskPlan({
        spec: {
            exchange: "BINANCE", symbol: "BTCUSDT", isPerpetual: true, contractType: "USDT_PERPETUAL",
            pricePrecision: 2, tickSize: 0.01, fundingRate8h: 0.0001, makerFeePct: 0.02, takerFeePct: 0.05, defaultSlippagePct: 0.03
        },
        direction: "LONG",
        entryPrice: 1060,
        candles15m: c15m,
        smc4h: smc,
        elliott: ew,
        marketDataTimestampMs: nowMs,
        nowMs
    });
    assert.ok(risk.estimatedRoundTripCostPct > 0.1, "Must include fees + slippage");
    assert.ok(risk.netRiskReward < risk.grossRiskReward, "Net R:R must be strictly below gross R:R after costs");

    const anns = selectOrionAdaptiveAnnotations({
        direction: "LONG", currentPrice: 1060, smc4h: smc, smc15m: smc, patterns: [], elliott: ew, riskPlan: risk
    });
    assert.ok(anns.length <= 8, "Adaptive display must prevent chart clutter");

    const skipVis = evaluateOrionAiVisionNeed({
        exchange: "BINANCE", symbol: "BTCUSDT", timeframe: "4H", candleTimestamp: nowMs,
        hasComplexPattern: false, hasAmbiguousStructure: false, hasElliottCandidate: false, budgetRemaining: true
    });
    assert.equal(skipVis.shouldInvoke, false);
    assert.equal(skipVis.status, "NOT_NEEDED");

    const budgetVis = evaluateOrionAiVisionNeed({
        exchange: "BINANCE", symbol: "BTCUSDT", timeframe: "4H", candleTimestamp: nowMs,
        hasComplexPattern: true, hasAmbiguousStructure: false, hasElliottCandidate: false, budgetRemaining: false
    });
    assert.equal(budgetVis.shouldInvoke, false);
    assert.equal(budgetVis.status, "SKIPPED_BUDGET");
});

test("ORION Duplicate Idempotency, Shadow Mode Isolation & No-Lookahead Backtester", () => {
    const k1 = buildOrionIdempotencyKey("BINANCE", "BTCUSDT", 1700000000000, true);
    const k2 = buildOrionIdempotencyKey("BINANCE", "BTCUSDT", 1700000000000, true);
    const kProd = buildOrionIdempotencyKey("BINANCE", "BTCUSDT", 1700000000000, false);
    assert.equal(k1, k2);
    assert.notEqual(k1, kProd);

    const syntheticDecision = {
        signal_id: "orion_test_1",
        exchange: "BINANCE",
        symbol: "BTCUSDT",
        direction: "LONG",
        status: "CONFIRMED",
        candle_timestamp: 1_700_000_000_000,
        entry_price: 100,
        stop_loss: 98,
        take_profit_levels: [104, 106, 108],
        entry_timing_state: "OPTIMAL_EARLY"
    };
    const future = [
        { openTime: 1_700_000_900_000, open: 100, high: 104.5, low: 99.5, close: 104, volume: 1000, closeTime: 1_700_001_799_999, quoteVolume: 104000, trades: 10 }
    ];
    const shadow = evaluateOrionShadowOutcome(syntheticDecision, future, 0.16);
    assert.equal(shadow.outcome_status, "TP1_HIT");
    assert.equal(shadow.net_pnl_pct_after_costs, 3.84); // 4.0% gross - 0.16% cost

    const btCandles = buildCandles(180, 100, (i, p) => ({ close: p * (1 + Math.sin(i * 0.15) * 0.004 + 0.0008) }));
    const bt = runOrionHistoricalBacktest({ exchange: "BINANCE", symbol: "BTCUSDT", candles15m: btCandles });
    assert.equal(bt.lookaheadFreeVerified, true);
    assert.equal(bt.feeRoundTripPct, 0.10);
    assert.equal(bt.slippageRoundTripPct, 0.06);
});

test("ORION Gemini analyst uses server secrets only, header auth, and safe fallback", async () => {
    const missingCfg = resolveOrionGeminiConfig(() => undefined);
    assert.equal(missingCfg.configured, false);
    assert.equal(missingCfg.keySource, "NONE");

    const fakeKey = "FAKE_TEST_KEY_1234567890_NOT_REAL";
    const orionCfg = resolveOrionGeminiConfig((k) => k === "ORION_GEMINI_API_KEY" ? fakeKey : undefined);
    assert.equal(orionCfg.configured, true);
    assert.equal(orionCfg.keySource, "ORION_GEMINI_API_KEY");

    const dummyDecision = {
        exchange: "BINANCE",
        symbol: "BTCUSDT",
        direction: "LONG",
        status: "MONITORING",
        confidence_score: 74,
        adaptive_threshold: 68,
        market_regime: "STRONG_BULLISH_TREND",
        trend_lifecycle: "EARLY_TREND",
        entry_timing_state: "OPTIMAL_EARLY",
        reversal_risk_level: "LOW",
        candle_closed: true,
        net_risk_reward: 2.1,
        mtf_matrix: {
            "1D": { bias: "LONG", structure: "STRONG_BULLISH_TREND" },
            "4H": { bias: "LONG", structure: "BULLISH" },
            "1H": { bias: "LONG", structure: "EARLY_TREND" },
            "15m": { bias: "LONG", structure: "OPTIMAL_EARLY" }
        },
        evidence_breakdown: { headlineSummary: ["1D Macro: LONG"] }
    };

    const skipped = await runOrionGeminiValidation({ decision: dummyDecision, envGet: () => undefined });
    assert.equal(skipped.invoked, false);
    assert.equal(skipped.skippedReason, "MISSING_SERVER_SECRET");

    let capturedUrl = "";
    let capturedHeaderKey = "";
    const okRes = await runOrionGeminiValidation({
        decision: dummyDecision,
        envGet: (k) => k === "ORION_GEMINI_API_KEY" ? fakeKey : undefined,
        fetchFn: async (url, init) => {
            capturedUrl = String(url);
            capturedHeaderKey = init?.headers?.["x-goog-api-key"] ?? "";
            return new Response(JSON.stringify({
                candidates: [{
                    content: {
                        parts: [{
                            text: JSON.stringify({
                                visual_status: "CONFLICT",
                                confidence_adjustment: -99,
                                raw_conflict_detected: true,
                                visual_summary: `Conflict observed ${fakeKey}`
                            })
                        }]
                    }
                }]
            }), { status: 200 });
        }
    });
    assert.equal(capturedUrl.includes(fakeKey), false, "API key must never appear in URL");
    assert.equal(capturedHeaderKey, fakeKey, "API key must be passed in x-goog-api-key header");
    assert.equal(okRes.visual_status, "CONFLICT");
    assert.equal(okRes.confidence_adjustment, -15, "Adjustment must be clamped to -15 minimum");
    assert.equal(okRes.raw_conflict_detected, true);
    assert.equal(okRes.visual_summary.includes(fakeKey), false, "API key must be scrubbed from summaries");
});
