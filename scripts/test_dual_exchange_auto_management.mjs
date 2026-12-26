import test from "node:test";
import assert from "node:assert/strict";

import {
    hmacSha256Hex,
    encryptCredentialsPayload,
    decryptCredentialsPayload,
    floorQtyToStep,
    roundPriceToTick,
    maskApiKey
} from "../supabase/functions/_shared/cryptoSigning.ts";
import {
    validateReduceOnlyCloseSafety,
    validateMonotonicStopLoss
} from "../supabase/functions/_shared/exchangeTypes.ts";
import {
    signBinanceQueryString,
    parseBinancePositionRiskRows,
    getBinanceFuturesBaseUrl
} from "../supabase/functions/_shared/binanceFuturesAdapter.ts";
import {
    signBybitV5Request,
    parseBybitPositionRows,
    getBybitV5BaseUrl
} from "../supabase/functions/_shared/bybitV5Adapter.ts";
import {
    createDefaultAutoManagementSettings,
    evaluateExecutionFirewall
} from "../supabase/functions/_shared/executionFirewall.ts";
import {
    reconcileExchangePositions
} from "../supabase/functions/_shared/positionTracker.ts";
import {
    calculateProgressiveTpPlan,
    evaluatePositionManagementCycle,
    executeGuardedManagementAction
} from "../supabase/functions/_shared/autoPositionManager.ts";
import {
    analyzeOpenPositionWithExternalAi,
    getDefaultExternalAiBrainManifest,
    sanitizeSnapshotForModel
} from "../supabase/functions/_shared/externalAiAnalyst/index.ts";

const BTC_RULES = {
    exchange: "BINANCE",
    symbol: "BTCUSDT",
    qtyStep: 0.001,
    minQty: 0.001,
    maxQty: 100,
    tickSize: 0.1,
    minNotionalUsd: 5
};

const BYBIT_BTC_RULES = { ...BTC_RULES, exchange: "BYBIT" };

test("1. Binance HMAC-SHA256 signing matches standard hex digest", async () => {
    const res = await signBinanceQueryString(
        { symbol: "BTCUSDT", side: "SELL", type: "MARKET", quantity: "0.003", timestamp: 1700000000000, recvWindow: 5000 },
        "test_binance_secret"
    );
    const expected = await hmacSha256Hex("test_binance_secret", res.queryString);
    assert.equal(res.signature, expected);
    assert.equal(res.signature.length, 64);
    assert.ok(res.signedQueryString.endsWith(`&signature=${expected}`));
});

test("2. Bybit V5 authentication signing uses exact timestamp+apiKey+recvWindow+payload prehash", async () => {
    const res = await signBybitV5Request({
        timestamp: "1700000000000",
        apiKey: "bybit_key_123",
        recvWindow: "5000",
        payload: "category=linear&settleCoin=USDT",
        apiSecret: "bybit_secret_456"
    });
    assert.equal(res.prehash, "1700000000000bybit_key_1235000category=linear&settleCoin=USDT");
    assert.equal(res.headers["X-BAPI-API-KEY"], "bybit_key_123");
    assert.equal(res.headers["X-BAPI-SIGN"], res.signature);
    assert.equal(res.headers["X-BAPI-TIMESTAMP"], "1700000000000");
    assert.equal(res.headers["X-BAPI-RECV-WINDOW"], "5000");
    assert.equal(res.headers["X-BAPI-SIGN-TYPE"], "2");
});

