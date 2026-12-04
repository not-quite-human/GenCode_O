package com.gencode.app.server.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.gencode.app.GenCodeApplication
import com.gencode.app.MainActivity
import com.gencode.app.R
import com.gencode.app.server.api.ApiDeps
import com.gencode.app.server.api.GenCodeKtorServer
import com.gencode.app.server.api.OpenCodeInfo
import com.gencode.app.server.files.FileDeps
import com.gencode.app.server.files.FileService
import com.gencode.app.server.files.PathGuard
import com.gencode.app.server.files.StorageAccess
import com.gencode.app.server.pairing.DeviceName
import com.gencode.app.server.proxy.OpenCodeEndpoint
import com.gencode.app.server.proxy.OpenCodeProxy
import com.gencode.app.server.proxy.TermuxOpenCodeLauncher
import com.gencode.app.server.runtime.KtorState
import com.gencode.app.server.runtime.ServerRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * SUNUCU modunun kalbi: ön plan servisi + Ktor + OpenCode yönetimi.
 *
 * Servis türü `specialUse`: Android 14+ her ön plan servisinin tür bildirmesini ister;
 * `dataSync` Android 15'te 24 saatte 6 saatle sınırlıdır ve BOOT_COMPLETED'dan başlatılamaz,
 * 7/24 çalışacak bir sunucu için uygun değildir. `specialUse` ikisinden de muaftır.
 */
