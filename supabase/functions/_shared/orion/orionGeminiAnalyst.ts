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
