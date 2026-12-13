package com.onealbum.app.backup

import java.net.URI
import java.net.URLDecoder

internal data class CloudIndexNode(
    val id: String,
    val parentId: String? = null,
    val name: String? = null,
    val folder: Boolean? = null,
    val mime: String? = null,
    val size: Long? = null,
    val tag: String? = null,
    val createdAt: String? = null,
    val photoTakenAt: String? = null,
    val fileCreatedAt: String? = null,
    val modifiedAt: String? = null
) {
    fun merge(older: CloudIndexNode?) = if (older == null) this else copy(
        parentId = parentId ?: older.parentId,
        name = name ?: older.name,
        folder = folder ?: older.folder,
        mime = mime ?: older.mime,
        size = size ?: older.size,
        tag = tag ?: older.tag,
        createdAt = createdAt ?: older.createdAt,
        photoTakenAt = photoTakenAt ?: older.photoTakenAt,
        fileCreatedAt = fileCreatedAt ?: older.fileCreatedAt,
        modifiedAt = modifiedAt ?: older.modifiedAt
    )
}

internal data class CloudDeltaChange(val id: String, val node: CloudIndexNode?)
internal data class CloudDeltaPage(val changes: List<CloudDeltaChange>, val next: String?, val cursor: String?)
internal class CloudDeltaReset(val restart: String?) : Exception("OneDrive 增量游标已失效")
internal data class CloudIndexState(
    val rootId: String,
    val cursor: String,
    val nodes: Map<String, CloudIndexNode>,
    val legacyFolderId: String? = null
)

internal data class CloudDeltaProgress(
    val next: String,
    val nodes: Map<String, CloudIndexNode>,
    val deleted: Set<String>,
    val incomplete: Set<String>,
    val visited: Set<String>
)

