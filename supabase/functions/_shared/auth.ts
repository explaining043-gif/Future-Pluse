export type DispatcherCallerRole = "service_role" | "authenticated" | "client_anon" | "none";

export interface DispatcherAuthResult {
    authorized: boolean;
    role: DispatcherCallerRole;
}

const VERIFIED_SERVICE_CACHE = new Map<string, number>();
const VERIFIED_CLIENT_CACHE = new Map<string, { role: DispatcherCallerRole; expiresAtMs: number }>();
const CACHE_TTL_MS = 10 * 60 * 1000;

function envGet(key: string): string | undefined {
    try {
        return (globalThis as any).Deno?.env?.get?.(key);
    } catch {
        return undefined;
    }
}

function splitSecretList(raw: string | undefined): string[] {
    if (!raw) return [];
    return raw
        .split(/[\s,;]+/)
        .map((s) => s.trim())
        .filter((s) => s.length > 0);
}

function constantTimeEqual(a: string, b: string): boolean {
    if (!a || !b) return false;
    const enc = new TextEncoder();
    const aBytes = enc.encode(a);
    const bBytes = enc.encode(b);
    const len = Math.max(aBytes.length, bBytes.length);
    let diff = aBytes.length ^ bBytes.length;
    for (let i = 0; i < len; i++) {
        diff |= (aBytes[i % aBytes.length] ?? 0) ^ (bBytes[i % bBytes.length] ?? 0);
    }
    return diff === 0;
}

async function sha256Hex(value: string): Promise<string> {
    const bytes = new TextEncoder().encode(value);
    const digest = await crypto.subtle.digest("SHA-256", bytes);
    return Array.from(new Uint8Array(digest))
        .map((b) => b.toString(16).padStart(2, "0"))
        .join("");
}

function extractRequestTokens(req: Request): {
    bearerToken: string | null;
    apiKeyHeader: string | null;
    candidates: string[];
} {
    const authHeader = req.headers.get("authorization") ?? req.headers.get("Authorization") ?? "";
    const bearerMatch = authHeader.match(/^\s*Bearer\s+(.+?)\s*$/i);
    const bearerToken = bearerMatch?.[1]?.trim() || null;
    const apiKeyHeader = (req.headers.get("apikey") ?? req.headers.get("x-api-key") ?? "").trim() || null;

    const candidates: string[] = [];
    if (bearerToken) candidates.push(bearerToken);
    if (apiKeyHeader && apiKeyHeader !== bearerToken) candidates.push(apiKeyHeader);
    return { bearerToken, apiKeyHeader, candidates };
}

function decodeJwtPayload(token: string): Record<string, unknown> | null {
    const parts = token.split(".");
    if (parts.length !== 3 || !token.startsWith("eyJ")) return null;
    try {
        const b64 = parts[1].replace(/-/g, "+").replace(/_/g, "/");
        const padded = b64 + "=".repeat((4 - (b64.length % 4)) % 4);
        const jsonStr = atob(padded);
        const parsed = JSON.parse(jsonStr);
        return parsed && typeof parsed === "object" ? parsed : null;
    } catch {
        return null;
    }
}

function isNonExpiredJwt(payload: Record<string, unknown>): boolean {
    const exp = Number(payload.exp);
    if (Number.isFinite(exp) && exp > 0) {
        return exp * 1000 > Date.now() - 30_000;
    }
    return true;
}

function looksLikeServiceCredential(token: string): boolean {
    if (token.startsWith("sb_secret_")) return true;
    const payload = decodeJwtPayload(token);
    if (!payload) return false;
    return payload.role === "service_role" && isNonExpiredJwt(payload);
}

function looksLikeAnonCredential(token: string): boolean {
    if (token.startsWith("sb_publishable_")) return true;
    const payload = decodeJwtPayload(token);
    if (!payload) return false;
    return payload.role === "anon" && isNonExpiredJwt(payload);
}

function looksLikeUserJwt(token: string): boolean {
    const payload = decodeJwtPayload(token);
    if (!payload) return false;
    return payload.role === "authenticated" && isNonExpiredJwt(payload);
}

export function resetAuthCachesForTest(): void {
    VERIFIED_SERVICE_CACHE.clear();
    VERIFIED_CLIENT_CACHE.clear();
}

