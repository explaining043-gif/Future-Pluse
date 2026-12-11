package com.example.analysis

import com.example.model.BotConfig
import com.example.model.ChartAnalysis
import com.example.model.ContractSpecification
import com.example.model.EntryDeviation
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracyEvaluation
import com.example.model.MarketFeedSource
import com.example.model.MarketPriceTick
import com.example.model.NotificationEventPriority
import com.example.model.OriginalSignalSnapshot
import com.example.model.PartialExitRecord
import com.example.model.PerpContractInfo
import com.example.model.ReversalDirection
import com.example.model.ReversalLifecycleState
import com.example.model.ReversalRiskLevel
import com.example.model.SignalDirection
import com.example.model.TrackedTradeRecord
import com.example.model.TrackingConnectionStatus
import com.example.model.TradeAlertType
import com.example.model.TradeDirection
import com.example.model.TradeEntryMethod
import com.example.model.TradeEvaluationOutcome
import com.example.model.TradeEventRecord
import com.example.model.TradeLifecycleState
import com.example.model.TradeMetricsSnapshot
import com.example.model.TradeNotificationEvent
import com.example.model.TradeNotificationPreferences
import com.example.model.TradePriceSource
import com.example.model.TrendReversalAnalysis
import com.example.model.VerifiedFinalTradeSummary
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.round

object TradeTrackingEngine {

    private const val DEFAULT_STALE_MS = 45_000L
    private const val MAX_MARK_LAST_DIVERGENCE_PCT = 0.25

    fun createDraftFromHighAccuracy(
        eval: HighAccuracyEvaluation,
        contractInfo: PerpContractInfo?,
        config: BotConfig,
        currentMarkPrice: Double? = null,
        currentLastPrice: Double? = null,
        nowMillis: Long = System.currentTimeMillis(),
        fundingRate: Double? = contractInfo?.fundingRate
    ): TrackedTradeRecord? {
        if (eval.spotFallbackBlocked) return null
        val plan = eval.netTradePlan ?: return null
        val direction = when (eval.decision) {
            HighAccuracyDecision.CONFIRMED_LONG -> TradeDirection.LONG
            HighAccuracyDecision.CONFIRMED_SHORT -> TradeDirection.SHORT
            HighAccuracyDecision.NO_TRADE -> return null
        }

        val spec = contractInfo?.let {
            ContractSpecification(
                tickSize = it.tickSize,
                stepSize = it.stepSize,
                minQty = it.minQty,
                contractMultiplier = 1.0
            )
        } ?: ContractSpecification()

        val roundedQty = roundToStep(plan.positionSizeUnits, spec.stepSize).coerceAtLeast(spec.minQty)
        val signalId = "HA-${eval.symbol}-${eval.entryTimeframe.code}-${eval.candleConfirmationTimeMillis}"
        val snapshot = OriginalSignalSnapshot(
            signalId = signalId,
            symbol = eval.symbol,
            direction = direction,
            signalEntryPrice = plan.entryPrice,
            stopLoss = plan.stopLoss,
            tp1 = plan.takeProfit1,
            tp2 = plan.takeProfit2,
            tp3 = plan.takeProfit3,
            suggestedLeverage = config.leverage,
            suggestedQuantity = roundedQty,
            confidencePct = eval.calibratedWinProbabilityPct ?: eval.confluenceScore,
            confluenceScore = eval.confluenceScore,
            timeframeCode = eval.entryTimeframe.code,
            signalGeneratedAtMillis = eval.evaluatedAtMillis,
            sourceModeLabel = "High Accuracy Mode"
        )

        return TrackedTradeRecord(
            tradeId = UUID.randomUUID().toString(),
            originalSignal = snapshot,
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = plan.entryPrice,
            initialQuantity = roundedQty,
            remainingQuantity = roundedQty,
            leverage = config.leverage,
            stopLoss = plan.stopLoss,
            tp1 = plan.takeProfit1,
            tp2 = plan.takeProfit2,
            tp3 = plan.takeProfit3,
            takerFeeRatePct = config.takerFeeRatePct,
            slippagePct = config.slippagePct,
            estimatedFundingCostPct = config.estimatedFundingCostPct,
            entryFundingRate = fundingRate,
            contractSpec = spec,
            lifecycleState = TradeLifecycleState.PENDING_CONFIRMATION,
            createdAtMillis = nowMillis,
            lastMarkPrice = currentMarkPrice,
            lastTradedPrice = currentLastPrice ?: plan.entryPrice,
            lastMarketUpdateMillis = nowMillis,
            connectionStatus = TrackingConnectionStatus.DISCONNECTED
        )
    }

    fun createDraftFromStandard(
        analysis: ChartAnalysis,
        contractInfo: PerpContractInfo?,
        config: BotConfig,
        nowMillis: Long = System.currentTimeMillis()
    ): TrackedTradeRecord? {
        if (analysis.ticker.feedSource == MarketFeedSource.BINANCE_VISION_MIRROR) return null
        val direction = when (analysis.direction) {
            SignalDirection.STRONG_LONG, SignalDirection.LONG -> TradeDirection.LONG
            SignalDirection.STRONG_SHORT, SignalDirection.SHORT -> TradeDirection.SHORT
            SignalDirection.NEUTRAL -> return null
        }
        val plan = analysis.tradePlan ?: return null
        if (plan.entryPrice <= 0.0) return null

        val spec = contractInfo?.let {
            ContractSpecification(
                tickSize = it.tickSize,
                stepSize = it.stepSize,
                minQty = it.minQty,
                contractMultiplier = 1.0
            )
        } ?: ContractSpecification()

        val rawQty = plan.suggestedPositionNotionalUsd / plan.entryPrice
        val roundedQty = roundToStep(rawQty, spec.stepSize).coerceAtLeast(spec.minQty)
        val signalId = "STD-${analysis.symbol}-${analysis.timeframe.code}-${analysis.analyzedAtMillis}"

        val snapshot = OriginalSignalSnapshot(
            signalId = signalId,
            symbol = analysis.symbol,
            direction = direction,
            signalEntryPrice = plan.entryPrice,
            stopLoss = plan.stopLoss,
            tp1 = plan.takeProfit1,
            tp2 = plan.takeProfit2,
            tp3 = plan.takeProfit3,
            suggestedLeverage = config.leverage,
            suggestedQuantity = roundedQty,
            confidencePct = analysis.confidencePct,
            confluenceScore = analysis.confluenceScore,
            timeframeCode = analysis.timeframe.code,
            signalGeneratedAtMillis = analysis.analyzedAtMillis,
            sourceModeLabel = "Standard Mode"
        )

        return TrackedTradeRecord(
            tradeId = UUID.randomUUID().toString(),
            originalSignal = snapshot,
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = plan.entryPrice,
            initialQuantity = roundedQty,
            remainingQuantity = roundedQty,
            leverage = config.leverage,
            stopLoss = plan.stopLoss,
            tp1 = plan.takeProfit1,
            tp2 = plan.takeProfit2,
            tp3 = plan.takeProfit3,
            takerFeeRatePct = config.takerFeeRatePct,
            slippagePct = config.slippagePct,
            estimatedFundingCostPct = config.estimatedFundingCostPct,
            entryFundingRate = analysis.ticker.fundingRate ?: contractInfo?.fundingRate,
            contractSpec = spec,
            lifecycleState = TradeLifecycleState.PENDING_CONFIRMATION,
            createdAtMillis = nowMillis,
            lastMarkPrice = analysis.ticker.markPrice,
            lastTradedPrice = analysis.ticker.lastPrice,
            lastMarketUpdateMillis = nowMillis,
            connectionStatus = TrackingConnectionStatus.DISCONNECTED
        )
    }

    fun validateEntryInputs(
        direction: TradeDirection,
        actualEntryPrice: Double,
        quantity: Double,
        leverage: Int,
        stopLoss: Double,
        tp1: Double,
        tp2: Double,
        tp3: Double,
        contractSpec: ContractSpecification
    ): String? {
        if (!actualEntryPrice.isFinite() || actualEntryPrice <= 0.0) return "Entry price must be positive."
        if (!quantity.isFinite() || quantity < contractSpec.minQty) {
            return "Quantity must be at least ${contractSpec.minQty}."
        }
        if (leverage !in 1..125) return "Leverage must be between 1x and 125x."
        if (!stopLoss.isFinite() || !tp1.isFinite() || !tp2.isFinite() || !tp3.isFinite()) {
            return "Stop Loss and Take Profit prices must be valid numbers."
        }
        return when (direction) {
            TradeDirection.LONG -> {
                when {
                    stopLoss >= actualEntryPrice -> "LONG Stop Loss must be below Actual Entry Price."
                    tp1 <= actualEntryPrice -> "LONG TP1 must be above Actual Entry Price."
                    tp2 <= tp1 -> "LONG TP2 must be above TP1."
                    tp3 <= tp2 -> "LONG TP3 must be above TP2."
                    else -> null
                }
            }
            TradeDirection.SHORT -> {
                when {
                    stopLoss <= actualEntryPrice -> "SHORT Stop Loss must be above Actual Entry Price."
                    tp1 >= actualEntryPrice -> "SHORT TP1 must be below Actual Entry Price."
                    tp2 >= tp1 -> "SHORT TP2 must be below TP1."
                    tp3 >= tp2 -> "SHORT TP3 must be below TP2."
                    else -> null
                }
            }
        }
    }

