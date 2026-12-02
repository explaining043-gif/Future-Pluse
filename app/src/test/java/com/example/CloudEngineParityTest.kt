package com.example

import com.example.analysis.HighAccuracySignalEngine
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.MarketFeedSource
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CloudEngineParityTest {

    data class CandleJson(
        val openTime: Long,
        val open: Double,
        val high: Double,
        val low: Double,
        val close: Double,
        val volume: Double,
        val closeTime: Long,
        val quoteVolume: Double = 0.0,
        val trades: Long = 0L
    ) {
        fun toModel() = Candle(
            openTime = openTime,
            open = open,
            high = high,
            low = low,
            close = close,
            volume = volume,
            closeTime = closeTime,
            quoteVolume = quoteVolume,
            trades = trades
        )
    }

    data class FixtureJson(
        val symbol: String,
        val nowMs: Long,
        val fundingRate: Double,
        @Json(name = "15m") val m15: List<CandleJson>,
        @Json(name = "1h") val h1: List<CandleJson>,
        @Json(name = "4h") val h4: List<CandleJson>,
        @Json(name = "1d") val d1: List<CandleJson>
    )

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val adapter = moshi.adapter(FixtureJson::class.java)

    private fun locateFixture(name: String): File {
        val candidates = listOf(
            File("scripts/fixtures/$name"),
            File("../scripts/fixtures/$name"),
            File("../../scripts/fixtures/$name")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Fixture not found: $name (cwd=${File(".").absolutePath})")
    }

    @Test
    fun xanusdtHistorical0915_kotlinDiagnosticBaseline() {
        val fixture = adapter.fromJson(locateFixture("xanusdt_0915.json").readText())
            ?: error("Failed to parse xanusdt_0915.json")
        val c15m = fixture.m15.map { it.toModel() }
        val c1h = fixture.h1.map { it.toModel() }
        val c4h = fixture.h4.map { it.toModel() }
        val c1d = fixture.d1.map { it.toModel() }

        val eval = HighAccuracySignalEngine.evaluate(
            symbol = fixture.symbol,
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.M15 to c15m,
                Timeframe.H1 to c1h,
                Timeframe.H4 to c4h,
                Timeframe.D1 to c1d
            ),
            ticker = TickerSnapshot(
                symbol = fixture.symbol,
                lastPrice = c15m.last().close,
                priceChangePercent24h = 10.0,
                high24h = c15m.maxOf { it.high },
                low24h = c15m.minOf { it.low },
                volume24h = c15m.sumOf { it.volume },
                quoteVolume24h = c15m.sumOf { it.quoteVolume },
                markPrice = c15m.last().close,
                fundingRate = fixture.fundingRate,
                nextFundingTime = null,
                openInterest = null,
                feedSource = MarketFeedSource.BINANCE_FUTURES
            ),
            config = BotConfig(highAccuracyScoreThreshold = 80),
            nowMillis = fixture.nowMs,
            allowStaleHistorical = false
        )

        println("KT DECISION=${eval.decision} OUTCOME=${eval.finalOutcome} SCORE=${eval.confluenceScore}/${eval.scoreThreshold} QUALITY=${eval.signalQuality}")
        println("KT REGIME=${eval.explainableReport?.regimeReport?.regime} REJECTIONS=${eval.rejectionReasons}")
        println("KT GATES=${eval.gates.joinToString(" | ") { "${it.gateNumber}:${if (it.passed) "PASS" else "FAIL"}(${it.reason})" }}")
        println("KT CATEGORIES=${eval.categoryScores.joinToString { "${it.category}=${it.score}/${it.maxScore}" }}")
        println("KT PENALTIES=${eval.explainableReport?.scoreBreakdown?.penalties?.joinToString { "${it.code}:${it.pointsDeducted}" }}")
        println("KT HARD_REJECT=${eval.explainableReport?.scoreBreakdown?.hardRejections}")
        println("KT TIMING=${eval.institutionalAnalysis?.smartEntryTiming?.timingState} EQ=${eval.institutionalAnalysis?.smartEntryTiming?.entryQualityScore}")
        println("KT REVERSAL=${eval.institutionalAnalysis?.trendReversal?.let { "${it.reversalRiskScore}/100 inv=${it.invalidationTriggered} reason=${it.invalidationReason} factors=${it.exhaustionFactors.map { f -> f.factorName }}" }}")
        println("KT OBSTACLE=${eval.obstacleAssessment?.passed} ${eval.obstacleAssessment?.reason}")
        println("KT PLAN=${eval.netTradePlan?.let { "entry=${it.entryPrice} sl=${it.stopLoss} tp1=${it.takeProfit1} tp2=${it.takeProfit2} rr1=${it.netRiskRewardTp1} rr2=${it.netRiskRewardTp2}" }}")
        println("KT MTF=${eval.mtfStatuses.entries.joinToString { (tf, s) -> "${tf.label}:${s.trend}/${s.marketStructure}/rsi=${"%.2f".format(s.rsi14)}/adx=${"%.2f".format(s.adx14)}" }}")

        assertTrue(eval.gates.size == 10)
    }
}
