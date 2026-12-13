package com.onealbum.app.backup

import android.content.Context
import android.net.Uri
import com.onealbum.app.auth.OneDriveAuth
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class CloudDevice(val id: String, val name: String, val lastSeenAt: Long)
data class CloudCollection(val id: String, val name: String, val deviceIds: Set<String>)

class CloudRegistryEntry<T> internal constructor(
    val value: T,
    val eTag: String,
    internal val binding: RegistryBinding
)

class CloudRegistryConflict : IllegalStateException("云端配置已变化，请刷新后重试")
class CloudRegistryFailure internal constructor(message: String) : IllegalStateException(message)

class CloudRegistry(context: Context) {
    private val context = context.applicationContext
    private val auth = OneDriveAuth(this.context)

    suspend fun open(accountId: String): Scope = withContext(Dispatchers.IO) {
        val token = token(accountId)
        Scope(accountId, RegistryGraph(token).driveId())
    }

    inner class Scope internal constructor(private val accountId: String, val driveId: String) {
        suspend fun listDevices(): List<CloudRegistryEntry<CloudDevice>> = connect { graph ->
            graph.list(RegistryKind.DEVICE).map { item ->
                CloudRegistryEntry(decodeDevice(item.body, item.binding.id), item.tag, item.binding)
            }.sortedByDescending { it.value.lastSeenAt }
        }

        suspend fun listCollections(): List<CloudRegistryEntry<CloudCollection>> = connect { graph ->
            graph.list(RegistryKind.COLLECTION).mapNotNull { item ->
                decodeCollection(item.body, item.binding.id)?.let { CloudRegistryEntry(it, item.tag, item.binding) }
            }.sortedBy { it.value.name }
        }

        suspend fun saveDevice(
            device: CloudDevice, previous: CloudRegistryEntry<CloudDevice>? = null
        ): CloudRegistryEntry<CloudDevice> {
            validateRegistryDevice(device)
            return connect { graph ->
                if (device.id != backupDeviceId(context)) throw CloudRegistryFailure("仅当前设备可以更新自己的注册")
                val item = graph.write(RegistryKind.DEVICE, device.id, deviceJson(device), previous)
                CloudRegistryEntry(decodeDevice(item.body, device.id), item.tag, item.binding)
            }
        }

        suspend fun saveCollection(
            collection: CloudCollection, previous: CloudRegistryEntry<CloudCollection>? = null
        ): CloudRegistryEntry<CloudCollection> {
            validateRegistryCollection(collection)
            return connect { graph ->
                val item = graph.write(RegistryKind.COLLECTION, collection.id, collectionJson(collection), previous)
                val value = decodeCollection(item.body, collection.id) ?: throw CloudRegistryConflict()
                CloudRegistryEntry(value, item.tag, item.binding)
            }
        }

        suspend fun deleteCollection(previous: CloudRegistryEntry<CloudCollection>) {
            connect { graph ->
                val id = previous.value.id
                val tombstone = baseRegistryJson(id).put("deleted", true)
                val item = graph.write(RegistryKind.COLLECTION, id, tombstone, previous)
                if (decodeCollection(item.body, id) != null) throw CloudRegistryConflict()
            }
        }

        private suspend fun <T> connect(block: (BoundRegistry) -> T): T = withContext(Dispatchers.IO) {
            val graph = RegistryGraph(token(accountId))
            if (graph.driveId() != driveId) throw CloudRegistryFailure("OneDrive Drive 已切换，请刷新")
            val result = block(BoundRegistry(graph, accountId, driveId))
            if (auth.signedInId() != accountId) throw CloudRegistryFailure("OneDrive 账号已切换，请刷新")
            result
        }
    }

    private suspend fun token(accountId: String): String {
        require(accountId.isNotBlank())
        val session = auth.session()
        if (session.accountId != accountId) throw CloudRegistryFailure("OneDrive 账号已切换，请刷新")
        return session.accessToken
    }
}

internal enum class RegistryKind(val directory: String) { DEVICE("devices"), COLLECTION("collections") }

internal data class RegistryBinding(
    val account: String, val drive: String, val kind: RegistryKind, val id: String,
    val parent: String, val item: String
)

internal fun registryUpdateTag(
    target: RegistryBinding, currentTag: String, previous: CloudRegistryEntry<*>
): String {
    if (target != previous.binding || currentTag != previous.eTag || !validRegistryTag(previous.eTag)) {
        throw CloudRegistryConflict()
    }
    return previous.eTag
}

internal fun validRegistryTag(tag: String): Boolean =
    tag.length in 3..512 && tag.first() == '"' && tag.last() == '"' &&
        tag.drop(1).dropLast(1).all { it.code in 33..126 && it != '"' }

