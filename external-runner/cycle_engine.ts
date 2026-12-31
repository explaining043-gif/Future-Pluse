import { fetchBinanceKlines, fetchBinanceUsdtPerps, type PerpContract } from "../supabase/functions/_shared/binance.ts";
import { buildDeterministicElliottInsight, type CloudElliottWaveAiInsight } from "../supabase/functions/_shared/elliottGemini.ts";
import { type Candle } from "../supabase/functions/_shared/indicators.ts";
import {
    analyzeCandidateWithInstitutionalGemini,
    classifyAiReviewCandidate,
    createSupabaseBudgetRepo,
    getInstitutionalGeminiConfig,
    type InstitutionalAiReviewOutcome
} from "../supabase/functions/_shared/institutionalGeminiAnalyst.ts";
import { createSupabaseInstitutionalCacheRepo } from "../supabase/functions/_shared/institutionalGeminiCache.ts";
import { createFunctionLogger, sanitizeLogMessage } from "../supabase/functions/_shared/logger.ts";
import {
    evaluateCloudSymbolWithCache,
    type CloudAnalysisResult,
    type HtfEvaluationSource
} from "../supabase/functions/_shared/mtfEngine.ts";
import { runPriceWatcherCycle, type PriceWatcherCycleResult } from "../supabase/functions/_shared/priceWatcher.ts";
import {
    buildSetupFingerprint,
    evaluateActiveSignalMonitoring,
    isLongSignalDirection,
    resolveCandidateTransition,
    SignalLifecycleState,
    type CanonicalDecisionSnapshot,
    type MonitoringCandleBar
} from "../supabase/functions/_shared/signalLifecycle.ts";
import {
    isFreshHtfEntry,
    UpstashShardedHtfCache,
    type HtfTimeframe,
    type UpstashFlushStats,
    type UpstashLoadStats
} from "../supabase/functions/_shared/upstashHtfCache.ts";
import { expectedLatestClosedTimeMs } from "../supabase/functions/_shared/validator.ts";
import {
    buildTritonElliottUpserts,
    checkTritonMtfPublishEligibility,
    mapTritonMtfResultToTradingSignalRow,
    resolveActiveEngineGroups,
    resolveCycleEngineVersionLabel,
    runTritonDec13MtfEvaluation
} from "../supabase/functions/_shared/engineRouter.ts";
import { ThinSupabaseRestClient } from "./thin_supabase.ts";

const COOLDOWN_MS = 30 * 60 * 1000;
const CYCLE_COOLDOWN_GUARD_MS = 10 * 60 * 1000;
const SYMBOL_BATCH_DISPLAY_SIZE = 24;
const DEFAULT_CONCURRENCY = 6;
const DEFAULT_MIN_PERP_VOLUME_USD = 0;

function readEnv(key: string): string {
    try {
        const denoVal = (globalThis as any).Deno?.env?.get?.(key);
        if (denoVal !== undefined && denoVal !== null) return String(denoVal).trim();
    } catch {
        // Ignore missing Deno
    }
    try {
        const nodeVal = (globalThis as any).process?.env?.[key];
        if (nodeVal !== undefined && nodeVal !== null) return String(nodeVal).trim();
    } catch {
        // Ignore missing process
    }
    return "";
}

export interface ExternalCycleOptions {
    supabase: ThinSupabaseRestClient;
    upstashCache?: UpstashShardedHtfCache;
    force?: boolean;
    triggerSource?: string;
    maxConcurrency?: number;
    maxAiCallsPerCycle?: number;
    dryRun?: boolean;
    requestId?: string;
    nowMs?: number;
    fetchPerpsFn?: () => Promise<PerpContract[]>;
    fetchKlinesFn?: (symbol: string, interval: string, limit: number) => Promise<Candle[]>;
    runPriceWatcherFn?: (supabase: any, nowMs: number, requestId?: string) => Promise<PriceWatcherCycleResult>;
}

export interface ExternalCycleReport {
    success: boolean;
    skipped: boolean;
    skipReason?: string | null;
    cycleId: string | null;
    triggerSource: string;
    totalSymbols: number;
    completedSymbols: number;
    failedSymbols: number;
    reusedHtfEntries: number;
    upstashLoad: UpstashLoadStats;
    upstashFlush: UpstashFlushStats;
    priceWatcher: PriceWatcherCycleResult | null;
    signalsInserted: number;
    lifecycleTransitions: number;
    entrySetupsInserted: number;
    geminiCallsUsed: number;
    aiCacheHits: number;
    aiVetoed: number;
    outboxEnqueued: number;
    durationMs: number;
    requestId: string;
    executionId: string;
    errors: string[];
}

