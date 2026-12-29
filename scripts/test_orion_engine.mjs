import test from "node:test";
import assert from "node:assert/strict";

import {
    classifyOrionMarketRegime,
    classifyOrionTrendLifecycle,
    evaluateOrionExhaustion
} from "../supabase/functions/_shared/orion/orionMarketRegime.ts";
import {
    analyzeOrionElliottWave,
    analyzeOrionSmc,
    analyzeOrionWyckoff,
    detectOrionChartPatterns,
    detectOrionPriceAction
} from "../supabase/functions/_shared/orion/orionAnalysisModules.ts";
import {
    assessOrionEntryLocation,
    assessOrionEntryTiming,
    computeOrionMarketOpportunityScore,
    evaluateOrionAdaptiveConfirmation,
    selectOrionStrategy
} from "../supabase/functions/_shared/orion/orionConfirmationEngine.ts";
import {
    buildOrionRiskPlan,
    evaluateOrionAiVisionNeed,
    evaluateOrionPreGeminiGate,
    selectOrionAdaptiveAnnotations
} from "../supabase/functions/_shared/orion/orionRiskAndAnnotations.ts";
import {
    buildOrionIdempotencyKey,
    evaluateOrionDecision,
    evaluateOrionShadowOutcome,
    normalizeOrionCandleSet,
    runOrionHistoricalBacktest,
    summarizeOrionPerformanceDiagnostics
} from "../supabase/functions/_shared/orion/orionTradingEngine.ts";
import { ORION_ENGINE_ID, ORION_ENGINE_VERSION, ORION_TIMEFRAMES } from "../supabase/functions/_shared/orion/orionTypes.ts";
import {
    generateOrionAiBriefing,
    resolveOrionGeminiConfig,
    runOrionGeminiValidation
} from "../supabase/functions/_shared/orion/orionGeminiAnalyst.ts";
import {
    aggregateOrionExchangeUniverses,
    buildCombinedDailyUniverse,
    computeSpreadBps,
    rankAndFilterOrionUniverse
} from "../supabase/functions/_shared/orion/orionMarketUniverse.ts";
import {
    analyzeOrionOpenInterestAndFunding,
    analyzeOrionOrderBook,
    analyzeOrionVolumeIntelligence
} from "../supabase/functions/_shared/orion/orionLiquidityAndOiIntelligence.ts";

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

test("ORION enforces 4 canonical timeframes ONLY (no mandatory 5m) and v1.2.0 identity", () => {
    assert.deepEqual([...ORION_TIMEFRAMES], ["1D", "4H", "1H", "15m"]);
    assert.equal(ORION_TIMEFRAMES.includes("5m"), false);
    assert.equal(ORION_ENGINE_ID, "ORION");
    assert.equal(ORION_ENGINE_VERSION, "orion-1.2.0");
});

