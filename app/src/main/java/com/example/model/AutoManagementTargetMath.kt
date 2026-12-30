package com.example.model

import kotlin.math.abs

/**
 * Pure, unit-testable math & status classifiers for the Smart Auto Management dashboard.
 * Never fabricates prices, progress, or exchange confirmation states.
 */
object AutoManagementTargetMath {

    private const val MIN_MEANINGFUL_REL_CHANGE = 0.0005 // 0.05% avoids noise-driven badge churn

    /**
     * Computes LONG / SHORT progress from real entry price, current mark price, and target price.
     * Clamps visual progress to [0f, 0.99f] unless `confirmedCompleted` is true (never shows 100% prematurely!).
     */
    fun computeTargetProgress(
        side: String,
        entryPrice: Double,
        markPrice: Double,
        targetPrice: Double?,
        confirmedCompleted: Boolean
    ): TargetProgressMetrics {
        if (confirmedCompleted && targetPrice != null && targetPrice.isFinite() && targetPrice > 0.0) {
            return TargetProgressMetrics(
                isValid = true,
                progressFraction = 1f,
                progressPct = 100.0,
                distanceRemaining = 0.0,
                distancePct = 0.0,
                isTargetNear = false,
                isCompleted = true
            )
        }
        if (targetPrice == null || !targetPrice.isFinite() || targetPrice <= 0.0 ||
            !entryPrice.isFinite() || entryPrice <= 0.0 ||
            !markPrice.isFinite() || markPrice <= 0.0
        ) {
            return TargetProgressMetrics(
                isValid = false,
                progressFraction = 0f,
                progressPct = 0.0,
                distanceRemaining = 0.0,
                distancePct = 0.0,
                isTargetNear = false,
                isCompleted = false
            )
        }

        val isLong = side.equals("LONG", ignoreCase = true)
        val totalSpan = if (isLong) targetPrice - entryPrice else entryPrice - targetPrice
        val distanceRemaining = if (isLong) (targetPrice - markPrice).coerceAtLeast(0.0) else (markPrice - targetPrice).coerceAtLeast(0.0)
        val distancePct = if (markPrice > 0.0) (distanceRemaining / markPrice) * 100.0 else 0.0

        // Target sits behind entry (already tightened past entry or invalid) — avoid dividing by <= 0
        if (totalSpan <= 0.0) {
            val nearByMark = distancePct in 0.0..0.35
            return TargetProgressMetrics(
                isValid = true,
                progressFraction = if (nearByMark) 0.95f else 0f,
                progressPct = if (nearByMark) 95.0 else 0.0,
                distanceRemaining = distanceRemaining,
                distancePct = distancePct,
                isTargetNear = nearByMark,
                isCompleted = false
            )
        }

        val moved = if (isLong) markPrice - entryPrice else entryPrice - markPrice
        val rawFraction = (moved / totalSpan).toFloat()
        // Never show 100% until exchange confirms the TP hit
        val clamped = rawFraction.coerceIn(0f, 0.99f)
        val pct = (clamped * 100.0)
        return TargetProgressMetrics(
            isValid = true,
            progressFraction = clamped,
            progressPct = pct,
            distanceRemaining = distanceRemaining,
            distancePct = distancePct,
            isTargetNear = clamped >= 0.85f || (clamped >= 0.75f && distancePct <= 0.45),
            isCompleted = false
        )
    }

    /**
     * Classifies whether a newly observed target price is NEW, UPDATED, or UNCHANGED relative to persisted state.
     */
    fun classifyTargetChange(
        previous: AiTargetSnapshot?,
        incomingPrice: Double?,
        reason: String?,
        source: String?,
        updatedAtMs: Long
    ): AiTargetSnapshot? {
        if (incomingPrice == null || !incomingPrice.isFinite() || incomingPrice <= 0.0) {
            return previous
        }
        if (previous == null) {
            return AiTargetSnapshot(
                stage = "",
                currentPrice = incomingPrice,
                previousPrice = null,
                badgeKind = AiTargetBadgeKind.NEW_TARGET,
                reason = reason,
                source = source,
                updatedAtMs = updatedAtMs,
                acknowledged = false
            )
        }
        val denom = previous.currentPrice.coerceAtLeast(1e-8)
        val relDiff = abs(incomingPrice - previous.currentPrice) / denom
        if (relDiff >= MIN_MEANINGFUL_REL_CHANGE) {
            return previous.copy(
                previousPrice = previous.currentPrice,
                currentPrice = incomingPrice,
                badgeKind = AiTargetBadgeKind.UPDATED_TARGET,
                reason = reason ?: previous.reason,
                source = source ?: previous.source,
                updatedAtMs = updatedAtMs,
                acknowledged = false
            )
        }
        return previous
    }

