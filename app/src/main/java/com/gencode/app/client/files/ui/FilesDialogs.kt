package com.gencode.app.client.files.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.gencode.app.R
import com.gencode.app.client.files.ConflictPolicy
import com.gencode.app.client.files.Preview
import com.gencode.app.client.files.data.FileLogic
import com.gencode.app.client.files.data.TransferKind
import com.gencode.app.client.files.data.TransferStatus
import com.gencode.app.client.files.data.TransferTask
import com.gencode.app.client.files.data.mimeOf
import com.gencode.app.core.api.FileEntry

// ---- Basit iletişim kutuları ----------------------------------------------------------------------------------

/** Ad girişi (yeni klasör / yeniden adlandır). [selectBaseName] true ise uzantı hariç ad seçili gelir. */
@Composable
internal fun NameDialog(
    title: String,
    label: String,
    initial: String,
    confirmLabel: String,
    selectBaseName: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember {
        val end = if (selectBaseName) FileLogic.splitExt(initial).first.length else initial.length
        mutableStateOf(TextFieldValue(initial, selection = TextRange(0, end)))
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(enabled = value.text.isNotBlank(), onClick = { onConfirm(value.text) }) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.files_cancel)) } },
    )
}

@Composable
internal fun ConfirmDialog(title: String, body: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.files_cancel)) } },
    )
}

/** Yapıştırırken hedefte aynı adlı öğeler çıktığında: üzerine yaz / ikisini de tut / atla. */
@Composable
internal fun ConflictDialog(count: Int, onPolicy: (ConflictPolicy) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.files_conflict_title)) },
        text = {
            Column {
                Text(stringResource(R.string.files_conflict_body, count))
                TextButton(onClick = { onPolicy(ConflictPolicy.OVERWRITE) }) { Text(stringResource(R.string.files_conflict_overwrite)) }
                TextButton(onClick = { onPolicy(ConflictPolicy.KEEP_BOTH) }) { Text(stringResource(R.string.files_conflict_keep_both)) }
                TextButton(onClick = { onPolicy(ConflictPolicy.SKIP) }) { Text(stringResource(R.string.files_conflict_skip)) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.files_cancel)) } },
    )
}

