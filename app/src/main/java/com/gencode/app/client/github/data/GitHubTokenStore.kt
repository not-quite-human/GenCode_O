package com.gencode.app.client.github.data

import android.content.Context
import com.gencode.app.core.pairing.BlobStorage
import com.gencode.app.core.pairing.KeystoreSecretBox
import com.gencode.app.core.pairing.SecretBox
import com.gencode.app.core.pairing.SharedPrefsBlobStorage
import java.util.Base64
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * GitHub token'ının şifreli deposu. Eşleştirme deposuyla aynı yöntem: Android Keystore'daki AES-256-GCM
 * anahtarıyla şifrelenir, Base64 olarak uygulamanın özel SharedPreferences dosyasına yazılır. Token düz metin
 * olarak hiçbir yerde saklanmaz. Şifre çözülemezse (Keystore anahtarı sıfırlandı) token yok sayılır.
 */
class GitHubTokenStore(
    private val storage: BlobStorage,
    private val box: SecretBox,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()

    suspend fun read(): String? = withContext(io) {
        mutex.withLock {
            val blob = storage.read()?.takeIf { it.isNotEmpty() } ?: return@withLock null
            try {
                box.decrypt(Base64.getDecoder().decode(blob)).toString(Charsets.UTF_8).takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
        }
    }

    suspend fun save(token: String) = withContext(io) {
        require(token.isNotEmpty()) { "Token boş olamaz" }
        mutex.withLock {
            storage.write(Base64.getEncoder().encodeToString(box.encrypt(token.toByteArray(Charsets.UTF_8))))
        }
    }

    suspend fun clear() = withContext(io) { mutex.withLock { storage.write("") } }

    companion object {
        /** Eşleştirme anahtarından ayrı bir Keystore anahtarı kullanılır. */
        private const val KEY_ALIAS = "gencode_github_key_v1"
        private const val PREF_KEY = "github_token"

        fun create(context: Context): GitHubTokenStore =
            GitHubTokenStore(SharedPrefsBlobStorage(context, key = PREF_KEY), KeystoreSecretBox(KEY_ALIAS))
    }
}
