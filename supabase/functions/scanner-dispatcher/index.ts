import { createClient } from "npm:@supabase/supabase-js@2";
import { authorizeDispatcherCaller } from "../_shared/auth.ts";
import { fetchBinanceUsdtPerps } from "../_shared/binance.ts";
import { expectedLatestClosedTimeMs } from "../_shared/validator.ts";

const BATCH_SIZE = 6;
const DEFAULT_MAX_WORKERS = 3;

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
    if (workerCount <= 0) return 0;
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
    await Promise.race([race, new Promise((r) => setTimeout(r, 1200))]);
    return workerCount;
}

Deno.serve(async (req) => {
    const supabaseUrl = Deno.env.get("SUPABASE_URL");
    const supabaseServiceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
    const dispatcherId = `dispatcher_${crypto.randomUUID().slice(0, 8)}`;
    let acquiredNewLock = false;
    let createdCycleId: string | null = null;
    let supabase: ReturnType<typeof createClient> | null = null;

    try {
        if (!supabaseUrl || !supabaseServiceKey) {
            return new Response(JSON.stringify({ error: "Missing Supabase environment variables" }), {
                status: 500,
                headers: { "Content-Type": "application/json" }
            });
        }

        const auth = await authorizeDispatcherCaller(req, supabaseUrl, supabaseServiceKey);
        if (!auth.authorized) {
            return new Response(JSON.stringify({ error: "Unauthorized: valid service_role or project client key required" }), {
                status: 401,
                headers: { "Content-Type": "application/json" }
            });
        }

        let body: { force?: boolean; maxWorkers?: number; triggerSource?: string } = {};
        try {
            if (req.method === "POST") {
                const raw = await req.text();
                if (raw.trim().length > 0) body = JSON.parse(raw);
            }
        } catch {
            // Ignore empty/malformed JSON body
        }

        // Only service_role callers may force-bypass the 210s cooldown lock
        const force = auth.role === "service_role" && body.force === true;
        const maxWorkers = Math.max(1, Math.min(4, Number(body.maxWorkers ?? DEFAULT_MAX_WORKERS) || DEFAULT_MAX_WORKERS));
        const triggerSource = auth.role === "service_role"
            ? (body.triggerSource ?? "pg_cron").slice(0, 40)
            : "android_client";
        supabase = createClient(supabaseUrl, supabaseServiceKey);
        const nowMs = Date.now();
        const nowIso = new Date(nowMs).toISOString();
        const latest15mClosedMs = expectedLatestClosedTimeMs("15m", nowMs);

        // 1. Acquire DB-backed distributed scheduler lock or recover interrupted/stale cycles
        const { data: lockRows, error: lockErr } = await supabase.rpc("acquire_scanner_cycle_or_recover", {
            p_dispatcher_id: dispatcherId,
            p_lease_seconds: 90,
            p_stale_cycle_seconds: 360,
            p_force: force
        });
        if (lockErr) {
            throw new Error(`acquire_scanner_cycle_or_recover RPC failed: ${lockErr.message}`);
        }

        const lockDecision = Array.isArray(lockRows) && lockRows.length > 0 ? lockRows[0] : null;
        if (!lockDecision) {
            throw new Error("acquire_scanner_cycle_or_recover returned empty result");
        }

        if (lockDecision.action === "SKIP_LOCKED" || lockDecision.action === "SKIP_RECENT") {
            return new Response(JSON.stringify({
                skipped: true,
                action: lockDecision.action,
                cycleId: lockDecision.active_cycle_id,
                latestCycleStatus: lockDecision.latest_cycle_status
            }), { headers: { "Content-Type": "application/json" }, status: 200 });
        }

        if (lockDecision.action === "RESUME_ACTIVE" && lockDecision.active_cycle_id) {
            const pendingCount = Number(lockDecision.queued_batches ?? 0) + Number(lockDecision.retry_batches ?? 0);
            const workersToWake = pendingCount > 0 ? Math.min(maxWorkers, pendingCount) : 0;
            if (workersToWake > 0) {
                await triggerWorkers(supabaseUrl, supabaseServiceKey, workersToWake, lockDecision.active_cycle_id);
            }
            scheduleBackground(
                fetch(`${supabaseUrl}/functions/v1/fcm-notifier`, {
                    method: "POST",
                    headers: {
                        "Content-Type": "application/json",
                        "Authorization": `Bearer ${supabaseServiceKey}`,
                        "apikey": supabaseServiceKey
                    },
                    body: JSON.stringify({ mode: "retry_flush" }),
                    signal: AbortSignal.timeout(8000)
                }).catch(() => null)
            );
            if ((lockDecision.expired_leases ?? 0) > 0) {
                await supabase.from("scanner_execution_logs").insert({
                    cycle_id: lockDecision.active_cycle_id,
                    level: "WARN",
                    message: `Dispatcher recovered ${lockDecision.expired_leases} expired worker leases and re-triggered ${workersToWake} workers`,
                    details: lockDecision
                });
            }
            return new Response(JSON.stringify({
                resumed: true,
                action: lockDecision.action,
                cycleId: lockDecision.active_cycle_id,
                queuedBatches: lockDecision.queued_batches,
                retryBatches: lockDecision.retry_batches,
                expiredLeases: lockDecision.expired_leases,
                workersTriggered: workersToWake
            }), { headers: { "Content-Type": "application/json" }, status: 200 });
        }

        acquiredNewLock = true;

        // 2. Dynamically discover ALL active Binance USD-M USDT perpetuals (no hardcoded universe cap)
        const perps = await fetchBinanceUsdtPerps();
        if (perps.length === 0) {
            await supabase
                .from("scanner_scheduler_lock")
                .update({ locked_by: null, lease_expires_at: null, active_cycle_id: null, updated_at: nowIso })
                .eq("lock_name", "global_mtf_5m")
                .eq("locked_by", dispatcherId);
            acquiredNewLock = false;

            return new Response(JSON.stringify({ error: "No eligible USDT-M perpetuals fetched from Binance" }), {
                status: 502,
                headers: { "Content-Type": "application/json" }
            });
        }

        // 3. Upsert active symbol registry and mark any delisted/inactive symbols false
        const activeSymbolSet = new Set(perps.map((p) => p.symbol));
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

        const { data: existingActiveRows } = await supabase
            .from("scanner_symbols")
            .select("symbol")
            .eq("is_active", true);
        const delistedSymbols = (existingActiveRows ?? [])
            .map((r: any) => r.symbol)
            .filter((sym: string) => !activeSymbolSet.has(sym));
        for (let i = 0; i < delistedSymbols.length; i += 100) {
            await supabase
                .from("scanner_symbols")
                .update({ is_active: false, updated_at: nowIso })
                .in("symbol", delistedSymbols.slice(i, i + 100));
        }

        // 4. Create cycle with full batch tracking metadata
        const symbols = perps.map((p) => p.symbol);
        const totalBatches = Math.ceil(symbols.length / BATCH_SIZE);
        const expiresAtIso = new Date(nowMs + 6 * 60 * 1000).toISOString();

        const { data: cycle, error: cycleErr } = await supabase
            .from("scanner_cycles")
            .insert({
                total_symbols: perps.length,
                universe_count: perps.length,
                total_batches: totalBatches,
                pending_batches: totalBatches,
                completed_batches: 0,
                failed_batches: 0,
                completed_symbols: 0,
                failed_symbols: 0,
                heartbeat_at: nowIso,
                expires_at: expiresAtIso,
                trigger_source: triggerSource,
                engine_version: "v2-parity",
                status: "PROCESSING"
            })
            .select()
            .single();

        if (cycleErr || !cycle) {
            throw new Error(`Failed to create cycle: ${cycleErr?.message}`);
        }
        createdCycleId = cycle.cycle_id;

        await supabase
            .from("scanner_scheduler_lock")
            .update({
                active_cycle_id: cycle.cycle_id,
                lease_expires_at: expiresAtIso,
                updated_at: nowIso
            })
            .eq("lock_name", "global_mtf_5m")
            .eq("locked_by", dispatcherId);

        // 5. Chunk symbols into small indexed batches respecting Supabase free-tier worker budget
        const batchesToInsert = [];
        for (let i = 0, batchIdx = 0; i < symbols.length; i += BATCH_SIZE, batchIdx++) {
            batchesToInsert.push({
                cycle_id: cycle.cycle_id,
                batch_index: batchIdx,
                symbols: symbols.slice(i, i + BATCH_SIZE),
                status: "QUEUED",
                max_retries: 3
            });
        }

        for (let i = 0; i < batchesToInsert.length; i += 100) {
            const { error: batchErr } = await supabase
                .from("scanner_batches")
                .insert(batchesToInsert.slice(i, i + 100));
            if (batchErr) {
                throw new Error(`Failed to insert batches: ${batchErr.message}`);
            }
        }
        acquiredNewLock = false;

        await supabase.from("scanner_execution_logs").insert({
            cycle_id: cycle.cycle_id,
            level: "INFO",
            message: `Dispatched global MTF v2 scan cycle across ${perps.length} active USD-M USDT perpetuals (${totalBatches} batches x ${BATCH_SIZE})`,
            details: {
                dispatcherId,
                triggerSource,
                engineVersion: "v2-parity",
                totalSymbols: perps.length,
                delistedMarkedInactive: delistedSymbols.length,
                totalBatches,
                batchSize: BATCH_SIZE,
                maxWorkers,
                latest15mClosedMs
            }
        });

        // 6. Trigger bounded initial workers (self-chaining handles the queue)
        const kicked = await triggerWorkers(
            supabaseUrl,
            supabaseServiceKey,
            Math.min(maxWorkers, totalBatches),
            cycle.cycle_id
        );

        scheduleBackground(
            fetch(`${supabaseUrl}/functions/v1/price-watcher`, {
                method: "POST",
                headers: {
                    "Content-Type": "application/json",
                    "Authorization": `Bearer ${supabaseServiceKey}`,
                    "apikey": supabaseServiceKey
                },
                body: JSON.stringify({ triggerSource: "scanner-dispatcher" }),
                signal: AbortSignal.timeout(8000)
            }).catch(() => null)
        );

        return new Response(JSON.stringify({
            success: true,
            action: "START_NEW",
            cycleId: cycle.cycle_id,
            engineVersion: "v2-parity",
            totalSymbols: perps.length,
            totalBatches,
            batchSize: BATCH_SIZE,
            workersTriggered: kicked
        }), { headers: { "Content-Type": "application/json" }, status: 200 });
    } catch (err: any) {
        if (supabase && acquiredNewLock) {
            const cleanupIso = new Date().toISOString();
            if (createdCycleId) {
                await supabase
                    .from("scanner_cycles")
                    .update({
                        status: "FAILED",
                        completed_at: cleanupIso,
                        pending_batches: 0,
                        error_summary: err?.message ?? String(err)
                    })
                    .eq("cycle_id", createdCycleId)
                    .then(() => null, () => null);
            }
            await supabase
                .from("scanner_scheduler_lock")
                .update({ locked_by: null, lease_expires_at: null, active_cycle_id: null, updated_at: cleanupIso })
                .eq("lock_name", "global_mtf_5m")
                .eq("locked_by", dispatcherId)
                .then(() => null, () => null);
        }
        return new Response(JSON.stringify({ error: err?.message ?? String(err) }), {
            status: 500,
            headers: { "Content-Type": "application/json" }
        });
    }
});
