import assert from "node:assert/strict";
import {
    arbitrateTradeDecision,
    buildInstitutionalTradeIntelligence,
    buildSystemHealthSnapshot,
    DEFAULT_ADVISORY_PERMISSIONS,
    describePermissionMode,
    evaluateChaseProtection,
    evaluateGlobalMarketEmergency,
    evaluateMultiScenarios,
    evaluatePortfolioRisk,
    evaluateTwoStageEntry,
    planTradePriorityAndResources,
    bridgeReversalIntelligence
} from "../supabase/functions/_shared/institutional/index.ts";
import {
    createDefaultAutoManagementSettings,
    evaluateExecutionFirewall
} from "../supabase/functions/_shared/executionFirewall.ts";
import { assessReversalProtection } from "../supabase/functions/_shared/smartAdaptive/reversalAndExit.ts";

let passed = 0;
function test(name, fn) {
    fn();
    passed += 1;
    console.log(`PASS: ${name}`);
}

const nowMs = 1_767_000_000_000;

test("1. Default permissions are Advisory Only (all false)", () => {
    assert.equal(describePermissionMode(DEFAULT_ADVISORY_PERMISSIONS), "ADVISORY_ONLY");
    assert.equal(DEFAULT_ADVISORY_PERMISSIONS.allowPartialTp, false);
    assert.equal(DEFAULT_ADVISORY_PERMISSIONS.allowSlAdjustment, false);
    assert.equal(DEFAULT_ADVISORY_PERMISSIONS.allowBreakEven, false);
    assert.equal(DEFAULT_ADVISORY_PERMISSIONS.allowTrailingSl, false);
    assert.equal(DEFAULT_ADVISORY_PERMISSIONS.allowFullExit, false);
});

test("2. Two-Stage Entry: clean setup becomes CONFIRMED_OPPORTUNITY", () => {
    const res = evaluateTwoStageEntry({
        symbol: "BTCUSDT",
        exchange: "BINANCE",
        timeframe: "15m",
        side: "LONG",
        currentPrice: 95100,
        idealEntryPrice: 95000,
        stopLossPrice: 94000,
        takeProfit1Price: 97500,
        atr: 600,
        confidenceScore: 80,
        reversalRiskScore: 22,
        trendStrengthScore: 76,
        breakoutConfirmed: true,
        retestHeld: true,
        inPullbackZone: false,
        volumeExpansionRatio: 1.4,
        mtfAlignedCount: 3,
        totalMtfCount: 4,
        riskFirewallApproved: true,
        nowMs
    });
    assert.equal(res.stage, "CONFIRMED_OPPORTUNITY");
    assert.equal(res.triggerType, "BREAKOUT_RETEST");
    assert.equal(res.chase.recommendation, "ENTER");
});

test("3. Chase Protection: extended entry triggers WAIT or EXPIRE", () => {
    const waitRes = evaluateChaseProtection({
        side: "LONG",
        currentPrice: 95600,
        idealEntryPrice: 95000,
        stopLossPrice: 94000,
        takeProfit1Price: 97500,
        atr: 600
    });
    assert.equal(waitRes.isExtended, true);
    assert.equal(waitRes.recommendation, "WAIT");

    const expireRes = evaluateChaseProtection({
        side: "LONG",
        currentPrice: 97600,
        idealEntryPrice: 95000,
        stopLossPrice: 94000,
        takeProfit1Price: 97500,
        atr: 600
    });
    assert.equal(expireRes.recommendation, "EXPIRE");
});

