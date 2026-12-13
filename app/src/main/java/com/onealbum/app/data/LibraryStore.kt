package com.onealbum.app.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.concurrent.Callable

class LibraryStore internal constructor(private val db: LibraryDatabase) : AutoCloseable {
    constructor(context: Context) : this(LibraryDatabase.shared(context))

    private val dao = db.library()

    // Handles share the application database, which outlives an individual handle.
    override fun close() = Unit

    fun decorate(items: List<MediaItem>): List<GalleryItem> {
        val states = dao.states().associateBy { it.mediaKey }
        return items.map { media ->
            val state = states[media.key]
            GalleryItem(media, state?.favorite == true, state?.archived == true, state?.trashedAt)
        }
    }

    fun setFavorite(keys: Collection<String>, value: Boolean) = updateState(keys) { dao.favorite(it, value) }
    fun setArchived(keys: Collection<String>, value: Boolean) = updateState(keys) { dao.archive(it, value) }
    fun moveToTrash(keys: Collection<String>) {
        val now = System.currentTimeMillis()
        updateState(keys) { dao.trash(it, now) }
    }
    fun restore(keys: Collection<String>) = updateState(keys) { dao.trash(it, null) }

    fun deleteState(keys: Collection<String>) = db.runInTransaction(Runnable {
        keys.forEach { key ->
            dao.deleteState(key)
            dao.deleteMemberships(key)
        }
    })

    fun createAlbum(name: String): Long =
        dao.createAlbum(AlbumRow(name = name.trim(), createdAt = System.currentTimeMillis()))

    fun renameAlbum(id: Long, name: String) = dao.renameAlbum(id, name.trim())

    fun deleteAlbum(id: Long) = dao.deleteAlbum(id)

    fun addToAlbum(albumId: Long, keys: Collection<String>) = db.runInTransaction(Runnable {
        keys.forEach { dao.addToAlbum(AlbumItemRow(albumId, it)) }
    })

    fun removeFromAlbum(albumId: Long, keys: Collection<String>) = db.runInTransaction(Runnable {
        keys.forEach { dao.removeFromAlbum(albumId, it) }
    })

    fun albums(): List<Album> = db.runInTransaction(Callable {
        val members = dao.albumItems().groupBy({ it.albumId }, { it.mediaKey })
        dao.albums().map { Album(it.id, it.name, it.createdAt, members[it.id].orEmpty().toSet()) }
    })

    private fun updateState(keys: Collection<String>, update: (String) -> Unit) = db.runInTransaction(Runnable {
        keys.forEach { key ->
            dao.ensureState(key)
            update(key)
        }
    })
}

@Entity(tableName = "media_state")
internal data class MediaStateRow(
    @PrimaryKey @ColumnInfo(name = "media_key") val mediaKey: String,
    @ColumnInfo(defaultValue = "0") val favorite: Boolean,
    @ColumnInfo(defaultValue = "0") val archived: Boolean,
    @ColumnInfo(name = "trashed_at") val trashedAt: Long?
)

@Entity(tableName = "albums")
internal data class AlbumRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

