import { createClient } from "npm:@supabase/supabase-js@2";
import { authorizeDispatcherCaller, buildInternalServiceHeaders } from "../_shared/auth.ts";
import { fetchBinanceUsdtPerps } from "../_shared/binance.ts";
import {
    raceWorkerInvocationsWithWindow,
    summarizeBatchStates,
    type DurableBatchStateCounts,
    type WorkerDispatchSummary
} from "../_shared/dispatcherStats.ts";
import { createFunctionLogger, persistExecutionLog, sanitizeLogMessage } from "../_shared/logger.ts";
import {
    resolveActiveEngineGroups,
    resolveCycleEngineVersionLabel,
    type EngineId,
    type EngineJobDescriptor
} from "../_shared/engineRouter.ts";
import { expectedLatestClosedTimeMs } from "../_shared/validator.ts";

const BATCH_SIZE = 24;
const DEFAULT_MAX_WORKERS = 3;

function scheduleBackground(promise: Promise<unknown>) {
    const rt = (globalThis as any).EdgeRuntime;
    if (rt && typeof rt.waitUntil === "function") {
        rt.waitUntil(promise);
    }
}

async function invokeInternalEdgeFunction(params: {
    supabaseUrl: string;
    serviceKey: string;
    functionName: string;
    body: Record<string, unknown>;
    logger: ReturnType<typeof createFunctionLogger>;
    operation: string;
    supabase: ReturnType<typeof createClient> | null;
    cycleId?: string | null;
    timeoutMs?: number;
    suppressTimeoutErrorLog?: boolean;
}): Promise<{ ok: boolean; status: number | null; errorMessage?: string }> {
    const targetUrl = `${params.supabaseUrl}/functions/v1/${params.functionName}`;
    try {
        const resp = await fetch(targetUrl, {
            method: "POST",
            headers: buildInternalServiceHeaders(params.serviceKey, params.logger.requestId),
            body: JSON.stringify(params.body),
            signal: AbortSignal.timeout(params.timeoutMs ?? 8000)
        });
        const respBody = await resp.text().catch(() => "");
        if (!resp.ok) {
            const entry = params.logger.error(
                params.operation,
                "INTERNAL_EDGE_HTTP_ERROR",
                `${params.functionName} returned HTTP ${resp.status}: ${respBody.slice(0, 240)}`,
                { httpStatus: resp.status, details: { targetFunction: params.functionName, cycleId: params.cycleId ?? null } }
            );
            await persistExecutionLog(params.supabase, {
                cycleId: params.cycleId ?? null,
                level: "ERROR",
                entry
            });
            return { ok: false, status: resp.status, errorMessage: entry.message };
        }
        return { ok: true, status: resp.status };
    } catch (err: any) {
        const errName = String(err?.name ?? "");
        const errMsg = sanitizeLogMessage(err);
        const isTimeout = errName === "TimeoutError" || errName === "AbortError" || /timed out|aborted/i.test(errMsg);
        if (params.suppressTimeoutErrorLog && isTimeout) {
            params.logger.info(
                params.operation,
                `${params.functionName} async trigger still running past client wait window`,
                { httpStatus: 202, details: { targetFunction: params.functionName, cycleId: params.cycleId ?? null } }
            );
            return { ok: true, status: 202 };
        }
        const entry = params.logger.error(
            params.operation,
            "INTERNAL_EDGE_FETCH_FAILED",
            `${params.functionName} request failed: ${errMsg}`,
            { httpStatus: 502, details: { targetFunction: params.functionName, cycleId: params.cycleId ?? null } }
        );
        await persistExecutionLog(params.supabase, {
            cycleId: params.cycleId ?? null,
            level: "ERROR",
            entry
        });
        return { ok: false, status: null, errorMessage: entry.message };
    }
}

async function loadDurableBatchStates(
    supabase: ReturnType<typeof createClient>,
    cycleId: string,
    logger: ReturnType<typeof createFunctionLogger>
): Promise<DurableBatchStateCounts | null> {
    const { data, error } = await supabase
        .from("scanner_batches")
        .select("status")
        .eq("cycle_id", cycleId);
    if (error) {
        logger.warn("query_batch_states", "BATCH_STATE_QUERY_WARN", error.message, {
            details: { cycleId }
        });
        return null;
    }
    return summarizeBatchStates(data);
}

