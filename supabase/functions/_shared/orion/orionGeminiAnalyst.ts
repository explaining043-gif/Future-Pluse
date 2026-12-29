/**
 * ORION Server-Side Gemini AI Analyst (Institutional Gatekeeper).
 * Security:
 *  - Reads ORION_GEMINI_API_KEY strictly from server-side environment secrets (never hardcoded, never in Android APK).
 *  - Falls back cleanly to GEMINI_API_KEY if ORION_GEMINI_API_KEY is unset.
 *  - Sends API key ONLY in the x-goog-api-key header (never in URL query strings).
 *  - Enforces pre-filter skipping for rejected/illiquid/exhausted candidates, strict timeout, quota/429 degradation, and bounded JSON validation.
 *  - Never overrides exact exchange OHLCV prices or hard RiskFirewall vetoes. Can veto CONFIRMED setups via WAIT/REJECT.
 */
import type { OrionDecisionRecord } from "./orionTypes.ts";

export interface OrionGeminiObservation {
    visual_status: "VERIFIED" | "UNCERTAIN" | "CONFLICT";
    gemini_decision: "LONG" | "SHORT" | "WAIT" | "REJECT";
    confidence_adjustment: number;
    raw_conflict_detected: boolean;
    visual_summary: string;
    model: string;
    invoked: boolean;
    skippedReason: string | null;
}

export function resolveOrionGeminiConfig(envGet: (k: string) => string | undefined = defaultEnvGet): {
    apiKey: string;
    model: string;
    configured: boolean;
    keySource: "ORION_GEMINI_API_KEY" | "GEMINI_API_KEY" | "NONE";
} {
    const orionKey = (envGet("ORION_GEMINI_API_KEY") ?? "").trim();
    const sharedKey = (envGet("GEMINI_API_KEY") ?? "").trim();
    const model = (envGet("ORION_GEMINI_MODEL") ?? "gemini-2.5-flash").trim() || "gemini-2.5-flash";

    if (orionKey.length >= 16) {
        return { apiKey: orionKey, model, configured: true, keySource: "ORION_GEMINI_API_KEY" };
    }
    if (sharedKey.length >= 16) {
        return { apiKey: sharedKey, model, configured: true, keySource: "GEMINI_API_KEY" };
    }
    return { apiKey: "", model, configured: false, keySource: "NONE" };
}

function defaultEnvGet(key: string): string | undefined {
    try {
        return (globalThis as any).Deno?.env?.get?.(key);
    } catch {
        return undefined;
    }
}

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

function scrubKey(message: string, key: string): string {
    let out = String(message ?? "");
    if (key && key.length >= 8) {
        out = out.split(key).join("[REDACTED]");
    }
    return out.replace(/AQ\.[A-Za-z0-9_-]{12,}/g, "[REDACTED]").replace(/AIza[0-9A-Za-z_-]{16,}/g, "[REDACTED]");
}

