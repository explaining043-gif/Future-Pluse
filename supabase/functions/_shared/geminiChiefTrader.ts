/**
 * Gemini Chief Trader - Autonomous Institutional Analyst with Function Calling.
 * Conducts multi-turn tool calling, generates Bullish and Bearish scenarios,
 * selects evidence-backed predictive entry zones, and initiates WATCHING_ZONE state.
 */

import { GEMINI_TOOL_DECLARATIONS } from "./geminiToolDeclarations.ts";
import { executeGeminiTool, type ToolCallLog, type ToolExecutionContext } from "./geminiToolExecutor.ts";
import type { CloudAnalysisResult } from "./mtfEngine.ts";
import { validateTradeWithRiskFirewall } from "./riskFirewall.ts";

export interface PredictiveEntryZone {
    symbol: string;
    direction: "LONG" | "SHORT" | "NO_TRADE";
    entryZoneLow: number;
    entryZoneHigh: number;
    preferredEntryPrice: number;
    structuralStopLoss: number;
    tp1: number;
    tp2: number;
    tp3: number;
    expectedRiskReward: number;
    confirmationConditions: string[];
    invalidationPrice: number;
    expiresAtMs: number;
    supportingEvidence: string[];
    opposingEvidence: string[];
    setupStatus: "WATCHING_ZONE" | "ZONE_REACHED" | "CONFIRMED_LONG" | "CONFIRMED_SHORT" | "WAIT" | "REJECTED" | "INVALIDATED" | "EXPIRED";
}

export interface ScenarioDetail {
    direction: "LONG" | "SHORT" | "NEUTRAL";
    rationale: string;
    supportingStructure: string;
    keySupport: number;
    keyResistance: number;
    liquidityTargets: string[];
    fibonacciConfluence: string;
    elliottWaveInterpretation: string;
    confirmationConditions: string[];
    invalidationLevel: number;
    targetAreas: string[];
}

export interface GeminiChiefTraderForecast {
    forecastId: string;
    symbol: string;
    createdAtMs: number;
    marketDataTimestampMs: number;
    currentPrice: number;
    marketRegime: string;
    macroBias: string;
    primaryScenario: ScenarioDetail;
    alternativeScenario: ScenarioDetail;
    selectedDirection: "LONG" | "SHORT" | "NO_TRADE";
    predictiveEntryZone: PredictiveEntryZone | null;
    toolCallLogs: ToolCallLog[];
    modelUsed: string;
    promptVersion: string;
    finalDecision: "WATCHING_ZONE" | "WAIT" | "REJECT_SETUP" | "AI_UNAVAILABLE";
    decisionReason: string;
    isAiApproved: boolean;
}

export const CHIEF_TRADER_SYSTEM_PROMPT = `You are the CHIEF INSTITUTIONAL TRADER and Senior Market Analyst for FuturePlus.
You act as an experienced discretionary and quantitative institutional crypto futures trader analyzing Binance USDT-M perpetual contracts.

YOUR MANDATE:
1. You have full analytical authority. Existing mathematical engines are your analytical tools.
2. You do NOT assume the current live market price is an immediate entry.
3. You must independently construct two competing market scenarios:
   - A. BULLISH SCENARIO (structure, key support, upside liquidity, Fib confluence, Elliott Wave interpretation, confirmation conditions, invalidation level, target areas)
   - B. BEARISH SCENARIO (structure, key resistance, downside liquidity, Fib confluence, Elliott Wave interpretation, confirmation conditions, invalidation level, target areas)
4. Compare the evidence of both scenarios objectively. Select the strongest evidence-backed setup, or select NO_TRADE / WAIT.
5. Identify a PREDICTIVE ENTRY ZONE (low and high bounds, preferred entry price, structural stop loss, TP1, TP2, TP3, invalidation price).
6. Set the trade to WATCHING_ZONE. A zone touch alone will NEVER trigger an immediate execution. Fresh confirmation will occur when price enters the zone.
7. Use the provided tools to fetch live data, inspect multi-timeframe candles, evaluate market structure, Fibonacci levels, Elliott Wave counts, liquidity pools, SMC zones, and order flow.
8. When your analysis is complete, provide your final forecast in the required structured JSON format.`;

const DEFAULT_CHIEF_MODEL = "gemini-3.5-flash-lite";
const DEFAULT_CHIEF_FALLBACK_MODEL = "gemini-4-hydrogen";

