package com.example.profitmanagement

import com.example.data.BybitEnvironment
import com.example.data.BybitTradingApiClient
import com.example.data.ExchangeOrderStatus
import com.example.model.ConfirmationActionType
import com.example.model.ProfitConfirmationStatus
import com.example.model.ExchangePositionSnapshot
import com.example.model.ExecutionAuditRecord
import com.example.model.InstrumentTradingRules
import com.example.model.PendingConfirmationRecommendation
import com.example.model.ProfitPositionSide
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.delay
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import okio.Buffer
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Query
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

data class BybitV5Envelope<T>(
    @Json(name = "retCode") val retCode: Int = 0,
    @Json(name = "retMsg") val retMsg: String? = null,
    @Json(name = "result") val result: T? = null,
    @Json(name = "time") val time: Long? = null
)

data class BybitInstrumentsInfoResult(
    @Json(name = "category") val category: String? = null,
    @Json(name = "list") val list: List<BybitInstrumentDto>? = null
)

data class BybitInstrumentDto(
    @Json(name = "symbol") val symbol: String? = null,
    @Json(name = "priceFilter") val priceFilter: BybitPriceFilterDto? = null,
    @Json(name = "lotSizeFilter") val lotSizeFilter: BybitLotSizeFilterDto? = null
)

data class BybitPriceFilterDto(
    @Json(name = "tickSize") val tickSize: String? = null
)

data class BybitLotSizeFilterDto(
    @Json(name = "qtyStep") val qtyStep: String? = null,
    @Json(name = "minOrderQty") val minOrderQty: String? = null,
    @Json(name = "maxOrderQty") val maxOrderQty: String? = null
)

data class BybitCreateOrderV5Request(
    @Json(name = "category") val category: String = "linear",
    @Json(name = "symbol") val symbol: String,
    @Json(name = "side") val side: String,
    @Json(name = "orderType") val orderType: String = "Market",
    @Json(name = "qty") val qty: String,
    @Json(name = "positionIdx") val positionIdx: Int = 0,
    @Json(name = "reduceOnly") val reduceOnly: Boolean = true,
    @Json(name = "closeOnTrigger") val closeOnTrigger: Boolean = false,
    @Json(name = "orderLinkId") val orderLinkId: String
)

data class BybitCreateOrderV5Result(
    @Json(name = "orderId") val orderId: String? = null,
    @Json(name = "orderLinkId") val orderLinkId: String? = null
)

data class BybitTradingStopV5Request(
    @Json(name = "category") val category: String = "linear",
    @Json(name = "symbol") val symbol: String,
    @Json(name = "positionIdx") val positionIdx: Int = 0,
    @Json(name = "stopLoss") val stopLoss: String,
    @Json(name = "tpslMode") val tpslMode: String = "Full",
    @Json(name = "slTriggerBy") val slTriggerBy: String = "MarkPrice"
)

data class BybitOrderStatusListResult(
    @Json(name = "category") val category: String? = null,
    @Json(name = "list") val list: List<BybitOrderStatusDto>? = null
)

data class BybitOrderStatusDto(
    @Json(name = "orderId") val orderId: String? = null,
    @Json(name = "orderLinkId") val orderLinkId: String? = null,
    @Json(name = "symbol") val symbol: String? = null,
    @Json(name = "orderStatus") val orderStatus: String? = null,
    @Json(name = "qty") val qty: String? = null,
    @Json(name = "cumExecQty") val cumExecQty: String? = null,
    @Json(name = "avgPrice") val avgPrice: String? = null,
    @Json(name = "cumExecValue") val cumExecValue: String? = null,
    @Json(name = "cumExecFee") val cumExecFee: String? = null,
    @Json(name = "rejectReason") val rejectReason: String? = null
)

interface BybitProfitV5Api {
    @GET("v5/market/instruments-info")
    suspend fun getInstrumentsInfo(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String
    ): BybitV5Envelope<BybitInstrumentsInfoResult>

    @GET("v5/position/list")
    suspend fun getPositionsBySymbol(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String
    ): BybitV5Envelope<ReadOnlyPositionListResult>

