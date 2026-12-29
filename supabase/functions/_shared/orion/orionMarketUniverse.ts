/**
 * ORION Institutional High-Liquidity Daily Market Universe Selector.
 *
 * Strictly Exchange-Isolated Data Integrity:
 *  - Binance USDⓈ-M Perpetuals (`fapi.binance.com`) ranked & cached independently.
 *  - Bybit USDT Linear Perpetuals (`api.bybit.com`) ranked & cached independently.
 *  - Combined Daily Universe selects 30–50 unique eligible coins across both exchanges
 *    ranked by native 24h quote volume & liquidity quality while ALWAYS keeping each
 *    exchange's prices, spreads, funding, depth, and OI strictly separate.
 */
import type { OrionExchange, OrionRejectionCode } from "./orionTypes.ts";

export type OrionUniverseExclusionCode =
    | "NOT_TRADING_PERP"
    | "STABLECOIN_OR_FX_EXCLUDED"
    | "INVALID_PRICE"
    | "STALE_TICKER_DATA"
    | "LOW_TRADING_VOLUME"
    | "LOW_QUOTE_VOLUME"
    | "EXCESSIVE_SPREAD"
    | "WIDE_SPREAD"
    | "LOW_ACTIVITY"
    | "LOW_OPEN_INTEREST"
    | "NEW_LISTING_INSUFFICIENT_HISTORY"
    | "ABNORMAL_VOLUME"
    | "ABNORMAL_MANIPULATED_SPIKE"
    | "THIN_ORDERBOOK_DEPTH"
    | "MARKET_DATA_UNRELIABLE"
    | "RANK_CUTOFF";

export interface OrionRawExchangeTickerInput {
    exchange: OrionExchange;
    symbol: string;
    baseAsset: string;
    quoteAsset: string;
    contractType: string;
    status: string;
    lastPrice: number;
    markPrice?: number | null;
    quoteVolume24h: number;
    relativeVolume?: number | null;
    volumeAcceleration?: number | null;
    tradeCount24h?: number | null;
    bidPrice?: number | null;
    askPrice?: number | null;
    bidQty?: number | null;
    askQty?: number | null;
    orderBookTopDepthUsd?: number | null;
    openInterestUsd?: number | null;
    fundingRate?: number | null;
    priceChange24hPct?: number | null;
    launchTimeMs?: number | null;
    tickerTimestampMs?: number | null;
    historicalCandlesCount?: number | null;
}

export interface OrionUniverseFilterConfig {
    topN?: number; // default 30, max 50
    minQuoteVolume24hUsd?: number; // default 25_000_000
    maxSpreadBps?: number; // default 22 bps (0.22%)
    minTradeCount24h?: number; // default 15_000 when reported
    minOpenInterestUsd?: number; // default 5_000_000 when reported
    minOrderBookTopDepthUsd?: number; // default 25_000 when reported
    minHistoricalCandles?: number; // default 100
    minListingAgeHours?: number; // default 48h when launchTimeMs reported
    maxTickerStaleMs?: number; // default 300_000ms when tickerTimestampMs reported
    cacheTtlMs?: number; // default 180_000ms
    nowMs?: number;
}

export interface OrionRankedPerpCandidate {
    exchange: OrionExchange;
    symbol: string;
    baseAsset: string;
    quoteAsset: string;
    liquidityRank: number;
    liquidityScore: number; // 0..100
    lastPrice: number;
    markPrice: number;
    quoteVolume24h: number;
    relativeVolume: number | null;
    volumeAcceleration: number | null;
    spreadBps: number | null;
    orderBookTopDepthUsd: number | null;
    openInterestUsd: number | null;
    tradeCount24h: number | null;
    fundingRate: number;
    priceChange24hPct: number;
}

export interface OrionExcludedCoinDiagnostic {
    exchange: OrionExchange;
    symbol: string;
    reasonCode: OrionUniverseExclusionCode;
    canonicalRejectionCode: OrionRejectionCode;
    quoteVolume24h: number;
    spreadBps: number | null;
    detail: string;
}

export interface OrionExchangeUniverseResult {
    exchange: OrionExchange;
    fetchedAtMs: number;
    fromCache: boolean;
    totalDiscovered: number;
    selectedCount: number;
    topN: number;
    candidates: OrionRankedPerpCandidate[];
    excluded: OrionExcludedCoinDiagnostic[];
    degradedReason: string | null;
}

