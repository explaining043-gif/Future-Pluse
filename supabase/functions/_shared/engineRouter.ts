/**
 * FuturePlus — Shared Cloud Engine Router (ATLAS & ORION).
 *
 * Single authoritative routing layer used by:
 *   - scanner-dispatcher (Active-Engine-Driven Cloud Scanning)
 *   - scanner-worker (isolated execution + stale-worker rejection)
 *   - priceWatcher (ATLAS zone watcher gating)
 *   - institutional-ai-analyst (per-user engine routing)
 *   - orion-engine (production decision publishing when explicitly approved)
 *   - fcm-notifier (per-user notification engine isolation)
 *
 * Preservation & Safety Rules:
 *   - Wraps existing ATLAS (`mtfEngine.ts`) untouched.
 *   - Wraps existing ORION (`orionTradingEngine.ts`) untouched.
 *   - Never substitutes an ATLAS result and labels it ORION.
 *   - Never lets ORION Shadow Mode publish to `trading_signals` or `notification_outbox`.
 *   - Rejects stale jobs whose engine_id / selection_revision no longer matches.
 */

import type { Candle } from "./indicators.ts";
import {
    evaluateCloudSymbolWithCache,
    type CloudAnalysisResult,
    type HtfEvaluationSource
} from "./mtfEngine.ts";
import {
    ORION_CONFIG_VERSION,
    ORION_ENGINE_ID,
    ORION_ENGINE_VERSION,
    type OrionDecisionRecord,
    type OrionExchange,
    type OrionMtfBundle
} from "./orion/orionTypes.ts";
import {
    evaluateOrionDecision,
    normalizeOrionCandleSet
} from "./orion/orionTradingEngine.ts";
import type { HistoricalIntelligenceReport } from "./historicalIntelligenceModels.ts";

export type EngineId = "ATLAS" | "ORION";

export type EngineActivationStatus =
    | "SWITCH_PENDING"
    | "SYNC_PENDING"
    | "ACTIVE"
    | "SWITCH_FAILED"
    | "VERSION_MISMATCH";

export const ATLAS_ENGINE_ID: EngineId = "ATLAS";
export const ATLAS_ENGINE_VERSION = "v4-adaptive-persistence";
export const ATLAS_CONFIG_VERSION = "atlas-cfg-1.0.0";

export interface EngineSelectionRecord {
    user_id: string | null;
    active_engine_id: EngineId;
    engine_version: string;
    configuration_version: string;
    selection_revision: number;
    activation_status: EngineActivationStatus;
    activation_timestamp: string | null;
    updated_at: string | null;
    orion_shadow_mode_enabled: boolean;
    orion_production_approved: boolean;
    live_auto_trading_enabled: false;
}

export interface EngineJobDescriptor {
    engine_id: EngineId;
    engine_version: string;
    configuration_version: string;
    selection_revision: number;
}

export interface ActiveEngineGroups {
    activeEngines: EngineId[];
    engineJobs: EngineJobDescriptor[];
    hasAtlasUsers: boolean;
    hasOrionUsers: boolean;
    atlasCount: number;
    orionCount: number;
    minOrionRevision: number;
    maxOrionRevision: number;
    degradedReason: string | null;
}

export interface FreshnessValidationResult {
    fresh: boolean;
    reason: string | null;
}

export interface OrionSignalPublishEligibility {
    eligible: boolean;
    reason: string | null;
}

export interface AtlasRouterInput {
    symbol: string;
    candles15m: Candle[];
    htfSources: Partial<Record<"1h" | "4h" | "1d", HtfEvaluationSource>>;
    fundingRate: number | null;
    nowMs: number;
    exchange?: "BINANCE_FUTURES" | "BYBIT_LINEAR";
    cachedHistoricalReport?: HistoricalIntelligenceReport | null;
}

export interface AtlasRouterOutput {
    engine_id: "ATLAS";
    engine_version: string;
    configuration_version: string;
    analysis: CloudAnalysisResult;
}

export function normalizeEngineId(raw: unknown): EngineId {
    return String(raw ?? "").trim().toUpperCase() === "ORION" ? "ORION" : "ATLAS";
}

export function defaultVersionForEngine(engineId: EngineId): {
    engineVersion: string;
    configVersion: string;
} {
    if (engineId === "ORION") {
        return {
            engineVersion: ORION_ENGINE_VERSION,
            configVersion: ORION_CONFIG_VERSION
        };
    }
    return {
        engineVersion: ATLAS_ENGINE_VERSION,
        configVersion: ATLAS_CONFIG_VERSION
    };
}

