/**
 * ORION Server-Side Gemini AI Analyst.
 * Security:
 *  - Reads ORION_GEMINI_API_KEY strictly from server-side environment secrets (never hardcoded, never in Android APK).
 *  - Falls back cleanly to GEMINI_API_KEY if ORION_GEMINI_API_KEY is unset.
 *  - Sends API key ONLY in the x-goog-api-key header (never in URL query strings).
 *  - Enforces strict timeout, quota/429 degradation, and bounded JSON validation.
 *  - Never overrides exact exchange OHLCV prices or hard RiskFirewall vetoes.
 */
import type { OrionDecisionRecord } from "./orionTypes.ts";

export interface OrionGeminiObservation {
    visual_status: "VERIFIED" | "UNCERTAIN" | "CONFLICT";
    confidence_adjustment: number;
    raw_conflict_detected: boolean;
    visual_summary: string;
    model: string;
    invoked: boolean;
    skippedReason: string | null;
}

export function resolveOrionGeminiConfig(envGet: (k: string) => string | undefined = defaultEnvGet): {
    apiKey: string;
    model: string;
    configured: boolean;
    keySource: "ORION_GEMINI_API_KEY" | "GEMINI_API_KEY" | "NONE";
} {
    const orionKey = (envGet("ORION_GEMINI_API_KEY") ?? "").trim();
    const sharedKey = (envGet("GEMINI_API_KEY") ?? "").trim();
    const model = (envGet("ORION_GEMINI_MODEL") ?? "gemini-2.5-flash").trim() || "gemini-2.5-flash";

    if (orionKey.length >= 16) {
        return { apiKey: orionKey, model, configured: true, keySource: "ORION_GEMINI_API_KEY" };
    }
    if (sharedKey.length >= 16) {
        return { apiKey: sharedKey, model, configured: true, keySource: "GEMINI_API_KEY" };
    }
    return { apiKey: "", model, configured: false, keySource: "NONE" };
}

function defaultEnvGet(key: string): string | undefined {
    try {
        return (globalThis as any).Deno?.env?.get?.(key);
    } catch {
        return undefined;
    }
}

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

function scrubKey(message: string, key: string): string {
    let out = String(message ?? "");
    if (key && key.length >= 8) {
        out = out.split(key).join("[REDACTED]");
    }
    return out.replace(/AQ\.[A-Za-z0-9_-]{12,}/g, "[REDACTED]").replace(/AIza[0-9A-Za-z_-]{16,}/g, "[REDACTED]");
}

function buildCompactPrompt(decision: OrionDecisionRecord): string {
    const summaryPayload = {
        engine: "ORION",
        exchange: decision.exchange,
        symbol: decision.symbol,
        direction: decision.direction,
        status: decision.status,
        confidence_score: decision.confidence_score,
        adaptive_threshold: decision.adaptive_threshold,
        market_regime: decision.market_regime,
        trend_lifecycle: decision.trend_lifecycle,
        entry_timing: decision.entry_timing_state,
        reversal_risk: decision.reversal_risk_level,
        candle_closed: decision.candle_closed,
        mtf: {
            "1D": decision.mtf_matrix["1D"]?.bias,
            "4H": `${decision.mtf_matrix["4H"]?.bias} (${decision.mtf_matrix["4H"]?.structure})`,
            "1H": `${decision.mtf_matrix["1H"]?.bias} (${decision.mtf_matrix["1H"]?.structure})`,
            "15m": `${decision.mtf_matrix["15m"]?.bias} (${decision.mtf_matrix["15m"]?.structure})`
        },
        headline_evidence: decision.evidence_breakdown.headlineSummary.slice(0, 6),
        net_rr: decision.net_risk_reward
    };

    return [
        "You are ORION's secondary chart-structure validator for USDT perpetual futures.",
        "Raw exchange OHLCV prices and RiskFirewall rules are strictly authoritative.",
        "Never invent prices, never force a trade, and flag conflicts conservatively.",
        "Return strict JSON with keys: visual_status ('VERIFIED'|'UNCERTAIN'|'CONFLICT'), confidence_adjustment (integer -15 to 8), raw_conflict_detected (boolean), visual_summary (max 220 chars).",
        `DATA: ${JSON.stringify(summaryPayload)}`
    ].join("\n");
}

