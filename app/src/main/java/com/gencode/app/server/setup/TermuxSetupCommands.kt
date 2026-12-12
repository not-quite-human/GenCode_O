package com.gencode.app.server.setup

/**
 * Kurulum ekranındaki kopyalanabilir komutlar (Termux içinde çalıştırılır).
 * proot-distro sözdizimi README'sinden: `proot-distro install ubuntu:24.04` → container adı "ubuntu".
 */
object TermuxSetupCommands {
    const val FDROID_URL = "https://f-droid.org/packages/com.termux/"

    /** Tailscale indirme sayfası; Android'de Play Store / APK yönlendirmesini kendisi yapar. */
    const val TAILSCALE_URL = "https://tailscale.com/download/android"

    const val ALLOW_EXTERNAL_APPS =
        "mkdir -p ~/.termux && touch ~/.termux/termux.properties && " +
            "(grep -q '^allow-external-apps *= *true' ~/.termux/termux.properties || " +
            "echo 'allow-external-apps=true' >> ~/.termux/termux.properties) && termux-reload-settings"

    const val INSTALL_PROOT_DISTRO = "pkg update -y && pkg install -y proot-distro"

    const val INSTALL_UBUNTU = "proot-distro install ubuntu:24.04"

    const val INSTALL_OPENCODE =
        "proot-distro login ubuntu -- bash -c 'apt update && apt install -y curl ca-certificates unzip && " +
            "curl -fsSL https://opencode.ai/v2/install | bash'"
}
