package com.example.data

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query

@JsonClass(generateAdapter = true)
data class SupabaseAuthCredentialsDto(
    @Json(name = "email") val email: String,
    @Json(name = "password") val password: String
)

@JsonClass(generateAdapter = true)
data class SupabaseRefreshTokenRequestDto(
    @Json(name = "refresh_token") val refreshToken: String
)

@JsonClass(generateAdapter = true)
data class SupabaseResendConfirmationDto(
    @Json(name = "type") val type: String = "signup",
    @Json(name = "email") val email: String
)

@JsonClass(generateAdapter = true)
data class SupabaseAuthIdentityDto(
    @Json(name = "id") val id: String? = null,
    @Json(name = "provider") val provider: String? = null
)

@JsonClass(generateAdapter = true)
data class SupabaseAuthUserDto(
    @Json(name = "id") val id: String,
    @Json(name = "email") val email: String? = null,
    @Json(name = "confirmation_sent_at") val confirmationSentAt: String? = null,
    @Json(name = "identities") val identities: List<SupabaseAuthIdentityDto>? = null
)

@JsonClass(generateAdapter = true)
data class SupabaseAuthSessionResponseDto(
    @Json(name = "access_token") val accessToken: String? = null,
    @Json(name = "refresh_token") val refreshToken: String? = null,
    @Json(name = "expires_in") val expiresInSeconds: Long? = null,
    @Json(name = "token_type") val tokenType: String? = null,
    @Json(name = "user") val user: SupabaseAuthUserDto? = null,
    // Supabase /auth/v1/signup returns top-level user fields when email confirmation is enabled
    @Json(name = "id") val id: String? = null,
    @Json(name = "email") val email: String? = null,
    @Json(name = "confirmation_sent_at") val confirmationSentAt: String? = null,
    @Json(name = "identities") val identities: List<SupabaseAuthIdentityDto>? = null
)

@JsonClass(generateAdapter = true)
data class SupabaseWeakPasswordDto(
    @Json(name = "reasons") val reasons: List<String>? = null
)

@JsonClass(generateAdapter = true)
data class SupabaseAuthErrorDto(
    @Json(name = "error") val error: String? = null,
    @Json(name = "error_code") val errorCode: String? = null,
    @Json(name = "error_description") val errorDescription: String? = null,
    @Json(name = "msg") val msg: String? = null,
    @Json(name = "message") val message: String? = null,
    @Json(name = "weak_password") val weakPassword: SupabaseWeakPasswordDto? = null
)

interface SupabaseAuthApi {
    @POST("auth/v1/signup")
    suspend fun signUp(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Body body: SupabaseAuthCredentialsDto
    ): Response<SupabaseAuthSessionResponseDto>

    @POST("auth/v1/token")
    suspend fun signInWithPassword(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Query("grant_type") grantType: String = "password",
        @Body body: SupabaseAuthCredentialsDto
    ): Response<SupabaseAuthSessionResponseDto>

    @POST("auth/v1/token")
    suspend fun refreshSession(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Query("grant_type") grantType: String = "refresh_token",
        @Body body: SupabaseRefreshTokenRequestDto
    ): Response<SupabaseAuthSessionResponseDto>

    @POST("auth/v1/resend")
    suspend fun resendConfirmation(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Body body: SupabaseResendConfirmationDto
    ): Response<Unit>

    @POST("auth/v1/logout")
    suspend fun signOut(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String
    ): Response<Unit>
}
