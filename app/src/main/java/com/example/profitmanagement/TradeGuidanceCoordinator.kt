package com.example.profitmanagement

import android.content.Context
import com.example.data.FuturesRepository
import com.example.data.ProfitGuidanceStore
import com.example.model.BotConfig
import com.example.model.ChartAnalysis
import com.example.model.ExchangePositionSnapshot
import com.example.model.ExchangePositionSyncResult
import com.example.model.GuidanceHistoryItem
import com.example.model.IntelligentExitDecision
import com.example.model.MonitoredPositionState
import com.example.model.PositionMarketContext
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidanceNotification
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitLifecycleState
import com.example.model.ProfitPositionSide
import com.example.model.Timeframe
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Component L: TradeGuidanceCoordinator
 * Orchestrates read-only Bybit position monitoring, throttled market analysis caching,
 * deterministic lifecycle evaluation, local DataStore persistence, freshness conflict
 * resolution with Supabase, and isolated guidance notifications.
 */
class TradeGuidanceCoordinator(
    private val positionReader: ExchangePositionReader = BybitReadOnlyPositionClient(),
    private val marketRefreshMinIntervalMillis: Long = 20_000L,
    private val maxClosedHistoryToKeep: Int = 40
) {
    private val cycleMutex = Mutex()
    private val marketCache = ConcurrentHashMap<String, CachedMarketAnalysis>()

    private data class CachedMarketAnalysis(
        val analysis: ChartAnalysis,
        val fetchedAtMillis: Long
    )

    data class CycleEvaluationOutput(
        val updatedSnapshot: ProfitGuidancePersistedSnapshot,
        val newlyEmittedNotifications: List<ProfitGuidanceNotification>
    )

    suspend fun refreshAndEvaluate(
        context: Context,
        store: ProfitGuidanceStore,
        repository: FuturesRepository,
        config: BotConfig,
        knownSignalRefs: List<Triple<String, ProfitPositionSide, String>>,
        supabaseRepo: ProfitGuidanceSupabaseRepository? = null,
        supabaseUserId: String? = null,
        supabaseAccessToken: String? = null,
        forceMarketRefresh: Boolean = false,
        nowMillis: Long = System.currentTimeMillis()
    ): CycleEvaluationOutput = cycleMutex.withLock {
        val syncResult = positionReader.fetchLivePositions(
            apiKey = config.exchangeApiKey,
            apiSecret = config.exchangeApiSecret,
            exchangeType = config.exchangeType,
            nowMillis = nowMillis
        )

        val contextsBySymbol = mutableMapOf<String, PositionMarketContext>()
        if (syncResult.isConnected) {
            val uniqueSymbols = syncResult.positions.map { it.symbol to it.side }.distinctBy { it.first }
            for ((symbol, side) in uniqueSymbols) {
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
            }
        }

        val currentSnapshot = store.getSnapshot()
        val effectiveTakerFeePct = syncResult.feeRateTakerPct ?: config.takerFeeRatePct

        val evaluated = evaluateCycle(
            currentSnapshot = currentSnapshot,
            syncResult = syncResult,
            marketContextsBySymbol = contextsBySymbol,
            knownSignalRefs = knownSignalRefs,
            takerFeeRatePct = effectiveTakerFeePct,
            slippagePct = config.slippagePct,
            fundingRatePer8hPct = config.estimatedFundingCostPct,
            breakEvenTriggerR = config.breakEvenTriggerR,
            trailingSlAtrMultiplier = config.trailingSlAtrMultiplier,
            profitLockTriggerR = config.profitLockTriggerR,
            profitLockFloorPct = config.profitLockFloorPct,
            maxClosedHistoryToKeep = maxClosedHistoryToKeep,
            nowMillis = nowMillis
        )

        store.saveSnapshot(evaluated.updatedSnapshot)

        for (notif in evaluated.newlyEmittedNotifications) {
            TradeGuidanceNotificationManager.postSystemNotification(context, notif)
        }

        if (supabaseRepo != null && !supabaseUserId.isNullOrBlank() && !supabaseAccessToken.isNullOrBlank()) {
            runCatching {
                supabaseRepo.syncToCloud(
                    userId = supabaseUserId,
                    userAccessToken = supabaseAccessToken,
                    positions = evaluated.updatedSnapshot.activePositions +
                        evaluated.updatedSnapshot.closedPositions.take(10),
                    notifications = evaluated.updatedSnapshot.notifications
                )
            }
        }

        evaluated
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
        /**
         * Pure deterministic coordinator cycle usable both at runtime and inside JVM/Robolectric tests.
         */
        fun evaluateCycle(
            currentSnapshot: ProfitGuidancePersistedSnapshot,
            syncResult: ExchangePositionSyncResult,
            marketContextsBySymbol: Map<String, PositionMarketContext>,
            knownSignalRefs: List<Triple<String, ProfitPositionSide, String>> = emptyList(),
            takerFeeRatePct: Double = 0.055,
            slippagePct: Double = 0.03,
            fundingRatePer8hPct: Double = 0.01,
            breakEvenTriggerR: Double = 1.0,
            trailingSlAtrMultiplier: Double = 2.0,
            profitLockTriggerR: Double = 1.5,
            profitLockFloorPct: Double = 50.0,
            maxClosedHistoryToKeep: Int = 40,
            nowMillis: Long = System.currentTimeMillis()
        ): CycleEvaluationOutput {
            val prevActiveByKey = currentSnapshot.activePositions.associateBy { it.positionKey }

            // 1. Exchange disconnected or credentials missing -> DO NOT mark open positions closed!
            if (!syncResult.isConnected) {
                val reason = if (!syncResult.hasCredentials) {
                    "Bybit API credentials not configured."
                } else {
                    syncResult.errorMessage ?: "Exchange feed unavailable."
                }
                val degradedActive = currentSnapshot.activePositions.map { prev ->
                    val updatedDecision = prev.exitDecision.copy(
                        isReliableData = false,
                        staleReason = reason
                    )
                    prev.copy(
                        isExchangeConnected = false,
                        staleReason = reason,
                        exitDecision = updatedDecision
                    )
                }
                return CycleEvaluationOutput(
                    updatedSnapshot = currentSnapshot.copy(
                        activePositions = degradedActive,
                        lastExchangeError = reason
                    ),
                    newlyEmittedNotifications = emptyList()
                )
            }

            // 2. Reconcile verified live exchange positions
            val prevSnapshotsByKey = prevActiveByKey.mapValues { it.value.snapshot }
            val batch = OpenPositionMonitor.reconcile(
                syncResult = syncResult,
                previousPositionsByKey = prevSnapshotsByKey,
                knownSignalRefs = knownSignalRefs
            )

            val allNewlyEmitted = mutableListOf<ProfitGuidanceNotification>()
            val nextActive = mutableListOf<MonitoredPositionState>()

            for (delta in batch.activeDeltas) {
                val pos = delta.snapshot
                val prev = prevActiveByKey[pos.positionKey]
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

                val openedAt = prev?.openedAtMillis ?: pos.createdTimeMillis.takeIf { it > 0L } ?: nowMillis
                val lifecycleId = prev?.lifecycleId ?: UUID.randomUUID().toString()

                // Quantity tracking (additions vs exchange-confirmed reductions)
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
                    exchangeReportedUnrealisedPnlUsd = pos.unrealisedPnlUsd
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
                    breakEvenTriggerR = breakEvenTriggerR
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
                        peakFavorablePrice = peakFavorable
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
                        profitLockFloorPct = profitLockFloorPct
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
                        reversalAssessment = reversalAssessment
                    )
                } else {
                    IntelligentExitDecision(
                        primaryAction = ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE,
                        confidencePct = 0,
                        headline = "No Reliable Market Guidance",
                        explanation = "Live candle/MTF data unavailable (${marketCtx.dataIssueReason ?: "feed stale"}). Showing exchange metrics only.",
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
                    ?: com.example.model.TrailingStopAdvice(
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
                    ?: com.example.model.ReversalExitAssessment(
                        tier = com.example.model.ReversalExitTier.NORMAL_PULLBACK,
                        reversalRiskScore = 0,
                        againstPosition = false,
                        signalsDetected = emptyList(),
                        invalidationPrice = null,
                        summary = "Market data unavailable"
                    ),
                    exitDecision = exitDecision,
                    qtyReducedConfirmedThisCycle = delta.qtyReducedConfirmed > 0.0,
                    isExchangeConnected = true
                )

                val persistedSuggestedSl = trailingAdvice?.newSuggestedSl ?: prev?.lastSuggestedSl

                val historyList = prev?.guidanceHistory.orEmpty().toMutableList()
                val shouldLogHistory = prev == null ||
                    prev.exitDecision.primaryAction != exitDecision.primaryAction ||
                    prev.lifecycleState != lifecycleState ||
                    delta.qtyReducedConfirmed > 0.0 ||
                    delta.qtyAdded > 0.0 ||
                    delta.exchangeSlChanged

                if (shouldLogHistory) {
                    val reason = when {
                        prev == null -> "Position detected on Bybit (${pos.originKind.label})."
                        delta.qtyReducedConfirmed > 0.0 -> "Confirmed partial close: -${String.format(Locale.US, "%.4f", delta.qtyReducedConfirmed)} ${pos.symbol}."
                        delta.qtyAdded > 0.0 -> "Position size increased: +${String.format(Locale.US, "%.4f", delta.qtyAdded)} (new avg entry ${String.format(Locale.US, "%.2f", pos.avgEntryPrice)})."
                        delta.exchangeSlChanged -> "Exchange SL updated to ${pos.exchangeStopLoss?.let { String.format(Locale.US, "%.2f", it) } ?: "None"}."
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
                    staleReason = if (!marketCtx.isDataReliable) marketCtx.dataIssueReason else null
                )

                val (emittedNotifs, nextKeys) = TradeGuidanceNotificationManager.evaluateNotifications(
                    previous = prev,
                    current = provisional,
                    prefs = currentSnapshot.alertPreferences,
                    nowMillis = nowMillis
                )
                allNewlyEmitted += emittedNotifs
                nextActive += provisional.copy(firedNotificationKeys = nextKeys.toList())
            }

            // 3. Handle verified closed positions on exchange
            val newlyClosed = mutableListOf<MonitoredPositionState>()
            for (closedKey in batch.closedPositionKeys) {
                val prev = prevActiveByKey[closedKey] ?: continue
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

                val closedHistory = prev.guidanceHistory.toMutableList()
                closedHistory.add(
                    0,
                    GuidanceHistoryItem(
                        id = UUID.randomUUID().toString(),
                        timestampMillis = nowMillis,
                        lifecycleState = ProfitLifecycleState.POSITION_CLOSED,
                        previousAction = prev.exitDecision.primaryAction,
                        newAction = ProfitExitAction.HOLD,
                        triggerPrice = exchangeClosed?.avgExitPrice ?: prev.snapshot.effectiveMarketPrice,
                        reason = "Position verified closed on exchange."
                    )
                )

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

            val mergedClosed = (newlyClosed + currentSnapshot.closedPositions)
                .distinctBy { it.lifecycleId }
                .take(maxClosedHistoryToKeep)

            val mergedNotifications = (allNewlyEmitted + currentSnapshot.notifications)
                .distinctBy { it.dedupKey }
                .take(100)

            return CycleEvaluationOutput(
                updatedSnapshot = currentSnapshot.copy(
                    activePositions = nextActive,
                    closedPositions = mergedClosed,
                    notifications = mergedNotifications,
                    lastExchangeSyncMillis = nowMillis,
                    lastExchangeError = null
                ),
                newlyEmittedNotifications = allNewlyEmitted
            )
        }

        /**
         * Deterministic freshness-based conflict resolution between local and remote states.
         * Newest exchangeUpdatedTimeMillis wins; ties break by newest lastAnalysisTimestampMillis.
         */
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