    fun classifySlStatus(item: ManagedPositionItem): SmartSlStatus {
        val stateUpper = item.smartState.orEmpty().uppercase()
        if (stateUpper.contains("FAILURE") || !item.protectionFailureReason.isNullOrBlank()) {
            return SmartSlStatus.SL_PROTECTION_ERROR
        }
        val hasExchangeSl = item.exchangeStopLoss != null && item.exchangeStopLoss > 0.0
        if (!hasExchangeSl) {
            return if (item.suggestedSl != null && item.suggestedSl > 0.0) {
                SmartSlStatus.SL_UPDATE_PENDING
            } else {
                SmartSlStatus.SL_PROTECTION_ERROR
            }
        }
        if (item.profitLockActive || stateUpper.contains("PROFIT_LOCK")) {
            return SmartSlStatus.PROFIT_LOCK_ACTIVE
        }
        if (item.breakEvenActivated || stateUpper.contains("BREAK_EVEN")) {
            return SmartSlStatus.BREAK_EVEN_ACTIVE
        }
        if (item.trailingStopPrice != null && item.trailingStopPrice > 0.0 || stateUpper.contains("TRAILING")) {
            return SmartSlStatus.TRAILING_ACTIVE
        }
        if (item.slConfirmed) {
            return SmartSlStatus.SL_CONFIRMED
        }
        return SmartSlStatus.INITIAL_SL
    }

    fun classifyTrendStatus(item: ManagedPositionItem): TrendStatusLabel {
        val revRisk = item.reversalRisk ?: 0.0
        val strength = item.trendStrength ?: 0.0
        val stateUpper = item.smartState.orEmpty().uppercase()
        return when {
            stateUpper.contains("REVERSAL") || revRisk >= 56.0 -> TrendStatusLabel.REVERSAL_WARNING
            revRisk >= 40.0 || strength < 45.0 || item.trendBias.equals("RANGE", ignoreCase = true) -> TrendStatusLabel.WEAKENING
            strength >= 70.0 && revRisk < 30.0 -> TrendStatusLabel.STRONG
            else -> TrendStatusLabel.HEALTHY
        }
    }

    /**
     * Checks whether a planned SL sits closer to protecting profit than the current exchange-confirmed SL.
     */
    fun isPlannedSlTighter(item: ManagedPositionItem): Boolean {
        val exSl = item.exchangeStopLoss ?: return false
        val planSl = item.suggestedSl ?: return false
        val isLong = item.side.equals("LONG", ignoreCase = true)
        val eps = (exSl * 0.0002).coerceAtLeast(1e-8)
        return if (isLong) planSl > exSl + eps else planSl < exSl - eps
    }

    fun isAiTpMatchedOnExchange(aiPrice: Double?, exchangeTp: Double?): Boolean {
        if (aiPrice == null || exchangeTp == null || aiPrice <= 0.0 || exchangeTp <= 0.0) return false
        val relDiff = abs(aiPrice - exchangeTp) / exchangeTp.coerceAtLeast(1e-8)
        return relDiff <= 0.002 // within 0.2% (tick rounding tolerance)
    }

    fun engineStatusLabel(settings: AutoManagementSettings, errorMessage: String?): String = when {
        settings.emergencyStop -> "ERROR"
        !errorMessage.isNullOrBlank() && settings.globalEnabled -> "ERROR"
        settings.automationPauseLock -> "PAUSED"
        settings.globalEnabled && (settings.binanceEnabled || settings.bybitEnabled) -> "ACTIVE"
        settings.globalEnabled -> "ARMED"
        else -> "PAUSED"
    }
}
