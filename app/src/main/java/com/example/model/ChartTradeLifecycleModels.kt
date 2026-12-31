package com.example.model

/**
 * Persistent state machine & models for the Chart Bot In-Place Live Trade Lifecycle.
 *
 * Strictly reuses existing exchange sync (AutoManagementRepository / ManagedPositionItem)
 * and Adaptive Trend / Profit Protection outputs (MonitoredPositionState / ChartAnalysis).
 *
 * Core safety invariants:
 * - Tapping ENTER TRADE NEVER submits a new entry order.
 * - A trade is NEVER marked ACTIVE_MONITORING until a real exchange position is verified.
 * - TP stages are marked FULLY_FILLED ONLY from verified exchange executed quantity (never price touch alone).
 * - Resetting/archiving is BLOCKED while any verified residual exchange position remains open.
 * - Archived trades are preserved permanently across resets.
 */
enum class ChartTradeLifecycleState(val label: String) {
    SIGNAL_READY("SIGNAL READY"),
    ENTER_TRADE("ENTER TRADE"),
    POSITION_SYNC_PENDING("SYNCING POSITION"),
    ACTIVE_MONITORING("ACTIVE TRADE · LIVE MONITORING"),
    TP_PARTIAL("PARTIAL TP EXECUTED"),
    EXIT_READY("EXIT READY"),
    EXIT_CONFIRMATION("EXIT CONFIRMATION"),
    EXCHANGE_POSITION_CLOSED("POSITION CLOSED"),
    TRADE_ARCHIVED("ARCHIVED"),
    RESET_TO_SIGNAL_ANALYSIS("RESETTING"),
    SYNC_ERROR("SYNC ERROR")
}

enum class TakeProfitStageStatus(val label: String) {
    PENDING("Pending"),
    TRIGGERED("Triggered"),
    PARTIALLY_FILLED("Partially Filled"),
    FULLY_FILLED("Fully Filled"),
    FAILED("Failed"),
    CANCELLED("Cancelled")
}

data class TakeProfitLegState(
    val stage: String, // "TP1", "TP2", "TP3"
    val targetPrice: Double,
    val status: TakeProfitStageStatus = TakeProfitStageStatus.PENDING,
    val executedQty: Double = 0.0,
    val realizedPnlUsd: Double = 0.0,
    val verifiedByExchange: Boolean = false,
    val updatedAtMs: Long = 0L
)

data class ChartTradeLifecycleEvent(
    val id: String,
    val timestampMs: Long,
    val state: ChartTradeLifecycleState,
    val title: String,
    val detail: String
)

