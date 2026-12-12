package com.gencode.app.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.ui.Modifier
import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.gencode.app.client.ClientHomeScreen
import com.gencode.app.core.model.AppMode
import com.gencode.app.server.ServerHomeScreen
import com.gencode.app.ui.selection.ModeSelectionScreen
import com.gencode.app.ui.settings.AppearanceSettings
import com.gencode.app.ui.settings.SettingsScreen

/**
 * Uygulamanın tek navigasyon grafiği.
 *
 * @param startDestination DataStore'daki moda göre önceden hesaplanmış açılış rotası.
 * @param currentMode Kayıtlı mod (Ayarlar ekranında seçili olanı göstermek için).
 * @param onModeSelected Seçilen modu kalıcı olarak kaydeder.
 * @param appearance Görünüm ayarları; animasyonlar kapalıyken ekran geçişleri anında olur.
 */
@Composable
fun GenCodeNavHost(
    startDestination: Any,
    currentMode: AppMode?,
    onModeSelected: (AppMode) -> Unit,
    appearance: AppearanceSettings,
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
) {
    val animate = appearance.animationsEnabled
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
        enterTransition = { if (animate) fadeIn() else EnterTransition.None },
        exitTransition = { if (animate) fadeOut() else ExitTransition.None },
        popEnterTransition = { if (animate) fadeIn() else EnterTransition.None },
        popExitTransition = { if (animate) fadeOut() else ExitTransition.None },
    ) {
        composable<ModeSelectRoute> {
            ModeSelectionScreen(
                onModeSelected = { mode ->
                    onModeSelected(mode)
                    navController.navigateToMode(mode)
                },
            )
        }
        composable<ServerRoute> {
            ServerHomeScreen(onOpenSettings = { navController.navigate(SettingsRoute) })
        }
        composable<ClientRoute> {
            ClientHomeScreen(onOpenSettings = { navController.navigate(SettingsRoute) })
        }
        composable<SettingsRoute> {
            SettingsScreen(
                currentMode = currentMode,
                appearance = appearance,
                onModeSelected = { mode ->
                    if (mode == currentMode) {
                        navController.popBackStack()
                    } else {
                        onModeSelected(mode)
                        navController.navigateToMode(mode)
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }
    }
}

/** Mod ekranına geçer ve geri yığınını temizler (geri tuşu seçim ekranına dönmesin). */
private fun NavController.navigateToMode(mode: AppMode) {
    navigate(mode.toRoute()) {
        popUpTo(graph.id) { inclusive = true }
        launchSingleTop = true
    }
}
