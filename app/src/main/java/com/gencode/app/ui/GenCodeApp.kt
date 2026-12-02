package com.gencode.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gencode.app.ui.navigation.GenCodeNavHost
import com.gencode.app.ui.theme.GenCodeTheme

@Composable
fun GenCodeApp(viewModel: AppViewModel) {
    GenCodeTheme {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            val startDestination by viewModel.startDestination.collectAsStateWithLifecycle()
            val appMode by viewModel.appMode.collectAsStateWithLifecycle()

            // Açılış rotası hazır olana kadar (splash açıkken) hiçbir şey çizilmez.
            startDestination?.let { start ->
                GenCodeNavHost(
                    startDestination = start,
                    currentMode = appMode,
                    onModeSelected = viewModel::setAppMode,
                )
            }
        }
    }
}
