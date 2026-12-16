package org.lineageos.pcfiles

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lineageos.pcfiles.core.CancelToken
import org.lineageos.pcfiles.core.ClipMode
import org.lineageos.pcfiles.core.Columns
import org.lineageos.pcfiles.core.ConflictNames
import org.lineageos.pcfiles.core.DirectoryLister
import org.lineageos.pcfiles.core.DropPolicy
import org.lineageos.pcfiles.core.FileClipboard
import org.lineageos.pcfiles.core.FileEntry
import org.lineageos.pcfiles.core.FileSorter
import org.lineageos.pcfiles.core.FileTypes
import org.lineageos.pcfiles.core.FilesCommand
import org.lineageos.pcfiles.core.FolderSearch
import org.lineageos.pcfiles.core.FolderTab
import org.lineageos.pcfiles.core.FolderTabs
import org.lineageos.pcfiles.core.LinuxPaths
import org.lineageos.pcfiles.core.GridNavigation
import org.lineageos.pcfiles.core.Location
import org.lineageos.pcfiles.core.LocationInput
import org.lineageos.pcfiles.core.NameProblem
import org.lineageos.pcfiles.core.NameRules
import org.lineageos.pcfiles.core.NavKey
import org.lineageos.pcfiles.core.Navigation
import org.lineageos.pcfiles.core.OfflineFolder
import org.lineageos.pcfiles.core.OfflinePaths
import org.lineageos.pcfiles.core.Paths
import org.lineageos.pcfiles.core.Place
import org.lineageos.pcfiles.core.SearchText
import org.lineageos.pcfiles.core.FoundServer
import org.lineageos.pcfiles.core.NfsExports
import org.lineageos.pcfiles.core.ShareConnection
import org.lineageos.pcfiles.core.ShareFailure
import org.lineageos.pcfiles.core.ShareMounts
import org.lineageos.pcfiles.core.ShareProtocol
import org.lineageos.pcfiles.core.ShareProblem
import org.lineageos.pcfiles.core.ShareResult
import org.lineageos.pcfiles.core.ShareRules
import org.lineageos.pcfiles.core.Selection
import org.lineageos.pcfiles.ui.DroppedTab
import org.lineageos.pcfiles.ui.TabDragHandler
import org.lineageos.pcfiles.core.SortField
import org.lineageos.pcfiles.core.StorageRoot
import org.lineageos.pcfiles.core.StorageRoots
import org.lineageos.pcfiles.core.TabSession
import org.lineageos.pcfiles.core.TransferCheck
import org.lineageos.pcfiles.core.TransferKind
import org.lineageos.pcfiles.core.TransferRequest
import org.lineageos.pcfiles.core.TransferRules
import org.lineageos.pcfiles.core.UndoRunner
import org.lineageos.pcfiles.core.UndoStep
import org.lineageos.pcfiles.core.ViewMode
import org.lineageos.pcfiles.core.ZipArchives
import org.lineageos.pcfiles.core.folderPath
import org.lineageos.pcfiles.cloud.CloudLogin
import org.lineageos.pcfiles.shares.DriveTokens
import org.lineageos.pcfiles.shares.OAuthProvider
import org.lineageos.pcfiles.shares.ServerFinder

/** After an eject: a removable volume can be unplugged, a partition Disks mounted is just unmounted. */
private val EJECT_MESSAGES: Map<Pair<Boolean, Boolean>, Int> = mapOf(
    (true to false) to R.string.message_ejected,
    (true to true) to R.string.message_unmounted,
    (false to false) to R.string.message_eject_failed,
    (false to true) to R.string.message_eject_failed,
)

/** What the person reads when a share does not connect; each text names the share. */
private val SHARE_FAILURES: Map<ShareFailure, Int> = mapOf(
    ShareFailure.DENIED to R.string.message_share_denied,
    ShareFailure.UNREACHABLE to R.string.message_share_unreachable,
    ShareFailure.NOT_FOUND to R.string.message_share_not_found,
    ShareFailure.UNSUPPORTED to R.string.message_share_unsupported,
    ShareFailure.BUSY to R.string.message_share_busy,
    ShareFailure.HOST_KEY_CHANGED to R.string.message_share_key_changed,
    ShareFailure.FAILED to R.string.message_share_failed,
)

/** One window: its tabs, what each tab shows, dialogs and menus. Shared state lives in [FilesServices]. */
class FilesViewModel(app: Application) : AndroidViewModel(app) {
    val services = app.services
    private val operations = FileOperations(services)
    val windowId = WINDOW_IDS.incrementAndGet()
    private var nextTabId = 1L

    var tabs by mutableStateOf(FolderTabs(emptyList(), -1))
        private set
    private val panes = mutableStateMapOf<Long, PaneState>()
    var dialog by mutableStateOf<FilesDialog?>(null)
    var menu by mutableStateOf<ContextMenuRequest?>(null)
    var isEditingLocation by mutableStateOf(false)
    var isTyping by mutableStateOf(false)
    var hasAccess by mutableStateOf(services.storage.hasAllFilesAccess)
        private set
    var isMainWindow = true

    /** Set by the list or grid on screen: columns per row and rows per page, for the arrow keys. */
    var gridColumns = 1
    var pageRows = 10

    /** Widths (dp) of the list columns the user dragged; the others keep their default. */
    val columnWidths = mutableStateMapOf<SortField, Int>()

    val messages = Channel<UiMessage>(Channel.BUFFERED)
    val focusRequests = Channel<FocusTarget>(Channel.CONFLATED)

    /** Things only the activity can do (start other apps, open windows, close itself). */
    val activityActions = Channel<(Activity) -> Unit>(Channel.BUFFERED)

    private val view get() = services.settings.view.value
    val roots: List<StorageRoot> get() = services.roots.value
    private val home: String get() = StorageRoots.primary(roots)?.path ?: "/"

