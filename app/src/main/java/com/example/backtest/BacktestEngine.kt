package com.example.backtest

import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.RiskManagementEngine
import com.example.analysis.SignalStabilityTracker
import com.example.analysis.TechnicalAnalyzer
import com.example.model.AdaptiveStrategyType
import com.example.model.BacktestExitReason
import com.example.model.BacktestQualityDiagnostics
import com.example.model.BacktestRegime
import com.example.model.BacktestReport
import com.example.model.BacktestSegmentStats
import com.example.model.BacktestSplit
import com.example.model.BacktestTrade
import com.example.model.BotConfig
import com.example.model.CalibrationBucket
import com.example.model.Candle
import com.example.model.FinalSignalOutcome
import com.example.model.HighAccuracyDecision
import com.example.model.MarketFeedSource
import com.example.model.MarketRegime8
import com.example.model.MultiSymbolBacktestReport
import com.example.model.RegimePerformanceReport
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TrendLifecycleStage
import com.example.model.WalkForwardFoldSummary
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Strictly causal chronological backtester for High Accuracy Mode.
 * - Zero look-ahead bias: at bar t, only candles with closeTime <= entryCandles[t].closeTime are visible.
 * - Conservative execution: confirmed at close of bar t -> enters at open of bar t+1.
 * - Worst-case intra-bar conflict resolution: if both SL and TP occur inside the same candle, SL fills first.
 * - Chronological splits: Training (50%), Validation (25%), Out-of-Sample (25%).
 */
object BacktestEngine {

    private const val ENTRY_WARMUP_BARS = 70
    private const val STEP_TOLERANCE_MS = 2_000L

