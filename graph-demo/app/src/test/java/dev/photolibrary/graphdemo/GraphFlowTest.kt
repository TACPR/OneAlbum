package dev.photolibrary.graphdemo

import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class GraphFlowTest {
    private val deviceA = UUID.fromString("abcdef00-0000-4000-8000-000000000001")
    private val deviceB = UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val sample = File("src/main/assets/demo.jpg").readBytes()

    @Test fun syntheticDevicesCreateReuseUploadAndReadTheSameImage() {
        MockWebServer().use { mock ->
            MockWebServer().use { media ->
                var sampleName = ""
                var uploaded = byteArrayOf()
                val folders = linkedMapOf<String, Pair<String, String>>()
                mock.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.requestUrl!!.pathSegments.drop(4)
                        return when (request.requestUrl!!.encodedPath) {
                            "/v1.0/me/drive" -> json("""{"id":"drive-1"}""")
                            "/v1.0/me/drive/root" -> json("""{"id":"root-1"}""")
                            else -> when {
                                path.last() == "children" && request.method == "GET" -> {
                                    val parent = path.first()
                                    val children = folders.filterValues { it.first == parent }
                                        .map { (id, entry) -> folder(id, entry.second, parent) }
                                    val items = if (parent == "folder-3" && sampleName.isNotEmpty()) {
                                        children + image(sampleName, uploaded.size)
                                    } else children
                                    json(items.joinToString(",", """{"value":[""", "]}"))
                                }
                                path.last() == "children" && request.method == "POST" -> {
                                    val name = Json.parseToJsonElement(request.body.readUtf8())
                                        .jsonObject.getValue("name").jsonPrimitive.content
                                    val parent = path.first()
                                    val id = "folder-${folders.size + 1}"
                                    folders[id] = parent to if (id == "folder-3") name.uppercase() else name
                                    json(folder(id, name, parent), 201)
                                }
                                path.last() == "content" && request.method == "PUT" -> {
                                    sampleName = path[path.lastIndex - 1].removeSuffix(":")
                                    uploaded = request.body.clone().readByteArray()
                                    json("""{"id":"sample-id"}""", 201)
                                }
                                path == listOf("sample-id") -> json(image(sampleName, uploaded.size))
                                path == listOf("sample-id", "thumbnails") ->
                                    json("""{"value":[{"medium":{"url":"${media.url("/thumb?ticket=fake")}"}}]}""")
                                path == listOf("sample-id", "content") ->
                                    MockResponse().setResponseCode(302).setHeader("Location", media.url("/original?ticket=fake"))
                                else -> MockResponse().setResponseCode(404)
                            }
                        }
                    }
                }
                media.enqueue(binary(sample))
                media.enqueue(binary(sample))
                val trace = mutableListOf<String>()
                val a = DemoDrive(GraphClient(mock.url("/v1.0/"), trace::add)) { "synthetic-a" }
                val drive = a.readDrive()
                val own = a.initialize(drive, deviceA)
                assertEquals(own, a.initialize(drive, deviceA))
                val evidence = a.upload(drive, deviceA, sample)
                assertEquals(own.ownId, evidence.item.parentId)
                assertEquals(Digest.from(sample), evidence.source)

                val b = DemoDrive(GraphClient(mock.url("/v1.0/"), trace::add)) { "synthetic-b" }
                val driveB = b.readDrive()
                assertEquals(drive, driveB)
                assertNotEquals(own.ownId, b.initialize(driveB, deviceB).ownId)
                val directory = b.deviceDirectories(driveB).single { it.name == deviceA.toString().uppercase() }
                val listed = b.testImages(driveB, directory).single()
                val verified = b.readImage(driveB, directory.id, listed.id)
                assertEquals(evidence.item.id, verified.id)
                assertArrayEquals(sample, b.thumbnail(verified.id))
                assertEquals(evidence.source, Digest.from(b.download(driveB, directory.id, verified)))

                val requests = List(mock.requestCount) { requireNotNull(mock.takeRequest(1, TimeUnit.SECONDS)) }
                assertEquals(4, requests.count { it.method == "POST" })
                val put = requests.single { it.method == "PUT" }
                assertUploadPath(put, deviceA, sampleName)
                assertEquals("fail", put.requestUrl!!.queryParameter("@microsoft.graph.conflictBehavior"))
                assertArrayEquals(sample, uploaded)
                assertEquals("GET", requests[requests.indexOf(put) + 1].method)
                assertEquals("/v1.0/me/drive/items/sample-id", requests[requests.indexOf(put) + 1].requestUrl!!.encodedPath)
                assertTrue(requests.filter { it.getHeader("Authorization") == "Bearer synthetic-b" }
                    .filter { it.method != "GET" }.all { it.method == "POST" && it.requestUrl!!.pathSegments[4] == "folder-2" })
                assertTrue(requests.none { it.method == "DELETE" })
                repeat(2) { assertNull(media.takeRequest(1, TimeUnit.SECONDS)!!.getHeader("Authorization")) }
                assertTrue(trace.none { it.contains("ticket") || it.contains("Bearer") })
            }
        }
    }

    @Test fun paginatesAndReusesFolderCreatedByAnotherRequestAfterConflict() {
        MockWebServer().use { mock ->
            val next = mock.url("/v1.0/me/drive/items/root-1/children?offset=opaque")
            mock.enqueue(json("""{"value":[],"@odata.nextLink":"$next"}"""))
            mock.enqueue(json("""{"value":[]}"""))
            mock.enqueue(MockResponse().setResponseCode(409))
            mock.enqueue(json("""{"value":[${folder("library", "PhotoLibrary", "root-1")}]}"""))
            mock.enqueue(json("""{"value":[${folder("devices", "Devices", "library")}]}"""))
            mock.enqueue(json("""{"value":[${folder("own", deviceA.toString(), "devices")}]}"""))

            val demo = DemoDrive(GraphClient(mock.url("/v1.0/"))) { "synthetic" }
            assertEquals(DeviceFolders("library", "devices", "own"), demo.initialize(Drive("drive-1", "root-1"), deviceA))
            val requests = List(mock.requestCount) { mock.takeRequest() }
            assertEquals(next, requests[1].requestUrl)
            assertEquals("POST", requests[2].method)
            assertEquals("GET", requests[3].method)
        }
    }

    @Test fun retriesUnauthorizedOnceWithAForcedTokenRefresh() {
        MockWebServer().use { mock ->
            mock.enqueue(MockResponse().setResponseCode(401))
            mock.enqueue(json("""{"id":"drive-1"}"""))
            mock.enqueue(json("""{"id":"root-1"}"""))
            val refresh = mutableListOf<Boolean>()
            val demo = DemoDrive(GraphClient(mock.url("/v1.0/"))) { forced ->
                refresh += forced
                if (forced) "fresh" else "cached"
            }
            assertEquals(Drive("drive-1", "root-1"), demo.readDrive())
            assertEquals(listOf(false, true, false), refresh)
            assertEquals("Bearer cached", mock.takeRequest().getHeader("Authorization"))
            assertEquals("Bearer fresh", mock.takeRequest().getHeader("Authorization"))
        }
    }

    @Test fun rejectsForeignPagination() {
        MockWebServer().use { mock ->
            MockWebServer().use { outside ->
                mock.enqueue(json("""{"value":[],"@odata.nextLink":"${outside.url("/v1.0/children")}"}"""))
                val demo = DemoDrive(GraphClient(mock.url("/v1.0/"))) { "synthetic" }
                assertThrows(DemoFailure::class.java) { demo.initialize(Drive("drive-1", "root-1"), deviceA) }
                assertEquals(0, outside.requestCount)
            }
        }
    }

    @Test fun movedFolderProducesPathFailureWithoutFallingBackToOldFolderId() {
        MockWebServer().use { mock ->
            enqueueExistingFolders(mock)
            mock.enqueue(MockResponse().setResponseCode(404))
            val demo = DemoDrive(GraphClient(mock.url("/v1.0/"))) { "synthetic" }
            val error = assertThrows(HttpFailure::class.java) { demo.upload(Drive("drive-1", "root-1"), deviceA, sample) }
            assertEquals(404, error.status)
            val requests = List(mock.requestCount) { mock.takeRequest() }
            assertEquals(listOf("GET", "GET", "GET", "PUT"), requests.map { it.method })
            val put = requests.last()
            assertUploadPath(put, deviceA, put.requestUrl!!.pathSegments[7].removeSuffix(":"))
        }
    }

    @Test fun uploadAtReplacedPathDoesNotVerifyAgainstTheOriginalParent() {
        MockWebServer().use { mock ->
            enqueueExistingFolders(mock)
            mock.enqueue(json("""{"id":"sample-id"}""", 201))
            mock.enqueue(json(image("graph-demo-$deviceA.jpg", sample.size).replace("folder-3", "replacement")))
            val demo = DemoDrive(GraphClient(mock.url("/v1.0/"))) { "synthetic" }
            val error = assertThrows(DemoFailure::class.java) {
                demo.upload(Drive("drive-1", "root-1"), deviceA, sample)
            }
            assertTrue(error.message!!.contains("归属"))
            assertEquals(5, mock.requestCount)
        }
    }

    @Test fun rejectsDownloadWhenItemChangesWhileContentIsInFlight() {
        MockWebServer().use { mock ->
            val json = image("graph-demo-$deviceA.jpg", sample.size)
            mock.enqueue(json(json))
            mock.enqueue(json(json))
            mock.enqueue(binary(sample))
            mock.enqueue(json(json.replace("version-one", "version-two")))
            val demo = DemoDrive(GraphClient(mock.url("/v1.0/"))) { "synthetic" }
            val drive = Drive("drive-1", "root-1")
            val item = demo.readImage(drive, "folder-3", "sample-id")
            assertThrows(DemoFailure::class.java) { demo.download(drive, "folder-3", item) }
            assertEquals(4, mock.requestCount)
        }
    }

    private fun json(body: String, status: Int = 200) = MockResponse().setResponseCode(status).setBody(body)
    private fun binary(bytes: ByteArray) = MockResponse().setBody(Buffer().write(bytes))

    private fun enqueueExistingFolders(mock: MockWebServer) {
        mock.enqueue(json("""{"value":[${folder("folder-1", "PhotoLibrary", "root-1")}]}"""))
        mock.enqueue(json("""{"value":[${folder("folder-2", "Devices", "folder-1")}]}"""))
        mock.enqueue(json("""{"value":[${folder("folder-3", deviceA.toString(), "folder-2")}]}"""))
    }

    private fun assertUploadPath(request: RecordedRequest, device: UUID, filename: String) {
        assertTrue(filename.startsWith("graph-demo-") && filename.endsWith(".jpg"))
        assertEquals(
            "/v1.0/drives/drive-1/root:/PhotoLibrary/Devices/$device/$filename:/content",
            request.requestUrl!!.encodedPath,
        )
    }

    private fun folder(id: String, name: String, parent: String) = """
        {"id":"$id","name":"$name","folder":{},"parentReference":{"id":"$parent","driveId":"drive-1"}}
    """.trimIndent()

    private fun image(name: String, size: Int) = """
        {"id":"sample-id","name":"$name","size":$size,"file":{},"eTag":"version-one",
         "parentReference":{"id":"folder-3","driveId":"drive-1"}}
    """.trimIndent()
}
