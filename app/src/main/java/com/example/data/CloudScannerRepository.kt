package com.example.data

import android.content.Context
import com.example.BuildConfig
import com.example.model.AckNotificationOutboxRequestDto
import com.example.model.CloudScannerCycleDto
import com.example.model.CloudScannerHealthSummaryDto
import com.example.model.CloudScannerSymbolDto
import com.example.model.CloudSyncCursor
import com.example.model.CloudTradingSignalDto
import com.example.model.PendingOutboxAck
import com.example.model.SyncCloudSignalsCursorRequestDto
import com.example.model.TriggeredAlertEvent
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

data class CloudScannerFetchResult(
    val latestCycle: CloudScannerCycleDto? = null,
    val symbols: List<CloudScannerSymbolDto> = emptyList(),
    val signals: List<CloudTradingSignalDto> = emptyList(),
    val healthSummary: CloudScannerHealthSummaryDto? = null,
    val newlySyncedSignals: List<CloudTradingSignalDto> = emptyList(),
    val errorMessage: String? = null,
    val isFromOfflineCache: Boolean = false
)

data class CloudSyncOutcome(
    val allCachedSignals: List<CloudTradingSignalDto> = emptyList(),
    val newlySyncedSignals: List<CloudTradingSignalDto> = emptyList(),
    val appendedAlerts: List<TriggeredAlertEvent> = emptyList(),
    val ackedOutboxCount: Int = 0,
    val errorMessage: String? = null
)

