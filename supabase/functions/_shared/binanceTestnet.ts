/**
 * Backward-compatible wrapper delegating to the production signed Binance USD-M Futures adapter.
 *
 * SAFETY NOTE: Automated position management strictly permits REDUCE-ONLY closing orders
 * and protective stop-loss updates against confirmed open positions.
 */

import {
    BINANCE_FUTURES_ENDPOINTS,
    BinanceFuturesAdapter,
    getBinanceFuturesBaseUrl
} from "./binanceFuturesAdapter.ts";
import type { ExchangeEnvironment, PositionSide } from "./exchangeTypes.ts";

export const BINANCE_ENDPOINTS = {
    live: BINANCE_FUTURES_ENDPOINTS.LIVE,
    testnet: BINANCE_FUTURES_ENDPOINTS.TESTNET
};

export function getBinanceBaseUrl(isTestnet: boolean = true): string {
    return getBinanceFuturesBaseUrl(isTestnet ? "TESTNET" : "LIVE");
}

export interface BinanceTestnetOrderResult {
    orderId: number;
    symbol: string;
    status: string;
    clientOrderId: string;
    price: string;
    avgPrice: string;
    origQty: string;
    executedQty: string;
    side: string;
    positionSide: string;
    type: string;
    timeInForce: string;
}

/**
 * Signed reduce-only close order routed through BinanceFuturesAdapter.
 */
export async function executeBinanceTestnetOrder(params: {
    symbol: string;
    side: "BUY" | "SELL";
    positionSide?: "LONG" | "SHORT";
    type: "MARKET" | "LIMIT";
    quantity: number;
    price?: number;
    apiKey: string;
    apiSecret: string;
    isTestnet?: boolean;
    idempotencyKey?: string;
    confirmedRemainingQty?: number;
}): Promise<{ success: boolean; orderId?: number; status?: string; error?: string }> {
    const environment: ExchangeEnvironment = (params.isTestnet ?? true) ? "TESTNET" : "LIVE";
    const adapter = new BinanceFuturesAdapter({
        exchange: "BINANCE",
        environment,
        apiKey: params.apiKey,
        apiSecret: params.apiSecret
    });

    const rules = await adapter.fetchSymbolRules(params.symbol).catch(() => null);
    if (!rules) {
        return { success: false, error: `Unable to load exchange precision rules for ${params.symbol}` };
    }

    // Strict reduce-only guard: never allow unverified new-entry creation
    const posSide: PositionSide = params.positionSide ?? (params.side === "SELL" ? "LONG" : "SHORT");
    const openPositions = await adapter.fetchOpenPositions().catch(() => null);
    if (!openPositions) {
        return { success: false, error: "Unable to verify open Binance position before close" };
    }
    const matched = openPositions.find((p) => p.symbol === params.symbol.toUpperCase() && p.side === posSide);
    if (!matched || matched.quantity <= 0) {
        return { success: false, error: `Blocked: no matching open ${posSide} position for ${params.symbol}` };
    }

    const res = await adapter.executeReduceOnlyClose({
        symbol: matched.symbol,
        positionSide: matched.side,
        positionIdx: matched.positionIdx,
        positionMode: matched.positionMode,
        quantity: params.quantity,
        confirmedRemainingQty: params.confirmedRemainingQty ?? matched.quantity,
        orderType: params.type,
        limitPrice: params.price,
        idempotencyKey: params.idempotencyKey ?? `bn_${Date.now()}`,
        rules
    });

    return {
        success: res.success,
        orderId: res.orderId ? Number(res.orderId) : undefined,
        status: res.status,
        error: res.error ?? undefined
    };
}
