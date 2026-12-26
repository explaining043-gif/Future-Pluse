import { isServiceRoleAuthorized } from "../supabase/functions/_shared/auth.ts";
import { createFunctionLogger, sanitizeLogMessage } from "../supabase/functions/_shared/logger.ts";
import { getUpstashHtfCacheConfig, isUpstashHtfConfigured } from "../supabase/functions/_shared/upstashHtfCache.ts";
import { runExternalScanCycle, type ExternalCycleReport } from "./cycle_engine.ts";
import { ThinSupabaseRestClient } from "./thin_supabase.ts";

export function readRuntimeEnv(key: string): string {
    try {
        const denoVal = (globalThis as any).Deno?.env?.get?.(key);
        if (denoVal !== undefined && denoVal !== null) return String(denoVal).trim();
    } catch {
        // Ignore missing Deno
    }
    try {
        const nodeVal = (globalThis as any).process?.env?.[key];
        if (nodeVal !== undefined && nodeVal !== null) return String(nodeVal).trim();
    } catch {
        // Ignore missing process
    }
    return "";
}

function constantTimeMatch(a: string, b: string): boolean {
    if (!a || !b) return false;
    const enc = new TextEncoder();
    const ab = enc.encode(a);
    const bb = enc.encode(b);
    const len = Math.max(ab.length, bb.length);
    let diff = ab.length ^ bb.length;
    for (let i = 0; i < len; i++) {
        diff |= (ab[i % ab.length] ?? 0) ^ (bb[i % bb.length] ?? 0);
    }
    return diff === 0;
}

export async function isAuthorizedExternalCaller(
    req: Request,
    supabaseUrl: string,
    serviceKey: string
): Promise<boolean> {
    const extSecret = readRuntimeEnv("EXTERNAL_RUNNER_SECRET");
    if (extSecret) {
        const headerSecret = (
            req.headers.get("x-external-runner-secret")
            ?? req.headers.get("authorization")?.replace(/^\s*Bearer\s+/i, "")
            ?? ""
        ).trim();
        if (constantTimeMatch(headerSecret, extSecret)) {
            return true;
        }
    }
    if (supabaseUrl && serviceKey) {
        return await isServiceRoleAuthorized(req, supabaseUrl, serviceKey);
    }
    return false;
}

let inFlightCyclePromise: Promise<ExternalCycleReport> | null = null;

export async function triggerSingleFlightCycle(params: {
    force?: boolean;
    triggerSource: string;
    requestId?: string;
    dryRun?: boolean;
}): Promise<ExternalCycleReport> {
    if (inFlightCyclePromise) {
        return await inFlightCyclePromise;
    }

    const supabaseUrl = readRuntimeEnv("SUPABASE_URL");
    const serviceKey = readRuntimeEnv("SUPABASE_SERVICE_ROLE_KEY") || readRuntimeEnv("SERVICE_ROLE_KEY");
    if (!supabaseUrl || !serviceKey) {
        throw new Error("Missing SUPABASE_URL or SUPABASE_SERVICE_ROLE_KEY for external runner");
    }

    const supabase = new ThinSupabaseRestClient(supabaseUrl, serviceKey);
    const promise = runExternalScanCycle({
        supabase,
        force: params.force,
        triggerSource: params.triggerSource,
        requestId: params.requestId,
        dryRun: params.dryRun
    }).finally(() => {
        if (inFlightCyclePromise === promise) {
            inFlightCyclePromise = null;
        }
    });
    inFlightCyclePromise = promise;
    return await promise;
}

export function buildHealthPayload(platform = "external-http") {
    const upstashCfg = getUpstashHtfCacheConfig();
    return {
        ok: true,
        service: "futurespulse-external-runner",
        platform,
        cronSchedule: readRuntimeEnv("SCANNER_CRON_SCHEDULE") || "1,16,31,46 * * * *",
        upstashConfigured: isUpstashHtfConfigured(upstashCfg),
        axiomConfigured: Boolean(readRuntimeEnv("AXIOM_API_KEY")),
        supabaseConfigured: Boolean(
            readRuntimeEnv("SUPABASE_URL") &&
            (readRuntimeEnv("SUPABASE_SERVICE_ROLE_KEY") || readRuntimeEnv("SERVICE_ROLE_KEY"))
        ),
        scanInFlight: Boolean(inFlightCyclePromise)
    };
}

export async function handleExternalHttpRequest(
    req: Request,
    options: { platform?: string; defaultTriggerSource?: string } = {}
): Promise<Response> {
    const url = new URL(req.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";
    const logger = createFunctionLogger("external-http-runner", req);

    if (req.method === "GET" && (path === "/" || path === "/health" || path === "/api/health")) {
        return new Response(JSON.stringify(buildHealthPayload(options.platform || "external-http")), {
            status: 200,
            headers: { "Content-Type": "application/json" }
        });
    }

    if (req.method !== "POST") {
        return new Response(JSON.stringify({ error: "Method not allowed" }), {
            status: 405,
            headers: { "Content-Type": "application/json" }
        });
    }

    const supabaseUrl = readRuntimeEnv("SUPABASE_URL");
    const serviceKey = readRuntimeEnv("SUPABASE_SERVICE_ROLE_KEY") || readRuntimeEnv("SERVICE_ROLE_KEY");
    if (!(await isAuthorizedExternalCaller(req, supabaseUrl, serviceKey))) {
        logger.warn("auth_external", "UNAUTHORIZED", "Rejected unauthorized call to external runner", { httpStatus: 401 });
        await logger.flush();
        return new Response(JSON.stringify({ error: "Unauthorized", requestId: logger.requestId }), {
            status: 401,
            headers: { "Content-Type": "application/json" }
        });
    }

    let body: { force?: boolean; triggerSource?: string; dryRun?: boolean } = {};
    try {
        const raw = await req.text();
        if (raw.trim()) body = JSON.parse(raw);
    } catch {
        // Default empty body
    }

    try {
        const report = await triggerSingleFlightCycle({
            force: body.force === true,
            triggerSource: body.triggerSource || options.defaultTriggerSource || "external_http",
            requestId: logger.requestId,
            dryRun: body.dryRun === true
        });
        return new Response(JSON.stringify(report), {
            status: 200,
            headers: { "Content-Type": "application/json" }
        });
    } catch (err) {
        const errMsg = sanitizeLogMessage(err);
        logger.error("http_run", "EXTERNAL_RUNNER_FAILED", errMsg, { httpStatus: 500 });
        await logger.flush();
        return new Response(JSON.stringify({
            success: false,
            error: errMsg,
            requestId: logger.requestId
        }), {
            status: 500,
            headers: { "Content-Type": "application/json" }
        });
    }
}
