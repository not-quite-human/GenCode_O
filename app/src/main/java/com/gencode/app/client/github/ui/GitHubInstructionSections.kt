package com.gencode.app.client.github.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.client.github.GitHubUiState
import com.gencode.app.client.github.data.GhIssue
import com.gencode.app.client.github.data.GhPull
import com.gencode.app.client.github.data.GitHubLogic
import com.gencode.app.client.github.data.GitHubTask
import com.gencode.app.client.github.data.RunState
import com.gencode.app.ui.components.AmoledCard

/** Seçili issue/PR'a `/opencode <talimat>` yorumu atan kart. */
@Composable
internal fun SendInstructionCard(
    ui: GitHubUiState,
    onPick: (Int?) -> Unit,
    onReload: () -> Unit,
    onSend: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    var menu by rememberSaveable { mutableStateOf(false) }
    // Gönderim başarılı olunca alan temizlenir.
    LaunchedEffect(ui.sentVersion) { if (ui.sentVersion > 0) text = "" }
    val target = ui.items.firstOrNull { it.number == ui.target }

    AmoledCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.gh_send_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onReload, enabled = !ui.loadingItems) {
                    if (ui.loadingItems) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Refresh, stringResource(R.string.gh_send_reload))
                    }
                }
            }
            Text(stringResource(R.string.gh_send_intro), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            ui.itemsError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (ui.items.isEmpty() && !ui.loadingItems && ui.itemsError == null) {
                Text(stringResource(R.string.gh_send_no_items), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Box {
                OutlinedButton(
                    onClick = { menu = true },
                    enabled = ui.items.isNotEmpty() && !ui.sending,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        target?.let { itemLabel(it) } ?: stringResource(R.string.gh_send_pick),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    ui.items.forEach { item ->
                        DropdownMenuItem(
                            text = { Text(itemLabel(item), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            onClick = { menu = false; onPick(item.number) },
                        )
                    }
                }
            }

            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                enabled = !ui.sending,
                label = { Text(stringResource(R.string.gh_send_instruction)) },
                placeholder = { Text(stringResource(R.string.gh_send_hint)) },
                prefix = { Text(GitHubLogic.COMMAND + " ", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                minLines = 2,
                maxLines = 6,
                isError = ui.sendError != null,
                modifier = Modifier.fillMaxWidth(),
            )
            ui.sendError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Button(
                onClick = { onSend(text) },
                enabled = !ui.sending && target != null && text.isNotBlank(),
            ) {
                if (ui.sending) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.gh_send_button))
            }
        }
    }
}

@Composable
private fun itemLabel(item: GhIssue): String {
    val kind = stringResource(if (item.isPullRequest) R.string.gh_send_kind_pr else R.string.gh_send_kind_issue)
    return "#${item.number} · $kind · ${item.title}"
}

/** Gönderilen talimatlar ve her birinin Actions durumu. */
@Composable
internal fun TasksHeader(tracking: Boolean, onRefresh: () -> Unit) {
    Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.gh_tasks_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        if (tracking) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, stringResource(R.string.gh_tasks_refresh)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskCard(task: GitHubTask, nowMillis: Long, onRemove: () -> Unit) {
    val uri = LocalUriHandler.current
    AmoledCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "#${task.number} · ${task.title}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                RunStateLabel(task)
            }
            Text(
                task.instruction,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (!GitHubLogic.isTerminal(task.runState) && !GitHubLogic.needsPolling(task, nowMillis)) {
                Text(stringResource(R.string.gh_task_stale), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { uri.openSafely(task.commentUrl) }) { Text(stringResource(R.string.gh_task_open_comment)) }
                task.runUrl?.let { url -> TextButton(onClick = { uri.openSafely(url) }) { Text(stringResource(R.string.gh_task_open_run)) } }
                if (task.prUrl != null && task.prNumber != null) {
                    TextButton(onClick = { uri.openSafely(task.prUrl) }) { Text(stringResource(R.string.gh_task_open_pr, task.prNumber)) }
                }
                TextButton(onClick = onRemove) {
                    Text(stringResource(R.string.gh_task_remove), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun RunStateLabel(task: GitHubTask) {
    val colors = MaterialTheme.colorScheme
    val (text, color: Color) = when (task.runState) {
        RunState.WAITING -> stringResource(R.string.gh_task_waiting) to colors.onSurfaceVariant
        RunState.RUNNING -> stringResource(R.string.gh_task_running) to colors.primary
        RunState.SUCCESS -> stringResource(R.string.gh_task_success) to colors.secondary
        RunState.FAILED -> (
            task.runConclusion?.let { stringResource(R.string.gh_task_failed_reason, it) }
                ?: stringResource(R.string.gh_task_failed)
            ) to colors.error
    }
    Text(text, style = MaterialTheme.typography.labelMedium, color = color, fontWeight = FontWeight.SemiBold)
}

/** OpenCode'un repoda açtığı son PR'lar. */
@Composable
internal fun PullCard(pr: GhPull) {
    val uri = LocalUriHandler.current
    AmoledCard(Modifier.fillMaxWidth(), onClick = { uri.openSafely(pr.htmlUrl) }) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "#${pr.number} · ${pr.title}",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            val (label, color) = when {
                pr.mergedAt != null -> stringResource(R.string.gh_pull_merged) to MaterialTheme.colorScheme.secondary
                pr.state == "open" -> stringResource(R.string.gh_pull_open) to MaterialTheme.colorScheme.primary
                else -> stringResource(R.string.gh_pull_closed) to MaterialTheme.colorScheme.onSurfaceVariant
            }
            Text(label, style = MaterialTheme.typography.labelMedium, color = color)
        }
    }
}
