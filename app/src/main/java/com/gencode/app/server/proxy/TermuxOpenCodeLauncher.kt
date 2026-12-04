package com.gencode.app.server.proxy

import com.gencode.app.server.termux.OpenCodeActionResult
import com.gencode.app.server.termux.TermuxBridge

/** [OpenCodeLauncher]'ı Termux köprüsüne bağlar. Başlatma kilidi köprüde olduğundan servisin kendi başlatmasıyla çakışmaz. */
class TermuxOpenCodeLauncher(private val bridge: TermuxBridge) : OpenCodeLauncher {
    override suspend fun start(): LaunchResult = bridge.startOpenCode().toLaunchResult()
    override suspend fun restart(): LaunchResult = bridge.restartOpenCode().toLaunchResult()

    private fun OpenCodeActionResult.toLaunchResult() =
        LaunchResult(ok, listOfNotNull(reason?.name, detail?.takeIf { it.isNotBlank() }).joinToString(": ").ifEmpty { null })
}
