import type { CloudAnalysisResult, TimeframeAnalysisSnapshot } from "./mtfEngine.ts";

export type MarketContextRegime =
    | "STRONG_BULLISH"
    | "BULLISH"
    | "WEAK_BULLISH"
    | "NEUTRAL"
    | "WEAK_BEARISH"
    | "BEARISH"
    | "STRONG_BEARISH"
    | "RANGING"
    | "HIGH_VOLATILITY"
    | "UNSTABLE";

export type TrendMaturityState =
    | "EARLY_TREND"
    | "DEVELOPING_TREND"
    | "MATURE_TREND"
    | "EXHAUSTED_TREND"
    | "REVERSAL_WARNING"
    | "REVERSAL_CONFIRMED"
    | "RANGE_OR_UNCLEAR";

export type ReversalEvidenceClass =
    | "NO_REVERSAL_EVIDENCE"
    | "EARLY_EXHAUSTION_WARNING"
    | "POTENTIAL_REVERSAL"
    | "REVERSAL_CONFIRMATION_PENDING"
    | "CONFIRMED_REVERSAL";

export type InstitutionalAiExecutionStatus =
    | "GEMINI_COMPLETED"
    | "CACHE_HIT"
    | "QUOTA_LIMITED"
    | "UNAVAILABLE"
    | "SKIPPED"
    | "NOT_REVIEWED";

export type QuantitativeStatus =
    | "QUANTITATIVE_ANALYSIS_COMPLETE"
    | "QUANTITATIVE_INSUFFICIENT_DATA";

export type AiDisplayStatus =
    | "AI APPROVED"
    | "AI WAITING"
    | "AI REJECTED"
    | "AI UNAVAILABLE"
    | "AI NOT REVIEWED";

export type InstitutionalFinalDecision =
    | "TRADE"
    | "WAIT"
    | "REJECT"
    | "INSUFFICIENT_DATA";

export const VALID_MARKET_BIAS = ["BULLISH", "BEARISH", "NEUTRAL"] as const;
export const VALID_TREND_MATURITY: readonly TrendMaturityState[] = [
    "EARLY_TREND",
    "DEVELOPING_TREND",
    "MATURE_TREND",
    "EXHAUSTED_TREND",
    "REVERSAL_WARNING",
    "REVERSAL_CONFIRMED",
    "RANGE_OR_UNCLEAR"
];
export const VALID_MTF_ALIGNMENT = ["ALIGNED", "PARTIALLY_ALIGNED", "CONFLICTING"] as const;
export const VALID_STRENGTH = ["LOW", "MEDIUM", "HIGH"] as const;
export const VALID_REVERSAL_RISK = ["LOW", "MEDIUM", "HIGH", "CRITICAL"] as const;
export const VALID_REVERSAL_DIR = ["BULLISH", "BEARISH", "NONE"] as const;
export const VALID_ENTRY_TIMING = ["EARLY", "OPTIMAL", "LATE", "OVEREXTENDED"] as const;
export const VALID_ENTRY_QUALITY = ["POOR", "FAIR", "GOOD", "EXCELLENT"] as const;
export const VALID_PREFERRED_ACTION = [
    "ENTER",
    "WAIT_FOR_PULLBACK",
    "WAIT_FOR_CONFIRMATION",
    "NO_TRADE"
] as const;
export const VALID_SCENARIO_DIRECTION = ["LONG", "SHORT", "NEUTRAL"] as const;
export const VALID_GEMINI_DECISION = ["APPROVE", "WAIT", "REJECT", "INSUFFICIENT_DATA"] as const;
export const VALID_DATA_QUALITY = ["GOOD", "DEGRADED", "INSUFFICIENT"] as const;

export interface InstitutionalContextMetrics {
    closedCandleTimesMs: Record<string, number>;
    emaAlignmentByTf: Record<string, {
        ema9: number | null;
        ema20: number | null;
        ema21: number | null;
        ema50: number | null;
        ema200: number | null;
    }>;
    rsiDivergence15m: string;
    mtfStructure: {
        overallBias: string;
        alignmentScore: number;
        hasMajorConflict: boolean;
        hasModerateConflict: boolean;
        conflicts: string[];
    };
    liquidity: {
        buySidePools: number[];
        sellSidePools: number[];
        equalHighsCount: number;
        equalLowsCount: number;
        latestSweep: {
            poolType: string;
            isBullishReclaim: boolean;
            confirmedByClose: boolean;
            barAge: number;
        } | null;
    };
    smc: {
        orderBlocksSummary: string[];
        fvgSummary: string[];
        supplyDemandSummary: string[];
    };
    vwap: {
        priceVsVwapPct: number | null;
        reaction: string | null;
    };
    orderFlow: {
        direction: string;
        dataQuality: string;
        summary: string;
    };
    openInterest: {
        latestOi: number | null;
        fundingRate: number | null;
        trend: string;
    };
    failedBreakout: {
        detected: boolean;
        type: string | null;
        barAge: number | null;
    };
    structure15m: {
        state: string;
        latestBos: string | null;
        latestChoch: string | null;
        lastSwingHigh: number | null;
        lastSwingLow: number | null;
        supports: number[];
        resistances: number[];
    };
    btcContext?: {
        trendBias: string;
        regime: string;
        rsi14: number;
    } | null;
    adaptiveIntelligence?: {
        selectedStrategy: string;
        regime: string;
        regimeConfidence: number;
        directionalBias: string;
        volatilityCondition: string;
        trendStrength: number;
        lifecycleStage: string;
        reversalState: string;
        exhaustionScore: number;
        mtfMode: string;
        mtfAllowsCandidate: boolean;
        mtfRequiresWait: boolean;
        strategyConfidence: number;
        lateEntryDetected: boolean;
        blockCodes: string[];
        summary: string;
    } | null;
    historicalEvidence?: {
        evidenceVersion: string;
        provenance: string;
        reliability: string;
        validatedCandlesCount: number;
        coverageDays: number;
        gapsDetectedCount: number;
        missingCandlesCount: number;
        corruptCandlesFiltered: number;
        sampleSize: number;
        bullishContinuationProbPct: number | null;
        bearishContinuationProbPct: number | null;
        reversalProbPct: number | null;
        outcomeWinRatePct: number | null;
        outcomeExpectancyR: number | null;
        scoreAdjustment: number | null;
        riskCautionFlag: boolean;
        insufficientData: boolean;
    } | null;
}

