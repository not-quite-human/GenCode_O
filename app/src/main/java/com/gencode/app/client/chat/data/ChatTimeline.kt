package com.gencode.app.client.chat.data

import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.HistoryEntry
import com.gencode.app.core.api.SessionRunState

/**
 * GenCode olaylarını [ChatItem] listesine uygulayan SAF (durumsuz) indirgeyici. Android'e bağımlı değildir,
 * birim testle sınanır.
 *
 * Kurallar:
 *  - Aynı anahtarlı öğe güncellenir, yoksa listenin SONUNA eklenir (olaylar sırayla gelir).
 *  - `message.text.delta` metni birleştirir; `message.text.end` parçanın tam metniyle düzeltir (kaçan delta olduysa).
 *  - Oturum durumu BUSY dışına çıkınca (IDLE/INTERRUPTED/FAILED) tüm "akıyor" bayrakları kapanır.
 */
object ChatTimeline {

    /** Bir oturumda tutulacak en fazla öğe (bellek sınırı); eskiler atılır. */
    const val MAX_ITEMS = 600

    fun reduce(items: List<ChatItem>, events: List<GenCodeEvent>): List<ChatItem> {
        if (events.isEmpty()) return items
        val list = ArrayList(items)
        for (e in events) apply(list, e)
        if (list.size > MAX_ITEMS) return list.subList(list.size - MAX_ITEMS, list.size).toList()
        return list
    }

    /**
     * Sunucudan okunan geçmişi çizelgeye çevirir. Kullanıcı yönergeleri `u:{mesaj kimliği}` anahtarını alır.
     * [running] false ise (oturum boşta) yarım kalmış araç / metin "akıyor" gösterilmez.
     */
    fun fromHistory(entries: List<HistoryEntry>, running: Boolean = false): List<ChatItem> {
        val list = ArrayList<ChatItem>()
        for (e in entries) {
            when (e) {
                is HistoryEntry.User -> {
                    val key = userKey(e.messageId)
                    if (list.none { it.key == key }) list.add(UserItem(key, e.text, SendState.SENT))
                }
                is HistoryEntry.Event -> apply(list, e.event)
            }
        }
        val done = if (running) list else finishStreaming(list)
        return if (done.size > MAX_ITEMS) done.subList(done.size - MAX_ITEMS, done.size).toList() else done
    }

    /**
     * Geçmişi ([history], sunucudan) bellekteki canlı çizelgeyle ([live]) birleştirir. Sıra geçmişinkidir; yalnızca
     * canlıda olan öğeler (ör. henüz kaydedilmemiş yeni yanıt, gönderilemeyen yönerge) sona eklenir. İkisinde de olan
     * öğede daha güncel olan seçilir: uzun metin, bitmiş araç, kullanıcının yerel yanıt durumu.
     */
    fun mergeHistory(history: List<ChatItem>, live: List<ChatItem>): List<ChatItem> {
        if (live.isEmpty()) return history
        val liveByKey = live.associateBy { it.key }
        val historyKeys = history.mapTo(HashSet()) { it.key }
        val merged = ArrayList<ChatItem>(history.size + live.size)
        for (h in history) merged.add(liveByKey[h.key]?.let { newer(h, it) } ?: h)
        // Yerelde eklenen ama sunucu kimliği alamamış yönerge, geçmişte aynı metinle varsa ikinci kez gösterilmez.
        val historyTexts = history.mapNotNullTo(HashSet()) { (it as? UserItem)?.text }
        for (l in live) {
            if (l.key in historyKeys) continue
            if (l is UserItem && l.sendState == SendState.SENT && l.text in historyTexts) continue
            merged.add(l)
        }
        return if (merged.size > MAX_ITEMS) merged.subList(merged.size - MAX_ITEMS, merged.size).toList() else merged
    }

    fun userKey(messageId: String) = "u:$messageId"

    private fun newer(h: ChatItem, l: ChatItem): ChatItem = when {
        h is AssistantTextItem && l is AssistantTextItem -> if (l.streaming || l.text.length >= h.text.length) l else h
        h is ReasoningItem && l is ReasoningItem -> if (l.streaming || l.text.length >= h.text.length) l else h
        h is ToolItem && l is ToolItem -> if (toolRank(l.status) >= toolRank(h.status)) l else h
        // Soru/izin: canlıda yanıtlanmış (ya da yanıt gönderiliyor) hal, geçmişteki "bekliyor"dan önceliklidir.
        h is FormItem && l is FormItem -> if (l.status != PermissionStatus.PENDING || h.status == PermissionStatus.PENDING) l else h
        h is PermissionItem && l is PermissionItem ->
            if (l.status != PermissionStatus.PENDING || h.status == PermissionStatus.PENDING) l else h
        else -> l
    }

