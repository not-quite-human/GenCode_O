package com.gencode.app.client.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gencode.app.R
import com.gencode.app.client.chat.data.DiffLine
import com.gencode.app.client.chat.data.DiffLineType

// Eklenen = nane, silinen = gül; açık temada koyulaştırılmış tonlar (ui/theme/Theme.kt GenCodeColors).

/**
 * Diff görünümü: eklenen satırlar yeşil, silinenler kırmızı. Uzun satırlar yatay kayar.
 * LazyColumn öğesi içinde kullanıldığı için düz Column'dur; [maxLines]'ten uzun diff kesilir.
 */
@Composable
fun DiffView(lines: List<DiffLine>, modifier: Modifier = Modifier, maxLines: Int = 250) {
    val shown = remember(lines, maxLines) { if (lines.size > maxLines) lines.take(maxLines) else lines }
    val gutterWidth = remember(shown) {
        val maxNo = shown.maxOfOrNull { maxOf(it.oldNo ?: 0, it.newNo ?: 0) } ?: 0
        maxOf(2, maxNo.toString().length)
    }
    val addedFg = com.gencode.app.ui.theme.GenCodeColors.added
    val removedFg = com.gencode.app.ui.theme.GenCodeColors.removed
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp)

    BoxWithConstraints(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        val viewport = maxWidth
        SelectionContainer {
            Column(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .widthIn(min = viewport)
                    .width(IntrinsicSize.Max),
            ) {
                shown.forEach { line ->
                    val (bg, fg, marker) = when (line.type) {
                        DiffLineType.ADDED -> Triple(addedFg.copy(alpha = 0.14f), addedFg, "+")
                        DiffLineType.REMOVED -> Triple(removedFg.copy(alpha = 0.14f), removedFg, "−")
                        DiffLineType.CONTEXT -> Triple(Color.Transparent, MaterialTheme.colorScheme.onSurface, " ")
                        DiffLineType.HUNK, DiffLineType.META ->
                            Triple(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f), MaterialTheme.colorScheme.primary, " ")
                    }
                    val isCode = line.type == DiffLineType.ADDED || line.type == DiffLineType.REMOVED || line.type == DiffLineType.CONTEXT
                    Row(Modifier.fillMaxWidth().background(bg).padding(horizontal = 8.dp)) {
                        if (isCode) {
                            Text(
                                text = (line.newNo ?: line.oldNo)?.toString().orEmpty().padStart(gutterWidth),
                                style = mono,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                maxLines = 1,
                                softWrap = false,
                            )
                            Text(" $marker ", style = mono, color = fg, maxLines = 1, softWrap = false)
                        }
                        Text(
                            text = line.text.ifEmpty { " " },
                            style = mono,
                            color = if (isCode) MaterialTheme.colorScheme.onSurface else fg,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                        )
                    }
                }
                if (lines.size > shown.size) {
                    Text(
                        stringResource(R.string.chat_diff_more, lines.size - shown.size),
                        style = mono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }
}
