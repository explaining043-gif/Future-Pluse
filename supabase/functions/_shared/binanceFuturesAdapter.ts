/**
 * Production Signed Binance USD-M Futures Adapter (Live & Testnet).
 *
 * Security & Safety Guarantees:
 * - Real HMAC-SHA256 query-string request signing via Web Crypto.
 * - Server timestamp validation & recvWindow protection.
 * - Authenticated position discovery (never uses public market-data clients as trading clients).
 * - Supports One-Way ("BOTH") and Hedge ("LONG"/"SHORT") position modes.
 * - Strict reduce-only validation against confirmed remaining position size.
 * - Never opens new positions, never increases position size, never reverses a position.
 * - Idempotent clientOrderId (`newClientOrderId`) and post-submit order verification.
 * - Exchange symbol precision & step-size enforcement.
 * - Retry/backoff on HTTP 429/418/5xx with Retry-After support.
 */

import {
    buildIdempotentOrderId,
    floorQtyToStep,
    formatExactDecimal,
    hmacSha256Hex,
    roundPriceToTick
} from "./cryptoSigning.ts";
import {
    validateMonotonicStopLoss,
    validateReduceOnlyCloseSafety,
    type CancelOrdersResult,
    type ExchangeCredentials,
    type ExchangeEnvironment,
    type ExchangePermissionCheckResult,
    type ExchangePosition,
    type ExchangeSymbolRules,
    type PositionMode,
    type PositionSide,
    type ReduceOnlyCloseRequest,
    type StopLossUpdateRequest,
    type StopLossUpdateResult,
    type TakeProfitUpdateRequest,
    type TakeProfitUpdateResult,
    type VerifiedOrderResult
} from "./exchangeTypes.ts";

export const BINANCE_FUTURES_ENDPOINTS: Record<"DEMO" | "LIVE" | "TESTNET", string> = {
    DEMO: "https://demo-fapi.binance.com",
    LIVE: "https://fapi.binance.com",
    TESTNET: "https://testnet.binancefuture.com"
};

export function getBinanceFuturesBaseUrl(env: ExchangeEnvironment): string {
    if (env === "LIVE") return BINANCE_FUTURES_ENDPOINTS.LIVE;
    if (env === "DEMO") return BINANCE_FUTURES_ENDPOINTS.DEMO;
    return BINANCE_FUTURES_ENDPOINTS.TESTNET;
}

export async function signBinanceQueryString(
    params: Record<string, string | number | boolean | undefined | null>,
    apiSecret: string
): Promise<{ queryString: string; signature: string; signedQueryString: string }> {
    const entries: string[] = [];
    for (const [k, v] of Object.entries(params)) {
        if (v === undefined || v === null || v === "") continue;
        entries.push(`${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`);
    }
    const queryString = entries.join("&");
    const signature = await hmacSha256Hex(apiSecret, queryString);
    return {
        queryString,
        signature,
        signedQueryString: `${queryString}&signature=${signature}`
    };
}

function mapBinanceOrderStatus(raw: string): VerifiedOrderResult["status"] {
    switch (String(raw ?? "").toUpperCase()) {
        case "FILLED": return "FILLED";
        case "PARTIALLY_FILLED": return "PARTIALLY_FILLED";
        case "NEW": return "NEW";
        case "CANCELED":
        case "CANCELLED":
        case "EXPIRED": return "CANCELLED";
        case "REJECTED": return "REJECTED";
        default: return "UNKNOWN";
    }
}

