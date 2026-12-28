import test from "node:test";
import assert from "node:assert/strict";

import {
    ATLAS_CONFIG_VERSION,
    ATLAS_ENGINE_ID,
    ATLAS_ENGINE_VERSION,
    buildSharedOrionBundleFromBinanceCandles,
    checkOrionProductionPublishEligibility,
    defaultEngineSelection,
    filterOutboxRecipientByEngine,
    mapOrionDecisionToTradingSignalRow,
    mapPreferenceRowToSelection,
    resolveActiveEngineGroups,
    resolveUserEngineSelection,
    runOrionEngineEvaluation,
    validateJobSelectionFreshness
} from "../supabase/functions/_shared/engineRouter.ts";
import { buildHighPriorityDataFcmPayload } from "../supabase/functions/_shared/fcmPayload.ts";
import { ORION_CONFIG_VERSION, ORION_ENGINE_ID, ORION_ENGINE_VERSION } from "../supabase/functions/_shared/orion/orionTypes.ts";

function makeMockSupabase(tables = {}) {
    return {
        from(tableName) {
            const rows = tables[tableName] ?? [];
            const filters = [];
            let singleMode = false;
            const builder = {
                select() {
                    return builder;
                },
                eq(col, val) {
                    filters.push((r) => r[col] === val);
                    return builder;
                },
                maybeSingle() {
                    singleMode = true;
                    return builder;
                },
                then(resolve) {
                    if (tableName in tables && tables[tableName] instanceof Error) {
                        resolve({ data: null, error: tables[tableName] });
                        return;
                    }
                    const matched = rows.filter((r) => filters.every((fn) => fn(r)));
                    resolve({
                        data: singleMode ? (matched[0] ?? null) : matched,
                        error: null
                    });
                }
            };
            return builder;
        }
    };
}

function buildCandles(count, startPrice, stepPct, baseTime = 1_700_000_000_000, tfMs = 900_000) {
    const out = [];
    let p = startPrice;
    for (let i = 0; i < count; i++) {
        const open = p;
        const close = open * (1 + stepPct);
        out.push({
            openTime: baseTime + i * tfMs,
            open,
            high: Math.max(open, close) * 1.004,
            low: Math.min(open, close) * 0.996,
            close,
            volume: 1500 + (i % 5) * 200,
            closeTime: baseTime + (i + 1) * tfMs - 1,
            quoteVolume: 1500 * close,
            trades: 200
        });
        p = close;
    }
    return out;
}

test("default engine selection is ATLAS with live_auto_trading_enabled=false", () => {
    const sel = defaultEngineSelection("user-1");
    assert.equal(sel.active_engine_id, ATLAS_ENGINE_ID);
    assert.equal(sel.engine_version, ATLAS_ENGINE_VERSION);
    assert.equal(sel.configuration_version, ATLAS_CONFIG_VERSION);
    assert.equal(sel.orion_shadow_mode_enabled, true);
    assert.equal(sel.orion_production_approved, false);
    assert.equal(sel.live_auto_trading_enabled, false);
});

test("mapPreferenceRowToSelection downgrades unapproved ORION safely to ATLAS", () => {
    const unapproved = mapPreferenceRowToSelection({
        user_id: "u1",
        active_engine: "ORION",
        orion_production_approved: false,
        selection_revision: 4
    });
    assert.equal(unapproved.active_engine_id, "ATLAS");
    assert.equal(unapproved.selection_revision, 4);
    assert.equal(unapproved.orion_production_approved, false);

    const approved = mapPreferenceRowToSelection({
        user_id: "u1",
        active_engine: "ORION",
        engine_version: ORION_ENGINE_VERSION,
        engine_config_version: ORION_CONFIG_VERSION,
        orion_production_approved: true,
        selection_revision: 5,
        activation_status: "ACTIVE"
    });
    assert.equal(approved.active_engine_id, "ORION");
    assert.equal(approved.engine_version, ORION_ENGINE_VERSION);
    assert.equal(approved.configuration_version, ORION_CONFIG_VERSION);
    assert.equal(approved.selection_revision, 5);
});

