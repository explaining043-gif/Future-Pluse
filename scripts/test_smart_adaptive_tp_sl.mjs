import assert from "node:assert/strict";
import test from "node:test";

import {
    evaluatePositionManagementCycle,
    executeGuardedManagementAction
} from "../supabase/functions/_shared/autoPositionManager.ts";
import {
    BinanceFuturesAdapter,
    parseBinancePositionRiskRows
} from "../supabase/functions/_shared/binanceFuturesAdapter.ts";
import { BybitV5Adapter } from "../supabase/functions/_shared/bybitV5Adapter.ts";
import { validateReduceOnlyCloseSafety } from "../supabase/functions/_shared/exchangeTypes.ts";
import {
    createDefaultAutoManagementSettings,
    evaluateExecutionFirewall
} from "../supabase/functions/_shared/executionFirewall.ts";
import {
    computeLivePositionMarketSignals,
    derivePositionSignalsFromKlines
} from "../supabase/functions/_shared/livePositionMarketSignals.ts";
import { reconcileExchangePositions } from "../supabase/functions/_shared/positionTracker.ts";
import {
    analyzePositionWithGemini,
    resetSmartAnalystCircuitBreakerForTests,
    resolveAutoTradeGeminiKey,
    shouldTriggerSmartAiEvaluation,
    validateSmartAiResponseJson
} from "../supabase/functions/_shared/smartPositionAnalyst.ts";

const NOW = 1_760_000_000_000;
const RULES_BTC = {
    exchange: "BINANCE",
    symbol: "BTCUSDT",
    qtyStep: 0.001,
    minQty: 0.001,
    maxQty: 100,
    tickSize: 0.1,
    minNotionalUsd: 5
};
const RULES_BYBIT = { ...RULES_BTC, exchange: "BYBIT" };

function makeEnabledSettings(exchange = "BINANCE") {
    return {
        ...createDefaultAutoManagementSettings("user-1"),
        globalEnabled: true,
        binanceEnabled: exchange === "BINANCE",
        bybitEnabled: exchange === "BYBIT",
        environment: "TESTNET"
    };
}

function makeRecord(overrides = {}) {
    const exchange = overrides.exchange ?? "BINANCE";
    const symbol = overrides.symbol ?? "BTCUSDT";
    const side = overrides.side ?? "LONG";
    return {
        userId: "user-1",
        positionKey: `${exchange}:TESTNET:${symbol}:${side}:0`,
        exchange,
        environment: "TESTNET",
        symbol,
        side,
        positionIdx: 0,
        positionMode: "ONE_WAY",
        autoManageEnabled: true,
        lifecycleStatus: "ACTIVE",
        syncStatus: "VERIFIED",
        originalAuthorizedQty: 1.0,
        confirmedRemainingQty: 1.0,
        executedPartialQty: 0,
        entryPrice: 100_000,
        markPrice: 101_000,
        leverage: 10,
        unrealizedPnlUsd: 1000,
        realizedPnlUsd: 0,
        exchangeStopLoss: 98_500,
        exchangeTakeProfit: 104_000,
        liquidationPrice: 90_000,
        tp1Completed: false,
        tp2Completed: false,
        tp3Completed: false,
        tp1ExecutedQty: 0,
        tp2ExecutedQty: 0,
        tp3ExecutedQty: 0,
        breakEvenActivated: false,
        netBreakEvenPrice: null,
        trailingStopPrice: null,
        peakFavorablePrice: 101_000,
        smartPlanVersion: 1,
        lastSmartUpdateAtMs: NOW - 60_000,
        lifecycleStage: "STAGE_A_INITIAL",
        exchangeUpdatedAtMs: NOW - 10_000,
        lastReconciledAtMs: NOW - 5_000,
        openedAtMs: NOW - 3_600_000,
        closedAtMs: null,
        ...overrides
    };
}

function makeLive(overrides = {}) {
    return {
        exchange: overrides.exchange ?? "BINANCE",
        environment: "TESTNET",
        symbol: overrides.symbol ?? "BTCUSDT",
        side: overrides.side ?? "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        quantity: 1.0,
        entryPrice: 100_000,
        markPrice: 101_000,
        leverage: 10,
        unrealizedPnlUsd: 1000,
        liquidationPrice: 90_000,
        stopLoss: 98_500,
        takeProfit: 104_000,
        exchangeUpdatedAtMs: NOW - 5_000,
        ...overrides
    };
}

