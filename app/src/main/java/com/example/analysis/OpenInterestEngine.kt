package com.example.analysis

import com.example.model.Candle
import com.example.model.ConfirmationStatus
import com.example.model.LongShortRatioPoint
import com.example.model.MarketFeedSource
import com.example.model.ModuleDataQuality
import com.example.model.ModuleDirection
import com.example.model.OpenInterestAnalysis
import com.example.model.OpenInterestPoint
import com.example.model.PriceOiRegime
import java.util.Locale
import kotlin.math.abs

/**
 * Futures Open Interest & Positioning Engine.
 * - Evaluates OI percentage change, 4-quadrant Price + OI regime, Funding Rate,
 *   Long/Short account ratio context, and closed Futures volume confirmation.
 * - Explicitly forbids assuming forced liquidations or directional trader intent from OI alone.
 */
object OpenInterestEngine {

    private const val OI_LOOKBACK_STEPS = 4
    private const val MIN_OI_MOVE_PCT = 0.35
    private const val MIN_PRICE_MOVE_PCT = 0.25

    data class OpenInterestInput(
        val openInterestHistory: List<OpenInterestPoint> = emptyList(),
        val longShortHistory: List<LongShortRatioPoint> = emptyList()
    )

    fun analyze(
        input: OpenInterestInput?,
        latestOpenInterest: Double?,
        fundingRate: Double?,
        candles: List<Candle>,
        volumeRatio: Double,
        feedSource: MarketFeedSource
    ): OpenInterestAnalysis {
        if (feedSource == MarketFeedSource.BINANCE_VISION_MIRROR) {
            return OpenInterestAnalysis(
                latestOpenInterest = null,
                oiChangePct = null,
                regime = PriceOiRegime.UNAVAILABLE,
                fundingRate = null,
                longShortAccountRatio = null,
                longAccountPct = null,
                shortAccountPct = null,
                futuresVolumeRatio = volumeRatio,
                direction = ModuleDirection.NEUTRAL,
                confirmationStatus = ConfirmationStatus.UNAVAILABLE,
                dataQuality = ModuleDataQuality.UNAVAILABLE,
                explanation = "Open Interest & perpetual positioning unavailable on Spot mirror fallback."
            )
        }

        val sortedOi = input?.openInterestHistory
            .orEmpty()
            .filter { it.sumOpenInterest.isFinite() && it.sumOpenInterest > 0.0 }
            .sortedBy { it.timestampMillis }
        val sortedLs = input?.longShortHistory
            .orEmpty()
            .filter { it.longShortRatio.isFinite() && it.longShortRatio > 0.0 }
            .sortedBy { it.timestampMillis }
        val latestLs = sortedLs.lastOrNull()

        val validFunding = fundingRate?.takeIf { it.isFinite() }

        if (sortedOi.size < 2) {
            val quality = if (validFunding != null || latestOpenInterest != null || latestLs != null) {
                ModuleDataQuality.PARTIAL
            } else {
                ModuleDataQuality.UNAVAILABLE
            }
            val fundingBias = when {
                validFunding != null && validFunding >= 0.0008 -> ModuleDirection.BEARISH
                validFunding != null && validFunding <= -0.0006 -> ModuleDirection.BULLISH
                else -> ModuleDirection.NEUTRAL
            }
            return OpenInterestAnalysis(
                latestOpenInterest = latestOpenInterest ?: sortedOi.lastOrNull()?.sumOpenInterest,
                oiChangePct = null,
                regime = PriceOiRegime.UNAVAILABLE,
                fundingRate = validFunding,
                longShortAccountRatio = latestLs?.longShortRatio,
                longAccountPct = latestLs?.longAccount?.times(100.0),
                shortAccountPct = latestLs?.shortAccount?.times(100.0),
                futuresVolumeRatio = volumeRatio,
                direction = fundingBias,
                confirmationStatus = if (quality == ModuleDataQuality.UNAVAILABLE || fundingBias == ModuleDirection.NEUTRAL) {
                    ConfirmationStatus.UNAVAILABLE
                } else {
                    ConfirmationStatus.SUPPORTIVE
                },
                dataQuality = quality,
                explanation = buildString {
                    append("OI history unavailable (<2 points)")
                    validFunding?.let { append(" • Funding ${String.format(Locale.US, "%+.4f%%", it * 100.0)}") }
                    latestLs?.let { append(" • L/S Ratio ${String.format(Locale.US, "%.2f", it.longShortRatio)}") }
                }
            )
        }

        val recentOi = sortedOi.last()
        val baseIdx = (sortedOi.lastIndex - OI_LOOKBACK_STEPS).coerceAtLeast(0)
        val baseOi = sortedOi[baseIdx]
        val oiChangePct = ((recentOi.sumOpenInterest - baseOi.sumOpenInterest) / baseOi.sumOpenInterest) * 100.0

        val priceChangePct = computeMatchedPriceChangePct(candles, baseOi.timestampMillis, recentOi.timestampMillis)

        val regime = when {
            abs(priceChangePct) < MIN_PRICE_MOVE_PCT || abs(oiChangePct) < MIN_OI_MOVE_PCT ->
                PriceOiRegime.NEUTRAL_RANGE
            priceChangePct > 0.0 && oiChangePct > 0.0 -> PriceOiRegime.PRICE_UP_OI_UP
            priceChangePct > 0.0 && oiChangePct < 0.0 -> PriceOiRegime.PRICE_UP_OI_DOWN
            priceChangePct < 0.0 && oiChangePct > 0.0 -> PriceOiRegime.PRICE_DOWN_OI_UP
            else -> PriceOiRegime.PRICE_DOWN_OI_DOWN
        }

        val extremeLongCrowding = (validFunding != null && validFunding >= 0.0006) ||
            (latestLs != null && latestLs.longShortRatio >= 2.4 && regime == PriceOiRegime.PRICE_UP_OI_UP)
        val extremeShortCrowding = (validFunding != null && validFunding <= -0.0004) ||
            (latestLs != null && latestLs.longShortRatio <= 0.45 && regime == PriceOiRegime.PRICE_DOWN_OI_UP)

        val direction = when {
            extremeLongCrowding && validFunding != null && validFunding >= 0.0008 -> ModuleDirection.BEARISH
            extremeShortCrowding && validFunding != null && validFunding <= -0.0006 -> ModuleDirection.BULLISH
            regime == PriceOiRegime.PRICE_UP_OI_UP -> ModuleDirection.BULLISH
            regime == PriceOiRegime.PRICE_DOWN_OI_UP -> ModuleDirection.BEARISH
            else -> ModuleDirection.NEUTRAL
        }

        val status = when {
            direction == ModuleDirection.NEUTRAL -> ConfirmationStatus.NEUTRAL
            (regime == PriceOiRegime.PRICE_UP_OI_UP && volumeRatio >= 1.1 && !extremeLongCrowding) ||
                (regime == PriceOiRegime.PRICE_DOWN_OI_UP && volumeRatio >= 1.1 && !extremeShortCrowding) ->
                ConfirmationStatus.CONFIRMED
            else -> ConfirmationStatus.SUPPORTIVE
        }

        val explanation = buildString {
            append("${regime.label} (OI ${String.format(Locale.US, "%+.2f%%", oiChangePct)}, Price ${String.format(Locale.US, "%+.2f%%", priceChangePct)})")
            validFunding?.let { append(" • Funding ${String.format(Locale.US, "%+.4f%%", it * 100.0)}") }
            latestLs?.let {
                append(" • L/S ${String.format(Locale.US, "%.2f", it.longShortRatio)} (${String.format(Locale.US, "%.0f", it.longAccount * 100.0)}%L)")
            }
            append(" • Vol ${String.format(Locale.US, "%.2fx", volumeRatio)}")
        }

        return OpenInterestAnalysis(
            latestOpenInterest = recentOi.sumOpenInterest,
            oiChangePct = oiChangePct,
            regime = regime,
            fundingRate = validFunding,
            longShortAccountRatio = latestLs?.longShortRatio,
            longAccountPct = latestLs?.longAccount?.times(100.0),
            shortAccountPct = latestLs?.shortAccount?.times(100.0),
            futuresVolumeRatio = volumeRatio,
            direction = direction,
            confirmationStatus = status,
            dataQuality = ModuleDataQuality.VALID,
            explanation = explanation
        )
    }

    private fun computeMatchedPriceChangePct(
        candles: List<Candle>,
        startTs: Long,
        endTs: Long
    ): Double {
        if (candles.size < 2) return 0.0
        val startCandle = candles.firstOrNull { it.closeTime >= startTs }
            ?: candles[(candles.lastIndex - OI_LOOKBACK_STEPS).coerceAtLeast(0)]
        val endCandle = candles.lastOrNull { it.closeTime <= endTs } ?: candles.last()
        val refClose = startCandle.close
        return if (refClose > 0.0) ((endCandle.close - refClose) / refClose) * 100.0 else 0.0
    }
}
