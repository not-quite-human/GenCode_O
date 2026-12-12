package com.gencode.app.server.api

import kotlinx.serialization.Serializable

@Serializable
data class HealthResponse(val status: String, val version: String)

@Serializable
data class StatusResponse(
    val openCodeRunning: Boolean,
    /** OpenCode yapılandırmasından okunan aktif model ("sağlayıcı/model"); okunamadıysa null. */
    val activeModel: String?,
    val deviceName: String,
    val version: String,
    val uptimeSeconds: Long,
    /** Kumandadan "durdur" denildiyse true: OpenCode'un kapalı olması beklenir, uyarı gösterilmez. */
    val paused: Boolean = false,
)

/** /status için OpenCode'dan alınan anlık görüntü. */
data class OpenCodeSnapshot(val running: Boolean, val activeModel: String?)
