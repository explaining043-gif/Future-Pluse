package com.example.engine

import com.example.model.AnalysisFactor
import com.example.model.ChartAnalysis
import com.example.model.SignalDirection
import com.example.model.Timeframe
import com.example.model.TradePlan
import com.example.orion.OrionCloudFirstAuthority
import com.example.orion.OrionDecisionUi
import com.example.orion.OrionStatus

/**
 * Authoritative Android Engine Router connecting `FuturesRepository.analyzeSymbol()`
 * (Chart Bot, Chart Analysis, Auto Scan, Signal Evaluation) to the verified active engine.
 *
 * Non-negotiable guarantees:
 *   - ATLAS invokes the exact existing ATLAS pipeline untouched.
 *   - ORION invokes the real Cloud-first ORION adapter (`orion-engine`) — NEVER substitutes ATLAS!
 *   - If ORION Cloud is unavailable, returns an explicit DATA_PENDING state (never fakes an ATLAS result).
 *   - Cloud-First rule: if Cloud reports ORION CONFIRMED while local says NO_TRADE or lacks data,
 *     Android preserves the Cloud CONFIRMED decision and records the discrepancy.
 *   - Never fabricates entry, SL, or TP prices.
 */
object AndroidEngineRouter {

    suspend fun routeAnalysis(
        selection: VerifiedEngineSelection,
        baseAnalysisProvider: suspend () -> ChartAnalysis,
        atlasAnalyzer: suspend () -> ChartAnalysis,
        orionCloudAnalyzer: suspend () -> Result<OrionDecisionUi>,
        tritonAnalyzer: (suspend () -> ChartAnalysis)? = null
    ): ChartAnalysis {
        if (selection.activeEngineId == EngineId.TRITON) {
            val baseChart = baseAnalysisProvider()
            return if (tritonAnalyzer != null) {
                val res = tritonAnalyzer()
                if (res.engineId.equals(EngineId.TRITON.name, ignoreCase = true)) {
                    res
                } else {
                    baseChart.copy(
                        direction = SignalDirection.NEUTRAL,
                        confluenceScore = 0,
                        confidencePct = 0,
                        tradePlan = null,
                        marketRegime = "TRITON ISOLATION BLOCKED",
                        engineId = EngineId.TRITON.name,
                        engineVersion = EngineConstants.TRITON_ENGINE_VERSION,
                        configurationVersion = EngineConstants.TRITON_CONFIG_VERSION,
                        selectionRevision = selection.selectionRevision,
                        engineActivationStatus = selection.activationStatus.name,
                        isDataPending = true,
                        feedWarning = "Blocked non-TRITON result (${res.engineId}) from entering TRITON pipeline."
                    )
                }
            } else {
                baseChart.copy(
                    direction = SignalDirection.NEUTRAL,
                    confluenceScore = 0,
                    confidencePct = 0,
                    tradePlan = null,
                    marketRegime = "TRITON UNAVAILABLE",
                    engineId = EngineId.TRITON.name,
                    engineVersion = EngineConstants.TRITON_ENGINE_VERSION,
                    configurationVersion = EngineConstants.TRITON_CONFIG_VERSION,
                    selectionRevision = selection.selectionRevision,
                    engineActivationStatus = selection.activationStatus.name,
                    isDataPending = true,
                    feedWarning = "TRITON analyzer not attached. ATLAS/ORION were NOT substituted."
                )
            }
        }
        if (selection.activeEngineId == EngineId.ATLAS) {
            return atlasAnalyzer().copy(
                engineId = EngineId.ATLAS.name,
                engineVersion = selection.engineVersion.ifBlank { EngineConstants.ATLAS_ENGINE_VERSION },
                configurationVersion = selection.configurationVersion.ifBlank { EngineConstants.ATLAS_CONFIG_VERSION },
                selectionRevision = selection.selectionRevision,
                engineActivationStatus = selection.activationStatus.name,
                isShadowMode = false,
                isDataPending = false
            )
        }

        // ORION is active: execute independent Cloud-first ORION adapter.
        // We fetch raw candles/indicators only for chart rendering & local discrepancy comparison.
        val baseChart = baseAnalysisProvider()
        val hasLocalData = baseChart.candles.isNotEmpty() && baseChart.ticker.lastPrice > 0.0
        val localSaysNoTrade = baseChart.direction == SignalDirection.NEUTRAL
        val orionResult = orionCloudAnalyzer()

        return orionResult.fold(
            onSuccess = { decision ->
                if (!OrionCloudFirstAuthority.isStrictOrionDecision(decision.engineId)) {
                    return@fold buildOrionUnavailableChart(
                        baseChart = baseChart,
                        selection = selection,
                        reason = "Blocked non-ORION decision (${decision.engineId}) from entering ORION pipeline."
                    )
                }
                val (displayStatus, discrepancy) = OrionCloudFirstAuthority.resolveDisplayStatus(
                    cloudDecision = decision,
                    hasLocalData = hasLocalData,
                    localSaysNoTrade = localSaysNoTrade
                )
                mapOrionDecisionToChartAnalysis(
                    baseChart = baseChart,
                    decision = decision,
                    selection = selection,
                    resolvedStatus = displayStatus,
                    discrepancyNote = discrepancy?.note
                )
            },
            onFailure = { err ->
                buildOrionUnavailableChart(
                    baseChart = baseChart,
                    selection = selection,
                    reason = "ORION Cloud unavailable: ${err.message ?: "network or deployment error"}. ATLAS was NOT substituted."
                )
            }
        )
    }

