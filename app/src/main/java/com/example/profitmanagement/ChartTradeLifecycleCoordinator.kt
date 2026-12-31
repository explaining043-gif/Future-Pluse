package com.example.profitmanagement

import com.example.model.ChartAnalysis
import com.example.model.ChartLiveTradeRecord
import com.example.model.ExchangeVerifiedPositionSnapshot
import com.example.model.ManagedPositionItem
import com.example.model.MonitoredPositionState
import com.example.model.ProfitExitAction
import com.example.model.TakeProfitStageStatus
import com.example.model.TargetExecutionStatus

/**
 * Clean bridge translating existing cloud ManagedPositionItem, live MonitoredPositionState,
 * and ChartAnalysis (Adaptive Trend / Reversal / MTF) into the Chart Bot Live Trade Companion state.
 *
 * Strictly reuses existing engines — zero duplicate tracking or order-submission logic.
 */
object ChartTradeLifecycleCoordinator {

    fun matchCloudPosition(
        symbol: String,
        side: String,
        preferredExchange: String? = null,
        openPositions: List<ManagedPositionItem>,
        allPositions: List<ManagedPositionItem> = openPositions,
        positionKey: String? = null
    ): ManagedPositionItem? {
        if (!positionKey.isNullOrBlank()) {
            allPositions.firstOrNull { it.positionKey == positionKey }?.let { return it }
        }
        val cleanSym = symbol.trim().uppercase()
        val cleanSide = side.trim().uppercase()
        val candidates = openPositions.filter {
            it.symbol.equals(cleanSym, ignoreCase = true) &&
                it.side.equals(cleanSide, ignoreCase = true)
        }
        if (candidates.isEmpty()) return null
        if (!preferredExchange.isNullOrBlank()) {
            candidates.firstOrNull { it.exchange.name.equals(preferredExchange, ignoreCase = true) }?.let { return it }
        }
        return candidates.first()
    }

    fun matchMonitoredPosition(
        symbol: String,
        side: String,
        activePositions: List<MonitoredPositionState>,
        closedPositions: List<MonitoredPositionState> = emptyList(),
        positionKey: String? = null
    ): MonitoredPositionState? {
        if (!positionKey.isNullOrBlank()) {
            (activePositions + closedPositions).firstOrNull { it.positionKey == positionKey }?.let { return it }
        }
        val cleanSym = symbol.trim().uppercase()
        val cleanSide = side.trim().uppercase()
        return activePositions.firstOrNull {
            it.symbol.equals(cleanSym, ignoreCase = true) &&
                it.side.name.equals(cleanSide, ignoreCase = true)
        }
    }

