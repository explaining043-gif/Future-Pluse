/**
 * TRITON ENGINE — Independent Classic Baseline Types & Constants.
 *
 * Source verified directly against user-uploaded Dec. 13/14 files:
 *   - TechnicalAnalyzer.kt (single-TF Android parity)
 *   - mtfEngine.ts (pre-HistoricalIntelligence 4-TF cloud engine -> tritonMtfEngine.ts)
 *   - scanner-worker/index.ts (30m cooldown, 1h signal expiry)
 */

export const TRITON_ENGINE_ID = "TRITON" as const;
export const TRITON_ENGINE_VERSION = "triton-dec13-verified-1.0.0";
export const TRITON_CONFIG_VERSION = "triton-cfg-1.0.0";
export const TRITON_ARCHIVE_STATUS = "VERIFIED_DEC13_SOURCE";
export const TRITON_SIGNAL_EXPIRY_MS = 4 * 15 * 60 * 1000; // exact Dec. 13 1-hour expiry
export const TRITON_COOLDOWN_MS = 30 * 60 * 1000; // exact Dec. 13 30-min cooldown

export type TritonExchange = "BINANCE" | "BYBIT";
export type TritonDirection = "STRONG_LONG" | "LONG" | "SHORT" | "STRONG_SHORT" | "NEUTRAL";
export type TritonSignalStatus =
    | "CONFIRMED"
    | "WAIT"
    | "REJECTED_RISK_FIREWALL"
    | "REJECTED_DATA_INVALID";

export interface TritonFactor {
    title: string;
    detail: string;
    impactScore: number;
    isBullish: boolean | null;
}

export interface TritonDecisionRecord {
    signal_id: string;
    engine_id: "TRITON";
    engine_version: string;
    configuration_version: string;
    exchange: TritonExchange;
    symbol: string;
    timeframe: string;
    direction: TritonDirection;
    status: TritonSignalStatus;
    raw_technical_score: number;
    confidence_score: number;
    market_regime: string;
    entry_price: number | null;
    stop_loss: number | null;
    tp1: number | null;
    tp2: number | null;
    tp3: number | null;
    gross_rr_tp1: number | null;
    net_rr_tp1: number | null;
    net_rr_tp2: number | null;
    supports: number[];
    resistances: number[];
    factors: TritonFactor[];
    explanation: string;
    rejection_reason: string | null;
    candle_timestamp: number;
    candle_closed: boolean;
    is_shadow_mode: boolean;
    source_archive_status: string;
}

export interface TritonConfig {
    minClosedCandles: number;
    divergencePivotRadius: number;
    divergenceMinCandles: number;
    divergenceMinRsiDelta: number;
    directionalScoreThreshold: number;
    strongDirectionalScoreThreshold: number;
    minConfirmedConfidenceExclusive: number;
    volumeSurgeRatioThreshold: number;
    bbSqueezeWidthPctThreshold: number;
    crowdedLongFundingThreshold: number;
    negativeFundingThreshold: number;
    tp1RMultiple: number;
    tp2RMultiple: number;
    tp3RMultiple: number;
    minNetRrTp1: number;
    defaultAtrSlMultiplier: number;
    binanceTakerFeePct: number;
    bybitTakerFeePct: number;
    defaultSlippagePct: number;
}

export const DEFAULT_TRITON_CONFIG: TritonConfig = {
    minClosedCandles: 30,
    divergencePivotRadius: 3,
    divergenceMinCandles: 45,
    divergenceMinRsiDelta: 4.0,
    directionalScoreThreshold: 18,
    strongDirectionalScoreThreshold: 50,
    minConfirmedConfidenceExclusive: 75,
    volumeSurgeRatioThreshold: 1.5,
    bbSqueezeWidthPctThreshold: 2.2,
    crowdedLongFundingThreshold: 0.0005,
    negativeFundingThreshold: -0.0003,
    tp1RMultiple: 1.5,
    tp2RMultiple: 2.5,
    tp3RMultiple: 3.5,
    minNetRrTp1: 1.15,
    defaultAtrSlMultiplier: 1.5,
    binanceTakerFeePct: 0.05,
    bybitTakerFeePct: 0.055,
    defaultSlippagePct: 0.03
};
