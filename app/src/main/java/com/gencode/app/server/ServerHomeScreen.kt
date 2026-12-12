package com.gencode.app.server

import com.gencode.app.ui.components.GenCard
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.gencode.app.R
import com.gencode.app.server.setup.TermuxSetupScreen
import com.gencode.app.server.termux.CommandResult
import com.gencode.app.server.termux.FailureReason
import kotlinx.coroutines.delay

/**
 * SUNUCU modu ana ekranı. Termux/OpenCode hazır değilse kurulum rehberini, hazırsa OpenCode
 * denetim panelini (başlat / durdur / yeniden başlat / özel komut) gösterir.
 * Üstte [ServerDashboard] (ön plan servisi + Ktor API) yer alır.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerHomeScreen(onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    val vm: TermuxServerViewModel = viewModel(factory = TermuxServerViewModel.Factory)
    val ui by vm.state.collectAsStateWithLifecycle()

    // Ekrana her dönüşte (ör. Termux'tan ya da izin ekranından) kurulumu yeniden teşhis et.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshSetup() }

    Scaffold(
        modifier = modifier,
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.server_title)) },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, stringResource(R.string.action_settings))
                    }
                },
            )
        },
    ) { innerPadding ->
        val contentModifier = Modifier.fillMaxSize().padding(innerPadding)
        if (ui.isReady) {
            ControlPanel(vm, ui, contentModifier)
        } else {
            TermuxSetupScreen(
                report = ui.setup,
                checking = ui.checkingSetup,
                checkedAt = ui.setupCheckedAt,
                onRecheck = vm::recheck,
                modifier = contentModifier,
            )
        }
    }
}

@Composable
private fun ControlPanel(vm: TermuxServerViewModel, ui: ServerUiState, modifier: Modifier) {
    // Ekran görünürken OpenCode durumunu 3 sn'de bir yokla.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                vm.refreshStatus()
                delay(3_000)
            }
        }
    }
    var command by rememberSaveable { mutableStateOf("") }

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Ön plan servisi + Ktor API paneli (Başlat/Durdur, adresler, ayarlar, token, log).
        ServerDashboard()

        Text(stringResource(R.string.dash_opencode_manual), style = MaterialTheme.typography.titleMedium)
        GenCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(
                        when (ui.openCodeRunning) {
                            true -> R.string.opencode_running
                            false -> R.string.opencode_stopped
                            null -> R.string.opencode_unknown
                        },
                    ),
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    stringResource(R.string.opencode_address, vm.openCodeUrl),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = vm::start, enabled = !ui.busy && ui.openCodeRunning != true) {
                Text(stringResource(R.string.action_start))
            }
            OutlinedButton(onClick = vm::stop, enabled = !ui.busy && ui.openCodeRunning == true) {
                Text(stringResource(R.string.action_stop))
            }
            OutlinedButton(onClick = vm::restart, enabled = !ui.busy) {
                Text(stringResource(R.string.action_restart))
            }
        }
        if (ui.busy) Text(stringResource(R.string.action_busy), style = MaterialTheme.typography.bodySmall)

        ui.lastAction?.let { outcome ->
            val r = outcome.result
            val text = if (r.ok) {
                stringResource(
                    when (outcome.action) {
                        OpenCodeAction.STOP -> R.string.result_stopped
                        else -> if (r.alreadyInState) R.string.result_already_running else R.string.result_started
                    },
                )
            } else {
                stringResource(R.string.result_failed, stringResource(failureText(r.reason)), r.detail.orEmpty())
            }
            SelectionContainer {
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (r.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
        }

        Text(stringResource(R.string.custom_title), style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = command,
            onValueChange = { command = it },
            label = { Text(stringResource(R.string.custom_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = { vm.runCustom(command) }, enabled = command.isNotBlank() && !ui.customRunning) {
            Text(stringResource(if (ui.customRunning) R.string.action_busy else R.string.custom_run))
        }
        when (val r = ui.customResult) {
            is CommandResult.Finished -> SelectionContainer {
                Text(
                    stringResource(R.string.custom_output, r.exitCode) + "\n" + (r.stdout + r.stderr).trim(),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            is CommandResult.Failed -> Text(
                stringResource(R.string.result_failed, stringResource(failureText(r.reason)), r.detail.orEmpty()),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
            null -> Unit
        }
    }
}

private fun failureText(reason: FailureReason?): Int = when (reason) {
    FailureReason.TERMUX_NOT_INSTALLED -> R.string.reason_termux_not_installed
    FailureReason.PERMISSION_NOT_GRANTED -> R.string.reason_permission
    FailureReason.EXTERNAL_APPS_DISABLED -> R.string.reason_external_apps
    FailureReason.TERMUX_SERVICE_UNAVAILABLE -> R.string.reason_service
    FailureReason.TIMEOUT -> R.string.reason_timeout
    FailureReason.START_TIMEOUT -> R.string.reason_start_timeout
    FailureReason.COMMAND_FAILED -> R.string.reason_command_failed
    FailureReason.TERMUX_ERROR, null -> R.string.reason_termux_error
}
