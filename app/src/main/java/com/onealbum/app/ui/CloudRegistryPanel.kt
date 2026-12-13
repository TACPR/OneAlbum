package com.onealbum.app.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.onealbum.app.R
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

data class CloudRegistryDevice(
    val id: String,
    val name: String,
    val lastSeenAtMillis: Long? = null,
    val backupStatus: String? = null,
    val registrationStatus: String? = null,
    val eTag: String? = null
)

data class CloudRegistryCollection(
    val id: String,
    val name: String,
    val memberIds: Set<String>,
    val eTag: String? = null
)

sealed interface CloudRegistryWriteResult<out T> {
    data object Saved : CloudRegistryWriteResult<Nothing>
    data class Conflict<T>(val latest: T?) : CloudRegistryWriteResult<T>
    data class Failure(val message: String) : CloudRegistryWriteResult<Nothing>
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudRegistryPanel(
    devices: List<CloudRegistryDevice>,
    collections: List<CloudRegistryCollection>,
    currentDeviceId: String?,
    selectedCollectionId: String?,
    onDismiss: () -> Unit,
    onSelectCollection: (String?) -> Unit,
    onRenameDevice: suspend (deviceId: String, name: String, expectedETag: String?) -> CloudRegistryWriteResult<CloudRegistryDevice>,
    onSaveCollection: suspend (CloudRegistryCollection) -> CloudRegistryWriteResult<CloudRegistryCollection>,
    loading: Boolean = false,
    error: String? = null,
    onRefresh: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val orderedDevices = remember(devices, currentDeviceId) {
        devices.sortedWith(compareByDescending<CloudRegistryDevice> { it.id == currentDeviceId }.thenBy { it.name })
    }
    var rename by remember(currentDeviceId) { mutableStateOf<CloudRegistryDevice?>(null) }
    var edit by remember(currentDeviceId) { mutableStateOf<CloudRegistryCollection?>(null) }

    rename?.let { device ->
        RegistryEditor(
            title = stringResource(R.string.cloud_rename_this),
            initial = device,
            nameOf = { it.name },
            versionOf = { it.eTag },
            updateNameAndVersion = { record, name, version -> record.copy(name = name, eTag = version) },
            onSave = { onRenameDevice(it.id, it.name, it.eTag) },
            onDismiss = { rename = null }
        )
        return
    }
    edit?.let { collection ->
        RegistryEditor(
            title = if (collection.eTag == null && collections.none { it.id == collection.id }) stringResource(R.string.cloud_new_collection) else stringResource(R.string.cloud_edit_collection),
            initial = collection,
            nameOf = { it.name },
            versionOf = { it.eTag },
            updateNameAndVersion = { record, name, version -> record.copy(name = name, eTag = version) },
            onSave = onSaveCollection,
            onDismiss = { edit = null },
            content = { draft, update ->
                val knownIds = orderedDevices.mapTo(mutableSetOf()) { it.id }
                val displayedIds = orderedDevices.map { it.id } + (draft.memberIds - knownIds).sorted()
                if (displayedIds.isEmpty()) {
                    Text(stringResource(R.string.cloud_no_selectable))
                } else {
                    LazyColumn(Modifier.heightIn(max = 230.dp)) {
                        items(displayedIds, key = { it }) { id ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = id in draft.memberIds,
                                    onCheckedChange = { selected ->
                                        update(draft.copy(memberIds = if (selected) draft.memberIds + id else draft.memberIds - id))
                                    }
                                )
                                Text(registryMemberName(context, id, orderedDevices))
                            }
                        }
                    }
                }
            },
            conflictDetails = {
                val members = it.memberIds.sorted().joinToString(stringResource(R.string.cloud_name_separator)) { id -> registryMemberName(context, id, orderedDevices) }
                Text(stringResource(R.string.cloud_registry_members, members.ifEmpty { stringResource(R.string.cloud_none) }), style = MaterialTheme.typography.bodySmall,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        )
        return
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.cloud_devices_collections)) },
                    navigationIcon = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cloud_close)) } },
                    actions = {
                        if (onRefresh != null) TextButton(enabled = !loading, onClick = onRefresh) { Text(stringResource(R.string.cloud_refresh_control)) }
                    }
                )
            }
        ) { padding ->
            LazyColumn(
                Modifier.padding(padding).fillMaxSize().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (!error.isNullOrBlank()) item { Text(error, color = MaterialTheme.colorScheme.error) }
                item { Text(stringResource(R.string.cloud_devices), style = MaterialTheme.typography.titleMedium) }
                if (orderedDevices.isEmpty() && !loading) item { Text(stringResource(R.string.cloud_no_devices)) }
                items(orderedDevices, key = { "device-${it.id}" }) { device ->
                    RegistryDeviceRow(
                        device,
                        current = device.id == currentDeviceId,
                        renameEnabled = !loading && !device.eTag.isNullOrBlank(),
                        onRename = { rename = device }
                    )
                }
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.cloud_device_collections), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        TextButton(enabled = !loading, onClick = {
                            edit = CloudRegistryCollection(UUID.randomUUID().toString(), "", emptySet())
                        }) { Text(stringResource(R.string.cloud_new)) }
                    }
                }
                if (selectedCollectionId != null) item {
                    TextButton(onClick = { onSelectCollection(null) }) { Text(stringResource(R.string.cloud_clear_filter)) }
                }
                if (collections.isEmpty() && !loading) item { Text(stringResource(R.string.cloud_no_collections)) }
                items(collections, key = { "collection-${it.id}" }) { collection ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(collection.name, style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.cloud_device_count, collection.memberIds.size), style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    enabled = collection.id != selectedCollectionId,
                                    onClick = { onSelectCollection(collection.id) }
                                ) { Text(if (collection.id == selectedCollectionId) stringResource(R.string.cloud_browsing) else stringResource(R.string.cloud_browse)) }
                                TextButton(
                                    enabled = !loading && !collection.eTag.isNullOrBlank(),
                                    onClick = { edit = collection }
                                ) { Text(stringResource(R.string.cloud_edit)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RegistryDeviceRow(
    device: CloudRegistryDevice,
    current: Boolean,
    renameEnabled: Boolean,
    onRename: () -> Unit
) {
    val context = LocalContext.current
    val seen = device.lastSeenAtMillis?.let {
        val date = Date(it)
        "${DateFormat.getDateFormat(context).format(date)} ${DateFormat.getTimeFormat(context).format(date)}"
    } ?: stringResource(R.string.cloud_unknown)
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(device.name.ifBlank { device.id }, style = MaterialTheme.typography.titleSmall)
                val registration = device.registrationStatus ?: stringResource(R.string.cloud_registration_unknown)
                Text(if (current) stringResource(R.string.cloud_this_device_status, registration) else registration, style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.cloud_last_seen, seen), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.cloud_registry_backup, device.backupStatus ?: stringResource(R.string.cloud_backup_unknown)), style = MaterialTheme.typography.bodySmall)
            }
            if (current) TextButton(enabled = renameEnabled, onClick = onRename) { Text(stringResource(R.string.cloud_rename)) }
        }
    }
}

