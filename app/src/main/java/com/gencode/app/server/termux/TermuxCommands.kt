package com.gencode.app.server.termux

/**
 * Termux'ta çalışacak kabuk betiklerini üretir. Saf (Android'siz) olduğu için birim test edilebilir.
 *
 * Sözdizimi proot-distro README'sinden: `proot-distro login [OPTIONS] CONTAINER [-- COMMAND ...]`,
 * `--detach` (oturumu daemon olarak arka plana atar, çıktıyı /dev/null'a yönlendirir),
 * `-e VAR=VALUE`, `proot-distro kill CONTAINER`.
 */
object TermuxCommands {

    /** OpenCode kurulum betiği `$HOME/.opencode/bin` altına kurar; login kabuğunda PATH'te olmayabilir. */
    private const val OPENCODE_PATH_EXPORT = "export PATH=\"\$HOME/.opencode/bin:\$PATH\""

    /** Proje isterindeki komut (bilgi/gösterim amaçlı; çalıştırılan hali [start]). */
    fun displayCommand(c: TermuxBridgeConfig): String =
        "proot-distro login ${c.distro} -- opencode serve --hostname ${c.host} --port ${c.port}"

    fun serveArgs(c: TermuxBridgeConfig): String = buildString {
        // host, TermuxBridgeConfig.init içinde loopback listesiyle doğrulandığı için tırnaksızdır.
        append("opencode serve --hostname ").append(c.host)
        append(" --port ").append(c.port)
        c.extraServeArgs.forEach { append(' ').append(ShellQuote.single(it)) }
    }

    /**
     * OpenCode'u arka planda başlatır. `--detach` sayesinde komut hemen döner ve süreç Termux
     * komutu bittikten sonra da yaşar; günlük container içindeki dosyaya yazılır.
     */
    fun start(c: TermuxBridgeConfig): String {
        c.startCommandOverride?.let { return it }
        val inner = buildString {
            append(OPENCODE_PATH_EXPORT).append("; ")
            append("mkdir -p \"\$(dirname ").append(ShellQuote.single(c.containerLogPath)).append(")\"; ")
            append("exec ").append(serveArgs(c))
            append(" >> ").append(ShellQuote.single(c.containerLogPath)).append(" 2>&1")
        }
        return buildString {
            append("proot-distro login ").append(c.distro).append(" --detach")
            c.password?.takeIf { it.isNotEmpty() }?.let {
                append(" -e ").append(ShellQuote.single("OPENCODE_PASSWORD=$it"))
            }
            append(" -- bash -c ").append(ShellQuote.single(inner))
        }
    }

    /** Container'ın tüm oturum ağacını sonlandırır (README: `proot-distro kill CONTAINER`). */
    fun stop(c: TermuxBridgeConfig): String =
        c.stopCommandOverride ?: "proot-distro kill ${c.distro}"

    fun tailLog(c: TermuxBridgeConfig, lines: Int = 20): String =
        "proot-distro login ${c.distro} -- tail -n $lines ${ShellQuote.single(c.containerLogPath)}"

    /** Termux'a ulaşılıp ulaşılamadığını ölçen en hafif komut (proot başlatmaz). */
    const val PING = "echo TERMUX_OK"

    /** OpenCode'un container içinde arandığı bilinen yollar (rootfs'e göre). */
    val OPENCODE_CANDIDATES = listOf(
        "root/.opencode/bin/opencode",
        "root/.local/bin/opencode",
        "root/.bun/bin/opencode",
        "root/.npm-global/bin/opencode",
        "usr/local/bin/opencode",
        "usr/bin/opencode",
    )

    /**
     * Kurulum teşhisi. proot'u HİÇ başlatmaz (bazı cihazlarda `proot-distro login` saniyelerce, hatta
     * sonsuza dek takılır ve teşhis zaman aşımına düşerdi); container'ın rootfs dizinine dosya sistemi
     * düzeyinde bakar. Yeni proot-distro rootfs'i `var/lib/proot-distro/containers/<ad>/rootfs` altında,
     * eskisi `var/lib/proot-distro/installed-rootfs/<ad>` altında tutar; ikisine de bakılır. Asıl kaynak
     * olarak `proot-distro list` çıktısı da yazdırılır (yalnızca dizinleri okur, proot başlatmaz).
     * Bilinen yollarda OpenCode yoksa (nvm, farklı kurulum betiği vb.) sınırlı derinlikte arar.
     * Çıktıdaki işaretçiler [parseSetupMarkers] ile okunur.
     */
    fun setupProbe(c: TermuxBridgeConfig): String = buildString {
        append("PDBASE=\"\${TERMUX__PREFIX:-\${PREFIX:-/data/data/com.termux/files/usr}}/var/lib/proot-distro\"; ")
        append("RF=; for d in \"\$PDBASE/containers/").append(c.distro).append("/rootfs\" ")
        append("\"\$PDBASE/installed-rootfs/").append(c.distro).append("\"; do ")
        append("if [ -d \"\$d/usr\" ]; then RF=\"\$d\"; break; fi; done; ")
        append("echo TERMUX_OK; ")
        append("echo \"RF=\$RF\"; ")
        append("echo \"DISTROS=\$(ls -1 \"\$PDBASE/containers\" \"\$PDBASE/installed-rootfs\" 2>/dev/null | ")
        append("grep -v -e ':\$' -e '^\$' | sort -u | tr '\\n' ' ')\"; ")
        append("if command -v proot-distro >/dev/null 2>&1; then echo PD_OK; ")
        append("T=; if command -v timeout >/dev/null 2>&1; then T=\"timeout 20\"; fi; ")
        append("echo $PDLIST_BEGIN; \$T proot-distro list 2>&1; echo; echo $PDLIST_END; fi; ")
        append("if [ -n \"\$RF\" ]; then echo DISTRO_OK; fi; ")
        append("OC=; if [ -n \"\$RF\" ]; then ")
        append("for f in ").append(OPENCODE_CANDIDATES.joinToString(" ")).append("; do ")
        append("if [ -e \"\$RF/\$f\" ]; then OC=\"/\$f\"; break; fi; done; ")
        append("if [ -z \"\$OC\" ]; then ")
        append("OC=\$(find \"\$RF/root\" \"\$RF/opt\" -maxdepth 7 -name opencode \\( -type f -o -type l \\) ")
        append("-path '*/bin/opencode' 2>/dev/null | head -n 1); ")
        append("[ -n \"\$OC\" ] && OC=\"\${OC#\"\$RF\"}\"; fi; fi; ")
        append("if [ -n \"\$OC\" ]; then echo OC_OK; echo \"OC_PATH=\$OC\"; fi; true")
    }

