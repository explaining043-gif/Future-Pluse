package com.example.engine

import android.content.Context
import com.example.data.SupabaseAuthRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex

/**
 * Handles Cloud synchronization of the verified engine selection.
 */
class EngineSyncController(
    private val repository: EngineConfigurationRepository,
    private val onSelectionUpdated: (VerifiedEngineSelection) -> Unit
) {
    suspend fun syncFromCloud(current: VerifiedEngineSelection): Result<VerifiedEngineSelection> {
        if (!repository.cloudTransport.hasAuthenticatedSession()) {
            val offlineState = current.copy(
                activationStatus = EngineActivationStatus.SYNC_PENDING,
                lastError = "Sign in to verify active engine with Cloud."
            )
            onSelectionUpdated(offlineState)
            return Result.failure(IllegalStateException(offlineState.lastError))
        }

        val fetched = repository.cloudTransport.fetchServerSelection()
        return fetched.fold(
            onSuccess = { serverSel ->
                // Never let an older server snapshot regress a newer verified revision
                if (current.cloudVerified && serverSel.selectionRevision < current.selectionRevision) {
                    val preserved = current.copy(
                        activationStatus = EngineActivationStatus.SYNC_PENDING,
                        lastError = "Server returned older revision (${serverSel.selectionRevision} < ${current.selectionRevision})."
                    )
                    onSelectionUpdated(preserved)
                    return Result.failure(IllegalStateException(preserved.lastError))
                }
                if (!EngineConstants.isCompatibleVersion(serverSel.activeEngineId, serverSel.engineVersion)) {
                    val mismatch = current.copy(
                        activationStatus = EngineActivationStatus.VERSION_MISMATCH,
                        lastError = "Incompatible ${serverSel.activeEngineId} version '${serverSel.engineVersion}'."
                    )
                    onSelectionUpdated(mismatch)
                    return Result.failure(IllegalStateException(mismatch.lastError))
                }
                val verified = serverSel.copy(
                    activationStatus = EngineActivationStatus.ACTIVE,
                    pendingTargetEngine = null,
                    lastError = null,
                    cloudVerified = true
                )
                repository.saveCached(verified)
                onSelectionUpdated(verified)
                Result.success(verified)
            },
            onFailure = { err ->
                val retained = current.copy(
                    activationStatus = EngineActivationStatus.SYNC_PENDING,
                    pendingTargetEngine = null,
                    lastError = err.message ?: "Unable to sync engine selection with Cloud."
                )
                onSelectionUpdated(retained)
                Result.failure(err)
            }
        )
    }
}

/**
 * Validates and executes explicit Cloud-acknowledged engine activations.
 * Enforces:
 *   - No optimistic ACTIVE state before Cloud acknowledges.
 *   - Explicit user approval required to activate ORION.
 *   - Compatible version check (VERSION_MISMATCH).
 *   - Revision monotonicity (prevents stale responses from overwriting newer selections).
 */