internal fun registryFileName(id: String): String {
    require(registryId.matches(id)) { "设备或集合 UUID 无效" }
    return "$id.json"
}

internal fun validateRegistryDevice(device: CloudDevice) {
    registryFileName(device.id)
    validateName(device.name)
    require(device.lastSeenAt >= 0) { "设备时间无效" }
}

internal fun validateRegistryCollection(collection: CloudCollection) {
    registryFileName(collection.id)
    validateName(collection.name)
    require(collection.deviceIds.size <= 1000) { "集合设备数量超过上限" }
    collection.deviceIds.forEach(::registryFileName)
}

private val registryId = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
private const val REGISTRY_VERSION = 1
private const val REGISTRY_LIMIT = 64 * 1024

private fun validateName(name: String) {
    require(name.isNotBlank() && name == name.trim() && name.length <= 120 && name.none(Char::isISOControl)) {
        "名称须为 1 至 120 个无控制字符的字符"
    }
}

private fun baseRegistryJson(id: String) = JSONObject().put("schemaVersion", REGISTRY_VERSION).put("id", id)
private fun deviceJson(device: CloudDevice) =
    baseRegistryJson(device.id).put("name", device.name).put("lastSeenAt", device.lastSeenAt)
private fun collectionJson(collection: CloudCollection) =
    baseRegistryJson(collection.id).put("name", collection.name).put("deviceIds", JSONArray(collection.deviceIds.sorted()))

private fun decodeDevice(body: ByteArray, id: String): CloudDevice = decodeRegistry(body, id) { json ->
    require(json.keys().asSequence().toSet() == setOf("schemaVersion", "id", "name", "lastSeenAt"))
    val stamp = json.get("lastSeenAt")
    require(stamp is Int || stamp is Long)
    CloudDevice(id, json.get("name") as String, (stamp as Number).toLong()).also(::validateRegistryDevice)
}

private fun decodeCollection(body: ByteArray, id: String): CloudCollection? = decodeRegistry(body, id) { json ->
    if (json.opt("deleted") == true) {
        require(json.keys().asSequence().toSet() == setOf("schemaVersion", "id", "deleted"))
        null
    } else {
        require(json.keys().asSequence().toSet() == setOf("schemaVersion", "id", "name", "deviceIds"))
        val array = json.getJSONArray("deviceIds")
        require(array.length() <= 1000)
        val ids = List(array.length()) { array.get(it) as String }
        require(ids.toSet().size == ids.size)
        CloudCollection(id, json.get("name") as String, ids.toSet()).also(::validateRegistryCollection)
    }
}

private fun <T> decodeRegistry(body: ByteArray, id: String, parse: (JSONObject) -> T): T = try {
    val json = JSONObject(body.decodeToString(throwOnInvalidSequence = true))
    require(json.get("schemaVersion") == REGISTRY_VERSION && json.get("id") == id)
    parse(json)
} catch (_: Exception) {
    throw CloudRegistryFailure("OneDrive 云端配置格式无效")
}

private data class RegistryObject(val binding: RegistryBinding, val tag: String, val body: ByteArray)
private data class RegistryMetadata(val binding: RegistryBinding, val tag: String, val size: Long)

private class BoundRegistry(private val graph: RegistryGraph, private val account: String, private val drive: String) {
    private val rootAddress = "https://graph.microsoft.com/v1.0/drives/${Uri.encode(drive)}/root"
    private val fields = "id,name,size,file,folder,deleted,remoteItem,parentReference,eTag"

    fun list(kind: RegistryKind): List<RegistryObject> {
        val parent = directory(kind, create = false) ?: return emptyList()
        // Snapshot by path and re-check each item before reading it.
        val byId = linkedMapOf<String, RegistryObject>()
        val route = itemAddress(parent) + "/children"
        var next: String? = "$route?\$top=100&\$select=$fields"
        val visited = mutableSetOf<String>()
        while (next != null) {
            val pageUrl = URL(next)
            if (pageUrl.path != URL(route).path || !visited.add(next)) throw CloudRegistryFailure("云端配置分页地址无效")
            val page = graph.json(next)
            val entries = page.getJSONArray("value")
            for (index in 0 until entries.length()) {
                val child = entries.getJSONObject(index)
                val fileName = child.registryString("name") ?: continue
                if (!fileName.endsWith(".json")) continue
                val id = fileName.removeSuffix(".json")
                if (!registryId.matches(id)) continue
                val meta = metadata(kind, id, parent, child)
                val current = read(kind, id, parent) ?: throw CloudRegistryConflict()
                if (current.binding != meta.binding) throw CloudRegistryConflict()
                byId[id] = current
            }
            next = page.registryString("@odata.nextLink")
        }
        return byId.values.toList()
    }