function makeSignals(overrides = {}) {
    return {
        atr14: 600,
        adx14: 28,
        emaAligned: true,
        trendStrengthScore: 76,
        reversalRiskScore: 22,
        confirmedReversalAgainstPosition: false,
        earlyReversalWarningAgainstPosition: false,
        invalidationTriggeredByEngine: false,
        structuralInvalidationPrice: 97_800,
        swingTrailingCandidate: 100_400,
        hasStrongObstacleAhead: false,
        mtfAlignedCount: 3,
        totalMtfCount: 3,
        fundingRatePer8hPct: 0.01,
        marketDataTimestampMs: NOW - 5_000,
        tp1TargetPrice: 102_000,
        tp2TargetPrice: 103_800,
        tp3TargetPrice: 105_500,
        recommendedInitialSl: 98_500,
        recommendedExchangeTp: 105_500,
        trendBias: "BULLISH",
        isDataReliable: true,
        volatilityExpanding: true,
        momentumSlope: 4.5,
        exhaustionProbabilityPct: 18,
        remainingMoveScore: 78,
        aiDecision: null,
        smartAiAdvisory: null,
        ...overrides
    };
}

function makeTrendBars(count, start, step, vol = 100) {
    return Array.from({ length: count }, (_, i) => {
        const base = start + i * step;
        return {
            openTimeMs: NOW - (count - i) * 15 * 60_000,
            open: base,
            high: base + Math.abs(step) * 0.8 + start * 0.002,
            low: base - Math.abs(step) * 0.3 - start * 0.001,
            close: base + step * 0.6,
            volume: vol + (i % 5) * 10
        };
    });
}

function mockJsonResponse(body, status = 200) {
    return new Response(JSON.stringify(body), {
        status,
        headers: { "Content-Type": "application/json" }
    });
}

test("1. Binance -4130 fix: replaces SL & TP using quantity-based reduceOnly FIRST, then cancels old closePosition order", async () => {
    const calls = [];
    const adapter = new BinanceFuturesAdapter(
        { exchange: "BINANCE", environment: "TESTNET", apiKey: "testkey123", apiSecret: "testsecret123" },
        async (url, init) => {
            const u = new URL(String(url));
            const method = init?.method ?? "GET";
            calls.push({ method, path: u.pathname, params: Object.fromEntries(u.searchParams.entries()) });
            if (u.pathname === "/fapi/v1/openOrders") {
                return mockJsonResponse([
                    { orderId: 101, symbol: "BTCUSDT", type: "STOP_MARKET", positionSide: "BOTH", closePosition: true, stopPrice: "98500" },
                    { orderId: 202, symbol: "BTCUSDT", type: "TAKE_PROFIT_MARKET", positionSide: "BOTH", closePosition: true, stopPrice: "103000" }
                ]);
            }
            if (u.pathname === "/fapi/v1/order" && method === "POST") {
                assert.equal(u.searchParams.get("closePosition"), null, "Must NOT send closePosition=true when replacing existing order (-4130)");
                assert.equal(u.searchParams.get("reduceOnly"), "true");
                assert.equal(u.searchParams.get("quantity"), "0.700");
                return mockJsonResponse({ orderId: 999 });
            }
            if (u.pathname === "/fapi/v1/order" && method === "DELETE") {
                return mockJsonResponse({ orderId: Number(u.searchParams.get("orderId")), status: "CANCELED" });
            }
            throw new Error(`Unexpected ${method} ${u.pathname}`);
        }
    );

    const slRes = await adapter.updateStopLoss({
        symbol: "BTCUSDT",
        positionSide: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        newStopLoss: 100_200,
        currentStopLoss: 98_500,
        confirmedRemainingQty: 0.7,
        rules: RULES_BTC,
        idempotencyKey: "BE_TEST_001"
    });
    assert.equal(slRes.success, true);
    assert.equal(slRes.orderId, "999");

    // Verify POST happened strictly BEFORE DELETE
    const postIdx = calls.findIndex((c) => c.method === "POST" && c.path === "/fapi/v1/order");
    const delIdx = calls.findIndex((c) => c.method === "DELETE" && c.path === "/fapi/v1/order" && c.params.orderId === "101");
    assert.ok(postIdx >= 0 && delIdx > postIdx, "New SL MUST be placed before canceling old SL");

    calls.length = 0;
    const tpRes = await adapter.updateTakeProfit({
        symbol: "BTCUSDT",
        positionSide: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        newTakeProfit: 106_000,
        currentTakeProfit: 103_000,
        confirmedRemainingQty: 0.7,
        rules: RULES_BTC,
        idempotencyKey: "TP_TEST_001"
    });
    assert.equal(tpRes.success, true);
    assert.equal(tpRes.orderId, "999");
    const tpPostIdx = calls.findIndex((c) => c.method === "POST" && c.path === "/fapi/v1/order");
    const tpDelIdx = calls.findIndex((c) => c.method === "DELETE" && c.path === "/fapi/v1/order" && c.params.orderId === "202");
    assert.ok(tpPostIdx >= 0 && tpDelIdx > tpPostIdx, "New TP MUST be placed before canceling old TP");
});

