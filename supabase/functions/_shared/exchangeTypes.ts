/**
 * Unified types for independent Binance USD-M Futures and Bybit V5 signed exchange adapters.
 * Strictly supports position discovery, reconciliation, reduce-only closing, and SL protection.
 * Never defines new-entry opening requests.
 */

export type ExchangeId = "BINANCE" | "BYBIT";
export type ExchangeEnvironment = "DEMO" | "TESTNET" | "LIVE";
export type PositionMode = "ONE_WAY" | "HEDGE";
export type PositionSide = "LONG" | "SHORT";

export interface ExchangeCredentials {
    exchange: ExchangeId;
    environment: ExchangeEnvironment;
    apiKey: string;
    apiSecret: string;
    recvWindowMs?: number;
}

export interface ExchangeSymbolRules {
    exchange: ExchangeId;
    symbol: string;
    qtyStep: number;
    minQty: number;
    maxQty: number;
    tickSize: number;
    minNotionalUsd: number;
}

export interface ExchangePosition {
    exchange: ExchangeId;
    environment: ExchangeEnvironment;
    symbol: string;
    side: PositionSide;
    positionIdx: number; // Bybit: 0=one-way, 1=hedge long, 2=hedge short; Binance: 0=both, 1=long, 2=short
    positionMode: PositionMode;
    quantity: number;
    entryPrice: number;
    markPrice: number;
    leverage: number;
    unrealizedPnlUsd: number;
    liquidationPrice: number | null;
    stopLoss: number | null;
    takeProfit: number | null;
    exchangeUpdatedAtMs: number;
    createdTimeMs?: number;
    slOrderMode?: "FULL" | "PARTIAL" | null;
    tpOrderMode?: "FULL" | "PARTIAL" | null;
}

export interface ReduceOnlyCloseRequest {
    symbol: string;
    positionSide: PositionSide;
    positionIdx: number;
    positionMode: PositionMode;
    /** Exact quantity to close (MUST be <= confirmed remaining exchange quantity). */
    quantity: number;
    /** Confirmed remaining exchange quantity at validation time (guards against accidental reversal). */
    confirmedRemainingQty: number;
    orderType: "MARKET" | "LIMIT";
    limitPrice?: number;
    /** Optional reference/mark price used to enforce exchange minNotionalUsd safety when provided. */
    referencePrice?: number;
    /** Required idempotency key mapped to newClientOrderId (Binance) or orderLinkId (Bybit). */
    idempotencyKey: string;
    rules: ExchangeSymbolRules;
}

export interface StopLossUpdateRequest {
    symbol: string;
    positionSide: PositionSide;
    positionIdx: number;
    positionMode: PositionMode;
    newStopLoss: number;
    currentStopLoss: number | null;
    /** Optional confirmed remaining qty so Binance can replace orders safely without -4130 closePosition conflicts. */
    confirmedRemainingQty?: number;
    rules: ExchangeSymbolRules;
    idempotencyKey: string;
}

export interface VerifiedOrderResult {
    success: boolean;
    exchange: ExchangeId;
    environment: ExchangeEnvironment;
    orderId: string | null;
    clientOrderId: string;
    status: "FILLED" | "PARTIALLY_FILLED" | "NEW" | "CANCELLED" | "REJECTED" | "UNKNOWN";
    requestedQty: number;
    filledQty: number;
    avgFillPrice: number | null;
    feeUsd: number | null;
    realizedPnlUsd: number | null;
    error: string | null;
    rawCode: string | null;
    verifiedAtMs: number;
}

export interface StopLossUpdateResult {
    success: boolean;
    exchange: ExchangeId;
    environment: ExchangeEnvironment;
    symbol: string;
    positionSide: PositionSide;
    appliedStopLoss: number | null;
    orderId: string | null;
    error: string | null;
    rawCode: string | null;
    verifiedAtMs: number;
}

export interface TakeProfitUpdateRequest {
    symbol: string;
    positionSide: PositionSide;
    positionIdx: number;
    positionMode: PositionMode;
    newTakeProfit: number;
    currentTakeProfit: number | null;
    /** Optional confirmed remaining qty so Binance can replace orders safely without -4130 closePosition conflicts. */
    confirmedRemainingQty?: number;
    rules: ExchangeSymbolRules;
    idempotencyKey: string;
}

export interface TakeProfitUpdateResult {
    success: boolean;
    exchange: ExchangeId;
    environment: ExchangeEnvironment;
    symbol: string;
    positionSide: PositionSide;
    appliedTakeProfit: number | null;
    orderId: string | null;
    error: string | null;
    rawCode: string | null;
    verifiedAtMs: number;
}

export interface CancelOrdersResult {
    success: boolean;
    exchange: ExchangeId;
    environment: ExchangeEnvironment;
    symbol: string;
    canceledCount: number;
    error: string | null;
}

export interface ExchangePermissionCheckResult {
    connected: boolean;
    exchange: ExchangeId;
    environment: ExchangeEnvironment;
    canReadPositions: boolean;
    canTradeFutures: boolean;
    withdrawalsEnabled: boolean | null;
    positionMode: PositionMode | null;
    serverTimeOffsetMs: number;
    error: string | null;
}

/**
 * Validates that a closing order is strictly reduce-only, direction-safe, positive,
 * precision-aligned, and NEVER exceeds the confirmed remaining exchange position quantity.
 */
