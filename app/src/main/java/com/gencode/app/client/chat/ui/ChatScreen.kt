package com.gencode.app.client.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.core.api.ModelEntry
import com.gencode.app.core.api.ModelStatus
import com.gencode.app.core.api.ModelsResponse
import com.gencode.app.client.chat.ChatUiState
import com.gencode.app.client.chat.ConnectionBar
import com.gencode.app.client.chat.MODEL_VARIANTS
import com.gencode.app.client.chat.data.AssistantTextItem
import com.gencode.app.client.chat.data.ChatItem
import com.gencode.app.client.chat.data.ErrorItem
import com.gencode.app.client.chat.data.NoticeItem
import com.gencode.app.client.chat.data.FormItem
import com.gencode.app.client.chat.data.PermissionItem
import com.gencode.app.client.chat.data.ReasoningItem
import com.gencode.app.client.chat.data.ToolItem
import com.gencode.app.client.chat.data.UserItem
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.SessionInfo
import com.gencode.app.ui.components.GlassSurface
import com.gencode.app.ui.components.MotionVisibility
import com.gencode.app.ui.components.glassSource
import com.gencode.app.ui.components.rememberGlassState
import com.gencode.app.ui.theme.PillShape
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Sohbet sekmesinin tamamı. Mesaj listesi tam ekrandır; üst çubuk (+ bağlantı çubuğu) ve yazı kutusu
 * Haze cam yüzeyler olarak listenin üstünde yüzer, liste onların altından akar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: ChatUiState,
    onOpenDrawer: () -> Unit,
    onOpenServers: () -> Unit,
    onSwitchServer: () -> Unit,
    activeServerName: String?,
    onOpenSettings: () -> Unit,
    onDraftChange: (String) -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onPermission: (PermissionItem, PermissionDecision) -> Unit,
    onForm: (FormItem, kotlinx.serialization.json.JsonObject?) -> Unit,
    onReconnectNow: () -> Unit,
    onVariant: (String?) -> Unit,
    onOpenChanges: () -> Unit,
    onOpenModels: () -> Unit,
    onPickModel: (ModelEntry) -> Unit,
    onOpenTeam: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val glass = rememberGlassState()
    val density = LocalDensity.current
    var topPx by remember { mutableIntStateOf(0) }
    var bottomPx by remember { mutableIntStateOf(0) }

    Box(modifier.fillMaxSize()) {
        MessageList(
            items = state.items,
            running = state.running,
            historyLoading = state.historyLoading,
            onPermission = onPermission,
            onForm = onForm,
            contentPadding = with(density) { PaddingValues(top = topPx.toDp(), bottom = bottomPx.toDp()) },
            modifier = Modifier.fillMaxSize().glassSource(glass),
        )

        GlassSurface(
            state = glass,
            border = false,
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().onSizeChanged { topPx = it.height },
        ) {
            Column {
                // Üstteki Scaffold durum çubuğu boşluğunu ekleyip tüketir; statusBarsPadding tüketilmiş inseti saymaz (çift boşluk olmaz).
                CenterAlignedTopAppBar(
                    modifier = Modifier.statusBarsPadding(),
                    windowInsets = WindowInsets(0),
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = Color.Transparent),
                    navigationIcon = {
                        IconButton(onClick = onOpenDrawer) {
                            Icon(Icons.Filled.Menu, stringResource(R.string.chat_open_sessions))
                        }
                    },
                    title = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                state.activeSession?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chat_title_default),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (state.activeSessionId != null) {
                                val u = state.usage
                                val tokens = u.contextTokens
                                val label = if (tokens >= 1000) "%.1fk".format(tokens / 1000.0) else tokens.toString()
                                val cost = u.cost?.takeIf { it > 0 }?.let { " · $" + "%.3f".format(it) }.orEmpty()
                                Text(
                                    stringResource(
                                        if (u.measured) R.string.chat_usage_measured else R.string.chat_usage,
                                        label, u.remainingPercent,
                                    ) + cost,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (u.remainingPercent < 15) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    },
                    actions = {
                        // Ekip: sıralı oturumlar arası aktarım (alt çubuğa yeni sekme eklemeden buradan açılır).
                        IconButton(onClick = onOpenTeam) {
                            Icon(com.gencode.app.ui.components.AppIcons.Team, stringResource(R.string.team_open))
                        }
                        if (state.activeSessionId != null) {
                            IconButton(onClick = onOpenChanges, enabled = state.connected) {
                                Icon(Icons.Filled.Edit, stringResource(R.string.chat_changes_title))
                            }
                        }
                        var menu by remember { mutableStateOf(false) }
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Filled.MoreVert, stringResource(R.string.chat_more))
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(stringResource(R.string.server_switch_title))
                                        activeServerName?.let {
                                            Text(
                                                it,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                },
                                onClick = { menu = false; onSwitchServer() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_open_servers)) },
                                onClick = { menu = false; onOpenServers() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_settings)) },
                                onClick = { menu = false; onOpenSettings() },
                            )
                        }
                    },
                )
                ConnectionStatusBar(state.bar, onReconnectNow, onOpenServers)
                if (state.historyLoading) {
                    androidx.compose.material3.LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        trackColor = Color.Transparent,
                    )
                }
            }
        }

        GlassSurface(
            state = glass,
            border = false,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { bottomPx = it.height },
        ) {
            MessageInput(
                text = state.draft,
                onTextChange = onDraftChange,
                running = state.running,
                enabled = state.connected,
                onSend = onSend,
                onStop = onStop,
                variant = state.variant,
                onVariant = onVariant,
                models = state.models,
                onOpenModels = onOpenModels,
                onPickModel = onPickModel,
            )
        }
    }
}

