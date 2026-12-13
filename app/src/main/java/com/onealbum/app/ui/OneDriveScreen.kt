package com.onealbum.app.ui

import android.app.Activity
import android.net.Uri
import android.text.format.Formatter
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.os.ConfigurationCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.work.WorkInfo
import androidx.work.WorkManager
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.onealbum.app.GalleryViewModel
import com.onealbum.app.R
import com.onealbum.app.auth.OneDriveAuth
import com.onealbum.app.backup.BackupPreferences
import com.onealbum.app.backup.BackupScheduler
import com.onealbum.app.backup.BackupStatus
import com.onealbum.app.backup.BackupStore
import com.onealbum.app.backup.CloudMedia
import com.onealbum.app.backup.DriveQuota
import com.onealbum.app.backup.GraphClient
import com.onealbum.app.backup.backupDeviceId
import com.onealbum.app.data.CloudPreviewSource
import com.onealbum.app.data.GalleryItem
import com.onealbum.app.data.TimelineEntry
import com.onealbum.app.data.buildCloudTimeline
import com.onealbum.app.data.timelineDate
import com.onealbum.app.ui.components.MediaTile
import java.io.File
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun OneDriveScreen(
    activity: Activity,
    vm: GalleryViewModel,
    modifier: Modifier = Modifier,
    onOpenLocal: (GalleryItem, List<GalleryItem>) -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val state by vm.state.collectAsStateWithLifecycle()
    val download by vm.cloudDownload.collectAsStateWithLifecycle()
    val savedMedia by vm.offlineItems.collectAsStateWithLifecycle()
    val auth = remember { OneDriveAuth(context) }
    val previewSource = remember(auth) { CloudPreviewSource(auth) }
    val prefs = remember { BackupPreferences(context) }
    val scope = rememberCoroutineScope()
    var account by remember { mutableStateOf<String?>(null) }
    var accountId by remember { mutableStateOf<String?>(null) }
    var localDeviceId by remember { mutableStateOf<String?>(null) }
    var enabled by remember { mutableStateOf(prefs.enabled) }
    var wifiOnly by remember { mutableStateOf(prefs.wifiOnly) }
    var cloudItems by remember(accountId) { mutableStateOf<List<CloudMedia>>(emptyList()) }
    var quota by remember(accountId) { mutableStateOf<DriveQuota?>(null) }
    var uploadedCount by remember(accountId) { mutableLongStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var signingIn by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var galleryError by remember(accountId) { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var selectedCloud by remember(accountId) { mutableStateOf<CloudMedia?>(null) }
    var offlineOnly by remember(accountId) { mutableStateOf(false) }
    var combined by remember(accountId) { mutableStateOf(false) }
    var showRegistry by remember(accountId) { mutableStateOf(false) }
    var selectedCollection by remember(accountId) { mutableStateOf<CloudRegistryCollection?>(null) }
    var pendingDownload by remember(accountId) { mutableStateOf<List<CloudMedia>?>(null) }
    var showBackupStatuses by remember { mutableStateOf(false) }
    var showBackupSettings by remember { mutableStateOf(false) }
    val accountDownload = download?.takeIf { it.accountId == accountId }
    val downloading = accountDownload?.running == true
    val offlineFiles = remember(savedMedia, accountId) {
        savedMedia?.takeIf { it.first == accountId }?.second.orEmpty().associateBy { it.item.id }
    }
    val workInfos by WorkManager.getInstance(context)
        .getWorkInfosForUniqueWorkLiveData(BackupScheduler.MANUAL_NAME)
        .observeAsState(emptyList())
    val running = workInfos.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
    val progress = workInfos.firstOrNull { it.state == WorkInfo.State.RUNNING }?.progress

    LaunchedEffect(Unit) {
        if (auth.isConfigured()) {
            try {
                accountId = auth.signedInId()
                account = auth.signedInName()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                message = resources.getString(R.string.cloud_account_error)
            }
        }
    }
    LaunchedEffect(accountId, refreshKey, running) {
        val accountKey = accountId ?: return@LaunchedEffect
        loading = true
        var indexClient: GraphClient? = null
        val destination = prefs.destination(accountKey)
        try {
            val (items, deviceId, count) = withTimeout(90_000) {
                withContext(Dispatchers.IO) {
                    val session = auth.session()
                    check(session.accountId == accountKey)
                    val graph = GraphClient(context, session.accessToken, session.accountId)
                    indexClient = graph
                    val cached = graph.readCloudIndex(destination)
                    val media = cached ?: graph.listCloudMedia(destination)
                    val count = BackupStore(context).use { it.count(accountKey) }
                    val device = backupDeviceId(context)
                    check(auth.signedInId() == accountKey)
                    CloudGalleryResult(media, device, count)
                }
            }
            cloudItems = items
            localDeviceId = deviceId
            uploadedCount = count
            vm.refreshBackupStatuses()
            galleryError = null
        } catch (_: TimeoutCancellationException) {
            galleryError = resources.getString(R.string.cloud_gallery_timeout)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            if (runCatching { auth.signedInId() }.getOrNull()?.let { it != accountKey } == true) {
                account = null
                accountId = null
                cloudItems = emptyList()
            }
            galleryError = resources.getString(R.string.cloud_gallery_error)
        } finally {
            loading = false
        }
        val graph = indexClient ?: return@LaunchedEffect
        launch {
            val currentQuota = withContext(Dispatchers.IO) { runCatching { graph.quota() }.getOrNull() }
            if (runCatching { auth.signedInId() }.getOrNull() == accountKey) quota = currentQuota
        }
        try {
            val updated = withTimeoutOrNull(600_000) { graph.refreshCloudIndex(destination) }
            if (updated == null) Log.w("OneAlbumDelta", "Index refresh timed out")
            else if (auth.signedInId() == accountKey) {
                cloudItems = updated
                galleryError = null
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("OneAlbumDelta", "Index refresh failed (${error.javaClass.simpleName})")
        }
    }
    LaunchedEffect(accountId) {
        vm.observeOfflineDownloads(accountId)
        accountId?.let(vm::loadOfflineItems)
    }

    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("OneDrive", style = MaterialTheme.typography.headlineMedium)
                Text(account ?: stringResource(R.string.cloud_disconnected), style = MaterialTheme.typography.bodySmall)
            }
            IconButton(enabled = accountId != null && !loading, onClick = { refreshKey++ }) {
                Icon(Icons.Default.Refresh, stringResource(R.string.cloud_refresh))
            }
        }
        (message ?: galleryError)?.let {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(it, modifier = Modifier.padding(12.dp))
            }
        }
        if (!auth.isConfigured()) {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.cloud_configure), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
            }
        } else if (accountId == null) {
            SignInPanel(signingIn) {
                signingIn = true
                message = resources.getString(R.string.cloud_starting_signin)
                scope.launch {
                    runCatching { auth.signIn(activity) }
                        .onSuccess {
                            account = it.account.username
                            accountId = it.account.id
                            message = resources.getString(R.string.cloud_signed_in)
                        }
                        .onFailure { message = resources.getString(R.string.cloud_signin_failed, auth.errorMessage(it)) }
                    signingIn = false
                }
            }
        } else {
            val backingUp = state.backupStatuses.values.count { it.status == BackupStatus.BACKING_UP }
            val notBackedUp = state.items.count { item ->
                val record = state.backupStatuses[item.key]
                record == null || record.status != BackupStatus.BACKED_UP ||
                    record.modifiedSeconds != item.media.dateModifiedSeconds
            }
            TextButton(onClick = { showBackupSettings = !showBackupSettings }) {
                Text(if (showBackupSettings) stringResource(R.string.cloud_hide_settings) else stringResource(R.string.cloud_settings))
            }
            if (showBackupSettings) BackupSummary(
                enabled = enabled,
                wifiOnly = wifiOnly,
                uploaded = uploadedCount,
                backingUp = backingUp,
                notBackedUp = notBackedUp,
                remoteCount = cloudItems.size,
                quota = quota,
                running = running,
                progressText = progress?.getString("current"),
                destinationPath = localDeviceId?.let { "${BackupPreferences.DEFAULT_PATH}/$it" }
                    ?: BackupPreferences.DEFAULT_PATH,
                onStatuses = { showBackupStatuses = true },
                onEnabled = { enabled = it; prefs.enabled = it; BackupScheduler.reconcile(context) },
                onWifiOnly = { wifiOnly = it; prefs.wifiOnly = it; BackupScheduler.reconcile(context) },
                onRun = { BackupScheduler.runNow(context); message = resources.getString(R.string.cloud_backup_queued) }
            )
            LocalCleanup(state, accountId, vm::load) { message = it }
            accountDownload?.let { task ->
                val failureDetail = task.lastFailure?.let { context.localizedCloudError(it) }
                val downloadResult = stringResource(R.string.cloud_download_result, task.total - task.failedIds.size, task.failedIds.size)
                val retry = cloudItems.filter { it.id in task.failedIds }
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (task.running) stringResource(R.string.cloud_download_progress, task.completed, task.total)
                        else buildString {
                            append(downloadResult)
                            failureDetail?.let { append("\n").append(it) }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    if (!task.running && retry.isNotEmpty()) {
                        TextButton(onClick = { pendingDownload = retry }) { Text(stringResource(R.string.cloud_retry_failed)) }
                    }
                }
            }
            Row {
                TextButton(onClick = {
                    offlineOnly = !offlineOnly
                    combined = false
                    selectedCloud = null
                }) {
                    Text(if (offlineOnly) stringResource(R.string.cloud_cloud_gallery) else stringResource(R.string.cloud_offline_originals, offlineFiles.size))
                }
                if (!offlineOnly) TextButton(onClick = { combined = !combined }) {
                    Text(if (combined) stringResource(R.string.cloud_browse_devices) else stringResource(R.string.cloud_merged_timeline))
                }
                TextButton(onClick = { showRegistry = true }) { Text(stringResource(R.string.cloud_devices_collections)) }
            }
            val collection = selectedCollection
            if (collection != null && !offlineOnly) {
                TextButton(onClick = { selectedCollection = null }) { Text(stringResource(R.string.cloud_clear_collection, collection.name)) }
            }
            val collectionItems = remember(cloudItems, collection) {
                if (collection == null) cloudItems else cloudItems.filter { it.sourceDeviceId in collection.memberIds }
            }
            if (combined) {
                val library = remember(state.items, state.hiddenFolderKeys, collection, localDeviceId) {
                    if (collection == null || localDeviceId in collection.memberIds) state.library else emptyList()
                }
                val entries = remember(library, state.backupStatuses, collectionItems, accountId) {
                    buildCloudTimeline(library, state.backupStatuses, collectionItems, accountId.orEmpty())
                }
                CombinedTimeline(
                    entries, localDeviceId, accountId.orEmpty(), previewSource,
                    onOpenLocal = { onOpenLocal(it, library) },
                    onOpenCloud = { selectedCloud = it }
                )
            } else {
                CloudGallery(
                    items = if (offlineOnly) offlineFiles.values.map { it.item } else collectionItems,
                    localDeviceId = localDeviceId,
                    preferAllSources = !offlineOnly && collection != null,
                    loading = loading && !offlineOnly,
                    downloading = downloading,
                    offlineOnly = offlineOnly,
                    offlineFiles = offlineFiles.mapValues { it.value.file },
                    accountId = accountId.orEmpty(),
                    previewSource = previewSource,
                    onSelect = { selectedCloud = it },
                    onDownload = { pendingDownload = it }
                )
            }
        }
    }

    val activeAccount = accountId
    if (showRegistry && activeAccount != null) {
        val backedUpDevices = remember(cloudItems) { cloudItems.mapNotNull { it.sourceDeviceId }.toSet() }
        CloudRegistryHost(activeAccount, localDeviceId, backedUpDevices, selectedCollection, onSelect = {
            selectedCollection = it
            if (it != null) {
                offlineOnly = false
                combined = true
            }
        }, onDismiss = { showRegistry = false })
    }

    if (showBackupStatuses) {
        BackupStatusDialog(
            state = state,
            onDismiss = { showBackupStatuses = false },
            onRetry = {
                BackupScheduler.runNow(context)
                message = resources.getString(R.string.cloud_backup_requeued)
            }
        )
    }
    selectedCloud?.let { item ->
        CloudItemDialog(
            item = item,
            localDeviceId = localDeviceId,
            offlineFile = offlineFiles[item.id]?.file?.takeIf { offlineOnly },
            downloadEnabled = !downloading && !offlineOnly,
            accountId = accountId.orEmpty(),
            previewSource = previewSource,
            onDismiss = { selectedCloud = null },
            onDownload = {
                selectedCloud = null
                pendingDownload = listOf(item)
            }
        )
    }
    pendingDownload?.let { items ->
        AlertDialog(
            onDismissRequest = { pendingDownload = null },
            title = { Text(stringResource(R.string.cloud_download_originals)) },
            text = {
                Text(stringResource(R.string.cloud_download_explanation, items.size, Formatter.formatFileSize(context, items.sumOf { it.size })))
            },
            confirmButton = {
                TextButton(enabled = !downloading && accountId != null, onClick = {
                    accountId?.let { vm.downloadCloudItems(it, items) { message = resources.getString(R.string.cloud_download_queue_error) } }
                    pendingDownload = null
                }) { Text(stringResource(R.string.cloud_download)) }
            },
            dismissButton = { TextButton(onClick = { pendingDownload = null }) { Text(stringResource(R.string.cloud_cancel)) } }
        )
    }
}

