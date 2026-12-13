package dev.photolibrary.graphdemo

import android.app.Application
import android.content.Context
import androidx.room.*
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

@HiltAndroidApp
class DemoApplication : Application()

@Entity(tableName = "demo_state")
internal data class DemoState(
    @PrimaryKey val id: Int = 1,
    val deviceUuid: String,
    val workerRuns: Int = 0,
)

@Dao
internal interface DemoDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun create(state: DemoState)

    @Query("SELECT * FROM demo_state WHERE id = 1")
    fun observe(): Flow<DemoState?>

    @Query("SELECT * FROM demo_state WHERE id = 1")
    suspend fun get(): DemoState

    @Query("UPDATE demo_state SET workerRuns = workerRuns + 1 WHERE id = 1")
    suspend fun countWorkerRun(): Int
}

@Database(entities = [DemoState::class], version = 1)
internal abstract class DemoDatabase : RoomDatabase() {
    abstract fun demoDao(): DemoDao
}

@Module
@InstallIn(SingletonComponent::class)
internal object DatabaseModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): DemoDatabase =
        Room.databaseBuilder(context, DemoDatabase::class.java, "graph-demo.db").build()

    @Provides
    fun dao(database: DemoDatabase): DemoDao = database.demoDao()
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface DemoWorkerEntryPoint {
    fun demoDao(): DemoDao
}

class DemoWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val entry = EntryPointAccessors.fromApplication(applicationContext, DemoWorkerEntryPoint::class.java)
        return if (entry.demoDao().countWorkerRun() == 1) Result.success() else Result.failure()
    }
}
