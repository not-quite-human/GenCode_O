package com.gencode.app.client.files.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gencode.app.R
import com.gencode.app.client.files.ClipOp
import com.gencode.app.client.files.FilesMode
import com.gencode.app.client.files.FilesUiState
import com.gencode.app.client.files.FilesViewModel
import com.gencode.app.client.files.TrashItem
import com.gencode.app.client.files.data.Crumb
import com.gencode.app.client.files.data.FileKind
import com.gencode.app.client.files.data.FileLogic
import com.gencode.app.client.files.data.OpenCodePaths
import com.gencode.app.client.files.data.SortKey
import com.gencode.app.client.files.data.ThumbnailLoader
import com.gencode.app.core.api.FileEntry
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.TopAppBarDefaults

/** Açık iletişim kutuları (arayüze özgü; ViewModel'e girmez). */
private sealed interface FilesDialog {
    data object NewFolder : FilesDialog
    data class Rename(val entry: FileEntry) : FilesDialog
    data object ConfirmDelete : FilesDialog
    data object ConfirmDeleteForever : FilesDialog
    data object ConfirmEmptyTrash : FilesDialog
}

/**
 * KUMANDA modunun Dosyalar sekmesi: tabletin dosyalarını telefondan normal bir dosya yöneticisi gibi kullanır.
 * Yol çubuğu, sıralama/arama, uzun basınçla çoklu seçim, Kes/Kopyala/Yapıştır panosu, yeniden adlandırma,
 * çöpe silme (çöp görünümünden geri yükleme/kalıcı silme), yükleme/indirme ve metin/resim önizleme.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun FilesScreen(
    vm: FilesViewModel,
    onAskOpenCode: (prompt: String, mapped: Boolean) -> Unit,
    onOpenServers: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by vm.ui.collectAsStateWithLifecycle()
    val tasks by vm.transferTasks.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var dialog by remember { mutableStateOf<FilesDialog?>(null) }
    var showTransfers by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = state.canGoBack) { vm.onBack() }

    LaunchedEffect(vm) {
        vm.messages.collect { m ->
            val text = context.getString(m.res, *m.args.toTypedArray())
            val undo = m.undo
            val result = snackbar.showSnackbar(
                message = text,
                actionLabel = if (undo != null) context.getString(R.string.files_undo) else null,
                duration = if (undo != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed && undo != null) vm.undoTrash(undo)
        }
    }

    // Yükleme: Android dosya seçicisi.
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.upload(uris)
    }

    // Android 8-9'da Download klasörüne yazmak için çalışma zamanı izni gerekir (10+ MediaStore ile izinsizdir).
    var afterPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) afterPermission?.invoke()
        afterPermission = null
    }
    fun withDownloadPermission(action: () -> Unit) {
        val ok = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        if (ok) action() else {
            afterPermission = action
            permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    val inBrowse = state.mode == FilesMode.BROWSE
    val activeTransfers = tasks.count { it.isActive }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            FilesTopBar(
                state = state,
                activeTransfers = activeTransfers,
                hasTransfers = tasks.isNotEmpty(),
                onBack = vm::onBack,
                onSearchOpen = { vm.setSearchOpen(true) },
                onQuery = vm::setQuery,
                onSort = vm::sortBy,
                onNewFolder = { dialog = FilesDialog.NewFolder },
                onUpload = { pickFiles.launch(arrayOf("*/*")) },
                onRefresh = vm::reload,
                onOpenTrash = vm::openTrash,
                onShowTransfers = { showTransfers = true },
                onAskOpenCode = {
                    val mapped = OpenCodePaths.toOpenCodePath(state.path)
                    onAskOpenCode(context.getString(R.string.files_ask_prompt, mapped ?: state.path), mapped != null)
                },
                onEmptyTrash = { dialog = FilesDialog.ConfirmEmptyTrash },
                onClearSelection = vm::clearSelection,
                onSelectAll = vm::selectAll,
                onCut = { vm.setClipboard(ClipOp.CUT) },
                onCopy = { vm.setClipboard(ClipOp.COPY) },
                onDelete = { dialog = FilesDialog.ConfirmDelete },
                onRename = {
                    state.knownEntries.firstOrNull { it.path in state.selected }?.let { dialog = FilesDialog.Rename(it) }
                },
                onDownload = { withDownloadPermission { vm.downloadSelected() } },
            )
        },
        bottomBar = {
            when {
                !state.connected -> Unit
                !inBrowse && state.selecting -> TrashActionBar(
                    count = state.selected.size,
                    onRestore = vm::restoreSelected,
                    onDeleteForever = { dialog = FilesDialog.ConfirmDeleteForever },
                )
                inBrowse && state.clipboard != null && !state.selecting -> PasteBar(
                    op = state.clipboard!!.op,
                    count = state.clipboard!!.items.size,
                    canPaste = state.path.isNotEmpty() && !state.busy,
                    onPaste = vm::paste,
                    onCancel = vm::clearClipboard,
                )
            }
        },
        floatingActionButton = {
            if (state.connected && inBrowse && state.path.isNotEmpty() && !state.selecting) {
                AddFab(
                    onNewFolder = { dialog = FilesDialog.NewFolder },
                    onUpload = { pickFiles.launch(arrayOf("*/*")) },
                )
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (!state.connected) {
                NotConnectedView(onOpenServers)
            } else {
                if (inBrowse) {
                    val crumbs = remember(state.path, state.rootPaths) { FileLogic.breadcrumbs(state.path, state.rootPaths) }
                    BreadcrumbBar(crumbs, onNavigate = vm::open)
                }
                TransferBar(tasks) { showTransfers = true }
                Box(Modifier.fillMaxWidth().height(4.dp)) {
                    if (state.loading || state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (inBrowse) BrowseList(state, vm) else TrashList(state, vm)
            }
        }
    }

    // ---- İletişim kutuları ---------------------------------------------------------------------------
    when (val d = dialog) {
        null -> Unit
        FilesDialog.NewFolder -> NameDialog(
            title = stringResource(R.string.files_dialog_new_folder),
            label = stringResource(R.string.files_folder_name),
            initial = "",
            confirmLabel = stringResource(R.string.files_create),
            selectBaseName = false,
            onConfirm = { vm.createFolder(it); dialog = null },
            onDismiss = { dialog = null },
        )
        is FilesDialog.Rename -> NameDialog(
            title = stringResource(R.string.files_dialog_rename),
            label = stringResource(R.string.files_new_name),
            initial = d.entry.name,
            confirmLabel = stringResource(R.string.files_ok),
            selectBaseName = d.entry.type != "dir",
            onConfirm = { vm.rename(d.entry, it); dialog = null },
            onDismiss = { dialog = null },
        )
        FilesDialog.ConfirmDelete -> ConfirmDialog(
            title = stringResource(R.string.files_confirm_delete_title),
            body = stringResource(R.string.files_confirm_delete_body, state.selected.size),
            confirmLabel = stringResource(R.string.files_delete),
            onConfirm = { vm.deleteSelected(); dialog = null },
            onDismiss = { dialog = null },
        )
        FilesDialog.ConfirmDeleteForever -> ConfirmDialog(
            title = stringResource(R.string.files_confirm_forever_title),
            body = stringResource(R.string.files_confirm_forever_body, state.selected.size),
            confirmLabel = stringResource(R.string.files_delete_forever),
            onConfirm = { vm.deleteSelectedForever(); dialog = null },
            onDismiss = { dialog = null },
        )
        FilesDialog.ConfirmEmptyTrash -> ConfirmDialog(
            title = stringResource(R.string.files_confirm_empty_title),
            body = stringResource(R.string.files_confirm_empty_body),
            confirmLabel = stringResource(R.string.files_empty_trash),
            onConfirm = { vm.emptyTrash(); dialog = null },
            onDismiss = { dialog = null },
        )
    }

    state.pasteConflicts?.let { conflicts ->
        ConflictDialog(
            count = conflicts.size,
            onPolicy = vm::resolvePasteConflicts,
            onDismiss = vm::dismissPasteConflicts,
        )
    }

    state.preview?.let { p ->
        PreviewDialog(
            preview = p,
            onClose = vm::closePreview,
            onDownload = { entry ->
                vm.closePreview()
                withDownloadPermission { vm.downloadEntries(listOf(entry)) }
            },
        )
    }

    if (showTransfers) {
        TransfersSheet(
            tasks = tasks,
            onDismiss = { showTransfers = false },
            onCancel = vm::cancelTransfer,
            onRetry = { vm.retryTransfer(it) },
            onOverwrite = { vm.retryTransfer(it, overwrite = true) },
            onClear = vm::clearFinishedTransfers,
        )
    }
}

// ---- Üst çubuk -----------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilesTopBar(
    state: FilesUiState,
    activeTransfers: Int,
    hasTransfers: Boolean,
    onBack: () -> Unit,
    onSearchOpen: () -> Unit,
    onQuery: (String) -> Unit,
    onSort: (SortKey) -> Unit,
    onNewFolder: () -> Unit,
    onUpload: () -> Unit,
    onRefresh: () -> Unit,
    onOpenTrash: () -> Unit,
    onShowTransfers: () -> Unit,
    onAskOpenCode: () -> Unit,
    onEmptyTrash: () -> Unit,
    onClearSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onCut: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onRename: () -> Unit,
    onDownload: () -> Unit,
) {
    val noInsets = WindowInsets(0)
    val inBrowse = state.mode == FilesMode.BROWSE
    var menu by remember { mutableStateOf(false) }

    when {
        // Seçim modu
        state.selecting -> TopAppBar(
            windowInsets = noInsets,
            navigationIcon = {
                IconButton(onClick = onClearSelection) { Icon(Icons.Filled.Close, stringResource(R.string.files_clear_selection)) }
            },
            title = { Text(stringResource(R.string.files_selected_count, state.selected.size)) },
            actions = {
                if (inBrowse) {
                    IconButton(onClick = onCut) { Icon(FileIcons.Cut, stringResource(R.string.files_cut)) }
                    IconButton(onClick = onCopy) { Icon(FileIcons.Copy, stringResource(R.string.files_copy)) }
                    IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, stringResource(R.string.files_delete)) }
                }
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.files_more)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (inBrowse && state.selected.size == 1) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.files_rename)) },
                            leadingIcon = { Icon(Icons.Filled.Edit, null) },
                            onClick = { menu = false; onRename() },
                        )
                    }
                    if (inBrowse) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.files_download)) },
                            leadingIcon = { Icon(FileIcons.Download, null) },
                            onClick = { menu = false; onDownload() },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.files_select_all)) },
                        onClick = { menu = false; onSelectAll() },
                    )
                }
            },
        )
        // Arama
        inBrowse && state.searchOpen -> {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            TopAppBar(
                windowInsets = noInsets,
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.files_back)) }
                },
                title = {
                    TextField(
                        value = state.query,
                        onValueChange = onQuery,
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.files_search_hint)) },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                },
                actions = {
                    if (state.query.isNotEmpty()) {
                        IconButton(onClick = { onQuery("") }) { Icon(Icons.Filled.Close, stringResource(R.string.files_clear_selection)) }
                    }
                },
            )
        }
        // Çöp kutusu
        !inBrowse -> TopAppBar(
            windowInsets = noInsets,
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.files_back)) }
            },
            title = { Text(stringResource(R.string.files_trash_title)) },
            actions = {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.files_more)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.files_empty_trash)) },
                        leadingIcon = { Icon(Icons.Filled.Delete, null) },
                        enabled = state.trash.isNotEmpty(),
                        onClick = { menu = false; onEmptyTrash() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.files_select_all)) },
                        enabled = state.trash.isNotEmpty(),
                        onClick = { menu = false; onSelectAll() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.files_refresh)) },
                        onClick = { menu = false; onRefresh() },
                    )
                }
            },
        )
        // Normal klasör görünümü
        else -> {
            var sortMenu by remember { mutableStateOf(false) }
            TopAppBar(
                windowInsets = noInsets,
                navigationIcon = {
                    if (state.path.isNotEmpty()) {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.files_back)) }
                    }
                },
                title = {
                    val title = when {
                        state.path.isEmpty() -> stringResource(R.string.files_title)
                        state.path == FileLogic.INTERNAL_STORAGE -> stringResource(R.string.files_internal_storage)
                        else -> FileLogic.nameOf(state.path)
                    }
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                actions = {
                    if (state.connected) {
                        if (state.path.isNotEmpty()) {
                            IconButton(onClick = onSearchOpen) { Icon(Icons.Filled.Search, stringResource(R.string.files_search)) }
                            IconButton(onClick = { sortMenu = true }) { Icon(FileIcons.Sort, stringResource(R.string.files_sort)) }
                            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                SortKey.entries.forEach { k ->
                                    val label = stringResource(
                                        when (k) {
                                            SortKey.NAME -> R.string.files_sort_name
                                            SortKey.DATE -> R.string.files_sort_date
                                            SortKey.SIZE -> R.string.files_sort_size
                                        },
                                    )
                                    val arrow = if (state.sort.key == k) (if (state.sort.ascending) "  ↑" else "  ↓") else ""
                                    DropdownMenuItem(text = { Text(label + arrow) }, onClick = { sortMenu = false; onSort(k) })
                                }
                            }
                        }
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.files_more)) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            if (state.path.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.files_new_folder)) },
                                    leadingIcon = { Icon(FileIcons.NewFolder, null) },
                                    onClick = { menu = false; onNewFolder() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.files_upload)) },
                                    leadingIcon = { Icon(FileIcons.Upload, null) },
                                    onClick = { menu = false; onUpload() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.files_ask_opencode)) },
                                    onClick = { menu = false; onAskOpenCode() },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.files_trash)) },
                                leadingIcon = { Icon(Icons.Filled.Delete, null) },
                                onClick = { menu = false; onOpenTrash() },
                            )
                            if (hasTransfers) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            if (activeTransfers > 0) stringResource(R.string.files_transfers_active, activeTransfers)
                                            else stringResource(R.string.files_transfers),
                                        )
                                    },
                                    onClick = { menu = false; onShowTransfers() },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.files_refresh)) },
                                onClick = { menu = false; onRefresh() },
                            )
                        }
                    }
                },
            )
        }
    }
}

