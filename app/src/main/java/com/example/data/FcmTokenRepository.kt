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
        FcmSyncState(
            deviceId = prefs[Keys.DEVICE_ID].orEmpty(),
            fcmToken = prefs[Keys.FCM_TOKEN],
            lastSyncedToken = prefs[Keys.LAST_SYNCED_TOKEN],
            lastSyncedAtMillis = prefs[Keys.LAST_SYNCED_AT],
            supabaseConfigured = configured,
            syncStatusMessage = prefs[Keys.LAST_SYNC_STATUS] ?: if (configured) {
                "Waiting for FCM token..."
            } else {
                "FCM ready • Add SUPABASE_URL & SUPABASE_ANON_KEY in AI Studio Secrets"
            }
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
        notificationsEnabled: Boolean = SignalNotificationHelper.hasNotificationPermission(context),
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
        notificationsEnabled: Boolean = SignalNotificationHelper.hasNotificationPermission(context),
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

        val baseUrl = BuildConfig.SUPABASE_URL.trim()
        val anonKey = BuildConfig.SUPABASE_ANON_KEY.trim()
        if (!isSupabaseConfigured(baseUrl, anonKey)) {
            updateSyncStatus(
                deviceId = deviceId,
                token = cleanToken,
                syncedToken = prefs[Keys.LAST_SYNCED_TOKEN],
                syncedAt = prefs[Keys.LAST_SYNCED_AT],
                status = "FCM token cached locally • Add SUPABASE_URL & SUPABASE_ANON_KEY in Secrets to sync"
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
        val result = runCatching {
            val api = createSupabaseApi(normalizedUrl)
            val payload = SupabaseFcmTokenUpsertDto(
                deviceId = deviceId,
                userId = userId,
                fcmToken = token,
                platform = "android",
                appId = BuildConfig.APPLICATION_ID,
                appVersion = BuildConfig.VERSION_NAME,
                notificationsEnabled = notificationsEnabled,
                updatedAtIso = formatIso8601Utc(System.currentTimeMillis())
            )
            val firstResp = api.upsertDeviceToken(
                apiKey = anonKey,
                authorization = authHeader,
                body = payload
            )
            if (!firstResp.isSuccessful && userId != null && (firstResp.code() == 400 || firstResp.code() == 404)) {
                api.upsertDeviceToken(
                    apiKey = anonKey,
                    authorization = buildAuthorizationHeader(anonKey, null),
                    body = payload.copy(userId = null)
                )
            } else {
                firstResp
            }
        }

        val now = System.currentTimeMillis()
        result.fold(
            onSuccess = { response ->
                if (response.isSuccessful) {
                    updateSyncStatus(
                        deviceId = deviceId,
                        token = token,
                        syncedToken = token,
                        syncedAt = now,
                        status = "FCM token synced to Supabase"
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
        fun isSupabaseConfigured(url: String?, anonKey: String?): Boolean {
            val cleanUrl = url?.trim().orEmpty()
            val cleanKey = anonKey?.trim().orEmpty()
            if (cleanUrl.isBlank() || cleanKey.isBlank()) return false
            if (cleanUrl.contains("YOUR_", ignoreCase = true) || cleanKey.contains("YOUR_", ignoreCase = true)) {
                return false
            }
            return cleanUrl.startsWith("https://", ignoreCase = true) && cleanKey.length >= 20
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
