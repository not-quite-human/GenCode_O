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

    /** Kurulum teşhisi. Çıktıdaki işaretçiler [parseSetupMarkers] ile okunur. */
    fun setupProbe(c: TermuxBridgeConfig): String = buildString {
        append("echo TERMUX_OK; ")
        append("if command -v proot-distro >/dev/null 2>&1; then echo PD_OK; ")
        append("if proot-distro login ").append(c.distro).append(" -- true >/dev/null 2>&1; then echo DISTRO_OK; ")
        val check = "$OPENCODE_PATH_EXPORT; command -v opencode"
        append("if proot-distro login ").append(c.distro).append(" -- bash -c ")
            .append(ShellQuote.single(check)).append(" >/dev/null 2>&1; then echo OC_OK; fi; ")
        append("fi; fi")
    }

    data class SetupMarkers(val proot: Boolean, val distro: Boolean, val openCode: Boolean)

    fun parseSetupMarkers(stdout: String): SetupMarkers {
        val lines = stdout.lineSequence().map { it.trim() }.toSet()
        return SetupMarkers("PD_OK" in lines, "DISTRO_OK" in lines, "OC_OK" in lines)
    }
}
