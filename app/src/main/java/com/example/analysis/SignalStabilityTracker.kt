package com.example.analysis

import com.example.model.AnalysisMode
import com.example.model.BotConfig
import com.example.model.BreakoutDirection
import com.example.model.CandlePatternType
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracyEvaluation
import com.example.model.HighAccuracySignalState
import com.example.model.MarketStructureState
import com.example.model.NetTradePlan
import com.example.model.PersistedSignalCooldown
import com.example.model.PersistedSignalRecord
import com.example.model.PersistedSignalStabilitySnapshot
import com.example.model.PriceActionSetup
import com.example.model.SignalQuality
import com.example.model.SignalStabilityLoadResult
import com.example.model.SignalStabilityLoadStatus
import com.example.model.SignalStabilityRestoreStatus
import com.example.model.SrReactionType
import com.example.model.Timeframe
import com.example.model.TrendBias
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

interface SignalStabilityPersistence {
    suspend fun loadSnapshot(): SignalStabilityLoadResult
    suspend fun saveSnapshot(snapshot: PersistedSignalStabilitySnapshot)
}

data class TrackedSignalRecord(
    val key: String,
    val evaluation: HighAccuracyEvaluation,
    val createdAtMillis: Long = evaluation.evaluatedAtMillis,
    val lastEvaluatedAtMillis: Long = evaluation.evaluatedAtMillis,
    val signalId: String = evaluation.signalId ?: SignalStabilityTracker.buildDefaultSignalId(
        symbol = evaluation.symbol,
        timeframe = evaluation.entryTimeframe,
        decision = evaluation.decision,
        candleConfirmationTimeMillis = evaluation.candleConfirmationTimeMillis
    ),
    val dedupeId: String = SignalStabilityTracker.buildDedupeId(
        symbol = evaluation.symbol,
        timeframe = evaluation.entryTimeframe,
        decision = evaluation.decision,
        candleConfirmationTimeMillis = evaluation.candleConfirmationTimeMillis
    ),
    val invalidationReason: String? = evaluation.invalidationReason,
    val invalidatedAtMillis: Long? = evaluation.invalidatedAtMillis,
    val hasFullContext: Boolean = evaluation.mtfStatuses.isNotEmpty() || evaluation.gates.isNotEmpty()
)

/**
 * Enforces closed-candle confirmation, per-(symbol, timeframe) isolation,
 * cooldowns, duplicate suppression, contradictory flip protection,
 * signal invalidation/expiration, immutability of confirmed historical signals,
 * and persistent recovery across app restarts.
 */