    val currentTab: FolderTab? get() = tabs.selectedOrNull
    val currentPane: PaneState? get() = currentTab?.let { paneFor(it.id) }
    val currentFolder: String? get() = currentTab?.location?.folderPath

    private val loaders: Map<Class<out Location>, (Location) -> List<FileEntry>> = mapOf(
        Location.Folder::class.java to { location ->
            DirectoryLister.list(File((location as Location.Folder).path), view.showHidden)
        },
        Location.Recent::class.java to { _ -> services.recent.read(services.settings.uses.value) },
        Location.Trash::class.java to { _ -> services.trashCans().listAll().map { it.toEntry() } },
    )

    private val commands: Map<FilesCommand, () -> Unit> = mapOf<FilesCommand, () -> Unit>(
        // A new tab starts at Home, as in Windows Explorer and browsers
        FilesCommand.NEW_TAB to { openTab(Location.Folder(home)) },
        FilesCommand.CLOSE_TAB to { currentTab?.let { closeTab(it.id) } },
        FilesCommand.REOPEN_TAB to ::reopenTab,
        FilesCommand.NEXT_TAB to { selectTabs(tabs.selectNext()) },
        FilesCommand.PREVIOUS_TAB to { selectTabs(tabs.selectPrevious()) },
        FilesCommand.NEW_WINDOW to { newWindow(currentFolder) },
        FilesCommand.MOVE_TAB_TO_WINDOW to { currentTab?.let { detachTab(it.id) } },
        FilesCommand.BACK to ::goBack,
        FilesCommand.FORWARD to ::goForward,
        FilesCommand.UP to ::goUp,
        FilesCommand.HOME to { navigate(Location.Folder(home)) },
        FilesCommand.LOCATION to ::startLocationEdit,
        FilesCommand.SEARCH to ::toggleSearch,
        FilesCommand.RELOAD to { currentTab?.let { load(it.id) } },
        FilesCommand.COPY to { copySelection(ClipMode.COPY) },
        FilesCommand.CUT to { copySelection(ClipMode.CUT) },
        FilesCommand.PASTE to { paste(currentFolder) },
        FilesCommand.COPY_PATH to { copyPaths(currentPane?.selectedEntries.orEmpty().map { it.path }) },
        FilesCommand.SELECT_ALL to ::selectAll,
        FilesCommand.RENAME to ::requestRename,
        FilesCommand.NEW_FOLDER to ::requestNewFolder,
        FilesCommand.TRASH to ::trashSelection,
        FilesCommand.DELETE_FOREVER to ::requestDeleteSelection,
        FilesCommand.PROPERTIES to ::showProperties,
        FilesCommand.OPEN to { openEntries(currentPane?.selectedEntries.orEmpty()) },
        FilesCommand.OPEN_IN_NEW_TAB to { openEntries(currentPane?.selectedEntries.orEmpty(), inNewTabs = true) },
        FilesCommand.UNDO to ::undo,
        FilesCommand.BOOKMARK to { (selectedFolder() ?: currentFolder)?.let(::toggleBookmark) },
        FilesCommand.SHOW_HIDDEN to { services.settings.updateView { it.copy(showHidden = !it.showHidden) } },
        FilesCommand.ZOOM_IN to { services.settings.updateView { it.withZoom(it.zoom.zoomIn()) } },
        FilesCommand.ZOOM_OUT to { services.settings.updateView { it.withZoom(it.zoom.zoomOut()) } },
        FilesCommand.ZOOM_RESET to { services.settings.updateView { it.withZoom(it.zoom.reset()) } },
        FilesCommand.LIST_VIEW to { setViewMode(ViewMode.LIST) },
        FilesCommand.GRID_VIEW to { setViewMode(ViewMode.GRID) },
        FilesCommand.TOGGLE_SIDEBAR to { services.settings.updateView { it.copy(sidebarVisible = !it.sidebarVisible) } },
        FilesCommand.ESCAPE to ::escape,
    ) + FilesCommand.entries.filter { it.tabPosition != null }.associateWith<FilesCommand, () -> Unit> { command ->
        { selectTabs(tabs.selectPosition(command.tabPosition!!)) }
    }

    init {
        viewModelScope.launch { services.changes.collect(::reloadShowing) }
        viewModelScope.launch { services.jobs.finished.collect(::onJobFinished) }
        viewModelScope.launch {
            services.settings.view.map { it.showHidden }.distinctUntilChanged().drop(1).collect { reloadAll() }
        }
        viewModelScope.launch {
            services.settings.view.map { it.sort to it.searchSubfolders }.distinctUntilChanged().drop(1).collect {
                panes.values.forEach(::applyListing)
            }
        }
        viewModelScope.launch { services.roots.drop(1).collect { reloadAll() } }
    }

    fun run(command: FilesCommand) {
        commands[command]?.invoke()
    }

    // Window and tabs.

    /**
     * The first tabs: [movedTab] (a tab moved from another window, with its history), else [locations] from the
     * intent, else the last session (main window), else Home.
     */
    fun start(locations: List<Location>, restoreSession: Boolean, movedTab: FolderTab? = null) {
        if (tabs.tabs.isNotEmpty()) {
            locations.forEach { openTab(it) }
            return
        }
        hasAccess = services.storage.requestAllFilesAccess()
        val session = services.settings.session.takeIf { restoreSession && locations.isEmpty() && movedTab == null }
            ?.let { TabSession.decode(it, nextTabId) }
        val first = session ?: FolderTabs.of(
            movedTab?.copy(id = nextTabId) ?: FolderTab.at(nextTabId, locations.firstOrNull() ?: Location.Folder(home)),
        )
        nextTabId = first.tabs.maxOf { it.id } + 1
        tabs = first
        first.tabs.forEach { load(it.id) }
        locations.drop(1).forEach { openTab(it) }
    }

