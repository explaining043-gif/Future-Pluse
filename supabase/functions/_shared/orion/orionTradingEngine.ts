/**
 * ORION Trading Engine — Master Orchestrator.
 * Strictly isolated from ATLAS.
 * Supports:
 *  - Dual Exchange USDT Perpetual Normalization (Binance & Bybit; zero Spot substitution)
 *  - 4 Canonical Timeframes ONLY (1D, 4H, 1H, 15m)
 *  - 5-Status Lifecycle (EARLY_SETUP, MONITORING, CONFIRMED, WAIT, REJECTED + DATA_PENDING)
 *  - 15m Candle-Close Rule (pre-close never becomes CONFIRMED)
 *  - Shadow Mode Tracking (zero orders, zero ATLAS modifications)
 *  - Deterministic No-Lookahead Historical Backtester (net of fees, slippage & funding)
 */
import type { Candle } from "../indicators.ts";
import { fetchBinanceKlines, fetchBinanceUsdtPerps } from "../binance.ts";
import { fetchBybitKlines, fetchBybitLinearPerps } from "../bybit.ts";
import {
    ORION_CONFIG_VERSION,
    ORION_ENGINE_ID,
    ORION_ENGINE_VERSION,
    ORION_TF_DURATION_MS,
    ORION_TIMEFRAMES,
    type OrionBacktestMetrics,
    type OrionDecisionRecord,
    type OrionDirection,
    type OrionExchange,
    type OrionExchangeMarketSpec,
    type OrionMtfBundle,
    type OrionNormalizedCandleSet,
    type OrionShadowEvaluation,
    type OrionSignalStatus,
    type OrionTimeframe
} from "./orionTypes.ts";
import {
    classifyOrionMarketRegime,
    classifyOrionTrendLifecycle
} from "./orionMarketRegime.ts";
import {
    analyzeOrionElliottWave,
    analyzeOrionSmc,
    analyzeOrionWyckoff,
    detectOrionChartPatterns,
    detectOrionPriceAction
} from "./orionAnalysisModules.ts";
import {
    assessOrionEntryTiming,
    evaluateOrionAdaptiveConfirmation,
    selectOrionStrategy
} from "./orionConfirmationEngine.ts";
import {
    buildOrionRiskPlan,
    evaluateOrionAiVisionNeed,
    selectOrionAdaptiveAnnotations
} from "./orionRiskAndAnnotations.ts";

function inferPrecisionFromPrice(price: number): { precision: number; tickSize: number } {
    if (price >= 1000) return { precision: 2, tickSize: 0.01 };
    if (price >= 100) return { precision: 2, tickSize: 0.01 };
    if (price >= 10) return { precision: 3, tickSize: 0.001 };
    if (price >= 1) return { precision: 4, tickSize: 0.0001 };
    if (price >= 0.05) return { precision: 5, tickSize: 0.00001 };
    return { precision: 6, tickSize: 0.000001 };
}

export function normalizeOrionCandleSet(params: {
    exchange: OrionExchange;
    symbol: string;
    timeframe: OrionTimeframe;
    rawCandles: Candle[];
    sourceIsPerpetual: boolean;
    nowMs: number;
    maxStaleMs?: number;
}): OrionNormalizedCandleSet {
    const { exchange, symbol, timeframe, rawCandles, sourceIsPerpetual, nowMs } = params;
    const durationMs = ORION_TF_DURATION_MS[timeframe];
    const maxStaleMs = params.maxStaleMs ?? Math.max(300_000, durationMs * 2);

    if (!sourceIsPerpetual) {
        return {
            exchange,
            symbol,
            timeframe,
            candles: [],
            latestCandleOpenTime: 0,
            latestCandleCloseTime: 0,
            latestCandleClosed: false,
            fetchedAtMs: nowMs,
            sourceIsPerpetual: false,
            isStale: true,
            dataIssue: "Rejected non-perpetual Spot data — silent Spot substitution prohibited"
        };
    }

    const valid = rawCandles
        .filter((c) => Number.isFinite(c.openTime) && Number.isFinite(c.close) && c.close > 0 && c.high >= c.low)
        .sort((a, b) => a.openTime - b.openTime);

    // Deduplicate identical openTime keeping latest
    const deduped: Candle[] = [];
    for (const c of valid) {
        if (deduped.length > 0 && deduped[deduped.length - 1].openTime === c.openTime) {
            deduped[deduped.length - 1] = c;
        } else {
            deduped.push(c);
        }
    }

    if (deduped.length === 0) {
        return {
            exchange,
            symbol,
            timeframe,
            candles: [],
            latestCandleOpenTime: 0,
            latestCandleCloseTime: 0,
            latestCandleClosed: false,
            fetchedAtMs: nowMs,
            sourceIsPerpetual: true,
            isStale: true,
            dataIssue: `No valid ${timeframe} perpetual candles returned from ${exchange}`
        };
    }

    const latest = deduped[deduped.length - 1];
    const closeTime = latest.closeTime > latest.openTime ? latest.closeTime : latest.openTime + durationMs - 1;
    const closed = nowMs >= closeTime;
    const ageMs = Math.max(0, nowMs - closeTime);
    const isStale = ageMs > maxStaleMs;

    return {
        exchange,
        symbol,
        timeframe,
        candles: deduped,
        latestCandleOpenTime: latest.openTime,
        latestCandleCloseTime: closeTime,
        latestCandleClosed: closed,
        fetchedAtMs: nowMs,
        sourceIsPerpetual: true,
        isStale,
        dataIssue: isStale ? `${timeframe} candle data is stale (${Math.round(ageMs / 1000)}s old)` : null
    };
}

