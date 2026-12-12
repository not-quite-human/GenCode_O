package com.gencode.app.server.models

import com.gencode.app.core.api.AvailableModel
import com.gencode.app.core.api.CreateSessionRequest
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.ModelEntry
import com.gencode.app.core.api.ModelEntryState
import com.gencode.app.core.api.ModelRef
import com.gencode.app.core.api.ModelStatus
import com.gencode.app.core.api.ModelsResponse
import com.gencode.app.core.api.PromptRequest
import com.gencode.app.core.api.SessionRunState
import com.gencode.app.server.proxy.OpenCodeGateway
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Listedeki tüm sağlayıcılar dolu; yönerge gönderilemez. */
class AllProvidersExhaustedException(
    val earliestReopenAtMillis: Long?,
    override val message: String,
) : RuntimeException(message)

/** `POST /api/models/active` listede olmayan bir model için çağrıldı. */
class ModelNotInListException(val key: String) : RuntimeException("Model listede yok: $key")

/** Geçiş kuralları için ayarlanabilir eşikler. */
data class FailoverPolicy(
    /**
     * OpenCode hız sınırında (`provider.rate-limit`) aynı sağlayıcıyı kendisi ~10 kez yeniden dener.
     * Bu deneme numarasına gelindiğinde beklemeyi kesip sıradaki sağlayıcıya geçilir (OpenCode'un ilk denemesi 2'dir).
     */
    val retryAttemptsBeforeSwitch: Int = 3,
    /** Sağlayıcı bundan uzun bekleme isterse deneme sayısını beklemeden hemen geçilir. */
    val longRetryAfterMs: Long = 60_000,
    /** Bir yönerge için en fazla kaç kez otomatik yeniden gönderilir (sonsuz döngüye karşı). */
    val maxResendsPerPrompt: Int = 5,
)

/**
 * Ücretsiz kotası biten sağlayıcıdan sıradakine otomatik geçişi yöneten SUNUCU bileşeni.
 *
 * - Sıra ve "dolu" işaretleri [ProviderStore]'da (DataStore) kalıcıdır.
 * - Yönergeler `/api/sessions/{id}/prompt` üzerinden geçerken [beforePrompt] aktif modeli uygular ve son yönergeyi
 *   oturum başına hatırlar.
 * - OpenCode olayları [onEvent]'e verilir; kota / rate-limit hatası görülünce ([QuotaDetector]):
 *   1. o sağlayıcı "dolu" işaretlenir (hatadaki bekleme süresi kadar; yoksa bir sonraki [ProviderState.resetHour]
 *      saatine kadar),
 *   2. listede sıradaki uygun model seçilir, kumandalara [GenCodeEvent.ProviderSwitched] gönderilir,
 *   3. son yönerge yeni modelle otomatik olarak yeniden gönderilir.
 *   Hepsi doluysa [GenCodeEvent.ProvidersExhausted] ile en erken açılış zamanı bildirilir.
 *
 * Aynı sağlayıcıda hesap döndürme YAPILMAZ: "dolu" işareti sağlayıcı kimliği düzeyindedir; o sağlayıcının
 * listedeki tüm modelleri birlikte atlanır.
 *
 * API anahtarları OpenCode'da kalır; GenCode yalnızca `POST /api/session/{id}/model` ile modeli seçer.
 */
