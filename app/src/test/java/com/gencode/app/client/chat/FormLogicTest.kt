package com.gencode.app.client.chat

import com.gencode.app.client.chat.data.ChatTimeline
import com.gencode.app.client.chat.data.FieldInput
import com.gencode.app.client.chat.data.FieldProblem
import com.gencode.app.client.chat.data.FormItem
import com.gencode.app.client.chat.data.FormLogic
import com.gencode.app.client.chat.data.ToolKind
import com.gencode.app.client.chat.data.ToolPresentation
import com.gencode.app.core.api.FormField
import com.gencode.app.core.api.FormOption
import com.gencode.app.core.api.FormWhen
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.server.proxy.OpenCodeEventTranslator
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Soru kartı mantığı. Alanlar OpenCode `question` aracının ürettiği biçimdedir
 * (`packages/core/src/tool/plugin/question.ts` → `toField`): anahtar `q0, q1…`, başlık = kısa konu,
 * açıklama = soru, seçenek değeri = etiket, `custom: true`, çoklu seçimde `multiselect`.
 */
class FormLogicTest {

    private fun opts(vararg labels: String) = labels.map { FormOption(value = it, label = it, description = "$it açıklaması") }

    private val single = FormField(
        key = "q0", type = "string", title = "Veritabanı", description = "Hangi veritabanını kullanalım?",
        options = opts("PostgreSQL (Recommended)", "SQLite"), custom = true,
    )
    private val multi = FormField(
        key = "q1", type = "multiselect", title = "Özellikler", description = "Hangi özellikler eklensin?",
        options = opts("Giriş", "Arama", "Bildirim"), custom = true,
    )
    private val questionFields = listOf(single, multi)

    // ---- seçim ----------------------------------------------------------------------------------

    @Test fun singleChoiceSelectsAndReplacesAndDeselects() {
        var i = FieldInput()
        i = FormLogic.toggleOption(single, i, "SQLite")
        assertEquals(listOf("SQLite"), i.selected)
        i = FormLogic.toggleOption(single, i, "PostgreSQL (Recommended)")
        assertEquals(listOf("PostgreSQL (Recommended)"), i.selected)
        i = FormLogic.toggleOption(single, i, "PostgreSQL (Recommended)")
        assertTrue(i.selected.isEmpty())
    }

    @Test fun singleChoiceTypingReplacesSelectionAndPickingClearsText() {
        var i = FormLogic.toggleOption(single, FieldInput(), "SQLite")
        i = FormLogic.typeCustom(single, i, "MongoDB")
        assertEquals(FieldInput(text = "MongoDB"), i)
        i = FormLogic.toggleOption(single, i, "SQLite")
        assertEquals(FieldInput(selected = listOf("SQLite")), i)
    }

    @Test fun multiChoiceTogglesAndKeepsEarlierPicksAtLimit() {
        val limited = multi.copy(maxItems = 2)
        var i = FieldInput()
        i = FormLogic.toggleOption(limited, i, "Giriş")
        i = FormLogic.toggleOption(limited, i, "Arama")
        i = FormLogic.toggleOption(limited, i, "Bildirim") // sınır dolu: yok sayılır, öncekiler silinmez
        assertEquals(listOf("Giriş", "Arama"), i.selected)
        i = FormLogic.toggleOption(limited, i, "Giriş")
        assertEquals(listOf("Arama"), i.selected)
    }

    // ---- yanıt ----------------------------------------------------------------------------------

    @Test fun questionAnswerMatchesWhatOpenCodeExpects() {
        val inputs = mapOf(
            "q0" to FieldInput(selected = listOf("SQLite")),
            "q1" to FieldInput(selected = listOf("Giriş", "Arama"), text = "  Karanlık tema "),
        )
        val answer = FormLogic.buildAnswer(questionFields, inputs)
        assertEquals(
            buildJsonObject {
                put("q0", "SQLite")
                put("q1", JsonArray(listOf("Giriş", "Arama", "Karanlık tema").map { JsonPrimitive(it) }))
            },
            answer,
        )
    }

    @Test fun customTextWithCommasStaysOneAnswer() {
        val answer = FormLogic.buildAnswer(listOf(multi), mapOf("q1" to FieldInput(text = "a, b")))
        assertEquals(JsonArray(listOf(JsonPrimitive("a, b"))), answer["q1"])
    }

    @Test fun unansweredOptionalQuestionsAreLeftOut() {
        val answer = FormLogic.buildAnswer(questionFields, FormLogic.initialInputs(questionFields))
        assertEquals(JsonObject(emptyMap()), answer)
        assertTrue(FormLogic.canSubmit(questionFields, FormLogic.initialInputs(questionFields)))
    }