class SignalStabilityTracker(
    persistence: SignalStabilityPersistence? = null,
    private val externalPersistenceScope: CoroutineScope? = null
) {

    @Volatile
    private var persistenceBridge: SignalStabilityPersistence? = persistence

    @Volatile
    private var restoredFromPersistence = false

    private val restoreMutex = Mutex()
    private val persistMutex = Mutex()
    private val persistQueueLock = Any()

    private val lazyDefaultScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    private var pendingPersistSnapshot: PersistedSignalStabilitySnapshot? = null
    private var lastPersistedRevision: Long = -1L

    private val records = mutableMapOf<String, TrackedSignalRecord>()
    private val lastConfirmedMillisByKey = mutableMapOf<String, Long>()
    private val activeCooldowns = mutableMapOf<String, PersistedSignalCooldown>()
    private val historicalArchive = mutableListOf<HighAccuracyEvaluation>()
    private val processedDedupeIds = LinkedHashSet<String>()
    private var stateRevision: Long = 0L

    fun attachPersistence(
        persistence: SignalStabilityPersistence,
        scope: CoroutineScope? = null
    ) {
        if (persistenceBridge != null) return
        synchronized(this) {
            if (persistenceBridge == null) {
                persistenceBridge = persistence
                restoredFromPersistence = false
            }
        }
    }

    suspend fun reloadFromPersistence(
        nowMillis: Long = System.currentTimeMillis()
    ): SignalStabilityRestoreStatus {
        restoredFromPersistence = false
        return ensureRestored(nowMillis)
    }

    suspend fun ensureRestored(
        nowMillis: Long = System.currentTimeMillis()
    ): SignalStabilityRestoreStatus {
        val store = persistenceBridge ?: return SignalStabilityRestoreStatus(restored = false)
        if (restoredFromPersistence) {
            return SignalStabilityRestoreStatus(restored = true)
        }
        return restoreMutex.withLock {
            if (restoredFromPersistence) {
                SignalStabilityRestoreStatus(restored = true)
            } else {
                val loadResult = runCatching { store.loadSnapshot() }.getOrElse {
                    SignalStabilityLoadResult(
                        snapshot = PersistedSignalStabilitySnapshot(updatedAtMillis = nowMillis),
                        status = SignalStabilityLoadStatus.RECOVERED_FROM_CORRUPTION
                    )
                }
                val status = restoreSnapshot(
                    snapshot = loadResult.snapshot,
                    nowMillis = nowMillis,
                    forceCleanupPersist = loadResult.status == SignalStabilityLoadStatus.MIGRATED ||
                        loadResult.status == SignalStabilityLoadStatus.RECOVERED_FROM_CORRUPTION ||
                        loadResult.droppedInvalidRecords > 0,
                    loadStatus = loadResult.status,
                    droppedInvalidRecords = loadResult.droppedInvalidRecords
                )
                restoredFromPersistence = true
                if (status.needsPersistenceCleanup) {
                    val cleanSnapshot = exportSnapshot()
                    enqueuePersist(cleanSnapshot)
                }
                status
            }
        }
    }

    suspend fun flushPersistence() {
        val store = persistenceBridge ?: return
        drainPersistQueue(store)
    }

    @Synchronized
    fun restoreSnapshot(
        snapshot: PersistedSignalStabilitySnapshot,
        nowMillis: Long = System.currentTimeMillis(),
        forceCleanupPersist: Boolean = false,
        loadStatus: SignalStabilityLoadStatus = SignalStabilityLoadStatus.LOADED,
        droppedInvalidRecords: Int = 0
    ): SignalStabilityRestoreStatus {
        var expiredOnRestore = 0
        var activeConfirmed = 0
        var terminalCount = 0

        records.clear()
        lastConfirmedMillisByKey.clear()
        activeCooldowns.clear()
        historicalArchive.clear()
        processedDedupeIds.clear()

        stateRevision = maxOf(stateRevision, snapshot.revision)

        snapshot.records.forEach { (rawKey, persisted) ->
            val key = "${persisted.symbol}_${persisted.timeframeCode}"
            val restoredRecord = persisted.toTrackedRecordOrNull(nowMillis)
            if (restoredRecord != null) {
                val eval = restoredRecord.evaluation
                val finalRecord = if (eval.signalState == HighAccuracySignalState.CONFIRMED &&
                    nowMillis >= eval.expiresAtMillis
                ) {
                    expiredOnRestore++
                    restoredRecord.copy(
                        evaluation = eval.copy(
                            signalState = HighAccuracySignalState.EXPIRED,
                            evaluatedAtMillis = nowMillis
                        ),
                        lastEvaluatedAtMillis = nowMillis
                    )
                } else {
                    restoredRecord
                }

                records[rawKey.ifBlank { key }] = finalRecord
                if (finalRecord.evaluation.signalState == HighAccuracySignalState.CONFIRMED) {
                    activeConfirmed++
                } else {
                    terminalCount++
                }
                processedDedupeIds += finalRecord.dedupeId
            }
        }

        snapshot.cooldowns.forEach { (_, cooldown) ->
            val key = "${cooldown.symbol}_${cooldown.timeframeCode}"
            val prev = lastConfirmedMillisByKey[key] ?: 0L
            if (cooldown.lastConfirmedAtMillis > prev) {
                lastConfirmedMillisByKey[key] = cooldown.lastConfirmedAtMillis
            }
            if (cooldown.isCooldownActive && nowMillis < cooldown.cooldownExpiresAtMillis) {
                activeCooldowns[key] = cooldown
            }
        }

        // Fallback safety: if a restored record has no cooldown entry, seed from its creation timestamp
        records.forEach { (key, rec) ->
            if (!lastConfirmedMillisByKey.containsKey(key) && rec.createdAtMillis > 0L) {
                lastConfirmedMillisByKey[key] = rec.createdAtMillis
            }
        }

        snapshot.history.forEach { persisted ->
            val rec = persisted.toTrackedRecordOrNull(nowMillis)
            if (rec != null) {
                val activeMatch = records[rec.key]
                val finalEval = if (activeMatch != null && activeMatch.signalId == rec.signalId) {
                    activeMatch.evaluation
                } else if (rec.evaluation.signalState == HighAccuracySignalState.CONFIRMED &&
                    nowMillis >= rec.evaluation.expiresAtMillis
                ) {
                    rec.evaluation.copy(
                        signalState = HighAccuracySignalState.EXPIRED,
                        evaluatedAtMillis = nowMillis
                    )
                } else {
                    rec.evaluation
                }
                historicalArchive += finalEval
                processedDedupeIds += rec.dedupeId
            }
        }

        // Ensure all active/terminal records exist in historicalArchive as well
        records.values.forEach { rec ->
            val idx = historicalArchive.indexOfFirst { it.signalId == rec.signalId }
            if (idx >= 0) {
                historicalArchive[idx] = rec.evaluation
            } else {
                historicalArchive += rec.evaluation
            }
        }

        snapshot.processedDedupeIds.forEach { id ->
            if (id.isNotBlank()) processedDedupeIds += id
        }
        trimDedupeIdsLocked()
        trimHistoryLocked()

        val needsCleanup = forceCleanupPersist || expiredOnRestore > 0
        if (needsCleanup) {
            stateRevision++
        }

        return SignalStabilityRestoreStatus(
            restored = true,
            activeConfirmedCount = activeConfirmed,
            expiredOnRestoreCount = expiredOnRestore,
            terminalHistoryCount = terminalCount,
            restoredCooldownCount = activeCooldowns.size,
            loadStatus = loadStatus,
            droppedInvalidRecords = droppedInvalidRecords,
            needsPersistenceCleanup = needsCleanup
        )
    }

    @Synchronized
    fun reconcile(
        candidate: HighAccuracyEvaluation,
        latestPrice: Double,
        h4Trend: TrendBias?,
        config: BotConfig,
        nowMillis: Long = System.currentTimeMillis(),
        reversalInvalidationReason: String? = null
    ): HighAccuracyEvaluation {
        val key = "${candidate.symbol}_${candidate.entryTimeframe.code}"
        val existing = records[key]
        var stateChanged = false

        // 0. Check if an active cooldown window just ended
        val cooldownMillis = config.signalCooldownMinutes.coerceAtLeast(1) * 60_000L
        val trackedCooldown = activeCooldowns[key]
        val hasPriorConfirm = lastConfirmedMillisByKey.containsKey(key)
        val lastConfirmed = lastConfirmedMillisByKey[key] ?: 0L
        if (trackedCooldown != null &&
            trackedCooldown.isCooldownActive &&
            hasPriorConfirm &&
            (nowMillis - lastConfirmed) >= cooldownMillis
        ) {
            activeCooldowns.remove(key)
            stateChanged = true
        }

        // 1. Update lifecycle of any active CONFIRMED record first
        var activeRecord = existing
        var justInvalidatedByReversal = false
        if (activeRecord != null && activeRecord.evaluation.signalState == HighAccuracySignalState.CONFIRMED) {
            val eval = activeRecord.evaluation
            val plan = eval.netTradePlan
            val slHit = plan != null && (
                (eval.decision == HighAccuracyDecision.CONFIRMED_LONG && latestPrice <= plan.stopLoss) ||
                    (eval.decision == HighAccuracyDecision.CONFIRMED_SHORT && latestPrice >= plan.stopLoss)
                )
            val htfFlipped = h4Trend != null && (
                (eval.decision == HighAccuracyDecision.CONFIRMED_LONG && h4Trend.isBearish) ||
                    (eval.decision == HighAccuracyDecision.CONFIRMED_SHORT && h4Trend.isBullish)
                )
            val reversalTriggered = !reversalInvalidationReason.isNullOrBlank()
            val expired = nowMillis >= eval.expiresAtMillis

            when {
                slHit || htfFlipped || reversalTriggered -> {
                    val reason = when {
                        slHit -> "Active signal hit Stop Loss"
                        htfFlipped -> "Main Trend reversed"
                        else -> reversalInvalidationReason!!
                    }
                    justInvalidatedByReversal = !slHit && !htfFlipped && reversalTriggered
                    val updated = eval.copy(
                        signalState = HighAccuracySignalState.INVALIDATED,
                        rejectionReasons = (eval.rejectionReasons + reason).distinct(),
                        invalidationReason = reason,
                        invalidatedAtMillis = nowMillis,
                        evaluatedAtMillis = nowMillis
                    )
                    activeRecord = activeRecord.copy(
                        evaluation = updated,
                        lastEvaluatedAtMillis = nowMillis,
                        invalidationReason = reason,
                        invalidatedAtMillis = nowMillis
                    )
                    records[key] = activeRecord
                    updateArchiveEntryLocked(activeRecord)
                    stateChanged = true
                }
                expired -> {
                    val updated = eval.copy(
                        signalState = HighAccuracySignalState.EXPIRED,
                        evaluatedAtMillis = nowMillis
                    )
                    activeRecord = activeRecord.copy(
                        evaluation = updated,
                        lastEvaluatedAtMillis = nowMillis
                    )
                    records[key] = activeRecord
                    updateArchiveEntryLocked(activeRecord)
                    stateChanged = true
                }
                else -> {
                    activeRecord = activeRecord.copy(lastEvaluatedAtMillis = nowMillis)
                    records[key] = activeRecord
                }
            }
        }

        if (justInvalidatedByReversal && activeRecord != null) {
            if (stateChanged) persistCurrentStateLocked(nowMillis)
            return activeRecord.evaluation.copy(
                decision = HighAccuracyDecision.NO_TRADE,
                netTradePlan = null
            )
        }

        // 2. If candidate is NO_TRADE, return existing lifecycle info if still CONFIRMED on exact same candle;
        //    otherwise return candidate as PENDING/INVALIDATED/EXPIRED without mutating archived signals.
        if (candidate.decision == HighAccuracyDecision.NO_TRADE) {
            if (activeRecord != null &&
                activeRecord.evaluation.signalState == HighAccuracySignalState.CONFIRMED &&
                activeRecord.evaluation.candleConfirmationTimeMillis == candidate.candleConfirmationTimeMillis
            ) {
                val hydrated = hydrateIfNeededLocked(activeRecord, candidate)
                records[key] = hydrated
                if (stateChanged) persistCurrentStateLocked(nowMillis)
                return hydrated.evaluation
            }
            if (stateChanged) persistCurrentStateLocked(nowMillis)
            val terminalState = when (activeRecord?.evaluation?.signalState) {
                HighAccuracySignalState.INVALIDATED -> HighAccuracySignalState.INVALIDATED
                HighAccuracySignalState.EXPIRED -> HighAccuracySignalState.EXPIRED
                else -> HighAccuracySignalState.PENDING
            }
            return candidate.copy(
                signalState = terminalState,
                signalId = activeRecord?.signalId?.takeIf { terminalState != HighAccuracySignalState.PENDING },
                invalidationReason = activeRecord?.invalidationReason?.takeIf { terminalState == HighAccuracySignalState.INVALIDATED },
                invalidatedAtMillis = activeRecord?.invalidatedAtMillis?.takeIf { terminalState == HighAccuracySignalState.INVALIDATED }
            )
        }

        // 3. Duplicate Signal Prevention: exact same (symbol, timeframe, candleCloseTime) already confirmed
        if (activeRecord != null &&
            activeRecord.evaluation.candleConfirmationTimeMillis == candidate.candleConfirmationTimeMillis &&
            activeRecord.evaluation.signalState == HighAccuracySignalState.CONFIRMED
        ) {
            val hydrated = hydrateIfNeededLocked(activeRecord, candidate)
            records[key] = hydrated
            if (stateChanged) persistCurrentStateLocked(nowMillis)
            return hydrated.evaluation
        }

        // 4. Active same-direction signal still valid -> keep immutable original confirmed signal
        if (activeRecord != null &&
            activeRecord.evaluation.signalState == HighAccuracySignalState.CONFIRMED &&
            activeRecord.evaluation.decision == candidate.decision
        ) {
            val hydrated = hydrateIfNeededLocked(activeRecord, candidate)
            records[key] = hydrated
            if (stateChanged) persistCurrentStateLocked(nowMillis)
            return hydrated.evaluation
        }

        // 5. Contradictory Signal Protection: do not flip direction while prior confirmed signal is still active
        if (activeRecord != null &&
            activeRecord.evaluation.signalState == HighAccuracySignalState.CONFIRMED &&
            activeRecord.evaluation.decision != candidate.decision
        ) {
            if (stateChanged) persistCurrentStateLocked(nowMillis)
            return candidate.copy(
                decision = HighAccuracyDecision.NO_TRADE,
                signalState = HighAccuracySignalState.PENDING,
                netTradePlan = null,
                rejectionReasons = candidate.rejectionReasons +
                    "Blocked by active opposite ${activeRecord.evaluation.decision.label} signal until invalidated/expired"
            )
        }

        // 6. Cooldown check per (symbol, timeframe)
        if (hasPriorConfirm && nowMillis - lastConfirmed < cooldownMillis) {
            if (stateChanged) persistCurrentStateLocked(nowMillis)
            val remainMin = ((cooldownMillis - (nowMillis - lastConfirmed)) / 60_000L).coerceAtLeast(1L)
            return candidate.copy(
                decision = HighAccuracyDecision.NO_TRADE,
                signalState = HighAccuracySignalState.PENDING,
                netTradePlan = null,
                rejectionReasons = candidate.rejectionReasons +
                    "Signal cooldown active (${remainMin}m remaining for ${candidate.symbol} ${candidate.entryTimeframe.label})"
            )
        }

        // 6b. Deduplication check: never re-confirm an already-processed signal on the exact same candle
        val candidateDedupeId = buildDedupeId(
            symbol = candidate.symbol,
            timeframe = candidate.entryTimeframe,
            decision = candidate.decision,
            candleConfirmationTimeMillis = candidate.candleConfirmationTimeMillis
        )
        if (candidateDedupeId in processedDedupeIds) {
            if (stateChanged) persistCurrentStateLocked(nowMillis)
            val priorTerminalState = when (activeRecord?.evaluation?.signalState) {
                HighAccuracySignalState.INVALIDATED -> HighAccuracySignalState.INVALIDATED
                HighAccuracySignalState.EXPIRED -> HighAccuracySignalState.EXPIRED
                else -> HighAccuracySignalState.PENDING
            }
            return candidate.copy(
                decision = HighAccuracyDecision.NO_TRADE,
                signalState = priorTerminalState,
                netTradePlan = null,
                rejectionReasons = candidate.rejectionReasons +
                    "Duplicate signal suppressed for closed candle (${candidate.symbol} ${candidate.entryTimeframe.label})"
            )
        }

        // 7. Confirm and lock new immutable snapshot
        val signalId = candidate.signalId ?: generateUniqueSignalId(
            symbol = candidate.symbol,
            timeframe = candidate.entryTimeframe,
            decision = candidate.decision,
            candleConfirmationTimeMillis = candidate.candleConfirmationTimeMillis
        )
        val confirmed = candidate.copy(
            signalState = HighAccuracySignalState.CONFIRMED,
            signalId = signalId,
            invalidationReason = null,
            invalidatedAtMillis = null
        )
        val newRecord = TrackedSignalRecord(
            key = key,
            evaluation = confirmed,
            createdAtMillis = nowMillis,
            lastEvaluatedAtMillis = nowMillis,
            signalId = signalId,
            dedupeId = candidateDedupeId,
            hasFullContext = confirmed.mtfStatuses.isNotEmpty() || confirmed.gates.isNotEmpty()
        )
        records[key] = newRecord
        lastConfirmedMillisByKey[key] = nowMillis
        activeCooldowns[key] = PersistedSignalCooldown(
            key = key,
            symbol = confirmed.symbol.trim().uppercase(),
            timeframeCode = confirmed.entryTimeframe.code,
            lastSignalId = signalId,
            lastConfirmedAtMillis = nowMillis,
            cooldownExpiresAtMillis = nowMillis + cooldownMillis,
            isCooldownActive = true
        )
        processedDedupeIds += candidateDedupeId
        trimDedupeIdsLocked()
        historicalArchive += confirmed
        trimHistoryLocked()
        persistCurrentStateLocked(nowMillis)
        return confirmed
    }

    @Synchronized
    fun getConfirmedHistory(symbol: String? = null, timeframe: Timeframe? = null): List<HighAccuracyEvaluation> {
        return historicalArchive.filter {
            (symbol == null || it.symbol == symbol) &&
                (timeframe == null || it.entryTimeframe == timeframe)
        }
    }

    @Synchronized
    fun getRecord(symbol: String, timeframe: Timeframe): TrackedSignalRecord? {
        return records["${symbol.trim().uppercase()}_${timeframe.code}"]
    }

    @Synchronized
    fun isCooldownActive(
        symbol: String,
        timeframe: Timeframe,
        config: BotConfig,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val key = "${symbol.trim().uppercase()}_${timeframe.code}"
        val lastConfirmed = lastConfirmedMillisByKey[key] ?: return false
        val cooldownMillis = config.signalCooldownMinutes.coerceAtLeast(1) * 60_000L
        return (nowMillis - lastConfirmed) < cooldownMillis
    }

    @Synchronized
    fun exportSnapshot(nowMillis: Long = System.currentTimeMillis()): PersistedSignalStabilitySnapshot {
        val persistedRecords = linkedMapOf<String, PersistedSignalRecord>()
        records.forEach { (key, rec) ->
            rec.toPersistedRecordOrNull()?.let { persistedRecords[key] = it }
        }
        val persistedHistory = historicalArchive.mapNotNull { eval ->
            val recKey = "${eval.symbol.trim().uppercase()}_${eval.entryTimeframe.code}"
            val matched = records[recKey]?.takeIf { it.signalId == eval.signalId }
            TrackedSignalRecord(
                key = recKey,
                evaluation = eval,
                createdAtMillis = matched?.createdAtMillis ?: eval.evaluatedAtMillis,
                lastEvaluatedAtMillis = matched?.lastEvaluatedAtMillis ?: eval.evaluatedAtMillis,
                signalId = eval.signalId ?: buildDefaultSignalId(
                    eval.symbol,
                    eval.entryTimeframe,
                    eval.decision,
                    eval.candleConfirmationTimeMillis
                ),
                dedupeId = buildDedupeId(
                    eval.symbol,
                    eval.entryTimeframe,
                    eval.decision,
                    eval.candleConfirmationTimeMillis
                ),
                invalidationReason = eval.invalidationReason,
                invalidatedAtMillis = eval.invalidatedAtMillis
            ).toPersistedRecordOrNull()
        }
        val mergedCooldowns = linkedMapOf<String, PersistedSignalCooldown>()
        lastConfirmedMillisByKey.forEach { (key, lastConfirmedAt) ->
            val parts = key.split("_")
            val sym = parts.dropLast(1).joinToString("_")
            val tfCode = parts.lastOrNull().orEmpty()
            val activeCd = activeCooldowns[key]
            mergedCooldowns[key] = activeCd ?: PersistedSignalCooldown(
                key = key,
                symbol = sym,
                timeframeCode = tfCode,
                lastSignalId = records[key]?.signalId.orEmpty(),
                lastConfirmedAtMillis = lastConfirmedAt,
                cooldownExpiresAtMillis = lastConfirmedAt,
                isCooldownActive = false
            )
        }
        return PersistedSignalStabilitySnapshot(
            schemaVersion = PersistedSignalStabilitySnapshot.CURRENT_SCHEMA_VERSION,
            revision = stateRevision,
            records = persistedRecords,
            cooldowns = mergedCooldowns,
            history = persistedHistory,
            processedDedupeIds = processedDedupeIds.toList(),
            updatedAtMillis = nowMillis
        )
    }

    @Synchronized
    fun clear(persist: Boolean = false) {
        records.clear()
        lastConfirmedMillisByKey.clear()
        activeCooldowns.clear()
        historicalArchive.clear()
        processedDedupeIds.clear()
        if (persist && persistenceBridge != null) {
            persistCurrentStateLocked(System.currentTimeMillis())
        }
    }

    private fun hydrateIfNeededLocked(
        activeRecord: TrackedSignalRecord,
        candidate: HighAccuracyEvaluation
    ): TrackedSignalRecord {
        if (activeRecord.hasFullContext) return activeRecord
        val hasCandidateContext = candidate.mtfStatuses.isNotEmpty() || candidate.gates.isNotEmpty()
        if (!hasCandidateContext ||
            candidate.symbol != activeRecord.evaluation.symbol ||
            candidate.entryTimeframe != activeRecord.evaluation.entryTimeframe
        ) {
            return activeRecord
        }
        val hydratedEval = activeRecord.evaluation.copy(
            mtfStatuses = candidate.mtfStatuses,
            priceAction = candidate.priceAction,
            gates = candidate.gates,
            categoryScores = candidate.categoryScores,
            adx14 = candidate.adx14,
            bbWidthPct = candidate.bbWidthPct,
            volumeRatio = candidate.volumeRatio,
            obstacleAssessment = candidate.obstacleAssessment,
            institutionalAnalysis = candidate.institutionalAnalysis,
            elliottWave = candidate.elliottWave ?: activeRecord.evaluation.elliottWave
        )
        return activeRecord.copy(evaluation = hydratedEval, hasFullContext = true)
    }

    private fun updateArchiveEntryLocked(updatedRecord: TrackedSignalRecord) {
        val idx = historicalArchive.indexOfLast {
            (updatedRecord.signalId.isNotBlank() && it.signalId == updatedRecord.signalId) ||
                (it.symbol == updatedRecord.evaluation.symbol &&
                    it.entryTimeframe == updatedRecord.evaluation.entryTimeframe &&
                    it.candleConfirmationTimeMillis == updatedRecord.evaluation.candleConfirmationTimeMillis)
        }
        if (idx >= 0) {
            historicalArchive[idx] = updatedRecord.evaluation
        } else {
            historicalArchive += updatedRecord.evaluation
        }
    }

    private fun trimDedupeIdsLocked() {
        while (processedDedupeIds.size > MAX_DEDUPE_IDS) {
            val first = processedDedupeIds.firstOrNull() ?: break
            processedDedupeIds.remove(first)
        }
    }

    private fun trimHistoryLocked() {
        while (historicalArchive.size > MAX_HISTORY_RECORDS) {
            historicalArchive.removeAt(0)
        }
    }

    private fun persistCurrentStateLocked(nowMillis: Long) {
        stateRevision++
        if (persistenceBridge == null) return
        val snapshot = exportSnapshot(nowMillis)
        enqueuePersist(snapshot)
    }

    private fun enqueuePersist(snapshot: PersistedSignalStabilitySnapshot) {
        val store = persistenceBridge ?: return
        synchronized(persistQueueLock) {
            val currentPending = pendingPersistSnapshot
            if (currentPending == null || snapshot.revision >= currentPending.revision) {
                pendingPersistSnapshot = snapshot
            }
        }
        val targetScope = externalPersistenceScope ?: lazyDefaultScope
        targetScope.launch {
            drainPersistQueue(store)
        }
    }

    private suspend fun drainPersistQueue(store: SignalStabilityPersistence) {
        persistMutex.withLock {
            while (true) {
                val next = synchronized(persistQueueLock) {
                    val snap = pendingPersistSnapshot
                    if (snap == null || snap.revision <= lastPersistedRevision) {
                        pendingPersistSnapshot = null
                        null
                    } else {
                        pendingPersistSnapshot = null
                        snap
                    }
                } ?: break

                runCatching {
                    store.saveSnapshot(next)
                    lastPersistedRevision = next.revision
                }
            }
        }
    }

    private fun TrackedSignalRecord.toPersistedRecordOrNull(): PersistedSignalRecord? {
        val eval = evaluation
        if (eval.decision != HighAccuracyDecision.CONFIRMED_LONG &&
            eval.decision != HighAccuracyDecision.CONFIRMED_SHORT
        ) {
            return null
        }
        val plan = eval.netTradePlan ?: return null
        if (eval.signalState != HighAccuracySignalState.CONFIRMED &&
            eval.signalState != HighAccuracySignalState.INVALIDATED &&
            eval.signalState != HighAccuracySignalState.EXPIRED
        ) {
            return null
        }
        return PersistedSignalRecord(
            signalId = signalId,
            dedupeId = dedupeId,
            symbol = eval.symbol.trim().uppercase(),
            timeframeCode = eval.entryTimeframe.code,
            directionName = eval.decision.name,
            signalStateName = eval.signalState.name,
            createdAtMillis = createdAtMillis,
            candleConfirmationTimeMillis = eval.candleConfirmationTimeMillis,
            expiresAtMillis = eval.expiresAtMillis,
            lastEvaluatedAtMillis = lastEvaluatedAtMillis,
            entryPrice = plan.entryPrice,
            stopLoss = plan.stopLoss,
            takeProfit1 = plan.takeProfit1,
            takeProfit2 = plan.takeProfit2,
            takeProfit3 = plan.takeProfit3,
            confluenceScore = eval.confluenceScore,
            scoreThreshold = eval.scoreThreshold,
            signalQualityName = eval.signalQuality.name,
            positionSizeUnits = plan.positionSizeUnits,
            notionalUsd = plan.notionalUsd,
            requiredMarginUsd = plan.requiredMarginUsd,
            estLiquidationPrice = plan.estLiquidationPrice,
            estLiquidationDistancePct = plan.estLiquidationDistancePct,
            grossRiskRewardTp1 = plan.grossRiskRewardTp1,
            grossRiskRewardTp2 = plan.grossRiskRewardTp2,
            netRiskRewardTp1 = plan.netRiskRewardTp1,
            netRiskRewardTp2 = plan.netRiskRewardTp2,
            roundTripFeeAndSlippagePct = plan.roundTripFeeAndSlippagePct,
            estimatedFundingCostPct = plan.estimatedFundingCostPct,
            netRiskDollar = plan.netRiskDollar,
            calibratedWinProbabilityPct = eval.calibratedWinProbabilityPct,
            calibrationSampleCount = eval.calibrationSampleCount,
            calibrationSampleNote = eval.calibrationSampleNote,
            invalidationReason = invalidationReason,
            invalidatedAtMillis = invalidatedAtMillis,
            modeName = eval.mode.name
        )
    }

    private fun PersistedSignalRecord.toTrackedRecordOrNull(nowMillis: Long): TrackedSignalRecord? {
        val tf = Timeframe.entries.firstOrNull { it.code == timeframeCode } ?: return null
        val decision = HighAccuracyDecision.entries.firstOrNull { it.name == directionName }
            ?.takeIf { it == HighAccuracyDecision.CONFIRMED_LONG || it == HighAccuracyDecision.CONFIRMED_SHORT }
            ?: return null
        val state = HighAccuracySignalState.entries.firstOrNull { it.name == signalStateName }
            ?.takeIf {
                it == HighAccuracySignalState.CONFIRMED ||
                    it == HighAccuracySignalState.INVALIDATED ||
                    it == HighAccuracySignalState.EXPIRED
            } ?: return null

        val quality = SignalQuality.entries.firstOrNull { it.name == signalQualityName } ?: SignalQuality.HIGH
        val mode = AnalysisMode.entries.firstOrNull { it.name == modeName } ?: AnalysisMode.HIGH_ACCURACY

        val plan = NetTradePlan(
            direction = decision,
            entryPrice = entryPrice,
            stopLoss = stopLoss,
            takeProfit1 = takeProfit1,
            takeProfit2 = takeProfit2,
            takeProfit3 = takeProfit3,
            positionSizeUnits = positionSizeUnits,
            notionalUsd = notionalUsd,
            requiredMarginUsd = requiredMarginUsd,
            estLiquidationPrice = estLiquidationPrice,
            estLiquidationDistancePct = estLiquidationDistancePct,
            grossRiskRewardTp1 = grossRiskRewardTp1,
            grossRiskRewardTp2 = grossRiskRewardTp2,
            netRiskRewardTp1 = netRiskRewardTp1,
            netRiskRewardTp2 = netRiskRewardTp2,
            roundTripFeeAndSlippagePct = roundTripFeeAndSlippagePct,
            estimatedFundingCostPct = estimatedFundingCostPct,
            netRiskDollar = netRiskDollar
        )

        val emptyPa = PriceActionSetup(
            confirmedBreakout = BreakoutDirection.NONE,
            breakoutRetest = BreakoutDirection.NONE,
            structure = MarketStructureState.RANGING,
            candlePattern = CandlePatternType.NONE,
            srReaction = SrReactionType.NONE,
            swingHighs = emptyList(),
            swingLows = emptyList(),
            details = emptyList()
        )

        val eval = HighAccuracyEvaluation(
            symbol = symbol.trim().uppercase(),
            entryTimeframe = tf,
            mode = mode,
            decision = decision,
            signalState = state,
            confluenceScore = confluenceScore,
            scoreThreshold = scoreThreshold,
            signalQuality = quality,
            calibratedWinProbabilityPct = calibratedWinProbabilityPct,
            calibrationSampleNote = calibrationSampleNote.ifBlank { "Restored from persistent state" },
            categoryScores = emptyList(),
            mtfStatuses = emptyMap(),
            priceAction = emptyPa,
            gates = emptyList(),
            rejectionReasons = if (state == HighAccuracySignalState.INVALIDATED && !invalidationReason.isNullOrBlank()) {
                listOf(invalidationReason)
            } else {
                emptyList()
            },
            netTradePlan = plan,
            candleConfirmationTimeMillis = candleConfirmationTimeMillis,
            expiresAtMillis = expiresAtMillis,
            adx14 = 0.0,
            bbWidthPct = 0.0,
            volumeRatio = 1.0,
            evaluatedAtMillis = lastEvaluatedAtMillis.coerceAtLeast(createdAtMillis),
            calibrationSampleCount = calibrationSampleCount,
            spotFallbackBlocked = false,
            signalId = signalId,
            invalidationReason = invalidationReason,
            invalidatedAtMillis = invalidatedAtMillis
        )

        val key = "${eval.symbol}_${tf.code}"
        return TrackedSignalRecord(
            key = key,
            evaluation = eval,
            createdAtMillis = createdAtMillis,
            lastEvaluatedAtMillis = lastEvaluatedAtMillis.coerceAtLeast(createdAtMillis).coerceAtMost(nowMillis.coerceAtLeast(createdAtMillis)),
            signalId = signalId,
            dedupeId = dedupeId,
            invalidationReason = invalidationReason,
            invalidatedAtMillis = invalidatedAtMillis,
            hasFullContext = false
        )
    }

    companion object {
        private const val MAX_HISTORY_RECORDS = 100
        private const val MAX_DEDUPE_IDS = 200

        fun buildDedupeId(
            symbol: String,
            timeframe: Timeframe,
            decision: HighAccuracyDecision,
            candleConfirmationTimeMillis: Long
        ): String = "${symbol.trim().uppercase()}_${timeframe.code}_${decision.name}_$candleConfirmationTimeMillis"

        fun buildDefaultSignalId(
            symbol: String,
            timeframe: Timeframe,
            decision: HighAccuracyDecision,
            candleConfirmationTimeMillis: Long
        ): String = "SIG_${symbol.trim().uppercase()}_${timeframe.code}_${decision.name}_$candleConfirmationTimeMillis"

        fun generateUniqueSignalId(
            symbol: String,
            timeframe: Timeframe,
            decision: HighAccuracyDecision,
            candleConfirmationTimeMillis: Long
        ): String {
            val shortUuid = UUID.randomUUID().toString().take(8)
            return "SIG_${symbol.trim().uppercase()}_${timeframe.code}_${decision.name}_${candleConfirmationTimeMillis}_$shortUuid"
        }
    }
}
