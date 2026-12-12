package com.gencode.app.core.pairing

import kotlinx.serialization.Serializable

/** Sunucunun ne tür bir cihaz olduğu (yalnızca simge ve etiket için; bağlantı aynıdır). */
@Serializable
enum class DeviceKind {
    /** GenCode'un Sunucu modunda çalıştığı Android cihaz (tablet/telefon). */
    ANDROID,

    /** GenCode uyumlu API'yi çalıştıran bilgisayar. */
    COMPUTER,
}

/** Kumandanın kayıtlı sunucularından biri. [token] yalnızca şifreli depoda tutulur (bkz. [PairedServerRepository]). */
@Serializable
data class PairedServer(
    val id: String,
    val name: String,
    val hosts: List<String>,
    val port: Int,
    val token: String,
    val pairedAtMillis: Long,
    /** Eski kayıtlarda alan yoktur; varsayılan Android sunucu. */
    val kind: DeviceKind = DeviceKind.ANDROID,
) {
    /** Aynı tablet mi? Ad aynı ve adreslerden en az biri ortaksa evet (token yenilenince yeniden eşleşme eskisinin üstüne yazar). */
    fun isSameServer(payload: PairingPayload): Boolean =
        name == payload.name && hosts.any { it in payload.hosts }
}

@Serializable
data class PairedState(
    val servers: List<PairedServer> = emptyList(),
    val activeId: String? = null,
) {
    val active: PairedServer? get() = servers.firstOrNull { it.id == activeId }
}
