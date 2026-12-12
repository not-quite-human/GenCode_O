package com.gencode.app.server.team

import com.gencode.app.core.api.CreateSessionRequest
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.HistoryEntry
import com.gencode.app.core.api.PromptRequest
import com.gencode.app.core.api.SessionRunState
import com.gencode.app.core.api.TeamConfig
import com.gencode.app.core.api.TeamMemberState
import com.gencode.app.core.api.TeamMessage
import com.gencode.app.core.api.TeamRunState
import com.gencode.app.core.api.TeamStatus
import com.gencode.app.core.api.TeamStopReason
import com.gencode.app.server.models.QuotaDetector
import com.gencode.app.server.proxy.OpenCodeGateway
import java.util.Locale
import java.util.TreeMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Ekip çalışırken ayar değiştirilmek ya da yeniden başlatılmak istendi. */
class TeamBusyException : RuntimeException("Ekip şu an çalışıyor; önce durdur.")

/** Ekip ayarı başlatmaya uygun değil (ör. üye sayısı yetersiz). */
class InvalidTeamException(override val message: String) : RuntimeException(message)

/** Aktarım için ayarlanabilir sınırlar. */
data class RelayPolicy(
    /** Durumda tutulan en fazla mesaj sayısı (eskiler düşer). */
    val maxMessages: Int = 100,
    /** Sıradaki üyeye iletilen cevabın en fazla uzunluğu (çok uzun cevaplar bağlamı doldurmasın). */
    val maxForwardChars: Int = 32_000,
    /** Cevap metni olaylardan yakalanamazsa oturum geçmişinden okunacak mesaj sayısı. */
    val historyFallbackLimit: Int = 50,
)

/**
 * Oturumlar arası aktarım motoru (SUNUCU). [com.gencode.app.server.models.ProviderManager] ile aynı yapıdadır:
 *
 * - Ayar (üyeler, döngü sınırı, bitiş sözcüğü) [TeamStore]'da (DataStore) kalıcıdır; çalışma durumu bellektedir.
 * - Uçlar [snapshot], [setConfig], [start], [stop] ile durumu okur / değiştirir.
 * - OpenCode olayları sırayla [onEvent]'e verilir. Cevabı beklenen üyenin oturumu `idle` olunca:
 *   1. o oturumun son asistan mesajı (metin parçaları) okunur,
 *   2. cevap bitiş sözcüğünü içeriyorsa ya da döngü sınırına gelindiyse ekip durur,
 *   3. yoksa cevap sıradaki üyeye yönerge olarak gönderilir (sonuncudan sonra ilk üyeye dönülür).
 *   Her adımda kumandalara [GenCodeEvent.TeamUpdated] gönderilir.
 *
 * Sağlayıcı geçişiyle birlikte çalışır: yönergeler [beforePrompt] (ProviderManager) üzerinden gider; bir üyenin
 * sağlayıcısının kotası dolarsa geçiş yönergeyi yeniden gönderir ve ekip beklemeye devam eder.
 */