    fun run(
        symbol: String,
        entryTimeframe: Timeframe = Timeframe.M15,
        candlesByTimeframe: Map<Timeframe, List<Candle>>,
        config: BotConfig,
        fundingRate: Double? = null
    ): BacktestReport {
        val initialPlan = HighAccuracySignalEngine.resolveMtfTimeframePlan(
            entryTimeframe = entryTimeframe,
            candlesByTimeframe = candlesByTimeframe,
            config = config
        )
        val effectiveEntryTf = initialPlan.entryTimeframe
        val rawEntry = sanitizeAndSortCandles(candlesByTimeframe[effectiveEntryTf].orEmpty())
        if (rawEntry.size < ENTRY_WARMUP_BARS + 20) {
            return emptyReport(symbol, effectiveEntryTf, rawEntry)
        }

        // Prepare required timeframe datasets: use provided history if available, otherwise causally resample
        // strictly from a finer timeframe (never fabricate finer timeframes from coarser history).
        val sanitizedInputs = candlesByTimeframe.mapValues { (_, list) -> sanitizeAndSortCandles(list) }
        val fullCandlesByTf = linkedMapOf<Timeframe, List<Candle>>()
        fullCandlesByTf[effectiveEntryTf] = rawEntry

        for (tf in initialPlan.requiredTimeframes) {
            if (tf == effectiveEntryTf) continue
            val provided = sanitizedInputs[tf].orEmpty()
            if (provided.isNotEmpty()) {
                fullCandlesByTf[tf] = provided.sortedBy { it.closeTime }
            } else if (tf.durationMillis > effectiveEntryTf.durationMillis) {
                val finestSource = sanitizedInputs.entries
                    .filter { (srcTf, list) -> srcTf.durationMillis < tf.durationMillis && list.isNotEmpty() }
                    .minByOrNull { it.key.durationMillis }
                val resampled = if (finestSource != null) {
                    resampleCandles(finestSource.value, tf, sourceTf = finestSource.key)
                } else {
                    resampleCandles(rawEntry, tf, sourceTf = effectiveEntryTf)
                }
                fullCandlesByTf[tf] = resampled.sortedBy { it.closeTime }
            } else {
                fullCandlesByTf[tf] = emptyList()
            }
        }

        val resolvedPlan = HighAccuracySignalEngine.resolveMtfTimeframePlan(
            entryTimeframe = entryTimeframe,
            candlesByTimeframe = fullCandlesByTf,
            config = config
        )

        val auxCursors = resolvedPlan.requiredTimeframes
            .filter { it != effectiveEntryTf }
            .associateWith { 0 }
            .toMutableMap()

        val maxHoldMillis = maxOf(
            config.backtestMaxHoldHours.coerceIn(1, 24 * 30) * 3_600_000L,
            effectiveEntryTf.durationMillis
        )

        data class MissedSetupCandidate(
            val barIdx: Int,
            val isShort: Boolean,
            val entryPrice: Double,
            val stopLoss: Double,
            val tp1: Double
        )

        val tracker = SignalStabilityTracker()
        val trades = mutableListOf<BacktestTrade>()
        val missedCandidates = mutableListOf<MissedSetupCandidate>()
        var equity = config.accountEquityUsd.coerceAtLeast(100.0)
        var peakEquity = equity
        var maxDrawdownUsd = 0.0
        var maxDrawdownPct = 0.0
        var partialTp1HitCount = 0
        var breakEvenMovedCount = 0
        var trailingStopExitCount = 0

        val totalTestableBars = rawEntry.size - ENTRY_WARMUP_BARS - 1
        var t = ENTRY_WARMUP_BARS

        while (t < rawEntry.size - 1) {
            val evalCandle = rawEntry[t]
            val simNow = evalCandle.closeTime

            // Strictly causal slices: only closed bars at or before simNow
            val entrySlice = rawEntry.subList(max(0, t - 249), t + 1)
            val sliceMap = linkedMapOf<Timeframe, List<Candle>>()
            sliceMap[effectiveEntryTf] = entrySlice
            for (tf in resolvedPlan.requiredTimeframes) {
                if (tf == effectiveEntryTf) continue
                val series = fullCandlesByTf[tf].orEmpty()
                var cursor = auxCursors[tf] ?: 0
                while (cursor < series.size && series[cursor].closeTime <= simNow) {
                    cursor++
                }
                auxCursors[tf] = cursor
                val fromIdx = max(0, cursor - 250)
                sliceMap[tf] = series.subList(fromIdx, cursor)
            }

            val simTicker = TickerSnapshot(
                symbol = symbol,
                lastPrice = evalCandle.close,
                priceChangePercent24h = 0.0,
                high24h = evalCandle.high,
                low24h = evalCandle.low,
                volume24h = evalCandle.volume,
                quoteVolume24h = evalCandle.quoteVolume,
                markPrice = evalCandle.close,
                fundingRate = fundingRate,
                nextFundingTime = null,
                openInterest = null,
                feedSource = MarketFeedSource.BINANCE_FUTURES
            )

            val rawEval = HighAccuracySignalEngine.evaluate(
                symbol = symbol,
                entryTimeframe = effectiveEntryTf,
                candlesByTimeframe = sliceMap,
                ticker = simTicker,
                config = config,
                nowMillis = simNow,
                allowStaleHistorical = true
            )

            val mainTrend = rawEval.mtfStatuses[resolvedPlan.mainTrendTimeframe]?.trend
            val stableEval = tracker.reconcile(
                candidate = rawEval,
                latestPrice = evalCandle.close,
                h4Trend = mainTrend,
                config = config,
                nowMillis = simNow
            )

            val plan = stableEval.netTradePlan
            if ((stableEval.decision == HighAccuracyDecision.CONFIRMED_LONG ||
                    stableEval.decision == HighAccuracyDecision.CONFIRMED_SHORT) && plan != null
            ) {
                val isShort = stableEval.decision == HighAccuracyDecision.CONFIRMED_SHORT
                val fillCandle = rawEntry[t + 1]
                val execEntry = RiskManagementEngine.applyEntrySlippage(
                    rawPrice = fillCandle.open,
                    isShort = isShort,
                    slippagePct = config.slippagePct
                )

                // Scale SL/TP distances relative to actual next-bar open fill using structural targets
                val origSlDist = abs(plan.entryPrice - plan.stopLoss).coerceAtLeast(execEntry * 0.002)
                val origTp1Dist = abs(plan.takeProfit1 - plan.entryPrice).coerceAtLeast(origSlDist * 1.05)
                val origTp2Dist = if (plan.supportedTakeProfitCount >= 2) {
                    abs(plan.takeProfit2 - plan.entryPrice).coerceAtLeast(origTp1Dist + origSlDist * 0.25)
                } else {
                    origTp1Dist + origSlDist * 0.5
                }
                val origTp3Dist = abs(plan.takeProfit3 - plan.entryPrice).coerceAtLeast(origTp2Dist + origSlDist * 0.5)
                val execSl = if (!isShort) execEntry - origSlDist else execEntry + origSlDist
                val execTp1 = if (!isShort) execEntry + origTp1Dist else execEntry - origTp1Dist
                val execTp2 = if (!isShort) execEntry + origTp2Dist else execEntry - origTp2Dist
                val execTp3 = if (!isShort) execEntry + origTp3Dist else execEntry - origTp3Dist

                // Risk-based position sizing aligned with RiskManagementEngine net friction
                val postFillFriction = RiskManagementEngine.calculatePostFillFrictionMetrics(
                    isShort = isShort,
                    execEntryPrice = execEntry,
                    stopLoss = execSl,
                    tp1 = execTp1,
                    tp2 = execTp2,
                    tp3 = execTp3,
                    takerFeeRatePct = config.takerFeeRatePct,
                    exitSlippagePct = config.slippagePct,
                    estimatedFundingCostPct = config.estimatedFundingCostPct,
                    fundingRate = fundingRate
                )
                val netRiskPct = ((postFillFriction?.netRiskPerUnit ?: origSlDist) / execEntry).coerceAtLeast(1e-9)
                val maxRiskDollar = equity * (config.riskPerTradePct.coerceIn(0.1, 10.0) / 100.0)
                val notional = (maxRiskDollar / netRiskPct)
                    .coerceAtMost(equity * config.leverage.coerceIn(1, 50))
                val qty = if (execEntry > 0.0) notional / execEntry else 0.0
                val actualNetRiskDollar = notional * netRiskPct

                val entryAtr = rawEval.explainableReport?.momentumReport?.atr14?.takeIf { it > 0.0 }
                    ?: (origSlDist / config.atrSlMultiplier.coerceAtLeast(0.5))

                var exitIdx = (t + 1).coerceAtMost(rawEntry.lastIndex)
                var exitPrice = RiskManagementEngine.applyExitSlippage(
                    rawPrice = rawEntry[exitIdx].close,
                    isShort = isShort,
                    slippagePct = config.slippagePct
                )
                var exitReason = BacktestExitReason.TIME_EXPIRY
                var remainingQty = qty
                var realizedNetPnlUsd = 0.0
                var hitTp1Partial = false
                var activeSl = execSl
                var trailingMoved = false

                for (k in (t + 1)..rawEntry.lastIndex) {
                    val bar = rawEntry[k]
                    val hitSl = if (!isShort) bar.low <= activeSl else bar.high >= activeSl
                    val hitTp2 = if (!isShort) bar.high >= execTp2 else bar.low <= execTp2

                    // Conservative ordering: SL checked before TP inside same bar
                    if (hitSl) {
                        val remExitPrice = RiskManagementEngine.applyExitSlippage(
                            rawPrice = activeSl,
                            isShort = isShort,
                            slippagePct = config.slippagePct
                        )
                        val remGross = if (!isShort) (remExitPrice - execEntry) * remainingQty else (execEntry - remExitPrice) * remainingQty
                        val remCost = RiskManagementEngine.calculateRealizedTradeCost(
                            isShort = isShort,
                            entryPrice = execEntry,
                            exitPrice = remExitPrice,
                            quantity = remainingQty,
                            contractMultiplier = 1.0,
                            takerFeeRatePct = config.takerFeeRatePct,
                            estimatedFundingCostPct = config.estimatedFundingCostPct,
                            fundingRate = fundingRate,
                            entryTimeMillis = fillCandle.openTime,
                            exitTimeMillis = bar.closeTime
                        )
                        realizedNetPnlUsd += (remGross - remCost.totalCostUsd)
                        exitPrice = remExitPrice
                        exitReason = if (hitTp1Partial) BacktestExitReason.TAKE_PROFIT_1 else BacktestExitReason.STOP_LOSS
                        if (trailingMoved) trailingStopExitCount++
                        exitIdx = k
                        break
                    } else if (hitTp2) {
                        val remExitPrice = RiskManagementEngine.applyExitSlippage(
                            rawPrice = execTp2,
                            isShort = isShort,
                            slippagePct = config.slippagePct
                        )
                        val remGross = if (!isShort) (remExitPrice - execEntry) * remainingQty else (execEntry - remExitPrice) * remainingQty
                        val remCost = RiskManagementEngine.calculateRealizedTradeCost(
                            isShort = isShort,
                            entryPrice = execEntry,
                            exitPrice = remExitPrice,
                            quantity = remainingQty,
                            contractMultiplier = 1.0,
                            takerFeeRatePct = config.takerFeeRatePct,
                            estimatedFundingCostPct = config.estimatedFundingCostPct,
                            fundingRate = fundingRate,
                            entryTimeMillis = fillCandle.openTime,
                            exitTimeMillis = bar.closeTime
                        )
                        realizedNetPnlUsd += (remGross - remCost.totalCostUsd)
                        exitPrice = remExitPrice
                        exitReason = BacktestExitReason.TAKE_PROFIT_2
                        exitIdx = k
                        break
                    }

                    val hitTp1Now = config.partialTpEnabled && !hitTp1Partial && (
                        if (!isShort) bar.high >= execTp1 else bar.low <= execTp1
                    )
                    if (hitTp1Now && remainingQty > 0.0) {
                        val tp1Frac = (config.tp1AllocationPct / 100.0).coerceIn(0.15, 0.75)
                        val tp1Qty = qty * tp1Frac
                        val tp1ExitPrice = RiskManagementEngine.applyExitSlippage(
                            rawPrice = execTp1,
                            isShort = isShort,
                            slippagePct = config.slippagePct
                        )
                        val tp1Gross = if (!isShort) (tp1ExitPrice - execEntry) * tp1Qty else (execEntry - tp1ExitPrice) * tp1Qty
                        val tp1Cost = RiskManagementEngine.calculateRealizedTradeCost(
                            isShort = isShort,
                            entryPrice = execEntry,
                            exitPrice = tp1ExitPrice,
                            quantity = tp1Qty,
                            contractMultiplier = 1.0,
                            takerFeeRatePct = config.takerFeeRatePct,
                            estimatedFundingCostPct = config.estimatedFundingCostPct,
                            fundingRate = fundingRate,
                            entryTimeMillis = fillCandle.openTime,
                            exitTimeMillis = bar.closeTime
                        )
                        realizedNetPnlUsd += (tp1Gross - tp1Cost.totalCostUsd)
                        remainingQty = (qty - tp1Qty).coerceAtLeast(0.0)
                        hitTp1Partial = true
                        partialTp1HitCount++
                        if (config.autoBreakEvenEnabled) {
                            activeSl = execEntry
                            breakEvenMovedCount++
                        }
                    }

                    // Causal close-based trailing stop adjustment for subsequent bars (k+1..)
                    if (config.trailingSlEnabled && hitTp1Partial) {
                        val trailDist = (entryAtr * config.trailingSlAtrMultiplier.coerceIn(0.8, 4.0))
                            .coerceAtLeast(origSlDist * 0.65)
                        if (!isShort) {
                            val candidateTrail = bar.close - trailDist
                            if (candidateTrail > activeSl && candidateTrail > execEntry) {
                                activeSl = candidateTrail
                                trailingMoved = true
                            }
                        } else {
                            val candidateTrail = bar.close + trailDist
                            if (candidateTrail < activeSl && candidateTrail < execEntry) {
                                activeSl = candidateTrail
                                trailingMoved = true
                            }
                        }
                    }

                    val elapsedHoldMs = (bar.closeTime - fillCandle.openTime + 1L)
                    if (elapsedHoldMs >= maxHoldMillis || k == rawEntry.lastIndex) {
                        exitIdx = k
                        val remExitPrice = RiskManagementEngine.applyExitSlippage(
                            rawPrice = bar.close,
                            isShort = isShort,
                            slippagePct = config.slippagePct
                        )
                        val remGross = if (!isShort) (remExitPrice - execEntry) * remainingQty else (execEntry - remExitPrice) * remainingQty
                        val remCost = RiskManagementEngine.calculateRealizedTradeCost(
                            isShort = isShort,
                            entryPrice = execEntry,
                            exitPrice = remExitPrice,
                            quantity = remainingQty,
                            contractMultiplier = 1.0,
                            takerFeeRatePct = config.takerFeeRatePct,
                            estimatedFundingCostPct = config.estimatedFundingCostPct,
                            fundingRate = fundingRate,
                            entryTimeMillis = fillCandle.openTime,
                            exitTimeMillis = bar.closeTime
                        )
                        realizedNetPnlUsd += (remGross - remCost.totalCostUsd)
                        exitPrice = remExitPrice
                        exitReason = if (hitTp1Partial && realizedNetPnlUsd > 0.0) {
                            BacktestExitReason.TAKE_PROFIT_1
                        } else {
                            BacktestExitReason.TIME_EXPIRY
                        }
                        break
                    }
                }

                val netPnl = realizedNetPnlUsd
                val rMult = if (actualNetRiskDollar > 0.0) netPnl / actualNetRiskDollar else 0.0

                equity = (equity + netPnl).coerceAtLeast(1.0)
                if (equity > peakEquity) peakEquity = equity
                val ddUsd = peakEquity - equity
                val ddPct = if (peakEquity > 0.0) (ddUsd / peakEquity) * 100.0 else 0.0
                if (ddUsd > maxDrawdownUsd) maxDrawdownUsd = ddUsd
                if (ddPct > maxDrawdownPct) maxDrawdownPct = ddPct

                val relIdx = (t - ENTRY_WARMUP_BARS).toDouble() / totalTestableBars.coerceAtLeast(1)
                val split = when {
                    relIdx < 0.50 -> BacktestSplit.TRAINING
                    relIdx < 0.75 -> BacktestSplit.VALIDATION
                    else -> BacktestSplit.OUT_OF_SAMPLE
                }

                val (trendRegime, volRegime) = classifyBarRegime(entrySlice)
                val reportSnapshot = rawEval.explainableReport
                val adaptiveSnapshot = rawEval.adaptiveReport ?: reportSnapshot?.adaptiveReport
                val setupCat = reportSnapshot?.patternReport?.primaryConfirmedPattern?.kind?.label
                    ?: reportSnapshot?.entryTriggerType?.label
                    ?: "Breakout / Structure"
                val lRegime = reportSnapshot?.regimeReport?.regime ?: MarketRegime8.WEAK_TREND
                val chosenStrategy = adaptiveSnapshot?.selectedStrategy ?: if (!isShort) {
                    AdaptiveStrategyType.BULLISH_TREND_FOLLOWING
                } else {
                    AdaptiveStrategyType.BEARISH_TREND_FOLLOWING
                }
                val lifecycleStage = adaptiveSnapshot?.lifecycleReport?.stage ?: TrendLifecycleStage.ACTIVE_TREND
                val isReversalTrade = chosenStrategy == AdaptiveStrategyType.BULLISH_REVERSAL ||
                    chosenStrategy == AdaptiveStrategyType.BEARISH_REVERSAL

                trades += BacktestTrade(
                    symbol = symbol,
                    timeframe = effectiveEntryTf,
                    direction = stableEval.decision,
                    entryTimeMillis = fillCandle.openTime,
                    exitTimeMillis = rawEntry[exitIdx].closeTime,
                    entryPrice = execEntry,
                    exitPrice = exitPrice,
                    stopLoss = execSl,
                    takeProfit1 = execTp1,
                    takeProfit2 = execTp2,
                    confluenceScore = stableEval.confluenceScore,
                    netPnlUsd = netPnl,
                    rMultiple = rMult,
                    exitReason = exitReason,
                    regime = trendRegime,
                    volatilityRegime = volRegime,
                    split = split,
                    setupCategory = setupCat,
                    layeredRegime = lRegime,
                    strategyType = chosenStrategy,
                    lifecycleStage = lifecycleStage,
                    holdBars = (exitIdx - (t + 1) + 1).coerceAtLeast(1),
                    hitTp1Partial = hitTp1Partial,
                    lateEntryFlag = adaptiveSnapshot?.lateEntryDetected == true,
                    falseReversalFlag = isReversalTrade && netPnl <= 0.0
                )

                t = exitIdx + 1
                continue
            } else {
                val rawPlan = rawEval.netTradePlan
                val rawScore = rawEval.adaptiveReport?.strategyConfidence ?: rawEval.confluenceScore
                if (rawPlan != null &&
                    rawScore >= 75 &&
                    (rawEval.finalOutcome == FinalSignalOutcome.WAIT ||
                        rawEval.finalOutcome == FinalSignalOutcome.NO_TRADE) &&
                    (missedCandidates.isEmpty() || t - missedCandidates.last().barIdx >= 6)
                ) {
                    missedCandidates += MissedSetupCandidate(
                        barIdx = t,
                        isShort = rawPlan.direction == HighAccuracyDecision.CONFIRMED_SHORT,
                        entryPrice = rawPlan.entryPrice,
                        stopLoss = rawPlan.stopLoss,
                        tp1 = rawPlan.takeProfit1
                    )
                }
            }
            t++
        }

        // Evaluate missed valid setups deterministically post-loop without influencing execution
        val maxHoldBarsApprox = (maxHoldMillis / effectiveEntryTf.durationMillis.coerceAtLeast(1L))
            .toInt()
            .coerceIn(4, 96)
        var missedValidSetupCount = 0
        for (mc in missedCandidates) {
            val endBar = minOf(rawEntry.lastIndex, mc.barIdx + maxHoldBarsApprox)
            var hitTp1First = false
            for (k in (mc.barIdx + 1)..endBar) {
                val bar = rawEntry[k]
                if (!mc.isShort) {
                    if (bar.low <= mc.stopLoss) break
                    if (bar.high >= mc.tp1) {
                        hitTp1First = true
                        break
                    }
                } else {
                    if (bar.high >= mc.stopLoss) break
                    if (bar.low <= mc.tp1) {
                        hitTp1First = true
                        break
                    }
                }
            }
            if (hitTp1First) missedValidSetupCount++
        }

        val initialEq = config.accountEquityUsd.coerceAtLeast(100.0)
        val overallStats = computeSegmentStats("All Trades", trades)
        val longStats = computeSegmentStats("LONG", trades.filter { it.direction == HighAccuracyDecision.CONFIRMED_LONG })
        val shortStats = computeSegmentStats("SHORT", trades.filter { it.direction == HighAccuracyDecision.CONFIRMED_SHORT })

        val regimeStats = listOf(
            computeSegmentStats(BacktestRegime.BULL_MARKET.label, trades.filter { it.regime == BacktestRegime.BULL_MARKET }),
            computeSegmentStats(BacktestRegime.BEAR_MARKET.label, trades.filter { it.regime == BacktestRegime.BEAR_MARKET }),
            computeSegmentStats(BacktestRegime.SIDEWAYS_MARKET.label, trades.filter { it.regime == BacktestRegime.SIDEWAYS_MARKET }),
            computeSegmentStats(BacktestRegime.HIGH_VOLATILITY.label, trades.filter { it.volatilityRegime == BacktestRegime.HIGH_VOLATILITY }),
            computeSegmentStats(BacktestRegime.LOW_VOLATILITY.label, trades.filter { it.volatilityRegime == BacktestRegime.LOW_VOLATILITY })
        )

        val splitStats = BacktestSplit.entries.map { sp ->
            computeSegmentStats(sp.label, trades.filter { it.split == sp })
        }

        val tfStats = listOf(computeSegmentStats(effectiveEntryTf.label, trades))
        val oosTrades = trades.filter { it.split == BacktestSplit.OUT_OF_SAMPLE }
        val calibrationBuckets = buildCalibrationBuckets(oosTrades.ifEmpty { trades })
        val maxConsecLosses = computeMaxConsecutiveLosses(trades)
        val setupCategoryStats = trades
            .groupBy { it.setupCategory }
            .map { (cat, list) -> computeSegmentStats(cat, list) }
            .sortedByDescending { it.trades }
        val layeredRegimeStats = MarketRegime8.entries.map { r ->
            computeSegmentStats(r.label, trades.filter { it.layeredRegime == r })
        }
        val strategyStats = AdaptiveStrategyType.entries.map { st ->
            computeSegmentStats(st.label, trades.filter { it.strategyType == st })
        }
        val regimePerformanceReports = MarketRegime8.entries.map { r ->
            val rTrades = trades.filter { it.layeredRegime == r }
            buildRegimePerformanceReport(r, rTrades)
        }

        val avgHoldHours = if (trades.isNotEmpty()) {
            trades.map { (it.exitTimeMillis - it.entryTimeMillis).coerceAtLeast(0L) / 3_600_000.0 }.average()
        } else 0.0
        val lateEntryCount = trades.count { it.lateEntryFlag }
        val lateEntryRatePct = if (trades.isNotEmpty()) (lateEntryCount * 100.0) / trades.size else 0.0
        val reversalTrades = trades.filter {
            it.strategyType == AdaptiveStrategyType.BULLISH_REVERSAL ||
                it.strategyType == AdaptiveStrategyType.BEARISH_REVERSAL
        }
        val falseReversalCount = trades.count { it.falseReversalFlag }
        val falseReversalRatePct = if (reversalTrades.isNotEmpty()) {
            (falseReversalCount * 100.0) / reversalTrades.size
        } else 0.0
        val missedDenom = trades.size + missedValidSetupCount
        val missedValidSetupRatePct = if (missedDenom > 0) (missedValidSetupCount * 100.0) / missedDenom else 0.0

        val qualityDiagnostics = BacktestQualityDiagnostics(
            avgHoldHours = avgHoldHours,
            lateEntryCount = lateEntryCount,
            lateEntryRatePct = lateEntryRatePct,
            falseReversalCount = falseReversalCount,
            falseReversalRatePct = falseReversalRatePct,
            missedValidSetupCount = missedValidSetupCount,
            missedValidSetupRatePct = missedValidSetupRatePct,
            partialTp1HitCount = partialTp1HitCount,
            breakEvenMovedCount = breakEvenMovedCount,
            trailingStopExitCount = trailingStopExitCount
        )

        val walkForwardFolds = buildWalkForwardFolds(
            trades = trades,
            entryCandles = rawEntry,
            defaultThreshold = config.highAccuracyScoreThreshold
        )

        val netProfitUsd = equity - initialEq
        val netProfitPct = (netProfitUsd / initialEq) * 100.0

        return BacktestReport(
            symbol = symbol,
            timeframe = effectiveEntryTf,
            barsTested = rawEntry.size,
            startTimeMillis = rawEntry.first().openTime,
            endTimeMillis = rawEntry.last().closeTime,
            totalTrades = trades.size,
            winRatePct = overallStats.winRatePct,
            profitFactor = overallStats.profitFactor,
            netProfitUsd = netProfitUsd,
            netProfitPct = netProfitPct,
            expectancyUsd = if (trades.isNotEmpty()) netProfitUsd / trades.size else 0.0,
            expectancyR = overallStats.expectancyR,
            maxDrawdownUsd = maxDrawdownUsd,
            maxDrawdownPct = maxDrawdownPct,
            avgRMultiple = overallStats.avgRMultiple,
            longStats = longStats,
            shortStats = shortStats,
            regimeStats = regimeStats,
            splitStats = splitStats,
            timeframeStats = tfStats,
            calibrationBuckets = calibrationBuckets,
            trades = trades,
            maxConsecutiveLosses = maxConsecLosses,
            setupCategoryStats = setupCategoryStats,
            layeredRegimeStats = layeredRegimeStats,
            strategyStats = strategyStats,
            regimePerformanceReports = regimePerformanceReports,
            qualityDiagnostics = qualityDiagnostics,
            walkForwardFolds = walkForwardFolds
        )
    }

