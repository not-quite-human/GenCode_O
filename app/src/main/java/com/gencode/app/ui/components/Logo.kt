package com.gencode.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.ui.theme.LocalDarkTheme

/**
 * Uygulama içi logo: launcher ikonunun ön planı (kalın köşeli "O" çerçeve, "G" ve kod satırları) koyu,
 * yuvarlak köşeli bir kare içinde; launcher ikonuyla aynı düz tarz. Adaptif ikonun 66dp güvenli bölgesi
 * 108dp alanın içinde olduğundan çizim 1.5x büyütülür; çerçeve kenarlardan taşmaz.
 * Açık temada renkler ters çevrilir: beyaz kare içinde koyu çizgili logo.
 */
@Composable
fun GenCodeLogo(modifier: Modifier = Modifier) {
    val dark = LocalDarkTheme.current
    val shape = RoundedCornerShape(percent = 28)
    Box(
        modifier
            .clip(shape)
            .background(if (dark) Color(0xFF141414) else Color.White)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
    ) {
        Image(
            painter = painterResource(if (dark) R.drawable.ic_launcher_foreground else R.drawable.ic_launcher_foreground_light),
            contentDescription = null,
            modifier = Modifier.fillMaxSize().scale(1.5f),
        )
    }
}
