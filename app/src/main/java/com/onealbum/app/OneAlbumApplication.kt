package com.onealbum.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import com.onealbum.app.backup.BackupScheduler

class OneAlbumApplication : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        BackupScheduler.reconcile(this)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components { add(VideoFrameDecoder.Factory()) }
        .crossfade(false)
        .build()
}