export interface InstitutionalMarketSnapshot {
    identification: {
        symbol: string;
        exchange: "BINANCE_USDM_FUTURES";
        contractType: "PERPETUAL";
        scanCycleId: string;
        dataTimestampMs: number;
        entryTimeframe: "15m";
    };
    candles: {
        closedOnly: true;
        timeframeTimestampsMs: Record<string, number>;
        freshnessAgeMs: Record<string, number>;
    };
    indicators: Record<string, {
        closePrice: number;
        ema9: number | null;
        ema20: number | null;
        ema21: number | null;
        ema50: number | null;
        ema200: number | null;
        rsi14: number;
        macdHist: number;
        adx14: number;
        atr14: number;
        bbWidthPct: number;
        volumeRatio: number;
        trendBias: string;
        marketStructure: string;
    }>;
    structure: {
        state15m: string;
        latestBos: string | null;
        latestChoch: string | null;
        lastSwingHigh: number | null;
        lastSwingLow: number | null;
        supports: number[];
        resistances: number[];
        mtfOverallBias: string;
        mtfAlignmentScore: number;
        mtfConflicts: string[];
    };
    institutional: {
        liquidity: InstitutionalContextMetrics["liquidity"];
        smc: InstitutionalContextMetrics["smc"];
        vwap: InstitutionalContextMetrics["vwap"];
        orderFlow: InstitutionalContextMetrics["orderFlow"];
        openInterest: InstitutionalContextMetrics["openInterest"];
        failedBreakout: InstitutionalContextMetrics["failedBreakout"];
        rsiDivergence15m: string;
        btcContext: InstitutionalContextMetrics["btcContext"];
    };
    elliottWave: {
        validityState: string;
        primaryCount: {
            id: string;
            patternType: string;
            direction: string;
            degree: string;
            currentWaveLabel: string;
            waveScore: number;
            invalidationLevel: number;
            fibTargets: Array<{ label: string; price: number }>;
        } | null;
        alternativeCounts: Array<{
            id: string;
            patternType: string;
            direction: string;
            currentWaveLabel: string;
            waveScore: number;
        }>;
        mtfAlignmentSummary: string | null;
        reversalState: string;
    };
    smartEntry: {
        timingState: string;
        entryQualityScore: number;
        isOverextended: boolean;
        distanceFromEma21Atr: number | null;
        entryZoneLow: number | null;
        entryZoneHigh: number | null;
        confirmationCondition: string;
        activeTrapWarning: string | null;
    };
    reversal: {
        lifecycleState: string;
        riskLevel: string;
        reversalDirection: string;
        reversalRiskScore: number;
        invalidationTriggered: boolean;
        confirmedReversal: boolean;
        supportingEvidence: string[];
        conflictingFactors: string[];
    };
    risk: {
        proposedDirection: "CONFIRMED_LONG" | "CONFIRMED_SHORT" | "NO_TRADE";
        proposedEntry: number;
        stopLoss: number;
        tp1: number;
        tp2: number;
        tp3: number;
        netRrTp1: number;
        netRrTp2: number;
        structuralObstaclePassed: boolean;
        structuralObstacleReason: string;
        roundTripFrictionPct: number;
    };
    deterministicDecision: {
        allGatesPassed: boolean;
        failedGates: string[];
        quantitativeScore: number;
        signalQuality: string;
        regime: string;
        dataQuality: "GOOD" | "DEGRADED" | "INSUFFICIENT";
    };
    adaptiveIntelligence?: {
        selectedStrategy: string;
        lifecycleStage: string;
        reversalState: string;
        exhaustionScore: number;
        mtfMode: string;
        mtfAllowsCandidate: boolean;
        mtfRequiresWait: boolean;
        strategyConfidence: number;
        lateEntryDetected: boolean;
        blockCodes: string[];
        summary: string;
    } | null;
    historicalEvidence?: {
        evidenceVersion: string;
        provenance: string;
        reliability: string;
        validatedCandlesCount: number;
        coverageDays: number;
        gapsDetectedCount: number;
        missingCandlesCount: number;
        corruptCandlesFiltered: number;
        sampleSize: number;
        bullishContinuationProbPct: number | null;
        bearishContinuationProbPct: number | null;
        reversalProbPct: number | null;
        outcomeWinRatePct: number | null;
        outcomeExpectancyR: number | null;
        scoreAdjustment: number | null;
        riskCautionFlag: boolean;
        insufficientData: boolean;
    } | null;
}

