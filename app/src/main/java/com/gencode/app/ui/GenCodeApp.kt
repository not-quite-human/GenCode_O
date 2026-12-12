package com.gencode.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gencode.app.ui.navigation.GenCodeNavHost
import com.gencode.app.ui.settings.AppearanceSettings
import com.gencode.app.ui.theme.GenCodeTheme

@Composable
fun GenCodeApp(viewModel: AppViewModel, onDarkThemeChange: (Boolean) -> Unit = {}) {
    val animations by viewModel.animationsEnabled.collectAsStateWithLifecycle()
    val glass by viewModel.glassEnabled.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val dark = themeMode.isDark(isSystemInDarkTheme())
    // Sistem çubuklarının simge rengi de temaya uysun (MainActivity enableEdgeToEdge'i yeniden çağırır).
    LaunchedEffect(dark) { onDarkThemeChange(dark) }

    GenCodeTheme(darkTheme = dark, animationsEnabled = animations, glassEnabled = glass) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            val startDestination by viewModel.startDestination.collectAsStateWithLifecycle()
            val appMode by viewModel.appMode.collectAsStateWithLifecycle()

            // Açılış ekranı en az SPLASH_MIN_MS görünür, açılış rotası hazır olmadan da kapanmaz.
            // Döndürmede yeniden gösterilmesin diye durum kaydedilir.
            var splashDone by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                if (!splashDone) {
                    delay(SPLASH_MIN_MS)
                    splashDone = true
                }
            }
            val showSplash = !splashDone || startDestination == null

            // Açılış rotası hazır olana kadar hiçbir şey çizilmez; hazır olunca uygulama açılış ekranının
            // ARKASINDA kurulur ki açılış ekranı kalkınca ana ekran tam hazır olsun.
            startDestination?.let { start ->
                GenCodeNavHost(
                    startDestination = start,
                    currentMode = appMode,
                    onModeSelected = viewModel::setAppMode,
                    appearance = AppearanceSettings(
                        animationsEnabled = animations,
                        glassEnabled = glass,
                        themeMode = themeMode,
                        onThemeModeChange = viewModel::setThemeMode,
                        onAnimationsChange = viewModel::setAnimationsEnabled,
                        onGlassChange = viewModel::setGlassEnabled,
                    ),
                )
            }

            AnimatedVisibility(visible = showSplash, enter = EnterTransition.None, exit = fadeOut(tween(250))) {
                GenCodeSplash()
            }
        }
    }
}
