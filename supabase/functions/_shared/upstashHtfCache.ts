import type { TfCachedPayload } from "./mtfEngine.ts";
import { sanitizeLogMessage } from "./logger.ts";
import { TIMEFRAME_DURATION_MS, type TimeframeCode } from "./validator.ts";

export type HtfTimeframe = "1h" | "4h" | "1d";

export interface StoredTfCacheEntry {
    closedAtMs: number;
    payload: TfCachedPayload;
}

export interface HtfShardBlob {
    v: 1;
    updatedAtMs: number;
    entries: Record<string, Partial<Record<HtfTimeframe, StoredTfCacheEntry>>>;
}

export interface UpstashHtfCacheConfig {
    restUrl: string;
    restToken: string;
    shardCount: number;
    keyPrefix: string;
    ttlSeconds: number;
    l1MaxAgeMs: number;
}

export interface UpstashLoadStats {
    source: "l1_memory" | "upstash_pipeline" | "disabled" | "degraded_error";
    commandsUsed: number;
    shardsLoaded: number;
    entriesLoaded: number;
    errorMessage?: string | null;
}

export interface UpstashFlushStats {
    source: "upstash_pipeline" | "noop_clean" | "disabled" | "degraded_error";
    commandsUsed: number;
    dirtyShardsCount: number;
    entriesUpdatedCount: number;
    compressedBytesWritten: number;
    errorMessage?: string | null;
}

const DEFAULT_SHARD_COUNT = 22;
const DEFAULT_KEY_PREFIX = "htf:v1:shard:";
const DEFAULT_TTL_SECONDS = 36 * 60 * 60; // 36h so 1d & 4h remain warm cleanly
const DEFAULT_L1_MAX_AGE_MS = 45_000;

interface L1CacheState {
    loadedAtMs: number;
    keyPrefix: string;
    shardCount: number;
    shards: Map<number, HtfShardBlob>;
}

const L1_GLOBAL_KEY = "__futuresPulseHtfL1State";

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

export function getUpstashHtfCacheConfig(overrides?: Partial<UpstashHtfCacheConfig>): UpstashHtfCacheConfig {
    const rawShardCount = Number(readEnv("UPSTASH_HTF_SHARD_COUNT") || DEFAULT_SHARD_COUNT);
    const shardCount = overrides?.shardCount
        ?? (Number.isFinite(rawShardCount) ? Math.max(4, Math.min(64, Math.round(rawShardCount))) : DEFAULT_SHARD_COUNT);
    const rawTtl = Number(readEnv("UPSTASH_HTF_TTL_SECONDS") || DEFAULT_TTL_SECONDS);
    const ttlSeconds = overrides?.ttlSeconds
        ?? (Number.isFinite(rawTtl) ? Math.max(3600, Math.round(rawTtl)) : DEFAULT_TTL_SECONDS);

    return {
        restUrl: (overrides?.restUrl ?? readEnv("UPSTASH_REDIS_REST_URL")).replace(/\/+$/, ""),
        restToken: overrides?.restToken ?? readEnv("UPSTASH_REDIS_REST_TOKEN"),
        shardCount,
        keyPrefix: overrides?.keyPrefix ?? (readEnv("UPSTASH_HTF_KEY_PREFIX") || DEFAULT_KEY_PREFIX),
        ttlSeconds,
        l1MaxAgeMs: overrides?.l1MaxAgeMs ?? DEFAULT_L1_MAX_AGE_MS
    };
}

export function isUpstashHtfConfigured(config: UpstashHtfCacheConfig): boolean {
    return Boolean(config.restUrl && config.restToken && config.restUrl.startsWith("http"));
}

/**
 * Stable FNV-1a 32-bit shard mapping so each symbol consistently hits the exact
 * same Redis shard regardless of daily volume rank changes.
 */
export function deterministicShardForSymbol(symbol: string, shardCount = DEFAULT_SHARD_COUNT): number {
    const norm = symbol.trim().toUpperCase();
    let hash = 0x811c9dc5;
    for (let i = 0; i < norm.length; i++) {
        hash ^= norm.charCodeAt(i);
        hash = Math.imul(hash, 0x01000193);
    }
    return ((hash >>> 0) % Math.max(1, shardCount));
}

export function shardKeyForIndex(shardIndex: number, keyPrefix = DEFAULT_KEY_PREFIX): string {
    return `${keyPrefix}${String(shardIndex).padStart(2, "0")}`;
}