    fun confirmEntry(
        draft: TrackedTradeRecord,
        entryMethod: TradeEntryMethod,
        actualEntryPrice: Double,
        quantity: Double,
        leverage: Int,
        stopLoss: Double,
        tp1: Double,
        tp2: Double,
        tp3: Double,
        prefs: TradeNotificationPreferences,
        nowMillis: Long = System.currentTimeMillis()
    ): TradeEvaluationOutcome {
        val validationError = validateEntryInputs(
            direction = draft.originalSignal.direction,
            actualEntryPrice = actualEntryPrice,
            quantity = quantity,
            leverage = leverage,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            contractSpec = draft.contractSpec
        )
        if (validationError != null) {
            return TradeEvaluationOutcome(draft, emptyList(), rejectedReason = validationError)
        }

        val normalizedQty = roundToStep(quantity, draft.contractSpec.stepSize).coerceAtLeast(draft.contractSpec.minQty)
        val deviation = computeEntryDeviation(
            originalEntry = draft.originalSignal.signalEntryPrice,
            actualEntry = actualEntryPrice,
            direction = draft.originalSignal.direction
        )
        val eventKey = TradeAlertType.TRADE_ENTRY_CONFIRMED.name
        val eventRecord = TradeEventRecord(
            id = UUID.randomUUID().toString(),
            eventType = eventKey,
            title = "Trade Entry Confirmed (${entryMethod.label})",
            detail = "Tracking ${draft.originalSignal.direction.label} ${draft.originalSignal.symbol} @ ${fmt(actualEntryPrice)} " +
                "(Signal ${fmt(draft.originalSignal.signalEntryPrice)}, Dev ${fmtSignedPct(deviation.deltaPct)}), Qty $normalizedQty, ${leverage}x",
            price = actualEntryPrice,
            priceSource = null,
            timestampMillis = nowMillis
        )

        val updated = draft.copy(
            entryMethod = entryMethod,
            actualEntryPrice = actualEntryPrice,
            initialQuantity = normalizedQty,
            remainingQuantity = normalizedQty,
            leverage = leverage,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            lifecycleState = TradeLifecycleState.ACTIVE,
            isPaused = false,
            confirmedAtMillis = nowMillis,
            firedNotificationKeys = draft.firedNotificationKeys + eventKey,
            eventHistory = listOf(eventRecord) + draft.eventHistory
        )

        val notifications = if (prefs.isEnabled(TradeAlertType.TRADE_ENTRY_CONFIRMED)) {
            listOf(
                TradeNotificationEvent(
                    id = UUID.randomUUID().toString(),
                    tradeId = updated.tradeId,
                    symbol = updated.originalSignal.symbol,
                    timeframeCode = updated.originalSignal.timeframeCode,
                    direction = updated.originalSignal.direction,
                    alertType = TradeAlertType.TRADE_ENTRY_CONFIRMED,
                    title = "${updated.originalSignal.symbol} ${updated.originalSignal.direction.label} Tracking Started",
                    message = "Confirmed @ ${fmt(actualEntryPrice)} (${fmtSignedPct(deviation.deltaPct)} vs signal ${fmt(updated.originalSignal.signalEntryPrice)}). SL ${fmt(stopLoss)} • TP1 ${fmt(tp1)}.",
                    triggerPrice = actualEntryPrice,
                    priceSource = null,
                    stopLoss = stopLoss,
                    tp1 = tp1,
                    isEstimatedPnl = false,
                    timestampMillis = nowMillis
                )
            )
        } else emptyList()

        return TradeEvaluationOutcome(updated, notifications)
    }

    fun cancelPending(
        draft: TrackedTradeRecord,
        nowMillis: Long = System.currentTimeMillis()
    ): TrackedTradeRecord {
        if (draft.lifecycleState != TradeLifecycleState.PENDING_CONFIRMATION) return draft
        val event = TradeEventRecord(
            id = UUID.randomUUID().toString(),
            eventType = TradeLifecycleState.CANCELLED.name,
            title = "Draft Cancelled",
            detail = "User cancelled trade tracking before entry confirmation.",
            price = null,
            priceSource = null,
            timestampMillis = nowMillis
        )
        return draft.copy(
            lifecycleState = TradeLifecycleState.CANCELLED,
            closedAtMillis = nowMillis,
            eventHistory = listOf(event) + draft.eventHistory
        )
    }

    fun computeEntryDeviation(
        originalEntry: Double,
        actualEntry: Double,
        direction: TradeDirection
    ): EntryDeviation {
        val deltaPrice = actualEntry - originalEntry
        val deltaPct = if (originalEntry > 0.0) (deltaPrice / originalEntry) * 100.0 else 0.0
        val favorable = when (direction) {
            TradeDirection.LONG -> actualEntry <= originalEntry
            TradeDirection.SHORT -> actualEntry >= originalEntry
        }
        return EntryDeviation(
            deltaPrice = deltaPrice,
            deltaPct = deltaPct,
            isFavorableSlippage = favorable
        )
    }

    fun calculateMetrics(
        trade: TrackedTradeRecord,
        nowMillis: Long = System.currentTimeMillis(),
        preferredSource: TradePriceSource = TradePriceSource.LAST_PRICE
    ): TradeMetricsSnapshot {
        val evalPriceAndSource: Pair<Double, TradePriceSource> = when (preferredSource) {
            TradePriceSource.MARK_PRICE -> {
                val p = trade.lastMarkPrice ?: trade.lastTradedPrice ?: trade.actualEntryPrice
                val s = if (trade.lastMarkPrice != null) TradePriceSource.MARK_PRICE else TradePriceSource.LAST_PRICE
                p to s
            }
            TradePriceSource.LAST_PRICE -> {
                val p = trade.lastTradedPrice ?: trade.lastMarkPrice ?: trade.actualEntryPrice
                val s = if (trade.lastTradedPrice != null) TradePriceSource.LAST_PRICE else TradePriceSource.MARK_PRICE
                p to s
            }
        }
        val evalPrice = evalPriceAndSource.first
        val evalSource = evalPriceAndSource.second
        val multiplier = trade.contractSpec.contractMultiplier
        val qty = trade.remainingQuantity.coerceAtLeast(0.0)
        val entry = trade.actualEntryPrice

        val isShort = trade.originalSignal.direction == TradeDirection.SHORT
        val grossUnrealized = when (trade.originalSignal.direction) {
            TradeDirection.LONG -> (evalPrice - entry) * qty * multiplier
            TradeDirection.SHORT -> (entry - evalPrice) * qty * multiplier
        }
        val startTime = trade.confirmedAtMillis ?: trade.createdAtMillis
        val endTime = trade.closedAtMillis ?: nowMillis
        val durationMillis = (endTime - startTime).coerceAtLeast(0L)

        val entryNotionalUsd = entry * qty * multiplier
        val estCost = RiskManagementEngine.calculateOpenPositionEstimatedCost(
            isShort = isShort,
            entryPrice = entry,
            currentPrice = evalPrice,
            quantity = qty,
            contractMultiplier = multiplier,
            takerFeeRatePct = trade.takerFeeRatePct,
            slippagePct = trade.slippagePct,
            estimatedFundingCostPct = trade.estimatedFundingCostPct,
            fundingRate = trade.entryFundingRate,
            entryTimeMillis = startTime,
            evalTimeMillis = endTime
        )
        val estimatedFrictionUsd = if (qty > 0.0) estCost.totalEstimatedCostUsd else 0.0
        val netUnrealized = if (qty > 0.0) grossUnrealized - estimatedFrictionUsd else 0.0

        val initialNotional = entry * trade.initialQuantity * multiplier
        val initialMarginUsd = if (trade.leverage > 0) initialNotional / trade.leverage else initialNotional
        val remainingMarginUsd = if (trade.leverage > 0) entryNotionalUsd / trade.leverage else entryNotionalUsd
        val pnlPctOnMargin = if (remainingMarginUsd > 0.0) (netUnrealized / remainingMarginUsd) * 100.0 else 0.0

        val slDistPct = if (evalPrice > 0.0) {
            when (trade.originalSignal.direction) {
                TradeDirection.LONG -> ((evalPrice - trade.stopLoss) / evalPrice) * 100.0
                TradeDirection.SHORT -> ((trade.stopLoss - evalPrice) / evalPrice) * 100.0
            }
        } else 0.0

        val tp1DistPct = targetDistancePct(trade.originalSignal.direction, evalPrice, trade.tp1)
        val tp2DistPct = targetDistancePct(trade.originalSignal.direction, evalPrice, trade.tp2)
        val tp3DistPct = targetDistancePct(trade.originalSignal.direction, evalPrice, trade.tp3)

        val postFillRr = RiskManagementEngine.calculatePostFillFrictionMetrics(
            isShort = isShort,
            execEntryPrice = entry,
            stopLoss = trade.stopLoss,
            tp1 = trade.tp1,
            tp2 = trade.tp2,
            tp3 = trade.tp3,
            takerFeeRatePct = trade.takerFeeRatePct,
            exitSlippagePct = trade.slippagePct,
            estimatedFundingCostPct = trade.estimatedFundingCostPct,
            fundingRate = trade.entryFundingRate
        )?.netRiskRewardTp2
        val riskPerUnit = abs(entry - trade.stopLoss)
        val rewardTp2PerUnit = abs(trade.tp2 - entry)
        val rrTp2 = postFillRr ?: if (riskPerUnit > 0.0) rewardTp2PerUnit / riskPerUnit else 0.0

        val totalSpan = abs(trade.tp3 - entry)
        val progress = if (totalSpan > 0.0) {
            val signedMove = when (trade.originalSignal.direction) {
                TradeDirection.LONG -> evalPrice - entry
                TradeDirection.SHORT -> entry - evalPrice
            }
            (signedMove / totalSpan).toFloat().coerceIn(0f, 1f)
        } else 0f

        return TradeMetricsSnapshot(
            evaluationPrice = evalPrice,
            evaluationPriceSource = evalSource,
            entryDeviation = computeEntryDeviation(
                originalEntry = trade.originalSignal.signalEntryPrice,
                actualEntry = trade.actualEntryPrice,
                direction = trade.originalSignal.direction
            ),
            estimatedGrossUnrealizedPnlUsd = grossUnrealized,
            estimatedFrictionUsd = estimatedFrictionUsd,
            estimatedNetUnrealizedPnlUsd = netUnrealized,
            estimatedUnrealizedPnlPctOnMargin = pnlPctOnMargin,
            confirmedRealizedPnlUsd = trade.confirmedRealizedPnlUsd,
            initialMarginUsd = initialMarginUsd,
            notionalUsd = entryNotionalUsd,
            slDistancePct = slDistPct,
            tp1DistancePct = tp1DistPct,
            tp2DistancePct = tp2DistPct,
            tp3DistancePct = tp3DistPct,
            riskRewardTp2 = rrTp2,
            targetProgress0to1 = progress,
            durationMillis = durationMillis
        )
    }

