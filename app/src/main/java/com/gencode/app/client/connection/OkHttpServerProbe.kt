package com.gencode.app.client.connection

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** [ServerProbe]'un OkHttp uygulaması. Kısa zaman aşımları: ölü bir adres tüm denemeyi uzun süre bekletmesin. */
class OkHttpServerProbe(base: OkHttpClient = OkHttpClient()) : ServerProbe {

    private val client = base.newBuilder()
        .connectTimeout(2_500, TimeUnit.MILLISECONDS)
        .readTimeout(3_000, TimeUnit.MILLISECONDS)
        .callTimeout(4_000, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    override suspend fun health(host: String, port: Int): Boolean = try {
        val request = Request.Builder().url(url(host, port, "health")).get().build()
        client.newCall(request).awaitUse { response ->
            response.isSuccessful && isHealthOk(response.body.string())
        }
    } catch (_: IOException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    override suspend fun tokenStatus(host: String, port: Int, token: String): TokenStatus = try {
        val request = Request.Builder()
            .url(url(host, port, "status"))
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        client.newCall(request).awaitUse { response ->
            when {
                response.isSuccessful -> TokenStatus.VALID
                response.code == 401 -> TokenStatus.REJECTED
                else -> TokenStatus.ERROR
            }
        }
    } catch (_: IOException) {
        TokenStatus.ERROR
    } catch (_: IllegalArgumentException) {
        TokenStatus.ERROR
    }

    private fun url(host: String, port: Int, path: String): HttpUrl =
        HttpUrl.Builder().scheme("http").host(host).port(port).addPathSegment(path).build()

    private companion object {
        fun isHealthOk(body: String): Boolean = try {
            Json.parseToJsonElement(body).jsonObject["status"]?.jsonPrimitive?.contentOrNull == "ok"
        } catch (_: Exception) {
            false
        }
    }
}

/** Çağrıyı askıya alarak bekler; iptal edilirse HTTP çağrısı da iptal olur. Yanıt her durumda kapatılır. */
private suspend fun <T> Call.awaitUse(block: (Response) -> T): T = suspendCancellableCoroutine { cont ->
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
