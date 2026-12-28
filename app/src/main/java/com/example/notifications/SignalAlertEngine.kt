package com.example.notifications

import com.example.model.AlertPreferences
import com.example.model.AlertTriggerCondition
import com.example.model.AnalysisMode
import com.example.model.BotConfig
import com.example.model.ChartAnalysis
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracySignalState
import com.example.model.MarketFeedSource
import com.example.model.ReversalDirection
import com.example.model.ReversalLifecycleState
import com.example.model.ReversalRiskLevel
import com.example.model.SignalAlertCategory
import com.example.model.SignalAlertRule
import com.example.model.SignalDirection
import com.example.model.TriggeredAlertEvent
import com.example.ui.components.formatPrice
import java.util.Locale
import java.util.UUID

data class MissingAlertDataReport(
    val ruleId: String,
    val symbol: String,
    val timeframeCode: String,
    val reason: String
)

data class AlertEvaluationOutcome(
    val triggered: List<TriggeredAlertEvent>,
    val updatedCooldowns: Map<String, Long>,
    val missingDataReports: List<MissingAlertDataReport> = emptyList()
)

object SignalAlertEngine {

    /**
     * Evaluates analyzed charts against custom SignalAlertRules and automatic watchlist alerts.
     * Enforces strict (symbol, timeframe) isolation and High Accuracy CONFIRMED-only gating.
     */
    fun evaluateAnalyses(
        analyses: List<ChartAnalysis>,
        rules: List<SignalAlertRule>,
        alertPrefs: AlertPreferences,
        botConfig: BotConfig,
        lastFiredMap: Map<String, Long>,
        nowMillis: Long = System.currentTimeMillis()
    ): Pair<List<TriggeredAlertEvent>, Map<String, Long>> {
        val outcome = evaluateAnalysesDetailed(
            analyses = analyses,
            rules = rules,
            alertPrefs = alertPrefs,
            botConfig = botConfig,
            lastFiredMap = lastFiredMap,
            nowMillis = nowMillis
        )
        return outcome.triggered to outcome.updatedCooldowns
    }

