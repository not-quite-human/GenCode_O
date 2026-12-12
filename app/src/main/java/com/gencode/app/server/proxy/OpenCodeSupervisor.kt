package com.gencode.app.server.proxy

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** OpenCode sürecini başlatan/yeniden başlatan işlem (Android'siz test edilebilsin diye arayüz). */
interface OpenCodeLauncher {
    /** Zaten çalışıyorsa dokunmaz; değilse başlatır ve yanıt verene kadar bekler. */
    suspend fun start(): LaunchResult

    /** Durdurup yeniden başlatır. */
    suspend fun restart(): LaunchResult
}

data class LaunchResult(val ok: Boolean, val detail: String? = null)

/** [OpenCodeSupervisor.requestRestart] sonucu. */
sealed interface RestartOutcome {
    /** Yeniden başlatma bu çağrıyla başlatıldı (arka planda sürüyor). */
    data object Started : RestartOutcome

    /** Zaten bir başlatma denemesi sürüyor. */
    data object InProgress : RestartOutcome

    /** Sunucu uzaktan durduruldu; kumanda "başlat" diyene kadar otomatik başlatma yapılmaz. */
    data object Paused : RestartOutcome

    /** Son denemeden beri bekleme süresi dolmadı. */
    data class CoolingDown(val retryInSeconds: Int, val lastFailure: String?) : RestartOutcome
}

/**
 * OpenCode'u otomatik yeniden başlatma denemelerini yönetir.
 *
 * - Tek seferde tek deneme (isteğe bağlı çağrılar birleşir), denemeler arasında [cooldownMs] bekleme.
 * - İlk deneme `start` (kapalıysa aç), başarısızlık sürerse sonrakiler `restart` (kapat + aç).
 * - Çağrı ASLA bloklamaz: istek yolunu 60 sn'lik başlatma beklemesiyle kilitlemeyiz; kumandaya 503 + Retry-After döneriz.
 */
class OpenCodeSupervisor(
    private val launcher: OpenCodeLauncher,
    private val scope: CoroutineScope,
    private val cooldownMs: Long = 30_000,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) {
    private val lock = Any()
    private var job: Job? = null
    private var lastAttemptAt: Long? = null
    private var failures = 0
    private var failure: String? = null

    /** Şu an arka planda bir başlatma denemesi sürüyor mu. */
    val isRestarting: Boolean get() = synchronized(lock) { job?.isActive == true }

    /** Son başarısız denemenin nedeni; başarılı bağlantıdan sonra null. */
    val lastFailure: String? get() = synchronized(lock) { failure }

    /** true iken [requestRestart] hiçbir şey başlatmaz ([RestartOutcome.Paused] döner). */
    @Volatile var paused: Boolean = false

    /** [force] true ise (ör. parola uyuşmazlığı) ilk denemede de `restart` kullanılır. */
    fun requestRestart(reason: String, force: Boolean = false): RestartOutcome = synchronized(lock) {
        if (paused) return RestartOutcome.Paused
        if (job?.isActive == true) return RestartOutcome.InProgress
        val now = clock()
        val last = lastAttemptAt
        if (last != null) {
            val remaining = cooldownMs - (now - last)
            if (remaining > 0) {
                return RestartOutcome.CoolingDown(((remaining + 999) / 1000).toInt(), failure)
            }
        }
        lastAttemptAt = now
        val useRestart = force || failures > 0
        log("OpenCode otomatik ${if (useRestart) "yeniden başlatılıyor" else "başlatılıyor"} ($reason).")
        job = scope.launch {
            val result = try {
                if (useRestart) launcher.restart() else launcher.start()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LaunchResult(false, e.message ?: e.javaClass.simpleName)
            }
            synchronized(lock) {
                if (result.ok) {
                    failures = 0
                    failure = null
                } else {
                    failures++
                    failure = result.detail ?: "bilinmeyen hata"
                }
            }
            log(if (result.ok) "OpenCode otomatik başlatma başarılı." else "OpenCode otomatik başlatma başarısız: ${result.detail.orEmpty()}")
        }
        RestartOutcome.Started
    }

    /** OpenCode'a başarıyla bağlanıldığında çağrılır; hata sayacını ve bekleme süresini sıfırlar. */
    fun reportHealthy() {
        synchronized(lock) {
            failures = 0
            failure = null
            lastAttemptAt = null
        }
    }
}