    fun write(kind: RegistryKind, id: String, body: JSONObject, previous: CloudRegistryEntry<*>?): RegistryObject {
        val name = registryFileName(id)
        val payload = body.toString().toByteArray(Charsets.UTF_8)
        require(payload.size in 1..REGISTRY_LIMIT) { "云端配置超过 64 KiB" }
        val parent = directory(kind, create = previous == null) ?: throw CloudRegistryConflict()
        val current = readMetadata(kind, id, parent)
        val target = configAddress(kind, name)
        val writtenId = try {
            if (previous == null) {
                if (current != null) throw CloudRegistryConflict()
                graph.createFile("$target:/createUploadSession", payload).getString("id")
            } else {
                val existing = current ?: throw CloudRegistryConflict()
                val tag = registryUpdateTag(existing.binding, existing.tag, previous)
                graph.replaceFile("$target:/content", tag, payload).getString("id")
            }
        } catch (error: RegistryHttpFailure) {
            if (error.status in listOf(404, 409, 412)) throw CloudRegistryConflict()
            throw error
        }
        val saved = read(kind, id, parent) ?: throw CloudRegistryConflict()
        if (saved.binding.item != writtenId || !payload.contentEquals(saved.body) ||
            (previous != null && saved.binding != previous.binding)
        ) throw CloudRegistryConflict()
        return saved
    }

    private fun read(kind: RegistryKind, id: String, parent: String): RegistryObject? {
        val before = readMetadata(kind, id, parent) ?: return null
        val bytes = try {
            graph.content(itemAddress(before.binding.item) + "/content")
        } catch (error: RegistryHttpFailure) {
            if (error.status == 404) throw CloudRegistryConflict()
            throw error
        }
        if (bytes.size.toLong() != before.size || readMetadata(kind, id, parent) != before) throw CloudRegistryConflict()
        return RegistryObject(before.binding, before.tag, bytes)
    }

    private fun readMetadata(kind: RegistryKind, id: String, parent: String): RegistryMetadata? =
        readPath(configAddress(kind, registryFileName(id)))?.let { metadata(kind, id, parent, it) }

    private fun metadata(kind: RegistryKind, id: String, parent: String, item: JSONObject): RegistryMetadata {
        val size = item.optLong("size", -1)
        val tag = item.registryString("eTag").orEmpty()
        if (size !in 1L..REGISTRY_LIMIT.toLong() || !validRegistryTag(tag) ||
            !belongs(item, parent) || item.optJSONObject("file") == null ||
            item.registryString("name") != registryFileName(id)
        ) throw CloudRegistryFailure("OneDrive 云端配置的路径、大小或版本无效")
        val itemId = item.registryString("id") ?: throw CloudRegistryFailure("OneDrive 云端配置缺少 ID")
        return RegistryMetadata(RegistryBinding(account, drive, kind, id, parent, itemId), tag, size)
    }

    private fun directory(kind: RegistryKind, create: Boolean): String? {
        var parent = graph.json("$rootAddress?\$select=id").getString("id")
        var prefix = emptyList<String>()
        for (name in listOf("PhotoLibrary", ".app", kind.directory)) {
            val parentPath = atPath(prefix)
            prefix = prefix + name
            val address = atPath(prefix)
            val folder = readPath(address) ?: run {
                if (!create) return null
                val children = if (parentPath == rootAddress) "$parentPath/children" else "$parentPath:/children"
                try {
                    graph.post(children, JSONObject().put("name", name).put("folder", JSONObject())
                        .put("@microsoft.graph.conflictBehavior", "fail"))
                } catch (error: RegistryHttpFailure) {
                    if (error.status != 409) throw error
                }
                readPath(address) ?: throw CloudRegistryConflict()
            }
            if (folder.optJSONObject("folder") == null || !belongs(folder, parent) ||
                !folder.optString("name").equals(name, ignoreCase = true)
            ) throw CloudRegistryFailure("OneDrive 配置目录归属无效")
            parent = folder.getString("id")
        }
        return parent
    }

    private fun belongs(item: JSONObject, parent: String): Boolean {
        val ref = item.optJSONObject("parentReference") ?: return false
        return ref.registryString("id") == parent && ref.registryString("driveId") == drive &&
            item.isNull("deleted") && item.isNull("remoteItem")
    }

    private fun readPath(address: String): JSONObject? = try {
        graph.json("$address?\$select=$fields")
    } catch (error: RegistryHttpFailure) {
        if (error.status == 404) null else throw error
    }

    private fun configAddress(kind: RegistryKind, name: String) =
        atPath(listOf("PhotoLibrary", ".app", kind.directory, name))
    private fun atPath(path: List<String>): String =
        if (path.isEmpty()) rootAddress else "$rootAddress:/${path.joinToString("/") { Uri.encode(it) }}"
    private fun itemAddress(id: String) =
        "https://graph.microsoft.com/v1.0/drives/${Uri.encode(drive)}/items/${Uri.encode(id)}"
}

