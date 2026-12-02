# Termux köprüsü — test kontrol listesi

Cihaz: gerçek Android tableti (emülatörde proot yavaş/uyumsuz olabilir). Debug APK: `./gradlew :app:installDebug`.

## 0. Derleme ve birim test
- [ ] `./gradlew :app:testDebugUnitTest` → `TermuxCommandsTest` yeşil.
- [ ] `./gradlew :app:assembleDebug` hatasız.

## 1. Kurulum ekranı (Sunucu modunu seç)
- [ ] Termux kurulu DEĞİLKEN: 4 adım görünür, hiçbiri ✓ değil. "F-Droid sayfasını aç" tarayıcıyı açar.
- [ ] Her komut kutusunda [Kopyala] → buton "Kopyalandı ✓" olur; Termux'a yapıştırınca komut bozulmadan gelir.
- [ ] Termux'u F-Droid'den kur, bir kez aç (ilk kurulum bitsin), GenCode'a dön → adım 1 ✓ olur (ON_RESUME ile).
- [ ] Adım 4 [İzin ver] → sistem izin penceresi çıkar; reddedince "Uygulama ayarları" butonu çalışır.
      (Not: GenCode, Termux'tan ÖNCE kurulduysa izin görünmeyebilir → GenCode'u kaldırıp yeniden kur.)
- [ ] allow-external-apps KAPALIYKEN "Yeniden kontrol et" → adım 2 ✓ olmaz (Termux'ta bildirim de görünebilir).
- [ ] Adım 2 komutunu Termux'ta çalıştır, Termux'u tamamen kapat-aç → kontrol → adım 2 ✓.
- [ ] Adım 3 komutlarını çalıştır → kontrol → tüm adımlar ✓ ve ekran denetim paneline geçer.

## 2. Denetim paneli
- [ ] Durum "OpenCode durdu" (Termux açılmadan).
- [ ] [Başlat] → "Çalışıyor…" → en geç ~60 sn içinde "OpenCode çalışıyor" ve "OpenCode başlatıldı."
- [ ] Termux'ta `proot-distro ps` → ubuntu oturumu `login*` (detached) görünür.
- [ ] Başka bir cihazdan `http://<tablet-tailscale-ip>:4096` ULAŞILAMAZ olmalı (yalnızca 127.0.0.1).
- [ ] Termux'ta (veya özel komutla) `cat /root/.gencode/opencode.log` yerine: özel komut kutusuna
      `proot-distro login ubuntu -- tail -n 20 /root/.gencode/opencode.log` → günlük görünür.
- [ ] [Yeniden başlat] → durum durur sonra tekrar çalışır.
- [ ] [Durdur] → "OpenCode durduruldu.", durum "durdu".
- [ ] Zaten çalışırken [Başlat] devre dışı; programatik `startOpenCode()` "zaten çalışıyor" döner.
- [ ] Özel komut: `echo merhaba` → "Çıktı (çıkış kodu 0)" + merhaba. `false` → çıkış kodu 1.
- [ ] Ekran açıkken OpenCode'u Termux'tan elle öldür → ≤3 sn içinde durum "durdu".

## 3. Hata yolları
- [ ] Termux'u kaldır → ekran adım 1'e döner.
- [ ] allow-external-apps=false yap → özel komut "allow-external-apps ayarlı değil" hatası verir.
- [ ] Ubuntu'yu `proot-distro remove ubuntu` ile sil → kurulum ekranı geri gelir (adım 3 ✓ değil).
- [ ] Uçak modu / Tailscale kapalı: köprü etkilenmez (127.0.0.1).

## 4. Doğrulanması gereken varsayımlar (kaynaktan okundu, cihazda sınanmadı)
- [ ] `proot-distro install ubuntu:24.04` container adını "ubuntu" yapıyor (eski sürümde `install ubuntu`).
- [ ] OpenCode kurulum betiği `https://opencode.ai/v2/install` hâlâ geçerli (README'den alındı).
- [ ] `proot-distro kill ubuntu` hedef süreç ağacını durduruyor.
- [ ] `opencode serve` sağlık yolu `/global/health` (ya da herhangi bir HTTP yanıtı) veriyor.
