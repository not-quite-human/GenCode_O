package com.gencode.app.server.pairing

import android.content.Context
import android.os.Build
import android.provider.Settings

/** Kullanıcının cihaza verdiği ad (Ayarlar → Cihaz adı); yoksa "Üretici Model". */
object DeviceName {
    fun get(context: Context): String =
        Settings.Global.getString(context.contentResolver, "device_name")?.takeIf { it.isNotBlank() }
            ?: "${Build.MANUFACTURER} ${Build.MODEL}"
}
