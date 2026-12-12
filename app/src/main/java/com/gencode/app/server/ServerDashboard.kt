package com.gencode.app.server

import com.gencode.app.ui.components.GenCard
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.gencode.app.R
import com.gencode.app.core.settings.SettingsRepository
import com.gencode.app.server.files.StorageAccess
import com.gencode.app.server.pairing.PairingCard
import com.gencode.app.server.runtime.KtorState
import com.gencode.app.server.runtime.ServerRuntime
import com.gencode.app.server.service.PowerSettings
import kotlinx.coroutines.delay

/**
 * SUNUCU modu paneli: durum, Başlat/Durdur, adresler, ayarlar, token ve son 50 satır log.
 * Çağıran Column'un içine doğrudan kartlar yerleştirir (kendi kaydırması yoktur).
 */
@Composable
fun ServerDashboard() {
    val vm: ServerDashboardViewModel = viewModel(factory = ServerDashboardViewModel.Factory)
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Ekran görünürken adres / OpenCode / izin durumlarını 3 sn'de bir yenile.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                vm.refresh()
                delay(3_000)
            }
        }
    }

    StatusCard(ui, onStart = vm::startServer, onStop = vm::stopServer)
    AddressCard(ui)
    PairingCard(ui, onRegenerateToken = vm::regenerateToken)
    OptionsCard(ui, vm, context)
    FilesCard(ui, vm, context)
    TokenCard(ui, vm, context)
    LogCard(ui.logs)
}

@Composable
private fun stateText(running: Boolean?): String = when (running) {
    true -> stringResource(R.string.state_running)
    false -> stringResource(R.string.state_stopped)
    null -> stringResource(R.string.state_starting)
}

@Composable
private fun StatusCard(ui: DashboardUi, onStart: () -> Unit, onStop: () -> Unit) {
    GenCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(if (ui.serviceActive) R.string.dash_service_on else R.string.dash_service_off),
                style = MaterialTheme.typography.titleLarge,
            )
            StatusRow(stringResource(R.string.dash_opencode), stateText(ui.probe.openCodeRunning))
            val ktorText = when (val k = ui.ktor) {
                is KtorState.Running -> stringResource(R.string.state_running_port, k.port)
                KtorState.Starting -> stringResource(R.string.state_starting)
                KtorState.Stopped -> stringResource(R.string.state_stopped)
                is KtorState.Failed -> stringResource(R.string.state_error)
            }
            StatusRow(stringResource(R.string.dash_ktor), ktorText)
            (ui.ktor as? KtorState.Failed)?.let {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(
                        stringResource(R.string.dash_ktor_error, it.message),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onStart, enabled = !ui.serviceActive) { Text(stringResource(R.string.dash_start)) }
                OutlinedButton(onClick = onStop, enabled = ui.serviceActive) { Text(stringResource(R.string.dash_stop)) }
            }
        }
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun AddressCard(ui: DashboardUi) {
    GenCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.dash_addresses), style = MaterialTheme.typography.titleMedium)
            if (ui.probe.addresses.isEmpty()) {
                Text(stringResource(R.string.dash_no_address), style = MaterialTheme.typography.bodySmall)
            }
            ui.probe.addresses.forEach { a ->
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SelectionContainer { Text(a.ip, fontFamily = FontFamily.Monospace) }
                        Text(
                            if (a.isTailscale) stringResource(R.string.dash_tailscale_badge) else a.interfaceName,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (a.isTailscale) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = if (a.isTailscale) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                    if (a.isTailscale) {
                        SelectionContainer {
                            Text(
                                stringResource(R.string.dash_url_fmt, a.ip, ui.port),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
            if (ui.probe.addresses.isNotEmpty() && ui.probe.addresses.none { it.isTailscale }) {
                Text(
                    stringResource(R.string.dash_no_tailscale),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                val context = androidx.compose.ui.platform.LocalContext.current
                OutlinedButton(onClick = {
                    com.gencode.app.server.setup.openUrl(context, com.gencode.app.server.setup.TermuxSetupCommands.TAILSCALE_URL)
                }) { Text(stringResource(R.string.dash_tailscale_download)) }
            }
        }
    }
}

@Composable
private fun OptionsCard(ui: DashboardUi, vm: ServerDashboardViewModel, context: Context) {
    var portText by rememberSaveable(ui.port) { mutableStateOf(ui.port.toString()) }
    var portError by remember { mutableStateOf(false) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.refresh() }

    GenCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.dash_options), style = MaterialTheme.typography.titleMedium)

            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter(Char::isDigit).take(5); portError = false },
                    label = { Text(stringResource(R.string.dash_port)) },
                    singleLine = true,
                    enabled = !ui.serviceActive,
                    isError = portError,
                    supportingText = {
                        Text(
                            when {
                                portError -> stringResource(
                                    R.string.dash_port_invalid,
                                    SettingsRepository.MIN_SERVER_PORT,
                                    SettingsRepository.MAX_SERVER_PORT,
                                )
                                ui.serviceActive -> stringResource(R.string.dash_port_locked)
                                else -> ""
                            },
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { portError = !vm.savePort(portText) },
                    enabled = !ui.serviceActive && portText != ui.port.toString(),
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text(stringResource(R.string.dash_save)) }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.dash_autostart), Modifier.weight(1f))
                Switch(checked = ui.autoStart, onCheckedChange = vm::setAutoStart)
            }

            if (ui.probe.batteryExempt) {
                Text(stringResource(R.string.dash_battery_ok), style = MaterialTheme.typography.bodySmall)
            } else {
                Text(
                    stringResource(R.string.dash_battery_bad),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(onClick = { PowerSettings.openExemptionSettings(context) }) {
                    Text(stringResource(R.string.dash_battery_action))
                }
            }

            if (!ui.probe.notificationsEnabled) {
                Text(
                    stringResource(R.string.dash_notif_bad),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                if (Build.VERSION.SDK_INT >= 33) {
                    OutlinedButton(onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                        Text(stringResource(R.string.dash_notif_action))
                    }
                }
            }
        }
    }
}

