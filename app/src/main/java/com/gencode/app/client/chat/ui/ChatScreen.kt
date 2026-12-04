package com.gencode.app.client.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.client.chat.ChatUiState
import com.gencode.app.client.chat.ConnectionBar
import com.gencode.app.client.chat.data.AssistantTextItem
import com.gencode.app.client.chat.data.ChatItem
import com.gencode.app.client.chat.data.ErrorItem
import com.gencode.app.client.chat.data.PermissionItem
import com.gencode.app.client.chat.data.ReasoningItem
import com.gencode.app.client.chat.data.ToolItem
import com.gencode.app.client.chat.data.UserItem
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.SessionInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Sohbet sekmesinin tamamı: üst çubuk, bağlantı çubuğu, mesaj listesi, yazı kutusu. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: ChatUiState,
    onOpenDrawer: () -> Unit,
    onOpenServers: () -> Unit,
    onOpenSettings: () -> Unit,
    onDraftChange: (String) -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onPermission: (PermissionItem, PermissionDecision) -> Unit,
    onReconnectNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        // Durum çubuğu boşluğunu üstteki Scaffold zaten ekliyor; çift saymamak için inset sıfır.
        CenterAlignedTopAppBar(
            windowInsets = WindowInsets(0),
            navigationIcon = {
                IconButton(onClick = onOpenDrawer) {
                    Icon(Icons.Filled.Menu, stringResource(R.string.chat_open_sessions))
                }
            },
            title = {
                Text(
                    state.activeSession?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chat_title_default),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            actions = {
                var menu by remember { mutableStateOf(false) }
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Filled.MoreVert, stringResource(R.string.chat_more))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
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
        MessageList(
            items = state.items,
            onPermission = onPermission,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
        MessageInput(
            text = state.draft,
            onTextChange = onDraftChange,
            running = state.running,
            enabled = state.connected,
            onSend = onSend,
            onStop = onStop,
        )
    }
}

// ---- Bağlantı durumu çubuğu ----------------------------------------------------------------------

@Composable
private fun ConnectionStatusBar(bar: ConnectionBar, onRetryNow: () -> Unit, onServers: () -> Unit) {
    AnimatedVisibility(visible = bar != ConnectionBar.Hidden) {
        val problem = bar is ConnectionBar.Reconnecting || bar is ConnectionBar.Unauthorized || bar is ConnectionBar.NotConnected
        Surface(
            color = if (problem) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
            contentColor = if (problem) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.fillMaxWidth(),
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
    onPermission: (PermissionItem, PermissionDecision) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val reversed = remember(items) { items.asReversed() }
    val showJump by remember { derivedStateOf { listState.firstVisibleItemIndex > 1 } }

    Box(modifier) {
        if (items.isEmpty()) {
            EmptyState(Modifier.align(Alignment.Center))
        } else {
            LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(reversed, key = { it.key }) { item ->
                    when (item) {
                        is UserItem -> UserBubble(item)
                        is AssistantTextItem -> AssistantBubble(item)
                        is ReasoningItem -> ReasoningBlock(item)
                        is ToolItem -> ToolCard(item)
                        is PermissionItem -> PermissionCard(item, onDecision = { onPermission(item, it) })
                        is ErrorItem -> ErrorRow(item)
                    }
                }
            }
        }

        // Yeni bir izin isteği gelince (kullanıcı yukarıdaysa bile) göz önüne getir.
        val pendingPermissions = items.count { it is PermissionItem && it.status == com.gencode.app.client.chat.data.PermissionStatus.PENDING }
        LaunchedEffect(pendingPermissions) {
            if (pendingPermissions > 0) listState.animateScrollToItem(0)
        }

        AnimatedVisibility(showJump, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) {
            SmallFloatingActionButton(onClick = { scope.launch { listState.animateScrollToItem(0) } }) {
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
) {
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text(stringResource(R.string.chat_input_hint)) },
                maxLines = 6,
                shape = RoundedCornerShape(24.dp),
            )
            if (running) {
                // Çalışırken Gönder yerine Durdur.
                FilledTonalIconButton(onClick = onStop, enabled = enabled, modifier = Modifier.size(52.dp)) {
                    val stopLabel = stringResource(R.string.chat_stop)
                    Box(
                        Modifier
                            .size(16.dp)
                            .semantics { contentDescription = stopLabel }
                            .background(MaterialTheme.colorScheme.onSecondaryContainer, RoundedCornerShape(3.dp)),
                    )
                }
            } else {
                FilledIconButton(
                    onClick = {
                        onSend(text)
                    },
                    enabled = enabled && text.isNotBlank(),
                    modifier = Modifier.size(52.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.chat_send))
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
) {
    ModalDrawerSheet {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.chat_drawer_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, stringResource(R.string.chat_refresh)) }
            }
            Button(onClick = onNewSession, enabled = state.connected && !state.creatingSession, modifier = Modifier.fillMaxWidth()) {
                if (state.creatingSession) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Filled.Add, null)
                }
                Text(stringResource(R.string.chat_new_session), modifier = Modifier.padding(start = 8.dp))
            }
        }
        if (state.sessions.isEmpty()) {
            Text(
                stringResource(R.string.chat_no_sessions),
                modifier = Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
            items(state.sessions, key = { it.id }) { s ->
                val running = state.runtimes[s.id]?.isRunning == true
                NavigationDrawerItem(
                    label = {
                        Text(
                            s.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chat_untitled_session),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    selected = s.id == state.activeSessionId,
                    onClick = { onSelect(s) },
                    badge = if (running) {
                        { CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp) }
                    } else null,
                )
            }
        }
    }
}