export function parseBinancePositionRiskRows(
    rows: any[],
    environment: ExchangeEnvironment,
    isHedgeMode: boolean,
    openOrders: any[] = []
): ExchangePosition[] {
    const positions: ExchangePosition[] = [];
    const slCandidates = new Map<string, number[]>();
    const tpCandidates = new Map<string, number[]>();

    for (const o of openOrders) {
        const sym = String(o?.symbol ?? "").toUpperCase();
        const type = String(o?.type ?? "").toUpperCase();
        const stopPrice = Number(o?.stopPrice ?? 0);
        const limitPrice = Number(o?.price ?? 0);
        const posSide = String(o?.positionSide ?? "BOTH").toUpperCase();
        const isReduceOnly = o?.reduceOnly === true || String(o?.reduceOnly ?? "").toLowerCase() === "true" || o?.closePosition === true || String(o?.closePosition ?? "").toLowerCase() === "true";
        if (!sym) continue;
        const key = `${sym}:${posSide}`;
        if ((type === "STOP_MARKET" || type === "STOP") && Number.isFinite(stopPrice) && stopPrice > 0) {
            const list = slCandidates.get(key) ?? [];
            list.push(stopPrice);
            slCandidates.set(key, list);
        } else if ((type === "TAKE_PROFIT_MARKET" || type === "TAKE_PROFIT") && Number.isFinite(stopPrice) && stopPrice > 0) {
            const list = tpCandidates.get(key) ?? [];
            list.push(stopPrice);
            tpCandidates.set(key, list);
        } else if (type === "LIMIT" && isReduceOnly && Number.isFinite(limitPrice) && limitPrice > 0) {
            const list = tpCandidates.get(key) ?? [];
            list.push(limitPrice);
            tpCandidates.set(key, list);
        }
    }

    for (const row of rows) {
        const amt = Number(row?.positionAmt ?? 0);
        if (!Number.isFinite(amt) || Math.abs(amt) <= 0) continue;
        const symbol = String(row?.symbol ?? "").trim().toUpperCase();
        if (!symbol) continue;

        const rawPosSide = String(row?.positionSide ?? "BOTH").toUpperCase();
        const side: PositionSide = rawPosSide === "LONG"
            ? "LONG"
            : rawPosSide === "SHORT"
                ? "SHORT"
                : (amt >= 0 ? "LONG" : "SHORT");
        const positionMode: PositionMode = isHedgeMode || rawPosSide !== "BOTH" ? "HEDGE" : "ONE_WAY";
        const positionIdx = positionMode === "HEDGE" ? (side === "LONG" ? 1 : 2) : 0;

        const entryPrice = Number(row?.entryPrice ?? 0);
        const markPrice = Number(row?.markPrice ?? entryPrice);
        const leverage = Math.max(1, Number(row?.leverage ?? 1));
        const liqRaw = Number(row?.liquidationPrice ?? 0);
        const orderLookupKey = positionMode === "HEDGE" ? `${symbol}:${side}` : `${symbol}:BOTH`;
        const slList = slCandidates.get(orderLookupKey) ?? [];
        const tpList = tpCandidates.get(orderLookupKey) ?? [];
        // Tightest protective SL (LONG: highest SL, SHORT: lowest SL) and nearest active TP (LONG: lowest TP, SHORT: highest TP)
        const selectedSl = slList.length > 0
            ? (side === "LONG" ? Math.max(...slList) : Math.min(...slList))
            : null;
        const selectedTp = tpList.length > 0
            ? (side === "LONG" ? Math.min(...tpList) : Math.max(...tpList))
            : null;

        positions.push({
            exchange: "BINANCE",
            environment,
            symbol,
            side,
            positionIdx,
            positionMode,
            quantity: Math.abs(amt),
            entryPrice: Number.isFinite(entryPrice) ? entryPrice : 0,
            markPrice: Number.isFinite(markPrice) ? markPrice : entryPrice,
            leverage,
            unrealizedPnlUsd: Number(row?.unRealizedProfit ?? 0) || 0,
            liquidationPrice: Number.isFinite(liqRaw) && liqRaw > 0 ? liqRaw : null,
            stopLoss: selectedSl,
            takeProfit: selectedTp,
            exchangeUpdatedAtMs: Number(row?.updateTime ?? Date.now()) || Date.now()
        });
    }
    return positions;
}

export class BinanceFuturesAdapter {
    private readonly creds: ExchangeCredentials;
    private readonly fetchFn: typeof fetch;
    private readonly baseUrl: string;
    private timeOffsetMs = 0;

