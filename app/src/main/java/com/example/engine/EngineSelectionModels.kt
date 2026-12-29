package com.example.engine

import kotlinx.coroutines.flow.StateFlow

/**
 * Authoritative Engine Selection Models shared by the entire FuturePlus Android app.
 * Single source of truth for ATLAS & ORION production routing.
 */
enum class EngineId {
    ATLAS,
    ORION;

    companion object {
        fun fromRaw(raw: String?): EngineId =
            if (raw?.trim().equals("ORION", ignoreCase = true)) ORION else ATLAS
    }
}

enum class EngineActivationStatus {
    SWITCH_PENDING,
    SYNC_PENDING,
    ACTIVE,
    SWITCH_FAILED,
    VERSION_MISMATCH;

    val isVerifiedActive: Boolean
        get() = this == ACTIVE

    val displayLabel: String
        get() = when (this) {
            SWITCH_PENDING -> "Switching…"
            SYNC_PENDING -> "Sync Pending"
            ACTIVE -> "Active"
            SWITCH_FAILED -> "Switch Failed"
            VERSION_MISMATCH -> "Version Mismatch"
        }

    companion object {
        fun fromRaw(raw: String?): EngineActivationStatus =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: ACTIVE
    }
}

object EngineConstants {
    const val ATLAS_ENGINE_VERSION = "v4-adaptive-persistence"
    const val ATLAS_CONFIG_VERSION = "atlas-cfg-1.0.0"
    const val ORION_ENGINE_VERSION = "orion-1.2.0"
    const val ORION_CONFIG_VERSION = "orion-cfg-1.2.0"

    val COMPATIBLE_ATLAS_VERSIONS = setOf("v4-adaptive-persistence", "v2-parity", "atlas-v4.0")
    val COMPATIBLE_ORION_VERSIONS = setOf("orion-1.0.0", "orion-1.2.0")

    fun defaultEngineVersion(engineId: EngineId): String =
        if (engineId == EngineId.ORION) ORION_ENGINE_VERSION else ATLAS_ENGINE_VERSION

    fun defaultConfigVersion(engineId: EngineId): String =
        if (engineId == EngineId.ORION) ORION_CONFIG_VERSION else ATLAS_CONFIG_VERSION

    fun isCompatibleVersion(engineId: EngineId, engineVersion: String?): Boolean {
        val v = engineVersion?.trim().orEmpty()
        if (v.isBlank()) return true
        return if (engineId == EngineId.ORION) {
            v in COMPATIBLE_ORION_VERSIONS || v.startsWith("orion-1.")
        } else {
            v in COMPATIBLE_ATLAS_VERSIONS || v.startsWith("v4-") || v.startsWith("atlas-")
        }
    }
}

/**
 * Verified per-user engine selection record synchronized with Supabase Cloud.
 * Never shows `ACTIVE` for a newly requested engine until Cloud acknowledges.
 */
data class VerifiedEngineSelection(
    val userId: String? = null,
    val activeEngineId: EngineId = EngineId.ATLAS,
    val engineVersion: String = EngineConstants.ATLAS_ENGINE_VERSION,
    val configurationVersion: String = EngineConstants.ATLAS_CONFIG_VERSION,
    val selectionRevision: Long = 1L,
    val activationStatus: EngineActivationStatus = EngineActivationStatus.ACTIVE,
    val activationTimestamp: String? = null,
    val updatedAt: String? = null,
    val orionShadowModeEnabled: Boolean = true,
    val orionProductionApproved: Boolean = false,
    val liveAutoTradingEnabled: Boolean = false,
    val pendingTargetEngine: EngineId? = null,
    val lastError: String? = null,
    val cloudVerified: Boolean = false
) {
    val activeEngineName: String
        get() = activeEngineId.name

    fun isOrionProductionActive(): Boolean =
        activeEngineId == EngineId.ORION &&
            orionProductionApproved &&
            activationStatus == EngineActivationStatus.ACTIVE
}

/**
 * Read-only provider interface injected into ViewModels, repositories, and UI screens.
 */
interface ActiveEngineProvider {
    val selection: StateFlow<VerifiedEngineSelection>

    val currentSelection: VerifiedEngineSelection
        get() = selection.value

    val activeEngineId: EngineId
        get() = selection.value.activeEngineId
}

/**
 * Sealed result returned by `EngineSelectionManager.switchEngine(...)`.
 */
sealed class EngineSwitchResult {
    data class Activated(val selection: VerifiedEngineSelection) : EngineSwitchResult()
    data class Failed(val retainedSelection: VerifiedEngineSelection, val reason: String) : EngineSwitchResult()
    data class VersionMismatch(val retainedSelection: VerifiedEngineSelection, val reportedVersion: String) : EngineSwitchResult()
    data class Busy(val currentSelection: VerifiedEngineSelection) : EngineSwitchResult()
}

/**
 * Transport abstraction so switching & sync logic can be thoroughly tested in JVM unit tests.
 */
interface EngineCloudTransport {
    suspend fun fetchServerSelection(): Result<VerifiedEngineSelection>
    suspend fun submitEngineSwitch(
        targetEngine: EngineId,
        expectedRevision: Long?,
        explicitUserApproval: Boolean
    ): Result<VerifiedEngineSelection>
    suspend fun updateShadowMode(enabled: Boolean): Result<VerifiedEngineSelection>
    suspend fun hasAuthenticatedSession(): Boolean
}

/**
 * Persistence abstraction for the local verified engine cache.
 */
interface EngineSelectionLocalStore {
    fun load(): VerifiedEngineSelection
    fun save(selection: VerifiedEngineSelection)
}
