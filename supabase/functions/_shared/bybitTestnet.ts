/**
 * Bybit V5 Testnet / Demo Trading Client for FuturePlus Institutional AI Trader.
 * Connects to Bybit V5 Testnet (https://api-testnet.bybit.com) for linear perpetual demo trading.
 */

export const BYBIT_TESTNET_BASE_URL = "https://api-testnet.bybit.com";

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
}

export async function executeBybitTestnetOrder(params: BybitTestnetOrderParams): Promise<{ success: boolean; orderId?: string; error?: string }> {
    const url = `${BYBIT_TESTNET_BASE_URL}/v5/order/create`;
    const body = {
        category: "linear",
        symbol: params.symbol.toUpperCase(),
        side: params.side,
        orderType: params.orderType,
        qty: params.qty,
        price: params.price,
        stopLoss: params.stopLoss,
        takeProfit: params.takeProfit,
        timeInForce: "GTC"
    };

    try {
        const res = await fetch(url, {
            method: "POST",
            headers: {
                "X-BAPI-API-KEY": params.apiKey,
                "Content-Type": "application/json"
            },
            body: JSON.stringify(body),
            signal: AbortSignal.timeout(10_000)
        });

        if (!res.ok) {
            const errText = await res.text().catch(() => "");
            return { success: false, error: `Bybit Testnet HTTP ${res.status}: ${errText.slice(0, 150)}` };
        }

        const json = await res.json().catch(() => null);
        if (json?.retCode === 0) {
            return { success: true, orderId: json?.result?.orderId };
        } else {
            return { success: false, error: `Bybit Error (${json?.retCode}): ${json?.retMsg}` };
        }
    } catch (err: any) {
        return { success: false, error: err?.message ?? String(err) };
    }
}
