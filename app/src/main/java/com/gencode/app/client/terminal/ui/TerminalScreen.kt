package com.gencode.app.client.terminal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gencode.app.R
import com.gencode.app.client.terminal.TerminalStatus
import com.gencode.app.client.terminal.TerminalTab
import com.gencode.app.client.terminal.TerminalViewModel
import com.gencode.app.client.terminal.data.TerminalEmulator
import com.gencode.app.client.terminal.data.TerminalKeys

private val TermFontSize = 12.sp

// Terminal, uygulama teması ne olursa olsun gerçek bir terminal gibi siyah zemin üzerinde açık renkli yazıdır.
private val TermBg = Color.Black
private val TermFg = Color(0xFFE6E6EA)
private val TermDim = Color(0xFF8A8A94)
private val TermBar = Color(0xFF141417)
private val TermKey = Color(0xFF232329)
private val TermError = Color(0xFFFF6B81)
private val TermOk = Color(0xFF5EEAD4)
private val TermWait = Color(0xFFFFC56B)

/**
 * Terminal sekmesi: sunucudaki kabuğun canlı ekranı tüm alanı kaplar. Ekrana dokununca klavye açılır ve yazılan her
 * karakter doğrudan kabuğa gider (ayrı bir yazı kutusu yoktur). Klavyenin hemen üstünde tek satırlık ek tuşlar
 * (Esc, Tab, Ctrl, oklar) durur. Başlıktaki "+" yeni bir terminal sekmesi açar.
 */
@Composable
fun TerminalScreen(vm: TerminalViewModel, onOpenServers: () -> Unit, modifier: Modifier = Modifier) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val active = ui.active

    Column(modifier.fillMaxSize().background(TermBg)) {
        Header(
            tabs = ui.tabs,
            active = active,
            canAdd = ui.serverConnected,
            onSelect = vm::select,
            onClose = vm::closeTab,
            onAdd = vm::newTab,
        )

        if (!ui.serverConnected) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.term_not_connected), color = TermDim)
                Button(onClick = onOpenServers, modifier = Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.files_servers)) }
            }
            return@Column
        }

        if (active != null && (active.status == TerminalStatus.ERROR || active.status == TerminalStatus.EXITED)) {
            StatusStrip(active, onAction = { vm.retry(active.key) })
        }

        val session = active?.let { vm.session(it.key) }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clickable(indication = null, interactionSource = null) {
                    focus.requestFocus()
                    keyboard?.show()
                },
        ) {
            if (session != null) {
                TerminalView(vm = vm, session = session, modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 2.dp))
                // Sekme değişince yazı tamponu sıfırlansın.
                androidx.compose.runtime.key(session.key) { HiddenInput(vm = vm, ctrl = ui.ctrl, focus = focus) }
            }
        }

        ExtraKeys(ctrl = ui.ctrl, onKey = vm::key, onCtrl = vm::toggleCtrl)
    }
}

/** İnce başlık: "Terminal", bağlantı noktası, birden çok terminal varsa sekmeler ve "+". */
@Composable
private fun Header(
    tabs: List<TerminalTab>,
    active: TerminalTab?,
    canAdd: Boolean,
    onSelect: (Long) -> Unit,
    onClose: (Long) -> Unit,
    onAdd: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(44.dp).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.term_title), color = TermFg, style = MaterialTheme.typography.titleMedium)
        if (active != null) StatusDot(active.status, Modifier.padding(start = 8.dp))
        Row(
            Modifier.weight(1f).padding(start = 12.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (tabs.size > 1) {
                tabs.forEach { t -> TabChip(t, selected = t.key == active?.key, onSelect = { onSelect(t.key) }, onClose = { onClose(t.key) }) }
            }
        }
        IconButton(onClick = onAdd, enabled = canAdd) {
            Icon(Icons.Filled.Add, stringResource(R.string.term_new), tint = if (canAdd) TermFg else TermDim)
        }
    }
}

@Composable
private fun StatusDot(status: TerminalStatus, modifier: Modifier = Modifier) {
    val color = when (status) {
        TerminalStatus.OPEN -> TermOk
        TerminalStatus.CONNECTING -> TermWait
        TerminalStatus.ERROR -> TermError
        TerminalStatus.EXITED, TerminalStatus.DISCONNECTED -> TermDim
    }
    val label = stringResource(
        when (status) {
            TerminalStatus.OPEN -> R.string.term_status_open
            TerminalStatus.CONNECTING -> R.string.term_status_connecting
            TerminalStatus.EXITED -> R.string.term_status_exited
            TerminalStatus.ERROR -> R.string.term_status_error
            TerminalStatus.DISCONNECTED -> R.string.term_status_disconnected
        },
    )
    Box(modifier.size(8.dp).background(color, CircleShape).semantics { contentDescription = label })
}

