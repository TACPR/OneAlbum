package com.onealbum.app.ui

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import com.onealbum.app.R
import com.onealbum.app.backup.CloudCollection
import com.onealbum.app.backup.CloudDevice
import com.onealbum.app.backup.CloudRegistry
import com.onealbum.app.backup.CloudRegistryConflict
import com.onealbum.app.backup.CloudRegistryEntry
import com.onealbum.app.backup.CloudRegistryFailure
import kotlinx.coroutines.CancellationException

@Composable
internal fun CloudRegistryHost(
    accountId: String,
    localDeviceId: String?,
    backedUpDevices: Set<String>,
    selected: CloudRegistryCollection?,
    onSelect: (CloudRegistryCollection?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val registry = remember(context) { CloudRegistry(context) }
    var scope by remember(accountId) { mutableStateOf<CloudRegistry.Scope?>(null) }
    var devices by remember(accountId) { mutableStateOf(emptyList<CloudRegistryEntry<CloudDevice>>()) }
    var collections by remember(accountId) { mutableStateOf(emptyList<CloudRegistryEntry<CloudCollection>>()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }

    fun deviceRow(entry: CloudRegistryEntry<CloudDevice>) = CloudRegistryDevice(
        id = entry.value.id,
        name = entry.value.name,
        lastSeenAtMillis = entry.value.lastSeenAt,
        backupStatus = if (entry.value.id in backedUpDevices) resources.getString(R.string.cloud_has_backup) else resources.getString(R.string.cloud_no_backup),
        registrationStatus = resources.getString(R.string.cloud_registered),
        eTag = entry.eTag
    )
    fun collectionRow(entry: CloudRegistryEntry<CloudCollection>) =
        CloudRegistryCollection(entry.value.id, entry.value.name, entry.value.deviceIds, entry.eTag)

    LaunchedEffect(accountId, localDeviceId, refresh) {
        loading = true
        error = null
        try {
            val active = registry.open(accountId)
            val found = active.listDevices()
            val current = found.firstOrNull { it.value.id == localDeviceId }
            scope = active
            devices = found
            collections = active.listCollections()
            if (localDeviceId != null && localDeviceId in backedUpDevices) {
                val now = System.currentTimeMillis()
                if (current == null || now - current.value.lastSeenAt >= 86_400_000L) {
                    val name = current?.value?.name ?: Build.MODEL.trim().ifBlank { resources.getString(R.string.cloud_android_device) }.take(80)
                    val registered = active.saveDevice(CloudDevice(localDeviceId, name, now), current)
                    devices = found.filterNot { it.value.id == localDeviceId } + registered
                }
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: CloudRegistryFailure) {
            error = failure.message
        } catch (_: Exception) {
            error = resources.getString(R.string.cloud_registry_error)
        } finally {
            loading = false
        }
    }

    val existing = devices.map(::deviceRow)
    val registeredIds = existing.mapTo(mutableSetOf()) { it.id }
    val unregistered = (backedUpDevices + listOfNotNull(localDeviceId)).filterNot { it in registeredIds }.map { id ->
        CloudRegistryDevice(
            id = id,
            name = if (id == localDeviceId) Build.MODEL.ifBlank { resources.getString(R.string.cloud_this_device) } else resources.getString(R.string.cloud_device_id, id.takeLast(8)),
            backupStatus = if (id in backedUpDevices) resources.getString(R.string.cloud_has_backup) else resources.getString(R.string.cloud_no_backup),
            registrationStatus = resources.getString(R.string.cloud_registration_pending)
        )
    }
    CloudRegistryPanel(
        devices = existing + unregistered,
        collections = collections.map(::collectionRow),
        currentDeviceId = localDeviceId,
        selectedCollectionId = selected?.id,
        onDismiss = onDismiss,
        onSelectCollection = { id -> onSelect(collections.firstOrNull { it.value.id == id }?.let(::collectionRow)) },
        onRenameDevice = { id, name, expectedTag ->
            val active = scope
            if (active == null) CloudRegistryWriteResult.Failure(resources.getString(R.string.cloud_refresh_devices)) else {
                try {
                    val previous = devices.firstOrNull { it.value.id == id }
                    if (previous?.eTag != expectedTag) throw CloudRegistryConflict()
                    val saved = active.saveDevice(CloudDevice(id, name, System.currentTimeMillis()), previous)
                    devices = devices.filterNot { it.value.id == id } + saved
                    CloudRegistryWriteResult.Saved
                } catch (failure: CancellationException) {
                    throw failure
                } catch (_: CloudRegistryConflict) {
                    val latest = readLatest { active.listDevices() }
                    if (latest != null) devices = latest
                    CloudRegistryWriteResult.Conflict(latest?.firstOrNull { it.value.id == id }?.let(::deviceRow))
                } catch (failure: CloudRegistryFailure) {
                    CloudRegistryWriteResult.Failure(failure.message.orEmpty())
                } catch (_: Exception) {
                    CloudRegistryWriteResult.Failure(resources.getString(R.string.cloud_rename_error))
                }
            }
        },
        onSaveCollection = { draft ->
            val active = scope
            if (active == null) CloudRegistryWriteResult.Failure(resources.getString(R.string.cloud_refresh_collections)) else {
                try {
                    val previous = collections.firstOrNull { it.value.id == draft.id }
                    if (previous?.eTag != draft.eTag) throw CloudRegistryConflict()
                    val saved = active.saveCollection(CloudCollection(draft.id, draft.name, draft.memberIds), previous)
                    collections = collections.filterNot { it.value.id == draft.id } + saved
                    if (selected?.id == draft.id) onSelect(collectionRow(saved))
                    CloudRegistryWriteResult.Saved
                } catch (failure: CancellationException) {
                    throw failure
                } catch (_: CloudRegistryConflict) {
                    val latest = readLatest { active.listCollections() }
                    if (latest != null) collections = latest
                    CloudRegistryWriteResult.Conflict(latest?.firstOrNull { it.value.id == draft.id }?.let(::collectionRow))
                } catch (failure: CloudRegistryFailure) {
                    CloudRegistryWriteResult.Failure(failure.message.orEmpty())
                } catch (_: Exception) {
                    CloudRegistryWriteResult.Failure(resources.getString(R.string.cloud_collection_error))
                }
            }
        },
        loading = loading,
        error = error,
        onRefresh = { refresh++ }
    )
}

private suspend fun <T> readLatest(block: suspend () -> T): T? = try {
    block()
} catch (failure: CancellationException) {
    throw failure
} catch (_: Exception) {
    null
}
