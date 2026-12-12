package com.gencode.app.core.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * OpenCode'un yapay zekânın kullanıcıya sorduğu "soru" mekanizması (OpenCode adıyla *form*).
 * Bir form, tek tek [FormField]'lardan oluşur: seçenekli (tek/çoklu seçim), serbest metin, sayı, evet/hayır.
 */
@Serializable
data class FormOption(
    val value: String,
    val label: String,
    val description: String? = null,
)

/** Alanın yalnızca başka bir alanın değerine göre görünmesi için koşul (`eq` / `neq`). */
@Serializable
data class FormWhen(
    val key: String,
    val op: String = "eq",
    val value: JsonElement? = null,
)

@Serializable
data class FormField(
    val key: String,
    /** `string`, `number`, `integer`, `boolean`, `multiselect` ya da `external`. */
    val type: String,
    val title: String? = null,
    val description: String? = null,
    val required: Boolean = false,
    val hidden: Boolean = false,
    val placeholder: String? = null,
    val options: List<FormOption> = emptyList(),
    /** true: seçeneklerin yanında serbest metin de yazılabilir. */
    val custom: Boolean = false,
    val default: JsonElement? = null,
    val minItems: Int? = null,
    val maxItems: Int? = null,
    /** `string` alanı için en az / en çok karakter. */
    val minLength: Int? = null,
    val maxLength: Int? = null,
    /** `number` / `integer` sınırları; OpenCode `"Infinity"` gibi metin de gönderebildiği için ham tutulur. */
    val minimum: JsonElement? = null,
    val maximum: JsonElement? = null,
    /** `external` alanı: kullanıcının açması gereken adres. */
    val url: String? = null,
    val `when`: List<FormWhen> = emptyList(),
)

/** `POST /api/forms/{id}`: formu yanıtla ([answer]) ya da vazgeç ([cancel]). */
@Serializable
data class FormReplyRequest(
    val answer: JsonObject? = null,
    val cancel: Boolean = false,
    /** İsteğe bağlı ipucu: sunucu formu kendi bulamazsa bunu kullanır. */
    val sessionId: String? = null,
)

@Serializable
data class FormReplyResponse(
    val formId: String,
    val sessionId: String,
    val cancelled: Boolean = false,
)

/** `POST /api/credentials`: bir sağlayıcı için API anahtarını OpenCode'a kaydeder. */
@Serializable
data class SaveCredentialRequest(
    val providerId: String,
    val apiKey: String,
    val label: String? = null,
)

@Serializable
data class SaveCredentialResponse(
    val providerId: String,
    val integrationId: String,
)

/** `GET /api/providers`: OpenCode'un tanıdığı sağlayıcılar (API anahtarı girmek için). */
@Serializable
data class ProviderInfo(
    val id: String,
    val name: String,
)

@Serializable
data class ProviderListResponse(val providers: List<ProviderInfo>)
