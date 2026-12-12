package com.gencode.app.client.git.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.client.chat.ui.DiffView
import com.gencode.app.client.git.GitAction
import com.gencode.app.client.git.GitUiState
import com.gencode.app.client.git.GitViewModel
import com.gencode.app.client.git.data.GitLogic
import com.gencode.app.core.api.GitBranch
import com.gencode.app.core.api.GitFile
import com.gencode.app.ui.components.AmoledCard
import com.gencode.app.ui.theme.GenCodeColors
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Git sekmesi: depo klasörü, dal ve izleme durumu, değişen dosyalar (dokununca diff), commit, pull, push
 * (onaylı) ve dal değiştirme.
 *
 * @param suggestions OpenCode oturumlarının klasörleri (depo klasörü seçerken öneri olarak).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitScreen(
    vm: GitViewModel,
    suggestions: List<String>,
    onOpenServers: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    var pickDir by rememberSaveable { mutableStateOf(false) }
    var confirmPush by rememberSaveable { mutableStateOf(false) }
    var branchSheet by rememberSaveable { mutableStateOf(false) }

    if (pickDir) {
        DirDialog(
            current = ui.dir,
            suggestions = suggestions,
            onPick = { vm.setDir(it); pickDir = false },
            onDismiss = { pickDir = false },
        )
    }
    if (confirmPush) {
        PushDialog(ui, onConfirm = { confirmPush = false; vm.push() }, onDismiss = { confirmPush = false })
    }
    if (branchSheet) {
        BranchSheet(
            branches = ui.branches,
            onPick = { branchSheet = false; vm.checkout(it) },
            onCreate = { branchSheet = false; vm.checkout(it, create = true) },
            onDismiss = { branchSheet = false },
        )
    }
    ui.diffPath?.let { path ->
        ModalBottomSheet(onDismissRequest = vm::closeDiff) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(path, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.size(8.dp))
                val lines = ui.diff
                when {
                    lines == null -> Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() }
                    lines.isEmpty() -> Text(
                        stringResource(R.string.git_diff_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> Box(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) { DiffView(lines, maxLines = 800) }
                }
                Spacer(Modifier.size(16.dp))
            }
        }
    }

    Column(modifier.fillMaxSize()) {
        CenterAlignedTopAppBar(
            windowInsets = WindowInsets(0),
            colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = Color.Transparent),
            title = { Text(stringResource(R.string.git_title)) },
            actions = {
                IconButton(onClick = vm::refresh, enabled = ui.connected && ui.dir != null && !ui.loading) {
                    Icon(Icons.Filled.Refresh, stringResource(R.string.git_refresh))
                }
            },
        )
        if (ui.loading || ui.action != null) LinearProgressIndicator(Modifier.fillMaxWidth())

        if (!ui.connected) {
            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.git_not_connected), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = onOpenServers, modifier = Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.files_servers)) }
            }
            return@Column
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { RepoCard(ui, onChangeDir = { pickDir = true }, onPull = vm::pull, onPush = { confirmPush = true }, onBranches = { branchSheet = true }) }

            if (ui.dir == null) {
                item {
                    Text(
                        stringResource(R.string.git_pick_dir_hint),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
            }

            ui.error?.let { err ->
                item {
                    AmoledCard(Modifier.fillMaxWidth()) {
                        Text(err, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
                    }
                }
            }

            val st = ui.status
            if (st != null) {
                item { CommitCard(ui, onMessage = vm::setMessage, onCommit = vm::commit, onSelectAll = vm::selectAll) }
                if (st.files.isEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.git_clean),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                } else {
                    item {
                        AmoledCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(vertical = 4.dp)) {
                                st.files.forEachIndexed { i, f ->
                                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    FileRow(f, f.path in ui.selected, onToggle = { vm.toggle(f.path) }, onOpen = { vm.openDiff(f.path) })
                                }
                            }
                        }
                    }
                }
            }

            ui.lastOutput?.let { out ->
                item {
                    AmoledCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(stringResource(R.string.git_output), style = MaterialTheme.typography.labelLarge)
                            SelectionContainer {
                                Text(out, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RepoCard(ui: GitUiState, onChangeDir: () -> Unit, onPull: () -> Unit, onPush: () -> Unit, onBranches: () -> Unit) {
    val st = ui.status
    val busy = ui.action != null
    AmoledCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.git_repo), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(ui.dir ?: "—", fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = onChangeDir) { Text(stringResource(R.string.git_change_dir)) }
            }
            if (st != null) {
                Text(GitLogic.trackingSummary(st), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    st.upstream?.let { stringResource(R.string.git_tracking, it) } ?: stringResource(R.string.git_no_upstream),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onPull, enabled = !busy) {
                        if (ui.action == GitAction.PULL) Spinner()
                        Text(stringResource(R.string.git_pull))
                    }
                    Button(onClick = onPush, enabled = !busy) {
                        if (ui.action == GitAction.PUSH) Spinner()
                        Text(stringResource(R.string.git_push))
                    }
                    OutlinedButton(onClick = onBranches, enabled = !busy) {
                        if (ui.action == GitAction.CHECKOUT) Spinner()
                        Text(stringResource(R.string.git_branches))
                    }
                }
            }
        }
    }
}

