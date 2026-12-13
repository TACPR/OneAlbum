package com.onealbum.app.backup

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.onealbum.app.data.MediaItem
import java.util.concurrent.Callable

enum class BackupStatus { BACKED_UP, BACKING_UP, NOT_BACKED_UP }

data class BackupRecord(
    val mediaKey: String,
    val modifiedSeconds: Long,
    val remoteId: String,
    val accountKey: String,
    val destinationId: String,
    val status: BackupStatus,
    val stage: String,
    val error: String?,
    val uploadedAt: Long,
    val metadataUploaded: Boolean,
    val verification: BackupVerification? = null
)

class BackupStore internal constructor(private val db: BackupDatabase) : AutoCloseable {
    constructor(context: Context) : this(BackupDatabase.shared(context))

    private val dao = db.backups()

    // Handles share the application database, which outlives an individual handle.
    override fun close() = Unit

    @Suppress("UNUSED_PARAMETER")
    fun claimLegacy(accountKey: String, destinationId: String) = Unit

    fun isUploaded(item: MediaItem, accountKey: String? = null): Boolean =
        recordFor(item, accountKey)?.status == BackupStatus.BACKED_UP

    fun recordFor(item: MediaItem, accountKey: String? = null): BackupRecord? =
        dao.record(item.key, accountKey)?.toRecord()?.takeIf { it.modifiedSeconds == item.dateModifiedSeconds }

    fun records(accountKey: String? = null): Map<String, BackupRecord> = db.runInTransaction(Callable {
        resetStale()
        buildMap { dao.records(accountKey).forEach { putIfAbsent(it.mediaKey, it.toRecord()) } }
    })

    fun markBackingUp(item: MediaItem, accountKey: String, destinationId: String, stage: String) =
        upsert(item, accountKey, destinationId, BackupStatus.BACKING_UP, stage, null, null, false)

    fun markUploaded(
        item: MediaItem, remoteId: String, accountKey: String = "default",
        destinationId: String = "", metadataUploaded: Boolean = true
    ) = upsert(item, accountKey, destinationId, BackupStatus.BACKED_UP, "complete", null, remoteId, metadataUploaded)

    internal fun markVerified(item: MediaItem, result: UploadResult) {
        val evidence = requireNotNull(result.verification)
        require(result.remoteId == evidence.remoteId && evidence.matchesSource(item.uri.toString(), item.size))
        upsert(
            item, evidence.accountKey, evidence.parentId, BackupStatus.BACKED_UP,
            "complete", null, evidence.remoteId, result.metadataUploaded, evidence
        )
    }

    fun markFailed(item: MediaItem, accountKey: String, destinationId: String, error: String) =
        upsert(item, accountKey, destinationId, BackupStatus.NOT_BACKED_UP, "failed", error, null, false)

    fun markRemoteMissing(remoteIds: Set<String>, accountKey: String, destinationId: String) {
        if (remoteIds.isEmpty()) return
        db.runInTransaction(Runnable {
            resetStale()
            val now = System.currentTimeMillis()
            dao.records(accountKey).filter {
                it.destinationId == destinationId && it.remoteId.isNotBlank() &&
                    it.remoteId !in remoteIds && it.status == BackupStatus.BACKED_UP.name
            }.forEach { dao.markMissing(accountKey, it.mediaKey, it.remoteId, destinationId, now) }
        })
    }

    fun count(accountKey: String? = null): Long = dao.count(accountKey)

    private fun upsert(
        item: MediaItem, accountKey: String, destinationId: String, status: BackupStatus,
        stage: String, error: String?, remoteId: String?, metadataUploaded: Boolean,
        verification: BackupVerification? = null
    ) = db.runInTransaction(Runnable {
        val prior = dao.record(item.key, accountKey)
        val now = System.currentTimeMillis()
        dao.put(
            BackupRow(
                accountKey, item.key, item.dateModifiedSeconds, remoteId ?: prior?.remoteId.orEmpty(),
                destinationId, status.name, stage, error,
                if (status == BackupStatus.BACKED_UP) now else prior?.uploadedAt ?: 0L,
                if (metadataUploaded) 1 else 0, verification?.encode(), now
            )
        )
    })

    private fun resetStale() {
        dao.resetStale(System.currentTimeMillis() - 15 * 60 * 1000L)
    }
}

