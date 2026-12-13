package com.onealbum.app.data

import android.net.Uri
import com.onealbum.app.auth.OneDriveAuth
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

internal class OfflineVersionReader(private val auth: OneDriveAuth) {
    suspend fun read(expected: OfflineVersion): OfflineOriginal {
        val session = auth.session()
        requireOfflineDownload(session.accountId == expected.accountId, "OneDrive 登录已切换")
        val itemAddress = Uri.parse("https://graph.microsoft.com/v1.0").buildUpon()
            .appendPath("drives").appendPath(expected.driveId)
            .appendPath("items").appendPath(expected.itemId)
            .build()
        val address = itemAddress.buildUpon()
            .appendQueryParameter("\$select", "id,size,eTag,parentReference,file,@microsoft.graph.downloadUrl")
            .build()
        val call = graphGet(address, session.accessToken)
        val item = try {
            val status = call.responseCode
            if (status == 404 || status == 410) throw OfflineVersionChanged()
            if (status != HttpURLConnection.HTTP_OK) throw offlineHttpFailure(status, "复查云端原文件")
            call.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } finally {
            call.disconnect()
        }
        if (item.optJSONObject("file") == null) throw OfflineVersionChanged()
        requireOfflineDownload(auth.signedInId() == expected.accountId, "OneDrive 登录已切换")
        val parent = item.getJSONObject("parentReference")
        val version = OfflineVersion(
            session.accountId, parent.getString("driveId"), item.getString("id"),
            parent.getString("id"), item.getString("eTag"), item.getLong("size")
        )
        return OfflineOriginal(version, item.optString("@microsoft.graph.downloadUrl"))
    }

    suspend fun downloadAddress(expected: OfflineVersion): String {
        val session = auth.session()
        requireOfflineDownload(session.accountId == expected.accountId, "OneDrive 登录已切换")
        val content = Uri.parse("https://graph.microsoft.com/v1.0").buildUpon()
            .appendPath("drives").appendPath(expected.driveId)
            .appendPath("items").appendPath(expected.itemId)
            .appendPath("content").build()
        val call = graphGet(content, session.accessToken)
        return try {
            val status = call.responseCode
            if (status == 404 || status == 410) throw OfflineVersionChanged()
            if (status !in listOf(301, 302, 303, 307, 308)) throw offlineHttpFailure(status, "获取原文件下载地址")
            val location = call.getHeaderField("Location").orEmpty()
            requireOfflineDownload(location.isNotBlank(), "未取得原文件下载地址")
            URL(URL(content.toString()), location).toString()
        } finally {
            call.disconnect()
        }
    }

    private fun graphGet(address: Uri, accessToken: String): HttpURLConnection =
        (URL(address.toString()).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
}
