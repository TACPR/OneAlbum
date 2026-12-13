package com.onealbum.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoAlbum
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.onealbum.app.GalleryViewModel
import com.onealbum.app.R
import com.onealbum.app.data.GalleryItem
import com.onealbum.app.ui.components.MediaGrid

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotosScreen(
    vm: GalleryViewModel,
    onOpenViewer: (GalleryItem, List<GalleryItem>) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var showAlbums by remember { mutableStateOf(false) }
    var showFolders by remember { mutableStateOf(false) }
    val selected = state.selectedKeys

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(if (selected.isEmpty()) "OneAlbum" else stringResource(R.string.gallery_selected_count, selected.size)) },
                navigationIcon = {
                    if (selected.isNotEmpty()) IconButton(onClick = vm::clearSelection) {
                        Icon(Icons.Default.Close, stringResource(R.string.gallery_clear_selection))
                    }
                },
                actions = {
                    if (selected.isEmpty()) {
                        IconButton(onClick = { showFolders = true }) { Icon(Icons.Default.FolderOpen, stringResource(R.string.gallery_manage_folders)) }
                    } else {
                        IconButton(onClick = { vm.favorite(selected, true) }) { Icon(Icons.Default.Favorite, stringResource(R.string.gallery_favorite_action)) }
                        IconButton(onClick = { showAlbums = true }) { Icon(Icons.Default.PhotoAlbum, stringResource(R.string.gallery_add_to_album)) }
                        IconButton(onClick = { vm.archive(selected, true) }) { Icon(Icons.Default.Archive, stringResource(R.string.gallery_archive)) }
                        IconButton(onClick = { vm.trash(selected) }) { Icon(Icons.Default.Delete, stringResource(R.string.gallery_move_to_trash)) }
                    }
                }
            )
        }
    ) { padding ->
        when {
            state.loading -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            state.error != null -> EmptyLibrary(state.error ?: stringResource(R.string.gallery_read_failed), vm::load, Modifier.padding(padding))
            state.library.isEmpty() -> EmptyLibrary(stringResource(R.string.gallery_empty_library), vm::load, Modifier.padding(padding))
            else -> MediaGrid(
                items = state.library,
                selectedKeys = selected,
                grouped = true,
                backupStatuses = state.backupStatuses,
                onClick = { item -> if (selected.isEmpty()) onOpenViewer(item, state.library) else vm.toggleSelection(item.key) },
                onLongClick = { vm.toggleSelection(it.key) },
                modifier = Modifier.padding(padding)
            )
        }
    }
    if (showFolders) FolderManagementDialog(state, vm, onDismiss = { showFolders = false })
    if (showAlbums) AddToAlbumDialog(
        albums = state.albums,
        onDismiss = { showAlbums = false },
        onChoose = { vm.addToAlbum(it, selected); showAlbums = false },
        onCreate = { vm.createAlbum(it, selected); showAlbums = false }
    )
}

@Composable
private fun EmptyLibrary(message: String, onRefresh: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(message, style = MaterialTheme.typography.bodyLarge)
        OutlinedButton(onClick = onRefresh, modifier = Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.gallery_refresh)) }
    }
}

@Composable
fun AddToAlbumDialog(
    albums: List<com.onealbum.app.data.Album>,
    onDismiss: () -> Unit,
    onChoose: (Long) -> Unit,
    onCreate: (String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.gallery_add_to_album)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                albums.forEach { album ->
                    OutlinedButton(onClick = { onChoose(album.id) }, modifier = Modifier.fillMaxWidth()) {
                        Text(pluralStringResource(R.plurals.gallery_album_count, album.mediaKeys.size, album.name, album.mediaKeys.size))
                    }
                }
                androidx.compose.material3.OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.gallery_new_album_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onCreate(name) }) { Text(stringResource(R.string.gallery_create_and_add)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.gallery_cancel)) } }
    )
}
