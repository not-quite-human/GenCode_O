package com.gencode.app.server.files

import io.ktor.http.HttpStatusCode
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileServiceTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var root: File
    private lateinit var service: FileService

    @Before fun setUp() {
        root = File(tmp.root.canonicalFile, "root").also { it.mkdirs() }
        service = FileService(PathGuard(roots = { listOf(root.path) }), clock = { 1_700_000_000_000 })
    }

    private fun f(name: String) = File(root, name)
    private fun write(name: String, text: String = "x"): File = f(name).also { it.parentFile.mkdirs(); it.writeText(text) }

    private fun fails(status: HttpStatusCode, block: () -> Unit): FileApiException = try {
        block(); fail("Hata bekleniyordu"); throw AssertionError()
    } catch (e: FileApiException) { assertEquals(e.message, status, e.status); e }

    @Test fun list_sortsDirsFirstThenName() {
        write("b.txt", "12345"); write("A.txt"); f("zdir").mkdirs(); f("adir").mkdirs()
        val r = service.list(root.path)
        assertEquals(listOf("adir", "zdir", "A.txt", "b.txt"), r.entries.map { it.name })
        assertNull(r.parent)
        assertEquals(5L, r.entries.first { it.name == "b.txt" }.size)
        assertEquals("dir", r.entries.first { it.name == "adir" }.type)
    }

    // ---- arama (tüm alt klasörler) ----------------------------------------------------------------

    @Test fun search_findsMatchesInAllSubfolders() {
        write("Rapor.txt"); write("a/b/c/eski-rapor.md"); write("a/notlar.txt"); f("x/raporlar").mkdirs()
        val r = service.search(root.path, "RAPOR")
        assertEquals(listOf("raporlar", "eski-rapor.md", "Rapor.txt"), r.entries.map { it.name })
        assertEquals(f("a/b/c/eski-rapor.md").path, r.entries.first { it.name == "eski-rapor.md" }.path)
        assertFalse(r.truncated)
    }

    @Test fun search_startsFromGivenFolderOnly() {
        write("a/rapor.txt"); write("b/rapor.txt")
        assertEquals(listOf(f("a/rapor.txt").path), service.search(f("a").path, "rapor").entries.map { it.path })
    }

    @Test fun search_withoutPathSearchesAllRoots() {
        write("deep/er/rapor.txt")
        assertEquals("", service.search(null, "rapor").path)
        assertEquals(1, service.search("", "rapor").entries.size)
    }

    @Test fun search_skipsTrashAndPartialUploads() {
        write("rapor.txt")
        service.trash(f("rapor.txt").path)
        write("sub/.rapor2.txt.123.gencode-part")
        assertTrue(service.search(root.path, "rapor").entries.isEmpty())
    }

    @Test fun search_stopsAtLimitAndSaysSo() {
        repeat(5) { write("d$it/rapor$it.txt") }
        val r = service.search(root.path, "rapor", maxResults = 3)
        assertEquals(3, r.entries.size)
        assertTrue(r.truncated)
    }

    @Test fun search_rejectsEmptyQueryAndTraversal() {
        fails(HttpStatusCode.BadRequest) { service.search(root.path, "  ") }
        fails(HttpStatusCode.Forbidden) { service.search("${root.path}/../..", "x") }
        fails(HttpStatusCode.NotFound) { service.search(f("yok").path, "x") }
    }

    @Test fun list_subdirHasParent() {
        write("a/b.txt")
        assertEquals(f("a").parent, service.list(f("a").path).parent)
    }

    @Test fun list_blankPath_returnsRoots() {
        val r = service.list(null)
        assertEquals(listOf(root.path), r.entries.map { it.path })
    }

    @Test fun list_errors() {
        fails(HttpStatusCode.NotFound) { service.list(f("yok").path) }
        write("d.txt")
        fails(HttpStatusCode.BadRequest) { service.list(f("d.txt").path) }
        fails(HttpStatusCode.Forbidden) { service.list("${root.path}/../") }
    }

    @Test fun download_errors() {
        fails(HttpStatusCode.NotFound) { service.fileForDownload(f("yok").path) }
        f("d").mkdirs()
        fails(HttpStatusCode.BadRequest) { service.fileForDownload(f("d").path) }
        assertEquals(write("ok.txt"), service.fileForDownload(f("ok.txt").path))
    }

    @Test fun mkdir_and_conflict() {
        service.mkdir(f("yeni").path)
        assertTrue(f("yeni").isDirectory)
        fails(HttpStatusCode.Conflict) { service.mkdir(f("yeni").path) }
        fails(HttpStatusCode.NotFound) { service.mkdir(f("yok/alt").path) }
        fails(HttpStatusCode.Forbidden) { service.mkdir("${root.path}/../disari") }
    }

    @Test fun rename() {
        write("a.txt", "içerik")
        service.rename(f("a.txt").path, "b.txt")
        assertFalse(f("a.txt").exists()); assertEquals("içerik", f("b.txt").readText())
        write("c.txt")
        fails(HttpStatusCode.Conflict) { service.rename(f("b.txt").path, "c.txt") }
        fails(HttpStatusCode.BadRequest) { service.rename(f("b.txt").path, "../kacis.txt") }
        fails(HttpStatusCode.BadRequest) { service.rename(f("b.txt").path, "a/b") }
        fails(HttpStatusCode.Forbidden) { service.rename(root.path, "baska") }
        fails(HttpStatusCode.NotFound) { service.rename(f("yok").path, "x") }
    }

    @Test fun move_file_and_dir() {
        write("a.txt", "A"); write("d/x.txt", "X"); f("hedef").mkdirs()
        service.move(f("a.txt").path, f("hedef/a.txt").path, false)
        assertEquals("A", f("hedef/a.txt").readText()); assertFalse(f("a.txt").exists())
        service.move(f("d").path, f("hedef/d").path, false)
        assertEquals("X", f("hedef/d/x.txt").readText()); assertFalse(f("d").exists())
    }

    @Test fun move_conflictsAndOverwrite() {
        write("a.txt", "A"); write("b.txt", "B")
        fails(HttpStatusCode.Conflict) { service.move(f("a.txt").path, f("b.txt").path, false) }
        service.move(f("a.txt").path, f("b.txt").path, true)
        assertEquals("A", f("b.txt").readText())
        write("c.txt"); f("klasor").mkdirs()
        fails(HttpStatusCode.Conflict) { service.move(f("c.txt").path, f("klasor").path, true) } // klasörün üstüne yazılmaz
    }

    @Test fun move_dirIntoItself_is400() {
        write("d/x.txt")
        fails(HttpStatusCode.BadRequest) { service.move(f("d").path, f("d/alt").path, false) }
        fails(HttpStatusCode.BadRequest) { service.copy(f("d").path, f("d/alt").path, false) }
        fails(HttpStatusCode.BadRequest) { service.move(f("d").path, f("d").path, false) }
    }

    @Test fun move_outsideRoot_is403_andNothingMoves() {
        write("a.txt")
        val out = File(root.parentFile, "disari.txt")
        fails(HttpStatusCode.Forbidden) { service.move(f("a.txt").path, out.path, false) }
        fails(HttpStatusCode.Forbidden) { service.copy(f("a.txt").path, "${root.path}/../disari.txt", false) }
        fails(HttpStatusCode.Forbidden) { service.move(out.path, f("b.txt").path, false) }
        assertTrue(f("a.txt").exists()); assertFalse(out.exists())
    }

    @Test fun move_rootAndTrashDir_forbidden() {
        f("x").mkdirs()
        fails(HttpStatusCode.Forbidden) { service.move(root.path, f("x/r").path, false) }
        write("a.txt"); service.trash(f("a.txt").path)
        fails(HttpStatusCode.Forbidden) { service.move(f(".gencode_trash").path, f("x/t").path, false) }
    }

    @Test fun copy_dirRecursive_skipsSymlinks() {
        write("d/x.txt", "X"); write("d/sub/y.txt", "Y")
        val outside = File(root.parentFile, "gizli.txt").also { it.writeText("GİZLİ") }
        try { Files.createSymbolicLink(f("d/link.txt").toPath(), outside.toPath()) } catch (_: Exception) {}
        service.copy(f("d").path, f("kopya").path, false)
        assertEquals("X", f("kopya/x.txt").readText()); assertEquals("Y", f("kopya/sub/y.txt").readText())
        assertFalse(f("kopya/link.txt").exists())
        assertTrue(f("d/x.txt").exists()) // kaynak yerinde
    }

    @Test fun copy_fileConflict() {
        write("a.txt", "A"); write("b.txt", "B")
        fails(HttpStatusCode.Conflict) { service.copy(f("a.txt").path, f("b.txt").path, false) }
        service.copy(f("a.txt").path, f("b.txt").path, true)
        assertEquals("A", f("b.txt").readText())
    }

    @Test fun trash_movesInsteadOfDeleting_andKeepsContent() {
        write("a.txt", "önemli"); write("d/x.txt", "X")
        val r = service.trash(f("a.txt").path)
        assertFalse(f("a.txt").exists())
        assertTrue(r.trashPath.startsWith(f(".gencode_trash").path))
        assertEquals("önemli", File(r.trashPath).readText())
        service.trash(f("d").path)
        assertFalse(f("d").exists())
    }

    @Test fun trash_sameNameTwice_doesNotOverwrite() {
        write("a.txt", "1"); val r1 = service.trash(f("a.txt").path)
        write("a.txt", "2"); val r2 = service.trash(f("a.txt").path)
        assertTrue(r1.trashPath != r2.trashPath)
        assertEquals("1", File(r1.trashPath).readText()); assertEquals("2", File(r2.trashPath).readText())
    }

    @Test fun trash_errors() {
        fails(HttpStatusCode.Forbidden) { service.trash(root.path) }
        fails(HttpStatusCode.NotFound) { service.trash(f("yok").path) }
        fails(HttpStatusCode.Forbidden) { service.trash("${root.path}/../x") }
        write("a.txt"); val r = service.trash(f("a.txt").path)
        fails(HttpStatusCode.BadRequest) { service.trash(r.trashPath) } // çöpteki öğe tekrar "silinmez"
    }

    @Test fun emptyTrash_deletesPermanently_andReportsCounts() {
        write("a.txt", "12345"); write("d/x.txt", "123")
        service.trash(f("a.txt").path); service.trash(f("d").path)
        val r = service.emptyTrash()
        assertEquals(2, r.deletedItems); assertEquals(8L, r.freedBytes)
        assertEquals(0, f(".gencode_trash").listFiles()!!.size)
        assertEquals(0, service.emptyTrash().deletedItems) // boşken sorun çıkmaz
    }

    @Test fun deleteFromTrash_removesOnlyThatItem_andReportsBytes() {
        write("a.txt", "12345"); write("d/x.txt", "123")
        val a = service.trash(f("a.txt").path); val d = service.trash(f("d").path)
        val r = service.deleteFromTrash(a.trashPath)
        assertEquals(1, r.deletedItems); assertEquals(5L, r.freedBytes)
        assertFalse(File(a.trashPath).exists()); assertTrue(File(d.trashPath).exists())
        assertEquals(3L, service.deleteFromTrash(d.trashPath).freedBytes)
        assertEquals(0, f(".gencode_trash").listFiles()!!.size)
    }

    @Test fun deleteFromTrash_rejectsNonTrashPaths() {
        write("a.txt")
        fails(HttpStatusCode.BadRequest) { service.deleteFromTrash(f("a.txt").path) }          // çöpte değil
        service.trash(f("a.txt").path)
        fails(HttpStatusCode.BadRequest) { service.deleteFromTrash(f(".gencode_trash").path) } // çöp klasörünün kendisi
        fails(HttpStatusCode.NotFound) { service.deleteFromTrash(f(".gencode_trash/yok").path) }
        fails(HttpStatusCode.Forbidden) { service.deleteFromTrash("${root.path}/../") }
    }

    @Test fun emptyTrash_doesNotFollowSymlinksOutOfRoot() {
        val outside = File(root.parentFile, "disari").also { it.mkdirs() }
        val secret = File(outside, "dokunma.txt").also { it.writeText("kalmalı") }
        write("d/x.txt")
        try { Files.createSymbolicLink(f("d/kacis").toPath(), outside.toPath()) } catch (_: Exception) { return }
        service.trash(f("d").path)
        service.emptyTrash()
        assertTrue("Çöp boşaltma kök dışındaki dosyayı sildi!", secret.exists())
    }

    @Test fun upload_commitAndConflict() {
        val t = service.beginUpload(root.path, "yeni.txt", false)
        t.temp.writeText("veri")
        assertEquals(4L, service.commitUpload(t))
        assertEquals("veri", f("yeni.txt").readText()); assertFalse(t.temp.exists())
        fails(HttpStatusCode.Conflict) { service.beginUpload(root.path, "yeni.txt", false) }
        val t2 = service.beginUpload(root.path, "yeni.txt", true)
        t2.temp.writeText("v2"); service.commitUpload(t2)
        assertEquals("v2", f("yeni.txt").readText())
    }

    @Test fun upload_nameTraversalIsStripped_orRejected() {
        val t = service.beginUpload(root.path, "../../etc/passwd", false)
        assertEquals(f("passwd"), t.target) // yalnızca son bileşen
        val w = service.beginUpload(root.path, "C:\\Users\\x\\foto.jpg", false)
        assertEquals(f("foto.jpg"), w.target)
        fails(HttpStatusCode.BadRequest) { service.beginUpload(root.path, "..", false) }
        fails(HttpStatusCode.BadRequest) { service.beginUpload(root.path, null, false) }
        fails(HttpStatusCode.Forbidden) { service.beginUpload("${root.path}/..", "a.txt", false) }
        fails(HttpStatusCode.NotFound) { service.beginUpload(f("yok").path, "a.txt", false) }
    }

    @Test fun upload_abortRemovesTempFile() {
        val t = service.beginUpload(root.path, "yarim.bin", false)
        t.temp.writeText("yarım"); service.abortUpload(t)
        assertFalse(t.temp.exists()); assertFalse(f("yarim.bin").exists())
    }

    @Test fun upload_intoTrash_is400() {
        write("a.txt"); service.trash(f("a.txt").path)
        fails(HttpStatusCode.BadRequest) { service.beginUpload(f(".gencode_trash").path, "b.txt", false) }
    }
}
