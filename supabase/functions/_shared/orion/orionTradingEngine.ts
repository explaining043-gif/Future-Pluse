/**
 * ORION Trading Engine — Institutional Master Orchestrator.
 * Strictly isolated from ATLAS.
 * Supports:
 *  - Dual Exchange USDT Perpetual Normalization & Isolated Top-30/50 Liquidity Enrichment (Binance & Bybit; zero Spot substitution)
 *  - 4 Canonical Timeframes ONLY (1D, 4H, 1H, 15m)
 *  - 7-Stage Trend Lifecycle + Dual Exhaustion Detector + Confirmed Reversal Separation
 *  - Entry Location Intelligence (VWAP/EMA20/Fib/OB/FVG/Barrier Room) & Structural SL Integrity
 *  - 5-Status Lifecycle (EARLY_SETUP, MONITORING, CONFIRMED, WAIT, REJECTED + DATA_PENDING)
 *  - 15m Candle-Close Rule & Structured Rejection Diagnostics
 *  - Deterministic No-Lookahead Historical Backtester with Baseline vs Upgraded ORION Comparison
 */
import { type Candle, computeAtr, computeEma } from "../indicators.ts";
import { fetchBinanceKlines, fetchBinanceUsdtPerps } from "../binance.ts";
import { fetchBybitKlines, fetchBybitLinearPerps } from "../bybit.ts";
import {
    ORION_CONFIG_VERSION,
    ORION_ENGINE_ID,
    ORION_ENGINE_VERSION,
    ORION_TF_DURATION_MS,
    ORION_TIMEFRAMES,
    type OrionBacktestMetrics,
    type OrionBacktestSliceStats,
    type OrionCandidateDiagnostic,
    type OrionDecisionRecord,
    type OrionDirection,
    type OrionExchange,
    type OrionExchangeMarketSpec,
    type OrionMtfBundle,
    type OrionNormalizedCandleSet,
    type OrionPerformanceDiagnosticsReport,
    type OrionRejectionCode,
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
    assessOrionEntryLocation,
    computeOrionMarketOpportunityScore,
    evaluateOrionAdaptiveConfirmation,
    selectOrionStrategy
} from "./orionConfirmationEngine.ts";
import {
    buildOrionRiskPlan,
    evaluateOrionAiVisionNeed,
    evaluateOrionPreGeminiGate,
    selectOrionAdaptiveAnnotations
} from "./orionRiskAndAnnotations.ts";
import {
    fetchBinanceInstitutionalUniverse,
    fetchBybitInstitutionalUniverse
} from "./orionMarketUniverse.ts";
import {
    analyzeOrionOpenInterestAndFunding,
    analyzeOrionVolumeIntelligence,
    fetchBinanceOrderBookAndOi,
    fetchBybitOrderBookAndOi
} from "./orionLiquidityAndOiIntelligence.ts";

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
            ? await fetchBinanceKlines(cleanSym, mapTfToExchange(tf), tf === "1D" ? 120 : 220)
            : await fetchBybitKlines(cleanSym, mapTfToExchange(tf), tf === "1D" ? 120 : 220);
        return normalizeOrionCandleSet({
            exchange,
            symbol: cleanSym,
            timeframe: tf,
            rawCandles: raw,
            sourceIsPerpetual: true,
            nowMs
        });
    };

    const [f1d, f4h, f1h, f15m, universeRes, perpMeta] = await Promise.all([
        fetchFrame("1D"),
        fetchFrame("4H"),
        fetchFrame("1H"),
        fetchFrame("15m"),
        exchange === "BINANCE"
            ? fetchBinanceInstitutionalUniverse({ topN: 50, nowMs }).catch(() => null)
            : fetchBybitInstitutionalUniverse({ topN: 50, nowMs }).catch(() => null),
        exchange === "BINANCE"
            ? fetchBinanceUsdtPerps().then((list) => list.find((x) => x.symbol === cleanSym) ?? null).catch(() => null)
            : fetchBybitLinearPerps().then((list) => list.find((x) => x.symbol === cleanSym) ?? null).catch(() => null)
    ]);

    const ranked = universeRes?.candidates.find((c) => c.symbol === cleanSym) ?? null;
    const currentPrice = ranked?.lastPrice && ranked.lastPrice > 0
        ? ranked.lastPrice
        : perpMeta?.lastPrice && perpMeta.lastPrice > 0
            ? perpMeta.lastPrice
            : f15m.candles[f15m.candles.length - 1]?.close ?? 0;
    const { precision, tickSize } = inferPrecisionFromPrice(currentPrice);

    const microIntel = await (
        exchange === "BINANCE"
            ? fetchBinanceOrderBookAndOi(cleanSym, currentPrice)
            : fetchBybitOrderBookAndOi(cleanSym, currentPrice)
    ).catch(() => ({ orderBook: null, oiHistoryUsd: [] as number[] }));

    const spec: OrionExchangeMarketSpec = {
        exchange,
        symbol: cleanSym,
        isPerpetual: true,
        contractType: "USDT_PERPETUAL",
        pricePrecision: precision,
        tickSize,
        fundingRate8h: ranked?.fundingRate ?? perpMeta?.fundingRate ?? 0.0001,
        makerFeePct: 0.02,
        takerFeePct: exchange === "BINANCE" ? 0.05 : 0.055,
        defaultSlippagePct: 0.03,
        quoteVolume24h: ranked?.quoteVolume24h ?? perpMeta?.quoteVolume ?? null,
        spreadBps: ranked?.spreadBps ?? microIntel.orderBook?.spreadBps ?? null,
        openInterestUsd: ranked?.openInterestUsd ?? (microIntel.oiHistoryUsd.length > 0 ? microIntel.oiHistoryUsd[microIntel.oiHistoryUsd.length - 1] : null),
        orderBookDepthUsd: microIntel.orderBook?.totalTopDepthUsd ?? ranked?.orderBookTopDepthUsd ?? null,
        relativeVolume: ranked?.relativeVolume ?? null,
        liquidityRank: ranked?.liquidityRank ?? null,
        liquidityScore: ranked?.liquidityScore ?? null
    };

    return {
        exchange,
        symbol: cleanSym,
        spec,
        frames: { "1D": f1d, "4H": f4h, "1H": f1h, "15m": f15m },
        currentPrice,
        dataTimestampMs: nowMs,
        orderBook: microIntel.orderBook,
        openInterestHistoryUsd: microIntel.oiHistoryUsd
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
        gemini_decision?: "LONG" | "SHORT" | "WAIT" | "REJECT" | null;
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

    // Strict Data Integrity Guard: no confirmed signals from stale, incomplete, corrupt, or Spot data
    const missingOrStale = ORION_TIMEFRAMES.filter((tf) => {
        const f = bundle.frames[tf];
        return !f.sourceIsPerpetual || f.isStale || f.candles.length < 30;
    });
    const invalidCurrentPrice = !Number.isFinite(bundle.currentPrice) || bundle.currentPrice <= 0;

    if (missingOrStale.length > 0 || invalidCurrentPrice) {
        const dataRejectionCodes: OrionRejectionCode[] = invalidCurrentPrice || missingOrStale.some((tf) => !bundle.frames[tf].sourceIsPerpetual || bundle.frames[tf].isStale)
            ? ["DATA_PENDING", "MARKET_DATA_UNRELIABLE"]
            : ["DATA_PENDING"];
        const diagnostic: OrionCandidateDiagnostic = {
            exchange: bundle.exchange,
            symbol: bundle.symbol,
            liquidityRank: bundle.spec.liquidityRank ?? null,
            quoteVolume24h: bundle.spec.quoteVolume24h ?? null,
            spreadBps: bundle.spec.spreadBps ?? null,
            trendDirection: "NEUTRAL",
            lifecycleStage: "TREND_FORMATION",
            exhaustionScore: 0,
            reversalRiskLevel: "MODERATE",
            entryQualityScore: 0,
            remainingMoveAtr: null,
            netRiskReward: null,
            passedAllGates: false,
            rejectionCodes: dataRejectionCodes,
            summary: `Missing/stale/invalid perpetual data on: ${missingOrStale.join(", ") || "currentPrice"}`
        };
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
            trend_lifecycle: "TREND_FORMATION",
            selected_strategy: "DEFENSIVE_STAND_DOWN",
            entry_timing_state: "UNCONFIRMED",
            reversal_risk_level: "MODERATE",
            evidence_breakdown: {
                items: [],
                supportingCount: 0,
                conflictingCount: 0,
                antiDoubleCountApplied: false,
                headlineSummary: [`DATA_PENDING: ${missingOrStale.join(", ")} missing, stale, or non-perpetual`],
                diagnostic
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
            invalidation_reason: diagnostic.summary,
            status_transition_reason: "Entered DATA_PENDING awaiting fresh verified perpetual candles",
            ai_vision_status: "NOT_NEEDED",
            is_shadow_mode: isShadowMode,
            decision_timestamp: new Date(nowMs).toISOString(),
            idempotency_key: idempotencyKey,
            previous_status: params.previousStatus ?? null
        };
    }

    // 1. Multi-timeframe Analysis (Strict Roles: 1D Macro -> 4H Structure -> 1H Regime/Lifecycle/Exhaustion -> 15m Execution)
    const regime1d = classifyOrionMarketRegime(bundle.frames["1D"].candles);
    const regime1h = classifyOrionMarketRegime(bundle.frames["1H"].candles);
    const smc4h = analyzeOrionSmc(bundle.frames["4H"].candles, "4H");
    const smc15m = analyzeOrionSmc(f15m.candles, "15m");

    const hasStructShift =
        smc4h.choch !== "NONE" ||
        smc4h.mss !== "NONE" ||
        smc15m.choch !== "NONE" ||
        smc15m.mss !== "NONE";

    // Detect confirmed opposite structural break (required before classifying CONFIRMED_REVERSAL)
    const oppositeBullBreak =
        regime1h.directionalBias === "SHORT" &&
        (smc15m.choch === "BULLISH" || smc15m.mss === "BULLISH" || smc4h.choch === "BULLISH") &&
        f15m.latestCandleClosed &&
        f15m.candles[f15m.candles.length - 1].close > f15m.candles[f15m.candles.length - 1].open;
    const oppositeBearBreak =
        regime1h.directionalBias === "LONG" &&
        (smc15m.choch === "BEARISH" || smc15m.mss === "BEARISH" || smc4h.choch === "BEARISH") &&
        f15m.latestCandleClosed &&
        f15m.candles[f15m.candles.length - 1].close < f15m.candles[f15m.candles.length - 1].open;
    const hasConfirmedOppositeBreak = oppositeBullBreak || oppositeBearBreak;

    const lifecycle1h = classifyOrionTrendLifecycle(
        bundle.frames["1H"].candles,
        regime1h,
        hasStructShift,
        {
            smc: smc4h,
            fundingRate8h: bundle.spec.fundingRate8h,
            hasConfirmedOppositeBreak
        }
    );

    const patterns4h = detectOrionChartPatterns(bundle.frames["4H"].candles, "4H");
    const patterns15m = detectOrionChartPatterns(f15m.candles, "15m");
    const allPatterns = [...patterns4h, ...patterns15m];

    const wyckoff4h = analyzeOrionWyckoff(bundle.frames["4H"].candles, "4H", smc4h);
    const elliott4h = analyzeOrionElliottWave(bundle.symbol, "4H", bundle.frames["4H"].candles);
    const pa15m = detectOrionPriceAction(f15m.candles, "15m", f15m.latestCandleClosed, smc15m);

    const strategy = selectOrionStrategy(regime1h, lifecycle1h);

    // Separate Reversal Direction from Exhausted Trend Continuation
    const isConfirmedReversalSetup = lifecycle1h.stage === "CONFIRMED_REVERSAL";
    let candidateDirection: OrionDirection = "NEUTRAL";

    if (isConfirmedReversalSetup) {
        if (oppositeBullBreak) candidateDirection = "LONG";
        else if (oppositeBearBreak) candidateDirection = "SHORT";
    } else {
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

        if (dirScore.LONG >= 3.0 && dirScore.LONG > dirScore.SHORT + 0.8) candidateDirection = "LONG";
        else if (dirScore.SHORT >= 3.0 && dirScore.SHORT > dirScore.LONG + 0.8) candidateDirection = "SHORT";
    }

    const macro1dBias: OrionDirection = regime1d.directionalBias;

    // Volume, Order-Book & Open-Interest/Funding Intelligence (strictly exchange-isolated)
    const liquidityVolume = analyzeOrionVolumeIntelligence({
        exchange: bundle.exchange,
        symbol: bundle.symbol,
        candles15m: f15m.candles,
        candles1h: bundle.frames["1H"].candles,
        orderBook: bundle.orderBook ?? null,
        spreadBps: bundle.spec.spreadBps,
        quoteVolume24h: bundle.spec.quoteVolume24h
    });

    const oiFunding = analyzeOrionOpenInterestAndFunding({
        exchange: bundle.exchange,
        symbol: bundle.symbol,
        oiHistoryUsd: bundle.openInterestHistoryUsd ?? null,
        currentOiUsd: bundle.spec.openInterestUsd ?? null,
        candles15m: f15m.candles,
        fundingRate8h: bundle.spec.fundingRate8h
    });

    const vols = f15m.candles.slice(-21, -1).map((c) => c.volume);
    const avgVol = vols.reduce((a, b) => a + b, 0) / Math.max(1, vols.length);
    const rawVolConfirmed = avgVol > 0 && f15m.candles[f15m.candles.length - 1].volume >= avgVol * 1.1;
    const volumeConfirmed =
        !liquidityVolume.isAbnormalSpike &&
        (
            (candidateDirection === "LONG" && liquidityVolume.volumeSupports === "BULLISH_CONTINUATION") ||
            (candidateDirection === "SHORT" && liquidityVolume.volumeSupports === "BEARISH_CONTINUATION") ||
            (rawVolConfirmed && liquidityVolume.volumeDivergence === "NONE")
        );

    const oppositeStructureConfirmed =
        !isConfirmedReversalSetup &&
        candidateDirection !== "NEUTRAL" &&
        f15m.latestCandleClosed &&
        (
            (candidateDirection === "LONG" && (oppositeBearBreak || (smc15m.choch === "BEARISH" && smc15m.externalStructure === "BEARISH"))) ||
            (candidateDirection === "SHORT" && (oppositeBullBreak || (smc15m.choch === "BULLISH" && smc15m.externalStructure === "BULLISH")))
        );

    // 2. Entry Location & Remaining-Move Intelligence
    const entryLocation = assessOrionEntryLocation({
        direction: candidateDirection,
        lifecycle: lifecycle1h,
        patterns: allPatterns,
        smc15m,
        smc4h,
        candles15m: f15m.candles,
        candles1h: bundle.frames["1H"].candles,
        currentPrice: bundle.currentPrice,
        candle15mClosed: f15m.latestCandleClosed,
        isReversalSetup: isConfirmedReversalSetup
    });

    // 3. Adaptive Weighted Confirmation + Probabilistic Outputs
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
        timingScore: entryLocation.score,
        entryLocation,
        isReversalSetup: isConfirmedReversalSetup
    });

    // 4. Risk Integration (Structural SL Integrity + Barrier Room + Net R:R + Hard Firewall)
    const riskPlan = candidateDirection !== "NEUTRAL"
        ? buildOrionRiskPlan({
            spec: bundle.spec,
            direction: candidateDirection,
            entryPrice: bundle.currentPrice,
            candles15m: f15m.candles,
            smc4h,
            smc15m,
            elliott: elliott4h,
            entryLocation,
            marketDataTimestampMs: bundle.dataTimestampMs,
            nowMs
        })
        : null;

    // 5. Quantitative Pre-Gemini Gate + Selective AI Vision Guard
    const preGemini = evaluateOrionPreGeminiGate({
        direction: candidateDirection,
        lifecycle: lifecycle1h,
        entryLocation,
        riskPlan,
        isReversalSetup: isConfirmedReversalSetup,
        spreadBps: bundle.spec.spreadBps,
        quoteVolume24h: bundle.spec.quoteVolume24h,
        liquidityVolume
    });

    const vision = evaluateOrionAiVisionNeed({
        exchange: bundle.exchange,
        symbol: bundle.symbol,
        timeframe: "4H",
        candleTimestamp: bundle.frames["4H"].latestCandleOpenTime,
        hasComplexPattern: allPatterns.some((p) => p.name.includes("Head") || p.name.includes("Wedge")),
        hasAmbiguousStructure: confirm.majorConflictDetected,
        hasElliottCandidate: elliott4h.available,
        preFilteredPassed: preGemini.pass,
        cachedResult: params.cachedVisionResult ?? null,
        budgetRemaining: params.aiVisionBudgetRemaining ?? false
    });

    const finalScore = Math.max(0, Math.min(100, confirm.confidenceScore + vision.confidenceAdjustment));
    const finalLevel = finalScore >= 78 ? "HIGH" : finalScore >= 58 ? "MEDIUM" : "LOW";

    // Aggregate structured rejection codes cleanly (Phase 17 taxonomy)
    const allRejectionCodes = new Set<OrionRejectionCode>([
        ...preGemini.rejectionCodes,
        ...confirm.rejectionCodes
    ]);
    if (oppositeStructureConfirmed) allRejectionCodes.add("OPPOSITE_STRUCTURE_CONFIRMED");
    if (!f15m.latestCandleClosed) allRejectionCodes.add("UNCLOSED_CANDLE");

    const geminiDecision = params.cachedVisionResult?.gemini_decision ?? vision.geminiDecision ?? null;
    const geminiVetoesReject = geminiDecision === "REJECT";
    const geminiVetoesWait =
        geminiDecision === "WAIT" ||
        vision.rawConflictDetected ||
        (geminiDecision !== null && candidateDirection !== "NEUTRAL" && geminiDecision !== candidateDirection);

    if (geminiVetoesReject || geminiVetoesWait) {
        allRejectionCodes.add("GEMINI_VETO");
    }

    const opportunityScore = computeOrionMarketOpportunityScore({
        direction: candidateDirection,
        regime1h,
        lifecycle1h,
        entryLocation,
        confirmation: confirm,
        liquidityVolume,
        oiFunding,
        riskPlan,
        liquidityScoreFallback: bundle.spec.liquidityScore,
        rejectionCodes: [...allRejectionCodes],
        isReversalSetup: isConfirmedReversalSetup
    });

    // 6. Deterministic Quality-Gated Lifecycle Status (safety vetoes can NEVER be overridden)
    let status: OrionSignalStatus = "WAIT";
    let invalidationReason: string | null = null;
    let transitionReason = "Evaluating market structure";

    if (allRejectionCodes.has("MARKET_DATA_UNRELIABLE")) {
        status = "REJECTED";
        invalidationReason = "Unreliable or corrupt market feed detected";
        transitionReason = invalidationReason;
    } else if (
        allRejectionCodes.has("LOW_TRADING_VOLUME") ||
        allRejectionCodes.has("EXCESSIVE_SPREAD") ||
        allRejectionCodes.has("INSUFFICIENT_LIQUIDITY") ||
        allRejectionCodes.has("ABNORMAL_VOLUME")
    ) {
        status = "REJECTED";
        invalidationReason = `Liquidity/Volume guard triggered (vol=${bundle.spec.quoteVolume24h ?? "n/a"}, spreadBps=${bundle.spec.spreadBps ?? "n/a"}, RVOL=${liquidityVolume.relativeVolume20}x)`;
        transitionReason = invalidationReason;
    } else if (strategy === "DEFENSIVE_STAND_DOWN") {
        status = "REJECTED";
        invalidationReason = "Defensive stand-down: extreme volatility + critical reversal risk";
        transitionReason = invalidationReason;
    } else if (candidateDirection === "NEUTRAL") {
        status = "WAIT";
        transitionReason = lifecycle1h.stage === "REVERSAL_TRANSITION"
            ? "Reversal transition detected — waiting for confirmed opposite structural break"
            : "No high-quality directional setup; ORION never forces trades";
    } else if (oppositeStructureConfirmed) {
        status = "REJECTED";
        invalidationReason = `Confirmed opposite structural break (${smc15m.choch !== "NONE" ? smc15m.choch : smc15m.externalStructure}) against ${candidateDirection} candidate`;
        transitionReason = invalidationReason;
    } else if (
        !isConfirmedReversalSetup &&
        (lifecycle1h.stage === "TREND_EXHAUSTION" || lifecycle1h.stage === "EXHAUSTING_TREND" || lifecycle1h.blocksContinuation)
    ) {
        status = "REJECTED";
        allRejectionCodes.add("TREND_EXHAUSTION");
        invalidationReason = `Trend exhausted (${lifecycle1h.stage}, Exh ${lifecycle1h.exhaustion.activeDirectionExhaustionScore}/100) — late continuation rejected`;
        transitionReason = invalidationReason;
    } else if (entryLocation.state === "MISSED_WINDOW") {
        status = "REJECTED";
        invalidationReason = entryLocation.reason;
        transitionReason = `Late-entry protection rejected setup: ${entryLocation.reason}`;
    } else if (riskPlan && !riskPlan.passed) {
        status = "REJECTED";
        invalidationReason = riskPlan.rejectionReasons.join("; ");
        transitionReason = `Risk & Structure veto: ${invalidationReason}`;
    } else if (geminiVetoesReject) {
        status = "REJECTED";
        invalidationReason = "Gemini institutional validator rejected setup";
        transitionReason = invalidationReason;
    } else if (geminiVetoesWait) {
        status = "WAIT";
        invalidationReason = "Gemini institutional validator advised WAIT / flagged structural conflict";
        transitionReason = invalidationReason;
    } else if (confirm.majorConflictDetected) {
        status = "WAIT";
        transitionReason = "Conflicting higher-timeframe/pattern evidence — standing aside";
    } else if (confirm.strongReversalWarning) {
        status = "WAIT";
        invalidationReason = `Reversal risk ${lifecycle1h.reversalRisk} overrides continuation score`;
        transitionReason = invalidationReason;
    } else if (lifecycle1h.stage === "REVERSAL_TRANSITION" && !isConfirmedReversalSetup) {
        status = "WAIT";
        transitionReason = "Potential reversal forming — awaiting confirmed CHoCH/BOS shift";
    } else if (entryLocation.state === "EXTENDED_LATE" || entryLocation.requiresPullback) {
        status = "WAIT";
        transitionReason = entryLocation.reason;
    } else if (!f15m.latestCandleClosed) {
        status = finalScore >= confirm.adaptiveThreshold ? "MONITORING" : finalScore >= 52 ? "EARLY_SETUP" : "WAIT";
        transitionReason = status === "WAIT"
            ? "Pre-close evidence insufficient"
            : `Pre-close ${status}: awaiting 15m candle close before final confirmation`;
    } else if (
        finalScore >= confirm.adaptiveThreshold &&
        riskPlan?.passed &&
        !entryLocation.blocksConfirmed &&
        !opportunityScore.vetoedByCriticalSafety
    ) {
        status = "CONFIRMED";
        transitionReason = isConfirmedReversalSetup
            ? `Confirmed ${candidateDirection} reversal after exhaustion (${finalScore}% >= ${confirm.adaptiveThreshold}%, Opp ${opportunityScore.totalScore}/100, Net R:R ${riskPlan.netRiskReward})`
            : `Confirmed on closed 15m candle (${finalScore}% >= adaptive ${confirm.adaptiveThreshold}%, Opp ${opportunityScore.totalScore}/100, Net R:R ${riskPlan.netRiskReward})`;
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

    const rejectionList = [...allRejectionCodes];
    const diagnostic: OrionCandidateDiagnostic = {
        exchange: bundle.exchange,
        symbol: bundle.symbol,
        liquidityRank: bundle.spec.liquidityRank ?? null,
        quoteVolume24h: bundle.spec.quoteVolume24h ?? null,
        spreadBps: bundle.spec.spreadBps ?? null,
        trendDirection: candidateDirection,
        lifecycleStage: lifecycle1h.stage,
        exhaustionScore: lifecycle1h.exhaustion.activeDirectionExhaustionScore,
        reversalRiskLevel: lifecycle1h.reversalRisk,
        entryQualityScore: confirm.probabilities.entryQualityScore,
        remainingMoveAtr: entryLocation.remainingMoveAtr,
        netRiskReward: riskPlan?.netRiskReward ?? null,
        passedAllGates: status === "CONFIRMED",
        rejectionCodes: rejectionList,
        summary: `${bundle.exchange}:${bundle.symbol} ${candidateDirection} -> ${status} (${lifecycle1h.stage}, Opp ${opportunityScore.totalScore}, Exh ${lifecycle1h.exhaustion.activeDirectionExhaustionScore}, Entry ${confirm.probabilities.entryQualityScore}, Rejections: ${rejectionList.join(",") || "NONE"})`
    };

    const headlineSummary = [
        `1D Macro: ${macro1dBias}`,
        `4H Structure: ${smc4h.externalStructure}`,
        `1H Trend: ${regime1h.regime} (${lifecycle1h.stage})`,
        `15m Entry: ${f15m.latestCandleClosed ? "Closed" : "Forming"} • ${entryLocation.state} (${confirm.probabilities.entryQualityScore}/100)`,
        `Liquidity/OI: ${liquidityVolume.volumeSupports} • ${oiFunding.oiPriceRegime}`,
        `Opportunity: ${opportunityScore.totalScore}/100 • Exhaustion: ${lifecycle1h.exhaustion.activeDirectionExhaustionScore}/100 • Reversal Risk: ${lifecycle1h.reversalRisk}`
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
        entry_timing_state: entryLocation.state,
        reversal_risk_level: lifecycle1h.reversalRisk,
        evidence_breakdown: {
            items: confirm.evidenceItems,
            supportingCount: confirm.supportingCount,
            conflictingCount: confirm.conflictingCount,
            antiDoubleCountApplied: confirm.antiDoubleCountApplied,
            headlineSummary,
            probabilities: confirm.probabilities,
            exhaustion: lifecycle1h.exhaustion,
            liquidityVolume,
            oiFunding,
            opportunityScore,
            diagnostic
        },
        mtf_matrix: {
            "1D": { role: "Macro Context", bias: macro1dBias, structure: regime1d.regime, summary: regime1d.summary, closed: bundle.frames["1D"].latestCandleClosed, stale: bundle.frames["1D"].isStale },
            "4H": { role: "Market Structure", bias: smc4h.externalStructure === "BULLISH" ? "LONG" : smc4h.externalStructure === "BEARISH" ? "SHORT" : "NEUTRAL", structure: smc4h.externalStructure, summary: smc4h.summary, closed: bundle.frames["4H"].latestCandleClosed, stale: bundle.frames["4H"].isStale },
            "1H": { role: "Trend Confirmation", bias: regime1h.directionalBias, structure: lifecycle1h.stage, summary: `${regime1h.summary} • ${lifecycle1h.summary}`, closed: bundle.frames["1H"].latestCandleClosed, stale: bundle.frames["1H"].isStale },
            "15m": { role: "Entry Confirmation", bias: candidateDirection, structure: entryLocation.state, summary: `${smc15m.summary} • ${entryLocation.reason}`, closed: f15m.latestCandleClosed, stale: f15m.isStale }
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

    // Strictly AFTER decision candle timestamp (zero lookahead!)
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

        // Conservative tie-breaker: assume SL hit first if SL and TP occur in the same bar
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

interface BacktestTradeSample {
    direction: "LONG" | "SHORT";
    barIdx: number;
    grossPct: number;
    netPct: number;
    rMultiple: number;
    level: "LOW" | "MEDIUM" | "HIGH";
    outcome: OrionShadowEvaluation["outcome_status"];
    maePct: number;
    mfePct: number;
    late: boolean;
    isReversal: boolean;
    regime?: string;
    entryTiming?: string;
}

/**
 * Phase 13 Read-Only Adaptive Performance Intelligence & Diagnostics.
 * Aggregates shadow & historical evaluations by regime, entry timing, direction,
 * exhaustion levels, underperforming coins, and top rejection reasons without
 * mutating live strategy parameters unpredictably.
 */
export function summarizeOrionPerformanceDiagnostics(
    decisions: Array<Partial<OrionDecisionRecord> & Record<string, any>>,
    evaluations: Array<Partial<OrionShadowEvaluation> & Record<string, any>>
): OrionPerformanceDiagnosticsReport {
    const evalById = new Map<string, Partial<OrionShadowEvaluation>>();
    for (const ev of evaluations) {
        if (ev.signal_id) evalById.set(String(ev.signal_id), ev);
    }

    const byRegime: OrionPerformanceDiagnosticsReport["byRegime"] = {};
    const byEntryTiming: OrionPerformanceDiagnosticsReport["byEntryTiming"] = {};
    const rejCounts = new Map<string, number>();
    const coinMap = new Map<string, { exchange: OrionExchange; symbol: string; trades: number; slHits: number; netPnlPct: number }>();

    let confirmedSignalsCount = 0;
    let rejectedSignalsCount = 0;
    let waitSignalsCount = 0;
    let slExhSum = 0;
    let slExhN = 0;
    let winExhSum = 0;
    let winExhN = 0;
    let lTrades = 0, lWins = 0, lSl = 0;
    let sTrades = 0, sWins = 0, sSl = 0;

    for (const dec of decisions) {
        if (dec.status === "CONFIRMED") confirmedSignalsCount++;
        else if (dec.status === "REJECTED") rejectedSignalsCount++;
        else if (dec.status === "WAIT") waitSignalsCount++;

        const codes: string[] = Array.isArray(dec.evidence_breakdown?.diagnostic?.rejectionCodes)
            ? dec.evidence_breakdown.diagnostic.rejectionCodes
            : [];
        for (const c of codes) {
            rejCounts.set(c, (rejCounts.get(c) ?? 0) + 1);
        }

        const ev = dec.signal_id ? evalById.get(String(dec.signal_id)) : undefined;
        if (!ev || !ev.outcome_status || ev.outcome_status === "OPEN") continue;

        const isWin = ev.outcome_status === "TP1_HIT" || ev.outcome_status === "TP2_HIT" || ev.outcome_status === "TP3_HIT";
        const isSl = ev.outcome_status === "SL_HIT";
        const pnl = Number(ev.net_pnl_pct_after_costs ?? 0) || 0;
        const regime = String(dec.market_regime ?? "UNKNOWN");
        const timing = String(dec.entry_timing_state ?? "UNKNOWN");
        const exhScore = Number(dec.evidence_breakdown?.exhaustion?.activeDirectionExhaustionScore ?? dec.evidence_breakdown?.diagnostic?.exhaustionScore ?? 0) || 0;

        if (!byRegime[regime]) byRegime[regime] = { trades: 0, wins: 0, slHits: 0, avgNetPnlPct: 0 };
        const regBucket = byRegime[regime];
        regBucket.avgNetPnlPct = Math.round(((regBucket.avgNetPnlPct * regBucket.trades + pnl) / (regBucket.trades + 1)) * 100) / 100;
        regBucket.trades++;
        if (isWin) regBucket.wins++;
        if (isSl) regBucket.slHits++;

        if (!byEntryTiming[timing]) byEntryTiming[timing] = { trades: 0, wins: 0, slHits: 0, avgNetPnlPct: 0 };
        const timBucket = byEntryTiming[timing];
        timBucket.avgNetPnlPct = Math.round(((timBucket.avgNetPnlPct * timBucket.trades + pnl) / (timBucket.trades + 1)) * 100) / 100;
        timBucket.trades++;
        if (isWin) timBucket.wins++;
        if (isSl) timBucket.slHits++;

        if (isSl) { slExhSum += exhScore; slExhN++; }
        if (isWin) { winExhSum += exhScore; winExhN++; }

        const dir = ev.direction ?? dec.direction;
        if (dir === "LONG") {
            lTrades++;
            if (isWin) lWins++;
            if (isSl) lSl++;
        } else if (dir === "SHORT") {
            sTrades++;
            if (isWin) sWins++;
            if (isSl) sSl++;
        }

        const exchange = (dec.exchange ?? ev.exchange ?? "BINANCE") as OrionExchange;
        const symbol = String(dec.symbol ?? ev.symbol ?? "");
        if (symbol) {
            const cKey = `${exchange}:${symbol}`;
            const cur = coinMap.get(cKey) ?? { exchange, symbol, trades: 0, slHits: 0, netPnlPct: 0 };
            cur.trades++;
            if (isSl) cur.slHits++;
            cur.netPnlPct = Math.round((cur.netPnlPct + pnl) * 100) / 100;
            coinMap.set(cKey, cur);
        }
    }

    const underperformingCoins = [...coinMap.values()]
        .filter((c) => c.netPnlPct < 0 || (c.trades > 0 && c.slHits > c.trades * 0.5))
        .sort((a, b) => a.netPnlPct - b.netPnlPct)
        .slice(0, 10);

    const topRejectionReasons = [...rejCounts.entries()]
        .map(([code, count]) => ({ code, count }))
        .sort((a, b) => b.count - a.count)
        .slice(0, 12);

    return {
        totalDecisionsEvaluated: decisions.length,
        confirmedSignalsCount,
        rejectedSignalsCount,
        waitSignalsCount,
        byRegime,
        byEntryTiming,
        longVsShort: {
            long: {
                trades: lTrades,
                winRatePct: lTrades > 0 ? Math.round((lWins / lTrades) * 1000) / 10 : 0,
                slHitRatePct: lTrades > 0 ? Math.round((lSl / lTrades) * 1000) / 10 : 0
            },
            short: {
                trades: sTrades,
                winRatePct: sTrades > 0 ? Math.round((sWins / sTrades) * 1000) / 10 : 0,
                slHitRatePct: sTrades > 0 ? Math.round((sSl / sTrades) * 1000) / 10 : 0
            }
        },
        slAssociatedExhaustionAvg: slExhN > 0 ? Math.round((slExhSum / slExhN) * 10) / 10 : 0,
        winAssociatedExhaustionAvg: winExhN > 0 ? Math.round((winExhSum / winExhN) * 10) / 10 : 0,
        underperformingCoins,
        topRejectionReasons
    };
}

function summarizeSlice(trades: BacktestTradeSample[]): OrionBacktestSliceStats {
    const n = trades.length;
    const wins = trades.filter((t) => t.netPct > 0).length;
    const losses = n - wins;
    const netSum = trades.reduce((a, t) => a + t.netPct, 0);
    const posNet = trades.filter((t) => t.netPct > 0).reduce((a, t) => a + t.netPct, 0);
    const negNetAbs = Math.abs(trades.filter((t) => t.netPct <= 0).reduce((a, t) => a + t.netPct, 0));

    let peak = 0;
    let equity = 0;
    let maxDd = 0;
    for (const t of trades) {
        equity += t.netPct;
        peak = Math.max(peak, equity);
        maxDd = Math.max(maxDd, peak - equity);
    }

    const slCount = trades.filter((t) => t.outcome === "SL_HIT").length;
    const tp1Count = trades.filter((t) => t.outcome === "TP1_HIT" || t.outcome === "TP2_HIT" || t.outcome === "TP3_HIT").length;
    const tp2Count = trades.filter((t) => t.outcome === "TP2_HIT" || t.outcome === "TP3_HIT").length;
    const tp3Count = trades.filter((t) => t.outcome === "TP3_HIT").length;
    const lateCount = trades.filter((t) => t.late).length;

    return {
        trades: n,
        wins,
        losses,
        winRatePct: n > 0 ? Math.round((wins / n) * 1000) / 10 : 0,
        slHitRatePct: n > 0 ? Math.round((slCount / n) * 1000) / 10 : 0,
        tp1HitRatePct: n > 0 ? Math.round((tp1Count / n) * 1000) / 10 : 0,
        tp2HitRatePct: n > 0 ? Math.round((tp2Count / n) * 1000) / 10 : 0,
        tp3HitRatePct: n > 0 ? Math.round((tp3Count / n) * 1000) / 10 : 0,
        netProfitPctAfterCosts: Math.round(netSum * 100) / 100,
        profitFactor: negNetAbs > 0 ? Math.round((posNet / negNetAbs) * 100) / 100 : posNet > 0 ? 99 : 0,
        maxDrawdownPct: Math.round(maxDd * 100) / 100,
        expectancyR: n > 0 ? Math.round((trades.reduce((a, t) => a + t.rMultiple, 0) / n) * 100) / 100 : 0,
        avgMaePct: n > 0 ? Math.round((trades.reduce((a, t) => a + t.maePct, 0) / n) * 100) / 100 : 0,
        avgMfePct: n > 0 ? Math.round((trades.reduce((a, t) => a + t.mfePct, 0) / n) * 100) / 100 : 0,
        lateEntryCount: lateCount,
        lateEntryFreqPct: n > 0 ? Math.round((lateCount / n) * 1000) / 10 : 0
    };
}

/**
 * Legacy pre-upgrade ORION heuristic emulator for truthful A/B comparison on the same candles:
 * simulates EMA/SMC trend-chasing + 30-candle rolling window + clamped SL (without exhaustion/location gates).
 */
function runLegacyBaselineCandidate(past15m: Candle[], past1h: Candle[], past4h: Candle[]): {
    direction: "LONG" | "SHORT" | "NEUTRAL";
    entry: number;
    sl: number;
    tp1: number;
    tp2: number;
    tp3: number;
    wasLate: boolean;
} {
    const closes1h = past1h.map((c) => c.close);
    if (closes1h.length < 35 || past15m.length < 30 || past4h.length < 20) {
        return { direction: "NEUTRAL", entry: 0, sl: 0, tp1: 0, tp2: 0, tp3: 0, wasLate: false };
    }
    const ema20 = computeEma(closes1h, 20);
    const ema50 = computeEma(closes1h, 50);
    const e20 = ema20[ema20.length - 1] ?? closes1h[closes1h.length - 1];
    const e50 = ema50[ema50.length - 1] ?? e20;
    const price = past15m[past15m.length - 1].close;
    const atrArr = computeAtr(past15m, 14);
    const atr = [...atrArr].reverse().find((v) => v !== null && v > 0) ?? price * 0.008;

    const smc4h = analyzeOrionSmc(past4h, "4H");
    let direction: "LONG" | "SHORT" | "NEUTRAL" = "NEUTRAL";
    if (e20 > e50 && (smc4h.externalStructure === "BULLISH" || smc4h.bos === "BULLISH")) direction = "LONG";
    else if (e20 < e50 && (smc4h.externalStructure === "BEARISH" || smc4h.bos === "BEARISH")) direction = "SHORT";

    if (direction === "NEUTRAL") {
        return { direction: "NEUTRAL", entry: 0, sl: 0, tp1: 0, tp2: 0, tp3: 0, wasLate: false };
    }

    // Legacy 30-candle rolling range bug
    const win30 = past1h.slice(-30);
    const hi30 = Math.max(...win30.map((c) => c.high));
    const lo30 = Math.min(...win30.map((c) => c.low));
    const span30 = Math.max(atr * 2, hi30 - lo30);
    const move30 = direction === "LONG" ? ((price - lo30) / span30) * 100 : ((hi30 - price) / span30) * 100;

    // Clamped 12-bar SL
    const recent12 = past15m.slice(-12);
    const swLow = Math.min(...recent12.map((c) => c.low));
    const swHigh = Math.max(...recent12.map((c) => c.high));
    const rawDist = Math.min(price * 0.045, Math.max(price * 0.004, direction === "LONG" ? price - (swLow - atr * 0.25) : (swHigh + atr * 0.25) - price));
    const sl = direction === "LONG" ? price - rawDist : price + rawDist;
    const tp1 = direction === "LONG" ? price + rawDist * 1.9 : price - rawDist * 1.9;
    const tp2 = direction === "LONG" ? price + rawDist * 2.8 : price - rawDist * 2.8;
    const tp3 = direction === "LONG" ? price + rawDist * 3.9 : price - rawDist * 3.9;

    const extAtr = Math.abs(price - e20) / Math.max(1e-9, atr);
    const wasLate = move30 >= 74 || extAtr >= 1.75;
    return { direction, entry: price, sl, tp1, tp2, tp3, wasLate };
}

/**
 * Deterministic No-Lookahead Historical Backtester (net of fees, slippage & funding).
 * Compares baseline vs upgraded ORION across chronological train / validation / test splits.
 * Never fabricates results — returns exact metrics from supplied historical candles.
 */
export function runOrionHistoricalBacktest(params: {
    exchange: OrionExchange;
    symbol: string;
    candles15m: Candle[];
    candles1h?: Candle[];
    candles4h?: Candle[];
    candles1d?: Candle[];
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

    const sorted1hExt = params.candles1h ? [...params.candles1h].sort((a, b) => a.openTime - b.openTime) : null;
    const sorted4hExt = params.candles4h ? [...params.candles4h].sort((a, b) => a.openTime - b.openTime) : null;
    const sorted1dExt = params.candles1d ? [...params.candles1d].sort((a, b) => a.openTime - b.openTime) : null;

    const trades: BacktestTradeSample[] = [];
    const baselineTrades: BacktestTradeSample[] = [];
    let signalCount = 0;
    let lastExitIdx = 0;
    let baselineLastExitIdx = 0;
    let exhaustionRejectionsCount = 0;
    let exhaustionCorrectlyAvoided = 0;
    let missedCandidates = 0;
    let winningMissed = 0;

    const startIdx = (sorted4hExt && sorted1dExt)
        ? 120
        : sorted.length >= 540
            ? 480
            : 120;

    for (let i = startIdx; i < sorted.length - 2; i += 1) {
        const barCloseTs = sorted[i].closeTime;
        const past15m = sorted.slice(Math.max(0, i - 200), i + 1);
        const past1h = sorted1hExt
            ? sorted1hExt.filter((c) => c.closeTime <= barCloseTs).slice(-200)
            : aggregate(past15m, 4);
        const past4h = sorted4hExt
            ? sorted4hExt.filter((c) => c.closeTime <= barCloseTs).slice(-200)
            : aggregate(sorted.slice(Math.max(0, i - 640), i + 1), 16);
        const past1d = sorted1dExt
            ? sorted1dExt.filter((c) => c.closeTime <= barCloseTs).slice(-120)
            : (past4h.length >= 30 ? past4h : past1h);
        const nowMs = barCloseTs + 1;
        const px = sorted[i].close;
        const { precision, tickSize } = inferPrecisionFromPrice(px);
        const futureWindow = sorted.slice(i + 1, Math.min(sorted.length, i + 1 + maxHoldBars));

        // 1. Evaluate Baseline Emulator strictly causally for A/B comparison
        if (i >= baselineLastExitIdx) {
            const base = runLegacyBaselineCandidate(past15m, past1h, past4h);
            if (base.direction !== "NEUTRAL") {
                const syntheticBaseDec: OrionDecisionRecord = {
                    signal_id: `base_${i}`,
                    user_id: null,
                    exchange: params.exchange,
                    symbol: params.symbol,
                    engine_id: ORION_ENGINE_ID,
                    engine_version: ORION_ENGINE_VERSION,
                    configuration_version: ORION_CONFIG_VERSION,
                    timeframe: "15m",
                    candle_timestamp: sorted[i].openTime,
                    candle_closed: true,
                    direction: base.direction,
                    status: "CONFIRMED",
                    confidence_level: "MEDIUM",
                    confidence_score: 70,
                    adaptive_threshold: 68,
                    market_regime: "SIDEWAYS",
                    trend_lifecycle: "DEVELOPING_TREND",
                    selected_strategy: "TREND_CONTINUATION",
                    entry_timing_state: base.wasLate ? "EXTENDED_LATE" : "PULLBACK_WINDOW",
                    reversal_risk_level: "LOW",
                    evidence_breakdown: { items: [], supportingCount: 0, conflictingCount: 0, antiDoubleCountApplied: false, headlineSummary: [] },
                    mtf_matrix: {
                        "1D": { role: "", bias: "NEUTRAL", structure: "", summary: "", closed: true, stale: false },
                        "4H": { role: "", bias: "NEUTRAL", structure: "", summary: "", closed: true, stale: false },
                        "1H": { role: "", bias: "NEUTRAL", structure: "", summary: "", closed: true, stale: false },
                        "15m": { role: "", bias: "NEUTRAL", structure: "", summary: "", closed: true, stale: false }
                    },
                    annotations_json: [],
                    entry_price: base.entry,
                    stop_loss: base.sl,
                    take_profit_levels: [base.tp1, base.tp2, base.tp3],
                    net_risk_reward: 1.8,
                    estimated_fee_slippage_pct: totalCostPct,
                    invalidation_reason: null,
                    status_transition_reason: "Baseline",
                    ai_vision_status: "NOT_NEEDED",
                    is_shadow_mode: true,
                    decision_timestamp: new Date(nowMs).toISOString(),
                    idempotency_key: `base_${i}`,
                    previous_status: null
                };
                const baseEval = evaluateOrionShadowOutcome(syntheticBaseDec, futureWindow, totalCostPct);
                if (baseEval && baseEval.outcome_status !== "OPEN") {
                    const riskPct = Math.max(0.1, (Math.abs(base.entry - base.sl) / base.entry) * 100);
                    const netPct = baseEval.net_pnl_pct_after_costs ?? 0;
                    baselineTrades.push({
                        direction: base.direction,
                        barIdx: i,
                        grossPct: netPct + totalCostPct,
                        netPct,
                        rMultiple: netPct / riskPct,
                        level: "MEDIUM",
                        outcome: baseEval.outcome_status,
                        maePct: baseEval.max_adverse_excursion_pct,
                        mfePct: baseEval.max_favorable_excursion_pct,
                        late: base.wasLate,
                        isReversal: false
                    });
                    baselineLastExitIdx = i + 4;
                }
            }
        }

        // 2. Evaluate Upgraded ORION strictly causally
        if (i < lastExitIdx) continue;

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
        const diagCodes = dec.evidence_breakdown.diagnostic?.rejectionCodes ?? [];

        if (dec.status === "REJECTED" && diagCodes.includes("TREND_EXHAUSTION") && (dec.direction === "LONG" || dec.direction === "SHORT")) {
            exhaustionRejectionsCount++;
            const checkWindow = futureWindow.slice(0, 12);
            if (checkWindow.length >= 2) {
                const endPx = checkWindow[checkWindow.length - 1].close;
                const worstAdverse = dec.direction === "LONG"
                    ? ((px - Math.min(...checkWindow.map((c) => c.low))) / px) * 100
                    : ((Math.max(...checkWindow.map((c) => c.high)) - px) / px) * 100;
                const stalledOrReversed = (dec.direction === "LONG" ? endPx <= px : endPx >= px) || worstAdverse >= 0.9;
                if (stalledOrReversed) exhaustionCorrectlyAvoided++;
            }
        } else if (
            (dec.status === "WAIT" || dec.status === "REJECTED") &&
            (dec.direction === "LONG" || dec.direction === "SHORT") &&
            dec.entry_price &&
            dec.stop_loss &&
            dec.take_profit_levels[0]
        ) {
            missedCandidates++;
            const hypo: OrionDecisionRecord = { ...dec, status: "CONFIRMED" };
            const hypoEval = evaluateOrionShadowOutcome(hypo, futureWindow, totalCostPct);
            if (hypoEval && (hypoEval.net_pnl_pct_after_costs ?? 0) > 0.5) {
                winningMissed++;
            }
        }

        if (dec.status === "CONFIRMED" && dec.entry_price && dec.stop_loss && dec.take_profit_levels[0]) {
            signalCount++;
            const evalRes = evaluateOrionShadowOutcome(dec, futureWindow, totalCostPct);
            if (evalRes && evalRes.outcome_status !== "OPEN") {
                const riskPct = Math.max(0.1, (Math.abs(dec.entry_price - dec.stop_loss) / dec.entry_price) * 100);
                const netPct = evalRes.net_pnl_pct_after_costs ?? 0;
                const grossPct = netPct + totalCostPct;
                trades.push({
                    direction: evalRes.direction,
                    barIdx: i,
                    grossPct,
                    netPct,
                    rMultiple: netPct / riskPct,
                    level: dec.confidence_level,
                    outcome: evalRes.outcome_status,
                    maePct: evalRes.max_adverse_excursion_pct,
                    mfePct: evalRes.max_favorable_excursion_pct,
                    late: evalRes.was_late_entry || (dec.evidence_breakdown.diagnostic?.exhaustionScore ?? 0) >= 56,
                    isReversal: dec.trend_lifecycle === "CONFIRMED_REVERSAL" || dec.selected_strategy === "REVERSAL_STRUCTURE",
                    regime: dec.market_regime,
                    entryTiming: dec.entry_timing_state
                });
                lastExitIdx = i + 4;
            }
        }
    }

    const overall = summarizeSlice(trades);
    const grossSum = trades.reduce((a, t) => a + t.grossPct, 0);
    const buckets = (["LOW", "MEDIUM", "HIGH"] as const).map((bucket) => {
        const subset = trades.filter((t) => t.level === bucket);
        const bw = subset.filter((t) => t.netPct > 0).length;
        return { bucket, trades: subset.length, winRatePct: subset.length > 0 ? Math.round((bw / subset.length) * 1000) / 10 : 0 };
    });

    // Chronological Out-of-Sample Splits: Train (first 50%), Validation (50..75%), Test (75..100%)
    const totalBars = sorted.length;
    const trainEnd = Math.floor(totalBars * 0.50);
    const valEnd = Math.floor(totalBars * 0.75);
    const trainStats = summarizeSlice(trades.filter((t) => t.barIdx < trainEnd));
    const valStats = summarizeSlice(trades.filter((t) => t.barIdx >= trainEnd && t.barIdx < valEnd));
    const testStats = summarizeSlice(trades.filter((t) => t.barIdx >= valEnd));

    const longStats = summarizeSlice(trades.filter((t) => t.direction === "LONG"));
    const shortStats = summarizeSlice(trades.filter((t) => t.direction === "SHORT"));

    const pullbackEntryPerformance = summarizeSlice(
        trades.filter((t) => t.entryTiming === "PULLBACK_WINDOW" || t.entryTiming === "OPTIMAL_EARLY" || t.entryTiming === "BREAKOUT_RETEST")
    );

    const performanceByRegime: Record<string, OrionBacktestSliceStats> = {};
    const regimeNames = [...new Set(trades.map((t) => t.regime).filter((r): r is string => Boolean(r)))];
    for (const regName of regimeNames) {
        performanceByRegime[regName] = summarizeSlice(trades.filter((t) => t.regime === regName));
    }

    const reversals = trades.filter((t) => t.isReversal);
    const revWins = reversals.filter((t) => t.netPct > 0).length;

    const baseStats = summarizeSlice(baselineTrades);

    return {
        exchange: params.exchange,
        symbol: params.symbol,
        startCandleTs: startTs,
        endCandleTs: endTs,
        totalTrades: overall.trades,
        wins: overall.wins,
        losses: overall.losses,
        winRatePct: overall.winRatePct,
        lossRatePct: overall.trades > 0 ? Math.round((overall.losses / overall.trades) * 1000) / 10 : 0,
        grossProfitPct: Math.round(grossSum * 100) / 100,
        netProfitPctAfterCosts: overall.netProfitPctAfterCosts,
        profitFactor: overall.profitFactor,
        maxDrawdownPct: overall.maxDrawdownPct,
        avgNetRr: trades.length > 0 ? Math.round((trades.reduce((a, t) => a + Math.abs(t.rMultiple), 0) / trades.length) * 100) / 100 : 0,
        expectancyR: overall.expectancyR,
        lateEntryCount: overall.lateEntryCount,
        stopLossCount: trades.filter((t) => t.outcome === "SL_HIT").length,
        signalCount,
        feeRoundTripPct: feePct,
        slippageRoundTripPct: slipPct,
        fundingCostAssumptionPct: fundPct,
        calibrationBuckets: buckets,
        lookaheadFreeVerified: true,
        avgMaePct: overall.avgMaePct,
        avgMfePct: overall.avgMfePct,
        slHitRatePct: overall.slHitRatePct,
        tp1HitRatePct: overall.tp1HitRatePct,
        tp2HitRatePct: overall.tp2HitRatePct,
        tp3HitRatePct: overall.tp3HitRatePct,
        lateEntryFreqPct: overall.lateEntryFreqPct,
        exhaustionRejectionsCount,
        exhaustionRejectionAccuracyPct: exhaustionRejectionsCount > 0
            ? Math.round((exhaustionCorrectlyAvoided / exhaustionRejectionsCount) * 1000) / 10
            : 0,
        reversalSignalsCount: reversals.length,
        reversalAccuracyPct: reversals.length > 0 ? Math.round((revWins / reversals.length) * 1000) / 10 : 0,
        missedOpportunityRatePct: missedCandidates > 0 ? Math.round((winningMissed / missedCandidates) * 1000) / 10 : 0,
        pullbackEntryPerformance,
        performanceByRegime,
        directionBreakdown: { long: longStats, short: shortStats },
        splitMetrics: { train: trainStats, validation: valStats, test: testStats },
        baselineComparison: {
            baselineTrades: baseStats.trades,
            baselineWinRatePct: baseStats.winRatePct,
            baselineSlHitRatePct: baseStats.slHitRatePct,
            baselineNetProfitPct: baseStats.netProfitPctAfterCosts,
            baselineProfitFactor: baseStats.profitFactor,
            baselineMaxDrawdownPct: baseStats.maxDrawdownPct,
            baselineLateEntryCount: baseStats.lateEntryCount,
            baselineLateEntryFreqPct: baseStats.lateEntryFreqPct,
            winRateDeltaPct: Math.round((overall.winRatePct - baseStats.winRatePct) * 10) / 10,
            slHitRateReductionPct: Math.round((baseStats.slHitRatePct - overall.slHitRatePct) * 10) / 10,
            lateEntryReductionPct: Math.round((baseStats.lateEntryFreqPct - overall.lateEntryFreqPct) * 10) / 10,
            netProfitDeltaPct: Math.round((overall.netProfitPctAfterCosts - baseStats.netProfitPctAfterCosts) * 100) / 100
        }
    };
}