/** Sekme: numarası ve durumu; seçili olanda kapatma (×) düğmesi. */
@Composable
private fun TabChip(tab: TerminalTab, selected: Boolean, onSelect: () -> Unit, onClose: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier
            .height(30.dp)
            .background(if (selected) TermKey else Color.Transparent, shape)
            .clickable(onClick = onSelect)
            .padding(start = 10.dp, end = if (selected) 2.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(tab.status)
        Text(
            tab.number.toString(),
            color = if (selected) TermFg else TermDim,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            modifier = Modifier.padding(start = 6.dp),
        )
        if (selected) {
            Box(
                Modifier.size(28.dp).clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Close, stringResource(R.string.term_close), tint = TermDim, modifier = Modifier.size(14.dp))
            }
        }
    }
}

/** Hata ya da kabuk kapandı bilgisi: ince, tek satırlık şerit. Bağlantı kurulunca kaybolur. */
@Composable
private fun StatusStrip(tab: TerminalTab, onAction: () -> Unit) {
    val exited = tab.status == TerminalStatus.EXITED
    val color = if (exited) TermDim else TermError
    Row(
        Modifier.fillMaxWidth().height(32.dp).background(color.copy(alpha = 0.14f)).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (exited) stringResource(R.string.term_exited_hint) else tab.error ?: stringResource(R.string.term_status_error),
            color = color,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box(
            Modifier.fillMaxHeight().clickable(onClick = onAction).padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(if (exited) R.string.term_new_shell else R.string.client_retry),
                color = TermFg,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** Öykünücünün ekranı. Boyut, alanın ölçüsünden ve tek bir karakterin genişliğinden hesaplanır. */
@Composable
private fun TerminalView(vm: TerminalViewModel, session: TerminalViewModel.Session, modifier: Modifier) {
    val version by session.version.collectAsStateWithLifecycle()
    val textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = TermFontSize, lineHeight = TermFontSize * 1.25f, color = TermFg)
    val measurer = rememberTextMeasurer()
    val cell = remember(textStyle) { measurer.measure("M", textStyle).size }
    val density = LocalDensity.current

    BoxWithConstraints(modifier) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val cols = if (cell.width > 0) (widthPx / cell.width).toInt() else 80
        val rows = if (cell.height > 0) (heightPx / cell.height).toInt() else 24
        LaunchedEffect(cols, rows) { if (cols > 0 && rows > 0) vm.resize(cols, rows) }

        val snapshot = remember(session, version) { session.emulator.snapshot() }
        val count = snapshot.rows.size
        val list = remember(session) { LazyListState() }
        // Yeni çıktı gelince en alta in (kullanıcı yukarı kaydırmışsa dokunma).
        var follow by remember(session) { mutableStateOf(true) }
        LaunchedEffect(list, list.isScrollInProgress) {
            if (!list.isScrollInProgress) {
                val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                follow = last >= count - 2
            }
        }
        LaunchedEffect(list, count, version) {
            if (follow && count > 0) list.scrollToItem(count - 1)
        }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
            items(count) { i ->
                // Yalnızca görünen satırlar renklendirilir; satır değişmediyse önbellekten gelir.
                val row = snapshot.rows[i]
                val cursor = if (snapshot.cursorVisible && i == snapshot.cursorRow) snapshot.cursorCol else null
                val line = remember(row, cursor) { render(row, cursor, dark = true) }
                Text(line, style = textStyle, softWrap = false, maxLines = 1)
            }
        }
    }
}

/** Bir satırı renkli metne çevirir; imleç hücresi ters renkle çizilir. */
private fun render(row: TerminalEmulator.Row, cursorCol: Int?, dark: Boolean): AnnotatedString {
    val text = if (cursorCol != null && cursorCol >= row.text.length) row.text.padEnd(cursorCol + 1) else row.text
    return buildAnnotatedString {
        append(text)
        row.runs.forEach { r -> addStyle(spanFor(r.style, dark), r.start, r.end.coerceAtMost(text.length)) }
        if (cursorCol != null && cursorCol < text.length) {
            addStyle(
                SpanStyle(background = if (dark) Color(0xFFE6E6EA) else Color(0xFF111114), color = if (dark) Color.Black else Color.White),
                cursorCol,
                cursorCol + 1,
            )
        }
    }
}

private fun spanFor(s: TerminalEmulator.Style, dark: Boolean): SpanStyle {
    var fg = s.fg.takeIf { it >= 0 }?.let { ansiColor(it, dark, s.bold) }
    var bg = s.bg.takeIf { it >= 0 }?.let { ansiColor(it, dark, false) }
    if (s.inverse) {
        val defFg = if (dark) Color(0xFFE6E6EA) else Color(0xFF111114)
        val defBg = if (dark) Color.Black else Color.White
        val f = fg ?: defFg
        fg = bg ?: defBg
        bg = f
    }
    return SpanStyle(
        color = fg ?: Color.Unspecified,
        background = bg ?: Color.Unspecified,
        fontWeight = if (s.bold) FontWeight.Bold else null,
        textDecoration = if (s.underline) TextDecoration.Underline else null,
    )
}

