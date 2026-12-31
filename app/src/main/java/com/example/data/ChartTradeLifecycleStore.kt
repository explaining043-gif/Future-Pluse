package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.ChartTradeLifecycleSnapshot
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.chartTradeLifecycleDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "futures_chart_trade_lifecycle"
)

/**
 * Isolated persistent DataStore for the Chart Bot In-Place Live Trade Lifecycle.
 * Survives app close, restart, offline state, and process termination.
 * Never deletes archived trade records on reset.
 */
class ChartTradeLifecycleStore(private val context: Context) {

    private object Keys {
        val LIFECYCLE_JSON = stringPreferencesKey("chart_trade_lifecycle_json")
    }

    val snapshotFlow: Flow<ChartTradeLifecycleSnapshot> = context.chartTradeLifecycleDataStore.data.map { prefs ->
        deserialize(prefs[Keys.LIFECYCLE_JSON])
    }

    suspend fun getSnapshot(): ChartTradeLifecycleSnapshot = snapshotFlow.first()

    suspend fun saveSnapshot(snapshot: ChartTradeLifecycleSnapshot) {
        context.chartTradeLifecycleDataStore.edit { prefs ->
            prefs[Keys.LIFECYCLE_JSON] = serialize(snapshot)
        }
    }

    suspend fun updateSnapshot(
        transform: (ChartTradeLifecycleSnapshot) -> ChartTradeLifecycleSnapshot
    ): ChartTradeLifecycleSnapshot {
        var out = ChartTradeLifecycleSnapshot()
        context.chartTradeLifecycleDataStore.edit { prefs ->
            val current = deserialize(prefs[Keys.LIFECYCLE_JSON])
            out = transform(current)
            prefs[Keys.LIFECYCLE_JSON] = serialize(out)
        }
        return out
    }

    companion object {
        private val moshi: Moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()

        private val adapter = moshi.adapter(ChartTradeLifecycleSnapshot::class.java)

        fun serialize(snapshot: ChartTradeLifecycleSnapshot): String = adapter.toJson(snapshot)

        fun deserialize(raw: String?): ChartTradeLifecycleSnapshot {
            if (raw.isNullOrBlank()) return ChartTradeLifecycleSnapshot()
            return runCatching { adapter.fromJson(raw) }.getOrNull() ?: ChartTradeLifecycleSnapshot()
        }
    }
}