@Composable
private fun <T> RegistryEditor(
    title: String,
    initial: T,
    nameOf: (T) -> String,
    versionOf: (T) -> String?,
    updateNameAndVersion: (T, String, String?) -> T,
    onSave: suspend (T) -> CloudRegistryWriteResult<T>,
    onDismiss: () -> Unit,
    content: @Composable (T, (T) -> Unit) -> Unit = { _, _ -> },
    conflictDetails: @Composable (T) -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val saveError = stringResource(R.string.cloud_save_error)
    var draft by remember(initial) { mutableStateOf(initial) }
    var baseline by remember(initial) { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var conflict by remember { mutableStateOf<CloudRegistryWriteResult.Conflict<T>?>(null) }
    val dismiss = { if (!saving) onDismiss() }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = nameOf(draft),
                    onValueChange = { draft = updateNameAndVersion(draft, it, versionOf(draft)) },
                    label = { Text(stringResource(R.string.cloud_name)) },
                    enabled = !saving,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                content(draft) { if (!saving) draft = it }
                if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                conflict?.let { result ->
                    Text(stringResource(R.string.cloud_conflict), color = MaterialTheme.colorScheme.error)
                    val latest = result.latest
                    if (latest == null || versionOf(latest).isNullOrBlank()) {
                        Text(stringResource(R.string.cloud_latest_error))
                    } else {
                        Text(stringResource(R.string.cloud_latest_name, nameOf(latest)), style = MaterialTheme.typography.bodySmall)
                        conflictDetails(latest)
                        TextButton(onClick = {
                            baseline = latest
                            conflict = null
                        }) { Text(stringResource(R.string.cloud_use_latest)) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving && conflict == null && nameOf(draft).isNotBlank(),
                onClick = {
                    val proposal = updateNameAndVersion(draft, nameOf(draft).trim(), versionOf(baseline))
                    saving = true
                    failure = null
                    scope.launch {
                        try {
                            when (val result = onSave(proposal)) {
                                CloudRegistryWriteResult.Saved -> onDismiss()
                                is CloudRegistryWriteResult.Conflict -> conflict = result
                                is CloudRegistryWriteResult.Failure -> failure = result.message.ifBlank { saveError }
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            failure = saveError
                        } finally {
                            saving = false
                        }
                    }
                }
            ) { Text(stringResource(R.string.cloud_save)) }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = dismiss) { Text(stringResource(R.string.cloud_cancel)) } }
    )
}

private fun registryMemberName(context: Context, id: String, devices: List<CloudRegistryDevice>): String =
    devices.firstOrNull { it.id == id }?.name?.ifBlank { id } ?: context.getString(R.string.cloud_unknown_device, id)