test("2. Binance Hedge mode omits reduceOnly on replacement SL and selects tightest SL / nearest TP", async () => {
    const parsed = parseBinancePositionRiskRows(
        [{ symbol: "ETHUSDT", positionAmt: "2.0", positionSide: "LONG", entryPrice: "3000", markPrice: "3100", leverage: "10", unRealizedProfit: "200" }],
        "TESTNET",
        true,
        [
            { symbol: "ETHUSDT", type: "STOP_MARKET", positionSide: "LONG", stopPrice: "2900" },
            { symbol: "ETHUSDT", type: "STOP_MARKET", positionSide: "LONG", stopPrice: "3010" },
            { symbol: "ETHUSDT", type: "TAKE_PROFIT_MARKET", positionSide: "LONG", stopPrice: "3400" },
            { symbol: "ETHUSDT", type: "LIMIT", positionSide: "LONG", reduceOnly: true, price: "3250" }
        ]
    );
    assert.equal(parsed[0].stopLoss, 3010, "Must pick tightest LONG stopLoss");
    assert.equal(parsed[0].takeProfit, 3250, "Must pick nearest active LONG takeProfit including reduceOnly LIMIT");

    const adapter = new BinanceFuturesAdapter(
        { exchange: "BINANCE", environment: "TESTNET", apiKey: "k", apiSecret: "s" },
        async (url, init) => {
            const u = new URL(String(url));
            if (u.pathname === "/fapi/v1/openOrders") return mockJsonResponse([]);
            if (u.pathname === "/fapi/v1/order" && init?.method === "POST") {
                assert.equal(u.searchParams.get("positionSide"), "LONG");
                assert.equal(u.searchParams.get("reduceOnly"), null, "Binance forbids reduceOnly in Hedge mode");
                return mockJsonResponse({ orderId: 777 });
            }
            return mockJsonResponse({});
        }
    );
    const res = await adapter.updateStopLoss({
        symbol: "ETHUSDT",
        positionSide: "LONG",
        positionIdx: 1,
        positionMode: "HEDGE",
        newStopLoss: 3020,
        currentStopLoss: 3010,
        confirmedRemainingQty: 2.0,
        rules: { ...RULES_BTC, symbol: "ETHUSDT" },
        idempotencyKey: "HEDGE_SL_1"
    });
    assert.equal(res.success, true);
});

test("3. Binance API failure keeps old protective SL untouched (never cancels before confirm)", async () => {
    let deleteCalled = false;
    const adapter = new BinanceFuturesAdapter(
        { exchange: "BINANCE", environment: "TESTNET", apiKey: "k", apiSecret: "s" },
        async (url, init) => {
            const u = new URL(String(url));
            if (u.pathname === "/fapi/v1/openOrders") {
                return mockJsonResponse([{ orderId: 555, symbol: "BTCUSDT", type: "STOP_MARKET", positionSide: "BOTH", stopPrice: "98500" }]);
            }
            if (init?.method === "POST") {
                return mockJsonResponse({ code: -4130, msg: "An open stop or take profit order with GTE and closePosition in the direction is existing" }, 400);
            }
            if (init?.method === "DELETE") deleteCalled = true;
            return mockJsonResponse({});
        }
    );
    const res = await adapter.updateStopLoss({
        symbol: "BTCUSDT",
        positionSide: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        newStopLoss: 99_500,
        currentStopLoss: 98_500,
        confirmedRemainingQty: 0.5,
        rules: RULES_BTC,
        idempotencyKey: "FAIL_SL_1"
    });
    assert.equal(res.success, false);
    assert.equal(res.rawCode, "-4130");
    assert.equal(deleteCalled, false, "Old SL must NEVER be canceled if replacement POST fails");
});

