package com.gencode.app.client.chat.data

import com.gencode.app.core.api.GenCodeEvent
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
            is GenCodeEvent.Error -> upsert<ErrorItem>(
                list, "err:${e.messageId.orEmpty()}:${e.kind}:${e.message.hashCode()}",
                create = { ErrorItem(it, e.kind, e.message) },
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