export interface OrionCombinedDailyCoinEntry {
    combinedRank: number;
    symbol: string;
    baseAsset: string;
    primaryExchange: OrionExchange;
    availableExchanges: OrionExchange[];
    highestQuoteVolume24h: number;
    bestLiquidityScore: number;
    exchangeSnapshots: {
        BINANCE?: OrionRankedPerpCandidate;
        BYBIT?: OrionRankedPerpCandidate;
    };
}

export interface OrionDualExchangeAggregation {
    fetchedAtMs: number;
    targetCount: number;
    maxCount: number;
    uniqueSelectedCount: number;
    combinedDailyUniverse: OrionCombinedDailyCoinEntry[];
    binance: OrionExchangeUniverseResult;
    bybit: OrionExchangeUniverseResult;
    crossExchangeSummary: Array<{
        symbol: string;
        availableExchanges: OrionExchange[];
        primaryExchange: OrionExchange;
        binanceQuoteVolume24h: number | null;
        bybitQuoteVolume24h: number | null;
    }>;
}

const EXCLUDED_STABLE_OR_FX_BASES = new Set([
    "USDC",
    "USDP",
    "FDUSD",
    "TUSD",
    "BUSD",
    "DAI",
    "USDT",
    "USDE",
    "USDJ",
    "EUR",
    "EURI",
    "AEUR",
    "GBP",
    "AUD"
]);

const DEFAULT_FILTER_CONFIG: Required<OrionUniverseFilterConfig> = {
    topN: 30,
    minQuoteVolume24hUsd: 25_000_000,
    maxSpreadBps: 22,
    minTradeCount24h: 15_000,
    minOpenInterestUsd: 5_000_000,
    minOrderBookTopDepthUsd: 25_000,
    minHistoricalCandles: 100,
    minListingAgeHours: 48,
    maxTickerStaleMs: 300_000,
    cacheTtlMs: 180_000,
    nowMs: 0
};

// Strictly separated per-exchange TTL cache (BINANCE and BYBIT never share entries)
const exchangeUniverseCache = new Map<OrionExchange, { expiresAtMs: number; key: string; result: OrionExchangeUniverseResult }>();

export function clearOrionUniverseCache(exchange?: OrionExchange): void {
    if (exchange) {
        exchangeUniverseCache.delete(exchange);
    } else {
        exchangeUniverseCache.clear();
    }
}

export function computeSpreadBps(bidPrice: number | null | undefined, askPrice: number | null | undefined, refPrice: number): number | null {
    if (!bidPrice || !askPrice || bidPrice <= 0 || askPrice <= 0 || askPrice < bidPrice) return null;
    const mid = (bidPrice + askPrice) / 2;
    const denom = mid > 0 ? mid : refPrice;
    if (!(denom > 0)) return null;
    return Math.round(((askPrice - bidPrice) / denom) * 10_000 * 100) / 100;
}

/**
 * Pure deterministic liquidity ranking & filtering engine.
 * Can run directly in unit tests or backtests without network access.
 */