    constructor(creds: ExchangeCredentials, fetchFn: typeof fetch = fetch) {
        if (creds.exchange !== "BINANCE") {
            throw new Error("BinanceFuturesAdapter requires BINANCE credentials");
        }
        this.creds = creds;
        this.fetchFn = fetchFn;
        this.baseUrl = getBinanceFuturesBaseUrl(creds.environment);
    }

    private async signedRequest<T>(
        method: "GET" | "POST" | "DELETE",
        path: string,
        params: Record<string, string | number | boolean | undefined | null> = {},
        maxRetries = 2
    ): Promise<T> {
        const recvWindow = Math.min(Math.max(2000, this.creds.recvWindowMs ?? 5000), 60_000);
        let lastErr: Error | null = null;

        for (let attempt = 0; attempt <= maxRetries; attempt++) {
            const timestamp = Date.now() + this.timeOffsetMs;
            const { signedQueryString } = await signBinanceQueryString(
                { ...params, recvWindow, timestamp },
                this.creds.apiSecret
            );
            const url = `${this.baseUrl}${path}?${signedQueryString}`;
            const resp = await this.fetchFn(url, {
                method,
                headers: {
                    "X-MBX-APIKEY": this.creds.apiKey.trim(),
                    "Content-Type": "application/x-www-form-urlencoded"
                },
                signal: AbortSignal.timeout(12_000)
            }).catch((err: unknown) => {
                lastErr = err instanceof Error ? err : new Error(String(err));
                return null;
            });

            if (!resp) {
                if (attempt < maxRetries) {
                    await new Promise((r) => setTimeout(r, 400 * (attempt + 1)));
                    continue;
                }
                throw lastErr ?? new Error(`Binance network error on ${path}`);
            }

            if (resp.ok) {
                return await resp.json() as T;
            }

            const bodyText = await resp.text().catch(() => "");
            lastErr = new Error(`Binance HTTP ${resp.status} ${path}: ${bodyText.slice(0, 200)}`);

            // Retryable rate limit or transient outage
            if ((resp.status === 429 || resp.status === 418 || resp.status >= 500) && attempt < maxRetries) {
                const retryAfterSec = Number(resp.headers.get("Retry-After") ?? "0");
                const waitMs = Number.isFinite(retryAfterSec) && retryAfterSec > 0
                    ? Math.min(retryAfterSec * 1000, 10_000)
                    : 600 * Math.pow(2, attempt);
                await new Promise((r) => setTimeout(r, waitMs));
                continue;
            }
            throw lastErr;
        }
        throw lastErr ?? new Error(`Binance request failed on ${path}`);
    }

    async syncServerTime(): Promise<number> {
        const resp = await this.fetchFn(`${this.baseUrl}/fapi/v1/time`, {
            signal: AbortSignal.timeout(8_000)
        });
        if (!resp.ok) throw new Error(`Binance time sync HTTP ${resp.status}`);
        const json = await resp.json() as { serverTime?: number };
        const serverTime = Number(json?.serverTime ?? 0);
        if (Number.isFinite(serverTime) && serverTime > 0) {
            this.timeOffsetMs = serverTime - Date.now();
        }
        return this.timeOffsetMs;
    }

    async getPositionMode(): Promise<PositionMode> {
        const res = await this.signedRequest<{ dualSidePosition?: boolean }>("GET", "/fapi/v1/positionSide/dual");
        return res?.dualSidePosition === true ? "HEDGE" : "ONE_WAY";
    }

