package com.gencode.app.client.chat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.client.chat.data.AssistantTextItem
import com.gencode.app.client.chat.data.ErrorItem
import com.gencode.app.client.chat.data.NoticeItem
import com.gencode.app.client.chat.data.NoticeKind
import com.gencode.app.client.chat.data.ReasoningItem
import com.gencode.app.client.chat.data.SendState
import com.gencode.app.client.chat.data.UserItem
import com.gencode.app.ui.components.MotionVisibility
import com.gencode.app.ui.theme.AssistantBubbleShape
import com.gencode.app.ui.theme.UserBubbleShape
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownHighlightedCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownHighlightedCodeFence
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.model.rememberMarkdownState
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.SyntaxThemes

// Baloncuk şekilleri ui/theme/Shape.kt'de (hiçbir köşe sivri değil).

@Composable
fun UserBubble(item: UserItem, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Column(horizontalAlignment = Alignment.End) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = UserBubbleShape,
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                SelectionContainer {
                    Text(item.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                }
            }
            when (item.sendState) {
                SendState.SENDING -> CircularProgressIndicator(Modifier.padding(top = 4.dp).size(12.dp), strokeWidth = 1.5.dp)
                SendState.FAILED -> Text(
                    stringResource(R.string.chat_send_failed, item.error.orEmpty()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp),
                )
                SendState.SENT -> Unit
            }
        }
    }
}

@Composable
fun AssistantBubble(item: AssistantTextItem, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = AssistantBubbleShape,
            modifier = Modifier.fillMaxWidth(0.97f),
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                SelectionContainer { MarkdownText(item.text) }
                if (item.streaming) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
        }
    }
}

/**
 * Markdown + sözdizimi renklendirmeli, başlıklı (dil adı + Kopyala düğmeli) kod blokları.
 * `retainState = true`: akış sırasında her yeni parçada içerik boşa dönüp zıplamasın diye eski çıktı, yenisi
 * hazır olana kadar gösterilir.
 */
@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier) {
    val dark = com.gencode.app.ui.theme.LocalDarkTheme.current
    val highlights = remember(dark) { Highlights.Builder().theme(SyntaxThemes.atom(darkMode = dark)) }
    val state = rememberMarkdownState(content = text, retainState = true)
    Markdown(
        markdownState = state,
        modifier = modifier.fillMaxWidth(),
        components = markdownComponents(
            codeBlock = {
                MarkdownHighlightedCodeBlock(content = it.content, node = it.node, highlightsBuilder = highlights, showHeader = true)
            },
            codeFence = {
                MarkdownHighlightedCodeFence(content = it.content, node = it.node, highlightsBuilder = highlights, showHeader = true)
            },
        ),
    )
}

/** Modelin düşünce metni: varsayılan kapalı, dokununca açılır. */
@Composable
fun ReasoningBlock(item: ReasoningItem, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Row(
            Modifier
                .clip(com.gencode.app.ui.theme.PillShape)
                .clickable { expanded = !expanded }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (item.streaming) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
            Text(
                stringResource(if (item.streaming) R.string.chat_reasoning_live else R.string.chat_reasoning),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null,
                Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        MotionVisibility(expanded) {
            SelectionContainer {
                Text(
                    item.text,
                    style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp, bottom = 4.dp),
                )
            }
        }
    }
}

@Composable
fun ErrorRow(item: ErrorItem, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.Warning, null)
            Column {
                Text(stringResource(R.string.chat_error_title, item.kind), style = MaterialTheme.typography.labelLarge)
                SelectionContainer { Text(item.message, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

/** Sohbet akışında ince bilgi satırı: sağlayıcı geçişi ("Gemini kotası doldu, OpenRouter'a geçildi") vb. */
@Composable
fun NoticeRow(item: NoticeItem, modifier: Modifier = Modifier) {
    val color = if (item.kind == NoticeKind.PROVIDERS_EXHAUSTED) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Filled.Info, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
        Text(item.text, style = MaterialTheme.typography.labelSmall, color = color)
    }
}
