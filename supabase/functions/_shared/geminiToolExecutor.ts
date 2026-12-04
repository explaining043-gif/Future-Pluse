/**
 * FuturePlus Institutional AI Trader - 27 Tool Execution Engine.
 * Executes deterministic quantitative modules requested by Gemini.
 */

import { fetchBinanceKlines, fetchBinanceMarkPrice } from "./binance.ts";
import { type Candle, computeAtr, computeEma, computeRsi, computeMacd } from "./indicators.ts";
import { analyzeMarketStructure, MarketStructureState } from "./structure.ts";
import { analyzeFibonacci } from "./fibonacci.ts";
import { evaluateElliottWave } from "./elliottWave.ts";
import { analyzeLiquidity, analyzeSmartMoney } from "./zones.ts";
import { detectCandlestickPatterns, detectChartPatterns } from "./patterns.ts";
import { analyzePriceAction } from "./priceAction.ts";
import { classifyMarketRegime } from "./regime.ts";
import { analyzeVwap } from "./vwap.ts";
import { detectFailedBreakouts } from "./failedBreakout.ts";
import { analyzeReversalDetection } from "./reversal.ts";
import { analyzeSmartEntryTiming } from "./smartEntry.ts";
import { assessStructuralObstacles } from "./obstacles.ts";
import { analyzeOrderFlow } from "./orderFlow.ts";
import { analyzeOpenInterest } from "./openInterest.ts";
import { buildLayeredTradePlan } from "./risk.ts";
import type { CloudAnalysisResult } from "./mtfEngine.ts";

export interface ToolExecutionContext {
    symbol: string;
    candlesByTf?: Map<string, Candle[]>;
    fundingRate?: number | null;
    analysisResult?: CloudAnalysisResult | null;
    nowMs?: number;
}

export interface ToolCallLog {
    toolName: string;
    args: Record<string, any>;
    resultSummary: string;
    executionTimeMs: number;
    success: boolean;
}

