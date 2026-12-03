import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";
import { fetchBinanceKlines } from "../_shared/binance.ts";
import {
    evaluateCloudSymbolWithCache,
    type HtfEvaluationSource,
    type TfCachedPayload
} from "../_shared/mtfEngine.ts";
import {
    expectedLatestClosedTimeMs,
    TIMEFRAME_DURATION_MS,
    type TimeframeCode
} from "../_shared/validator.ts";
import {
    analyzeElliottCandidateWithGemini,
    shouldRunGeminiOnCandidate,
    type CloudElliottWaveAiInsight,
    type ElliottAiCacheRepo
} from "../_shared/elliottGemini.ts";

const COOLDOWN_MS = 30 * 60 * 1000;
const BATCH_LEASE_SECONDS = 120;
const WORKER_SOFT_BUDGET_MS = 38_000;
const MAX_GEMINI_CALLS_PER_BATCH = 3;

function createSupabaseAiCacheRepo(supabase: any): ElliottAiCacheRepo {
    return {
        async getCached(inputHash: string, nowMs: number): Promise<CloudElliottWaveAiInsight | null> {
            const nowIso = new Date(nowMs).toISOString();
            const { data } = await supabase
                .from("elliott_ai_cache")
                .select("insight_json, expires_at")
                .eq("input_hash", inputHash)
                .gt("expires_at", nowIso)
                .maybeSingle();
            return (data?.insight_json as CloudElliottWaveAiInsight) ?? null;
        },
        async saveCache(params) {
            const expiresAtIso = new Date(Date.now() + params.ttlMinutes * 60_000).toISOString();
            await supabase
                .from("elliott_ai_cache")
                .upsert({
                    input_hash: params.inputHash,
                    symbol: params.symbol,
                    timeframe_code: params.timeframe,
                    model_used: params.modelUsed,
                    insight_json: params.insight,
                    prompt_tokens: params.promptTokens,
                    output_tokens: params.outputTokens,
                    expires_at: expiresAtIso
                }, { onConflict: "input_hash" });
        }
    };
}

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

