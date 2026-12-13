package com.onealbum.app.backup

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class CloudDeltaTest {
    private val device = "abcdef00-0000-4000-8000-000000000001"
    private val primary = "https://graph.microsoft.com/v1.0/drives/drive/root/delta"
    private val oldCursor = "$primary?token=old"
    private val next = "$primary?skiptoken=two"
    private val latest = "$primary?token=new"

    @Test fun paginatesBeforeApplyingFolderDeletionAndUsesLastOccurrence() {
        val previous = state(
            folder("old", "device", "Old"),
            photo("moved", "old"), photo("removed", "old")
        )
        val calls = mutableListOf<String>()
        val result = sync(previous) { link ->
            calls += link
            when (link) {
                oldCursor -> CloudDeltaPage(listOf(delete("old"), change(photo("moved", "new"))), next, null)
                next -> CloudDeltaPage(listOf(
                    change(folder("new", "device", "Camera")),
                    change(CloudIndexNode("moved", name = "final.jpg"))
                ), null, latest)
                else -> error("unexpected request")
            }
        }
        assertEquals(listOf(oldCursor, next), calls)
        assertEquals(latest, result.cursor)
        val item = result.media("drive", null).single()
        assertEquals("moved", item.id)
        assertEquals("final.jpg", item.name)
        assertEquals("/PhotoLibrary/Devices/${device.uppercase()}/Camera", item.albumPath)
        assertFalse(result.nodes.containsKey("removed"))
    }

    @Test fun retriesFromResetLocationAndKeepsOldSnapshotIfRebuildFails() {
        val previous = state(photo("old", "device"))
        val restart = "$primary?token=rebuild"
        val calls = mutableListOf<String>()
        assertThrows(IOException::class.java) {
            sync(previous) { link ->
                calls += link
                when (link) {
                    oldCursor -> throw CloudDeltaReset(restart)
                    restart -> CloudDeltaPage(listOf(change(photo("new", "device"))), next, null)
                    else -> throw IOException("network")
                }
            }
        }
        assertEquals(listOf(oldCursor, restart, next), calls)
        assertEquals("old", previous.media("drive", null).single().id)
        val rebuilt = sync(previous) { link ->
            if (link == oldCursor) throw CloudDeltaReset(restart)
            assertEquals(restart, link)
            CloudDeltaPage(base.map(::change) + change(photo("new", "device")), null, latest)
        }
        assertEquals("new", rebuilt.media("drive", null).single().id)
        assertFalse(rebuilt.nodes.containsKey("old"))
    }

    @Test fun resumesFirstEnumerationFromCheckpointWithoutPublishingAnIncompleteIndex() {
        val pages = listOf(primary) + (1..25).map { "$primary?skiptoken=$it" }
        var checkpoint: CloudDeltaProgress? = null
        assertThrows(IOException::class.java) {
            syncCloudDelta(primary, "root", null, { requireCloudDeltaLink(it, "drive") },
                saveCheckpoint = { checkpoint = it }
            ) { link ->
                val page = pages.indexOf(link)
                when (page) {
                    0 -> CloudDeltaPage(
                        (base + listOf(photo("retained", "device"), photo("removed", "device"))).map(::change),
                        pages[1], null
                    )
                    24 -> CloudDeltaPage(listOf(delete("removed")), pages[25], null)
                    25 -> throw IOException("disconnected")
                    else -> CloudDeltaPage(emptyList(), pages[page + 1], null)
                }
            }
        }
        assertEquals(25, checkpoint!!.visited.size)
        val resumed = syncCloudDelta(primary, "root", null, { requireCloudDeltaLink(it, "drive") },
            checkpoint = checkpoint
        ) { link ->
            assertEquals(pages.last(), link)
            CloudDeltaPage(emptyList(), null, latest)
        }
        assertEquals(latest, resumed.cursor)
        assertEquals(listOf("retained"), resumed.media("drive", null).map { it.id })
    }

    @Test fun rebuildAfterExpiredCursorCanResumeWhileExistingSnapshotIsStillPublished() {
        val previous = state(photo("old", "device"))
        val restart = "$primary?token=rebuild"
        val pages = listOf(restart) + (1..25).map { "$primary?skiptoken=$it" }
        var checkpoint: CloudDeltaProgress? = null
        var discarded = false
        assertThrows(IOException::class.java) {
            syncCloudDelta(primary, "root", previous, { requireCloudDeltaLink(it, "drive") },
                saveCheckpoint = { checkpoint = it }, discardCheckpoint = { discarded = true }
            ) { link ->
                if (link == oldCursor) throw CloudDeltaReset(restart)
                val page = pages.indexOf(link)
                if (page == 25) throw IOException("disconnected")
                val changes = if (page == 0) (base + photo("new", "device")).map(::change) else emptyList()
                CloudDeltaPage(changes, pages[page + 1], null)
            }
        }
        assertTrue(discarded)
        assertEquals("old", previous.media("drive", null).single().id)
        val result = syncCloudDelta(primary, "root", previous, { requireCloudDeltaLink(it, "drive") },
            checkpoint = checkNotNull(checkpoint)
        ) { link ->
            assertEquals(pages.last(), link)
            CloudDeltaPage(emptyList(), null, latest)
        }
        assertEquals("new", result.media("drive", null).single().id)
    }

    @Test fun requiresTerminalCursorAndRejectsCyclicOrForeignContinuationBeforeFetch() {
        assertThrows(IllegalStateException::class.java) { sync(null) { CloudDeltaPage(emptyList(), null, null) } }
        assertThrows(IllegalStateException::class.java) { sync(null) { CloudDeltaPage(emptyList(), primary, null) } }
        val calls = mutableListOf<String>()
        assertThrows(IllegalStateException::class.java) {
            sync(null) {
                calls += it
                CloudDeltaPage(emptyList(), "https://graph.microsoft.com/v1.0/drives/other/root/delta", null)
            }
        }
        assertEquals(listOf(primary), calls)
        requireCloudDeltaLink("https://graph.microsoft.com/v1.0/me/drive/delta(token=sample)", "drive")
        assertThrows(IllegalStateException::class.java) {
            requireCloudDeltaLink("https://graph.microsoft.com.example/v1.0/drives/drive/root/delta", "drive")
        }
    }

    @Test fun folderRenameAndMoveReprojectDescendantsAndLegacyRemainsReadable() {
        val previous = state(
            folder("album", "device", "Camera"),
            folder("legacy", "root", "OneAlbum"), folder("other", "root", "Unrelated"),
            photo("nested", "album"), photo("legacy-image", "legacy"), photo("hidden", "other")
        )
        assertEquals(setOf("nested", "legacy-image"), previous.media("drive", null).map { it.id }.toSet())
        val renamed = sync(previous) {
            CloudDeltaPage(listOf(change(CloudIndexNode("album", name = "Renamed"))), null, latest)
        }
        assertTrue(renamed.media("drive", null).single { it.id == "nested" }.albumPath!!.endsWith("/Renamed"))
        val movedOut = sync(renamed) {
            CloudDeltaPage(listOf(change(CloudIndexNode("album", parentId = "other"))), null, "$latest-more")
        }
        assertEquals("legacy-image", movedOut.media("drive", null).single().id)
        assertFalse(movedOut.media("other-drive", BackupDestination("album", "/Old", "account", "drive"))
            .any { it.id == "nested" })
    }

    @Test fun projectionKeepsDateFieldsAndSidecarIdWithNoPresignedUrls() {
        val snapshot = state(
            folder("management", "device", ".onealbum"), folder("metadata", "management", "metadata"),
            CloudIndexNode("sidecar", "metadata", "image.json", false, "application/json"),
            photo("image", "device").copy(
                photoTakenAt = "taken", fileCreatedAt = "created-local", modifiedAt = "modified"
            )
        )
        val item = snapshot.media("drive", null).single()
        assertEquals(device, item.sourceDeviceId)
        assertEquals("sidecar", item.metadataItemId)
        assertEquals("", item.downloadUrl)
        assertEquals("", item.metadataDownloadUrl)
        assertEquals("taken", item.photoTakenAt)
        assertEquals("created-local", item.fileCreatedAt)
        assertEquals("modified", item.modifiedAt)
    }

    @Test fun skipsUnrelatedFilesAndHydratesAWholeSubtreeWhenItsFolderMovesIn() {
        val first = sync(null) {
            CloudDeltaPage(
                (base + listOf(
                    folder("unrelated", "root", "Unrelated"),
                    folder("outside", "unrelated", "Incoming"),
                    folder("nested", "outside", "Camera"),
                    photo("outside-image", "nested"),
                    CloudIndexNode("document", "device", "private.txt", false, "text/plain"),
                    CloudIndexNode("unrelated-json", "device", "private.json", false, "application/json")
                )).map(::change), null, oldCursor
            )
        }
        assertTrue(first.media("drive", null).isEmpty())
        assertTrue(first.nodes.keys.containsAll(listOf("unrelated", "outside", "nested")))
        assertTrue(listOf("outside-image", "document", "unrelated-json").none { it in first.nodes })
        val requests = mutableListOf<String>()
        val moved = syncCloudDelta(
            primary, "root", first, { requireCloudDeltaLink(it, "drive") },
            loadChildren = { parent ->
                requests += parent
                if (parent == "nested") listOf(photo("outside-image", parent)) else emptyList()
            }
        ) {
            CloudDeltaPage(listOf(change(CloudIndexNode("outside", parentId = "device"))), null, latest)
        }
        assertEquals(setOf("outside", "nested"), requests.toSet())
        assertEquals("outside-image", moved.media("drive", null).single().id)
        val out = sync(moved) {
            CloudDeltaPage(listOf(change(CloudIndexNode("outside", parentId = "unrelated"))), null, oldCursor)
        }
        assertFalse("outside-image" in out.nodes)
    }

    private val base get() = listOf(
        folder("library", "root", "PhotoLibrary"), folder("devices", "library", "Devices"),
        folder("device", "devices", device.uppercase())
    )
    private fun sync(previous: CloudIndexState?, fetch: (String) -> CloudDeltaPage) =
        syncCloudDelta(primary, "root", previous, { requireCloudDeltaLink(it, "drive") }, fetch = fetch)
    private fun state(vararg nodes: CloudIndexNode) = CloudIndexState(
        "root", oldCursor, (base + nodes).associateBy { it.id }
    )
    private fun photo(id: String, parent: String) = CloudIndexNode(id, parent, "$id.jpg", false, "image/jpeg", 4)
    private fun folder(id: String, parent: String, name: String) = CloudIndexNode(id, parent, name, true)
    private fun change(node: CloudIndexNode) = CloudDeltaChange(node.id, node)
    private fun delete(id: String) = CloudDeltaChange(id, null)
}