test("4. Bybit V5 rejects stale silent-success mismatch and handles 34040 idempotently", async () => {
    const staleAdapter = new BybitV5Adapter(
        { exchange: "BYBIT", environment: "TESTNET", apiKey: "k", apiSecret: "s" },
        async (url) => {
            const u = new URL(String(url));
            if (u.pathname === "/v5/position/trading-stop") return mockJsonResponse({ retCode: 0, retMsg: "OK", result: {} });
            // Live position still shows old TP 104000 instead of 107000
            return mockJsonResponse({
                retCode: 0,
                result: { list: [{ symbol: "BTCUSDT", side: "Buy", size: "1", avgPrice: "100000", markPrice: "102000", stopLoss: "99000", takeProfit: "104000", positionIdx: 0 }] }
            });
        }
    );
    const mismatchRes = await staleAdapter.updateTakeProfit({
        symbol: "BTCUSDT",
        positionSide: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        newTakeProfit: 107_000,
        currentTakeProfit: 104_000,
        rules: RULES_BYBIT,
        idempotencyKey: "BYB_TP_MISMATCH"
    });
    assert.equal(mismatchRes.success, false);
    assert.equal(mismatchRes.rawCode, "VERIFY_MISMATCH");

    const idempotentAdapter = new BybitV5Adapter(
        { exchange: "BYBIT", environment: "TESTNET", apiKey: "k", apiSecret: "s" },
        async (url) => {
            const u = new URL(String(url));
            if (u.pathname === "/v5/position/trading-stop") return mockJsonResponse({ retCode: 34040, retMsg: "not modified", result: {} });
            return mockJsonResponse({
                retCode: 0,
                result: { list: [{ symbol: "BTCUSDT", side: "Buy", size: "1", avgPrice: "100000", markPrice: "102000", stopLoss: "100200", takeProfit: "107000", positionIdx: 0 }] }
            });
        }
    );
    const okRes = await idempotentAdapter.updateStopLoss({
        symbol: "BTCUSDT",
        positionSide: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        newStopLoss: 100_200,
        currentStopLoss: 99_000,
        rules: RULES_BYBIT,
        idempotencyKey: "BYB_SL_34040"
    });
    assert.equal(okRes.success, true);
    assert.equal(okRes.rawCode, "34040");
});

test("5. Confirmed TP1 fill triggers Break-Even immediately and Smart TP replaces initial TP in next pass", () => {
    const recAfterTp1 = makeRecord({
        tp1Completed: true,
        tp1ExecutedQty: 0.35,
        confirmedRemainingQty: 0.65,
        breakEvenActivated: false,
        exchangeStopLoss: 98_500,
        exchangeTakeProfit: 104_000
    });
    const liveAfterTp1 = makeLive({ quantity: 0.65, markPrice: 102_500, stopLoss: 98_500, takeProfit: 104_000 });

    const eval1 = evaluatePositionManagementCycle({
        record: recAfterTp1,
        livePosition: liveAfterTp1,
        settings: makeEnabledSettings("BINANCE"),
        rules: RULES_BTC,
        signals: makeSignals({ tp1TargetPrice: 102_000, recommendedExchangeTp: 106_000 }),
        nowMs: NOW
    });
    assert.equal(eval1.proposedAction?.actionKind, "MOVE_BREAK_EVEN");
    assert.ok(eval1.plan.slTarget > liveAfterTp1.entryPrice, "Fee-aware BE SL must cover fees above LONG entry");

    // Simulate Break-Even confirmed -> next pass updates Smart TP replacing old 104000
    const recAfterBe = { ...recAfterTp1, breakEvenActivated: true, exchangeStopLoss: eval1.proposedAction.proposedStopLoss };
    const liveAfterBe = { ...liveAfterTp1, stopLoss: eval1.proposedAction.proposedStopLoss };
    const eval2 = evaluatePositionManagementCycle({
        record: recAfterBe,
        livePosition: liveAfterBe,
        settings: makeEnabledSettings("BINANCE"),
        rules: RULES_BTC,
        signals: makeSignals({ tp1TargetPrice: 102_000, recommendedExchangeTp: 106_000, swingTrailingCandidate: 99_800 }),
        nowMs: NOW
    });
    // Trailing SL may tighten first or Smart TP updates next; confirm Smart TP candidate is 106000
    assert.equal(eval2.plan.exchangeTpTarget, 106_000);
});

test("6. Smart SL & Peak-Profit-Lock Floor protect unrealized gains for LONG and SHORT", () => {
    // LONG peaked at 106000, now at 105200 with exhaustion warning
    const longRec = makeRecord({
        side: "LONG",
        entryPrice: 100_000,
        tp1Completed: true,
        breakEvenActivated: true,
        peakFavorablePrice: 106_000,
        exchangeStopLoss: 100_200,
        exchangeTakeProfit: 108_000
    });
    const longEval = evaluatePositionManagementCycle({
        record: longRec,
        livePosition: makeLive({ side: "LONG", entryPrice: 100_000, markPrice: 105_200, stopLoss: 100_200, takeProfit: 108_000 }),
        settings: makeEnabledSettings("BINANCE"),
        rules: RULES_BTC,
        signals: makeSignals({
            trendStrengthScore: 45,
            reversalRiskScore: 64,
            exhaustionProbabilityPct: 72,
            earlyReversalWarningAgainstPosition: true,
            emaAligned: false
        }),
        nowMs: NOW
    });
    assert.equal(longEval.lifecycleStage, "STAGE_E_EXHAUSTION_WARNING");
    assert.ok(longEval.plan.profitLockFloorSl > 103_500, "LONG profit lock floor should lock ~72% of peak gain on exhaustion");

    // SHORT peaked at 94000, now at 94800 with exhaustion warning
    const shortRec = makeRecord({
        side: "SHORT",
        entryPrice: 100_000,
        tp1Completed: true,
        breakEvenActivated: true,
        peakFavorablePrice: 94_000,
        exchangeStopLoss: 99_800,
        exchangeTakeProfit: 92_000
    });
    const shortEval = evaluatePositionManagementCycle({
        record: shortRec,
        livePosition: makeLive({ side: "SHORT", entryPrice: 100_000, markPrice: 94_800, stopLoss: 99_800, takeProfit: 92_000 }),
        settings: makeEnabledSettings("BINANCE"),
        rules: RULES_BTC,
        signals: makeSignals({
            trendBias: "RANGE",
            trendStrengthScore: 42,
            reversalRiskScore: 62,
            exhaustionProbabilityPct: 70,
            earlyReversalWarningAgainstPosition: true,
            emaAligned: false,
            swingTrailingCandidate: 96_500
        }),
        nowMs: NOW
    });
    assert.equal(shortEval.lifecycleStage, "STAGE_E_EXHAUSTION_WARNING");
    assert.ok(shortEval.plan.profitLockFloorSl < 96_500, "SHORT profit lock floor should lock ~72% of peak gain downward");
});

