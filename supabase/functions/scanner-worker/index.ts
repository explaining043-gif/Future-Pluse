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
    try {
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

        let body: { chainDepth?: number } = {};
        try {
            if (req.method === "POST") {
                const raw = await req.text();
                if (raw.trim().length > 0) body = JSON.parse(raw);
            }
        } catch {
            // Ignore empty/malformed JSON body
        }
        const chainDepth = Number(body.chainDepth ?? 0) || 0;

        const supabase = createClient(supabaseUrl, supabaseServiceKey);
        const workerId = `worker_${crypto.randomUUID().slice(0, 8)}`;

        // 1. Atomically claim a queued batch (or expired lease) via RPC
        const { data: batches, error: claimErr } = await supabase.rpc("claim_scanner_batch", {
            p_worker_id: workerId,
            p_lease_seconds: 90
        });

        if (claimErr) {
            throw new Error(`claim_scanner_batch RPC failed: ${claimErr.message}`);
        }

        const batch = Array.isArray(batches) && batches.length > 0 ? batches[0] : null;
        if (!batch) {
            return new Response(JSON.stringify({ message: "No queued batches found to claim" }), {
                headers: { "Content-Type": "application/json" },
                status: 200
            });
        }

        const batchId: string = batch.batch_id;
        const cycleId: string = batch.cycle_id;
        const symbols: string[] = Array.isArray(batch.symbols) ? batch.symbols : [];
        const nowMs = Date.now();
        const nowIso = new Date(nowMs).toISOString();

        const expectedClosed = {
            "1h": expectedLatestClosedTimeMs("1h", nowMs),
            "4h": expectedLatestClosedTimeMs("4h", nowMs),
            "1d": expectedLatestClosedTimeMs("1d", nowMs)
        };

        // 2. Bulk load funding rates & HTF cache states for the entire batch
        const [{ data: symRows }, { data: tfRows }] = await Promise.all([
            supabase.from("scanner_symbols").select("symbol, funding_rate").in("symbol", symbols),
            supabase.from("scanner_tf_state")
                .select("symbol, timeframe_code, closed_candle_time, payload_json")
                .in("symbol", symbols)
                .in("timeframe_code", ["1h", "4h", "1d"])
        ]);

        const fundingMap = new Map<string, number | null>(
            (symRows ?? []).map((r: any) => [r.symbol, r.funding_rate !== null && r.funding_rate !== undefined ? Number(r.funding_rate) : null])
        );
        const tfCacheBySymbol = new Map<string, Map<string, any>>();
        for (const r of (tfRows ?? [])) {
            if (!tfCacheBySymbol.has(r.symbol)) tfCacheBySymbol.set(r.symbol, new Map());
            tfCacheBySymbol.get(r.symbol)!.set(r.timeframe_code, r);
        }

        let successCount = 0;
        let failCount = 0;
        let lastError: string | null = null;
        let totalReusedHtf = 0;
        const tfUpserts: any[] = [];
        const insertedSignalIds: string[] = [];

        // 3. Process batch symbols with bounded concurrency of 2
        for (let i = 0; i < symbols.length; i += 2) {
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
                    await supabase.from("scanner_symbols").update({
                        overall_status: "FAILED",
                        last_error: lastError,
                        updated_at: nowIso
                    }).eq("symbol", sym);
                    continue;
                }

                const { analysis, reusedHtfCount } = res.value;
                totalReusedHtf += reusedHtfCount;

                // Queue scanner_tf_state upserts for freshly analyzed TFs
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
                await supabase.from("scanner_symbols").update({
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
                }).eq("symbol", sym);

                // Persist confirmed 10-gate signals idempotently
                if (analysis.allGatesPassed && analysis.decision !== "NO_TRADE") {
                    const dedupeKey = `${sym}_${analysis.timeframe}_${analysis.decision}_${analysis.candleConfirmationTime}`;
                    const { data: insertedRows, error: sigErr } = await supabase
                        .from("trading_signals")
                        .upsert({
                            symbol: sym,
                            direction: analysis.decision,
                            entry_timeframe: analysis.timeframe,
                            entry_price: analysis.entryPrice,
                            stop_loss: analysis.stopLoss,
                            tp1: analysis.tp1,
                            tp2: analysis.tp2,
                            tp3: analysis.tp3,
                            net_rr_tp1: analysis.netRrTp1,
                            net_rr_tp2: analysis.netRrTp2,
                            confidence_score: analysis.confluenceScore,
                            signal_quality: analysis.signalQuality,
                            regime: analysis.regime,
                            candle_confirmation_time_ms: analysis.candleConfirmationTime,
                            expires_at_ms: analysis.candleConfirmationTime + 4 * 15 * 60 * 1000,
                            dedupe_key: dedupeKey
                        }, { onConflict: "dedupe_key", ignoreDuplicates: true })
                        .select("signal_id");

                    if (!sigErr && Array.isArray(insertedRows)) {
                        for (const row of insertedRows) {
                            if (row?.signal_id) insertedSignalIds.push(row.signal_id);
                        }
                    }
                }

                successCount++;
            }
        }

        // 4. Bulk upsert freshly analyzed TF state rows
        if (tfUpserts.length > 0) {
            const { error: tfUpErr } = await supabase
                .from("scanner_tf_state")
                .upsert(tfUpserts, { onConflict: "symbol,timeframe_code" });
            if (tfUpErr) {
                lastError = `scanner_tf_state upsert warning: ${tfUpErr.message}`;
            }
        }

        // 5. Complete the batch atomically via RPC
        const { error: completeErr } = await supabase.rpc("complete_scanner_batch", {
            p_batch_id: batchId,
            p_success_count: successCount,
            p_failed_count: failCount,
            p_error_message: lastError
        });
        if (completeErr) {
            throw new Error(`complete_scanner_batch RPC failed: ${completeErr.message}`);
        }

        // 6. Trigger fcm-notifier if new confirmed signals were inserted
        const backgroundTasks: Promise<unknown>[] = [];
        if (insertedSignalIds.length > 0) {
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

        // 7. Self-chain to next queued batch so all batches complete automatically
        let chained = false;
        if (chainDepth < 100) {
            const { count: remainingQueued } = await supabase
                .from("scanner_batches")
                .select("batch_id", { count: "exact", head: true })
                .eq("status", "QUEUED");

            if ((remainingQueued ?? 0) > 0) {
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
            await Promise.race([joined, new Promise((r) => setTimeout(r, 800))]);
        }

        return new Response(JSON.stringify({
            success: true,
            batchId,
            cycleId,
            symbolsProcessed: symbols.length,
            successCount,
            failCount,
            reusedHtfCount: totalReusedHtf,
            signalsInserted: insertedSignalIds.length,
            chainedNextWorker: chained
        }), {
            headers: { "Content-Type": "application/json" },
            status: 200
        });
    } catch (err: any) {
        return new Response(JSON.stringify({ error: err.message }), {
            headers: { "Content-Type": "application/json" },
            status: 500
        });
    }
});
