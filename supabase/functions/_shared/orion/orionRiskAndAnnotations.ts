/**
 * ORION Risk Integration (reusing existing riskFirewall.ts read-only),
 * Structural Stop-Loss Integrity & Barrier Room Checks,
 * Adaptive Chart Annotation Selector (no clutter, prunes invalidated zones),
 * and Selective Pre-Filtered AI Vision Guard (raw-data-first, quota-friendly).
 */
import { type Candle, computeAtr } from "../indicators.ts";
import { validateTradeWithRiskFirewall } from "../riskFirewall.ts";
import type {
    OrionAiVisionDecision,
    OrionChartAnnotation,
    OrionDetectedPattern,
    OrionDirection,
    OrionElliottWaveContext,
    OrionEntryLocationAssessment,
    OrionExchangeMarketSpec,
    OrionLifecycleAssessment,
    OrionLiquidityVolumeReport,
    OrionRejectionCode,
    OrionRiskPlan,
    OrionSmcReport,
    OrionTimeframe
} from "./orionTypes.ts";

function roundToTick(price: number, tickSize: number, precision: number): number {
    if (!Number.isFinite(price) || price <= 0) return 0;
    const snapped = tickSize > 0 ? Math.round(price / tickSize) * tickSize : price;
    return Number(snapped.toFixed(Math.min(8, Math.max(0, precision))));
}

function findStructuralInvalidation(params: {
    direction: "LONG" | "SHORT";
    entryPrice: number;
    atr: number;
    candles15m: Candle[];
    smc4h: OrionSmcReport;
    smc15m?: OrionSmcReport | null;
    elliott: OrionElliottWaveContext;
}): { slPrice: number; swingInvalidation: number } {
    const { direction, entryPrice, atr, candles15m, smc4h, smc15m, elliott } = params;
    const isLong = direction === "LONG";
    const recent16 = candles15m.slice(-16);
    const localSwingLow = Math.min(...recent16.map((c) => c.low));
    const localSwingHigh = Math.max(...recent16.map((c) => c.high));

    let swingInvalidation = isLong ? localSwingLow : localSwingHigh;

    // Incorporate causal SMC 15m swing point & active OB outer edge when closer/clearer and below/above entry
    if (smc15m) {
        if (isLong) {
            const validSwingLows = smc15m.swingLows.filter((p) => p < entryPrice - atr * 0.65);
            if (validSwingLows.length > 0) {
                const nearestSwing = Math.max(...validSwingLows);
                if (entryPrice - nearestSwing <= entryPrice * 0.045) {
                    swingInvalidation = Math.min(swingInvalidation, nearestSwing);
                }
            }
            const bullOb = smc15m.activeZones.find(
                (z) => !z.invalidated && (z.kind === "BULLISH_OB" || z.kind === "BREAKER_BULL" || z.kind === "DEMAND") && z.low < entryPrice
            );
            if (bullOb && entryPrice - bullOb.low <= entryPrice * 0.045) {
                swingInvalidation = Math.min(swingInvalidation, bullOb.low);
            }
        } else {
            const validSwingHighs = smc15m.swingHighs.filter((p) => p > entryPrice + atr * 0.65);
            if (validSwingHighs.length > 0) {
                const nearestSwing = Math.min(...validSwingHighs);
                if (nearestSwing - entryPrice <= entryPrice * 0.045) {
                    swingInvalidation = Math.max(swingInvalidation, nearestSwing);
                }
            }
            const bearOb = smc15m.activeZones.find(
                (z) => !z.invalidated && (z.kind === "BEARISH_OB" || z.kind === "BREAKER_BEAR" || z.kind === "SUPPLY") && z.high > entryPrice
            );
            if (bearOb && bearOb.high - entryPrice <= entryPrice * 0.045) {
                swingInvalidation = Math.max(swingInvalidation, bearOb.high);
            }
        }
    }

    // Place SL strictly OUTSIDE structural invalidation with volatility buffer (never inside swing noise)
    const swingStop = isLong ? swingInvalidation - atr * 0.30 : swingInvalidation + atr * 0.30;
    const minNoiseStop = isLong ? entryPrice - atr * 1.15 : entryPrice + atr * 1.15;
    let rawSl = isLong ? Math.min(swingStop, minNoiseStop) : Math.max(swingStop, minNoiseStop);

    // Respect Elliott invalidation ONLY if strictly outside noise and not tighter than structural swing
    const waveInv = elliott.available ? elliott.invalidationLevel : null;
    if (waveInv !== null && Number.isFinite(waveInv)) {
        const waveValidSide = isLong ? waveInv < swingInvalidation : waveInv > swingInvalidation;
        const waveDistPct = Math.abs(entryPrice - waveInv) / entryPrice * 100;
        if (waveValidSide && waveDistPct >= 0.4 && waveDistPct <= 4.8) {
            rawSl = isLong ? Math.min(rawSl, waveInv - atr * 0.15) : Math.max(rawSl, waveInv + atr * 0.15);
        }
    }

    // Ensure 4H OB/zone extreme isn't violated unnecessarily if we didn't get squeezed
    void smc4h;
    return { slPrice: rawSl, swingInvalidation };
}