    private fun buildRegimePerformanceReport(
        regime: MarketRegime8,
        trades: List<BacktestTrade>
    ): RegimePerformanceReport {
        if (trades.isEmpty()) {
            return RegimePerformanceReport(
                regime = regime,
                trades = 0,
                winRatePct = 0.0,
                profitFactor = 0.0,
                expectancyR = 0.0,
                avgRMultiple = 0.0,
                netProfitUsd = 0.0,
                maxDrawdownPct = 0.0,
                avgHoldHours = 0.0,
                lateEntryRatePct = 0.0,
                falseReversalRatePct = 0.0
            )
        }
        val seg = computeSegmentStats(regime.label, trades)
        var simEq = 1000.0
        var peakEq = 1000.0
        var maxDdPct = 0.0
        for (tr in trades) {
            simEq = (simEq + tr.netPnlUsd).coerceAtLeast(1.0)
            if (simEq > peakEq) peakEq = simEq
            val dd = if (peakEq > 0.0) ((peakEq - simEq) / peakEq) * 100.0 else 0.0
            if (dd > maxDdPct) maxDdPct = dd
        }
        val avgHoldH = trades.map { (it.exitTimeMillis - it.entryTimeMillis).coerceAtLeast(0L) / 3_600_000.0 }.average()
        val lateRate = (trades.count { it.lateEntryFlag } * 100.0) / trades.size
        val revTrades = trades.filter {
            it.strategyType == AdaptiveStrategyType.BULLISH_REVERSAL ||
                it.strategyType == AdaptiveStrategyType.BEARISH_REVERSAL
        }
        val falseRevRate = if (revTrades.isNotEmpty()) {
            (trades.count { it.falseReversalFlag } * 100.0) / revTrades.size
        } else 0.0
        return RegimePerformanceReport(
            regime = regime,
            trades = seg.trades,
            winRatePct = seg.winRatePct,
            profitFactor = seg.profitFactor,
            expectancyR = seg.expectancyR,
            avgRMultiple = seg.avgRMultiple,
            netProfitUsd = seg.netProfitUsd,
            maxDrawdownPct = maxDdPct,
            avgHoldHours = avgHoldH,
            lateEntryRatePct = lateRate,
            falseReversalRatePct = falseRevRate
        )
    }

