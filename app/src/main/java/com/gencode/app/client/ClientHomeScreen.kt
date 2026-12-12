package com.gencode.app.client

import com.gencode.app.ui.components.GenCard
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.gencode.app.GenCodeApplication
import com.gencode.app.R
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import com.gencode.app.client.connection.ConnectionFailure
import com.gencode.app.client.connection.ConnectionState
import com.gencode.app.core.pairing.PairedServer

/**
 * KUMANDA modu. Kayıtlı sunucu yoksa doğrudan eşleştirme ekranı; varsa sunucu listesi ve her birinin bağlantı durumu.
 * Sohbet / Dosyalar / Modeller ekranları sonraki adımlarda bağlı bağlantının `baseUrl` + `token` değerini kullanacak.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClientHomeScreen(onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    val vm: ClientViewModel = viewModel(factory = ClientViewModel.Factory)
    val ui by vm.ui.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    // Bağlıyken Sohbet/Dosyalar/Modeller kabuğu açılır; "Sunucular" ile bu liste elle açılabilir.
    var showServers by rememberSaveable { mutableStateOf(false) }
    val connected = ui.connection is ConnectionState.Connected

    // Bağlantı bekçisi: uygulama ön plandayken kalp atışı + kopunca otomatik yeniden bağlanma.
    // Arka plana geçince durur (pil), geri gelince hemen bağlantıyı yoklar.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val app = LocalContext.current.applicationContext as GenCodeApplication
    LaunchedEffect(vm, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.keepConnected(app.phoneNetwork.changes().drop(1))
        }
    }

    BackHandler(enabled = adding && ui.servers.isNotEmpty()) {
        adding = false
        vm.clearPairError()
    }
    BackHandler(enabled = showServers && connected && !adding) { showServers = false }

    if (connected && !adding && !showServers) {
        ClientMainScreen(
            clientVm = vm,
            onOpenServers = { showServers = true },
            onOpenSettings = onOpenSettings,
            modifier = modifier,
        )
        return
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            CenterAlignedTopAppBar(
                navigationIcon = {
                    if (showServers && connected) {
                        IconButton(onClick = { showServers = false }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                        }
                    }
                },
                title = { Text(stringResource(R.string.client_title)) },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, stringResource(R.string.action_settings))
                    }
                },
            )
        },
    ) { innerPadding ->
        val content = Modifier.fillMaxSize().padding(innerPadding)
        when {
            !ui.loaded -> Box(content, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            ui.servers.isEmpty() || adding -> PairingScreen(
                error = ui.pairError,
                onScanned = { raw -> vm.onQrScanned(raw) { adding = false; showServers = false } },
                onManual = { n, h, p, t, k -> vm.onManualEntry(n, h, p, t, k) { adding = false; showServers = false } },
                onBack = if (ui.servers.isNotEmpty()) ({ adding = false; vm.clearPairError() }) else null,
                modifier = content,
            )
            else -> ServerList(
                ui = ui,
                onSelect = { showServers = false; vm.select(it) },
                onForget = vm::forget,
                onEdit = vm::edit,
                onMonitor = vm::monitorOthers,
                onRetry = vm::retry,
                onAdd = { adding = true },
                onRefreshPower = vm::refreshPower,
                onStopRemote = vm::stopRemote,
                onStartRemote = vm::startRemote,
                onRestartRemote = vm::restartRemote,
                modifier = content,
            )
        }
    }
}

@Composable
private fun ServerList(
    ui: ClientUi,
    onSelect: (PairedServer) -> Unit,
    onForget: (PairedServer) -> Unit,
    onEdit: (PairedServer, String, com.gencode.app.core.pairing.DeviceKind) -> Unit,
    onMonitor: suspend () -> Unit,
    onRetry: () -> Unit,
    onAdd: () -> Unit,
    onRefreshPower: () -> Unit,
    onStopRemote: () -> Unit,
    onStartRemote: () -> Unit,
    onRestartRemote: () -> Unit,
    modifier: Modifier,
) {
    val connected = ui.connection is ConnectionState.Connected
    androidx.compose.runtime.LaunchedEffect(connected) { if (connected) onRefreshPower() }
    // Liste açıkken etkin olmayan sunucuların durumu da arka planda yoklanır.
    androidx.compose.runtime.LaunchedEffect(Unit) { onMonitor() }
    var editing by remember { mutableStateOf<PairedServer?>(null) }
    editing?.let { s ->
        ServerEditDialog(
            server = s,
            onSave = { n, k -> onEdit(s, n, k); editing = null },
            onDismiss = { editing = null },
        )
    }
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.client_servers_title), style = MaterialTheme.typography.titleMedium)
        ui.servers.forEach { server ->
            val active = server.id == ui.activeId
            ServerCard(
                server = server,
                status = serverStatus(server, ui),
                active = active,
                connection = if (active) ui.connection else ConnectionState.Idle,
                nextRetryAt = if (active) ui.nextRetryAt else null,
                onSelect = { onSelect(server) },
                onForget = { onForget(server) },
                onEdit = { editing = server },
                onRetry = onRetry,
                onRePair = onAdd,
            )
        }
        if (connected) PowerCard(ui, onStopRemote, onStartRemote, onRestartRemote)
        OutlinedButton(onClick = onAdd, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.client_add_server))
        }
    }
}

/** Tabletteki OpenCode'u ve servisleri uzaktan durdur / başlat. Tailscale'e dokunulmaz (Android buna izin vermez). */
@Composable
private fun PowerCard(ui: ClientUi, onStop: () -> Unit, onStart: () -> Unit, onRestart: () -> Unit) {
    val stopped = ui.power?.state == com.gencode.app.core.api.PowerResponse.STOPPED
    val crashed = !stopped && ui.remote?.openCodeRunning == false
    GenCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.power_title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(
                    when {
                        stopped -> R.string.power_state_stopped
                        crashed -> R.string.power_state_crashed
                        else -> R.string.power_state_running
                    },
                ),
                color = if (stopped || crashed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            Text(
                stringResource(R.string.power_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ui.powerError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onStop, enabled = !ui.powerBusy && !stopped) {
                    Text(stringResource(R.string.power_stop))
                }
                Button(onClick = onStart, enabled = !ui.powerBusy && stopped) {
                    Text(stringResource(R.string.power_start))
                }
            }
            OutlinedButton(onClick = onRestart, enabled = !ui.powerBusy, modifier = Modifier.fillMaxWidth()) {
                if (ui.powerBusy) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.power_restart))
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ServerCard(
    server: PairedServer,
    status: ServerStatus,
    active: Boolean,
    connection: ConnectionState,
    nextRetryAt: Long?,
    onSelect: () -> Unit,
    onForget: () -> Unit,
    onEdit: () -> Unit,
    onRetry: () -> Unit,
    onRePair: () -> Unit,
) {
    GenCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DeviceKindIcon(server.kind)
                Column(Modifier.weight(1f)) {
                    Text(server.name, style = MaterialTheme.typography.titleMedium)
                    ServerStatusLabel(status)
                }
                if (active) {
                    Text(
                        stringResource(R.string.client_active_badge),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Text(
                server.hosts.joinToString(", ") + ":" + server.port,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            when (connection) {
                is ConnectionState.Connecting -> {
                    connection.previous?.let { FailureText(it) }
                    Text(
                        stringResource(
                            if (connection.previous != null) R.string.client_state_reconnecting else R.string.client_state_connecting,
                        ),
                    )
                }
                is ConnectionState.Connected -> Text(
                    stringResource(R.string.client_state_connected, connection.host),
                    color = MaterialTheme.colorScheme.primary,
                )
                is ConnectionState.Failed -> {
                    FailureText(connection.reason)
                    if (nextRetryAt != null) RetryCountdown(nextRetryAt)
                }
                ConnectionState.Idle -> Unit
            }

            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!active) {
                    Button(onClick = onSelect) { Text(stringResource(R.string.client_connect)) }
                } else if (connection is ConnectionState.Failed) {
                    if (connection.reason == ConnectionFailure.TOKEN_REJECTED) {
                        Button(onClick = onRePair) { Text(stringResource(R.string.client_rescan)) }
                    } else {
                        Button(onClick = onRetry) { Text(stringResource(R.string.client_retry)) }
                    }
                }
                OutlinedButton(onClick = onEdit) { Text(stringResource(R.string.server_edit)) }
                OutlinedButton(onClick = onForget) { Text(stringResource(R.string.client_forget)) }
            }
        }
    }
}