function uint8ToBase64(bytes: Uint8Array): string {
    let binary = "";
    const chunkSize = 0x8000;
    for (let i = 0; i < bytes.length; i += chunkSize) {
        const slice = bytes.subarray(i, Math.min(i + chunkSize, bytes.length));
        binary += String.fromCharCode(...slice);
    }
    return btoa(binary);
}

function base64ToUint8(b64: string): Uint8Array {
    const binary = atob(b64);
    const out = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) {
        out[i] = binary.charCodeAt(i);
    }
    return out;
}

async function readStreamBytes(stream: ReadableStream<Uint8Array>): Promise<Uint8Array> {
    const reader = stream.getReader();
    const chunks: Uint8Array[] = [];
    let total = 0;
    while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        if (value && value.length > 0) {
            chunks.push(value);
            total += value.length;
        }
    }
    const merged = new Uint8Array(total);
    let offset = 0;
    for (const c of chunks) {
        merged.set(c, offset);
        offset += c.length;
    }
    return merged;
}

export async function encodeHtfShardBlob(blob: HtfShardBlob): Promise<string> {
    const jsonText = JSON.stringify(blob);
    const rawBytes = new TextEncoder().encode(jsonText);
    const CompressionCtor = (globalThis as any).CompressionStream;
    if (typeof CompressionCtor === "function") {
        try {
            const cs = new CompressionCtor("gzip");
            const writer = cs.writable.getWriter();
            await writer.write(rawBytes);
            await writer.close();
            const compressed = await readStreamBytes(cs.readable);
            return `gz1:${uint8ToBase64(compressed)}`;
        } catch {
            // Fall through to uncompressed envelope
        }
    }
    return `json1:${jsonText}`;
}

export async function decodeHtfShardBlob(encoded: unknown): Promise<HtfShardBlob | null> {
    if (typeof encoded !== "string" || encoded.length === 0) return null;
    try {
        let jsonStr: string;
        if (encoded.startsWith("gz1:")) {
            const DecompressionCtor = (globalThis as any).DecompressionStream;
            if (typeof DecompressionCtor !== "function") return null;
            const rawBytes = base64ToUint8(encoded.slice(4));
            const ds = new DecompressionCtor("gzip");
            const writer = ds.writable.getWriter();
            await writer.write(rawBytes);
            await writer.close();
            const decompressed = await readStreamBytes(ds.readable);
            jsonStr = new TextDecoder().decode(decompressed);
        } else if (encoded.startsWith("json1:")) {
            jsonStr = encoded.slice(6);
        } else if (encoded.startsWith("{")) {
            jsonStr = encoded;
        } else {
            return null;
        }

        const parsed = JSON.parse(jsonStr);
        if (!parsed || typeof parsed !== "object" || typeof parsed.entries !== "object" || parsed.entries === null) {
            return null;
        }
        return {
            v: 1,
            updatedAtMs: Number(parsed.updatedAtMs ?? 0),
            entries: parsed.entries
        };
    } catch {
        return null;
    }
}

export function isFreshHtfEntry(
    entry: StoredTfCacheEntry | undefined,
    tf: HtfTimeframe,
    expectedClosedAtMs: number,
    nowMs: number
): entry is StoredTfCacheEntry {
    if (!entry || !entry.payload?.snapshot) return false;
    const maxAgeMs = TIMEFRAME_DURATION_MS[tf as TimeframeCode] * 2 + 120_000;
    const closedAt = Number(entry.closedAtMs);
    if (closedAt !== expectedClosedAtMs) return false;
    if ((nowMs - closedAt) > maxAgeMs) return false;
    return Boolean(
        entry.payload.snapshot &&
        typeof entry.payload.snapshot.closedAtMillis === "number" &&
        typeof entry.payload.snapshot.trendBias === "string" &&
        entry.payload.priceAction &&
        Array.isArray(entry.payload.priceAction.resistanceLevels) &&
        Array.isArray(entry.payload.priceAction.supportLevels)
    );
}

export function resetUpstashHtfL1CacheForTest(): void {
    delete (globalThis as any)[L1_GLOBAL_KEY];
}

export class UpstashShardedHtfCache {
    private readonly config: UpstashHtfCacheConfig;
    private readonly fetchFn: typeof fetch;
    private shards = new Map<number, HtfShardBlob>();
    private dirtyShards = new Set<number>();
    private entriesUpdatedCount = 0;

