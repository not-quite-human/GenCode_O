package com.gencode.app.server.git

import com.gencode.app.server.termux.CommandResult
import com.gencode.app.server.termux.FailureReason
import com.gencode.app.server.termux.ShellQuote
import com.gencode.app.server.termux.TermuxBridge

/**
 * Git'i OpenCode'un çalıştığı proot Ubuntu içinde çalıştırır (aynı dosya sistemi, aynı kimlik ve anahtarlar).
 * Etkileşimli parola sorusu kapatılır: kimlik bilgisi yoksa git beklemek yerine hemen hata verir.
 */
class TermuxGitRunner(private val bridge: TermuxBridge) : GitRunner {

    override suspend fun git(dir: String, args: List<String>, timeoutMs: Long): GitExec {
        val cmd = command(bridge.config.distro, dir, args)
        return when (val r = bridge.runCustomCommand(cmd, timeoutMs)) {
            is CommandResult.Finished -> GitExec(r.exitCode, r.stdout, r.stderr)
            is CommandResult.Failed -> throw GitException(
                code = "termux_unavailable",
                message = when (r.reason) {
                    FailureReason.TIMEOUT -> "Git komutu zaman aşımına uğradı."
                    else -> "Sunucuda Termux'a ulaşılamadı (${r.reason.name})."
                },
                httpStatus = 503,
                detail = r.detail,
            )
        }
    }

    companion object {
        /** Saf: birim testinde doğrulanır. */
        internal fun command(distro: String, dir: String, args: List<String>): String {
            val inner = buildString {
                append("export GIT_TERMINAL_PROMPT=0 GIT_SSH_COMMAND='ssh -o BatchMode=yes' LC_ALL=C; ")
                append("exec git -c core.quotepath=false -c color.ui=false -C ").append(ShellQuote.single(dir))
                args.forEach { append(' ').append(ShellQuote.single(it)) }
            }
            return "proot-distro login $distro -- bash -c " + ShellQuote.single(inner)
        }
    }
}
