package com.gencode.app.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppModeTest {

    @Test
    fun fromKey_roundTripsEveryMode() {
        AppMode.entries.forEach { assertEquals(it, AppMode.fromKey(it.key)) }
    }

    @Test
    fun fromKey_returnsNullForUnknownOrMissing() {
        assertNull(AppMode.fromKey(null))
        assertNull(AppMode.fromKey(""))
        assertNull(AppMode.fromKey("tablet"))
    }
}
