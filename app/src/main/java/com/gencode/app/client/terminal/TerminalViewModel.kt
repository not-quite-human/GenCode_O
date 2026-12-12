package com.gencode.app.client.terminal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gencode.app.GenCodeApplication
import com.gencode.app.client.chat.data.ApiException
import com.gencode.app.client.chat.data.ChatApi
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.client.connection.ConnectionManager
import com.gencode.app.client.connection.ConnectionState
import com.gencode.app.client.files.data.currentEndpoint
import com.gencode.app.client.terminal.data.TerminalApi
import com.gencode.app.client.terminal.data.TerminalEmulator
import com.gencode.app.client.terminal.data.TerminalKeys
import com.gencode.app.client.terminal.data.TerminalSocketListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.WebSocket

enum class TerminalStatus { DISCONNECTED, CONNECTING, OPEN, EXITED, ERROR }

/** Başlıktaki bir terminal sekmesi. [key] uygulama içi kimliktir; [terminalId] sunucudaki PTY'dir. */
data class TerminalTab(
    val key: Long,
    val number: Int,
    val terminalId: String? = null,
    val status: TerminalStatus = TerminalStatus.DISCONNECTED,
    val error: String? = null,
)

data class TerminalUiState(
    val serverConnected: Boolean = false,
    val tabs: List<TerminalTab> = emptyList(),
    /** Görünen sekmenin [TerminalTab.key] değeri. */
    val activeKey: Long? = null,
    /** Ctrl tuşu basılı (bir sonraki karakter Ctrl ile gönderilir). */
    val ctrl: Boolean = false,
) {
    val active: TerminalTab? get() = tabs.firstOrNull { it.key == activeKey }
}

/**
 * KUMANDA → Terminal sekmesi. Kabuklar sunucuda (OpenCode'un PTY'si, proot Ubuntu içinde) çalışır; burada yalnızca
 * ekranlar ve klavye vardır. Başlıktaki "+" ile birden çok terminal açılabilir; her biri ayrı bir sekmedir.
 * Terminaller sunucuda yaşamaya devam eder: sekmeden çıkıp dönünce ya da bağlantı kopunca aynı terminallere yeniden
 * bağlanılır ve ekran sunucunun sakladığı çıktıdan yeniden kurulur.
 */
