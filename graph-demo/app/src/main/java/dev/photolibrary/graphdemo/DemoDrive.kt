package dev.photolibrary.graphdemo

import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

internal data class Drive(val id: String, val rootId: String)

internal data class DriveItem(
    val id: String,
    val name: String,
    val parentId: String?,
    val driveId: String?,
    val size: Long?,
    val folder: Boolean,
    val file: Boolean,
    val eTag: String?,
    val takenAt: String?,
    val createdAt: String?,
)

internal data class DeviceFolders(val libraryId: String, val devicesId: String, val ownId: String)

internal data class UploadEvidence(val item: DriveItem, val source: Digest)

internal data class Digest(val bytes: Long, val sha256: String) {
    companion object {
        fun from(bytes: ByteArray) = Digest(
            bytes.size.toLong(),
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
        )
    }
}

internal class DemoDrive(private val graph: GraphClient, private val token: GraphToken) {
    private val metadataFields =
        "id,name,size,parentReference,folder,file,eTag,cTag,photo,video,createdDateTime,lastModifiedDateTime"

    fun readDrive(): Drive {
        val drive = graph.json(token, graph.url("me", "drive")).required("id")
        val root = graph.json(token, graph.url("me", "drive", "root"))
        if (root.obj("parentReference")?.str("driveId")?.let { it != drive } == true) {
            throw DemoFailure("Drive 与根目录不匹配")
        }
        return Drive(drive, root.required("id"))
    }

    fun initialize(drive: Drive, deviceId: UUID): DeviceFolders {
        val library = ensureFolder(drive, drive.rootId, "PhotoLibrary")
        val devices = ensureFolder(drive, library.id, "Devices")
        val own = ensureFolder(drive, devices.id, deviceId.toString())
        return DeviceFolders(library.id, devices.id, own.id)
    }

    fun deviceDirectories(drive: Drive): List<DriveItem> {
        val library = findFolder(drive, drive.rootId, "PhotoLibrary") ?: return emptyList()
        val devices = findFolder(drive, library.id, "Devices") ?: return emptyList()
        return children(devices.id).filter {
            it.folder && it.name.matches(deviceName) && belongsTo(it, drive, devices.id)
        }
    }

    fun testImages(drive: Drive, device: DriveItem): List<DriveItem> =
        children(device.id).filter { it.file && it.name.matches(sampleName) && belongsTo(it, drive, device.id) }
            .sortedByDescending { it.createdAt }

    fun upload(drive: Drive, deviceId: UUID, jpeg: ByteArray): UploadEvidence {
        val own = initialize(drive, deviceId).ownId
        val name = "graph-demo-${UUID.randomUUID()}.jpg"
        val target = graph.url("drives", drive.id, "root:", "PhotoLibrary", "Devices", deviceId.toString(), "$name:", "content")
            .newBuilder().addQueryParameter("@microsoft.graph.conflictBehavior", "fail").build()
        val uploadedId = graph.json(token, target, "PUT", jpeg.toRequestBody("image/jpeg".toMediaType())).required("id")
        val checked = readImage(drive, own, uploadedId)
        val source = Digest.from(jpeg)
        if (checked.name != name || checked.size != source.bytes) throw DemoFailure("上传后的元数据校验失败")
        return UploadEvidence(checked, source)
    }

    fun readImage(drive: Drive, parentId: String, itemId: String): DriveItem {
        val url = graph.url("me", "drive", "items", itemId)
            .newBuilder().addQueryParameter("\$select", metadataFields).build()
        val image = graph.json(token, url).asItem()
        if (!belongsTo(image, drive, parentId) || image.id != itemId ||
            !image.file || !image.name.matches(sampleName) || (image.size ?: 0) <= 0
        ) throw DemoFailure("云端样例的 ID、归属、类型或大小不匹配")
        return image
    }

    fun thumbnail(itemId: String): ByteArray {
        val url = graph.url("me", "drive", "items", itemId, "thumbnails")
        val sets = graph.json(token, url)["value"]?.jsonArray.orEmpty()
        val image = sequenceOf("medium", "large", "small").firstNotNullOfOrNull { variant ->
            sets.firstNotNullOfOrNull { it.jsonObject.obj(variant)?.str("url") }
        } ?: throw DemoFailure("缩略图暂不可用，请稍后重试")
        return graph.thumbnail(image)
    }