internal fun syncCloudDelta(
    initial: String,
    rootId: String,
    previous: CloudIndexState?,
    requireLink: (String) -> Unit,
    legacyFolderId: String? = null,
    loadChildren: (String) -> List<CloudIndexNode> = { emptyList() },
    checkpoint: CloudDeltaProgress? = null,
    saveCheckpoint: (CloudDeltaProgress) -> Unit = {},
    discardCheckpoint: () -> Unit = {},
    fetch: (String) -> CloudDeltaPage
): CloudIndexState {
    val baseline = previous?.takeIf { it.rootId == rootId }
    fun enumerate(
        start: String,
        existing: Map<String, CloudIndexNode>,
        rebuilding: Boolean,
        progress: CloudDeltaProgress? = null
    ): CloudIndexState {
        val nodes = (progress?.nodes ?: existing).toMutableMap()
        val deleted = progress?.deleted.orEmpty().toMutableSet()
        val visited = progress?.visited.orEmpty().toMutableSet()
        val before = indexFolders(rootId, existing, baseline?.legacyFolderId).parents
        var tracked = indexFolders(rootId, nodes, legacyFolderId)
        val incomplete = progress?.incomplete.orEmpty().toMutableSet()
        var next = progress?.next ?: start
        while (true) {
            try {
                requireLink(next)
                check(visited.add(uploadFingerprint(next))) { "OneDrive 增量分页地址重复" }
            } catch (error: IllegalStateException) {
                discardCheckpoint()
                throw error
            }
            val page = fetch(next)
            val foldersOnPage = page.changes.filter { change ->
                change.id != rootId && (change.node?.folder == true || nodes[change.id]?.folder == true)
            }.mapTo(mutableSetOf()) { it.id }
            fun apply(change: CloudDeltaChange) {
                if (change.node == null) {
                    deleted.add(change.id)
                    nodes.remove(change.id)
                } else {
                    deleted.remove(change.id)
                    nodes[change.id] = change.node.merge(nodes[change.id])
                }
            }
            if (foldersOnPage.isNotEmpty()) {
                page.changes.filter { it.id in foldersOnPage }.forEach(::apply)
                tracked = indexFolders(rootId, nodes, legacyFolderId)
            }
            for (change in page.changes) {
                if (change.id == rootId || change.id in foldersOnPage) continue
                val node = change.node?.merge(nodes[change.id])
                val parent = node?.parentId
                if (node == null || change.id in nodes || parent in tracked.parents) {
                    if (node == null || change.id in nodes || tracked.accepts(node)) apply(change)
                    else if (parent in tracked.parents && node.mime == null) incomplete += checkNotNull(parent)
                    else nodes.remove(change.id)
                }
            }
            val following = page.next
            if (following != null) {
                check(page.cursor == null) { "OneDrive 增量页同时返回两个游标" }
                if (rebuilding && visited.size % 25 == 0 && uploadFingerprint(following) !in visited) {
                    try {
                        requireLink(following)
                    } catch (error: IllegalStateException) {
                        discardCheckpoint()
                        throw error
                    }
                    saveCheckpoint(CloudDeltaProgress(
                        following, nodes.toMap(), deleted.toSet(), incomplete.toSet(), visited.toSet()
                    ))
                }
                next = following
                continue
            }
            val cursor = checkNotNull(page.cursor) { "OneDrive 增量页缺少最终游标" }
            requireLink(cursor)
            // Graph may omit descendant tombstones. Wait until the last page so a child can move out first.
            val children = nodes.values.groupBy { it.parentId }
            val queue = ArrayDeque(deleted)
            while (queue.isNotEmpty()) {
                for (child in children[queue.removeFirst()].orEmpty()) {
                    if (nodes.remove(child.id) != null) queue.addLast(child.id)
                }
            }
            val finalFolders = indexFolders(rootId, nodes, legacyFolderId)
            // A moved-in subtree can lack child events.
            for (parent in ((finalFolders.parents - before) + incomplete).intersect(finalFolders.parents)) {
                for (item in loadChildren(parent)) {
                    if (item.parentId == parent && finalFolders.accepts(item) && item.id !in deleted) {
                        nodes[item.id] = item.merge(nodes[item.id])
                    }
                }
            }
            nodes.values.removeAll { it.folder != true && !finalFolders.accepts(it) }
            return CloudIndexState(rootId, cursor, nodes, legacyFolderId)
        }
    }
    return try {
        if (checkpoint != null) enumerate(initial, emptyMap(), rebuilding = true, progress = checkpoint)
        else enumerate(baseline?.cursor ?: initial, baseline?.nodes.orEmpty(), rebuilding = baseline == null)
    } catch (reset: CloudDeltaReset) {
        discardCheckpoint()
        enumerate(reset.restart ?: initial, emptyMap(), rebuilding = true)
    }
}

internal fun requireCloudDeltaLink(address: String, drive: String) {
    val link = runCatching { URI(address) }.getOrNull()
    check(link != null && link.scheme == "https" && link.host.equals("graph.microsoft.com", true) &&
        link.port in listOf(-1, 443) && link.rawUserInfo == null && link.rawFragment == null
    ) { "OneDrive 增量地址无效" }
    val path = link.rawPath.split('/').drop(1)
    val drivePath = path.size >= 4 && path[1] == "drives" &&
        URLDecoder.decode(path[2], "UTF-8") == drive
    val mePath = path.size >= 4 && path[1] == "me" && path[2] == "drive"
    val route = path.drop(3).let { if (it.firstOrNull() == "root") it.drop(1) else it }
    check(path.firstOrNull() == "v1.0" && (drivePath || mePath) && route.size == 1 &&
        (route[0] == "delta" || route[0].startsWith("delta(") && route[0].endsWith(")"))
    ) { "OneDrive 增量地址超出当前 Drive" }
}

private val indexedDeviceUuid = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)

private data class IndexedFolders(
    val visible: Map<String, Pair<String?, String>>,
    val metadata: Map<String, String>
) {
    val parents = visible.keys + metadata.keys
    fun accepts(node: CloudIndexNode): Boolean {
        if (node.folder == true) return false
        return if (node.parentId in metadata) node.name?.endsWith(".json") == true
        else node.parentId in visible &&
            (node.mime?.startsWith("image/") == true || node.mime?.startsWith("video/") == true)
    }
}

