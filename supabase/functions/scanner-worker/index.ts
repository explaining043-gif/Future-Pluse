import { createClient } from "npm:@supabase/supabase-js@2";
import { buildInternalServiceHeaders, isServiceRoleAuthorized } from "../_shared/auth.ts";
import { fetchBinanceKlines } from "../_shared/binance.ts";
import { createFunctionLogger, persistExecutionLog, sanitizeLogMessage } from "../_shared/logger.ts";
import {
    evaluateCloudSymbolWithCache,
    type CloudAnalysisResult,
    type HtfEvaluationSource,
    type TfCachedPayload
} from "../_shared/mtfEngine.ts";
import {
    ATLAS_CONFIG_VERSION,
    ATLAS_ENGINE_ID,
    ATLAS_ENGINE_VERSION,
    buildSharedOrionBundleFromBinanceCandles,
    buildTritonElliottUpserts,
    checkOrionProductionPublishEligibility,
    checkTritonMtfPublishEligibility,
    checkTritonProductionPublishEligibility,
    mapOrionDecisionToTradingSignalRow,
    mapTritonDecisionToTradingSignalRow,
    mapTritonMtfResultToTradingSignalRow,
    normalizeEngineId,
    resolveActiveEngineGroups,
    runAtlasEngineEvaluation,
    runOrionEngineEvaluation,
    runTritonDec13MtfEvaluation,
    runTritonEngineEvaluation,
    type EngineId,
    type EngineJobDescriptor
} from "../_shared/engineRouter.ts";
import {
    expectedLatestClosedTimeMs,
    TIMEFRAME_DURATION_MS,
    type TimeframeCode
} from "../_shared/validator.ts";
import {
    buildDeterministicElliottInsight,
    type CloudElliottWaveAiInsight
} from "../_shared/elliottGemini.ts";
import {
    analyzeCandidateWithInstitutionalGemini,
    classifyAiReviewCandidate,
    createSupabaseBudgetRepo,
    getInstitutionalGeminiConfig,
    type InstitutionalAiReviewOutcome
} from "../_shared/institutionalGeminiAnalyst.ts";
import { createSupabaseInstitutionalCacheRepo } from "../_shared/institutionalGeminiCache.ts";
import {
    SignalLifecycleState,
    SignalAlertCategory,
    canTransitionLifecycle,
    isTerminalLifecycleState,
    isActiveMonitoringState,
    isLongSignalDirection,
    buildSetupFingerprint,
    evaluateActiveSignalMonitoring,
    resolveCandidateTransition,
    type CanonicalDecisionSnapshot,
    type LifecycleEventType,
    type MonitoringCandleBar
} from "../_shared/signalLifecycle.ts";
import { DirectionalBias } from "../_shared/adaptiveModels.ts";
import {
    HistoricalReliabilityLevel,
    type HistoricalIntelligenceReport,
    type HistoricalOutcomeStats,
    type HistoricalSimilarityReport
} from "../_shared/historicalIntelligenceModels.ts";
import { HistoricalEvidenceProvider } from "../_shared/historicalEvidenceProvider.ts";

const COOLDOWN_MS = 30 * 60 * 1000;
const BATCH_LEASE_SECONDS = 120;
const WORKER_SOFT_BUDGET_MS = 38_000;
const AI_CALL_CUTOFF_MS = 31_000;
const MULTI_BATCH_WALL_BUDGET_MS = 20_000;
const MAX_BATCHES_PER_INVOCATION = 2;

function scheduleBackground(promise: Promise<unknown>) {
    const rt = (globalThis as any).EdgeRuntime;
    if (rt && typeof rt.waitUntil === "function") {
        rt.waitUntil(promise);
    }
}

function isValidCachedPayload(payload: any): payload is TfCachedPayload {
    return Boolean(
        payload &&
        typeof payload === "object" &&
        payload.snapshot &&
        typeof payload.snapshot.closedAtMillis === "number" &&
        typeof payload.snapshot.trendBias === "string" &&
        payload.priceAction &&
        Array.isArray(payload.priceAction.resistanceLevels) &&
        Array.isArray(payload.priceAction.supportLevels)
    );
}

async function loadCachedHistoricalReports(
    supabase: any,
    symbols: string[],
    nowMs: number,
    timeoutMs: number = 1200
): Promise<Map<string, HistoricalIntelligenceReport>> {
    const out = new Map<string, HistoricalIntelligenceReport>();
    if (symbols.length === 0) return out;
    if ((Deno.env.get("ENABLE_HISTORICAL_DB_CACHE") ?? "false").trim().toLowerCase() !== "true") {
        return out;
    }
    try {
        const queryPromise = Promise.allSettled([
            supabase
                .from("historical_validation_results")
                .select("symbol, timeframe, total_trades, win_rate_pct, profit_factor, net_profit_r, max_drawdown_pct, avg_reward_risk, mfe_avg_pct, mae_avg_pct, tp1_hit_rate_pct, sl_hit_rate_pct, metrics_json, walk_forward_oos_win_rate_pct, walk_forward_oos_expectancy_r, ambiguous_same_candle_count, breakeven_count, start_time, end_time")
                .in("symbol", symbols)
                .eq("timeframe", "15m")
                .order("created_at", { ascending: false })
                .limit(symbols.length * 2),
            supabase
                .from("historical_pattern_matches")
                .select("symbol, timeframe, query_candle_time, matches_count, avg_similarity_score, bullish_outcome_pct, bearish_outcome_pct, avg_mfe_pct, avg_mae_pct, tp1_hit_rate_pct, sl_hit_rate_pct, evidence_reliability, summary")
                .in("symbol", symbols)
                .eq("timeframe", "15m")
                .order("created_at", { ascending: false })
                .limit(symbols.length * 2)
        ]);
        const timeoutPromise = new Promise<null>((resolve) => setTimeout(() => resolve(null), timeoutMs));
        const settled = await Promise.race([queryPromise, timeoutPromise]);
        if (!settled) return out;

        const valBySym = new Map<string, any>();
        if (settled[0].status === "fulfilled" && Array.isArray(settled[0].value?.data)) {
            for (const row of settled[0].value.data) {
                if (row?.symbol && !valBySym.has(row.symbol)) {
                    valBySym.set(row.symbol, row);
                }
            }
        }
        const matchBySym = new Map<string, any>();
        if (settled[1].status === "fulfilled" && Array.isArray(settled[1].value?.data)) {
            for (const row of settled[1].value.data) {
                if (row?.symbol && !matchBySym.has(row.symbol)) {
                    matchBySym.set(row.symbol, row);
                }
            }
        }

        for (const sym of symbols) {
            const v = valBySym.get(sym);
            const m = matchBySym.get(sym);
            const totalTrades = Number(v?.total_trades ?? 0);
            const matchesCount = Number(m?.matches_count ?? 0);
            if (totalTrades < 80 && matchesCount < 5) continue;

            const metricsJson = (v?.metrics_json && typeof v.metrics_json === "object") ? v.metrics_json : {};
            const expectancyR = Number(metricsJson.expectancyR ?? v?.net_profit_r ?? 0);
            const slHitPct = Number(v?.sl_hit_rate_pct ?? 0);
            const maxDrawdownPct = Number(v?.max_drawdown_pct ?? 0);
            const winRatePct = Number(v?.win_rate_pct ?? 0);
            const bullPct = Number(m?.bullish_outcome_pct ?? 0);
            const bearPct = Number(m?.bearish_outcome_pct ?? 0);
            const revPct = Math.max(0, 100 - Math.max(bullPct, bearPct));

            const reliability = totalTrades >= 200
                ? HistoricalReliabilityLevel.HIGH
                : totalTrades >= 80
                ? HistoricalReliabilityLevel.MEDIUM
                : HistoricalReliabilityLevel.LOW;

            const simReport: HistoricalSimilarityReport = {
                symbol: sym,
                timeframe: "15m",
                queryCandleTime: Number(m?.query_candle_time ?? nowMs),
                matchesFoundCount: matchesCount,
                avgSimilarityScore: Number(m?.avg_similarity_score ?? 0),
                bullishContinuationProbabilityPct: bullPct,
                bearishContinuationProbabilityPct: bearPct,
                reversalProbabilityPct: matchesCount >= 5 ? revPct : 0,
                avgMfePct: Number(m?.avg_mfe_pct ?? v?.mfe_avg_pct ?? 0),
                avgMaePct: Number(m?.avg_mae_pct ?? v?.mae_avg_pct ?? 0),
                expectedRewardToRisk: Number(v?.avg_reward_risk ?? 0),
                tp1HitRatePct: Number(m?.tp1_hit_rate_pct ?? v?.tp1_hit_rate_pct ?? 0),
                tp2HitRatePct: 0,
                slHitRatePct: Number(m?.sl_hit_rate_pct ?? slHitPct),
                medianBarsToOutcome: 0,
                sampleSize: matchesCount,
                confidenceIntervalMarginPct: matchesCount > 0 ? Math.round((196 / Math.sqrt(matchesCount)) * 10) / 10 : 0,
                evidenceReliability: matchesCount >= 5 ? reliability : HistoricalReliabilityLevel.INSUFFICIENT_DATA,
                summary: String(m?.summary ?? "Cached Supabase historical validation snapshot."),
                topMatches: [],
                insufficientData: matchesCount < 5
            };

            const outcomeStats: HistoricalOutcomeStats | null = totalTrades >= 80
                ? {
                    totalTradesAnalyzed: totalTrades,
                    winRatePct,
                    profitFactor: Number(v?.profit_factor ?? 0),
                    expectancyR,
                    maxDrawdownPct,
                    avgFavorableExcursionR: Number(metricsJson.avgFavorableExcursionR ?? 0),
                    avgAdverseExcursionR: Number(metricsJson.avgAdverseExcursionR ?? 0),
                    tp1AchievementPct: Number(v?.tp1_hit_rate_pct ?? 0),
                    tp2AchievementPct: Number(metricsJson.tp2AchievementPct ?? 0),
                    tp3AchievementPct: Number(metricsJson.tp3AchievementPct ?? 0),
                    slHitPct,
                    medianBarsHeld: Number(metricsJson.medianBarsHeld ?? 0),
                    walkForwardSharpeRatio: Number(metricsJson.walkForwardSharpeRatio ?? 0),
                    ambiguousSameCandleCount: Number(v?.ambiguous_same_candle_count ?? 0),
                    breakevenCount: Number(v?.breakeven_count ?? 0),
                    walkForwardOosWinRatePct: Number(v?.walk_forward_oos_win_rate_pct ?? 0),
                    walkForwardOosExpectancyR: Number(v?.walk_forward_oos_expectancy_r ?? 0),
                    insufficientData: false
                }
                : null;

            const cachedImpact = HistoricalEvidenceProvider.evaluateFromCachedMetrics({
                winRatePct,
                expectancyR,
                totalTrades,
                slHitPct,
                maxDrawdownPct,
                matchedCount: matchesCount,
                continuationProbPct: Math.max(bullPct, bearPct),
                reversalProbPct: matchesCount >= 5 ? revPct : 0
            });

            out.set(sym, {
                symbol: sym,
                timeframe: "15m",
                earliestDataAvailableMs: v?.start_time ? Number(v.start_time) : null,
                latestSynchronizedAtMs: v?.end_time ? Number(v.end_time) : nowMs,
                totalHistoricalCandles: Math.max(totalTrades, matchesCount),
                coverageDays: v?.start_time && v?.end_time
                    ? Math.max(1, Math.round((Number(v.end_time) - Number(v.start_time)) / 86_400_000))
                    : 0,
                dataCompletenessPct: 100.0,
                trendContext: bullPct > bearPct ? DirectionalBias.BULLISH : bearPct > bullPct ? DirectionalBias.BEARISH : DirectionalBias.NEUTRAL,
                patternSimilarity: simReport,
                candlestickIntelligence: null,
                elliottWaveIntelligence: null,
                trendLifecycleIntelligence: null,
                outcomeValidation: outcomeStats,
                evidenceReliability: reliability,
                summary: `Cached Historical [${reliability}]: ${totalTrades} trades, WR ${winRatePct.toFixed(1)}%, Exp ${expectancyR.toFixed(2)}R`,
                signalInfluenceSummary: cachedImpact.explanation,
                evidenceVersion: "hist-v2.0-cache",
                dataProvenance: "SUPABASE_HISTORICAL_CACHE",
                evidenceImpact: cachedImpact
            });
        }
    } catch {
        // Non-blocking: return partial/empty map on DB error or missing table
    }
    return out;
}

