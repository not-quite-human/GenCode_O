// Kök build dosyası: eklentiler burada yalnızca tanımlanır, :app modülünde uygulanır.
// Not: AGP 9 Kotlin desteğini kendi içinde getirir, ayrı "kotlin-android" eklentisi gerekmez
// (Jetchat örneğiyle aynı yapı).
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
