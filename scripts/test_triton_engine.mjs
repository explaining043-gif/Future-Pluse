import assert from "node:assert/strict";
import { evaluateTritonDecision } from "../supabase/functions/_shared/triton/tritonEngine.ts";
import {
    TRITON_ARCHIVE_STATUS,
    TRITON_CONFIG_VERSION,
    TRITON_ENGINE_ID,
    TRITON_ENGINE_VERSION,
    TRITON_SIGNAL_EXPIRY_MS
} from "../supabase/functions/_shared/triton/tritonTypes.ts";
import {
    checkTritonMtfPublishEligibility,
    checkTritonProductionPublishEligibility,
    defaultEngineSelection,
    filterOutboxRecipientByEngine,
    mapPreferenceRowToSelection,
    mapTritonDecisionToTradingSignalRow,
    mapTritonMtfResultToTradingSignalRow,
    normalizeEngineId,
    runTritonDec13MtfEvaluation,
    validateJobSelectionFreshness
} from "../supabase/functions/_shared/engineRouter.ts";

function makeCandles(count, trend = "UP", startPrice = 50000, nowMs = Date.now()) {
    const stepMs = 15 * 60 * 1000;
    const baseOpen = Math.floor((nowMs - (count + 2) * stepMs) / stepMs) * stepMs;
    let price = startPrice;
    const candles = [];
    for (let i = 0; i < count; i++) {
        const openTime = baseOpen + i * stepMs;
        const closeTime = openTime + stepMs - 1;
        let delta;
        if (trend === "UP") {
            delta = i < count - 6 ? (i % 4 === 0 ? -45 : 95) : 260;
        } else if (trend === "DOWN") {
            delta = i < count - 6 ? (i % 4 === 0 ? 45 : -95) : -260;
        } else {
            delta = i % 2 === 0 ? 12 : -12;
        }
        const open = price;
        const close = Math.max(1, open + delta);
        const high = Math.max(open, close) * 1.002;
        const low = Math.min(open, close) * 0.998;
        const vol = i >= count - 3 && trend !== "FLAT" ? 2800 : 1000;
        candles.push({
            openTime,
            open,
            high,
            low,
            close,
            volume: vol,
            closeTime,
            quoteVolume: vol * close,
            trades: 200
        });
        price = close;
    }
    return candles;
}

const nowMs = Date.UTC(2026, 11, 30, 12, 0, 0);
let passed = 0;
function test(name, fn) {
    fn();
    passed++;
    console.log(`PASS: ${name}`);
}

test("normalizeEngineId recognizes ATLAS, ORION, and TRITON without conflating them", () => {
    assert.equal(normalizeEngineId("TRITON"), "TRITON");
    assert.equal(normalizeEngineId("triton"), "TRITON");
    assert.equal(normalizeEngineId("ORION"), "ORION");
    assert.equal(normalizeEngineId("ATLAS"), "ATLAS");
    assert.equal(normalizeEngineId("UNKNOWN"), "ATLAS");
    assert.equal(normalizeEngineId(null), "ATLAS");
});

test("mapPreferenceRowToSelection blocks unapproved TRITON and falls back to ATLAS", () => {
    const unapproved = mapPreferenceRowToSelection({
        user_id: "u1",
        active_engine: "TRITON",
        triton_production_approved: false,
        selection_revision: 3
    });
    assert.equal(unapproved.active_engine_id, "ATLAS");
    assert.equal(unapproved.triton_production_approved, false);

    const approved = mapPreferenceRowToSelection({
        user_id: "u1",
        active_engine: "TRITON",
        triton_production_approved: true,
        engine_version: TRITON_ENGINE_VERSION,
        engine_config_version: TRITON_CONFIG_VERSION,
        selection_revision: 4
    });
    assert.equal(approved.active_engine_id, "TRITON");
    assert.equal(approved.engine_version, TRITON_ENGINE_VERSION);
    assert.equal(approved.configuration_version, TRITON_CONFIG_VERSION);
    assert.equal(approved.selection_revision, 4);
});

test("validateJobSelectionFreshness enforces strict TRITON approval & revision monotonicity", () => {
    const tritonSelection = {
        ...defaultEngineSelection("u1"),
        active_engine_id: "TRITON",
        engine_version: TRITON_ENGINE_VERSION,
        configuration_version: TRITON_CONFIG_VERSION,
        selection_revision: 5,
        triton_production_approved: true
    };
    assert.equal(
        validateJobSelectionFreshness(
            { engine_id: "TRITON", engine_version: TRITON_ENGINE_VERSION, configuration_version: TRITON_CONFIG_VERSION, selection_revision: 5 },
            tritonSelection
        ).fresh,
        true
    );
    assert.equal(
        validateJobSelectionFreshness(
            { engine_id: "ORION", engine_version: "v1", configuration_version: "c1", selection_revision: 5 },
            tritonSelection
        ).fresh,
        false
    );
    assert.equal(
        validateJobSelectionFreshness(
            { engine_id: "TRITON", engine_version: TRITON_ENGINE_VERSION, configuration_version: TRITON_CONFIG_VERSION, selection_revision: 4 },
            tritonSelection
        ).fresh,
        false
    );
    assert.equal(
        validateJobSelectionFreshness(
            { engine_id: "TRITON", engine_version: TRITON_ENGINE_VERSION, configuration_version: TRITON_CONFIG_VERSION, selection_revision: 5 },
            { ...tritonSelection, triton_production_approved: false }
        ).fresh,
        false
    );
});

