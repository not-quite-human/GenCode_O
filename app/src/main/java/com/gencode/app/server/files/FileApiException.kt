package com.gencode.app.server.files

import io.ktor.http.HttpStatusCode

/**
 * Dosya işlemlerinde fırlatılan, doğrudan HTTP yanıtına çevrilen hata.
 * [message] kullanıcıya gösterilecek Türkçe metindir; [code] makine okunur koddur.
 */
class FileApiException(
    val status: HttpStatusCode,
    val code: String,
    override val message: String,
) : RuntimeException(message) {
    companion object {
        fun badRequest(msg: String) = FileApiException(HttpStatusCode.BadRequest, "bad_request", msg)
        fun forbidden(msg: String) = FileApiException(HttpStatusCode.Forbidden, "forbidden", msg)
        fun notFound(msg: String) = FileApiException(HttpStatusCode.NotFound, "not_found", msg)
        fun conflict(msg: String) = FileApiException(HttpStatusCode.Conflict, "conflict", msg)
        fun noStoragePermission() = FileApiException(
            HttpStatusCode.Forbidden, "storage_permission_missing",
            "Tam depolama erişimi izni verilmemiş. Sunucudaki GenCode uygulamasını açıp " +
                "Sunucu ekranından \"Tüm dosyalara erişim\" iznini ver.",
        )
        fun noSpace() = FileApiException(
            HttpStatusCode.InsufficientStorage, "insufficient_storage",
            "Sunucunun depolama alanı yetersiz; işlem tamamlanamadı.",
        )
        fun io(msg: String) = FileApiException(HttpStatusCode.InternalServerError, "io_error", msg)
    }
}
