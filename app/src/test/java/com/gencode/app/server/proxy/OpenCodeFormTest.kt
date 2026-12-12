package com.gencode.app.server.proxy

import com.gencode.app.client.chat.data.ChatTimeline
import com.gencode.app.client.chat.data.FormItem
import com.gencode.app.client.chat.data.PermissionStatus
import com.gencode.app.core.api.GenCodeEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeFormTest {

    private val t = OpenCodeEventTranslator()

    private val created = """
        {"id":"evt_1","created":1,"type":"form.created","data":{"form":{
          "id":"frm_1","sessionID":"ses_1","title":"Hangi veritabanı?",
          "fields":[
            {"key":"db","type":"string","title":"Veritabanı","required":true,
             "options":[{"value":"pg","label":"Postgres"},{"value":"sqlite","label":"SQLite"}],"custom":true},
            {"key":"tags","type":"multiselect","options":[{"value":"a","label":"A"}]},
            {"key":"x","type":"bilinmeyen-tür"}
          ]}}}
    """.trimIndent()

    @Test
    fun formCreatedBecomesFormAsked() {
        val e = t.translate(created).single() as GenCodeEvent.FormAsked
        assertEquals("frm_1", e.formId)
        assertEquals("ses_1", e.sessionId)
        assertEquals("Hangi veritabanı?", e.title)
        assertEquals(listOf("db", "tags", "x"), e.fields.map { it.key })
        assertEquals(listOf("Postgres", "SQLite"), e.fields[0].options.map { it.label })
        assertTrue(e.fields[0].custom)
    }

    @Test
    fun repliedAndCancelledAreTranslated() {
        val replied = t.translate("""{"type":"form.replied","data":{"id":"frm_1","sessionID":"ses_1","answer":{"db":"pg"}}}""")
            .single() as GenCodeEvent.FormReplied
        assertEquals("frm_1", replied.formId)
        assertEquals("pg", (replied.answer!!["db"] as kotlinx.serialization.json.JsonPrimitive).content)

        val cancelled = t.translate("""{"type":"form.cancelled","data":{"id":"frm_1","sessionID":"ses_1"}}""").single()
        assertEquals(GenCodeEvent.FormCancelled("frm_1", "ses_1"), cancelled)
    }

    @Test
    fun timelineShowsPendingThenResolves() {
        val asked = t.translate(created).single()
        var items = ChatTimeline.reduce(emptyList(), listOf(asked))
        val pending = items.single() as FormItem
        assertEquals(PermissionStatus.PENDING, pending.status)

        items = ChatTimeline.reduce(items, listOf(GenCodeEvent.FormCancelled("frm_1", "ses_1")))
        val done = items.single() as FormItem
        assertEquals(PermissionStatus.RESOLVED, done.status)
        assertTrue(done.cancelled)
    }
}
