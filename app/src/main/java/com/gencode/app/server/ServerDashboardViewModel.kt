package com.gencode.app.server

import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gencode.app.GenCodeApplication
import com.gencode.app.core.settings.SettingsRepository
import com.gencode.app.server.files.StorageAccess
import com.gencode.app.server.net.DeviceAddress
import com.gencode.app.server.net.NetworkAddresses
import com.gencode.app.server.pairing.DeviceName
import com.gencode.app.server.runtime.KtorState
import com.gencode.app.server.runtime.ServerRuntime
import com.gencode.app.server.service.GenCodeServerService
import com.gencode.app.server.service.PowerSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DeviceProbe(
    val addresses: List<DeviceAddress> = emptyList(),
    /** null = henüz ölçülmedi. */
    val openCodeRunning: Boolean? = null,
    val batteryExempt: Boolean = false,
    val notificationsEnabled: Boolean = true,
    /** Tam depolama erişimi (dosya API'si) verildi mi? */
    val storageGranted: Boolean = false,
)

data class DashboardUi(
    val port: Int = SettingsRepository.DEFAULT_SERVER_PORT,
    val autoStart: Boolean = false,
    val token: String? = null,
    val ktor: KtorState = KtorState.Stopped,
    val serviceActive: Boolean = false,
    val logs: List<String> = emptyList(),
    val probe: DeviceProbe = DeviceProbe(),
    /** Eşleştirme QR'ında görünen cihaz adı. */
    val deviceName: String = "",
)

class ServerDashboardViewModel(private val app: GenCodeApplication) : ViewModel() {

    private val repo = app.settingsRepository
    private val bridge = app.termuxBridge
    private val probe = MutableStateFlow(DeviceProbe())
    private val deviceName = DeviceName.get(app)

    private val prefs = combine(repo.serverPort, repo.autoStartOnBoot, repo.serverToken) { port, auto, token ->
        Triple(port, auto, token)
    }
    private val runtime = combine(ServerRuntime.ktor, ServerRuntime.serviceActive, ServerRuntime.logs) { k, a, l ->
        Triple(k, a, l)
    }

    val ui: StateFlow<DashboardUi> = combine(prefs, runtime, probe) { (port, auto, token), (k, active, logs), p ->
        DashboardUi(port, auto, token, k, active, logs, p, deviceName)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DashboardUi())

    init {
        // İlk çalıştırmada token'ı üret (servis de üretir; DataStore yazmaları atomik olduğundan çakışmaz).
        viewModelScope.launch { repo.getOrCreateServerToken() }
    }

    /** Dosya API'sinin izinli kökleri (ayarlardan canlı). */
    val fileRoots: StateFlow<List<String>> = repo.fileRoots
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsRepository.DEFAULT_FILE_ROOTS)

    /** Her satır bir kök; geçersiz satırlar (mutlak olmayanlar) atılır. */
    fun saveFileRoots(text: String) {
        viewModelScope.launch { repo.setFileRoots(text.lines()) }
    }

    fun refresh() {
        viewModelScope.launch {
            val running = bridge.isOpenCodeRunning()
            val addresses = withContext(Dispatchers.IO) { NetworkAddresses.list(app) }
            probe.update {
                DeviceProbe(
                    addresses = addresses,
                    openCodeRunning = running,
                    batteryExempt = PowerSettings.isIgnoringBatteryOptimizations(app),
                    notificationsEnabled = NotificationManagerCompat.from(app).areNotificationsEnabled(),
                    storageGranted = StorageAccess.isGranted(app),
                )
            }
        }
    }

    fun startServer() {
        runCatching { GenCodeServerService.start(app) }
            .onFailure { ServerRuntime.log("Servis başlatılamadı: ${it.message}") }
    }

    fun stopServer() {
        runCatching { GenCodeServerService.stop(app) }
            .onFailure { ServerRuntime.log("Servis durdurulamadı: ${it.message}") }
    }

    /** Geçerliyse kaydeder ve true döner. */
    fun savePort(text: String): Boolean {
        val port = text.trim().toIntOrNull()
        if (port == null || port !in SettingsRepository.MIN_SERVER_PORT..SettingsRepository.MAX_SERVER_PORT) return false
        viewModelScope.launch { repo.setServerPort(port) }
        return true
    }

    fun setAutoStart(enabled: Boolean) {
        viewModelScope.launch { repo.setAutoStartOnBoot(enabled) }
    }

    /**
     * Yeni token üretir. Çalışan sunucu token'ı her istekte güncel değerden okuduğu için (bkz. `ApiDeps.tokenProvider`)
     * eski token durdurmadan, anında geçersiz olur; kumandalar yeniden eşleşmek zorundadır.
     */
    fun regenerateToken() {
        viewModelScope.launch {
            repo.regenerateServerToken()
            ServerRuntime.log("Erişim anahtarı yenilendi; eski anahtar geçersiz.")
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { ServerDashboardViewModel(this[APPLICATION_KEY] as GenCodeApplication) }
        }
    }
}