test("resolveUserEngineSelection returns DB row or safe ATLAS fallback", async () => {
    const supabase = makeMockSupabase({
        user_engine_preferences: [
            {
                user_id: "u-orion",
                active_engine: "ORION",
                orion_production_approved: true,
                engine_version: ORION_ENGINE_VERSION,
                engine_config_version: ORION_CONFIG_VERSION,
                selection_revision: 7
            }
        ]
    });
    const orionSel = await resolveUserEngineSelection(supabase, "u-orion");
    assert.equal(orionSel.active_engine_id, "ORION");
    assert.equal(orionSel.selection_revision, 7);

    const missingSel = await resolveUserEngineSelection(supabase, "u-missing");
    assert.equal(missingSel.active_engine_id, "ATLAS");
});

test("resolveActiveEngineGroups drives Active-Engine-Driven Cloud Scanning accurately", async () => {
    // 1. ATLAS-only user
    const atlasOnly = await resolveActiveEngineGroups(makeMockSupabase({
        user_engine_preferences: [{ user_id: "u1", active_engine: "ATLAS", selection_revision: 2 }],
        fcm_device_tokens: [{ user_id: "u1", notifications_enabled: true }]
    }));
    assert.deepEqual(atlasOnly.activeEngines, ["ATLAS"]);
    assert.equal(atlasOnly.hasOrionUsers, false);

    // 2. ORION-only approved user (zero ATLAS users/unlinked tokens)
    const orionOnly = await resolveActiveEngineGroups(makeMockSupabase({
        user_engine_preferences: [
            { user_id: "u2", active_engine: "ORION", orion_production_approved: true, selection_revision: 3 }
        ],
        fcm_device_tokens: [{ user_id: "u2", notifications_enabled: true }]
    }));
    assert.deepEqual(orionOnly.activeEngines, ["ORION"]);
    assert.equal(orionOnly.hasAtlasUsers, false);
    assert.equal(orionOnly.hasOrionUsers, true);
    assert.equal(orionOnly.minOrionRevision, 3);
    assert.equal(orionOnly.maxOrionRevision, 3);

    // 3. Dual active users (ATLAS + approved ORION)
    const dual = await resolveActiveEngineGroups(makeMockSupabase({
        user_engine_preferences: [
            { user_id: "u1", active_engine: "ATLAS", selection_revision: 2 },
            { user_id: "u2", active_engine: "ORION", orion_production_approved: true, selection_revision: 4 }
        ],
        fcm_device_tokens: []
    }));
    assert.deepEqual(dual.activeEngines, ["ATLAS", "ORION"]);
    assert.equal(dual.atlasCount, 1);
    assert.equal(dual.orionCount, 1);

    // 4. Unapproved ORION user is downgraded to ATLAS (never triggers ORION scan)
    const unapproved = await resolveActiveEngineGroups(makeMockSupabase({
        user_engine_preferences: [
            { user_id: "u3", active_engine: "ORION", orion_production_approved: false, selection_revision: 2 }
        ],
        fcm_device_tokens: []
    }));
    assert.deepEqual(unapproved.activeEngines, ["ATLAS"]);
    assert.equal(unapproved.hasOrionUsers, false);

    // 5. Empty database defaults safely to ATLAS
    const empty = await resolveActiveEngineGroups(makeMockSupabase({
        user_engine_preferences: [],
        fcm_device_tokens: []
    }));
    assert.deepEqual(empty.activeEngines, ["ATLAS"]);
    assert.equal(empty.degradedReason, null);
});

