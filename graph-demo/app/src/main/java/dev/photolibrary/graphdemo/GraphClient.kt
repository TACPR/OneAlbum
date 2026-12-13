package dev.photolibrary.graphdemo

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

internal class DemoFailure(message: String) : Exception(message)

internal class HttpFailure(val status: Int, trace: String) : Exception(trace)

internal fun interface GraphToken {
    fun get(forceRefresh: Boolean): String
}

internal class GraphClient(
    private val base: HttpUrl = "https://graph.microsoft.com/v1.0/".toHttpUrl(),
    private val report: (String) -> Unit = {},
) {
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    fun url(vararg segments: String): HttpUrl {
        val builder = base.newBuilder()
        segments.forEach { builder.addPathSegment(it) }
        return builder.build()
    }

    fun json(token: GraphToken, url: HttpUrl, method: String = "GET", body: RequestBody? = null): JsonObject =
        graph(token, url, method, body) { response ->
            Json.parseToJsonElement(readBytes(response).decodeToString()).jsonObject
        }

    fun jsonBody(value: JsonObject): RequestBody = value.toString().toRequestBody("application/json".toMediaType())

    fun nextLink(link: String): HttpUrl = link.toHttpUrl().also(::requireGraphUrl)

    fun content(token: GraphToken, url: HttpUrl): ByteArray {
        val result = graph(token, url, allowRedirect = true) { response ->
            if (response.code in redirects) {
                val location = response.header("Location") ?: throw DemoFailure("下载跳转缺少地址")
                DownloadLink(response.request.url.resolve(location) ?: throw DemoFailure("下载跳转地址无效"))
            } else {
                DownloadLink(bytes = readBytes(response))
            }
        }
        return result.bytes ?: media(checkNotNull(result.url), "原图下载")
    }

    fun thumbnail(url: String): ByteArray = media(url.toHttpUrl(), "缩略图下载")

    private fun <T> graph(
        token: GraphToken,
        url: HttpUrl,
        method: String = "GET",
        body: RequestBody? = null,
        allowRedirect: Boolean = false,
        read: (Response) -> T,
    ): T {
        requireGraphUrl(url)
        val label = when {
            url.pathSegments.last() == "thumbnails" -> "Graph 缩略图列表"
            url.pathSegments.last() == "content" -> "Graph 原图入口"
            url.pathSegments.last() == "drive" -> "Graph Drive"
            url.pathSegments.last() == "root" -> "Graph 根目录"
            url.pathSegments.last() == "children" -> "Graph 子项"
            else -> "Graph 元数据"
        }
        val builder = Request.Builder().url(url).method(method, body)
        fun request(forceRefresh: Boolean) = builder.header("Authorization", "Bearer ${token.get(forceRefresh)}").build()
        return try {
            exchange(request(false), label, allowRedirect, read)
        } catch (e: HttpFailure) {
            if (e.status != 401) throw e
            exchange(request(true), label, allowRedirect, read)
        }
    }

    private fun requireGraphUrl(url: HttpUrl) {
        if (url.scheme != base.scheme || url.host != base.host || url.port != base.port ||
            !url.encodedPath.startsWith(base.encodedPath) || url.username.isNotEmpty() || url.password.isNotEmpty()
        ) throw DemoFailure("Graph 地址不在预期范围内")
    }

    private fun media(start: HttpUrl, label: String): ByteArray {
        var url = start
        repeat(6) {
            // The production Graph endpoint is HTTPS. HTTP is available only to injected loopback fixtures.
            val fixture = base.scheme == "http" && url.scheme == "http" && url.host == base.host
            if ((!url.isHttps && !fixture) || url.username.isNotEmpty() || url.password.isNotEmpty()) {
                throw DemoFailure("媒体地址无效")
            }
            val result = exchange(Request.Builder().url(url).build(), label, allowRedirect = true) { response ->
                if (response.code in redirects) {
                    val target = response.header("Location")?.let(url::resolve)
                    DownloadLink(target ?: throw DemoFailure("媒体下载跳转地址无效"))
                } else {
                    DownloadLink(bytes = readBytes(response))
                }
            }
            result.bytes?.let { return it }
            url = checkNotNull(result.url)
        }
        throw DemoFailure("媒体下载跳转次数过多")
    }

    private fun <T> exchange(
        request: Request,
        label: String,
        allowRedirect: Boolean,
        read: (Response) -> T,
    ): T {
        val start = System.nanoTime()
        var status: Int? = null
        var requestHint: String? = null
        try {
            return http.newCall(request).execute().use { response ->
                status = response.code
                requestHint = response.header("request-id")
                    ?.takeIf { it.matches(Regex("[a-fA-F0-9-]{36}")) }?.take(8)
                val retryAfter = response.header("Retry-After")?.toLongOrNull()
                    ?.takeIf { it > 0 }?.let { "，请在 ${it} 秒后重试" }.orEmpty()
                if (!response.isSuccessful && !(allowRedirect && response.code in redirects)) {
                    throw HttpFailure(response.code, "$label ${request.method} HTTP ${response.code}$retryAfter")
                }
                read(response)
            }
        } catch (_: IOException) {
            throw DemoFailure("$label 网络失败，请重试")
        } finally {
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            val id = requestHint?.let { " · 请求 $it…" }.orEmpty()
            report("$label ${request.method} · ${status ?: "网络错误"} · ${elapsed}ms$id")
        }
    }

    private fun readBytes(response: Response): ByteArray {
        val source = response.body?.source() ?: throw DemoFailure("服务返回空响应")
        if (source.request(8 * 1024 * 1024L + 1)) throw DemoFailure("响应超过 Demo 的 8 MiB 上限")
        return source.readByteArray()
    }

    private data class DownloadLink(val url: HttpUrl? = null, val bytes: ByteArray? = null)

    private companion object {
        val redirects = setOf(301, 302, 303, 307, 308)
    }
}
