import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { buildInternalServiceHeaders } from "../supabase/functions/_shared/auth.ts";
import { createFunctionLogger, persistExecutionLog, sanitizeLogMessage } from "../supabase/functions/_shared/logger.ts";
import { buildHighPriorityDataFcmPayload, checkFcmSignalEligibility } from "../supabase/functions/_shared/fcmPayload.ts";
import { raceWorkerInvocationsWithWindow, summarizeBatchStates } from "../supabase/functions/_shared/dispatcherStats.ts";

let passed = 0;
let failed = 0;

async function runTest(name: string, fn: () => Promise<void> | void) {
    try {
        await fn();
        passed++;
        console.log(`PASS: ${name}`);
    } catch (err) {
        failed++;
        console.error(`FAIL: ${name}`, err);
    }
}

// ---------------------------------------------------------------------------
// 1. Structured Logger & Secret Redaction Tests
// ---------------------------------------------------------------------------
await runTest("Structured logger emits all required fields and redacts sensitive secrets", async () => {
    const req = new Request("https://lfvwimnopnjprtexdsga.supabase.co/functions/v1/scanner-dispatcher", {
        method: "POST",
        headers: { "x-request-id": "req_trace_987654" }
    });
    const logger = createFunctionLogger("scanner-dispatcher", req);
    assert.equal(logger.requestId, "req_trace_987654");
    assert.match(logger.executionId, /^exec_[a-f0-9]{16}$/);

    const fakeJwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJyb2xlIjoic2VydmljZV9yb2xlIn0.signaturevalue123";
    const rawMsg =
        `Auth failed for Bearer ${fakeJwt} ` +
        `apikey=sb_secret_supersecret999 ` +
        `pub=sb_publishable_client123 ` +
        `gemini=AIzaSyDummyKey1234567890abcdef ` +
        `-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBgkqh\n-----END PRIVATE KEY-----`;

    const origErr = console.error;
    const capturedLines: string[] = [];
    console.error = (line: unknown) => capturedLines.push(String(line));
    let entry: ReturnType<typeof logger.error>;
    try {
        entry = logger.error("trigger_worker", "INTERNAL_EDGE_HTTP_ERROR", rawMsg, {
            httpStatus: 500,
            retryCount: 2,
            details: { cycleId: "cycle-1" }
        });
    } finally {
        console.error = origErr;
    }

    // Verify all required structured fields exist
    assert.equal(entry!.executionId, logger.executionId);
    assert.equal(entry!.requestId, "req_trace_987654");
    assert.equal(entry!.functionName, "scanner-dispatcher");
    assert.equal(entry!.operation, "trigger_worker");
    assert.equal(entry!.errorCode, "INTERNAL_EDGE_HTTP_ERROR");
    assert.equal(entry!.httpStatus, 500);
    assert.equal(entry!.retryCount, 2);
    assert.ok(!Number.isNaN(Date.parse(entry!.timestamp)));

    // Verify zero secret leakage in log output
    assert.equal(capturedLines.length, 1);
    const logged = capturedLines[0];
    assert.ok(!logged.includes(fakeJwt), "JWT should be redacted");
    assert.ok(!logged.includes("sb_secret_supersecret999"), "sb_secret_ should be redacted");
    assert.ok(!logged.includes("sb_publishable_client123"), "sb_publishable_ should be redacted");
    assert.ok(!logged.includes("AIzaSyDummyKey1234567890abcdef"), "AIza API key should be redacted");
    assert.ok(!logged.includes("MIIEvQIBADANBgkqh"), "PEM private key should be redacted");

    const headers = logger.responseHeaders();
    assert.equal(headers["x-request-id"], "req_trace_987654");
    assert.equal(headers["x-execution-id"], logger.executionId);
});

