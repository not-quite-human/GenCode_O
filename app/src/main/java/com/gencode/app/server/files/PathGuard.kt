package com.gencode.app.server.files

import java.io.File
import java.nio.file.Path

/**
 * Yol güvenliğinin tek kapısı. Dosya sistemine dokunan HER yol buradan geçer.
 *
 * Kurallar:
 *  1. Yol mutlak olmalı, NUL içermemeli.
 *  2. `File.canonicalFile` ile `..`, `.` ve sembolik bağlantılar çözülür. Yani kökün içinde duran ama
 *     dışarıyı gösteren bir symlink de reddedilir (hedefin canonical yolu kök dışında kalır).
 *  3. Canonical yol, izin verilen köklerden birinin içinde olmalı. Karşılaştırma `Path.startsWith` ile
 *     bileşen bazındadır: `/storage/emulated/0evil`, `/storage/emulated/0` kökünün içinde SAYILMAZ.
 *  4. İhlal 403 döner (404 değil), böylece dışarıda dosya var mı yok mu bilgisi sızmaz.
 *
 * Kökler her çağrıda [roots] lambdasından okunur; ayarlardan düzenlenince sunucuyu yeniden başlatmak gerekmez.
 */
class PathGuard(
    private val roots: () -> List<String>,
    val trashDirName: String = TRASH_DIR_NAME,
) {
    /** İzin verilen kökler (canonical, var olanlar). */
    fun canonicalRoots(): List<File> = roots()
        .mapNotNull { raw -> runCatching { File(raw).canonicalFile }.getOrNull() }
        .filter { it.isDirectory }
        .distinct()

    /** [raw] yolunu doğrular ve canonical halini döndürür; sınır ihlalinde 403 fırlatır. */
    fun resolve(raw: String?): File {
        if (raw.isNullOrBlank()) throw FileApiException.badRequest("Yol (path) belirtilmedi.")
        if (raw.indexOf('\u0000') >= 0) throw FileApiException.badRequest("Yol geçersiz karakter içeriyor.")
        if (!raw.startsWith("/")) throw FileApiException.badRequest("Yol mutlak olmalı (örn. /storage/emulated/0/Download).")
        val canonical = try {
            File(raw).canonicalFile
        } catch (e: java.io.IOException) {
            throw FileApiException.badRequest("Yol çözümlenemedi: ${e.message ?: "bilinmeyen hata"}")
        }
        if (rootOf(canonical) == null) {
            throw FileApiException.forbidden("Bu yola erişim izni yok. Yalnızca ayarlarda izin verilen klasörler kullanılabilir.")
        }
        return canonical
    }

    /** [file]'ı içeren (en özel) kök; yoksa null. */
    fun rootOf(file: File): File? {
        val p: Path = file.toPath()
        return canonicalRoots()
            .filter { p.startsWith(it.toPath()) }
            .maxByOrNull { it.toPath().nameCount }
    }

    fun isRoot(file: File): Boolean = canonicalRoots().any { it == file }

    /** [file], bir kökün çöp klasörünün kendisi ya da içi mi? */
    fun isInTrash(file: File): Boolean {
        val root = rootOf(file) ?: return false
        return file.toPath().startsWith(File(root, trashDirName).toPath())
    }

    fun trashDirOf(root: File): File = File(root, trashDirName)

    /** Yeni ad (rename / yükleme dosya adı) doğrulaması: yol ayracı ve özel adlar yasak. */
    fun validateName(name: String?): String {
        val n = name?.trim().orEmpty()
        if (n.isEmpty()) throw FileApiException.badRequest("Ad boş olamaz.")
        if (n == "." || n == "..") throw FileApiException.badRequest("Ad \".\" ya da \"..\" olamaz.")
        if (n.any { it == '/' || it == '\\' || it == '\u0000' }) {
            throw FileApiException.badRequest("Ad \"/\" ya da \"\\\" karakteri içeremez.")
        }
        if (n.toByteArray(Charsets.UTF_8).size > 255) throw FileApiException.badRequest("Ad çok uzun (en fazla 255 bayt).")
        return n
    }

    companion object {
        const val TRASH_DIR_NAME = ".gencode_trash"
    }
}
