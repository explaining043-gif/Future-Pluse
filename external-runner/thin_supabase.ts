import { buildInternalServiceHeaders } from "../supabase/functions/_shared/auth.ts";
import { sanitizeLogMessage } from "../supabase/functions/_shared/logger.ts";

export interface SupabaseQueryResult<T = any> {
    data: T | null;
    error: { message: string; code?: string | null } | null;
    count: number | null;
}

function encodeInList(values: unknown[]): string {
    const formatted = values.map((v) => {
        if (typeof v === "number" || typeof v === "boolean") return String(v);
        const s = String(v ?? "");
        if (/^[A-Za-z0-9_.\-:]+$/.test(s)) return s;
        return `"${s.replace(/\\/g, "\\\\").replace(/"/g, '\\"')}"`;
    });
    return `(${formatted.join(",")})`;
}

function parseExactCountFromContentRange(header: string | null): number | null {
    if (!header) return null;
    const slashIdx = header.indexOf("/");
    if (slashIdx === -1) return null;
    const rawTotal = header.slice(slashIdx + 1).trim();
    if (!rawTotal || rawTotal === "*") return null;
    const parsed = Number(rawTotal);
    return Number.isFinite(parsed) ? parsed : null;
}

class ThinQueryBuilder implements PromiseLike<SupabaseQueryResult<any>> {
    private readonly baseUrl: string;
    private readonly serviceKey: string;
    private readonly table: string;
    private readonly fetchFn: typeof fetch;
    private readonly filters: Array<[string, string]> = [];
    private selectCols: string | null = null;
    private countMode: "exact" | null = null;
    private headOnly = false;
    private orderSpec: string | null = null;
    private limitCount: number | null = null;
    private singleMode: "none" | "single" | "maybeSingle" = "none";
    private method: "GET" | "POST" | "PATCH" = "GET";
    private bodyPayload: unknown = undefined;
    private preferParts: string[] = [];

    constructor(baseUrl: string, serviceKey: string, table: string, fetchFn: typeof fetch) {
        this.baseUrl = baseUrl.replace(/\/+$/, "");
        this.serviceKey = serviceKey.trim();
        this.table = table;
        this.fetchFn = fetchFn;
    }

    select(columns = "*", options?: { count?: "exact"; head?: boolean }): this {
        this.selectCols = columns.replace(/\s+/g, "");
        if (options?.count === "exact") this.countMode = "exact";
        if (options?.head === true) this.headOnly = true;
        return this;
    }

    insert(payload: unknown, options?: { count?: "exact" }): this {
        this.method = "POST";
        this.bodyPayload = payload;
        if (options?.count === "exact") this.countMode = "exact";
        return this;
    }

    upsert(
        payload: unknown,
        options?: { onConflict?: string; ignoreDuplicates?: boolean; minimalReturn?: boolean }
    ): this {
        this.method = "POST";
        this.bodyPayload = payload;
        if (options?.onConflict) {
            this.filters.push(["on_conflict", options.onConflict]);
        }
        this.preferParts.push(
            options?.ignoreDuplicates ? "resolution=ignore-duplicates" : "resolution=merge-duplicates"
        );
        if (options?.minimalReturn) {
            this.preferParts.push("return=minimal");
        }
        return this;
    }

    update(payload: unknown, options?: { count?: "exact"; minimalReturn?: boolean }): this {
        this.method = "PATCH";
        this.bodyPayload = payload;
        if (options?.count === "exact") this.countMode = "exact";
        if (options?.minimalReturn) {
            this.preferParts.push("return=minimal");
        }
        return this;
    }

    eq(col: string, val: unknown): this {
        this.filters.push([col, `eq.${String(val)}`]);
        return this;
    }

    gt(col: string, val: unknown): this {
        this.filters.push([col, `gt.${String(val)}`]);
        return this;
    }

    gte(col: string, val: unknown): this {
        this.filters.push([col, `gte.${String(val)}`]);
        return this;
    }

    lt(col: string, val: unknown): this {
        this.filters.push([col, `lt.${String(val)}`]);
        return this;
    }

    lte(col: string, val: unknown): this {
        this.filters.push([col, `lte.${String(val)}`]);
        return this;
    }

    in(col: string, values: unknown[]): this {
        this.filters.push([col, `in.${encodeInList(values)}`]);
        return this;
    }

    order(col: string, opts?: { ascending?: boolean }): this {
        this.orderSpec = `${col}.${opts?.ascending === false ? "desc" : "asc"}`;
        return this;
    }

    limit(count: number): this {
        this.limitCount = Math.max(0, Math.floor(count));
        return this;
    }

    single(): this {
        this.singleMode = "single";
        return this;
    }

    maybeSingle(): this {
        this.singleMode = "maybeSingle";
        return this;
    }

    private buildUrl(): string {
        const params = new URLSearchParams();
        if (this.selectCols) {
            params.set("select", this.selectCols);
        }
        for (const [k, v] of this.filters) {
            params.append(k, v);
        }
        if (this.orderSpec) {
            params.set("order", this.orderSpec);
        }
        if (this.limitCount !== null) {
            params.set("limit", String(this.limitCount));
        }
        const qs = params.toString();
        return `${this.baseUrl}/rest/v1/${this.table}${qs ? `?${qs}` : ""}`;
    }