    fun mapOrionDecisionToChartAnalysis(
        baseChart: ChartAnalysis,
        decision: OrionDecisionUi,
        selection: VerifiedEngineSelection,
        resolvedStatus: OrionStatus = decision.status,
        discrepancyNote: String? = null
    ): ChartAnalysis {
        val isConfirmed = resolvedStatus == OrionStatus.CONFIRMED
        val direction = when {
            !isConfirmed -> SignalDirection.NEUTRAL
            decision.direction.equals("LONG", ignoreCase = true) ->
                if (decision.confidenceScore >= 85) SignalDirection.STRONG_LONG else SignalDirection.LONG
            decision.direction.equals("SHORT", ignoreCase = true) ->
                if (decision.confidenceScore >= 85) SignalDirection.STRONG_SHORT else SignalDirection.SHORT
            else -> SignalDirection.NEUTRAL
        }

        val entry = decision.entryPrice?.takeIf { it.isFinite() && it > 0.0 }
        val sl = decision.stopLoss?.takeIf { it.isFinite() && it > 0.0 }
        val tp1 = decision.takeProfitLevels.getOrNull(0)?.takeIf { it.isFinite() && it > 0.0 }
        val tp2 = decision.takeProfitLevels.getOrNull(1)?.takeIf { it.isFinite() && it > 0.0 } ?: tp1
        val tp3 = decision.takeProfitLevels.getOrNull(2)?.takeIf { it.isFinite() && it > 0.0 } ?: tp2

        val tradePlan = if (isConfirmed && entry != null && sl != null && tp1 != null && tp2 != null && tp3 != null && direction != SignalDirection.NEUTRAL) {
            val riskPct = kotlin.math.abs(entry - sl) / entry
            val rewardPct = kotlin.math.abs(tp1 - entry) / entry
            val grossRr = if (riskPct > 0.0) rewardPct / riskPct else (decision.netRiskReward ?: 0.0)
            val netRr = decision.netRiskReward ?: 0.0
            TradePlan(
                direction = direction,
                entryPrice = entry,
                stopLoss = sl,
                takeProfit1 = tp1,
                takeProfit2 = tp2,
                takeProfit3 = tp3,
                riskRewardRatio = grossRr,
                atrValue = baseChart.latestAtr,
                suggestedPositionNotionalUsd = 0.0,
                requiredMarginUsd = 0.0,
                estLiquidationDistancePct = 0.0,
                grossRiskRewardRatio = grossRr,
                netRiskRewardTp1 = netRr
            )
        } else {
            null
        }

        val factors = buildList {
            add(
                AnalysisFactor(
                    title = "ORION Engine (${decision.engineVersion})",
                    detail = "${resolvedStatus.name} • ${decision.selectedStrategy}",
                    impactScore = decision.confidenceScore,
                    isBullish = when (direction) {
                        SignalDirection.LONG, SignalDirection.STRONG_LONG -> true
                        SignalDirection.SHORT, SignalDirection.STRONG_SHORT -> false
                        else -> null
                    }
                )
            )
            decision.evidenceItems.take(6).forEach { ev ->
                add(
                    AnalysisFactor(
                        title = ev.label.ifBlank { ev.category },
                        detail = ev.detail.ifBlank { "${ev.direction} (${ev.weightPct}%)" },
                        impactScore = ev.weightedScore.toInt(),
                        isBullish = when {
                            ev.direction.equals("LONG", ignoreCase = true) -> true
                            ev.direction.equals("SHORT", ignoreCase = true) -> false
                            else -> null
                        }
                    )
                )
            }
            if (!discrepancyNote.isNullOrBlank()) {
                add(
                    AnalysisFactor(
                        title = "Cloud-First Discrepancy",
                        detail = discrepancyNote,
                        impactScore = 0,
                        isBullish = null
                    )
                )
            }
        }

        return baseChart.copy(
            timeframe = parseTimeframeOrKeep(decision.timeframe, baseChart.timeframe),
            direction = direction,
            confluenceScore = decision.confidenceScore,
            confidencePct = decision.confidenceScore,
            marketRegime = "${decision.marketRegime} • ${decision.trendLifecycle}",
            tradePlan = tradePlan,
            factors = factors,
            highAccuracy = null,
            engineId = EngineId.ORION.name,
            engineVersion = decision.engineVersion,
            configurationVersion = decision.configurationVersion,
            selectionRevision = selection.selectionRevision,
            engineActivationStatus = selection.activationStatus.name,
            cloudDiscrepancyNote = discrepancyNote,
            isShadowMode = decision.isShadowMode,
            isDataPending = resolvedStatus == OrionStatus.DATA_PENDING,
            feedWarning = when {
                resolvedStatus == OrionStatus.DATA_PENDING -> decision.statusTransitionReason.ifBlank { "ORION DATA_PENDING" }
                decision.isShadowMode -> "ORION Shadow Mode active — production signals isolated."
                else -> discrepancyNote
            }
        )
    }

