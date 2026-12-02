import type { Candle } from "./indicators.ts";
import { ConfirmationStatus, ModuleDataQuality, ModuleDirection } from "./orderFlow.ts";

export const PriceOiRegime = {
    PRICE_UP_OI_UP: "PRICE_UP_OI_UP",
    PRICE_UP_OI_DOWN: "PRICE_UP_OI_DOWN",
    PRICE_DOWN_OI_UP: "PRICE_DOWN_OI_UP",
    PRICE_DOWN_OI_DOWN: "PRICE_DOWN_OI_DOWN",
    NEUTRAL_RANGE: "NEUTRAL_RANGE",
    UNAVAILABLE: "UNAVAILABLE"
} as const;
export type PriceOiRegime = (typeof PriceOiRegime)[keyof typeof PriceOiRegime];

export interface OpenInterestPoint {
    sumOpenInterest: number;
    timestampMillis: number;
}

export interface LongShortRatioPoint {
    longShortRatio: number;
    longAccount: number;
    shortAccount: number;
    timestampMillis: number;
}

export interface OpenInterestInput {
    openInterestHistory?: OpenInterestPoint[];
    longShortHistory?: LongShortRatioPoint[];
}

export interface OpenInterestAnalysis {
    latestOpenInterest: number | null;
    oiChangePct: number | null;
    regime: PriceOiRegime;
    fundingRate: number | null;
    longShortAccountRatio: number | null;
    longAccountPct: number | null;
    shortAccountPct: number | null;
    futuresVolumeRatio: number;
    direction: ModuleDirection;
    confirmationStatus: ConfirmationStatus;
    dataQuality: ModuleDataQuality;
    explanation: string;
}

const OI_LOOKBACK_STEPS = 4;
const MIN_OI_MOVE_PCT = 0.35;
const MIN_PRICE_MOVE_PCT = 0.25;

function computeMatchedPriceChangePct(candles: Candle[], startTs: number, endTs: number): number {
    if (candles.length < 2) return 0.0;
    const startCandle = candles.find((c) => c.closeTime >= startTs) ??
        candles[Math.max(0, candles.length - 1 - OI_LOOKBACK_STEPS)];
    let endCandle = candles[candles.length - 1];
    for (let i = candles.length - 1; i >= 0; i--) {
        if (candles[i].closeTime <= endTs) {
            endCandle = candles[i];
            break;
        }
    }
    const refClose = startCandle.close;
    return refClose > 0 ? ((endCandle.close - refClose) / refClose) * 100.0 : 0.0;
}

