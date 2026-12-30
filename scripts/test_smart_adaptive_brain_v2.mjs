import assert from "node:assert/strict";
import test from "node:test";

import { evaluateSmartPositionBrain } from "../supabase/functions/_shared/smartAdaptive/smartPositionBrain.ts";
import { evaluateProfitGiveback, evaluateRoiProtection } from "../supabase/functions/_shared/smartAdaptive/roiAndGiveback.ts";
import { assessReversalProtection, evaluateProgressiveExit } from "../supabase/functions/_shared/smartAdaptive/reversalAndExit.ts";
import { evaluateAdaptiveSl, evaluateAdaptiveTp } from "../supabase/functions/_shared/smartAdaptive/tpAndSlEngines.ts";
import {
    classifyOrderLifecycleState,
    evaluatePreDispatchIdempotency
} from "../supabase/functions/_shared/smartAdaptive/orderPlanner.ts";
import { evaluatePositionManagementCycle } from "../supabase/functions/_shared/autoPositionManager.ts";
import { evaluateExecutionFirewall, createDefaultAutoManagementSettings } from "../supabase/functions/_shared/executionFirewall.ts";
import { derivePositionSignalsFromKlines } from "../supabase/functions/_shared/livePositionMarketSignals.ts";
import { BybitV5Adapter } from "../supabase/functions/_shared/bybitV5Adapter.ts";
import { BinanceFuturesAdapter } from "../supabase/functions/_shared/binanceFuturesAdapter.ts";
import { reconcileExchangePositions } from "../supabase/functions/_shared/positionTracker.ts";

const NOW = 1_767_000_000_000;
const BTC_RULES = {
    exchange: "BYBIT",
    symbol: "BTCUSDT",
    qtyStep: 0.001,
    minQty: 0.001,
    maxQty: 100,
    tickSize: 0.1,
    minNotionalUsd: 5
};

function baseBrainInput(overrides = {}) {
    return {
        side: "LONG",
        entryPrice: 90000,
        markPrice: 91350, // +1.5% move -> +30% gross ROI @ 20x
        originalQty: 0.2,
        remainingQty: 0.2,
        leverage: 20,
        exchangeUnrealizedPnlUsd: null,
        currentExchangeSl: 88000,
        currentExchangeTp: 95000,
        desiredInitialSl: 88000,
        baseTargetTp: 95000,
        netBreakEvenPrice: 90130,
        breakEvenAlreadyActive: false,
        breakEvenTriggered: false,
        trailingMode: "HYBRID",
        swingTrailingCandidate: 90600,
        tp1Completed: false,
        tp2Completed: false,
        tp3Completed: false,
        tp1Reached: false,
        tp2Reached: false,
        tp3Reached: false,
        atr14: 450,
        adx14: 26,
        emaAligned: true,
        trendStrengthScore: 76,
        reversalRiskScore: 22,
        exhaustionProbabilityPct: 18,
        momentumSlope: 4,
        mtfAlignedCount: 3,
        totalMtfCount: 3,
        hasStrongObstacleAhead: false,
        structuralInvalidationPrice: 88200,
        invalidationTriggeredByEngine: false,
        confirmedReversalAgainstPosition: false,
        earlyReversalWarningAgainstPosition: false,
        fundingRatePer8hPct: 0.01,
        marketDataTimestampMs: NOW - 15_000,
        isDataReliable: true,
        syncHealthy: true,
        isClosed: false,
        openedAtMs: NOW - 3600_000,
        nowMs: NOW,
        previousPeakFavorablePrice: 90000,
        previousMaxRoiPct: 0,
        previousMaxNetPnlUsd: 0,
        previousPeakTrendStrength: 70,
        previousState: "NORMAL_MANAGEMENT",
        stateHistory: [],
        bookedRoiCheckpoints: [],
        protectionFailureReason: null,
        rules: BTC_RULES,
        ...overrides
    };
}

