package com.gencode.app.core.pairing

import com.gencode.app.core.api.GenCodeJson
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Eşleşmiş tabletlerin (IP, port, token) kalıcı ve şifreli deposu.
 *
 * Tüm durum tek bir JSON olarak serileştirilir, [SecretBox] ile (AES-256-GCM) şifrelenir ve
 * Base64 olarak [BlobStorage]'a yazılır. Token düz metin olarak hiçbir yerde saklanmaz.
 * Şifre çözülemezse (ör. Keystore anahtarı sıfırlandı) boş durumdan başlanır; kullanıcı yeniden eşleşir.
 */
class PairedServerRepository(
    private val storage: BlobStorage,
    private val box: SecretBox,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(PairedState())
    private var loaded = false

    val state: StateFlow<PairedState> = _state.asStateFlow()

    /** Depoyu bir kez okur (Keystore çağrısı ana iş parçacığında yapılmasın diye IO'da). */
    suspend fun load() = withContext(io) { mutex.withLock { loadLocked() } }

    /**
     * Yeni eşleşmeyi kaydeder (aynı sunucu varsa üzerine yazar) ve etkin sunucu yapar.
     * [kind] null ise var olan kaydın türü korunur (yeni kayıtta Android).
     */
    suspend fun upsert(payload: PairingPayload, kind: DeviceKind? = null): PairedServer = withContext(io) {
        mutex.withLock {
            loadLocked()
            val current = _state.value
            val existing = current.servers.firstOrNull { it.isSameServer(payload) }
            val server = PairedServer(
                id = existing?.id ?: idGenerator(),
                name = payload.name,
                hosts = payload.hosts,
                port = payload.port,
                token = payload.token,
                pairedAtMillis = clock(),
                kind = kind ?: existing?.kind ?: DeviceKind.ANDROID,
            )
            val servers = if (existing != null) {
                current.servers.map { if (it.id == existing.id) server else it }
            } else {
                current.servers + server
            }
            commit(PairedState(servers, activeId = server.id))
            server
        }
    }

    suspend fun setActive(id: String) = withContext(io) {
        mutex.withLock {
            loadLocked()
            val current = _state.value
            if (current.servers.any { it.id == id }) commit(current.copy(activeId = id))
        }
    }

    /** Kayıtlı sunucunun adını ve türünü değiştirir (bağlantı bilgilerine dokunmaz). Boş ad yok sayılır. */
    suspend fun edit(id: String, name: String, kind: DeviceKind) = withContext(io) {
        mutex.withLock {
            loadLocked()
            val current = _state.value
            val clean = name.trim()
            val servers = current.servers.map {
                if (it.id == id) it.copy(name = clean.ifEmpty { it.name }, kind = kind) else it
            }
            if (servers != current.servers) commit(current.copy(servers = servers))
        }
    }

    suspend fun remove(id: String) = withContext(io) {
        mutex.withLock {
            loadLocked()
            val current = _state.value
            val servers = current.servers.filterNot { it.id == id }
            val active = if (current.activeId == id) servers.firstOrNull()?.id else current.activeId
            commit(PairedState(servers, active))
        }
    }

    private fun loadLocked() {
        if (loaded) return
        _state.value = readState()
        loaded = true
    }

    private fun readState(): PairedState {
        val blob = storage.read() ?: return PairedState()
        return try {
            val plain = box.decrypt(Base64.getDecoder().decode(blob))
            GenCodeJson.instance.decodeFromString(PairedState.serializer(), plain.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            PairedState()
        }
    }

    private fun commit(newState: PairedState) {
        val json = GenCodeJson.instance.encodeToString(PairedState.serializer(), newState)
        val blob = Base64.getEncoder().encodeToString(box.encrypt(json.toByteArray(Charsets.UTF_8)))
        storage.write(blob)
        _state.value = newState
    }
}
