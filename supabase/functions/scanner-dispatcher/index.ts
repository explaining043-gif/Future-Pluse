import { serve } from "https://deno.land/std@0.168.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";
import { fetchBinanceUsdtPerps } from "../_shared/binance.ts";

serve(async (req) => {
    try {
        const supabaseUrl = Deno.env.get("SUPABASE_URL")!;
        const supabaseServiceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;
        const supabase = createClient(supabaseUrl, supabaseServiceKey);

        // 1. Fetch eligible perpetuals from Binance
        const perps = await fetchBinanceUsdtPerps();
        if (perps.length === 0) {
            return new Response(JSON.stringify({ error: "No perps fetched from Binance" }), { status: 500 });
        }

        // 2. Upsert symbol registry
        for (const p of perps) {
            await supabase.from("scanner_symbols").upsert({
                symbol: p.symbol,
                base_asset: p.baseAsset,
                quote_asset: p.quoteAsset,
                is_active: true,
                quote_volume_24h: p.quoteVolume24h,
                funding_rate: p.fundingRate,
                mark_price: p.lastPrice,
                updated_at: new Date().toISOString()
            }, { onConflict: "symbol" });
        }

        // 3. Create cycle
        const { data: cycle, error: cycleErr } = await supabase
            .from("scanner_cycles")
            .insert({
                total_symbols: perps.length,
                status: "PROCESSING"
            })
            .select()
            .single();

        if (cycleErr || !cycle) {
            throw new Error(`Failed to create cycle: ${cycleErr?.message}`);
        }

        // 4. Chunk symbols into batches of 8 (Ceiling division: 450/8 = 57 batches, 500/8 = 63 batches)
        const batchSize = 8;
        const symbols = perps.map(p => p.symbol);
        const batchesToInsert = [];
        for (let i = 0; i < symbols.length; i += batchSize) {
            const chunk = symbols.slice(i, i + batchSize);
            batchesToInsert.push({
                cycle_id: cycle.cycle_id,
                symbols: chunk,
                status: "QUEUED"
            });
        }

        const { error: batchErr } = await supabase.from("scanner_batches").insert(batchesToInsert);
        if (batchErr) throw new Error(`Failed to insert batches: ${batchErr.message}`);

        return new Response(JSON.stringify({
            success: true,
            cycleId: cycle.cycle_id,
            totalSymbols: perps.length,
            totalBatches: batchesToInsert.length
        }), { headers: { "Content-Type": "application/json" } });

    } catch (err: any) {
        return new Response(JSON.stringify({ error: err.message }), { status: 500, headers: { "Content-Type": "application/json" } });
    }
});
