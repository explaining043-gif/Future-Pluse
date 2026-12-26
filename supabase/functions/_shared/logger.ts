export interface StructuredLogFields {
    executionId: string;
    requestId: string;
    functionName: string;
    operation: string;
    errorCode?: string | null;
    message: string;
    httpStatus?: number | null;
    timestamp: string;
    retryCount?: number | null;
    details?: Record<string, unknown>;
}

const SECRET_PATTERNS: Array<[RegExp, string]> = [
    [/Bearer\s+[A-Za-z0-9\-._~+/]+=*/gi, "Bearer [REDACTED]"],
    [/AWS4-HMAC-SHA256\s+Credential=[^,\s]+,\s*SignedHeaders=[^,\s]+,\s*Signature=[A-Fa-f0-9]+/gi, "AWS4-HMAC-SHA256 [REDACTED]"],
    [/sb_secret_[A-Za-z0-9_\-]+/gi, "sb_secret_[REDACTED]"],
    [/sb_publishable_[A-Za-z0-9_\-]+/gi, "sb_publishable_[REDACTED]"],
    [/eyJ[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}/g, "[REDACTED_JWT]"],
    [/xaat-[A-Za-z0-9_\-]{16,}/gi, "xaat-[REDACTED]"],
    [/ddp_[A-Za-z0-9_\-]{16,}/gi, "ddp_[REDACTED]"],
    [/AIza[0-9A-Za-z\-_]{20,}/g, "[REDACTED_API_KEY]"],
    [/-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----/g, "[REDACTED_PRIVATE_KEY]"],
    [/(password|secret|private_key|access_token|service_role_key|apikey|auth_token|rest_token|deploy_token|secret_access_key|access_key_id)\s*[:=]\s*["']?[^"',\s}]+["']?/gi, "$1=[REDACTED]"]
];

export function sanitizeLogMessage(raw: unknown): string {
    const str = raw instanceof Error
        ? (raw.message || raw.name || "Error")
        : typeof raw === "string"
            ? raw
            : (() => {
                try {
                    return JSON.stringify(raw);
                } catch {
                    return String(raw);
                }
            })();

    let sanitized = str;
    for (const [pattern, replacement] of SECRET_PATTERNS) {
        sanitized = sanitized.replace(pattern, replacement);
    }
    return sanitized.length > 1000 ? `${sanitized.slice(0, 997)}...` : sanitized;
}

export function extractOrCreateRequestId(req?: Request): string {
    const headerVal = req?.headers?.get("x-request-id")?.trim()
        || req?.headers?.get("sb-request-id")?.trim()
        || req?.headers?.get("x-correlation-id")?.trim();
    if (headerVal && /^[A-Za-z0-9._\-:]{4,80}$/.test(headerVal)) {
        return headerVal;
    }
    return `req_${crypto.randomUUID().replace(/-/g, "").slice(0, 16)}`;
}

const AXIOM_INGEST_BASE = "https://api.axiom.co/v1/datasets";

function readEnv(key: string): string {
    try {
        const denoVal = (globalThis as any).Deno?.env?.get?.(key);
        if (denoVal !== undefined && denoVal !== null) return String(denoVal).trim();
    } catch {
        // Ignore missing Deno global
    }
    try {
        const nodeVal = (globalThis as any).process?.env?.[key];
        if (nodeVal !== undefined && nodeVal !== null) return String(nodeVal).trim();
    } catch {
        // Ignore missing process global
    }
    return "";
}

function shouldEmitForLevel(level: "INFO" | "WARN" | "ERROR", configuredLevel: string): boolean {
    const norm = configuredLevel.trim().toUpperCase();
    if (norm === "ERROR") return level === "ERROR";
    if (norm === "WARN") return level === "WARN" || level === "ERROR";
    return true;
}

