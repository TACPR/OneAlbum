package com.onealbum.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoAlbum
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.onealbum.app.GalleryState
import com.onealbum.app.GalleryViewModel
import com.onealbum.app.R
import com.onealbum.app.backup.BackupRecord
import com.onealbum.app.data.Album
import com.onealbum.app.data.GalleryItem
import com.onealbum.app.ui.components.MediaGrid

private data class CollectionLink(val title: Int, val subtitle: String, val icon: ImageVector, val items: List<GalleryItem>)

@Composable
fun CollectionsScreen(
    vm: GalleryViewModel,
    onOpenViewer: (GalleryItem, List<GalleryItem>) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var openCollection by remember { mutableStateOf<Int?>(null) }
    var openTitle by remember { mutableStateOf<String?>(null) }
    var openItems by remember { mutableStateOf<List<GalleryItem>>(emptyList()) }
    var openAlbum by remember { mutableStateOf<Album?>(null) }
    var createAlbum by remember { mutableStateOf(false) }
    var manageFolders by remember { mutableStateOf(false) }

    if (openTitle != null || openCollection != null) {
        val liveItems = when {
            openAlbum != null -> state.items.filter { it.key in openAlbum!!.mediaKeys && it.trashedAt == null }
            openCollection == R.string.gallery_favorites -> state.favorites.filter { it.media.folderKey !in state.hiddenFolderKeys }
            openCollection == R.string.gallery_archive -> state.archive
            openCollection == R.string.gallery_trash -> state.trash
            openCollection == R.string.gallery_videos -> state.items.filter { it.media.isVideo && it.trashedAt == null && it.media.folderKey !in state.hiddenFolderKeys }
            openCollection == R.string.gallery_screenshots -> state.items.filter {
                it.trashedAt == null && it.media.folderKey !in state.hiddenFolderKeys &&
                    (it.media.relativePath.contains("screenshot", true) || it.media.name.contains("screenshot", true))
            }
            else -> state.items.filter { item -> openItems.any { it.key == item.key } && item.trashedAt == null }
        }
        CollectionDetail(
            title = openCollection?.let { stringResource(it) } ?: openTitle.orEmpty(),
            collection = openCollection,
            items = liveItems,
            vm = vm,
            backupStatuses = state.backupStatuses,
            onOpenViewer = onOpenViewer,
            onBack = { openTitle = null; openAlbum = null; openCollection = null }
        )
        return
    }

    val links = collectionLinks(state)
    Scaffold(
        modifier = modifier,
        floatingActionButton = { FloatingActionButton(onClick = { createAlbum = true }) { Icon(Icons.Default.Add, stringResource(R.string.gallery_new_album)) } }
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text(stringResource(R.string.gallery_collections), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(16.dp)) }
            items(links) { link ->
                CollectionRow(stringResource(link.title), link.subtitle, link.icon, link.items.firstOrNull()) {
                    openCollection = link.title
                    openItems = link.items
                }
            }
            item { Text(stringResource(R.string.gallery_albums), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            if (state.albums.isEmpty()) item { Text(stringResource(R.string.gallery_new_album_hint), modifier = Modifier.padding(horizontal = 16.dp)) }
            items(state.albums, key = { it.id }) { album ->
                val albumItems = state.items.filter { it.key in album.mediaKeys && it.trashedAt == null }
                CollectionRow(album.name, pluralStringResource(R.plurals.gallery_items_count, albumItems.size, albumItems.size), Icons.Default.PhotoAlbum, albumItems.firstOrNull()) {
                    openAlbum = album
                    openTitle = album.name
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.gallery_device_photos), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = { manageFolders = true }) { Icon(Icons.Default.FolderOpen, stringResource(R.string.gallery_manage_folders)) }
                }
            }
            items(state.deviceFolders, key = { it.key }) { folder ->
                val folderItems = state.items.filter { it.media.folderKey == folder.key && it.trashedAt == null }
                val hidden = stringResource(R.string.gallery_hidden)
                val notBackedUp = stringResource(R.string.gallery_not_backed_up)
                val flags = buildList {
                    if (!folder.visible) add(hidden)
                    if (!folder.backupEnabled) add(notBackedUp)
                }.joinToString(" · ")
                CollectionRow(
                    folder.name,
                    listOf(stringResource(R.string.gallery_folders_count, folder.itemCount, folder.backedUpCount), flags)
                        .filter(String::isNotBlank).joinToString(" · "),
                    Icons.Default.Folder,
                    folderItems.firstOrNull()
                ) {
                    openTitle = folder.name
                    openItems = folderItems
                }
            }
        }
    }
    if (manageFolders) FolderManagementDialog(state, vm, onDismiss = { manageFolders = false })
    if (createAlbum) CreateAlbumDialog(onDismiss = { createAlbum = false }) { vm.createAlbum(it); createAlbum = false }
}

