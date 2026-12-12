package com.gencode.app.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Değişiklik aralığı: [TURN] son yönergenin turu, [SESSION] oturumun başından beri. */
@Serializable
enum class DiffScope {
    @SerialName("turn") TURN,
    @SerialName("session") SESSION,
}

/** Yapay zekânın değiştirdiği tek dosya. */
@Serializable
data class FileChange(
    /** Proje dizinine göre yol. */
    val path: String,
    /** `added`, `deleted` ya da `modified`. */
    val status: String = "modified",
    val additions: Int = 0,
    val deletions: Int = 0,
    /** Unified diff (`@@ -a,b +c,d @@`). */
    val patch: String = "",
    /** true: diff çok büyük olduğu için kısaltıldı. */
    val truncated: Boolean = false,
)

/** `GET /api/sessions/{id}/diff?scope=turn|session`. */
@Serializable
data class SessionDiffResponse(
    val sessionId: String,
    val scope: DiffScope,
    val files: List<FileChange>,
)
