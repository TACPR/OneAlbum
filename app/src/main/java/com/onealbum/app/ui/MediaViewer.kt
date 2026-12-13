package com.onealbum.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.text.format.Formatter
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.os.ConfigurationCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem as PlayerMediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import com.onealbum.app.R
import com.onealbum.app.backup.BackupRecord
import com.onealbum.app.backup.BackupStatus
import com.onealbum.app.backup.effectiveBackupStatus
import com.onealbum.app.data.GalleryItem
import com.onealbum.app.edit.PhotoEditor
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import me.saket.telephoto.zoomable.coil.ZoomableAsyncImage

@Composable
fun MediaViewer(
    initial: GalleryItem,
    items: List<GalleryItem>,
    onDismiss: () -> Unit,
    onFavorite: (GalleryItem) -> Unit,
    onArchive: (GalleryItem) -> Unit,
    onTrash: (GalleryItem) -> Unit,
    onEdited: () -> Unit,
    modifier: Modifier = Modifier,
    backupRecords: Map<String, BackupRecord> = emptyMap()
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val initialPage = items.indexOfFirst { it.key == initial.key }.coerceAtLeast(0)
    val pager = rememberPagerState(initialPage = initialPage, pageCount = { items.size })
    val current = items.getOrElse(pager.currentPage) { initial }
    val playbackPositions = remember { mutableStateMapOf<String, Long>() }
    val playerHolder = remember { arrayOfNulls<ExoPlayer>(1) }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var activeVideoKey by remember { mutableStateOf<String?>(null) }
    var renderedVideoKey by remember { mutableStateOf<String?>(null) }
    var playbackError by remember { mutableStateOf<String?>(null) }
    var controlsVisible by remember { mutableStateOf(true) }
    var showInfo by remember { mutableStateOf(false) }
    var confirmTrash by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var editMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    BackHandler(onBack = onDismiss)
    ImmersiveActivityBars()

    DisposableEffect(player) {
        val activePlayer = player ?: return@DisposableEffect onDispose { }
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { renderedVideoKey = activeVideoKey }
            override fun onPlayerError(error: PlaybackException) {
                playbackError = error.localizedMessage ?: resources.getString(R.string.gallery_playback_failed)
            }
        }
        activePlayer.addListener(listener)
        onDispose {
            activeVideoKey?.let { playbackPositions[it] = activePlayer.currentPosition.coerceAtLeast(0) }
            activePlayer.removeListener(listener)
            activePlayer.release()
            if (playerHolder[0] === activePlayer) playerHolder[0] = null
        }
    }
    player?.let { PlayerLifecycle(it) }

    LaunchedEffect(current.key) {
        val existingPlayer = playerHolder[0]
        activeVideoKey?.let { key ->
            existingPlayer?.let { playbackPositions[key] = it.currentPosition.coerceAtLeast(0) }
        }
        playbackError = null
        renderedVideoKey = null
        if (current.media.isVideo) {
            activeVideoKey = current.key
            // Let the cached poster reach the screen before creating the video decoder.
            // Photo-only viewing therefore never initializes ExoPlayer.
            withFrameNanos { }
            val activePlayer = playerHolder[0] ?: ExoPlayer.Builder(context).build().also {
                playerHolder[0] = it
                player = it
            }
            activePlayer.setMediaItem(PlayerMediaItem.fromUri(current.media.uri))
            activePlayer.prepare()
            activePlayer.seekTo(playbackPositions[current.key] ?: 0)
            activePlayer.playWhenReady = true
        } else {
            activeVideoKey = null
            existingPlayer?.pause()
        }
    }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1
        ) { page ->
            val item = items[page]
            if (item.media.isVideo) {
                VideoPage(
                    item = item,
                    player = player,
                    active = page == pager.currentPage,
                    firstFrameRendered = renderedVideoKey == item.key,
                    error = playbackError
                )
            } else {
                PhotoPage(item) { controlsVisible = !controlsVisible }
            }
        }

        AnimatedVisibility(
            visible = controlsVisible,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn() + slideInVertically { -it / 2 },
            exit = fadeOut() + slideOutVertically { -it / 2 }
        ) {
            ViewerTopBar(current, pager.currentPage + 1, items.size, onDismiss) { showInfo = true }
        }
        AnimatedVisibility(
            visible = controlsVisible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 }
        ) {
            ViewerBottomBar(
                current,
                onShare = { share(context, current) },
                onFavorite = { onFavorite(current) },
                onEdit = {
                    scope.launch {
                        editing = true
                        val result = PhotoEditor.rotateAndSaveCopy(context, current.media)
                        editMessage = result.fold({ resources.getString(R.string.gallery_rotated_saved) }, { it.message ?: resources.getString(R.string.gallery_edit_failed) })
                        editing = false
                        if (result.isSuccess) onEdited()
                    }
                },
                onArchive = { onArchive(current) },
                onTrash = { confirmTrash = true }
            )
        }
        if (editing) CircularProgressIndicator(Modifier.align(Alignment.Center))
        editMessage?.let {
            Text(
                it,
                color = Color.White,
                modifier = Modifier.align(Alignment.Center)
                    .background(Color.Black.copy(alpha = .72f), MaterialTheme.shapes.medium)
                    .padding(horizontal = 18.dp, vertical = 12.dp)
            )
        }
    }

    if (showInfo) MediaInfoDialog(current, backupRecords[current.key]) { showInfo = false }
    if (confirmTrash) {
        AlertDialog(
            onDismissRequest = { confirmTrash = false },
            title = { Text(stringResource(R.string.gallery_trash_question)) },
            text = { Text(stringResource(R.string.gallery_trash_description)) },
            confirmButton = {
                TextButton(onClick = { confirmTrash = false; onTrash(current) }) { Text(stringResource(R.string.gallery_move_to_trash)) }
            },
            dismissButton = { TextButton(onClick = { confirmTrash = false }) { Text(stringResource(R.string.gallery_cancel)) } }
        )
    }

    LaunchedEffect(pager.isScrollInProgress) {
        if (pager.isScrollInProgress) controlsVisible = false
    }
}