    private fun buildWalkForwardFolds(
        trades: List<BacktestTrade>,
        entryCandles: List<Candle>,
        defaultThreshold: Int
    ): List<WalkForwardFoldSummary> {
        if (entryCandles.size <= ENTRY_WARMUP_BARS + 20) return emptyList()
        val startMs = entryCandles[ENTRY_WARMUP_BARS].openTime
        val endMs = entryCandles.last().closeTime
        val spanMs = (endMs - startMs).coerceAtLeast(1L)
        val foldSpecs = listOf(
            Triple(0.00, 0.40, 0.60),
            Triple(0.20, 0.60, 0.80),
            Triple(0.40, 0.80, 1.00)
        )
        return foldSpecs.mapIndexed { idx, (trainStartFrac, splitFrac, oosEndFrac) ->
            val trainStartMs = startMs + (spanMs * trainStartFrac).toLong()
            val splitMs = startMs + (spanMs * splitFrac).toLong()
            val oosEndMs = startMs + (spanMs * oosEndFrac).toLong()
            val trainTrades = trades.filter { it.entryTimeMillis in trainStartMs until splitMs }
            val oosTrades = trades.filter { it.entryTimeMillis in splitMs..oosEndMs }
            val recommendedThreshold = listOf(75, 80, 85).maxByOrNull { th ->
                val filtered = trainTrades.filter { it.confluenceScore >= th }
                if (filtered.size >= 2) filtered.map { it.rMultiple }.average() else Double.NEGATIVE_INFINITY
            }?.takeIf { th -> trainTrades.count { it.confluenceScore >= th } >= 2 } ?: defaultThreshold

            val trainExp = if (trainTrades.isNotEmpty()) trainTrades.map { it.rMultiple }.average() else 0.0
            val oosExp = if (oosTrades.isNotEmpty()) oosTrades.map { it.rMultiple }.average() else 0.0
            val oosWr = if (oosTrades.isNotEmpty()) {
                (oosTrades.count { it.netPnlUsd > 0.0 } * 100.0) / oosTrades.size
            } else 0.0
            WalkForwardFoldSummary(
                foldIndex = idx + 1,
                trainTrades = trainTrades.size,
                oosTrades = oosTrades.size,
                trainExpectancyR = trainExp,
                oosExpectancyR = oosExp,
                oosWinRatePct = oosWr,
                recommendedThreshold = recommendedThreshold
            )
        }
    }

