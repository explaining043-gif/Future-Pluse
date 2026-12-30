package com.example.engine

import android.content.Context
import com.example.BuildConfig
import com.example.data.FcmTokenRepository
import com.example.data.SupabaseAuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Single authoritative local cache + Cloud transport for user engine selection.
 * Replaces isolated `orion_engine_prefs` switching with a unified acknowledged repository.
 */
class SharedPrefsEngineLocalStore(context: Context) : EngineSelectionLocalStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val legacyOrionPrefs = context.applicationContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): VerifiedEngineSelection {
        val hasPrimary = prefs.contains(KEY_ACTIVE_ENGINE_ID)
        val rawEngine = if (hasPrimary) {
            prefs.getString(KEY_ACTIVE_ENGINE_ID, "ATLAS")
        } else {
            // One-time safe migration: only retain ATLAS from legacy prefs unless Cloud re-verifies ORION
            val legacy = legacyOrionPrefs.getString("active_engine", "ATLAS")
            val legacyApproved = legacyOrionPrefs.getBoolean("orion_production_approved", false)
            if (legacy.equals("ORION", ignoreCase = true) && legacyApproved) "ORION" else "ATLAS"
        }
        val engineId = EngineId.fromRaw(rawEngine)
        val approved = if (hasPrimary) {
            prefs.getBoolean(KEY_ORION_APPROVED, false)
        } else {
            legacyOrionPrefs.getBoolean("orion_production_approved", false)
        }
        val tritonApproved = if (hasPrimary) prefs.getBoolean(KEY_TRITON_APPROVED, false) else false
        val effectiveEngine = when {
            engineId == EngineId.ORION && approved -> EngineId.ORION
            engineId == EngineId.TRITON && tritonApproved -> EngineId.TRITON
            else -> EngineId.ATLAS
        }
        val status = EngineActivationStatus.fromRaw(prefs.getString(KEY_ACTIVATION_STATUS, "ACTIVE"))
        val cloudVerified = prefs.getBoolean(KEY_CLOUD_VERIFIED, false)

        return VerifiedEngineSelection(
            userId = prefs.getString(KEY_USER_ID, null),
            activeEngineId = effectiveEngine,
            engineVersion = prefs.getString(KEY_ENGINE_VERSION, EngineConstants.defaultEngineVersion(effectiveEngine))
                ?: EngineConstants.defaultEngineVersion(effectiveEngine),
            configurationVersion = prefs.getString(KEY_CONFIG_VERSION, EngineConstants.defaultConfigVersion(effectiveEngine))
                ?: EngineConstants.defaultConfigVersion(effectiveEngine),
            selectionRevision = prefs.getLong(KEY_SELECTION_REVISION, 1L).coerceAtLeast(1L),
            activationStatus = if (status == EngineActivationStatus.SWITCH_PENDING) {
                EngineActivationStatus.SYNC_PENDING
            } else {
                status
            },
            activationTimestamp = prefs.getString(KEY_ACTIVATION_TS, null),
            updatedAt = prefs.getString(KEY_UPDATED_AT, null),
            orionShadowModeEnabled = prefs.getBoolean(KEY_SHADOW_MODE, true),
            orionProductionApproved = approved,
            tritonProductionApproved = tritonApproved,
            liveAutoTradingEnabled = false,
            cloudVerified = cloudVerified
        )
    }

    override fun save(selection: VerifiedEngineSelection) {
        prefs.edit()
            .putString(KEY_USER_ID, selection.userId)
            .putString(KEY_ACTIVE_ENGINE_ID, selection.activeEngineId.name)
            .putString(KEY_ENGINE_VERSION, selection.engineVersion)
            .putString(KEY_CONFIG_VERSION, selection.configurationVersion)
            .putLong(KEY_SELECTION_REVISION, selection.selectionRevision.coerceAtLeast(1L))
            .putString(KEY_ACTIVATION_STATUS, selection.activationStatus.name)
            .putString(KEY_ACTIVATION_TS, selection.activationTimestamp)
            .putString(KEY_UPDATED_AT, selection.updatedAt)
            .putBoolean(KEY_SHADOW_MODE, selection.orionShadowModeEnabled)
            .putBoolean(KEY_ORION_APPROVED, selection.orionProductionApproved)
            .putBoolean(KEY_TRITON_APPROVED, selection.tritonProductionApproved)
            .putBoolean(KEY_CLOUD_VERIFIED, selection.cloudVerified)
            .apply()

        // Keep legacy key mirrored strictly as read-only backup for older views
        legacyOrionPrefs.edit()
            .putString("active_engine", selection.activeEngineId.name)
            .putBoolean("orion_shadow_mode_enabled", selection.orionShadowModeEnabled)
            .putBoolean("orion_production_approved", selection.orionProductionApproved)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "futureplus_engine_selection_v1"
        private const val LEGACY_PREFS_NAME = "orion_engine_prefs"
        private const val KEY_USER_ID = "user_id"
        private const val KEY_ACTIVE_ENGINE_ID = "active_engine_id"
        private const val KEY_ENGINE_VERSION = "engine_version"
        private const val KEY_CONFIG_VERSION = "configuration_version"
        private const val KEY_SELECTION_REVISION = "selection_revision"
        private const val KEY_ACTIVATION_STATUS = "activation_status"
        private const val KEY_ACTIVATION_TS = "activation_timestamp"
        private const val KEY_UPDATED_AT = "updated_at"
        private const val KEY_SHADOW_MODE = "orion_shadow_mode_enabled"
        private const val KEY_ORION_APPROVED = "orion_production_approved"
        private const val KEY_TRITON_APPROVED = "triton_production_approved"
        private const val KEY_CLOUD_VERIFIED = "cloud_verified"
    }
}

