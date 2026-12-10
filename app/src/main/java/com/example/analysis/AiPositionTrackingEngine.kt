package com.example.analysis

import com.example.model.AiPositionDecisionState
import com.example.model.AiPositionEvaluation
import com.example.model.ChartAnalysis
import com.example.model.ExchangePositionSnapshot
import com.example.model.ProfitPositionSide
import com.example.model.ReversalDirection
import com.example.model.ReversalRiskLevel
import java.util.Locale
import kotlin.math.abs

object AiPositionTrackingEngine {

    fun evaluatePosition(
        position: ExchangePositionSnapshot,
        analysis: ChartAnalysis?,
        nowMillis: Long = System.currentTimeMillis(),
        marketCategory: String = "Futures Perpetual",
        matchedSignalId: String? = position.matchedSignalId
    ): AiPositionEvaluation {
        val entry = position.avgEntryPrice
        val mark = position.effectiveMarketPrice
        val isLong = position.side == ProfitPositionSide.LONG
        val pnl = position.unrealisedPnlUsd
        val notional = position.positionValueUsd.takeIf { it > 0.0 } ?: (position.size * mark)
        val initialMargin = if (position.leverage > 0.0) notional / position.leverage else notional
        val roiPct = if (initialMargin > 0.0) (pnl / initialMargin) * 100.0 else 0.0

        val adaptive = analysis?.highAccuracy?.adaptiveReport ?: analysis?.highAccuracy?.explainableReport?.adaptiveReport

        val regimeLabel = adaptive?.regime?.label ?: analysis?.marketRegime ?: "Trending / Neutral"
        val lifecycleStage = adaptive?.lifecycleReport?.stage?.label ?: "Mid Trend"
        val revRisk = adaptive?.reversalRiskLevel ?: ReversalRiskLevel.LOW
        val revDir = adaptive?.lifecycleReport?.reversalDirection ?: ReversalDirection.NONE

        val opposingReversal = (isLong && revDir == ReversalDirection.BEARISH_REVERSAL) ||
            (!isLong && revDir == ReversalDirection.BULLISH_REVERSAL)

        val liqDistPct = position.liqPrice?.let { liq ->
            if (mark > 0.0) abs(mark - liq) / mark * 100.0 else 100.0
        } ?: 100.0

        // Determine AI Decision State
        val decision: AiPositionDecisionState = when {
            liqDistPct <= 3.5 || (revRisk == ReversalRiskLevel.CRITICAL && opposingReversal) -> {
                AiPositionDecisionState.CRITICAL_RISK
            }
            opposingReversal && revRisk.severityRank >= ReversalRiskLevel.ELEVATED.severityRank -> {
                AiPositionDecisionState.REVERSAL_WARNING
            }
            adaptive?.finalOutcome?.name == "REJECT" || (adaptive?.lifecycleReport?.exhaustionScore ?: 0) >= 80 -> {
                AiPositionDecisionState.EXIT_RECOMMENDED
            }
            roiPct >= 25.0 || (position.exchangeTakeProfit != null && abs(mark - position.exchangeTakeProfit) / position.exchangeTakeProfit < 0.01) -> {
                AiPositionDecisionState.PROFIT_PROTECTION
            }
            revRisk == ReversalRiskLevel.MODERATE || roiPct < -12.0 -> {
                AiPositionDecisionState.CAUTION
            }
            else -> {
                AiPositionDecisionState.HEALTHY
            }
        }

        val trendHealth = buildString {
            append("Regime: $regimeLabel | Stage: $lifecycleStage")
            if (adaptive != null) {
                append(" | Strategy: ${adaptive.selectedStrategy.label}")
            }
        }

        val profitAdvice = when {
            roiPct >= 35.0 -> "Lock in profits or move stop loss to break-even + fee buffer."
            roiPct >= 15.0 -> "Consider scaling out partial profit at TP1/TP2."
            roiPct > 0.0 -> "In profit. Monitor structural support/resistance levels."
            else -> "Currently in drawdown. Await structural confirmation."
        }

        val riskLevel = when {
            liqDistPct <= 5.0 || decision == AiPositionDecisionState.CRITICAL_RISK -> "CRITICAL"
            decision == AiPositionDecisionState.REVERSAL_WARNING || roiPct < -20.0 -> "HIGH"
            decision == AiPositionDecisionState.CAUTION -> "ELEVATED"
            else -> "MODERATE"
        }

        val explanation = when (decision) {
            AiPositionDecisionState.HEALTHY -> "Market regime and trend lifecycle support your ${position.side.label} position with stable momentum."
            AiPositionDecisionState.PROFIT_PROTECTION -> "Unrealized ROI is strong (+${String.format(Locale.US, "%.1f", kotlin.math.max(0.0, roiPct))}%). Highly recommended to protect profits."
            AiPositionDecisionState.CAUTION -> "Price action shows minor consolidation or volatility against position direction."
            AiPositionDecisionState.REVERSAL_WARNING -> "Early reversal indicators or opposing liquidity sweeps detected against current thesis."
            AiPositionDecisionState.EXIT_RECOMMENDED -> "Trend exhaustion or structural invalidation suggests closing or reducing exposure."
            AiPositionDecisionState.CRITICAL_RISK -> "Liquidation proximity is tight or severe counter-trend reversal is confirmed."
        }

        val evidence = buildList {
            add("Mark Price: ${formatPrice(mark)} vs Entry: ${formatPrice(entry)}")
            add("Unrealized PnL: ${formatSignedUsd(pnl)} (${String.format(Locale.US, "%+.2f", roiPct)}% ROI)")
            add("Market Regime: $regimeLabel (Lifecycle: $lifecycleStage)")
            add("Reversal Risk: ${revRisk.label}")
            if (position.liqPrice != null) {
                add("Liquidation Price: ${formatPrice(position.liqPrice)} (${String.format(Locale.US, "%.1f", liqDistPct)}% away)")
            }
        }

        val recommendedAction = when (decision) {
            AiPositionDecisionState.HEALTHY -> "Hold position and observe 15m/1H structure."
            AiPositionDecisionState.PROFIT_PROTECTION -> "Move SL to Break-Even and secure partial TP."
            AiPositionDecisionState.CAUTION -> "Tighten monitoring and watch key support/resistance."
            AiPositionDecisionState.REVERSAL_WARNING -> "Prepare to exit or scale down position size."
            AiPositionDecisionState.EXIT_RECOMMENDED -> "Exit position to preserve capital against structural shift."
            AiPositionDecisionState.CRITICAL_RISK -> "Close position immediately or add margin."
        }

        val tfCode = analysis?.timeframe?.code?.uppercase() ?: "15M"
        return AiPositionEvaluation(
            positionKey = position.positionKey,
            symbol = position.symbol,
            side = position.side,
            size = position.size,
            avgEntryPrice = entry,
            markPrice = mark,
            leverage = position.leverage,
            unrealisedPnlUsd = pnl,
            roiPct = roiPct,
            liqPrice = position.liqPrice,
            stopLoss = position.exchangeStopLoss,
            takeProfit = position.exchangeTakeProfit,
            decisionState = decision,
            trendHealth = trendHealth,
            reversalRiskLevel = revRisk,
            profitProtectionAdvice = profitAdvice,
            riskLevel = riskLevel,
            explanation = explanation,
            supportingEvidence = evidence,
            relevantTimeframe = tfCode,
            recommendedAction = recommendedAction,
            analyzedAtMillis = nowMillis,
            marketCategory = marketCategory,
            positionId = position.positionKey,
            signalId = matchedSignalId,
            timeframe = tfCode
        )
    }

    private fun formatPrice(v: Double): String = when {
        v >= 1000.0 -> String.format(Locale.US, "%.2f", v)
        v >= 1.0 -> String.format(Locale.US, "%.4f", v)
        else -> String.format(Locale.US, "%.6f", v)
    }

    private fun formatSignedUsd(v: Double): String {
        val sign = if (v >= 0.0) "+" else "-"
        return "$sign$${String.format(Locale.US, "%,.2f", abs(v))}"
    }
}