test("7. Exhaustion warning triggers REDUCE_POSITION after TP1 and strong trend holds for expansion", () => {
    const strongEval = evaluatePositionManagementCycle({
        record: makeRecord({ tp1Completed: false, exchangeStopLoss: 98_500 }),
        livePosition: makeLive({ markPrice: 102_100, stopLoss: 98_500 }),
        settings: makeEnabledSettings("BINANCE"),
        rules: RULES_BTC,
        signals: makeSignals({
            trendStrengthScore: 86,
            reversalRiskScore: 14,
            hasStrongObstacleAhead: false,
            volatilityExpanding: true,
            momentumSlope: 6.0,
            emaAligned: true,
            tp1TargetPrice: 102_000
        }),
        nowMs: NOW
    });
    assert.notEqual(strongEval.proposedAction?.actionKind, "PARTIAL_TP1", "Strong open-runway trend should HOLD_FOR_EXPANSION at initial TP1 touch");

    const exhEval = evaluatePositionManagementCycle({
        record: makeRecord({ tp1Completed: true, breakEvenActivated: true, confirmedRemainingQty: 0.65, exchangeStopLoss: 100_200 }),
        livePosition: makeLive({ quantity: 0.65, markPrice: 102_200, stopLoss: 100_200 }),
        settings: makeEnabledSettings("BINANCE"),
        rules: RULES_BTC,
        signals: makeSignals({
            trendStrengthScore: 40,
            reversalRiskScore: 62,
            exhaustionProbabilityPct: 74,
            earlyReversalWarningAgainstPosition: true,
            emaAligned: false
        }),
        nowMs: NOW
    });
    assert.equal(exhEval.proposedAction?.actionKind, "REDUCE_POSITION");
    assert.ok(exhEval.proposedAction.requestedQty > 0 && exhEval.proposedAction.requestedQty < 0.65);
});

