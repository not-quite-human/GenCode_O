package com.gencode.app.client.models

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
import com.gencode.app.client.models.data.ModelsLogic
import com.gencode.app.core.api.ModelEntry
import com.gencode.app.core.api.ModelEntryState
import com.gencode.app.core.api.ModelsResponse
import com.gencode.app.core.api.ProviderInfo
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

data class ModelsUiState(
    val connected: Boolean = false,
    val loading: Boolean = false,
    val saving: Boolean = false,
    /** Sunucunun son yanıtı (durumlar, kullanılabilir modeller). */
    val data: ModelsResponse? = null,
    /** Görünen sıra: sürüklerken yerelde değişir, bırakınca sunucuya kaydedilir. */
    val rows: List<ModelEntryState> = emptyList(),
    /** Son yükleme hatası (liste hiç gelmediyse tam ekran gösterilir). */
    val error: String? = null,
    /** API anahtarı girerken seçilebilen OpenCode sağlayıcıları. */
    val providers: List<ProviderInfo> = emptyList(),
    val savingKey: Boolean = false,
)

/**
 * KUMANDA → Modeller ekranı. Sıra, durum rozetleri ve elle aktif yapma sunucudaki ProviderManager'a
 * `/api/models...` uçlarıyla bağlanır. API anahtarı yalnızca girilirken görünür ve doğrudan tabletteki OpenCode'a kaydedilir; telefonda saklanmaz.
 */
class ModelsViewModel(
    private val manager: ConnectionManager,
    private val api: ModelsApi,
) : ViewModel() {

    private val _ui = MutableStateFlow(ModelsUiState())
    val ui: StateFlow<ModelsUiState> = _ui.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)

    /** Tek seferlik hata bildirimleri (Snackbar). */
    val messages: Flow<String> = _messages.receiveAsFlow()

    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            manager.state.collect { c ->
                val connected = c is ConnectionState.Connected
                _ui.update { it.copy(connected = connected) }
                if (connected) refresh()
            }
        }
    }

    /** [silent]: yükleniyor göstergesi olmadan (periyodik tazeleme). Sürükleme/kaydetme sürerken atlanır. */
    fun refresh(silent: Boolean = false) {
        val ep = manager.currentEndpoint() ?: return
        if (loadJob?.isActive == true || _ui.value.saving) return
        loadJob = viewModelScope.launch {
            if (!silent) _ui.update { it.copy(loading = true) }
            try {
                apply(api.list(ep))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _ui.update { it.copy(error = e.userMessage) }
                if (!silent && _ui.value.data != null) _messages.trySend(e.userMessage)
            } finally {
                _ui.update { it.copy(loading = false) }
            }
        }
    }

    /** Sürükleme sırasında: yalnızca yerel sıra değişir (satır anahtarı: `sağlayıcı/model`). */
    fun moveByKey(fromKey: String, toKey: String) {
        _ui.update { s ->
            val from = s.rows.indexOfFirst { it.entry.key == fromKey }
            val to = s.rows.indexOfFirst { it.entry.key == toKey }
            s.copy(rows = ModelsLogic.move(s.rows, from, to))
        }
    }

    /** Sürükleme bitti: yeni sırayı kaydet (değişmediyse istek atılmaz). */
    fun commitOrder() {
        val s = _ui.value
        val now = s.rows.map { it.entry }
        if (now == s.data?.entries?.map { it.entry }) return
        save { ep -> api.saveOrder(ep, now) }
    }

    fun add(entry: ModelEntry) {
        val list = ModelsLogic.add(_ui.value.rows.map { it.entry }, entry)
        save { ep -> api.saveOrder(ep, list) }
    }

    fun remove(entry: ModelEntry) {
        val list = ModelsLogic.remove(_ui.value.rows.map { it.entry }, entry)
        save { ep -> api.saveOrder(ep, list) }
    }

    /** API anahtarı penceresi açılırken: OpenCode'un sağlayıcı listesini getirir (başarısızsa elle yazılır). */
    fun loadProviders() {
        val ep = manager.currentEndpoint() ?: return
        viewModelScope.launch {
            try {
                val list = api.providers(ep)
                _ui.update { it.copy(providers = list) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ApiException) {
                // en iyi çaba: sağlayıcı kimliği elle yazılabilir
            }
        }
    }

    /** Anahtarı OpenCode'a kaydeder; [onResult] başarıda sağlayıcı kimliğiyle, hatada hata metniyle çağrılır. */
    fun saveApiKey(providerId: String, apiKey: String, onResult: (Result<String>) -> Unit) {
        val ep = manager.currentEndpoint() ?: run {
            onResult(Result.failure(IllegalStateException("Sunucuya bağlı değil.")))
            return
        }
        viewModelScope.launch {
            _ui.update { it.copy(savingKey = true) }
            try {
                val r = api.saveApiKey(ep, providerId.trim(), apiKey)
                onResult(Result.success(r.providerId))
                refresh(silent = true) // yeni sağlayıcının modelleri "Model ekle" listesine gelsin
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                onResult(Result.failure(IllegalStateException(e.userMessage)))
            } finally {
                _ui.update { it.copy(savingKey = false) }
            }
        }
    }

    /** Ekrandan Snackbar mesajı göndermek için (ör. anahtar kaydedildi). */
    fun postMessage(text: String) { _messages.trySend(text) }

    fun activate(entry: ModelEntry) = save { ep -> api.activate(ep, entry) }

    fun setResetHour(hour: Int) {
        val list = _ui.value.rows.map { it.entry }
        save { ep -> api.saveOrder(ep, list, resetHour = hour) }
    }

    private fun save(call: suspend (ChatEndpoint) -> ModelsResponse) {
        val ep = manager.currentEndpoint() ?: return
        loadJob?.cancel()
        viewModelScope.launch {
            _ui.update { it.copy(saving = true) }
            try {
                apply(call(ep))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _messages.trySend(e.userMessage)
                // Yerel sıra sunucudakinden sapmış olabilir: sunucunun haliyle düzelt.
                _ui.update { s -> s.copy(rows = s.data?.entries.orEmpty()) }
            } finally {
                _ui.update { it.copy(saving = false) }
            }
        }
    }

    private fun apply(r: ModelsResponse) {
        // Kullanılabilir model listesi boş geldiyse (OpenCode kısa süreliğine yanıtsız) eldekini koru.
        _ui.update { s ->
            val keepAvailable = r.available.isEmpty() && r.availableError != null && s.data?.available?.isNotEmpty() == true
            s.copy(
                data = if (keepAvailable) r.copy(available = s.data!!.available) else r,
                rows = r.entries,
                error = null,
            )
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as GenCodeApplication
                ModelsViewModel(app.connectionManager, ModelsApi(ChatApi(OkHttpClient())))
            }
        }
    }
}
