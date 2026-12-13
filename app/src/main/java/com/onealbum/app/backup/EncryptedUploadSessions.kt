package com.onealbum.app.backup

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONException
import org.json.JSONObject

internal class EncryptedUploadSessions(context: Context) : UploadSessionRecords {
    private val file = AtomicFile(File(context.noBackupFilesDir, "onedrive-upload-sessions.v1"))

    fun retainAccount(accountId: String?) = synchronized(lock) {
        if (accountId == null || read().optString("account") != uploadFingerprint(accountId)) file.delete()
    }

    fun retainScope(scope: UploadScope, slots: Set<String>) = synchronized(lock) {
        val current = read()
        if (!matchesScope(current, scope)) {
            file.delete()
        } else {
            val records = current.getJSONObject("records")
            val stale = records.keys().asSequence().filterNot { it in slots }.toList()
            if (stale.isNotEmpty()) {
                stale.forEach(records::remove)
                write(current)
            }
        }
    }

    override fun load(binding: UploadBinding): String? = synchronized(lock) {
        val current = read()
        if (!matchesScope(current, binding.scope)) {
            file.delete()
            return@synchronized null
        }
        val record = current.getJSONObject("records").optJSONObject(binding.slot) ?: return@synchronized null
        if (record.optString("binding") == binding.fingerprint) {
            record.getString("url")
        } else {
            current.getJSONObject("records").remove(binding.slot)
            write(current)
            null
        }
    }

    override fun save(binding: UploadBinding, url: String) = synchronized(lock) {
        val saved = read()
        val current = if (matchesScope(saved, binding.scope)) saved else JSONObject()
            .put("account", uploadFingerprint(binding.scope.accountId))
            .put("scope", scopeFingerprint(binding.scope))
            .put("records", JSONObject())
        current.getJSONObject("records").put(binding.slot, JSONObject().put("binding", binding.fingerprint).put("url", url))
        write(current)
    }

    override fun remove(binding: UploadBinding) = synchronized(lock) {
        val current = read()
        if (matchesScope(current, binding.scope)) {
            val records = current.getJSONObject("records")
            if (records.optJSONObject(binding.slot)?.optString("binding") == binding.fingerprint) {
                records.remove(binding.slot)
                write(current)
            }
        }
    }

    private fun matchesScope(json: JSONObject, scope: UploadScope) = json.optString("scope") == scopeFingerprint(scope)

    private fun scopeFingerprint(scope: UploadScope) = uploadFingerprint(scope.accountId, scope.driveId, scope.deviceFolderId)

    private fun read(): JSONObject {
        val payload = try {
            file.readFully()
        } catch (_: FileNotFoundException) {
            return JSONObject()
        }
        val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey
        if (key == null || payload.size < IV_BYTES + TAG_BYTES) {
            file.delete()
            return JSONObject()
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, payload.copyOfRange(0, IV_BYTES)))
        try {
            val clear = cipher.doFinal(payload, IV_BYTES, payload.size - IV_BYTES)
            return JSONObject(clear.decodeToString())
        } catch (_: AEADBadTagException) {
            file.delete()
            return JSONObject()
        } catch (_: JSONException) {
            file.delete()
            return JSONObject()
        }
    }

    private fun write(value: JSONObject) {
        if (value.getJSONObject("records").length() == 0) {
            file.delete()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        check(cipher.iv.size == IV_BYTES) { "备份会话加密失败" }
        val payload = cipher.iv + cipher.doFinal(value.toString().toByteArray(Charsets.UTF_8))
        val stream = file.startWrite()
        try {
            stream.write(payload)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun encryptionKey(): SecretKey {
        (keyStore().getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    private companion object {
        val lock = Any()
        const val KEY_ALIAS = "onealbum-onedrive-upload-sessions-v1"
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
    }
}