async function processSymbol(
    symbol: string,
    fundingRate: number | null,
    cachedRowsByTf: Map<string, any>,
    nowMs: number,
    expectedClosed: Record<"1h" | "4h" | "1d", number>,
    cachedHistoricalReport: HistoricalIntelligenceReport | null = null,
    includeOrionCandles: boolean = false
) {
    const htfSources: Partial<Record<"1h" | "4h" | "1d", HtfEvaluationSource>> = {};
    const fetchList: Array<{ tf: "1h" | "4h" | "1d"; limit: number }> = [];
    let reusedHtfCount = 0;

    for (const tf of ["1h", "4h", "1d"] as const) {
        const row = cachedRowsByTf.get(tf);
        const maxAge = TIMEFRAME_DURATION_MS[tf as TimeframeCode] * 2 + 120_000;
        const closedAt = row ? Number(row.closed_candle_time) : 0;
        const isFreshBoundary = closedAt === expectedClosed[tf] && (nowMs - closedAt) <= maxAge;

        if (!includeOrionCandles && row && isFreshBoundary && isValidCachedPayload(row.payload_json)) {
            htfSources[tf] = { kind: "cached", payload: row.payload_json };
            reusedHtfCount++;
        } else {
            fetchList.push({ tf, limit: tf === "1d" ? 100 : 250 });
        }
    }

    const [c15m, ...fetchedHtf] = await Promise.all([
        fetchBinanceKlines(symbol, "15m", 250),
        ...fetchList.map((item) => fetchBinanceKlines(symbol, item.tf, item.limit))
    ]);

    fetchList.forEach((item, idx) => {
        htfSources[item.tf] = { kind: "candles", candles: fetchedHtf[idx] };
    });

    const atlasOut = runAtlasEngineEvaluation({
        symbol,
        candles15m: c15m,
        htfSources,
        fundingRate,
        nowMs,
        exchange: "BINANCE_FUTURES",
        cachedHistoricalReport
    });
    return {
        analysis: atlasOut.analysis,
        reusedHtfCount,
        candles15m: c15m,
        htfSources
    };
}

function deriveElliottInsightFromInstitutional(
    analysis: CloudAnalysisResult,
    review: InstitutionalAiReviewOutcome | null,
    nowMs: number
): CloudElliottWaveAiInsight | null {
    if (!analysis.elliottWave?.primaryCount) return null;
    const p = analysis.elliottWave.primaryCount;
    const ai = review?.aiResult;
    if (ai && review) {
        const biasNote = [ai.market_bias, ai.trend_maturity, ai.entry_assessment?.timing]
            .filter((part): part is string => typeof part === "string" && part.trim().length > 0)
            .join(" · ");
        return {
            model_used: review.modelUsed ?? ai.model_used ?? "gemini",
            narrative_summary: ai.elliott_assessment?.primary_count_assessment ?? ai.explanation ?? "",
            primary_vs_alt_reasoning: ai.elliott_assessment?.alternative_count_assessment ?? "",
            invalidation_explanation: ai.primary_scenario?.invalidation ?? "",
            risk_caution: ai.counter_argument?.strongest_opposing_evidence?.[0] ?? ai.explanation ?? "",
            ai_bias_note: biasNote || "NEUTRAL",
            cache_hit: review.cacheHit,
            is_fallback: false,
            prompt_tokens: review.promptTokens,
            output_tokens: review.outputTokens,
            generated_at_ms: nowMs
        };
    }

    if (analysis.allGatesPassed && analysis.decision !== "NO_TRADE") {
        return buildDeterministicElliottInsight(
            {
                symbol: analysis.symbol,
                timeframe: analysis.timeframe,
                decision: analysis.decision,
                allGatesPassed: analysis.allGatesPassed,
                confluenceScore: analysis.confluenceScore,
                regime: analysis.regime,
                signalReason: analysis.signalReason,
                elliott: analysis.elliottWave
            },
            nowMs,
            review ? `fallback-${review.aiExecutionStatus.toLowerCase()}` : "deterministic-math-fallback"
        );
    }
    return null;
}