data class ChartLiveTradeRecord(
    val lifecycleId: String,
    val positionKey: String? = null,
    val matchedSignalId: String? = null,
    val state: ChartTradeLifecycleState = ChartTradeLifecycleState.SIGNAL_READY,
    val exchange: String = "BYBIT",
    val environment: String = "TESTNET",
    val symbol: String,
    val side: String, // "LONG" | "SHORT"
    val timeframeCode: String = "15m",
    val marginMode: String = "ISOLATED",
    val leverage: Double = 1.0,
    val plannedEntryPrice: Double = 0.0,
    val actualEntryPrice: Double = 0.0,
    val currentPrice: Double = 0.0,
    val originalQuantity: Double = 0.0,
    val remainingQuantity: Double = 0.0,
    val executedPartialQty: Double = 0.0,
    val unrealizedPnlUsd: Double = 0.0,
    val realizedPnlUsd: Double = 0.0,
    val feesUsd: Double? = null,
    val fundingUsd: Double? = null,
    val netPnlUsd: Double = 0.0,
    val currentStopLoss: Double? = null,
    val initialStopLoss: Double? = null,
    val tpLegs: List<TakeProfitLegState> = emptyList(),
    // Continuous AI Analysis fields (fed by existing Adaptive Trend / Profit Protection / Arbitration)
    val trendLifecycle: String = "Unknown",
    val trendStrength: Double? = null,
    val reversalRisk: Double? = null,
    val marketRegime: String = "Unknown",
    val mtfSummary: String = "Pending MTF sync",
    val aiRecommendation: String = "HOLD", // HOLD | PARTIAL CLOSE | MOVE SL | EXIT
    val aiExplanation: String = "Awaiting verified exchange synchronization.",
    val aiEvidence: List<String> = emptyList(),
    val profitProtectionStatus: String = "MONITORING",
    val exchangeSyncStatus: String = "PENDING", // VERIFIED | STALE | DISCONNECTED | ERROR | PENDING
    val autoManagementStatus: String = "OFF", // ON | OFF
    val permissionMode: String = "ADVISORY ONLY",
    val residualPositionWarning: String? = null,
    val openOrdersCount: Int = 0,
    val errorMessage: String? = null,
    val outcome: String? = null,
    val events: List<ChartTradeLifecycleEvent> = emptyList(),
    val enteredAtMs: Long = 0L,
    val lastSyncedAtMs: Long = 0L,
    val closedAtMs: Long? = null
) {
    val isLiveOpen: Boolean
        get() = state in setOf(
            ChartTradeLifecycleState.ACTIVE_MONITORING,
            ChartTradeLifecycleState.TP_PARTIAL,
            ChartTradeLifecycleState.EXIT_READY,
            ChartTradeLifecycleState.EXIT_CONFIRMATION
        )

    val allConfiguredTpsCompleted: Boolean
        get() = tpLegs.isNotEmpty() && tpLegs.all { it.status == TakeProfitStageStatus.FULLY_FILLED }

    val hasAnyTpFill: Boolean
        get() = tpLegs.any {
            it.status == TakeProfitStageStatus.PARTIALLY_FILLED ||
                it.status == TakeProfitStageStatus.FULLY_FILLED
        }
}

data class ArchivedChartTradeRecord(
    val lifecycleId: String,
    val positionKey: String?,
    val matchedSignalId: String?,
    val exchange: String,
    val environment: String,
    val symbol: String,
    val side: String,
    val leverage: Double,
    val actualEntryPrice: Double,
    val exitPrice: Double,
    val originalQuantity: Double,
    val realizedPnlUsd: Double,
    val feesUsd: Double?,
    val fundingUsd: Double?,
    val netPnlUsd: Double,
    val finalAiRecommendation: String,
    val finalAiExplanation: String,
    val tpLegs: List<TakeProfitLegState>,
    val initialStopLoss: Double?,
    val finalStopLoss: Double?,
    val outcome: String, // "WIN" | "LOSS" | "BREAKEVEN" | "CLOSED"
    val events: List<ChartTradeLifecycleEvent>,
    val enteredAtMs: Long,
    val closedAtMs: Long
)

