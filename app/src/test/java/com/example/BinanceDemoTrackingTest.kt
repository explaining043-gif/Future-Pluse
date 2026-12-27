package com.example

import com.example.model.ProfitPositionSide
import com.example.profitmanagement.BinanceReadOnlyPositionClient
import com.example.profitmanagement.ReadOnlyBinanceEnvironment
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BinanceDemoTrackingTest {

    @Test
    fun binanceEnvironmentsResolveToOfficialEndpoints() {
        assertEquals("https://demo-fapi.binance.com", ReadOnlyBinanceEnvironment.fromExchangeType("BINANCE_DEMO").baseUrl)
        assertEquals("https://testnet.binancefuture.com", ReadOnlyBinanceEnvironment.fromExchangeType("BINANCE_TESTNET").baseUrl)
        assertEquals("https://fapi.binance.com", ReadOnlyBinanceEnvironment.fromExchangeType("BINANCE_LIVE").baseUrl)
    }

    @Test
    fun parsePositionRiskRowsExtractsOpenPositionsAndSlTpOrders() {
        val rows = JSONArray()
            .put(
                JSONObject()
                    .put("symbol", "BTCUSDT")
                    .put("positionSide", "BOTH")
                    .put("positionAmt", "0.25")
                    .put("entryPrice", "95000")
                    .put("markPrice", "96200")
                    .put("liquidationPrice", "85000")
                    .put("leverage", "10")
                    .put("unRealizedProfit", "300.0")
                    .put("marginType", "isolated")
                    .put("updateTime", 1700000000000L)
            )
            .put(
                JSONObject()
                    .put("symbol", "ETHUSDT")
                    .put("positionSide", "SHORT")
                    .put("positionAmt", "-1.5")
                    .put("entryPrice", "3200")
                    .put("markPrice", "3150")
                    .put("leverage", "5")
                    .put("unRealizedProfit", "75.0")
            )
            .put(
                JSONObject()
                    .put("symbol", "SOLUSDT")
                    .put("positionSide", "BOTH")
                    .put("positionAmt", "0")
                    .put("entryPrice", "150")
            )

        val openOrders = JSONArray()
            .put(
                JSONObject()
                    .put("symbol", "BTCUSDT")
                    .put("positionSide", "BOTH")
                    .put("type", "STOP_MARKET")
                    .put("stopPrice", "93500")
            )
            .put(
                JSONObject()
                    .put("symbol", "BTCUSDT")
                    .put("positionSide", "BOTH")
                    .put("type", "TAKE_PROFIT_MARKET")
                    .put("stopPrice", "99000")
            )

        val parsed = BinanceReadOnlyPositionClient.parsePositionRiskRows(
            rows = rows,
            openOrders = openOrders,
            exchangeCode = "BINANCE_DEMO",
            isHedgeMode = false,
            nowMillis = 1700000001000L
        )

        assertEquals(2, parsed.size)

        val btc = parsed[0]
        assertEquals("BINANCE_DEMO", btc.exchangeEnvironmentCode)
        assertEquals("BTCUSDT", btc.symbol)
        assertEquals(ProfitPositionSide.LONG, btc.side)
        assertEquals(0.25, btc.size, 1e-6)
        assertEquals(93500.0, btc.exchangeStopLoss ?: 0.0, 1e-6)
        assertEquals(99000.0, btc.exchangeTakeProfit ?: 0.0, 1e-6)
        assertEquals(1, btc.tradeMode)

        val eth = parsed[1]
        assertEquals("ETHUSDT", eth.symbol)
        assertEquals(ProfitPositionSide.SHORT, eth.side)
        assertEquals(2, eth.positionIdx)
        assertEquals(1.5, eth.size, 1e-6)
    }

    @Test
    fun diagnosticMentionsDemoEndpointForAuthErrors() {
        val msg = BinanceReadOnlyPositionClient.diagnoseBinanceError(
            httpCode = 401,
            binanceCode = -2015,
            rawMsg = "Invalid API-key, IP, or permissions for action.",
            env = ReadOnlyBinanceEnvironment.DEMO
        )
        assertTrue(msg.contains("demo-fapi.binance.com"))
    }
}
