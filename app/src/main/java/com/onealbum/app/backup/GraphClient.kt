package com.onealbum.app.backup

import com.onealbum.app.R
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import com.onealbum.app.data.MediaItem
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class CloudMedia(
    val id: String,
    val name: String,
    val displayName: String,
    val size: Long,
    val mimeType: String,
    val createdAt: String,
    val downloadUrl: String,
    val isVideo: Boolean,
    val metadataDownloadUrl: String = "",
    val metadataItemId: String = "",
    val sourceDeviceId: String? = null,
    val driveId: String? = null,
    val parentId: String? = null,
    val eTag: String? = null,
    val albumPath: String? = null,
    val photoTakenAt: String? = null,
    val fileCreatedAt: String? = null,
    val modifiedAt: String? = null
)

data class CloudFolder(val id: String, val name: String, val displayPath: String)
data class DriveQuota(val used: Long, val total: Long)
private class GraphFailure(val status: Int, message: String) : IllegalStateException(message)
data class UploadResult(
    val remoteId: String,
    val metadataUploaded: Boolean,
    val verification: BackupVerification? = null
)

data class BackupMetadata(
    val version: Int = 1,
    val remoteId: String,
    val mediaKey: String,
    val displayName: String,
    val relativePath: String,
    val volumeName: String,
    val mimeType: String,
    val size: Long,
    val dateTaken: Long,
    val dateModifiedSeconds: Long,
    val sha256: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", version)
        .put("remoteId", remoteId)
        .put("mediaKey", mediaKey)
        .put("displayName", displayName)
        .put("relativePath", relativePath)
        .put("volumeName", volumeName)
        .put("mimeType", mimeType)
        .put("size", size)
        .put("dateTaken", dateTaken)
        .put("dateModifiedSeconds", dateModifiedSeconds)
        .put("sha256", sha256)

    companion object {
        fun fromJson(json: JSONObject) = BackupMetadata(
            version = json.optInt("version", 1),
            remoteId = json.optString("remoteId"),
            mediaKey = json.optString("mediaKey"),
            displayName = json.optString("displayName"),
            relativePath = json.optString("relativePath"),
            volumeName = json.optString("volumeName", "external_primary"),
            mimeType = json.optString("mimeType", "application/octet-stream"),
            size = json.optLong("size"),
            dateTaken = json.optLong("dateTaken"),
            dateModifiedSeconds = json.optLong("dateModifiedSeconds"),
            sha256 = json.optString("sha256")
        )
    }
}