data class ChartTradeLifecycleSnapshot(
    val activeTrade: ChartLiveTradeRecord? = null,
    val activeTradesBySymbol: Map<String, ChartLiveTradeRecord> = emptyMap(),
    val archivedTrades: List<ArchivedChartTradeRecord> = emptyList(),
    val lastUpdatedMs: Long = 0L
) {
    fun tradeForSymbol(symbol: String): ChartLiveTradeRecord? {
        val clean = symbol.trim().uppercase()
        if (clean.isBlank()) return null
        return activeTradesBySymbol[clean]
            ?: activeTrade?.takeIf { it.symbol.equals(clean, ignoreCase = true) }
    }

    fun allActiveTrades(): List<ChartLiveTradeRecord> {
        val merged = linkedMapOf<String, ChartLiveTradeRecord>()
        activeTrade?.let { merged[it.symbol.trim().uppercase()] = it }
        activeTradesBySymbol.forEach { (key, value) ->
            val clean = key.trim().uppercase().ifBlank { value.symbol.trim().uppercase() }
            merged[clean] = value
        }
        return merged.values.toList()
    }

    fun withTradeForSymbol(record: ChartLiveTradeRecord, nowMs: Long = System.currentTimeMillis()): ChartTradeLifecycleSnapshot {
        val clean = record.symbol.trim().uppercase()
        val updatedMap = LinkedHashMap<String, ChartLiveTradeRecord>()
        activeTrade?.let {
            val legacyKey = it.symbol.trim().uppercase()
            if (legacyKey.isNotBlank() && legacyKey != clean) {
                updatedMap[legacyKey] = it
            }
        }
        activeTradesBySymbol.forEach { (k, v) ->
            val kNorm = k.trim().uppercase().ifBlank { v.symbol.trim().uppercase() }
            if (kNorm.isNotBlank()) updatedMap[kNorm] = v
        }
        updatedMap[clean] = record.copy(symbol = clean)
        return copy(
            activeTrade = record.copy(symbol = clean),
            activeTradesBySymbol = updatedMap,
            lastUpdatedMs = nowMs
        )
    }

    fun withoutSymbol(symbol: String, nowMs: Long = System.currentTimeMillis()): ChartTradeLifecycleSnapshot {
        val clean = symbol.trim().uppercase()
        val updatedMap = LinkedHashMap<String, ChartLiveTradeRecord>()
        activeTrade?.let {
            val legacyKey = it.symbol.trim().uppercase()
            if (legacyKey.isNotBlank() && legacyKey != clean) {
                updatedMap[legacyKey] = it
            }
        }
        activeTradesBySymbol.forEach { (k, v) ->
            val kNorm = k.trim().uppercase().ifBlank { v.symbol.trim().uppercase() }
            if (kNorm.isNotBlank() && kNorm != clean) {
                updatedMap[kNorm] = v
            }
        }
        val nextActive = if (activeTrade?.symbol?.equals(clean, ignoreCase = true) == false) {
            activeTrade
        } else {
            updatedMap.values.firstOrNull()
        }
        return copy(
            activeTrade = nextActive,
            activeTradesBySymbol = updatedMap,
            lastUpdatedMs = nowMs
        )
    }
}

data class ExchangeVerifiedPositionSnapshot(
    val positionKey: String,
    val exchange: String,
    val environment: String,
    val symbol: String,
    val side: String,
    val marginMode: String = "ISOLATED",
    val leverage: Double,
    val actualEntryPrice: Double,
    val markPrice: Double,
    val originalQuantity: Double,
    val remainingQuantity: Double,
    val executedPartialQty: Double,
    val unrealizedPnlUsd: Double,
    val realizedPnlUsd: Double,
    val feesUsd: Double? = null,
    val fundingUsd: Double? = null,
    val currentStopLoss: Double? = null,
    val tp1Completed: Boolean = false,
    val tp1ExecutedQty: Double = 0.0,
    val tp2Completed: Boolean = false,
    val tp2ExecutedQty: Double = 0.0,
    val tp3Completed: Boolean = false,
    val tp3ExecutedQty: Double = 0.0,
    val isClosed: Boolean = false,
    val openOrdersCount: Int = 0,
    val exchangeSyncStatus: String = "VERIFIED",
    val autoManageEnabled: Boolean = false,
    val permissionMode: String = "ADVISORY ONLY",
    val profitProtectionStatus: String? = null,
    val aiRecommendation: String? = null,
    val aiExplanation: String? = null,
    val trendStrength: Double? = null,
    val reversalRisk: Double? = null,
    val trendLifecycle: String? = null,
    val marketRegime: String? = null,
    val mtfSummary: String? = null,
    val syncedAtMs: Long = System.currentTimeMillis()
)

object ChartTradeLifecycleMachine {

