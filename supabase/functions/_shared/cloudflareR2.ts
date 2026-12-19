/**
 * Cloudflare R2 Private Object Storage Client (S3-Compatible AWS Signature V4)
 * Uses pure WebCrypto (Deno & Node 22 compatible). Zero external AWS SDK bloat.
 * Strict security: Private buckets only, HTTPS endpoints only, never logs credentials.
 */

export interface R2Config {
    accountId: string;
    accessKeyId: string;
    secretAccessKey: string;
    bucketName: string;
    endpoint: string;
    region: string;
}

export interface R2ObjectMetadata {
    key: string;
    etag: string;
    contentLength: number;
    contentType: string;
}

export const REQUIRED_R2_ENV_KEYS = [
    "R2_ACCOUNT_ID",
    "R2_ACCESS_KEY_ID",
    "R2_SECRET_ACCESS_KEY",
    "R2_BUCKET_NAME",
    "R2_ENDPOINT"
] as const;

function readEnv(key: string, envOverride?: Record<string, string | undefined>): string {
    if (envOverride && key in envOverride) {
        return (envOverride[key] ?? "").trim();
    }
    try {
        const denoVal = (globalThis as any).Deno?.env?.get?.(key);
        if (typeof denoVal === "string") return denoVal.trim();
    } catch {
        // Ignore in Node test environment
    }
    try {
        const procVal = (globalThis as any).process?.env?.[key];
        if (typeof procVal === "string") return procVal.trim();
    } catch {
        // Ignore
    }
    return "";
}

export function getMissingR2EnvKeys(envOverride?: Record<string, string | undefined>): string[] {
    const missing: string[] = [];
    for (const k of REQUIRED_R2_ENV_KEYS) {
        if (!readEnv(k, envOverride)) missing.push(k);
    }
    if (!readEnv("R2_REGION", envOverride)) {
        // R2_REGION defaults safely to 'auto' when omitted, but report as optional notice separately if empty
    }
    return missing;
}

export function resolveR2Config(envOverride?: Record<string, string | undefined>): R2Config {
    const missing = getMissingR2EnvKeys(envOverride);
    if (missing.length > 0) {
        throw new Error(`Missing required Cloudflare R2 secrets: ${missing.join(", ")}`);
    }

    const accountId = readEnv("R2_ACCOUNT_ID", envOverride);
    const accessKeyId = readEnv("R2_ACCESS_KEY_ID", envOverride);
    const secretAccessKey = readEnv("R2_SECRET_ACCESS_KEY", envOverride);
    const bucketName = readEnv("R2_BUCKET_NAME", envOverride);
    const rawEndpoint = readEnv("R2_ENDPOINT", envOverride).replace(/\/+$/, "");
    const region = readEnv("R2_REGION", envOverride) || "auto";

    let parsedUrl: URL;
    try {
        parsedUrl = new URL(rawEndpoint);
    } catch {
        throw new Error("Invalid R2_ENDPOINT URL format");
    }
    if (parsedUrl.protocol !== "https:") {
        throw new Error("R2_ENDPOINT must use HTTPS");
    }
    if (!/^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$/.test(bucketName)) {
        throw new Error("Invalid R2_BUCKET_NAME format");
    }

    return {
        accountId,
        accessKeyId,
        secretAccessKey,
        bucketName,
        endpoint: rawEndpoint,
        region
    };
}

function toHex(bytes: ArrayBuffer | Uint8Array): string {
    const arr = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    let out = "";
    for (let i = 0; i < arr.length; i++) {
        out += arr[i].toString(16).padStart(2, "0");
    }
    return out;
}

export async function sha256Hex(data: Uint8Array | string): Promise<string> {
    const bytes = typeof data === "string" ? new TextEncoder().encode(data) : data;
    const digest = await crypto.subtle.digest("SHA-256", bytes);
    return toHex(digest);
}

async function hmacSha256(key: Uint8Array | ArrayBuffer, data: string): Promise<ArrayBuffer> {
    const rawKey = key instanceof ArrayBuffer ? new Uint8Array(key) : key;
    const cryptoKey = await crypto.subtle.importKey(
        "raw",
        rawKey,
        { name: "HMAC", hash: "SHA-256" },
        false,
        ["sign"]
    );
    return await crypto.subtle.sign("HMAC", cryptoKey, new TextEncoder().encode(data));
}

