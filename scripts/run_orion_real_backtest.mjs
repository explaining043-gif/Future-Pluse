/**
 * ORION Real Historical Validation Runner (Binance USDⓈ-M & Bybit V5 Linear USDT Perpetuals).
 * Never fabricates results: fetches live historical 15m/1H/4H/1D klines directly from exchange
 * REST APIs and outputs deterministic Baseline vs Upgraded ORION metrics.
 */
import { runOrionHistoricalBacktest } from "../supabase/functions/_shared/orion/orionTradingEngine.ts";

async function fetchBinanceHistory(symbol, interval, limit = 1000) {
    const url = `https://fapi.binance.com/fapi/v1/klines?symbol=${encodeURIComponent(symbol)}&interval=${interval}&limit=${limit}`;
    const res = await fetch(url, { signal: AbortSignal.timeout(12_000) });
    if (!res.ok) throw new Error(`Binance HTTP ${res.status} for ${symbol} ${interval}`);
    const rows = await res.json();
    return rows.map((r) => ({
        openTime: Number(r[0]),
        open: parseFloat(r[1]),
        high: parseFloat(r[2]),
        low: parseFloat(r[3]),
        close: parseFloat(r[4]),
        volume: parseFloat(r[5]),
        closeTime: Number(r[6]),
        quoteVolume: parseFloat(r[7] ?? "0"),
        trades: Number(r[8] ?? 0)
    }));
}

async function fetchBybitHistory(symbol, interval, tfMs, limit = 1000) {
    const url = `https://api.bybit.com/v5/market/kline?category=linear&symbol=${encodeURIComponent(symbol)}&interval=${interval}&limit=${limit}`;
    const res = await fetch(url, { signal: AbortSignal.timeout(12_000) });
    if (!res.ok) throw new Error(`Bybit HTTP ${res.status} for ${symbol} ${interval}`);
    const json = await res.json();
    const list = Array.isArray(json?.result?.list) ? [...json.result.list].reverse() : [];
    return list.map((r) => {
        const openTime = Number(r[0]);
        return {
            openTime,
            open: parseFloat(r[1]),
            high: parseFloat(r[2]),
            low: parseFloat(r[3]),
            close: parseFloat(r[4]),
            volume: parseFloat(r[5]),
            closeTime: openTime + tfMs - 1,
            quoteVolume: parseFloat(r[6] ?? "0"),
            trades: 0
        };
    });
}

async function main() {
    const targets = [
        { exchange: "BINANCE", symbol: "BTCUSDT", feeRoundTripPct: 0.10 },
        { exchange: "BINANCE", symbol: "ETHUSDT", feeRoundTripPct: 0.10 },
        { exchange: "BINANCE", symbol: "SOLUSDT", feeRoundTripPct: 0.10 },
        { exchange: "BYBIT", symbol: "BTCUSDT", feeRoundTripPct: 0.11 },
        { exchange: "BYBIT", symbol: "ETHUSDT", feeRoundTripPct: 0.11 },
        { exchange: "BYBIT", symbol: "SOLUSDT", feeRoundTripPct: 0.11 }
    ];

    const results = [];
    for (const t of targets) {
        try {
            let candles15m, candles1h, candles4h, candles1d;
            if (t.exchange === "BINANCE") {
                [candles15m, candles1h, candles4h, candles1d] = await Promise.all([
                    fetchBinanceHistory(t.symbol, "15m", 1000),
                    fetchBinanceHistory(t.symbol, "1h", 300),
                    fetchBinanceHistory(t.symbol, "4h", 150),
                    fetchBinanceHistory(t.symbol, "1d", 100)
                ]);
            } else {
                [candles15m, candles1h, candles4h, candles1d] = await Promise.all([
                    fetchBybitHistory(t.symbol, "15", 900_000, 1000),
                    fetchBybitHistory(t.symbol, "60", 3_600_000, 300),
                    fetchBybitHistory(t.symbol, "240", 14_400_000, 150),
                    fetchBybitHistory(t.symbol, "D", 86_400_000, 100)
                ]);
            }
            const metrics = runOrionHistoricalBacktest({
                exchange: t.exchange,
                symbol: t.symbol,
                candles15m,
                candles1h,
                candles4h,
                candles1d,
                feeRoundTripPct: t.feeRoundTripPct,
                slippageRoundTripPct: 0.06,
                fundingCostPctPerTrade: 0.01
            });
            results.push({ ok: true, bars: candles15m.length, metrics });
        } catch (err) {
            results.push({
                ok: false,
                exchange: t.exchange,
                symbol: t.symbol,
                error: err instanceof Error ? err.message : String(err)
            });
        }
    }

    console.log(JSON.stringify({ generatedAt: new Date().toISOString(), results }, null, 2));
}

main();
