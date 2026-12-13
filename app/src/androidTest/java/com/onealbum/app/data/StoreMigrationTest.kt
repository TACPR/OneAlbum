package com.onealbum.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.RoomDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.onealbum.app.backup.BackupDatabase
import com.onealbum.app.backup.BackupStatus
import com.onealbum.app.backup.BackupStore
import com.onealbum.app.backup.BackupVerification
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoreMigrationTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtureDirectory = Files.createTempDirectory(context.cacheDir.toPath(), "store-migration-").toFile()
    private val backupName = File(fixtureDirectory, BackupDatabase.NAME).absolutePath
    private val libraryName = File(fixtureDirectory, LibraryDatabase.NAME).absolutePath
    private val media = MediaItem(1, Uri.parse("content://media/external/images/media/1"), "image.jpg",
        "image/jpeg", 64, 1000, 17, "DCIM/", false)

    @After
    fun deleteFixtures() {
        fixtureDirectory.deleteRecursively()
    }

    @Test
    fun backupV1MigratesInPlaceWithLegacyOwnership() {
        legacy(backupName, 1) {
            execSQL("""
                CREATE TABLE uploaded (
                    media_key TEXT PRIMARY KEY, modified_seconds INTEGER NOT NULL,
                    remote_id TEXT NOT NULL, uploaded_at INTEGER NOT NULL
                )
            """.trimIndent())
            execSQL("INSERT INTO uploaded VALUES ('i:1',17,'remote',23)")
        }
        BackupDatabase.open(context, backupName).useRoom { room ->
            val store = BackupStore(room)
            val migrated = store.recordFor(media, "legacy")!!
            assertEquals("remote", migrated.remoteId)
            assertEquals(23L, migrated.uploadedAt)
            assertEquals(BackupStatus.BACKED_UP, migrated.status)
            assertEquals("legacy", migrated.stage)
            assertNull(migrated.verification)
            assertNull(store.recordFor(media, "account"))
        }
        BackupDatabase.open(context, backupName).useRoom { assertTrue(BackupStore(it).isUploaded(media, "legacy")) }
    }

    @Test
    fun backupV2PreservesAccountKeyAndStatusWithoutSynthesizingEvidence() {
        legacy(backupName, 2) {
            createBackupTable(version = 2)
            execSQL("INSERT INTO uploaded VALUES ('account','i:1',17,'remote','parent','BACKED_UP','complete',NULL,23,1,24)")
            execSQL("INSERT INTO uploaded VALUES ('other','i:1',17,'different','elsewhere','NOT_BACKED_UP','failed','retry',0,0,25)")
        }
        BackupDatabase.open(context, backupName).useRoom { room ->
            val store = BackupStore(room)
            assertEquals("remote", store.recordFor(media, "account")!!.remoteId)
            assertTrue(store.recordFor(media, "account")!!.metadataUploaded)
            assertNull(store.recordFor(media, "account")!!.verification)
            assertEquals("retry", store.recordFor(media, "other")!!.error)
            assertEquals("other", store.records().getValue(media.key).accountKey)
        }
    }

    @Test
    fun backupV3PreservesFullEvidenceAndRawPayloadAcrossReopen() {
        val proof = BackupVerification("account", "drive", "device", "parent", "remote", "\"v1\"",
            media.uri.toString(), media.size, "a".repeat(64))
        val raw = proof.encode() + "\n"
        legacy(backupName, 3) {
            createBackupTable(version = 3)
            execSQL("""
                INSERT INTO uploaded(account_key, media_key, modified_seconds, remote_id, destination_id,
                    status, stage, uploaded_at, metadata_uploaded, updated_at, verification)
                VALUES ('account','i:1',17,'remote','parent','BACKED_UP','complete',23,1,24,?)
            """.trimIndent(), arrayOf(raw))
        }
        BackupDatabase.open(context, backupName).useRoom { assertEquals(proof, BackupStore(it).recordFor(media, "account")!!.verification) }
        BackupDatabase.open(context, backupName).useRoom { room ->
            assertEquals(raw, room.backups().record(media.key, "account")!!.verification)
            assertEquals(1L, BackupStore(room).count("account"))
        }
    }

    @Test
    fun libraryV1PreservesStatesAlbumsMembershipCascadeAndSequence() {
        legacy(libraryName, 1) {
            setForeignKeyConstraintsEnabled(true)
            execSQL("""
                CREATE TABLE media_state (
                    media_key TEXT PRIMARY KEY, favorite INTEGER NOT NULL DEFAULT 0,
                    archived INTEGER NOT NULL DEFAULT 0, trashed_at INTEGER
                )
            """.trimIndent())
            execSQL("CREATE TABLE albums(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, created_at INTEGER NOT NULL)")
            execSQL("""
                CREATE TABLE album_items(
                    album_id INTEGER NOT NULL, media_key TEXT NOT NULL, PRIMARY KEY(album_id, media_key),
                    FOREIGN KEY(album_id) REFERENCES albums(id) ON DELETE CASCADE
                )
            """.trimIndent())
            execSQL("INSERT INTO media_state VALUES ('i:1',1,1,678)")
            execSQL("INSERT INTO albums VALUES (4,'原相册',55),(90,'删除的相册',56)")
            execSQL("INSERT INTO album_items VALUES (4,'i:1'),(4,'v:2')")
            execSQL("DELETE FROM albums WHERE id=90")
        }
        LibraryDatabase.open(context, libraryName).useRoom { room ->
            val store = LibraryStore(room)
            assertEquals(GalleryItem(media, true, true, 678), store.decorate(listOf(media)).single())
            assertEquals(Album(4, "原相册", 55, setOf("i:1", "v:2")), store.albums().single())
            val newId = store.createAlbum(" 新相册 ")
            assertEquals(91L, newId)
            store.addToAlbum(newId, listOf("i:1", "i:1"))
            store.deleteAlbum(4)
            assertEquals(listOf(AlbumItemRow(newId, "i:1")), room.library().albumItems())
        }
        LibraryDatabase.open(context, libraryName).useRoom { room ->
            val store = LibraryStore(room)
            assertEquals("新相册", store.albums().single().name)
            store.restore(listOf(media.key))
            val state = store.decorate(listOf(media)).single()
            assertTrue(state.archived)
            assertNull(state.trashedAt)
            assertFalse(store.albums().single().mediaKeys.isEmpty())
        }
    }

    private fun <D : RoomDatabase> D.useRoom(block: (D) -> Unit) {
        try {
            block(this)
        } finally {
            close()
        }
    }

    private fun legacy(name: String, version: Int, create: SQLiteDatabase.() -> Unit) {
        val path = context.getDatabasePath(name)
        path.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path, null).use {
            it.create()
            it.version = version
        }
    }

    private fun SQLiteDatabase.createBackupTable(version: Int) {
        val verification = if (version >= 3) ", verification TEXT" else ""
        execSQL("""
            CREATE TABLE uploaded (
                account_key TEXT NOT NULL, media_key TEXT NOT NULL, modified_seconds INTEGER NOT NULL,
                remote_id TEXT NOT NULL DEFAULT '', destination_id TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL DEFAULT 'NOT_BACKED_UP', stage TEXT NOT NULL DEFAULT '', error TEXT,
                uploaded_at INTEGER NOT NULL DEFAULT 0, metadata_uploaded INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL$verification, PRIMARY KEY(account_key, media_key)
            )
        """.trimIndent())
    }
}
