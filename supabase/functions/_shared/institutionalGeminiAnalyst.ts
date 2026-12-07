import type { CloudAnalysisResult } from "./mtfEngine.ts";
import {
    sanitizeSymbol,
    validateAndBuildInstitutionalSnapshot,
    validateInstitutionalAiResponseJson,
    type CloudInstitutionalAiSummary,
    type InstitutionalAiAnalysisResult,
    type InstitutionalAiExecutionStatus,
    type InstitutionalMarketSnapshot,
    type QuantitativeStatus
} from "./institutionalGeminiSchemas.ts";
import {
    buildInstitutionalGeminiPrompt,
    INSTITUTIONAL_GEMINI_RESPONSE_SCHEMA,
    INSTITUTIONAL_PROMPT_VERSION
} from "./institutionalGeminiPrompts.ts";
import {
    computeInstitutionalFeatureHash,
    type InstitutionalAiCacheRepo
} from "./institutionalGeminiCache.ts";
import {
    evaluateInstitutionalDecision,
    toCloudInstitutionalAiSummary
} from "./institutionalGeminiScoring.ts";

export interface InstitutionalGeminiConfig {
    enabled: boolean;
    model: string;
    fallbackModel: string;
    maxCallsPerBatch: number;
    maxCallsPerDay: number;
    maxConcurrentRequests: number;
    requestTimeoutMs: number;
    cacheTtlMinutes: number;
}

export interface GlobalBudgetReservation {
    reserved: boolean;
    usageDate: string;
    callsUsed: number;
    callsReserved: number;
    dailyLimit: number;
    reason?: string;
}

export interface InstitutionalBudgetRepo {
    tryReserveBudget(usageDate: string, dailyLimit: number): Promise<GlobalBudgetReservation>;
    finalizeUsage(params: {
        usageDate: string;
        promptTokens: number;
        outputTokens: number;
        isError: boolean;
        isRateLimit: boolean;
        isCacheHit: boolean;
    }): Promise<void>;
    releaseReservation(usageDate: string): Promise<void>;
    recordCacheHit(usageDate: string): Promise<void>;
}

export interface InstitutionalAiReviewOutcome {
    snapshot: InstitutionalMarketSnapshot | null;
    featureHash: string | null;
    aiExecutionStatus: InstitutionalAiExecutionStatus;
    quantitativeStatus: QuantitativeStatus;
    aiResult: InstitutionalAiAnalysisResult | null;
    decisionValidation: ReturnType<typeof evaluateInstitutionalDecision>;
    summary: CloudInstitutionalAiSummary;
    consumedLiveBudgetCall: boolean;
    cacheHit: boolean;
    promptTokens: number;
    outputTokens: number;
    modelUsed: string | null;
    errorDetail: string | null;
}

const DEFAULT_MODEL = "gemini-3.5-flash-lite";
const DEFAULT_FALLBACK_MODEL = "gemini-4-hydrogen";

// Per-isolate circuit breaker for 429 rate limits and consecutive outages
let circuitOpenUntilMs = 0;
let activeConcurrentCount = 0;

export function resetInstitutionalGeminiStateForTest(): void {
    circuitOpenUntilMs = 0;
    activeConcurrentCount = 0;
}

