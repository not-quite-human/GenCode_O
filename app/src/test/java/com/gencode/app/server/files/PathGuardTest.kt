package com.gencode.app.server.files

import io.ktor.http.HttpStatusCode
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PathGuardTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var base: File     // geçici kök
    private lateinit var root: File     // izin verilen kök: base/root
    private lateinit var outside: File  // base/outside: izin verilmeyen
    private var roots = listOf<String>()
    private val guard = PathGuard(roots = { roots })

    @Before fun setUp() {
        base = tmp.root.canonicalFile
        root = File(base, "root").also { it.mkdirs() }
        outside = File(base, "outside").also { it.mkdirs() }
        roots = listOf(root.path)
    }

    private fun status(block: () -> Unit): HttpStatusCode = try {
        block(); fail("Hata bekleniyordu"); HttpStatusCode.OK
    } catch (e: FileApiException) { e.status }

    @Test fun insidePath_isAllowed() {
        File(root, "a").mkdirs()
        assertEquals(File(root, "a"), guard.resolve(File(root, "a").path))
    }

    @Test fun nonExistentPathInsideRoot_isAllowed() {
        assertEquals(File(root, "yeni/klasor"), guard.resolve("${root.path}/yeni/klasor"))
    }

    @Test fun rootItself_isAllowed() = assertEquals(root, guard.resolve(root.path))

    @Test fun dotDotEscape_is403() {
        assertEquals(HttpStatusCode.Forbidden, status { guard.resolve("${root.path}/../outside") })
        assertEquals(HttpStatusCode.Forbidden, status { guard.resolve("${root.path}/a/../../outside/x.txt") })
        assertEquals(HttpStatusCode.Forbidden, status { guard.resolve("${root.path}/../../../../etc/passwd") })
    }

    @Test fun dotDotThatStaysInside_isAllowed() {
        File(root, "a").mkdirs()
        assertEquals(File(root, "b"), guard.resolve("${root.path}/a/../b"))
    }

    @Test fun siblingWithSamePrefix_is403() {
        val evil = File(base, "root-evil").also { it.mkdirs() }
        assertEquals(HttpStatusCode.Forbidden, status { guard.resolve(evil.path) })
        assertEquals(HttpStatusCode.Forbidden, status { guard.resolve("${root.path}-evil/x") })
    }

    @Test fun symlinkInsideRootPointingOutside_is403() {
        val link = File(root, "kacis")
        try { Files.createSymbolicLink(link.toPath(), outside.toPath()) } catch (e: Exception) { return } // symlink desteklenmiyorsa atla
        assertEquals(HttpStatusCode.Forbidden, status { guard.resolve(link.path) })
        assertEquals(HttpStatusCode.Forbidden, status { guard.resolve("${link.path}/gizli.txt") })
    }

    @Test fun symlinkInsideRootPointingInside_isAllowed() {
        val real = File(root, "gercek").also { it.mkdirs() }
        val link = File(root, "kisayol")
        try { Files.createSymbolicLink(link.toPath(), real.toPath()) } catch (e: Exception) { return }
        assertEquals(real, guard.resolve(link.path))
    }

    @Test fun badInputs_are400() {
        assertEquals(HttpStatusCode.BadRequest, status { guard.resolve(null) })
        assertEquals(HttpStatusCode.BadRequest, status { guard.resolve("") })
        assertEquals(HttpStatusCode.BadRequest, status { guard.resolve("   ") })
        assertEquals(HttpStatusCode.BadRequest, status { guard.resolve("goreli/yol") })
        assertEquals(HttpStatusCode.BadRequest, status { guard.resolve("${root.path}/a\u0000b") })
    }

    @Test fun rootsAreReadLive() {
        assertEquals(HttpStatusCode.Forbidden, status { guard.resolve(outside.path) })
        roots = listOf(root.path, outside.path)
        assertEquals(outside, guard.resolve(outside.path))
        roots = emptyList()
        assertEquals(HttpStatusCode.Forbidden, status { guard.resolve(root.path) })
    }

    @Test fun missingRootDirectory_isIgnored() {
        roots = listOf("${base.path}/yok", root.path)
        assertEquals(listOf(root), guard.canonicalRoots())
    }

    @Test fun mostSpecificRootWins() {
        val sub = File(root, "proje").also { it.mkdirs() }
        roots = listOf(root.path, sub.path)
        assertEquals(sub, guard.rootOf(File(sub, "x.txt")))
        assertTrue(guard.isRoot(sub))
    }

    @Test fun trashDetection() {
        val inTrash = File(root, ".gencode_trash/20260101-000000_a.txt")
        assertTrue(guard.isInTrash(inTrash))
        assertTrue(guard.isInTrash(File(root, ".gencode_trash")))
        assertFalse(guard.isInTrash(File(root, "a.txt")))
    }

    @Test fun validateName() {
        assertEquals("a.txt", guard.validateName("  a.txt "))
        for (bad in listOf("", " ", ".", "..", "a/b", "a\\b", "a\u0000b", "x".repeat(300))) {
            assertEquals("'$bad'", HttpStatusCode.BadRequest, status { guard.validateName(bad) })
        }
    }
}