export async function executeGeminiTool(
    toolName: string,
    args: Record<string, any>,
    ctx: ToolExecutionContext
): Promise<{ result: any; log: ToolCallLog }> {
    const started = Date.now();
    const symbol = (args.symbol || ctx.symbol || "BTCUSDT").trim().toUpperCase();
    const nowMs = ctx.nowMs ?? Date.now();

    // Helper to get candles for timeframe
    async function getCandles(tf: string, limit = 200): Promise<Candle[]> {
        if (ctx.candlesByTf && ctx.candlesByTf.has(tf)) {
            const list = ctx.candlesByTf.get(tf)!;
            if (list.length >= 30) return list;
        }
        const fetched = await fetchBinanceKlines(symbol, tf as any, limit).catch(() => []);
        if (ctx.candlesByTf) ctx.candlesByTf.set(tf, fetched);
        return fetched;
    }

    let result: any = null;
    let success = true;

    try {
        switch (toolName) {
            case "get_live_market_data": {
                const markInfo = await fetchBinanceMarkPrice(symbol).catch(() => null);
                const c15m = await getCandles("15m", 2);
                const last = c15m[c15m.length - 1];
                result = {
                    symbol,
                    markPrice: markInfo?.markPrice ?? last?.close ?? 0,
                    indexPrice: markInfo?.indexPrice ?? last?.close ?? 0,
                    fundingRate: markInfo?.lastFundingRate ?? ctx.fundingRate ?? 0,
                    nextFundingTime: markInfo?.nextFundingTime ?? 0,
                    latestClose15m: last?.close ?? 0,
                    latestVolume15m: last?.volume ?? 0,
                    serverTimeMs: nowMs
                };
                break;
            }

            case "get_multi_timeframe_candles": {
                const tfList = Array.isArray(args.timeframes) && args.timeframes.length > 0
                    ? args.timeframes
                    : ["15m", "1h", "4h", "1d"];
                const out: Record<string, any> = {};
                for (const tf of tfList) {
                    const c = await getCandles(tf, 50);
                    out[tf] = {
                        count: c.length,
                        latestClosed: c.length > 0 ? {
                            time: c[c.length - 1].openTime,
                            open: c[c.length - 1].open,
                            high: c[c.length - 1].high,
                            low: c[c.length - 1].low,
                            close: c[c.length - 1].close,
                            volume: c[c.length - 1].volume
                        } : null
                    };
                }
                result = { symbol, timeframes: out };
                break;
            }

            case "analyze_market_structure": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 180);
                const atr = computeAtr(c, 14);
                const struct = analyzeMarketStructure(c, atr);
                result = {
                    symbol,
                    timeframe: tf,
                    state: struct.analysis.state,
                    externalState: struct.analysis.externalState,
                    internalState: struct.analysis.internalState,
                    confirmation: struct.analysis.structureConfirmation,
                    lastEvent: struct.analysis.lastEvent,
                    latestBos: struct.analysis.latestBos,
                    latestChoch: struct.analysis.latestChoch,
                    lastSwingHigh: struct.analysis.lastSwingHigh,
                    lastSwingLow: struct.analysis.lastSwingLow,
                    details: struct.analysis.details
                };
                break;
            }

            case "identify_swing_highs_lows": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 180);
                const atr = computeAtr(c, 14);
                const struct = analyzeMarketStructure(c, atr);
                result = {
                    symbol,
                    timeframe: tf,
                    pivotHighs: struct.pivotHighs.slice(-5).map(([idx, p]) => ({ barIndex: idx, price: p })),
                    pivotLows: struct.pivotLows.slice(-5).map(([idx, p]) => ({ barIndex: idx, price: p })),
                    externalHighs: struct.externalPivotHighs.slice(-3).map(([idx, p]) => ({ barIndex: idx, price: p })),
                    externalLows: struct.externalPivotLows.slice(-3).map(([idx, p]) => ({ barIndex: idx, price: p }))
                };
                break;
            }

            case "find_support_resistance": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 200);
                const atr = computeAtr(c, 14);
                const pa = analyzePriceAction(c, atr, c.length - 1);
                result = {
                    symbol,
                    timeframe: tf,
                    supportLevels: pa.supportLevels.slice(0, 5),
                    resistanceLevels: pa.resistanceLevels.slice(0, 5),
                    currentReaction: pa.srReaction,
                    currentTrend: pa.currentTrend
                };
                break;
            }

            case "analyze_fibonacci_levels": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 200);
                const atr = computeAtr(c, 14);
                const struct = analyzeMarketStructure(c, atr);
                const fib = analyzeFibonacci(c, struct, atr, tf);
                result = {
                    symbol,
                    timeframe: tf,
                    direction: fib.direction,
                    swingHigh: fib.swingHighPrice,
                    swingLow: fib.swingLowPrice,
                    goldenPocket: fib.goldenPocket,
                    keyRetracements: fib.retracementLevels.slice(0, 6),
                    keyExtensions: fib.extensionLevels.slice(0, 4),
                    nearestLevel: fib.nearestLevel,
                    interaction: fib.activeInteraction,
                    summary: fib.summary
                };
                break;
            }

            case "analyze_elliott_wave": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 250);
                const atr = computeAtr(c, 14);
                const struct = analyzeMarketStructure(c, atr);
                const fib = analyzeFibonacci(c, struct, atr, tf);
                const rsi = computeRsi(c, 14);
                const wave = evaluateElliottWave({
                    symbol,
                    timeframe: tf,
                    candles: c,
                    structure: struct,
                    fibonacci: fib,
                    rsi14: rsi,
                    atr14: atr
                });
                result = {
                    symbol,
                    timeframe: tf,
                    validity: wave.validityState,
                    primaryCount: wave.primaryCount ? {
                        id: wave.primaryCount.id,
                        degree: wave.primaryCount.degree,
                        direction: wave.primaryCount.direction,
                        patternType: wave.primaryCount.patternType,
                        currentWave: wave.primaryCount.currentWaveLabel,
                        score: wave.primaryCount.waveScore,
                        invalidationLevel: wave.primaryCount.invalidationLevel,
                        summary: wave.primaryCount.summary
                    } : null,
                    alternativeCountCount: wave.alternativeCounts.length,
                    reversalState: wave.reversalSignal.state
                };
                break;
            }

            case "analyze_elliott_wave_alternative_count": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 250);
                const atr = computeAtr(c, 14);
                const struct = analyzeMarketStructure(c, atr);
                const fib = analyzeFibonacci(c, struct, atr, tf);
                const rsi = computeRsi(c, 14);
                const wave = evaluateElliottWave({
                    symbol,
                    timeframe: tf,
                    candles: c,
                    structure: struct,
                    fibonacci: fib,
                    rsi14: rsi,
                    atr14: atr
                });
                result = {
                    symbol,
                    timeframe: tf,
                    alternatives: wave.alternativeCounts.slice(0, 3).map((alt) => ({
                        id: alt.id,
                        degree: alt.degree,
                        direction: alt.direction,
                        patternType: alt.patternType,
                        currentWave: alt.currentWaveLabel,
                        score: alt.waveScore,
                        invalidationLevel: alt.invalidationLevel,
                        summary: alt.summary
                    }))
                };
                break;
            }

            case "detect_liquidity_pools": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 200);
                const atr = computeAtr(c, 14);
                const struct = analyzeMarketStructure(c, atr);
                const liq = analyzeLiquidity(c, struct, atr);
                result = {
                    symbol,
                    timeframe: tf,
                    buySidePools: liq.buySidePools.map((p) => ({ price: p.price, touches: p.touchCount, isSwept: p.isSwept })),
                    sellSidePools: liq.sellSidePools.map((p) => ({ price: p.price, touches: p.touchCount, isSwept: p.isSwept })),
                    equalHighs: liq.equalHighs.map((p) => ({ price: p.price, touches: p.touchCount })),
                    equalLows: liq.equalLows.map((p) => ({ price: p.price, touches: p.touchCount })),
                    summary: liq.summary
                };
                break;
            }

            case "detect_liquidity_sweeps": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 200);
                const atr = computeAtr(c, 14);
                const struct = analyzeMarketStructure(c, atr);
                const liq = analyzeLiquidity(c, struct, atr);
                result = {
                    symbol,
                    timeframe: tf,
                    latestSweep: liq.latestSweep ? {
                        poolType: liq.latestSweep.poolType,
                        levelPrice: liq.latestSweep.levelPrice,
                        isBullishReclaim: liq.latestSweep.isBullishReclaim,
                        confirmedByClose: liq.latestSweep.confirmedByClose,
                        barAge: liq.latestSweep.sweepBarAge,
                        wickDepthAtr: liq.latestSweep.wickDepthAtr
                    } : null,
                    stopHuntDetected: liq.stopHuntDetected,
                    reclaimConfirmed: liq.reclaimConfirmed
                };
                break;
            }

            case "analyze_smart_money": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 200);
                const atr = computeAtr(c, 14);
                const struct = analyzeMarketStructure(c, atr);
                const smc = analyzeSmartMoney(c, struct, atr);
                result = {
                    symbol,
                    timeframe: tf,
                    activeOrderBlocks: smc.activeOrderBlocks.slice(0, 4),
                    activeFvgs: smc.activeFvgs.slice(0, 4),
                    premiumDiscount: smc.premiumDiscount,
                    alignedBullish: smc.alignedBullishConfluence,
                    alignedBearish: smc.alignedBearishConfluence,
                    summary: smc.summary
                };
                break;
            }

            case "identify_order_blocks": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 200);
                const atr = computeAtr(c, 14);
                const struct = analyzeMarketStructure(c, atr);
                const smc = analyzeSmartMoney(c, struct, atr);
                result = {
                    symbol,
                    timeframe: tf,
                    orderBlocks: smc.activeOrderBlocks.map((ob) => ({
                        direction: ob.direction,
                        high: ob.highPrice,
                        low: ob.lowPrice,
                        midpoint: ob.midpoint,
                        originAgeBars: ob.originAgeBars,
                        touchCount: ob.touchCount,
                        isMitigated: ob.isMitigated
                    }))
                };
                break;
            }

            case "identify_fair_value_gaps": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 200);
                const atr = computeAtr(c, 14);
                const struct = analyzeMarketStructure(c, atr);
                const smc = analyzeSmartMoney(c, struct, atr);
                result = {
                    symbol,
                    timeframe: tf,
                    fairValueGaps: smc.activeFvgs.map((fvg) => ({
                        direction: fvg.direction,
                        top: fvg.topPrice,
                        bottom: fvg.bottomPrice,
                        midpoint: fvg.midpoint,
                        ageBars: fvg.ageBars,
                        isMitigated: fvg.isMitigated,
                        sizeAtr: fvg.sizeAtr
                    }))
                };
                break;
            }

            case "analyze_candlestick_patterns": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 100);
                const patterns = detectCandlestickPatterns(c);
                result = {
                    symbol,
                    timeframe: tf,
                    detectedPatterns: patterns
                };
                break;
            }

            case "analyze_chart_patterns": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 180);
                const patterns = detectChartPatterns(c);
                result = {
                    symbol,
                    timeframe: tf,
                    detectedPatterns: patterns
                };
                break;
            }

            case "analyze_price_action": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 200);
                const atr = computeAtr(c, 14);
                const pa = analyzePriceAction(c, atr, c.length - 1);
                result = {
                    symbol,
                    timeframe: tf,
                    currentTrend: pa.currentTrend,
                    breakoutDirection: pa.breakoutDirection,
                    candlePattern: pa.candlePattern,
                    srReaction: pa.srReaction,
                    lastHigh: pa.lastHigh,
                    lastLow: pa.lastLow
                };
                break;
            }

            case "analyze_market_regime": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 200);
                const atr = computeAtr(c, 14);
                const regime = classifyMarketRegime(c, atr);
                result = {
                    symbol,
                    timeframe: tf,
                    regime: regime.regime,
                    adx: regime.adx,
                    atr: regime.atr,
                    bbWidthPct: regime.bbWidthPct,
                    isTrending: regime.isTrending,
                    isHighVolatility: regime.isHighVolatility
                };
                break;
            }

            case "analyze_momentum_volume": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 150);
                const rsi = computeRsi(c, 14);
                const macd = computeMacd(c);
                const last = c[c.length - 1];
                const prevVolumes = c.slice(-21, -1).map((x) => x.volume);
                const avgVol = prevVolumes.length > 0 ? prevVolumes.reduce((a, b) => a + b, 0) / prevVolumes.length : 1;
                result = {
                    symbol,
                    timeframe: tf,
                    rsi14: Math.round(rsi * 10) / 10,
                    macdHist: Math.round(macd.histogram * 1000) / 1000,
                    macdLine: Math.round(macd.macd * 1000) / 1000,
                    signalLine: Math.round(macd.signal * 1000) / 1000,
                    volumeRatio: Math.round((last.volume / Math.max(1, avgVol)) * 100) / 100,
                    volumeAnomaly: last.volume > avgVol * 2.0
                };
                break;
            }

            case "analyze_open_interest": {
                const oi = analyzeOpenInterest(symbol, ctx.fundingRate ?? null, null);
                result = {
                    symbol,
                    regime: oi.regime,
                    fundingRate: oi.fundingRate,
                    direction: oi.direction,
                    explanation: oi.explanation
                };
                break;
            }

            case "analyze_order_flow": {
                const of = analyzeOrderFlow(symbol, null);
                result = {
                    symbol,
                    direction: of.direction,
                    confirmationStatus: of.confirmationStatus,
                    dataQuality: of.dataQuality,
                    explanation: of.explanation
                };
                break;
            }

            case "analyze_vwap": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 200);
                const vwap = analyzeVwap(c);
                result = {
                    symbol,
                    timeframe: tf,
                    sessionVwap: vwap.sessionVwap,
                    upperBand1Sigma: vwap.upperBand1Sigma,
                    lowerBand1Sigma: vwap.lowerBand1Sigma,
                    sigmaDeviation: vwap.sigmaDeviation,
                    priceDistancePct: vwap.priceDistancePct,
                    direction: vwap.direction,
                    explanation: vwap.explanation
                };
                break;
            }

            case "detect_failed_breakouts": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 200);
                const atr = computeAtr(c, 14);
                const struct = analyzeMarketStructure(c, atr);
                const pa = analyzePriceAction(c, atr, c.length - 1);
                const fb = detectFailedBreakouts(c, atr, struct, pa, null, tf);
                result = {
                    symbol,
                    timeframe: tf,
                    hasBullTrap: fb.hasActiveBullTrap,
                    hasBearTrap: fb.hasActiveBearTrap,
                    latestEvent: fb.latestEvent ? {
                        type: fb.latestEvent.type,
                        direction: fb.latestEvent.direction,
                        levelPrice: fb.latestEvent.levelPrice,
                        ageBars: fb.latestEvent.ageBars,
                        reason: fb.latestEvent.reason
                    } : null,
                    summary: fb.summary
                };
                break;
            }

            case "analyze_trend_reversal": {
                const tf = String(args.timeframe || "15m");
                const c = await getCandles(tf, 200);
                const atr = computeAtr(c, 14);
                const struct = analyzeMarketStructure(c, atr);
                const rsi = computeRsi(c, 14);
                const rev = analyzeReversalDetection({
                    candles: c,
                    structure: struct,
                    atr14: atr,
                    rsi14: rsi,
                    failedBreakout: null,
                    liquidity: null,
                    timeframe: tf
                });
                result = {
                    symbol,
                    timeframe: tf,
                    state: rev.state,
                    exhaustionDetected: rev.exhaustionSigns.length > 0,
                    exhaustionSigns: rev.exhaustionSigns,
                    extensionAtr: rev.extensionAtr,
                    reversalDirection: rev.reversalDirection,
                    summary: rev.summary
                };
                break;
            }

            case "analyze_smart_entry_timing": {
                const dir = String(args.direction || "LONG").toUpperCase();
                const c15m = await getCandles("15m", 200);
                const atr = computeAtr(c15m, 14);
                const struct = analyzeMarketStructure(c15m, atr);
                const smc = analyzeSmartMoney(c15m, struct, atr);
                const timing = analyzeSmartEntryTiming({
                    candles: c15m,
                    direction: dir as any,
                    structure: struct,
                    smartMoney: smc,
                    atr14: atr
                });
                result = {
                    symbol,
                    direction: dir,
                    state: timing.state,
                    entryQuality: timing.entryQuality,
                    preferredAction: timing.preferredAction,
                    score: timing.timingScore,
                    summary: timing.summary
                };
                break;
            }

            case "calculate_structural_risk": {
                const dir = String(args.direction || "LONG").toUpperCase();
                const entry = Number(args.entryPrice);
                const sl = Number(args.proposedSl);
                const tp1 = Number(args.proposedTp1);
                const riskDist = Math.abs(entry - sl);
                const rewardDist = Math.abs(tp1 - entry);
                const rr = riskDist > 0 ? rewardDist / riskDist : 0;
                const isSlValid = dir === "LONG" ? sl < entry : sl > entry;
                const isTpValid = dir === "LONG" ? tp1 > entry : tp1 < entry;

                result = {
                    symbol,
                    direction: dir,
                    entryPrice: entry,
                    stopLoss: sl,
                    tp1,
                    riskDistance: riskDist,
                    rewardDistance: rewardDist,
                    rawRiskReward: Math.round(rr * 100) / 100,
                    isSlCorrectSide: isSlValid,
                    isTpCorrectSide: isTpValid,
                    passesMinRrThreshold: rr >= 1.5
                };
                break;
            }

            case "analyze_market_scenarios": {
                const c15m = await getCandles("15m", 200);
                const atr = computeAtr(c15m, 14);
                const struct = analyzeMarketStructure(c15m, atr);
                const rsi = computeRsi(c15m, 14);
                const last = c15m[c15m.length - 1];

                const bullishEvidence: string[] = [];
                const bearishEvidence: string[] = [];

                if (struct.analysis.state === MarketStructureState.UPTREND_HH_HL) bullishEvidence.push("15m market structure uptrend");
                if (struct.analysis.state === MarketStructureState.DOWNTREND_LH_LL) bearishEvidence.push("15m market structure downtrend");
                if (rsi < 35) bullishEvidence.push("RSI oversold rebound potential");
                if (rsi > 65) bearishEvidence.push("RSI overbought exhaustion potential");
                if (struct.analysis.latestBos?.type === "BOS_BULLISH") bullishEvidence.push("Bullish BOS confirmed");
                if (struct.analysis.latestBos?.type === "BOS_BEARISH") bearishEvidence.push("Bearish BOS confirmed");

                result = {
                    symbol,
                    currentPrice: last?.close ?? 0,
                    bullishEvidence,
                    bearishEvidence,
                    preliminaryBias: bullishEvidence.length > bearishEvidence.length ? "BULLISH" : bearishEvidence.length > bullishEvidence.length ? "BEARISH" : "NEUTRAL"
                };
                break;
            }

            case "validate_forecast_invalidation": {
                const dir = String(args.direction || "LONG").toUpperCase();
                const invLevel = Number(args.invalidationLevel);
                const c15m = await getCandles("15m", 10);
                const lastClose = c15m[c15m.length - 1]?.close ?? 0;
                const isInvalidated = dir === "LONG" ? lastClose <= invLevel : lastClose >= invLevel;

                result = {
                    symbol,
                    direction: dir,
                    invalidationLevel: invLevel,
                    latestClose: lastClose,
                    isInvalidated,
                    status: isInvalidated ? "INVALIDATED" : "VALID"
                };
                break;
            }

            default:
                success = false;
                result = { error: `Unknown tool name: ${toolName}` };
        }
    } catch (err: any) {
        success = false;
        result = { error: err?.message ?? String(err) };
    }

    const duration = Date.now() - started;
    const log: ToolCallLog = {
        toolName,
        args,
        resultSummary: typeof result === "object" ? JSON.stringify(result).slice(0, 300) : String(result),
        executionTimeMs: duration,
        success
    };

    return { result, log };
}