export function defaultEngineSelection(userId: string | null = null): EngineSelectionRecord {
    return {
        user_id: userId,
        active_engine_id: "ATLAS",
        engine_version: ATLAS_ENGINE_VERSION,
        configuration_version: ATLAS_CONFIG_VERSION,
        selection_revision: 1,
        activation_status: "ACTIVE",
        activation_timestamp: null,
        updated_at: null,
        orion_shadow_mode_enabled: true,
        orion_production_approved: false,
        live_auto_trading_enabled: false
    };
}

export function mapPreferenceRowToSelection(
    row: Record<string, any> | null | undefined,
    fallbackUserId: string | null = null
): EngineSelectionRecord {
    if (!row) return defaultEngineSelection(fallbackUserId);
    const engineId = normalizeEngineId(row.active_engine_id ?? row.active_engine);
    const orionApproved = Boolean(row.orion_production_approved);
    const defaults = defaultVersionForEngine(engineId);
    const statusRaw = String(row.activation_status ?? "ACTIVE").toUpperCase();
    const activationStatus: EngineActivationStatus =
        statusRaw === "SWITCH_PENDING" ||
        statusRaw === "SYNC_PENDING" ||
        statusRaw === "ACTIVE" ||
        statusRaw === "SWITCH_FAILED" ||
        statusRaw === "VERSION_MISMATCH"
            ? statusRaw
            : "ACTIVE";

    // Safety guard: never treat ORION as active production unless explicitly approved
    const effectiveEngine: EngineId = engineId === "ORION" && orionApproved ? "ORION" : "ATLAS";
    const effectiveDefaults = defaultVersionForEngine(effectiveEngine);

    return {
        user_id: typeof row.user_id === "string" ? row.user_id : fallbackUserId,
        active_engine_id: effectiveEngine,
        engine_version:
            effectiveEngine === engineId && typeof row.engine_version === "string" && row.engine_version.trim()
                ? row.engine_version.trim()
                : effectiveDefaults.engineVersion,
        configuration_version:
            typeof row.engine_config_version === "string" && row.engine_config_version.trim()
                ? row.engine_config_version.trim()
                : defaults.configVersion,
        selection_revision: Math.max(1, Number(row.selection_revision ?? 1) || 1),
        activation_status: activationStatus,
        activation_timestamp: typeof row.activation_timestamp === "string" ? row.activation_timestamp : null,
        updated_at: typeof row.updated_at === "string" ? row.updated_at : null,
        orion_shadow_mode_enabled: typeof row.orion_shadow_mode_enabled === "boolean"
            ? row.orion_shadow_mode_enabled
            : true,
        orion_production_approved: orionApproved,
        live_auto_trading_enabled: false
    };
}

/**
 * Resolves a single user's verified engine selection from Supabase.
 * Falls back strictly to ATLAS (never silently activates ORION).
 */
export async function resolveUserEngineSelection(
    supabase: any,
    userId: string | null | undefined
): Promise<EngineSelectionRecord> {
    if (!userId || !supabase) {
        return defaultEngineSelection(userId ?? null);
    }
    try {
        const { data, error } = await supabase
            .from("user_engine_preferences")
            .select("*")
            .eq("user_id", userId)
            .maybeSingle();
        if (error || !data) {
            return defaultEngineSelection(userId);
        }
        return mapPreferenceRowToSelection(data, userId);
    } catch {
        return defaultEngineSelection(userId);
    }
}

/**
 * Active-Engine-Driven Cloud Scanning resolver.
 * Determines ONLY the engines actually selected by active production users.
 * Avoids running ORION compute when nobody has approved/selected ORION,
 * and avoids running ATLAS compute when all active users have switched to ORION.
 */
