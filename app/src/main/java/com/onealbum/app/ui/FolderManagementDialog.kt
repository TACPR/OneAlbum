package com.onealbum.app.ui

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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.onealbum.app.GalleryState
import com.onealbum.app.GalleryViewModel
import com.onealbum.app.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderManagementDialog(
    state: GalleryState,
    vm: GalleryViewModel,
    onDismiss: () -> Unit,
    onOpenFolder: (String) -> Unit = {}
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.gallery_manage_device_folders)) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(R.string.gallery_close)) } }
                )
            }
        ) { padding ->
            LazyColumn(
                Modifier.padding(padding).fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(stringResource(R.string.gallery_batch_settings), style = MaterialTheme.typography.titleMedium)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                TextButton(onClick = { vm.setAllFoldersVisible(true) }) { Text(stringResource(R.string.gallery_show_all)) }
                                TextButton(onClick = { vm.setAllFoldersVisible(false) }) { Text(stringResource(R.string.gallery_hide_all)) }
                                TextButton(onClick = { vm.setAllFoldersBackupEnabled(true) }) { Text(stringResource(R.string.gallery_back_up_all)) }
                                TextButton(onClick = { vm.setAllFoldersBackupEnabled(false) }) { Text(stringResource(R.string.gallery_disable_all)) }
                            }
                        }
                    }
                }
                items(state.deviceFolders, key = { it.key }) { folder ->
                    val context = LocalContext.current
                    Card(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .clickable { onOpenFolder(folder.key) }
                    ) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                                if (folder.cover != null) {
                                    AsyncImage(
                                        model = ImageRequest.Builder(context)
                                            .data(folder.cover.uri)
                                            .memoryCacheKey("media-thumb:${folder.cover.key}")
                                            .build(),
                                        contentDescription = folder.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else Icon(Icons.Default.Folder, null)
                            }
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(folder.name, style = MaterialTheme.typography.titleMedium)
                                Text(folder.path, style = MaterialTheme.typography.bodySmall)
                                Text(stringResource(R.string.gallery_folder_backup_count, folder.backedUpCount, folder.itemCount), style = MaterialTheme.typography.bodySmall)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(R.string.gallery_show), style = MaterialTheme.typography.labelSmall)
                                Switch(folder.visible, { vm.setFolderVisible(folder.key, it) })
                                Text(stringResource(R.string.gallery_backup), style = MaterialTheme.typography.labelSmall)
                                Switch(folder.backupEnabled, { vm.setFolderBackupEnabled(folder.key, it) })
                            }
                        }
                    }
                }
                if (state.deviceFolders.isEmpty()) {
                    item { Text(stringResource(R.string.gallery_no_managed_folders), modifier = Modifier.padding(24.dp)) }
                }
            }
        }
    }
}
