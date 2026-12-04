package com.gencode.app.core.pairing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class MemoryStorage : BlobStorage {
    var value: String? = null
    override fun read() = value
    override fun write(value: String) { this.value = value }
}

/** Gerçek şifreleme değil: yalnızca "düz metin saklanmıyor" ve "çözülemezse boş başla" davranışını sınar. */
private class XorBox(private val key: Int = 0x5A) : SecretBox {
    override fun encrypt(plain: ByteArray) = ByteArray(plain.size) { (plain[it].toInt() xor key).toByte() }
    override fun decrypt(blob: ByteArray): ByteArray {
        check(blob.isNotEmpty())
        return ByteArray(blob.size) { (blob[it].toInt() xor key).toByte() }
    }
}

class PairedServerRepositoryTest {
    private var ids = 0
    private fun repo(storage: BlobStorage, box: SecretBox = XorBox()) =
        PairedServerRepository(storage, box, Dispatchers.Unconfined, { "id${++ids}" }, { 1_000L })

    private fun payload(name: String = "Tablet", host: String = "100.64.0.1", token: String = "tok") =
        PairingPayload(name = name, hosts = listOf(host), port = 8080, token = token)

    @Test fun savedStateSurvivesNewInstanceAndIsNotPlaintext() = runBlocking {
        val storage = MemoryStorage()
        repo(storage).upsert(payload(token = "SECRET-TOKEN"))
        assertFalse(storage.value!!.contains("SECRET-TOKEN"))

        val again = repo(storage)
        again.load()
        assertEquals("SECRET-TOKEN", again.state.value.active!!.token)
    }

    @Test fun repairingSameTabletReplacesTokenInsteadOfDuplicating() = runBlocking {
        val r = repo(MemoryStorage())
        val first = r.upsert(payload(token = "old"))
        val second = r.upsert(payload(token = "new"))
        assertEquals(first.id, second.id)
        assertEquals(1, r.state.value.servers.size)
        assertEquals("new", r.state.value.servers.single().token)
    }

    @Test fun multipleTabletsAndRemove() = runBlocking {
        val r = repo(MemoryStorage())
        val a = r.upsert(payload("A", "100.64.0.1"))
        val b = r.upsert(payload("B", "100.64.0.2"))
        assertEquals(2, r.state.value.servers.size)
        assertEquals(b.id, r.state.value.activeId)
        r.setActive(a.id)
        assertEquals(a.id, r.state.value.activeId)
        r.remove(a.id)
        assertEquals(b.id, r.state.value.activeId)
        r.remove(b.id)
        assertTrue(r.state.value.servers.isEmpty())
        assertNull(r.state.value.activeId)
    }

    @Test fun undecryptableDataStartsEmpty() = runBlocking {
        val storage = MemoryStorage()
        repo(storage, XorBox(1)).upsert(payload())
        val other = repo(storage, XorBox(2))
        other.load()
        assertTrue(other.state.value.servers.isEmpty())
    }
}