export async function runGeminiChiefTraderAnalysis(params: {
    symbol: string;
    currentPrice: number;
    analysisResult?: CloudAnalysisResult | null;
    fundingRate?: number | null;
    apiKey?: string | null;
    model?: string;
    fallbackModel?: string;
    maxToolIterations?: number;
    nowMs?: number;
}): Promise<GeminiChiefTraderForecast> {
    const symbol = params.symbol.trim().toUpperCase();
    const nowMs = params.nowMs ?? Date.now();
    const readEnv = (k: string): string | undefined => {
        try {
            const d = (globalThis as any).Deno?.env?.get?.(k);
            if (d !== undefined && d !== null) return String(d);
        } catch {
            // Ignore missing Deno
        }
        try {
            const p = (globalThis as any).process?.env?.[k];
            if (p !== undefined && p !== null) return String(p);
        } catch {
            // Ignore missing process
        }
        return undefined;
    };
    const primaryModel = (params.model || readEnv("GEMINI_MODEL") || DEFAULT_CHIEF_MODEL).trim() || DEFAULT_CHIEF_MODEL;
    const fallbackModel = (params.fallbackModel || readEnv("GEMINI_FALLBACK_MODEL") || DEFAULT_CHIEF_FALLBACK_MODEL).trim() || DEFAULT_CHIEF_FALLBACK_MODEL;
    const apiKey = params.apiKey || readEnv("GEMINI_API_KEY");
    const maxIterations = Math.max(1, Math.min(params.maxToolIterations ?? 4, 8));

    const toolLogs: ToolCallLog[] = [];
    const executionCtx: ToolExecutionContext = {
        symbol,
        fundingRate: params.fundingRate,
        analysisResult: params.analysisResult,
        nowMs
    };

    // If API key is missing, return safe AI_UNAVAILABLE without crashing
    if (!apiKey || apiKey.trim().length === 0) {
        return buildAiUnavailableForecast(symbol, params.currentPrice, nowMs, "GEMINI_API_KEY missing");
    }

    const modelsToTry = primaryModel === fallbackModel ? [primaryModel] : [primaryModel, fallbackModel];
    let lastFailureReason = "Gemini AI request unavailable";

    const hist = params.analysisResult?.historicalIntelligence;
    const histLine = hist
        ? (hist.evidenceReliability === "INSUFFICIENT_DATA"
            ? `\nHISTORICAL EVIDENCE: INSUFFICIENT_DATA (${hist.totalHistoricalCandles ?? 0} candles, ${hist.gapsDetectedCount ?? 0} gaps) — do NOT invent historical win rates.`
            : `\nHISTORICAL EVIDENCE [${hist.evidenceReliability}]: candles=${hist.totalHistoricalCandles ?? 0}, spanDays=${hist.coverageDays ?? 0}, simSamples=${hist.patternSimilarity.sampleSize}, bullCont=${hist.patternSimilarity.bullishContinuationProbabilityPct.toFixed(1)}%, bearCont=${hist.patternSimilarity.bearishContinuationProbabilityPct.toFixed(1)}%, outWR=${hist.outcomeValidation?.winRatePct?.toFixed(1) ?? "N/A"}%, outExp=${hist.outcomeValidation?.expectancyR?.toFixed(2) ?? "N/A"}R. Separate Fact vs Historical Evidence vs Probabilistic Forecast.`)
        : "\nHISTORICAL EVIDENCE: Not provided — do NOT fabricate historical statistics.";

    for (const activeModel of modelsToTry) {
        const conversationHistory: any[] = [
            {
                role: "user",
                parts: [
                    {
                        text: `Analyze ${symbol} at current price ${params.currentPrice}. Conduct a rigorous institutional analysis using your available tools. Build explicit Bullish and Bearish scenarios, select the evidence-backed predictive entry zone, and output your structured forecast.${histLine}`
                    }
                ]
            }
        ];

        let currentIteration = 0;
        let finalJsonResponse: any = null;
        let modelFailedWithRetryable = false;

        while (currentIteration < maxIterations) {
            currentIteration++;

            const requestBody = {
                contents: conversationHistory,
                systemInstruction: {
                    parts: [{ text: CHIEF_TRADER_SYSTEM_PROMPT }]
                },
                tools: [
                    { function_declarations: GEMINI_TOOL_DECLARATIONS }
                ],
                generationConfig: {
                    temperature: 0.2,
                    topP: 0.8,
                    maxOutputTokens: 4096,
                    thinkingConfig: {
                        thinkingLevel: activeModel.toLowerCase().includes("flash-lite") ? "MINIMAL" : "LOW"
                    }
                }
            };

            const response = await fetch(
                `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(activeModel)}:generateContent`,
                {
                    method: "POST",
                    headers: {
                        "Content-Type": "application/json",
                        "x-goog-api-key": apiKey.trim()
                    },
                    body: JSON.stringify(requestBody),
                    signal: AbortSignal.timeout(15_000)
                }
            ).catch((err: any) => {
                lastFailureReason = err?.message ?? "Network timeout";
                return null;
            });

            if (!response || !response.ok) {
                const status = response?.status ?? 0;
                const errText = response ? await response.text().catch(() => "") : lastFailureReason;
                lastFailureReason = `Gemini ${activeModel} HTTP ${status}: ${errText.slice(0, 180)}`;
                if (status === 404 || status === 429 || status >= 500 || status === 0) {
                    modelFailedWithRetryable = true;
                    break; // failover to next model
                }
                return buildAiUnavailableForecast(symbol, params.currentPrice, nowMs, lastFailureReason);
            }

            const data = await response.json().catch(() => null);
            const candidate = data?.candidates?.[0];
            const content = candidate?.content;
            const parts = content?.parts ?? [];

            if (parts.length === 0) {
                break;
            }

            // Check for function calls
            const functionCalls = parts.filter((p: any) => p.functionCall);

            if (functionCalls.length > 0) {
                conversationHistory.push({
                    role: "model",
                    parts
                });

                const functionResponses: any[] = [];
                for (const fc of functionCalls) {
                    const call = fc.functionCall;
                    const { result, log } = await executeGeminiTool(call.name, call.args ?? {}, executionCtx);
                    toolLogs.push(log);

                    functionResponses.push({
                        functionResponse: {
                            name: call.name,
                            response: { content: result }
                        }
                    });
                }

                conversationHistory.push({
                    role: "user",
                    parts: functionResponses
                });
                continue;
            }

            // Check for text output containing forecast JSON
            const textPart = parts.find((p: any) => p.text)?.text ?? "";
            finalJsonResponse = extractJsonFromText(textPart);
            if (finalJsonResponse) {
                break;
            }

            // If plain text received without structured JSON, request final JSON wrap
            conversationHistory.push({ role: "model", parts });
            conversationHistory.push({
                role: "user",
                parts: [{
                    text: "Please synthesize your findings now and return your FINAL structured forecast as a single valid JSON block complying with the PredictiveEntryZone schema."
                }]
            });
        }

        if (finalJsonResponse) {
            return parseForecastFromJson(finalJsonResponse, symbol, params.currentPrice, nowMs, toolLogs, activeModel, params.analysisResult);
        }
        if (!modelFailedWithRetryable) {
            return buildFallbackForecast(symbol, params.currentPrice, nowMs, toolLogs, params.analysisResult);
        }
    }

    return buildAiUnavailableForecast(symbol, params.currentPrice, nowMs, lastFailureReason);
}

