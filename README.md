# GenCode

Kotlin + Jetpack Compose ile yazılmış tek bir Android uygulaması, iki mod:

- **Sunucu (tablet):** Termux/proot-distro içindeki OpenCode'u yönetir, Ktor ile HTTP API sunar.
- **Kumanda (telefon):** Tailscale IP'si üzerinden sunucuya bağlanır (Sohbet, Dosyalar, Modeller).

Bu iskelet: mod seçim ekranı, DataStore'a kayıt, açılışta doğrudan ilgili moda geçiş, Ayarlar'dan
mod değiştirme ve iki boş placeholder ekran.

## Paket yapısı (`com.gencode.app`)

| Paket | İçerik |
|---|---|
| `core/model`, `core/settings` | `AppMode`, DataStore tabanlı `SettingsRepository` |
| `server/` | SUNUCU modu: kurulum rehberi + OpenCode denetim paneli |
| `server/termux/` | `TermuxBridge` (RUN_COMMAND köprüsü), komut üreticileri, modeller |
| `server/setup/` | Termux kurulum ekranı (kopyalanabilir komutlar) |
| `client/` | KUMANDA modu (şimdilik placeholder) |
| `ui/theme`, `ui/components` | Tema (Jetchat'ten uyarlandı), ortak bileşenler |
| `ui/navigation`, `ui/selection`, `ui/settings` | Rotalar, mod seçimi, ayarlar |

## Gereksinimler

- Android Studio'nun AGP 9.5 + Kotlin 2.4 destekleyen güncel kararlı sürümü
- JDK 17 veya üstü (Android Studio'nun gömülü JDK'sı yeterli)
- Android SDK Platform 37
- Gradle'ı kurmanız gerekmez: `gradlew` Gradle 9.7.1'i kendisi indirir

## Derleme ve doğrulama

1. Android Studio → **Open** → bu klasörü seç → Gradle sync'in bitmesini bekle.
   SDK 37 eksikse Studio kurmayı önerir (SDK Manager → Android 17 / API 37).
2. Komut satırından derleme:
   ```
   ./gradlew :app:assembleDebug
   ```
   Çıktı: `app/build/outputs/apk/debug/app-debug.apk`
3. Birim test: `./gradlew :app:testDebugUnitTest`
4. Cihaza kur: `./gradlew :app:installDebug` (veya Studio'da ▶ Run). minSdk 26 → Android 8.0+.
5. Elle doğrulama:
   - İlk açılış: **"Bu cihaz ne olacak?"** ekranı, [Sunucu] ve [Kumanda] butonları.
   - [Kumanda]'ya bas → Kumanda placeholder'ı açılır. Geri tuşu uygulamadan çıkar (seçim ekranına dönmez).
   - Uygulamayı tamamen kapatıp yeniden aç → doğrudan Kumanda ekranı açılır (seçim DataStore'dan okunur).
   - Sağ üstteki ⚙ → Ayarlar → "Sunucu"yu seç → Sunucu placeholder'ına geçer; yeniden açınca yine Sunucu.
   - Sıfırlamak için: Ayarlar → Uygulama bilgisi → Depolamayı temizle.

## Notlar

- `applicationId` debug derlemesinde `com.gencode.app.debug` olur (release ile yan yana kurulabilsin diye).
- Düz HTTP (cleartext) trafiği açıktır, çünkü kumanda sunucuya Tailscale IP'siyle HTTP üzerinden
  bağlanır; trafik Tailscale tüneli içinde şifrelidir. Ayrıntı: `res/xml/network_security_config.xml`.
- Release için `isMinifyEnabled` şimdilik kapalıdır.
- Ktor server'ı Android'de başlatırken ihtiyaç olursa SLF4J için `slf4j-android` gibi bir bağlayıcı
  eklenecek; iskelette sunucu henüz başlatılmıyor.
- Lisans/kaynak: `NOTICE` dosyasına bak.

## Sunucu modu: Termux köprüsü

`TermuxBridge` (`server/termux/`) Termux'un `RUN_COMMAND` intent'iyle komut çalıştırır; Termux'u açmak gerekmez.

- API: `startOpenCode()`, `stopOpenCode()`, `restartOpenCode()`, `isOpenCodeRunning()`, `runCustomCommand(cmd)`, ayrıca `checkSetup()` ve `readLogTail()`.
- Varsayılan komut: `proot-distro login ubuntu -- opencode serve --hostname 127.0.0.1 --port 4096`
  (`TermuxBridgeConfig` ile değiştirilebilir). Gerçekte `--detach` ve günlük yönlendirmesiyle sarmalanır; bkz. `TermuxCommands.start`.
- OpenCode yalnızca loopback'e bağlanır; `TermuxBridgeConfig` başka adresi reddeder.
- Güncel `opencode serve` her açılışta rastgele parola üretir. Ktor köprüsüne geçmeden önce `TermuxBridgeConfig.password`
  (OPENCODE_PASSWORD) için sabit bir değer belirlenmeli. Sağlık kontrolü 401'i de "çalışıyor" sayar.
- Test için adım adım liste: `TEST_CHECKLIST.md`.
