package com.gencode.app

import android.app.Application
import com.gencode.app.core.settings.SettingsRepository
import com.gencode.app.core.settings.settingsDataStore
import com.gencode.app.server.termux.TermuxBridge

class GenCodeApplication : Application() {

    /** Uygulama genelinde tek DataStore örneği üzerinden çalışan ayar deposu. */
    val settingsRepository: SettingsRepository by lazy { SettingsRepository(settingsDataStore) }

    /** SUNUCU modu: Termux/OpenCode köprüsü (tek örnek). */
    val termuxBridge: TermuxBridge by lazy { TermuxBridge(this) }
}