    @Test fun closedOptionsNeverSendFreeText() {
        val closed = single.copy(custom = false)
        val answer = FormLogic.buildAnswer(listOf(closed), mapOf("q0" to FieldInput(text = "başka")))
        assertNull(answer["q0"])
    }

    @Test fun externalFieldIsSentAsTrueOnlyAfterAcknowledged() {
        val ext = FormField(key = "login", type = "external", url = "https://example.com")
        assertEquals(FieldProblem.Required, FormLogic.problems(listOf(ext), mapOf("login" to FieldInput()))["login"])
        val ok = mapOf("login" to FieldInput(acknowledged = true))
        assertTrue(FormLogic.canSubmit(listOf(ext), ok))
        assertEquals(JsonPrimitive(true), FormLogic.buildAnswer(listOf(ext), ok)["login"])
    }

    @Test fun numbersAreParsedAndValidated() {
        val n = FormField(key = "n", type = "integer", required = true, minimum = JsonPrimitive(1), maximum = JsonPrimitive("Infinity"))
        assertEquals(FieldProblem.Required, FormLogic.problem(n, FieldInput()))
        assertEquals(FieldProblem.NotANumber, FormLogic.problem(n, FieldInput(text = "abc")))
        assertEquals(FieldProblem.NotAnInteger, FormLogic.problem(n, FieldInput(text = "1,5")))
        assertEquals(FieldProblem.TooSmall(1.0), FormLogic.problem(n, FieldInput(text = "0")))
        assertNull(FormLogic.problem(n, FieldInput(text = "42")))
        assertEquals(JsonPrimitive(42L), FormLogic.valueOf(n, FieldInput(text = "42")))
    }

    @Test fun multiselectLimitsAreReported() {
        val f = multi.copy(required = true, minItems = 2, maxItems = 2)
        assertEquals(FieldProblem.Required, FormLogic.problem(f, FieldInput()))
        assertEquals(FieldProblem.TooFew(2), FormLogic.problem(f, FieldInput(selected = listOf("Giriş"))))
        assertEquals(FieldProblem.TooMany(2), FormLogic.problem(f, FieldInput(selected = listOf("Giriş", "Arama"), text = "x")))
        assertNull(FormLogic.problem(f, FieldInput(selected = listOf("Giriş", "Arama"))))
    }

    // ---- koşullu alanlar (OpenCode `isActive`) -----------------------------------------------------

    @Test fun conditionalFieldFollowsServerRules() {
        val kind = FormField(key = "kind", type = "string", options = opts("web", "cli"))
        val port = FormField(key = "port", type = "integer", required = true, `when` = listOf(FormWhen("kind", "eq", JsonPrimitive("web"))))
        val other = FormField(key = "other", type = "string", `when` = listOf(FormWhen("kind", "neq", JsonPrimitive("web"))))
        val fields = listOf(kind, port, other)

        // Yanıtlanmamış alana bağlı koşul eq için de neq için de yanlış: ikisi de gizli.
        val none = FormLogic.initialInputs(fields)
        assertEquals(listOf("kind"), FormLogic.visibleFields(fields, none).map { it.key })

        val web = none + ("kind" to FieldInput(selected = listOf("web"))) + ("other" to FieldInput(text = "gizli kalmalı"))
        assertEquals(listOf("kind", "port"), FormLogic.visibleFields(fields, web).map { it.key })
        assertFalse(FormLogic.canSubmit(fields, web)) // port zorunlu
        // Etkin olmayan alan yanıta girmez (OpenCode "Form field is not active" der).
        assertEquals(setOf("kind"), FormLogic.buildAnswer(fields, web).keys)

        val cli = none + ("kind" to FieldInput(selected = listOf("cli")))
        assertEquals(listOf("kind", "other"), FormLogic.visibleFields(fields, cli).map { it.key })
        assertTrue(FormLogic.canSubmit(fields, cli))
    }

    @Test fun hiddenFieldsAreSentWithTheirDefault() {
        val hidden = FormField(key = "h", type = "string", hidden = true, default = JsonPrimitive("x"))
        val inputs = FormLogic.initialInputs(listOf(hidden))
        assertTrue(FormLogic.visibleFields(listOf(hidden), inputs).isEmpty())
        assertEquals(JsonPrimitive("x"), FormLogic.buildAnswer(listOf(hidden), inputs)["h"])
    }