test("3. Position parsing handles LONG, SHORT, One-Way, and Hedge modes on both exchanges", () => {
    const bnOneWay = parseBinancePositionRiskRows(
        [{ symbol: "BTCUSDT", positionAmt: "-0.025", positionSide: "BOTH", entryPrice: "90000", markPrice: "89000", leverage: "5", unRealizedProfit: "25" }],
        "TESTNET",
        false
    );
    assert.equal(bnOneWay.length, 1);
    assert.equal(bnOneWay[0].side, "SHORT");
    assert.equal(bnOneWay[0].positionMode, "ONE_WAY");
    assert.equal(bnOneWay[0].positionIdx, 0);
    assert.equal(bnOneWay[0].quantity, 0.025);

    const bnHedge = parseBinancePositionRiskRows(
        [
            { symbol: "ETHUSDT", positionAmt: "1.2", positionSide: "LONG", entryPrice: "3000", markPrice: "3050", leverage: "10" },
            { symbol: "ETHUSDT", positionAmt: "-0.5", positionSide: "SHORT", entryPrice: "3100", markPrice: "3050", leverage: "10" }
        ],
        "TESTNET",
        true
    );
    assert.equal(bnHedge[0].positionIdx, 1);
    assert.equal(bnHedge[1].positionIdx, 2);
    assert.equal(bnHedge[0].positionMode, "HEDGE");

    const byHedge = parseBybitPositionRows(
        [
            { symbol: "SOLUSDT", side: "Buy", size: "10", positionIdx: 1, avgPrice: "180", markPrice: "185", leverage: "5", stopLoss: "175" },
            { symbol: "SOLUSDT", side: "Sell", size: "5", positionIdx: 2, avgPrice: "190", markPrice: "185", leverage: "5" },
            { symbol: "BTCUSDT", side: "Buy", size: "0", positionIdx: 0 } // zero-size ignored
        ],
        "TESTNET"
    );
    assert.equal(byHedge.length, 2);
    assert.equal(byHedge[0].side, "LONG");
    assert.equal(byHedge[0].positionIdx, 1);
    assert.equal(byHedge[0].positionMode, "HEDGE");
    assert.equal(byHedge[1].side, "SHORT");
    assert.equal(byHedge[1].positionIdx, 2);
});

test("4. Quantity precision flooring & minimum order size safety", () => {
    assert.equal(floorQtyToStep(0.03789, 0.001), 0.037);
    assert.equal(roundPriceToTick(90123.47, 0.1, "FLOOR"), 90123.4);
    assert.equal(roundPriceToTick(90123.41, 0.1, "CEIL"), 90123.5);

    const tooSmall = validateReduceOnlyCloseSafety({
        symbol: "BTCUSDT",
        positionSide: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        quantity: 0.0004,
        confirmedRemainingQty: 0.01,
        orderType: "MARKET",
        idempotencyKey: "TP1_TEST_1",
        rules: BTC_RULES
    });
    assert.equal(tooSmall.valid, false);

    const overClose = validateReduceOnlyCloseSafety({
        symbol: "BTCUSDT",
        positionSide: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        quantity: 0.05,
        confirmedRemainingQty: 0.02,
        orderType: "MARKET",
        idempotencyKey: "TP1_TEST_2",
        rules: BTC_RULES
    });
    assert.equal(overClose.valid, false);
    assert.match(overClose.error ?? "", /exceeds confirmed remaining/);
});

test("5. Progressive TP 30/30/20/20 calculation respects original & confirmed remaining qty", () => {
    const plan = calculateProgressiveTpPlan({
        originalAuthorizedQty: 1.0,
        confirmedRemainingQty: 0.25, // e.g. user manually closed part
        rules: BTC_RULES
    });
    assert.equal(plan.tp1Qty, 0.25); // capped at remaining qty!
    assert.equal(plan.tp3Qty, 0.2);
    assert.equal(plan.runnerQty, 0.2);

    const normal = calculateProgressiveTpPlan({
        originalAuthorizedQty: 1.0,
        confirmedRemainingQty: 1.0,
        rules: BTC_RULES
    });
    assert.equal(normal.tp1Qty, 0.3);
    assert.equal(normal.tp2Qty, 0.3);
    assert.equal(normal.tp3Qty, 0.2);
    assert.equal(normal.runnerQty, 0.2);
});