    fun beginEnterTrade(
        current: ChartLiveTradeRecord?,
        lifecycleId: String,
        symbol: String,
        side: String,
        exchange: String,
        environment: String,
        timeframeCode: String,
        matchedSignalId: String?,
        plannedEntryPrice: Double,
        stopLoss: Double?,
        tp1: Double?,
        tp2: Double?,
        tp3: Double?,
        nowMs: Long
    ): Result<ChartLiveTradeRecord> {
        if (current != null && current.isLiveOpen) {
            return Result.failure(
                IllegalStateException("An active trade (${current.symbol} ${current.side}) is already being managed. Complete or exit it before entering a new trade.")
            )
        }
        if (current != null && current.state == ChartTradeLifecycleState.POSITION_SYNC_PENDING) {
            return Result.failure(
                IllegalStateException("Exchange position synchronization is already in progress for ${current.symbol}.")
            )
        }
        val legs = buildList {
            tp1?.takeIf { it.isFinite() && it > 0.0 }?.let { add(TakeProfitLegState("TP1", it, updatedAtMs = nowMs)) }
            tp2?.takeIf { it.isFinite() && it > 0.0 }?.let { add(TakeProfitLegState("TP2", it, updatedAtMs = nowMs)) }
            tp3?.takeIf { it.isFinite() && it > 0.0 }?.let { add(TakeProfitLegState("TP3", it, updatedAtMs = nowMs)) }
        }
        val record = ChartLiveTradeRecord(
            lifecycleId = lifecycleId,
            matchedSignalId = matchedSignalId,
            state = ChartTradeLifecycleState.POSITION_SYNC_PENDING,
            exchange = exchange.uppercase(),
            environment = environment.uppercase(),
            symbol = symbol.trim().uppercase(),
            side = side.trim().uppercase(),
            timeframeCode = timeframeCode,
            plannedEntryPrice = plannedEntryPrice,
            actualEntryPrice = 0.0,
            currentPrice = plannedEntryPrice,
            initialStopLoss = stopLoss?.takeIf { it.isFinite() && it > 0.0 },
            currentStopLoss = stopLoss?.takeIf { it.isFinite() && it > 0.0 },
            tpLegs = legs,
            exchangeSyncStatus = "PENDING",
            events = listOf(
                ChartTradeLifecycleEvent(
                    id = "enter_$nowMs",
                    timestampMs = nowMs,
                    state = ChartTradeLifecycleState.ENTER_TRADE,
                    title = "ENTER TRADE confirmed",
                    detail = "User confirmed manual entry on ${exchange.uppercase()} for ${symbol.uppercase()} ${side.uppercase()}. Verifying actual exchange position (no entry order submitted)."
                )
            ),
            enteredAtMs = nowMs,
            lastSyncedAtMs = nowMs
        )
        return Result.success(record)
    }

