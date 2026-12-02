package com.gencode.app.server.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.gencode.app.GenCodeApplication
import com.gencode.app.core.model.AppMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Cihaz açılınca, kullanıcı "açılışta başlat"ı açtıysa ve cihaz SUNUCU modundaysa servisi başlatır.
 * Android 15+ `dataSync` türünde servisin BOOT_COMPLETED'dan başlatılmasını yasakladığı için
 * servis `specialUse` türündedir.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext as GenCodeApplication
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                val enabled = app.settingsRepository.autoStartOnBoot.first()
                val isServer = app.settingsRepository.appMode.first() == AppMode.SERVER
                if (enabled && isServer) GenCodeServerService.start(app)
            } finally {
                pending.finish()
            }
        }
    }
}
