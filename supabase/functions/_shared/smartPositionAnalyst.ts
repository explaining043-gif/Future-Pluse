/**
 * Built-In Gemini Smart Position Analyst (Advisory Only — NEVER executes orders directly).
 *
 * Strictly uses server-side `AUTO_TRADE_GEMINI_API_KEY` with fallback to `GEMINI_API_KEY`
 * passed via `x-goog-api-key` header (never hardcoded, never logged, never Claude).
 *
 * Designed separately from `externalAiAnalyst/adapter.ts` so the legacy external manifest
 * contract (`PENDING_EXTERNAL_SOURCE_IMPORT`) remains 100% intact.
 *
 * Features:
 * - Event-triggered cooldown/cache per position (avoids unnecessary API calls on flat ticks)
 * - HTTP 429 circuit breaker (fails open to deterministic Smart TP/SL engine)
 * - Strict JSON schema & bounds validation across all 7 management decisions:
 *   HOLD | PARTIAL_TP | MOVE_TO_BREAKEVEN | UPDATE_TRAILING_SL | UPDATE_TP | REDUCE_POSITION | CLOSE_POSITION
 * - Secret scrubbing on all error strings
 */

import type { PositionLifecycleStage, SmartAiAdvisory, SmartAiDecisionKind } from "./autoPositionManager.ts";
import type { ExchangeId, PositionSide } from "./exchangeTypes.ts";

const VALID_DECISIONS: ReadonlySet<SmartAiDecisionKind> = new Set([
    "HOLD",
    "PARTIAL_TP",
    "MOVE_TO_BREAKEVEN",
    "UPDATE_TRAILING_SL",
    "UPDATE_TP",
    "REDUCE_POSITION",
    "CLOSE_POSITION"
]);

export interface SmartPositionAnalystInput {
    positionKey: string;
    exchange: ExchangeId;
    symbol: string;
    side: PositionSide;
    entryPrice: number;
    markPrice: number;
    currentStopLoss: number | null;
    currentTakeProfit: number | null;
    confirmedRemainingQty: number;
    leverage: number;
    unrealizedPnlUsd: number;
    currentRMultiple: number;
    trendBias: "BULLISH" | "BEARISH" | "RANGE";
    trendStrengthScore: number;
    reversalRiskScore: number;
    exhaustionProbabilityPct: number;
    remainingMoveScore: number;
    adx14: number;
    atr14: number;
    momentumSlope: number;
    rvol: number;
    buyingPressurePct: number;
    tp1Completed: boolean;
    breakEvenActivated: boolean;
    lifecycleStage: PositionLifecycleStage;
    suggestedSl: number | null;
    suggestedTp: number | null;
    nearestSupport: number | null;
    nearestResistance: number | null;
    fibExt1618: number;
    nowMs: number;
}

export interface SmartPositionAnalystResult {
    status: "COMPLETED" | "CACHE_HIT" | "SKIPPED_NO_KEY" | "SKIPPED_COOLDOWN" | "QUOTA_LIMITED" | "UNAVAILABLE" | "INVALID_OUTPUT";
    advisory: SmartAiAdvisory | null;
    modelUsed: string | null;
    errorDetail: string | null;
    evaluatedAtMs: number;
}

const DEFAULT_COOLDOWN_MS = 10 * 60_000;
const QUOTA_BACKOFF_MS = 5 * 60_000;
const DEFAULT_MODEL = "gemini-2.5-flash";

let quotaBlockedUntilMs = 0;

function scrubSecret(raw: unknown, apiKey: string): string {
    let msg = raw instanceof Error ? raw.message : String(raw ?? "");
    if (apiKey && apiKey.length >= 6) {
        msg = msg.split(apiKey).join("[REDACTED]");
    }
    return msg
        .replace(/AQ\.[A-Za-z0-9._-]{12,}/g, "[REDACTED]")
        .replace(/AIza[A-Za-z0-9_-]{12,}/g, "[REDACTED]")
        .replace(/key=[A-Za-z0-9._-]+/gi, "key=[REDACTED]")
        .slice(0, 180);
}

export function resolveAutoTradeGeminiKey(envGet: (k: string) => string | undefined): {
    apiKey: string;
    source: "AUTO_TRADE_GEMINI_API_KEY" | "GEMINI_API_KEY" | "NONE";
} {
    const dedicated = (envGet("AUTO_TRADE_GEMINI_API_KEY") ?? "").trim();
    if (dedicated.length > 0) return { apiKey: dedicated, source: "AUTO_TRADE_GEMINI_API_KEY" };
    const shared = (envGet("GEMINI_API_KEY") ?? "").trim();
    if (shared.length > 0) return { apiKey: shared, source: "GEMINI_API_KEY" };
    return { apiKey: "", source: "NONE" };
}

