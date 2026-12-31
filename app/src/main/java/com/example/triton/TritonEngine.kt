package com.example.triton

import com.example.engine.EngineId
import com.example.engine.VerifiedEngineSelection
import com.example.model.BotConfig
import com.example.model.CalibrationBucket
import com.example.model.Candle
import com.example.model.ChartAnalysis
import com.example.model.FinalSignalOutcome
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracyEvaluation
import com.example.model.HighAccuracySignalState
import com.example.model.SignalDirection
import com.example.model.SignalQuality
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TradePlan

/**
 * Independent TRITON ENGINE facade.
 *
 * Isolates TRITON's signal-generation pipeline, rejection logs, diagnostics, and performance
 * tracking from both ORION and ATLAS. Never alters ORION or ATLAS state or scoring rules.
 */
class TritonEngine(
    private val config: TritonConfiguration = TritonConfiguration.DEFAULT,
    private val repository: TritonSignalRepository? = null
) {
    private val tracker = TritonPerformanceTracker(
        initial = repository?.loadPerformance() ?: TritonPerformanceSnapshot()
    )
    private var lastSymbol: String? = null
    private var lastAnalyzedAtMs: Long? = null
    private var lastError: String? = null

    fun analyze(
        exchange: TritonExchange,
        symbol: String,
        timeframe: Timeframe,
        ticker: TickerSnapshot,
        candles: List<Candle>,
        botConfig: BotConfig,
        nowMillis: Long = System.currentTimeMillis(),
        allowStaleHistorical: Boolean = false,
        calibrationBuckets: List<CalibrationBucket> = emptyList()
    ): TritonDecision {
        return try {
            val decision = TritonSignalAnalyzer.analyze(
                exchange = exchange,
                symbol = symbol,
                timeframe = timeframe,
                ticker = ticker,
                candles = candles,
                botConfig = botConfig,
                tritonConfig = config,
                nowMillis = nowMillis,
                allowStaleHistorical = allowStaleHistorical,
                calibrationBuckets = calibrationBuckets
            )
            lastSymbol = symbol
            lastAnalyzedAtMs = nowMillis
            lastError = null
            tracker.recordGenerated(decision)
            repository?.savePerformance(tracker.snapshot())

            if (decision.status == TritonSignalStatus.REJECTED_RISK_FIREWALL && !decision.rejectionReason.isNullOrBlank()) {
                repository?.appendRejection(
                    TritonRiskRejectionRecord(
                        id = "${decision.signalId}_REJ",
                        symbol = decision.symbol,
                        exchange = decision.exchange,
                        timeframe = decision.timeframe.code,
                        direction = if (decision.rawTechnicalScore >= 0) "LONG" else "SHORT",
                        rawTechnicalScore = decision.rawTechnicalScore,
                        reason = decision.rejectionReason,
                        timestampMs = nowMillis
                    )
                )
            }
            decision
        } catch (err: Exception) {
            lastError = err.message ?: "TRITON analysis error"
            throw err
        }
    }

    fun toChartAnalysis(
        baseChart: ChartAnalysis,
        decision: TritonDecision,
        selection: VerifiedEngineSelection,
        highAccuracy: HighAccuracyEvaluation? = null
    ): ChartAnalysis {
        if (highAccuracy != null) {
            val isSpotBlocked = highAccuracy.spotFallbackBlocked || decision.status == TritonSignalStatus.REJECTED_SPOT_FALLBACK
            val mtfConfidence = highAccuracy.confluenceScore.coerceIn(0, 100)
            val meetsConfidenceGate = mtfConfidence > config.minConfirmedConfidenceExclusive
            val mtfConfirmedRaw = !isSpotBlocked && highAccuracy.decision != HighAccuracyDecision.NO_TRADE
            val mtfConfirmed = mtfConfirmedRaw && meetsConfidenceGate

            val effectiveHa = if (mtfConfirmedRaw && !meetsConfidenceGate) {
                val gateReason = "TRITON WAIT — MTF confidence $mtfConfidence% must be > ${config.minConfirmedConfidenceExclusive}% to confirm."
                highAccuracy.copy(
                    decision = HighAccuracyDecision.NO_TRADE,
                    signalState = HighAccuracySignalState.PENDING,
                    signalQuality = SignalQuality.NONE,
                    netTradePlan = null,
                    finalOutcome = FinalSignalOutcome.WAIT,
                    waitCondition = gateReason,
                    rejectionReasons = (listOf(gateReason) + highAccuracy.rejectionReasons).distinct(),
                    explainableReport = highAccuracy.explainableReport?.copy(
                        finalOutcome = FinalSignalOutcome.WAIT
                    )
                )
            } else {
                highAccuracy
            }

            val mtfDirection = when {
                !mtfConfirmed -> SignalDirection.NEUTRAL
                highAccuracy.decision == HighAccuracyDecision.CONFIRMED_LONG && mtfConfidence >= 85 -> SignalDirection.STRONG_LONG
                highAccuracy.decision == HighAccuracyDecision.CONFIRMED_LONG -> SignalDirection.LONG
                highAccuracy.decision == HighAccuracyDecision.CONFIRMED_SHORT && mtfConfidence >= 85 -> SignalDirection.STRONG_SHORT
                highAccuracy.decision == HighAccuracyDecision.CONFIRMED_SHORT -> SignalDirection.SHORT
                else -> SignalDirection.NEUTRAL
            }

            val mtfTradePlan = if (mtfConfirmed) {
                effectiveHa.netTradePlan?.let { np ->
                    TradePlan(
                        direction = mtfDirection,
                        entryPrice = np.entryPrice,
                        stopLoss = np.stopLoss,
                        takeProfit1 = np.takeProfit1,
                        takeProfit2 = np.takeProfit2,
                        takeProfit3 = np.takeProfit3,
                        riskRewardRatio = np.netRiskRewardTp2,
                        atrValue = baseChart.latestAtr,
                        suggestedPositionNotionalUsd = np.notionalUsd,
                        requiredMarginUsd = np.requiredMarginUsd,
                        estLiquidationDistancePct = np.estLiquidationDistancePct,
                        grossRiskRewardRatio = np.grossRiskRewardTp2,
                        netRiskRewardTp1 = np.netRiskRewardTp1
                    )
                }
            } else null

            val haRegime = effectiveHa.adaptiveReport?.regime?.label ?: decision.marketRegime

            val warning = when {
                isSpotBlocked -> decision.rejectionReason ?: "Spot fallback active — Futures signals disabled."
                mtfConfirmedRaw && !meetsConfidenceGate ->
                    "TRITON WAIT — MTF confidence $mtfConfidence% must be > ${config.minConfirmedConfidenceExclusive}% to confirm."
                mtfConfirmed ->
                    "TRITON running full Dec. 13 4-TF MTF analysis (pre-HistoricalIntelligence, >${config.minConfirmedConfidenceExclusive}% confidence filter)."
                effectiveHa.waitCondition != null -> effectiveHa.waitCondition
                else -> effectiveHa.rejectionReasons.firstOrNull()
                    ?: "TRITON Dec. 13 4-TF MTF active — waiting for all gates and confidence > ${config.minConfirmedConfidenceExclusive}%."
            }

            return baseChart.copy(
                direction = mtfDirection,
                confluenceScore = effectiveHa.confluenceScore,
                confidencePct = mtfConfidence,
                marketRegime = "TRITON • $haRegime",
                supportLevels = if (decision.supports.isNotEmpty()) decision.supports else baseChart.supportLevels,
                resistanceLevels = if (decision.resistances.isNotEmpty()) decision.resistances else baseChart.resistanceLevels,
                tradePlan = mtfTradePlan,
                factors = decision.factors,
                highAccuracy = effectiveHa,
                elliottWave = effectiveHa.elliottWave ?: baseChart.elliottWave,
                calibratedWinProbabilityPct = effectiveHa.calibratedWinProbabilityPct ?: decision.calibratedWinProbabilityPct,
                calibrationSampleCount = if (effectiveHa.calibrationSampleCount > 0) effectiveHa.calibrationSampleCount else decision.calibrationSampleCount,
                calibrationStatus = effectiveHa.calibrationSampleNote.ifBlank { decision.calibrationStatus ?: baseChart.calibrationStatus },
                engineId = EngineId.TRITON.name,
                engineVersion = decision.engineVersion,
                configurationVersion = decision.configVersion,
                selectionRevision = selection.selectionRevision,
                engineActivationStatus = selection.activationStatus.name,
                isShadowMode = false,
                isDataPending = decision.status == TritonSignalStatus.REJECTED_DATA_INVALID,
                feedWarning = warning
            )
        }

        val direction = when (decision.direction) {
            TritonDirection.STRONG_LONG -> SignalDirection.STRONG_LONG
            TritonDirection.LONG -> SignalDirection.LONG
            TritonDirection.SHORT -> SignalDirection.SHORT
            TritonDirection.STRONG_SHORT -> SignalDirection.STRONG_SHORT
            TritonDirection.NEUTRAL -> SignalDirection.NEUTRAL
        }

        val tradePlan = decision.tradeLevels?.let { lvl ->
            if (decision.status == TritonSignalStatus.CONFIRMED && direction != SignalDirection.NEUTRAL) {
                TradePlan(
                    direction = direction,
                    entryPrice = lvl.entryPrice,
                    stopLoss = lvl.stopLoss,
                    takeProfit1 = lvl.tp1,
                    takeProfit2 = lvl.tp2,
                    takeProfit3 = lvl.tp3,
                    riskRewardRatio = lvl.netRiskRewardTp2,
                    atrValue = lvl.atrValue,
                    suggestedPositionNotionalUsd = lvl.notionalUsd,
                    requiredMarginUsd = lvl.requiredMarginUsd,
                    estLiquidationDistancePct = lvl.estLiquidationDistancePct,
                    grossRiskRewardRatio = lvl.grossRiskRewardTp2,
                    netRiskRewardTp1 = lvl.netRiskRewardTp1
                )
            } else null
        }

        return baseChart.copy(
            direction = direction,
            confluenceScore = decision.rawTechnicalScore,
            confidencePct = decision.confidenceScore,
            marketRegime = "TRITON • ${decision.marketRegime}",
            supportLevels = if (decision.supports.isNotEmpty()) decision.supports else baseChart.supportLevels,
            resistanceLevels = if (decision.resistances.isNotEmpty()) decision.resistances else baseChart.resistanceLevels,
            tradePlan = tradePlan,
            factors = decision.factors,
            highAccuracy = null,
            calibratedWinProbabilityPct = decision.calibratedWinProbabilityPct ?: baseChart.calibratedWinProbabilityPct,
            calibrationSampleCount = if (decision.calibrationSampleCount > 0) decision.calibrationSampleCount else baseChart.calibrationSampleCount,
            calibrationStatus = decision.calibrationStatus ?: baseChart.calibrationStatus,
            engineId = EngineId.TRITON.name,
            engineVersion = decision.engineVersion,
            configurationVersion = decision.configVersion,
            selectionRevision = selection.selectionRevision,
            engineActivationStatus = selection.activationStatus.name,
            isShadowMode = false,
            isDataPending = decision.status == TritonSignalStatus.REJECTED_DATA_INVALID,
            feedWarning = when (decision.status) {
                TritonSignalStatus.REJECTED_RISK_FIREWALL -> decision.rejectionReason
                TritonSignalStatus.REJECTED_DATA_INVALID -> decision.rejectionReason
                TritonSignalStatus.REJECTED_SPOT_FALLBACK -> decision.rejectionReason
                TritonSignalStatus.WAIT -> decision.rejectionReason ?: "TRITON WAIT — only signals with confidence > ${config.minConfirmedConfidenceExclusive}% are confirmed."
                else -> "TRITON running verified Dec. 13 TechnicalAnalyzer logic (>${config.minConfirmedConfidenceExclusive}% confidence filter, isolated from ATLAS & ORION)."
            }
        )
    }

    fun performance(): TritonPerformanceSnapshot = tracker.snapshot()

    fun diagnostics(): TritonEngineDiagnostics = TritonEngineDiagnostics(
        engineId = config.engineId,
        engineVersion = config.engineVersion,
        configVersion = config.configVersion,
        sourceArchiveStatus = config.sourceArchiveStatus,
        archiveNote = TritonConfiguration.ARCHIVE_NOTE,
        lastAnalyzedSymbol = lastSymbol,
        lastAnalyzedAtMs = lastAnalyzedAtMs,
        lastError = lastError,
        recentRejectionCount = repository?.loadRejections()?.size ?: 0
    )

    fun recordOutcome(timeframeCode: String, exchange: TritonExchange, won: Boolean, pnlPct: Double) {
        tracker.recordOutcome(timeframeCode, exchange, won, pnlPct)
        repository?.savePerformance(tracker.snapshot())
    }

    fun clearHistory() {
        tracker.reset()
        repository?.clearAll()
    }
}
