import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";
import { fetchBinanceUsdtPerps } from "../_shared/binance.ts";
import { expectedLatestClosedTimeMs } from "../_shared/validator.ts";

function scheduleBackground(promise: Promise<unknown>) {
    const rt = (globalThis as any).EdgeRuntime;
    if (rt && typeof rt.waitUntil === "function") {
        rt.waitUntil(promise);
    }
}

async function triggerWorkers(
    supabaseUrl: string,
    serviceKey: string,
    workerCount: number,
    cycleId: string
): Promise<number> {
    const url = `${supabaseUrl}/functions/v1/scanner-worker`;
    const tasks = Array.from({ length: workerCount }, (_, idx) =>
        fetch(url, {
            method: "POST",
            headers: {
                "Content-Type": "application/json",
                "Authorization": `Bearer ${serviceKey}`,
                "apikey": serviceKey
            },
            body: JSON.stringify({ cycleId, chainDepth: 0, slot: idx }),
            signal: AbortSignal.timeout(8000)
        }).catch(() => null)
    );
    const race = Promise.allSettled(tasks);
    scheduleBackground(race);
    // Give network stack 1200ms to flush requests before response completes
    await Promise.race([race, new Promise((r) => setTimeout(r, 1200))]);
    return workerCount;
}

Deno.serve(async (req) => {
    try {
        const supabaseUrl = Deno.env.get("SUPABASE_URL");
        const supabaseServiceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
        if (!supabaseUrl || !supabaseServiceKey) {
            return new Response(JSON.stringify({ error: "Missing Supabase environment variables" }), {
                status: 500,
                headers: { "Content-Type": "application/json" }
            });
        }

        if (!(await isServiceRoleAuthorized(req, supabaseUrl, supabaseServiceKey))) {
            return new Response(JSON.stringify({ error: "Unauthorized: service_role authorization required" }), {
                status: 401,
                headers: { "Content-Type": "application/json" }
            });
        }

        let body: { force?: boolean; maxWorkers?: number } = {};
        try {
            if (req.method === "POST") {
                const raw = await req.text();
                if (raw.trim().length > 0) body = JSON.parse(raw);
            }
        } catch {
            // Ignore empty/malformed JSON body
        }

        const force = body.force === true;
        const maxWorkers = Math.max(1, Math.min(5, Number(body.maxWorkers ?? 3) || 3));
        const supabase = createClient(supabaseUrl, supabaseServiceKey);
        const nowMs = Date.now();
        const latest15mClosedMs = expectedLatestClosedTimeMs("15m", nowMs);

        // 1. Check for in-flight or very recent cycles to prevent redundant overlap
        if (!force) {
            const { data: latestCycle } = await supabase
                .from("scanner_cycles")
                .select("cycle_id, status, started_at, completed_at")
                .order("started_at", { ascending: false })
                .limit(1)
                .maybeSingle();

            if (latestCycle) {
                const startedMs = Date.parse(latestCycle.started_at);
                const ageMs = Number.isFinite(startedMs) ? nowMs - startedMs : Infinity;

                if (latestCycle.status === "PROCESSING" && ageMs < 4 * 60 * 1000) {
                    const { count: queuedCount } = await supabase
                        .from("scanner_batches")
                        .select("batch_id", { count: "exact", head: true })
                        .eq("cycle_id", latestCycle.cycle_id)
                        .eq("status", "QUEUED");

                    if ((queuedCount ?? 0) > 0) {
                        await triggerWorkers(supabaseUrl, supabaseServiceKey, Math.min(maxWorkers, queuedCount ?? 1), latestCycle.cycle_id);
                    }
                    return new Response(JSON.stringify({
                        skipped: true,
                        reason: "Cycle already in progress",
                        cycleId: latestCycle.cycle_id,
                        queuedBatches: queuedCount ?? 0
                    }), { headers: { "Content-Type": "application/json" }, status: 200 });
                }

                if (latestCycle.status === "COMPLETED" && ageMs < 4 * 60 * 1000 && startedMs > latest15mClosedMs) {
                    return new Response(JSON.stringify({
                        skipped: true,
                        reason: "Latest 15m closed candle cycle already completed",
                        cycleId: latestCycle.cycle_id
                    }), { headers: { "Content-Type": "application/json" }, status: 200 });
                }
            }
        }

        // 2. Fetch eligible USD-M perpetuals from Binance
        const perps = await fetchBinanceUsdtPerps();
        if (perps.length === 0) {
            return new Response(JSON.stringify({ error: "No eligible USDT-M perpetuals fetched from Binance" }), {
                status: 502,
                headers: { "Content-Type": "application/json" }
            });
        }

        // 3. Upsert symbol registry in bulk chunks of 100
        const nowIso = new Date(nowMs).toISOString();
        const symbolRows = perps.map((p) => ({
            symbol: p.symbol,
            base_asset: p.baseAsset,
            quote_asset: p.quoteAsset,
            is_active: true,
            quote_volume_24h: p.quoteVolume24h,
            funding_rate: p.fundingRate,
            mark_price: p.lastPrice,
            updated_at: nowIso
        }));

        for (let i = 0; i < symbolRows.length; i += 100) {
            const chunk = symbolRows.slice(i, i + 100);
            const { error: upErr } = await supabase.from("scanner_symbols").upsert(chunk, { onConflict: "symbol" });
            if (upErr) throw new Error(`scanner_symbols upsert failed: ${upErr.message}`);
        }

        // 4. Create logical cycle
        const { data: cycle, error: cycleErr } = await supabase
            .from("scanner_cycles")
            .insert({
                total_symbols: perps.length,
                status: "PROCESSING"
            })
            .select()
            .single();

        if (cycleErr || !cycle) {
            throw new Error(`Failed to create cycle: ${cycleErr?.message}`);
        }

        // 5. Chunk symbols into batches of 8
        const batchSize = 8;
        const symbols = perps.map((p) => p.symbol);
        const batchesToInsert = [];
        for (let i = 0; i < symbols.length; i += batchSize) {
            batchesToInsert.push({
                cycle_id: cycle.cycle_id,
                symbols: symbols.slice(i, i + batchSize),
                status: "QUEUED"
            });
        }

        const { error: batchErr } = await supabase.from("scanner_batches").insert(batchesToInsert);
        if (batchErr) {
            throw new Error(`Failed to insert batches: ${batchErr.message}`);
        }

        await supabase.from("scanner_execution_logs").insert({
            cycle_id: cycle.cycle_id,
            level: "INFO",
            message: `Dispatched global MTF scan cycle across ${perps.length} symbols (${batchesToInsert.length} batches)`,
            details: { totalSymbols: perps.length, totalBatches: batchesToInsert.length, latest15mClosedMs }
        });

        // 6. Kick off initial workers (which will self-chain remaining batches)
        const kicked = await triggerWorkers(
            supabaseUrl,
            supabaseServiceKey,
            Math.min(maxWorkers, batchesToInsert.length),
            cycle.cycle_id
        );

        return new Response(JSON.stringify({
            success: true,
            cycleId: cycle.cycle_id,
            totalSymbols: perps.length,
            totalBatches: batchesToInsert.length,
            workersTriggered: kicked
        }), { headers: { "Content-Type": "application/json" }, status: 200 });
    } catch (err: any) {
        return new Response(JSON.stringify({ error: err.message }), {
            status: 500,
            headers: { "Content-Type": "application/json" }
        });
    }
});
