package com.example.profitmanagement

import android.content.Context
import com.example.data.BotPreferencesStore
import com.example.data.ExchangeOrderStatus
import com.example.data.FuturesRepository
import com.example.data.ProfitGuidanceStore
import com.example.model.AdaptiveRunnerAssessment
import com.example.model.AdaptiveRunnerState
import com.example.model.AdaptiveTp1Assessment
import com.example.model.AdaptiveTp1Decision
import com.example.model.BotConfig
import com.example.model.ChartAnalysis
import com.example.model.ConfirmationActionType
import com.example.model.ExchangePositionSnapshot
import com.example.model.ExchangePositionSyncResult
import com.example.model.ExecutionAuditRecord
import com.example.model.GeminiPositionAnalysis
import com.example.model.GuidanceHistoryItem
import com.example.model.InstrumentTradingRules
import com.example.model.IntelligentExitDecision
import com.example.model.ManualPositionDraft
import com.example.model.MarketPriceTick
import com.example.model.MonitoredPositionState
import com.example.model.PendingConfirmationRecommendation
import com.example.model.PositionMarketContext
import com.example.model.ProfitConfirmationStatus
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidanceAlertPreferences
import com.example.model.ProfitGuidanceNotification
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitLifecycleState
import com.example.model.ProfitPositionSide
import com.example.model.ProgressiveExitAction
import com.example.model.ProgressiveExitAssessment
import com.example.model.ReversalExitAssessment
import com.example.model.ReversalExitTier
import com.example.model.Timeframe
import com.example.model.TrailingStopAdvice
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Component L: TradeGuidanceCoordinator
 * Unified Single Source of Truth for AI Position Tracking & Profit Management:
 * - Tracks Manual Open Positions (LONG & SHORT, fed by live Binance Futures WS/REST data,
 *   no exchange API keys required) AND Bybit-Synced Positions seamlessly in one lifecycle store.
 * - Evaluates Progressive Exit Engine (20–300%+ ROI checkpoints & Extended Trend Mode),
 *   Profit Giveback Prevention Engine, Adaptive TP1, Adaptive Profit Runner,
 *   3-tier Fee-Aware Break-Even, Monotonic Trailing Protection, and Early Reversal exits.
 * - Strictly MANUAL EXECUTION / CONFIRMATION ONLY: AI NEVER opens, modifies, or closes positions automatically.
 */