// ---- Bağlantı durumu çubuğu ----------------------------------------------------------------------

@Composable
private fun ConnectionStatusBar(bar: ConnectionBar, onRetryNow: () -> Unit, onServers: () -> Unit) {
    MotionVisibility(visible = bar != ConnectionBar.Hidden) {
        val problem = bar is ConnectionBar.Reconnecting || bar is ConnectionBar.Unauthorized || bar is ConnectionBar.NotConnected
        Surface(
            color = if (problem) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
            contentColor = if (problem) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            shape = PillShape,
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
        ) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (bar) {
                    ConnectionBar.Connecting -> {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.chat_bar_connecting), style = MaterialTheme.typography.labelLarge)
                    }
                    is ConnectionBar.Reconnecting -> {
                        val seconds by produceState(initialValue = secondsLeft(bar.retryAtMillis), bar.retryAtMillis) {
                            while (true) {
                                value = secondsLeft(bar.retryAtMillis)
                                delay(500)
                            }
                        }
                        Text(
                            stringResource(R.string.chat_bar_reconnecting, bar.attempt, seconds),
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRetryNow) { Text(stringResource(R.string.chat_bar_retry_now)) }
                    }
                    ConnectionBar.Unauthorized -> {
                        Text(stringResource(R.string.chat_bar_unauthorized), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                        TextButton(onClick = onServers) { Text(stringResource(R.string.chat_bar_servers)) }
                    }
                    ConnectionBar.NotConnected -> {
                        Text(stringResource(R.string.chat_bar_not_connected), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                        TextButton(onClick = onServers) { Text(stringResource(R.string.chat_bar_servers)) }
                    }
                    ConnectionBar.Hidden -> Unit
                }
            }
        }
    }
}

private fun secondsLeft(retryAt: Long): Int = ((retryAt - System.currentTimeMillis() + 999) / 1000).toInt().coerceAtLeast(0)

// ---- Mesaj listesi ------------------------------------------------------------------------------

/**
 * Düzen Jetchat'teki gibi `reverseLayout = true`: en yeni öğe index 0'dır ve alta yapışık kalır; akan metin
 * büyürken kullanıcı yukarıda okuyorsa liste yerinden oynamaz. Aşağıdan uzaklaşınca "en alta git" düğmesi çıkar.
 */