private fun indexFolders(
    rootId: String, nodes: Map<String, CloudIndexNode>, legacyId: String?
): IndexedFolders {
    val folders = nodes.values.filter { it.folder == true && it.name != null }
    val children = folders.groupBy { it.parentId }
    fun folder(parent: String, name: String) =
        children[parent].orEmpty().singleOrNull { it.name.equals(name, true) }

    val sources = mutableMapOf<String, Pair<String?, String>>()
    folder(rootId, "OneAlbum")?.let { sources[it.id] = null to "/OneAlbum" }
    folder(rootId, "PhotoLibrary")?.let { library ->
        folder(library.id, "Devices")?.let { devices ->
            for (device in children[devices.id].orEmpty()) {
                val id = checkNotNull(device.name)
                if (indexedDeviceUuid.matches(id)) sources[device.id] = id.lowercase() to "/PhotoLibrary/Devices/$id"
            }
        }
    }
    if (legacyId == "root" || legacyId == rootId) sources.putIfAbsent(rootId, null to "/")
    else if (legacyId != null && nodes[legacyId]?.folder == true) {
        sources.putIfAbsent(legacyId, null to "/${nodes[legacyId]?.name.orEmpty()}")
    }

    val visible = sources.toMutableMap()
    val pending = ArrayDeque(sources.filterValues { it.first != null }.keys)
    while (pending.isNotEmpty()) {
        val parent = pending.removeFirst()
        val (device, path) = visible.getValue(parent)
        for (child in children[parent].orEmpty()) {
            if (child.name.equals(".onealbum", true) || child.id in visible) continue
            visible[child.id] = device to "$path/${child.name}"
            pending.addLast(child.id)
        }
    }
    val metadata = visible.keys.mapNotNull { parent ->
        val management = folder(parent, ".onealbum") ?: return@mapNotNull null
        folder(management.id, "metadata")?.let { it.id to parent }
    }.toMap()
    return IndexedFolders(visible, metadata)
}

internal fun CloudIndexState.media(driveId: String, legacy: BackupDestination?): List<CloudMedia> {
    val legacyId = legacy?.folderId?.takeIf { legacy.driveId.isBlank() || legacy.driveId == driveId }
    val (visible, metadataContainers) = indexFolders(rootId, nodes, legacyId)
    val sidecars = nodes.values.asSequence().mapNotNull { node ->
        val mediaParent = metadataContainers[node.parentId] ?: return@mapNotNull null
        val name = node.name ?: return@mapNotNull null
        if (node.folder == true || !name.endsWith(".json")) return@mapNotNull null
        (mediaParent to name.removeSuffix(".json")) to node.id
    }.toMap()

    return nodes.values.mapNotNull { node ->
        val parent = node.parentId ?: return@mapNotNull null
        val (device, path) = visible[parent] ?: return@mapNotNull null
        val name = node.name ?: return@mapNotNull null
        val mime = node.mime ?: return@mapNotNull null
        val size = node.size?.takeIf { it >= 0 } ?: return@mapNotNull null
        if (node.folder == true || (!mime.startsWith("image/") && !mime.startsWith("video/"))) return@mapNotNull null
        CloudMedia(
            id = node.id, name = name, displayName = cloudDisplayName(name), size = size, mimeType = mime,
            createdAt = node.createdAt.orEmpty(), downloadUrl = "", isVideo = mime.startsWith("video/"),
            metadataItemId = sidecars[parent to node.id].orEmpty(), sourceDeviceId = device, driveId = driveId,
            parentId = parent, eTag = node.tag,
            albumPath = legacy?.displayPath?.takeIf { parent == legacyId && device == null && it.isNotBlank() } ?: path,
            photoTakenAt = node.photoTakenAt,
            fileCreatedAt = node.fileCreatedAt, modifiedAt = node.modifiedAt
        )
    }.sortedByDescending { it.createdAt }
}

internal fun cloudDisplayName(name: String) = name.replace(Regex("^\\d+_[vi]_\\d+_(?:[0-9a-f]{40}_)?"), "")