export async function isServiceRoleAuthorized(
    req: Request,
    supabaseUrl: string,
    supabaseServiceKey: string,
    fetchFn: typeof fetch = fetch
): Promise<boolean> {
    const { candidates } = extractRequestTokens(req);
    if (candidates.length === 0) return false;

    const expectedSecrets = new Set<string>([
        supabaseServiceKey.trim(),
        ...splitSecretList(envGet("SUPABASE_SERVICE_ROLE_KEY")),
        ...splitSecretList(envGet("SUPABASE_SECRET_KEYS")),
        ...splitSecretList(envGet("SERVICE_ROLE_KEY"))
    ].filter((k) => k.length > 0));

    for (const candidate of candidates) {
        for (const expected of expectedSecrets) {
            if (constantTimeEqual(candidate, expected)) {
                return true;
            }
        }
    }

    // Support rotated service_role JWTs or sb_secret_ keys verified directly by Supabase Auth Admin API
    const cleanUrl = supabaseUrl.replace(/\/+$/, "");
    for (const candidate of candidates) {
        if (!looksLikeServiceCredential(candidate)) continue;

        const cacheKey = await sha256Hex(`${cleanUrl}|svc|${candidate}`);
        const cachedUntil = VERIFIED_SERVICE_CACHE.get(cacheKey) ?? 0;
        if (cachedUntil > Date.now()) {
            return true;
        }

        try {
            const headers: Record<string, string> = { "apikey": candidate };
            if (candidate.startsWith("eyJ")) {
                headers["Authorization"] = `Bearer ${candidate}`;
            }
            const resp = await fetchFn(`${cleanUrl}/auth/v1/admin/users?per_page=1`, {
                method: "GET",
                headers,
                signal: AbortSignal.timeout(5000)
            });
            await resp.body?.cancel?.();
            if (resp.ok) {
                VERIFIED_SERVICE_CACHE.set(cacheKey, Date.now() + CACHE_TTL_MS);
                return true;
            }
        } catch {
            // Network/timeout verifying token -> fail closed
        }
    }

    return false;
}

export async function authorizeDispatcherCaller(
    req: Request,
    supabaseUrl: string,
    supabaseServiceKey: string,
    fetchFn: typeof fetch = fetch
): Promise<DispatcherAuthResult> {
    if (await isServiceRoleAuthorized(req, supabaseUrl, supabaseServiceKey, fetchFn)) {
        return { authorized: true, role: "service_role" };
    }

    const { bearerToken, apiKeyHeader, candidates } = extractRequestTokens(req);
    if (candidates.length === 0) {
        return { authorized: false, role: "none" };
    }

    const expectedPublicKeys = new Set<string>([
        ...splitSecretList(envGet("SUPABASE_ANON_KEY")),
        ...splitSecretList(envGet("SUPABASE_PUBLISHABLE_KEY")),
        ...splitSecretList(envGet("SUPABASE_PUBLISHABLE_KEYS"))
    ].filter((k) => k.length > 0));

    for (const candidate of candidates) {
        for (const expected of expectedPublicKeys) {
            if (constantTimeEqual(candidate, expected)) {
                return { authorized: true, role: "client_anon" };
            }
        }
    }

    const cleanUrl = supabaseUrl.replace(/\/+$/, "");

    // Verify authenticated user JWT if provided alongside an apikey
    if (bearerToken && looksLikeUserJwt(bearerToken)) {
        const apiKeyForAuth = apiKeyHeader || splitSecretList(envGet("SUPABASE_ANON_KEY"))[0] || supabaseServiceKey;
        const cacheKey = await sha256Hex(`${cleanUrl}|user|${bearerToken}`);
        const cached = VERIFIED_CLIENT_CACHE.get(cacheKey);
        if (cached && cached.expiresAtMs > Date.now()) {
            return { authorized: true, role: cached.role };
        }
        try {
            const resp = await fetchFn(`${cleanUrl}/auth/v1/user`, {
                method: "GET",
                headers: {
                    "apikey": apiKeyForAuth,
                    "Authorization": `Bearer ${bearerToken}`
                },
                signal: AbortSignal.timeout(5000)
            });
            await resp.body?.cancel?.();
            if (resp.ok) {
                VERIFIED_CLIENT_CACHE.set(cacheKey, {
                    role: "authenticated",
                    expiresAtMs: Date.now() + CACHE_TTL_MS
                });
                return { authorized: true, role: "authenticated" };
            }
        } catch {
            // Fall through to anon key verification
        }
    }

    // Verify sb_publishable_ or anon JWT against this project's public PostgREST endpoint
    for (const candidate of candidates) {
        if (!looksLikeAnonCredential(candidate)) continue;
        const cacheKey = await sha256Hex(`${cleanUrl}|anon|${candidate}`);
        const cached = VERIFIED_CLIENT_CACHE.get(cacheKey);
        if (cached && cached.expiresAtMs > Date.now()) {
            return { authorized: true, role: cached.role };
        }
        try {
            const headers: Record<string, string> = { "apikey": candidate };
            if (candidate.startsWith("eyJ")) {
                headers["Authorization"] = `Bearer ${candidate}`;
            }
            const resp = await fetchFn(`${cleanUrl}/rest/v1/scanner_cycles?select=cycle_id&limit=1`, {
                method: "GET",
                headers,
                signal: AbortSignal.timeout(5000)
            });
            await resp.body?.cancel?.();
            if (resp.ok) {
                VERIFIED_CLIENT_CACHE.set(cacheKey, {
                    role: "client_anon",
                    expiresAtMs: Date.now() + CACHE_TTL_MS
                });
                return { authorized: true, role: "client_anon" };
            }
        } catch {
            // Fail closed
        }
    }

    return { authorized: false, role: "none" };
}

export function buildInternalServiceHeaders(
    serviceKey: string,
    requestId?: string
): Record<string, string> {
    const cleanKey = serviceKey.trim();
    const headers: Record<string, string> = {
        "Content-Type": "application/json",
        "apikey": cleanKey
    };
    if (!cleanKey.startsWith("sb_secret_")) {
        headers["Authorization"] = `Bearer ${cleanKey}`;
    }
    if (requestId && requestId.trim().length > 0) {
        headers["x-request-id"] = requestId.trim();
    }
    return headers;
}

