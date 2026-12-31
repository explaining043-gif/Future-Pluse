package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import com.example.notifications.SignalNotificationHelper
import com.example.ai.ensureFirebaseApp
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

private val Context.fcmDataStore: DataStore<Preferences> by preferencesDataStore(name = "futures_fcm_store")

data class FcmSyncState(
    val deviceId: String = "",
    val fcmToken: String? = null,
    val lastSyncedToken: String? = null,
    val lastSyncedAtMillis: Long? = null,
    val supabaseConfigured: Boolean = false,
    val syncStatusMessage: String = "Initializing FCM..."
) {
    val isSynced: Boolean
        get() = !fcmToken.isNullOrBlank() && fcmToken == lastSyncedToken
}

class FcmTokenRepository(private val context: Context) {

    private object Keys {
        val DEVICE_ID = stringPreferencesKey("fcm_device_id")
        val FCM_TOKEN = stringPreferencesKey("fcm_token")
        val LAST_SYNCED_TOKEN = stringPreferencesKey("fcm_last_synced_token")
        val LAST_SYNCED_AT = longPreferencesKey("fcm_last_synced_at")
        val LAST_SYNC_STATUS = stringPreferencesKey("fcm_last_sync_status")
    }

    val syncStateFlow: Flow<FcmSyncState> = context.fcmDataStore.data.map { prefs ->
        val configured = isSupabaseConfigured(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY)
        val fallbackStatus = if (configured) {
            "Waiting for FCM token..."
        } else if (BuildConfig.SUPABASE_SERVICE_ROLE_BLOCKED || isServiceRoleKey(BuildConfig.SUPABASE_ANON_KEY)) {
            "FCM ready • Replace secret key in SUPABASE_ANON_KEY with Publishable/Anon key"
        } else {
            "FCM ready • Add SUPABASE_URL & SUPABASE_ANON_KEY in AI Studio Secrets"
        }
        FcmSyncState(
            deviceId = prefs[Keys.DEVICE_ID].orEmpty(),
            fcmToken = prefs[Keys.FCM_TOKEN],
            lastSyncedToken = prefs[Keys.LAST_SYNCED_TOKEN],
            lastSyncedAtMillis = prefs[Keys.LAST_SYNCED_AT],
            supabaseConfigured = configured,
            syncStatusMessage = prefs[Keys.LAST_SYNC_STATUS] ?: fallbackStatus
        )
    }

    suspend fun getOrCreateDeviceId(): String {
        val existing = context.fcmDataStore.data.first()[Keys.DEVICE_ID]
        if (!existing.isNullOrBlank()) return existing
        val generated = UUID.randomUUID().toString()
        context.fcmDataStore.edit { prefs ->
            val current = prefs[Keys.DEVICE_ID]
            if (current.isNullOrBlank()) {
                prefs[Keys.DEVICE_ID] = generated
            }
        }
        return context.fcmDataStore.data.first()[Keys.DEVICE_ID] ?: generated
    }

    suspend fun fetchAndSyncCurrentToken(
        notificationsEnabled: Boolean = SignalNotificationHelper.areNotificationsAllowed(context),
        userId: String? = null,
        userAccessToken: String? = null
    ): FcmSyncState {
        val deviceId = getOrCreateDeviceId()
        val fetchedToken = fetchFirebaseTokenOrNull()
        val effectiveToken = fetchedToken ?: context.fcmDataStore.data.first()[Keys.FCM_TOKEN]
        if (effectiveToken.isNullOrBlank()) {
            updateSyncStatus(
                deviceId = deviceId,
                token = null,
                syncedToken = null,
                syncedAt = null,
                status = "Unable to retrieve FCM token yet (checking Play Services / Firebase config)"
            )
            return syncStateFlow.first()
        }
        return saveAndSyncToken(
            token = effectiveToken,
            notificationsEnabled = notificationsEnabled,
            userId = userId,
            userAccessToken = userAccessToken,
            forceSync = true
        )
    }

