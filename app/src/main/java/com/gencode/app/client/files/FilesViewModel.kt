package com.gencode.app.client.files

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gencode.app.GenCodeApplication
import com.gencode.app.R
import com.gencode.app.client.chat.data.ApiException
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.client.connection.ConnectionManager
import com.gencode.app.client.connection.ConnectionState
import com.gencode.app.client.files.data.DownloadItem
import com.gencode.app.client.files.data.FileKind
import com.gencode.app.client.files.data.FileLogic
import com.gencode.app.client.files.data.FilesApi
import com.gencode.app.client.files.data.ImageDecoding
import com.gencode.app.client.files.data.SortKey
import com.gencode.app.client.files.data.SortOrder
import com.gencode.app.client.files.data.ThumbnailLoader
import com.gencode.app.client.files.data.TransferEvent
import com.gencode.app.client.files.data.TransferManager
import com.gencode.app.client.files.data.TransferStatus
import com.gencode.app.client.files.data.TransferTask
import com.gencode.app.client.files.data.TrashOrigins
import com.gencode.app.client.files.data.currentEndpoint
import com.gencode.app.core.api.FileEntry
import com.gencode.app.core.api.TrashResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

// ---- Durum modelleri ---------------------------------------------------------------------------------

enum class FilesMode { BROWSE, TRASH }

enum class ClipOp { CUT, COPY }

/** Yapıştırırken aynı adlı öğe çıkarsa ne yapılacağı. */
enum class ConflictPolicy { OVERWRITE, KEEP_BOTH, SKIP }

/** "Pano": Kes/Kopyala ile işaretlenen öğeler. Hedef klasöre gidip "Buraya yapıştır" denir. */
data class Clipboard(val op: ClipOp, val items: List<FileEntry>)

/**
 * Çöpteki bir öğe. [originalPath] kumandanın kendi kaydından bilinen özgün yoldur (yoksa null);
 * [fallbackPath] kayıt yoksa/özgün klasör silinmişse kullanılan yerdir (çöpün ait olduğu kökün içi).
 */
data class TrashItem(
    val entry: FileEntry,
    val originalName: String,
    val originalPath: String?,
    val fallbackPath: String,
    val trashedAt: Long?,
)

sealed interface Preview {
    val entry: FileEntry

    data class Loading(override val entry: FileEntry) : Preview
    data class Text(override val entry: FileEntry, val text: String, val truncated: Boolean) : Preview
    data class Image(override val entry: FileEntry, val bitmap: Bitmap) : Preview
    /** İkili ya da çok büyük: uygulama içinde gösterilemez, indirilebilir. */
    data class Unsupported(override val entry: FileEntry) : Preview
    data class Failed(override val entry: FileEntry, val message: String) : Preview
}

/** Tek seferlik bildirim (Snackbar). [undo] doluysa "Geri al" eylemi gösterilir. */
data class FilesMessage(
    @StringRes val res: Int,
    val args: List<Any> = emptyList(),
    val undo: List<TrashResponse>? = null,
)