export function getInstitutionalGeminiConfig(overrides?: Partial<InstitutionalGeminiConfig>): InstitutionalGeminiConfig {
    const envGet = (k: string): string | undefined => {
        try {
            return (globalThis as any).Deno?.env?.get?.(k);
        } catch {
            return undefined;
        }
    };

    const parseBool = (raw: string | undefined, fallback: boolean): boolean => {
        if (raw === undefined) return fallback;
        const norm = raw.trim().toLowerCase();
        if (norm === "false" || norm === "0" || norm === "no") return false;
        if (norm === "true" || norm === "1" || norm === "yes") return true;
        return fallback;
    };
    const parseIntClamped = (raw: string | undefined, fallback: number, min: number, max: number): number => {
        const n = Number(raw);
        if (!Number.isFinite(n)) return fallback;
        return Math.max(min, Math.min(max, Math.round(n)));
    };

    return {
        enabled: overrides?.enabled ?? parseBool(envGet("GEMINI_ENABLED"), true),
        model: (overrides?.model ?? envGet("GEMINI_MODEL") ?? DEFAULT_MODEL).trim() || DEFAULT_MODEL,
        fallbackModel: (overrides?.fallbackModel ?? envGet("GEMINI_FALLBACK_MODEL") ?? DEFAULT_FALLBACK_MODEL).trim() || DEFAULT_FALLBACK_MODEL,
        maxCallsPerBatch: overrides?.maxCallsPerBatch ?? parseIntClamped(envGet("GEMINI_MAX_CALLS_PER_BATCH"), 3, 0, 20),
        maxCallsPerDay: overrides?.maxCallsPerDay ?? parseIntClamped(envGet("GEMINI_MAX_CALLS_PER_DAY"), 30, 0, 5000),
        maxConcurrentRequests: overrides?.maxConcurrentRequests ?? parseIntClamped(envGet("GEMINI_MAX_CONCURRENT_REQUESTS"), 1, 1, 4),
        requestTimeoutMs: overrides?.requestTimeoutMs ?? parseIntClamped(envGet("GEMINI_REQUEST_TIMEOUT_MS"), 8500, 1000, 30000),
        cacheTtlMinutes: overrides?.cacheTtlMinutes ?? parseIntClamped(envGet("GEMINI_CACHE_TTL_MINUTES"), 60, 5, 1440)
    };
}

export function utcUsageDateString(nowMs = Date.now()): string {
    return new Date(nowMs).toISOString().slice(0, 10);
}

export function createSupabaseBudgetRepo(supabase: any): InstitutionalBudgetRepo {
    return {
        async tryReserveBudget(usageDate: string, dailyLimit: number): Promise<GlobalBudgetReservation> {
            const { data, error } = await supabase.rpc("reserve_institutional_ai_budget", {
                p_usage_date: usageDate,
                p_daily_limit: dailyLimit
            });
            if (error) {
                return {
                    reserved: false,
                    usageDate,
                    callsUsed: dailyLimit,
                    callsReserved: 0,
                    dailyLimit,
                    reason: error.message
                };
            }
            const row = Array.isArray(data) ? data[0] : data;
            return {
                reserved: Boolean(row?.reserved),
                usageDate,
                callsUsed: Number(row?.calls_used ?? 0),
                callsReserved: Number(row?.calls_reserved ?? 0),
                dailyLimit: Number(row?.daily_limit ?? dailyLimit),
                reason: row?.reason ? String(row.reason) : undefined
            };
        },
        async finalizeUsage(params): Promise<void> {
            await supabase.rpc("finalize_institutional_ai_usage", {
                p_usage_date: params.usageDate,
                p_prompt_tokens: Math.max(0, Math.round(params.promptTokens)),
                p_output_tokens: Math.max(0, Math.round(params.outputTokens)),
                p_is_error: params.isError,
                p_is_rate_limit: params.isRateLimit,
                p_is_cache_hit: params.isCacheHit
            });
        },
        async releaseReservation(usageDate: string): Promise<void> {
            await supabase.rpc("release_institutional_ai_reservation", {
                p_usage_date: usageDate
            });
        },
        async recordCacheHit(usageDate: string): Promise<void> {
            await supabase.rpc("finalize_institutional_ai_usage", {
                p_usage_date: usageDate,
                p_prompt_tokens: 0,
                p_output_tokens: 0,
                p_is_error: false,
                p_is_rate_limit: false,
                p_is_cache_hit: true
            });
        }
    };
}

export interface ShortlistCandidateScore {
    symbol: string;
    priorityScore: number;
    category: "HIGH_ACCURACY_CANDIDATE" | "REVERSAL_SETUP" | "LATE_ENTRY_RISK" | "STRUCTURE_CHANGE" | "NOT_ELIGIBLE";
    shouldReview: boolean;
}