    constructor(
        config: UpstashHtfCacheConfig = getUpstashHtfCacheConfig(),
        fetchFn: typeof fetch = fetch
    ) {
        this.config = config;
        this.fetchFn = fetchFn;
    }

    isEnabled(): boolean {
        return isUpstashHtfConfigured(this.config);
    }

    async loadAllShards(options: { nowMs?: number; bypassL1?: boolean } = {}): Promise<UpstashLoadStats> {
        const nowMs = options.nowMs ?? Date.now();

        if (!this.isEnabled()) {
            return {
                source: "disabled",
                commandsUsed: 0,
                shardsLoaded: 0,
                entriesLoaded: 0,
                errorMessage: null
            };
        }

        const l1 = (globalThis as any)[L1_GLOBAL_KEY] as L1CacheState | undefined;
        if (
            !options.bypassL1 &&
            l1 &&
            l1.keyPrefix === this.config.keyPrefix &&
            l1.shardCount === this.config.shardCount &&
            (nowMs - l1.loadedAtMs) <= this.config.l1MaxAgeMs
        ) {
            this.shards = new Map();
            let entriesLoaded = 0;
            for (const [idx, blob] of l1.shards.entries()) {
                this.shards.set(idx, {
                    v: 1,
                    updatedAtMs: blob.updatedAtMs,
                    entries: { ...blob.entries }
                });
                entriesLoaded += Object.keys(blob.entries).length;
            }
            return {
                source: "l1_memory",
                commandsUsed: 0,
                shardsLoaded: this.shards.size,
                entriesLoaded,
                errorMessage: null
            };
        }

        const pipelineCommands = Array.from(
            { length: this.config.shardCount },
            (_, idx) => ["GET", shardKeyForIndex(idx, this.config.keyPrefix)]
        );

        try {
            const resp = await this.fetchFn(`${this.config.restUrl}/pipeline`, {
                method: "POST",
                headers: {
                    "Authorization": `Bearer ${this.config.restToken}`,
                    "Content-Type": "application/json"
                },
                body: JSON.stringify(pipelineCommands),
                signal: AbortSignal.timeout(7000)
            });

            if (!resp.ok) {
                const errText = await resp.text().catch(() => "");
                return {
                    source: "degraded_error",
                    commandsUsed: pipelineCommands.length,
                    shardsLoaded: 0,
                    entriesLoaded: 0,
                    errorMessage: `Upstash GET pipeline HTTP ${resp.status}: ${sanitizeLogMessage(errText.slice(0, 180))}`
                };
            }

            const rawResults = await resp.json() as Array<{ result?: string | null; error?: string }>;
            this.shards = new Map();
            let shardsLoaded = 0;
            let entriesLoaded = 0;

            for (let idx = 0; idx < this.config.shardCount; idx++) {
                const item = Array.isArray(rawResults) ? rawResults[idx] : undefined;
                if (!item || !item.result) continue;
                const decoded = await decodeHtfShardBlob(item.result);
                if (decoded) {
                    this.shards.set(idx, decoded);
                    shardsLoaded++;
                    entriesLoaded += Object.keys(decoded.entries).length;
                }
            }

            (globalThis as any)[L1_GLOBAL_KEY] = {
                loadedAtMs: nowMs,
                keyPrefix: this.config.keyPrefix,
                shardCount: this.config.shardCount,
                shards: this.shards
            } satisfies L1CacheState;

            return {
                source: "upstash_pipeline",
                commandsUsed: pipelineCommands.length,
                shardsLoaded,
                entriesLoaded,
                errorMessage: null
            };
        } catch (err) {
            return {
                source: "degraded_error",
                commandsUsed: pipelineCommands.length,
                shardsLoaded: 0,
                entriesLoaded: 0,
                errorMessage: `Upstash GET pipeline failed: ${sanitizeLogMessage(err)}`
            };
        }
    }

    getSymbolEntry(symbol: string, tf: HtfTimeframe): StoredTfCacheEntry | undefined {
        const shardIdx = deterministicShardForSymbol(symbol, this.config.shardCount);
        const shard = this.shards.get(shardIdx);
        return shard?.entries?.[symbol]?.[tf];
    }

