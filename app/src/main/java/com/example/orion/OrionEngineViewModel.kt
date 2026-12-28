package com.example.orion

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.SupabaseAuthRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Isolated ViewModel for ORION Next-Generation Engine & Dual Engine Switcher (ATLAS <-> ORION).
 * Keeps FuturesViewModel and ATLAS strategy logic completely untouched.
 */
class OrionEngineViewModel(application: Application) : AndroidViewModel(application) {
    private val authRepository = SupabaseAuthRepository(application)
    private val repository = OrionCloudRepository(authRepository)
    private val localPrefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(
        OrionDashboardState(preferences = readLocalPreferences())
    )
    val state: StateFlow<OrionDashboardState> = _state.asStateFlow()

    private fun readLocalPreferences(): OrionEnginePreferences {
        val active = localPrefs.getString(KEY_ACTIVE_ENGINE, "ATLAS")
            ?.takeIf { it == "ATLAS" || it == "ORION" }
            ?: "ATLAS"
        val shadow = localPrefs.getBoolean(KEY_SHADOW_MODE, true)
        val approved = localPrefs.getBoolean(KEY_ORION_APPROVED, active == "ORION")
        return OrionEnginePreferences(
            activeEngine = active,
            orionShadowModeEnabled = shadow,
            orionProductionApproved = approved,
            liveAutoTradingEnabled = false
        )
    }

    private fun saveLocalPreferences(prefs: OrionEnginePreferences) {
        localPrefs.edit()
            .putString(KEY_ACTIVE_ENGINE, prefs.activeEngine)
            .putBoolean(KEY_SHADOW_MODE, prefs.orionShadowModeEnabled)
            .putBoolean(KEY_ORION_APPROVED, prefs.orionProductionApproved)
            .apply()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true, errorMessage = null) }
            repository.fetchDashboard()
                .onSuccess { dash ->
                    saveLocalPreferences(dash.preferences)
                    _state.update {
                        dash.copy(isLoading = false, statusBanner = it.statusBanner)
                    }
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(isLoading = false, errorMessage = err.message ?: "Failed to load ORION dashboard.")
                    }
                }
        }
    }

    fun switchActiveEngine(targetEngine: String, explicitUserApproval: Boolean = true) {
        val normalized = targetEngine.trim().uppercase()
        if (normalized != "ATLAS" && normalized != "ORION") return

        // Update local selection immediately so switching feels instant and works offline too
        val current = _state.value.preferences
        val optimisticPrefs = current.copy(
            activeEngine = normalized,
            orionProductionApproved = if (normalized == "ORION") true else current.orionProductionApproved,
            liveAutoTradingEnabled = false
        )
        saveLocalPreferences(optimisticPrefs)
        _state.update {
            it.copy(
                preferences = optimisticPrefs,
                errorMessage = null,
                statusBanner = "Active engine switched to $normalized. Live auto-trading remains OFF."
            )
        }

        // Sync to Supabase Cloud when signed in
        viewModelScope.launch {
            val token = authRepository.getValidAccessToken()
            if (token != null) {
                repository.switchActiveEngine(normalized, explicitUserApproval)
                    .onSuccess { syncedPrefs ->
                        saveLocalPreferences(syncedPrefs)
                        _state.update {
                            it.copy(
                                preferences = syncedPrefs,
                                statusBanner = "Active engine synced to cloud: ${syncedPrefs.activeEngine}."
                            )
                        }
                    }
                    .onFailure { err ->
                        _state.update {
                            it.copy(
                                statusBanner = "Switched locally to $normalized (cloud sync pending: ${err.message ?: "offline"})."
                            )
                        }
                    }
            }
        }
    }

    fun analyzeSymbol(exchange: OrionExchangeId, symbol: String) {
        viewModelScope.launch {
            _state.update { it.copy(isAnalyzing = true, errorMessage = null, statusBanner = null) }
            repository.analyzeSymbol(exchange, symbol)
                .onSuccess { decision ->
                    _state.update { prev ->
                        val updatedList = listOf(decision) + prev.decisions.filterNot { it.signalId == decision.signalId }
                        prev.copy(
                            isAnalyzing = false,
                            decisions = updatedList.take(40),
                            statusBanner = "ORION ${decision.status.name} (${decision.confidenceScore}%) recorded in ${if (decision.isShadowMode) "Shadow Mode" else "Active Mode"}."
                        )
                    }
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(isAnalyzing = false, errorMessage = err.message ?: "ORION analysis failed.")
                    }
                }
        }
    }

    fun runBacktest(exchange: OrionExchangeId, symbol: String) {
        viewModelScope.launch {
            _state.update { it.copy(isBacktesting = true, errorMessage = null, statusBanner = null) }
            repository.runBacktest(exchange, symbol)
                .onSuccess { metrics ->
                    _state.update { prev ->
                        prev.copy(
                            isBacktesting = false,
                            backtestRuns = (listOf(metrics) + prev.backtestRuns).take(10),
                            statusBanner = "Backtest completed (${metrics.totalTrades} trades, Net ${String.format("%.2f%%", metrics.netProfitPctAfterCosts)} after costs)."
                        )
                    }
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(isBacktesting = false, errorMessage = err.message ?: "ORION backtest failed.")
                    }
                }
        }
    }

    fun toggleShadowMode(enabled: Boolean) {
        val optimistic = _state.value.preferences.copy(orionShadowModeEnabled = enabled)
        saveLocalPreferences(optimistic)
        _state.update {
            it.copy(
                preferences = optimistic,
                errorMessage = null,
                statusBanner = if (enabled) "ORION Shadow Mode enabled." else "ORION Shadow Mode paused."
            )
        }
        viewModelScope.launch {
            val token = authRepository.getValidAccessToken()
            if (token != null) {
                repository.toggleShadowMode(enabled)
                    .onSuccess { prefs ->
                        saveLocalPreferences(prefs)
                        _state.update {
                            it.copy(
                                preferences = prefs,
                                statusBanner = if (enabled) "ORION Shadow Mode enabled (synced)." else "ORION Shadow Mode paused (synced)."
                            )
                        }
                    }
                    .onFailure { err ->
                        _state.update { it.copy(errorMessage = err.message ?: "Could not sync ORION preferences.") }
                    }
            }
        }
    }

    companion object {
        private const val PREFS_NAME = "orion_engine_prefs"
        private const val KEY_ACTIVE_ENGINE = "active_engine"
        private const val KEY_SHADOW_MODE = "orion_shadow_mode_enabled"
        private const val KEY_ORION_APPROVED = "orion_production_approved"
    }
}
