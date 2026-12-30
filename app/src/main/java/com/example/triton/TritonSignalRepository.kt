package com.example.triton

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Isolated SharedPreferences store for TRITON signal history, Risk Firewall rejection log,
 * and performance stats. Strictly separated from ATLAS and ORION persistence files.
 */
class TritonSignalRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadPerformance(): TritonPerformanceSnapshot {
        val raw = prefs.getString(KEY_PERFORMANCE, null) ?: return TritonPerformanceSnapshot()
        return runCatching {
            val o = JSONObject(raw)
            TritonPerformanceSnapshot(
                totalGenerated = o.optInt("totalGenerated", 0),
                confirmedCount = o.optInt("confirmedCount", 0),
                rejectedCount = o.optInt("rejectedCount", 0),
                wins = o.optInt("wins", 0),
                losses = o.optInt("losses", 0),
                cumulativePnlPct = o.optDouble("cumulativePnlPct", 0.0),
                peakPnlPct = o.optDouble("peakPnlPct", 0.0),
                maxDrawdownPct = o.optDouble("maxDrawdownPct", 0.0),
                avgRiskReward = if (o.has("avgRiskReward") && !o.isNull("avgRiskReward")) o.optDouble("avgRiskReward") else null,
                rrSampleCount = o.optInt("rrSampleCount", 0),
                byTimeframe = decodeBuckets(o.optJSONObject("byTimeframe")),
                byExchange = decodeBuckets(o.optJSONObject("byExchange")),
                evaluationMode = o.optString("evaluationMode", "LIVE_UNVERIFIED_BASELINE")
            )
        }.getOrDefault(TritonPerformanceSnapshot())
    }

    fun savePerformance(snapshot: TritonPerformanceSnapshot) {
        val o = JSONObject().apply {
            put("totalGenerated", snapshot.totalGenerated)
            put("confirmedCount", snapshot.confirmedCount)
            put("rejectedCount", snapshot.rejectedCount)
            put("wins", snapshot.wins)
            put("losses", snapshot.losses)
            put("cumulativePnlPct", snapshot.cumulativePnlPct)
            put("peakPnlPct", snapshot.peakPnlPct)
            put("maxDrawdownPct", snapshot.maxDrawdownPct)
            snapshot.avgRiskReward?.let { put("avgRiskReward", it) }
            put("rrSampleCount", snapshot.rrSampleCount)
            put("byTimeframe", encodeBuckets(snapshot.byTimeframe))
            put("byExchange", encodeBuckets(snapshot.byExchange))
            put("evaluationMode", snapshot.evaluationMode)
        }
        prefs.edit().putString(KEY_PERFORMANCE, o.toString()).apply()
    }

    fun loadRejections(): List<TritonRiskRejectionRecord> {
        val raw = prefs.getString(KEY_REJECTIONS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                TritonRiskRejectionRecord(
                    id = o.optString("id"),
                    symbol = o.optString("symbol"),
                    exchange = TritonExchange.fromRaw(o.optString("exchange")),
                    timeframe = o.optString("timeframe"),
                    direction = o.optString("direction"),
                    rawTechnicalScore = o.optInt("rawTechnicalScore", 0),
                    reason = o.optString("reason"),
                    timestampMs = o.optLong("timestampMs", 0L)
                )
            }
        }.getOrDefault(emptyList())
    }

    fun appendRejection(record: TritonRiskRejectionRecord) {
        val updated = (listOf(record) + loadRejections()).distinctBy { it.id }.take(MAX_REJECTIONS)
        val arr = JSONArray()
        updated.forEach { r ->
            arr.put(JSONObject().apply {
                put("id", r.id)
                put("symbol", r.symbol)
                put("exchange", r.exchange.name)
                put("timeframe", r.timeframe)
                put("direction", r.direction)
                put("rawTechnicalScore", r.rawTechnicalScore)
                put("reason", r.reason)
                put("timestampMs", r.timestampMs)
            })
        }
        prefs.edit().putString(KEY_REJECTIONS, arr.toString()).apply()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    private fun encodeBuckets(map: Map<String, TritonBucketMetrics>): JSONObject = JSONObject().apply {
        map.forEach { (k, v) ->
            put(k, JSONObject().apply {
                put("total", v.total)
                put("wins", v.wins)
                put("losses", v.losses)
                put("pnlPct", v.pnlPct)
            })
        }
    }

    private fun decodeBuckets(o: JSONObject?): Map<String, TritonBucketMetrics> {
        if (o == null) return emptyMap()
        val res = mutableMapOf<String, TritonBucketMetrics>()
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val b = o.optJSONObject(k) ?: continue
            res[k] = TritonBucketMetrics(
                key = k,
                total = b.optInt("total", 0),
                wins = b.optInt("wins", 0),
                losses = b.optInt("losses", 0),
                pnlPct = b.optDouble("pnlPct", 0.0)
            )
        }
        return res
    }

    companion object {
        private const val PREFS_NAME = "futureplus_triton_engine_store_v1"
        private const val KEY_PERFORMANCE = "triton_performance"
        private const val KEY_REJECTIONS = "triton_rejections"
        private const val MAX_REJECTIONS = 50
    }
}