    async execute(): Promise<SupabaseQueryResult<any>> {
        const url = this.buildUrl();
        const headers = buildInternalServiceHeaders(this.serviceKey);
        const prefer = [...this.preferParts];
        if (this.countMode === "exact") {
            prefer.push("count=exact");
        }
        if ((this.method === "POST" || this.method === "PATCH") && !prefer.some((p) => p.startsWith("return="))) {
            prefer.push(this.selectCols ? "return=representation" : "return=minimal");
        }
        if (prefer.length > 0) {
            headers["Prefer"] = prefer.join(",");
        }

        const effectiveMethod = this.headOnly ? "HEAD" : this.method;
        try {
            const resp = await this.fetchFn(url, {
                method: effectiveMethod,
                headers,
                body: effectiveMethod === "GET" || effectiveMethod === "HEAD"
                    ? undefined
                    : JSON.stringify(this.bodyPayload),
                signal: AbortSignal.timeout(12_000)
            });

            const count = parseExactCountFromContentRange(resp.headers.get("content-range"));
            const text = effectiveMethod === "HEAD" ? "" : await resp.text().catch(() => "");
            if (!resp.ok) {
                let parsedErr: any = null;
                try {
                    parsedErr = text ? JSON.parse(text) : null;
                } catch {
                    // Ignore non-JSON error
                }
                return {
                    data: null,
                    error: {
                        message: sanitizeLogMessage(parsedErr?.message ?? (text || `PostgREST HTTP ${resp.status}`)),
                        code: parsedErr?.code ?? String(resp.status)
                    },
                    count
                };
            }

            if (effectiveMethod === "HEAD" || !text.trim()) {
                return {
                    data: this.singleMode === "none" ? (this.selectCols ? [] : null) : null,
                    error: null,
                    count
                };
            }

            const parsed = JSON.parse(text);
            if (this.singleMode === "maybeSingle") {
                const row = Array.isArray(parsed) ? (parsed[0] ?? null) : parsed;
                return { data: row, error: null, count };
            }
            if (this.singleMode === "single") {
                const row = Array.isArray(parsed) ? parsed[0] : parsed;
                if (!row) {
                    return {
                        data: null,
                        error: { message: "Expected single row but received 0 rows", code: "PGRST116" },
                        count
                    };
                }
                return { data: row, error: null, count };
            }
            return { data: parsed, error: null, count };
        } catch (err) {
            return {
                data: null,
                error: { message: sanitizeLogMessage(err), code: "NETWORK_ERROR" },
                count: null
            };
        }
    }

    then<TResult1 = SupabaseQueryResult<any>, TResult2 = never>(
        onfulfilled?: ((value: SupabaseQueryResult<any>) => TResult1 | PromiseLike<TResult1>) | null,
        onrejected?: ((reason: unknown) => TResult2 | PromiseLike<TResult2>) | null
    ): Promise<TResult1 | TResult2> {
        return this.execute().then(onfulfilled ?? undefined, onrejected ?? undefined);
    }
}

export class ThinSupabaseRestClient {
    readonly baseUrl: string;
    readonly serviceKey: string;
    private readonly fetchFn: typeof fetch;

    constructor(supabaseUrl: string, supabaseServiceKey: string, fetchFn: typeof fetch = fetch) {
        this.baseUrl = supabaseUrl.trim().replace(/\/+$/, "");
        this.serviceKey = supabaseServiceKey.trim();
        this.fetchFn = fetchFn;
    }

    from(table: string): ThinQueryBuilder {
        return new ThinQueryBuilder(this.baseUrl, this.serviceKey, table, this.fetchFn);
    }

    async rpc<T = any>(fnName: string, params: Record<string, unknown> = {}): Promise<SupabaseQueryResult<T>> {
        const headers = buildInternalServiceHeaders(this.serviceKey);
        try {
            const resp = await this.fetchFn(`${this.baseUrl}/rest/v1/rpc/${encodeURIComponent(fnName)}`, {
                method: "POST",
                headers,
                body: JSON.stringify(params),
                signal: AbortSignal.timeout(12_000)
            });
            const text = await resp.text().catch(() => "");
            if (!resp.ok) {
                let parsedErr: any = null;
                try {
                    parsedErr = text ? JSON.parse(text) : null;
                } catch {
                    // Ignore
                }
                return {
                    data: null,
                    error: {
                        message: sanitizeLogMessage(parsedErr?.message ?? (text || `RPC ${fnName} HTTP ${resp.status}`)),
                        code: parsedErr?.code ?? String(resp.status)
                    },
                    count: null
                };
            }
            const data = text.trim() ? JSON.parse(text) : null;
            return { data: data as T, error: null, count: null };
        } catch (err) {
            return {
                data: null,
                error: { message: sanitizeLogMessage(err), code: "NETWORK_ERROR" },
                count: null
            };
        }
    }

    async invokeFunction(
        functionName: string,
        body: Record<string, unknown>,
        options: { requestId?: string; timeoutMs?: number } = {}
    ): Promise<{ ok: boolean; status: number | null; bodyText: string; errorMessage?: string }> {
        try {
            const resp = await this.fetchFn(`${this.baseUrl}/functions/v1/${encodeURIComponent(functionName)}`, {
                method: "POST",
                headers: buildInternalServiceHeaders(this.serviceKey, options.requestId),
                body: JSON.stringify(body),
                signal: AbortSignal.timeout(options.timeoutMs ?? 12_000)
            });
            const bodyText = await resp.text().catch(() => "");
            if (!resp.ok) {
                return {
                    ok: false,
                    status: resp.status,
                    bodyText,
                    errorMessage: `${functionName} returned HTTP ${resp.status}: ${sanitizeLogMessage(bodyText.slice(0, 220))}`
                };
            }
            return { ok: true, status: resp.status, bodyText };
        } catch (err) {
            return {
                ok: false,
                status: null,
                bodyText: "",
                errorMessage: `${functionName} request failed: ${sanitizeLogMessage(err)}`
            };
        }
    }
}