test("ROI checkpoints accurately compute net ROI across 10x/20x/50x/100x leverage with costs", () => {
    for (const lev of [10, 20, 50, 100]) {
        const movePct = 0.30 / lev; // +30% gross price move
        const entry = 100000;
        const mark = entry * (1 + movePct);
        const roi = evaluateRoiProtection({
            side: "LONG",
            entryPrice: entry,
            markPrice: mark,
            quantity: 0.1,
            leverage: lev,
            fundingRatePer8hPct: 0.01,
            openedAtMs: NOW - 9 * 3600_000,
            nowMs: NOW
        });
        assert.equal(roi.leverage, lev);
        assert.ok(roi.grossRoePct >= 29.5 && roi.grossRoePct <= 30.5, `lev=${lev} gross=${roi.grossRoePct}`);
        assert.ok(roi.netRoePct < roi.grossRoePct, `lev=${lev} net must deduct fees/funding`);
        if (lev <= 50) {
            assert.ok(roi.reachedCheckpoints.includes(20), `lev=${lev} should reach +20% net ROI checkpoint (got ${roi.netRoePct})`);
        } else {
            // At 100x, 0.15% round-trip cost consumes 15% of margin -> +30% gross ROI becomes ~+15% net ROI (correctly < +20%!)
            assert.ok(!roi.reachedCheckpoints.includes(20), `lev=${lev} net ROI ${roi.netRoePct}% should NOT falsely fire +20% checkpoint`);
        }
    }
});

test("BTCUSDT +30% ROI incident replay: engine locks profit & triggers pre-TP1 reversal reduction instead of letting it drop to -120%", () => {
    // Phase 1: +30% ROI on 20x BTCUSDT LONG (only +1.5% price move, well below old 1.25R!)
    const atPeak = evaluateSmartPositionBrain(baseBrainInput({
        markPrice: 91620, // +1.8% -> ~+33% net ROI @ 20x
        trendStrengthScore: 60,
        reversalRiskScore: 30,
        emaAligned: true
    }));
    assert.ok(atPeak.roi.currentRoiPct >= 30, `expected >= 30% net ROI, got ${atPeak.roi.currentRoiPct}`);
    assert.ok(
        atPeak.slDecision.shouldUpdateExchangeSl && atPeak.slDecision.profitLockActive,
        `expected Profit Lock SL at +30% ROI, got ${atPeak.slDecision.slMode}`
    );
    assert.ok(atPeak.slDecision.targetSl !== null && atPeak.slDecision.targetSl >= 90130);
    assert.equal(atPeak.recommendedAction, "PARTIAL_TP1", "expected ROI checkpoint booking at +30% ROI when trendStrength < 72");
    assert.equal(atPeak.triggeredRoiCheckpoint, 30);

    // Phase 2: Reversal warning hits before TP1 completed — must reduce risk WITHOUT tp1Completed gate!
    const onReversal = evaluateSmartPositionBrain(baseBrainInput({
        markPrice: 91100, // pulled back from 91620
        previousPeakFavorablePrice: 91620,
        previousMaxRoiPct: 33,
        previousMaxNetPnlUsd: 290,
        previousPeakTrendStrength: 75,
        tp1Completed: false, // CRITICAL: TP1 NOT completed yet!
        trendStrengthScore: 38,
        reversalRiskScore: 66,
        earlyReversalWarningAgainstPosition: true,
        emaAligned: false,
        adx14: 18,
        momentumSlope: -7
    }));
    assert.equal(onReversal.reversal.tier, "REVERSAL_WARNING");
    assert.equal(onReversal.recommendedAction, "REDUCE_POSITION");
    assert.ok((onReversal.recommendedCloseQty ?? 0) > 0, "must reduce pre-TP1 position on reversal warning");
    assert.equal(onReversal.nextState, "PARTIAL_EXIT");
});

