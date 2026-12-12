package com.gencode.app.server.models

import com.gencode.app.core.api.ModelOrderRequest
import com.gencode.app.core.api.ModelRef
import com.gencode.app.core.api.SetActiveModelRequest
import com.gencode.app.server.proxy.OpenCodeException
import com.gencode.app.server.proxy.ProxyDeps
import com.gencode.app.server.proxy.bad
import com.gencode.app.server.proxy.guarded
import com.gencode.app.server.proxy.readBody
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Sağlayıcı/model kimliği: OpenCode kimlikleri harf, rakam ve `- _ . : / @ +` içerir (ör. `meta-llama/llama-4:free`). */
private val MODEL_PART = Regex("^[A-Za-z0-9._:/@+-]{1,200}$")
private const val MAX_ENTRIES = 50
private const val AVAILABLE_TIMEOUT_MS = 5_000L

/**
 * Sağlayıcı geçişi uçları (`/api` altında, Bearer token korumalı):
 *
 *   GET  /api/models          liste + durum (aktif / dolu / açılış saati) + OpenCode'daki kullanılabilir modeller
 *   PUT  /api/models/order    listenin tamamı yeni sırayla ({entries, resetHour?})
 *   POST /api/models/active   elle aktif yap ({providerId, modelId, variant?})
 */
internal fun Route.modelRoutes(proxy: ProxyDeps, manager: ProviderManager) {

    get("/models") {
        call.guarded(proxy) {
            // Kullanılabilir modeller yalnızca ekleme listesi içindir: OpenCode kapalıysa sıra yine gösterilir.
            var error: String? = null
            val available = try {
                withTimeoutOrNull(AVAILABLE_TIMEOUT_MS) { proxy.gateway.listModels() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OpenCodeException) {
                error = "OpenCode'dan model listesi alınamadı: ${e.message}"
                null
            }
            if (available == null && error == null) error = "OpenCode zamanında yanıt vermedi."
            call.respond(manager.snapshot(available.orEmpty(), error))
        }
    }

    put("/models/order") {
        call.guarded(proxy) {
            val req = call.readBody(ModelOrderRequest.serializer(), default = null)
            if (req.entries.size > MAX_ENTRIES) bad("Listede en fazla $MAX_ENTRIES model olabilir.")
            req.entries.forEach { validModel(it.providerId, it.modelId, it.variant) }
            req.resetHour?.let { if (it !in 0..23) bad("resetHour 0 ile 23 arasında olmalı.") }
            val clean = req.entries.map { it.copy(label = it.label?.trim()?.take(80)?.ifBlank { null }) }
            manager.setOrder(clean, req.resetHour)
            call.respond(manager.snapshot())
        }
    }

    post("/models/active") {
        call.guarded(proxy) {
            val req = call.readBody(SetActiveModelRequest.serializer(), default = null)
            validModel(req.providerId, req.modelId, req.variant)
            manager.activate(ModelRef(req.providerId, req.modelId, req.variant))
            call.respond(manager.snapshot())
        }
    }
}

private fun validModel(providerId: String, modelId: String, variant: String?) {
    if (!MODEL_PART.matches(providerId) || '/' in providerId) bad("Geçersiz sağlayıcı kimliği: $providerId")
    if (!MODEL_PART.matches(modelId)) bad("Geçersiz model kimliği: $modelId")
    if (variant != null && !MODEL_PART.matches(variant)) bad("Geçersiz varyant: $variant")
}
