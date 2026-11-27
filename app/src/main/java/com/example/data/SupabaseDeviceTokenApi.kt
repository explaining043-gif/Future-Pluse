package com.example.data

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query

@JsonClass(generateAdapter = true)
data class SupabaseFcmTokenUpsertDto(
    @Json(name = "device_id") val deviceId: String,
    @Json(name = "user_id") val userId: String? = null,
    @Json(name = "fcm_token") val fcmToken: String,
    @Json(name = "platform") val platform: String = "android",
    @Json(name = "app_id") val appId: String,
    @Json(name = "app_version") val appVersion: String,
    @Json(name = "notifications_enabled") val notificationsEnabled: Boolean,
    @Json(name = "updated_at") val updatedAtIso: String
)

interface SupabaseDeviceTokenApi {
    @POST("rest/v1/fcm_device_tokens")
    suspend fun upsertDeviceToken(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Header("Prefer") prefer: String = "resolution=merge-duplicates,return=minimal",
        @Query("on_conflict") onConflict: String = "device_id",
        @Body body: SupabaseFcmTokenUpsertDto
    ): Response<Unit>
}