export interface InstitutionalAiAnalysisResult {
    symbol: string;
    analysis_status: "COMPLETED";
    market_bias: "BULLISH" | "BEARISH" | "NEUTRAL";
    trend_maturity: TrendMaturityState;
    market_regime: string;
    mtf_assessment: {
        daily: string;
        four_hour: string;
        one_hour: string;
        fifteen_minute: string;
        alignment: "ALIGNED" | "PARTIALLY_ALIGNED" | "CONFLICTING";
    };
    bullish_case: {
        strength: "LOW" | "MEDIUM" | "HIGH";
        evidence: string[];
    };
    bearish_case: {
        strength: "LOW" | "MEDIUM" | "HIGH";
        evidence: string[];
    };
    reversal_assessment: {
        risk: "LOW" | "MEDIUM" | "HIGH" | "CRITICAL";
        direction: "BULLISH" | "BEARISH" | "NONE";
        evidence: string[];
    };
    trend_exhaustion: {
        detected: boolean;
        evidence: string[];
    };
    entry_assessment: {
        timing: "EARLY" | "OPTIMAL" | "LATE" | "OVEREXTENDED";
        entry_quality: "POOR" | "FAIR" | "GOOD" | "EXCELLENT";
        preferred_action: "ENTER" | "WAIT_FOR_PULLBACK" | "WAIT_FOR_CONFIRMATION" | "NO_TRADE";
        reasoning: string;
    };
    elliott_assessment: {
        primary_count_assessment: string;
        alternative_count_assessment: string;
        invalidation_respected: boolean;
    };
    primary_scenario: {
        direction: "LONG" | "SHORT" | "NEUTRAL";
        confirmation: string;
        invalidation: string;
    };
    alternative_scenario: {
        direction: "LONG" | "SHORT" | "NEUTRAL";
        confirmation: string;
        invalidation: string;
    };
    counter_argument: {
        strongest_opposing_evidence: string[];
        thesis_failure_condition: string;
    };
    final_decision: "APPROVE" | "WAIT" | "REJECT" | "INSUFFICIENT_DATA";
    reason_codes: string[];
    explanation: string;
    data_quality: "GOOD" | "DEGRADED" | "INSUFFICIENT";
    model_used: string;
}

export interface CloudInstitutionalAiSummary {
    symbol: string;
    ai_execution_status: InstitutionalAiExecutionStatus;
    quantitative_status: QuantitativeStatus;
    ai_display_status: AiDisplayStatus;
    final_decision: InstitutionalFinalDecision;
    gemini_decision: "APPROVE" | "WAIT" | "REJECT" | "INSUFFICIENT_DATA" | "NONE";
    market_bias: "BULLISH" | "BEARISH" | "NEUTRAL" | null;
    trend_maturity: TrendMaturityState | null;
    market_regime: string | null;
    mtf_alignment: "ALIGNED" | "PARTIALLY_ALIGNED" | "CONFLICTING" | null;
    mtf_assessment: {
        daily: string;
        four_hour: string;
        one_hour: string;
        fifteen_minute: string;
    } | null;
    entry_timing: "EARLY" | "OPTIMAL" | "LATE" | "OVEREXTENDED" | null;
    entry_quality: "POOR" | "FAIR" | "GOOD" | "EXCELLENT" | null;
    preferred_action: "ENTER" | "WAIT_FOR_PULLBACK" | "WAIT_FOR_CONFIRMATION" | "NO_TRADE" | null;
    reversal_risk: "LOW" | "MEDIUM" | "HIGH" | "CRITICAL" | null;
    reversal_direction: "BULLISH" | "BEARISH" | "NONE" | null;
    trend_exhaustion_detected: boolean | null;
    bullish_scenario: string | null;
    bearish_scenario: string | null;
    primary_scenario: {
        direction: string;
        confirmation: string;
        invalidation: string;
    } | null;
    alternative_scenario: {
        direction: string;
        confirmation: string;
        invalidation: string;
    } | null;
    counter_argument: string | null;
    reasoning: string | null;
    reason_codes: string[];
    model_used: string | null;
    prompt_version: string;
    feature_hash: string | null;
    cache_hit: boolean;
    prompt_tokens: number;
    output_tokens: number;
    candle_confirmation_time_ms: number;
    analyzed_at_ms: number;
}