test("6. Monotonic Stop-Loss blocks loosening for both LONG and SHORT", () => {
    assert.equal(validateMonotonicStopLoss({ side: "LONG", newStopLoss: 89000, currentStopLoss: 90000, tickSize: 0.1 }).valid, false);
    assert.equal(validateMonotonicStopLoss({ side: "LONG", newStopLoss: 90500, currentStopLoss: 90000, tickSize: 0.1 }).valid, true);
    assert.equal(validateMonotonicStopLoss({ side: "SHORT", newStopLoss: 91000, currentStopLoss: 90000, tickSize: 0.1 }).valid, false);
    assert.equal(validateMonotonicStopLoss({ side: "SHORT", newStopLoss: 89500, currentStopLoss: 90000, tickSize: 0.1 }).valid, true);
});

test("7. AES-256-GCM server-side credential encryption roundtrip & wrong-key rejection", async () => {
    const master = "super_strong_test_master_encryption_key_32_plus_chars";
    const wrongMaster = "different_master_encryption_key_that_must_fail_32";
    const envelope = await encryptCredentialsPayload(JSON.stringify({ apiKey: "k12345678", apiSecret: "s987654321" }), master);
    const pt = JSON.parse(await decryptCredentialsPayload(envelope, master));
    assert.equal(pt.apiKey, "k12345678");
    assert.equal(pt.apiSecret, "s987654321");
    assert.equal(maskApiKey("k1234567890"), "k123...7890");
    await assert.rejects(() => decryptCredentialsPayload(envelope, wrongMaster));
});

