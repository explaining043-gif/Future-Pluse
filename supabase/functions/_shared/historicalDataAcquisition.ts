import type { Candle } from "./indicators.ts";
import { HistoricalDataIntegrityEngine, getTimeframeStepMs } from "./historicalDataIntegrity.ts";
import type { HistoricalSyncStatus, HistoricalDataGap, HistoricalDataIntegrityReport } from "./historicalIntelligenceModels.ts";

export const SUPPORTED_HISTORICAL_TIMEFRAMES = ["5m", "15m", "1h", "4h", "1d"] as const;

export interface HistoricalDownloadOptions {
    startTime?: number | null;
    endTime?: number | null;
    limitPerRequest?: number;
    maxCandlesPerRun?: number;
    throttleDelayMs?: number;
    repairGaps?: boolean;
    maxGapRepairs?: number;
}

export interface HistoricalDownloadProgress {
    symbol: string;
    timeframe: string;
    downloadedCandles: number;
    batchesCompleted: number;
    earliestCandleTime: number | null;
    latestCandleTime: number | null;
    isFullySynced: boolean;
    nextCursorTime: number | null;
    syncStatus: HistoricalSyncStatus;
    integrityReport: HistoricalDataIntegrityReport;
    detectedGaps: HistoricalDataGap[];
}

const BINANCE_FUTURES_BASE_URL = "https://fapi.binance.com/fapi/v1";

export class HistoricalDataAcquisitionEngine {

    /**
     * Determines the earliest available listing date/timestamp for a Binance USDⓈ-M Futures symbol.
     */
    static async discoverEarliestAvailableTimestamp(symbol: string): Promise<number | null> {
        const cleanSymbol = symbol.trim().toUpperCase();
        const url = `${BINANCE_FUTURES_BASE_URL}/klines?symbol=${encodeURIComponent(cleanSymbol)}&interval=1d&startTime=1567296000000&limit=5`;
        try {
            const resp = await fetch(url, { signal: AbortSignal.timeout(10_000) });
            if (!resp.ok) return null;
            const data = await resp.json();
            if (Array.isArray(data) && data.length > 0 && Array.isArray(data[0])) {
                const earliestOpenTime = Number(data[0][0]);
                return Number.isFinite(earliestOpenTime) ? earliestOpenTime : null;
            }
        } catch {
            // Unavailable or network failure -> return null honestly
        }
        return null;
    }

    /**
     * Fetches a paginated slice of historical Binance USDⓈ-M Futures klines.
     * Respects Futures rate limits with built-in Retry-After, exponential backoff, and jitter.
     */
    static async fetchHistoricalKlinesSlice(
        symbol: string,
        timeframe: string,
        startTime?: number | null,
        endTime?: number | null,
        limit: number = 1000
    ): Promise<Candle[]> {
        const cleanSymbol = symbol.trim().toUpperCase();
        const queryParams = new URLSearchParams({
            symbol: cleanSymbol,
            interval: timeframe,
            limit: String(Math.min(1500, Math.max(5, limit)))
        });
        if (startTime !== undefined && startTime !== null && startTime > 0) {
            queryParams.append("startTime", String(startTime));
        }
        if (endTime !== undefined && endTime !== null && endTime > 0) {
            queryParams.append("endTime", String(endTime));
        }

        const url = `${BINANCE_FUTURES_BASE_URL}/klines?${queryParams.toString()}`;
        let lastError: Error | null = null;

        for (let attempt = 0; attempt <= 3; attempt++) {
            try {
                const resp = await fetch(url, { signal: AbortSignal.timeout(12_000) });
                if (resp.ok) {
                    const raw = await resp.json();
                    if (!Array.isArray(raw)) return [];
                    const candles: Candle[] = raw.map((row: unknown[]) => ({
                        openTime: Number(row[0]),
                        open: parseFloat(String(row[1])),
                        high: parseFloat(String(row[2])),
                        low: parseFloat(String(row[3])),
                        close: parseFloat(String(row[4])),
                        volume: parseFloat(String(row[5])),
                        closeTime: Number(row[6]),
                        quoteVolume: parseFloat(String(row[7] ?? "0")),
                        trades: Number(row[8] ?? 0)
                    })).filter(c => Number.isFinite(c.openTime) && Number.isFinite(c.closeTime) && Number.isFinite(c.close));

                    candles.sort((a, b) => a.openTime - b.openTime);
                    return candles;
                }

                if (resp.status === 429 || resp.status === 418 || resp.status >= 500) {
                    const retryAfter = Number(resp.headers.get("retry-after") ?? "0");
                    const delayMs = retryAfter > 0
                        ? Math.min(10_000, retryAfter * 1000)
                        : (1200 * Math.pow(2, attempt) + Math.floor(Math.random() * 500));
                    await new Promise(r => setTimeout(r, delayMs));
                    continue;
                }

                const errTxt = await resp.text().catch(() => "");
                lastError = new Error(`Binance Futures klines ${cleanSymbol} (${timeframe}) HTTP ${resp.status}: ${errTxt.slice(0, 100)}`);
                throw lastError;
            } catch (err: unknown) {
                lastError = err instanceof Error ? err : new Error(String(err));
                if (attempt >= 3) break;
                await new Promise(r => setTimeout(r, 800 * Math.pow(2, attempt) + Math.floor(Math.random() * 300)));
            }
        }

        throw lastError ?? new Error(`Failed to fetch historical klines for ${cleanSymbol}`);
    }