test("evaluatePositionManagementCycle honors pre-TP1 REDUCE_POSITION and blocks synthetic initial SL", () => {
    const settings = {
        ...createDefaultAutoManagementSettings("u1"),
        globalEnabled: true,
        bybitEnabled: true,
        environment: "DEMO"
    };
    const record = {
        userId: "u1",
        positionKey: "BYBIT:DEMO:BTCUSDT:LONG:0",
        exchange: "BYBIT",
        environment: "DEMO",
        symbol: "BTCUSDT",
        side: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        autoManageEnabled: true,
        lifecycleStatus: "ACTIVE",
        syncStatus: "VERIFIED",
        originalAuthorizedQty: 0.2,
        confirmedRemainingQty: 0.2,
        executedPartialQty: 0,
        entryPrice: 90000,
        markPrice: 91200,
        leverage: 20,
        unrealizedPnlUsd: 240,
        realizedPnlUsd: 0,
        exchangeStopLoss: 88000,
        exchangeTakeProfit: 95000,
        liquidationPrice: 85500,
        tp1Completed: false,
        tp2Completed: false,
        tp3Completed: false,
        tp1ExecutedQty: 0,
        tp2ExecutedQty: 0,
        tp3ExecutedQty: 0,
        breakEvenActivated: false,
        netBreakEvenPrice: null,
        trailingStopPrice: null,
        peakFavorablePrice: 91620,
        maxAchievedRoiPct: 33,
        maxAchievedNetPnlUsd: 290,
        peakTrendStrength: 76,
        smartState: "PROFIT_PROTECTION",
        exchangeUpdatedAtMs: NOW,
        lastReconciledAtMs: NOW,
        openedAtMs: NOW - 3600_000,
        closedAtMs: null
    };
    const livePos = {
        exchange: "BYBIT",
        environment: "DEMO",
        symbol: "BTCUSDT",
        side: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        quantity: 0.2,
        entryPrice: 90000,
        markPrice: 91200,
        leverage: 20,
        unrealizedPnlUsd: 240,
        liquidationPrice: 85500,
        stopLoss: 88000,
        takeProfit: 95000,
        exchangeUpdatedAtMs: NOW
    };
    const signals = {
        atr14: 450,
        adx14: 17,
        emaAligned: false,
        trendStrengthScore: 35,
        reversalRiskScore: 68,
        confirmedReversalAgainstPosition: false,
        earlyReversalWarningAgainstPosition: true,
        invalidationTriggeredByEngine: false,
        structuralInvalidationPrice: 89500,
        swingTrailingCandidate: 90500,
        hasStrongObstacleAhead: true,
        mtfAlignedCount: 1,
        totalMtfCount: 3,
        fundingRatePer8hPct: 0.01,
        marketDataTimestampMs: NOW - 10_000,
        tp1TargetPrice: 94000,
        tp2TargetPrice: 96000,
        tp3TargetPrice: 98000,
        isDataReliable: true,
        momentumSlope: -6,
        exhaustionProbabilityPct: 68,
        aiDecision: null
    };

    const out = evaluatePositionManagementCycle({
        record,
        livePosition: livePos,
        settings,
        rules: BTC_RULES,
        signals,
        nowMs: NOW
    });
    assert.equal(out.proposedAction?.actionKind, "REDUCE_POSITION");

    // Now test unreliable/synthetic data with missing SL: must NOT install initial SL!
    const unprotectedOut = evaluatePositionManagementCycle({
        record: { ...record, exchangeStopLoss: null },
        livePosition: { ...livePos, stopLoss: null },
        settings,
        rules: BTC_RULES,
        signals: { ...signals, isDataReliable: false },
        nowMs: NOW
    });
    assert.equal(unprotectedOut.proposedAction, null);
    assert.equal(unprotectedOut.haltedReason, "DATA_UNAVAILABLE_UNPROTECTED");
    assert.equal(unprotectedOut.smartState, "PROTECTION_FAILURE");
});

test("Execution firewall blocks SET_INITIAL_SL when isDataReliable is false", () => {
    const decision = evaluateExecutionFirewall({
        actorUserId: "u1",
        credentialOwnerUserId: "u1",
        settings: { ...createDefaultAutoManagementSettings("u1"), globalEnabled: true, bybitEnabled: true, environment: "DEMO" },
        managedPosition: {
            userId: "u1",
            positionKey: "BYBIT:DEMO:BTCUSDT:LONG:0",
            exchange: "BYBIT",
            environment: "DEMO",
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
            currentStopLoss: null
        },
        liveExchangePosition: {
            exchange: "BYBIT",
            environment: "DEMO",
            symbol: "BTCUSDT",
            side: "LONG",
            positionIdx: 0,
            positionMode: "ONE_WAY",
            quantity: 0.1,
            entryPrice: 90000,
            markPrice: 90100,
            leverage: 20,
            unrealizedPnlUsd: 10,
            liquidationPrice: 85500,
            stopLoss: null,
            takeProfit: null,
            exchangeUpdatedAtMs: NOW
        },
        actionKind: "SET_INITIAL_SL",
        proposedStopLoss: 89000,
        rules: BTC_RULES,
        idempotencyKey: "INITSL_TEST_1",
        alreadyExecutedKeys: new Set(),
        marketDataTimestampMs: NOW - 10_000,
        nowMs: NOW,
        hasExecutionLock: true,
        isDataReliable: false
    });
    assert.equal(decision.allowed, false);
    assert.ok(decision.vetoReasons.some((r) => r.includes("unreliable")));
});

