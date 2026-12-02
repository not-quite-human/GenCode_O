package com.gencode.app.server.termux

/** Kabuk (bash) için güvenli tek tırnaklama. Parola, yol gibi serbest metinler bununla geçirilir. */
internal object ShellQuote {
    fun single(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
