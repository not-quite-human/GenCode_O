package com.gencode.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.gencode.app.ui.AppViewModel
import com.gencode.app.ui.GenCodeApp

class MainActivity : ComponentActivity() {

    private val viewModel: AppViewModel by viewModels { AppViewModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)

        // Kayıtlı mod DataStore'dan okunana kadar splash açık kalır; böylece
        // "Bu cihaz ne olacak?" ekranı yanlışlıkla bir an görünmez.
        splashScreen.setKeepOnScreenCondition { viewModel.startDestination.value == null }

        enableEdgeToEdge()
        setContent { GenCodeApp(viewModel) }
    }
}
