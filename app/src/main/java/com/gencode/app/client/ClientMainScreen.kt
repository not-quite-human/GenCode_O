package com.gencode.app.client

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.gencode.app.R
import com.gencode.app.client.chat.ChatViewModel
import com.gencode.app.client.chat.ui.ChatScreen
import com.gencode.app.client.chat.ui.SessionDrawerContent
import com.gencode.app.client.files.FilesViewModel
import com.gencode.app.client.files.ui.FilesScreen
import com.gencode.app.client.models.ModelsViewModel
import com.gencode.app.client.models.ui.ModelsScreen
import com.gencode.app.ui.components.GlassNavItem
import com.gencode.app.ui.components.GlassNavigationBar
import com.gencode.app.ui.components.glassSource
import com.gencode.app.ui.components.rememberGlassState
import kotlinx.coroutines.launch

private enum class ClientTab(val label: Int, val icon: ImageVector) {
    CHAT(R.string.chat_tab_chat, Icons.Filled.Email),
    FILES(R.string.chat_tab_files, Icons.AutoMirrored.Filled.List),
    GIT(R.string.chat_tab_git, com.gencode.app.ui.components.AppIcons.Git),
    TERMINAL(R.string.chat_tab_terminal, com.gencode.app.ui.components.AppIcons.Terminal),
    MODELS(R.string.chat_tab_models, Icons.Filled.Build),
}

