package com.gencode.app.core.model

/** Cihazın GenCode içindeki rolü. DataStore'a [key] ile yazılır. */
enum class AppMode(val key: String) {
    /** Tablet: OpenCode'u yönetir, Ktor API sunar. */
    SERVER("server"),

    /** Telefon: sunucuya Tailscale IP'si üzerinden bağlanır. */
    CLIENT("client"),
    ;

    companion object {
        /** Bilinmeyen / boş anahtar için null döner (= henüz seçim yapılmamış). */
        fun fromKey(key: String?): AppMode? = entries.firstOrNull { it.key == key }
    }
}
