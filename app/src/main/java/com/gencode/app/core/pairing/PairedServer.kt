package com.gencode.app.core.pairing

import kotlinx.serialization.Serializable

/** Kumandanın kayıtlı tabletlerinden biri. [token] yalnızca şifreli depoda tutulur (bkz. [PairedServerRepository]). */
@Serializable
data class PairedServer(
    val id: String,
    val name: String,
    val hosts: List<String>,
    val port: Int,
    val token: String,
    val pairedAtMillis: Long,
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
