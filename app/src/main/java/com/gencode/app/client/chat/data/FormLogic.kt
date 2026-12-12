package com.gencode.app.client.chat.data

import com.gencode.app.core.api.FormField
import com.gencode.app.core.api.FormWhen
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** Bir alan için kullanıcının girdiği ham değer: seçili seçenekler, serbest metin, evet/hayır ya da dış bağlantı onayı. */
data class FieldInput(
    val selected: List<String> = emptyList(),
    val text: String = "",
    val flag: Boolean = false,
    /** `external` alanı: kullanıcı bağlantıdaki işi tamamladığını onayladı. */
    val acknowledged: Boolean = false,
)

/** Bir alanın yanıtı OpenCode'a gönderilirse neden reddedileceği (OpenCode `validateAnswer` kurallarıyla aynı). */
sealed interface FieldProblem {
    data object Required : FieldProblem
    data class TooFew(val min: Int) : FieldProblem
    data class TooMany(val max: Int) : FieldProblem
    data object NotANumber : FieldProblem
    data object NotAnInteger : FieldProblem
    data class TooSmall(val min: Double) : FieldProblem
    data class TooLarge(val max: Double) : FieldProblem
    data class TooShort(val min: Int) : FieldProblem
    data class TooLong(val max: Int) : FieldProblem
}

/**
 * Yapay zekânın sorduğu soru kartının (OpenCode "form") SAF mantığı: seçim, koşullu alanlar, doğrulama ve
 * OpenCode'a gidecek yanıtın kurulması. Android'e bağımlı değildir, birim testle sınanır.
 *
 * Kurallar OpenCode `packages/core/src/form.ts` (`validateAnswer`) ile birebir tutulur; böylece kart, sunucunun
 * reddedeceği bir yanıtı göndermez:
 *  - Yanıtta yalnızca formdaki alan anahtarları olur; koşulu (`when`) sağlanmayan alan yanıta KONMAZ.
 *  - Koşul, daha önceki alanın yanıttaki değerine bakar; o alan yanıtlanmamışsa koşul `eq` için de `neq` için de yanlıştır.
 *  - `external` alanı her zaman `true` (onaylandı) olarak gönderilmelidir.
 *  - Seçenekleri kapalı (`custom` değil) alanlarda yalnızca seçenek değerleri gönderilir.
 */
object FormLogic {

    fun initialInputs(fields: List<FormField>): Map<String, FieldInput> =
        fields.associate { it.key to defaultInput(it) }