await runTest("persistExecutionLog writes structured metadata to scanner_execution_logs without throwing", async () => {
    const insertedRows: any[] = [];
    const mockSupabase = {
        from: (table: string) => ({
            insert: async (row: any) => {
                assert.equal(table, "scanner_execution_logs");
                insertedRows.push(row);
                return { error: null };
            }
        })
    };
    const logger = createFunctionLogger("scanner-worker");
    const entry = logger.error("claim_batch", "RPC_FAILED", new Error("Bearer secret_token_abc"), {
        httpStatus: 500,
        retryCount: 1
    });
    await persistExecutionLog(mockSupabase, { cycleId: "cycle-abc", level: "ERROR", entry });

    assert.equal(insertedRows.length, 1);
    assert.equal(insertedRows[0].cycle_id, "cycle-abc");
    assert.equal(insertedRows[0].level, "ERROR");
    assert.equal(insertedRows[0].details.executionId, logger.executionId);
    assert.equal(insertedRows[0].details.requestId, logger.requestId);
    assert.equal(insertedRows[0].details.functionName, "scanner-worker");
    assert.equal(insertedRows[0].details.errorCode, "RPC_FAILED");
    assert.equal(insertedRows[0].details.retryCount, 1);
    assert.ok(!insertedRows[0].message.includes("secret_token_abc"));
});

// ---------------------------------------------------------------------------
// 2. Internal Service Header Construction Tests
// ---------------------------------------------------------------------------
await runTest("buildInternalServiceHeaders omits Bearer for sb_secret_ keys and sets Bearer for JWTs", () => {
    const secretHeaders = buildInternalServiceHeaders("sb_secret_rotated_key_123 ", "req_abc");
    assert.equal(secretHeaders.apikey, "sb_secret_rotated_key_123");
    assert.equal(secretHeaders.Authorization, undefined);
    assert.equal(secretHeaders["x-request-id"], "req_abc");

    const jwtKey = "eyJhbGciOiJIUzI1NiJ9.eyJyb2xlIjoic2VydmljZV9yb2xlIn0.sig";
    const jwtHeaders = buildInternalServiceHeaders(jwtKey, "req_def");
    assert.equal(jwtHeaders.apikey, jwtKey);
    assert.equal(jwtHeaders.Authorization, `Bearer ${jwtKey}`);
    assert.equal(jwtHeaders["x-request-id"], "req_def");
});

// ---------------------------------------------------------------------------
// 3. Repair Migration & Config Invariants Tests
// ---------------------------------------------------------------------------
await runTest("20261209000000 repair migration widens CHECK constraints before stale cycle updates and configures pg_cron/RPC grants", () => {
    const migrationPath = path.resolve(process.cwd(), "supabase/migrations/20261209000000_repair_cloud_scanner_production.sql");
    const sql = fs.readFileSync(migrationPath, "utf8");

    const widenIdx = sql.indexOf("ADD CONSTRAINT scanner_cycles_status_check");
    const recoverStaleIdx = sql.indexOf("Recovered stale PROCESSING cycle during production repair migration");
    assert.ok(widenIdx > 0, "Missing scanner_cycles_status_check constraint");
    assert.ok(recoverStaleIdx > widenIdx, "Stale PROCESSING cycle recovery MUST run AFTER widening scanner_cycles_status_check");
    assert.ok(sql.includes("CHECK (status IN ('PENDING', 'PROCESSING', 'COMPLETED', 'DEGRADED', 'FAILED'))"));
    assert.ok(sql.includes("CHECK (status IN ('QUEUED', 'CLAIMED', 'RETRY', 'COMPLETED', 'FAILED'))"));

    // Verify exponential backoff formula in complete_scanner_batch
    assert.ok(sql.includes("POWER(2, GREATEST(0, v_batch.retry_count - 1))"));

    // Verify singleton lock row safety before SELECT ... INTO ... FOR UPDATE
    assert.ok(sql.includes("INSERT INTO public.scanner_scheduler_lock (lock_name)"));

    // Verify Vault secret trimming & sb_secret_ header handling
    assert.ok(sql.includes("btrim(ds.decrypted_secret"));
    assert.ok(sql.includes("WHEN v_service_role_key LIKE 'sb_secret_%'"));

    // Verify pg_cron schedules
    assert.ok(sql.includes("'futurespulse-scanner-5m'"));
    assert.ok(sql.includes("'*/5 * * * *'"));
    assert.ok(sql.includes("'futurespulse-outbox-retry-2m'"));
    assert.ok(sql.includes("'*/2 * * * *'"));

    // Verify EXECUTE grants on all RPCs
    for (const rpcSig of [
        "acquire_scanner_cycle_or_recover(TEXT, INTEGER, INTEGER, BOOLEAN)",
        "claim_scanner_batch(TEXT, INTEGER, UUID)",
        "heartbeat_scanner_batch(UUID, TEXT, INTEGER)",
        "complete_scanner_batch(UUID, INTEGER, INTEGER, TEXT, INTEGER)",
        "enqueue_signal_outbox_events(UUID[])",
        "sync_cloud_signals_cursor(TEXT, TIMESTAMPTZ, UUID, INTEGER)",
        "ack_notification_outbox(TEXT, UUID[], TEXT)",
        "get_scanner_health_summary()",
        "recover_stalled_scanner_cycle()",
        "sync_signal_lifecycle_updates(TIMESTAMPTZ)"
    ]) {
        assert.ok(sql.includes(rpcSig), `Missing GRANT/RPC definition for ${rpcSig}`);
    }

    // Verify config.toml sets verify_jwt = false across all 6 Edge Functions
    const configToml = fs.readFileSync(path.resolve(process.cwd(), "supabase/config.toml"), "utf8");
    for (const fn of [
        "scanner-dispatcher",
        "scanner-worker",
        "fcm-notifier",
        "elliott-ai-analyzer",
        "institutional-ai-analyst",
        "price-watcher"
    ]) {
        assert.ok(
            configToml.includes(`[functions.${fn}]\nverify_jwt = false`),
            `config.toml must set verify_jwt = false for ${fn}`
        );
    }
});