@Composable
private fun MessageList(
    items: List<ChatItem>,
    running: Boolean,
    historyLoading: Boolean,
    onPermission: (PermissionItem, PermissionDecision) -> Unit,
    onForm: (FormItem, kotlinx.serialization.json.JsonObject?) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val reversed = remember(items) { items.asReversed() }
    val showJump by remember { derivedStateOf { listState.firstVisibleItemIndex > 1 } }

    // İşlem sürerken liste otomatik en alta (reverseLayout'ta index 0) kayar; kullanıcı yukarı çekince bırakılır.
    var followBottom by remember { mutableStateOf(true) }
    LaunchedEffect(running) { if (running) followBottom = true }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to listState.firstVisibleItemIndex }.collect { (scrolling, index) ->
            if (index == 0 && !scrolling) followBottom = true
            else if (scrolling && index > 0) followBottom = false
        }
    }
    LaunchedEffect(items, running) {
        if (running && followBottom && items.isNotEmpty()) listState.scrollToItem(0)
    }

    Box(modifier) {
        if (items.isEmpty()) {
            if (historyLoading) {
                Text(
                    stringResource(R.string.chat_history_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center).padding(contentPadding),
                )
            } else {
                EmptyState(Modifier.align(Alignment.Center).padding(contentPadding))
            }
        } else {
            LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier.fillMaxSize(),
                // reverseLayout'ta da üst/alt boşluk ekrandaki üst/alt kenara uygulanır: cam çubuklar örtmesin.
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    top = contentPadding.calculateTopPadding() + 8.dp,
                    bottom = contentPadding.calculateBottomPadding() + 8.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(reversed, key = { it.key }) { item ->
                    when (item) {
                        is UserItem -> UserBubble(item)
                        is AssistantTextItem -> AssistantBubble(item)
                        is ReasoningItem -> ReasoningBlock(item)
                        is ToolItem -> ToolCard(item)
                        is PermissionItem -> PermissionCard(item, onDecision = { onPermission(item, it) })
                        is FormItem -> FormCard(item, onAnswer = { onForm(item, it) })
                        is ErrorItem -> ErrorRow(item)
                        is NoticeItem -> NoticeRow(item)
                    }
                }
            }
        }

        // Yeni bir izin isteği gelince (kullanıcı yukarıdaysa bile) göz önüne getir.
        val pendingPermissions = items.count {
            (it is PermissionItem && it.status == com.gencode.app.client.chat.data.PermissionStatus.PENDING) ||
                (it is FormItem && it.status == com.gencode.app.client.chat.data.PermissionStatus.PENDING)
        }
        LaunchedEffect(pendingPermissions) {
            if (pendingPermissions > 0) listState.animateScrollToItem(0)
        }

        MotionVisibility(
            showJump,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = contentPadding.calculateBottomPadding() + 8.dp),
        ) {
            SmallFloatingActionButton(
                onClick = { scope.launch { listState.animateScrollToItem(0) } },
                shape = PillShape,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.chat_jump_bottom))
            }
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Column(modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.chat_empty_title), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(
            stringResource(R.string.chat_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

// ---- Yazı kutusu --------------------------------------------------------------------------------

@Composable
private fun MessageInput(
    text: String,
    onTextChange: (String) -> Unit,
    running: Boolean,
    enabled: Boolean,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    variant: String?,
    onVariant: (String?) -> Unit,
    models: ModelsResponse?,
    onOpenModels: () -> Unit,
    onPickModel: (ModelEntry) -> Unit,
) {
    // Tek parça yazma kartı: üstte tam genişlik yazı alanı, altta düzey düğmesi + gönder/durdur.
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, colors.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Column(Modifier.padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)) {
            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.chat_input_hint)) },
                textStyle = MaterialTheme.typography.bodyLarge,
                minLines = 1,
                maxLines = 6,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    disabledBorderColor = Color.Transparent,
                ),
            )
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Model seçici kalan genişliği alır (uzun adlar kısalır), düzey düğmesi tam görünür.
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    ModelButton(models, onOpenModels, onPickModel, Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(6.dp))
                    VariantButton(variant, onVariant)
                }
                Spacer(Modifier.width(8.dp))
                if (running) {
                    // Çalışırken Gönder yerine Durdur.
                    FilledTonalIconButton(onClick = onStop, enabled = enabled, modifier = Modifier.size(44.dp)) {
                        val stopLabel = stringResource(R.string.chat_stop)
                        Box(
                            Modifier
                                .size(14.dp)
                                .semantics { contentDescription = stopLabel }
                                .background(colors.onSecondaryContainer, RoundedCornerShape(4.dp)),
                        )
                    }
                } else {
                    FilledIconButton(
                        onClick = { onSend(text) },
                        enabled = enabled && text.isNotBlank(),
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.chat_send), Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

// ---- Sol çekmece: oturum listesi ----------------------------------------------------------------

@Composable
fun SessionDrawerContent(
    state: ChatUiState,
    onSelect: (SessionInfo) -> Unit,
    onNewSession: () -> Unit,
    onRefresh: () -> Unit,
    onQuery: (String) -> Unit,
    onDelete: (SessionInfo) -> Unit,
    onAssign: (SessionInfo, String?) -> Unit,
    onCreateGroup: (String) -> Unit,
    onDeleteGroup: (String) -> Unit,
) {
    var pendingDelete by remember { mutableStateOf<SessionInfo?>(null) }
    var newGroupDialog by remember { mutableStateOf(false) }
    val untitled = stringResource(R.string.chat_untitled_session)
    val q = state.query.trim()
    val visible = remember(state.sessions, q) {
        if (q.isEmpty()) state.sessions
        else state.sessions.filter { (it.title?.takeIf { t -> t.isNotBlank() } ?: untitled).contains(q, ignoreCase = true) }
    }
    val grouped = state.groups.mapValues { (_, ids) -> visible.filter { it.id in ids } }
    val groupedIds = state.groups.values.flatten().toSet()
    val ungrouped = visible.filter { it.id !in groupedIds }

    ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.chat_drawer_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = { newGroupDialog = true }) { Text(stringResource(R.string.chat_group_new)) }
                IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, stringResource(R.string.chat_refresh)) }
            }
            OutlinedTextField(
                value = state.query,
                onValueChange = onQuery,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text(stringResource(R.string.chat_search_sessions)) },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = if (state.query.isNotEmpty()) {
                    { IconButton(onClick = { onQuery("") }) { Icon(Icons.Filled.Close, null) } }
                } else null,
                shape = RoundedCornerShape(24.dp),
            )
            Button(onClick = onNewSession, enabled = state.connected && !state.creatingSession, modifier = Modifier.fillMaxWidth()) {
                if (state.creatingSession) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Filled.Add, null)
                }
                Text(stringResource(R.string.chat_new_session), modifier = Modifier.padding(start = 8.dp))
            }
        }
        if (visible.isEmpty()) {
            Text(
                stringResource(if (q.isEmpty()) R.string.chat_no_sessions else R.string.chat_no_results),
                modifier = Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
            for ((group, list) in grouped) {
                if (q.isNotEmpty() && list.isEmpty()) continue
                item(key = "g:$group") {
                    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "$group (${list.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { onDeleteGroup(group) }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Filled.Delete, stringResource(R.string.chat_group_delete), Modifier.size(18.dp))
                        }
                    }
                }
                items(list, key = { "s:$group:${it.id}" }) { s ->
                    SessionRow(s, state, untitled, onSelect, { pendingDelete = it }, onAssign)
                }
            }
            if (state.groups.isNotEmpty() && ungrouped.isNotEmpty()) {
                item(key = "g:none") {
                    Text(
                        stringResource(R.string.chat_group_ungrouped),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                    )
                }
            }
            items(ungrouped, key = { "s:-:${it.id}" }) { s ->
                SessionRow(s, state, untitled, onSelect, { pendingDelete = it }, onAssign)
            }
        }
    }

    pendingDelete?.let { s ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.chat_delete_confirm_title)) },
            text = { Text(stringResource(R.string.chat_delete_confirm_body, s.title?.takeIf { it.isNotBlank() } ?: untitled)) },
            confirmButton = { TextButton(onClick = { onDelete(s); pendingDelete = null }) { Text(stringResource(R.string.chat_delete)) } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.chat_cancel)) } },
        )
    }
    if (newGroupDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newGroupDialog = false },
            title = { Text(stringResource(R.string.chat_group_new)) },
            text = {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.chat_group_name)) })
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = { onCreateGroup(name); newGroupDialog = false }) {
                    Text(stringResource(R.string.chat_group_create))
                }
            },
            dismissButton = { TextButton(onClick = { newGroupDialog = false }) { Text(stringResource(R.string.chat_cancel)) } },
        )
    }
}