data class FilesUiState(
    val connected: Boolean = false,
    val mode: FilesMode = FilesMode.BROWSE,
    /** Açık klasör; boş metin = izinli köklerin listesi. */
    val path: String = "",
    /** [path] içindeki (dahili öğeler çıkarılmış) satırlar. Sıralama/arama arayüzde [FileLogic.arrange] ile uygulanır. */
    val entries: List<FileEntry> = emptyList(),
    val rootPaths: List<String> = emptyList(),
    val loading: Boolean = false,
    /** Bir dosya işlemi (taşı, sil...) sürüyor. */
    val busy: Boolean = false,
    val error: String? = null,
    val sort: SortOrder = SortOrder(),
    val searchOpen: Boolean = false,
    val query: String = "",
    /**
     * Arama kutusu doluyken bulunduğun klasörün TÜM alt klasörlerinden gelen sonuçlar (sunucuda aranır).
     * null: henüz sonuç yok ya da arama yapılamadı; o zaman yalnızca bu klasördeki öğeler süzülür.
     */
    val searchResults: List<FileEntry>? = null,
    /** Alt klasörlerde arama sürüyor. */
    val searching: Boolean = false,
    /** Sonuç sınırına ulaşıldı; liste eksik olabilir. */
    val searchTruncated: Boolean = false,
    /** Seçili öğelerin yolları (klasör listesinde ya da çöpte). */
    val selected: Set<String> = emptySet(),
    val clipboard: Clipboard? = null,
    /** Doluysa "aynı adlı öğeler var" iletişim kutusu açıktır. */
    val pasteConflicts: List<FileEntry>? = null,
    val trash: List<TrashItem> = emptyList(),
    val preview: Preview? = null,
) {
    val selecting: Boolean get() = selected.isNotEmpty()

    /** Arama yazılıysa tüm alt klasörlerdeki sonuçlar (geldiyse), değilse bu klasörün öğeleri. */
    val browseSource: List<FileEntry>
        get() = if (query.isNotBlank()) searchResults ?: entries else entries

    /** Seçim/pano işlemleri için bilinen tüm öğeler (bu klasör + arama sonuçları). */
    val knownEntries: List<FileEntry>
        get() = if (searchResults == null) entries else (entries + searchResults).distinctBy { it.path }

    /** Geri tuşu bu ekranda bir şey yapabilir mi? */
    val canGoBack: Boolean get() = selecting || searchOpen || mode == FilesMode.TRASH || path.isNotEmpty()
}

/**
 * Kumanda modunun Dosyalar ekranının durumu ve işlemleri. [ConnectionManager]'ın bağlantısını kullanır; ağ işleri
 * [FilesApi] (kısa istekler) ve [TransferManager] (indirme/yükleme) üzerinden yapılır.
 *
 * Ömrü ClientRoute girişine bağlıdır: sekme/Ayarlar geçişlerinde açık klasör, seçim ve pano korunur.
 */
