/**
 * Supabase Edge Function: price-watcher
 * Runs scheduled and on-demand cloud monitoring cycles for active entry zones.
 */

import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";
import { createFunctionLogger, persistExecutionLog } from "../_shared/logger.ts";
import { runPriceWatcherCycle } from "../_shared/priceWatcher.ts";

Deno.serve(async (req) => {
    const logger = createFunctionLogger("price-watcher", req);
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
            }), {
                headers: logger.responseHeaders(),
                status: 500
            });
        }

        if (!(await isServiceRoleAuthorized(req, supabaseUrl, supabaseServiceKey))) {
            logger.warn("authorize_caller", "UNAUTHORIZED_CALLER", "Rejected price-watcher caller: service_role required", {
                httpStatus: 401
            });
            return new Response(JSON.stringify({
                error: "Unauthorized: service_role required",
                requestId: logger.requestId,
                executionId: logger.executionId
            }), {
                headers: logger.responseHeaders(),
                status: 401
            });
        }

        supabase = createClient(supabaseUrl, supabaseServiceKey);
        const cycleResult = await runPriceWatcherCycle(supabase, Date.now(), logger.requestId);
        logger.info("run_price_watcher", "Price watcher cycle completed", { httpStatus: 200 });

        return new Response(JSON.stringify({
            status: "SUCCESS",
            data: cycleResult,
            executedAt: new Date().toISOString(),
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            headers: logger.responseHeaders(),
            status: 200
        });
    } catch (err: any) {
        const entry = logger.error("price_watcher_unhandled", "PRICE_WATCHER_ERROR", err, { httpStatus: 500 });
        await persistExecutionLog(supabase, { level: "ERROR", entry });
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
