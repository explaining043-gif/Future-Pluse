package com.example.analysis

import com.example.model.PersistedReversalSnapshot
import com.example.model.PersistedReversalStateRecord
import com.example.model.ReversalLoadResult
import com.example.model.ReversalLoadStatus
import com.example.model.Timeframe
import com.example.model.TrendReversalAnalysis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface ReversalStatePersistence {
    suspend fun loadSnapshot(): ReversalLoadResult
    suspend fun saveSnapshot(snapshot: PersistedReversalSnapshot)
}

/**
 * Persists and recovers Step 4 reversal lifecycle state & alert cooldowns across restarts.
 */
class ReversalLifecycleTracker(
    persistence: ReversalStatePersistence? = null,
    private val externalPersistenceScope: CoroutineScope? = null
) {
    @Volatile
    private var persistenceBridge: ReversalStatePersistence? = persistence

    @Volatile
    private var restoredFromPersistence = false

    private val restoreMutex = Mutex()
    private val persistMutex = Mutex()
    private val persistQueueLock = Any()

    private val lazyDefaultScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    private var pendingSnapshot: PersistedReversalSnapshot? = null
    private var lastPersistedRevision: Long = -1L

    private val states = linkedMapOf<String, PersistedReversalStateRecord>()
    private val alertCooldowns = linkedMapOf<String, Long>()
    private var revision: Long = 0L

    fun attachPersistence(persistence: ReversalStatePersistence) {
        if (persistenceBridge != null) return
        synchronized(this) {
            if (persistenceBridge == null) {
                persistenceBridge = persistence
                restoredFromPersistence = false
            }
        }
    }

    suspend fun ensureRestored(nowMillis: Long = System.currentTimeMillis()) {
        val store = persistenceBridge ?: return
        if (restoredFromPersistence) return
        restoreMutex.withLock {
            if (!restoredFromPersistence) {
                val loaded = runCatching { store.loadSnapshot() }.getOrElse {
                    ReversalLoadResult(
                        snapshot = PersistedReversalSnapshot(updatedAtMillis = nowMillis),
                        status = ReversalLoadStatus.RECOVERED_FROM_CORRUPTION
                    )
                }
                restoreSnapshot(loaded.snapshot)
                restoredFromPersistence = true
                if (loaded.status == ReversalLoadStatus.RECOVERED_FROM_CORRUPTION && loaded.droppedInvalidRecords > 0) {
                    enqueuePersist(exportSnapshot(nowMillis))
                }
            }
        }
    }

    suspend fun reloadFromPersistence(nowMillis: Long = System.currentTimeMillis()) {
        restoredFromPersistence = false
        ensureRestored(nowMillis)
    }

    @Synchronized
    fun restoreSnapshot(snapshot: PersistedReversalSnapshot) {
        states.clear()
        alertCooldowns.clear()
        revision = maxOf(revision, snapshot.revision)
        states.putAll(snapshot.states)
        alertCooldowns.putAll(snapshot.alertCooldowns)
    }

    @Synchronized
    fun getState(symbol: String, timeframe: Timeframe): PersistedReversalStateRecord? {
        return states[stateKey(symbol, timeframe)]
    }

    @Synchronized
    fun recordEvaluation(
        analysis: TrendReversalAnalysis,
        tradeId: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): PersistedReversalStateRecord {
        val key = if (!tradeId.isNullOrBlank()) {
            "TRADE_${tradeId.trim()}"
        } else {
            stateKey(analysis.symbol, analysis.timeframe)
        }
        val prev = states[key]
        val rec = PersistedReversalStateRecord(
            key = key,
            symbol = analysis.symbol.trim().uppercase(),
            timeframeCode = analysis.timeframe.code,
            tradeId = tradeId,
            lifecycleStateName = analysis.lifecycleState.name,
            reversalDirectionName = analysis.reversalDirection.name,
            riskLevelName = analysis.riskLevel.name,
            reversalRiskScore = analysis.reversalRiskScore,
            bullishReversalScore = analysis.bullishReversalScore,
            bearishReversalScore = analysis.bearishReversalScore,
            confirmedReversal = analysis.confirmedReversal,
            invalidationTriggered = analysis.invalidationTriggered,
            invalidationReason = analysis.invalidationReason,
            invalidationPrice = analysis.invalidationPrice,
            invalidationCondition = analysis.invalidationCondition,
            evaluatedAtCandleMillis = analysis.evaluatedAtCandleMillis,
            updatedAtMillis = nowMillis,
            lastNotifiedAtMillis = prev?.lastNotifiedAtMillis ?: 0L,
            lastNotifiedStateKey = prev?.lastNotifiedStateKey,
            supportingEvidence = analysis.supportingEvidence.take(8)
        )
        if (prev != rec) {
            states[key] = rec
            persistLocked(nowMillis)
        }
        return rec
    }

    @Synchronized
    fun shouldNotifyAndMark(
        dedupeKey: String,
        candleTimestampMillis: Long,
        cooldownMillis: Long,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val lastAt = alertCooldowns[dedupeKey] ?: 0L
        if (nowMillis - lastAt < cooldownMillis) return false
        val candleKey = "${dedupeKey}_CANDLE"
        if (candleTimestampMillis > 0L && alertCooldowns[candleKey] == candleTimestampMillis) {
            return false
        }
        alertCooldowns[dedupeKey] = nowMillis
        if (candleTimestampMillis > 0L) {
            alertCooldowns[candleKey] = candleTimestampMillis
        }
        persistLocked(nowMillis)
        return true
    }

    @Synchronized
    fun exportSnapshot(nowMillis: Long = System.currentTimeMillis()): PersistedReversalSnapshot {
        return PersistedReversalSnapshot(
            schemaVersion = PersistedReversalSnapshot.CURRENT_SCHEMA_VERSION,
            revision = revision,
            states = states.toMap(),
            alertCooldowns = alertCooldowns.toMap(),
            updatedAtMillis = nowMillis
        )
    }

    suspend fun flushPersistence() {
        val store = persistenceBridge ?: return
        drainPersistQueue(store)
    }

    @Synchronized
    fun clear(persist: Boolean = false) {
        states.clear()
        alertCooldowns.clear()
        if (persist && persistenceBridge != null) {
            persistLocked(System.currentTimeMillis())
        }
    }

    private fun persistLocked(nowMillis: Long) {
        revision++
        if (persistenceBridge == null) return
        enqueuePersist(exportSnapshot(nowMillis))
    }

    private fun enqueuePersist(snapshot: PersistedReversalSnapshot) {
        val store = persistenceBridge ?: return
        synchronized(persistQueueLock) {
            val cur = pendingSnapshot
            if (cur == null || snapshot.revision >= cur.revision) {
                pendingSnapshot = snapshot
            }
        }
        val scope = externalPersistenceScope ?: lazyDefaultScope
        scope.launch { drainPersistQueue(store) }
    }

    private suspend fun drainPersistQueue(store: ReversalStatePersistence) {
        persistMutex.withLock {
            while (true) {
                val next = synchronized(persistQueueLock) {
                    val snap = pendingSnapshot
                    if (snap == null || snap.revision <= lastPersistedRevision) {
                        pendingSnapshot = null
                        null
                    } else {
                        pendingSnapshot = null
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

    companion object {
        fun stateKey(symbol: String, timeframe: Timeframe): String =
            "${symbol.trim().uppercase()}_${timeframe.code}"
    }
}
