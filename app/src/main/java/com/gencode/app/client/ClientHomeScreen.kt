package com.gencode.app.client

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
import androidx.compose.material3.Card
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
import com.gencode.app.R
import com.gencode.app.client.connection.ConnectionFailure
import com.gencode.app.client.connection.ConnectionState
import com.gencode.app.core.pairing.PairedServer

/**
 * KUMANDA modu (telefon). Kayıtlı tablet yoksa doğrudan eşleştirme ekranı; varsa tablet listesi ve bağlantı durumu.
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

    BackHandler(enabled = adding && ui.servers.isNotEmpty()) {
        adding = false
        vm.clearPairError()
    }
    BackHandler(enabled = showServers && connected && !adding) { showServers = false }

    if (connected && !adding && !showServers) {
        ClientMainScreen(onOpenServers = { showServers = true }, onOpenSettings = onOpenSettings, modifier = modifier)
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
                onManual = { n, h, p, t -> vm.onManualEntry(n, h, p, t) { adding = false; showServers = false } },
                onBack = if (ui.servers.isNotEmpty()) ({ adding = false; vm.clearPairError() }) else null,
                modifier = content,
            )
            else -> ServerList(
                ui = ui,
                onSelect = { showServers = false; vm.select(it) },
                onForget = vm::forget,
                onRetry = vm::retry,
                onAdd = { adding = true },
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
    onRetry: () -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier,
) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.client_servers_title), style = MaterialTheme.typography.titleMedium)
        ui.servers.forEach { server ->
            val active = server.id == ui.activeId
            ServerCard(
                server = server,
                active = active,
                connection = if (active) ui.connection else ConnectionState.Idle,
                onSelect = { onSelect(server) },
                onForget = { onForget(server) },
                onRetry = onRetry,
                onRePair = onAdd,
            )
        }
        OutlinedButton(onClick = onAdd, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.client_add_server))
        }
    }
}

@Composable
private fun ServerCard(
    server: PairedServer,
    active: Boolean,
    connection: ConnectionState,
    onSelect: () -> Unit,
    onForget: () -> Unit,
    onRetry: () -> Unit,
    onRePair: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(server.name, style = MaterialTheme.typography.titleMedium)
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
                is ConnectionState.Connecting -> Text(stringResource(R.string.client_state_connecting))
                is ConnectionState.Connected -> Text(
                    stringResource(R.string.client_state_connected, connection.host),
                    color = MaterialTheme.colorScheme.primary,
                )
                is ConnectionState.Failed -> Text(
                    stringResource(
                        when (connection.reason) {
                            ConnectionFailure.UNREACHABLE -> R.string.client_err_unreachable
                            ConnectionFailure.TOKEN_REJECTED -> R.string.client_err_token
                        },
                    ),
                    color = MaterialTheme.colorScheme.error,
                )
                ConnectionState.Idle -> Unit
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!active) {
                    Button(onClick = onSelect) { Text(stringResource(R.string.client_connect)) }
                } else if (connection is ConnectionState.Failed) {
                    if (connection.reason == ConnectionFailure.TOKEN_REJECTED) {
                        Button(onClick = onRePair) { Text(stringResource(R.string.client_rescan)) }
                    } else {
                        Button(onClick = onRetry) { Text(stringResource(R.string.client_retry)) }
                    }
                }
                OutlinedButton(onClick = onForget) { Text(stringResource(R.string.client_forget)) }
            }
        }
    }
}