test("4. Reversal Bridge distinguishes healthy pullback from confirmed reversal", () => {
    const pullbackAssessment = assessReversalProtection({
        side: "LONG",
        markPrice: 95200,
        structuralInvalidationPrice: 93800,
        invalidationTriggeredByEngine: false,
        confirmedReversalAgainstPosition: false,
        earlyReversalWarningAgainstPosition: false,
        reversalRiskScore: 25,
        trendStrengthScore: 78,
        exhaustionProbabilityPct: 20,
        adx14: 28,
        emaAligned: true,
        mtfAlignedCount: 3,
        totalMtfCount: 4,
        currentRoiPct: 12,
        momentumSlope: 2.5
    });
    const pb = bridgeReversalIntelligence({
        assessment: pullbackAssessment,
        side: "LONG",
        markPrice: 95200,
        structuralInvalidationPrice: 93800,
        emaAligned: true,
        adx14: 28,
        mtfAlignedCount: 3,
        totalMtfCount: 4,
        reversalRiskScore: 25,
        trendStrengthScore: 78,
        momentumSlope: 2.5
    });
    assert.equal(pb.state, "NORMAL_TREND");
    assert.equal(pb.isPullbackLikely, true);
    assert.equal(pb.isGenuineReversalSignal, false);

    const termAssessment = assessReversalProtection({
        side: "LONG",
        markPrice: 93500,
        structuralInvalidationPrice: 93800,
        invalidationTriggeredByEngine: true,
        confirmedReversalAgainstPosition: true,
        earlyReversalWarningAgainstPosition: true,
        reversalRiskScore: 88,
        trendStrengthScore: 25,
        exhaustionProbabilityPct: 86,
        adx14: 15,
        emaAligned: false,
        mtfAlignedCount: 1,
        totalMtfCount: 4,
        currentRoiPct: -8,
        momentumSlope: -7
    });
    const term = bridgeReversalIntelligence({
        assessment: termAssessment,
        side: "LONG",
        markPrice: 93500,
        structuralInvalidationPrice: 93800,
        emaAligned: false,
        adx14: 15,
        mtfAlignedCount: 1,
        totalMtfCount: 4,
        reversalRiskScore: 88,
        trendStrengthScore: 25,
        momentumSlope: -7
    });
    assert.equal(term.state, "TREND_TERMINATION");
    assert.equal(term.isGenuineReversalSignal, true);
    assert.equal(term.recommendedActionHint, "FULL_EXIT");
});

test("5. Multi-Scenario hysteresis prevents noisy flipping", () => {
    const rev = bridgeReversalIntelligence({
        assessment: assessReversalProtection({
            side: "LONG",
            markPrice: 95000,
            structuralInvalidationPrice: 93800,
            invalidationTriggeredByEngine: false,
            confirmedReversalAgainstPosition: false,
            earlyReversalWarningAgainstPosition: false,
            reversalRiskScore: 20,
            trendStrengthScore: 72,
            exhaustionProbabilityPct: 15,
            adx14: 26,
            emaAligned: true,
            mtfAlignedCount: 3,
            totalMtfCount: 4,
            currentRoiPct: 10,
            momentumSlope: 2
        }),
        side: "LONG",
        markPrice: 95000,
        structuralInvalidationPrice: 93800,
        emaAligned: true,
        adx14: 26,
        mtfAlignedCount: 3,
        totalMtfCount: 4,
        reversalRiskScore: 20,
        trendStrengthScore: 72,
        momentumSlope: 2
    });
    const s = evaluateMultiScenarios({
        side: "LONG",
        trendStrengthScore: 72,
        reversalRiskScore: 20,
        adx14: 26,
        emaAligned: true,
        breakoutDetected: true,
        inPullback: false,
        reversal: rev,
        previousScenario: "BULLISH",
        hysteresisThreshold: 40,
        nowMs
    });
    assert.equal(s.activeScenario, "BULLISH");
    assert.equal(s.switched, false);
});

