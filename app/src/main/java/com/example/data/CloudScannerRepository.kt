package com.example.data

import android.content.Context
import com.example.BuildConfig
import com.example.model.CloudScannerCycleDto
import com.example.model.CloudScannerSymbolDto
import com.example.model.CloudTradingSignalDto
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

class CloudScannerRepository(private val context: Context) {

    private val api: SupabaseScannerApi by lazy {
        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
        val moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
        val baseUrl = FcmTokenRepository.normalizeBaseUrl(
            FcmTokenRepository.cleanConfigValue(BuildConfig.SUPABASE_URL).ifBlank { "https://placeholder.supabase.co" }
        )
        Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(SupabaseScannerApi::class.java)
    }

    private val anonKey: String
        get() = FcmTokenRepository.cleanConfigValue(BuildConfig.SUPABASE_ANON_KEY)

    suspend fun fetchLatestCycle(): CloudScannerCycleDto? {
        if (!FcmTokenRepository.isSupabaseConfigured(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY)) {
            return null
        }
        return runCatching {
            api.getLatestCycles(apiKey = anonKey).firstOrNull()
        }.getOrNull()
    }

    suspend fun fetchScannerSymbols(): List<CloudScannerSymbolDto> {
        if (!FcmTokenRepository.isSupabaseConfigured(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY)) {
            return emptyList()
        }
        return runCatching {
            api.getScannerSymbols(apiKey = anonKey)
        }.getOrDefault(emptyList())
    }

    suspend fun fetchTradingSignals(): List<CloudTradingSignalDto> {
        if (!FcmTokenRepository.isSupabaseConfigured(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY)) {
            return emptyList()
        }
        return runCatching {
            api.getTradingSignals(apiKey = anonKey)
        }.getOrDefault(emptyList())
    }
}