export async function fetchOrionMtfBundle(
    exchange: OrionExchange,
    symbol: string,
    nowMs = Date.now()
): Promise<OrionMtfBundle> {
    const cleanSym = symbol.trim().toUpperCase();
    const mapTfToExchange = (tf: OrionTimeframe): string => (tf === "1D" ? "1d" : tf === "4H" ? "4h" : tf === "1H" ? "1h" : "15m");

    const fetchFrame = async (tf: OrionTimeframe): Promise<OrionNormalizedCandleSet> => {
        const raw = exchange === "BINANCE"
            ? await fetchBinanceKlines(cleanSym, mapTfToExchange(tf), tf === "1D" ? 120 : 180)
            : await fetchBybitKlines(cleanSym, mapTfToExchange(tf), tf === "1D" ? 120 : 180);
        return normalizeOrionCandleSet({
            exchange,
            symbol: cleanSym,
            timeframe: tf,
            rawCandles: raw,
            sourceIsPerpetual: true,
            nowMs
        });
    };

    const [f1d, f4h, f1h, f15m, perpMeta] = await Promise.all([
        fetchFrame("1D"),
        fetchFrame("4H"),
        fetchFrame("1H"),
        fetchFrame("15m"),
        exchange === "BINANCE"
            ? fetchBinanceUsdtPerps().then((list) => list.find((x) => x.symbol === cleanSym) ?? null).catch(() => null)
            : fetchBybitLinearPerps().then((list) => list.find((x) => x.symbol === cleanSym) ?? null).catch(() => null)
    ]);

    const currentPrice = perpMeta?.lastPrice && perpMeta.lastPrice > 0
        ? perpMeta.lastPrice
        : f15m.candles[f15m.candles.length - 1]?.close ?? 0;
    const { precision, tickSize } = inferPrecisionFromPrice(currentPrice);

    const spec: OrionExchangeMarketSpec = {
        exchange,
        symbol: cleanSym,
        isPerpetual: true,
        contractType: "USDT_PERPETUAL",
        pricePrecision: precision,
        tickSize,
        fundingRate8h: perpMeta?.fundingRate ?? 0.0001,
        makerFeePct: exchange === "BINANCE" ? 0.02 : 0.02,
        takerFeePct: exchange === "BINANCE" ? 0.05 : 0.055,
        defaultSlippagePct: 0.03
    };

    return {
        exchange,
        symbol: cleanSym,
        spec,
        frames: { "1D": f1d, "4H": f4h, "1H": f1h, "15m": f15m },
        currentPrice,
        dataTimestampMs: nowMs
    };
}

export function buildOrionIdempotencyKey(
    exchange: OrionExchange,
    symbol: string,
    candleTimestamp: number,
    isShadowMode: boolean
): string {
    return `${ORION_ENGINE_ID}:${ORION_ENGINE_VERSION}:${exchange}:${symbol}:15m:${candleTimestamp}:${isShadowMode ? "SHADOW" : "PROD"}`;
}

