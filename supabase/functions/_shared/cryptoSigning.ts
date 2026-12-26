/**
 * Pure Web Crypto signing, AES-256-GCM credential encryption, and exchange precision utilities.
 * Compatible with Deno Edge Functions and Node 20+ (`--experimental-strip-types`).
 * Never logs or exposes secrets.
 */

const textEncoder = new TextEncoder();
const textDecoder = new TextDecoder();

export function bytesToHex(bytes: Uint8Array): string {
    let out = "";
    for (let i = 0; i < bytes.length; i++) {
        out += bytes[i].toString(16).padStart(2, "0");
    }
    return out;
}

export function bytesToBase64(bytes: Uint8Array): string {
    let binary = "";
    for (let i = 0; i < bytes.length; i++) {
        binary += String.fromCharCode(bytes[i]);
    }
    return btoa(binary);
}

export function base64ToBytes(b64: string): Uint8Array {
    const binary = atob(b64);
    const out = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) {
        out[i] = binary.charCodeAt(i);
    }
    return out;
}

/**
 * Standard lowercase hex HMAC-SHA256 signature used by Binance USD-M Futures and Bybit V5.
 */
export async function hmacSha256Hex(secret: string, message: string): Promise<string> {
    if (!secret || secret.length === 0) {
        throw new Error("HMAC signing secret is required");
    }
    const key = await crypto.subtle.importKey(
        "raw",
        textEncoder.encode(secret),
        { name: "HMAC", hash: "SHA-256" },
        false,
        ["sign"]
    );
    const sig = await crypto.subtle.sign("HMAC", key, textEncoder.encode(message));
    return bytesToHex(new Uint8Array(sig));
}

export function constantTimeEqual(a: string, b: string): boolean {
    if (!a || !b) return false;
    const ab = textEncoder.encode(a);
    const bb = textEncoder.encode(b);
    const len = Math.max(ab.length, bb.length);
    let diff = ab.length ^ bb.length;
    for (let i = 0; i < len; i++) {
        diff |= (ab[i % ab.length] ?? 0) ^ (bb[i % bb.length] ?? 0);
    }
    return diff === 0;
}

/**
 * Derives a 256-bit AES-GCM key from the server-side master encryption secret.
 */
async function importAesMasterKey(masterSecret: string): Promise<CryptoKey> {
    const trimmed = masterSecret.trim();
    if (trimmed.length < 32) {
        throw new Error("EXCHANGE_CREDENTIALS_MASTER_KEY must be at least 32 characters");
    }
    const hash = await crypto.subtle.digest("SHA-256", textEncoder.encode(trimmed));
    return await crypto.subtle.importKey(
        "raw",
        hash,
        { name: "AES-GCM", length: 256 },
        false,
        ["encrypt", "decrypt"]
    );
}

export interface EncryptedSecretEnvelope {
    version: "v1";
    alg: "AES-256-GCM";
    ivB64: string;
    ciphertextB64: string;
}

/**
 * Encrypts sensitive exchange API credentials server-side with random 96-bit IV + AES-256-GCM.
 */
export async function encryptCredentialsPayload(
    plaintextJson: string,
    masterSecret: string
): Promise<EncryptedSecretEnvelope> {
    const key = await importAesMasterKey(masterSecret);
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const ct = await crypto.subtle.encrypt(
        { name: "AES-GCM", iv },
        key,
        textEncoder.encode(plaintextJson)
    );
    return {
        version: "v1",
        alg: "AES-256-GCM",
        ivB64: bytesToBase64(iv),
        ciphertextB64: bytesToBase64(new Uint8Array(ct))
    };
}

/**
 * Decrypts AES-256-GCM encrypted exchange API credentials server-side only.
 */
export async function decryptCredentialsPayload(
    envelope: EncryptedSecretEnvelope,
    masterSecret: string
): Promise<string> {
    if (!envelope || envelope.version !== "v1" || envelope.alg !== "AES-256-GCM") {
        throw new Error("Unsupported encrypted credential envelope");
    }
    const key = await importAesMasterKey(masterSecret);
    const iv = base64ToBytes(envelope.ivB64);
    const ct = base64ToBytes(envelope.ciphertextB64);
    const pt = await crypto.subtle.decrypt(
        { name: "AES-GCM", iv },
        key,
        ct
    );
    return textDecoder.decode(pt);
}

export function maskApiKey(apiKey: string): string {
    const clean = apiKey.trim();
    if (clean.length <= 6) return "****";
    return `${clean.slice(0, 4)}...${clean.slice(-4)}`;
}

/**
 * Counts decimal places required for a positive step size / tick size (e.g. 0.001 -> 3).
 */
export function decimalsFromStep(step: number): number {
    if (!Number.isFinite(step) || step <= 0) return 0;
    const str = step.toString().toLowerCase();
    if (str.includes("e-")) {
        const exp = Number(str.split("e-")[1]);
        return Number.isFinite(exp) ? Math.min(12, Math.max(0, exp)) : 8;
    }
    const parts = str.split(".");
    if (parts.length < 2) return 0;
    return Math.min(12, parts[1].replace(/0+$/, "").length);
}

/**
 * Strictly floors a quantity to the exchange step size so orders never exceed remaining position qty.
 */
export function floorQtyToStep(rawQty: number, qtyStep: number): number {
    if (!Number.isFinite(rawQty) || rawQty <= 0) return 0;
    if (!Number.isFinite(qtyStep) || qtyStep <= 0) return rawQty;
    const decimals = decimalsFromStep(qtyStep);
    const factor = Math.pow(10, decimals);
    const scaledQty = Math.floor((rawQty + 1e-12) * factor);
    const scaledStep = Math.round(qtyStep * factor);
    if (scaledStep <= 0) return 0;
    const steps = Math.floor(scaledQty / scaledStep);
    return Number(((steps * scaledStep) / factor).toFixed(decimals));
}

/**
 * Rounds a price to the nearest valid tick size.
 */
export function roundPriceToTick(
    rawPrice: number,
    tickSize: number,
    mode: "FLOOR" | "CEIL" | "NEAREST" = "NEAREST"
): number {
    if (!Number.isFinite(rawPrice) || rawPrice <= 0) return 0;
    if (!Number.isFinite(tickSize) || tickSize <= 0) return rawPrice;
    const decimals = decimalsFromStep(tickSize);
    const ratio = rawPrice / tickSize;
    const ticks =
        mode === "FLOOR" ? Math.floor(ratio + 1e-12)
            : mode === "CEIL" ? Math.ceil(ratio - 1e-12)
                : Math.round(ratio);
    return Number((ticks * tickSize).toFixed(decimals));
}

export function formatExactDecimal(value: number, step: number): string {
    const decimals = decimalsFromStep(step);
    return value.toFixed(decimals);
}

/**
 * Generates deterministic, exchange-safe client order IDs (<= 36 chars, alphanumeric/underscore/hyphen).
 */
export function buildIdempotentOrderId(prefix: string, seed: string): string {
    const cleanPrefix = prefix.replace(/[^A-Za-z0-9_-]/g, "").slice(0, 8) || "FP";
    const cleanSeed = seed.replace(/[^A-Za-z0-9_-]/g, "").slice(0, 27);
    return `${cleanPrefix}_${cleanSeed}`.slice(0, 36);
}