@Composable
private fun SignInPanel(signingIn: Boolean, onSignIn: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (signingIn) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.cloud_opening_ms))
        } else Button(onClick = onSignIn) { Text(stringResource(R.string.cloud_signin)) }
    }
}

private const val ALL_SOURCES = "all"
private const val LEGACY_SOURCE = "legacy"

private data class CloudGalleryResult(
    val items: List<CloudMedia>,
    val deviceId: String,
    val uploaded: Long
)

@Composable
private fun CloudGallery(
    items: List<CloudMedia>,
    localDeviceId: String?,
    preferAllSources: Boolean,
    loading: Boolean,
    downloading: Boolean,
    offlineOnly: Boolean,
    offlineFiles: Map<String, File>,
    accountId: String,
    previewSource: CloudPreviewSource,
    onSelect: (CloudMedia) -> Unit,
    onDownload: (List<CloudMedia>) -> Unit
) {
    var selectedSource by remember(localDeviceId, offlineOnly, preferAllSources) {
        mutableStateOf(if (offlineOnly || preferAllSources) ALL_SOURCES else localDeviceId ?: ALL_SOURCES)
    }
    var expanded by remember { mutableStateOf(false) }
    var albumExpanded by remember { mutableStateOf(false) }
    var selectedAlbum by remember(selectedSource) { mutableStateOf<Pair<String, String>?>(null) }
    val sources = remember(localDeviceId, items) {
        listOfNotNull(ALL_SOURCES, localDeviceId) + items.map { it.sourceId() }
            .distinct().filter { it != localDeviceId }.sorted()
    }
    val sourceItems = remember(items, selectedSource) {
        if (selectedSource == ALL_SOURCES) items else items.filter { it.sourceId() == selectedSource }
    }
    val albums = remember(sourceItems) {
        sourceItems.mapNotNull { item ->
            val drive = item.driveId.orEmpty()
            val parent = item.parentId.orEmpty()
            if (drive.isBlank() || parent.isBlank() || item.albumPath.isNullOrBlank()) null
            else (drive to parent) to item
        }.groupBy({ it.first }, { it.second })
    }
    val albumItems = albums[selectedAlbum]
    val visible = albumItems ?: sourceItems
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box {
            val label = if (selectedSource == ALL_SOURCES) stringResource(R.string.cloud_all_devices) else sourceLabel(selectedSource, localDeviceId)
            OutlinedButton(onClick = { expanded = true }) { Text(label) }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                for (source in sources) {
                    val option = if (source == ALL_SOURCES) stringResource(R.string.cloud_all_devices) else sourceLabel(source, localDeviceId)
                    DropdownMenuItem(text = { Text(option) }, onClick = {
                        selectedSource = source
                        expanded = false
                    })
                }
            }
        }
        if (!offlineOnly) {
            TextButton(enabled = !loading && !downloading && sourceItems.isNotEmpty(), onClick = { onDownload(sourceItems) }) {
                Text(stringResource(R.string.cloud_download_source))
            }
        }
    }
    if (albums.isNotEmpty()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.weight(1f)) {
                OutlinedButton(onClick = { albumExpanded = true }) {
                    Text(albumItems?.firstOrNull()?.albumPath ?: stringResource(R.string.cloud_all_albums), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DropdownMenu(expanded = albumExpanded, onDismissRequest = { albumExpanded = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.cloud_all_albums)) }, onClick = {
                        selectedAlbum = null
                        albumExpanded = false
                    })
                    for ((key, media) in albums.entries.sortedBy { it.value.first().albumPath }) {
                        val first = media.first()
                        val label = "${first.albumPath} · ${sourceLabel(first.sourceId(), localDeviceId)}"
                        DropdownMenuItem(text = { Text(label) }, onClick = {
                            selectedAlbum = key
                            albumExpanded = false
                        })
                    }
                }
            }
            if (!offlineOnly && albumItems != null) {
                TextButton(enabled = !loading && !downloading, onClick = { onDownload(albumItems) }) {
                    Text(stringResource(R.string.cloud_download_album))
                }
            }
        }
    }
    when {
        loading && items.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        visible.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(if (offlineOnly) stringResource(R.string.cloud_no_offline) else stringResource(R.string.cloud_no_cloud))
        }
        else -> CloudGrid(visible, localDeviceId, offlineFiles.takeIf { offlineOnly }.orEmpty(), accountId, previewSource, onSelect)
    }
}

