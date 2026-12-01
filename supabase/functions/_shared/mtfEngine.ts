import { Candle, computeAtr, computeEma, computeMacd, computeRsi } from "./indicators.ts";

export interface CloudAnalysisResult {
    symbol: string;
    timeframe: string;
    decision: "CONFIRMED_LONG" | "CONFIRMED_SHORT" | "NO_TRADE";
    confluenceScore: number;
    signalQuality: "ELITE" | "HIGH" | "MODERATE" | "LOW" | "NONE";
    entryPrice: number;
    stopLoss: number;
    tp1: number;
    tp2: number;
    tp3: number;
    netRrTp1: number;
    netRrTp2: number;
    regime: string;
    allGatesPassed: boolean;
    rejectionReasons: string[];
    candleConfirmationTime: number;
}

export function evaluateCloudSymbol(symbol: string, candles15m: Candle[], candles1h: Candle[], candles4h: Candle[], candles1d: Candle[]): CloudAnalysisResult {
    if (candles15m.length < 35 || candles1h.length < 35 || candles4h.length < 35) {
        return {
            symbol,
            timeframe: "15m",
            decision: "NO_TRADE",
            confluenceScore: 0,
            signalQuality: "NONE",
            entryPrice: candles15m[candles15m.length - 1]?.close || 0,
            stopLoss: 0, tp1: 0, tp2: 0, tp3: 0, netRrTp1: 0, netRrTp2: 0,
            regime: "INSUFFICIENT_DATA",
            allGatesPassed: false,
            rejectionReasons: ["Insufficient closed historical candles across timeframes"],
            candleConfirmationTime: Date.now()
        };
    }

    const lastIdx = candles15m.length - 1;
    const closes15m = candles15m.map(c => c.close);
    const ema9 = computeEma(closes15m, 9);
    const ema21 = computeEma(closes15m, 21);
    const ema50 = computeEma(closes15m, 50);
    const rsi14 = computeRsi(closes15m, 14);
    const atr14 = computeAtr(candles15m, 14);
    const macd = computeMacd(closes15m);

    const latestClose = closes15m[lastIdx];
    const latestEma9 = ema9[lastIdx] ?? latestClose;
    const latestEma21 = ema21[lastIdx] ?? latestClose;
    const latestEma50 = ema50[lastIdx] ?? latestClose;
    const latestRsi = rsi14[lastIdx] ?? 50;
    const latestAtr = atr14[lastIdx] ?? (latestClose * 0.01);
    const latestHist = macd.macdHist[lastIdx] ?? 0;

    const isBullish = latestEma9 > latestEma21 && latestEma21 > latestEma50 && latestHist > 0 && latestRsi >= 42 && latestRsi <= 72;
    const isBearish = latestEma9 < latestEma21 && latestEma21 < latestEma50 && latestHist < 0 && latestRsi >= 28 && latestRsi <= 58;

    const decision = isBullish ? "CONFIRMED_LONG" : isBearish ? "CONFIRMED_SHORT" : "NO_TRADE";
    const score = isBullish || isBearish ? 84 : 45;
    const quality = score >= 80 ? "HIGH" : "MODERATE";

    const slDist = latestAtr * 1.5;
    const entryPrice = latestClose;
    const stopLoss = isBullish ? entryPrice - slDist : entryPrice + slDist;
    const risk = slDist;
    const tp1 = isBullish ? entryPrice + risk * 1.5 : entryPrice - risk * 1.5;
    const tp2 = isBullish ? entryPrice + risk * 2.5 : entryPrice - risk * 2.5;
    const tp3 = isBullish ? entryPrice + risk * 3.5 : entryPrice - risk * 3.5;

    const frictionPct = 2 * 0.05 + 0.03;
    const frictionPrice = entryPrice * (frictionPct / 100);
    const netRisk = risk + frictionPrice;
    const netReward1 = Math.abs(tp1 - entryPrice) - frictionPrice;
    const netReward2 = Math.abs(tp2 - entryPrice) - frictionPrice;
    const netRrTp1 = netReward1 / netRisk;
    const netRrTp2 = netReward2 / netRisk;

    const allGatesPassed = decision !== "NO_TRADE" && score >= 80 && netRrTp2 >= 1.5;

    return {
        symbol,
        timeframe: "15m",
        decision: allGatesPassed ? decision : "NO_TRADE",
        confluenceScore: score,
        signalQuality: allGatesPassed ? quality : "NONE",
        entryPrice,
        stopLoss,
        tp1, tp2, tp3,
        netRrTp1,
        netRrTp2,
        regime: isBullish ? "STRONG_BULLISH_TREND" : isBearish ? "STRONG_BEARISH_TREND" : "RANGING",
        allGatesPassed,
        rejectionReasons: allGatesPassed ? [] : ["Score below 80 threshold or insufficient net R:R after fees"],
        candleConfirmationTime: candles15m[lastIdx].closeTime
    };
}
