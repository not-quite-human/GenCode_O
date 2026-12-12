package com.gencode.app.server.models

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuotaDetectorTest {

    @Test
    fun openCodeErrorTypes() {
        assertEquals(QuotaKind.QUOTA, QuotaDetector.classify("provider.quota", "quota", 429)?.kind)
        assertEquals(QuotaKind.QUOTA, QuotaDetector.classify("provider.free-limit", "Free usage limit reached.")?.kind)
        assertEquals(QuotaKind.QUOTA, QuotaDetector.classify("provider.go-limit", "limit")?.kind)
        assertEquals(QuotaKind.RATE_LIMIT, QuotaDetector.classify("provider.rate-limit", "Rate limit reached", 429)?.kind)
        // Gemini'nin günlük kotası bazen hız sınırı koduyla gelir: metin "quota" diyorsa kota say.
        assertEquals(
            QuotaKind.QUOTA,
            QuotaDetector.classify("provider.rate-limit", "Quota exceeded for metric generate_content_free_tier_requests", 429)?.kind,
        )
    }

    @Test
    fun fallbackOnStatusAndText() {
        assertEquals(QuotaKind.RATE_LIMIT, QuotaDetector.classify("unknown", "Too Many Requests", 429)?.kind)
        assertEquals(QuotaKind.QUOTA, QuotaDetector.classify(null, "payment required", 402)?.kind)
        assertEquals(QuotaKind.QUOTA, QuotaDetector.classify("unknown", "RESOURCE_EXHAUSTED: daily limit")?.kind)
        assertEquals(QuotaKind.RATE_LIMIT, QuotaDetector.classify("provider.unknown", "rate_limit_exceeded")?.kind)
    }

    @Test
    fun retryAfterIsKept() {
        assertEquals(30_000L, QuotaDetector.classify("provider.rate-limit", "x", 429, 30_000)?.retryAfterMs)
        assertNull(QuotaDetector.classify("provider.rate-limit", "x", 429, 0)?.retryAfterMs)
    }

    @Test
    fun otherErrorsAreNotQuota() {
        assertNull(QuotaDetector.classify("provider.auth", "insufficient quota for this key", 401))
        assertNull(QuotaDetector.classify("provider.content-filter", "blocked"))
        assertNull(QuotaDetector.classify("unknown", "boom", 500))
        assertNull(QuotaDetector.classify("tool.execution", "rate limit in script output"))
    }
}

class ProviderNamesTest {

    @Test
    fun dativeFollowsPronunciation() {
        assertEquals("OpenRouter'a", ProviderNames.dative("OpenRouter"))
        assertEquals("Gemini'ye", ProviderNames.dative("Gemini"))
        assertEquals("Groq'a", ProviderNames.dative("Groq"))
        assertEquals("OpenCode Zen'e", ProviderNames.dative("OpenCode Zen"))
        assertEquals("Kimi'ye", ProviderNames.dative("Kimi"))
        assertEquals("Qwen'e", ProviderNames.dative("Qwen"))
        assertEquals("Moonshot'a", ProviderNames.dative("Moonshot"))
    }

    @Test
    fun knownProviderNames() {
        assertEquals("Gemini", ProviderNames.displayName("google"))
        assertEquals("OpenCode Zen", ProviderNames.displayName("opencode"))
        assertEquals("acme", ProviderNames.displayName("acme"))
        assertEquals("Acme AI", ProviderNames.displayName("acme", "Acme AI"))
    }

    @Test
    fun nextResetIsNextOccurrenceOfHour() {
        val z = ZoneId.of("Europe/Istanbul")
        fun t(d: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, d, h, m).atZone(z).toInstant().toEpochMilli()
        assertEquals(t(5, 3), ProviderManager.nextReset(t(4, 14), 3, z))
        assertEquals(t(4, 3), ProviderManager.nextReset(t(4, 1, 30), 3, z))
        assertEquals(t(5, 3), ProviderManager.nextReset(t(4, 3), 3, z))
    }

    @Test
    fun formatTimeIsRelative() {
        val z = ZoneId.of("Europe/Istanbul")
        fun t(d: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, d, h, m).atZone(z).toInstant().toEpochMilli()
        assertEquals("bugün 15:30", ProviderNames.formatTime(t(4, 15, 30), t(4, 14), z))
        assertEquals("yarın 03:00", ProviderNames.formatTime(t(5, 3), t(4, 14), z))
        assertEquals("7 Aralık 03:00", ProviderNames.formatTime(t(7, 3), t(4, 14), z))
    }
}
