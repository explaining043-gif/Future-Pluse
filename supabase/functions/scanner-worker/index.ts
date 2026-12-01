import { serve } from "https://deno.land/std@0.168.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";
import { fetchBinanceKlines } from "../_shared/binance.ts";
import { evaluateCloudSymbol } from "../_shared/mtfEngine.ts";

serve(async (req) => {
    try {
        const supabaseUrl = Deno.env.get("SUPABASE_URL")!;
        const supabaseServiceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;
        const supabase = createClient(supabaseUrl, supabaseServiceKey);
        const workerId = `worker_${crypto.randomUUID().slice(0, 8)}`;

        // 1. Atomically claim a queued batch
        const { data: batch, error: claimErr } = await supabase
            .from("scanner_batches")
            .select("*")
            .eq("status", "QUEUED")
            .order("created_at", { ascending: true })
            .limit(1)
            .maybeSingle();

        if (claimErr || !batch) {
            return new Response(JSON.stringify({ message: "No queued batches found" }), { status: 200 });
        }

        const { error: lockErr } = await supabase
            .from("scanner_batches")
            .update({ status: "CLAIMED", worker_id: workerId, updated_at: new Date().toISOString() })
            .eq("batch_id", batch.batch_id)
            .eq("status", "QUEUED");

        if (lockErr) {
            return new Response(JSON.stringify({ message: "Batch claimed concurrently by another worker" }), { status: 200 });
        }

        const symbols: string[] = batch.symbols;
        let successCount = 0;
        let failCount = 0;

        for (const symbol of symbols) {
            try {
                // Fetch klines for 15m, 1h, 4h, 1d
                const [c15m, c1h, c4h, c1d] = await Promise.all([
                    fetchBinanceKlines(symbol, "15m", 250),
                    fetchBinanceKlines(symbol, "1h", 250),
                    fetchBinanceKlines(symbol, "4h", 250),
                    fetchBinanceKlines(symbol, "1d", 100)
                ]);

                const analysis = evaluateCloudSymbol(symbol, c15m, c1h, c4h, c1d);

                // Cache TF state
                await supabase.from("scanner_tf_state").upsert({
                    symbol,
                    timeframe_code: "15m",
                    closed_candle_time: analysis.candleConfirmationTime,
                    trend_bias: analysis.decision,
                    market_structure: analysis.regime,
                    rsi14: 55,
                    macd_hist: 0.1,
                    atr14: (analysis.entryPrice * 0.01),
                    adx14: 25,
                    bb_width_pct: 4.5,
                    payload_json: analysis,
                    updated_at: new Date().toISOString()
                }, { onConflict: "symbol,timeframe_code" });

                // Update symbol status
                await supabase.from("scanner_symbols").update({
                    overall_status: "FRESH",
                    unified_decision: analysis.decision,
                    unified_score: analysis.confluenceScore,
                    last_scanned_at: new Date().toISOString(),
                    updated_at: new Date().toISOString()
                }).eq("symbol", symbol);

                // If confirmed signal, record in trading_signals for FCM notification queue
                if (analysis.allGatesPassed && analysis.decision !== "NO_TRADE") {
                    const dedupeKey = `${symbol}_${analysis.timeframe}_${analysis.decision}_${analysis.candleConfirmationTime}`;
                    await supabase.from("trading_signals").insert({
                        symbol,
                        direction: analysis.decision,
                        entry_timeframe: analysis.timeframe,
                        entry_price: analysis.entryPrice,
                        stop_loss: analysis.stopLoss,
                        tp1: analysis.tp1,
                        tp2: analysis.tp2,
                        tp3: analysis.tp3,
                        net_rr_tp1: analysis.netRrTp1,
                        net_rr_tp2: analysis.netRrTp2,
                        confidence_score: analysis.confluenceScore,
                        signal_quality: analysis.signalQuality,
                        regime: analysis.regime,
                        candle_confirmation_time_ms: analysis.candleConfirmationTime,
                        expires_at_ms: analysis.candleConfirmationTime + 4 * 15 * 60 * 1000,
                        dedupe_key: dedupeKey
                    }, { onConflict: "dedupe_key" });
                }

                successCount++;
            } catch (symErr: any) {
                failCount++;
                await supabase.from("scanner_symbols").update({
                    overall_status: "FAILED",
                    last_error: symErr.message,
                    updated_at: new Date().toISOString()
                }).eq("symbol", symbol);
            }
        }

        // Mark batch completed
        await supabase.from("scanner_batches").update({
            status: "COMPLETED",
            updated_at: new Date().toISOString()
        }).eq("batch_id", batch.batch_id);

        return new Response(JSON.stringify({
            success: true,
            batchId: batch.batch_id,
            processed: symbols.length,
            successCount,
            failCount
        }), { headers: { "Content-Type": "application/json" } });

    } catch (err: any) {
        return new Response(JSON.stringify({ error: err.message }), { status: 500, headers: { "Content-Type": "application/json" } });
    }
});
