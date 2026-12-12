package com.gencode.app.core.api

import kotlinx.serialization.Serializable

/**
 * Uzaktan aç/kapa durumu. `stopped`: OpenCode ve arka plan izleme durdurulmuş, yalnızca API (Ktor) açık;
 * kumanda `POST /api/power/start` ile geri açabilir. Tailscale'e dokunulmaz.
 */
@Serializable
data class PowerResponse(
    /** "running" ya da "stopped". */
    val state: String,
    val openCodeRunning: Boolean,
) {
    companion object {
        const val RUNNING = "running"
        const val STOPPED = "stopped"
    }
}
