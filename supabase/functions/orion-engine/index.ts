import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";
import { createFunctionLogger, sanitizeLogMessage } from "../_shared/logger.ts";
import {
    ORION_CONFIG_VERSION,
    ORION_ENGINE_ID,
    ORION_ENGINE_VERSION,
    type OrionExchange
} from "../_shared/orion/orionTypes.ts";
import {
    evaluateOrionDecision,
    evaluateOrionShadowOutcome,
    fetchOrionMtfBundle,
    runOrionHistoricalBacktest
} from "../_shared/orion/orionTradingEngine.ts";
import {
    resolveOrionGeminiConfig,
    runOrionGeminiValidation
} from "../_shared/orion/orionGeminiAnalyst.ts";

const CORS_HEADERS = {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
    "Access-Control-Allow-Methods": "GET, POST, OPTIONS"
};

function jsonResponse(body: unknown, status: number): Response {
    return new Response(JSON.stringify(body), {
        status,
        headers: {
            "Content-Type": "application/json",
            ...CORS_HEADERS
        }
    });
}

async function resolveAuthenticatedUser(
    req: Request,
    supabaseUrl: string,
    supabaseAnonKey: string
): Promise<{ userId: string | null; error: string | null }> {
    const authHeader = req.headers.get("authorization") ?? req.headers.get("Authorization") ?? "";
    const token = authHeader.replace(/^\s*Bearer\s+/i, "").trim();
    if (!token) return { userId: null, error: "Missing bearer session token" };

    const authClient = createClient(supabaseUrl, supabaseAnonKey, {
        global: { headers: { Authorization: `Bearer ${token}` } },
        auth: { persistSession: false }
    });
    const { data, error } = await authClient.auth.getUser(token);
    if (error || !data?.user?.id) {
        return { userId: null, error: "Invalid or expired user session" };
    }
    return { userId: data.user.id, error: null };
}

