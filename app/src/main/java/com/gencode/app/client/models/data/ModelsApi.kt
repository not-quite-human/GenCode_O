package com.gencode.app.client.models.data

import com.gencode.app.client.chat.data.ChatApi
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.core.api.ApiPaths
import com.gencode.app.core.api.ModelEntry
import com.gencode.app.core.api.ModelOrderRequest
import com.gencode.app.core.api.ModelsResponse
import com.gencode.app.core.api.ProviderInfo
import com.gencode.app.core.api.ProviderListResponse
import com.gencode.app.core.api.SaveCredentialRequest
import com.gencode.app.core.api.SaveCredentialResponse
import com.gencode.app.core.api.SetActiveModelRequest

/** Modeller ekranının uçları (`/api/models...`). HTTP ayrıntıları ve hata çevirisi [ChatApi]'dedir. */
class ModelsApi(private val api: ChatApi) {

    suspend fun list(ep: ChatEndpoint): ModelsResponse = api.get(ep, ApiPaths.MODELS, ModelsResponse.serializer())

    /** Listenin tamamını yeni sırayla kaydeder (ekleme / çıkarma da bununla yapılır). */
    suspend fun saveOrder(ep: ChatEndpoint, entries: List<ModelEntry>, resetHour: Int? = null): ModelsResponse =
        api.put(
            ep, ApiPaths.MODELS_ORDER,
            ModelOrderRequest.serializer(), ModelOrderRequest(entries, resetHour),
            ModelsResponse.serializer(),
        )

    suspend fun providers(ep: ChatEndpoint): List<ProviderInfo> =
        api.get(ep, ApiPaths.PROVIDERS, ProviderListResponse.serializer()).providers

    /** API anahtarını tablettaki OpenCode'a kaydeder; telefonda tutulmaz. */
    suspend fun saveApiKey(ep: ChatEndpoint, providerId: String, apiKey: String): SaveCredentialResponse =
        api.post(
            ep, ApiPaths.CREDENTIALS,
            SaveCredentialRequest.serializer(), SaveCredentialRequest(providerId, apiKey),
            SaveCredentialResponse.serializer(),
        )

    suspend fun activate(ep: ChatEndpoint, entry: ModelEntry): ModelsResponse =
        api.post(
            ep, ApiPaths.MODELS_ACTIVE,
            SetActiveModelRequest.serializer(), SetActiveModelRequest(entry.providerId, entry.modelId, entry.variant),
            ModelsResponse.serializer(),
        )
}
