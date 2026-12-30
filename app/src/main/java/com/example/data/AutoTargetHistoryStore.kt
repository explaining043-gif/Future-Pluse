package com.example.data

import android.content.Context
import com.example.model.AiTargetBadgeKind
import com.example.model.AiTargetChangeRecord
import com.example.model.AiTargetSnapshot
import com.example.model.AutoManagementTargetMath
import com.example.model.ManagedPositionItem
import com.example.model.PositionTargetTrackingState
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists real AI TP/SL target snapshots, previous-vs-new diffs, unacknowledged NEW/UPDATED flags,
 * and bounded target history strictly isolated by userId + positionKey (EXCHANGE:ENV:SYMBOL:SIDE:IDX).
 *
 * Never invents target values or updates. Only persists real backend values passed from ViewModel.
 */
class AutoTargetHistoryStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadAll(userScope: String): Map<String, PositionTargetTrackingState> {
        val raw = prefs.getString(keyFor(userScope), null) ?: return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val result = mutableMapOf<String, PositionTargetTrackingState>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val posKey = keys.next()
                val obj = root.optJSONObject(posKey) ?: continue
                result[posKey] = decodeState(posKey, obj)
            }
            result
        }.getOrDefault(emptyMap())
    }

    /**
     * Reconciles freshly fetched real backend positions against persisted snapshots,
     * preserving previous prices, unacknowledged NEW/UPDATED badges, and history across restarts.
     */
    fun reconcilePositions(
        userScope: String,
        positions: List<ManagedPositionItem>,
        nowMs: Long
    ): Map<String, PositionTargetTrackingState> {
        val current = loadAll(userScope).toMutableMap()
        var dirty = false

        for (pos in positions) {
            val key = pos.positionKey
            if (key.isBlank()) continue
            val existing = current[key] ?: PositionTargetTrackingState(positionKey = key)
            val updateTs = pos.lastSmartUpdateAtMs
                ?: pos.lastAiEvaluatedAtMs
                ?: pos.lastReconciledAtMs
                ?: nowMs
            val aiReason = pos.lastAiSummary?.takeIf { it.isNotBlank() }
                ?: pos.trendSummary?.takeIf { it.isNotBlank() }
            val tpSource = pos.smartTpSource ?: pos.lastAiAction
            val slSource = pos.smartSlSource ?: pos.lastAiAction

            val newHistory = existing.history.toMutableList()

            fun processStage(
                stage: String,
                prev: AiTargetSnapshot?,
                incomingPrice: Double?,
                source: String?,
                confirmedOnExchange: Boolean
            ): AiTargetSnapshot? {
                val updated = AutoManagementTargetMath.classifyTargetChange(
                    previous = prev,
                    incomingPrice = incomingPrice,
                    reason = aiReason,
                    source = source,
                    updatedAtMs = updateTs
                )?.copy(stage = stage) ?: return null

                val changed = prev == null ||
                    updated.currentPrice != prev.currentPrice ||
                    updated.badgeKind != prev.badgeKind
                if (changed) {
                    dirty = true
                    newHistory.add(
                        0,
                        AiTargetChangeRecord(
                            id = "${key}_${stage}_${updated.updatedAtMs}_${updated.currentPrice}",
                            positionKey = key,
                            symbol = pos.symbol,
                            stage = stage,
                            previousPrice = updated.previousPrice,
                            newPrice = updated.currentPrice,
                            badgeKind = updated.badgeKind,
                            reason = updated.reason,
                            source = updated.source,
                            updatedAtMs = updated.updatedAtMs,
                            exchangeConfirmed = confirmedOnExchange
                        )
                    )
                }
                return updated
            }

            val nextTp1 = processStage(
                "TP1",
                existing.tp1,
                pos.suggestedTp1,
                tpSource,
                pos.tp1Completed || AutoManagementTargetMath.isAiTpMatchedOnExchange(pos.suggestedTp1, pos.exchangeTakeProfit)
            )
            val nextTp2 = processStage(
                "TP2",
                existing.tp2,
                pos.suggestedTp2,
                tpSource,
                pos.tp2Completed || AutoManagementTargetMath.isAiTpMatchedOnExchange(pos.suggestedTp2, pos.exchangeTakeProfit)
            )
            val nextTp3 = processStage(
                "TP3",
                existing.tp3,
                pos.suggestedTp3,
                tpSource,
                pos.tp3Completed || AutoManagementTargetMath.isAiTpMatchedOnExchange(pos.suggestedTp3, pos.exchangeTakeProfit)
            )
            val nextSl = processStage(
                "SL",
                existing.sl,
                pos.suggestedSl,
                slSource,
                pos.slConfirmed
            )

            val trimmedHistory = newHistory.take(MAX_HISTORY_PER_POSITION)
            val nextPlanVersion = maxOf(existing.lastSeenPlanVersion, pos.smartPlanVersion)
            if (nextPlanVersion != existing.lastSeenPlanVersion) dirty = true

            current[key] = PositionTargetTrackingState(
                positionKey = key,
                tp1 = nextTp1,
                tp2 = nextTp2,
                tp3 = nextTp3,
                sl = nextSl,
                lastSeenPlanVersion = nextPlanVersion,
                history = trimmedHistory
            )
        }

        // Keep closed entries capped so SharedPreferences never grows unbounded
        val activeKeys = positions.map { it.positionKey }.toSet()
        if (current.size > MAX_STORED_POSITIONS) {
            val staleKeys = current.keys.filter { it !in activeKeys }.take(current.size - MAX_STORED_POSITIONS)
            staleKeys.forEach {
                current.remove(it)
                dirty = true
            }
        }

        if (dirty) {
            saveAll(userScope, current)
        }
        return current
    }

    fun acknowledgePositionTargets(
        userScope: String,
        positionKey: String
    ): Map<String, PositionTargetTrackingState> {
        val current = loadAll(userScope).toMutableMap()
        val existing = current[positionKey] ?: return current
        fun ack(s: AiTargetSnapshot?): AiTargetSnapshot? = s?.copy(
            acknowledged = true,
            badgeKind = if (s.badgeKind == AiTargetBadgeKind.NEW_TARGET || s.badgeKind == AiTargetBadgeKind.UPDATED_TARGET) {
                AiTargetBadgeKind.UNCHANGED
            } else {
                s.badgeKind
            }
        )
        current[positionKey] = existing.copy(
            tp1 = ack(existing.tp1),
            tp2 = ack(existing.tp2),
            tp3 = ack(existing.tp3),
            sl = ack(existing.sl)
        )
        saveAll(userScope, current)
        return current
    }

    private fun saveAll(userScope: String, map: Map<String, PositionTargetTrackingState>) {
        val root = JSONObject()
        map.forEach { (posKey, state) ->
            root.put(posKey, encodeState(state))
        }
        prefs.edit().putString(keyFor(userScope), root.toString()).apply()
    }

    private fun keyFor(userScope: String): String {
        val clean = userScope.trim().ifBlank { "default" }
        return "targets_v1_$clean"
    }

    private fun encodeState(state: PositionTargetTrackingState): JSONObject = JSONObject().apply {
        put("lastSeenPlanVersion", state.lastSeenPlanVersion)
        state.tp1?.let { put("tp1", encodeSnapshot(it)) }
        state.tp2?.let { put("tp2", encodeSnapshot(it)) }
        state.tp3?.let { put("tp3", encodeSnapshot(it)) }
        state.sl?.let { put("sl", encodeSnapshot(it)) }
        val hist = JSONArray()
        state.history.take(MAX_HISTORY_PER_POSITION).forEach { rec ->
            hist.put(JSONObject().apply {
                put("id", rec.id)
                put("positionKey", rec.positionKey)
                put("symbol", rec.symbol)
                put("stage", rec.stage)
                rec.previousPrice?.let { put("previousPrice", it) }
                put("newPrice", rec.newPrice)
                put("badgeKind", rec.badgeKind.name)
                rec.reason?.let { put("reason", it) }
                rec.source?.let { put("source", it) }
                put("updatedAtMs", rec.updatedAtMs)
                put("exchangeConfirmed", rec.exchangeConfirmed)
            })
        }
        put("history", hist)
    }

    private fun encodeSnapshot(s: AiTargetSnapshot): JSONObject = JSONObject().apply {
        put("stage", s.stage)
        put("currentPrice", s.currentPrice)
        s.previousPrice?.let { put("previousPrice", it) }
        put("badgeKind", s.badgeKind.name)
        s.reason?.let { put("reason", it) }
        s.source?.let { put("source", it) }
        put("updatedAtMs", s.updatedAtMs)
        put("acknowledged", s.acknowledged)
    }

    private fun decodeState(posKey: String, obj: JSONObject): PositionTargetTrackingState {
        val histArr = obj.optJSONArray("history") ?: JSONArray()
        val history = (0 until histArr.length()).mapNotNull { i ->
            val h = histArr.optJSONObject(i) ?: return@mapNotNull null
            val np = h.optDouble("newPrice")
            if (!np.isFinite() || np <= 0.0) return@mapNotNull null
            AiTargetChangeRecord(
                id = h.optString("id"),
                positionKey = h.optString("positionKey", posKey),
                symbol = h.optString("symbol"),
                stage = h.optString("stage"),
                previousPrice = if (h.has("previousPrice") && !h.isNull("previousPrice")) h.optDouble("previousPrice").takeIf { it.isFinite() && it > 0.0 } else null,
                newPrice = np,
                badgeKind = runCatching { AiTargetBadgeKind.valueOf(h.optString("badgeKind", "NEW_TARGET")) }.getOrDefault(AiTargetBadgeKind.NEW_TARGET),
                reason = h.optString("reason").takeIf { it.isNotBlank() && it != "null" },
                source = h.optString("source").takeIf { it.isNotBlank() && it != "null" },
                updatedAtMs = h.optLong("updatedAtMs", 0L),
                exchangeConfirmed = h.optBoolean("exchangeConfirmed", false)
            )
        }
        return PositionTargetTrackingState(
            positionKey = posKey,
            tp1 = obj.optJSONObject("tp1")?.let { decodeSnapshot("TP1", it) },
            tp2 = obj.optJSONObject("tp2")?.let { decodeSnapshot("TP2", it) },
            tp3 = obj.optJSONObject("tp3")?.let { decodeSnapshot("TP3", it) },
            sl = obj.optJSONObject("sl")?.let { decodeSnapshot("SL", it) },
            lastSeenPlanVersion = obj.optInt("lastSeenPlanVersion", 0),
            history = history
        )
    }

    private fun decodeSnapshot(defaultStage: String, o: JSONObject): AiTargetSnapshot? {
        val cp = o.optDouble("currentPrice")
        if (!cp.isFinite() || cp <= 0.0) return null
        return AiTargetSnapshot(
            stage = o.optString("stage", defaultStage),
            currentPrice = cp,
            previousPrice = if (o.has("previousPrice") && !o.isNull("previousPrice")) o.optDouble("previousPrice").takeIf { it.isFinite() && it > 0.0 } else null,
            badgeKind = runCatching { AiTargetBadgeKind.valueOf(o.optString("badgeKind", "NEW_TARGET")) }.getOrDefault(AiTargetBadgeKind.NEW_TARGET),
            reason = o.optString("reason").takeIf { it.isNotBlank() && it != "null" },
            source = o.optString("source").takeIf { it.isNotBlank() && it != "null" },
            updatedAtMs = o.optLong("updatedAtMs", 0L),
            acknowledged = o.optBoolean("acknowledged", false)
        )
    }

    companion object {
        private const val PREFS_NAME = "futureplus_auto_target_history"
        private const val MAX_HISTORY_PER_POSITION = 20
        private const val MAX_STORED_POSITIONS = 40
    }
}
