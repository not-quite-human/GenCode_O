package com.gencode.app.client.files.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.LruCache
import com.gencode.app.client.chat.data.ApiException
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.core.api.FileEntry
import java.io.ByteArrayInputStream
import java.util.Collections
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Bayt dizisinden küçültülmüş (inSampleSize) ve EXIF yönü düzeltilmiş bitmap çözer. */
object ImageDecoding {
    /** Sonuçta en uzun kenar en az [maxDim] kalır (kaynak ondan küçükse olduğu gibi). */
    fun decodeSampled(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val longest = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longest / (sample * 2) >= maxDim) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val degrees = exifDegrees(bytes)
        if (degrees == 0) return bmp
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        return try {
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        } catch (_: OutOfMemoryError) {
            bmp
        }
    }

    private fun exifDegrees(bytes: ByteArray): Int = try {
        val orientation = ExifInterface(ByteArrayInputStream(bytes))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    } catch (_: Exception) {
        0 // PNG/WebP vb. ya da bozuk EXIF: yön bilgisi yok
    }
}

/**
 * Listedeki resimler için küçük önizleme. Sunucuda küçük resim ucu yok; bu yüzden dosya indirilip telefonda küçültülür.
 * Ağı yormamak için: yalnızca [MAX_SOURCE_BYTES]'a kadar olan dosyalar, aynı anda en fazla 3 indirme, bellek önbelleği
 * (yol + değişme zamanı + boyut anahtarlı) ve başarısız dosyaların tekrar denenmemesi.
 *
 * Çağıran korutin iptal edilirse (liste kaydırılıp satır ekrandan çıkarsa) indirme de iptal olur.
 */
class ThumbnailLoader(
    private val api: FilesApi,
    private val endpoint: () -> ChatEndpoint?,
) {
    private val cache = object : LruCache<String, Bitmap>(cacheKb()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val failed: MutableSet<String> = Collections.synchronizedSet(HashSet<String>())
    private val gate = Semaphore(3)

    fun canThumbnail(e: FileEntry): Boolean =
        FileLogic.kindOf(e) == FileKind.IMAGE && e.size in 1..MAX_SOURCE_BYTES

    fun cached(e: FileEntry): Bitmap? = cache.get(key(e))

    /** Bulunamazsa/çözülemezse null (satır dosya simgesi gösterir). */
    suspend fun load(e: FileEntry, targetPx: Int): Bitmap? {
        val key = key(e)
        cache.get(key)?.let { return it }
        if (key in failed || !canThumbnail(e)) return null
        val ep = endpoint() ?: return null
        return gate.withPermit {
            cache.get(key) ?: try {
                val head = api.readHead(ep, e.path, MAX_SOURCE_BYTES.toInt(), allowTruncate = false)
                if (head.truncated) {
                    failed += key
                    null
                } else {
                    val bmp = withContext(Dispatchers.Default) { ImageDecoding.decodeSampled(head.bytes, targetPx) }
                    if (bmp != null) cache.put(key, bmp) else failed += key
                    bmp
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: ApiException) {
                null // geçici ağ hatası: tekrar denenebilsin
            } catch (_: OutOfMemoryError) {
                failed += key
                null
            }
        }
    }

    private fun key(e: FileEntry) = "${e.path}|${e.modifiedAt}|${e.size}"

    companion object {
        const val MAX_SOURCE_BYTES = 3L * 1024 * 1024

        private fun cacheKb(): Int = (Runtime.getRuntime().maxMemory() / 1024 / 16).toInt().coerceAtLeast(2048)
    }
}