    private fun toolRank(s: ToolStatus) = when (s) {
        ToolStatus.PREPARING -> 0
        ToolStatus.RUNNING -> 1
        ToolStatus.INTERRUPTED -> 2
        ToolStatus.SUCCESS, ToolStatus.FAILED -> 3
    }

    /** Kullanıcıdan yanıt bekleyen (ya da o bekleyişi kapatan) olay mı: soru ve izin kartları. */
    fun isUserPrompt(e: GenCodeEvent): Boolean = when (e) {
        is GenCodeEvent.FormAsked, is GenCodeEvent.FormReplied, is GenCodeEvent.FormCancelled,
        is GenCodeEvent.PermissionAsked, is GenCodeEvent.PermissionReplied,
        -> true
        else -> false
    }

    /** Oturumun en üstteki ata oturumu (alt ajanlar için ana sohbet); döngüye karşı derinlik sınırlıdır. */
    fun rootSession(sessionId: String, parents: Map<String, String?>): String {
        var current = sessionId
        repeat(16) {
            val parent = parents[current] ?: return current
            if (parent == sessionId) return current
            current = parent
        }
        return current
    }

    /** Bağlantı kopup geri geldiğinde: biten olay kaçmış olabilir, takılı kalan "akıyor" göstergelerini kapat. */
    fun finishStreaming(items: List<ChatItem>): List<ChatItem> = items.map {
        when (it) {
            is AssistantTextItem -> if (it.streaming) it.copy(streaming = false) else it
            is ReasoningItem -> if (it.streaming) it.copy(streaming = false) else it
            is ToolItem ->
                if (it.status == ToolStatus.PREPARING || it.status == ToolStatus.RUNNING) it.copy(status = ToolStatus.INTERRUPTED) else it
            else -> it
        }
    }