@Composable
private fun SessionRow(
    s: SessionInfo,
    state: ChatUiState,
    untitled: String,
    onSelect: (SessionInfo) -> Unit,
    onDelete: (SessionInfo) -> Unit,
    onAssign: (SessionInfo, String?) -> Unit,
) {
    val running = state.runtimes[s.id]?.isRunning == true
    var menu by remember { mutableStateOf(false) }
    NavigationDrawerItem(
        label = {
            Text(
                s.title?.takeIf { it.isNotBlank() } ?: untitled,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        selected = s.id == state.activeSessionId,
        onClick = { onSelect(s) },
        colors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        badge = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (running) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Filled.MoreVert, stringResource(R.string.chat_session_more), Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        state.groups.keys.forEach { g ->
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_group_move) + ": " + g) },
                                onClick = { menu = false; onAssign(s, g) },
                            )
                        }
                        if (state.groups.values.any { s.id in it }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_group_none)) },
                                onClick = { menu = false; onAssign(s, null) },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_delete_session), color = MaterialTheme.colorScheme.error) },
                            onClick = { menu = false; onDelete(s) },
                        )
                    }
                }
            }
        },
    )
}

/** Model düzeyi (low/medium/high/max) için okunur ad. null = sunucu varsayılanı. */
@Composable
private fun variantName(v: String?): String = when (v) {
    null -> stringResource(R.string.chat_variant_default)
    "low" -> stringResource(R.string.chat_variant_low)
    "medium" -> stringResource(R.string.chat_variant_medium)
    "high" -> stringResource(R.string.chat_variant_high)
    "max" -> stringResource(R.string.chat_variant_max)
    else -> v
}