Deno.serve(async (req) => {
    const logger = createFunctionLogger("scanner-worker", req);
    const startedMs = Date.now();
    const supabaseUrl = (Deno.env.get("SUPABASE_URL") ?? "").trim().replace(/\/+$/, "");
    const supabaseServiceKey = (Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "").trim();
    if (!supabaseUrl || !supabaseServiceKey) {
        logger.error("env_check", "MISSING_ENV_VARS", "Missing SUPABASE_URL or SUPABASE_SERVICE_ROLE_KEY", {
            httpStatus: 500
        });
        return new Response(JSON.stringify({
            error: "Missing Supabase environment variables",
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            headers: logger.responseHeaders(),
            status: 500
        });
    }

    if (!(await isServiceRoleAuthorized(req, supabaseUrl, supabaseServiceKey))) {
        logger.warn("authorize_caller", "UNAUTHORIZED_CALLER", "Rejected scanner-worker caller: service_role authorization required", {
            httpStatus: 401
        });
        return new Response(JSON.stringify({
            error: "Unauthorized: service_role authorization required",
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            headers: logger.responseHeaders(),
            status: 401
        });
    }

    let body: {
        chainDepth?: number;
        cycleId?: string;
        activeEngines?: string[];
        engineJobs?: EngineJobDescriptor[];
    } = {};
    try {
        if (req.method === "POST") {
            const raw = await req.text();
            if (raw.trim().length > 0) body = JSON.parse(raw);
        }
    } catch (parseErr) {
        logger.warn("parse_body", "INVALID_JSON_BODY", `Ignored malformed JSON body: ${sanitizeLogMessage(parseErr)}`, {
            httpStatus: 200
        });
    }

    const chainDepth = Number(body.chainDepth ?? 0) || 0;
    const requestedCycleId = typeof body.cycleId === "string" && body.cycleId.length > 0 ? body.cycleId : null;
    const supabase = createClient(supabaseUrl, supabaseServiceKey);
    const workerId = `worker_${crypto.randomUUID().slice(0, 8)}`;

    // Active-Engine-Driven Cloud Scanning: resolve which engines are genuinely selected by users
    const initialGroups = await resolveActiveEngineGroups(supabase);
    const requestedEngines: EngineId[] = Array.isArray(body.activeEngines) && body.activeEngines.length > 0
        ? body.activeEngines
            .map((e) => normalizeEngineId(e))
            .filter((v, idx, arr) => arr.indexOf(v) === idx)
        : initialGroups.activeEngines;
    const filteredEngines: EngineId[] = requestedEngines.filter((e) => initialGroups.activeEngines.includes(e));
    const activeEngines: EngineId[] = filteredEngines.length > 0
        ? filteredEngines
        : initialGroups.activeEngines;
    const engineJobs: EngineJobDescriptor[] = Array.isArray(body.engineJobs) && body.engineJobs.length > 0
        ? body.engineJobs
        : initialGroups.engineJobs;
    const runAtlas = activeEngines.includes("ATLAS");
    const runOrion = activeEngines.includes("ORION");
    const runTriton = activeEngines.includes("TRITON");
    const atlasJobRevision = engineJobs.find((j) => j.engine_id === "ATLAS")?.selection_revision
        ?? initialGroups.engineJobs.find((j) => j.engine_id === "ATLAS")?.selection_revision
        ?? 1;
    const orionJobRevision = engineJobs.find((j) => j.engine_id === "ORION")?.selection_revision
        ?? initialGroups.engineJobs.find((j) => j.engine_id === "ORION")?.selection_revision
        ?? initialGroups.maxOrionRevision
        ?? 1;
    const tritonJobRevision = engineJobs.find((j) => j.engine_id === "TRITON")?.selection_revision
        ?? initialGroups.engineJobs.find((j) => j.engine_id === "TRITON")?.selection_revision
        ?? initialGroups.maxTritonRevision
        ?? 1;

    const callInternal = async (
        fnName: string,
        opName: string,
        payload: Record<string, unknown>,
        ctxCycleId: string | null,
        ctxBatchId: string | null,
        ctxRetryCount: number,
        options?: { timeoutMs?: number; isAsyncHandoff?: boolean }
    ) => {
        try {
            const resp = await fetch(`${supabaseUrl}/functions/v1/${fnName}`, {
                method: "POST",
                headers: buildInternalServiceHeaders(supabaseServiceKey, logger.requestId),
                body: JSON.stringify(payload),
                signal: AbortSignal.timeout(options?.timeoutMs ?? 8000)
            });
            const text = await resp.text().catch(() => "");
            if (!resp.ok) {
                const entry = logger.error(
                    opName,
                    "INTERNAL_EDGE_HTTP_ERROR",
                    `${fnName} returned HTTP ${resp.status}: ${text.slice(0, 240)}`,
                    {
                        httpStatus: resp.status,
                        retryCount: ctxRetryCount,
                        details: { cycleId: ctxCycleId, batchId: ctxBatchId, targetFunction: fnName }
                    }
                );
                await persistExecutionLog(supabase, { cycleId: ctxCycleId, level: "ERROR", entry });
            }
        } catch (fetchErr: any) {
            const errName = String(fetchErr?.name ?? "");
            const errMsg = sanitizeLogMessage(fetchErr);
            const isTimeout = errName === "TimeoutError" || errName === "AbortError" || /timed out|aborted/i.test(errMsg);
            if (options?.isAsyncHandoff && isTimeout) {
                logger.info(opName, `${fnName} async handoff still running past client wait window`, {
                    httpStatus: 202,
                    retryCount: ctxRetryCount,
                    details: { cycleId: ctxCycleId, batchId: ctxBatchId, targetFunction: fnName }
                });
                return;
            }
            const entry = logger.error(
                opName,
                "INTERNAL_EDGE_FETCH_FAILED",
                `${fnName} request failed: ${errMsg}`,
                {
                    httpStatus: 502,
                    retryCount: ctxRetryCount,
                    details: { cycleId: ctxCycleId, batchId: ctxBatchId, targetFunction: fnName }
                }
            );
            await persistExecutionLog(supabase, { cycleId: ctxCycleId, level: "ERROR", entry });
        }
    };

    const backgroundTasks: Promise<unknown>[] = [];
    let batchesCompletedInInvocation = 0;
    let totalSymbolsProcessed = 0;
    let totalSuccessCount = 0;
    let totalFailCount = 0;
    let totalReusedHtfAll = 0;
    let totalHistoricalCacheHits = 0;
    let totalCooldownSkippedCount = 0;
    let totalGeminiCallsUsed = 0;
    let totalAiCacheHits = 0;
    let totalAiVetoedCount = 0;
    let totalSignalsInsertedCount = 0;
    let totalOutboxEnqueued = 0;

    let claimedBatchId: string | null = null;
    let lastBatchIndex: number | null = null;
    let cycleId: string | null = requestedCycleId;
    let batchRetryCount = 0;
    let successCount = 0;
    let failCount = 0;
    let lastError: string | null = null;
    let batchCompleted = false;
    let lastRemainingClaimable: number | null = null;

    try {
        while (
            batchesCompletedInInvocation < MAX_BATCHES_PER_INVOCATION &&
            (batchesCompletedInInvocation === 0 || (Date.now() - startedMs) < MULTI_BATCH_WALL_BUDGET_MS)
        ) {
            const batchStartedMs = Date.now();
            claimedBatchId = null;
            batchRetryCount = 0;
            successCount = 0;
            failCount = 0;
            lastError = null;
            batchCompleted = false;

            // 1. Atomically claim a QUEUED, due RETRY, or lease-expired batch via v2 3-arg RPC
            const { data: batches, error: claimErr } = await supabase.rpc("claim_scanner_batch", {
                p_worker_id: workerId,
                p_lease_seconds: BATCH_LEASE_SECONDS,
                p_cycle_id: requestedCycleId
            });

            if (claimErr) {
                throw new Error(`claim_scanner_batch RPC failed: ${claimErr.message}`);
            }

            const batch = Array.isArray(batches) && batches.length > 0 ? batches[0] : null;
            if (!batch) {
                if (batchesCompletedInInvocation === 0) {
                    logger.info("claim_batch", "No claimable batches found", {
                        httpStatus: 200,
                        details: { cycleId: requestedCycleId, chainDepth }
                    });
                    return new Response(JSON.stringify({
                        message: "No claimable batches found",
                        cycleId: requestedCycleId,
                        requestId: logger.requestId,
                        executionId: logger.executionId
                    }), {
                        headers: logger.responseHeaders(),
                        status: 200
                    });
                }
                lastRemainingClaimable = 0;
                break;
            }

            claimedBatchId = batch.batch_id;
            lastBatchIndex = Number(batch.batch_index ?? 0);
            cycleId = batch.cycle_id;
            batchRetryCount = Number(batch.retry_count ?? 0);
        const symbols: string[] = Array.isArray(batch.symbols) ? batch.symbols : [];
        const nowMs = Date.now();
        const nowIso = new Date(nowMs).toISOString();

        const expectedClosed = {
            "1h": expectedLatestClosedTimeMs("1h", nowMs),
            "4h": expectedLatestClosedTimeMs("4h", nowMs),
            "1d": expectedLatestClosedTimeMs("1d", nowMs)
        };

        // 2. Load batch context via single consolidated RPC (saves 3-4 PostgREST calls per batch), with graceful fallback
        const cooldownFloorMs = nowMs - COOLDOWN_MS;
        let symRows: any[] = [];
        let tfRows: any[] = [];
        let recentSignals: any[] = [];
        let activeSignalRows: any[] = [];

        const [ctxRpcRes, cachedHistoricalMap] = await Promise.all([
            supabase.rpc("load_scanner_batch_context", {
                p_cycle_id: cycleId,
                p_current_batch_id: claimedBatchId,
                p_symbols: symbols,
                p_expected_1h: expectedClosed["1h"],
                p_expected_4h: expectedClosed["4h"],
                p_expected_1d: expectedClosed["1d"],
                p_cooldown_floor_ms: cooldownFloorMs
            }),
            loadCachedHistoricalReports(supabase, symbols, nowMs, 1200)
        ]);

        if (!ctxRpcRes.error && ctxRpcRes.data && typeof ctxRpcRes.data === "object") {
            const payload = ctxRpcRes.data as any;
            symRows = Array.isArray(payload.sym_rows) ? payload.sym_rows : [];
            tfRows = Array.isArray(payload.tf_rows) ? payload.tf_rows : [];
            recentSignals = Array.isArray(payload.recent_signals) ? payload.recent_signals : [];
            activeSignalRows = Array.isArray(payload.active_signals) ? payload.active_signals : [];
            lastRemainingClaimable = Number.isFinite(Number(payload.remaining_claimable_batches))
                ? Number(payload.remaining_claimable_batches)
                : null;
        } else {
            lastRemainingClaimable = null;
            const symbolsWithBtc = symbols.includes("BTCUSDT") ? symbols : [...symbols, "BTCUSDT"];
            const tfFreshFilters = [
                `and(timeframe_code.eq.1h,closed_candle_time.eq.${expectedClosed["1h"]})`,
                `and(timeframe_code.eq.4h,closed_candle_time.eq.${expectedClosed["4h"]})`,
                `and(timeframe_code.eq.1d,closed_candle_time.eq.${expectedClosed["1d"]})`
            ];
            if (!symbols.includes("BTCUSDT")) {
                tfFreshFilters.push("and(symbol.eq.BTCUSDT,timeframe_code.eq.1h)");
            }
            const [symRes, tfRes, sigRes, activeRes] = await Promise.all([
                supabase.from("scanner_symbols").select("symbol, base_asset, quote_asset, quote_volume_24h, funding_rate, mark_price, unified_decision, unified_score").in("symbol", symbols),
                supabase.from("scanner_tf_state")
                    .select("symbol, timeframe_code, closed_candle_time, trend_bias, rsi14, payload_json")
                    .in("symbol", symbolsWithBtc)
                    .or(tfFreshFilters.join(",")),
                supabase.from("trading_signals")
                    .select("symbol, direction, entry_timeframe, candle_confirmation_time_ms")
                    .in("symbol", symbols)
                    .gte("candle_confirmation_time_ms", cooldownFloorMs),
                supabase.from("trading_signals")
                    .select("signal_id, symbol, direction, entry_timeframe, entry_price, entry_zone_low, entry_zone_high, stop_loss, tp1, tp2, tp3, candle_confirmation_time_ms, expires_at_ms, lifecycle_status, warning_reason, setup_fingerprint, decision_snapshot, last_monitored_at")
                    .in("symbol", symbols)
                    .in("lifecycle_status", ["ACTIVE", "WARNING", "TP1_HIT", "TP2_HIT"])
            ]);
            if (symRes.error) {
                logger.warn("load_scanner_symbols", "SYMBOL_READ_WARN", symRes.error.message, {
                    retryCount: batchRetryCount,
                    details: { cycleId, batchId: claimedBatchId }
                });
            }
            if (tfRes.error) {
                logger.warn("load_tf_cache", "TF_CACHE_READ_WARN", tfRes.error.message, {
                    retryCount: batchRetryCount,
                    details: { cycleId, batchId: claimedBatchId }
                });
            }
            if (sigRes.error) {
                throw new Error(`recent trading_signals read failed: ${sigRes.error.message}`);
            }
            if (activeRes.error) {
                logger.warn("load_active_signals", "ACTIVE_SIGNALS_READ_WARN", activeRes.error.message, {
                    retryCount: batchRetryCount,
                    details: { cycleId, batchId: claimedBatchId }
                });
            }
            symRows = symRes.data ?? [];
            tfRows = tfRes.data ?? [];
            recentSignals = sigRes.data ?? [];
            activeSignalRows = activeRes.data ?? [];
        }
        const historicalCacheHits = cachedHistoricalMap.size;

        const activeSignalMap = new Map<string, any>();
        for (const sig of (activeSignalRows ?? [])) {
            activeSignalMap.set(sig.symbol, sig);
        }
        const lifecycleNotificationEvents: Array<{ signalId: string; eventType: string }> = [];

        const symMetaMap = new Map<string, any>(
            (symRows ?? []).map((r: any) => [r.symbol, r])
        );
        const fundingMap = new Map<string, number | null>(
            (symRows ?? []).map((r: any) => [
                r.symbol,
                r.funding_rate !== null && r.funding_rate !== undefined ? Number(r.funding_rate) : null
            ])
        );

        const tfCacheBySymbol = new Map<string, Map<string, any>>();
        let btcContext: { trendBias: string; regime: string; rsi14: number } | null = null;
        for (const r of (tfRows ?? [])) {
            if (r.symbol === "BTCUSDT" && r.timeframe_code === "1h") {
                btcContext = {
                    trendBias: String(r.trend_bias ?? "NEUTRAL"),
                    regime: String(r.payload_json?.snapshot?.marketStructure ?? "UNKNOWN"),
                    rsi14: Number(r.rsi14 ?? 50)
                };
            }
            if (symbols.includes(r.symbol)) {
                if (!tfCacheBySymbol.has(r.symbol)) tfCacheBySymbol.set(r.symbol, new Map());
                tfCacheBySymbol.get(r.symbol)!.set(r.timeframe_code, r);
            }
        }

        const recentSignalMap = new Map<string, number>();
        for (const s of (recentSignals ?? [])) {
            const key = `${s.symbol}_${s.entry_timeframe}_${s.direction}`;
            const ts = Number(s.candle_confirmation_time_ms ?? 0);
            const prev = recentSignalMap.get(key) ?? 0;
            if (ts > prev) recentSignalMap.set(key, ts);
        }

        let totalReusedHtf = 0;
        let cooldownSkippedCount = 0;
        let geminiCallsUsed = 0;
        let aiCacheHits = 0;
        let aiVetoedCount = 0;
        const geminiConfig = getInstitutionalGeminiConfig();
        const aiCacheRepo = createSupabaseInstitutionalCacheRepo(supabase);
        const aiBudgetRepo = createSupabaseBudgetRepo(supabase);

        const tfUpserts: any[] = [];
        const waveUpserts: any[] = [];
        const waveEventUpserts: any[] = [];
        const aiReviewUpserts: any[] = [];
        const insertedSignalIds: string[] = [];
        const symbolUpdates: any[] = [];
        const analyzedBatch: Array<{ symbol: string; analysis: CloudAnalysisResult; reusedHtfCount: number; candles15m: MonitoringCandleBar[] }> = [];
        const orionSignalRows: Array<Record<string, unknown>> = [];
        let orionEvaluatedCount = 0;
        let orionConfirmedCount = 0;
        let orionDataPendingCount = 0;
        let orionErrorCount = 0;
        const tritonSignalRows: Array<Record<string, unknown>> = [];
        const tritonEligibleAnalyses: Array<{ symbol: string; analysis: any }> = [];
        let tritonEvaluatedCount = 0;
        let tritonConfirmedCount = 0;
        let tritonRejectedCount = 0;
        let tritonErrorCount = 0;

        // 3. Evaluate deterministic 4-TF quantitative pipeline in bounded concurrency pairs of 2
        for (let i = 0; i < symbols.length; i += 2) {
            if (Date.now() - batchStartedMs > 25_000 || Date.now() - startedMs > WORKER_SOFT_BUDGET_MS) {
                const remaining = symbols.slice(i);
                failCount += remaining.length;
                lastError = `Worker exceeded soft budget cleanly at index ${i}/${symbols.length}`;
                const budgetEntry = logger.warn("worker_soft_budget", "WORKER_SOFT_BUDGET_EXCEEDED", lastError, {
                    retryCount: batchRetryCount,
                    details: { cycleId, batchId: claimedBatchId, batchIndex: batch.batch_index, remaining }
                });
                await persistExecutionLog(supabase, { cycleId, level: "WARN", entry: budgetEntry });
                break;
            }

            const pair = symbols.slice(i, i + 2);
            const settled = await Promise.allSettled(
                pair.map((sym) =>
                    processSymbol(
                        sym,
                        fundingMap.get(sym) ?? null,
                        tfCacheBySymbol.get(sym) ?? new Map(),
                        nowMs,
                        expectedClosed,
                        cachedHistoricalMap.get(sym) ?? null,
                        runOrion
                    )
                )
            );

            for (let j = 0; j < pair.length; j++) {
                const sym = pair[j];
                const res = settled[j];
                if (res.status === "rejected") {
                    failCount++;
                    lastError = res.reason?.message ?? String(res.reason);
                    const meta = symMetaMap.get(sym);
                    symbolUpdates.push({
                        symbol: sym,
                        base_asset: meta?.base_asset ?? sym.replace(/USDT$/i, ""),
                        quote_asset: meta?.quote_asset ?? "USDT",
                        quote_volume_24h: Number(meta?.quote_volume_24h ?? 0),
                        funding_rate: Number(meta?.funding_rate ?? 0),
                        mark_price: Number(meta?.mark_price ?? 0),
                        overall_status: "FAILED",
                        last_error: lastError,
                        updated_at: nowIso
                    });
                    continue;
                }

                const { analysis, reusedHtfCount, candles15m, htfSources } = res.value;
                totalReusedHtf += reusedHtfCount;
                analyzedBatch.push({ symbol: sym, analysis, reusedHtfCount, candles15m });

                // Independent ORION execution (Active-Engine-Driven): reuses raw perpetual candles safely
                // Evaluates latest verified closed candle so 15m candle-close rule works reliably during cloud scans.
                if (runOrion) {
                    try {
                        const c1h = htfSources["1h"]?.kind === "candles" ? htfSources["1h"].candles : [];
                        const c4h = htfSources["4h"]?.kind === "candles" ? htfSources["4h"].candles : [];
                        const c1d = htfSources["1d"]?.kind === "candles" ? htfSources["1d"].candles : [];
                        const orionMeta = symMetaMap.get(sym);
                        const orionBundle = buildSharedOrionBundleFromBinanceCandles({
                            symbol: sym,
                            candles15m,
                            candles1h: c1h,
                            candles4h: c4h,
                            candles1d: c1d,
                            fundingRate: fundingMap.get(sym) ?? null,
                            quoteVolume24h: orionMeta ? Number(orionMeta.quote_volume_24h ?? 0) || null : null,
                            nowMs,
                            closedCandlesOnly: true
                        });
                        if (orionBundle) {
                            orionEvaluatedCount++;
                            const orionDecision = runOrionEngineEvaluation({
                                bundle: orionBundle,
                                userId: null,
                                isShadowMode: false
                            });
                            if (orionDecision.status === "DATA_PENDING") {
                                orionDataPendingCount++;
                            } else if (orionDecision.status === "CONFIRMED") {
                                orionConfirmedCount++;
                            }
                            const pubCheck = checkOrionProductionPublishEligibility(orionDecision);
                            if (pubCheck.eligible) {
                                orionSignalRows.push(
                                    mapOrionDecisionToTradingSignalRow({
                                        decision: orionDecision,
                                        selectionRevision: orionJobRevision,
                                        nowIso
                                    })
                                );
                            }
                        } else {
                            orionDataPendingCount++;
                        }
                    } catch (orionErr: any) {
                        orionErrorCount++;
                        logger.warn("orion_eval", "ORION_SYMBOL_EVAL_WARN", `${sym}: ${sanitizeLogMessage(orionErr)}`);
                    }
                }

                // Independent TRITON execution: exact Dec. 13 pre-HistoricalIntelligence 4-TF MTF engine
                if (runTriton) {
                    try {
                        tritonEvaluatedCount++;
                        const tritonMtf = runTritonDec13MtfEvaluation({
                            symbol: sym,
                            candles15m,
                            htfSources,
                            fundingRate: fundingMap.get(sym) ?? null,
                            nowMs,
                            btcContext
                        });
                        const tritonEligibility = checkTritonMtfPublishEligibility(tritonMtf);
                        if (tritonEligibility.eligible) {
                            tritonConfirmedCount++;
                            tritonEligibleAnalyses.push({ symbol: sym, analysis: tritonMtf });
                        } else if (!tritonMtf.allGatesPassed || tritonMtf.decision !== "NO_TRADE") {
                            tritonRejectedCount++;
                        }
                    } catch (tritonErr: any) {
                        tritonErrorCount++;
                        logger.warn("triton_eval", "TRITON_SYMBOL_EVAL_WARN", `${sym}: ${sanitizeLogMessage(tritonErr)}`);
                    }
                }
                successCount++;
            }
        }

        // 4. Refresh worker lease heartbeat only if deterministic phase ran long (lease is 120s)
        if (Date.now() - batchStartedMs > 18_000) {
            await supabase.rpc("heartbeat_scanner_batch", {
                p_batch_id: claimedBatchId,
                p_worker_id: workerId,
                p_lease_seconds: BATCH_LEASE_SECONDS
            });
        }

        // 5. Prioritize Institutional AI shortlist (1. High Accuracy candidates, 2. Reversals, 3. Late-entry risk, 4. Structure changes)
        const rankedCandidates = analyzedBatch
            .map((item) => ({
                ...item,
                shortlist: classifyAiReviewCandidate(item.analysis)
            }))
            .sort((a, b) => b.shortlist.priorityScore - a.shortlist.priorityScore);

        const aiReviewsBySymbol = new Map<string, InstitutionalAiReviewOutcome>();

        for (const item of rankedCandidates) {
            const { symbol: sym, analysis, shortlist } = item;
            if (!shortlist.shouldReview) continue;

            // Never risk lease expiry for optional AI calls if approaching soft budget
            const remainingBatchMs = AI_CALL_CUTOFF_MS - (Date.now() - batchStartedMs);
            const remainingWorkerMs = WORKER_SOFT_BUDGET_MS - (Date.now() - startedMs);
            const effectiveBatchCallsUsed = Math.min(remainingBatchMs, remainingWorkerMs) < 3500
                ? geminiConfig.maxCallsPerBatch
                : geminiCallsUsed;

            const review = await analyzeCandidateWithInstitutionalGemini({
                analysis,
                scanCycleId: cycleId ?? "unknown_cycle",
                batchCallsUsedSoFar: effectiveBatchCallsUsed,
                nowMs,
                btcContext,
                cacheRepo: aiCacheRepo,
                budgetRepo: aiBudgetRepo
            });

            if (review.consumedLiveBudgetCall) geminiCallsUsed++;
            if (review.cacheHit) aiCacheHits++;
            aiReviewsBySymbol.set(sym, review);

            aiReviewUpserts.push({
                symbol: sym,
                scan_cycle_id: cycleId ?? "unknown_cycle",
                candle_confirmation_time_ms: Math.round(Number(analysis.candleConfirmationTime ?? 0)),
                quantitative_decision: analysis.decision,
                quantitative_score: Math.round(Number(analysis.confluenceScore ?? 0)),
                quantitative_status: review.quantitativeStatus,
                gemini_decision: review.aiResult?.final_decision ?? "NONE",
                final_decision: review.decisionValidation.finalDecision,
                ai_display_status: review.decisionValidation.aiDisplayStatus,
                market_bias: review.summary.market_bias,
                trend_maturity: review.summary.trend_maturity,
                mtf_assessment_json: review.aiResult?.mtf_assessment ?? {},
                reversal_risk: review.summary.reversal_risk,
                entry_timing: review.summary.entry_timing,
                primary_scenario_json: review.aiResult?.primary_scenario ?? {},
                alternative_scenario_json: review.aiResult?.alternative_scenario ?? {},
                counter_argument_json: review.aiResult?.counter_argument ?? {},
                reason_codes: review.summary.reason_codes,
                explanation: review.summary.reasoning ?? "",
                model_name: review.modelUsed,
                prompt_version: review.summary.prompt_version,
                feature_hash: review.featureHash,
                prompt_tokens: review.promptTokens,
                output_tokens: review.outputTokens,
                cache_hit: review.cacheHit,
                ai_execution_status: review.aiExecutionStatus,
                analysis_payload_json: review.summary,
                updated_at: nowIso
            });
        }

        // 5b. TRITON Dec. 13 Institutional Gemini AI review & Elliott Wave persistence (reusing shared review cache/budget)
        if (runTriton && tritonEligibleAnalyses.length > 0) {
            const tritonWaveSymbolsQueued = new Set<string>();
            for (const item of tritonEligibleAnalyses) {
                const { symbol: sym, analysis: tritonMtf } = item;
                let review: InstitutionalAiReviewOutcome | null = aiReviewsBySymbol.get(sym) ?? null;
                try {
                    if (!review) {
                        const remainingBatchMs = AI_CALL_CUTOFF_MS - (Date.now() - batchStartedMs);
                        const remainingWorkerMs = WORKER_SOFT_BUDGET_MS - (Date.now() - startedMs);
                        const effectiveBatchCallsUsed = Math.min(remainingBatchMs, remainingWorkerMs) < 3500
                            ? geminiConfig.maxCallsPerBatch
                            : geminiCallsUsed;
                        review = await analyzeCandidateWithInstitutionalGemini({
                            analysis: tritonMtf,
                            scanCycleId: cycleId ?? "unknown_cycle",
                            batchCallsUsedSoFar: effectiveBatchCallsUsed,
                            nowMs,
                            btcContext,
                            cacheRepo: aiCacheRepo,
                            budgetRepo: aiBudgetRepo
                        });
                        if (review.consumedLiveBudgetCall) geminiCallsUsed++;
                        if (review.cacheHit) aiCacheHits++;
                        aiReviewsBySymbol.set(sym, review);
                        aiReviewUpserts.push({
                            symbol: sym,
                            scan_cycle_id: cycleId ?? "unknown_cycle",
                            candle_confirmation_time_ms: Math.round(Number(tritonMtf.candleConfirmationTime ?? 0)),
                            quantitative_decision: tritonMtf.decision,
                            quantitative_score: Math.round(Number(tritonMtf.confluenceScore ?? 0)),
                            quantitative_status: review.quantitativeStatus,
                            gemini_decision: review.aiResult?.final_decision ?? "NONE",
                            final_decision: review.decisionValidation.finalDecision,
                            ai_display_status: review.decisionValidation.aiDisplayStatus,
                            market_bias: review.summary.market_bias,
                            trend_maturity: review.summary.trend_maturity,
                            mtf_assessment_json: review.aiResult?.mtf_assessment ?? {},
                            reversal_risk: review.summary.reversal_risk,
                            entry_timing: review.summary.entry_timing,
                            primary_scenario_json: review.aiResult?.primary_scenario ?? {},
                            alternative_scenario_json: review.aiResult?.alternative_scenario ?? {},
                            counter_argument_json: review.aiResult?.counter_argument ?? {},
                            reason_codes: review.summary.reason_codes,
                            explanation: review.summary.reasoning ?? "",
                            model_name: review.modelUsed,
                            prompt_version: review.summary.prompt_version,
                            feature_hash: review.featureHash,
                            prompt_tokens: review.promptTokens,
                            output_tokens: review.outputTokens,
                            cache_hit: review.cacheHit,
                            ai_execution_status: review.aiExecutionStatus,
                            analysis_payload_json: review.summary,
                            updated_at: nowIso
                        });
                    }
                } catch (tritonAiErr) {
                    logger.warn("triton_ai_review", "TRITON_AI_REVIEW_WARN", `${sym}: ${sanitizeLogMessage(tritonAiErr)}`, {
                        details: { cycleId, batchId: claimedBatchId, symbol: sym }
                    });
                }

                const aiRanCleanly = review !== null &&
                    (review.aiExecutionStatus === "GEMINI_COMPLETED" || review.aiExecutionStatus === "CACHE_HIT");
                if (aiRanCleanly && review!.decisionValidation.finalDecision !== "TRADE") {
                    aiVetoedCount++;
                    tritonRejectedCount++;
                    continue;
                }

                let elliottAiInsight: CloudElliottWaveAiInsight | null = null;
                try {
                    elliottAiInsight = deriveElliottInsightFromInstitutional(tritonMtf, review, nowMs);
                } catch (insightErr) {
                    logger.warn("triton_elliott_insight", "TRITON_ELLIOTT_INSIGHT_WARN", `${sym}: ${sanitizeLogMessage(insightErr)}`);
                }

                try {
                    tritonSignalRows.push(
                        mapTritonMtfResultToTradingSignalRow({
                            analysis: tritonMtf,
                            selectionRevision: tritonJobRevision,
                            nowIso,
                            exchange: "BINANCE",
                            aiDisplayStatus: review?.decisionValidation.aiDisplayStatus ?? "AI NOT REVIEWED",
                            aiFinalDecision: review?.decisionValidation.finalDecision ?? "TRADE",
                            elliottAiInsight: elliottAiInsight as unknown as Record<string, unknown> | null,
                            btcContext
                        })
                    );
                } catch (mapErr) {
                    tritonErrorCount++;
                    logger.warn("triton_signal_map", "TRITON_SIGNAL_MAP_WARN", `${sym}: ${sanitizeLogMessage(mapErr)}`);
                    continue;
                }

                if (!tritonWaveSymbolsQueued.has(sym)) {
                    try {
                        const tritonWaves = buildTritonElliottUpserts(tritonMtf, nowIso);
                        if (tritonWaves.waveRow) {
                            waveUpserts.push(tritonWaves.waveRow);
                            tritonWaveSymbolsQueued.add(sym);
                        }
                        if (tritonWaves.waveEvents.length > 0) {
                            waveEventUpserts.push(...tritonWaves.waveEvents);
                        }
                    } catch (waveBuildErr) {
                        logger.warn("triton_elliott_upsert", "TRITON_ELLIOTT_UPSERT_BUILD_WARN", `${sym}: ${sanitizeLogMessage(waveBuildErr)}`);
                    }
                }
            }
        }

        // 6. Prepare DB updates & persist confirmed signals gated by InstitutionalDecisionValidator
        for (const item of analyzedBatch) {
            const { symbol: sym, analysis, reusedHtfCount, candles15m } = item;
            const review = aiReviewsBySymbol.get(sym) ?? null;

            for (const [tf, payload] of Object.entries(analysis.tfCachePayloads)) {
                if (tf !== "1h" && tf !== "4h" && tf !== "1d") continue;
                const snap = payload.snapshot;
                const prevRow = tfCacheBySymbol.get(sym)?.get(tf);
                const prevClosed = prevRow ? Number(prevRow.closed_candle_time) : 0;
                if (prevRow && prevClosed === snap.closedAtMillis && isValidCachedPayload(prevRow.payload_json)) {
                    continue;
                }
                tfUpserts.push({
                    symbol: sym,
                    timeframe_code: tf,
                    closed_candle_time: snap.closedAtMillis,
                    trend_bias: snap.trendBias,
                    market_structure: snap.marketStructure,
                    rsi14: snap.rsi14,
                    macd_hist: snap.macdHist,
                    atr14: snap.atr14,
                    adx14: snap.adx14,
                    bb_width_pct: snap.bbWidthPct,
                    payload_json: payload,
                    updated_at: nowIso
                });
            }

            const dataValid = analysis.gates[0]?.passed === true;
            const symStatus = !dataValid ? "STALE" : reusedHtfCount > 0 ? "REUSED" : "FRESH";

            // Determine effective operational decision cleanly while keeping quantitative status separate from AI status
            const aiRanCleanly = review !== null &&
                (review.aiExecutionStatus === "GEMINI_COMPLETED" || review.aiExecutionStatus === "CACHE_HIT");
            const effectiveDecision =
                analysis.allGatesPassed && analysis.decision !== "NO_TRADE"
                    ? (aiRanCleanly
                        ? (review!.decisionValidation.finalDecision === "TRADE" ? analysis.decision : "NO_TRADE")
                        : analysis.decision)
                    : "NO_TRADE";

            const meta = symMetaMap.get(sym);
            symbolUpdates.push({
                symbol: sym,
                base_asset: meta?.base_asset ?? sym.replace(/USDT$/i, ""),
                quote_asset: meta?.quote_asset ?? "USDT",
                quote_volume_24h: Number(meta?.quote_volume_24h ?? 0),
                funding_rate: Number(meta?.funding_rate ?? 0),
                mark_price: Number(meta?.mark_price ?? 0),
                last_15m_closed_at: analysis.tfSnapshots["15m"]?.closedAtMillis ?? null,
                last_1h_closed_at: analysis.tfSnapshots["1h"]?.closedAtMillis ?? null,
                last_4h_closed_at: analysis.tfSnapshots["4h"]?.closedAtMillis ?? null,
                last_1d_closed_at: analysis.tfSnapshots["1d"]?.closedAtMillis ?? null,
                overall_status: symStatus,
                unified_decision: effectiveDecision,
                unified_score: analysis.confluenceScore,
                last_scanned_at: nowIso,
                last_error: dataValid ? null : (analysis.rejectionReasons[0] ?? null),
                updated_at: nowIso
            });

            const primaryWave = analysis.elliottWave?.primaryCount ?? null;
            const persistAllElliott = (Deno.env.get("PERSIST_ALL_ELLIOTT_ANALYSES") ?? "false").trim().toLowerCase() === "true";
            const revState = analysis.elliottWave?.reversalSignal.state;
            if (analysis.elliottWave && primaryWave && (persistAllElliott || analysis.decision !== "NO_TRADE" || revState === "CONFIRMED")) {
                waveUpserts.push({
                    symbol: sym,
                    timeframe_code: analysis.timeframe,
                    direction: primaryWave.direction,
                    pattern_type: primaryWave.patternType,
                    current_wave: primaryWave.currentWaveLabel,
                    degree: primaryWave.degree,
                    validity_state: analysis.elliottWave.validityState,
                    wave_score: primaryWave.waveScore,
                    invalidation_level: primaryWave.invalidationLevel,
                    mtf_alignment: analysis.elliottWave.mtfAlignment.nestingSummary,
                    reversal_state: analysis.elliottWave.reversalSignal.state,
                    primary_count_json: {
                        id: primaryWave.id,
                        summary: primaryWave.summary,
                        fib_extensions: primaryWave.fibExtensions.slice(0, 4),
                        rule_checks: primaryWave.ruleChecks
                    },
                    alternatives_json: analysis.elliottWave.alternativeCounts.slice(0, 2).map((alt) => ({
                        id: alt.id,
                        pattern: alt.patternType,
                        direction: alt.direction,
                        current_wave: alt.currentWaveLabel,
                        wave_score: alt.waveScore,
                        invalidation_level: alt.invalidationLevel
                    })),
                    signal_impact_json: analysis.elliottWave.signalImpact,
                    closed_candle_time_ms: analysis.candleConfirmationTime,
                    updated_at: nowIso
                });

                if (revState === "CONFIRMED" || revState === "POTENTIAL") {
                    waveEventUpserts.push({
                        symbol: sym,
                        timeframe_code: analysis.timeframe,
                        event_type: revState === "CONFIRMED" ? "REVERSAL_CONFIRMED" : "REVERSAL_POTENTIAL",
                        new_count_id: primaryWave.id,
                        wave_label: primaryWave.currentWaveLabel,
                        trigger_price: analysis.elliottWave.reversalSignal.confirmationTriggerPrice ?? analysis.entryPrice,
                        reason: analysis.elliottWave.reversalSignal.reason,
                        closed_candle_time_ms: analysis.candleConfirmationTime
                    });
                }
                if (primaryWave.isAutoInvalidated || analysis.elliottWave.validityState === "INVALID") {
                    waveEventUpserts.push({
                        symbol: sym,
                        timeframe_code: analysis.timeframe,
                        event_type: "INVALIDATED",
                        previous_count_id: primaryWave.id,
                        wave_label: primaryWave.currentWaveLabel,
                        trigger_price: primaryWave.invalidationLevel,
                        reason: primaryWave.invalidationReason,
                        closed_candle_time_ms: analysis.candleConfirmationTime
                    });
                }
            }

            // 6. Signal Lifecycle Management: Canonical Signal Lock, Confirmed Reversal Superseding & Active Monitoring
            const existingActive = activeSignalMap.get(sym);
            let supersededActiveThisCycle = false;
            const isConfirmedReversalCandidate = Boolean(analysis.trendReversal?.confirmedReversal) ||
                analysis.adaptiveReport?.lifecycleReport?.reversalState === "CONFIRMED_STRUCTURAL_REVERSAL" ||
                analysis.adaptiveReport?.selectedStrategy === "BULLISH_REVERSAL" ||
                analysis.adaptiveReport?.selectedStrategy === "BEARISH_REVERSAL";

            if (existingActive) {
                const isLong = isLongSignalDirection(existingActive.direction);
                const activeDirNormalized = isLong ? "CONFIRMED_LONG" : "CONFIRMED_SHORT";
                const candidateDirForTransition = (analysis.allGatesPassed && analysis.decision !== "NO_TRADE")
                    ? analysis.decision
                    : "NO_TRADE";
                const transition = resolveCandidateTransition({
                    activeSignalId: existingActive.signal_id,
                    activeDirection: activeDirNormalized,
                    activeVersion: 1,
                    activeCooldownRemainingMs: 0,
                    candidateDirection: candidateDirForTransition,
                    isConfirmedStructuralReversal: isConfirmedReversalCandidate
                });

                const snap15m = analysis.tfSnapshots["15m"];
                const opposingDiv = snap15m
                    ? (isLong
                        ? (snap15m.macdHist < 0 && snap15m.rsi14 > 68)
                        : (snap15m.macdHist > 0 && snap15m.rsi14 < 32))
                    : false;

                const momExhausted = snap15m
                    ? (isLong ? snap15m.rsi14 < 38 : snap15m.rsi14 > 62)
                    : false;

                const obstacleWallAhead = analysis.adaptiveReport?.obstacleAssessment?.category === "STRONG_OBSTACLE" &&
                    analysis.adaptiveReport.obstacleAssessment.decision === "REJECT";

                // Only hard-invalidate for opposing structure when a genuine confirmed reversal supersedes the signal
                const structBreakOpposite = transition.supersedeActiveSignal;

                const confirmTsMs = Number(existingActive.candle_confirmation_time_ms ?? 0);
                const lastMonTsMs = existingActive.last_monitored_at ? Date.parse(String(existingActive.last_monitored_at)) : 0;
                const checkFloorMs = Math.max(
                    Number.isFinite(confirmTsMs) ? confirmTsMs : 0,
                    Number.isFinite(lastMonTsMs) ? lastMonTsMs - 60_000 : 0
                );
                const recentClosedBars = (candles15m ?? []).filter(
                    (c) => c.closeTime <= nowMs - 5_000 && c.closeTime > checkFloorMs
                );

                const monResult = evaluateActiveSignalMonitoring({
                    signalId: existingActive.signal_id,
                    symbol: sym,
                    direction: existingActive.direction,
                    currentStatus: existingActive.lifecycle_status as SignalLifecycleState,
                    entryPrice: Number(existingActive.entry_price),
                    entryZoneLow: existingActive.entry_zone_low !== null ? Number(existingActive.entry_zone_low) : null,
                    entryZoneHigh: existingActive.entry_zone_high !== null ? Number(existingActive.entry_zone_high) : null,
                    stopLoss: Number(existingActive.stop_loss),
                    tp1: Number(existingActive.tp1),
                    tp2: Number(existingActive.tp2),
                    tp3: Number(existingActive.tp3),
                    expiresAtMs: Number(existingActive.expires_at_ms),
                    invalidationPrice: null,
                    decisionSnapshot: existingActive.decision_snapshot,
                    markPrice: analysis.entryPrice,
                    recentClosedCandles: recentClosedBars.length > 0 ? recentClosedBars : null,
                    nowMs,
                    isDataUnavailable: !dataValid,
                    opposingDivergenceDetected: opposingDiv,
                    momentumExhausted: momExhausted,
                    structuralBreakOpposite: structBreakOpposite,
                    structuralObstacleWallAhead: obstacleWallAhead,
                    hardInvalidationReason: transition.supersedeActiveSignal
                        ? `Superseded by confirmed ${analysis.decision} structural reversal`
                        : null
                });

                if (monResult.hasStatusChanged) {
                    const { error: updErr } = await supabase.rpc("update_monitored_signal_lifecycle", {
                        p_signal_id: existingActive.signal_id,
                        p_new_status: monResult.nextStatus,
                        p_warning_reason: monResult.warningReason,
                        p_terminal_reason: monResult.terminalReason,
                        p_monitoring_status: monResult.monitoringStatus,
                        p_mark_price: analysis.entryPrice,
                        p_event_type: monResult.eventType
                    });
                    if (updErr) {
                        logger.warn("monitor_signal_update", "RPC_MONITOR_UPDATE_WARN", updErr.message, {
                            retryCount: batchRetryCount,
                            details: { cycleId, batchId: claimedBatchId, signalId: existingActive.signal_id }
                        });
                    }
                    if (monResult.eventType) {
                        lifecycleNotificationEvents.push({
                            signalId: existingActive.signal_id,
                            eventType: monResult.eventType
                        });
                    }
                } else {
                    await supabase.from("trading_signals").update({
                        last_monitored_at: nowIso,
                        monitoring_status: monResult.monitoringStatus
                    }).eq("signal_id", existingActive.signal_id);
                }

                // Allow immediate replacement ONLY when a confirmed opposing reversal superseded the prior active signal
                if (transition.supersedeActiveSignal && monResult.nextStatus === SignalLifecycleState.INVALIDATED) {
                    supersededActiveThisCycle = true;
                    activeSignalMap.delete(sym);
                } else {
                    // Protected by Canonical Signal Lock (including during valid pullbacks): do not overwrite active signal
                    continue;
                }
            }

            // Persist NEW confirmed signals ONLY if no active signal remains (or was superseded by confirmed reversal), all checks pass, and not blocked by cooldown
            if (analysis.allGatesPassed && analysis.decision !== "NO_TRADE") {
                if (aiRanCleanly && review && review.decisionValidation.finalDecision !== "TRADE") {
                    aiVetoedCount++;
                    continue; // WAIT / REJECT / INSUFFICIENT_DATA must not persist as trade signal or send trade notification
                }

                const cooldownKey = `${sym}_${analysis.timeframe}_${analysis.decision}`;
                const lastConfirmMs = recentSignalMap.get(cooldownKey) ?? 0;
                const cooldownRemainingMs = lastConfirmMs > 0
                    ? Math.max(0, COOLDOWN_MS - (analysis.candleConfirmationTime - lastConfirmMs))
                    : 0;
                const transition = resolveCandidateTransition({
                    activeSignalId: null,
                    activeDirection: null,
                    activeVersion: 1,
                    activeCooldownRemainingMs: cooldownRemainingMs,
                    candidateDirection: analysis.decision,
                    isConfirmedStructuralReversal: isConfirmedReversalCandidate || supersededActiveThisCycle
                });

                if (transition.lifecycleDecision !== "CONFIRMED" && !transition.bypassCooldown) {
                    cooldownSkippedCount++;
                    continue;
                }

                const elliottAiInsight = deriveElliottInsightFromInstitutional(analysis, review, nowMs);
                const aiDisplayStatus = review?.decisionValidation.aiDisplayStatus ?? "AI NOT REVIEWED";
                const aiFinalDecision = review?.decisionValidation.finalDecision ?? null;
                const dedupeKey = `${sym}_${analysis.timeframe}_${analysis.decision}_${analysis.candleConfirmationTime}`;

                const setupFingerprint = buildSetupFingerprint({
                    exchange: "BINANCE_FUTURES",
                    symbol: sym,
                    entryTimeframe: analysis.timeframe,
                    direction: analysis.decision,
                    strategyId: analysis.adaptiveReport?.selectedStrategy ?? "A",
                    confirmationCandleTimeMs: analysis.candleConfirmationTime,
                    structuralSetupId: analysis.signalReason?.slice(0, 32) ?? "STD"
                });

                const decisionSnapshot: CanonicalDecisionSnapshot = {
                    symbol: sym,
                    direction: analysis.decision,
                    entryTimeframe: analysis.timeframe,
                    strategyId: analysis.adaptiveReport?.selectedStrategy ?? "A",
                    strategyLabel: analysis.adaptiveReport?.selectedStrategyLabel ?? "Trend Following",
                    entryPrice: analysis.entryPrice,
                    entryZoneLow: analysis.entryZoneLow,
                    entryZoneHigh: analysis.entryZoneHigh,
                    stopLoss: analysis.stopLoss,
                    tp1: analysis.tp1,
                    tp2: analysis.tp2,
                    tp3: analysis.tp3,
                    netRrTp1: analysis.netRrTp1 ?? 1.8,
                    netRrTp2: analysis.netRrTp2 ?? 2.5,
                    regime: analysis.regime,
                    lifecycleStage: analysis.adaptiveReport?.lifecycleReport?.stage ?? "EARLY_CONFIRMED",
                    mtfMode: analysis.adaptiveReport?.mtfAssessment?.mode ?? "CONVERGENT",
                    mtfAlignmentScore: analysis.adaptiveReport?.mtfAssessment?.alignmentScore ?? 85,
                    entryQualityScore: analysis.institutionalContext?.smartEntryTiming?.entryQualityScore ?? 85,
                    obstacleWallStrength: analysis.adaptiveReport?.obstacleAssessment?.wallStrengthScore ?? 0,
                    initialConfluenceScore: analysis.confluenceScore,
                    candleConfirmationTimeMs: analysis.candleConfirmationTime,
                    createdAtMs: nowMs
                };

                const { data: insertedRows, error: sigErr } = !runAtlas
                    ? { data: [], error: null }
                    : await supabase
                    .from("trading_signals")
                    .upsert({
                        symbol: sym,
                        direction: analysis.decision,
                        entry_timeframe: analysis.timeframe,
                        entry_price: analysis.entryPrice,
                        entry_zone_low: analysis.entryZoneLow,
                        entry_zone_high: analysis.entryZoneHigh,
                        stop_loss: analysis.stopLoss,
                        tp1: analysis.tp1,
                        tp2: analysis.tp2,
                        tp3: analysis.tp3,
                        net_rr_tp1: analysis.netRrTp1,
                        net_rr_tp2: analysis.netRrTp2,
                        confidence_score: analysis.confluenceScore,
                        signal_quality: analysis.signalQuality,
                        regime: analysis.regime,
                        engine_id: ATLAS_ENGINE_ID,
                        engine_version: ATLAS_ENGINE_VERSION,
                        configuration_version: ATLAS_CONFIG_VERSION,
                        selection_revision: atlasJobRevision,
                        signal_reason: analysis.signalReason,
                        invalidation_condition: analysis.invalidationCondition,
                        score_summary: analysis.scoreSummary,
                        timeframe_summary: {
                            summary: analysis.timeframeSummary,
                            snapshots: analysis.tfSnapshots,
                            adaptive: analysis.institutionalContext?.adaptiveIntelligence ?? null,
                            historicalEvidenceImpact: analysis.historicalEvidenceImpact ?? null
                        },
                        elliott_wave_summary: analysis.elliottWaveSummary ?? null,
                        elliott_ai_insight: elliottAiInsight,
                        institutional_ai_summary: review?.summary ?? null,
                        ai_decision_status: aiDisplayStatus,
                        ai_final_decision: aiFinalDecision,
                        candle_confirmation_time_ms: analysis.candleConfirmationTime,
                        expires_at_ms: analysis.candleConfirmationTime + 6 * 60 * 60 * 1000,
                        lifecycle_status: SignalLifecycleState.ACTIVE,
                        setup_fingerprint: setupFingerprint,
                        decision_snapshot: decisionSnapshot,
                        last_monitored_at: nowIso,
                        monitoring_status: "MONITORING_HEALTHY",
                        dedupe_key: dedupeKey
                    }, { onConflict: "dedupe_key", ignoreDuplicates: true })
                    .select("signal_id");

                if (sigErr) {
                    lastError = `trading_signals upsert error (${sym}): ${sigErr.message}`;
                } else if (Array.isArray(insertedRows)) {
                    for (const row of insertedRows) {
                        if (row?.signal_id) insertedSignalIds.push(row.signal_id);
                    }
                    recentSignalMap.set(cooldownKey, analysis.candleConfirmationTime);
                }
            }
        }

        // Stale-worker guard & publish for independent ORION production decisions
        let orionPublishedCount = 0;
        if (runOrion) {
            if (orionSignalRows.length > 0) {
                const latestGroups = await resolveActiveEngineGroups(supabase);
                if (!latestGroups.hasOrionUsers || orionJobRevision < latestGroups.minOrionRevision) {
                    const entry = logger.warn("orion_stale_publish", "ORION_STALE_WORKER_REJECTED",
                        `Rejected ${orionSignalRows.length} stale ORION signal(s): jobRev=${orionJobRevision}, minOrionRev=${latestGroups.minOrionRevision}, activeOrionUsers=${latestGroups.orionCount}`);
                    await persistExecutionLog(supabase, { cycleId, level: "WARN", entry });
                } else {
                    for (const row of orionSignalRows) {
                        const { data: orionInserted, error: orionPubErr } = await supabase
                            .from("trading_signals")
                            .upsert(row, { onConflict: "dedupe_key", ignoreDuplicates: true })
                            .select("signal_id");
                        if (orionPubErr) {
                            const entry = logger.warn("orion_publish", "ORION_SIGNAL_UPSERT_WARN", orionPubErr.message);
                            await persistExecutionLog(supabase, { cycleId, level: "WARN", entry });
                        } else if (Array.isArray(orionInserted)) {
                            for (const r of orionInserted) {
                                if (r?.signal_id) {
                                    insertedSignalIds.push(r.signal_id);
                                    orionPublishedCount++;
                                }
                            }
                        }
                    }
                }
            }
            const orionSummaryEntry = logger.info(
                "orion_batch_summary",
                `ORION batch: eval=${orionEvaluatedCount}, confirmed=${orionConfirmedCount}, published=${orionPublishedCount}, dataPending=${orionDataPendingCount}, errors=${orionErrorCount}`,
                {
                    details: {
                        cycleId,
                        batchId: claimedBatchId,
                        orionJobRevision,
                        orionEvaluatedCount,
                        orionConfirmedCount,
                        orionPublishedCount,
                        orionDataPendingCount,
                        orionErrorCount
                    }
                }
            );
            await persistExecutionLog(supabase, { cycleId, level: "INFO", entry: orionSummaryEntry });
        }

        // Stale-worker guard & publish for independent TRITON production decisions
        let tritonPublishedCount = 0;
        if (runTriton) {
            if (tritonSignalRows.length > 0) {
                const latestGroups = await resolveActiveEngineGroups(supabase);
                if (!latestGroups.hasTritonUsers || tritonJobRevision < latestGroups.minTritonRevision) {
                    const entry = logger.warn("triton_stale_publish", "TRITON_STALE_WORKER_REJECTED",
                        `Rejected ${tritonSignalRows.length} stale TRITON signal(s): jobRev=${tritonJobRevision}, minTritonRev=${latestGroups.minTritonRevision}, activeTritonUsers=${latestGroups.tritonCount}`);
                    await persistExecutionLog(supabase, { cycleId, level: "WARN", entry });
                } else {
                    for (const row of tritonSignalRows) {
                        const { data: tritonInserted, error: tritonPubErr } = await supabase
                            .from("trading_signals")
                            .upsert(row, { onConflict: "dedupe_key", ignoreDuplicates: true })
                            .select("signal_id");
                        if (tritonPubErr) {
                            tritonErrorCount++;
                            lastError = `TRITON signal upsert failed (${String(row.symbol ?? "unknown")}): ${tritonPubErr.message}`;
                            const entry = logger.error("triton_publish", "TRITON_SIGNAL_UPSERT_FAILED", lastError, {
                                httpStatus: 500,
                                details: {
                                    cycleId,
                                    batchId: claimedBatchId,
                                    symbol: row.symbol ?? null,
                                    engine_id: row.engine_id ?? "TRITON",
                                    pgCode: (tritonPubErr as any)?.code ?? null
                                }
                            });
                            await persistExecutionLog(supabase, { cycleId, level: "ERROR", entry });
                        } else if (Array.isArray(tritonInserted)) {
                            for (const r of tritonInserted) {
                                if (r?.signal_id) {
                                    insertedSignalIds.push(r.signal_id);
                                    tritonPublishedCount++;
                                }
                            }
                        }
                    }
                }
            }
            const tritonSummaryEntry = logger.info(
                "triton_batch_summary",
                `TRITON batch: eval=${tritonEvaluatedCount}, confirmed=${tritonConfirmedCount}, published=${tritonPublishedCount}, rejected=${tritonRejectedCount}, errors=${tritonErrorCount}`,
                {
                    details: {
                        cycleId,
                        batchId: claimedBatchId,
                        tritonJobRevision,
                        tritonEvaluatedCount,
                        tritonConfirmedCount,
                        tritonPublishedCount,
                        tritonRejectedCount,
                        tritonErrorCount
                    }
                }
            );
            await persistExecutionLog(supabase, { cycleId, level: "INFO", entry: tritonSummaryEntry });
        }

        // 7. Persist symbol statuses in a single bulk upsert, plus HTF cache payloads, Elliott Wave telemetry, and Institutional AI reviews
        if (symbolUpdates.length > 0) {
            const { error: symUpdErr } = await supabase
                .from("scanner_symbols")
                .upsert(symbolUpdates, { onConflict: "symbol" });
            if (symUpdErr) {
                logger.warn("update_scanner_symbol", "SYMBOL_UPDATE_WARN", symUpdErr.message, {
                    retryCount: batchRetryCount,
                    details: { cycleId, batchId: claimedBatchId, count: symbolUpdates.length }
                });
            }
        }

        if (tfUpserts.length > 0) {
            const { error: tfUpErr } = await supabase
                .from("scanner_tf_state")
                .upsert(tfUpserts, { onConflict: "symbol,timeframe_code" });
            if (tfUpErr) {
                lastError = `scanner_tf_state upsert warning: ${tfUpErr.message}`;
                logger.warn("upsert_tf_state", "TF_STATE_UPSERT_WARN", tfUpErr.message, {
                    retryCount: batchRetryCount,
                    details: { cycleId, batchId: claimedBatchId }
                });
            }
        }

        if (waveUpserts.length > 0) {
            const dedupedWaveUpserts = Array.from(
                new Map(waveUpserts.map((r) => [`${r.symbol}|${r.timeframe_code}|${r.closed_candle_time_ms}`, r])).values()
            );
            const { error: waveErr } = await supabase
                .from("elliott_wave_analyses")
                .upsert(dedupedWaveUpserts, { onConflict: "symbol,timeframe_code,closed_candle_time_ms" });
            if (waveErr) {
                logger.warn("upsert_elliott_wave", "ELLIOTT_UPSERT_WARN", waveErr.message, {
                    retryCount: batchRetryCount,
                    details: { cycleId, batchId: claimedBatchId }
                });
            }
        }

        if (waveEventUpserts.length > 0) {
            const dedupedWaveEventUpserts = Array.from(
                new Map(waveEventUpserts.map((r) => [`${r.symbol}|${r.timeframe_code}|${r.event_type}|${r.closed_candle_time_ms}`, r])).values()
            );
            const { error: waveEvtErr } = await supabase
                .from("elliott_wave_events")
                .upsert(dedupedWaveEventUpserts, { onConflict: "symbol,timeframe_code,event_type,closed_candle_time_ms", ignoreDuplicates: true });
            if (waveEvtErr) {
                logger.warn("upsert_elliott_events", "ELLIOTT_EVENT_UPSERT_WARN", waveEvtErr.message, {
                    retryCount: batchRetryCount,
                    details: { cycleId, batchId: claimedBatchId }
                });
            }
        }

        if (aiReviewUpserts.length > 0) {
            const dedupedAiReviewUpserts = Array.from(
                new Map(aiReviewUpserts.map((r) => [`${r.symbol}|${r.candle_confirmation_time_ms}|${r.prompt_version}`, r])).values()
            );
            const { error: aiRevErr } = await supabase
                .from("institutional_ai_reviews")
                .upsert(dedupedAiReviewUpserts, { onConflict: "symbol,candle_confirmation_time_ms,prompt_version" });
            if (aiRevErr) {
                logger.warn("upsert_ai_reviews", "AI_REVIEW_UPSERT_WARN", aiRevErr.message, {
                    retryCount: batchRetryCount,
                    details: { cycleId, batchId: claimedBatchId }
                });
            }
        }

        const entrySetupInserts: any[] = [];
        for (const item of analyzedBatch) {
            const { symbol: sym, analysis } = item;
            const review = aiReviewsBySymbol.get(sym) ?? null;
            const mtfAssess = analysis.adaptiveReport?.mtfAssessment;
            const mtfAlignedForWait =
                !mtfAssess?.blocksSignal &&
                mtfAssess?.mode !== "CONFLICTING" &&
                (analysis.gates[0]?.passed === true);
            const candidateDir = analysis.adaptiveReport?.candidateDirection;
            const isShortDir = candidateDir === "CONFIRMED_SHORT";
            const h1Bias = String(analysis.tfSnapshots["1h"]?.trendBias ?? "NEUTRAL");
            const h4Bias = String(analysis.tfSnapshots["4h"]?.trendBias ?? "NEUTRAL");
            const htfOpposes = isShortDir
                ? (h4Bias.includes("BULLISH") || h1Bias === "STRONG_BULLISH")
                : (h4Bias.includes("BEARISH") || h1Bias === "STRONG_BEARISH");

            const adaptiveMonitorEligible =
                analysis.decision === "NO_TRADE" &&
                analysis.finalOutcome === "WAIT" &&
                Boolean(analysis.adaptiveReport) &&
                !activeSignalMap.has(sym) &&
                mtfAlignedForWait &&
                !htfOpposes &&
                analysis.confluenceScore >= 76 &&
                (analysis.netRrTp1 ?? 0) >= 1.5;

            if (analysis.entryZoneLow && analysis.entryZoneHigh && adaptiveMonitorEligible) {
                const dir = isShortDir ? "SHORT" : "LONG";
                const waitConds = analysis.waitCondition ? [analysis.waitCondition] : [
                    "15m closed candle holding zone",
                    "No opposing liquidity sweep",
                    "RSI & structure confirmation"
                ];
                entrySetupInserts.push({
                    forecast_id: `forecast_${sym}_${analysis.candleConfirmationTime}`,
                    symbol: sym,
                    direction: dir,
                    entry_zone_low: analysis.entryZoneLow,
                    entry_zone_high: analysis.entryZoneHigh,
                    preferred_entry_price: analysis.entryPrice,
                    structural_stop_loss: analysis.stopLoss,
                    tp1: analysis.tp1,
                    tp2: analysis.tp2,
                    tp3: analysis.tp3,
                    expected_risk_reward: analysis.netRrTp1 ?? 1.8,
                    invalidation_price: analysis.stopLoss,
                    confirmation_conditions: waitConds,
                    setup_status: "WATCHING_ZONE",
                    status_reason: analysis.waitCondition ?? review?.summary?.reasoning ?? "Predictive zone identified; monitoring for touch",
                    expires_at_ms: analysis.candleConfirmationTime + 4 * 60 * 60 * 1000,
                    setup_payload_json: {
                        symbol: sym,
                        direction: dir,
                        entryZoneLow: analysis.entryZoneLow,
                        entryZoneHigh: analysis.entryZoneHigh,
                        preferredEntryPrice: analysis.entryPrice,
                        structuralStopLoss: analysis.stopLoss,
                        tp1: analysis.tp1,
                        tp2: analysis.tp2,
                        tp3: analysis.tp3,
                        expectedRiskReward: analysis.netRrTp1 ?? 1.8,
                        confirmationConditions: waitConds,
                        invalidationPrice: analysis.stopLoss,
                        expiresAtMs: analysis.candleConfirmationTime + 4 * 60 * 60 * 1000,
                        supportingEvidence: review?.summary?.reason_codes ?? [],
                        opposingEvidence: analysis.adaptiveReport?.blockReasons.map((b) => b.code) ?? [],
                        setupStatus: "WATCHING_ZONE",
                        adaptive: analysis.institutionalContext?.adaptiveIntelligence ?? null
                    }
                });
            }
        }
        if (entrySetupInserts.length > 0) {
            const candidateForecastIds = entrySetupInserts.map((item) => item.forecast_id).filter(Boolean);
            const existingForecastSet = new Set<string>();
            if (candidateForecastIds.length > 0) {
                const { data: existingSetups } = await supabase
                    .from("ai_entry_setups")
                    .select("forecast_id")
                    .in("forecast_id", candidateForecastIds);
                for (const row of (existingSetups ?? [])) {
                    if (row?.forecast_id) existingForecastSet.add(String(row.forecast_id));
                }
            }
            const freshSetupInserts = entrySetupInserts.filter((item) => !existingForecastSet.has(item.forecast_id));
            if (freshSetupInserts.length > 0) {
                const { error: setupErr } = await supabase
                    .from("ai_entry_setups")
                    .insert(freshSetupInserts);
                if (setupErr) {
                    logger.warn("insert_entry_setups", "ENTRY_SETUP_INSERT_WARN", setupErr.message, {
                        retryCount: batchRetryCount,
                        details: { cycleId, batchId: claimedBatchId }
                    });
                }
            }
        }

        // 8. Complete the batch atomically via v2 5-arg RPC
        const { error: completeErr } = await supabase.rpc("complete_scanner_batch", {
            p_batch_id: claimedBatchId,
            p_success_count: successCount,
            p_failed_count: failCount,
            p_error_message: lastError,
            p_retry_backoff_seconds: 30
        });
        if (completeErr) {
            throw new Error(`complete_scanner_batch RPC failed: ${completeErr.message}`);
        }
        batchCompleted = true;

        // 9. Persist durable notification_outbox rows BEFORE triggering fcm-notifier
        let outboxEnqueued = 0;
        const hasMilestoneNotification = lifecycleNotificationEvents.some(
            (ev) => ev.eventType === "TP1_HIT" || ev.eventType === "TP2_HIT" || ev.eventType === "TP3_HIT" || ev.eventType === "SIGNAL_STOPPED"
        );
        if (insertedSignalIds.length > 0) {
            const { data: enqueueCount, error: enqueueErr } = await supabase.rpc("enqueue_signal_outbox_events", {
                p_signal_ids: insertedSignalIds
            });
            if (enqueueErr) {
                const entry = logger.error(
                    "enqueue_outbox",
                    "RPC_ENQUEUE_OUTBOX_FAILED",
                    `enqueue_signal_outbox_events failed: ${enqueueErr.message}`,
                    {
                        httpStatus: 500,
                        retryCount: batchRetryCount,
                        details: { cycleId, batchId: claimedBatchId, insertedSignalIds }
                    }
                );
                await persistExecutionLog(supabase, { cycleId, level: "ERROR", entry });
            } else {
                outboxEnqueued = Number(enqueueCount ?? 0);
            }

            backgroundTasks.push(
                callInternal("fcm-notifier", "trigger_fcm_notifier", { signalIds: insertedSignalIds }, cycleId, claimedBatchId, batchRetryCount)
            );
        } else if (hasMilestoneNotification) {
            backgroundTasks.push(
                callInternal("fcm-notifier", "trigger_fcm_notifier", { mode: "retry_sweep" }, cycleId, claimedBatchId, batchRetryCount)
            );
        }

        batchesCompletedInInvocation++;
        totalSymbolsProcessed += symbols.length;
        totalSuccessCount += successCount;
        totalFailCount += failCount;
        totalReusedHtfAll += totalReusedHtf;
        totalHistoricalCacheHits += historicalCacheHits;
        totalCooldownSkippedCount += cooldownSkippedCount;
        totalGeminiCallsUsed += geminiCallsUsed;
        totalAiCacheHits += aiCacheHits;
        totalAiVetoedCount += aiVetoedCount;
        totalSignalsInsertedCount += insertedSignalIds.length;
        totalOutboxEnqueued += outboxEnqueued;
        } // end multi-batch while loop

        // 10. Self-chain once if QUEUED or due RETRY batches still remain within this cycle
        let chained = false;
        if (cycleId && chainDepth < 80 && lastRemainingClaimable !== 0) {
            let claimableCount = lastRemainingClaimable;
            if (claimableCount === null) {
                const checkNowIso = new Date().toISOString();
                const { count, error: remErr } = await supabase
                    .from("scanner_batches")
                    .select("batch_id", { count: "exact", head: true })
                    .eq("cycle_id", cycleId)
                    .or(`status.eq.QUEUED,and(status.eq.RETRY,next_retry_at.lte.${checkNowIso})`);
                if (remErr) {
                    logger.warn("check_remaining_batches", "REMAINING_COUNT_WARN", remErr.message, {
                        retryCount: batchRetryCount,
                        details: { cycleId, batchId: claimedBatchId }
                    });
                }
                claimableCount = count ?? 0;
            }

            if ((claimableCount ?? 0) > 0) {
                chained = true;
                backgroundTasks.push(
                    callInternal("scanner-worker", "self_chain_worker", {
                        cycleId,
                        chainDepth: chainDepth + 1,
                        activeEngines,
                        engineJobs
                    }, cycleId, claimedBatchId, batchRetryCount, { timeoutMs: 30_000, isAsyncHandoff: true })
                );
            }
        }

        if (backgroundTasks.length > 0) {
            const joined = Promise.allSettled(backgroundTasks);
            scheduleBackground(joined);
            await Promise.race([joined, new Promise((r) => setTimeout(r, 900))]);
        }

        logger.info("complete_batch", `Processed ${batchesCompletedInInvocation} batch(es), ${totalSuccessCount}/${totalSymbolsProcessed} symbols ok`, {
            httpStatus: 200,
            retryCount: batchRetryCount,
            details: {
                cycleId,
                batchesCompleted: batchesCompletedInInvocation,
                lastBatchId: claimedBatchId,
                successCount: totalSuccessCount,
                failCount: totalFailCount,
                historicalCacheHits: totalHistoricalCacheHits,
                signalsInserted: totalSignalsInsertedCount,
                outboxEnqueued: totalOutboxEnqueued,
                chainedNextWorker: chained
            }
        });

        return new Response(JSON.stringify({
            success: true,
            batchesCompleted: batchesCompletedInInvocation,
            batchId: claimedBatchId,
            cycleId,
            batchIndex: lastBatchIndex,
            retryCount: batchRetryCount,
            symbolsProcessed: totalSymbolsProcessed,
            successCount: totalSuccessCount,
            failCount: totalFailCount,
            reusedHtfCount: totalReusedHtfAll,
            historicalCacheHits: totalHistoricalCacheHits,
            cooldownSkippedCount: totalCooldownSkippedCount,
            geminiCallsUsed: totalGeminiCallsUsed,
            aiCacheHits: totalAiCacheHits,
            aiVetoedCount: totalAiVetoedCount,
            signalsInserted: totalSignalsInsertedCount,
            outboxEnqueued: totalOutboxEnqueued,
            chainedNextWorker: chained,
            durationMs: Date.now() - startedMs,
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            headers: logger.responseHeaders(),
            status: 200
        });
    } catch (err: any) {
        const entry = logger.error(
            "scanner_worker_unhandled",
            "WORKER_EXECUTION_FAILED",
            err,
            {
                httpStatus: 500,
                retryCount: batchRetryCount,
                details: { cycleId, batchId: claimedBatchId, chainDepth }
            }
        );
        await persistExecutionLog(supabase, { cycleId, level: "ERROR", entry });

        if (claimedBatchId && !batchCompleted) {
            const { error: rollbackErr } = await supabase.rpc("complete_scanner_batch", {
                p_batch_id: claimedBatchId,
                p_success_count: successCount,
                p_failed_count: Math.max(1, failCount),
                p_error_message: entry.message,
                p_retry_backoff_seconds: 30
            });
            if (rollbackErr) {
                logger.error(
                    "complete_batch_on_error",
                    "COMPLETE_BATCH_ROLLBACK_FAILED",
                    rollbackErr.message,
                    { httpStatus: 500, retryCount: batchRetryCount, details: { cycleId, batchId: claimedBatchId } }
                );
            }
        }
        return new Response(JSON.stringify({
            error: entry.message,
            errorCode: entry.errorCode,
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            headers: logger.responseHeaders(),
            status: 500
        });
    }
});