async function triggerWorkers(params: {
    supabaseUrl: string;
    serviceKey: string;
    workerCount: number;
    cycleId: string;
    activeEngines?: EngineId[];
    engineJobs?: EngineJobDescriptor[];
    logger: ReturnType<typeof createFunctionLogger>;
    supabase: ReturnType<typeof createClient>;
}): Promise<WorkerDispatchSummary> {
    if (params.workerCount <= 0) {
        return {
            attempted: 0,
            accepted: 0,
            inFlight: 0,
            completed: 0,
            failed: 0,
            outcomes: []
        };
    }

    const tasks = Array.from({ length: params.workerCount }, (_, idx) =>
        invokeInternalEdgeFunction({
            supabaseUrl: params.supabaseUrl,
            serviceKey: params.serviceKey,
            functionName: "scanner-worker",
            body: {
                cycleId: params.cycleId,
                chainDepth: 0,
                slot: idx,
                activeEngines: params.activeEngines ?? ["ATLAS"],
                engineJobs: params.engineJobs ?? []
            },
            logger: params.logger,
            operation: "trigger_worker",
            supabase: params.supabase,
            cycleId: params.cycleId,
            timeoutMs: 30_000,
            suppressTimeoutErrorLog: true
        })
    );

    const { summary, backgroundPromise } = await raceWorkerInvocationsWithWindow(tasks, 1500);
    scheduleBackground(backgroundPromise);
    return summary;
}