class SupabaseEngineCloudTransport(
    private val authRepository: SupabaseAuthRepository
) : EngineCloudTransport {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun functionUrl(): String? {
        val base = FcmTokenRepository.cleanConfigValue(BuildConfig.SUPABASE_URL).trimEnd('/')
        if (base.isBlank() || !base.startsWith("http")) return null
        return "$base/functions/v1/orion-engine"
    }

    private fun anonKey(): String = FcmTokenRepository.cleanConfigValue(BuildConfig.SUPABASE_ANON_KEY)

    private suspend fun authorizedBuilder(url: String): Result<Request.Builder> {
        val token = authRepository.getValidAccessToken()
            ?: return Result.failure(IllegalStateException("Sign in to your FuturePlus account to verify and switch engines with Cloud."))
        val apiKey = anonKey()
        if (apiKey.isBlank()) {
            return Result.failure(IllegalStateException("Supabase configuration missing."))
        }
        return Result.success(
            Request.Builder()
                .url(url)
                .addHeader("apikey", apiKey)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Content-Type", "application/json")
        )
    }

    override suspend fun hasAuthenticatedSession(): Boolean =
        runCatching { authRepository.getValidAccessToken() != null }.getOrDefault(false)

    override suspend fun fetchServerSelection(): Result<VerifiedEngineSelection> = withContext(Dispatchers.IO) {
        val url = functionUrl() ?: return@withContext Result.failure(IllegalStateException("Supabase URL not configured."))
        val builder = authorizedBuilder(url).getOrElse { return@withContext Result.failure(it) }
        runCatching {
            client.newCall(builder.get().build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = extractServerError(resp.code, raw, "verifying engine selection")
                    throw IllegalStateException(err)
                }
                val root = JSONObject(raw)
                val prefs = root.optJSONObject("preferences")
                    ?: throw IllegalStateException("Cloud response missing verified preferences object.")
                parseSelection(prefs)
            }
        }
    }

    override suspend fun submitEngineSwitch(
        targetEngine: EngineId,
        expectedRevision: Long?,
        explicitUserApproval: Boolean
    ): Result<VerifiedEngineSelection> = withContext(Dispatchers.IO) {
        val url = functionUrl() ?: return@withContext Result.failure(IllegalStateException("Supabase URL not configured."))
        val builder = authorizedBuilder(url).getOrElse { return@withContext Result.failure(it) }
        val payload = JSONObject()
            .put("action", "update_preferences")
            .put("active_engine", targetEngine.name)
            .put("explicit_user_approval", explicitUserApproval)
        if (expectedRevision != null && expectedRevision > 0L) {
            payload.put("expected_revision", expectedRevision)
        }
        runCatching {
            client.newCall(builder.post(payload.toString().toRequestBody(jsonMedia)).build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = extractServerError(resp.code, raw, "switching engine to ${targetEngine.name}")
                    throw IllegalStateException(err)
                }
                val root = JSONObject(raw)
                val prefs = root.optJSONObject("preferences")
                    ?: throw IllegalStateException("Cloud did not acknowledge engine switch.")
                parseSelection(prefs)
            }
        }
    }

    override suspend fun updateShadowMode(enabled: Boolean): Result<VerifiedEngineSelection> = withContext(Dispatchers.IO) {
        val url = functionUrl() ?: return@withContext Result.failure(IllegalStateException("Supabase URL not configured."))
        val builder = authorizedBuilder(url).getOrElse { return@withContext Result.failure(it) }
        val payload = JSONObject()
            .put("action", "update_preferences")
            .put("orion_shadow_mode_enabled", enabled)
            .toString()
        runCatching {
            client.newCall(builder.post(payload.toRequestBody(jsonMedia)).build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = extractServerError(resp.code, raw, "updating ORION Shadow Mode")
                    throw IllegalStateException(err)
                }
                val prefs = JSONObject(raw).getJSONObject("preferences")
                parseSelection(prefs)
            }
        }
    }

    private fun extractServerError(code: Int, raw: String, context: String): String {
        val serverMsg = runCatching { JSONObject(raw).optString("error") }.getOrNull().orEmpty()
        if (serverMsg.isNotBlank()) return serverMsg
        if (code == 404) {
            return "Cloud engine function 'orion-engine' is not deployed yet (HTTP 404)."
        }
        if (code == 409) {
            return "Conflicting concurrent engine switch detected (HTTP 409). Please refresh and try again."
        }
        return "HTTP $code while $context"
    }

    private fun parseSelection(obj: JSONObject): VerifiedEngineSelection {
        val rawEngine = obj.optString("active_engine_id").ifBlank { obj.optString("active_engine", "ATLAS") }
        val engineId = EngineId.fromRaw(rawEngine)
        val approved = obj.optBoolean("orion_production_approved", false)
        val tritonApproved = obj.optBoolean("triton_production_approved", false)
        val effectiveEngine = when {
            engineId == EngineId.ORION && approved -> EngineId.ORION
            engineId == EngineId.TRITON && tritonApproved -> EngineId.TRITON
            else -> EngineId.ATLAS
        }
        val version = obj.optString("engine_version").ifBlank { EngineConstants.defaultEngineVersion(effectiveEngine) }
        val configVersion = obj.optString("configuration_version")
            .ifBlank { obj.optString("engine_config_version") }
            .ifBlank { EngineConstants.defaultConfigVersion(effectiveEngine) }
        return VerifiedEngineSelection(
            userId = obj.optString("user_id").takeIf { it.isNotBlank() && it != "null" },
            activeEngineId = effectiveEngine,
            engineVersion = version,
            configurationVersion = configVersion,
            selectionRevision = obj.optLong("selection_revision", 1L).coerceAtLeast(1L),
            activationStatus = EngineActivationStatus.fromRaw(obj.optString("activation_status", "ACTIVE")),
            activationTimestamp = obj.optString("activation_timestamp").takeIf { it.isNotBlank() && it != "null" },
            updatedAt = obj.optString("updated_at").takeIf { it.isNotBlank() && it != "null" },
            orionShadowModeEnabled = obj.optBoolean("orion_shadow_mode_enabled", true),
            orionProductionApproved = approved,
            tritonProductionApproved = tritonApproved,
            liveAutoTradingEnabled = false,
            cloudVerified = true
        )
    }
}

/**
 * Coordinates repository access for both engine selection and configuration sync.
 */
class EngineConfigurationRepository(
    val localStore: EngineSelectionLocalStore,
    val cloudTransport: EngineCloudTransport
) {
    fun loadCached(): VerifiedEngineSelection = localStore.load()
    fun saveCached(selection: VerifiedEngineSelection) = localStore.save(selection)
}
