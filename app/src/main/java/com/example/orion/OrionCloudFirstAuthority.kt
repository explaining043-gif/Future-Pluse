package com.example.orion

/**
 * Pure Phase 17 Cloud-First Signal Authority & Phase 21 ATLAS/ORION Isolation helper.
 *
 * Rules:
 *  - Cloud is the canonical authority for ORION decisions.
 *  - Android NEVER silently invalidates a Cloud CONFIRMED decision if local disagrees;
 *    it displays the authoritative Cloud decision and logs a discrepancy record.
 *  - When local data is insufficient, Android reports DATA_PENDING.
 *  - Rejects mixing ATLAS results into ORION views.
 */
object OrionCloudFirstAuthority {

    fun isStrictOrionDecision(engineId: String?): Boolean =
        engineId?.trim().equals("ORION", ignoreCase = true)

    fun resolveDisplayStatus(
        cloudDecision: OrionDecisionUi?,
        hasLocalData: Boolean,
        localSaysNoTrade: Boolean
    ): Pair<OrionStatus, OrionCloudDiscrepancy?> {
        if (cloudDecision == null) {
            return OrionStatus.DATA_PENDING to null
        }
        if (!isStrictOrionDecision(cloudDecision.engineId)) {
            return OrionStatus.REJECTED to OrionCloudDiscrepancy(
                signalId = cloudDecision.signalId,
                cloudStatus = cloudDecision.status,
                localAssessment = "ENGINE_ISOLATION_VIOLATION",
                note = "Blocked non-ORION decision (${cloudDecision.engineId}) from entering ORION view."
            )
        }
        if (!hasLocalData && cloudDecision.status == OrionStatus.DATA_PENDING) {
            return OrionStatus.DATA_PENDING to null
        }
        if (cloudDecision.status == OrionStatus.CONFIRMED && localSaysNoTrade) {
            return OrionStatus.CONFIRMED to OrionCloudDiscrepancy(
                signalId = cloudDecision.signalId,
                cloudStatus = OrionStatus.CONFIRMED,
                localAssessment = "LOCAL_NO_TRADE",
                note = "Cloud-First authority preserved: displaying Cloud CONFIRMED while recording local disagreement."
            )
        }
        return cloudDecision.status to null
    }

    fun isShadowModeSafe(preferences: OrionEnginePreferences): Boolean {
        if (!preferences.orionProductionApproved && preferences.activeEngine.equals("ORION", ignoreCase = true)) {
            return false
        }
        return !preferences.liveAutoTradingEnabled
    }
}