export function rankAndFilterOrionUniverse(
    exchange: OrionExchange,
    rawInputs: OrionRawExchangeTickerInput[],
    config: OrionUniverseFilterConfig = {}
): OrionExchangeUniverseResult {
    const nowMs = config.nowMs && config.nowMs > 0 ? config.nowMs : Date.now();
    const topN = Math.max(1, Math.min(50, Math.round(config.topN ?? DEFAULT_FILTER_CONFIG.topN)));
    const minVol = config.minQuoteVolume24hUsd ?? DEFAULT_FILTER_CONFIG.minQuoteVolume24hUsd;
    const maxSpreadBps = config.maxSpreadBps ?? DEFAULT_FILTER_CONFIG.maxSpreadBps;
    const minTrades = config.minTradeCount24h ?? DEFAULT_FILTER_CONFIG.minTradeCount24h;
    const minOi = config.minOpenInterestUsd ?? DEFAULT_FILTER_CONFIG.minOpenInterestUsd;
    const minDepth = config.minOrderBookTopDepthUsd ?? DEFAULT_FILTER_CONFIG.minOrderBookTopDepthUsd;
    const minCandles = config.minHistoricalCandles ?? DEFAULT_FILTER_CONFIG.minHistoricalCandles;
    const minAgeHours = config.minListingAgeHours ?? DEFAULT_FILTER_CONFIG.minListingAgeHours;
    const maxStaleMs = config.maxTickerStaleMs ?? DEFAULT_FILTER_CONFIG.maxTickerStaleMs;

    const eligiblePool: OrionRankedPerpCandidate[] = [];
    const excluded: OrionExcludedCoinDiagnostic[] = [];

    for (const item of rawInputs) {
        if (item.exchange !== exchange) {
            excluded.push({
                exchange,
                symbol: item.symbol,
                reasonCode: "MARKET_DATA_UNRELIABLE",
                canonicalRejectionCode: "MARKET_DATA_UNRELIABLE",
                quoteVolume24h: item.quoteVolume24h ?? 0,
                spreadBps: null,
                detail: `Exchange mismatch: expected ${exchange}, received ${item.exchange}`
            });
            continue;
        }

        const sym = String(item.symbol ?? "").trim().toUpperCase();
        const base = String(item.baseAsset ?? sym.replace(/USDT$/i, "")).trim().toUpperCase();
        const quote = String(item.quoteAsset ?? "").trim().toUpperCase();
        const statusNorm = String(item.status ?? "").trim().toUpperCase();
        const contractNorm = String(item.contractType ?? "").trim().toUpperCase();
        const isUsdtPerp =
            sym.endsWith("USDT") &&
            quote === "USDT" &&
            (statusNorm === "TRADING" || statusNorm === "ACTIVE") &&
            (contractNorm.includes("PERP") || contractNorm === "LINEARPERPETUAL" || contractNorm === "USDT_PERPETUAL");

        if (!isUsdtPerp) {
            excluded.push({
                exchange,
                symbol: sym || "UNKNOWN",
                reasonCode: "NOT_TRADING_PERP",
                canonicalRejectionCode: "INSUFFICIENT_LIQUIDITY",
                quoteVolume24h: item.quoteVolume24h ?? 0,
                spreadBps: null,
                detail: `Contract ${sym} (${contractNorm}/${statusNorm}) is not an active USDT perpetual`
            });
            continue;
        }

        if (EXCLUDED_STABLE_OR_FX_BASES.has(base)) {
            excluded.push({
                exchange,
                symbol: sym,
                reasonCode: "STABLECOIN_OR_FX_EXCLUDED",
                canonicalRejectionCode: "INSUFFICIENT_LIQUIDITY",
                quoteVolume24h: item.quoteVolume24h ?? 0,
                spreadBps: null,
                detail: `Excluded stablecoin/FX pegged base asset ${base}`
            });
            continue;
        }

        const price = Number(item.lastPrice ?? 0);
        const markPrice = Number(item.markPrice ?? price) || price;
        if (!Number.isFinite(price) || price <= 0) {
            excluded.push({
                exchange,
                symbol: sym,
                reasonCode: "MARKET_DATA_UNRELIABLE",
                canonicalRejectionCode: "MARKET_DATA_UNRELIABLE",
                quoteVolume24h: item.quoteVolume24h ?? 0,
                spreadBps: null,
                detail: `Invalid lastPrice=${item.lastPrice}`
            });
            continue;
        }

        if (item.tickerTimestampMs && item.tickerTimestampMs > 0 && nowMs - item.tickerTimestampMs > maxStaleMs) {
            excluded.push({
                exchange,
                symbol: sym,
                reasonCode: "STALE_TICKER_DATA",
                canonicalRejectionCode: "MARKET_DATA_UNRELIABLE",
                quoteVolume24h: item.quoteVolume24h ?? 0,
                spreadBps: null,
                detail: `Ticker data stale (${Math.round((nowMs - item.tickerTimestampMs) / 1000)}s old > ${Math.round(maxStaleMs / 1000)}s)`
            });
            continue;
        }

        if (item.launchTimeMs && item.launchTimeMs > 0) {
            const ageHours = (nowMs - item.launchTimeMs) / 3_600_000;
            if (ageHours < minAgeHours) {
                excluded.push({
                    exchange,
                    symbol: sym,
                    reasonCode: "NEW_LISTING_INSUFFICIENT_HISTORY",
                    canonicalRejectionCode: "MARKET_DATA_UNRELIABLE",
                    quoteVolume24h: item.quoteVolume24h ?? 0,
                    spreadBps: null,
                    detail: `Newly listed perpetual (${ageHours.toFixed(1)}h < ${minAgeHours}h minimum)`
                });
                continue;
            }
        }

        if (item.historicalCandlesCount !== null && item.historicalCandlesCount !== undefined && item.historicalCandlesCount < minCandles) {
            excluded.push({
                exchange,
                symbol: sym,
                reasonCode: "NEW_LISTING_INSUFFICIENT_HISTORY",
                canonicalRejectionCode: "MARKET_DATA_UNRELIABLE",
                quoteVolume24h: item.quoteVolume24h ?? 0,
                spreadBps: null,
                detail: `Insufficient historical candles (${item.historicalCandlesCount} < ${minCandles})`
            });
            continue;
        }

        const quoteVol = Number(item.quoteVolume24h ?? 0);
        if (!Number.isFinite(quoteVol) || quoteVol < minVol) {
            excluded.push({
                exchange,
                symbol: sym,
                reasonCode: "LOW_TRADING_VOLUME",
                canonicalRejectionCode: "LOW_TRADING_VOLUME",
                quoteVolume24h: Number.isFinite(quoteVol) ? quoteVol : 0,
                spreadBps: null,
                detail: `24h quote volume $${(quoteVol / 1e6).toFixed(2)}M below $${(minVol / 1e6).toFixed(1)}M threshold`
            });
            continue;
        }

        const spreadBps = computeSpreadBps(item.bidPrice, item.askPrice, price);
        if (spreadBps !== null && spreadBps > maxSpreadBps) {
            excluded.push({
                exchange,
                symbol: sym,
                reasonCode: "EXCESSIVE_SPREAD",
                canonicalRejectionCode: "EXCESSIVE_SPREAD",
                quoteVolume24h: quoteVol,
                spreadBps,
                detail: `Bid-ask spread ${spreadBps.toFixed(2)} bps exceeds max ${maxSpreadBps} bps`
            });
            continue;
        }

        // Top-of-book quoted liquidity check (bidQty * bidPrice + askQty * askPrice or supplied depthUsd)
        const topBidUsd = item.bidPrice && item.bidQty ? item.bidPrice * item.bidQty : 0;
        const topAskUsd = item.askPrice && item.askQty ? item.askPrice * item.askQty : 0;
        const inferredDepth = item.orderBookTopDepthUsd ?? ((topBidUsd + topAskUsd) > 0 ? topBidUsd + topAskUsd : null);
        if (inferredDepth !== null && Number.isFinite(inferredDepth) && inferredDepth > 0 && inferredDepth < minDepth * 0.25) {
            excluded.push({
                exchange,
                symbol: sym,
                reasonCode: "THIN_ORDERBOOK_DEPTH",
                canonicalRejectionCode: "INSUFFICIENT_LIQUIDITY",
                quoteVolume24h: quoteVol,
                spreadBps,
                detail: `Top-of-book liquidity $${Math.round(inferredDepth)} too thin for institutional execution`
            });
            continue;
        }

        const tradeCount = item.tradeCount24h !== null && item.tradeCount24h !== undefined ? Number(item.tradeCount24h) : null;
        if (tradeCount !== null && Number.isFinite(tradeCount) && tradeCount > 0 && tradeCount < minTrades) {
            excluded.push({
                exchange,
                symbol: sym,
                reasonCode: "LOW_ACTIVITY",
                canonicalRejectionCode: "LOW_TRADING_VOLUME",
                quoteVolume24h: quoteVol,
                spreadBps,
                detail: `24h trade count ${tradeCount} below ${minTrades} threshold`
            });
            continue;
        }

        const oiUsd = item.openInterestUsd !== null && item.openInterestUsd !== undefined ? Number(item.openInterestUsd) : null;
        if (oiUsd !== null && Number.isFinite(oiUsd) && oiUsd < minOi) {
            excluded.push({
                exchange,
                symbol: sym,
                reasonCode: "LOW_OPEN_INTEREST",
                canonicalRejectionCode: "INSUFFICIENT_LIQUIDITY",
                quoteVolume24h: quoteVol,
                spreadBps,
                detail: `Open interest $${(oiUsd / 1e6).toFixed(2)}M below $${(minOi / 1e6).toFixed(1)}M threshold`
            });
            continue;
        }

        const change24h = Number(item.priceChange24hPct ?? 0) || 0;
        const rvol = item.relativeVolume !== null && item.relativeVolume !== undefined ? Number(item.relativeVolume) : null;
        if (
            (Math.abs(change24h) >= 48 && ((spreadBps !== null && spreadBps > maxSpreadBps * 0.6) || quoteVol < minVol * 3)) ||
            (rvol !== null && rvol >= 8.5 && quoteVol < minVol * 2.5)
        ) {
            excluded.push({
                exchange,
                symbol: sym,
                reasonCode: "ABNORMAL_VOLUME",
                canonicalRejectionCode: "ABNORMAL_VOLUME",
                quoteVolume24h: quoteVol,
                spreadBps,
                detail: `Abnormal 24h dislocation (${change24h.toFixed(1)}%, RVOL ${rvol ?? "n/a"}x) with thin spread/liquidity`
            });
            continue;
        }

        const volLogScore = Math.min(55, Math.max(0, (Math.log10(Math.max(1, quoteVol)) - 7) * 18));
        const spreadScore = spreadBps === null ? 14 : Math.max(0, 22 - spreadBps);
        const oiScore = oiUsd === null ? 10 : Math.min(18, Math.max(0, (Math.log10(Math.max(1, oiUsd)) - 6.5) * 8));
        const depthBonus = inferredDepth !== null && inferredDepth >= minDepth ? 5 : 0;
        const liquidityScore = Math.round(Math.min(100, volLogScore + spreadScore + oiScore + depthBonus));

        eligiblePool.push({
            exchange,
            symbol: sym,
            baseAsset: base,
            quoteAsset: "USDT",
            liquidityRank: 0,
            liquidityScore,
            lastPrice: price,
            markPrice,
            quoteVolume24h: quoteVol,
            relativeVolume: rvol,
            volumeAcceleration: item.volumeAcceleration ?? null,
            spreadBps,
            orderBookTopDepthUsd: inferredDepth !== null ? Math.round(inferredDepth) : null,
            openInterestUsd: oiUsd,
            tradeCount24h: tradeCount,
            fundingRate: Number(item.fundingRate ?? 0) || 0,
            priceChange24hPct: change24h
        });
    }

    // Strict primary ranking by 24h quote volume descending, tie-broken by liquidityScore
    eligiblePool.sort((a, b) => {
        if (b.quoteVolume24h !== a.quoteVolume24h) return b.quoteVolume24h - a.quoteVolume24h;
        return b.liquidityScore - a.liquidityScore;
    });

    const selected = eligiblePool.slice(0, topN).map((c, idx) => ({
        ...c,
        liquidityRank: idx + 1
    }));

    for (const dropped of eligiblePool.slice(topN)) {
        excluded.push({
            exchange,
            symbol: dropped.symbol,
            reasonCode: "RANK_CUTOFF",
            canonicalRejectionCode: "LOW_TRADING_VOLUME",
            quoteVolume24h: dropped.quoteVolume24h,
            spreadBps: dropped.spreadBps,
            detail: `Ranked outside Top ${topN} by 24h quote volume ($${(dropped.quoteVolume24h / 1e6).toFixed(2)}M)`
        });
    }

    return {
        exchange,
        fetchedAtMs: nowMs,
        fromCache: false,
        totalDiscovered: rawInputs.length,
        selectedCount: selected.length,
        topN,
        candidates: selected,
        excluded,
        degradedReason: null
    };
}

