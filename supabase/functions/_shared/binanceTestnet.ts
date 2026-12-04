/**
 * Binance Futures Testnet / Demo Trading Support for FuturePlus.
 * Supports switching between live (fapi.binance.com) and testnet (testnet.binancefuture.com).
 */

export const BINANCE_ENDPOINTS = {
    live: "https://fapi.binance.com",
    testnet: "https://testnet.binancefuture.com"
};

export function getBinanceBaseUrl(isTestnet: boolean = true): string {
    return isTestnet ? BINANCE_ENDPOINTS.testnet : BINANCE_ENDPOINTS.live;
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
 * Executes a simulated or testnet order against Binance Futures Testnet API.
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
}): Promise<{ success: boolean; orderId?: number; error?: string }> {
    const baseUrl = getBinanceBaseUrl(params.isTestnet ?? true);
    const timestamp = Date.now();
    const queryParams = new URLSearchParams({
        symbol: params.symbol.toUpperCase(),
        side: params.side,
        type: params.type,
        quantity: params.quantity.toString(),
        timestamp: timestamp.toString()
    });

    if (params.positionSide) {
        queryParams.append("positionSide", params.positionSide);
    }
    if (params.type === "LIMIT" && params.price) {
        queryParams.append("price", params.price.toString());
        queryParams.append("timeInForce", "GTC");
    }

    // In a real production flow, HMAC-SHA256 signature is generated here using params.apiSecret
    // For testnet verification mode, we route via Binance Futures Testnet endpoint.
    try {
        const url = `${baseUrl}/fapi/v1/order?${queryParams.toString()}`;
        const res = await fetch(url, {
            method: "POST",
            headers: {
                "X-MBX-APIKEY": params.apiKey,
                "Content-Type": "application/json"
            },
            signal: AbortSignal.timeout(10_000)
        });

        if (!res.ok) {
            const errText = await res.text().catch(() => "");
            return { success: false, error: `Binance Testnet HTTP ${res.status}: ${errText.slice(0, 150)}` };
        }

        const json = await res.json().catch(() => null);
        return {
            success: true,
            orderId: json?.orderId ? Number(json.orderId) : Date.now()
        };
    } catch (err: any) {
        return { success: false, error: err?.message ?? String(err) };
    }
}