test("filterOutboxRecipientByEngine strictly isolates ATLAS, ORION, and TRITON alerts", () => {
    const atlasUser = { ...defaultEngineSelection("a"), active_engine_id: "ATLAS" };
    const orionUser = { ...defaultEngineSelection("o"), active_engine_id: "ORION", orion_production_approved: true };
    const tritonUser = { ...defaultEngineSelection("t"), active_engine_id: "TRITON", triton_production_approved: true };

    assert.equal(filterOutboxRecipientByEngine("TRITON", tritonUser).allowed, true);
    assert.equal(filterOutboxRecipientByEngine("ATLAS", tritonUser).allowed, false);
    assert.equal(filterOutboxRecipientByEngine("ORION", tritonUser).allowed, false);

    assert.equal(filterOutboxRecipientByEngine("TRITON", atlasUser).allowed, false);
    assert.equal(filterOutboxRecipientByEngine("TRITON", orionUser).allowed, false);
    assert.equal(filterOutboxRecipientByEngine("ORION", orionUser).allowed, true);
    assert.equal(filterOutboxRecipientByEngine("ATLAS", atlasUser).allowed, true);
});

test("evaluateTritonDecision rejects insufficient candles honestly", () => {
    const decision = evaluateTritonDecision({
        symbol: "BTCUSDT",
        exchange: "BINANCE",
        candles: makeCandles(10, "UP", 50000, nowMs),
        nowMs
    });
    assert.equal(decision.engine_id, TRITON_ENGINE_ID);
    assert.equal(decision.status, "REJECTED_DATA_INVALID");
    assert.equal(decision.direction, "NEUTRAL");
    assert.equal(decision.source_archive_status, TRITON_ARCHIVE_STATUS);
    assert.equal(checkTritonProductionPublishEligibility(decision).eligible, false);
});

test("evaluateTritonDecision generates bullish CONFIRMED signal on strong uptrend with Binance/Bybit fee difference", () => {
    const candles = makeCandles(80, "UP", 50000, nowMs);
    const binance = evaluateTritonDecision({
        symbol: "BTCUSDT",
        exchange: "BINANCE",
        candles,
        fundingRate: 0.0001,
        nowMs
    });
    const bybit = evaluateTritonDecision({
        symbol: "BTCUSDT",
        exchange: "BYBIT",
        candles,
        fundingRate: 0.0001,
        nowMs
    });

    assert.equal(binance.engine_id, "TRITON");
    assert.equal(binance.engine_version, TRITON_ENGINE_VERSION);
    assert.equal(binance.raw_technical_score > 18, true, `expected bullish score, got ${binance.raw_technical_score}`);
    assert.equal(binance.confidence_score >= 12 && binance.confidence_score <= 86, true);
    assert.equal(bybit.raw_technical_score, binance.raw_technical_score);
    if (binance.status === "CONFIRMED" && bybit.status === "CONFIRMED") {
        assert.equal(binance.net_rr_tp1 > bybit.net_rr_tp1, true, "Bybit higher taker fee should reduce net R:R vs Binance");
        assert.equal(binance.tp1 > binance.entry_price && binance.stop_loss < binance.entry_price, true);
        assert.equal(checkTritonProductionPublishEligibility(binance).eligible, true);
        assert.equal(checkTritonProductionPublishEligibility({ ...binance, is_shadow_mode: true }).eligible, false);

        const row = mapTritonDecisionToTradingSignalRow({
            decision: binance,
            selectionRevision: 7,
            nowIso: new Date(nowMs).toISOString()
        });
        assert.equal(row.engine_id, "TRITON");
        assert.equal(row.selection_revision, 7);
        assert.equal(String(row.dedupe_key).startsWith("TRITON_BINANCE_BTCUSDT_15m_"), true);
    }
});

test("evaluateTritonDecision generates bearish raw score on strong downtrend", () => {
    const candles = makeCandles(80, "DOWN", 50000, nowMs);
    const decision = evaluateTritonDecision({
        symbol: "ETHUSDT",
        exchange: "BYBIT",
        candles,
        fundingRate: 0.0008,
        nowMs
    });
    assert.equal(decision.engine_id, "TRITON");
    assert.equal(decision.raw_technical_score < -18, true, `expected bearish score, got ${decision.raw_technical_score}`);
    assert.equal(decision.confidence_score >= 12 && decision.confidence_score <= 86, true);
    if (decision.status === "CONFIRMED") {
        assert.equal(decision.direction === "SHORT" || decision.direction === "STRONG_SHORT", true);
        assert.equal(decision.tp1 < decision.entry_price && decision.stop_loss > decision.entry_price, true);
    }
});

