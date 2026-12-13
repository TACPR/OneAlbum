package com.onealbum.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.onealbum.app.GalleryViewModel
import com.onealbum.app.R
import com.onealbum.app.data.GalleryItem
import com.onealbum.app.ui.components.MediaGrid
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class SearchFilter(val title: Int) {
    ALL(R.string.gallery_all), PHOTOS(R.string.gallery_photos), VIDEOS(R.string.gallery_videos), FAVORITES(R.string.gallery_favorites),
    RECENT(R.string.gallery_recent), SCREENSHOTS(R.string.gallery_screenshots)
}

@Composable
fun SearchScreen(
    vm: GalleryViewModel,
    onOpenViewer: (GalleryItem, List<GalleryItem>) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(SearchFilter.ALL) }
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.ROOT
    val results = remember(state.items, state.hiddenFolderKeys, query, filter, locale) {
        state.items.filter { item ->
            if (item.trashedAt != null || item.media.folderKey in state.hiddenFolderKeys) return@filter false
            val filterMatch = when (filter) {
                SearchFilter.ALL -> true
                SearchFilter.PHOTOS -> !item.media.isVideo
                SearchFilter.VIDEOS -> item.media.isVideo
                SearchFilter.FAVORITES -> item.favorite
                SearchFilter.RECENT -> item.media.dateModifiedSeconds * 1_000 > System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1_000
                SearchFilter.SCREENSHOTS -> item.media.relativePath.contains("screenshot", true) || item.media.name.contains("screenshot", true)
            }
            filterMatch && matches(item, query, locale)
        }
    }
    Column(modifier.fillMaxSize()) {
        Text(stringResource(R.string.gallery_search), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            placeholder = { Text(stringResource(R.string.gallery_search_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        )
        LazyRow(contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(SearchFilter.entries) { option ->
                FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text(stringResource(option.title)) })
            }
        }
        if (results.isEmpty()) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(if (query.isBlank()) stringResource(R.string.gallery_search_empty) else stringResource(R.string.gallery_search_no_matches))
            }
        } else MediaGrid(
            results,
            onClick = { onOpenViewer(it, results) },
            onLongClick = { onOpenViewer(it, results) },
            backupStatuses = state.backupStatuses
        )
    }
}

private fun matches(item: GalleryItem, query: String, locale: Locale): Boolean {
    if (query.isBlank()) return true
    val time = item.media.dateTaken.takeIf { it > 0 } ?: item.media.dateModifiedSeconds * 1_000
    val date = Date(time)
    val localizedDate = DateFormat.getDateInstance(DateFormat.FULL, locale).format(date)
    val isoDate = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(date)
    val haystack = listOf(item.media.name, item.media.mimeType, item.media.relativePath, localizedDate, isoDate).joinToString(" ")
    return query.trim().split(Regex("\\s+")).all { haystack.contains(it, ignoreCase = true) }
}
