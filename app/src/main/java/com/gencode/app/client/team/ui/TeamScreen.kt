package com.gencode.app.client.team.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gencode.app.R
import com.gencode.app.client.team.TeamUiState
import com.gencode.app.client.team.TeamViewModel
import com.gencode.app.client.team.data.TeamLogic
import com.gencode.app.client.team.data.TeamProblem
import com.gencode.app.core.api.AvailableModel
import com.gencode.app.core.api.ModelRef
import com.gencode.app.core.api.TeamConfig
import com.gencode.app.core.api.TeamMember
import com.gencode.app.core.api.TeamMessage
import com.gencode.app.core.api.TeamRunState
import com.gencode.app.core.api.TeamStatus
import com.gencode.app.ui.theme.PillShape
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/**
 * KUMANDA → Ekip: sıralı OpenCode oturumlarından bir ekip kurar ve tabletteki aktarım motorunu yönetir.
 * Sohbet sekmesinin üst çubuğundaki Ekip düğmesiyle açılır (alt çubuğa yeni sekme eklenmez).
 *
 * Üstte durum kartı, ardından ekip kurulumu (rol, talimat, model, sıra, döngü sınırı, bitiş sözcüğü) ve ilk
 * yönerge, en altta oturumlar arasında giden mesajlar. Ekip çalışırken kurulum kilitlenir ve mesajlar canlı akar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeamScreen(
    vm: TeamViewModel,
    onBack: () -> Unit,
    onOpenServers: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by vm.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }

    // Canlı izleme: ekip çalışırken sık, dururken seyrek yoklanır (yalnızca ekran açıkken).
    val currentState by rememberUpdatedState(state.status?.state)
    LaunchedEffect(vm) {
        vm.refresh()
        while (true) {
            delay(TeamLogic.pollIntervalMs(currentState))
            vm.refresh(silent = true)
        }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.team_back))
                    }
                },
                title = { Text(stringResource(R.string.team_title)) },
                actions = {
                    if (state.connected) {
                        IconButton(onClick = { vm.refresh() }) { Icon(Icons.Filled.Refresh, stringResource(R.string.team_refresh)) }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(4.dp)) {
                if (state.loading || state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            when {
                !state.connected -> CenterMessage(stringResource(R.string.team_not_connected)) {
                    Button(onClick = onOpenServers) { Text(stringResource(R.string.models_servers)) }
                }
                state.status == null && state.error != null -> CenterMessage(state.error!!) {
                    Button(onClick = { vm.refresh() }) { Text(stringResource(R.string.models_retry)) }
                }
                state.status == null -> Unit // ilk yükleme: üstteki ilerleme çubuğu yeterli
                else -> TeamContent(state, vm)
            }
        }
    }
}

@Composable
private fun TeamContent(state: TeamUiState, vm: TeamViewModel) {
    val status = state.status ?: return
    val listState = rememberLazyListState()
    val locked = state.running || state.busy
    var setupOpen by rememberSaveable { mutableStateOf(true) }
    // Ekip başlayınca kurulum katlanır, mesajlar öne çıkar.
    LaunchedEffect(state.running) { if (state.running) setupOpen = false }

    // Yeni mesaj gelince listenin sonuna kay (kullanıcı en alttaysa).
    val count = status.messages.size
    LaunchedEffect(count) {
        if (count > 0 && state.running) {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            if (last >= listState.layoutInfo.totalItemsCount - 3) listState.animateScrollToItem(listState.layoutInfo.totalItemsCount - 1)
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "status") { StatusCard(status, state.busy, onStop = vm::stop) }

        item(key = "setup-header") {
            Row(
                Modifier.fillMaxWidth().clickable { setupOpen = !setupOpen }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.team_setup), style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(
                            R.string.team_setup_summary,
                            state.draft.members.size, state.draft.maxRounds, state.draft.stopWord,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    if (setupOpen) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    stringResource(if (setupOpen) R.string.team_collapse else R.string.team_expand),
                )
            }
        }

        if (setupOpen) {
            item(key = "help") {
                Text(
                    stringResource(R.string.team_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            itemsIndexed(state.draft.members, key = { i, _ -> "member-$i" }) { i, m ->
                MemberCard(
                    index = i,
                    member = m,
                    count = state.draft.members.size,
                    models = state.models,
                    enabled = !locked,
                    onChange = { vm.updateMember(i, it) },
                    onModel = { vm.setModel(i, it) },
                    onUp = { vm.moveMember(i, i - 1) },
                    onDown = { vm.moveMember(i, i + 1) },
                    onRemove = { vm.removeMember(i) },
                )
            }
            item(key = "add") {
                val defaultRole = stringResource(R.string.team_new_role, state.draft.members.size + 1)
                OutlinedButton(
                    onClick = { vm.addMember(defaultRole) },
                    enabled = !locked && state.draft.members.size < TeamConfig.MAX_MEMBERS,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.team_add_member))
                }
            }
            item(key = "settings") {
                SettingsCard(state.draft, enabled = !locked, onRounds = vm::setRounds, onStopWord = vm::setStopWord)
            }
        }

        item(key = "prompt") {
            PromptCard(state, onPrompt = vm::setPrompt, onStart = vm::start, onSave = vm::save, onReset = vm::resetDraft)
        }

        item(key = "messages-header") {
            Text(
                stringResource(R.string.team_messages),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (status.messages.isEmpty()) {
            item(key = "messages-empty") {
                Text(
                    stringResource(R.string.team_messages_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(status.messages, key = { "msg-${it.seq}" }) { MessageCard(it) }
    }
}

@Composable
private fun StatusCard(status: TeamStatus, busy: Boolean, onStop: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StateBadge(status.state)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.team_progress, status.round, status.config.maxRounds, status.turns),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (status.state == TeamRunState.RUNNING) {
                    FilledTonalButton(onClick = onStop, enabled = !busy) { Text(stringResource(R.string.team_stop)) }
                }
            }
            if (status.state != TeamRunState.IDLE) {
                LinearProgressIndicator(progress = { TeamLogic.progress(status) }, modifier = Modifier.fillMaxWidth())
            }
            val current = status.currentIndex?.let { status.members.getOrNull(it) }
            when {
                current != null -> Text(
                    stringResource(R.string.team_waiting_for, current.member.role),
                    style = MaterialTheme.typography.bodyMedium,
                )
                status.message != null -> Text(
                    status.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (status.state == TeamRunState.FAILED) MaterialTheme.colorScheme.error else Color.Unspecified,
                )
                status.state == TeamRunState.IDLE -> Text(
                    stringResource(R.string.team_idle_hint),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun StateBadge(state: TeamRunState) {
    val scheme = MaterialTheme.colorScheme
    val (bg, fg, res) = when (state) {
        TeamRunState.IDLE -> Triple(scheme.secondaryContainer, scheme.onSecondaryContainer, R.string.team_state_idle)
        TeamRunState.RUNNING -> Triple(scheme.primary, scheme.onPrimary, R.string.team_state_running)
        TeamRunState.FINISHED -> Triple(scheme.tertiaryContainer, scheme.onTertiaryContainer, R.string.team_state_finished)
        TeamRunState.STOPPED -> Triple(scheme.secondaryContainer, scheme.onSecondaryContainer, R.string.team_state_stopped)
        TeamRunState.FAILED -> Triple(scheme.errorContainer, scheme.onErrorContainer, R.string.team_state_failed)
    }
    Surface(color = bg, contentColor = fg, shape = PillShape) {
        Text(stringResource(res), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

@Composable
private fun MemberCard(
    index: Int,
    member: TeamMember,
    count: Int,
    models: List<AvailableModel>,
    enabled: Boolean,
    onChange: (TeamMember) -> Unit,
    onModel: (ModelRef?) -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${index + 1}.",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(24.dp),
                )
                OutlinedTextField(
                    value = member.role,
                    onValueChange = { onChange(member.copy(role = it.take(60))) },
                    label = { Text(stringResource(R.string.team_role)) },
                    singleLine = true,
                    enabled = enabled,
                    isError = member.role.isBlank(),
                    modifier = Modifier.weight(1f),
                )
                Column {
                    IconButton(onClick = onUp, enabled = enabled && index > 0, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.team_move_up))
                    }
                    IconButton(onClick = onDown, enabled = enabled && index < count - 1, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.team_move_down))
                    }
                }
                IconButton(onClick = onRemove, enabled = enabled && count > TeamConfig.MIN_MEMBERS) {
                    Icon(Icons.Filled.Delete, stringResource(R.string.team_remove_member))
                }
            }
            Box(Modifier.padding(start = 24.dp, end = 8.dp)) {
                ModelPicker(member.model, models, enabled, onModel)
            }
            OutlinedTextField(
                value = member.instructions.orEmpty(),
                onValueChange = { onChange(member.copy(instructions = it.take(2_000))) },
                label = { Text(stringResource(R.string.team_instructions)) },
                enabled = enabled,
                minLines = 1,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp),
            )
        }
    }
}

@Composable
private fun ModelPicker(current: ModelRef?, available: List<AvailableModel>, enabled: Boolean, onPick: (ModelRef?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = TeamLogic.modelLabel(current, available) ?: stringResource(R.string.team_model_active)
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.team_model, label),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Filled.KeyboardArrowDown, null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 360.dp)) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.team_model_active)) },
                onClick = { open = false; onPick(null) },
            )
            if (available.isEmpty()) {
                DropdownMenuItem(text = { Text(stringResource(R.string.team_model_none)) }, onClick = {}, enabled = false)
            }
            TeamLogic.modelOptions(current, available).forEach { m ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(m.name ?: m.modelId, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                m.providerName ?: m.providerId,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    onClick = { open = false; onPick(ModelRef(m.providerId, m.modelId)) },
                )
            }
        }
    }
}

@Composable
private fun SettingsCard(config: TeamConfig, enabled: Boolean, onRounds: (Int) -> Unit, onStopWord: (String) -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.team_rounds), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.team_rounds_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { onRounds(config.maxRounds - 1) }, enabled = enabled && config.maxRounds > 1) { Text("−") }
                Text(
                    config.maxRounds.toString(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(32.dp),
                )
                TextButton(
                    onClick = { onRounds(config.maxRounds + 1) },
                    enabled = enabled && config.maxRounds < TeamConfig.MAX_ROUNDS_LIMIT,
                ) { Text("+") }
            }
            HorizontalDivider()
            OutlinedTextField(
                value = config.stopWord,
                onValueChange = onStopWord,
                label = { Text(stringResource(R.string.team_stop_word)) },
                supportingText = { Text(stringResource(R.string.team_stop_word_help)) },
                singleLine = true,
                enabled = enabled,
                isError = config.stopWord.isBlank(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun PromptCard(
    state: TeamUiState,
    onPrompt: (String) -> Unit,
    onStart: () -> Unit,
    onSave: () -> Unit,
    onReset: () -> Unit,
) {
    val problem = TeamLogic.validate(state.draft)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = state.prompt,
            onValueChange = onPrompt,
            label = { Text(stringResource(R.string.team_prompt)) },
            placeholder = { Text(stringResource(R.string.team_prompt_hint)) },
            enabled = !state.running,
            minLines = 2,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth(),
        )
        problem?.let {
            Text(problemText(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = onStart,
                enabled = !state.busy && TeamLogic.canStart(state.draft, state.prompt, state.status?.state),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Filled.PlayArrow, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.team_start))
            }
            if (state.dirty && !state.running) {
                OutlinedButton(onClick = onSave, enabled = !state.busy && problem == null) { Text(stringResource(R.string.team_save)) }
                TextButton(onClick = onReset, enabled = !state.busy) { Text(stringResource(R.string.team_reset)) }
            }
        }
    }
}

@Composable
private fun problemText(p: TeamProblem): String = when (p) {
    TeamProblem.TOO_FEW -> stringResource(R.string.team_problem_too_few, TeamConfig.MIN_MEMBERS)
    TeamProblem.TOO_MANY -> stringResource(R.string.team_problem_too_many, TeamConfig.MAX_MEMBERS)
    TeamProblem.EMPTY_ROLE -> stringResource(R.string.team_problem_empty_role)
    TeamProblem.BAD_ROUNDS -> stringResource(R.string.team_problem_rounds, TeamConfig.MAX_ROUNDS_LIMIT)
    TeamProblem.EMPTY_STOP_WORD -> stringResource(R.string.team_problem_stop_word)
}

@Composable
private fun MessageCard(m: TeamMessage) {
    val fromUser = m.fromIndex == TeamMessage.USER_INDEX
    var expanded by rememberSaveable(m.seq) { mutableStateOf(false) }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (fromUser) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (m.toRole != null) "${m.fromRole} → ${m.toRole}" else stringResource(R.string.team_message_final, m.fromRole),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    Instant.ofEpochMilli(m.atMillis).atZone(ZoneId.systemDefault()).format(TIME),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SelectionContainer {
                Text(
                    m.text,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_LINES,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (m.truncated && expanded) {
                Text(
                    stringResource(R.string.team_message_truncated),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CenterMessage(text: String, action: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, textAlign = TextAlign.Center)
        Spacer(Modifier.size(16.dp))
        action()
    }
}

private const val COLLAPSED_LINES = 8
private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