    @POST("v5/order/create")
    suspend fun createReduceOnlyOrder(
        @Body request: BybitCreateOrderV5Request
    ): BybitV5Envelope<BybitCreateOrderV5Result>

    @POST("v5/position/trading-stop")
    suspend fun setTradingStop(
        @Body request: BybitTradingStopV5Request
    ): BybitV5Envelope<Map<String, Any?>>

    @GET("v5/order/realtime")
    suspend fun getRealtimeOrders(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String,
        @Query("orderLinkId") orderLinkId: String? = null,
        @Query("orderId") orderId: String? = null
    ): BybitV5Envelope<BybitOrderStatusListResult>

    @GET("v5/order/history")
    suspend fun getOrderHistory(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String,
        @Query("orderLinkId") orderLinkId: String? = null,
        @Query("orderId") orderId: String? = null,
        @Query("limit") limit: Int = 20
    ): BybitV5Envelope<BybitOrderStatusListResult>

    @GET("v5/execution/list")
    suspend fun getExecutions(
        @Query("category") category: String = "linear",
        @Query("symbol") symbol: String,
        @Query("orderId") orderId: String? = null,
        @Query("limit") limit: Int = 20
    ): BybitV5Envelope<ReadOnlyExecutionListResult>
}

interface BybitProfitExecutor {
    suspend fun fetchInstrumentRules(
        apiKey: String,
        apiSecret: String,
        exchangeType: String,
        symbol: String,
        nowMillis: Long = System.currentTimeMillis()
    ): InstrumentTradingRules

    suspend fun executeConfirmedAction(
        apiKey: String,
        apiSecret: String,
        exchangeType: String,
        confirmation: PendingConfirmationRecommendation,
        takerFeeRatePct: Double = 0.055,
        nowMillis: Long = System.currentTimeMillis()
    ): ProfitExecutionOutcome
}

data class ProfitExecutionOutcome(
    val updatedConfirmation: PendingConfirmationRecommendation,
    val auditRecord: ExecutionAuditRecord,
    val verifiedPositionAfter: ExchangePositionSnapshot? = null,
    val instrumentRules: InstrumentTradingRules? = null,
    val exchangeOrderStatus: ExchangeOrderStatus = ExchangeOrderStatus.UNKNOWN
)

/**
 * Confirmation-gated Bybit V5 Execution Service.
 * NEVER auto-executes orders or SL modifications: executes ONLY when explicitly invoked after
 * user clicks [CONFIRM ACTION] on an active, unexpired PendingConfirmationRecommendation.
 */