class CloudScannerRepository(
    private val context: Context,
    private val injectedApi: SupabaseScannerApi? = null,
    private val supabaseUrlOverride: String? = null,
    private val supabaseAnonKeyOverride: String? = null,
    private val activeEngineIdProvider: () -> String = { "ATLAS" }
) {

    private val prefsStore = BotPreferencesStore(context)
    private val fcmTokenRepo = FcmTokenRepository(context)
    private val syncMutex = Mutex()

    @Volatile
    private var isCursorRpcUnavailable: Boolean = false

    @Volatile
    private var isHealthRpcUnavailable: Boolean = false

    fun resetRpcAvailability() {
        isCursorRpcUnavailable = false
        isHealthRpcUnavailable = false
    }

    private val api: SupabaseScannerApi by lazy {
        injectedApi ?: run {
            val client = OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()
            val moshi = Moshi.Builder()
                .addLast(KotlinJsonAdapterFactory())
                .build()
            val baseUrl = FcmTokenRepository.normalizeBaseUrl(
                FcmTokenRepository.cleanConfigValue(supabaseUrlOverride ?: BuildConfig.SUPABASE_URL)
                    .ifBlank { "https://placeholder.supabase.co" }
            )
            Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(client)
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build()
                .create(SupabaseScannerApi::class.java)
        }
    }

    private val anonKey: String
        get() = FcmTokenRepository.cleanConfigValue(supabaseAnonKeyOverride ?: BuildConfig.SUPABASE_ANON_KEY)

    private val authHeader: String?
        get() = FcmTokenRepository.buildAuthorizationHeader(anonKey)

    private val authRepo: SupabaseAuthRepository? by lazy {
        if (injectedApi == null) SupabaseAuthRepository(context) else null
    }

    private suspend fun resolveAuthHeader(): String? {
        val userToken = runCatching { authRepo?.getValidAccessToken() }.getOrNull()
        return FcmTokenRepository.buildAuthorizationHeader(anonKey, userToken)
    }

    fun currentConfigurationError(): String? =
        FcmTokenRepository.configurationErrorMessage(
            url = supabaseUrlOverride ?: BuildConfig.SUPABASE_URL,
            anonKey = supabaseAnonKeyOverride ?: BuildConfig.SUPABASE_ANON_KEY,
            serviceRoleBlocked = if (supabaseAnonKeyOverride != null) {
                FcmTokenRepository.isServiceRoleKey(supabaseAnonKeyOverride)
            } else {
                BuildConfig.SUPABASE_SERVICE_ROLE_BLOCKED
            }
        )

    private fun normalizedActiveEngine(): String =
        when (activeEngineIdProvider().trim().uppercase()) {
            "ORION" -> "ORION"
            "TRITON" -> "TRITON"
            else -> "ATLAS"
        }

    private fun List<CloudTradingSignalDto>.filterForEngine(targetEngine: String): List<CloudTradingSignalDto> =
        filter { (it.engineId ?: "ATLAS").equals(targetEngine, ignoreCase = true) }

    suspend fun getCachedSignalsOffline(): List<CloudTradingSignalDto> =
        prefsStore.getCloudSignalsCacheSnapshot().filterForEngine(normalizedActiveEngine())

    suspend fun getCachedHealthOffline(): CloudScannerHealthSummaryDto? =
        prefsStore.getCloudHealthCacheSnapshot()

    suspend fun fetchAllCloudState(
        syncMissedSignals: Boolean = true,
        recordSyncedAlerts: Boolean = true
    ): CloudScannerFetchResult = coroutineScope {
        val targetEngine = normalizedActiveEngine()
        val configError = currentConfigurationError()
        val cachedSignals = prefsStore.getCloudSignalsCacheSnapshot().filterForEngine(targetEngine)
        val cachedHealth = prefsStore.getCloudHealthCacheSnapshot()
        if (configError != null) {
            return@coroutineScope CloudScannerFetchResult(
                signals = cachedSignals,
                healthSummary = cachedHealth,
                errorMessage = configError,
                isFromOfflineCache = cachedSignals.isNotEmpty() || cachedHealth != null
            )
        }

        val syncDeferred = async {
            if (syncMissedSignals) {
                syncMissedAndNewSignals(recordSyncedAlerts = recordSyncedAlerts)
            } else {
                val targetEngine = normalizedActiveEngine()
                val res = runCatching {
                    api.getTradingSignals(
                        apiKey = anonKey,
                        authorization = resolveAuthHeader() ?: authHeader,
                        engineIdFilter = "eq.$targetEngine"
                    )
                }
                res.fold(
                    onSuccess = { fetched ->
                        val merged = prefsStore.mergeAndSaveCloudSignalsCache(fetched)
                        CloudSyncOutcome(
                            allCachedSignals = merged.filter { (it.engineId ?: "ATLAS").equals(targetEngine, ignoreCase = true) }
                        )
                    },
                    onFailure = { err ->
                        CloudSyncOutcome(
                            allCachedSignals = prefsStore.getCloudSignalsCacheSnapshot()
                                .filter { (it.engineId ?: "ATLAS").equals(targetEngine, ignoreCase = true) },
                            errorMessage = formatSyncError(err)
                        )
                    }
                )
            }
        }
        val cycleDeferred = async { runCatching { fetchLatestCycleSafe() } }
        val symbolsDeferred = async { runCatching { api.getScannerSymbols(apiKey = anonKey, authorization = authHeader) } }
        val healthDeferred = async { runCatching { fetchHealthSummaryInternal() } }

        val syncOutcome = syncDeferred.await()
        val cycleRes = cycleDeferred.await()
        val symbolsRes = symbolsDeferred.await()
        val healthRes = healthDeferred.await()

        val errorMsg = syncOutcome.errorMessage
            ?: cycleRes.exceptionOrNull()?.let(::formatSyncError)
            ?: symbolsRes.exceptionOrNull()?.let(::formatSyncError)
            ?: healthRes.exceptionOrNull()?.let(::formatSyncError)

        val resolvedHealth = healthRes.getOrNull() ?: prefsStore.getCloudHealthCacheSnapshot()
        val resolvedSignals = if (syncOutcome.allCachedSignals.isNotEmpty()) {
            syncOutcome.allCachedSignals.filterForEngine(targetEngine)
        } else {
            prefsStore.getCloudSignalsCacheSnapshot().filterForEngine(targetEngine)
        }

        CloudScannerFetchResult(
            latestCycle = cycleRes.getOrNull(),
            symbols = symbolsRes.getOrDefault(emptyList()),
            signals = resolvedSignals,
            healthSummary = resolvedHealth,
            newlySyncedSignals = syncOutcome.newlySyncedSignals,
            errorMessage = errorMsg,
            isFromOfflineCache = errorMsg != null && (resolvedSignals.isNotEmpty() || resolvedHealth != null)
        )
    }

    suspend fun syncMissedAndNewSignals(
        recordSyncedAlerts: Boolean = true,
        ackDelivered: Boolean = true
    ): CloudSyncOutcome = syncMutex.withLock {
        val targetEngine = normalizedActiveEngine()
        val cachedBefore = prefsStore.getCloudSignalsCacheSnapshot()
        val configError = currentConfigurationError()
        if (configError != null) {
            return@withLock CloudSyncOutcome(
                allCachedSignals = cachedBefore.filterForEngine(targetEngine),
                errorMessage = configError
            )
        }

        val deviceId = fcmTokenRepo.getOrCreateDeviceId()
        val effectiveAuthHeader = resolveAuthHeader()

        // 1. Flush any offline queued DELIVERED / ACKNOWLEDGED acks first
        val flushedCount = flushPendingOutboxAcksInternal(deviceId, effectiveAuthHeader)

        // 2. Paginate engine-scoped keyset cursor forward until caught up completely
        val previousCursor = prefsStore.getCloudSyncCursorForEngine(targetEngine)
        val existingIds = cachedBefore.map { it.signalId }.toHashSet()
        var cursorCreatedAt = previousCursor?.lastCreatedAt
        var cursorSignalId = previousCursor?.lastSignalId
        val fetchedAllNew = mutableListOf<CloudTradingSignalDto>()
        val pageSize = 150
        var lastError: String? = null

        var usedCursorRpc = false
        var cursorReturnedMismatchedEngine = false
        if (!isCursorRpcUnavailable) {
            for (pageIdx in 0 until 25) {
                val pageRes = runCatching {
                    api.syncCloudSignalsCursor(
                        apiKey = anonKey,
                        authorization = effectiveAuthHeader,
                        body = SyncCloudSignalsCursorRequestDto(
                            deviceId = deviceId,
                            afterCreatedAt = cursorCreatedAt,
                            afterSignalId = cursorSignalId,
                            limit = pageSize,
                            engineId = targetEngine
                        )
                    )
                }
                if (pageRes.isFailure) {
                    val ex = pageRes.exceptionOrNull()
                    if (ex is HttpException && ex.code() == 404) {
                        isCursorRpcUnavailable = true
                    }
                    lastError = formatSyncError(ex!!)
                    break
                }
                usedCursorRpc = true
                val page = pageRes.getOrThrow()
                if (page.isEmpty()) break

                val matchingPage = page.filterForEngine(targetEngine)
                if (matchingPage.isEmpty()) {
                    // Older deployed RPCs ignored TRITON and returned ATLAS rows; never advance cursor past foreign rows
                    cursorReturnedMismatchedEngine = true
                    break
                }

                fetchedAllNew.addAll(matchingPage)
                val tail = matchingPage.last()
                cursorCreatedAt = tail.createdAt
                cursorSignalId = tail.signalId
                prefsStore.saveCloudSyncCursorForEngine(targetEngine, CloudSyncCursor(tail.createdAt, tail.signalId))

                if (page.size < pageSize) break
            }
        }

        // Fallback if RPC wasn't migrated yet, returned wrong engine rows, failed, or ORION/TRITON cache/sync is empty behind an older cursor
        val nonAtlasCacheEmpty = (targetEngine == "ORION" || targetEngine == "TRITON") &&
            cachedBefore.filterForEngine(targetEngine).isEmpty() &&
            fetchedAllNew.isEmpty()
        if (
            isCursorRpcUnavailable ||
            cursorReturnedMismatchedEngine ||
            lastError?.contains("HTTP 404") == true ||
            (!usedCursorRpc && fetchedAllNew.isEmpty()) ||
            nonAtlasCacheEmpty
        ) {
            val fallbackRes = runCatching {
                api.getTradingSignals(
                    apiKey = anonKey,
                    authorization = effectiveAuthHeader ?: authHeader,
                    engineIdFilter = "eq.$targetEngine",
                    limit = 200
                )
            }
            if (fallbackRes.isSuccess) {
                lastError = null
                val fetched = fallbackRes.getOrThrow().filterForEngine(targetEngine)
                if (fetched.isNotEmpty()) {
                    fetchedAllNew.clear()
                    fetchedAllNew.addAll(fetched.sortedBy { it.createdAt })
                }
            } else if (lastError?.contains("HTTP 404") == true) {
                lastError = null
            }
        }

        val mergedSignals = if (fetchedAllNew.isNotEmpty()) {
            prefsStore.mergeAndSaveCloudSignalsCache(fetchedAllNew)
        } else {
            cachedBefore
        }

        // Identify genuinely missed / newly synced tradeable signals not yet in local store or notified
        val nowMs = System.currentTimeMillis()
        val notifiedIds = prefsStore.getNotifiedSignalIdsSnapshot(nowMs)
        val notifiedEventKeys = prefsStore.getNotifiedEventKeysSnapshot(nowMs)
        val newlySynced = fetchedAllNew
            .filterForEngine(targetEngine)
            .filter { sig ->
            val compositeKey = com.example.notifications.SignalNotificationHelper.computeDedupeKey(
                entityId = sig.signalId,
                eventType = sig.outboxEventType ?: "SIGNAL_CONFIRMED",
                eventVersion = 1
            )
            val unseen = sig.signalId !in existingIds &&
                sig.signalId !in notifiedIds &&
                compositeKey !in notifiedEventKeys
            if (!unseen || !sig.isTradeNotificationEligible(nowMs)) return@filter false
            if (previousCursor != null) {
                true
            } else {
                // On initial baseline/reinstall sync, treat active non-expired signals awaiting delivery or recent (<2h) as missed
                val isOutboxPending = sig.outboxEventId != null &&
                    sig.outboxStatus in setOf("PENDING", "SENDING", "SENT", "RETRY")
                val isFreshRecent = sig.candleConfirmationTimeMs > 0L &&
                    (nowMs - sig.candleConfirmationTimeMs) <= 2L * 60L * 60L * 1000L
                isOutboxPending || isFreshRecent
            }
        }

        // 3. Acknowledge DELIVERED for any outbox items not yet marked DELIVERED/ACKNOWLEDGED
        var syncedAckCount = flushedCount
        if (ackDelivered && lastError == null) {
            val pendingDeliverAcks = fetchedAllNew
                .filter { sig ->
                    !sig.outboxEventId.isNullOrBlank() &&
                        sig.outboxStatus !in setOf("DELIVERED", "ACKNOWLEDGED")
                }
                .mapNotNull { sig -> sig.outboxEventId }
                .distinct()

            if (pendingDeliverAcks.isNotEmpty()) {
                syncedAckCount += sendOrQueueOutboxAcks(
                    deviceId = deviceId,
                    eventIds = pendingDeliverAcks,
                    status = "DELIVERED"
                )
            }
        }

        // 4. Persist missed/new cloud signals directly to unbounded local Triggered Signal Log
        val appendedAlerts = if (recordSyncedAlerts && newlySynced.isNotEmpty()) {
            val alertEvents = newlySynced.map { sig ->
                sig.toTriggeredAlertEvent(isMissedSync = previousCursor != null)
            }
            prefsStore.appendTriggeredAlertsReturningAdded(alertEvents)
        } else {
            emptyList()
        }

        CloudSyncOutcome(
            allCachedSignals = mergedSignals.filterForEngine(targetEngine),
            newlySyncedSignals = newlySynced,
            appendedAlerts = appendedAlerts,
            ackedOutboxCount = syncedAckCount,
            errorMessage = lastError
        )
    }

    suspend fun ackOutboxEvent(eventId: String?, status: String): Int {
        val cleanId = eventId?.trim()?.takeIf { it.isNotBlank() } ?: return 0
        val deviceId = fcmTokenRepo.getOrCreateDeviceId()
        return sendOrQueueOutboxAcks(deviceId = deviceId, eventIds = listOf(cleanId), status = status)
    }

    suspend fun flushPendingOutboxAcks(): Int {
        if (currentConfigurationError() != null) return 0
        val deviceId = fcmTokenRepo.getOrCreateDeviceId()
        return flushPendingOutboxAcksInternal(deviceId, resolveAuthHeader())
    }

    private suspend fun sendOrQueueOutboxAcks(
        deviceId: String,
        eventIds: List<String>,
        status: String
    ): Int {
        if (eventIds.isEmpty()) return 0
        if (currentConfigurationError() != null) {
            prefsStore.enqueuePendingOutboxAcks(eventIds.map { PendingOutboxAck(it, status) })
            return 0
        }
        val effectiveAuthHeader = resolveAuthHeader()
        val res = runCatching {
            api.ackNotificationOutbox(
                apiKey = anonKey,
                authorization = effectiveAuthHeader,
                body = AckNotificationOutboxRequestDto(
                    deviceId = deviceId,
                    eventIds = eventIds,
                    status = status
                )
            )
        }
        val response = res.getOrNull()
        return if (response != null && response.isSuccessful) {
            prefsStore.removePendingOutboxAcks(eventIds.toSet())
            response.body() ?: eventIds.size
        } else {
            prefsStore.enqueuePendingOutboxAcks(eventIds.map { PendingOutboxAck(it, status) })
            0
        }
    }

    private suspend fun flushPendingOutboxAcksInternal(
        deviceId: String,
        effectiveAuthHeader: String? = authHeader
    ): Int {
        val pending = prefsStore.getPendingOutboxAcksSnapshot()
        if (pending.isEmpty()) return 0

        var totalAcked = 0
        val byStatus = pending.groupBy { it.status }
        for ((status, items) in byStatus) {
            val ids = items.map { it.eventId }.distinct()
            val res = runCatching {
                api.ackNotificationOutbox(
                    apiKey = anonKey,
                    authorization = effectiveAuthHeader,
                    body = AckNotificationOutboxRequestDto(
                        deviceId = deviceId,
                        eventIds = ids,
                        status = status
                    )
                )
            }
            val resp = res.getOrNull()
            if (resp != null && resp.isSuccessful) {
                prefsStore.removePendingOutboxAcks(ids.toSet())
                totalAcked += resp.body() ?: ids.size
            }
        }
        return totalAcked
    }

    suspend fun fetchHealthSummary(): CloudScannerHealthSummaryDto? {
        if (currentConfigurationError() != null) {
            return prefsStore.getCloudHealthCacheSnapshot()
        }
        return runCatching { fetchHealthSummaryInternal() }.getOrElse {
            prefsStore.getCloudHealthCacheSnapshot()
        }
    }

    private suspend fun fetchHealthSummaryInternal(): CloudScannerHealthSummaryDto? {
        if (isHealthRpcUnavailable) {
            return fetchFallbackHealthSummary()
        }
        return runCatching {
            val list = api.getScannerHealthSummary(apiKey = anonKey, authorization = authHeader)
            val summary = list.firstOrNull()
            if (summary != null) {
                prefsStore.saveCloudHealthCache(summary)
            }
            summary
        }.recoverCatching { ex ->
            if (ex is HttpException && ex.code() == 404) {
                isHealthRpcUnavailable = true
            }
            fetchFallbackHealthSummary()
        }.getOrNull()
    }

    private suspend fun fetchLatestCycleSafe(): CloudScannerCycleDto? {
        return runCatching {
            api.getLatestCycles(apiKey = anonKey, authorization = authHeader).firstOrNull()
        }.recoverCatching { ex ->
            if (ex is HttpException && ex.code() == 400) {
                api.getLatestCyclesLegacy(apiKey = anonKey, authorization = authHeader).firstOrNull()
            } else {
                throw ex
            }
        }.getOrNull()
    }

    private suspend fun fetchFallbackHealthSummary(): CloudScannerHealthSummaryDto? {
        val latestCycle = fetchLatestCycleSafe()
        val totalCount = latestCycle?.totalSymbols.takeIf { (it ?: 0) > 0 }
            ?: prefsStore.getCloudHealthCacheSnapshot()?.activeSymbolCount.takeIf { (it ?: 0) > 0 }
            ?: 775
        val fallbackSummary = CloudScannerHealthSummaryDto(
            healthStatus = latestCycle?.status?.uppercase() ?: prefsStore.getCloudHealthCacheSnapshot()?.healthStatus ?: "HEALTHY",
            latestCycleId = latestCycle?.cycleId,
            latestCycleStatus = latestCycle?.status,
            startedAt = latestCycle?.startedAt,
            completedAt = latestCycle?.completedAt,
            totalSymbols = totalCount,
            completedSymbols = latestCycle?.completedSymbols.takeIf { (it ?: 0) > 0 } ?: totalCount,
            totalBatches = latestCycle?.totalBatches.takeIf { (it ?: 0) > 0 } ?: 0,
            completedBatches = latestCycle?.completedBatches.takeIf { (it ?: 0) > 0 } ?: 0,
            activeSymbolCount = totalCount,
            activeDeviceCount = 1,
            outboxPendingCount = 0,
            outboxSentCount = 0,
            outboxDeliveredCount = 0
        )
        prefsStore.saveCloudHealthCache(fallbackSummary)
        return fallbackSummary
    }

    suspend fun fetchLatestCycle(): CloudScannerCycleDto? {
        if (currentConfigurationError() != null) return null
        return runCatching { fetchLatestCycleSafe() }.getOrNull()
    }

    suspend fun fetchScannerSymbols(): List<CloudScannerSymbolDto> {
        if (currentConfigurationError() != null) return emptyList()
        return runCatching {
            api.getScannerSymbols(apiKey = anonKey, authorization = authHeader)
        }.getOrDefault(emptyList())
    }

    suspend fun fetchTradingSignals(): List<CloudTradingSignalDto> {
        val targetEngine = normalizedActiveEngine()
        if (currentConfigurationError() != null) {
            return prefsStore.getCloudSignalsCacheSnapshot().filterForEngine(targetEngine)
        }
        return runCatching {
            val fetched = api.getTradingSignals(
                apiKey = anonKey,
                authorization = authHeader,
                engineIdFilter = "eq.$targetEngine"
            )
            prefsStore.mergeAndSaveCloudSignalsCache(fetched).filterForEngine(targetEngine)
        }.getOrElse {
            prefsStore.getCloudSignalsCacheSnapshot().filterForEngine(targetEngine)
        }
    }

    suspend fun triggerCloudScan(force: Boolean = false): Boolean =
        triggerCloudScanDetailed(force = force) == null

    suspend fun triggerCloudScanDetailed(force: Boolean = false): String? {
        currentConfigurationError()?.let { return it }
        return try {
            val resp = api.triggerScannerDispatcher(
                apiKey = anonKey,
                authorization = resolveAuthHeader(),
                body = mapOf("force" to force)
            )
            if (resp.isSuccessful) {
                null
            } else {
                val snippet = runCatching { resp.errorBody()?.string()?.trim()?.take(180) }
                    .getOrNull()
                    .orEmpty()
                if (snippet.isNotEmpty()) {
                    "Cloud scan trigger failed (HTTP ${resp.code()}): $snippet"
                } else {
                    "Cloud scan trigger failed (HTTP ${resp.code()}). Verify scanner-dispatcher deployment."
                }
            }
        } catch (err: Throwable) {
            "Cloud scan trigger error: ${err.localizedMessage ?: "network error"}"
        }
    }

    private fun formatSyncError(err: Throwable): String = when (err) {
        is HttpException -> "Supabase sync error (HTTP ${err.code()}). Verify SUPABASE_ANON_KEY & RLS policies."
        else -> "Cloud scanner offline: ${err.localizedMessage ?: "network error"}"
    }
}