function buildCompactPrompt(decision: OrionDecisionRecord): string {
    const ev = decision.evidence_breakdown;
    const summaryPayload = {
        engine: "ORION",
        exchange: decision.exchange,
        symbol: decision.symbol,
        direction: decision.direction,
        status: decision.status,
        strategy: decision.selected_strategy,
        confidence_score: decision.confidence_score,
        adaptive_threshold: decision.adaptive_threshold,
        market_regime: decision.market_regime,
        trend_lifecycle: decision.trend_lifecycle,
        entry_timing: decision.entry_timing_state,
        reversal_risk: decision.reversal_risk_level,
        candle_closed: decision.candle_closed,
        probabilities: ev.probabilities ?? null,
        exhaustion: ev.exhaustion
            ? {
                score: ev.exhaustion.activeDirectionExhaustionScore,
                rsiDiv: ev.exhaustion.rsiDivergence,
                macdDiv: ev.exhaustion.macdHistDivergence,
                decelerating: ev.exhaustion.momentumDecelerating,
                failedAttempt: ev.exhaustion.failedExtremeAttempt,
                sweepAgainst: ev.exhaustion.liquiditySweepAgainstTrend,
                srRejections: ev.exhaustion.repeatedSrRejections,
                reasons: ev.exhaustion.triggerReasons.slice(0, 4)
            }
            : null,
        liquidity_volume: ev.liquidityVolume
            ? {
                rvol: ev.liquidityVolume.relativeVolume20,
                accel: ev.liquidityVolume.volumeAccelerationRatio,
                deltaRatio: ev.liquidityVolume.aggressiveDeltaRatio,
                divergence: ev.liquidityVolume.volumeDivergence,
                supports: ev.liquidityVolume.volumeSupports,
                abnormalSpike: ev.liquidityVolume.isAbnormalSpike,
                bookQuality: ev.liquidityVolume.orderBook.depthQuality,
                bookImbalance: ev.liquidityVolume.orderBook.bidAskImbalance
            }
            : null,
        oi_funding: ev.oiFunding
            ? {
                oiUsd: ev.oiFunding.openInterestUsd,
                oiChangePct: ev.oiFunding.oiChangePct,
                oiPriceRegime: ev.oiFunding.oiPriceRegime,
                fundingRate8h: ev.oiFunding.fundingRate8h,
                crowdingState: ev.oiFunding.crowdingState
            }
            : null,
        opportunity_score: ev.opportunityScore
            ? {
                total: ev.opportunityScore.totalScore,
                vetoed: ev.opportunityScore.vetoedByCriticalSafety,
                vetoReasons: ev.opportunityScore.vetoReasons,
                dimensions: ev.opportunityScore.dimensions
            }
            : null,
        diagnostic: ev.diagnostic
            ? {
                liquidityRank: ev.diagnostic.liquidityRank,
                remainingMoveAtr: ev.diagnostic.remainingMoveAtr,
                entryQualityScore: ev.diagnostic.entryQualityScore,
                rejectionCodes: ev.diagnostic.rejectionCodes
            }
            : null,
        mtf: {
            "1D": decision.mtf_matrix["1D"]?.bias,
            "4H": `${decision.mtf_matrix["4H"]?.bias} (${decision.mtf_matrix["4H"]?.structure})`,
            "1H": `${decision.mtf_matrix["1H"]?.bias} (${decision.mtf_matrix["1H"]?.structure})`,
            "15m": `${decision.mtf_matrix["15m"]?.bias} (${decision.mtf_matrix["15m"]?.structure})`
        },
        headline_evidence: ev.headlineSummary.slice(0, 6),
        entry_price: decision.entry_price,
        stop_loss: decision.stop_loss,
        take_profit_levels: decision.take_profit_levels,
        net_rr: decision.net_risk_reward
    };

    return [
        "You are ORION's institutional risk & structure validator for USDT perpetual futures.",
        "Evaluate strictly: (1) late-trend exhaustion risk, (2) pullback vs chase entry location, (3) remaining expansion room before 4H/1H barriers, (4) liquidity/volume/OI confirmation, (5) structural stop-loss validity.",
        "Raw exchange OHLCV prices and RiskFirewall rules are strictly authoritative.",
        "Never force a trade; recommend WAIT or REJECT whenever move is late/exhausted or R:R room is insufficient.",
        "Return strict JSON with keys: visual_status ('VERIFIED'|'UNCERTAIN'|'CONFLICT'), gemini_decision ('LONG'|'SHORT'|'WAIT'|'REJECT'), confidence_adjustment (integer -15 to 8), raw_conflict_detected (boolean), visual_summary (max 220 chars).",
        `DATA: ${JSON.stringify(summaryPayload)}`
    ].join("\n");
}

