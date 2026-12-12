package com.gencode.app.server

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gencode.app.GenCodeApplication
import com.gencode.app.server.termux.CommandResult
import com.gencode.app.server.termux.OpenCodeActionResult
import com.gencode.app.server.termux.SetupReport
import com.gencode.app.server.termux.SetupState
import com.gencode.app.server.termux.TermuxBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class OpenCodeAction { START, STOP, RESTART }

data class ActionOutcome(val action: OpenCodeAction, val result: OpenCodeActionResult)

data class ServerUiState(
    /** null = henüz kontrol edilmedi. */
    val setup: SetupReport? = null,
    val checkingSetup: Boolean = false,
    /** Son kurulum kontrolünün bittiği an (System.currentTimeMillis); null = henüz bitmedi. */
    val setupCheckedAt: Long? = null,
    /** null = bilinmiyor. */
    val openCodeRunning: Boolean? = null,
    val busy: Boolean = false,
    val lastAction: ActionOutcome? = null,
    val customRunning: Boolean = false,
    val customResult: CommandResult? = null,
) {
    val isReady: Boolean get() = setup?.state == SetupState.READY
}

class TermuxServerViewModel(private val bridge: TermuxBridge) : ViewModel() {

    private val _state = MutableStateFlow(ServerUiState())
    val state: StateFlow<ServerUiState> = _state.asStateFlow()

    val openCodeUrl: String get() = bridge.config.baseUrl

    /** Kullanıcı "Yeniden kontrol et"e bastı: kurulum hazırsa OpenCode'u da hemen başlat. */
    private var startWhenReady = false

    fun recheck() {
        startWhenReady = true
        refreshSetup()
    }

    fun refreshSetup() {
        if (_state.value.checkingSetup) return
        _state.update { it.copy(checkingSetup = true) }
        viewModelScope.launch {
            // Beklenmeyen bir hata "Kontrol ediliyor…" durumunu sonsuza dek kilitlemesin; görünür hata olsun.
            val report = try {
                bridge.checkSetup()
            } catch (e: CancellationException) {
                _state.update { it.copy(checkingSetup = false) }
                throw e
            } catch (e: Exception) {
                SetupReport(SetupState.TERMUX_NOT_RESPONDING, "${e::class.java.simpleName}: ${e.message ?: "-"}")
            }
            _state.update {
                it.copy(setup = report, checkingSetup = false, setupCheckedAt = System.currentTimeMillis())
            }
            val autoStart = startWhenReady
            startWhenReady = false
            if (report.state == SetupState.READY) {
                if (autoStart) start() else refreshStatus()
            }
        }
    }

    fun refreshStatus() {
        viewModelScope.launch {
            val running = bridge.isOpenCodeRunning()
            _state.update { it.copy(openCodeRunning = running) }
        }
    }

    fun start() = runAction(OpenCodeAction.START) { bridge.startOpenCode() }
    fun stop() = runAction(OpenCodeAction.STOP) { bridge.stopOpenCode() }
    fun restart() = runAction(OpenCodeAction.RESTART) { bridge.restartOpenCode() }

    private fun runAction(action: OpenCodeAction, block: suspend () -> OpenCodeActionResult) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, lastAction = null) }
        viewModelScope.launch {
            val result = block()
            val running = bridge.isOpenCodeRunning()
            _state.update {
                it.copy(busy = false, lastAction = ActionOutcome(action, result), openCodeRunning = running)
            }
        }
    }

    fun runCustom(command: String) {
        if (command.isBlank() || _state.value.customRunning) return
        _state.update { it.copy(customRunning = true, customResult = null) }
        viewModelScope.launch {
            val result = bridge.runCustomCommand(command)
            _state.update { it.copy(customRunning = false, customResult = result) }
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as GenCodeApplication
                TermuxServerViewModel(app.termuxBridge)
            }
        }
    }
}