test("8. Default-OFF switches, Emergency Stop, user isolation, stale data, duplicate TP & Live gate veto", () => {
    const nowMs = 1_700_000_000_000;
    const baseSettings = createDefaultAutoManagementSettings("user_a");
    assert.equal(baseSettings.globalEnabled, false);
    assert.equal(baseSettings.binanceEnabled, false);
    assert.equal(baseSettings.bybitEnabled, false);
    assert.equal(baseSettings.environment, "TESTNET");

    const livePos = {
        exchange: "BYBIT",
        environment: "TESTNET",
        symbol: "BTCUSDT",
        side: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        quantity: 0.1,
        entryPrice: 90000,
        markPrice: 92000,
        leverage: 5,
        unrealizedPnlUsd: 200,
        liquidationPrice: 73000,
        stopLoss: 89000,
        takeProfit: null,
        exchangeUpdatedAtMs: nowMs
    };
    const managed = {
        userId: "user_a",
        positionKey: "BYBIT:TESTNET:BTCUSDT:LONG:0",
        exchange: "BYBIT",
        environment: "TESTNET",
        symbol: "BTCUSDT",
        side: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        autoManageEnabled: true,
        lifecycleStatus: "ACTIVE",
        syncStatus: "VERIFIED",
        originalAuthorizedQty: 0.1,
        confirmedRemainingQty: 0.1,
        tp1Completed: false,
        tp2Completed: false,
        tp3Completed: false,
        currentStopLoss: 89000
    };

    // Default OFF blocks execution
    const offRes = evaluateExecutionFirewall({
        actorUserId: "user_a",
        credentialOwnerUserId: "user_a",
        settings: baseSettings,
        managedPosition: managed,
        liveExchangePosition: livePos,
        actionKind: "PARTIAL_TP1",
        requestedQty: 0.03,
        rules: BYBIT_BTC_RULES,
        idempotencyKey: "TP1_IDEM_1",
        alreadyExecutedKeys: new Set(),
        marketDataTimestampMs: nowMs,
        nowMs,
        hasExecutionLock: true
    });
    assert.equal(offRes.allowed, false);

    // Fully enabled + Testnet passes
    const activeSettings = { ...baseSettings, globalEnabled: true, bybitEnabled: true };
    const okRes = evaluateExecutionFirewall({
        actorUserId: "user_a",
        credentialOwnerUserId: "user_a",
        settings: activeSettings,
        managedPosition: managed,
        liveExchangePosition: livePos,
        actionKind: "PARTIAL_TP1",
        requestedQty: 0.03,
        rules: BYBIT_BTC_RULES,
        idempotencyKey: "TP1_IDEM_1",
        alreadyExecutedKeys: new Set(),
        marketDataTimestampMs: nowMs,
        nowMs,
        hasExecutionLock: true
    });
    assert.equal(okRes.allowed, true);
    assert.equal(okRes.closingSide, "SELL");
    assert.equal(okRes.adjustedQty, 0.03);

    // Duplicate TP1 blocked
    assert.equal(evaluateExecutionFirewall({
        actorUserId: "user_a",
        credentialOwnerUserId: "user_a",
        settings: activeSettings,
        managedPosition: { ...managed, tp1Completed: true },
        liveExchangePosition: livePos,
        actionKind: "PARTIAL_TP1",
        requestedQty: 0.03,
        rules: BYBIT_BTC_RULES,
        idempotencyKey: "TP1_IDEM_NEW",
        alreadyExecutedKeys: new Set(),
        marketDataTimestampMs: nowMs,
        nowMs,
        hasExecutionLock: true
    }).allowed, false);

    // Cross-user isolation blocked
    assert.equal(evaluateExecutionFirewall({
        actorUserId: "user_a",
        credentialOwnerUserId: "user_b",
        settings: activeSettings,
        managedPosition: managed,
        liveExchangePosition: livePos,
        actionKind: "PARTIAL_TP1",
        requestedQty: 0.03,
        rules: BYBIT_BTC_RULES,
        idempotencyKey: "TP1_IDEM_2",
        alreadyExecutedKeys: new Set(),
        marketDataTimestampMs: nowMs,
        nowMs,
        hasExecutionLock: true
    }).allowed, false);

    // Emergency stop & stale data veto
    assert.equal(evaluateExecutionFirewall({
        actorUserId: "user_a",
        credentialOwnerUserId: "user_a",
        settings: { ...activeSettings, emergencyStop: true },
        managedPosition: managed,
        liveExchangePosition: livePos,
        actionKind: "PARTIAL_TP1",
        requestedQty: 0.03,
        rules: BYBIT_BTC_RULES,
        idempotencyKey: "TP1_IDEM_3",
        alreadyExecutedKeys: new Set(),
        marketDataTimestampMs: nowMs,
        nowMs,
        hasExecutionLock: true
    }).allowed, false);

    const staleRes = evaluateExecutionFirewall({
        actorUserId: "user_a",
        credentialOwnerUserId: "user_a",
        settings: activeSettings,
        managedPosition: managed,
        liveExchangePosition: livePos,
        actionKind: "PARTIAL_TP1",
        requestedQty: 0.03,
        rules: BYBIT_BTC_RULES,
        idempotencyKey: "TP1_IDEM_4",
        alreadyExecutedKeys: new Set(),
        marketDataTimestampMs: nowMs - 600_000,
        nowMs,
        hasExecutionLock: true
    });
    assert.equal(staleRes.allowed, false);
    assert.equal(staleRes.requiresPauseAutomation, true);

    // LIVE mode requires explicit authorization + passed Testnet validation
    assert.equal(evaluateExecutionFirewall({
        actorUserId: "user_a",
        credentialOwnerUserId: "user_a",
        settings: { ...activeSettings, environment: "LIVE", liveTradingAuthorized: false, testnetValidationPassed: false },
        managedPosition: { ...managed, environment: "LIVE" },
        liveExchangePosition: { ...livePos, environment: "LIVE" },
        actionKind: "PARTIAL_TP1",
        requestedQty: 0.03,
        rules: BYBIT_BTC_RULES,
        idempotencyKey: "TP1_LIVE_BLOCK",
        alreadyExecutedKeys: new Set(),
        marketDataTimestampMs: nowMs,
        nowMs,
        hasExecutionLock: true
    }).allowed, false);
});

