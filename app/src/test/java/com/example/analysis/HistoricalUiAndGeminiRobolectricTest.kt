package com.example.analysis

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.model.AnalysisMode
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.CandlePatternType
import com.example.model.ChartAnalysis
import com.example.model.DirectionalBias
import com.example.model.FinalSignalOutcome
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracyEvaluation
import com.example.model.HighAccuracySignalState
import com.example.model.HistoricalCandlestickStats
import com.example.model.HistoricalElliottWaveStats
import com.example.model.HistoricalEvidenceImpact
import com.example.model.HistoricalIntelligenceReport
import com.example.model.HistoricalOutcomeStats
import com.example.model.HistoricalPatternMatch
import com.example.model.HistoricalReliabilityLevel
import com.example.model.HistoricalSimilarityReport
import com.example.model.HistoricalTrendLifecycleStats
import com.example.model.MarketFeedSource
import com.example.model.MarketRegime8
import com.example.model.MarketStructureState
import com.example.model.NetTradePlan
import com.example.model.PriceActionSetup
import com.example.model.SignalQuality
import com.example.model.SrReactionType
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TrendBias
import com.example.model.TrendLifecycleStage
import com.example.ui.components.HistoricalIntelligenceCard
import com.example.ui.theme.FuturesPulseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HistoricalUiAndGeminiRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun buildClosedCandles(count: Int, nowMillis: Long): List<Candle> {
        val step = Timeframe.M15.durationMillis
        val firstOpen = nowMillis - (count + 2L) * step
        var price = 65_000.0
        return (0 until count).map { i ->
            val openTime = firstOpen + i * step
            val open = price
            val close = open * (1.0 + if (i % 5 == 0) -0.0015 else 0.0022)
            price = close
            Candle(
                openTime = openTime,
                open = open,
                high = maxOf(open, close) * 1.002,
                low = minOf(open, close) * 0.998,
                close = close,
                volume = 2000.0,
                closeTime = openTime + step - 1L,
                quoteVolume = 2000.0 * close,
                trades = 300L
            )
        }
    }

    private fun sampleReport(
        reliability: HistoricalReliabilityLevel,
        nowMillis: Long = 1_750_000_000_000L
    ): HistoricalIntelligenceReport {
        val isInsuff = reliability == HistoricalReliabilityLevel.INSUFFICIENT_DATA
        return HistoricalIntelligenceReport(
            symbol = "BTCUSDT",
            timeframe = "15m",
            earliestDataAvailableMs = nowMillis - 45L * 86_400_000L,
            latestSynchronizedAtMs = nowMillis,
            totalHistoricalCandles = if (isInsuff) 28 else 2400,
            coverageDays = if (isInsuff) 1 else 45,
            dataCompletenessPct = if (isInsuff) 60.0 else 99.4,
            trendContext = DirectionalBias.BULLISH,
            patternSimilarity = HistoricalSimilarityReport(
                symbol = "BTCUSDT",
                timeframe = "15m",
                queryCandleTime = nowMillis,
                matchesFoundCount = if (isInsuff) 0 else 18,
                avgSimilarityScore = if (isInsuff) 0.0 else 0.87,
                bullishContinuationProbabilityPct = if (isInsuff) 0.0 else 66.7,
                bearishContinuationProbabilityPct = if (isInsuff) 0.0 else 16.7,
                reversalProbabilityPct = if (isInsuff) 0.0 else 16.6,
                avgMfePct = if (isInsuff) 0.0 else 2.8,
                avgMaePct = if (isInsuff) 0.0 else 0.9,
                expectedRewardToRisk = if (isInsuff) 0.0 else 2.15,
                tp1HitRatePct = if (isInsuff) 0.0 else 72.2,
                tp2HitRatePct = if (isInsuff) 0.0 else 44.4,
                slHitRatePct = if (isInsuff) 0.0 else 27.8,
                medianBarsToOutcome = if (isInsuff) 0 else 11,
                sampleSize = if (isInsuff) 0 else 18,
                confidenceIntervalMarginPct = if (isInsuff) 0.0 else 21.8,
                evidenceReliability = reliability,
                summary = if (isInsuff) "Insufficient data" else "18 verified historical analog matches.",
                topMatches = if (isInsuff) emptyList() else listOf(
                    HistoricalPatternMatch(
                        matchedCandleTime = nowMillis - 10L * 86_400_000L,
                        matchedClosePrice = 64_120.0,
                        similarityScore = 0.91,
                        regime = MarketRegime8.STRONG_BULLISH_TREND,
                        lifecycleStage = TrendLifecycleStage.ACTIVE_TREND,
                        candlePattern = "BULLISH_ENGULFING",
                        structureState = MarketStructureState.UPTREND_HH_HL,
                        subsequentMfePct = 3.2,
                        subsequentMaePct = 0.7,
                        subsequentReturnPct = 2.45,
                        tp1Hit = true,
                        slHit = false,
                        barsToOutcome = 9,
                        isContinuation = true,
                        isReversal = false
                    )
                ),
                insufficientData = isInsuff
            ),
            candlestickIntelligence = if (isInsuff) null else HistoricalCandlestickStats(
                patternName = "BULLISH_ENGULFING",
                occurrencesCount = 24,
                bullishWinRatePct = 62.5,
                bearishWinRatePct = 37.5,
                continuationRatePct = 70.0,
                reversalRatePct = 30.0,
                avgMfePct = 2.6,
                avgMaePct = 1.0,
                avgBarsHeld = 10,
                volumeConfirmationAdvantagePct = 9.4,
                structuralConfluenceAdvantagePct = 6.2,
                reliability = HistoricalReliabilityLevel.HIGH
            ),
            elliottWaveIntelligence = if (isInsuff) null else HistoricalElliottWaveStats(
                currentWaveLabel = "Wave 3 Impulse",
                historicalCompletionRatePct = 68.0,
                avgExtensionRatio = 1.62,
                invalidationRatePct = 18.0,
                typicalRetracementFib = 0.50,
                sampleCount = 15,
                structuralConfidencePct = 78
            ),
            trendLifecycleIntelligence = if (isInsuff) null else HistoricalTrendLifecycleStats(
                currentStage = TrendLifecycleStage.ACTIVE_TREND,
                avgStageDurationBars = 22,
                exhaustionProgressionProbabilityPct = 24.0,
                freshContinuationProbabilityPct = 76.0,
                typicalAtrExtensionAtExhaustion = 3.6,
                historicalChochFollowthroughPct = 61.0,
                historicalSampleCount = 14
            ),
            outcomeValidation = if (isInsuff) null else HistoricalOutcomeStats(
                totalTradesAnalyzed = 94,
                winRatePct = 58.5,
                profitFactor = 1.68,
                expectancyR = 0.34,
                maxDrawdownPct = 9.2,
                avgFavorableExcursionR = 2.1,
                avgAdverseExcursionR = 0.85,
                tp1AchievementPct = 70.2,
                tp2AchievementPct = 42.6,
                tp3AchievementPct = 19.1,
                slHitPct = 29.8,
                medianBarsHeld = 12,
                walkForwardSharpeRatio = 1.85,
                ambiguousSameCandleCount = 2,
                breakevenCount = 11,
                sortinoRatio = 2.40,
                walkForwardOosWinRatePct = 57.1,
                walkForwardOosExpectancyR = 0.29,
                netCostAdjustmentPct = 0.14,
                liquidationEventsCount = 0,
                insufficientData = false
            ),
            evidenceReliability = reliability,
            summary = if (isInsuff) {
                "Insufficient historical data (28/50 valid closed candles, 0 gap(s))."
            } else {
                "Historical Intelligence [LIVE_BINANCE_FUTURES]: 2400 validated candles (45 d span, 99.4% completeness)."
            },
            signalInfluenceSummary = if (isInsuff) {
                "No historical evidence adjustments applied due to insufficient history."
            } else {
                "Empirical Evidence: 66.7% continuation probability."
            },
            dataProvenance = "LIVE_BINANCE_FUTURES",
            corruptCandlesFiltered = 2,
            unclosedCandlesDropped = 1,
            gapsDetectedCount = 0
        )
    }

    private fun buildChartAnalysisWithEvaluation(
        nowMillis: Long,
        decision: HighAccuracyDecision,
        outcome: FinalSignalOutcome,
        plan: NetTradePlan?,
        historicalReport: HistoricalIntelligenceReport
    ): ChartAnalysis {
        val candles = buildClosedCandles(60, nowMillis)
        val price = candles.last().close
        val ticker = TickerSnapshot(
            symbol = "BTCUSDT",
            lastPrice = price,
            priceChangePercent24h = 2.1,
            high24h = price * 1.02,
            low24h = price * 0.98,
            volume24h = 50_000.0,
            quoteVolume24h = 3_250_000_000.0,
            markPrice = price,
            fundingRate = 0.0001,
            nextFundingTime = null,
            openInterest = 40_000.0,
            feedSource = MarketFeedSource.BINANCE_FUTURES
        )
        val baseAnalysis = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = ticker,
            candles = candles,
            config = BotConfig(),
            nowMillis = nowMillis,
            allowStaleHistorical = false
        )
        val highAcc = HighAccuracyEvaluation(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            mode = AnalysisMode.HIGH_ACCURACY,
            decision = decision,
            signalState = if (decision == HighAccuracyDecision.NO_TRADE) HighAccuracySignalState.PENDING else HighAccuracySignalState.CONFIRMED,
            confluenceScore = 82,
            scoreThreshold = 75,
            signalQuality = SignalQuality.HIGH,
            calibratedWinProbabilityPct = 62,
            calibrationSampleNote = "Verified sample",
            categoryScores = emptyList(),
            mtfStatuses = emptyMap(),
            priceAction = PriceActionSetup(
                confirmedBreakout = com.example.model.BreakoutDirection.BULLISH,
                breakoutRetest = com.example.model.BreakoutDirection.NONE,
                structure = MarketStructureState.UPTREND_HH_HL,
                candlePattern = CandlePatternType.BULLISH_ENGULFING,
                srReaction = SrReactionType.SUPPORT_BOUNCE,
                swingHighs = listOf(price * 1.01),
                swingLows = listOf(price * 0.99),
                details = listOf("Bullish structure")
            ),
            gates = emptyList(),
            rejectionReasons = emptyList(),
            netTradePlan = plan,
            candleConfirmationTimeMillis = candles.last().closeTime,
            expiresAtMillis = nowMillis + 3_600_000L,
            adx14 = 26.0,
            bbWidthPct = 2.8,
            volumeRatio = 1.4,
            evaluatedAtMillis = nowMillis,
            finalOutcome = outcome,
            historicalIntelligence = historicalReport,
            historicalEvidenceImpact = HistoricalEvidenceProvider.evaluateImpact(historicalReport, candidateIsShort = false)
        )
        return baseAnalysis.copy(
            highAccuracy = highAcc,
            historicalIntelligence = historicalReport
        )
    }

    @Test
    fun geminiPromptSeparatesSectionsAndMarksInsufficientHistory() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val client = GeminiInstitutionalAiClient(context)
        val now = 1_750_000_000_000L

        val insuffReport = sampleReport(HistoricalReliabilityLevel.INSUFFICIENT_DATA, now)
        val analysisInsuff = buildChartAnalysisWithEvaluation(
            nowMillis = now,
            decision = HighAccuracyDecision.NO_TRADE,
            outcome = FinalSignalOutcome.WAIT,
            plan = null,
            historicalReport = insuffReport
        )
        val promptInsuff = client.buildCompactPrompt(analysisInsuff)
        assertTrue(promptInsuff.contains("[SECTION 1: LIVE QUANTITATIVE FACTS]"))
        assertTrue(promptInsuff.contains("[SECTION 2: VERIFIED HISTORICAL EVIDENCE (NOT LIVE PRICE)]"))
        assertTrue(promptInsuff.contains("[SECTION 3: PROBABILISTIC FORECAST MANDATE"))
        assertTrue(promptInsuff.contains("HistoricalEvidence: INSUFFICIENT_DATA"))

        val highReport = sampleReport(HistoricalReliabilityLevel.HIGH, now)
        val analysisHigh = buildChartAnalysisWithEvaluation(
            nowMillis = now,
            decision = HighAccuracyDecision.CONFIRMED_LONG,
            outcome = FinalSignalOutcome.CONFIRMED_LONG,
            plan = null,
            historicalReport = highReport
        )
        val promptHigh = client.buildCompactPrompt(analysisHigh)
        assertTrue(promptHigh.contains("HistoricalDataset: Reliability=HIGH"))
        assertTrue(promptHigh.contains("PatternSimilarity: Matches=18 (95% CI ±21.80%)"))
        assertTrue(promptHigh.contains("WalkForwardOutcomes: Trades=94 | NetWR=58.50%"))
    }

    @Test
    fun geminiParseBriefingJson_enforcesRiskFirewallAndWaitVeto() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val client = GeminiInstitutionalAiClient(context)
        val now = 1_750_000_000_000L
        val highReport = sampleReport(HistoricalReliabilityLevel.HIGH, now)
        val entry = 70_000.0

        val badPlan = NetTradePlan(
            direction = HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = entry,
            stopLoss = 69_000.0,
            takeProfit1 = 70_800.0,
            takeProfit2 = 72_000.0,
            takeProfit3 = 73_500.0,
            positionSizeUnits = 0.1,
            notionalUsd = 7_000.0,
            requiredMarginUsd = 700.0,
            estLiquidationPrice = 63_000.0,
            estLiquidationDistancePct = 10.0,
            grossRiskRewardTp1 = 0.8,
            grossRiskRewardTp2 = 2.0,
            netRiskRewardTp1 = 0.65,
            netRiskRewardTp2 = 1.8,
            roundTripFeeAndSlippagePct = 0.16,
            estimatedFundingCostPct = 0.01,
            netRiskDollar = 100.0
        )
        val analysisBadPlan = buildChartAnalysisWithEvaluation(
            nowMillis = now,
            decision = HighAccuracyDecision.CONFIRMED_LONG,
            outcome = FinalSignalOutcome.CONFIRMED_LONG,
            plan = badPlan,
            historicalReport = highReport
        )

        val approveJson = """
            {
              "finalDecision": "APPROVE",
              "preferredAction": "EXECUTE_CONFIRMED_SETUP",
              "marketBias": "BULLISH",
              "reasoning": "Test approval"
            }
        """.trimIndent()

        val parsedVetoed = client.parseBriefingJson(approveJson, analysisBadPlan, "gemini-4-hydrogen", now)
        assertEquals("REJECT", parsedVetoed.summary.finalDecision)
        assertEquals("SKIP_TRADE", parsedVetoed.summary.preferredAction)
        assertEquals("SIGNAL INVALIDATED", parsedVetoed.summary.aiDisplayStatus)
        assertFalse(parsedVetoed.isSignalConfirmed)
        assertTrue(parsedVetoed.summary.reasonCodes?.contains("HARD_SAFETY_VETO") == true)

        val waitAnalysis = buildChartAnalysisWithEvaluation(
            nowMillis = now,
            decision = HighAccuracyDecision.NO_TRADE,
            outcome = FinalSignalOutcome.WAIT,
            plan = null,
            historicalReport = highReport
        )
        val parsedWait = client.parseBriefingJson(approveJson, waitAnalysis, "gemini-4-hydrogen", now)
        assertEquals("WAIT", parsedWait.summary.finalDecision)
        assertEquals("WAIT_FOR_CONFIRMATION", parsedWait.summary.preferredAction)
        assertFalse(parsedWait.isSignalConfirmed)

        val fallback = client.generateLocalFallbackBriefing(waitAnalysis, IllegalStateException("offline"))
        assertEquals("WAIT", fallback.summary.finalDecision)
        assertFalse(fallback.isSignalConfirmed)
    }

    @Test
    fun historicalIntelligenceCard_rendersInsufficientStateHonestly() {
        val insuffReport = sampleReport(HistoricalReliabilityLevel.INSUFFICIENT_DATA)
        composeRule.setContent {
            FuturesPulseTheme {
                HistoricalIntelligenceCard(report = insuffReport)
            }
        }

        composeRule.onNodeWithTag("historical_intelligence_card").assertIsDisplayed()
        composeRule.onNodeWithTag("historical_reliability_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("historical_insufficient_banner").assertIsDisplayed()
        composeRule.onNodeWithText("INSUFFICIENT HISTORICAL DATA").assertIsDisplayed()
    }

    @Test
    fun historicalIntelligenceCard_rendersHighEvidenceAndExpandsDeepAudit() {
        val highReport = sampleReport(HistoricalReliabilityLevel.HIGH)
        val impact = HistoricalEvidenceImpact(
            available = true,
            evidenceReliability = HistoricalReliabilityLevel.HIGH,
            scoreAdjustment = 2.5,
            confidenceAdjustment = 2,
            riskCautionFlag = true,
            continuationProbabilityPct = 66.7,
            reversalProbabilityPct = 16.6,
            historicalWinRatePct = 58.5,
            sampleSize = 94,
            explanation = "Verified sample"
        )

        composeRule.setContent {
            FuturesPulseTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    HistoricalIntelligenceCard(
                        report = highReport,
                        evidenceImpact = impact
                    )
                }
            }
        }

        composeRule.onNodeWithTag("historical_intelligence_card").assertIsDisplayed()
        composeRule.onNodeWithTag("historical_reliability_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("historical_provenance_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("historical_modifier_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("historical_caution_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("historical_integrity_strip").assertIsDisplayed()
        composeRule.onNodeWithText("HIGH").assertIsDisplayed()

        composeRule.onNodeWithTag("historical_expand_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Causal Walk-Forward Validation (94 Trades)").performScrollTo().assertIsDisplayed()
    }
}