class GraphClient(
    private val context: Context,
    private val accessToken: String,
    private val sessionAccountId: String? = null
) {
    private val resolver = context.contentResolver

    companion object {
        private const val GRAPH = "https://graph.microsoft.com/v1.0"
        private const val ROOT_ID = "root"
        private const val MANAGEMENT_FOLDER = ".onealbum"
        private const val METADATA_FOLDER = "metadata"
        private val DEVICE_UUID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)
    }

    fun ensureDefaultDestination(accountKey: String = "default"): BackupDestination {
        check(sessionAccountId == accountKey && accountKey != "default") { context.getString(R.string.cloud_graph_bind) }
        val drive = driveId()
        val path = devicePath()
        val folder = ensureManagedPath(drive, path)
        return BackupDestination(folder.getString("id"), "/${path.joinToString("/")}", accountKey, drive)
    }

    fun findDefaultDestination(accountKey: String): BackupDestination? {
        val drive = driveId()
        val path = devicePath()
        if (readPath(drive, path) == null) return null
        return BackupDestination(requiredFolder(drive, path), "/${path.joinToString("/")}", accountKey, drive)
    }

    fun validateDestination(destination: BackupDestination): BackupDestination {
        if (destination.folderId == ROOT_ID) return destination.copy(displayPath = "/")
        val json = getJson("$GRAPH/me/drive/items/${Uri.encode(destination.folderId)}?\$select=id,name,parentReference")
        return destination.copy(
            folderId = json.getString("id"),
            displayPath = destination.displayPath.ifBlank { "/${json.optString("name")}" }
        )
    }

    fun listFolders(parentId: String = ROOT_ID, parentPath: String = "/"): List<CloudFolder> =
        listChildren(parentId).mapNotNull { item ->
            if (!item.has("folder")) return@mapNotNull null
            val name = item.optString("name")
            CloudFolder(
                id = item.getString("id"),
                name = name,
                displayPath = joinPath(parentPath, name)
            )
        }.sortedBy { it.name.lowercase() }

    @Suppress("UNUSED_PARAMETER")
    fun createFolder(parentId: String, parentPath: String, name: String): CloudFolder =
        error(context.getString(R.string.cloud_graph_current_device_only))

    @Suppress("UNUSED_PARAMETER")
    fun migrateChildren(source: BackupDestination, target: BackupDestination, onProgress: (Int, Int) -> Unit = { _, _ -> }): Unit =
        error(context.getString(R.string.cloud_graph_legacy_readonly))

    fun quota(): DriveQuota {
        val quota = getJson("$GRAPH/me/drive?\$select=quota").getJSONObject("quota")
        return DriveQuota(quota.optLong("used"), quota.optLong("total"))
    }

    suspend fun refreshCloudIndex(destination: BackupDestination? = null): List<CloudMedia> =
        withContext(Dispatchers.IO) {
            val account = requireIndexAccount()
            val drive = driveId()
            val root = getJson("${driveRoot(drive)}?\$select=id").getString("id")
            val store = CloudIndexStore(context, account, drive)
            val coroutine = currentCoroutineContext()
            CloudIndexStore.refreshLock.withLock {
                val legacy = destination?.takeIf { it.accountKey == account && (it.driveId.isBlank() || it.driveId == drive) }
                val legacyId = legacy?.folderId?.takeIf { it.isNotBlank() }
                val previous = CloudIndexStore.fileLock.withLock { store.read() }
                val baseline = previous?.takeIf { it.rootId == root }?.cursor?.let { uploadFingerprint(it) }
                val checkpoint = store.readCheckpoint(root, legacyId, baseline)
                if (checkpoint != null) Log.i("OneAlbumDelta", "Resuming index after ${checkpoint.visited.size} pages")
                var pages = 0
                val initial = "${driveRoot(drive)}/delta?\$top=500&\$select=id,name,size,file,folder,deleted,remoteItem,parentReference,eTag,photo,fileSystemInfo,createdDateTime,lastModifiedDateTime"
                val snapshot = syncCloudDelta(
                    initial, root, previous, { requireCloudDeltaLink(it, drive) },
                    legacyId,
                    loadChildren = { parent ->
                        coroutine.ensureActive()
                        listChildren(parent, indexItemEndpoint(drive, parent)).mapNotNull { item ->
                            parseDeltaChange(item, drive).node?.takeIf { belongsTo(item, drive, parent) }
                        }
                    },
                    checkpoint = checkpoint,
                    saveCheckpoint = { progress ->
                        coroutine.ensureActive()
                        store.saveCheckpoint(root, legacyId, baseline, progress)
                    },
                    discardCheckpoint = store::discardCheckpoint
                ) { url ->
                    coroutine.ensureActive()
                    fetchCloudDeltaPage(url, drive).also {
                        pages++
                        if (pages % 25 == 0) Log.i("OneAlbumDelta", "Read $pages index pages")
                    }
                }
                coroutine.ensureActive()
                CloudIndexStore.fileLock.withLock {
                    coroutine.ensureActive()
                    store.commit(snapshot)
                }
                snapshot.media(drive, legacy).also { media ->
                    Log.i("OneAlbumDelta", "Committed index (hadBaseline=${previous?.rootId == root}, pages=$pages, media=${media.size})")
                }
            }
        }

    suspend fun readCloudIndex(destination: BackupDestination? = null): List<CloudMedia>? =
        withContext(Dispatchers.IO) {
            val account = requireIndexAccount()
            val drive = driveId()
            CloudIndexStore.fileLock.withLock {
                CloudIndexStore(context, account, drive).read()
            }?.media(drive, destination?.takeIf { it.accountKey == account && (it.driveId.isBlank() || it.driveId == drive) })
        }

    suspend fun resolveCloudMedia(item: CloudMedia): CloudMedia = withContext(Dispatchers.IO) {
        requireIndexAccount()
        val drive = driveId()
        val parent = checkNotNull(item.parentId) { context.getString(R.string.cloud_graph_missing_parent) }
        check(item.driveId == drive) { context.getString(R.string.cloud_graph_wrong_drive) }
        val current = getJson(indexItemEndpoint(drive, item.id))
        val currentTag = current.cloudString("eTag")
        check(belongsTo(current, drive, parent) && current.optString("id") == item.id &&
            current.optString("name") == item.name && current.optLong("size", -1) == item.size &&
            current.optJSONObject("file")?.cloudString("mimeType") == item.mimeType &&
            (item.eTag == null || currentTag == item.eTag)
        ) { context.getString(R.string.cloud_graph_item_changed) }
        val sidecarUrl = if (item.metadataItemId.isBlank()) "" else try {
            val sidecar = getJson(indexItemEndpoint(drive, item.metadataItemId))
            val metaParent = sidecar.optJSONObject("parentReference")?.cloudString("id")
            if (metaParent == null || !belongsTo(sidecar, drive, metaParent) || sidecar.optString("name") != "${item.id}.json") ""
            else {
                val metaFolder = getJson(indexItemEndpoint(drive, metaParent))
                val managementId = metaFolder.optJSONObject("parentReference")?.cloudString("id")
                if (managementId == null || !belongsTo(metaFolder, drive, managementId) ||
                    !isFolder(metaFolder) || !metaFolder.optString("name").equals(METADATA_FOLDER, true)
                ) "" else {
                    val management = getJson(indexItemEndpoint(drive, managementId))
                    if (isFolder(management) && belongsTo(management, drive, parent) &&
                        management.optString("name").equals(MANAGEMENT_FOLDER, true)
                    ) safeMediaUrl(sidecar) else ""
                }
            }
        } catch (error: GraphFailure) {
            if (error.status == 404) "" else throw error
        }
        item.copy(downloadUrl = safeMediaUrl(current), metadataDownloadUrl = sidecarUrl, eTag = currentTag)
    }

    private fun requireIndexAccount(): String =
        checkNotNull(sessionAccountId?.takeIf { it.isNotBlank() && it != "default" }) { context.getString(R.string.cloud_graph_require_account) }

    private fun indexItemEndpoint(drive: String, item: String) =
        "$GRAPH/drives/${Uri.encode(drive)}/items/${Uri.encode(item)}"

    private fun safeMediaUrl(item: JSONObject): String {
        val address = item.cloudString("@microsoft.graph.downloadUrl") ?: return ""
        val url = runCatching { URL(address) }.getOrNull()
        return if (url?.protocol == "https" && url.userInfo == null && url.host.isNotBlank()) address else ""
    }

    private fun fetchCloudDeltaPage(url: String, drive: String): CloudDeltaPage {
        val call = connection(url, "GET", true)
        try {
            val status = call.responseCode
            if (status == 410) throw CloudDeltaReset(call.getHeaderField("Location")?.takeIf { it.isNotBlank() })
            if (status !in 200..299) {
                Log.w("OneAlbumDelta", "Delta HTTP status $status")
                throw graphError(call)
            }
            val body = call.inputStream.bufferedReader().use { JSONObject(it.readText()) }
            val values = body.getJSONArray("value")
            val changes = List(values.length()) { parseDeltaChange(values.getJSONObject(it), drive) }
            return CloudDeltaPage(changes, body.cloudString("@odata.nextLink"), body.cloudString("@odata.deltaLink"))
        } catch (_: IOException) {
            throw IOException(context.getString(R.string.cloud_graph_delta_interrupted))
        } finally {
            call.disconnect()
        }
    }

    private fun parseDeltaChange(item: JSONObject, drive: String): CloudDeltaChange {
        val id = item.getString("id")
        val parent = item.optJSONObject("parentReference")
        val parentDrive = parent?.cloudString("driveId")
        if (!item.isNull("deleted") || !item.isNull("remoteItem") || parentDrive != null && parentDrive != drive) {
            return CloudDeltaChange(id, null)
        }
        val file = item.optJSONObject("file")
        val folder = when {
            isFolder(item) -> true
            file != null -> false
            else -> null
        }
        return CloudDeltaChange(id, CloudIndexNode(
            id = id, parentId = parent?.cloudString("id"), name = item.cloudString("name"), folder = folder,
            mime = file?.cloudString("mimeType"), size = item.optLong("size", -1).takeIf { it >= 0 },
            tag = item.cloudString("eTag"), createdAt = item.cloudString("createdDateTime"),
            photoTakenAt = item.optJSONObject("photo")?.cloudString("takenDateTime"),
            fileCreatedAt = item.optJSONObject("fileSystemInfo")?.cloudString("createdDateTime"),
            modifiedAt = item.cloudString("lastModifiedDateTime")
        ))
    }

    fun listCloudMedia(destination: BackupDestination? = null): List<CloudMedia> {
        val drive = driveId()
        val folders = linkedMapOf<String, MediaFolder>()
        readPath(drive, listOf("OneAlbum"))?.takeIf(::isFolder)?.let {
            folders[it.getString("id")] = MediaFolder("/OneAlbum")
        }
        readPath(drive, listOf("PhotoLibrary", "Devices"))?.takeIf(::isFolder)?.let { devices ->
            val parentId = devices.getString("id")
            listChildren(parentId).filter {
                isFolder(it) && DEVICE_UUID.matches(it.optString("name")) && belongsTo(it, drive, parentId)
            }.forEach {
                val device = it.getString("name")
                folders[it.getString("id")] = MediaFolder("/PhotoLibrary/Devices/$device", device.lowercase())
            }
        }
        if (destination != null && destination.folderId.isNotBlank() && destination.folderId !in folders &&
            (destination.driveId.isBlank() || destination.driveId == drive)
        ) {
            try {
                val legacy = validateDestination(destination)
                folders[legacy.folderId] = MediaFolder(legacy.displayPath)
            } catch (error: GraphFailure) {
                if (error.status != 404) throw error
            }
        }
        return folders.flatMap { (id, folder) -> listFolderMedia(drive, id, folder) }
            .distinctBy { it.id }.sortedByDescending { it.createdAt }
    }

    private data class MediaFolder(val displayPath: String, val deviceId: String? = null)

    private fun listFolderMedia(drive: String, folderId: String, folder: MediaFolder): List<CloudMedia> {
        val children = listChildren(folderId)
        val management = children.firstOrNull {
            it.has("folder") && it.optString("name") == MANAGEMENT_FOLDER
        }
        val metadataByRemoteId = mutableMapOf<String, Pair<String, String>>()
        if (management != null) {
            val metadataFolder = listChildren(management.getString("id")).firstOrNull {
                it.has("folder") && it.optString("name") == METADATA_FOLDER
            }
            if (metadataFolder != null) {
                listChildren(metadataFolder.getString("id")).forEach { meta ->
                    val remoteId = meta.optString("name").removeSuffix(".json")
                    metadataByRemoteId[remoteId] = meta.optString("@microsoft.graph.downloadUrl") to meta.optString("id")
                }
            }
        }
        return children.mapNotNull { item ->
            if (!belongsTo(item, drive, folderId)) return@mapNotNull null
            val file = item.optJSONObject("file") ?: return@mapNotNull null
            val mime = file.optString("mimeType", "application/octet-stream")
            if (!mime.startsWith("image/") && !mime.startsWith("video/")) return@mapNotNull null
            val name = item.optString("name")
            val id = item.getString("id")
            val metadata = metadataByRemoteId[id]
            CloudMedia(
                id = id,
                name = name,
                displayName = cloudDisplayName(name),
                size = item.optLong("size"),
                mimeType = mime,
                createdAt = item.optString("createdDateTime"),
                downloadUrl = item.optString("@microsoft.graph.downloadUrl"),
                isVideo = mime.startsWith("video/"),
                metadataDownloadUrl = metadata?.first.orEmpty(),
                metadataItemId = metadata?.second.orEmpty(),
                sourceDeviceId = folder.deviceId,
                driveId = drive,
                parentId = folderId,
                eTag = item.optString("eTag").takeIf { it.isNotBlank() },
                albumPath = folder.displayPath,
                photoTakenAt = item.optJSONObject("photo")?.cloudString("takenDateTime"),
                fileCreatedAt = item.optJSONObject("fileSystemInfo")?.cloudString("createdDateTime"),
                modifiedAt = item.cloudString("lastModifiedDateTime")
            )
        }.sortedByDescending { it.createdAt }
    }

    fun downloadToDevice(item: CloudMedia): Uri {
        require(item.downloadUrl.isNotBlank()) { context.getString(R.string.cloud_graph_expired_url) }
        val metadata = loadMetadata(item)
        val displayName = metadata?.displayName?.takeIf { it.isNotBlank() } ?: item.displayName
        val mimeType = metadata?.mimeType?.takeIf { it.isNotBlank() } ?: item.mimeType
        val isVideo = mimeType.startsWith("video/")
        val preferredPath = safeRestoreRelativePath(metadata?.relativePath.orEmpty(), isVideo)
        val fallbackPath = if (isVideo) "Movies/OneAlbum/Recovered/" else "Pictures/OneAlbum/Recovered/"
        val volume = if (Build.VERSION.SDK_INT >= 29) {
            val available = MediaStore.getExternalVolumeNames(context)
            metadata?.volumeName?.takeIf { it in available } ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
        } else "external"
        val collection = collectionUri(isVideo, volume)
        return runCatching {
            restoreIntoCollection(item, metadata, collection, displayName, mimeType, preferredPath.ifBlank { fallbackPath })
        }.getOrElse {
            restoreIntoCollection(item, metadata, collectionUri(isVideo, "external_primary"), displayName, mimeType, fallbackPath)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun deleteCloudItem(item: CloudMedia): Unit = error(context.getString(R.string.cloud_graph_keep_original))

    fun upload(item: MediaItem, destination: BackupDestination): UploadResult {
        check(item.size > 0 && sessionAccountId != null && destination.accountKey == sessionAccountId) {
            context.getString(R.string.cloud_graph_invalid_source)
        }
        val path = devicePath()
        val drive = driveId()
        require(destination.driveId == drive && destination.displayPath == "/${path.joinToString("/")}") {
            context.getString(R.string.cloud_graph_invalid_destination)
        }
        check(requiredFolder(drive, path) == destination.folderId) { context.getString(R.string.cloud_graph_changed_device_dir) }
        val sourceHash = localDigest(item)
        val name = buildRemoteName(item, sourceHash)
        val remoteId = uploadNew(
            UploadBinding(
                UploadScope(sessionAccountId, drive, destination.folderId),
                uploadSlot(item.uri.toString()), destination.folderId, path + name, item.size, sourceHash
            ),
            item.mimeType
        ) { resolver.openInputStream(item.uri) ?: error(context.getString(R.string.cloud_graph_read_source)) }
        val tag = verifiedFile(drive, path + name, destination.folderId, remoteId, item.size, sourceHash)
        val evidence = BackupVerification(
            destination.accountKey, drive, path.last(), destination.folderId, remoteId, tag,
            item.uri.toString(), item.size, sourceHash
        )
        val metadata = BackupMetadata(
            remoteId = remoteId,
            mediaKey = item.key,
            displayName = item.name,
            relativePath = item.relativePath,
            volumeName = item.volumeName,
            mimeType = item.mimeType,
            size = item.size,
            dateTaken = item.dateTaken,
            dateModifiedSeconds = item.dateModifiedSeconds,
            sha256 = sourceHash
        )
        uploadMetadata(destination, path, metadata, item.uri.toString())
        check(currentTag(drive, path + name, destination.folderId, remoteId, item.size) == tag) {
            context.getString(R.string.cloud_graph_metadata_changed)
        }
        return UploadResult(remoteId, true, evidence)
    }

    @Suppress("UNUSED_PARAMETER")
    fun backfillMetadata(item: MediaItem, destination: BackupDestination, remoteId: String): Unit =
        error(context.getString(R.string.cloud_graph_legacy_metadata_readonly))

    private fun uploadMetadata(
        destination: BackupDestination, path: List<String>, metadata: BackupMetadata, sourceUri: String
    ) {
        val folderPath = path + listOf(MANAGEMENT_FOLDER, METADATA_FOLDER)
        val folderId = ensureManagedPath(destination.driveId, folderPath, destination.folderId).getString("id")
        val bytes = metadata.toJson().toString().toByteArray()
        val filePath = folderPath + "${metadata.remoteId}.json"
        val digest = bytes.inputStream().use { digestSha256(it, bytes.size.toLong()) }
        val id = uploadNew(
            UploadBinding(
                UploadScope(destination.accountKey, destination.driveId, destination.folderId),
                uploadSlot(sourceUri, sidecar = true), folderId, filePath, bytes.size.toLong(), digest
            ),
            "application/json"
        ) { bytes.inputStream() }
        verifiedFile(destination.driveId, filePath, folderId, id, bytes.size.toLong(), digest)
    }

    private fun loadMetadata(item: CloudMedia): BackupMetadata? {
        if (item.metadataDownloadUrl.isBlank()) return null
        return runCatching {
            val text = URL(item.metadataDownloadUrl).openStream().bufferedReader().use { it.readText() }
            BackupMetadata.fromJson(JSONObject(text))
        }.getOrNull()
    }

    private fun restoreIntoCollection(
        item: CloudMedia,
        metadata: BackupMetadata?,
        collection: Uri,
        originalName: String,
        mimeType: String,
        relativePath: String
    ): Uri {
        val existing = findExisting(collection, originalName, relativePath)
        if (existing != null && metadata?.sha256?.isNotBlank() == true && sha256(existing) == metadata.sha256) {
            return existing
        }
        val displayName = if (existing == null) originalName else uniqueName(collection, originalName, relativePath)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            metadata?.dateTaken?.takeIf { it > 0 }?.let { put(MediaStore.Images.Media.DATE_TAKEN, it) }
            metadata?.dateModifiedSeconds?.takeIf { it > 0 }?.let { put(MediaStore.MediaColumns.DATE_MODIFIED, it) }
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val target = resolver.insert(collection, values) ?: error(context.getString(R.string.cloud_graph_create_local))
        try {
            URL(item.downloadUrl).openConnection().apply {
                connectTimeout = 30_000
                readTimeout = 120_000
            }.getInputStream().use { input ->
                resolver.openOutputStream(target)?.use { output -> input.copyTo(output, 256 * 1024) }
                    ?: error(context.getString(R.string.cloud_graph_write_local))
            }
            if (Build.VERSION.SDK_INT >= 29) {
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(target, values, null, null)
            }
        } catch (error: Exception) {
            resolver.delete(target, null, null)
            throw error
        }
        return target
    }

    private fun findExisting(collection: Uri, name: String, relativePath: String): Uri? {
        val selection = if (Build.VERSION.SDK_INT >= 29) {
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?"
        } else "${MediaStore.MediaColumns.DISPLAY_NAME}=?"
        val args = if (Build.VERSION.SDK_INT >= 29) arrayOf(name, relativePath) else arrayOf(name)
        return resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), selection, args, null)?.use {
            if (it.moveToFirst()) ContentUris.withAppendedId(collection, it.getLong(0)) else null
        }
    }

    private fun uniqueName(collection: Uri, original: String, relativePath: String): String {
        val dot = original.lastIndexOf('.')
        val stem = if (dot > 0) original.substring(0, dot) else original
        val extension = if (dot > 0) original.substring(dot) else ""
        for (index in 1..999) {
            val candidate = "$stem（恢复 $index）$extension"
            if (findExisting(collection, candidate, relativePath) == null) return candidate
        }
        return "${stem}_恢复_${System.currentTimeMillis()}$extension"
    }

    private fun collectionUri(isVideo: Boolean, volume: String): Uri = if (Build.VERSION.SDK_INT >= 29) {
        if (isVideo) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
    } else {
        if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    }

    private fun devicePath() = listOf("PhotoLibrary", "Devices", backupDeviceId(context))

    private fun driveId(): String = getJson("$GRAPH/me/drive?\$select=id").getString("id")

    private fun driveRoot(drive: String) = "$GRAPH/drives/${Uri.encode(drive)}/root"

    private fun atPath(drive: String, path: List<String>): String =
        if (path.isEmpty()) driveRoot(drive) else "${driveRoot(drive)}:/${path.joinToString("/") { Uri.encode(it) }}"

    private fun readPath(drive: String, path: List<String>): JSONObject? =
        try {
            getJson(atPath(drive, path) + "?\$select=id,name,size,file,folder,eTag,parentReference")
        } catch (error: GraphFailure) {
            if (error.status == 404) null else throw error
        }

    private fun isFolder(json: JSONObject): Boolean = json.optJSONObject("folder") != null

    private fun belongsTo(json: JSONObject, drive: String, parent: String): Boolean {
        val reference = json.optJSONObject("parentReference") ?: return false
        return reference.optString("driveId") == drive && reference.optString("id") == parent
    }

    private fun requiredFolder(drive: String, path: List<String>): String {
        var parent = readPath(drive, emptyList())?.takeIf(::isFolder)?.getString("id")
            ?: error(context.getString(R.string.cloud_graph_root_unavailable))
        for (depth in 1..path.size) {
            val folder = readPath(drive, path.take(depth)) ?: error(context.getString(R.string.cloud_graph_folder_missing))
            check(isFolder(folder) && belongsTo(folder, drive, parent)) { context.getString(R.string.cloud_graph_folder_owner_changed) }
            parent = folder.getString("id")
        }
        return parent
    }

    private fun ensureManagedPath(drive: String, path: List<String>, expectedDevice: String? = null): JSONObject {
        var parent = readPath(drive, emptyList())?.takeIf(::isFolder) ?: error(context.getString(R.string.cloud_graph_root_unavailable))
        path.forEachIndexed { index, name ->
            val prefix = path.take(index + 1)
            val parentId = parent.getString("id")
            parent = readPath(drive, prefix) ?: run {
                check(expectedDevice == null || index >= 3) { context.getString(R.string.cloud_graph_changed_device_dir) }
                val parentPath = atPath(drive, prefix.dropLast(1)) + if (index == 0) "" else ":"
                try {
                    val body = JSONObject().put("name", name).put("folder", JSONObject())
                        .put("@microsoft.graph.conflictBehavior", "fail")
                    postJson("$parentPath/children", body)
                } catch (error: GraphFailure) {
                    if (error.status != 409) throw error
                }
                readPath(drive, prefix) ?: error(context.getString(R.string.cloud_graph_confirm_folder))
            }
            check(isFolder(parent) && parent.optString("name").equals(name, true) && belongsTo(parent, drive, parentId)) {
                context.getString(R.string.cloud_graph_folder_conflict)
            }
            if (index == 2 && expectedDevice != null) {
                check(parent.getString("id") == expectedDevice) { context.getString(R.string.cloud_graph_changed_device_dir) }
            }
        }
        return parent
    }

    private fun uploadNew(binding: UploadBinding, mimeType: String, open: () -> InputStream): String {
        val drive = binding.scope.driveId
        val path = binding.path
        fun recover(): String? {
            val existing = readPath(drive, path) ?: return null
            val id = existing.getString("id")
            verifiedFile(drive, path, binding.parentId, id, binding.size, binding.sourceSha256)
            return id
        }
        check(requiredFolder(drive, path.dropLast(1)) == binding.parentId) { context.getString(R.string.cloud_graph_target_changed) }
        val records = EncryptedUploadSessions(context)
        val resumable = ResumableUpload(records, ::queryUploadSession) { url, offset, bytes, count ->
            putUploadChunk(url, offset, bytes, count, binding.size, mimeType)
        }
        return try {
            resumable.upload(binding, { BufferedInputStream(open()) }, ::recover) {
                check(requiredFolder(drive, path.dropLast(1)) == binding.parentId) { context.getString(R.string.cloud_graph_target_changed) }
                val body = JSONObject().put("item", JSONObject().put("@microsoft.graph.conflictBehavior", "fail"))
                val session = postJson("${atPath(drive, path)}:/createUploadSession", body)
                session.optString("uploadUrl").also(::requireUploadUrl)
            }
        } catch (error: GraphFailure) {
            if (error.status != 409 && error.status != 412) throw error
            records.remove(binding)
            recover() ?: throw error
        }
    }

    private fun queryUploadSession(url: String): List<String> =
        uploadSessionCall(url, "GET") { call ->
            if (call.responseCode != 200) throw graphError(call)
            sessionRanges(call.inputStream.bufferedReader().use { JSONObject(it.readText()) })
        }

    private fun putUploadChunk(
        url: String, offset: Long, bytes: ByteArray, count: Int, size: Long, mimeType: String
    ): ChunkResult = uploadSessionCall(url, "PUT") { call ->
        call.setRequestProperty("Content-Type", mimeType)
        call.setRequestProperty("Content-Range", "bytes $offset-${offset + count - 1}/$size")
        call.setFixedLengthStreamingMode(count)
        call.outputStream.use { it.write(bytes, 0, count) }
        val status = call.responseCode
        if (status !in setOf(200, 201, 202)) throw graphError(call)
        val body = call.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        if (status == 202) ChunkResult.Pending(sessionRanges(body))
        else ChunkResult.Complete(body.getString("id"))
    }

    private fun sessionRanges(body: JSONObject): List<String> {
        val ranges = body.getJSONArray("nextExpectedRanges")
        return List(ranges.length()) { ranges.getString(it) }
    }

    private fun requireUploadUrl(value: String) {
        val url = runCatching { URL(value) }.getOrNull()
        check(url != null && url.protocol == "https" && url.userInfo == null && url.host.isNotBlank()) {
            context.getString(R.string.cloud_graph_upload_url)
        }
    }

    private fun <T> uploadSessionCall(url: String, method: String, run: (HttpURLConnection) -> T): T {
        requireUploadUrl(url)
        val call = connection(url, method, authenticated = false)
        try {
            return run(call)
        } catch (error: GraphFailure) {
            when (error.status) {
                404, 410 -> throw UploadSessionFailure(UploadSessionProblem.EXPIRED)
                416 -> throw UploadSessionFailure(UploadSessionProblem.RANGE_REJECTED)
                else -> throw error
            }
        } catch (_: IOException) {
            throw IOException(context.getString(R.string.cloud_graph_upload_interrupted))
        } catch (_: org.json.JSONException) {
            throw IOException(context.getString(R.string.cloud_graph_upload_response))
        } finally {
            call.disconnect()
        }
    }

    internal fun verifyRecordedBackup(item: MediaItem, evidence: BackupVerification): Boolean {
        val path = devicePath()
        if (sessionAccountId != evidence.accountKey || path.last() != evidence.deviceId || driveId() != evidence.driveId) return false
        if (requiredFolder(evidence.driveId, path) != evidence.parentId) return false
        if (!evidence.matchesSource(item.uri.toString(), item.size)) return false
        val cloudPath = path + buildRemoteName(item, evidence.sha256)
        verifiedFile(evidence.driveId, cloudPath, evidence.parentId, evidence.remoteId, item.size, evidence.sha256, evidence.eTag)
        return localDigest(item) == evidence.sha256 &&
            currentTag(evidence.driveId, cloudPath, evidence.parentId, evidence.remoteId, item.size) == evidence.eTag
    }

    private fun verifiedFile(
        drive: String, path: List<String>, parent: String, id: String, size: Long, hash: String,
        expectedTag: String? = null
    ): String {
        val before = currentTag(drive, path, parent, id, size)
        check(expectedTag == null || before == expectedTag) { context.getString(R.string.cloud_graph_version_changed) }
        val endpoint = "$GRAPH/drives/${Uri.encode(drive)}/items/${Uri.encode(id)}/content"
        val remoteHash = readContentDigest(endpoint, size)
        check(remoteHash == hash && currentTag(drive, path, parent, id, size) == before) {
            context.getString(R.string.cloud_graph_hash_mismatch)
        }
        return before
    }

    private fun currentTag(drive: String, path: List<String>, parent: String, id: String, size: Long): String {
        val endpoint = "$GRAPH/drives/${Uri.encode(drive)}/items/${Uri.encode(id)}"
        val item = getJson("$endpoint?\$select=id,name,size,file,eTag,parentReference")
        val version = item.optString("eTag")
        val actual = RemoteBackupVersion(
            item.optString("id"), item.optString("name"), item.optLong("size", -1),
            item.optJSONObject("file") != null, item.optJSONObject("parentReference")?.optString("driveId"),
            item.optJSONObject("parentReference")?.optString("id"), version
        )
        check(actual.matches(id, path.last(), size, drive, parent) && readPath(drive, path)?.optString("id") == id
        ) { context.getString(R.string.cloud_graph_verify_remote) }
        return version
    }

    private fun readContentDigest(endpoint: String, size: Long): String {
        var url = URL(endpoint)
        var authenticated = true
        repeat(6) {
            val call = connection(url.toString(), "GET", authenticated)
            try {
                call.readTimeout = 120_000
                when (call.responseCode) {
                    200 -> return call.inputStream.use { digestSha256(it, size) }
                    301, 302, 303, 307, 308 -> {
                        val location = call.getHeaderField("Location") ?: error(context.getString(R.string.cloud_graph_redirect_address))
                        url = URL(url, location)
                        authenticated = false
                    }
                    else -> throw graphError(call)
                }
            } finally {
                call.disconnect()
            }
        }
        error(context.getString(R.string.cloud_graph_redirect_limit))
    }

    private fun postJson(url: String, body: JSONObject): JSONObject {
        val call = connection(url, "POST", true)
        try {
            call.setRequestProperty("Content-Type", "application/json")
            call.outputStream.use { it.write(body.toString().toByteArray()) }
            if (call.responseCode !in 200..299) throw graphError(call)
            return call.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } finally {
            call.disconnect()
        }
    }

    private fun localDigest(item: MediaItem): String =
        resolver.openInputStream(item.uri)?.use { digestSha256(it, item.size) } ?: error(context.getString(R.string.cloud_graph_read_source))

    private fun listChildren(parentId: String, endpoint: String = parentEndpoint(parentId)): List<JSONObject> {
        var next: String? = "$endpoint/children?\$top=200&\$select=id,name,size,file,folder,video,photo,fileSystemInfo,createdDateTime,lastModifiedDateTime,eTag,parentReference,@microsoft.graph.downloadUrl"
        val result = mutableListOf<JSONObject>()
        val visited = mutableSetOf<String>()
        while (next != null) {
            check(visited.add(next)) { context.getString(R.string.cloud_graph_repeated_page) }
            val json = getJson(next)
            val values = json.getJSONArray("value")
            for (index in 0 until values.length()) result += values.getJSONObject(index)
            next = json.optString("@odata.nextLink").takeIf { it.isNotBlank() }
        }
        return result
    }

    private fun getJson(url: String): JSONObject {
        val connection = connection(url, "GET", true)
        try {
            if (connection.responseCode !in 200..299) throw graphError(connection)
            return connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }

    private fun parentEndpoint(parentId: String): String =
        if (parentId == ROOT_ID) "$GRAPH/me/drive/root" else "$GRAPH/me/drive/items/${Uri.encode(parentId)}"

    private fun connection(url: String, method: String, authenticated: Boolean): HttpURLConnection {
        val endpoint = URL(url)
        check(endpoint.protocol == "https" && endpoint.userInfo == null) { context.getString(R.string.cloud_graph_invalid_url) }
        check(!authenticated || isGraphEndpoint(endpoint)) { context.getString(R.string.cloud_graph_invalid_api_url) }
        return (endpoint.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            doOutput = method == "POST" || method == "PUT"
            connectTimeout = 30_000
            readTimeout = if (method == "PUT") 120_000 else 30_000
            if (authenticated) setRequestProperty("Authorization", "Bearer $accessToken")
            if (authenticated) setRequestProperty("Accept", "application/json")
        }
    }

    private fun graphError(connection: HttpURLConnection) = GraphFailure(connection.responseCode, context.getString(R.string.cloud_graph_http_failed, connection.responseCode))

    private fun buildRemoteName(item: MediaItem, hash: String): String =
        backupRemoteName(item.dateModifiedSeconds, item.isVideo, item.id, item.name, item.uri.toString(), hash)

    private fun sha256(uri: Uri): String {
        val digest = MessageDigest.getInstance("SHA-256")
        resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        } ?: return ""
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun joinPath(parent: String, name: String): String =
        if (parent == "/") "/$name" else "${parent.trimEnd('/')}/$name"
}