    setSymbolEntryIfNewer(symbol: string, tf: HtfTimeframe, closedAtMs: number, payload: TfCachedPayload, nowMs = Date.now()): boolean {
        const shardIdx = deterministicShardForSymbol(symbol, this.config.shardCount);
        let shard = this.shards.get(shardIdx);
        if (!shard) {
            shard = { v: 1, updatedAtMs: nowMs, entries: {} };
            this.shards.set(shardIdx, shard);
        }

        const existingSym = shard.entries[symbol];
        const existingTf = existingSym?.[tf];
        if (existingTf && Number(existingTf.closedAtMs) === closedAtMs && existingTf.payload?.snapshot) {
            return false;
        }

        if (!shard.entries[symbol]) {
            shard.entries[symbol] = {};
        }
        shard.entries[symbol]![tf] = {
            closedAtMs,
            payload
        };
        shard.updatedAtMs = nowMs;
        this.dirtyShards.add(shardIdx);
        this.entriesUpdatedCount++;
        return true;
    }

    async flushDirtyShards(nowMs = Date.now()): Promise<UpstashFlushStats> {
        if (!this.isEnabled()) {
            return {
                source: "disabled",
                commandsUsed: 0,
                dirtyShardsCount: 0,
                entriesUpdatedCount: 0,
                compressedBytesWritten: 0,
                errorMessage: null
            };
        }

        if (this.dirtyShards.size === 0) {
            return {
                source: "noop_clean",
                commandsUsed: 0,
                dirtyShardsCount: 0,
                entriesUpdatedCount: 0,
                compressedBytesWritten: 0,
                errorMessage: null
            };
        }

        const dirtyList = Array.from(this.dirtyShards.values()).sort((a, b) => a - b);
        const pipelineCommands: Array<[string, string, number, string]> = [];
        let compressedBytesWritten = 0;

        for (const shardIdx of dirtyList) {
            const blob = this.shards.get(shardIdx);
            if (!blob) continue;
            blob.updatedAtMs = nowMs;
            const encoded = await encodeHtfShardBlob(blob);
            compressedBytesWritten += encoded.length;
            pipelineCommands.push([
                "SETEX",
                shardKeyForIndex(shardIdx, this.config.keyPrefix),
                this.config.ttlSeconds,
                encoded
            ]);
        }

        if (pipelineCommands.length === 0) {
            this.dirtyShards.clear();
            return {
                source: "noop_clean",
                commandsUsed: 0,
                dirtyShardsCount: 0,
                entriesUpdatedCount: 0,
                compressedBytesWritten: 0,
                errorMessage: null
            };
        }

        try {
            const resp = await this.fetchFn(`${this.config.restUrl}/pipeline`, {
                method: "POST",
                headers: {
                    "Authorization": `Bearer ${this.config.restToken}`,
                    "Content-Type": "application/json"
                },
                body: JSON.stringify(pipelineCommands),
                signal: AbortSignal.timeout(8000)
            });

            if (!resp.ok) {
                const errText = await resp.text().catch(() => "");
                return {
                    source: "degraded_error",
                    commandsUsed: pipelineCommands.length,
                    dirtyShardsCount: dirtyList.length,
                    entriesUpdatedCount: this.entriesUpdatedCount,
                    compressedBytesWritten,
                    errorMessage: `Upstash SETEX pipeline HTTP ${resp.status}: ${sanitizeLogMessage(errText.slice(0, 180))}`
                };
            }

            await resp.body?.cancel?.();

            (globalThis as any)[L1_GLOBAL_KEY] = {
                loadedAtMs: nowMs,
                keyPrefix: this.config.keyPrefix,
                shardCount: this.config.shardCount,
                shards: this.shards
            } satisfies L1CacheState;

            const updatedCount = this.entriesUpdatedCount;
            this.dirtyShards.clear();
            this.entriesUpdatedCount = 0;

            return {
                source: "upstash_pipeline",
                commandsUsed: pipelineCommands.length,
                dirtyShardsCount: dirtyList.length,
                entriesUpdatedCount: updatedCount,
                compressedBytesWritten,
                errorMessage: null
            };
        } catch (err) {
            return {
                source: "degraded_error",
                commandsUsed: pipelineCommands.length,
                dirtyShardsCount: dirtyList.length,
                entriesUpdatedCount: this.entriesUpdatedCount,
                compressedBytesWritten,
                errorMessage: `Upstash SETEX pipeline failed: ${sanitizeLogMessage(err)}`
            };
        }
    }
}
