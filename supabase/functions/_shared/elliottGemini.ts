import type { ElliottWaveAnalysis } from "./elliottWave.ts";

export interface CloudElliottWaveAiInsight {
    model_used: string;
    narrative_summary: string;
    primary_vs_alt_reasoning: string;
    invalidation_explanation: string;
    risk_caution: string;
    ai_bias_note: string;
    cache_hit: boolean;
    is_fallback: boolean;
    prompt_tokens: number;
    output_tokens: number;
    generated_at_ms: number;
}

export interface GeminiShortlistInput {
    symbol: string;
    timeframe: string;
    decision: "CONFIRMED_LONG" | "CONFIRMED_SHORT" | "NO_TRADE";
    allGatesPassed: boolean;
    confluenceScore: number;
    regime: string;
    signalReason: string;
    elliott: ElliottWaveAnalysis;
}

export interface ElliottAiCacheRepo {
    getCached(inputHash: string, nowMs: number): Promise<CloudElliottWaveAiInsight | null>;
    saveCache(params: {
        inputHash: string;
        symbol: string;
        timeframe: string;
        modelUsed: string;
        insight: CloudElliottWaveAiInsight;
        promptTokens: number;
        outputTokens: number;
        ttlMinutes: number;
    }): Promise<void>;
}

const DEFAULT_PRIMARY_MODEL = "gemini-2.5-flash";
const DEFAULT_FALLBACK_MODEL = "gemini-2.0-flash";
const CACHE_TTL_MINUTES = 60;

// In-isolate circuit breaker state when free-tier RPM/RPD quota returns 429
let rateLimitOpenUntilMs = 0;

export function resetGeminiCircuitBreakerForTest(): void {
    rateLimitOpenUntilMs = 0;
}

export function shouldRunGeminiOnCandidate(input: GeminiShortlistInput): boolean {
    if (!input.elliott.primaryCount) return false;
    if (input.elliott.validityState === "UNAVAILABLE" || input.elliott.validityState === "INVALID") {
        return false;
    }
    if (input.allGatesPassed && input.decision !== "NO_TRADE") {
        return true;
    }
    return input.elliott.primaryCount.waveScore >= 68 && input.confluenceScore >= 68;
}

export function buildCompactGeminiPayload(input: GeminiShortlistInput) {
    const p = input.elliott.primaryCount;
    return {
        symbol: input.symbol,
        timeframe: input.timeframe,
        decision: input.decision,
        confluenceScore: input.confluenceScore,
        regime: input.regime,
        primaryWave: p ? {
            id: p.id,
            pattern: p.patternType,
            direction: p.direction,
            degree: p.degree,
            currentWave: p.currentWaveLabel,
            validity: p.validityState,
            waveScore: p.waveScore,
            invalidationLevel: Number(p.invalidationLevel.toFixed(6)),
            topFibs: p.fibExtensions.slice(0, 3).map(f => ({ l: f.label, p: Number(f.price.toFixed(6)) }))
        } : null,
        alternatives: input.elliott.alternativeCounts.slice(0, 2).map(a => ({
            id: a.id,
            pattern: a.patternType,
            direction: a.direction,
            waveScore: a.waveScore,
            currentWave: a.currentWaveLabel
        })),
        mtf: {
            bias: input.elliott.mtfAlignment.overallWaveBias,
            score: input.elliott.mtfAlignment.alignmentScore,
            summary: input.elliott.mtfAlignment.nestingSummary,
            conflicts: input.elliott.mtfAlignment.conflicts.slice(0, 2)
        },
        reversal: {
            state: input.elliott.reversalSignal.state,
            triggerWave: input.elliott.reversalSignal.triggerWave,
            factors: input.elliott.reversalSignal.confluenceFactors.slice(0, 3)
        }
    };
}

export async function computeElliottInputHash(payload: unknown): Promise<string> {
    const encoded = new TextEncoder().encode(JSON.stringify(payload));
    const digest = await crypto.subtle.digest("SHA-256", encoded);
    return Array.from(new Uint8Array(digest))
        .map(b => b.toString(16).padStart(2, "0"))
        .join("");
}