export function validateReduceOnlyCloseSafety(req: ReduceOnlyCloseRequest): {
    valid: boolean;
    adjustedQty: number;
    closingSide: "BUY" | "SELL";
    error: string | null;
} {
    const cleanSymbol = req.symbol.trim().toUpperCase();
    if (!/^[A-Z0-9]{4,24}$/.test(cleanSymbol) || !cleanSymbol.endsWith("USDT")) {
        return { valid: false, adjustedQty: 0, closingSide: "SELL", error: "Invalid USDT perpetual symbol" };
    }
    if (!Number.isFinite(req.confirmedRemainingQty) || req.confirmedRemainingQty <= 0) {
        return { valid: false, adjustedQty: 0, closingSide: "SELL", error: "No confirmed remaining position quantity to close" };
    }
    if (!Number.isFinite(req.quantity) || req.quantity <= 0) {
        return { valid: false, adjustedQty: 0, closingSide: "SELL", error: "Close quantity must be positive" };
    }
    if (req.quantity > req.confirmedRemainingQty * 1.0000001) {
        return {
            valid: false,
            adjustedQty: 0,
            closingSide: "SELL",
            error: `Blocked: requested close qty (${req.quantity}) exceeds confirmed remaining qty (${req.confirmedRemainingQty})`
        };
    }
    // Always derive the closing side opposite to the open position direction to prevent increasing/reversing
    const closingSide: "BUY" | "SELL" = req.positionSide === "LONG" ? "SELL" : "BUY";

    const step = req.rules.qtyStep;
    const minQty = req.rules.minQty;
    if (!Number.isFinite(step) || step <= 0 || !Number.isFinite(minQty) || minQty <= 0) {
        return { valid: false, adjustedQty: 0, closingSide, error: "Invalid exchange symbol quantity rules" };
    }

    const cappedQty = Math.min(req.quantity, req.confirmedRemainingQty);
    const decimals = Math.max(0, (step.toString().split(".")[1] ?? "").length);
    const factor = Math.pow(10, decimals);
    const steps = Math.floor((cappedQty * factor + 1e-9) / Math.round(step * factor));
    const adjustedQty = Number(((steps * Math.round(step * factor)) / factor).toFixed(decimals));

    if (adjustedQty < minQty) {
        return {
            valid: false,
            adjustedQty,
            closingSide,
            error: `Adjusted quantity ${adjustedQty} is below exchange minimum ${minQty}`
        };
    }
    if (adjustedQty > req.confirmedRemainingQty + 1e-12) {
        return { valid: false, adjustedQty, closingSide, error: "Adjusted close quantity exceeds remaining position" };
    }
    if (!req.idempotencyKey || req.idempotencyKey.trim().length < 6) {
        return { valid: false, adjustedQty, closingSide, error: "Idempotency key required" };
    }
    if (req.orderType === "LIMIT" && (!Number.isFinite(req.limitPrice) || (req.limitPrice ?? 0) <= 0)) {
        return { valid: false, adjustedQty, closingSide, error: "LIMIT close order requires a positive limitPrice" };
    }
    const refPrice = req.orderType === "LIMIT" ? req.limitPrice : req.referencePrice;
    const isFullCloseIntent = adjustedQty >= req.confirmedRemainingQty - Math.max(step * 0.5, 1e-12);
    if (
        refPrice !== undefined &&
        Number.isFinite(refPrice) &&
        refPrice > 0 &&
        req.rules.minNotionalUsd > 0 &&
        !isFullCloseIntent
    ) {
        const notional = adjustedQty * refPrice;
        if (notional + 1e-9 < req.rules.minNotionalUsd) {
            return {
                valid: false,
                adjustedQty,
                closingSide,
                error: `Adjusted close notional ($${notional.toFixed(2)}) is below exchange minNotional ($${req.rules.minNotionalUsd})`
            };
        }
    }

    return { valid: true, adjustedQty, closingSide, error: null };
}

/**
 * Enforces strictly monotonic protective stop-loss direction:
 * - LONG: new SL must be strictly HIGHER than current SL (never loosens downside risk).
 * - SHORT: new SL must be strictly LOWER than current SL (never loosens upside risk).
 */
export function validateMonotonicStopLoss(params: {
    side: PositionSide;
    newStopLoss: number;
    currentStopLoss: number | null;
    tickSize: number;
}): { valid: boolean; error: string | null } {
    if (!Number.isFinite(params.newStopLoss) || params.newStopLoss <= 0) {
        return { valid: false, error: "Stop-loss price must be finite and positive" };
    }
    if (params.currentStopLoss !== null && Number.isFinite(params.currentStopLoss) && params.currentStopLoss > 0) {
        const eps = Math.max(params.tickSize * 0.5, 1e-12);
        if (params.side === "LONG" && params.newStopLoss < params.currentStopLoss - eps) {
            return {
                valid: false,
                error: `Blocked: LONG stop-loss cannot loosen from ${params.currentStopLoss} to ${params.newStopLoss}`
            };
        }
        if (params.side === "SHORT" && params.newStopLoss > params.currentStopLoss + eps) {
            return {
                valid: false,
                error: `Blocked: SHORT stop-loss cannot loosen from ${params.currentStopLoss} to ${params.newStopLoss}`
            };
        }
    }
    return { valid: true, error: null };
}
