package com.onealbum.app.data

import android.net.Uri
import com.onealbum.app.auth.OneDriveAuth
import com.onealbum.app.backup.CloudMedia
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal class CloudPreviewSource(private val auth: OneDriveAuth) {
    suspend fun resolve(accountId: String, item: CloudMedia, thumbnail: Boolean): String? =
        previewRequests.withPermit {
            val drive = item.driveId ?: return@withPermit null
            val session = auth.session()
            check(session.accountId == accountId)
            val endpoint = Uri.parse("https://graph.microsoft.com/v1.0").buildUpon()
                .appendPath("drives").appendPath(drive).appendPath("items").appendPath(item.id)
            if (thumbnail) endpoint.appendPath("thumbnails").appendPath("0").appendPath("medium")
            val url = URL(endpoint.appendPath("content").build().toString())
            val connection = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Authorization", "Bearer ${session.accessToken}")
            }
            try {
                if (connection.responseCode !in setOf(301, 302, 303, 307, 308)) return@withPermit null
                val location = connection.getHeaderField("Location") ?: return@withPermit null
                val target = URL(url, location)
                target.takeIf {
                    it.protocol == "https" && it.userInfo == null && it.host.isNotBlank() &&
                        auth.signedInId() == accountId
                }?.toString()
            } finally {
                connection.disconnect()
            }
        }

    private companion object {
        val previewRequests = Semaphore(4)
    }
}