class TeamRelay(
    private val store: TeamStore,
    private val gateway: OpenCodeGateway,
    private val publish: (GenCodeEvent) -> Unit,
    /** Yönerge OpenCode'a gitmeden önce (sağlayıcı geçişi: aktif modeli uygular, yönergeyi hatırlar). */
    private val beforePrompt: suspend (String, PromptRequest) -> PromptRequest = { _, r -> r },
    /** true: kota hatasında sağlayıcı geçişi devreye girer (yönergeyi yeniden gönderir); ekip hatayla durmaz. */
    private val failoverEnabled: suspend () -> Boolean = { false },
    private val clock: () -> Long = System::currentTimeMillis,
    private val policy: RelayPolicy = RelayPolicy(),
    private val log: (String) -> Unit = {},
) {
    /** Bir çalıştırmanın bellek içi durumu. Yalnızca [mutex] altında değiştirilir. */
    private class Run(val id: Long, val config: TeamConfig) {
        val n = config.members.size
        val sessions = arrayOfNulls<String>(n)
        val replies = IntArray(n)
        val introduced = BooleanArray(n)
        var state = TeamRunState.RUNNING
        var current: Int? = null
        var turns = 0
        var stopReason: TeamStopReason? = null
        var message: String? = null
        var startedAt = 0L
        var finishedAt: Long? = null

        /** Cevabı beklenen oturum bu yönergeden sonra çalışmaya başladı mı (eski bir `idle` yanlış okunmasın). */
        var sawBusy = false

        /** Kota hatası görüldü; sağlayıcı geçişinin yeniden göndermesi bekleniyor. */
        var failoverPending = false

        /** Cevabın son asistan mesajı ve metin parçaları (partIndex → metin). */
        var lastMessageId: String? = null
        val parts = TreeMap<Int, String>()
        val deltas = TreeMap<Int, StringBuilder>()

        fun resetReply() {
            lastMessageId = null
            parts.clear()
            deltas.clear()
        }
    }

    private val mutex = Mutex()
    @Volatile private var config: TeamConfig = TeamConfig()
    @Volatile private var loaded = false
    private var run: Run? = null
    private var runIds = 0L
    private val messages = ArrayDeque<TeamMessage>()
    private var messageSeq = 0
    @Volatile private var revision = 0L

    suspend fun init() = mutex.withLock { ensureLoaded() }

    private suspend fun ensureLoaded() {
        if (!loaded) {
            config = store.load()
            loaded = true
        }
    }

    // ---- uçlar için ----------------------------------------------------------------------------

    /** `GET /api/team`. */
    suspend fun snapshot(): TeamStatus = mutex.withLock {
        ensureLoaded()
        statusLocked()
    }

    /** `PUT /api/team`: ayarı kaydeder. Ekip çalışırken değiştirilemez. */
    suspend fun setConfig(next: TeamConfig): TeamStatus = mutex.withLock {
        ensureLoaded()
        if (run?.state == TeamRunState.RUNNING) throw TeamBusyException()
        config = next
        store.save(next)
        revision++
        statusLocked()
    }

    /**
     * `POST /api/team/start`: her üye için yeni bir OpenCode oturumu açar ve [prompt]'u ilk üyeye gönderir.
     * [newConfig] doluysa önce kaydedilir. Oturum açılamazsa ekip [TeamRunState.FAILED] olur ve istisna fırlatılır.
     */
    suspend fun start(prompt: String, newConfig: TeamConfig? = null): TeamStatus {
        val r = mutex.withLock {
            ensureLoaded()
            if (run?.state == TeamRunState.RUNNING) throw TeamBusyException()
            if (newConfig != null) {
                config = newConfig
                store.save(newConfig)
            }
            val cfg = config
            if (cfg.members.size < TeamConfig.MIN_MEMBERS) {
                throw InvalidTeamException("Ekipte en az ${TeamConfig.MIN_MEMBERS} üye olmalı.")
            }
            Run(++runIds, cfg).also {
                it.startedAt = clock()
                run = it
                messages.clear()
                changedLocked()
            }
        }
        log("Ekip başlatıldı: ${r.config.members.joinToString(" → ") { it.role }}")
        try {
            r.config.members.forEachIndexed { i, m ->
                val info = gateway.createSession(
                    CreateSessionRequest(title = "Ekip · ${m.role}", directory = r.config.directory, model = m.model),
                )
                mutex.withLock { r.sessions[i] = info.id }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            finish(r, TeamRunState.FAILED, TeamStopReason.ERROR, "Oturum açılamadı: ${e.message ?: e.javaClass.simpleName}")
            throw e
        }
        dispatch(r, to = 0, fromIndex = TeamMessage.USER_INDEX, body = prompt)
        return snapshot()
    }

    /** `POST /api/team/stop`: ekibi durdurur ve çalışan oturumu keser. Çalışmıyorsa bir şey yapmaz. */
    suspend fun stop(): TeamStatus {
        val sid = mutex.withLock {
            ensureLoaded()
            val r = run?.takeIf { it.state == TeamRunState.RUNNING } ?: return statusLocked()
            val sid = r.current?.let { r.sessions[it] }
            finishLocked(r, TeamRunState.STOPPED, TeamStopReason.USER, "Ekip durduruldu.")
            sid
        }
        log("Ekip durduruldu.")
        if (sid != null) {
            try {
                gateway.abort(sid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Oturum durdurulamadı: ${e.message}")
            }
        }
        return snapshot()
    }

    // ---- olay akışı ----------------------------------------------------------------------------

    /** OpenCode olayları (çevrilmiş). Olay toplayıcısından sırayla çağrılır. */
    suspend fun onEvent(event: GenCodeEvent) {
        val sid = event.sessionId ?: return
        var reply: Pair<Run, Int>? = null
        var failure: Pair<Run, String>? = null
        var userStop: Run? = null
        var quotaFailed: Pair<Run, String>? = null
        mutex.withLock {
            val r = run?.takeIf { it.state == TeamRunState.RUNNING } ?: return
            if (event is GenCodeEvent.SessionDeleted && sid in r.sessions) {
                failure = r to "Ekipteki bir oturum silindi."
                return@withLock
            }
            val idx = r.current ?: return
            if (r.sessions[idx] != sid) return
            when (event) {
                is GenCodeEvent.TextDelta -> {
                    r.sawBusy = true
                    if (event.messageId != r.lastMessageId) r.resetReply().also { r.lastMessageId = event.messageId }
                    r.deltas.getOrPut(event.partIndex) { StringBuilder() }.append(event.delta)
                }
                is GenCodeEvent.TextEnd -> {
                    r.sawBusy = true
                    if (event.messageId != r.lastMessageId) r.resetReply().also { r.lastMessageId = event.messageId }
                    r.parts[event.partIndex] = event.text
                }
                is GenCodeEvent.ToolStarted, is GenCodeEvent.ToolCalled -> r.sawBusy = true
                is GenCodeEvent.SessionState -> when (event.state) {
                    SessionRunState.BUSY -> r.sawBusy = true
                    SessionRunState.RETRYING -> {
                        r.sawBusy = true
                        if (isQuota(event)) r.failoverPending = true
                    }
                    SessionRunState.IDLE -> if (r.sawBusy) {
                        r.current = null // ikinci bir `idle` aynı cevabı iki kez iletmesin
                        reply = r to idx
                    }
                    SessionRunState.FAILED -> {
                        if (r.failoverPending || isQuota(event)) {
                            r.failoverPending = true
                            quotaFailed = r to "${r.config.members[idx].role}: ${event.message ?: "kota doldu"}"
                        } else {
                            failure = r to "${r.config.members[idx].role} hata verdi: ${event.message ?: "bilinmeyen hata"}"
                        }
                    }
                    SessionRunState.INTERRUPTED -> {
                        // Geçiş, hız sınırında oturumu kesip yeni modelle yeniden gönderir: bu kesme ekibi durdurmaz.
                        if (!r.failoverPending) userStop = r
                    }
                }
                is GenCodeEvent.ProviderSwitched -> {
                    if (event.resent) {
                        // Aynı yönerge yeni modelle yeniden gönderildi: yeni cevap bekleniyor.
                        r.failoverPending = false
                        r.sawBusy = false
                        r.resetReply()
                    } else {
                        failure = r to "${r.config.members[idx].role}: ${event.message}"
                    }
                }
                is GenCodeEvent.ProvidersExhausted -> failure = r to event.message
                else -> Unit
            }
        }
        if (quotaFailed != null && failure == null && !failoverEnabled()) {
            // Sağlayıcı geçişi kapalı (liste boş): kota hatası ekibi durdurur.
            failure = quotaFailed
        }
        failure?.let { (r, msg) -> finish(r, TeamRunState.FAILED, TeamStopReason.ERROR, msg) }
        userStop?.let { finish(it, TeamRunState.STOPPED, TeamStopReason.USER, "Oturum dışarıdan durduruldu; ekip durdu.") }
        reply?.let { (r, idx) -> onReply(r, idx) }
    }

    private suspend fun onReply(r: Run, idx: Int) {
        var text = mutex.withLock { collected(r) }
        if (text.isBlank()) text = historyReply(r.sessions[idx]) // delta / bitiş olayları kaçtıysa
        if (text.isBlank()) {
            finish(r, TeamRunState.FAILED, TeamStopReason.ERROR, "${r.config.members[idx].role} metin içermeyen bir cevap verdi.")
            return
        }
        val cfg = r.config
        val next = (idx + 1) % r.n
        val decision = mutex.withLock {
            if (run !== r || r.state != TeamRunState.RUNNING) return
            r.replies[idx]++
            r.turns++
            val stopWord = containsStopWord(text, cfg.stopWord)
            val limit = r.turns >= cfg.maxRounds * r.n
            if (stopWord || limit) {
                addMessageLocked(idx, null, text)
                val (reason, msg) = if (stopWord) {
                    TeamStopReason.STOP_WORD to "${cfg.members[idx].role} bitiş sözcüğünü (${cfg.stopWord}) yazdı."
                } else {
                    TeamStopReason.ROUND_LIMIT to "Döngü sınırına (${cfg.maxRounds} tur) gelindi."
                }
                finishLocked(r, TeamRunState.FINISHED, reason, msg)
                false
            } else {
                true
            }
        }
        if (decision) dispatch(r, to = next, fromIndex = idx, body = text)
    }

    /** [body]'yi [to] üyesine gönderir ve mesajı kaydeder. */
    private suspend fun dispatch(r: Run, to: Int, fromIndex: Int, body: String) {
        val cfg = r.config
        val (sid, text) = mutex.withLock {
            if (run !== r || r.state != TeamRunState.RUNNING) return
            val sid = r.sessions[to] ?: return
            val text = promptFor(r, to, fromIndex, body)
            r.introduced[to] = true
            r.current = to
            r.sawBusy = false
            r.failoverPending = false
            r.resetReply()
            addMessageLocked(fromIndex, to, body)
            changedLocked()
            sid to text
        }
        try {
            val req = beforePrompt(sid, PromptRequest(text = text, model = cfg.members[to].model))
            gateway.prompt(sid, req)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            finish(r, TeamRunState.FAILED, TeamStopReason.ERROR, "${cfg.members[to].role} üyesine iletilemedi: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ---- iç ------------------------------------------------------------------------------------

    private fun promptFor(r: Run, to: Int, fromIndex: Int, body: String): String {
        val cfg = r.config
        val member = cfg.members[to]
        val clipped = if (body.length > policy.maxForwardChars) body.take(policy.maxForwardChars) + "\n…(kısaltıldı)" else body
        val content = if (fromIndex == TeamMessage.USER_INDEX) {
            "Görev:\n$clipped"
        } else {
            "${cfg.members[fromIndex].role} şunu yazdı:\n\n$clipped"
        }
        if (r.introduced[to]) return content
        val next = cfg.members[(to + 1) % r.n]
        return buildString {
            append("Bir ekibin parçasısın. Rolün: ").append(member.role).append('.')
            member.instructions?.takeIf { it.isNotBlank() }?.let { append('\n').append(it.trim()) }
            append("\nEkip sırası: ")
            append(cfg.members.mapIndexed { i, m -> "${i + 1}) ${m.role}" }.joinToString(", "))
            append(".\nCevabın sıradaki üyeye (").append(next.role).append(") iletilecek.")
            append("\nİş tamamen bittiğinde cevabına \"").append(cfg.stopWord).append("\" yaz.")
            append("\n\n").append(content)
        }
    }

    private fun collected(r: Run): String {
        val keys = (r.parts.keys + r.deltas.keys).toSortedSet()
        return keys.mapNotNull { k -> (r.parts[k] ?: r.deltas[k]?.toString())?.takeIf { it.isNotBlank() } }
            .joinToString("\n\n")
            .trim()
    }

    /** Oturum geçmişindeki son asistan mesajının metni. */
    private suspend fun historyReply(sessionId: String?): String {
        sessionId ?: return ""
        val entries = try {
            gateway.sessionHistory(sessionId, policy.historyFallbackLimit).entries
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Ekip: oturum geçmişi okunamadı: ${e.message}")
            return ""
        }
        val texts = entries.mapNotNull { (it as? HistoryEntry.Event)?.event as? GenCodeEvent.TextEnd }
        val last = texts.lastOrNull()?.messageId ?: return ""
        return texts.filter { it.messageId == last }.sortedBy { it.partIndex }
            .map { it.text }.filter { it.isNotBlank() }.joinToString("\n\n").trim()
    }

    private suspend fun finish(r: Run, state: TeamRunState, reason: TeamStopReason, message: String) {
        val changed = mutex.withLock {
            if (run !== r || r.state != TeamRunState.RUNNING) false else {
                finishLocked(r, state, reason, message)
                true
            }
        }
        if (changed) log("Ekip: $message")
    }

    private fun finishLocked(r: Run, state: TeamRunState, reason: TeamStopReason, message: String) {
        r.state = state
        r.stopReason = reason
        r.message = message
        r.finishedAt = clock()
        r.current = null
        changedLocked()
    }

    private fun addMessageLocked(fromIndex: Int, toIndex: Int?, text: String) {
        val r = run ?: return
        val members = r.config.members
        val truncated = text.length > TeamMessage.MAX_TEXT_CHARS
        val msg = TeamMessage(
            seq = ++messageSeq,
            fromIndex = fromIndex,
            toIndex = toIndex,
            fromRole = if (fromIndex == TeamMessage.USER_INDEX) USER_ROLE else members[fromIndex].role,
            toRole = toIndex?.let { members[it].role },
            text = if (truncated) text.take(TeamMessage.MAX_TEXT_CHARS) else text,
            atMillis = clock(),
            truncated = truncated,
        )
        messages.addLast(msg)
        while (messages.size > policy.maxMessages) messages.removeFirst()
        revision++
        publish(GenCodeEvent.TeamUpdated(r.state, revision, msg))
    }

    private fun changedLocked() {
        revision++
        publish(GenCodeEvent.TeamUpdated(run?.state ?: TeamRunState.IDLE, revision))
    }

    private fun statusLocked(): TeamStatus {
        val r = run
        // Çalışma yoksa ya da ayar sonradan değiştiyse üyeler kayıtlı ayardan gösterilir.
        val shown = r?.takeIf { it.state == TeamRunState.RUNNING || it.config == config }
        return TeamStatus(
            config = config,
            state = r?.state ?: TeamRunState.IDLE,
            members = shown?.let { run ->
                run.config.members.mapIndexed { i, m ->
                    TeamMemberState(m, run.sessions[i], active = run.current == i, replies = run.replies[i])
                }
            } ?: config.members.map { TeamMemberState(it) },
            currentIndex = r?.current,
            round = r?.let { it.turns / it.n } ?: 0,
            turns = r?.turns ?: 0,
            stopReason = r?.stopReason,
            message = r?.message,
            startedAtMillis = r?.startedAt,
            finishedAtMillis = r?.finishedAt,
            messages = messages.toList(),
            revision = revision,
        )
    }

    private fun isQuota(e: GenCodeEvent.SessionState) =
        QuotaDetector.classify(e.errorKind, e.message, e.errorStatus, e.retryAfterMs) != null

    companion object {
        const val USER_ROLE = "Sen"

        private val TR = Locale.forLanguageTag("tr")

        /** Türkçe büyük/küçük harf ve ı/i farkı gözetmeden, sözcük olarak arar ("BİTTİ" = "bitti" = "BITTI"). */
        fun containsStopWord(text: String, stopWord: String): Boolean {
            val word = fold(stopWord.trim())
            if (word.isEmpty()) return false
            val pattern = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(word) + "(?![\\p{L}\\p{N}])")
            return pattern.containsMatchIn(fold(text))
        }

        private fun fold(s: String) = s.lowercase(TR).replace('ı', 'i')
    }
}