function deriveElliottInsightFromInstitutional(
    analysis: CloudAnalysisResult,
    review: InstitutionalAiReviewOutcome | null,
    nowMs: number
): CloudElliottWaveAiInsight | null {
    if (!analysis.elliottWave?.primaryCount) return null;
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

async function analyzeSymbolWithExternalCache(
    perp: PerpContract,
    upstashCache: UpstashShardedHtfCache,
    nowMs: number,
    expectedClosed: Record<HtfTimeframe, number>,
    fetchKlinesFn: (symbol: string, interval: string, limit: number) => Promise<Candle[]>
) {
    const symbol = perp.symbol;
    const htfSources: Partial<Record<HtfTimeframe, HtfEvaluationSource>> = {};
    const missingHtf: Array<{ tf: HtfTimeframe; limit: number }> = [];
    let reusedHtfCount = 0;

    for (const tf of ["1h", "4h", "1d"] as const) {
        const cached = upstashCache.getSymbolEntry(symbol, tf);
        if (isFreshHtfEntry(cached, tf, expectedClosed[tf], nowMs)) {
            htfSources[tf] = { kind: "cached", payload: cached.payload };
            reusedHtfCount++;
        } else {
            missingHtf.push({ tf, limit: tf === "1d" ? 100 : 250 });
        }
    }

    const [candles15m, ...fetchedHtf] = await Promise.all([
        fetchKlinesFn(symbol, "15m", 250),
        ...missingHtf.map((item) => fetchKlinesFn(symbol, item.tf, item.limit))
    ]);

    missingHtf.forEach((item, idx) => {
        htfSources[item.tf] = { kind: "candles", candles: fetchedHtf[idx] };
    });

    const analysis = evaluateCloudSymbolWithCache(
        symbol,
        candles15m,
        htfSources,
        Number.isFinite(perp.fundingRate) ? perp.fundingRate : null,
        nowMs,
        false,
        null,
        "BINANCE_FUTURES",
        null,
        null,
        null
    );

    // Update dirty HTF shard buffer in memory for newly computed 1h/4h/1d payloads
    for (const tf of ["1h", "4h", "1d"] as const) {
        const payload = analysis.tfCachePayloads[tf];
        if (payload?.snapshot?.closedAtMillis) {
            upstashCache.setSymbolEntryIfNewer(symbol, tf, payload.snapshot.closedAtMillis, payload, nowMs);
        }
    }

    return {
        perp,
        symbol,
        analysis,
        reusedHtfCount,
        candles15m,
        htfSources
    };
}

export async function runExternalScanCycle(options: ExternalCycleOptions): Promise<ExternalCycleReport> {
    const startedMs = options.nowMs ?? Date.now();
    const nowIso = new Date(startedMs).toISOString();
    const triggerSource = (options.triggerSource || "deno_cron").slice(0, 40);
    const fakeReq = options.requestId
        ? new Request("https://external-runner.futurespulse.local/run", {
            method: "POST",
            headers: { "x-request-id": options.requestId }
        })
        : undefined;
    const logger = createFunctionLogger("external-deno-scanner", fakeReq);
    const upstashCache = options.upstashCache ?? new UpstashShardedHtfCache();
    const fetchPerpsFn = options.fetchPerpsFn ?? fetchBinanceUsdtPerps;
    const fetchKlinesFn = options.fetchKlinesFn ?? fetchBinanceKlines;
    const runWatcherFn = options.runPriceWatcherFn ?? runPriceWatcherCycle;
    const concurrency = Math.max(2, Math.min(12, options.maxConcurrency ?? DEFAULT_CONCURRENCY));
    const errors: string[] = [];

    let cycleId: string | null = null;
    let upstashLoad: UpstashLoadStats = {
        source: "disabled",
        commandsUsed: 0,
        shardsLoaded: 0,
        entriesLoaded: 0,
        errorMessage: null
    };
    let upstashFlush: UpstashFlushStats = {
        source: "disabled",
        commandsUsed: 0,
        dirtyShardsCount: 0,
        entriesUpdatedCount: 0,
        compressedBytesWritten: 0,
        errorMessage: null
    };

    try {
        // 0. Cooldown guard unless forced (prevents double scans from overlapping cron/manual triggers)
        if (!options.force) {
            const cooldownSinceIso = new Date(startedMs - CYCLE_COOLDOWN_GUARD_MS).toISOString();
            const recentCycleRes = await options.supabase
                .from("scanner_cycles")
                .select("cycle_id,status,completed_at,started_at,trigger_source")
                .eq("status", "COMPLETED")
                .gte("started_at", cooldownSinceIso)
                .order("started_at", { ascending: false })
                .limit(1);

            const latestCompleted = Array.isArray(recentCycleRes.data) ? recentCycleRes.data[0] : null;
            if (latestCompleted) {
                logger.info("cooldown_skip", `Skipped external cycle; recent cycle ${latestCompleted.cycle_id} completed within guard window`, {
                    details: { recentCycleId: latestCompleted.cycle_id, recentTrigger: latestCompleted.trigger_source }
                });
                await logger.flush();
                return {
                    success: true,
                    skipped: true,
                    skipReason: "RECENT_CYCLE_COMPLETED",
                    cycleId: String(latestCompleted.cycle_id),
                    triggerSource,
                    totalSymbols: 0,
                    completedSymbols: 0,
                    failedSymbols: 0,
                    reusedHtfEntries: 0,
                    upstashLoad,
                    upstashFlush,
                    priceWatcher: null,
                    signalsInserted: 0,
                    lifecycleTransitions: 0,
                    entrySetupsInserted: 0,
                    geminiCallsUsed: 0,
                    aiCacheHits: 0,
                    aiVetoed: 0,
                    outboxEnqueued: 0,
                    durationMs: Date.now() - startedMs,
                    requestId: logger.requestId,
                    executionId: logger.executionId,
                    errors
                };
            }
        }

        // 1. Parallel Phase: Load sharded HTF cache (Upstash), Binance USDT-M universe, and thin Supabase active context
        const cooldownFloorMs = startedMs - COOLDOWN_MS;
        const [loadStats, perpsRaw, activeSigRes, recentSigRes, watchingCountRes] = await Promise.all([
            upstashCache.loadAllShards({ nowMs: startedMs }),
            fetchPerpsFn(),
            options.supabase
                .from("trading_signals")
                .select("signal_id,symbol,direction,entry_timeframe,entry_price,entry_zone_low,entry_zone_high,stop_loss,tp1,tp2,tp3,candle_confirmation_time_ms,expires_at_ms,lifecycle_status,warning_reason,setup_fingerprint,decision_snapshot,last_monitored_at")
                .in("lifecycle_status", ["ACTIVE", "WARNING", "TP1_HIT", "TP2_HIT"]),
            options.supabase
                .from("trading_signals")
                .select("symbol,direction,entry_timeframe,candle_confirmation_time_ms")
                .gte("candle_confirmation_time_ms", cooldownFloorMs),
            options.supabase
                .from("ai_entry_setups")
                .select("id", { count: "exact", head: true })
                .eq("setup_status", "WATCHING_ZONE")
        ]);

        upstashLoad = loadStats;
        if (upstashLoad.errorMessage) {
            errors.push(upstashLoad.errorMessage);
            logger.warn("upstash_load", "UPSTASH_DEGRADED_LOAD", upstashLoad.errorMessage);
        }

        const minVolUsd = Number(readEnv("SCANNER_MIN_24H_VOLUME_USD") || DEFAULT_MIN_PERP_VOLUME_USD) || 0;
        const perps = perpsRaw.filter((p) => p.quoteVolume24h >= minVolUsd);
        if (perps.length === 0) {
            throw new Error("No eligible USD-M USDT perpetuals returned from Binance");
        }

        // Run price-watcher inline only if WATCHING_ZONE setups exist
        let priceWatcherResult: PriceWatcherCycleResult | null = null;
        if ((watchingCountRes.count ?? 0) > 0 && !options.dryRun) {
            try {
                priceWatcherResult = await runWatcherFn(options.supabase, startedMs, logger.requestId);
            } catch (pwErr) {
                const msg = `Price watcher cycle warning: ${sanitizeLogMessage(pwErr)}`;
                errors.push(msg);
                logger.warn("price_watcher", "PRICE_WATCHER_WARN", msg);
            }
        }

        // Resolve active engines (Active-Engine-Driven Cloud Scanning) so TRITON runs reliably via external runner too
        const initialGroups = await resolveActiveEngineGroups(options.supabase);
        const runAtlas = initialGroups.activeEngines.includes("ATLAS");
        const runTriton = initialGroups.activeEngines.includes("TRITON");
        const tritonJobRevision = initialGroups.engineJobs.find((j) => j.engine_id === "TRITON")?.selection_revision
            ?? initialGroups.maxTritonRevision
            ?? 1;
        const cycleEngineVersion = resolveCycleEngineVersionLabel(
            initialGroups.activeEngines,
            initialGroups.engineJobs
        );

        // Record cycle start in canonical scanner_cycles (single thin row)
        const totalBatches = Math.max(1, Math.ceil(perps.length / SYMBOL_BATCH_DISPLAY_SIZE));
        if (!options.dryRun) {
            const baseCycleRow = {
                total_symbols: perps.length,
                universe_count: perps.length,
                total_batches: totalBatches,
                pending_batches: totalBatches,
                completed_batches: 0,
                failed_batches: 0,
                completed_symbols: 0,
                failed_symbols: 0,
                heartbeat_at: nowIso,
                expires_at: new Date(startedMs + 6 * 60 * 1000).toISOString(),
                trigger_source: triggerSource,
                engine_version: cycleEngineVersion,
                status: "PROCESSING"
            };
            let { data: createdCycle, error: cycleInsErr } = await options.supabase
                .from("scanner_cycles")
                .insert({
                    ...baseCycleRow,
                    active_engines: initialGroups.activeEngines
                })
                .select("cycle_id")
                .single();
            if (cycleInsErr && /column .*active_engines.* does not exist/i.test(cycleInsErr.message)) {
                const retry = await options.supabase
                    .from("scanner_cycles")
                    .insert(baseCycleRow)
                    .select("cycle_id")
                    .single();
                createdCycle = retry.data;
                cycleInsErr = retry.error;
            }
            if (cycleInsErr) {
                logger.warn("create_cycle", "CYCLE_INSERT_WARN", cycleInsErr.message);
            } else if (createdCycle?.cycle_id) {
                cycleId = String(createdCycle.cycle_id);
            }
        } else {
            cycleId = `dryrun_${crypto.randomUUID().slice(0, 8)}`;
        }

        // Reload active symbol set cleanly (price-watcher may have just promoted or invalidated some)
        const activeSignalMap = new Map<string, any>();
        for (const sig of (activeSigRes.data ?? [])) {
            activeSignalMap.set(String(sig.symbol), sig);
        }

        const recentSignalMap = new Map<string, number>();
        for (const s of (recentSigRes.data ?? [])) {
            const key = `${s.symbol}_${s.entry_timeframe}_${s.direction}`;
            const ts = Number(s.candle_confirmation_time_ms ?? 0);
            const prev = recentSignalMap.get(key) ?? 0;
            if (ts > prev) recentSignalMap.set(key, ts);
        }

        // 2. Analyze all pairs with bounded concurrency (Binance klines + MTF quantitative engine + Upstash HTF shard hits)
        const expectedClosed: Record<HtfTimeframe, number> = {
            "1h": expectedLatestClosedTimeMs("1h", startedMs),
            "4h": expectedLatestClosedTimeMs("4h", startedMs),
            "1d": expectedLatestClosedTimeMs("1d", startedMs)
        };

        const analyzedItems: Array<{
            perp: PerpContract;
            symbol: string;
            analysis: CloudAnalysisResult;
            reusedHtfCount: number;
            candles15m: MonitoringCandleBar[];
            htfSources: Partial<Record<HtfTimeframe, HtfEvaluationSource>>;
        }> = [];
        const tritonSignalRows: Array<Record<string, unknown>> = [];
        const tritonEligibleAnalyses: Array<{ symbol: string; analysis: any }> = [];
        let tritonEvaluatedCount = 0;
        let tritonConfirmedCount = 0;
        let tritonErrorCount = 0;
        const symbolUpdates: any[] = [];
        let completedSymbols = 0;
        let failedSymbols = 0;
        let reusedHtfEntries = 0;

        for (let i = 0; i < perps.length; i += concurrency) {
            const slice = perps.slice(i, i + concurrency);
            const settled = await Promise.allSettled(
                slice.map((perp) =>
                    analyzeSymbolWithExternalCache(perp, upstashCache, startedMs, expectedClosed, fetchKlinesFn)
                )
            );

            for (let j = 0; j < slice.length; j++) {
                const perp = slice[j];
                const res = settled[j];
                if (res.status === "rejected") {
                    failedSymbols++;
                    const errMsg = sanitizeLogMessage(res.reason);
                    symbolUpdates.push({
                        symbol: perp.symbol,
                        base_asset: perp.baseAsset,
                        quote_asset: perp.quoteAsset,
                        is_active: true,
                        quote_volume_24h: perp.quoteVolume24h,
                        funding_rate: perp.fundingRate,
                        mark_price: perp.lastPrice,
                        overall_status: "FAILED",
                        last_error: errMsg.slice(0, 240),
                        updated_at: nowIso
                    });
                    continue;
                }
                completedSymbols++;
                reusedHtfEntries += res.value.reusedHtfCount;
                analyzedItems.push(res.value);

                // Independent TRITON Dec. 13 4-TF execution (strictly > 75% confidence gate)
                if (runTriton) {
                    try {
                        tritonEvaluatedCount++;
                        const tritonMtf = runTritonDec13MtfEvaluation({
                            symbol: perp.symbol,
                            candles15m: res.value.candles15m as Candle[],
                            htfSources: res.value.htfSources,
                            fundingRate: Number.isFinite(perp.fundingRate) ? perp.fundingRate : null,
                            nowMs: startedMs
                        });
                        const tritonEligibility = checkTritonMtfPublishEligibility(tritonMtf);
                        if (tritonEligibility.eligible) {
                            tritonConfirmedCount++;
                            tritonEligibleAnalyses.push({ symbol: perp.symbol, analysis: tritonMtf });
                        }
                    } catch (tritonErr) {
                        tritonErrorCount++;
                        errors.push(`TRITON eval error (${perp.symbol}): ${sanitizeLogMessage(tritonErr)}`);
                    }
                }
            }
        }

        // Derive BTC 1h macro context directly from analyzed BTCUSDT or Upstash cache
        const btcAnalyzed = analyzedItems.find((x) => x.symbol === "BTCUSDT")?.analysis.tfSnapshots["1h"]
            ?? upstashCache.getSymbolEntry("BTCUSDT", "1h")?.payload.snapshot
            ?? null;
        const btcContext = btcAnalyzed
            ? {
                trendBias: String(btcAnalyzed.trendBias ?? "NEUTRAL"),
                regime: String(btcAnalyzed.marketStructure ?? "UNKNOWN"),
                rsi14: Number(btcAnalyzed.rsi14 ?? 50)
            }
            : null;

        // 3. Global Institutional AI shortlist across the top signals of the entire 517-pair universe
        const geminiConfig = getInstitutionalGeminiConfig();
        const maxCycleAiCalls = options.maxAiCallsPerCycle ?? Math.max(geminiConfig.maxCallsPerBatch * 2, 6);
        const aiCacheRepo = createSupabaseInstitutionalCacheRepo(options.supabase);
        const aiBudgetRepo = createSupabaseBudgetRepo(options.supabase);

        const rankedShortlist = analyzedItems
            .map((item) => ({
                ...item,
                shortlist: classifyAiReviewCandidate(item.analysis)
            }))
            .filter((item) => item.shortlist.shouldReview)
            .sort((a, b) => b.shortlist.priorityScore - a.shortlist.priorityScore);

        const aiReviewsBySymbol = new Map<string, InstitutionalAiReviewOutcome>();
        const aiReviewUpserts: any[] = [];
        let geminiCallsUsed = 0;
        let aiCacheHits = 0;
        let aiVetoed = 0;

        for (const item of rankedShortlist) {
            if (options.dryRun) break;
            const remainingBudgetBudget = Math.max(0, maxCycleAiCalls - geminiCallsUsed);
            const review = await analyzeCandidateWithInstitutionalGemini({
                analysis: item.analysis,
                scanCycleId: cycleId ?? "external_cycle",
                batchCallsUsedSoFar: remainingBudgetBudget > 0 ? 0 : geminiConfig.maxCallsPerBatch,
                nowMs: startedMs,
                btcContext,
                cacheRepo: aiCacheRepo,
                budgetRepo: aiBudgetRepo
            });

            if (review.consumedLiveBudgetCall) geminiCallsUsed++;
            if (review.cacheHit) aiCacheHits++;
            aiReviewsBySymbol.set(item.symbol, review);

            aiReviewUpserts.push({
                symbol: item.symbol,
                scan_cycle_id: cycleId ?? "external_cycle",
                candle_confirmation_time_ms: Math.round(Number(item.analysis.candleConfirmationTime ?? 0)),
                quantitative_decision: item.analysis.decision,
                quantitative_score: Math.round(Number(item.analysis.confluenceScore ?? 0)),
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

        // 4. Evaluate signal lifecycle transitions, new confirmed signals, Elliott snapshots, & WATCHING_ZONE setups
        const waveUpserts: any[] = [];
        const waveEventUpserts: any[] = [];
        const entrySetupInserts: any[] = [];
        const insertedSignalIds: string[] = [];
        const lifecycleNotificationEvents: Array<{ signalId: string; eventType: string }> = [];
        let lifecycleTransitions = 0;

        // 3b. TRITON Dec. 13 full post-processing: BTC macro context, Gemini AI review, & Elliott Wave upserts
        if (runTriton && tritonEligibleAnalyses.length > 0) {
            for (const item of tritonEligibleAnalyses) {
                const { symbol: sym, analysis: tritonMtf } = item;
                if (btcContext && tritonMtf.institutionalContext) {
                    (tritonMtf.institutionalContext as any).btcContext = btcContext;
                }
                let review: InstitutionalAiReviewOutcome | null = aiReviewsBySymbol.get(sym) ?? null;
                try {
                    if (!review && !options.dryRun) {
                        const remainingBudget = Math.max(0, maxCycleAiCalls - geminiCallsUsed);
                        review = await analyzeCandidateWithInstitutionalGemini({
                            analysis: tritonMtf,
                            scanCycleId: cycleId ?? "external_cycle",
                            batchCallsUsedSoFar: remainingBudget > 0 ? 0 : geminiConfig.maxCallsPerBatch,
                            nowMs: startedMs,
                            btcContext,
                            cacheRepo: aiCacheRepo,
                            budgetRepo: aiBudgetRepo
                        });
                        if (review.consumedLiveBudgetCall) geminiCallsUsed++;
                        if (review.cacheHit) aiCacheHits++;
                        aiReviewsBySymbol.set(sym, review);
                        aiReviewUpserts.push({
                            symbol: sym,
                            scan_cycle_id: cycleId ?? "external_cycle",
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
                    logger.warn("triton_ai_review", "TRITON_AI_REVIEW_WARN", `${sym}: ${sanitizeLogMessage(tritonAiErr)}`);
                }
                const aiRanCleanly = review !== null &&
                    (review.aiExecutionStatus === "GEMINI_COMPLETED" || review.aiExecutionStatus === "CACHE_HIT");
                if (aiRanCleanly && review!.decisionValidation.finalDecision !== "TRADE") {
                    aiVetoed++;
                    continue;
                }
                let elliottAiInsight: CloudElliottWaveAiInsight | null = null;
                try {
                    elliottAiInsight = deriveElliottInsightFromInstitutional(tritonMtf, review, startedMs);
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
                try {
                    const tritonWaves = buildTritonElliottUpserts(tritonMtf, nowIso);
                    if (tritonWaves.waveRow) waveUpserts.push(tritonWaves.waveRow);
                    if (tritonWaves.waveEvents.length > 0) waveEventUpserts.push(...tritonWaves.waveEvents);
                } catch (waveBuildErr) {
                    logger.warn("triton_elliott_upsert", "TRITON_ELLIOTT_UPSERT_BUILD_WARN", `${sym}: ${sanitizeLogMessage(waveBuildErr)}`);
                }
            }
        }

        for (const item of analyzedItems) {
            const { perp, symbol: sym, analysis, reusedHtfCount, candles15m } = item;
            const review = aiReviewsBySymbol.get(sym) ?? null;
            const dataValid = analysis.gates[0]?.passed === true;
            const symStatus = !dataValid ? "STALE" : reusedHtfCount > 0 ? "REUSED" : "FRESH";

            const aiRanCleanly = review !== null &&
                (review.aiExecutionStatus === "GEMINI_COMPLETED" || review.aiExecutionStatus === "CACHE_HIT");
            const effectiveDecision =
                analysis.allGatesPassed && analysis.decision !== "NO_TRADE"
                    ? (aiRanCleanly
                        ? (review!.decisionValidation.finalDecision === "TRADE" ? analysis.decision : "NO_TRADE")
                        : analysis.decision)
                    : "NO_TRADE";

            symbolUpdates.push({
                symbol: sym,
                base_asset: perp.baseAsset,
                quote_asset: perp.quoteAsset,
                is_active: true,
                quote_volume_24h: perp.quoteVolume24h,
                funding_rate: perp.fundingRate,
                mark_price: perp.lastPrice,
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
            const revState = analysis.elliottWave?.reversalSignal.state;
            if (analysis.elliottWave && primaryWave && (analysis.decision !== "NO_TRADE" || revState === "CONFIRMED")) {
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
            }

            // Monitor active signals & resolve superseded reversal transitions
            const existingActive = activeSignalMap.get(sym);
            let supersededActiveThisCycle = false;
            const isConfirmedReversalCandidate = Boolean(analysis.trendReversal?.confirmedReversal) ||
                analysis.adaptiveReport?.lifecycleReport?.reversalState === "CONFIRMED_STRUCTURAL_REVERSAL" ||
                analysis.adaptiveReport?.selectedStrategy === "BULLISH_REVERSAL" ||
                analysis.adaptiveReport?.selectedStrategy === "BEARISH_REVERSAL";

            if (existingActive && !options.dryRun) {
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
                const structBreakOpposite = transition.supersedeActiveSignal;

                const confirmTsMs = Number(existingActive.candle_confirmation_time_ms ?? 0);
                const lastMonTsMs = existingActive.last_monitored_at ? Date.parse(String(existingActive.last_monitored_at)) : 0;
                const checkFloorMs = Math.max(
                    Number.isFinite(confirmTsMs) ? confirmTsMs : 0,
                    Number.isFinite(lastMonTsMs) ? lastMonTsMs - 60_000 : 0
                );
                const recentClosedBars = (candles15m ?? []).filter(
                    (c) => c.closeTime <= startedMs - 5_000 && c.closeTime > checkFloorMs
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
                    nowMs: startedMs,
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
                    lifecycleTransitions++;
                    const { error: monUpdErr } = await options.supabase.rpc("update_monitored_signal_lifecycle", {
                        p_signal_id: existingActive.signal_id,
                        p_new_status: monResult.nextStatus,
                        p_warning_reason: monResult.warningReason,
                        p_terminal_reason: monResult.terminalReason,
                        p_monitoring_status: monResult.monitoringStatus,
                        p_mark_price: analysis.entryPrice,
                        p_event_type: monResult.eventType
                    });
                    if (monUpdErr) {
                        errors.push(`monitor RPC error (${sym}): ${monUpdErr.message}`);
                    }
                    if (monResult.eventType) {
                        lifecycleNotificationEvents.push({
                            signalId: existingActive.signal_id,
                            eventType: monResult.eventType
                        });
                    }
                } else {
                    await options.supabase.from("trading_signals").update({
                        last_monitored_at: nowIso,
                        monitoring_status: monResult.monitoringStatus
                    }, { minimalReturn: true }).eq("signal_id", existingActive.signal_id);
                }

                if (transition.supersedeActiveSignal && monResult.nextStatus === SignalLifecycleState.INVALIDATED) {
                    supersededActiveThisCycle = true;
                    activeSignalMap.delete(sym);
                } else {
                    continue;
                }
            }

            // Persist new confirmed trading signal
            if (analysis.allGatesPassed && analysis.decision !== "NO_TRADE") {
                if (aiRanCleanly && review && review.decisionValidation.finalDecision !== "TRADE") {
                    aiVetoed++;
                    continue;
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
                    continue;
                }

                const elliottAiInsight = deriveElliottInsightFromInstitutional(analysis, review, startedMs);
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
                    createdAtMs: startedMs
                };

                if (!options.dryRun && runAtlas) {
                    const { data: insertedRows, error: sigErr } = await options.supabase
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
                            engine_version: "v4-deno-offload",
                            signal_reason: analysis.signalReason,
                            invalidation_condition: analysis.invalidationCondition,
                            score_summary: analysis.scoreSummary,
                            timeframe_summary: {
                                summary: analysis.timeframeSummary,
                                snapshots: analysis.tfSnapshots,
                                adaptive: analysis.institutionalContext?.adaptiveIntelligence ?? null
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
                        errors.push(`trading_signals upsert error (${sym}): ${sigErr.message}`);
                    } else if (Array.isArray(insertedRows)) {
                        for (const row of insertedRows) {
                            if (row?.signal_id) insertedSignalIds.push(row.signal_id);
                        }
                        recentSignalMap.set(cooldownKey, analysis.candleConfirmationTime);
                    }
                }
            } else {
                // High-conviction aligned WAIT predictive zone setups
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

                if (
                    runAtlas &&
                    analysis.entryZoneLow &&
                    analysis.entryZoneHigh &&
                    analysis.decision === "NO_TRADE" &&
                    analysis.finalOutcome === "WAIT" &&
                    Boolean(analysis.adaptiveReport) &&
                    !activeSignalMap.has(sym) &&
                    mtfAlignedForWait &&
                    !htfOpposes &&
                    analysis.confluenceScore >= 76 &&
                    (analysis.netRrTp1 ?? 0) >= 1.5
                ) {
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
        }

        // 5. Persist thin Supabase deltas + flush dirty Upstash shards + trigger notifications
        upstashFlush = await upstashCache.flushDirtyShards(startedMs);
        if (upstashFlush.errorMessage) {
            errors.push(upstashFlush.errorMessage);
            logger.warn("upstash_flush", "UPSTASH_DEGRADED_FLUSH", upstashFlush.errorMessage);
        }

        // Publish independent TRITON production decisions with stale-worker revision guard
        let tritonPublishedCount = 0;
        if (runTriton && !options.dryRun && tritonSignalRows.length > 0) {
            const latestGroups = await resolveActiveEngineGroups(options.supabase);
            if (!latestGroups.hasTritonUsers || tritonJobRevision < latestGroups.minTritonRevision) {
                logger.warn("triton_stale_publish", "TRITON_STALE_WORKER_REJECTED",
                    `Rejected ${tritonSignalRows.length} stale TRITON signal(s): jobRev=${tritonJobRevision}, minTritonRev=${latestGroups.minTritonRevision}`);
            } else {
                for (const row of tritonSignalRows) {
                    const { data: tritonInserted, error: tritonPubErr } = await options.supabase
                        .from("trading_signals")
                        .upsert(row, { onConflict: "dedupe_key", ignoreDuplicates: true })
                        .select("signal_id");
                    if (tritonPubErr) {
                        tritonErrorCount++;
                        errors.push(`TRITON signal upsert failed (${String(row.symbol ?? "unknown")}): ${tritonPubErr.message}`);
                    } else if (Array.isArray(tritonInserted)) {
                        for (const r of tritonInserted) {
                            if (r?.signal_id) {
                                insertedSignalIds.push(String(r.signal_id));
                                tritonPublishedCount++;
                            }
                        }
                    }
                }
            }
        }
        if (runTriton) {
            logger.info("triton_cycle_summary", `TRITON external cycle: eval=${tritonEvaluatedCount}, confirmed=${tritonConfirmedCount}, published=${tritonPublishedCount}, errors=${tritonErrorCount}`);
        }

        let entrySetupsInserted = 0;
        let outboxEnqueued = 0;

        if (!options.dryRun) {
            // Bulk minimal symbol registry writes (0 response egress!)
            for (let i = 0; i < symbolUpdates.length; i += 250) {
                const { error: symErr } = await options.supabase
                    .from("scanner_symbols")
                    .upsert(symbolUpdates.slice(i, i + 250), { onConflict: "symbol", minimalReturn: true });
                if (symErr) errors.push(`scanner_symbols upsert warning: ${symErr.message}`);
            }

            if (waveUpserts.length > 0) {
                const dedupedWaveUpserts = Array.from(
                    new Map(waveUpserts.map((r) => [`${r.symbol}|${r.timeframe_code}|${r.closed_candle_time_ms}`, r])).values()
                );
                await options.supabase
                    .from("elliott_wave_analyses")
                    .upsert(dedupedWaveUpserts, { onConflict: "symbol,timeframe_code,closed_candle_time_ms", minimalReturn: true });
            }
            if (waveEventUpserts.length > 0) {
                const dedupedWaveEventUpserts = Array.from(
                    new Map(waveEventUpserts.map((r) => [`${r.symbol}|${r.timeframe_code}|${r.event_type}|${r.closed_candle_time_ms}`, r])).values()
                );
                await options.supabase
                    .from("elliott_wave_events")
                    .upsert(dedupedWaveEventUpserts, {
                        onConflict: "symbol,timeframe_code,event_type,closed_candle_time_ms",
                        ignoreDuplicates: true,
                        minimalReturn: true
                    });
            }
            if (aiReviewUpserts.length > 0) {
                const dedupedAiReviewUpserts = Array.from(
                    new Map(aiReviewUpserts.map((r) => [`${r.symbol}|${r.candle_confirmation_time_ms}|${r.prompt_version}`, r])).values()
                );
                await options.supabase
                    .from("institutional_ai_reviews")
                    .upsert(dedupedAiReviewUpserts, { onConflict: "symbol,candle_confirmation_time_ms,prompt_version", minimalReturn: true });
            }

            if (entrySetupInserts.length > 0) {
                const candidateIds = entrySetupInserts.map((s) => s.forecast_id);
                const { data: existingSetups } = await options.supabase
                    .from("ai_entry_setups")
                    .select("forecast_id")
                    .in("forecast_id", candidateIds);
                const existingSet = new Set<string>((existingSetups ?? []).map((r: any) => String(r.forecast_id)));
                const freshSetups = entrySetupInserts.filter((s) => !existingSet.has(s.forecast_id));
                if (freshSetups.length > 0) {
                    const { error: setupErr } = await options.supabase.from("ai_entry_setups").insert(freshSetups);
                    if (!setupErr) {
                        entrySetupsInserted = freshSetups.length;
                    } else {
                        errors.push(`ai_entry_setups insert warning: ${setupErr.message}`);
                    }
                }
            }

            // Expire overdue ACTIVE signals automatically
            await options.supabase.rpc("expire_overdue_trading_signals", { p_now_ms: startedMs });

            const hasMilestone = lifecycleNotificationEvents.some(
                (ev) => ev.eventType === "TP1_HIT" || ev.eventType === "TP2_HIT" || ev.eventType === "TP3_HIT" || ev.eventType === "SIGNAL_STOPPED"
            );
            if (insertedSignalIds.length > 0) {
                const { data: enqCount, error: enqErr } = await options.supabase.rpc("enqueue_signal_outbox_events", {
                    p_signal_ids: insertedSignalIds
                });
                if (!enqErr) outboxEnqueued = Number(enqCount ?? 0);
                await options.supabase.invokeFunction("fcm-notifier", { signalIds: insertedSignalIds }, {
                    requestId: logger.requestId,
                    timeoutMs: 12_000
                });
            } else if (hasMilestone) {
                await options.supabase.invokeFunction("fcm-notifier", { mode: "retry_sweep" }, {
                    requestId: logger.requestId,
                    timeoutMs: 12_000
                });
            }

            if (cycleId) {
                const completedAtIso = new Date().toISOString();
                await options.supabase.from("scanner_cycles").update({
                    status: completedSymbols > 0 ? "COMPLETED" : "FAILED",
                    completed_symbols: completedSymbols,
                    failed_symbols: failedSymbols,
                    completed_batches: completedSymbols > 0 ? totalBatches : 0,
                    failed_batches: completedSymbols > 0 ? 0 : totalBatches,
                    pending_batches: 0,
                    heartbeat_at: completedAtIso,
                    completed_at: completedAtIso,
                    error_summary: errors.length > 0 ? errors[0].slice(0, 300) : null
                }, { minimalReturn: true }).eq("cycle_id", cycleId);
            }
        }

        const durationMs = Date.now() - startedMs;
        logger.info("external_cycle_completed", `Completed ${completedSymbols}/${perps.length} symbols in ${durationMs}ms (reusedHTF=${reusedHtfEntries}, newSignals=${insertedSignalIds.length})`, {
            httpStatus: 200,
            details: {
                cycleId,
                triggerSource,
                completedSymbols,
                failedSymbols,
                reusedHtfEntries,
                upstashReadCmds: upstashLoad.commandsUsed,
                upstashWriteCmds: upstashFlush.commandsUsed,
                upstashDirtyShards: upstashFlush.dirtyShardsCount,
                signalsInserted: insertedSignalIds.length,
                lifecycleTransitions,
                entrySetupsInserted,
                outboxEnqueued,
                durationMs
            }
        });
        await logger.flush();

        return {
            success: true,
            skipped: false,
            cycleId,
            triggerSource,
            totalSymbols: perps.length,
            completedSymbols,
            failedSymbols,
            reusedHtfEntries,
            upstashLoad,
            upstashFlush,
            priceWatcher: priceWatcherResult,
            signalsInserted: insertedSignalIds.length,
            lifecycleTransitions,
            entrySetupsInserted,
            geminiCallsUsed,
            aiCacheHits,
            aiVetoed,
            outboxEnqueued,
            durationMs,
            requestId: logger.requestId,
            executionId: logger.executionId,
            errors
        };
    } catch (err) {
        const entry = logger.error("external_cycle_failed", "EXTERNAL_CYCLE_ERROR", err, {
            httpStatus: 500,
            details: { cycleId, triggerSource }
        });
        if (cycleId && !options.dryRun) {
            await options.supabase.from("scanner_cycles").update({
                status: "FAILED",
                pending_batches: 0,
                completed_at: new Date().toISOString(),
                error_summary: entry.message.slice(0, 300)
            }, { minimalReturn: true }).eq("cycle_id", cycleId).execute().catch(() => {});
        }
        await logger.flush();
        throw err;
    }
}