    fun evaluateAnalysesDetailed(
        analyses: List<ChartAnalysis>,
        rules: List<SignalAlertRule>,
        alertPrefs: AlertPreferences,
        botConfig: BotConfig,
        lastFiredMap: Map<String, Long>,
        nowMillis: Long = System.currentTimeMillis()
    ): AlertEvaluationOutcome {
        if (!alertPrefs.notificationsEnabled) {
            return AlertEvaluationOutcome(emptyList(), lastFiredMap, emptyList())
        }

        val updatedCooldowns = lastFiredMap.toMutableMap()
        val triggered = mutableListOf<TriggeredAlertEvent>()
        val missingReports = mutableListOf<MissingAlertDataReport>()
        val cooldownMillis = alertPrefs.cooldownMinutes.coerceAtLeast(1) * 60_000L

        val analysisByKey = analyses.associateBy { "${it.symbol.trim().uppercase()}_${it.timeframe.code}" }

        // 1. Evaluate explicit custom rules with strict (symbol, timeframe) isolation
        for (rule in rules.filter { it.enabled }) {
            val normSymbol = rule.symbol.trim().uppercase()
            val analysis = analysisByKey["${normSymbol}_${rule.timeframeCode}"]
            if (analysis == null) {
                missingReports += MissingAlertDataReport(
                    ruleId = rule.id,
                    symbol = normSymbol,
                    timeframeCode = rule.timeframeCode,
                    reason = "Missing closed-candle data for $normSymbol (${rule.timeframeCode}) — no fallback timeframe substituted."
                )
                continue
            }

            val gate1Failed = analysis.highAccuracy?.gates?.firstOrNull { it.gateNumber == 1 }?.passed == false
            if (analysis.candles.size < 30 || gate1Failed) {
                missingReports += MissingAlertDataReport(
                    ruleId = rule.id,
                    symbol = normSymbol,
                    timeframeCode = rule.timeframeCode,
                    reason = "Insufficient or stale closed-candle history for $normSymbol (${rule.timeframeCode})."
                )
                continue
            }

            val isSpotFallback = analysis.ticker.feedSource == MarketFeedSource.BINANCE_VISION_MIRROR ||
                analysis.highAccuracy?.spotFallbackBlocked == true
            val isFuturesSignalRule = rule.condition == AlertTriggerCondition.STRONG_LONG ||
                rule.condition == AlertTriggerCondition.STRONG_SHORT ||
                rule.condition == AlertTriggerCondition.ANY_DIRECTIONAL
            if (isSpotFallback && isFuturesSignalRule) {
                missingReports += MissingAlertDataReport(
                    ruleId = rule.id,
                    symbol = normSymbol,
                    timeframeCode = rule.timeframeCode,
                    reason = "Futures signal alert paused for $normSymbol (${rule.timeframeCode}) while Spot mirror fallback is active."
                )
                continue
            }

            val ha = analysis.highAccuracy
            val matchedReason = checkCustomRuleMatch(rule, analysis) ?: continue
            val dedupeKey = "RULE_${rule.id}_${normSymbol}_${rule.timeframeCode}"
            val lastFired = updatedCooldowns[dedupeKey] ?: 0L
            if (nowMillis - lastFired < cooldownMillis) continue

            val ruleCandleKey = if (ha != null &&
                ha.signalState == HighAccuracySignalState.CONFIRMED &&
                ha.decision != HighAccuracyDecision.NO_TRADE &&
                isFuturesSignalRule
            ) {
                "RULE_CANDLE_${rule.id}_${normSymbol}_${rule.timeframeCode}_${ha.decision.name}"
            } else null
            if (ruleCandleKey != null && ha != null && updatedCooldowns[ruleCandleKey] == ha.candleConfirmationTimeMillis) {
                continue
            }

            updatedCooldowns[dedupeKey] = nowMillis
            if (ruleCandleKey != null && ha != null) {
                updatedCooldowns[ruleCandleKey] = ha.candleConfirmationTimeMillis
            }
            val title = buildString {
                append(rule.condition.label)
                append(" • ")
                append(analysis.symbol)
                append(" (")
                append(analysis.timeframe.label)
                append(")")
            }
            val stdPlan = analysis.tradePlan
            val closedAnchorPrice = analysis.candles.lastOrNull()?.close ?: analysis.ticker.lastPrice
            val planEntry = ha?.netTradePlan?.entryPrice
                ?: stdPlan?.entryPrice
                ?: closedAnchorPrice
            val planSl = ha?.netTradePlan?.stopLoss ?: stdPlan?.stopLoss ?: 0.0
            val planTp1 = ha?.netTradePlan?.takeProfit1 ?: stdPlan?.takeProfit1 ?: 0.0
            val effectiveConf = ha?.confluenceScore ?: analysis.confidencePct
            val dirName = when {
                ha?.decision == HighAccuracyDecision.CONFIRMED_LONG -> SignalDirection.STRONG_LONG.name
                ha?.decision == HighAccuracyDecision.CONFIRMED_SHORT -> SignalDirection.STRONG_SHORT.name
                ha?.decision == HighAccuracyDecision.NO_TRADE -> SignalDirection.NEUTRAL.name
                else -> analysis.direction.name
            }

            val alertCategory = when {
                isFuturesSignalRule -> SignalAlertCategory.ENTRY_SIGNAL
                else -> SignalAlertCategory.NORMAL_SIGNAL_UPDATE
            }
            if (analysis.isShadowMode || analysis.isDataPending) continue
            triggered += TriggeredAlertEvent(
                id = UUID.randomUUID().toString(),
                symbol = analysis.symbol,
                timeframeCode = analysis.timeframe.code,
                title = "[${analysis.engineId}] $title",
                message = matchedReason,
                directionName = dirName,
                triggerPrice = planEntry,
                stopLoss = planSl,
                takeProfit1 = planTp1,
                confidencePct = effectiveConf,
                triggeredAtMillis = nowMillis,
                signalId = ha?.signalId,
                alertCategory = alertCategory,
                signalVersion = ha?.signalVersion ?: 1,
                marketCategory = ha?.marketCategory ?: "Futures Perpetual",
                engineId = analysis.engineId,
                engineVersion = analysis.engineVersion,
                configurationVersion = analysis.configurationVersion,
                selectionRevision = analysis.selectionRevision
            )
        }

        // 2. Evaluate Watchlist Auto-Alerts when enabled
        if (alertPrefs.autoWatchlistAlerts) {
            val monitoredSet = botConfig.watchlist.map { it.trim().uppercase() }.toSet()
            for (analysis in analyses) {
                if (analysis.symbol.trim().uppercase() !in monitoredSet) continue
                // Never fire production alerts from Shadow Mode or DATA_PENDING analyses
                if (analysis.isShadowMode || analysis.isDataPending) continue
                // Never fire perpetual Futures watchlist alerts on Spot fallback data
                if (analysis.ticker.feedSource == MarketFeedSource.BINANCE_VISION_MIRROR) continue

                val ha = analysis.highAccuracy
                if (ha?.spotFallbackBlocked == true) continue

                if (botConfig.analysisMode == AnalysisMode.HIGH_ACCURACY && ha != null) {
                    run {
                        if (ha.signalState != HighAccuracySignalState.CONFIRMED) return@run
                        if (ha.decision == HighAccuracyDecision.NO_TRADE) return@run
                        val plan = ha.netTradePlan ?: return@run

                        val dirEnum = if (ha.decision == HighAccuracyDecision.CONFIRMED_LONG) {
                            SignalDirection.STRONG_LONG
                        } else {
                            SignalDirection.STRONG_SHORT
                        }
                        val dedupeKey = "AUTO_HA_${analysis.symbol}_${analysis.timeframe.code}_${ha.decision.name}"
                        val lastFired = updatedCooldowns[dedupeKey] ?: 0L
                        if (nowMillis - lastFired < cooldownMillis) return@run

                        val signalCandleKey = "AUTO_HA_CANDLE_${analysis.symbol}_${analysis.timeframe.code}_${ha.decision.name}"
                        if (updatedCooldowns[signalCandleKey] == ha.candleConfirmationTimeMillis) return@run

                        updatedCooldowns[dedupeKey] = nowMillis
                        updatedCooldowns[signalCandleKey] = ha.candleConfirmationTimeMillis
                        triggered += TriggeredAlertEvent(
                            id = UUID.randomUUID().toString(),
                            symbol = analysis.symbol,
                            timeframeCode = analysis.timeframe.code,
                            title = "[${analysis.engineId}] ${ha.decision.label} • ${analysis.symbol} (${analysis.timeframe.label}) • ${ha.confluenceScore}/100",
                            message = "${ha.signalQuality.label} • Net R:R ${String.format(Locale.US, "%.2f", plan.netRiskRewardTp2)}R at ${formatPrice(plan.entryPrice)}",
                            directionName = dirEnum.name,
                            triggerPrice = plan.entryPrice,
                            stopLoss = plan.stopLoss,
                            takeProfit1 = plan.takeProfit1,
                            confidencePct = ha.confluenceScore,
                            triggeredAtMillis = nowMillis,
                            signalId = ha.signalId,
                            alertCategory = SignalAlertCategory.ENTRY_SIGNAL,
                            signalVersion = ha.signalVersion,
                            marketCategory = ha.marketCategory,
                            engineId = analysis.engineId,
                            engineVersion = analysis.engineVersion,
                            configurationVersion = analysis.configurationVersion,
                            selectionRevision = analysis.selectionRevision
                        )
                    }
                } else {
                    run {
                        if (analysis.direction == SignalDirection.NEUTRAL) return@run
                        val plan = analysis.tradePlan ?: return@run
                        if (analysis.confidencePct < botConfig.minConfidencePct) return@run
                        if (alertPrefs.strongSignalsOnly &&
                            analysis.direction != SignalDirection.STRONG_LONG &&
                            analysis.direction != SignalDirection.STRONG_SHORT
                        ) {
                            return@run
                        }

                        val dedupeKey = "AUTO_${analysis.symbol}_${analysis.timeframe.code}_${analysis.direction.name}"
                        val lastFired = updatedCooldowns[dedupeKey] ?: 0L
                        if (nowMillis - lastFired < cooldownMillis) return@run

                        updatedCooldowns[dedupeKey] = nowMillis
                        val prefix = when (analysis.direction) {
                            SignalDirection.STRONG_LONG -> "STRONG LONG"
                            SignalDirection.LONG -> "LONG SIGNAL"
                            SignalDirection.STRONG_SHORT -> "STRONG SHORT"
                            SignalDirection.SHORT -> "SHORT SIGNAL"
                            SignalDirection.NEUTRAL -> "NEUTRAL"
                        }
                        val topFactor = analysis.factors.firstOrNull()?.title ?: analysis.marketRegime
                        triggered += TriggeredAlertEvent(
                            id = UUID.randomUUID().toString(),
                            symbol = analysis.symbol,
                            timeframeCode = analysis.timeframe.code,
                            title = "[${analysis.engineId}] $prefix • ${analysis.symbol} (${analysis.timeframe.label}) • ${analysis.confidencePct}%",
                            message = "$topFactor at ${formatPrice(plan.entryPrice)}",
                            directionName = analysis.direction.name,
                            triggerPrice = plan.entryPrice,
                            stopLoss = plan.stopLoss,
                            takeProfit1 = plan.takeProfit1,
                            confidencePct = analysis.confidencePct,
                            triggeredAtMillis = nowMillis,
                            alertCategory = SignalAlertCategory.ENTRY_SIGNAL,
                            engineId = analysis.engineId,
                            engineVersion = analysis.engineVersion,
                            configurationVersion = analysis.configurationVersion,
                            selectionRevision = analysis.selectionRevision
                        )
                    }
                }

                // 3. Step 4 Confirmed / Critical Reversal Alerts (bypass normal cooldown on confirmed structural reversal with strict candle dedupe)
                val reversal = ha?.institutionalAnalysis?.trendReversal
                if (reversal != null &&
                    reversal.reversalDirection != ReversalDirection.NONE &&
                    (reversal.lifecycleState == ReversalLifecycleState.REVERSAL_CONFIRMED ||
                        reversal.riskLevel == ReversalRiskLevel.CRITICAL ||
                        reversal.invalidationTriggered)
                ) {
                    val revDedupeKey = "AUTO_REV_${analysis.symbol}_${analysis.timeframe.code}_${reversal.reversalDirection.name}"
                    val revCandleKey = "${revDedupeKey}_CANDLE"
                    val lastRevFired = updatedCooldowns[revDedupeKey] ?: 0L
                    val candleTime = reversal.evaluatedAtCandleMillis
                    val sameCandleAlreadyNotified = candleTime > 0L && updatedCooldowns[revCandleKey] == candleTime
                    val isGenuineReversalEvent = reversal.lifecycleState == ReversalLifecycleState.REVERSAL_CONFIRMED ||
                        reversal.invalidationTriggered
                    val allowReversalFire = !sameCandleAlreadyNotified &&
                        (nowMillis - lastRevFired >= cooldownMillis || (isGenuineReversalEvent && candleTime > 0L && updatedCooldowns[revCandleKey] != candleTime))
                    if (allowReversalFire) {
                        updatedCooldowns[revDedupeKey] = nowMillis
                        if (candleTime > 0L) {
                            updatedCooldowns[revCandleKey] = candleTime
                        }
                        val dirEnum = if (reversal.reversalDirection == ReversalDirection.BULLISH_REVERSAL) {
                            SignalDirection.LONG
                        } else {
                            SignalDirection.SHORT
                        }
                        val refPrice = analysis.candles.lastOrNull()?.close ?: analysis.ticker.lastPrice
                        val invText = if (reversal.invalidationTriggered) " • Pending Setup Invalidated" else ""
                        val evidence = reversal.supportingEvidence.firstOrNull() ?: reversal.summary
                        val revCategory = when {
                            reversal.invalidationTriggered -> SignalAlertCategory.POSITION_INVALIDATION
                            reversal.lifecycleState == ReversalLifecycleState.REVERSAL_CONFIRMED -> SignalAlertCategory.CONFIRMED_REVERSAL
                            else -> SignalAlertCategory.EMERGENCY_RISK_WARNING
                        }
                        triggered += TriggeredAlertEvent(
                            id = UUID.randomUUID().toString(),
                            symbol = analysis.symbol,
                            timeframeCode = analysis.timeframe.code,
                            title = "[${analysis.engineId}] ${reversal.reversalDirection.label} • ${analysis.symbol} (${analysis.timeframe.label}) • ${reversal.reversalRiskScore}/100",
                            message = "${reversal.riskLevel.label}$invText — $evidence",
                            directionName = dirEnum.name,
                            triggerPrice = refPrice,
                            stopLoss = reversal.invalidationPrice ?: 0.0,
                            takeProfit1 = 0.0,
                            confidencePct = reversal.reversalRiskScore,
                            triggeredAtMillis = nowMillis,
                            signalId = ha.signalId,
                            alertCategory = revCategory,
                            signalVersion = ha.signalVersion,
                            marketCategory = ha.marketCategory,
                            engineId = analysis.engineId,
                            engineVersion = analysis.engineVersion,
                            configurationVersion = analysis.configurationVersion,
                            selectionRevision = analysis.selectionRevision
                        )
                    }
                }
            }
        }

        return AlertEvaluationOutcome(
            triggered = triggered,
            updatedCooldowns = updatedCooldowns,
            missingDataReports = missingReports
        )
    }

