package com.instadl.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    COMPLETED,
    FAILED
}

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val title: String = "",
    val description: String? = null,
    val mediaUri: String? = null,
    val savedPath: String? = null,
    val fileSizeBytes: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    val isVideo: Boolean = true,
    val progress: Int = 0,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val errorMessage: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
)

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Insert
    suspend fun insert(item: DownloadEntity): Long

    @Query("UPDATE downloads SET progress = :progress, status = :status, title = COALESCE(:title, title) WHERE id = :id")
    suspend fun updateProgress(id: Long, progress: Int, status: DownloadStatus, title: String? = null)

    @Query(
        "UPDATE downloads SET title = :title, description = :description, mediaUri = :mediaUri, " +
            "savedPath = :savedPath, fileSizeBytes = :fileSizeBytes, width = :width, height = :height, " +
            "durationMs = :durationMs, isVideo = :isVideo, progress = 100, status = :status, " +
            "errorMessage = NULL WHERE id = :id"
    )
    suspend fun markCompleted(
        id: Long,
        title: String,
        description: String?,
        mediaUri: String,
        savedPath: String?,
        fileSizeBytes: Long?,
        width: Int?,
        height: Int?,
        durationMs: Long?,
        isVideo: Boolean,
        status: DownloadStatus = DownloadStatus.COMPLETED,
    )

    @Query("UPDATE downloads SET status = :status, errorMessage = :error WHERE id = :id")
    suspend fun markFailed(
        id: Long,
        error: String,
        status: DownloadStatus = DownloadStatus.FAILED,
    )

    @Query(
        "UPDATE downloads SET title = '', description = NULL, mediaUri = NULL, savedPath = NULL, " +
            "fileSizeBytes = NULL, width = NULL, height = NULL, durationMs = NULL, " +
            "status = :status, progress = 0, errorMessage = NULL, timestamp = :now WHERE id = :id"
    )
    suspend fun resetForRetry(
        id: Long,
        now: Long = System.currentTimeMillis(),
        status: DownloadStatus = DownloadStatus.QUEUED,
    )

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM downloads WHERE status IN ('COMPLETED', 'FAILED')")
    suspend fun clearFinished()

    @Query("DELETE FROM downloads")
    suspend fun clearAll()
}

@Database(entities = [DownloadEntity::class], version = 2, exportSchema = false)
abstract class DownloadDatabase : RoomDatabase() {
    abstract fun dao(): DownloadDao

    companion object {
        @Volatile
        private var INSTANCE: DownloadDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN description TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN savedPath TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN fileSizeBytes INTEGER")
                db.execSQL("ALTER TABLE downloads ADD COLUMN width INTEGER")
                db.execSQL("ALTER TABLE downloads ADD COLUMN height INTEGER")
                db.execSQL("ALTER TABLE downloads ADD COLUMN durationMs INTEGER")
            }
        }

        fun get(context: Context): DownloadDatabase =
            INSTANCE ?: synchronized(this) {
                Room.databaseBuilder(
                    context.applicationContext,
                    DownloadDatabase::class.java,
                    "instadl.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