    fun runMultiSymbol(
        candlesBySymbolAndTf: Map<String, Map<Timeframe, List<Candle>>>,
        entryTimeframe: Timeframe = Timeframe.M15,
        config: BotConfig,
        fundingRatesBySymbol: Map<String, Double?> = emptyMap()
    ): MultiSymbolBacktestReport {
        val reports = candlesBySymbolAndTf.map { (sym, tfMap) ->
            run(
                symbol = sym,
                entryTimeframe = entryTimeframe,
                candlesByTimeframe = tfMap,
                config = config,
                fundingRate = fundingRatesBySymbol[sym]
            )
        }
        val allTrades = reports.flatMap { it.trades }.sortedBy { it.entryTimeMillis }
        val aggStats = computeSegmentStats("All Symbols", allTrades)
        val oosStats = computeSegmentStats(
            BacktestSplit.OUT_OF_SAMPLE.label,
            allTrades.filter { it.split == BacktestSplit.OUT_OF_SAMPLE }
        )
        val combinedRegimes = MarketRegime8.entries.map { r ->
            computeSegmentStats(r.label, allTrades.filter { it.layeredRegime == r })
        }
        val combinedPatterns = allTrades
            .groupBy { it.setupCategory }
            .map { (cat, list) -> computeSegmentStats(cat, list) }
            .sortedByDescending { it.trades }

        return MultiSymbolBacktestReport(
            entryTimeframe = reports.firstOrNull()?.timeframe ?: entryTimeframe,
            symbolReports = reports,
            totalSymbolsTested = reports.size,
            totalTrades = allTrades.size,
            aggregateWinRatePct = aggStats.winRatePct,
            aggregateProfitFactor = aggStats.profitFactor,
            aggregateNetProfitUsd = reports.sumOf { it.netProfitUsd },
            aggregateExpectancyR = aggStats.expectancyR,
            worstMaxDrawdownPct = reports.maxOfOrNull { it.maxDrawdownPct } ?: 0.0,
            maxConsecutiveLossesAcrossSymbols = reports.maxOfOrNull { it.maxConsecutiveLosses } ?: 0,
            combinedOosStats = oosStats,
            combinedRegimeStats = combinedRegimes,
            combinedPatternStats = combinedPatterns
        )
    }

