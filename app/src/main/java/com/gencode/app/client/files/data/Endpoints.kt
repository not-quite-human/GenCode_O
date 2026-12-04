package com.gencode.app.client.files.data

import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.client.connection.ConnectionManager
import com.gencode.app.client.connection.ConnectionState

/** Bağlıysa sunucunun adresi + token'ı; değilse null. Dosyalar katmanı her istekte güncel adresi buradan alır. */
fun ConnectionManager.currentEndpoint(): ChatEndpoint? =
    (state.value as? ConnectionState.Connected)?.let { ChatEndpoint(it.baseUrl, it.token) }
