package com.example.data

import android.content.Context
import com.example.BuildConfig
import com.example.model.CloudScannerCycleDto
import com.example.model.CloudScannerSymbolDto
import com.example.model.CloudTradingSignalDto
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

data class CloudScannerFetchResult(
    val latestCycle: CloudScannerCycleDto? = null,
    val symbols: List<CloudScannerSymbolDto> = emptyList(),
    val signals: List<CloudTradingSignalDto> = emptyList(),
    val errorMessage: String? = null
)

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

    private val authHeader: String?
        get() = FcmTokenRepository.buildAuthorizationHeader(anonKey)

    fun currentConfigurationError(): String? =
        FcmTokenRepository.configurationErrorMessage(
            url = BuildConfig.SUPABASE_URL,
            anonKey = BuildConfig.SUPABASE_ANON_KEY,
            serviceRoleBlocked = BuildConfig.SUPABASE_SERVICE_ROLE_BLOCKED
        )

    suspend fun fetchAllCloudState(): CloudScannerFetchResult = coroutineScope {
        val configError = currentConfigurationError()
        if (configError != null) {
            return@coroutineScope CloudScannerFetchResult(errorMessage = configError)
        }

        val cycleDeferred = async { runCatching { api.getLatestCycles(apiKey = anonKey, authorization = authHeader).firstOrNull() } }
        val symbolsDeferred = async { runCatching { api.getScannerSymbols(apiKey = anonKey, authorization = authHeader) } }
        val signalsDeferred = async { runCatching { api.getTradingSignals(apiKey = anonKey, authorization = authHeader) } }

        val cycleRes = cycleDeferred.await()
        val symbolsRes = symbolsDeferred.await()
        val signalsRes = signalsDeferred.await()

        val firstFailure = cycleRes.exceptionOrNull()
            ?: symbolsRes.exceptionOrNull()
            ?: signalsRes.exceptionOrNull()

        val errorMsg = firstFailure?.let { err ->
            when (err) {
                is HttpException -> "Supabase sync error (HTTP ${err.code()}). Verify SUPABASE_ANON_KEY & RLS policies."
                else -> "Cloud scanner offline: ${err.localizedMessage ?: "network error"}"
            }
        }

        CloudScannerFetchResult(
            latestCycle = cycleRes.getOrNull(),
            symbols = symbolsRes.getOrDefault(emptyList()),
            signals = signalsRes.getOrDefault(emptyList()),
            errorMessage = errorMsg
        )
    }

    suspend fun fetchLatestCycle(): CloudScannerCycleDto? {
        if (currentConfigurationError() != null) return null
        return runCatching {
            api.getLatestCycles(apiKey = anonKey, authorization = authHeader).firstOrNull()
        }.getOrNull()
    }

    suspend fun fetchScannerSymbols(): List<CloudScannerSymbolDto> {
        if (currentConfigurationError() != null) return emptyList()
        return runCatching {
            api.getScannerSymbols(apiKey = anonKey, authorization = authHeader)
        }.getOrDefault(emptyList())
    }

    suspend fun fetchTradingSignals(): List<CloudTradingSignalDto> {
        if (currentConfigurationError() != null) return emptyList()
        return runCatching {
            api.getTradingSignals(apiKey = anonKey, authorization = authHeader)
        }.getOrDefault(emptyList())
    }
}