    fun validateTick(
        trade: TrackedTradeRecord,
        tick: MarketPriceTick,
        nowMillis: Long = System.currentTimeMillis(),
        staleThresholdMillis: Long = DEFAULT_STALE_MS
    ): String? {
        if (!tick.symbol.equals(trade.originalSignal.symbol, ignoreCase = true)) {
            return "Symbol mismatch: expected ${trade.originalSignal.symbol}, got ${tick.symbol}"
        }
        val last = tick.lastPrice
        val mark = tick.markPrice
        if (last == null && mark == null) return "Tick contains neither Last Price nor Mark Price."
        if (last != null && (!last.isFinite() || last <= 0.0)) return "Invalid Last Price ($last)."
        if (mark != null && (!mark.isFinite() || mark <= 0.0)) return "Invalid Mark Price ($mark)."

        if (last != null && mark != null) {
            val mid = (last + mark) / 2.0
            if (mid > 0.0 && abs(last - mark) / mid > MAX_MARK_LAST_DIVERGENCE_PCT) {
                return "Rejected outlier divergence between Last ($last) and Mark ($mark) price."
            }
        }
        val prevUpdate = trade.lastMarketUpdateMillis ?: 0L
        if (tick.timestampMillis < prevUpdate - 5_000L) {
            return "Rejected out-of-order stale timestamp (${tick.timestampMillis} < $prevUpdate)."
        }
        if (nowMillis - tick.timestampMillis > staleThresholdMillis) {
            return "Market tick is stale (${(nowMillis - tick.timestampMillis) / 1000L}s old)."
        }
        return null
    }

