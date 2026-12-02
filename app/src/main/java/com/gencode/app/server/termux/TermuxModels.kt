package com.gencode.app.server.termux

/** Bir Termux komutunun sonucu. */
sealed interface CommandResult {
    /** Komut çalıştı ve bitti (çıkış kodu sıfır olmayabilir). */
    data class Finished(val exitCode: Int, val stdout: String, val stderr: String) : CommandResult {
        val isSuccess: Boolean get() = exitCode == 0
    }

    /** Komut Termux'a hiç ulaşamadı ya da Termux çalıştıramadı. */
    data class Failed(val reason: FailureReason, val detail: String? = null) : CommandResult
}

enum class FailureReason {
    TERMUX_NOT_INSTALLED,
    PERMISSION_NOT_GRANTED,
    EXTERNAL_APPS_DISABLED,
    TERMUX_SERVICE_UNAVAILABLE,
    TIMEOUT,
    TERMUX_ERROR,
    COMMAND_FAILED,
    START_TIMEOUT,
}

/** startOpenCode / stopOpenCode / restartOpenCode sonucu. */
data class OpenCodeActionResult(
    val ok: Boolean,
    val reason: FailureReason? = null,
    val detail: String? = null,
    val alreadyInState: Boolean = false,
) {
    companion object {
        fun ok(alreadyInState: Boolean = false) = OpenCodeActionResult(true, alreadyInState = alreadyInState)
        fun failure(reason: FailureReason, detail: String? = null) = OpenCodeActionResult(false, reason, detail)
    }
}

enum class SetupState {
    TERMUX_NOT_INSTALLED,
    PERMISSION_NOT_GRANTED,
    EXTERNAL_APPS_DISABLED,
    TERMUX_NOT_RESPONDING,
    PROOT_DISTRO_MISSING,
    DISTRO_MISSING,
    OPENCODE_MISSING,
    READY,
}

data class SetupReport(val state: SetupState, val detail: String? = null)
