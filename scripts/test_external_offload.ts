import assert from "node:assert/strict";
import { runExternalScanCycle } from "../external-runner/cycle_engine.ts";
import { handleExternalHttpRequest } from "../external-runner/http_handler.ts";
import { ThinSupabaseRestClient } from "../external-runner/thin_supabase.ts";
import type { PerpContract } from "../supabase/functions/_shared/binance.ts";
import type { Candle } from "../supabase/functions/_shared/indicators.ts";
import { sanitizeLogMessage } from "../supabase/functions/_shared/logger.ts";
import type { TfCachedPayload } from "../supabase/functions/_shared/mtfEngine.ts";
import {
    decodeHtfShardBlob,
    deterministicShardForSymbol,
    encodeHtfShardBlob,
    isFreshHtfEntry,
    resetUpstashHtfL1CacheForTest,
    shardKeyForIndex,
    UpstashShardedHtfCache
} from "../supabase/functions/_shared/upstashHtfCache.ts";
import { expectedLatestClosedTimeMs, TIMEFRAME_DURATION_MS } from "../supabase/functions/_shared/validator.ts";

let passed = 0;
let failed = 0;

async function runTest(name: string, fn: () => Promise<void> | void) {
    try {
        await fn();
        passed++;
        console.log(`PASS: ${name}`);
    } catch (err) {
        failed++;
        console.error(`FAIL: ${name}`, err);
    }
}

function buildSamplePayload(closedAtMillis: number, bias = "BULLISH"): TfCachedPayload {
    return {
        snapshot: {
            timeframe: "1h",
            closePrice: 64250.5,
            trendBias: bias as any,
            marketStructure: "BULLISH" as any,
            rsi14: 58.4,
            macdHist: 14.2,
            atr14: 320.1,
            adx14: 26.5,
            bbWidthPct: 2.1,
            volumeRatio: 1.35,
            closedAtMillis
        },
        priceAction: {
            resistanceLevels: [{ price: 65000, strength: 3, touches: 3 } as any],
            supportLevels: [{ price: 63500, strength: 3, touches: 3 } as any]
        } as any
    };
}

function buildTrendingCandles(interval: string, count: number, nowMs: number, direction: "UP" | "FLAT" = "UP"): Candle[] {
    const tfMs = TIMEFRAME_DURATION_MS[interval as keyof typeof TIMEFRAME_DURATION_MS];
    const latestClosedCloseMs = expectedLatestClosedTimeMs(interval as any, nowMs);
    const candles: Candle[] = [];
    for (let i = count - 1; i >= 0; i--) {
        const closeTime = latestClosedCloseMs - i * tfMs;
        const openTime = closeTime - tfMs + 1;
        const idx = count - 1 - i;
        const base = direction === "UP" ? 100 + idx * 0.35 + Math.sin(idx / 4) * 0.4 : 100 + Math.sin(idx / 3) * 0.15;
        candles.push({
            openTime,
            open: base - 0.1,
            high: base + 0.45,
            low: base - 0.35,
            close: direction === "UP" ? base + 0.25 : base,
            volume: 1500 + (idx % 12) * 120,
            closeTime
        });
    }
    return candles;
}

// ---------------------------------------------------------------------------
// 1. Deterministic Shard Mapping & Key Prefix Tests
// ---------------------------------------------------------------------------
await runTest("deterministicShardForSymbol distributes symbols across 22 shards consistently", () => {
    const counts = new Array(22).fill(0);
    for (let i = 0; i < 517; i++) {
        const sym = `ASSET${i}USDT`;
        const idxA = deterministicShardForSymbol(sym, 22);
        const idxB = deterministicShardForSymbol(sym.toLowerCase(), 22);
        assert.equal(idxA, idxB);
        assert.ok(idxA >= 0 && idxA < 22);
        counts[idxA]++;
    }
    const populated = counts.filter((c) => c > 0).length;
    assert.equal(populated, 22, "All 22 shards should be populated across 517 pairs");
    assert.equal(shardKeyForIndex(3), "htf:v1:shard:03");
});

