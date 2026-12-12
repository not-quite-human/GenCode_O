# GenCode — AMOLED + Haze tasarım planı

Bu belge, uygulamanın tüm ekranlarına (Sohbet, Dosyalar, Modeller, Ayarlar, Sunucu paneli, Eşleştirme,
Mod seçimi) uygulanan yeni görsel dilin kurallarını özetler. Kodda tek kaynak `ui/theme/` ve
`ui/components/` paketleridir; ekranlar renk/şekil sabiti yazmak yerine bunları kullanır.

## 1. İlkeler

| İlke | Uygulama |
|---|---|
| **AMOLED önce** | Varsayılan zemin saf siyah `#000000`. AMOLED'de siyah piksel kapalıdır: pil tasarrufu + sonsuz kontrast. Ayarlar → Tema'dan Açık / Koyu / Sisteme göre seçilebilir (bkz. §2.1). Material You dinamik renkleri yok. |
| **Katman = ton, gölge değil** | Siyah zeminde gölge görünmez. Yükseklik, `#0B0B0D → #26262B` arası 5 kademeli yüzey tonu ve 1 px ince kenar çizgisi (`outlineVariant`) ile anlatılır. |
| **Cam (Haze)** | Kaydırılan içeriğin üzerinde duran çubuklar (Sohbet üst çubuğu, yazı kutusu, alt sekme çubuğu, Ayarlar üst çubuğu) `chrisbanes/haze` ile bulanık cam olur: içerik altından akar, çubuk onu buzlu camdan gösterir. |
| **Yumuşak köşeler** | Köşeli hiçbir yüzey yok. Düğmeler hap (pill), kartlar 20–28 dp, yazı alanları 18 dp yarıçaplı. |
| **Hareketsiz arayüz** | Varsayılan olarak animasyon yok: ekran geçişleri anında, aç/kapa bölümleri anında, dalga (ripple) efekti yok; basılan öğede yalnızca sabit, animasyonsuz bir vurgu. Ayarlar → Görünüm'den istenirse geri açılır. |
| **Tek vurgu rengi** | Mor-iris `#9D8CFF` (birincil) + nane `#5EEAD4` (ikincil/başarı). Hata `#FF6B81`. Gri skalası nötr. |

## 2. Renk sistemi (`ui/theme/Color.kt`)

| Rol | Renk | Kullanım |
|---|---|---|
| background / surface | `#000000` | Tüm ekran zemini |
| surfaceContainerLowest | `#050506` | Liste arka planı |
| surfaceContainerLow | `#0B0B0D` | Kartlar (düz) |
| surfaceContainer | `#111114` | Çekmece, menü, alt sayfa |
| surfaceContainerHigh | `#18181C` | Asistan baloncuğu, giriş alanı |
| surfaceContainerHighest | `#202025` | Kod bloğu, seçili öğe |
| outlineVariant | `#1F1F24` | 1 px kart kenarı |
| outline | `#3A3A42` | Yazı alanı kenarı |
| onSurface / onSurfaceVariant | `#F2F2F5` / `#9A9AA5` | Metin / ikincil metin |
| primary / onPrimary | `#F2F2F5` / `#000000` | Gönder, seçili sekme, anahtarlar (tek renkli tema) |
| primaryContainer | `#26262B` | Kullanıcı baloncuğu |
| secondary / secondaryContainer | `#B4B4BC` / `#17171A` | Çalışıyor / bağlı durumları, soru kartı |
| error / errorContainer | `#FF6B81` / `#3A0D16` | Hata çubukları |

Tema logoyla uyumlu olsun diye tek renklidir (siyah-beyaz-gri). Renk yalnızca anlam taşıyan yerlerde kalır:
hata (kırmızı), uyarı/kota (kehribar, `tertiary`) ve diff'teki eklenen/silinen satırlar.

Durum çubuğu ve gezinme çubuğu şeffaftır; simge rengi uygulamanın temasına göre ayarlanır (`enableEdgeToEdge`).

### 2.1 Açık tema