    fun evaluatePriceUpdate(
        trade: TrackedTradeRecord,
        tick: MarketPriceTick,
        prefs: TradeNotificationPreferences,
        nowMillis: Long = System.currentTimeMillis(),
        staleThresholdMillis: Long = DEFAULT_STALE_MS,
        config: BotConfig? = null,
        atr: Double? = null,
        swingAnchor: Double? = null,
        structuralObstacle: Double? = null
    ): TradeEvaluationOutcome {
        if (!trade.lifecycleState.isLiveTrackable || trade.isPaused) {
            return TradeEvaluationOutcome(trade, emptyList())
        }

        val rejection = validateTick(trade, tick, nowMillis, staleThresholdMillis)
        if (rejection != null) {
            val connOutcome = handleConnectionTransition(
                trade = trade,
                isConnected = false,
                nextStatus = TrackingConnectionStatus.STALE_DATA,
                prefs = prefs,
                reason = rejection,
                nowMillis = nowMillis
            )
            return TradeEvaluationOutcome(connOutcome.updatedTrade, connOutcome.notifications, rejectedReason = rejection)
        }

        // First update connection state if recovering from outage/disconnect
        var working = trade.copy(
            lastMarkPrice = tick.markPrice ?: trade.lastMarkPrice,
            lastTradedPrice = tick.lastPrice ?: trade.lastTradedPrice,
            lastMarketUpdateMillis = tick.timestampMillis
        )
        val emitted = mutableListOf<TradeNotificationEvent>()

        val connOutcome = handleConnectionTransition(
            trade = working,
            isConnected = true,
            nextStatus = tick.source,
            prefs = prefs,
            reason = null,
            nowMillis = nowMillis
        )
        working = connOutcome.updatedTrade
        emitted += connOutcome.notifications

        val slSource: TradePriceSource
        val slPrice: Double? = if (prefs.useMarkPriceForStopLoss) {
            if (working.lastMarkPrice != null) {
                slSource = TradePriceSource.MARK_PRICE
                working.lastMarkPrice
            } else {
                slSource = TradePriceSource.LAST_PRICE
                working.lastTradedPrice
            }
        } else {
            if (working.lastTradedPrice != null) {
                slSource = TradePriceSource.LAST_PRICE
                working.lastTradedPrice
            } else {
                slSource = TradePriceSource.MARK_PRICE
                working.lastMarkPrice
            }
        }

        val tpSource: TradePriceSource
        val tpPrice: Double? = when (prefs.targetPriceSource) {
            TradePriceSource.MARK_PRICE -> {
                if (working.lastMarkPrice != null) {
                    tpSource = TradePriceSource.MARK_PRICE
                    working.lastMarkPrice
                } else {
                    tpSource = TradePriceSource.LAST_PRICE
                    working.lastTradedPrice
                }
            }
            TradePriceSource.LAST_PRICE -> {
                if (working.lastTradedPrice != null) {
                    tpSource = TradePriceSource.LAST_PRICE
                    working.lastTradedPrice
                } else {
                    tpSource = TradePriceSource.MARK_PRICE
                    working.lastMarkPrice
                }
            }
        }

        fun prependEvent(target: TrackedTradeRecord, record: TradeEventRecord): TrackedTradeRecord =
            target.copy(eventHistory = (listOf(record) + target.eventHistory).take(100))

        val dir = working.originalSignal.direction
        val fired = working.firedNotificationKeys.toMutableSet()
        val thresholdRatio = (prefs.approachingThresholdPct / 100.0).coerceIn(0.01, 0.50)

        // 1. Stop Loss Hit (conservative priority if SL breached)
        if (!working.stopLossHit && slPrice != null && isSlBreached(dir, slPrice, working.stopLoss)) {
            val key = TradeAlertType.STOP_LOSS_HIT.name
            val startTime = working.confirmedAtMillis ?: working.createdAtMillis
            val remainingQty = working.remainingQuantity.coerceAtLeast(0.0)
            var finalizedRealized = working.confirmedRealizedPnlUsd
            if (remainingQty > 0.0) {
                val mult = working.contractSpec.contractMultiplier
                val gross = when (dir) {
                    TradeDirection.LONG -> (slPrice - working.actualEntryPrice) * remainingQty * mult
                    TradeDirection.SHORT -> (working.actualEntryPrice - slPrice) * remainingQty * mult
                }
                val slCost = RiskManagementEngine.calculateRealizedTradeCost(
                    isShort = dir == TradeDirection.SHORT,
                    entryPrice = working.actualEntryPrice,
                    exitPrice = slPrice,
                    quantity = remainingQty,
                    contractMultiplier = mult,
                    takerFeeRatePct = working.takerFeeRatePct,
                    estimatedFundingCostPct = working.estimatedFundingCostPct,
                    fundingRate = working.entryFundingRate,
                    entryTimeMillis = startTime,
                    exitTimeMillis = nowMillis
                )
                finalizedRealized += (gross - slCost.totalCostUsd)
            }
            val newEvent = TradeEventRecord(
                id = UUID.randomUUID().toString(),
                eventType = key,
                title = "Stop Loss Hit (${slSource.label})",
                detail = "${working.originalSignal.symbol} ${dir.label} breached SL ${fmt(working.stopLoss)} at ${fmt(slPrice)} (${slSource.label}).",
                price = slPrice,
                priceSource = slSource,
                timestampMillis = nowMillis
            )
            working = prependEvent(working, newEvent)
            if (fired.add(key) && prefs.isEnabled(TradeAlertType.STOP_LOSS_HIT)) {
                emitted += buildNotification(
                    trade = working,
                    alertType = TradeAlertType.STOP_LOSS_HIT,
                    title = "SL HIT • ${working.originalSignal.symbol} ${dir.label}",
                    message = "${slSource.label} ${fmt(slPrice)} breached SL ${fmt(working.stopLoss)}.",
                    price = slPrice,
                    priceSource = slSource,
                    nowMillis = nowMillis
                )
            }
            working = working.copy(
                stopLossHit = true,
                remainingQuantity = 0.0,
                confirmedRealizedPnlUsd = finalizedRealized,
                lifecycleState = TradeLifecycleState.STOP_LOSS_HIT,
                closedAtMillis = nowMillis,
                firedNotificationKeys = fired
            )
            if (prefs.isEnabled(TradeAlertType.FINAL_TRADE_SUMMARY)) {
                val summary = buildVerifiedFinalTradeSummary(
                    trade = working,
                    exitReason = "Stop Loss Hit (${slSource.label})",
                    finalSliceQty = remainingQty,
                    finalSlicePrice = slPrice,
                    isExchangeVerified = false,
                    nowMillis = nowMillis
                )
                emitted += buildSummaryNotification(working, summary, nowMillis)
            }
            return TradeEvaluationOutcome(working, emitted)
        }

        // 2. Multi-Target Take Profits (sequential handling for price gaps: TP1 -> TP2 -> TP3)
        if (tpPrice != null) {
            if (!working.tp1Hit && isTargetReached(dir, tpPrice, working.tp1)) {
                val key = TradeAlertType.TP1_HIT.name
                working = prependEvent(
                    working,
                    TradeEventRecord(
                        id = UUID.randomUUID().toString(),
                        eventType = key,
                        title = "TP1 Hit (${tpSource.label})",
                        detail = "${working.originalSignal.symbol} reached TP1 ${fmt(working.tp1)} @ ${fmt(tpPrice)}. Confirm any partial exit if executed.",
                        price = tpPrice,
                        priceSource = tpSource,
                        timestampMillis = nowMillis
                    )
                )
                if (fired.add(key) && prefs.isEnabled(TradeAlertType.TP1_HIT)) {
                    emitted += buildNotification(
                        trade = working,
                        alertType = TradeAlertType.TP1_HIT,
                        title = "TP1 HIT • ${working.originalSignal.symbol} ${dir.label}",
                        message = "${tpSource.label} ${fmt(tpPrice)} reached TP1 ${fmt(working.tp1)}. Open trade to confirm partial exit or hold.",
                        price = tpPrice,
                        priceSource = tpSource,
                        nowMillis = nowMillis
                    )
                }
                working = working.copy(
                    tp1Hit = true,
                    lifecycleState = TradeLifecycleState.TP1_HIT
                )
                if (config != null && config.partialTpEnabled && working.remainingQuantity > 0.0) {
                    val tranche = RiskManagementEngine.calculatePartialTranche(
                        initialQuantity = working.initialQuantity,
                        remainingQuantity = working.remainingQuantity,
                        milestone = "TP1",
                        tp1Pct = config.tp1AllocationPct,
                        tp2Pct = config.tp2AllocationPct,
                        tp3Pct = config.tp3AllocationPct,
                        stepSize = working.contractSpec.stepSize,
                        minQty = working.contractSpec.minQty
                    )
                    if (tranche.trancheQty > 0.0) {
                        val partOutcome = confirmPartialExit(
                            trade = working,
                            exitedQty = tranche.trancheQty,
                            exitPrice = tpPrice,
                            priceSource = tpSource,
                            milestoneLabel = "TP1 (${config.tp1AllocationPct.toInt()}%)",
                            nowMillis = nowMillis
                        )
                        working = partOutcome.updatedTrade
                    }
                }
            }

            if (!working.tp2Hit && isTargetReached(dir, tpPrice, working.tp2)) {
                val key = TradeAlertType.TP2_HIT.name
                working = prependEvent(
                    working,
                    TradeEventRecord(
                        id = UUID.randomUUID().toString(),
                        eventType = key,
                        title = "TP2 Hit (${tpSource.label})",
                        detail = "${working.originalSignal.symbol} reached TP2 ${fmt(working.tp2)} @ ${fmt(tpPrice)}.",
                        price = tpPrice,
                        priceSource = tpSource,
                        timestampMillis = nowMillis
                    )
                )
                if (fired.add(key) && prefs.isEnabled(TradeAlertType.TP2_HIT)) {
                    emitted += buildNotification(
                        trade = working,
                        alertType = TradeAlertType.TP2_HIT,
                        title = "TP2 HIT • ${working.originalSignal.symbol} ${dir.label}",
                        message = "${tpSource.label} ${fmt(tpPrice)} reached TP2 ${fmt(working.tp2)}.",
                        price = tpPrice,
                        priceSource = tpSource,
                        nowMillis = nowMillis
                    )
                }
                working = working.copy(
                    tp2Hit = true,
                    lifecycleState = TradeLifecycleState.TP2_HIT
                )
                if (config != null && config.partialTpEnabled && working.remainingQuantity > 0.0) {
                    val tranche = RiskManagementEngine.calculatePartialTranche(
                        initialQuantity = working.initialQuantity,
                        remainingQuantity = working.remainingQuantity,
                        milestone = "TP2",
                        tp1Pct = config.tp1AllocationPct,
                        tp2Pct = config.tp2AllocationPct,
                        tp3Pct = config.tp3AllocationPct,
                        stepSize = working.contractSpec.stepSize,
                        minQty = working.contractSpec.minQty
                    )
                    if (tranche.trancheQty > 0.0) {
                        val partOutcome = confirmPartialExit(
                            trade = working,
                            exitedQty = tranche.trancheQty,
                            exitPrice = tpPrice,
                            priceSource = tpSource,
                            milestoneLabel = "TP2 (${config.tp2AllocationPct.toInt()}%)",
                            nowMillis = nowMillis
                        )
                        working = partOutcome.updatedTrade
                    }
                }
            }

            if (!working.tp3Hit && isTargetReached(dir, tpPrice, working.tp3)) {
                val key = TradeAlertType.TP3_HIT.name
                working = prependEvent(
                    working,
                    TradeEventRecord(
                        id = UUID.randomUUID().toString(),
                        eventType = key,
                        title = "TP3 Hit (${tpSource.label})",
                        detail = "${working.originalSignal.symbol} reached final TP3 ${fmt(working.tp3)} @ ${fmt(tpPrice)}.",
                        price = tpPrice,
                        priceSource = tpSource,
                        timestampMillis = nowMillis
                    )
                )
                if (fired.add(key) && prefs.isEnabled(TradeAlertType.TP3_HIT)) {
                    emitted += buildNotification(
                        trade = working,
                        alertType = TradeAlertType.TP3_HIT,
                        title = "TP3 HIT • ${working.originalSignal.symbol} ${dir.label}",
                        message = "${tpSource.label} ${fmt(tpPrice)} reached final TP3 ${fmt(working.tp3)}.",
                        price = tpPrice,
                        priceSource = tpSource,
                        nowMillis = nowMillis
                    )
                }
                working = working.copy(
                    tp3Hit = true,
                    lifecycleState = TradeLifecycleState.TP3_HIT,
                    closedAtMillis = nowMillis
                )
                if (config != null && config.partialTpEnabled && working.remainingQuantity > 0.0) {
                    val partOutcome = confirmPartialExit(
                        trade = working,
                        exitedQty = working.remainingQuantity,
                        exitPrice = tpPrice,
                        priceSource = tpSource,
                        milestoneLabel = "TP3 (Final)",
                        nowMillis = nowMillis
                    )
                    working = partOutcome.updatedTrade.copy(
                        lifecycleState = TradeLifecycleState.TP3_HIT,
                        closedAtMillis = nowMillis
                    )
                }
            }
        }

        // 3. Approaching Alerts (only when level not hit yet and trade is still live)
        if (working.lifecycleState.isLiveTrackable) {
            if (!working.stopLossHit && slPrice != null && isApproachingLevel(
                    direction = dir,
                    entry = working.actualEntryPrice,
                    current = slPrice,
                    level = working.stopLoss,
                    isStopLoss = true,
                    thresholdRatio = thresholdRatio
                )
            ) {
                val key = TradeAlertType.STOP_LOSS_APPROACHING.name
                if (fired.add(key)) {
                    working = prependEvent(
                        working,
                        TradeEventRecord(
                            id = UUID.randomUUID().toString(),
                            eventType = key,
                            title = "Stop Loss Approaching (${slSource.label})",
                            detail = "${slSource.label} ${fmt(slPrice)} is within ${prefs.approachingThresholdPct.toInt()}% of SL ${fmt(working.stopLoss)}.",
                            price = slPrice,
                            priceSource = slSource,
                            timestampMillis = nowMillis
                        )
                    )
                    if (prefs.isEnabled(TradeAlertType.STOP_LOSS_APPROACHING)) {
                        emitted += buildNotification(
                            trade = working,
                            alertType = TradeAlertType.STOP_LOSS_APPROACHING,
                            title = "SL APPROACHING • ${working.originalSignal.symbol} ${dir.label}",
                            message = "${slSource.label} ${fmt(slPrice)} approaching SL ${fmt(working.stopLoss)}.",
                            price = slPrice,
                            priceSource = slSource,
                            nowMillis = nowMillis
                        )
                    }
                }
            }

            if (tpPrice != null) {
                val approachEvents = mutableListOf<TradeEventRecord>()
                checkTargetApproaching(
                    working = working,
                    tpHit = working.tp1Hit,
                    targetPrice = working.tp1,
                    tpPrice = tpPrice,
                    tpSource = tpSource,
                    thresholdRatio = thresholdRatio,
                    thresholdPct = prefs.approachingThresholdPct,
                    alertType = TradeAlertType.TP1_APPROACHING,
                    targetLabel = "TP1",
                    prefs = prefs,
                    fired = fired,
                    events = approachEvents,
                    emitted = emitted,
                    nowMillis = nowMillis
                )
                checkTargetApproaching(
                    working = working,
                    tpHit = working.tp2Hit,
                    targetPrice = working.tp2,
                    tpPrice = tpPrice,
                    tpSource = tpSource,
                    thresholdRatio = thresholdRatio,
                    thresholdPct = prefs.approachingThresholdPct,
                    alertType = TradeAlertType.TP2_APPROACHING,
                    targetLabel = "TP2",
                    prefs = prefs,
                    fired = fired,
                    events = approachEvents,
                    emitted = emitted,
                    nowMillis = nowMillis
                )
                checkTargetApproaching(
                    working = working,
                    tpHit = working.tp3Hit,
                    targetPrice = working.tp3,
                    tpPrice = tpPrice,
                    tpSource = tpSource,
                    thresholdRatio = thresholdRatio,
                    thresholdPct = prefs.approachingThresholdPct,
                    alertType = TradeAlertType.TP3_APPROACHING,
                    targetLabel = "TP3",
                    prefs = prefs,
                    fired = fired,
                    events = approachEvents,
                    emitted = emitted,
                    nowMillis = nowMillis
                )
                if (approachEvents.isNotEmpty()) {
                    working = working.copy(
                        eventHistory = (approachEvents + working.eventHistory).take(100)
                    )
                }
            }
        }

        if (config != null && config.smartRiskManagementEnabled && working.lifecycleState.isLiveTrackable) {
            val evalRefPrice = tpPrice ?: slPrice ?: tick.lastPrice ?: working.actualEntryPrice
            val smartRiskOutcome = evaluateSmartRiskManagement(
                trade = working,
                currentPrice = evalRefPrice,
                atr = atr,
                config = config,
                prefs = prefs,
                nowMillis = nowMillis,
                swingAnchor = swingAnchor,
                structuralObstacle = structuralObstacle
            )
            working = smartRiskOutcome.updatedTrade
            emitted += smartRiskOutcome.notifications
            fired.addAll(working.firedNotificationKeys)
        }

        working = working.copy(
            firedNotificationKeys = fired
        )
        return TradeEvaluationOutcome(working, emitted)
    }