    fun defaultInput(f: FormField): FieldInput {
        val d = f.default?.takeIf { it !is JsonNull }
        return when (f.type) {
            "boolean" -> FieldInput(flag = (d as? JsonPrimitive)?.booleanOrNull ?: false)
            "multiselect" -> {
                val values = (d as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                val (known, other) = values.partition { v -> f.options.any { it.value == v } }
                FieldInput(selected = known, text = if (f.allowsCustom()) other.firstOrNull().orEmpty() else "")
            }
            "number", "integer" -> FieldInput(text = (d as? JsonPrimitive)?.doubleOrNull?.let(::formatNumber).orEmpty())
            else -> {
                val v = (d as? JsonPrimitive)?.contentOrNull
                when {
                    v == null -> FieldInput()
                    f.options.any { it.value == v } -> FieldInput(selected = listOf(v))
                    else -> FieldInput(text = v)
                }
            }
        }
    }

    /** Seçenekler yanında serbest metin yazılabilir mi (seçenek yoksa metin tek yoldur). */
    fun FormField.allowsCustom(): Boolean = options.isEmpty() || custom

    /** Bir seçeneğe dokunuldu: tek seçimde seç / seçiliyse bırak; çoklu seçimde aç-kapa (en çok [FormField.maxItems]). */
    fun toggleOption(field: FormField, input: FieldInput, value: String): FieldInput {
        val on = value in input.selected
        return if (field.type == "multiselect") {
            when {
                on -> input.copy(selected = input.selected - value)
                field.maxItems != null && count(field, input) >= field.maxItems -> input // sınır dolu: yok say
                else -> input.copy(selected = input.selected + value)
            }
        } else {
            // Tek seçim: seçenek seçilince serbest metin temizlenir (ikisi birden gönderilemez).
            if (on) input.copy(selected = emptyList()) else FieldInput(selected = listOf(value))
        }
    }

    /** Serbest metin yazıldı: tek seçimde yazı seçili seçeneğin yerine geçer; çoklu seçimde ona eklenir. */
    fun typeCustom(field: FormField, input: FieldInput, text: String): FieldInput =
        if (field.type == "multiselect" || text.isBlank()) input.copy(text = text)
        else FieldInput(text = text)

    /** Formdaki alanların, verilen girdilere göre o an etkin (koşulu sağlanan) olanları; sıra korunur. */
    fun activeFields(fields: List<FormField>, inputs: Map<String, FieldInput>): List<FormField> {
        val answer = LinkedHashMap<String, JsonElement>()
        return fields.filter { f ->
            val active = f.type == "external" || f.`when`.all { w -> matches(w, answer[w.key]) }
            if (active) valueOf(f, inputs[f.key])?.let { answer[f.key] = it }
            active
        }
    }

    /** Kullanıcıya gösterilecek alanlar: etkin ve gizli olmayanlar. */
    fun visibleFields(fields: List<FormField>, inputs: Map<String, FieldInput>): List<FormField> =
        activeFields(fields, inputs).filter { !it.hidden }

    /** OpenCode'a gidecek yanıt (alan anahtarı → değer). Yanıtlanmamış isteğe bağlı alanlar yer almaz. */
    fun buildAnswer(fields: List<FormField>, inputs: Map<String, FieldInput>): JsonObject {
        val map = LinkedHashMap<String, JsonElement>()
        for (f in activeFields(fields, inputs)) {
            valueOf(f, inputs[f.key])?.let { map[f.key] = it }
        }
        return JsonObject(map)
    }

    /** Etkin alanlardaki sorunlar (anahtar → sorun). Boşsa yanıt gönderilebilir. */
    fun problems(fields: List<FormField>, inputs: Map<String, FieldInput>): Map<String, FieldProblem> {
        val out = LinkedHashMap<String, FieldProblem>()
        // Gizli alanlar kullanıcıya gösterilmez; varsayılanlarıyla gönderilir, kartı kilitlemesinler.
        for (f in activeFields(fields, inputs)) {
            if (f.hidden) continue
            problem(f, inputs[f.key] ?: FieldInput())?.let { out[f.key] = it }
        }
        return out
    }

    fun canSubmit(fields: List<FormField>, inputs: Map<String, FieldInput>): Boolean = problems(fields, inputs).isEmpty()

    fun problem(f: FormField, i: FieldInput): FieldProblem? {
        when (f.type) {
            "external" -> return if (i.acknowledged) null else FieldProblem.Required
            "boolean" -> return null
            "multiselect" -> {
                val n = count(f, i)
                if (n == 0) return if (f.required) FieldProblem.Required else null
                f.minItems?.let { if (n < it) return FieldProblem.TooFew(it) }
                f.maxItems?.let { if (n > it) return FieldProblem.TooMany(it) }
                return null
            }
            "number", "integer" -> {
                val t = i.text.trim()
                if (t.isEmpty()) return if (f.required) FieldProblem.Required else null
                val v = parseNumber(t) ?: return FieldProblem.NotANumber
                if (f.type == "integer" && v != Math.floor(v)) return FieldProblem.NotAnInteger
                f.minimum.finite()?.let { if (v < it) return FieldProblem.TooSmall(it) }
                f.maximum.finite()?.let { if (v > it) return FieldProblem.TooLarge(it) }
                return null
            }
            else -> {
                val v = stringValue(f, i) ?: return if (f.required) FieldProblem.Required else null
                f.minLength?.let { if (v.length < it) return FieldProblem.TooShort(it) }
                f.maxLength?.let { if (v.length > it) return FieldProblem.TooLong(it) }
                return null
            }
        }
    }

    /** Alanın yanıttaki değeri; yanıtlanmamışsa null. */
    fun valueOf(f: FormField, i: FieldInput?): JsonElement? {
        i ?: return null
        return when (f.type) {
            "external" -> if (i.acknowledged) JsonPrimitive(true) else null
            "boolean" -> JsonPrimitive(i.flag)
            "multiselect" -> multiValues(f, i).takeIf { it.isNotEmpty() }?.let { l -> JsonArray(l.map { JsonPrimitive(it) }) }
            "integer" -> parseNumber(i.text.trim())?.let { v ->
                if (v == Math.floor(v) && Math.abs(v) < 9.007199254740991E15) JsonPrimitive(v.toLong()) else JsonPrimitive(v)
            }
            "number" -> parseNumber(i.text.trim())?.let { JsonPrimitive(it) }
            else -> stringValue(f, i)?.let { JsonPrimitive(it) }
        }
    }

    /**
     * Yanıtlanmış soruyu tek satırda özetler: "Başlık: Seçenek etiketi · ...". [fields] bilinmiyorsa (ör. soru
     * uygulama kapalıyken yanıtlandı) yalnızca değerler yazılır.
     */
    fun summarize(fields: List<FormField>, answer: JsonObject?): String? {
        answer ?: return null
        val byKey = fields.associateBy { it.key }
        val parts = answer.entries.mapNotNull { (key, v) ->
            val f = byKey[key]
            if (f?.type == "external") return@mapNotNull null
            val label: (String) -> String = { raw -> f?.options?.firstOrNull { it.value == raw }?.label ?: raw }
            val text = when (v) {
                is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString(", ", transform = label)
                is JsonPrimitive -> when (v.booleanOrNull.takeIf { !v.isString }) {
                    true -> "✓"
                    false -> "✗"
                    null -> v.contentOrNull?.let(label).orEmpty()
                }
                else -> ""
            }
            text.takeIf { it.isNotBlank() }
        }
        return parts.joinToString(" · ").ifBlank { null }
    }

    // ---- iç ----------------------------------------------------------------------------------------

    private fun count(f: FormField, i: FieldInput): Int = multiValues(f, i).size

    private fun multiValues(f: FormField, i: FieldInput): List<String> {
        val custom = i.text.trim().takeIf { it.isNotEmpty() && f.allowsCustom() }
        return (i.selected + listOfNotNull(custom)).distinct()
    }

    private fun stringValue(f: FormField, i: FieldInput): String? {
        i.selected.firstOrNull()?.let { return it }
        if (!f.allowsCustom()) return null
        return i.text.trim().ifEmpty { null }
    }

    /** OpenCode: başvurulan alan yanıtlanmamışsa koşul her iki işleç için de yanlıştır; dizide herhangi bir öğe eşleşirse tutar. */
    private fun matches(w: FormWhen, value: JsonElement?): Boolean {
        value ?: return false
        val expected = w.value as? JsonPrimitive ?: return false
        val hit = when (value) {
            is JsonArray -> value.any { (it as? JsonPrimitive)?.let { p -> same(p, expected) } == true }
            is JsonPrimitive -> same(value, expected)
            else -> false
        }
        return if (w.op == "neq") !hit else hit
    }

    private fun same(a: JsonPrimitive, b: JsonPrimitive): Boolean = when {
        a.isString || b.isString -> a.isString && b.isString && a.content == b.content
        a.booleanOrNull != null || b.booleanOrNull != null -> a.booleanOrNull == b.booleanOrNull
        else -> a.doubleOrNull != null && a.doubleOrNull == b.doubleOrNull
    }

    private fun parseNumber(t: String): Double? =
        t.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun JsonElement?.finite(): Double? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

    private fun formatNumber(v: Double): String = if (v == Math.floor(v) && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
}