    private fun computeMaxConsecutiveLosses(trades: List<BacktestTrade>): Int {
        var maxLosses = 0
        var current = 0
        for (t in trades) {
            if (t.netPnlUsd <= 0.0) {
                current++
                if (current > maxLosses) maxLosses = current
            } else {
                current = 0
            }
        }
        return maxLosses
    }

    private fun computeSegmentStats(label: String, trades: List<BacktestTrade>): BacktestSegmentStats {
        if (trades.isEmpty()) {
            return BacktestSegmentStats(label, 0, 0.0, 0.0, 0.0, 0.0, 0.0)
        }
        val wins = trades.filter { it.netPnlUsd > 0.0 }
        val losses = trades.filter { it.netPnlUsd <= 0.0 }
        val grossWin = wins.sumOf { it.netPnlUsd }
        val grossLoss = abs(losses.sumOf { it.netPnlUsd })
        val pf = when {
            grossLoss > 0.0 -> grossWin / grossLoss
            grossWin > 0.0 -> 99.9
            else -> 0.0
        }
        val winRate = (wins.size.toDouble() / trades.size) * 100.0
        val avgR = trades.map { it.rMultiple }.average()
        val netProfit = trades.sumOf { it.netPnlUsd }
        return BacktestSegmentStats(
            label = label,
            trades = trades.size,
            winRatePct = winRate,
            profitFactor = pf,
            netProfitUsd = netProfit,
            expectancyR = avgR,
            avgRMultiple = avgR
        )
    }