async function fetchJsonSafe<T>(url: string, timeoutMs = 12_000): Promise<T | null> {
    try {
        const resp = await fetch(url, { signal: AbortSignal.timeout(timeoutMs) });
        if (!resp.ok) return null;
        return await resp.json() as T;
    } catch {
        return null;
    }
}

/**
 * Fetches & ranks the Binance USDⓈ-M Perpetual institutional universe.
 * Uses only Binance APIs (`fapi.binance.com`). Never touches Bybit endpoints.
 */
export async function fetchBinanceInstitutionalUniverse(
    config: OrionUniverseFilterConfig = {}
): Promise<OrionExchangeUniverseResult> {
    const nowMs = config.nowMs && config.nowMs > 0 ? config.nowMs : Date.now();
    const ttl = config.cacheTtlMs ?? DEFAULT_FILTER_CONFIG.cacheTtlMs;
    const topN = Math.max(1, Math.min(50, Math.round(config.topN ?? DEFAULT_FILTER_CONFIG.topN)));
    const cacheKey = `BINANCE:${topN}:${config.minQuoteVolume24hUsd ?? DEFAULT_FILTER_CONFIG.minQuoteVolume24hUsd}`;

    const cached = exchangeUniverseCache.get("BINANCE");
    if (cached && cached.key === cacheKey && cached.expiresAtMs > nowMs) {
        return { ...cached.result, fromCache: true };
    }

    const [infoData, tickerData, bookData, premData] = await Promise.all([
        fetchJsonSafe<any>("https://fapi.binance.com/fapi/v1/exchangeInfo", 14_000),
        fetchJsonSafe<any[]>("https://fapi.binance.com/fapi/v1/ticker/24hr", 14_000),
        fetchJsonSafe<any[]>("https://fapi.binance.com/fapi/v1/ticker/bookTicker", 12_000),
        fetchJsonSafe<any[]>("https://fapi.binance.com/fapi/v1/premiumIndex", 12_000)
    ]);

    if (!infoData?.symbols || !Array.isArray(tickerData)) {
        if (cached) {
            return {
                ...cached.result,
                fromCache: true,
                degradedReason: "Binance universe refresh failed; served last known isolated cache"
            };
        }
        return {
            exchange: "BINANCE",
            fetchedAtMs: nowMs,
            fromCache: false,
            totalDiscovered: 0,
            selectedCount: 0,
            topN,
            candidates: [],
            excluded: [],
            degradedReason: "Binance exchangeInfo or 24hr ticker unavailable"
        };
    }

    const tickerMap = new Map<string, any>(tickerData.map((t: any) => [String(t.symbol ?? "").toUpperCase(), t]));
    const bookMap = new Map<string, any>(
        (Array.isArray(bookData) ? bookData : []).map((b: any) => [String(b.symbol ?? "").toUpperCase(), b])
    );
    const premMap = new Map<string, any>(
        (Array.isArray(premData) ? premData : []).map((p: any) => [String(p.symbol ?? "").toUpperCase(), p])
    );

    const rawInputs: OrionRawExchangeTickerInput[] = [];
    for (const symInfo of infoData.symbols) {
        const sym = String(symInfo?.symbol ?? "").toUpperCase();
        if (!sym) continue;
        const t = tickerMap.get(sym);
        const b = bookMap.get(sym);
        const p = premMap.get(sym);
        rawInputs.push({
            exchange: "BINANCE",
            symbol: sym,
            baseAsset: String(symInfo.baseAsset ?? ""),
            quoteAsset: String(symInfo.quoteAsset ?? ""),
            contractType: String(symInfo.contractType ?? ""),
            status: String(symInfo.status ?? ""),
            lastPrice: parseFloat(t?.lastPrice ?? "0") || 0,
            markPrice: parseFloat(p?.markPrice ?? t?.lastPrice ?? "0") || 0,
            quoteVolume24h: parseFloat(t?.quoteVolume ?? "0") || 0,
            tradeCount24h: Number.isFinite(Number(t?.count)) ? Number(t.count) : null,
            bidPrice: parseFloat(b?.bidPrice ?? "0") || null,
            askPrice: parseFloat(b?.askPrice ?? "0") || null,
            bidQty: parseFloat(b?.bidQty ?? "0") || null,
            askQty: parseFloat(b?.askQty ?? "0") || null,
            openInterestUsd: null,
            fundingRate: parseFloat(p?.lastFundingRate ?? "0") || 0,
            priceChange24hPct: parseFloat(t?.priceChangePercent ?? "0") || 0,
            launchTimeMs: Number.isFinite(Number(symInfo.onboardDate)) ? Number(symInfo.onboardDate) : null,
            tickerTimestampMs: Number.isFinite(Number(t?.closeTime)) ? Number(t.closeTime) : null
        });
    }

    const result = rankAndFilterOrionUniverse("BINANCE", rawInputs, { ...config, topN, nowMs });

    // Enrich top ranked Binance candidates selectively with live Open Interest (respecting rate limits)
    if (result.candidates.length > 0) {
        const topForOi = result.candidates.slice(0, 15);
        await Promise.all(
            topForOi.map(async (c) => {
                const oiResp = await fetchJsonSafe<any>(
                    `https://fapi.binance.com/fapi/v1/openInterest?symbol=${encodeURIComponent(c.symbol)}`,
                    4_000
                );
                const oiContracts = parseFloat(oiResp?.openInterest ?? "0");
                if (Number.isFinite(oiContracts) && oiContracts > 0 && c.lastPrice > 0) {
                    c.openInterestUsd = Math.round(oiContracts * c.lastPrice);
                }
            })
        );
    }

    exchangeUniverseCache.set("BINANCE", {
        expiresAtMs: nowMs + ttl,
        key: cacheKey,
        result
    });
    return result;
}

