package com.zsheep.box

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.service.ProfileUpdateWorker
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.SetupOptions
import java.io.File
import java.util.concurrent.TimeUnit

class BoxApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        initLibbox(this)
        createNotificationChannels()
        scheduleRemoteProfileUpdates()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val vpnChannel = NotificationChannel(
                VPN_CHANNEL_ID,
                getString(R.string.vpn_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(vpnChannel)
        }
    }

    private fun scheduleRemoteProfileUpdates() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<ProfileUpdateWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            ProfileUpdateWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    companion object {
        const val VPN_CHANNEL_ID = "sing_box_vpn"
        const val DEFAULT_OOM_MEMORY_LIMIT_BYTES = 384L * 1024L * 1024L

        @Volatile
        private var libboxInitialized = false

        fun initLibbox(context: Context) {
            if (libboxInitialized) return
            synchronized(this) {
                if (libboxInitialized) return
                val app = context.applicationContext
                val prefs = SharedPreferencesStore.getInstance(app)
                val ignoreMemoryLimit = prefs.isIgnoreMemoryLimit()
                val baseDir = File(app.filesDir, "libbox").apply { mkdirs() }
                val workingDir = File(app.filesDir, "working").apply { mkdirs() }
                val tempDir = File(app.cacheDir, "tmp").apply { mkdirs() }
                val opts = SetupOptions().apply {
                    basePath = baseDir.absolutePath
                    workingPath = workingDir.absolutePath
                    tempPath = tempDir.absolutePath
                    fixAndroidStack = true
                    crashReportSource = "SFA"
                    logMaxLines = prefs.getMaxLogLines().coerceIn(1, 2000).toLong()
                    oomKillerEnabled = !ignoreMemoryLimit
                    oomKillerDisabled = ignoreMemoryLimit
                    oomMemoryLimit = if (ignoreMemoryLimit) 0L else DEFAULT_OOM_MEMORY_LIMIT_BYTES
                }
                Libbox.setup(opts)
                libboxInitialized = true
            }
        }
    }
}