function encodeRfc3986(value: string): string {
    return encodeURIComponent(value).replace(/[!'()*]/g, (c) =>
        `%${c.charCodeAt(0).toString(16).toUpperCase()}`
    );
}

export function sanitizeObjectKey(key: string): string {
    const normalized = key.replace(/^\/+/, "").trim();
    if (!normalized || normalized.includes("..") || normalized.includes("\\")) {
        throw new Error(`Unsafe R2 object key rejected: ${key}`);
    }
    return normalized;
}

export function buildR2ArchiveKey(category: string, isoDate: string, batchId: string): string {
    const d = isoDate.slice(0, 10).split("-");
    const yyyy = d[0] || "1970";
    const mm = d[1] || "01";
    const dd = d[2] || "01";
    return sanitizeObjectKey(`archives/${category}/${yyyy}/${mm}/${dd}/${batchId}_archive.jsonl.gz`);
}

export function buildR2BackupKey(sourceTable: string, isoDate: string, batchId: string): string {
    const d = isoDate.slice(0, 10).split("-");
    const yyyy = d[0] || "1970";
    const mm = d[1] || "01";
    const dd = d[2] || "01";
    return sanitizeObjectKey(`backups/supabase/${yyyy}/${mm}/${dd}/${sourceTable}_${batchId}_backup.jsonl.gz`);
}

export function buildR2ManifestKey(isoDate: string, batchId: string): string {
    const d = isoDate.slice(0, 10).split("-");
    const yyyy = d[0] || "1970";
    const mm = d[1] || "01";
    const dd = d[2] || "01";
    return sanitizeObjectKey(`manifests/${yyyy}/${mm}/${dd}/${batchId}_manifest.json`);
}

export async function gzipCompress(input: Uint8Array | string): Promise<Uint8Array> {
    const raw = typeof input === "string" ? new TextEncoder().encode(input) : input;
    const cs = new CompressionStream("gzip");
    const writer = cs.writable.getWriter();
    await writer.write(raw);
    await writer.close();
    const buf = await new Response(cs.readable).arrayBuffer();
    return new Uint8Array(buf);
}

export async function gzipDecompress(compressed: Uint8Array): Promise<Uint8Array> {
    const ds = new DecompressionStream("gzip");
    const writer = ds.writable.getWriter();
    await writer.write(compressed);
    await writer.close();
    const buf = await new Response(ds.readable).arrayBuffer();
    return new Uint8Array(buf);
}

export async function signR2Request(params: {
    config: R2Config;
    method: "GET" | "PUT" | "HEAD" | "DELETE";
    objectKey?: string;
    queryParams?: Record<string, string>;
    payload?: Uint8Array | string;
    contentType?: string;
    amzDateOverride?: string;
}): Promise<{ url: string; headers: Record<string, string> }> {
    const { config, method } = params;
    const endpointUrl = new URL(config.endpoint);
    const cleanKey = params.objectKey ? sanitizeObjectKey(params.objectKey) : "";

    const pathSegments = [
        endpointUrl.pathname.replace(/\/+$/, ""),
        encodeRfc3986(config.bucketName),
        ...(cleanKey ? cleanKey.split("/").map(encodeRfc3986) : [])
    ].filter((seg, idx) => idx === 0 ? seg.length > 0 : seg.length > 0);

    const canonicalUri = `/${pathSegments.join("/").replace(/^\/+/, "")}`;

    const queryPairs = Object.entries(params.queryParams ?? {})
        .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))
        .map(([k, v]) => `${encodeRfc3986(k)}=${encodeRfc3986(v)}`);
    const canonicalQueryString = queryPairs.join("&");

    const now = new Date();
    const amzDate = params.amzDateOverride
        ?? now.toISOString().replace(/[:-]|\.\d{3}/g, "");
    const dateStamp = amzDate.slice(0, 8);

    const payloadBytes = params.payload === undefined
        ? new Uint8Array(0)
        : typeof params.payload === "string"
        ? new TextEncoder().encode(params.payload)
        : params.payload;
    const payloadHash = await sha256Hex(payloadBytes);

    const headerMap: Record<string, string> = {
        host: endpointUrl.host,
        "x-amz-content-sha256": payloadHash,
        "x-amz-date": amzDate
    };
    if (params.contentType) {
        headerMap["content-type"] = params.contentType;
    }

    const sortedHeaderNames = Object.keys(headerMap).sort();
    const canonicalHeaders = sortedHeaderNames
        .map((k) => `${k}:${headerMap[k].trim()}\n`)
        .join("");
    const signedHeaders = sortedHeaderNames.join(";");

    const canonicalRequest = [
        method,
        canonicalUri,
        canonicalQueryString,
        canonicalHeaders,
        signedHeaders,
        payloadHash
    ].join("\n");

    const credentialScope = `${dateStamp}/${config.region}/s3/aws4_request`;
    const canonicalRequestHash = await sha256Hex(canonicalRequest);
    const stringToSign = [
        "AWS4-HMAC-SHA256",
        amzDate,
        credentialScope,
        canonicalRequestHash
    ].join("\n");

    const kDate = await hmacSha256(new TextEncoder().encode(`AWS4${config.secretAccessKey}`), dateStamp);
    const kRegion = await hmacSha256(kDate, config.region);
    const kService = await hmacSha256(kRegion, "s3");
    const kSigning = await hmacSha256(kService, "aws4_request");
    const signatureHex = toHex(await hmacSha256(kSigning, stringToSign));

    const authorization =
        `AWS4-HMAC-SHA256 Credential=${config.accessKeyId}/${credentialScope}, ` +
        `SignedHeaders=${signedHeaders}, Signature=${signatureHex}`;

    const fullUrl = `${endpointUrl.origin}${canonicalUri}${canonicalQueryString ? `?${canonicalQueryString}` : ""}`;
    const headers: Record<string, string> = {
        Authorization: authorization,
        "x-amz-date": amzDate,
        "x-amz-content-sha256": payloadHash
    };
    if (params.contentType) {
        headers["Content-Type"] = params.contentType;
    }

    return { url: fullUrl, headers };
}

