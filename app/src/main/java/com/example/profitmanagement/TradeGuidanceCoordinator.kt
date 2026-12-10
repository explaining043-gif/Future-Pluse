package com.example.profitmanagement

import android.content.Context
import com.example.data.FuturesRepository
import com.example.data.ProfitGuidanceStore
import com.example.model.AdaptiveTp1Assessment
import com.example.model.AdaptiveTp1Decision
import com.example.model.AdaptiveRunnerAssessment
import com.example.model.BotConfig
import com.example.model.ChartAnalysis
import com.example.model.ConfirmationActionType
import com.example.model.ProfitConfirmationStatus
import com.example.model.ExchangePositionSnapshot
import com.example.model.ExchangePositionSyncResult
import com.example.model.ExecutionAuditRecord
import com.example.model.GuidanceHistoryItem
import com.example.model.InstrumentTradingRules
import com.example.model.IntelligentExitDecision
import com.example.model.MonitoredPositionState
import com.example.model.PendingConfirmationRecommendation
import com.example.model.PositionMarketContext
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidanceNotification
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitLifecycleState
import com.example.model.ProfitPositionSide
import com.example.model.ReversalExitTier
import com.example.model.Timeframe
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Component L: TradeGuidanceCoordinator
 * Unified Decision Coordinator & Confirmation-Gated Execution Orchestrator:
 * - Syncs live Bybit positions (one-way & hedge, manual & auto)
 * - Fetches & caches 15m/1h/4h/1D ChartAnalysis & InstrumentTradingRules
 * - Evaluates Adaptive TP1, Adaptive Profit Runner, 3-tier Fee-Aware Break-Even,
 *   Adaptive Monotonic Trailing Protection, and Early Reversal exits
 * - Enforces EXPLICIT USER CONFIRMATION for every order / SL modification
 */