    suspend fun saveAndSyncToken(
        token: String,
        notificationsEnabled: Boolean = SignalNotificationHelper.areNotificationsAllowed(context),
        userId: String? = null,
        userAccessToken: String? = null,
        forceSync: Boolean = false
    ): FcmSyncState {
        val cleanToken = token.trim()
        if (cleanToken.isBlank()) return syncStateFlow.first()

        val deviceId = getOrCreateDeviceId()
        val prefs = context.fcmDataStore.data.first()
        val alreadySynced = prefs[Keys.LAST_SYNCED_TOKEN] == cleanToken && !forceSync

        context.fcmDataStore.edit { mutable ->
            mutable[Keys.DEVICE_ID] = deviceId
            mutable[Keys.FCM_TOKEN] = cleanToken
        }

        if (alreadySynced) {
            return syncStateFlow.first()
        }

        val baseUrl = cleanConfigValue(BuildConfig.SUPABASE_URL)
        val anonKey = cleanConfigValue(BuildConfig.SUPABASE_ANON_KEY)
        val configError = configurationErrorMessage(baseUrl, anonKey)
        if (configError != null) {
            val shortStatus = if (BuildConfig.SUPABASE_SERVICE_ROLE_BLOCKED || isServiceRoleKey(anonKey)) {
                "FCM token cached locally • Secret key blocked; use Publishable/Anon key"
            } else {
                "FCM token cached locally • Add SUPABASE_URL & SUPABASE_ANON_KEY in Secrets to sync"
            }
            updateSyncStatus(
                deviceId = deviceId,
                token = cleanToken,
                syncedToken = prefs[Keys.LAST_SYNCED_TOKEN],
                syncedAt = prefs[Keys.LAST_SYNCED_AT],
                status = shortStatus
            )
            return syncStateFlow.first()
        }

        return syncTokenWithSupabase(
            baseUrl = baseUrl,
            anonKey = anonKey,
            deviceId = deviceId,
            token = cleanToken,
            notificationsEnabled = notificationsEnabled,
            userId = userId,
            userAccessToken = userAccessToken
        )
    }

    private suspend fun syncTokenWithSupabase(
        baseUrl: String,
        anonKey: String,
        deviceId: String,
        token: String,
        notificationsEnabled: Boolean,
        userId: String?,
        userAccessToken: String?
    ): FcmSyncState {
        val normalizedUrl = normalizeBaseUrl(baseUrl)
        val authHeader = buildAuthorizationHeader(anonKey, userAccessToken)
        var userBoundFallback = false
        val result = runCatching {
            val api = createSupabaseApi(normalizedUrl)
            val rpcPayload = SupabaseFcmTokenRpcRequestDto(
                deviceId = deviceId,
                fcmToken = token,
                platform = "android",
                appId = BuildConfig.APPLICATION_ID,
                appVersion = BuildConfig.VERSION_NAME,
                notificationsEnabled = notificationsEnabled,
                userId = userId
            )
            val firstResp = api.upsertDeviceTokenRpc(
                apiKey = anonKey,
                authorization = authHeader,
                body = rpcPayload
            )
            if (!firstResp.isSuccessful && userId != null && (firstResp.code() == 400 || firstResp.code() == 401 || firstResp.code() == 403)) {
                userBoundFallback = true
                api.upsertDeviceTokenRpc(
                    apiKey = anonKey,
                    authorization = buildAuthorizationHeader(anonKey, null),
                    body = rpcPayload.copy(userId = null)
                )
            } else {
                firstResp
            }
        }

        val now = System.currentTimeMillis()
        result.fold(
            onSuccess = { response ->
                if (response.isSuccessful) {
                    val statusMsg = if (userBoundFallback) {
                        "FCM token synced (account link retry pending — sign in again if auto-mgmt alerts stop)"
                    } else {
                        "FCM token synced to Supabase"
                    }
                    updateSyncStatus(
                        deviceId = deviceId,
                        token = token,
                        syncedToken = token,
                        syncedAt = now,
                        status = statusMsg
                    )
                } else {
                    val code = response.code()
                    updateSyncStatus(
                        deviceId = deviceId,
                        token = token,
                        syncedToken = null,
                        syncedAt = null,
                        status = "Supabase sync pending (HTTP $code — check fcm_device_tokens table / RLS)"
                    )
                }
            },
            onFailure = { err ->
                updateSyncStatus(
                    deviceId = deviceId,
                    token = token,
                    syncedToken = null,
                    syncedAt = null,
                    status = "Supabase sync offline (${err.localizedMessage ?: "network error"})"
                )
            }
        )
        return syncStateFlow.first()
    }

    private suspend fun updateSyncStatus(
        deviceId: String,
        token: String?,
        syncedToken: String?,
        syncedAt: Long?,
        status: String
    ) {
        context.fcmDataStore.edit { prefs ->
            prefs[Keys.DEVICE_ID] = deviceId
            if (token != null) prefs[Keys.FCM_TOKEN] = token
            if (syncedToken != null) prefs[Keys.LAST_SYNCED_TOKEN] = syncedToken
            if (syncedAt != null) prefs[Keys.LAST_SYNCED_AT] = syncedAt
            prefs[Keys.LAST_SYNC_STATUS] = status
        }
    }

