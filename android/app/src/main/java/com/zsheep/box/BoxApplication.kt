package com.zsheep.box

import android.app.ActivityManager
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import androidx.work.ExistingPeriodicWorkPolicy
import com.zsheep.box.data.db.ProfileRepository
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.service.ProfileUpdateWorker
import com.zsheep.box.ui.viewmodel.DashboardRuntimeHolder
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.setup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

class BoxApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        initLibbox(this)
        createNotificationChannels()
        scheduleRemoteProfileUpdates()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if ((level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            DashboardRuntimeHolder.getInstanceIfCreated()?.onTrimMemory(level)
        }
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
        appScope.launch {
            runCatching {
                val profiles = ProfileRepository(this@BoxApplication).list()
                ProfileUpdateWorker.syncSchedule(
                    context = this@BoxApplication,
                    profiles = profiles,
                    policy = ExistingPeriodicWorkPolicy.KEEP,
                )
            }
        }
    }

    companion object {
        const val VPN_CHANNEL_ID = "sing_box_vpn"
        const val DEFAULT_OOM_MEMORY_LIMIT_BYTES = 384L * 1024L * 1024L

        fun recommendedMemoryLimitBytes(context: Context): Long {
            val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return DEFAULT_OOM_MEMORY_LIMIT_BYTES
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val totalMem = info.totalMem
            return when {
                totalMem <= 0L -> DEFAULT_OOM_MEMORY_LIMIT_BYTES
                totalMem <= 4L * 1024L * 1024L * 1024L -> 192L * 1024L * 1024L
                totalMem <= 6L * 1024L * 1024L * 1024L -> 256L * 1024L * 1024L
                else -> DEFAULT_OOM_MEMORY_LIMIT_BYTES
            }
        }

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
                val memoryLimit = if (ignoreMemoryLimit) 0L else recommendedMemoryLimitBytes(app)
                val opts = SetupOptions(
                    basePath = baseDir.absolutePath,
                    workingPath = workingDir.absolutePath,
                    tempPath = tempDir.absolutePath,
                    fixAndroidStack = true,
                    commandServerListenPort = 0,
                    commandServerSecret = "",
                    logMaxLines = prefs.getMaxLogLines().coerceIn(1, 2000).toLong(),
                    debug = BuildConfig.DEBUG,
                    crashReportSource = "SFA",
                    appVersion = BuildConfig.VERSION_CODE.toString(),
                    appMarketingVersion = BuildConfig.VERSION_NAME,
                    oomKillerEnabled = !ignoreMemoryLimit,
                    oomKillerDisabled = ignoreMemoryLimit,
                    oomMemoryLimit = memoryLimit,
                    powerReportEnabled = false,
                    platformMetadata = JSONObject().apply {
                        put("os", "Android " + Build.VERSION.RELEASE)
                        put("sdk", Build.VERSION.SDK_INT)
                        put("manufacturer", Build.MANUFACTURER)
                        put("model", Build.MODEL)
                    }.toString(),
                )
                setup(opts)
                libboxInitialized = true
            }
        }
    }
}
