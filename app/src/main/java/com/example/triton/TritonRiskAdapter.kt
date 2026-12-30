package com.example.triton

import com.example.analysis.RiskManagementEngine
import com.example.model.BotConfig

/**
 * Adapts classic TRITON ATR/S&R stop-loss & 1.5R/2.5R/3.5R take-profit levels
 * through the existing `RiskManagementEngine` fee/slippage/funding safety firewall.
 * Rejections are logged explicitly without altering TRITON's raw scoring rules.
 */
object TritonRiskAdapter {

    fun evaluate(
        direction: TritonDirection,
        exchange: TritonExchange,
        entryPrice: Double,
        atr: Double,
        supports: List<Double>,
        resistances: List<Double>,
        fundingRate: Double?,
        botConfig: BotConfig,
        tritonConfig: TritonConfiguration = TritonConfiguration.DEFAULT
    ): TritonRiskEvaluation {
        if (!direction.isDirectional) {
            return TritonRiskEvaluation(approved = false, levels = null, rejectionReason = null)
        }
        if (!entryPrice.isFinite() || entryPrice <= 0.0) {
            return TritonRiskEvaluation(approved = false, levels = null, rejectionReason = "Invalid entry price.")
        }
        val isShort = direction.isShort
        val safeAtr = atr.takeIf { it.isFinite() && it > 0.0 }?.coerceAtLeast(entryPrice * 0.001)
            ?: (entryPrice * 0.005)
        val slDistBase = safeAtr * botConfig.atrSlMultiplier.coerceIn(0.8, 3.5)

        val stopLoss: Double
        val tp1: Double
        val tp2: Double
        val tp3: Double

        if (!isShort) {
            val nearestSupport = supports.lastOrNull { it < entryPrice - (safeAtr * 0.4) }
            val rawSl = if (nearestSupport != null && (entryPrice - nearestSupport) < slDistBase * 1.6) {
                nearestSupport - (safeAtr * 0.2)
            } else {
                entryPrice - slDistBase
            }
            stopLoss = rawSl.coerceAtLeast(entryPrice * 0.5)
            val risk = (entryPrice - stopLoss).coerceAtLeast(safeAtr * 0.5)
            tp1 = entryPrice + risk * tritonConfig.tp1RMultiple
            tp2 = entryPrice + risk * tritonConfig.tp2RMultiple
            tp3 = entryPrice + risk * tritonConfig.tp3RMultiple
        } else {
            val nearestResistance = resistances.firstOrNull { it > entryPrice + (safeAtr * 0.4) }
            val rawSl = if (nearestResistance != null && (nearestResistance - entryPrice) < slDistBase * 1.6) {
                nearestResistance + (safeAtr * 0.2)
            } else {
                entryPrice + slDistBase
            }
            stopLoss = rawSl
            val risk = (stopLoss - entryPrice).coerceAtLeast(safeAtr * 0.5)
            tp1 = entryPrice - risk * tritonConfig.tp1RMultiple
            tp2 = entryPrice - risk * tritonConfig.tp2RMultiple
            tp3 = entryPrice - risk * tritonConfig.tp3RMultiple
        }

        // Validate SL direction integrity
        if ((!isShort && stopLoss >= entryPrice) || (isShort && stopLoss <= entryPrice)) {
            return TritonRiskEvaluation(
                approved = false,
                levels = null,
                rejectionReason = "Stop loss sits on invalid side of entry price."
            )
        }

        val frictionConfig = botConfig.copy(
            takerFeeRatePct = if (exchange == TritonExchange.BYBIT) tritonConfig.bybitTakerFeePct else tritonConfig.binanceTakerFeePct,
            slippagePct = botConfig.slippagePct.coerceAtLeast(tritonConfig.defaultSlippagePct)
        )
        val metrics = RiskManagementEngine.calculateFrictionMetrics(
            isShort = isShort,
            entryPrice = entryPrice,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            fundingRate = fundingRate,
            config = frictionConfig
        ) ?: return TritonRiskEvaluation(
            approved = false,
            levels = null,
            rejectionReason = "Risk Firewall could not compute fee/slippage-adjusted R:R metrics."
        )

        val leverage = botConfig.leverage.coerceAtLeast(1)
        val riskDollar = botConfig.accountEquityUsd * (botConfig.riskPerTradePct / 100.0)
        val netRiskPct = metrics.netRiskPerUnit / entryPrice.coerceAtLeast(1e-9)
        val notionalUsd = if (netRiskPct > 0.0) {
            (riskDollar / netRiskPct).coerceAtMost(botConfig.accountEquityUsd * leverage)
        } else 0.0
        val marginUsd = notionalUsd / leverage
        val liqDistancePct = (100.0 / leverage) * 0.9

        val levels = TritonTradeLevels(
            entryPrice = entryPrice,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            grossRiskRewardTp1 = metrics.grossRiskRewardTp1,
            grossRiskRewardTp2 = metrics.grossRiskRewardTp2,
            netRiskRewardTp1 = metrics.netRiskRewardTp1,
            netRiskRewardTp2 = metrics.netRiskRewardTp2,
            atrValue = safeAtr,
            notionalUsd = notionalUsd,
            requiredMarginUsd = marginUsd,
            estLiquidationDistancePct = liqDistancePct
        )

        if (!metrics.netRiskRewardTp1.isFinite() || metrics.netRiskRewardTp1 < tritonConfig.minNetRrTp1) {
            return TritonRiskEvaluation(
                approved = false,
                levels = levels,
                rejectionReason = String.format(
                    "Risk Firewall rejected: net TP1 R:R %.2f < %.2f after %s fees/slippage/funding.",
                    metrics.netRiskRewardTp1,
                    tritonConfig.minNetRrTp1,
                    exchange.displayName
                )
            )
        }

        return TritonRiskEvaluation(approved = true, levels = levels)
    }
}