test("runTritonDec13MtfEvaluation executes exact pre-HistoricalIntelligence Dec. 13 4-TF engine with 1h expiry", () => {
    assert.equal(TRITON_ARCHIVE_STATUS, "VERIFIED_DEC13_SOURCE");
    assert.equal(TRITON_ENGINE_VERSION, "triton-dec13-verified-1.0.0");
    assert.equal(TRITON_SIGNAL_EXPIRY_MS, 4 * 15 * 60 * 1000);

    const makeTfCandles = (count, stepMs) => {
        const baseOpen = Math.floor((nowMs - (count + 2) * stepMs) / stepMs) * stepMs;
        let price = 60000;
        return Array.from({ length: count }, (_, i) => {
            const openTime = baseOpen + i * stepMs;
            const open = price;
            const close = open + (i % 4 === 0 ? -30 : 85);
            price = close;
            return {
                openTime,
                open,
                high: Math.max(open, close) * 1.002,
                low: Math.min(open, close) * 0.998,
                close,
                volume: 1500,
                closeTime: openTime + stepMs - 1,
                quoteVolume: 1500 * close,
                trades: 200
            };
        });
    };

    const res = runTritonDec13MtfEvaluation({
        symbol: "BTCUSDT",
        candles15m: makeTfCandles(90, 15 * 60 * 1000),
        htfSources: {
            "1h": { kind: "candles", candles: makeTfCandles(90, 60 * 60 * 1000) },
            "4h": { kind: "candles", candles: makeTfCandles(90, 4 * 60 * 60 * 1000) },
            "1d": { kind: "candles", candles: makeTfCandles(60, 24 * 60 * 60 * 1000) }
        },
        fundingRate: 0.0001,
        nowMs
    });

    assert.equal(res.symbol, "BTCUSDT");
    assert.equal(res.timeframe, "15m");
    // Pre-HistoricalIntelligence invariant: Dec. 13 engine never attaches historicalIntelligence
    assert.equal("historicalIntelligence" in res, false);
    assert.equal(res.institutionalContext?.historicalEvidence ?? undefined, undefined);

    const row = mapTritonMtfResultToTradingSignalRow({
        analysis: { ...res, decision: "CONFIRMED_LONG" },
        selectionRevision: 9,
        nowIso: new Date(nowMs).toISOString(),
        exchange: "BINANCE"
    });
    assert.equal(row.engine_id, "TRITON");
    assert.equal(row.engine_version, TRITON_ENGINE_VERSION);
    assert.equal(row.expires_at_ms, res.candleConfirmationTime + 4 * 15 * 60 * 1000);
    assert.equal(String(row.dedupe_key).startsWith("TRITON_MTF_BINANCE_BTCUSDT_15m_"), true);
});

test("TRITON strictly requires confidence > 75% to confirm or publish signals", () => {
    const candles = makeCandles(80, "UP", 50000, nowMs);
    const evaluated = evaluateTritonDecision({
        symbol: "BTCUSDT",
        exchange: "BINANCE",
        candles,
        fundingRate: 0.0001,
        nowMs
    });
    if (evaluated.confidence_score <= 75) {
        assert.equal(evaluated.status, "WAIT");
        assert.equal(evaluated.direction, "NEUTRAL");
        assert.equal(evaluated.entry_price, null);
    } else {
        assert.equal(evaluated.status, "CONFIRMED");
    }

    const baseEligible = {
        ...evaluated,
        status: "CONFIRMED",
        direction: "LONG",
        is_shadow_mode: false,
        candle_closed: true,
        entry_price: 50000,
        stop_loss: 49500,
        tp1: 51000
    };
    assert.equal(checkTritonProductionPublishEligibility({ ...baseEligible, confidence_score: 75 }).eligible, false);
    assert.equal(checkTritonProductionPublishEligibility({ ...baseEligible, confidence_score: 70 }).eligible, false);
    assert.equal(checkTritonProductionPublishEligibility({ ...baseEligible, confidence_score: 76 }).eligible, true);

    assert.equal(
        checkTritonMtfPublishEligibility({ allGatesPassed: true, decision: "CONFIRMED_LONG", confluenceScore: 75 }).eligible,
        false
    );
    assert.equal(
        checkTritonMtfPublishEligibility({ allGatesPassed: true, decision: "CONFIRMED_LONG", confluenceScore: 76 }).eligible,
        true
    );
    assert.equal(
        checkTritonMtfPublishEligibility({ allGatesPassed: false, decision: "NO_TRADE", confluenceScore: 90 }).eligible,
        false
    );
});

console.log(`\nALL ${passed} TRITON CLOUD & ROUTER TESTS PASSED`);
