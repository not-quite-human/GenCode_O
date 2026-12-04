package com.gencode.app.client.chat.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.client.chat.data.PermissionItem
import com.gencode.app.client.chat.data.PermissionStatus
import com.gencode.app.client.chat.data.permissionDiff
import com.gencode.app.client.chat.data.string
import com.gencode.app.core.api.PermissionDecision

/**
 * İzin isteği kartı. Bekleyen istek belirgindir (vurgulu kenarlık + renkli zemin); yanıtlanınca tek satıra iner.
 * "Bu oturum için hep onayla" → [PermissionDecision.ALWAYS].
 */
@Composable
fun PermissionCard(
    item: PermissionItem,
    onDecision: (PermissionDecision) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (item.status == PermissionStatus.RESOLVED) {
        ResolvedRow(item, modifier)
        return
    }
    val diff = remember(item.metadata) { item.metadata?.permissionDiff() }
    val command = remember(item.metadata) { item.metadata?.string("command", "cmd") }
    val busy = item.status == PermissionStatus.SENDING

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        border = BorderStroke(2.dp, MaterialTheme.colorScheme.tertiary),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                Text(
                    stringResource(R.string.chat_perm_title, item.action.ifBlank { "?" }),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            item.message?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
            }
            item.resources.take(MAX_RESOURCES).forEach {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.resources.size > MAX_RESOURCES) {
                Text("+${item.resources.size - MAX_RESOURCES}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
            }
            if (command != null && command !in item.resources) MonoBlock(command)
            if (diff != null && diff.isNotEmpty()) DiffView(diff, maxLines = 120)

            item.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.chat_perm_sending), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onDecision(PermissionDecision.ONCE) }, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.chat_perm_allow))
                    }
                    OutlinedButton(onClick = { onDecision(PermissionDecision.REJECT) }, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.chat_perm_deny))
                    }
                }
                TextButton(onClick = { onDecision(PermissionDecision.ALWAYS) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.chat_perm_always))
                }
            }
        }
    }
}

@Composable
private fun ResolvedRow(item: PermissionItem, modifier: Modifier) {
    val denied = item.decision == PermissionDecision.REJECT
    val label = when (item.decision) {
        PermissionDecision.REJECT -> R.string.chat_perm_denied
        PermissionDecision.ALWAYS -> R.string.chat_perm_always_allowed
        else -> R.string.chat_perm_allowed
    }
    Row(
        modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            if (denied) Icons.Filled.Close else Icons.Filled.Check, null, Modifier.size(16.dp),
            tint = if (denied) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        )
        Text(
            buildString {
                append(item.action.ifBlank { "izin" })
                item.resources.firstOrNull()?.let { append(": ").append(it) }
            },
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text("· " + stringResource(label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private const val MAX_RESOURCES = 6
