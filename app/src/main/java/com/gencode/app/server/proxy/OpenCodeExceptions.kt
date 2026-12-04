package com.gencode.app.server.proxy

/** OpenCode ile konuşurken oluşan hataların kökü. Rotalar bunları GenCode hata yanıtlarına çevirir. */
sealed class OpenCodeException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** OpenCode'a bağlanılamadı ya da yanıt vermedi (kapalı, çöktü, zaman aşımı). */
class OpenCodeUnavailableException(cause: Throwable? = null) :
    OpenCodeException("OpenCode'a ulaşılamıyor", cause)

/** OpenCode, GenCode'un gönderdiği parolayı reddetti (401). */
class OpenCodeAuthException : OpenCodeException("OpenCode parolası reddedildi")

/** OpenCode başarısız HTTP durumu döndürdü. [tag] OpenCode'un `_tag` hata türü (varsa). */
class OpenCodeHttpException(val status: Int, val tag: String?, message: String) : OpenCodeException(message)

/** OpenCode'un yanıtı beklenen biçimde değil (API sürümü uyuşmazlığı belirtisi). */
class OpenCodeProtocolException(message: String, cause: Throwable? = null) : OpenCodeException(message, cause)