Deno.serve(async (req) => {
    if (req.method === "OPTIONS") {
        return new Response("ok", { headers: CORS_HEADERS });
    }

    const logger = createFunctionLogger("orion-engine", req);

    try {
        const supabaseUrl = (Deno.env.get("SUPABASE_URL") ?? "").trim().replace(/\/+$/, "");
        const serviceKey = (Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "").trim();
        const anonKey = (Deno.env.get("SUPABASE_ANON_KEY") ?? serviceKey).trim();
        if (!supabaseUrl || !serviceKey) {
            return jsonResponse({ error: "Server configuration incomplete" }, 500);
        }

        const admin = createClient(supabaseUrl, serviceKey, { auth: { persistSession: false } });
        const isServiceCall = await isServiceRoleAuthorized(req, supabaseUrl, serviceKey);

        let userId: string | null = null;
        if (!isServiceCall) {
            const auth = await resolveAuthenticatedUser(req, supabaseUrl, anonKey);
            if (!auth.userId) {
                return jsonResponse({ error: auth.error ?? "Unauthorized" }, 401);
            }
            userId = auth.userId;
        }

        // GET: isolated ORION dashboard snapshot (preferences + shadow decisions + evaluations + backtests)
        if (req.method === "GET") {
            const [prefsRes, decisionsRes, shadowRes, backtestsRes] = await Promise.all([
                userId
                    ? admin.from("user_engine_preferences").select("*").eq("user_id", userId).maybeSingle()
                    : Promise.resolve({ data: null, error: null }),
                admin
                    .from("orion_signal_decisions")
                    .select("*")
                    .or(userId ? `user_id.eq.${userId},user_id.is.null` : "user_id.is.null")
                    .order("decision_timestamp", { ascending: false })
                    .limit(40),
                admin
                    .from("orion_shadow_evaluations")
                    .select("*")
                    .or(userId ? `user_id.eq.${userId},user_id.is.null` : "user_id.is.null")
                    .order("created_at", { ascending: false })
                    .limit(30),
                admin
                    .from("orion_backtest_runs")
                    .select("*")
                    .or(userId ? `user_id.eq.${userId},user_id.is.null` : "user_id.is.null")
                    .order("created_at", { ascending: false })
                    .limit(10)
            ]);

            const preferences = prefsRes.data ?? {
                active_engine: "ATLAS",
                orion_shadow_mode_enabled: true,
                orion_production_approved: false,
                orion_approved_at: null,
                live_auto_trading_enabled: false,
                engine_config_version: ORION_CONFIG_VERSION,
                selection_revision: 1
            };

            const geminiCfg = resolveOrionGeminiConfig();
            return jsonResponse({
                engine_id: ORION_ENGINE_ID,
                engine_version: ORION_ENGINE_VERSION,
                gemini_ai_configured: geminiCfg.configured,
                gemini_ai_model: geminiCfg.model,
                gemini_key_source: geminiCfg.keySource,
                preferences,
                decisions: decisionsRes.data ?? [],
                shadow_evaluations: shadowRes.data ?? [],
                backtest_runs: backtestsRes.data ?? [],
                atlas_isolation_note: "ATLAS remains untouched and default. ORION operates in Shadow Mode until explicit user approval."
            }, 200);
        }

        if (req.method !== "POST") {
            return jsonResponse({ error: "Method not allowed" }, 405);
        }

        const body = await req.json().catch(() => ({})) as Record<string, unknown>;
        const action = String(body.action ?? "analyze").trim().toLowerCase();

        // 1. Update user engine preferences (strict guardrails: never auto-promote ORION or enable live trading)
        if (action === "update_preferences") {
            if (!userId) return jsonResponse({ error: "User authentication required" }, 401);
            const { data: existing } = await admin
                .from("user_engine_preferences")
                .select("*")
                .eq("user_id", userId)
                .maybeSingle();

            const nextShadow = typeof body.orion_shadow_mode_enabled === "boolean"
                ? body.orion_shadow_mode_enabled
                : (existing?.orion_shadow_mode_enabled ?? true);

            const requestedEngine = String(body.active_engine ?? existing?.active_engine ?? "ATLAS").toUpperCase();
            if (requestedEngine !== "ATLAS" && requestedEngine !== "ORION") {
                return jsonResponse({ error: "active_engine must be ATLAS or ORION" }, 400);
            }

            const alreadyApproved = Boolean(existing?.orion_production_approved);
            const explicitApproval = body.explicit_user_approval === true;
            const nextApproved = requestedEngine === "ORION"
                ? (alreadyApproved || explicitApproval)
                : alreadyApproved;

            if (requestedEngine === "ORION" && !nextApproved) {
                return jsonResponse({
                    error: "Explicit user approval (explicit_user_approval: true) is required to switch active engine to ORION."
                }, 403);
            }

            const nextRevision = Number(existing?.selection_revision ?? 0) + 1;
            const nowIso = new Date().toISOString();
            const { data: saved, error: upsertErr } = await admin
                .from("user_engine_preferences")
                .upsert({
                    user_id: userId,
                    active_engine: requestedEngine,
                    orion_shadow_mode_enabled: nextShadow,
                    orion_production_approved: nextApproved,
                    orion_approved_at: requestedEngine === "ORION"
                        ? (existing?.orion_approved_at ?? nowIso)
                        : (existing?.orion_approved_at ?? null),
                    live_auto_trading_enabled: false,
                    selection_revision: nextRevision,
                    updated_at: nowIso
                }, { onConflict: "user_id" })
                .select("*")
                .single();

            if (upsertErr) {
                return jsonResponse({ error: sanitizeLogMessage(upsertErr.message) }, 500);
            }
            return jsonResponse({ preferences: saved }, 200);
        }

        // 2. Analyze single symbol on Binance or Bybit perpetuals (Shadow Mode enforced when unapproved)
        if (action === "analyze") {
            const exchangeRaw = String(body.exchange ?? "BINANCE").toUpperCase();
            const exchange: OrionExchange = exchangeRaw === "BYBIT" ? "BYBIT" : "BINANCE";
            const symbol = String(body.symbol ?? "BTCUSDT").trim().toUpperCase();
            if (!/^[A-Z0-9]{4,24}$/.test(symbol) || !symbol.endsWith("USDT")) {
                return jsonResponse({ error: "Valid USDT perpetual symbol required" }, 400);
            }

            const bundle = await fetchOrionMtfBundle(exchange, symbol);
            const { data: prevRow } = await admin
                .from("orion_signal_decisions")
                .select("status")
                .eq("exchange", exchange)
                .eq("symbol", symbol)
                .eq("is_shadow_mode", true)
                .order("candle_timestamp", { ascending: false })
                .limit(1)
                .maybeSingle();

            // Always run in Shadow Mode unless user explicitly approved production AND selected ORION
            let isShadowMode = true;
            if (userId) {
                const { data: pref } = await admin
                    .from("user_engine_preferences")
                    .select("active_engine, orion_production_approved")
                    .eq("user_id", userId)
                    .maybeSingle();
                if (pref?.active_engine === "ORION" && pref?.orion_production_approved === true) {
                    isShadowMode = false;
                }
            }

            const geminiCfg = resolveOrionGeminiConfig();
            const visionCacheKey = `orion_gem:${exchange}:${symbol}:4H:${bundle.frames["4H"].latestCandleOpenTime}`;
            const { data: cachedVision } = await admin
                .from("orion_ai_vision_cache")
                .select("visual_status, confidence_adjustment, raw_conflict_detected, expires_at")
                .eq("cache_key", visionCacheKey)
                .maybeSingle();

            const validCached = cachedVision && new Date(cachedVision.expires_at).getTime() > Date.now()
                ? {
                    visual_status: cachedVision.visual_status as "VERIFIED" | "UNCERTAIN" | "CONFLICT",
                    confidence_adjustment: Number(cachedVision.confidence_adjustment ?? 0),
                    raw_conflict_detected: Boolean(cachedVision.raw_conflict_detected)
                }
                : null;

            let decision = evaluateOrionDecision({
                bundle,
                userId,
                isShadowMode,
                previousStatus: prevRow?.status ?? null,
                cachedVisionResult: validCached,
                aiVisionBudgetRemaining: geminiCfg.configured && !validCached
            });

            // Selective server-side Gemini check only when raw structure warrants validation & uncached
            if (geminiCfg.configured && !validCached && decision.status !== "DATA_PENDING" && decision.direction !== "NEUTRAL") {
                const gemObs = await runOrionGeminiValidation({ decision });
                if (gemObs.invoked && !gemObs.skippedReason) {
                    const expiresAt = new Date(Date.now() + 4 * 60 * 60 * 1000).toISOString();
                    await admin.from("orion_ai_vision_cache").upsert({
                        cache_key: visionCacheKey,
                        exchange,
                        symbol,
                        timeframe: "4H",
                        candle_timestamp: bundle.frames["4H"].latestCandleOpenTime,
                        context_hash: decision.market_regime,
                        visual_status: gemObs.visual_status,
                        visual_summary: gemObs.visual_summary,
                        confidence_adjustment: gemObs.confidence_adjustment,
                        raw_conflict_detected: gemObs.raw_conflict_detected,
                        expires_at: expiresAt
                    }, { onConflict: "cache_key" });

                    decision = evaluateOrionDecision({
                        bundle,
                        userId,
                        isShadowMode,
                        previousStatus: prevRow?.status ?? null,
                        cachedVisionResult: {
                            visual_status: gemObs.visual_status,
                            confidence_adjustment: gemObs.confidence_adjustment,
                            raw_conflict_detected: gemObs.raw_conflict_detected
                        },
                        aiVisionBudgetRemaining: false
                    });
                }
            }

            // Persist decision idempotently
            const { error: decErr } = await admin
                .from("orion_signal_decisions")
                .upsert({
                    signal_id: decision.signal_id,
                    user_id: decision.user_id,
                    exchange: decision.exchange,
                    symbol: decision.symbol,
                    engine_id: decision.engine_id,
                    engine_version: decision.engine_version,
                    configuration_version: decision.configuration_version,
                    timeframe: decision.timeframe,
                    candle_timestamp: decision.candle_timestamp,
                    candle_closed: decision.candle_closed,
                    direction: decision.direction,
                    status: decision.status,
                    confidence_level: decision.confidence_level,
                    confidence_score: decision.confidence_score,
                    adaptive_threshold: decision.adaptive_threshold,
                    market_regime: decision.market_regime,
                    trend_lifecycle: decision.trend_lifecycle,
                    selected_strategy: decision.selected_strategy,
                    entry_timing_state: decision.entry_timing_state,
                    reversal_risk_level: decision.reversal_risk_level,
                    evidence_breakdown: decision.evidence_breakdown,
                    mtf_matrix: decision.mtf_matrix,
                    annotations_json: decision.annotations_json,
                    entry_price: decision.entry_price,
                    stop_loss: decision.stop_loss,
                    take_profit_levels: decision.take_profit_levels,
                    net_risk_reward: decision.net_risk_reward,
                    estimated_fee_slippage_pct: decision.estimated_fee_slippage_pct,
                    invalidation_reason: decision.invalidation_reason,
                    status_transition_reason: decision.status_transition_reason,
                    ai_vision_status: decision.ai_vision_status,
                    is_shadow_mode: decision.is_shadow_mode,
                    decision_timestamp: decision.decision_timestamp,
                    idempotency_key: decision.idempotency_key
                }, { onConflict: "idempotency_key", ignoreDuplicates: false });

            if (decErr) {
                logger.warn("analyze", "ORION_DECISION_UPSERT_WARN", sanitizeLogMessage(decErr.message));
            } else {
                await admin
                    .from("orion_signal_status_history")
                    .upsert({
                        signal_id: decision.signal_id,
                        user_id: decision.user_id,
                        previous_status: decision.previous_status,
                        new_status: decision.status,
                        transition_reason: decision.status_transition_reason,
                        confidence_score: decision.confidence_score,
                        candle_timestamp: decision.candle_timestamp
                    }, { onConflict: "signal_id,new_status,candle_timestamp", ignoreDuplicates: true });

                if (decision.is_shadow_mode && decision.status === "CONFIRMED") {
                    const shadowEval = evaluateOrionShadowOutcome(
                        decision,
                        bundle.frames["15m"].candles,
                        decision.estimated_fee_slippage_pct ?? 0.16
                    );
                    if (shadowEval) {
                        await admin
                            .from("orion_shadow_evaluations")
                            .upsert({
                                ...shadowEval,
                                user_id: decision.user_id
                            }, { onConflict: "signal_id", ignoreDuplicates: true });
                    }
                }
            }

            return jsonResponse({ decision }, 200);
        }

        // 3. Real deterministic historical backtest (no fabricated stats)
        if (action === "run_backtest") {
            const exchangeRaw = String(body.exchange ?? "BINANCE").toUpperCase();
            const exchange: OrionExchange = exchangeRaw === "BYBIT" ? "BYBIT" : "BINANCE";
            const symbol = String(body.symbol ?? "BTCUSDT").trim().toUpperCase();
            if (!/^[A-Z0-9]{4,24}$/.test(symbol) || !symbol.endsWith("USDT")) {
                return jsonResponse({ error: "Valid USDT perpetual symbol required" }, 400);
            }

            const bundle = await fetchOrionMtfBundle(exchange, symbol);
            const metrics = runOrionHistoricalBacktest({
                exchange,
                symbol,
                candles15m: bundle.frames["15m"].candles
            });

            if (metrics.startCandleTs > 0) {
                await admin.from("orion_backtest_runs").insert({
                    user_id: userId,
                    engine_version: ORION_ENGINE_VERSION,
                    exchange: metrics.exchange,
                    symbol: metrics.symbol,
                    start_candle_ts: metrics.startCandleTs,
                    end_candle_ts: metrics.endCandleTs,
                    total_trades: metrics.totalTrades,
                    win_rate_pct: metrics.winRatePct,
                    loss_rate_pct: metrics.lossRatePct,
                    net_profit_pct_after_costs: metrics.netProfitPctAfterCosts,
                    profit_factor: metrics.profitFactor,
                    max_drawdown_pct: metrics.maxDrawdownPct,
                    avg_net_rr: metrics.avgNetRr,
                    expectancy_r: metrics.expectancyR,
                    late_entry_count: metrics.lateEntryCount,
                    fee_pct_round_trip: metrics.feeRoundTripPct,
                    slippage_pct_round_trip: metrics.slippageRoundTripPct,
                    funding_cost_assumption_pct: metrics.fundingCostAssumptionPct,
                    metrics_json: {
                        grossProfitPct: metrics.grossProfitPct,
                        stopLossCount: metrics.stopLossCount,
                        signalCount: metrics.signalCount,
                        calibrationBuckets: metrics.calibrationBuckets,
                        lookaheadFreeVerified: metrics.lookaheadFreeVerified
                    }
                });
            }

            return jsonResponse({ metrics }, 200);
        }

        // 4. Isolated Shadow Scan batch (service_role only — zero ATLAS mutation)
        if (action === "shadow_scan") {
            if (!isServiceCall) {
                return jsonResponse({ error: "Forbidden: shadow_scan requires service_role" }, 403);
            }
            const exchangeRaw = String(body.exchange ?? "BINANCE").toUpperCase();
            const exchange: OrionExchange = exchangeRaw === "BYBIT" ? "BYBIT" : "BINANCE";
            const symbols = Array.isArray(body.symbols)
                ? body.symbols.map((s) => String(s).trim().toUpperCase()).filter((s) => /^[A-Z0-9]{4,24}$/.test(s) && s.endsWith("USDT")).slice(0, 8)
                : ["BTCUSDT", "ETHUSDT", "SOLUSDT"];

            const results = [];
            for (const sym of symbols) {
                const bundle = await fetchOrionMtfBundle(exchange, sym);
                const decision = evaluateOrionDecision({
                    bundle,
                    userId: null,
                    isShadowMode: true,
                    aiVisionBudgetRemaining: false
                });
                await admin.from("orion_signal_decisions").upsert({
                    signal_id: decision.signal_id,
                    user_id: null,
                    exchange: decision.exchange,
                    symbol: decision.symbol,
                    engine_id: decision.engine_id,
                    engine_version: decision.engine_version,
                    configuration_version: decision.configuration_version,
                    timeframe: decision.timeframe,
                    candle_timestamp: decision.candle_timestamp,
                    candle_closed: decision.candle_closed,
                    direction: decision.direction,
                    status: decision.status,
                    confidence_level: decision.confidence_level,
                    confidence_score: decision.confidence_score,
                    adaptive_threshold: decision.adaptive_threshold,
                    market_regime: decision.market_regime,
                    trend_lifecycle: decision.trend_lifecycle,
                    selected_strategy: decision.selected_strategy,
                    entry_timing_state: decision.entry_timing_state,
                    reversal_risk_level: decision.reversal_risk_level,
                    evidence_breakdown: decision.evidence_breakdown,
                    mtf_matrix: decision.mtf_matrix,
                    annotations_json: decision.annotations_json,
                    entry_price: decision.entry_price,
                    stop_loss: decision.stop_loss,
                    take_profit_levels: decision.take_profit_levels,
                    net_risk_reward: decision.net_risk_reward,
                    estimated_fee_slippage_pct: decision.estimated_fee_slippage_pct,
                    invalidation_reason: decision.invalidation_reason,
                    status_transition_reason: decision.status_transition_reason,
                    ai_vision_status: decision.ai_vision_status,
                    is_shadow_mode: true,
                    decision_timestamp: decision.decision_timestamp,
                    idempotency_key: decision.idempotency_key
                }, { onConflict: "idempotency_key", ignoreDuplicates: false });
                results.push({ symbol: sym, status: decision.status, direction: decision.direction, confidence: decision.confidence_score });
            }
            return jsonResponse({ mode: "SHADOW_ONLY", exchange, scanned: results }, 200);
        }

        return jsonResponse({ error: `Unknown action: ${action}` }, 400);
    } catch (err) {
        logger.error("handler", "ORION_ENGINE_ERROR", sanitizeLogMessage(err));
        return jsonResponse({ error: sanitizeLogMessage(err) }, 500);
    }
});
