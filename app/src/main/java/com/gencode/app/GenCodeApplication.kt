package com.gencode.app

import android.app.Application
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.client.connection.AndroidPhoneNetwork
import com.gencode.app.client.connection.ConnectionManager
import com.gencode.app.client.connection.ConnectionState
import com.gencode.app.client.connection.OkHttpServerProbe
import com.gencode.app.client.files.data.TransferManager
import com.gencode.app.core.pairing.KeystoreSecretBox
import com.gencode.app.core.pairing.PairedServerRepository
import com.gencode.app.core.pairing.SharedPrefsBlobStorage
import com.gencode.app.core.settings.SettingsRepository
import com.gencode.app.core.settings.settingsDataStore
import com.gencode.app.server.termux.TermuxBridge
import com.gencode.app.server.termux.TermuxBridgeConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking

class GenCodeApplication : Application() {

    /** Uygulama genelinde tek DataStore örneği üzerinden çalışan ayar deposu. */
    val settingsRepository: SettingsRepository by lazy { SettingsRepository(settingsDataStore) }

    /**
     * OpenCode'un sabit parolası (ilk erişimde üretilip DataStore'a yazılır). Köprü yapılandırması değişmez
     * olduğundan parola köprü kurulmadan önce, tek seferlik kısa bir okumayla alınır.
     */
    private val openCodePassword: String by lazy {
        runBlocking(Dispatchers.IO) { settingsRepository.getOrCreateOpenCodePassword() }
    }

    /** SUNUCU modu: Termux/OpenCode köprüsü (tek örnek). OpenCode, bu parolayla açılır ve proxy bu parolayla bağlanır. */
    val termuxBridge: TermuxBridge by lazy { TermuxBridge(this, TermuxBridgeConfig(password = openCodePassword)) }

    /** KUMANDA modu: eşleşmiş tabletler (Keystore ile şifreli). */
    val pairedServerRepository: PairedServerRepository by lazy {
        PairedServerRepository(SharedPrefsBlobStorage(this), KeystoreSecretBox())
    }

    /** KUMANDA modu: tablet bağlantısı (hosts'u sırayla dener). */
    val connectionManager: ConnectionManager by lazy {
        ConnectionManager(pairedServerRepository, OkHttpServerProbe(), phoneNetwork)
    }

    /** KUMANDA modu: telefonun ağ durumu (bağlantı hatası teşhisi ve ağ değişince hemen yeniden deneme). */
    val phoneNetwork: AndroidPhoneNetwork by lazy { AndroidPhoneNetwork(this) }

    /**
     * KUMANDA modu: indirme/yükleme yöneticisi. Uygulama ömürlüdür; Dosyalar ekranından çıkmak ya da sekme değiştirmek
     * aktarımı kesmez. Sunucu adresini her istekte bağlantı yöneticisinden alır.
     */
    val transferManager: TransferManager by lazy {
        TransferManager(
            context = this,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            endpoint = {
                (connectionManager.state.value as? ConnectionState.Connected)?.let { ChatEndpoint(it.baseUrl, it.token) }
            },
        )
    }
}
