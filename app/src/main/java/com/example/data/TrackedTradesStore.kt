package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.TrackedTradeRecord
import com.example.model.TradeNotificationPreferences
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.trackedTradesDataStore: DataStore<Preferences> by preferencesDataStore(name = "futures_tracked_trades")

class TrackedTradesStore(private val context: Context) {

    private object Keys {
        val TRADES_JSON = stringPreferencesKey("tracked_trades_json")
        val TRADE_NOTIF_PREFS_JSON = stringPreferencesKey("trade_notif_prefs_json")
    }

    val tradesFlow: Flow<List<TrackedTradeRecord>> = context.trackedTradesDataStore.data.map { prefs ->
        deserializeTrades(prefs[Keys.TRADES_JSON])
    }

    val notificationPreferencesFlow: Flow<TradeNotificationPreferences> = context.trackedTradesDataStore.data.map { prefs ->
        deserializeNotificationPreferences(prefs[Keys.TRADE_NOTIF_PREFS_JSON])
    }

    suspend fun getTradesSnapshot(): List<TrackedTradeRecord> = tradesFlow.first()

    suspend fun getNotificationPreferencesSnapshot(): TradeNotificationPreferences =
        notificationPreferencesFlow.first()

    suspend fun updateTrades(transform: (List<TrackedTradeRecord>) -> List<TrackedTradeRecord>) {
        context.trackedTradesDataStore.edit { prefs ->
            val current = deserializeTrades(prefs[Keys.TRADES_JSON])
            val updated = transform(current)
            prefs[Keys.TRADES_JSON] = serializeTrades(updated)
        }
    }

    suspend fun saveTrades(trades: List<TrackedTradeRecord>) {
        context.trackedTradesDataStore.edit { prefs ->
            prefs[Keys.TRADES_JSON] = serializeTrades(trades)
        }
    }

    suspend fun restoreSnapshot(
        trades: List<TrackedTradeRecord>,
        notificationPreferences: TradeNotificationPreferences
    ) {
        context.trackedTradesDataStore.edit { prefs ->
            prefs[Keys.TRADES_JSON] = serializeTrades(trades)
            prefs[Keys.TRADE_NOTIF_PREFS_JSON] = serializeNotificationPreferences(notificationPreferences)
        }
    }

    suspend fun updateNotificationPreferences(
        transform: (TradeNotificationPreferences) -> TradeNotificationPreferences
    ) {
        context.trackedTradesDataStore.edit { prefs ->
            val current = deserializeNotificationPreferences(prefs[Keys.TRADE_NOTIF_PREFS_JSON])
            val updated = transform(current)
            prefs[Keys.TRADE_NOTIF_PREFS_JSON] = serializeNotificationPreferences(updated)
        }
    }

    companion object {
        private val moshi: Moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()

        private val tradesListType = Types.newParameterizedType(List::class.java, TrackedTradeRecord::class.java)
        private val tradesAdapter = moshi.adapter<List<TrackedTradeRecord>>(tradesListType)
        private val prefsAdapter = moshi.adapter(TradeNotificationPreferences::class.java)

        fun serializeTrades(trades: List<TrackedTradeRecord>): String =
            tradesAdapter.toJson(trades)

        fun deserializeTrades(rawJson: String?): List<TrackedTradeRecord> {
            if (rawJson.isNullOrBlank()) return emptyList()
            return runCatching { tradesAdapter.fromJson(rawJson) }.getOrNull().orEmpty()
        }

        fun serializeNotificationPreferences(prefs: TradeNotificationPreferences): String =
            prefsAdapter.toJson(prefs)

        fun deserializeNotificationPreferences(rawJson: String?): TradeNotificationPreferences {
            if (rawJson.isNullOrBlank()) return TradeNotificationPreferences()
            return runCatching { prefsAdapter.fromJson(rawJson) }.getOrNull() ?: TradeNotificationPreferences()
        }
    }
}