@Entity(
    tableName = "album_items",
    primaryKeys = ["album_id", "media_key"],
    foreignKeys = [
        ForeignKey(
            entity = AlbumRow::class,
            parentColumns = ["id"],
            childColumns = ["album_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
internal data class AlbumItemRow(
    @ColumnInfo(name = "album_id") val albumId: Long,
    @ColumnInfo(name = "media_key") val mediaKey: String
)

@Dao
internal interface LibraryDao {
    @Query("SELECT * FROM media_state")
    fun states(): List<MediaStateRow>

    @Query("INSERT OR IGNORE INTO media_state(media_key) VALUES (:key)")
    fun ensureState(key: String)

    @Query("UPDATE media_state SET favorite = :value WHERE media_key = :key")
    fun favorite(key: String, value: Boolean)

    @Query("UPDATE media_state SET archived = :value WHERE media_key = :key")
    fun archive(key: String, value: Boolean)

    @Query("UPDATE media_state SET trashed_at = :value WHERE media_key = :key")
    fun trash(key: String, value: Long?)

    @Query("DELETE FROM media_state WHERE media_key = :key")
    fun deleteState(key: String)

    @Query("DELETE FROM album_items WHERE media_key = :key")
    fun deleteMemberships(key: String)

    @Insert
    fun createAlbum(album: AlbumRow): Long

    @Query("UPDATE albums SET name = :name WHERE id = :id")
    fun renameAlbum(id: Long, name: String)

    @Query("DELETE FROM albums WHERE id = :id")
    fun deleteAlbum(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun addToAlbum(item: AlbumItemRow)

    @Query("DELETE FROM album_items WHERE album_id = :albumId AND media_key = :key")
    fun removeFromAlbum(albumId: Long, key: String)

    @Query("SELECT * FROM album_items")
    fun albumItems(): List<AlbumItemRow>

    @Query("SELECT * FROM albums ORDER BY created_at DESC")
    fun albums(): List<AlbumRow>
}

@Database(entities = [MediaStateRow::class, AlbumRow::class, AlbumItemRow::class], version = 2)
internal abstract class LibraryDatabase : RoomDatabase() {
    abstract fun library(): LibraryDao

    companion object {
        const val NAME = "library.db"
        private var instance: LibraryDatabase? = null

        @Synchronized
        fun shared(context: Context): LibraryDatabase =
            instance ?: open(context.applicationContext).also { instance = it }

        fun open(context: Context, name: String = NAME): LibraryDatabase =
            Room.databaseBuilder(context, LibraryDatabase::class.java, name)
                .addMigrations(legacyV1).build()

        private val legacyV1 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE media_state RENAME TO media_state_legacy")
                db.execSQL("""
                    CREATE TABLE media_state (
                        media_key TEXT NOT NULL PRIMARY KEY,
                        favorite INTEGER NOT NULL DEFAULT 0,
                        archived INTEGER NOT NULL DEFAULT 0,
                        trashed_at INTEGER
                    )
                """.trimIndent())
                db.execSQL("""
                    INSERT INTO media_state(media_key, favorite, archived, trashed_at)
                    SELECT media_key, favorite, archived, trashed_at FROM media_state_legacy
                """.trimIndent())
                db.execSQL("DROP TABLE media_state_legacy")

                val sequence = db.query("SELECT seq FROM sqlite_sequence WHERE name = 'albums'").use {
                    if (it.moveToFirst()) it.getLong(0) else null
                }
                db.execSQL("CREATE TABLE album_members_legacy AS SELECT album_id, media_key FROM album_items")
                db.execSQL("DROP TABLE album_items")
                db.execSQL("ALTER TABLE albums RENAME TO albums_legacy")
                db.execSQL("""
                    CREATE TABLE albums (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        created_at INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("INSERT INTO albums(id, name, created_at) SELECT id, name, created_at FROM albums_legacy")
                db.execSQL("DROP TABLE albums_legacy")
                if (sequence != null) {
                    db.execSQL("""
                        INSERT INTO sqlite_sequence(name, seq)
                        SELECT 'albums', ? WHERE NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = 'albums')
                    """.trimIndent(), arrayOf(sequence))
                    db.execSQL("UPDATE sqlite_sequence SET seq = MAX(seq, ?) WHERE name = 'albums'", arrayOf(sequence))
                }
                db.execSQL("""
                    CREATE TABLE album_items (
                        album_id INTEGER NOT NULL,
                        media_key TEXT NOT NULL,
                        PRIMARY KEY(album_id, media_key),
                        FOREIGN KEY(album_id) REFERENCES albums(id) ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("""
                    INSERT INTO album_items(album_id, media_key)
                    SELECT album_id, media_key FROM album_members_legacy
                """.trimIndent())
                db.execSQL("DROP TABLE album_members_legacy")
            }
        }
    }
}
