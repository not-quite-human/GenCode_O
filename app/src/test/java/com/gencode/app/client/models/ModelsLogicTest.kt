package com.gencode.app.client.models

import com.gencode.app.client.models.data.ModelsLogic
import com.gencode.app.core.api.AvailableModel
import com.gencode.app.core.api.ModelEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelsLogicTest {
    private val a = ModelEntry("google", "gemini-2.5-flash")
    private val b = ModelEntry("openrouter", "x:free")
    private val c = ModelEntry("groq", "llama")

    @Test
    fun moveReordersAndIgnoresInvalidPositions() {
        assertEquals(listOf(b, c, a), ModelsLogic.move(listOf(a, b, c), 0, 2))
        assertEquals(listOf(c, a, b), ModelsLogic.move(listOf(a, b, c), 2, 0))
        assertEquals(listOf(a, b, c), ModelsLogic.move(listOf(a, b, c), -1, 0))
        assertEquals(listOf(a, b, c), ModelsLogic.move(listOf(a, b, c), 1, 1))
    }

    @Test
    fun addSkipsDuplicatesAndRemoveByModel() {
        assertEquals(listOf(a, b), ModelsLogic.add(listOf(a, b), a.copy(label = "başka ad")))
        assertEquals(listOf(a, b, c), ModelsLogic.add(listOf(a, b), c))
        assertEquals(listOf(a, c), ModelsLogic.remove(listOf(a, b, c), b))
    }

    @Test
    fun addableHidesListedAndFilters() {
        val available = listOf(
            AvailableModel("groq", "llama", "Llama 3.3", "Groq"),
            AvailableModel("google", "gemini-2.5-flash", "Gemini Flash", "Google"),
            AvailableModel("google", "gemini-2.5-pro", "Gemini Pro", "Google"),
        )
        val out = ModelsLogic.addable(available, listOf(a), "")
        assertEquals(listOf("gemini-2.5-pro", "llama"), out.map { it.modelId })
        assertEquals(listOf("llama"), ModelsLogic.addable(available, listOf(a), "groq").map { it.modelId })
    }

    @Test
    fun parseManual() {
        assertEquals(ModelEntry("openrouter", "meta-llama/llama-4:free"), ModelsLogic.parseManual(" openrouter/meta-llama/llama-4:free "))
        assertEquals(ModelEntry("openai", "gpt-6", "high"), ModelsLogic.parseManual("openai/gpt-6#high"))
        assertNull(ModelsLogic.parseManual("gemini"))
        assertNull(ModelsLogic.parseManual("/x"))
        assertNull(ModelsLogic.parseManual("google/"))
        assertNull(ModelsLogic.parseManual("goo gle/x"))
    }
}
