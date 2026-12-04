package com.gencode.app.server.pairing

import com.gencode.app.core.pairing.PairingParseResult
import com.gencode.app.core.pairing.PairingPayload
import com.gencode.app.server.net.DeviceAddress

/**
 * QR'a girecek bilgiyi hazırlar. Tailscale IP'si (varsa) `hosts` listesinin başına konur; diğer adresler
 * bulundukları sırayla arkadan gelir. Adres yoksa ya da bilgi geçersizse null (QR gösterilmez).
 */
fun buildPairingPayload(
    deviceName: String,
    addresses: List<DeviceAddress>,
    port: Int,
    token: String?,
): PairingPayload? {
    if (token.isNullOrEmpty()) return null
    val hosts = addresses.sortedByDescending { it.isTailscale }.map { it.ip }
    return (PairingPayload.validate(deviceName, hosts, port, token) as? PairingParseResult.Ok)?.payload
}