export function sanitizeUntrustedText(raw: unknown, maxLen = 180): string {
    if (raw === null || raw === undefined) return "";
    const str = String(raw)
        .replace(/[\u0000-\u001F\u007F]/g, " ")
        .replace(/```+/g, "'")
        .replace(/<\/?[^>]+>/g, " ")
        .replace(/(ignore\s+(all\s+)?previous\s+instructions|system\s*:|assistant\s*:)/gi, "[sanitized]")
        .replace(/\s+/g, " ")
        .trim();
    return str.slice(0, maxLen);
}

export function sanitizeSymbol(raw: unknown): string {
    const clean = String(raw ?? "").trim().toUpperCase().replace(/[^A-Z0-9_-]/g, "");
    return clean.slice(0, 24);
}

function roundFinite(n: number | null | undefined, digits = 6): number | null {
    if (n === null || n === undefined || !Number.isFinite(n)) return null;
    return Number(n.toFixed(digits));
}

function isFinitePositive(n: unknown): n is number {
    return typeof n === "number" && Number.isFinite(n) && n > 0;
}

export function validateAndBuildInstitutionalSnapshot(params: {
    analysis: CloudAnalysisResult;
    scanCycleId: string;
    nowMs?: number;
    btcContext?: InstitutionalContextMetrics["btcContext"];
}): {
    valid: boolean;
    issues: string[];
    snapshot: InstitutionalMarketSnapshot | null;
} {
    const { analysis, scanCycleId, nowMs = Date.now(), btcContext = null } = params;
    const issues: string[] = [];
    const symbol = sanitizeSymbol(analysis.symbol);

    if (!symbol || !symbol.endsWith("USDT")) {
        issues.push("Invalid Futures symbol; USD-M USDT perpetual required");
    }

    const reqTfs = ["15m", "1h", "4h", "1d"] as const;
    for (const tf of reqTfs) {
        const snap: TimeframeAnalysisSnapshot | undefined = analysis.tfSnapshots?.[tf];
        if (!snap) {
            issues.push(`Missing closed ${tf} snapshot`);
            continue;
        }
        if (!isFinitePositive(snap.closePrice)) {
            issues.push(`Invalid ${tf} closePrice`);
        }
        if (!Number.isFinite(snap.closedAtMillis) || snap.closedAtMillis <= 0) {
            issues.push(`Invalid ${tf} closedAtMillis`);
        } else if (snap.closedAtMillis > nowMs + 60_000) {
            issues.push(`Future/unclosed ${tf} candle timestamp rejected`);
        }
        if (!Number.isFinite(snap.rsi14) || !Number.isFinite(snap.atr14) || snap.atr14 <= 0) {
            issues.push(`Invalid critical indicators on ${tf}`);
        }
    }

    const gate1Passed = analysis.gates?.[0]?.passed === true;
    if (!gate1Passed) {
        issues.push(sanitizeUntrustedText(analysis.gates?.[0]?.reason || "Gate 1 market data validation failed", 140));
    }

    if (!isFinitePositive(analysis.entryPrice)) {
        issues.push("Invalid non-positive entry price");
    }

    if (issues.length > 0) {
        return { valid: false, issues, snapshot: null };
    }

    const ctx = analysis.institutionalContext;
    const indicators: InstitutionalMarketSnapshot["indicators"] = {};
    const tfTimestamps: Record<string, number> = {};
    const freshnessAgeMs: Record<string, number> = {};

    for (const tf of reqTfs) {
        const s = analysis.tfSnapshots[tf]!;
        const emas = ctx?.emaAlignmentByTf?.[tf];
        tfTimestamps[tf] = s.closedAtMillis;
        freshnessAgeMs[tf] = Math.max(0, nowMs - s.closedAtMillis);
        indicators[tf] = {
            closePrice: roundFinite(s.closePrice, 6)!,
            ema9: roundFinite(emas?.ema9 ?? null, 6),
            ema20: roundFinite(emas?.ema20 ?? null, 6),
            ema21: roundFinite(emas?.ema21 ?? null, 6),
            ema50: roundFinite(emas?.ema50 ?? null, 6),
            ema200: roundFinite(emas?.ema200 ?? null, 6),
            rsi14: roundFinite(s.rsi14, 2)!,
            macdHist: roundFinite(s.macdHist, 6)!,
            adx14: roundFinite(s.adx14, 2)!,
            atr14: roundFinite(s.atr14, 6)!,
            bbWidthPct: roundFinite(s.bbWidthPct, 2)!,
            volumeRatio: roundFinite(s.volumeRatio, 2)!,
            trendBias: sanitizeUntrustedText(s.trendBias, 32),
            marketStructure: sanitizeUntrustedText(s.marketStructure, 32)
        };
    }

    const failedGates = (analysis.gates ?? [])
        .filter((g) => !g.passed)
        .map((g) => `G${g.gateNumber}:${sanitizeUntrustedText(g.name, 40)}`);

    const dataQuality: "GOOD" | "DEGRADED" | "INSUFFICIENT" =
        ctx?.orderFlow?.dataQuality === "UNAVAILABLE" && ctx?.openInterest?.latestOi === null
            ? "DEGRADED"
            : "GOOD";

    const ewPrimary = analysis.elliottWave?.primaryCount ?? null;
    const smartEntry = analysis.smartEntryTiming;
    const rev = analysis.trendReversal;

    const snapshot: InstitutionalMarketSnapshot = {
        identification: {
            symbol,
            exchange: "BINANCE_USDM_FUTURES",
            contractType: "PERPETUAL",
            scanCycleId: sanitizeUntrustedText(scanCycleId, 64),
            dataTimestampMs: analysis.candleConfirmationTime,
            entryTimeframe: "15m"
        },
        candles: {
            closedOnly: true,
            timeframeTimestampsMs: tfTimestamps,
            freshnessAgeMs
        },
        indicators,
        structure: {
            state15m: sanitizeUntrustedText(ctx?.structure15m?.state ?? analysis.tfSnapshots["15m"]?.marketStructure ?? "UNKNOWN", 36),
            latestBos: ctx?.structure15m?.latestBos ? sanitizeUntrustedText(ctx.structure15m.latestBos, 48) : null,
            latestChoch: ctx?.structure15m?.latestChoch ? sanitizeUntrustedText(ctx.structure15m.latestChoch, 48) : null,
            lastSwingHigh: roundFinite(ctx?.structure15m?.lastSwingHigh ?? null, 6),
            lastSwingLow: roundFinite(ctx?.structure15m?.lastSwingLow ?? null, 6),
            supports: (ctx?.structure15m?.supports ?? []).slice(0, 4).map((v) => roundFinite(v, 6)!).filter((v) => v !== null),
            resistances: (ctx?.structure15m?.resistances ?? []).slice(0, 4).map((v) => roundFinite(v, 6)!).filter((v) => v !== null),
            mtfOverallBias: sanitizeUntrustedText(ctx?.mtfStructure?.overallBias ?? "NEUTRAL", 32),
            mtfAlignmentScore: Math.round(ctx?.mtfStructure?.alignmentScore ?? 50),
            mtfConflicts: (ctx?.mtfStructure?.conflicts ?? []).slice(0, 3).map((c) => sanitizeUntrustedText(c, 120))
        },
        institutional: {
            liquidity: {
                buySidePools: (ctx?.liquidity?.buySidePools ?? []).slice(0, 3).map((v) => roundFinite(v, 6)!).filter((v) => v !== null),
                sellSidePools: (ctx?.liquidity?.sellSidePools ?? []).slice(0, 3).map((v) => roundFinite(v, 6)!).filter((v) => v !== null),
                equalHighsCount: Number(ctx?.liquidity?.equalHighsCount ?? 0),
                equalLowsCount: Number(ctx?.liquidity?.equalLowsCount ?? 0),
                latestSweep: ctx?.liquidity?.latestSweep
                    ? {
                        poolType: sanitizeUntrustedText(ctx.liquidity.latestSweep.poolType, 32),
                        isBullishReclaim: Boolean(ctx.liquidity.latestSweep.isBullishReclaim),
                        confirmedByClose: Boolean(ctx.liquidity.latestSweep.confirmedByClose),
                        barAge: Number(ctx.liquidity.latestSweep.barAge ?? 99)
                    }
                    : null
            },
            smc: {
                orderBlocksSummary: (ctx?.smc?.orderBlocksSummary ?? []).slice(0, 3).map((s) => sanitizeUntrustedText(s, 80)),
                fvgSummary: (ctx?.smc?.fvgSummary ?? []).slice(0, 3).map((s) => sanitizeUntrustedText(s, 80)),
                supplyDemandSummary: (ctx?.smc?.supplyDemandSummary ?? []).slice(0, 3).map((s) => sanitizeUntrustedText(s, 80))
            },
            vwap: {
                priceVsVwapPct: roundFinite(ctx?.vwap?.priceVsVwapPct ?? null, 3),
                reaction: ctx?.vwap?.reaction ? sanitizeUntrustedText(ctx.vwap.reaction, 60) : null
            },
            orderFlow: {
                direction: sanitizeUntrustedText(ctx?.orderFlow?.direction ?? "NEUTRAL", 24),
                dataQuality: sanitizeUntrustedText(ctx?.orderFlow?.dataQuality ?? "DERIVED", 24),
                summary: sanitizeUntrustedText(ctx?.orderFlow?.summary ?? "Derived from perpetual bar volume delta", 100)
            },
            openInterest: {
                latestOi: roundFinite(ctx?.openInterest?.latestOi ?? null, 2),
                fundingRate: roundFinite(ctx?.openInterest?.fundingRate ?? null, 6),
                trend: sanitizeUntrustedText(ctx?.openInterest?.trend ?? "UNAVAILABLE", 40)
            },
            failedBreakout: {
                detected: Boolean(ctx?.failedBreakout?.detected),
                type: ctx?.failedBreakout?.type ? sanitizeUntrustedText(ctx.failedBreakout.type, 40) : null,
                barAge: ctx?.failedBreakout?.barAge ?? null
            },
            rsiDivergence15m: sanitizeUntrustedText(ctx?.rsiDivergence15m ?? "NONE", 24),
            btcContext: btcContext
                ? {
                    trendBias: sanitizeUntrustedText(btcContext.trendBias, 24),
                    regime: sanitizeUntrustedText(btcContext.regime, 32),
                    rsi14: roundFinite(btcContext.rsi14, 1) ?? 50
                }
                : null
        },
        elliottWave: {
            validityState: sanitizeUntrustedText(analysis.elliottWave?.validityState ?? "UNAVAILABLE", 24),
            primaryCount: ewPrimary
                ? {
                    id: sanitizeUntrustedText(ewPrimary.id, 32),
                    patternType: sanitizeUntrustedText(ewPrimary.patternType, 32),
                    direction: sanitizeUntrustedText(ewPrimary.direction, 16),
                    degree: sanitizeUntrustedText(ewPrimary.degree, 24),
                    currentWaveLabel: sanitizeUntrustedText(ewPrimary.currentWaveLabel, 24),
                    waveScore: Math.round(ewPrimary.waveScore),
                    invalidationLevel: roundFinite(ewPrimary.invalidationLevel, 6) ?? 0,
                    fibTargets: (ewPrimary.fibExtensions ?? []).slice(0, 3).map((f) => ({
                        label: sanitizeUntrustedText(f.label, 24),
                        price: roundFinite(f.price, 6) ?? 0
                    }))
                }
                : null,
            alternativeCounts: (analysis.elliottWave?.alternativeCounts ?? []).slice(0, 2).map((a) => ({
                id: sanitizeUntrustedText(a.id, 32),
                patternType: sanitizeUntrustedText(a.patternType, 32),
                direction: sanitizeUntrustedText(a.direction, 16),
                currentWaveLabel: sanitizeUntrustedText(a.currentWaveLabel, 24),
                waveScore: Math.round(a.waveScore)
            })),
            mtfAlignmentSummary: analysis.elliottWave?.mtfAlignment?.nestingSummary
                ? sanitizeUntrustedText(analysis.elliottWave.mtfAlignment.nestingSummary, 100)
                : null,
            reversalState: sanitizeUntrustedText(analysis.elliottWave?.reversalSignal?.state ?? "NONE", 24)
        },
        smartEntry: {
            timingState: sanitizeUntrustedText(smartEntry?.timingState ?? "NO_TRADE", 24),
            entryQualityScore: Math.round(smartEntry?.entryQualityScore ?? 0),
            isOverextended: Boolean(smartEntry?.isOverextended),
            distanceFromEma21Atr: roundFinite(smartEntry?.distanceFromEma21Atr ?? null, 3),
            entryZoneLow: roundFinite(analysis.entryZoneLow, 6),
            entryZoneHigh: roundFinite(analysis.entryZoneHigh, 6),
            confirmationCondition: sanitizeUntrustedText(smartEntry?.confirmationCondition ?? "", 140),
            activeTrapWarning: smartEntry?.activeTrapWarning ? sanitizeUntrustedText(smartEntry.activeTrapWarning, 100) : null
        },
        reversal: {
            lifecycleState: sanitizeUntrustedText(rev?.lifecycleState ?? "NORMAL", 28),
            riskLevel: sanitizeUntrustedText(rev?.riskLevel ?? "LOW", 16),
            reversalDirection: sanitizeUntrustedText(rev?.reversalDirection ?? "NONE", 24),
            reversalRiskScore: Math.round(rev?.reversalRiskScore ?? 0),
            invalidationTriggered: Boolean(rev?.invalidationTriggered),
            confirmedReversal: Boolean(rev?.confirmedReversal),
            supportingEvidence: (rev?.supportingEvidence ?? []).slice(0, 4).map((e) => sanitizeUntrustedText(e, 100)),
            conflictingFactors: (rev?.conflictingFactors ?? []).slice(0, 3).map((e) => sanitizeUntrustedText(e, 100))
        },
        risk: {
            proposedDirection: analysis.decision,
            proposedEntry: roundFinite(analysis.entryPrice, 6) ?? 0,
            stopLoss: roundFinite(analysis.stopLoss, 6) ?? 0,
            tp1: roundFinite(analysis.tp1, 6) ?? 0,
            tp2: roundFinite(analysis.tp2, 6) ?? 0,
            tp3: roundFinite(analysis.tp3, 6) ?? 0,
            netRrTp1: roundFinite(analysis.netRrTp1, 2) ?? 0,
            netRrTp2: roundFinite(analysis.netRrTp2, 2) ?? 0,
            structuralObstaclePassed: analysis.obstacleAssessment?.passed ?? true,
            structuralObstacleReason: sanitizeUntrustedText(analysis.obstacleAssessment?.reason ?? "No obstacle data", 100),
            roundTripFrictionPct: roundFinite(smartEntry?.roundTripFrictionPct ?? 0.16, 3) ?? 0.16
        },
        deterministicDecision: {
            allGatesPassed: Boolean(analysis.allGatesPassed),
            failedGates,
            quantitativeScore: Math.round(analysis.confluenceScore),
            signalQuality: sanitizeUntrustedText(analysis.signalQuality, 16),
            regime: sanitizeUntrustedText(analysis.regime, 36),
            dataQuality
        },
        adaptiveIntelligence: ctx?.adaptiveIntelligence
            ? {
                selectedStrategy: sanitizeUntrustedText(ctx.adaptiveIntelligence.selectedStrategy, 48),
                lifecycleStage: sanitizeUntrustedText(ctx.adaptiveIntelligence.lifecycleStage, 32),
                reversalState: sanitizeUntrustedText(ctx.adaptiveIntelligence.reversalState, 40),
                exhaustionScore: Math.round(ctx.adaptiveIntelligence.exhaustionScore ?? 0),
                mtfMode: sanitizeUntrustedText(ctx.adaptiveIntelligence.mtfMode, 36),
                mtfAllowsCandidate: Boolean(ctx.adaptiveIntelligence.mtfAllowsCandidate),
                mtfRequiresWait: Boolean(ctx.adaptiveIntelligence.mtfRequiresWait),
                strategyConfidence: Math.round(ctx.adaptiveIntelligence.strategyConfidence ?? 0),
                lateEntryDetected: Boolean(ctx.adaptiveIntelligence.lateEntryDetected),
                blockCodes: (ctx.adaptiveIntelligence.blockCodes ?? []).slice(0, 5).map((c) => sanitizeUntrustedText(c, 48)),
                summary: sanitizeUntrustedText(ctx.adaptiveIntelligence.summary, 180)
            }
            : null,
        historicalEvidence: (() => {
            if (ctx?.historicalEvidence) {
                const he = ctx.historicalEvidence;
                return {
                    evidenceVersion: sanitizeUntrustedText(he.evidenceVersion || "hist-v1.1", 24),
                    provenance: sanitizeUntrustedText(he.provenance || "UNKNOWN", 40),
                    reliability: sanitizeUntrustedText(he.reliability || "INSUFFICIENT_DATA", 24),
                    validatedCandlesCount: Math.max(0, Math.round(he.validatedCandlesCount ?? 0)),
                    coverageDays: Math.max(0, Math.round(he.coverageDays ?? 0)),
                    gapsDetectedCount: Math.max(0, Math.round(he.gapsDetectedCount ?? 0)),
                    missingCandlesCount: Math.max(0, Math.round(he.missingCandlesCount ?? 0)),
                    corruptCandlesFiltered: Math.max(0, Math.round(he.corruptCandlesFiltered ?? 0)),
                    sampleSize: Math.max(0, Math.round(he.sampleSize ?? 0)),
                    bullishContinuationProbPct: he.insufficientData ? null : roundFinite(he.bullishContinuationProbPct, 1),
                    bearishContinuationProbPct: he.insufficientData ? null : roundFinite(he.bearishContinuationProbPct, 1),
                    reversalProbPct: he.insufficientData ? null : roundFinite(he.reversalProbPct, 1),
                    outcomeWinRatePct: he.insufficientData ? null : roundFinite(he.outcomeWinRatePct, 1),
                    outcomeExpectancyR: he.insufficientData ? null : roundFinite(he.outcomeExpectancyR, 2),
                    scoreAdjustment: roundFinite(he.scoreAdjustment, 2),
                    riskCautionFlag: Boolean(he.riskCautionFlag),
                    insufficientData: Boolean(he.insufficientData)
                };
            }
            const hi = analysis.historicalIntelligence;
            if (!hi) return null;
            const impact = analysis.historicalEvidenceImpact ?? null;
            const insuf = hi.evidenceReliability === "INSUFFICIENT_DATA";
            const out = hi.outcomeValidation ?? null;
            const sim = hi.patternSimilarity;
            const outValid = out !== null && !(out.insufficientData ?? out.totalTradesAnalyzed <= 0) && out.totalTradesAnalyzed > 0;
            const simValid = !(sim.insufficientData ?? false) && sim.sampleSize > 0;
            return {
                evidenceVersion: sanitizeUntrustedText(hi.evidenceVersion ?? "hist-v2.0", 24),
                provenance: sanitizeUntrustedText(hi.dataProvenance ?? "LIVE_BINANCE_FUTURES", 40),
                reliability: sanitizeUntrustedText(hi.evidenceReliability, 24),
                validatedCandlesCount: Math.max(0, Math.round(hi.totalHistoricalCandles ?? 0)),
                coverageDays: Math.max(0, Math.round(hi.coverageDays ?? 0)),
                gapsDetectedCount: Math.max(0, Math.round(hi.gapsDetectedCount ?? 0)),
                missingCandlesCount: Math.max(0, Math.round(hi.missingCandlesCount ?? 0)),
                corruptCandlesFiltered: Math.max(0, Math.round(hi.corruptCandlesFiltered ?? 0)),
                sampleSize: outValid && out ? Math.max(sim.sampleSize, out.totalTradesAnalyzed) : sim.sampleSize,
                bullishContinuationProbPct: simValid ? roundFinite(sim.bullishContinuationProbabilityPct, 1) : null,
                bearishContinuationProbPct: simValid ? roundFinite(sim.bearishContinuationProbabilityPct, 1) : null,
                reversalProbPct: simValid ? roundFinite(sim.reversalProbabilityPct, 1) : null,
                outcomeWinRatePct: outValid && out ? roundFinite(out.winRatePct, 1) : null,
                outcomeExpectancyR: outValid && out ? roundFinite(out.expectancyR, 2) : null,
                scoreAdjustment: impact ? roundFinite(impact.scoreAdjustment, 2) : null,
                riskCautionFlag: Boolean(impact?.riskCautionFlag),
                insufficientData: insuf || (!simValid && !outValid)
            };
        })()
    };

    return { valid: true, issues: [], snapshot };
}

function asEnum<T extends string>(val: unknown, allowed: readonly T[]): T | null {
    if (typeof val !== "string") return null;
    const upper = val.trim().toUpperCase();
    return (allowed as readonly string[]).includes(upper) ? (upper as T) : null;
}

function asBoundedStr(val: unknown, maxLen: number): string | null {
    if (typeof val !== "string") return null;
    const trimmed = sanitizeUntrustedText(val, maxLen);
    return trimmed.length > 0 ? trimmed : null;
}

function asStrArray(val: unknown, maxItems: number, maxLen: number): string[] | null {
    if (!Array.isArray(val) || val.length === 0) return null;
    const cleaned = val
        .slice(0, maxItems)
        .map((item) => asBoundedStr(item, maxLen))
        .filter((s): s is string => s !== null);
    return cleaned.length > 0 ? cleaned : null;
}

export function validateInstitutionalAiResponseJson(
    rawText: string,
    expectedSymbol: string,
    modelUsed: string
): { valid: boolean; error?: string; result?: InstitutionalAiAnalysisResult } {
    try {
        const cleaned = rawText
            .trim()
            .replace(/^```json\s*/i, "")
            .replace(/^```\s*/i, "")
            .replace(/```$/i, "")
            .trim();
        const parsed = JSON.parse(cleaned);
        if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
            return { valid: false, error: "Response is not a JSON object" };
        }

        const respSymbol = sanitizeSymbol(parsed.symbol || expectedSymbol);
        if (respSymbol && respSymbol !== sanitizeSymbol(expectedSymbol)) {
            return { valid: false, error: `Mismatched symbol in response: ${respSymbol}` };
        }

        if (parsed.analysis_status !== "COMPLETED") {
            return { valid: false, error: "analysis_status must be COMPLETED" };
        }

        const marketBias = asEnum(parsed.market_bias, VALID_MARKET_BIAS);
        const trendMaturity = asEnum(parsed.trend_maturity, VALID_TREND_MATURITY);
        const marketRegime = asBoundedStr(parsed.market_regime, 48);

        const mtf = parsed.mtf_assessment;
        const mtfDaily = asBoundedStr(mtf?.daily, 160);
        const mtf4h = asBoundedStr(mtf?.four_hour, 160);
        const mtf1h = asBoundedStr(mtf?.one_hour, 160);
        const mtf15m = asBoundedStr(mtf?.fifteen_minute, 160);
        const mtfAlign = asEnum(mtf?.alignment, VALID_MTF_ALIGNMENT);

        const bullStrength = asEnum(parsed.bullish_case?.strength, VALID_STRENGTH);
        const bullEvidence = asStrArray(parsed.bullish_case?.evidence, 5, 160);
        const bearStrength = asEnum(parsed.bearish_case?.strength, VALID_STRENGTH);
        const bearEvidence = asStrArray(parsed.bearish_case?.evidence, 5, 160);

        const revRisk = asEnum(parsed.reversal_assessment?.risk, VALID_REVERSAL_RISK);
        const revDir = asEnum(parsed.reversal_assessment?.direction, VALID_REVERSAL_DIR);
        const revEvidence = asStrArray(parsed.reversal_assessment?.evidence, 5, 160);

        const exDetected = typeof parsed.trend_exhaustion?.detected === "boolean"
            ? parsed.trend_exhaustion.detected
            : null;
        const exEvidence = Array.isArray(parsed.trend_exhaustion?.evidence)
            ? parsed.trend_exhaustion.evidence
                .slice(0, 5)
                .map((x: unknown) => asBoundedStr(x, 160))
                .filter((x: string | null): x is string => x !== null)
            : null;

        const entryTiming = asEnum(parsed.entry_assessment?.timing, VALID_ENTRY_TIMING);
        const entryQuality = asEnum(parsed.entry_assessment?.entry_quality, VALID_ENTRY_QUALITY);
        const preferredAction = asEnum(parsed.entry_assessment?.preferred_action, VALID_PREFERRED_ACTION);
        const entryReasoning = asBoundedStr(parsed.entry_assessment?.reasoning, 260);

        const ewPrimary = asBoundedStr(parsed.elliott_assessment?.primary_count_assessment, 200);
        const ewAlt = asBoundedStr(parsed.elliott_assessment?.alternative_count_assessment, 200);
        const ewInvalidation = typeof parsed.elliott_assessment?.invalidation_respected === "boolean"
            ? parsed.elliott_assessment.invalidation_respected
            : null;

        const primDir = asEnum(parsed.primary_scenario?.direction, VALID_SCENARIO_DIRECTION);
        const primConf = asBoundedStr(parsed.primary_scenario?.confirmation, 200);
        const primInv = asBoundedStr(parsed.primary_scenario?.invalidation, 200);

        const altDir = asEnum(parsed.alternative_scenario?.direction, VALID_SCENARIO_DIRECTION);
        const altConf = asBoundedStr(parsed.alternative_scenario?.confirmation, 200);
        const altInv = asBoundedStr(parsed.alternative_scenario?.invalidation, 200);

        const counterOpp = asStrArray(parsed.counter_argument?.strongest_opposing_evidence, 4, 180);
        const counterFail = asBoundedStr(parsed.counter_argument?.thesis_failure_condition, 200);

        const finalDecision = asEnum(parsed.final_decision, VALID_GEMINI_DECISION);
        const reasonCodes = asStrArray(parsed.reason_codes, 8, 48);
        const explanation = asBoundedStr(parsed.explanation, 420);
        const dataQuality = asEnum(parsed.data_quality, VALID_DATA_QUALITY);

        if (
            !marketBias || !trendMaturity || !marketRegime ||
            !mtfDaily || !mtf4h || !mtf1h || !mtf15m || !mtfAlign ||
            !bullStrength || !bullEvidence || !bearStrength || !bearEvidence ||
            !revRisk || !revDir || !revEvidence ||
            exDetected === null || exEvidence === null ||
            !entryTiming || !entryQuality || !preferredAction || !entryReasoning ||
            !ewPrimary || !ewAlt || ewInvalidation === null ||
            !primDir || !primConf || !primInv ||
            !altDir || !altConf || !altInv ||
            !counterOpp || !counterFail ||
            !finalDecision || !reasonCodes || !explanation || !dataQuality
        ) {
            return { valid: false, error: "Missing or invalid required InstitutionalAiAnalysisResult field(s)" };
        }

        return {
            valid: true,
            result: {
                symbol: sanitizeSymbol(expectedSymbol),
                analysis_status: "COMPLETED",
                market_bias: marketBias,
                trend_maturity: trendMaturity,
                market_regime: marketRegime,
                mtf_assessment: {
                    daily: mtfDaily,
                    four_hour: mtf4h,
                    one_hour: mtf1h,
                    fifteen_minute: mtf15m,
                    alignment: mtfAlign
                },
                bullish_case: {
                    strength: bullStrength,
                    evidence: bullEvidence
                },
                bearish_case: {
                    strength: bearStrength,
                    evidence: bearEvidence
                },
                reversal_assessment: {
                    risk: revRisk,
                    direction: revDir,
                    evidence: revEvidence
                },
                trend_exhaustion: {
                    detected: exDetected,
                    evidence: exEvidence
                },
                entry_assessment: {
                    timing: entryTiming,
                    entry_quality: entryQuality,
                    preferred_action: preferredAction,
                    reasoning: entryReasoning
                },
                elliott_assessment: {
                    primary_count_assessment: ewPrimary,
                    alternative_count_assessment: ewAlt,
                    invalidation_respected: ewInvalidation
                },
                primary_scenario: {
                    direction: primDir,
                    confirmation: primConf,
                    invalidation: primInv
                },
                alternative_scenario: {
                    direction: altDir,
                    confirmation: altConf,
                    invalidation: altInv
                },
                counter_argument: {
                    strongest_opposing_evidence: counterOpp,
                    thesis_failure_condition: counterFail
                },
                final_decision: finalDecision,
                reason_codes: reasonCodes,
                explanation,
                data_quality: dataQuality,
                model_used: sanitizeUntrustedText(modelUsed, 64)
            }
        };
    } catch (e: any) {
        return { valid: false, error: `JSON parse failed: ${e?.message ?? String(e)}` };
    }
}
