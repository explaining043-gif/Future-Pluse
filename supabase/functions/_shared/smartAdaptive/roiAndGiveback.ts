/**
 * RoiProtectionEngine & ProfitGivebackEngine.
 *
 * ROI checkpoints (+20%, +30%, +50%, +100%, +150%+) are leverage-, direction-,
 * margin-, and fee/funding-aware PROTECTION TRIGGERS — never hardcoded fixed TP exits.
 *
 * ProfitGivebackEngine compares peak unrealized gains & trend strength against
 * current values and never closes a trade on an isolated ROI dip alone.
 */

import type { PositionSide } from "../exchangeTypes.ts";
import {
    DEFAULT_SMART_ADAPTIVE_CONFIG,
    type ProfitGivebackSnapshot,
    type ReversalSeverityTier,
    type RoiMetrics,
    type SmartAdaptiveConfig
} from "./types.ts";

export function evaluateRoiProtection(params: {
    side: PositionSide;
    entryPrice: number;
    markPrice: number;
    quantity: number;
    leverage: number;
    exchangeUnrealizedPnlUsd?: number | null;
    fundingRatePer8hPct?: number;
    openedAtMs?: number;
    nowMs: number;
    bookedCheckpoints?: number[];
    config?: Partial<SmartAdaptiveConfig>;
}): RoiMetrics {
    const cfg = { ...DEFAULT_SMART_ADAPTIVE_CONFIG, ...(params.config ?? {}) };
    const safeLev = Math.max(1, Number.isFinite(params.leverage) && params.leverage > 0 ? params.leverage : 1);
    const safeEntry = Math.max(0, Number.isFinite(params.entryPrice) ? params.entryPrice : 0);
    const safeMark = Math.max(0, Number.isFinite(params.markPrice) ? params.markPrice : safeEntry);
    const safeQty = Math.max(0, Number.isFinite(params.quantity) ? params.quantity : 0);
    const notionalUsd = safeEntry * safeQty;
    const initialMarginUsd = notionalUsd > 0 ? notionalUsd / safeLev : 0;

    const rawPriceMovePct = safeEntry > 0
        ? (params.side === "SHORT"
            ? ((safeEntry - safeMark) / safeEntry) * 100
            : ((safeMark - safeEntry) / safeEntry) * 100)
        : 0;

    const derivedGrossPnl = safeEntry > 0 && safeQty > 0
        ? (params.side === "SHORT" ? (safeEntry - safeMark) * safeQty : (safeMark - safeEntry) * safeQty)
        : 0;
    const hasExchangePnl = params.exchangeUnrealizedPnlUsd !== undefined &&
        params.exchangeUnrealizedPnlUsd !== null &&
        Number.isFinite(params.exchangeUnrealizedPnlUsd);
    const grossUnrealizedPnlUsd = hasExchangePnl ? params.exchangeUnrealizedPnlUsd! : derivedGrossPnl;

    // Estimate round-trip fees + slippage + accumulated funding cost
    const elapsedIntervals = params.openedAtMs && params.openedAtMs > 0 && params.nowMs > params.openedAtMs
        ? Math.min(90, Math.floor((params.nowMs - params.openedAtMs) / (8 * 60 * 60 * 1000)))
        : 0;
    const signedFundingPct = params.side === "LONG"
        ? Math.max(0, params.fundingRatePer8hPct ?? 0) * elapsedIntervals
        : Math.max(0, -(params.fundingRatePer8hPct ?? 0)) * elapsedIntervals;
    const totalCostPct = Math.max(0, cfg.roundTripCostPct + signedFundingPct);
    const estimatedCostUsd = notionalUsd * (totalCostPct / 100);
    const netUnrealizedPnlUsd = grossUnrealizedPnlUsd - estimatedCostUsd;

    const grossRoePct = initialMarginUsd > 0 ? (grossUnrealizedPnlUsd / initialMarginUsd) * 100 : rawPriceMovePct * safeLev;
    const netRoePct = initialMarginUsd > 0 ? (netUnrealizedPnlUsd / initialMarginUsd) * 100 : (rawPriceMovePct - totalCostPct) * safeLev;

    const sortedCheckpoints = [...cfg.roiCheckpointsPct].filter((n) => Number.isFinite(n) && n > 0).sort((a, b) => a - b);
    const reachedCheckpoints = sortedCheckpoints.filter((cp) => netRoePct >= cp);
    const alreadyBooked = new Set(params.bookedCheckpoints ?? []);
    const newlyTriggeredCandidates = reachedCheckpoints.filter((cp) => !alreadyBooked.has(cp));
    const newlyTriggeredCheckpoint = newlyTriggeredCandidates.length > 0
        ? newlyTriggeredCandidates[newlyTriggeredCandidates.length - 1]
        : null;
    const highestReachedCheckpoint = reachedCheckpoints.length > 0
        ? reachedCheckpoints[reachedCheckpoints.length - 1]
        : null;

    return {
        leverage: safeLev,
        side: params.side,
        initialMarginUsd,
        grossUnrealizedPnlUsd,
        estimatedCostUsd,
        netUnrealizedPnlUsd,
        grossRoePct: Number(grossRoePct.toFixed(2)),
        netRoePct: Number(netRoePct.toFixed(2)),
        currentRoiPct: Number(netRoePct.toFixed(2)),
        priceMovePct: Number(rawPriceMovePct.toFixed(4)),
        reachedCheckpoints,
        newlyTriggeredCheckpoint,
        highestReachedCheckpoint,
        roiSource: hasExchangePnl ? "EXCHANGE_PNL" : "MARK_PRICE_DERIVED"
    };
}

