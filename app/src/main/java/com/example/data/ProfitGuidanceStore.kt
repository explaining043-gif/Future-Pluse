package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.ProfitGuidanceAlertPreferences
import com.example.model.ProfitGuidancePersistedSnapshot
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.profitGuidanceDataStore: DataStore<Preferences> by preferencesDataStore(name = "futures_profit_guidance")

/**
 * Strictly isolated local persistence store for AI Profit Management.
 * Uses its own DataStore ("futures_profit_guidance") and never touches "futures_tracked_trades".
 */
class ProfitGuidanceStore(private val context: Context) {

    private object Keys {
        val SNAPSHOT_JSON = stringPreferencesKey("profit_guidance_snapshot_json")
    }

    val snapshotFlow: Flow<ProfitGuidancePersistedSnapshot> = context.profitGuidanceDataStore.data.map { prefs ->
        deserializeSnapshot(prefs[Keys.SNAPSHOT_JSON])
    }

    suspend fun getSnapshot(): ProfitGuidancePersistedSnapshot = snapshotFlow.first()

    suspend fun saveSnapshot(snapshot: ProfitGuidancePersistedSnapshot) {
        context.profitGuidanceDataStore.edit { prefs ->
            prefs[Keys.SNAPSHOT_JSON] = serializeSnapshot(snapshot)
        }
    }

    suspend fun updateSnapshot(
        transform: (ProfitGuidancePersistedSnapshot) -> ProfitGuidancePersistedSnapshot
    ): ProfitGuidancePersistedSnapshot {
        var result = ProfitGuidancePersistedSnapshot()
        context.profitGuidanceDataStore.edit { prefs ->
            val current = deserializeSnapshot(prefs[Keys.SNAPSHOT_JSON])
            result = transform(current)
            prefs[Keys.SNAPSHOT_JSON] = serializeSnapshot(result)
        }
        return result
    }

    suspend fun updateAlertPreferences(
        transform: (ProfitGuidanceAlertPreferences) -> ProfitGuidanceAlertPreferences
    ): ProfitGuidancePersistedSnapshot {
        return updateSnapshot { current ->
            current.copy(alertPreferences = transform(current.alertPreferences))
        }
    }

    companion object {
        private val moshi: Moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()

        private val snapshotAdapter = moshi.adapter(ProfitGuidancePersistedSnapshot::class.java)

        fun serializeSnapshot(snapshot: ProfitGuidancePersistedSnapshot): String =
            snapshotAdapter.toJson(snapshot)

        fun deserializeSnapshot(rawJson: String?): ProfitGuidancePersistedSnapshot {
            if (rawJson.isNullOrBlank()) return ProfitGuidancePersistedSnapshot()
            return runCatching { snapshotAdapter.fromJson(rawJson) }.getOrNull()
                ?: ProfitGuidancePersistedSnapshot()
        }
    }
}