/** Bağlantı hatasının nedeni (başlık) ve ne yapılacağı (ipucu). */
@Composable
private fun FailureText(reason: ConnectionFailure) {
    val (title, hint) = when (reason) {
        ConnectionFailure.NO_NETWORK -> R.string.client_err_no_network to R.string.client_hint_no_network
        ConnectionFailure.PHONE_TAILSCALE_OFF -> R.string.client_err_phone_tailscale to R.string.client_hint_phone_tailscale
        ConnectionFailure.TABLET_UNREACHABLE -> R.string.client_err_tablet_unreachable to R.string.client_hint_tablet_unreachable
        ConnectionFailure.SERVER_DOWN -> R.string.client_err_server_down to R.string.client_hint_server_down
        ConnectionFailure.TOKEN_REJECTED -> R.string.client_err_token to null
    }
    Text(stringResource(title), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
    hint?.let {
        Text(
            stringResource(it),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** "5 sn sonra yeniden denenecek" geri sayımı. */
@Composable
private fun RetryCountdown(at: Long) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(at) {
        while (true) {
            now = System.currentTimeMillis()
            if (now >= at) break
            delay(500)
        }
    }
    val seconds = ((at - now + 999) / 1000).coerceAtLeast(0).toInt()
    Text(
        if (seconds > 0) stringResource(R.string.client_retry_in, seconds) else stringResource(R.string.client_state_reconnecting),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
