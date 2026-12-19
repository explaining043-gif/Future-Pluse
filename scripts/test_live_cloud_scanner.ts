import { readFileSync } from "node:fs";

// Load .env
const envText = readFileSync(".env", "utf8");
const env: Record<string, string> = {};
for (const line of envText.split("\n")) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith("#")) continue;
    const eqIdx = trimmed.indexOf("=");
    if (eqIdx > 0) {
        env[trimmed.slice(0, eqIdx).trim()] = trimmed.slice(eqIdx + 1).trim();
    }
}

const supabaseUrl = env.SUPABASE_URL || "https://uxmnryqyfawlqskwsqxo.supabase.co";
const anonKey = env.SUPABASE_ANON_KEY;

async function checkCloudScanner() {
    console.log("=== Testing Live Cloud Scanner Status ===");
    console.log(`Target Supabase URL: ${supabaseUrl}`);

    const headers: Record<string, string> = {
        "apikey": anonKey,
        "Authorization": `Bearer ${anonKey}`,
        "Content-Type": "application/json"
    };

    // 1. Query scanner_cycles
    console.log("\n1. Fetching latest scanner_cycles...");
    try {
        const res = await fetch(`${supabaseUrl}/rest/v1/scanner_cycles?select=*&order=started_at.desc&limit=5`, {
            headers
        });
        console.log(`HTTP Status: ${res.status} ${res.statusText}`);
        const data = await res.json();
        console.log(`Cycles count: ${Array.isArray(data) ? data.length : 0}`);
        if (Array.isArray(data) && data.length > 0) {
            console.log("Latest cycle:", JSON.stringify(data[0], null, 2));
        } else {
            console.log("Response:", data);
        }
    } catch (err) {
        console.error("Error fetching scanner_cycles:", err);
    }

    // 2. Query scanner_symbols
    console.log("\n2. Fetching scanner_symbols...");
    try {
        const res = await fetch(`${supabaseUrl}/rest/v1/scanner_symbols?select=symbol,quote_volume_24h,mark_price,overall_status,unified_decision&order=quote_volume_24h.desc&limit=5`, {
            headers
        });
        console.log(`HTTP Status: ${res.status} ${res.statusText}`);
        const data = await res.json();
        console.log(`Symbols count: ${Array.isArray(data) ? data.length : 0}`);
        if (Array.isArray(data) && data.length > 0) {
            console.log("Top symbols:", data);
        } else {
            console.log("Response:", data);
        }
    } catch (err) {
        console.error("Error fetching scanner_symbols:", err);
    }

    // 3. Query trading_signals
    console.log("\n3. Fetching trading_signals...");
    try {
        const res = await fetch(`${supabaseUrl}/rest/v1/trading_signals?select=signal_id,symbol,direction,entry_price,confidence_score,lifecycle_status,created_at&order=created_at.desc&limit=5`, {
            headers
        });
        console.log(`HTTP Status: ${res.status} ${res.statusText}`);
        const data = await res.json();
        console.log(`Trading signals count: ${Array.isArray(data) ? data.length : 0}`);
        if (Array.isArray(data) && data.length > 0) {
            console.log("Latest signals:", data);
        } else {
            console.log("Response:", data);
        }
    } catch (err) {
        console.error("Error fetching trading_signals:", err);
    }

    // 4. Test invoking scanner-dispatcher Edge Function
    console.log("\n4. Pinging scanner-dispatcher function...");
    try {
        const res = await fetch(`${supabaseUrl}/functions/v1/scanner-dispatcher`, {
            method: "POST",
            headers,
            body: JSON.stringify({ triggerSource: "manual_verification" })
        });
        console.log(`HTTP Status: ${res.status} ${res.statusText}`);
        const text = await res.text();
        console.log("Response from scanner-dispatcher:", text.slice(0, 300));
    } catch (err) {
        console.error("Error invoking scanner-dispatcher:", err);
    }
}

await checkCloudScanner();