test("6. Central AI Decision Arbitration enforces Risk Firewall final veto", () => {
    const intel = buildInstitutionalTradeIntelligence({
        positionKey: "BYBIT:BTCUSDT:LONG:0",
        symbol: "BTCUSDT",
        exchange: "BYBIT",
        side: "LONG",
        markPrice: 93400,
        currentRoiPct: -12,
        leverage: 10,
        hasExchangeStopLoss: true,
        structuralInvalidationPrice: 93800,
        emaAligned: false,
        adx14: 15,
        mtfAlignedCount: 1,
        totalMtfCount: 4,
        reversalRiskScore: 90,
        trendStrengthScore: 20,
        momentumSlope: -8,
        breakoutDetected: false,
        inPullback: false,
        reversalAssessment: assessReversalProtection({
            side: "LONG",
            markPrice: 93400,
            structuralInvalidationPrice: 93800,
            invalidationTriggeredByEngine: true,
            confirmedReversalAgainstPosition: true,
            earlyReversalWarningAgainstPosition: true,
            reversalRiskScore: 90,
            trendStrengthScore: 20,
            exhaustionProbabilityPct: 88,
            adx14: 15,
            emaAligned: false,
            mtfAlignedCount: 1,
            totalMtfCount: 4,
            currentRoiPct: -12,
            momentumSlope: -8
        }),
        profitProtectionRecommendation: "FULL_EXIT",
        profitProtectionReason: "Confirmed trend termination",
        exitTimingScore: 92,
        portfolioRiskLevel: "ELEVATED",
        emergencyLevel: "NORMAL",
        isMarketDataReliable: true,
        exchangeSynced: true,
        riskFirewallApproved: false,
        riskFirewallReasons: ["Full exit permission is OFF (Advisory Only)"],
        geminiConfigured: false,
        nowMs
    });
    assert.equal(intel.arbitration.recommendedAction, "FULL_EXIT");
    assert.equal(intel.arbitration.finalAction, "HOLD");
    assert.equal(intel.arbitration.overriddenByRiskFirewall, true);
    assert.equal(intel.priority.deterministicProtectionActive, true);
    assert.equal(intel.priority.shouldInvokeGemini, false);
});

test("7. Execution Firewall enforces every single granular per-trade permission", () => {
    const baseSettings = {
        ...createDefaultAutoManagementSettings("user-1"),
        globalEnabled: true,
        bybitEnabled: true,
        environment: "DEMO"
    };
    const rules = { qtyStep: 0.001, minQty: 0.001, maxQty: 100, tickSize: 0.1, minNotionalUsd: 5 };
    const livePos = {
        exchange: "BYBIT",
        environment: "DEMO",
        symbol: "BTCUSDT",
        side: "LONG",
        positionIdx: 0,
        positionMode: "ONE_WAY",
        quantity: 0.1,
        entryPrice: 94000,
        markPrice: 96000,
        leverage: 10,
        unrealizedPnlUsd: 200,
        realizedPnlUsd: 0,
        stopLoss: 93000,
        takeProfit: 98000,
        liquidationPrice: 86000,
        updatedAtMs: nowMs
    };

    const cases = [
        { actionKind: "PARTIAL_TP1", key: "allowPartialTp", requestedQty: 0.03 },
        { actionKind: "MOVE_BREAK_EVEN", key: "allowBreakEven", proposedStopLoss: 94100 },
        { actionKind: "UPDATE_TRAILING_SL", key: "allowTrailingSl", proposedStopLoss: 94500 },
        { actionKind: "CLOSE_REMAINING", key: "allowFullExit", requestedQty: 0.1 }
    ];

    for (const c of cases) {
        const denied = evaluateExecutionFirewall({
            actorUserId: "user-1",
            credentialOwnerUserId: "user-1",
            settings: baseSettings,
            managedPosition: {
                userId: "user-1",
                positionKey: "k1",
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
                currentStopLoss: 93000,
                permissions: { ...DEFAULT_ADVISORY_PERMISSIONS }
            },
            liveExchangePosition: livePos,
            actionKind: c.actionKind,
            requestedQty: c.requestedQty,
            proposedStopLoss: c.proposedStopLoss,
            rules,
            idempotencyKey: `idem_denied_${c.actionKind}`,
            alreadyExecutedKeys: new Set(),
            marketDataTimestampMs: nowMs,
            nowMs,
            hasExecutionLock: true
        });
        assert.equal(denied.allowed, false, `${c.actionKind} must be blocked when ${c.key} is false`);

        const allowed = evaluateExecutionFirewall({
            actorUserId: "user-1",
            credentialOwnerUserId: "user-1",
            settings: baseSettings,
            managedPosition: {
                userId: "user-1",
                positionKey: "k1",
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
                currentStopLoss: 93000,
                permissions: { ...DEFAULT_ADVISORY_PERMISSIONS, [c.key]: true }
            },
            liveExchangePosition: livePos,
            actionKind: c.actionKind,
            requestedQty: c.requestedQty,
            proposedStopLoss: c.proposedStopLoss,
            rules,
            idempotencyKey: `idem_allowed_${c.actionKind}`,
            alreadyExecutedKeys: new Set(),
            marketDataTimestampMs: nowMs,
            nowMs,
            hasExecutionLock: true
        });
        assert.equal(allowed.allowed, true, `${c.actionKind} must pass when ${c.key} is true`);
    }
});