    async checkPermissionsAndConnectivity(): Promise<ExchangePermissionCheckResult> {
        try {
            const offset = await this.syncServerTime();
            const mode = await this.getPositionMode();
            await this.signedRequest<any[]>("GET", "/fapi/v2/positionRisk");
            let canTradeFutures = false;
            try {
                const acct = await this.signedRequest<{ canTrade?: boolean; canWithdraw?: boolean }>("GET", "/fapi/v2/account");
                canTradeFutures = acct?.canTrade === true;
            } catch {
                // Keep false if account permission probe fails or key lacks account read permission
                canTradeFutures = false;
            }
            return {
                connected: true,
                exchange: "BINANCE",
                environment: this.creds.environment,
                canReadPositions: true,
                canTradeFutures,
                withdrawalsEnabled: null,
                positionMode: mode,
                serverTimeOffsetMs: offset,
                error: null
            };
        } catch (err: unknown) {
            return {
                connected: false,
                exchange: "BINANCE",
                environment: this.creds.environment,
                canReadPositions: false,
                canTradeFutures: false,
                withdrawalsEnabled: null,
                positionMode: null,
                serverTimeOffsetMs: this.timeOffsetMs,
                error: err instanceof Error ? err.message : String(err)
            };
        }
    }

    async fetchSymbolRules(symbol: string): Promise<ExchangeSymbolRules> {
        const cleanSym = symbol.trim().toUpperCase();
        const resp = await this.fetchFn(`${this.baseUrl}/fapi/v1/exchangeInfo`, {
            signal: AbortSignal.timeout(10_000)
        });
        if (!resp.ok) throw new Error(`Binance exchangeInfo HTTP ${resp.status}`);
        const json = await resp.json() as { symbols?: any[] };
        const info = (json?.symbols ?? []).find((s) => String(s?.symbol).toUpperCase() === cleanSym);
        if (!info) throw new Error(`Symbol ${cleanSym} not found on Binance USD-M Futures`);

        const lotFilter = (info.filters ?? []).find((f: any) => f.filterType === "LOT_SIZE") ?? {};
        const priceFilter = (info.filters ?? []).find((f: any) => f.filterType === "PRICE_FILTER") ?? {};
        const minNotionalFilter = (info.filters ?? []).find((f: any) => f.filterType === "MIN_NOTIONAL") ?? {};

        return {
            exchange: "BINANCE",
            symbol: cleanSym,
            qtyStep: Number(lotFilter.stepSize ?? "0.001") || 0.001,
            minQty: Number(lotFilter.minQty ?? "0.001") || 0.001,
            maxQty: Number(lotFilter.maxQty ?? "1000000") || 1_000_000,
            tickSize: Number(priceFilter.tickSize ?? "0.01") || 0.01,
            minNotionalUsd: Number(minNotionalFilter.notional ?? "5") || 5
        };
    }

    async fetchOpenPositions(): Promise<ExchangePosition[]> {
        const mode = await this.getPositionMode();
        const [riskRows, openOrders, algoOrders] = await Promise.all([
            this.signedRequest<any[]>("GET", "/fapi/v2/positionRisk"),
            this.signedRequest<any[]>("GET", "/fapi/v1/openOrders").catch(() => []),
            this.signedRequest<any[]>("GET", "/fapi/v1/openAlgoOrders").catch(() => [])
        ]);
        const normalizedOrders = [
            ...(Array.isArray(openOrders) ? openOrders : []),
            ...(Array.isArray(algoOrders) ? algoOrders : (Array.isArray((algoOrders as any)?.orders) ? (algoOrders as any).orders : []))
        ];
        return parseBinancePositionRiskRows(
            Array.isArray(riskRows) ? riskRows : [],
            this.creds.environment,
            mode === "HEDGE",
            normalizedOrders
        );
    }

