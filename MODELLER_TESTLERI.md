# Sağlayıcı geçişi ve Modeller ekranı — test senaryoları

GenCode, ücretsiz kotası biten sağlayıcıdan listede sıradaki **farklı** sağlayıcıya otomatik geçer
(ör. Gemini → OpenRouter → Groq → OpenCode Zen). Aynı sağlayıcının birden çok hesabını döndürmek kullanım
şartlarına aykırıdır; GenCode bunu yapmaz: "dolu" işareti sağlayıcı düzeyindedir ve o sağlayıcının listedeki
tüm modelleri birlikte atlanır.

API anahtarları GenCode'da **durmaz**. Her sağlayıcıyı tabletteki OpenCode'a bir kez bağla:

```
proot-distro login ubuntu -- opencode        # TUI açılır
/connect                                     # sağlayıcıyı seç, anahtarı gir (Gemini, OpenRouter, Groq...)
```

(ya da `opencode auth login`; özel/OpenAI uyumlu sağlayıcılar için `~/.config/opencode/opencode.json` →
`providers.<id>.env`). GenCode yalnızca modeli seçer: `POST /api/session/{id}/model` (OpenCode v2 API).

## Otomatik testler (JVM, cihaz gerekmez)

```
./gradlew :app:testDebugUnitTest --tests '*models*' --tests '*OpenCodeEventTranslatorTest' --tests '*ChatTimelineTest'
```

| Test | Ne sınanır |
|---|---|
| `server/models/FailoverEndToEndTest` | **Sahte 429**: yönerge Gemini ile gider → OpenCode olay akışından `session.step.failed` + `session.execution.failed` (`provider.quota`, `status: 429`) gelir → Gemini dolu, OpenRouter'a geçilir, `provider_switched` yayınlanır, yönerge OpenRouter ile yeniden gönderilir; hız sınırında (`session.retry.scheduled`, deneme 3, `retryAfterMs: 30000`) OpenCode kesilip geçilir; hepsi doluyken yönerge 503 `providers_exhausted` + `Retry-After` alır; `/api/models` uçlarının doğrulaması |
| `server/models/ProviderManagerTest` | Bekleme süresi (hatadaki `retryAfterMs`, yoksa bir sonraki 03:00 / ayarlanan saat), süre dolunca eski sağlayıcıya dönüş, `step.failed` + `execution.failed` çiftinde tek geçiş, kota olmayan hatalarda (401, 500) geçiş yapılmaması, kesilen çalışmadan gecikmeli gelen `retry.scheduled`'ın yok sayılması, elle aktif yapma, kalıcılık, yeniden gönderim sınırı |
| `server/models/QuotaDetectorTest` | OpenCode hata türleri (`provider.quota`, `provider.rate-limit`, `provider.free-limit`...) ve 429/402 + metin yedek tanıma |
| `client/models/ModelsLogicTest` | Sürükle-bırak taşıma, ekleme/çıkarma, elle `sağlayıcı/model` girişi |
| `client/chat/ChatTimelineTest` | `provider_switched` → Sohbet'te tek ince bilgi satırı |

## Elle deneme: sahte OpenCode ile (model / API anahtarı gerekmez)

`tools/fake_opencode.py` gerçek OpenCode yerine 127.0.0.1:4096'da çalışır ve istenen sağlayıcılar için 429 üretir.
Gerçek hata biçimleri OpenCode'un `packages/protocol/openapi.json` (`Session.StructuredError`) ve
`packages/core/src/session/to-session-error.ts` dosyalarından alınmıştır.

```
# Termux / proot içinde (GenCode'un OpenCode parolasıyla). Gemini her yönergede kota hatası, Groq hız sınırı verir:
OPENCODE_PASSWORD=<parola> FAKE_QUOTA=google FAKE_RATE_LIMIT=groq python3 tools/fake_opencode.py
```