    fun download(drive: Drive, parentId: String, image: DriveItem): ByteArray {
        val current = readImage(drive, parentId, image.id)
        if (image.eTag.isNullOrBlank() || current.eTag != image.eTag || current.size != image.size) {
            throw DemoFailure("图片已变化或缺少版本信息，请重新选择")
        }
        val bytes = graph.content(token, graph.url("me", "drive", "items", image.id, "content"))
        val after = readImage(drive, parentId, image.id)
        if (image.eTag != after.eTag || image.size != after.size || image.size != bytes.size.toLong()) {
            throw DemoFailure("原图版本或大小变化，请重新选择图片")
        }
        return bytes
    }

    private fun children(parentId: String): List<DriveItem> {
        var next = graph.url("me", "drive", "items", parentId, "children")
            .newBuilder().addQueryParameter("\$select", metadataFields).build()
        val visited = mutableSetOf<okhttp3.HttpUrl>()
        val items = mutableListOf<DriveItem>()
        while (visited.add(next) && visited.size <= 100) {
            val result = graph.json(token, next)
            items += (result["value"]?.jsonArray ?: throw DemoFailure("子项响应缺少列表")).map { it.jsonObject.asItem() }
            next = result.str("@odata.nextLink")?.let(graph::nextLink) ?: return items
        }
        throw DemoFailure("目录分页超过 Demo 上限或出现循环")
    }

    private fun findFolder(drive: Drive, parentId: String, name: String): DriveItem? =
        children(parentId).filter { it.name.equals(name, ignoreCase = true) }.let { matches ->
            if (matches.isEmpty()) return@let null
            val match = matches.singleOrNull()
            if (match == null || !match.folder || !belongsTo(match, drive, parentId)) {
                throw DemoFailure("同名目录存在冲突或归属不匹配")
            }
            match
        }

    private fun ensureFolder(drive: Drive, parentId: String, name: String): DriveItem {
        findFolder(drive, parentId, name)?.let { return it }
        val body = graph.jsonBody(buildJsonObject {
            put("name", name)
            put("folder", buildJsonObject {})
            put("@microsoft.graph.conflictBehavior", "fail")
        })
        val url = graph.url("me", "drive", "items", parentId, "children")
        val result = try {
            graph.json(token, url, "POST", body).asItem()
        } catch (e: HttpFailure) {
            if (e.status != 409) throw e
            return findFolder(drive, parentId, name) ?: throw e
        }
        if (!result.folder || !result.name.equals(name, ignoreCase = true) || !belongsTo(result, drive, parentId)) {
            throw DemoFailure("创建的目录归属不匹配")
        }
        return result
    }

    private fun belongsTo(item: DriveItem, drive: Drive, parentId: String) =
        item.parentId == parentId && item.driveId == drive.id

    private fun JsonObject.asItem() = DriveItem(
        id = required("id"),
        name = required("name"),
        parentId = obj("parentReference")?.str("id"),
        driveId = obj("parentReference")?.str("driveId"),
        size = get("size")?.jsonPrimitive?.longOrNull,
        folder = obj("folder") != null,
        file = obj("file") != null,
        eTag = str("eTag"),
        takenAt = obj("photo")?.str("takenDateTime"),
        createdAt = str("createdDateTime"),
    )

    private fun JsonObject.str(key: String) = get(key)?.jsonPrimitive?.contentOrNull
    private fun JsonObject.obj(key: String) = get(key) as? JsonObject
    private fun JsonObject.required(key: String) = str(key)?.takeIf { it.isNotBlank() }
        ?: throw DemoFailure("Graph 响应缺少必要字段")

    private companion object {
        const val UUID_PATTERN = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"
        val deviceName = Regex(UUID_PATTERN, RegexOption.IGNORE_CASE)
        val sampleName = Regex("graph-demo-$UUID_PATTERN\\.jpg")
    }
}
