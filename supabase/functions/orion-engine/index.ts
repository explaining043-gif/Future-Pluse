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
    runOrionHistoricalBacktest,
    summarizeOrionPerformanceDiagnostics
} from "../_shared/orion/orionTradingEngine.ts";
import {
    generateOrionAiBriefing,
    resolveOrionGeminiConfig,
    runOrionGeminiValidation
} from "../_shared/orion/orionGeminiAnalyst.ts";
import {
    aggregateOrionExchangeUniverses,
    fetchBinanceInstitutionalUniverse,
    fetchBybitInstitutionalUniverse
} from "../_shared/orion/orionMarketUniverse.ts";
import {
    ATLAS_CONFIG_VERSION,
    ATLAS_ENGINE_VERSION,
    checkOrionProductionPublishEligibility,
    mapOrionDecisionToTradingSignalRow,
    mapPreferenceRowToSelection,
    validateJobSelectionFreshness
} from "../_shared/engineRouter.ts";
import {
    TRITON_CONFIG_VERSION,
    TRITON_ENGINE_VERSION
} from "../_shared/triton/tritonTypes.ts";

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

            const selection = mapPreferenceRowToSelection(prefsRes.data, userId);
            const preferences = prefsRes.data
                ? {
                    ...prefsRes.data,
                    active_engine: selection.active_engine_id,
                    active_engine_id: selection.active_engine_id,
                    engine_version: selection.engine_version,
                    configuration_version: selection.configuration_version,
                    selection_revision: selection.selection_revision,
                    activation_status: selection.activation_status,
                    activation_timestamp: selection.activation_timestamp
                }
                : {
                    active_engine: "ATLAS",
                    active_engine_id: "ATLAS",
                    engine_version: ATLAS_ENGINE_VERSION,
                    configuration_version: ATLAS_CONFIG_VERSION,
                    orion_shadow_mode_enabled: true,
                    orion_production_approved: false,
                    orion_approved_at: null,
                    live_auto_trading_enabled: false,
                    engine_config_version: ATLAS_CONFIG_VERSION,
                    selection_revision: 1,
                    activation_status: "ACTIVE",
                    activation_timestamp: null
                };

            const geminiCfg = resolveOrionGeminiConfig();
            const performanceDiagnostics = summarizeOrionPerformanceDiagnostics(
                decisionsRes.data ?? [],
                shadowRes.data ?? []
            );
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
                performance_diagnostics: performanceDiagnostics,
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
            if (requestedEngine !== "ATLAS" && requestedEngine !== "ORION" && requestedEngine !== "TRITON") {
                return jsonResponse({ error: "active_engine must be ATLAS, ORION, or TRITON" }, 400);
            }

            const alreadyApproved = Boolean(existing?.orion_production_approved);
            const tritonAlreadyApproved = Boolean(existing?.triton_production_approved);
            const explicitApproval = body.explicit_user_approval === true;
            const nextApproved = requestedEngine === "ORION"
                ? (alreadyApproved || explicitApproval)
                : alreadyApproved;
            const nextTritonApproved = requestedEngine === "TRITON"
                ? (tritonAlreadyApproved || explicitApproval)
                : tritonAlreadyApproved;

            if (requestedEngine === "ORION" && !nextApproved) {
                return jsonResponse({
                    error: "Explicit user approval (explicit_user_approval: true) is required to switch active engine to ORION."
                }, 403);
            }
            if (requestedEngine === "TRITON" && !nextTritonApproved) {
                return jsonResponse({
                    error: "Explicit user approval (explicit_user_approval: true) is required to switch active engine to TRITON."
                }, 403);
            }

            const expectedRevision = typeof body.expected_revision === "number" && Number.isFinite(body.expected_revision)
                ? Math.floor(body.expected_revision)
                : null;
            const currentRevision = Number(existing?.selection_revision ?? 0);
            if (existing && expectedRevision !== null && currentRevision !== expectedRevision) {
                return jsonResponse({
                    error: `STALE_REVISION: expected revision ${expectedRevision}, current revision is ${currentRevision}. Please refresh and retry.`,
                    code: "STALE_REVISION",
                    current_revision: currentRevision,
                    preferences: mapPreferenceRowToSelection(existing, userId)
                }, 409);
            }

            const nextRevision = currentRevision + 1;
            const nowIso = new Date().toISOString();
            const nextVersion = requestedEngine === "ORION"
                ? ORION_ENGINE_VERSION
                : requestedEngine === "TRITON"
                    ? TRITON_ENGINE_VERSION
                    : ATLAS_ENGINE_VERSION;
            const nextConfigVersion = requestedEngine === "ORION"
                ? ORION_CONFIG_VERSION
                : requestedEngine === "TRITON"
                    ? TRITON_CONFIG_VERSION
                    : ATLAS_CONFIG_VERSION;

            const basePayload: Record<string, unknown> = {
                user_id: userId,
                active_engine: requestedEngine,
                orion_shadow_mode_enabled: nextShadow,
                orion_production_approved: nextApproved,
                orion_approved_at: requestedEngine === "ORION"
                    ? (existing?.orion_approved_at ?? nowIso)
                    : (existing?.orion_approved_at ?? null),
                live_auto_trading_enabled: false,
                engine_config_version: nextConfigVersion,
                selection_revision: nextRevision,
                updated_at: nowIso
            };

            const tritonPayload: Record<string, unknown> = {
                triton_production_approved: nextTritonApproved,
                triton_approved_at: requestedEngine === "TRITON"
                    ? (existing?.triton_approved_at ?? nowIso)
                    : (existing?.triton_approved_at ?? null)
            };

            let { data: saved, error: upsertErr } = await admin
                .from("user_engine_preferences")
                .upsert({
                    ...basePayload,
                    ...tritonPayload,
                    engine_version: nextVersion,
                    activation_status: "ACTIVE",
                    activation_timestamp: nowIso
                }, { onConflict: "user_id" })
                .select("*")
                .single();

            // Backwards compatibility if TRITON migration columns are missing on remote DB
            if (upsertErr && /column .* does not exist/i.test(upsertErr.message)) {
                const retry1 = await admin
                    .from("user_engine_preferences")
                    .upsert({
                        ...basePayload,
                        engine_version: nextVersion,
                        activation_status: "ACTIVE",
                        activation_timestamp: nowIso
                    }, { onConflict: "user_id" })
                    .select("*")
                    .single();
                saved = retry1.data;
                upsertErr = retry1.error;
            }
            if (upsertErr && /column .* does not exist/i.test(upsertErr.message)) {
                const retry2 = await admin
                    .from("user_engine_preferences")
                    .upsert(basePayload, { onConflict: "user_id" })
                    .select("*")
                    .single();
                saved = retry2.data;
                upsertErr = retry2.error;
            }

            if (upsertErr) {
                return jsonResponse({ error: sanitizeLogMessage(upsertErr.message) }, 500);
            }
            const normalized = mapPreferenceRowToSelection(saved, userId);
            return jsonResponse({
                preferences: {
                    ...saved,
                    active_engine: normalized.active_engine_id,
                    active_engine_id: normalized.active_engine_id,
                    engine_version: normalized.engine_version,
                    configuration_version: normalized.configuration_version,
                    selection_revision: normalized.selection_revision,
                    activation_status: normalized.activation_status,
                    activation_timestamp: normalized.activation_timestamp ?? nowIso
                }
            }, 200);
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

            // Always run in Shadow Mode unless caller explicitly targets production AND user approved ORION
            let isShadowMode = true;
            let userSelectionRevision = 1;
            let userPrefRow: Record<string, any> | null = null;
            if (userId) {
                const { data: pref } = await admin
                    .from("user_engine_preferences")
                    .select("*")
                    .eq("user_id", userId)
                    .maybeSingle();
                userPrefRow = pref ?? null;
                userSelectionRevision = Math.max(1, Number(pref?.selection_revision ?? 1) || 1);
                const allowProduction = body.force_shadow_mode !== true &&
                    pref?.active_engine === "ORION" &&
                    pref?.orion_production_approved === true;
                if (allowProduction) {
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
                    raw_conflict_detected: Boolean(cachedVision.raw_conflict_detected),
                    gemini_decision: null as "LONG" | "SHORT" | "WAIT" | "REJECT" | null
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

            // Selective server-side Gemini check ONLY for non-rejected/non-data-pending setups
            const passedPreFilter =
                decision.status !== "DATA_PENDING" &&
                decision.status !== "REJECTED" &&
                decision.direction !== "NEUTRAL";

            if (geminiCfg.configured && !validCached && passedPreFilter) {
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
                            raw_conflict_detected: gemObs.raw_conflict_detected,
                            gemini_decision: gemObs.gemini_decision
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
                    selection_revision: userSelectionRevision,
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

                const diag = decision.evidence_breakdown.diagnostic;
                if (diag) {
                    try {
                        await admin.from("orion_candidate_diagnostics").upsert({
                            signal_id: decision.signal_id,
                            exchange: diag.exchange,
                            symbol: diag.symbol,
                            liquidity_rank: diag.liquidityRank,
                            quote_volume_24h: diag.quoteVolume24h,
                            spread_bps: diag.spreadBps,
                            trend_direction: diag.trendDirection,
                            lifecycle_stage: diag.lifecycleStage,
                            exhaustion_score: diag.exhaustionScore,
                            reversal_risk_level: diag.reversalRiskLevel,
                            entry_quality_score: diag.entryQualityScore,
                            remaining_move_atr: diag.remainingMoveAtr,
                            net_risk_reward: diag.netRiskReward,
                            passed_all_gates: diag.passedAllGates,
                            rejection_codes: diag.rejectionCodes,
                            diagnostic_summary: diag.summary,
                            candle_timestamp: decision.candle_timestamp,
                            created_at: decision.decision_timestamp
                        }, { onConflict: "signal_id", ignoreDuplicates: false });
                    } catch {
                        // Graceful if diagnostics table migration has not been applied remotely yet
                    }
                }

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
                } else if (!decision.is_shadow_mode && userId) {
                    // Production ORION publish gate: re-verify freshness before writing to trading_signals
                    const publishCheck = checkOrionProductionPublishEligibility(decision);
                    if (publishCheck.eligible) {
                        const { data: latestPref } = await admin
                            .from("user_engine_preferences")
                            .select("*")
                            .eq("user_id", userId)
                            .maybeSingle();
                        const currentSelection = mapPreferenceRowToSelection(latestPref ?? userPrefRow, userId);
                        const freshness = validateJobSelectionFreshness({
                            engine_id: ORION_ENGINE_ID,
                            engine_version: decision.engine_version,
                            configuration_version: decision.configuration_version,
                            selection_revision: userSelectionRevision
                        }, currentSelection);

                        if (freshness.fresh) {
                            const row = mapOrionDecisionToTradingSignalRow({
                                decision,
                                selectionRevision: currentSelection.selection_revision,
                                nowIso: new Date().toISOString()
                            });
                            const { data: insertedRows, error: pubErr } = await admin
                                .from("trading_signals")
                                .upsert(row, { onConflict: "dedupe_key", ignoreDuplicates: true })
                                .select("signal_id");
                            if (!pubErr && Array.isArray(insertedRows) && insertedRows.length > 0) {
                                const sigIds = insertedRows.map((r: any) => r.signal_id).filter(Boolean);
                                if (sigIds.length > 0) {
                                    await admin.rpc("enqueue_signal_outbox_events", { p_signal_ids: sigIds });
                                }
                            } else if (pubErr) {
                                logger.warn("analyze", "ORION_PROD_PUBLISH_WARN", sanitizeLogMessage(pubErr.message));
                            }
                        } else {
                            logger.warn("analyze", "ORION_STALE_PUBLISH_REJECTED", freshness.reason ?? "Stale ORION decision");
                        }
                    }
                }
            }

            return jsonResponse({
                decision: {
                    ...decision,
                    selection_revision: userSelectionRevision
                },
                gemini_ai_configured: geminiCfg.configured
            }, 200);
        }

        // 2b. Dedicated ORION Server-Side Gemini AI Briefing (works for ALL setups incl. NEUTRAL/WAIT; zero App Check needed)
        if (action === "ai_briefing") {
            const exchangeRaw = String(body.exchange ?? "BINANCE").toUpperCase();
            const exchange: OrionExchange = exchangeRaw === "BYBIT" ? "BYBIT" : "BINANCE";
            const symbol = String(body.symbol ?? "BTCUSDT").trim().toUpperCase();
            if (!/^[A-Z0-9]{4,24}$/.test(symbol) || !symbol.endsWith("USDT")) {
                return jsonResponse({ error: "Valid USDT perpetual symbol required" }, 400);
            }

            const bundle = await fetchOrionMtfBundle(exchange, symbol);
            const decision = evaluateOrionDecision({
                bundle,
                userId,
                isShadowMode: true,
                aiVisionBudgetRemaining: false
            });
            const geminiCfg = resolveOrionGeminiConfig();
            const briefing = await generateOrionAiBriefing({ decision });

            return jsonResponse({
                engine_id: ORION_ENGINE_ID,
                engine_version: ORION_ENGINE_VERSION,
                gemini_ai_configured: geminiCfg.configured,
                gemini_key_source: geminiCfg.keySource,
                gemini_model: geminiCfg.model,
                decision,
                briefing
            }, 200);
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
                candles15m: bundle.frames["15m"].candles,
                candles1h: bundle.frames["1H"].candles,
                candles4h: bundle.frames["4H"].candles,
                candles1d: bundle.frames["1D"].candles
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
                        lookaheadFreeVerified: metrics.lookaheadFreeVerified,
                        avgMaePct: metrics.avgMaePct,
                        avgMfePct: metrics.avgMfePct,
                        slHitRatePct: metrics.slHitRatePct,
                        tp1HitRatePct: metrics.tp1HitRatePct,
                        tp2HitRatePct: metrics.tp2HitRatePct,
                        tp3HitRatePct: metrics.tp3HitRatePct,
                        lateEntryFreqPct: metrics.lateEntryFreqPct,
                        exhaustionRejectionsCount: metrics.exhaustionRejectionsCount,
                        exhaustionRejectionAccuracyPct: metrics.exhaustionRejectionAccuracyPct,
                        reversalSignalsCount: metrics.reversalSignalsCount,
                        reversalAccuracyPct: metrics.reversalAccuracyPct,
                        missedOpportunityRatePct: metrics.missedOpportunityRatePct,
                        pullbackEntryPerformance: metrics.pullbackEntryPerformance,
                        performanceByRegime: metrics.performanceByRegime,
                        directionBreakdown: metrics.directionBreakdown,
                        splitMetrics: metrics.splitMetrics,
                        baselineComparison: metrics.baselineComparison
                    }
                });
            }

            return jsonResponse({ metrics }, 200);
        }

        // 3b. Exchange-isolated Top 30-50 Liquidity Universe inspection
        if (action === "universe") {
            const topN = typeof body.top_n === "number" ? Math.max(5, Math.min(50, Math.round(body.top_n))) : 30;
            const exchangeParam = String(body.exchange ?? "BOTH").toUpperCase();
            if (exchangeParam === "BINANCE") {
                const binance = await fetchBinanceInstitutionalUniverse({ topN });
                return jsonResponse({ exchange: "BINANCE", universe: binance }, 200);
            }
            if (exchangeParam === "BYBIT") {
                const bybit = await fetchBybitInstitutionalUniverse({ topN });
                return jsonResponse({ exchange: "BYBIT", universe: bybit }, 200);
            }
            const [binance, bybit] = await Promise.all([
                fetchBinanceInstitutionalUniverse({ topN }),
                fetchBybitInstitutionalUniverse({ topN })
            ]);
            return jsonResponse(aggregateOrionExchangeUniverses(binance, bybit), 200);
        }

        // 4. Isolated Shadow Scan batch (service_role only — selects Top 30-50 Liquid pairs per exchange or combined; zero ATLAS mutation)
        if (action === "shadow_scan") {
            if (!isServiceCall) {
                return jsonResponse({ error: "Forbidden: shadow_scan requires service_role" }, 403);
            }
            const exchangeRaw = String(body.exchange ?? "BINANCE").toUpperCase();
            const customSymbols: string[] = Array.isArray(body.symbols)
                ? body.symbols.map((s) => String(s).trim().toUpperCase()).filter((s) => /^[A-Z0-9]{4,24}$/.test(s) && s.endsWith("USDT")).slice(0, 15)
                : [];

            const scanTargets: Array<{ exchange: OrionExchange; symbol: string }> = [];
            if (customSymbols.length > 0) {
                const ex: OrionExchange = exchangeRaw === "BYBIT" ? "BYBIT" : "BINANCE";
                for (const sym of customSymbols) scanTargets.push({ exchange: ex, symbol: sym });
            } else if (exchangeRaw === "BOTH") {
                const [binU, bybU] = await Promise.all([
                    fetchBinanceInstitutionalUniverse({ topN: 30 }),
                    fetchBybitInstitutionalUniverse({ topN: 30 })
                ]);
                const agg = aggregateOrionExchangeUniverses(binU, bybU);
                for (const item of agg.combinedDailyUniverse.slice(0, 12)) {
                    scanTargets.push({ exchange: item.primaryExchange, symbol: item.symbol });
                }
            } else {
                const ex: OrionExchange = exchangeRaw === "BYBIT" ? "BYBIT" : "BINANCE";
                const univ = ex === "BINANCE"
                    ? await fetchBinanceInstitutionalUniverse({ topN: 30 })
                    : await fetchBybitInstitutionalUniverse({ topN: 30 });
                for (const c of univ.candidates.slice(0, 10)) {
                    scanTargets.push({ exchange: ex, symbol: c.symbol });
                }
            }

            if (scanTargets.length === 0) {
                const ex: OrionExchange = exchangeRaw === "BYBIT" ? "BYBIT" : "BINANCE";
                for (const sym of ["BTCUSDT", "ETHUSDT", "SOLUSDT"]) scanTargets.push({ exchange: ex, symbol: sym });
            }

            const results = [];
            for (const target of scanTargets) {
                const bundle = await fetchOrionMtfBundle(target.exchange, target.symbol);
                const sym = target.symbol;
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

                const diag = decision.evidence_breakdown.diagnostic;
                if (diag) {
                    try {
                        await admin.from("orion_candidate_diagnostics").upsert({
                            signal_id: decision.signal_id,
                            exchange: diag.exchange,
                            symbol: diag.symbol,
                            liquidity_rank: diag.liquidityRank,
                            quote_volume_24h: diag.quoteVolume24h,
                            spread_bps: diag.spreadBps,
                            trend_direction: diag.trendDirection,
                            lifecycle_stage: diag.lifecycleStage,
                            exhaustion_score: diag.exhaustionScore,
                            reversal_risk_level: diag.reversalRiskLevel,
                            entry_quality_score: diag.entryQualityScore,
                            remaining_move_atr: diag.remainingMoveAtr,
                            net_risk_reward: diag.netRiskReward,
                            passed_all_gates: diag.passedAllGates,
                            rejection_codes: diag.rejectionCodes,
                            diagnostic_summary: diag.summary,
                            candle_timestamp: decision.candle_timestamp,
                            created_at: decision.decision_timestamp
                        }, { onConflict: "signal_id", ignoreDuplicates: false });
                    } catch {
                        // Graceful if diagnostics table migration has not been applied remotely yet
                    }
                }

                results.push({
                    exchange: target.exchange,
                    symbol: sym,
                    status: decision.status,
                    direction: decision.direction,
                    confidence: decision.confidence_score,
                    opportunityScore: decision.evidence_breakdown.opportunityScore?.totalScore ?? null,
                    lifecycle: decision.trend_lifecycle,
                    rejectionCodes: diag?.rejectionCodes ?? []
                });
            }
            return jsonResponse({ mode: "SHADOW_ONLY", exchange: exchangeRaw, scanned: results }, 200);
        }

        return jsonResponse({ error: `Unknown action: ${action}` }, 400);
    } catch (err) {
        logger.error("handler", "ORION_ENGINE_ERROR", sanitizeLogMessage(err));
        return jsonResponse({ error: sanitizeLogMessage(err) }, 500);
    }
});
