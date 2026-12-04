package com.gencode.app.client.files.data

import com.gencode.app.client.chat.data.ApiException
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.core.api.ApiError
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Dosya API'si ve aktarım yöneticisinin ortak HTTP yardımcıları. */

internal const val NO_NETWORK_MESSAGE = "Sunucuya ulaşılamadı. Tablet açık mı, Tailscale bağlı mı?"

/** `<baseUrl><apiPath>?k=v&...`; değerler URL'ye güvenle kodlanır (boşluk, Türkçe karakter, & vb.). */
internal fun ChatEndpoint.url(apiPath: String, vararg query: Pair<String, String>): HttpUrl =
    (baseUrl.trimEnd('/') + apiPath).toHttpUrl().newBuilder().apply {
        query.forEach { (k, v) -> addQueryParameter(k, v) }
    }.build()

internal fun ChatEndpoint.request(url: HttpUrl): Request.Builder = Request.Builder()
    .url(url)
    .header("Authorization", "Bearer $token")

/** Sunucunun JSON hata gövdesini ([ApiError]) kullanıcıya gösterilebilir [ApiException]'a çevirir. */
internal fun toApiException(json: Json, response: Response, body: String): ApiException {
    val err = try {
        json.decodeFromString(ApiError.serializer(), body)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
    val retry = err?.retryAfterSeconds ?: response.header("Retry-After")?.toIntOrNull()
    val message = err?.message ?: when (response.code) {
        401 -> "Token reddedildi. Sunucuyu yeniden eşleştir."
        else -> "Sunucu hata döndürdü (HTTP ${response.code})."
    }
    return ApiException(response.code, message, retry)
}

/** Çağrıyı askıya alarak bekler; iptal edilirse HTTP çağrısı da iptal olur. Yanıt her durumda kapatılır. */
internal suspend fun <T> Call.awaitUseResponse(block: (Response) -> T): T = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            val value = try {
                response.use(block)
            } catch (t: Throwable) {
                if (cont.isActive) cont.resumeWithException(t)
                return
            }
            if (cont.isActive) cont.resume(value)
        }
    })
}