    private suspend fun fetchFirebaseTokenOrNull(): String? = suspendCancellableCoroutine { cont ->
        runCatching {
            val appContext = context.applicationContext ?: context
            ensureFirebaseApp(appContext)
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (cont.isActive) {
                    cont.resume(if (task.isSuccessful) task.result else null)
                }
            }
        }.onFailure {
            if (cont.isActive) cont.resume(null)
        }
    }

    companion object {
        fun cleanConfigValue(raw: String?): String {
            var value = raw?.trim().orEmpty()
            if ((value.startsWith("\"") && value.endsWith("\"") && value.length >= 2) ||
                (value.startsWith("'") && value.endsWith("'") && value.length >= 2)
            ) {
                value = value.substring(1, value.length - 1).trim()
            }
            return value
        }

        fun isServiceRoleKey(key: String?): Boolean {
            val clean = cleanConfigValue(key)
            if (clean.startsWith("sb_secret_", ignoreCase = true)) return true
            val parts = clean.split('.')
            if (parts.size == 3 && clean.startsWith("eyJ")) {
                val payload = decodeBase64UrlUtf8(parts[1]).orEmpty()
                if (Regex("\"role\"\\s*:\\s*\"service_role\"").containsMatchIn(payload)) {
                    return true
                }
            }
            return false
        }

        private fun decodeBase64UrlUtf8(segment: String): String? {
            if (segment.isBlank()) return null
            val bytes = ArrayList<Byte>(segment.length * 3 / 4)
            var buffer = 0
            var bitsCollected = 0
            for (ch in segment) {
                if (ch == '=') break
                val val6 = when (ch) {
                    in 'A'..'Z' -> ch.code - 'A'.code
                    in 'a'..'z' -> ch.code - 'a'.code + 26
                    in '0'..'9' -> ch.code - '0'.code + 52
                    '-', '+' -> 62
                    '_', '/' -> 63
                    else -> return null
                }
                buffer = (buffer shl 6) or val6
                bitsCollected += 6
                if (bitsCollected >= 8) {
                    bitsCollected -= 8
                    bytes.add(((buffer shr bitsCollected) and 0xFF).toByte())
                }
            }
            return bytes.toByteArray().toString(Charsets.UTF_8)
        }

        fun isSupabaseConfigured(url: String?, anonKey: String?): Boolean {
            val cleanUrl = cleanConfigValue(url)
            val cleanKey = cleanConfigValue(anonKey)
            if (cleanUrl.isBlank() || cleanKey.isBlank()) return false
            if (cleanUrl.contains("YOUR_", ignoreCase = true) || cleanKey.contains("YOUR_", ignoreCase = true)) {
                return false
            }
            if (isServiceRoleKey(cleanKey)) return false
            if (!cleanUrl.startsWith("https://", ignoreCase = true)) return false
            val host = runCatching { java.net.URI(cleanUrl).host }.getOrNull()
            if (host.isNullOrBlank()) return false
            return cleanKey.length >= 20
        }

        fun configurationErrorMessage(
            url: String? = BuildConfig.SUPABASE_URL,
            anonKey: String? = BuildConfig.SUPABASE_ANON_KEY,
            serviceRoleBlocked: Boolean = BuildConfig.SUPABASE_SERVICE_ROLE_BLOCKED
        ): String? {
            if (serviceRoleBlocked || isServiceRoleKey(anonKey)) {
                return "Security block: SUPABASE_ANON_KEY contains a secret/service-role key, which cannot be shipped in an Android APK. Replace it in AI Studio Secrets (or GitHub Actions Secrets) with your Supabase Publishable (sb_publishable_...) or Anon public key."
            }
            if (isSupabaseConfigured(url, anonKey)) return null
            return "Supabase is not configured yet. Add SUPABASE_URL and SUPABASE_ANON_KEY in AI Studio Secrets or GitHub Actions Secrets."
        }

        fun buildAuthorizationHeader(apiKey: String, userAccessToken: String? = null): String? {
            val userJwt = userAccessToken?.trim()
            if (!userJwt.isNullOrBlank()) return "Bearer $userJwt"
            val cleanKey = apiKey.trim()
            if (cleanKey.startsWith("sb_publishable_", ignoreCase = true)) return null
            val looksLikeJwt = cleanKey.startsWith("eyJ") && cleanKey.count { it == '.' } == 2
            return if (looksLikeJwt) "Bearer $cleanKey" else null
        }

        fun normalizeBaseUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            return if (trimmed.endsWith("/")) trimmed else "$trimmed/"
        }

        fun formatIso8601Utc(millis: Long): String {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            return fmt.format(Date(millis))
        }

        fun createSupabaseApi(baseUrl: String): SupabaseDeviceTokenApi {
            val client = OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            val moshi = Moshi.Builder()
                .addLast(KotlinJsonAdapterFactory())
                .build()
            return Retrofit.Builder()
                .baseUrl(normalizeBaseUrl(baseUrl))
                .client(client)
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build()
                .create(SupabaseDeviceTokenApi::class.java)
        }
    }
}
