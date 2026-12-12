package com.gencode.app.core.api

import kotlinx.serialization.Serializable

/** Sunucudaki bir terminal oturumu (OpenCode PTY'si). */
@Serializable
data class TerminalInfo(
    val id: String,
    val title: String = "",
    val cwd: String = "",
    /** "running" ya da "exited". */
    val status: String = "running",
    val exitCode: Int? = null,
) {
    val running: Boolean get() = status == "running"
}

@Serializable
data class TerminalListResponse(val terminals: List<TerminalInfo>)

/** Yeni terminal. [cwd] null ise OpenCode'un varsayılan klasörü. */
@Serializable
data class CreateTerminalRequest(val cwd: String? = null, val rows: Int = 24, val cols: Int = 80)

@Serializable
data class TerminalSizeRequest(val rows: Int, val cols: Int)
