package com.gencode.app.server.terminal

import com.gencode.app.core.api.CreateTerminalRequest
import com.gencode.app.core.api.TerminalInfo

/** Kullanıcıya Türkçe mesajla dönen terminal hatası. */
class TerminalException(val code: String, override val message: String, val httpStatus: Int = 502) : RuntimeException(message)

/** Açık bir terminal akışından gelen çıktı. Geri çağrılar ağ iş parçacığından gelir. */
interface TerminalListener {
    fun onOutput(text: String)

    /** Kabuk çıktı ya da bağlantı koptu. */
    fun onClosed(reason: String)
}

/** Terminale giden yön (klavye girdisi). */
interface TerminalStream {
    fun send(text: String): Boolean
    fun close()
}

/**
 * Terminal oturumlarının arka ucu. Üretimde OpenCode'un PTY API'si ([OpenCodeTerminalBackend]): kabuk,
 * OpenCode'un çalıştığı proot Ubuntu içinde açılır. Testlerde sahtesi verilir.
 */
interface TerminalBackend {
    suspend fun list(): List<TerminalInfo>
    suspend fun create(request: CreateTerminalRequest): TerminalInfo
    suspend fun resize(id: String, rows: Int, cols: Int)
    suspend fun remove(id: String)

    /** Akışı açar; önce terminalin saklanan çıktısı (yeniden bağlanınca ekran geri gelsin), sonra canlı çıktı gelir. */
    suspend fun connect(id: String, listener: TerminalListener): TerminalStream
}