@Composable
private fun Spinner() {
    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
    Spacer(Modifier.width(8.dp))
}

@Composable
private fun CommitCard(ui: GitUiState, onMessage: (String) -> Unit, onCommit: () -> Unit, onSelectAll: (Boolean) -> Unit) {
    val files = ui.status?.files.orEmpty()
    val chosen = files.count { it.path in ui.selected }
    AmoledCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.git_changes, files.size),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                if (files.isNotEmpty()) {
                    val all = chosen == files.size
                    TextButton(onClick = { onSelectAll(!all) }) {
                        Text(stringResource(if (all) R.string.git_select_none else R.string.git_select_all))
                    }
                }
            }
            OutlinedTextField(
                value = ui.message,
                onValueChange = onMessage,
                label = { Text(stringResource(R.string.git_message)) },
                minLines = 2,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = onCommit,
                enabled = ui.action == null && ui.message.isNotBlank() && chosen > 0,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (ui.action == GitAction.COMMIT) Spinner()
                Text(stringResource(R.string.git_commit_n, chosen))
            }
        }
    }
}

@Composable
private fun FileRow(f: GitFile, checked: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    val badge = GitLogic.badge(f)
    val color = when (badge) {
        'A', '?' -> GenCodeColors.added
        'D', 'U' -> GenCodeColors.removed
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 4.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        Text(badge.toString(), color = color, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
            Text(f.path, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            f.origPath?.let {
                Text("← $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DirDialog(
    current: String?,
    suggestions: List<String>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(current ?: suggestions.firstOrNull() ?: "/root/") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.git_dir_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.git_dir_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (suggestions.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        suggestions.take(6).forEach { s ->
                            AssistChip(onClick = { text = s }, label = { Text(s, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(text) }, enabled = text.trim().startsWith("/")) {
                Text(stringResource(R.string.git_dir_open))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.pair_cancel)) }
        },
    )
}

@Composable
private fun PushDialog(ui: GitUiState, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val st = ui.status
    val branch = st?.branch ?: "HEAD"
    val target = st?.upstream ?: "origin/$branch"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.git_push_confirm_title)) },
        text = {
            Text(
                if ((st?.ahead ?: 0) > 0) {
                    stringResource(R.string.git_push_confirm_body, st!!.ahead, branch, target)
                } else {
                    stringResource(R.string.git_push_confirm_body_unknown, branch, target)
                },
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.git_push)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.pair_cancel)) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BranchSheet(
    branches: List<GitBranch>,
    onPick: (String) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var newName by rememberSaveable { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), contentPadding = PaddingValues(bottom = 16.dp)) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it.replace(" ", "-") },
                        singleLine = true,
                        label = { Text(stringResource(R.string.git_new_branch)) },
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = { onCreate(newName.trim()) }, enabled = newName.isNotBlank()) {
                        Text(stringResource(R.string.git_create))
                    }
                }
            }
            val local = branches.filter { !it.remote }
            val remote = branches.filter { it.remote }
            if (local.isNotEmpty()) item { SheetHeader(R.string.git_local_branches) }
            items(local, key = { "l:" + it.name }) { b -> BranchRow(b, onPick) }
            if (remote.isNotEmpty()) item { SheetHeader(R.string.git_remote_branches) }
            items(remote, key = { "r:" + it.name }) { b -> BranchRow(b, onPick) }
        }
    }
}

@Composable
private fun SheetHeader(res: Int) {
    Text(
        stringResource(res),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun BranchRow(b: GitBranch, onPick: (String) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = !b.current) { onPick(b.name) }
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            b.name,
            fontFamily = FontFamily.Monospace,
            fontWeight = if (b.current) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        if (b.current) {
            Text(stringResource(R.string.git_current), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}
