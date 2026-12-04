# Kumanda › Dosyalar ekranı: elle test listesi

Önkoşul: tablette Sunucu açık + "Tüm dosyalara erişim" verilmiş; telefon eşleşmiş ve bağlı. Sunucu **güncellenmiş** olmalı
(çöpten tek öğe silmek için yeni `DELETE /api/files/trash?path=` ucu gerekir).

1. **Gezinme**: Dosyalar sekmesi kökleri listeler. Klasöre gir → yol çubuğunda parçalar; bir parçaya dokun → oraya atlar. Geri tuşu üst klasöre çıkar, köklerde sekmeden çıkar.
2. **Sırala/ara**: ⇅ menüsü Ad/Tarih/Boyut (aynı ölçüte tekrar dokun = yön değişir). 🔍 ile bu klasörde ada göre ara. Klasörler hep üstte.
3. **Seçim**: Satıra uzun bas → seçim modu; dokunarak ekle/çıkar. Üstte Kes, Kopyala, Sil + ⋮ (Yeniden adlandır [tek öğe], İndir, Tümünü seç).
4. **Pano**: Kes/Kopyala → hedef klasöre git → altta "Buraya yapıştır". Aynı adlı öğe varsa: Üzerine yaz / İkisini de tut / Atla. Kes sonrası pano boşalır, Kopyala sonrası kalır.
5. **Yeniden adlandır**: dosyada uzantı hariç ad seçili gelir. Var olan ad → hata bildirimi.
6. **Sil**: çöpe gider, "Geri al" bildirimi çıkar. Çöp kutusu (⋮ menüsü): seç → Geri yükle / Kalıcı sil (onaylı); ⋮ → Çöpü boşalt.
   - Bu kumandadan silinenler özgün klasörlerine döner. Başka yerden (curl) silinenlerde özgün klasör bilinmez → çöpün kök klasörüne döner.
7. **Yükle**: klasörde "+" → Dosya yükle (birden çok seçilebilir). İlerleme çubuğu listenin üstünde; aynı ad varsa Aktarımlar sayfasında "Üzerine yaz".
8. **İndir**: seç → ⋮ → İndir. `Download/GenCode` altına iner (klasörlerde yapı korunur, en çok 500 dosya). Aktarımlar sayfasında "Aç".
9. **Önizleme**: metin dosyası → tam ekran önizleme (256 KB'a kadar, kopyala düğmesi); resim → yakınlaştırılabilir; ikili dosya → "önizlenemiyor" + indir. Listede küçük resimler (3 MB'a kadar resimler için).
10. **OpenCode'a sor**: bir klasördeyken ⋮ → "Bu klasörde OpenCode'a sor" → Sohbet sekmesinde yazı kutusuna "Şu klasörde çalış: /root/projeler/…" eklenir (GenCode klasörü proot'a `--bind …:/root/projeler` ile bağlıysa).
11. **Bağlantı yok**: bağlantı kopunca ekran "Sunucular" düğmesiyle uyarır; tekrar bağlanınca liste yenilenir.