async function processSymbol(
    symbol: string,
    fundingRate: number | null,
    cachedRowsByTf: Map<string, any>,
    nowMs: number,
    expectedClosed: Record<"1h" | "4h" | "1d", number>
) {
    const htfSources: Partial<Record<"1h" | "4h" | "1d", HtfEvaluationSource>> = {};
    const fetchList: Array<{ tf: "1h" | "4h" | "1d"; limit: number }> = [];
    let reusedHtfCount = 0;

    for (const tf of ["1h", "4h", "1d"] as const) {
        const row = cachedRowsByTf.get(tf);
        const maxAge = TIMEFRAME_DURATION_MS[tf as TimeframeCode] * 2 + 120_000;
        const closedAt = row ? Number(row.closed_candle_time) : 0;
        const isFreshBoundary = closedAt === expectedClosed[tf] && (nowMs - closedAt) <= maxAge;

        if (row && isFreshBoundary && isValidCachedPayload(row.payload_json)) {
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

    const analysis = evaluateCloudSymbolWithCache(symbol, c15m, htfSources, fundingRate, nowMs, false);
    return { analysis, reusedHtfCount };
}

Deno.serve(async (req) => {
    const startedMs = Date.now();
    const supabaseUrl = Deno.env.get("SUPABASE_URL");
    const supabaseServiceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
    if (!supabaseUrl || !supabaseServiceKey) {
        return new Response(JSON.stringify({ error: "Missing Supabase environment variables" }), {
            headers: { "Content-Type": "application/json" },
            status: 500
        });
    }

    if (!(await isServiceRoleAuthorized(req, supabaseUrl, supabaseServiceKey))) {
        return new Response(JSON.stringify({ error: "Unauthorized: service_role authorization required" }), {
            headers: { "Content-Type": "application/json" },
            status: 401
        });
    }

    let body: { chainDepth?: number; cycleId?: string } = {};
    try {
        if (req.method === "POST") {
            const raw = await req.text();
            if (raw.trim().length > 0) body = JSON.parse(raw);
        }
    } catch {
        // Ignore empty/malformed JSON body
    }

    const chainDepth = Number(body.chainDepth ?? 0) || 0;
    const requestedCycleId = typeof body.cycleId === "string" && body.cycleId.length > 0 ? body.cycleId : null;
    const supabase = createClient(supabaseUrl, supabaseServiceKey);
    const workerId = `worker_${crypto.randomUUID().slice(0, 8)}`;

    let claimedBatchId: string | null = null;
    let cycleId: string | null = requestedCycleId;
    let successCount = 0;
    let failCount = 0;
    let lastError: string | null = null;
    let batchCompleted = false;

    try {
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
            return new Response(JSON.stringify({ message: "No claimable batches found", cycleId: requestedCycleId }), {
                headers: { "Content-Type": "application/json" },
                status: 200
            });
        }

        claimedBatchId = batch.batch_id;
        cycleId = batch.cycle_id;
        const symbols: string[] = Array.isArray(batch.symbols) ? batch.symbols : [];
        const nowMs = Date.now();
        const nowIso = new Date(nowMs).toISOString();

        const expectedClosed = {
            "1h": expectedLatestClosedTimeMs("1h", nowMs),
            "4h": expectedLatestClosedTimeMs("4h", nowMs),
            "1d": expectedLatestClosedTimeMs("1d", nowMs)
        };

        // 2. Bulk load funding rates, HTF cached payloads, and recent confirmed signals (30m cooldown)
        const cooldownFloorMs = nowMs - COOLDOWN_MS;
        const [{ data: symRows }, { data: tfRows }, { data: recentSignals }] = await Promise.all([
            supabase.from("scanner_symbols").select("symbol, funding_rate").in("symbol", symbols),
            supabase.from("scanner_tf_state")
                .select("symbol, timeframe_code, closed_candle_time, payload_json")
                .in("symbol", symbols)
                .in("timeframe_code", ["1h", "4h", "1d"]),
            supabase.from("trading_signals")
                .select("symbol, direction, entry_timeframe, candle_confirmation_time_ms")
                .in("symbol", symbols)
                .gte("candle_confirmation_time_ms", cooldownFloorMs)
        ]);

        const fundingMap = new Map<string, number | null>(
            (symRows ?? []).map((r: any) => [
                r.symbol,
                r.funding_rate !== null && r.funding_rate !== undefined ? Number(r.funding_rate) : null
            ])
        );

        const tfCacheBySymbol = new Map<string, Map<string, any>>();
        for (const r of (tfRows ?? [])) {
            if (!tfCacheBySymbol.has(r.symbol)) tfCacheBySymbol.set(r.symbol, new Map());
            tfCacheBySymbol.get(r.symbol)!.set(r.timeframe_code, r);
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
        const aiCacheRepo = createSupabaseAiCacheRepo(supabase);
        const tfUpserts: any[] = [];
        const waveUpserts: any[] = [];
        const waveEventUpserts: any[] = [];
        const insertedSignalIds: string[] = [];
        const symbolUpdates: any[] = [];

        // 3. Process symbols in bounded concurrency pairs of 2 with batch lease heartbeats
        for (let i = 0; i < symbols.length; i += 2) {
            if (i > 0) {
                await supabase.rpc("heartbeat_scanner_batch", {
                    p_batch_id: claimedBatchId,
                    p_worker_id: workerId,
                    p_lease_seconds: BATCH_LEASE_SECONDS
                });
            }

            if (Date.now() - startedMs > WORKER_SOFT_BUDGET_MS) {
                const remaining = symbols.slice(i);
                failCount += remaining.length;
                lastError = `Worker exceeded ${WORKER_SOFT_BUDGET_MS}ms budget cleanly at index ${i}/${symbols.length}`;
                await supabase.from("scanner_execution_logs").insert({
                    cycle_id: cycleId,
                    level: "WARN",
                    message: lastError,
                    details: { batchId: claimedBatchId, workerId, batchIndex: batch.batch_index, remaining }
                });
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
                        expectedClosed
                    )
                )
            );

            for (let j = 0; j < pair.length; j++) {
                const sym = pair[j];
                const res = settled[j];
                if (res.status === "rejected") {
                    failCount++;
                    lastError = res.reason?.message ?? String(res.reason);
                    symbolUpdates.push({
                        symbol: sym,
                        overall_status: "FAILED",
                        last_error: lastError,
                        updated_at: nowIso
                    });
                    continue;
                }

                const { analysis, reusedHtfCount } = res.value;
                totalReusedHtf += reusedHtfCount;

                for (const [tf, payload] of Object.entries(analysis.tfCachePayloads)) {
                    const snap = payload.snapshot;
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
                symbolUpdates.push({
                    symbol: sym,
                    last_15m_closed_at: analysis.tfSnapshots["15m"]?.closedAtMillis ?? null,
                    last_1h_closed_at: analysis.tfSnapshots["1h"]?.closedAtMillis ?? null,
                    last_4h_closed_at: analysis.tfSnapshots["4h"]?.closedAtMillis ?? null,
                    last_1d_closed_at: analysis.tfSnapshots["1d"]?.closedAtMillis ?? null,
                    overall_status: symStatus,
                    unified_decision: analysis.decision,
                    unified_score: analysis.confluenceScore,
                    last_scanned_at: nowIso,
                    last_error: dataValid ? null : (analysis.rejectionReasons[0] ?? null),
                    updated_at: nowIso
                });

                const primaryWave = analysis.elliottWave?.primaryCount ?? null;
                if (analysis.elliottWave && primaryWave) {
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

                    const revState = analysis.elliottWave.reversalSignal.state;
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

                // Persist confirmed 10-gate signals idempotently, enforcing 30m SignalStability cooldown
                if (analysis.allGatesPassed && analysis.decision !== "NO_TRADE") {
                    const cooldownKey = `${sym}_${analysis.timeframe}_${analysis.decision}`;
                    const lastConfirmMs = recentSignalMap.get(cooldownKey) ?? 0;
                    const inCooldown = lastConfirmMs > 0 &&
                        (analysis.candleConfirmationTime - lastConfirmMs) < COOLDOWN_MS;

                    if (inCooldown) {
                        cooldownSkippedCount++;
                    } else {
                        let elliottAiInsight: CloudElliottWaveAiInsight | null = null;
                        if (analysis.elliottWave && shouldRunGeminiOnCandidate({
                            symbol: sym,
                            timeframe: analysis.timeframe,
                            decision: analysis.decision,
                            allGatesPassed: analysis.allGatesPassed,
                            confluenceScore: analysis.confluenceScore,
                            regime: analysis.regime,
                            signalReason: analysis.signalReason,
                            elliott: analysis.elliottWave
                        })) {
                            const budgetAllowsLiveCall = geminiCallsUsed < MAX_GEMINI_CALLS_PER_BATCH;
                            if (budgetAllowsLiveCall) geminiCallsUsed++;
                            elliottAiInsight = await analyzeElliottCandidateWithGemini({
                                symbol: sym,
                                timeframe: analysis.timeframe,
                                decision: analysis.decision,
                                allGatesPassed: analysis.allGatesPassed,
                                confluenceScore: analysis.confluenceScore,
                                regime: analysis.regime,
                                signalReason: analysis.signalReason,
                                elliott: analysis.elliottWave
                            }, {
                                apiKey: budgetAllowsLiveCall ? undefined : null,
                                nowMs,
                                cacheRepo: aiCacheRepo
                            });
                        }

                        const dedupeKey = `${sym}_${analysis.timeframe}_${analysis.decision}_${analysis.candleConfirmationTime}`;
                        const { data: insertedRows, error: sigErr } = await supabase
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
                                engine_version: "v2-parity",
                                signal_reason: analysis.signalReason,
                                invalidation_condition: analysis.invalidationCondition,
                                score_summary: analysis.scoreSummary,
                                timeframe_summary: {
                                    summary: analysis.timeframeSummary,
                                    snapshots: analysis.tfSnapshots
                                },
                                elliott_wave_summary: analysis.elliottWaveSummary ?? null,
                                elliott_ai_insight: elliottAiInsight,
                                candle_confirmation_time_ms: analysis.candleConfirmationTime,
                                expires_at_ms: analysis.candleConfirmationTime + 4 * 15 * 60 * 1000,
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

                successCount++;
            }
        }

        // 4. Persist symbol statuses, HTF cache payloads, and Elliott Wave telemetry
        for (const symUpd of symbolUpdates) {
            const { symbol, ...fields } = symUpd;
            await supabase.from("scanner_symbols").update(fields).eq("symbol", symbol);
        }

        if (tfUpserts.length > 0) {
            const { error: tfUpErr } = await supabase
                .from("scanner_tf_state")
                .upsert(tfUpserts, { onConflict: "symbol,timeframe_code" });
            if (tfUpErr) {
                lastError = `scanner_tf_state upsert warning: ${tfUpErr.message}`;
            }
        }

        if (waveUpserts.length > 0) {
            await supabase
                .from("elliott_wave_analyses")
                .upsert(waveUpserts, { onConflict: "symbol,timeframe_code,closed_candle_time_ms" })
                .then(() => null, () => null);
        }

        if (waveEventUpserts.length > 0) {
            await supabase
                .from("elliott_wave_events")
                .upsert(waveEventUpserts, { onConflict: "symbol,timeframe_code,event_type,closed_candle_time_ms", ignoreDuplicates: true })
                .then(() => null, () => null);
        }

        // 5. Complete the batch atomically via v2 5-arg RPC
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

        // 6. Persist durable notification_outbox rows BEFORE triggering fcm-notifier
        const backgroundTasks: Promise<unknown>[] = [];
        let outboxEnqueued = 0;
        if (insertedSignalIds.length > 0) {
            const { data: enqueueCount, error: enqueueErr } = await supabase.rpc("enqueue_signal_outbox_events", {
                p_signal_ids: insertedSignalIds
            });
            if (enqueueErr) {
                await supabase.from("scanner_execution_logs").insert({
                    cycle_id: cycleId,
                    level: "ERROR",
                    message: `enqueue_signal_outbox_events failed: ${enqueueErr.message}`,
                    details: { insertedSignalIds }
                });
            } else {
                outboxEnqueued = Number(enqueueCount ?? 0);
            }

            backgroundTasks.push(
                fetch(`${supabaseUrl}/functions/v1/fcm-notifier`, {
                    method: "POST",
                    headers: {
                        "Content-Type": "application/json",
                        "Authorization": `Bearer ${supabaseServiceKey}`,
                        "apikey": supabaseServiceKey
                    },
                    body: JSON.stringify({ signalIds: insertedSignalIds }),
                    signal: AbortSignal.timeout(8000)
                }).catch(() => null)
            );
        }

        // 7. Self-chain to next QUEUED or due RETRY batch within this cycle
        let chained = false;
        if (chainDepth < 150) {
            const checkNowIso = new Date().toISOString();
            const [{ count: queuedCount }, { count: dueRetryCount }] = await Promise.all([
                supabase
                    .from("scanner_batches")
                    .select("batch_id", { count: "exact", head: true })
                    .eq("cycle_id", cycleId)
                    .eq("status", "QUEUED"),
                supabase
                    .from("scanner_batches")
                    .select("batch_id", { count: "exact", head: true })
                    .eq("cycle_id", cycleId)
                    .eq("status", "RETRY")
                    .lte("next_retry_at", checkNowIso)
            ]);

            if ((queuedCount ?? 0) + (dueRetryCount ?? 0) > 0) {
                chained = true;
                backgroundTasks.push(
                    fetch(`${supabaseUrl}/functions/v1/scanner-worker`, {
                        method: "POST",
                        headers: {
                            "Content-Type": "application/json",
                            "Authorization": `Bearer ${supabaseServiceKey}`,
                            "apikey": supabaseServiceKey
                        },
                        body: JSON.stringify({ cycleId, chainDepth: chainDepth + 1 }),
                        signal: AbortSignal.timeout(8000)
                    }).catch(() => null)
                );
            }
        }

        if (backgroundTasks.length > 0) {
            const joined = Promise.allSettled(backgroundTasks);
            scheduleBackground(joined);
            await Promise.race([joined, new Promise((r) => setTimeout(r, 900))]);
        }

        return new Response(JSON.stringify({
            success: true,
            batchId: claimedBatchId,
            cycleId,
            batchIndex: batch.batch_index,
            symbolsProcessed: symbols.length,
            successCount,
            failCount,
            reusedHtfCount: totalReusedHtf,
            cooldownSkippedCount,
            signalsInserted: insertedSignalIds.length,
            outboxEnqueued,
            chainedNextWorker: chained,
            durationMs: Date.now() - startedMs
        }), {
            headers: { "Content-Type": "application/json" },
            status: 200
        });
    } catch (err: any) {
        if (claimedBatchId && !batchCompleted) {
            await supabase.rpc("complete_scanner_batch", {
                p_batch_id: claimedBatchId,
                p_success_count: successCount,
                p_failed_count: Math.max(1, failCount),
                p_error_message: err?.message ?? String(err),
                p_retry_backoff_seconds: 30
            }).catch(() => null);
        }
        return new Response(JSON.stringify({ error: err?.message ?? String(err) }), {
            headers: { "Content-Type": "application/json" },
            status: 500
        });
    }
});
