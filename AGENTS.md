# GenCode — Ajan Notları

Bu dosya OpenCode ve diğer kod ajanları için proje rehberidir. Ayrıntılı ürün dokümanı `README.md`,
görsel kurallar `docs/TASARIM_PLANI.md`, test adımları ise `*_TESTLERI.md` ve `TEST_CHECKLIST.md` dosyalarındadır.

## Proje

Tek Android uygulaması, iki mod:

- **Sunucu (tablet):** Termux/proot içindeki OpenCode'u yönetir, Ktor HTTP API'si sunar.
- **Kumanda (telefon):** Tailscale üzerinden sunucuya bağlanır (Sohbet, Dosyalar, Modeller, Git, Terminal).

- Dil: Kotlin + Jetpack Compose, paket `com.gencode.app`
- Build: Gradle 9.7.1 wrapper, AGP 9.x, Kotlin 2.4, JDK 17+ (CI'da 21)
- minSdk 26, compile/target SDK 37
- Ktor (sunucu + istemci), OkHttp SSE, kotlinx.serialization, DataStore

## Komutlar

```bash
./gradlew :app:testDebugUnitTest   # birim testleri
./gradlew :app:assembleDebug       # debug APK
./gradlew :app:installDebug        # bağlı cihaza kur
```

Komut satırında SDK yoksa Android Studio ile Gradle sync yeterlidir. Gradle'ı ayrıca kurma; `gradlew` indirir.

## Yapı

| Yol | İçerik |
|---|---|
| `app/src/main/java/com/gencode/app/core/` | Modeller, ayarlar, eşleştirme, API sözleşmeleri |
| `server/` | Sunucu modu: Ktor uçları, OpenCode proxy'si, dosya/git/terminal API'leri |
| `client/` | Kumanda modu: eşleştirme, sohbet, dosyalar, modeller, git, terminal |
| `ui/` | Tema, ortak bileşenler, navigasyon |
| `app/src/test/` | JVM birim testleri (Ktor test host, MockEngine) |
| `tools/fake_opencode.py` | Model gerektirmeyen sahte OpenCode sunucusu |

## Kurallar

- **Dil:** Kullanıcıya görünen metinler, KDoc/yorumlar ve commit mesajları Türkçe. Kod tanımlayıcıları İngilizce.
- **UI:** Renk/şekil sabiti yazma; `ui/theme/` ve `ui/components/` kullan. AMOLED siyah zemin, Haze cam,
  hareketsiz arayüz varsayılanı ve tek vurgu rengi kuralı için `docs/TASARIM_PLANI.md`'ye uy.
- **API sözleşmesi:** Sunucu uçları `Authorization: Bearer <token>` ister. Yeni uç eklerken `README.md`'deki
  tabloyu ve ilgili `*_TESTLERI.md` dosyasını güncelle.
- **OpenCode v2 API:** Sunucu tarafı `/api/session`, `/api/event` ve Basic auth kullanır; eşleştirme
  `HttpOpenCodeGateway` + `OpenCodeEventTranslator` içinde tek yerde tutulur.
- **Gizli bilgi:** API anahtarları OpenCode'da kalır; repoya anahtar/token koyma. `app/debug.keystore`
  herkese açık sabit debug anahtarıdır, gizli değildir.
- **Release:** `isMinifyEnabled` şimdilik kapalı; açmadan önce `proguard-rules.pro`'yu sına.
- **Test:** Davranış değişikliklerinde birim testi ekle/güncelle. Yeni bir hata senaryosu varsa
  `TEST_CHECKLIST.md`'ye de yaz.
- **Commit:** Kısa, emir kipi ve Türkçe (ör. "Sohbet ekranında yeniden bağlanmayı düzelt").

## Dikkat

- `applicationId` debug'da `com.gencode.app.debug` olur; release ile yan yana kurulabilir.
- Düz HTTP yalnızca Tailscale tüneli içinde kullanılır; cleartext ayarını kaldırma.
- OpenCode yalnızca loopback'e bağlanır; `TermuxBridgeConfig` başka adresi reddeder.
- `.github/workflows/android.yml` her push/PR'da test + debug APK üretir; workflow'ları bozmadan değiştir.