test("8. Cross-Exchange Portfolio Risk keeps Binance & Bybit strictly isolated", () => {
    const report = evaluatePortfolioRisk({
        positions: [
            { positionKey: "b1", exchange: "BINANCE", environment: "TESTNET", symbol: "ETHUSDT", side: "LONG", notionalUsd: 1000, leverage: 10, unrealizedPnlUsd: 50 },
            { positionKey: "y1", exchange: "BYBIT", environment: "DEMO", symbol: "SOLUSDT", side: "LONG", notionalUsd: 2000, leverage: 25, unrealizedPnlUsd: -40 }
        ],
        accountSnapshots: [
            { exchange: "BINANCE", environment: "TESTNET", connected: true, accountEquityUsd: 5000, availableMarginUsd: 4000, usedMarginUsd: 1000 },
            { exchange: "BYBIT", environment: "DEMO", connected: true, accountEquityUsd: 8000, availableMarginUsd: 6000, usedMarginUsd: 2000 }
        ],
        nowMs
    });
    assert.equal(report.accounts.length, 2);
    const binance = report.accounts.find((a) => a.exchange === "BINANCE");
    const bybit = report.accounts.find((a) => a.exchange === "BYBIT");
    assert.equal(binance.accountEquityUsd, 5000);
    assert.equal(bybit.accountEquityUsd, 8000);
    assert.equal(report.correlatedGroups.length, 1);
    assert.equal(report.riskLevel, "HIGH");
});

test("9. Global Market Emergency suspends new entries and preserves SL/TP", () => {
    const em = evaluateGlobalMarketEmergency({
        btc15mChangePct: -4.1,
        binanceApiHealthy: true,
        bybitApiHealthy: true,
        stalePositionCount: 0,
        simultaneousReversalCount: 2,
        totalOpenPositions: 2,
        nowMs
    });
    assert.equal(em.level, "EMERGENCY");
    assert.equal(em.suspendNewEntries, true);
    assert.equal(em.preserveExistingSlTp, true);
    assert.equal(em.neverAutoCloseWithoutPermission, true);
});

test("10. System Health never fabricates latency when unmeasured", () => {
    const h = buildSystemHealthSnapshot({
        binanceConfigured: true,
        binanceHealthy: true,
        binanceLastSyncMs: nowMs,
        bybitConfigured: false,
        bybitHealthy: null,
        bybitLastSyncMs: null,
        geminiConfigured: false,
        geminiHealthy: null,
        dbHealthy: true,
        scannerLastRunMs: null,
        positionSyncStaleCount: 0,
        totalOpenPositions: 0,
        fcmConfigured: false,
        nowMs
    });
    assert.equal(h.components.find((c) => c.id === "BINANCE_API")?.latencyMs, null);
    assert.equal(h.components.find((c) => c.id === "BYBIT_API")?.status, "NOT_CONFIGURED");
    assert.equal(h.components.find((c) => c.id === "FCM_NOTIFICATIONS")?.status, "NOT_CONFIGURED");
    assert.equal(h.components.find((c) => c.id === "GEMINI_AI")?.status, "NOT_CONFIGURED");
});

console.log(`\nALL ${passed} INSTITUTIONAL ECOSYSTEM TESTS PASSED.`);
