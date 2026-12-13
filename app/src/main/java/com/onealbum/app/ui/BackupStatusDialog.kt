package com.onealbum.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.onealbum.app.R
import com.onealbum.app.backup.BackupStatus
import com.onealbum.app.backup.effectiveBackupStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupStatusDialog(state: GalleryState, onDismiss: () -> Unit, onRetry: () -> Unit) {
    var filter by remember { mutableStateOf<BackupStatus?>(null) }
    val rows = state.items.filter { item ->
        val record = state.backupStatuses[item.key]
        val status = effectiveBackupStatus(record?.status, record?.modifiedSeconds, item.media.dateModifiedSeconds)
        filter == null || status == filter
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.cloud_local_status)) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(R.string.cloud_close)) } }
                )
            }
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { FilterChip(filter == null, { filter = null }, label = { Text(stringResource(R.string.cloud_all)) }) }
                    items(BackupStatus.entries) { status ->
                        FilterChip(filter == status, { filter = status }, label = { Text(status.label()) })
                    }
                }
                if (rows.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.cloud_no_matching)) }
                else LazyColumn(Modifier.fillMaxSize()) {
                    items(rows, key = { it.key }) { item ->
                        val context = LocalContext.current
                        val record = state.backupStatuses[item.key]
                        val status = effectiveBackupStatus(record?.status, record?.modifiedSeconds, item.media.dateModifiedSeconds)
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = status == BackupStatus.NOT_BACKED_UP) { onRetry() }.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AsyncImage(
                                ImageRequest.Builder(context).data(item.media.uri).memoryCacheKey("media-thumb:${item.key}").build(),
                                item.media.name,
                                Modifier.size(58.dp),
                                contentScale = ContentScale.Crop
                            )
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(item.media.name, maxLines = 1)
                                Text(record?.error?.let(context::localizedCloudError) ?: item.media.relativePath, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                            }
                            Icon(status.icon(), status.label())
                            if (status == BackupStatus.NOT_BACKED_UP) Text(stringResource(R.string.cloud_retry), color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupStatus.label() = when (this) {
    BackupStatus.BACKED_UP -> stringResource(R.string.cloud_status_uploaded)
    BackupStatus.BACKING_UP -> stringResource(R.string.cloud_status_uploading)
    BackupStatus.NOT_BACKED_UP -> stringResource(R.string.cloud_status_pending)
}

private fun BackupStatus.icon() = when (this) {
    BackupStatus.BACKED_UP -> Icons.Default.CloudDone
    BackupStatus.BACKING_UP -> Icons.Default.CloudUpload
    BackupStatus.NOT_BACKED_UP -> Icons.Default.CloudOff
}