    fun checkAccess() {
        val had = hasAccess
        hasAccess = services.storage.hasAllFilesAccess
        if (hasAccess && !had) reloadAll()
    }

    fun openAccessSettings() = activityActions.trySend { it.startActivity(services.storage.allFilesAccessSettings()) }

    fun paneFor(tabId: Long): PaneState = panes.getOrPut(tabId) { PaneState(tabId) }

    fun selectTab(id: Long) = selectTabs(tabs.select(id))

    private fun selectTabs(next: FolderTabs) {
        tabs = next
        isEditingLocation = false
        saveSession()
    }

    /** Selects [path] in the tabs that show its folder, once their listing arrives. */
    fun revealWhenShown(path: String) {
        val folder = Paths.parent(path) ?: return
        tabs.tabs.map { paneFor(it.id) }.filter { it.location?.folderPath == folder }.forEach { pane ->
            pane.pendingSelect = listOf(path)
            applyListing(pane)
        }
    }

    fun openTab(location: Location, select: Boolean = true) {
        val previous = tabs.selectedId
        val opened = tabs.open(FolderTab.at(nextTabId++, location))
        tabs = if (select || previous < 0) opened else opened.select(previous)
        load(opened.selectedId)
        saveSession()
    }

    fun closeTab(id: Long) {
        panes.remove(id)?.let(::disposePane)
        tabs = tabs.close(id)
        saveSession()
        if (tabs.tabs.isEmpty()) activityActions.trySend { it.finish() }
    }

    fun closeOtherTabs(id: Long) = tabs.tabs.filter { it.id != id }.forEach { closeTab(it.id) }

    private fun reopenTab() {
        val reopened = tabs.reopenClosed(nextTabId++) ?: return
        tabs = reopened
        load(reopened.selectedId)
        saveSession()
    }

    fun moveTab(id: Long, toIndex: Int) {
        tabs = tabs.move(id, toIndex)
        saveSession()
    }

    fun newWindow(path: String?) = openWindowAt(path?.let { Location.Folder(it) })

    private fun openWindowAt(location: Location?) =
        activityActions.trySend { activity -> MainActivity.openWindow(activity, location) }

    /** A tab dragged off the bar: a tab strip takes it, and if none does it gets a window of its own. */
    private var isOwnTabTaken = false

    /** The tab of this window in a system drag, -1 when none: its own strip leaves it out when it counts slots. */
    var draggedTabId = -1L
        private set

    val tabDrops = object : TabDragHandler {
        override fun onTabDropped(dropped: DroppedTab, index: Int) = this@FilesViewModel.onTabDropped(dropped, index)

        override fun onOwnTabDragEnded(isTaken: Boolean, bounds: Rect) = this@FilesViewModel.onOwnTabDragEnded(isTaken, bounds)

        override fun onOwnFileDragEnded(isAccepted: Boolean) = this@FilesViewModel.onOwnFileDragEnded(isAccepted)
    }

    private var dragSerial = 0L

    /** Starts the drag of tab [id]; the number it returns goes with the drag, so the source learns who took it. */
    fun startTabDrag(id: Long): Long {
        draggedTabId = id
        isOwnTabTaken = false
        dragSerial = TAB_DRAGS.incrementAndGet()
        return dragSerial
    }

    /**
     * Files dragged out and taken (the desktop moves them through the media store, which inotify on the shared
     * storage does not report): the folders show the change once the receiver is done.
     */
    fun onOwnFileDragEnded(isAccepted: Boolean) {
        if (!isAccepted) return
        viewModelScope.launch {
            DRAG_RELOAD_DELAYS_MILLIS.forEach { delay(it); reloadAll() }
        }
    }

    /** A tab dropped on this window's strip: its own tab moves to [index], another window's tab joins there. */
    fun onTabDropped(dropped: DroppedTab, index: Int) {
        if (dropped.isOwn) {
            isOwnTabTaken = true
            return moveTab(draggedTabId, index)
        }
        // The windows of the app share this process: this is how the source learns that a window took its tab.
        TAKEN_TAB_DRAG.set(dropped.serial)
        attachTab(dropped.tab, index)
    }

    /** A tab from another window, with its history, at [index]. */
    private fun attachTab(tab: FolderTab, index: Int) {
        val inserted = tabs.insert(tab.copy(id = nextTabId++), index)
        selectTabs(inserted)
        load(inserted.selectedId)
    }

    /**
     * The drag of this window's tab ended. Dropped on its own strip: it already moved. Taken by another Files
     * window: the tab closes here (and the window, when it was its last tab). Let go anywhere else (this window's
     * folder view, another window's, the desktop): it opens in a window of its own at [bounds].
     */
    fun onOwnTabDragEnded(isTaken: Boolean, bounds: Rect) {
        val id = draggedTabId.also { draggedTabId = -1L }
        if (id < 0 || tabs.tabs.none { it.id == id } || isOwnTabTaken) return
        val isTakenByFiles = isTaken && TAKEN_TAB_DRAG.get() == dragSerial
        if (isTakenByFiles) return closeTab(id)
        detachTab(id, bounds.takeUnless { it.isEmpty })
    }

    /**
     * Moves a tab into a window of its own (dragged off the tab bar, or "Move tab to new window"), with its
     * history, at [bounds] when given. The last tab of a window stays: it already is a window.
     */
    fun detachTab(id: Long, bounds: Rect? = null) {
        if (tabs.tabs.size < 2) return
        val tab = tabs.tabs.firstOrNull { it.id == id } ?: return
        activityActions.trySend { activity -> MainActivity.openWindow(activity, tab, bounds) }
        closeTab(id)
    }

    private fun saveSession() {
        if (isMainWindow && tabs.tabs.isNotEmpty()) services.settings.session = TabSession.encode(tabs)
    }