private class RegistryHttpFailure(val status: Int) : IllegalStateException("OneDrive 云端配置请求失败（HTTP $status）")
private fun JSONObject.registryString(key: String) = (opt(key) as? String)?.takeIf { it.isNotBlank() }

private class RegistryGraph(private val token: String) {
    fun driveId(): String = json("https://graph.microsoft.com/v1.0/me/drive?\$select=id").getString("id")

    fun json(address: String): JSONObject = request(address, "GET", authenticated = true) { call ->
        jsonResponse(call)
    }

    fun post(address: String, body: JSONObject): JSONObject = request(address, "POST", authenticated = true) { call ->
        send(call, body.toString().toByteArray(Charsets.UTF_8))
        jsonResponse(call)
    }

    fun replaceFile(address: String, tag: String, payload: ByteArray): JSONObject =
        request(address, "PUT", authenticated = true) { call ->
            call.setRequestProperty("If-Match", tag)
            send(call, payload)
            jsonResponse(call)
        }

    fun createFile(address: String, payload: ByteArray): JSONObject {
        val body = JSONObject().put("item", JSONObject().put("@microsoft.graph.conflictBehavior", "fail"))
        val url = post(address, body).registryString("uploadUrl")
            ?: throw CloudRegistryFailure("无法创建云端配置上传会话")
        return request(url, "PUT", authenticated = false) { call ->
            call.setRequestProperty("Content-Range", "bytes 0-${payload.size - 1}/${payload.size}")
            send(call, payload)
            val status = call.responseCode
            if (status != 200 && status != 201) throw RegistryHttpFailure(status)
            jsonResponse(call)
        }
    }

    fun content(address: String): ByteArray {
        var next = address
        var authenticated = true
        repeat(6) {
            val hop = request(next, "GET", authenticated) { call ->
                val status = call.responseCode
                when (status) {
                    200 -> call.inputStream.use { registryReadLimited(it, REGISTRY_LIMIT) } to null
                    301, 302, 303, 307, 308 -> {
                        val target = call.getHeaderField("Location")
                            ?: throw CloudRegistryFailure("云端配置下载跳转无效")
                        null to URL(call.url, target).toString()
                    }
                    else -> throw RegistryHttpFailure(status)
                }
            }
            hop.first?.let { return it }
            next = checkNotNull(hop.second)
            authenticated = false
        }
        throw CloudRegistryFailure("云端配置下载跳转次数过多")
    }

    private fun send(call: HttpURLConnection, bytes: ByteArray) {
        call.setRequestProperty("Content-Type", "application/json")
        call.setFixedLengthStreamingMode(bytes.size)
        call.outputStream.use { it.write(bytes) }
    }

    private fun jsonResponse(call: HttpURLConnection): JSONObject {
        val status = call.responseCode
        if (status !in 200..299) throw RegistryHttpFailure(status)
        return call.inputStream.use {
            JSONObject(registryReadLimited(it, 1024 * 1024).decodeToString(throwOnInvalidSequence = true))
        }
    }

    private fun <T> request(
        address: String, method: String, authenticated: Boolean, run: (HttpURLConnection) -> T
    ): T {
        val url = runCatching { URL(address) }.getOrNull()
            ?: throw CloudRegistryFailure("OneDrive 云端配置地址无效")
        if (url.protocol != "https" || url.userInfo != null || url.host.isBlank() ||
            (authenticated && !isGraphEndpoint(url))
        ) throw CloudRegistryFailure("OneDrive 云端配置地址无效")
        val call = try {
            (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 15_000
                doOutput = method == "POST" || method == "PUT"
                if (authenticated) setRequestProperty("Authorization", "Bearer $token")
            }
        } catch (_: IOException) {
            throw CloudRegistryFailure("OneDrive 云端配置网络连接失败")
        }
        try {
            return run(call)
        } catch (_: IOException) {
            throw CloudRegistryFailure("OneDrive 云端配置网络连接失败")
        } catch (_: org.json.JSONException) {
            throw CloudRegistryFailure("OneDrive 云端配置响应格式无效")
        } finally {
            call.disconnect()
        }
    }
}

internal fun registryReadLimited(input: InputStream, limit: Int): ByteArray {
    val buffer = ByteArray(8192)
    val output = ByteArrayOutputStream()
    while (true) {
        val read = input.read(buffer)
        if (read == -1) return output.toByteArray()
        if (read > limit - output.size()) throw CloudRegistryFailure("OneDrive 云端配置响应超过大小限制")
        output.write(buffer, 0, read)
    }
}