test("9. Position reconciliation defaults new detections OFF, prevents duplicate events, handles disconnects", () => {
    const nowMs = 1_700_000_000_000;
    const dedup = new Set();
    const live = [{
        exchange: "BINANCE",
        environment: "TESTNET",
        symbol: "BTCUSDT",
        side: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        quantity: 0.05,
        entryPrice: 90000,
        markPrice: 90500,
        leverage: 5,
        unrealizedPnlUsd: 25,
        liquidationPrice: 72000,
        stopLoss: 89000,
        takeProfit: null,
        exchangeUpdatedAtMs: nowMs
    }];

    const r1 = reconcileExchangePositions({
        userId: "u1",
        exchange: "BINANCE",
        environment: "TESTNET",
        existingRecords: [],
        livePositions: live,
        existingDedupKeys: dedup,
        nowMs,
        exchangeReachable: true
    });
    assert.equal(r1.newlyDetectedCount, 1);
    assert.equal(r1.updatedRecords[0].autoManageEnabled, false);
    assert.equal(r1.emittedEvents[0].eventType, "POSITION_DETECTED");

    // Second run produces zero duplicate events
    const r2 = reconcileExchangePositions({
        userId: "u1",
        exchange: "BINANCE",
        environment: "TESTNET",
        existingRecords: r1.updatedRecords,
        livePositions: live,
        existingDedupKeys: dedup,
        nowMs: nowMs + 10_000,
        exchangeReachable: true
    });
    assert.equal(r2.newlyDetectedCount, 0);
    assert.equal(r2.emittedEvents.length, 0);

    // Disconnect marks SYNC_LOST / DISCONNECTED and emits EXCHANGE_DISCONNECTED
    const r3 = reconcileExchangePositions({
        userId: "u1",
        exchange: "BINANCE",
        environment: "TESTNET",
        existingRecords: [{ ...r1.updatedRecords[0], autoManageEnabled: true, lifecycleStatus: "ACTIVE" }],
        livePositions: [],
        existingDedupKeys: dedup,
        nowMs: nowMs + 20_000,
        exchangeReachable: false
    });
    assert.equal(r3.updatedRecords[0].syncStatus, "DISCONNECTED");
    assert.equal(r3.updatedRecords[0].lifecycleStatus, "SYNC_LOST");
    assert.equal(r3.emittedEvents[0].eventType, "EXCHANGE_DISCONNECTED");
});

test("10. Partial-fill recovery never marks TP1 complete until full fill confirmed", async () => {
    const nowMs = 1_700_000_000_000;
    const settings = { ...createDefaultAutoManagementSettings("u1"), globalEnabled: true, binanceEnabled: true };
    const record = {
        userId: "u1",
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
        originalAuthorizedQty: 1.0,
        confirmedRemainingQty: 1.0,
        executedPartialQty: 0,
        entryPrice: 90000,
        markPrice: 92000,
        leverage: 5,
        unrealizedPnlUsd: 2000,
        realizedPnlUsd: 0,
        exchangeStopLoss: 89000,
        exchangeTakeProfit: null,
        liquidationPrice: 72000,
        tp1Completed: false,
        tp2Completed: false,
        tp3Completed: false,
        tp1ExecutedQty: 0,
        tp2ExecutedQty: 0,
        tp3ExecutedQty: 0,
        breakEvenActivated: false,
        netBreakEvenPrice: null,
        trailingStopPrice: null,
        exchangeUpdatedAtMs: nowMs,
        lastReconciledAtMs: nowMs,
        openedAtMs: nowMs - 3600_000,
        closedAtMs: null
    };
    const livePos = {
        exchange: "BINANCE",
        environment: "TESTNET",
        symbol: "BTCUSDT",
        side: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        quantity: 1.0,
        entryPrice: 90000,
        markPrice: 92000,
        leverage: 5,
        unrealizedPnlUsd: 2000,
        liquidationPrice: 72000,
        stopLoss: 89000,
        takeProfit: null,
        exchangeUpdatedAtMs: nowMs
    };

    const res = await executeGuardedManagementAction({
        actorUserId: "u1",
        credentialOwnerUserId: "u1",
        settings,
        record,
        livePosition: livePos,
        rules: BTC_RULES,
        action: {
            actionKind: "PARTIAL_TP1",
            idempotencyKey: "TP1_PARTIAL_TEST",
            reason: "TP1 test",
            requestedQty: 0.3,
            source: "ADAPTIVE_ENGINE"
        },
        alreadyExecutedKeys: new Set(),
        marketDataTimestampMs: nowMs,
        hasExecutionLock: true,
        nowMs,
        executeClose: async () => ({
            success: true,
            exchange: "BINANCE",
            environment: "TESTNET",
            orderId: "ord_123",
            clientOrderId: "FPB_TP1",
            status: "PARTIALLY_FILLED",
            requestedQty: 0.3,
            filledQty: 0.12,
            avgFillPrice: 91990,
            feeUsd: 5.5,
            realizedPnlUsd: 238.8,
            error: null,
            rawCode: null,
            verifiedAtMs: nowMs
        }),
        executeStopLossUpdate: async () => { throw new Error("Should not call SL"); }
    });

    assert.equal(res.executed, true);
    assert.equal(res.updatedRecord.tp1Completed, false); // NOT falsely marked completed!
    assert.equal(res.updatedRecord.tp1ExecutedQty, 0.12);
    assert.equal(res.updatedRecord.confirmedRemainingQty, 0.88);
    assert.equal(res.event?.eventType, "PARTIAL_CLOSE_COMPLETED");
});

