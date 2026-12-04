package com.gencode.app.server.proxy

import java.util.Base64

/**
 * OpenCode sunucusunun adresi ve parolası. OpenCode HTTP Basic auth kullanır; kullanıcı adı sabit `opencode`
 * (kaynak: opencode `packages/server/src/auth.ts`, parola `OPENCODE_PASSWORD` ortam değişkeninden gelir).
 */
class OpenCodeEndpoint(baseUrl: String, private val password: String?) {
    val baseUrl: String = baseUrl.trimEnd('/')

    fun url(path: String): String = baseUrl + path

    /** Parola yoksa null (OpenCode parolasız çalışıyorsa başlık gönderilmez). */
    fun authorization(): String? = password?.takeIf { it.isNotEmpty() }?.let {
        "Basic " + Base64.getEncoder().encodeToString("$USERNAME:$it".toByteArray(Charsets.UTF_8))
    }

    /** Güvenlik: parola log'a ya da hata ayıklama çıktısına sızmasın. */
    override fun toString(): String = "OpenCodeEndpoint($baseUrl)"

    private companion object {
        const val USERNAME = "opencode"
    }
}