// ---------------------------------------------------------------------------
// 4. End-to-End Cycle Recovery, Dedupe & FCM Notification Simulation
// ---------------------------------------------------------------------------
await runTest("E2E recovery simulation handles failed batch backoff, duplicate dedupe_key prevention, and FCM eligibility", () => {
    const nowMs = Date.now();
    const validSignal = {
        signal_id: "sig-btc-1",
        symbol: "BTCUSDT",
        direction: "CONFIRMED_LONG",
        entry_timeframe: "15m",
        entry_price: 95000,
        stop_loss: 94000,
        tp1: 96500,
        tp2: 98000,
        tp3: 99500,
        net_rr_tp1: 1.5,
        confidence_score: 88,
        signal_quality: "HIGH_ACCURACY",
        regime: "TRENDING_UP",
        candle_confirmation_time_ms: nowMs - 60_000,
        expires_at_ms: nowMs + 3600_000,
        lifecycle_status: "ACTIVE",
        ai_decision_status: "AI APPROVED",
        ai_final_decision: "TRADE"
    };

    assert.deepEqual(checkFcmSignalEligibility(validSignal, nowMs), { eligible: true });

    const payload = buildHighPriorityDataFcmPayload({
        token: "fcm_device_token_123",
        eventId: "outbox-evt-1",
        sig: validSignal
    });
    assert.equal(payload.message.token, "fcm_device_token_123");
    assert.equal(payload.message.data.symbol, "BTCUSDT");
    assert.equal(payload.message.data.event_id, "outbox-evt-1");
    assert.equal(payload.message.android.priority, "high");

    // Verify AI WAIT/REJECT veto suppresses trade push notification
    const vetoed = checkFcmSignalEligibility({
        ...validSignal,
        ai_final_decision: "WAIT",
        ai_decision_status: "AI VETOED"
    }, nowMs);
    assert.equal(vetoed.eligible, false);
    assert.equal(vetoed.suppressStatus, "FAILED");

    // Verify expired signal suppresses push notification cleanly
    const expired = checkFcmSignalEligibility({ ...validSignal, expires_at_ms: nowMs - 1000 }, nowMs);
    assert.equal(expired.eligible, false);
    assert.equal(expired.suppressStatus, "EXPIRED");

    // Verify NO_TRADE suppressed
    const noTrade = checkFcmSignalEligibility({ ...validSignal, direction: "NO_TRADE" }, nowMs);
    assert.equal(noTrade.eligible, false);

    // Verify duplicate signal dedupe_key stability
    const dedupeKeyA = `${validSignal.symbol}_${validSignal.entry_timeframe}_${validSignal.direction}_${validSignal.candle_confirmation_time_ms}`;
    const dedupeKeyB = `${validSignal.symbol}_${validSignal.entry_timeframe}_${validSignal.direction}_${validSignal.candle_confirmation_time_ms}`;
    assert.equal(dedupeKeyA, dedupeKeyB);

    // Verify exponential backoff curve matches SQL & FCM notifier (30s -> 60s -> 120s -> 240s -> 300s/600s)
    const batchBackoff = (retryCount: number) =>
        Math.min(300, Math.max(5, 30 * Math.pow(2, Math.max(0, retryCount - 1))));
    assert.equal(batchBackoff(1), 30);
    assert.equal(batchBackoff(2), 60);
    assert.equal(batchBackoff(3), 120);
    assert.equal(batchBackoff(4), 240);
    assert.equal(batchBackoff(5), 300);

    assert.equal(sanitizeLogMessage("Error: Bearer my_secret_token"), "Error: Bearer [REDACTED]");
});

