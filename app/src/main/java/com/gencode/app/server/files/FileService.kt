package com.gencode.app.server.files

import com.gencode.app.core.api.EmptyTrashResponse
import com.gencode.app.core.api.FileEntry
import com.gencode.app.core.api.FileListResponse
import com.gencode.app.core.api.FileSearchResponse
import com.gencode.app.core.api.TrashResponse
import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Yükleme sırasında önce geçici dosyaya yazılır; bitince [FileService.commitUpload] ile asıl adına taşınır. */
class UploadTarget internal constructor(val temp: File, val target: File, internal val overwrite: Boolean)

/**
 * Dosya işlemlerinin mantığı. Ktor'dan ve Android'den bağımsızdır (düz JVM'de test edilir).
 * Tüm metotlar bloklayıcıdır; çağıran Dispatchers.IO kullanmalıdır.
 *
 * MaterialFiles (GPL-3.0) yalnızca "hangi işlemler gerekir" referansıydı; kod kopyalanmadı.
 *
 * Sembolik bağlantılar: yol canonical'e çevrildiği için bağlantı hedefi üzerinde işlem yapılır;
 * hedef kök dışındaysa [PathGuard] 403 döner. Dizin kopyalanırken sembolik bağlantılar atlanır.
 */
class FileService(
    private val guard: PathGuard,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    // ---- Listeleme ----------------------------------------------------------------------------

    /** [rawPath] boşsa izin verilen kökleri listeler. */
    fun list(rawPath: String?): FileListResponse {
        if (rawPath.isNullOrBlank()) {
            val roots = guard.canonicalRoots().map { it.toEntry() }
            return FileListResponse(path = "", parent = null, entries = roots)
        }
        val dir = guard.resolve(rawPath)
        if (!dir.exists()) throw FileApiException.notFound("Klasör bulunamadı: ${dir.path}")
        if (!dir.isDirectory) throw FileApiException.badRequest("Bu bir klasör değil: ${dir.path}. İndirmek için /api/files/download kullan.")
        val children = dir.listFiles()
            ?: throw FileApiException.forbidden("Klasör okunamadı (izin yok): ${dir.path}")
        val entries = children
            .map { it.toEntry() }
            .sortedWith(compareBy<FileEntry>({ it.type != "dir" }, { it.name.lowercase(Locale.ROOT) }))
        val parent = if (guard.isRoot(dir)) null else dir.parentFile?.path
        return FileListResponse(path = dir.path, parent = parent, entries = entries)
    }

    // ---- Arama --------------------------------------------------------------------------------

    /**
     * [rawPath] altındaki tüm alt klasörlerde (yinelemeli) adı [rawQuery] içeren dosya ve klasörleri bulur;
     * büyük/küçük harf duyarsızdır. [rawPath] boşsa tüm izinli köklerde arar.
     *
     * Sembolik bağlantılar izlenmez (döngü ve kök dışına çıkma olmaz), çöp klasörü ve yarım yüklemeler atlanır,
     * okunamayan klasörler sessizce geçilir. [maxResults] sonuç ya da [maxVisited] taranan öğeye ulaşınca durur.
     */
    fun search(
        rawPath: String?,
        rawQuery: String?,
        maxResults: Int = MAX_SEARCH_RESULTS,
        maxVisited: Int = MAX_SEARCH_VISITED,
    ): FileSearchResponse {
        val query = rawQuery?.trim().orEmpty()
        if (query.isEmpty()) throw FileApiException.badRequest("Arama metni (q) boş olamaz.")
        if (query.length > 255) throw FileApiException.badRequest("Arama metni çok uzun.")
        val starts: List<File> = if (rawPath.isNullOrBlank()) {
            guard.canonicalRoots()
        } else {
            val dir = guard.resolve(rawPath)
            if (!dir.exists()) throw FileApiException.notFound("Klasör bulunamadı: ${dir.path}")
            if (!dir.isDirectory) throw FileApiException.badRequest("Bu bir klasör değil: ${dir.path}")
            listOf(dir)
        }
        val found = ArrayList<FileEntry>()
        var visited = 0
        var truncated = false
        for (start in starts) {
            if (truncated) break
            val startPath = start.toPath()
            Files.walkFileTree(startPath, emptySet<FileVisitOption>(), Int.MAX_VALUE, object : SimpleFileVisitor<Path>() {
                private fun check(path: Path): FileVisitResult {
                    if (++visited > maxVisited || found.size >= maxResults) {
                        truncated = true
                        return FileVisitResult.TERMINATE
                    }
                    val name = path.fileName?.toString().orEmpty()
                    if (name.contains(query, ignoreCase = true)) found += path.toFile().toEntry()
                    return FileVisitResult.CONTINUE
                }

                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir == startPath) return FileVisitResult.CONTINUE
                    val f = dir.toFile()
                    if (isTrashDir(f) || f.name == guard.trashDirName) return FileVisitResult.SKIP_SUBTREE
                    return check(dir)
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (file.fileName?.toString()?.endsWith(PART_SUFFIX) == true) return FileVisitResult.CONTINUE
                    return check(file)
                }

                // İzin verilmeyen klasör/dosya: atla, aramayı bozma.
                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult = FileVisitResult.CONTINUE
            })
        }
        val sorted = found.distinctBy { it.path }.sortedWith(compareBy<FileEntry>({ it.type != "dir" }, { it.name.lowercase(Locale.ROOT) }, { it.path }))
        return FileSearchResponse(
            path = if (rawPath.isNullOrBlank()) "" else starts.single().path,
            query = query,
            entries = sorted,
            truncated = truncated,
        )
    }

    private fun File.toEntry() = FileEntry(
        name = name.ifEmpty { path },
        path = path,
        type = if (isDirectory) "dir" else "file",
        size = if (isDirectory) 0 else length(),
        modifiedAt = lastModified(),
    )

    // ---- İndirme ------------------------------------------------------------------------------

    fun fileForDownload(rawPath: String?): File {
        val file = guard.resolve(rawPath)
        if (!file.exists()) throw FileApiException.notFound("Dosya bulunamadı: ${file.path}")
        if (file.isDirectory) throw FileApiException.badRequest("Klasör indirilemez: ${file.path}. İçindeki dosyaları tek tek indir.")
        if (!file.canRead()) throw FileApiException.forbidden("Dosya okunamadı (izin yok): ${file.path}")
        return file
    }

    // ---- Yükleme ------------------------------------------------------------------------------

    fun beginUpload(rawDir: String?, rawFileName: String?, overwrite: Boolean): UploadTarget {
        val dir = guard.resolve(rawDir)
        if (!dir.exists()) throw FileApiException.notFound("Hedef klasör bulunamadı: ${dir.path}")
        if (!dir.isDirectory) throw FileApiException.badRequest("Hedef bir klasör olmalı: ${dir.path}")
        if (guard.isInTrash(dir)) throw FileApiException.badRequest("Çöp klasörüne dosya yüklenemez.")
        // Tarayıcılar/istemciler bazen "C:\yol\dosya.txt" ya da "a/b.txt" gönderir: yalnızca son bileşen alınır.
        val base = rawFileName.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        val name = guard.validateName(base)
        val target = guard.resolve(File(dir, name).path)
        if (target.parentFile != dir) throw FileApiException.forbidden("Bu dosya adıyla klasör dışına yazılamaz.")
        if (target.isDirectory) throw FileApiException.conflict("Aynı adda bir klasör var: ${target.path}")
        if (target.exists() && !overwrite) {
            throw FileApiException.conflict("Bu adda bir dosya zaten var: ${target.name}. Üzerine yazmak için overwrite=true ekle.")
        }
        val temp = File(dir, ".${target.name}.${clock()}.gencode-part")
        return UploadTarget(temp, target, overwrite)
    }

    fun commitUpload(t: UploadTarget): Long {
        io {
            if (t.overwrite) {
                Files.move(t.temp.toPath(), t.target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } else {
                Files.move(t.temp.toPath(), t.target.toPath()) // varsa FileAlreadyExistsException → 409 (yarış durumu)
            }
        }
        return t.target.length()
    }

    /** Yarım kalan yüklemenin geçici dosyasını siler. */
    fun abortUpload(t: UploadTarget) {
        runCatching { t.temp.delete() }
    }

    // ---- Taşı / kopyala / yeniden adlandır / klasör -------------------------------------------

    fun move(rawFrom: String?, rawTo: String?, overwrite: Boolean): File {
        val (from, to) = prepareTransfer(rawFrom, rawTo, overwrite, "taşınamaz")
        io { moveInternal(from, to, overwrite) }
        return to
    }

    fun copy(rawFrom: String?, rawTo: String?, overwrite: Boolean): File {
        val (from, to) = prepareTransfer(rawFrom, rawTo, overwrite, "kopyalanamaz")
        io {
            if (from.isDirectory) copyTree(from.toPath(), to.toPath())
            else Files.copy(from.toPath(), to.toPath(), *copyOpts(overwrite))
        }
        return to
    }

    fun rename(rawPath: String?, rawNewName: String?): File {
        val from = guard.resolve(rawPath)
        val newName = guard.validateName(rawNewName)
        if (!from.exists()) throw FileApiException.notFound("Bulunamadı: ${from.path}")
        if (guard.isRoot(from) || isTrashDir(from)) {
            throw FileApiException.forbidden("Kök klasör ya da çöp klasörü yeniden adlandırılamaz.")
        }
        val to = guard.resolve(File(from.parentFile, newName).path)
        if (to == from) throw FileApiException.badRequest("Yeni ad eskisiyle aynı.")
        if (to.exists()) throw FileApiException.conflict("Bu adda bir öğe zaten var: $newName")
        io { Files.move(from.toPath(), to.toPath()) }
        return to
    }

    fun mkdir(rawPath: String?): File {
        val dir = guard.resolve(rawPath)
        guard.validateName(dir.name)
        if (dir.exists()) {
            throw if (dir.isDirectory) FileApiException.conflict("Klasör zaten var: ${dir.path}")
            else FileApiException.conflict("Aynı adda bir dosya var: ${dir.path}")
        }
        val parent = dir.parentFile
        if (parent == null || !parent.isDirectory) throw FileApiException.notFound("Üst klasör bulunamadı: ${parent?.path}")
        io { Files.createDirectory(dir.toPath()) }
        return dir
    }

    // ---- Çöp ----------------------------------------------------------------------------------

    /** Silme isteği: doğrudan silmez, kökün `.gencode_trash` klasörüne taşır. */
    fun trash(rawPath: String?): TrashResponse {
        val file = guard.resolve(rawPath)
        if (!file.exists()) throw FileApiException.notFound("Bulunamadı: ${file.path}")
        if (guard.isRoot(file)) throw FileApiException.forbidden("Kök klasör silinemez.")
        if (guard.isInTrash(file)) {
            throw FileApiException.badRequest("Bu öğe zaten çöpte. Kalıcı silmek için çöpü boşalt (POST /api/files/trash/empty).")
        }
        val root = guard.rootOf(file) ?: throw FileApiException.forbidden("Bu yola erişim izni yok.")
        val trashDir = guard.trashDirOf(root)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(clock()))
        io { Files.createDirectories(trashDir.toPath()) }
        var dest = File(trashDir, "${stamp}_${file.name}")
        var n = 1
        while (dest.exists()) dest = File(trashDir, "${stamp}_${n++}_${file.name}")
        io { moveInternal(file, dest, overwrite = false) }
        return TrashResponse(originalPath = file.path, trashPath = dest.path)
    }

    /** Tüm izinli köklerdeki çöpü kalıcı olarak siler. Sembolik bağlantıların hedefine dokunmaz. */
    fun emptyTrash(): EmptyTrashResponse {
        var items = 0
        var bytes = 0L
        for (root in guard.canonicalRoots()) {
            val trashDir = guard.trashDirOf(root)
            if (!trashDir.isDirectory) continue
            val children = trashDir.listFiles() ?: continue
            for (child in children) {
                items++
                bytes += io { deleteTreeCounting(child.toPath()) }
            }
        }
        return EmptyTrashResponse(deletedItems = items, freedBytes = bytes)
    }

    /**
     * Çöpteki TEK bir öğeyi kalıcı siler (Dosyalar ekranındaki çöp görünümü için).
     * Yalnızca bir kökün `.gencode_trash` klasörünün İÇİNDEKİ öğeler silinebilir; çöp klasörünün kendisi ve
     * çöp dışındaki her yol 400 döner. Yol canonical'e çevrildiği için çöpteki bir sembolik bağlantı
     * hedefini değil kendisini göstermez: hedef çöp dışında kalırsa reddedilir.
     */
    fun deleteFromTrash(rawPath: String?): EmptyTrashResponse {
        val file = guard.resolve(rawPath)
        if (!file.exists()) throw FileApiException.notFound("Bulunamadı: ${file.path}")
        if (!guard.isInTrash(file) || isTrashDir(file)) {
            throw FileApiException.badRequest("Yalnızca çöpteki öğeler kalıcı silinebilir: ${file.path}")
        }
        val bytes = io { deleteTreeCounting(file.toPath()) }
        return EmptyTrashResponse(deletedItems = 1, freedBytes = bytes)
    }

    /** [root] ağacını siler; silinen normal dosyaların toplam baytını döndürür. Sembolik bağlantıları izlemez. */
    private fun deleteTreeCounting(root: Path): Long {
        var bytes = 0L
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                bytes += if (attrs.isRegularFile) attrs.size() else 0
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
        return bytes
    }

    // ---- İç yardımcılar -----------------------------------------------------------------------

    private fun prepareTransfer(rawFrom: String?, rawTo: String?, overwrite: Boolean, verb: String): Pair<File, File> {
        val from = guard.resolve(rawFrom)
        val to = guard.resolve(rawTo)
        if (!from.exists()) throw FileApiException.notFound("Kaynak bulunamadı: ${from.path}")
        if (guard.isRoot(from) || isTrashDir(from)) throw FileApiException.forbidden("Kök klasör ve çöp klasörü $verb.")
        if (from == to) throw FileApiException.badRequest("Kaynak ve hedef aynı.")
        if (from.isDirectory && to.toPath().startsWith(from.toPath())) {
            throw FileApiException.badRequest("Klasör kendi içine $verb.")
        }
        val parent = to.parentFile
        if (parent == null || !parent.isDirectory) throw FileApiException.notFound("Hedef klasör bulunamadı: ${parent?.path}")
        if (to.exists()) {
            if (to.isDirectory || from.isDirectory) {
                throw FileApiException.conflict("Hedefte aynı adda bir öğe var (klasörlerin üzerine yazılmaz): ${to.path}")
            }
            if (!overwrite) throw FileApiException.conflict("Hedefte aynı adda bir dosya var: ${to.name}. Üzerine yazmak için overwrite=true ekle.")
        }
        return from to to
    }

    private fun copyOpts(overwrite: Boolean): Array<StandardCopyOption> =
        if (overwrite) arrayOf(StandardCopyOption.REPLACE_EXISTING) else arrayOf()

    private fun isTrashDir(f: File): Boolean =
        f.name == guard.trashDirName && f.parentFile?.let { guard.isRoot(it) } == true

    private fun moveInternal(from: File, to: File, overwrite: Boolean) {
        try {
            Files.move(from.toPath(), to.toPath(), *copyOpts(overwrite))
        } catch (e: IOException) {
            // Farklı dosya sistemleri arası klasör taşıma: kopyala + sil.
            if (from.isDirectory && !to.exists() && e !is AccessDeniedException) {
                copyTree(from.toPath(), to.toPath())
                deleteTree(from.toPath())
            } else throw e
        }
    }

    private fun copyTree(src: Path, dst: Path) {
        Files.walkFileTree(src, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.createDirectories(dst.resolve(src.relativize(dir).toString()))
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) { // sembolik bağlantılar ve özel dosyalar atlanır
                    Files.copy(file, dst.resolve(src.relativize(file).toString()))
                }
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun deleteTree(root: Path) {
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file); return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir); return FileVisitResult.CONTINUE
            }
        })
    }

    /** G/Ç hatalarını anlaşılır Türkçe hatalara çevirir. */
    private inline fun <T> io(block: () -> T): T = try {
        block()
    } catch (e: FileApiException) {
        throw e
    } catch (e: java.nio.file.FileAlreadyExistsException) {
        throw FileApiException.conflict("Hedefte aynı adda bir öğe zaten var.")
    } catch (e: java.nio.file.NoSuchFileException) {
        throw FileApiException.notFound("Dosya ya da klasör bulunamadı (başka bir işlem silmiş olabilir).")
    } catch (e: AccessDeniedException) {
        throw FileApiException.forbidden("Erişim reddedildi: izin yok ya da klasör salt okunur.")
    } catch (e: java.nio.file.DirectoryNotEmptyException) {
        throw FileApiException.conflict("Klasör boş değil.")
    } catch (e: IOException) {
        if (e.message?.contains("No space left", ignoreCase = true) == true) throw FileApiException.noSpace()
        throw FileApiException.io("Dosya işlemi başarısız oldu: ${e.message ?: e.javaClass.simpleName}")
    }

    companion object {
        /** Bir aramada döndürülecek en fazla sonuç. */
        const val MAX_SEARCH_RESULTS = 500
        /** Bir aramada taranacak en fazla öğe (çok büyük depolamada telefonu yormamak için). */
        const val MAX_SEARCH_VISITED = 200_000
        private const val PART_SUFFIX = ".gencode-part"
    }
}
