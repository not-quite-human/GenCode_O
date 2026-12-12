package com.gencode.app.ui.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import com.gencode.app.ui.components.LocalAnimationsEnabled
import com.gencode.app.ui.components.LocalGlassEnabled
import com.gencode.app.ui.components.StaticPressIndication

/**
 * Koyu, tek renkli (siyah-beyaz-gri) AMOLED renk şeması (docs/TASARIM_PLANI.md §2). Varsayılan tema budur.
 * Material You dinamik renkleri bilerek yok: renkler logoyla aynı tek renkli dilde kalsın.
 */
private val GenCodeAmoledColorScheme = darkColorScheme(
    // Tek renkli tema (logoyla uyumlu): vurgular beyaz ve gri; renk yalnızca uyarı/hata gibi anlam taşıyan yerlerde.
    primary = Chalk,
    onPrimary = OnChalk,
    primaryContainer = ChalkContainer,
    onPrimaryContainer = OnChalkContainer,
    inversePrimary = ChalkDeep,
    secondary = Ash,
    onSecondary = OnAsh,
    secondaryContainer = AshContainer,
    onSecondaryContainer = OnAshContainer,
    tertiary = Amber,
    onTertiary = OnAmber,
    tertiaryContainer = AmberContainer,
    onTertiaryContainer = OnAmberContainer,
    error = Rose,
    onError = OnRose,
    errorContainer = RoseContainer,
    onErrorContainer = OnRoseContainer,
    background = AmoledBlack,
    onBackground = TextPrimary,
    surface = AmoledBlack,
    onSurface = TextPrimary,
    surfaceVariant = Surface3,
    onSurfaceVariant = TextSecondary,
    // Tonal yükseklik mor değil nötr griye kaysın.
    surfaceTint = TextSecondary,
    inverseSurface = TextPrimary,
    inverseOnSurface = Surface1,
    outline = Outline,
    outlineVariant = Hairline,
    scrim = AmoledBlack,
    surfaceBright = Surface5,
    surfaceDim = AmoledBlack,
    surfaceContainerLowest = Surface0,
    surfaceContainerLow = Surface1,
    surfaceContainer = Surface2,
    surfaceContainerHigh = Surface3,
    surfaceContainerHighest = Surface4,
)

/** Açık tema: AMOLED şemasının tersi (beyaz zemin, açık gri yüzeyler, neredeyse siyah vurgu). */
private val GenCodeLightColorScheme = lightColorScheme(
    primary = Ink,
    onPrimary = OnInk,
    primaryContainer = InkContainer,
    onPrimaryContainer = OnInkContainer,
    inversePrimary = Chalk,
    secondary = Graphite,
    onSecondary = OnGraphite,
    secondaryContainer = GraphiteContainer,
    onSecondaryContainer = OnGraphiteContainer,
    tertiary = AmberDark,
    onTertiary = PaperWhite,
    tertiaryContainer = AmberLightContainer,
    onTertiaryContainer = OnAmberLightContainer,
    error = RoseDark,
    onError = PaperWhite,
    errorContainer = RoseLightContainer,
    onErrorContainer = OnRoseLightContainer,
    background = PaperWhite,
    onBackground = LightTextPrimary,
    surface = PaperWhite,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurface3,
    onSurfaceVariant = LightTextSecondary,
    surfaceTint = LightTextSecondary,
    inverseSurface = LightTextPrimary,
    inverseOnSurface = LightSurface1,
    outline = LightOutline,
    outlineVariant = LightHairline,
    scrim = AmoledBlack,
    surfaceBright = PaperWhite,
    surfaceDim = LightSurface4,
    surfaceContainerLowest = PaperWhite,
    surfaceContainerLow = LightSurface1,
    surfaceContainer = LightSurface2,
    surfaceContainerHigh = LightSurface3,
    surfaceContainerHighest = LightSurface4,
)

/** Etkin tema koyu mu (logo, cam tonu, kod renklendirmesi gibi şemada olmayan renkler buna bakar). */
val LocalDarkTheme = staticCompositionLocalOf { true }

/** Renk şemasında olmayan, temaya göre değişen anlamlı renkler (diff ekleme/silme). */
object GenCodeColors {
    val added: Color
        @Composable @ReadOnlyComposable
        get() = if (LocalDarkTheme.current) Mint else MintDark

    val removed: Color
        @Composable @ReadOnlyComposable
        get() = if (LocalDarkTheme.current) Rose else RoseDark
}

/**
 * @param darkTheme true iken AMOLED (koyu), false iken açık şema.
 * @param animationsEnabled false iken (varsayılan) ripple ve geçiş animasyonları kapalıdır; basılan öğede
 *  yalnızca animasyonsuz sabit bir vurgu çizilir (docs/TASARIM_PLANI.md §5).
 * @param glassEnabled false iken Haze cam yüzeyleri düz yarı saydam renge döner.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GenCodeTheme(
    darkTheme: Boolean = true,
    animationsEnabled: Boolean = false,
    glassEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) GenCodeAmoledColorScheme else GenCodeLightColorScheme,
        shapes = GenCodeShapes,
        typography = GenCodeTypography,
    ) {
        if (animationsEnabled) {
            CompositionLocalProvider(
                LocalDarkTheme provides darkTheme,
                LocalAnimationsEnabled provides true,
                LocalGlassEnabled provides glassEnabled,
                content = content,
            )
        } else {
            CompositionLocalProvider(
                LocalDarkTheme provides darkTheme,
                LocalAnimationsEnabled provides false,
                LocalGlassEnabled provides glassEnabled,
                // Material bileşenlerindeki dalga (ripple) animasyonu kapalı.
                LocalRippleConfiguration provides null,
                // Foundation `clickable` öğeleri: animasyonsuz, sabit basılı vurgusu.
                LocalIndication provides StaticPressIndication((if (darkTheme) Color.White else Color.Black).copy(alpha = 0.08f)),
                content = content,
            )
        }
    }
}