    private fun checkTargetApproaching(
        working: TrackedTradeRecord,
        tpHit: Boolean,
        targetPrice: Double,
        tpPrice: Double,
        tpSource: TradePriceSource,
        thresholdRatio: Double,
        thresholdPct: Double,
        alertType: TradeAlertType,
        targetLabel: String,
        prefs: TradeNotificationPreferences,
        fired: MutableSet<String>,
        events: MutableList<TradeEventRecord>,
        emitted: MutableList<TradeNotificationEvent>,
        nowMillis: Long
    ) {
        if (tpHit) return
        val dir = working.originalSignal.direction
        if (isApproachingLevel(
                direction = dir,
                entry = working.actualEntryPrice,
                current = tpPrice,
                level = targetPrice,
                isStopLoss = false,
                thresholdRatio = thresholdRatio
            )
        ) {
            val key = alertType.name
            if (fired.add(key)) {
                events.add(
                    0,
                    TradeEventRecord(
                        id = UUID.randomUUID().toString(),
                        eventType = key,
                        title = "$targetLabel Approaching (${tpSource.label})",
                        detail = "${tpSource.label} ${fmt(tpPrice)} is within ${thresholdPct.toInt()}% of $targetLabel ${fmt(targetPrice)}.",
                        price = tpPrice,
                        priceSource = tpSource,
                        timestampMillis = nowMillis
                    )
                )
                if (prefs.isEnabled(alertType)) {
                    emitted += buildNotification(
                        trade = working,
                        alertType = alertType,
                        title = "$targetLabel APPROACHING • ${working.originalSignal.symbol} ${dir.label}",
                        message = "${tpSource.label} ${fmt(tpPrice)} approaching $targetLabel ${fmt(targetPrice)}.",
                        price = tpPrice,
                        priceSource = tpSource,
                        nowMillis = nowMillis
                    )
                }
            }
        }
    }

    fun handleConnectionTransition(
        trade: TrackedTradeRecord,
        isConnected: Boolean,
        nextStatus: TrackingConnectionStatus,
        prefs: TradeNotificationPreferences,
        reason: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): TradeEvaluationOutcome {
        if (!trade.lifecycleState.isLiveTrackable || trade.isPaused) {
            return TradeEvaluationOutcome(trade, emptyList())
        }

        val prev = trade.connectionStatus
        val wasHealthy = prev == TrackingConnectionStatus.CONNECTED_WS || prev == TrackingConnectionStatus.CONNECTED_REST_FALLBACK
        val wasLost = prev == TrackingConnectionStatus.DISCONNECTED || prev == TrackingConnectionStatus.RECONNECTING || prev == TrackingConnectionStatus.STALE_DATA

        val events = trade.eventHistory.toMutableList()
        val fired = trade.firedNotificationKeys.toMutableSet()
        val notifications = mutableListOf<TradeNotificationEvent>()
        var outageCount = trade.connectionOutageCount

        if (!isConnected && !wasLost) {
            outageCount += 1
            val key = "${TradeAlertType.CONNECTION_LOST.name}_$outageCount"
            if (fired.add(key)) {
                val detail = reason ?: "Live Binance feed disconnected or became stale."
                events.add(
                    0,
                    TradeEventRecord(
                        id = UUID.randomUUID().toString(),
                        eventType = TradeAlertType.CONNECTION_LOST.name,
                        title = "Tracking Connection Lost",
                        detail = detail,
                        price = trade.lastTradedPrice,
                        priceSource = TradePriceSource.LAST_PRICE,
                        timestampMillis = nowMillis
                    )
                )
                if (prefs.isEnabled(TradeAlertType.CONNECTION_LOST)) {
                    notifications += buildNotification(
                        trade = trade,
                        alertType = TradeAlertType.CONNECTION_LOST,
                        title = "CONNECTION LOST • ${trade.originalSignal.symbol}",
                        message = detail,
                        price = trade.lastTradedPrice ?: trade.actualEntryPrice,
                        priceSource = null,
                        nowMillis = nowMillis
                    )
                }
            }
        } else if (isConnected && wasLost && !wasHealthy && outageCount > 0) {
            val key = "${TradeAlertType.TRACKING_RESTORED.name}_$outageCount"
            if (fired.add(key)) {
                events.add(
                    0,
                    TradeEventRecord(
                        id = UUID.randomUUID().toString(),
                        eventType = TradeAlertType.TRACKING_RESTORED.name,
                        title = "Tracking Restored (${nextStatus.label})",
                        detail = "Live market stream reconnected for ${trade.originalSignal.symbol}.",
                        price = trade.lastTradedPrice,
                        priceSource = TradePriceSource.LAST_PRICE,
                        timestampMillis = nowMillis
                    )
                )
                if (prefs.isEnabled(TradeAlertType.TRACKING_RESTORED)) {
                    notifications += buildNotification(
                        trade = trade,
                        alertType = TradeAlertType.TRACKING_RESTORED,
                        title = "TRACKING RESTORED • ${trade.originalSignal.symbol}",
                        message = "Live price feed reconnected via ${nextStatus.label}.",
                        price = trade.lastTradedPrice ?: trade.actualEntryPrice,
                        priceSource = null,
                        nowMillis = nowMillis
                    )
                }
            }
        }

        return TradeEvaluationOutcome(
            updatedTrade = trade.copy(
                connectionStatus = nextStatus,
                connectionOutageCount = outageCount,
                firedNotificationKeys = fired,
                eventHistory = events
            ),
            notifications = notifications
        )
    }

    fun confirmPartialExit(
        trade: TrackedTradeRecord,
        exitedQty: Double,
        exitPrice: Double,
        priceSource: TradePriceSource,
        milestoneLabel: String,
        nowMillis: Long = System.currentTimeMillis(),
        prefs: TradeNotificationPreferences? = null,
        isExchangeVerified: Boolean = false,
        emitBookedNotification: Boolean = false
    ): TradeEvaluationOutcome {
        if (exitedQty <= 0.0 || exitedQty > trade.remainingQuantity + 1e-9) {
            return TradeEvaluationOutcome(trade, emptyList(), rejectedReason = "Invalid partial exit quantity.")
        }
        if (exitPrice <= 0.0 || !exitPrice.isFinite()) {
            return TradeEvaluationOutcome(trade, emptyList(), rejectedReason = "Exit price must be positive.")
        }

        val clampedQty = exitedQty.coerceAtMost(trade.remainingQuantity)
        val multiplier = trade.contractSpec.contractMultiplier
        val grossPnl = when (trade.originalSignal.direction) {
            TradeDirection.LONG -> (exitPrice - trade.actualEntryPrice) * clampedQty * multiplier
            TradeDirection.SHORT -> (trade.actualEntryPrice - exitPrice) * clampedQty * multiplier
        }
        val startTime = trade.confirmedAtMillis ?: trade.createdAtMillis
        val realizedCost = RiskManagementEngine.calculateRealizedTradeCost(
            isShort = trade.originalSignal.direction == TradeDirection.SHORT,
            entryPrice = trade.actualEntryPrice,
            exitPrice = exitPrice,
            quantity = clampedQty,
            contractMultiplier = multiplier,
            takerFeeRatePct = trade.takerFeeRatePct,
            estimatedFundingCostPct = trade.estimatedFundingCostPct,
            fundingRate = trade.entryFundingRate,
            entryTimeMillis = startTime,
            exitTimeMillis = nowMillis
        )
        val netRealized = grossPnl - realizedCost.totalCostUsd

        val newRemaining = (trade.remainingQuantity - clampedQty).let {
            if (it < trade.contractSpec.minQty * 0.5) 0.0 else it
        }
        val record = PartialExitRecord(
            id = UUID.randomUUID().toString(),
            milestone = milestoneLabel,
            exitedQty = clampedQty,
            exitPrice = exitPrice,
            priceSource = priceSource,
            realizedNetPnlUsd = netRealized,
            confirmedAtMillis = nowMillis,
            note = "${if (isExchangeVerified) "Verified" else "User-confirmed"} partial close ($clampedQty @ ${fmt(exitPrice)})"
        )
        val event = TradeEventRecord(
            id = UUID.randomUUID().toString(),
            eventType = "PARTIAL_EXIT_CONFIRMED",
            title = "Partial Exit Confirmed ($milestoneLabel)",
            detail = "Exited $clampedQty @ ${fmt(exitPrice)} • Realized ${fmtSignedUsd(netRealized)} • Remaining $newRemaining",
            price = exitPrice,
            priceSource = priceSource,
            timestampMillis = nowMillis
        )
        val nextLifecycle = if (newRemaining <= 0.0) {
            if (trade.tp3Hit || trade.lifecycleState == TradeLifecycleState.TP3_HIT) TradeLifecycleState.TP3_HIT else TradeLifecycleState.MANUALLY_CLOSED
        } else trade.lifecycleState
        val updated = trade.copy(
            remainingQuantity = newRemaining,
            confirmedRealizedPnlUsd = trade.confirmedRealizedPnlUsd + netRealized,
            lifecycleState = nextLifecycle,
            closedAtMillis = if (newRemaining <= 0.0) nowMillis else trade.closedAtMillis,
            partialExits = listOf(record) + trade.partialExits,
            eventHistory = listOf(event) + trade.eventHistory
        )

        val notifications = mutableListOf<TradeNotificationEvent>()
        val upperMilestone = milestoneLabel.uppercase(Locale.US)
        if (emitBookedNotification && newRemaining > 0.0) {
            val alertType = when {
                upperMilestone.contains("TP1") -> TradeAlertType.TP1_PARTIALLY_BOOKED
                upperMilestone.contains("TP2") -> TradeAlertType.TP2_PARTIALLY_BOOKED
                else -> TradeAlertType.PARTIAL_EXIT_CONFIRMED
            }
            if (prefs == null || prefs.isEnabled(alertType)) {
                notifications += buildNotification(
                    trade = updated,
                    alertType = alertType,
                    title = "$milestoneLabel Booked • ${updated.originalSignal.symbol} ${updated.originalSignal.direction.label}",
                    message = "Closed $clampedQty @ ${fmt(exitPrice)} (${fmtSignedUsd(netRealized)}) • Remaining $newRemaining",
                    price = exitPrice,
                    priceSource = priceSource,
                    nowMillis = nowMillis
                )
            }
        }
        if (newRemaining <= 0.0 && (prefs == null || prefs.isEnabled(TradeAlertType.FINAL_TRADE_SUMMARY))) {
            val summary = buildVerifiedFinalTradeSummary(
                trade = updated,
                exitReason = milestoneLabel,
                finalSliceQty = 0.0,
                finalSlicePrice = exitPrice,
                isExchangeVerified = isExchangeVerified,
                nowMillis = nowMillis
            )
            notifications += buildSummaryNotification(updated, summary, nowMillis)
        }
        return TradeEvaluationOutcome(updated, notifications)
    }