@Composable
private fun ImmersiveActivityBars() {
    val context = LocalContext.current
    val view = LocalView.current
    DisposableEffect(view) {
        val window = context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (window != null && controller != null) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

@Composable
private fun PlayerLifecycle(player: ExoPlayer) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, player) {
        val observer = object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) { player.pause() }
            override fun onStart(owner: LifecycleOwner) {
                if (player.currentMediaItem != null) player.play()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

@Composable
private fun PhotoPage(item: GalleryItem, onClick: () -> Unit) {
    val context = LocalContext.current
    ZoomableAsyncImage(
        model = ImageRequest.Builder(context)
            .data(item.media.uri)
            .placeholderMemoryCacheKey("media-thumb:${item.key}")
            .memoryCacheKey("media-full:${item.key}:${item.media.dateModifiedSeconds}")
            .diskCacheKey("media-full:${item.key}:${item.media.dateModifiedSeconds}")
            .crossfade(false)
            .build(),
        contentDescription = item.media.name,
        contentScale = ContentScale.Fit,
        onClick = { onClick() },
        modifier = Modifier.fillMaxSize()
    )
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VideoPage(
    item: GalleryItem,
    player: ExoPlayer?,
    active: Boolean,
    firstFrameRendered: Boolean,
    error: String?
) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(item.media.uri)
                .videoFrameMillis(1_000)
                .placeholderMemoryCacheKey("media-thumb:${item.key}")
                .memoryCacheKey("media-video-poster:${item.key}:${item.media.dateModifiedSeconds}")
                .crossfade(false)
                .build(),
            contentDescription = item.media.name,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize()
        )
        if (active && player != null) {
            AndroidView(
                factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        this.player = player
                        useController = true
                        controllerAutoShow = true
                        controllerShowTimeoutMs = 3_000
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        keepScreenOn = true
                    }
                },
                update = { it.player = player },
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (firstFrameRendered) 1f else 0f }
            )
        }
        error?.let {
            Text(it, color = Color.White, modifier = Modifier.background(Color.Black.copy(alpha = .72f), MaterialTheme.shapes.medium).padding(16.dp))
        }
    }
}

