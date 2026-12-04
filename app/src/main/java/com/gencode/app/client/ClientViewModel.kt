package com.gencode.app.client

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gencode.app.GenCodeApplication
import com.gencode.app.client.connection.ConnectionManager
import com.gencode.app.client.connection.ConnectionState
import com.gencode.app.core.pairing.InvalidReason
import com.gencode.app.core.pairing.PairedServer
import com.gencode.app.core.pairing.PairingParseResult
import com.gencode.app.core.pairing.PairingPayload
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Eşleştirme sırasında kullanıcıya gösterilecek hata. */
sealed interface PairError {
    data object NotGenCode : PairError
    data class UnsupportedVersion(val version: Int) : PairError
    data class Invalid(val reason: InvalidReason) : PairError
}

data class ClientUi(
    val loaded: Boolean = false,
    val servers: List<PairedServer> = emptyList(),
    val activeId: String? = null,
    val connection: ConnectionState = ConnectionState.Idle,
    val pairError: PairError? = null,
)

class ClientViewModel(private val manager: ConnectionManager) : ViewModel() {

    private val repo = manager.repository
    private val loaded = MutableStateFlow(false)
    private val pairError = MutableStateFlow<PairError?>(null)
    private var connectJob: Job? = null

    val ui: StateFlow<ClientUi> = combine(repo.state, manager.state, loaded, pairError) { s, c, l, e ->
        ClientUi(l, s.servers, s.activeId, c, e)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ClientUi())

    init {
        viewModelScope.launch {
            repo.load()
            loaded.value = true
            // Açılışta etkin sunucuya otomatik bağlan (zaten bağlıysa dokunma).
            if (manager.state.value is ConnectionState.Idle) repo.state.value.active?.let(::connect)
        }
    }

    /** Kameradan okunan ham metin. Başarılıysa [onSuccess] çağrılır. */
    fun onQrScanned(raw: String?, onSuccess: () -> Unit) {
        when (val r = PairingPayload.parse(raw)) {
            is PairingParseResult.Ok -> pair(r.payload, onSuccess)
            PairingParseResult.NotGenCode -> pairError.value = PairError.NotGenCode
            is PairingParseResult.UnsupportedVersion -> pairError.value = PairError.UnsupportedVersion(r.version)
            is PairingParseResult.Invalid -> pairError.value = PairError.Invalid(r.reason)
        }
    }

    /** Elle giriş: [hosts] virgül/boşlukla ayrılmış adresler. */
    fun onManualEntry(name: String, hosts: String, port: String, token: String, onSuccess: () -> Unit) {
        val portNumber = port.trim().toIntOrNull() ?: -1
        val list = hosts.split(',', ' ', ';', '\n').map(String::trim).filter(String::isNotEmpty)
        when (val r = PairingPayload.validate(name, list, portNumber, token)) {
            is PairingParseResult.Ok -> pair(r.payload, onSuccess)
            is PairingParseResult.Invalid -> pairError.value = PairError.Invalid(r.reason)
            else -> pairError.value = PairError.Invalid(InvalidReason.FORMAT)
        }
    }

    fun clearPairError() { pairError.update { null } }

    private fun pair(payload: PairingPayload, onSuccess: () -> Unit) {
        pairError.value = null
        viewModelScope.launch {
            val server = manager.pair(payload)
            onSuccess()
            connect(server)
        }
    }

    fun select(server: PairedServer) {
        viewModelScope.launch { repo.setActive(server.id) }
        connect(server)
    }

    fun retry() { repo.state.value.active?.let(::connect) }

    fun forget(server: PairedServer) {
        viewModelScope.launch {
            val wasActive = repo.state.value.activeId == server.id
            repo.remove(server.id)
            if (wasActive) {
                connectJob?.cancel()
                manager.disconnect()
                repo.state.value.active?.let(::connect)
            }
        }
    }

    private fun connect(server: PairedServer) {
        connectJob?.cancel()
        connectJob = viewModelScope.launch { manager.connect(server) }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { ClientViewModel((this[APPLICATION_KEY] as GenCodeApplication).connectionManager) }
        }
    }
}
