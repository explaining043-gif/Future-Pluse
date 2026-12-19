import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";
import { checkR2Health, getMissingR2EnvKeys } from "../_shared/cloudflareR2.ts";
import { checkTursoHealth, getMissingTursoEnvKeys } from "../_shared/tursoArchive.ts";
import { ARCHIVE_TABLE_REGISTRY, restoreArchiveRecordsFromCloud, runVerifiedArchiveBatch } from "../_shared/archiveTransferEngine.ts";
import { createFunctionLogger, persistExecutionLog, sanitizeLogMessage } from "../_shared/logger.ts";

/**
 * Privileged service_role Archive Manager Edge Function.
 * Handles health audits, Supabase storage audits, non-destructive verified archiving,
 * R2 backups, and verified restore operations.
 */
Deno.serve(async (req) => {
    const logger = createFunctionLogger("archive-manager", req);
    let supabase: ReturnType<typeof createClient> | null = null;

    try {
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
            }), { headers: logger.responseHeaders(), status: 500 });
        }

        if (!(await isServiceRoleAuthorized(req, supabaseUrl, supabaseServiceKey))) {
            logger.warn("authorize_caller", "UNAUTHORIZED_CALLER", "Rejected archive-manager caller: service_role authorization required", {
                httpStatus: 401
            });
            return new Response(JSON.stringify({
                error: "Unauthorized: service_role authorization required",
                requestId: logger.requestId,
                executionId: logger.executionId
            }), { headers: logger.responseHeaders(), status: 401 });
        }

        supabase = createClient(supabaseUrl, supabaseServiceKey);

        let body: {
            action?: string;
            sourceTable?: string;
            tables?: string[];
            retentionDays?: number;
            batchSize?: number;
            includeBackupCopy?: boolean;
            batchId?: string;
            r2ObjectKey?: string;
            recordIds?: string[];
        } = {};
        if (req.method === "POST") {
            const raw = await req.text().catch(() => "");
            if (raw.trim().length > 0) {
                try {
                    body = JSON.parse(raw);
                } catch {
                    body = {};
                }
            }
        }

        const action = (body.action ?? "status").trim().toLowerCase();
        const missingR2Keys = getMissingR2EnvKeys();
        const missingTursoKeys = getMissingTursoEnvKeys();

        if (action === "status" || action === "health_check") {
            const [r2Health, tursoHealth, auditRes, recentBatchesRes] = await Promise.all([
                checkR2Health(),
                checkTursoHealth(),
                supabase.rpc("get_supabase_storage_audit"),
                supabase
                    .from("archive_batches")
                    .select("batch_id, source_table, status, exported_rows, r2_verified_rows, turso_verified_rows, r2_object_key, backup_object_key, cleanup_approved, started_at, completed_at")
                    .order("started_at", { ascending: false })
                    .limit(20)
            ]);

            return new Response(JSON.stringify({
                success: true,
                action,
                nonDestructiveMode: true,
                layers: {
                    supabase: { configured: true, auditError: auditRes.error?.message ?? null, tableCount: Array.isArray(auditRes.data) ? auditRes.data.length : 0 },
                    turso: tursoHealth,
                    cloudflareR2: r2Health
                },
                missingSecrets: [...missingR2Keys, ...missingTursoKeys],
                recentBatches: recentBatchesRes.data ?? [],
                requestId: logger.requestId,
                executionId: logger.executionId
            }), { headers: logger.responseHeaders(), status: 200 });
        }

        if (action === "storage_audit") {
            const { data: auditRows, error: auditErr } = await supabase.rpc("get_supabase_storage_audit");
            if (auditErr) {
                throw new Error(`get_supabase_storage_audit failed: ${auditErr.message}`);
            }
            const { data: policies } = await supabase
                .from("archive_retention_policies")
                .select("source_table, category, retention_days, delete_after_verification, is_enabled, notes")
                .order("source_table", { ascending: true });

            return new Response(JSON.stringify({
                success: true,
                action: "storage_audit",
                cleanupApprovedByOwner: false,
                tables: auditRows ?? [],
                policies: policies ?? [],
                missingSecrets: [...missingR2Keys, ...missingTursoKeys],
                requestId: logger.requestId,
                executionId: logger.executionId
            }), { headers: logger.responseHeaders(), status: 200 });
        }

        if (action === "run_archive_batch" || action === "run_archive_sweep") {
            if (missingR2Keys.length > 0 || missingTursoKeys.length > 0) {
                return new Response(JSON.stringify({
                    success: false,
                    error: "Archive backends not configured yet",
                    missingSecrets: [...missingR2Keys, ...missingTursoKeys],
                    requestId: logger.requestId,
                    executionId: logger.executionId
                }), { headers: logger.responseHeaders(), status: 503 });
            }

            const targets = action === "run_archive_batch"
                ? [body.sourceTable ?? "scanner_execution_logs"]
                : (Array.isArray(body.tables) && body.tables.length > 0
                    ? body.tables
                    : Object.keys(ARCHIVE_TABLE_REGISTRY));

            const results = [];
            for (const tbl of targets) {
                const res = await runVerifiedArchiveBatch({
                    supabase,
                    sourceTable: tbl,
                    retentionDaysOverride: body.retentionDays,
                    batchSizeOverride: body.batchSize,
                    includeBackupCopy: body.includeBackupCopy ?? true
                });
                results.push(res);
            }

            logger.info("archive_transfer", `Executed ${results.length} verified non-destructive archive job(s)`, {
                httpStatus: 200,
                details: {
                    totalExported: results.reduce((acc, r) => acc + r.exportedRows, 0),
                    verifiedBatches: results.filter((r) => r.status === "VERIFIED").length
                }
            });

            return new Response(JSON.stringify({
                success: true,
                action,
                nonDestructiveMode: true,
                results,
                requestId: logger.requestId,
                executionId: logger.executionId
            }), { headers: logger.responseHeaders(), status: 200 });
        }

        if (action === "restore_records") {
            const restoreRes = await restoreArchiveRecordsFromCloud({
                supabase,
                batchId: body.batchId,
                r2ObjectKey: body.r2ObjectKey,
                sourceTable: body.sourceTable,
                recordIds: body.recordIds
            });
            return new Response(JSON.stringify({
                ...restoreRes,
                requestId: logger.requestId,
                executionId: logger.executionId
            }), { headers: logger.responseHeaders(), status: 200 });
        }

        return new Response(JSON.stringify({
            error: `Unsupported archive-manager action: ${action}`,
            requestId: logger.requestId,
            executionId: logger.executionId
        }), { headers: logger.responseHeaders(), status: 400 });
    } catch (err: any) {
        const entry = logger.error("archive_manager_error", "ARCHIVE_MANAGER_ERROR", err, { httpStatus: 500 });
        await persistExecutionLog(supabase, { level: "ERROR", entry });
        return new Response(JSON.stringify({
            error: sanitizeLogMessage(err),
            errorCode: entry.errorCode,
            requestId: logger.requestId,
            executionId: logger.executionId
        }), { headers: logger.responseHeaders(), status: 500 });
    }
});