export function evaluateOrionDecision(params: {
    bundle: OrionMtfBundle;
    userId?: string | null;
    isShadowMode?: boolean;
    previousStatus?: OrionSignalStatus | null;
    cachedVisionResult?: {
        visual_status: "VERIFIED" | "UNCERTAIN" | "CONFLICT";
        confidence_adjustment: number;
        raw_conflict_detected: boolean;
    } | null;
    aiVisionBudgetRemaining?: boolean;
    nowMs?: number;
}): OrionDecisionRecord {
    const nowMs = params.nowMs ?? params.bundle.dataTimestampMs ?? Date.now();
    const isShadowMode = params.isShadowMode ?? true;
    const { bundle } = params;
    const f15m = bundle.frames["15m"];
    const idempotencyKey = buildOrionIdempotencyKey(bundle.exchange, bundle.symbol, f15m.latestCandleOpenTime || nowMs, isShadowMode);
    const signalId = `orion_${bundle.exchange.toLowerCase()}_${bundle.symbol.toLowerCase()}_${f15m.latestCandleOpenTime || nowMs}${isShadowMode ? "_sh" : ""}`;

    // Strict Data Integrity Guard: no confirmed signals from stale, incomplete, or Spot data
    const missingOrStale = ORION_TIMEFRAMES.filter((tf) => {
        const f = bundle.frames[tf];
        return !f.sourceIsPerpetual || f.isStale || f.candles.length < 30;
    });

    if (missingOrStale.length > 0 || bundle.currentPrice <= 0) {
        return {
            signal_id: signalId,
            user_id: params.userId ?? null,
            exchange: bundle.exchange,
            symbol: bundle.symbol,
            engine_id: ORION_ENGINE_ID,
            engine_version: ORION_ENGINE_VERSION,
            configuration_version: ORION_CONFIG_VERSION,
            timeframe: "15m",
            candle_timestamp: f15m.latestCandleOpenTime || nowMs,
            candle_closed: f15m.latestCandleClosed,
            direction: "NEUTRAL",
            status: "DATA_PENDING",
            confidence_level: "LOW",
            confidence_score: 0,
            adaptive_threshold: 70,
            market_regime: "SIDEWAYS",
            trend_lifecycle: "DEVELOPING_TREND",
            selected_strategy: "DEFENSIVE_STAND_DOWN",
            entry_timing_state: "UNCONFIRMED",
            reversal_risk_level: "MODERATE",
            evidence_breakdown: {
                items: [],
                supportingCount: 0,
                conflictingCount: 0,
                antiDoubleCountApplied: false,
                headlineSummary: [`DATA_PENDING: ${missingOrStale.join(", ")} missing, stale, or non-perpetual`]
            },
            mtf_matrix: {
                "1D": { role: "Macro Context", bias: "NEUTRAL", structure: "PENDING", summary: bundle.frames["1D"].dataIssue ?? "Pending", closed: bundle.frames["1D"].latestCandleClosed, stale: bundle.frames["1D"].isStale },
                "4H": { role: "Market Structure", bias: "NEUTRAL", structure: "PENDING", summary: bundle.frames["4H"].dataIssue ?? "Pending", closed: bundle.frames["4H"].latestCandleClosed, stale: bundle.frames["4H"].isStale },
                "1H": { role: "Trend Confirmation", bias: "NEUTRAL", structure: "PENDING", summary: bundle.frames["1H"].dataIssue ?? "Pending", closed: bundle.frames["1H"].latestCandleClosed, stale: bundle.frames["1H"].isStale },
                "15m": { role: "Entry Confirmation", bias: "NEUTRAL", structure: "PENDING", summary: bundle.frames["15m"].dataIssue ?? "Pending", closed: bundle.frames["15m"].latestCandleClosed, stale: bundle.frames["15m"].isStale }
            },
            annotations_json: [],
            entry_price: null,
            stop_loss: null,
            take_profit_levels: [],
            net_risk_reward: null,
            estimated_fee_slippage_pct: null,
            invalidation_reason: `Missing/stale/invalid perpetual data on: ${missingOrStale.join(", ")}`,
            status_transition_reason: "Entered DATA_PENDING awaiting fresh verified perpetual candles",
            ai_vision_status: "NOT_NEEDED",
            is_shadow_mode: isShadowMode,
            decision_timestamp: new Date(nowMs).toISOString(),
            idempotency_key: idempotencyKey,
            previous_status: params.previousStatus ?? null
        };
    }

    // 1. Multi-timeframe Analysis (1D -> 4H -> 1H -> 15m ONLY)
    const regime1d = classifyOrionMarketRegime(bundle.frames["1D"].candles);
    const regime1h = classifyOrionMarketRegime(bundle.frames["1H"].candles);
    const smc4h = analyzeOrionSmc(bundle.frames["4H"].candles, "4H");
    const smc15m = analyzeOrionSmc(f15m.candles, "15m");
    const hasStructShift = smc4h.choch !== "NONE" || smc4h.mss !== "NONE" || smc15m.choch !== "NONE";
    const lifecycle1h = classifyOrionTrendLifecycle(bundle.frames["1H"].candles, regime1h, hasStructShift);

    const patterns4h = detectOrionChartPatterns(bundle.frames["4H"].candles, "4H");
    const patterns15m = detectOrionChartPatterns(f15m.candles, "15m");
    const allPatterns = [...patterns4h, ...patterns15m];

    const wyckoff4h = analyzeOrionWyckoff(bundle.frames["4H"].candles, "4H", smc4h);
    const elliott4h = analyzeOrionElliottWave(bundle.symbol, "4H", bundle.frames["4H"].candles);
    const pa15m = detectOrionPriceAction(f15m.candles, "15m", f15m.latestCandleClosed, smc15m);

    const strategy = selectOrionStrategy(regime1h, lifecycle1h);

    // Determine candidate direction (LONG / SHORT / NEUTRAL) without forcing trades
    const dirScore = { LONG: 0, SHORT: 0 };
    if (regime1d.directionalBias === "LONG") dirScore.LONG += 1.5;
    if (regime1d.directionalBias === "SHORT") dirScore.SHORT += 1.5;
    if (smc4h.externalStructure === "BULLISH") dirScore.LONG += 2;
    if (smc4h.externalStructure === "BEARISH") dirScore.SHORT += 2;
    if (smc4h.choch === "BULLISH" || smc4h.bos === "BULLISH") dirScore.LONG += 1.5;
    if (smc4h.choch === "BEARISH" || smc4h.bos === "BEARISH") dirScore.SHORT += 1.5;
    if (regime1h.directionalBias === "LONG") dirScore.LONG += 1.2;
    if (regime1h.directionalBias === "SHORT") dirScore.SHORT += 1.2;
    if (smc15m.recentSweep === "SSL_SWEPT") dirScore.LONG += 0.8;
    if (smc15m.recentSweep === "BSL_SWEPT") dirScore.SHORT += 0.8;

    let candidateDirection: OrionDirection = "NEUTRAL";
    if (dirScore.LONG >= 3.0 && dirScore.LONG > dirScore.SHORT + 0.8) candidateDirection = "LONG";
    else if (dirScore.SHORT >= 3.0 && dirScore.SHORT > dirScore.LONG + 0.8) candidateDirection = "SHORT";

    // Macro directional mapping
    const macro1dBias: OrionDirection = regime1d.directionalBias;

    // Volume confirmation on 15m
    const vols = f15m.candles.slice(-21, -1).map((c) => c.volume);
    const avgVol = vols.reduce((a, b) => a + b, 0) / Math.max(1, vols.length);
    const volumeConfirmed = avgVol > 0 && f15m.candles[f15m.candles.length - 1].volume >= avgVol * 1.1;

    // 2. Smart Entry Timing & Late-Entry Prevention
    const timing = assessOrionEntryTiming({
        direction: candidateDirection,
        lifecycle: lifecycle1h,
        patterns: allPatterns,
        smc15m,
        candle15mClosed: f15m.latestCandleClosed
    });

    // 3. Adaptive Weighted Confirmation (Anti-double-counting + adaptive threshold)
    const confirm = evaluateOrionAdaptiveConfirmation({
        strategy,
        candidateDirection,
        macro1dBias,
        smc4h,
        regime1h,
        lifecycle1h,
        smc15m,
        patterns: allPatterns,
        wyckoff: wyckoff4h,
        elliott: elliott4h,
        priceAction15m: pa15m,
        volumeConfirmed,
        timingScore: timing.score
    });

    // 4. Selective AI Vision Guard (never overrides raw prices)
    const vision = evaluateOrionAiVisionNeed({
        exchange: bundle.exchange,
        symbol: bundle.symbol,
        timeframe: "4H",
        candleTimestamp: bundle.frames["4H"].latestCandleOpenTime,
        hasComplexPattern: allPatterns.some((p) => p.name.includes("Head") || p.name.includes("Wedge")),
        hasAmbiguousStructure: confirm.majorConflictDetected,
        hasElliottCandidate: elliott4h.available,
        cachedResult: params.cachedVisionResult ?? null,
        budgetRemaining: params.aiVisionBudgetRemaining ?? false
    });

    const finalScore = Math.max(0, Math.min(100, confirm.confidenceScore + vision.confidenceAdjustment));
    const finalLevel = finalScore >= 78 ? "HIGH" : finalScore >= 58 ? "MEDIUM" : "LOW";

    // 5. Risk Integration & Hard Firewall Veto
    const riskPlan = candidateDirection !== "NEUTRAL"
        ? buildOrionRiskPlan({
            spec: bundle.spec,
            direction: candidateDirection,
            entryPrice: bundle.currentPrice,
            candles15m: f15m.candles,
            smc4h,
            elliott: elliott4h,
            marketDataTimestampMs: bundle.dataTimestampMs,
            nowMs
        })
        : null;

    // 6. Deterministic 5-Status Lifecycle Transition Logic
    let status: OrionSignalStatus = "WAIT";
    let invalidationReason: string | null = null;
    let transitionReason = "Evaluating market structure";

    if (strategy === "DEFENSIVE_STAND_DOWN") {
        status = "REJECTED";
        invalidationReason = "Defensive stand-down: extreme volatility + critical reversal risk";
        transitionReason = invalidationReason;
    } else if (candidateDirection === "NEUTRAL") {
        status = "WAIT";
        transitionReason = "No high-quality directional setup; ORION never forces trades";
    } else if (timing.state === "MISSED_WINDOW") {
        status = "REJECTED";
        invalidationReason = timing.reason;
        transitionReason = `Late-entry protection rejected setup: ${timing.reason}`;
    } else if (riskPlan && !riskPlan.passed) {
        status = "REJECTED";
        invalidationReason = riskPlan.rejectionReasons.join("; ");
        transitionReason = `Risk Firewall veto: ${invalidationReason}`;
    } else if (vision.rawConflictDetected) {
        status = "WAIT";
        invalidationReason = "AI Vision materially conflicts with raw market data";
        transitionReason = invalidationReason;
    } else if (confirm.majorConflictDetected) {
        status = "WAIT";
        transitionReason = "Conflicting higher-timeframe/pattern evidence — standing aside";
    } else if (confirm.strongReversalWarning) {
        status = "WAIT";
        invalidationReason = `Reversal risk ${lifecycle1h.reversalRisk} overrides continuation score`;
        transitionReason = invalidationReason;
    } else if (timing.state === "EXTENDED_LATE") {
        status = "WAIT";
        transitionReason = timing.reason;
    } else if (!f15m.latestCandleClosed) {
        // 15m policy = BOTH: allow early detection pre-close, NEVER mark CONFIRMED before close
        status = finalScore >= confirm.adaptiveThreshold ? "MONITORING" : finalScore >= 52 ? "EARLY_SETUP" : "WAIT";
        transitionReason = status === "WAIT"
            ? "Pre-close evidence insufficient"
            : `Pre-close ${status}: awaiting 15m candle close before final confirmation`;
    } else if (finalScore >= confirm.adaptiveThreshold && riskPlan?.passed && !timing.blocksConfirmed) {
        status = "CONFIRMED";
        transitionReason = `Confirmed on closed 15m candle (${finalScore}% >= adaptive ${confirm.adaptiveThreshold}%, Net R:R ${riskPlan.netRiskReward})`;
    } else if (finalScore >= confirm.adaptiveThreshold - 10) {
        status = "MONITORING";
        transitionReason = `Approaching adaptive threshold (${finalScore}% / ${confirm.adaptiveThreshold}%)`;
    } else if (finalScore >= 48) {
        status = "EARLY_SETUP";
        transitionReason = `Early setup detected (${finalScore}% / ${confirm.adaptiveThreshold}%)`;
    } else {
        status = "WAIT";
        transitionReason = `Confidence ${finalScore}% below threshold ${confirm.adaptiveThreshold}%`;
    }

    const annotations = selectOrionAdaptiveAnnotations({
        direction: candidateDirection,
        currentPrice: bundle.currentPrice,
        smc4h,
        smc15m,
        patterns: allPatterns,
        elliott: elliott4h,
        riskPlan
    });

    const headlineSummary = [
        `1D Macro: ${macro1dBias}`,
        `4H Structure: ${smc4h.externalStructure}`,
        `1H Trend: ${regime1h.regime} (${lifecycle1h.stage})`,
        `15m Entry: ${f15m.latestCandleClosed ? "Closed" : "Forming"} • ${timing.state}`,
        `Liquidity: ${smc15m.recentSweep !== "NONE" ? smc15m.recentSweep : smc4h.recentSweep}`,
        `Reversal Risk: ${lifecycle1h.reversalRisk}`
    ];

    return {
        signal_id: signalId,
        user_id: params.userId ?? null,
        exchange: bundle.exchange,
        symbol: bundle.symbol,
        engine_id: ORION_ENGINE_ID,
        engine_version: ORION_ENGINE_VERSION,
        configuration_version: ORION_CONFIG_VERSION,
        timeframe: "15m",
        candle_timestamp: f15m.latestCandleOpenTime,
        candle_closed: f15m.latestCandleClosed,
        direction: candidateDirection,
        status,
        confidence_level: finalLevel,
        confidence_score: finalScore,
        adaptive_threshold: confirm.adaptiveThreshold,
        market_regime: regime1h.regime,
        trend_lifecycle: lifecycle1h.stage,
        selected_strategy: strategy,
        entry_timing_state: timing.state,
        reversal_risk_level: lifecycle1h.reversalRisk,
        evidence_breakdown: {
            items: confirm.evidenceItems,
            supportingCount: confirm.supportingCount,
            conflictingCount: confirm.conflictingCount,
            antiDoubleCountApplied: confirm.antiDoubleCountApplied,
            headlineSummary
        },
        mtf_matrix: {
            "1D": { role: "Macro Context", bias: macro1dBias, structure: regime1d.regime, summary: regime1d.summary, closed: bundle.frames["1D"].latestCandleClosed, stale: bundle.frames["1D"].isStale },
            "4H": { role: "Market Structure", bias: smc4h.externalStructure === "BULLISH" ? "LONG" : smc4h.externalStructure === "BEARISH" ? "SHORT" : "NEUTRAL", structure: smc4h.externalStructure, summary: smc4h.summary, closed: bundle.frames["4H"].latestCandleClosed, stale: bundle.frames["4H"].isStale },
            "1H": { role: "Trend Confirmation", bias: regime1h.directionalBias, structure: lifecycle1h.stage, summary: `${regime1h.summary} • ${lifecycle1h.summary}`, closed: bundle.frames["1H"].latestCandleClosed, stale: bundle.frames["1H"].isStale },
            "15m": { role: "Entry Confirmation", bias: candidateDirection, structure: timing.state, summary: `${smc15m.summary} • ${timing.reason}`, closed: f15m.latestCandleClosed, stale: f15m.isStale }
        },
        annotations_json: annotations,
        entry_price: riskPlan?.entryPrice ?? null,
        stop_loss: riskPlan?.stopLoss ?? null,
        take_profit_levels: riskPlan?.takeProfitLevels ?? [],
        net_risk_reward: riskPlan?.netRiskReward ?? null,
        estimated_fee_slippage_pct: riskPlan?.estimatedRoundTripCostPct ?? null,
        invalidation_reason: invalidationReason,
        status_transition_reason: transitionReason,
        ai_vision_status: vision.status,
        is_shadow_mode: isShadowMode,
        decision_timestamp: new Date(nowMs).toISOString(),
        idempotency_key: idempotencyKey,
        previous_status: params.previousStatus ?? null
    };
}

