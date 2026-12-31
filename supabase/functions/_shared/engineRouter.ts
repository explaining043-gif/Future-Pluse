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
import {
    TRITON_ARCHIVE_STATUS,
    TRITON_CONFIG_VERSION,
    TRITON_ENGINE_ID,
    TRITON_ENGINE_VERSION,
    TRITON_SIGNAL_EXPIRY_MS,
    type TritonDecisionRecord,
    type TritonExchange
} from "./triton/tritonTypes.ts";
import { evaluateTritonDecision } from "./triton/tritonEngine.ts";
import {
    evaluateCloudSymbolWithCache as evaluateDec13CloudSymbolWithCache,
    type CloudAnalysisResult as TritonDec13CloudResult,
    type HtfEvaluationSource as TritonHtfSource
} from "./triton/tritonMtfEngine.ts";

export type EngineId = "ATLAS" | "ORION" | "TRITON";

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
    triton_shadow_mode_enabled: boolean;
    triton_production_approved: boolean;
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
    hasTritonUsers: boolean;
    atlasCount: number;
    orionCount: number;
    tritonCount: number;
    minOrionRevision: number;
    maxOrionRevision: number;
    minTritonRevision: number;
    maxTritonRevision: number;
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
    const upper = String(raw ?? "").trim().toUpperCase();
    if (upper === "ORION") return "ORION";
    if (upper === "TRITON") return "TRITON";
    return "ATLAS";
}

