package com.gencode.app.server.termux

/**
 * TermuxBridge ayarları. Varsayılanlar proje isterindeki komutla aynıdır:
 *   proot-distro login ubuntu -- opencode serve --hostname 127.0.0.1 --port 4096
 *
 * @property distro proot-distro container adı (`proot-distro install ubuntu:24.04` varsayılan olarak "ubuntu" adını verir).
 * @property host OpenCode'un bağlanacağı adres. GÜVENLİK: yalnızca loopback kabul edilir; dışarıya
 *   GenCode'un kendi Ktor sunucusu açılır, OpenCode asla doğrudan açılmaz.
 * @property port OpenCode portu.
 * @property password OpenCode'un `OPENCODE_PASSWORD` ortam değişkeni. Verilmezse OpenCode her açılışta
 *   rastgele parola üretir (güncel `opencode serve` davranışı) ve Ktor köprüsü ona bağlanamaz;
 *   Ktor adımına geçmeden önce sabit bir parola belirlenmelidir.
 * @property extraServeArgs `opencode serve`'e eklenecek ek bayraklar (ör. `--cors`).
 * @property startCommandOverride Doluysa başlatma betiği olarak aynen Termux'ta çalıştırılır.
 * @property stopCommandOverride Doluysa durdurma betiği olarak aynen Termux'ta çalıştırılır.
 * @property probePath Sağlık kontrolü yolu. Herhangi bir HTTP yanıtı (401 dahil) "çalışıyor" sayılır.
 */
data class TermuxBridgeConfig(
    val distro: String = "ubuntu",
    val host: String = "127.0.0.1",
    val port: Int = 4096,
    val password: String? = null,
    val extraServeArgs: List<String> = emptyList(),
    val startCommandOverride: String? = null,
    val stopCommandOverride: String? = null,
    val probePath: String = "/global/health",
    val probeTimeoutMs: Int = 1_500,
    val startupWaitMs: Long = 60_000,
    val stopWaitMs: Long = 15_000,
    val containerLogPath: String = "/root/.gencode/opencode.log",
) {
    init {
        require(host in LOOPBACK_HOSTS) {
            "OpenCode yalnızca loopback adresine bağlanabilir (127.0.0.1, localhost veya ::1), verilen: $host"
        }
        require(port in 1..65_535) { "Geçersiz port: $port" }
        require(distro.matches(DISTRO_NAME)) { "Geçersiz container adı: $distro" }
    }

    val baseUrl: String get() = "http://${if (host == "::1") "[::1]" else host}:$port"

    private companion object {
        val LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "::1")
        // proot-distro: harf/rakamla başlar; harf, rakam, _ . - içerebilir.
        val DISTRO_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]*$")
    }
}