export async function resolveActiveEngineGroups(supabase: any): Promise<ActiveEngineGroups> {
    const defaultAtlasJob: EngineJobDescriptor = {
        engine_id: "ATLAS",
        engine_version: ATLAS_ENGINE_VERSION,
        configuration_version: ATLAS_CONFIG_VERSION,
        selection_revision: 1
    };

    try {
        let [prefsRes, tokensRes] = await Promise.all([
            supabase
                .from("user_engine_preferences")
                .select("user_id, active_engine, engine_version, engine_config_version, selection_revision, orion_production_approved"),
            supabase
                .from("fcm_device_tokens")
                .select("user_id, notifications_enabled")
                .eq("notifications_enabled", true)
        ]);

        // Backwards compatibility if migration 20261229000000 columns are missing on remote DB
        if (prefsRes.error && /column .* does not exist/i.test(prefsRes.error.message)) {
            prefsRes = await supabase
                .from("user_engine_preferences")
                .select("user_id, active_engine, orion_production_approved");
        }

        if (prefsRes.error) {
            return {
                activeEngines: ["ATLAS"],
                engineJobs: [defaultAtlasJob],
                hasAtlasUsers: true,
                hasOrionUsers: false,
                atlasCount: 1,
                orionCount: 0,
                minOrionRevision: 0,
                maxOrionRevision: 0,
                degradedReason: `user_engine_preferences unavailable: ${prefsRes.error.message}`
            };
        }

        const prefRows: any[] = Array.isArray(prefsRes.data) ? prefsRes.data : [];
        const prefByUser = new Map<string, any>();
        let atlasCount = 0;
        let orionCount = 0;
        let minOrionRev = Number.POSITIVE_INFINITY;
        let maxOrionRev = 0;
        let maxAtlasRev = 1;
        let orionCfg = ORION_CONFIG_VERSION;
        let orionVer = ORION_ENGINE_VERSION;

        for (const r of prefRows) {
            if (r?.user_id) prefByUser.set(String(r.user_id), r);
            const isOrionProd = String(r?.active_engine ?? "").toUpperCase() === "ORION" &&
                r?.orion_production_approved === true;
            const rev = Math.max(1, Number(r?.selection_revision ?? 1) || 1);
            if (isOrionProd) {
                orionCount++;
                if (rev < minOrionRev) minOrionRev = rev;
                if (rev > maxOrionRev) maxOrionRev = rev;
                if (typeof r.engine_config_version === "string" && r.engine_config_version.trim()) {
                    orionCfg = r.engine_config_version.trim();
                }
                if (typeof r.engine_version === "string" && r.engine_version.trim()) {
                    orionVer = r.engine_version.trim();
                }
            } else {
                atlasCount++;
                if (rev > maxAtlasRev) maxAtlasRev = rev;
            }
        }

        // Count linked/unlinked devices with no preference row as ATLAS (default engine)
        const tokenRows: any[] = Array.isArray(tokensRes?.data) ? tokensRes.data : [];
        for (const tok of tokenRows) {
            const uid = tok?.user_id ? String(tok.user_id) : null;
            if (!uid || !prefByUser.has(uid)) {
                atlasCount++;
            }
        }

        // If no preferences AND no active tokens exist yet, preserve legacy ATLAS default scanning
        if (atlasCount === 0 && orionCount === 0) {
            atlasCount = 1;
        }

        const activeEngines: EngineId[] = [];
        const engineJobs: EngineJobDescriptor[] = [];
        if (atlasCount > 0) {
            activeEngines.push("ATLAS");
            engineJobs.push({
                engine_id: "ATLAS",
                engine_version: ATLAS_ENGINE_VERSION,
                configuration_version: ATLAS_CONFIG_VERSION,
                selection_revision: maxAtlasRev
            });
        }
        if (orionCount > 0) {
            activeEngines.push("ORION");
            engineJobs.push({
                engine_id: "ORION",
                engine_version: orionVer,
                configuration_version: orionCfg,
                selection_revision: maxOrionRev
            });
        }

        return {
            activeEngines,
            engineJobs,
            hasAtlasUsers: atlasCount > 0,
            hasOrionUsers: orionCount > 0,
            atlasCount,
            orionCount,
            minOrionRevision: Number.isFinite(minOrionRev) ? minOrionRev : 0,
            maxOrionRevision: maxOrionRev,
            degradedReason: null
        };
    } catch (err: any) {
        return {
            activeEngines: ["ATLAS"],
            engineJobs: [defaultAtlasJob],
            hasAtlasUsers: true,
            hasOrionUsers: false,
            atlasCount: 1,
            orionCount: 0,
            minOrionRevision: 0,
            maxOrionRevision: 0,
            degradedReason: String(err?.message ?? err)
        };
    }
}

/**
 * Pure stale-worker guard. Rejects any in-flight scan job whose engine or revision
 * no longer matches the user's currently verified Cloud selection.
 */
