package com.gencode.app.server.models

/** Kota / hız sınırı hatasının türü. */
enum class QuotaKind(val wire: String) {
    /** Günlük / aylık ücretsiz kota bitti; OpenCode bunu yeniden DENEMEZ. */
    QUOTA("quota"),

    /** Hız sınırı (dakikalık istek / token); OpenCode bunu birkaç kez kendisi yeniden dener. */
    RATE_LIMIT("rate_limit"),
}

/** Tanınan bir kota hatası. [retryAfterMs] sağlayıcının bildirdiği bekleme (yoksa null). */
data class QuotaHit(
    val kind: QuotaKind,
    val message: String,
    val status: Int? = null,
    val retryAfterMs: Long? = null,
)

/**
 * OpenCode'un oturum hatalarından kota / rate-limit olanları ayırt eder.
 *
 * Gerçek biçim (OpenCode `packages/protocol/openapi.json` → `Session.StructuredError`):
 * `{type, message, status?, retryAfterMs?, response?: {body}}`. `type` değerleri OpenCode'un
 * `packages/core/src/session/to-session-error.ts` dosyasından alınmıştır:
 *
 * | type                                  | Anlamı                                   | OpenCode yeniden dener mi |
 * |---------------------------------------|------------------------------------------|---------------------------|
 * | `provider.rate-limit`                 | HTTP 429 / `rate_limit` kodlu hata       | evet (~10 kez, ~84 sn)    |
 * | `provider.quota`                      | HTTP 402, 429 + "quota", `insufficient_quota` | hayır                |
 * | `provider.free-limit`                 | OpenCode Zen ücretsiz kullanım sınırı    | hayır                     |
 * | `provider.go-limit`                   | OpenCode Go 5 saatlik/haftalık sınır     | hayır                     |
 * | `provider.chatgpt-limit` (+ workspace)| ChatGPT planı kullanım sınırı            | hayır                     |
 * | `provider.budget-limit`, `provider.model-budget-limit` | çalışma alanı harcama sınırı | hayır          |
 *
 * Bilinmeyen `type` gelirse (OpenCode sürümü değişirse) HTTP durumu (429/402) ve metindeki
 * "quota", "rate limit", "resource exhausted", "too many requests" gibi ifadelerle yedek tanıma yapılır.
 * Kimlik doğrulama (`provider.auth`), içerik filtresi vb. hatalar kota SAYILMAZ: geçiş onları çözmez.
 */
object QuotaDetector {

    private val QUOTA_TYPES = setOf(
        "provider.quota",
        "provider.free-limit",
        "provider.go-limit",
        "provider.chatgpt-limit",
        "provider.chatgpt-workspace-limit",
        "provider.budget-limit",
        "provider.model-budget-limit",
    )
    private const val RATE_LIMIT_TYPE = "provider.rate-limit"

    /** Kesinlikle kota olmayan türler: metin "quota" geçse bile geçiş yapılmaz. */
    private val NEVER = setOf(
        "provider.auth",
        "provider.content-filter",
        "provider.invalid-request",
        "provider.no-route",
        "provider.unsupported-operation",
        "permission.rejected",
        "tool.execution",
    )

    private val QUOTA_TEXT = Regex(
        "quota|resource[ _-]?exhausted|insufficient[ _-]?(quota|credits?|balance)|usage[ _-]?limit|" +
            "free[ _-]?(tier|usage)[^.]{0,40}(limit|exceeded)|credits?[ _-]?(exhausted|exceeded)|kota",
        RegexOption.IGNORE_CASE,
    )
    private val RATE_TEXT = Regex(
        "rate[ _-]?limit|too[ _-]?many[ _-]?requests|throttl|\\b429\\b",
        RegexOption.IGNORE_CASE,
    )

    fun classify(kind: String?, message: String?, status: Int? = null, retryAfterMs: Long? = null): QuotaHit? {
        val text = message.orEmpty()
        if (kind != null && kind in NEVER) return null
        val k = when {
            kind != null && kind in QUOTA_TYPES -> QuotaKind.QUOTA
            kind == RATE_LIMIT_TYPE -> if (QUOTA_TEXT.containsMatchIn(text)) QuotaKind.QUOTA else QuotaKind.RATE_LIMIT
            status == 402 -> QuotaKind.QUOTA
            status == 429 -> if (QUOTA_TEXT.containsMatchIn(text)) QuotaKind.QUOTA else QuotaKind.RATE_LIMIT
            QUOTA_TEXT.containsMatchIn(text) -> QuotaKind.QUOTA
            RATE_TEXT.containsMatchIn(text) -> QuotaKind.RATE_LIMIT
            else -> return null
        }
        return QuotaHit(k, text.ifBlank { kind ?: "kota hatası" }, status, retryAfterMs?.takeIf { it > 0 })
    }
}
