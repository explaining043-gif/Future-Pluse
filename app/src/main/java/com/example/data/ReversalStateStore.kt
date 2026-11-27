package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.analysis.ReversalStatePersistence
import com.example.model.PersistedReversalSnapshot
import com.example.model.PersistedReversalStateRecord
import com.example.model.ReversalDirection
import com.example.model.ReversalLifecycleState
import com.example.model.ReversalLoadResult
import com.example.model.ReversalLoadStatus
import com.example.model.ReversalRiskLevel
import com.example.model.Timeframe
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first

private val Context.reversalStateDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "futures_reversal_states",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

class ReversalStateStore(
    private val dataStore: DataStore<Preferences>,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) : ReversalStatePersistence {

    constructor(context: Context) : this(context.applicationContext.reversalStateDataStore)

    private object Keys {
        val SCHEMA_VERSION = intPreferencesKey("reversal_schema_version")
        val SNAPSHOT_JSON = stringPreferencesKey("reversal_snapshot_json")
    }

    override suspend fun loadSnapshot(): ReversalLoadResult {
        val prefs = runCatching { dataStore.data.first() }.getOrElse {
            return ReversalLoadResult(
                snapshot = PersistedReversalSnapshot(updatedAtMillis = clockMillis()),
                status = ReversalLoadStatus.RECOVERED_FROM_CORRUPTION
            )
        }
        return deserialize(prefs[Keys.SNAPSHOT_JSON], clockMillis())
    }

    override suspend fun saveSnapshot(snapshot: PersistedReversalSnapshot) {
        val (clean, _) = sanitizeSnapshot(snapshot)
        val json = snapshotAdapter.toJson(clean)
        dataStore.edit { prefs ->
            prefs[Keys.SCHEMA_VERSION] = PersistedReversalSnapshot.CURRENT_SCHEMA_VERSION
            prefs[Keys.SNAPSHOT_JSON] = json
        }
    }

    suspend fun clear() {
        dataStore.edit { prefs ->
            prefs[Keys.SCHEMA_VERSION] = PersistedReversalSnapshot.CURRENT_SCHEMA_VERSION
            prefs[Keys.SNAPSHOT_JSON] = snapshotAdapter.toJson(PersistedReversalSnapshot())
        }
    }

    companion object {
        private const val MAX_RECORDS = 80
        private const val MAX_COOLDOWNS = 120

        private val moshi: Moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()

        private val snapshotAdapter = moshi.adapter(PersistedReversalSnapshot::class.java)

        fun serializeSnapshot(snapshot: PersistedReversalSnapshot): String =
            snapshotAdapter.toJson(snapshot)

        fun deserialize(
            rawJson: String?,
            nowMillis: Long = System.currentTimeMillis()
        ): ReversalLoadResult {
            if (rawJson.isNullOrBlank()) {
                return ReversalLoadResult(
                    snapshot = PersistedReversalSnapshot(updatedAtMillis = nowMillis),
                    status = ReversalLoadStatus.EMPTY
                )
            }
            val parsed = runCatching { snapshotAdapter.fromJson(rawJson.trim()) }.getOrNull()
                ?: return ReversalLoadResult(
                    snapshot = PersistedReversalSnapshot(updatedAtMillis = nowMillis),
                    status = ReversalLoadStatus.RECOVERED_FROM_CORRUPTION
                )
            val (clean, dropped) = sanitizeSnapshot(
                parsed.copy(schemaVersion = PersistedReversalSnapshot.CURRENT_SCHEMA_VERSION)
            )
            return ReversalLoadResult(
                snapshot = clean,
                status = if (dropped > 0) ReversalLoadStatus.RECOVERED_FROM_CORRUPTION else ReversalLoadStatus.LOADED,
                droppedInvalidRecords = dropped
            )
        }

        fun sanitizeSnapshot(
            snapshot: PersistedReversalSnapshot
        ): Pair<PersistedReversalSnapshot, Int> {
            var dropped = 0
            val validRecords = mutableListOf<PersistedReversalStateRecord>()

            snapshot.states.values.forEach { raw ->
                val clean = validateRecord(raw)
                if (clean != null) {
                    validRecords += clean
                } else {
                    dropped++
                }
            }

            val boundedRecords = validRecords
                .sortedByDescending { it.updatedAtMillis }
                .take(MAX_RECORDS)
                .associateBy { it.key }

            val cleanCooldowns = snapshot.alertCooldowns.entries
                .filter { (k, v) -> k.isNotBlank() && v > 0L }
                .sortedByDescending { it.value }
                .take(MAX_COOLDOWNS)
                .associate { it.key.trim() to it.value }

            return PersistedReversalSnapshot(
                schemaVersion = PersistedReversalSnapshot.CURRENT_SCHEMA_VERSION,
                revision = snapshot.revision.coerceAtLeast(0L),
                states = boundedRecords,
                alertCooldowns = cleanCooldowns,
                updatedAtMillis = snapshot.updatedAtMillis.coerceAtLeast(0L)
            ) to dropped
        }

        private fun validateRecord(raw: PersistedReversalStateRecord): PersistedReversalStateRecord? {
            val symbol = raw.symbol.trim().uppercase()
            if (symbol.isBlank()) return null
            val tf = Timeframe.entries.firstOrNull { it.code == raw.timeframeCode.trim() } ?: return null
            val lifecycle = ReversalLifecycleState.entries.firstOrNull { it.name == raw.lifecycleStateName }
                ?: return null
            val direction = ReversalDirection.entries.firstOrNull { it.name == raw.reversalDirectionName }
                ?: ReversalDirection.NONE
            val riskLevel = ReversalRiskLevel.entries.firstOrNull { it.name == raw.riskLevelName }
                ?: ReversalRiskLevel.fromScore(raw.reversalRiskScore)
            val key = raw.key.trim().ifBlank { "${symbol}_${tf.code}" }

            return raw.copy(
                key = key,
                symbol = symbol,
                timeframeCode = tf.code,
                lifecycleStateName = lifecycle.name,
                reversalDirectionName = direction.name,
                riskLevelName = riskLevel.name,
                reversalRiskScore = raw.reversalRiskScore.coerceIn(0, 100),
                bullishReversalScore = raw.bullishReversalScore.coerceIn(0, 100),
                bearishReversalScore = raw.bearishReversalScore.coerceIn(0, 100),
                invalidationPrice = raw.invalidationPrice?.takeIf { it.isFinite() && it > 0.0 },
                supportingEvidence = raw.supportingEvidence.take(8)
            )
        }
    }
}
