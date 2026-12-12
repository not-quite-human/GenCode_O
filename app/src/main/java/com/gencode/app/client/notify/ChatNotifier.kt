package com.gencode.app.client.notify

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.gencode.app.MainActivity
import com.gencode.app.R
import com.gencode.app.client.chat.data.ChatAlert

/**
 * KUMANDA modu: yapay zekâ uzun bir işi bitirince ya da soru sorunca / izin isteyince telefona bildirim.
 *
 * Yalnızca uygulama ön planda DEĞİLKEN bildirir (ekrandaysa kullanıcı zaten görüyor). Bildirime dokununca uygulama
 * açılır ve ilgili oturuma geçilir ([EXTRA_SESSION_ID]). Bildirimler Android ayarlarından kanal bazında kapatılabilir.
 *
 * SINIRLAMA: Bildirim, sohbet bağlantısı açıkken gelir; Android uygulamayı arka planda tamamen kapatırsa
 * (ör. pil tasarrufu) bağlantı da kapanır ve bildirim gelmez.
 */
class ChatNotifier(context: Context) {

    private val app = context.applicationContext

    init {
        val channel = NotificationChannel(
            CHANNEL_ID,
            app.getString(R.string.chat_notify_channel),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply { description = app.getString(R.string.chat_notify_channel_desc) }
        app.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    /** [sessionTitle] oturumun adı (yoksa genel metin kullanılır). */
    fun notify(alert: ChatAlert, sessionTitle: String?) {
        if (isAppInForeground()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val session = sessionTitle?.takeIf { it.isNotBlank() } ?: app.getString(R.string.chat_untitled_session)
        val (title, text) = when (alert) {
            is ChatAlert.TaskFinished ->
                if (alert.failed) {
                    app.getString(R.string.chat_notify_failed, session) to (alert.message ?: app.getString(R.string.chat_notify_failed_body))
                } else {
                    app.getString(R.string.chat_notify_done, session) to
                        app.getString(R.string.chat_notify_done_body, formatDuration(alert.durationMillis))
                }
            is ChatAlert.Question ->
                app.getString(R.string.chat_notify_question, session) to alert.text.ifBlank { app.getString(R.string.chat_form_title) }
            is ChatAlert.Permission ->
                app.getString(R.string.chat_notify_permission, session) to
                    listOfNotNull(alert.action, alert.resource).joinToString(": ")
        }

        val open = Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_SESSION_ID, alert.sessionId)
        val pending = PendingIntent.getActivity(
            app, alert.sessionId.hashCode(), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_server)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (alert is ChatAlert.TaskFinished) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        try {
            // Aynı oturumun yeni bildirimi eskisinin yerine geçer.
            NotificationManagerCompat.from(app).notify(TAG, alert.sessionId.hashCode(), notification)
        } catch (_: SecurityException) {
            // İzin bu arada geri alınmış olabilir.
        }
    }

    /** Kullanıcı oturumu açtı: o oturumun bildirimini kaldır. */
    fun cancel(sessionId: String) {
        NotificationManagerCompat.from(app).cancel(TAG, sessionId.hashCode())
    }

    private fun isAppInForeground(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000).coerceAtLeast(1)
        val min = totalSec / 60
        val sec = totalSec % 60
        return if (min > 0) app.getString(R.string.chat_notify_duration_min, min, sec)
        else app.getString(R.string.chat_notify_duration_sec, sec)
    }

    companion object {
        const val CHANNEL_ID = "gencode_chat"
        const val EXTRA_SESSION_ID = "com.gencode.app.extra.SESSION_ID"
        private const val TAG = "chat"
    }
}
