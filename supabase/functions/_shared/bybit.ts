/**
 * Bybit V5 Linear Perpetual API Client for FuturePlus Institutional AI Trader.
 * Provides public klines, tickers, and mark price integration alongside Binance.
 */

import type { Candle } from "./indicators.ts";

export interface BybitPerpContract {
    symbol: string;
    baseAsset: string;
    quoteAsset: string;
    status: string;
    quoteVolume24h: number;
    fundingRate: number;
    lastPrice: number;
}

const BYBIT_BASE_URL = "https://api.bybit.com";

export async function fetchBybitLinearPerps(): Promise<BybitPerpContract[]> {
    try {
        const url = `${BYBIT_BASE_URL}/v5/market/tickers?category=linear`;
        const res = await fetch(url, { signal: AbortSignal.timeout(12_000) });
        if (!res.ok) return [];
        const json = await res.json().catch(() => null);
        const list = json?.result?.list;
        if (!Array.isArray(list)) return [];

        const results: BybitPerpContract[] = [];
        for (const item of list) {
            const sym = String(item.symbol ?? "").trim().toUpperCase();
            if (sym.endsWith("USDT")) {
                const lastPrice = parseFloat(item.lastPrice ?? "0") || 0;
                const turnover24h = parseFloat(item.turnover24h ?? "0") || 0;
                const fundingRate = parseFloat(item.fundingRate ?? "0") || 0;
                results.push({
                    symbol: sym,
                    baseAsset: sym.replace("USDT", ""),
                    quoteAsset: "USDT",
                    status: "TRADING",
                    quoteVolume24h: turnover24h,
                    fundingRate,
                    lastPrice
                });
            }
        }
        return results.sort((a, b) => b.quoteVolume24h - a.quoteVolume24h);
    } catch {
        return [];
    }
}

export async function fetchBybitKlines(
    symbol: string,
    interval: string,
    limit = 200
): Promise<Candle[]> {
    // Map standard timeframes to Bybit v5 interval codes
    const mapTf = (tf: string): string => {
        switch (tf) {
            case "15m": return "15";
            case "1h": return "60";
            case "4h": return "240";
            case "1d": return "D";
            default: return "15";
        }
    };

    const bybitInterval = mapTf(interval);
    const url = `${BYBIT_BASE_URL}/v5/market/kline?category=linear&symbol=${encodeURIComponent(symbol)}&interval=${bybitInterval}&limit=${limit}`;
    
    try {
        const res = await fetch(url, { signal: AbortSignal.timeout(10_000) });
        if (!res.ok) return [];
        const json = await res.json().catch(() => null);
        const list = json?.result?.list;
        if (!Array.isArray(list)) return [];

        // Bybit returns klines in desc order [start, open, high, low, close, volume, turnover]
        const candles: Candle[] = list
            .map((row: any[]) => {
                const openTime = Number(row[0]);
                const open = parseFloat(row[1]) || 0;
                const high = parseFloat(row[2]) || 0;
                const low = parseFloat(row[3]) || 0;
                const close = parseFloat(row[4]) || 0;
                const volume = parseFloat(row[5]) || 0;
                const quoteVolume = parseFloat(row[6]) || 0;
                const intervalMs = interval === "1d" ? 86400000 : interval === "4h" ? 14400000 : interval === "1h" ? 3600000 : 900000;
                const closeTime = openTime + intervalMs - 1;

                return {
                    openTime,
                    open,
                    high,
                    low,
                    close,
                    volume,
                    closeTime,
                    quoteVolume,
                    trades: 0
                };
            })
            .filter((c) => Number.isFinite(c.openTime) && Number.isFinite(c.close));

        candles.sort((a, b) => a.openTime - b.openTime);
        return candles;
    } catch {
        return [];
    }
}
