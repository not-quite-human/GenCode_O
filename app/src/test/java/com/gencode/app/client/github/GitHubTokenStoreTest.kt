package com.gencode.app.client.github

import com.gencode.app.client.github.data.GitHubTokenStore
import com.gencode.app.core.pairing.BlobStorage
import com.gencode.app.core.pairing.SecretBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

private class MemoryStorage : BlobStorage {
    var value: String? = null
    override fun read() = value
    override fun write(value: String) { this.value = value }
}

/** Gerçek şifreleme değil: yalnızca "düz metin saklanmıyor" davranışını sınar. */
private class XorBox(private val key: Int = 0x33) : SecretBox {
    override fun encrypt(plain: ByteArray) = ByteArray(plain.size) { (plain[it].toInt() xor key).toByte() }
    override fun decrypt(blob: ByteArray): ByteArray {
        check(blob.isNotEmpty())
        return ByteArray(blob.size) { (blob[it].toInt() xor key).toByte() }
    }
}

private class BrokenBox : SecretBox {
    override fun encrypt(plain: ByteArray) = plain
    override fun decrypt(blob: ByteArray): ByteArray = throw IllegalStateException("anahtar yok")
}

class GitHubTokenStoreTest {

    @Test fun savedTokenIsNotPlaintextAndSurvivesNewInstance() = runBlocking {
        val storage = MemoryStorage()
        GitHubTokenStore(storage, XorBox(), Dispatchers.Unconfined).save("github_pat_SECRET")
        assertFalse(storage.value!!.contains("github_pat_SECRET"))
        assertEquals("github_pat_SECRET", GitHubTokenStore(storage, XorBox(), Dispatchers.Unconfined).read())
    }

    @Test fun emptyStoreReadsNull() = runBlocking {
        assertNull(GitHubTokenStore(MemoryStorage(), XorBox(), Dispatchers.Unconfined).read())
    }

    @Test fun clearRemovesToken() = runBlocking {
        val store = GitHubTokenStore(MemoryStorage(), XorBox(), Dispatchers.Unconfined)
        store.save("t")
        store.clear()
        assertNull(store.read())
    }

    @Test fun undecryptableBlobReadsNull() = runBlocking {
        val storage = MemoryStorage().apply { value = "AAAA" }
        assertNull(GitHubTokenStore(storage, BrokenBox(), Dispatchers.Unconfined).read())
    }
}