Açık tema aynı tek renkli dilin tersidir: zemin beyaz `#FFFFFF`, yüzeyler `#F5F5F7 → #E1E1E6` açık gri
kademeleri, metin `#111114`, vurgu (primary) neredeyse siyah. Hata `#C0264A`, uyarı `#9A5B00`; diff'te
eklenen satırlar koyu nane `#0F766E` (açık zeminde okunabilsin diye). Cam yüzeyler beyaz tonlu buzlu cam olur,
logo beyaz daire içinde koyu çizgili çizilir (`ic_logo_mark_light`, `ic_launcher_foreground_light`), kod
blokları açık sözdizimi renklerini kullanır. Seçim `ThemeMode` olarak DataStore'da (`ui_theme`) saklanır.

## 3. Şekiller (`ui/theme/Shape.kt`)

| Material şekli | Yarıçap | Örnek |
|---|---|---|
| extraSmall | 12 dp | Rozet, küçük çip |
| small | 16 dp | Yazı alanı, menü |
| medium | 20 dp | Kart, araç kartı |
| large | 28 dp | Çekmece, alt sayfa |
| extraLarge | 32 dp | Diyaloglar |
| Düğmeler | %50 (hap) | Tüm Button/IconButton türleri |

## 4. Cam bileşenleri (`ui/components/Glass.kt`)

- `rememberGlassState()` → `HazeState`; kaydırılan içerik `Modifier.glassSource(state)` alır.
- `Modifier.glassPanel(state, shape)` → `hazeBlur(HazeInput.Sources(state), style)`; stil:
  24 dp bulanıklık, `#000000` üzerine %72 siyah tonu, hafif gren (noise), 1 px üst kenar ışığı.
- `GlassTopBar` → Sohbet/Ayarlar üst çubuğu; `GlassNavigationBar` → hap biçimli, yüzen alt sekme çubuğu.
- Android 12 altında Haze otomatik olarak yarı saydam düz renge düşer (bulanıklık yok, görünüm bozulmaz).
- Ayarlar → Görünüm → "Cam efekti" kapatılırsa aynı yüzeyler düz `surfaceContainer` olur (eski cihazlar / pil).

## 5. Hareket (`ui/components/Motion.kt`)

- `LocalAnimationsEnabled` (varsayılan **kapalı**, DataStore'da saklanır).
- Kapalıyken: `NavHost` geçişleri `None`, `MotionVisibility` (AnimatedVisibility yerine) anında aç/kapa,
  `LocalRippleConfiguration = null` (ripple yok), `LocalIndication` = animasyonsuz sabit basılı vurgusu,
  sürükle-bırak yükselmesi anında.

## 6. Ekran ekran değişiklikler

| Ekran | Değişiklik |
|---|---|
| Sohbet | Mesaj listesi tam ekran; üst çubuk ve yazı kutusu cam olarak listenin üstünde yüzer. Kullanıcı baloncuğu iris tonlu, asistan baloncuğu `surfaceContainerHigh`; tüm köşeler yuvarlak. Gönder düğmesi daire, yazı alanı hap. |
| Alt sekmeler | Material NavigationBar yerine yüzen cam hap; seçili sekme dolu iris hap içinde. |
| Oturum çekmecesi | Siyah çekmece, 28 dp sağ köşeler, seçili oturum iris tonlu hap. |
| Modeller / Dosyalar | Siyah zemin, ince kenarlı yuvarlak kartlar, hap rozetler. |
| Ayarlar | Gruplanmış yuvarlak kartlar: **Mod**, **Görünüm** (Animasyonlar, Cam efekti), **Hakkında**. Cam üst çubuk. |
| Mod seçimi / Eşleştirme / Sunucu | Yeni logo, siyah zemin, hap düğmeler, yuvarlak kartlar. |

## 7. Logo

Logo, Tuğra'nın el çiziminden temizlenerek çıkarıldı (renkleri ters çevrildi):

- **Beyaz kalın çerçeveli telefon**: uygulama telefondan çalışan bir kod istemcisi.
- **Siyah ekranın üstünde köşeli "G"**: GenCode'un baş harfi.
- **Altta üç gri kod satırı**: ekrandaki kod.

Saf siyah zemin üzerinde beyaz + gri; adaptif ikon, tek renkli (themed) ikon, açılış (splash) ikonu ve
uygulama içi `GenCodeLogo` aynı geometriyi kullanır.
