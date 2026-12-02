package com.gencode.app.core.settings

import java.util.Base64
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue

class TokenGeneratorTest {
    @Test
    fun token_decodesTo32Bytes() {
        val token = TokenGenerator.generate()
        assertEquals(43, token.length) // 32 bayt → dolgusuz Base64 = 43 karakter
        assertEquals(32, Base64.getUrlDecoder().decode(token).size)
        assertTrue(token.all { it.isLetterOrDigit() || it == '-' || it == '_' })
    }

    @Test
    fun tokens_areUnique() {
        assertEquals(1_000, List(1_000) { TokenGenerator.generate() }.toSet().size)
        assertNotEquals(TokenGenerator.generate(), TokenGenerator.generate())
    }
}