export function analyzeOpenInterest(params: {
    input?: OpenInterestInput | null;
    latestOpenInterest?: number | null;
    fundingRate: number | null;
    candles: Candle[];
    volumeRatio: number;
    feedSource?: "BINANCE_FUTURES" | "BINANCE_VISION_MIRROR";
}): OpenInterestAnalysis {
    const {
        input = null,
        latestOpenInterest = null,
        fundingRate,
        candles,
        volumeRatio,
        feedSource = "BINANCE_FUTURES"
    } = params;

    if (feedSource === "BINANCE_VISION_MIRROR") {
        return {
            latestOpenInterest: null,
            oiChangePct: null,
            regime: PriceOiRegime.UNAVAILABLE,
            fundingRate: null,
            longShortAccountRatio: null,
            longAccountPct: null,
            shortAccountPct: null,
            futuresVolumeRatio: volumeRatio,
            direction: ModuleDirection.NEUTRAL,
            confirmationStatus: ConfirmationStatus.UNAVAILABLE,
            dataQuality: ModuleDataQuality.UNAVAILABLE,
            explanation: "Open Interest & perpetual positioning unavailable on Spot mirror fallback."
        };
    }

    const sortedOi = (input?.openInterestHistory ?? [])
        .filter((p) => Number.isFinite(p.sumOpenInterest) && p.sumOpenInterest > 0)
        .sort((a, b) => a.timestampMillis - b.timestampMillis);

    const sortedLs = (input?.longShortHistory ?? [])
        .filter((p) => Number.isFinite(p.longShortRatio) && p.longShortRatio > 0)
        .sort((a, b) => a.timestampMillis - b.timestampMillis);

    const latestLs = sortedLs.length > 0 ? sortedLs[sortedLs.length - 1] : null;
    const validFunding = fundingRate !== null && Number.isFinite(fundingRate) ? fundingRate : null;

    if (sortedOi.length < 2) {
        const quality: ModuleDataQuality =
            validFunding !== null || latestOpenInterest !== null || latestLs !== null
                ? ModuleDataQuality.PARTIAL
                : ModuleDataQuality.UNAVAILABLE;
        const fundingBias: ModuleDirection =
            validFunding !== null && validFunding >= 0.0008 ? ModuleDirection.BEARISH
            : validFunding !== null && validFunding <= -0.0006 ? ModuleDirection.BULLISH
            : ModuleDirection.NEUTRAL;

        let explanation = "OI history unavailable (<2 points)";
        if (validFunding !== null) {
            const sign = validFunding >= 0 ? "+" : "";
            explanation += ` • Funding ${sign}${(validFunding * 100.0).toFixed(4)}%`;
        }
        if (latestLs !== null) {
            explanation += ` • L/S Ratio ${latestLs.longShortRatio.toFixed(2)}`;
        }

        return {
            latestOpenInterest: latestOpenInterest ?? (sortedOi.length > 0 ? sortedOi[sortedOi.length - 1].sumOpenInterest : null),
            oiChangePct: null,
            regime: PriceOiRegime.UNAVAILABLE,
            fundingRate: validFunding,
            longShortAccountRatio: latestLs?.longShortRatio ?? null,
            longAccountPct: latestLs !== null ? latestLs.longAccount * 100.0 : null,
            shortAccountPct: latestLs !== null ? latestLs.shortAccount * 100.0 : null,
            futuresVolumeRatio: volumeRatio,
            direction: fundingBias,
            confirmationStatus:
                quality === ModuleDataQuality.UNAVAILABLE || fundingBias === ModuleDirection.NEUTRAL
                    ? ConfirmationStatus.UNAVAILABLE
                    : ConfirmationStatus.SUPPORTIVE,
            dataQuality: quality,
            explanation
        };
    }

    const recentOi = sortedOi[sortedOi.length - 1];
    const baseIdx = Math.max(0, sortedOi.length - 1 - OI_LOOKBACK_STEPS);
    const baseOi = sortedOi[baseIdx];
    const oiChangePct = ((recentOi.sumOpenInterest - baseOi.sumOpenInterest) / baseOi.sumOpenInterest) * 100.0;
    const priceChangePct = computeMatchedPriceChangePct(candles, baseOi.timestampMillis, recentOi.timestampMillis);

    const regime: PriceOiRegime =
        Math.abs(priceChangePct) < MIN_PRICE_MOVE_PCT || Math.abs(oiChangePct) < MIN_OI_MOVE_PCT
            ? PriceOiRegime.NEUTRAL_RANGE
        : priceChangePct > 0 && oiChangePct > 0 ? PriceOiRegime.PRICE_UP_OI_UP
        : priceChangePct > 0 && oiChangePct < 0 ? PriceOiRegime.PRICE_UP_OI_DOWN
        : priceChangePct < 0 && oiChangePct > 0 ? PriceOiRegime.PRICE_DOWN_OI_UP
        : PriceOiRegime.PRICE_DOWN_OI_DOWN;

    const extremeLongCrowding =
        (validFunding !== null && validFunding >= 0.0006) ||
        (latestLs !== null && latestLs.longShortRatio >= 2.4 && regime === PriceOiRegime.PRICE_UP_OI_UP);
    const extremeShortCrowding =
        (validFunding !== null && validFunding <= -0.0004) ||
        (latestLs !== null && latestLs.longShortRatio <= 0.45 && regime === PriceOiRegime.PRICE_DOWN_OI_UP);

    const direction: ModuleDirection =
        extremeLongCrowding && validFunding !== null && validFunding >= 0.0008 ? ModuleDirection.BEARISH
        : extremeShortCrowding && validFunding !== null && validFunding <= -0.0006 ? ModuleDirection.BULLISH
        : regime === PriceOiRegime.PRICE_UP_OI_UP ? ModuleDirection.BULLISH
        : regime === PriceOiRegime.PRICE_DOWN_OI_UP ? ModuleDirection.BEARISH
        : ModuleDirection.NEUTRAL;

    const status: ConfirmationStatus =
        direction === ModuleDirection.NEUTRAL ? ConfirmationStatus.NEUTRAL
        : (regime === PriceOiRegime.PRICE_UP_OI_UP && volumeRatio >= 1.1 && !extremeLongCrowding) ||
          (regime === PriceOiRegime.PRICE_DOWN_OI_UP && volumeRatio >= 1.1 && !extremeShortCrowding)
            ? ConfirmationStatus.CONFIRMED
            : ConfirmationStatus.SUPPORTIVE;

    const oiSign = oiChangePct >= 0 ? "+" : "";
    const pSign = priceChangePct >= 0 ? "+" : "";
    let explanation = `${regime} (OI ${oiSign}${oiChangePct.toFixed(2)}%, Price ${pSign}${priceChangePct.toFixed(2)}%)`;
    if (validFunding !== null) {
        const fSign = validFunding >= 0 ? "+" : "";
        explanation += ` • Funding ${fSign}${(validFunding * 100.0).toFixed(4)}%`;
    }
    if (latestLs !== null) {
        explanation += ` • L/S ${latestLs.longShortRatio.toFixed(2)} (${(latestLs.longAccount * 100).toFixed(0)}%L)`;
    }
    explanation += ` • Vol ${volumeRatio.toFixed(2)}x`;

    return {
        latestOpenInterest: recentOi.sumOpenInterest,
        oiChangePct,
        regime,
        fundingRate: validFunding,
        longShortAccountRatio: latestLs?.longShortRatio ?? null,
        longAccountPct: latestLs !== null ? latestLs.longAccount * 100.0 : null,
        shortAccountPct: latestLs !== null ? latestLs.shortAccount * 100.0 : null,
        futuresVolumeRatio: volumeRatio,
        direction,
        confirmationStatus: status,
        dataQuality: ModuleDataQuality.VALID,
        explanation
    };
}