class GenCodeServerService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val app get() = application as GenCodeApplication

    private var bootJob: Job? = null
    private var server: GenCodeKtorServer? = null
    private var proxy: OpenCodeProxy? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var stopping = false
    @Volatile private var openCodeRunning: Boolean? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ServerRuntime.setServiceActive(true)
        createChannel()
        // Ktor durumu değişince bildirim metnini güncelle.
        scope.launch { ServerRuntime.ktor.collect { refreshNotification() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        // startForegroundService() çağrısından sonra kısa sürede startForeground() şart.
        if (!enterForeground()) {
            ServerRuntime.log("Ön plan servisi başlatılamadı (arka plan kısıtı olabilir).")
            stopSelf()
            return START_NOT_STICKY
        }
        if (bootJob == null && !stopping) {
            bootJob = scope.launch { runServer() }
        }
        // Sistem servisi öldürürse yeniden başlatır (intent null gelir; yine de başlatırız).
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        proxy?.close()
        proxy = null
        // Sistem servisi doğrudan öldürdüyse portu serbest bırak.
        server?.let { s -> CoroutineScope(Dispatchers.IO).launch { runCatching { s.stop() } } }
        server = null
        ServerRuntime.setKtor(KtorState.Stopped)
        ServerRuntime.setServiceActive(false)
        super.onDestroy()
    }

    // ---- Ana akış ----------------------------------------------------------------------------

    private suspend fun runServer() = coroutineScope {
        val repo = app.settingsRepository
        val bridge = app.termuxBridge
        val port = repo.serverPort.first()
        // Token canlı izlenir: panelden yenilenince eski token durdurmadan geçersiz olur.
        val tokenState = MutableStateFlow(repo.getOrCreateServerToken())
        launch { repo.serverToken.filterNotNull().collect { tokenState.value = it } }

        acquireWakeLock()
        ServerRuntime.log("Servis başladı.")

        // OpenCode proxy katmanı: tek HTTP istemcisi + tek SSE bağlantısı + otomatik yeniden başlatma.
        val openCodeProxy = OpenCodeProxy.create(
            endpoint = OpenCodeEndpoint(bridge.config.baseUrl, bridge.config.password),
            launcher = TermuxOpenCodeLauncher(bridge),
            log = ServerRuntime::log,
        )
        proxy = openCodeProxy

        // OpenCode'u arka planda başlat (60 sn'ye kadar sürebilir); Ktor'u bekletmesin.
        launch {
            ServerRuntime.log("OpenCode başlatılıyor…")
            val r = bridge.startOpenCode()
            ServerRuntime.log(
                when {
                    r.ok && r.alreadyInState -> "OpenCode zaten çalışıyor."
                    r.ok -> "OpenCode başlatıldı."
                    else -> "OpenCode başlatılamadı: ${r.reason} ${r.detail.orEmpty()}".trim()
                },
            )
            // Başlatma sonucu ne olursa olsun olay akışını dinlemeye başla; kopukluk olursa hub kendisi yeniden dener.
            openCodeProxy.start()
        }

        // Ktor
        ServerRuntime.setKtor(KtorState.Starting)
        val info = OpenCodeInfo(bridge)
        // Dosya API'si: kökler ayarlardan canlı okunur (düzenleyince yeniden başlatma gerekmez).
        val rootsState = MutableStateFlow(repo.fileRoots.first())
        launch { repo.fileRoots.collect { rootsState.value = it } }
        val fileDeps = FileDeps(
            service = FileService(PathGuard(roots = { rootsState.value })),
            storageAccessGranted = { StorageAccess.isGranted(applicationContext) },
        )
        val deps = ApiDeps(
            token = tokenState.value,
            tokenProvider = { tokenState.value },
            version = appVersionName(),
            deviceName = deviceName(),
            startedAtMillis = System.currentTimeMillis(),
            snapshot = info::snapshot,
            log = ServerRuntime::log,
            proxy = openCodeProxy.deps,
            files = fileDeps,
        )
        val ktor = GenCodeKtorServer(deps, port)
        server = ktor
        try {
            ktor.start()
            ServerRuntime.setKtor(KtorState.Running(port))
            ServerRuntime.log("Ktor 0.0.0.0:$port üzerinde dinliyor.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            server = null
            val msg = e.message ?: e.javaClass.simpleName
            ServerRuntime.setKtor(KtorState.Failed(msg))
            ServerRuntime.log("Ktor başlatılamadı: $msg")
        }

        // OpenCode durumunu izle, WakeLock zaman aşımını yenile.
        while (true) {
            val now = bridge.isOpenCodeRunning()
            if (now != openCodeRunning) {
                if (openCodeRunning != null) {
                    ServerRuntime.log(if (now) "OpenCode tekrar yanıt veriyor." else "OpenCode yanıt vermiyor.")
                }
                openCodeRunning = now
                refreshNotification()
            }
            wakeLock?.acquire(WAKELOCK_TIMEOUT_MS)
            delay(MONITOR_INTERVAL_MS)
        }
    }

    private fun shutdown() {
        if (stopping) return
        stopping = true
        bootJob?.cancel()
        ServerRuntime.log("Sunucu durduruluyor…")
        scope.launch {
            runCatching { server?.stop() }
            server = null
            proxy?.close()
            proxy = null
            ServerRuntime.setKtor(KtorState.Stopped)
            val r = app.termuxBridge.stopOpenCode()
            ServerRuntime.log(if (r.ok) "OpenCode durduruldu." else "OpenCode durdurulamadı: ${r.detail.orEmpty()}")
            releaseWakeLock()
            withContext(Dispatchers.Main) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    // ---- WakeLock ----------------------------------------------------------------------------

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GenCode::ServerWakeLock")
            .apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_TIMEOUT_MS) // izleme döngüsü her 10 sn'de yeniler; süreç ölürse kendiliğinden düşer
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    // ---- Bildirim ----------------------------------------------------------------------------

    private fun enterForeground(): Boolean = try {
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
        true
    } catch (e: Exception) { // ForegroundServiceStartNotAllowedException, SecurityException, ...
        ServerRuntime.log("startForeground hatası: ${e.message}")
        false
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.server_notification_channel),
            NotificationManager.IMPORTANCE_LOW, // sessiz, kalıcı
        ).apply { description = getString(R.string.server_notification_channel_desc) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun refreshNotification() {
        if (stopping) return
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val ktorText = when (val k = ServerRuntime.ktor.value) {
            is KtorState.Running -> getString(R.string.state_running_port, k.port)
            KtorState.Starting -> getString(R.string.state_starting)
            is KtorState.Failed -> getString(R.string.state_error)
            KtorState.Stopped -> getString(R.string.state_stopped)
        }
        val ocText = when (openCodeRunning) {
            true -> getString(R.string.state_running)
            false -> getString(R.string.state_stopped)
            null -> getString(R.string.state_starting)
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, GenCodeServerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_server)
            .setContentTitle(getString(R.string.server_notification_title))
            .setContentText(getString(R.string.server_notification_text, ktorText, ocText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, getString(R.string.action_stop), stop)
            .build()
    }

    // ---- Yardımcılar -------------------------------------------------------------------------

    private fun deviceName(): String = DeviceName.get(this)

    private fun appVersionName(): String = try {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
        info.versionName ?: "unknown"
    } catch (_: PackageManager.NameNotFoundException) {
        "unknown"
    }

    companion object {
        const val ACTION_START = "com.gencode.app.action.SERVER_START"
        const val ACTION_STOP = "com.gencode.app.action.SERVER_STOP"

        private const val CHANNEL_ID = "gencode_server"
        private const val NOTIFICATION_ID = 1001
        private const val MONITOR_INTERVAL_MS = 10_000L
        private const val WAKELOCK_TIMEOUT_MS = 10 * 60 * 1000L

        /** Servisi ön planda başlatır (uygulama ön plandayken ya da BOOT_COMPLETED içinde çağrılmalı). */
        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, GenCodeServerService::class.java).setAction(ACTION_START),
            )
        }

        /** Servisi durdurur (Ktor + OpenCode kapanır). */
        fun stop(context: Context) {
            context.startService(Intent(context, GenCodeServerService::class.java).setAction(ACTION_STOP))
        }
    }
}
