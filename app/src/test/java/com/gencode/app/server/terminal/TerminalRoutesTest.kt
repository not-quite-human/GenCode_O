package com.gencode.app.server.terminal

import com.gencode.app.core.api.CreateTerminalRequest
import com.gencode.app.core.api.TerminalInfo
import com.gencode.app.server.api.ApiDeps
import com.gencode.app.server.api.OpenCodeSnapshot
import com.gencode.app.server.api.gencodeModule
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeBackend : TerminalBackend {
    val created = mutableListOf<CreateTerminalRequest>()
    val resized = mutableListOf<Triple<String, Int, Int>>()
    var closed = false

    override suspend fun list() = listOf(TerminalInfo("pty_1", "bash", "/root"))
    override suspend fun create(request: CreateTerminalRequest) = TerminalInfo("pty_2", "bash", request.cwd ?: "/root").also { created += request }
    override suspend fun resize(id: String, rows: Int, cols: Int) { resized += Triple(id, rows, cols) }
    override suspend fun remove(id: String) = Unit
    override suspend fun connect(id: String, listener: TerminalListener): TerminalStream {
        if (id != "pty_1") throw TerminalException("not_found", "Terminal bulunamadı", 404)
        listener.onOutput("hoş geldin\r\n")
        return object : TerminalStream {
            override fun send(text: String): Boolean {
                listener.onOutput("echo:$text")
                if (text == "exit\r") listener.onClosed("exit")
                return true
            }
            override fun close() { closed = true }
        }
    }
}

class TerminalRoutesTest {
    private fun deps(b: TerminalBackend) = ApiDeps(
        token = "tok",
        version = "test",
        deviceName = "Test",
        startedAtMillis = 0,
        snapshot = { OpenCodeSnapshot(running = true, activeModel = null) },
        terminal = TerminalDeps(b),
    )

    @Test fun restRequiresTokenAndWorks() = testApplication {
        val fake = FakeBackend()
        application { gencodeModule(deps(fake)) }
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/terminals").status)
        val list = client.get("/api/terminals") { header(HttpHeaders.Authorization, "Bearer tok") }
        assertTrue(list.bodyAsText().contains("pty_1"))
        val created = client.post("/api/terminals") {
            header(HttpHeaders.Authorization, "Bearer tok")
            contentType(ContentType.Application.Json)
            setBody("""{"cwd":"/root/proje","rows":30,"cols":90}""")
        }
        assertTrue(created.bodyAsText().contains("pty_2"))
        assertEquals(90, fake.created.single().cols)
        val bad = client.post("/api/terminals") {
            header(HttpHeaders.Authorization, "Bearer tok")
            contentType(ContentType.Application.Json)
            setBody("""{"cwd":"goreli"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, bad.status)
        val size = client.put("/api/terminals/pty_1/size") {
            header(HttpHeaders.Authorization, "Bearer tok")
            contentType(ContentType.Application.Json)
            setBody("""{"rows":40,"cols":100}""")
        }
        assertEquals(HttpStatusCode.NoContent, size.status)
        assertEquals(Triple("pty_1", 40, 100), fake.resized.single())
    }

    @Test fun websocketBridgesInputAndOutput() = testApplication {
        val fake = FakeBackend()
        application { gencodeModule(deps(fake)) }
        val ws = createClient { install(io.ktor.client.plugins.websocket.WebSockets) }
        ws.webSocket("/api/terminals/pty_1/connect", request = { header(HttpHeaders.Authorization, "Bearer tok") }) {
            assertEquals("hoş geldin\r\n", (incoming.receive() as Frame.Text).readText())
            send(Frame.Text("ls\r"))
            assertEquals("echo:ls\r", (incoming.receive() as Frame.Text).readText())
            send(Frame.Text("exit\r"))
            assertEquals("echo:exit\r", (incoming.receive() as Frame.Text).readText())
            // Kabuk çıkınca sunucu bağlantıyı kapatır.
            val end = incoming.receiveCatching()
            assertTrue(end.isClosed || end.getOrNull() is Frame.Close)
        }
    }

    @Test fun websocketWithoutTokenIsRejected() = testApplication {
        application { gencodeModule(deps(FakeBackend())) }
        val ws = createClient { install(io.ktor.client.plugins.websocket.WebSockets) }
        var opened = false
        try {
            ws.webSocket("/api/terminals/pty_1/connect") { opened = true }
        } catch (_: Exception) {
            // El sıkışma 401 ile reddedildi.
        }
        assertTrue("token olmadan WebSocket açılmamalı", !opened)
    }

    @Test fun idValidation() {
        assertEquals("pty_abc-1", OpenCodeTerminalBackend.checkId("pty_abc-1"))
        try {
            OpenCodeTerminalBackend.checkId("../etc")
            throw AssertionError("beklenmiyordu")
        } catch (e: TerminalException) {
            assertEquals("bad_request", e.code)
        }
    }
}
