package com.gencode.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.launch

/**
 * Uygulama genelinde animasyon anahtarı (Ayarlar → Görünüm → Animasyonlar). Varsayılan kapalı:
 * ekran geçişleri, aç/kapa bölümleri ve ripple anında gerçekleşir (docs/TASARIM_PLANI.md §5).
 */
val LocalAnimationsEnabled = staticCompositionLocalOf { false }

/** Geçerli temada animasyonlar açık mı. */
val animationsEnabled: Boolean
    @Composable @ReadOnlyComposable get() = LocalAnimationsEnabled.current

/**
 * [AnimatedVisibility] yerine kullanılır: animasyonlar kapalıyken geçişsiz (anında) aç/kapa.
 */
@Composable
fun MotionVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val animate = LocalAnimationsEnabled.current
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = if (animate) fadeIn() + expandVertically() else EnterTransition.None,
        exit = if (animate) fadeOut() + shrinkVertically() else ExitTransition.None,
    ) {
        content()
    }
}

/**
 * Animasyonsuz basılı vurgusu: parmak bastığı sürece öğenin üstüne sabit, yarı saydam bir katman çizer;
 * solma/dalga yoktur.
 */
class StaticPressIndication(private val color: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        StaticPressNode(interactionSource, color)

    override fun equals(other: Any?): Boolean = other is StaticPressIndication && other.color == color

    override fun hashCode(): Int = color.hashCode()
}

private class StaticPressNode(
    private val interactionSource: InteractionSource,
    private val color: Color,
) : Modifier.Node(), DrawModifierNode {

    private var pressCount = 0

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                val before = pressCount > 0
                when (interaction) {
                    is PressInteraction.Press -> pressCount++
                    is PressInteraction.Release, is PressInteraction.Cancel -> pressCount = (pressCount - 1).coerceAtLeast(0)
                }
                if (before != pressCount > 0) invalidateDraw()
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (pressCount > 0) drawRect(color)
    }
}