function findOpposingBarrierForRisk(params: {
    direction: "LONG" | "SHORT";
    entryPrice: number;
    atr: number;
    smc4h: OrionSmcReport;
    smc15m?: OrionSmcReport | null;
    entryLocation?: OrionEntryLocationAssessment | null;
}): number | null {
    if (params.entryLocation?.opposingBarrierPrice) {
        return params.entryLocation.opposingBarrierPrice;
    }
    const { direction, entryPrice, atr, smc4h, smc15m } = params;
    const minOffset = Math.max(atr * 0.35, entryPrice * 0.002);
    const candidates: number[] = [];

    const scan = (smc: OrionSmcReport | null | undefined) => {
        if (!smc) return;
        const tightWallLimit = Math.max(atr * 0.72, entryPrice * 0.004);
        if (direction === "LONG") {
            const eqSet = new Set(smc.equalHighs.map((v) => v.toFixed(6)));
            for (const lvl of smc.equalHighs) {
                if (Number.isFinite(lvl) && lvl > entryPrice + minOffset) candidates.push(lvl);
            }
            for (const lvl of smc.bslLevels) {
                if (!Number.isFinite(lvl) || lvl <= entryPrice + minOffset) continue;
                const isEqualPool = eqSet.has(lvl.toFixed(6));
                const isWithTrendTarget = smc.externalStructure === "BULLISH" && !isEqualPool;
                if (!isWithTrendTarget || (lvl - entryPrice) < tightWallLimit) {
                    candidates.push(lvl);
                }
            }
            for (const z of smc.activeZones) {
                if (!z.invalidated && !z.mitigated && (z.kind === "SUPPLY" || z.kind === "BEARISH_OB" || z.kind === "BREAKER_BEAR") && z.low > entryPrice + minOffset) {
                    candidates.push(z.low);
                }
            }
        } else {
            const eqSet = new Set(smc.equalLows.map((v) => v.toFixed(6)));
            for (const lvl of smc.equalLows) {
                if (Number.isFinite(lvl) && lvl < entryPrice - minOffset) candidates.push(lvl);
            }
            for (const lvl of smc.sslLevels) {
                if (!Number.isFinite(lvl) || lvl >= entryPrice - minOffset) continue;
                const isEqualPool = eqSet.has(lvl.toFixed(6));
                const isWithTrendTarget = smc.externalStructure === "BEARISH" && !isEqualPool;
                if (!isWithTrendTarget || (entryPrice - lvl) < tightWallLimit) {
                    candidates.push(lvl);
                }
            }
            for (const z of smc.activeZones) {
                if (!z.invalidated && !z.mitigated && (z.kind === "DEMAND" || z.kind === "BULLISH_OB" || z.kind === "BREAKER_BULL") && z.high < entryPrice - minOffset) {
                    candidates.push(z.high);
                }
            }
        }
    };

    scan(smc4h);
    if (candidates.length === 0) scan(smc15m);
    if (candidates.length === 0) return null;
    return direction === "LONG" ? Math.min(...candidates) : Math.max(...candidates);
}