    fun editLevels(
        trade: TrackedTradeRecord,
        stopLoss: Double,
        tp1: Double,
        tp2: Double,
        tp3: Double,
        nowMillis: Long = System.currentTimeMillis()
    ): TradeEvaluationOutcome {
        val err = validateEntryInputs(
            direction = trade.originalSignal.direction,
            actualEntryPrice = trade.actualEntryPrice,
            quantity = trade.remainingQuantity.coerceAtLeast(trade.contractSpec.minQty),
            leverage = trade.leverage,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            contractSpec = trade.contractSpec
        )
        if (err != null) return TradeEvaluationOutcome(trade, emptyList(), rejectedReason = err)

        // Allow approaching / hit checks to re-evaluate cleanly for modified levels that were moved outward
        val cleanedKeys = trade.firedNotificationKeys.toMutableSet()
        if (stopLoss != trade.stopLoss) {
            cleanedKeys.remove(TradeAlertType.STOP_LOSS_APPROACHING.name)
        }
        if (tp1 != trade.tp1 && !trade.tp1Hit) cleanedKeys.remove(TradeAlertType.TP1_APPROACHING.name)
        if (tp2 != trade.tp2 && !trade.tp2Hit) cleanedKeys.remove(TradeAlertType.TP2_APPROACHING.name)
        if (tp3 != trade.tp3 && !trade.tp3Hit) cleanedKeys.remove(TradeAlertType.TP3_APPROACHING.name)

        val event = TradeEventRecord(
            id = UUID.randomUUID().toString(),
            eventType = "LEVELS_EDITED",
            title = "SL / TP Levels Updated",
            detail = "Updated SL ${fmt(stopLoss)}, TP1 ${fmt(tp1)}, TP2 ${fmt(tp2)}, TP3 ${fmt(tp3)} (Original signal snapshot preserved).",
            price = trade.lastTradedPrice,
            priceSource = null,
            timestampMillis = nowMillis
        )
        return TradeEvaluationOutcome(
            trade.copy(
                stopLoss = stopLoss,
                tp1 = tp1,
                tp2 = tp2,
                tp3 = tp3,
                firedNotificationKeys = cleanedKeys,
                eventHistory = listOf(event) + trade.eventHistory
            ),
            emptyList()
        )
    }

    fun pauseTracking(trade: TrackedTradeRecord, nowMillis: Long = System.currentTimeMillis()): TrackedTradeRecord {
        if (trade.isPaused || !trade.lifecycleState.isLiveTrackable) return trade
        val event = TradeEventRecord(
            id = UUID.randomUUID().toString(),
            eventType = "TRACKING_PAUSED",
            title = "Monitoring Paused",
            detail = "Local tracking paused by user (does not affect exchange positions).",
            price = trade.lastTradedPrice,
            priceSource = null,
            timestampMillis = nowMillis
        )
        return trade.copy(
            isPaused = true,
            connectionStatus = TrackingConnectionStatus.PAUSED,
            eventHistory = listOf(event) + trade.eventHistory
        )
    }

    fun resumeTracking(trade: TrackedTradeRecord, nowMillis: Long = System.currentTimeMillis()): TrackedTradeRecord {
        if (!trade.isPaused || !trade.lifecycleState.isLiveTrackable) return trade
        val event = TradeEventRecord(
            id = UUID.randomUUID().toString(),
            eventType = "TRACKING_RESUMED",
            title = "Monitoring Resumed",
            detail = "Live market monitoring resumed.",
            price = trade.lastTradedPrice,
            priceSource = null,
            timestampMillis = nowMillis
        )
        return trade.copy(
            isPaused = false,
            connectionStatus = TrackingConnectionStatus.RECONNECTING,
            eventHistory = listOf(event) + trade.eventHistory
        )
    }

    fun closeManually(
        trade: TrackedTradeRecord,
        closePrice: Double?,
        nowMillis: Long = System.currentTimeMillis()
    ): TrackedTradeRecord = closeManuallyWithOutcome(
        trade = trade,
        closePrice = closePrice,
        nowMillis = nowMillis
    ).updatedTrade

    fun closeManuallyWithOutcome(
        trade: TrackedTradeRecord,
        closePrice: Double?,
        exitReason: String = "Manual Close",
        isExchangeVerified: Boolean = false,
        prefs: TradeNotificationPreferences = TradeNotificationPreferences(),
        nowMillis: Long = System.currentTimeMillis()
    ): TradeEvaluationOutcome {
        if (trade.lifecycleState.isTerminal) return TradeEvaluationOutcome(trade, emptyList())
        val effectiveClosePrice = closePrice?.takeIf { it > 0.0 } ?: trade.lastTradedPrice ?: trade.lastMarkPrice
        val closingRemaining = trade.remainingQuantity.coerceAtLeast(0.0)
        var finalizedRealized = trade.confirmedRealizedPnlUsd
        if (effectiveClosePrice != null && closingRemaining > 0.0) {
            val multiplier = trade.contractSpec.contractMultiplier
            val gross = when (trade.originalSignal.direction) {
                TradeDirection.LONG -> (effectiveClosePrice - trade.actualEntryPrice) * closingRemaining * multiplier
                TradeDirection.SHORT -> (trade.actualEntryPrice - effectiveClosePrice) * closingRemaining * multiplier
            }
            val startTime = trade.confirmedAtMillis ?: trade.createdAtMillis
            val realizedCost = RiskManagementEngine.calculateRealizedTradeCost(
                isShort = trade.originalSignal.direction == TradeDirection.SHORT,
                entryPrice = trade.actualEntryPrice,
                exitPrice = effectiveClosePrice,
                quantity = closingRemaining,
                contractMultiplier = multiplier,
                takerFeeRatePct = trade.takerFeeRatePct,
                estimatedFundingCostPct = trade.estimatedFundingCostPct,
                fundingRate = trade.entryFundingRate,
                entryTimeMillis = startTime,
                exitTimeMillis = nowMillis
            )
            finalizedRealized += (gross - realizedCost.totalCostUsd)
        }
        val event = TradeEventRecord(
            id = UUID.randomUUID().toString(),
            eventType = TradeLifecycleState.MANUALLY_CLOSED.name,
            title = "Trade Manually Closed",
            detail = "User closed local tracking @ ${effectiveClosePrice?.let(::fmt) ?: "last known"} • Confirmed Realized ${fmtSignedUsd(finalizedRealized)}.",
            price = effectiveClosePrice,
            priceSource = if (effectiveClosePrice != null) TradePriceSource.LAST_PRICE else null,
            timestampMillis = nowMillis
        )
        val updated = trade.copy(
            lifecycleState = TradeLifecycleState.MANUALLY_CLOSED,
            isPaused = false,
            remainingQuantity = 0.0,
            confirmedRealizedPnlUsd = finalizedRealized,
            closedAtMillis = nowMillis,
            eventHistory = listOf(event) + trade.eventHistory
        )
        val notifications = mutableListOf<TradeNotificationEvent>()
        if (prefs.isEnabled(TradeAlertType.FINAL_TRADE_SUMMARY)) {
            val summary = buildVerifiedFinalTradeSummary(
                trade = updated,
                exitReason = exitReason,
                finalSliceQty = closingRemaining,
                finalSlicePrice = effectiveClosePrice,
                isExchangeVerified = isExchangeVerified,
                nowMillis = nowMillis
            )
            notifications += buildSummaryNotification(updated, summary, nowMillis)
        }
        return TradeEvaluationOutcome(updated, notifications)
    }