    @Test fun defaultsPreselectOptions() {
        val f = multi.copy(default = JsonArray(listOf(JsonPrimitive("Arama"), JsonPrimitive("Diğer"))))
        assertEquals(FieldInput(selected = listOf("Arama"), text = "Diğer"), FormLogic.defaultInput(f))
    }

    // ---- özet -----------------------------------------------------------------------------------

    @Test fun summaryUsesOptionLabels() {
        val f = FormField(key = "q0", type = "string", options = listOf(FormOption("pg", "PostgreSQL")))
        val answer = buildJsonObject {
            put("q0", "pg")
            put("q1", JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"))))
        }
        assertEquals("PostgreSQL · a, b", FormLogic.summarize(listOf(f), answer))
        assertNull(FormLogic.summarize(emptyList(), null))
    }

    // ---- uçtan uca: OpenCode olayı → çizelge -----------------------------------------------------

    @Test fun questionToolFormEventBecomesQuestionCard() {
        val raw = """
            {"id":"evt_1","created":1,"type":"form.created","data":{"form":{
              "id":"frm_1","sessionID":"ses_1","title":"Questions",
              "metadata":{"kind":"question","tool":{"messageID":"msg_1","id":"call_1"}},
              "fields":[
                {"key":"q0","title":"Veritabanı","description":"Hangi veritabanı?","type":"string",
                 "options":[{"value":"PostgreSQL","label":"PostgreSQL","description":"Önerilen"}],"custom":true},
                {"key":"q1","title":"Özellik","description":"Neler eklensin?","type":"multiselect",
                 "options":[{"value":"A","label":"A"}],"custom":true,"minItems":0,"maxItems":3},
                {"key":"name","type":"string","minLength":2,"maxLength":10,"pattern":"^[a-z]+$","format":"email"}
              ]}}}
        """.trimIndent()
        val event = OpenCodeEventTranslator().translate(raw).single() as GenCodeEvent.FormAsked
        assertEquals(3, event.fields.size)
        assertEquals("question", (event.metadata?.get("kind") as JsonPrimitive).content)
        assertEquals(2, event.fields[2].minLength)

        // Sunucu → kumanda JSON'u ve geri: alanlar kaybolmamalı.
        val wire = GenCodeJson.instance.encodeToString(GenCodeEvent.serializer(), event)
        assertEquals(event, GenCodeJson.instance.decodeFromString(GenCodeEvent.serializer(), wire))

        val card = ChatTimeline.reduce(emptyList(), listOf(event)).single() as FormItem
        assertTrue(card.isQuestion)
        assertEquals(event.fields, card.fields)
    }

    @Test fun repliedBeforeAskedStillGetsFields() {
        val asked = GenCodeEvent.FormAsked("frm_1", "ses_1", "Questions", listOf(single))
        val replied = GenCodeEvent.FormReplied("frm_1", "ses_1", buildJsonObject { put("q0", "SQLite") })
        val card = ChatTimeline.reduce(emptyList(), listOf(replied, asked)).single() as FormItem
        assertEquals(listOf(single), card.fields)
    }

    @Test fun subagentPromptsAreRoutedToTheRootSession() {
        val parents = mapOf("child" to "parent", "parent" to null, "grand" to "child")
        assertEquals("parent", ChatTimeline.rootSession("grand", parents))
        assertEquals("parent", ChatTimeline.rootSession("parent", parents))
        assertEquals("unknown", ChatTimeline.rootSession("unknown", parents))
        // Döngüde takılmaz.
        assertTrue(ChatTimeline.rootSession("a", mapOf("a" to "b", "b" to "a")) in setOf("a", "b"))
        assertTrue(ChatTimeline.isUserPrompt(GenCodeEvent.FormAsked("f", "s", "", emptyList())))
        assertFalse(ChatTimeline.isUserPrompt(GenCodeEvent.TextDelta("s", "m", 0, "x")))
    }

    @Test fun questionToolCardShowsReadableQuestionsInsteadOfJson() {
        val input = GenCodeJson.instance.parseToJsonElement(
            """{"questions":[{"question":"Hangi veritabanı?","header":"Veritabanı",
               "options":[{"label":"PostgreSQL","description":"Önerilen"},{"label":"SQLite"}]},
               {"question":"Test yazılsın mı?","header":"Test","options":[]}]}""",
        ) as JsonObject
        val v = ToolPresentation.from("question", input, null)
        assertEquals(ToolKind.QUESTION, v.kind)
        assertEquals("Veritabanı (+1)", v.summary)
        assertEquals(
            "1. [Veritabanı] Hangi veritabanı?\n   • PostgreSQL — Önerilen\n   • SQLite\n\n2. [Test] Test yazılsın mı?",
            v.details,
        )
    }
}