// ---------------------------------------------------------------------------
// 2. Gzip Compression Round-Trip Tests
// ---------------------------------------------------------------------------
await runTest("encodeHtfShardBlob & decodeHtfShardBlob compress payloads and round-trip losslessly", async () => {
    const nowMs = Date.UTC(2026, 11, 24, 12, 5, 0);
    const closed1h = expectedLatestClosedTimeMs("1h", nowMs);
    const entries: Record<string, any> = {};
    for (let i = 0; i < 24; i++) {
        entries[`PAIR${i}USDT`] = {
            "1h": { closedAtMs: closed1h, payload: buildSamplePayload(closed1h) },
            "4h": { closedAtMs: expectedLatestClosedTimeMs("4h", nowMs), payload: buildSamplePayload(expectedLatestClosedTimeMs("4h", nowMs)) }
        };
    }
    const blob = { v: 1 as const, updatedAtMs: nowMs, entries };
    const rawLen = JSON.stringify(blob).length;
    const encoded = await encodeHtfShardBlob(blob);
    assert.ok(encoded.length < rawLen, `Expected encoded payload (${encoded.length}) < raw JSON (${rawLen})`);
    const decoded = await decodeHtfShardBlob(encoded);
    assert.ok(decoded !== null);
    assert.equal(decoded!.v, 1);
    assert.equal(decoded!.entries["PAIR5USDT"]["1h"]?.closedAtMs, closed1h);
    assert.equal(decoded!.entries["PAIR5USDT"]["1h"]?.payload.snapshot.closePrice, 64250.5);
});

// ---------------------------------------------------------------------------
// 3. Upstash Sharded Cache Command Budget & Degraded Fallback Tests
// ---------------------------------------------------------------------------
await runTest("UpstashShardedHtfCache uses minimal commands (22 GET, 0 noop flush, dirty-only SETEX)", async () => {
    resetUpstashHtfL1CacheForTest();
    const store = new Map<string, string>();
    const recordedCmds: string[][] = [];

    const mockFetch: typeof fetch = async (input, init) => {
        const url = String(input);
        assert.ok(url.endsWith("/pipeline"));
        const cmds = JSON.parse(String(init?.body ?? "[]")) as any[][];
        const results = cmds.map((cmd) => {
            recordedCmds.push(cmd);
            if (cmd[0] === "GET") {
                return { result: store.get(cmd[1]) ?? null };
            }
            if (cmd[0] === "SETEX") {
                store.set(cmd[1], cmd[3]);
                return { result: "OK" };
            }
            return { result: null };
        });
        return new Response(JSON.stringify(results), { status: 200 });
    };

    const nowMs = Date.UTC(2026, 11, 24, 12, 16, 0);
    const closed1h = expectedLatestClosedTimeMs("1h", nowMs);
    const cacheA = new UpstashShardedHtfCache({
        restUrl: "https://example.upstash.io",
        restToken: "upstash_test_secret_token",
        shardCount: 22,
        keyPrefix: "htf:v1:shard:",
        ttlSeconds: 3600,
        l1MaxAgeMs: 45_000
    }, mockFetch);

    // Cold read = 22 GET commands
    const load1 = await cacheA.loadAllShards({ nowMs });
    assert.equal(load1.source, "upstash_pipeline");
    assert.equal(load1.commandsUsed, 22);

    // Clean flush with zero changes = 0 commands
    const cleanFlush = await cacheA.flushDirtyShards(nowMs);
    assert.equal(cleanFlush.source, "noop_clean");
    assert.equal(cleanFlush.commandsUsed, 0);

    // Update 1 symbol -> only 1 dirty shard written (1 SETEX command!)
    const changed = cacheA.setSymbolEntryIfNewer("BTCUSDT", "1h", closed1h, buildSamplePayload(closed1h), nowMs);
    assert.equal(changed, true);
    const flush1 = await cacheA.flushDirtyShards(nowMs);
    assert.equal(flush1.source, "upstash_pipeline");
    assert.equal(flush1.dirtyShardsCount, 1);
    assert.equal(flush1.commandsUsed, 1);

    // Re-setting same boundary is a no-op -> 0 SETEX commands
    const duplicate = cacheA.setSymbolEntryIfNewer("BTCUSDT", "1h", closed1h, buildSamplePayload(closed1h), nowMs);
    assert.equal(duplicate, false);
    const flush2 = await cacheA.flushDirtyShards(nowMs);
    assert.equal(flush2.source, "noop_clean");
    assert.equal(flush2.commandsUsed, 0);

    // Same isolate within L1 window uses 0 Redis commands; cold isolate reads back from Upstash
    const l1Hit = await cacheA.loadAllShards({ nowMs: nowMs + 5000 });
    assert.equal(l1Hit.source, "l1_memory");
    assert.equal(l1Hit.commandsUsed, 0);

    const coldBypass = await cacheA.loadAllShards({ nowMs: nowMs + 5000, bypassL1: true });
    assert.equal(coldBypass.source, "upstash_pipeline");
    assert.equal(coldBypass.shardsLoaded, 1);
    const loadedEntry = cacheA.getSymbolEntry("BTCUSDT", "1h");
    assert.ok(isFreshHtfEntry(loadedEntry, "1h", closed1h, nowMs + 5000));
    assert.equal(recordedCmds.length, 22 + 1 + 22);
});

