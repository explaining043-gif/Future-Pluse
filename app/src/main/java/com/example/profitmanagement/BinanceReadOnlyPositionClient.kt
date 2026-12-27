package com.example.profitmanagement

import com.example.model.ExchangeExecutionRecord
import com.example.model.ExchangePositionSnapshot
import com.example.model.ExchangePositionSyncResult
import com.example.model.ProfitPositionSide
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * Isolated read-only Binance USDⓈ-M Futures environment descriptor for Position Tracking.
 * Contains strictly GET endpoints only — zero order placement or mutation code exists here.
 */
enum class ReadOnlyBinanceEnvironment(
    val code: String,
    val displayName: String,
    val baseUrl: String
) {
    DEMO(
        code = "BINANCE_DEMO",
        displayName = "Binance Demo",
        baseUrl = "https://demo-fapi.binance.com"
    ),
    TESTNET(
        code = "BINANCE_TESTNET",
        displayName = "Binance Testnet",
        baseUrl = "https://testnet.binancefuture.com"
    ),
    LIVE(
        code = "BINANCE_LIVE",
        displayName = "Binance Live",
        baseUrl = "https://fapi.binance.com"
    );

    companion object {
        fun fromExchangeType(type: String?): ReadOnlyBinanceEnvironment {
            return when (type?.uppercase(Locale.US)?.trim()) {
                "BINANCE_LIVE", "LIVE", "MAINNET" -> LIVE
                "BINANCE_TESTNET", "TESTNET" -> TESTNET
                "BINANCE_DEMO", "DEMO" -> DEMO
                else -> DEMO
            }
        }
    }
}

/**
 * Routes read-only position sync requests to Binance USDⓈ-M Futures or Bybit V5
 * based on the selected `exchangeType` prefix.
 */
class ExchangePositionRouter(
    private val bybitReader: ExchangePositionReader = BybitReadOnlyPositionClient(),
    private val binanceReader: ExchangePositionReader = BinanceReadOnlyPositionClient()
) : ExchangePositionReader {
    override suspend fun fetchLivePositions(
        apiKey: String,
        apiSecret: String,
        exchangeType: String,
        nowMillis: Long
    ): ExchangePositionSyncResult {
        return if (exchangeType.trim().uppercase(Locale.US).startsWith("BINANCE")) {
            binanceReader.fetchLivePositions(apiKey, apiSecret, exchangeType, nowMillis)
        } else {
            bybitReader.fetchLivePositions(apiKey, apiSecret, exchangeType, nowMillis)
        }
    }

    override suspend fun fetchRecentExecutions(
        apiKey: String,
        apiSecret: String,
        exchangeType: String,
        symbol: String
    ): List<ExchangeExecutionRecord> {
        return if (exchangeType.trim().uppercase(Locale.US).startsWith("BINANCE")) {
            binanceReader.fetchRecentExecutions(apiKey, apiSecret, exchangeType, symbol)
        } else {
            bybitReader.fetchRecentExecutions(apiKey, apiSecret, exchangeType, symbol)
        }
    }
}

/**
 * Strictly read-only (GET-only) Binance USDⓈ-M Futures position tracker.
 * Syncs server time to avoid -1021 timestamp errors, reads /fapi/v2/positionRisk,
 * and attaches existing SL/TP stop prices from /fapi/v1/openOrders.
 */
