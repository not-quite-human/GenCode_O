package com.gencode.app.server.files

import com.gencode.app.server.api.ApiDeps
import com.gencode.app.server.api.OpenCodeSnapshot
import com.gencode.app.server.api.gencodeModule
import io.ktor.client.request.delete
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileRoutesTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var root: File
    private var granted = true

    @Before fun setUp() { root = File(tmp.root.canonicalFile, "root").also { it.mkdirs() } }

    private fun deps() = ApiDeps(
        token = "t", version = "test", deviceName = "d", startedAtMillis = 0,
        snapshot = { OpenCodeSnapshot(true, null) },
        files = FileDeps(FileService(PathGuard(roots = { listOf(root.path) })), storageAccessGranted = { granted }),
    )

    private fun api(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { gencodeModule(deps()) }
        block()
    }

    private suspend fun ApplicationTestBuilder.get(path: String, auth: Boolean = true) =
        client.get(path) { if (auth) header(HttpHeaders.Authorization, "Bearer t") }

    private suspend fun ApplicationTestBuilder.postJson(path: String, body: String) =
        client.post(path) {
            header(HttpHeaders.Authorization, "Bearer t")
            contentType(ContentType.Application.Json); setBody(body)
        }

    private fun q(p: String) = java.net.URLEncoder.encode(p, "UTF-8")
    private suspend fun HttpResponse.text() = bodyAsText()

    @Test fun requiresToken() = api {
        assertEquals(HttpStatusCode.Unauthorized, get("/api/files?path=${q(root.path)}", auth = false).status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/files/mkdir").status)
        assertEquals(HttpStatusCode.Unauthorized, client.delete("/api/files?path=${q(root.path)}").status)
    }

    @Test fun missingStoragePermission_is403_withTurkishHint() = api {
        granted = false
        val r = get("/api/files?path=${q(root.path)}")
        assertEquals(HttpStatusCode.Forbidden, r.status)
        val body = r.text()
        assertTrue(body, body.contains("storage_permission_missing"))
        assertTrue(body, body.contains("Tam depolama erişimi"))
    }

    @Test fun list_returnsEntries() = api {
        File(root, "a.txt").writeText("abc"); File(root, "d").mkdirs()
        val r = get("/api/files?path=${q(root.path)}")
        assertEquals(HttpStatusCode.OK, r.status)
        val body = r.text()
        assertTrue(body, body.contains("\"name\":\"a.txt\"") && body.contains("\"type\":\"dir\"") && body.contains("\"size\":3"))
    }

    @Test fun search_findsNestedFiles() = api {
        File(root, "a/b").mkdirs(); File(root, "a/b/Derin Rapor.txt").writeText("x")
        val r = get("/api/files/search?path=${q(root.path)}&q=${q("rapor")}")
        assertEquals(HttpStatusCode.OK, r.status)
        val body = r.text()
        assertTrue(body, body.contains("\"name\":\"Derin Rapor.txt\"") && body.contains("\"truncated\":false"))
        assertEquals(HttpStatusCode.BadRequest, get("/api/files/search?path=${q(root.path)}&q=").status)
    }

    @Test fun traversal_is403_inEveryEndpoint() = api {
        val evil = "${root.path}/../escape"
        File(root, "a.txt").writeText("x")
        assertEquals(HttpStatusCode.Forbidden, get("/api/files?path=${q(evil)}").status)
        assertEquals(HttpStatusCode.Forbidden, get("/api/files/download?path=${q("${root.path}/../../etc/passwd")}").status)
        assertEquals(HttpStatusCode.Forbidden, client.delete("/api/files?path=${q(evil)}") { header(HttpHeaders.Authorization, "Bearer t") }.status)
        assertEquals(HttpStatusCode.Forbidden, postJson("/api/files/mkdir", """{"path":"$evil"}""").status)
        assertEquals(HttpStatusCode.Forbidden, postJson("/api/files/move", """{"from":"${root.path}/a.txt","to":"$evil"}""").status)
        assertEquals(HttpStatusCode.Forbidden, postJson("/api/files/copy", """{"from":"$evil","to":"${root.path}/b.txt"}""").status)
        assertEquals(HttpStatusCode.Forbidden, postJson("/api/files/rename", """{"path":"$evil","newName":"x"}""").status)
        assertEquals(HttpStatusCode.Forbidden, client.post("/api/files/upload?dir=${q(evil)}") {
            header(HttpHeaders.Authorization, "Bearer t")
            setBody(MultiPartFormDataContent(formData {
                append("file", "x".toByteArray(), Headers.build {
                    append(HttpHeaders.ContentDisposition, "filename=\"a.txt\"")
                })
            }))
        }.status)
        assertFalse(File(root.parentFile, "escape").exists())
    }

    @Test fun errorBodyIsTurkishJson() = api {
        val r = get("/api/files?path=${q("${root.path}/../x")}")
        val body = r.text()
        assertTrue(body, body.contains("\"code\":\"forbidden\"") && body.contains("erişim izni yok"))
    }

    @Test fun download_streamsFile() = api {
        File(root, "büyük dosya.txt").writeText("merhaba dünya")
        val r = get("/api/files/download?path=${q("${root.path}/büyük dosya.txt")}")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("merhaba dünya", r.text())
        val cd = r.headers[HttpHeaders.ContentDisposition].orEmpty()
        assertTrue(cd, cd.startsWith("attachment;") && cd.contains("filename*=UTF-8''"))
    }

    @Test fun download_missing_is404_directory_is400() = api {
        File(root, "d").mkdirs()
        assertEquals(HttpStatusCode.NotFound, get("/api/files/download?path=${q("${root.path}/yok")}").status)
        assertEquals(HttpStatusCode.BadRequest, get("/api/files/download?path=${q("${root.path}/d")}").status)
    }

    @Test fun upload_multipart_savesFile() = api {
        val data = ByteArray(300_000) { (it % 251).toByte() }
        val r = client.post("/api/files/upload?dir=${q(root.path)}") {
            header(HttpHeaders.Authorization, "Bearer t")
            setBody(MultiPartFormDataContent(formData {
                append("file", data, Headers.build {
                    append(HttpHeaders.ContentType, "application/octet-stream")
                    append(HttpHeaders.ContentDisposition, "filename=\"yuk.bin\"")
                })
            }))
        }
        assertEquals(r.text(), HttpStatusCode.Created, r.status)
        assertTrue(data.contentEquals(File(root, "yuk.bin").readBytes()))
        assertEquals(emptyList<String>(), root.listFiles()!!.map { it.name }.filter { it.endsWith(".gencode-part") })
        // Aynı ad ikinci kez → 409
        val again = client.post("/api/files/upload?dir=${q(root.path)}") {
            header(HttpHeaders.Authorization, "Bearer t")
            setBody(MultiPartFormDataContent(formData {
                append("file", "z".toByteArray(), Headers.build { append(HttpHeaders.ContentDisposition, "filename=\"yuk.bin\"") })
            }))
        }
        assertEquals(HttpStatusCode.Conflict, again.status)
        assertTrue(data.contentEquals(File(root, "yuk.bin").readBytes())) // eskisi bozulmadı
    }

    @Test fun upload_notMultipart_is400() = api {
        val r = client.post("/api/files/upload?dir=${q(root.path)}") {
            header(HttpHeaders.Authorization, "Bearer t")
            contentType(ContentType.Text.Plain); setBody("düz metin")
        }
        assertEquals(HttpStatusCode.BadRequest, r.status)
    }

    @Test fun mkdir_move_copy_rename_flow() = api {
        File(root, "a.txt").writeText("A")
        assertEquals(HttpStatusCode.Created, postJson("/api/files/mkdir", """{"path":"${root.path}/klasor"}""").status)
        assertEquals(HttpStatusCode.OK, postJson("/api/files/move", """{"from":"${root.path}/a.txt","to":"${root.path}/klasor/a.txt"}""").status)
        assertEquals(HttpStatusCode.Created, postJson("/api/files/copy", """{"from":"${root.path}/klasor/a.txt","to":"${root.path}/kopya.txt"}""").status)
        assertEquals(HttpStatusCode.OK, postJson("/api/files/rename", """{"path":"${root.path}/kopya.txt","newName":"son.txt"}""").status)
        assertEquals("A", File(root, "son.txt").readText()); assertEquals("A", File(root, "klasor/a.txt").readText())
        assertEquals(HttpStatusCode.Conflict, postJson("/api/files/mkdir", """{"path":"${root.path}/klasor"}""").status)
    }

    @Test fun badJson_is400() = api {
        assertEquals(HttpStatusCode.BadRequest, postJson("/api/files/mkdir", "{bozuk").status)
        assertEquals(HttpStatusCode.BadRequest, postJson("/api/files/rename", """{"path":"${root.path}/x"}""").status)
        assertEquals(HttpStatusCode.BadRequest, client.post("/api/files/mkdir") { header(HttpHeaders.Authorization, "Bearer t") }.status)
    }

    @Test fun delete_goesToTrash_thenEmptyTrashDeletes() = api {
        val f = File(root, "sil.txt").apply { writeText("12345") }
        val del = client.delete("/api/files?path=${q(f.path)}") { header(HttpHeaders.Authorization, "Bearer t") }
        assertEquals(del.text(), HttpStatusCode.OK, del.status)
        assertFalse(f.exists())
        val trashed = File(root, ".gencode_trash").listFiles()!!
        assertEquals(1, trashed.size); assertEquals("12345", trashed[0].readText())

        val empty = client.post("/api/files/trash/empty") { header(HttpHeaders.Authorization, "Bearer t") }
        assertEquals(HttpStatusCode.OK, empty.status)
        val body = empty.text()
        assertTrue(body, body.contains("\"deletedItems\":1") && body.contains("\"freedBytes\":5"))
        assertEquals(0, File(root, ".gencode_trash").listFiles()!!.size)
    }

    @Test fun deleteSingleTrashItem_permanently_andRejectsLiveFiles() = api {
        val f = File(root, "tek.txt").apply { writeText("123") }
        val live = client.delete("/api/files/trash?path=${q(f.path)}") { header(HttpHeaders.Authorization, "Bearer t") }
        assertEquals(HttpStatusCode.BadRequest, live.status) // çöpte olmayan dosya silinmez
        assertTrue(f.exists())

        client.delete("/api/files?path=${q(f.path)}") { header(HttpHeaders.Authorization, "Bearer t") }
        val inTrash = File(root, ".gencode_trash").listFiles()!!.single()
        val r = client.delete("/api/files/trash?path=${q(inTrash.path)}") { header(HttpHeaders.Authorization, "Bearer t") }
        assertEquals(r.text(), HttpStatusCode.OK, r.status)
        assertFalse(inTrash.exists())
    }

    @Test fun deleteRoot_is403() = api {
        val r = client.delete("/api/files?path=${q(root.path)}") { header(HttpHeaders.Authorization, "Bearer t") }
        assertEquals(HttpStatusCode.Forbidden, r.status)
        assertTrue(root.exists())
    }
}
