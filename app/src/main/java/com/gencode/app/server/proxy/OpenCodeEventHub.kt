package com.gencode.app.server.proxy

import com.gencode.app.core.api.GenCodeEvent
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * OpenCode'un olay akışını TEK bir upstream bağlantısıyla dinler ve her kumandaya [SharedFlow] üzerinden dağıtır.
 *
 * - Bağlantı kopunca üstel geri çekilmeyle yeniden bağlanır ve [OpenCodeSupervisor]'dan OpenCode'u
 *   (gerekirse) yeniden başlatmasını ister.
 * - Bağlantı durumu değişince kumandalara [GenCodeEvent.OpenCodeStatus] gönderilir.
 * - Yanıt bekleyen izin isteklerini ezbere tutar, böylece `POST /api/permissions/{id}` yalnızca izin kimliğiyle çalışır.
 * - Yavaş bir kumanda diğerlerini ve OpenCode'u bekletmez: tampon dolunca en eski olaylar düşer.
 *   Düşen bir `message.text.delta`, ilgili `message.text.end` olayındaki tam metinle düzelir.
 */
class OpenCodeEventHub(
    private val source: OpenCodeEventSource,
    private val gateway: OpenCodeGateway,
    private val supervisor: OpenCodeSupervisor,
    private val log: (String) -> Unit = {},
    private val newTranslator: () -> OpenCodeEventTranslator = { OpenCodeEventTranslator() },
    private val retryDelayMillis: (failures: Int) -> Long = ::defaultRetryDelay,
) {
    /** Akıştaki sıra numarası (SSE `id:` alanı). Numara atlaması kaçan olay demektir. */
    data class Sequenced(val seq: Long, val event: GenCodeEvent)

    private val seq = AtomicLong(0)
    private val _events = MutableSharedFlow<Sequenced>(
        replay = 0,
        extraBufferCapacity = BUFFER_SIZE,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<Sequenced> = _events.asSharedFlow()

    private val _connected = MutableStateFlow(false)

    /** OpenCode olay akışına şu an bağlı mı. */
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val pendingPermissions = ConcurrentHashMap<String, String>()

    @Volatile private var job: Job? = null

    /** İzin kimliğinin ait olduğu oturum; bilinmiyorsa null. */
    fun sessionIdForPermission(permissionId: String): String? = pendingPermissions[permissionId]

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch { runLoop() }
    }

    fun stop() {
        job?.cancel()
        job = null
        _connected.value = false
    }

    private suspend fun runLoop() {
        var failures = 0
        var announced: Boolean? = null // en son kumandalara bildirilen bağlantı durumu
        while (currentCoroutineContext().isActive) {
            val translator = newTranslator()
            var gotFirst = false
            var authFailed = false
            try {
                source.open().collect { raw ->
                    if (!gotFirst) {
                        gotFirst = true
                        failures = 0
                        supervisor.reportHealthy()
                        _connected.value = true
                        if (announced != true) {
                            announced = true
                            publish(GenCodeEvent.OpenCodeStatus(running = true, message = "OpenCode bağlantısı kuruldu.", resync = true))
                        }
                        seedPendingPermissions()
                    }
                    for (e in translator.translate(raw)) handle(e)
                }
                log("OpenCode olay akışı kapandı.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: OpenCodeAuthException) {
                authFailed = true
                log("OpenCode parolayı reddetti; OpenCode yeniden başlatılacak.")
            } catch (e: Exception) {
                log("OpenCode olay akışı hatası: ${e.message ?: e.javaClass.simpleName}")
            }

            _connected.value = false
            pendingPermissions.clear()
            if (announced != false) {
                announced = false
                publish(GenCodeEvent.OpenCodeStatus(running = false, message = "OpenCode bağlantısı koptu; yeniden bağlanılıyor."))
            }
            supervisor.requestRestart("olay akışı koptu", force = authFailed)
            delay(retryDelayMillis(failures))
            failures++
        }
    }

    private fun handle(e: GenCodeEvent) {
        when (e) {
            is GenCodeEvent.PermissionAsked -> {
                // Aynı istek hem akıştan hem yeniden bağlanma taramasından gelebilir: yalnızca ilkini ilet.
                if (pendingPermissions.putIfAbsent(e.permissionId, e.sessionId) == null) publish(e)
            }
            is GenCodeEvent.PermissionReplied -> {
                pendingPermissions.remove(e.permissionId)
                publish(e)
            }
            else -> publish(e)
        }
    }

    /** Yeniden bağlanırken yanıt bekleyen izinleri bulur; kumanda bir onay isteğini kaçırıp ajanı takılı bırakmasın. */
    private suspend fun seedPendingPermissions() {
        val pending = try {
            gateway.listPendingPermissions()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return // en iyi çaba
        }
        for (p in pending) handle(p)
    }

    private fun publish(event: GenCodeEvent) {
        _events.tryEmit(Sequenced(seq.incrementAndGet(), event))
    }

    companion object {
        const val BUFFER_SIZE = 1_024
    }
}

/** 1, 2, 4, 8, 15, 15… saniye. */
internal fun defaultRetryDelay(failures: Int): Long = minOf(15_000L, 1_000L shl minOf(failures, 4))
