package com.gencode.app.core.pairing

/** Şifreleme katmanı. Android'de Keystore tabanlıdır; testlerde sahte bir uygulama verilir. */
interface SecretBox {
    fun encrypt(plain: ByteArray): ByteArray
    /** Anahtar kaybolmuş ya da veri bozuksa istisna fırlatır. */
    fun decrypt(blob: ByteArray): ByteArray
}

/** Şifrelenmiş (Base64) metni tutan basit tek değerli depo. */
interface BlobStorage {
    fun read(): String?
    fun write(value: String)
}