class BinanceReadOnlyPositionClient(
    private val customBaseUrl: String? = null
) : ExchangePositionReader {

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    override suspend fun fetchLivePositions(
        apiKey: String,
        apiSecret: String,
        exchangeType: String,
        nowMillis: Long
    ): ExchangePositionSyncResult {
        val cleanKey = apiKey.trim()
        val cleanSecret = apiSecret.trim()
        if (cleanKey.isBlank() || cleanSecret.isBlank()) {
            return ExchangePositionSyncResult(
                isConnected = false,
                hasCredentials = false,
                errorMessage = "Binance API key and secret are not configured.",
                syncedAtMillis = nowMillis
            )
        }

        val env = ReadOnlyBinanceEnvironment.fromExchangeType(exchangeType)
        val baseUrl = (customBaseUrl ?: env.baseUrl).trimEnd('/')

        return try {
            val timeOffsetMs = syncServerTimeOffsetMs(baseUrl, nowMillis)
            val timestamp = System.currentTimeMillis() + timeOffsetMs

            // Detect hedge vs one-way mode (non-fatal fallback)
            val isHedgeMode = runCatching {
                val modeBody = executeSignedGet(
                    baseUrl = baseUrl,
                    path = "/fapi/v1/positionSide/dual",
                    params = mapOf("recvWindow" to "10000", "timestamp" to timestamp.toString()),
                    apiKey = cleanKey,
                    apiSecret = cleanSecret
                )
                JSONObject(modeBody).optBoolean("dualSidePosition", false)
            }.getOrDefault(false)

            val posTimestamp = System.currentTimeMillis() + timeOffsetMs
            val posBody = executeSignedGet(
                baseUrl = baseUrl,
                path = "/fapi/v2/positionRisk",
                params = mapOf("recvWindow" to "10000", "timestamp" to posTimestamp.toString()),
                apiKey = cleanKey,
                apiSecret = cleanSecret
            )

            // Best-effort open orders for SL/TP discovery
            val openOrders = runCatching {
                val ordTs = System.currentTimeMillis() + timeOffsetMs
                val ordBody = executeSignedGet(
                    baseUrl = baseUrl,
                    path = "/fapi/v1/openOrders",
                    params = mapOf("recvWindow" to "10000", "timestamp" to ordTs.toString()),
                    apiKey = cleanKey,
                    apiSecret = cleanSecret
                )
                JSONArray(ordBody)
            }.getOrDefault(JSONArray())

            val rows = JSONArray(posBody)
            val mapped = parsePositionRiskRows(
                rows = rows,
                openOrders = openOrders,
                exchangeCode = env.code,
                isHedgeMode = isHedgeMode,
                nowMillis = nowMillis
            )

            ExchangePositionSyncResult(
                isConnected = true,
                hasCredentials = true,
                positions = mapped,
                closedPnlRecords = emptyList(),
                feeRateTakerPct = null,
                errorMessage = null,
                syncedAtMillis = nowMillis
            )
        } catch (e: BinanceApiException) {
            ExchangePositionSyncResult(
                isConnected = false,
                hasCredentials = true,
                errorMessage = diagnoseBinanceError(e.httpCode, e.binanceCode, e.binanceMsg, env),
                syncedAtMillis = nowMillis
            )
        } catch (e: Exception) {
            val friendly = when (e) {
                is java.net.UnknownHostException -> "Cannot resolve ${env.baseUrl} (DNS/offline/blocked)."
                is java.net.SocketTimeoutException -> "Timed out reaching ${env.displayName}."
                is javax.net.ssl.SSLException -> "TLS/SSL error reaching ${env.displayName}."
                else -> e.localizedMessage ?: "Failed to read ${env.displayName} positions."
            }
            ExchangePositionSyncResult(
                isConnected = false,
                hasCredentials = true,
                errorMessage = friendly,
                syncedAtMillis = nowMillis
            )
        }
    }

    private fun syncServerTimeOffsetMs(baseUrl: String, fallbackNowMs: Long): Long {
        val req = Request.Builder()
            .url("$baseUrl/fapi/v1/time")
            .get()
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use 0L
                val serverTime = JSONObject(resp.body?.string().orEmpty()).optLong("serverTime", 0L)
                if (serverTime > 0L) serverTime - fallbackNowMs else 0L
            }
        }.getOrDefault(0L)
    }

    private fun executeSignedGet(
        baseUrl: String,
        path: String,
        params: Map<String, String>,
        apiKey: String,
        apiSecret: String
    ): String {
        val queryString = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val signature = hmacSha256Hex(apiSecret, queryString)
        val url = "$baseUrl$path?$queryString&signature=$signature"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("X-MBX-APIKEY", apiKey)
            .build()

        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val parsed = runCatching { JSONObject(raw) }.getOrNull()
                val code = parsed?.optInt("code", 0) ?: 0
                val msg = parsed?.optString("msg").orEmpty().ifBlank { raw.take(180) }
                throw BinanceApiException(resp.code, code, msg)
            }
            return raw
        }
    }

    private class BinanceApiException(
        val httpCode: Int,
        val binanceCode: Int,
        val binanceMsg: String
    ) : RuntimeException("Binance HTTP $httpCode [$binanceCode]: $binanceMsg")

    companion object {
        fun parsePositionRiskRows(
            rows: JSONArray,
            openOrders: JSONArray,
            exchangeCode: String,
            isHedgeMode: Boolean,
            nowMillis: Long
        ): List<ExchangePositionSnapshot> {
            val slByKey = mutableMapOf<String, Double>()
            val tpByKey = mutableMapOf<String, Double>()

            for (i in 0 until openOrders.length()) {
                val o = openOrders.optJSONObject(i) ?: continue
                val sym = o.optString("symbol").trim().uppercase(Locale.US)
                val type = o.optString("type").trim().uppercase(Locale.US)
                val stopPrice = o.optString("stopPrice").toDoubleOrNull() ?: o.optDouble("stopPrice", 0.0)
                val posSide = o.optString("positionSide", "BOTH").trim().uppercase(Locale.US)
                if (sym.isBlank() || !stopPrice.isFinite() || stopPrice <= 0.0) continue
                val key = "$sym:$posSide"
                if (type == "STOP_MARKET" || type == "STOP") {
                    slByKey[key] = stopPrice
                } else if (type == "TAKE_PROFIT_MARKET" || type == "TAKE_PROFIT") {
                    tpByKey[key] = stopPrice
                }
            }

            val result = mutableListOf<ExchangePositionSnapshot>()
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val rawAmt = row.optString("positionAmt").toDoubleOrNull() ?: row.optDouble("positionAmt", 0.0)
                if (!rawAmt.isFinite() || abs(rawAmt) <= 0.0) continue
                val symbol = row.optString("symbol").trim().uppercase(Locale.US)
                if (symbol.isBlank()) continue

                val rawPosSide = row.optString("positionSide", "BOTH").trim().uppercase(Locale.US)
                val side = when (rawPosSide) {
                    "LONG" -> ProfitPositionSide.LONG
                    "SHORT" -> ProfitPositionSide.SHORT
                    else -> if (rawAmt >= 0.0) ProfitPositionSide.LONG else ProfitPositionSide.SHORT
                }
                val hedge = isHedgeMode || rawPosSide != "BOTH"
                val posIdx = if (hedge) (if (side == ProfitPositionSide.LONG) 1 else 2) else 0
                val size = abs(rawAmt)
                val entryPrice = (row.optString("entryPrice").toDoubleOrNull() ?: 0.0)
                    .takeIf { it.isFinite() && it > 0.0 } ?: continue
                val markPrice = (row.optString("markPrice").toDoubleOrNull() ?: entryPrice)
                    .takeIf { it.isFinite() && it > 0.0 } ?: entryPrice
                val liqPrice = row.optString("liquidationPrice").toDoubleOrNull()
                    ?.takeIf { it.isFinite() && it > 0.0 }
                val leverage = (row.optString("leverage").toDoubleOrNull() ?: 1.0)
                    .takeIf { it.isFinite() && it >= 1.0 } ?: 1.0
                val unrealised = row.optString("unRealizedProfit").toDoubleOrNull()
                    ?.takeIf { it.isFinite() } ?: 0.0
                val notional = abs(row.optString("notional").toDoubleOrNull() ?: (size * markPrice))
                    .takeIf { it.isFinite() } ?: (size * markPrice)
                val updated = row.optLong("updateTime", nowMillis).takeIf { it > 0L } ?: nowMillis
                val isIsolated = row.optString("marginType").equals("isolated", ignoreCase = true)

                val orderKey = "$symbol:$rawPosSide"
                val fallbackOrderKey = "$symbol:BOTH"
                val sl = slByKey[orderKey] ?: slByKey[fallbackOrderKey]
                val tp = tpByKey[orderKey] ?: tpByKey[fallbackOrderKey]

                result.add(
                    ExchangePositionSnapshot(
                        positionKey = "$exchangeCode:$symbol:$posIdx:${side.name}",
                        exchangeEnvironmentCode = exchangeCode,
                        symbol = symbol,
                        side = side,
                        positionIdx = posIdx,
                        size = size,
                        avgEntryPrice = entryPrice,
                        markPrice = markPrice,
                        lastPrice = markPrice,
                        liqPrice = liqPrice,
                        positionValueUsd = notional,
                        unrealisedPnlUsd = unrealised,
                        exchangeCurRealisedPnlUsd = 0.0,
                        exchangeCumRealisedPnlUsd = 0.0,
                        exchangeStopLoss = sl,
                        exchangeTakeProfit = tp,
                        exchangeTrailingStop = null,
                        leverage = leverage,
                        tradeMode = if (isIsolated) 1 else 0,
                        positionStatus = "Normal",
                        createdTimeMillis = updated,
                        updatedTimeMillis = updated,
                        fetchedAtMillis = nowMillis
                    )
                )
            }
            return result
        }

        fun diagnoseBinanceError(
            httpCode: Int,
            binanceCode: Int,
            rawMsg: String,
            env: ReadOnlyBinanceEnvironment
        ): String {
            return when (binanceCode) {
                -1021 -> "Binance [-1021]: Device clock out of sync with ${env.displayName}. Enable Automatic Date & Time."
                -1022 -> "Binance [-1022]: Signature mismatch — re-check your API Secret."
                -2015, -2014 -> "Binance [$binanceCode]: Invalid API key, IP restriction, or Futures permission missing on ${env.displayName} (${env.baseUrl}). Make sure your key matches Demo (demo-fapi.binance.com) vs Live."
                else -> "Binance ${env.displayName} HTTP $httpCode${if (binanceCode != 0) " [$binanceCode]" else ""}: $rawMsg"
            }
        }

        private fun hmacSha256Hex(secret: String, data: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
            val hash = mac.doFinal(data.toByteArray(StandardCharsets.UTF_8))
            return hash.joinToString("") { "%02x".format(it) }
        }
    }
}
