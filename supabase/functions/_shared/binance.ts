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

export async function fetchBinanceUsdtPerps(): Promise<PerpContract[]> {
    const [infoResp, tickerResp, premResp] = await Promise.all([
        fetch("https://fapi.binance.com/fapi/v1/exchangeInfo", { signal: AbortSignal.timeout(12000) }),
        fetch("https://fapi.binance.com/fapi/v1/ticker/24hr", { signal: AbortSignal.timeout(12000) }),
        fetch("https://fapi.binance.com/fapi/v1/premiumIndex", { signal: AbortSignal.timeout(12000) })
    ]);

    if (!infoResp.ok) throw new Error(`Binance exchangeInfo failed: ${infoResp.status}`);
    if (!tickerResp.ok) throw new Error(`Binance tickers failed: ${tickerResp.status}`);

    const infoData = await infoResp.json();
    const tickerData = await tickerResp.json();
    const tickerMap = new Map<string, any>(tickerData.map((t: any) => [t.symbol, t]));

    const premData = premResp.ok ? await premResp.json() : [];
    const premMap = new Map<string, any>(premData.map((p: any) => [p.symbol, p]));

    const results: PerpContract[] = [];
    for (const sym of infoData.symbols || []) {
        if (sym.status === "TRADING" && sym.contractType === "PERPETUAL" && sym.quoteAsset === "USDT") {
            const t = tickerMap.get(sym.symbol);
            const p = premMap.get(sym.symbol);
            results.push({
                symbol: sym.symbol,
                baseAsset: sym.baseAsset,
                quoteAsset: sym.quoteAsset,
                status: sym.status,
                contractType: sym.contractType,
                quoteVolume24h: t?.quoteVolume ? parseFloat(t.quoteVolume) : 0,
                fundingRate: p?.lastFundingRate ? parseFloat(p.lastFundingRate) : 0,
                lastPrice: t?.lastPrice ? parseFloat(t.lastPrice) : 0
            });
        }
    }
    return results.sort((a, b) => b.quoteVolume24h - a.quoteVolume24h);
}

export async function fetchBinanceKlines(
    symbol: string,
    interval: string,
    limit = 250,
    attempt = 0
): Promise<Candle[]> {
    const url = `https://fapi.binance.com/fapi/v1/klines?symbol=${encodeURIComponent(symbol)}&interval=${encodeURIComponent(interval)}&limit=${limit}`;
    const resp = await fetch(url, { signal: AbortSignal.timeout(10000) });
    if (!resp.ok) {
        if ((resp.status === 429 || resp.status === 418 || resp.status >= 500) && attempt < 2) {
            const retryAfterSec = Number(resp.headers.get("Retry-After") ?? "0");
            const delayMs = retryAfterSec > 0 ? Math.min(retryAfterSec * 1000, 5000) : 1200 * (attempt + 1);
            await new Promise((r) => setTimeout(r, delayMs));
            return fetchBinanceKlines(symbol, interval, limit, attempt + 1);
        }
        throw new Error(`Binance klines failed for ${symbol} (${interval}): ${resp.status}`);
    }
    const raw = await resp.json();
    if (!Array.isArray(raw)) {
        throw new Error(`Binance klines invalid payload for ${symbol} (${interval})`);
    }
    return raw.map((row: any[]) => ({
        openTime: Number(row[0]),
        open: parseFloat(row[1]),
        high: parseFloat(row[2]),
        low: parseFloat(row[3]),
        close: parseFloat(row[4]),
        volume: parseFloat(row[5]),
        closeTime: Number(row[6]),
        quoteVolume: parseFloat(row[7]),
        trades: Number(row[8])
    }));
}