// xterm'in 16 rengi; açık temada okunurluk için koyulaştırılmış.
private val DarkPalette = longArrayOf(
    0xFF2E2E33, 0xFFFF6B81, 0xFF5EEAD4, 0xFFFFC56B, 0xFF7AA2F7, 0xFFC792EA, 0xFF7FDBCA, 0xFFD6D6DC,
    0xFF6B6B75, 0xFFFF8FA0, 0xFF8BF5E3, 0xFFFFD98F, 0xFF9DB9FF, 0xFFDDB2F5, 0xFFA8EFE0, 0xFFFFFFFF,
)
private val LightPalette = longArrayOf(
    0xFF1C1C21, 0xFFC0264A, 0xFF0F766E, 0xFF9A5B00, 0xFF2952C4, 0xFF8A3FB8, 0xFF0E7490, 0xFF5E5E68,
    0xFF4A4A52, 0xFFE0405F, 0xFF139A8F, 0xFFB86E00, 0xFF3F6BE0, 0xFFA352D4, 0xFF1590AE, 0xFF111114,
)

private fun ansiColor(c: Int, dark: Boolean, bold: Boolean): Color {
    if (c and TerminalEmulator.RGB_FLAG != 0) return Color(0xFF000000 or (c and 0xFFFFFF).toLong())
    val palette = if (dark) DarkPalette else LightPalette
    return when (c) {
        in 0..7 -> Color(palette[if (bold) c + 8 else c])
        in 8..15 -> Color(palette[c])
        in 16..231 -> {
            val i = c - 16
            fun level(v: Int) = if (v == 0) 0 else 55 + v * 40
            Color(level(i / 36), level((i / 6) % 6), level(i % 6))
        }
        in 232..255 -> { val g = 8 + (c - 232) * 10; Color(g, g, g) }
        else -> Color.Unspecified
    }
}

/** Klavyenin hemen üstündeki tek satır: Esc, Tab, Ctrl (yapışkan) ve oklar. Kaydırma yok, tuşlar eşit genişlikte. */
@Composable
private fun ExtraKeys(ctrl: Boolean, onKey: (String) -> Unit, onCtrl: () -> Unit) {
    val keys = listOf(
        "Esc" to TerminalKeys.ESC, "Tab" to TerminalKeys.TAB, null to "",
        "←" to TerminalKeys.LEFT, "↑" to TerminalKeys.UP, "↓" to TerminalKeys.DOWN, "→" to TerminalKeys.RIGHT,
    )
    Row(
        Modifier.fillMaxWidth().background(TermBar).padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        keys.forEach { (label, seq) ->
            if (label == null) {
                KeyButton("Ctrl", active = ctrl, onClick = onCtrl, modifier = Modifier.weight(1f))
            } else {
                KeyButton(label, active = false, onClick = { onKey(seq) }, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun KeyButton(label: String, active: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier
            .height(34.dp)
            .background(if (active) colors.primary else TermKey, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (active) colors.onPrimary else TermFg,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
        )
    }
}

/**
 * Görünmez yazı alanı: klavyeden gelen her karakter anında kabuğa gider, ekranda yalnızca terminal görünür.
 * Tampon Enter'a kadar yazılanı tutar; klavye kelime düzeltirse fark DEL + yeni harfler olarak gider. Donanım
 * klavyesinde oklar, Tab, Esc ve Enter da çalışır.
 */
@Composable
private fun HiddenInput(vm: TerminalViewModel, ctrl: Boolean, focus: FocusRequester) {
    var text by remember { mutableStateOf("") }
    fun submit() {
        vm.input(TerminalKeys.ENTER)
        text = ""
    }
    BasicTextField(
        value = text,
        onValueChange = { new ->
            if (new.contains('\n')) {
                vm.input(TerminalKeys.diff(text, new.substringBefore('\n')))
                submit()
            } else {
                val d = TerminalKeys.diff(text, new)
                vm.input(d)
                // Ctrl ile gönderilen karakter (ör. Ctrl+C) tamponda kalmasın.
                text = if (ctrl && d.length == 1 && new.length > text.length) "" else new
            }
        },
        singleLine = true,
        textStyle = TextStyle(color = Color.Transparent),
        cursorBrush = SolidColor(Color.Transparent),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Send,
        ),
        keyboardActions = KeyboardActions(onSend = { submit() }),
        modifier = Modifier
            .size(1.dp)
            .alpha(0f)
            .focusRequester(focus)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val seq = when (e.key) {
                    Key.Enter, Key.NumPadEnter -> { submit(); return@onPreviewKeyEvent true }
                    Key.Tab -> TerminalKeys.TAB
                    Key.Escape -> TerminalKeys.ESC
                    Key.DirectionUp -> TerminalKeys.UP
                    Key.DirectionDown -> TerminalKeys.DOWN
                    Key.DirectionLeft -> TerminalKeys.LEFT
                    Key.DirectionRight -> TerminalKeys.RIGHT
                    Key.Backspace -> if (text.isEmpty()) TerminalKeys.BACKSPACE else null
                    else -> null
                }
                if (seq != null) { vm.key(seq); true } else false
            },
    )
}
