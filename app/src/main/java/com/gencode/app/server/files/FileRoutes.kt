package com.gencode.app.server.files

import com.gencode.app.core.api.ApiError
import com.gencode.app.core.api.FileOpResponse
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.MkdirRequest
import com.gencode.app.core.api.MoveCopyRequest
import com.gencode.app.core.api.RenameRequest
import com.gencode.app.core.api.UploadResponse
import com.gencode.app.core.api.UploadedFile
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.http.content.LocalFileContent
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveMultipart
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.util.cio.writeChannel
import io.ktor.utils.io.copyAndClose
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException

/** Dosya API'sinin dış bağımlılıkları. */
class FileDeps(
    val service: FileService,
    /** Tam depolama erişimi verildi mi? Verilmediyse tüm uçlar anlaşılır 403 döner. */
    val storageAccessGranted: () -> Boolean = { true },
)

/**
 * Dosya uçları (yalnızca korumalı blok içinden çağrılır).
 *
 *   GET    /api/files?path=            klasör içeriği (path boşsa izinli kökler)
 *   GET    /api/files/download?path=   dosya indir
 *   POST   /api/files/upload?dir=      multipart yükleme (akış; overwrite=true isteğe bağlı)
 *   POST   /api/files/move             {from, to, overwrite?}
 *   POST   /api/files/copy             {from, to, overwrite?}
 *   POST   /api/files/rename           {path, newName}
 *   POST   /api/files/mkdir            {path}
 *   GET    /api/files/search?path=&q= path altındaki TÜM alt klasörlerde ada göre arar (path boşsa tüm kökler)
 *   DELETE /api/files?path=            çöpe taşır (.gencode_trash)
 *   DELETE /api/files/trash?path=      çöpteki TEK öğeyi kalıcı siler
 *   POST   /api/files/trash/empty      çöpü kalıcı boşaltır
 *
 * Multipart akış yaklaşımı ktor-samples/youkube Upload.kt'den uyarlanmıştır (part.provider() → dosya kanalı).
 */