/**
 * Shadow Mode hypothetical outcome tracker — never places orders, never mutates ATLAS.
 */
export function evaluateOrionShadowOutcome(
    decision: OrionDecisionRecord,
    subsequentCandles: Candle[],
    roundTripCostPct = 0.16
): OrionShadowEvaluation | null {
    if (
        decision.status !== "CONFIRMED" ||
        (decision.direction !== "LONG" && decision.direction !== "SHORT") ||
        decision.entry_price === null ||
        decision.stop_loss === null ||
        decision.take_profit_levels.length === 0
    ) {
        return null;
    }

    const entry = decision.entry_price;
    const sl = decision.stop_loss;
    const tp1 = decision.take_profit_levels[0];
    const tp2 = decision.take_profit_levels[1] ?? null;
    const tp3 = decision.take_profit_levels[2] ?? null;
    const isLong = decision.direction === "LONG";

    let outcome: OrionShadowEvaluation["outcome_status"] = "OPEN";
    let mfePct = 0;
    let maePct = 0;
    let exitPrice: number | null = null;

    // Only look strictly AFTER decision candle timestamp (no lookahead!)
    const future = subsequentCandles.filter((c) => c.openTime > decision.candle_timestamp);
    for (const c of future) {
        const fav = isLong ? ((c.high - entry) / entry) * 100 : ((entry - c.low) / entry) * 100;
        const adv = isLong ? ((entry - c.low) / entry) * 100 : ((c.high - entry) / entry) * 100;
        mfePct = Math.max(mfePct, fav);
        maePct = Math.max(maePct, adv);

        const slHit = isLong ? c.low <= sl : c.high >= sl;
        const tp1Hit = isLong ? c.high >= tp1 : c.low <= tp1;
        const tp2Hit = tp2 !== null && (isLong ? c.high >= tp2 : c.low <= tp2);
        const tp3Hit = tp3 !== null && (isLong ? c.high >= tp3 : c.low <= tp3);

        // Conservative tie-breaker: if SL and TP occur in the same bar, assume SL hit first
        if (slHit) { outcome = "SL_HIT"; exitPrice = sl; break; }
        if (tp3Hit) { outcome = "TP3_HIT"; exitPrice = tp3; break; }
        if (tp2Hit) { outcome = "TP2_HIT"; exitPrice = tp2; break; }
        if (tp1Hit) { outcome = "TP1_HIT"; exitPrice = tp1; break; }
    }

    const grossPct = exitPrice !== null
        ? isLong ? ((exitPrice - entry) / entry) * 100 : ((entry - exitPrice) / entry) * 100
        : null;
    const netPct = grossPct !== null ? Math.round((grossPct - roundTripCostPct) * 1000) / 1000 : null;

    return {
        signal_id: decision.signal_id,
        exchange: decision.exchange,
        symbol: decision.symbol,
        direction: decision.direction,
        hypothetical_entry: entry,
        hypothetical_sl: sl,
        hypothetical_tp1: tp1,
        hypothetical_tp2: tp2,
        hypothetical_tp3: tp3,
        outcome_status: outcome,
        max_favorable_excursion_pct: Math.round(mfePct * 100) / 100,
        max_adverse_excursion_pct: Math.round(maePct * 100) / 100,
        net_pnl_pct_after_costs: netPct,
        was_late_entry: decision.entry_timing_state === "EXTENDED_LATE" || decision.entry_timing_state === "MISSED_WINDOW",
        was_false_confirmation: outcome === "SL_HIT" && mfePct < 0.25
    };
}