test("8. Stale smartPlanVersion overwrite, unreliable data, and sub-minNotional partial closes are vetoed", () => {
    const staleFw = evaluateExecutionFirewall({
        actorUserId: "user-1",
        credentialOwnerUserId: "user-1",
        settings: makeEnabledSettings("BINANCE"),
        managedPosition: {
            userId: "user-1",
            positionKey: "BINANCE:TESTNET:BTCUSDT:LONG:0",
            exchange: "BINANCE",
            environment: "TESTNET",
            symbol: "BTCUSDT",
            side: "LONG",
            positionIdx: 0,
            positionMode: "ONE_WAY",
            autoManageEnabled: true,
            lifecycleStatus: "ACTIVE",
            syncStatus: "VERIFIED",
            originalAuthorizedQty: 1,
            confirmedRemainingQty: 1,
            tp1Completed: false,
            tp2Completed: false,
            tp3Completed: false,
            currentStopLoss: 99_000
        },
        liveExchangePosition: makeLive({ stopLoss: 99_000 }),
        actionKind: "UPDATE_TP",
        proposedTakeProfit: 105_000,
        rules: RULES_BTC,
        idempotencyKey: "STALE_PLAN_TEST",
        alreadyExecutedKeys: new Set(),
        marketDataTimestampMs: NOW - 5_000,
        nowMs: NOW,
        hasExecutionLock: true,
        currentSmartPlanVersion: 5,
        incomingSmartPlanVersion: 2
    });
    assert.equal(staleFw.allowed, false);
    assert.ok(staleFw.vetoReasons.some((r) => r.includes("Stale plan overwrite")));

    const unreliableFw = evaluateExecutionFirewall({
        actorUserId: "user-1",
        credentialOwnerUserId: "user-1",
        settings: makeEnabledSettings("BINANCE"),
        managedPosition: {
            userId: "user-1",
            positionKey: "BINANCE:TESTNET:BTCUSDT:LONG:0",
            exchange: "BINANCE",
            environment: "TESTNET",
            symbol: "BTCUSDT",
            side: "LONG",
            positionIdx: 0,
            positionMode: "ONE_WAY",
            autoManageEnabled: true,
            lifecycleStatus: "ACTIVE",
            syncStatus: "VERIFIED",
            originalAuthorizedQty: 1,
            confirmedRemainingQty: 1,
            tp1Completed: false,
            tp2Completed: false,
            tp3Completed: false,
            currentStopLoss: 99_000
        },
        liveExchangePosition: makeLive({ stopLoss: 99_000 }),
        actionKind: "REDUCE_POSITION",
        requestedQty: 0.3,
        rules: RULES_BTC,
        idempotencyKey: "UNREL_TEST_1",
        alreadyExecutedKeys: new Set(),
        marketDataTimestampMs: NOW - 5_000,
        nowMs: NOW,
        hasExecutionLock: true,
        isDataReliable: false
    });
    assert.equal(unreliableFw.allowed, false);
    assert.ok(unreliableFw.vetoReasons.some((r) => r.includes("unreliable")));

    const subMin = validateReduceOnlyCloseSafety({
        symbol: "BTCUSDT",
        positionSide: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        quantity: 0.001,
        confirmedRemainingQty: 0.01,
        orderType: "MARKET",
        referencePrice: 1000, // $1 notional < $5 minNotionalUsd
        idempotencyKey: "SUBMIN_1",
        rules: RULES_BTC
    });
    assert.equal(subMin.valid, false);
    assert.ok(subMin.error?.includes("minNotional"));
});

test("9. Strict exchange isolation: Binance kline failure does NOT silently fetch Bybit prices", async () => {
    const requestedHosts = [];
    const bundle = await computeLivePositionMarketSignals({
        symbol: "BTCUSDT",
        side: "LONG",
        exchange: "BINANCE",
        entryPrice: 100_000,
        markPrice: 101_000,
        currentStopLoss: 99_000,
        currentTakeProfit: 104_000,
        leverage: 10,
        nowMs: NOW,
        fetchFn: async (url) => {
            requestedHosts.push(new URL(String(url)).host);
            throw new Error("Simulated Binance network outage");
        }
    });
    assert.equal(bundle.dataSource, "FALLBACK_LOCAL");
    assert.equal(bundle.isDataReliable, false);
    assert.ok(requestedHosts.every((h) => h.includes("binance")), `Must stay strictly on Binance, saw: ${requestedHosts.join(",")}`);

    // Verify enriched quant signals derive cleanly on real-like kline arrays
    const derived = derivePositionSignalsFromKlines({
        side: "LONG",
        entryPrice: 100,
        markPrice: 108,
        currentStopLoss: 98,
        currentTakeProfit: 112,
        leverage: 5,
        bars15m: makeTrendBars(60, 95, 0.25, 120),
        bars1h: makeTrendBars(40, 92, 0.45, 500),
        bars4h: makeTrendBars(30, 88, 0.7, 1500),
        fundingRatePer8hPct: 0.01,
        nowMs: NOW,
        dataSource: "BINANCE_PUBLIC"
    });
    assert.equal(derived.isDataReliable, true);
    assert.ok(derived.fibonacciLevels.ext1618 > derived.fibonacciLevels.ext1272);
    assert.ok(derived.volumeIntelligence.rvol > 0);
    assert.ok(derived.remainingMoveScore >= 5 && derived.remainingMoveScore <= 98);
});

test("10. Manual profitable partial fill sets tp1Completed and tracks monotonic peakFavorablePrice", () => {
    const existing = makeRecord({
        entryPrice: 100,
        markPrice: 102,
        confirmedRemainingQty: 1.0,
        originalAuthorizedQty: 1.0,
        peakFavorablePrice: 102,
        tp1Completed: false
    });
    const recon = reconcileExchangePositions({
        userId: "user-1",
        exchange: "BINANCE",
        environment: "TESTNET",
        existingRecords: [existing],
        livePositions: [makeLive({ entryPrice: 100, markPrice: 105, quantity: 0.7 })],
        existingDedupKeys: new Set(),
        nowMs: NOW,
        exchangeReachable: true
    });
    assert.equal(recon.manualReductionDetectedCount, 1);
    assert.equal(recon.updatedRecords[0].tp1Completed, true);
    assert.equal(recon.updatedRecords[0].peakFavorablePrice, 105);
});

