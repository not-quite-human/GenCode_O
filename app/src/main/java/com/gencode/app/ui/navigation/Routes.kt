package com.gencode.app.ui.navigation

import com.gencode.app.core.model.AppMode
import kotlinx.serialization.Serializable

// Navigation Compose'un tip güvenli (kotlinx.serialization) rotaları.

/** "Bu cihaz ne olacak?" ekranı. */
@Serializable
data object ModeSelectRoute

/** SUNUCU modu ana ekranı. */
@Serializable
data object ServerRoute

/** KUMANDA modu ana ekranı. */
@Serializable
data object ClientRoute

/** Ayarlar (mod değiştirme). */
@Serializable
data object SettingsRoute

/** Kayıtlı moda göre açılış rotası; null = henüz seçim yok. */
fun AppMode?.toRoute(): Any = when (this) {
    AppMode.SERVER -> ServerRoute
    AppMode.CLIENT -> ClientRoute
    null -> ModeSelectRoute
}
