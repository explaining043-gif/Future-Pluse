/**
 * Backward-compatible wrapper delegating to the production signed Bybit V5 adapter.
 *
 * SAFETY NOTE: Automated position management strictly permits REDUCE-ONLY closing orders
 * and protective trading-stop updates against confirmed open positions.
 */

import { BYBIT_V5_ENDPOINTS, BybitV5Adapter } from "./bybitV5Adapter.ts";
import type { ExchangeEnvironment, PositionSide } from "./exchangeTypes.ts";

export const BYBIT_TESTNET_BASE_URL = BYBIT_V5_ENDPOINTS.TESTNET;

export interface BybitTestnetOrderParams {
    symbol: string;
    side: "Buy" | "Sell";
    orderType: "Market" | "Limit";
    qty: string;
    price?: string;
    stopLoss?: string;
    takeProfit?: string;
    apiKey: string;
    apiSecret: string;
    isTestnet?: boolean;
    idempotencyKey?: string;
}

export async function executeBybitTestnetOrder(
    params: BybitTestnetOrderParams
): Promise<{ success: boolean; orderId?: string; status?: string; error?: string }> {
    const environment: ExchangeEnvironment = (params.isTestnet ?? true) ? "TESTNET" : "LIVE";
    const adapter = new BybitV5Adapter({
        exchange: "BYBIT",
        environment,
        apiKey: params.apiKey,
        apiSecret: params.apiSecret
    });

    const rules = await adapter.fetchSymbolRules(params.symbol).catch(() => null);
    if (!rules) {
        return { success: false, error: `Unable to load Bybit precision rules for ${params.symbol}` };
    }

    const expectedOpenSide: PositionSide = params.side === "Sell" ? "LONG" : "SHORT";
    const positions = await adapter.fetchOpenPositions().catch(() => null);
    if (!positions) {
        return { success: false, error: "Unable to verify open Bybit position before close" };
    }
    const matched = positions.find((p) => p.symbol === params.symbol.toUpperCase() && p.side === expectedOpenSide);
    if (!matched || matched.quantity <= 0) {
        return { success: false, error: `Blocked: no matching open ${expectedOpenSide} position for ${params.symbol}` };
    }

    const res = await adapter.executeReduceOnlyClose({
        symbol: matched.symbol,
        positionSide: matched.side,
        positionIdx: matched.positionIdx,
        positionMode: matched.positionMode,
        quantity: Number(params.qty),
        confirmedRemainingQty: matched.quantity,
        orderType: params.orderType === "Market" ? "MARKET" : "LIMIT",
        limitPrice: params.price ? Number(params.price) : undefined,
        idempotencyKey: params.idempotencyKey ?? `by_${Date.now()}`,
        rules
    });

    return {
        success: res.success,
        orderId: res.orderId ?? undefined,
        status: res.status,
        error: res.error ?? undefined
    };
}