    /**
     * Downloads historical data forward in sequential chunks starting from a given cursor or listing date.
     * Enforces closed-candle boundaries, detects/repairs gaps, and emits honest integrity metadata.
     */
    static async downloadHistoricalWindow(
        symbol: string,
        timeframe: string,
        options: HistoricalDownloadOptions = {}
    ): Promise<{
        candles: Candle[];
        progress: HistoricalDownloadProgress;
    }> {
        const cleanSymbol = symbol.trim().toUpperCase();
        const tfLower = timeframe.trim().toLowerCase();
        const stepMs = getTimeframeStepMs(tfLower);
        const limitPerReq = options.limitPerRequest ?? 1000;
        const maxCandles = options.maxCandlesPerRun ?? 5000;
        const throttleMs = options.throttleDelayMs ?? 150;
        const repairGaps = options.repairGaps ?? true;
        const maxGapRepairs = options.maxGapRepairs ?? 3;

        const listingTime = await this.discoverEarliestAvailableTimestamp(cleanSymbol);
        let cursorTime = options.startTime && options.startTime > 0 ? options.startTime : listingTime;
        const now = options.endTime ?? Date.now();
        const accumulatedCandles: Candle[] = [];
        let batches = 0;
        let reachedLiveEdge = false;

        while (cursorTime && cursorTime < now - stepMs && accumulatedCandles.length < maxCandles) {
            batches++;
            const slice = await this.fetchHistoricalKlinesSlice(cleanSymbol, tfLower, cursorTime, now, limitPerReq);

            if (slice.length === 0) {
                reachedLiveEdge = true;
                break;
            }

            accumulatedCandles.push(...slice);
            const lastCandle = slice[slice.length - 1];

            if (slice.length < limitPerReq || lastCandle.closeTime >= now - stepMs) {
                reachedLiveEdge = true;
                cursorTime = lastCandle.closeTime + 1;
                break;
            }

            cursorTime = lastCandle.closeTime + 1;

            if (throttleMs > 0) {
                await new Promise(r => setTimeout(r, throttleMs));
            }
        }

        let validation = HistoricalDataIntegrityEngine.validateAndSanitize(
            cleanSymbol,
            tfLower,
            accumulatedCandles,
            now,
            false,
            "LIVE_BINANCE_FUTURES"
        );

        if (repairGaps && validation.detectedGaps.length > 0) {
            const merged = [...validation.sanitizedCandles];
            let repairedAny = false;
            for (const gap of validation.detectedGaps.slice(0, maxGapRepairs)) {
                try {
                    const repaired = await this.repairHistoricalGap(gap, now);
                    if (repaired.length > 0) {
                        merged.push(...repaired);
                        repairedAny = true;
                    }
                } catch {
                    // Preserve gap honestly in integrity report
                }
            }
            if (repairedAny) {
                validation = HistoricalDataIntegrityEngine.validateAndSanitize(
                    cleanSymbol,
                    tfLower,
                    merged,
                    now,
                    false,
                    "LIVE_BINANCE_FUTURES"
                );
            }
        }

        const sanitizedCandles = validation.sanitizedCandles;
        const report = validation.report;
        const isFullySynced = sanitizedCandles.length > 0 && report.gapsDetectedCount === 0 && reachedLiveEdge;

        const syncStatus: HistoricalSyncStatus = {
            symbol: cleanSymbol,
            timeframe: tfLower,
            earliestCandleTime: report.earliestCandleTime,
            latestCandleTime: report.latestCandleTime,
            totalCandles: sanitizedCandles.length,
            isComplete: isFullySynced,
            lastSyncedAtMillis: now,
            gapCount: report.gapsDetectedCount,
            syncCursor: cursorTime ?? null,
            listingTime,
            dataQualityPct: report.dataQualityPct,
            provenance: "LIVE_BINANCE_FUTURES",
            corruptCandlesCount: report.corruptCandlesCount,
            unclosedDroppedCount: report.unclosedDroppedCount ?? 0
        };

        return {
            candles: sanitizedCandles,
            progress: {
                symbol: cleanSymbol,
                timeframe: tfLower,
                downloadedCandles: sanitizedCandles.length,
                batchesCompleted: batches,
                earliestCandleTime: report.earliestCandleTime,
                latestCandleTime: report.latestCandleTime,
                isFullySynced,
                nextCursorTime: cursorTime ?? null,
                syncStatus,
                integrityReport: report,
                detectedGaps: validation.detectedGaps
            }
        };
    }

