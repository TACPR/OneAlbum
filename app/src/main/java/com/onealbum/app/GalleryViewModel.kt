package com.onealbum.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import com.onealbum.app.auth.OneDriveAuth
import com.onealbum.app.backup.BackupRecord
import com.onealbum.app.backup.BackupStatus
import com.onealbum.app.backup.BackupStore
import com.onealbum.app.backup.CloudMedia
import com.onealbum.app.data.Album
import com.onealbum.app.data.DeviceFolder
import com.onealbum.app.data.FolderPreferences
import com.onealbum.app.data.GalleryItem
import com.onealbum.app.data.LibraryStore
import com.onealbum.app.data.MediaRepository
import com.onealbum.app.data.OfflineCloudLibrary
import com.onealbum.app.data.OfflineCloudMedia
import com.onealbum.app.data.OfflineDownloadQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class GalleryState(
    val loading: Boolean = true,
    val items: List<GalleryItem> = emptyList(),
    val albums: List<Album> = emptyList(),
    val selectedKeys: Set<String> = emptySet(),
    val hiddenFolderKeys: Set<String> = emptySet(),
    val deviceFolders: List<DeviceFolder> = emptyList(),
    val backupStatuses: Map<String, BackupRecord> = emptyMap(),
    val error: String? = null
) {
    val library: List<GalleryItem>
        get() = items.filter {
            it.trashedAt == null && !it.archived && it.media.folderKey !in hiddenFolderKeys
        }
    val favorites: List<GalleryItem> get() = items.filter { it.favorite && it.trashedAt == null }
    val archive: List<GalleryItem> get() = items.filter { it.archived && it.trashedAt == null }
    val trash: List<GalleryItem> get() = items.filter { it.trashedAt != null }
}

class GalleryViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = MediaRepository(application)
    private val store = LibraryStore(application)
    private val folderPreferences = FolderPreferences(application)
    private val backupStore = BackupStore(application)
    private val auth = OneDriveAuth(application)
    private val offlineLibrary = OfflineCloudLibrary(application)
    private val offlineQueue = OfflineDownloadQueue(application)
    private var offlineObserver: Job? = null
    private val mutableState = MutableStateFlow(GalleryState())
    val state: StateFlow<GalleryState> = mutableState.asStateFlow()
    private val downloadState = MutableStateFlow<CloudDownload?>(null)
    internal val cloudDownload = downloadState.asStateFlow()
    private val offlineState = MutableStateFlow<Pair<String, List<OfflineCloudMedia>>?>(null)
    internal val offlineItems = offlineState.asStateFlow()

    init { load() }

    fun load() {
        viewModelScope.launch {
            val previous = mutableState.value
            mutableState.value = previous.copy(loading = true, error = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val items = store.decorate(repository.loadAll())
                    val albums = store.albums()
                    val records = accountBackupRecords()
                    val folders = buildFolders(items, records)
                    LoadResult(items, albums, records, folders, folderPreferences.hiddenFolderKeys)
                }
            }
            mutableState.value = result.fold(
                onSuccess = { loaded ->
                    GalleryState(
                        loading = false,
                        items = loaded.items,
                        albums = loaded.albums,
                        selectedKeys = previous.selectedKeys.intersect(loaded.items.map { it.key }.toSet()),
                        hiddenFolderKeys = loaded.hiddenFolderKeys,
                        deviceFolders = loaded.folders,
                        backupStatuses = loaded.records
                    )
                },
                onFailure = { previous.copy(loading = false, error = it.message ?: getApplication<Application>().getString(R.string.gallery_load_library_failed)) }
            )
        }
    }

    fun toggleSelection(key: String) {
        val selected = mutableState.value.selectedKeys.toMutableSet()
        if (!selected.add(key)) selected.remove(key)
        mutableState.value = mutableState.value.copy(selectedKeys = selected)
    }

    fun clearSelection() { mutableState.value = mutableState.value.copy(selectedKeys = emptySet()) }

    fun favorite(keys: Collection<String>, value: Boolean) = mutate { store.setFavorite(keys, value) }
    fun archive(keys: Collection<String>, value: Boolean) = mutate { store.setArchived(keys, value) }
    fun trash(keys: Collection<String>) = mutate { store.moveToTrash(keys) }
    fun restore(keys: Collection<String>) = mutate { store.restore(keys) }

    fun createAlbum(name: String, keys: Collection<String> = emptyList()) = mutate {
        require(name.isNotBlank()) { getApplication<Application>().getString(R.string.gallery_album_blank) }
        val id = store.createAlbum(name)
        if (keys.isNotEmpty()) store.addToAlbum(id, keys)
    }

    fun addToAlbum(albumId: Long, keys: Collection<String>) = mutate { store.addToAlbum(albumId, keys) }
    fun removeFromAlbum(albumId: Long, keys: Collection<String>) = mutate { store.removeFromAlbum(albumId, keys) }
    fun deleteAlbum(albumId: Long) = mutate { store.deleteAlbum(albumId) }

    fun setFolderVisible(folderKey: String, visible: Boolean) {
        folderPreferences.setVisible(folderKey, visible)
        load()
    }

    fun setFolderBackupEnabled(folderKey: String, enabled: Boolean) {
        folderPreferences.setBackupEnabled(folderKey, enabled)
        load()
    }

    fun setAllFoldersVisible(visible: Boolean) {
        folderPreferences.setAllVisible(mutableState.value.deviceFolders.map { it.key }, visible)
        load()
    }

    fun setAllFoldersBackupEnabled(enabled: Boolean) {
        folderPreferences.setAllBackupEnabled(mutableState.value.deviceFolders.map { it.key }, enabled)
        load()
    }

    fun refreshBackupStatuses() {
        viewModelScope.launch {
            val records = withContext(Dispatchers.IO) { accountBackupRecords() }
            val current = mutableState.value
            mutableState.value = current.copy(
                backupStatuses = records,
                deviceFolders = buildFolders(current.items, records)
            )
        }
    }

    private suspend fun accountBackupRecords(): Map<String, BackupRecord> {
        val accountId = try {
            auth.signedInId()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        return accountId?.let(backupStore::records).orEmpty()
    }

    internal fun loadOfflineItems(accountId: String) {
        viewModelScope.launch {
            try {
                val items = withContext(Dispatchers.IO) { offlineLibrary.list(accountId) }
                if (auth.signedInId() == accountId) offlineState.value = accountId to items
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (offlineState.value?.first == accountId) offlineState.value = null
            }
        }
    }

    internal fun observeOfflineDownloads(accountId: String?) {
        offlineObserver?.cancel()
        downloadState.value = null
        if (accountId == null) return
        offlineObserver = viewModelScope.launch {
            var completedKeys = emptySet<String>()
            offlineQueue.observe(accountId).collect { tasks ->
                val complete = tasks.filter { it.state == WorkInfo.State.SUCCEEDED }.map { it.key }.toSet()
                if (complete != completedKeys) {
                    completedKeys = complete
                    loadOfflineItems(accountId)
                }
                val failed = tasks.filter { it.state == WorkInfo.State.FAILED || it.state == WorkInfo.State.CANCELLED }
                downloadState.value = if (tasks.isEmpty()) null else CloudDownload(
                    accountId, tasks.size, tasks.count { it.state.isFinished },
                    failed.map { it.itemId }.toSet(), tasks.any { !it.state.isFinished },
                    failed.firstNotNullOfOrNull { it.error }
                )
            }
        }
    }

    internal fun downloadCloudItems(accountId: String, items: List<CloudMedia>, onFailed: () -> Unit) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            try {
                check(auth.signedInId() == accountId)
                offlineQueue.enqueue(accountId, items)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onFailed()
            }
        }
    }

    private fun mutate(block: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { block() } }
                .onFailure { mutableState.value = mutableState.value.copy(error = it.message) }
            clearSelection()
            load()
        }
    }

    private fun buildFolders(
        items: List<GalleryItem>,
        records: Map<String, BackupRecord>
    ): List<DeviceFolder> = items
        .filter { it.trashedAt == null }
        .groupBy { it.media.folderKey }
        .map { (key, folderItems) ->
            val first = folderItems.first().media
            DeviceFolder(
                key = key,
                name = first.bucketName.ifBlank {
                    first.relativePath.trimEnd('/').substringAfterLast('/').ifBlank { getApplication<Application>().getString(R.string.gallery_other) }
                },
                path = first.relativePath.ifBlank { first.bucketName.ifBlank { getApplication<Application>().getString(R.string.gallery_other) } },
                volumeName = first.volumeName,
                itemCount = folderItems.size,
                cover = first,
                visible = folderPreferences.isVisible(key),
                backupEnabled = folderPreferences.isBackupEnabled(key),
                backedUpCount = folderItems.count { item ->
                    records[item.key]?.let {
                        it.status == BackupStatus.BACKED_UP &&
                            it.modifiedSeconds == item.media.dateModifiedSeconds
                    } == true
                }
            )
        }
        .sortedWith(compareByDescending<DeviceFolder> { it.itemCount }.thenBy { it.name.lowercase() })

    private data class LoadResult(
        val items: List<GalleryItem>,
        val albums: List<Album>,
        val records: Map<String, BackupRecord>,
        val folders: List<DeviceFolder>,
        val hiddenFolderKeys: Set<String>
    )
}

internal data class CloudDownload(
    val accountId: String,
    val total: Int,
    val completed: Int,
    val failedIds: Set<String>,
    val running: Boolean,
    val lastFailure: String? = null
)
