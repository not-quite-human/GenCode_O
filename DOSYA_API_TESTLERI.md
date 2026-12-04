# Dosya API'si: kurulum ve curl testleri

## Önce bir kez: izin ve kökler
1. Tablette GenCode → Sunucu ekranı → **Dosya erişimi** kartı. İzin yoksa "İzin ayarını aç" → *Tüm dosyalara erişim* → aç.
   (İzin yokken her uç `403 storage_permission_missing` döner.)
2. Kökler (varsayılan): `/storage/emulated/0` ve `/storage/emulated/0/GenCode`. Kartta satır satır düzenlenir, sunucuyu yeniden başlatmak gerekmez.

### OpenCode proje klasörü hakkında (önemli)
OpenCode proot-distro Ubuntu içinde çalışır; Ubuntu'nun `/root/...` klasörü Termux'un **özel** dizinindedir
(`/data/data/com.termux/...`). GenCode ayrı bir uygulama olduğu için orayı okuyamaz. Çözüm: projeleri paylaşımlı depoda tut
ve proot'a bağla. Termux'ta bir kez `termux-setup-storage` çalıştır, sonra OpenCode'u şöyle aç:

    proot-distro login ubuntu --bind /storage/emulated/0/GenCode:/root/projeler -- ...

Böylece OpenCode `/root/projeler` altında çalışırken Dosyalar ekranı aynı klasörü `/storage/emulated/0/GenCode` olarak görür.
(`startCommandOverride` ile başlatma komutuna `--bind` eklenebilir.)

## Ortam
```bash
export HOST=127.0.0.1:8080          # telefondan: <tablet-tailscale-ip>:8080
export TOKEN=...
H="Authorization: Bearer $TOKEN"; J="Content-Type: application/json"
R=/storage/emulated/0/GenCode
```

## Gezinme
```bash
curl -s -H "$H" "$HOST/api/files"                                   # izinli kökler
curl -s -H "$H" --get "$HOST/api/files" --data-urlencode "path=$R"  # klasör içeriği
# {"path":"...","parent":null|"...","entries":[{"name","path","type":"dir|file","size","modifiedAt"}]}
```
Boşluk/Türkçe karakterli yollar için `--get --data-urlencode` kullan.

## İndirme
```bash
curl -H "$H" --get "$HOST/api/files/download" --data-urlencode "path=$R/rapor.pdf" -OJ
```

## Yükleme (multipart, diske akar)
```bash
curl -H "$H" -F "file=@./buyuk.zip" "$HOST/api/files/upload?dir=$R"
curl -H "$H" -F "file=@./a.png" -F "file=@./b.png" "$HOST/api/files/upload?dir=$R"   # birden çok dosya
curl -H "$H" -F "file=@./buyuk.zip" "$HOST/api/files/upload?dir=$R&overwrite=true"   # üzerine yaz
# 201 {"files":[{"name":"buyuk.zip","path":"...","size":123}]}   |   aynı ad varsa 409
```

## Klasör, taşı, kopyala, yeniden adlandır
`to` her zaman **hedefin tam yoludur** (klasöre değil). Hedef varsa 409; dosyalar için `"overwrite":true` ile ezilir.
```bash
curl -X POST -H "$H" -H "$J" -d "{\"path\":\"$R/yeni\"}"                          "$HOST/api/files/mkdir"
curl -X POST -H "$H" -H "$J" -d "{\"from\":\"$R/a.txt\",\"to\":\"$R/yeni/a.txt\"}" "$HOST/api/files/move"
curl -X POST -H "$H" -H "$J" -d "{\"from\":\"$R/yeni\",\"to\":\"$R/yeni-kopya\"}"  "$HOST/api/files/copy"
curl -X POST -H "$H" -H "$J" -d "{\"path\":\"$R/a.txt\",\"newName\":\"b.txt\"}"    "$HOST/api/files/rename"
```

## Silme (önce çöpe) ve çöpü boşaltma
```bash
curl -X DELETE -H "$H" --get "$HOST/api/files" --data-urlencode "path=$R/b.txt"
# {"originalPath":"...","trashPath":"$R/.gencode_trash/20261203-141500_b.txt"}
# Geri almak: çöpteki yolu move ile eski yerine taşı.
curl -X POST -H "$H" "$HOST/api/files/trash/empty"      # KALICI: {"deletedItems":N,"freedBytes":M}
```
Çöp, öğenin bulunduğu kökün altındaki `.gencode_trash` klasörüdür.

## Güvenlik denemeleri (hepsi 403 dönmeli)
```bash
curl -s -w "\n%{http_code}\n" -H "$H" --get "$HOST/api/files" --data-urlencode "path=$R/../../../../etc"
curl -s -w "\n%{http_code}\n" -H "$H" --get "$HOST/api/files/download" --data-urlencode "path=/data/data/com.termux/files/home/.bashrc"
curl -s -w "\n%{http_code}\n" -H "$H" --get "$HOST/api/files" --data-urlencode "path=/storage/emulated/0GenCodeEvil"
curl -s -w "\n%{http_code}\n" -X DELETE -H "$H" --get "$HOST/api/files" --data-urlencode "path=/storage/emulated/0"   # kök silinemez
# Token yok → 401
curl -s -o /dev/null -w "%{http_code}\n" "$HOST/api/files"
```

## Hata gövdesi
`{"code":"forbidden","message":"Bu yola erişim izni yok. ...","retryAfterSeconds":null,"detail":null}`
Kodlar: `bad_request` 400, `forbidden` 403, `storage_permission_missing` 403, `not_found` 404, `conflict` 409,
`insufficient_storage` 507, `io_error` 500.

## Birim testleri
`./gradlew :app:testDebugUnitTest --tests "com.gencode.app.server.files.*"`
