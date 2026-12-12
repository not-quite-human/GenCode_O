package com.gencode.app.client.files.data

import com.gencode.app.client.chat.data.ApiException
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.core.api.ApiPaths
import com.gencode.app.core.api.EmptyTrashResponse
import com.gencode.app.core.api.FileListResponse
import com.gencode.app.core.api.FileOpResponse
import com.gencode.app.core.api.FileSearchResponse
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.MkdirRequest
import com.gencode.app.core.api.MoveCopyRequest
import com.gencode.app.core.api.RenameRequest
import com.gencode.app.core.api.TrashResponse
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Dosya içeriğinin ilk [bytes.size] baytı. [totalSize] bilinmiyorsa -1. */
class FileHead(val bytes: ByteArray, val totalSize: Long, val truncated: Boolean)

/**
 * GenCode dosya API'sinin (`/api/files/...`) kumanda tarafı. Bearer token ile OkHttp kullanır.
 * Büyük aktarımlar (indirme/yükleme) buradan değil [TransferManager]'dan geçer; bu sınıf kısa istekler içindir.
 *
 * `to` alanları hedefin TAM yoludur (klasör değil); bkz. DOSYA_API_TESTLERI.md.
 */
class FilesApi(baseClient: OkHttpClient = OkHttpClient()) {

    private val client = baseClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

    private val json = GenCodeJson.instance
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    /** [path] boşsa izinli kökler. */
    suspend fun list(ep: ChatEndpoint, path: String): FileListResponse {
        val url = if (path.isEmpty()) ep.url(ApiPaths.FILES) else ep.url(ApiPaths.FILES, "path" to path)
        return execute(ep.request(url).get().build(), FileListResponse.serializer())
    }

    /** [path] altındaki tüm alt klasörlerde ada göre arar; [path] boşsa tüm izinli köklerde. */
    suspend fun search(ep: ChatEndpoint, path: String, query: String): FileSearchResponse {
        val url = if (path.isEmpty()) ep.url(ApiPaths.FILES_SEARCH, "q" to query)
        else ep.url(ApiPaths.FILES_SEARCH, "path" to path, "q" to query)
        return execute(ep.request(url).get().build(), FileSearchResponse.serializer())
    }

    suspend fun mkdir(ep: ChatEndpoint, path: String): FileOpResponse =
        post(ep, ApiPaths.FILES_MKDIR, MkdirRequest.serializer(), MkdirRequest(path), FileOpResponse.serializer())

    suspend fun move(ep: ChatEndpoint, from: String, to: String, overwrite: Boolean = false): FileOpResponse =
        post(ep, ApiPaths.FILES_MOVE, MoveCopyRequest.serializer(), MoveCopyRequest(from, to, overwrite), FileOpResponse.serializer())

    suspend fun copy(ep: ChatEndpoint, from: String, to: String, overwrite: Boolean = false): FileOpResponse =
        post(ep, ApiPaths.FILES_COPY, MoveCopyRequest.serializer(), MoveCopyRequest(from, to, overwrite), FileOpResponse.serializer())

    suspend fun rename(ep: ChatEndpoint, path: String, newName: String): FileOpResponse =
        post(ep, ApiPaths.FILES_RENAME, RenameRequest.serializer(), RenameRequest(path, newName), FileOpResponse.serializer())

    /** Silme isteği: sunucu öğeyi çöpe taşır. */
    suspend fun trash(ep: ChatEndpoint, path: String): TrashResponse =
        execute(ep.request(ep.url(ApiPaths.FILES, "path" to path)).delete().build(), TrashResponse.serializer())

    /** Çöpteki TEK öğeyi kalıcı siler. */
    suspend fun deleteFromTrash(ep: ChatEndpoint, trashPath: String): EmptyTrashResponse =
        execute(ep.request(ep.url(ApiPaths.FILES_TRASH_ITEM, "path" to trashPath)).delete().build(), EmptyTrashResponse.serializer())

    /** Tüm köklerdeki çöpü kalıcı boşaltır. */
    suspend fun emptyTrash(ep: ChatEndpoint): EmptyTrashResponse =
        execute(
            ep.request(ep.url(ApiPaths.FILES_TRASH_EMPTY)).post("{}".toRequestBody(jsonType)).build(),
            EmptyTrashResponse.serializer(),
        )

    /**
     * Dosyanın ilk [maxBytes] baytını okur (önizleme/küçük resim). Sunucuda aralık (Range) desteği yok; bu yüzden
     * sınıra gelince akış kapatılır, geri kalanı indirilmez.
     *
     * [allowTruncate] false iken dosya sınırdan büyükse HİÇ bayt okunmaz; `truncated = true` ve boş dizi döner.
     */
    suspend fun readHead(ep: ChatEndpoint, path: String, maxBytes: Int, allowTruncate: Boolean): FileHead {
        val request = ep.request(ep.url(ApiPaths.FILES_DOWNLOAD, "path" to path)).get().build()
        return send(request) { response ->
            if (!response.isSuccessful) throw toApiException(json, response, response.body.string())
            val total = response.body.contentLength()
            if (!allowTruncate && total > maxBytes) return@send FileHead(ByteArray(0), total, true)
            val out = ByteArrayOutputStream(if (total in 1..maxBytes.toLong()) total.toInt() else 16 * 1024)
            response.body.byteStream().use { input ->
                val buf = ByteArray(16 * 1024)
                var read = 0
                while (read < maxBytes) {
                    val n = input.read(buf, 0, minOf(buf.size, maxBytes - read))
                    if (n < 0) break
                    out.write(buf, 0, n)
                    read += n
                }
                val truncated = read >= maxBytes && input.read() != -1
                if (truncated && !allowTruncate) return@send FileHead(ByteArray(0), total, true)
                FileHead(out.toByteArray(), total, truncated)
            }
        }
    }

    // ---- iç ------------------------------------------------------------------------------------

    private suspend fun <B, T> post(ep: ChatEndpoint, path: String, req: KSerializer<B>, body: B, res: KSerializer<T>): T =
        execute(ep.request(ep.url(path)).post(json.encodeToString(req, body).toRequestBody(jsonType)).build(), res)

    private suspend fun <T> execute(request: Request, res: KSerializer<T>): T = send(request) { response ->
        val text = response.body.string()
        if (!response.isSuccessful) throw toApiException(json, response, text)
        try {
            json.decodeFromString(res, text)
        } catch (e: SerializationException) {
            throw ApiException(response.code, "Sunucudan beklenmeyen bir yanıt geldi.", cause = e)
        }
    }

    private suspend fun <T> send(request: Request, block: (okhttp3.Response) -> T): T {
        try {
            return client.newCall(request).awaitUseResponse(block)
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            throw ApiException(null, NO_NETWORK_MESSAGE, cause = e)
        }
    }
}
