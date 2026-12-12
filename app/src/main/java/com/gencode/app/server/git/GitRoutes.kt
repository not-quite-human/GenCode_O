package com.gencode.app.server.git

import com.gencode.app.core.api.ApiError
import com.gencode.app.core.api.ApiPaths
import com.gencode.app.core.api.GitCheckoutRequest
import com.gencode.app.core.api.GitCommitRequest
import com.gencode.app.core.api.GitDirRequest
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.receiveText
import com.gencode.app.core.api.GenCodeJson
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class GitDeps(val service: GitService)

/**
 * Git ekranının uçları (token korumalı):
 *   GET  /api/git/status?dir=        dal, ileri/geri sayısı, değişen dosyalar
 *   GET  /api/git/branches?dir=      yerel + uzak dallar
 *   GET  /api/git/diff?dir=&path=    tek dosyanın farkı (unified)
 *   POST /api/git/commit             {dir, message, paths?}
 *   POST /api/git/push | pull        {dir}
 *   POST /api/git/checkout           {dir, branch, create}
 * Değiştiren işlemler sırayla çalışır (aynı anda iki commit/push olmasın).
 */
internal fun Route.gitRoutes(deps: GitDeps) {
    val writeLock = Mutex()
    val git = deps.service

    get(ApiPaths.GIT_STATUS) { call.guardedGit { call.respond(git.status(call.dirParam())) } }
    get(ApiPaths.GIT_BRANCHES) { call.guardedGit { call.respond(git.branches(call.dirParam())) } }
    get(ApiPaths.GIT_DIFF) {
        call.guardedGit {
            val path = call.request.queryParameters["path"] ?: throw GitException("bad_request", "path parametresi gerekli.")
            call.respond(git.diff(call.dirParam(), path))
        }
    }
    post(ApiPaths.GIT_COMMIT) {
        call.guardedGit {
            val req = call.body(GitCommitRequest.serializer())
            call.respond(writeLock.withLock { git.commit(req.dir, req.message, req.paths) })
        }
    }
    post(ApiPaths.GIT_PUSH) {
        call.guardedGit {
            val req = call.body(GitDirRequest.serializer())
            call.respond(writeLock.withLock { git.push(req.dir) })
        }
    }
    post(ApiPaths.GIT_PULL) {
        call.guardedGit {
            val req = call.body(GitDirRequest.serializer())
            call.respond(writeLock.withLock { git.pull(req.dir) })
        }
    }
    post(ApiPaths.GIT_CHECKOUT) {
        call.guardedGit {
            val req = call.body(GitCheckoutRequest.serializer())
            call.respond(writeLock.withLock { git.checkout(req.dir, req.branch, req.create) })
        }
    }
}

private suspend fun <T> ApplicationCall.body(serializer: KSerializer<T>): T {
    val text = receiveText()
    return try {
        GenCodeJson.instance.decodeFromString(serializer, text)
    } catch (e: SerializationException) {
        throw GitException("bad_request", "Geçersiz JSON gövdesi.")
    } catch (e: IllegalArgumentException) {
        throw GitException("bad_request", "Geçersiz JSON gövdesi.")
    }
}

private fun ApplicationCall.dirParam(): String =
    request.queryParameters["dir"] ?: throw GitException("bad_request", "dir parametresi gerekli.")

private suspend fun ApplicationCall.guardedGit(block: suspend () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: GitException) {
        respond(HttpStatusCode.fromValue(e.httpStatus), ApiError(e.code, e.message, detail = e.detail))
    } catch (e: BadRequestException) {
        respond(HttpStatusCode.BadRequest, ApiError("bad_request", "İstek okunamadı: ${e.message ?: "geçersiz gövde"}"))
    }
}
