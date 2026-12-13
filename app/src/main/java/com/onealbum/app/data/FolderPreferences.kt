package com.onealbum.app.data

import android.content.Context
import androidx.core.content.edit

class FolderPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("folder_preferences", Context.MODE_PRIVATE)

    val hiddenFolderKeys: Set<String>
        get() = prefs.getStringSet(KEY_HIDDEN, emptySet()).orEmpty().toSet()

    val backupDisabledFolderKeys: Set<String>
        get() = prefs.getStringSet(KEY_BACKUP_DISABLED, emptySet()).orEmpty().toSet()

    fun isVisible(folderKey: String): Boolean = folderKey !in hiddenFolderKeys

    fun isBackupEnabled(folderKey: String): Boolean = folderKey !in backupDisabledFolderKeys

    fun setVisible(folderKey: String, visible: Boolean) = updateSet(KEY_HIDDEN, folderKey, !visible)

    fun setBackupEnabled(folderKey: String, enabled: Boolean) =
        updateSet(KEY_BACKUP_DISABLED, folderKey, !enabled)

    fun setAllVisible(folderKeys: Collection<String>, visible: Boolean) {
        prefs.edit {
            putStringSet(KEY_HIDDEN, if (visible) emptySet() else folderKeys.toSet())
        }
    }

    fun setAllBackupEnabled(folderKeys: Collection<String>, enabled: Boolean) {
        prefs.edit {
            putStringSet(KEY_BACKUP_DISABLED, if (enabled) emptySet() else folderKeys.toSet())
        }
    }

    private fun updateSet(key: String, value: String, present: Boolean) {
        val values = prefs.getStringSet(key, emptySet()).orEmpty().toMutableSet()
        if (present) values.add(value) else values.remove(value)
        prefs.edit { putStringSet(key, values) }
    }

    private companion object {
        const val KEY_HIDDEN = "hidden_folder_keys"
        const val KEY_BACKUP_DISABLED = "backup_disabled_folder_keys"
    }
}
