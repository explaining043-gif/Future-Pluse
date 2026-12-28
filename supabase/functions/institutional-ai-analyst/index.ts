import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";
import { fetchBinanceKlines } from "../_shared/binance.ts";
import { createFunctionLogger, persistExecutionLog, sanitizeLogMessage } from "../_shared/logger.ts";
import { evaluateCloudSymbolWithCache } from "../_shared/mtfEngine.ts";
import {
    analyzeCandidateWithInstitutionalGemini,
    createSupabaseBudgetRepo
} from "../_shared/institutionalGeminiAnalyst.ts";
import { createSupabaseInstitutionalCacheRepo } from "../_shared/institutionalGeminiCache.ts";
import { sanitizeSymbol } from "../_shared/institutionalGeminiSchemas.ts";
import { runGeminiChiefTraderAnalysis } from "../_shared/geminiChiefTrader.ts";
import { validateTradeWithRiskFirewall } from "../_shared/riskFirewall.ts";
import {
    buildSharedOrionBundleFromBinanceCandles,
    resolveUserEngineSelection,
    runAtlasEngineEvaluation,
    runOrionEngineEvaluation
} from "../_shared/engineRouter.ts";

Deno.serve(async (req) => {
    const logger = createFunctionLogger("institutional-ai-analyst", req);
    let supabase: ReturnType<typeof createClient> | null = null;
    try {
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
            logger.warn("authorize_caller", "UNAUTHORIZED_CALLER", "Rejected institutional-ai-analyst caller: service_role authorization required", {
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

        const body: any = await req.json().catch(() => ({}));
        const symbol = sanitizeSymbol(body?.symbol ?? "");
        if (!symbol || !symbol.endsWith("USDT")) {
            return new Response(JSON.stringify({
                error: "Valid USD-M USDT perpetual symbol is required",
                requestId: logger.requestId,
                executionId: logger.executionId
            }), {
                headers: logger.responseHeaders(),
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

        supabase = createClient(supabaseUrl, supabaseServiceKey);
        const requestedUserId = typeof body?.userId === "string" && body.userId.trim() ? body.userId.trim() : null;
        const userSelection = await resolveUserEngineSelection(supabase, requestedUserId);
        const effectiveEngine = body?.engineId === "ORION" || userSelection.active_engine_id === "ORION"
            ? (userSelection.orion_production_approved || body?.forceShadowMode === true ? "ORION" : "ATLAS")
            : "ATLAS";

        if (effectiveEngine === "ORION") {
            const orionBundle = buildSharedOrionBundleFromBinanceCandles({
                symbol,
                candles15m: c15m,
                candles1h: c1h,
                candles4h: c4h,
                candles1d: c1d,
                fundingRate: typeof body?.fundingRate === "number" ? body.fundingRate : null,
                nowMs
            });
            if (!orionBundle) {
                return new Response(JSON.stringify({
                    engine_id: "ORION",
                    status: "DATA_PENDING",
                    reason: "Insufficient perpetual MTF candles for ORION analysis",
                    requestId: logger.requestId,
                    executionId: logger.executionId
                }), { headers: logger.responseHeaders(), status: 200 });
            }
            const orionDecision = runOrionEngineEvaluation({
                bundle: orionBundle,
                userId: requestedUserId,
                isShadowMode: body?.forceShadowMode === true || !userSelection.orion_production_approved
            });
            return new Response(JSON.stringify({
                engine_id: "ORION",
                engine_version: orionDecision.engine_version,
                configuration_version: orionDecision.configuration_version,
                selection_revision: userSelection.selection_revision,
                decision: orionDecision,
                requestId: logger.requestId,
                executionId: logger.executionId
            }), { headers: logger.responseHeaders(), status: 200 });
        }

        const atlasOutput = runAtlasEngineEvaluation({
            symbol,
            candles15m: c15m,
            htfSources: {
                "1h": { kind: "candles", candles: c1h },
                "4h": { kind: "candles", candles: c4h },
                "1d": { kind: "candles", candles: c1d }
            },
            fundingRate: typeof body?.fundingRate === "number" ? body.fundingRate : null,
            nowMs
        });
        const analysis = atlasOutput.analysis;

        const cacheRepo = createSupabaseInstitutionalCacheRepo(supabase);
        const budgetRepo = createSupabaseBudgetRepo(supabase);

        const review = await analyzeCandidateWithInstitutionalGemini({
            analysis,
            scanCycleId: cycleId,
            nowMs,
            cacheRepo,
            budgetRepo
        });

        const { error: revErr } = await supabase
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
            }, { onConflict: "symbol,candle_confirmation_time_ms,prompt_version" });
        if (revErr) {
            logger.warn("upsert_ai_review", "AI_REVIEW_UPSERT_WARN", revErr.message, { details: { symbol } });
        }

        let chiefTraderForecast = null;
        if (body?.includeChiefTrader !== false) {
            const lastPrice = c15m[c15m.length - 1]?.close ?? analysis.entryPrice ?? 0;
            if (lastPrice > 0) {
                try {
                    chiefTraderForecast = await runGeminiChiefTraderAnalysis({
                        symbol,
                        currentPrice: lastPrice,
                        analysisResult: analysis,
                        fundingRate: typeof body?.fundingRate === "number" ? body.fundingRate : null,
                        nowMs
                    });
                } catch (ctErr) {
                    logger.warn("chief_trader_analysis", "CHIEF_TRADER_WARN", sanitizeLogMessage(ctErr), {
                        details: { symbol }
                    });
                    chiefTraderForecast = null;
                }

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
                        const { error: setupErr } = await supabase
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
                            });
                        if (setupErr) {
                            logger.warn("insert_ai_entry_setup", "AI_ENTRY_SETUP_WARN", setupErr.message, {
                                details: { symbol }
                            });
                        }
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
            errorDetail: review.errorDetail,
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            headers: logger.responseHeaders(),
            status: 200
        });
    } catch (err: any) {
        const entry = logger.error("institutional_ai_unhandled", "INSTITUTIONAL_AI_ERROR", err, { httpStatus: 500 });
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