test("Profit giveback tolerates healthy pullback in strong trend and locks profit on reversal", () => {
    const healthy = evaluateProfitGiveback({
        currentRoiPct: 22,
        currentNetPnlUsd: 190,
        currentTrendStrength: 78,
        previousMaxRoiPct: 40,
        previousMaxNetPnlUsd: 340,
        previousPeakTrendStrength: 80,
        reversalTier: "HEALTHY_PULLBACK",
        reversalRiskScore: 20,
        emaAligned: true
    });
    assert.equal(healthy.isGivebackExceeded, false);
    assert.equal(healthy.response, "NONE");

    const collapsing = evaluateProfitGiveback({
        currentRoiPct: 14,
        currentNetPnlUsd: 120,
        currentTrendStrength: 42,
        previousMaxRoiPct: 40,
        previousMaxNetPnlUsd: 340,
        previousPeakTrendStrength: 80,
        reversalTier: "REVERSAL_WARNING",
        reversalRiskScore: 64,
        emaAligned: false
    });
    assert.equal(collapsing.isGivebackExceeded, true);
    assert.equal(collapsing.response, "RECOMMEND_PARTIAL_PROTECT");
});

test("ProgressiveExitEngine defaults to 25/25/50 and handles too-small-to-split gracefully", () => {
    const roi = evaluateRoiProtection({ side: "LONG", entryPrice: 100, markPrice: 102, quantity: 10, leverage: 5, nowMs: NOW });
    const giveback = evaluateProfitGiveback({
        currentRoiPct: roi.currentRoiPct,
        currentNetPnlUsd: roi.netUnrealizedPnlUsd,
        currentTrendStrength: 75,
        reversalTier: "HEALTHY_PULLBACK",
        reversalRiskScore: 20,
        emaAligned: true
    });
    const reversal = assessReversalProtection({
        side: "LONG",
        markPrice: 102,
        structuralInvalidationPrice: 95,
        invalidationTriggeredByEngine: false,
        confirmedReversalAgainstPosition: false,
        earlyReversalWarningAgainstPosition: false,
        reversalRiskScore: 20,
        trendStrengthScore: 75,
        exhaustionProbabilityPct: 15,
        adx14: 26,
        emaAligned: true,
        mtfAlignedCount: 3,
        totalMtfCount: 3,
        currentRoiPct: roi.currentRoiPct,
        momentumSlope: 3
    });
    const rules = { exchange: "BYBIT", symbol: "SOLUSDT", qtyStep: 1, minQty: 1, maxQty: 1000, tickSize: 0.01, minNotionalUsd: 5 };
    const tp1 = evaluateProgressiveExit({
        originalQty: 10,
        remainingQty: 10,
        markPrice: 102,
        rules,
        tp1Completed: false,
        tp2Completed: false,
        tp3Completed: false,
        tp1Reached: true,
        tp2Reached: false,
        tp3Reached: false,
        roi,
        giveback,
        reversal,
        trendStrengthScore: 75,
        hasStrongObstacleAhead: false
    });
    assert.equal(tp1.shouldExit, true);
    assert.equal(tp1.exitType, "TP1");
    assert.equal(tp1.requestedQty, 2); // floor(10 * 0.25) = 2

    const tooSmall = evaluateProgressiveExit({
        originalQty: 0.001,
        remainingQty: 0.001,
        markPrice: 90000,
        rules: BTC_RULES,
        tp1Completed: false,
        tp2Completed: false,
        tp3Completed: false,
        tp1Reached: true,
        tp2Reached: false,
        tp3Reached: false,
        roi,
        giveback,
        reversal,
        trendStrengthScore: 75,
        hasStrongObstacleAhead: false
    });
    assert.equal(tooSmall.shouldExit, false);
    assert.equal(tooSmall.tooSmallToSplit, true);
    assert.equal(tooSmall.fallbackAction, "TIGHTEN_SL");
});

