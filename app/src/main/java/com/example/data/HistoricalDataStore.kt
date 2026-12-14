package com.example.data

import android.content.Context
import com.example.model.Candle
import com.example.model.HistoricalDataGap
import com.example.model.HistoricalSyncStatus
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class PersistedHistoricalSeries(
    val schemaVersion: Int = 1,
    val symbol: String,
    val timeframe: String,
    val syncStatus: HistoricalSyncStatus? = null,
    val detectedGaps: List<HistoricalDataGap> = emptyList(),
    val candles: List<Candle> = emptyList()
)

class HistoricalDataStore(
    private val storageDir: File
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "historical_intelligence"))

    private val mutex = Mutex()

    private fun seriesFile(symbol: String, timeframe: String): File {
        val safeSym = symbol.trim().uppercase().replace(Regex("[^A-Z0-9_-]"), "")
        val safeTf = timeframe.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "")
        return File(storageDir, "${safeSym}_${safeTf}_history.json")
    }

    suspend fun saveSeries(
        symbol: String,
        timeframe: String,
        candles: List<Candle>,
        syncStatus: HistoricalSyncStatus?,
        detectedGaps: List<HistoricalDataGap>
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!storageDir.exists()) {
                storageDir.mkdirs()
            }
            val cleanSym = symbol.trim().uppercase()
            val bounded = if (candles.size > MAX_PERSISTED_CANDLES) {
                candles.takeLast(MAX_PERSISTED_CANDLES)
            } else {
                candles
            }
            val payload = PersistedHistoricalSeries(
                schemaVersion = 1,
                symbol = cleanSym,
                timeframe = timeframe.trim().lowercase(),
                syncStatus = syncStatus,
                detectedGaps = detectedGaps,
                candles = bounded
            )
            val target = seriesFile(cleanSym, timeframe)
            val tmp = File(storageDir, "${target.name}.tmp")
            val json = seriesAdapter.toJson(payload)
            tmp.writeText(json, Charsets.UTF_8)
            if (target.exists()) {
                target.delete()
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    suspend fun loadSeries(symbol: String, timeframe: String): PersistedHistoricalSeries? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val file = seriesFile(symbol, timeframe)
            if (!file.exists()) return@withLock null
            runCatching {
                val raw = file.readText(Charsets.UTF_8)
                seriesAdapter.fromJson(raw)
            }.getOrNull()
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (storageDir.exists()) {
                storageDir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    companion object {
        private const val MAX_PERSISTED_CANDLES = 50_000

        private val moshi: Moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()

        private val seriesAdapter = moshi.adapter(PersistedHistoricalSeries::class.java)
    }
}