export function classifyAiReviewCandidate(analysis: CloudAnalysisResult): ShortlistCandidateScore {
    const symbol = sanitizeSymbol(analysis.symbol);
    const gate1Ok = analysis.gates?.[0]?.passed === true;
    if (!gate1Ok) {
        return { symbol, priorityScore: 0, category: "NOT_ELIGIBLE", shouldReview: false };
    }

    // 1. New High Accuracy candidates passing deterministic gates
    if (analysis.allGatesPassed && analysis.decision !== "NO_TRADE") {
        return {
            symbol,
            priorityScore: 1000 + analysis.confluenceScore,
            category: "HIGH_ACCURACY_CANDIDATE",
            shouldReview: true
        };
    }

    // 2. Potential / confirmed reversal setups with strong confluence context
    const revState = analysis.trendReversal?.lifecycleState ?? "NORMAL";
    const revScore = analysis.trendReversal?.reversalRiskScore ?? 0;
    const adaptiveStrategy = analysis.adaptiveReport?.selectedStrategy ?? null;
    const isAdaptiveReversal = adaptiveStrategy === "BULLISH_REVERSAL" || adaptiveStrategy === "BEARISH_REVERSAL";
    if (((revState === "REVERSAL_DEVELOPING" || revState === "REVERSAL_CONFIRMED" || revScore >= 55) || isAdaptiveReversal) &&
        analysis.confluenceScore >= 62
    ) {
        return {
            symbol,
            priorityScore: 700 + Math.max(revScore, isAdaptiveReversal ? 60 : 0) + Math.round(analysis.confluenceScore * 0.5),
            category: "REVERSAL_SETUP",
            shouldReview: true
        };
    }

    // 3. Strong setups encountering late-entry / extension risk or adaptive compression WAIT
    const timing = analysis.smartEntryTiming?.timingState ?? "NO_TRADE";
    if ((analysis.confluenceScore >= 72 && (timing === "WAIT_PULLBACK" || analysis.smartEntryTiming?.isOverextended)) ||
        (analysis.finalOutcome === "WAIT" && analysis.confluenceScore >= 65)
    ) {
        return {
            symbol,
            priorityScore: 500 + analysis.confluenceScore,
            category: "LATE_ENTRY_RISK",
            shouldReview: true
        };
    }

    // 4. Key structural shifts (CHoCH / BOS / Elliott flip or compression breakout) with elevated confluence
    const ctx = analysis.institutionalContext;
    const hasKeyStructureShift = Boolean(
        ctx?.structure15m?.latestChoch ||
        ctx?.structure15m?.latestBos ||
        ctx?.failedBreakout?.detected ||
        adaptiveStrategy === "VOLATILITY_COMPRESSION_BREAKOUT"
    );
    if (hasKeyStructureShift && analysis.confluenceScore >= 70) {
        return {
            symbol,
            priorityScore: 300 + analysis.confluenceScore,
            category: "STRUCTURE_CHANGE",
            shouldReview: true
        };
    }

    return { symbol, priorityScore: 0, category: "NOT_ELIGIBLE", shouldReview: false };
}

export function selectInstitutionalAiShortlist(
    analyses: CloudAnalysisResult[],
    maxShortlist = 6
): CloudAnalysisResult[] {
    return analyses
        .map((a) => ({ analysis: a, rank: classifyAiReviewCandidate(a) }))
        .filter((x) => x.rank.shouldReview)
        .sort((a, b) => b.rank.priorityScore - a.rank.priorityScore)
        .slice(0, maxShortlist)
        .map((x) => x.analysis);
}

async function withConcurrencySlot<T>(maxConcurrent: number, fn: () => Promise<T>): Promise<T> {
    while (activeConcurrentCount >= maxConcurrent) {
        await new Promise((r) => setTimeout(r, 40));
    }
    activeConcurrentCount++;
    try {
        return await fn();
    } finally {
        activeConcurrentCount = Math.max(0, activeConcurrentCount - 1);
    }
}

async function sleepMs(ms: number): Promise<void> {
    if (ms <= 0) return;
    await new Promise((r) => setTimeout(r, ms));
}