export function buildDeterministicElliottInsight(
    input: GeminiShortlistInput,
    nowMs: number,
    reasonTag = "deterministic-math-fallback"
): CloudElliottWaveAiInsight {
    const p = input.elliott.primaryCount;
    const alt = input.elliott.alternativeCounts[0];
    const mtfConflict = input.elliott.mtfAlignment.conflicts[0];
    return {
        model_used: reasonTag,
        narrative_summary: p
            ? `${input.symbol} (${input.timeframe}) shows ${p.direction.toLowerCase()} ${p.patternType.replace(/_/g, " ")} in ${p.currentWaveLabel} (${p.validityState}, Q=${p.waveScore}/100).`
            : `${input.symbol} (${input.timeframe}) lacks a qualified Elliott structure.`,
        primary_vs_alt_reasoning: alt
            ? `Primary (${p?.currentWaveLabel ?? "N/A"}, Q=${p?.waveScore ?? 0}) leads ${alt.patternType.replace(/_/g, " ")} (${alt.direction}, Q=${alt.waveScore}).`
            : "No competing valid alternative wave count detected in the current pivot window.",
        invalidation_explanation: p
            ? `Strict structural invalidation triggers on a closed bar past ${p.invalidationLevel.toFixed(4)} (${p.invalidationReason}).`
            : "Wait for swing structure clarity before defining wave invalidation.",
        risk_caution: mtfConflict
            ? `MTF caution: ${mtfConflict}. Wave quality is NOT win probability.`
            : "Evaluate net Risk:Reward and closed-bar confirmation; Elliott quality score is not a profit probability.",
        ai_bias_note: input.elliott.signalImpact.summary,
        cache_hit: false,
        is_fallback: true,
        prompt_tokens: 0,
        output_tokens: 0,
        generated_at_ms: nowMs
    };
}

