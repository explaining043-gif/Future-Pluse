package com.example.orion

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.SupabaseAuthRepository
import com.example.engine.EngineId
import com.example.engine.EngineSelectionManager
import com.example.engine.EngineSwitchResult
import com.example.engine.VerifiedEngineSelection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * ViewModel for the isolated ORION Shadow Console.
 * Shares the SINGLE authoritative `EngineSelectionManager` with `FuturesViewModel`
 * (eliminates isolated `orion_engine_prefs` optimistic switching).
 */
class OrionEngineViewModel(application: Application) : AndroidViewModel(application) {
    private val authRepository = SupabaseAuthRepository(application)
    private val repository = OrionCloudRepository(authRepository)
    private val engineManager = EngineSelectionManager.getInstance(application)

    private val _state = MutableStateFlow(
        OrionDashboardState(preferences = engineManager.currentSelection.toOrionPreferences())
    )
    val state: StateFlow<OrionDashboardState> = _state.asStateFlow()

    val verifiedSelection: StateFlow<VerifiedEngineSelection> = engineManager.selection

    init {
        viewModelScope.launch {
            engineManager.selection.collect { sel ->
                _state.update { it.copy(preferences = sel.toOrionPreferences()) }
            }
        }
    }

    private fun VerifiedEngineSelection.toOrionPreferences(): OrionEnginePreferences =
        OrionEnginePreferences(
            activeEngine = activeEngineId.name,
            orionShadowModeEnabled = orionShadowModeEnabled,
            orionProductionApproved = orionProductionApproved,
            liveAutoTradingEnabled = false,
            configVersion = configurationVersion,
            selectionRevision = selectionRevision
        )

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true, errorMessage = null) }
            engineManager.syncWithCloud()
            repository.fetchDashboard()
                .onSuccess { dash ->
                    _state.update {
                        dash.copy(
                            isLoading = false,
                            preferences = engineManager.currentSelection.toOrionPreferences(),
                            statusBanner = it.statusBanner
                        )
                    }
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = err.message ?: "Failed to load ORION dashboard."
                        )
                    }
                }
        }
    }

    fun switchActiveEngine(targetEngine: String, explicitUserApproval: Boolean = true) {
        val target = EngineId.fromRaw(targetEngine)
        viewModelScope.launch {
            _state.update {
                it.copy(
                    errorMessage = null,
                    statusBanner = "Switching to ${target.name}… waiting for Cloud acknowledgement."
                )
            }
            when (val result = engineManager.switchEngine(target, explicitUserApproval)) {
                is EngineSwitchResult.Activated -> {
                    _state.update {
                        it.copy(
                            preferences = result.selection.toOrionPreferences(),
                            errorMessage = null,
                            statusBanner = "Active engine verified by Cloud: ${result.selection.activeEngineId.name} (rev ${result.selection.selectionRevision})."
                        )
                    }
                }
                is EngineSwitchResult.Failed -> {
                    _state.update {
                        it.copy(
                            preferences = result.retainedSelection.toOrionPreferences(),
                            errorMessage = result.reason,
                            statusBanner = "Switch failed — retained ${result.retainedSelection.activeEngineId.name}."
                        )
                    }
                }
                is EngineSwitchResult.VersionMismatch -> {
                    _state.update {
                        it.copy(
                            preferences = result.retainedSelection.toOrionPreferences(),
                            errorMessage = "Version mismatch: ${result.reportedVersion}. Retained ${result.retainedSelection.activeEngineId.name}.",
                            statusBanner = null
                        )
                    }
                }
                is EngineSwitchResult.Busy -> {
                    _state.update {
                        it.copy(statusBanner = "Engine switch already in progress.")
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
                            statusBanner = if (decision.isShadowMode) {
                                "ORION Shadow ${decision.symbol} (${exchange.name}): ${decision.status.name} — ${decision.direction} (${decision.confidenceScore}%)"
                            } else {
                                "ORION ${decision.symbol} (${exchange.name}): ${decision.status.name} — ${decision.direction} (${decision.confidenceScore}%)"
                            }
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
                .onSuccess { run ->
                    _state.update { prev ->
                        prev.copy(
                            isBacktesting = false,
                            backtestRuns = listOf(run) + prev.backtestRuns.take(9),
                            statusBanner = "Backtest complete: ${run.totalTrades} trades, WR ${"%.1f".format(run.winRatePct)}%, Net ${"%.2f".format(run.netProfitPctAfterCosts)}%"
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
        viewModelScope.launch {
            engineManager.setShadowMode(enabled)
                .onSuccess { updated ->
                    _state.update {
                        it.copy(
                            preferences = updated.toOrionPreferences(),
                            statusBanner = if (enabled) "ORION Shadow Mode ON (isolated, zero orders)." else "Shadow Mode updated."
                        )
                    }
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(errorMessage = err.message ?: "Failed to update Shadow Mode.")
                    }
                }
        }
    }

    fun clearBanner() {
        _state.update { it.copy(statusBanner = null, errorMessage = null) }
    }
}
