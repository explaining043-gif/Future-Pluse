import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";
import { fetchBinanceKlines } from "../_shared/binance.ts";
import { evaluateCloudSymbol } from "../_shared/mtfEngine.ts";
import {
    analyzeElliottCandidateWithGemini,
    type CloudElliottWaveAiInsight,
    type ElliottAiCacheRepo
} from "../_shared/elliottGemini.ts";

Deno.serve(async (req) => {
    const supabaseUrl = Deno.env.get("SUPABASE_URL");
    const supabaseServiceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
    if (!supabaseUrl || !supabaseServiceKey) {
        return new Response(JSON.stringify({ error: "Missing Supabase environment variables" }), {
            headers: { "Content-Type": "application/json" },
            status: 500
        });
    }

    if (!(await isServiceRoleAuthorized(req, supabaseUrl, supabaseServiceKey))) {
        return new Response(JSON.stringify({ error: "Unauthorized: service_role authorization required" }), {
            headers: { "Content-Type": "application/json" },
            status: 401
        });
    }

    let body: { symbol?: string } = {};
    try {
        if (req.method === "POST") {
            const raw = await req.text();
            if (raw.trim().length > 0) body = JSON.parse(raw);
        }
    } catch {
        // Ignore invalid body
    }

    const cleanSymbol = (body.symbol ?? "").trim().toUpperCase();
    if (!cleanSymbol || !/^[A-Z0-9]{4,24}$/.test(cleanSymbol)) {
        return new Response(JSON.stringify({ error: "Valid USD-M Futures symbol is required" }), {
            headers: { "Content-Type": "application/json" },
            status: 400
        });
    }

    const supabase = createClient(supabaseUrl, supabaseServiceKey);
    const cacheRepo: ElliottAiCacheRepo = {
        async getCached(inputHash: string, nowMs: number): Promise<CloudElliottWaveAiInsight | null> {
            const { data } = await supabase
                .from("elliott_ai_cache")
                .select("insight_json")
                .eq("input_hash", inputHash)
                .gt("expires_at", new Date(nowMs).toISOString())
                .maybeSingle();
            return (data?.insight_json as CloudElliottWaveAiInsight) ?? null;
        },
        async saveCache(params) {
            await supabase
                .from("elliott_ai_cache")
                .upsert({
                    input_hash: params.inputHash,
                    symbol: params.symbol,
                    timeframe_code: params.timeframe,
                    model_used: params.modelUsed,
                    insight_json: params.insight,
                    prompt_tokens: params.promptTokens,
                    output_tokens: params.outputTokens,
                    expires_at: new Date(Date.now() + params.ttlMinutes * 60_000).toISOString()
                }, { onConflict: "input_hash" });
        }
    };

    try {
        const nowMs = Date.now();
        const [c15m, c1h, c4h, c1d] = await Promise.all([
            fetchBinanceKlines(cleanSymbol, "15m", 250),
            fetchBinanceKlines(cleanSymbol, "1h", 250),
            fetchBinanceKlines(cleanSymbol, "4h", 250),
            fetchBinanceKlines(cleanSymbol, "1d", 100)
        ]);

        const analysis = evaluateCloudSymbol(cleanSymbol, c15m, c1h, c4h, c1d, null, nowMs, false);
        if (!analysis.elliottWave) {
            return new Response(JSON.stringify({ symbol: cleanSymbol, error: "Elliott Wave unavailable" }), {
                headers: { "Content-Type": "application/json" },
                status: 422
            });
        }

        const aiInsight = await analyzeElliottCandidateWithGemini({
            symbol: cleanSymbol,
            timeframe: analysis.timeframe,
            decision: analysis.decision,
            allGatesPassed: analysis.allGatesPassed,
            confluenceScore: analysis.confluenceScore,
            regime: analysis.regime,
            signalReason: analysis.signalReason,
            elliott: analysis.elliottWave
        }, {
            nowMs,
            cacheRepo
        });

        return new Response(JSON.stringify({
            symbol: cleanSymbol,
            decision: analysis.decision,
            confluenceScore: analysis.confluenceScore,
            elliottWaveSummary: analysis.elliottWaveSummary ?? null,
            elliottAiInsight: aiInsight
        }), {
            headers: { "Content-Type": "application/json" },
            status: 200
        });
    } catch (err: any) {
        return new Response(JSON.stringify({ error: err?.message ?? String(err) }), {
            headers: { "Content-Type": "application/json" },
            status: 500
        });
    }
});
