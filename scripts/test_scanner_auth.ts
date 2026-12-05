import assert from "node:assert/strict";
import {
    authorizeDispatcherCaller,
    buildInternalServiceHeaders,
    isServiceRoleAuthorized,
    resetAuthCachesForTest
} from "../supabase/functions/_shared/auth.ts";

function makeJwt(payload: Record<string, unknown>): string {
    const header = Buffer.from(JSON.stringify({ alg: "HS256", typ: "JWT" })).toString("base64url");
    const body = Buffer.from(JSON.stringify(payload)).toString("base64url");
    return `${header}.${body}.signature`;
}

const SUPABASE_URL = "https://lfvwimnopnjprtexdsga.supabase.co";
const ENV_SERVICE_KEY = "sb_secret_test_env_service_key_123456";
const ROTATED_SERVICE_JWT = makeJwt({
    role: "service_role",
    ref: "lfvwimnopnjprtexdsga",
    exp: Math.floor(Date.now() / 1000) + 3600
});
const EXPIRED_SERVICE_JWT = makeJwt({
    role: "service_role",
    ref: "lfvwimnopnjprtexdsga",
    exp: Math.floor(Date.now() / 1000) - 3600
});
const ANON_JWT = makeJwt({
    role: "anon",
    ref: "lfvwimnopnjprtexdsga",
    exp: Math.floor(Date.now() / 1000) + 3600
});
const EXPIRED_ANON_JWT = makeJwt({
    role: "anon",
    ref: "lfvwimnopnjprtexdsga",
    exp: Math.floor(Date.now() / 1000) - 3600
});
const USER_JWT = makeJwt({
    role: "authenticated",
    sub: "user-123",
    exp: Math.floor(Date.now() / 1000) + 3600
});
const PUBLISHABLE_KEY = "sb_publishable_test_client_key_123";

let passed = 0;
let failed = 0;

async function test(name: string, fn: () => Promise<void>) {
    resetAuthCachesForTest();
    try {
        await fn();
        passed++;
        console.log(`PASS: ${name}`);
    } catch (err) {
        failed++;
        console.error(`FAIL: ${name}`, err);
    }
}

await test("isServiceRoleAuthorized rejects empty/missing headers", async () => {
    const req = new Request(`${SUPABASE_URL}/functions/v1/scanner-worker`, { method: "POST" });
    const ok = await isServiceRoleAuthorized(req, SUPABASE_URL, ENV_SERVICE_KEY, async () => {
        throw new Error("network should not be called");
    });
    assert.equal(ok, false);
});

await test("isServiceRoleAuthorized accepts exact env service key in Bearer or apikey", async () => {
    const req1 = new Request(`${SUPABASE_URL}/functions/v1/scanner-worker`, {
        method: "POST",
        headers: { Authorization: `Bearer ${ENV_SERVICE_KEY}` }
    });
    const req2 = new Request(`${SUPABASE_URL}/functions/v1/scanner-worker`, {
        method: "POST",
        headers: { apikey: ENV_SERVICE_KEY }
    });
    assert.equal(await isServiceRoleAuthorized(req1, SUPABASE_URL, ENV_SERVICE_KEY), true);
    assert.equal(await isServiceRoleAuthorized(req2, SUPABASE_URL, ENV_SERVICE_KEY), true);
});

await test("isServiceRoleAuthorized rejects anon key and expired service JWT", async () => {
    const anonReq = new Request(`${SUPABASE_URL}/functions/v1/scanner-worker`, {
        method: "POST",
        headers: { Authorization: `Bearer ${ANON_JWT}`, apikey: ANON_JWT }
    });
    const expiredReq = new Request(`${SUPABASE_URL}/functions/v1/scanner-worker`, {
        method: "POST",
        headers: { Authorization: `Bearer ${EXPIRED_SERVICE_JWT}`, apikey: EXPIRED_SERVICE_JWT }
    });
    assert.equal(
        await isServiceRoleAuthorized(anonReq, SUPABASE_URL, ENV_SERVICE_KEY, async () => new Response(null, { status: 401 })),
        false
    );
    assert.equal(
        await isServiceRoleAuthorized(expiredReq, SUPABASE_URL, ENV_SERVICE_KEY, async () => {
            throw new Error("expired JWT must be rejected before network verification");
        }),
        false
    );
});

await test("isServiceRoleAuthorized verifies rotated service_role JWT via Auth Admin API and caches", async () => {
    let fetchCalls = 0;
    const mockFetch: typeof fetch = async (input) => {
        fetchCalls++;
        assert.match(String(input), /\/auth\/v1\/admin\/users\?per_page=1$/);
        return new Response("{}", { status: 200 });
    };
    const req = new Request(`${SUPABASE_URL}/functions/v1/scanner-worker`, {
        method: "POST",
        headers: { Authorization: `Bearer ${ROTATED_SERVICE_JWT}` }
    });
    assert.equal(await isServiceRoleAuthorized(req, SUPABASE_URL, ENV_SERVICE_KEY, mockFetch), true);
    assert.equal(await isServiceRoleAuthorized(req, SUPABASE_URL, ENV_SERVICE_KEY, mockFetch), true);
    assert.equal(fetchCalls, 1);
});

