package com.gencode.app.client

import com.gencode.app.ui.components.GenCard
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.core.pairing.DeviceKind
import com.gencode.app.core.pairing.InvalidReason
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

/**
 * "Sunucudaki QR kodu okut" ekranı + elle giriş (IP, port, token).
 * QR okuma zxing-android-embedded'ın `ScanContract`'ı ile yapılır (kamera iznini kütüphanenin
 * CaptureActivity'si ister).
 *
 * @param onBack null değilse "Geri" butonu gösterilir (kayıtlı sunucu varken yeni ekleme).
 */
@Composable
fun PairingScreen(
    error: PairError?,
    onScanned: (String?) -> Unit,
    onManual: (name: String, hosts: String, port: String, token: String, kind: DeviceKind) -> Unit,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val scanPrompt = stringResource(R.string.client_scan_prompt)
    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        // contents null: kullanıcı vazgeçti ya da izin verilmedi.
        result.contents?.let(onScanned)
    }

    var name by rememberSaveable { mutableStateOf("") }
    var hosts by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("8080") }
    var token by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(DeviceKind.ANDROID) }

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.client_pair_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.client_pair_body), style = MaterialTheme.typography.bodyMedium)

        Button(
            onClick = {
                scanLauncher.launch(
                    ScanOptions()
                        .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                        .setPrompt(scanPrompt)
                        .setBeepEnabled(false)
                        .setOrientationLocked(true) // manifest: CaptureActivity dikey (portrait)
                        .setBarcodeImageEnabled(false),
                )
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.client_scan)) }

        error?.let {
            Text(pairErrorText(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }

        GenCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.client_manual_title), style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text(stringResource(R.string.client_manual_name)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                DeviceKindPicker(kind, onChange = { kind = it })
                OutlinedTextField(
                    value = hosts, onValueChange = { hosts = it },
                    label = { Text(stringResource(R.string.client_manual_host)) },
                    supportingText = { Text(stringResource(R.string.client_manual_host_hint)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = port, onValueChange = { port = it.filter(Char::isDigit).take(5) }, singleLine = true,
                    label = { Text(stringResource(R.string.client_manual_port)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = token, onValueChange = { token = it }, singleLine = true,
                    label = { Text(stringResource(R.string.client_manual_token)) },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = { onManual(name, hosts, port, token, kind) },
                    enabled = hosts.isNotBlank() && token.isNotBlank(),
                ) { Text(stringResource(R.string.client_manual_save)) }
            }
        }

        if (onBack != null) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
        }
    }
}

@Composable
private fun pairErrorText(e: PairError): String = when (e) {
    PairError.NotGenCode -> stringResource(R.string.pair_err_not_gencode)
    is PairError.UnsupportedVersion -> stringResource(R.string.pair_err_version)
    is PairError.Invalid -> stringResource(
        R.string.pair_err_invalid,
        stringResource(
            when (e.reason) {
                InvalidReason.FORMAT -> R.string.pair_reason_format
                InvalidReason.HOSTS -> R.string.pair_reason_hosts
                InvalidReason.HOST_FORMAT -> R.string.pair_reason_host_format
                InvalidReason.PORT -> R.string.pair_reason_port
                InvalidReason.TOKEN -> R.string.pair_reason_token
            },
        ),
    )
}