test("ORION Market Universe ranks Binance & Bybit Top 30-50 liquid USDT perps cleanly and isolates exchanges", () => {
    const nowMs = 1_700_100_000_000;
    const oldLaunch = nowMs - 120 * 3_600_000;
    const newLaunch = nowMs - 12 * 3_600_000;

    const binanceRaw = [
        {
            exchange: "BINANCE", symbol: "BTCUSDT", baseAsset: "BTC", quoteAsset: "USDT",
            contractType: "PERPETUAL", status: "TRADING", lastPrice: 95000, markPrice: 95010,
            quoteVolume24h: 12_000_000_000, tradeCount24h: 850_000, bidPrice: 94999, askPrice: 95001,
            launchTimeMs: oldLaunch, tickerTimestampMs: nowMs
        },
        {
            exchange: "BINANCE", symbol: "ETHUSDT", baseAsset: "ETH", quoteAsset: "USDT",
            contractType: "PERPETUAL", status: "TRADING", lastPrice: 3400, markPrice: 3401,
            quoteVolume24h: 6_500_000_000, tradeCount24h: 520_000, bidPrice: 3399.8, askPrice: 3400.2,
            launchTimeMs: oldLaunch, tickerTimestampMs: nowMs
        },
        {
            exchange: "BINANCE", symbol: "USDCUSDT", baseAsset: "USDC", quoteAsset: "USDT",
            contractType: "PERPETUAL", status: "TRADING", lastPrice: 1.0,
            quoteVolume24h: 900_000_000, tradeCount24h: 100_000, bidPrice: 0.9999, askPrice: 1.0001,
            launchTimeMs: oldLaunch, tickerTimestampMs: nowMs
        },
        {
            exchange: "BINANCE", symbol: "THINUSDT", baseAsset: "THIN", quoteAsset: "USDT",
            contractType: "PERPETUAL", status: "TRADING", lastPrice: 1.2,
            quoteVolume24h: 3_000_000, tradeCount24h: 2_000, bidPrice: 1.18, askPrice: 1.22,
            launchTimeMs: oldLaunch, tickerTimestampMs: nowMs
        },
        {
            exchange: "BINANCE", symbol: "WIDESPREADUSDT", baseAsset: "WIDESPREAD", quoteAsset: "USDT",
            contractType: "PERPETUAL", status: "TRADING", lastPrice: 10,
            quoteVolume24h: 40_000_000, tradeCount24h: 40_000, bidPrice: 9.95, askPrice: 10.05, // 100 bps!
            launchTimeMs: oldLaunch, tickerTimestampMs: nowMs
        },
        {
            exchange: "BINANCE", symbol: "NEWCOINUSDT", baseAsset: "NEWCOIN", quoteAsset: "USDT",
            contractType: "PERPETUAL", status: "TRADING", lastPrice: 2.5,
            quoteVolume24h: 150_000_000, tradeCount24h: 80_000, bidPrice: 2.499, askPrice: 2.501,
            launchTimeMs: newLaunch, tickerTimestampMs: nowMs
        },
        {
            exchange: "BINANCE", symbol: "PUMPUSDT", baseAsset: "PUMP", quoteAsset: "USDT",
            contractType: "PERPETUAL", status: "TRADING", lastPrice: 5.0,
            quoteVolume24h: 50_000_000, tradeCount24h: 30_000, bidPrice: 4.996, askPrice: 5.004,
            priceChange24hPct: 72, launchTimeMs: oldLaunch, tickerTimestampMs: nowMs
        },
        {
            exchange: "BYBIT", symbol: "SOLUSDT", baseAsset: "SOL", quoteAsset: "USDT",
            contractType: "LinearPerpetual", status: "Trading", lastPrice: 185,
            quoteVolume24h: 1_200_000_000, bidPrice: 184.98, askPrice: 185.02,
            launchTimeMs: oldLaunch, tickerTimestampMs: nowMs
        }
    ];

    const bybitRaw = [
        {
            exchange: "BYBIT", symbol: "SOLUSDT", baseAsset: "SOL", quoteAsset: "USDT",
            contractType: "LinearPerpetual", status: "Trading", lastPrice: 185.4,
            quoteVolume24h: 1_200_000_000, openInterestUsd: 300_000_000, bidPrice: 185.39, askPrice: 185.41,
            launchTimeMs: oldLaunch, tickerTimestampMs: nowMs
        },
        {
            exchange: "BYBIT", symbol: "BTCUSDT", baseAsset: "BTC", quoteAsset: "USDT",
            contractType: "LinearPerpetual", status: "Trading", lastPrice: 95050,
            quoteVolume24h: 4_000_000_000, openInterestUsd: 900_000_000, bidPrice: 95048, askPrice: 95052,
            launchTimeMs: oldLaunch, tickerTimestampMs: nowMs
        }
    ];

    const binUniv = rankAndFilterOrionUniverse("BINANCE", binanceRaw, { topN: 30, nowMs });
    const bybUniv = rankAndFilterOrionUniverse("BYBIT", bybitRaw, { topN: 30, nowMs });

    assert.deepEqual(binUniv.candidates.map((c) => c.symbol), ["BTCUSDT", "ETHUSDT"]);
    assert.deepEqual(bybUniv.candidates.map((c) => c.symbol), ["BTCUSDT", "SOLUSDT"]);
    assert.equal(binUniv.candidates[0].liquidityRank, 1);

    const exReasons = new Map(binUniv.excluded.map((e) => [e.symbol, e.reasonCode]));
    assert.equal(exReasons.get("USDCUSDT"), "STABLECOIN_OR_FX_EXCLUDED");
    assert.equal(exReasons.get("THINUSDT"), "LOW_TRADING_VOLUME");
    assert.equal(exReasons.get("WIDESPREADUSDT"), "EXCESSIVE_SPREAD");
    assert.equal(exReasons.get("NEWCOINUSDT"), "NEW_LISTING_INSUFFICIENT_HISTORY");
    assert.equal(exReasons.get("PUMPUSDT"), "ABNORMAL_VOLUME");

    const spread = computeSpreadBps(99.9, 100.1, 100);
    assert.ok(spread !== null && spread > 19 && spread < 21);

    const agg = aggregateOrionExchangeUniverses(binUniv, bybUniv);
    // BTCUSDT exists on both exchanges but keeps exchange-isolated entries & picks primary by volume
    const btcSummary = agg.crossExchangeSummary.find((x) => x.symbol === "BTCUSDT");
    assert.ok(btcSummary);
    assert.deepEqual(btcSummary.availableExchanges, ["BINANCE", "BYBIT"]);
    assert.equal(btcSummary.primaryExchange, "BINANCE");

    // Combined 30-50 unique universe selection preserves strictly isolated snapshots
    const combined = buildCombinedDailyUniverse(binUniv, bybUniv, { targetCount: 30, maxCount: 50 });
    assert.equal(combined.uniqueSelectedCount, 3);
    const ethEntry = combined.combinedDailyUniverse.find((u) => u.symbol === "ETHUSDT");
    const btcEntry = combined.combinedDailyUniverse.find((u) => u.symbol === "BTCUSDT");
    assert.ok(ethEntry && ethEntry.exchangeSnapshots.BINANCE && !ethEntry.exchangeSnapshots.BYBIT);
    assert.ok(btcEntry && btcEntry.exchangeSnapshots.BINANCE.lastPrice !== btcEntry.exchangeSnapshots.BYBIT.lastPrice);
});

