package com.gencode.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gencode.app.ui.theme.LocalDarkTheme
import com.gencode.app.ui.theme.PillShape
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/*
 * Haze (github.com/chrisbanes/haze, Apache-2.0) tabanlı cam yüzeyler (docs/TASARIM_PLANI.md §4).
 *
 * Kullanım: kaydırılan içerik `Modifier.glassSource(state)` alır; onun KARDEŞİ olarak üstte duran
 * çubuk [GlassSurface] ile çizilir. Kaynak ve cam iç içe olmamalıdır (cam kendini yakalamasın).
 */

/** Ayarlar → Görünüm → Cam efekti. Kapalıyken cam yüzeyler düz, hafif saydam renge döner. */
val LocalGlassEnabled = staticCompositionLocalOf { true }

@Composable
fun rememberGlassState(): HazeState = rememberHazeState()

/** Bu içeriği cam yüzeylerin bulanıklaştıracağı kaynak olarak işaretler. */
fun Modifier.glassSource(state: HazeState): Modifier = hazeSource(state)

/**
 * Buzlu cam panel: altındaki [state] kaynağını 24 dp bulanıklaştırır, AMOLED'e uygun koyu bir ton ve
 * ince bir üst ışık kenarı ekler. [state] null ya da cam kapalıysa düz `surfaceContainer` çizer.
 */
@Composable
fun GlassSurface(
    state: HazeState?,
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    tintAlpha: Float = 0.72f,
    border: Boolean = true,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable BoxScope.() -> Unit,
) {
    val glass = LocalGlassEnabled.current && state != null
    val fallback = MaterialTheme.colorScheme.surfaceContainer
    val dark = LocalDarkTheme.current
    // Koyu temada siyah, açık temada beyaz buzlu cam.
    val base = if (dark) Color.Black else Color.White
    val style = remember(tintAlpha, dark) {
        HazeBlurStyle {
            blurRadius(24.dp)
            noiseFactor(0.04f)
            backgroundColor(base)
            colorEffects(listOf(HazeColorEffect.tint(base.copy(alpha = tintAlpha))))
        }
    }
    val surface = if (glass && state != null) {
        Modifier.hazeBlur(input = HazeInput.Sources(state), style = style)
    } else {
        Modifier.background(fallback.copy(alpha = 0.97f))
    }
    val edge = if (border) Modifier.border(1.dp, if (dark) GlassEdge else GlassEdgeLight, shape) else Modifier
    Box(modifier.clip(shape).then(surface).then(edge)) {
        CompositionLocalProvider(LocalContentColor provides contentColor) { content() }
    }
}

/** Camın kenarındaki ışık: üstte belirgin, altta kaybolan ince beyaz çizgi. */
private val GlassEdge = Brush.verticalGradient(
    listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f)),
)

/** Açık temada aynı kenar, koyu ince çizgi olarak. */
private val GlassEdgeLight = Brush.verticalGradient(
    listOf(Color.Black.copy(alpha = 0.10f), Color.Black.copy(alpha = 0.04f)),
)

/**
 * Yüzen, hap biçimli cam alt sekme çubuğu (Material NavigationBar yerine). Ekran genişliğine yayılır;
 * öğeler [GlassNavItem] ile eklenir ve eşit genişlikte paylaşılır.
 */
@Composable
fun GlassNavigationBar(
    state: HazeState?,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    GlassSurface(
        state = state,
        shape = PillShape,
        tintAlpha = 0.6f,
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().height(72.dp).padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/** Simge üstte, etiket altta; seçili öğe hücresini dolduran iris hap içinde. */
@Composable
fun RowScope.GlassNavItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val tint = if (selected) colors.onPrimary else colors.onSurfaceVariant
    Column(
        modifier
            .weight(1f)
            .fillMaxHeight()
            .clip(PillShape)
            .background(if (selected) colors.primary else Color.Transparent)
            .selectable(selected = selected, onClick = onClick, role = Role.Tab),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        Text(
            label,
            color = tint,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Siyah zeminde düz, ince kenarlı yuvarlak kart (gölge yerine 1 px çizgi). */
@Composable
fun AmoledCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    shape: Shape = MaterialTheme.shapes.large,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier
            .clip(shape)
            .background(colors.surfaceContainerLow)
            .border(1.dp, colors.outlineVariant, shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        content = content,
    )
}

/**
 * Material `Card` yerine: AMOLED'de gölge görünmediğinden düz koyu yüzey + 1 px ince kenar.
 * Şekil temadaki `medium` (20 dp) yerine daha yumuşak `large` (28 dp).
 */
@Composable
fun GenCard(
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    androidx.compose.material3.OutlinedCard(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        colors = androidx.compose.material3.CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        content = content,
    )
}