test("validateJobSelectionFreshness rejects stale engine, stale revision, and unapproved ORION", () => {
    const orionCurrent = {
        ...defaultEngineSelection("u1"),
        active_engine_id: "ORION",
        engine_version: ORION_ENGINE_VERSION,
        configuration_version: ORION_CONFIG_VERSION,
        selection_revision: 5,
        orion_production_approved: true
    };

    const wrongEngine = validateJobSelectionFreshness(
        { engine_id: "ATLAS", engine_version: ATLAS_ENGINE_VERSION, configuration_version: ATLAS_CONFIG_VERSION, selection_revision: 5 },
        orionCurrent
    );
    assert.equal(wrongEngine.fresh, false);

    const oldRev = validateJobSelectionFreshness(
        { engine_id: "ORION", engine_version: ORION_ENGINE_VERSION, configuration_version: ORION_CONFIG_VERSION, selection_revision: 4 },
        orionCurrent
    );
    assert.equal(oldRev.fresh, false);

    const unapproved = validateJobSelectionFreshness(
        { engine_id: "ORION", engine_version: ORION_ENGINE_VERSION, configuration_version: ORION_CONFIG_VERSION, selection_revision: 5 },
        { ...orionCurrent, orion_production_approved: false }
    );
    assert.equal(unapproved.fresh, false);

    const valid = validateJobSelectionFreshness(
        { engine_id: "ORION", engine_version: ORION_ENGINE_VERSION, configuration_version: ORION_CONFIG_VERSION, selection_revision: 5 },
        orionCurrent
    );
    assert.equal(valid.fresh, true);
});

test("filterOutboxRecipientByEngine prevents cross-engine notification leaks", () => {
    const atlasUser = defaultEngineSelection("u-atlas");
    const orionUser = {
        ...defaultEngineSelection("u-orion"),
        active_engine_id: "ORION",
        orion_production_approved: true
    };
    const unapprovedOrionUser = {
        ...defaultEngineSelection("u-unapproved"),
        active_engine_id: "ORION",
        orion_production_approved: false
    };

    assert.equal(filterOutboxRecipientByEngine("ATLAS", atlasUser).allowed, true);
    assert.equal(filterOutboxRecipientByEngine("ORION", atlasUser).allowed, false);
    assert.equal(filterOutboxRecipientByEngine("ORION", orionUser).allowed, true);
    assert.equal(filterOutboxRecipientByEngine("ATLAS", orionUser).allowed, false);
    assert.equal(filterOutboxRecipientByEngine("ORION", unapprovedOrionUser).allowed, false);
});

test("checkOrionProductionPublishEligibility strictly isolates Shadow Mode and incomplete signals", () => {
    const baseConfirmed = {
        signal_id: "orion_1",
        exchange: "BINANCE",
        symbol: "BTCUSDT",
        engine_id: ORION_ENGINE_ID,
        engine_version: ORION_ENGINE_VERSION,
        configuration_version: ORION_CONFIG_VERSION,
        timeframe: "15m",
        candle_timestamp: 1_700_000_000_000,
        candle_closed: true,
        direction: "LONG",
        status: "CONFIRMED",
        confidence_score: 82,
        adaptive_threshold: 68,
        confidence_level: "HIGH",
        market_regime: "STRONG_BULLISH_TREND",
        trend_lifecycle: "EARLY_TREND",
        selected_strategy: "TREND_CONTINUATION",
        entry_timing_state: "OPTIMAL_EARLY",
        reversal_risk_level: "LOW",
        entry_price: 90000,
        stop_loss: 88500,
        take_profit_levels: [92500, 94500, 97000],
        net_risk_reward: 1.65,
        invalidation_reason: null,
        status_transition_reason: "Confirmed",
        ai_vision_status: "NOT_NEEDED",
        mtf_matrix: [],
        evidence_breakdown: { headlineSummary: ["1D LONG", "4H LONG"] },
        annotations_json: [],
        is_shadow_mode: false
    };

    assert.equal(checkOrionProductionPublishEligibility({ ...baseConfirmed, is_shadow_mode: true }).eligible, false);
    assert.equal(checkOrionProductionPublishEligibility({ ...baseConfirmed, candle_closed: false }).eligible, false);
    assert.equal(checkOrionProductionPublishEligibility({ ...baseConfirmed, status: "WATCH" }).eligible, false);
    assert.equal(checkOrionProductionPublishEligibility({ ...baseConfirmed, entry_price: null }).eligible, false);
    assert.equal(checkOrionProductionPublishEligibility({ ...baseConfirmed, engine_id: "ATLAS" }).eligible, false);
    assert.equal(checkOrionProductionPublishEligibility(baseConfirmed).eligible, true);

    const row = mapOrionDecisionToTradingSignalRow({
        decision: baseConfirmed,
        selectionRevision: 9,
        nowIso: "2026-12-28T00:00:00.000Z"
    });
    assert.equal(row.engine_id, "ORION");
    assert.equal(row.engine_version, ORION_ENGINE_VERSION);
    assert.equal(row.configuration_version, ORION_CONFIG_VERSION);
    assert.equal(row.selection_revision, 9);
    assert.equal(row.direction, "CONFIRMED_LONG");
    assert.ok(String(row.dedupe_key).startsWith("ORION_"));
});