    private fun buildCalibrationBuckets(trades: List<BacktestTrade>): List<CalibrationBucket> {
        val ranges = listOf(70..79, 80..89, 90..100)
        return ranges.mapNotNull { r ->
            val bucketTrades = trades.filter { it.confluenceScore in r }
            if (bucketTrades.isEmpty()) null else {
                val wins = bucketTrades.count { it.netPnlUsd > 0.0 }
                // Beta(2,2) Laplace smoothing so small samples never claim 100% or 0%
                val smoothedPct = (((wins + 2.0) / (bucketTrades.size + 4.0)) * 100.0).roundToInt()
                CalibrationBucket(
                    minScore = r.first,
                    maxScore = r.last,
                    totalTrades = bucketTrades.size,
                    wins = wins,
                    calibratedProbabilityPct = smoothedPct
                )
            }
        }
    }

    private fun classifyBarRegime(entrySlice: List<Candle>): Pair<BacktestRegime, BacktestRegime> {
        val closes = entrySlice.map { it.close }
        val ema21 = TechnicalAnalyzer.computeEma(closes, 21).lastOrNull() ?: closes.last()
        val ema50 = TechnicalAnalyzer.computeEma(closes, 50).lastOrNull() ?: closes.last()
        val atr = TechnicalAnalyzer.computeAtr(entrySlice, 14).lastOrNull() ?: (closes.last() * 0.01)
        val atrPct = (atr / closes.last().coerceAtLeast(1e-9)) * 100.0
        val trendRegime = when {
            ema21 > ema50 * 1.002 && closes.last() > ema21 -> BacktestRegime.BULL_MARKET
            ema21 < ema50 * 0.998 && closes.last() < ema21 -> BacktestRegime.BEAR_MARKET
            else -> BacktestRegime.SIDEWAYS_MARKET
        }
        val volRegime = if (atrPct >= 0.75) BacktestRegime.HIGH_VOLATILITY else BacktestRegime.LOW_VOLATILITY
        return trendRegime to volRegime
    }

