import { evaluateCloudSymbol } from "../supabase/functions/_shared/mtfEngine.ts";
import { type Candle } from "../supabase/functions/_shared/indicators.ts";

async function fetchBinanceKlines(symbol: string, interval: string, limit: number = 100): Promise<Candle[]> {
    const url = `https://fapi.binance.com/fapi/v1/klines?symbol=${symbol}&interval=${interval}&limit=${limit}`;
    const res = await fetch(url);
    if (!res.ok) {
        throw new Error(`Failed to fetch ${symbol} ${interval}: HTTP ${res.status}`);
    }
    const data: any[][] = await res.json();
    return data.map((d) => ({
        openTime: Number(d[0]),
        open: Number(d[1]),
        high: Number(d[2]),
        low: Number(d[3]),
        close: Number(d[4]),
        volume: Number(d[5]),
        closeTime: Number(d[6])
    }));
}

async function runLiveScannerTest() {
    console.log("=== Testing Real Live Cloud Scanner Engine ===");
    console.log("Connecting directly to Binance USDⓈ-M Futures live market data...");

    const testSymbols = ["BTCUSDT", "ETHUSDT", "SOLUSDT", "BNBUSDT", "XRPUSDT"];
    const results = [];

    for (const sym of testSymbols) {
        console.log(`\n----------------------------------------`);
        console.log(`Scanning live multi-timeframe market structure for ${sym}...`);
        try {
            const [candles15m, candles1h, candles4h, candles1d] = await Promise.all([
                fetchBinanceKlines(sym, "15m", 100),
                fetchBinanceKlines(sym, "1h", 100),
                fetchBinanceKlines(sym, "4h", 100),
                fetchBinanceKlines(sym, "1d", 100)
            ]);

            const currentPrice = candles15m[candles15m.length - 1].close;
            console.log(`Live ${sym} Price: $${currentPrice}`);

            const evalResult = evaluateCloudSymbol(
                sym,
                candles15m,
                candles1h,
                candles4h,
                candles1d,
                0.0001,
                Date.now(),
                true
            );

            console.log(`[Result] Decision: ${evalResult.decision}`);
            console.log(`[Result] Confluence Score: ${evalResult.confluenceScore}/100 (Quality: ${evalResult.signalQuality})`);
            console.log(`[Result] Market Regime: ${evalResult.regime}`);
            console.log(`[Result] Strategy: ${evalResult.adaptiveReport?.strategyType || "N/A"}`);
            console.log(`[Result] Lifecycle Stage: ${evalResult.adaptiveReport?.lifecycleReport?.stage || "N/A"}`);
            console.log(`[Result] Wave: ${evalResult.elliottWave?.currentWave || "N/A"} (${evalResult.elliottWave?.patternType || "N/A"})`);

            if (evalResult.decision === "CONFIRMED_LONG" || evalResult.decision === "CONFIRMED_SHORT") {
                console.log(`>>> CONFIRMED SIGNAL: ${evalResult.decision} at $${evalResult.entryPrice}`);
                console.log(`    Stop Loss: $${evalResult.stopLoss}`);
                console.log(`    TP1: $${evalResult.tp1} (Net R:R: ${evalResult.netRrTp1.toFixed(2)})`);
                console.log(`    TP2: $${evalResult.tp2} (Net R:R: ${evalResult.netRrTp2.toFixed(2)})`);
                console.log(`    TP3: $${evalResult.tp3}`);
                console.log(`    Signal Reason: ${evalResult.signalReason}`);
            } else {
                console.log(`    Status: NO_TRADE / WAIT (${evalResult.waitCondition || evalResult.invalidationCondition || "Consolidating / waiting for key level breach"})`);
            }

            results.push({
                symbol: sym,
                price: currentPrice,
                decision: evalResult.decision,
                score: evalResult.confluenceScore,
                quality: evalResult.signalQuality,
                regime: evalResult.regime,
                strategy: evalResult.adaptiveReport?.strategyType || "N/A"
            });
        } catch (err: any) {
            console.error(`Error scanning ${sym}:`, err.message);
        }
    }

    console.log("\n========================================");
    console.log("LIVE CLOUD SCANNER VERIFICATION RESULTS (Binance USDⓈ-M Futures):");
    console.table(results);
    console.log("========================================");
}

await runLiveScannerTest();