@Composable
private fun ViewerTopBar(item: GalleryItem, page: Int, total: Int, onDismiss: () -> Unit, onInfo: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .78f), Color.Transparent)))
            .statusBarsPadding().padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(R.string.gallery_close), tint = Color.White) }
        Column(Modifier.weight(1f)) {
            Text(item.media.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Text("$page / $total", color = Color.White.copy(alpha = .72f), style = MaterialTheme.typography.labelSmall)
        }
        IconButton(onClick = onInfo) { Icon(Icons.Default.Info, stringResource(R.string.gallery_details), tint = Color.White) }
    }
}

@Composable
private fun ViewerBottomBar(item: GalleryItem, onShare: () -> Unit, onFavorite: () -> Unit, onEdit: () -> Unit, onArchive: () -> Unit, onTrash: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .86f))))
            .navigationBarsPadding().padding(top = 26.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Bottom
    ) {
        ViewerAction(Icons.Default.Share, stringResource(R.string.gallery_share), onShare)
        ViewerAction(if (item.favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (item.favorite) stringResource(R.string.gallery_favorited) else stringResource(R.string.gallery_favorite_action), onFavorite)
        if (!item.media.isVideo) ViewerAction(Icons.Default.Edit, stringResource(R.string.gallery_rotate), onEdit)
        ViewerAction(Icons.Default.Archive, stringResource(R.string.gallery_archive), onArchive)
        ViewerAction(Icons.Default.Delete, stringResource(R.string.gallery_delete), onTrash)
    }
}

@Composable
private fun ViewerAction(icon: ImageVector, label: String, action: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = action) { Icon(icon, label, tint = Color.White) }
        Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun MediaInfoDialog(item: GalleryItem, record: BackupRecord?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val effectiveStatus = effectiveBackupStatus(record?.status, record?.modifiedSeconds, item.media.dateModifiedSeconds)
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.ROOT
    val dateFormat = DateFormat.getDateTimeInstance(DateFormat.DEFAULT, DateFormat.DEFAULT, locale)
    val statusText = when (effectiveStatus) {
        BackupStatus.BACKED_UP -> stringResource(R.string.gallery_backed_up)
        BackupStatus.BACKING_UP -> stringResource(R.string.gallery_backing_up)
        BackupStatus.NOT_BACKED_UP -> stringResource(R.string.gallery_not_backed_up)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (item.media.isVideo) stringResource(R.string.gallery_video_details) else stringResource(R.string.gallery_photo_details)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(item.media.name)
                Text(stringResource(R.string.gallery_onedrive_status, statusText))
                record?.error?.let { Text(stringResource(R.string.gallery_backup_reason, context.localizedCloudError(it)), color = MaterialTheme.colorScheme.error) }
                record?.uploadedAt?.takeIf { it > 0 }?.let { Text(stringResource(R.string.gallery_backup_time, dateFormat.format(Date(it)))) }
                val time = item.media.dateTaken.takeIf { it > 0 } ?: item.media.dateModifiedSeconds * 1_000
                Text(dateFormat.format(Date(time)))
                if (item.media.width > 0 && item.media.height > 0) Text("${item.media.width} × ${item.media.height}")
                if (item.media.isVideo && item.media.durationMs > 0) Text(stringResource(R.string.gallery_duration, formatDuration(item.media.durationMs)))
                Text(Formatter.formatFileSize(context, item.media.size))
                Text(item.media.mimeType)
                Text(item.media.relativePath.ifBlank { stringResource(R.string.gallery_device_library) })
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.gallery_done)) } }
    )
}

private fun share(context: Context, item: GalleryItem) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = item.media.mimeType
        putExtra(Intent.EXTRA_STREAM, item.media.uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, context.getString(R.string.gallery_share_media)))
}

private fun formatDuration(durationMs: Long): String {
    val totalSeconds = durationMs / 1_000
    val hours = totalSeconds / 3_600
    val minutes = totalSeconds % 3_600 / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
