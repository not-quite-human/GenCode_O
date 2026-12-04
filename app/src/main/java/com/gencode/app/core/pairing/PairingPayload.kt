package com.gencode.app.core.pairing

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Tablet → telefon eşleştirme bilgisi (QR kodun içeriği).
 *
 * JSON biçimi (sürüm 1):
 * `{"v":1,"name":"<cihaz adı>","hosts":["100.x.x.x","192.168.x.x"],"port":8080,"token":"<token>"}`
 *
 * `hosts` sıralıdır: Tailscale IP'si (varsa) ilk sıradadır; kumanda sırayla dener.
 */
@Serializable
data class PairingPayload(
    val v: Int = VERSION,
    val name: String,
    val hosts: List<String>,
    val port: Int,
    val token: String,
) {
    fun toJson(): String = json.encodeToString(this)

    companion object {
        const val VERSION = 1
        const val MAX_HOSTS = 8
        const val MAX_TOKEN_LENGTH = 512
        const val DEFAULT_NAME = "GenCode"

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** IPv4 adresi ya da basit bir ana makine adı. Boşluk, '/', '@', '?', '#', ':' gibi karakterlere izin vermez. */
        private val HOST_REGEX = Regex("^[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?$")

        /** Elle girişte de aynı doğrulama kullanılsın diye açık bırakıldı. */
        fun validate(name: String, hosts: List<String>, port: Int, token: String): PairingParseResult {
            val cleanHosts = hosts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (cleanHosts.isEmpty() || cleanHosts.size > MAX_HOSTS) return PairingParseResult.Invalid(InvalidReason.HOSTS)
            if (cleanHosts.any { !HOST_REGEX.matches(it) }) return PairingParseResult.Invalid(InvalidReason.HOST_FORMAT)
            if (port !in 1..65_535) return PairingParseResult.Invalid(InvalidReason.PORT)
            val cleanToken = token.trim()
            if (cleanToken.isEmpty() || cleanToken.length > MAX_TOKEN_LENGTH || cleanToken.any { it.isWhitespace() }) {
                return PairingParseResult.Invalid(InvalidReason.TOKEN)
            }
            val cleanName = name.trim().take(80).ifEmpty { DEFAULT_NAME }
            return PairingParseResult.Ok(PairingPayload(VERSION, cleanName, cleanHosts, port, cleanToken))
        }

        /** QR'dan okunan ham metni çözer. GenCode'a ait olmayan her şey [PairingParseResult.NotGenCode] olur. */
        fun parse(raw: String?): PairingParseResult {
            if (raw.isNullOrBlank()) return PairingParseResult.NotGenCode
            val obj: JsonObject = try {
                json.parseToJsonElement(raw.trim()).jsonObject
            } catch (_: Exception) {
                return PairingParseResult.NotGenCode
            }
            // Alan adlarından üçü yoksa bu bizim kodumuz değil (başka bir JSON olabilir).
            if (listOf("v", "hosts", "token").any { it !in obj }) return PairingParseResult.NotGenCode
            val decoded = try {
                json.decodeFromJsonElement(PairingPayload.serializer(), obj)
            } catch (_: Exception) {
                return PairingParseResult.Invalid(InvalidReason.FORMAT)
            }
            if (decoded.v != VERSION) return PairingParseResult.UnsupportedVersion(decoded.v)
            return validate(decoded.name, decoded.hosts, decoded.port, decoded.token)
        }
    }
}

enum class InvalidReason { FORMAT, HOSTS, HOST_FORMAT, PORT, TOKEN }

sealed interface PairingParseResult {
    data class Ok(val payload: PairingPayload) : PairingParseResult
    /** JSON değil ya da GenCode alanları yok. */
    data object NotGenCode : PairingParseResult
    data class UnsupportedVersion(val version: Int) : PairingParseResult
    data class Invalid(val reason: InvalidReason) : PairingParseResult
}