export function shouldTriggerSmartAiEvaluation(params: {
    lastEvaluatedAtMs: number | null;
    lastStage: string | null;
    currentStage: PositionLifecycleStage;
    reversalRiskScore: number;
    exhaustionProbabilityPct: number;
    nowMs: number;
    cooldownMs?: number;
}): boolean {
    const cooldown = params.cooldownMs ?? DEFAULT_COOLDOWN_MS;
    if (!params.lastEvaluatedAtMs || params.lastEvaluatedAtMs <= 0) return true;
    // Always re-evaluate immediately on stage transitions
    if (params.lastStage && params.lastStage !== params.currentStage) return true;
    // Re-evaluate faster during exhaustion/reversal warnings
    const urgent = params.reversalRiskScore >= 58 || params.exhaustionProbabilityPct >= 65;
    const effectiveCooldown = urgent ? Math.min(cooldown, 3 * 60_000) : cooldown;
    return (params.nowMs - params.lastEvaluatedAtMs) >= effectiveCooldown;
}

export function validateSmartAiResponseJson(
    raw: unknown,
    input: SmartPositionAnalystInput
): SmartAiAdvisory | null {
    if (!raw || typeof raw !== "object") return null;
    const obj = raw as Record<string, unknown>;
    const decisionRaw = String(obj.decision ?? "").trim().toUpperCase() as SmartAiDecisionKind;
    if (!VALID_DECISIONS.has(decisionRaw)) return null;

    const conf = Number(obj.confidence_pct);
    if (!Number.isFinite(conf) || conf < 0 || conf > 100) return null;

    const isShort = input.side === "SHORT";
    const slRaw = obj.recommended_stop_loss_price;
    let recommendedSl: number | null = null;
    if (slRaw !== null && slRaw !== undefined && Number.isFinite(Number(slRaw)) && Number(slRaw) > 0) {
        const slNum = Number(slRaw);
        const onProtectiveSide = isShort ? slNum > input.markPrice : slNum < input.markPrice;
        // Reject wrong-side stop losses immediately
        if (onProtectiveSide) recommendedSl = slNum;
    }

    const tpRaw = obj.recommended_take_profit_price;
    let recommendedTp: number | null = null;
    if (tpRaw !== null && tpRaw !== undefined && Number.isFinite(Number(tpRaw)) && Number(tpRaw) > 0) {
        const tpNum = Number(tpRaw);
        const onProfitSide = isShort ? tpNum < input.markPrice : tpNum > input.markPrice;
        // Reject wrong-side take profits immediately
        if (onProfitSide) recommendedTp = tpNum;
    }

    const pctRaw = obj.recommended_partial_close_pct;
    let recommendedPartialPct: number | null = null;
    if (pctRaw !== null && pctRaw !== undefined && Number.isFinite(Number(pctRaw)) && Number(pctRaw) > 0) {
        recommendedPartialPct = Math.max(10, Math.min(80, Math.round(Number(pctRaw))));
    }

    const rationale = String(obj.rationale ?? "").trim().slice(0, 280);
    if (!rationale) return null;

    return {
        decision: decisionRaw,
        confidencePct: Math.round(conf),
        recommendedStopLossPrice: recommendedSl,
        recommendedTakeProfitPrice: recommendedTp,
        recommendedPartialClosePct: recommendedPartialPct,
        rationale
    };
}

export function resetSmartAnalystCircuitBreakerForTests(): void {
    quotaBlockedUntilMs = 0;
}