    // Navigation.

    fun navigate(location: Location) {
        val tab = currentTab ?: return
        paneFor(tab.id).search = null
        isEditingLocation = false
        tabs = tabs.navigate(tab.id, location)
        load(tab.id)
        saveSession()
        focusRequests.trySend(FocusTarget.CONTENT)
    }

    fun openPlace(place: Place, newTab: Boolean = false) {
        place.share?.let { return openShare(it, newTab) }
        // A pinned folder inside a share that is not connected: connect, then show the folder.
        place.location.folderPath?.let(::shareOfPath)?.takeIf { it.id !in services.shares.mounted.value }
            ?.let { return showAfterConnect(it, place.location, newTab) }
        if (newTab) openTab(place.location) else navigate(place.location)
    }

    private fun goBack() = step { tabs.back(it) }

    private fun goForward() = step { tabs.forward(it) }

    private fun step(move: (Long) -> FolderTabs) {
        val tab = currentTab ?: return
        val next = move(tab.id)
        if (next == tabs) return
        paneFor(tab.id).search = null
        tabs = next
        load(tab.id)
        saveSession()
    }

    private fun goUp() {
        val tab = currentTab ?: return
        val parent = Navigation.parentOf(tab.location, roots) ?: return
        val from = tab.location.folderPath
        navigate(parent)
        from?.let { paneFor(tab.id).pendingSelect = listOf(it) }
    }

    fun canGoUp(): Boolean = currentTab?.let { Navigation.parentOf(it.location, roots) } != null

    fun startLocationEdit() {
        isEditingLocation = true
        focusRequests.trySend(FocusTarget.LOCATION)
    }

    fun stopLocationEdit() {
        isEditingLocation = false
        isTyping = false
        focusRequests.trySend(FocusTarget.CONTENT)
    }

    /** A folder goes there; a file opens its folder with the file selected. */
    fun submitLocation(text: String) {
        val path = LocationInput.parse(text, currentFolder ?: home, home) ?: return stopLocationEdit()
        val file = File(path)
        if (file.isDirectory) return navigate(Location.Folder(path))
        if (file.exists()) {
            navigate(Location.Folder(file.parent ?: "/"))
            currentPane?.pendingSelect = listOf(path)
            return
        }
        message(R.string.message_location_not_found, path)
    }

    fun locationText(): String = currentFolder?.let { LocationInput.display(it, home) }.orEmpty()

    // Loading and watching.

    private fun load(tabId: Long) {
        val tab = tabs.tabs.firstOrNull { it.id == tabId } ?: return
        val pane = paneFor(tabId)
        val location = tab.location
        if (pane.location != location) {
            pane.selection = Selection.NONE
            pane.entries = emptyList()
            pane.raw = emptyList()
            pane.reveal = null
            watch(pane, location)
        }
        pane.location = location
        pane.searchJob?.cancel()
        pane.loadJob?.cancel()
        pane.loadJob = viewModelScope.launch {
            pane.isLoading = true
            val (entries, error) = withContext(Dispatchers.IO) { readListing(location) }
            pane.isLoading = false
            pane.error = error
            pane.raw = entries
            applyListing(pane)
        }
    }

    private fun readListing(location: Location): Pair<List<FileEntry>, PaneError?> = try {
        loaders.getValue(location.javaClass)(location) to null
    } catch (_: FileNotFoundException) {
        emptyList<FileEntry>() to PaneError.NOT_FOUND
    } catch (_: IOException) {
        emptyList<FileEntry>() to PaneError.NO_ACCESS
    } catch (_: SecurityException) {
        emptyList<FileEntry>() to PaneError.NO_ACCESS
    }

    private fun watch(pane: PaneState, location: Location) {
        pane.watcher?.stopWatching()
        pane.watcher = location.folderPath?.let { path ->
            FolderWatcher(path) { viewModelScope.launch { scheduleReload(pane) } }.also { it.startWatching() }
        }
    }

    /** Changes come in bursts (a copy writes many files): reload once they settle. */
    private fun scheduleReload(pane: PaneState) {
        if (pane.isSearchActive) return
        pane.reloadJob?.cancel()
        pane.reloadJob = viewModelScope.launch {
            delay(RELOAD_DELAY_MILLIS)
            load(pane.tabId)
        }
    }

    private fun reloadShowing(folders: Set<String>) {
        tabs.tabs.forEach { tab ->
            val path = tab.location.folderPath
            if (path == null || path in folders) scheduleReload(paneFor(tab.id))
        }
    }

    private fun reloadAll() = tabs.tabs.forEach { load(it.id) }

    private fun disposePane(pane: PaneState) {
        pane.watcher?.stopWatching()
        pane.loadJob?.cancel()
        pane.searchJob?.cancel()
        pane.reloadJob?.cancel()
    }

    override fun onCleared() {
        stopFindingServers()
        panes.values.forEach(::disposePane)
        super.onCleared()
    }

    // What a tab shows: its listing, or the search results, sorted.

    private fun applyListing(pane: PaneState) {
        val query = pane.search
        val path = pane.location?.folderPath
        if (query.isNullOrBlank()) return show(pane, pane.raw)
        if (path != null) return searchFolder(pane, path, query)
        show(pane, pane.raw.filter { SearchText.matches(it.name, query) })
    }

    private fun show(pane: PaneState, entries: List<FileEntry>) {
        pane.entries = FileSorter.sort(entries, Columns.fit(view.sort, pane.kind))
        val wanted = pane.pendingSelect.filter { path -> entries.any { it.path == path } }
        if (wanted.isEmpty()) {
            pane.selection = pane.selection.retain(pane.paths)
            return
        }
        pane.pendingSelect = emptyList()
        pane.selection = Selection.NONE.selectOnly(wanted)
        pane.reveal = wanted.first()
    }