Sonra (T = GenCode token'ı, S = sunucu adresi):

```
# 1) Öncelik sırası: Groq → Gemini → OpenRouter
curl -s -X PUT $S/api/models/order -H "Authorization: Bearer $T" -H 'Content-Type: application/json' -d '{
  "entries":[
    {"providerId":"groq","modelId":"llama-3.3-70b-versatile"},
    {"providerId":"google","modelId":"gemini-2.5-flash"},
    {"providerId":"openrouter","modelId":"deepseek/deepseek-chat-v3:free"}],
  "resetHour":3}'

# 2) Olayları izle (ayrı terminal)
curl -N $S/api/events -H "Authorization: Bearer $T"

# 3) Oturum aç ve yönerge gönder
SID=$(curl -s -X POST $S/api/sessions -H "Authorization: Bearer $T" -H 'Content-Type: application/json' -d '{}' | sed 's/.*"id":"\([^"]*\)".*/\1/')
curl -s -X POST $S/api/sessions/$SID/prompt -H "Authorization: Bearer $T" -H 'Content-Type: application/json' -d '{"text":"Merhaba"}'
```

Beklenen olay sırası:

1. `session.state` `retrying` (Groq, 429) ×2 → GenCode OpenCode'u keser
2. `provider_switched` — `"Groq hız sınırına takıldı, Gemini'ye geçildi"`, `resent: true`
3. `session.state` `failed` (`errorKind: provider.quota`, `errorStatus: 429`)
4. `provider_switched` — `"Gemini kotası doldu, OpenRouter'a geçildi"`
5. OpenRouter ile sahte yanıt: `message.text.delta` … `Merhaba, bu bir sahte yanıt.`

```
# 4) Durum: Groq dolu (30 sn sonra açılır), Gemini dolu (yarın 03:00), OpenRouter aktif
curl -s $S/api/models -H "Authorization: Bearer $T"

# 5) Elle aktif yap (dolu işaretini de kaldırır)
curl -s -X POST $S/api/models/active -H "Authorization: Bearer $T" -H 'Content-Type: application/json' \
  -d '{"providerId":"google","modelId":"gemini-2.5-flash"}'

# 6) Hepsini doldur: sahte OpenCode'da tüm sağlayıcıları kotalı yap ve yeni yönerge gönder
curl -s -X POST http://127.0.0.1:4096/fake/quota -u opencode:<parola> -d '{"quota":["google","openrouter","groq"]}'
curl -s -X POST $S/api/sessions/$SID/prompt -H "Authorization: Bearer $T" -H 'Content-Type: application/json' -d '{"text":"tekrar"}'
#   → olay: providers_exhausted ("Listedeki tüm sağlayıcıların kotası doldu. En erken Groq açılacak: bugün 21:05...")
#   → sonraki yönergeler: HTTP 503 {"code":"providers_exhausted", ...} + Retry-After
```

Yönerge metninde `429` geçerse sahte OpenCode o anki sağlayıcı için bir kez kota hatası üretir (ortam değişkeni gerekmez).

## Telefonda (Kumanda) kontrol listesi

- [ ] Modeller sekmesi: liste sunucudaki sırayla gelir; her satırda rozet: **Aktif** / **Sırada** / **Dolu · açılış: yarın 03:00**.
- [ ] Sağdaki tutamaçtan sürükleyip bırak → sıra kaydedilir (uygulamayı kapatıp açınca aynı sıra; tablet yeniden başlasa da korunur).
- [ ] **Model ekle**: OpenCode'da bağlı sağlayıcıların modelleri listelenir; arama çalışır; `openrouter/model-id` elle eklenebilir.
- [ ] Satır menüsü → **Aktif yap**; dolu satırda **Dolu işaretini kaldır ve aktif yap**; **Listeden çıkar**.
- [ ] **Kota sıfırlama saati** değiştirilebilir (varsayılan 03:00, tabletin saatine göre).
- [ ] Sohbet'te geçiş olunca ince bilgi satırı: `Gemini kotası doldu, OpenRouter'a geçildi` ve yanıt yeni modelle gelir.
- [ ] Hepsi doluyken Modeller ekranının üstünde kırmızı uyarı ve en erken açılış saati; Sohbet'te gönderme "kotası doldu" hatası verir.
- [ ] Liste boşken eski davranış: OpenCode kendi modelini kullanır, geçiş yapılmaz.