Deno.serve(async (req) => {
    const logger = createFunctionLogger("scanner-dispatcher", req);
    const supabaseUrl = (Deno.env.get("SUPABASE_URL") ?? "").trim().replace(/\/+$/, "");
    const supabaseServiceKey = (Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "").trim();
    const dispatcherId = `dispatcher_${crypto.randomUUID().slice(0, 8)}`;
    let acquiredNewLock = false;
    let createdCycleId: string | null = null;
    let supabase: ReturnType<typeof createClient> | null = null;

    try {
        if (!supabaseUrl || !supabaseServiceKey) {
            logger.error("env_check", "MISSING_ENV_VARS", "Missing SUPABASE_URL or SUPABASE_SERVICE_ROLE_KEY", {
                httpStatus: 500
            });
            return new Response(JSON.stringify({
                error: "Missing Supabase environment variables",
                requestId: logger.requestId,
                executionId: logger.executionId
            }), {
                status: 500,
                headers: logger.responseHeaders()
            });
        }

        const auth = await authorizeDispatcherCaller(req, supabaseUrl, supabaseServiceKey);
        if (!auth.authorized) {
            const hasAuthHeader = Boolean(req.headers.get("authorization") ?? req.headers.get("Authorization"));
            const hasApiKeyHeader = Boolean(req.headers.get("apikey") ?? req.headers.get("x-api-key"));
            logger.warn(
                "authorize_caller",
                "UNAUTHORIZED_CALLER",
                "Rejected scanner-dispatcher caller: valid service_role or project client key required",
                {
                    httpStatus: 401,
                    details: {
                        method: req.method,
                        hasAuthHeader,
                        hasApiKeyHeader
                    }
                }
            );
            return new Response(JSON.stringify({
                error: "Unauthorized: valid service_role or project client key required",
                requestId: logger.requestId,
                executionId: logger.executionId
            }), {
                status: 401,
                headers: logger.responseHeaders()
            });
        }

        let body: { force?: boolean; maxWorkers?: number; triggerSource?: string; localOnly?: boolean } = {};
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

        // 0. External Offload Delegation: forward scan trigger directly to Deno Deploy runner when configured
        const externalRunnerUrl = (Deno.env.get("EXTERNAL_RUNNER_URL") ?? "").trim().replace(/\/+$/, "");
        const externalRunnerSecret = (Deno.env.get("EXTERNAL_RUNNER_SECRET") ?? "").trim();
        if (externalRunnerUrl && body.localOnly !== true) {
            const headers = buildInternalServiceHeaders(supabaseServiceKey, logger.requestId);
            if (externalRunnerSecret) {
                headers["x-external-runner-secret"] = externalRunnerSecret;
            }
            const extTask = fetch(`${externalRunnerUrl}/run`, {
                method: "POST",
                headers,
                body: JSON.stringify({ force, triggerSource }),
                signal: AbortSignal.timeout(12_000)
            });

            try {
                const extResp = await Promise.race([
                    extTask,
                    new Promise<null>((r) => setTimeout(() => r(null), 2000))
                ]);
                if (extResp === null) {
                    scheduleBackground(extTask.then((r) => r.body?.cancel?.()).catch(() => {}));
                    logger.info("delegate_external_runner", "Delegated scan cycle asynchronously to external runner", {
                        httpStatus: 202,
                        details: { triggerSource, force }
                    });
                    return new Response(JSON.stringify({
                        success: true,
                        delegated: true,
                        target: "external_runner",
                        inFlight: true,
                        requestId: logger.requestId,
                        executionId: logger.executionId
                    }), { headers: logger.responseHeaders(), status: 200 });
                }

                const extBody = await extResp.text().catch(() => "");
                if (extResp.ok) {
                    let parsed: any = null;
                    try { parsed = extBody ? JSON.parse(extBody) : null; } catch { /* ignore */ }
                    logger.info("delegate_external_runner", "External runner completed delegated scan cycle", {
                        httpStatus: 200,
                        details: { triggerSource, cycleId: parsed?.cycleId ?? null }
                    });
                    return new Response(JSON.stringify({
                        success: true,
                        delegated: true,
                        target: "external_runner",
                        ...(parsed && typeof parsed === "object" ? parsed : {}),
                        requestId: logger.requestId,
                        executionId: logger.executionId
                    }), { headers: logger.responseHeaders(), status: 200 });
                }

                logger.warn("delegate_external_runner", "EXTERNAL_RUNNER_HTTP_FALLBACK", `External runner returned HTTP ${extResp.status}; falling back cleanly to local batches`, {
                    httpStatus: extResp.status
                });
            } catch (extErr) {
                logger.warn("delegate_external_runner", "EXTERNAL_RUNNER_FETCH_FALLBACK", `External runner unreachable (${sanitizeLogMessage(extErr)}); falling back cleanly to local batches`, {
                    httpStatus: 502
                });
            }
        }

        // Prevent duplicate Supabase batch churn when an external runner already completed recently
        // with all currently active engines (never skip if TRITON/ORION is active but missing from that cycle).
        if (!force && triggerSource === "pg_cron") {
            const externalGuardFloorIso = new Date(nowMs - 20 * 60 * 1000).toISOString();
            const [recentExtRes, activeGroupCheck] = await Promise.all([
                supabase
                    .from("scanner_cycles")
                    .select("cycle_id,trigger_source,status,started_at,active_engines")
                    .eq("status", "COMPLETED")
                    .or("trigger_source.like.deno_%,trigger_source.like.vercel_%,trigger_source.like.github_%,trigger_source.like.external_%")
                    .gte("started_at", externalGuardFloorIso)
                    .order("started_at", { ascending: false })
                    .limit(1),
                resolveActiveEngineGroups(supabase)
            ]);
            let recentExternalRows: any[] | null = recentExtRes.data as any[] | null;
            if (recentExtRes.error && /column .*active_engines.* does not exist/i.test(recentExtRes.error.message)) {
                const legacyExtRes = await supabase
                    .from("scanner_cycles")
                    .select("cycle_id,trigger_source,status,started_at")
                    .eq("status", "COMPLETED")
                    .or("trigger_source.like.deno_%,trigger_source.like.vercel_%,trigger_source.like.github_%,trigger_source.like.external_%")
                    .gte("started_at", externalGuardFloorIso)
                    .order("started_at", { ascending: false })
                    .limit(1);
                recentExternalRows = legacyExtRes.data as any[] | null;
            }

            const recentCycle = Array.isArray(recentExternalRows) && recentExternalRows.length > 0
                ? recentExternalRows[0]
                : null;
            const recentEngines = Array.isArray(recentCycle?.active_engines)
                ? recentCycle.active_engines.map((e: unknown) => String(e).toUpperCase())
                : [];
            const coversAllActiveEngines = recentCycle !== null && activeGroupCheck.activeEngines.every((eng) =>
                recentEngines.includes(eng)
            );

            if (recentCycle && coversAllActiveEngines) {
                logger.info("dispatch_skipped", "Skipped pg_cron dispatch because external runner is active", {
                    httpStatus: 200,
                    details: {
                        recentExternalCycleId: recentCycle.cycle_id,
                        recentTrigger: recentCycle.trigger_source,
                        activeEngines: activeGroupCheck.activeEngines
                    }
                });
                return new Response(JSON.stringify({
                    skipped: true,
                    action: "EXTERNAL_RUNNER_ACTIVE",
                    cycleId: recentCycle.cycle_id,
                    requestId: logger.requestId,
                    executionId: logger.executionId
                }), { headers: logger.responseHeaders(), status: 200 });
            }
        }

        // 1. Acquire DB-backed distributed scheduler lock or recover interrupted/stale cycles
        const { data: lockRows, error: lockErr } = await supabase.rpc("acquire_scanner_cycle_or_recover", {
            p_dispatcher_id: dispatcherId,
            p_lease_seconds: 90,
            p_stale_cycle_seconds: 360,
            p_force: force
        });
        if (lockErr) {
            const entry = logger.error(
                "acquire_cycle_lock",
                "RPC_ACQUIRE_CYCLE_FAILED",
                `acquire_scanner_cycle_or_recover RPC failed: ${lockErr.message}`,
                { httpStatus: 500, details: { pgCode: lockErr.code ?? null, triggerSource, callerRole: auth.role } }
            );
            await persistExecutionLog(supabase, { level: "ERROR", entry });
            throw new Error(`acquire_scanner_cycle_or_recover RPC failed: ${lockErr.message}`);
        }

        const lockDecision = Array.isArray(lockRows) && lockRows.length > 0 ? lockRows[0] : null;
        if (!lockDecision) {
            throw new Error("acquire_scanner_cycle_or_recover returned empty result");
        }

        if (lockDecision.action === "SKIP_LOCKED" || lockDecision.action === "SKIP_RECENT") {
            logger.info("dispatch_skipped", `Dispatcher skipped (${lockDecision.action})`, {
                httpStatus: 200,
                details: { action: lockDecision.action, cycleId: lockDecision.active_cycle_id, callerRole: auth.role }
            });
            return new Response(JSON.stringify({
                skipped: true,
                action: lockDecision.action,
                cycleId: lockDecision.active_cycle_id,
                latestCycleStatus: lockDecision.latest_cycle_status,
                requestId: logger.requestId,
                executionId: logger.executionId
            }), { headers: logger.responseHeaders(), status: 200 });
        }

        if (lockDecision.action === "RESUME_ACTIVE" && lockDecision.active_cycle_id) {
            const pendingCount = Number(lockDecision.queued_batches ?? 0) + Number(lockDecision.retry_batches ?? 0);
            const workersToWake = pendingCount > 0 ? Math.min(maxWorkers, pendingCount) : 0;
            const resumeEngineGroups = await resolveActiveEngineGroups(supabase);
            const workerStats = await triggerWorkers({
                supabaseUrl,
                serviceKey: supabaseServiceKey,
                workerCount: workersToWake,
                cycleId: lockDecision.active_cycle_id,
                activeEngines: resumeEngineGroups.activeEngines,
                engineJobs: resumeEngineGroups.engineJobs,
                logger,
                supabase
            });
            const batchStates = await loadDurableBatchStates(supabase, lockDecision.active_cycle_id, logger);

            scheduleBackground(
                invokeInternalEdgeFunction({
                    supabaseUrl,
                    serviceKey: supabaseServiceKey,
                    functionName: "fcm-notifier",
                    body: { mode: "retry_flush" },
                    logger,
                    operation: "trigger_fcm_retry_flush",
                    supabase,
                    cycleId: lockDecision.active_cycle_id
                })
            );

            if ((lockDecision.expired_leases ?? 0) > 0) {
                const { error: logErr } = await supabase.from("scanner_execution_logs").insert({
                    cycle_id: lockDecision.active_cycle_id,
                    level: "WARN",
                    message: `Dispatcher recovered ${lockDecision.expired_leases} expired worker leases and dispatched ${workerStats.accepted}/${workerStats.attempted} workers`,
                    details: { ...lockDecision, workerStats, batchStates, executionId: logger.executionId, requestId: logger.requestId }
                });
                if (logErr) {
                    logger.error("log_lease_recovery", "EXECUTION_LOG_INSERT_FAILED", logErr.message);
                }
            }

            if (workerStats.attempted > 0 && workerStats.accepted === 0) {
                const entry = logger.error(
                    "resume_active_cycle",
                    "ALL_WORKERS_FAILED",
                    `All ${workerStats.attempted} worker triggers failed while resuming cycle ${lockDecision.active_cycle_id}`,
                    {
                        httpStatus: 502,
                        details: {
                            cycleId: lockDecision.active_cycle_id,
                            workersAttempted: workerStats.attempted,
                            workersAccepted: workerStats.accepted,
                            workersInFlight: workerStats.inFlight,
                            workersCompleted: workerStats.completed,
                            workersFailed: workerStats.failed,
                            batchStates
                        }
                    }
                );
                await persistExecutionLog(supabase, { cycleId: lockDecision.active_cycle_id, level: "ERROR", entry });
                return new Response(JSON.stringify({
                    error: entry.message,
                    resumed: false,
                    action: lockDecision.action,
                    cycleId: lockDecision.active_cycle_id,
                    queuedBatches: lockDecision.queued_batches,
                    retryBatches: lockDecision.retry_batches,
                    expiredLeases: lockDecision.expired_leases,
                    workersAttempted: workerStats.attempted,
                    workersAccepted: workerStats.accepted,
                    workersInFlight: workerStats.inFlight,
                    workersCompleted: workerStats.completed,
                    workersFailed: workerStats.failed,
                    batchStates,
                    requestId: logger.requestId,
                    executionId: logger.executionId
                }), { headers: logger.responseHeaders(), status: 502 });
            }

            logger.info("resume_active_cycle", `Resumed active cycle ${lockDecision.active_cycle_id}`, {
                httpStatus: 200,
                details: {
                    workersAttempted: workerStats.attempted,
                    workersAccepted: workerStats.accepted,
                    workersInFlight: workerStats.inFlight,
                    workersCompleted: workerStats.completed,
                    workersFailed: workerStats.failed,
                    batchStates
                }
            });

            return new Response(JSON.stringify({
                resumed: true,
                action: lockDecision.action,
                cycleId: lockDecision.active_cycle_id,
                queuedBatches: lockDecision.queued_batches,
                retryBatches: lockDecision.retry_batches,
                expiredLeases: lockDecision.expired_leases,
                workersAttempted: workerStats.attempted,
                workersAccepted: workerStats.accepted,
                workersInFlight: workerStats.inFlight,
                workersCompleted: workerStats.completed,
                workersFailed: workerStats.failed,
                batchStates,
                requestId: logger.requestId,
                executionId: logger.executionId
            }), { headers: logger.responseHeaders(), status: 200 });
        }

        acquiredNewLock = true;

        // 2. Dynamically discover ALL active Binance USD-M USDT perpetuals
        const perps = await fetchBinanceUsdtPerps();
        if (perps.length === 0) {
            const { error: unlockErr } = await supabase
                .from("scanner_scheduler_lock")
                .update({ locked_by: null, lease_expires_at: null, active_cycle_id: null, updated_at: nowIso })
                .eq("lock_name", "global_mtf_5m")
                .eq("locked_by", dispatcherId);
            if (unlockErr) {
                logger.error("release_lock_empty_perps", "LOCK_RELEASE_FAILED", unlockErr.message);
            }
            acquiredNewLock = false;

            const entry = logger.error(
                "fetch_binance_universe",
                "EMPTY_PERPS_UNIVERSE",
                "No eligible USDT-M perpetuals fetched from Binance",
                { httpStatus: 502 }
            );
            await persistExecutionLog(supabase, { level: "ERROR", entry });

            return new Response(JSON.stringify({
                error: "No eligible USDT-M perpetuals fetched from Binance",
                requestId: logger.requestId,
                executionId: logger.executionId
            }), {
                status: 502,
                headers: logger.responseHeaders()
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

        const { data: existingActiveRows, error: activeQueryErr } = await supabase
            .from("scanner_symbols")
            .select("symbol")
            .eq("is_active", true);
        if (activeQueryErr) {
            logger.warn("query_active_symbols", "ACTIVE_SYMBOLS_QUERY_WARN", activeQueryErr.message);
        }
        const delistedSymbols = (existingActiveRows ?? [])
            .map((r: any) => r.symbol)
            .filter((sym: string) => !activeSymbolSet.has(sym));
        for (let i = 0; i < delistedSymbols.length; i += 100) {
            const { error: delistErr } = await supabase
                .from("scanner_symbols")
                .update({ is_active: false, updated_at: nowIso })
                .in("symbol", delistedSymbols.slice(i, i + 100));
            if (delistErr) {
                logger.warn("delist_symbols", "SYMBOL_DELIST_UPDATE_WARN", delistErr.message);
            }
        }

        // 4. Resolve active engines (Active-Engine-Driven Cloud Scanning) & create cycle
        const engineGroups = await resolveActiveEngineGroups(supabase);
        const symbols = perps.map((p) => p.symbol);
        const totalBatches = Math.ceil(symbols.length / BATCH_SIZE);
        const expiresAtIso = new Date(nowMs + 6 * 60 * 1000).toISOString();

        const cycleEngineVersionLabel = resolveCycleEngineVersionLabel(
            engineGroups.activeEngines,
            engineGroups.engineJobs
        );

        const baseCycleRow: Record<string, unknown> = {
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
            engine_version: cycleEngineVersionLabel,
            status: "PROCESSING"
        };

        let { data: cycle, error: cycleErr } = await supabase
            .from("scanner_cycles")
            .insert({
                ...baseCycleRow,
                active_engines: engineGroups.activeEngines
            })
            .select()
            .single();

        if (cycleErr && /column .*active_engines.* does not exist/i.test(cycleErr.message)) {
            const retry = await supabase.from("scanner_cycles").insert(baseCycleRow).select().single();
            cycle = retry.data;
            cycleErr = retry.error;
        }

        if (cycleErr || !cycle) {
            throw new Error(`Failed to create cycle: ${cycleErr?.message}`);
        }
        createdCycleId = cycle.cycle_id;

        const { error: lockUpdateErr } = await supabase
            .from("scanner_scheduler_lock")
            .update({
                active_cycle_id: cycle.cycle_id,
                lease_expires_at: expiresAtIso,
                updated_at: nowIso
            })
            .eq("lock_name", "global_mtf_5m")
            .eq("locked_by", dispatcherId);
        if (lockUpdateErr) {
            logger.warn("update_lock_cycle", "LOCK_CYCLE_UPDATE_WARN", lockUpdateErr.message, {
                details: { cycleId: cycle.cycle_id }
            });
        }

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

        const { error: dispatchLogErr } = await supabase.from("scanner_execution_logs").insert({
            cycle_id: cycle.cycle_id,
            level: "INFO",
            message: `Dispatched global MTF v2 scan cycle across ${perps.length} active USD-M USDT perpetuals (${totalBatches} batches x ${BATCH_SIZE})`,
            details: {
                executionId: logger.executionId,
                requestId: logger.requestId,
                dispatcherId,
                triggerSource,
                callerRole: auth.role,
                engineVersion: cycleEngineVersionLabel,
                activeEngines: engineGroups.activeEngines,
                totalSymbols: perps.length,
                delistedMarkedInactive: delistedSymbols.length,
                totalBatches,
                batchSize: BATCH_SIZE,
                maxWorkers,
                latest15mClosedMs
            }
        });
        if (dispatchLogErr) {
            logger.warn("insert_dispatch_log", "DISPATCH_LOG_WARN", dispatchLogErr.message);
        }

        // 6. Trigger bounded initial workers (self-chaining handles the queue)
        const workerStats = await triggerWorkers({
            supabaseUrl,
            serviceKey: supabaseServiceKey,
            workerCount: Math.min(maxWorkers, totalBatches),
            cycleId: cycle.cycle_id,
            activeEngines: engineGroups.activeEngines,
            engineJobs: engineGroups.engineJobs,
            logger,
            supabase
        });
        const batchStates = await loadDurableBatchStates(supabase, cycle.cycle_id, logger);

        const { count: watchingZoneCount } = await supabase
            .from("ai_entry_setups")
            .select("id", { count: "exact", head: true })
            .eq("setup_status", "WATCHING_ZONE");

        if ((watchingZoneCount ?? 0) > 0) {
            scheduleBackground(
                invokeInternalEdgeFunction({
                    supabaseUrl,
                    serviceKey: supabaseServiceKey,
                    functionName: "price-watcher",
                    body: { triggerSource: "scanner-dispatcher" },
                    logger,
                    operation: "trigger_price_watcher",
                    supabase,
                    cycleId: cycle.cycle_id,
                    timeoutMs: 30_000,
                    suppressTimeoutErrorLog: true
                })
            );
        }

        if (workerStats.attempted > 0 && workerStats.accepted === 0) {
            const entry = logger.error(
                "dispatch_cycle_workers",
                "ALL_WORKERS_FAILED",
                `All ${workerStats.attempted} initial worker triggers failed for cycle ${cycle.cycle_id}; batches remain queued for recovery`,
                {
                    httpStatus: 502,
                    details: {
                        cycleId: cycle.cycle_id,
                        totalBatches,
                        workersAttempted: workerStats.attempted,
                        workersAccepted: workerStats.accepted,
                        workersInFlight: workerStats.inFlight,
                        workersCompleted: workerStats.completed,
                        workersFailed: workerStats.failed,
                        batchStates
                    }
                }
            );
            await persistExecutionLog(supabase, { cycleId: cycle.cycle_id, level: "ERROR", entry });
            return new Response(JSON.stringify({
                success: false,
                error: entry.message,
                action: "START_NEW",
                cycleId: cycle.cycle_id,
                engineVersion: cycleEngineVersionLabel,
                activeEngines: engineGroups.activeEngines,
                totalSymbols: perps.length,
                totalBatches,
                batchSize: BATCH_SIZE,
                workersAttempted: workerStats.attempted,
                workersAccepted: workerStats.accepted,
                workersInFlight: workerStats.inFlight,
                workersCompleted: workerStats.completed,
                workersFailed: workerStats.failed,
                batchStates,
                requestId: logger.requestId,
                executionId: logger.executionId
            }), { headers: logger.responseHeaders(), status: 502 });
        }

        logger.info("dispatch_cycle_started", `Cycle ${cycle.cycle_id} started across ${perps.length} symbols`, {
            httpStatus: 200,
            details: {
                cycleId: cycle.cycle_id,
                totalBatches,
                workersAttempted: workerStats.attempted,
                workersAccepted: workerStats.accepted,
                workersInFlight: workerStats.inFlight,
                workersCompleted: workerStats.completed,
                workersFailed: workerStats.failed,
                batchStates
            }
        });

        return new Response(JSON.stringify({
            success: true,
            action: "START_NEW",
            cycleId: cycle.cycle_id,
            engineVersion: cycleEngineVersionLabel,
            activeEngines: engineGroups.activeEngines,
            totalSymbols: perps.length,
            totalBatches,
            batchSize: BATCH_SIZE,
            workersAttempted: workerStats.attempted,
            workersAccepted: workerStats.accepted,
            workersInFlight: workerStats.inFlight,
            workersCompleted: workerStats.completed,
            workersFailed: workerStats.failed,
            batchStates,
            requestId: logger.requestId,
            executionId: logger.executionId
        }), { headers: logger.responseHeaders(), status: 200 });
    } catch (err: any) {
        const entry = logger.error(
            "scanner_dispatcher_unhandled",
            "DISPATCHER_INTERNAL_ERROR",
            err,
            { httpStatus: 500, details: { cycleId: createdCycleId, acquiredNewLock } }
        );

        if (supabase) {
            await persistExecutionLog(supabase, {
                cycleId: createdCycleId,
                level: "ERROR",
                entry
            });
        }

        if (supabase && acquiredNewLock) {
            const cleanupIso = new Date().toISOString();
            if (createdCycleId) {
                const { error: failCycleErr } = await supabase
                    .from("scanner_cycles")
                    .update({
                        status: "FAILED",
                        completed_at: cleanupIso,
                        pending_batches: 0,
                        error_summary: entry.message
                    })
                    .eq("cycle_id", createdCycleId);
                if (failCycleErr) {
                    logger.error("cleanup_failed_cycle", "CYCLE_CLEANUP_FAILED", failCycleErr.message);
                }
            }
            const { error: releaseLockErr } = await supabase
                .from("scanner_scheduler_lock")
                .update({ locked_by: null, lease_expires_at: null, active_cycle_id: null, updated_at: cleanupIso })
                .eq("lock_name", "global_mtf_5m")
                .eq("locked_by", dispatcherId);
            if (releaseLockErr) {
                logger.error("cleanup_release_lock", "LOCK_CLEANUP_FAILED", releaseLockErr.message);
            }
        }

        return new Response(JSON.stringify({
            error: entry.message,
            errorCode: entry.errorCode,
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            status: 500,
            headers: logger.responseHeaders()
        });
    }
});