@Entity(tableName = "uploaded", primaryKeys = ["account_key", "media_key"])
internal data class BackupRow(
    @ColumnInfo(name = "account_key") val accountKey: String,
    @ColumnInfo(name = "media_key") val mediaKey: String,
    @ColumnInfo(name = "modified_seconds") val modifiedSeconds: Long,
    @ColumnInfo(name = "remote_id", defaultValue = "''") val remoteId: String,
    @ColumnInfo(name = "destination_id", defaultValue = "''") val destinationId: String,
    @ColumnInfo(defaultValue = "'NOT_BACKED_UP'") val status: String,
    @ColumnInfo(defaultValue = "''") val stage: String,
    val error: String?,
    @ColumnInfo(name = "uploaded_at", defaultValue = "0") val uploadedAt: Long,
    @ColumnInfo(name = "metadata_uploaded", defaultValue = "0") val metadataUploaded: Int,
    val verification: String?,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
) {
    fun toRecord() = BackupRecord(
        mediaKey, modifiedSeconds, remoteId, accountKey, destinationId,
        runCatching { BackupStatus.valueOf(status) }.getOrDefault(BackupStatus.NOT_BACKED_UP),
        stage, error, uploadedAt, metadataUploaded != 0, BackupVerification.decode(verification)
    )
}

@Dao
internal interface BackupDao {
    @Query("SELECT * FROM uploaded WHERE (:accountKey IS NULL OR account_key = :accountKey) ORDER BY updated_at DESC")
    fun records(accountKey: String?): List<BackupRow>

    @Query("""
        SELECT * FROM uploaded WHERE media_key = :mediaKey AND (:accountKey IS NULL OR account_key = :accountKey)
        ORDER BY updated_at DESC LIMIT 1
    """)
    fun record(mediaKey: String, accountKey: String?): BackupRow?

    @Query("SELECT COUNT(*) FROM uploaded WHERE status = 'BACKED_UP' AND (:accountKey IS NULL OR account_key = :accountKey)")
    fun count(accountKey: String?): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun put(row: BackupRow)

    @Query("""
        UPDATE uploaded SET status = 'NOT_BACKED_UP', stage = 'interrupted', error = '上次备份中断，将自动重试'
        WHERE status = 'BACKING_UP' AND updated_at < :cutoff
    """)
    fun resetStale(cutoff: Long)

    @Query("""
        UPDATE uploaded SET status = 'NOT_BACKED_UP', stage = 'remote_missing',
            error = 'OneDrive 云端副本不存在', updated_at = :now
        WHERE account_key = :accountKey AND media_key = :mediaKey AND remote_id = :remoteId
            AND destination_id = :destinationId AND status = 'BACKED_UP'
    """)
    fun markMissing(accountKey: String, mediaKey: String, remoteId: String, destinationId: String, now: Long)
}

@Database(entities = [BackupRow::class], version = 4)
internal abstract class BackupDatabase : RoomDatabase() {
    abstract fun backups(): BackupDao

    companion object {
        const val NAME = "backup.db"
        private var instance: BackupDatabase? = null

        @Synchronized
        fun shared(context: Context): BackupDatabase =
            instance ?: open(context.applicationContext).also { instance = it }

        fun open(context: Context, name: String = NAME): BackupDatabase =
            Room.databaseBuilder(context, BackupDatabase::class.java, name)
                .addMigrations(legacyV1, legacyV2, legacyV3).build()

        private val legacyV1 = object : Migration(1, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE uploaded RENAME TO uploaded_v1")
                db.execSQL("""
                    CREATE TABLE uploaded (
                        account_key TEXT NOT NULL,
                        media_key TEXT NOT NULL,
                        modified_seconds INTEGER NOT NULL,
                        remote_id TEXT NOT NULL DEFAULT '',
                        destination_id TEXT NOT NULL DEFAULT '',
                        status TEXT NOT NULL DEFAULT 'NOT_BACKED_UP',
                        stage TEXT NOT NULL DEFAULT '',
                        error TEXT,
                        uploaded_at INTEGER NOT NULL DEFAULT 0,
                        metadata_uploaded INTEGER NOT NULL DEFAULT 0,
                        verification TEXT,
                        updated_at INTEGER NOT NULL,
                        PRIMARY KEY(account_key, media_key)
                    )
                """.trimIndent())
                db.execSQL("""
                    INSERT INTO uploaded (
                        account_key, media_key, modified_seconds, remote_id, destination_id,
                        status, stage, error, uploaded_at, metadata_uploaded, updated_at
                    ) SELECT 'legacy', media_key, modified_seconds, remote_id, '',
                        'BACKED_UP', 'legacy', NULL, uploaded_at, 0, uploaded_at
                    FROM uploaded_v1
                """.trimIndent())
                db.execSQL("DROP TABLE uploaded_v1")
            }
        }

        private val legacyV2 = object : Migration(2, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE uploaded ADD COLUMN verification TEXT")
            }
        }

        private val legacyV3 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) = Unit
        }
    }
}