    /**
     * Repairs detected historical gaps by fetching specifically the missing interval.
     */
    static async repairHistoricalGap(gap: HistoricalDataGap, nowMillis: number = Date.now()): Promise<Candle[]> {
        const slice = await this.fetchHistoricalKlinesSlice(
            gap.symbol,
            gap.timeframe,
            gap.gapStartTime,
            gap.gapEndTime,
            Math.min(1500, gap.missingCount + 5)
        );
        const { sanitizedCandles } = HistoricalDataIntegrityEngine.validateAndSanitize(
            gap.symbol,
            gap.timeframe,
            slice,
            nowMillis,
            false,
            "LIVE_BINANCE_FUTURES"
        );
        return sanitizedCandles;
    }

    /**
     * Persists sanitized historical candle chunks and sync metadata to Supabase when a client is supplied.
     */
    static async persistToSupabase(
        supabase: any,
        candles: Candle[],
        progress: HistoricalDownloadProgress,
        chunkSize: number = 1000
    ): Promise<void> {
        if (!supabase || candles.length === 0) return;

        for (let i = 0; i < candles.length; i += chunkSize) {
            const chunk = candles.slice(i, i + chunkSize);
            await supabase
                .from("historical_market_data")
                .upsert({
                    symbol: progress.symbol,
                    timeframe: progress.timeframe,
                    start_time: chunk[0].openTime,
                    end_time: chunk[chunk.length - 1].closeTime,
                    candle_count: chunk.length,
                    candles_json: chunk,
                    is_verified: true,
                    provenance: progress.syncStatus.provenance ?? "LIVE_BINANCE_FUTURES"
                }, { onConflict: "symbol,timeframe,start_time" });
        }

        await supabase
            .from("historical_data_sync_status")
            .upsert({
                symbol: progress.symbol,
                timeframe: progress.timeframe,
                earliest_candle_time: progress.syncStatus.earliestCandleTime,
                latest_candle_time: progress.syncStatus.latestCandleTime,
                total_candles: progress.syncStatus.totalCandles,
                is_complete: progress.syncStatus.isComplete,
                last_synced_at: new Date(progress.syncStatus.lastSyncedAtMillis).toISOString(),
                gap_count: progress.syncStatus.gapCount,
                sync_cursor: progress.syncStatus.syncCursor,
                listing_time: progress.syncStatus.listingTime,
                data_quality_pct: progress.syncStatus.dataQualityPct,
                provenance: progress.syncStatus.provenance ?? "LIVE_BINANCE_FUTURES",
                corrupt_count: progress.syncStatus.corruptCandlesCount ?? 0,
                unclosed_dropped_count: progress.syncStatus.unclosedDroppedCount ?? 0
            }, { onConflict: "symbol,timeframe" });

        if (progress.detectedGaps.length > 0) {
            const gapRows = progress.detectedGaps.map(g => ({
                symbol: g.symbol,
                timeframe: g.timeframe,
                gap_start_time: g.gapStartTime,
                gap_end_time: g.gapEndTime,
                missing_count: g.missingCount,
                is_repaired: g.isRepaired
            }));
            await supabase.from("historical_data_gaps").insert(gapRows);
        }
    }
}