export async function analyzeCandidateWithInstitutionalGemini(params: {
    analysis: CloudAnalysisResult;
    scanCycleId: string;
    batchCallsUsedSoFar?: number;
    apiKey?: string | null;
    nowMs?: number;
    btcContext?: { trendBias: string; regime: string; rsi14: number } | null;
    config?: Partial<InstitutionalGeminiConfig>;
    cacheRepo?: InstitutionalAiCacheRepo | null;
    budgetRepo?: InstitutionalBudgetRepo | null;
    fetchFn?: typeof fetch;
    retryBackoffBaseMs?: number;
}): Promise<InstitutionalAiReviewOutcome> {
    const nowMs = params.nowMs ?? Date.now();
    const cfg = getInstitutionalGeminiConfig(params.config);
    const usageDate = utcUsageDateString(nowMs);
    const retryBaseMs = params.retryBackoffBaseMs ?? 300;
    const batchCallsUsed = params.batchCallsUsedSoFar ?? 0;

    // Step 1: Validate closed candles, freshness & build InstitutionalMarketSnapshot
    const snapCheck = validateAndBuildInstitutionalSnapshot({
        analysis: params.analysis,
        scanCycleId: params.scanCycleId,
        nowMs,
        btcContext: params.btcContext ?? null
    });

    const quantStatus: QuantitativeStatus = snapCheck.valid
        ? "QUANTITATIVE_ANALYSIS_COMPLETE"
        : "QUANTITATIVE_INSUFFICIENT_DATA";

    if (!snapCheck.valid || !snapCheck.snapshot) {
        const decisionValidation = evaluateInstitutionalDecision({
            analysis: params.analysis,
            snapshot: null,
            aiResult: null,
            aiExecutionStatus: "SKIPPED",
            quantitativeStatus: quantStatus,
            nowMs
        });
        const summary = toCloudInstitutionalAiSummary({
            analysis: params.analysis,
            aiExecutionStatus: "SKIPPED",
            quantitativeStatus: quantStatus,
            aiResult: null,
            validation: decisionValidation,
            featureHash: null,
            cacheHit: false,
            promptTokens: 0,
            outputTokens: 0,
            modelUsed: null,
            nowMs
        });
        return {
            snapshot: null,
            featureHash: null,
            aiExecutionStatus: "SKIPPED",
            quantitativeStatus: quantStatus,
            aiResult: null,
            decisionValidation,
            summary,
            consumedLiveBudgetCall: false,
            cacheHit: false,
            promptTokens: 0,
            outputTokens: 0,
            modelUsed: null,
            errorDetail: snapCheck.issues.join("; ")
        };
    }

    const snapshot = snapCheck.snapshot;
    const featureHash = await computeInstitutionalFeatureHash(snapshot);

    // Step 2: Check deterministic feature-hash cache (does NOT consume Gemini daily call budget)
    if (params.cacheRepo) {
        const cached = await params.cacheRepo.getCached(featureHash, nowMs).catch(() => null);
        if (cached && cached.result) {
            const revalidated = validateInstitutionalAiResponseJson(
                JSON.stringify(cached.result),
                snapshot.identification.symbol,
                cached.modelUsed
            );
            if (revalidated.valid && revalidated.result) {
                if (params.budgetRepo) {
                    await params.budgetRepo.recordCacheHit(usageDate).catch(() => null);
                }
                const decisionValidation = evaluateInstitutionalDecision({
                    analysis: params.analysis,
                    snapshot,
                    aiResult: revalidated.result,
                    aiExecutionStatus: "CACHE_HIT",
                    quantitativeStatus: quantStatus,
                    nowMs
                });
                const summary = toCloudInstitutionalAiSummary({
                    analysis: params.analysis,
                    aiExecutionStatus: "CACHE_HIT",
                    quantitativeStatus: quantStatus,
                    aiResult: revalidated.result,
                    validation: decisionValidation,
                    featureHash,
                    cacheHit: true,
                    promptTokens: 0,
                    outputTokens: 0,
                    modelUsed: cached.modelUsed,
                    nowMs
                });
                return {
                    snapshot,
                    featureHash,
                    aiExecutionStatus: "CACHE_HIT",
                    quantitativeStatus: quantStatus,
                    aiResult: revalidated.result,
                    decisionValidation,
                    summary,
                    consumedLiveBudgetCall: false,
                    cacheHit: true,
                    promptTokens: 0,
                    outputTokens: 0,
                    modelUsed: cached.modelUsed,
                    errorDetail: null
                };
            }
        }
    }

    // Step 3: Check feature toggle, API key presence, circuit breaker & per-batch quota
    const apiKey = params.apiKey !== undefined
        ? params.apiKey
        : ((globalThis as any).Deno?.env?.get?.("GEMINI_API_KEY") ?? null);

    if (!cfg.enabled || !apiKey || apiKey.trim().length === 0) {
        const execStatus: InstitutionalAiExecutionStatus = !cfg.enabled ? "NOT_REVIEWED" : "UNAVAILABLE";
        const err = !cfg.enabled ? "GEMINI_ENABLED=false" : "GEMINI_API_KEY not configured in Edge Function Secrets";
        const decisionValidation = evaluateInstitutionalDecision({
            analysis: params.analysis,
            snapshot,
            aiResult: null,
            aiExecutionStatus: execStatus,
            quantitativeStatus: quantStatus,
            nowMs
        });
        return {
            snapshot,
            featureHash,
            aiExecutionStatus: execStatus,
            quantitativeStatus: quantStatus,
            aiResult: null,
            decisionValidation,
            summary: toCloudInstitutionalAiSummary({
                analysis: params.analysis,
                aiExecutionStatus: execStatus,
                quantitativeStatus: quantStatus,
                aiResult: null,
                validation: decisionValidation,
                featureHash,
                cacheHit: false,
                promptTokens: 0,
                outputTokens: 0,
                modelUsed: null,
                nowMs
            }),
            consumedLiveBudgetCall: false,
            cacheHit: false,
            promptTokens: 0,
            outputTokens: 0,
            modelUsed: null,
            errorDetail: err
        };
    }

    if (nowMs < circuitOpenUntilMs || batchCallsUsed >= cfg.maxCallsPerBatch || cfg.maxCallsPerDay <= 0) {
        const reason = nowMs < circuitOpenUntilMs
            ? "Gemini rate-limit circuit breaker open"
            : `Gemini budget limit reached (batch ${batchCallsUsed}/${cfg.maxCallsPerBatch})`;
        const decisionValidation = evaluateInstitutionalDecision({
            analysis: params.analysis,
            snapshot,
            aiResult: null,
            aiExecutionStatus: "QUOTA_LIMITED",
            quantitativeStatus: quantStatus,
            nowMs
        });
        return {
            snapshot,
            featureHash,
            aiExecutionStatus: "QUOTA_LIMITED",
            quantitativeStatus: quantStatus,
            aiResult: null,
            decisionValidation,
            summary: toCloudInstitutionalAiSummary({
                analysis: params.analysis,
                aiExecutionStatus: "QUOTA_LIMITED",
                quantitativeStatus: quantStatus,
                aiResult: null,
                validation: decisionValidation,
                featureHash,
                cacheHit: false,
                promptTokens: 0,
                outputTokens: 0,
                modelUsed: null,
                nowMs
            }),
            consumedLiveBudgetCall: false,
            cacheHit: false,
            promptTokens: 0,
            outputTokens: 0,
            modelUsed: null,
            errorDetail: reason
        };
    }

    // Step 4: Reserve global daily budget atomically BEFORE making any network call
    let budgetReserved = false;
    if (params.budgetRepo) {
        const res = await params.budgetRepo.tryReserveBudget(usageDate, cfg.maxCallsPerDay).catch((e) => ({
            reserved: false,
            usageDate,
            callsUsed: cfg.maxCallsPerDay,
            callsReserved: 0,
            dailyLimit: cfg.maxCallsPerDay,
            reason: String(e)
        }));
        if (!res.reserved) {
            const decisionValidation = evaluateInstitutionalDecision({
                analysis: params.analysis,
                snapshot,
                aiResult: null,
                aiExecutionStatus: "QUOTA_LIMITED",
                quantitativeStatus: quantStatus,
                nowMs
            });
            return {
                snapshot,
                featureHash,
                aiExecutionStatus: "QUOTA_LIMITED",
                quantitativeStatus: quantStatus,
                aiResult: null,
                decisionValidation,
                summary: toCloudInstitutionalAiSummary({
                    analysis: params.analysis,
                    aiExecutionStatus: "QUOTA_LIMITED",
                    quantitativeStatus: quantStatus,
                    aiResult: null,
                    validation: decisionValidation,
                    featureHash,
                    cacheHit: false,
                    promptTokens: 0,
                    outputTokens: 0,
                    modelUsed: null,
                    nowMs
                }),
                consumedLiveBudgetCall: false,
                cacheHit: false,
                promptTokens: 0,
                outputTokens: 0,
                modelUsed: null,
                errorDetail: res.reason ?? "Global daily Gemini quota reached"
            };
        }
        budgetReserved = true;
    }

    // Step 5: Execute bounded-concurrency Gemini request with timeout, 404 fallback, 429 cooldown & retry backoff
    const fetchImpl = params.fetchFn ?? fetch;
    const promptText = buildInstitutionalGeminiPrompt(snapshot);
    const buildRequestBody = (modelName: string) => ({
        contents: [{ role: "user", parts: [{ text: promptText }] }],
        generationConfig: {
            temperature: 0.15,
            maxOutputTokens: 4096,
            responseMimeType: "application/json",
            responseSchema: INSTITUTIONAL_GEMINI_RESPONSE_SCHEMA,
            thinkingConfig: {
                thinkingLevel: modelName.toLowerCase().includes("flash-lite") ? "MINIMAL" : "LOW"
            }
        }
    });

    const modelsToTry = cfg.model === cfg.fallbackModel ? [cfg.model] : [cfg.model, cfg.fallbackModel];
    let networkRequestDispatched = false;
    let totalPromptTokens = 0;
    let totalOutputTokens = 0;
    let rateLimited = false;
    let lastErr = "Gemini call unavailable";
    let parsedResult: InstitutionalAiAnalysisResult | null = null;
    let usedModel: string | null = null;

    try {
        await withConcurrencySlot(cfg.maxConcurrentRequests, async () => {
            for (const model of modelsToTry) {
                for (let attempt = 0; attempt < 2; attempt++) {
                    if (attempt > 0) {
                        await sleepMs(retryBaseMs * attempt);
                    }
                    try {
                        networkRequestDispatched = true;
                        const resp = await fetchImpl(
                            `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`,
                            {
                                method: "POST",
                                headers: {
                                    "Content-Type": "application/json",
                                    "x-goog-api-key": apiKey.trim()
                                },
                                body: JSON.stringify(buildRequestBody(model)),
                                signal: AbortSignal.timeout(cfg.requestTimeoutMs)
                            }
                        );

                        if (resp.status === 429) {
                            circuitOpenUntilMs = Date.now() + 5 * 60 * 1000;
                            rateLimited = true;
                            lastErr = "HTTP 429 Gemini rate limit";
                            await resp.body?.cancel?.();
                            return;
                        }
                        if (resp.status === 404) {
                            lastErr = `Model ${model} not found (404)`;
                            await resp.body?.cancel?.();
                            break; // try fallback model
                        }
                        if (resp.status >= 500) {
                            lastErr = `Gemini transient HTTP ${resp.status}`;
                            await resp.body?.cancel?.();
                            continue; // retryable
                        }
                        if (!resp.ok) {
                            lastErr = `Gemini HTTP ${resp.status}`;
                            await resp.body?.cancel?.();
                            break;
                        }

                        const json: any = await resp.json();
                        const rawText = json?.candidates?.[0]?.content?.parts?.[0]?.text;
                        totalPromptTokens = Number(json?.usageMetadata?.promptTokenCount ?? 0) || 0;
                        totalOutputTokens = Number(json?.usageMetadata?.candidatesTokenCount ?? 0) || 0;

                        if (typeof rawText !== "string" || rawText.trim().length === 0) {
                            lastErr = "Gemini returned empty text payload";
                            break;
                        }

                        const checked = validateInstitutionalAiResponseJson(
                            rawText,
                            snapshot.identification.symbol,
                            model
                        );
                        if (!checked.valid || !checked.result) {
                            lastErr = `Malformed Gemini JSON: ${checked.error ?? "schema validation failed"}`;
                            break;
                        }

                        parsedResult = checked.result;
                        usedModel = model;
                        return;
                    } catch (err: any) {
                        lastErr = err?.name === "TimeoutError" || String(err).includes("Timeout")
                            ? `Gemini request timed out after ${cfg.requestTimeoutMs}ms`
                            : (err?.message ?? String(err));
                        // retryable network/timeout error -> next attempt
                    }
                }
            }
        });
    } finally {
        if (budgetReserved && params.budgetRepo) {
            if (!networkRequestDispatched) {
                await params.budgetRepo.releaseReservation(usageDate).catch(() => null);
            } else {
                await params.budgetRepo.finalizeUsage({
                    usageDate,
                    promptTokens: totalPromptTokens,
                    outputTokens: totalOutputTokens,
                    isError: parsedResult === null && !rateLimited,
                    isRateLimit: rateLimited,
                    isCacheHit: false
                }).catch(() => null);
            }
        }
    }

    if (parsedResult !== null && usedModel !== null) {
        if (params.cacheRepo) {
            await params.cacheRepo.saveCached({
                featureHash,
                symbol: snapshot.identification.symbol,
                modelUsed: usedModel,
                result: parsedResult,
                promptTokens: totalPromptTokens,
                outputTokens: totalOutputTokens,
                createdAtMs: nowMs,
                expiresAtMs: nowMs + cfg.cacheTtlMinutes * 60_000
            }).catch(() => null);
        }

        const decisionValidation = evaluateInstitutionalDecision({
            analysis: params.analysis,
            snapshot,
            aiResult: parsedResult,
            aiExecutionStatus: "GEMINI_COMPLETED",
            quantitativeStatus: quantStatus,
            nowMs
        });
        return {
            snapshot,
            featureHash,
            aiExecutionStatus: "GEMINI_COMPLETED",
            quantitativeStatus: quantStatus,
            aiResult: parsedResult,
            decisionValidation,
            summary: toCloudInstitutionalAiSummary({
                analysis: params.analysis,
                aiExecutionStatus: "GEMINI_COMPLETED",
                quantitativeStatus: quantStatus,
                aiResult: parsedResult,
                validation: decisionValidation,
                featureHash,
                cacheHit: false,
                promptTokens: totalPromptTokens,
                outputTokens: totalOutputTokens,
                modelUsed: usedModel,
                nowMs
            }),
            consumedLiveBudgetCall: networkRequestDispatched,
            cacheHit: false,
            promptTokens: totalPromptTokens,
            outputTokens: totalOutputTokens,
            modelUsed: usedModel,
            errorDetail: null
        };
    }

    const failStatus: InstitutionalAiExecutionStatus = rateLimited ? "QUOTA_LIMITED" : "UNAVAILABLE";
    const decisionValidation = evaluateInstitutionalDecision({
        analysis: params.analysis,
        snapshot,
        aiResult: null,
        aiExecutionStatus: failStatus,
        quantitativeStatus: quantStatus,
        nowMs,
        malformedResponseError: lastErr.startsWith("Malformed") ? lastErr : null
    });

    return {
        snapshot,
        featureHash,
        aiExecutionStatus: failStatus,
        quantitativeStatus: quantStatus,
        aiResult: null,
        decisionValidation,
        summary: toCloudInstitutionalAiSummary({
            analysis: params.analysis,
            aiExecutionStatus: failStatus,
            quantitativeStatus: quantStatus,
            aiResult: null,
            validation: decisionValidation,
            featureHash,
            cacheHit: false,
            promptTokens: totalPromptTokens,
            outputTokens: totalOutputTokens,
            modelUsed: null,
            nowMs
        }),
        consumedLiveBudgetCall: networkRequestDispatched,
        cacheHit: false,
        promptTokens: totalPromptTokens,
        outputTokens: totalOutputTokens,
        modelUsed: null,
        errorDetail: lastErr
    };
}

export { INSTITUTIONAL_PROMPT_VERSION };