export function validateJobSelectionFreshness(
    job: EngineJobDescriptor,
    currentSelection: EngineSelectionRecord
): FreshnessValidationResult {
    if (job.engine_id !== currentSelection.active_engine_id) {
        return {
            fresh: false,
            reason: `Stale engine job rejected: job=${job.engine_id}, current=${currentSelection.active_engine_id}`
        };
    }
    if (job.selection_revision < currentSelection.selection_revision) {
        return {
            fresh: false,
            reason: `Stale revision rejected: jobRev=${job.selection_revision}, currentRev=${currentSelection.selection_revision}`
        };
    }
    if (job.engine_id === "ORION" && !currentSelection.orion_production_approved) {
        return {
            fresh: false,
            reason: "ORION production publish blocked: explicit user approval missing"
        };
    }
    return { fresh: true, reason: null };
}

/**
 * Pure notification recipient filter ensuring strict per-user engine isolation.
 */
export function filterOutboxRecipientByEngine(
    signalEngineIdRaw: unknown,
    userSelection: EngineSelectionRecord
): { allowed: boolean; reason: string | null } {
    const signalEngine = normalizeEngineId(signalEngineIdRaw);
    if (signalEngine === "ATLAS") {
        if (userSelection.active_engine_id !== "ATLAS") {
            return {
                allowed: false,
                reason: `Suppressed ATLAS alert: user active engine is ${userSelection.active_engine_id}`
            };
        }
        return { allowed: true, reason: null };
    }

    // ORION signal
    if (userSelection.active_engine_id !== "ORION" || !userSelection.orion_production_approved) {
        return {
            allowed: false,
            reason: `Suppressed ORION alert: user active engine is ${userSelection.active_engine_id} (approved=${userSelection.orion_production_approved})`
        };
    }
    return { allowed: true, reason: null };
}

/**
 * Thin non-invasive wrapper around the EXISTING ATLAS production engine.
 * Zero changes to ATLAS decision logic, adaptive trend intelligence, or risk rules.
 */
export function runAtlasEngineEvaluation(input: AtlasRouterInput): AtlasRouterOutput {
    const analysis = evaluateCloudSymbolWithCache(
        input.symbol,
        input.candles15m,
        input.htfSources,
        input.fundingRate,
        input.nowMs,
        false,
        null,
        input.exchange ?? "BINANCE_FUTURES",
        null,
        null,
        input.cachedHistoricalReport ?? null
    );
    return {
        engine_id: "ATLAS",
        engine_version: ATLAS_ENGINE_VERSION,
        configuration_version: ATLAS_CONFIG_VERSION,
        analysis
    };
}

/**
 * Builds an ORION multi-timeframe bundle directly from already-fetched Binance perpetual
 * candles so active dual-engine scanning shares raw market data safely without mixing
 * ATLAS and ORION decisions.
 */