/**
 * Fetches & ranks the Bybit USDT Linear Perpetual institutional universe.
 * Uses only Bybit V5 APIs (`api.bybit.com`). Never touches Binance endpoints.
 */
export async function fetchBybitInstitutionalUniverse(
    config: OrionUniverseFilterConfig = {}
): Promise<OrionExchangeUniverseResult> {
    const nowMs = config.nowMs && config.nowMs > 0 ? config.nowMs : Date.now();
    const ttl = config.cacheTtlMs ?? DEFAULT_FILTER_CONFIG.cacheTtlMs;
    const topN = Math.max(1, Math.min(50, Math.round(config.topN ?? DEFAULT_FILTER_CONFIG.topN)));
    const cacheKey = `BYBIT:${topN}:${config.minQuoteVolume24hUsd ?? DEFAULT_FILTER_CONFIG.minQuoteVolume24hUsd}`;

    const cached = exchangeUniverseCache.get("BYBIT");
    if (cached && cached.key === cacheKey && cached.expiresAtMs > nowMs) {
        return { ...cached.result, fromCache: true };
    }

    const [instResp, tickerResp] = await Promise.all([
        fetchJsonSafe<any>("https://api.bybit.com/v5/market/instruments-info?category=linear&limit=500", 14_000),
        fetchJsonSafe<any>("https://api.bybit.com/v5/market/tickers?category=linear", 14_000)
    ]);

    const tickerList: any[] = Array.isArray(tickerResp?.result?.list) ? tickerResp.result.list : [];
    const instList: any[] = Array.isArray(instResp?.result?.list) ? instResp.result.list : [];
    if (tickerList.length === 0) {
        if (cached) {
            return {
                ...cached.result,
                fromCache: true,
                degradedReason: "Bybit universe refresh failed; served last known isolated cache"
            };
        }
        return {
            exchange: "BYBIT",
            fetchedAtMs: nowMs,
            fromCache: false,
            totalDiscovered: 0,
            selectedCount: 0,
            topN,
            candidates: [],
            excluded: [],
            degradedReason: "Bybit V5 tickers unavailable"
        };
    }

    const instMap = new Map<string, any>(instList.map((i: any) => [String(i.symbol ?? "").toUpperCase(), i]));
    const rawInputs: OrionRawExchangeTickerInput[] = [];
    for (const item of tickerList) {
        const sym = String(item?.symbol ?? "").toUpperCase();
        if (!sym) continue;
        const inst = instMap.get(sym);
        const launchMs = Number(inst?.launchTime ?? 0);
        rawInputs.push({
            exchange: "BYBIT",
            symbol: sym,
            baseAsset: String(inst?.baseCoin ?? sym.replace(/USDT$/i, "")),
            quoteAsset: String(inst?.quoteCoin ?? (sym.endsWith("USDT") ? "USDT" : "")),
            contractType: String(inst?.contractType ?? "LinearPerpetual"),
            status: String(inst?.status ?? "Trading"),
            lastPrice: parseFloat(item?.lastPrice ?? "0") || 0,
            markPrice: parseFloat(item?.markPrice ?? item?.lastPrice ?? "0") || 0,
            quoteVolume24h: parseFloat(item?.turnover24h ?? "0") || 0,
            tradeCount24h: null,
            bidPrice: parseFloat(item?.bid1Price ?? "0") || null,
            askPrice: parseFloat(item?.ask1Price ?? "0") || null,
            bidQty: parseFloat(item?.bid1Size ?? "0") || null,
            askQty: parseFloat(item?.ask1Size ?? "0") || null,
            openInterestUsd: parseFloat(item?.openInterestValue ?? "0") || null,
            fundingRate: parseFloat(item?.fundingRate ?? "0") || 0,
            priceChange24hPct: (parseFloat(item?.price24hPcnt ?? "0") || 0) * 100,
            launchTimeMs: Number.isFinite(launchMs) && launchMs > 0 ? launchMs : null,
            tickerTimestampMs: Number(tickerResp?.time ?? 0) || nowMs
        });
    }

    const result = rankAndFilterOrionUniverse("BYBIT", rawInputs, { ...config, topN, nowMs });
    exchangeUniverseCache.set("BYBIT", {
        expiresAtMs: nowMs + ttl,
        key: cacheKey,
        result
    });
    return result;
}

