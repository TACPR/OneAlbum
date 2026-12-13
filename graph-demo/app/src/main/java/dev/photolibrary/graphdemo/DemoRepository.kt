package dev.photolibrary.graphdemo

import android.app.Activity
import android.content.Context
import android.graphics.BitmapFactory
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Singleton
internal class DemoRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dao: DemoDao,
    private val auth: MsalAuth,
) {
    val localState = dao.observe()
    val configured = auth.configured

    suspend fun initializeLocal() = dao.create(DemoState(deviceUuid = UUID.randomUUID().toString()))

    suspend fun runWorker() {
        val work = WorkManager.getInstance(context)
        withContext(Dispatchers.IO) {
            work.enqueueUniqueWork("demo-worker", ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<DemoWorker>().build())
                .result.get()
        }
    }

    suspend fun signedIn() = auth.signedIn()
    suspend fun signIn(activity: Activity) = auth.signIn(activity)
    suspend fun signOut() = auth.signOut()

    suspend fun <T> withDrive(
        report: (String) -> Unit,
        operation: suspend DemoDrive.(Drive) -> T,
    ): T = withContext(Dispatchers.IO) {
        val client = DemoDrive(GraphClient(report = report), auth.session())
        client.operation(client.readDrive())
    }

    suspend fun uuid(): UUID = UUID.fromString(dao.get().deviceUuid)

    fun sample() = context.assets.open("demo.jpg").use { it.readBytes() }

    fun persistAndDigest(bytes: ByteArray): Digest {
        val temporary = File.createTempFile("graph-original-", ".jpg", context.cacheDir)
        try {
            temporary.writeBytes(bytes)
            return Digest.from(temporary.readBytes())
        } finally {
            temporary.delete()
        }
    }

    fun decodeThumbnail(bytes: ByteArray): android.graphics.Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) {
            throw DemoFailure("缩略图尺寸无效或超过 Demo 上限")
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw DemoFailure("无法解码缩略图")
    }
}
