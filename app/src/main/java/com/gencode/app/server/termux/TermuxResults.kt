package com.gencode.app.server.termux

/** Termux RUN_COMMAND sonuç paketinin (Android'siz, test edilebilir) yorumlanması. */
object TermuxResults {
    /**
     * Termux başarıyı `Errno.ERRNO_SUCCESS = Activity.RESULT_OK = -1` ile bildirir (0 değil!).
     * Eski/uyumlu sürümler için 0 da başarı sayılır; gerçek hatalar pozitif kodlardır.
     */
    const val ERR_OK = -1

    fun isSuccess(err: Int): Boolean = err == ERR_OK || err == 0

    fun interpret(err: Int, errmsg: String, exitCode: Int, stdout: String, stderr: String): CommandResult {
        if (!isSuccess(err)) {
            val reason = if (errmsg.contains("allow-external-apps")) {
                FailureReason.EXTERNAL_APPS_DISABLED
            } else {
                FailureReason.TERMUX_ERROR
            }
            return CommandResult.Failed(reason, errmsg.ifBlank { "Termux hata kodu: $err" })
        }
        return CommandResult.Finished(exitCode = exitCode, stdout = stdout, stderr = stderr)
    }
}