export function parseStructuredGeminiJson(
    rawText: string,
    modelUsed: string,
    nowMs: number,
    promptTokens: number,
    outputTokens: number
): CloudElliottWaveAiInsight | null {
    try {
        const cleaned = rawText
            .trim()
            .replace(/^```json\s*/i, "")
            .replace(/^```\s*/i, "")
            .replace(/```$/i, "")
            .trim();
        const parsed = JSON.parse(cleaned);
        if (!parsed || typeof parsed !== "object") return null;
        const narrative = String(parsed.narrative_summary ?? "").trim().slice(0, 360);
        const primaryVsAlt = String(parsed.primary_vs_alt_reasoning ?? "").trim().slice(0, 280);
        const inv = String(parsed.invalidation_explanation ?? "").trim().slice(0, 260);
        const caution = String(parsed.risk_caution ?? "").trim().slice(0, 240);
        const biasNote = String(parsed.ai_bias_note ?? "").trim().slice(0, 220);
        if (!narrative) return null;

        return {
            model_used: modelUsed,
            narrative_summary: narrative,
            primary_vs_alt_reasoning: primaryVsAlt || "Primary wave structure dominates current pivot fit.",
            invalidation_explanation: inv || "Respect closed-candle wave invalidation boundary.",
            risk_caution: caution || "Use structural stop-loss sizing; wave counts carry invalidation risk.",
            ai_bias_note: biasNote || "Auxiliary wave commentary only; math rules remain authoritative.",
            cache_hit: false,
            is_fallback: false,
            prompt_tokens: promptTokens,
            output_tokens: outputTokens,
            generated_at_ms: nowMs
        };
    } catch {
        return null;
    }
}

export async function analyzeElliottCandidateWithGemini(
    input: GeminiShortlistInput,
    options?: {
        apiKey?: string | null;
        modelName?: string | null;
        fallbackModelName?: string | null;
        nowMs?: number;
        cacheRepo?: ElliottAiCacheRepo | null;
        fetchFn?: typeof fetch;
        timeoutMs?: number;
    }
): Promise<CloudElliottWaveAiInsight> {
    const nowMs = options?.nowMs ?? Date.now();
    if (!shouldRunGeminiOnCandidate(input)) {
        return buildDeterministicElliottInsight(input, nowMs, "not-shortlisted");
    }

    const compactPayload = buildCompactGeminiPayload(input);
    const inputHash = await computeElliottInputHash(compactPayload);

    if (options?.cacheRepo) {
        const cached = await options.cacheRepo.getCached(inputHash, nowMs).catch(() => null);
        if (cached) {
            return { ...cached, cache_hit: true };
        }
    }

    const apiKey = options?.apiKey !== undefined
        ? options.apiKey
        : ((globalThis as any).Deno?.env?.get?.("GEMINI_API_KEY") ?? null);

    if (!apiKey || apiKey.trim().length === 0) {
        return buildDeterministicElliottInsight(input, nowMs, "gemini-key-not-configured");
    }

    if (nowMs < rateLimitOpenUntilMs) {
        return buildDeterministicElliottInsight(input, nowMs, "gemini-rate-limit-cooldown");
    }

    const primaryModel = (options?.modelName ?? (globalThis as any).Deno?.env?.get?.("GEMINI_MODEL") ?? DEFAULT_PRIMARY_MODEL).trim();
    const fallbackModel = (options?.fallbackModelName ?? DEFAULT_FALLBACK_MODEL).trim();
    const fetchImpl = options?.fetchFn ?? fetch;
    const timeoutMs = options?.timeoutMs ?? 8500;

    const systemInstruction =
        "You are an institutional Elliott Wave assistant for USD-M crypto futures. " +
        "Explain the provided mathematically verified wave count concisely. " +
        "NEVER fabricate prices, NEVER override hard invalidation rules, and NEVER claim wave score equals win probability.";

    const buildRequestBody = (modelName: string) => ({
        contents: [
            {
                role: "user",
                parts: [{
                    text: `${systemInstruction}\nCandidate JSON:\n${JSON.stringify(compactPayload)}`
                }]
            }
        ],
        generationConfig: {
            temperature: 0.2,
            maxOutputTokens: 2048,
            responseMimeType: "application/json",
            responseSchema: {
                type: "OBJECT",
                properties: {
                    narrative_summary: { type: "STRING" },
                    primary_vs_alt_reasoning: { type: "STRING" },
                    invalidation_explanation: { type: "STRING" },
                    risk_caution: { type: "STRING" },
                    ai_bias_note: { type: "STRING" }
                },
                required: [
                    "narrative_summary",
                    "primary_vs_alt_reasoning",
                    "invalidation_explanation",
                    "risk_caution",
                    "ai_bias_note"
                ]
            },
            thinkingConfig: {
                thinkingLevel: modelName.toLowerCase().includes("flash-lite") ? "MINIMAL" : "LOW"
            }
        }
    });

    const modelsToTry = [primaryModel, fallbackModel, "gemini-1.5-flash"]
        .filter((m, idx, arr) => m && m.trim().length > 0 && arr.indexOf(m) === idx);

    for (const model of modelsToTry) {
        try {
            const resp = await fetchImpl(
                `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`,
                {
                    method: "POST",
                    headers: {
                        "Content-Type": "application/json",
                        "x-goog-api-key": apiKey.trim()
                    },
                    body: JSON.stringify(buildRequestBody(model)),
                    signal: AbortSignal.timeout(timeoutMs)
                }
            );

            if (resp.status === 429) {
                rateLimitOpenUntilMs = nowMs + 5 * 60 * 1000;
                return buildDeterministicElliottInsight(input, nowMs, "gemini-429-fallback");
            }
            if (resp.status === 404) {
                continue; // try fallback flash model
            }
            if (!resp.ok) {
                return buildDeterministicElliottInsight(input, nowMs, `gemini-http-${resp.status}`);
            }

            const json: any = await resp.json();
            const rawText = json?.candidates?.[0]?.content?.parts?.[0]?.text;
            const promptTokens = Number(json?.usageMetadata?.promptTokenCount ?? 0) || 0;
            const outputTokens = Number(json?.usageMetadata?.candidatesTokenCount ?? 0) || 0;

            if (typeof rawText === "string") {
                const parsed = parseStructuredGeminiJson(rawText, model, nowMs, promptTokens, outputTokens);
                if (parsed) {
                    if (options?.cacheRepo) {
                        await options.cacheRepo.saveCache({
                            inputHash,
                            symbol: input.symbol,
                            timeframe: input.timeframe,
                            modelUsed: model,
                            insight: parsed,
                            promptTokens,
                            outputTokens,
                            ttlMinutes: CACHE_TTL_MINUTES
                        }).catch(() => null);
                    }
                    return parsed;
                }
            }
        } catch {
            // Try fallback or return deterministic fallback cleanly
        }
    }

    return buildDeterministicElliottInsight(input, nowMs, "gemini-unavailable-fallback");
}
