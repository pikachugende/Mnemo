package dev.mnemo.gateway.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dev.mnemo.gateway.MnemoApplication
import dev.mnemo.gateway.data.SyncMode

object SyncScheduler {
    private const val UNIQUE_WORK = "mnemo-audio-sync"

    suspend fun enqueueForCurrentPolicy(context: Context) {
        val app = context.applicationContext as MnemoApplication
        when (app.preferences.current().syncMode) {
            SyncMode.ALWAYS -> enqueue(context, NetworkType.CONNECTED)
            SyncMode.WIFI_ONLY -> enqueue(context, NetworkType.UNMETERED)
            SyncMode.MANUAL -> Unit
        }
    }

    fun enqueueManual(context: Context) = enqueue(context, NetworkType.CONNECTED)

    private fun enqueue(context: Context, networkType: NetworkType) {
        val constraints = Constraints.Builder().setRequiredNetworkType(networkType).build()
        val request = OneTimeWorkRequestBuilder<AudioSyncWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_WORK,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }
}