test("11. External AI Brain honestly reports PENDING_EXTERNAL_SOURCE_IMPORT and scrubs secrets", async () => {
    const manifest = getDefaultExternalAiBrainManifest();
    assert.equal(manifest.importStatus, "PENDING_EXTERNAL_SOURCE_IMPORT");
    const result = await analyzeOpenPositionWithExternalAi({
        manifest,
        input: {
            requestId: "r1",
            userId: "u1",
            exchange: "BINANCE",
            environment: "TESTNET",
            symbol: "BTCUSDT",
            direction: "LONG",
            entryPrice: 90000,
            markPrice: 91000,
            confirmedRemainingQty: 0.1,
            originalAuthorizedQty: 0.1,
            leverage: 5,
            unrealizedPnlUsd: 100,
            currentStopLoss: 89000,
            currentTakeProfit: null,
            liquidationPrice: 72000,
            marketDataTimestampMs: Date.now(),
            nowMs: Date.now(),
            mtfSummary: { dailyTrend: "UP", fourHourStructure: "BULL", oneHourMomentum: "BULL", fifteenMinuteExecution: "BULL", alignment: "ALIGNED" },
            adaptiveIntelligence: { marketRegime: "BULLISH", lifecycleStage: "DEVELOPING_TREND", reversalState: "NORMAL", trendStrengthScore: 70, reversalRiskScore: 20, atr14: 450, atrPct: 0.5, selectedStrategy: "TREND_PULLBACK" },
            elliottWaveContext: null,
            fibonacciLevels: null,
            supportResistanceLevels: null,
            historicalEvidence: null,
            tpProgress: { tp1Completed: false, tp2Completed: false, tp3Completed: false, breakEvenActivated: false }
        }
    });
    assert.equal(result.status, "PENDING_EXTERNAL_SOURCE_IMPORT");
    assert.equal(result.decision, null);
    assert.equal(result.missingModules.length, 12);

    // Ensure secret-like text triggers sanitization block
    assert.throws(() => sanitizeSnapshotForModel({
        requestId: "r2",
        userId: "u1",
        exchange: "BINANCE",
        environment: "TESTNET",
        symbol: "BTCUSDT",
        direction: "LONG",
        entryPrice: 90000,
        markPrice: 91000,
        confirmedRemainingQty: 0.1,
        originalAuthorizedQty: 0.1,
        leverage: 5,
        unrealizedPnlUsd: 100,
        currentStopLoss: 89000,
        currentTakeProfit: null,
        liquidationPrice: 72000,
        marketDataTimestampMs: Date.now(),
        nowMs: Date.now(),
        mtfSummary: { dailyTrend: "api_secret=LEAK", fourHourStructure: "BULL", oneHourMomentum: "BULL", fifteenMinuteExecution: "BULL", alignment: "ALIGNED" },
        adaptiveIntelligence: { marketRegime: "BULLISH", lifecycleStage: "DEVELOPING_TREND", reversalState: "NORMAL", trendStrengthScore: 70, reversalRiskScore: 20, atr14: 450, atrPct: 0.5, selectedStrategy: "TREND_PULLBACK" },
        elliottWaveContext: null,
        fibonacciLevels: null,
        supportResistanceLevels: null,
        historicalEvidence: null,
        tpProgress: { tp1Completed: false, tp2Completed: false, tp3Completed: false, breakEvenActivated: false }
    }));
});

