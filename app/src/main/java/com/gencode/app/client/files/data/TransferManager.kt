package com.gencode.app.client.files.data

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.gencode.app.client.chat.data.ApiException
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.core.api.ApiPaths
import com.gencode.app.core.api.GenCodeJson
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okio.BufferedSink

enum class TransferKind { DOWNLOAD, UPLOAD }

enum class TransferStatus { QUEUED, RUNNING, DONE, FAILED, CANCELLED, CONFLICT }

/** İndirme sırasına eklenecek tek dosya. [relDir]: Downloads/GenCode altındaki alt klasör ("" ise doğrudan altına). */
data class DownloadItem(val remotePath: String, val name: String, val size: Long, val relDir: String = "")

data class TransferTask(
    val id: Long,
    val kind: TransferKind,
    val name: String,
    /** İndirme: tablettaki dosya yolu. Yükleme: tablettaki hedef klasör. */
    val remotePath: String,
    /** İndirme: Downloads/GenCode altındaki alt klasör. */
    val relDir: String = "",
    /** Yükleme: telefondaki kaynak (content://). */
    val sourceUri: String? = null,
    /** İndirme: bitince oluşan dosyanın content:// adresi (Android 10+). */
    val resultUri: String? = null,
    val totalBytes: Long = -1,
    val doneBytes: Long = 0,
    val status: TransferStatus = TransferStatus.QUEUED,
    val error: String? = null,
    val overwrite: Boolean = false,
) {
    val isActive: Boolean get() = status == TransferStatus.QUEUED || status == TransferStatus.RUNNING

    /** 0..1; toplam bilinmiyorsa null (belirsiz ilerleme çubuğu). */
    val fraction: Float? get() = if (totalBytes > 0) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else null
}

sealed interface TransferEvent {
    /** [dir] klasörüne yükleme bitti: o klasör açıksa liste yenilenmeli. */
    data class UploadDone(val dir: String) : TransferEvent
}

/**
 * İndirme/yükleme yöneticisi. Uygulama ömürlüdür ([com.gencode.app.GenCodeApplication.transferManager]): sekme değiştirmek
 * ya da Ayarlar'a gitmek aktarımı kesmez.
 *
 *  - Aynı anda en fazla 2 aktarım çalışır, gerisi sırada bekler.
 *  - İndirme: dosya diske akar (belleğe yüklenmez). Android 10+ MediaStore ile Download/GenCode klasörüne yazılır
 *    (izin gerekmez); bitene kadar "bekliyor" işaretlidir, iptal/hata olursa yarım dosya silinir.
 *  - Yükleme: telefon dosya seçicisinin (SAF) adresi akışla okunup multipart olarak gönderilir; belleğe alınmaz.
 *    Aynı adlı dosya varsa sunucu 409 döner → [TransferStatus.CONFLICT]; kullanıcı "Üzerine yaz" derse [retry].
 *
 * SINIRLAMA: Aktarım ön plan servisi kullanmaz; uygulama uzun süre arka plana atılıp sistem süreci öldürürse
 * aktarım yarıda kalır (indirmede yarım dosya silinir, tekrar denenir).
 */
class TransferManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val endpoint: () -> ChatEndpoint?,
    baseClient: OkHttpClient = OkHttpClient(),
) {
    private val client = baseClient.newBuilder()
        .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(0, java.util.concurrent.TimeUnit.SECONDS) // büyük dosyalarda toplam süre sınırı yok
        .build()
    private val json = GenCodeJson.instance

    private val _tasks = MutableStateFlow<List<TransferTask>>(emptyList())
    val tasks: StateFlow<List<TransferTask>> = _tasks.asStateFlow()

    private val _events = MutableSharedFlow<TransferEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<TransferEvent> = _events.asSharedFlow()

    private val gate = Semaphore(2)
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val nextId = AtomicLong(1)

    // ---- Dışarıya açık işlemler ------------------------------------------------------------------

    fun enqueueDownloads(items: List<DownloadItem>) {
        val created = items.map {
            TransferTask(
                id = nextId.getAndIncrement(), kind = TransferKind.DOWNLOAD, name = it.name,
                remotePath = it.remotePath, relDir = it.relDir, totalBytes = it.size,
            )
        }
        _tasks.update { it + created }
        created.forEach { launchTask(it.id) }
    }

    /** [uris] SAF (belge seçici) adresleridir. [dir] tablettaki hedef klasör. */
    fun enqueueUploads(dir: String, uris: List<Uri>) {
        val resolver = context.contentResolver
        val created = uris.map { uri ->
            // Seçici bu adresi yalnızca etkinlik açıkken garanti eder; arka planda da okunabilsin diye kalıcı izin alınır.
            runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val (name, size) = queryNameAndSize(uri)
            TransferTask(
                id = nextId.getAndIncrement(), kind = TransferKind.UPLOAD, name = name,
                remotePath = dir, sourceUri = uri.toString(), totalBytes = size,
            )
        }
        _tasks.update { it + created }
        created.forEach { launchTask(it.id) }
    }

    fun cancel(id: Long) {
        jobs[id]?.cancel()
        // Sırada bekleyen iş henüz çalışmadığı için iptal bilgisini burada yazarız.
        update(id) { if (it.isActive) it.copy(status = TransferStatus.CANCELLED, error = null) else it }
    }

    /** Başarısız/iptal/çakışmış aktarımı yeniden başlatır. [overwrite] yüklemede aynı adlı dosyanın üzerine yazar. */
    fun retry(id: Long, overwrite: Boolean = false) {
        val t = _tasks.value.firstOrNull { it.id == id } ?: return
        if (t.isActive) return
        update(id) { it.copy(status = TransferStatus.QUEUED, error = null, doneBytes = 0, overwrite = overwrite || it.overwrite) }
        launchTask(id)
    }

    /** Sürmeyen (bitmiş/başarısız/iptal) tüm kayıtları listeden kaldırır. */
    fun clearFinished() {
        _tasks.update { list -> list.filter { it.isActive } }
    }

    // ---- Çalıştırma ------------------------------------------------------------------------------

    private fun launchTask(id: Long) {
        val job = scope.launch { gate.withPermit { runTask(id) } }
        jobs[id] = job
        job.invokeOnCompletion { jobs.remove(id, job) }
    }

    private suspend fun runTask(id: Long) {
        val t = _tasks.value.firstOrNull { it.id == id } ?: return
        if (t.status != TransferStatus.QUEUED) return // sırada beklerken iptal edilmiş
        val ep = endpoint()
        if (ep == null) {
            update(id) { it.copy(status = TransferStatus.FAILED, error = "Sunucuya bağlı değil.") }
            return
        }
        update(id) { it.copy(status = TransferStatus.RUNNING, error = null, doneBytes = 0) }
        try {
            when (t.kind) {
                TransferKind.DOWNLOAD -> download(t, ep)
                TransferKind.UPLOAD -> upload(t, ep)
            }
            update(id) { it.copy(status = TransferStatus.DONE, doneBytes = maxOf(it.doneBytes, it.totalBytes.coerceAtLeast(0))) }
            if (t.kind == TransferKind.UPLOAD) {
                t.sourceUri?.let { runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(it), Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
                _events.tryEmit(TransferEvent.UploadDone(t.remotePath))
            }
        } catch (e: CancellationException) {
            update(id) { if (it.status == TransferStatus.RUNNING) it.copy(status = TransferStatus.CANCELLED) else it }
            throw e
        } catch (e: ApiException) {
            val status = if (e.code == 409 && t.kind == TransferKind.UPLOAD) TransferStatus.CONFLICT else TransferStatus.FAILED
            update(id) { it.copy(status = status, error = e.userMessage) }
        } catch (e: IOException) {
            update(id) { it.copy(status = TransferStatus.FAILED, error = e.message ?: e.javaClass.simpleName) }
        } catch (e: SecurityException) {
            update(id) { it.copy(status = TransferStatus.FAILED, error = e.message ?: "İzin yok.") }
        }
    }

    private suspend fun download(t: TransferTask, ep: ChatEndpoint) {
        val request = ep.request(ep.url(ApiPaths.FILES_DOWNLOAD, "path" to t.remotePath)).get().build()
        val resultUri: Uri? = client.newCall(request).awaitUseResponse { response ->
            if (!response.isSuccessful) throw toApiException(json, response, response.body.string())
            update(t.id) { it.copy(totalBytes = response.body.contentLength()) }
            val sink = DownloadSink.create(context, t.name, t.relDir)
            try {
                response.body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastEmit = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        sink.stream.write(buf, 0, n)
                        done += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastEmit >= PROGRESS_INTERVAL_MS) {
                            lastEmit = now
                            update(t.id) { it.copy(doneBytes = done) }
                        }
                    }
                    update(t.id) { it.copy(doneBytes = done) }
                }
                sink.finish()
            } catch (e: Throwable) {
                sink.abort() // iptal/hata: yarım dosya kalmasın
                throw e
            }
        }
        update(t.id) { it.copy(resultUri = resultUri?.toString()) }
    }

    private suspend fun upload(t: TransferTask, ep: ChatEndpoint) {
        val uri = Uri.parse(t.sourceUri ?: throw IOException("Kaynak dosya bilinmiyor."))
        val resolver = context.contentResolver
        val mime = (resolver.getType(uri) ?: "application/octet-stream").toMediaTypeOrNull()
        val size = t.totalBytes
        val body = object : RequestBody() {
            override fun contentType() = mime
            override fun contentLength(): Long = size
            override fun writeTo(sink: BufferedSink) {
                val input = resolver.openInputStream(uri) ?: throw IOException("Dosya açılamadı: ${t.name}")
                input.use {
                    val buf = ByteArray(64 * 1024)
                    var done = 0L // OkHttp bağlantı hatasında gövdeyi yeniden yazabilir: sayaç her seferinde sıfırlanır
                    var lastEmit = 0L
                    while (true) {
                        val n = it.read(buf)
                        if (n < 0) break
                        sink.write(buf, 0, n)
                        done += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastEmit >= PROGRESS_INTERVAL_MS) {
                            lastEmit = now
                            update(t.id) { task -> task.copy(doneBytes = done) }
                        }
                    }
                    update(t.id) { task -> task.copy(doneBytes = done) }
                }
            }
        }
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", t.name, body)
            .build()
        val url = if (t.overwrite) ep.url(ApiPaths.FILES_UPLOAD, "dir" to t.remotePath, "overwrite" to "true")
        else ep.url(ApiPaths.FILES_UPLOAD, "dir" to t.remotePath)
        val request = ep.request(url).post(multipart).build()
        client.newCall(request).awaitUseResponse { response ->
            val text = response.body.string()
            if (!response.isSuccessful) throw toApiException(json, response, text)
        }
    }

    // ---- Yardımcılar -----------------------------------------------------------------------------

    private fun update(id: Long, f: (TransferTask) -> TransferTask) {
        _tasks.update { list -> list.map { if (it.id == id) f(it) else it } }
    }

    private fun queryNameAndSize(uri: Uri): Pair<String, Long> {
        var name: String? = null
        var size = -1L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        }
        val fallback = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "dosya"
        return (name?.takeIf { it.isNotBlank() } ?: fallback) to size
    }

    private companion object {
        const val PROGRESS_INTERVAL_MS = 120L
    }
}

