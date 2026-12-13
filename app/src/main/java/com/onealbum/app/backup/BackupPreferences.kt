package com.onealbum.app.backup

import android.content.Context
import android.util.AtomicFile
import androidx.core.content.edit
import java.io.File
import java.util.UUID

data class BackupDestination(
    val folderId: String,
    val displayPath: String,
    val accountKey: String = "default",
    val driveId: String = ""
)

class BackupPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("backup_preferences", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) = prefs.edit { putBoolean("enabled", value) }

    var wifiOnly: Boolean
        get() = prefs.getBoolean("wifi_only", true)
        set(value) = prefs.edit { putBoolean("wifi_only", value) }

    var destinationFolderId: String
        get() = prefs.getString("destination_folder_id", "").orEmpty()
        set(value) = prefs.edit { putString("destination_folder_id", value) }

    var destinationPath: String
        get() = prefs.getString("destination_path", DEFAULT_PATH) ?: DEFAULT_PATH
        set(value) = prefs.edit { putString("destination_path", value) }

    fun destination(accountKey: String = "default"): BackupDestination? {
        val id = prefs.getString("destination_folder_id:$accountKey", null)
            ?: destinationFolderId.takeIf { accountKey == "default" }.orEmpty()
        val path = prefs.getString("destination_path:$accountKey", null)
            ?: DEFAULT_PATH
        val driveId = prefs.getString("destination_drive_id:$accountKey", null).orEmpty()
        return id.takeIf { it.isNotBlank() }?.let { BackupDestination(it, path, accountKey, driveId) }
    }

    fun saveDestination(destination: BackupDestination) {
        prefs.edit {
            putString("destination_folder_id", destination.folderId)
            putString("destination_path", destination.displayPath)
            putString("destination_folder_id:${destination.accountKey}", destination.folderId)
            putString("destination_path:${destination.accountKey}", destination.displayPath)
            putString("destination_drive_id:${destination.accountKey}", destination.driveId)
        }
    }

    companion object {
        const val DEFAULT_PATH = "/PhotoLibrary/Devices"
    }
}

@Synchronized
internal fun backupDeviceId(context: Context): String {
    val file = AtomicFile(File(context.noBackupFilesDir, "backup-device-uuid"))
    if (file.baseFile.exists() || File("${file.baseFile.path}.bak").exists()) {
        return UUID.fromString(file.readFully().decodeToString()).toString()
    }
    val id = UUID.randomUUID().toString()
    val output = file.startWrite()
    try {
        output.write(id.toByteArray())
        file.finishWrite(output)
    } catch (error: Exception) {
        file.failWrite(output)
        throw error
    }
    return id
}
