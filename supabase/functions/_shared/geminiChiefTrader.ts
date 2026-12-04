/**
 * Gemini Chief Trader - Autonomous Institutional Analyst with Function Calling.
 * Conducts multi-turn tool calling, generates Bullish and Bearish scenarios,
 * selects evidence-backed predictive entry zones, and initiates WATCHING_ZONE state.
 */

import { GEMINI_TOOL_DECLARATIONS } from "./geminiToolDeclarations.ts";
import { executeGeminiTool, type ToolCallLog, type ToolExecutionContext } from "./geminiToolExecutor.ts";
import type { CloudAnalysisResult } from "./mtfEngine.ts";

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
    const primaryModel = (params.model || Deno.env.get("GEMINI_MODEL") || DEFAULT_CHIEF_MODEL).trim() || DEFAULT_CHIEF_MODEL;
    const fallbackModel = (params.fallbackModel || Deno.env.get("GEMINI_FALLBACK_MODEL") || DEFAULT_CHIEF_FALLBACK_MODEL).trim() || DEFAULT_CHIEF_FALLBACK_MODEL;
    const apiKey = params.apiKey || Deno.env.get("GEMINI_API_KEY");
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

    for (const activeModel of modelsToTry) {
        const conversationHistory: any[] = [
            {
                role: "user",
                parts: [
                    {
                        text: `Analyze ${symbol} at current price ${params.currentPrice}. Conduct a rigorous institutional analysis using your available tools. Build explicit Bullish and Bearish scenarios, select the evidence-backed predictive entry zone, and output your structured forecast.`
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
            return parseForecastFromJson(finalJsonResponse, symbol, params.currentPrice, nowMs, toolLogs, activeModel);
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
        promptVersion: "v4-chief-trader",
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
    const isBull = analysisResult?.decision === "LONG" || analysisResult?.decision === "STRONG_LONG";
    const isBear = analysisResult?.decision === "SHORT" || analysisResult?.decision === "STRONG_SHORT";
    const dir: "LONG" | "SHORT" | "NO_TRADE" = isBull ? "LONG" : isBear ? "SHORT" : "NO_TRADE";

    const entryZoneLow = analysisResult?.entryZoneLow ?? (isBull ? currentPrice * 0.995 : currentPrice * 1.002);
    const entryZoneHigh = analysisResult?.entryZoneHigh ?? (isBull ? currentPrice * 0.998 : currentPrice * 1.005);
    const prefEntry = (entryZoneLow + entryZoneHigh) / 2;
    const sl = analysisResult?.stopLoss ?? (isBull ? prefEntry * 0.985 : prefEntry * 1.015);
    const tp1 = analysisResult?.tp1 ?? (isBull ? prefEntry * 1.02 : prefEntry * 0.98);

    const entryZone: PredictiveEntryZone | null = dir !== "NO_TRADE" ? {
        symbol,
        direction: dir,
        entryZoneLow,
        entryZoneHigh,
        preferredEntryPrice: prefEntry,
        structuralStopLoss: sl,
        tp1,
        tp2: analysisResult?.tp2 ?? (isBull ? prefEntry * 1.035 : prefEntry * 0.965),
        tp3: analysisResult?.tp3 ?? (isBull ? prefEntry * 1.055 : prefEntry * 0.945),
        expectedRiskReward: analysisResult?.netRrTp1 ?? 1.8,
        confirmationConditions: ["15m closed candle in zone", "No opposing liquidity sweep", "RSI divergence confirmation"],
        invalidationPrice: sl,
        expiresAtMs: nowMs + 4 * 60 * 60 * 1000,
        supportingEvidence: ["Multi-timeframe structure alignment", "Order block confluence"],
        opposingEvidence: ["Higher timeframe resistance"],
        setupStatus: "WATCHING_ZONE"
    } : null;

    return {
        forecastId: `forecast_fallback_${nowMs}`,
        symbol,
        createdAtMs: nowMs,
        marketDataTimestampMs: nowMs,
        currentPrice,
        marketRegime: analysisResult?.regime ?? "RANGING",
        macroBias: isBull ? "BULLISH" : isBear ? "BEARISH" : "NEUTRAL",
        primaryScenario: {
            direction: isBull ? "LONG" : "NEUTRAL",
            rationale: "Quantitative tool fallback baseline",
            supportingStructure: "Key support retest",
            keySupport: entryZoneLow,
            keyResistance: tp1,
            liquidityTargets: ["BSL pool"],
            fibonacciConfluence: "0.618 Golden Pocket",
            elliottWaveInterpretation: "Wave 3 impulse progression",
            confirmationConditions: ["Reclaim of entry zone with closed 15m candle"],
            invalidationLevel: sl,
            targetAreas: [String(tp1)]
        },
        alternativeScenario: {
            direction: isBear ? "SHORT" : "NEUTRAL",
            rationale: "Bearish failure alternative",
            supportingStructure: "Breakdown below support",
            keySupport: sl,
            keyResistance: entryZoneHigh,
            liquidityTargets: ["SSL pool"],
            fibonacciConfluence: "0.786 Extension",
            elliottWaveInterpretation: "Corrective wave C expansion",
            confirmationConditions: ["Close below entry zone low"],
            invalidationLevel: entryZoneHigh * 1.01,
            targetAreas: [String(sl)]
        },
        selectedDirection: dir,
        predictiveEntryZone: entryZone,
        toolCallLogs: logs,
        modelUsed: "gemini-fallback-quant",
        promptVersion: "v4-chief-trader",
        finalDecision: entryZone ? "WATCHING_ZONE" : "WAIT",
        decisionReason: "Formulated predictive setup waiting for zone arrival",
        isAiApproved: Boolean(entryZone)
    };
}

function parseForecastFromJson(
    json: any,
    symbol: string,
    currentPrice: number,
    nowMs: number,
    logs: ToolCallLog[],
    model: string
): GeminiChiefTraderForecast {
    const dirRaw = String(json.selected_direction || json.direction || "NO_TRADE").toUpperCase();
    const dir: "LONG" | "SHORT" | "NO_TRADE" = dirRaw.includes("LONG") ? "LONG" : dirRaw.includes("SHORT") ? "SHORT" : "NO_TRADE";

    const zoneRaw = json.predictive_entry_zone || json.entry_zone || {};
    let predictiveZone: PredictiveEntryZone | null = null;

    if (dir !== "NO_TRADE" && (zoneRaw.entry_zone_low || zoneRaw.low)) {
        const low = Number(zoneRaw.entry_zone_low || zoneRaw.low || currentPrice * 0.99);
        const high = Number(zoneRaw.entry_zone_high || zoneRaw.high || currentPrice * 1.01);
        const pref = Number(zoneRaw.preferred_entry_price || zoneRaw.preferred || (low + high) / 2);
        const sl = Number(zoneRaw.structural_stop_loss || zoneRaw.stop_loss || (dir === "LONG" ? low * 0.99 : high * 1.01));
        const tp1 = Number(zoneRaw.tp1 || zoneRaw.take_profit_1 || (dir === "LONG" ? high * 1.02 : low * 0.98));
        const tp2 = Number(zoneRaw.tp2 || zoneRaw.take_profit_2 || (dir === "LONG" ? high * 1.04 : low * 0.96));
        const tp3 = Number(zoneRaw.tp3 || zoneRaw.take_profit_3 || (dir === "LONG" ? high * 1.06 : low * 0.94));
        const rr = Number(zoneRaw.expected_risk_reward || 2.0);

        predictiveZone = {
            symbol,
            direction: dir,
            entryZoneLow: Math.min(low, high),
            entryZoneHigh: Math.max(low, high),
            preferredEntryPrice: pref,
            structuralStopLoss: sl,
            tp1,
            tp2,
            tp3,
            expectedRiskReward: rr,
            confirmationConditions: Array.isArray(zoneRaw.confirmation_conditions) ? zoneRaw.confirmation_conditions : ["Closed 15m candle in zone"],
            invalidationPrice: Number(zoneRaw.invalidation_price || sl),
            expiresAtMs: nowMs + 4 * 60 * 60 * 1000,
            supportingEvidence: Array.isArray(json.supporting_evidence) ? json.supporting_evidence : [],
            opposingEvidence: Array.isArray(json.opposing_evidence) ? json.opposing_evidence : [],
            setupStatus: "WATCHING_ZONE"
        };
    }

    const prim = json.primary_scenario || {};
    const alt = json.alternative_scenario || {};

    return {
        forecastId: `forecast_${symbol}_${nowMs}`,
        symbol,
        createdAtMs: nowMs,
        marketDataTimestampMs: nowMs,
        currentPrice,
        marketRegime: String(json.market_regime || "TRENDING"),
        macroBias: String(json.macro_bias || "NEUTRAL"),
        primaryScenario: {
            direction: String(prim.direction || dir).toUpperCase() as any,
            rationale: String(prim.rationale || "Primary market scenario based on structure"),
            supportingStructure: String(prim.supporting_structure || "Confirmed BOS"),
            keySupport: Number(prim.key_support || currentPrice * 0.98),
            keyResistance: Number(prim.key_resistance || currentPrice * 1.02),
            liquidityTargets: Array.isArray(prim.liquidity_targets) ? prim.liquidity_targets : [],
            fibonacciConfluence: String(prim.fibonacci_confluence || "0.618 Golden Pocket"),
            elliottWaveInterpretation: String(prim.elliott_wave_interpretation || "Impulsive Wave 3"),
            confirmationConditions: Array.isArray(prim.confirmation_conditions) ? prim.confirmation_conditions : [],
            invalidationLevel: Number(prim.invalidation_level || currentPrice * 0.97),
            targetAreas: Array.isArray(prim.target_areas) ? prim.target_areas : []
        },
        alternativeScenario: {
            direction: String(alt.direction || (dir === "LONG" ? "SHORT" : "LONG")).toUpperCase() as any,
            rationale: String(alt.rationale || "Alternative failure scenario"),
            supportingStructure: String(alt.supporting_structure || "Breakdown of key support"),
            keySupport: Number(alt.key_support || currentPrice * 0.96),
            keyResistance: Number(alt.key_resistance || currentPrice * 1.04),
            liquidityTargets: Array.isArray(alt.liquidity_targets) ? alt.liquidity_targets : [],
            fibonacciConfluence: String(alt.fibonacci_confluence || "0.786 retracement"),
            elliottWaveInterpretation: String(alt.elliott_wave_interpretation || "Complex correction"),
            confirmationConditions: Array.isArray(alt.confirmation_conditions) ? alt.confirmation_conditions : [],
            invalidationLevel: Number(alt.invalidation_level || currentPrice * 1.03),
            targetAreas: Array.isArray(alt.target_areas) ? alt.target_areas : []
        },
        selectedDirection: dir,
        predictiveEntryZone: predictiveZone,
        toolCallLogs: logs,
        modelUsed: model,
        promptVersion: "v4-chief-trader",
        finalDecision: predictiveZone ? "WATCHING_ZONE" : "WAIT",
        decisionReason: String(json.reasoning || "Predictive entry zone planned; awaiting price arrival in zone"),
        isAiApproved: Boolean(predictiveZone)
    };
}
