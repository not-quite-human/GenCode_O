package com.gencode.app.client.team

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
import com.gencode.app.client.models.data.ModelsApi
import com.gencode.app.client.team.data.TeamApi
import com.gencode.app.client.team.data.TeamLogic
import com.gencode.app.core.api.AvailableModel
import com.gencode.app.core.api.ModelRef
import com.gencode.app.core.api.TeamConfig
import com.gencode.app.core.api.TeamMember
import com.gencode.app.core.api.TeamRunState
import com.gencode.app.core.api.TeamStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

data class TeamUiState(
    val connected: Boolean = false,
    val loading: Boolean = false,
    /** Kaydet / başlat / durdur isteği sürüyor. */
    val busy: Boolean = false,
    /** Sunucunun son yanıtı. */
    val status: TeamStatus? = null,
    /** Ekranda düzenlenen ayar. Kullanıcı değiştirmediyse ([dirty] false) sunucudakini izler. */
    val draft: TeamConfig = TeamLogic.defaultConfig(),
    val dirty: Boolean = false,
    /** Ekibe verilecek ilk yönerge. */
    val prompt: String = "",
    /** OpenCode'daki kullanılabilir modeller (üyeye model seçmek için). */
    val models: List<AvailableModel> = emptyList(),
    val error: String? = null,
) {
    val running: Boolean get() = status?.state == TeamRunState.RUNNING
}

/**
 * KUMANDA → Ekip ekranı. Ekip kurulur (rol, talimat, model, sıra, döngü sınırı, bitiş sözcüğü), tabletteki
 * aktarım motoru (`/api/team...`) başlatılır / durdurulur; oturumlar arasında giden mesajlar ekran açıkken
 * düzenli yoklanarak canlı gösterilir.
 */
class TeamViewModel(
    private val manager: ConnectionManager,
    private val api: TeamApi,
    private val modelsApi: ModelsApi,
) : ViewModel() {

    private val _ui = MutableStateFlow(TeamUiState())
    val ui: StateFlow<TeamUiState> = _ui.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)

    /** Tek seferlik hata bildirimleri (Snackbar). */
    val messages: Flow<String> = _messages.receiveAsFlow()

    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            manager.state.collect { c ->
                val connected = c is ConnectionState.Connected
                _ui.update { it.copy(connected = connected) }
                if (connected) {
                    refresh()
                    loadModels()
                }
            }
        }
    }

    /** [silent]: yükleniyor göstergesi olmadan (canlı yoklama). Bir istek sürerken atlanır. */
    fun refresh(silent: Boolean = false) {
        val ep = manager.currentEndpoint() ?: return
        if (loadJob?.isActive == true || _ui.value.busy) return
        loadJob = viewModelScope.launch {
            if (!silent) _ui.update { it.copy(loading = true) }
            try {
                apply(api.status(ep))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _ui.update { it.copy(error = e.userMessage) }
                if (!silent && _ui.value.status != null) _messages.trySend(e.userMessage)
            } finally {
                _ui.update { it.copy(loading = false) }
            }
        }
    }

    fun loadModels() {
        val ep = manager.currentEndpoint() ?: return
        viewModelScope.launch {
            try {
                val list = modelsApi.list(ep).available
                if (list.isNotEmpty()) _ui.update { it.copy(models = list) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ApiException) {
                // en iyi çaba: model seçilmezse aktif model kullanılır
            }
        }
    }

    // ---- düzenleme (yalnızca yerel) ------------------------------------------------------------

    private fun edit(block: (TeamConfig) -> TeamConfig) {
        if (_ui.value.running) return
        _ui.update { it.copy(draft = block(it.draft), dirty = true) }
    }

    fun addMember(role: String) = edit { it.copy(members = TeamLogic.addMember(it.members, role)) }
    fun removeMember(index: Int) = edit { it.copy(members = TeamLogic.removeMember(it.members, index)) }
    fun moveMember(from: Int, to: Int) = edit { it.copy(members = TeamLogic.move(it.members, from, to)) }
    fun updateMember(index: Int, member: TeamMember) = edit { it.copy(members = TeamLogic.update(it.members, index, member)) }
    fun setModel(index: Int, model: ModelRef?) = edit { c ->
        c.members.getOrNull(index)?.let { c.copy(members = TeamLogic.update(c.members, index, it.copy(model = model))) } ?: c
    }
    fun setRounds(rounds: Int) = edit { it.copy(maxRounds = TeamLogic.setRounds(rounds)) }
    fun setStopWord(word: String) = edit { it.copy(stopWord = word.take(40)) }
    fun setPrompt(text: String) = _ui.update { it.copy(prompt = text) }

    /** Yerel değişiklikleri bırakıp sunucudaki ayara döner (sunucuda yoksa önerilen ekip). */
    fun resetDraft() = _ui.update { s -> s.copy(draft = TeamLogic.draftFrom(s.status?.config ?: TeamConfig()), dirty = false) }

    // ---- sunucu işlemleri ----------------------------------------------------------------------

    fun save() {
        val config = TeamLogic.clean(_ui.value.draft)
        if (TeamLogic.validate(config) != null) return
        call { ep -> api.save(ep, config) }
    }

    fun start() {
        val s = _ui.value
        val config = TeamLogic.clean(s.draft)
        if (!TeamLogic.canStart(config, s.prompt, s.status?.state)) return
        call { ep -> api.start(ep, s.prompt.trim(), config) }
    }

    fun stop() = call { ep -> api.stop(ep) }

    private fun call(block: suspend (ChatEndpoint) -> TeamStatus) {
        val ep = manager.currentEndpoint() ?: return
        loadJob?.cancel()
        viewModelScope.launch {
            _ui.update { it.copy(busy = true) }
            try {
                val status = block(ep)
                _ui.update { it.copy(dirty = false) }
                apply(status)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _messages.trySend(e.userMessage)
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    private fun apply(status: TeamStatus) {
        _ui.update { s ->
            if (s.status?.revision == status.revision && s.status == status && s.error == null) return@update s
            s.copy(
                status = status,
                // Kullanıcı düzenlemiyorsa (ya da ekip çalışıyorsa) ekranda sunucudaki ekip görünür.
                draft = if (!s.dirty || status.state == TeamRunState.RUNNING) TeamLogic.draftFrom(status.config) else s.draft,
                dirty = s.dirty && status.state != TeamRunState.RUNNING,
                error = null,
            )
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as GenCodeApplication
                val chat = ChatApi(OkHttpClient())
                TeamViewModel(app.connectionManager, TeamApi(chat), ModelsApi(chat))
            }
        }
    }
}
