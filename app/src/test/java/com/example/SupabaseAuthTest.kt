package com.example

import com.example.data.FcmTokenRepository
import com.example.data.SupabaseAuthCredentialsDto
import com.example.data.SupabaseAuthRepository
import com.example.data.SupabaseAuthSessionResponseDto
import com.example.data.SupabaseAuthState
import com.example.data.SupabaseFcmTokenUpsertDto
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SupabaseAuthTest {

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    @Test
    fun validateCredentials_rejectsInvalidEmailAndShortPassword() {
        assertNotNull(SupabaseAuthRepository.validateCredentials("", "123456"))
        assertNotNull(SupabaseAuthRepository.validateCredentials("not-an-email", "123456"))
        assertNotNull(SupabaseAuthRepository.validateCredentials("trader@domain", "123456"))
        assertNotNull(SupabaseAuthRepository.validateCredentials("trader@domain.com", "12345"))
        assertNull(SupabaseAuthRepository.validateCredentials(" trader@domain.com ", "strongPass9"))
    }

    @Test
    fun parseErrorMessage_extractsSupabaseGoTrueErrors() {
        assertEquals(
            "Invalid login credentials",
            SupabaseAuthRepository.parseErrorMessage(
                """{"error":"invalid_grant","error_description":"Invalid login credentials"}""",
                400
            )
        )
        assertEquals(
            "User already registered",
            SupabaseAuthRepository.parseErrorMessage(
                """{"code":422,"msg":"User already registered"}""",
                422
            )
        )
        assertEquals(
            "Authentication error (HTTP 502).",
            SupabaseAuthRepository.parseErrorMessage("bad gateway", 502)
        )
    }

    @Test
    fun buildAuthorizationHeader_prefersUserJwtOverPublishableKey() {
        val userJwt = "eyJhbGciOiJIUzI1NiJ9.user_session_payload.signature"
        assertEquals(
            "Bearer $userJwt",
            FcmTokenRepository.buildAuthorizationHeader(
                apiKey = "sb_publishable_dummy_test_key_0123456789",
                userAccessToken = userJwt
            )
        )
        assertNull(
            FcmTokenRepository.buildAuthorizationHeader(
                apiKey = "sb_publishable_dummy_test_key_0123456789",
                userAccessToken = null
            )
        )
    }

    @Test
    fun authAndFcmDtos_serializeWithExpectedSupabaseFieldNames() {
        val credsAdapter = moshi.adapter(SupabaseAuthCredentialsDto::class.java)
        val credsJson = credsAdapter.toJson(SupabaseAuthCredentialsDto("user@example.com", "secret123"))
        assertTrue(credsJson.contains("\"email\":\"user@example.com\""))
        assertTrue(credsJson.contains("\"password\":\"secret123\""))

        val sessionAdapter = moshi.adapter(SupabaseAuthSessionResponseDto::class.java)
        val parsedSession = sessionAdapter.fromJson(
            """{"access_token":"jwt-abc","refresh_token":"ref-123","expires_in":3600,"user":{"id":"uid-1","email":"user@example.com"}}"""
        )
        assertNotNull(parsedSession)
        assertEquals("jwt-abc", parsedSession?.accessToken)
        assertEquals("ref-123", parsedSession?.refreshToken)
        assertEquals(3600L, parsedSession?.expiresInSeconds)
        assertEquals("uid-1", parsedSession?.user?.id)

        val fcmAdapter = moshi.adapter(SupabaseFcmTokenUpsertDto::class.java)
        val fcmWithoutUser = fcmAdapter.toJson(
            SupabaseFcmTokenUpsertDto(
                deviceId = "dev-1",
                fcmToken = "tok-1",
                platform = "android",
                appId = "com.aistudio.futurespulse.kzxqmw",
                appVersion = "1.0",
                notificationsEnabled = true,
                updatedAtIso = "2026-11-24T12:00:00.000Z",
                userId = null
            )
        )
        assertFalse(fcmWithoutUser.contains("user_id"))

        val fcmWithUser = fcmAdapter.toJson(
            SupabaseFcmTokenUpsertDto(
                deviceId = "dev-1",
                fcmToken = "tok-1",
                platform = "android",
                appId = "com.aistudio.futurespulse.kzxqmw",
                appVersion = "1.0",
                notificationsEnabled = true,
                updatedAtIso = "2026-11-24T12:00:00.000Z",
                userId = "uid-1"
            )
        )
        assertTrue(fcmWithUser.contains("\"user_id\":\"uid-1\""))

        val defaultState = SupabaseAuthState()
        assertFalse(defaultState.isSignedIn)
    }
}
