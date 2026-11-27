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
import com.example.analysis.SignalStabilityPersistence
import com.example.model.AnalysisMode
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracySignalState
import com.example.model.PersistedSignalCooldown
import com.example.model.PersistedSignalRecord
import com.example.model.PersistedSignalStabilitySnapshot
import com.example.model.SignalQuality
import com.example.model.SignalStabilityLoadResult
import com.example.model.SignalStabilityLoadStatus
import com.example.model.Timeframe
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first
import org.json.JSONObject

private val Context.signalStabilityDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "futures_signal_stability",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

class SignalStabilityStore(
    private val dataStore: DataStore<Preferences>,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) : SignalStabilityPersistence {

    constructor(context: Context) : this(context.applicationContext.signalStabilityDataStore)

    private object Keys {
        val SCHEMA_VERSION = intPreferencesKey("signal_stability_schema_version")
        val SNAPSHOT_JSON = stringPreferencesKey("signal_stability_snapshot_json")
    }

    override suspend fun loadSnapshot(): SignalStabilityLoadResult {
        val prefs = runCatching { dataStore.data.first() }.getOrElse {
            return SignalStabilityLoadResult(
                snapshot = PersistedSignalStabilitySnapshot(),
                status = SignalStabilityLoadStatus.RECOVERED_FROM_CORRUPTION
            )
        }
        val rawJson = prefs[Keys.SNAPSHOT_JSON]
        val storedSchemaVersion = prefs[Keys.SCHEMA_VERSION]
        return deserializeAndMigrate(
            rawJson = rawJson,
            storedSchemaVersion = storedSchemaVersion,
            nowMillis = clockMillis()
        )
    }

    override suspend fun saveSnapshot(snapshot: PersistedSignalStabilitySnapshot) {
        val sanitized = sanitizeSnapshot(snapshot).first
        val json = snapshotAdapter.toJson(sanitized)
        dataStore.edit { prefs ->
            prefs[Keys.SCHEMA_VERSION] = PersistedSignalStabilitySnapshot.CURRENT_SCHEMA_VERSION
            prefs[Keys.SNAPSHOT_JSON] = json
        }
    }

    suspend fun clear() {
        dataStore.edit { prefs ->
            prefs[Keys.SCHEMA_VERSION] = PersistedSignalStabilitySnapshot.CURRENT_SCHEMA_VERSION
            prefs[Keys.SNAPSHOT_JSON] = snapshotAdapter.toJson(PersistedSignalStabilitySnapshot())
        }
    }

    companion object {
        private const val MAX_HISTORY_RECORDS = 100
        private const val MAX_DEDUPE_IDS = 200

        private val moshi: Moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()

        private val snapshotAdapter = moshi.adapter(PersistedSignalStabilitySnapshot::class.java)
        private val legacyRecordsListType =
            Types.newParameterizedType(List::class.java, PersistedSignalRecord::class.java)
        private val legacyRecordsListAdapter =
            moshi.adapter<List<PersistedSignalRecord>>(legacyRecordsListType)

        fun serializeSnapshot(snapshot: PersistedSignalStabilitySnapshot): String =
            snapshotAdapter.toJson(snapshot)

        fun deserializeAndMigrate(
            rawJson: String?,
            storedSchemaVersion: Int? = null,
            nowMillis: Long = System.currentTimeMillis()
        ): SignalStabilityLoadResult {
            if (rawJson.isNullOrBlank()) {
                return SignalStabilityLoadResult(
                    snapshot = PersistedSignalStabilitySnapshot(),
                    status = SignalStabilityLoadStatus.EMPTY
                )
            }

            val trimmed = rawJson.trim()

            // Schema v0 legacy list migration: raw JSON array of PersistedSignalRecord
            if (trimmed.startsWith("[")) {
                val legacyList = runCatching { legacyRecordsListAdapter.fromJson(trimmed) }.getOrNull()
                    ?: return SignalStabilityLoadResult(
                        snapshot = PersistedSignalStabilitySnapshot(updatedAtMillis = nowMillis),
                        status = SignalStabilityLoadStatus.RECOVERED_FROM_CORRUPTION
                    )
                val migratedSnapshot = PersistedSignalStabilitySnapshot(
                    schemaVersion = PersistedSignalStabilitySnapshot.CURRENT_SCHEMA_VERSION,
                    revision = 1L,
                    records = legacyList.associateBy { "${it.symbol.trim().uppercase()}_${it.timeframeCode.trim()}" },
                    history = legacyList,
                    processedDedupeIds = legacyList.map { it.dedupeId }.filter { it.isNotBlank() },
                    updatedAtMillis = nowMillis
                )
                val (clean, dropped) = sanitizeSnapshot(migratedSnapshot)
                return SignalStabilityLoadResult(
                    snapshot = clean,
                    status = SignalStabilityLoadStatus.MIGRATED,
                    droppedInvalidRecords = dropped
                )
            }

            val jsonObj = runCatching { JSONObject(trimmed) }.getOrNull()
                ?: return SignalStabilityLoadResult(
                    snapshot = PersistedSignalStabilitySnapshot(updatedAtMillis = nowMillis),
                    status = SignalStabilityLoadStatus.RECOVERED_FROM_CORRUPTION
                )

            val embeddedVersion = if (jsonObj.has("schemaVersion") && !jsonObj.isNull("schemaVersion")) {
                jsonObj.optInt("schemaVersion", 0)
            } else {
                storedSchemaVersion ?: 0
            }

            if (embeddedVersion > PersistedSignalStabilitySnapshot.CURRENT_SCHEMA_VERSION) {
                val forwardAttempt = runCatching { snapshotAdapter.fromJson(trimmed) }.getOrNull()
                    ?: return SignalStabilityLoadResult(
                        snapshot = PersistedSignalStabilitySnapshot(updatedAtMillis = nowMillis),
                        status = SignalStabilityLoadStatus.RECOVERED_FROM_CORRUPTION
                    )
                val (clean, dropped) = sanitizeSnapshot(
                    forwardAttempt.copy(schemaVersion = PersistedSignalStabilitySnapshot.CURRENT_SCHEMA_VERSION)
                )
                return SignalStabilityLoadResult(
                    snapshot = clean,
                    status = SignalStabilityLoadStatus.RECOVERED_FROM_CORRUPTION,
                    droppedInvalidRecords = dropped
                )
            }

            val parsed = runCatching { snapshotAdapter.fromJson(trimmed) }.getOrNull()
                ?: return SignalStabilityLoadResult(
                    snapshot = PersistedSignalStabilitySnapshot(updatedAtMillis = nowMillis),
                    status = SignalStabilityLoadStatus.RECOVERED_FROM_CORRUPTION
                )

            val wasMigrated = embeddedVersion < PersistedSignalStabilitySnapshot.CURRENT_SCHEMA_VERSION
            val normalized = parsed.copy(
                schemaVersion = PersistedSignalStabilitySnapshot.CURRENT_SCHEMA_VERSION
            )
            val (clean, dropped) = sanitizeSnapshot(normalized)
            val status = when {
                wasMigrated -> SignalStabilityLoadStatus.MIGRATED
                dropped > 0 -> SignalStabilityLoadStatus.RECOVERED_FROM_CORRUPTION
                else -> SignalStabilityLoadStatus.LOADED
            }
            return SignalStabilityLoadResult(
                snapshot = clean,
                status = status,
                droppedInvalidRecords = dropped
            )
        }

        fun sanitizeSnapshot(
            snapshot: PersistedSignalStabilitySnapshot
        ): Pair<PersistedSignalStabilitySnapshot, Int> {
            var dropped = 0
            val cleanRecords = linkedMapOf<String, PersistedSignalRecord>()

            snapshot.records.values.forEach { rawRec ->
                val valid = validateAndNormalizeRecord(rawRec)
                if (valid != null) {
                    val canonicalKey = "${valid.symbol}_${valid.timeframeCode}"
                    val existing = cleanRecords[canonicalKey]
                    if (existing == null || valid.createdAtMillis >= existing.createdAtMillis) {
                        cleanRecords[canonicalKey] = valid
                    }
                } else {
                    dropped++
                }
            }

            val cleanHistory = mutableListOf<PersistedSignalRecord>()
            snapshot.history.forEach { rawRec ->
                val valid = validateAndNormalizeRecord(rawRec)
                if (valid != null) {
                    cleanHistory += valid
                } else {
                    dropped++
                }
            }

            val cleanCooldowns = linkedMapOf<String, PersistedSignalCooldown>()
            snapshot.cooldowns.values.forEach { rawCd ->
                val valid = validateAndNormalizeCooldown(rawCd)
                if (valid != null) {
                    cleanCooldowns[valid.key] = valid
                } else {
                    dropped++
                }
            }

            // Ensure every valid record's confirmation timestamp is represented for cooldown safety
            cleanRecords.forEach { (key, rec) ->
                if (!cleanCooldowns.containsKey(key)) {
                    cleanCooldowns[key] = PersistedSignalCooldown(
                        key = key,
                        symbol = rec.symbol,
                        timeframeCode = rec.timeframeCode,
                        lastSignalId = rec.signalId,
                        lastConfirmedAtMillis = rec.createdAtMillis,
                        cooldownExpiresAtMillis = rec.createdAtMillis,
                        isCooldownActive = false
                    )
                }
            }

            val cleanDedupeIds = buildList {
                addAll(snapshot.processedDedupeIds.map { it.trim() }.filter { it.isNotBlank() })
                cleanRecords.values.forEach { add(it.dedupeId) }
                cleanHistory.forEach { add(it.dedupeId) }
            }.distinct().takeLast(MAX_DEDUPE_IDS)

            val boundedHistory = cleanHistory
                .distinctBy { it.signalId }
                .takeLast(MAX_HISTORY_RECORDS)

            return PersistedSignalStabilitySnapshot(
                schemaVersion = PersistedSignalStabilitySnapshot.CURRENT_SCHEMA_VERSION,
                revision = snapshot.revision.coerceAtLeast(0L),
                records = cleanRecords,
                cooldowns = cleanCooldowns,
                history = boundedHistory,
                processedDedupeIds = cleanDedupeIds,
                updatedAtMillis = snapshot.updatedAtMillis.coerceAtLeast(0L)
            ) to dropped
        }

        fun validateAndNormalizeRecord(raw: PersistedSignalRecord): PersistedSignalRecord? {
            val symbol = raw.symbol.trim().uppercase()
            if (symbol.isBlank()) return null

            val tf = Timeframe.entries.firstOrNull { it.code == raw.timeframeCode.trim() } ?: return null
            val direction = HighAccuracyDecision.entries.firstOrNull { it.name == raw.directionName }
                ?.takeIf { it == HighAccuracyDecision.CONFIRMED_LONG || it == HighAccuracyDecision.CONFIRMED_SHORT }
                ?: return null
            val state = HighAccuracySignalState.entries.firstOrNull { it.name == raw.signalStateName }
                ?.takeIf {
                    it == HighAccuracySignalState.CONFIRMED ||
                        it == HighAccuracySignalState.INVALIDATED ||
                        it == HighAccuracySignalState.EXPIRED
                } ?: return null

            if (raw.signalId.isBlank() || raw.dedupeId.isBlank()) return null
            if (raw.createdAtMillis <= 0L || raw.candleConfirmationTimeMillis <= 0L) return null
            if (raw.expiresAtMillis <= raw.candleConfirmationTimeMillis && raw.expiresAtMillis <= raw.createdAtMillis) {
                return null
            }

            val prices = listOf(raw.entryPrice, raw.stopLoss, raw.takeProfit1, raw.takeProfit2, raw.takeProfit3)
            if (prices.any { !it.isFinite() || it <= 0.0 }) return null

            val geometryValid = when (direction) {
                HighAccuracyDecision.CONFIRMED_LONG ->
                    raw.stopLoss < raw.entryPrice &&
                        raw.entryPrice < raw.takeProfit1 &&
                        raw.takeProfit1 < raw.takeProfit2 &&
                        raw.takeProfit2 <= raw.takeProfit3
                HighAccuracyDecision.CONFIRMED_SHORT ->
                    raw.stopLoss > raw.entryPrice &&
                        raw.entryPrice > raw.takeProfit1 &&
                        raw.takeProfit1 > raw.takeProfit2 &&
                        raw.takeProfit2 >= raw.takeProfit3
                HighAccuracyDecision.NO_TRADE -> false
            }
            if (!geometryValid) return null

            if (!raw.netRiskRewardTp1.isFinite() || !raw.netRiskRewardTp2.isFinite() ||
                !raw.positionSizeUnits.isFinite() || !raw.notionalUsd.isFinite() ||
                !raw.requiredMarginUsd.isFinite() || !raw.netRiskDollar.isFinite()
            ) {
                return null
            }

            val quality = SignalQuality.entries.firstOrNull { it.name == raw.signalQualityName }
                ?: SignalQuality.HIGH
            val mode = AnalysisMode.entries.firstOrNull { it.name == raw.modeName }
                ?: AnalysisMode.HIGH_ACCURACY

            return raw.copy(
                signalId = raw.signalId.trim(),
                dedupeId = raw.dedupeId.trim(),
                symbol = symbol,
                timeframeCode = tf.code,
                directionName = direction.name,
                signalStateName = state.name,
                signalQualityName = quality.name,
                modeName = mode.name,
                lastEvaluatedAtMillis = raw.lastEvaluatedAtMillis.coerceAtLeast(raw.createdAtMillis)
            )
        }

        fun validateAndNormalizeCooldown(raw: PersistedSignalCooldown): PersistedSignalCooldown? {
            val symbol = raw.symbol.trim().uppercase()
            if (symbol.isBlank()) return null
            val tf = Timeframe.entries.firstOrNull { it.code == raw.timeframeCode.trim() } ?: return null
            if (raw.lastConfirmedAtMillis <= 0L) return null
            val canonicalKey = "${symbol}_${tf.code}"
            return raw.copy(
                key = canonicalKey,
                symbol = symbol,
                timeframeCode = tf.code,
                lastSignalId = raw.lastSignalId.trim(),
                cooldownExpiresAtMillis = raw.cooldownExpiresAtMillis.coerceAtLeast(raw.lastConfirmedAtMillis)
            )
        }
    }
}