    private fun searchFolder(pane: PaneState, path: String, query: String) {
        pane.searchJob?.cancel()
        pane.searchJob = viewModelScope.launch {
            delay(SEARCH_DELAY_MILLIS)
            pane.isSearching = true
            show(pane, emptyList())
            val cancel = CancelToken()
            val found = mutableListOf<FileEntry>()
            try {
                withContext(Dispatchers.IO) {
                    var flushedAt = System.currentTimeMillis()
                    val results = FolderSearch.search(File(path), query, view.searchSubfolders, view.showHidden, cancel)
                    for (entry in results) {
                        ensureActive()
                        found += entry
                        if (found.size >= MAX_RESULTS) break
                        if (System.currentTimeMillis() - flushedAt < FLUSH_MILLIS) continue
                        flushedAt = System.currentTimeMillis()
                        val snapshot = found.toList()
                        withContext(Dispatchers.Main) { show(pane, snapshot) }
                    }
                }
                show(pane, found)
            } finally {
                cancel.cancel()
                pane.isSearching = false
            }
        }
    }

    fun toggleSearch() {
        val pane = currentPane ?: return
        if (pane.search == null) return startSearch("")
        closeSearch()
    }

    fun startSearch(text: String) {
        val pane = currentPane ?: return
        isEditingLocation = false
        pane.search = text
        if (text.isNotBlank()) applyListing(pane)
        focusRequests.trySend(FocusTarget.SEARCH)
    }

    fun setSearchQuery(text: String) {
        val pane = currentPane ?: return
        pane.search = text
        applyListing(pane)
    }

    fun closeSearch() {
        val pane = currentPane ?: return
        pane.searchJob?.cancel()
        pane.search = null
        pane.isSearching = false
        isTyping = false
        applyListing(pane)
        focusRequests.trySend(FocusTarget.CONTENT)
    }

    /** Escape closes the innermost thing: the menu, the location field, the search, then the selection. */
    private val escapeRules: List<Pair<() -> Boolean, () -> Unit>> = listOf(
        { menu != null } to { menu = null },
        { isEditingLocation } to ::stopLocationEdit,
        { currentPane?.search != null } to ::closeSearch,
        { true } to ::clearSelection,
    )

    private fun escape() = escapeRules.first { (applies, _) -> applies() }.second()

    // Selection.

    fun click(path: String, ctrl: Boolean, shift: Boolean) {
        val pane = currentPane ?: return
        pane.selection = pane.selection.click(pane.paths, path, ctrl, shift)
    }

    fun setSelection(selection: Selection) {
        currentPane?.selection = selection
    }

    fun clearSelection() {
        currentPane?.selection = Selection.NONE
    }

    private fun selectAll() {
        val pane = currentPane ?: return
        pane.selection = pane.selection.selectAll(pane.paths)
    }

    fun moveFocus(key: NavKey, extend: Boolean, columns: Int, pageRows: Int) {
        val pane = currentPane ?: return
        val index = pane.selection.focus?.let { pane.paths.indexOf(it) } ?: -1
        val target = GridNavigation.target(index, pane.entries.size, columns, key, pageRows) ?: return
        pane.selection = pane.selection.moveTo(pane.paths, target, extend)
        pane.reveal = pane.paths[target]
    }

    private fun selectedFolder(): String? = currentPane?.selectedEntries?.singleOrNull()?.takeIf { it.isDirectory }?.path

    // Opening.

    fun openEntries(entries: List<FileEntry>, inNewTabs: Boolean = false) {
        if (entries.isEmpty()) return
        if (currentTab?.location == Location.Trash) return message(R.string.message_restore_to_open)
        val (folders, files) = entries.partition { it.isDirectory }
        val single = folders.singleOrNull()
        if (single != null && files.isEmpty() && !inNewTabs) return navigate(Location.Folder(single.path))
        folders.forEach { openTab(Location.Folder(it.path), select = false) }
        files.forEach(::openFile)
    }

    private fun openFile(entry: FileEntry) = activityActions.trySend { activity ->
        if (services.launcher.open(activity, entry)) services.settings.recordUse(entry.path) else requestOpenWith(entry)
    }

    fun requestOpenWith(entry: FileEntry) {
        dialog = FilesDialog.OpenWith(entry, services.launcher.apps(entry))
    }

    fun openWith(entry: FileEntry, app: AppChoice) {
        dialog = null
        activityActions.trySend { activity ->
            if (services.launcher.open(activity, entry, app.component, app.linuxApp)) services.settings.recordUse(entry.path)
        }
    }

    fun share(entries: List<FileEntry>) {
        val files = entries.filterNot { it.isDirectory }
        if (files.isEmpty()) return
        val title = getApplication<Application>().getString(R.string.action_share)
        activityActions.trySend { activity -> services.launcher.share(activity, files, title) }
    }

    // Clipboard and transfers.

    private fun copySelection(mode: ClipMode) {
        val pane = currentPane ?: return
        if (pane.location == Location.Trash) return
        val paths = pane.selectedEntries.map { it.path }
        if (paths.isEmpty()) return
        setClipboard(FileClipboard(mode, paths))
    }

    fun copyEntries(entries: List<FileEntry>, mode: ClipMode) {
        if (entries.isEmpty()) return
        setClipboard(FileClipboard(mode, entries.map { it.path }))
    }

    /** Puts [paths] on the clipboard as text, as the Linux containers see them. */
    fun copyPaths(paths: List<String>) {
        if (paths.isEmpty()) return
        services.clipboard.value = null
        services.systemClipboard.publishText(LinuxPaths.ofAll(paths, roots))
        messages.trySend(UiMessage(plural = R.plurals.message_path_copied, quantity = paths.size))
    }

    fun canPaste(): Boolean = services.clipboard.value != null && currentFolder != null