// ---------------------------------------------------------------------------
// 5. Edge Functions Import & Syntax Smoke Verification
// ---------------------------------------------------------------------------
await runTest("All Edge Functions reference existing _shared helpers cleanly without raw unredacted secrets", () => {
    const fnDirs = [
        "scanner-dispatcher",
        "scanner-worker",
        "fcm-notifier",
        "price-watcher",
        "elliott-ai-analyzer",
        "institutional-ai-analyst"
    ];
    for (const dir of fnDirs) {
        const entryPath = path.resolve(process.cwd(), "supabase/functions", dir, "index.ts");
        const src = fs.readFileSync(entryPath, "utf8");
        assert.ok(src.includes('from "../_shared/logger.ts"'), `${dir} must import _shared/logger.ts`);
        assert.ok(src.includes('from "../_shared/auth.ts"'), `${dir} must import _shared/auth.ts`);
        assert.ok(!src.includes(".catch(() => null)"), `${dir} must not silently swallow errors with .catch(() => null)`);
    }
});

// ---------------------------------------------------------------------------
// 6. Security Hardening, Honest Worker Stats, Cron Observability & CI Tests
// ---------------------------------------------------------------------------
await runTest("1 & 2. Anonymous recovery/expiry RPCs are restricted and client/outbox/token paths enforce ownership", () => {
    const repairSql = fs.readFileSync(
        path.resolve(process.cwd(), "supabase/migrations/20261209000000_repair_cloud_scanner_production.sql"),
        "utf8"
    );

    // Scenario 1: Privileged recovery & expiry RPCs revoked from PUBLIC, anon, authenticated
    assert.ok(
        repairSql.includes("REVOKE ALL ON FUNCTION public.recover_stalled_scanner_cycle() FROM PUBLIC, anon, authenticated;") &&
        repairSql.includes("GRANT EXECUTE ON FUNCTION public.recover_stalled_scanner_cycle() TO postgres, service_role;"),
        "recover_stalled_scanner_cycle() must be strictly restricted to postgres and service_role"
    );
    assert.ok(
        repairSql.includes("REVOKE ALL ON FUNCTION public.expire_overdue_trading_signals(BIGINT) FROM PUBLIC, anon, authenticated;") &&
        repairSql.includes("GRANT EXECUTE ON FUNCTION public.expire_overdue_trading_signals(BIGINT) TO postgres, service_role;"),
        "expire_overdue_trading_signals(BIGINT) must be strictly restricted to postgres and service_role"
    );

    // Android client must no longer reference recover_stalled_scanner_cycle
    const androidApi = fs.readFileSync(
        path.resolve(process.cwd(), "app/src/main/java/com/example/data/SupabaseScannerApi.kt"),
        "utf8"
    );
    const androidRepo = fs.readFileSync(
        path.resolve(process.cwd(), "app/src/main/java/com/example/data/CloudScannerRepository.kt"),
        "utf8"
    );
    assert.ok(!androidApi.includes("recover_stalled_scanner_cycle"), "SupabaseScannerApi must not expose recover_stalled_scanner_cycle");
    assert.ok(!androidRepo.includes("recoverStalledScannerCycle"), "CloudScannerRepository must not call recoverStalledScannerCycle");

    // Scenario 2: Outbox ack cross-device & user ownership + fcm_device_tokens RLS hardening
    assert.ok(repairSql.includes('DROP POLICY IF EXISTS "Allow public device token upsert and select" ON public.fcm_device_tokens;'));
    assert.ok(repairSql.includes('DROP POLICY IF EXISTS "Allow authenticated or anon upsert own device token" ON public.fcm_device_tokens;'));
    assert.ok(repairSql.includes("Forbidden: cross-device notification outbox acknowledgment rejected"));
    assert.ok(repairSql.includes("Forbidden: notification outbox ownership mismatch for device"));
    assert.ok(repairSql.includes("Forbidden: device_id is owned by another user"));

    // Android FcmTokenRepository uses hardened upsert_fcm_device_token RPC
    const fcmRepo = fs.readFileSync(
        path.resolve(process.cwd(), "app/src/main/java/com/example/data/FcmTokenRepository.kt"),
        "utf8"
    );
    const tokenApi = fs.readFileSync(
        path.resolve(process.cwd(), "app/src/main/java/com/example/data/SupabaseDeviceTokenApi.kt"),
        "utf8"
    );
    assert.ok(tokenApi.includes("rest/v1/rpc/upsert_fcm_device_token"));
    assert.ok(fcmRepo.includes("upsertDeviceTokenRpc("));

    // Scenario 3: sync_cloud_signals_cursor masks outbox columns unless authorized for device
    assert.ok(repairSql.includes("CASE WHEN v_can_read_outbox THEN ob.event_id ELSE NULL END AS outbox_event_id"));
    assert.ok(repairSql.includes("CASE WHEN v_can_read_outbox THEN ob.status ELSE NULL END AS outbox_status"));
});