export async function runOrionGeminiValidation(params: {
    decision: OrionDecisionRecord;
    envGet?: (k: string) => string | undefined;
    fetchFn?: typeof fetch;
    timeoutMs?: number;
}): Promise<OrionGeminiObservation> {
    const cfg = resolveOrionGeminiConfig(params.envGet);
    if (!cfg.configured) {
        return {
            visual_status: "UNCERTAIN",
            confidence_adjustment: 0,
            raw_conflict_detected: false,
            visual_summary: "Gemini key not configured in server secrets; raw data remains authoritative.",
            model: cfg.model,
            invoked: false,
            skippedReason: "MISSING_SERVER_SECRET"
        };
    }

    const fetchFn = params.fetchFn ?? fetch;
    const timeoutMs = params.timeoutMs ?? 10_000;
    const endpoint = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(cfg.model)}:generateContent`;

    try {
        const resp = await fetchFn(endpoint, {
            method: "POST",
            headers: {
                "Content-Type": "application/json",
                "x-goog-api-key": cfg.apiKey
            },
            body: JSON.stringify({
                contents: [{ role: "user", parts: [{ text: buildCompactPrompt(params.decision) }] }],
                generationConfig: {
                    temperature: 0.15,
                    maxOutputTokens: 256,
                    responseMimeType: "application/json"
                }
            }),
            signal: AbortSignal.timeout(timeoutMs)
        });

        if (!resp.ok) {
            const code = resp.status;
            return {
                visual_status: "UNCERTAIN",
                confidence_adjustment: 0,
                raw_conflict_detected: false,
                visual_summary: code === 429
                    ? "Gemini rate limit reached; raw analysis preserved."
                    : `Gemini unavailable (HTTP ${code}); raw analysis preserved.`,
                model: cfg.model,
                invoked: true,
                skippedReason: code === 429 ? "RATE_LIMITED" : `HTTP_${code}`
            };
        }

        const json = await resp.json() as any;
        const rawText = String(json?.candidates?.[0]?.content?.parts?.[0]?.text ?? "").trim();
        const parsed = JSON.parse(rawText);

        const rawStatus = String(parsed?.visual_status ?? "UNCERTAIN").toUpperCase();
        const visual_status: "VERIFIED" | "UNCERTAIN" | "CONFLICT" =
            rawStatus === "VERIFIED" || rawStatus === "CONFLICT" ? rawStatus : "UNCERTAIN";
        const adj = Number(parsed?.confidence_adjustment);
        const confidence_adjustment = Number.isFinite(adj) ? clamp(Math.round(adj), -15, 8) : 0;
        const raw_conflict_detected = Boolean(parsed?.raw_conflict_detected) || visual_status === "CONFLICT";
        const visual_summary = scrubKey(String(parsed?.visual_summary ?? "Validated against raw data"), cfg.apiKey).slice(0, 220);

        return {
            visual_status,
            confidence_adjustment,
            raw_conflict_detected,
            visual_summary,
            model: cfg.model,
            invoked: true,
            skippedReason: null
        };
    } catch (err) {
        return {
            visual_status: "UNCERTAIN",
            confidence_adjustment: 0,
            raw_conflict_detected: false,
            visual_summary: `Gemini check skipped (${scrubKey(err instanceof Error ? err.message : String(err), cfg.apiKey).slice(0, 100)}).`,
            model: cfg.model,
            invoked: true,
            skippedReason: "ERROR_OR_TIMEOUT"
        };
    }
}

export interface OrionAiBriefing {
    final_decision: "APPROVE" | "WAIT" | "REJECT" | "INSUFFICIENT_DATA";
    preferred_action: "EXECUTE_CONFIRMED_SETUP" | "WAIT_FOR_CONFIRMATION" | "SKIP_TRADE";
    market_bias: string;
    trend_maturity: string;
    entry_timing: string;
    entry_quality: string;
    reversal_risk: string;
    reversal_direction: string;
    trend_exhaustion_detected: boolean;
    bullish_scenario: string;
    bearish_scenario: string;
    primary_scenario: {
        direction: string;
        confirmation: string;
        invalidation: string;
    };
    alternative_scenario: {
        direction: string;
        confirmation: string;
        invalidation: string;
    };
    counter_argument: string;
    reasoning: string;
    mtf_assessment: {
        daily: string;
        four_hour: string;
        one_hour: string;
        fifteen_minute: string;
    };
    model_used: string;
    gemini_invoked: boolean;
    error_detail: string | null;
}

export async function generateOrionAiBriefing(params: {
    decision: OrionDecisionRecord;
    envGet?: (k: string) => string | undefined;
    fetchFn?: typeof fetch;
    timeoutMs?: number;
}): Promise<OrionAiBriefing> {
    const d = params.decision;
    const cfg = resolveOrionGeminiConfig(params.envGet);
    const isConfirmed = d.status === "CONFIRMED" && (d.direction === "LONG" || d.direction === "SHORT");
    const safeFinalDecision: OrionAiBriefing["final_decision"] =
        d.status === "DATA_PENDING"
            ? "INSUFFICIENT_DATA"
            : d.status === "REJECTED"
                ? "REJECT"
                : isConfirmed
                    ? "APPROVE"
                    : "WAIT";
    const safeAction: OrionAiBriefing["preferred_action"] =
        isConfirmed
            ? "EXECUTE_CONFIRMED_SETUP"
            : d.status === "DATA_PENDING" || d.status === "REJECTED"
                ? "SKIP_TRADE"
                : "WAIT_FOR_CONFIRMATION";

    const baseBriefing = (errorDetail: string | null, modelUsed: string, invoked: boolean): OrionAiBriefing => ({
        final_decision: safeFinalDecision,
        preferred_action: safeAction,
        market_bias: d.direction,
        trend_maturity: d.trend_lifecycle,
        entry_timing: d.entry_timing_state,
        entry_quality: d.confidence_level,
        reversal_risk: d.reversal_risk_level,
        reversal_direction: d.direction === "LONG" ? "BEARISH" : d.direction === "SHORT" ? "BULLISH" : "NONE",
        trend_exhaustion_detected: d.reversal_risk_level === "HIGH" || d.reversal_risk_level === "CRITICAL",
        bullish_scenario: "Bullish confirmation requires closed 15m structure holding above support with aligned 4H/1H trend.",
        bearish_scenario: "Bearish confirmation requires closed 15m breakdown below structure with confirming momentum.",
        primary_scenario: {
            direction: d.direction,
            confirmation: d.status_transition_reason,
            invalidation: d.invalidation_reason ?? "Closed candle beyond structural invalidation"
        },
        alternative_scenario: {
            direction: d.direction === "LONG" ? "SHORT" : "LONG",
            confirmation: "Confirmed structural shift on 1H/15m",
            invalidation: "Immediate reclaim of broken pivot"
        },
        counter_argument: d.invalidation_reason ?? "Chop or conflicting higher-timeframe structure may delay confirmation.",
        reasoning: d.evidence_breakdown.headlineSummary.join(" | ") || d.status_transition_reason,
        mtf_assessment: {
            daily: `${d.mtf_matrix["1D"]?.bias ?? "NEUTRAL"} • ${d.mtf_matrix["1D"]?.structure ?? "—"}`,
            four_hour: `${d.mtf_matrix["4H"]?.bias ?? "NEUTRAL"} • ${d.mtf_matrix["4H"]?.structure ?? "—"}`,
            one_hour: `${d.mtf_matrix["1H"]?.bias ?? "NEUTRAL"} • ${d.mtf_matrix["1H"]?.structure ?? "—"}`,
            fifteen_minute: `${d.mtf_matrix["15m"]?.bias ?? "NEUTRAL"} • ${d.mtf_matrix["15m"]?.structure ?? "—"}`
        },
        model_used: modelUsed,
        gemini_invoked: invoked,
        error_detail: errorDetail
    });

    if (!cfg.configured) {
        return baseBriefing(
            "ORION_GEMINI_API_KEY (or GEMINI_API_KEY) is not configured in Supabase Edge Function secrets.",
            "orion-quantitative-fallback",
            false
        );
    }

    const fetchFn = params.fetchFn ?? fetch;
    const timeoutMs = params.timeoutMs ?? 12_000;
    const endpoint = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(cfg.model)}:generateContent`;

    const promptPayload = {
        engine: "ORION",
        exchange: d.exchange,
        symbol: d.symbol,
        timeframe: d.timeframe,
        status: d.status,
        direction: d.direction,
        confidence_score: d.confidence_score,
        adaptive_threshold: d.adaptive_threshold,
        market_regime: d.market_regime,
        trend_lifecycle: d.trend_lifecycle,
        strategy: d.selected_strategy,
        entry_timing: d.entry_timing_state,
        reversal_risk: d.reversal_risk_level,
        candle_closed: d.candle_closed,
        entry_price: d.entry_price,
        stop_loss: d.stop_loss,
        take_profit_levels: d.take_profit_levels,
        net_rr: d.net_risk_reward,
        invalidation_reason: d.invalidation_reason,
        transition_reason: d.status_transition_reason,
        mtf: {
            "1D": d.mtf_matrix["1D"],
            "4H": d.mtf_matrix["4H"],
            "1H": d.mtf_matrix["1H"],
            "15m": d.mtf_matrix["15m"]
        },
        evidence: d.evidence_breakdown.headlineSummary.slice(0, 8)
    };

    const prompt = [
        "You are ORION Institutional AI Analyst for USDT perpetual futures.",
        "Raw exchange OHLCV data, 15m candle-close rule, and ORION RiskFirewall are strictly authoritative.",
        "Never invent entry/SL/TP prices and never force a trade when status is WAIT/REJECTED/DATA_PENDING.",
        "Return strict JSON with keys: market_bias (string), trend_maturity (string), entry_timing (string), entry_quality ('HIGH'|'MEDIUM'|'LOW'), reversal_risk ('LOW'|'MODERATE'|'HIGH'|'CRITICAL'), reversal_direction ('NONE'|'BULLISH'|'BEARISH'), trend_exhaustion_detected (boolean), bullish_scenario (string), bearish_scenario (string), primary_confirmation (string), primary_invalidation (string), alt_confirmation (string), alt_invalidation (string), counter_argument (string), reasoning (concise 1-2 sentences).",
        `DATA: ${JSON.stringify(promptPayload)}`
    ].join("\n");

    try {
        const resp = await fetchFn(endpoint, {
            method: "POST",
            headers: {
                "Content-Type": "application/json",
                "x-goog-api-key": cfg.apiKey
            },
            body: JSON.stringify({
                contents: [{ role: "user", parts: [{ text: prompt }] }],
                generationConfig: {
                    temperature: 0.2,
                    maxOutputTokens: 768,
                    responseMimeType: "application/json"
                }
            }),
            signal: AbortSignal.timeout(timeoutMs)
        });

        if (!resp.ok) {
            const detail = resp.status === 429
                ? "ORION Gemini rate limit reached (HTTP 429)."
                : `ORION Gemini API returned HTTP ${resp.status}.`;
            return baseBriefing(detail, "orion-quantitative-fallback", true);
        }

        const json = await resp.json() as any;
        const rawText = String(json?.candidates?.[0]?.content?.parts?.[0]?.text ?? "").trim();
        if (!rawText) {
            return baseBriefing("ORION Gemini returned an empty response.", "orion-quantitative-fallback", true);
        }
        const parsed = JSON.parse(rawText);
        const fb = baseBriefing(null, `orion-${cfg.model}`, true);

        return {
            ...fb,
            market_bias: scrubKey(String(parsed?.market_bias ?? fb.market_bias), cfg.apiKey).slice(0, 60),
            trend_maturity: scrubKey(String(parsed?.trend_maturity ?? fb.trend_maturity), cfg.apiKey).slice(0, 60),
            entry_timing: scrubKey(String(parsed?.entry_timing ?? fb.entry_timing), cfg.apiKey).slice(0, 60),
            entry_quality: scrubKey(String(parsed?.entry_quality ?? fb.entry_quality), cfg.apiKey).slice(0, 24),
            reversal_risk: scrubKey(String(parsed?.reversal_risk ?? fb.reversal_risk), cfg.apiKey).slice(0, 24),
            reversal_direction: scrubKey(String(parsed?.reversal_direction ?? fb.reversal_direction), cfg.apiKey).slice(0, 24),
            trend_exhaustion_detected: Boolean(parsed?.trend_exhaustion_detected ?? fb.trend_exhaustion_detected),
            bullish_scenario: scrubKey(String(parsed?.bullish_scenario ?? fb.bullish_scenario), cfg.apiKey).slice(0, 320),
            bearish_scenario: scrubKey(String(parsed?.bearish_scenario ?? fb.bearish_scenario), cfg.apiKey).slice(0, 320),
            primary_scenario: {
                direction: fb.primary_scenario.direction,
                confirmation: scrubKey(String(parsed?.primary_confirmation ?? fb.primary_scenario.confirmation), cfg.apiKey).slice(0, 240),
                invalidation: scrubKey(String(parsed?.primary_invalidation ?? fb.primary_scenario.invalidation), cfg.apiKey).slice(0, 240)
            },
            alternative_scenario: {
                direction: fb.alternative_scenario.direction,
                confirmation: scrubKey(String(parsed?.alt_confirmation ?? fb.alternative_scenario.confirmation), cfg.apiKey).slice(0, 240),
                invalidation: scrubKey(String(parsed?.alt_invalidation ?? fb.alternative_scenario.invalidation), cfg.apiKey).slice(0, 240)
            },
            counter_argument: scrubKey(String(parsed?.counter_argument ?? fb.counter_argument), cfg.apiKey).slice(0, 280),
            reasoning: scrubKey(String(parsed?.reasoning ?? fb.reasoning), cfg.apiKey).slice(0, 420),
            model_used: `orion-${cfg.model}`,
            gemini_invoked: true,
            error_detail: null
        };
    } catch (err) {
        return baseBriefing(
            `ORION Gemini request failed (${scrubKey(err instanceof Error ? err.message : String(err), cfg.apiKey).slice(0, 120)}).`,
            "orion-quantitative-fallback",
            true
        );
    }
}
