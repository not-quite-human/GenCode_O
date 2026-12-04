package com.gencode.app.client

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import kotlinx.coroutines.launch

private enum class ClientTab(val label: Int, val icon: ImageVector) {
    CHAT(R.string.chat_tab_chat, Icons.Filled.Email),
    FILES(R.string.chat_tab_files, Icons.Filled.Home),
    MODELS(R.string.chat_tab_models, Icons.Filled.Build),
}

/**
 * KUMANDA modunun bağlıyken görünen ana kabuğu: alt navigasyon (Sohbet | Dosyalar | Modeller) ve
 * Sohbet sekmesinde sol çekmece (oturum listesi). Dosyalar sekmesi [FilesScreen]; Modeller şimdilik boş.
 *
 * ViewModel, Nav grafiğindeki ClientRoute girişine bağlıdır: sekme/Ayarlar geçişlerinde ve ekran
 * döndürmede SSE bağlantısı ve bellekteki sohbet geçmişi korunur.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ClientMainScreen(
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

    BackHandler(enabled = drawerState.isOpen) { scope.launch { drawerState.close() } }

    // Tek seferlik hata bildirimleri.
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(vm) {
        vm.messages.collect { m -> snackbar.showSnackbar(context.getString(m.res, m.raw ?: m.arg ?: "")) }
    }

    // Klavye açıkken alt navigasyonu gizle: yazı kutusu doğrudan klavyenin üstüne otursun.
    val imeVisible = WindowInsets.isImeVisible

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = tab == ClientTab.CHAT.ordinal,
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
            )
        },
        modifier = modifier,
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!imeVisible) {
                    NavigationBar {
                        ClientTab.entries.forEach { t ->
                            NavigationBarItem(
                                selected = tab == t.ordinal,
                                onClick = { tab = t.ordinal },
                                icon = { Icon(t.icon, contentDescription = null) },
                                label = { Text(stringResource(t.label)) },
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            val content = Modifier.fillMaxSize().padding(innerPadding)
            when (ClientTab.entries[tab]) {
                ClientTab.CHAT -> ChatScreen(
                    state = state,
                    onOpenDrawer = { scope.launch { drawerState.open() } },
                    onOpenServers = onOpenServers,
                    onOpenSettings = onOpenSettings,
                    onDraftChange = vm::setDraft,
                    onSend = vm::send,
                    onStop = vm::stop,
                    onPermission = { item, decision -> vm.replyPermission(item.sessionId, item.permissionId, decision) },
                    onReconnectNow = vm::reconnectNow,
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
                ClientTab.MODELS -> Box(content, contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.chat_coming_soon))
                }
            }
        }
    }
}
