package com.gencode.app.server.runtime

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

sealed interface KtorState {
    data object Stopped : KtorState
    data object Starting : KtorState
    data class Running(val port: Int) : KtorState
    data class Failed(val message: String) : KtorState
}

/**
 * Servis ile arayüzün aynı süreçte paylaştığı canlı durum (platform-samples'taki
 * GATTServerSampleService'in `isServerRunning` / `serverLogsState` deseniyle aynı yaklaşım).
 * Servis yazar, ekran okur. Süreç ölürse sıfırlanır; kalıcı veri DataStore'dadır.
 */
object ServerRuntime {
    const val MAX_LOG_LINES = 50

    private val _serviceActive = MutableStateFlow(false)
    val serviceActive: StateFlow<Boolean> = _serviceActive.asStateFlow()

    private val _ktor = MutableStateFlow<KtorState>(KtorState.Stopped)
    val ktor: StateFlow<KtorState> = _ktor.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun setServiceActive(active: Boolean) { _serviceActive.value = active }

    fun setKtor(state: KtorState) { _ktor.value = state }

    /** Son [MAX_LOG_LINES] satırı tutar. Güvenlik: Authorization başlığı ve token asla loglanmaz. */
    fun log(message: String) {
        val line = "${LocalTime.now().format(timeFormat)}  $message"
        _logs.update { (it + line).takeLast(MAX_LOG_LINES) }
    }
}
