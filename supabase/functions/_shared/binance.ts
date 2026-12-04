import type { Candle } from "./indicators.ts";

export interface PerpContract {
    symbol: string;
    baseAsset: string;
    quoteAsset: string;
    status: string;
    contractType: string;
    quoteVolume24h: number;
    fundingRate: number;
    lastPrice: number;
}

const RETRYABLE_STATUSES = new Set([408, 418, 425, 429, 500, 502, 503, 504]);

function computeRetryDelayMs(resp: Response | null, attempt: number): number {
    if (resp) {
        const retryAfterRaw = resp.headers.get("Retry-After")?.trim();
        if (retryAfterRaw) {
            const asSec = Number(retryAfterRaw);
            if (Number.isFinite(asSec) && asSec > 0) {
                return Math.min(Math.max(500, Math.round(asSec * 1000)), 15_000);
            }
            const asDate = Date.parse(retryAfterRaw);
            if (Number.isFinite(asDate)) {
                const diff = asDate - Date.now();
                if (diff > 0) return Math.min(Math.max(500, diff), 15_000);
            }
        }
        if (resp.status === 418 || resp.status === 429) {
            const base = 1800 * Math.pow(2, attempt);
            const jitter = Math.floor(Math.random() * 450);
            return Math.min(base + jitter, 15_000);
        }
    }
    const base = 700 * Math.pow(2, attempt);
    const jitter = Math.floor(Math.random() * 350);
    return Math.min(base + jitter, 8_000);
}

async function fetchJsonWithBackoff<T>(
    url: string,
    label: string,
    timeoutMs = 12_000,
    maxRetries = 3
): Promise<T> {
    let lastError: Error | null = null;
    for (let attempt = 0; attempt <= maxRetries; attempt++) {
        let resp: Response | null = null;
        try {
            resp = await fetch(url, { signal: AbortSignal.timeout(timeoutMs) });
            if (resp.ok) {
                return await resp.json() as T;
            }
            const errBody = await resp.text().catch(() => "");
            lastError = new Error(`${label} HTTP ${resp.status}${errBody ? `: ${errBody.slice(0, 140)}` : ""}`);
            if (!RETRYABLE_STATUSES.has(resp.status) || attempt >= maxRetries) {
                throw lastError;
            }
        } catch (err: any) {
            if (resp && !RETRYABLE_STATUSES.has(resp.status)) {
                throw err;
            }
            lastError = err instanceof Error ? err : new Error(String(err));
            if (attempt >= maxRetries) {
                throw lastError;
            }
        }
        const delayMs = computeRetryDelayMs(resp, attempt);
        await new Promise((r) => setTimeout(r, delayMs));
    }
    throw lastError ?? new Error(`${label} failed after retries`);
}

export async function fetchBinanceUsdtPerps(): Promise<PerpContract[]> {
    const [infoData, tickerData, premData] = await Promise.all([
        fetchJsonWithBackoff<any>("https://fapi.binance.com/fapi/v1/exchangeInfo", "Binance exchangeInfo", 15_000, 3),
        fetchJsonWithBackoff<any[]>("https://fapi.binance.com/fapi/v1/ticker/24hr", "Binance 24hr tickers", 15_000, 3),
        fetchJsonWithBackoff<any[]>("https://fapi.binance.com/fapi/v1/premiumIndex", "Binance premiumIndex", 15_000, 2).catch(() => [])
    ]);

    const tickerMap = new Map<string, any>(
        (Array.isArray(tickerData) ? tickerData : []).map((t: any) => [t.symbol, t])
    );
    const premMap = new Map<string, any>(
        (Array.isArray(premData) ? premData : []).map((p: any) => [p.symbol, p])
    );

    const results: PerpContract[] = [];
    for (const sym of (infoData?.symbols || [])) {
        if (
            sym.status === "TRADING" &&
            sym.contractType === "PERPETUAL" &&
            sym.quoteAsset === "USDT" &&
            typeof sym.symbol === "string" &&
            sym.symbol.length > 0
        ) {
            const t = tickerMap.get(sym.symbol);
            const p = premMap.get(sym.symbol);
            const quoteVol = t?.quoteVolume ? parseFloat(t.quoteVolume) : 0;
            const funding = p?.lastFundingRate ? parseFloat(p.lastFundingRate) : 0;
            const lastPrice = t?.lastPrice ? parseFloat(t.lastPrice) : 0;
            results.push({
                symbol: sym.symbol,
                baseAsset: sym.baseAsset,
                quoteAsset: sym.quoteAsset,
                status: sym.status,
                contractType: sym.contractType,
                quoteVolume24h: Number.isFinite(quoteVol) ? quoteVol : 0,
                fundingRate: Number.isFinite(funding) ? funding : 0,
                lastPrice: Number.isFinite(lastPrice) ? lastPrice : 0
            });
        }
    }
    return results.sort((a, b) => b.quoteVolume24h - a.quoteVolume24h);
}

export async function fetchBinanceKlines(
    symbol: string,
    interval: string,
    limit = 250
): Promise<Candle[]> {
    const url = `https://fapi.binance.com/fapi/v1/klines?symbol=${encodeURIComponent(symbol)}&interval=${encodeURIComponent(interval)}&limit=${limit}`;
    const raw = await fetchJsonWithBackoff<any[]>(url, `Binance klines ${symbol} (${interval})`, 10_000, 3);
    if (!Array.isArray(raw)) {
        throw new Error(`Binance klines invalid payload for ${symbol} (${interval})`);
    }
    const candles: Candle[] = raw
        .map((row: any[]) => ({
            openTime: Number(row[0]),
            open: parseFloat(row[1]),
            high: parseFloat(row[2]),
            low: parseFloat(row[3]),
            close: parseFloat(row[4]),
            volume: parseFloat(row[5]),
            closeTime: Number(row[6]),
            quoteVolume: parseFloat(row[7]),
            trades: Number(row[8])
        }))
        .filter((c) => Number.isFinite(c.openTime) && Number.isFinite(c.closeTime) && Number.isFinite(c.close));

    candles.sort((a, b) => a.openTime - b.openTime);
    return candles;
}

export interface BinanceMarkPriceInfo {
    symbol: string;
    markPrice: number;
    indexPrice: number;
    lastFundingRate: number;
    nextFundingTime: number;
}

export async function fetchBinanceMarkPrice(symbol: string): Promise<BinanceMarkPriceInfo> {
    const url = `https://fapi.binance.com/fapi/v1/premiumIndex?symbol=${encodeURIComponent(symbol)}`;
    const data = await fetchJsonWithBackoff<any>(url, `Binance premiumIndex ${symbol}`, 8_000, 2);
    return {
        symbol: String(data?.symbol ?? symbol),
        markPrice: parseFloat(data?.markPrice ?? "0") || 0,
        indexPrice: parseFloat(data?.indexPrice ?? "0") || 0,
        lastFundingRate: parseFloat(data?.lastFundingRate ?? "0") || 0,
        nextFundingTime: Number(data?.nextFundingTime ?? 0)
    };
}

