package com.gencode.app.core.api

import kotlinx.serialization.json.Json

/**
 * GenCode API'sinin (sunucu ↔ kumanda) ortak JSON ayarı. Her iki taraf da aynı örneği kullanır.
 *
 * - `ignoreUnknownKeys`: sunucu yeni alan eklerse eski kumanda kırılmaz.
 * - `explicitNulls = false`: boş (null) alanlar JSON'a yazılmaz, eksik alan okunurken null sayılır.
 * - Çok biçimli ([GenCodeEvent]) sınıflarda ayırt edici alan, kotlinx.serialization varsayılanı olan `type`'tır.
 */
object GenCodeJson {
    val instance: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
}
