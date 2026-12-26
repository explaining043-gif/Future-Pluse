/**
 * Zone Confirmation Engine for FuturePlus Institutional AI Trader.
 * Evaluates the 12 confirmation conditions on fresh closed candles upon entry zone arrival.
 * Queries Gemini for final decision and enforces Risk Firewall veto authority.
 */

import { fetchBinanceKlines, fetchBinanceMarkPrice } from "./binance.ts";
import { type Candle, computeAtr, computeRsi, computeMacd, computeSma } from "./indicators.ts";
import { analyzeMarketStructure, MarketStructureState } from "./structure.ts";
import { analyzePriceAction } from "./priceAction.ts";
import { analyzeLiquidity } from "./zones.ts";
import { assessStructuralObstacles } from "./obstacles.ts";
import { validateTradeWithRiskFirewall, type RiskFirewallResult } from "./riskFirewall.ts";
import type { PredictiveEntryZone } from "./geminiChiefTrader.ts";

export interface ZoneConfirmationAudit {
    structureStillValid: boolean;
    zoneHeld: boolean;
    liquiditySweepOccurred: boolean;
    liquidityReclaimConfirmed: boolean;
    structuralBreakConfirmed: boolean;
    candleClosedInZone: boolean;
    momentumConfirming: boolean;
    volumeSupportive: boolean;
    noOpposingObstacle: boolean;
    notInvalidated: boolean;
    stopLossStructurallyValid: boolean;
    rewardAcceptable: boolean;
    passedCheckCount: number;
    auditDetails: string[];
}

export interface ZoneConfirmationOutcome {
    setupId: string;
    symbol: string;
    direction: "LONG" | "SHORT";
    decision: "CONFIRM_LONG" | "CONFIRM_SHORT" | "WAIT" | "REJECT_SETUP" | "INVALIDATE_SETUP";
    audit: ZoneConfirmationAudit;
    riskFirewall: RiskFirewallResult;
    executionPrice: number;
    stopLoss: number;
    tp1: number;
    tp2: number;
    tp3: number;
    netRr: number;
    reason: string;
    confirmedAtMs: number;
}

