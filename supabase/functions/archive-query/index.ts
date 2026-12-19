import { createClient } from "npm:@supabase/supabase-js@2";
import { authorizeDispatcherCaller } from "../_shared/auth.ts";
import { checkR2Health } from "../_shared/cloudflareR2.ts";
import { checkTursoHealth, getMissingTursoEnvKeys, queryTursoArchive, resolveTursoConfig } from "../_shared/tursoArchive.ts";
import { createFunctionLogger, sanitizeLogMessage } from "../_shared/logger.ts";

/**
 * FuturePlus Archive Query & Three-Layer Status Edge Function.
 * Accessible to authenticated Android app users & service_role (zero Turso/R2 credentials ever leave Supabase).
 * Degrades gracefully when Turso/R2 credentials are not yet configured so live trading signals never break.
 */
Deno.serve(async (req) => {
    const logger = createFunctionLogger("archive-query", req);

    try {
        const supabaseUrl = (Deno.env.get("SUPABASE_URL") ?? "").trim().replace(/\/+$/, "");
        const supabaseServiceKey = (Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "").trim();

        if (!supabaseUrl || !supabaseServiceKey) {
            return new Response(JSON.stringify({
                error: "Missing Supabase environment variables",
                requestId: logger.requestId,
                executionId: logger.executionId
            }), { headers: logger.responseHeaders(), status: 500 });
        }

        const auth = await authorizeDispatcherCaller(req, supabaseUrl, supabaseServiceKey);
        if (!auth.authorized || auth.role === "none") {
            logger.warn("authorize_caller", "UNAUTHORIZED_CALLER", "Rejected archive-query caller", {
                httpStatus: 401
            });
            return new Response(JSON.stringify({
                error: "Unauthorized: valid project client key or authenticated session required",
                requestId: logger.requestId,
                executionId: logger.executionId
            }), { headers: logger.responseHeaders(), status: 401 });
        }

        let body: {
            action?: string;
            symbol?: string;
            timeframe?: string;
            category?: string;
            analysisType?: string;
            sourceTable?: string;
            startDateIso?: string;
            endDateIso?: string;
            page?: number;
            limit?: number;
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

        const action = (body.action ?? "query").trim().toLowerCase();
        const supabase = createClient(supabaseUrl, supabaseServiceKey);

        if (action === "status") {
            const [tursoStatus, r2Status, recentBatchesRes] = await Promise.all([
                checkTursoHealth(),
                checkR2Health(),
                supabase
                    .from("archive_batches")
                    .select("batch_id, source_table, category, archive_date, status, exported_rows, turso_verified_rows, started_at, completed_at")
                    .order("started_at", { ascending: false })
                    .limit(10)
            ]);

            return new Response(JSON.stringify({
                success: true,
                archiveAvailable: tursoStatus.configured && tursoStatus.reachable,
                layers: {
                    supabase: { configured: true, reachable: true },
                    turso: {
                        configured: tursoStatus.configured,
                        reachable: tursoStatus.reachable,
                        archivedRecordCount: tursoStatus.archivedRecordCount ?? 0,
                        manifestCount: tursoStatus.manifestCount ?? 0,
                        missingKeys: tursoStatus.missingKeys
                    },
                    cloudflareR2: {
                        configured: r2Status.configured,
                        reachable: r2Status.reachable,
                        bucketName: r2Status.bucketName ?? null,
                        missingKeys: r2Status.missingKeys
                    }
                },
                recentBatches: recentBatchesRes.data ?? [],
                requestId: logger.requestId,
                executionId: logger.executionId
            }), { headers: logger.responseHeaders(), status: 200 });
        }

        // Default action: query historical archive from Turso with non-blocking fallback if unconfigured
        const missingTurso = getMissingTursoEnvKeys();
        if (missingTurso.length > 0) {
            return new Response(JSON.stringify({
                success: true,
                archiveAvailable: false,
                degradedReason: `Historical archive backend waiting for secrets: ${missingTurso.join(", ")}`,
                items: [],
                totalCount: 0,
                page: Math.max(1, Number(body.page ?? 1) || 1),
                limit: Math.max(1, Math.min(100, Number(body.limit ?? 25) || 25)),
                requestId: logger.requestId,
                executionId: logger.executionId
            }), { headers: logger.responseHeaders(), status: 200 });
        }

        const tursoConfig = resolveTursoConfig();
        const queryResult = await queryTursoArchive({
            config: tursoConfig,
            filter: {
                symbol: body.symbol,
                timeframe: body.timeframe,
                category: body.category,
                analysisType: body.analysisType,
                sourceTable: body.sourceTable,
                startDateIso: body.startDateIso,
                endDateIso: body.endDateIso,
                page: body.page,
                limit: body.limit
            }
        });

        return new Response(JSON.stringify({
            success: true,
            archiveAvailable: true,
            ...queryResult,
            requestId: logger.requestId,
            executionId: logger.executionId
        }), { headers: logger.responseHeaders(), status: 200 });
    } catch (err: any) {
        logger.warn("archive_query_degraded", "ARCHIVE_QUERY_DEGRADED", sanitizeLogMessage(err), { httpStatus: 200 });
        return new Response(JSON.stringify({
            success: true,
            archiveAvailable: false,
            degradedReason: sanitizeLogMessage(err),
            items: [],
            totalCount: 0,
            page: 1,
            limit: 25,
            requestId: logger.requestId,
            executionId: logger.executionId
        }), { headers: logger.responseHeaders(), status: 200 });
    }
});