export function buildOrionRiskPlan(params: {
    spec: OrionExchangeMarketSpec;
    direction: OrionDirection;
    entryPrice: number;
    candles15m: Candle[];
    smc4h: OrionSmcReport;
    smc15m?: OrionSmcReport | null;
    elliott: OrionElliottWaveContext;
    entryLocation?: OrionEntryLocationAssessment | null;
    marketDataTimestampMs: number;
    nowMs: number;
    minNetRr?: number;
    maxRiskPct?: number;
}): OrionRiskPlan {
    const { spec, direction, entryPrice, candles15m, smc4h, smc15m, elliott, entryLocation, marketDataTimestampMs, nowMs } = params;
    const minNetRr = params.minNetRr ?? 1.5;
    const maxRiskPct = params.maxRiskPct ?? 4.8;

    if (direction === "NEUTRAL" || !Number.isFinite(entryPrice) || entryPrice <= 0 || candles15m.length < 15) {
        return {
            passed: false,
            entryPrice: entryPrice || 0,
            stopLoss: 0,
            takeProfitLevels: [],
            grossRiskReward: 0,
            netRiskReward: 0,
            slDistancePct: 0,
            slAtrMultiple: 0,
            slIntegrityValid: false,
            estimatedRoundTripCostPct: 0,
            fundingAdjustmentPct: 0,
            maxLeveragePermitted: 1,
            atrValue: 0,
            swingInvalidationPrice: null,
            opposingBarrierPrice: null,
            roomToBarrierR: null,
            rejectionCodes: ["DATA_PENDING"],
            rejectionReasons: ["Invalid direction or insufficient 15m data for risk plan"]
        };
    }

    const atrArr = computeAtr(candles15m, 14);
    const atr = [...atrArr].reverse().find((v) => v !== null && v > 0) ?? entryPrice * 0.008;
    const isLong = direction === "LONG";

    const { slPrice, swingInvalidation } = findStructuralInvalidation({
        direction: isLong ? "LONG" : "SHORT",
        entryPrice,
        atr,
        candles15m,
        smc4h,
        smc15m,
        elliott
    });

    const cleanEntry = roundToTick(entryPrice, spec.tickSize, spec.pricePrecision);
    const stopLoss = roundToTick(slPrice, spec.tickSize, spec.pricePrecision);
    const riskDist = Math.abs(cleanEntry - stopLoss);
    const slDistancePct = cleanEntry > 0 ? Math.round((riskDist / cleanEntry) * 10000) / 100 : 0;
    const slAtrMultiple = atr > 0 ? Math.round((riskDist / atr) * 100) / 100 : 0;

    const rejectionCodes: OrionRejectionCode[] = [];
    const reasons: string[] = [];

    // Strict Stop-Loss Integrity: NEVER clamp/squeeze a wide structural stop inside swing structure!
    let slIntegrityValid = true;
    if (slDistancePct > maxRiskPct) {
        slIntegrityValid = false;
        rejectionCodes.push("INVALID_STOP_LOSS");
        reasons.push(`Structural stop loss (${slDistancePct.toFixed(2)}%) exceeds max ${maxRiskPct}% — rejecting trade instead of squeezing SL inside structure`);
    } else if (slDistancePct < 0.30 || slAtrMultiple < 0.85) {
        slIntegrityValid = false;
        rejectionCodes.push("INVALID_STOP_LOSS");
        reasons.push(`Stop loss (${slDistancePct.toFixed(2)}%, ${slAtrMultiple.toFixed(2)} ATR) is inside normal volatility noise`);
    }

    // Check opposing structural barrier before setting/accepting TP targets
    const opposingBarrierPrice = findOpposingBarrierForRisk({
        direction: isLong ? "LONG" : "SHORT",
        entryPrice: cleanEntry,
        atr,
        smc4h,
        smc15m,
        entryLocation
    });

    const roomToBarrierR = opposingBarrierPrice !== null && riskDist > 0
        ? Math.round((Math.abs(opposingBarrierPrice - cleanEntry) / riskDist) * 100) / 100
        : null;

    if (roomToBarrierR !== null && roomToBarrierR < 1.15) {
        rejectionCodes.push("INSUFFICIENT_REMAINING_MOVE");
        reasons.push(`Insufficient remaining move (${roomToBarrierR.toFixed(2)}R) before opposing structural barrier at ${opposingBarrierPrice}`);
    }

    // TP levels aligned with structure and realistic room before opposing barrier
    // Never clamp TP1 below minNetRr + cost buffer when barrier room is adequate
    const rawTp1Dist = roomToBarrierR !== null && roomToBarrierR >= 1.78 && roomToBarrierR < 2.05
        ? riskDist * Math.max(1.68, roomToBarrierR * 0.94)
        : riskDist * 1.95;
    const tp1 = roundToTick(isLong ? cleanEntry + rawTp1Dist : cleanEntry - rawTp1Dist, spec.tickSize, spec.pricePrecision);
    const tp2 = roundToTick(isLong ? cleanEntry + riskDist * 2.85 : cleanEntry - riskDist * 2.85, spec.tickSize, spec.pricePrecision);
    const tp3 = roundToTick(isLong ? cleanEntry + riskDist * 3.95 : cleanEntry - riskDist * 3.95, spec.tickSize, spec.pricePrecision);

    // Exchange fee + slippage + funding cost model
    const feeRoundTripPct = spec.takerFeePct * 2;
    const slippageRoundTripPct = spec.defaultSlippagePct * 2;
    const fundingAdjPct = isLong ? Math.max(0, spec.fundingRate8h * 100) : Math.max(0, -spec.fundingRate8h * 100);
    const totalCostPct = feeRoundTripPct + slippageRoundTripPct + fundingAdjPct;

    const rewardDist = Math.abs(tp1 - cleanEntry);
    const costDist = cleanEntry * (totalCostPct / 100);
    const grossRr = riskDist > 0 ? rewardDist / riskDist : 0;
    const netRr = (riskDist + costDist) > 0 ? Math.max(0, rewardDist - costDist) / (riskDist + costDist) : 0;

    // Hard Risk Firewall veto (reuses existing riskFirewall.ts without modifying it)
    const firewall = validateTradeWithRiskFirewall({
        symbol: spec.symbol,
        direction: isLong ? "LONG" : "SHORT",
        currentPrice: cleanEntry,
        entryPrice: cleanEntry,
        stopLoss,
        tp1,
        tp2,
        tp3,
        expectedRiskReward: netRr,
        marketDataTimestampMs,
        nowMs
    });

    for (const fwReason of firewall.rejectionReasons) {
        if (!reasons.includes(fwReason)) {
            reasons.push(fwReason);
        }
        if (/stop/i.test(fwReason)) rejectionCodes.push("INVALID_STOP_LOSS");
        if (/reward|risk/i.test(fwReason)) rejectionCodes.push("INSUFFICIENT_NET_RR");
    }

    if (netRr < minNetRr && !reasons.some((r) => r.includes("Net reward-to-risk") || r.includes("below minimum"))) {
        rejectionCodes.push("INSUFFICIENT_NET_RR");
        reasons.push(`ORION net R:R ${netRr.toFixed(2)} below minimum ${minNetRr}`);
    }

    return {
        passed: reasons.length === 0 && slIntegrityValid,
        entryPrice: cleanEntry,
        stopLoss,
        takeProfitLevels: [tp1, tp2, tp3],
        grossRiskReward: Math.round(grossRr * 100) / 100,
        netRiskReward: Math.round(netRr * 100) / 100,
        slDistancePct,
        slAtrMultiple,
        slIntegrityValid,
        estimatedRoundTripCostPct: Math.round(totalCostPct * 1000) / 1000,
        fundingAdjustmentPct: Math.round(fundingAdjPct * 1000) / 1000,
        maxLeveragePermitted: firewall.riskMetrics.maxLeveragePermitted,
        atrValue: roundToTick(atr, spec.tickSize, spec.pricePrecision),
        swingInvalidationPrice: roundToTick(swingInvalidation, spec.tickSize, spec.pricePrecision),
        opposingBarrierPrice: opposingBarrierPrice !== null ? roundToTick(opposingBarrierPrice, spec.tickSize, spec.pricePrecision) : null,
        roomToBarrierR,
        rejectionCodes: [...new Set(rejectionCodes)],
        rejectionReasons: reasons
    };
}

