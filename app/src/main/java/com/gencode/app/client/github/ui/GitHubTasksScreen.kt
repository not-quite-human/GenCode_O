package com.gencode.app.client.github.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gencode.app.R
import com.gencode.app.client.github.GitHubUiState
import com.gencode.app.client.github.GitHubViewModel
import com.gencode.app.client.github.data.GhRepo
import com.gencode.app.client.github.data.GitHubLogic
import com.gencode.app.client.github.data.WorkflowStatus
import com.gencode.app.ui.components.AmoledCard
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Git → GitHub görevleri: token kurulumu, token'ın gördüğü repolar, seçili repoda OpenCode workflow'unun durumu ve
 * workflow hazırsa issue/PR'lara talimat gönderme, Actions durumunu ve OpenCode'un açtığı PR'ları izleme.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitHubTasksScreen(vm: GitHubViewModel, modifier: Modifier = Modifier) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    var replacing by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }

    // Yeni token kaydedilince "değiştir" formu kapanır.
    LaunchedEffect(ui.tokenVersion) { if (ui.tokenVersion > 0) replacing = false }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.gh_remove_title)) },
            text = { Text(stringResource(R.string.gh_remove_body)) },
            confirmButton = {
                TextButton(onClick = { confirmRemove = false; replacing = false; vm.removeToken() }) {
                    Text(stringResource(R.string.gh_remove_confirm))
                }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.gh_cancel)) } },
        )
    }

    Column(modifier.fillMaxSize()) {
        CenterAlignedTopAppBar(
            windowInsets = WindowInsets(0),
            colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = Color.Transparent),
            title = { Text(stringResource(R.string.gh_title)) },
            actions = {
                if (ui.hasToken) {
                    IconButton(onClick = vm::refresh, enabled = !ui.loadingRepos) {
                        Icon(Icons.Filled.Refresh, stringResource(R.string.gh_refresh))
                    }
                }
            },
        )
        if (ui.loadingRepos || ui.saving) LinearProgressIndicator(Modifier.fillMaxWidth())

        if (!ui.ready) {
            Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            return@Column
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!ui.hasToken || replacing) {
                item {
                    TokenSetupCard(
                        saving = ui.saving,
                        error = ui.tokenError,
                        onSave = vm::saveToken,
                        onCancel = if (replacing) ({ replacing = false }) else null,
                    )
                }
                if (!ui.hasToken) return@LazyColumn
            }

            item {
                AccountCard(
                    ui,
                    onReplace = { replacing = true },
                    onRemove = { confirmRemove = true },
                )
            }

            if (!replacing) {
                ui.tokenError?.let { err -> item { ErrorCard(err) } }
            }

            item {
                Text(
                    stringResource(R.string.gh_repos_n, ui.repos.size),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
            ui.reposError?.let { err -> item { ErrorCard(err) } }
            if (ui.repos.isEmpty() && !ui.loadingRepos && ui.reposError == null && ui.tokenError == null) {
                item {
                    Text(
                        stringResource(R.string.gh_repos_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
            }
            // Seçili repo OpenCode'a hazırsa talimat bölümleri hemen o reponun kartının altına gelir.
            val selIndex = ui.repos.indexOfFirst { it.fullName == ui.selected }
            val split = if (selIndex >= 0) selIndex + 1 else ui.repos.size
            val repoItem: @Composable (GhRepo) -> Unit = { repo ->
                val isSelected = repo.fullName == ui.selected
                RepoCard(
                    repo = repo,
                    selected = isSelected,
                    workflow = if (isSelected) ui.workflow else null,
                    onClick = { vm.selectRepo(if (isSelected) null else repo.fullName) },
                    onRecheck = vm::checkWorkflow,
                )
            }
            items(ui.repos.subList(0, split), key = { it.id }) { repoItem(it) }
            val wf = ui.workflow
            if (selIndex >= 0 && wf is WorkflowStatus.Found && wf.active) {
                item(key = "send") {
                    SendInstructionCard(ui, onPick = vm::selectTarget, onReload = vm::loadItems, onSend = vm::sendInstruction)
                }
                item(key = "tasks_header") { TasksHeader(ui.tracking, onRefresh = vm::refreshTasks) }
                ui.trackError?.let { err -> item(key = "track_error") { ErrorCard(err) } }
                if (ui.tasks.isEmpty()) {
                    item(key = "tasks_empty") {
                        Text(
                            stringResource(R.string.gh_tasks_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
                items(ui.tasks, key = { "task_${it.commentId}" }) { task ->
                    TaskCard(task, nowMillis = System.currentTimeMillis(), onRemove = { vm.removeTask(task.commentId) })
                }
                item(key = "pulls_header") {
                    Text(
                        stringResource(R.string.gh_pulls_title),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(start = 8.dp, top = 8.dp),
                    )
                }
                if (ui.pulls.isEmpty()) {
                    item(key = "pulls_empty") {
                        Text(
                            stringResource(R.string.gh_pulls_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
                items(ui.pulls, key = { "pr_${it.id}" }) { PullCard(it) }
            }
            items(ui.repos.subList(split, ui.repos.size), key = { it.id }) { repoItem(it) }
        }
    }
}

@Composable
private fun TokenSetupCard(saving: Boolean, error: String?, onSave: (String) -> Unit, onCancel: (() -> Unit)?) {
    val uri = LocalUriHandler.current
    var token by rememberSaveable { mutableStateOf("") }
    val kind = GitHubLogic.tokenKind(GitHubLogic.cleanToken(token))
    AmoledCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.gh_setup_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.gh_setup_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Step(1, stringResource(R.string.gh_setup_step1))
            Step(2, stringResource(R.string.gh_setup_step2))
            Step(3, stringResource(R.string.gh_setup_step3))
            Step(4, stringResource(R.string.gh_setup_step4))
            OutlinedButton(onClick = { uri.openSafely(GitHubLogic.NEW_TOKEN_URL) }) { Text(stringResource(R.string.gh_setup_open_github)) }
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                singleLine = true,
                enabled = !saving,
                label = { Text(stringResource(R.string.gh_setup_token)) },
                visualTransformation = PasswordVisualTransformation(),
                supportingText = {
                    if (kind == GitHubLogic.TokenKind.CLASSIC) Text(stringResource(R.string.gh_setup_classic_warning))
                },
                isError = error != null,
                modifier = Modifier.fillMaxWidth(),
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { onSave(token) }, enabled = !saving && token.isNotBlank()) {
                    if (saving) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(R.string.gh_setup_save))
                }
                if (onCancel != null) TextButton(onClick = onCancel, enabled = !saving) { Text(stringResource(R.string.gh_cancel)) }
            }
        }
    }
}

@Composable
private fun Step(n: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$n.", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountCard(ui: GitHubUiState, onReplace: () -> Unit, onRemove: () -> Unit) {
    AmoledCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.gh_account), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                ui.account?.user?.login?.let { "@$it" } ?: "—",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            val expires = ui.account?.expiresAtMillis
            Text(
                if (expires != null) {
                    val days = GitHubLogic.daysLeft(expires, System.currentTimeMillis())
                    val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(Instant.ofEpochMilli(expires).atZone(ZoneId.systemDefault()))
                    if (days < 0) stringResource(R.string.gh_token_expired, date) else stringResource(R.string.gh_token_expires, date, days)
                } else if (ui.account != null) {
                    stringResource(R.string.gh_token_no_expiry)
                } else {
                    ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (expires != null && GitHubLogic.daysLeft(expires, System.currentTimeMillis()) < 7) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            if (ui.tokenKind == GitHubLogic.TokenKind.CLASSIC) {
                Text(stringResource(R.string.gh_setup_classic_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onReplace) { Text(stringResource(R.string.gh_replace_token)) }
                TextButton(onClick = onRemove) { Text(stringResource(R.string.gh_remove_token)) }
            }
        }
    }
}

@Composable
private fun RepoCard(
    repo: GhRepo,
    selected: Boolean,
    workflow: WorkflowStatus?,
    onClick: () -> Unit,
    onRecheck: () -> Unit,
) {
    AmoledCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    repo.fullName,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(if (repo.isPrivate) R.string.gh_repo_private else R.string.gh_repo_public),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            repo.description?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (selected && workflow != null) WorkflowSection(repo, workflow, onRecheck)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkflowSection(repo: GhRepo, status: WorkflowStatus, onRecheck: () -> Unit) {
    val uri = LocalUriHandler.current
    Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (status) {
            WorkflowStatus.Checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.gh_wf_checking), style = MaterialTheme.typography.bodySmall)
            }
            is WorkflowStatus.Found -> {
                if (status.active) {
                    Text(stringResource(R.string.gh_wf_ready), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.secondary)
                    Text(stringResource(R.string.gh_wf_ready_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(stringResource(R.string.gh_wf_disabled), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                }
                status.workflow.htmlUrl?.let { url ->
                    OutlinedButton(onClick = { uri.openSafely(url) }) { Text(stringResource(R.string.gh_wf_open)) }
                }
            }
            WorkflowStatus.Missing -> {
                Text(stringResource(R.string.gh_wf_missing), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.tertiary)
                Step(1, stringResource(R.string.gh_wf_setup_step1))
                Step(2, stringResource(R.string.gh_wf_setup_step2))
                Step(3, stringResource(R.string.gh_wf_setup_step3, repo.defaultBranch ?: "main"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { uri.openSafely(GitHubLogic.OPENCODE_DOCS_URL) }) { Text(stringResource(R.string.gh_wf_docs)) }
                    TextButton(onClick = onRecheck) { Text(stringResource(R.string.gh_wf_recheck)) }
                }
            }
            WorkflowStatus.NoActionsPermission -> {
                Text(stringResource(R.string.gh_wf_no_permission), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                TextButton(onClick = onRecheck) { Text(stringResource(R.string.gh_wf_recheck)) }
            }
            is WorkflowStatus.Failed -> {
                Text(status.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = onRecheck) { Text(stringResource(R.string.gh_wf_recheck)) }
            }
        }
    }
}

@Composable
private fun ErrorCard(message: String) {
    AmoledCard(Modifier.fillMaxWidth()) {
        Text(message, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
    }
}

/** Tarayıcı yoksa (ActivityNotFoundException) uygulama çökmesin. */
internal fun androidx.compose.ui.platform.UriHandler.openSafely(url: String) {
    runCatching { openUri(url) }
}