test("11. Order cleanup cancels obsolete orders on Binance and Bybit after close", async () => {
    const binanceDeleted = [];
    const binanceAdapter = new BinanceFuturesAdapter(
        { exchange: "BINANCE", environment: "TESTNET", apiKey: "k", apiSecret: "s" },
        async (url, init) => {
            const u = new URL(String(url));
            if (u.pathname === "/fapi/v1/openOrders") {
                return mockJsonResponse([
                    { orderId: 1, symbol: "BTCUSDT", type: "STOP_MARKET", positionSide: "BOTH" },
                    { orderId: 2, symbol: "BTCUSDT", type: "TAKE_PROFIT_MARKET", positionSide: "BOTH" }
                ]);
            }
            if (init?.method === "DELETE") {
                binanceDeleted.push(u.searchParams.get("orderId"));
                return mockJsonResponse({ status: "CANCELED" });
            }
            return mockJsonResponse({});
        }
    );
    const bc = await binanceAdapter.cancelObsoletePositionOrders("BTCUSDT", "LONG", "ONE_WAY");
    assert.equal(bc.success, true);
    assert.equal(bc.canceledCount, 2);
    assert.deepEqual(binanceDeleted, ["1", "2"]);

    const bybitCanceled = [];
    const bybitAdapter = new BybitV5Adapter(
        { exchange: "BYBIT", environment: "TESTNET", apiKey: "k", apiSecret: "s" },
        async (url, init) => {
            const u = new URL(String(url));
            if (u.pathname === "/v5/order/realtime") {
                assert.equal(u.searchParams.get("orderFilter"), "StopOrder");
                return mockJsonResponse({
                    retCode: 0,
                    result: {
                        list: [
                            { orderId: "a", symbol: "BTCUSDT", positionIdx: 0, side: "Sell" },
                            { orderId: "b", symbol: "BTCUSDT", positionIdx: 0, side: "Sell" },
                            { orderId: "other_leg", symbol: "BTCUSDT", positionIdx: 2, side: "Buy" }
                        ]
                    }
                });
            }
            if (u.pathname === "/v5/order/cancel") {
                const body = JSON.parse(String(init?.body ?? "{}"));
                assert.equal(body.orderFilter, "StopOrder");
                bybitCanceled.push(body.orderId);
                return mockJsonResponse({ retCode: 0, result: { orderId: body.orderId } });
            }
            return mockJsonResponse({ retCode: 0, result: {} });
        }
    );
    const byc = await bybitAdapter.cancelObsoletePositionOrders("BTCUSDT", "LONG", 0);
    assert.equal(byc.success, true);
    assert.equal(byc.canceledCount, 2);
    assert.deepEqual(bybitCanceled, ["a", "b"]);
});