await test("authorizeDispatcherCaller identifies service_role vs client_anon vs authenticated vs rejected", async () => {
    const svcReq = new Request(`${SUPABASE_URL}/functions/v1/scanner-dispatcher`, {
        method: "POST",
        headers: { Authorization: `Bearer ${ENV_SERVICE_KEY}`, apikey: ENV_SERVICE_KEY }
    });
    const svcRes = await authorizeDispatcherCaller(svcReq, SUPABASE_URL, ENV_SERVICE_KEY);
    assert.deepEqual(svcRes, { authorized: true, role: "service_role" });

    // Android sb_publishable_ key (apikey header only, no Authorization Bearer)
    const pubReq = new Request(`${SUPABASE_URL}/functions/v1/scanner-dispatcher`, {
        method: "POST",
        headers: { apikey: PUBLISHABLE_KEY }
    });
    const pubRes = await authorizeDispatcherCaller(pubReq, SUPABASE_URL, ENV_SERVICE_KEY, async (input, init) => {
        assert.match(String(input), /\/rest\/v1\/scanner_cycles/);
        assert.equal((init?.headers as Record<string, string>)?.apikey, PUBLISHABLE_KEY);
        return new Response("[]", { status: 200 });
    });
    assert.deepEqual(pubRes, { authorized: true, role: "client_anon" });

    // Legacy anon JWT
    const anonReq = new Request(`${SUPABASE_URL}/functions/v1/scanner-dispatcher`, {
        method: "POST",
        headers: { apikey: ANON_JWT, Authorization: `Bearer ${ANON_JWT}` }
    });
    const anonRes = await authorizeDispatcherCaller(anonReq, SUPABASE_URL, ENV_SERVICE_KEY, async () => {
        return new Response("[]", { status: 200 });
    });
    assert.deepEqual(anonRes, { authorized: true, role: "client_anon" });

    // Authenticated user JWT
    const userReq = new Request(`${SUPABASE_URL}/functions/v1/scanner-dispatcher`, {
        method: "POST",
        headers: { apikey: PUBLISHABLE_KEY, Authorization: `Bearer ${USER_JWT}` }
    });
    const userRes = await authorizeDispatcherCaller(userReq, SUPABASE_URL, ENV_SERVICE_KEY, async (input) => {
        assert.match(String(input), /\/auth\/v1\/user$/);
        return new Response("{\"id\":\"user-123\"}", { status: 200 });
    });
    assert.deepEqual(userRes, { authorized: true, role: "authenticated" });

    // Expired anon JWT rejected
    const expiredReq = new Request(`${SUPABASE_URL}/functions/v1/scanner-dispatcher`, {
        method: "POST",
        headers: { apikey: EXPIRED_ANON_JWT }
    });
    const expiredRes = await authorizeDispatcherCaller(expiredReq, SUPABASE_URL, ENV_SERVICE_KEY, async () => {
        return new Response("[]", { status: 200 });
    });
    assert.deepEqual(expiredRes, { authorized: false, role: "none" });

    // Invalid key rejected with 401 behavior
    const badReq = new Request(`${SUPABASE_URL}/functions/v1/scanner-dispatcher`, {
        method: "POST",
        headers: { apikey: "random_bad_key", Authorization: "Bearer random_bad_key" }
    });
    const badRes = await authorizeDispatcherCaller(badReq, SUPABASE_URL, ENV_SERVICE_KEY, async () => {
        return new Response("{}", { status: 401 });
    });
    assert.deepEqual(badRes, { authorized: false, role: "none" });
});

await test("buildInternalServiceHeaders formats sb_secret_ vs JWT internal function headers", async () => {
    const secretHeaders = buildInternalServiceHeaders(ENV_SERVICE_KEY, "req_12345");
    assert.equal(secretHeaders.apikey, ENV_SERVICE_KEY);
    assert.equal(secretHeaders.Authorization, undefined);
    assert.equal(secretHeaders["x-request-id"], "req_12345");

    const jwtHeaders = buildInternalServiceHeaders(ROTATED_SERVICE_JWT, "req_67890");
    assert.equal(jwtHeaders.apikey, ROTATED_SERVICE_JWT);
    assert.equal(jwtHeaders.Authorization, `Bearer ${ROTATED_SERVICE_JWT}`);
    assert.equal(jwtHeaders["x-request-id"], "req_67890");
});

await test("All 5 privileged Edge Functions require isServiceRoleAuthorized while scanner-dispatcher uses authorizeDispatcherCaller", async () => {
    const fs = await import("node:fs");
    const path = await import("node:path");

    const privilegedFunctions = [
        "scanner-worker",
        "fcm-notifier",
        "price-watcher",
        "elliott-ai-analyzer",
        "institutional-ai-analyst"
    ];
    for (const fn of privilegedFunctions) {
        const src = fs.readFileSync(path.resolve(process.cwd(), "supabase/functions", fn, "index.ts"), "utf8");
        assert.ok(src.includes("isServiceRoleAuthorized("), `${fn} must call isServiceRoleAuthorized()`);
        assert.ok(!src.includes("authorizeDispatcherCaller("), `${fn} must NOT accept client anon keys`);
    }

    const dispatcherSrc = fs.readFileSync(path.resolve(process.cwd(), "supabase/functions/scanner-dispatcher/index.ts"), "utf8");
    assert.ok(dispatcherSrc.includes("authorizeDispatcherCaller("), "scanner-dispatcher must use authorizeDispatcherCaller()");
});

console.log(`\nScanner Auth Tests Summary: ${passed} PASSED, ${failed} FAILED`);
if (failed > 0) process.exit(1);
