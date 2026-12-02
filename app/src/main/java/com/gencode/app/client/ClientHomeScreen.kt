package com.gencode.app.client

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.gencode.app.R
import com.gencode.app.ui.components.ModePlaceholderScreen

/**
 * KUMANDA modu (telefon) — placeholder.
 *
 * Sonraki adımlar: QR ile sunucu eşleştirme, Tailscale IP'sine bağlanma,
 * Sohbet / Dosyalar / Modeller ekranları (alt gezinme çubuğu).
 */
@Composable
fun ClientHomeScreen(onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    ModePlaceholderScreen(
        title = R.string.client_title,
        message = R.string.client_placeholder,
        onOpenSettings = onOpenSettings,
        modifier = modifier,
    )
}
