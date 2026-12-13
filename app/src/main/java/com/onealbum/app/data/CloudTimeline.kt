package com.onealbum.app.data

import com.onealbum.app.backup.BackupRecord
import com.onealbum.app.backup.CloudMedia
import java.time.Instant
import java.time.format.DateTimeParseException

internal data class TimelineEntry(
    val local: GalleryItem?,
    val cloud: CloudMedia?,
    val date: Instant?
) {
    val key: String get() = local?.let { "local:${it.key}" } ?: "cloud:${cloud!!.driveId}:${cloud.id}"
}

internal fun buildCloudTimeline(
    library: List<GalleryItem>,
    backups: Map<String, BackupRecord>,
    cloud: List<CloudMedia>,
    accountId: String
): List<TimelineEntry> {
    val remaining = cloud.associateBy { it.driveId to it.id }.toMutableMap()
    val locals = library.map { item ->
        val record = backups[item.key]
        val evidence = record?.verification
        val matchingCloud = if (record != null && evidence != null && evidence.accountKey == accountId &&
            evidence.matches(item.media, record)
        ) {
            val key = evidence.driveId to evidence.remoteId
            remaining[key]?.takeIf {
                it.parentId == evidence.parentId && it.sourceDeviceId == evidence.deviceId &&
                    it.eTag == evidence.eTag && it.size == evidence.sourceSize
            }?.also { remaining.remove(key) }
        } else null
        TimelineEntry(item, matchingCloud, timelineDate(item.media, matchingCloud))
    }
    return (locals + remaining.values.map { TimelineEntry(null, it, timelineDate(null, it)) })
        .sortedWith(compareByDescending<TimelineEntry> { it.date }.thenBy { it.key })
}

internal fun timelineDate(local: MediaItem?, cloud: CloudMedia?): Instant? =
    parseCloudDate(cloud?.photoTakenAt) ?:
        local?.dateTaken?.takeIf { it > 0 }?.let(Instant::ofEpochMilli) ?:
        parseCloudDate(cloud?.fileCreatedAt) ?: parseCloudDate(cloud?.createdAt) ?:
        parseCloudDate(cloud?.modifiedAt) ?:
        local?.dateModifiedSeconds?.takeIf { it > 0 }?.let(Instant::ofEpochSecond)

private fun parseCloudDate(raw: String?): Instant? =
    raw?.takeIf { it.isNotBlank() }?.let {
        try {
            Instant.parse(it)
        } catch (_: DateTimeParseException) {
            null
        }
    }
