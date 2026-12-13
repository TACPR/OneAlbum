package com.onealbum.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.WorkManager
import com.onealbum.app.backup.BackupScheduler
import com.onealbum.app.data.GalleryItem
import com.onealbum.app.ui.CollectionsScreen
import com.onealbum.app.ui.MediaViewer
import com.onealbum.app.ui.OneAlbumTheme
import com.onealbum.app.ui.OneDriveScreen
import com.onealbum.app.ui.PhotosScreen
import com.onealbum.app.ui.SearchScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { OneAlbumTheme { OneAlbumApp(this) } }
    }
}

private data class Tab(val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)
private data class ViewerRequest(val initialKey: String, val orderedKeys: List<String>)

@Composable
private fun OneAlbumApp(activity: MainActivity) {
    val vm: GalleryViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    var selectedTab by remember { mutableIntStateOf(0) }
    var viewerRequest by remember { mutableStateOf<ViewerRequest?>(null) }
    val manualWork by WorkManager.getInstance(activity)
        .getWorkInfosForUniqueWorkLiveData(BackupScheduler.MANUAL_NAME)
        .observeAsState(emptyList())
    val periodicWork by WorkManager.getInstance(activity)
        .getWorkInfosForUniqueWorkLiveData(BackupScheduler.PERIODIC_NAME)
        .observeAsState(emptyList())

    val permissions = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.load() }
    LaunchedEffect(Unit) { permissionLauncher.launch(permissions) }
    LaunchedEffect(
        manualWork.map { it.state to it.progress.getString("current") },
        periodicWork.map { it.state to it.progress.getString("current") }
    ) {
        vm.refreshBackupStatuses()
    }

    val tabs = listOf(
        Tab(stringResource(R.string.gallery_photos), Icons.Default.PhotoLibrary),
        Tab(stringResource(R.string.gallery_search), Icons.Default.Search),
        Tab(stringResource(R.string.gallery_collections), Icons.Default.Collections),
        Tab("OneDrive", Icons.Default.Cloud)
    )
    fun openViewer(item: GalleryItem, items: List<GalleryItem>) {
        viewerRequest = ViewerRequest(item.key, items.map { it.key })
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    tabs.forEachIndexed { index, tab ->
                        NavigationBarItem(
                            selected = selectedTab == index,
                            onClick = { selectedTab = index; vm.clearSelection() },
                            icon = { Icon(tab.icon, contentDescription = tab.title) },
                            label = { Text(tab.title) }
                        )
                    }
                }
            }
        ) { padding ->
            when (selectedTab) {
                0 -> PhotosScreen(vm, ::openViewer, Modifier.padding(padding))
                1 -> SearchScreen(vm, ::openViewer, Modifier.padding(padding))
                2 -> CollectionsScreen(vm, ::openViewer, Modifier.padding(padding))
                else -> OneDriveScreen(activity, vm, Modifier.padding(padding), ::openViewer)
            }
        }

        val request = viewerRequest
        // Build the index once per gallery update. Scanning the full media list for every
        // requested key made opening the viewer O(n²), which looked like a freeze on large libraries.
        val itemsByKey = remember(state.items) { state.items.associateBy { it.key } }
        val liveItems = remember(request, itemsByKey) {
            request?.orderedKeys?.mapNotNull(itemsByKey::get).orEmpty()
        }
        val initial = request?.initialKey?.let(itemsByKey::get)
        AnimatedVisibility(
            visible = request != null && initial != null && liveItems.isNotEmpty(),
            enter = fadeIn() + scaleIn(initialScale = .98f),
            exit = fadeOut() + scaleOut(targetScale = .98f)
        ) {
            if (initial != null) {
                MediaViewer(
                    initial = initial,
                    items = liveItems,
                    onDismiss = { viewerRequest = null },
                    onFavorite = { vm.favorite(listOf(it.key), !it.favorite) },
                    onArchive = { vm.archive(listOf(it.key), true); viewerRequest = null },
                    onTrash = { vm.trash(listOf(it.key)); viewerRequest = null },
                    onEdited = vm::load,
                    backupRecords = state.backupStatuses,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}