export function buildSharedOrionBundleFromBinanceCandles(params: {
    symbol: string;
    candles15m: Candle[];
    candles1h: Candle[];
    candles4h: Candle[];
    candles1d: Candle[];
    fundingRate: number | null;
    nowMs: number;
    exchange?: OrionExchange;
    quoteVolume24h?: number | null;
    spreadBps?: number | null;
    liquidityRank?: number | null;
    /** When true (default for cloud scanning), drops trailing unclosed candles so ORION evaluates the latest verified closed bar. */
    closedCandlesOnly?: boolean;
}): OrionMtfBundle | null {
    if (!params.candles15m.length || !params.candles1h.length || !params.candles4h.length || !params.candles1d.length) {
        return null;
    }
    const exchange: OrionExchange = params.exchange ?? "BINANCE";
    const closedOnly = params.closedCandlesOnly ?? true;
    const stripForming = (candles: Candle[], durationMs: number): Candle[] => {
        if (!closedOnly || candles.length <= 1) return candles;
        const closed = candles.filter((c) => {
            const closeTime = c.closeTime > c.openTime ? c.closeTime : c.openTime + durationMs - 1;
            return params.nowMs >= closeTime;
        });
        return closed.length > 0 ? closed : candles;
    };

    const c15m = stripForming(params.candles15m, 15 * 60 * 1000);
    const c1h = stripForming(params.candles1h, 60 * 60 * 1000);
    const c4h = stripForming(params.candles4h, 4 * 60 * 60 * 1000);
    const c1d = stripForming(params.candles1d, 24 * 60 * 60 * 1000);

    const lastPrice = params.candles15m[params.candles15m.length - 1]?.close ?? c15m[c15m.length - 1]?.close ?? 0;
    if (!Number.isFinite(lastPrice) || lastPrice <= 0) return null;

    const precision = lastPrice >= 100 ? 2 : lastPrice >= 10 ? 3 : lastPrice >= 1 ? 4 : 5;
    const tickSize = Math.pow(10, -precision);

    return {
        exchange,
        symbol: params.symbol,
        spec: {
            exchange,
            symbol: params.symbol,
            isPerpetual: true,
            contractType: "USDT_PERPETUAL",
            pricePrecision: precision,
            tickSize,
            fundingRate8h: params.fundingRate ?? 0.0001,
            makerFeePct: exchange === "BYBIT" ? 0.02 : 0.02,
            takerFeePct: exchange === "BYBIT" ? 0.055 : 0.05,
            defaultSlippagePct: 0.03,
            quoteVolume24h: params.quoteVolume24h ?? null,
            spreadBps: params.spreadBps ?? null,
            liquidityRank: params.liquidityRank ?? null
        },
        frames: {
            "1D": normalizeOrionCandleSet({
                exchange,
                symbol: params.symbol,
                timeframe: "1D",
                rawCandles: c1d,
                sourceIsPerpetual: true,
                nowMs: params.nowMs
            }),
            "4H": normalizeOrionCandleSet({
                exchange,
                symbol: params.symbol,
                timeframe: "4H",
                rawCandles: c4h,
                sourceIsPerpetual: true,
                nowMs: params.nowMs
            }),
            "1H": normalizeOrionCandleSet({
                exchange,
                symbol: params.symbol,
                timeframe: "1H",
                rawCandles: c1h,
                sourceIsPerpetual: true,
                nowMs: params.nowMs
            }),
            "15m": normalizeOrionCandleSet({
                exchange,
                symbol: params.symbol,
                timeframe: "15m",
                rawCandles: c15m,
                sourceIsPerpetual: true,
                nowMs: params.nowMs
            })
        },
        currentPrice: lastPrice,
        dataTimestampMs: params.nowMs
    };
}

/**
 * Thin wrapper around the EXISTING real ORION engine.
 * Never substitutes ATLAS results or fabricates signals.
 */
export function runOrionEngineEvaluation(params: {
    bundle: OrionMtfBundle;
    userId: string | null;
    isShadowMode: boolean;
    previousStatus?: string | null;
}): OrionDecisionRecord {
    return evaluateOrionDecision({
        bundle: params.bundle,
        userId: params.userId,
        isShadowMode: params.isShadowMode,
        previousStatus: params.previousStatus ?? null,
        aiVisionBudgetRemaining: false
    });
}

/**
 * Checks whether an ORION decision is allowed to publish into production `trading_signals`
 * and `notification_outbox`. Shadow Mode decisions are ALWAYS blocked.
 */
export function checkOrionProductionPublishEligibility(
    decision: OrionDecisionRecord | null | undefined
): OrionSignalPublishEligibility {
    if (!decision) {
        return { eligible: false, reason: "Missing ORION decision" };
    }
    if (decision.engine_id !== ORION_ENGINE_ID) {
        return { eligible: false, reason: `Engine mismatch: expected ORION, got ${decision.engine_id}` };
    }
    if (decision.is_shadow_mode) {
        return { eligible: false, reason: "Shadow Mode decision must NEVER publish to production trading_signals or notification_outbox" };
    }
    if (decision.status !== "CONFIRMED") {
        return { eligible: false, reason: `Only CONFIRMED ORION decisions publish (got ${decision.status})` };
    }
    if (decision.evidence_breakdown?.diagnostic?.passedAllGates === false) {
        return { eligible: false, reason: `ORION diagnostic quality gates failed: ${decision.evidence_breakdown.diagnostic.rejectionCodes.join(", ")}` };
    }
    if (decision.direction !== "LONG" && decision.direction !== "SHORT") {
        return { eligible: false, reason: `Non-directional ORION decision blocked (${decision.direction})` };
    }
    if (!decision.candle_closed) {
        return { eligible: false, reason: "15m candle-close rule: unclosed candle cannot publish" };
    }
    if (
        decision.entry_price === null || !Number.isFinite(decision.entry_price) || decision.entry_price <= 0 ||
        decision.stop_loss === null || !Number.isFinite(decision.stop_loss) || decision.stop_loss <= 0 ||
        !Array.isArray(decision.take_profit_levels) || decision.take_profit_levels.length === 0 ||
        !(Number(decision.take_profit_levels[0]) > 0)
    ) {
        return { eligible: false, reason: "Missing verified raw entry/SL/TP levels — refusing fabricated signal" };
    }
    return { eligible: true, reason: null };
}