test("buildSharedOrionBundleFromBinanceCandles & runOrionEngineEvaluation produce ORION-tagged decision", () => {
    const nowMs = 1_700_000_000_000 + 100 * 900_000;
    const bundle = buildSharedOrionBundleFromBinanceCandles({
        symbol: "BTCUSDT",
        candles15m: buildCandles(80, 60000, 0.002, nowMs - 80 * 900_000, 900_000),
        candles1h: buildCandles(80, 58000, 0.003, nowMs - 80 * 3_600_000, 3_600_000),
        candles4h: buildCandles(80, 54000, 0.004, nowMs - 80 * 14_400_000, 14_400_000),
        candles1d: buildCandles(80, 48000, 0.006, nowMs - 80 * 86_400_000, 86_400_000),
        fundingRate: 0.0001,
        nowMs
    });
    assert.ok(bundle !== null);
    const decision = runOrionEngineEvaluation({
        bundle,
        userId: "u-test",
        isShadowMode: true
    });
    assert.equal(decision.engine_id, ORION_ENGINE_ID);
    assert.equal(decision.is_shadow_mode, true);
    assert.equal(checkOrionProductionPublishEligibility(decision).eligible, false);
});

test("buildHighPriorityDataFcmPayload stamps [ORION]/[ATLAS] badge and engine provenance keys", () => {
    const orionPayload = buildHighPriorityDataFcmPayload({
        token: "tok-1",
        eventId: "evt-1",
        sig: {
            signal_id: "sig-orion-1",
            symbol: "ETHUSDT",
            direction: "CONFIRMED_LONG",
            entry_timeframe: "15m",
            entry_price: 3400,
            stop_loss: 3320,
            tp1: 3550,
            confidence_score: 84,
            engine_id: "ORION",
            engine_version: ORION_ENGINE_VERSION,
            configuration_version: ORION_CONFIG_VERSION,
            selection_revision: 6
        }
    });
    assert.ok(orionPayload.message.notification.title.startsWith("[ORION] "));
    assert.equal(orionPayload.message.data.engine_id, "ORION");
    assert.equal(orionPayload.message.data.engine_version, ORION_ENGINE_VERSION);
    assert.equal(orionPayload.message.data.configuration_version, ORION_CONFIG_VERSION);
    assert.equal(orionPayload.message.data.selection_revision, "6");

    const atlasPayload = buildHighPriorityDataFcmPayload({
        token: "tok-2",
        eventId: "evt-2",
        sig: {
            signal_id: "sig-atlas-1",
            symbol: "BTCUSDT",
            direction: "CONFIRMED_SHORT",
            entry_timeframe: "15m",
            entry_price: 90000,
            stop_loss: 91000,
            tp1: 88000,
            confidence_score: 80
        }
    });
    assert.ok(atlasPayload.message.notification.title.startsWith("[ATLAS] "));
    assert.equal(atlasPayload.message.data.engine_id, "ATLAS");
});
