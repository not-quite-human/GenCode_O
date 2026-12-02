package com.gencode.app.server.setup

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.server.termux.SetupReport
import com.gencode.app.server.termux.SetupState
import kotlinx.coroutines.delay

/** Termux kurulu değil / izin yok / allow-external-apps kapalı / OpenCode yok → anlaşılır kurulum rehberi. */
@Composable
fun TermuxSetupScreen(
    report: SetupReport?,
    checking: Boolean,
    onRecheck: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state = report?.state
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onRecheck()
    }

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.setup_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state == SetupState.TERMUX_NOT_RESPONDING) {
            Text(
                stringResource(R.string.setup_not_responding, report?.detail.orEmpty()),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        val termuxDone = state != null && state != SetupState.TERMUX_NOT_INSTALLED
        val permissionDone = termuxDone && state != SetupState.PERMISSION_NOT_GRANTED
        val externalDone = permissionDone && state != SetupState.EXTERNAL_APPS_DISABLED &&
            state != SetupState.TERMUX_NOT_RESPONDING
        val toolsDone = state == SetupState.READY

        StepCard(R.string.setup_step1_title, R.string.setup_step1_body, termuxDone) {
            Button(onClick = { openUrl(context, TermuxSetupCommands.FDROID_URL) }) {
                Text(stringResource(R.string.setup_open_fdroid))
            }
        }
        StepCard(R.string.setup_step2_title, R.string.setup_step2_body, externalDone) {
            CommandBox(TermuxSetupCommands.ALLOW_EXTERNAL_APPS)
        }
        StepCard(R.string.setup_step3_title, R.string.setup_step3_body, toolsDone) {
            CommandBox(TermuxSetupCommands.INSTALL_PROOT_DISTRO)
            CommandBox(TermuxSetupCommands.INSTALL_UBUNTU)
            CommandBox(TermuxSetupCommands.INSTALL_OPENCODE)
            Text(
                stringResource(R.string.setup_step3_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        StepCard(R.string.setup_step4_title, R.string.setup_step4_body, permissionDone) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { permissionLauncher.launch(com.gencode.app.server.termux.TermuxBridge.PERMISSION_RUN_COMMAND) }) {
                    Text(stringResource(R.string.setup_grant_permission))
                }
                OutlinedButton(onClick = { openAppSettings(context) }) {
                    Text(stringResource(R.string.setup_open_app_settings))
                }
            }
        }

        Button(onClick = onRecheck, enabled = !checking, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (checking) R.string.setup_checking else R.string.setup_recheck))
        }
    }
}

@Composable
private fun StepCard(
    titleRes: Int,
    bodyRes: Int,
    done: Boolean,
    content: @Composable () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                (if (done) "✓ " else "") + stringResource(titleRes),
                style = MaterialTheme.typography.titleMedium,
                color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Text(stringResource(bodyRes), style = MaterialTheme.typography.bodyMedium)
            content()
        }
    }
}

/** Tek dokunuşla panoya kopyalanan komut kutusu. */
@Composable
fun CommandBox(command: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500)
            copied = false
        }
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(command, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                copyToClipboard(context, command)
                copied = true
            }) {
                Text(stringResource(if (copied) R.string.setup_copied else R.string.setup_copy))
            }
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm?.setPrimaryClip(ClipData.newPlainText("GenCode", text))
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
