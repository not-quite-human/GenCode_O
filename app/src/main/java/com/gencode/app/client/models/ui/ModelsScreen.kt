package com.gencode.app.client.models.ui

import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gencode.app.R
import com.gencode.app.ui.components.animationsEnabled
import com.gencode.app.client.models.ModelsViewModel
import com.gencode.app.client.models.data.ModelsLogic
import com.gencode.app.core.api.AvailableModel
import com.gencode.app.core.api.ModelEntry
import com.gencode.app.core.api.ModelEntryState
import com.gencode.app.core.api.ModelStatus
import com.gencode.app.core.api.ModelsResponse
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.delay
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** Durumlar (dolu → açılış saati) zamanla değiştiği için ekran açıkken bu aralıkla sessizce tazelenir. */
private const val AUTO_REFRESH_MS = 30_000L

/**
 * KUMANDA → Modeller: sağlayıcı/model öncelik sırası (sürükle-bırak), durum rozetleri, elle aktif yapma.
 * Sürükle-bırak: Calvin-LL/Reorderable (Apache-2.0).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(
    vm: ModelsViewModel,
    onOpenServers: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by vm.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var showResetHour by rememberSaveable { mutableStateOf(false) }
    var showKey by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    // Sekmeye her gelişte tazele; açık kaldıkça "dolu → açıldı" geçişleri görünsün.
    LaunchedEffect(vm) {
        vm.refresh()
        while (true) {
            delay(AUTO_REFRESH_MS)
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
                title = { Text(stringResource(R.string.models_title)) },
                actions = {
                    if (state.connected) {
                        IconButton(onClick = { showKey = true }) { Icon(Icons.Filled.Lock, stringResource(R.string.models_api_key)) }
                        IconButton(onClick = { vm.refresh() }) { Icon(Icons.Filled.Refresh, stringResource(R.string.models_refresh)) }
                    }
                },
            )
        },
        floatingActionButton = {
            if (state.connected && state.data != null) {
                ExtendedFloatingActionButton(
                    onClick = { showAdd = true },
                    icon = { Icon(Icons.Filled.Add, null) },
                    text = { Text(stringResource(R.string.models_add)) },
                )
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(4.dp)) {
                if (state.loading || state.saving) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            val data = state.data
            when {
                !state.connected -> CenterMessage(stringResource(R.string.models_not_connected)) {
                    Button(onClick = onOpenServers) { Text(stringResource(R.string.models_servers)) }
                }
                data == null && state.error != null -> CenterMessage(state.error!!) {
                    Button(onClick = { vm.refresh() }) { Text(stringResource(R.string.models_retry)) }
                }
                data == null -> Unit // ilk yükleme: üstteki ilerleme çubuğu yeterli
                else -> ModelsContent(
                    data = data,
                    rows = state.rows,
                    enabled = !state.saving,
                    onMove = vm::moveByKey,
                    onDragEnd = vm::commitOrder,
                    onActivate = vm::activate,
                    onRemove = vm::remove,
                    onResetHourClick = { showResetHour = true },
                )
            }
        }
    }

    val data = state.data
    if (showKey) {
        val context = androidx.compose.ui.platform.LocalContext.current
        LaunchedEffect(Unit) { vm.loadProviders() }
        ApiKeyDialog(
            providers = state.providers,
            saving = state.savingKey,
            onSave = { provider, key ->
                vm.saveApiKey(provider, key) { r ->
                    r.onSuccess {
                        showKey = false
                        vm.postMessage(context.getString(R.string.models_key_saved, it))
                    }.onFailure {
                        vm.postMessage(context.getString(R.string.models_key_failed, it.message.orEmpty()))
                    }
                }
            },
            onDismiss = { showKey = false },
        )
    }
    if (showAdd && data != null) {
        AddModelDialog(
            available = data.available,
            availableError = data.availableError,
            current = state.rows.map { it.entry },
            onAdd = {
                vm.add(it)
                showAdd = false
            },
            onDismiss = { showAdd = false },
        )
    }
    if (showResetHour && data != null) {
        ResetHourDialog(
            current = data.resetHour,
            onPick = {
                vm.setResetHour(it)
                showResetHour = false
            },
            onDismiss = { showResetHour = false },
        )
    }
}

@Composable
private fun ModelsContent(
    data: ModelsResponse,
    rows: List<ModelEntryState>,
    enabled: Boolean,
    onMove: (fromKey: String, toKey: String) -> Unit,
    onDragEnd: () -> Unit,
    onActivate: (ModelEntry) -> Unit,
    onRemove: (ModelEntry) -> Unit,
    onResetHourClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    // Satırlar anahtarla taşınır: listenin başındaki bilgi öğesi (ReorderableItem değil) konumları kaydırmaz.
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        onMove(from.key as String, to.key as String)
        haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (data.allExhausted) ExhaustedBanner(data)
                Text(
                    stringResource(R.string.models_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier.fillMaxWidth().clickable(onClick = onResetHourClick).padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.models_reset_hour), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text(hourLabel(data.resetHour), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                if (rows.isEmpty()) {
                    Text(
                        stringResource(R.string.models_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 24.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        items(rows, key = { it.entry.key }) { row ->
            ReorderableItem(reorderState, key = row.entry.key, enabled = enabled) { isDragging ->
                // Animasyonlar kapalıyken sürüklenen satır anında yükselir.
                val target = if (isDragging) 6.dp else 0.dp
                val elevation = if (animationsEnabled) animateDpAsState(target, label = "drag").value else target
                ModelRow(
                    row = row,
                    position = rows.indexOf(row) + 1,
                    sameProvider = ModelsLogic.sameProviderCount(rows, row.entry.providerId),
                    elevation = elevation,
                    onActivate = { onActivate(row.entry) },
                    onRemove = { onRemove(row.entry) },
                    handle = {
                        IconButton(
                            onClick = {},
                            modifier = Modifier.draggableHandle(
                                enabled = enabled,
                                onDragStarted = { haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) },
                                onDragStopped = {
                                    haptic.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                    onDragEnd()
                                },
                            ),
                        ) { Icon(Icons.Filled.Menu, stringResource(R.string.models_drag)) }
                    },
                )
            }
        }
    }
}

@Composable
private fun ModelRow(
    row: ModelEntryState,
    position: Int,
    sameProvider: Int,
    elevation: Dp,
    onActivate: () -> Unit,
    onRemove: () -> Unit,
    handle: @Composable () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = elevation,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (elevation > 0.dp) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            handle()
            Text(
                "$position.",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(24.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    row.entry.label ?: row.entry.modelId,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${row.providerName} · ${row.entry.key}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                StatusBadge(row)
                if (row.status == ModelStatus.EXHAUSTED && sameProvider > 1) {
                    Text(
                        stringResource(R.string.models_same_provider_note, row.providerName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.models_more)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (row.status == ModelStatus.EXHAUSTED) R.string.models_activate_anyway else R.string.models_activate,
                                ),
                            )
                        },
                        enabled = row.status != ModelStatus.ACTIVE,
                        onClick = {
                            menu = false
                            onActivate()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.models_remove)) },
                        onClick = {
                            menu = false
                            onRemove()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(row: ModelEntryState) {
    val scheme = MaterialTheme.colorScheme
    val (bg, fg, text) = when (row.status) {
        ModelStatus.ACTIVE -> Triple(scheme.primary, scheme.onPrimary, stringResource(R.string.models_status_active))
        ModelStatus.READY -> Triple(scheme.secondaryContainer, scheme.onSecondaryContainer, stringResource(R.string.models_status_ready))
        ModelStatus.EXHAUSTED -> Triple(
            scheme.errorContainer,
            scheme.onErrorContainer,
            row.reopensAtMillis?.let { stringResource(R.string.models_status_exhausted_until, timeLabel(it)) }
                ?: stringResource(R.string.models_status_exhausted),
        )
    }
    Badge(text, bg, fg)
}

@Composable
private fun Badge(text: String, bg: Color, fg: Color) {
    Surface(color = bg, contentColor = fg, shape = com.gencode.app.ui.theme.PillShape) {
        Text(text, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

@Composable
private fun ExhaustedBanner(data: ModelsResponse) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.Warning, null)
            Text(
                data.earliestReopenAtMillis?.let { stringResource(R.string.models_all_exhausted_until, timeLabel(it)) }
                    ?: stringResource(R.string.models_all_exhausted),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun AddModelDialog(
    available: List<AvailableModel>,
    availableError: String?,
    current: List<ModelEntry>,
    onAdd: (ModelEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var manual by rememberSaveable { mutableStateOf("") }
    val options = remember(available, current, query) { ModelsLogic.addable(available, current, query) }
    val manualEntry = remember(manual) { ModelsLogic.parseManual(manual) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.models_add_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.models_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                availableError?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (options.isEmpty()) {
                    Text(
                        stringResource(if (available.isEmpty()) R.string.models_none_available else R.string.models_no_match),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                        items(options, key = { "${it.providerId}/${it.modelId}" }) { m ->
                            Column(
                                Modifier.fillMaxWidth()
                                    .clickable { onAdd(ModelEntry(m.providerId, m.modelId, label = m.name)) }
                                    .padding(vertical = 8.dp),
                            ) {
                                Text(m.name ?: m.modelId, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "${m.providerName ?: m.providerId} · ${m.providerId}/${m.modelId}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            HorizontalDivider()
                        }
                    }
                }
                OutlinedTextField(
                    value = manual,
                    onValueChange = { manual = it },
                    label = { Text(stringResource(R.string.models_manual)) },
                    placeholder = { Text("openrouter/model-id") },
                    singleLine = true,
                    isError = manual.isNotBlank() && manualEntry == null,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.models_no_account_rotation),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = manualEntry != null, onClick = { manualEntry?.let(onAdd) }) {
                Text(stringResource(R.string.models_add_manual))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.models_cancel)) } },
    )
}

@Composable
private fun ResetHourDialog(current: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.models_reset_hour)) },
        text = {
            Column {
                Text(stringResource(R.string.models_reset_hour_help), style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items((0..23).toList()) { h ->
                        Text(
                            hourLabel(h),
                            style = if (h == current) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                            color = if (h == current) MaterialTheme.colorScheme.primary else Color.Unspecified,
                            modifier = Modifier.fillMaxWidth().clickable { onPick(h) }.padding(vertical = 10.dp),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.models_cancel)) } },
    )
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

private fun hourLabel(h: Int) = "%02d:00".format(h)

/** "bugün 14:30", "yarın 03:00" ya da kısa tarih + saat (telefonun saat diliminde). */
@Composable
private fun timeLabel(millis: Long): String {
    val zone = ZoneId.systemDefault()
    val t = Instant.ofEpochMilli(millis).atZone(zone)
    val hm = t.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when (ChronoUnit.DAYS.between(LocalDate.now(zone), t.toLocalDate())) {
        0L -> stringResource(R.string.models_time_today, hm)
        1L -> stringResource(R.string.models_time_tomorrow, hm)
        else -> t.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))
    }
}