    fun fromCloudManagedPosition(
        item: ManagedPositionItem,
        monitored: MonitoredPositionState? = null,
        nowMs: Long = System.currentTimeMillis()
    ): ExchangeVerifiedPositionSnapshot {
        val aiRec = when {
            !item.lastAiAction.isNullOrBlank() -> normalizeAiRecommendation(item.lastAiAction)
            monitored != null -> mapProfitExitAction(monitored.exitDecision.primaryAction)
            else -> "HOLD"
        }
        val aiExp = item.lastAiSummary?.takeIf { it.isNotBlank() }
            ?: item.trendSummary?.takeIf { it.isNotBlank() }
            ?: monitored?.exitDecision?.explanation
            ?: "Exchange position synchronized. Monitoring trend and reversal evidence."

        val protectionStatus = when {
            item.profitLockActive -> "PROFIT LOCK ACTIVE"
            item.breakEvenActivated -> "BREAK-EVEN ACTIVE"
            item.trailingStopPrice != null && item.trailingStopPrice > 0.0 -> "TRAILING SL ACTIVE"
            item.slConfirmed && (item.exchangeStopLoss ?: 0.0) > 0.0 -> "SL CONFIRMED"
            item.exchangeStopLoss != null && item.exchangeStopLoss > 0.0 -> "SL SET"
            else -> "SL MISSING"
        }

        val openOrders = (if ((item.exchangeStopLoss ?: 0.0) > 0.0) 1 else 0) +
            (if ((item.exchangeTakeProfit ?: 0.0) > 0.0) 1 else 0)

        val resolvedTrendLifecycle = monitored?.trendHealth?.momentumState?.takeIf { it.isNotBlank() }
            ?: item.trendBias?.takeIf { it.isNotBlank() }
            ?: item.reversalState?.takeIf { it.isNotBlank() && !it.equals("NONE", true) }
            ?: item.smartState?.takeIf { it.isNotBlank() }
        val resolvedRegime = monitored?.trendHealth?.volatilityRegime?.takeIf { it.isNotBlank() }
            ?: item.activeScenario?.takeIf { it.isNotBlank() }
        val resolvedMtf = monitored?.trendHealth?.timeframeConditions
            ?.takeIf { it.isNotEmpty() }
            ?.let { conds ->
                val aligned = conds.count { it.isAlignedWithPosition }
                "MTF $aligned/${conds.size} aligned"
            } ?: item.trendSummary?.takeIf { it.isNotBlank() }?.take(48)

        return ExchangeVerifiedPositionSnapshot(
            positionKey = item.positionKey,
            exchange = item.exchange.name,
            environment = item.environment.label,
            symbol = item.symbol.uppercase(),
            side = item.side.uppercase(),
            marginMode = item.positionMode,
            leverage = item.leverage.coerceAtLeast(1.0),
            actualEntryPrice = item.entryPrice,
            markPrice = if (item.markPrice > 0.0) item.markPrice else item.entryPrice,
            originalQuantity = item.originalAuthorizedQty.takeIf { it > 0.0 } ?: item.confirmedRemainingQty,
            remainingQuantity = item.confirmedRemainingQty.coerceAtLeast(0.0),
            executedPartialQty = item.executedPartialQty.coerceAtLeast(0.0),
            unrealizedPnlUsd = item.unrealizedPnlUsd,
            realizedPnlUsd = item.realizedPnlUsd,
            feesUsd = monitored?.metrics?.estimatedExitFeeUsd,
            fundingUsd = monitored?.metrics?.estimatedFundingCostUsd,
            currentStopLoss = item.exchangeStopLoss,
            tp1Completed = item.tp1Completed,
            tp1ExecutedQty = item.tp1ExecutedQty,
            tp2Completed = item.tp2Completed,
            tp2ExecutedQty = item.tp2ExecutedQty,
            tp3Completed = item.tp3Completed,
            tp3ExecutedQty = item.tp3ExecutedQty,
            isClosed = !item.isOpen,
            openOrdersCount = openOrders,
            exchangeSyncStatus = item.syncStatus.uppercase(),
            autoManageEnabled = item.autoManageEnabled,
            permissionMode = item.permissions.modeDisplayName,
            profitProtectionStatus = protectionStatus,
            aiRecommendation = aiRec,
            aiExplanation = aiExp,
            trendStrength = item.trendStrength ?: monitored?.trendHealth?.trendStrengthScore?.toDouble(),
            reversalRisk = item.reversalRisk ?: monitored?.reversalAssessment?.reversalRiskScore?.toDouble(),
            trendLifecycle = resolvedTrendLifecycle,
            marketRegime = resolvedRegime,
            mtfSummary = resolvedMtf,
            syncedAtMs = item.lastReconciledAtMs ?: nowMs
        )
    }

