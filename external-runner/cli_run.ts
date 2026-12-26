import { sanitizeLogMessage } from "../supabase/functions/_shared/logger.ts";
import { readRuntimeEnv, triggerSingleFlightCycle } from "./http_handler.ts";

const args = new Set((globalThis as any).process?.argv?.slice(2) ?? []);
const force = args.has("--force") || readRuntimeEnv("FORCE_SCAN").toLowerCase() === "true";
const dryRun = args.has("--dry-run") || readRuntimeEnv("DRY_RUN").toLowerCase() === "true";
const triggerSource = readRuntimeEnv("TRIGGER_SOURCE") || "github_actions_cron";

const supabaseUrl = readRuntimeEnv("SUPABASE_URL");
const serviceKey = readRuntimeEnv("SUPABASE_SERVICE_ROLE_KEY") || readRuntimeEnv("SERVICE_ROLE_KEY");

if (!supabaseUrl || !serviceKey) {
    console.error("Missing required SUPABASE_URL or SUPABASE_SERVICE_ROLE_KEY environment variables.");
    (globalThis as any).process?.exit?.(1);
}

try {
    const report = await triggerSingleFlightCycle({
        force,
        triggerSource,
        dryRun
    });
    console.log(JSON.stringify({
        success: report.success,
        skipped: report.skipped,
        skipReason: report.skipReason ?? null,
        cycleId: report.cycleId,
        triggerSource: report.triggerSource,
        totalSymbols: report.totalSymbols,
        completedSymbols: report.completedSymbols,
        failedSymbols: report.failedSymbols,
        reusedHtfEntries: report.reusedHtfEntries,
        signalsInserted: report.signalsInserted,
        lifecycleTransitions: report.lifecycleTransitions,
        outboxEnqueued: report.outboxEnqueued,
        durationMs: report.durationMs,
        upstashLoadSource: report.upstashLoad.source,
        upstashFlushSource: report.upstashFlush.source
    }, null, 2));
} catch (err) {
    console.error(`External CLI scan cycle failed: ${sanitizeLogMessage(err)}`);
    (globalThis as any).process?.exit?.(1);
}