test("AdaptiveTpEngine expands on strong trend and tightens on reversal warning", () => {
    const strong = evaluateAdaptiveTp({
        side: "LONG",
        entryPrice: 90000,
        markPrice: 91500,
        currentExchangeTp: 92200,
        baseTargetTp: 92200,
        atr14: 450,
        trendStrengthScore: 86,
        emaAligned: true,
        hasStrongObstacleAhead: false,
        reversal: { tier: "HEALTHY_PULLBACK", confidencePct: 80, shouldTightenSl: false, shouldTightenTp: false, shouldPartialReduce: false, shouldFullExit: false, recommendedReducePct: 0, rationale: "" },
        rules: BTC_RULES
    });
    assert.equal(strong.shouldUpdateExchangeTp, true);
    assert.equal(strong.tpMode, "EXPAND");
    assert.ok(strong.targetTp > 92200);

    const weak = evaluateAdaptiveTp({
        side: "LONG",
        entryPrice: 90000,
        markPrice: 91500,
        currentExchangeTp: 95000,
        baseTargetTp: 92400,
        atr14: 450,
        trendStrengthScore: 40,
        emaAligned: false,
        hasStrongObstacleAhead: false,
        reversal: { tier: "REVERSAL_WARNING", confidencePct: 70, shouldTightenSl: true, shouldTightenTp: true, shouldPartialReduce: true, shouldFullExit: false, recommendedReducePct: 30, rationale: "" },
        rules: BTC_RULES
    });
    assert.equal(weak.shouldUpdateExchangeTp, true);
    assert.equal(weak.tpMode, "TIGHTEN");
    assert.ok(weak.targetTp < 95000);
});

test("AdaptiveSlEngine enforces strict monotonicity and blocks initial SL on unreliable data", () => {
    const unreliable = evaluateAdaptiveSl({
        side: "LONG",
        entryPrice: 90000,
        markPrice: 90000,
        currentExchangeSl: null,
        desiredInitialSl: 89000,
        netBreakEvenPrice: 90130,
        breakEvenAlreadyActive: false,
        breakEvenTriggered: false,
        trailingMode: "HYBRID",
        atr14: 450,
        swingTrailingCandidate: null,
        peakFavorablePrice: 90000,
        roi: { currentRoiPct: 0, leverage: 20, side: "LONG", initialMarginUsd: 450, grossUnrealizedPnlUsd: 0, estimatedCostUsd: 0, netUnrealizedPnlUsd: 0, grossRoePct: 0, netRoePct: 0, priceMovePct: 0, reachedCheckpoints: [], newlyTriggeredCheckpoint: null, highestReachedCheckpoint: null, roiSource: "MARK_PRICE_DERIVED" },
        giveback: { maxAchievedRoiPct: 0, maxAchievedNetPnlUsd: 0, peakTrendStrength: 50, currentRoiPct: 0, currentNetPnlUsd: 0, currentTrendStrength: 50, givebackRoiPct: 0, givebackUsd: 0, givebackRatioPct: 0, allowedGivebackPct: 35, isGivebackExceeded: false, trendStrengthDelta: 0, response: "NONE", rationale: "" },
        reversal: { tier: "HEALTHY_PULLBACK", confidencePct: 50, shouldTightenSl: false, shouldTightenTp: false, shouldPartialReduce: false, shouldFullExit: false, recommendedReducePct: 0, rationale: "" },
        trendStrengthScore: 50,
        emaAligned: true,
        isDataReliable: false,
        rules: BTC_RULES
    });
    assert.equal(unreliable.shouldUpdateExchangeSl, false);
    assert.equal(unreliable.targetSl, null);
});