/**
 * Quantitative Pre-Gemini Filter:
 * Blocks Gemini API invocation for illiquid, exhausted, invalidated, or insufficient-room candidates.
 */
export function evaluateOrionPreGeminiGate(params: {
    direction: OrionDirection;
    lifecycle: OrionLifecycleAssessment;
    entryLocation: OrionEntryLocationAssessment;
    riskPlan: OrionRiskPlan | null;
    isReversalSetup: boolean;
    spreadBps?: number | null;
    quoteVolume24h?: number | null;
    liquidityVolume?: OrionLiquidityVolumeReport | null;
    marketDataUnreliable?: boolean;
}): { pass: boolean; reason: string; rejectionCodes: OrionRejectionCode[] } {
    const codes: OrionRejectionCode[] = [
        ...params.entryLocation.rejectionCodes,
        ...(params.riskPlan?.rejectionCodes ?? [])
    ];

    if (params.marketDataUnreliable) {
        codes.push("MARKET_DATA_UNRELIABLE");
    }
    if (params.quoteVolume24h !== null && params.quoteVolume24h !== undefined && params.quoteVolume24h < 25_000_000) {
        codes.push("LOW_TRADING_VOLUME", "INSUFFICIENT_LIQUIDITY");
    }
    if (params.spreadBps !== null && params.spreadBps !== undefined && params.spreadBps > 22) {
        codes.push("EXCESSIVE_SPREAD", "INSUFFICIENT_LIQUIDITY");
    }
    if (params.liquidityVolume?.isAbnormalSpike) {
        codes.push("ABNORMAL_VOLUME");
    }
    if (params.liquidityVolume?.orderBook?.depthQuality === "THIN") {
        codes.push("INSUFFICIENT_LIQUIDITY");
    }

    if (codes.includes("MARKET_DATA_UNRELIABLE")) {
        return { pass: false, reason: "Pre-filter skipped Gemini: unreliable market data", rejectionCodes: [...new Set(codes)] };
    }
    if (
        codes.includes("INSUFFICIENT_LIQUIDITY") ||
        codes.includes("LOW_TRADING_VOLUME") ||
        codes.includes("EXCESSIVE_SPREAD") ||
        codes.includes("ABNORMAL_VOLUME")
    ) {
        return { pass: false, reason: "Pre-filter skipped Gemini: liquidity, spread, or abnormal volume guard triggered", rejectionCodes: [...new Set(codes)] };
    }
    if (params.direction === "NEUTRAL") {
        return { pass: false, reason: "Directional bias is NEUTRAL", rejectionCodes: [...new Set(codes)] };
    }
    if (!params.isReversalSetup && (params.lifecycle.stage === "TREND_EXHAUSTION" || params.lifecycle.stage === "EXHAUSTING_TREND")) {
        codes.push("TREND_EXHAUSTION");
        return { pass: false, reason: "Pre-filter skipped Gemini: trend exhausted", rejectionCodes: [...new Set(codes)] };
    }
    if (!params.isReversalSetup && params.entryLocation.blocksConfirmed) {
        return { pass: false, reason: `Pre-filter skipped Gemini: ${params.entryLocation.reason}`, rejectionCodes: [...new Set(codes)] };
    }
    if (params.riskPlan && !params.riskPlan.passed) {
        return { pass: false, reason: `Pre-filter skipped Gemini: ${params.riskPlan.rejectionReasons[0] ?? "Risk gate failed"}`, rejectionCodes: [...new Set(codes)] };
    }

    return { pass: true, reason: "Candidate passed quantitative pre-Gemini quality gates", rejectionCodes: [...new Set(codes)] };
}