export function createFunctionLogger(functionName: string, req?: Request) {
    const requestId = extractOrCreateRequestId(req);
    const executionId = `exec_${crypto.randomUUID().replace(/-/g, "").slice(0, 16)}`;
    const axiomBuffer: Array<Record<string, unknown>> = [];

    const flush = async (): Promise<void> => {
        if (axiomBuffer.length === 0) return;
        const axiomKey = readEnv("AXIOM_API_KEY");
        if (!axiomKey) {
            axiomBuffer.length = 0;
            return;
        }
        const dataset = readEnv("AXIOM_DATASET") || "futurespulse-logs";
        const batch = axiomBuffer.splice(0, axiomBuffer.length);
        try {
            const resp = await fetch(`${AXIOM_INGEST_BASE}/${encodeURIComponent(dataset)}/ingest`, {
                method: "POST",
                headers: {
                    "Authorization": `Bearer ${axiomKey}`,
                    "Content-Type": "application/json"
                },
                body: JSON.stringify(batch),
                signal: AbortSignal.timeout(4000)
            });
            await resp.text().catch(() => "");
        } catch {
            // Never fail or trigger extra Supabase console.error logs if Axiom ingest rejects
        }
    };

    const scheduleAxiomFlush = () => {
        if (axiomBuffer.length === 0 || !readEnv("AXIOM_API_KEY")) return;
        const p = flush();
        const rt = (globalThis as any).EdgeRuntime;
        if (rt && typeof rt.waitUntil === "function") {
            rt.waitUntil(p);
        }
    };

    const emit = (
        level: "INFO" | "WARN" | "ERROR",
        params: {
            operation: string;
            errorCode?: string | null;
            message: unknown;
            httpStatus?: number | null;
            retryCount?: number | null;
            details?: Record<string, unknown>;
        }
    ): StructuredLogFields => {
        const entry: StructuredLogFields = {
            executionId,
            requestId,
            functionName,
            operation: params.operation,
            errorCode: params.errorCode ?? null,
            message: sanitizeLogMessage(params.message),
            httpStatus: params.httpStatus ?? null,
            timestamp: new Date().toISOString(),
            retryCount: params.retryCount ?? 0,
            ...(params.details ? { details: params.details } : {})
        };

        if (readEnv("AXIOM_API_KEY")) {
            const axiomLevel = readEnv("AXIOM_LOG_LEVEL") || "INFO";
            if (shouldEmitForLevel(level, axiomLevel)) {
                axiomBuffer.push({ _time: entry.timestamp, level, ...entry });
            }
        }

        const configuredLevel = readEnv("LOG_LEVEL") || "INFO";
        if (!shouldEmitForLevel(level, configuredLevel)) {
            return entry;
        }

        const line = JSON.stringify({ level, ...entry });
        if (level === "ERROR") {
            console.error(line);
        } else if (level === "WARN") {
            console.warn(line);
        } else {
            console.log(line);
        }
        return entry;
    };

    const responseHeaders = (extra: Record<string, string> = {}): Record<string, string> => {
        scheduleAxiomFlush();
        return {
            "Content-Type": "application/json",
            "x-request-id": requestId,
            "x-execution-id": executionId,
            ...extra
        };
    };

    return {
        requestId,
        executionId,
        flush,
        info: (
            operation: string,
            message: unknown,
            opts: { httpStatus?: number; retryCount?: number; details?: Record<string, unknown> } = {}
        ) => emit("INFO", { operation, message, errorCode: null, ...opts }),
        warn: (
            operation: string,
            errorCode: string,
            message: unknown,
            opts: { httpStatus?: number; retryCount?: number; details?: Record<string, unknown> } = {}
        ) => emit("WARN", { operation, errorCode, message, ...opts }),
        error: (
            operation: string,
            errorCode: string,
            message: unknown,
            opts: { httpStatus?: number; retryCount?: number; details?: Record<string, unknown> } = {}
        ) => emit("ERROR", { operation, errorCode, message, ...opts }),
        responseHeaders
    };
}

export async function persistExecutionLog(
    supabase: any,
    params: {
        cycleId?: string | null;
        level: "INFO" | "WARN" | "ERROR";
        entry: StructuredLogFields;
    }
): Promise<void> {
    if (!supabase) return;
    try {
        const { error } = await supabase.from("scanner_execution_logs").insert({
            cycle_id: params.cycleId ?? null,
            level: params.level,
            message: `[${params.entry.functionName}:${params.entry.operation}] ${params.entry.message}`,
            details: {
                executionId: params.entry.executionId,
                requestId: params.entry.requestId,
                functionName: params.entry.functionName,
                operation: params.entry.operation,
                errorCode: params.entry.errorCode,
                httpStatus: params.entry.httpStatus,
                retryCount: params.entry.retryCount,
                timestamp: params.entry.timestamp,
                ...(params.entry.details ?? {})
            }
        });
        if (error) {
            console.error(JSON.stringify({
                level: "ERROR",
                executionId: params.entry.executionId,
                requestId: params.entry.requestId,
                functionName: params.entry.functionName,
                operation: "persist_execution_log",
                errorCode: "DB_LOG_INSERT_FAILED",
                message: sanitizeLogMessage(error.message),
                httpStatus: null,
                timestamp: new Date().toISOString(),
                retryCount: 0
            }));
        }
    } catch (logErr) {
        console.error(JSON.stringify({
            level: "ERROR",
            executionId: params.entry.executionId,
            requestId: params.entry.requestId,
            functionName: params.entry.functionName,
            operation: "persist_execution_log",
            errorCode: "DB_LOG_EXCEPTION",
            message: sanitizeLogMessage(logErr),
            httpStatus: null,
            timestamp: new Date().toISOString(),
            retryCount: 0
        }));
    }
}
