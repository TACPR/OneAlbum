package com.onealbum.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import com.onealbum.app.R
import com.onealbum.app.backup.BackupRecord
import com.onealbum.app.backup.BackupStatus
import com.onealbum.app.backup.effectiveBackupStatus
import com.onealbum.app.data.GalleryItem
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MediaGrid(
    items: List<GalleryItem>,
    onClick: (GalleryItem) -> Unit,
    onLongClick: (GalleryItem) -> Unit,
    modifier: Modifier = Modifier,
    selectedKeys: Set<String> = emptySet(),
    grouped: Boolean = false,
    backupStatuses: Map<String, BackupRecord> = emptyMap()
) {
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.ROOT
    val todayLabel = stringResource(R.string.gallery_today)
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (grouped) {
            items.groupBy {
                dayLabel(it.media.dateTaken.takeIf { value -> value > 0 }
                    ?: it.media.dateModifiedSeconds * 1_000, locale, todayLabel)
            }.forEach { (label, group) ->
                item(key = "header-$label", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        label,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
                mediaItems(group, selectedKeys, backupStatuses, onClick, onLongClick)
            }
        } else {
            mediaItems(items, selectedKeys, backupStatuses, onClick, onLongClick)
        }
    }
}

private fun LazyGridScope.mediaItems(
    items: List<GalleryItem>,
    selectedKeys: Set<String>,
    backupStatuses: Map<String, BackupRecord>,
    onClick: (GalleryItem) -> Unit,
    onLongClick: (GalleryItem) -> Unit
) {
    items(items, key = { it.key }) { item ->
        MediaTile(item, item.key in selectedKeys, onClick, onLongClick, Modifier.animateItem(), backupStatuses[item.key])
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaTile(
    item: GalleryItem,
    selected: Boolean,
    onClick: (GalleryItem) -> Unit,
    onLongClick: (GalleryItem) -> Unit,
    modifier: Modifier = Modifier,
    backupRecord: BackupRecord? = null
) {
    val context = LocalContext.current
    Box(
        modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(
                onClick = { onClick(item) },
                onLongClick = { onLongClick(item) }
            )
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(item.media.uri)
                .apply { if (item.media.isVideo) videoFrameMillis(1_000) }
                .memoryCacheKey("media-thumb:${item.key}")
                .diskCacheKey("media-thumb:${item.key}:${item.media.dateModifiedSeconds}")
                .crossfade(100)
                .build(),
            contentDescription = item.media.name,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
        if (selected) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = .32f))
            )
        }
        when {
            selected -> Icon(
                Icons.Default.CheckCircle,
                stringResource(R.string.gallery_selected),
                tint = Color.White,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
            )
            item.favorite -> Icon(
                Icons.Default.Favorite,
                stringResource(R.string.gallery_favorited),
                tint = Color.White,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
            )
        }
        if (item.media.isVideo) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
                    .background(Color.Black.copy(alpha = .62f), MaterialTheme.shapes.small)
                    .padding(horizontal = 5.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    stringResource(R.string.gallery_video_label),
                    tint = Color.White,
                    modifier = Modifier.size(14.dp)
                )
                if (item.media.durationMs > 0) {
                    Text(
                        text = formatDuration(item.media.durationMs),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
        val status = effectiveBackupStatus(
            backupRecord?.status,
            backupRecord?.modifiedSeconds,
            item.media.dateModifiedSeconds
        )
        val statusIcon = when (status) {
            BackupStatus.BACKED_UP -> Icons.Default.CloudDone
            BackupStatus.BACKING_UP -> Icons.Default.CloudUpload
            BackupStatus.NOT_BACKED_UP -> Icons.Default.CloudOff
        }
        val statusLabel = when (status) {
            BackupStatus.BACKED_UP -> stringResource(R.string.gallery_backed_up)
            BackupStatus.BACKING_UP -> stringResource(R.string.gallery_backing_up)
            BackupStatus.NOT_BACKED_UP -> stringResource(R.string.gallery_not_backed_up)
        }
        Icon(
            statusIcon,
            statusLabel,
            tint = when (status) {
                BackupStatus.BACKED_UP -> Color(0xFF8BCF9B)
                BackupStatus.BACKING_UP -> Color(0xFF90CAF9)
                BackupStatus.NOT_BACKED_UP -> Color.White
            },
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(5.dp)
                .background(Color.Black.copy(alpha = .58f), MaterialTheme.shapes.small)
                .padding(3.dp)
                .size(16.dp)
        )
    }
}

private fun dayLabel(time: Long, locale: Locale, todayLabel: String): String {
    val day = SimpleDateFormat("yyyyMMdd", Locale.ROOT)
    val date = Date(time)
    return if (day.format(date) == day.format(Date())) todayLabel
    else DateFormat.getDateInstance(DateFormat.FULL, locale).format(date)
}

private fun formatDuration(durationMs: Long): String {
    val totalSeconds = durationMs / 1_000
    val hours = totalSeconds / 3_600
    val minutes = totalSeconds % 3_600 / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%d:%02d".format(minutes, seconds)
}
