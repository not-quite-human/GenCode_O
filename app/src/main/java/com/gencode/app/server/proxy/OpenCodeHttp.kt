package com.gencode.app.server.proxy

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout

/** OpenCode ile konuşan Ktor istemcisini üretir (CIO motoru; testlerde MockEngine verilebilir). */
object OpenCodeHttp {
    private const val CONNECT_TIMEOUT_MS = 3_000L
    private const val REQUEST_TIMEOUT_MS = 30_000L

    fun client(): HttpClient = HttpClient(CIO) { configure() }

    fun client(engine: HttpClientEngine): HttpClient = HttpClient(engine) { configure() }

    private fun HttpClientConfig<*>.configure() {
        expectSuccess = false // durum kodlarını kendimiz yorumlarız
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            requestTimeoutMillis = REQUEST_TIMEOUT_MS
            socketTimeoutMillis = REQUEST_TIMEOUT_MS
        }
    }
}