    private const val PDLIST_BEGIN = "PDLIST_BEGIN"
    private const val PDLIST_END = "PDLIST_END"
    private val ANSI = Regex("\u001B\\[[0-9;?]*[A-Za-z]")

    /**
     * `proot-distro list` çıktısından kurulu container adlarını okur. İki biçim desteklenir:
     *  - yeni: "Installed containers:" başlığı ve altında "  * ubuntu" satırları;
     *  - eski: her dağıtım için "Alias: ubuntu" ve ardından "Installed: yes".
     */
    fun parseInstalledContainers(listOutput: String): List<String> {
        val lines = listOutput.lineSequence().map { it.replace(ANSI, "").trim() }.toList()
        val result = linkedSetOf<String>()
        var inInstalled = false
        var alias: String? = null
        for (line in lines) {
            val lower = line.lowercase()
            when {
                lower.startsWith("installed containers") -> inInstalled = true
                lower.startsWith("alias:") -> alias = line.substringAfter(':').trim().ifEmpty { null }
                lower.startsWith("installed:") -> {
                    if (line.substringAfter(':').trim().lowercase() == "yes") alias?.let(result::add)
                    alias = null
                }
                inInstalled && line.startsWith("*") ->
                    line.removePrefix("*").trim().split(Regex("\\s+")).firstOrNull()
                        ?.takeIf { it.isNotEmpty() }?.let(result::add)
                inInstalled && line.isNotEmpty() && !line.startsWith("*") -> inInstalled = false
            }
        }
        return result.toList()
    }

    data class SetupMarkers(
        val proot: Boolean,
        val distro: Boolean,
        val openCode: Boolean,
        val rootfs: String? = null,
        val distros: List<String> = emptyList(),
        val openCodePath: String? = null,
        /** `proot-distro list`'in bildirdiği kurulu container'lar. */
        val listed: List<String> = emptyList(),
    )

    fun parseSetupMarkers(stdout: String): SetupMarkers {
        val all = stdout.lines()
        val begin = all.indexOfFirst { it.trim() == PDLIST_BEGIN }
        val end = all.indexOfFirst { it.trim() == PDLIST_END }
        val listBlock = if (begin >= 0 && end > begin) all.subList(begin + 1, end).joinToString("\n") else ""
        // Liste bloğu dışındaki satırlar işaretçilerdir (liste içeriği işaretçi sanılmasın).
        val lines = all.filterIndexed { i, _ -> begin < 0 || end <= begin || i < begin || i > end }.map { it.trim() }
        fun value(key: String) = lines.firstOrNull { it.startsWith("$key=") }?.substringAfter('=')?.trim()
        return SetupMarkers(
            proot = "PD_OK" in lines,
            distro = "DISTRO_OK" in lines,
            openCode = "OC_OK" in lines,
            rootfs = value("RF")?.ifEmpty { null },
            distros = value("DISTROS").orEmpty().split(' ').filter { it.isNotBlank() },
            openCodePath = value("OC_PATH")?.ifEmpty { null },
            listed = parseInstalledContainers(listBlock),
        )
    }

    /** Teşhis işaretçilerinden kurulum durumunu ve kullanıcıya gösterilecek ayrıntıyı üretir. */
    fun evaluateSetup(m: SetupMarkers, c: TermuxBridgeConfig): SetupReport = when {
        !m.proot -> SetupReport(SetupState.PROOT_DISTRO_MISSING, "proot-distro komutu Termux'ta bulunamadı.")
        !m.distro && c.distro !in m.listed -> SetupReport(
            SetupState.DISTRO_MISSING,
            buildString {
                append("'").append(c.distro).append("' container'ı bulunamadı. Kurulu container'lar: ")
                append((m.listed + m.distros).distinct().ifEmpty { listOf("yok") }.joinToString(", "))
            },
        )
        // proot-distro container'ı kurulu diyor ama rootfs bilinen yerlerde değil: OpenCode'u dosya
        // sisteminden denetleyemeyiz. Kullanıcıyı engelleme; başlatma denemesi gerçek hatayı gösterir.
        !m.distro -> SetupReport(
            SetupState.READY,
            "'${c.distro}' kurulu (proot-distro list), rootfs dizini bulunamadı; OpenCode başlatılırken denetlenecek.",
        )
        !m.openCode -> SetupReport(
            SetupState.OPENCODE_MISSING,
            "'${c.distro}' içinde opencode bulunamadı (${m.rootfs ?: "?"}). Aranan yollar: " +
                OPENCODE_CANDIDATES.joinToString(", ") { "/$it" },
        )
        else -> SetupReport(SetupState.READY, m.openCodePath)
    }
}
