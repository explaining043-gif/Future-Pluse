package com.example.profitmanagement

import com.example.model.ExchangeClosedPnlRecord
import com.example.model.ExchangePositionSnapshot
import com.example.model.ExchangePositionSyncResult
import com.example.model.PositionOriginKind
import com.example.model.ProfitPositionSide
import java.util.Locale
import kotlin.math.abs

/**
 * Component A: OpenPositionMonitor
 * Reconciles live verified Bybit positions (one-way & hedge mode, long & short)
 * without ever modifying exchange state or TradeTrackingStore.
 */
object OpenPositionMonitor {

    data class PositionReconciliationDelta(
        val snapshot: ExchangePositionSnapshot,
        val isNewPosition: Boolean,
        val qtyAdded: Double,
        val qtyReducedConfirmed: Double,
        val weightedAvgEntryChanged: Boolean,
        val exchangeSlChanged: Boolean,
        val exchangeTpChanged: Boolean
    )

    data class ReconciliationBatch(
        val activeDeltas: List<PositionReconciliationDelta>,
        val closedPositionKeys: List<String>,
        val closedPnlBySymbolAndSide: Map<String, ExchangeClosedPnlRecord>,
        val syncConnected: Boolean,
        val syncError: String?
    )

    /**
     * Passively classifies whether a live exchange position matches an existing FuturePlus signal
     * or is a manual exchange trade. Accepts read-only metadata tuples (symbol, direction, signalId)
     * so this module stays decoupled from TrackedTradeRecord mutations.
     */
    fun enrichOriginTagging(
        positions: List<ExchangePositionSnapshot>,
        knownSignalRefs: List<Triple<String, ProfitPositionSide, String>>
    ): List<ExchangePositionSnapshot> {
        return positions.map { pos ->
            val matched = knownSignalRefs.firstOrNull { (sym, side, _) ->
                sym.equals(pos.symbol, ignoreCase = true) && side == pos.side
            }
            if (matched != null) {
                pos.copy(
                    originKind = PositionOriginKind.FUTUREPLUS_AUTO_MATCHED,
                    matchedSignalId = matched.third
                )
            } else {
                pos.copy(
                    originKind = PositionOriginKind.MANUAL_EXCHANGE,
                    matchedSignalId = null
                )
            }
        }
    }

    /**
     * Reconciles verified Bybit positions against prior observed positions.
     * CRITICAL INVARIANT: If syncResult.isConnected == false, ZERO positions are marked closed;
     * prior open positions are preserved cleanly in stale/disconnected state.
     */
    fun reconcile(
        syncResult: ExchangePositionSyncResult,
        previousPositionsByKey: Map<String, ExchangePositionSnapshot>,
        knownSignalRefs: List<Triple<String, ProfitPositionSide, String>> = emptyList()
    ): ReconciliationBatch {
        if (!syncResult.isConnected) {
            return ReconciliationBatch(
                activeDeltas = emptyList(),
                closedPositionKeys = emptyList(),
                closedPnlBySymbolAndSide = emptyMap(),
                syncConnected = false,
                syncError = syncResult.errorMessage ?: "Exchange disconnected"
            )
        }

        val enriched = enrichOriginTagging(
            positions = syncResult.positions.filter { it.size > 0.0 && it.avgEntryPrice > 0.0 },
            knownSignalRefs = knownSignalRefs
        )

        val currentKeys = enriched.map { it.positionKey }.toSet()
        val deltas = enriched.map { current ->
            val prev = previousPositionsByKey[current.positionKey]
            if (prev == null) {
                PositionReconciliationDelta(
                    snapshot = current,
                    isNewPosition = true,
                    qtyAdded = 0.0,
                    qtyReducedConfirmed = 0.0,
                    weightedAvgEntryChanged = false,
                    exchangeSlChanged = false,
                    exchangeTpChanged = false
                )
            } else {
                val qtyDiff = current.size - prev.size
                val qtyEpsilon = maxOf(prev.size * 1e-6, 1e-9)
                val qtyAdded = if (qtyDiff > qtyEpsilon) qtyDiff else 0.0
                val qtyReduced = if (qtyDiff < -qtyEpsilon) abs(qtyDiff) else 0.0
                val entryChanged = abs(current.avgEntryPrice - prev.avgEntryPrice) > maxOf(prev.avgEntryPrice * 1e-6, 1e-8)
                val slChanged = !approxEqualNullable(current.exchangeStopLoss, prev.exchangeStopLoss)
                val tpChanged = !approxEqualNullable(current.exchangeTakeProfit, prev.exchangeTakeProfit)

                PositionReconciliationDelta(
                    snapshot = current,
                    isNewPosition = false,
                    qtyAdded = qtyAdded,
                    qtyReducedConfirmed = qtyReduced,
                    weightedAvgEntryChanged = entryChanged,
                    exchangeSlChanged = slChanged,
                    exchangeTpChanged = tpChanged
                )
            }
        }

        val closedKeys = previousPositionsByKey.keys.filter { it !in currentKeys }

        val closedLookup = mutableMapOf<String, ExchangeClosedPnlRecord>()
        for (rec in syncResult.closedPnlRecords) {
            val lookupKey = "${rec.symbol.uppercase(Locale.US)}:${rec.side.name}"
            val existing = closedLookup[lookupKey]
            if (existing == null || rec.updatedTimeMillis > existing.updatedTimeMillis) {
                closedLookup[lookupKey] = rec
            }
        }

        return ReconciliationBatch(
            activeDeltas = deltas,
            closedPositionKeys = closedKeys,
            closedPnlBySymbolAndSide = closedLookup,
            syncConnected = true,
            syncError = null
        )
    }

    private fun approxEqualNullable(a: Double?, b: Double?): Boolean {
        if (a == null && b == null) return true
        if (a == null || b == null) return false
        return abs(a - b) <= maxOf(abs(a), abs(b)) * 1e-6
    }
}