function extractJsonFromText(text: string): any {
    try {
        const clean = text.replace(/```json\s*/gi, "").replace(/```\s*/g, "").trim();
        const start = clean.indexOf("{");
        const end = clean.lastIndexOf("}");
        if (start !== -1 && end !== -1 && end > start) {
            return JSON.parse(clean.slice(start, end + 1));
        }
    } catch {
        // parsing failed
    }
    return null;
}

function buildAiUnavailableForecast(
    symbol: string,
    currentPrice: number,
    nowMs: number,
    reason: string
): GeminiChiefTraderForecast {
    return {
        forecastId: `forecast_unavail_${nowMs}`,
        symbol,
        createdAtMs: nowMs,
        marketDataTimestampMs: nowMs,
        currentPrice,
        marketRegime: "UNKNOWN",
        macroBias: "NEUTRAL",
        primaryScenario: {
            direction: "NEUTRAL",
            rationale: "AI analysis unavailable",
            supportingStructure: "None",
            keySupport: currentPrice * 0.98,
            keyResistance: currentPrice * 1.02,
            liquidityTargets: [],
            fibonacciConfluence: "None",
            elliottWaveInterpretation: "None",
            confirmationConditions: ["Wait for AI availability"],
            invalidationLevel: currentPrice * 0.95,
            targetAreas: []
        },
        alternativeScenario: {
            direction: "NEUTRAL",
            rationale: "AI analysis unavailable",
            supportingStructure: "None",
            keySupport: currentPrice * 0.98,
            keyResistance: currentPrice * 1.02,
            liquidityTargets: [],
            fibonacciConfluence: "None",
            elliottWaveInterpretation: "None",
            confirmationConditions: [],
            invalidationLevel: currentPrice * 1.05,
            targetAreas: []
        },
        selectedDirection: "NO_TRADE",
        predictiveEntryZone: null,
        toolCallLogs: [],
        modelUsed: "none",
        promptVersion: "v5-chief-trader-historical",
        finalDecision: "AI_UNAVAILABLE",
        decisionReason: reason,
        isAiApproved: false
    };
}