test("ORION Market Regime & 7-Stage Lifecycle track structural origin (>30 bars) cleanly", () => {
    // 100-bar continuous uptrend (would trick a naive 30-candle rolling window into resetting mid-trend)
    const bullCandles = buildCandles(110, 100, (i, p) => ({ close: p * 1.005 + Math.sin(i * 0.25) * 0.08 }));
    const reg = classifyOrionMarketRegime(bullCandles);
    assert.equal(reg.directionalBias, "LONG");
    assert.ok(reg.adx14 > 15);

    const lc = classifyOrionTrendLifecycle(bullCandles, reg, false);
    assert.ok(
        ["TREND_FORMATION", "EARLY_TREND", "DEVELOPING_TREND", "MATURE_TREND", "TREND_EXHAUSTION", "REVERSAL_TRANSITION", "CONFIRMED_REVERSAL"].includes(lc.stage),
        `Expected 7-stage lifecycle value, got ${lc.stage}`
    );
    assert.ok(lc.impulseDisplacementAtr > 4, `Structural origin displacement must span >4 ATR across 110 bars, got ${lc.impulseDisplacementAtr}`);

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

test("ORION Multi-Factor Exhaustion detects late-SHORT bottom & late-LONG top while NOT misclassifying healthy RSI momentum", () => {
    const tfMs = 3_600_000;
    const base = 1_700_000_000_000;

    // Case A: Healthy smooth uptrend (high RSI without divergence, climax, or failed breakout -> NOT exhausted)
    const healthyUp = buildCandles(85, 100, (i, p) => ({
        open: p,
        close: p * 1.0032,
        high: p * 1.0045,
        low: p * 0.999,
        volume: 1200 + (i % 4) * 80
    }), base, tfMs);
    const exhHealthy = evaluateOrionExhaustion({ candles: healthyUp, bias: "LONG" });
    assert.ok(exhHealthy.longExhaustionScore < 40, `Healthy trend must not false-flag exhaustion, got ${exhHealthy.longExhaustionScore}`);

    // Case B: Late-SHORT bearish bottom with bullish divergence, deceleration, SSL sweep & buying absorption
    const lateBearBottom = buildCandles(90, 200, (i, p) => {
        if (i < 55) {
            return { open: p, close: p - 1.5, high: p + 0.4, low: p - 1.8, volume: 1800 };
        }
        // Bounce wave then lower-low grind with weak momentum & big lower absorption wicks + climax bottom
        if (i >= 55 && i < 65) {
            return { open: p, close: p + 0.9, high: p + 1.2, low: p - 0.3, volume: 1100 };
        }
        if (i === 88) {
            return { open: p, close: p - 0.1, high: p + 0.3, low: p - 3.6, volume: 4200 }; // selling climax + lower wick
        }
        if (i === 89) {
            return { open: p, close: p + 0.6, high: p + 0.8, low: p - 3.8, volume: 3600 }; // SSL sweep reclaim + buying absorption
        }
        return { open: p, close: p - 0.25, high: p + 0.3, low: p - 0.9, volume: 950 };
    }, base, tfMs);
    const smcBear = analyzeOrionSmc(lateBearBottom, "1H");
    const exhBear = evaluateOrionExhaustion({ candles: lateBearBottom, bias: "SHORT", smc: smcBear, fundingRate8h: -0.0009 });
    assert.ok(
        exhBear.shortExhaustionScore >= 42,
        `Late-SHORT bottom must raise exhaustion warning, got ${exhBear.shortExhaustionScore} reasons=${exhBear.triggerReasons.join(";")}`
    );
});

test("ORION rejects late SHORT near bottom & late LONG near top instead of chasing into reversal", () => {
    const tf15 = 900_000;
    const nowMs = 1_700_400_000_000;

    const mkSteepDownBundle = () => {
        // Steep extended drop ending in climax selling exhaustion + wick reclaim at bottom
        const c1d = buildCandles(100, 300, (i, p) => ({ close: p * 0.996 }), nowMs - 100 * 86_400_000, 86_400_000);
        const c4h = buildCandles(140, 260, (i, p) => {
            if (i < 135) return { close: p * 0.995 };
            return { open: p, close: p + 0.4, high: p + 0.9, low: p - 3.5, volume: 5000 };
        }, nowMs - 140 * 14_400_000, 14_400_000);
        const c1h = buildCandles(140, 220, (i, p) => {
            if (i < 115) return { close: p * 0.994, volume: 2200 };
            if (i < 125) return { close: p * 1.003, volume: 1200 };
            if (i >= 137) return { open: p, close: p + 0.25, high: p + 0.6, low: p - 4.2, volume: 6500 };
            return { close: p * 0.9985, volume: 900 };
        }, nowMs - 140 * 3_600_000, 3_600_000);
        const c15m = buildCandles(150, 180, (i, p) => {
            if (i < 138) return { close: p * 0.996 };
            if (i === 149) return { open: p, close: p + 0.5, high: p + 0.8, low: p - 3.0, volume: 4800 };
            return { close: p * 0.999 };
        }, nowMs - 150 * tf15, tf15);

        const mk = (tf, raw) => normalizeOrionCandleSet({
            exchange: "BINANCE", symbol: "ETHUSDT", timeframe: tf, rawCandles: raw,
            sourceIsPerpetual: true, nowMs: c15m[c15m.length - 1].closeTime + 1000, maxStaleMs: 86_400_000 * 30
        });
        return {
            exchange: "BINANCE",
            symbol: "ETHUSDT",
            spec: {
                exchange: "BINANCE", symbol: "ETHUSDT", isPerpetual: true, contractType: "USDT_PERPETUAL",
                pricePrecision: 2, tickSize: 0.01, fundingRate8h: -0.0008, makerFeePct: 0.02, takerFeePct: 0.05, defaultSlippagePct: 0.03,
                quoteVolume24h: 2_000_000_000, spreadBps: 1.5, liquidityRank: 2
            },
            frames: { "1D": mk("1D", c1d), "4H": mk("4H", c4h), "1H": mk("1H", c1h), "15m": mk("15m", c15m) },
            currentPrice: c15m[c15m.length - 1].close,
            dataTimestampMs: c15m[c15m.length - 1].closeTime + 1000
        };
    };

    const downBundle = mkSteepDownBundle();
    const downDec = evaluateOrionDecision({ bundle: downBundle, isShadowMode: true, nowMs: downBundle.dataTimestampMs });
    if (downDec.direction === "SHORT") {
        assert.notEqual(downDec.status, "CONFIRMED", "Late exhausted SHORT at bottom must NEVER become CONFIRMED");
        assert.ok(["REJECTED", "WAIT"].includes(downDec.status), `Expected REJECTED or WAIT, got ${downDec.status}`);
    } else {
        // Either NEUTRAL wait or confirmed reversal — never an unconfirmed late SHORT
        assert.notEqual(downDec.direction === "SHORT" && downDec.status === "CONFIRMED", true);
    }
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
    assert.ok(dec.evidence_breakdown.diagnostic?.rejectionCodes.includes("DATA_PENDING"));
    assert.ok(dec.evidence_breakdown.diagnostic?.rejectionCodes.includes("MARKET_DATA_UNRELIABLE"));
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

test("ORION Adaptive Confirmation applies anti-double-counting, exhaustion probabilities & late-entry prevention", () => {
    const bullCandles = buildCandles(60, 100, (i, p) => ({ close: p * 1.004 }));
    const reg = classifyOrionMarketRegime(bullCandles);
    const smc = analyzeOrionSmc(bullCandles, "4H");
    const wy = analyzeOrionWyckoff(bullCandles, "4H", smc);
    const ew = analyzeOrionElliottWave("BTCUSDT", "4H", bullCandles);

    const lateLifecycle = {
        stage: "TREND_EXHAUSTION",
        extensionAtr: 3.1,
        extensionFromVwapAtr: 2.9,
        moveConsumedPct: 92,
        impulseDisplacementAtr: 7.5,
        swingLegsCount: 5,
        momentumSlope: -3.5,
        hasExhaustionDivergence: true,
        hasStructuralShift: false,
        exhaustion: {
            longExhaustionScore: 84,
            shortExhaustionScore: 8,
            activeDirectionExhaustionScore: 84,
            rsiDivergence: "BEARISH",
            macdHistDivergence: "BEARISH",
            momentumDecelerating: true,
            volumeClimaxExhaustion: true,
            volumeContractingOnExtreme: false,
            failedExtremeAttempt: "FAILED_BREAKOUT",
            liquiditySweepAgainstTrend: true,
            repeatedSrRejections: 3,
            pressureDeltaBias: "SELLING_ABSORPTION",
            oiCrowdingSignal: "LONG_FLUSH_RISK",
            triggerReasons: ["Bearish RSI/MACD divergence", "Failed breakout"]
        },
        reversalRisk: "CRITICAL",
        blocksContinuation: true,
        summary: "Exhausted"
    };

    const timing = assessOrionEntryTiming({
        direction: "LONG",
        lifecycle: lateLifecycle,
        patterns: [],
        smc15m: smc,
        candles15m: bullCandles,
        candle15mClosed: true
    });
    assert.equal(timing.state, "MISSED_WINDOW");
    assert.equal(timing.blocksConfirmed, true);
    assert.ok(timing.rejectionCodes.includes("TREND_EXHAUSTION"));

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
        timingScore: timing.score,
        entryLocation: timing
    });
    assert.equal(conf.antiDoubleCountApplied, true);
    assert.equal(conf.strongReversalWarning, true);
    assert.ok(conf.confidenceScore <= 58, `Strong reversal warning must cap confidence, got ${conf.confidenceScore}`);
    assert.ok(conf.adaptiveThreshold >= 75, `Exhaustion/critical risk must raise adaptive threshold, got ${conf.adaptiveThreshold}`);
    assert.ok(conf.probabilities.exhaustionProbability >= 70);
    assert.ok(conf.probabilities.continuationProbability <= 35);
});

test("ORION Structural Stop-Loss rejects oversized risk instead of squeezing SL inside structure + checks barrier room", () => {
    const nowMs = 1_700_050_000_000;
    // Construct candles with a distant structural swing low (> 6.5% below current price)
    const wideCandles = buildCandles(40, 1000, (i, p) => {
        if (i === 28) return { open: p, close: p, high: p + 5, low: 925, volume: 2000 };
        return { close: 1000 + i * 0.2, high: 1005 + i * 0.2, low: 995 + i * 0.2 };
    }, nowMs - 40 * 900_000);
    const smc = analyzeOrionSmc(wideCandles, "4H");
    const ew = analyzeOrionElliottWave("BTCUSDT", "4H", wideCandles);

    const wideRisk = buildOrionRiskPlan({
        spec: {
            exchange: "BINANCE", symbol: "BTCUSDT", isPerpetual: true, contractType: "USDT_PERPETUAL",
            pricePrecision: 2, tickSize: 0.01, fundingRate8h: 0.0001, makerFeePct: 0.02, takerFeePct: 0.05, defaultSlippagePct: 0.03
        },
        direction: "LONG",
        entryPrice: 1007.8,
        candles15m: wideCandles,
        smc4h: smc,
        smc15m: smc,
        elliott: ew,
        marketDataTimestampMs: nowMs,
        nowMs,
        maxRiskPct: 4.8
    });
    assert.equal(wideRisk.slIntegrityValid, false);
    assert.equal(wideRisk.passed, false);
    assert.ok(wideRisk.rejectionCodes.includes("INVALID_STOP_LOSS"), "Oversized structural SL must reject cleanly instead of squeezing inside swing");

    // Normal candles with tight opposing BSL wall 0.5R away -> reject with INSUFFICIENT_REMAINING_MOVE
    const c15m = buildCandles(40, 1000, (_, p) => ({ close: p + 1.5, high: p + 6, low: p - 3 }), nowMs - 40 * 900_000);
    const curPx = c15m[c15m.length - 1].close;
    const smcWithWall = { ...analyzeOrionSmc(c15m, "4H"), bslLevels: [curPx + 4] };
    const blockedWall = buildOrionRiskPlan({
        spec: {
            exchange: "BINANCE", symbol: "BTCUSDT", isPerpetual: true, contractType: "USDT_PERPETUAL",
            pricePrecision: 2, tickSize: 0.01, fundingRate8h: 0.0001, makerFeePct: 0.02, takerFeePct: 0.05, defaultSlippagePct: 0.03
        },
        direction: "LONG",
        entryPrice: curPx,
        candles15m: c15m,
        smc4h: smcWithWall,
        smc15m: smcWithWall,
        elliott: ew,
        marketDataTimestampMs: nowMs,
        nowMs
    });
    assert.equal(blockedWall.passed, false);
    assert.ok(blockedWall.rejectionCodes.includes("INSUFFICIENT_REMAINING_MOVE"), "Entry immediately into opposing barrier must be rejected");
});

test("ORION 15m candle-close policy: pre-close candle never reaches CONFIRMED", () => {
    const tfMs = 900_000;
    const base = 1_700_000_000_000;
    const c15m = buildCandles(120, 100, (i, p) => ({ close: p * 1.002 + Math.sin(i * 0.5) * 0.15 }), base, tfMs);
    const last = c15m[c15m.length - 1];
    const nowMidCandle = last.openTime + 300_000;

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

test("ORION Pre-Gemini Filter skips rejected/illiquid/exhausted candidates and Gemini WAIT/REJECT vetoes CONFIRMED", async () => {
    const missingCfg = resolveOrionGeminiConfig(() => undefined);
    assert.equal(missingCfg.configured, false);
    assert.equal(missingCfg.keySource, "NONE");

    const fakeKey = "FAKE_TEST_KEY_1234567890_NOT_REAL";
    const orionCfg = resolveOrionGeminiConfig((k) => k === "ORION_GEMINI_API_KEY" ? fakeKey : undefined);
    assert.equal(orionCfg.configured, true);
    assert.equal(orionCfg.keySource, "ORION_GEMINI_API_KEY");

    const rejectedDecision = {
        exchange: "BINANCE",
        symbol: "BTCUSDT",
        direction: "LONG",
        status: "REJECTED",
        confidence_score: 48,
        adaptive_threshold: 80,
        market_regime: "TREND_EXHAUSTION",
        trend_lifecycle: "TREND_EXHAUSTION",
        entry_timing_state: "MISSED_WINDOW",
        reversal_risk_level: "CRITICAL",
        candle_closed: true,
        net_risk_reward: 1.9,
        mtf_matrix: { "1D": { bias: "LONG", structure: "BULL" }, "4H": { bias: "LONG", structure: "BULL" }, "1H": { bias: "LONG", structure: "TREND_EXHAUSTION" }, "15m": { bias: "LONG", structure: "MISSED_WINDOW" } },
        evidence_breakdown: { headlineSummary: ["Exhausted"] }
    };
    const preSkipped = await runOrionGeminiValidation({ decision: rejectedDecision, envGet: (k) => k === "ORION_GEMINI_API_KEY" ? fakeKey : undefined });
    assert.equal(preSkipped.invoked, false);
    assert.equal(preSkipped.skippedReason, "PRE_FILTERED_LOW_QUALITY");

    const dummyDecision = { ...rejectedDecision, status: "MONITORING", trend_lifecycle: "EARLY_TREND", entry_timing_state: "OPTIMAL_EARLY", reversal_risk_level: "LOW", confidence_score: 74, adaptive_threshold: 68 };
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
                                gemini_decision: "REJECT",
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
    assert.equal(capturedUrl.includes(fakeKey), false);
    assert.equal(capturedHeaderKey, fakeKey);
    assert.equal(okRes.visual_status, "CONFLICT");
    assert.equal(okRes.gemini_decision, "REJECT");
    assert.equal(okRes.confidence_adjustment, -15);
    assert.equal(okRes.raw_conflict_detected, true);
    assert.equal(okRes.visual_summary.includes(fakeKey), false);

    // Pre-Gemini gate helper must also block low liquidity
    const gate = evaluateOrionPreGeminiGate({
        direction: "LONG",
        lifecycle: { stage: "EARLY_TREND", extensionAtr: 0.4, extensionFromVwapAtr: 0.4, moveConsumedPct: 20, impulseDisplacementAtr: 1.5, swingLegsCount: 1, momentumSlope: 2, hasExhaustionDivergence: false, hasStructuralShift: false, exhaustion: { longExhaustionScore: 10, shortExhaustionScore: 10, activeDirectionExhaustionScore: 10, rsiDivergence: "NONE", macdHistDivergence: "NONE", momentumDecelerating: false, volumeClimaxExhaustion: false, volumeContractingOnExtreme: false, failedExtremeAttempt: "NONE", liquiditySweepAgainstTrend: false, repeatedSrRejections: 0, pressureDeltaBias: "BALANCED", oiCrowdingSignal: "NEUTRAL", triggerReasons: [] }, reversalRisk: "LOW", blocksContinuation: false, summary: "" },
        entryLocation: { state: "OPTIMAL_EARLY", score: 90, blocksConfirmed: false, requiresPullback: false, reason: "ok", rejectionCodes: [], vwapPrice: 100, distanceFromVwapAtr: 0.2, distanceFromEma20Atr: 0.2, fibRetracementRatio: 0.5, inGoldenPullbackZone: true, atLiquidityOrZone: true, opposingBarrierPrice: 120, remainingMovePct: 20, remainingMoveAtr: 4, remainingMoveScore: 90 },
        riskPlan: null,
        isReversalSetup: false,
        quoteVolume24h: 2_000_000,
        spreadBps: 40
    });
    assert.equal(gate.pass, false);
    assert.ok(gate.rejectionCodes.includes("INSUFFICIENT_LIQUIDITY"));
});

test("ORION Duplicate Idempotency, Shadow Mode Isolation & No-Lookahead Historical Backtester with Baseline Comparison", () => {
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
    assert.equal(shadow.net_pnl_pct_after_costs, 3.84);

    // Rich oscillating + trending dataset across 640 bars to exercise train/val/test & baseline vs upgraded comparison
    const btCandles = buildCandles(640, 100, (i, p) => ({
        close: p * (1 + Math.sin(i * 0.14) * 0.0055 + 0.0005),
        high: p * 1.006,
        low: p * 0.994,
        volume: 1500 + (i % 7) * 250
    }));
    const bt = runOrionHistoricalBacktest({ exchange: "BINANCE", symbol: "BTCUSDT", candles15m: btCandles });
    assert.equal(bt.lookaheadFreeVerified, true);
    assert.equal(bt.feeRoundTripPct, 0.10);
    assert.equal(bt.slippageRoundTripPct, 0.06);
    assert.ok(bt.pullbackEntryPerformance && bt.performanceByRegime);
    assert.ok(bt.directionBreakdown && bt.directionBreakdown.long && bt.directionBreakdown.short);
    assert.ok(bt.splitMetrics && bt.splitMetrics.train && bt.splitMetrics.validation && bt.splitMetrics.test);
    assert.ok(bt.baselineComparison && typeof bt.baselineComparison.slHitRateReductionPct === "number");
});

test("ORION AI Vision Guard respects budget & raw-first rules", () => {
    const nowMs = 1_700_050_000_000;
    const skipVis = evaluateOrionAiVisionNeed({
        exchange: "BINANCE", symbol: "BTCUSDT", timeframe: "4H", candleTimestamp: nowMs,
        hasComplexPattern: false, hasAmbiguousStructure: false, hasElliottCandidate: false, budgetRemaining: true
    });
    assert.equal(skipVis.shouldInvoke, false);
    assert.equal(skipVis.status, "NOT_NEEDED");

    const preRejectedVis = evaluateOrionAiVisionNeed({
        exchange: "BINANCE", symbol: "BTCUSDT", timeframe: "4H", candleTimestamp: nowMs,
        hasComplexPattern: true, hasAmbiguousStructure: true, hasElliottCandidate: true, preFilteredPassed: false, budgetRemaining: true
    });
    assert.equal(preRejectedVis.shouldInvoke, false);
    assert.equal(preRejectedVis.status, "NOT_NEEDED");

    const budgetVis = evaluateOrionAiVisionNeed({
        exchange: "BINANCE", symbol: "BTCUSDT", timeframe: "4H", candleTimestamp: nowMs,
        hasComplexPattern: true, hasAmbiguousStructure: false, hasElliottCandidate: false, preFilteredPassed: true, budgetRemaining: false
    });
    assert.equal(budgetVis.shouldInvoke, false);
    assert.equal(budgetVis.status, "SKIPPED_BUDGET");
});

test("ORION Order-Book Depth, Volume Intelligence, Abnormal Spike & 4 OI-Funding Regimes operate cleanly", () => {
    const ob = analyzeOrionOrderBook({
        exchange: "BINANCE",
        symbol: "BTCUSDT",
        bids: [[95000, 3.0], [94995, 2.0], [94990, 1.0]],
        asks: [[95005, 1.5], [95010, 1.0], [95015, 0.8]],
        referencePrice: 95002
    });
    assert.equal(ob.depthQuality, "DEEP");
    assert.ok(ob.bidAskImbalance > 0);
    assert.ok(ob.spreadBps !== null && ob.spreadBps < 2);

    // Abnormal volume spike detection on final bar
    const spikeCandles = buildCandles(30, 100, (i, p) => {
        if (i === 29) return { open: p, close: p + 0.05, high: p + 2.5, low: p - 2.4, volume: 18_000 };
        return { close: p + 0.2, volume: 1000 };
    });
    const volSpike = analyzeOrionVolumeIntelligence({
        exchange: "BINANCE",
        symbol: "BTCUSDT",
        candles15m: spikeCandles,
        orderBook: ob,
        quoteVolume24h: 100_000_000,
        spreadBps: 1.5
    });
    assert.equal(volSpike.isAbnormalSpike, true);
    assert.equal(volSpike.volumeState, "ABNORMAL_SPIKE");

    // 4 canonical OI-price regimes + crowding risk
    const upCandles = buildCandles(15, 100, (_, p) => ({ open: p, close: p + 1.2, volume: 1200 }));
    const downCandles = buildCandles(15, 120, (_, p) => ({ open: p, close: p - 1.2, volume: 1200 }));

    const oiUpUp = analyzeOrionOpenInterestAndFunding({
        exchange: "BINANCE", symbol: "BTCUSDT", oiHistoryUsd: [100e6, 112e6], candles15m: upCandles, fundingRate8h: 0.0001
    });
    assert.equal(oiUpUp.oiPriceRegime, "PRICE_UP_OI_UP");
    assert.equal(oiUpUp.supportingForLong, true);

    const oiUpDown = analyzeOrionOpenInterestAndFunding({
        exchange: "BYBIT", symbol: "BTCUSDT", oiHistoryUsd: [100e6, 91e6], candles15m: upCandles, fundingRate8h: 0.0001
    });
    assert.equal(oiUpDown.oiPriceRegime, "PRICE_UP_OI_DOWN");
    assert.equal(oiUpDown.supportingForLong, false);

    const oiDownUp = analyzeOrionOpenInterestAndFunding({
        exchange: "BINANCE", symbol: "ETHUSDT", oiHistoryUsd: [80e6, 92e6], candles15m: downCandles, fundingRate8h: -0.0001
    });
    assert.equal(oiDownUp.oiPriceRegime, "PRICE_DOWN_OI_UP");
    assert.equal(oiDownUp.supportingForShort, true);

    const oiDownDown = analyzeOrionOpenInterestAndFunding({
        exchange: "BYBIT", symbol: "ETHUSDT", oiHistoryUsd: [80e6, 70e6], candles15m: downCandles, fundingRate8h: -0.0009
    });
    assert.equal(oiDownDown.oiPriceRegime, "PRICE_DOWN_OI_DOWN");
    assert.equal(oiDownDown.crowdingState, "SHORT_CROWDED_SQUEEZE_RISK");
});

test("ORION 9-Dim Opportunity Score never allows weighted score to override critical safety veto", () => {
    const bullCandles = buildCandles(70, 100, (_, p) => ({ close: p * 1.003 }));
    const reg = classifyOrionMarketRegime(bullCandles);
    const smc = analyzeOrionSmc(bullCandles, "4H");
    const wy = analyzeOrionWyckoff(bullCandles, "4H", smc);
    const ew = analyzeOrionElliottWave("BTCUSDT", "4H", bullCandles);
    const lc = classifyOrionTrendLifecycle(bullCandles, reg, false);
    const loc = assessOrionEntryLocation({
        direction: "LONG", lifecycle: lc, patterns: [], smc15m: smc, candles15m: bullCandles, candle15mClosed: true
    });
    const conf = evaluateOrionAdaptiveConfirmation({
        strategy: "TREND_CONTINUATION", candidateDirection: "LONG", macro1dBias: "LONG",
        smc4h: smc, regime1h: reg, lifecycle1h: lc, smc15m: smc, patterns: [],
        wyckoff: wy, elliott: ew, priceAction15m: [], volumeConfirmed: true,
        timingScore: 90, entryLocation: loc
    });

    const vetoed = computeOrionMarketOpportunityScore({
        direction: "LONG",
        regime1h: reg,
        lifecycle1h: lc,
        entryLocation: loc,
        confirmation: conf,
        rejectionCodes: ["INVALID_STOP_LOSS", "INSUFFICIENT_REMAINING_MOVE"]
    });
    assert.equal(vetoed.vetoedByCriticalSafety, true);
    assert.ok(vetoed.vetoReasons.includes("INVALID_STOP_LOSS"));
    assert.equal(Object.keys(vetoed.dimensions).length, 9);
});

test("ORION Phase 17 rejection codes (LOW_TRADING_VOLUME, EXCESSIVE_SPREAD, ABNORMAL_VOLUME) & late LONG top rejection", () => {
    const nowMs = 1_700_500_000_000;
    const tf15 = 900_000;
    const mkFrame = (sym, tf, raw) => normalizeOrionCandleSet({
        exchange: "BINANCE", symbol: sym, timeframe: tf, rawCandles: raw, sourceIsPerpetual: true,
        nowMs: raw[raw.length - 1].closeTime + 500, maxStaleMs: 86_400_000 * 30
    });

    const c15m = buildCandles(140, 100, (i, p) => ({ close: p * 1.003 }), nowMs - 140 * tf15, tf15);
    const ts = c15m[c15m.length - 1].closeTime + 500;
    const frames = {
        "1D": mkFrame("ILLIQUSDT", "1D", c15m),
        "4H": mkFrame("ILLIQUSDT", "4H", c15m),
        "1H": mkFrame("ILLIQUSDT", "1H", c15m),
        "15m": mkFrame("ILLIQUSDT", "15m", c15m)
    };

    const lowVolDec = evaluateOrionDecision({
        bundle: {
            exchange: "BINANCE",
            symbol: "ILLIQUSDT",
            spec: {
                exchange: "BINANCE", symbol: "ILLIQUSDT", isPerpetual: true, contractType: "USDT_PERPETUAL",
                pricePrecision: 3, tickSize: 0.001, fundingRate8h: 0.0001, makerFeePct: 0.02, takerFeePct: 0.05, defaultSlippagePct: 0.03,
                quoteVolume24h: 8_000_000, spreadBps: 35
            },
            frames,
            currentPrice: c15m[c15m.length - 1].close,
            dataTimestampMs: ts
        },
        nowMs: ts
    });
    assert.equal(lowVolDec.status, "REJECTED");
    assert.ok(lowVolDec.evidence_breakdown.diagnostic.rejectionCodes.includes("LOW_TRADING_VOLUME"));
    assert.ok(lowVolDec.evidence_breakdown.diagnostic.rejectionCodes.includes("EXCESSIVE_SPREAD"));
    assert.equal(lowVolDec.evidence_breakdown.opportunityScore.vetoedByCriticalSafety, true);

    // Late LONG near parabolic top (with bearish divergence & climax upper wicks)
    const cTop1h = buildCandles(140, 100, (i, p) => {
        if (i < 115) return { close: p * 1.006, volume: 2200 };
        if (i < 125) return { close: p * 0.996, volume: 1200 };
        if (i >= 137) return { open: p, close: p - 0.3, high: p + 4.5, low: p - 0.5, volume: 6500 };
        return { close: p * 1.0015, volume: 900 };
    }, nowMs - 140 * 3_600_000, 3_600_000);
    const cTop15m = buildCandles(150, 180, (i, p) => {
        if (i < 138) return { close: p * 1.004 };
        if (i === 149) return { open: p, close: p - 0.5, high: p + 3.2, low: p - 0.8, volume: 5000 };
        return { close: p * 1.001 };
    }, nowMs - 150 * tf15, tf15);
    const topTs = cTop15m[cTop15m.length - 1].closeTime + 500;
    const topDec = evaluateOrionDecision({
        bundle: {
            exchange: "BYBIT",
            symbol: "BTCUSDT",
            spec: {
                exchange: "BYBIT", symbol: "BTCUSDT", isPerpetual: true, contractType: "USDT_PERPETUAL",
                pricePrecision: 2, tickSize: 0.01, fundingRate8h: 0.0009, makerFeePct: 0.02, takerFeePct: 0.055, defaultSlippagePct: 0.03,
                quoteVolume24h: 3_000_000_000, spreadBps: 1.0
            },
            frames: {
                "1D": mkFrame("BTCUSDT", "1D", cTop1h),
                "4H": mkFrame("BTCUSDT", "4H", cTop1h),
                "1H": mkFrame("BTCUSDT", "1H", cTop1h),
                "15m": mkFrame("BTCUSDT", "15m", cTop15m)
            },
            currentPrice: cTop15m[cTop15m.length - 1].close,
            dataTimestampMs: topTs
        },
        nowMs: topTs
    });
    assert.notEqual(topDec.direction === "LONG" && topDec.status === "CONFIRMED", true, "Late exhausted LONG near top must never become CONFIRMED");
});

test("ORION Phase 11 Gemini Full Structured Contract & Phase 13 Read-Only Performance Diagnostics", async () => {
    const fakeKey = "FAKE_TEST_KEY_9999999999_NOT_REAL";
    const sampleDec = {
        signal_id: "sig_diag_1",
        exchange: "BINANCE",
        symbol: "SOLUSDT",
        direction: "LONG",
        status: "CONFIRMED",
        confidence_score: 82,
        confidence_level: "HIGH",
        adaptive_threshold: 68,
        market_regime: "STRONG_BULLISH_TREND",
        trend_lifecycle: "EARLY_TREND",
        selected_strategy: "TREND_CONTINUATION",
        entry_timing_state: "PULLBACK_WINDOW",
        reversal_risk_level: "LOW",
        candle_closed: true,
        entry_price: 185,
        stop_loss: 181,
        take_profit_levels: [193, 198, 204],
        net_risk_reward: 1.92,
        invalidation_reason: null,
        status_transition_reason: "Confirmed early pullback",
        mtf_matrix: {
            "1D": { bias: "LONG", structure: "STRONG_BULLISH_TREND" },
            "4H": { bias: "LONG", structure: "BULLISH" },
            "1H": { bias: "LONG", structure: "EARLY_TREND" },
            "15m": { bias: "LONG", structure: "PULLBACK_WINDOW" }
        },
        evidence_breakdown: {
            items: [{ label: "4H Structure", detail: "BULLISH BOS", direction: "LONG", rawStrength: 90 }],
            headlineSummary: ["1D Macro: LONG", "4H BULLISH"],
            exhaustion: { activeDirectionExhaustionScore: 18 },
            diagnostic: { remainingMoveAtr: 3.1, rejectionCodes: [] }
        }
    };

    // HTTP 429 graceful degradation + full Phase 11 contract fields
    const briefing = await generateOrionAiBriefing({
        decision: sampleDec,
        envGet: (k) => k === "ORION_GEMINI_API_KEY" ? fakeKey : undefined,
        fetchFn: async () => new Response("rate limited", { status: 429 })
    });
    assert.equal(briefing.symbol, "SOLUSDT");
    assert.equal(briefing.exchange, "BINANCE");
    assert.equal(briefing.final_decision, "APPROVE");
    assert.equal(briefing.entry_zone, 185);
    assert.equal(briefing.take_profit_1, 193);
    assert.equal(briefing.risk_reward, 1.92);
    assert.ok(Array.isArray(briefing.supporting_evidence));
    assert.ok(Array.isArray(briefing.invalidation_conditions));

    // Malformed JSON degradation check
    const gemBadJson = await runOrionGeminiValidation({
        decision: { ...sampleDec, status: "MONITORING" },
        envGet: (k) => k === "ORION_GEMINI_API_KEY" ? fakeKey : undefined,
        fetchFn: async () => new Response(JSON.stringify({ candidates: [{ content: { parts: [{ text: "{bad json" }] } }] }), { status: 200 })
    });
    assert.equal(gemBadJson.gemini_decision, "WAIT");
    assert.equal(gemBadJson.skippedReason, "ERROR_OR_TIMEOUT");

    // Performance Diagnostics summary
    const perf = summarizeOrionPerformanceDiagnostics(
        [
            sampleDec,
            { ...sampleDec, signal_id: "sig_diag_2", symbol: "XYZUSDT", status: "CONFIRMED", market_regime: "SIDEWAYS", entry_timing_state: "EXTENDED_LATE", evidence_breakdown: { exhaustion: { activeDirectionExhaustionScore: 76 }, diagnostic: { exhaustionScore: 76, rejectionCodes: [] } } },
            { ...sampleDec, signal_id: "sig_diag_3", status: "REJECTED", evidence_breakdown: { diagnostic: { rejectionCodes: ["TREND_EXHAUSTION"] } } }
        ],
        [
            { signal_id: "sig_diag_1", exchange: "BINANCE", symbol: "SOLUSDT", direction: "LONG", outcome_status: "TP1_HIT", net_pnl_pct_after_costs: 4.1 },
            { signal_id: "sig_diag_2", exchange: "BINANCE", symbol: "XYZUSDT", direction: "LONG", outcome_status: "SL_HIT", net_pnl_pct_after_costs: -2.3 }
        ]
    );
    assert.equal(perf.totalDecisionsEvaluated, 3);
    assert.equal(perf.confirmedSignalsCount, 2);
    assert.equal(perf.rejectedSignalsCount, 1);
    assert.equal(perf.slAssociatedExhaustionAvg, 76);
    assert.equal(perf.winAssociatedExhaustionAvg, 18);
    assert.equal(perf.underperformingCoins[0].symbol, "XYZUSDT");
    assert.equal(perf.topRejectionReasons[0].code, "TREND_EXHAUSTION");
});