    fun paste(targetDir: String?) {
        val clip = services.clipboard.value ?: return
        val dir = targetDir ?: return
        if (startTransfer(clip.toRequest(dir)) && clip.mode == ClipMode.CUT) setClipboard(null)
    }

    private fun setClipboard(clip: FileClipboard?) {
        services.clipboard.value = clip
        services.systemClipboard.publish(clip)
    }

    /** A window got the focus: files copied or cut on the desktop (or another app) paste here. */
    fun syncClipboard() {
        services.clipboard.value = services.systemClipboard.sync(services.clipboard.value)
    }

    private fun startTransfer(request: TransferRequest): Boolean {
        val check = TransferRules.check(request)
        if (check == TransferCheck.INTO_ITSELF) message(R.string.message_into_itself)
        if (check != TransferCheck.OK) return false
        val kind = TRANSFER_JOBS.getValue(request.kind)
        val copyWord = getApplication<Application>().getString(R.string.copy_word)
        services.jobs.start(kind, request.sources.size, Paths.name(request.targetDir), windowId, operations.transfer(request, copyWord))
        return true
    }

    /**
     * Drag and drop: our items, and other apps' items that name a file of the volumes (the desktop's,
     * the media store's), move or copy ([DropPolicy]); other apps' content is copied in.
     */
    fun drop(uris: List<Uri>, targetDir: String) {
        val paths = uris.associateWith(::pathOfDropped)
        val local = paths.values.filterNotNull()
        val foreign = paths.filterValues { it == null }.keys.toList()
        if (local.isNotEmpty()) {
            DropPolicy.kindFor(local, targetDir, roots)?.let { startTransfer(TransferRequest(it, local, targetDir)) }
        }
        if (foreign.isEmpty()) return
        val resolver = getApplication<Application>().contentResolver
        services.jobs.start(JobKind.IMPORT, foreign.size, Paths.name(targetDir), windowId, operations.import(resolver, foreign, targetDir))
    }

    fun dropToTrash(uris: List<Uri>) {
        trash(uris.mapNotNull(::pathOfDropped))
    }

    private fun pathOfDropped(uri: Uri): String? = services.pathOfUri(uri)

    // Trash and delete.

    private fun trashSelection() {
        val pane = currentPane ?: return
        if (pane.location == Location.Trash) return requestDeleteSelection()
        trash(pane.selectedEntries.map { it.path })
    }

    fun trash(paths: List<String>) {
        if (paths.isEmpty()) return
        services.jobs.start(JobKind.TRASH, paths.size, null, windowId, operations.trash(paths))
    }

    private fun requestDeleteSelection() = requestDelete(currentPane?.selectedEntries.orEmpty())

    fun requestDelete(entries: List<FileEntry>) {
        if (entries.isEmpty()) return
        dialog = FilesDialog.ConfirmDelete(entries.map { it.path }, entries.first().name)
    }

    fun delete(paths: List<String>) {
        dialog = null
        services.jobs.start(JobKind.DELETE, paths.size, null, windowId, operations.delete(paths))
    }

    fun restore(entries: List<FileEntry>) {
        if (entries.isEmpty()) return
        services.jobs.start(JobKind.RESTORE, entries.size, null, windowId, operations.restore(entries.map { it.path }))
    }

    fun requestEmptyTrash() {
        dialog = FilesDialog.ConfirmEmptyTrash
    }

    fun emptyTrash() {
        dialog = null
        services.jobs.start(JobKind.EMPTY_TRASH, 0, null, windowId, operations.emptyTrash())
    }

    // Names: rename, new folder, compress.

    private fun requestRename() {
        val entry = currentPane?.selectedEntries?.singleOrNull() ?: return
        if (currentTab?.location == Location.Trash) return
        dialog = FilesDialog.Rename(entry)
    }

    fun requestRename(entry: FileEntry) {
        dialog = FilesDialog.Rename(entry)
    }

    fun checkName(dir: String, name: String, current: String? = null): NameProblem? =
        NameRules.check(name, { taken -> !taken.equals(current, ignoreCase = true) && File(dir, taken).exists() }, current)

    fun rename(entry: FileEntry, name: String) {
        dialog = null
        if (name == entry.name) return
        val target = Paths.child(entry.parent, name)
        viewModelScope.launch {
            val isDone = withContext(Dispatchers.IO) { File(entry.path).renameTo(File(target)) }
            if (!isDone) return@launch message(R.string.message_rename_failed, entry.name)
            afterLocalChange(UndoStep.Renamed(entry.path, target), listOf(target), entry.parent)
        }
    }

    private fun requestNewFolder() {
        val dir = currentFolder ?: return
        val word = getApplication<Application>().getString(R.string.new_folder_name)
        dialog = FilesDialog.NewFolder(dir, ConflictNames.keepBoth(word, true) { File(dir, it).exists() })
    }

    fun createFolder(dir: String, name: String) {
        dialog = null
        val path = Paths.child(dir, name)
        viewModelScope.launch {
            val isDone = withContext(Dispatchers.IO) { File(path).mkdir() }
            if (!isDone) return@launch message(R.string.message_new_folder_failed)
            afterLocalChange(UndoStep.Created(listOf(path)), listOf(path), dir)
        }
    }

    fun requestCompress(entries: List<FileEntry>) {
        val dir = currentFolder ?: entries.firstOrNull()?.parent ?: return
        val paths = entries.map { it.path }
        val name = ZipArchives.archiveName(paths, getApplication<Application>().getString(R.string.archive_name))
        dialog = FilesDialog.Compress(paths, dir, ConflictNames.keepBoth(name, false) { File(dir, it).exists() })
    }

    fun compress(paths: List<String>, dir: String, name: String) {
        dialog = null
        val target = Paths.child(dir, if (FileTypes.isExtractable(name)) name else "$name.zip")
        services.jobs.start(JobKind.COMPRESS, paths.size, Paths.name(target), windowId, operations.compress(paths, target))
    }

