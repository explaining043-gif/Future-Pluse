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

function isFinitePositive(n: unknown): n is number {
    return typeof n === "number" && Number.isFinite(n) && n > 0;
}

export function validateTradeWithRiskFirewall(req: RiskFirewallValidationRequest): RiskFirewallResult {
    const nowMs = req.nowMs ?? Date.now();
    const rejectionReasons: string[] = [];

    // 1. Symbol validity
    const cleanSym = String(req.symbol ?? "").trim().toUpperCase();
    if (!cleanSym || !/^[A-Z0-9_-]{3,24}$/.test(cleanSym) || !cleanSym.endsWith("USDT")) {
        rejectionReasons.push("Symbol is not a valid Binance USD-M USDT perpetual contract");
    }

    // 2. Numeric sanity & finite bounds
    if (!isFinitePositive(req.currentPrice) ||
        !isFinitePositive(req.entryPrice) ||
        !isFinitePositive(req.stopLoss) ||
        !isFinitePositive(req.tp1) ||
        !Number.isFinite(req.expectedRiskReward)
    ) {
        rejectionReasons.push("Non-finite or non-positive price/R:R levels rejected");
    }

    // 3. Data freshness
    const dataAgeMs = nowMs - req.marketDataTimestampMs;
    const isDataFresh = Number.isFinite(req.marketDataTimestampMs) &&
        req.marketDataTimestampMs > 0 &&
        dataAgeMs >= 0 &&
        dataAgeMs <= RISK_CONFIG.MAX_DATA_STALENESS_MS;
    if (!isDataFresh) {
        rejectionReasons.push(`Market data is stale or invalid (age: ${Number.isFinite(dataAgeMs) ? Math.round(dataAgeMs / 1000) : "NaN"}s)`);
    }

    // 4. Directional Geometry & TP monotonicity
    const isLong = req.direction === "LONG";
    const isShort = req.direction === "SHORT";

    if (!isLong && !isShort) {
        rejectionReasons.push(`Invalid trade direction: ${req.direction}`);
    }

    const pricesValid = isFinitePositive(req.entryPrice) && isFinitePositive(req.stopLoss) && isFinitePositive(req.tp1);
    const isSlDirectionValid = pricesValid && (isLong ? req.stopLoss < req.entryPrice : req.stopLoss > req.entryPrice);
    if (!isSlDirectionValid) {
        rejectionReasons.push(`Stop-loss geometry is inverted for ${req.direction} (SL: ${req.stopLoss}, Entry: ${req.entryPrice})`);
    }

    let isTpDirectionValid = pricesValid && (isLong ? req.tp1 > req.entryPrice : req.tp1 < req.entryPrice);
    if (req.tp2 !== undefined) {
        if (!isFinitePositive(req.tp2) || (isLong ? req.tp2 <= req.tp1 : req.tp2 >= req.tp1)) {
            isTpDirectionValid = false;
        }
    }
    if (req.tp3 !== undefined) {
        const prevTp = req.tp2 ?? req.tp1;
        if (!isFinitePositive(req.tp3) || (isLong ? req.tp3 <= prevTp : req.tp3 >= prevTp)) {
            isTpDirectionValid = false;
        }
    }
    if (!isTpDirectionValid) {
        rejectionReasons.push(`Take-profit geometry is inverted or non-monotonic for ${req.direction} (TP1: ${req.tp1}, Entry: ${req.entryPrice})`);
    }

    // 5. Distance & Fee-Aware Net Risk/Reward (0.16% estimated round-trip fee+slippage)
    const riskDist = pricesValid ? Math.abs(req.entryPrice - req.stopLoss) : 0;
    const rewardDist = pricesValid ? Math.abs(req.tp1 - req.entryPrice) : 0;
    const frictionDist = isFinitePositive(req.entryPrice) ? req.entryPrice * 0.0016 : 0;
    const netRisk = riskDist + frictionDist;
    const netReward = Math.max(0, rewardDist - frictionDist);
    const netRr = netRisk > 0 ? netReward / netRisk : 0;
    const slDistPct = isFinitePositive(req.entryPrice) ? (riskDist / req.entryPrice) * 100 : 0;

    if (slDistPct < RISK_CONFIG.MIN_SL_DISTANCE_PCT) {
        rejectionReasons.push(`Stop-loss distance ${slDistPct.toFixed(2)}% is too tight (minimum: ${RISK_CONFIG.MIN_SL_DISTANCE_PCT}%)`);
    }

    if (slDistPct > RISK_CONFIG.MAX_SL_DISTANCE_PCT) {
        rejectionReasons.push(`Stop-loss distance ${slDistPct.toFixed(2)}% exceeds maximum risk boundary (maximum: ${RISK_CONFIG.MAX_SL_DISTANCE_PCT}%)`);
    }

    if (!Number.isFinite(netRr) || netRr < RISK_CONFIG.MIN_NET_RR) {
        rejectionReasons.push(`Net reward-to-risk ratio ${Number.isFinite(netRr) ? netRr.toFixed(2) : "0.00"} is below minimum threshold ${RISK_CONFIG.MIN_NET_RR}`);
    }

    // 6. Position Sizing, Max Leverage & Liquidation Safety Margin
    const maxLeverage = slDistPct > 0 ? Math.max(1, Math.min(RISK_CONFIG.MAX_LEVERAGE, Math.floor(100 / (slDistPct * 2.5)))) : 1;
    const estLiqDistPct = (100 / maxLeverage) - 0.5;
    if (slDistPct > 0 && estLiqDistPct <= slDistPct * 1.1) {
        rejectionReasons.push(`Estimated liquidation distance (${estLiqDistPct.toFixed(2)}%) too close to SL (${slDistPct.toFixed(2)}%)`);
    }

    const passed = rejectionReasons.length === 0;

    return {
        passed,
        rejectionReasons,
        riskMetrics: {
            riskDistance: Number.isFinite(riskDist) ? riskDist : 0,
            rewardDistance: Number.isFinite(rewardDist) ? rewardDist : 0,
            netRr: Number.isFinite(netRr) ? Math.round(netRr * 100) / 100 : 0,
            slDistancePct: Number.isFinite(slDistPct) ? Math.round(slDistPct * 100) / 100 : 0,
            maxLeveragePermitted: maxLeverage,
            isSlDirectionValid,
            isTpDirectionValid,
            isDataFresh
        },
        vetoEnforced: !passed
    };
}