    async getOrderStatus(symbol: string, clientOrderId: string): Promise<VerifiedOrderResult> {
        const cleanSym = symbol.trim().toUpperCase();
        try {
            const ord = await this.signedRequest<any>("GET", "/fapi/v1/order", {
                symbol: cleanSym,
                origClientOrderId: clientOrderId
            });
            const executedQty = Number(ord?.executedQty ?? 0) || 0;
            const avgPrice = Number(ord?.avgPrice ?? 0);
            return {
                success: mapBinanceOrderStatus(ord?.status) === "FILLED" || mapBinanceOrderStatus(ord?.status) === "PARTIALLY_FILLED",
                exchange: "BINANCE",
                environment: this.creds.environment,
                orderId: ord?.orderId ? String(ord.orderId) : null,
                clientOrderId,
                status: mapBinanceOrderStatus(ord?.status),
                requestedQty: Number(ord?.origQty ?? 0) || 0,
                filledQty: executedQty,
                avgFillPrice: Number.isFinite(avgPrice) && avgPrice > 0 ? avgPrice : null,
                feeUsd: null,
                realizedPnlUsd: null,
                error: null,
                rawCode: null,
                verifiedAtMs: Date.now()
            };
        } catch (err: unknown) {
            return {
                success: false,
                exchange: "BINANCE",
                environment: this.creds.environment,
                orderId: null,
                clientOrderId,
                status: "UNKNOWN",
                requestedQty: 0,
                filledQty: 0,
                avgFillPrice: null,
                feeUsd: null,
                realizedPnlUsd: null,
                error: err instanceof Error ? err.message : String(err),
                rawCode: null,
                verifiedAtMs: Date.now()
            };
        }
    }

    async executeReduceOnlyClose(req: ReduceOnlyCloseRequest): Promise<VerifiedOrderResult> {
        const check = validateReduceOnlyCloseSafety(req);
        const clientOrderId = buildIdempotentOrderId("FPB", req.idempotencyKey);
        if (!check.valid) {
            return {
                success: false,
                exchange: "BINANCE",
                environment: this.creds.environment,
                orderId: null,
                clientOrderId,
                status: "REJECTED",
                requestedQty: req.quantity,
                filledQty: 0,
                avgFillPrice: null,
                feeUsd: null,
                realizedPnlUsd: null,
                error: check.error,
                rawCode: "SAFETY_REJECT",
                verifiedAtMs: Date.now()
            };
        }

        const params: Record<string, string | number | boolean | undefined> = {
            symbol: req.symbol.trim().toUpperCase(),
            side: check.closingSide,
            type: req.orderType,
            quantity: formatExactDecimal(check.adjustedQty, req.rules.qtyStep),
            newClientOrderId: clientOrderId,
            newOrderRespType: "RESULT"
        };

        // Binance forbids `reduceOnly` in Hedge mode; Hedge mode guarantees reduction by matching `positionSide` with opposite `side`.
        if (req.positionMode === "HEDGE") {
            params.positionSide = req.positionSide;
        } else {
            params.reduceOnly = "true";
        }

        if (req.orderType === "LIMIT" && req.limitPrice) {
            const rounded = roundPriceToTick(req.limitPrice, req.rules.tickSize, req.positionSide === "LONG" ? "CEIL" : "FLOOR");
            params.price = formatExactDecimal(rounded, req.rules.tickSize);
            params.timeInForce = "GTC";
        }

        try {
            const created = await this.signedRequest<any>("POST", "/fapi/v1/order", params, 1);
            const verified = await this.getOrderStatus(req.symbol, clientOrderId);
            if (verified.status !== "UNKNOWN") {
                return verified;
            }
            return {
                success: mapBinanceOrderStatus(created?.status) === "FILLED" || mapBinanceOrderStatus(created?.status) === "PARTIALLY_FILLED",
                exchange: "BINANCE",
                environment: this.creds.environment,
                orderId: created?.orderId ? String(created.orderId) : null,
                clientOrderId,
                status: mapBinanceOrderStatus(created?.status),
                requestedQty: check.adjustedQty,
                filledQty: Number(created?.executedQty ?? 0) || 0,
                avgFillPrice: Number(created?.avgPrice ?? 0) > 0 ? Number(created.avgPrice) : null,
                feeUsd: null,
                realizedPnlUsd: null,
                error: null,
                rawCode: null,
                verifiedAtMs: Date.now()
            };
        } catch (err: unknown) {
            // Re-verify in case the order landed despite a timeout
            const checkExisting = await this.getOrderStatus(req.symbol, clientOrderId);
            if (checkExisting.orderId !== null) {
                return checkExisting;
            }
            return {
                success: false,
                exchange: "BINANCE",
                environment: this.creds.environment,
                orderId: null,
                clientOrderId,
                status: "REJECTED",
                requestedQty: check.adjustedQty,
                filledQty: 0,
                avgFillPrice: null,
                feeUsd: null,
                realizedPnlUsd: null,
                error: err instanceof Error ? err.message : String(err),
                rawCode: null,
                verifiedAtMs: Date.now()
            };
        }
    }

