/**
 * Independent Deterministic Risk Firewall for FuturePlus Institutional AI Trader.
 * Retains strict veto authority over all Gemini proposals.
 */

export interface RiskFirewallValidationRequest {
    symbol: string;
    direction: "LONG" | "SHORT";
    currentPrice: number;
    entryPrice: number;
    stopLoss: number;
    tp1: number;
    tp2?: number;
    tp3?: number;
    expectedRiskReward: number;
    marketDataTimestampMs: number;
    nowMs?: number;
}

export interface RiskFirewallResult {
    passed: boolean;
    rejectionReasons: string[];
    riskMetrics: {
        riskDistance: number;
        rewardDistance: number;
        netRr: number;
        slDistancePct: number;
        maxLeveragePermitted: number;
        isSlDirectionValid: boolean;
        isTpDirectionValid: boolean;
        isDataFresh: boolean;
    };
    vetoEnforced: boolean;
}

export const RISK_CONFIG = {
    MIN_NET_RR: 1.5,
    MIN_SL_DISTANCE_PCT: 0.3,    // Stop loss must be at least 0.3% away
    MAX_SL_DISTANCE_PCT: 5.0,    // Stop loss must be within 5% to avoid absurd risk
    MAX_DATA_STALENESS_MS: 300_000, // 5 minutes max price data age
    MAX_LEVERAGE: 20
};

export function validateTradeWithRiskFirewall(req: RiskFirewallValidationRequest): RiskFirewallResult {
    const nowMs = req.nowMs ?? Date.now();
    const rejectionReasons: string[] = [];

    // 1. Symbol validity
    if (!req.symbol || !req.symbol.endsWith("USDT")) {
        rejectionReasons.push("Symbol is not a valid Binance USD-M USDT perpetual contract");
    }

    // 2. Data freshness
    const dataAgeMs = nowMs - req.marketDataTimestampMs;
    const isDataFresh = dataAgeMs >= 0 && dataAgeMs <= RISK_CONFIG.MAX_DATA_STALENESS_MS;
    if (!isDataFresh) {
        rejectionReasons.push(`Market data is stale or invalid (age: ${Math.round(dataAgeMs / 1000)}s)`);
    }

    // 3. Directional Geometry
    const isLong = req.direction === "LONG";
    const isShort = req.direction === "SHORT";

    if (!isLong && !isShort) {
        rejectionReasons.push(`Invalid trade direction: ${req.direction}`);
    }

    const isSlDirectionValid = isLong ? req.stopLoss < req.entryPrice : req.stopLoss > req.entryPrice;
    if (!isSlDirectionValid) {
        rejectionReasons.push(`Stop-loss geometry is inverted for ${req.direction} (SL: ${req.stopLoss}, Entry: ${req.entryPrice})`);
    }

    const isTpDirectionValid = isLong ? req.tp1 > req.entryPrice : req.tp1 < req.entryPrice;
    if (!isTpDirectionValid) {
        rejectionReasons.push(`Take-profit geometry is inverted for ${req.direction} (TP1: ${req.tp1}, Entry: ${req.entryPrice})`);
    }

    // 4. Distance & Risk/Reward
    const riskDist = Math.abs(req.entryPrice - req.stopLoss);
    const rewardDist = Math.abs(req.tp1 - req.entryPrice);
    const netRr = riskDist > 0 ? rewardDist / riskDist : 0;
    const slDistPct = req.entryPrice > 0 ? (riskDist / req.entryPrice) * 100 : 0;

    if (slDistPct < RISK_CONFIG.MIN_SL_DISTANCE_PCT) {
        rejectionReasons.push(`Stop-loss distance ${slDistPct.toFixed(2)}% is too tight (minimum: ${RISK_CONFIG.MIN_SL_DISTANCE_PCT}%)`);
    }

    if (slDistPct > RISK_CONFIG.MAX_SL_DISTANCE_PCT) {
        rejectionReasons.push(`Stop-loss distance ${slDistPct.toFixed(2)}% exceeds maximum risk boundary (maximum: ${RISK_CONFIG.MAX_SL_DISTANCE_PCT}%)`);
    }

    if (netRr < RISK_CONFIG.MIN_NET_RR) {
        rejectionReasons.push(`Net reward-to-risk ratio ${netRr.toFixed(2)} is below minimum threshold ${RISK_CONFIG.MIN_NET_RR}`);
    }

    // 5. Position Sizing & Max Leverage
    const maxLeverage = slDistPct > 0 ? Math.min(RISK_CONFIG.MAX_LEVERAGE, Math.floor(100 / (slDistPct * 2.5))) : 5;

    const passed = rejectionReasons.length === 0;

    return {
        passed,
        rejectionReasons,
        riskMetrics: {
            riskDistance: riskDist,
            rewardDistance: rewardDist,
            netRr: Math.round(netRr * 100) / 100,
            slDistancePct: Math.round(slDistPct * 100) / 100,
            maxLeveragePermitted: Math.max(1, maxLeverage),
            isSlDirectionValid,
            isTpDirectionValid,
            isDataFresh
        },
        vetoEnforced: !passed
    };
}