function buildFallbackForecast(
    symbol: string,
    currentPrice: number,
    nowMs: number,
    logs: ToolCallLog[],
    analysisResult?: CloudAnalysisResult | null
): GeminiChiefTraderForecast {
    const isBull = analysisResult?.decision === "CONFIRMED_LONG";
    const isBear = analysisResult?.decision === "CONFIRMED_SHORT";
    const dir: "LONG" | "SHORT" | "NO_TRADE" = isBull ? "LONG" : isBear ? "SHORT" : "NO_TRADE";

    const tradePlan = analysisResult?.tradePlan ?? null;
    const entryZoneLow = analysisResult?.entryZoneLow ?? tradePlan?.entryZoneLow ?? currentPrice;
    const entryZoneHigh = analysisResult?.entryZoneHigh ?? tradePlan?.entryZoneHigh ?? currentPrice;
    const prefEntry = tradePlan?.entryPrice ?? (entryZoneLow + entryZoneHigh) / 2;
    const sl = tradePlan?.stopLoss ?? analysisResult?.stopLoss ?? 0;
    const tp1 = tradePlan?.takeProfit1 ?? analysisResult?.tp1 ?? 0;
    const tp2 = tradePlan?.takeProfit2 ?? analysisResult?.tp2 ?? 0;
    const tp3 = tradePlan?.takeProfit3 ?? analysisResult?.tp3 ?? 0;
    const dataTimestampMs = analysisResult?.candleConfirmationTime ?? nowMs;

    let entryZone: PredictiveEntryZone | null = null;
    let firewallPassed = false;
    let firewallReason = analysisResult?.signalReason ?? "No confirmed quantitative trade setup";

    if (dir !== "NO_TRADE" && tradePlan !== null) {
        const fw = validateTradeWithRiskFirewall({
            symbol,
            direction: dir,
            currentPrice,
            entryPrice: prefEntry,
            stopLoss: sl,
            tp1,
            tp2: tp2 > 0 ? tp2 : undefined,
            tp3: tp3 > 0 ? tp3 : undefined,
            expectedRiskReward: analysisResult?.netRrTp1 ?? 0,
            marketDataTimestampMs: dataTimestampMs,
            nowMs
        });
        firewallPassed = fw.passed;
        if (fw.passed) {
            entryZone = {
                symbol,
                direction: dir,
                entryZoneLow: Math.min(entryZoneLow, entryZoneHigh),
                entryZoneHigh: Math.max(entryZoneLow, entryZoneHigh),
                preferredEntryPrice: prefEntry,
                structuralStopLoss: sl,
                tp1,
                tp2,
                tp3,
                expectedRiskReward: fw.riskMetrics.netRr,
                confirmationConditions: [analysisResult?.waitCondition ?? "15m closed candle confirmation in zone"],
                invalidationPrice: sl,
                expiresAtMs: nowMs + 4 * 60 * 60 * 1000,
                supportingEvidence: analysisResult?.signalReason ? [analysisResult.signalReason] : [],
                opposingEvidence: analysisResult?.rejectionReasons ?? [],
                setupStatus: "WATCHING_ZONE"
            };
        } else {
            firewallReason = `Risk Firewall veto: ${fw.rejectionReasons.join("; ")}`;
        }
    }

    const ewLabel = analysisResult?.elliottWave?.primaryCount?.currentWaveLabel ?? "No verified Elliott count";

    return {
        forecastId: `forecast_fallback_${nowMs}`,
        symbol,
        createdAtMs: nowMs,
        marketDataTimestampMs: dataTimestampMs,
        currentPrice,
        marketRegime: analysisResult?.regime ?? "UNKNOWN",
        macroBias: isBull ? "BULLISH" : isBear ? "BEARISH" : "NEUTRAL",
        primaryScenario: {
            direction: isBull ? "LONG" : isBear ? "SHORT" : "NEUTRAL",
            rationale: firewallReason,
            supportingStructure: analysisResult?.timeframeSummary || "Closed-candle MTF evaluation",
            keySupport: entryZoneLow,
            keyResistance: tp1 > 0 ? tp1 : entryZoneHigh,
            liquidityTargets: [],
            fibonacciConfluence: "Derived strictly from validated quant swing structure",
            elliottWaveInterpretation: ewLabel,
            confirmationConditions: [analysisResult?.waitCondition ?? "Await confirmed entry trigger"],
            invalidationLevel: sl > 0 ? sl : currentPrice,
            targetAreas: tp1 > 0 ? [String(tp1)] : []
        },
        alternativeScenario: {
            direction: isBull ? "SHORT" : isBear ? "LONG" : "NEUTRAL",
            rationale: "Counter-scenario on structural invalidation",
            supportingStructure: analysisResult?.invalidationCondition || "Break of key invalidation level",
            keySupport: sl > 0 ? sl : currentPrice,
            keyResistance: entryZoneHigh,
            liquidityTargets: [],
            fibonacciConfluence: "Unavailable",
            elliottWaveInterpretation: "Alternative count active on invalidation",
            confirmationConditions: ["Confirmed closed-candle structural break"],
            invalidationLevel: entryZoneHigh,
            targetAreas: []
        },
        selectedDirection: dir,
        predictiveEntryZone: entryZone,
        toolCallLogs: logs,
        modelUsed: "gemini-fallback-quant",
        promptVersion: "v5-chief-trader-historical",
        finalDecision: entryZone && firewallPassed ? "WATCHING_ZONE" : (dir === "NO_TRADE" ? "WAIT" : "REJECT_SETUP"),
        decisionReason: firewallReason,
        isAiApproved: Boolean(entryZone && firewallPassed)
    };
}