class ProviderManager(
    private val store: ProviderStore,
    private val gateway: OpenCodeGateway,
    private val publish: (GenCodeEvent) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val policy: FailoverPolicy = FailoverPolicy(),
    private val log: (String) -> Unit = {},
) {
    /** Oturum başına son yönerge ve kullanılan model. */
    private data class Track(
        val text: String,
        val entry: ModelEntry?,
        val resends: Int = 0,
        val failoverInFlight: Boolean = false,
        /** `session.step.failed` ile gelen, henüz `execution.failed` beklenen kota hatası. */
        val pendingHit: QuotaHit? = null,
        /**
         * Geçişle bırakılan (kesilen) çalışmanın asistan mesajları. Kesmeden hemen sonra OpenCode'dan gecikmeli bir
         * `retry.scheduled` gelebilir; o olay ESKİ sağlayıcıya aittir ve yeni sağlayıcıyı dolu saydırmamalıdır.
         */
        val staleMessageIds: Set<String> = emptySet(),
    )

    private val mutex = Mutex()
    @Volatile private var state: ProviderState = ProviderState()
    @Volatile private var loaded = false
    private val tracks = ConcurrentHashMap<String, Track>()

    /** OpenCode'dan son okunan sağlayıcı adları (görünüm için). */
    private val providerNames = ConcurrentHashMap<String, String>()

    suspend fun init() = mutex.withLock { ensureLoaded() }

    private suspend fun ensureLoaded() {
        if (!loaded) {
            state = store.load()
            loaded = true
        }
    }

    // ---- uçlar için ----------------------------------------------------------------------------

    /** `GET /api/models`: liste + durum. [available] OpenCode'dan okunan modeller (rota doldurur). */
    suspend fun snapshot(available: List<AvailableModel> = emptyList(), availableError: String? = null): ModelsResponse {
        val st = mutex.withLock { ensureLoaded(); state }
        available.forEach { m -> m.providerName?.let { providerNames[m.providerId] = it } }
        val now = clock()
        val active = effectiveActive(st, now)
        val entries = st.entries.map { e ->
            val ex = st.exhausted[e.providerId]?.takeIf { it.untilMillis > now }
            ModelEntryState(
                entry = e,
                status = when {
                    ex != null -> ModelStatus.EXHAUSTED
                    active != null && e.sameModel(active) -> ModelStatus.ACTIVE
                    else -> ModelStatus.READY
                },
                providerName = nameOf(e.providerId),
                reopensAtMillis = ex?.untilMillis,
                lastError = ex?.message,
            )
        }
        val allExhausted = st.entries.isNotEmpty() && active == null
        return ModelsResponse(
            entries = entries,
            active = active,
            allExhausted = allExhausted,
            earliestReopenAtMillis = if (allExhausted) earliestReopen(st, now)?.second else null,
            resetHour = st.resetHour,
            available = available,
            availableError = availableError,
        )
    }

    /** `PUT /api/models/order`: listenin tamamını değiştirir. Aynı model iki kez verilirse ilki kalır. */
    suspend fun setOrder(entries: List<ModelEntry>, resetHour: Int? = null) = mutex.withLock {
        ensureLoaded()
        val clean = entries.distinctBy { it.key }
        val pinned = state.pinned?.takeIf { p -> clean.any { it.sameModel(p) } }
        commit(state.copy(entries = clean, pinned = pinned, resetHour = resetHour ?: state.resetHour))
    }

    /**
     * `POST /api/models/active`: modeli elle aktif yapar. Sağlayıcı "dolu" işaretliyse işaret kaldırılır
     * (kullanıcı kotanın açıldığını biliyor olabilir).
     */
    suspend fun activate(ref: ModelRef) = mutex.withLock {
        ensureLoaded()
        val entry = state.entries.firstOrNull { it.providerId == ref.providerId && it.modelId == ref.modelId && it.variant == ref.variant }
            ?: throw ModelNotInListException(ModelEntry(ref.providerId, ref.modelId, ref.variant).key)
        commit(state.copy(pinned = entry, exhausted = state.exhausted - entry.providerId))
        log("Model elle aktif yapıldı: ${entry.key}")
    }

    /** Öncelik listesi dolu mu: doluysa kota hatasında geçiş yapılır (ekip aktarımı buna göre bekler). */
    suspend fun hasList(): Boolean = mutex.withLock { ensureLoaded(); state.entries.isNotEmpty() }

    // ---- yönerge akışı -------------------------------------------------------------------------

    /**
     * Yönerge OpenCode'a gitmeden önce: aktif modeli uygular ve yönergeyi hatırlar.
     * Kumanda modeli kendisi seçtiyse ona dokunulmaz. Liste boşsa OpenCode'un kendi seçimi geçerlidir.
     *
     * @throws AllProvidersExhaustedException listede model var ama hepsi dolu.
     */
    suspend fun beforePrompt(sessionId: String, request: PromptRequest): PromptRequest {
        val st = mutex.withLock { ensureLoaded(); state }
        val now = clock()
        val active = effectiveActive(st, now)
        if (request.model == null && active == null && st.entries.isNotEmpty()) throw exhaustedException(st, now)
        val used = request.model?.let { m -> st.entries.firstOrNull { it.ref == m } ?: ModelEntry(m.providerId, m.modelId, m.variant) } ?: active
        tracks[sessionId] = Track(text = request.text, entry = used, staleMessageIds = tracks[sessionId]?.staleMessageIds.orEmpty())
        return if (request.model == null && active != null) request.copy(model = active.ref) else request
    }

    /** Yeni oturum: model verilmediyse aktif model kullanılır. */
    suspend fun beforeCreate(request: CreateSessionRequest): CreateSessionRequest {
        if (request.model != null) return request
        val st = mutex.withLock { ensureLoaded(); state }
        val active = effectiveActive(st, clock()) ?: return request
        return request.copy(model = active.ref)
    }

    /** OpenCode olayları (çevrilmiş). Olay toplayıcısından sırayla çağrılır. */
    suspend fun onEvent(event: GenCodeEvent) {
        when (event) {
            is GenCodeEvent.SessionState -> onState(event)
            is GenCodeEvent.Error -> {
                val sid = event.sessionId ?: return
                val hit = QuotaDetector.classify(event.kind, event.message, event.status, event.retryAfterMs) ?: return
                // step.failed: execution.failed (FAILED durumu) gelince işlenir; bilgisi orada eksikse bu kullanılır.
                tracks.computeIfPresent(sid) { _, t -> if (t.failoverInFlight) t else t.copy(pendingHit = hit) }
            }
            is GenCodeEvent.SessionDeleted -> tracks.remove(event.sessionId)
            else -> Unit
        }
    }

    private suspend fun onState(e: GenCodeEvent.SessionState) {
        val sid = e.sessionId
        when (e.state) {
            SessionRunState.BUSY -> tracks.computeIfPresent(sid) { _, t -> t.copy(pendingHit = null) }
            SessionRunState.RETRYING -> {
                if (e.messageId != null && e.messageId in tracks[sid]?.staleMessageIds.orEmpty()) return
                val hit = QuotaDetector.classify(e.errorKind, e.message, e.errorStatus, e.retryAfterMs) ?: return
                val attempt = e.attempt ?: 0
                val giveUp = hit.kind == QuotaKind.QUOTA ||
                    attempt >= policy.retryAttemptsBeforeSwitch ||
                    (hit.retryAfterMs ?: 0) >= policy.longRetryAfterMs
                if (giveUp) failover(sid, hit, interruptFirst = true, staleMessageId = e.messageId)
            }
            SessionRunState.FAILED -> {
                val hit = QuotaDetector.classify(e.errorKind, e.message, e.errorStatus, e.retryAfterMs)
                    ?: tracks[sid]?.pendingHit
                    ?: return
                failover(sid, hit, interruptFirst = false)
            }
            else -> Unit
        }
    }

    private data class Plan(
        val failed: ModelEntry,
        val next: ModelEntry?,
        val until: Long,
        val track: Track?,
        val state: ProviderState,
    )

    private suspend fun failover(sessionId: String, hit: QuotaHit, interruptFirst: Boolean, staleMessageId: String? = null) {
        val now = clock()
        val plan = mutex.withLock {
            ensureLoaded()
            val st = state
            if (st.entries.isEmpty()) return // geçiş listesi yok: OpenCode'un hatası olduğu gibi kalır
            val track = tracks[sessionId]
            if (track?.failoverInFlight == true) return
            val failed = track?.entry ?: effectiveActive(st, now) ?: return
            val until = hit.retryAfterMs?.let { now + it } ?: nextReset(now, st.resetHour, zone())
            val next = st.copy(
                exhausted = st.exhausted + (failed.providerId to Exhaustion(until, hit.kind.wire, hit.message.take(300))),
                pinned = st.pinned?.takeUnless { it.providerId == failed.providerId },
            )
            commit(next)
            if (track != null) {
                tracks[sessionId] = track.copy(
                    failoverInFlight = true,
                    pendingHit = null,
                    staleMessageIds = (track.staleMessageIds + listOfNotNull(staleMessageId)).toList().takeLast(32).toSet(),
                )
            }
            Plan(failed, effectiveActive(next, now), until, track, next)
        }
        val fromName = nameOf(plan.failed.providerId)
        log("$fromName ${reasonText(hit.kind)}; ${ProviderNames.formatTime(plan.until, now, zone())} saatine kadar dolu.")

        try {
            if (interruptFirst) {
                // OpenCode aynı sağlayıcıyı yeniden denemeye devam etmesin.
                runCatchingNonCancel { gateway.abort(sessionId) }
            }
            val to = plan.next
            if (to == null) {
                val earliest = earliestReopen(plan.state, now)
                publish(
                    GenCodeEvent.ProvidersExhausted(
                        sessionId = sessionId,
                        message = exhaustedMessage(earliest, now),
                        earliestReopenAtMillis = earliest?.second,
                        earliestProvider = earliest?.first?.let(::nameOf),
                    ),
                )
                return
            }
            val track = plan.track
            val canResend = track != null && track.resends < policy.maxResendsPerPrompt
            val toName = nameOf(to.providerId)
            publish(
                GenCodeEvent.ProviderSwitched(
                    sessionId = sessionId,
                    from = plan.failed,
                    to = to,
                    reason = hit.kind.wire,
                    message = "$fromName ${reasonText(hit.kind)}, ${ProviderNames.dative(toName)} geçildi" +
                        if (canResend) "" else "; yönergeni yeniden gönder",
                    reopensAtMillis = plan.until,
                    resent = canResend,
                ),
            )
            if (!canResend) return
            try {
                gateway.prompt(sessionId, PromptRequest(text = track!!.text, model = to.ref))
                tracks.computeIfPresent(sessionId) { _, t -> t.copy(entry = to, resends = t.resends + 1) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Yönerge yeni modelle gönderilemedi: ${e.message}")
                publish(
                    GenCodeEvent.Error(
                        sessionId = sessionId,
                        kind = "failover",
                        message = "$toName ile yeniden gönderilemedi: ${e.message ?: e.javaClass.simpleName}",
                    ),
                )
            }
        } finally {
            tracks.computeIfPresent(sessionId) { _, t -> t.copy(failoverInFlight = false) }
        }
    }

    // ---- iç ------------------------------------------------------------------------------------

    /** Süresi geçmiş dolu kayıtlarını temizleyip kaydeder. */
    private suspend fun commit(next: ProviderState) {
        val now = clock()
        val pruned = next.copy(exhausted = next.exhausted.filterValues { it.untilMillis > now })
        state = pruned
        store.save(pruned)
    }

    private fun isOpen(st: ProviderState, providerId: String, now: Long) =
        st.exhausted[providerId]?.let { it.untilMillis <= now } ?: true

    /** Elle seçilen (uygunsa), yoksa sıradaki ilk uygun model. */
    private fun effectiveActive(st: ProviderState, now: Long): ModelEntry? {
        st.pinned?.let { p ->
            val inList = st.entries.firstOrNull { it.sameModel(p) }
            if (inList != null && isOpen(st, inList.providerId, now)) return inList
        }
        return st.entries.firstOrNull { isOpen(st, it.providerId, now) }
    }

    /** Listedeki sağlayıcılardan en erken açılacak olan: (sağlayıcı, zaman). */
    private fun earliestReopen(st: ProviderState, now: Long): Pair<String, Long>? =
        st.entries.map { it.providerId }.distinct()
            .mapNotNull { id -> st.exhausted[id]?.takeIf { it.untilMillis > now }?.let { id to it.untilMillis } }
            .minByOrNull { it.second }

    private fun exhaustedException(st: ProviderState, now: Long): AllProvidersExhaustedException {
        val earliest = earliestReopen(st, now)
        return AllProvidersExhaustedException(earliest?.second, exhaustedMessage(earliest, now))
    }

    private fun exhaustedMessage(earliest: Pair<String, Long>?, now: Long): String = buildString {
        append("Listedeki tüm sağlayıcıların kotası doldu.")
        if (earliest != null) {
            append(" En erken ").append(nameOf(earliest.first)).append(" açılacak: ")
            append(ProviderNames.formatTime(earliest.second, now, zone())).append('.')
        }
        append(" Modeller ekranından başka bir sağlayıcı ekleyebilirsin.")
    }

    private fun nameOf(providerId: String) = ProviderNames.displayName(providerId, providerNames[providerId])

    private fun reasonText(kind: QuotaKind) = when (kind) {
        QuotaKind.QUOTA -> "kotası doldu"
        QuotaKind.RATE_LIMIT -> "hız sınırına takıldı"
    }

    private suspend fun runCatchingNonCancel(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("OpenCode işlemi başarısız: ${e.message}")
        }
    }

    companion object {
        /** [now]'dan sonraki ilk [hour]:00 (yerel saat). Saat geçtiyse ertesi gün. */
        fun nextReset(now: Long, hour: Int, zone: ZoneId): Long {
            val t = Instant.ofEpochMilli(now).atZone(zone)
            var candidate = t.toLocalDate().atTime(hour.coerceIn(0, 23), 0).atZone(zone)
            if (!candidate.isAfter(t)) candidate = candidate.plusDays(1)
            return candidate.toInstant().toEpochMilli()
        }
    }
}