    fun applyVerifiedExchangeSync(
        current: ChartLiveTradeRecord,
        exchangePos: ExchangeVerifiedPositionSnapshot,
        nowMs: Long
    ): ChartLiveTradeRecord {
        val updatedLegs = current.tpLegs.map { leg ->
            when (leg.stage.uppercase()) {
                "TP1" -> updateTpLegFromExchange(leg, exchangePos.tp1Completed, exchangePos.tp1ExecutedQty, nowMs)
                "TP2" -> updateTpLegFromExchange(leg, exchangePos.tp2Completed, exchangePos.tp2ExecutedQty, nowMs)
                "TP3" -> updateTpLegFromExchange(leg, exchangePos.tp3Completed, exchangePos.tp3ExecutedQty, nowMs)
                else -> leg
            }
        }
        val allTpsDone = updatedLegs.isNotEmpty() && updatedLegs.all { it.status == TakeProfitStageStatus.FULLY_FILLED }
        val anyTpFilled = updatedLegs.any {
            it.status == TakeProfitStageStatus.FULLY_FILLED || it.status == TakeProfitStageStatus.PARTIALLY_FILLED
        } || exchangePos.executedPartialQty > 0.0

        val nextState = when {
            exchangePos.isClosed || exchangePos.remainingQuantity <= 0.0 ->
                ChartTradeLifecycleState.EXCHANGE_POSITION_CLOSED
            current.state == ChartTradeLifecycleState.EXIT_CONFIRMATION && exchangePos.remainingQuantity > 0.0 ->
                ChartTradeLifecycleState.EXIT_CONFIRMATION
            allTpsDone ->
                ChartTradeLifecycleState.EXIT_READY
            anyTpFilled ->
                ChartTradeLifecycleState.TP_PARTIAL
            else ->
                ChartTradeLifecycleState.ACTIVE_MONITORING
        }

        val totalFees = (exchangePos.feesUsd ?: 0.0) + (exchangePos.fundingUsd ?: 0.0)
        val netPnl = exchangePos.unrealizedPnlUsd + exchangePos.realizedPnlUsd - totalFees

        val newEvents = current.events.toMutableList()
        if (current.state != nextState && newEvents.lastOrNull()?.state != nextState) {
            newEvents.add(
                ChartTradeLifecycleEvent(
                    id = "sync_${nextState.name}_$nowMs",
                    timestampMs = nowMs,
                    state = nextState,
                    title = when (nextState) {
                        ChartTradeLifecycleState.ACTIVE_MONITORING -> "Exchange position verified"
                        ChartTradeLifecycleState.TP_PARTIAL -> "Partial TP fill verified"
                        ChartTradeLifecycleState.EXIT_READY -> "All TP targets completed — ready to exit"
                        ChartTradeLifecycleState.EXCHANGE_POSITION_CLOSED -> "Exchange position confirmed closed"
                        else -> "Position state updated"
                    },
                    detail = "${exchangePos.exchange} ${exchangePos.symbol}: qty=${exchangePos.remainingQuantity}, entry=${exchangePos.actualEntryPrice}, realized=$${"%.2f".format(exchangePos.realizedPnlUsd)}"
                )
            )
        }

        val resolvedSl = if (exchangePos.exchangeSyncStatus.equals("VERIFIED", ignoreCase = true) ||
            exchangePos.profitProtectionStatus.equals("SL MISSING", ignoreCase = true)
        ) {
            exchangePos.currentStopLoss
        } else {
            exchangePos.currentStopLoss ?: current.currentStopLoss
        }

        return current.copy(
            positionKey = exchangePos.positionKey,
            state = nextState,
            exchange = exchangePos.exchange.uppercase(),
            environment = exchangePos.environment.uppercase(),
            symbol = exchangePos.symbol.uppercase(),
            side = exchangePos.side.uppercase(),
            marginMode = exchangePos.marginMode,
            leverage = exchangePos.leverage,
            actualEntryPrice = exchangePos.actualEntryPrice,
            currentPrice = exchangePos.markPrice,
            originalQuantity = maxOf(current.originalQuantity, exchangePos.originalQuantity, exchangePos.remainingQuantity),
            remainingQuantity = exchangePos.remainingQuantity.coerceAtLeast(0.0),
            executedPartialQty = exchangePos.executedPartialQty.coerceAtLeast(0.0),
            unrealizedPnlUsd = exchangePos.unrealizedPnlUsd,
            realizedPnlUsd = exchangePos.realizedPnlUsd,
            feesUsd = exchangePos.feesUsd,
            fundingUsd = exchangePos.fundingUsd,
            netPnlUsd = netPnl,
            currentStopLoss = resolvedSl,
            tpLegs = updatedLegs,
            exchangeSyncStatus = exchangePos.exchangeSyncStatus,
            autoManagementStatus = if (exchangePos.autoManageEnabled) "ON" else "OFF",
            permissionMode = exchangePos.permissionMode,
            profitProtectionStatus = exchangePos.profitProtectionStatus ?: current.profitProtectionStatus,
            aiRecommendation = exchangePos.aiRecommendation ?: current.aiRecommendation,
            aiExplanation = exchangePos.aiExplanation ?: current.aiExplanation,
            trendStrength = exchangePos.trendStrength ?: current.trendStrength,
            reversalRisk = exchangePos.reversalRisk ?: current.reversalRisk,
            trendLifecycle = exchangePos.trendLifecycle?.takeIf { it.isNotBlank() } ?: current.trendLifecycle,
            marketRegime = exchangePos.marketRegime?.takeIf { it.isNotBlank() } ?: current.marketRegime,
            mtfSummary = exchangePos.mtfSummary?.takeIf { it.isNotBlank() } ?: current.mtfSummary,
            openOrdersCount = exchangePos.openOrdersCount,
            residualPositionWarning = if (nextState == ChartTradeLifecycleState.EXIT_CONFIRMATION && exchangePos.remainingQuantity > 0.0) {
                "Residual position still open on ${exchangePos.exchange}: ${exchangePos.remainingQuantity} ${exchangePos.symbol}."
            } else null,
            errorMessage = null,
            events = newEvents.takeLast(80),
            lastSyncedAtMs = nowMs,
            closedAtMs = if (nextState == ChartTradeLifecycleState.EXCHANGE_POSITION_CLOSED) nowMs else current.closedAtMs
        )
    }