test("Pre-POST idempotency lifecycle prevents duplicate dispatch & forces reconciliation on UNKNOWN", () => {
    assert.equal(evaluatePreDispatchIdempotency(null).action, "DISPATCH");
    assert.equal(evaluatePreDispatchIdempotency({ idempotencyKey: "k1", status: "CONFIRMED", orderId: "123", attemptCount: 1, lastError: null }).action, "SKIP_DUPLICATE");
    assert.equal(evaluatePreDispatchIdempotency({ idempotencyKey: "k1", status: "VERIFIED_FILLED", orderId: "123", attemptCount: 1, lastError: null }).action, "SKIP_DUPLICATE");
    assert.equal(evaluatePreDispatchIdempotency({ idempotencyKey: "k1", status: "CLAIMED", orderId: null, attemptCount: 1, lastError: null }).action, "RECONCILE_FIRST");
    assert.equal(evaluatePreDispatchIdempotency({ idempotencyKey: "k1", status: "SUBMITTED", orderId: null, attemptCount: 1, lastError: null }).action, "RECONCILE_FIRST");
    assert.equal(evaluatePreDispatchIdempotency({ idempotencyKey: "k1", status: "UNKNOWN", orderId: null, attemptCount: 1, lastError: "timeout" }).action, "RECONCILE_FIRST");
    assert.equal(evaluatePreDispatchIdempotency({ idempotencyKey: "k1", status: "FAILED", orderId: null, attemptCount: 1, lastError: "reject" }).action, "DISPATCH");
    assert.equal(evaluatePreDispatchIdempotency({ idempotencyKey: "k1", status: "FAILED", orderId: null, attemptCount: 3, lastError: "reject" }).action, "SKIP_DUPLICATE");

    assert.equal(classifyOrderLifecycleState({ success: true, status: "FILLED" }), "CONFIRMED");
    assert.equal(classifyOrderLifecycleState({ success: false, status: "UNKNOWN" }), "UNKNOWN");
    assert.equal(classifyOrderLifecycleState({ success: false, status: "REJECTED" }), "FAILED");
});

test("Stale klines are NO LONGER clamped to nowMs - 60_000", () => {
    const staleOpenTime = NOW - 45 * 60_000;
    const bars = Array.from({ length: 30 }, (_, i) => ({
        openTimeMs: staleOpenTime - (29 - i) * 15 * 60_000,
        open: 90000,
        high: 90200,
        low: 89800,
        close: 90100,
        volume: 100
    }));
    const bundle = derivePositionSignalsFromKlines({
        side: "LONG",
        entryPrice: 90000,
        markPrice: 90100,
        currentStopLoss: 89000,
        currentTakeProfit: 93000,
        leverage: 20,
        bars15m: bars,
        bars1h: bars,
        bars4h: bars,
        fundingRatePer8hPct: 0.01,
        nowMs: NOW,
        dataSource: "BYBIT_PUBLIC"
    });
    assert.ok(NOW - bundle.signals.marketDataTimestampMs > 180_000, `expected stale age > 180s, got ${(NOW - bundle.signals.marketDataTimestampMs) / 1000}s`);
});

test("Bybit V5 adapter: read-only key detected via query-api & Hedge-mode cancel only cancels matching leg", async () => {
    const canceledOrderIds = [];
    const mockFetch = async (url, init = {}) => {
        const u = String(url);
        if (u.includes("/v5/market/time")) {
            return new Response(JSON.stringify({ retCode: 0, time: NOW }), { status: 200 });
        }
        if (u.includes("/v5/user/query-api")) {
            return new Response(JSON.stringify({
                retCode: 0,
                result: { readOnly: 1, permissions: { ContractTrade: [], Wallet: [] } }
            }), { status: 200 });
        }
        if (u.includes("/v5/position/list")) {
            return new Response(JSON.stringify({ retCode: 0, result: { list: [], nextPageCursor: "" } }), { status: 200 });
        }
        if (u.includes("/v5/order/realtime")) {
            return new Response(JSON.stringify({
                retCode: 0,
                result: {
                    list: [
                        { orderId: "ORD_LONG_1", symbol: "BTCUSDT", positionIdx: 1, side: "Sell" },
                        { orderId: "ORD_SHORT_2", symbol: "BTCUSDT", positionIdx: 2, side: "Buy" }
                    ]
                }
            }), { status: 200 });
        }
        if (u.includes("/v5/order/cancel") && !u.includes("cancel-all")) {
            const body = JSON.parse(String(init.body ?? "{}"));
            canceledOrderIds.push(body.orderId);
            return new Response(JSON.stringify({ retCode: 0, result: { orderId: body.orderId } }), { status: 200 });
        }
        throw new Error(`Unexpected URL: ${u}`);
    };

    const adapter = new BybitV5Adapter(
        { exchange: "BYBIT", environment: "DEMO", apiKey: "k", apiSecret: "s" },
        mockFetch
    );
    const perm = await adapter.checkPermissionsAndConnectivity();
    assert.equal(perm.connected, true);
    assert.equal(perm.canTradeFutures, false, "read-only key MUST report canTradeFutures=false");

    const cancelRes = await adapter.cancelObsoletePositionOrders("BTCUSDT", "LONG", 1);
    assert.equal(cancelRes.success, true);
    assert.deepEqual(canceledOrderIds, ["ORD_LONG_1"], "must NEVER cancel opposite hedge leg ORD_SHORT_2");
});

