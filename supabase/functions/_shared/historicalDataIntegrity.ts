import type { Candle } from "./indicators.ts";
import type { HistoricalDataIntegrityReport, HistoricalDataGap } from "./historicalIntelligenceModels.ts";

export const TIMEFRAME_STEP_MS: Record<string, number> = {
    "5m": 5 * 60 * 1000,
    "15m": 15 * 60 * 1000,
    "1h": 60 * 60 * 1000,
    "4h": 4 * 60 * 60 * 1000,
    "1d": 24 * 60 * 60 * 1000
};

export function getTimeframeStepMs(timeframe: string): number {
    return TIMEFRAME_STEP_MS[timeframe.toLowerCase()] ?? 15 * 60 * 1000;
}

export class HistoricalDataIntegrityEngine {

    /**
     * Inspects, validates, cleans, and deduplicates historical candles.
     * Enforces strictly completed candle boundaries (closeTime <= nowMillis).
     * Never fabricates missing candles.
     */
    static validateAndSanitize(
        symbol: string,
        timeframe: string,
        rawCandles: Candle[],
        nowMillis: number = Date.now(),
        allowStaleHistorical: boolean = false,
        provenance: string = "LIVE_BINANCE_FUTURES"
    ): {
        sanitizedCandles: Candle[];
        report: HistoricalDataIntegrityReport;
        detectedGaps: HistoricalDataGap[];
    } {
        void allowStaleHistorical;
        const cleanSymbol = symbol.trim().toUpperCase();
        const stepMs = getTimeframeStepMs(timeframe);
        const issues: string[] = [];

        if (rawCandles.length === 0) {
            return {
                sanitizedCandles: [],
                report: {
                    symbol: cleanSymbol,
                    timeframe,
                    totalCandlesChecked: 0,
                    validCandlesCount: 0,
                    corruptCandlesCount: 0,
                    duplicatesRemovedCount: 0,
                    chronologicalOrderValid: true,
                    gapsDetectedCount: 0,
                    earliestCandleTime: null,
                    latestCandleTime: null,
                    dataQualityPct: 0.0,
                    issues: ["No historical candle data supplied"],
                    unclosedDroppedCount: 0,
                    missingCandlesCount: 0,
                    provenance,
                    detectedGaps: []
                },
                detectedGaps: []
            };
        }

        let corruptCount = 0;
        let unclosedDropped = 0;

        // Step 1: Filter out mathematically corrupt candles and unclosed candles
        const validCandles: Candle[] = [];
        for (const c of rawCandles) {
            const hasFinitePrices =
                Number.isFinite(c.open) && c.open > 0 &&
                Number.isFinite(c.high) && c.high > 0 &&
                Number.isFinite(c.low) && c.low > 0 &&
                Number.isFinite(c.close) && c.close > 0 &&
                Number.isFinite(c.volume) && c.volume >= 0 &&
                Number.isFinite(c.openTime) && c.openTime > 0 &&
                Number.isFinite(c.closeTime) && c.closeTime >= c.openTime;

            if (!hasFinitePrices) {
                corruptCount++;
                continue;
            }

            // OHLC structural consistency check
            const ohlcValid =
                c.high >= c.low &&
                c.high >= c.open &&
                c.high >= c.close &&
                c.low <= c.open &&
                c.low <= c.close;

            if (!ohlcValid) {
                corruptCount++;
                continue;
            }

            // Completed candle rule: omit incomplete current candle if closeTime > nowMillis
            if (c.closeTime > nowMillis) {
                unclosedDropped++;
                continue;
            }

            validCandles.push(c);
        }

        if (unclosedDropped > 0) {
            issues.push(`Dropped ${unclosedDropped} incomplete unclosed candle(s) to guarantee closed-candle integrity`);
        }
        if (corruptCount > 0) {
            issues.push(`Filtered ${corruptCount} corrupt or invalid OHLCV record(s)`);
        }

        // Step 2: Sort chronologically by openTime
        let chronologicalOrderValid = true;
        for (let i = 1; i < validCandles.length; i++) {
            if (validCandles[i].openTime < validCandles[i - 1].openTime) {
                chronologicalOrderValid = false;
                break;
            }
        }
        if (!chronologicalOrderValid) {
            issues.push("Re-ordered out-of-sequence historical candles chronologically");
        }
        validCandles.sort((a, b) => a.openTime - b.openTime);

        // Step 3: Deduplicate by openTime
        const uniqueCandles: Candle[] = [];
        let duplicatesCount = 0;
        const seenOpenTimes = new Set<number>();

        for (const c of validCandles) {
            if (seenOpenTimes.has(c.openTime)) {
                duplicatesCount++;
            } else {
                seenOpenTimes.add(c.openTime);
                uniqueCandles.push(c);
            }
        }

        if (duplicatesCount > 0) {
            issues.push(`Deduplicated ${duplicatesCount} duplicate timestamp record(s)`);
        }

        // Step 4: Detect historical gaps without fabricating
        const detectedGaps: HistoricalDataGap[] = [];
        const maxAllowedStepDelta = stepMs * 1.5; // allowance for small timing skew

        for (let i = 1; i < uniqueCandles.length; i++) {
            const prev = uniqueCandles[i - 1];
            const curr = uniqueCandles[i];
            const delta = curr.openTime - prev.openTime;

            if (delta > maxAllowedStepDelta) {
                const missingBars = Math.max(1, Math.round(delta / stepMs) - 1);
                detectedGaps.push({
                    symbol: cleanSymbol,
                    timeframe,
                    gapStartTime: prev.closeTime + 1,
                    gapEndTime: curr.openTime - 1,
                    missingCount: missingBars,
                    isRepaired: false
                });
            }
        }

        const totalMissing = detectedGaps.reduce((acc, g) => acc + g.missingCount, 0);
        if (detectedGaps.length > 0) {
            issues.push(`Detected ${detectedGaps.length} historical gap(s) totaling ~${totalMissing} missing candle(s)`);
        }

        const earliestOpenTime = uniqueCandles.length > 0 ? uniqueCandles[0].openTime : null;
        const latestOpenTime = uniqueCandles.length > 0 ? uniqueCandles[uniqueCandles.length - 1].openTime : null;
        const latestCloseTime = uniqueCandles.length > 0 ? uniqueCandles[uniqueCandles.length - 1].closeTime : null;

        // Data quality score using inclusive (+1) bar count across the span
        const expectedCount = earliestOpenTime !== null && latestOpenTime !== null && latestOpenTime >= earliestOpenTime
            ? Math.max(uniqueCandles.length, Math.floor((latestOpenTime - earliestOpenTime) / stepMs) + 1)
            : uniqueCandles.length;
        const dataQualityPct = expectedCount > 0
            ? Math.min(100.0, Math.max(0.0, +((uniqueCandles.length / expectedCount) * 100.0).toFixed(2)))
            : 0.0;

        return {
            sanitizedCandles: uniqueCandles,
            report: {
                symbol: cleanSymbol,
                timeframe,
                totalCandlesChecked: rawCandles.length,
                validCandlesCount: uniqueCandles.length,
                corruptCandlesCount: corruptCount,
                duplicatesRemovedCount: duplicatesCount,
                chronologicalOrderValid,
                gapsDetectedCount: detectedGaps.length,
                earliestCandleTime: earliestOpenTime,
                latestCandleTime: latestCloseTime,
                dataQualityPct,
                issues,
                unclosedDroppedCount: unclosedDropped,
                missingCandlesCount: totalMissing,
                provenance,
                detectedGaps
            },
            detectedGaps
        };
    }

    public sanitizeAndValidate(candles: Candle[], nowMillis: number = Date.now()): Candle[] {
        return HistoricalDataIntegrityEngine.validateAndSanitize("SYMBOL", "15m", candles, nowMillis, true).sanitizedCandles;
    }

    public validateIntegrity(
        symbol: string,
        timeframe: string,
        candles: Candle[],
        nowMillis: number = Date.now(),
        provenance: string = "LIVE_BINANCE_FUTURES"
    ): HistoricalDataIntegrityReport {
        return HistoricalDataIntegrityEngine.validateAndSanitize(symbol, timeframe, candles, nowMillis, true, provenance).report;
    }
}
