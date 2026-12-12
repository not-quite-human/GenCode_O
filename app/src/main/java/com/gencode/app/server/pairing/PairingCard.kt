package com.gencode.app.server.pairing

import com.gencode.app.ui.components.GenCard
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.server.DashboardUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** QR kod ekranda en fazla bu kadar açık kalır (token içerir). */
private const val QR_AUTO_HIDE_MS = 120_000L

/**
 * SUNUCU modu: "Eşleştir" (QR göster) ve "Token'ı yenile".
 * QR görünürken ekran görüntüsü/kaydı engellenir (FLAG_SECURE) ve 2 dakika sonra kendiliğinden gizlenir.
 */
@Composable
fun PairingCard(ui: DashboardUi, onRegenerateToken: () -> Unit) {
    var showQr by rememberSaveable { mutableStateOf(false) }
    var confirmRenew by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    val payload = buildPairingPayload(ui.deviceName, ui.probe.addresses, ui.port, ui.token)
    val content = payload?.toJson()

    SecureWindowWhile(showQr)
    LaunchedEffect(showQr) {
        if (showQr) {
            delay(QR_AUTO_HIDE_MS)
            showQr = false
        }
    }

    GenCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.pair_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.pair_hint), style = MaterialTheme.typography.bodySmall)

            if (!ui.serviceActive) {
                Text(
                    stringResource(R.string.pair_server_off),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (payload == null && ui.token != null) {
                Text(
                    stringResource(R.string.pair_no_address),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            if (showQr && content != null) {
                QrImage(content)
                SelectionContainer {
                    Text(
                        stringResource(R.string.pair_hosts_fmt, payload.hosts.joinToString(", "), payload.port),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showQr = !showQr }, enabled = content != null) {
                    Text(stringResource(if (showQr) R.string.pair_hide else R.string.pair_show))
                }
                OutlinedButton(onClick = { confirmRenew = true }, enabled = ui.token != null) {
                    Text(stringResource(R.string.pair_token_renew))
                }
            }
        }
    }

    if (confirmRenew) {
        AlertDialog(
            onDismissRequest = { confirmRenew = false },
            title = { Text(stringResource(R.string.pair_renew_title)) },
            text = { Text(stringResource(R.string.pair_renew_body)) },
            confirmButton = {
                TextButton(onClick = { confirmRenew = false; onRegenerateToken() }) {
                    Text(stringResource(R.string.pair_renew_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRenew = false }) { Text(stringResource(R.string.pair_cancel)) }
            },
        )
    }
}

@Composable
private fun QrImage(content: String) {
    val bitmap: ImageBitmap? by produceState<ImageBitmap?>(initialValue = null, content) {
        value = withContext(Dispatchers.Default) {
            runCatching {
                val m = QrCodeGenerator.matrix(content)
                Bitmap.createBitmap(QrCodeGenerator.pixels(m), m.width, m.height, Bitmap.Config.ARGB_8888)
                    .asImageBitmap()
            }.getOrNull()
        }
    }
    bitmap?.let {
        Image(
            bitmap = it,
            contentDescription = stringResource(R.string.pair_qr_desc),
            filterQuality = FilterQuality.None, // modüller keskin kalsın
            modifier = Modifier
                .size(280.dp)
                .background(Color.White),
        )
    }
}

/** [enabled] iken pencereyi FLAG_SECURE ile işaretler (ekran görüntüsü / son uygulamalar önizlemesi boş olur). */
@Composable
private fun SecureWindowWhile(enabled: Boolean) {
    val context = LocalContext.current
    DisposableEffect(enabled) {
        val window = context.findActivity()?.window
        if (enabled) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
