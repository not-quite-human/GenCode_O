package com.gencode.app.core.settings

import java.security.SecureRandom
import java.util.Base64

/** Sunucu erişim belirteci üretici: 32 rastgele bayt → URL-güvenli Base64 (43 karakter, dolgusuz). */
object TokenGenerator {
    const val TOKEN_BYTES = 32

    private val random = SecureRandom()

    fun generate(): String {
        val bytes = ByteArray(TOKEN_BYTES).also(random::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