/** Sinyal çubuğu gibi 4 kademeli düzey göstergesi (varsayılan = 0 dolu). */
@Composable
private fun LevelBars(level: Int, color: Color) {
    val dim = MaterialTheme.colorScheme.outline
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (i in 1..4) {
            Box(
                Modifier
                    .size(width = 3.dp, height = (4 + i * 3).dp)
                    .background(if (i <= level) color else dim, RoundedCornerShape(2.dp)),
            )
        }
    }
}

/** Model seçici: aktif modeli gösterir; listeden seçilen model aktif olur (Modeller sekmesindeki öncelik listesi). */
@Composable
private fun ModelButton(
    models: ModelsResponse?,
    onOpen: () -> Unit,
    onPick: (ModelEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val active = models?.active
    val activeState = models?.entries?.firstOrNull { active != null && it.entry.sameModel(active) }
    Box(modifier) {
        Surface(
            onClick = { open = true; onOpen() },
            shape = PillShape,
            color = colors.surfaceContainerHighest,
            contentColor = colors.onSurfaceVariant,
        ) {
            Row(
                Modifier.height(36.dp).padding(start = 12.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    active?.let { it.label ?: it.modelId } ?: stringResource(R.string.chat_model_button),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(18.dp))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val entries = models?.entries.orEmpty()
            if (entries.isEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_model_empty), color = colors.onSurfaceVariant) },
                    onClick = { open = false },
                    enabled = false,
                )
            }
            entries.forEach { st ->
                val isActive = st === activeState
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                st.entry.label ?: st.entry.modelId,
                                fontWeight = if (isActive) androidx.compose.ui.text.font.FontWeight.Bold else null,
                                color = if (isActive) colors.primary else colors.onSurface,
                            )
                            val status = when (st.status) {
                                ModelStatus.EXHAUSTED -> " · " + stringResource(R.string.chat_model_exhausted)
                                else -> ""
                            }
                            Text(
                                st.providerName + status,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (st.status == ModelStatus.EXHAUSTED) colors.error else colors.onSurfaceVariant,
                            )
                        }
                    },
                    onClick = { open = false; if (!isActive) onPick(st.entry) },
                )
            }
        }
    }
}

/** Model düzeyi seçici: hap biçimli düğme (düzey çubukları + ad + ok); seçim sonraki yönergelerle gönderilir. */
@Composable
private fun VariantButton(variant: String?, onVariant: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val active = variant != null
    val fg = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant
    Box {
        Surface(
            onClick = { open = true },
            shape = PillShape,
            color = if (active) colors.primaryContainer else colors.surfaceContainerHighest,
            contentColor = fg,
        ) {
            Row(
                Modifier.height(36.dp).padding(start = 12.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LevelBars(MODEL_VARIANTS.indexOf(variant).coerceAtLeast(0), if (active) colors.primary else fg)
                Text(
                    stringResource(R.string.chat_variant_button) + " · " + variantName(variant),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
                Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(18.dp))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            MODEL_VARIANTS.forEachIndexed { i, v ->
                DropdownMenuItem(
                    leadingIcon = { LevelBars(i, colors.primary) },
                    text = {
                        Text(
                            variantName(v),
                            fontWeight = if (v == variant) androidx.compose.ui.text.font.FontWeight.Bold else null,
                            color = if (v == variant) colors.primary else colors.onSurface,
                        )
                    },
                    onClick = { open = false; onVariant(v) },
                )
            }
        }
    }
}