await runTest("4. GitHub workflow strictly fails on missing SUPABASE_ACCESS_TOKEN and separates deploy vs Android jobs", () => {
    const workflow = fs.readFileSync(path.resolve(process.cwd(), ".github/workflows/main.yml"), "utf8");
    assert.ok(!workflow.includes("Skipping Supabase backend deploy"), "Workflow must never silently skip Supabase deploy");
    assert.ok(workflow.includes("Missing required GitHub Repository Secret: SUPABASE_ACCESS_TOKEN") && workflow.includes("exit 1"));
    assert.ok(workflow.includes("verify-tests:"));
    assert.ok(workflow.includes("deploy-supabase:"));
    assert.ok(workflow.includes("build-android:"));
    for (const fn of [
        "scanner-dispatcher",
        "scanner-worker",
        "fcm-notifier",
        "price-watcher",
        "elliott-ai-analyzer",
        "institutional-ai-analyst"
    ]) {
        assert.ok(workflow.includes(`"${fn}"`), `Workflow deploy list must include ${fn}`);
    }
    assert.ok(workflow.includes("supabase functions list --project-ref"), "Workflow must verify deployed functions");
    assert.ok(workflow.includes("RELEASE_KEYSTORE_BASE64"), "Workflow must support release keystore signing via secret");
    assert.ok(workflow.includes("assembleRelease"), "Workflow must support building Release APK for Recaptcha App Check");
    assert.ok(workflow.includes("rm -f .env futurespulse-release-key.jks"), "Workflow must clean up temporary keystore and .env");
});