    private fun checkCustomRuleMatch(rule: SignalAlertRule, analysis: ChartAnalysis): String? {
        val price = analysis.ticker.lastPrice
        val rsi = analysis.latestRsi
        val ha = analysis.highAccuracy
        val isHighAcc = ha != null

        return when (rule.condition) {
            AlertTriggerCondition.STRONG_LONG -> {
                if (isHighAcc) {
                    if (!ha.spotFallbackBlocked &&
                        ha.signalState == HighAccuracySignalState.CONFIRMED &&
                        ha.decision == HighAccuracyDecision.CONFIRMED_LONG
                    ) {
                        "Confirmed High-Accuracy Long (${ha.confluenceScore}/100, ${ha.signalQuality.label})"
                    } else null
                } else if (analysis.direction == SignalDirection.STRONG_LONG &&
                    analysis.tradePlan != null &&
                    analysis.confidencePct >= rule.minConfidencePct
                ) {
                    "Strong Long (${analysis.confidencePct}% conf): ${analysis.factors.firstOrNull()?.title ?: "Bullish confluence"}"
                } else null
            }
            AlertTriggerCondition.STRONG_SHORT -> {
                if (isHighAcc) {
                    if (!ha.spotFallbackBlocked &&
                        ha.signalState == HighAccuracySignalState.CONFIRMED &&
                        ha.decision == HighAccuracyDecision.CONFIRMED_SHORT
                    ) {
                        "Confirmed High-Accuracy Short (${ha.confluenceScore}/100, ${ha.signalQuality.label})"
                    } else null
                } else if (analysis.direction == SignalDirection.STRONG_SHORT &&
                    analysis.tradePlan != null &&
                    analysis.confidencePct >= rule.minConfidencePct
                ) {
                    "Strong Short (${analysis.confidencePct}% conf): ${analysis.factors.firstOrNull()?.title ?: "Bearish confluence"}"
                } else null
            }
            AlertTriggerCondition.ANY_DIRECTIONAL -> {
                if (isHighAcc) {
                    if (!ha.spotFallbackBlocked &&
                        ha.signalState == HighAccuracySignalState.CONFIRMED &&
                        ha.decision != HighAccuracyDecision.NO_TRADE
                    ) {
                        "${ha.decision.label} (${ha.confluenceScore}/100, ${ha.signalQuality.label})"
                    } else null
                } else if (analysis.direction != SignalDirection.NEUTRAL &&
                    analysis.tradePlan != null &&
                    analysis.confidencePct >= rule.minConfidencePct
                ) {
                    "${analysis.direction.label} (${analysis.confidencePct}% conf): ${analysis.factors.firstOrNull()?.title ?: analysis.marketRegime}"
                } else null
            }
            AlertTriggerCondition.RSI_OVERSOLD -> {
                if (rsi < 30.0) {
                    "RSI(14) dropped to ${String.format(Locale.US, "%.1f", rsi)} (Oversold < 30)"
                } else null
            }
            AlertTriggerCondition.RSI_OVERBOUGHT -> {
                if (rsi > 70.0) {
                    "RSI(14) surged to ${String.format(Locale.US, "%.1f", rsi)} (Overbought > 70)"
                } else null
            }
            AlertTriggerCondition.PRICE_ABOVE -> {
                val target = rule.targetPrice
                if (target != null && price >= target) {
                    "Price ${formatPrice(price)} crossed above target ${formatPrice(target)}"
                } else null
            }
            AlertTriggerCondition.PRICE_BELOW -> {
                val target = rule.targetPrice
                if (target != null && price <= target) {
                    "Price ${formatPrice(price)} dropped below target ${formatPrice(target)}"
                } else null
            }
        }
    }
}
