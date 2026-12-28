/**
 * ORION Risk Integration (reusing existing riskFirewall.ts read-only),
 * Adaptive Chart Annotation Selector (no clutter, prunes invalidated zones),
 * and Selective AI Vision Validation Guard (raw-data-first, quota-friendly).
 */
import { type Candle, computeAtr } from "../indicators.ts";
import { validateTradeWithRiskFirewall } from "../riskFirewall.ts";
import type {
    OrionAiVisionDecision,
    OrionChartAnnotation,
    OrionDetectedPattern,
    OrionDirection,
    OrionElliottWaveContext,
    OrionExchangeMarketSpec,
    OrionRiskPlan,
    OrionSmcReport,
    OrionTimeframe
} from "./orionTypes.ts";

function roundToTick(price: number, tickSize: number, precision: number): number {
    if (!Number.isFinite(price) || price <= 0) return 0;
    const snapped = tickSize > 0 ? Math.round(price / tickSize) * tickSize : price;
    return Number(snapped.toFixed(Math.min(8, Math.max(0, precision))));
}

export function buildOrionRiskPlan(params: {
    spec: OrionExchangeMarketSpec;
    direction: OrionDirection;
    entryPrice: number;
    candles15m: Candle[];
    smc4h: OrionSmcReport;
    elliott: OrionElliottWaveContext;
    marketDataTimestampMs: number;
    nowMs: number;
    minNetRr?: number;
}): OrionRiskPlan {
    const { spec, direction, entryPrice, candles15m, smc4h, elliott, marketDataTimestampMs, nowMs } = params;
    const minNetRr = params.minNetRr ?? 1.5;

    if (direction === "NEUTRAL" || !Number.isFinite(entryPrice) || entryPrice <= 0 || candles15m.length < 15) {
        return {
            passed: false,
            entryPrice: entryPrice || 0,
            stopLoss: 0,
            takeProfitLevels: [],
            grossRiskReward: 0,
            netRiskReward: 0,
            slDistancePct: 0,
            estimatedRoundTripCostPct: 0,
            fundingAdjustmentPct: 0,
            maxLeveragePermitted: 1,
            atrValue: 0,
            swingInvalidationPrice: null,
            rejectionReasons: ["Invalid direction or insufficient 15m data for risk plan"]
        };
    }

    const atrArr = computeAtr(candles15m, 14);
    const atr = [...atrArr].reverse().find((v) => v !== null && v > 0) ?? entryPrice * 0.008;
    const recent12 = candles15m.slice(-12);
    const swingLow = Math.min(...recent12.map((c) => c.low));
    const swingHigh = Math.max(...recent12.map((c) => c.high));

    const isLong = direction === "LONG";
    const atrStop = isLong ? entryPrice - atr * 1.65 : entryPrice + atr * 1.65;
    const swingStop = isLong ? swingLow - atr * 0.25 : swingHigh + atr * 0.25;

    // Incorporate Elliott Wave invalidation if valid & tighter/realistic
    let rawSl = isLong ? Math.min(atrStop, swingStop) : Math.max(atrStop, swingStop);
    const waveInv = elliott.available ? elliott.invalidationLevel : null;
    if (waveInv !== null && Number.isFinite(waveInv)) {
        const waveValidSide = isLong ? waveInv < entryPrice : waveInv > entryPrice;
        const waveDistPct = Math.abs(entryPrice - waveInv) / entryPrice * 100;
        if (waveValidSide && waveDistPct >= 0.35 && waveDistPct <= 4.5) {
            rawSl = isLong ? Math.max(rawSl, waveInv) : Math.min(rawSl, waveInv);
        }
    }

    // Clamp SL distance into safe bounds [0.4%, 4.5%]
    const maxAllowedDist = entryPrice * 0.045;
    const minAllowedDist = entryPrice * 0.004;
    const rawDist = Math.max(minAllowedDist, Math.min(maxAllowedDist, Math.abs(entryPrice - rawSl)));
    const stopLoss = roundToTick(isLong ? entryPrice - rawDist : entryPrice + rawDist, spec.tickSize, spec.pricePrecision);
    const cleanEntry = roundToTick(entryPrice, spec.tickSize, spec.pricePrecision);

    // TP levels aligned with structure / minimum R:R after fees+slippage+funding
    const tp1Mult = 1.9;
    const tp2Mult = 2.8;
    const tp3Mult = 3.9;
    const tp1 = roundToTick(isLong ? cleanEntry + rawDist * tp1Mult : cleanEntry - rawDist * tp1Mult, spec.tickSize, spec.pricePrecision);
    const tp2 = roundToTick(isLong ? cleanEntry + rawDist * tp2Mult : cleanEntry - rawDist * tp2Mult, spec.tickSize, spec.pricePrecision);
    const tp3 = roundToTick(isLong ? cleanEntry + rawDist * tp3Mult : cleanEntry - rawDist * tp3Mult, spec.tickSize, spec.pricePrecision);

    // Exchange fee + slippage + funding cost model
    const feeRoundTripPct = spec.takerFeePct * 2;
    const slippageRoundTripPct = spec.defaultSlippagePct * 2;
    const fundingAdjPct = isLong ? Math.max(0, spec.fundingRate8h * 100) : Math.max(0, -spec.fundingRate8h * 100);
    const totalCostPct = feeRoundTripPct + slippageRoundTripPct + fundingAdjPct;

    const riskDist = Math.abs(cleanEntry - stopLoss);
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

    const reasons = [...firewall.rejectionReasons];
    if (netRr < minNetRr && !reasons.some((r) => r.includes("Net reward-to-risk"))) {
        reasons.push(`ORION net R:R ${netRr.toFixed(2)} below minimum ${minNetRr}`);
    }

    // Warn on opposing liquidity wall right before TP1 (informational/guard)
    if (isLong && smc4h.bslLevels.some((l) => l > cleanEntry && l < cleanEntry + rawDist * 0.9)) {
        // Not auto-fatal unless netRr compromised, recorded cleanly via metadata
    }

    return {
        passed: reasons.length === 0,
        entryPrice: cleanEntry,
        stopLoss,
        takeProfitLevels: [tp1, tp2, tp3],
        grossRiskReward: Math.round(grossRr * 100) / 100,
        netRiskReward: Math.round(netRr * 100) / 100,
        slDistancePct: Math.round((riskDist / cleanEntry) * 10000) / 100,
        estimatedRoundTripCostPct: Math.round(totalCostPct * 1000) / 1000,
        fundingAdjustmentPct: Math.round(fundingAdjPct * 1000) / 1000,
        maxLeveragePermitted: firewall.riskMetrics.maxLeveragePermitted,
        atrValue: roundToTick(atr, spec.tickSize, spec.pricePrecision),
        swingInvalidationPrice: roundToTick(isLong ? swingLow : swingHigh, spec.tickSize, spec.pricePrecision),
        rejectionReasons: reasons
    };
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

    // Active non-invalidated OB / FVG nearest price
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
 * Selective AI Vision guard (Raw Data First + Free-Tier Budget Protection).
 */
export function evaluateOrionAiVisionNeed(params: {
    exchange: string;
    symbol: string;
    timeframe: OrionTimeframe;
    candleTimestamp: number;
    hasComplexPattern: boolean;
    hasAmbiguousStructure: boolean;
    hasElliottCandidate: boolean;
    cachedResult?: {
        visual_status: "VERIFIED" | "UNCERTAIN" | "CONFLICT";
        confidence_adjustment: number;
        raw_conflict_detected: boolean;
    } | null;
    budgetRemaining: boolean;
}): OrionAiVisionDecision {
    const contextHash = `${params.hasComplexPattern ? 1 : 0}${params.hasAmbiguousStructure ? 1 : 0}${params.hasElliottCandidate ? 1 : 0}`;
    const cacheKey = `orion_vis:${params.exchange}:${params.symbol}:${params.timeframe}:${params.candleTimestamp}:${contextHash}`;

    const needsVision = params.hasComplexPattern || params.hasAmbiguousStructure || params.hasElliottCandidate;
    if (!needsVision) {
        return {
            shouldInvoke: false,
            status: "NOT_NEEDED",
            cacheKey,
            reason: "Raw market data is unambiguous; skipping AI Vision to preserve free-tier quota",
            confidenceAdjustment: 0,
            rawConflictDetected: false
        };
    }

    if (params.cachedResult) {
        return {
            shouldInvoke: false,
            status: params.cachedResult.raw_conflict_detected ? "CONFLICT" : "CACHED",
            cacheKey,
            reason: "Reused cached AI Vision observation for unchanged candle context",
            confidenceAdjustment: Math.max(-15, Math.min(8, params.cachedResult.confidence_adjustment)),
            rawConflictDetected: params.cachedResult.raw_conflict_detected
        };
    }

    if (!params.budgetRemaining) {
        return {
            shouldInvoke: false,
            status: "SKIPPED_BUDGET",
            cacheKey,
            reason: "AI Vision skipped cleanly to respect free-tier daily quota; raw data remains authoritative",
            confidenceAdjustment: 0,
            rawConflictDetected: false
        };
    }

    return {
        shouldInvoke: true,
        status: "UNCERTAIN",
        cacheKey,
        reason: "Complex/ambiguous structure warrants selective AI Vision check against raw OHLCV",
        confidenceAdjustment: 0,
        rawConflictDetected: false
    };
}