/** OpenCode için sağlayıcı API anahtarı girişi. Anahtar yalnızca bu pencerede görünür; tabletteki OpenCode'a gönderilir. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ApiKeyDialog(
    providers: List<com.gencode.app.core.api.ProviderInfo>,
    saving: Boolean,
    onSave: (providerId: String, apiKey: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var provider by rememberSaveable { mutableStateOf("") }
    var key by rememberSaveable { mutableStateOf("") }
    var visible by rememberSaveable { mutableStateOf(false) }
    val query = provider.trim().lowercase()
    val suggestions = remember(providers, query) {
        if (query.isEmpty() || providers.any { it.id == provider.trim() }) providers.take(8)
        else providers.filter { query in it.id.lowercase() || query in it.name.lowercase() }.take(8)
    }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(R.string.models_key_title)) },
        text = {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.models_key_body), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = provider,
                    onValueChange = { provider = it },
                    label = { Text(stringResource(R.string.models_key_provider)) },
                    singleLine = true,
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (suggestions.isNotEmpty()) {
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        suggestions.forEach { p ->
                            androidx.compose.material3.AssistChip(
                                onClick = { provider = p.id },
                                label = { Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text(stringResource(R.string.models_key_field)) },
                    singleLine = true,
                    enabled = !saving,
                    visualTransformation = if (visible) androidx.compose.ui.text.input.VisualTransformation.None
                    else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
                        autoCorrectEnabled = false,
                    ),
                    trailingIcon = {
                        TextButton(onClick = { visible = !visible }) {
                            Text(stringResource(if (visible) R.string.models_key_hide else R.string.models_key_show))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(provider.trim(), key.trim()) },
                enabled = !saving && provider.isNotBlank() && key.isNotBlank(),
            ) { Text(stringResource(R.string.models_key_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) { Text(stringResource(R.string.models_cancel)) }
        },
    )
}