/** Dosya adından MIME türü; bilinmiyorsa `application/octet-stream`. */
fun mimeOf(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
}

/**
 * İndirilen verinin yazıldığı yer: Download/GenCode[/alt klasör]. Android 10+ MediaStore (izin gerekmez, aynı ad varsa
 * sistem "ad (1)" üretir); Android 8-9'da doğrudan dosya (WRITE_EXTERNAL_STORAGE çalışma zamanı izni gerekir).
 */
internal class DownloadSink private constructor(
    val stream: OutputStream,
    private val onFinish: () -> Uri?,
    private val onAbort: () -> Unit,
) {
    /** Akışı kapatır ve dosyayı kullanıma açar. Android 10+ için content:// adresi, aksi halde null. */
    fun finish(): Uri? {
        stream.close()
        return onFinish()
    }

    fun abort() {
        runCatching { stream.close() }
        runCatching { onAbort() }
    }

    companion object {
        const val FOLDER = "GenCode"

        fun create(context: Context, name: String, relDir: String): DownloadSink =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) createMediaStore(context, name, relDir)
            else createLegacy(context, name, relDir)

        @RequiresApi(Build.VERSION_CODES.Q)
        private fun createMediaStore(context: Context, name: String, relDir: String): DownloadSink {
            val resolver = context.contentResolver
            val relative = buildString {
                append(Environment.DIRECTORY_DOWNLOADS).append('/').append(FOLDER)
                if (relDir.isNotEmpty()) append('/').append(relDir)
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(name))
                put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("İndirme dosyası oluşturulamadı.")
            val out = try {
                resolver.openOutputStream(uri)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw IOException("İndirme dosyası açılamadı: ${e.message}", e)
            }
            if (out == null) {
                resolver.delete(uri, null, null)
                throw IOException("İndirme dosyası açılamadı.")
            }
            return DownloadSink(
                stream = out,
                onFinish = {
                    resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    uri
                },
                onAbort = { resolver.delete(uri, null, null) },
            )
        }

        @Suppress("DEPRECATION")
        private fun createLegacy(context: Context, name: String, relDir: String): DownloadSink {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                throw IOException("Depolama izni verilmedi; indirme yapılamıyor.")
            }
            val base = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                if (relDir.isEmpty()) FOLDER else "$FOLDER/$relDir",
            )
            if (!base.isDirectory && !base.mkdirs()) throw IOException("Klasör oluşturulamadı: ${base.path}")
            val target = File(base, FileLogic.uniqueName(name, base.list()?.toSet().orEmpty()))
            val part = File(base, "${target.name}.part")
            val out = FileOutputStream(part)
            return DownloadSink(
                stream = out,
                onFinish = {
                    if (!part.renameTo(target)) throw IOException("Dosya adlandırılamadı: ${target.name}")
                    MediaScannerConnection.scanFile(context, arrayOf(target.path), null, null)
                    null
                },
                onAbort = { part.delete() },
            )
        }
    }
}
