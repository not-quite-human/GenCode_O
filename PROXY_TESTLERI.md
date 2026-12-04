# Proxy curl testleri

Aşağıdaki komutlar **tabletin Termux'unda** (ya da Tailscale ile telefondan) çalışır.
`TOKEN`: GenCode Sunucu ekranındaki token. `HOST`: tabletin Tailscale IP'si (Termux'tan: `127.0.0.1`).

```bash
export HOST=127.0.0.1:8080
export TOKEN=...            # GenCode token'ı
H="Authorization: Bearer $TOKEN"; J="Content-Type: application/json"
```

## 0) Sağlık ve kimlik doğrulama
```bash
curl -s $HOST/health                                   # {"status":"ok",...}
curl -s -o /dev/null -w "%{http_code}\n" $HOST/api/sessions        # 401 (token yok)
```

## 1) Oturum aç
```bash
curl -s -X POST $HOST/api/sessions -H "$H" -H "$J" -d '{"title":"Deneme","directory":"/root"}'
# 201 {"id":"ses_...","title":"Deneme","directory":"/root",...}
SES=ses_...                                            # yukarıdaki id
curl -s -H "$H" "$HOST/api/sessions?limit=10"          # liste
```

## 2) SSE'yi dinle (ayrı bir terminalde, açık bırak)
```bash
curl -N -H "$H" $HOST/api/events
# event: stream.ready / data: {"type":"stream.ready","openCodeConnected":true,"resync":true}
# her 15 sn: ": ping"
# yalnızca tek oturum:  curl -N -H "$H" "$HOST/api/events?sessionId=$SES"
```

## 3) Yönerge gönder
```bash
curl -s -X POST $HOST/api/sessions/$SES/prompt -H "$H" -H "$J" \
  -d '{"text":"README.md dosyasını özetle"}'
# 202 {"sessionId":"ses_...","messageId":"msg_..."}
# SSE terminalinde: session.state(busy) → message.text.delta ... → tool.started/called/finished → session.state(idle)

# Model seçerek (model ancak değişecekse gönderilir):
curl -s -X POST $HOST/api/sessions/$SES/prompt -H "$H" -H "$J" \
  -d '{"text":"merhaba","model":{"providerId":"<saglayici>","modelId":"<model>"}}'
```

## 4) İzin isteğine yanıt
SSE'de `event: permission.asked` görünce (`permissionId` alanı):
```bash
curl -s -X POST $HOST/api/permissions/per_... -H "$H" -H "$J" -d '{"decision":"once"}'    # once | always | reject
```

## 5) Durdur
```bash
curl -s -X POST $HOST/api/sessions/$SES/abort -H "$H"      # {"aborted":true}
```

## 6) OpenCode kapalıyken
```bash
# Termux'ta: proot-distro kill ubuntu
curl -si -X POST $HOST/api/sessions/$SES/prompt -H "$H" -H "$J" -d '{"text":"x"}'
# HTTP/1.1 503, Retry-After: 5
# {"code":"opencode_unavailable","message":"OpenCode şu anda çalışmıyor; otomatik olarak yeniden başlatılıyor. ..."}
# Birkaç on saniye sonra OpenCode kendiliğinden açılır; SSE'de opencode.status(running=false → true) görünür.
```

## Model gerektirmeyen deneme: sahte OpenCode
Gerçek OpenCode'u durdurup (`proot-distro kill ubuntu`) yerine sahtesini çalıştırın; GenCode proxy'si farkı anlamaz:
```bash
pkg install -y python
OPENCODE_PASSWORD=<GenCode'un OpenCode parolası> python3 tools/fake_opencode.py 4096
```
Yönerge metninde "izin" geçerse sahte bir `permission.asked` üretir ve `/api/permissions/{id}` yanıtını bekler.
(GenCode'un OpenCode parolası uygulama içinde saklanır; parolasız denemek için sahteyi `OPENCODE_PASSWORD` olmadan başlatın ve
`TermuxBridgeConfig.password`'u geçici olarak boş bırakın.)

## OpenCode'u doğrudan sorgulama (varsayımları doğrulamak için)
```bash
curl -s -u opencode:$OPENCODE_PASSWORD http://127.0.0.1:4096/api/info
curl -s -u opencode:$OPENCODE_PASSWORD http://127.0.0.1:4096/api/model/default
curl -N -u opencode:$OPENCODE_PASSWORD http://127.0.0.1:4096/api/event
```

## Birim testleri
`./gradlew :app:testDebugUnitTest` — `server/proxy/*Test` ve `core/api/GenCodeEventJsonTest`.