class BybitProfitExecutionService(
    private val customBaseUrl: String? = null,
    private val injectedApiProvider: ((String, String, BybitEnvironment) -> BybitProfitV5Api)? = null
) : BybitProfitExecutor {

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val rulesCache = ConcurrentHashMap<String, InstrumentTradingRules>()

    private fun apiFor(apiKey: String, apiSecret: String, env: BybitEnvironment): BybitProfitV5Api {
        injectedApiProvider?.let { return it(apiKey, apiSecret, env) }
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .addInterceptor(BybitV5AuthInterceptor(apiKey.trim(), apiSecret.trim()))
            .addInterceptor(HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.NONE
                redactHeader("X-BAPI-API-KEY")
                redactHeader("X-BAPI-SIGN")
            })
            .build()
        return Retrofit.Builder()
            .baseUrl(customBaseUrl ?: env.baseUrl)
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(BybitProfitV5Api::class.java)
    }

    override suspend fun fetchInstrumentRules(
        apiKey: String,
        apiSecret: String,
        exchangeType: String,
        symbol: String,
        nowMillis: Long
    ): InstrumentTradingRules {
        val cleanSymbol = symbol.trim().uppercase(Locale.US)
        val env = BybitEnvironment.fromExchangeType(exchangeType)
        val cacheKey = "${env.code}:$cleanSymbol"
        val cached = rulesCache[cacheKey]
        if (cached != null && (nowMillis - cached.fetchedAtMillis) < 30L * 60L * 1000L) {
            return cached
        }
        val api = apiFor(apiKey, apiSecret, env)
        val fetched = retryOnTransient {
            api.getInstrumentsInfo(category = "linear", symbol = cleanSymbol)
        }.getOrNull()?.let { res ->
            val dto = res.result?.list?.firstOrNull()
            if (res.retCode == 0 && dto != null) {
                InstrumentTradingRules(
                    symbol = cleanSymbol,
                    tickSize = dto.priceFilter?.tickSize?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.01,
                    qtyStep = dto.lotSizeFilter?.qtyStep?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.001,
                    minOrderQty = dto.lotSizeFilter?.minOrderQty?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.001,
                    maxOrderQty = dto.lotSizeFilter?.maxOrderQty?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 100_000.0,
                    fetchedAtMillis = nowMillis
                )
            } else {
                null
            }
        }
        if (fetched != null) {
            rulesCache[cacheKey] = fetched
            return fetched
        }
        // Return cached real specs if available; otherwise return uncached defaults so next attempt retries real Bybit precision
        return cached ?: InstrumentTradingRules(symbol = cleanSymbol, fetchedAtMillis = 0L)
    }

    override suspend fun executeConfirmedAction(
        apiKey: String,
        apiSecret: String,
        exchangeType: String,
        confirmation: PendingConfirmationRecommendation,
        takerFeeRatePct: Double,
        nowMillis: Long
    ): ProfitExecutionOutcome {
        fun terminalFailure(
            status: ProfitConfirmationStatus,
            reason: String,
            orderId: String? = null,
            filledQty: Double? = null,
            avgFillPrice: Double? = null,
            feeUsd: Double? = null,
            posAfter: ExchangePositionSnapshot? = null,
            rules: InstrumentTradingRules? = null,
            exchangeOrderStatus: ExchangeOrderStatus = ExchangeOrderStatus.UNKNOWN
        ): ProfitExecutionOutcome {
            val resolved = confirmation.copy(
                status = status,
                resolvedAtMillis = nowMillis,
                resolutionNote = reason,
                exchangeOrderId = orderId ?: confirmation.exchangeOrderId,
                verifiedFillQty = filledQty,
                verifiedFillPrice = avgFillPrice
            )
            val audit = ExecutionAuditRecord(
                auditId = UUID.randomUUID().toString(),
                confirmationId = confirmation.confirmationId,
                lifecycleId = confirmation.lifecycleId,
                positionKey = confirmation.positionKey,
                symbol = confirmation.symbol,
                side = confirmation.side,
                positionIdx = confirmation.positionIdx,
                actionType = confirmation.actionType,
                idempotencyKey = confirmation.idempotencyKey,
                requestedQty = confirmation.proposedOrderQty,
                requestedSl = confirmation.proposedStopLoss,
                status = status,
                exchangeOrderId = orderId,
                filledQty = filledQty,
                avgFillPrice = avgFillPrice,
                realizedPnlUsd = null,
                feeUsd = feeUsd,
                failureReason = reason,
                createdAtMillis = confirmation.createdAtMillis,
                verifiedAtMillis = nowMillis
            )
            return ProfitExecutionOutcome(resolved, audit, posAfter, rules, exchangeOrderStatus)
        }

        // 1. Strict guard: cannot confirm non-pending or expired action
        if (confirmation.status != ProfitConfirmationStatus.PENDING) {
            return terminalFailure(
                status = confirmation.status,
                reason = "Confirmation is already in terminal/active state (${confirmation.status.label})."
            )
        }
        if (nowMillis > confirmation.expiresAtMillis) {
            return terminalFailure(
                status = ProfitConfirmationStatus.EXPIRED,
                reason = "Recommendation expired before confirmation."
            )
        }

        val cleanKey = apiKey.trim()
        val cleanSecret = apiSecret.trim()
        if (cleanKey.isBlank() || cleanSecret.isBlank()) {
            return terminalFailure(
                status = ProfitConfirmationStatus.FAILED,
                reason = "Bybit API Key or Secret is missing."
            )
        }

        val env = BybitEnvironment.fromExchangeType(exchangeType)
        val api = apiFor(cleanKey, cleanSecret, env)
        val rules = fetchInstrumentRules(cleanKey, cleanSecret, exchangeType, confirmation.symbol, nowMillis)

        // 2. Revalidate live Bybit position right before execution
        val posBeforeRes = retryOnTransient {
            api.getPositionsBySymbol(category = "linear", symbol = confirmation.symbol)
        }.getOrElse { err ->
            return terminalFailure(
                status = ProfitConfirmationStatus.FAILED,
                reason = "Failed to verify live Bybit position before submit: ${err.message}",
                rules = rules
            )
        }
        if (posBeforeRes.retCode != 0) {
            return terminalFailure(
                status = ProfitConfirmationStatus.FAILED,
                reason = BybitTradingApiClient.diagnoseBybitError(posBeforeRes.retCode, posBeforeRes.retMsg, env),
                rules = rules
            )
        }

        val matchingBefore = posBeforeRes.result?.list.orEmpty()
            .mapNotNull { BybitReadOnlyPositionClient.mapPositionDto(it, env.code, nowMillis) }
            .firstOrNull {
                it.symbol.equals(confirmation.symbol, ignoreCase = true) &&
                    it.side == confirmation.side &&
                    it.positionIdx == confirmation.positionIdx &&
                    it.size > 0.0
            }

        if (matchingBefore == null) {
            return terminalFailure(
                status = ProfitConfirmationStatus.INVALIDATED_POSITION_CLOSED,
                reason = "Position is no longer open on Bybit; action safely aborted.",
                rules = rules
            )
        }

        val liveMark = matchingBefore.effectiveMarketPrice
        val isShort = confirmation.side.isShort

        return when (confirmation.actionType) {
            ConfirmationActionType.MOVE_SL_BREAK_EVEN,
            ConfirmationActionType.UPDATE_TRAILING_SL -> {
                val targetSlRaw = confirmation.proposedStopLoss
                    ?: return terminalFailure(ProfitConfirmationStatus.FAILED, "Missing proposed Stop Loss price.", rules = rules)
                val targetSl = ExchangePrecisionHelper.roundPriceToTick(targetSlRaw, rules.tickSize, isShort)
                // Validate direction vs live mark price
                if ((!isShort && targetSl >= liveMark) || (isShort && targetSl <= liveMark)) {
                    return terminalFailure(
                        status = ProfitConfirmationStatus.INVALIDATED_MARKET_CHANGED,
                        reason = "Live mark price (${ExchangePrecisionHelper.formatByStep(liveMark, rules.tickSize)}) crossed proposed SL (${ExchangePrecisionHelper.formatByStep(targetSl, rules.tickSize)}).",
                        rules = rules
                    )
                }
                // Check if exchange SL is already at or tighter than targetSl
                val curExSl = matchingBefore.exchangeStopLoss
                if (curExSl != null && ((!isShort && curExSl >= targetSl) || (isShort && curExSl <= targetSl))) {
                    return terminalFailure(
                        status = ProfitConfirmationStatus.INVALIDATED_MARKET_CHANGED,
                        reason = "Exchange SL (${ExchangePrecisionHelper.formatByStep(curExSl, rules.tickSize)}) already protects or exceeds proposed SL.",
                        rules = rules
                    )
                }

                val slStr = ExchangePrecisionHelper.formatByStep(targetSl, rules.tickSize)
                val stopRes = retryOnTransient {
                    api.setTradingStop(
                        BybitTradingStopV5Request(
                            category = "linear",
                            symbol = confirmation.symbol,
                            positionIdx = confirmation.positionIdx,
                            stopLoss = slStr,
                            tpslMode = "Full"
                        )
                    )
                }.getOrElse { err ->
                    return terminalFailure(ProfitConfirmationStatus.FAILED, "Bybit SL update request failed: ${err.message}", rules = rules)
                }

                if (stopRes.retCode != 0 && stopRes.retCode != 34040) { // 34040 = not modified
                    return terminalFailure(
                        status = ProfitConfirmationStatus.FAILED,
                        reason = BybitTradingApiClient.diagnoseBybitError(stopRes.retCode, stopRes.retMsg, env),
                        rules = rules
                    )
                }

                // Re-query exchange position to verify SL updated
                val verifiedPos = fetchMatchingPosition(api, env.code, confirmation, nowMillis) ?: matchingBefore
                val verifiedSl = verifiedPos.exchangeStopLoss
                val slConfirmed = verifiedSl != null && abs(verifiedSl - targetSl) <= maxOf(rules.tickSize * 2.0, targetSl * 1e-4)

                // Never report EXECUTED_VERIFIED unless live exchange SL actually matches target (even on retCode 34040!)
                if (!slConfirmed) {
                    val codeNote = if (stopRes.retCode == 34040) " (Bybit retCode 34040 'not modified')" else ""
                    return terminalFailure(
                        status = ProfitConfirmationStatus.FAILED,
                        reason = "Bybit accepted request$codeNote, but live position SL verification showed ${verifiedSl ?: "None"} instead of $slStr.",
                        posAfter = verifiedPos,
                        rules = rules
                    )
                }

                val resolved = confirmation.copy(
                    status = ProfitConfirmationStatus.EXECUTED_VERIFIED,
                    resolvedAtMillis = nowMillis,
                    resolutionNote = "Exchange Stop Loss verified at $slStr.",
                    proposedStopLoss = targetSl
                )
                val audit = ExecutionAuditRecord(
                    auditId = UUID.randomUUID().toString(),
                    confirmationId = confirmation.confirmationId,
                    lifecycleId = confirmation.lifecycleId,
                    positionKey = confirmation.positionKey,
                    symbol = confirmation.symbol,
                    side = confirmation.side,
                    positionIdx = confirmation.positionIdx,
                    actionType = confirmation.actionType,
                    idempotencyKey = confirmation.idempotencyKey,
                    requestedQty = null,
                    requestedSl = targetSl,
                    status = ProfitConfirmationStatus.EXECUTED_VERIFIED,
                    exchangeOrderId = null,
                    filledQty = null,
                    avgFillPrice = null,
                    realizedPnlUsd = null,
                    feeUsd = 0.0,
                    failureReason = null,
                    createdAtMillis = confirmation.createdAtMillis,
                    verifiedAtMillis = nowMillis
                )
                ProfitExecutionOutcome(
                    updatedConfirmation = resolved,
                    auditRecord = audit,
                    verifiedPositionAfter = verifiedPos,
                    instrumentRules = rules,
                    exchangeOrderStatus = ExchangeOrderStatus.FULLY_FILLED
                )
            }

            ConfirmationActionType.TP1_PARTIAL_CLOSE,
            ConfirmationActionType.RUNNER_PARTIAL_CLOSE,
            ConfirmationActionType.FULL_POSITION_EXIT -> {
                val isFullExit = confirmation.actionType == ConfirmationActionType.FULL_POSITION_EXIT
                val desiredQty = if (isFullExit) {
                    matchingBefore.size
                } else {
                    (confirmation.proposedOrderQty ?: 0.0).coerceAtMost(matchingBefore.size)
                }
                val roundedQty = ExchangePrecisionHelper.roundQtyDownToStep(desiredQty, rules.qtyStep)
                if (roundedQty < rules.minOrderQty) {
                    return terminalFailure(
                        status = ProfitConfirmationStatus.INVALIDATED_MARKET_CHANGED,
                        reason = "Order quantity (${ExchangePrecisionHelper.formatByStep(roundedQty, rules.qtyStep)}) is below Bybit minOrderQty (${ExchangePrecisionHelper.formatByStep(rules.minOrderQty, rules.qtyStep)}).",
                        rules = rules
                    )
                }

                val qtyStr = ExchangePrecisionHelper.formatByStep(roundedQty, rules.qtyStep)
                val closeSide = if (!isShort) "Sell" else "Buy"

                // Check idempotency first if retrying same orderLinkId
                val existingOrder = findOrderByLinkOrId(api, confirmation.symbol, confirmation.idempotencyKey, null)
                val orderId: String?
                if (existingOrder != null && existingOrder.orderStatus?.uppercase(Locale.US) in setOf("FILLED", "PARTIALLYFILLED", "NEW")) {
                    orderId = existingOrder.orderId
                } else {
                    val createRes = retryOnTransient {
                        api.createReduceOnlyOrder(
                            BybitCreateOrderV5Request(
                                category = "linear",
                                symbol = confirmation.symbol,
                                side = closeSide,
                                orderType = "Market",
                                qty = qtyStr,
                                positionIdx = confirmation.positionIdx,
                                reduceOnly = true,
                                closeOnTrigger = false,
                                orderLinkId = confirmation.idempotencyKey
                            )
                        )
                    }.getOrElse { err ->
                        // Check once whether order actually landed on Bybit before timeout
                        val recovered = findOrderByLinkOrId(api, confirmation.symbol, confirmation.idempotencyKey, null)
                        if (recovered == null) {
                            return terminalFailure(
                                status = ProfitConfirmationStatus.FAILED,
                                reason = "Order submit failed (${err.message}); verified no orphan order created.",
                                rules = rules
                            )
                        }
                        BybitV5Envelope(0, "OK", BybitCreateOrderV5Result(recovered.orderId, recovered.orderLinkId))
                    }

                    if (createRes.retCode != 0) {
                        return terminalFailure(
                            status = ProfitConfirmationStatus.FAILED,
                            reason = BybitTradingApiClient.diagnoseBybitError(createRes.retCode, createRes.retMsg, env),
                            rules = rules
                        )
                    }
                    orderId = createRes.result?.orderId
                }

                // Verify fill via realtime / order history / execution list + live position snapshot
                var verifiedOrder: BybitOrderStatusDto? = null
                for (attempt in 0..3) {
                    verifiedOrder = findOrderByLinkOrId(api, confirmation.symbol, confirmation.idempotencyKey, orderId)
                    val st = verifiedOrder?.orderStatus?.uppercase(Locale.US)
                    if (st == "FILLED" || st == "REJECTED" || st == "CANCELLED") break
                    if (attempt < 3) delay(250L)
                }

                val orderStatusStr = verifiedOrder?.orderStatus?.uppercase(Locale.US)
                if (orderStatusStr == "REJECTED" || orderStatusStr == "CANCELLED") {
                    val terminalStatus = if (orderStatusStr == "REJECTED") ExchangeOrderStatus.REJECTED else ExchangeOrderStatus.CANCELLED
                    return terminalFailure(
                        status = ProfitConfirmationStatus.FAILED,
                        reason = "Exchange $orderStatusStr order: ${verifiedOrder?.rejectReason ?: "No fill"}",
                        orderId = verifiedOrder?.orderId ?: orderId,
                        rules = rules,
                        exchangeOrderStatus = terminalStatus
                    )
                }

                val finalOrderId = verifiedOrder?.orderId ?: orderId
                val execList = runCatching {
                    api.getExecutions(category = "linear", symbol = confirmation.symbol, orderId = finalOrderId)
                }.getOrNull()?.takeIf { it.retCode == 0 }?.result?.list.orEmpty()
                val execQtyFromFills = execList.sumOf { it.execQty?.toDoubleOrNull() ?: 0.0 }
                val execNotional = execList.sumOf {
                    (it.execQty?.toDoubleOrNull() ?: 0.0) * (it.execPrice?.toDoubleOrNull() ?: 0.0)
                }
                val execAvgFromFills = if (execQtyFromFills > 0.0) execNotional / execQtyFromFills else null
                val execFeeFromFills = execList.sumOf { it.execFee?.toDoubleOrNull() ?: 0.0 }.takeIf { execList.isNotEmpty() }

                val posAfter = fetchMatchingPosition(api, env.code, confirmation, nowMillis)
                val sizeDelta = (matchingBefore.size - (posAfter?.size ?: 0.0)).coerceAtLeast(0.0)
                val execFillQty = maxOf(
                    verifiedOrder?.cumExecQty?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.0,
                    execQtyFromFills
                ).takeIf { it > 0.0 } ?: sizeDelta
                val fillPrice = verifiedOrder?.avgPrice?.toDoubleOrNull()?.takeIf { it > 0.0 }
                    ?: execAvgFromFills
                    ?: liveMark
                val execFee = verifiedOrder?.cumExecFee?.toDoubleOrNull()
                    ?: execFeeFromFills
                    ?: (execFillQty * fillPrice * (takerFeeRatePct / 100.0))

                val mappedExchangeStatus = ExchangeOrderStatus.fromBybitStatus(
                    rawOrderStatus = verifiedOrder?.orderStatus,
                    cumExecQty = execFillQty,
                    requestedQty = roundedQty
                )

                if (execFillQty <= 0.0 && sizeDelta <= 0.0) {
                    return terminalFailure(
                        status = ProfitConfirmationStatus.FAILED,
                        reason = "Order did not produce a verified fill yet (status: ${verifiedOrder?.orderStatus ?: "Unknown"}). Refresh positions before retrying.",
                        orderId = finalOrderId,
                        posAfter = posAfter,
                        rules = rules,
                        exchangeOrderStatus = mappedExchangeStatus
                    )
                }

                val realizedNet = ProfitCalculationEngine.calculateRealizedSliceNetPnl(
                    side = confirmation.side,
                    closedQty = execFillQty,
                    avgEntryPrice = matchingBefore.avgEntryPrice,
                    exitReferencePrice = fillPrice,
                    takerFeeRatePct = takerFeeRatePct,
                    slippagePct = 0.0
                )

                val partialNote = if (mappedExchangeStatus == ExchangeOrderStatus.PARTIALLY_FILLED || (execFillQty < roundedQty * 0.9 && !isFullExit)) {
                    "Partially filled ${ExchangePrecisionHelper.formatByStep(execFillQty, rules.qtyStep)}/${qtyStr} ${confirmation.symbol} @ ${ExchangePrecisionHelper.formatByStep(fillPrice, rules.tickSize)}."
                } else {
                    "Filled ${ExchangePrecisionHelper.formatByStep(execFillQty, rules.qtyStep)} ${confirmation.symbol} @ ${ExchangePrecisionHelper.formatByStep(fillPrice, rules.tickSize)} (Verified)."
                }

                val resolved = confirmation.copy(
                    status = ProfitConfirmationStatus.EXECUTED_VERIFIED,
                    resolvedAtMillis = nowMillis,
                    resolutionNote = partialNote,
                    exchangeOrderId = finalOrderId,
                    verifiedFillQty = execFillQty,
                    verifiedFillPrice = fillPrice
                )
                val audit = ExecutionAuditRecord(
                    auditId = UUID.randomUUID().toString(),
                    confirmationId = confirmation.confirmationId,
                    lifecycleId = confirmation.lifecycleId,
                    positionKey = confirmation.positionKey,
                    symbol = confirmation.symbol,
                    side = confirmation.side,
                    positionIdx = confirmation.positionIdx,
                    actionType = confirmation.actionType,
                    idempotencyKey = confirmation.idempotencyKey,
                    requestedQty = roundedQty,
                    requestedSl = null,
                    status = ProfitConfirmationStatus.EXECUTED_VERIFIED,
                    exchangeOrderId = finalOrderId,
                    filledQty = execFillQty,
                    avgFillPrice = fillPrice,
                    realizedPnlUsd = realizedNet,
                    feeUsd = execFee,
                    failureReason = null,
                    createdAtMillis = confirmation.createdAtMillis,
                    verifiedAtMillis = nowMillis
                )
                ProfitExecutionOutcome(
                    updatedConfirmation = resolved,
                    auditRecord = audit,
                    verifiedPositionAfter = posAfter,
                    instrumentRules = rules,
                    exchangeOrderStatus = if (mappedExchangeStatus == ExchangeOrderStatus.UNKNOWN) ExchangeOrderStatus.FULLY_FILLED else mappedExchangeStatus
                )
            }
        }
    }

    private suspend fun fetchMatchingPosition(
        api: BybitProfitV5Api,
        exchangeCode: String,
        confirmation: PendingConfirmationRecommendation,
        nowMillis: Long
    ): ExchangePositionSnapshot? {
        return runCatching {
            val res = api.getPositionsBySymbol(category = "linear", symbol = confirmation.symbol)
            if (res.retCode != 0) return null
            res.result?.list.orEmpty()
                .mapNotNull { BybitReadOnlyPositionClient.mapPositionDto(it, exchangeCode, nowMillis) }
                .firstOrNull {
                    it.symbol.equals(confirmation.symbol, ignoreCase = true) &&
                        it.side == confirmation.side &&
                        it.positionIdx == confirmation.positionIdx
                }
        }.getOrNull()
    }

    private suspend fun findOrderByLinkOrId(
        api: BybitProfitV5Api,
        symbol: String,
        orderLinkId: String,
        orderId: String?
    ): BybitOrderStatusDto? {
        val rt = runCatching {
            api.getRealtimeOrders(category = "linear", symbol = symbol, orderLinkId = orderLinkId, orderId = orderId)
        }.getOrNull()
        val rtMatch = rt?.takeIf { it.retCode == 0 }?.result?.list?.firstOrNull()
        if (rtMatch != null) return rtMatch

        val hist = runCatching {
            api.getOrderHistory(category = "linear", symbol = symbol, orderLinkId = orderLinkId, orderId = orderId)
        }.getOrNull()
        return hist?.takeIf { it.retCode == 0 }?.result?.list?.firstOrNull()
    }

    private suspend fun <T> retryOnTransient(
        maxAttempts: Int = 3,
        block: suspend () -> BybitV5Envelope<T>
    ): Result<BybitV5Envelope<T>> {
        var lastErr: Throwable? = null
        for (attempt in 1..maxAttempts) {
            try {
                val res = block()
                if (res.retCode == 10006 && attempt < maxAttempts) {
                    delay(350L * attempt)
                    continue
                }
                return Result.success(res)
            } catch (httpErr: retrofit2.HttpException) {
                lastErr = httpErr
                if ((httpErr.code() == 429 || httpErr.code() >= 500) && attempt < maxAttempts) {
                    delay(400L * attempt)
                    continue
                }
                return Result.failure(httpErr)
            } catch (t: Throwable) {
                lastErr = t
                if (attempt < maxAttempts) {
                    delay(300L * attempt)
                }
            }
        }
        return Result.failure(lastErr ?: RuntimeException("Exchange request failed"))
    }
}

private class BybitV5AuthInterceptor(
    private val apiKey: String,
    private val apiSecret: String
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val timestamp = System.currentTimeMillis().toString()
        val recvWindow = "5000"

        val paramString = if (original.method.equals("POST", ignoreCase = true)) {
            original.body?.let { body ->
                val buffer = Buffer()
                body.writeTo(buffer)
                buffer.readString(StandardCharsets.UTF_8)
            } ?: ""
        } else {
            original.url.encodedQuery ?: ""
        }

        val payloadToSign = timestamp + apiKey + recvWindow + paramString
        val signature = hmacSha256(apiSecret, payloadToSign)

        val builder = original.newBuilder()
            .header("X-BAPI-API-KEY", apiKey)
            .header("X-BAPI-TIMESTAMP", timestamp)
            .header("X-BAPI-RECV-WINDOW", recvWindow)
            .header("X-BAPI-SIGN", signature)

        if (original.method.equals("POST", ignoreCase = true) || original.body != null) {
            builder.header("Content-Type", "application/json")
        }

        return chain.proceed(builder.build())
    }

    private fun hmacSha256(secret: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        val keySpec = SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256")
        mac.init(keySpec)
        return mac.doFinal(data.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
