package com.gencode.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Köşeli yüzey yok (docs/TASARIM_PLANI.md §3). Material bileşenleri şekillerini buradan alır:
 * yazı alanı/menü small, kart medium, çekmece/alt sayfa large, diyalog extraLarge.
 */
val GenCodeShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/** Hap (pill) şekli: düğmeler, rozetler, sekme göstergesi. */
val PillShape = RoundedCornerShape(percent = 50)

/** Sohbet baloncukları: konuşan tarafa bakan köşe biraz daha az yuvarlak, ama hiçbir köşe sivri değil. */
val UserBubbleShape = RoundedCornerShape(topStart = 22.dp, topEnd = 8.dp, bottomEnd = 22.dp, bottomStart = 22.dp)
val AssistantBubbleShape = RoundedCornerShape(topStart = 8.dp, topEnd = 22.dp, bottomEnd = 22.dp, bottomStart = 22.dp)