    fun fromMonitoredExchangePosition(
        pos: MonitoredPositionState,
        exchangeLabel: String,
        environmentLabel: String,
        nowMs: Long = System.currentTimeMillis()
    ): ExchangeVerifiedPositionSnapshot {
        val isClosed = pos.snapshot.size <= 0.0 ||
            pos.lifecycleState.name.contains("CLOSED", ignoreCase = true)
        val tp2Done = pos.targets.firstOrNull { it.tpIndex == 2 }?.status == TargetExecutionStatus.PARTIALLY_BOOKED_CONFIRMED
        val tp3Done = pos.targets.firstOrNull { it.tpIndex == 3 }?.status == TargetExecutionStatus.PARTIALLY_BOOKED_CONFIRMED
        val protectionStatus = when {
            pos.structuralProtection?.riskSummary?.contains("LOCK", true) == true -> "PROFIT LOCK ACTIVE"
            pos.breakEvenAdvice?.isAlreadyProtectedAtBreakEven == true -> "BREAK-EVEN ACTIVE"
            pos.breakEvenAdvice?.isTriggered == true -> "BREAK-EVEN ADVISED"
            pos.trailingStopAdvice?.shouldTightenExchangeSl == true -> "TRAILING ADVISED"
            pos.snapshot.exchangeStopLoss != null -> "SL SET"
            else -> "SL MISSING"
        }
        val mtf = pos.trendHealth?.timeframeConditions
            ?.takeIf { it.isNotEmpty() }
            ?.let { conds ->
                val aligned = conds.count { it.isAlignedWithPosition }
                "MTF $aligned/${conds.size} aligned"
            }
        return ExchangeVerifiedPositionSnapshot(
            positionKey = pos.positionKey,
            exchange = exchangeLabel.uppercase(),
            environment = environmentLabel.uppercase(),
            symbol = pos.symbol.uppercase(),
            side = pos.side.name.uppercase(),
            marginMode = if (pos.snapshot.tradeMode == 1) "ISOLATED" else "CROSS",
            leverage = pos.snapshot.leverage.coerceAtLeast(1.0),
            actualEntryPrice = pos.snapshot.avgEntryPrice,
            markPrice = pos.snapshot.effectiveMarketPrice,
            originalQuantity = pos.initialQuantity,
            remainingQuantity = pos.snapshot.size.coerceAtLeast(0.0),
            executedPartialQty = pos.executedPartialQtyTotal.coerceAtLeast(0.0),
            unrealizedPnlUsd = pos.metrics.grossUnrealizedPnlUsd,
            realizedPnlUsd = pos.accumulatedRealizedPnlUsd,
            feesUsd = pos.metrics.estimatedExitFeeUsd,
            fundingUsd = pos.metrics.estimatedFundingCostUsd,
            currentStopLoss = pos.snapshot.exchangeStopLoss,
            tp1Completed = pos.tp1Completed,
            tp1ExecutedQty = pos.tp1ExecutedQty,
            tp2Completed = tp2Done,
            tp2ExecutedQty = 0.0,
            tp3Completed = tp3Done,
            tp3ExecutedQty = 0.0,
            isClosed = isClosed,
            openOrdersCount = if (pos.snapshot.exchangeStopLoss != null) 1 else 0,
            exchangeSyncStatus = if (pos.isExchangeConnected) "VERIFIED" else "STALE",
            autoManageEnabled = false,
            permissionMode = "ADVISORY ONLY",
            profitProtectionStatus = protectionStatus,
            aiRecommendation = mapProfitExitAction(pos.exitDecision.primaryAction),
            aiExplanation = pos.exitDecision.explanation,
            trendStrength = pos.trendHealth?.trendStrengthScore?.toDouble(),
            reversalRisk = pos.reversalAssessment?.reversalRiskScore?.toDouble(),
            trendLifecycle = pos.trendHealth?.momentumState?.takeIf { it.isNotBlank() },
            marketRegime = pos.trendHealth?.volatilityRegime?.takeIf { it.isNotBlank() },
            mtfSummary = mtf,
            syncedAtMs = nowMs
        )
    }

