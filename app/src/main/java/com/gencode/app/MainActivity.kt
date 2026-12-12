package com.gencode.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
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

        // Sistem açılış ekranı yalnızca siyah zemindir (ikonu boş). Logo + "GenCode" yazısı Compose'taki
        // GenCodeSplash'te tam ortada çizilir; o da kayıtlı mod okunana kadar açık kalır. Sistem ekranı
        // kendi kapanış animasyonu olmadan hemen kaldırılır: bazı cihazlarda (MIUI/HyperOS) bu animasyon
        // logoyu kaydırıp ana ekranın üstünde bırakıyordu.
        splashScreen.setOnExitAnimationListener { it.remove() }

        // Sistem çubukları şeffaf; simge rengi uygulamanın temasına göre (sistemin temasına göre değil).
        applySystemBars(dark = true)
        setContent { GenCodeApp(viewModel, onDarkThemeChange = ::applySystemBars) }
    }

    private fun applySystemBars(dark: Boolean) {
        val style = if (dark) {
            SystemBarStyle.dark(Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }
}