    /**
     * Replaces protective Stop-Loss monotonically:
     * Places the NEW tighter STOP_MARKET order FIRST, verifies it succeeded,
     * and ONLY THEN cancels older STOP_MARKET orders for the same symbol/side so the position
     * is never left unprotected on failure.
     */
    async updateStopLoss(req: StopLossUpdateRequest): Promise<StopLossUpdateResult> {
        const cleanSym = req.symbol.trim().toUpperCase();
        const roundedSl = roundPriceToTick(
            req.newStopLoss,
            req.rules.tickSize,
            req.positionSide === "LONG" ? "FLOOR" : "CEIL"
        );
        const mono = validateMonotonicStopLoss({
            side: req.positionSide,
            newStopLoss: roundedSl,
            currentStopLoss: req.currentStopLoss,
            tickSize: req.rules.tickSize
        });
        if (!mono.valid) {
            return {
                success: false,
                exchange: "BINANCE",
                environment: this.creds.environment,
                symbol: cleanSym,
                positionSide: req.positionSide,
                appliedStopLoss: null,
                orderId: null,
                error: mono.error,
                rawCode: "MONOTONIC_BLOCK",
                verifiedAtMs: Date.now()
            };
        }

        const closingSide: "BUY" | "SELL" = req.positionSide === "LONG" ? "SELL" : "BUY";
        const clientOrderId = buildIdempotentOrderId("FPBSL", req.idempotencyKey);

        try {
            const existingOrders = await this.signedRequest<any[]>("GET", "/fapi/v1/openOrders", { symbol: cleanSym }).catch(() => []);
            const oldSlIds = (Array.isArray(existingOrders) ? existingOrders : [])
                .filter((o) => {
                    const type = String(o?.type ?? "").toUpperCase();
                    const pSide = String(o?.positionSide ?? "BOTH").toUpperCase();
                    const matchesSide = req.positionMode === "HEDGE" ? pSide === req.positionSide : pSide === "BOTH";
                    return matchesSide && (type === "STOP_MARKET" || type === "STOP") && Boolean(o?.orderId);
                })
                .map((o) => String(o.orderId));

            const hasClosePositionSl = (Array.isArray(existingOrders) ? existingOrders : []).some((o) => {
                const type = String(o?.type ?? "").toUpperCase();
                const pSide = String(o?.positionSide ?? "BOTH").toUpperCase();
                const matchesSide = req.positionMode === "HEDGE" ? pSide === req.positionSide : pSide === "BOTH";
                const isClosePos = o?.closePosition === true || String(o?.closePosition ?? "").toLowerCase() === "true";
                return matchesSide && (type === "STOP_MARKET" || type === "STOP") && isClosePos;
            });

            // Binance returns HTTP 400 -4130 if a second closePosition=true STOP_MARKET order is placed while one is open.
            // Use quantity-based reduceOnly (or Hedge positionSide) whenever confirmed remaining qty satisfies minQty.
            const safeQty = req.confirmedRemainingQty && req.confirmedRemainingQty > 0
                ? floorQtyToStep(req.confirmedRemainingQty, req.rules.qtyStep)
                : 0;
            const useQuantityMode = safeQty >= req.rules.minQty;
            void hasClosePositionSl;

            const createParams: Record<string, string | number | boolean> = {
                symbol: cleanSym,
                side: closingSide,
                type: "STOP_MARKET",
                stopPrice: formatExactDecimal(roundedSl, req.rules.tickSize),
                workingType: "MARK_PRICE",
                newClientOrderId: clientOrderId
            };
            if (useQuantityMode) {
                createParams.quantity = formatExactDecimal(safeQty, req.rules.qtyStep);
                if (req.positionMode === "HEDGE") {
                    createParams.positionSide = req.positionSide;
                } else {
                    createParams.reduceOnly = "true";
                }
            } else {
                createParams.closePosition = "true";
                if (req.positionMode === "HEDGE") {
                    createParams.positionSide = req.positionSide;
                }
            }

            const placed = await this.signedRequest<any>("POST", "/fapi/v1/order", createParams, 1);
            const newOrderId = placed?.orderId ? String(placed.orderId) : null;

            if (!newOrderId) {
                throw new Error("Binance did not return an orderId for new STOP_MARKET order");
            }

            // Cancel older SL orders strictly AFTER the new tighter SL is live
            for (const oldId of oldSlIds) {
                if (oldId === newOrderId) continue;
                await this.signedRequest("DELETE", "/fapi/v1/order", {
                    symbol: cleanSym,
                    orderId: oldId
                }).catch(() => null);
            }

            return {
                success: true,
                exchange: "BINANCE",
                environment: this.creds.environment,
                symbol: cleanSym,
                positionSide: req.positionSide,
                appliedStopLoss: roundedSl,
                orderId: newOrderId,
                error: null,
                rawCode: null,
                verifiedAtMs: Date.now()
            };
        } catch (err: unknown) {
            return {
                success: false,
                exchange: "BINANCE",
                environment: this.creds.environment,
                symbol: cleanSym,
                positionSide: req.positionSide,
                appliedStopLoss: null,
                orderId: null,
                error: err instanceof Error ? err.message : String(err),
                rawCode: err instanceof Error && err.message.includes("-4130") ? "-4130" : null,
                verifiedAtMs: Date.now()
            };
        }
    }