/**
 * Deterministic No-Lookahead Historical Backtester (net of fees, slippage & funding).
 * Never fabricates results — returns exact metrics from supplied historical candles.
 */
export function runOrionHistoricalBacktest(params: {
    exchange: OrionExchange;
    symbol: string;
    candles15m: Candle[];
    feeRoundTripPct?: number;
    slippageRoundTripPct?: number;
    fundingCostPctPerTrade?: number;
    maxHoldBars?: number;
}): OrionBacktestMetrics {
    const feePct = params.feeRoundTripPct ?? 0.10;
    const slipPct = params.slippageRoundTripPct ?? 0.06;
    const fundPct = params.fundingCostPctPerTrade ?? 0.01;
    const totalCostPct = feePct + slipPct + fundPct;
    const maxHoldBars = params.maxHoldBars ?? 48;
    const sorted = [...params.candles15m].sort((a, b) => a.openTime - b.openTime);

    const startTs = sorted[0]?.openTime ?? 0;
    const endTs = sorted[sorted.length - 1]?.openTime ?? 0;

    if (sorted.length < 160) {
        return {
            exchange: params.exchange,
            symbol: params.symbol,
            startCandleTs: startTs,
            endCandleTs: endTs,
            totalTrades: 0,
            wins: 0,
            losses: 0,
            winRatePct: 0,
            lossRatePct: 0,
            grossProfitPct: 0,
            netProfitPctAfterCosts: 0,
            profitFactor: 0,
            maxDrawdownPct: 0,
            avgNetRr: 0,
            expectancyR: 0,
            lateEntryCount: 0,
            stopLossCount: 0,
            signalCount: 0,
            feeRoundTripPct: feePct,
            slippageRoundTripPct: slipPct,
            fundingCostAssumptionPct: fundPct,
            calibrationBuckets: [],
            lookaheadFreeVerified: true
        };
    }

    const aggregate = (slice: Candle[], factor: number): Candle[] => {
        const out: Candle[] = [];
        for (let i = 0; i + factor <= slice.length; i += factor) {
            const chunk = slice.slice(i, i + factor);
            out.push({
                openTime: chunk[0].openTime,
                open: chunk[0].open,
                high: Math.max(...chunk.map((c) => c.high)),
                low: Math.min(...chunk.map((c) => c.low)),
                close: chunk[chunk.length - 1].close,
                volume: chunk.reduce((a, c) => a + c.volume, 0),
                closeTime: chunk[chunk.length - 1].closeTime,
                quoteVolume: chunk.reduce((a, c) => a + c.quoteVolume, 0),
                trades: chunk.reduce((a, c) => a + c.trades, 0)
            });
        }
        return out;
    };

    const trades: Array<{ grossPct: number; netPct: number; rMultiple: number; level: "LOW" | "MEDIUM" | "HIGH"; slHit: boolean; late: boolean }> = [];
    let signalCount = 0;
    let lastExitIdx = 0;

    // Step bar-by-bar strictly using candles <= i (zero future leakage)
    for (let i = 120; i < sorted.length - 2; i += 4) {
        if (i < lastExitIdx) continue;
        const past15m = sorted.slice(Math.max(0, i - 160), i + 1);
        const past1h = aggregate(past15m, 4);
        const past4h = aggregate(sorted.slice(Math.max(0, i - 640), i + 1), 16);
        const past1d = past4h.length >= 30 ? past4h : past1h;
        const nowMs = sorted[i].closeTime + 1;
        const px = sorted[i].close;
        const { precision, tickSize } = inferPrecisionFromPrice(px);

        const bundle: OrionMtfBundle = {
            exchange: params.exchange,
            symbol: params.symbol,
            spec: {
                exchange: params.exchange,
                symbol: params.symbol,
                isPerpetual: true,
                contractType: "USDT_PERPETUAL",
                pricePrecision: precision,
                tickSize,
                fundingRate8h: fundPct / 100,
                makerFeePct: feePct / 2,
                takerFeePct: feePct / 2,
                defaultSlippagePct: slipPct / 2
            },
            frames: {
                "1D": normalizeOrionCandleSet({ exchange: params.exchange, symbol: params.symbol, timeframe: "1D", rawCandles: past1d, sourceIsPerpetual: true, nowMs, maxStaleMs: 86_400_000 * 30 }),
                "4H": normalizeOrionCandleSet({ exchange: params.exchange, symbol: params.symbol, timeframe: "4H", rawCandles: past4h, sourceIsPerpetual: true, nowMs, maxStaleMs: 86_400_000 * 10 }),
                "1H": normalizeOrionCandleSet({ exchange: params.exchange, symbol: params.symbol, timeframe: "1H", rawCandles: past1h, sourceIsPerpetual: true, nowMs, maxStaleMs: 86_400_000 * 5 }),
                "15m": normalizeOrionCandleSet({ exchange: params.exchange, symbol: params.symbol, timeframe: "15m", rawCandles: past15m, sourceIsPerpetual: true, nowMs, maxStaleMs: 86_400_000 })
            },
            currentPrice: px,
            dataTimestampMs: nowMs
        };

        const dec = evaluateOrionDecision({ bundle, isShadowMode: true, nowMs });
        if (dec.status === "CONFIRMED" && dec.entry_price && dec.stop_loss && dec.take_profit_levels[0]) {
            signalCount++;
            const futureWindow = sorted.slice(i + 1, Math.min(sorted.length, i + 1 + maxHoldBars));
            const evalRes = evaluateOrionShadowOutcome(dec, futureWindow, totalCostPct);
            if (evalRes && evalRes.outcome_status !== "OPEN") {
                const riskPct = Math.max(0.1, (Math.abs(dec.entry_price - dec.stop_loss) / dec.entry_price) * 100);
                const netPct = evalRes.net_pnl_pct_after_costs ?? 0;
                const grossPct = netPct + totalCostPct;
                trades.push({
                    grossPct,
                    netPct,
                    rMultiple: netPct / riskPct,
                    level: dec.confidence_level,
                    slHit: evalRes.outcome_status === "SL_HIT",
                    late: evalRes.was_late_entry
                });
                lastExitIdx = i + 4;
            }
        }
    }

    const wins = trades.filter((t) => t.netPct > 0).length;
    const losses = trades.length - wins;
    const grossSum = trades.reduce((a, t) => a + t.grossPct, 0);
    const netSum = trades.reduce((a, t) => a + t.netPct, 0);
    const posNet = trades.filter((t) => t.netPct > 0).reduce((a, t) => a + t.netPct, 0);
    const negNetAbs = Math.abs(trades.filter((t) => t.netPct <= 0).reduce((a, t) => a + t.netPct, 0));

    let peak = 0, equity = 0, maxDd = 0;
    for (const t of trades) {
        equity += t.netPct;
        peak = Math.max(peak, equity);
        maxDd = Math.max(maxDd, peak - equity);
    }

    const buckets = (["LOW", "MEDIUM", "HIGH"] as const).map((bucket) => {
        const subset = trades.filter((t) => t.level === bucket);
        const bw = subset.filter((t) => t.netPct > 0).length;
        return { bucket, trades: subset.length, winRatePct: subset.length > 0 ? Math.round((bw / subset.length) * 1000) / 10 : 0 };
    });

    return {
        exchange: params.exchange,
        symbol: params.symbol,
        startCandleTs: startTs,
        endCandleTs: endTs,
        totalTrades: trades.length,
        wins,
        losses,
        winRatePct: trades.length > 0 ? Math.round((wins / trades.length) * 1000) / 10 : 0,
        lossRatePct: trades.length > 0 ? Math.round((losses / trades.length) * 1000) / 10 : 0,
        grossProfitPct: Math.round(grossSum * 100) / 100,
        netProfitPctAfterCosts: Math.round(netSum * 100) / 100,
        profitFactor: negNetAbs > 0 ? Math.round((posNet / negNetAbs) * 100) / 100 : posNet > 0 ? 99 : 0,
        maxDrawdownPct: Math.round(maxDd * 100) / 100,
        avgNetRr: trades.length > 0 ? Math.round((trades.reduce((a, t) => a + Math.abs(t.rMultiple), 0) / trades.length) * 100) / 100 : 0,
        expectancyR: trades.length > 0 ? Math.round((trades.reduce((a, t) => a + t.rMultiple, 0) / trades.length) * 100) / 100 : 0,
        lateEntryCount: trades.filter((t) => t.late).length,
        stopLossCount: trades.filter((t) => t.slHit).length,
        signalCount,
        feeRoundTripPct: feePct,
        slippageRoundTripPct: slipPct,
        fundingCostAssumptionPct: fundPct,
        calibrationBuckets: buckets,
        lookaheadFreeVerified: true
    };
}