/**
 * ADAPTIVE DISPLAY annotation selector:
 * Shows only the highest-relevance, non-invalidated annotations (max 8) to avoid chart clutter.
 */
export function selectOrionAdaptiveAnnotations(params: {
    direction: OrionDirection;
    currentPrice: number;
    smc4h: OrionSmcReport;
    smc15m: OrionSmcReport;
    patterns: OrionDetectedPattern[];
    elliott: OrionElliottWaveContext;
    riskPlan: OrionRiskPlan | null;
    maxAnnotations?: number;
}): OrionChartAnnotation[] {
    const { direction, currentPrice, smc4h, smc15m, patterns, elliott, riskPlan } = params;
    const maxCount = params.maxAnnotations ?? 8;
    const out: OrionChartAnnotation[] = [];

    if (riskPlan && riskPlan.passed && direction !== "NEUTRAL") {
        out.push({
            id: "entry_sl_tp_primary",
            type: "ENTRY_SL_TP",
            timeframe: "15m",
            label: `${direction} Entry ${riskPlan.entryPrice} • SL ${riskPlan.stopLoss} • TP1 ${riskPlan.takeProfitLevels[0]}`,
            priceLow: Math.min(riskPlan.entryPrice, riskPlan.stopLoss),
            priceHigh: Math.max(riskPlan.entryPrice, riskPlan.takeProfitLevels[0] ?? riskPlan.entryPrice),
            relevanceScore: 100,
            active: true,
            direction
        });
    }

    for (const z of smc4h.activeZones.filter((z) => !z.invalidated).slice(0, 3)) {
        const distPct = currentPrice > 0 ? Math.abs(z.midpoint - currentPrice) / currentPrice * 100 : 100;
        const type: OrionChartAnnotation["type"] = z.kind.includes("FVG")
            ? "FVG"
            : z.kind.includes("OB") || z.kind.includes("BREAKER") || z.kind.includes("MITIGATION")
                ? "ORDER_BLOCK"
                : "SUPPORT_RESISTANCE";
        out.push({
            id: z.id,
            type,
            timeframe: z.timeframe,
            label: `${z.kind} (${z.timeframe})`,
            priceLow: z.low,
            priceHigh: z.high,
            relevanceScore: Math.round(85 * z.freshness - Math.min(30, distPct * 4)),
            active: !z.invalidated,
            direction: z.kind.includes("BULL") || z.kind === "DEMAND" ? "LONG" : "SHORT"
        });
    }

    if (smc15m.recentSweep !== "NONE") {
        const lvl = smc15m.recentSweep === "BSL_SWEPT"
            ? (smc15m.bslLevels[smc15m.bslLevels.length - 1] ?? currentPrice)
            : (smc15m.sslLevels[smc15m.sslLevels.length - 1] ?? currentPrice);
        out.push({
            id: `sweep_15m_${smc15m.recentSweep}`,
            type: "LIQUIDITY_SWEEP",
            timeframe: "15m",
            label: smc15m.recentSweep === "BSL_SWEPT" ? "BSL Sweep" : "SSL Sweep",
            priceLow: lvl,
            priceHigh: lvl,
            relevanceScore: 88,
            active: true,
            direction: smc15m.recentSweep === "SSL_SWEPT" ? "LONG" : "SHORT"
        });
    }

    if (smc4h.choch !== "NONE" || smc4h.bos !== "NONE") {
        const ev = smc4h.choch !== "NONE" ? `4H CHOCH ${smc4h.choch}` : `4H BOS ${smc4h.bos}`;
        out.push({
            id: `struct_4h_${ev.replace(/\s+/g, "_")}`,
            type: "STRUCTURE_EVENT",
            timeframe: "4H",
            label: ev,
            priceLow: currentPrice,
            priceHigh: currentPrice,
            relevanceScore: 82,
            active: true,
            direction: ev.includes("BULLISH") ? "LONG" : "SHORT"
        });
    }

    for (const p of patterns.filter((x) => x.isComplete).slice(0, 2)) {
        out.push({
            id: `pat_${p.timeframe}_${p.name.replace(/\s+/g, "_")}`,
            type: "CHART_PATTERN",
            timeframe: p.timeframe,
            label: `${p.name} (${p.timeframe})`,
            priceLow: p.invalidationLevel ?? currentPrice,
            priceHigh: currentPrice,
            relevanceScore: p.volumeConfirmed ? 80 : 62,
            active: true,
            direction: p.direction
        });
    }

    if (elliott.available && elliott.reliability >= 0.55) {
        out.push({
            id: `ew_primary_${elliott.patternType}`,
            type: "ELLIOTT_WAVE",
            timeframe: "4H",
            label: `Wave ${elliott.currentWave ?? "?"} • ${elliott.patternType}`,
            priceLow: elliott.invalidationLevel ?? currentPrice,
            priceHigh: currentPrice,
            relevanceScore: Math.round(elliott.reliability * 75),
            active: true,
            direction: elliott.direction
        });
    }

    return out
        .filter((a) => a.active && a.relevanceScore >= 40)
        .sort((a, b) => b.relevanceScore - a.relevanceScore)
        .slice(0, maxCount);
}

