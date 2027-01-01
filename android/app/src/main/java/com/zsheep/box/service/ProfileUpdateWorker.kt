package com.zsheep.box.service

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.zsheep.box.BoxApplication
import com.zsheep.box.data.db.ProfileEntity
import com.zsheep.box.data.db.ProfileRepository
import com.zsheep.box.data.db.ProfileType
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.subnet.SubnetConfigPreprocessor
import com.zsheep.box.subnet.SubnetPolicyStore
import io.nekohasekai.libbox.checkConfig
import java.io.IOException
import java.util.concurrent.TimeUnit

class ProfileUpdateWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val repo = ProfileRepository(applicationContext)
        val profiles = repo.list()
        val autoUpdateProfiles = profiles.filter {
            it.profileType == ProfileType.REMOTE &&
                it.autoUpdate &&
                !it.remoteURL.isNullOrBlank()
        }
        if (autoUpdateProfiles.isEmpty()) {
            cancelScheduledUpdates(applicationContext)
            return Result.success()
        }

        val prefs = SharedPreferencesStore.getInstance(applicationContext)
        val subnetStore = SubnetPolicyStore.getInstance(applicationContext)
        val selectedId = prefs.getSelectedProfileId()
        val now = System.currentTimeMillis()
        var updatedSelected = false
        var hadRetryableFailure = false
        var libboxReady = false

        for (profile in autoUpdateProfiles) {
            val url = profile.remoteURL ?: continue
            val intervalMs = profile.autoUpdateInterval.coerceAtLeast(MIN_INTERVAL_MINUTES.toInt()) * 60_000L
            val lastUpdated = profile.lastUpdated ?: 0L
            if (now - lastUpdated < intervalMs) continue

            val result = runCatching {
                val downloaded = repo.fetchRemoteConfig(url)
                val extracted = SubnetConfigPreprocessor.extractAndNormalize(
                    rawJSON = downloaded,
                    profileId = profile.id,
                    store = subnetStore,
                    persist = false,
                )
                val kernelJSON = SubnetConfigPreprocessor.prepareConfigForKernel(
                    rawJSON = extracted.sanitizedJSON,
                    profileId = profile.id,
                    store = subnetStore,
                ).kernelJSON
                if (!libboxReady) {
                    BoxApplication.initLibbox(applicationContext)
                    libboxReady = true
                }
                checkConfig(kernelJSON)
                if (extracted.extractedGroups.isNotEmpty()) {
                    subnetStore.saveGroups(extracted.extractedGroups, profile.id)
                }
                profile.writeContent(extracted.sanitizedJSON)
                repo.update(profile.copy(lastUpdated = System.currentTimeMillis()))
                prefs.notifyProfileUpdated()
                if (profile.id == selectedId) {
                    updatedSelected = true
                }
            }
            val error = result.exceptionOrNull()
            if (error != null && isRetryableFetchError(error)) {
                hadRetryableFailure = true
            }
        }

        if (updatedSelected && VpnController.status.value == VpnConnectionState.STARTED) {
            VpnController.reloadService()
        }
        return if (hadRetryableFailure && runAttemptCount < MAX_RETRY_ATTEMPTS) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    companion object {
        const val WORK_NAME = "sing_box_remote_profile_update"
        private const val MIN_INTERVAL_MINUTES = 15L
        private const val MAX_RETRY_ATTEMPTS = 3
        private const val BACKOFF_DELAY_MINUTES = 15L

        fun computeRepeatIntervalMinutes(profiles: List<ProfileEntity>): Long? {
            return profiles
                .asSequence()
                .filter {
                    it.profileType == ProfileType.REMOTE &&
                        it.autoUpdate &&
                        !it.remoteURL.isNullOrBlank()
                }
                .map { it.autoUpdateInterval.toLong().coerceAtLeast(MIN_INTERVAL_MINUTES) }
                .minOrNull()
        }

        fun isRetryableFetchError(error: Throwable): Boolean {
            if (error is IOException) return true
            val msg = error.message ?: return false
            return msg.startsWith("HTTP 5") || msg.startsWith("HTTP 429") || msg.startsWith("HTTP 408")
        }

        fun cancelScheduledUpdates(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
        }

        fun syncSchedule(
            context: Context,
            profiles: List<ProfileEntity>,
            policy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.UPDATE,
        ) {
            val intervalMinutes = computeRepeatIntervalMinutes(profiles)
            val wm = WorkManager.getInstance(context.applicationContext)
            if (intervalMinutes == null) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<ProfileUpdateWorker>(intervalMinutes, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_DELAY_MINUTES, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, policy, request)
        }
    }
}