    private fun updateTpLegFromExchange(
        existing: TakeProfitLegState,
        completed: Boolean,
        executedQty: Double,
        nowMs: Long
    ): TakeProfitLegState {
        // Strict invariant: NEVER mark FULLY_FILLED from price touch alone!
        val nextStatus = when {
            completed -> TakeProfitStageStatus.FULLY_FILLED
            executedQty > 0.0 -> TakeProfitStageStatus.PARTIALLY_FILLED
            else -> existing.status
        }
        return existing.copy(
            status = nextStatus,
            executedQty = maxOf(existing.executedQty, executedQty.coerceAtLeast(0.0)),
            verifiedByExchange = completed || executedQty > 0.0 || existing.verifiedByExchange,
            updatedAtMs = if (nextStatus != existing.status || executedQty != existing.executedQty) nowMs else existing.updatedAtMs
        )
    }

    fun markSyncError(
        current: ChartLiveTradeRecord,
        message: String,
        nowMs: Long
    ): ChartLiveTradeRecord {
        // Do NOT falsely mark an unverified trade as ACTIVE_MONITORING.
        val nextState = if (current.isLiveOpen) current.state else ChartTradeLifecycleState.SYNC_ERROR
        return current.copy(
            state = nextState,
            exchangeSyncStatus = "ERROR",
            errorMessage = message,
            events = (current.events + ChartTradeLifecycleEvent(
                id = "err_$nowMs",
                timestampMs = nowMs,
                state = ChartTradeLifecycleState.SYNC_ERROR,
                title = "Exchange synchronization failed",
                detail = message
            )).takeLast(80),
            lastSyncedAtMs = nowMs
        )
    }

    fun requestExitCheck(
        current: ChartLiveTradeRecord,
        latestExchangePos: ExchangeVerifiedPositionSnapshot?,
        nowMs: Long
    ): ChartLiveTradeRecord {
        if (latestExchangePos != null && !latestExchangePos.isClosed && latestExchangePos.remainingQuantity > 0.0) {
            return applyVerifiedExchangeSync(current, latestExchangePos, nowMs).copy(
                state = ChartTradeLifecycleState.EXIT_CONFIRMATION,
                residualPositionWarning = "Position still open on ${latestExchangePos.exchange} (${latestExchangePos.remainingQuantity} ${latestExchangePos.symbol}). Do not discard while open on the exchange.",
                events = (current.events + ChartTradeLifecycleEvent(
                    id = "exit_warn_$nowMs",
                    timestampMs = nowMs,
                    state = ChartTradeLifecycleState.EXIT_CONFIRMATION,
                    title = "Residual position detected",
                    detail = "Cannot complete trade yet: ${latestExchangePos.remainingQuantity} ${latestExchangePos.symbol} remains open."
                )).takeLast(80)
            )
        }
        return current.copy(
            state = ChartTradeLifecycleState.EXCHANGE_POSITION_CLOSED,
            remainingQuantity = 0.0,
            residualPositionWarning = null,
            closedAtMs = current.closedAtMs ?: nowMs,
            events = (current.events + ChartTradeLifecycleEvent(
                id = "exit_flat_$nowMs",
                timestampMs = nowMs,
                state = ChartTradeLifecycleState.EXCHANGE_POSITION_CLOSED,
                title = "Exchange confirmed flat",
                detail = "Zero remaining quantity verified on ${current.exchange}. Ready to archive and reset."
            )).takeLast(80)
        )
    }

