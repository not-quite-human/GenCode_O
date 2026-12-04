package com.gencode.app.core.api

/** GenCode API yolları. Kumanda da bu sabitleri kullanır; yol değişirse tek yerden değişir. */
object ApiPaths {
    const val SESSIONS = "/api/sessions"
    const val EVENTS = "/api/events"

    const val FILES = "/api/files"
    const val FILES_DOWNLOAD = "$FILES/download"
    const val FILES_UPLOAD = "$FILES/upload"
    const val FILES_MOVE = "$FILES/move"
    const val FILES_COPY = "$FILES/copy"
    const val FILES_RENAME = "$FILES/rename"
    const val FILES_MKDIR = "$FILES/mkdir"
    const val FILES_TRASH_ITEM = "$FILES/trash"
    const val FILES_TRASH_EMPTY = "$FILES/trash/empty"

    fun prompt(sessionId: String) = "$SESSIONS/$sessionId/prompt"
    fun abort(sessionId: String) = "$SESSIONS/$sessionId/abort"
    fun permission(permissionId: String) = "/api/permissions/$permissionId"
}