    fun enrichWithContinuousChartAnalysis(
        record: ChartLiveTradeRecord,
        analysis: ChartAnalysis?,
        monitored: MonitoredPositionState?
    ): ChartLiveTradeRecord {
        if (analysis == null && monitored == null) return record
        val adaptive = analysis?.highAccuracy?.adaptiveReport
        val trendStage = adaptive?.lifecycleReport?.stage?.label?.takeIf { it.isNotBlank() }
            ?: adaptive?.lifecycleReport?.summary?.takeIf { it.isNotBlank() }?.take(28)
            ?: monitored?.trendHealth?.momentumState?.takeIf { it.isNotBlank() }
            ?: monitored?.trendHealth?.summary?.takeIf { it.isNotBlank() }?.take(28)
            ?: analysis?.marketRegime?.takeIf { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }?.take(28)
            ?: record.trendLifecycle
        val regime = adaptive?.regime?.name?.replace("_", " ")
            ?: analysis?.marketRegime?.takeIf { it.isNotBlank() }
            ?: monitored?.trendHealth?.volatilityRegime?.takeIf { it.isNotBlank() }
            ?: record.marketRegime
        val mtfSummary = monitored?.trendHealth?.timeframeConditions
            ?.takeIf { it.isNotEmpty() }
            ?.let { conds ->
                val aligned = conds.count { it.isAlignedWithPosition }
                "MTF $aligned/${conds.size} aligned"
            } ?: analysis?.highAccuracy?.explainableReport?.mtfReport?.summary
            ?: record.mtfSummary

        val evidence = buildList {
            monitored?.exitDecision?.evidenceBullets?.take(3)?.forEach { add(it) }
            if (isEmpty() && analysis != null) {
                add("Regime: ${analysis.marketRegime} (${analysis.confidencePct}% evidence)")
                adaptive?.summary?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }

        // Update TP legs to TRIGGERED (NEVER FULLY_FILLED!) only when price touched without verified fill
        val livePrice = analysis?.ticker?.lastPrice?.takeIf { it > 0.0 } ?: record.currentPrice
        val isLong = record.side.equals("LONG", ignoreCase = true)
        val legsWithTouchHint = record.tpLegs.map { leg ->
            val touched = leg.status == TakeProfitStageStatus.PENDING && livePrice > 0.0 &&
                if (isLong) livePrice >= leg.targetPrice else livePrice <= leg.targetPrice
            if (touched) leg.copy(status = TakeProfitStageStatus.TRIGGERED) else leg
        }

        return record.copy(
            currentPrice = if (livePrice > 0.0) livePrice else record.currentPrice,
            trendLifecycle = trendStage,
            marketRegime = regime,
            mtfSummary = mtfSummary,
            trendStrength = monitored?.trendHealth?.trendStrengthScore?.toDouble()
                ?: adaptive?.trendStrength?.toDouble()
                ?: analysis?.confidencePct?.toDouble()
                ?: record.trendStrength,
            reversalRisk = monitored?.reversalAssessment?.reversalRiskScore?.toDouble()
                ?: record.reversalRisk,
            aiRecommendation = monitored?.exitDecision?.primaryAction?.let { mapProfitExitAction(it) }
                ?: record.aiRecommendation,
            aiExplanation = monitored?.exitDecision?.explanation?.takeIf { it.isNotBlank() }
                ?: record.aiExplanation,
            aiEvidence = if (evidence.isNotEmpty()) evidence else record.aiEvidence,
            tpLegs = legsWithTouchHint
        )
    }

    private fun normalizeAiRecommendation(raw: String): String {
        val up = raw.trim().uppercase()
        return when {
            up.contains("FULL_EXIT") || up.contains("CLOSE_REMAINING") || up == "EXIT" -> "EXIT"
            up.contains("PARTIAL") || up.contains("REDUCE") || up.contains("TP") -> "PARTIAL CLOSE"
            up.contains("SL") || up.contains("BREAK_EVEN") || up.contains("TRAIL") -> "MOVE SL"
            else -> "HOLD"
        }
    }

    private fun mapProfitExitAction(action: ProfitExitAction): String {
        val name = action.name.uppercase()
        return when {
            name.contains("EXIT") || name.contains("CLOSE_ALL") || name.contains("INVALIDAT") -> "EXIT"
            name.contains("PARTIAL") || name.contains("BOOK") || name.contains("REDUCE") -> "PARTIAL CLOSE"
            name.contains("STOP") || name.contains("BREAK_EVEN") || name.contains("TRAIL") || name.contains("PROTECT") -> "MOVE SL"
            else -> "HOLD"
        }
    }
}
