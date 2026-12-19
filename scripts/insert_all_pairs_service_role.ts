import { readFileSync } from "node:fs";

async function insertAllPairs(serviceRoleKey: string) {
    const supabaseUrl = "https://uxmnryqyfawlqskwsqxo.supabase.co";
    console.log("Fetching live Binance Futures USDT Perpetual pairs...");

    const res = await fetch("https://fapi.binance.com/fapi/v1/ticker/24hr");
    const data: any[] = await res.json();
    const usdtPerps = data
        .filter((t) => t.symbol.endsWith("USDT") && parseFloat(t.quoteVolume) > 100000)
        .map((t) => ({
            symbol: t.symbol,
            base_asset: t.symbol.replace("USDT", ""),
            quote_asset: "USDT",
            quote_volume_24h: parseFloat(t.quoteVolume) || 0,
            mark_price: parseFloat(t.lastPrice) || 0,
            overall_status: "IDLE",
            unified_decision: "WAIT",
            unified_score: 50.0
        }))
        .sort((a, b) => b.quote_volume_24h - a.quote_volume_24h);

    console.log(`Found ${usdtPerps.length} active USDT perpetual pairs.`);
    console.log(`Inserting into Supabase (${supabaseUrl}) via service_role API...`);

    const chunkSize = 100;
    let inserted = 0;

    for (let i = 0; i < usdtPerps.length; i += chunkSize) {
        const chunk = usdtPerps.slice(i, i + chunkSize);
        const upRes = await fetch(`${supabaseUrl}/rest/v1/scanner_symbols`, {
            method: "POST",
            headers: {
                "apikey": serviceRoleKey,
                "Authorization": `Bearer ${serviceRoleKey}`,
                "Content-Type": "application/json",
                "Prefer": "resolution=merge-duplicates"
            },
            body: JSON.stringify(chunk)
        });

        if (!upRes.ok) {
            const errText = await upRes.text();
            throw new Error(`Failed inserting chunk ${i}-${i + chunk.length}: HTTP ${upRes.status} ${errText}`);
        }

        inserted += chunk.length;
        console.log(`Inserted ${inserted} / ${usdtPerps.length} pairs...`);
    }

    console.log(`\nSUCCESS! All ${inserted} Binance USDⓈ-M Futures pairs are now live in Supabase scanner_symbols!`);
}

const keyArg = process.argv[2];
if (keyArg) {
    insertAllPairs(keyArg).catch(console.error);
} else {
    console.log("Usage: node scripts/insert_all_pairs_service_role.ts <SERVICE_ROLE_KEY>");
}
