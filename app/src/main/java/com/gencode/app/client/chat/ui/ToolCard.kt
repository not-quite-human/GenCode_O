package com.gencode.app.client.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gencode.app.R
import com.gencode.app.ui.components.MotionVisibility
import com.gencode.app.client.chat.data.Diffs
import com.gencode.app.client.chat.data.ToolItem
import com.gencode.app.client.chat.data.ToolKind
import com.gencode.app.client.chat.data.ToolPresentation
import com.gencode.app.client.chat.data.ToolStatus

private const val MAX_TEXT_CHARS = 4_000

/** Araç çağrısı (dosya okuma/yazma, komut vb.) için katlanabilir kart. Değişiklik varsa diff gösterir. */
@Composable
fun ToolCard(item: ToolItem, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
    val view = remember(item.name, item.input, item.output) { ToolPresentation.from(item.name, item.input, item.output) }
    val stats = remember(view.diff) { view.diff?.let(Diffs::counts) }
    val failed = item.status == ToolStatus.FAILED

    OutlinedCard(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (failed) MaterialTheme.colorScheme.error.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant,
        ),
        colors = CardDefaults.outlinedCardColors(
            containerColor = if (failed) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(kindIcon(view.kind), contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text(
                        text = view.label.ifBlank { stringResource(R.string.chat_tool_default_name) },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    view.summary?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                stats?.let { (added, removed) ->
                    Text(
                        stringResource(R.string.chat_diff_stats, added, removed),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusBadge(item.status)
                Icon(
                    if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = stringResource(if (expanded) R.string.chat_collapse else R.string.chat_expand),
                    modifier = Modifier.size(20.dp),
                )
            }

            MotionVisibility(expanded) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        view.diff != null -> DiffView(view.diff)
                        view.details != null -> Text(
                            view.details,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        view.command != null -> {
                            Label(stringResource(R.string.chat_tool_command))
                            MonoBlock(view.command)
                        }
                        item.input.isNotEmpty() -> {
                            Label(stringResource(R.string.chat_tool_input))
                            MonoBlock(item.input.toString())
                        }
                    }
                    // Diff gösterilen araçlarda çıktı genelde gürültüdür; hata varsa yine de göster.
                    val showOutput = !item.output.isNullOrBlank() && (view.diff == null || failed)
                    if (showOutput) {
                        Label(stringResource(R.string.chat_tool_output))
                        MonoBlock(item.output.orEmpty())
                        if (item.outputTruncated) {
                            Text(
                                stringResource(R.string.chat_output_truncated),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    item.error?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(status: ToolStatus) {
    when (status) {
        ToolStatus.PREPARING, ToolStatus.RUNNING ->
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        ToolStatus.SUCCESS -> Icon(Icons.Filled.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.secondary)
        ToolStatus.FAILED -> Icon(Icons.Filled.Warning, stringResource(R.string.chat_tool_failed), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
        ToolStatus.INTERRUPTED -> Icon(Icons.Filled.Warning, stringResource(R.string.chat_tool_interrupted), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Seçilebilir, yatay/dikey kayan tek biçimli metin kutusu. Çok uzun metin kesilir. */
@Composable
fun MonoBlock(text: String, modifier: Modifier = Modifier) {
    val shown = if (text.length > MAX_TEXT_CHARS) text.take(MAX_TEXT_CHARS) + "\n…" else text
    Box(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(14.dp))
            .heightIn(max = 240.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        SelectionContainer {
            Text(
                shown,
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(8.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp),
                softWrap = false,
            )
        }
    }
}

private fun kindIcon(kind: ToolKind): ImageVector = when (kind) {
    ToolKind.READ -> Icons.Filled.Info
    ToolKind.WRITE -> Icons.Filled.Create
    ToolKind.EDIT -> Icons.Filled.Edit
    ToolKind.SHELL -> Icons.Filled.Build
    ToolKind.SEARCH -> Icons.Filled.Search
    ToolKind.QUESTION -> Icons.Filled.Info
    ToolKind.OTHER -> Icons.Filled.Build
}
