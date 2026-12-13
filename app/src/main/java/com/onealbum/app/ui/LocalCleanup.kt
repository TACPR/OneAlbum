package com.onealbum.app.ui

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.onealbum.app.GalleryState
import com.onealbum.app.R
import com.onealbum.app.auth.OneDriveAuth
import com.onealbum.app.backup.verifyForLocalCleanup
import com.onealbum.app.data.MediaItem
import com.onealbum.app.data.MediaRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private const val MAX_CLEANUP_ITEMS = 5
private const val CLEANUP_WINDOW_MS = 30_000L

@Composable
internal fun LocalCleanup(
    state: GalleryState,
    accountId: String?,
    onComplete: () -> Unit,
    onMessage: (String) -> Unit
) {
    if (accountId.isNullOrBlank()) return
    val android10 = Build.VERSION.SDK_INT == Build.VERSION_CODES.Q
    val limit = if (android10) 1 else MAX_CLEANUP_ITEMS
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val repository = remember(context) { MediaRepository(context) }
    val auth = remember(context) { OneDriveAuth(context.applicationContext) }
    val candidates = remember(state.items, state.backupStatuses, accountId) {
        state.items.mapNotNull { row ->
            val record = state.backupStatuses[row.key] ?: return@mapNotNull null
            val proof = record.verification ?: return@mapNotNull null
            if (proof.accountKey == accountId && proof.matches(row.media, record)) {
                CleanupCandidate(row.media, record)
            } else null
        }.distinctBy { it.item.uri }
    }
    var open by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<Uri>()) }
    var checking by remember { mutableStateOf(false) }
    var pendingAndroid10 by remember(accountId) { mutableStateOf<CleanupCandidate?>(null) }
    var awaitingAndroid10 by rememberSaveable { mutableStateOf(false) }
    var pendingUris by rememberSaveable { mutableStateOf(arrayListOf<String>()) }

    suspend fun deleteAndroid10(target: CleanupCandidate, deadline: Long) =
        withContext(Dispatchers.IO) {
            deleteConfirmedAndroid10Item(context, repository, auth, target) {
                SystemClock.elapsedRealtime() < deadline
            }
        }

    fun reportAndroid10Delete(removed: Boolean, deadline: Long) {
        if (removed) {
            onComplete()
            onMessage(resources.getString(R.string.cloud_cleaned_one))
        } else if (SystemClock.elapsedRealtime() >= deadline) {
            onMessage(resources.getString(R.string.cloud_cleanup_timeout_one))
        } else {
            onMessage(resources.getString(R.string.cloud_cleanup_failed_one))
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (android10) {
            val target = pendingAndroid10
            awaitingAndroid10 = false
            pendingAndroid10 = null
            if (result.resultCode != Activity.RESULT_OK) {
                onMessage(resources.getString(R.string.cloud_cleanup_cancelled))
            } else if (target == null) {
                onMessage(resources.getString(R.string.cloud_cleanup_expired))
            } else {
                checking = true
                val deadline = SystemClock.elapsedRealtime() + CLEANUP_WINDOW_MS
                scope.launch {
                    try {
                        reportAndroid10Delete(deleteAndroid10(target, deadline), deadline)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        onMessage(resources.getString(R.string.cloud_cleanup_failed))
                    } finally {
                        checking = false
                    }
                }
            }
            return@rememberLauncherForActivityResult
        }
        val submitted = pendingUris
        pendingUris = arrayListOf()
        if (result.resultCode != Activity.RESULT_OK) {
            onMessage(resources.getString(R.string.cloud_cleanup_cancelled))
        } else {
            scope.launch {
                val removed = withContext(Dispatchers.IO) {
                    submitted.count { runCatching { repository.isMissing(Uri.parse(it)) }.getOrDefault(false) }
                }
                onComplete()
                onMessage(resources.getString(R.string.cloud_cleanup_finished, removed, submitted.size - removed))
            }
        }
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        val space = Formatter.formatFileSize(context, candidates.sumOf { it.item.size })
        Text(stringResource(R.string.cloud_cleanup_candidates, candidates.size, space))
        TextButton(
            enabled = candidates.isNotEmpty() && !checking && !awaitingAndroid10 && pendingUris.isEmpty(),
            onClick = {
                selected = emptySet()
                open = true
            }
        ) {
            Text(if (checking) stringResource(R.string.cloud_cleanup_verifying) else stringResource(R.string.cloud_cleanup))
        }
    }
    if (!open) return
    val targets = candidates.filter { it.item.uri in selected }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.cloud_cleanup_choose)) },
        text = {
            LazyColumn {
                item {
                    Column {
                        val selectedSpace = Formatter.formatFileSize(context, targets.sumOf { it.item.size })
                        Text(if (android10) stringResource(R.string.cloud_cleanup_android10) else stringResource(R.string.cloud_cleanup_limit, limit))
                        Text(stringResource(R.string.cloud_cleanup_selection, targets.size, selectedSpace))
                        if (android10) Text(stringResource(R.string.cloud_cleanup_permission))
                    }
                }
                items(candidates, key = { it.item.uri.toString() }) { candidate ->
                    val item = candidate.item
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = item.uri in selected,
                            enabled = item.uri in selected || selected.size < limit,
                            onCheckedChange = { selected = if (it) selected + item.uri else selected - item.uri }
                        )
                        Text("${item.name}\n${Formatter.formatFileSize(context, item.size)}",
                            modifier = Modifier.padding(vertical = 6.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = targets.size in 1..limit, onClick = {
                open = false
                checking = true
                val deadline = SystemClock.elapsedRealtime() + CLEANUP_WINDOW_MS
                scope.launch {
                    try {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                            val target = targets.single()
                            try {
                                reportAndroid10Delete(deleteAndroid10(target, deadline), deadline)
                            } catch (error: CleanupAuthorizationRequired) {
                                if (SystemClock.elapsedRealtime() >= deadline) {
                                    onMessage(resources.getString(R.string.cloud_cleanup_timeout_one))
                                } else {
                                    val intent = IntentSenderRequest.Builder(error.sender).build()
                                    pendingAndroid10 = target
                                    awaitingAndroid10 = true
                                    launcher.launch(intent)
                                }
                            }
                            return@launch
                        }
                        val ready: List<Uri> = withTimeout(CLEANUP_WINDOW_MS) {
                            withContext(Dispatchers.IO) {
                                val verified = coroutineScope {
                                    val permits = Semaphore(2)
                                    targets.map { (item, record) ->
                                        async {
                                            permits.withPermit {
                                                if (SystemClock.elapsedRealtime() >= deadline) return@withPermit null
                                                val uri = repository.mediaStoreUri(item)
                                                if (repository.isCurrent(uri, item) && verifyForLocalCleanup(context, item, record)) {
                                                    uri to item
                                                } else null
                                            }
                                        }
                                    }.awaitAll().filterNotNull()
                                }
                                if (auth.signedInId() != accountId) return@withContext emptyList()
                                verified.filter { (uri, item) -> repository.isCurrent(uri, item) }.map { it.first }
                            }
                        }
                        if (SystemClock.elapsedRealtime() >= deadline) {
                            onMessage(resources.getString(R.string.cloud_cleanup_timeout))
                            return@launch
                        }
                        if (ready.size != targets.size) {
                            onMessage(resources.getString(R.string.cloud_cleanup_rejected))
                            return@launch
                        }
                        val request = MediaStore.createDeleteRequest(context.contentResolver, ready)
                        val intent = IntentSenderRequest.Builder(request.intentSender).build()
                        val submitted = ArrayList(ready.map(Uri::toString))
                        if (SystemClock.elapsedRealtime() >= deadline) {
                            onMessage(resources.getString(R.string.cloud_cleanup_timeout))
                            return@launch
                        }
                        pendingUris = submitted
                        launcher.launch(intent)
                    } catch (_: TimeoutCancellationException) {
                        onMessage(resources.getString(R.string.cloud_cleanup_timeout))
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        pendingUris = arrayListOf()
                        pendingAndroid10 = null
                        awaitingAndroid10 = false
                        onMessage(resources.getString(R.string.cloud_cleanup_system_error))
                    } finally {
                        checking = false
                    }
                }
            }) { Text(if (android10) stringResource(R.string.cloud_cleanup_confirm_one) else stringResource(R.string.cloud_cleanup_confirm, targets.size)) }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cloud_cancel)) } }
    )
}