fun Route.fileRoutes(deps: FileDeps) {
    val service = deps.service

    route("/api/files") {

        get {
            call.guardedFiles(deps) {
                val result = withContext(Dispatchers.IO) { service.list(call.request.queryParameters["path"]) }
                call.respond(result)
            }
        }

        get("/search") {
            call.guardedFiles(deps) {
                val q = call.request.queryParameters
                val result = withContext(Dispatchers.IO) { service.search(q["path"], q["q"]) }
                call.respond(result)
            }
        }

        get("/download") {
            call.guardedFiles(deps) {
                val file = withContext(Dispatchers.IO) { service.fileForDownload(call.request.queryParameters["path"]) }
                val ascii = file.name.map { if (it.code in 0x20..0x7E && it != '"' && it != '\\' && it != '%') it else '_' }.joinToString("")
                val utf8 = URLEncoder.encode(file.name, "UTF-8").replace("+", "%20")
                call.response.header(
                    HttpHeaders.ContentDisposition,
                    "attachment; filename=\"$ascii\"; filename*=UTF-8''$utf8",
                )
                call.respond(LocalFileContent(file)) // diskten akıtır; belleğe yüklemez
            }
        }

        post("/upload") {
            call.guardedFiles(deps) {
                if (!call.request.contentType().match(ContentType.MultiPart.FormData)) {
                    throw FileApiException.badRequest("Yükleme multipart/form-data olmalı (curl: -F \"file=@dosya\").")
                }
                val dir = call.request.queryParameters["dir"]
                val overwrite = call.request.queryParameters["overwrite"] == "true"
                val saved = mutableListOf<UploadedFile>()
                var current: UploadTarget? = null
                try {
                    call.receiveMultipart().forEachPart { part ->
                        try {
                            if (part is PartData.FileItem) {
                                val t = withContext(Dispatchers.IO) { service.beginUpload(dir, part.originalFileName, overwrite) }
                                current = t
                                // Gövde diske parça parça akar; büyük dosyalar belleğe alınmaz.
                                part.provider().copyAndClose(t.temp.writeChannel())
                                val size = withContext(Dispatchers.IO) { service.commitUpload(t) }
                                current = null
                                saved += UploadedFile(t.target.name, t.target.path, size)
                            }
                        } finally {
                            part.dispose()
                        }
                    }
                } catch (e: Throwable) {
                    // Hata ya da bağlantı kopması: yarım kalan geçici dosya kalmasın.
                    current?.let { service.abortUpload(it) }
                    if (e is java.io.IOException && e.message?.contains("No space left", ignoreCase = true) == true) {
                        throw FileApiException.noSpace()
                    }
                    throw e
                }
                if (saved.isEmpty()) throw FileApiException.badRequest("Yüklenecek dosya bulunamadı. Form alanı bir dosya (file) içermeli.")
                call.respond(HttpStatusCode.Created, UploadResponse(saved))
            }
        }

        post("/move") {
            call.guardedFiles(deps) {
                val r = call.readJson(MoveCopyRequest.serializer())
                val to = withContext(Dispatchers.IO) { service.move(r.from, r.to, r.overwrite) }
                call.respond(FileOpResponse(to.path))
            }
        }

        post("/copy") {
            call.guardedFiles(deps) {
                val r = call.readJson(MoveCopyRequest.serializer())
                val to = withContext(Dispatchers.IO) { service.copy(r.from, r.to, r.overwrite) }
                call.respond(HttpStatusCode.Created, FileOpResponse(to.path))
            }
        }

        post("/rename") {
            call.guardedFiles(deps) {
                val r = call.readJson(RenameRequest.serializer())
                val to = withContext(Dispatchers.IO) { service.rename(r.path, r.newName) }
                call.respond(FileOpResponse(to.path))
            }
        }

        post("/mkdir") {
            call.guardedFiles(deps) {
                val r = call.readJson(MkdirRequest.serializer())
                val dir = withContext(Dispatchers.IO) { service.mkdir(r.path) }
                call.respond(HttpStatusCode.Created, FileOpResponse(dir.path))
            }
        }

        delete {
            call.guardedFiles(deps) {
                call.respond(withContext(Dispatchers.IO) { service.trash(call.request.queryParameters["path"]) })
            }
        }

        delete("/trash") {
            call.guardedFiles(deps) {
                call.respond(withContext(Dispatchers.IO) { service.deleteFromTrash(call.request.queryParameters["path"]) })
            }
        }

        post("/trash/empty") {
            call.guardedFiles(deps) {
                call.respond(withContext(Dispatchers.IO) { service.emptyTrash() })
            }
        }
    }
}

private suspend fun <T> ApplicationCall.readJson(serializer: KSerializer<T>): T {
    val text = receiveText()
    if (text.isBlank()) throw FileApiException.badRequest("İstek gövdesi (JSON) gerekli.")
    return try {
        GenCodeJson.instance.decodeFromString(serializer, text)
    } catch (e: SerializationException) {
        throw FileApiException.badRequest("Geçersiz JSON gövdesi: ${e.message?.lineSequence()?.firstOrNull().orEmpty()}")
    } catch (e: IllegalArgumentException) {
        throw FileApiException.badRequest("Geçersiz JSON gövdesi: ${e.message?.lineSequence()?.firstOrNull().orEmpty()}")
    }
}

/** İzin kontrolü + [FileApiException] → Türkçe JSON hata yanıtı. */
private suspend fun ApplicationCall.guardedFiles(deps: FileDeps, block: suspend () -> Unit) {
    try {
        if (!deps.storageAccessGranted()) throw FileApiException.noStoragePermission()
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: FileApiException) {
        respond(e.status, ApiError(e.code, e.message))
    } catch (e: BadRequestException) {
        respond(HttpStatusCode.BadRequest, ApiError("bad_request", "İstek okunamadı: ${e.message ?: "geçersiz gövde"}"))
    } catch (e: java.io.IOException) {
        respond(HttpStatusCode.InternalServerError, ApiError("io_error", "Dosya işlemi başarısız oldu: ${e.message ?: e.javaClass.simpleName}"))
    }
}
