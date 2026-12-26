import { createFunctionLogger, sanitizeLogMessage } from "../supabase/functions/_shared/logger.ts";
import { handleExternalHttpRequest, readRuntimeEnv, triggerSingleFlightCycle } from "./http_handler.ts";

// Optional Deno Cron registration if running on a Deno host
const denoGlobal = (globalThis as any).Deno;
if (denoGlobal && typeof denoGlobal.cron === "function") {
    const cronSchedule = readRuntimeEnv("SCANNER_CRON_SCHEDULE") || "1,16,31,46 * * * *";
    denoGlobal.cron("futurespulse-15m-scan", cronSchedule, async () => {
        try {
            await triggerSingleFlightCycle({
                force: true,
                triggerSource: "deno_cron"
            });
        } catch (err) {
            const logger = createFunctionLogger("external-deno-cron");
            logger.error("cron_execution", "DENO_CRON_FAILED", sanitizeLogMessage(err));
            await logger.flush();
        }
    });
}

if (denoGlobal && typeof denoGlobal.serve === "function") {
    denoGlobal.serve((req: Request) =>
        handleExternalHttpRequest(req, { platform: "deno", defaultTriggerSource: "external_http" })
    );
}
