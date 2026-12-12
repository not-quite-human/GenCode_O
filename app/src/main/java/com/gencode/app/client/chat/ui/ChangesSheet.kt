package com.gencode.app.client.chat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.client.chat.ChangesState
import com.gencode.app.client.chat.data.Diffs
import com.gencode.app.core.api.DiffScope
import com.gencode.app.core.api.FileChange
import com.gencode.app.ui.theme.GenCodeColors

/**
 * "Değişen dosyalar": yapay zekânın oturumda (ya da son yönergede) değiştirdiği dosyalar. Her satır dokununca
 * renkli diff'e açılır (eklenen yeşil, silinen kırmızı).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangesSheet(
    state: ChangesState,
    onScope: (DiffScope) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.chat_changes_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { onScope(state.scope) }, enabled = !state.loading) {
                    Icon(Icons.Filled.Refresh, stringResource(R.string.chat_refresh))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.scope == DiffScope.SESSION,
                    onClick = { onScope(DiffScope.SESSION) },
                    label = { Text(stringResource(R.string.chat_changes_scope_session)) },
                )
                FilterChip(
                    selected = state.scope == DiffScope.TURN,
                    onClick = { onScope(DiffScope.TURN) },
                    label = { Text(stringResource(R.string.chat_changes_scope_turn)) },
                )
            }
            if (state.files.isNotEmpty()) {
                Text(
                    stringResource(
                        R.string.chat_changes_summary,
                        state.files.size,
                        state.files.sumOf { it.additions },
                        state.files.sumOf { it.deletions },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            }

            Box(Modifier.fillMaxWidth().weight(1f)) {
                when {
                    state.loading && state.files.isEmpty() ->
                        CircularProgressIndicator(Modifier.align(Alignment.Center))
                    state.error != null && state.files.isEmpty() ->
                        CenterNote(stringResource(R.string.chat_changes_error, state.error), Modifier.align(Alignment.Center))
                    state.files.isEmpty() ->
                        CenterNote(stringResource(R.string.chat_changes_empty), Modifier.align(Alignment.Center))
                    else -> LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(state.files, key = { it.path }) { FileChangeRow(it) }
                        item { Box(Modifier.padding(bottom = 24.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CenterNote(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(24.dp),
    )
}

@Composable
private fun FileChangeRow(file: FileChange) {
    var open by rememberSaveable(file.path) { mutableStateOf(false) }
    val lines = remember(file.patch) { Diffs.parseUnified(file.patch) }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val (badge, color) = when (file.status) {
                    "added" -> "A" to GenCodeColors.added
                    "deleted" -> "D" to GenCodeColors.removed
                    else -> "M" to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(badge, color = color, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                Text(
                    file.path,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text("+${file.additions}", color = GenCodeColors.added, style = MaterialTheme.typography.labelMedium)
                Text("−${file.deletions}", color = GenCodeColors.removed, style = MaterialTheme.typography.labelMedium)
                Icon(
                    if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    stringResource(if (open) R.string.chat_collapse else R.string.chat_expand),
                )
            }
            if (open) {
                if (lines.isEmpty()) {
                    CenterNote(stringResource(R.string.chat_changes_no_patch))
                } else {
                    DiffView(lines, Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp), maxLines = 800)
                }
                if (file.truncated) {
                    Text(
                        stringResource(R.string.chat_changes_truncated),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
                    )
                }
            }
        }
    }
}
