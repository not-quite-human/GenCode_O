package com.gencode.app.client.files.data

import android.content.Context

/**
 * Çöpteki bir öğenin özgün yolunu hatırlar (çöp yolu → özgün yol).
 *
 * Sunucu çöpe yalnızca `<zaman>_<ad>` adıyla koyar; öğenin hangi klasörden geldiği saklanmaz. Silme yanıtı
 * (`TrashResponse`) bu bilgiyi verir; kumanda onu burada tutar ki "Geri yükle" öğeyi yerine koyabilsin.
 * Başka bir kumandadan/curl ile silinmiş öğeler için kayıt yoktur: onlar çöpün kökündeki klasöre geri yüklenir.
 */
class TrashOrigins(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("gencode_trash_origins", Context.MODE_PRIVATE)

    fun put(trashPath: String, originalPath: String) {
        prefs.edit().putString(trashPath, originalPath).apply()
    }

    fun get(trashPath: String): String? = prefs.getString(trashPath, null)

    fun remove(trashPath: String) {
        prefs.edit().remove(trashPath).apply()
    }

    /** Çöp tamamen boşaltılınca tüm kayıtlar anlamsızdır. */
    fun clear() {
        prefs.edit().clear().apply()
    }

    /** Çöpte artık bulunmayan öğelerin kayıtlarını siler (başka yerden boşaltılmış/geri alınmış olabilir). */
    fun retainOnly(existingTrashPaths: Set<String>) {
        val stale = prefs.all.keys.filter { it !in existingTrashPaths }
        if (stale.isEmpty()) return
        prefs.edit().apply { stale.forEach { remove(it) } }.apply()
    }
}