await runTest("UpstashShardedHtfCache degrades safely on HTTP 503 without throwing", async () => {
    resetUpstashHtfL1CacheForTest();
    const failingFetch: typeof fetch = async () => new Response("Service unavailable", { status: 503 });
    const cache = new UpstashShardedHtfCache({
        restUrl: "https://down.upstash.io",
        restToken: "token",
        shardCount: 22,
        keyPrefix: "htf:v1:shard:",
        ttlSeconds: 3600,
        l1MaxAgeMs: 45_000
    }, failingFetch);

    const loadRes = await cache.loadAllShards({ nowMs: Date.now() });
    assert.equal(loadRes.source, "degraded_error");
    assert.ok(loadRes.errorMessage?.includes("503"));
});

// ---------------------------------------------------------------------------
// 4. Secret Sanitization Tests (Axiom / Deno / Upstash)
// ---------------------------------------------------------------------------
await runTest("sanitizeLogMessage redacts Axiom, Deno Deploy, and Upstash secrets", () => {
    const raw = "Axiom failed with xaat-12345678-aaaa-bbbb-cccc-1234567890ab token ddp_abcdef0123456789abcd rest_token=super_secret_redis_pw";
    const cleaned = sanitizeLogMessage(raw);
    assert.ok(!cleaned.includes("xaat-12345678"));
    assert.ok(!cleaned.includes("ddp_abcdef"));
    assert.ok(!cleaned.includes("super_secret_redis_pw"));
});