/**
 * KUMANDA modunun bağlıyken görünen ana kabuğu: alt navigasyon (Sohbet | Dosyalar | Modeller) ve
 * Sohbet sekmesinde sol çekmece (oturum listesi). Dosyalar sekmesi [FilesScreen], Modeller sekmesi [ModelsScreen]
 * (sağlayıcı öncelik sırası ve kota durumu).
 *
 * ViewModel, Nav grafiğindeki ClientRoute girişine bağlıdır: sekme/Ayarlar geçişlerinde ve ekran
 * döndürmede SSE bağlantısı ve bellekteki sohbet geçmişi korunur.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ClientMainScreen(
    clientVm: ClientViewModel,
    onOpenServers: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val vm: ChatViewModel = viewModel(factory = ChatViewModel.Factory)
    val state by vm.ui.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableIntStateOf(ClientTab.CHAT.ordinal) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val glass = rememberGlassState()

    BackHandler(enabled = drawerState.isOpen) { scope.launch { drawerState.close() } }

    // Ekip ekranı Sohbet sekmesinin içinde açılır (alt çubukta yeni sekme yok); geri tuşu sohbete döner.
    var teamOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = teamOpen && tab == ClientTab.CHAT.ordinal && !drawerState.isOpen) { teamOpen = false }

    // Tek seferlik hata bildirimleri.
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(vm) {
        vm.messages.collect { m -> snackbar.showSnackbar(context.getString(m.res, m.raw ?: m.arg ?: "")) }
    }

    // Tabletteki OpenCode çökmüşse (kullanıcı durdurmadıysa) tek dokunuşla yeniden başlatma önerisi.
    val clientUi by clientVm.ui.collectAsStateWithLifecycle()

    // Sunucular arasında hızlı geçiş (Sohbet menüsünden).
    var switcher by rememberSaveable { mutableStateOf(false) }
    if (switcher) {
        ServerSwitcherSheet(
            ui = clientUi,
            onMonitor = clientVm::monitorOthers,
            onSelect = { switcher = false; clientVm.select(it) },
            onManage = { switcher = false; onOpenServers() },
            onDismiss = { switcher = false },
        )
    }
    val openCodeDown = clientUi.remote?.let { !it.openCodeRunning && !it.paused } == true
    LaunchedEffect(openCodeDown) {
        if (!openCodeDown) return@LaunchedEffect
        val r = snackbar.showSnackbar(
            message = context.getString(R.string.power_down_banner),
            actionLabel = context.getString(R.string.power_restart_short),
            duration = SnackbarDuration.Indefinite,
            withDismissAction = true,
        )
        if (r == SnackbarResult.ActionPerformed) {
            clientVm.restartRemote()
            snackbar.showSnackbar(context.getString(R.string.power_restarting))
        }
    }

    // Bildirim izni (Android 13+): uzun iş bitince / yapay zekâ soru sorunca haber verebilmek için.
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        val notifPermission = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
        ) { }
        var askedNotif by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.POST_NOTIFICATIONS,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted && !askedNotif) {
                askedNotif = true
                notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // Bildirime dokunulunca: ilgili oturumu aç.
    val activity = androidx.activity.compose.LocalActivity.current as? androidx.activity.ComponentActivity
    androidx.compose.runtime.DisposableEffect(activity) {
        fun handle(intent: android.content.Intent?) {
            val id = intent?.getStringExtra(com.gencode.app.client.notify.ChatNotifier.EXTRA_SESSION_ID) ?: return
            intent.removeExtra(com.gencode.app.client.notify.ChatNotifier.EXTRA_SESSION_ID)
            vm.selectSession(id)
            tab = ClientTab.CHAT.ordinal
        }
        handle(activity?.intent)
        val listener = androidx.core.util.Consumer<android.content.Intent> { handle(it) }
        activity?.addOnNewIntentListener(listener)
        onDispose { activity?.removeOnNewIntentListener(listener) }
    }

    // Yapay zekânın değiştirdiği dosyalar (renkli diff).
    val changes by vm.changes.collectAsStateWithLifecycle()
    changes?.let { c ->
        com.gencode.app.client.chat.ui.ChangesSheet(state = c, onScope = vm::openChanges, onDismiss = vm::closeChanges)
    }

    // Klavye açıkken alt navigasyonu gizle: yazı kutusu doğrudan klavyenin üstüne otursun.
    val imeVisible = WindowInsets.isImeVisible

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = tab == ClientTab.CHAT.ordinal && !teamOpen,
        drawerContent = {
            SessionDrawerContent(
                state = state,
                onSelect = {
                    vm.selectSession(it.id)
                    scope.launch { drawerState.close() }
                },
                onNewSession = {
                    vm.newSession()
                    scope.launch { drawerState.close() }
                },
                onRefresh = vm::refreshSessions,
                onQuery = vm::setQuery,
                onDelete = { vm.deleteSession(it.id) },
                onAssign = { s, g -> vm.assignGroup(s.id, g) },
                onCreateGroup = vm::createGroup,
                onDeleteGroup = vm::deleteGroup,
            )
        },
        modifier = modifier,
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!imeVisible) {
                    // Yüzen cam hap sekme çubuğu (Haze); içerik kaynağı aşağıdaki glassSource.
                    GlassNavigationBar(state = glass) {
                        ClientTab.entries.forEach { t ->
                            GlassNavItem(
                                selected = tab == t.ordinal,
                                onClick = { tab = t.ordinal },
                                icon = t.icon,
                                label = stringResource(t.label),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            // Klavye açılınca içerik (özellikle yazı kutusu) klavyenin üstüne çıksın: IME boşluğu burada, tek yerde eklenir.
            val content = Modifier.fillMaxSize().glassSource(glass).padding(innerPadding).consumeWindowInsets(innerPadding).imePadding()
            when (ClientTab.entries[tab]) {
                ClientTab.CHAT -> if (teamOpen) {
                    val teamVm: com.gencode.app.client.team.TeamViewModel =
                        viewModel(factory = com.gencode.app.client.team.TeamViewModel.Factory)
                    com.gencode.app.client.team.ui.TeamScreen(
                        vm = teamVm,
                        onBack = { teamOpen = false },
                        onOpenServers = onOpenServers,
                        modifier = content,
                    )
                } else ChatScreen(
                    state = state,
                    onOpenDrawer = { scope.launch { drawerState.open() } },
                    onOpenServers = onOpenServers,
                    onSwitchServer = { switcher = true },
                    activeServerName = clientUi.servers.firstOrNull { it.id == clientUi.activeId }?.name,
                    onOpenSettings = onOpenSettings,
                    onDraftChange = vm::setDraft,
                    onSend = vm::send,
                    onStop = vm::stop,
                    onPermission = { item, decision -> vm.replyPermission(item.sessionId, item.permissionId, decision) },
                    onForm = { item, answer -> vm.replyForm(item.sessionId, item.formId, answer) },
                    onReconnectNow = vm::reconnectNow,
                    onVariant = vm::setVariant,
                    onOpenChanges = { vm.openChanges() },
                    onOpenModels = vm::refreshModels,
                    onPickModel = vm::pickModel,
                    onOpenTeam = { teamOpen = true },
                    modifier = content,
                )
                ClientTab.FILES -> {
                    // ViewModel ilk açılışta oluşur; sonra sekme/Ayarlar geçişlerinde korunur.
                    val filesVm: FilesViewModel = viewModel(factory = FilesViewModel.Factory)
                    FilesScreen(
                        vm = filesVm,
                        onAskOpenCode = { prompt, mapped ->
                            vm.appendToDraft(prompt)
                            tab = ClientTab.CHAT.ordinal
                            if (!mapped) scope.launch { snackbar.showSnackbar(context.getString(R.string.files_ask_unmapped)) }
                        },
                        onOpenServers = onOpenServers,
                        modifier = content,
                    )
                }
                ClientTab.GIT -> {
                    val gitVm: com.gencode.app.client.git.GitViewModel =
                        viewModel(factory = com.gencode.app.client.git.GitViewModel.Factory)
                    LaunchedEffect(gitVm) { gitVm.messages.collect { snackbar.showSnackbar(it) } }
                    val dirs = remember(state.sessions) { state.sessions.mapNotNull { it.directory }.distinct() }
                    // GitHub ViewModel'i yalnızca "GitHub görevleri" bölümü ilk açıldığında oluşur.
                    com.gencode.app.client.git.ui.GitTab(
                        gitVm = gitVm,
                        gitHubVm = { viewModel(factory = com.gencode.app.client.github.GitHubViewModel.Factory) },
                        suggestions = dirs,
                        onOpenServers = onOpenServers,
                        modifier = content,
                    )
                }
                ClientTab.TERMINAL -> {
                    val termVm: com.gencode.app.client.terminal.TerminalViewModel =
                        viewModel(factory = com.gencode.app.client.terminal.TerminalViewModel.Factory)
                    com.gencode.app.client.terminal.ui.TerminalScreen(
                        vm = termVm,
                        onOpenServers = onOpenServers,
                        modifier = content,
                    )
                }
                ClientTab.MODELS -> {
                    val modelsVm: ModelsViewModel = viewModel(factory = ModelsViewModel.Factory)
                    ModelsScreen(vm = modelsVm, onOpenServers = onOpenServers, modifier = content)
                }
            }
        }
    }
}
