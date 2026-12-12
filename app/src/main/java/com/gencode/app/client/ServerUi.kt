package com.gencode.app.client

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.client.connection.ConnectionState
import com.gencode.app.client.connection.Reachability
import com.gencode.app.core.pairing.DeviceKind
import com.gencode.app.core.pairing.PairedServer
import com.gencode.app.ui.components.AppIcons
import com.gencode.app.ui.theme.GenCodeColors

/** Cihaz türü simgesi. */
@Composable
fun DeviceKindIcon(kind: DeviceKind, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Icon(
        imageVector = if (kind == DeviceKind.COMPUTER) AppIcons.Computer else AppIcons.Tablet,
        contentDescription = stringResource(kind.label()),
        tint = tint,
        modifier = modifier.size(22.dp),
    )
}

fun DeviceKind.label(): Int = when (this) {
    DeviceKind.ANDROID -> R.string.device_kind_android
    DeviceKind.COMPUTER -> R.string.device_kind_computer
}

/** Bir sunucunun bağlantı durumu: renkli nokta + kısa metin. */
enum class ServerStatus { CONNECTED, CONNECTING, FAILED, ONLINE, APP_OFF, OFFLINE, UNKNOWN }

fun serverStatus(server: PairedServer, ui: ClientUi): ServerStatus {
    if (server.id == ui.activeId) {
        return when (ui.connection) {
            is ConnectionState.Connected -> ServerStatus.CONNECTED
            is ConnectionState.Connecting -> ServerStatus.CONNECTING
            is ConnectionState.Failed -> ServerStatus.FAILED
            ConnectionState.Idle -> ServerStatus.UNKNOWN
        }
    }
    return when (ui.reachability[server.id]) {
        Reachability.ONLINE -> ServerStatus.ONLINE
        Reachability.APP_OFF -> ServerStatus.APP_OFF
        Reachability.OFFLINE -> ServerStatus.OFFLINE
        null -> ServerStatus.UNKNOWN
    }
}

@Composable
fun ServerStatusLabel(status: ServerStatus, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val (color, text) = when (status) {
        ServerStatus.CONNECTED -> GenCodeColors.added to R.string.server_status_connected
        ServerStatus.CONNECTING -> colors.tertiary to R.string.server_status_connecting
        ServerStatus.FAILED -> colors.error to R.string.server_status_failed
        ServerStatus.ONLINE -> GenCodeColors.added to R.string.server_status_online
        ServerStatus.APP_OFF -> colors.tertiary to R.string.server_status_app_off
        ServerStatus.OFFLINE -> colors.error to R.string.server_status_offline
        ServerStatus.UNKNOWN -> colors.outline to R.string.server_status_unknown
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(stringResource(text), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    }
}

/** Ad + tür düzenleme diyaloğu. */
@Composable
fun ServerEditDialog(server: PairedServer, onSave: (String, DeviceKind) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable(server.id) { mutableStateOf(server.name) }
    var kind by rememberSaveable(server.id) { mutableStateOf(server.kind) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.server_edit_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.client_manual_name)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                DeviceKindPicker(kind, onChange = { kind = it })
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, kind) }, enabled = name.isNotBlank()) {
                Text(stringResource(R.string.dash_files_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.pair_cancel)) } },
    )
}

/** Android sunucu / Bilgisayar seçimi. */
@Composable
fun DeviceKindPicker(kind: DeviceKind, onChange: (DeviceKind) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.device_kind_title), style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeviceKind.entries.forEach { k ->
                FilterChip(
                    selected = kind == k,
                    onClick = { onChange(k) },
                    label = { Text(stringResource(k.label())) },
                    leadingIcon = { DeviceKindIcon(k, Modifier.size(18.dp)) },
                )
            }
        }
        if (kind == DeviceKind.COMPUTER) {
            Text(
                stringResource(R.string.device_kind_computer_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Sunucular arasında hızlı geçiş: kayıtlı sunucular, her birinin ayrı durumu; dokununca o sunucuya geçilir.
 * Açık kaldığı sürece etkin olmayan sunucular arka planda yoklanır.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerSwitcherSheet(
    ui: ClientUi,
    onMonitor: suspend () -> Unit,
    onSelect: (PairedServer) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(Unit) { onMonitor() }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                stringResource(R.string.server_switch_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            ui.servers.forEach { server ->
                val active = server.id == ui.activeId
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !active) { onSelect(server) }
                        .background(if (active) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent)
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    DeviceKindIcon(server.kind)
                    Column(Modifier.weight(1f)) {
                        Text(
                            server.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        ServerStatusLabel(serverStatus(server, ui))
                    }
                    if (active) {
                        Text(
                            stringResource(R.string.client_active_badge),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            OutlinedButton(
                onClick = onManage,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
            ) { Text(stringResource(R.string.server_switch_manage)) }
        }
    }
}