// ---- Önizleme ---------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PreviewDialog(preview: Preview, onClose: () -> Unit, onDownload: (FileEntry) -> Unit) {
    val context = LocalContext.current
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    windowInsets = WindowInsets(0),
                    navigationIcon = {
                        IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.files_preview_close)) }
                    },
                    title = { Text(preview.entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = {
                        if (preview is Preview.Text) {
                            IconButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText(preview.entry.name, preview.text))
                                Toast.makeText(context, R.string.files_preview_copied, Toast.LENGTH_SHORT).show()
                            }) { Icon(FileIcons.Copy, stringResource(R.string.files_copy)) }
                        }
                        if (preview !is Preview.Loading) {
                            IconButton(onClick = { onDownload(preview.entry) }) { Icon(FileIcons.Download, stringResource(R.string.files_download)) }
                        }
                    },
                )
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    when (preview) {
                        is Preview.Loading -> CircularProgressIndicator()
                        is Preview.Text -> TextPreview(preview)
                        is Preview.Image -> ZoomableImage(preview)
                        is Preview.Unsupported -> Message(stringResource(R.string.files_preview_unsupported))
                        is Preview.Failed -> Message(preview.message)
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Text(text, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun TextPreview(p: Preview.Text) {
    val lines = remember(p.text) { p.text.split('\n') }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
        items(lines.size) { i ->
            Text(lines[i].ifEmpty { " " }, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp)
        }
        if (p.truncated) {
            item {
                Text(
                    stringResource(R.string.files_preview_truncated, FileLogic.formatSize(p.entry.size)),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun ZoomableImage(p: Preview.Image) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Image(
        bitmap = p.bitmap.asImageBitmap(),
        contentDescription = p.entry.name,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 6f)
                    offset = if (scale <= 1f) Offset.Zero else offset + pan
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
    )
}

// ---- Aktarımlar -------------------------------------------------------------------------------------------------

/** Liste üstünde, sürmekte olan aktarımın özeti. Dokununca ayrıntı sayfası açılır. */
@Composable
internal fun TransferBar(tasks: List<TransferTask>, onClick: () -> Unit) {
    val active = tasks.filter { it.isActive }
    if (active.isEmpty()) return
    val current = active.firstOrNull { it.status == TransferStatus.RUNNING } ?: active.first()
    Surface(onClick = onClick, color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (current.kind == TransferKind.DOWNLOAD) FileIcons.Download else FileIcons.Upload, null, Modifier.size(18.dp))
                Text(
                    current.name,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (active.size > 1) stringResource(R.string.files_transfer_more, active.size - 1) else progressText(current),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            val f = current.fraction
            if (f != null) LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        }
    }
}

@Composable
private fun progressText(t: TransferTask): String =
    if (t.totalBytes > 0) "${FileLogic.formatSize(t.doneBytes)} / ${FileLogic.formatSize(t.totalBytes)}" else FileLogic.formatSize(t.doneBytes)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TransfersSheet(
    tasks: List<TransferTask>,
    onDismiss: () -> Unit,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onOverwrite: (Long) -> Unit,
    onClear: () -> Unit,
) {
    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.files_transfers), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onClear, enabled = tasks.any { !it.isActive }) { Text(stringResource(R.string.files_transfer_clear)) }
        }
        if (tasks.isEmpty()) {
            Text(
                stringResource(R.string.files_transfers_none),
                modifier = Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(Modifier.heightIn(max = 420.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(tasks.asReversed(), key = { it.id }) { t ->
                    ListItem(
                        leadingContent = {
                            Icon(if (t.kind == TransferKind.DOWNLOAD) FileIcons.Download else FileIcons.Upload, null)
                        },
                        headlineContent = { Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Column {
                                Text(statusText(t), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (t.status == TransferStatus.RUNNING) {
                                    val f = t.fraction
                                    if (f != null) LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                                }
                            }
                        },
                        trailingContent = {
                            when (t.status) {
                                TransferStatus.QUEUED, TransferStatus.RUNNING ->
                                    IconButton(onClick = { onCancel(t.id) }) { Icon(Icons.Filled.Close, stringResource(R.string.files_transfer_cancel)) }
                                TransferStatus.FAILED, TransferStatus.CANCELLED ->
                                    IconButton(onClick = { onRetry(t.id) }) { Icon(Icons.Filled.Refresh, stringResource(R.string.files_transfer_retry)) }
                                TransferStatus.CONFLICT ->
                                    TextButton(onClick = { onOverwrite(t.id) }) { Text(stringResource(R.string.files_transfer_overwrite)) }
                                TransferStatus.DONE ->
                                    if (t.kind == TransferKind.DOWNLOAD && t.resultUri != null) {
                                        TextButton(onClick = { openDownloaded(context, t.resultUri, t.name) }) {
                                            Text(stringResource(R.string.files_transfer_open))
                                        }
                                    }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun statusText(t: TransferTask): String = when (t.status) {
    TransferStatus.QUEUED -> stringResource(R.string.files_transfer_queued)
    TransferStatus.RUNNING -> progressText(t)
    TransferStatus.DONE -> stringResource(R.string.files_transfer_done) +
        if (t.kind == TransferKind.DOWNLOAD) " · " + stringResource(R.string.files_transfer_saved_to) else ""
    TransferStatus.CANCELLED -> stringResource(R.string.files_transfer_cancelled)
    TransferStatus.FAILED -> stringResource(R.string.files_transfer_failed, t.error.orEmpty())
    TransferStatus.CONFLICT -> stringResource(R.string.files_transfer_conflict)
}

private fun openDownloaded(context: Context, uri: String, name: String) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(Uri.parse(uri), mimeOf(name))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.files_open_failed, Toast.LENGTH_SHORT).show()
    }
}