private fun CloudMedia.sourceId(): String = sourceDeviceId?.lowercase() ?: LEGACY_SOURCE

@Composable
private fun sourceLabel(source: String, localDeviceId: String?): String = when (source) {
    LEGACY_SOURCE -> stringResource(R.string.cloud_legacy)
    localDeviceId -> stringResource(R.string.cloud_this_device)
    else -> stringResource(R.string.cloud_device_named, source.takeLast(8))
}

@Composable
private fun CombinedTimeline(
    entries: List<TimelineEntry>,
    localDeviceId: String?,
    accountId: String,
    previewSource: CloudPreviewSource,
    onOpenLocal: (GalleryItem) -> Unit,
    onOpenCloud: (CloudMedia) -> Unit
) {
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.ROOT
    val dayFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    if (entries.isEmpty()) {
        Text(stringResource(R.string.cloud_no_media), modifier = Modifier.padding(16.dp))
        return
    }
    val groups = remember(entries) {
        val zone = ZoneId.systemDefault()
        entries.groupBy { it.date?.atZone(zone)?.toLocalDate() }
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        for ((day, originals) in groups) {
            item(key = "date:$day", span = { GridItemSpan(maxLineSpan) }) {
                Text(day?.format(dayFormat) ?: stringResource(R.string.cloud_date_unknown), modifier = Modifier.padding(12.dp))
            }
            items(originals, key = { it.key }) { entry ->
                val local = entry.local
                val remote = entry.cloud
                Box {
                    if (local != null) {
                        MediaTile(local, false, onOpenLocal, onOpenLocal)
                    } else if (remote != null) {
                        CloudTile(remote, localDeviceId, null, accountId, previewSource, onOpenCloud)
                    }
                    Text(
                        when {
                            entry.local != null && entry.cloud != null -> stringResource(R.string.cloud_timeline_both)
                            entry.local != null -> stringResource(R.string.cloud_timeline_local)
                            else -> stringResource(R.string.cloud_timeline_cloud)
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.BottomEnd)
                            .background(Color.Black.copy(alpha = 0.7f)).padding(4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CloudGrid(
    items: List<CloudMedia>,
    localDeviceId: String?,
    offlineFiles: Map<String, File>,
    accountId: String,
    previewSource: CloudPreviewSource,
    onClick: (CloudMedia) -> Unit
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        items(items, key = { it.id }) { item ->
            CloudTile(item, localDeviceId, offlineFiles[item.id], accountId, previewSource, onClick)
        }
    }
}

@Composable
private fun CloudTile(
    item: CloudMedia,
    localDeviceId: String?,
    offlineFile: File?,
    accountId: String,
    previewSource: CloudPreviewSource,
    onClick: (CloudMedia) -> Unit
) {
    val address = cloudAddress(item, offlineFile, accountId, previewSource, thumbnail = true)
    val context = LocalContext.current
    val model = remember(address, offlineFile, accountId, item) {
        offlineFile ?: address?.let {
            val key = "graph-thumbnail:$accountId:${item.driveId}:${item.id}:${item.eTag}"
            ImageRequest.Builder(context).data(it)
                .memoryCacheKey(key).diskCacheKey(key).build()
        }
    }
    Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant).clickable { onClick(item) }) {
        AsyncImage(model, item.displayName,
            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (item.isVideo) Icon(Icons.Default.PlayCircle, null, tint = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
        Text(
            sourceLabel(item.sourceId(), localDeviceId),
            color = Color.White,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart)
                .background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 4.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun cloudAddress(
    item: CloudMedia,
    offlineFile: File?,
    accountId: String,
    source: CloudPreviewSource,
    thumbnail: Boolean
): String? {
    val address by produceState<String?>(null, item, offlineFile, accountId, source, thumbnail) {
        value = null
        if (offlineFile != null || accountId.isBlank()) return@produceState
        value = try {
            withContext(Dispatchers.IO) { source.resolve(accountId, item, thumbnail) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }
    return address
}

@Composable
private fun BackupSummary(
    enabled: Boolean,
    wifiOnly: Boolean,
    uploaded: Long,
    backingUp: Int,
    notBackedUp: Int,
    remoteCount: Int,
    quota: DriveQuota?,
    running: Boolean,
    progressText: String?,
    destinationPath: String,
    onStatuses: () -> Unit,
    onEnabled: (Boolean) -> Unit,
    onWifiOnly: (Boolean) -> Unit,
    onRun: () -> Unit
) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (running) Icons.Default.Backup else Icons.Default.CloudDone, null)
                Spacer(Modifier.size(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (running) stringResource(R.string.cloud_backing_up) else stringResource(R.string.cloud_uploaded, uploaded))
                    Text(stringResource(R.string.cloud_backup_summary, backingUp, notBackedUp, remoteCount), style = MaterialTheme.typography.bodySmall)
                    progressText?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                Button(enabled = !running, onClick = onRun) { Text(stringResource(R.string.cloud_backup_now)) }
            }
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
            quota?.takeIf { it.total > 0 }?.let {
                LinearProgressIndicator(progress = { (it.used.toDouble() / it.total).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.cloud_quota, Formatter.formatFileSize(LocalContext.current, it.used), Formatter.formatFileSize(LocalContext.current, it.total)), style = MaterialTheme.typography.bodySmall)
            }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.FolderOpen, null)
                Spacer(Modifier.size(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.cloud_destination))
                    Text("OneDrive$destinationPath", style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onStatuses).padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.CloudDone, null)
                Spacer(Modifier.size(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.cloud_file_status))
                    Text(stringResource(R.string.cloud_status_hint), style = MaterialTheme.typography.bodySmall)
                }
                Text(stringResource(R.string.cloud_view), color = MaterialTheme.colorScheme.primary)
            }
            SettingSwitch(stringResource(R.string.cloud_auto_backup), stringResource(R.string.cloud_backup_interval), enabled, onEnabled)
            SettingSwitch(stringResource(R.string.cloud_wifi_only), stringResource(R.string.cloud_wifi_detail), wifiOnly, onWifiOnly)
        }
    }
}

@Composable
private fun SettingSwitch(title: String, subtitle: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title); Text(subtitle, style = MaterialTheme.typography.bodySmall) }
        Switch(checked, onChecked)
    }
}

