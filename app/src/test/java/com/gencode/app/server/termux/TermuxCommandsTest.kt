package com.gencode.app.server.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class TermuxCommandsTest {
    private val c = TermuxBridgeConfig()

    @Test
    fun displayCommand_matchesProjectSpec() {
        assertEquals(
            "proot-distro login ubuntu -- opencode serve --hostname 127.0.0.1 --port 4096",
            TermuxCommands.displayCommand(c),
        )
    }

    @Test
    fun start_isDetachedAndLoopbackOnly() {
        val s = TermuxCommands.start(c)
        assertTrue(s.startsWith("proot-distro login ubuntu --detach"))
        assertTrue(s.contains("opencode serve --hostname 127.0.0.1 --port 4096"))
        assertFalse(s.contains("0.0.0.0"))
        assertFalse(s.contains("OPENCODE_PASSWORD"))
    }

    @Test
    fun start_passesPasswordQuoted() {
        val s = TermuxCommands.start(c.copy(password = "a'b c"))
        assertTrue(s.contains("-e 'OPENCODE_PASSWORD=a'\\''b c'"))
    }

    @Test
    fun overrides_areUsedVerbatim() {
        assertEquals("echo x", TermuxCommands.start(c.copy(startCommandOverride = "echo x")))
        assertEquals("echo y", TermuxCommands.stop(c.copy(stopCommandOverride = "echo y")))
        assertEquals("proot-distro kill ubuntu", TermuxCommands.stop(c))
    }

    @Test
    fun config_rejectsNonLoopbackHost() {
        assertThrows(IllegalArgumentException::class.java) { TermuxBridgeConfig(host = "0.0.0.0") }
        assertThrows(IllegalArgumentException::class.java) { TermuxBridgeConfig(host = "100.64.0.1") }
        assertThrows(IllegalArgumentException::class.java) { TermuxBridgeConfig(distro = "ub; rm -rf ~") }
    }

    @Test
    fun parseSetupMarkers_readsMarkers() {
        val m = TermuxCommands.parseSetupMarkers("TERMUX_OK\nPD_OK\nDISTRO_OK\n")
        assertTrue(m.proot); assertTrue(m.distro); assertFalse(m.openCode)
        val none = TermuxCommands.parseSetupMarkers("TERMUX_OK\n")
        assertFalse(none.proot)
    }

    @Test
    fun shellQuote_escapesSingleQuotes() {
        assertEquals("'it'\\''s'", ShellQuote.single("it's"))
    }

    @Test
    fun setupProbe_doesNotStartProot() {
        val s = TermuxCommands.setupProbe(c)
        assertFalse(s.contains("proot-distro login"))
        assertTrue(s.contains("installed-rootfs"))
        assertTrue(s.contains("containers/ubuntu/rootfs"))
        assertTrue(s.contains("installed-rootfs/ubuntu"))
        assertTrue(s.contains("proot-distro list"))
    }

    @Test
    fun parseSetupMarkers_readsDiagnosticValues() {
        val m = TermuxCommands.parseSetupMarkers(
            "TERMUX_OK\nRF=/p/installed-rootfs/ubuntu\nDISTROS=debian ubuntu \nPD_OK\nDISTRO_OK\nOC_OK\n" +
                "OC_PATH=/root/.opencode/bin/opencode\n",
        )
        assertEquals("/p/installed-rootfs/ubuntu", m.rootfs)
        assertEquals(listOf("debian", "ubuntu"), m.distros)
        assertEquals("/root/.opencode/bin/opencode", m.openCodePath)
        assertTrue(m.openCode)
    }

    @Test
    fun evaluateSetup_everyMissingStepHasVisibleDetail() {
        val pd = TermuxCommands.evaluateSetup(TermuxCommands.SetupMarkers(false, false, false), c)
        assertEquals(SetupState.PROOT_DISTRO_MISSING, pd.state)
        assertTrue(!pd.detail.isNullOrBlank())

        val distro = TermuxCommands.evaluateSetup(
            TermuxCommands.SetupMarkers(true, false, false, rootfs = "/r/ubuntu", distros = listOf("ubuntu-24.04")),
            c,
        )
        assertEquals(SetupState.DISTRO_MISSING, distro.state)
        assertTrue(distro.detail!!.contains("ubuntu-24.04"))

        val oc = TermuxCommands.evaluateSetup(TermuxCommands.SetupMarkers(true, true, false), c)
        assertEquals(SetupState.OPENCODE_MISSING, oc.state)
        assertTrue(oc.detail!!.contains("/root/.opencode/bin/opencode"))

        val ready = TermuxCommands.evaluateSetup(
            TermuxCommands.SetupMarkers(true, true, true, openCodePath = "/usr/bin/opencode"),
            c,
        )
        assertEquals(SetupState.READY, ready.state)
        assertEquals("/usr/bin/opencode", ready.detail)
    }

    /** Teşhis betiğini gerçek bash ile, sahte bir Termux PREFIX'i üzerinde çalıştırır. */
    private fun runProbe(prefix: File, fakeListOutput: String? = null): TermuxCommands.SetupMarkers {
        val proc = ProcessBuilder("bash", "-c", TermuxCommands.setupProbe(c))
            .redirectErrorStream(true)
            .apply {
                environment()["PREFIX"] = prefix.absolutePath
                environment().remove("TERMUX__PREFIX")
                if (fakeListOutput != null) {
                    // Sahte proot-distro: yalnızca `list` çıktısını basar.
                    val bin = File(prefix, "bin").apply { mkdirs() }
                    File(prefix, "list.txt").writeText(fakeListOutput)
                    File(bin, "proot-distro").apply {
                        writeText("#!/bin/sh\ncat '${File(prefix, "list.txt").absolutePath}'\n")
                        setExecutable(true)
                    }
                    environment()["PATH"] = bin.absolutePath + File.pathSeparator + environment()["PATH"]
                }
            }
            .start()
        assertTrue("probe zaman aşımı", proc.waitFor(20, TimeUnit.SECONDS))
        val out = proc.inputStream.bufferedReader().readText()
        assertEquals("probe çıkış kodu, çıktı: $out", 0, proc.exitValue())
        assertTrue(out, out.lines().contains("TERMUX_OK"))
        return TermuxCommands.parseSetupMarkers(out)
    }

    private fun bashAvailable() = runCatching {
        ProcessBuilder("bash", "-c", "true").start().waitFor(5, TimeUnit.SECONDS)
    }.getOrDefault(false)

    @Test
    fun setupProbe_runsInBash_findsOpenCodeInstalledByScript() {
        assumeTrue(bashAvailable())
        val prefix = Files.createTempDirectory("termux").toFile()
        try {
            val rf = File(prefix, "var/lib/proot-distro/installed-rootfs/ubuntu")
            File(rf, "usr").mkdirs()
            File(rf, "root/.opencode/bin").mkdirs()
            File(rf, "root/.opencode/bin/opencode").writeText("")
            File(prefix, "var/lib/proot-distro/installed-rootfs/debian").mkdirs()

            val m = runProbe(prefix)
            assertTrue(m.distro)
            assertTrue(m.openCode)
            assertEquals("/root/.opencode/bin/opencode", m.openCodePath)
            assertEquals(rf.absolutePath, m.rootfs)
            assertEquals(listOf("debian", "ubuntu"), m.distros.sorted())
        } finally {
            prefix.deleteRecursively()
        }
    }

    @Test
    fun setupProbe_runsInBash_findsOpenCodeOutsideKnownPaths() {
        assumeTrue(bashAvailable())
        val prefix = Files.createTempDirectory("termux").toFile()
        try {
            val rf = File(prefix, "var/lib/proot-distro/installed-rootfs/ubuntu")
            File(rf, "usr").mkdirs()
            File(rf, "root/.nvm/versions/node/v22.0.0/bin").mkdirs()
            File(rf, "root/.nvm/versions/node/v22.0.0/bin/opencode").writeText("")

            val m = runProbe(prefix)
            assertTrue(m.openCode)
            assertEquals("/root/.nvm/versions/node/v22.0.0/bin/opencode", m.openCodePath)
        } finally {
            prefix.deleteRecursively()
        }
    }

    @Test
    fun setupProbe_runsInBash_reportsMissingContainer() {
        assumeTrue(bashAvailable())
        val prefix = Files.createTempDirectory("termux").toFile()
        try {
            File(prefix, "var/lib/proot-distro/installed-rootfs/ubuntu-oldname/usr").mkdirs()

            val m = runProbe(prefix)
            assertFalse(m.distro)
            assertFalse(m.openCode)
            assertNull(m.openCodePath)
            assertEquals(listOf("ubuntu-oldname"), m.distros)
            val report = TermuxCommands.evaluateSetup(m.copy(proot = true), c)
            assertEquals(SetupState.DISTRO_MISSING, report.state)
            assertTrue(report.detail!!.contains("ubuntu-oldname"))
        } finally {
            prefix.deleteRecursively()
        }
    }

    /** Kullanıcının cihazındaki (yeni proot-distro) `proot-distro list` çıktısı. */
    private val newListOutput = "\nInstalled containers:\n\n  * ubuntu\n\nLog in with: proot-distro login <name>\n"

    @Test
    fun parseInstalledContainers_newFormat() {
        assertEquals(listOf("ubuntu"), TermuxCommands.parseInstalledContainers(newListOutput))
        assertEquals(
            listOf("ubuntu", "debian"),
            TermuxCommands.parseInstalledContainers(
                "Installed containers:\n  * \u001B[1mubuntu\u001B[0m\n  * debian (custom)\n\nLog in with: x\n",
            ),
        )
    }

    @Test
    fun parseInstalledContainers_oldFormat() {
        val old = """
            Supported distributions:

              * Debian
                Alias: debian
                Installed: no
                Comment: Stable release.

              * Ubuntu
                Alias: ubuntu
                Installed: yes
                Comment: Standard release.

            Install selected one with: proot-distro install <alias>
        """.trimIndent()
        assertEquals(listOf("ubuntu"), TermuxCommands.parseInstalledContainers(old))
    }

    @Test
    fun parseInstalledContainers_noneInstalled() {
        assertEquals(emptyList<String>(), TermuxCommands.parseInstalledContainers(""))
        assertEquals(
            emptyList<String>(),
            TermuxCommands.parseInstalledContainers("No containers installed.\nInstall one with: proot-distro install <name>\n"),
        )
    }

    @Test
    fun parseSetupMarkers_readsListBlockWithoutConfusingMarkers() {
        val m = TermuxCommands.parseSetupMarkers(
            "TERMUX_OK\nRF=\nDISTROS=\nPD_OK\nPDLIST_BEGIN\n$newListOutput\nPDLIST_END\n",
        )
        assertTrue(m.proot)
        assertFalse(m.distro)
        assertNull(m.rootfs)
        assertEquals(listOf("ubuntu"), m.listed)
    }

    @Test
    fun evaluateSetup_listedButRootfsUnknown_isNotBlocked() {
        val r = TermuxCommands.evaluateSetup(
            TermuxCommands.SetupMarkers(proot = true, distro = false, openCode = false, listed = listOf("ubuntu")),
            c,
        )
        assertEquals(SetupState.READY, r.state)
    }

    @Test
    fun setupProbe_runsInBash_newContainersLayout() {
        assumeTrue(bashAvailable())
        val prefix = Files.createTempDirectory("termux").toFile()
        try {
            // Yeni proot-distro düzeni: installed-rootfs YOK, containers/<ad>/rootfs var.
            val rf = File(prefix, "var/lib/proot-distro/containers/ubuntu/rootfs")
            File(rf, "usr").mkdirs()
            File(rf, "root/.opencode/bin").mkdirs()
            File(rf, "root/.opencode/bin/opencode").writeText("")

            val m = runProbe(prefix, fakeListOutput = newListOutput)
            assertTrue(m.proot)
            assertTrue(m.distro)
            assertEquals(rf.absolutePath, m.rootfs)
            assertEquals(listOf("ubuntu"), m.listed)
            assertEquals(listOf("ubuntu"), m.distros)
            assertEquals("/root/.opencode/bin/opencode", m.openCodePath)
            assertEquals(SetupState.READY, TermuxCommands.evaluateSetup(m, c).state)
        } finally {
            prefix.deleteRecursively()
        }
    }

    @Test
    fun setupProbe_runsInBash_listedOnly_userDeviceCase() {
        assumeTrue(bashAvailable())
        val prefix = Files.createTempDirectory("termux").toFile()
        try {
            // Kullanıcının cihazı: installed-rootfs yok, list ise ubuntu'yu kurulu gösteriyor.
            val m = runProbe(prefix, fakeListOutput = newListOutput)
            assertTrue(m.proot)
            assertFalse(m.distro)
            assertEquals(listOf("ubuntu"), m.listed)
            assertTrue(TermuxCommands.evaluateSetup(m, c).state != SetupState.DISTRO_MISSING)
        } finally {
            prefix.deleteRecursively()
        }
    }
}