export async function runOrionGeminiValidation(params: {
    decision: OrionDecisionRecord;
    allowRejectedValidation?: boolean;
    envGet?: (k: string) => string | undefined;
    fetchFn?: typeof fetch;
    timeoutMs?: number;
}): Promise<OrionGeminiObservation> {
    const cfg = resolveOrionGeminiConfig(params.envGet);
    if (!cfg.configured) {
        return {
            visual_status: "UNCERTAIN",
            gemini_decision: "WAIT",
            confidence_adjustment: 0,
            raw_conflict_detected: false,
            visual_summary: "Gemini key not configured in server secrets; raw data remains authoritative.",
            model: cfg.model,
            invoked: false,
            skippedReason: "MISSING_SERVER_SECRET"
        };
    }

    // Strict pre-filter: avoid wasting Gemini tokens on already rejected/illiquid/data-pending setups
    if (
        !params.allowRejectedValidation &&
        (params.decision.status === "DATA_PENDING" || params.decision.status === "REJECTED")
    ) {
        return {
            visual_status: "UNCERTAIN",
            gemini_decision: "REJECT",
            confidence_adjustment: 0,
            raw_conflict_detected: false,
            visual_summary: `Pre-filtered before Gemini: quantitative status=${params.decision.status}.`,
            model: cfg.model,
            invoked: false,
            skippedReason: "PRE_FILTERED_LOW_QUALITY"
        };
    }

    const fetchFn = params.fetchFn ?? fetch;
    const timeoutMs = params.timeoutMs ?? 10_000;
    const endpoint = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(cfg.model)}:generateContent`;

    try {
        const resp = await fetchFn(endpoint, {
            method: "POST",
            headers: {
                "Content-Type": "application/json",
                "x-goog-api-key": cfg.apiKey
            },
            body: JSON.stringify({
                contents: [{ role: "user", parts: [{ text: buildCompactPrompt(params.decision) }] }],
                generationConfig: {
                    temperature: 0.15,
                    maxOutputTokens: 320,
                    responseMimeType: "application/json"
                }
            }),
            signal: AbortSignal.timeout(timeoutMs)
        });

        if (!resp.ok) {
            const code = resp.status;
            return {
                visual_status: "UNCERTAIN",
                gemini_decision: "WAIT",
                confidence_adjustment: 0,
                raw_conflict_detected: false,
                visual_summary: code === 429
                    ? "Gemini rate limit reached; raw analysis preserved."
                    : `Gemini unavailable (HTTP ${code}); raw analysis preserved.`,
                model: cfg.model,
                invoked: true,
                skippedReason: code === 429 ? "RATE_LIMITED" : `HTTP_${code}`
            };
        }

        const json = await resp.json() as any;
        const rawText = String(json?.candidates?.[0]?.content?.parts?.[0]?.text ?? "").trim();
        const parsed = JSON.parse(rawText);

        const rawStatus = String(parsed?.visual_status ?? "UNCERTAIN").toUpperCase();
        const visual_status: "VERIFIED" | "UNCERTAIN" | "CONFLICT" =
            rawStatus === "VERIFIED" || rawStatus === "CONFLICT" ? rawStatus : "UNCERTAIN";

        const rawDec = String(parsed?.gemini_decision ?? "").toUpperCase();
        let gemini_decision: OrionGeminiObservation["gemini_decision"] =
            rawDec === "LONG" || rawDec === "SHORT" || rawDec === "WAIT" || rawDec === "REJECT"
                ? rawDec
                : visual_status === "CONFLICT"
                    ? "REJECT"
                    : visual_status === "VERIFIED" && (params.decision.direction === "LONG" || params.decision.direction === "SHORT")
                        ? params.decision.direction
                        : "WAIT";

        const dirConflict =
            (gemini_decision === "LONG" && params.decision.direction === "SHORT") ||
            (gemini_decision === "SHORT" && params.decision.direction === "LONG");

        const adj = Number(parsed?.confidence_adjustment);
        const confidence_adjustment = Number.isFinite(adj) ? clamp(Math.round(adj), -15, 8) : 0;
        const raw_conflict_detected = Boolean(parsed?.raw_conflict_detected) || visual_status === "CONFLICT" || dirConflict;
        if (dirConflict && gemini_decision !== "REJECT") {
            gemini_decision = "WAIT";
        }
        const visual_summary = scrubKey(String(parsed?.visual_summary ?? "Validated against raw data"), cfg.apiKey).slice(0, 220);

        return {
            visual_status,
            gemini_decision,
            confidence_adjustment,
            raw_conflict_detected,
            visual_summary,
            model: cfg.model,
            invoked: true,
            skippedReason: null
        };
    } catch (err) {
        return {
            visual_status: "UNCERTAIN",
            gemini_decision: "WAIT",
            confidence_adjustment: 0,
            raw_conflict_detected: false,
            visual_summary: `Gemini check skipped (${scrubKey(err instanceof Error ? err.message : String(err), cfg.apiKey).slice(0, 100)}).`,
            model: cfg.model,
            invoked: true,
            skippedReason: "ERROR_OR_TIMEOUT"
        };
    }
}

export interface OrionAiBriefing {
    symbol: string;
    exchange: string;
    direction: string;
    trend_stage: string;
    market_regime: string;
    entry_zone: number | null;
    stop_loss: number | null;
    take_profit_1: number | null;
    take_profit_2: number | null;
    take_profit_3: number | null;
    trend_exhaustion_risk: string;
    reversal_risk: string;
    remaining_movement_potential: string;
    risk_reward: number | null;
    supporting_evidence: string[];
    contradictory_evidence: string[];
    invalidation_conditions: string[];
    confidence: number;
    final_decision: "APPROVE" | "WAIT" | "REJECT" | "INSUFFICIENT_DATA";
    preferred_action: "EXECUTE_CONFIRMED_SETUP" | "WAIT_FOR_CONFIRMATION" | "SKIP_TRADE";
    market_bias: string;
    trend_maturity: string;
    entry_timing: string;
    entry_quality: string;
    reversal_direction: string;
    trend_exhaustion_detected: boolean;
    bullish_scenario: string;
    bearish_scenario: string;
    primary_scenario: {
        direction: string;
        confirmation: string;
        invalidation: string;
    };
    alternative_scenario: {
        direction: string;
        confirmation: string;
        invalidation: string;
    };
    counter_argument: string;
    reasoning: string;
    mtf_assessment: {
        daily: string;
        four_hour: string;
        one_hour: string;
        fifteen_minute: string;
    };
    model_used: string;
    gemini_invoked: boolean;
    error_detail: string | null;
}

export async function generateOrionAiBriefing(params: {
    decision: OrionDecisionRecord;
    envGet?: (k: string) => string | undefined;
    fetchFn?: typeof fetch;
    timeoutMs?: number;
}): Promise<OrionAiBriefing> {
    const d = params.decision;
    const cfg = resolveOrionGeminiConfig(params.envGet);
    const isConfirmed = d.status === "CONFIRMED" && (d.direction === "LONG" || d.direction === "SHORT");
    const safeFinalDecision: OrionAiBriefing["final_decision"] =
        d.status === "DATA_PENDING"
            ? "INSUFFICIENT_DATA"
            : d.status === "REJECTED"
                ? "REJECT"
                : isConfirmed
                    ? "APPROVE"
                    : "WAIT";
    const safeAction: OrionAiBriefing["preferred_action"] =
        isConfirmed
            ? "EXECUTE_CONFIRMED_SETUP"
            : d.status === "DATA_PENDING" || d.status === "REJECTED"
                ? "SKIP_TRADE"
                : "WAIT_FOR_CONFIRMATION";

    const exhaustionDetected =
        d.trend_lifecycle === "TREND_EXHAUSTION" ||
        d.trend_lifecycle === "EXHAUSTING_TREND" ||
        d.reversal_risk_level === "HIGH" ||
        d.reversal_risk_level === "CRITICAL";

    const exhScore = d.evidence_breakdown.exhaustion?.activeDirectionExhaustionScore ?? 0;
    const remAtr = d.evidence_breakdown.diagnostic?.remainingMoveAtr;
    const remainingText = remAtr !== null && remAtr !== undefined
        ? `${remAtr.toFixed(2)} ATR before opposing barrier`
        : `${d.evidence_breakdown.probabilities?.remainingMoveScore ?? 50}/100 expansion room`;

    const supportingList = (d.evidence_breakdown.items ?? [])
        .filter((item) => item.direction === d.direction && item.rawStrength >= 60)
        .map((item) => `${item.label}: ${item.detail}`)
        .slice(0, 5);
    const contradictoryList = (d.evidence_breakdown.items ?? [])
        .filter((item) => item.direction !== "NEUTRAL" && item.direction !== d.direction)
        .map((item) => `${item.label}: ${item.detail}`)
        .slice(0, 5);
    const invalidationList = [
        d.invalidation_reason,
        ...(d.evidence_breakdown.diagnostic?.rejectionCodes ?? []).map((c) => `Gate flag: ${c}`)
    ].filter((x): x is string => Boolean(x));

    const baseBriefing = (errorDetail: string | null, modelUsed: string, invoked: boolean): OrionAiBriefing => ({
        symbol: d.symbol,
        exchange: d.exchange,
        direction: d.direction,
        trend_stage: d.trend_lifecycle,
        market_regime: d.market_regime,
        entry_zone: d.entry_price,
        stop_loss: d.stop_loss,
        take_profit_1: d.take_profit_levels?.[0] ?? null,
        take_profit_2: d.take_profit_levels?.[1] ?? null,
        take_profit_3: d.take_profit_levels?.[2] ?? null,
        trend_exhaustion_risk: `${d.reversal_risk_level} (Exhaustion ${exhScore}/100)`,
        reversal_risk: d.reversal_risk_level,
        remaining_movement_potential: remainingText,
        risk_reward: d.net_risk_reward,
        supporting_evidence: supportingList.length > 0 ? supportingList : d.evidence_breakdown.headlineSummary.slice(0, 3),
        contradictory_evidence: contradictoryList,
        invalidation_conditions: invalidationList.length > 0 ? invalidationList : ["Break of structural invalidation on closed candle"],
        confidence: d.confidence_score,
        final_decision: safeFinalDecision,
        preferred_action: safeAction,
        market_bias: d.direction,
        trend_maturity: d.trend_lifecycle,
        entry_timing: d.entry_timing_state,
        entry_quality: d.confidence_level,
        reversal_direction: d.direction === "LONG" ? "BEARISH" : d.direction === "SHORT" ? "BULLISH" : "NONE",
        trend_exhaustion_detected: exhaustionDetected,
        bullish_scenario: "Bullish confirmation requires closed 15m structure holding above support with aligned 4H/1H trend and expansion room.",
        bearish_scenario: "Bearish confirmation requires closed 15m breakdown below structure with confirming momentum and room before major support.",
        primary_scenario: {
            direction: d.direction,
            confirmation: d.status_transition_reason,
            invalidation: d.invalidation_reason ?? "Closed candle beyond structural invalidation"
        },
        alternative_scenario: {
            direction: d.direction === "LONG" ? "SHORT" : "LONG",
            confirmation: "Confirmed structural shift on 1H/15m",
            invalidation: "Immediate reclaim of broken pivot"
        },
        counter_argument: d.invalidation_reason ?? "Late-trend exhaustion, chop, or opposing 4H/1H barrier may invalidate setup.",
        reasoning: d.evidence_breakdown.headlineSummary.join(" | ") || d.status_transition_reason,
        mtf_assessment: {
            daily: `${d.mtf_matrix["1D"]?.bias ?? "NEUTRAL"} • ${d.mtf_matrix["1D"]?.structure ?? "—"}`,
            four_hour: `${d.mtf_matrix["4H"]?.bias ?? "NEUTRAL"} • ${d.mtf_matrix["4H"]?.structure ?? "—"}`,
            one_hour: `${d.mtf_matrix["1H"]?.bias ?? "NEUTRAL"} • ${d.mtf_matrix["1H"]?.structure ?? "—"}`,
            fifteen_minute: `${d.mtf_matrix["15m"]?.bias ?? "NEUTRAL"} • ${d.mtf_matrix["15m"]?.structure ?? "—"}`
        },
        model_used: modelUsed,
        gemini_invoked: invoked,
        error_detail: errorDetail
    });

    if (!cfg.configured) {
        return baseBriefing(
            "ORION_GEMINI_API_KEY (or GEMINI_API_KEY) is not configured in Supabase Edge Function secrets.",
            "orion-quantitative-fallback",
            false
        );
    }

    const fetchFn = params.fetchFn ?? fetch;
    const timeoutMs = params.timeoutMs ?? 12_000;
    const endpoint = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(cfg.model)}:generateContent`;

    const promptPayload = {
        engine: "ORION",
        exchange: d.exchange,
        symbol: d.symbol,
        timeframe: d.timeframe,
        status: d.status,
        direction: d.direction,
        confidence_score: d.confidence_score,
        adaptive_threshold: d.adaptive_threshold,
        market_regime: d.market_regime,
        trend_lifecycle: d.trend_lifecycle,
        strategy: d.selected_strategy,
        entry_timing: d.entry_timing_state,
        reversal_risk: d.reversal_risk_level,
        candle_closed: d.candle_closed,
        probabilities: d.evidence_breakdown.probabilities ?? null,
        exhaustion: d.evidence_breakdown.exhaustion ?? null,
        liquidity_volume: d.evidence_breakdown.liquidityVolume ?? null,
        oi_funding: d.evidence_breakdown.oiFunding ?? null,
        opportunity_score: d.evidence_breakdown.opportunityScore ?? null,
        diagnostic: d.evidence_breakdown.diagnostic ?? null,
        entry_price: d.entry_price,
        stop_loss: d.stop_loss,
        take_profit_levels: d.take_profit_levels,
        net_rr: d.net_risk_reward,
        invalidation_reason: d.invalidation_reason,
        transition_reason: d.status_transition_reason,
        mtf: {
            "1D": d.mtf_matrix["1D"],
            "4H": d.mtf_matrix["4H"],
            "1H": d.mtf_matrix["1H"],
            "15m": d.mtf_matrix["15m"]
        },
        evidence: d.evidence_breakdown.headlineSummary.slice(0, 8)
    };

    const prompt = [
        "You are ORION Institutional AI Analyst for USDT perpetual futures.",
        "Raw exchange OHLCV data, exhaustion guards, remaining-move barrier checks, liquidity/OI intelligence, 15m candle-close rule, and ORION RiskFirewall are strictly authoritative.",
        "Never invent entry/SL/TP prices and never recommend APPROVE when trend is exhausted, extended, or status is WAIT/REJECTED/DATA_PENDING.",
        "Return strict JSON with keys: market_bias (string), trend_maturity (string), entry_timing (string), entry_quality ('HIGH'|'MEDIUM'|'LOW'), trend_exhaustion_risk (string), reversal_risk ('LOW'|'MODERATE'|'HIGH'|'CRITICAL'), reversal_direction ('NONE'|'BULLISH'|'BEARISH'), trend_exhaustion_detected (boolean), remaining_movement_potential (string), supporting_evidence (string[]), contradictory_evidence (string[]), invalidation_conditions (string[]), bullish_scenario (string), bearish_scenario (string), primary_confirmation (string), primary_invalidation (string), alt_confirmation (string), alt_invalidation (string), counter_argument (string), reasoning (concise 1-2 sentences).",
        `DATA: ${JSON.stringify(promptPayload)}`
    ].join("\n");

    try {
        const resp = await fetchFn(endpoint, {
            method: "POST",
            headers: {
                "Content-Type": "application/json",
                "x-goog-api-key": cfg.apiKey
            },
            body: JSON.stringify({
                contents: [{ role: "user", parts: [{ text: prompt }] }],
                generationConfig: {
                    temperature: 0.2,
                    maxOutputTokens: 768,
                    responseMimeType: "application/json"
                }
            }),
            signal: AbortSignal.timeout(timeoutMs)
        });

        if (!resp.ok) {
            const detail = resp.status === 429
                ? "ORION Gemini rate limit reached (HTTP 429)."
                : `ORION Gemini API returned HTTP ${resp.status}.`;
            return baseBriefing(detail, "orion-quantitative-fallback", true);
        }

        const json = await resp.json() as any;
        const rawText = String(json?.candidates?.[0]?.content?.parts?.[0]?.text ?? "").trim();
        if (!rawText) {
            return baseBriefing("ORION Gemini returned an empty response.", "orion-quantitative-fallback", true);
        }
        const parsed = JSON.parse(rawText);
        const fb = baseBriefing(null, `orion-${cfg.model}`, true);
        const mapStrArr = (raw: unknown, fallback: string[]) =>
            Array.isArray(raw) && raw.length > 0
                ? raw.slice(0, 6).map((x) => scrubKey(String(x ?? ""), cfg.apiKey).slice(0, 180)).filter(Boolean)
                : fallback;

        return {
            ...fb,
            market_bias: scrubKey(String(parsed?.market_bias ?? fb.market_bias), cfg.apiKey).slice(0, 60),
            trend_maturity: scrubKey(String(parsed?.trend_maturity ?? fb.trend_maturity), cfg.apiKey).slice(0, 60),
            entry_timing: scrubKey(String(parsed?.entry_timing ?? fb.entry_timing), cfg.apiKey).slice(0, 60),
            entry_quality: scrubKey(String(parsed?.entry_quality ?? fb.entry_quality), cfg.apiKey).slice(0, 24),
            trend_exhaustion_risk: scrubKey(String(parsed?.trend_exhaustion_risk ?? fb.trend_exhaustion_risk), cfg.apiKey).slice(0, 80),
            reversal_risk: scrubKey(String(parsed?.reversal_risk ?? fb.reversal_risk), cfg.apiKey).slice(0, 24),
            reversal_direction: scrubKey(String(parsed?.reversal_direction ?? fb.reversal_direction), cfg.apiKey).slice(0, 24),
            trend_exhaustion_detected: Boolean(parsed?.trend_exhaustion_detected ?? fb.trend_exhaustion_detected),
            remaining_movement_potential: scrubKey(String(parsed?.remaining_movement_potential ?? fb.remaining_movement_potential), cfg.apiKey).slice(0, 160),
            supporting_evidence: mapStrArr(parsed?.supporting_evidence, fb.supporting_evidence),
            contradictory_evidence: mapStrArr(parsed?.contradictory_evidence, fb.contradictory_evidence),
            invalidation_conditions: mapStrArr(parsed?.invalidation_conditions, fb.invalidation_conditions),
            bullish_scenario: scrubKey(String(parsed?.bullish_scenario ?? fb.bullish_scenario), cfg.apiKey).slice(0, 320),
            bearish_scenario: scrubKey(String(parsed?.bearish_scenario ?? fb.bearish_scenario), cfg.apiKey).slice(0, 320),
            primary_scenario: {
                direction: fb.primary_scenario.direction,
                confirmation: scrubKey(String(parsed?.primary_confirmation ?? fb.primary_scenario.confirmation), cfg.apiKey).slice(0, 240),
                invalidation: scrubKey(String(parsed?.primary_invalidation ?? fb.primary_scenario.invalidation), cfg.apiKey).slice(0, 240)
            },
            alternative_scenario: {
                direction: fb.alternative_scenario.direction,
                confirmation: scrubKey(String(parsed?.alt_confirmation ?? fb.alternative_scenario.confirmation), cfg.apiKey).slice(0, 240),
                invalidation: scrubKey(String(parsed?.alt_invalidation ?? fb.alternative_scenario.invalidation), cfg.apiKey).slice(0, 240)
            },
            counter_argument: scrubKey(String(parsed?.counter_argument ?? fb.counter_argument), cfg.apiKey).slice(0, 280),
            reasoning: scrubKey(String(parsed?.reasoning ?? fb.reasoning), cfg.apiKey).slice(0, 420),
            model_used: `orion-${cfg.model}`,
            gemini_invoked: true,
            error_detail: null
        };
    } catch (err) {
        return baseBriefing(
            `ORION Gemini request failed (${scrubKey(err instanceof Error ? err.message : String(err), cfg.apiKey).slice(0, 120)}).`,
            "orion-quantitative-fallback",
            true
        );
    }
}
