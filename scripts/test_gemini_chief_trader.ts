/**
 * Test Suite for Gemini Chief Trader, Function Calling Tools, Risk Firewall, and Price Watcher.
 */

import { GEMINI_TOOL_DECLARATIONS } from "../supabase/functions/_shared/geminiToolDeclarations.ts";
import { executeGeminiTool, type ToolExecutionContext } from "../supabase/functions/_shared/geminiToolExecutor.ts";
import { validateTradeWithRiskFirewall } from "../supabase/functions/_shared/riskFirewall.ts";
import { evaluateZoneConfirmation } from "../supabase/functions/_shared/geminiConfirmationEngine.ts";
import type { PredictiveEntryZone } from "../supabase/functions/_shared/geminiChiefTrader.ts";

function assert(condition: boolean, msg: string) {
    if (!condition) {
        console.error(`[FAIL] ${msg}`);
        process.exit(1);
    }
    console.log(`[PASS] ${msg}`);
}

async function runTests() {
    console.log("=== RUNNING GEMINI CHIEF TRADER & RISK FIREWALL TESTS ===");

    // 1. Tool Declarations check
    assert(GEMINI_TOOL_DECLARATIONS.length === 27, `Expected 27 tool declarations, got ${GEMINI_TOOL_DECLARATIONS.length}`);
    const toolNames = new Set(GEMINI_TOOL_DECLARATIONS.map(t => t.name));
    assert(toolNames.has("get_live_market_data"), "Has get_live_market_data tool");
    assert(toolNames.has("analyze_market_structure"), "Has analyze_market_structure tool");
    assert(toolNames.has("analyze_fibonacci_levels"), "Has analyze_fibonacci_levels tool");
    assert(toolNames.has("analyze_elliott_wave"), "Has analyze_elliott_wave tool");
    assert(toolNames.has("detect_liquidity_pools"), "Has detect_liquidity_pools tool");
    assert(toolNames.has("identify_order_blocks"), "Has identify_order_blocks tool");
    assert(toolNames.has("analyze_smart_entry_timing"), "Has analyze_smart_entry_timing tool");
    assert(toolNames.has("calculate_structural_risk"), "Has calculate_structural_risk tool");

    // 2. Tool Execution check (offline mock context)
    const mockCtx: ToolExecutionContext = {
        symbol: "BTCUSDT",
        fundingRate: 0.0001,
        nowMs: 1700000000000
    };

    const riskToolExec = await executeGeminiTool("calculate_structural_risk", {
        symbol: "BTCUSDT",
        direction: "LONG",
        entryPrice: "90000",
        proposedSl: "88500",
        proposedTp1: "93500"
    }, mockCtx);

    assert(riskToolExec.log.success, "calculate_structural_risk tool executed successfully");
    assert(riskToolExec.result.rawRiskReward >= 2.0, "Risk/Reward >= 2.0");
    assert(riskToolExec.result.isSlCorrectSide === true, "SL is on correct side for LONG");
    assert(riskToolExec.result.passesMinRrThreshold === true, "Passes min RR threshold");

    // 3. Risk Firewall Validation tests
    const validLong = validateTradeWithRiskFirewall({
        symbol: "BTCUSDT",
        direction: "LONG",
        currentPrice: 90000,
        entryPrice: 90000,
        stopLoss: 88500,
        tp1: 93500,
        expectedRiskReward: 2.33,
        marketDataTimestampMs: 1700000000000,
        nowMs: 1700000000000 + 10000
    });
    assert(validLong.passed === true, "Valid LONG trade passes Risk Firewall");
    assert(validLong.vetoEnforced === false, "Veto not enforced for valid trade");
    assert(validLong.riskMetrics.netRr >= 1.5, "Net R:R >= 1.5");

    // Inverted SL
    const invertedSl = validateTradeWithRiskFirewall({
        symbol: "BTCUSDT",
        direction: "LONG",
        currentPrice: 90000,
        entryPrice: 90000,
        stopLoss: 91500, // Inverted! Above entry
        tp1: 93500,
        expectedRiskReward: 2.0,
        marketDataTimestampMs: 1700000000000,
        nowMs: 1700000000000 + 10000
    });
    assert(invertedSl.passed === false, "Inverted SL is vetoed by Risk Firewall");
    assert(invertedSl.vetoEnforced === true, "Veto enforced for inverted SL");

    // Insufficient RR (< 1.5)
    const lowRr = validateTradeWithRiskFirewall({
        symbol: "BTCUSDT",
        direction: "LONG",
        currentPrice: 90000,
        entryPrice: 90000,
        stopLoss: 88000, // risk = 2000
        tp1: 91000,      // reward = 1000, RR = 0.5
        expectedRiskReward: 0.5,
        marketDataTimestampMs: 1700000000000,
        nowMs: 1700000000000 + 10000
    });
    assert(lowRr.passed === false, "Low RR (<1.5) is vetoed by Risk Firewall");
    assert(lowRr.rejectionReasons.some(r => r.includes("below minimum threshold")), "Rejection reason mentions RR threshold");

    // Stale Data
    const staleData = validateTradeWithRiskFirewall({
        symbol: "BTCUSDT",
        direction: "LONG",
        currentPrice: 90000,
        entryPrice: 90000,
        stopLoss: 88500,
        tp1: 93500,
        expectedRiskReward: 2.33,
        marketDataTimestampMs: 1700000000000 - 600_000, // 10 min old
        nowMs: 1700000000000
    });
    assert(staleData.passed === false, "Stale market data (> 5 min) is vetoed by Risk Firewall");

    console.log("=== ALL GEMINI CHIEF TRADER & RISK FIREWALL TESTS PASSED ===");
}

runTests().catch(err => {
    console.error(err);
    process.exit(1);
});
