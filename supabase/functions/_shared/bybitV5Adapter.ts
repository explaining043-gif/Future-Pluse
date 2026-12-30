/**
 * Production Signed Bybit V5 Linear Perpetual Adapter (Live & Testnet).
 *
 * Security & Safety Guarantees:
 * - Real HMAC-SHA256 signing: `timestamp + apiKey + recvWindow + queryOrJsonBody`.
 * - Required headers: `X-BAPI-API-KEY`, `X-BAPI-SIGN`, `X-BAPI-TIMESTAMP`, `X-BAPI-RECV-WINDOW`, `X-BAPI-SIGN-TYPE: 2`.
 * - Authenticated position discovery (never uses public market-data clients).
 * - One-Way (`positionIdx=0`) and Hedge (`positionIdx=1` LONG / `2` SHORT) mode support.
 * - Strict reduce-only validation against confirmed remaining position size.
 * - Never opens new positions, never increases position size, never reverses a position.
 * - Idempotent `orderLinkId` and post-submit order verification (`/v5/order/realtime` + `/v5/order/history`).
 * - Monotonic `/v5/position/trading-stop` updates with `slTriggerBy: "MarkPrice"`.
 */

import {
    buildIdempotentOrderId,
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

export const BYBIT_V5_ENDPOINTS: Record<ExchangeEnvironment, string> = {
    DEMO: "https://api-demo.bybit.com",
    LIVE: "https://api.bybit.com",
    TESTNET: "https://api-testnet.bybit.com"
};

export function getBybitV5BaseUrl(env: ExchangeEnvironment): string {
    return BYBIT_V5_ENDPOINTS[env];
}

export async function signBybitV5Request(params: {
    timestamp: string;
    apiKey: string;
    recvWindow: string;
    payload: string; // queryString for GET, JSON body string for POST
    apiSecret: string;
}): Promise<{ prehash: string; signature: string; headers: Record<string, string> }> {
    const prehash = `${params.timestamp}${params.apiKey.trim()}${params.recvWindow}${params.payload}`;
    const signature = await hmacSha256Hex(params.apiSecret, prehash);
    return {
        prehash,
        signature,
        headers: {
            "X-BAPI-API-KEY": params.apiKey.trim(),
            "X-BAPI-SIGN": signature,
            "X-BAPI-TIMESTAMP": params.timestamp,
            "X-BAPI-RECV-WINDOW": params.recvWindow,
            "X-BAPI-SIGN-TYPE": "2",
            "Content-Type": "application/json"
        }
    };
}

function mapBybitOrderStatus(raw: string): VerifiedOrderResult["status"] {
    switch (String(raw ?? "").toLowerCase()) {
        case "filled": return "FILLED";
        case "partiallyfilled":
        case "partiallyfilledcanceled": return "PARTIALLY_FILLED";
        case "new":
        case "created":
        case "untriggered": return "NEW";
        case "cancelled":
        case "canceled":
        case "deactivated": return "CANCELLED";
        case "rejected": return "REJECTED";
        default: return "UNKNOWN";
    }
}

export function parseBybitPositionRows(
    rows: any[],
    environment: ExchangeEnvironment
): ExchangePosition[] {
    const out: ExchangePosition[] = [];
    for (const row of rows) {
        const size = Number(row?.size ?? 0);
        if (!Number.isFinite(size) || size <= 0) continue;
        const symbol = String(row?.symbol ?? "").trim().toUpperCase();
        if (!symbol) continue;

        const sideRaw = String(row?.side ?? "").toLowerCase();
        if (sideRaw !== "buy" && sideRaw !== "sell") continue;
        const side: PositionSide = sideRaw === "buy" ? "LONG" : "SHORT";
        const positionIdx = Number(row?.positionIdx ?? 0);
        const positionMode: PositionMode = positionIdx === 1 || positionIdx === 2 ? "HEDGE" : "ONE_WAY";

        const slRaw = Number(row?.stopLoss ?? 0);
        const tpRaw = Number(row?.takeProfit ?? 0);
        const liqRaw = Number(row?.liqPrice ?? 0);

        const createdRaw = Number(row?.createdTime ?? 0);
        const modeRaw = String(row?.tpslMode ?? "").toUpperCase();
        const tpslMode: "FULL" | "PARTIAL" | null = modeRaw === "FULL" ? "FULL" : (modeRaw === "PARTIAL" ? "PARTIAL" : null);

        out.push({
            exchange: "BYBIT",
            environment,
            symbol,
            side,
            positionIdx: Number.isFinite(positionIdx) ? positionIdx : 0,
            positionMode,
            quantity: size,
            entryPrice: Number(row?.avgPrice ?? row?.entryPrice ?? 0) || 0,
            markPrice: Number(row?.markPrice ?? row?.avgPrice ?? 0) || 0,
            leverage: Math.max(1, Number(row?.leverage ?? 1) || 1),
            unrealizedPnlUsd: Number(row?.unrealisedPnl ?? 0) || 0,
            liquidationPrice: Number.isFinite(liqRaw) && liqRaw > 0 ? liqRaw : null,
            stopLoss: Number.isFinite(slRaw) && slRaw > 0 ? slRaw : null,
            takeProfit: Number.isFinite(tpRaw) && tpRaw > 0 ? tpRaw : null,
            exchangeUpdatedAtMs: Number(row?.updatedTime ?? Date.now()) || Date.now(),
            createdTimeMs: Number.isFinite(createdRaw) && createdRaw > 0 ? createdRaw : undefined,
            slOrderMode: slRaw > 0 ? tpslMode : null,
            tpOrderMode: tpRaw > 0 ? tpslMode : null
        });
    }
    return out;
}

export class BybitV5Adapter {
    private readonly creds: ExchangeCredentials;
    private readonly fetchFn: typeof fetch;
    private readonly baseUrl: string;
    private timeOffsetMs = 0;

    constructor(creds: ExchangeCredentials, fetchFn: typeof fetch = fetch) {
        if (creds.exchange !== "BYBIT") {
            throw new Error("BybitV5Adapter requires BYBIT credentials");
        }
        this.creds = creds;
        this.fetchFn = fetchFn;
        this.baseUrl = getBybitV5BaseUrl(creds.environment);
    }

    private async signedRequest<T>(
        method: "GET" | "POST",
        path: string,
        queryOrBody: Record<string, unknown> = {},
        maxRetries = 2
    ): Promise<{ retCode: number; retMsg: string; result: T }> {
        const recvWindow = String(Math.min(Math.max(2000, this.creds.recvWindowMs ?? 5000), 20_000));
        let lastErr: Error | null = null;

        for (let attempt = 0; attempt <= maxRetries; attempt++) {
            const timestamp = String(Date.now() + this.timeOffsetMs);
            let payload = "";
            let url = `${this.baseUrl}${path}`;
            let bodyStr: string | undefined = undefined;

            if (method === "GET") {
                const qs = new URLSearchParams();
                for (const [k, v] of Object.entries(queryOrBody)) {
                    if (v !== undefined && v !== null && v !== "") {
                        qs.append(k, String(v));
                    }
                }
                payload = qs.toString();
                if (payload) url = `${url}?${payload}`;
            } else {
                bodyStr = JSON.stringify(queryOrBody);
                payload = bodyStr;
            }

            const { headers } = await signBybitV5Request({
                timestamp,
                apiKey: this.creds.apiKey,
                recvWindow,
                payload,
                apiSecret: this.creds.apiSecret
            });

            const resp = await this.fetchFn(url, {
                method,
                headers,
                body: bodyStr,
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
                throw lastErr ?? new Error(`Bybit network error on ${path}`);
            }

            if (resp.status === 429 || resp.status >= 500) {
                const text = await resp.text().catch(() => "");
                lastErr = new Error(`Bybit HTTP ${resp.status} ${path}: ${text.slice(0, 180)}`);
                if (attempt < maxRetries) {
                    await new Promise((r) => setTimeout(r, 600 * Math.pow(2, attempt)));
                    continue;
                }
                throw lastErr;
            }

            const json = await resp.json().catch(() => null) as { retCode?: number; retMsg?: string; result?: T } | null;
            if (!json || typeof json.retCode !== "number") {
                throw new Error(`Bybit malformed response HTTP ${resp.status} on ${path}`);
            }
            if (json.retCode !== 0) {
                if (json.retCode === 10002 && attempt < maxRetries) {
                    await this.syncServerTime().catch(() => 0);
                    continue;
                }
                throw new Error(`Bybit API error (${json.retCode}) on ${path}: ${String(json.retMsg ?? "").slice(0, 180)}`);
            }
            return {
                retCode: json.retCode,
                retMsg: String(json.retMsg ?? "OK"),
                result: json.result as T
            };
        }
        throw lastErr ?? new Error(`Bybit request failed on ${path}`);
    }

    async syncServerTime(): Promise<number> {
        const resp = await this.fetchFn(`${this.baseUrl}/v5/market/time`, {
            signal: AbortSignal.timeout(8_000)
        });
        if (!resp.ok) throw new Error(`Bybit time sync HTTP ${resp.status}`);
        const json = await resp.json() as { time?: number; result?: { timeNano?: string } };
        const serverMs = Number(json?.time ?? 0) || Math.floor(Number(json?.result?.timeNano ?? 0) / 1e6);
        if (Number.isFinite(serverMs) && serverMs > 0) {
            this.timeOffsetMs = serverMs - Date.now();
        }
        return this.timeOffsetMs;
    }

    async checkPermissionsAndConnectivity(): Promise<ExchangePermissionCheckResult> {
        try {
            const offset = await this.syncServerTime();
            let canTradeFutures = false;
            let withdrawalsEnabled: boolean | null = null;
            try {
                const keyInfo = await this.signedRequest<{
                    readOnly?: number;
                    permissions?: {
                        ContractTrade?: string[];
                        Wallet?: string[];
                    };
                }>("GET", "/v5/user/query-api", {}, 1);
                const r = keyInfo.result ?? {};
                const contractPerms = Array.isArray(r.permissions?.ContractTrade) ? r.permissions!.ContractTrade! : [];
                const walletPerms = Array.isArray(r.permissions?.Wallet) ? r.permissions!.Wallet! : [];
                const isReadOnly = r.readOnly === 1;
                canTradeFutures = !isReadOnly && (contractPerms.includes("Order") || contractPerms.includes("Position") || contractPerms.length > 0);
                withdrawalsEnabled = walletPerms.some((p) => p.toLowerCase().includes("withdraw"));
            } catch {
                // If /v5/user/query-api is unsupported in mock/demo or blocked, do NOT falsely claim trade permission
                canTradeFutures = false;
                withdrawalsEnabled = null;
            }
            const positions = await this.fetchOpenPositions();
            const hasHedge = positions.some((p) => p.positionMode === "HEDGE");
            return {
                connected: true,
                exchange: "BYBIT",
                environment: this.creds.environment,
                canReadPositions: true,
                canTradeFutures,
                withdrawalsEnabled,
                positionMode: positions.length > 0 ? (hasHedge ? "HEDGE" : "ONE_WAY") : null,
                serverTimeOffsetMs: offset,
                error: null
            };
        } catch (err: unknown) {
            return {
                connected: false,
                exchange: "BYBIT",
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
        // Strict environment isolation: never silently mix mainnet instrument specs into DEMO/TESTNET.
        const candidateBases = [this.baseUrl];

        let info: any = null;
        let lastErr: string | null = null;
        for (const base of candidateBases) {
            try {
                const url = `${base}/v5/market/instruments-info?category=linear&symbol=${encodeURIComponent(cleanSym)}`;
                const resp = await this.fetchFn(url, { signal: AbortSignal.timeout(10_000) });
                if (!resp.ok) {
                    lastErr = `Bybit instruments-info HTTP ${resp.status}`;
                    continue;
                }
                const json = await resp.json() as { retCode?: number; result?: { list?: any[] } };
                const candidate = json?.result?.list?.[0];
                if (candidate) {
                    info = candidate;
                    break;
                }
            } catch (err: unknown) {
                lastErr = err instanceof Error ? err.message : String(err);
            }
        }
        if (!info) throw new Error(lastErr ?? `Symbol ${cleanSym} not found on Bybit V5 Linear`);

        const lot = info.lotSizeFilter ?? {};
        const price = info.priceFilter ?? {};
        return {
            exchange: "BYBIT",
            symbol: cleanSym,
            qtyStep: Number(lot.qtyStep ?? "0.001") || 0.001,
            minQty: Number(lot.minOrderQty ?? "0.001") || 0.001,
            maxQty: Number(lot.maxOrderQty ?? "1000000") || 1_000_000,
            tickSize: Number(price.tickSize ?? "0.01") || 0.01,
            minNotionalUsd: Number(lot.minNotionalValue ?? "5") || 5
        };
    }

    async fetchOpenPositions(): Promise<ExchangePosition[]> {
        const fetchSettleCoin = async (settleCoin: "USDT" | "USDC"): Promise<any[]> => {
            const collected: any[] = [];
            let cursor = "";
            for (let page = 0; page < 5; page++) {
                const params: Record<string, string | number> = {
                    category: "linear",
                    settleCoin,
                    limit: 200
                };
                if (cursor) params.cursor = cursor;
                const res = await this.signedRequest<{ list?: any[]; nextPageCursor?: string }>(
                    "GET",
                    "/v5/position/list",
                    params
                );
                const rows = Array.isArray(res.result?.list) ? res.result.list : [];
                collected.push(...rows);
                const next = typeof res.result?.nextPageCursor === "string" ? res.result.nextPageCursor.trim() : "";
                if (!next || next === cursor) break;
                cursor = next;
            }
            return collected;
        };

        const usdtRows = await fetchSettleCoin("USDT");
        const usdcRows = await fetchSettleCoin("USDC").catch(() => []);
        const positions = parseBybitPositionRows([...usdtRows, ...usdcRows], this.creds.environment);

        // Best-effort check for Partial TP/SL StopOrders when position-level SL/TP is empty
        const missingSlOrTp = positions.filter((p) => p.stopLoss === null || p.takeProfit === null);
        if (missingSlOrTp.length > 0) {
            try {
                const stopRes = await this.signedRequest<{ list?: any[] }>("GET", "/v5/order/realtime", {
                    category: "linear",
                    orderFilter: "StopOrder",
                    limit: 50
                }, 1);
                const stopOrders = Array.isArray(stopRes.result?.list) ? stopRes.result.list : [];
                for (const pos of positions) {
                    const matched = stopOrders.filter((o) =>
                        String(o?.symbol ?? "").toUpperCase() === pos.symbol &&
                        Number(o?.positionIdx ?? 0) === pos.positionIdx &&
                        (o?.reduceOnly === true || o?.closeOnTrigger === true || String(o?.stopOrderType ?? "").toLowerCase().includes("stop") || String(o?.stopOrderType ?? "").toLowerCase().includes("takeprofit"))
                    );
                    for (const ord of matched) {
                        const type = String(ord?.stopOrderType ?? "").toLowerCase();
                        const trigger = Number(ord?.triggerPrice ?? 0);
                        if (!Number.isFinite(trigger) || trigger <= 0) continue;
                        if (pos.stopLoss === null && (type.includes("stoploss") || type.includes("partialstoploss"))) {
                            pos.stopLoss = trigger;
                            pos.slOrderMode = type.includes("partial") ? "PARTIAL" : "FULL";
                        }
                        if (pos.takeProfit === null && (type.includes("takeprofit") || type.includes("partialtakeprofit"))) {
                            pos.takeProfit = trigger;
                            pos.tpOrderMode = type.includes("partial") ? "PARTIAL" : "FULL";
                        }
                    }
                }
            } catch {
                // Keep position-list values if realtime StopOrder lookup fails
            }
        }
        return positions;
    }

    /**
     * Best-effort lookup of recent closed-pnl records to confirm STOP_LOSS_HIT accurately.
     */
    async fetchClosedPnlReasons(lookbackMs = 24 * 60 * 60 * 1000): Promise<Map<string, "STOP_LOSS_HIT" | "CLOSED">> {
        const reasons = new Map<string, "STOP_LOSS_HIT" | "CLOSED">();
        try {
            const startTime = Math.max(0, Date.now() - lookbackMs);
            const res = await this.signedRequest<{ list?: any[] }>("GET", "/v5/position/closed-pnl", {
                category: "linear",
                startTime,
                limit: 50
            }, 1);
            const list = Array.isArray(res.result?.list) ? res.result.list : [];
            for (const row of list) {
                const symbol = String(row?.symbol ?? "").trim().toUpperCase();
                if (!symbol) continue;
                const execType = String(row?.execType ?? "").toLowerCase();
                const closedPnl = Number(row?.closedPnl ?? 0);
                // Side in closed-pnl is the closing side: Sell closes LONG, Buy closes SHORT
                const sideRaw = String(row?.side ?? "").toLowerCase();
                const posSide: PositionSide = sideRaw === "sell" ? "LONG" : "SHORT";
                const keyPrefix = `BYBIT:${this.creds.environment}:${symbol}:${posSide}:`;
                const isSl = execType.includes("stop") && closedPnl <= 0;
                // Record for One-Way (0) and Hedge (1/2) keys conservatively
                reasons.set(`${keyPrefix}0`, isSl ? "STOP_LOSS_HIT" : "CLOSED");
                reasons.set(`${keyPrefix}${posSide === "LONG" ? 1 : 2}`, isSl ? "STOP_LOSS_HIT" : "CLOSED");
            }
        } catch {
            // Non-fatal; tracker falls back to price-based heuristic if endpoint unavailable
        }
        return reasons;
    }

    async getOrderStatus(symbol: string, orderLinkId: string): Promise<VerifiedOrderResult> {
        const cleanSym = symbol.trim().toUpperCase();
        for (const path of ["/v5/order/realtime", "/v5/order/history"]) {
            try {
                const res = await this.signedRequest<{ list?: any[] }>("GET", path, {
                    category: "linear",
                    symbol: cleanSym,
                    orderLinkId
                }, 1);
                const ord = res.result?.list?.[0];
                if (!ord) continue;
                const status = mapBybitOrderStatus(ord.orderStatus);
                const cumExecQty = Number(ord.cumExecQty ?? 0) || 0;
                const avgPrice = Number(ord.avgPrice ?? 0);
                return {
                    success: status === "FILLED" || status === "PARTIALLY_FILLED",
                    exchange: "BYBIT",
                    environment: this.creds.environment,
                    orderId: ord.orderId ? String(ord.orderId) : null,
                    clientOrderId: orderLinkId,
                    status,
                    requestedQty: Number(ord.qty ?? 0) || 0,
                    filledQty: cumExecQty,
                    avgFillPrice: Number.isFinite(avgPrice) && avgPrice > 0 ? avgPrice : null,
                    feeUsd: ord.cumExecFee !== undefined ? Number(ord.cumExecFee) : null,
                    realizedPnlUsd: null,
                    error: null,
                    rawCode: "0",
                    verifiedAtMs: Date.now()
                };
            } catch {
                // Fall through to history lookup
            }
        }
        return {
            success: false,
            exchange: "BYBIT",
            environment: this.creds.environment,
            orderId: null,
            clientOrderId: orderLinkId,
            status: "UNKNOWN",
            requestedQty: 0,
            filledQty: 0,
            avgFillPrice: null,
            feeUsd: null,
            realizedPnlUsd: null,
            error: "Order not yet visible in Bybit realtime or history",
            rawCode: null,
            verifiedAtMs: Date.now()
        };
    }

    async executeReduceOnlyClose(req: ReduceOnlyCloseRequest): Promise<VerifiedOrderResult> {
        const check = validateReduceOnlyCloseSafety(req);
        const orderLinkId = buildIdempotentOrderId("FPY", req.idempotencyKey);
        if (!check.valid) {
            return {
                success: false,
                exchange: "BYBIT",
                environment: this.creds.environment,
                orderId: null,
                clientOrderId: orderLinkId,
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

        const expectedIdx = req.positionMode === "HEDGE"
            ? (req.positionSide === "LONG" ? 1 : 2)
            : 0;
        const positionIdx = req.positionIdx === expectedIdx ? req.positionIdx : expectedIdx;

        const body: Record<string, unknown> = {
            category: "linear",
            symbol: req.symbol.trim().toUpperCase(),
            side: check.closingSide === "BUY" ? "Buy" : "Sell",
            orderType: req.orderType === "MARKET" ? "Market" : "Limit",
            qty: formatExactDecimal(check.adjustedQty, req.rules.qtyStep),
            positionIdx,
            reduceOnly: true,
            closeOnTrigger: false,
            orderLinkId
        };

        if (req.orderType === "LIMIT" && req.limitPrice) {
            const rounded = roundPriceToTick(req.limitPrice, req.rules.tickSize, req.positionSide === "LONG" ? "CEIL" : "FLOOR");
            body.price = formatExactDecimal(rounded, req.rules.tickSize);
            body.timeInForce = "GTC";
        }

        try {
            const created = await this.signedRequest<{ orderId?: string; orderLinkId?: string }>(
                "POST",
                "/v5/order/create",
                body,
                0 // Never blindly retry POST order creation; verify by orderLinkId instead
            );
            const verified = await this.getOrderStatus(req.symbol, orderLinkId);
            if (verified.status !== "UNKNOWN") {
                return verified;
            }
            return {
                success: Boolean(created.result?.orderId),
                exchange: "BYBIT",
                environment: this.creds.environment,
                orderId: created.result?.orderId ?? null,
                clientOrderId: orderLinkId,
                status: "NEW",
                requestedQty: check.adjustedQty,
                filledQty: 0,
                avgFillPrice: null,
                feeUsd: null,
                realizedPnlUsd: null,
                error: null,
                rawCode: "0",
                verifiedAtMs: Date.now()
            };
        } catch (err: unknown) {
            const checkExisting = await this.getOrderStatus(req.symbol, orderLinkId);
            if (checkExisting.orderId !== null) {
                return checkExisting;
            }
            return {
                success: false,
                exchange: "BYBIT",
                environment: this.creds.environment,
                orderId: null,
                clientOrderId: orderLinkId,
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
                exchange: "BYBIT",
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

        const positionIdx = req.positionMode === "HEDGE"
            ? (req.positionSide === "LONG" ? 1 : 2)
            : 0;

        const tickTol = Math.max(req.rules.tickSize * 1.5, roundedSl * 1e-6);
        try {
            await this.signedRequest("POST", "/v5/position/trading-stop", {
                category: "linear",
                symbol: cleanSym,
                tpslMode: "Full",
                positionIdx,
                stopLoss: formatExactDecimal(roundedSl, req.rules.tickSize),
                slTriggerBy: "MarkPrice"
            }, 1);

            // Strictly re-verify applied SL on the live exchange position
            const positions = await this.fetchOpenPositions();
            const matched = positions.find((p) =>
                p.symbol === cleanSym && p.side === req.positionSide && p.positionIdx === positionIdx
            );
            const liveSl = matched?.stopLoss ?? null;
            if (liveSl === null || Math.abs(liveSl - roundedSl) > tickTol) {
                return {
                    success: false,
                    exchange: "BYBIT",
                    environment: this.creds.environment,
                    symbol: cleanSym,
                    positionSide: req.positionSide,
                    appliedStopLoss: null,
                    orderId: null,
                    error: `Bybit SL verification mismatch (expected=${roundedSl}, live=${liveSl ?? "NONE"})`,
                    rawCode: "VERIFY_MISMATCH",
                    verifiedAtMs: Date.now()
                };
            }
            return {
                success: true,
                exchange: "BYBIT",
                environment: this.creds.environment,
                symbol: cleanSym,
                positionSide: req.positionSide,
                appliedStopLoss: liveSl,
                orderId: null,
                error: null,
                rawCode: "0",
                verifiedAtMs: Date.now()
            };
        } catch (err: unknown) {
            const msg = err instanceof Error ? err.message : String(err);
            // Bybit retCode 34040 ("not modified"): succeed idempotently ONLY if live SL already matches target
            if (msg.includes("34040")) {
                const positions = await this.fetchOpenPositions().catch(() => []);
                const matched = positions.find((p) =>
                    p.symbol === cleanSym && p.side === req.positionSide && p.positionIdx === positionIdx
                );
                if (matched?.stopLoss !== null && matched?.stopLoss !== undefined && Math.abs(matched.stopLoss - roundedSl) <= tickTol) {
                    return {
                        success: true,
                        exchange: "BYBIT",
                        environment: this.creds.environment,
                        symbol: cleanSym,
                        positionSide: req.positionSide,
                        appliedStopLoss: matched.stopLoss,
                        orderId: null,
                        error: null,
                        rawCode: "34040",
                        verifiedAtMs: Date.now()
                    };
                }
            }
            return {
                success: false,
                exchange: "BYBIT",
                environment: this.creds.environment,
                symbol: cleanSym,
                positionSide: req.positionSide,
                appliedStopLoss: null,
                orderId: null,
                error: msg,
                rawCode: msg.includes("34040") ? "34040" : null,
                verifiedAtMs: Date.now()
            };
        }
    }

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
                exchange: "BYBIT",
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

        const positionIdx = req.positionMode === "HEDGE"
            ? (req.positionSide === "LONG" ? 1 : 2)
            : 0;
        const tickTol = Math.max(req.rules.tickSize * 1.5, roundedTp * 1e-6);

        try {
            await this.signedRequest("POST", "/v5/position/trading-stop", {
                category: "linear",
                symbol: cleanSym,
                tpslMode: "Full",
                positionIdx,
                takeProfit: formatExactDecimal(roundedTp, req.rules.tickSize),
                tpTriggerBy: "MarkPrice"
            }, 1);

            const positions = await this.fetchOpenPositions();
            const matched = positions.find((p) =>
                p.symbol === cleanSym && p.side === req.positionSide && p.positionIdx === positionIdx
            );
            const liveTp = matched?.takeProfit ?? null;
            if (liveTp === null || Math.abs(liveTp - roundedTp) > tickTol) {
                return {
                    success: false,
                    exchange: "BYBIT",
                    environment: this.creds.environment,
                    symbol: cleanSym,
                    positionSide: req.positionSide,
                    appliedTakeProfit: null,
                    orderId: null,
                    error: `Bybit TP verification mismatch (expected=${roundedTp}, live=${liveTp ?? "NONE"})`,
                    rawCode: "VERIFY_MISMATCH",
                    verifiedAtMs: Date.now()
                };
            }
            return {
                success: true,
                exchange: "BYBIT",
                environment: this.creds.environment,
                symbol: cleanSym,
                positionSide: req.positionSide,
                appliedTakeProfit: liveTp,
                orderId: null,
                error: null,
                rawCode: "0",
                verifiedAtMs: Date.now()
            };
        } catch (err: unknown) {
            const msg = err instanceof Error ? err.message : String(err);
            if (msg.includes("34040")) {
                const positions = await this.fetchOpenPositions().catch(() => []);
                const matched = positions.find((p) =>
                    p.symbol === cleanSym && p.side === req.positionSide && p.positionIdx === positionIdx
                );
                if (matched?.takeProfit !== null && matched?.takeProfit !== undefined && Math.abs(matched.takeProfit - roundedTp) <= tickTol) {
                    return {
                        success: true,
                        exchange: "BYBIT",
                        environment: this.creds.environment,
                        symbol: cleanSym,
                        positionSide: req.positionSide,
                        appliedTakeProfit: matched.takeProfit,
                        orderId: null,
                        error: null,
                        rawCode: "34040",
                        verifiedAtMs: Date.now()
                    };
                }
            }
            return {
                success: false,
                exchange: "BYBIT",
                environment: this.creds.environment,
                symbol: cleanSym,
                positionSide: req.positionSide,
                appliedTakeProfit: null,
                orderId: null,
                error: msg,
                rawCode: msg.includes("34040") ? "34040" : null,
                verifiedAtMs: Date.now()
            };
        }
    }

    /**
     * Cancels obsolete conditional SL/TP orders strictly for the matching symbol AND positionIdx/side.
     * Hedge-mode safe: NEVER calls blanket cancel-all that would delete the surviving opposite leg's SL/TP!
     */
    async cancelObsoletePositionOrders(
        symbol: string,
        positionSide: PositionSide,
        positionIdx: number
    ): Promise<CancelOrdersResult> {
        const cleanSym = symbol.trim().toUpperCase();
        const closingSide = positionSide === "LONG" ? "Sell" : "Buy";
        try {
            const listRes = await this.signedRequest<{ list?: any[] }>("GET", "/v5/order/realtime", {
                category: "linear",
                symbol: cleanSym,
                orderFilter: "StopOrder",
                limit: 50
            }, 1);
            const openStops = Array.isArray(listRes.result?.list) ? listRes.result.list : [];
            const targets = openStops.filter((o) => {
                const ordIdx = o?.positionIdx !== undefined ? Number(o.positionIdx) : null;
                if (ordIdx !== null && Number.isFinite(ordIdx)) {
                    return ordIdx === positionIdx;
                }
                return String(o?.side ?? "").toLowerCase() === closingSide.toLowerCase();
            });
            let canceledCount = 0;
            for (const ord of targets) {
                const orderId = ord?.orderId ? String(ord.orderId) : "";
                if (!orderId) continue;
                try {
                    await this.signedRequest("POST", "/v5/order/cancel", {
                        category: "linear",
                        symbol: cleanSym,
                        orderId,
                        orderFilter: "StopOrder"
                    }, 1);
                    canceledCount++;
                } catch {
                    // Continue canceling remaining matched obsolete orders
                }
            }
            return {
                success: true,
                exchange: "BYBIT",
                environment: this.creds.environment,
                symbol: cleanSym,
                canceledCount,
                error: null
            };
        } catch (err: unknown) {
            return {
                success: false,
                exchange: "BYBIT",
                environment: this.creds.environment,
                symbol: cleanSym,
                canceledCount: 0,
                error: err instanceof Error ? err.message : String(err)
            };
        }
    }
}