    /**
     * Causally aggregates finer candles into higher timeframe bars aligned to timeframe boundaries.
     * - Validates source timeframe <= target timeframe (returns empty if source is coarser than target
     *   or does not evenly divide target).
     * - Sorts & deduplicates chronologically so OHLCV open/close ordering is never corrupted.
     * - Excludes incomplete/partial leading or trailing windows and windows with missing constituent bars.
     */
    fun resampleCandles(
        source: List<Candle>,
        targetTf: Timeframe,
        sourceTf: Timeframe? = null
    ): List<Candle> {
        val cleaned = sanitizeAndSortCandles(source)
        if (cleaned.isEmpty()) return emptyList()

        val bucketMs = targetTf.durationMillis
        val sourceStepMs = sourceTf?.durationMillis ?: inferSourceStepMs(cleaned) ?: return emptyList()
        if (sourceStepMs <= 0L || sourceStepMs > bucketMs || bucketMs % sourceStepMs != 0L) {
            return emptyList()
        }
        if (sourceStepMs == bucketMs) {
            return cleaned
        }

        val expectedBars = (bucketMs / sourceStepMs).toInt().coerceAtLeast(1)
        val grouped = cleaned
            .groupBy { Math.floorDiv(it.openTime, bucketMs) * bucketMs }
            .toSortedMap()

        val result = ArrayList<Candle>(grouped.size)
        for ((bucketOpen, rawGroup) in grouped) {
            val group = rawGroup.sortedBy { it.openTime }
            if (group.size != expectedBars) continue

            // Ensure constituent bars cleanly step by sourceStepMs without gaps or clustered duplicates
            var contiguous = true
            for (i in 1 until group.size) {
                val delta = group[i].openTime - group[i - 1].openTime
                if (abs(delta - sourceStepMs) > STEP_TOLERANCE_MS) {
                    contiguous = false
                    break
                }
            }
            if (!contiguous) continue

            val first = group.first()
            val last = group.last()
            result += Candle(
                openTime = bucketOpen,
                open = first.open,
                high = group.maxOf { it.high },
                low = group.minOf { it.low },
                close = last.close,
                volume = group.sumOf { it.volume },
                closeTime = maxOf(bucketOpen + bucketMs - 1L, last.closeTime),
                quoteVolume = group.sumOf { it.quoteVolume },
                trades = group.sumOf { it.trades }
            )
        }
        return result
    }

    private fun sanitizeAndSortCandles(candles: List<Candle>): List<Candle> {
        if (candles.isEmpty()) return emptyList()
        val valid = candles.filter { c ->
            c.open.isFinite() && c.high.isFinite() && c.low.isFinite() && c.close.isFinite() &&
                c.volume.isFinite() && c.quoteVolume.isFinite() &&
                c.open > 0.0 && c.close > 0.0 && c.volume >= 0.0 &&
                c.closeTime >= c.openTime &&
                c.high >= maxOf(c.open, c.close) && c.low <= minOf(c.open, c.close)
        }
        if (valid.isEmpty()) return emptyList()
        return valid.sortedBy { it.openTime }.associateBy { it.openTime }.values.toList()
    }

    private fun inferSourceStepMs(sorted: List<Candle>): Long? {
        if (sorted.isEmpty()) return null

        val matchedSpanCounts = mutableMapOf<Long, Int>()
        for (c in sorted) {
            val span = c.closeTime - c.openTime + 1L
            val matchedTf = Timeframe.entries.firstOrNull { abs(it.durationMillis - span) <= STEP_TOLERANCE_MS }
            if (matchedTf != null) {
                matchedSpanCounts[matchedTf.durationMillis] = (matchedSpanCounts[matchedSpanCounts.keys.firstOrNull { it == matchedTf.durationMillis } ?: matchedTf.durationMillis] ?: 0) + 1
            }
        }
        val modeMatchedSpan = matchedSpanCounts.maxByOrNull { it.value }?.key

        var minDelta: Long? = null
        for (i in 1 until sorted.size) {
            val delta = sorted[i].openTime - sorted[i - 1].openTime
            if (delta > 0L && (minDelta == null || delta < minDelta)) {
                minDelta = delta
            }
        }
        val snappedMinDelta = minDelta?.let { d ->
            Timeframe.entries.firstOrNull { abs(it.durationMillis - d) <= STEP_TOLERANCE_MS }?.durationMillis ?: d
        }

        return when {
            modeMatchedSpan != null && snappedMinDelta != null -> minOf(modeMatchedSpan, snappedMinDelta)
            modeMatchedSpan != null -> modeMatchedSpan
            snappedMinDelta != null -> snappedMinDelta
            else -> {
                val singleSpan = sorted.first().closeTime - sorted.first().openTime + 1L
                singleSpan.takeIf { it > 0L }
            }
        }
    }

    private fun emptyReport(symbol: String, tf: Timeframe, candles: List<Candle>): BacktestReport {
        val zero = BacktestSegmentStats("N/A", 0, 0.0, 0.0, 0.0, 0.0, 0.0)
        return BacktestReport(
            symbol = symbol,
            timeframe = tf,
            barsTested = candles.size,
            startTimeMillis = candles.firstOrNull()?.openTime ?: 0L,
            endTimeMillis = candles.lastOrNull()?.closeTime ?: 0L,
            totalTrades = 0,
            winRatePct = 0.0,
            profitFactor = 0.0,
            netProfitUsd = 0.0,
            netProfitPct = 0.0,
            expectancyUsd = 0.0,
            expectancyR = 0.0,
            maxDrawdownUsd = 0.0,
            maxDrawdownPct = 0.0,
            avgRMultiple = 0.0,
            longStats = zero.copy(label = "LONG"),
            shortStats = zero.copy(label = "SHORT"),
            regimeStats = emptyList(),
            splitStats = emptyList(),
            timeframeStats = emptyList(),
            calibrationBuckets = emptyList(),
            trades = emptyList()
        )
    }
}