class TradeGuidanceCoordinator(
    private val positionReader: ExchangePositionReader = ExchangePositionRouter(),
    private val profitExecutor: BybitProfitExecutor = BybitProfitExecutionService(),
    private val marketRefreshMinIntervalMillis: Long = 20_000L,
    private val maxClosedHistoryToKeep: Int = 50
) {
    private val cycleMutex = Mutex()
    private val marketCache = ConcurrentHashMap<String, CachedMarketAnalysis>()
    private val rulesCache = ConcurrentHashMap<String, InstrumentTradingRules>()

    private data class CachedMarketAnalysis(
        val analysis: ChartAnalysis,
        val fetchedAtMillis: Long
    )

    data class CycleEvaluationOutput(
        val updatedSnapshot: ProfitGuidancePersistedSnapshot,
        val newlyEmittedNotifications: List<ProfitGuidanceNotification>
    )

    fun latestChartAnalysisForSymbol(symbol: String): ChartAnalysis? {
        return marketCache[symbol.trim().uppercase(Locale.US)]?.analysis
    }

    suspend fun ensureLegacyMigration(
        context: Context,
        store: ProfitGuidanceStore,
        prefsStore: BotPreferencesStore,
        nowMillis: Long = System.currentTimeMillis()
    ): ProfitGuidancePersistedSnapshot = cycleMutex.withLock {
        LegacyTradeMigration.migrateIfNeeded(context, store, prefsStore, nowMillis)
    }

    suspend fun openManualPosition(
        context: Context,
        store: ProfitGuidanceStore,
        repository: FuturesRepository?,
        config: BotConfig,
        draft: ManualPositionDraft,
        liveTick: MarketPriceTick? = null,
        explicitAnalysis: ChartAnalysis? = null,
        supabaseRepo: ProfitGuidanceSupabaseRepository? = null,
        supabaseUserId: String? = null,
        supabaseAccessToken: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<MonitoredPositionState> = cycleMutex.withLock {
        val cleanSymbol = draft.symbol.trim().uppercase(Locale.US)
        if (cleanSymbol.isBlank()) return@withLock Result.failure(IllegalArgumentException("Symbol is required."))
        if (!draft.entryPrice.isFinite() || draft.entryPrice <= 0.0) {
            return@withLock Result.failure(IllegalArgumentException("Entry price must be greater than zero."))
        }
        if (!draft.quantity.isFinite() || draft.quantity <= 0.0) {
            return@withLock Result.failure(IllegalArgumentException("Quantity must be greater than zero."))
        }
        val cleanLev = draft.leverage.takeIf { it.isFinite() && it >= 1.0 }?.coerceIn(1.0, 125.0) ?: 10.0
        val cleanSl = draft.stopLoss?.takeIf { it.isFinite() && it > 0.0 }
        if (cleanSl != null) {
            if (!draft.side.isShort && cleanSl >= draft.entryPrice) {
                return@withLock Result.failure(IllegalArgumentException("LONG Stop Loss must sit below entry price."))
            }
            if (draft.side.isShort && cleanSl <= draft.entryPrice) {
                return@withLock Result.failure(IllegalArgumentException("SHORT Stop Loss must sit above entry price."))
            }
        }

        val analysis = explicitAnalysis ?: if (repository != null) {
            getOrFetchAnalysis(cleanSymbol, repository, config, forceRefresh = false, nowMillis = nowMillis)
        } else {
            marketCache[cleanSymbol]?.analysis
        }
        if (analysis != null) {
            marketCache[cleanSymbol] = CachedMarketAnalysis(analysis, nowMillis)
        }

        val currentPrice = liveTick?.lastPrice?.takeIf { it > 0.0 }
            ?: liveTick?.markPrice?.takeIf { it > 0.0 }
            ?: analysis?.ticker?.lastPrice?.takeIf { it > 0.0 }
            ?: draft.entryPrice
        val markPrice = liveTick?.markPrice?.takeIf { it > 0.0 }
            ?: analysis?.ticker?.markPrice?.takeIf { it > 0.0 }
            ?: currentPrice

        val positionId = UUID.randomUUID().toString()
        val positionKey = "MANUAL:$positionId"
        val snapshot = store.getSnapshot()

        val createdState = createInitialManualPositionState(
            lifecycleId = positionId,
            positionKey = positionKey,
            draft = draft.copy(symbol = cleanSymbol, leverage = cleanLev, stopLoss = cleanSl),
            liveLastPrice = currentPrice,
            liveMarkPrice = markPrice,
            analysis = analysis,
            takerFeeRatePct = config.takerFeeRatePct,
            slippagePct = config.slippagePct,
            fundingRatePer8hPct = config.estimatedFundingCostPct,
            breakEvenTriggerR = config.breakEvenTriggerR,
            trailingSlAtrMultiplier = config.trailingSlAtrMultiplier,
            profitLockTriggerR = config.profitLockTriggerR,
            profitLockFloorPct = config.profitLockFloorPct,
            nowMillis = nowMillis
        )

        val (emittedNotifs, keys) = TradeGuidanceNotificationManager.evaluateNotifications(
            previous = null,
            current = createdState,
            prefs = snapshot.alertPreferences,
            nowMillis = nowMillis
        )
        val savedPos = createdState.copy(firedNotificationKeys = keys.toList())
        val updatedSnapshot = snapshot.copy(
            activePositions = listOf(savedPos) + snapshot.activePositions,
            notifications = (emittedNotifs + snapshot.notifications).distinctBy { it.dedupKey }.take(100),
            lastExchangeSyncMillis = maxOf(snapshot.lastExchangeSyncMillis, nowMillis)
        )
        store.saveSnapshot(updatedSnapshot)

        for (notif in emittedNotifs) {
            TradeGuidanceNotificationManager.postSystemNotification(context, notif)
        }
        syncCloudBestEffort(supabaseRepo, supabaseUserId, supabaseAccessToken, updatedSnapshot)

        Result.success(savedPos)
    }

    suspend fun refreshAndEvaluate(
        context: Context,
        store: ProfitGuidanceStore,
        repository: FuturesRepository,
        config: BotConfig,
        knownSignalRefs: List<Triple<String, ProfitPositionSide, String>>,
        livePricesBySymbol: Map<String, MarketPriceTick> = emptyMap(),
        supabaseRepo: ProfitGuidanceSupabaseRepository? = null,
        supabaseUserId: String? = null,
        supabaseAccessToken: String? = null,
        forceMarketRefresh: Boolean = false,
        nowMillis: Long = System.currentTimeMillis()
    ): CycleEvaluationOutput = cycleMutex.withLock {
        val currentSnapshot = store.getSnapshot()

        val syncResult = if (config.exchangeApiKey.isNotBlank() && config.exchangeApiSecret.isNotBlank()) {
            positionReader.fetchLivePositions(
                apiKey = config.exchangeApiKey,
                apiSecret = config.exchangeApiSecret,
                exchangeType = config.exchangeType,
                nowMillis = nowMillis
            )
        } else {
            ExchangePositionSyncResult(
                isConnected = false,
                hasCredentials = false,
                syncedAtMillis = nowMillis
            )
        }

        val contextsBySymbol = mutableMapOf<String, PositionMarketContext>()
        val rulesBySymbol = mutableMapOf<String, InstrumentTradingRules>()

        // Collect all unique (symbol, side) across both Manual Open Positions AND Exchange Positions
        val symbolSidePairs = buildList {
            currentSnapshot.activePositions.forEach { add(it.symbol to it.side) }
            if (syncResult.isConnected) {
                syncResult.positions.forEach { add(it.symbol to it.side) }
            }
        }.distinctBy { it.first }

        for ((symbol, side) in symbolSidePairs) {
            val analysis = getOrFetchAnalysis(
                symbol = symbol,
                repository = repository,
                config = config,
                forceRefresh = forceMarketRefresh,
                nowMillis = nowMillis
            )
            contextsBySymbol[symbol] = PositionMarketContextFactory.fromChartAnalysis(
                analysis = analysis,
                side = side,
                nowMillis = nowMillis
            )
            if (syncResult.isConnected && !config.exchangeType.trim().uppercase(Locale.US).startsWith("BINANCE")) {
                val cachedRule = rulesCache[symbol]
                val rule = if (cachedRule != null && (nowMillis - cachedRule.fetchedAtMillis) < 30L * 60L * 1000L) {
                    cachedRule
                } else {
                    profitExecutor.fetchInstrumentRules(
                        apiKey = config.exchangeApiKey,
                        apiSecret = config.exchangeApiSecret,
                        exchangeType = config.exchangeType,
                        symbol = symbol,
                        nowMillis = nowMillis
                    ).also { rulesCache[symbol] = it }
                }
                rulesBySymbol[symbol] = rule
            } else {
                rulesBySymbol[symbol] = currentSnapshot.activePositions
                    .firstOrNull { it.symbol == symbol }?.instrumentRules
                    ?: InstrumentTradingRules(symbol = symbol)
            }
        }

        val effectiveTakerFeePct = syncResult.feeRateTakerPct ?: config.takerFeeRatePct

        val evaluated = evaluateCycle(
            currentSnapshot = currentSnapshot,
            syncResult = syncResult,
            marketContextsBySymbol = contextsBySymbol,
            knownSignalRefs = knownSignalRefs,
            livePricesBySymbol = livePricesBySymbol,
            takerFeeRatePct = effectiveTakerFeePct,
            slippagePct = config.slippagePct,
            fundingRatePer8hPct = config.estimatedFundingCostPct,
            breakEvenTriggerR = config.breakEvenTriggerR,
            trailingSlAtrMultiplier = config.trailingSlAtrMultiplier,
            profitLockTriggerR = config.profitLockTriggerR,
            profitLockFloorPct = config.profitLockFloorPct,
            instrumentRulesBySymbol = rulesBySymbol,
            maxClosedHistoryToKeep = maxClosedHistoryToKeep,
            nowMillis = nowMillis
        )

        store.saveSnapshot(evaluated.updatedSnapshot)

        for (notif in evaluated.newlyEmittedNotifications) {
            TradeGuidanceNotificationManager.postSystemNotification(context, notif)
        }

        syncCloudBestEffort(
            supabaseRepo = supabaseRepo,
            supabaseUserId = supabaseUserId,
            supabaseAccessToken = supabaseAccessToken,
            snapshot = evaluated.updatedSnapshot
        )

        evaluated
    }

    /**
     * Lightweight tick-level updater for Manual Open Positions so real-time Binance WebSocket
     * and REST prices update ROI, unrealized PnL, peak giveback, and exit recommendations smoothly.
     */
    suspend fun applyLivePriceTicks(
        context: Context,
        store: ProfitGuidanceStore,
        config: BotConfig,
        ticksBySymbol: Map<String, MarketPriceTick>,
        nowMillis: Long = System.currentTimeMillis()
    ): CycleEvaluationOutput? {
        if (ticksBySymbol.isEmpty()) return null
        return cycleMutex.withLock {
            val snapshot = store.getSnapshot()
            val manualActive = snapshot.activePositions.filter { it.isManualPosition && it.symbol in ticksBySymbol }
            if (manualActive.isEmpty()) return@withLock null

            val cachedContexts = mutableMapOf<String, PositionMarketContext>()
            for (pos in snapshot.activePositions) {
                val cached = marketCache[pos.symbol]?.analysis
                if (cached != null) {
                    val tick = ticksBySymbol[pos.symbol]
                    val tickPrice = tick?.lastPrice ?: tick?.markPrice
                    val patched = if (tickPrice != null && tickPrice > 0.0) {
                        cached.copy(
                            ticker = cached.ticker.copy(
                                lastPrice = tick?.lastPrice ?: cached.ticker.lastPrice,
                                markPrice = tick?.markPrice ?: cached.ticker.markPrice
                            ),
                            analyzedAtMillis = maxOf(cached.analyzedAtMillis, nowMillis)
                        )
                    } else cached
                    cachedContexts[pos.symbol] = PositionMarketContextFactory.fromChartAnalysis(
                        analysis = patched,
                        side = pos.side,
                        nowMillis = nowMillis
                    )
                }
            }

            // Re-evaluate preserving existing exchange sync state (treat as disconnected sync if we're only updating ticks)
            val evaluated = evaluateCycle(
                currentSnapshot = snapshot,
                syncResult = ExchangePositionSyncResult(isConnected = false, hasCredentials = false, syncedAtMillis = nowMillis),
                marketContextsBySymbol = cachedContexts,
                livePricesBySymbol = ticksBySymbol,
                takerFeeRatePct = config.takerFeeRatePct,
                slippagePct = config.slippagePct,
                fundingRatePer8hPct = config.estimatedFundingCostPct,
                breakEvenTriggerR = config.breakEvenTriggerR,
                trailingSlAtrMultiplier = config.trailingSlAtrMultiplier,
                profitLockTriggerR = config.profitLockTriggerR,
                profitLockFloorPct = config.profitLockFloorPct,
                maxClosedHistoryToKeep = maxClosedHistoryToKeep,
                nowMillis = nowMillis,
                preserveExchangeError = true
            )

            store.saveSnapshot(evaluated.updatedSnapshot)
            for (notif in evaluated.newlyEmittedNotifications) {
                TradeGuidanceNotificationManager.postSystemNotification(context, notif)
            }
            evaluated
        }
    }

    /**
     * Queues a user-initiated action (e.g., manual partial booking 25/50/75%, Move to BE, Update Trail SL, Full Close)
     * as a PendingConfirmationRecommendation so every state/position modification goes through explicit confirmation.
     */
    suspend fun createManualConfirmation(
        store: ProfitGuidanceStore,
        positionKey: String,
        actionType: ConfirmationActionType,
        partialClosePct: Double? = null,
        proposedStopLoss: Double? = null,
        checkpointKey: String? = null,
        customReason: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<PendingConfirmationRecommendation> = cycleMutex.withLock {
        val snapshot = store.getSnapshot()
        val pos = snapshot.activePositions.firstOrNull { it.positionKey == positionKey }
            ?: return@withLock Result.failure(IllegalArgumentException("Position not found."))
        if (pos.snapshot.size <= 0.0) {
            return@withLock Result.failure(IllegalStateException("Position already closed."))
        }

        val rules = pos.instrumentRules ?: InstrumentTradingRules(symbol = pos.symbol)
        val refPrice = pos.snapshot.effectiveMarketPrice
        val confId = UUID.randomUUID().toString()
        val linkId = "fp_${confId.replace("-", "").take(28)}"
        val isShort = pos.side.isShort

        val rec = when (actionType) {
            ConfirmationActionType.TP1_PARTIAL_CLOSE,
            ConfirmationActionType.RUNNER_PARTIAL_CLOSE -> {
                val pct = (partialClosePct ?: pos.progressiveExitAssessment?.recommendedPartialPct ?: 30.0)
                    .coerceIn(1.0, 99.0)
                val validated = ExchangePrecisionHelper.validatePartialOrderQty(pos.snapshot.size, pct, rules)
                val closeQty = when {
                    !validated.tooSmallForPartialClose && validated.adjustedQty > 0.0 -> validated.adjustedQty
                    else -> {
                        val raw = (pos.snapshot.size * (pct / 100.0)).coerceIn(0.0, pos.snapshot.size * 0.99)
                        raw
                    }
                }
                if (closeQty <= 0.0 || closeQty >= pos.snapshot.size) {
                    return@withLock Result.failure(IllegalArgumentException("Remaining quantity is too small for partial exit."))
                }
                val remain = (pos.snapshot.size - closeQty).coerceAtLeast(0.0)
                val estSliceNet = ProfitCalculationEngine.calculateRealizedSliceNetPnl(
                    side = pos.side,
                    closedQty = closeQty,
                    avgEntryPrice = pos.snapshot.avgEntryPrice,
                    exitReferencePrice = refPrice
                )
                PendingConfirmationRecommendation(
                    confirmationId = confId,
                    lifecycleId = pos.lifecycleId,
                    positionKey = pos.positionKey,
                    symbol = pos.symbol,
                    side = pos.side,
                    positionIdx = pos.positionIdx,
                    actionType = actionType,
                    status = ProfitConfirmationStatus.PENDING,
                    title = "Confirm ${pct.toInt()}% Partial Booking: ${pos.symbol}",
                    reason = customReason ?: "Confirm closing ${ExchangePrecisionHelper.formatByStep(closeQty, rules.qtyStep)} ${pos.symbol} (~${pct.toInt()}% of remaining qty) and keeping ${ExchangePrecisionHelper.formatByStep(remain, rules.qtyStep)} open.",
                    proposedClosePct = pct,
                    proposedOrderQty = closeQty,
                    remainingQtyAfterAction = remain,
                    proposedStopLoss = proposedStopLoss,
                    currentExchangeStopLoss = pos.snapshot.exchangeStopLoss,
                    netBreakEvenPrice = pos.breakEvenAdvice?.netBreakEvenPrice,
                    triggerPriceAtCreation = refPrice,
                    estimatedNetPnlUsd = estSliceNet,
                    expectedNetRr = pos.metrics.currentRMultiple,
                    idempotencyKey = linkId,
                    createdAtMillis = nowMillis,
                    expiresAtMillis = nowMillis + CONFIRMATION_TTL_TP_EXIT_MS,
                    checkpointKey = checkpointKey
                )
            }

            ConfirmationActionType.MOVE_SL_BREAK_EVEN,
            ConfirmationActionType.UPDATE_TRAILING_SL -> {
                val targetSl = proposedStopLoss
                    ?: if (actionType == ConfirmationActionType.MOVE_SL_BREAK_EVEN) {
                        pos.breakEvenAdvice?.proposedSlPrice ?: pos.breakEvenAdvice?.netBreakEvenPrice
                    } else {
                        pos.trailingStopAdvice?.newSuggestedSl ?: pos.trailingStopAdvice?.effectiveStopFloor
                    }
                    ?: return@withLock Result.failure(IllegalArgumentException("No valid Stop Loss level available."))

                if ((!isShort && targetSl >= refPrice) || (isShort && targetSl <= refPrice)) {
                    return@withLock Result.failure(IllegalArgumentException("Proposed Stop Loss sits on wrong side of current market price."))
                }
                val currentSl = pos.snapshot.exchangeStopLoss
                if (currentSl != null && currentSl > 0.0 &&
                    ((!isShort && targetSl < currentSl - 1e-8) || (isShort && targetSl > currentSl + 1e-8))
                ) {
                    return@withLock Result.failure(IllegalArgumentException("Monotonic safety check: new SL cannot widen risk beyond current SL."))
                }

                PendingConfirmationRecommendation(
                    confirmationId = confId,
                    lifecycleId = pos.lifecycleId,
                    positionKey = pos.positionKey,
                    symbol = pos.symbol,
                    side = pos.side,
                    positionIdx = pos.positionIdx,
                    actionType = actionType,
                    status = ProfitConfirmationStatus.PENDING,
                    title = if (actionType == ConfirmationActionType.MOVE_SL_BREAK_EVEN) {
                        "Confirm Move SL to Fee-Aware Break-Even"
                    } else {
                        "Confirm Trailing Stop Tightening"
                    },
                    reason = customReason ?: "Update Stop Loss to ${ExchangePrecisionHelper.formatByStep(targetSl, rules.tickSize)} to lock gains monotonically.",
                    proposedStopLoss = targetSl,
                    currentExchangeStopLoss = pos.snapshot.exchangeStopLoss,
                    netBreakEvenPrice = pos.breakEvenAdvice?.netBreakEvenPrice,
                    triggerPriceAtCreation = refPrice,
                    estimatedNetPnlUsd = pos.trailingStopAdvice?.estProtectedNetProfitUsd ?: pos.breakEvenAdvice?.expectedNetOutcomeIfTriggeredUsd,
                    expectedNetRr = pos.metrics.currentRMultiple,
                    idempotencyKey = linkId,
                    createdAtMillis = nowMillis,
                    expiresAtMillis = nowMillis + CONFIRMATION_TTL_SL_MS
                )
            }

            ConfirmationActionType.FULL_POSITION_EXIT -> {
                val totalFees = pos.metrics.estimatedEntryFeeUsd + pos.metrics.estimatedExitFeeUsd +
                    pos.metrics.estimatedExitSlippageUsd + pos.metrics.estimatedFundingCostUsd
                PendingConfirmationRecommendation(
                    confirmationId = confId,
                    lifecycleId = pos.lifecycleId,
                    positionKey = pos.positionKey,
                    symbol = pos.symbol,
                    side = pos.side,
                    positionIdx = pos.positionIdx,
                    actionType = ConfirmationActionType.FULL_POSITION_EXIT,
                    status = ProfitConfirmationStatus.PENDING,
                    title = "Confirm Close Remaining Position: ${pos.symbol}",
                    reason = customReason ?: "Confirm closing 100% of remaining ${ExchangePrecisionHelper.formatByStep(pos.snapshot.size, rules.qtyStep)} ${pos.symbol}.",
                    proposedClosePct = 100.0,
                    proposedOrderQty = pos.snapshot.size,
                    remainingQtyAfterAction = 0.0,
                    currentExchangeStopLoss = pos.snapshot.exchangeStopLoss,
                    triggerPriceAtCreation = refPrice,
                    estimatedGrossPnlUsd = pos.metrics.grossUnrealizedPnlUsd,
                    estimatedFeesAndFundingUsd = totalFees,
                    estimatedNetPnlUsd = pos.metrics.estimatedNetUnrealizedPnlUsd,
                    expectedNetRr = pos.metrics.currentRMultiple,
                    idempotencyKey = linkId,
                    createdAtMillis = nowMillis,
                    expiresAtMillis = nowMillis + CONFIRMATION_TTL_TP_EXIT_MS
                )
            }
        }

        // Replace any existing pending for this position cleanly
        val nextConfs = listOf(rec) + snapshot.pendingConfirmations.filterNot {
            it.positionKey == positionKey && it.status == ProfitConfirmationStatus.PENDING
        }
        store.saveSnapshot(snapshot.copy(pendingConfirmations = nextConfs.take(60)))
        Result.success(rec)
    }

    /**
     * Explicit User Confirmation Handler:
     * - For MANUAL local positions: applies changes deterministically and locally with zero Bybit calls.
     * - For Bybit-Synced positions: executes ONLY the exact confirmed action via Bybit API after revalidation.
     */
    suspend fun confirmAction(
        context: Context,
        store: ProfitGuidanceStore,
        config: BotConfig,
        confirmationId: String,
        supabaseRepo: ProfitGuidanceSupabaseRepository? = null,
        supabaseUserId: String? = null,
        supabaseAccessToken: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<ProfitExecutionOutcome> = cycleMutex.withLock {
        val snapshot = store.getSnapshot()
        val target = snapshot.pendingConfirmations.firstOrNull { it.confirmationId == confirmationId }
            ?: return@withLock Result.failure(IllegalArgumentException("Confirmation recommendation not found."))

        if (target.status != ProfitConfirmationStatus.PENDING) {
            return@withLock Result.failure(IllegalStateException("Action already ${target.status.label}."))
        }

        val livePos = snapshot.activePositions.firstOrNull { it.positionKey == target.positionKey }
        val isManualLocal = target.positionKey.startsWith("MANUAL:") || (livePos?.isManualPosition == true)

        val outcome = if (isManualLocal) {
            if (livePos == null || livePos.snapshot.size <= 0.0) {
                return@withLock Result.failure(IllegalStateException("Tracked position is already closed."))
            }
            buildManualExecutionOutcome(
                pos = livePos,
                confirmation = target,
                takerFeeRatePct = config.takerFeeRatePct,
                slippagePct = config.slippagePct,
                nowMillis = nowMillis
            )
        } else if (target.positionKey.startsWith("BINANCE", ignoreCase = true) ||
            livePos?.exchangeEnvironmentCode?.startsWith("BINANCE", ignoreCase = true) == true
        ) {
            return@withLock Result.failure(
                IllegalStateException("Binance order execution runs through Cloud Auto Management (not the on-device Bybit executor). Use Auto Management or execute directly on Binance.")
            )
        } else {
            profitExecutor.executeConfirmedAction(
                apiKey = config.exchangeApiKey,
                apiSecret = config.exchangeApiSecret,
                exchangeType = config.exchangeType,
                confirmation = target,
                takerFeeRatePct = config.takerFeeRatePct,
                nowMillis = nowMillis
            )
        }

        val updatedSnapshot = applyExecutionOutcomeToSnapshot(
            snapshot = snapshot,
            outcome = outcome,
            takerFeeRatePct = config.takerFeeRatePct,
            slippagePct = config.slippagePct,
            fundingRatePer8hPct = config.estimatedFundingCostPct,
            nowMillis = nowMillis
        )
        store.saveSnapshot(updatedSnapshot)

        val notif = updatedSnapshot.notifications.firstOrNull()
        if (notif != null && snapshot.alertPreferences.enabled && snapshot.alertPreferences.alertOnExecutionOutcome) {
            TradeGuidanceNotificationManager.postSystemNotification(context, notif)
        }

        syncCloudBestEffort(
            supabaseRepo = supabaseRepo,
            supabaseUserId = supabaseUserId,
            supabaseAccessToken = supabaseAccessToken,
            snapshot = updatedSnapshot
        )

        Result.success(outcome)
    }

    /**
     * Explicit User Rejection Handler:
     * Cancels pending confirmation cleanly without modifying any position or sending any exchange order.
     */
    suspend fun rejectAction(
        store: ProfitGuidanceStore,
        confirmationId: String,
        supabaseRepo: ProfitGuidanceSupabaseRepository? = null,
        supabaseUserId: String? = null,
        supabaseAccessToken: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): ProfitGuidancePersistedSnapshot = cycleMutex.withLock {
        val snapshot = store.getSnapshot()
        val updated = applyRejectionToSnapshot(snapshot, confirmationId, nowMillis)
        store.saveSnapshot(updated)
        syncCloudBestEffort(
            supabaseRepo = supabaseRepo,
            supabaseUserId = supabaseUserId,
            supabaseAccessToken = supabaseAccessToken,
            snapshot = updated
        )
        updated
    }

    suspend fun togglePausePosition(
        store: ProfitGuidanceStore,
        positionKey: String,
        nowMillis: Long = System.currentTimeMillis()
    ): ProfitGuidancePersistedSnapshot = cycleMutex.withLock {
        val snapshot = store.getSnapshot()
        val updatedActive = snapshot.activePositions.map { pos ->
            if (pos.positionKey != positionKey) pos
            else {
                val nextPaused = !pos.isPaused
                val hist = listOf(
                    GuidanceHistoryItem(
                        id = UUID.randomUUID().toString(),
                        timestampMillis = nowMillis,
                        lifecycleState = pos.lifecycleState,
                        previousAction = pos.exitDecision.primaryAction,
                        newAction = pos.exitDecision.primaryAction,
                        triggerPrice = pos.snapshot.effectiveMarketPrice,
                        reason = if (nextPaused) "AI alerts paused by user." else "AI alerts resumed by user."
                    )
                ) + pos.guidanceHistory
                pos.copy(isPaused = nextPaused, guidanceHistory = hist.take(50))
            }
        }
        val next = snapshot.copy(activePositions = updatedActive)
        store.saveSnapshot(next)
        next
    }

    suspend fun updatePositionGeminiAnalysis(
        store: ProfitGuidanceStore,
        positionKey: String,
        analysis: GeminiPositionAnalysis
    ) = cycleMutex.withLock {
        store.updateSnapshot { current ->
            current.copy(
                activePositions = current.activePositions.map { pos ->
                    if (pos.positionKey == positionKey) pos.copy(geminiAnalysis = analysis) else pos
                }
            )
        }
    }

    suspend fun removeClosedPosition(
        store: ProfitGuidanceStore,
        lifecycleId: String
    ) = cycleMutex.withLock {
        store.updateSnapshot { current ->
            current.copy(
                closedPositions = current.closedPositions.filterNot { it.lifecycleId == lifecycleId }
            )
        }
    }

    private suspend fun syncCloudBestEffort(
        supabaseRepo: ProfitGuidanceSupabaseRepository?,
        supabaseUserId: String?,
        supabaseAccessToken: String?,
        snapshot: ProfitGuidancePersistedSnapshot
    ) {
        if (supabaseRepo != null && !supabaseUserId.isNullOrBlank() && !supabaseAccessToken.isNullOrBlank()) {
            runCatching {
                supabaseRepo.syncToCloud(
                    userId = supabaseUserId,
                    userAccessToken = supabaseAccessToken,
                    positions = snapshot.activePositions + snapshot.closedPositions.take(10),
                    notifications = snapshot.notifications,
                    confirmations = snapshot.pendingConfirmations.take(40),
                    executions = snapshot.executionAudits.take(40)
                )
            }
        }
    }

    private suspend fun getOrFetchAnalysis(
        symbol: String,
        repository: FuturesRepository,
        config: BotConfig,
        forceRefresh: Boolean,
        nowMillis: Long
    ): ChartAnalysis? {
        val clean = symbol.trim().uppercase(Locale.US)
        val cached = marketCache[clean]
        if (!forceRefresh && cached != null && (nowMillis - cached.fetchedAtMillis) < marketRefreshMinIntervalMillis) {
            return cached.analysis
        }
        val fetched = runCatching {
            repository.analyzeSymbol(
                symbol = clean,
                timeframe = Timeframe.M15,
                config = config,
                includeMicrostructure = false
            )
        }.getOrNull()
        if (fetched != null) {
            marketCache[clean] = CachedMarketAnalysis(fetched, nowMillis)
            return fetched
        }
        return cached?.analysis
    }

    companion object {
        private const val CONFIRMATION_TTL_TP_EXIT_MS = 5L * 60L * 1000L
        private const val CONFIRMATION_TTL_SL_MS = 10L * 60L * 1000L
        private const val REJECTION_COOLDOWN_MS = 10L * 60L * 1000L

        fun createInitialManualPositionState(
            lifecycleId: String,
            positionKey: String,
            draft: ManualPositionDraft,
            liveLastPrice: Double,
            liveMarkPrice: Double,
            analysis: ChartAnalysis?,
            takerFeeRatePct: Double = 0.055,
            slippagePct: Double = 0.03,
            fundingRatePer8hPct: Double = 0.01,
            breakEvenTriggerR: Double = 1.0,
            trailingSlAtrMultiplier: Double = 2.0,
            profitLockTriggerR: Double = 1.5,
            profitLockFloorPct: Double = 50.0,
            nowMillis: Long = System.currentTimeMillis()
        ): MonitoredPositionState {
            val rules = InstrumentTradingRules(symbol = draft.symbol)
            val snap = ExchangePositionSnapshot(
                positionKey = positionKey,
                exchangeEnvironmentCode = "MANUAL_LOCAL",
                symbol = draft.symbol,
                side = draft.side,
                positionIdx = 0,
                size = draft.quantity,
                avgEntryPrice = draft.entryPrice,
                markPrice = liveMarkPrice.takeIf { it > 0.0 } ?: draft.entryPrice,
                lastPrice = liveLastPrice.takeIf { it > 0.0 } ?: draft.entryPrice,
                positionValueUsd = draft.quantity * liveLastPrice,
                exchangeStopLoss = draft.stopLoss,
                exchangeTakeProfit = draft.takeProfit,
                leverage = draft.leverage,
                createdTimeMillis = nowMillis,
                updatedTimeMillis = nowMillis,
                fetchedAtMillis = nowMillis,
                originKind = draft.originKind,
                matchedSignalId = draft.matchedSignalId
            )

            val marketCtx = if (analysis != null) {
                PositionMarketContextFactory.fromChartAnalysis(analysis, draft.side, nowMillis)
            } else {
                PositionMarketContext(
                    symbol = draft.symbol,
                    currentPrice = liveLastPrice,
                    markPrice = liveMarkPrice,
                    atr14 = 0.0,
                    adx14 = 0.0,
                    rsi14 = 50.0,
                    macdHistogram = 0.0,
                    isDataReliable = false,
                    dataIssueReason = "Waiting for initial chart analysis for ${draft.symbol}"
                )
            }

            return evaluateSinglePosition(
                prev = null,
                pos = snap,
                initialQty = draft.quantity,
                newExecutedPartialTotal = 0.0,
                accumulatedRealized = 0.0,
                qtyReducedConfirmed = 0.0,
                qtyAdded = 0.0,
                exchangeSlChanged = false,
                lifecycleId = lifecycleId,
                openedAt = nowMillis,
                marketCtx = marketCtx,
                rules = rules,
                takerFeeRatePct = takerFeeRatePct,
                slippagePct = slippagePct,
                fundingRatePer8hPct = fundingRatePer8hPct,
                breakEvenTriggerR = breakEvenTriggerR,
                trailingSlAtrMultiplier = trailingSlAtrMultiplier,
                profitLockTriggerR = profitLockTriggerR,
                profitLockFloorPct = profitLockFloorPct,
                nowMillis = nowMillis,
                explicitNote = draft.note,
                explicitTimeframe = draft.timeframeCode
            ).first
        }

        fun buildManualExecutionOutcome(
            pos: MonitoredPositionState,
            confirmation: PendingConfirmationRecommendation,
            takerFeeRatePct: Double = 0.055,
            slippagePct: Double = 0.03,
            nowMillis: Long = System.currentTimeMillis()
        ): ProfitExecutionOutcome {
            val fillPrice = pos.snapshot.effectiveMarketPrice
            val currentQty = pos.snapshot.size.coerceAtLeast(0.0)
            val isSlAction = confirmation.actionType == ConfirmationActionType.MOVE_SL_BREAK_EVEN ||
                confirmation.actionType == ConfirmationActionType.UPDATE_TRAILING_SL

            if (isSlAction) {
                val targetSl = confirmation.proposedStopLoss ?: pos.snapshot.exchangeStopLoss
                val updatedSnap = pos.snapshot.copy(
                    exchangeStopLoss = targetSl,
                    updatedTimeMillis = nowMillis,
                    fetchedAtMillis = nowMillis
                )
                val updatedConf = confirmation.copy(
                    status = ProfitConfirmationStatus.EXECUTED_VERIFIED,
                    resolvedAtMillis = nowMillis,
                    resolutionNote = "Confirmed manually: Stop Loss updated to $targetSl."
                )
                val audit = ExecutionAuditRecord(
                    auditId = UUID.randomUUID().toString(),
                    confirmationId = confirmation.confirmationId,
                    lifecycleId = pos.lifecycleId,
                    positionKey = pos.positionKey,
                    symbol = pos.symbol,
                    side = pos.side,
                    positionIdx = pos.positionIdx,
                    actionType = confirmation.actionType,
                    idempotencyKey = confirmation.idempotencyKey,
                    requestedSl = targetSl,
                    status = ProfitConfirmationStatus.EXECUTED_VERIFIED,
                    exchangeOrderId = "MANUAL_SL_${confirmation.confirmationId.take(8)}",
                    createdAtMillis = confirmation.createdAtMillis,
                    verifiedAtMillis = nowMillis
                )
                return ProfitExecutionOutcome(
                    updatedConfirmation = updatedConf,
                    auditRecord = audit,
                    verifiedPositionAfter = updatedSnap,
                    instrumentRules = pos.instrumentRules,
                    exchangeOrderStatus = ExchangeOrderStatus.FULLY_FILLED
                )
            }

            val closedQty = when (confirmation.actionType) {
                ConfirmationActionType.FULL_POSITION_EXIT -> currentQty
                else -> (confirmation.proposedOrderQty ?: (currentQty * 0.30)).coerceIn(0.0, currentQty)
            }
            val remainingQty = (currentQty - closedQty).let { if (it <= 1e-8) 0.0 else it }
            val realizedNet = ProfitCalculationEngine.calculateRealizedSliceNetPnl(
                side = pos.side,
                closedQty = closedQty,
                avgEntryPrice = pos.snapshot.avgEntryPrice,
                exitReferencePrice = fillPrice,
                takerFeeRatePct = takerFeeRatePct,
                slippagePct = slippagePct
            )
            val estFee = (closedQty * fillPrice) * (takerFeeRatePct / 100.0)
            val updatedSnap = pos.snapshot.copy(
                size = remainingQty,
                updatedTimeMillis = nowMillis,
                fetchedAtMillis = nowMillis
            )
            val updatedConf = confirmation.copy(
                status = ProfitConfirmationStatus.EXECUTED_VERIFIED,
                resolvedAtMillis = nowMillis,
                resolutionNote = if (remainingQty <= 0.0) {
                    "Confirmed manually: full remaining qty ($closedQty ${pos.symbol}) closed at $fillPrice."
                } else {
                    "Confirmed manually: booked $closedQty ${pos.symbol} at $fillPrice; remaining $remainingQty."
                },
                verifiedFillQty = closedQty,
                verifiedFillPrice = fillPrice
            )
            val audit = ExecutionAuditRecord(
                auditId = UUID.randomUUID().toString(),
                confirmationId = confirmation.confirmationId,
                lifecycleId = pos.lifecycleId,
                positionKey = pos.positionKey,
                symbol = pos.symbol,
                side = pos.side,
                positionIdx = pos.positionIdx,
                actionType = confirmation.actionType,
                idempotencyKey = confirmation.idempotencyKey,
                requestedQty = closedQty,
                status = ProfitConfirmationStatus.EXECUTED_VERIFIED,
                exchangeOrderId = "MANUAL_FILL_${confirmation.confirmationId.take(8)}",
                filledQty = closedQty,
                avgFillPrice = fillPrice,
                realizedPnlUsd = realizedNet,
                feeUsd = estFee,
                createdAtMillis = confirmation.createdAtMillis,
                verifiedAtMillis = nowMillis
            )
            return ProfitExecutionOutcome(
                updatedConfirmation = updatedConf,
                auditRecord = audit,
                verifiedPositionAfter = updatedSnap,
                instrumentRules = pos.instrumentRules,
                exchangeOrderStatus = ExchangeOrderStatus.FULLY_FILLED
            )
        }

        /**
         * Pure deterministic coordinator cycle usable both at runtime and inside JVM/Robolectric tests.
         * Processes BOTH Manual Local Positions (using live Binance Futures prices even without Bybit keys)
         * AND Bybit-Synced Positions seamlessly in one unified pipeline.
         */
        fun evaluateCycle(
            currentSnapshot: ProfitGuidancePersistedSnapshot,
            syncResult: ExchangePositionSyncResult,
            marketContextsBySymbol: Map<String, PositionMarketContext>,
            knownSignalRefs: List<Triple<String, ProfitPositionSide, String>> = emptyList(),
            livePricesBySymbol: Map<String, MarketPriceTick> = emptyMap(),
            takerFeeRatePct: Double = 0.055,
            slippagePct: Double = 0.03,
            fundingRatePer8hPct: Double = 0.01,
            breakEvenTriggerR: Double = 1.0,
            trailingSlAtrMultiplier: Double = 2.0,
            profitLockTriggerR: Double = 1.5,
            profitLockFloorPct: Double = 50.0,
            instrumentRulesBySymbol: Map<String, InstrumentTradingRules> = emptyMap(),
            maxClosedHistoryToKeep: Int = 50,
            nowMillis: Long = System.currentTimeMillis(),
            preserveExchangeError: Boolean = false
        ): CycleEvaluationOutput {
            val prevManualPositions = currentSnapshot.activePositions.filter {
                it.isManualPosition || it.originKind.isManualLocal || it.positionKey.startsWith("MANUAL:")
            }
            val prevExchangePositions = currentSnapshot.activePositions.filterNot {
                it.isManualPosition || it.originKind.isManualLocal || it.positionKey.startsWith("MANUAL:")
            }
            val prevExchangeByKey = prevExchangePositions.associateBy { it.positionKey }

            val allNewlyEmitted = mutableListOf<ProfitGuidanceNotification>()
            val nextActive = mutableListOf<MonitoredPositionState>()
            val newlyClosed = mutableListOf<MonitoredPositionState>()

            // A. Evaluate Manual Local Positions (live Binance Futures prices; independent of Bybit keys)
            for (prevManual in prevManualPositions) {
                val tick = livePricesBySymbol[prevManual.symbol]
                val ctxRaw = marketContextsBySymbol[prevManual.symbol]
                val liveLast = tick?.lastPrice?.takeIf { it > 0.0 }
                    ?: ctxRaw?.currentPrice?.takeIf { it > 0.0 }
                    ?: prevManual.snapshot.lastPrice
                    ?: prevManual.snapshot.effectiveMarketPrice
                val liveMark = tick?.markPrice?.takeIf { it > 0.0 }
                    ?: ctxRaw?.markPrice?.takeIf { it > 0.0 }
                    ?: liveLast

                val updatedSnap = prevManual.snapshot.copy(
                    lastPrice = liveLast,
                    markPrice = liveMark,
                    positionValueUsd = prevManual.snapshot.size * liveLast,
                    updatedTimeMillis = maxOf(prevManual.snapshot.updatedTimeMillis, tick?.timestampMillis ?: nowMillis),
                    fetchedAtMillis = nowMillis
                )
                val marketCtx = ctxRaw ?: PositionMarketContext(
                    symbol = prevManual.symbol,
                    currentPrice = liveLast,
                    markPrice = liveMark,
                    atr14 = 0.0,
                    adx14 = 0.0,
                    rsi14 = 50.0,
                    macdHistogram = 0.0,
                    isDataReliable = false,
                    dataIssueReason = "Market analysis unavailable for ${prevManual.symbol}"
                )
                val rules = instrumentRulesBySymbol[prevManual.symbol]
                    ?: prevManual.instrumentRules
                    ?: InstrumentTradingRules(symbol = prevManual.symbol)

                val (evaluatedState, newNotifs) = evaluateSinglePosition(
                    prev = prevManual,
                    pos = updatedSnap,
                    initialQty = prevManual.initialQuantity,
                    newExecutedPartialTotal = prevManual.executedPartialQtyTotal,
                    accumulatedRealized = prevManual.accumulatedRealizedPnlUsd,
                    qtyReducedConfirmed = 0.0,
                    qtyAdded = 0.0,
                    exchangeSlChanged = false,
                    lifecycleId = prevManual.lifecycleId,
                    openedAt = prevManual.openedAtMillis,
                    marketCtx = marketCtx,
                    rules = rules,
                    takerFeeRatePct = takerFeeRatePct,
                    slippagePct = slippagePct,
                    fundingRatePer8hPct = fundingRatePer8hPct,
                    breakEvenTriggerR = breakEvenTriggerR,
                    trailingSlAtrMultiplier = trailingSlAtrMultiplier,
                    profitLockTriggerR = profitLockTriggerR,
                    profitLockFloorPct = profitLockFloorPct,
                    nowMillis = nowMillis,
                    alertPrefs = currentSnapshot.alertPreferences
                )
                if (!prevManual.isPaused) {
                    allNewlyEmitted += newNotifs
                }
                nextActive += evaluatedState
            }

            // B. Evaluate Bybit-Synced Positions
            var nextExchangeError: String? = if (preserveExchangeError) currentSnapshot.lastExchangeError else null
            var nextExchangeSyncMillis = currentSnapshot.lastExchangeSyncMillis

            if (!syncResult.isConnected) {
                val reason = if (!syncResult.hasCredentials) {
                    "Bybit API credentials not configured."
                } else {
                    syncResult.errorMessage ?: "Exchange feed unavailable."
                }
                if (!preserveExchangeError) {
                    nextExchangeError = reason
                }
                for (prevEx in prevExchangePositions) {
                    val updatedDecision = prevEx.exitDecision.copy(
                        isReliableData = false,
                        staleReason = reason
                    )
                    nextActive += prevEx.copy(
                        isExchangeConnected = false,
                        staleReason = reason,
                        exitDecision = updatedDecision
                    )
                }
            } else {
                nextExchangeSyncMillis = nowMillis
                nextExchangeError = null
                val prevExchangeSnapshotsByKey = prevExchangeByKey.mapValues { it.value.snapshot }
                val batch = OpenPositionMonitor.reconcile(
                    syncResult = syncResult,
                    previousPositionsByKey = prevExchangeSnapshotsByKey,
                    knownSignalRefs = knownSignalRefs
                )

                for (delta in batch.activeDeltas) {
                    val pos = delta.snapshot
                    val prev = prevExchangeByKey[pos.positionKey]
                    val marketCtx = marketContextsBySymbol[pos.symbol] ?: PositionMarketContext(
                        symbol = pos.symbol,
                        currentPrice = pos.effectiveMarketPrice,
                        markPrice = pos.markPrice,
                        atr14 = 0.0,
                        adx14 = 0.0,
                        rsi14 = 50.0,
                        macdHistogram = 0.0,
                        isDataReliable = false,
                        dataIssueReason = "Market analysis unavailable for ${pos.symbol}"
                    )
                    val rules = instrumentRulesBySymbol[pos.symbol] ?: prev?.instrumentRules ?: InstrumentTradingRules(symbol = pos.symbol)
                    val openedAt = prev?.openedAtMillis ?: pos.createdTimeMillis.takeIf { it > 0L } ?: nowMillis
                    val lifecycleId = prev?.lifecycleId ?: UUID.randomUUID().toString()
                    val initialQty = when {
                        prev == null -> pos.size
                        delta.qtyAdded > 0.0 -> maxOf(prev.initialQuantity, pos.size + prev.executedPartialQtyTotal)
                        else -> maxOf(prev.initialQuantity, pos.size)
                    }
                    val newExecutedPartialTotal = (prev?.executedPartialQtyTotal ?: 0.0) + delta.qtyReducedConfirmed
                    val sliceRealizedPnl = if (delta.qtyReducedConfirmed > 0.0) {
                        ProfitCalculationEngine.calculateRealizedSliceNetPnl(
                            side = pos.side,
                            closedQty = delta.qtyReducedConfirmed,
                            avgEntryPrice = pos.avgEntryPrice,
                            exitReferencePrice = pos.effectiveMarketPrice,
                            takerFeeRatePct = takerFeeRatePct,
                            slippagePct = slippagePct
                        )
                    } else 0.0
                    val accumulatedRealized = (prev?.accumulatedRealizedPnlUsd ?: 0.0) + sliceRealizedPnl

                    val (evaluatedState, newNotifs) = evaluateSinglePosition(
                        prev = prev,
                        pos = pos,
                        initialQty = initialQty,
                        newExecutedPartialTotal = newExecutedPartialTotal,
                        accumulatedRealized = accumulatedRealized,
                        qtyReducedConfirmed = delta.qtyReducedConfirmed,
                        qtyAdded = delta.qtyAdded,
                        exchangeSlChanged = delta.exchangeSlChanged,
                        lifecycleId = lifecycleId,
                        openedAt = openedAt,
                        marketCtx = marketCtx,
                        rules = rules,
                        takerFeeRatePct = takerFeeRatePct,
                        slippagePct = slippagePct,
                        fundingRatePer8hPct = fundingRatePer8hPct,
                        breakEvenTriggerR = breakEvenTriggerR,
                        trailingSlAtrMultiplier = trailingSlAtrMultiplier,
                        profitLockTriggerR = profitLockTriggerR,
                        profitLockFloorPct = profitLockFloorPct,
                        nowMillis = nowMillis,
                        alertPrefs = currentSnapshot.alertPreferences
                    )
                    if (prev?.isPaused != true) {
                        allNewlyEmitted += newNotifs
                    }
                    nextActive += evaluatedState
                }

                for (closedKey in batch.closedPositionKeys) {
                    val prev = prevExchangeByKey[closedKey] ?: continue
                    val closedLookupKey = "${prev.symbol.uppercase(Locale.US)}:${prev.side.name}"
                    val exchangeClosed = batch.closedPnlBySymbolAndSide[closedLookupKey]
                        ?.takeIf { it.updatedTimeMillis >= prev.openedAtMillis - 60_000L }

                    val remainingRealized = exchangeClosed?.closedPnlUsd
                        ?: ProfitCalculationEngine.calculateRealizedSliceNetPnl(
                            side = prev.side,
                            closedQty = prev.snapshot.size,
                            avgEntryPrice = prev.snapshot.avgEntryPrice,
                            exitReferencePrice = prev.snapshot.effectiveMarketPrice,
                            takerFeeRatePct = takerFeeRatePct,
                            slippagePct = slippagePct
                        )

                    val totalRealized = if (exchangeClosed != null) {
                        exchangeClosed.closedPnlUsd
                    } else {
                        prev.accumulatedRealizedPnlUsd + remainingRealized
                    }

                    val closedHistory = listOf(
                        GuidanceHistoryItem(
                            id = UUID.randomUUID().toString(),
                            timestampMillis = nowMillis,
                            lifecycleState = ProfitLifecycleState.POSITION_CLOSED,
                            previousAction = prev.exitDecision.primaryAction,
                            newAction = ProfitExitAction.HOLD,
                            triggerPrice = exchangeClosed?.avgExitPrice ?: prev.snapshot.effectiveMarketPrice,
                            reason = "Position verified closed on exchange."
                        )
                    ) + prev.guidanceHistory

                    val closedSnapshot = prev.snapshot.copy(
                        size = 0.0,
                        updatedTimeMillis = exchangeClosed?.updatedTimeMillis ?: nowMillis,
                        fetchedAtMillis = nowMillis
                    )

                    val closedProvisional = prev.copy(
                        lifecycleState = ProfitLifecycleState.POSITION_CLOSED,
                        snapshot = closedSnapshot,
                        accumulatedRealizedPnlUsd = totalRealized,
                        closedAtMillis = nowMillis,
                        exchangeUpdatedTimeMillis = closedSnapshot.updatedTimeMillis,
                        lastAnalysisTimestampMillis = nowMillis,
                        isExchangeConnected = true,
                        staleReason = null,
                        guidanceHistory = closedHistory.take(50)
                    )

                    val (closedNotifs, nextKeys) = TradeGuidanceNotificationManager.evaluateNotifications(
                        previous = prev,
                        current = closedProvisional,
                        prefs = currentSnapshot.alertPreferences,
                        nowMillis = nowMillis
                    )
                    allNewlyEmitted += closedNotifs
                    newlyClosed += closedProvisional.copy(firedNotificationKeys = nextKeys.toList())
                }
            }

            // C. Reconcile User Confirmation Center recommendations (no auto execution)
            val (nextConfirmations, confirmationNotifs) = reconcileConfirmations(
                existingConfirmations = currentSnapshot.pendingConfirmations,
                activePositions = nextActive,
                marketContextsBySymbol = marketContextsBySymbol,
                prefs = currentSnapshot.alertPreferences,
                nowMillis = nowMillis
            )
            allNewlyEmitted += confirmationNotifs

            val pendingByPos = nextConfirmations
                .filter { it.status == ProfitConfirmationStatus.PENDING }
                .associateBy { it.positionKey }

            val activeWithConfirmStates = nextActive.map { state ->
                val pending = pendingByPos[state.positionKey]
                if (pending == null || state.lifecycleState == ProfitLifecycleState.STOP_LOSS_APPROACHING || state.lifecycleState == ProfitLifecycleState.DATA_UNAVAILABLE) {
                    state
                } else {
                    val mapped = when (pending.actionType) {
                        ConfirmationActionType.TP1_PARTIAL_CLOSE -> ProfitLifecycleState.TP1_AWAITING_CONFIRMATION
                        ConfirmationActionType.RUNNER_PARTIAL_CLOSE -> ProfitLifecycleState.TP1_AWAITING_CONFIRMATION
                        ConfirmationActionType.MOVE_SL_BREAK_EVEN -> ProfitLifecycleState.BREAK_EVEN_AWAITING_CONFIRMATION
                        ConfirmationActionType.UPDATE_TRAILING_SL -> ProfitLifecycleState.TRAILING_AWAITING_CONFIRMATION
                        ConfirmationActionType.FULL_POSITION_EXIT -> ProfitLifecycleState.EXIT_AWAITING_CONFIRMATION
                    }
                    state.copy(lifecycleState = mapped)
                }
            }

            val mergedClosed = (newlyClosed + currentSnapshot.closedPositions)
                .distinctBy { it.lifecycleId }
                .take(maxClosedHistoryToKeep)

            val mergedNotifications = (allNewlyEmitted + currentSnapshot.notifications)
                .distinctBy { it.dedupKey }
                .take(100)

            return CycleEvaluationOutput(
                updatedSnapshot = currentSnapshot.copy(
                    activePositions = activeWithConfirmStates,
                    closedPositions = mergedClosed,
                    notifications = mergedNotifications,
                    lastExchangeSyncMillis = nextExchangeSyncMillis,
                    lastExchangeError = nextExchangeError,
                    pendingConfirmations = nextConfirmations.take(60)
                ),
                newlyEmittedNotifications = allNewlyEmitted
            )
        }

        private fun evaluateSinglePosition(
            prev: MonitoredPositionState?,
            pos: ExchangePositionSnapshot,
            initialQty: Double,
            newExecutedPartialTotal: Double,
            accumulatedRealized: Double,
            qtyReducedConfirmed: Double,
            qtyAdded: Double,
            exchangeSlChanged: Boolean,
            lifecycleId: String,
            openedAt: Long,
            marketCtx: PositionMarketContext,
            rules: InstrumentTradingRules,
            takerFeeRatePct: Double,
            slippagePct: Double,
            fundingRatePer8hPct: Double,
            breakEvenTriggerR: Double,
            trailingSlAtrMultiplier: Double,
            profitLockTriggerR: Double,
            profitLockFloorPct: Double,
            nowMillis: Long,
            alertPrefs: ProfitGuidanceAlertPreferences = ProfitGuidanceAlertPreferences(),
            explicitNote: String? = null,
            explicitTimeframe: String? = null
        ): Pair<MonitoredPositionState, List<ProfitGuidanceNotification>> {
            val refPrice = pos.effectiveMarketPrice
            val peakFavorable = if (prev == null) {
                refPrice
            } else if (!pos.side.isShort) {
                maxOf(prev.peakFavorablePrice, refPrice)
            } else {
                minOf(prev.peakFavorablePrice, refPrice)
            }
            val worstAdverse = if (prev == null) {
                refPrice
            } else if (!pos.side.isShort) {
                minOf(prev.worstAdversePrice, refPrice)
            } else {
                maxOf(prev.worstAdversePrice, refPrice)
            }

            val externalTp1Completed = prev != null &&
                qtyReducedConfirmed > 0.0 &&
                initialQty > 0.0 &&
                (newExecutedPartialTotal / initialQty) >= 0.15
            val tp1Completed = (prev?.tp1Completed == true) || externalTp1Completed
            val tp1CompletedAt = prev?.tp1CompletedAtMillis ?: if (externalTp1Completed) nowMillis else null
            val tp1ExecutedQty = if ((prev?.tp1ExecutedQty ?: 0.0) > 0.0) {
                prev?.tp1ExecutedQty ?: 0.0
            } else if (externalTp1Completed) {
                newExecutedPartialTotal
            } else 0.0

            val peakSinceTp1 = when {
                !tp1Completed -> null
                prev?.peakPriceSinceTp1 == null -> refPrice
                !pos.side.isShort -> maxOf(prev.peakPriceSinceTp1, refPrice)
                else -> minOf(prev.peakPriceSinceTp1, refPrice)
            }

            val baselineRisk = prev?.baselineInitialRiskPerUnit?.takeIf { it > 0.0 }
                ?: ProfitCalculationEngine.resolveInitialRiskPerUnit(
                    side = pos.side,
                    entryPrice = pos.avgEntryPrice,
                    exchangeStopLoss = pos.exchangeStopLoss,
                    atr14 = marketCtx.atr14.takeIf { it > 0.0 }
                )

            val metrics = ProfitCalculationEngine.calculate(
                side = pos.side,
                currentQuantity = pos.size,
                initialQuantity = initialQty,
                weightedEntryPrice = pos.avgEntryPrice,
                referencePrice = refPrice,
                leverage = pos.leverage,
                initialRiskPerUnit = baselineRisk,
                accumulatedRealizedPnlUsd = accumulatedRealized,
                openedAtMillis = openedAt,
                nowMillis = nowMillis,
                takerFeeRatePct = takerFeeRatePct,
                slippagePct = slippagePct,
                fundingRatePer8hPct = fundingRatePer8hPct,
                exchangeReportedUnrealisedPnlUsd = if (pos.originKind.isManualLocal) null else pos.unrealisedPnlUsd
            )

            val peakState = ProfitGivebackPreventionEngine.updatePeakState(
                position = pos,
                metrics = metrics,
                previousMaxRoiPct = prev?.highestObservedRoiPct ?: 0.0,
                previousPeakPnlUsd = prev?.peakUnrealizedPnlUsd ?: Double.NEGATIVE_INFINITY,
                previousPeakPrice = prev?.peakPrice ?: peakFavorable,
                previousPeakTimestampMillis = prev?.peakTimestampMillis ?: openedAt,
                nowMillis = nowMillis
            )

            val elapsedIntervals = if (nowMillis > openedAt && openedAt > 0L) {
                ((nowMillis - openedAt) / (8L * 60L * 60L * 1000L)).toInt().coerceIn(0, 90)
            } else 0

            val breakEvenAdvice = BreakEvenGuidanceEngine.evaluate(
                position = pos,
                metrics = metrics,
                takerFeeRatePct = takerFeeRatePct,
                slippagePct = slippagePct,
                fundingRatePer8hPct = fundingRatePer8hPct,
                elapsedFundingIntervals = elapsedIntervals,
                breakEvenTriggerR = breakEvenTriggerR,
                tp1Completed = tp1Completed,
                atr14 = marketCtx.atr14,
                instrumentRules = rules
            )

            val structuralProtection = if (marketCtx.isDataReliable) {
                StructuralProfitProtectionEngine.assess(pos, marketCtx)
            } else prev?.structuralProtection

            val targets = if (marketCtx.isDataReliable) {
                DynamicProfitTargetAnalyzer.analyzeTargets(
                    position = pos,
                    context = marketCtx,
                    initialRiskPerUnit = baselineRisk,
                    roundTripCostPct = metrics.feeFrictionPctRoundTrip,
                    executedPartialQtyTotal = newExecutedPartialTotal,
                    initialQuantity = initialQty,
                    peakFavorablePrice = peakFavorable,
                    instrumentRules = rules
                )
            } else prev?.targets.orEmpty()

            val partialPlan = PartialProfitGuidanceEngine.buildPlan(
                position = pos,
                targets = targets,
                initialQuantity = initialQty,
                executedPartialQtyTotal = newExecutedPartialTotal
            )

            val trailingAdvice = if (marketCtx.isDataReliable && structuralProtection != null) {
                AdaptiveTrailingStopAdvisor.evaluate(
                    position = pos,
                    context = marketCtx,
                    metrics = metrics,
                    breakEvenAdvice = breakEvenAdvice,
                    structuralProtection = structuralProtection,
                    lastSuggestedSl = prev?.lastSuggestedSl,
                    peakFavorablePrice = peakFavorable,
                    atrMultiplier = trailingSlAtrMultiplier,
                    profitLockTriggerR = profitLockTriggerR,
                    profitLockFloorPct = profitLockFloorPct,
                    instrumentRules = rules
                )
            } else prev?.trailingStopAdvice

            val trendHealth = if (marketCtx.isDataReliable) {
                TrendStrengthMonitor.evaluate(pos, marketCtx)
            } else prev?.trendHealth

            val reversalAssessment = if (marketCtx.isDataReliable && trendHealth != null) {
                EarlyReversalExitAnalyzer.evaluate(
                    position = pos,
                    context = marketCtx,
                    trendHealth = trendHealth,
                    structuralInvalidationPrice = structuralProtection?.structuralInvalidationPrice
                )
            } else prev?.reversalAssessment

            val adaptiveTp1 = if (marketCtx.isDataReliable &&
                structuralProtection != null &&
                trendHealth != null &&
                reversalAssessment != null
            ) {
                DynamicProfitTargetAnalyzer.evaluateAdaptiveTp1(
                    position = pos,
                    context = marketCtx,
                    metrics = metrics,
                    targets = targets,
                    structuralProtection = structuralProtection,
                    trendHealth = trendHealth,
                    reversalAssessment = reversalAssessment,
                    tp1Completed = tp1Completed,
                    instrumentRules = rules
                )
            } else prev?.adaptiveTp1Assessment

            val adaptiveRunner = if (marketCtx.isDataReliable &&
                structuralProtection != null &&
                trendHealth != null &&
                reversalAssessment != null &&
                trailingAdvice != null
            ) {
                AdaptiveProfitRunnerEngine.evaluate(
                    position = pos,
                    context = marketCtx,
                    metrics = metrics,
                    initialQuantity = initialQty,
                    tp1Completed = tp1Completed,
                    peakPriceSinceTp1 = peakSinceTp1,
                    highestObservedRoiPct = peakState.maxAchievedRoiPct,
                    trendHealth = trendHealth,
                    reversalAssessment = reversalAssessment,
                    structuralProtection = structuralProtection,
                    trailingStopAdvice = trailingAdvice,
                    instrumentRules = rules
                )
            } else prev?.adaptiveRunnerAssessment

            val bookedKeys = prev?.bookedCheckpointKeys.orEmpty()

            val givebackAssessment = if (marketCtx.isDataReliable &&
                structuralProtection != null &&
                trendHealth != null &&
                reversalAssessment != null &&
                trailingAdvice != null
            ) {
                ProfitGivebackPreventionEngine.evaluate(
                    position = pos,
                    context = marketCtx,
                    metrics = metrics,
                    peakState = peakState,
                    trendHealth = trendHealth,
                    reversalAssessment = reversalAssessment,
                    structuralProtection = structuralProtection,
                    breakEvenAdvice = breakEvenAdvice,
                    trailingStopAdvice = trailingAdvice
                )
            } else prev?.givebackAssessment

            val progressiveExit = if (marketCtx.isDataReliable &&
                structuralProtection != null &&
                trendHealth != null &&
                reversalAssessment != null &&
                trailingAdvice != null &&
                givebackAssessment != null
            ) {
                ProgressiveExitEngine.evaluate(
                    position = pos,
                    context = marketCtx,
                    metrics = metrics,
                    giveback = givebackAssessment,
                    trendHealth = trendHealth,
                    reversalAssessment = reversalAssessment,
                    structuralProtection = structuralProtection,
                    breakEvenAdvice = breakEvenAdvice,
                    trailingStopAdvice = trailingAdvice,
                    adaptiveTp1 = adaptiveTp1,
                    adaptiveRunner = adaptiveRunner,
                    targets = targets,
                    bookedCheckpointKeys = bookedKeys,
                    instrumentRules = rules
                )
            } else {
                val peakRoi = maxOf(prev?.highestObservedRoiPct ?: 0.0, metrics.netRoePct, 0.0)
                (prev?.progressiveExitAssessment ?: ProgressiveExitAssessment(
                    action = ProgressiveExitAction.WAIT_FOR_RELIABLE_DATA,
                    activeCheckpointRoiPct = ProgressiveExitEngine.ROI_CHECKPOINTS.lastOrNull { peakRoi >= it },
                    checkpointTierLabel = ProgressiveExitEngine.tierLabelFor(peakRoi),
                    extendedTrendMode = (prev?.extendedTrendMode == true) || peakRoi >= 300.0,
                    reversalBeforeProfitMilestone = false,
                    pullbackVsReversalLabel = "Data Unverified",
                    confidencePct = 0,
                    rationale = marketCtx.dataIssueReason ?: "Market data unavailable",
                    supportingSignals = listOfNotNull(marketCtx.dataIssueReason)
                )).copy(
                    action = ProgressiveExitAction.WAIT_FOR_RELIABLE_DATA,
                    pullbackVsReversalLabel = "Data Unverified",
                    confidencePct = 0,
                    rationale = marketCtx.dataIssueReason ?: "Market data unavailable"
                )
            }

            val extendedTrendMode = (prev?.extendedTrendMode == true) ||
                peakState.maxAchievedRoiPct >= 300.0 ||
                metrics.netRoePct >= 300.0 ||
                (progressiveExit?.extendedTrendMode == true)

            val checkpoints = ProgressiveExitEngine.buildMilestoneCheckpoints(
                maxAchievedRoiPct = peakState.maxAchievedRoiPct,
                currentRoiPct = metrics.netRoePct,
                bookedCheckpointKeys = bookedKeys,
                extendedTrendMode = extendedTrendMode
            )

            val exitDecision: IntelligentExitDecision = if (
                marketCtx.isDataReliable &&
                structuralProtection != null &&
                trailingAdvice != null &&
                trendHealth != null &&
                reversalAssessment != null
            ) {
                IntelligentExitDecisionEngine.decide(
                    position = pos,
                    context = marketCtx,
                    metrics = metrics,
                    targets = targets,
                    partialPlan = partialPlan,
                    breakEvenAdvice = breakEvenAdvice,
                    trailingStopAdvice = trailingAdvice,
                    structuralProtection = structuralProtection,
                    trendHealth = trendHealth,
                    reversalAssessment = reversalAssessment,
                    adaptiveTp1Assessment = adaptiveTp1,
                    adaptiveRunnerAssessment = adaptiveRunner,
                    givebackAssessment = givebackAssessment,
                    progressiveExitAssessment = progressiveExit
                )
            } else {
                IntelligentExitDecision(
                    primaryAction = ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE,
                    confidencePct = 0,
                    headline = "Wait for Reliable Data",
                    explanation = "Live candle or multi-timeframe market data is unavailable or stale (${marketCtx.dataIssueReason ?: "feed issue"}). Waiting for verified market data before advising changes.",
                    evidenceBullets = listOfNotNull(marketCtx.dataIssueReason),
                    nextTriggerCondition = "Guidance resumes once reliable candle data arrives.",
                    isReliableData = false,
                    staleReason = marketCtx.dataIssueReason ?: "Market data unavailable"
                )
            }

            val lifecycleState = TradeLifecycleTracker.determineLifecycleState(
                previousState = prev?.lifecycleState,
                position = pos,
                context = marketCtx,
                metrics = metrics,
                targets = targets,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingAdvice ?: prev?.trailingStopAdvice
                ?: TrailingStopAdvice(
                    currentExchangeSl = pos.exchangeStopLoss,
                    lastSuggestedSl = prev?.lastSuggestedSl,
                    newSuggestedSl = prev?.lastSuggestedSl,
                    effectiveStopFloor = pos.exchangeStopLoss,
                    shouldTightenExchangeSl = false,
                    monotonicPreserved = true,
                    structuralAnchorLabel = "Unavailable",
                    estProtectedNetProfitUsd = null,
                    slRiskWarning = null,
                    rationale = "Waiting for market data"
                ),
                reversalAssessment = reversalAssessment ?: prev?.reversalAssessment
                ?: ReversalExitAssessment(
                    tier = ReversalExitTier.NORMAL_PULLBACK,
                    reversalRiskScore = 0,
                    againstPosition = false,
                    signalsDetected = emptyList(),
                    invalidationPrice = null,
                    summary = "Market data unavailable"
                ),
                exitDecision = exitDecision,
                qtyReducedConfirmedThisCycle = qtyReducedConfirmed > 0.0,
                isExchangeConnected = true,
                tp1Completed = tp1Completed,
                adaptiveTp1Assessment = adaptiveTp1,
                adaptiveRunnerAssessment = adaptiveRunner
            )

            val persistedSuggestedSl = trailingAdvice?.newSuggestedSl ?: prev?.lastSuggestedSl
            val historyList = prev?.guidanceHistory.orEmpty().toMutableList()
            val shouldLogHistory = prev == null ||
                prev.exitDecision.primaryAction != exitDecision.primaryAction ||
                prev.lifecycleState != lifecycleState ||
                qtyReducedConfirmed > 0.0 ||
                qtyAdded > 0.0 ||
                exchangeSlChanged

            if (shouldLogHistory) {
                val reason = when {
                    prev == null && pos.originKind.isManualLocal ->
                        "Manual position tracking started (${pos.originKind.label})."
                    prev == null ->
                        "Position detected on exchange (${pos.originKind.label})."
                    qtyReducedConfirmed > 0.0 ->
                        "Confirmed partial close: -${String.format(Locale.US, "%.4f", qtyReducedConfirmed)} ${pos.symbol}."
                    qtyAdded > 0.0 ->
                        "Position size increased: +${String.format(Locale.US, "%.4f", qtyAdded)} (new avg entry ${String.format(Locale.US, "%.2f", pos.avgEntryPrice)})."
                    exchangeSlChanged ->
                        if (pos.originKind.isManualLocal) {
                            "Manual SL updated to ${pos.exchangeStopLoss?.let { String.format(Locale.US, "%.2f", it) } ?: "None"}."
                        } else {
                            "Exchange SL updated to ${pos.exchangeStopLoss?.let { String.format(Locale.US, "%.2f", it) } ?: "None"}."
                        }
                    else -> exitDecision.headline
                }
                historyList.add(
                    0,
                    GuidanceHistoryItem(
                        id = UUID.randomUUID().toString(),
                        timestampMillis = nowMillis,
                        lifecycleState = lifecycleState,
                        previousAction = prev?.exitDecision?.primaryAction,
                        newAction = exitDecision.primaryAction,
                        triggerPrice = refPrice,
                        reason = reason
                    )
                )
            }

            val provisional = MonitoredPositionState(
                lifecycleId = lifecycleId,
                positionKey = pos.positionKey,
                exchangeEnvironmentCode = pos.exchangeEnvironmentCode,
                symbol = pos.symbol,
                side = pos.side,
                positionIdx = pos.positionIdx,
                originKind = pos.originKind,
                matchedSignalId = pos.matchedSignalId ?: prev?.matchedSignalId,
                lifecycleState = lifecycleState,
                snapshot = pos,
                initialQuantity = initialQty,
                previousObservedQuantity = pos.size,
                executedPartialQtyTotal = newExecutedPartialTotal,
                accumulatedRealizedPnlUsd = accumulatedRealized,
                peakFavorablePrice = peakFavorable,
                worstAdversePrice = worstAdverse,
                baselineInitialRiskPerUnit = baselineRisk,
                metrics = metrics,
                targets = targets,
                partialPlan = partialPlan,
                breakEvenAdvice = breakEvenAdvice,
                trailingStopAdvice = trailingAdvice,
                structuralProtection = structuralProtection,
                trendHealth = trendHealth,
                reversalAssessment = reversalAssessment,
                exitDecision = exitDecision,
                lastSuggestedSl = persistedSuggestedSl,
                guidanceHistory = historyList.take(50),
                firedNotificationKeys = prev?.firedNotificationKeys.orEmpty(),
                openedAtMillis = openedAt,
                closedAtMillis = null,
                exchangeUpdatedTimeMillis = pos.updatedTimeMillis,
                marketCandleTimestampMillis = marketCtx.candleTimestampMillis,
                lastAnalysisTimestampMillis = nowMillis,
                isExchangeConnected = true,
                staleReason = if (!marketCtx.isDataReliable) marketCtx.dataIssueReason else null,
                tp1Completed = tp1Completed,
                tp1CompletedAtMillis = tp1CompletedAt,
                tp1ExecutedQty = tp1ExecutedQty,
                adaptiveTp1Assessment = adaptiveTp1,
                adaptiveRunnerAssessment = adaptiveRunner,
                highestObservedRoiPct = peakState.maxAchievedRoiPct,
                peakPriceSinceTp1 = peakSinceTp1,
                instrumentRules = rules,
                initialStopLoss = prev?.initialStopLoss ?: pos.exchangeStopLoss,
                peakUnrealizedPnlUsd = peakState.peakUnrealizedPnlUsd,
                peakPrice = peakState.peakPrice,
                peakTimestampMillis = peakState.peakTimestampMillis,
                givebackAssessment = givebackAssessment,
                progressiveExitAssessment = progressiveExit,
                milestoneCheckpoints = checkpoints,
                bookedCheckpointKeys = bookedKeys,
                extendedTrendMode = extendedTrendMode,
                isManualPosition = pos.originKind.isManualLocal || pos.positionKey.startsWith("MANUAL:"),
                isPaused = prev?.isPaused ?: false,
                geminiAnalysis = prev?.geminiAnalysis,
                timeframeCode = prev?.timeframeCode ?: explicitTimeframe,
                note = prev?.note ?: explicitNote
            )

            val (emittedNotifs, nextKeys) = TradeGuidanceNotificationManager.evaluateNotifications(
                previous = prev,
                current = provisional,
                prefs = alertPrefs,
                nowMillis = nowMillis
            )
            return provisional.copy(firedNotificationKeys = nextKeys.toList()) to emittedNotifs
        }

        private fun reconcileConfirmations(
            existingConfirmations: List<PendingConfirmationRecommendation>,
            activePositions: List<MonitoredPositionState>,
            marketContextsBySymbol: Map<String, PositionMarketContext>,
            prefs: ProfitGuidanceAlertPreferences,
            nowMillis: Long
        ): Pair<List<PendingConfirmationRecommendation>, List<ProfitGuidanceNotification>> {
            val activeByKey = activePositions.associateBy { it.positionKey }
            val updatedList = mutableListOf<PendingConfirmationRecommendation>()
            val newNotifs = mutableListOf<ProfitGuidanceNotification>()

            for (conf in existingConfirmations) {
                if (conf.status != ProfitConfirmationStatus.PENDING) {
                    updatedList += conf
                    continue
                }
                if (nowMillis > conf.expiresAtMillis) {
                    updatedList += conf.copy(
                        status = ProfitConfirmationStatus.EXPIRED,
                        resolvedAtMillis = nowMillis,
                        resolutionNote = "Recommendation expired."
                    )
                    continue
                }
                val live = activeByKey[conf.positionKey]
                if (live == null || live.snapshot.size <= 0.0) {
                    updatedList += conf.copy(
                        status = ProfitConfirmationStatus.INVALIDATED_POSITION_CLOSED,
                        resolvedAtMillis = nowMillis,
                        resolutionNote = "Position closed before confirmation."
                    )
                    continue
                }

                val isShort = live.side.isShort
                val livePrice = live.snapshot.effectiveMarketPrice
                val shouldInvalidateReason: String? = when (conf.actionType) {
                    ConfirmationActionType.TP1_PARTIAL_CLOSE -> when {
                        live.tp1Completed -> "TP1 already completed."
                        live.exitDecision.primaryAction == ProfitExitAction.EXIT_RECOMMENDED ->
                            "Superseded by full exit recommendation."
                        live.metrics.estimatedNetUnrealizedPnlUsd <= 0.0 ->
                            "Position returned below net profit before TP1 confirmation."
                        else -> null
                    }
                    ConfirmationActionType.RUNNER_PARTIAL_CLOSE -> when {
                        conf.checkpointKey != null && conf.checkpointKey in live.bookedCheckpointKeys ->
                            "Checkpoint ${conf.checkpointKey} already booked."
                        live.exitDecision.primaryAction == ProfitExitAction.EXIT_RECOMMENDED ->
                            "Superseded by full exit recommendation."
                        live.metrics.estimatedNetUnrealizedPnlUsd <= 0.0 ->
                            "Position returned below net profit before partial close confirmation."
                        else -> null
                    }
                    ConfirmationActionType.MOVE_SL_BREAK_EVEN,
                    ConfirmationActionType.UPDATE_TRAILING_SL -> {
                        val propSl = conf.proposedStopLoss ?: 0.0
                        val exSl = live.snapshot.exchangeStopLoss
                        when {
                            live.exitDecision.primaryAction == ProfitExitAction.EXIT_RECOMMENDED ->
                                "Superseded by full exit recommendation."
                            (!isShort && propSl >= livePrice) || (isShort && propSl <= livePrice) ->
                                "Market price crossed proposed Stop Loss before confirmation."
                            exSl != null && ((!isShort && exSl >= propSl) || (isShort && exSl <= propSl)) ->
                                "Current SL already meets or exceeds proposed level."
                            else -> null
                        }
                    }
                    ConfirmationActionType.FULL_POSITION_EXIT -> {
                        if ((live.trendHealth?.trendStrengthScore ?: 0) >= 75 &&
                            (live.reversalAssessment?.reversalRiskScore ?: 100) < 30 &&
                            live.progressiveExitAssessment?.action != ProgressiveExitAction.RECOMMEND_CLOSE_REMAINING_POSITION
                        ) {
                            "Trend resumed cleanly; full exit no longer required."
                        } else null
                    }
                }

                if (shouldInvalidateReason != null) {
                    updatedList += conf.copy(
                        status = ProfitConfirmationStatus.INVALIDATED_MARKET_CHANGED,
                        resolvedAtMillis = nowMillis,
                        resolutionNote = shouldInvalidateReason
                    )
                } else {
                    updatedList += conf
                }
            }

            for (pos in activePositions) {
                if (pos.isPaused || !pos.exitDecision.isReliableData || !pos.isExchangeConnected) continue
                val alreadyPending = updatedList.any { it.positionKey == pos.positionKey && it.status == ProfitConfirmationStatus.PENDING }
                if (alreadyPending) continue

                val rules = pos.instrumentRules ?: InstrumentTradingRules(symbol = pos.symbol)
                val atr = marketContextsBySymbol[pos.symbol]?.atr14?.takeIf { it > 0.0 } ?: (pos.snapshot.avgEntryPrice * 0.01)
                val recentRejected = updatedList.filter {
                    it.positionKey == pos.positionKey &&
                        it.status == ProfitConfirmationStatus.REJECTED &&
                        (nowMillis - (it.resolvedAtMillis ?: it.createdAtMillis)) < REJECTION_COOLDOWN_MS
                }

                val candidate = buildCandidateConfirmation(
                    pos = pos,
                    rules = rules,
                    atr = atr,
                    recentRejected = recentRejected,
                    nowMillis = nowMillis
                )
                if (candidate != null) {
                    updatedList.add(0, candidate)
                    if (prefs.enabled && prefs.alertOnConfirmationRequired) {
                        newNotifs += TradeGuidanceNotificationManager.buildConfirmationRequiredNotification(candidate)
                    }
                }
            }

            return updatedList to newNotifs
        }

        private fun buildCandidateConfirmation(
            pos: MonitoredPositionState,
            rules: InstrumentTradingRules,
            atr: Double,
            recentRejected: List<PendingConfirmationRecommendation>,
            nowMillis: Long
        ): PendingConfirmationRecommendation? {
            val isShort = pos.side.isShort
            val refPrice = pos.snapshot.effectiveMarketPrice
            val confId = UUID.randomUUID().toString()
            val linkId = "fp_${confId.replace("-", "").take(28)}"

            fun wasRecentlyRejected(type: ConfirmationActionType, proposedSl: Double? = null): Boolean {
                val rej = recentRejected.firstOrNull { it.actionType == type } ?: return false
                if (proposedSl != null && rej.proposedStopLoss != null) {
                    val improvement = if (!isShort) proposedSl - rej.proposedStopLoss else rej.proposedStopLoss - proposedSl
                    if (improvement >= atr * 0.30) return false
                }
                if (type == ConfirmationActionType.TP1_PARTIAL_CLOSE ||
                    type == ConfirmationActionType.RUNNER_PARTIAL_CLOSE ||
                    type == ConfirmationActionType.FULL_POSITION_EXIT
                ) {
                    val priceMove = abs(refPrice - rej.triggerPriceAtCreation)
                    if (priceMove >= atr * 0.65) return false
                }
                return true
            }

            // Priority 1: Full Exit Recommendation (includes confirmed reversal before milestones)
            val wantsFullExit = pos.exitDecision.primaryAction == ProfitExitAction.EXIT_RECOMMENDED ||
                pos.progressiveExitAssessment?.action == ProgressiveExitAction.RECOMMEND_CLOSE_REMAINING_POSITION ||
                pos.adaptiveRunnerAssessment?.runnerState == AdaptiveRunnerState.CONFIRMED_STRUCTURAL_REVERSAL ||
                pos.adaptiveRunnerAssessment?.runnerState == AdaptiveRunnerState.TRADE_THESIS_INVALIDATED ||
                pos.adaptiveTp1Assessment?.decision == AdaptiveTp1Decision.FULL_EXIT_SMALL_POSITION

            if (wantsFullExit && !wasRecentlyRejected(ConfirmationActionType.FULL_POSITION_EXIT)) {
                val fullQty = ExchangePrecisionHelper.roundQtyDownToStep(pos.snapshot.size, rules.qtyStep)
                    .takeIf { it >= rules.minOrderQty } ?: pos.snapshot.size
                val totalFees = pos.metrics.estimatedEntryFeeUsd + pos.metrics.estimatedExitFeeUsd +
                    pos.metrics.estimatedExitSlippageUsd + pos.metrics.estimatedFundingCostUsd
                return PendingConfirmationRecommendation(
                    confirmationId = confId,
                    lifecycleId = pos.lifecycleId,
                    positionKey = pos.positionKey,
                    symbol = pos.symbol,
                    side = pos.side,
                    positionIdx = pos.positionIdx,
                    actionType = ConfirmationActionType.FULL_POSITION_EXIT,
                    status = ProfitConfirmationStatus.PENDING,
                    title = "Confirm Close Remaining: ${pos.symbol} ${pos.side.label}",
                    reason = pos.exitDecision.explanation,
                    proposedClosePct = 100.0,
                    proposedOrderQty = fullQty,
                    remainingQtyAfterAction = 0.0,
                    currentExchangeStopLoss = pos.snapshot.exchangeStopLoss,
                    triggerPriceAtCreation = refPrice,
                    estimatedGrossPnlUsd = pos.metrics.grossUnrealizedPnlUsd,
                    estimatedFeesAndFundingUsd = totalFees,
                    estimatedNetPnlUsd = pos.metrics.estimatedNetUnrealizedPnlUsd,
                    expectedNetRr = pos.metrics.currentRMultiple,
                    idempotencyKey = linkId,
                    createdAtMillis = nowMillis,
                    expiresAtMillis = nowMillis + CONFIRMATION_TTL_TP_EXIT_MS
                )
            }

            // Priority 2: Progressive Exit / Checkpoint / Giveback Partial Booking (respects bookedCheckpointKeys)
            val prog = pos.progressiveExitAssessment
            if (prog != null &&
                prog.action == ProgressiveExitAction.RECOMMEND_PARTIAL_EXIT &&
                !prog.duplicateCheckpointBlocked &&
                (prog.checkpointKey == null || prog.checkpointKey !in pos.bookedCheckpointKeys) &&
                (prog.recommendedPartialQty ?: 0.0) >= rules.minOrderQty
            ) {
                val actionType = if (!pos.tp1Completed) ConfirmationActionType.TP1_PARTIAL_CLOSE else ConfirmationActionType.RUNNER_PARTIAL_CLOSE
                if (!wasRecentlyRejected(actionType)) {
                    val qty = prog.recommendedPartialQty ?: 0.0
                    val pct = prog.recommendedPartialPct ?: 30.0
                    val ratio = (qty / pos.snapshot.size.coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
                    val sliceFees = (pos.metrics.estimatedEntryFeeUsd + pos.metrics.estimatedExitFeeUsd +
                        pos.metrics.estimatedExitSlippageUsd + pos.metrics.estimatedFundingCostUsd) * ratio
                    val sliceGross = pos.metrics.grossUnrealizedPnlUsd * ratio
                    return PendingConfirmationRecommendation(
                        confirmationId = confId,
                        lifecycleId = pos.lifecycleId,
                        positionKey = pos.positionKey,
                        symbol = pos.symbol,
                        side = pos.side,
                        positionIdx = pos.positionIdx,
                        actionType = actionType,
                        status = ProfitConfirmationStatus.PENDING,
                        title = "Confirm Partial Profit (${pct.toInt()}% • ${prog.checkpointTierLabel})",
                        reason = prog.rationale,
                        proposedClosePct = pct,
                        proposedOrderQty = qty,
                        remainingQtyAfterAction = prog.remainingQtyAfterPartial,
                        proposedStopLoss = prog.proposedStopLoss ?: pos.breakEvenAdvice?.proposedSlPrice,
                        currentExchangeStopLoss = pos.snapshot.exchangeStopLoss,
                        netBreakEvenPrice = pos.breakEvenAdvice?.netBreakEvenPrice,
                        triggerPriceAtCreation = refPrice,
                        estimatedGrossPnlUsd = sliceGross,
                        estimatedFeesAndFundingUsd = sliceFees,
                        estimatedNetPnlUsd = sliceGross - sliceFees,
                        expectedNetRr = pos.metrics.currentRMultiple,
                        idempotencyKey = linkId,
                        createdAtMillis = nowMillis,
                        expiresAtMillis = nowMillis + CONFIRMATION_TTL_TP_EXIT_MS,
                        checkpointKey = prog.checkpointKey
                    )
                }
            }

            // Priority 3: Adaptive TP1 Partial Close (strictly gated by !tp1Completed & minOrderQty)
            val tp1 = pos.adaptiveTp1Assessment
            if (!pos.tp1Completed &&
                tp1 != null &&
                tp1.decision == AdaptiveTp1Decision.TAKE_PARTIAL_TP1 &&
                tp1.adjustedCloseQty >= rules.minOrderQty &&
                "TP1_ADAPTIVE" !in pos.bookedCheckpointKeys &&
                !wasRecentlyRejected(ConfirmationActionType.TP1_PARTIAL_CLOSE)
            ) {
                return PendingConfirmationRecommendation(
                    confirmationId = confId,
                    lifecycleId = pos.lifecycleId,
                    positionKey = pos.positionKey,
                    symbol = pos.symbol,
                    side = pos.side,
                    positionIdx = pos.positionIdx,
                    actionType = ConfirmationActionType.TP1_PARTIAL_CLOSE,
                    status = ProfitConfirmationStatus.PENDING,
                    title = "Confirm Adaptive TP1 (${tp1.recommendedClosePct.toInt()}% Partial Close)",
                    reason = tp1.rationale,
                    proposedClosePct = tp1.recommendedClosePct,
                    proposedOrderQty = tp1.adjustedCloseQty,
                    remainingQtyAfterAction = tp1.remainingQtyAfterTp1,
                    proposedStopLoss = pos.breakEvenAdvice?.proposedSlPrice,
                    currentExchangeStopLoss = pos.snapshot.exchangeStopLoss,
                    netBreakEvenPrice = pos.breakEvenAdvice?.netBreakEvenPrice,
                    triggerPriceAtCreation = refPrice,
                    estimatedGrossPnlUsd = tp1.estimatedGrossPnlUsd,
                    estimatedFeesAndFundingUsd = tp1.estimatedFeesAndFundingUsd,
                    estimatedNetPnlUsd = tp1.estimatedNetPnlUsd,
                    expectedNetRr = tp1.expectedNetRrAtTp1,
                    idempotencyKey = linkId,
                    createdAtMillis = nowMillis,
                    expiresAtMillis = nowMillis + CONFIRMATION_TTL_TP_EXIT_MS,
                    checkpointKey = "TP1_ADAPTIVE"
                )
            }

            // Priority 4: Move SL to Fee-Aware Net Break-Even / Profit-Lock
            val be = pos.breakEvenAdvice
            if (be != null && be.isTriggered &&
                !wasRecentlyRejected(ConfirmationActionType.MOVE_SL_BREAK_EVEN, be.proposedSlPrice)
            ) {
                return PendingConfirmationRecommendation(
                    confirmationId = confId,
                    lifecycleId = pos.lifecycleId,
                    positionKey = pos.positionKey,
                    symbol = pos.symbol,
                    side = pos.side,
                    positionIdx = pos.positionIdx,
                    actionType = ConfirmationActionType.MOVE_SL_BREAK_EVEN,
                    status = ProfitConfirmationStatus.PENDING,
                    title = "Confirm Move SL to ${be.tier.label}",
                    reason = be.rationale,
                    proposedStopLoss = be.proposedSlPrice,
                    currentExchangeStopLoss = pos.snapshot.exchangeStopLoss,
                    netBreakEvenPrice = be.netBreakEvenPrice,
                    triggerPriceAtCreation = refPrice,
                    estimatedFeesAndFundingUsd = be.estimatedFeesAndFundingUsd,
                    estimatedNetPnlUsd = be.expectedNetOutcomeIfTriggeredUsd,
                    expectedNetRr = pos.metrics.currentRMultiple,
                    idempotencyKey = linkId,
                    createdAtMillis = nowMillis,
                    expiresAtMillis = nowMillis + CONFIRMATION_TTL_SL_MS
                )
            }

            // Priority 5: Update Adaptive Trailing Stop Loss
            val trail = pos.trailingStopAdvice
            val newTrailSl = trail?.newSuggestedSl
            if (trail != null && trail.shouldTightenExchangeSl && newTrailSl != null &&
                (pos.metrics.currentRMultiple >= 1.2 || pos.extendedTrendMode ||
                    prog?.action == ProgressiveExitAction.RECOMMEND_TRAILING_ADJUSTMENT) &&
                !wasRecentlyRejected(ConfirmationActionType.UPDATE_TRAILING_SL, newTrailSl)
            ) {
                return PendingConfirmationRecommendation(
                    confirmationId = confId,
                    lifecycleId = pos.lifecycleId,
                    positionKey = pos.positionKey,
                    symbol = pos.symbol,
                    side = pos.side,
                    positionIdx = pos.positionIdx,
                    actionType = ConfirmationActionType.UPDATE_TRAILING_SL,
                    status = ProfitConfirmationStatus.PENDING,
                    title = "Confirm Trailing Stop (${trail.selectedMethod.name})",
                    reason = trail.rationale,
                    proposedStopLoss = newTrailSl,
                    currentExchangeStopLoss = pos.snapshot.exchangeStopLoss,
                    netBreakEvenPrice = be?.netBreakEvenPrice,
                    triggerPriceAtCreation = refPrice,
                    estimatedNetPnlUsd = trail.estProtectedNetProfitUsd,
                    expectedNetRr = pos.metrics.currentRMultiple,
                    idempotencyKey = linkId,
                    createdAtMillis = nowMillis,
                    expiresAtMillis = nowMillis + CONFIRMATION_TTL_SL_MS
                )
            }

            return null
        }

        fun applyRejectionToSnapshot(
            snapshot: ProfitGuidancePersistedSnapshot,
            confirmationId: String,
            nowMillis: Long = System.currentTimeMillis()
        ): ProfitGuidancePersistedSnapshot {
            val target = snapshot.pendingConfirmations.firstOrNull { it.confirmationId == confirmationId }
                ?: return snapshot
            if (target.status != ProfitConfirmationStatus.PENDING) return snapshot

            val updatedConf = target.copy(
                status = ProfitConfirmationStatus.REJECTED,
                resolvedAtMillis = nowMillis,
                resolutionNote = "Rejected by user; position unchanged."
            )
            val updatedList = snapshot.pendingConfirmations.map {
                if (it.confirmationId == confirmationId) updatedConf else it
            }
            val updatedActive = snapshot.activePositions.map { pos ->
                if (pos.positionKey == target.positionKey) {
                    val hist = listOf(
                        GuidanceHistoryItem(
                            id = UUID.randomUUID().toString(),
                            timestampMillis = nowMillis,
                            lifecycleState = pos.lifecycleState,
                            previousAction = pos.exitDecision.primaryAction,
                            newAction = pos.exitDecision.primaryAction,
                            triggerPrice = pos.snapshot.effectiveMarketPrice,
                            reason = "User rejected ${target.actionType.label}."
                        )
                    ) + pos.guidanceHistory
                    pos.copy(guidanceHistory = hist.take(50))
                } else pos
            }
            return snapshot.copy(
                activePositions = updatedActive,
                pendingConfirmations = updatedList
            )
        }

        fun applyExecutionOutcomeToSnapshot(
            snapshot: ProfitGuidancePersistedSnapshot,
            outcome: ProfitExecutionOutcome,
            takerFeeRatePct: Double = 0.055,
            slippagePct: Double = 0.03,
            fundingRatePer8hPct: Double = 0.01,
            nowMillis: Long = System.currentTimeMillis()
        ): ProfitGuidancePersistedSnapshot {
            val conf = outcome.updatedConfirmation
            val audit = outcome.auditRecord
            val nextConfs = snapshot.pendingConfirmations.map {
                if (it.confirmationId == conf.confirmationId) conf else it
            }
            val nextAudits = (listOf(audit) + snapshot.executionAudits).take(60)
            val execNotif = TradeGuidanceNotificationManager.buildExecutionOutcomeNotification(conf, audit, nowMillis)
            val nextNotifs = (listOf(execNotif) + snapshot.notifications).distinctBy { it.dedupKey }.take(100)

            if (audit.status != ProfitConfirmationStatus.EXECUTED_VERIFIED) {
                val updatedPosWithErr = snapshot.activePositions.map { pos ->
                    if (pos.positionKey != conf.positionKey) pos
                    else {
                        val hist = listOf(
                            GuidanceHistoryItem(
                                id = UUID.randomUUID().toString(),
                                timestampMillis = nowMillis,
                                lifecycleState = pos.lifecycleState,
                                previousAction = pos.exitDecision.primaryAction,
                                newAction = pos.exitDecision.primaryAction,
                                triggerPrice = pos.snapshot.effectiveMarketPrice,
                                reason = "Execution not applied (${audit.status.label}): ${audit.failureReason ?: conf.resolutionNote}"
                            )
                        ) + pos.guidanceHistory
                        pos.copy(guidanceHistory = hist.take(50))
                    }
                }
                return snapshot.copy(
                    activePositions = updatedPosWithErr,
                    pendingConfirmations = nextConfs,
                    executionAudits = nextAudits,
                    notifications = nextNotifs
                )
            }

            val nextActive = mutableListOf<MonitoredPositionState>()
            val newlyClosed = mutableListOf<MonitoredPositionState>()

            for (pos in snapshot.activePositions) {
                if (pos.positionKey != conf.positionKey) {
                    nextActive += pos
                    continue
                }

                when (conf.actionType) {
                    ConfirmationActionType.FULL_POSITION_EXIT -> {
                        val remainingAfter = outcome.verifiedPositionAfter?.size ?: 0.0
                        val realizedTotal = pos.accumulatedRealizedPnlUsd + (audit.realizedPnlUsd ?: 0.0)
                        if (remainingAfter <= 0.0) {
                            val closeLabel = if (pos.isManualPosition) "Manual confirmation applied" else "Confirmed full exit verified on Bybit (Order ${audit.exchangeOrderId ?: "N/A"})"
                            val closedHist = listOf(
                                GuidanceHistoryItem(
                                    id = UUID.randomUUID().toString(),
                                    timestampMillis = nowMillis,
                                    lifecycleState = ProfitLifecycleState.POSITION_CLOSED,
                                    previousAction = pos.exitDecision.primaryAction,
                                    newAction = ProfitExitAction.HOLD,
                                    triggerPrice = audit.avgFillPrice ?: pos.snapshot.effectiveMarketPrice,
                                    reason = closeLabel
                                )
                            ) + pos.guidanceHistory
                            newlyClosed += pos.copy(
                                lifecycleState = ProfitLifecycleState.POSITION_CLOSED,
                                snapshot = pos.snapshot.copy(size = 0.0, updatedTimeMillis = nowMillis),
                                accumulatedRealizedPnlUsd = realizedTotal,
                                executedPartialQtyTotal = pos.initialQuantity,
                                closedAtMillis = nowMillis,
                                exchangeUpdatedTimeMillis = nowMillis,
                                guidanceHistory = closedHist.take(50)
                            )
                        } else {
                            val filled = audit.filledQty ?: 0.0
                            val updatedSnap = outcome.verifiedPositionAfter ?: pos.snapshot.copy(size = remainingAfter, updatedTimeMillis = nowMillis)
                            nextActive += pos.copy(
                                snapshot = updatedSnap,
                                previousObservedQuantity = updatedSnap.size,
                                executedPartialQtyTotal = pos.executedPartialQtyTotal + filled,
                                accumulatedRealizedPnlUsd = realizedTotal
                            )
                        }
                    }

                    ConfirmationActionType.TP1_PARTIAL_CLOSE,
                    ConfirmationActionType.RUNNER_PARTIAL_CLOSE -> {
                        val filled = audit.filledQty ?: 0.0
                        val remainingFallback = (pos.snapshot.size - filled)
                            .coerceAtLeast(0.0)
                            .let { if (it <= 1e-8) 0.0 else it }
                        val updatedSnap = outcome.verifiedPositionAfter?.let { after ->
                            if (after.size <= 1e-8 && remainingFallback > 1e-6 && filled < pos.snapshot.size * 0.95) {
                                after.copy(size = remainingFallback, updatedTimeMillis = nowMillis)
                            } else {
                                after
                            }
                        } ?: pos.snapshot.copy(
                            size = remainingFallback,
                            updatedTimeMillis = nowMillis
                        )
                        val isTp1 = conf.actionType == ConfirmationActionType.TP1_PARTIAL_CLOSE
                        val realizedTotal = pos.accumulatedRealizedPnlUsd + (audit.realizedPnlUsd ?: 0.0)
                        val nextState = if (updatedSnap.size <= 0.0) {
                            ProfitLifecycleState.POSITION_CLOSED
                        } else if (isTp1) {
                            ProfitLifecycleState.TP1_EXECUTED
                        } else {
                            ProfitLifecycleState.RUNNER_ACTIVE
                        }
                        val hist = listOf(
                            GuidanceHistoryItem(
                                id = UUID.randomUUID().toString(),
                                timestampMillis = nowMillis,
                                lifecycleState = nextState,
                                previousAction = pos.exitDecision.primaryAction,
                                newAction = pos.exitDecision.primaryAction,
                                triggerPrice = audit.avgFillPrice ?: pos.snapshot.effectiveMarketPrice,
                                reason = "User-confirmed ${conf.actionType.label} applied ($filled ${pos.symbol})."
                            )
                        ) + pos.guidanceHistory

                        val newTp1Done = pos.tp1Completed || isTp1 || ((pos.executedPartialQtyTotal + filled) >= pos.initialQuantity * 0.15)
                        val nextBookedKeys = buildList {
                            addAll(pos.bookedCheckpointKeys)
                            conf.checkpointKey?.takeIf { it.isNotBlank() }?.let { add(it) }
                            if (isTp1) add("TP1_ADAPTIVE")
                        }.distinct()

                        val updatedMetrics = ProfitCalculationEngine.calculate(
                            side = pos.side,
                            currentQuantity = updatedSnap.size,
                            initialQuantity = pos.initialQuantity,
                            weightedEntryPrice = updatedSnap.avgEntryPrice,
                            referencePrice = updatedSnap.effectiveMarketPrice,
                            leverage = updatedSnap.leverage,
                            initialRiskPerUnit = pos.baselineInitialRiskPerUnit,
                            accumulatedRealizedPnlUsd = realizedTotal,
                            openedAtMillis = pos.openedAtMillis,
                            nowMillis = nowMillis,
                            takerFeeRatePct = takerFeeRatePct,
                            slippagePct = slippagePct,
                            fundingRatePer8hPct = fundingRatePer8hPct
                        )
                        val updatedCheckpoints = ProgressiveExitEngine.buildMilestoneCheckpoints(
                            maxAchievedRoiPct = pos.highestObservedRoiPct,
                            currentRoiPct = updatedMetrics.netRoePct,
                            bookedCheckpointKeys = nextBookedKeys,
                            extendedTrendMode = pos.extendedTrendMode
                        )
                        val updatedPos = pos.copy(
                            lifecycleState = nextState,
                            snapshot = updatedSnap,
                            previousObservedQuantity = updatedSnap.size,
                            executedPartialQtyTotal = pos.executedPartialQtyTotal + filled,
                            accumulatedRealizedPnlUsd = realizedTotal,
                            metrics = updatedMetrics,
                            tp1Completed = newTp1Done,
                            tp1CompletedAtMillis = pos.tp1CompletedAtMillis ?: if (newTp1Done) nowMillis else null,
                            tp1ExecutedQty = pos.tp1ExecutedQty + if (isTp1) filled else 0.0,
                            peakPriceSinceTp1 = pos.peakPriceSinceTp1 ?: if (newTp1Done) updatedSnap.effectiveMarketPrice else null,
                            bookedCheckpointKeys = nextBookedKeys,
                            milestoneCheckpoints = updatedCheckpoints,
                            exchangeUpdatedTimeMillis = nowMillis,
                            guidanceHistory = hist.take(50)
                        )
                        if (updatedSnap.size <= 0.0) {
                            newlyClosed += updatedPos.copy(closedAtMillis = nowMillis)
                        } else {
                            nextActive += updatedPos
                        }
                    }

                    ConfirmationActionType.MOVE_SL_BREAK_EVEN,
                    ConfirmationActionType.UPDATE_TRAILING_SL -> {
                        val verifiedSl = outcome.verifiedPositionAfter?.exchangeStopLoss ?: audit.requestedSl
                        val updatedSnap = (outcome.verifiedPositionAfter ?: pos.snapshot).copy(
                            exchangeStopLoss = verifiedSl,
                            updatedTimeMillis = nowMillis
                        )
                        val nextState = if (conf.actionType == ConfirmationActionType.MOVE_SL_BREAK_EVEN) {
                            ProfitLifecycleState.BREAK_EVEN_EXECUTED
                        } else if (pos.tp1Completed) {
                            ProfitLifecycleState.RUNNER_ACTIVE
                        } else {
                            ProfitLifecycleState.PROFIT_PROTECTION
                        }
                        val hist = listOf(
                            GuidanceHistoryItem(
                                id = UUID.randomUUID().toString(),
                                timestampMillis = nowMillis,
                                lifecycleState = nextState,
                                previousAction = pos.exitDecision.primaryAction,
                                newAction = pos.exitDecision.primaryAction,
                                triggerPrice = pos.snapshot.effectiveMarketPrice,
                                reason = "User-confirmed Stop Loss updated to $verifiedSl."
                            )
                        ) + pos.guidanceHistory
                        nextActive += pos.copy(
                            lifecycleState = nextState,
                            snapshot = updatedSnap,
                            lastSuggestedSl = verifiedSl ?: pos.lastSuggestedSl,
                            trailingStopAdvice = pos.trailingStopAdvice?.copy(
                                currentExchangeSl = verifiedSl,
                                shouldTightenExchangeSl = false,
                                slRiskWarning = null
                            ),
                            breakEvenAdvice = pos.breakEvenAdvice?.let { be ->
                                val isProtected = verifiedSl != null && (
                                    (!pos.side.isShort && verifiedSl >= be.netBreakEvenPrice) ||
                                        (pos.side.isShort && verifiedSl <= be.netBreakEvenPrice)
                                    )
                                be.copy(
                                    currentExchangeSl = verifiedSl,
                                    isAlreadyProtectedAtBreakEven = isProtected,
                                    isTriggered = false
                                )
                            },
                            exchangeUpdatedTimeMillis = nowMillis,
                            guidanceHistory = hist.take(50)
                        )
                    }
                }
            }

            return snapshot.copy(
                activePositions = nextActive,
                closedPositions = (newlyClosed + snapshot.closedPositions).distinctBy { it.lifecycleId }.take(50),
                pendingConfirmations = nextConfs,
                executionAudits = nextAudits,
                notifications = nextNotifs
            )
        }

        fun resolveFreshnessConflict(
            local: MonitoredPositionState,
            remoteUpdatedAtMs: Long,
            remoteAnalysisAtMs: Long
        ): String {
            return when {
                remoteUpdatedAtMs > local.exchangeUpdatedTimeMillis -> "REMOTE_NEWER"
                remoteUpdatedAtMs < local.exchangeUpdatedTimeMillis -> "LOCAL_NEWER"
                remoteAnalysisAtMs > local.lastAnalysisTimestampMillis -> "REMOTE_NEWER"
                else -> "LOCAL_NEWER"
            }
        }
    }
}