    /**
     * Replaces Take-Profit dynamically without hitting Binance -4130:
     * Places the NEW quantity-based reduceOnly TAKE_PROFIT_MARKET order FIRST, verifies orderId,
     * and ONLY THEN cancels older TAKE_PROFIT_MARKET orders for the same symbol/side.
     */
    async updateTakeProfit(req: TakeProfitUpdateRequest): Promise<TakeProfitUpdateResult> {
        const cleanSym = req.symbol.trim().toUpperCase();
        const roundedTp = roundPriceToTick(
            req.newTakeProfit,
            req.rules.tickSize,
            req.positionSide === "LONG" ? "FLOOR" : "CEIL"
        );
        if (!Number.isFinite(roundedTp) || roundedTp <= 0) {
            return {
                success: false,
                exchange: "BINANCE",
                environment: this.creds.environment,
                symbol: cleanSym,
                positionSide: req.positionSide,
                appliedTakeProfit: null,
                orderId: null,
                error: "Take-profit price must be finite and positive",
                rawCode: "TP_INVALID",
                verifiedAtMs: Date.now()
            };
        }

        const closingSide: "BUY" | "SELL" = req.positionSide === "LONG" ? "SELL" : "BUY";
        const clientOrderId = buildIdempotentOrderId("FPBTP", req.idempotencyKey);

        try {
            const existingOrders = await this.signedRequest<any[]>("GET", "/fapi/v1/openOrders", { symbol: cleanSym }).catch(() => []);
            const oldTpIds = (Array.isArray(existingOrders) ? existingOrders : [])
                .filter((o) => {
                    const type = String(o?.type ?? "").toUpperCase();
                    const pSide = String(o?.positionSide ?? "BOTH").toUpperCase();
                    const matchesSide = req.positionMode === "HEDGE" ? pSide === req.positionSide : pSide === "BOTH";
                    return matchesSide && (type === "TAKE_PROFIT_MARKET" || type === "TAKE_PROFIT") && Boolean(o?.orderId);
                })
                .map((o) => String(o.orderId));

            const safeQty = req.confirmedRemainingQty && req.confirmedRemainingQty > 0
                ? floorQtyToStep(req.confirmedRemainingQty, req.rules.qtyStep)
                : 0;
            const useQuantityMode = safeQty >= req.rules.minQty;

            const createParams: Record<string, string | number | boolean> = {
                symbol: cleanSym,
                side: closingSide,
                type: "TAKE_PROFIT_MARKET",
                stopPrice: formatExactDecimal(roundedTp, req.rules.tickSize),
                workingType: "MARK_PRICE",
                newClientOrderId: clientOrderId
            };
            if (useQuantityMode) {
                createParams.quantity = formatExactDecimal(safeQty, req.rules.qtyStep);
                if (req.positionMode === "HEDGE") {
                    createParams.positionSide = req.positionSide;
                } else {
                    createParams.reduceOnly = "true";
                }
            } else {
                createParams.closePosition = "true";
                if (req.positionMode === "HEDGE") {
                    createParams.positionSide = req.positionSide;
                }
            }

            const placed = await this.signedRequest<any>("POST", "/fapi/v1/order", createParams, 1);
            const newOrderId = placed?.orderId ? String(placed.orderId) : null;
            if (!newOrderId) {
                throw new Error("Binance did not return an orderId for new TAKE_PROFIT_MARKET order");
            }

            for (const oldId of oldTpIds) {
                if (oldId === newOrderId) continue;
                await this.signedRequest("DELETE", "/fapi/v1/order", {
                    symbol: cleanSym,
                    orderId: oldId
                }).catch(() => null);
            }

            return {
                success: true,
                exchange: "BINANCE",
                environment: this.creds.environment,
                symbol: cleanSym,
                positionSide: req.positionSide,
                appliedTakeProfit: roundedTp,
                orderId: newOrderId,
                error: null,
                rawCode: null,
                verifiedAtMs: Date.now()
            };
        } catch (err: unknown) {
            return {
                success: false,
                exchange: "BINANCE",
                environment: this.creds.environment,
                symbol: cleanSym,
                positionSide: req.positionSide,
                appliedTakeProfit: null,
                orderId: null,
                error: err instanceof Error ? err.message : String(err),
                rawCode: err instanceof Error && err.message.includes("-4130") ? "-4130" : null,
                verifiedAtMs: Date.now()
            };
        }
    }

