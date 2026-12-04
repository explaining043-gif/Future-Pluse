import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";
import { fetchBinanceKlines } from "../_shared/binance.ts";
import { evaluateCloudSymbolWithCache } from "../_shared/mtfEngine.ts";
import {
    analyzeCandidateWithInstitutionalGemini,
    createSupabaseBudgetRepo
} from "../_shared/institutionalGeminiAnalyst.ts";
import { createSupabaseInstitutionalCacheRepo } from "../_shared/institutionalGeminiCache.ts";
import { sanitizeSymbol } from "../_shared/institutionalGeminiSchemas.ts";
import { runGeminiChiefTraderAnalysis } from "../_shared/geminiChiefTrader.ts";
import { validateTradeWithRiskFirewall } from "../_shared/riskFirewall.ts";

Deno.serve(async (req) => {
    try {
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

        const body: any = await req.json().catch(() => ({}));
        const symbol = sanitizeSymbol(body?.symbol ?? "");
        if (!symbol || !symbol.endsWith("USDT")) {
            return new Response(JSON.stringify({ error: "Valid USD-M USDT perpetual symbol is required" }), {
                headers: { "Content-Type": "application/json" },
                status: 400
            });
        }

        const nowMs = Date.now();
        const cycleId = typeof body?.cycleId === "string" && body.cycleId.length > 0
            ? body.cycleId
            : `manual_${nowMs}`;

        const [c15m, c1h, c4h, c1d] = await Promise.all([
            fetchBinanceKlines(symbol, "15m", 250),
            fetchBinanceKlines(symbol, "1h", 250),
            fetchBinanceKlines(symbol, "4h", 250),
            fetchBinanceKlines(symbol, "1d", 100)
        ]);

        const analysis = evaluateCloudSymbolWithCache(
            symbol,
            c15m,
            {
                "1h": { kind: "candles", candles: c1h },
                "4h": { kind: "candles", candles: c4h },
                "1d": { kind: "candles", candles: c1d }
            },
            typeof body?.fundingRate === "number" ? body.fundingRate : null,
            nowMs,
            false
        );

        const supabase = createClient(supabaseUrl, supabaseServiceKey);
        const cacheRepo = createSupabaseInstitutionalCacheRepo(supabase);
        const budgetRepo = createSupabaseBudgetRepo(supabase);

        const review = await analyzeCandidateWithInstitutionalGemini({
            analysis,
            scanCycleId: cycleId,
            nowMs,
            cacheRepo,
            budgetRepo
        });

        await supabase
            .from("institutional_ai_reviews")
            .upsert({
                symbol,
                scan_cycle_id: cycleId,
                candle_confirmation_time_ms: analysis.candleConfirmationTime,
                quantitative_decision: analysis.decision,
                quantitative_score: analysis.confluenceScore,
                quantitative_status: review.quantitativeStatus,
                gemini_decision: review.aiResult?.final_decision ?? "NONE",
                final_decision: review.decisionValidation.finalDecision,
                ai_display_status: review.decisionValidation.aiDisplayStatus,
                market_bias: review.summary.market_bias,
                trend_maturity: review.summary.trend_maturity,
                mtf_assessment_json: review.aiResult?.mtf_assessment ?? {},
                reversal_risk: review.summary.reversal_risk,
                entry_timing: review.summary.entry_timing,
                primary_scenario_json: review.aiResult?.primary_scenario ?? {},
                alternative_scenario_json: review.aiResult?.alternative_scenario ?? {},
                counter_argument_json: review.aiResult?.counter_argument ?? {},
                reason_codes: review.summary.reason_codes,
                explanation: review.summary.reasoning ?? "",
                model_name: review.modelUsed,
                prompt_version: review.summary.prompt_version,
                feature_hash: review.featureHash,
                prompt_tokens: review.promptTokens,
                output_tokens: review.outputTokens,
                cache_hit: review.cacheHit,
                ai_execution_status: review.aiExecutionStatus,
                analysis_payload_json: review.summary
            }, { onConflict: "symbol,candle_confirmation_time_ms,prompt_version" })
            .then(() => null, () => null);

        let chiefTraderForecast = null;
        if (body?.includeChiefTrader !== false) {
            const lastPrice = c15m[c15m.length - 1]?.close ?? analysis.entryPrice ?? 0;
            if (lastPrice > 0) {
                chiefTraderForecast = await runGeminiChiefTraderAnalysis({
                    symbol,
                    currentPrice: lastPrice,
                    analysisResult: analysis,
                    fundingRate: typeof body?.fundingRate === "number" ? body.fundingRate : null,
                    nowMs
                }).catch(() => null);

                const zone = chiefTraderForecast?.predictiveEntryZone;
                if (chiefTraderForecast && zone && zone.direction !== "NO_TRADE") {
                    const firewall = validateTradeWithRiskFirewall({
                        symbol,
                        direction: zone.direction,
                        currentPrice: lastPrice,
                        entryPrice: zone.preferredEntryPrice,
                        stopLoss: zone.structuralStopLoss,
                        tp1: zone.tp1,
                        expectedRiskReward: zone.expectedRiskReward,
                        marketDataTimestampMs: chiefTraderForecast.marketDataTimestampMs,
                        nowMs
                    });
                    if (firewall.passed) {
                        await supabase
                            .from("ai_entry_setups")
                            .insert({
                                forecast_id: chiefTraderForecast.forecastId,
                                symbol,
                                direction: zone.direction,
                                entry_zone_low: zone.entryZoneLow,
                                entry_zone_high: zone.entryZoneHigh,
                                preferred_entry_price: zone.preferredEntryPrice,
                                structural_stop_loss: zone.structuralStopLoss,
                                tp1: zone.tp1,
                                tp2: zone.tp2,
                                tp3: zone.tp3,
                                expected_risk_reward: firewall.riskMetrics.netRr,
                                invalidation_price: zone.invalidationPrice,
                                confirmation_conditions: zone.confirmationConditions,
                                setup_status: "WATCHING_ZONE",
                                status_reason: chiefTraderForecast.decisionReason,
                                expires_at_ms: zone.expiresAtMs,
                                setup_payload_json: chiefTraderForecast
                            })
                            .then(() => null, () => null);
                    }
                }
            }
        }

        return new Response(JSON.stringify({
            symbol,
            quantitativeDecision: analysis.decision,
            quantitativeScore: analysis.confluenceScore,
            review: review.summary,
            aiResult: review.aiResult,
            chiefTraderForecast,
            errorDetail: review.errorDetail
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
