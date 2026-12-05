import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";
import { fetchBinanceKlines } from "../_shared/binance.ts";
import { createFunctionLogger, persistExecutionLog } from "../_shared/logger.ts";
import { evaluateCloudSymbol } from "../_shared/mtfEngine.ts";
import {
    analyzeElliottCandidateWithGemini,
    type CloudElliottWaveAiInsight,
    type ElliottAiCacheRepo
} from "../_shared/elliottGemini.ts";

Deno.serve(async (req) => {
    const logger = createFunctionLogger("elliott-ai-analyzer", req);
    const supabaseUrl = (Deno.env.get("SUPABASE_URL") ?? "").trim().replace(/\/+$/, "");
    const supabaseServiceKey = (Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "").trim();
    if (!supabaseUrl || !supabaseServiceKey) {
        logger.error("env_check", "MISSING_ENV_VARS", "Missing SUPABASE_URL or SUPABASE_SERVICE_ROLE_KEY", {
            httpStatus: 500
        });
        return new Response(JSON.stringify({
            error: "Missing Supabase environment variables",
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            headers: logger.responseHeaders(),
            status: 500
        });
    }

    if (!(await isServiceRoleAuthorized(req, supabaseUrl, supabaseServiceKey))) {
        logger.warn("authorize_caller", "UNAUTHORIZED_CALLER", "Rejected elliott-ai-analyzer caller: service_role authorization required", {
            httpStatus: 401
        });
        return new Response(JSON.stringify({
            error: "Unauthorized: service_role authorization required",
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            headers: logger.responseHeaders(),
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
        return new Response(JSON.stringify({
            error: "Valid USD-M Futures symbol is required",
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            headers: logger.responseHeaders(),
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
            return new Response(JSON.stringify({
                symbol: cleanSymbol,
                error: "Elliott Wave unavailable",
                requestId: logger.requestId,
                executionId: logger.executionId
            }), {
                headers: logger.responseHeaders(),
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
            elliottAiInsight: aiInsight,
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            headers: logger.responseHeaders(),
            status: 200
        });
    } catch (err: any) {
        const entry = logger.error("elliott_analyzer_unhandled", "ELLIOTT_ANALYZER_ERROR", err, {
            httpStatus: 500,
            details: { symbol: cleanSymbol }
        });
        await persistExecutionLog(supabase, { level: "ERROR", entry });
        return new Response(JSON.stringify({
            error: entry.message,
            errorCode: entry.errorCode,
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            headers: logger.responseHeaders(),
            status: 500
        });
    }
});