export async function analyzePositionWithGemini(params: {
    input: SmartPositionAnalystInput;
    apiKey: string;
    model?: string;
    fetchFn?: typeof fetch;
}): Promise<SmartPositionAnalystResult> {
    const { input, apiKey } = params;
    const model = (params.model ?? DEFAULT_MODEL).trim() || DEFAULT_MODEL;
    const fetchFn = params.fetchFn ?? fetch;

    if (!apiKey || apiKey.trim().length === 0) {
        return {
            status: "SKIPPED_NO_KEY",
            advisory: null,
            modelUsed: null,
            errorDetail: "Gemini key not configured server-side",
            evaluatedAtMs: input.nowMs
        };
    }

    if (input.nowMs < quotaBlockedUntilMs) {
        return {
            status: "QUOTA_LIMITED",
            advisory: null,
            modelUsed: model,
            errorDetail: "Gemini 429 circuit breaker active — using deterministic Smart TP/SL",
            evaluatedAtMs: input.nowMs
        };
    }

    const prompt = [
        "You are an institutional futures position risk manager (advisory only).",
        "Analyze the open position telemetry and choose the single best protective action.",
        "Never suggest loosening Stop Loss or placing SL/TP on the wrong side of markPrice.",
        "Allowed decisions: HOLD, PARTIAL_TP, MOVE_TO_BREAKEVEN, UPDATE_TRAILING_SL, UPDATE_TP, REDUCE_POSITION, CLOSE_POSITION.",
        `Position JSON: ${JSON.stringify({
            exchange: input.exchange,
            symbol: input.symbol,
            side: input.side,
            entryPrice: input.entryPrice,
            markPrice: input.markPrice,
            currentStopLoss: input.currentStopLoss,
            currentTakeProfit: input.currentTakeProfit,
            leverage: input.leverage,
            currentRMultiple: Number(input.currentRMultiple.toFixed(2)),
            trendBias: input.trendBias,
            trendStrengthScore: input.trendStrengthScore,
            reversalRiskScore: input.reversalRiskScore,
            exhaustionProbabilityPct: input.exhaustionProbabilityPct,
            remainingMoveScore: input.remainingMoveScore,
            adx14: input.adx14,
            atr14: input.atr14,
            momentumSlope: input.momentumSlope,
            rvol: input.rvol,
            buyingPressurePct: input.buyingPressurePct,
            tp1Completed: input.tp1Completed,
            breakEvenActivated: input.breakEvenActivated,
            lifecycleStage: input.lifecycleStage,
            quantSuggestedSl: input.suggestedSl,
            quantSuggestedTp: input.suggestedTp,
            nearestSupport: input.nearestSupport,
            nearestResistance: input.nearestResistance,
            fibExt1618: input.fibExt1618
        })}`
    ].join("\n");

    const url = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`;
    const body = {
        contents: [{ role: "user", parts: [{ text: prompt }] }],
        generationConfig: {
            temperature: 0.15,
            responseMimeType: "application/json",
            responseSchema: {
                type: "OBJECT",
                properties: {
                    decision: {
                        type: "STRING",
                        enum: [
                            "HOLD",
                            "PARTIAL_TP",
                            "MOVE_TO_BREAKEVEN",
                            "UPDATE_TRAILING_SL",
                            "UPDATE_TP",
                            "REDUCE_POSITION",
                            "CLOSE_POSITION"
                        ]
                    },
                    confidence_pct: { type: "NUMBER" },
                    recommended_stop_loss_price: { type: "NUMBER" },
                    recommended_take_profit_price: { type: "NUMBER" },
                    recommended_partial_close_pct: { type: "NUMBER" },
                    rationale: { type: "STRING" }
                },
                required: ["decision", "confidence_pct", "rationale"]
            }
        }
    };

    try {
        const resp = await fetchFn(url, {
            method: "POST",
            headers: {
                "Content-Type": "application/json",
                "x-goog-api-key": apiKey.trim()
            },
            body: JSON.stringify(body),
            signal: AbortSignal.timeout(9_000)
        });

        if (resp.status === 429) {
            quotaBlockedUntilMs = input.nowMs + QUOTA_BACKOFF_MS;
            return {
                status: "QUOTA_LIMITED",
                advisory: null,
                modelUsed: model,
                errorDetail: "Gemini HTTP 429 rate limited; backing off 5m",
                evaluatedAtMs: input.nowMs
            };
        }
        if (!resp.ok) {
            const errText = await resp.text().catch(() => "");
            return {
                status: "UNAVAILABLE",
                advisory: null,
                modelUsed: model,
                errorDetail: `Gemini HTTP ${resp.status}: ${scrubSecret(errText, apiKey)}`,
                evaluatedAtMs: input.nowMs
            };
        }

        const json = await resp.json() as {
            candidates?: Array<{ content?: { parts?: Array<{ text?: string }> } }>;
        };
        const rawText = json?.candidates?.[0]?.content?.parts?.[0]?.text ?? "";
        const parsed = JSON.parse(rawText);
        const advisory = validateSmartAiResponseJson(parsed, input);
        if (!advisory) {
            return {
                status: "INVALID_OUTPUT",
                advisory: null,
                modelUsed: model,
                errorDetail: "Gemini output failed deterministic schema/side validation",
                evaluatedAtMs: input.nowMs
            };
        }
        return {
            status: "COMPLETED",
            advisory,
            modelUsed: model,
            errorDetail: null,
            evaluatedAtMs: input.nowMs
        };
    } catch (err: unknown) {
        return {
            status: "UNAVAILABLE",
            advisory: null,
            modelUsed: model,
            errorDetail: scrubSecret(err, apiKey),
            evaluatedAtMs: input.nowMs
        };
    }
}