test("12. Fee-aware break-even evaluation calculates protective LONG break-even above entry", () => {
    const nowMs = 1_700_000_000_000;
    const settings = { ...createDefaultAutoManagementSettings("u1"), globalEnabled: true, binanceEnabled: true };
    const evalRes = evaluatePositionManagementCycle({
        record: {
            userId: "u1",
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
            originalAuthorizedQty: 0.5,
            confirmedRemainingQty: 0.35,
            executedPartialQty: 0.15,
            entryPrice: 90000,
            markPrice: 91500,
            leverage: 5,
            unrealizedPnlUsd: 525,
            realizedPnlUsd: 200,
            exchangeStopLoss: 89000,
            exchangeTakeProfit: null,
            liquidationPrice: 72000,
            tp1Completed: true,
            tp2Completed: false,
            tp3Completed: false,
            tp1ExecutedQty: 0.15,
            tp2ExecutedQty: 0,
            tp3ExecutedQty: 0,
            breakEvenActivated: false,
            netBreakEvenPrice: null,
            trailingStopPrice: null,
            exchangeUpdatedAtMs: nowMs,
            lastReconciledAtMs: nowMs,
            openedAtMs: nowMs - 8 * 3600_000,
            closedAtMs: null
        },
        livePosition: {
            exchange: "BINANCE",
            environment: "TESTNET",
            symbol: "BTCUSDT",
            side: "LONG",
            positionIdx: 0,
            positionMode: "ONE_WAY",
            quantity: 0.35,
            entryPrice: 90000,
            markPrice: 91500,
            leverage: 5,
            unrealizedPnlUsd: 525,
            liquidationPrice: 72000,
            stopLoss: 89000,
            takeProfit: null,
            exchangeUpdatedAtMs: nowMs
        },
        settings,
        rules: BTC_RULES,
        signals: {
            atr14: 400,
            adx14: 26,
            emaAligned: true,
            trendStrengthScore: 70,
            reversalRiskScore: 15,
            confirmedReversalAgainstPosition: false,
            earlyReversalWarningAgainstPosition: false,
            invalidationTriggeredByEngine: false,
            structuralInvalidationPrice: 89000,
            swingTrailingCandidate: 90400,
            hasStrongObstacleAhead: false,
            mtfAlignedCount: 3,
            totalMtfCount: 4,
            fundingRatePer8hPct: 0.01,
            marketDataTimestampMs: nowMs,
            tp1TargetPrice: null,
            tp2TargetPrice: null,
            tp3TargetPrice: null,
            aiDecision: null
        },
        nowMs
    });
    assert.ok(evalRes.netBreakEvenPrice > 90000, "LONG fee-aware BE must sit strictly above entry");
    assert.equal(evalRes.proposedAction?.actionKind, "MOVE_BREAK_EVEN");
    assert.ok((evalRes.proposedAction?.proposedStopLoss ?? 0) > 90000);
});

test("13. Bybit DEMO environment routes strictly to api-demo.bybit.com without breaking Binance endpoints", () => {
    assert.equal(getBybitV5BaseUrl("DEMO"), "https://api-demo.bybit.com");
    assert.equal(getBybitV5BaseUrl("TESTNET"), "https://api-testnet.bybit.com");
    assert.equal(getBybitV5BaseUrl("LIVE"), "https://api.bybit.com");
    assert.equal(getBinanceFuturesBaseUrl("DEMO"), "https://testnet.binancefuture.com");
    assert.equal(getBinanceFuturesBaseUrl("TESTNET"), "https://testnet.binancefuture.com");
    assert.equal(getBinanceFuturesBaseUrl("LIVE"), "https://fapi.binance.com");
});