test("Bybit closed-pnl reconciliation confirms STOP_LOSS_HIT and preserves createdTimeMs as openedAtMs", () => {
    const createdMs = NOW - 5 * 3600_000;
    const recon1 = reconcileExchangePositions({
        userId: "u1",
        exchange: "BYBIT",
        environment: "DEMO",
        existingRecords: [],
        livePositions: [{
            exchange: "BYBIT",
            environment: "DEMO",
            symbol: "BTCUSDT",
            side: "LONG",
            positionIdx: 0,
            positionMode: "ONE_WAY",
            quantity: 0.1,
            entryPrice: 90000,
            markPrice: 89500,
            leverage: 20,
            unrealizedPnlUsd: -50,
            liquidationPrice: 85500,
            stopLoss: 89000,
            takeProfit: 93000,
            exchangeUpdatedAtMs: NOW,
            createdTimeMs: createdMs
        }],
        existingDedupKeys: new Set(),
        nowMs: NOW,
        exchangeReachable: true
    });
    assert.equal(recon1.updatedRecords[0].openedAtMs, createdMs);

    const closedReasonByKey = new Map([["BYBIT:DEMO:BTCUSDT:LONG:0", "STOP_LOSS_HIT"]]);
    const recon2 = reconcileExchangePositions({
        userId: "u1",
        exchange: "BYBIT",
        environment: "DEMO",
        existingRecords: recon1.updatedRecords,
        livePositions: [],
        existingDedupKeys: new Set(),
        nowMs: NOW + 60_000,
        exchangeReachable: true,
        closedReasonByKey
    });
    assert.equal(recon2.emittedEvents[0].eventType, "STOP_LOSS_HIT");
});

test("Binance adapter reads /fapi/v2/account canTrade and merges /fapi/v1/openAlgoOrders best-effort", async () => {
    let sawAlgo = false;
    const mockFetch = async (url) => {
        const u = String(url);
        if (u.includes("/fapi/v1/time")) {
            return new Response(JSON.stringify({ serverTime: NOW }), { status: 200 });
        }
        if (u.includes("/fapi/v1/positionSide/dual")) {
            return new Response(JSON.stringify({ dualSidePosition: false }), { status: 200 });
        }
        if (u.includes("/fapi/v2/account")) {
            return new Response(JSON.stringify({ canTrade: false }), { status: 200 });
        }
        if (u.includes("/fapi/v2/positionRisk")) {
            return new Response(JSON.stringify([{
                symbol: "ETHUSDT",
                positionSide: "BOTH",
                positionAmt: "0.5",
                entryPrice: "3000",
                markPrice: "3050",
                leverage: "10",
                unRealizedProfit: "25",
                liquidationPrice: "2700",
                updateTime: NOW
            }]), { status: 200 });
        }
        if (u.includes("/fapi/v1/openOrders")) {
            return new Response(JSON.stringify([]), { status: 200 });
        }
        if (u.includes("/fapi/v1/openAlgoOrders")) {
            sawAlgo = true;
            return new Response(JSON.stringify([]), { status: 200 });
        }
        throw new Error(`Unexpected URL: ${u}`);
    };
    const adapter = new BinanceFuturesAdapter(
        { exchange: "BINANCE", environment: "TESTNET", apiKey: "k", apiSecret: "s" },
        mockFetch
    );
    const perm = await adapter.checkPermissionsAndConnectivity();
    assert.equal(perm.canTradeFutures, false);
    const positions = await adapter.fetchOpenPositions();
    assert.equal(sawAlgo, true);
    assert.equal(positions.length, 1);
});