    private fun apply(list: MutableList<ChatItem>, e: GenCodeEvent) {
        when (e) {
            is GenCodeEvent.TextDelta -> upsert<AssistantTextItem>(
                list, "t:${e.messageId}:${e.partIndex}",
                create = { AssistantTextItem(it, e.messageId, e.delta, streaming = true) },
                update = { it.copy(text = it.text + e.delta, streaming = true) },
            )
            is GenCodeEvent.TextEnd -> upsert<AssistantTextItem>(
                list, "t:${e.messageId}:${e.partIndex}",
                create = { AssistantTextItem(it, e.messageId, e.text, streaming = false) },
                update = { it.copy(text = e.text, streaming = false) },
            )
            is GenCodeEvent.ReasoningDelta -> upsert<ReasoningItem>(
                list, "r:${e.messageId}:${e.partIndex}",
                create = { ReasoningItem(it, e.messageId, e.delta, streaming = true) },
                update = { it.copy(text = it.text + e.delta, streaming = true) },
            )
            is GenCodeEvent.ReasoningEnd -> upsert<ReasoningItem>(
                list, "r:${e.messageId}:${e.partIndex}",
                create = { ReasoningItem(it, e.messageId, e.text, streaming = false) },
                update = { it.copy(text = e.text, streaming = false) },
            )
            is GenCodeEvent.ToolStarted -> upsert<ToolItem>(
                list, "tool:${e.toolId}",
                create = { ToolItem(it, e.messageId, e.toolId, e.name, status = ToolStatus.PREPARING) },
                update = { t -> t.copy(name = e.name) },
            )
            is GenCodeEvent.ToolCalled -> upsert<ToolItem>(
                list, "tool:${e.toolId}",
                create = { ToolItem(it, e.messageId, e.toolId, e.name, e.input, ToolStatus.RUNNING) },
                update = { t -> t.copy(name = e.name ?: t.name, input = e.input, status = ToolStatus.RUNNING) },
            )
            is GenCodeEvent.ToolProgress -> Unit // ilerleme metadata'sı şimdilik gösterilmiyor
            is GenCodeEvent.ToolFinished -> upsert<ToolItem>(
                list, "tool:${e.toolId}",
                create = { ToolItem(it, e.messageId, e.toolId, e.name) .finished(e) },
                update = { t -> t.copy(name = e.name ?: t.name).finished(e) },
            )
            is GenCodeEvent.PermissionAsked -> upsert<PermissionItem>(
                list, "perm:${e.permissionId}",
                create = {
                    PermissionItem(it, e.permissionId, e.sessionId, e.action, e.resources, e.message, e.metadata)
                },
                update = { it }, // aynı istek tekrar gelirse mevcut durumu bozma
            )
            is GenCodeEvent.PermissionReplied -> upsert<PermissionItem>(
                list, "perm:${e.permissionId}",
                create = {
                    PermissionItem(
                        it, e.permissionId, e.sessionId, action = "", resources = emptyList(), message = null,
                        metadata = null, status = PermissionStatus.RESOLVED, decision = e.decision,
                    )
                },
                update = { it.copy(status = PermissionStatus.RESOLVED, decision = e.decision, error = null) },
            )
            is GenCodeEvent.FormAsked -> upsert<FormItem>(
                list, "form:${e.formId}",
                create = { FormItem(it, e.formId, e.sessionId, e.title, e.fields, metadata = e.metadata) },
                // Aynı soru tekrar gelirse durumu bozma; ama yanıt olayı önce gelip alanları boş bıraktıysa doldur.
                update = { if (it.fields.isEmpty()) it.copy(title = e.title, fields = e.fields, metadata = e.metadata) else it },
            )
            is GenCodeEvent.FormReplied -> upsert<FormItem>(
                list, "form:${e.formId}",
                create = {
                    FormItem(it, e.formId, e.sessionId, "", emptyList(), PermissionStatus.RESOLVED, e.answer)
                },
                update = { it.copy(status = PermissionStatus.RESOLVED, answer = e.answer ?: it.answer, cancelled = false, error = null) },
            )
            is GenCodeEvent.FormCancelled -> upsert<FormItem>(
                list, "form:${e.formId}",
                create = {
                    FormItem(it, e.formId, e.sessionId, "", emptyList(), PermissionStatus.RESOLVED, cancelled = true)
                },
                update = { it.copy(status = PermissionStatus.RESOLVED, cancelled = true, error = null) },
            )
            is GenCodeEvent.Error -> upsert<ErrorItem>(
                list, "err:${e.messageId.orEmpty()}:${e.kind}:${e.message.hashCode()}",
                create = { ErrorItem(it, e.kind, e.message) },
                update = { it },
            )
            is GenCodeEvent.ProviderSwitched -> upsert<NoticeItem>(
                list, "notice:switch:${e.from.key}>${e.to.key}:${e.reopensAtMillis ?: 0}",
                create = { NoticeItem(it, NoticeKind.PROVIDER_SWITCHED, e.message, e.reopensAtMillis) },
                update = { it },
            )
            is GenCodeEvent.ProvidersExhausted -> upsert<NoticeItem>(
                list, "notice:exhausted:${e.earliestReopenAtMillis ?: 0}",
                create = { NoticeItem(it, NoticeKind.PROVIDERS_EXHAUSTED, e.message, e.earliestReopenAtMillis) },
                update = { it },
            )
            is GenCodeEvent.SessionState -> {
                if (e.state != SessionRunState.BUSY && e.state != SessionRunState.RETRYING) {
                    val finished = finishStreaming(list)
                    list.clear()
                    list.addAll(finished)
                }
            }
            // Oturum yaşam döngüsü ve genel olaylar çizelgeyi ilgilendirmez (repository halleder).
            is GenCodeEvent.StreamReady,
            is GenCodeEvent.OpenCodeStatus,
            is GenCodeEvent.SessionCreated,
            is GenCodeEvent.SessionRenamed,
            is GenCodeEvent.UsageUpdated,
            is GenCodeEvent.TeamUpdated,
            is GenCodeEvent.SessionDeleted -> Unit
        }
    }

    private fun ToolItem.finished(e: GenCodeEvent.ToolFinished) = copy(
        status = if (e.success) ToolStatus.SUCCESS else ToolStatus.FAILED,
        output = e.output,
        outputTruncated = e.outputTruncated,
        error = e.error,
    )

    private inline fun <reified T : ChatItem> upsert(
        list: MutableList<ChatItem>,
        key: String,
        create: (String) -> T,
        update: (T) -> T,
    ) {
        // Güncellenen öğe çoğunlukla sondadır: sondan başa ara.
        var i = list.lastIndex
        while (i >= 0 && list[i].key != key) i--
        if (i < 0) {
            list.add(create(key))
            return
        }
        val old = list[i]
        if (old is T) list[i] = update(old)
    }
}