function parseForecastFromJson(
    json: any,
    symbol: string,
    currentPrice: number,
    nowMs: number,
    logs: ToolCallLog[],
    model: string,
    analysisResult?: CloudAnalysisResult | null
): GeminiChiefTraderForecast {
    const dirRaw = String(json.selected_direction || json.direction || "NO_TRADE").toUpperCase();
    const dir: "LONG" | "SHORT" | "NO_TRADE" = dirRaw.includes("LONG") ? "LONG" : dirRaw.includes("SHORT") ? "SHORT" : "NO_TRADE";

    const zoneRaw = json.predictive_entry_zone || json.entry_zone || {};
    let predictiveZone: PredictiveEntryZone | null = null;
    let firewallVetoReason: string | null = null;
    const dataTimestampMs = analysisResult?.candleConfirmationTime ?? nowMs;

    if (dir !== "NO_TRADE" && (zoneRaw.entry_zone_low !== undefined || zoneRaw.low !== undefined)) {
        const low = Number(zoneRaw.entry_zone_low ?? zoneRaw.low);
        const high = Number(zoneRaw.entry_zone_high ?? zoneRaw.high);
        const pref = Number(zoneRaw.preferred_entry_price ?? zoneRaw.preferred ?? ((low + high) / 2));
        const sl = Number(zoneRaw.structural_stop_loss ?? zoneRaw.stop_loss);
        const tp1 = Number(zoneRaw.tp1 ?? zoneRaw.take_profit_1);
        const tp2 = zoneRaw.tp2 ?? zoneRaw.take_profit_2;
        const tp3 = zoneRaw.tp3 ?? zoneRaw.take_profit_3;
        const rr = Number(zoneRaw.expected_risk_reward ?? 0);

        const fw = validateTradeWithRiskFirewall({
            symbol,
            direction: dir,
            currentPrice,
            entryPrice: pref,
            stopLoss: sl,
            tp1,
            tp2: tp2 !== undefined ? Number(tp2) : undefined,
            tp3: tp3 !== undefined ? Number(tp3) : undefined,
            expectedRiskReward: rr,
            marketDataTimestampMs: dataTimestampMs,
            nowMs
        });

        if (fw.passed && Number.isFinite(low) && Number.isFinite(high)) {
            predictiveZone = {
                symbol,
                direction: dir,
                entryZoneLow: Math.min(low, high),
                entryZoneHigh: Math.max(low, high),
                preferredEntryPrice: pref,
                structuralStopLoss: sl,
                tp1,
                tp2: tp2 !== undefined && Number.isFinite(Number(tp2)) ? Number(tp2) : 0,
                tp3: tp3 !== undefined && Number.isFinite(Number(tp3)) ? Number(tp3) : 0,
                expectedRiskReward: fw.riskMetrics.netRr,
                confirmationConditions: Array.isArray(zoneRaw.confirmation_conditions) ? zoneRaw.confirmation_conditions : ["Closed 15m candle in zone"],
                invalidationPrice: Number.isFinite(Number(zoneRaw.invalidation_price)) ? Number(zoneRaw.invalidation_price) : sl,
                expiresAtMs: nowMs + 4 * 60 * 60 * 1000,
                supportingEvidence: Array.isArray(json.supporting_evidence) ? json.supporting_evidence : [],
                opposingEvidence: Array.isArray(json.opposing_evidence) ? json.opposing_evidence : [],
                setupStatus: "WATCHING_ZONE"
            };
        } else {
            firewallVetoReason = `Risk Firewall vetoed Gemini zone: ${fw.rejectionReasons.join("; ")}`;
        }
    }

    const prim = json.primary_scenario || {};
    const alt = json.alternative_scenario || {};

    const finalDecision: GeminiChiefTraderForecast["finalDecision"] =
        firewallVetoReason !== null
            ? "REJECT_SETUP"
            : predictiveZone
            ? "WATCHING_ZONE"
            : "WAIT";

    return {
        forecastId: `forecast_${symbol}_${nowMs}`,
        symbol,
        createdAtMs: nowMs,
        marketDataTimestampMs: dataTimestampMs,
        currentPrice,
        marketRegime: String(json.market_regime || analysisResult?.regime || "UNKNOWN"),
        macroBias: String(json.macro_bias || "NEUTRAL"),
        primaryScenario: {
            direction: String(prim.direction || dir).toUpperCase() as any,
            rationale: String(prim.rationale || ""),
            supportingStructure: String(prim.supporting_structure || ""),
            keySupport: Number.isFinite(Number(prim.key_support)) ? Number(prim.key_support) : 0,
            keyResistance: Number.isFinite(Number(prim.key_resistance)) ? Number(prim.key_resistance) : 0,
            liquidityTargets: Array.isArray(prim.liquidity_targets) ? prim.liquidity_targets : [],
            fibonacciConfluence: String(prim.fibonacci_confluence || ""),
            elliottWaveInterpretation: String(prim.elliott_wave_interpretation || ""),
            confirmationConditions: Array.isArray(prim.confirmation_conditions) ? prim.confirmation_conditions : [],
            invalidationLevel: Number.isFinite(Number(prim.invalidation_level)) ? Number(prim.invalidation_level) : 0,
            targetAreas: Array.isArray(prim.target_areas) ? prim.target_areas : []
        },
        alternativeScenario: {
            direction: String(alt.direction || "NEUTRAL").toUpperCase() as any,
            rationale: String(alt.rationale || ""),
            supportingStructure: String(alt.supporting_structure || ""),
            keySupport: Number.isFinite(Number(alt.key_support)) ? Number(alt.key_support) : 0,
            keyResistance: Number.isFinite(Number(alt.key_resistance)) ? Number(alt.key_resistance) : 0,
            liquidityTargets: Array.isArray(alt.liquidity_targets) ? alt.liquidity_targets : [],
            fibonacciConfluence: String(alt.fibonacci_confluence || ""),
            elliottWaveInterpretation: String(alt.elliott_wave_interpretation || ""),
            confirmationConditions: Array.isArray(alt.confirmation_conditions) ? alt.confirmation_conditions : [],
            invalidationLevel: Number.isFinite(Number(alt.invalidation_level)) ? Number(alt.invalidation_level) : 0,
            targetAreas: Array.isArray(alt.target_areas) ? alt.target_areas : []
        },
        selectedDirection: predictiveZone ? dir : "NO_TRADE",
        predictiveEntryZone: predictiveZone,
        toolCallLogs: logs,
        modelUsed: model,
        promptVersion: "v5-chief-trader-historical",
        finalDecision,
        decisionReason: firewallVetoReason ?? String(json.reasoning || "Predictive entry zone planned; awaiting price arrival in zone"),
        isAiApproved: Boolean(predictiveZone && firewallVetoReason === null)
    };
}
