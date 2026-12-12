package com.gencode.app.client.files

import com.gencode.app.client.files.data.FileKind
import com.gencode.app.client.files.data.FileLogic
import com.gencode.app.client.files.data.OpenCodePaths
import com.gencode.app.client.files.data.SortKey
import com.gencode.app.client.files.data.SortOrder
import com.gencode.app.core.api.FileEntry
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileLogicTest {
    private fun dir(name: String, t: Long = 0) = FileEntry(name, "/r/$name", "dir", 0, t)
    private fun file(name: String, size: Long = 1, t: Long = 0) = FileEntry(name, "/r/$name", "file", size, t)

    @Test fun arrange_dirsFirst_naturalNameOrder_caseInsensitive() {
        val list = listOf(file("b10.txt"), file("B2.txt"), dir("zeta"), file("a.txt"), dir("Alfa"))
        val r = FileLogic.arrange(list, SortOrder(), "").map { it.name }
        assertEquals(listOf("Alfa", "zeta", "a.txt", "B2.txt", "b10.txt"), r)
    }

    @Test fun arrange_bySizeDescending_keepsDirsFirstByName() {
        val list = listOf(file("s", 1), file("big", 100), dir("d2"), dir("d1"), file("mid", 10))
        val r = FileLogic.arrange(list, SortOrder(SortKey.SIZE, ascending = false), "").map { it.name }
        assertEquals(listOf("d1", "d2", "big", "mid", "s"), r)
    }

    @Test fun arrange_byDate_andQueryFilter() {
        val list = listOf(file("old.kt", t = 1), file("new.kt", t = 9), file("x.md", t = 5))
        assertEquals(listOf("new.kt", "x.md", "old.kt"), FileLogic.arrange(list, SortOrder(SortKey.DATE, false), "").map { it.name })
        assertEquals(listOf("new.kt", "old.kt"), FileLogic.arrange(list, SortOrder(SortKey.DATE, false), " KT ").map { it.name })
    }

    @Test fun sortOrder_tapped() {
        val o = SortOrder()
        assertFalse(o.tapped(SortKey.NAME).ascending)
        assertEquals(SortOrder(SortKey.DATE, false), o.tapped(SortKey.DATE))
        assertEquals(SortOrder(SortKey.NAME, true), SortOrder(SortKey.DATE, false).tapped(SortKey.NAME))
    }

    @Test fun uniqueName_andSuffix() {
        assertEquals("a.txt", FileLogic.uniqueName("a.txt", setOf("b.txt")))
        assertEquals("a (1).txt", FileLogic.uniqueName("a.txt", setOf("A.TXT")))
        assertEquals("a (2).txt", FileLogic.uniqueName("a.txt", setOf("a.txt", "a (1).txt")))
        assertEquals("klasör (1)", FileLogic.uniqueName("klasör", setOf("klasör")))
        assertEquals(".bashrc (1)", FileLogic.uniqueName(".bashrc", setOf(".bashrc")))
        assertEquals("rapor (geri yüklendi).pdf", FileLogic.withSuffix("rapor.pdf", " (geri yüklendi)"))
    }

    @Test fun paths() {
        assertEquals("/a/b", FileLogic.parentOf("/a/b/c.txt"))
        assertEquals("c.txt", FileLogic.nameOf("/a/b/c.txt"))
        assertEquals("/a/b/c", FileLogic.join("/a/b/", "c"))
        assertEquals("arşiv.tar" to ".gz", FileLogic.splitExt("arşiv.tar.gz"))
    }

    @Test fun breadcrumbs_pickMostSpecificRoot() {
        val roots = listOf("/storage/emulated/0", "/storage/emulated/0/GenCode")
        val c = FileLogic.breadcrumbs("/storage/emulated/0/GenCode/app/src", roots)
        assertEquals(listOf("", "GenCode", "app", "src"), c.map { it.label })
        assertEquals(listOf("", "/storage/emulated/0/GenCode", "/storage/emulated/0/GenCode/app", "/storage/emulated/0/GenCode/app/src"), c.map { it.path })
        assertEquals(1, FileLogic.breadcrumbs("", roots).size)
        // "0evil" kökün içi sayılmaz
        val evil = FileLogic.breadcrumbs("/storage/emulated/0evil/x", roots)
        assertEquals("storage", evil[1].label)
    }

    @Test fun kinds() {
        assertEquals(FileKind.IMAGE, FileLogic.kindOfName("FOTO.JPG"))
        assertEquals(FileKind.TEXT, FileLogic.kindOfName("Main.kt"))
        assertEquals(FileKind.TEXT, FileLogic.kindOfName("README"))
        assertEquals(FileKind.TEXT, FileLogic.kindOfName(".gitignore"))
        assertEquals(FileKind.OTHER, FileLogic.kindOfName("a.zip"))
        assertEquals(FileKind.DIR, FileLogic.kindOf(dir("x")))
    }

    @Test fun internalNames() {
        assertTrue(FileLogic.isInternalName(".gencode_trash"))
        assertTrue(FileLogic.isInternalName(".a.txt.17000.gencode-part"))
        assertFalse(FileLogic.isInternalName("gencode_trash"))
    }

    @Test fun parseTrashName() {
        val utc = TimeZone.getTimeZone("UTC")
        val p = FileLogic.parseTrashName("20261203-141500_b.txt", utc)
        assertEquals("b.txt", p.originalName)
        assertEquals(1_796_307_300_000L, p.trashedAtMillis)
        assertEquals("b.txt", FileLogic.parseTrashName("20261203-141500_2_b.txt", utc).originalName)
        val plain = FileLogic.parseTrashName("kendi-adi.txt", utc)
        assertNull(plain.trashedAtMillis); assertEquals("kendi-adi.txt", plain.originalName)
    }

    @Test fun textHelpers() {
        assertTrue(FileLogic.looksBinary(byteArrayOf(65, 0, 66)))
        assertFalse(FileLogic.looksBinary("merhaba".toByteArray()))
        val cut = "çay".toByteArray().copyOf(1) // "ç"nin yarısı
        assertEquals("", FileLogic.decodeText(cut, truncated = true))
    }

    @Test fun formatSize_andDate() {
        assertEquals("0 B", FileLogic.formatSize(0, Locale.US))
        assertEquals("1.5 KB", FileLogic.formatSize(1536, Locale.US))
        assertEquals("1.0 MB", FileLogic.formatSize(1024L * 1024, Locale.US))
        assertEquals("250 MB", FileLogic.formatSize(250L * 1024 * 1024, Locale.US))
        val utc = TimeZone.getTimeZone("UTC")
        val now = 1_796_307_300_000L // 2026-12-03 14:15 UTC
        assertEquals("14:15", FileLogic.formatDate(now, now, Locale.US, utc))
        assertEquals("3 Dec 2025", FileLogic.formatDate(now - 365L * 86_400_000, now, Locale.US, utc))
        assertEquals("", FileLogic.formatDate(0, now, Locale.US, utc))
    }

    @Test fun openCodePaths() {
        assertEquals("/root/projeler", OpenCodePaths.toOpenCodePath("/storage/emulated/0/GenCode"))
        assertEquals("/root/projeler/app/src", OpenCodePaths.toOpenCodePath("/storage/emulated/0/GenCode/app/src"))
        assertNull(OpenCodePaths.toOpenCodePath("/storage/emulated/0/Download"))
        assertNull(OpenCodePaths.toOpenCodePath("/storage/emulated/0/GenCodeEvil"))
    }

    @Test fun searchLocationIsRelativeToSearchStart() {
        assertEquals("./", FileLogic.searchLocation("/r/a.txt", "/r"))
        assertEquals("./x/y/", FileLogic.searchLocation("/r/x/y/a.txt", "/r/"))
        assertEquals("/r/x", FileLogic.searchLocation("/r/x/a.txt", ""))
        assertEquals("/other", FileLogic.searchLocation("/other/a.txt", "/r"))
    }
}
