package com.gencode.app.server.files

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings

/**
 * Tam depolama erişimi (MANAGE_EXTERNAL_STORAGE) kontrolü ve ayar ekranına yönlendirme.
 * Kişisel kullanım içindir; Play Store bu izni kısıtlar.
 * Android 10 ve altında (API 26-29) klasik READ/WRITE_EXTERNAL_STORAGE izni kullanılır.
 */
object StorageAccess {

    fun isGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE).all {
                context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
            }
        }

    /**
     * İznin verileceği ayar ekranının intent'i. Önce uygulamaya özel "Tüm dosyalara erişim" sayfası,
     * açılamazsa genel liste, o da olmazsa uygulama bilgisi. Activity dışından çağrılırsa NEW_TASK eklenir.
     */
    fun settingsIntent(context: Context): Intent {
        val pkg = Uri.parse("package:${context.packageName}")
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg))
                add(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)) // API 26-29 için asıl yol da budur
        }
        val pm = context.packageManager
        val chosen = candidates.firstOrNull { it.resolveActivity(pm) != null } ?: candidates.last()
        return chosen.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