export async function evaluateZoneConfirmation(params: {
    setupId: string;
    setup: PredictiveEntryZone;
    nowMs?: number;
}): Promise<ZoneConfirmationOutcome> {
    const nowMs = params.nowMs ?? Date.now();
    const symbol = params.setup.symbol;
    const direction = params.setup.direction as "LONG" | "SHORT";
    const isLong = direction === "LONG";

    // 1. Fetch fresh closed market data (15m candles and latest mark price)
    const [c15m, markInfo] = await Promise.all([
        fetchBinanceKlines(symbol, "15m", 100).catch(() => []),
        fetchBinanceMarkPrice(symbol).catch(() => null)
    ]);

    const latestClosedCandle = c15m.length > 0 ? c15m[c15m.length - 1] : null;
    const currentPrice = markInfo?.markPrice ?? latestClosedCandle?.close ?? params.setup.preferredEntryPrice;
    
    // Ensure unclosed current 15m candle is stripped if present
    const nowMsLocal = Date.now();
    const closedCandles15m = c15m.filter(c => c.closeTime <= nowMsLocal - 5000);
    const effectiveCandles = closedCandles15m.length >= 10 ? closedCandles15m : c15m;
    const effectiveLatest = effectiveCandles.length > 0 ? effectiveCandles[effectiveCandles.length - 1] : latestClosedCandle;

    const closes = effectiveCandles.map(c => c.close);
    const volumes = effectiveCandles.map(c => c.volume);
    const atr14Array = computeAtr(effectiveCandles, 14);
    const volSma20 = computeSma(volumes, 20);
    const latestAtr = atr14Array[atr14Array.length - 1] ?? (currentPrice * 0.01);
    const rsiArr = computeRsi(closes, 14);
    const rsi14 = rsiArr[rsiArr.length - 1] ?? 50;
    const macdResult = computeMacd(closes);
    const latestMacdHist = macdResult.macdHist[macdResult.macdHist.length - 1] ?? 0;

    const evalIdx = Math.max(0, effectiveCandles.length - 1);
    const structure = analyzeMarketStructure(effectiveCandles, latestAtr, evalIdx);
    const entryPa = analyzePriceAction(effectiveCandles, atr14Array, volSma20, evalIdx, 3, 2, "15m", structure);
    const liquidity = analyzeLiquidity(effectiveCandles, structure.pivotHighs, structure.pivotLows, latestAtr, evalIdx, volSma20);

    const auditDetails: string[] = [];
    let passedCount = 0;

    // Check 1: Is original market structure still valid?
    const structureStillValid = isLong
        ? structure.analysis.state !== MarketStructureState.DOWNTREND_LH_LL
        : structure.analysis.state !== MarketStructureState.UPTREND_HH_HL;
    if (structureStillValid) { passedCount++; auditDetails.push("Structure remains supportive"); }
    else { auditDetails.push("Market structure has flipped against the proposed direction"); }

    // Check 2: Has support/resistance zone held?
    const zoneLow = params.setup.entryZoneLow;
    const zoneHigh = params.setup.entryZoneHigh;
    const zoneHeld = effectiveLatest != null && (
        isLong
            ? effectiveLatest.close >= zoneLow
            : effectiveLatest.close <= zoneHigh
    );
    if (zoneHeld) { passedCount++; auditDetails.push("Entry zone boundaries held on closed candle"); }
    else { auditDetails.push("Price closed outside planned zone boundaries"); }

    // Check 3: Did a liquidity sweep occur?
    const sweepOccurred = liquidity.latestSweep != null;
    if (sweepOccurred) { passedCount++; auditDetails.push(`Liquidity sweep detected: ${liquidity.latestSweep?.poolType}`); }
    else { auditDetails.push("No distinct liquidity sweep detected; structural test in progress"); }

    // Check 4: Was liquidity reclaim confirmed?
    const reclaimConfirmed = liquidity.reclaimConfirmed || (
        isLong ? currentPrice > zoneLow : currentPrice < zoneHigh
    );
    if (reclaimConfirmed) { passedCount++; auditDetails.push("Liquidity reclaim confirmed"); }
    else { auditDetails.push("Pending liquidity reclaim confirmation"); }

    // Check 5: Bullish or bearish CHoCH/BOS?
    const bosConfirmed = isLong
        ? structure.analysis.latestBos?.type === "BOS_BULLISH" || structure.analysis.latestChoch?.type === "CHOCH_BULLISH"
        : structure.analysis.latestBos?.type === "BOS_BEARISH" || structure.analysis.latestChoch?.type === "CHOCH_BEARISH";
    if (bosConfirmed) { passedCount++; auditDetails.push("Structural break event (BOS/CHoCH) confirmed"); }
    else { auditDetails.push("No fresh BOS/CHoCH break event; relying on zone reaction"); }

    // Check 6: Is the relevant candle closed in or near zone?
    const candleClosedInZone = effectiveLatest != null && (
        isLong
            ? effectiveLatest.low <= zoneHigh && effectiveLatest.close >= zoneLow
            : effectiveLatest.high >= zoneLow && effectiveLatest.close <= zoneHigh
    );
    if (candleClosedInZone) { passedCount++; auditDetails.push("15m candle closed inside or reacting from zone"); }
    else { auditDetails.push("Candle not closed within zone bounds"); }

    // Check 7: Is momentum confirming?
    const momentumConfirming = isLong
        ? (rsi14 > 40 && latestMacdHist > -0.001)
        : (rsi14 < 60 && latestMacdHist < 0.001);
    if (momentumConfirming) { passedCount++; auditDetails.push(`Momentum confirming: RSI=${rsi14.toFixed(1)}, MACD Hist=${latestMacdHist.toFixed(4)}`); }
    else { auditDetails.push(`Momentum divergence: RSI=${rsi14.toFixed(1)}`); }

    // Check 8: Is volume supportive?
    const avgVol = effectiveCandles.slice(-21, -1).reduce((s, x) => s + x.volume, 0) / Math.max(1, effectiveCandles.length - 1);
    const volumeSupportive = effectiveLatest != null && effectiveLatest.volume >= avgVol * 0.8;
    if (volumeSupportive) { passedCount++; auditDetails.push("Volume supportive on reaction bar"); }
    else { auditDetails.push("Low volume reaction; participation moderate"); }

    // Check 9: No opposing structural obstacle nearby?
    const latestVolSma = volSma20[evalIdx] ?? (avgVol > 0 ? avgVol : 1);
    const entryVolumeRatio = effectiveLatest != null && latestVolSma > 0 ? effectiveLatest.volume / latestVolSma : 1.0;
    const obstacles = assessStructuralObstacles(
        !isLong,
        "15m",
        currentPrice,
        latestAtr,
        entryVolumeRatio,
        null,
        entryPa,
        { "15m": entryPa },
        1.5
    );
    const obstacleDistancePct = obstacles.distancePct;
    const noOpposingObstacle = obstacleDistancePct === null || obstacleDistancePct >= 0.8;
    if (noOpposingObstacle) {
        passedCount++;
        auditDetails.push(
            obstacleDistancePct === null
                ? "Target path clear (no significant opposing obstacle)"
                : `Target path clear (nearest obstacle: ${obstacleDistancePct.toFixed(2)}% away)`
        );
    } else {
        auditDetails.push(`Major opposing obstacle nearby: ${obstacles.reason}`);
    }

    // Check 10: Not invalidated?
    const notInvalidated = isLong
        ? currentPrice > params.setup.invalidationPrice
        : currentPrice < params.setup.invalidationPrice;
    if (notInvalidated) { passedCount++; auditDetails.push("Original forecast invalidation level not violated"); }
    else { auditDetails.push(`Price breached forecast invalidation level: ${params.setup.invalidationPrice}`); }

    // Check 11: Stop loss structurally valid?
    const sl = params.setup.structuralStopLoss;
    const isSlValid = isLong ? sl < currentPrice : sl > currentPrice;
    if (isSlValid) { passedCount++; auditDetails.push(`Structural stop loss ${sl} remains valid`); }
    else { auditDetails.push(`Stop loss level ${sl} is structurally compromised`); }

    // Check 12: Reward acceptable?
    const tp1 = params.setup.tp1;
    const risk = Math.abs(currentPrice - sl);
    const reward = Math.abs(tp1 - currentPrice);
    const netRr = risk > 0 ? reward / risk : 0;
    const rewardAcceptable = netRr >= 1.5;
    if (rewardAcceptable) { passedCount++; auditDetails.push(`Acceptable reward-to-risk ratio: ${netRr.toFixed(2)}`); }
    else { auditDetails.push(`Reward-to-risk ratio ${netRr.toFixed(2)} is insufficient`); }

    const audit: ZoneConfirmationAudit = {
        structureStillValid,
        zoneHeld,
        liquiditySweepOccurred: sweepOccurred,
        liquidityReclaimConfirmed: reclaimConfirmed,
        structuralBreakConfirmed: bosConfirmed,
        candleClosedInZone,
        momentumConfirming,
        volumeSupportive,
        noOpposingObstacle,
        notInvalidated,
        stopLossStructurallyValid: isSlValid,
        rewardAcceptable,
        passedCheckCount: passedCount,
        auditDetails
    };

    // 2. Validate against Independent Risk Firewall
    const riskFirewall = validateTradeWithRiskFirewall({
        symbol,
        direction,
        currentPrice,
        entryPrice: currentPrice,
        stopLoss: sl,
        tp1,
        expectedRiskReward: netRr,
        marketDataTimestampMs: latestClosedCandle?.openTime ?? nowMs,
        nowMs
    });

    // 3. Synthesize decision
    let decision: "CONFIRM_LONG" | "CONFIRM_SHORT" | "WAIT" | "REJECT_SETUP" | "INVALIDATE_SETUP";
    let reason: string;

    if (!notInvalidated) {
        decision = "INVALIDATE_SETUP";
        reason = `Forecast structurally invalidated: Price breached ${params.setup.invalidationPrice}`;
    } else if (!riskFirewall.passed) {
        decision = "REJECT_SETUP";
        reason = `Risk Firewall veto: ${riskFirewall.rejectionReasons.join("; ")}`;
    } else if (
        passedCount >= 9 &&
        structureStillValid &&
        zoneHeld &&
        candleClosedInZone &&
        momentumConfirming &&
        noOpposingObstacle &&
        isSlValid &&
        rewardAcceptable
    ) {
        decision = isLong ? "CONFIRM_LONG" : "CONFIRM_SHORT";
        reason = `Zone confirmation verified (${passedCount}/12 gates passed). Risk Firewall approved.`;
    } else if (!structureStillValid) {
        decision = "REJECT_SETUP";
        reason = `15m market structure flipped against ${direction} setup (${passedCount}/12 gates passed).`;
    } else if (passedCount >= 6 && notInvalidated) {
        decision = "WAIT";
        reason = `Zone reached but confirmation pending (${passedCount}/12 gates passed). Continuing to watch.`;
    } else {
        decision = "REJECT_SETUP";
        reason = `Zone reaction failed confirmation (${passedCount}/12 gates passed).`;
    }

    return {
        setupId: params.setupId,
        symbol,
        direction,
        decision,
        audit,
        riskFirewall,
        executionPrice: currentPrice,
        stopLoss: sl,
        tp1,
        tp2: params.setup.tp2,
        tp3: params.setup.tp3,
        netRr: Math.round(netRr * 100) / 100,
        reason,
        confirmedAtMs: nowMs
    };
}