    fun buildVerifiedFinalTradeSummary(
        trade: TrackedTradeRecord,
        exitReason: String,
        finalSliceQty: Double = 0.0,
        finalSlicePrice: Double? = null,
        isExchangeVerified: Boolean = false,
        nowMillis: Long = trade.closedAtMillis ?: System.currentTimeMillis()
    ): VerifiedFinalTradeSummary {
        val multiplier = trade.contractSpec.contractMultiplier
        val entry = trade.actualEntryPrice
        val startTime = trade.confirmedAtMillis ?: trade.createdAtMillis
        val durationMillis = (nowMillis - startTime).coerceAtLeast(1L)

        var totalClosedQty = trade.partialExits.sumOf { it.exitedQty.coerceAtLeast(0.0) }
        var weightedExitNotional = trade.partialExits.sumOf { it.exitedQty.coerceAtLeast(0.0) * it.exitPrice }

        val effectiveFinalPrice = finalSlicePrice?.takeIf { it > 0.0 } ?: trade.lastTradedPrice ?: trade.lastMarkPrice ?: entry
        if (finalSliceQty > 0.0) {
            totalClosedQty += finalSliceQty
            weightedExitNotional += finalSliceQty * effectiveFinalPrice
        }
        if (totalClosedQty <= 0.0) {
            totalClosedQty = trade.initialQuantity.coerceAtLeast(0.0)
            weightedExitNotional = totalClosedQty * effectiveFinalPrice
        }

        val avgExitPrice = if (totalClosedQty > 0.0) weightedExitNotional / totalClosedQty else effectiveFinalPrice
        val isShort = trade.originalSignal.direction == TradeDirection.SHORT
        val grossPnlUsd = when (trade.originalSignal.direction) {
            TradeDirection.LONG -> (avgExitPrice - entry) * totalClosedQty * multiplier
            TradeDirection.SHORT -> (entry - avgExitPrice) * totalClosedQty * multiplier
        }
        val cost = RiskManagementEngine.calculateRealizedTradeCost(
            isShort = isShort,
            entryPrice = entry,
            exitPrice = avgExitPrice,
            quantity = totalClosedQty,
            contractMultiplier = multiplier,
            takerFeeRatePct = trade.takerFeeRatePct,
            estimatedFundingCostPct = trade.estimatedFundingCostPct,
            fundingRate = trade.entryFundingRate,
            entryTimeMillis = startTime,
            exitTimeMillis = nowMillis
        )
        val feesUsd = cost.entryFeeUsd + cost.exitFeeUsd
        val fundingUsd = cost.fundingCostUsd
        val netRealizedPnlUsd = trade.confirmedRealizedPnlUsd.takeIf { it != 0.0 || trade.partialExits.isNotEmpty() || finalSliceQty > 0.0 }
            ?: (grossPnlUsd - feesUsd - fundingUsd)

        val initialNotional = entry * trade.initialQuantity * multiplier
        val initialMarginUsd = if (trade.leverage > 0) initialNotional / trade.leverage else initialNotional
        val roiPct = if (initialMarginUsd > 0.0) (netRealizedPnlUsd / initialMarginUsd) * 100.0 else 0.0

        return VerifiedFinalTradeSummary(
            summaryId = "SUM_${trade.tradeId}_$nowMillis",
            tradeId = trade.tradeId,
            signalId = trade.originalSignal.signalId,
            symbol = trade.originalSignal.symbol,
            direction = trade.originalSignal.direction,
            timeframeCode = trade.originalSignal.timeframeCode,
            entryPrice = entry,
            averageExitPrice = avgExitPrice,
            closedQuantity = totalClosedQty,
            leverage = trade.leverage,
            grossPnlUsd = grossPnlUsd,
            feesUsd = feesUsd,
            fundingUsd = fundingUsd,
            netRealizedPnlUsd = netRealizedPnlUsd,
            roiPct = roiPct,
            durationMillis = durationMillis,
            exitReason = exitReason,
            finalStatus = if (isExchangeVerified) "VERIFIED CLOSED" else "CLOSED",
            isExchangeVerified = isExchangeVerified,
            closedAtMillis = nowMillis
        )
    }

    private fun buildSummaryNotification(
        trade: TrackedTradeRecord,
        summary: VerifiedFinalTradeSummary,
        nowMillis: Long
    ): TradeNotificationEvent = TradeNotificationEvent(
        id = UUID.randomUUID().toString(),
        tradeId = trade.tradeId,
        symbol = trade.originalSignal.symbol,
        timeframeCode = trade.originalSignal.timeframeCode,
        direction = trade.originalSignal.direction,
        alertType = TradeAlertType.FINAL_TRADE_SUMMARY,
        title = "${summary.symbol} Closed • Net ${fmtSignedUsd(summary.netRealizedPnlUsd)}",
        message = "Entry ${fmt(summary.entryPrice)} → Avg Exit ${fmt(summary.averageExitPrice)} • ${summary.exitReason}",
        triggerPrice = summary.averageExitPrice,
        priceSource = TradePriceSource.LAST_PRICE,
        stopLoss = trade.stopLoss,
        tp1 = trade.tp1,
        isEstimatedPnl = false,
        timestampMillis = nowMillis,
        priority = NotificationEventPriority.HIGH,
        eventVersion = 1,
        finalSummary = summary
    )

    /**
     * Evaluates an active tracked trade against causal Step 4 reversal analysis.
     * STRICT SAFETY INVARIANT: Emits non-destructive advisory warnings ONLY.
     * Never closes, reverses, resizes, or modifies Stop Loss / Take Profit levels.
     */
    fun evaluateReversalWarning(
        trade: TrackedTradeRecord,
        reversal: TrendReversalAnalysis?,
        prefs: TradeNotificationPreferences,
        nowMillis: Long = System.currentTimeMillis()
    ): TradeEvaluationOutcome {
        if (reversal == null || !trade.lifecycleState.isLiveTrackable || trade.isPaused) {
            return TradeEvaluationOutcome(trade, emptyList())
        }
        val symbolMatches = trade.originalSignal.symbol.equals(reversal.symbol.ifBlank { trade.originalSignal.symbol }, ignoreCase = true)
        if (!symbolMatches) return TradeEvaluationOutcome(trade, emptyList())

        val opposesTrade = when (trade.originalSignal.direction) {
            TradeDirection.LONG -> reversal.reversalDirection == ReversalDirection.BEARISH_REVERSAL
            TradeDirection.SHORT -> reversal.reversalDirection == ReversalDirection.BULLISH_REVERSAL
        }
        if (!opposesTrade) return TradeEvaluationOutcome(trade, emptyList())

        val significant = reversal.lifecycleState == ReversalLifecycleState.REVERSAL_CONFIRMED ||
            reversal.riskLevel.severityRank >= ReversalRiskLevel.HIGH.severityRank
        if (!significant) return TradeEvaluationOutcome(trade, emptyList())

        val candleStamp = reversal.evaluatedAtCandleMillis.takeIf { it > 0L } ?: (nowMillis / 60_000L)
        val dedupeKey = "${TradeAlertType.REVERSAL_WARNING.name}_${reversal.reversalDirection.name}_${reversal.riskLevel.name}_$candleStamp"
        val fired = trade.firedNotificationKeys.toMutableSet()
        if (!fired.add(dedupeKey)) {
            return TradeEvaluationOutcome(trade, emptyList())
        }

        val currentRefPrice = trade.lastTradedPrice ?: trade.lastMarkPrice ?: trade.actualEntryPrice
        val topReason = reversal.supportingEvidence.firstOrNull() ?: reversal.summary
        val warningDetail = "WARNING ONLY (${reversal.riskLevel.label}, ${reversal.reversalRiskScore}/100, ${reversal.lifecycleState.label}): $topReason. No automatic SL/TP or position changes performed."
        val eventRecord = TradeEventRecord(
            id = UUID.randomUUID().toString(),
            eventType = TradeAlertType.REVERSAL_WARNING.name,
            title = "Reversal Risk Warning • ${reversal.reversalRiskScore}/100 (${reversal.riskLevel.label})",
            detail = warningDetail,
            price = currentRefPrice,
            priceSource = TradePriceSource.LAST_PRICE,
            timestampMillis = nowMillis
        )

        val notifications = if (prefs.isEnabled(TradeAlertType.REVERSAL_WARNING)) {
            listOf(
                buildNotification(
                    trade = trade,
                    alertType = TradeAlertType.REVERSAL_WARNING,
                    title = "REVERSAL WARNING • ${trade.originalSignal.symbol} ${trade.originalSignal.direction.label}",
                    message = "${reversal.riskLevel.label} (${reversal.reversalRiskScore}/100) — Review position manually. Tracking only.",
                    price = currentRefPrice,
                    priceSource = TradePriceSource.LAST_PRICE,
                    nowMillis = nowMillis
                )
            )
        } else emptyList()

        // Preserve stopLoss, tp1, tp2, tp3, remainingQuantity, and lifecycleState untouched!
        val updated = trade.copy(
            firedNotificationKeys = fired,
            eventHistory = (listOf(eventRecord) + trade.eventHistory).take(80)
        )
        return TradeEvaluationOutcome(updated, notifications)
    }

    private fun isSlBreached(direction: TradeDirection, price: Double, stopLoss: Double): Boolean =
        when (direction) {
            TradeDirection.LONG -> price <= stopLoss
            TradeDirection.SHORT -> price >= stopLoss
        }

    private fun isTargetReached(direction: TradeDirection, price: Double, target: Double): Boolean =
        when (direction) {
            TradeDirection.LONG -> price >= target
            TradeDirection.SHORT -> price <= target
        }

    internal fun isApproachingLevel(
        direction: TradeDirection,
        entry: Double,
        current: Double,
        level: Double,
        isStopLoss: Boolean,
        thresholdRatio: Double
    ): Boolean {
        val originalDistance = abs(entry - level)
        if (originalDistance <= 0.0) return false
        val currentDistance = abs(current - level)
        val band = originalDistance * thresholdRatio
        if (currentDistance > band) return false
        // Only trigger approaching if price has moved in the direction of the level and not already crossed it
        return if (!isStopLoss) {
            when (direction) {
                TradeDirection.LONG -> current > entry && current < level
                TradeDirection.SHORT -> current < entry && current > level
            }
        } else {
            when (direction) {
                TradeDirection.LONG -> current < entry && current > level
                TradeDirection.SHORT -> current > entry && current < level
            }
        }
    }