@Composable
private fun TokenCard(ui: DashboardUi, vm: ServerDashboardViewModel, context: Context) {
    var visible by rememberSaveable { mutableStateOf(false) }
    GenCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.dash_token_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.dash_token_hint), style = MaterialTheme.typography.bodySmall)
            val token = ui.token
            SelectionContainer {
                Text(
                    text = when {
                        token == null -> "…"
                        visible -> token
                        else -> "•".repeat(24)
                    },
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { visible = !visible }, enabled = token != null) {
                    Text(stringResource(if (visible) R.string.dash_hide else R.string.dash_show))
                }
                OutlinedButton(onClick = { token?.let { copySensitive(context, it) } }, enabled = token != null) {
                    Text(stringResource(R.string.setup_copy))
                }
            }
        }
    }
}

@Composable
private fun LogCard(logs: List<String>) {
    val scroll = rememberScrollState()
    LaunchedEffect(logs) { scroll.scrollTo(scroll.maxValue) }
    GenCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.dash_logs, ServerRuntime.MAX_LOG_LINES),
                style = MaterialTheme.typography.titleMedium,
            )
            SelectionContainer {
                Column(Modifier.fillMaxWidth().height(240.dp).verticalScroll(scroll)) {
                    if (logs.isEmpty()) {
                        Text(stringResource(R.string.dash_logs_empty), style = MaterialTheme.typography.bodySmall)
                    }
                    logs.forEach {
                        Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

/** Token'ı panoya "hassas" işaretiyle kopyalar (Android 13+ önizlemede gizler). */
private fun copySensitive(context: Context, text: String) {
    val clip = ClipData.newPlainText("GenCode token", text)
    if (Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

/** Dosya API'si: tam depolama izni durumu (yoksa ayar ekranına götürür) ve düzenlenebilir kök listesi. */
@Composable
private fun FilesCard(ui: DashboardUi, vm: ServerDashboardViewModel, context: Context) {
    val roots by vm.fileRoots.collectAsStateWithLifecycle()
    var text by rememberSaveable(roots) { mutableStateOf(roots.joinToString("\n")) }

    GenCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.dash_files), style = MaterialTheme.typography.titleMedium)
            if (ui.probe.storageGranted) {
                Text(stringResource(R.string.dash_files_granted), style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(
                    stringResource(R.string.dash_files_missing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Button(onClick = { context.startActivity(StorageAccess.settingsIntent(context)) }) {
                    Text(stringResource(R.string.dash_files_open_settings))
                }
            }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.dash_files_roots)) },
                supportingText = { Text(stringResource(R.string.dash_files_roots_hint)) },
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(onClick = { vm.saveFileRoots(text) }) { Text(stringResource(R.string.dash_files_save)) }
        }
    }
}