export async function r2PutObject(
    config: R2Config,
    objectKey: string,
    body: Uint8Array | string,
    contentType = "application/octet-stream",
    fetchFn: typeof fetch = fetch
): Promise<{ etag: string; contentLength: number }> {
    const bytes = typeof body === "string" ? new TextEncoder().encode(body) : body;
    const signed = await signR2Request({
        config,
        method: "PUT",
        objectKey,
        payload: bytes,
        contentType
    });

    const res = await fetchFn(signed.url, {
        method: "PUT",
        headers: signed.headers,
        body: bytes,
        signal: AbortSignal.timeout(20_000)
    });
    if (!res.ok) {
        const errText = await res.text().catch(() => "");
        throw new Error(`R2 PUT failed for ${objectKey}: HTTP ${res.status} ${errText.slice(0, 200)}`);
    }
    const etag = (res.headers.get("etag") ?? "").replace(/"/g, "");
    await res.body?.cancel?.();
    return { etag, contentLength: bytes.byteLength };
}

export async function r2HeadObject(
    config: R2Config,
    objectKey: string,
    fetchFn: typeof fetch = fetch
): Promise<R2ObjectMetadata | null> {
    const signed = await signR2Request({
        config,
        method: "HEAD",
        objectKey
    });
    const res = await fetchFn(signed.url, {
        method: "HEAD",
        headers: signed.headers,
        signal: AbortSignal.timeout(10_000)
    });
    if (res.status === 404) return null;
    if (!res.ok) {
        throw new Error(`R2 HEAD failed for ${objectKey}: HTTP ${res.status}`);
    }
    return {
        key: sanitizeObjectKey(objectKey),
        etag: (res.headers.get("etag") ?? "").replace(/"/g, ""),
        contentLength: Number(res.headers.get("content-length") ?? 0),
        contentType: res.headers.get("content-type") ?? "application/octet-stream"
    };
}

export async function r2GetObject(
    config: R2Config,
    objectKey: string,
    fetchFn: typeof fetch = fetch
): Promise<Uint8Array> {
    const signed = await signR2Request({
        config,
        method: "GET",
        objectKey
    });
    const res = await fetchFn(signed.url, {
        method: "GET",
        headers: signed.headers,
        signal: AbortSignal.timeout(20_000)
    });
    if (!res.ok) {
        const errText = await res.text().catch(() => "");
        throw new Error(`R2 GET failed for ${objectKey}: HTTP ${res.status} ${errText.slice(0, 200)}`);
    }
    const buf = await res.arrayBuffer();
    return new Uint8Array(buf);
}

export async function checkR2Health(
    envOverride?: Record<string, string | undefined>,
    fetchFn: typeof fetch = fetch
): Promise<{
    configured: boolean;
    reachable: boolean;
    missingKeys: string[];
    bucketName?: string;
    region?: string;
    error?: string;
}> {
    const missing = getMissingR2EnvKeys(envOverride);
    if (missing.length > 0) {
        return { configured: false, reachable: false, missingKeys: missing };
    }
    try {
        const config = resolveR2Config(envOverride);
        const signed = await signR2Request({
            config,
            method: "GET",
            queryParams: { "list-type": "2", "max-keys": "1" }
        });
        const res = await fetchFn(signed.url, {
            method: "GET",
            headers: signed.headers,
            signal: AbortSignal.timeout(8_000)
        });
        await res.body?.cancel?.();
        if (!res.ok) {
            return {
                configured: true,
                reachable: false,
                missingKeys: [],
                bucketName: config.bucketName,
                region: config.region,
                error: `HTTP ${res.status}`
            };
        }
        return {
            configured: true,
            reachable: true,
            missingKeys: [],
            bucketName: config.bucketName,
            region: config.region
        };
    } catch (err: any) {
        return {
            configured: true,
            reachable: false,
            missingKeys: [],
            error: err?.message ?? String(err)
        };
    }
}
