package com.gencode.app.server.models

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Sağlayıcı kimliklerinin okunur adları ve Türkçe mesaj yardımcıları. */
object ProviderNames {

    /** OpenCode / models.dev sağlayıcı kimliği → görünen ad. */
    private val KNOWN = mapOf(
        "google" to "Gemini",
        "openrouter" to "OpenRouter",
        "groq" to "Groq",
        "opencode" to "OpenCode Zen",
        "mistral" to "Mistral",
        "cerebras" to "Cerebras",
        "github-copilot" to "GitHub Copilot",
        "deepseek" to "DeepSeek",
        "anthropic" to "Anthropic",
        "openai" to "OpenAI",
        "xai" to "xAI",
        "ollama" to "Ollama",
        "huggingface" to "Hugging Face",
    )

    /** Okunuşa göre yönelme eki ("-e/-a" hâli); ünlü uyumu yazıma değil söyleyişe bağlı olan adlar. */
    private val DATIVE = mapOf(
        "Gemini" to "Gemini'ye",
        "OpenRouter" to "OpenRouter'a",
        "Groq" to "Groq'a",
        "OpenCode Zen" to "OpenCode Zen'e",
        "Mistral" to "Mistral'e",
        "Cerebras" to "Cerebras'a",
        "GitHub Copilot" to "GitHub Copilot'a",
        "DeepSeek" to "DeepSeek'e",
        "Anthropic" to "Anthropic'e",
        "OpenAI" to "OpenAI'ye",
        "xAI" to "xAI'ye",
        "Ollama" to "Ollama'ya",
        "Hugging Face" to "Hugging Face'e",
    )

    fun displayName(providerId: String, fallback: String? = null): String = KNOWN[providerId] ?: fallback ?: providerId

    /** "OpenRouter" → "OpenRouter'a", "Gemini" → "Gemini'ye". Bilinmeyen adlarda yazımdaki son ünlüye bakılır. */
    fun dative(name: String): String {
        DATIVE[name]?.let { return it }
        val letters = name.lowercase(TR).filter { it.isLetter() }
        val lastVowel = letters.lastOrNull { it in VOWELS } ?: return "$name'e"
        val suffix = if (lastVowel in BACK_VOWELS) "a" else "e"
        val buffer = if (letters.last() in VOWELS) "y" else ""
        return "$name'$buffer$suffix"
    }

    /** Arayüz için kısa zaman: "bugün 14:30", "yarın 03:00", "7 Aralık 03:00". */
    fun formatTime(millis: Long, nowMillis: Long, zone: ZoneId): String {
        val t = Instant.ofEpochMilli(millis).atZone(zone)
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(today, t.toLocalDate())
        val hm = t.format(HM)
        return when (days) {
            0L -> "bugün $hm"
            1L -> "yarın $hm"
            else -> t.format(DAY_MONTH) + " " + hm
        }
    }

    private val TR = Locale.forLanguageTag("tr")
    private val HM = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY_MONTH = DateTimeFormatter.ofPattern("d MMMM", TR)
    private const val VOWELS = "aeıioöuü"
    private const val BACK_VOWELS = "aıou"
}