@Composable
private fun CloudItemDialog(
    item: CloudMedia,
    localDeviceId: String?,
    offlineFile: File?,
    downloadEnabled: Boolean,
    accountId: String,
    previewSource: CloudPreviewSource,
    onDismiss: () -> Unit,
    onDownload: () -> Unit
) {
    val address = cloudAddress(item, offlineFile, accountId, previewSource, thumbnail = false)
    val playback = offlineFile?.let(Uri::fromFile) ?: address?.let(Uri::parse)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.displayName, maxLines = 1) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (item.isVideo && playback != null) {
                    CloudVideo(playback)
                } else {
                    AsyncImage(offlineFile ?: address, item.displayName,
                        Modifier.fillMaxWidth().height(280.dp), contentScale = ContentScale.Fit)
                }
                Text(Formatter.formatFileSize(LocalContext.current, item.size))
                Text(sourceLabel(item.sourceId(), localDeviceId))
                timelineDate(null, item)?.atZone(ZoneId.systemDefault())?.toLocalDate()?.let { Text(it.toString()) }
                item.albumPath?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        },
        confirmButton = {
            if (offlineFile == null) TextButton(enabled = downloadEnabled, onClick = onDownload) {
                Icon(Icons.Default.Download, null)
                Text(stringResource(R.string.cloud_download_original))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cloud_close)) } }
    )
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun CloudVideo(uri: Uri) {
    val context = LocalContext.current
    val player = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
        }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    AndroidView(
        factory = { PlayerView(it) },
        update = { it.player = player },
        modifier = Modifier.fillMaxWidth().height(280.dp)
    )
}