    private fun targetDistancePct(direction: TradeDirection, current: Double, target: Double): Double {
        if (current <= 0.0) return 0.0
        return when (direction) {
            TradeDirection.LONG -> ((target - current) / current) * 100.0
            TradeDirection.SHORT -> ((current - target) / current) * 100.0
        }
    }

    private fun roundToStep(value: Double, step: Double): Double {
        if (step <= 0.0 || !value.isFinite()) return value
        val steps = floor(value / step + 1e-9)
        return round(steps * step * 1_000_000.0) / 1_000_000.0
    }

    private fun buildNotification(
        trade: TrackedTradeRecord,
        alertType: TradeAlertType,
        title: String,
        message: String,
        price: Double,
        priceSource: TradePriceSource?,
        nowMillis: Long
    ): TradeNotificationEvent = TradeNotificationEvent(
        id = UUID.randomUUID().toString(),
        tradeId = trade.tradeId,
        symbol = trade.originalSignal.symbol,
        timeframeCode = trade.originalSignal.timeframeCode,
        direction = trade.originalSignal.direction,
        alertType = alertType,
        title = title,
        message = message,
        triggerPrice = price,
        priceSource = priceSource,
        stopLoss = trade.stopLoss,
        tp1 = trade.tp1,
        isEstimatedPnl = !trade.lifecycleState.isTerminal,
        timestampMillis = nowMillis
    )

    /**
     * Evaluates active trade against Smart Risk Management rules:
     * 1. Fee-aware Break-Even (moves SL to entry + fee/slippage buffer once price reaches trigger).
     * 2. ATR / Swing Trailing SL (tightens SL monotonically as price advances).
     */
    fun evaluateSmartRiskManagement(
        trade: TrackedTradeRecord,
        currentPrice: Double,
        atr: Double?,
        config: BotConfig,
        prefs: TradeNotificationPreferences,
        nowMillis: Long = System.currentTimeMillis(),
        swingAnchor: Double? = null,
        structuralObstacle: Double? = null
    ): TradeEvaluationOutcome {
        if (!config.smartRiskManagementEnabled || !trade.lifecycleState.isLiveTrackable || trade.isPaused) {
            return TradeEvaluationOutcome(trade, emptyList())
        }
        if (!currentPrice.isFinite() || currentPrice <= 0.0) {
            return TradeEvaluationOutcome(trade, emptyList())
        }

        val dir = trade.originalSignal.direction
        val entry = trade.actualEntryPrice
        var working = trade
        val events = working.eventHistory.toMutableList()
        val fired = working.firedNotificationKeys.toMutableSet()
        val notifications = mutableListOf<TradeNotificationEvent>()

        val initialRisk = abs(entry - trade.originalSignal.stopLoss).takeIf { it > 0.0 }
            ?: abs(entry - working.stopLoss)
        if (initialRisk <= 0.0) return TradeEvaluationOutcome(trade, emptyList())

        val favorableMove = when (dir) {
            TradeDirection.LONG -> currentPrice - entry
            TradeDirection.SHORT -> entry - currentPrice
        }
        val currentR = favorableMove / initialRisk

        // 1. Fee-aware Break-Even (moves SL to entry + fee/slippage buffer once price reaches trigger)
        if (config.autoBreakEvenEnabled && (working.lifecycleState == TradeLifecycleState.ACTIVE || working.lifecycleState == TradeLifecycleState.TRAILING) && currentR >= config.breakEvenTriggerR) {
            val beSl = RiskManagementEngine.calculateFeeAwareBreakEvenStopLoss(
                isShort = dir == TradeDirection.SHORT,
                entryPrice = entry,
                currentStopLoss = working.stopLoss,
                takerFeeRatePct = working.takerFeeRatePct,
                slippagePct = working.slippagePct
            )
            val isBetterSl = when (dir) {
                TradeDirection.LONG -> beSl > working.stopLoss
                TradeDirection.SHORT -> beSl < working.stopLoss
            }
            if (isBetterSl) {
                val key = TradeAlertType.BREAK_EVEN_TRIGGERED.name
                if (fired.add(key)) {
                    val detail = "Price reached ${String.format(Locale.US, "%.2f", currentR)}R (>= ${config.breakEvenTriggerR}R). SL moved to break-even @ ${fmt(beSl)} (covering fees & slippage buffer)."
                    events.add(
                        0,
                        TradeEventRecord(
                            id = UUID.randomUUID().toString(),
                            eventType = key,
                            title = "Break-Even SL Triggered",
                            detail = detail,
                            price = currentPrice,
                            priceSource = TradePriceSource.LAST_PRICE,
                            timestampMillis = nowMillis
                        )
                    )
                    if (prefs.isEnabled(TradeAlertType.BREAK_EVEN_TRIGGERED)) {
                        notifications += buildNotification(
                            trade = working,
                            alertType = TradeAlertType.BREAK_EVEN_TRIGGERED,
                            title = "BREAK-EVEN SL • ${working.originalSignal.symbol} ${dir.label}",
                            message = detail,
                            price = currentPrice,
                            priceSource = null,
                            nowMillis = nowMillis
                        )
                    }
                }
                working = working.copy(
                    stopLoss = beSl,
                    lifecycleState = TradeLifecycleState.BREAK_EVEN,
                    firedNotificationKeys = fired,
                    eventHistory = events
                )
            }
        }

        // 2. Profit Lock Floor Protection
        if (config.profitLockFloorEnabled && working.lifecycleState.isLiveTrackable) {
            val plOutcome = RiskManagementEngine.calculateProfitLockFloor(
                isShort = dir == TradeDirection.SHORT,
                entryPrice = entry,
                currentStopLoss = working.stopLoss,
                peakPrice = currentPrice,
                initialRisk = initialRisk,
                triggerR = config.profitLockTriggerR,
                floorPct = config.profitLockFloorPct
            )
            if (plOutcome.isTightened) {
                val plKey = "${TradeAlertType.PROFIT_LOCK_ACTIVATED.name}_${nowMillis / 300_000L}"
                if (fired.add(plKey)) {
                    events.add(
                        0,
                        TradeEventRecord(
                            id = UUID.randomUUID().toString(),
                            eventType = TradeAlertType.PROFIT_LOCK_ACTIVATED.name,
                            title = "Profit Lock Floor Engaged",
                            detail = plOutcome.reason,
                            price = currentPrice,
                            priceSource = TradePriceSource.LAST_PRICE,
                            timestampMillis = nowMillis
                        )
                    )
                    if (prefs.isEnabled(TradeAlertType.PROFIT_LOCK_ACTIVATED)) {
                        notifications += buildNotification(
                            trade = working,
                            alertType = TradeAlertType.PROFIT_LOCK_ACTIVATED,
                            title = "PROFIT LOCK • ${working.originalSignal.symbol} ${dir.label}",
                            message = plOutcome.reason,
                            price = currentPrice,
                            priceSource = null,
                            nowMillis = nowMillis
                        )
                    }
                }
                working = working.copy(
                    stopLoss = plOutcome.newStopLoss,
                    firedNotificationKeys = fired,
                    eventHistory = events
                )
            }
        }

        // 3. Smart Trailing Stop Loss (ATR, swing anchor, structural levels)
        if (config.trailingSlEnabled && working.lifecycleState.isLiveTrackable) {
            val trailOutcome = RiskManagementEngine.calculateSmartTrailingStopLoss(
                isShort = dir == TradeDirection.SHORT,
                currentPrice = currentPrice,
                currentStopLoss = working.stopLoss,
                entryPrice = entry,
                atr = atr,
                atrMultiplier = config.trailingSlAtrMultiplier,
                trailingType = config.trailingStopType,
                swingAnchor = swingAnchor,
                structuralObstacle = structuralObstacle
            )
            if (trailOutcome.isTightened) {
                val trailKey = "${TradeAlertType.TRAILING_SL_UPDATED.name}_${nowMillis / 300_000L}"
                if (fired.add(trailKey)) {
                    events.add(
                        0,
                        TradeEventRecord(
                            id = UUID.randomUUID().toString(),
                            eventType = TradeAlertType.TRAILING_SL_UPDATED.name,
                            title = "Trailing SL Tightened",
                            detail = trailOutcome.reason,
                            price = currentPrice,
                            priceSource = TradePriceSource.LAST_PRICE,
                            timestampMillis = nowMillis
                        )
                    )
                    if (prefs.isEnabled(TradeAlertType.TRAILING_SL_UPDATED)) {
                        notifications += buildNotification(
                            trade = working,
                            alertType = TradeAlertType.TRAILING_SL_UPDATED,
                            title = "TRAILING SL • ${working.originalSignal.symbol} ${dir.label}",
                            message = trailOutcome.reason,
                            price = currentPrice,
                            priceSource = null,
                            nowMillis = nowMillis
                        )
                    }
                }
                val nextState = if (working.lifecycleState == TradeLifecycleState.ACTIVE) TradeLifecycleState.TRAILING else working.lifecycleState
                working = working.copy(
                    stopLoss = trailOutcome.newStopLoss,
                    lifecycleState = nextState,
                    firedNotificationKeys = fired,
                    eventHistory = events
                )
            }
        }

        return TradeEvaluationOutcome(working, notifications)
    }

    private fun fmt(price: Double): String = when {
        price >= 100.0 -> String.format(Locale.US, "%,.2f", price)
        price >= 1.0 -> String.format(Locale.US, "%.4f", price)
        else -> String.format(Locale.US, "%.6f", price)
    }

    private fun fmtSignedPct(pct: Double): String =
        "${if (pct >= 0.0) "+" else ""}${String.format(Locale.US, "%.2f", pct)}%"

    private fun fmtSignedUsd(usd: Double): String =
        "${if (usd >= 0.0) "+" else "-"}$${String.format(Locale.US, "%,.2f", abs(usd))}"
}
