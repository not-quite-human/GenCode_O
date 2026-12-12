package com.gencode.app.core.api

import kotlinx.serialization.Serializable

/** Dosya API'sinin istek/yanıt modelleri. Kumanda da aynı sınıfları kullanır. */

@Serializable
data class FileEntry(
    val name: String,
    /** Mutlak (canonical) yol. Kumanda bunu bir sonraki isteklerde aynen geri gönderir. */
    val path: String,
    /** "file" veya "dir". */
    val type: String,
    /** Bayt cinsinden boyut; klasörlerde 0. */
    val size: Long,
    /** Son değiştirilme zamanı (epoch milisaniye). */
    val modifiedAt: Long,
)

@Serializable
data class FileListResponse(
    /** Listelenen klasör; kök listesi istendiyse boş metin. */
    val path: String,
    /** Üst klasör; izin verilen bir kökün içindeyse null. */
    val parent: String?,
    val entries: List<FileEntry>,
)

/** `GET /api/files/search?path=&q=`: [path] altındaki TÜM alt klasörlerde adı [query] içeren öğeler. */
@Serializable
data class FileSearchResponse(
    /** Aramanın başladığı klasör; tüm köklerde arandıysa boş metin. */
    val path: String,
    val query: String,
    val entries: List<FileEntry>,
    /** true: sonuç ya da taranan öğe sınırına ulaşıldı, liste eksik olabilir. */
    val truncated: Boolean = false,
)

@Serializable
data class MoveCopyRequest(val from: String, val to: String, val overwrite: Boolean = false)

@Serializable
data class RenameRequest(val path: String, val newName: String)

@Serializable
data class MkdirRequest(val path: String)

@Serializable
data class FileOpResponse(val path: String)

@Serializable
data class TrashResponse(val originalPath: String, val trashPath: String)

@Serializable
data class EmptyTrashResponse(val deletedItems: Int, val freedBytes: Long)

@Serializable
data class UploadedFile(val name: String, val path: String, val size: Long)

@Serializable
data class UploadResponse(val files: List<UploadedFile>)