// ---------------------------------------------------------------------------
// 5. Full External Cycle Engine E2E Simulation (Two Consecutive Scans + Cache Reuse)
// ---------------------------------------------------------------------------
await runTest("runExternalScanCycle executes full universe, populates Upstash shards, and reuses HTF cache on subsequent 15m tick", async () => {
    resetUpstashHtfL1CacheForTest();
    const upstashStore = new Map<string, string>();
    const supabaseWrites: Array<{ table: string; prefer: string }> = [];

    const mockFetch: typeof fetch = async (input, init) => {
        const url = String(input);
        const headers = (init?.headers ?? {}) as Record<string, string>;

        if (url.startsWith("https://upstash.test/pipeline")) {
            const cmds = JSON.parse(String(init?.body ?? "[]")) as any[][];
            const res = cmds.map((c) => {
                if (c[0] === "GET") return { result: upstashStore.get(c[1]) ?? null };
                if (c[0] === "SETEX") {
                    upstashStore.set(c[1], c[3]);
                    return { result: "OK" };
                }
                return { result: null };
            });
            return new Response(JSON.stringify(res), { status: 200 });
        }

        if (url.includes("/rest/v1/scanner_cycles") && init?.method === "POST") {
            supabaseWrites.push({ table: "scanner_cycles", prefer: headers["Prefer"] ?? "" });
            return new Response(JSON.stringify([{ cycle_id: "cycle-ext-1" }]), { status: 201 });
        }
        if (url.includes("/rest/v1/scanner_cycles") && init?.method === "PATCH") {
            supabaseWrites.push({ table: "scanner_cycles_patch", prefer: headers["Prefer"] ?? "" });
            return new Response("", { status: 204 });
        }
        if (url.includes("/rest/v1/scanner_symbols")) {
            supabaseWrites.push({ table: "scanner_symbols", prefer: headers["Prefer"] ?? "" });
            return new Response("", { status: 204 });
        }
        if (url.includes("/rest/v1/ai_entry_setups") && (init?.method === "HEAD" || url.includes("select=id"))) {
            return new Response("", { status: 200, headers: { "content-range": "0-0/0" } });
        }
        if (url.includes("/rest/v1/rpc/expire_overdue_trading_signals")) {
            return new Response("0", { status: 200 });
        }
        if (url.includes("/rest/v1/")) {
            return new Response("[]", { status: 200 });
        }
        return new Response("{}", { status: 200 });
    };

    const supabase = new ThinSupabaseRestClient("https://example.supabase.co", "sb_secret_test_service_role_key", mockFetch);
    const upstashCache = new UpstashShardedHtfCache({
        restUrl: "https://upstash.test",
        restToken: "upstash_token",
        shardCount: 22,
        keyPrefix: "htf:v1:shard:",
        ttlSeconds: 3600,
        l1MaxAgeMs: 1000
    }, mockFetch);

    const perps: PerpContract[] = [
        { symbol: "BTCUSDT", baseAsset: "BTC", quoteAsset: "USDT", status: "TRADING", contractType: "PERPETUAL", quoteVolume24h: 5_000_000_000, fundingRate: 0.0001, lastPrice: 95000 },
        { symbol: "ETHUSDT", baseAsset: "ETH", quoteAsset: "USDT", status: "TRADING", contractType: "PERPETUAL", quoteVolume24h: 2_500_000_000, fundingRate: 0.0001, lastPrice: 3500 },
        { symbol: "SOLUSDT", baseAsset: "SOL", quoteAsset: "USDT", status: "TRADING", contractType: "PERPETUAL", quoteVolume24h: 1_200_000_000, fundingRate: 0.0001, lastPrice: 210 }
    ];

    const klineCallsScan1: string[] = [];
    const t1 = Date.UTC(2026, 11, 24, 12, 1, 0);
    const report1 = await runExternalScanCycle({
        supabase,
        upstashCache,
        force: true,
        triggerSource: "deno_cron",
        nowMs: t1,
        fetchPerpsFn: async () => perps,
        fetchKlinesFn: async (symbol, interval, limit) => {
            klineCallsScan1.push(`${symbol}:${interval}`);
            return buildTrendingCandles(interval, limit, t1, "UP");
        }
    });

    assert.equal(report1.success, true);
    assert.equal(report1.totalSymbols, 3);
    assert.equal(report1.completedSymbols, 3);
    assert.equal(report1.reusedHtfEntries, 0);
    assert.ok(report1.upstashFlush.dirtyShardsCount >= 1);
    // Verify BTCUSDT + ETHUSDT + SOLUSDT each fetched 15m + 1h + 4h + 1d = 12 kline calls
    assert.equal(klineCallsScan1.length, 12);
    // Verify zero-egress Prefer: return=minimal on scanner_symbols bulk upsert
    const symWrite = supabaseWrites.find((w) => w.table === "scanner_symbols");
    assert.ok(symWrite?.prefer.includes("return=minimal"), `Expected return=minimal, got ${symWrite?.prefer}`);

    // Cycle 2 on the next 15m candle (12:16 UTC, same 1h/4h/1d boundary)
    resetUpstashHtfL1CacheForTest();
    const klineCallsScan2: string[] = [];
    const t2 = Date.UTC(2026, 11, 24, 12, 16, 0);
    const report2 = await runExternalScanCycle({
        supabase,
        upstashCache: new UpstashShardedHtfCache({
            restUrl: "https://upstash.test",
            restToken: "upstash_token",
            shardCount: 22,
            keyPrefix: "htf:v1:shard:",
            ttlSeconds: 3600,
            l1MaxAgeMs: 1000
        }, mockFetch),
        force: true,
        triggerSource: "deno_cron",
        nowMs: t2,
        fetchPerpsFn: async () => perps,
        fetchKlinesFn: async (symbol, interval, limit) => {
            klineCallsScan2.push(`${symbol}:${interval}`);
            return buildTrendingCandles(interval, limit, t2, "UP");
        }
    });

    assert.equal(report2.success, true);
    assert.equal(report2.reusedHtfEntries, 9, "All 3 symbols x 3 HTF (1h/4h/1d) = 9 should hit Upstash shard cache");
    assert.equal(klineCallsScan2.length, 3, "Only 15m klines (3 calls) should be fetched on intra-hour scan!");
    assert.equal(report2.upstashFlush.source, "noop_clean", "No Upstash SETEX write needed on intra-hour 15m scan!");
});

// ---------------------------------------------------------------------------
// 6. Platform-Agnostic HTTP Handler Tests (Vercel / Node / Deno)
// ---------------------------------------------------------------------------
await runTest("handleExternalHttpRequest serves /api/health and rejects unauthenticated POST /api/run", async () => {
    const healthResp = await handleExternalHttpRequest(
        new Request("https://runner.vercel.app/api/health", { method: "GET" }),
        { platform: "vercel-fluid" }
    );
    assert.equal(healthResp.status, 200);
    const healthJson = await healthResp.json();
    assert.equal(healthJson.ok, true);
    assert.equal(healthJson.platform, "vercel-fluid");

    const unauthResp = await handleExternalHttpRequest(
        new Request("https://runner.vercel.app/api/run", { method: "POST" }),
        { platform: "vercel-fluid" }
    );
    assert.equal(unauthResp.status, 401);
});

console.log(`\nExternal Offload Tests: ${passed} passed, ${failed} failed`);
if (failed > 0) {
    process.exit(1);
}
