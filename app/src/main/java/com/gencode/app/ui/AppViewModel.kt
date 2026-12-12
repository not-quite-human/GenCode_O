package com.gencode.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gencode.app.GenCodeApplication
import com.gencode.app.core.model.AppMode
import com.gencode.app.core.settings.SettingsRepository
import com.gencode.app.core.settings.ThemeMode
import com.gencode.app.ui.navigation.toRoute
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AppViewModel(private val settings: SettingsRepository) : ViewModel() {

    /**
     * Açılış rotası. DataStore yalnızca BİR KEZ okunur; mod sonradan değişse de açılış rotası
     * değişmez (sonraki geçişleri NavController yapar). Okunana kadar null.
     */
    val startDestination: StateFlow<Any?> = flow { emit(settings.appMode.first().toRoute()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Kayıtlı mod (canlı). */
    val appMode: StateFlow<AppMode?> = settings.appMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Görünüm ayarları. İlk okuma bitene kadar varsayılanlar (animasyon kapalı, cam açık). */
    val animationsEnabled: StateFlow<Boolean> = settings.animationsEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val glassEnabled: StateFlow<Boolean> = settings.glassEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** Tema seçimi. İlk okuma bitene kadar varsayılan (koyu). */
    val themeMode: StateFlow<ThemeMode> = settings.themeMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, ThemeMode.DEFAULT)

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settings.setThemeMode(mode) }
    }

    fun setAnimationsEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.setAnimationsEnabled(enabled) }
    }

    fun setGlassEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.setGlassEnabled(enabled) }
    }

    fun setAppMode(mode: AppMode) {
        viewModelScope.launch { settings.setAppMode(mode) }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as GenCodeApplication
                AppViewModel(app.settingsRepository)
            }
        }
    }
}
