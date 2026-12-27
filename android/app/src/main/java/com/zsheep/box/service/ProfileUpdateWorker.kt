package com.zsheep.box.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.zsheep.box.BoxApplication
import com.zsheep.box.data.db.ProfileRepository
import com.zsheep.box.data.db.ProfileType
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.subnet.SubnetConfigPreprocessor
import com.zsheep.box.subnet.SubnetPolicyStore
import io.nekohasekai.libbox.Libbox

class ProfileUpdateWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        BoxApplication.initLibbox(applicationContext)
        val repo = ProfileRepository(applicationContext)
        val prefs = SharedPreferencesStore.getInstance(applicationContext)
        val subnetStore = SubnetPolicyStore.getInstance(applicationContext)
        val selectedId = prefs.getSelectedProfileId()
        val now = System.currentTimeMillis()
        var updatedSelected = false

        val profiles = repo.list()
        for (profile in profiles) {
            if (profile.profileType != ProfileType.REMOTE || !profile.autoUpdate) continue
            val url = profile.remoteURL?.takeIf { it.isNotBlank() } ?: continue
            val intervalMs = profile.autoUpdateInterval.coerceAtLeast(15) * 60_000L
            val lastUpdated = profile.lastUpdated ?: 0L
            if (now - lastUpdated < intervalMs) continue

            runCatching {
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
                Libbox.checkConfig(kernelJSON)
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
        }

        if (updatedSelected && VpnController.status.value == VpnConnectionState.STARTED) {
            VpnController.reloadService()
        }
        return Result.success()
    }

    companion object {
        const val WORK_NAME = "sing_box_remote_profile_update"
    }
}
