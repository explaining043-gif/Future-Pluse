package com.example.profitmanagement

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.model.MonitoredPositionState
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidanceAlertPreferences
import com.example.model.ProfitGuidanceAlertType
import com.example.model.ProfitGuidanceNotification
import com.example.model.ProfitLifecycleState
import com.example.model.TargetExecutionStatus
import com.example.notifications.SignalNotificationHelper
import java.util.Locale
import kotlin.math.abs

/**
 * Component M: TradeGuidanceNotificationManager
 * Generates deduplicated alerts on its own isolated notification channel (CHANNEL_PROFIT_GUIDANCE_ID).
 * Suppresses further active guidance alerts once a position reaches POSITION_CLOSED.
 * Zero interaction with TradeTracking notifications or TradeNotificationEvent.
 */
object TradeGuidanceNotificationManager {

    const val CHANNEL_PROFIT_GUIDANCE_ID = "futures_profit_guidance"
    private const val CHANNEL_NAME = "AI Profit Guidance"
    private const val CHANNEL_DESC = "Read-only AI profit protection, target milestone, and reversal exit alerts for live exchange positions"

    fun evaluateNotifications(
        previous: MonitoredPositionState?,
        current: MonitoredPositionState,
        prefs: ProfitGuidanceAlertPreferences,
        nowMillis: Long
    ): Pair<List<ProfitGuidanceNotification>, Set<String>> {
        if (!prefs.enabled) return emptyList<ProfitGuidanceNotification>() to emptySet()

        val firedKeys = current.firedNotificationKeys.toMutableSet()
        val emitted = mutableListOf<ProfitGuidanceNotification>()

        fun emitOnce(
            alertType: ProfitGuidanceAlertType,
            dedupSuffix: String,
            title: String,
            body: String,
            prefAllowed: Boolean
        ) {
            if (!prefAllowed) return
            val key = "${current.lifecycleId}:${alertType.name}:$dedupSuffix"
            if (key in firedKeys) return
            firedKeys += key
            emitted += ProfitGuidanceNotification(
                dedupKey = key,
                lifecycleId = current.lifecycleId,
                positionKey = current.positionKey,
                symbol = current.symbol,
                side = current.side,
                alertType = alertType,
                title = title,
                body = body,
                triggerPrice = current.snapshot.effectiveMarketPrice,
                createdAtMillis = nowMillis,
                acknowledged = false
            )
        }

        // Terminal closed event is emitted once; all active alerts suppressed once closed
        if (current.lifecycleState == ProfitLifecycleState.POSITION_CLOSED) {
            if (previous?.lifecycleState != ProfitLifecycleState.POSITION_CLOSED) {
                val closeVenue = if (current.isManualPosition) "Position closed" else "Verified closed on exchange"
                emitOnce(
                    alertType = ProfitGuidanceAlertType.POSITION_CLOSED,
                    dedupSuffix = "closed",
                    title = "${current.symbol} ${current.side.label} Position Closed",
                    body = "$closeVenue. Net realized summary: ${formatSignedUsd(current.accumulatedRealizedPnlUsd)}.",
                    prefAllowed = prefs.alertOnPartialOrClosed
                )
            }
            return emitted to firedKeys
        }

        if (previous == null) {
            emitOnce(
                alertType = ProfitGuidanceAlertType.POSITION_DETECTED,
                dedupSuffix = "detected",
                title = "AI Position Tracking: ${current.side.label} ${current.symbol}",
                body = "Monitoring ${current.symbol} (${current.originKind.label}) with progressive exit & giveback protection.",
                prefAllowed = prefs.alertOnNewPosition
            )
        }

        if (current.tp1Completed && previous?.tp1Completed != true) {
            emitOnce(
                alertType = ProfitGuidanceAlertType.RUNNER_CONTINUATION,
                dedupSuffix = "runner_started",
                title = "${current.symbol} Profit Runner Active",
                body = "Remaining ${String.format(Locale.US, "%.4f", current.snapshot.size)} ${current.symbol} is now managed by Adaptive Profit Runner.",
                prefAllowed = prefs.alertOnPartialOrClosed
            )
        }

        if (current.executedPartialQtyTotal > (previous?.executedPartialQtyTotal ?: 0.0) + 1e-9) {
            val deltaQty = current.executedPartialQtyTotal - (previous?.executedPartialQtyTotal ?: 0.0)
            emitOnce(
                alertType = ProfitGuidanceAlertType.POSITION_PARTIALLY_CLOSED,
                dedupSuffix = "partial_${String.format(Locale.US, "%.4f", current.executedPartialQtyTotal)}",
                title = "${current.symbol} Partial Close Confirmed",
                body = "Confirmed reduction of ${String.format(Locale.US, "%.4f", deltaQty)}. Remaining qty: ${String.format(Locale.US, "%.4f", current.snapshot.size)}.",
                prefAllowed = prefs.alertOnPartialOrClosed
            )
        }

        for (tp in current.targets) {
            if (tp.status == TargetExecutionStatus.APPROACHING) {
                emitOnce(
                    alertType = ProfitGuidanceAlertType.TP_APPROACHING,
                    dedupSuffix = "tp${tp.tpIndex}_approaching",
                    title = "${current.symbol} Approaching TP${tp.tpIndex}",
                    body = "Target ${formatNum(tp.targetPrice)} (${tp.rationale}) is near. Adaptive estimate: ${tp.suggestedBookPct.toInt()}%.",
                    prefAllowed = prefs.alertOnTpApproaching
                )
            } else if (tp.status == TargetExecutionStatus.REACHED_UNCONFIRMED) {
                emitOnce(
                    alertType = ProfitGuidanceAlertType.TP_REACHED,
                    dedupSuffix = "tp${tp.tpIndex}_reached",
                    title = "${current.symbol} Reached TP${tp.tpIndex}",
                    body = "Review TP${tp.tpIndex} confirmation in FuturePlus (~${tp.suggestedBookPct.toInt()}% at ${formatNum(tp.targetPrice)}).",
                    prefAllowed = prefs.alertOnTpReached
                )
            }
        }

        if (current.breakEvenAdvice?.isTriggered == true) {
            emitOnce(
                alertType = ProfitGuidanceAlertType.BREAK_EVEN_SUGGESTED,
                dedupSuffix = "be",
                title = "${current.symbol}: Net Break-Even Ready",
                body = current.breakEvenAdvice.rationale,
                prefAllowed = prefs.alertOnBreakEven
            )
        }

        val newTrail = current.trailingStopAdvice?.newSuggestedSl
        val prevTrail = previous?.trailingStopAdvice?.newSuggestedSl
        if (current.trailingStopAdvice?.shouldTightenExchangeSl == true &&
            newTrail != null &&
            (prevTrail == null || abs(newTrail - prevTrail) > (current.snapshot.avgEntryPrice * 0.0008))
        ) {
            emitOnce(
                alertType = ProfitGuidanceAlertType.TRAILING_TIGHTENED,
                dedupSuffix = "trail_${formatNum(newTrail)}",
                title = "${current.symbol}: Trailing Stop Update Ready",
                body = "Suggested protected SL moved to ${formatNum(newTrail)} (${current.trailingStopAdvice.structuralAnchorLabel}).",
                prefAllowed = prefs.alertOnTrailingTighten
            )
        }

        if (current.exitDecision.primaryAction == ProfitExitAction.REVERSAL_WARNING) {
            emitOnce(
                alertType = ProfitGuidanceAlertType.REVERSAL_WARNING,
                dedupSuffix = "rev_${current.reversalAssessment?.tier?.name ?: "WARN"}",
                title = "${current.symbol} Reversal Warning",
                body = current.exitDecision.explanation,
                prefAllowed = prefs.alertOnReversalWarning
            )
        }

        if (current.exitDecision.primaryAction == ProfitExitAction.EXIT_RECOMMENDED ||
            current.exitDecision.primaryAction == ProfitExitAction.CONSIDER_EXIT
        ) {
            emitOnce(
                alertType = ProfitGuidanceAlertType.EXIT_RECOMMENDED,
                dedupSuffix = current.exitDecision.primaryAction.name,
                title = "${current.symbol}: ${current.exitDecision.headline}",
                body = current.exitDecision.explanation,
                prefAllowed = prefs.alertOnExitRecommended
            )
        }

        if (current.lifecycleState == ProfitLifecycleState.STOP_LOSS_APPROACHING) {
            emitOnce(
                alertType = ProfitGuidanceAlertType.STOP_LOSS_APPROACHING,
                dedupSuffix = "sl_near",
                title = "${current.symbol} Approaching Stop Loss",
                body = current.exitDecision.explanation,
                prefAllowed = prefs.alertOnSlApproaching
            )
        }

        if (current.lifecycleState == ProfitLifecycleState.DATA_UNAVAILABLE) {
            emitOnce(
                alertType = ProfitGuidanceAlertType.DATA_UNAVAILABLE,
                dedupSuffix = "unavailable",
                title = "${current.symbol}: Guidance Data Unavailable",
                body = current.staleReason ?: "Live exchange or market candle feed unavailable.",
                prefAllowed = prefs.alertOnDataUnavailable
            )
        }

        return emitted to firedKeys
    }