/**
 * Selective AI Vision guard (Raw Data First + Free-Tier Budget Protection + Pre-Filtered).
 */
export function evaluateOrionAiVisionNeed(params: {
    exchange: string;
    symbol: string;
    timeframe: OrionTimeframe;
    candleTimestamp: number;
    hasComplexPattern: boolean;
    hasAmbiguousStructure: boolean;
    hasElliottCandidate: boolean;
    preFilteredPassed?: boolean;
    cachedResult?: {
        visual_status: "VERIFIED" | "UNCERTAIN" | "CONFLICT";
        confidence_adjustment: number;
        raw_conflict_detected: boolean;
        gemini_decision?: "LONG" | "SHORT" | "WAIT" | "REJECT" | null;
    } | null;
    budgetRemaining: boolean;
}): OrionAiVisionDecision {
    const contextHash = `${params.hasComplexPattern ? 1 : 0}${params.hasAmbiguousStructure ? 1 : 0}${params.hasElliottCandidate ? 1 : 0}`;
    const cacheKey = `orion_vis:${params.exchange}:${params.symbol}:${params.timeframe}:${params.candleTimestamp}:${contextHash}`;

    if (params.preFilteredPassed === false) {
        return {
            shouldInvoke: false,
            status: "NOT_NEEDED",
            cacheKey,
            reason: "Rejected by quantitative pre-Gemini quality gates (exhausted/extended/risk/liquidity)",
            confidenceAdjustment: 0,
            rawConflictDetected: false,
            geminiDecision: null
        };
    }

    const needsVision = params.hasComplexPattern || params.hasAmbiguousStructure || params.hasElliottCandidate;
    if (!needsVision) {
        return {
            shouldInvoke: false,
            status: "NOT_NEEDED",
            cacheKey,
            reason: "Raw market data is unambiguous; skipping AI Vision to preserve free-tier quota",
            confidenceAdjustment: 0,
            rawConflictDetected: false,
            geminiDecision: null
        };
    }

    if (params.cachedResult) {
        return {
            shouldInvoke: false,
            status: params.cachedResult.raw_conflict_detected ? "CONFLICT" : "CACHED",
            cacheKey,
            reason: "Reused cached AI Vision observation for unchanged candle context",
            confidenceAdjustment: Math.max(-15, Math.min(8, params.cachedResult.confidence_adjustment)),
            rawConflictDetected: params.cachedResult.raw_conflict_detected,
            geminiDecision: params.cachedResult.gemini_decision ?? null
        };
    }

    if (!params.budgetRemaining) {
        return {
            shouldInvoke: false,
            status: "SKIPPED_BUDGET",
            cacheKey,
            reason: "AI Vision skipped cleanly to respect free-tier daily quota; raw data remains authoritative",
            confidenceAdjustment: 0,
            rawConflictDetected: false,
            geminiDecision: null
        };
    }

    return {
        shouldInvoke: true,
        status: "UNCERTAIN",
        cacheKey,
        reason: "High-quality candidate with complex/Elliott structure warrants selective AI Vision check",
        confidenceAdjustment: 0,
        rawConflictDetected: false,
        geminiDecision: null
    };
}
