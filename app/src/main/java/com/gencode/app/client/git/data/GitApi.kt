package com.gencode.app.client.git.data

import com.gencode.app.client.chat.data.ChatApi
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.core.api.ApiPaths
import com.gencode.app.core.api.GitActionResponse
import com.gencode.app.core.api.GitBranchesResponse
import com.gencode.app.core.api.GitCheckoutRequest
import com.gencode.app.core.api.GitCommitRequest
import com.gencode.app.core.api.GitDiffResponse
import com.gencode.app.core.api.GitDirRequest
import com.gencode.app.core.api.GitStatusResponse
import java.net.URLEncoder

/** Git ekranının uçları (`/api/git...`). Push/pull uzun sürebildiği için [ChatApi] uzun zaman aşımıyla verilir. */
class GitApi(private val api: ChatApi) {

    suspend fun status(ep: ChatEndpoint, dir: String): GitStatusResponse =
        api.get(ep, "${ApiPaths.GIT_STATUS}?dir=${enc(dir)}", GitStatusResponse.serializer())

    suspend fun branches(ep: ChatEndpoint, dir: String): GitBranchesResponse =
        api.get(ep, "${ApiPaths.GIT_BRANCHES}?dir=${enc(dir)}", GitBranchesResponse.serializer())

    suspend fun diff(ep: ChatEndpoint, dir: String, path: String): GitDiffResponse =
        api.get(ep, "${ApiPaths.GIT_DIFF}?dir=${enc(dir)}&path=${enc(path)}", GitDiffResponse.serializer())

    suspend fun commit(ep: ChatEndpoint, dir: String, message: String, paths: List<String>?): GitActionResponse =
        api.post(ep, ApiPaths.GIT_COMMIT, GitCommitRequest.serializer(), GitCommitRequest(dir, message, paths), GitActionResponse.serializer())

    suspend fun push(ep: ChatEndpoint, dir: String): GitActionResponse =
        api.post(ep, ApiPaths.GIT_PUSH, GitDirRequest.serializer(), GitDirRequest(dir), GitActionResponse.serializer())

    suspend fun pull(ep: ChatEndpoint, dir: String): GitActionResponse =
        api.post(ep, ApiPaths.GIT_PULL, GitDirRequest.serializer(), GitDirRequest(dir), GitActionResponse.serializer())

    suspend fun checkout(ep: ChatEndpoint, dir: String, branch: String, create: Boolean): GitActionResponse =
        api.post(
            ep, ApiPaths.GIT_CHECKOUT,
            GitCheckoutRequest.serializer(), GitCheckoutRequest(dir, branch, create),
            GitActionResponse.serializer(),
        )

    private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8.name())
}