    fun extract(entries: List<FileEntry>) = entries.filter { FileTypes.isExtractable(it.name) }.forEach { entry ->
        services.jobs.start(JobKind.EXTRACT, 1, entry.name, windowId, operations.extract(entry.path))
    }

    private suspend fun afterLocalChange(step: UndoStep, select: List<String>, folder: String) {
        services.undo.value = services.undo.value.push(step)
        tabs.tabs.map { paneFor(it.id) }.filter { it.location?.folderPath == folder }.forEach { it.pendingSelect = select }
        services.changes.emit(setOf(folder))
    }

    // Undo.

    private fun undo() {
        val (step, rest) = services.undo.value.pop() ?: return message(R.string.message_nothing_to_undo)
        services.undo.value = rest
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { UndoRunner(services.trashCans()).undo(step) }
            currentPane?.pendingSelect = outcome.paths
            services.changes.emit((outcome.paths + step.touchedPaths).mapNotNull(Paths::parent).toSet())
            if (outcome.errors.isNotEmpty()) message(R.string.message_undo_failed)
        }
    }

    // Properties, bookmarks, volumes, view.

    private fun showProperties() {
        val pane = currentPane ?: return
        val selected = pane.selectedEntries
        val entries = selected.ifEmpty { listOfNotNull(currentFolder?.let { DirectoryLister.entryFor(File(it)) }) }
        if (entries.isNotEmpty()) dialog = FilesDialog.Properties(entries)
    }

    fun showProperties(entries: List<FileEntry>) {
        if (entries.isNotEmpty()) dialog = FilesDialog.Properties(entries)
    }

    fun showFolderProperties(path: String) {
        dialog = FilesDialog.Properties(listOf(DirectoryLister.entryFor(File(path))))
    }

    fun toggleBookmark(path: String) = services.settings.updateBookmarks { if (it.has(path)) it.remove(path) else it.add(path) }

    fun renameBookmark(path: String, label: String) {
        dialog = null
        services.settings.updateBookmarks { it.rename(path, label) }
    }

    fun moveBookmark(path: String, toIndex: Int) = services.settings.updateBookmarks { it.move(path, toIndex) }

    fun eject(root: StorageRoot) {
        val onVolume = tabs.tabs.filter { tab -> tab.location.folderPath?.let { Paths.isInside(it, root.path) } == true }
        onVolume.forEach { tab -> tabs = tabs.navigate(tab.id, Location.Folder(home)) }
        onVolume.forEach { load(it.id) }
        viewModelScope.launch {
            val isDone = withContext(Dispatchers.IO) { services.storage.eject(root) }
            message(EJECT_MESSAGES.getValue(isDone to root.isDiskMount), root.label)
        }
    }

    fun setViewMode(mode: ViewMode) = services.settings.updateView { it.copy(viewMode = mode) }

    fun sortBy(field: SortField) = services.settings.updateView { it.copy(sort = it.sort.toggle(field)) }

    fun setSortDescending(descending: Boolean) = services.settings.updateView { it.copy(sort = it.sort.copy(descending = descending)) }

    fun setSortField(field: SortField) = services.settings.updateView { it.copy(sort = it.sort.copy(field = field)) }

    fun setSidebarWidth(width: Int) = services.settings.updateView { it.copy(sidebarWidth = width) }

    fun setSearchSubfolders(isOn: Boolean) = services.settings.updateView { it.copy(searchSubfolders = isOn) }

    fun openMenu(target: MenuTarget, position: IntOffset) {
        menu = ContextMenuRequest(target, position)
    }

    // Network shares: saved connections that are mounted as the folder ~/mnt/<name>.

    val shareConnections: List<ShareConnection> get() = services.shares.repository.connections.value

    /** Servers found by the search of the "Find servers" dialog. */
    var foundServers by mutableStateOf<List<FoundServer>>(emptyList())
        private set
    var nfsExports by mutableStateOf<List<String>>(emptyList())
        private set
    private var finder: ServerFinder? = null

    fun newShareId(): String = services.shares.repository.newId()

    fun hasShareSecret(connection: ShareConnection): Boolean = services.shares.repository.hasPassword(connection.id)

    fun checkShare(draft: ShareConnection): ShareProblem? = ShareRules.check(draft, shareConnections)

    /** [password] null keeps the saved one. */
    fun saveShare(connection: ShareConnection, password: String?, connectNow: Boolean) {
        dialog = null
        services.shares.repository.save(connection, password)
        if (connectNow) openShare(connection)
    }

    fun requestForgetShare(connection: ShareConnection) {
        dialog = FilesDialog.ConfirmForgetShare(connection)
    }

    fun forgetShare(connection: ShareConnection) {
        dialog = null
        viewModelScope.launch(Dispatchers.IO) {
            if (connection.id in services.shares.mounted.value) services.shares.disconnect(connection)
            services.offline.removeConnection(connection.id)
            services.shares.repository.remove(connection.id)
        }
    }

    // Cloud accounts: the sign in, pinned folders inside shares, and offline folders.

    /** The browser sign in of Nextcloud and ownCloud (login flow v2). */
    val cloudLogin = CloudLogin(viewModelScope) { url ->
        activityActions.trySend { activity -> runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
    }

    /** The Google account chosen in the form; the form takes it and clears it. */
    var chosenGoogleAccount by mutableStateOf<String?>(null)

    /** A service shows in the connection form when its sign in is set up on this system. */
    fun isAvailable(protocol: ShareProtocol): Boolean = when {
        protocol.isGoogle -> DriveTokens.isAvailable(getApplication())
        protocol.isOAuth -> OAuthProvider.isAvailable(getApplication(), protocol)
        else -> true
    }

    fun signInWithBrowser(protocol: ShareProtocol) {
        OAuthProvider.of(protocol)?.let { cloudLogin.start(getApplication(), it) }
    }

    fun chooseGoogleAccount() {
        activityActions.trySend { activity -> DriveTokens.signIn(activity) { account -> viewModelScope.launch { chosenGoogleAccount = account } } }
    }

    /** The saved connection a path under ~/mnt belongs to, when its folder can be kept offline (not SMB or NFS). */
    private fun shareOfPath(path: String): ShareConnection? {
        val root = StorageRoots.primary(roots)?.path ?: return null
        val folder = ShareMounts.shareFolderOf(path, root) ?: return null
        return shareConnections.firstOrNull { ShareMounts.pathFor(root, it) == folder && !it.protocol.isKernelMount }
    }

    fun canKeepOffline(path: String): Boolean = shareOfPath(path) != null

    fun isOffline(path: String): Boolean = offlineFolderOf(path) != null

    private fun offlineFolderOf(path: String): OfflineFolder? {
        val share = shareOfPath(path) ?: return null
        val root = StorageRoots.primary(roots)?.path ?: return null
        return services.offline.folders.value.find(share.id, OfflinePaths.remoteOf(path, ShareMounts.pathFor(root, share)))
    }

    fun toggleOffline(path: String) {
        val share = shareOfPath(path) ?: return
        val root = StorageRoots.primary(roots)?.path ?: return
        offlineFolderOf(path)?.let { return services.offline.remove(it.id) }
        services.offline.add(share, OfflinePaths.remoteOf(path, ShareMounts.pathFor(root, share)), onlyWhileCharging = false)
        message(R.string.message_offline_started, Paths.name(path))
    }

    fun syncOffline(folder: OfflineFolder) = services.offline.syncNow(folder.id)

    fun stopOffline(folder: OfflineFolder) = services.offline.remove(folder.id)

    fun setOfflineWhileCharging(folder: OfflineFolder, value: Boolean) = services.offline.setOnlyWhileCharging(folder.id, value)

    /** A phone or camera on USB opens in DocumentsUI (it is not a folder this app can list). */
    fun openMtpDevice(device: MtpDevice) {
        if (!services.mtp.open(device)) message(R.string.message_mtp_open_failed, device.name)
    }

    /** Connects when needed, then shows the share's folder. */
    fun openShare(connection: ShareConnection, newTab: Boolean = false) {
        val root = StorageRoots.primary(roots)?.path ?: return
        showAfterConnect(connection, Location.Folder(ShareMounts.pathFor(root, connection)), newTab)
    }

    private fun showAfterConnect(connection: ShareConnection, location: Location, newTab: Boolean) {
        val show = { if (newTab) openTab(location) else navigate(location) }
        if (connection.id in services.shares.mounted.value) return show()
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { services.shares.connect(connection) }
            if (result == ShareResult.Mounted) show() else reportShare(result, connection)
        }
    }

    fun connectShare(connection: ShareConnection) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { services.shares.connect(connection) }
            reportShare(result, connection)
        }
    }

    fun disconnectShare(connection: ShareConnection) {
        val root = StorageRoots.primary(roots)?.path
        val folder = root?.let { ShareMounts.pathFor(it, connection) }
        tabs.tabs.filter { tab -> folder != null && tab.location.folderPath?.let { Paths.isInside(it, folder) } == true }.forEach { tab ->
            tabs = tabs.navigate(tab.id, Location.Folder(home))
            load(tab.id)
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { services.shares.disconnect(connection) }
            if (result != ShareResult.Mounted) reportShare(result, connection)
        }
    }

    private fun reportShare(result: ShareResult, connection: ShareConnection) {
        val failure = (result as? ShareResult.Failed)?.failure ?: return
        message(SHARE_FAILURES.getValue(failure), connection.name)
    }

    fun startFindingServers() {
        stopFindingServers()
        foundServers = emptyList()
        finder = ServerFinder(getApplication()) { found -> viewModelScope.launch { foundServers = found } }.also { it.start() }
    }

    fun stopFindingServers() {
        finder?.stop()
        finder = null
    }

    fun findNfsExports(host: String) {
        nfsExports = emptyList()
        viewModelScope.launch { nfsExports = withContext(Dispatchers.IO) { NfsExports.list(host.trim()) } }
    }

    // Results of operations.

    private fun onJobFinished(event: JobFinished) {
        if (event.window != windowId) return
        val outcome = event.outcome
        if (outcome.select.isNotEmpty()) {
            val folder = outcome.select.firstNotNullOfOrNull(Paths::parent)
            tabs.tabs.map { paneFor(it.id) }.filter { it.location?.folderPath == folder }.forEach { it.pendingSelect = outcome.select }
        }
        if (outcome.errors.isEmpty()) return
        if (event.kind == JobKind.TRASH) {
            dialog = FilesDialog.TrashFailed(outcome.errors.map { it.path })
            return
        }
        messages.trySend(UiMessage(plural = R.plurals.message_job_errors, quantity = outcome.errors.size))
    }

    private fun message(text: Int, vararg args: Any) {
        messages.trySend(UiMessage(text, args.toList()))
    }

    private companion object {
        val WINDOW_IDS = AtomicInteger()
        val TAB_DRAGS = AtomicLong()
        val TAKEN_TAB_DRAG = AtomicLong(-1L)
        const val RELOAD_DELAY_MILLIS = 300L
        val DRAG_RELOAD_DELAYS_MILLIS = listOf(400L, 1200L)
        const val SEARCH_DELAY_MILLIS = 150L
        const val FLUSH_MILLIS = 250L
        const val MAX_RESULTS = 5_000
        val TRANSFER_JOBS = mapOf(TransferKind.COPY to JobKind.COPY, TransferKind.MOVE to JobKind.MOVE)
    }
}