class TerminalViewModel(
    private val manager: ConnectionManager,
    private val api: TerminalApi,
) : ViewModel() {

    /** Bir sekmenin ekranı ve bağlantısı. */
    inner class Session(val key: Long) {
        val emulator = TerminalEmulator(cols, rows)

        /** Ekran her değiştiğinde artar (arayüz yeniden çizer). */
        private val _version = MutableStateFlow(0L)
        val version: StateFlow<Long> = _version.asStateFlow()

        internal var socket: WebSocket? = null
        internal var openJob: Job? = null
        internal var retry = 0

        /** Socket nesnesi başına kimlik: eski bir bağlantının geç gelen olayları yenisini bozmasın. */
        internal var generation = 0

        internal fun bump() { _version.value = emulator.version }
    }

    private val _ui = MutableStateFlow(TerminalUiState())
    val ui: StateFlow<TerminalUiState> = _ui.asStateFlow()

    private val sessions = LinkedHashMap<Long, Session>()
    private var nextKey = 1L
    private var serverId: String? = null
    private var restoreJob: Job? = null
    private var resizeJob: Job? = null

    /** Ekranın son ölçüsü: yeni açılan terminaller bu boyutla başlar. */
    private var cols = 80
    private var rows = 24

    init {
        viewModelScope.launch {
            manager.state.collect { c ->
                val connected = c is ConnectionState.Connected
                val id = (c as? ConnectionState.Connected)?.server?.id
                _ui.update { it.copy(serverConnected = connected) }
                when {
                    connected && id != serverId -> {
                        // Başka sunucuya geçildi: o sunucunun terminalleri kullanılacak.
                        serverId = id
                        sessions.keys.toList().forEach { dropSession(it) }
                        _ui.update { it.copy(tabs = emptyList(), activeKey = null) }
                        restore()
                    }
                    connected -> _ui.value.tabs
                        .filter { it.status == TerminalStatus.DISCONNECTED || it.status == TerminalStatus.ERROR }
                        .forEach { open(it.key) }
                    else -> sessions.values.forEach { disconnect(it) }
                }
            }
        }
    }

    fun session(key: Long): Session? = sessions[key]

    /** Sunucuda çalışan GenCode terminallerini sekme olarak açar; hiç yoksa yeni bir terminal açar. */
    private fun restore() {
        val ep = manager.currentEndpoint() ?: return
        restoreJob?.cancel()
        restoreJob = viewModelScope.launch {
            val running = try {
                api.list(ep).filter { it.running && it.title == "GenCode" }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                // Liste alınamadı: tek sekme açılır, hatası şeritte görünür.
                emptyList()
            }
            if (running.isEmpty()) {
                newTab()
            } else {
                running.forEach { info -> addTab(info.id) }
            }
        }
    }

    /** Başlıktaki "+": yeni bir terminal açar ve ona geçer. */
    fun newTab() {
        addTab(null)
    }

    private fun addTab(terminalId: String?) {
        val key = nextKey++
        val number = (_ui.value.tabs.maxOfOrNull { it.number } ?: 0) + 1
        sessions[key] = Session(key)
        _ui.update { it.copy(tabs = it.tabs + TerminalTab(key, number, terminalId), activeKey = key) }
        open(key)
    }

    fun select(key: Long) {
        if (sessions.containsKey(key)) _ui.update { it.copy(activeKey = key, ctrl = false) }
    }

    /** Sekmeyi kapatır ve sunucudaki terminali sonlandırır. Son sekme kapanınca yenisi açılır. */
    fun closeTab(key: Long) {
        val tab = _ui.value.tabs.firstOrNull { it.key == key } ?: return
        dropSession(key)
        val ep = manager.currentEndpoint()
        if (ep != null && tab.terminalId != null) {
            viewModelScope.launch { runCatching { api.remove(ep, tab.terminalId) } }
        }
        _ui.update { s ->
            val idx = s.tabs.indexOfFirst { it.key == key }
            val rest = s.tabs.filterNot { it.key == key }
            val active = if (s.activeKey == key) rest.getOrNull(idx.coerceAtMost(rest.lastIndex))?.key else s.activeKey
            s.copy(tabs = rest, activeKey = active)
        }
        if (_ui.value.tabs.isEmpty() && _ui.value.serverConnected) newTab()
    }

    /** Hata şeridindeki "Yeniden dene" / "Yeni terminal". Kabuğu kapanmış sekmede yeni bir kabuk açılır. */
    fun retry(key: Long) {
        val tab = _ui.value.tabs.firstOrNull { it.key == key } ?: return
        if (tab.status == TerminalStatus.EXITED) {
            updateTab(key) { it.copy(terminalId = null) }
        }
        sessions[key]?.retry = 0
        open(key)
    }

    /** Sekmenin terminaline bağlanır; sunucuda yoksa (ya da kapanmışsa) yenisini açar. */
    private fun open(key: Long) {
        val s = sessions[key] ?: return
        val ep = manager.currentEndpoint() ?: return
        s.openJob?.cancel()
        s.openJob = viewModelScope.launch {
            updateTab(key) { it.copy(status = TerminalStatus.CONNECTING, error = null) }
            try {
                val known = tab(key)?.terminalId
                val alive = known != null && api.list(ep).any { it.id == known && it.running }
                val id = if (alive) known!! else api.create(ep, null, rows, cols).id
                updateTab(key) { it.copy(terminalId = id) }
                attach(s, ep, id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                updateTab(key) { it.copy(status = TerminalStatus.ERROR, error = e.userMessage) }
                scheduleRetry(s)
            }
        }
    }

    private fun attach(s: Session, ep: ChatEndpoint, id: String) {
        s.socket?.cancel()
        val gen = ++s.generation
        // Sunucu bağlanınca saklanan tüm çıktıyı yeniden gönderir: ekran sıfırdan kurulur.
        s.emulator.reset()
        s.bump()
        s.socket = api.connect(
            ep, id,
            object : TerminalSocketListener {
                override fun onOpen() {
                    if (gen != s.generation) return
                    s.retry = 0
                    updateTab(s.key) { it.copy(status = TerminalStatus.OPEN, error = null) }
                    sendResize(s.key)
                }

                override fun onOutput(text: String) {
                    if (gen != s.generation) return
                    s.emulator.feed(text)
                    s.bump()
                }

                override fun onClosed(error: String?) {
                    if (gen != s.generation) return
                    s.socket = null
                    if (error == null) {
                        updateTab(s.key) { it.copy(status = TerminalStatus.EXITED) }
                    } else {
                        updateTab(s.key) { it.copy(status = TerminalStatus.ERROR, error = error) }
                        scheduleRetry(s)
                    }
                }
            },
        )
    }

    private fun scheduleRetry(s: Session) {
        if (!_ui.value.serverConnected) return
        val wait = RETRY_MS[s.retry.coerceAtMost(RETRY_MS.lastIndex)]
        s.retry++
        viewModelScope.launch {
            delay(wait)
            if (sessions[s.key] === s && tab(s.key)?.status == TerminalStatus.ERROR && _ui.value.serverConnected) open(s.key)
        }
    }

    private fun disconnect(s: Session) {
        s.generation++
        s.openJob?.cancel()
        s.socket?.close(1000, null)
        s.socket = null
        updateTab(s.key) { it.copy(status = TerminalStatus.DISCONNECTED) }
    }

    private fun dropSession(key: Long) {
        val s = sessions.remove(key) ?: return
        s.generation++
        s.openJob?.cancel()
        s.socket?.close(1000, null)
        s.socket = null
    }

    private fun activeSocket(): WebSocket? = _ui.value.activeKey?.let { sessions[it]?.socket }

    /** Klavye girdisi. Ctrl açıksa tek karakter Ctrl ile gönderilir. */
    fun input(text: String) {
        if (text.isEmpty()) return
        val s = activeSocket() ?: return
        if (_ui.value.ctrl && text.length == 1) {
            _ui.update { it.copy(ctrl = false) }
            TerminalKeys.ctrl(text[0])?.let { s.send(it); return }
        }
        s.send(text)
    }

    /** Ek tuş satırı (Esc, Tab, oklar...): Ctrl'den etkilenmez. */
    fun key(seq: String) {
        activeSocket()?.send(seq)
    }

    fun toggleCtrl() = _ui.update { it.copy(ctrl = !it.ctrl) }

    /** Ekran boyutu değişti: öykünücüler hemen, sunucudaki PTY'ler kısa bir gecikmeyle boyutlanır. */
    fun resize(cols: Int, rows: Int) {
        if (cols == this.cols && rows == this.rows) return
        this.cols = cols
        this.rows = rows
        sessions.values.forEach { s ->
            if (s.emulator.cols != cols || s.emulator.rows != rows) {
                s.emulator.resize(cols, rows)
                s.bump()
            }
        }
        resizeJob?.cancel()
        resizeJob = viewModelScope.launch {
            delay(RESIZE_DEBOUNCE_MS)
            sessions.keys.forEach { sendResize(it) }
        }
    }

    private fun sendResize(key: Long) {
        val ep = manager.currentEndpoint() ?: return
        val id = tab(key)?.terminalId ?: return
        val s = sessions[key] ?: return
        viewModelScope.launch {
            runCatching { api.resize(ep, id, s.emulator.rows, s.emulator.cols) }
        }
    }

    private fun tab(key: Long): TerminalTab? = _ui.value.tabs.firstOrNull { it.key == key }

    private fun updateTab(key: Long, f: (TerminalTab) -> TerminalTab) =
        _ui.update { s -> s.copy(tabs = s.tabs.map { if (it.key == key) f(it) else it }) }

    override fun onCleared() {
        sessions.values.forEach { it.socket?.close(1000, null) }
        super.onCleared()
    }

    companion object {
        private const val RESIZE_DEBOUNCE_MS = 300L
        private val RETRY_MS = longArrayOf(1_000, 3_000, 6_000, 10_000, 20_000)

        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as GenCodeApplication
                val http = OkHttpClient()
                TerminalViewModel(app.connectionManager, TerminalApi(ChatApi(http), http))
            }
        }
    }
}