// ---- Yol çubuğu ------------------------------------------------------------------------------------------

@Composable
private fun BreadcrumbBar(crumbs: List<Crumb>, onNavigate: (String) -> Unit) {
    val listState = rememberLazyListState()
    LaunchedEffect(crumbs) { listState.scrollToItem((crumbs.size - 1).coerceAtLeast(0)) }
    LazyRow(
        state = listState,
        verticalAlignment = Alignment.CenterVertically,
        contentPadding = PaddingValues(horizontal = 8.dp),
        modifier = Modifier.fillMaxWidth().height(44.dp),
    ) {
        itemsIndexed(crumbs) { i, c ->
            val last = i == crumbs.lastIndex
            if (i > 0) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box(
                Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(enabled = !last) { onNavigate(c.path) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                when {
                    i == 0 -> Icon(
                        Icons.Filled.Home, stringResource(R.string.files_roots),
                        tint = if (last) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> {
                        val label = if (c.path == FileLogic.INTERNAL_STORAGE) stringResource(R.string.files_internal_storage) else c.label
                        Text(
                            label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (last) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

// ---- Klasör listesi ----------------------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BrowseList(state: FilesUiState, vm: FilesViewModel) {
    val source = state.browseSource
    val visible = remember(source, state.sort, state.query) { FileLogic.arrange(source, state.sort, state.query) }
    // Arama sonuçları alt klasörlerden de gelir: her satırda bulunduğu klasör gösterilir.
    val searchMode = state.query.isNotBlank() && state.searchResults != null
    when {
        state.error != null -> ErrorView(state.error, showUp = state.path.isNotEmpty(), onRetry = vm::reload, onUp = vm::goUp)
        visible.isEmpty() && state.searching -> CenterText(stringResource(R.string.files_searching))
        visible.isEmpty() && !state.loading -> CenterText(
            stringResource(if (state.query.isNotBlank()) R.string.files_no_match else R.string.files_empty),
        )
        else -> {
            val atRoots = state.path.isEmpty()
            val internal = stringResource(R.string.files_internal_storage)
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                if (state.query.isNotBlank() && (state.searching || state.searchTruncated)) {
                    item(key = "search-status") {
                        Text(
                            stringResource(
                                if (state.searching) R.string.files_searching
                                else R.string.files_search_truncated,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
                items(visible, key = { it.path }) { e ->
                    val selected = e.path in state.selected
                    FileRow(
                        title = if (atRoots && e.path == FileLogic.INTERNAL_STORAGE) internal else e.name,
                        subtitle = when {
                            searchMode -> FileLogic.searchLocation(e.path, state.path)
                            atRoots -> e.path
                            e.type == "dir" -> FileLogic.formatDate(e.modifiedAt)
                            else -> listOf(FileLogic.formatSize(e.size), FileLogic.formatDate(e.modifiedAt)).filter { it.isNotEmpty() }.joinToString(" · ")
                        },
                        selected = selected,
                        leading = { FileLeading(e, selected, vm.thumbnails) },
                        onClick = {
                            if (state.selecting) vm.toggleSelect(e.path) else vm.openEntry(e)
                        },
                        // Kökler seçilemez/taşınamaz/silinemez.
                        onLongClick = if (atRoots && !searchMode) null else ({ vm.toggleSelect(e.path) }),
                    )
                }
            }
        }
    }
}

// ---- Çöp listesi ------------------------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrashList(state: FilesUiState, vm: FilesViewModel) {
    when {
        state.error != null -> ErrorView(state.error, showUp = false, onRetry = vm::reload, onUp = {})
        state.trash.isEmpty() && !state.loading -> CenterText(stringResource(R.string.files_trash_empty_state))
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            items(state.trash, key = { it.entry.path }) { t ->
                val selected = t.entry.path in state.selected
                FileRow(
                    title = t.originalName,
                    subtitle = trashSubtitle(t),
                    selected = selected,
                    leading = { FileLeading(t.entry, selected, vm.thumbnails, allowThumbnail = false) },
                    onClick = { vm.toggleSelect(t.entry.path) },
                    onLongClick = { vm.toggleSelect(t.entry.path) },
                )
            }
        }
    }
}

@Composable
private fun trashSubtitle(t: TrashItem): String {
    val parts = mutableListOf<String>()
    if (t.entry.type != "dir") parts += FileLogic.formatSize(t.entry.size)
    t.trashedAt?.let { parts += stringResource(R.string.files_trashed_on, FileLogic.formatDate(it)) }
    parts += t.originalPath?.let { stringResource(R.string.files_from, FileLogic.parentOf(it)) }
        ?: stringResource(R.string.files_unknown_origin)
    return parts.joinToString(" · ")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    leading: @Composable () -> Unit,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
) {
    ListItem(
        headlineContent = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = if (subtitle.isEmpty()) null else ({ Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) }),
        leadingContent = leading,
        colors = ListItemDefaults.colors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        ),
        modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
    )
}

@Composable
private fun FileLeading(entry: FileEntry, selected: Boolean, thumbs: ThumbnailLoader, allowThumbnail: Boolean = true) {
    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
        if (selected) {
            Box(
                Modifier.size(40.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.onPrimary) }
        } else {
            when (FileLogic.kindOf(entry)) {
                FileKind.DIR -> Icon(FileIcons.Folder, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
                FileKind.IMAGE ->
                    if (allowThumbnail && thumbs.canThumbnail(entry)) Thumbnail(entry, thumbs)
                    else Icon(FileIcons.Image, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                FileKind.TEXT -> Icon(FileIcons.Text, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                FileKind.OTHER -> Icon(FileIcons.File, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Satır ekrandan çıkınca korutin iptal olur, yarım indirme de durur. */
@Composable
private fun Thumbnail(entry: FileEntry, thumbs: ThumbnailLoader) {
    val px = with(LocalDensity.current) { 44.dp.roundToPx() * 2 }
    val bmp by produceState(thumbs.cached(entry)?.asImageBitmap(), entry.path, entry.modifiedAt, entry.size) {
        if (value == null) value = thumbs.load(entry, px)?.asImageBitmap()
    }
    val b = bmp
    if (b != null) {
        Image(
            bitmap = b, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)),
        )
    } else {
        Icon(FileIcons.Image, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---- Alt çubuklar, FAB, boş/hata görünümleri -----------------------------------------------------------

@Composable
private fun PasteBar(op: ClipOp, count: Int, canPaste: Boolean, onPaste: () -> Unit, onCancel: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(if (op == ClipOp.CUT) FileIcons.Cut else FileIcons.Copy, null, tint = MaterialTheme.colorScheme.primary)
            Text(
                stringResource(if (op == ClipOp.CUT) R.string.files_clip_cut else R.string.files_clip_copy, count),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = onCancel) { Text(stringResource(R.string.files_cancel)) }
            Button(onClick = onPaste, enabled = canPaste) {
                Icon(FileIcons.Paste, null, Modifier.size(18.dp))
                Text(stringResource(R.string.files_paste_here), modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}

@Composable
private fun TrashActionBar(count: Int, onRestore: () -> Unit, onDeleteForever: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.files_selected_count, count), modifier = Modifier.weight(1f))
            TextButton(onClick = onDeleteForever) { Text(stringResource(R.string.files_delete_forever)) }
            Button(onClick = onRestore) {
                Icon(FileIcons.Restore, null, Modifier.size(18.dp))
                Text(stringResource(R.string.files_restore), modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}

@Composable
private fun AddFab(onNewFolder: () -> Unit, onUpload: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FloatingActionButton(onClick = { open = true }) { Icon(Icons.Filled.Add, stringResource(R.string.files_add)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.files_new_folder)) },
                leadingIcon = { Icon(FileIcons.NewFolder, null) },
                onClick = { open = false; onNewFolder() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.files_upload)) },
                leadingIcon = { Icon(FileIcons.Upload, null) },
                onClick = { open = false; onUpload() },
            )
        }
    }
}

@Composable
private fun CenterText(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ErrorView(message: String, showUp: Boolean, onRetry: () -> Unit, onUp: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(message, textAlign = TextAlign.Center)
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (showUp) TextButton(onClick = onUp) { Text(stringResource(R.string.files_go_up)) }
            Button(onClick = onRetry) { Text(stringResource(R.string.files_retry)) }
        }
    }
}

@Composable
private fun NotConnectedView(onOpenServers: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.files_not_connected), textAlign = TextAlign.Center)
        Button(onClick = onOpenServers, modifier = Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.files_servers)) }
    }
}
