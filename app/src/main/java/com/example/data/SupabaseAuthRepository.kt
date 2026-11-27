package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

private val Context.authDataStore: DataStore<Preferences> by preferencesDataStore(name = "futures_auth_store")

data class SupabaseAuthState(
    val isSignedIn: Boolean = false,
    val userId: String? = null,
    val email: String? = null,
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val expiresAtMillis: Long = 0L,
    val isLoading: Boolean = false,
    val supabaseConfigured: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

sealed interface AuthOperationResult {
    data class Success(val state: SupabaseAuthState) : AuthOperationResult
    data class PendingConfirmation(val message: String) : AuthOperationResult
    data class Error(val message: String) : AuthOperationResult
}

class SupabaseAuthRepository(private val context: Context) {

    private object Keys {
        val USER_ID = stringPreferencesKey("sb_user_id")
        val USER_EMAIL = stringPreferencesKey("sb_user_email")
        val ACCESS_TOKEN = stringPreferencesKey("sb_access_token")
        val REFRESH_TOKEN = stringPreferencesKey("sb_refresh_token")
        val EXPIRES_AT_MILLIS = longPreferencesKey("sb_expires_at_millis")
    }

    val authStateFlow: Flow<SupabaseAuthState> = context.authDataStore.data.map { prefs ->
        val configured = FcmTokenRepository.isSupabaseConfigured(
            BuildConfig.SUPABASE_URL,
            BuildConfig.SUPABASE_ANON_KEY
        )
        val token = prefs[Keys.ACCESS_TOKEN]
        val userId = prefs[Keys.USER_ID]
        val email = prefs[Keys.USER_EMAIL]
        SupabaseAuthState(
            isSignedIn = !token.isNullOrBlank() && !userId.isNullOrBlank(),
            userId = userId,
            email = email,
            accessToken = token,
            refreshToken = prefs[Keys.REFRESH_TOKEN],
            expiresAtMillis = prefs[Keys.EXPIRES_AT_MILLIS] ?: 0L,
            supabaseConfigured = configured
        )
    }

    suspend fun getValidAccessToken(): String? {
        val current = authStateFlow.first()
        if (!current.isSignedIn || current.accessToken.isNullOrBlank()) return null
        val now = System.currentTimeMillis()
        if (current.expiresAtMillis > now + 60_000L) {
            return current.accessToken
        }
        val refresh = current.refreshToken ?: return current.accessToken
        val refreshed = refreshSession(refresh)
        return (refreshed as? AuthOperationResult.Success)?.state?.accessToken ?: current.accessToken
    }

    suspend fun signIn(emailInput: String, passwordInput: String): AuthOperationResult {
        val cleanEmail = emailInput.trim()
        validateCredentials(cleanEmail, passwordInput)?.let { return AuthOperationResult.Error(it) }

        val baseUrl = BuildConfig.SUPABASE_URL.trim()
        val apiKey = BuildConfig.SUPABASE_ANON_KEY.trim()
        if (!FcmTokenRepository.isSupabaseConfigured(baseUrl, apiKey)) {
            return AuthOperationResult.Error(
                "Supabase is not configured yet. Add SUPABASE_URL and SUPABASE_ANON_KEY in AI Studio Secrets."
            )
        }

        return runCatching {
            val api = createAuthApi(baseUrl)
            val response = api.signInWithPassword(
                apiKey = apiKey,
                body = SupabaseAuthCredentialsDto(cleanEmail, passwordInput)
            )
            if (response.isSuccessful) {
                val body = response.body()
                val token = body?.accessToken
                val userId = body?.user?.id
                if (!token.isNullOrBlank() && !userId.isNullOrBlank()) {
                    persistSession(
                        userId = userId,
                        email = body.user.email ?: cleanEmail,
                        accessToken = token,
                        refreshToken = body.refreshToken.orEmpty(),
                        expiresInSec = body.expiresInSeconds ?: 3600L
                    )
                    AuthOperationResult.Success(authStateFlow.first())
                } else {
                    AuthOperationResult.Error("Sign-in succeeded but no session token was returned.")
                }
            } else {
                AuthOperationResult.Error(parseErrorMessage(response.errorBody()?.string(), response.code()))
            }
        }.getOrElse { err ->
            AuthOperationResult.Error(err.localizedMessage ?: "Network error while signing in.")
        }
    }

    suspend fun signUp(emailInput: String, passwordInput: String): AuthOperationResult {
        val cleanEmail = emailInput.trim()
        validateCredentials(cleanEmail, passwordInput)?.let { return AuthOperationResult.Error(it) }

        val baseUrl = BuildConfig.SUPABASE_URL.trim()
        val apiKey = BuildConfig.SUPABASE_ANON_KEY.trim()
        if (!FcmTokenRepository.isSupabaseConfigured(baseUrl, apiKey)) {
            return AuthOperationResult.Error(
                "Supabase is not configured yet. Add SUPABASE_URL and SUPABASE_ANON_KEY in AI Studio Secrets."
            )
        }

        return runCatching {
            val api = createAuthApi(baseUrl)
            val response = api.signUp(
                apiKey = apiKey,
                body = SupabaseAuthCredentialsDto(cleanEmail, passwordInput)
            )
            if (response.isSuccessful) {
                val body = response.body()
                val token = body?.accessToken
                val userId = body?.user?.id
                if (!token.isNullOrBlank() && !userId.isNullOrBlank()) {
                    persistSession(
                        userId = userId,
                        email = body.user.email ?: cleanEmail,
                        accessToken = token,
                        refreshToken = body.refreshToken.orEmpty(),
                        expiresInSec = body.expiresInSeconds ?: 3600L
                    )
                    AuthOperationResult.Success(authStateFlow.first())
                } else {
                    AuthOperationResult.PendingConfirmation(
                        "Account created for $cleanEmail. Check your email to confirm before signing in."
                    )
                }
            } else {
                AuthOperationResult.Error(parseErrorMessage(response.errorBody()?.string(), response.code()))
            }
        }.getOrElse { err ->
            AuthOperationResult.Error(err.localizedMessage ?: "Network error while creating account.")
        }
    }

    suspend fun refreshSession(refreshToken: String): AuthOperationResult {
        val baseUrl = BuildConfig.SUPABASE_URL.trim()
        val apiKey = BuildConfig.SUPABASE_ANON_KEY.trim()
        if (!FcmTokenRepository.isSupabaseConfigured(baseUrl, apiKey) || refreshToken.isBlank()) {
            return AuthOperationResult.Error("Cannot refresh session.")
        }
        return runCatching {
            val api = createAuthApi(baseUrl)
            val response = api.refreshSession(
                apiKey = apiKey,
                body = SupabaseRefreshTokenRequestDto(refreshToken)
            )
            if (response.isSuccessful) {
                val body = response.body()
                val token = body?.accessToken
                val userId = body?.user?.id
                if (!token.isNullOrBlank() && !userId.isNullOrBlank()) {
                    persistSession(
                        userId = userId,
                        email = body.user.email ?: authStateFlow.first().email.orEmpty(),
                        accessToken = token,
                        refreshToken = body.refreshToken ?: refreshToken,
                        expiresInSec = body.expiresInSeconds ?: 3600L
                    )
                    AuthOperationResult.Success(authStateFlow.first())
                } else {
                    AuthOperationResult.Error("Session expired. Please sign in again.")
                }
            } else {
                if (response.code() == 400 || response.code() == 401) {
                    clearSession()
                }
                AuthOperationResult.Error(parseErrorMessage(response.errorBody()?.string(), response.code()))
            }
        }.getOrElse { err ->
            AuthOperationResult.Error(err.localizedMessage ?: "Session refresh failed.")
        }
    }

    suspend fun signOut() {
        val current = authStateFlow.first()
        val baseUrl = BuildConfig.SUPABASE_URL.trim()
        val apiKey = BuildConfig.SUPABASE_ANON_KEY.trim()
        val token = current.accessToken
        if (FcmTokenRepository.isSupabaseConfigured(baseUrl, apiKey) && !token.isNullOrBlank()) {
            runCatching {
                createAuthApi(baseUrl).signOut(
                    apiKey = apiKey,
                    authorization = "Bearer $token"
                )
            }
        }
        clearSession()
    }

    private suspend fun persistSession(
        userId: String,
        email: String,
        accessToken: String,
        refreshToken: String,
        expiresInSec: Long
    ) {
        val expiresAt = System.currentTimeMillis() + (expiresInSec.coerceAtLeast(60L) * 1000L)
        context.authDataStore.edit { prefs ->
            prefs[Keys.USER_ID] = userId
            prefs[Keys.USER_EMAIL] = email
            prefs[Keys.ACCESS_TOKEN] = accessToken
            prefs[Keys.REFRESH_TOKEN] = refreshToken
            prefs[Keys.EXPIRES_AT_MILLIS] = expiresAt
        }
    }

    private suspend fun clearSession() {
        context.authDataStore.edit { prefs ->
            prefs.remove(Keys.USER_ID)
            prefs.remove(Keys.USER_EMAIL)
            prefs.remove(Keys.ACCESS_TOKEN)
            prefs.remove(Keys.REFRESH_TOKEN)
            prefs.remove(Keys.EXPIRES_AT_MILLIS)
        }
    }

    companion object {
        private val sharedMoshi: Moshi by lazy {
            Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        }

        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        private val errorAdapter by lazy {
            sharedMoshi.adapter(SupabaseAuthErrorDto::class.java)
        }

        fun validateCredentials(email: String, password: String): String? {
            val clean = email.trim()
            if (clean.isEmpty() || !clean.contains("@") || !clean.substringAfter("@").contains(".")) {
                return "Enter a valid email address."
            }
            if (password.length < 6) {
                return "Password must be at least 6 characters."
            }
            return null
        }

        fun parseErrorMessage(rawBody: String?, httpCode: Int): String {
            if (!rawBody.isNullOrBlank()) {
                val parsed = runCatching { errorAdapter.fromJson(rawBody) }.getOrNull()
                val text = parsed?.errorDescription ?: parsed?.msg ?: parsed?.message ?: parsed?.error
                if (!text.isNullOrBlank()) return text
            }
            return "Authentication error (HTTP $httpCode)."
        }

        fun createAuthApi(baseUrl: String): SupabaseAuthApi = Retrofit.Builder()
            .baseUrl(FcmTokenRepository.normalizeBaseUrl(baseUrl))
            .client(sharedClient)
            .addConverterFactory(MoshiConverterFactory.create(sharedMoshi))
            .build()
            .create(SupabaseAuthApi::class.java)
    }
}