export function evaluateProfitGiveback(params: {
    currentRoiPct: number;
    currentNetPnlUsd: number;
    currentTrendStrength: number;
    previousMaxRoiPct?: number | null;
    previousMaxNetPnlUsd?: number | null;
    previousPeakTrendStrength?: number | null;
    reversalTier: ReversalSeverityTier;
    reversalRiskScore: number;
    emaAligned: boolean;
    config?: Partial<SmartAdaptiveConfig>;
}): ProfitGivebackSnapshot {
    const cfg = { ...DEFAULT_SMART_ADAPTIVE_CONFIG, ...(params.config ?? {}) };
    const prevRoi = Number.isFinite(params.previousMaxRoiPct) ? (params.previousMaxRoiPct ?? 0) : 0;
    const prevUsd = Number.isFinite(params.previousMaxNetPnlUsd) ? (params.previousMaxNetPnlUsd ?? 0) : 0;
    const prevPeakTrend = Number.isFinite(params.previousPeakTrendStrength)
        ? (params.previousPeakTrendStrength ?? params.currentTrendStrength)
        : params.currentTrendStrength;

    const maxAchievedRoiPct = Math.max(prevRoi, params.currentRoiPct, 0);
    const maxAchievedNetPnlUsd = Math.max(prevUsd, params.currentNetPnlUsd, 0);
    const peakTrendStrength = params.currentRoiPct >= prevRoi
        ? Math.max(prevPeakTrend, params.currentTrendStrength)
        : prevPeakTrend;

    const givebackRoiPct = Math.max(0, maxAchievedRoiPct - params.currentRoiPct);
    const givebackUsd = Math.max(0, maxAchievedNetPnlUsd - params.currentNetPnlUsd);
    const givebackRatioPct = maxAchievedRoiPct > 0.1
        ? (givebackRoiPct / maxAchievedRoiPct) * 100
        : 0;
    const trendStrengthDelta = params.currentTrendStrength - peakTrendStrength;

    // Adaptive tolerance: wider during strong intact trend, much tighter on weakness/reversal
    const strongTrendIntact = params.emaAligned && params.currentTrendStrength >= 65 && params.reversalRiskScore < 35 &&
        params.reversalTier === "HEALTHY_PULLBACK";
    const allowedGivebackPct =
        params.reversalTier === "CONFIRMED_REVERSAL" || params.reversalTier === "TREND_EXHAUSTION" || params.reversalTier === "REVERSAL_WARNING"
            ? cfg.givebackReversalMaxPct
            : (strongTrendIntact ? cfg.givebackStrongTrendMaxPct : cfg.givebackWeakTrendMaxPct);

    const active = maxAchievedRoiPct >= cfg.givebackActivationRoiPct;
    const isGivebackExceeded = active && givebackRatioPct >= allowedGivebackPct;

    let response: ProfitGivebackSnapshot["response"] = "NONE";
    let rationale = "Within profit-giveback tolerance.";

    if (active && isGivebackExceeded) {
        const severeTrendDrop = trendStrengthDelta <= -18 || !params.emaAligned || params.reversalRiskScore >= 52;
        if (params.reversalTier === "CONFIRMED_REVERSAL" || params.reversalTier === "TREND_EXHAUSTION") {
            response = "RECOMMEND_PARTIAL_PROTECT";
            rationale = `Gave back ${givebackRatioPct.toFixed(0)}% of peak +${maxAchievedRoiPct.toFixed(1)}% ROI during ${params.reversalTier}.`;
        } else if (params.reversalTier === "REVERSAL_WARNING" || (severeTrendDrop && givebackRatioPct >= allowedGivebackPct + 12)) {
            response = "RECOMMEND_PARTIAL_PROTECT";
            rationale = `Peak +${maxAchievedRoiPct.toFixed(1)}% ROI slipped to +${params.currentRoiPct.toFixed(1)}% (${givebackRatioPct.toFixed(0)}% giveback) as trend weakened by ${Math.abs(trendStrengthDelta).toFixed(0)} pts.`;
        } else if (params.currentRoiPct > 0) {
            response = "LOCK_PROFIT";
            rationale = `Giveback ${givebackRatioPct.toFixed(0)}% exceeded ${allowedGivebackPct}% threshold — tighten profit lock without panic-closing.`;
        } else {
            response = "TIGHTEN_SL";
            rationale = `Peak +${maxAchievedRoiPct.toFixed(1)}% ROI erased to ${params.currentRoiPct.toFixed(1)}% — tightening SL defensively.`;
        }
    } else if (active && givebackRatioPct >= allowedGivebackPct * 0.65 && !strongTrendIntact) {
        response = "TIGHTEN_SL";
        rationale = `Early giveback (${givebackRatioPct.toFixed(0)}% of peak +${maxAchievedRoiPct.toFixed(1)}% ROI) with softening trend.`;
    }

    return {
        maxAchievedRoiPct: Number(maxAchievedRoiPct.toFixed(2)),
        maxAchievedNetPnlUsd: Number(maxAchievedNetPnlUsd.toFixed(4)),
        peakTrendStrength: Number(peakTrendStrength.toFixed(1)),
        currentRoiPct: Number(params.currentRoiPct.toFixed(2)),
        currentNetPnlUsd: Number(params.currentNetPnlUsd.toFixed(4)),
        currentTrendStrength: Number(params.currentTrendStrength.toFixed(1)),
        givebackRoiPct: Number(givebackRoiPct.toFixed(2)),
        givebackUsd: Number(givebackUsd.toFixed(4)),
        givebackRatioPct: Number(givebackRatioPct.toFixed(1)),
        allowedGivebackPct,
        isGivebackExceeded,
        trendStrengthDelta: Number(trendStrengthDelta.toFixed(1)),
        response,
        rationale
    };
}