    private fun buildOrionUnavailableChart(
        baseChart: ChartAnalysis,
        selection: VerifiedEngineSelection,
        reason: String
    ): ChartAnalysis {
        return baseChart.copy(
            direction = SignalDirection.NEUTRAL,
            confluenceScore = 0,
            confidencePct = 0,
            marketRegime = "ORION DATA_PENDING",
            tradePlan = null,
            factors = listOf(
                AnalysisFactor(
                    title = "ORION Status (DATA_PENDING)",
                    detail = reason,
                    impactScore = 0,
                    isBullish = null
                )
            ),
            highAccuracy = null,
            engineId = EngineId.ORION.name,
            engineVersion = selection.engineVersion.ifBlank { EngineConstants.ORION_ENGINE_VERSION },
            configurationVersion = selection.configurationVersion.ifBlank { EngineConstants.ORION_CONFIG_VERSION },
            selectionRevision = selection.selectionRevision,
            engineActivationStatus = selection.activationStatus.name,
            cloudDiscrepancyNote = null,
            isShadowMode = selection.orionShadowModeEnabled,
            isDataPending = true,
            feedWarning = reason
        )
    }

    private fun parseTimeframeOrKeep(raw: String, fallback: Timeframe): Timeframe =
        Timeframe.entries.firstOrNull { it.code.equals(raw.trim(), ignoreCase = true) } ?: fallback
}