    fun isResetAllowed(current: ChartLiveTradeRecord?): Boolean {
        if (current == null) return true
        return current.state == ChartTradeLifecycleState.EXCHANGE_POSITION_CLOSED ||
            current.state == ChartTradeLifecycleState.TRADE_ARCHIVED ||
            current.state == ChartTradeLifecycleState.RESET_TO_SIGNAL_ANALYSIS ||
            current.state == ChartTradeLifecycleState.SYNC_ERROR ||
            current.state == ChartTradeLifecycleState.SIGNAL_READY
    }

    fun finalizeAndArchive(
        snapshot: ChartTradeLifecycleSnapshot,
        nowMs: Long
    ): Result<ChartTradeLifecycleSnapshot> {
        val current = snapshot.activeTrade ?: snapshot.allActiveTrades().firstOrNull() ?: return Result.success(snapshot)
        return finalizeAndArchiveForSymbol(snapshot, current.symbol, nowMs)
    }

    fun finalizeAndArchiveForSymbol(
        snapshot: ChartTradeLifecycleSnapshot,
        symbol: String,
        nowMs: Long
    ): Result<ChartTradeLifecycleSnapshot> {
        val current = snapshot.tradeForSymbol(symbol) ?: return Result.success(snapshot)
        if (current.remainingQuantity > 0.0 && current.state != ChartTradeLifecycleState.EXCHANGE_POSITION_CLOSED) {
            return Result.failure(
                IllegalStateException("Cannot reset while ${current.remainingQuantity} ${current.symbol} remains open on ${current.exchange}.")
            )
        }
        if (current.state != ChartTradeLifecycleState.EXCHANGE_POSITION_CLOSED) {
            return Result.failure(
                IllegalStateException("Exchange flat confirmation is required before archiving and resetting.")
            )
        }
        val outcome = when {
            current.netPnlUsd > 0.01 -> "WIN"
            current.netPnlUsd < -0.01 -> "LOSS"
            else -> "BREAKEVEN"
        }
        val archived = ArchivedChartTradeRecord(
            lifecycleId = current.lifecycleId,
            positionKey = current.positionKey,
            matchedSignalId = current.matchedSignalId,
            exchange = current.exchange,
            environment = current.environment,
            symbol = current.symbol,
            side = current.side,
            leverage = current.leverage,
            actualEntryPrice = current.actualEntryPrice,
            exitPrice = current.currentPrice,
            originalQuantity = current.originalQuantity,
            realizedPnlUsd = current.realizedPnlUsd,
            feesUsd = current.feesUsd,
            fundingUsd = current.fundingUsd,
            netPnlUsd = current.netPnlUsd,
            finalAiRecommendation = current.aiRecommendation,
            finalAiExplanation = current.aiExplanation,
            tpLegs = current.tpLegs,
            initialStopLoss = current.initialStopLoss,
            finalStopLoss = current.currentStopLoss,
            outcome = outcome,
            events = (current.events + ChartTradeLifecycleEvent(
                id = "archived_$nowMs",
                timestampMs = nowMs,
                state = ChartTradeLifecycleState.TRADE_ARCHIVED,
                title = "Trade archived ($outcome)",
                detail = "Net PnL $${"%.2f".format(current.netPnlUsd)}. Returned Chart Bot to signal analysis mode."
            )).takeLast(100),
            enteredAtMs = current.enteredAtMs,
            closedAtMs = current.closedAtMs ?: nowMs
        )
        val cleaned = snapshot.withoutSymbol(current.symbol, nowMs)
        return Result.success(
            cleaned.copy(
                archivedTrades = listOf(archived) + snapshot.archivedTrades.take(199),
                lastUpdatedMs = nowMs
            )
        )
    }
}