    fun buildConfirmationRequiredNotification(
        recommendation: com.example.model.PendingConfirmationRecommendation
    ): ProfitGuidanceNotification {
        return ProfitGuidanceNotification(
            dedupKey = "${recommendation.lifecycleId}:CONFIRM_REQ:${recommendation.confirmationId}",
            lifecycleId = recommendation.lifecycleId,
            positionKey = recommendation.positionKey,
            symbol = recommendation.symbol,
            side = recommendation.side,
            alertType = ProfitGuidanceAlertType.ACTION_CONFIRMATION_REQUIRED,
            title = "Confirm Action: ${recommendation.symbol} ${recommendation.actionType.label}",
            body = "${recommendation.title} — ${recommendation.reason}",
            triggerPrice = recommendation.triggerPriceAtCreation,
            createdAtMillis = recommendation.createdAtMillis,
            acknowledged = false
        )
    }

    fun buildExecutionOutcomeNotification(
        recommendation: com.example.model.PendingConfirmationRecommendation,
        audit: com.example.model.ExecutionAuditRecord,
        nowMillis: Long
    ): ProfitGuidanceNotification {
        val succeeded = audit.status == com.example.model.ProfitConfirmationStatus.EXECUTED_VERIFIED
        return ProfitGuidanceNotification(
            dedupKey = "${recommendation.lifecycleId}:EXEC:${audit.auditId}",
            lifecycleId = recommendation.lifecycleId,
            positionKey = recommendation.positionKey,
            symbol = recommendation.symbol,
            side = recommendation.side,
            alertType = if (succeeded) {
                ProfitGuidanceAlertType.EXECUTION_VERIFIED
            } else {
                ProfitGuidanceAlertType.EXECUTION_FAILED
            },
            title = if (succeeded) {
                if (recommendation.positionKey.startsWith("MANUAL:")) {
                    "Confirmed & Applied: ${recommendation.symbol} ${recommendation.actionType.label}"
                } else {
                    "Verified on Bybit: ${recommendation.symbol} ${recommendation.actionType.label}"
                }
            } else {
                "Action Not Executed: ${recommendation.symbol} ${recommendation.actionType.label}"
            },
            body = recommendation.resolutionNote ?: audit.failureReason ?: audit.status.label,
            triggerPrice = audit.avgFillPrice ?: recommendation.triggerPriceAtCreation,
            createdAtMillis = nowMillis,
            acknowledged = false
        )
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_PROFIT_GUIDANCE_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_PROFIT_GUIDANCE_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = CHANNEL_DESC
                    enableLights(true)
                    lightColor = SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    fun postSystemNotification(context: Context, alert: ProfitGuidanceNotification) {
        if (Looper.myLooper() == null) return // Safe guard in pure JVM unit tests without Looper
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ensureChannel(context)

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(SignalNotificationHelper.EXTRA_NAVIGATE_TAB, "TRADES")
            putExtra(SignalNotificationHelper.EXTRA_NAVIGATE_SYMBOL, alert.symbol)
            putExtra(SignalNotificationHelper.EXTRA_POSITION_ID, alert.positionKey)
            putExtra(SignalNotificationHelper.EXTRA_SIDE, alert.side.name)
            putExtra(SignalNotificationHelper.EXTRA_MARKET_CATEGORY, "Futures Perpetual")
            putExtra(SignalNotificationHelper.EXTRA_ENTRY_PRICE, alert.triggerPrice)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            alert.dedupKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val tone = when (alert.alertType) {
            ProfitGuidanceAlertType.REVERSAL_WARNING,
            ProfitGuidanceAlertType.EXIT_RECOMMENDED,
            ProfitGuidanceAlertType.STOP_LOSS_APPROACHING -> if (alert.side.isShort) {
                SignalNotificationHelper.NotificationTone.BULLISH
            } else {
                SignalNotificationHelper.NotificationTone.BEARISH
            }
            ProfitGuidanceAlertType.DATA_UNAVAILABLE,
            ProfitGuidanceAlertType.POSITION_CLOSED -> SignalNotificationHelper.NotificationTone.NEUTRAL
            else -> if (alert.side.isShort) {
                SignalNotificationHelper.NotificationTone.BEARISH
            } else {
                SignalNotificationHelper.NotificationTone.BULLISH
            }
        }
        val priority = when (alert.alertType) {
            ProfitGuidanceAlertType.REVERSAL_WARNING,
            ProfitGuidanceAlertType.EXIT_RECOMMENDED,
            ProfitGuidanceAlertType.STOP_LOSS_APPROACHING,
            ProfitGuidanceAlertType.TP_REACHED,
            ProfitGuidanceAlertType.POSITION_CLOSED,
            ProfitGuidanceAlertType.ACTION_CONFIRMATION_REQUIRED -> com.example.model.NotificationEventPriority.HIGH
            ProfitGuidanceAlertType.DATA_UNAVAILABLE -> com.example.model.NotificationEventPriority.LOW
            else -> com.example.model.NotificationEventPriority.MEDIUM
        }
        val notif = SignalNotificationHelper.buildBrandedTradeNotification(
            context = context,
            channelId = CHANNEL_PROFIT_GUIDANCE_ID,
            priority = priority,
            category = NotificationCompat.CATEGORY_STATUS,
            symbol = alert.symbol,
            explicitCoinUrl = null,
            tone = tone,
            title = alert.title,
            subtitle = "AI Profit Guidance • ${alert.symbol}",
            body = alert.body,
            badgeLabel = if (alert.alertType == ProfitGuidanceAlertType.POSITION_CLOSED) "CLOSED" else alert.side.label,
            statusBadge = alert.alertType.name.replace('_', ' ').take(18),
            metricLeft = if (alert.triggerPrice > 0.0) "Price ${formatNum(alert.triggerPrice)}" else null,
            metricCenter = null,
            metricRight = null,
            footer = "Explicit confirmation required for execution",
            groupKey = "futureplus_guidance_${alert.positionKey}",
            pendingIntent = pendingIntent
        )

        runCatching {
            NotificationManagerCompat.from(context).notify(alert.dedupKey.hashCode(), notif)
        }
    }

    private fun formatSignedUsd(v: Double): String {
        val sign = if (v >= 0.0) "+" else "-"
        return "$sign$${String.format(Locale.US, "%.2f", abs(v))}"
    }

    private fun formatNum(value: Double): String {
        return when {
            abs(value) >= 1000.0 -> String.format(Locale.US, "%.2f", value)
            abs(value) >= 1.0 -> String.format(Locale.US, "%.4f", value)
            else -> String.format(Locale.US, "%.6f", value)
        }
    }
}