    /**
     * Cancels obsolete conditional SL/TP orders strictly for a closed symbol/side.
     */
    async cancelObsoletePositionOrders(
        symbol: string,
        positionSide: PositionSide,
        positionMode: PositionMode
    ): Promise<CancelOrdersResult> {
        const cleanSym = symbol.trim().toUpperCase();
        try {
            const existingOrders = await this.signedRequest<any[]>("GET", "/fapi/v1/openOrders", { symbol: cleanSym }).catch(() => []);
            const obsoleteIds = (Array.isArray(existingOrders) ? existingOrders : [])
                .filter((o) => {
                    const type = String(o?.type ?? "").toUpperCase();
                    const pSide = String(o?.positionSide ?? "BOTH").toUpperCase();
                    const matchesSide = positionMode === "HEDGE" ? pSide === positionSide : pSide === "BOTH";
                    const isProtective = type === "STOP_MARKET" || type === "STOP" || type === "TAKE_PROFIT_MARKET" || type === "TAKE_PROFIT" || o?.reduceOnly === true || o?.closePosition === true;
                    return matchesSide && isProtective && Boolean(o?.orderId);
                })
                .map((o) => String(o.orderId));

            let canceledCount = 0;
            for (const oid of obsoleteIds) {
                const res = await this.signedRequest("DELETE", "/fapi/v1/order", {
                    symbol: cleanSym,
                    orderId: oid
                }).catch(() => null);
                if (res !== null) canceledCount++;
            }
            return {
                success: true,
                exchange: "BINANCE",
                environment: this.creds.environment,
                symbol: cleanSym,
                canceledCount,
                error: null
            };
        } catch (err: unknown) {
            return {
                success: false,
                exchange: "BINANCE",
                environment: this.creds.environment,
                symbol: cleanSym,
                canceledCount: 0,
                error: err instanceof Error ? err.message : String(err)
            };
        }
    }
}