class TradeGuidanceCoordinator(
    private val positionReader: ExchangePositionReader = BybitReadOnlyPositionClient(),
    private val profitExecutor: BybitProfitExecutor = BybitProfitExecutionService(),
    private val marketRefreshMinIntervalMillis: Long = 20_000L,
    private val maxClosedHistoryToKeep: Int = 40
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
        val rulesBySymbol = mutableMapOf<String, InstrumentTradingRules>()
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
     * Explicit User Confirmation Handler:
     * Executes ONLY the exact pending confirmation after live exchange revalidation.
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

        val outcome = profitExecutor.executeConfirmedAction(
            apiKey = config.exchangeApiKey,
            apiSecret = config.exchangeApiSecret,
            exchangeType = config.exchangeType,
            confirmation = target,
            takerFeeRatePct = config.takerFeeRatePct,
            nowMillis = nowMillis
        )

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
     * Cancels pending confirmation cleanly without sending any order or SL update to Bybit.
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
            instrumentRulesBySymbol: Map<String, InstrumentTradingRules> = emptyMap(),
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

                // TP1 completion state: once verified by confirmation OR confirmed significant exchange reduction, stays locked!
                val externalTp1Completed = prev != null &&
                    delta.qtyReducedConfirmed > 0.0 &&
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
                    exchangeReportedUnrealisedPnlUsd = pos.unrealisedPnlUsd
                )
                val highestRoiPct = maxOf(prev?.highestObservedRoiPct ?: Double.NEGATIVE_INFINITY, metrics.netRoePct)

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
                        highestObservedRoiPct = highestRoiPct,
                        trendHealth = trendHealth,
                        reversalAssessment = reversalAssessment,
                        structuralProtection = structuralProtection,
                        trailingStopAdvice = trailingAdvice,
                        instrumentRules = rules
                    )
                } else prev?.adaptiveRunnerAssessment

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
                        adaptiveRunnerAssessment = adaptiveRunner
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
                        tier = ReversalExitTier.NORMAL_PULLBACK,
                        reversalRiskScore = 0,
                        againstPosition = false,
                        signalsDetected = emptyList(),
                        invalidationPrice = null,
                        summary = "Market data unavailable"
                    ),
                    exitDecision = exitDecision,
                    qtyReducedConfirmedThisCycle = delta.qtyReducedConfirmed > 0.0,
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
                    staleReason = if (!marketCtx.isDataReliable) marketCtx.dataIssueReason else null,
                    tp1Completed = tp1Completed,
                    tp1CompletedAtMillis = tp1CompletedAt,
                    tp1ExecutedQty = tp1ExecutedQty,
                    adaptiveTp1Assessment = adaptiveTp1,
                    adaptiveRunnerAssessment = adaptiveRunner,
                    highestObservedRoiPct = if (highestRoiPct.isFinite()) highestRoiPct else 0.0,
                    peakPriceSinceTp1 = peakSinceTp1,
                    instrumentRules = rules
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

            // 4. Reconcile & generate User Confirmation Center recommendations (conflict-free, deduplicated, revalidated)
            val (nextConfirmations, confirmationNotifs) = reconcileConfirmations(
                existingConfirmations = currentSnapshot.pendingConfirmations,
                activePositions = nextActive,
                marketContextsBySymbol = marketContextsBySymbol,
                prefs = currentSnapshot.alertPreferences,
                nowMillis = nowMillis
            )
            allNewlyEmitted += confirmationNotifs

            // Reflect AWAITING_CONFIRMATION lifecycle states cleanly without overriding closed/data-unavailable/SL-approaching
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
                    lastExchangeSyncMillis = nowMillis,
                    lastExchangeError = null,
                    pendingConfirmations = nextConfirmations.take(60)
                ),
                newlyEmittedNotifications = allNewlyEmitted
            )
        }

        private fun reconcileConfirmations(
            existingConfirmations: List<PendingConfirmationRecommendation>,
            activePositions: List<MonitoredPositionState>,
            marketContextsBySymbol: Map<String, PositionMarketContext>,
            prefs: com.example.model.ProfitGuidanceAlertPreferences,
            nowMillis: Long
        ): Pair<List<PendingConfirmationRecommendation>, List<ProfitGuidanceNotification>> {
            val activeByKey = activePositions.associateBy { it.positionKey }
            val updatedList = mutableListOf<PendingConfirmationRecommendation>()
            val newNotifs = mutableListOf<ProfitGuidanceNotification>()

            // Step A: Revalidate existing confirmations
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
                        resolutionNote = "Position closed on Bybit before confirmation."
                    )
                    continue
                }

                val isShort = live.side.isShort
                val livePrice = live.snapshot.effectiveMarketPrice
                val shouldInvalidateReason: String? = when (conf.actionType) {
                    ConfirmationActionType.TP1_PARTIAL_CLOSE -> when {
                        live.tp1Completed -> "TP1 already completed on exchange."
                        live.exitDecision.primaryAction == ProfitExitAction.EXIT_RECOMMENDED ->
                            "Superseded by full exit recommendation."
                        live.metrics.estimatedNetUnrealizedPnlUsd <= 0.0 ->
                            "Position returned below net profit before TP1 confirmation."
                        else -> null
                    }
                    ConfirmationActionType.RUNNER_PARTIAL_CLOSE -> when {
                        live.exitDecision.primaryAction == ProfitExitAction.EXIT_RECOMMENDED ->
                            "Superseded by full exit recommendation."
                        live.metrics.estimatedNetUnrealizedPnlUsd <= 0.0 ->
                            "Runner returned below net profit before partial close confirmation."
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
                                "Exchange SL already meets or exceeds proposed level."
                            else -> null
                        }
                    }
                    ConfirmationActionType.FULL_POSITION_EXIT -> {
                        if ((live.trendHealth?.trendStrengthScore ?: 0) >= 75 &&
                            (live.reversalAssessment?.reversalRiskScore ?: 100) < 30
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

            // Step B: Create new priority-ordered confirmation only when none is PENDING for that position
            for (pos in activePositions) {
                if (!pos.exitDecision.isReliableData || !pos.isExchangeConnected) continue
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
                if (type == ConfirmationActionType.TP1_PARTIAL_CLOSE || type == ConfirmationActionType.FULL_POSITION_EXIT) {
                    val priceMove = abs(refPrice - rej.triggerPriceAtCreation)
                    if (priceMove >= atr * 0.65) return false
                }
                return true
            }

            // Priority 1: Full Exit Recommendation
            val wantsFullExit = pos.exitDecision.primaryAction == ProfitExitAction.EXIT_RECOMMENDED ||
                pos.adaptiveRunnerAssessment?.runnerState == com.example.model.AdaptiveRunnerState.CONFIRMED_STRUCTURAL_REVERSAL ||
                pos.adaptiveRunnerAssessment?.runnerState == com.example.model.AdaptiveRunnerState.TRADE_THESIS_INVALIDATED ||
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
                    title = "Confirm Full Exit: ${pos.symbol} ${pos.side.label}",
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

            // Priority 2: Adaptive TP1 Partial Close (strictly gated by !tp1Completed & minOrderQty)
            val tp1 = pos.adaptiveTp1Assessment
            if (!pos.tp1Completed &&
                tp1 != null &&
                tp1.decision == AdaptiveTp1Decision.TAKE_PARTIAL_TP1 &&
                tp1.adjustedCloseQty >= rules.minOrderQty &&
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
                    expiresAtMillis = nowMillis + CONFIRMATION_TTL_TP_EXIT_MS
                )
            }

            // Priority 3: Adaptive Runner Partial Close (on weakening / early reversal)
            val runner = pos.adaptiveRunnerAssessment
            val runnerPct = runner?.recommendedPartialClosePct
            if (pos.tp1Completed && runner?.isActive == true && runnerPct != null &&
                !wasRecentlyRejected(ConfirmationActionType.RUNNER_PARTIAL_CLOSE)
            ) {
                val validated = ExchangePrecisionHelper.validatePartialOrderQty(pos.snapshot.size, runnerPct, rules)
                if (!validated.tooSmallForPartialClose && validated.adjustedQty >= rules.minOrderQty) {
                    val ratio = (validated.adjustedQty / pos.snapshot.size.coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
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
                        actionType = ConfirmationActionType.RUNNER_PARTIAL_CLOSE,
                        status = ProfitConfirmationStatus.PENDING,
                        title = "Confirm Runner Scale-Out (${runnerPct.toInt()}%)",
                        reason = runner.rationale,
                        proposedClosePct = runnerPct,
                        proposedOrderQty = validated.adjustedQty,
                        remainingQtyAfterAction = validated.remainingQty,
                        currentExchangeStopLoss = pos.snapshot.exchangeStopLoss,
                        triggerPriceAtCreation = refPrice,
                        estimatedGrossPnlUsd = sliceGross,
                        estimatedFeesAndFundingUsd = sliceFees,
                        estimatedNetPnlUsd = sliceGross - sliceFees,
                        expectedNetRr = pos.metrics.currentRMultiple,
                        idempotencyKey = linkId,
                        createdAtMillis = nowMillis,
                        expiresAtMillis = nowMillis + CONFIRMATION_TTL_TP_EXIT_MS
                    )
                }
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
                pos.metrics.currentRMultiple >= 1.2 &&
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
                resolutionNote = "Rejected by user; exchange position unchanged."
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
                            val closedHist = listOf(
                                GuidanceHistoryItem(
                                    id = UUID.randomUUID().toString(),
                                    timestampMillis = nowMillis,
                                    lifecycleState = ProfitLifecycleState.POSITION_CLOSED,
                                    previousAction = pos.exitDecision.primaryAction,
                                    newAction = ProfitExitAction.HOLD,
                                    triggerPrice = audit.avgFillPrice ?: pos.snapshot.effectiveMarketPrice,
                                    reason = "Confirmed full exit verified on Bybit (Order ${audit.exchangeOrderId ?: "N/A"})."
                                )
                            ) + pos.guidanceHistory
                            newlyClosed += pos.copy(
                                lifecycleState = ProfitLifecycleState.POSITION_CLOSED,
                                snapshot = pos.snapshot.copy(size = 0.0, updatedTimeMillis = nowMillis),
                                accumulatedRealizedPnlUsd = realizedTotal,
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
                        val updatedSnap = outcome.verifiedPositionAfter ?: pos.snapshot.copy(
                            size = (pos.snapshot.size - filled).coerceAtLeast(0.0),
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
                                reason = "User-confirmed ${conf.actionType.label} verified (${filled} ${pos.symbol})."
                            )
                        ) + pos.guidanceHistory

                        val newTp1Done = pos.tp1Completed || isTp1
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
                        val updatedPos = pos.copy(
                            lifecycleState = nextState,
                            snapshot = updatedSnap,
                            previousObservedQuantity = updatedSnap.size,
                            executedPartialQtyTotal = pos.executedPartialQtyTotal + filled,
                            accumulatedRealizedPnlUsd = realizedTotal,
                            metrics = updatedMetrics,
                            tp1Completed = newTp1Done,
                            tp1CompletedAtMillis = pos.tp1CompletedAtMillis ?: if (isTp1) nowMillis else null,
                            tp1ExecutedQty = pos.tp1ExecutedQty + if (isTp1) filled else 0.0,
                            peakPriceSinceTp1 = pos.peakPriceSinceTp1 ?: if (newTp1Done) updatedSnap.effectiveMarketPrice else null,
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
                                reason = "User-confirmed Stop Loss updated on Bybit to $verifiedSl."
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
                closedPositions = (newlyClosed + snapshot.closedPositions).distinctBy { it.lifecycleId }.take(40),
                pendingConfirmations = nextConfs,
                executionAudits = nextAudits,
                notifications = nextNotifs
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