@Composable
private fun collectionLinks(state: GalleryState): List<CollectionLink> {
    val visible = state.items.filter { it.media.folderKey !in state.hiddenFolderKeys }
    val favorites = state.favorites.filter { it.media.folderKey !in state.hiddenFolderKeys }
    val videos = visible.filter { it.media.isVideo && it.trashedAt == null }
    return listOf(
        CollectionLink(R.string.gallery_favorites, pluralStringResource(R.plurals.gallery_items_count, favorites.size, favorites.size), Icons.Default.Favorite, favorites),
        CollectionLink(R.string.gallery_videos, pluralStringResource(R.plurals.gallery_items_count, videos.size, videos.size), Icons.Default.VideoLibrary, videos),
        CollectionLink(R.string.gallery_screenshots, stringResource(R.string.gallery_automatic_folder), Icons.Default.Screenshot, visible.filter { it.trashedAt == null && (it.media.relativePath.contains("screenshot", true) || it.media.name.contains("screenshot", true)) }),
        CollectionLink(R.string.gallery_archive, pluralStringResource(R.plurals.gallery_items_count, state.archive.size, state.archive.size), Icons.Default.Archive, state.archive),
        CollectionLink(R.string.gallery_trash, pluralStringResource(R.plurals.gallery_items_count, state.trash.size, state.trash.size), Icons.Default.Delete, state.trash)
    )
}

@Composable
private fun CollectionRow(title: String, subtitle: String, icon: ImageVector, cover: GalleryItem?, onClick: () -> Unit) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clickable(onClick = onClick)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(76.dp).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
                if (cover != null) AsyncImage(
                    ImageRequest.Builder(context).data(cover.media.uri).memoryCacheKey("media-thumb:${cover.key}").build(),
                    title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                ) else Icon(icon, null)
            }
            Column(Modifier.padding(14.dp).weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall)
            }
            Icon(icon, null, modifier = Modifier.padding(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CollectionDetail(
    title: String,
    items: List<GalleryItem>,
    vm: GalleryViewModel,
    collection: Int?,
    backupStatuses: Map<String, BackupRecord>,
    onOpenViewer: (GalleryItem, List<GalleryItem>) -> Unit,
    onBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("$title · ${items.size}") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.gallery_back)) } }
            )
        }
    ) { padding ->
        if (items.isEmpty()) Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.gallery_no_photos_here)) }
        else MediaGrid(
            items,
            onClick = { onOpenViewer(it, items) },
            onLongClick = {
                when (collection) {
                    R.string.gallery_trash -> vm.restore(listOf(it.key))
                    R.string.gallery_archive -> vm.archive(listOf(it.key), false)
                    else -> vm.toggleSelection(it.key)
                }
            },
            modifier = Modifier.padding(padding),
            backupStatuses = backupStatuses
        )
    }
}

@Composable
private fun CreateAlbumDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.gallery_new_album)) },
        text = { OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.gallery_album_name)) }, singleLine = true) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onCreate(name) }) { Text(stringResource(R.string.gallery_create)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.gallery_cancel)) } }
    )
}
