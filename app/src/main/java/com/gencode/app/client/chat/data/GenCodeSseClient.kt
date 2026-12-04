package com.gencode.app.client.chat.data

import com.gencode.app.core.api.ApiPaths
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.GenCodeJson
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.pow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.serialization.SerializationException
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources

/** `/api/events` bağlantısının durumu; üstteki bağlantı çubuğunu besler. */
sealed interface StreamState {
    data object Idle : StreamState
    data object Connecting : StreamState
    data object Open : StreamState

    /** Koptu; [retryAtMillis] (epoch ms) anında yeniden denenecek. */
    data class Reconnecting(val attempt: Int, val retryAtMillis: Long, val cause: String?) : StreamState

    /** Sunucu token'ı reddetti (401/403): yeniden denemek anlamsız, yeniden eşleşmek gerekir. */
    data object Unauthorized : StreamState
}

/** Artan bekleme: base·2^(n-1), [maxMillis] ile sınırlı, ±[jitter] oranında sapma. */
class Backoff(
    private val baseMillis: Long = 1_000,
    private val maxMillis: Long = 30_000,
    private val jitter: Double = 0.2,
    private val random: () -> Double = { Math.random() },
) {
    /** [attempt] 1'den başlar. */
    fun delayMillis(attempt: Int): Long {
        val exp = baseMillis * 2.0.pow((attempt - 1).coerceIn(0, 20))
        val capped = min(exp, maxMillis.toDouble())
        val spread = capped * jitter * (random() * 2 - 1)
        return (capped + spread).toLong().coerceIn(baseMillis / 2, maxMillis)
    }
}

/**
 * okhttp-sse ile `GET /api/events`. [events] soğuk bir akıştır: toplayıcı iptal edilince bağlantı kapanır;
 * bağlantı koparsa kendiliğinden [Backoff] ile yeniden bağlanır.
 *
 * Sunucu her 15 sn'de bir `: ping` yorum satırı yollar. okhttp-sse yorumları dinleyiciye iletmez ama bu satırlar
 * okuma zaman aşımını sıfırlar; bu yüzden [READ_TIMEOUT_MS] (45 sn) sessiz kalan ("yarı ölü") bağlantıyı yakalar.
 */
class GenCodeSseClient(
    baseClient: OkHttpClient = OkHttpClient(),
    private val backoff: Backoff = Backoff(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val factory = EventSources.createFactory(client)

    private val _state = MutableStateFlow<StreamState>(StreamState.Idle)
    val state: StateFlow<StreamState> = _state.asStateFlow()

    fun events(endpoint: ChatEndpoint): Flow<GenCodeEvent> = channelFlow {
        var attempt = 0
        _state.value = StreamState.Connecting
        try {
            while (isActive) {
                val outcome = CompletableDeferred<Outcome>()
                var opened = false
                val request = Request.Builder()
                    .url(endpoint.baseUrl.trimEnd('/') + ApiPaths.EVENTS)
                    .header("Authorization", "Bearer ${endpoint.token}")
                    .header("Accept", "text/event-stream")
                    .header("Cache-Control", "no-cache")
                    .build()

                val source = factory.newEventSource(request, object : EventSourceListener() {
                    override fun onOpen(eventSource: EventSource, response: Response) {
                        opened = true
                        _state.value = StreamState.Open
                    }

                    override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                        val event = parse(data) ?: return
                        // OkHttp iş parçacığını bilerek bloklar: tüketici yetişemezse geri basınç oluşur.
                        trySendBlocking(event)
                    }

                    override fun onClosed(eventSource: EventSource) {
                        outcome.complete(Outcome(code = null, cause = "Sunucu bağlantıyı kapattı"))
                    }

                    override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                        outcome.complete(Outcome(response?.code, t?.message ?: response?.message))
                    }
                })

                val result = try {
                    outcome.await()
                } finally {
                    source.cancel()
                }

                if (result.code == 401 || result.code == 403) {
                    _state.value = StreamState.Unauthorized
                    return@channelFlow
                }
                attempt = if (opened) 1 else attempt + 1
                val wait = backoff.delayMillis(attempt)
                _state.value = StreamState.Reconnecting(attempt, now() + wait, result.cause)
                delay(wait)
                _state.value = StreamState.Connecting
            }
        } finally {
            if (_state.value != StreamState.Unauthorized) _state.value = StreamState.Idle
        }
    }

    private class Outcome(val code: Int?, val cause: String?)

    companion object {
        const val READ_TIMEOUT_MS = 45_000L

        /** SSE `data` (tek satır JSON) → olay. Bilinmeyen/bozuk olaylar sessizce düşer (sunucu yeni olay ekleyebilir). */
        fun parse(data: String): GenCodeEvent? = try {
            GenCodeJson.instance.decodeFromString(GenCodeEvent.serializer(), data)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
