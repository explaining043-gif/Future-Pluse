package com.example.data

import com.squareup.moshi.Json
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query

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

data class SupabaseFcmTokenRpcRequestDto(
    @Json(name = "p_device_id") val deviceId: String,
    @Json(name = "p_fcm_token") val fcmToken: String,
    @Json(name = "p_platform") val platform: String = "android",
    @Json(name = "p_app_id") val appId: String? = null,
    @Json(name = "p_app_version") val appVersion: String? = null,
    @Json(name = "p_notifications_enabled") val notificationsEnabled: Boolean = true,
    @Json(name = "p_user_id") val userId: String? = null
)

interface SupabaseDeviceTokenApi {
    @POST("rest/v1/rpc/upsert_fcm_device_token")
    suspend fun upsertDeviceTokenRpc(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Body body: SupabaseFcmTokenRpcRequestDto
    ): Response<Boolean>

    @POST("rest/v1/fcm_device_tokens")
    suspend fun upsertDeviceToken(
        @Header("apikey") apiKey: String,
        @Header("Authorization") authorization: String? = null,
        @Header("Prefer") prefer: String = "resolution=merge-duplicates,return=minimal",
        @Query("on_conflict") onConflict: String = "device_id",
        @Body body: SupabaseFcmTokenUpsertDto
    ): Response<Unit>
}
