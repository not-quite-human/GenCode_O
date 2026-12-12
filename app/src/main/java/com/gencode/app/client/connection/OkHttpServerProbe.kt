package com.gencode.app.client.connection

import java.io.IOException
import java.net.ConnectException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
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

    override suspend fun health(host: String, port: Int): HealthResult = try {
        val request = Request.Builder().url(url(host, port, "health")).get().build()
        client.newCall(request).awaitUse { response ->
            if (response.isSuccessful && isHealthOk(response.body.string())) HealthResult.OK else HealthResult.ERROR
        }
    } catch (e: IOException) {
        classify(e)
    } catch (_: IllegalArgumentException) {
        HealthResult.ERROR
    }

    override suspend fun status(host: String, port: Int, token: String): StatusResult = try {
        val request = Request.Builder()
            .url(url(host, port, "status"))
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        client.newCall(request).awaitUse { response ->
            when {
                response.isSuccessful -> parseStatus(response.body.string())
                response.code == 401 -> StatusResult(TokenStatus.REJECTED)
                else -> StatusResult(TokenStatus.ERROR)
            }
        }
    } catch (_: IOException) {
        StatusResult(TokenStatus.ERROR)
    } catch (_: IllegalArgumentException) {
        StatusResult(TokenStatus.ERROR)
    }

    private fun url(host: String, port: Int, path: String): HttpUrl =
        HttpUrl.Builder().scheme("http").host(host).port(port).addPathSegment(path).build()

    internal companion object {
        /**
         * "Bağlantı reddedildi" adrese ulaşıldığını ama portta kimsenin dinlemediğini gösterir (sunucu kapalı).
         * Zaman aşımı, "yol yok" ve benzerleri adrese hiç ulaşılamadığını gösterir (tablet uykuda / ağ kopuk).
         */
        fun classify(e: IOException): HealthResult {
            var t: Throwable? = e
            while (t != null) {
                if (t is ConnectException) {
                    val msg = t.message.orEmpty()
                    return if ("ECONNREFUSED" in msg || "refused" in msg.lowercase()) HealthResult.REFUSED else HealthResult.UNREACHABLE
                }
                t = t.cause
            }
            return HealthResult.UNREACHABLE
        }

        fun parseStatus(body: String): StatusResult = try {
            val o = Json.parseToJsonElement(body).jsonObject
            StatusResult(
                token = TokenStatus.VALID,
                openCodeRunning = o["openCodeRunning"]?.jsonPrimitive?.booleanOrNull,
                paused = o["paused"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        } catch (_: Exception) {
            StatusResult(TokenStatus.VALID)
        }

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