/**
 * Maps a verified production ORION decision into a `trading_signals` row preserving exact
 * ORION engine identity, version, configuration_version, and selection_revision.
 */
export function mapOrionDecisionToTradingSignalRow(params: {
    decision: OrionDecisionRecord;
    selectionRevision: number;
    nowIso: string;
}): Record<string, unknown> {
    const { decision, selectionRevision, nowIso } = params;
    const canonicalDirection = decision.direction === "LONG" ? "CONFIRMED_LONG" : "CONFIRMED_SHORT";
    const entry = Number(decision.entry_price);
    const sl = Number(decision.stop_loss);
    const tp1 = Number(decision.take_profit_levels[0]);
    const tp2 = Number(decision.take_profit_levels[1] ?? tp1);
    const tp3 = Number(decision.take_profit_levels[2] ?? tp2);
    const score = Math.max(0, Math.min(100, Math.round(decision.confidence_score)));
    const quality = score >= 85 ? "ELITE" : score >= 72 ? "HIGH" : "STANDARD";
    const dedupeKey = `ORION_${decision.exchange}_${decision.symbol}_${decision.timeframe}_${canonicalDirection}_${decision.candle_timestamp}`;
    const headlines = Array.isArray((decision.evidence_breakdown as any)?.headlineSummary)
        ? (decision.evidence_breakdown as any).headlineSummary.slice(0, 3).join(" | ")
        : "";

    return {
        symbol: decision.symbol,
        direction: canonicalDirection,
        entry_timeframe: decision.timeframe,
        entry_price: entry,
        entry_zone_low: entry,
        entry_zone_high: entry,
        stop_loss: sl,
        tp1,
        tp2,
        tp3,
        net_rr_tp1: decision.net_risk_reward ?? null,
        net_rr_tp2: decision.net_risk_reward ?? null,
        confidence_score: score,
        signal_quality: quality,
        regime: decision.market_regime,
        engine_id: ORION_ENGINE_ID,
        engine_version: decision.engine_version,
        configuration_version: decision.configuration_version,
        selection_revision: Math.max(1, selectionRevision),
        signal_reason: headlines || decision.status_transition_reason,
        invalidation_condition: decision.invalidation_reason ?? `Close beyond ${sl}`,
        score_summary: `ORION ${decision.selected_strategy} • ${score}/${decision.adaptive_threshold} (${decision.confidence_level})`,
        timeframe_summary: {
            summary: `ORION 4-TF (${decision.timeframe}) • ${decision.trend_lifecycle}`,
            snapshots: decision.mtf_matrix,
            orion: {
                signalId: decision.signal_id,
                exchange: decision.exchange,
                selectedStrategy: decision.selected_strategy,
                entryTimingState: decision.entry_timing_state,
                reversalRiskLevel: decision.reversal_risk_level,
                aiVisionStatus: decision.ai_vision_status,
                probabilities: decision.evidence_breakdown?.probabilities ?? null,
                diagnostic: decision.evidence_breakdown?.diagnostic ?? null,
                annotations: decision.annotations_json
            }
        },
        ai_decision_status:
            decision.ai_vision_status === "VERIFIED" || decision.ai_vision_status === "CACHED"
                ? "AI APPROVED"
                : decision.ai_vision_status === "CONFLICT"
                    ? "REJECTED"
                    : "AI NOT REVIEWED",
        ai_final_decision:
            decision.ai_vision_status === "CONFLICT" ? "REJECT" : "TRADE",
        candle_confirmation_time_ms: decision.candle_timestamp,
        expires_at_ms: decision.candle_timestamp + 6 * 60 * 60 * 1000,
        lifecycle_status: "ACTIVE",
        setup_fingerprint: `ORION:${decision.exchange}:${decision.symbol}:${decision.timeframe}:${decision.candle_timestamp}`,
        last_monitored_at: nowIso,
        monitoring_status: "MONITORING_HEALTHY",
        dedupe_key: dedupeKey
    };
}
