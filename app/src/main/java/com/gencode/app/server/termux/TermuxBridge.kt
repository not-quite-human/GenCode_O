package com.gencode.app.server.termux

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.UUID

/**
 * GenCode ↔ Termux köprüsü. Termux'un RUN_COMMAND intent'iyle (izin: com.termux.permission.RUN_COMMAND)
 * kullanıcı Termux'u açmadan komut çalıştırır; çıktıyı PendingIntent sonucuyla alır.
 *
 * Extra adları termux-app `TermuxConstants.TERMUX_APP.RUN_COMMAND_SERVICE` sınıfından birebir alınmıştır.
 */
class TermuxBridge(
    context: Context,
    val config: TermuxBridgeConfig = TermuxBridgeConfig(),
) {
    private val appContext = context.applicationContext
    private val lifecycleLock = Mutex()

    // ---- Termux durumu -------------------------------------------------------------------------

    fun isTermuxInstalled(): Boolean = try {
        val pm = appContext.packageManager
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(TERMUX_PACKAGE, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(TERMUX_PACKAGE, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun hasRunCommandPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, PERMISSION_RUN_COMMAND) == PackageManager.PERMISSION_GRANTED

    // ---- OpenCode yaşam döngüsü ----------------------------------------------------------------

    /** Zaten çalışıyorsa dokunmaz; değilse başlatır ve HTTP yanıt verene kadar bekler. */
    suspend fun startOpenCode(): OpenCodeActionResult = lifecycleLock.withLock { startLocked() }

    suspend fun stopOpenCode(): OpenCodeActionResult = lifecycleLock.withLock { stopLocked() }

    suspend fun restartOpenCode(): OpenCodeActionResult = lifecycleLock.withLock {
        val stopped = stopLocked()
        if (!stopped.ok) stopped else startLocked()
    }

    /** `config.baseUrl` adresine kısa timeout'lu HTTP isteği. Herhangi bir HTTP yanıtı (401 dahil) = çalışıyor. */
    suspend fun isOpenCodeRunning(): Boolean = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(config.baseUrl + config.probePath).openConnection() as HttpURLConnection).apply {
                connectTimeout = config.probeTimeoutMs
                readTimeout = config.probeTimeoutMs
                instanceFollowRedirects = false
                requestMethod = "GET"
            }
            conn.connect() // TCP bağlantısı kurulamazsa IOException → çalışmıyor
            try {
                conn.responseCode
            } catch (_: SocketTimeoutException) {
                // Bağlandı ama yanıt yavaş: sunucu dinliyor, ayakta sayılır.
            }
            true
        } catch (_: IOException) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    /** Container içindeki OpenCode günlüğünün son satırları (başlatma hatası teşhisi için). */
    suspend fun readLogTail(lines: Int = 20): String? =
        (runCustomCommand(TermuxCommands.tailLog(config, lines), 30_000) as? CommandResult.Finished)
            ?.takeIf { it.isSuccess }?.stdout?.trim()?.ifEmpty { null }

    // ---- Kurulum teşhisi -----------------------------------------------------------------------

    /** Önce yerel kontroller (hızlı), sonra Termux'a tek bir teşhis komutu gönderir. */
    suspend fun checkSetup(): SetupReport {
        if (!isTermuxInstalled()) return SetupReport(SetupState.TERMUX_NOT_INSTALLED)
        if (!hasRunCommandPermission()) return SetupReport(SetupState.PERMISSION_NOT_GRANTED)
        // 1) Hızlı ping: Termux'a hiç ulaşılabiliyor mu? (Soğuk başlangıç için cömert ama sınırlı süre.)
        val ping = runCustomCommand(TermuxCommands.PING, PING_TIMEOUT_MS)
        if (ping is CommandResult.Failed) return failedReport(ping)
        // 2) Araçların kurulu olup olmadığı (dosya sistemi kontrolü; hızlı).
        return when (val r = runCustomCommand(TermuxCommands.setupProbe(config), SETUP_PROBE_TIMEOUT_MS)) {
            is CommandResult.Failed -> failedReport(r)
            is CommandResult.Finished ->
                TermuxCommands.evaluateSetup(TermuxCommands.parseSetupMarkers(r.stdout), config)
        }
    }

    private fun failedReport(r: CommandResult.Failed): SetupReport = when (r.reason) {
        FailureReason.TERMUX_NOT_INSTALLED -> SetupReport(SetupState.TERMUX_NOT_INSTALLED)
        FailureReason.PERMISSION_NOT_GRANTED -> SetupReport(SetupState.PERMISSION_NOT_GRANTED)
        FailureReason.EXTERNAL_APPS_DISABLED -> SetupReport(SetupState.EXTERNAL_APPS_DISABLED)
        else -> SetupReport(SetupState.TERMUX_NOT_RESPONDING, describe(r))
    }

    /** Kullanıcıya gösterilecek, nedeni ayırt eden kısa teşhis metni. */
    private fun describe(r: CommandResult.Failed): String = when (r.reason) {
        FailureReason.TIMEOUT ->
            "TIMEOUT: Termux komuta hiç yanıt vermedi (Termux'u bir kez aç; pil kısıtlaması 'Kısıtlanmamış' olmalı; " +
                "allow-external-apps ekledikten sonra Termux'u kapatıp aç)"
        FailureReason.TERMUX_SERVICE_UNAVAILABLE ->
            "SERVICE: Termux RunCommandService başlatılamadı" + (r.detail?.let { " — $it" } ?: "")
        else -> "${r.reason.name}: ${r.detail ?: "-"}"
    }

    // ---- Genel komut çalıştırma ----------------------------------------------------------------

    /**
     * Termux'ta `bash -lc <cmd>` çalıştırır (arka plan "app-shell" runner'ı: Termux penceresi açılmaz,
     * "diğer uygulamaların üzerinde göster" izni gerekmez) ve sonucu PendingIntent ile bekler.
     */
    suspend fun runCustomCommand(cmd: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): CommandResult {
        if (!isTermuxInstalled()) return CommandResult.Failed(FailureReason.TERMUX_NOT_INSTALLED)
        if (!hasRunCommandPermission()) return CommandResult.Failed(FailureReason.PERMISSION_NOT_GRANTED)

        val resultAction = RESULT_ACTION_PREFIX + UUID.randomUUID()
        val deferred = CompletableDeferred<CommandResult>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                deferred.complete(parseResult(intent))
            }
        }
        // Sonucu yalnızca bu uygulama alsın: dışa kapalı alıcı + açık paket adlı PendingIntent.
        ContextCompat.registerReceiver(
            appContext, receiver, IntentFilter(resultAction), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        try {
            // Termux sonuç extra'larını intent'e eklediği için PendingIntent değişebilir (mutable) olmalı.
            val mutableFlag = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(
                appContext,
                resultAction.hashCode(),
                Intent(resultAction).setPackage(appContext.packageName),
                PendingIntent.FLAG_ONE_SHOT or mutableFlag,
            )
            val intent = Intent().apply {
                setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
                action = ACTION_RUN_COMMAND
                putExtra(EXTRA_COMMAND_PATH, BASH_PATH)
                putExtra(EXTRA_ARGUMENTS, arrayOf("-lc", cmd))
                putExtra(EXTRA_WORKDIR, TERMUX_HOME)
                putExtra(EXTRA_RUNNER, "app-shell")
                putExtra(EXTRA_BACKGROUND, true) // eski Termux sürümleri için (EXTRA_RUNNER varsa o geçerli)
                putExtra(EXTRA_COMMAND_LABEL, "GenCode")
                putExtra(EXTRA_PENDING_INTENT, pending)
            }
            val started = try {
                appContext.startForegroundService(intent)
            } catch (e: SecurityException) {
                return CommandResult.Failed(FailureReason.PERMISSION_NOT_GRANTED, e.message)
            } catch (e: IllegalStateException) {
                // Uygulama arka plandayken ön plan servisi başlatma yasağı vb.
                return CommandResult.Failed(FailureReason.TERMUX_SERVICE_UNAVAILABLE, e.message)
            }
            if (started == null) return CommandResult.Failed(FailureReason.TERMUX_SERVICE_UNAVAILABLE)
            return withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: CommandResult.Failed(FailureReason.TIMEOUT)
        } finally {
            runCatching { appContext.unregisterReceiver(receiver) }
        }
    }

    // ---- İç yardımcılar ------------------------------------------------------------------------

    private suspend fun startLocked(): OpenCodeActionResult {
        if (isOpenCodeRunning()) return OpenCodeActionResult.ok(alreadyInState = true)
        when (val r = runCustomCommand(TermuxCommands.start(config), LAUNCH_TIMEOUT_MS)) {
            is CommandResult.Failed -> return OpenCodeActionResult.failure(r.reason, r.detail)
            is CommandResult.Finished -> if (!r.isSuccess) {
                return OpenCodeActionResult.failure(FailureReason.COMMAND_FAILED, r.stderr.ifBlank { r.stdout }.trim())
            }
        }
        return if (waitUntil(config.startupWaitMs) { isOpenCodeRunning() }) {
            OpenCodeActionResult.ok()
        } else {
            OpenCodeActionResult.failure(FailureReason.START_TIMEOUT, readLogTail())
        }
    }

    private suspend fun stopLocked(): OpenCodeActionResult {
        val r = runCustomCommand(TermuxCommands.stop(config), LAUNCH_TIMEOUT_MS)
        if (r is CommandResult.Failed) return OpenCodeActionResult.failure(r.reason, r.detail)
        // `kill` hiç oturum yoksa sıfır dışı dönebilir; asıl ölçüt portun kapanmasıdır.
        val stopped = waitUntil(config.stopWaitMs) { !isOpenCodeRunning() }
        return if (stopped) {
            OpenCodeActionResult.ok(alreadyInState = (r as? CommandResult.Finished)?.isSuccess == false)
        } else {
            OpenCodeActionResult.failure(FailureReason.COMMAND_FAILED, "OpenCode durdurulamadı (port hâlâ yanıt veriyor).")
        }
    }

    private suspend fun waitUntil(timeoutMs: Long, condition: suspend () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            if (condition()) return true
            if (SystemClock.elapsedRealtime() >= deadline) return false
            delay(POLL_INTERVAL_MS)
        }
    }

    private fun parseResult(intent: Intent): CommandResult {
        val bundle = intent.getBundleExtra(EXTRA_RESULT_BUNDLE)
            ?: return CommandResult.Failed(FailureReason.TERMUX_ERROR, "Termux sonuç döndürmedi.")
        return TermuxResults.interpret(
            err = bundle.getInt(RESULT_ERR, TermuxResults.ERR_OK),
            errmsg = bundle.getString(RESULT_ERRMSG).orEmpty(),
            exitCode = bundle.getInt(RESULT_EXIT_CODE, -1),
            stdout = bundle.getString(RESULT_STDOUT).orEmpty(),
            stderr = bundle.getString(RESULT_STDERR).orEmpty(),
        )
    }

    companion object {
        const val TERMUX_PACKAGE = "com.termux"
        const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"

        private const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
        private const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"

        private const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
        private const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
        private const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
        private const val EXTRA_RUNNER = "com.termux.RUN_COMMAND_RUNNER"
        private const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
        private const val EXTRA_COMMAND_LABEL = "com.termux.RUN_COMMAND_COMMAND_LABEL"
        private const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"

        // Sonuç: intent extra "result" (Bundle) içinde.
        private const val EXTRA_RESULT_BUNDLE = "result"
        private const val RESULT_STDOUT = "stdout"
        private const val RESULT_STDERR = "stderr"
        private const val RESULT_EXIT_CODE = "exitCode"
        private const val RESULT_ERR = "err"
        private const val RESULT_ERRMSG = "errmsg"

        private const val TERMUX_HOME = "/data/data/com.termux/files/home"
        private const val BASH_PATH = "/data/data/com.termux/files/usr/bin/bash"

        private const val RESULT_ACTION_PREFIX = "com.gencode.app.TERMUX_RESULT."
        private const val DEFAULT_TIMEOUT_MS = 60_000L
        private const val LAUNCH_TIMEOUT_MS = 30_000L
        private const val PING_TIMEOUT_MS = 45_000L
        private const val SETUP_PROBE_TIMEOUT_MS = 30_000L
        private const val POLL_INTERVAL_MS = 1_000L
    }
}