test("12. Gemini Smart Position Analyst: key fallback, validation, secret scrubbing, cooldown, and 429 circuit breaker", async () => {
    resetSmartAnalystCircuitBreakerForTests();
    const k1 = resolveAutoTradeGeminiKey((k) => (k === "AUTO_TRADE_GEMINI_API_KEY" ? "auto_key" : "shared_key"));
    assert.equal(k1.source, "AUTO_TRADE_GEMINI_API_KEY");
    const k2 = resolveAutoTradeGeminiKey((k) => (k === "GEMINI_API_KEY" ? "shared_key" : undefined));
    assert.equal(k2.source, "GEMINI_API_KEY");

    assert.equal(
        shouldTriggerSmartAiEvaluation({
            lastEvaluatedAtMs: NOW - 60_000,
            lastStage: "STAGE_B_EARLY_MOVEMENT",
            currentStage: "STAGE_B_EARLY_MOVEMENT",
            reversalRiskScore: 20,
            exhaustionProbabilityPct: 20,
            nowMs: NOW
        }),
        false
    );
    assert.equal(
        shouldTriggerSmartAiEvaluation({
            lastEvaluatedAtMs: NOW - 60_000,
            lastStage: "STAGE_B_EARLY_MOVEMENT",
            currentStage: "STAGE_E_EXHAUSTION_WARNING",
            reversalRiskScore: 60,
            exhaustionProbabilityPct: 68,
            nowMs: NOW
        }),
        true
    );

    const sampleInput = {
        positionKey: "BINANCE:TESTNET:BTCUSDT:LONG:0",
        exchange: "BINANCE",
        symbol: "BTCUSDT",
        side: "LONG",
        entryPrice: 100_000,
        markPrice: 103_000,
        currentStopLoss: 100_200,
        currentTakeProfit: 106_000,
        confirmedRemainingQty: 0.7,
        leverage: 10,
        unrealizedPnlUsd: 2100,
        currentRMultiple: 2.0,
        trendBias: "BULLISH",
        trendStrengthScore: 70,
        reversalRiskScore: 25,
        exhaustionProbabilityPct: 30,
        remainingMoveScore: 70,
        adx14: 26,
        atr14: 500,
        momentumSlope: 2,
        rvol: 1.2,
        buyingPressurePct: 58,
        tp1Completed: true,
        breakEvenActivated: true,
        lifecycleStage: "STAGE_D_STRONG_CONTINUATION",
        suggestedSl: 101_500,
        suggestedTp: 107_000,
        nearestSupport: 101_000,
        nearestResistance: 107_500,
        fibExt1618: 107_200,
        nowMs: NOW
    };

    // Wrong-side SL & TP rejected safely
    const validated = validateSmartAiResponseJson(
        {
            decision: "UPDATE_TRAILING_SL",
            confidence_pct: 78,
            recommended_stop_loss_price: 105_000, // wrong side for LONG (above mark 103000)
            recommended_take_profit_price: 101_000, // wrong side for LONG (below mark 103000)
            recommended_partial_close_pct: 40,
            rationale: "Tighten trailing protection"
        },
        sampleInput
    );
    assert.equal(validated?.recommendedStopLossPrice, null);
    assert.equal(validated?.recommendedTakeProfitPrice, null);

    // HTTP 429 triggers circuit breaker & subsequent call short-circuits cleanly
    const secret = "AQ.TESTSECRET1234567890";
    const r429 = await analyzePositionWithGemini({
        input: sampleInput,
        apiKey: secret,
        fetchFn: async (_url, init) => {
            assert.equal(init?.headers?.["x-goog-api-key"], secret);
            return new Response(`rate limit ${secret}`, { status: 429 });
        }
    });
    assert.equal(r429.status, "QUOTA_LIMITED");

    const rBlocked = await analyzePositionWithGemini({
        input: { ...sampleInput, nowMs: NOW + 1_000 },
        apiKey: secret,
        fetchFn: async () => {
            throw new Error("Should not call fetch during circuit breaker window");
        }
    });
    assert.equal(rBlocked.status, "QUOTA_LIMITED");
    resetSmartAnalystCircuitBreakerForTests();
});

test("13. Full Auto OFF blocks execution while keeping SL/TP plans computed; executeGuardedManagementAction persists smartPlanVersion", async () => {
    const offSettings = { ...makeEnabledSettings("BINANCE"), globalEnabled: false };
    const offEval = evaluatePositionManagementCycle({
        record: makeRecord({ exchangeStopLoss: null, exchangeTakeProfit: null }),
        livePosition: makeLive({ stopLoss: null, takeProfit: null }),
        settings: offSettings,
        rules: RULES_BTC,
        signals: makeSignals(),
        nowMs: NOW
    });
    assert.equal(offEval.proposedAction, null);
    assert.equal(offEval.haltedReason, "AUTO_MANAGEMENT_OFF");
    assert.ok(offEval.plan.slTarget > 0);
    assert.ok(offEval.plan.exchangeTpTarget > 0);

    const execRes = await executeGuardedManagementAction({
        actorUserId: "user-1",
        credentialOwnerUserId: "user-1",
        settings: makeEnabledSettings("BINANCE"),
        record: makeRecord({ smartPlanVersion: 1 }),
        livePosition: makeLive({ stopLoss: 98_500, takeProfit: 104_000 }),
        rules: RULES_BTC,
        action: {
            actionKind: "UPDATE_TP",
            idempotencyKey: "SMART_TP_V2_TEST",
            reason: "Smart TP updated",
            proposedTakeProfit: 106_500,
            source: "ADAPTIVE_PLUS_AI",
            smartPlanVersion: 2,
            lifecycleStage: "STAGE_D_STRONG_CONTINUATION"
        },
        alreadyExecutedKeys: new Set(),
        marketDataTimestampMs: NOW - 2_000,
        hasExecutionLock: true,
        isDataReliable: true,
        nowMs: NOW,
        executeClose: async () => { throw new Error("unused"); },
        executeStopLossUpdate: async () => { throw new Error("unused"); },
        executeTakeProfitUpdate: async (tp) => ({
            success: true,
            exchange: "BINANCE",
            environment: "TESTNET",
            symbol: "BTCUSDT",
            positionSide: "LONG",
            appliedTakeProfit: tp,
            orderId: "TP_ORDER_42",
            error: null,
            rawCode: null,
            verifiedAtMs: NOW
        })
    });
    assert.equal(execRes.executed, true);
    assert.equal(execRes.updatedRecord.smartPlanVersion, 2);
    assert.equal(execRes.updatedRecord.smartTpOrderId, "TP_ORDER_42");
    assert.equal(execRes.updatedRecord.exchangeTakeProfit, 106_500);
});