class FilesViewModel(
    private val manager: ConnectionManager,
    private val api: FilesApi,
    private val transfers: TransferManager,
    private val origins: TrashOrigins,
    val thumbnails: ThumbnailLoader,
) : ViewModel() {

    private val _ui = MutableStateFlow(FilesUiState())
    val ui: StateFlow<FilesUiState> = _ui.asStateFlow()

    val transferTasks: StateFlow<List<TransferTask>> = transfers.tasks

    private val _messages = Channel<FilesMessage>(Channel.BUFFERED)
    val messages: Flow<FilesMessage> = _messages.receiveAsFlow()

    private var loadJob: Job? = null
    private var searchJob: Job? = null
    private var previewJob: Job? = null

    init {
        viewModelScope.launch {
            manager.state.collect { c ->
                val connected = c is ConnectionState.Connected
                val was = _ui.value.connected
                _ui.update { it.copy(connected = connected) }
                if (connected && !was) {
                    refreshRoots()
                    reload()
                }
            }
        }
        // Yükleme bitince açık klasör o klasörse listeyi tazele.
        viewModelScope.launch {
            transfers.events.collect { ev ->
                if (ev is TransferEvent.UploadDone) {
                    val s = _ui.value
                    if (s.mode == FilesMode.BROWSE && s.path == ev.dir) reload()
                }
            }
        }
        // Tüm aktarımlar bitince tek bir özet bildirimi.
        viewModelScope.launch {
            var hadActive = false
            transfers.tasks.collect { list ->
                val active = list.any { it.isActive }
                if (hadActive && !active) {
                    val failed = list.count { it.status == TransferStatus.FAILED || it.status == TransferStatus.CONFLICT }
                    _messages.trySend(
                        if (failed == 0) FilesMessage(R.string.files_transfers_done)
                        else FilesMessage(R.string.files_transfers_done_errors, listOf(failed)),
                    )
                }
                hadActive = active
            }
        }
    }

    // ---- Gezinme -----------------------------------------------------------------------------------

    fun open(path: String) {
        _ui.update {
            it.copy(
                mode = FilesMode.BROWSE, path = path, entries = emptyList(), selected = emptySet(),
                query = "", searchOpen = false, error = null,
                searchResults = null, searching = false, searchTruncated = false,
            )
        }
        searchJob?.cancel()
        reload()
    }

    fun goUp() {
        val s = _ui.value
        if (s.path.isEmpty()) return
        open(parentFor(s.path, s.rootPaths))
    }

    /** Geri tuşu: önce seçimi/aramayı/çöpü kapatır, sonra bir üst klasöre çıkar. */
    fun onBack() {
        val s = _ui.value
        when {
            s.selecting -> clearSelection()
            s.searchOpen -> setSearchOpen(false)
            s.mode == FilesMode.TRASH -> exitTrash()
            s.path.isNotEmpty() -> goUp()
        }
    }

    fun reload() {
        if (_ui.value.mode == FilesMode.TRASH) {
            loadTrash()
            return
        }
        val path = _ui.value.path
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _ui.update { it.copy(loading = true, error = null) }
            try {
                val r = api.list(endpointOrThrow(), path)
                _ui.update { s ->
                    if (s.mode != FilesMode.BROWSE || s.path != path) s // bu arada başka yere gidilmiş
                    else {
                        val visible = r.entries.filterNot { FileLogic.isInternalName(it.name) }
                        s.copy(
                            path = r.path,
                            entries = visible,
                            rootPaths = if (path.isEmpty()) r.entries.map { it.path } else s.rootPaths,
                            selected = s.selected.intersect(visible.mapTo(HashSet()) { it.path } + s.searchResults.orEmpty().map { it.path }),
                            loading = false,
                        )
                    }
                }
                // Bir işlemden (taşı, sil, yeniden adlandır…) sonra arama sonuçları da tazelensin.
                if (_ui.value.query.isNotBlank()) search(debounce = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _ui.update { it.copy(loading = false, error = e.userMessage) }
            }
        }
    }

    private fun refreshRoots() {
        viewModelScope.launch {
            try {
                val roots = api.list(endpointOrThrow(), "").entries.map { it.path }
                _ui.update { it.copy(rootPaths = roots) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ApiException) {
                // Sessiz: asıl liste yüklemesi hatayı zaten gösterir.
            }
        }
    }

    private fun parentFor(path: String, roots: List<String>): String {
        val root = roots.filter { path == it || path.startsWith(it.trimEnd('/') + "/") }.maxByOrNull { it.length }
        return if (root == null || path == root) "" else FileLogic.parentOf(path)
    }

    // ---- Sıralama + arama --------------------------------------------------------------------------

    fun sortBy(key: SortKey) = _ui.update { it.copy(sort = it.sort.tapped(key)) }

    fun setSearchOpen(open: Boolean) {
        if (!open) searchJob?.cancel()
        _ui.update {
            if (open) it.copy(searchOpen = true)
            else it.copy(searchOpen = false, query = "", searchResults = null, searching = false, searchTruncated = false)
        }
    }

    fun setQuery(q: String) {
        _ui.update { it.copy(query = q) }
        search(debounce = true)
    }

    /**
     * Arama kutusundaki metni bulunduğun klasörün TÜM alt klasörlerinde (en üstteysen tüm köklerde) sunucuda arar.
     * Yazarken her harfte istek gitmesin diye kısa bir bekleme vardır. Sunucu aramayı yapamazsa yalnızca bu
     * klasördeki öğeler süzülerek gösterilir.
     */
    private fun search(debounce: Boolean) {
        searchJob?.cancel()
        val s = _ui.value
        val query = s.query.trim()
        if (query.isEmpty() || s.mode != FilesMode.BROWSE) {
            _ui.update { it.copy(searchResults = null, searching = false, searchTruncated = false) }
            return
        }
        val path = s.path
        _ui.update { it.copy(searching = true) }
        searchJob = viewModelScope.launch {
            if (debounce) delay(SEARCH_DEBOUNCE_MS)
            try {
                val r = api.search(endpointOrThrow(), path, query)
                _ui.update { cur ->
                    if (cur.path != path || cur.query.trim() != query || cur.mode != FilesMode.BROWSE) cur
                    else cur.copy(
                        searchResults = r.entries.filterNot { e -> FileLogic.isInternalName(e.name) },
                        searching = false,
                        searchTruncated = r.truncated,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ApiException) {
                _ui.update { cur ->
                    if (cur.path != path || cur.query.trim() != query) cur
                    else cur.copy(searchResults = null, searching = false, searchTruncated = false)
                }
            }
        }
    }

    // ---- Seçim -------------------------------------------------------------------------------------

    fun toggleSelect(path: String) = _ui.update {
        it.copy(selected = if (path in it.selected) it.selected - path else it.selected + path)
    }

    fun clearSelection() = _ui.update { it.copy(selected = emptySet()) }

    /** Görünen (aramaya uyan) tüm öğeleri seçer. */
    fun selectAll() = _ui.update { s ->
        val paths = if (s.mode == FilesMode.TRASH) s.trash.map { it.entry.path }
        else FileLogic.arrange(s.browseSource, s.sort, s.query).map { it.path }
        s.copy(selected = paths.toSet())
    }

    private fun selectedEntries(): List<FileEntry> = _ui.value.let { s -> s.knownEntries.filter { it.path in s.selected } }

    // ---- Pano: kes / kopyala / yapıştır ---------------------------------------------------------------

    fun setClipboard(op: ClipOp) {
        val items = selectedEntries()
        if (items.isEmpty()) return
        _ui.update { it.copy(clipboard = Clipboard(op, items), selected = emptySet()) }
    }

    fun clearClipboard() = _ui.update { it.copy(clipboard = null, pasteConflicts = null) }

    fun paste() = runPaste(policy = null, only = null)

    fun resolvePasteConflicts(policy: ConflictPolicy) {
        val pending = _ui.value.pasteConflicts ?: return
        _ui.update { it.copy(pasteConflicts = null) }
        if (policy != ConflictPolicy.SKIP) runPaste(policy, pending)
    }

    fun dismissPasteConflicts() = _ui.update { it.copy(pasteConflicts = null) }

    private fun runPaste(policy: ConflictPolicy?, only: List<FileEntry>?) {
        val s = _ui.value
        val clip = s.clipboard ?: return
        val dest = s.path
        if (dest.isEmpty() || s.mode != FilesMode.BROWSE) return
        val items = only ?: clip.items
        launchOp {
            val ep = endpointOrThrow()
            val taken = s.entries.mapTo(HashSet()) { it.name }
            val conflicts = mutableListOf<FileEntry>()
            val handled = HashSet<String>() // yeri değişen ya da zaten orada olan (kesmede panodan düşer)
            var ok = 0
            var errors = 0
            var firstError: String? = null
            for (item in items) {
                if (clip.op == ClipOp.CUT && FileLogic.parentOf(item.path) == dest) {
                    handled += item.path // zaten bu klasörde: yapılacak bir şey yok
                    continue
                }
                var name = item.name
                var overwrite = false
                when (policy) {
                    null -> Unit
                    ConflictPolicy.SKIP -> continue
                    ConflictPolicy.KEEP_BOTH -> name = FileLogic.uniqueName(name, taken)
                    // Klasörlerin üzerine yazılmaz (sunucu da reddeder): ikisini de tut.
                    ConflictPolicy.OVERWRITE -> if (item.type == "dir") name = FileLogic.uniqueName(name, taken) else overwrite = true
                }
                val target = FileLogic.join(dest, name)
                try {
                    if (clip.op == ClipOp.CUT) api.move(ep, item.path, target, overwrite)
                    else api.copy(ep, item.path, target, overwrite)
                    ok++
                    taken += name
                    handled += item.path
                } catch (e: ApiException) {
                    if (e.code == 409 && policy == null) {
                        conflicts += item
                    } else {
                        errors++
                        if (firstError == null) firstError = e.userMessage
                    }
                }
            }
            _ui.update { st ->
                val remaining = clip.items.filter { it.path !in handled }
                st.copy(
                    clipboard = when {
                        clip.op == ClipOp.COPY -> st.clipboard // kopya, birden çok yere yapıştırılabilir
                        remaining.isEmpty() -> null
                        else -> Clipboard(ClipOp.CUT, remaining)
                    },
                    pasteConflicts = conflicts.takeIf { it.isNotEmpty() },
                )
            }
            if (ok > 0) _messages.trySend(FilesMessage(R.string.files_pasted, listOf(ok)))
            if (errors > 0) _messages.trySend(FilesMessage(R.string.files_err_generic, listOf(firstError.orEmpty())))
            reload()
        }
    }

    // ---- Yeniden adlandır / klasör / sil ---------------------------------------------------------------

    fun rename(entry: FileEntry, newName: String) {
        val name = newName.trim()
        if (name.isEmpty() || name == entry.name) return
        launchOp {
            api.rename(endpointOrThrow(), entry.path, name)
            _ui.update { it.copy(selected = emptySet()) }
            reload()
        }
    }

    fun createFolder(name: String) {
        val dir = _ui.value.path
        val clean = name.trim()
        if (dir.isEmpty() || clean.isEmpty()) return
        launchOp {
            api.mkdir(endpointOrThrow(), FileLogic.join(dir, clean))
            reload()
        }
    }

    /** Seçilenleri çöpe taşır ("Geri al" bildirimiyle). Kalıcı silme yalnızca çöp görünümünden yapılır. */
    fun deleteSelected() {
        val items = selectedEntries()
        if (items.isEmpty()) return
        launchOp {
            val ep = endpointOrThrow()
            val done = mutableListOf<TrashResponse>()
            var firstError: String? = null
            for (e in items) {
                try {
                    val r = api.trash(ep, e.path)
                    origins.put(r.trashPath, r.originalPath)
                    done += r
                } catch (ex: ApiException) {
                    if (firstError == null) firstError = ex.userMessage
                }
            }
            _ui.update { it.copy(selected = emptySet()) }
            if (done.isNotEmpty()) _messages.trySend(FilesMessage(R.string.files_trashed, listOf(done.size), undo = done))
            if (firstError != null) _messages.trySend(FilesMessage(R.string.files_err_generic, listOf(firstError)))
            reload()
        }
    }

    /** Silmeyi geri alır: çöpe giden öğeleri özgün yerlerine taşır. */
    fun undoTrash(items: List<TrashResponse>) {
        if (items.isEmpty()) return
        launchOp {
            val ep = endpointOrThrow()
            var ok = 0
            var firstError: String? = null
            for (r in items) {
                try {
                    restoreTo(ep, r.trashPath, r.originalPath, fallback = null)
                    ok++
                } catch (e: ApiException) {
                    if (firstError == null) firstError = e.userMessage
                }
            }
            if (ok > 0) _messages.trySend(FilesMessage(R.string.files_restored, listOf(ok)))
            if (firstError != null) _messages.trySend(FilesMessage(R.string.files_err_generic, listOf(firstError)))
            reload()
        }
    }

    // ---- Çöp kutusu --------------------------------------------------------------------------------

    fun openTrash() {
        loadJob?.cancel()
        searchJob?.cancel()
        _ui.update {
            it.copy(
                mode = FilesMode.TRASH, selected = emptySet(), trash = emptyList(), searchOpen = false, query = "", error = null,
                searchResults = null, searching = false, searchTruncated = false,
            )
        }
        loadTrash()
    }

    fun exitTrash() {
        _ui.update { it.copy(mode = FilesMode.BROWSE, selected = emptySet(), error = null) }
        reload()
    }

    private fun loadTrash() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _ui.update { it.copy(loading = true, error = null) }
            try {
                val ep = endpointOrThrow()
                val roots = api.list(ep, "").entries.map { it.path }
                val items = ArrayList<TrashItem>()
                for (root in roots) {
                    val trashDir = FileLogic.join(root, FileLogic.TRASH_DIR_NAME)
                    val list = try {
                        api.list(ep, trashDir).entries
                    } catch (e: ApiException) {
                        if (e.code == 404) emptyList() else throw e // henüz hiçbir şey silinmemiş
                    }
                    list.forEach { items += toTrashItem(it, root) }
                }
                val sorted = items.distinctBy { it.entry.path }
                    .sortedByDescending { it.trashedAt ?: it.entry.modifiedAt }
                origins.retainOnly(sorted.mapTo(HashSet()) { it.entry.path })
                _ui.update { s ->
                    if (s.mode != FilesMode.TRASH) s
                    else s.copy(
                        trash = sorted, rootPaths = roots, loading = false,
                        selected = s.selected.intersect(sorted.mapTo(HashSet()) { it.entry.path }),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _ui.update { it.copy(loading = false, error = e.userMessage) }
            }
        }
    }

    private fun toTrashItem(e: FileEntry, root: String): TrashItem {
        val parsed = FileLogic.parseTrashName(e.name)
        return TrashItem(
            entry = e,
            originalName = parsed.originalName,
            originalPath = origins.get(e.path),
            fallbackPath = FileLogic.join(root, parsed.originalName),
            trashedAt = parsed.trashedAtMillis,
        )
    }

    private fun selectedTrash(): List<TrashItem> = _ui.value.let { s -> s.trash.filter { it.entry.path in s.selected } }

    fun restoreSelected() {
        val items = selectedTrash()
        if (items.isEmpty()) return
        launchOp {
            val ep = endpointOrThrow()
            var ok = 0
            var firstError: String? = null
            for (t in items) {
                try {
                    restoreTo(ep, t.entry.path, t.originalPath ?: t.fallbackPath, fallback = t.fallbackPath)
                    ok++
                } catch (e: ApiException) {
                    if (firstError == null) firstError = e.userMessage
                }
            }
            _ui.update { it.copy(selected = emptySet()) }
            if (ok > 0) _messages.trySend(FilesMessage(R.string.files_restored, listOf(ok)))
            if (firstError != null) _messages.trySend(FilesMessage(R.string.files_err_generic, listOf(firstError)))
            loadTrash()
        }
    }

    /** Çöpte seçilenleri KALICI siler (geri dönüşü yok). Arayüz önce onay ister. */
    fun deleteSelectedForever() {
        val items = selectedTrash()
        if (items.isEmpty()) return
        launchOp {
            val ep = endpointOrThrow()
            var ok = 0
            var firstError: String? = null
            for (t in items) {
                try {
                    api.deleteFromTrash(ep, t.entry.path)
                    origins.remove(t.entry.path)
                    ok++
                } catch (e: ApiException) {
                    if (firstError == null) firstError = e.userMessage
                }
            }
            _ui.update { it.copy(selected = emptySet()) }
            if (ok > 0) _messages.trySend(FilesMessage(R.string.files_deleted_forever, listOf(ok)))
            if (firstError != null) _messages.trySend(FilesMessage(R.string.files_err_generic, listOf(firstError)))
            loadTrash()
        }
    }

    /** Tüm köklerdeki çöpü kalıcı boşaltır. Arayüz önce onay ister. */
    fun emptyTrash() {
        launchOp {
            val r = api.emptyTrash(endpointOrThrow())
            origins.clear()
            _ui.update { it.copy(selected = emptySet()) }
            _messages.trySend(FilesMessage(R.string.files_trash_emptied, listOf(r.deletedItems, FileLogic.formatSize(r.freedBytes))))
            loadTrash()
        }
    }

    /**
     * Çöpteki öğeyi [dest]'e taşır. Hedefte aynı ad varsa "ad (geri yüklendi)" adıyla; hedef klasör artık yoksa
     * ve [fallback] verilmişse oraya geri yükler.
     */
    private suspend fun restoreTo(ep: ChatEndpoint, trashPath: String, dest: String, fallback: String?) {
        try {
            moveWithRenameOnConflict(ep, trashPath, dest)
        } catch (e: ApiException) {
            if (e.code == 404 && fallback != null && fallback != dest) moveWithRenameOnConflict(ep, trashPath, fallback) else throw e
        }
        origins.remove(trashPath)
    }

    private suspend fun moveWithRenameOnConflict(ep: ChatEndpoint, from: String, to: String) {
        try {
            api.move(ep, from, to)
        } catch (e: ApiException) {
            if (e.code != 409) throw e
            val renamed = FileLogic.join(FileLogic.parentOf(to), FileLogic.withSuffix(FileLogic.nameOf(to), RESTORED_SUFFIX))
            api.move(ep, from, renamed)
        }
    }

    // ---- Önizleme ----------------------------------------------------------------------------------

    /** Klasöre girer; dosyaysa türüne göre önizler (metin/resim) ya da "önizlenemiyor" iletişim kutusunu açar. */
    fun openEntry(entry: FileEntry) {
        if (entry.type == "dir") {
            open(entry.path)
            return
        }
        when (FileLogic.kindOf(entry)) {
            FileKind.IMAGE -> previewImage(entry)
            FileKind.TEXT -> previewText(entry)
            // Uzantısı bilinmeyen küçük dosyalar: içeriğe bakıp metinse göster.
            else -> if (entry.size <= SNIFF_MAX_BYTES) previewText(entry) else _ui.update { it.copy(preview = Preview.Unsupported(entry)) }
        }
    }

    fun closePreview() {
        previewJob?.cancel()
        _ui.update { it.copy(preview = null) }
    }

    private fun previewText(entry: FileEntry) {
        previewJob?.cancel()
        _ui.update { it.copy(preview = Preview.Loading(entry)) }
        previewJob = viewModelScope.launch {
            val p: Preview = try {
                val head = api.readHead(endpointOrThrow(), entry.path, TEXT_PREVIEW_BYTES, allowTruncate = true)
                if (FileLogic.looksBinary(head.bytes)) Preview.Unsupported(entry)
                else Preview.Text(entry, FileLogic.decodeText(head.bytes, head.truncated), head.truncated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                Preview.Failed(entry, e.userMessage)
            }
            _ui.update { if (it.preview?.entry?.path == entry.path) it.copy(preview = p) else it }
        }
    }

    private fun previewImage(entry: FileEntry) {
        previewJob?.cancel()
        _ui.update { it.copy(preview = Preview.Loading(entry)) }
        previewJob = viewModelScope.launch {
            val p: Preview = try {
                val head = api.readHead(endpointOrThrow(), entry.path, IMAGE_PREVIEW_MAX_BYTES, allowTruncate = false)
                if (head.truncated) {
                    Preview.Unsupported(entry)
                } else {
                    val bmp = withContext(Dispatchers.Default) {
                        try {
                            ImageDecoding.decodeSampled(head.bytes, IMAGE_PREVIEW_MAX_DIM)
                        } catch (_: OutOfMemoryError) {
                            null
                        }
                    }
                    if (bmp != null) Preview.Image(entry, bmp) else Preview.Unsupported(entry)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                Preview.Failed(entry, e.userMessage)
            }
            _ui.update { if (it.preview?.entry?.path == entry.path) it.copy(preview = p) else it }
        }
    }

    // ---- İndirme / yükleme -------------------------------------------------------------------------

    fun downloadSelected() {
        val items = selectedEntries()
        clearSelection()
        downloadEntries(items)
    }

    /** Dosyaları (ve klasörlerin içindekileri, yapıyı koruyarak) Download/GenCode klasörüne indirir. */
    fun downloadEntries(entries: List<FileEntry>) {
        if (entries.isEmpty()) return
        viewModelScope.launch {
            try {
                val ep = endpointOrThrow()
                val items = ArrayList<DownloadItem>()
                val visited = HashSet<String>()
                for (e in entries) {
                    if (e.type == "dir") collectFolder(ep, e.path, e.name, items, visited, depth = 0)
                    else items += DownloadItem(e.path, e.name, e.size)
                }
                when {
                    items.isEmpty() -> _messages.trySend(FilesMessage(R.string.files_download_empty))
                    else -> {
                        val capped = items.take(MAX_FOLDER_FILES)
                        transfers.enqueueDownloads(capped)
                        _messages.trySend(FilesMessage(R.string.files_download_queued, listOf(capped.size)))
                        if (items.size > capped.size) _messages.trySend(FilesMessage(R.string.files_download_truncated, listOf(capped.size)))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _messages.trySend(FilesMessage(R.string.files_err_generic, listOf(e.userMessage)))
            }
        }
    }

    private suspend fun collectFolder(
        ep: ChatEndpoint,
        dirPath: String,
        relDir: String,
        out: MutableList<DownloadItem>,
        visited: MutableSet<String>,
        depth: Int,
    ) {
        if (depth > MAX_FOLDER_DEPTH || out.size > MAX_FOLDER_FILES) return
        val r = api.list(ep, dirPath)
        if (!visited.add(r.path)) return // sembolik bağlantı döngüsü
        for (e in r.entries) {
            if (FileLogic.isInternalName(e.name)) continue
            if (out.size > MAX_FOLDER_FILES) return
            if (e.type == "dir") collectFolder(ep, e.path, "$relDir/${e.name}", out, visited, depth + 1)
            else out += DownloadItem(e.path, e.name, e.size, relDir)
        }
    }

    /** [uris]: Android dosya seçicisinden gelen dosyalar; açık klasöre yüklenir. */
    fun upload(uris: List<Uri>) {
        val s = _ui.value
        if (uris.isEmpty()) return
        if (s.mode != FilesMode.BROWSE || s.path.isEmpty()) {
            _messages.trySend(FilesMessage(R.string.files_upload_need_folder))
            return
        }
        transfers.enqueueUploads(s.path, uris)
        _messages.trySend(FilesMessage(R.string.files_upload_queued, listOf(uris.size)))
    }

    fun cancelTransfer(id: Long) = transfers.cancel(id)

    fun retryTransfer(id: Long, overwrite: Boolean = false) = transfers.retry(id, overwrite)

    fun clearFinishedTransfers() = transfers.clearFinished()

    // ---- İç ----------------------------------------------------------------------------------------

    private fun endpointOrThrow(): ChatEndpoint =
        manager.currentEndpoint() ?: throw ApiException(null, "Sunucuya bağlı değil.")

    /** İşlemi `busy` bayrağıyla çalıştırır; sunucu hatasını bildirim olarak gösterir. */
    private fun launchOp(block: suspend () -> Unit) {
        viewModelScope.launch {
            _ui.update { it.copy(busy = true) }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _messages.trySend(FilesMessage(R.string.files_err_generic, listOf(e.userMessage)))
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    companion object {
        private const val TEXT_PREVIEW_BYTES = 256 * 1024
        private const val SEARCH_DEBOUNCE_MS = 300L
        private const val SNIFF_MAX_BYTES = 512 * 1024L
        private const val IMAGE_PREVIEW_MAX_BYTES = 20 * 1024 * 1024
        private const val IMAGE_PREVIEW_MAX_DIM = 2048
        private const val MAX_FOLDER_FILES = 500
        private const val MAX_FOLDER_DEPTH = 12
        private const val RESTORED_SUFFIX = " (geri yüklendi)"

        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as GenCodeApplication
                val http = OkHttpClient()
                val api = FilesApi(http)
                FilesViewModel(
                    manager = app.connectionManager,
                    api = api,
                    transfers = app.transferManager,
                    origins = TrashOrigins(app),
                    thumbnails = ThumbnailLoader(api) { app.connectionManager.currentEndpoint() },
                )
            }
        }
    }
}