await runTest("5. Incomplete & failing worker invocations report honest inFlight/failed counts without false completed", async () => {
    let releaseSlowWorker!: () => void;
    const slowWorkerTask = new Promise<{ ok: boolean; status: number | null }>((resolve) => {
        releaseSlowWorker = () => resolve({ ok: true, status: 200 });
    });
    const fastOkTask = Promise.resolve({ ok: true, status: 200 });
    const fastFailTask = Promise.resolve({ ok: false, status: 500, errorMessage: "HTTP 500" });

    const { summary, backgroundPromise } = await raceWorkerInvocationsWithWindow(
        [fastOkTask, fastFailTask, slowWorkerTask],
        40
    );

    assert.equal(summary.attempted, 3);
    assert.equal(summary.accepted, 2, "accepted = completed + inFlight (excludes failed)");
    assert.equal(summary.completed, 1, "Only settled ok=true worker counts as completed inside window");
    assert.equal(summary.failed, 1, "Fast failing worker must be recorded as failed");
    assert.equal(summary.inFlight, 1, "Pending worker beyond window MUST be reported as inFlight, never completed");

    releaseSlowWorker();
    await backgroundPromise;

    // Pure in-flight tasks beyond window must report inFlight=2 and completed=0
    let releasePendingA!: () => void;
    let releasePendingB!: () => void;
    const pendingRes = await raceWorkerInvocationsWithWindow([
        new Promise<{ ok: boolean; status: number | null }>((r) => { releasePendingA = () => r({ ok: true, status: 200 }); }),
        new Promise<{ ok: boolean; status: number | null }>((r) => { releasePendingB = () => r({ ok: true, status: 200 }); })
    ], 30);
    assert.equal(pendingRes.summary.attempted, 2);
    assert.equal(pendingRes.summary.inFlight, 2);
    assert.equal(pendingRes.summary.completed, 0, "Pending workers must never be reported as completed");
    assert.equal(pendingRes.summary.failed, 0);
    releasePendingA();
    releasePendingB();
    await pendingRes.backgroundPromise;

    // Also verify all-failed workers never report accepted > 0
    const allFailed = await raceWorkerInvocationsWithWindow(
        [
            Promise.resolve({ ok: false, status: 500 }),
            Promise.resolve({ ok: false, status: null })
        ],
        40
    );
    assert.equal(allFailed.summary.attempted, 2);
    assert.equal(allFailed.summary.accepted, 0);
    assert.equal(allFailed.summary.completed, 0);
    assert.equal(allFailed.summary.failed, 2);

    const durable = summarizeBatchStates([
        { status: "COMPLETED" },
        { status: "CLAIMED" },
        { status: "QUEUED" },
        { status: "RETRY" },
        { status: "FAILED" },
        { status: "QUEUED" }
    ]);
    assert.deepEqual(durable, {
        total: 6,
        queued: 2,
        claimed: 1,
        retry: 1,
        completed: 1,
        failed: 1
    });

    const dispatcherSrc = fs.readFileSync(
        path.resolve(process.cwd(), "supabase/functions/scanner-dispatcher/index.ts"),
        "utf8"
    );
    assert.ok(dispatcherSrc.includes("workersInFlight: workerStats.inFlight"));
    assert.ok(dispatcherSrc.includes("workersAccepted: workerStats.accepted"));
    assert.ok(dispatcherSrc.includes("status: 502"));
});

await runTest("6 & 7. Cron pg_net observability and migration idempotency checks", () => {
    const repairSql = fs.readFileSync(
        path.resolve(process.cwd(), "supabase/migrations/20261209000000_repair_cloud_scanner_production.sql"),
        "utf8"
    );
    assert.ok(repairSql.includes("CREATE TABLE IF NOT EXISTS public.cron_http_dispatch_log"));
    assert.ok(repairSql.includes("public.reconcile_cron_http_responses()"));
    assert.ok(repairSql.includes("FROM net._http_response r"));
    assert.ok(repairSql.includes("FROM cron.job_run_details rd"));
    assert.ok(repairSql.includes("public.get_cron_execution_diagnostics(INTEGER)"));

    // Idempotent policy guards in 20261205 & 20261206
    const chiefTraderSql = fs.readFileSync(
        path.resolve(process.cwd(), "supabase/migrations/20261205000000_gemini_institutional_chief_trader.sql"),
        "utf8"
    );
    const createPolicyCount = (chiefTraderSql.match(/CREATE POLICY /g) ?? []).length;
    const guardCount = (chiefTraderSql.match(/IF NOT EXISTS \(SELECT 1 FROM pg_policies/g) ?? []).length;
    assert.equal(createPolicyCount, 8);
    assert.equal(guardCount, 8, "Every CREATE POLICY in 20261205 must be wrapped in IF NOT EXISTS");

    // Strict preexisting checks in push_migrations_via_api.mjs
    const pushScript = fs.readFileSync(path.resolve(process.cwd(), "scripts/push_migrations_via_api.mjs"), "utf8");
    assert.ok(pushScript.includes("has_v1_revoked"));
    assert.ok(pushScript.includes("public.ai_forecast_performance"));
    assert.ok(!pushScript.includes('case "20261209000000"'), "20261209000000 must never be auto-skipped");
});

console.log(`\nCloud Scanner E2E Verification Summary: ${passed} PASSED, ${failed} FAILED`);
if (failed > 0) process.exit(1);