class EngineActivationController(
    private val repository: EngineConfigurationRepository,
    private val onSelectionUpdated: (VerifiedEngineSelection) -> Unit
) {
    suspend fun activate(
        current: VerifiedEngineSelection,
        targetEngine: EngineId,
        explicitUserApproval: Boolean
    ): EngineSwitchResult {
        if (targetEngine == EngineId.ORION && !explicitUserApproval && !current.orionProductionApproved) {
            val rejected = current.copy(
                activationStatus = EngineActivationStatus.SWITCH_FAILED,
                pendingTargetEngine = null,
                lastError = "Explicit user approval is required to activate ORION."
            )
            onSelectionUpdated(rejected)
            return EngineSwitchResult.Failed(rejected, rejected.lastError!!)
        }
        if (targetEngine == EngineId.TRITON && !explicitUserApproval && !current.tritonProductionApproved) {
            val rejected = current.copy(
                activationStatus = EngineActivationStatus.SWITCH_FAILED,
                pendingTargetEngine = null,
                lastError = "Explicit user approval is required to activate TRITON."
            )
            onSelectionUpdated(rejected)
            return EngineSwitchResult.Failed(rejected, rejected.lastError!!)
        }

        if (!repository.cloudTransport.hasAuthenticatedSession()) {
            val failed = current.copy(
                activationStatus = EngineActivationStatus.SWITCH_FAILED,
                pendingTargetEngine = null,
                lastError = "Sign in to switch engines. Retained last verified engine: ${current.activeEngineId.name}."
            )
            onSelectionUpdated(failed)
            return EngineSwitchResult.Failed(failed, failed.lastError!!)
        }

        // Transition strictly to SWITCH_PENDING — keep activeEngineId as last verified engine!
        val pending = current.copy(
            activationStatus = EngineActivationStatus.SWITCH_PENDING,
            pendingTargetEngine = targetEngine,
            lastError = null
        )
        onSelectionUpdated(pending)

        val expectedRevision = if (current.cloudVerified) current.selectionRevision else null
        val cloudResult = repository.cloudTransport.submitEngineSwitch(
            targetEngine = targetEngine,
            expectedRevision = expectedRevision,
            explicitUserApproval = explicitUserApproval
        )

        return cloudResult.fold(
            onSuccess = { acknowledged ->
                if (acknowledged.activeEngineId != targetEngine) {
                    val failed = current.copy(
                        activationStatus = EngineActivationStatus.SWITCH_FAILED,
                        pendingTargetEngine = null,
                        lastError = "Cloud acknowledged ${acknowledged.activeEngineId.name} instead of ${targetEngine.name}."
                    )
                    onSelectionUpdated(failed)
                    return@fold EngineSwitchResult.Failed(failed, failed.lastError!!)
                }
                if (current.cloudVerified && acknowledged.selectionRevision < current.selectionRevision) {
                    val stale = current.copy(
                        activationStatus = EngineActivationStatus.SWITCH_FAILED,
                        pendingTargetEngine = null,
                        lastError = "Rejected stale Cloud acknowledgement (rev ${acknowledged.selectionRevision} < ${current.selectionRevision})."
                    )
                    onSelectionUpdated(stale)
                    return@fold EngineSwitchResult.Failed(stale, stale.lastError!!)
                }
                if (!EngineConstants.isCompatibleVersion(acknowledged.activeEngineId, acknowledged.engineVersion)) {
                    val mismatch = current.copy(
                        activationStatus = EngineActivationStatus.VERSION_MISMATCH,
                        pendingTargetEngine = null,
                        lastError = "Version mismatch for ${acknowledged.activeEngineId.name}: ${acknowledged.engineVersion}"
                    )
                    onSelectionUpdated(mismatch)
                    return@fold EngineSwitchResult.VersionMismatch(mismatch, acknowledged.engineVersion)
                }

                val verified = acknowledged.copy(
                    activationStatus = EngineActivationStatus.ACTIVE,
                    pendingTargetEngine = null,
                    lastError = null,
                    cloudVerified = true
                )
                repository.saveCached(verified)
                onSelectionUpdated(verified)
                EngineSwitchResult.Activated(verified)
            },
            onFailure = { err ->
                val msg = err.message ?: "Cloud rejected or could not confirm engine switch."
                val retained = current.copy(
                    activationStatus = EngineActivationStatus.SWITCH_FAILED,
                    pendingTargetEngine = null,
                    lastError = "$msg Retained verified engine: ${current.activeEngineId.name}."
                )
                // Persist last verified engine untouched so restart never shows an unconfirmed engine
                repository.saveCached(current.copy(pendingTargetEngine = null))
                onSelectionUpdated(retained)
                EngineSwitchResult.Failed(retained, retained.lastError!!)
            }
        )
    }
}

/**
 * Single authoritative EngineSelectionManager shared across FuturesViewModel,
 * OrionEngineViewModel, FuturesRepository, CloudScannerRepository, and all Compose screens.
 */
class EngineSelectionManager(
    private val repository: EngineConfigurationRepository
) : ActiveEngineProvider {
    private val switchMutex = Mutex()
    private val _selection = MutableStateFlow(repository.loadCached())
    override val selection: StateFlow<VerifiedEngineSelection> = _selection.asStateFlow()

    private val syncController = EngineSyncController(repository) { next ->
        _selection.value = next
    }
    private val activationController = EngineActivationController(repository) { next ->
        _selection.value = next
    }

    suspend fun syncWithCloud(): Result<VerifiedEngineSelection> {
        if (!switchMutex.tryLock()) {
            return Result.failure(IllegalStateException("Engine switch already in progress."))
        }
        return try {
            syncController.syncFromCloud(_selection.value)
        } finally {
            switchMutex.unlock()
        }
    }

    suspend fun switchEngine(
        targetEngine: EngineId,
        explicitUserApproval: Boolean = true
    ): EngineSwitchResult {
        if (!switchMutex.tryLock()) {
            return EngineSwitchResult.Busy(_selection.value)
        }
        return try {
            activationController.activate(
                current = _selection.value,
                targetEngine = targetEngine,
                explicitUserApproval = explicitUserApproval
            )
        } finally {
            switchMutex.unlock()
        }
    }

    suspend fun setShadowMode(enabled: Boolean): Result<VerifiedEngineSelection> {
        if (!switchMutex.tryLock()) {
            return Result.failure(IllegalStateException("Engine update already in progress."))
        }
        return try {
            val res = repository.cloudTransport.updateShadowMode(enabled)
            res.onSuccess { updated ->
                val merged = _selection.value.copy(
                    orionShadowModeEnabled = updated.orionShadowModeEnabled,
                    selectionRevision = maxOf(_selection.value.selectionRevision, updated.selectionRevision),
                    updatedAt = updated.updatedAt,
                    lastError = null
                )
                repository.saveCached(merged)
                _selection.value = merged
            }
            res
        } finally {
            switchMutex.unlock()
        }
    }

    companion object {
        @Volatile
        private var instance: EngineSelectionManager? = null

        fun getInstance(context: Context): EngineSelectionManager {
            return instance ?: synchronized(this) {
                instance ?: run {
                    val appCtx = context.applicationContext
                    val authRepo = SupabaseAuthRepository(appCtx)
                    val repo = EngineConfigurationRepository(
                        localStore = SharedPrefsEngineLocalStore(appCtx),
                        cloudTransport = SupabaseEngineCloudTransport(authRepo)
                    )
                    EngineSelectionManager(repo).also { instance = it }
                }
            }
        }
    }
}
