package com.gencode.app.core.settings

/** Ayarlar → Görünüm → Tema. Varsayılan [DARK] (AMOLED). */
enum class ThemeMode(val key: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    ;

    /** Bu seçim ve sistemin koyu tema durumuna göre uygulama koyu mu çizilsin. */
    fun isDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        val DEFAULT = DARK

        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}
