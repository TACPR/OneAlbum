package com.onealbum.app.backup

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class CloudIndexStore(context: Context, accountId: String, driveId: String) {
    private val scope = uploadFingerprint(accountId, driveId)
    private val file = AtomicFile(File(context.noBackupFilesDir, "cloud-index-v1-$scope.json"))
    private val checkpointFile = AtomicFile(File(context.noBackupFilesDir, "cloud-index-progress-v1-$scope.json"))

    fun read(): CloudIndexState? {
        val bytes = try {
            file.readFully()
        } catch (_: FileNotFoundException) {
            return null
        }
        return try {
            val json = JSONObject(bytes.decodeToString())
            if (json.getString("scope") != scope) return null
            CloudIndexState(json.getString("root"), json.getString("cursor"), json.decodeNodes(), json.cloudString("legacy"))
        } catch (_: JSONException) {
            null
        }
    }

    fun commit(state: CloudIndexState) {
        val content = JSONObject().put("scope", scope).put("root", state.rootId)
            .put("cursor", state.cursor).put("legacy", state.legacyFolderId).put("nodes", encodeNodes(state.nodes))
        write(file, content)
        discardCheckpoint()
    }

    fun discardCheckpoint() = checkpointFile.delete()

    fun readCheckpoint(rootId: String, legacyFolderId: String?, baseline: String?): CloudDeltaProgress? = try {
        val json = JSONObject(checkpointFile.readFully().decodeToString())
        if (json.getString("scope") == scope && json.getString("root") == rootId &&
            json.cloudString("legacy") == legacyFolderId && json.cloudString("baseline") == baseline
        ) {
            CloudDeltaProgress(
                json.getString("next"), json.decodeNodes(), json.decodeSet("deleted"),
                json.decodeSet("incomplete"), json.decodeSet("visited")
            )
        } else null
    } catch (_: FileNotFoundException) {
        null
    } catch (_: JSONException) {
        null
    }

    fun saveCheckpoint(rootId: String, legacyFolderId: String?, baseline: String?, progress: CloudDeltaProgress) {
        write(checkpointFile, JSONObject().put("scope", scope).put("root", rootId)
            .put("legacy", legacyFolderId).put("baseline", baseline)
            .put("next", progress.next).put("nodes", encodeNodes(progress.nodes))
            .put("deleted", JSONArray(progress.deleted)).put("incomplete", JSONArray(progress.incomplete))
            .put("visited", JSONArray(progress.visited)))
    }

    private fun JSONObject.decodeNodes(): Map<String, CloudIndexNode> = buildMap {
        val nodes = getJSONArray("nodes")
        for (index in 0 until nodes.length()) {
            val node = nodes.getJSONObject(index).decodeNode()
            put(node.id, node)
        }
    }

    private fun JSONObject.decodeSet(key: String): Set<String> = buildSet {
        val values = getJSONArray(key)
        for (index in 0 until values.length()) add(values.getString(index))
    }

    private fun encodeNodes(nodes: Map<String, CloudIndexNode>) = JSONArray().apply {
        nodes.values.forEach { put(it.encode()) }
    }

    private fun write(target: AtomicFile, content: JSONObject) {
        val output = target.startWrite()
        try {
            output.write(content.toString().toByteArray(Charsets.UTF_8))
            target.finishWrite(output)
        } catch (error: Exception) {
            target.failWrite(output)
            throw error
        }
    }

    private fun CloudIndexNode.encode() = JSONObject()
        .put("id", id).put("parent", parentId).put("name", name).put("folder", folder)
        .put("mime", mime).put("size", size).put("tag", tag).put("created", createdAt)
        .put("taken", photoTakenAt).put("fileCreated", fileCreatedAt).put("modified", modifiedAt)

    private fun JSONObject.decodeNode() = CloudIndexNode(
        id = getString("id"), parentId = cloudString("parent"), name = cloudString("name"),
        folder = if (isNull("folder")) null else getBoolean("folder"), mime = cloudString("mime"),
        size = if (isNull("size")) null else getLong("size"), tag = cloudString("tag"),
        createdAt = cloudString("created"), photoTakenAt = cloudString("taken"),
        fileCreatedAt = cloudString("fileCreated"), modifiedAt = cloudString("modified")
    )

    companion object {
        val refreshLock = Mutex()
        val fileLock = Mutex()
    }
}

internal fun JSONObject.cloudString(key: String): String? =
    (opt(key) as? String)?.takeIf { it.isNotBlank() }