export function resolveCycleEngineVersionLabel(
    activeEngines: EngineId[],
    engineJobs: EngineJobDescriptor[]
): string {
    if (activeEngines.length > 1) {
        return `multi-${activeEngines.map((e) => e.toLowerCase()).join("-")}`;
    }
    const onlyEngine = activeEngines[0];
    return engineJobs.find((j) => j.engine_id === onlyEngine)?.engine_version
        ?? engineJobs[0]?.engine_version
        ?? "v2-parity";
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
    if (engineId === "TRITON") {
        return {
            engineVersion: TRITON_ENGINE_VERSION,
            configVersion: TRITON_CONFIG_VERSION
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
        triton_shadow_mode_enabled: true,
        triton_production_approved: false,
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
    const tritonApproved = Boolean(row.triton_production_approved);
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

    // Safety guard: never treat ORION or TRITON as active production unless explicitly approved
    const effectiveEngine: EngineId =
        engineId === "ORION" && orionApproved
            ? "ORION"
            : engineId === "TRITON" && tritonApproved
                ? "TRITON"
                : "ATLAS";
    const effectiveDefaults = defaultVersionForEngine(effectiveEngine);

    return {
        user_id: typeof row.user_id === "string" ? row.user_id : fallbackUserId,
        active_engine_id: effectiveEngine,
        engine_version:
            effectiveEngine === engineId && typeof row.engine_version === "string" && row.engine_version.trim()
                ? row.engine_version.trim()
                : effectiveDefaults.engineVersion,
        configuration_version:
            effectiveEngine === engineId && typeof row.engine_config_version === "string" && row.engine_config_version.trim()
                ? row.engine_config_version.trim()
                : effectiveDefaults.configVersion,
        selection_revision: Math.max(1, Number(row.selection_revision ?? 1) || 1),
        activation_status: activationStatus,
        activation_timestamp: typeof row.activation_timestamp === "string" ? row.activation_timestamp : null,
        updated_at: typeof row.updated_at === "string" ? row.updated_at : null,
        orion_shadow_mode_enabled: typeof row.orion_shadow_mode_enabled === "boolean"
            ? row.orion_shadow_mode_enabled
            : true,
        orion_production_approved: orionApproved,
        triton_shadow_mode_enabled: typeof row.triton_shadow_mode_enabled === "boolean"
            ? row.triton_shadow_mode_enabled
            : true,
        triton_production_approved: tritonApproved,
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
                .select("user_id, active_engine, engine_version, engine_config_version, selection_revision, orion_production_approved, triton_production_approved"),
            supabase
                .from("fcm_device_tokens")
                .select("user_id, notifications_enabled")
                .eq("notifications_enabled", true)
        ]);

        // Backwards compatibility if TRITON migration columns are missing on remote DB
        if (prefsRes.error && /column .* does not exist/i.test(prefsRes.error.message)) {
            prefsRes = await supabase
                .from("user_engine_preferences")
                .select("user_id, active_engine, engine_version, engine_config_version, selection_revision, orion_production_approved");
        }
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
                hasTritonUsers: false,
                atlasCount: 1,
                orionCount: 0,
                tritonCount: 0,
                minOrionRevision: 0,
                maxOrionRevision: 0,
                minTritonRevision: 0,
                maxTritonRevision: 0,
                degradedReason: `user_engine_preferences unavailable: ${prefsRes.error.message}`
            };
        }

        const prefRows: any[] = Array.isArray(prefsRes.data) ? prefsRes.data : [];
        const prefByUser = new Map<string, any>();
        let atlasCount = 0;
        let orionCount = 0;
        let tritonCount = 0;
        let minOrionRev = Number.POSITIVE_INFINITY;
        let maxOrionRev = 0;
        let minTritonRev = Number.POSITIVE_INFINITY;
        let maxTritonRev = 0;
        let maxAtlasRev = 1;
        let orionCfg = ORION_CONFIG_VERSION;
        let orionVer = ORION_ENGINE_VERSION;
        let tritonCfg = TRITON_CONFIG_VERSION;
        let tritonVer = TRITON_ENGINE_VERSION;

        for (const r of prefRows) {
            if (r?.user_id) prefByUser.set(String(r.user_id), r);
            const rawEngine = String(r?.active_engine ?? "").toUpperCase();
            const isOrionProd = rawEngine === "ORION" && r?.orion_production_approved === true;
            const isTritonProd = rawEngine === "TRITON" && r?.triton_production_approved === true;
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
            } else if (isTritonProd) {
                tritonCount++;
                if (rev < minTritonRev) minTritonRev = rev;
                if (rev > maxTritonRev) maxTritonRev = rev;
                if (typeof r.engine_config_version === "string" && r.engine_config_version.trim()) {
                    tritonCfg = r.engine_config_version.trim();
                }
                if (typeof r.engine_version === "string" && r.engine_version.trim()) {
                    tritonVer = r.engine_version.trim();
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
        if (atlasCount === 0 && orionCount === 0 && tritonCount === 0) {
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
        if (tritonCount > 0) {
            activeEngines.push("TRITON");
            engineJobs.push({
                engine_id: "TRITON",
                engine_version: tritonVer,
                configuration_version: tritonCfg,
                selection_revision: maxTritonRev
            });
        }

        return {
            activeEngines,
            engineJobs,
            hasAtlasUsers: atlasCount > 0,
            hasOrionUsers: orionCount > 0,
            hasTritonUsers: tritonCount > 0,
            atlasCount,
            orionCount,
            tritonCount,
            minOrionRevision: Number.isFinite(minOrionRev) ? minOrionRev : 0,
            maxOrionRevision: maxOrionRev,
            minTritonRevision: Number.isFinite(minTritonRev) ? minTritonRev : 0,
            maxTritonRevision: maxTritonRev,
            degradedReason: null
        };
    } catch (err: any) {
        return {
            activeEngines: ["ATLAS"],
            engineJobs: [defaultAtlasJob],
            hasAtlasUsers: true,
            hasOrionUsers: false,
            hasTritonUsers: false,
            atlasCount: 1,
            orionCount: 0,
            tritonCount: 0,
            minOrionRevision: 0,
            maxOrionRevision: 0,
            minTritonRevision: 0,
            maxTritonRevision: 0,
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
    if (job.engine_id === "TRITON" && !currentSelection.triton_production_approved) {
        return {
            fresh: false,
            reason: "TRITON production publish blocked: explicit user approval missing"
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

    if (signalEngine === "TRITON") {
        if (userSelection.active_engine_id !== "TRITON" || !userSelection.triton_production_approved) {
            return {
                allowed: false,
                reason: `Suppressed TRITON alert: user active engine is ${userSelection.active_engine_id} (approved=${userSelection.triton_production_approved})`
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

/**
 * Thin wrapper around the independent TRITON engine (classic baseline pending Dec 14 zip verification).
 * Never substitutes ATLAS or ORION results.
 */
export function runTritonEngineEvaluation(params: {
    symbol: string;
    timeframe?: string;
    exchange?: TritonExchange;
    candles: Candle[];
    fundingRate?: number | null;
    nowMs?: number;
    isShadowMode?: boolean;
    closedCandlesOnly?: boolean;
}): TritonDecisionRecord {
    return evaluateTritonDecision({
        symbol: params.symbol,
        timeframe: params.timeframe ?? "15m",
        exchange: params.exchange ?? "BINANCE",
        candles: params.candles,
        fundingRate: params.fundingRate ?? null,
        nowMs: params.nowMs ?? Date.now(),
        isShadowMode: params.isShadowMode ?? false,
        closedCandlesOnly: params.closedCandlesOnly ?? true
    });
}

export const TRITON_MIN_CONFIRMED_CONFIDENCE_EXCLUSIVE = 75;

/**
 * Checks whether a TRITON decision is allowed to publish into production `trading_signals`
 * and `notification_outbox`. Shadow Mode decisions and signals with confidence <= 75 are ALWAYS blocked.
 */
export function checkTritonProductionPublishEligibility(
    decision: TritonDecisionRecord | null | undefined
): OrionSignalPublishEligibility {
    if (!decision) {
        return { eligible: false, reason: "Missing TRITON decision" };
    }
    if (decision.engine_id !== TRITON_ENGINE_ID) {
        return { eligible: false, reason: `Engine mismatch: expected TRITON, got ${decision.engine_id}` };
    }
    if (decision.is_shadow_mode) {
        return { eligible: false, reason: "Shadow Mode TRITON decision must NEVER publish to production trading_signals or notification_outbox" };
    }
    if (decision.status !== "CONFIRMED") {
        return { eligible: false, reason: `Only CONFIRMED TRITON decisions publish (got ${decision.status})` };
    }
    if (!Number.isFinite(decision.confidence_score) || decision.confidence_score <= TRITON_MIN_CONFIRMED_CONFIDENCE_EXCLUSIVE) {
        return {
            eligible: false,
            reason: `TRITON confidence ${decision.confidence_score}% must be > ${TRITON_MIN_CONFIRMED_CONFIDENCE_EXCLUSIVE}% to confirm`
        };
    }
    if (decision.direction === "NEUTRAL") {
        return { eligible: false, reason: "Non-directional TRITON decision blocked (NEUTRAL)" };
    }
    if (!decision.candle_closed) {
        return { eligible: false, reason: "15m candle-close rule: unclosed TRITON candle cannot publish" };
    }
    if (
        decision.entry_price === null || !Number.isFinite(decision.entry_price) || decision.entry_price <= 0 ||
        decision.stop_loss === null || !Number.isFinite(decision.stop_loss) || decision.stop_loss <= 0 ||
        decision.tp1 === null || !Number.isFinite(decision.tp1) || decision.tp1 <= 0
    ) {
        return { eligible: false, reason: "Missing verified TRITON entry/SL/TP levels — refusing fabricated signal" };
    }
    return { eligible: true, reason: null };
}

/**
 * Checks whether a Dec. 13 4-TF TRITON MTF cloud analysis is eligible to publish as CONFIRMED.
 * Enforces allGatesPassed, directional decision, and confidence strictly > 75%.
 */
export function checkTritonMtfPublishEligibility(
    analysis: TritonDec13CloudResult | null | undefined
): OrionSignalPublishEligibility {
    if (!analysis) {
        return { eligible: false, reason: "Missing TRITON MTF analysis" };
    }
    if (!analysis.allGatesPassed || analysis.decision === "NO_TRADE") {
        return { eligible: false, reason: "TRITON MTF gates not passed or NO_TRADE" };
    }
    if (!Number.isFinite(analysis.confluenceScore) || analysis.confluenceScore <= TRITON_MIN_CONFIRMED_CONFIDENCE_EXCLUSIVE) {
        return {
            eligible: false,
            reason: `TRITON MTF confidence ${analysis.confluenceScore}% must be > ${TRITON_MIN_CONFIRMED_CONFIDENCE_EXCLUSIVE}% to confirm`
        };
    }
    return { eligible: true, reason: null };
}

/**
 * Maps a verified production TRITON decision into a `trading_signals` row preserving exact
 * TRITON engine identity, version, configuration_version, and selection_revision.
 */
export function mapTritonDecisionToTradingSignalRow(params: {
    decision: TritonDecisionRecord;
    selectionRevision: number;
    nowIso: string;
}): Record<string, unknown> {
    const { decision, selectionRevision, nowIso } = params;
    const isLong = decision.direction === "LONG" || decision.direction === "STRONG_LONG";
    const canonicalDirection = isLong ? "CONFIRMED_LONG" : "CONFIRMED_SHORT";
    const entry = Number(decision.entry_price);
    const sl = Number(decision.stop_loss);
    const tp1 = Number(decision.tp1);
    const tp2 = Number(decision.tp2 ?? tp1);
    const tp3 = Number(decision.tp3 ?? tp2);
    const score = Math.max(0, Math.min(100, Math.round(decision.confidence_score)));
    const quality = score >= 75 ? "HIGH" : score >= 55 ? "STANDARD" : "STANDARD";
    const dedupeKey = `TRITON_${decision.exchange}_${decision.symbol}_${decision.timeframe}_${canonicalDirection}_${decision.candle_timestamp}`;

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
        net_rr_tp1: decision.net_rr_tp1 ?? null,
        net_rr_tp2: decision.net_rr_tp2 ?? null,
        confidence_score: score,
        signal_quality: quality,
        regime: decision.market_regime,
        engine_id: TRITON_ENGINE_ID,
        engine_version: decision.engine_version,
        configuration_version: decision.configuration_version,
        selection_revision: Math.max(1, selectionRevision),
        signal_reason: decision.explanation,
        invalidation_condition: `Close beyond ${sl}`,
        score_summary: `TRITON ${decision.direction} • raw ${decision.raw_technical_score} • conf ${score}%`,
        timeframe_summary: {
            summary: `TRITON classic (${decision.timeframe}) • ${decision.market_regime}`,
            triton: {
                signalId: decision.signal_id,
                exchange: decision.exchange,
                rawTechnicalScore: decision.raw_technical_score,
                grossRrTp1: decision.gross_rr_tp1,
                sourceArchiveStatus: decision.source_archive_status,
                factors: decision.factors.slice(0, 6)
            }
        },
        ai_decision_status: "AI NOT REVIEWED",
        ai_final_decision: "TRADE",
        candle_confirmation_time_ms: decision.candle_timestamp,
        expires_at_ms: decision.candle_timestamp + 6 * 60 * 60 * 1000,
        lifecycle_status: "ACTIVE",
        setup_fingerprint: `TRITON:${decision.exchange}:${decision.symbol}:${decision.timeframe}:${decision.candle_timestamp}`,
        last_monitored_at: nowIso,
        monitoring_status: "MONITORING_HEALTHY",
        dedupe_key: dedupeKey
    };
}

/**
 * Exact Dec. 13 FuturePlus 4-TF Cloud Engine evaluation (pre-HistoricalIntelligence).
 * Runs inside TRITON without modifying ATLAS `mtfEngine.ts` or ORION `orionTradingEngine.ts`.
 */
export function runTritonDec13MtfEvaluation(params: {
    symbol: string;
    candles15m: Candle[];
    htfSources: Partial<Record<"1h" | "4h" | "1d", HtfEvaluationSource>>;
    fundingRate: number | null;
    nowMs: number;
    feedSource?: "BINANCE_FUTURES" | "BINANCE_VISION_MIRROR";
    openInterest?: number | null;
    previousReversalState?: any | null;
    optionalCandles5m?: Candle[] | null;
    btcContext?: { trendBias: string; regime: string; rsi14: number } | null;
}): TritonDec13CloudResult {
    const result = evaluateDec13CloudSymbolWithCache(
        params.symbol,
        params.candles15m,
        params.htfSources as Partial<Record<"1h" | "4h" | "1d", TritonHtfSource>>,
        params.fundingRate,
        params.nowMs,
        false,
        params.openInterest ?? null,
        params.feedSource ?? "BINANCE_FUTURES",
        params.previousReversalState ?? null,
        params.optionalCandles5m ?? null
    );
    if (params.btcContext && result.institutionalContext) {
        (result.institutionalContext as any).btcContext = params.btcContext;
    }
    return result;
}

/**
 * Builds Dec. 13 `elliott_wave_analyses` and `elliott_wave_events` upsert payloads for a TRITON
 * 4-TF analysis so Cloud TRITON persists full Elliott Wave telemetry alongside ATLAS.
 */
export function buildTritonElliottUpserts(
    analysis: TritonDec13CloudResult,
    nowIso: string
): { waveRow: Record<string, unknown> | null; waveEvents: Array<Record<string, unknown>> } {
    const primaryWave = analysis.elliottWave?.primaryCount ?? null;
    if (!analysis.elliottWave || !primaryWave) {
        return { waveRow: null, waveEvents: [] };
    }
    const revState = analysis.elliottWave.reversalSignal.state;
    if (analysis.decision === "NO_TRADE" && revState !== "CONFIRMED") {
        return { waveRow: null, waveEvents: [] };
    }
    const waveRow: Record<string, unknown> = {
        symbol: analysis.symbol,
        timeframe_code: analysis.timeframe,
        direction: primaryWave.direction,
        pattern_type: primaryWave.patternType,
        current_wave: primaryWave.currentWaveLabel,
        degree: primaryWave.degree,
        validity_state: analysis.elliottWave.validityState,
        wave_score: primaryWave.waveScore,
        invalidation_level: primaryWave.invalidationLevel,
        mtf_alignment: analysis.elliottWave.mtfAlignment.nestingSummary,
        reversal_state: revState,
        primary_count_json: {
            id: primaryWave.id,
            summary: primaryWave.summary,
            fib_extensions: primaryWave.fibExtensions.slice(0, 4),
            rule_checks: primaryWave.ruleChecks
        },
        alternatives_json: analysis.elliottWave.alternativeCounts.slice(0, 2).map((alt) => ({
            id: alt.id,
            pattern: alt.patternType,
            direction: alt.direction,
            current_wave: alt.currentWaveLabel,
            wave_score: alt.waveScore,
            invalidation_level: alt.invalidationLevel
        })),
        signal_impact_json: analysis.elliottWave.signalImpact,
        closed_candle_time_ms: Math.round(analysis.candleConfirmationTime),
        updated_at: nowIso
    };
    const waveEvents: Array<Record<string, unknown>> = [];
    if (revState === "CONFIRMED" || revState === "POTENTIAL") {
        waveEvents.push({
            symbol: analysis.symbol,
            timeframe_code: analysis.timeframe,
            event_type: revState === "CONFIRMED" ? "REVERSAL_CONFIRMED" : "REVERSAL_POTENTIAL",
            new_count_id: primaryWave.id,
            wave_label: primaryWave.currentWaveLabel,
            trigger_price: analysis.elliottWave.reversalSignal.confirmationTriggerPrice ?? analysis.entryPrice,
            reason: analysis.elliottWave.reversalSignal.reason,
            closed_candle_time_ms: Math.round(analysis.candleConfirmationTime)
        });
    }
    if (primaryWave.isAutoInvalidated || analysis.elliottWave.validityState === "INVALID") {
        waveEvents.push({
            symbol: analysis.symbol,
            timeframe_code: analysis.timeframe,
            event_type: "INVALIDATED",
            previous_count_id: primaryWave.id,
            wave_label: primaryWave.currentWaveLabel,
            trigger_price: primaryWave.invalidationLevel,
            reason: primaryWave.invalidationReason,
            closed_candle_time_ms: Math.round(analysis.candleConfirmationTime)
        });
    }
    return { waveRow, waveEvents };
}

/**
 * Maps a confirmed Dec. 13 TRITON 4-TF cloud analysis into a strictly isolated `trading_signals` row
 * preserving exact Dec. 13 1-hour expiry (`4 * 15 * 60 * 1000`), Elliott summaries, AI review status,
 * BTC macro context, and TRITON engine identity.
 */
export function mapTritonMtfResultToTradingSignalRow(params: {
    analysis: TritonDec13CloudResult;
    selectionRevision: number;
    nowIso: string;
    exchange?: TritonExchange;
    aiDisplayStatus?: string | null;
    aiFinalDecision?: string | null;
    elliottAiInsight?: Record<string, unknown> | null;
    btcContext?: { trendBias: string; regime: string; rsi14: number } | null;
}): Record<string, unknown> {
    const { analysis, selectionRevision, nowIso } = params;
    const exchange: TritonExchange = params.exchange ?? "BINANCE";
    const dedupeKey = `TRITON_MTF_${exchange}_${analysis.symbol}_${analysis.timeframe}_${analysis.decision}_${analysis.candleConfirmationTime}`;
    const effectiveBtcContext = params.btcContext ?? (analysis.institutionalContext as any)?.btcContext ?? null;
    return {
        symbol: analysis.symbol,
        direction: analysis.decision,
        entry_timeframe: analysis.timeframe,
        entry_price: analysis.entryPrice,
        entry_zone_low: analysis.entryZoneLow,
        entry_zone_high: analysis.entryZoneHigh,
        stop_loss: analysis.stopLoss,
        tp1: analysis.tp1,
        tp2: analysis.tp2,
        tp3: analysis.tp3,
        net_rr_tp1: analysis.netRrTp1,
        net_rr_tp2: analysis.netRrTp2,
        confidence_score: Math.max(0, Math.min(100, Math.round(analysis.confluenceScore))),
        signal_quality: analysis.signalQuality,
        regime: analysis.regime,
        engine_id: TRITON_ENGINE_ID,
        engine_version: TRITON_ENGINE_VERSION,
        configuration_version: TRITON_CONFIG_VERSION,
        selection_revision: Math.max(1, selectionRevision),
        signal_reason: analysis.signalReason,
        invalidation_condition: analysis.invalidationCondition,
        score_summary: `TRITON Dec.13 • ${analysis.scoreSummary}`,
        timeframe_summary: {
            summary: analysis.timeframeSummary,
            snapshots: analysis.tfSnapshots,
            adaptive: analysis.institutionalContext?.adaptiveIntelligence ?? null,
            triton: {
                exchange,
                mode: "DEC13_4TF_MTF",
                sourceArchiveStatus: TRITON_ARCHIVE_STATUS,
                btcContext: effectiveBtcContext
            }
        },
        elliott_wave_summary: analysis.elliottWaveSummary ?? null,
        elliott_ai_insight: params.elliottAiInsight ?? null,
        ai_decision_status: params.aiDisplayStatus ?? "AI NOT REVIEWED",
        ai_final_decision: params.aiFinalDecision ?? "TRADE",
        candle_confirmation_time_ms: Math.round(analysis.candleConfirmationTime),
        expires_at_ms: Math.round(analysis.candleConfirmationTime + TRITON_SIGNAL_EXPIRY_MS),
        lifecycle_status: "ACTIVE",
        setup_fingerprint: `TRITON_MTF:${exchange}:${analysis.symbol}:${analysis.timeframe}:${Math.round(analysis.candleConfirmationTime)}`,
        last_monitored_at: nowIso,
        monitoring_status: "MONITORING_HEALTHY",
        dedupe_key: dedupeKey
    };
}



