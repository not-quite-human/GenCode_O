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
- Güncel `opencode serve` her açılışta rastgele parola üretir; bu yüzden GenCode ilk açılışta bir parola üretip
  DataStore'a kaydeder ve OpenCode'u `OPENCODE_PASSWORD` ile bu parolayla başlatır (`GenCodeApplication`).
  Sağlık kontrolü 401'i de "çalışıyor" sayar.
- Test için adım adım liste: `TEST_CHECKLIST.md`.

## Sunucu modu: OpenCode proxy (`server/proxy/`, `core/api/`)

Kumanda OpenCode'u doğrudan görmez; GenCode sunucusunun sade API'sini kullanır (hepsi `Authorization: Bearer <token>`):

| Uç | Açıklama |
|---|---|
| `GET /api/sessions` | Oturum listesi (`?limit=&directory=&search=`) |
| `POST /api/sessions` | Yeni oturum (`{title?, directory?, model?, agent?}`), 201 |
| `POST /api/sessions/{id}/prompt` | Yönerge (`{text, model?, delivery?}`), 202; yanıt SSE ile gelir |
| `POST /api/sessions/{id}/abort` | Çalışanı durdur |
| `GET /api/events` | SSE olay akışı (`?sessionId=` ile süzülebilir) |
| `POST /api/permissions/{id}` | İzne yanıt (`{decision: once|always|reject}`) |

- OpenCode tarafı **v2 API**'dir (`/api/session`, `/api/event`, Basic auth); eşleştirme tek yerde: `HttpOpenCodeGateway` +
  `OpenCodeEventTranslator`. Ortak modeller `core/api/` (kumanda da kullanır).
- OpenCode'un tek SSE bağlantısı `OpenCodeEventHub` ile tüm kumandalara dağıtılır; kopunca yeniden bağlanır,
  `OpenCodeSupervisor` OpenCode'u otomatik yeniden başlatmayı dener. OpenCode kapalıyken istekler `503` + `Retry-After` döner.
- Akış canlıdır (replay yok): `stream.ready` / `opencode.status{resync:true}` geldiğinde oturum durumu `GET /api/sessions` ile tazelenmeli.
- Sınama: `PROXY_TESTLERI.md` (curl) ve `tools/fake_opencode.py` (model gerektirmeyen sahte OpenCode).

## Sunucu modu: Dosya API'si

`server/files/` — tabletin dosyalarını yöneten `/api/files...` uçları (listele, indir, akışlı yükle, taşı, kopyala,
yeniden adlandır, klasör aç, çöpe at / çöpü boşalt). Tüm yollar `PathGuard` ile canonical hale getirilir; izinli kökler
dışına çıkan her istek 403 döner. Ayrıntı ve curl örnekleri: `DOSYA_API_TESTLERI.md`.

## Eşleştirme (QR)

**Sunucu (tablet):** Sunucu ekranındaki *Eşleştirme* kartında **Eşleştir** QR kodu gösterir. İçerik:
`{"v":1,"name":"<cihaz adı>","hosts":["100.x.x.x","192.168.x.x"],"port":8080,"token":"<token>"}`
(Tailscale IP'si listenin başında). QR görünürken ekran görüntüsü engellenir (FLAG_SECURE) ve 2 dk sonra gizlenir.
**Token'ı yenile** yeni token üretir; çalışan sunucu token'ı her istekte güncel değerden okuduğu için eski token
durdurmadan anında geçersiz olur ve kumandalar yeniden eşleşmek zorunda kalır.

**Kumanda (telefon):** Kayıtlı tablet yoksa "Tabletteki QR kodu okut" ekranı açılır (elle IP/port/token girişi de var).
Birden fazla tablet kaydedilebilir. Bağlanırken `hosts` sırayla denenir (`GET /health`), ilk yanıt veren kullanılır, sonra
token `/status` ile doğrulanır. Hata: "Tablet kapalı olabilir veya Tailscale bağlı değil." (token reddedilirse ayrı bir uyarı).

| Dosya | Görev |
|---|---|
| `core/pairing/PairingPayload.kt` | QR JSON'u: üretme, ayrıştırma, doğrulama |
| `core/pairing/PairedServerRepository.kt` | Eşleşmiş tabletlerin şifreli deposu |
| `core/pairing/AndroidSecureStorage.kt` | Android Keystore AES-256-GCM + SharedPreferences |
| `client/connection/ConnectionManager.kt`, `OkHttpServerProbe.kt` | Sıralı host denemesi, bağlantı durumu |
| `client/PairingScreen.kt`, `ClientHomeScreen.kt`, `ClientViewModel.kt` | QR okuma (zxing-android-embedded), elle giriş, tablet listesi |
| `server/pairing/PairingCard.kt`, `QrCodeGenerator.kt` | QR üretme (zxing core), Eşleştir / Token'ı yenile |

Bilinen sınır: token yenilenmeden önce açılmış uzun ömürlü bir SSE (`/api/events`) bağlantısı, kopana kadar açık kalabilir;
yeni istekler eski token ile reddedilir.