/**
 * Builds the Combined Daily Universe of 30–50 unique eligible coins across Binance & Bybit
 * while preserving completely exchange-isolated market specs, prices, spreads, and funding rates.
 */
export function buildCombinedDailyUniverse(
    binance: OrionExchangeUniverseResult,
    bybit: OrionExchangeUniverseResult,
    options: { targetCount?: number; maxCount?: number } = {}
): OrionDualExchangeAggregation {
    const targetCount = Math.max(10, Math.min(50, options.targetCount ?? 30));
    const maxCount = Math.max(targetCount, Math.min(50, options.maxCount ?? 50));

    const bySym = new Map<string, { bin?: OrionRankedPerpCandidate; byb?: OrionRankedPerpCandidate }>();
    for (const c of binance.candidates) {
        bySym.set(c.symbol, { ...(bySym.get(c.symbol) ?? {}), bin: c });
    }
    for (const c of bybit.candidates) {
        bySym.set(c.symbol, { ...(bySym.get(c.symbol) ?? {}), byb: c });
    }

    const entries: OrionCombinedDailyCoinEntry[] = [...bySym.entries()].map(([symbol, entry]) => {
        const availableExchanges: OrionExchange[] = [];
        if (entry.bin) availableExchanges.push("BINANCE");
        if (entry.byb) availableExchanges.push("BYBIT");
        const binVol = entry.bin?.quoteVolume24h ?? 0;
        const bybVol = entry.byb?.quoteVolume24h ?? 0;
        const primaryExchange: OrionExchange =
            entry.bin && entry.byb ? (binVol >= bybVol ? "BINANCE" : "BYBIT") : (entry.bin ? "BINANCE" : "BYBIT");

        return {
            combinedRank: 0,
            symbol,
            baseAsset: entry.bin?.baseAsset ?? entry.byb?.baseAsset ?? symbol.replace(/USDT$/i, ""),
            primaryExchange,
            availableExchanges,
            highestQuoteVolume24h: Math.max(binVol, bybVol),
            bestLiquidityScore: Math.max(entry.bin?.liquidityScore ?? 0, entry.byb?.liquidityScore ?? 0),
            exchangeSnapshots: {
                ...(entry.bin ? { BINANCE: entry.bin } : {}),
                ...(entry.byb ? { BYBIT: entry.byb } : {})
            }
        };
    });

    entries.sort((a, b) => {
        if (b.highestQuoteVolume24h !== a.highestQuoteVolume24h) return b.highestQuoteVolume24h - a.highestQuoteVolume24h;
        return b.bestLiquidityScore - a.bestLiquidityScore;
    });

    const combinedDailyUniverse = entries.slice(0, maxCount).map((e, idx) => ({
        ...e,
        combinedRank: idx + 1
    }));

    const crossExchangeSummary = combinedDailyUniverse.map((e) => ({
        symbol: e.symbol,
        availableExchanges: e.availableExchanges,
        primaryExchange: e.primaryExchange,
        binanceQuoteVolume24h: e.exchangeSnapshots.BINANCE?.quoteVolume24h ?? null,
        bybitQuoteVolume24h: e.exchangeSnapshots.BYBIT?.quoteVolume24h ?? null
    }));

    return {
        fetchedAtMs: Math.max(binance.fetchedAtMs, bybit.fetchedAtMs),
        targetCount,
        maxCount,
        uniqueSelectedCount: combinedDailyUniverse.length,
        combinedDailyUniverse,
        binance,
        bybit,
        crossExchangeSummary
    };
}

export function aggregateOrionExchangeUniverses(
    binance: OrionExchangeUniverseResult,
    bybit: OrionExchangeUniverseResult
): OrionDualExchangeAggregation {
    return buildCombinedDailyUniverse(binance, bybit, { targetCount: 30, maxCount: 50 });
}
