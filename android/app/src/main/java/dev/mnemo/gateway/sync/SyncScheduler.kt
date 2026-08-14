package dev.mnemo.gateway.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dev.mnemo.gateway.MnemoApplication
import dev.mnemo.gateway.data.SyncMode

internal enum class SyncScheduleReason { NEW_DATA, POLICY_CHANGE, MANUAL }

internal data class SyncSchedulePlan(
    val networkType: NetworkType? = null,
    val existingWorkPolicy: ExistingWorkPolicy? = null,
    val cancelExisting: Boolean = false,
)

internal fun syncSchedulePlan(mode: SyncMode, reason: SyncScheduleReason): SyncSchedulePlan =
    when (reason) {
        SyncScheduleReason.MANUAL -> SyncSchedulePlan(
            NetworkType.CONNECTED,
            ExistingWorkPolicy.REPLACE,
        )
        SyncScheduleReason.POLICY_CHANGE -> when (mode) {
            SyncMode.ALWAYS -> SyncSchedulePlan(NetworkType.CONNECTED, ExistingWorkPolicy.REPLACE)
            SyncMode.WIFI_ONLY -> SyncSchedulePlan(NetworkType.UNMETERED, ExistingWorkPolicy.REPLACE)
            SyncMode.MANUAL -> SyncSchedulePlan(cancelExisting = true)
        }
        SyncScheduleReason.NEW_DATA -> when (mode) {
            SyncMode.ALWAYS -> SyncSchedulePlan(NetworkType.CONNECTED, ExistingWorkPolicy.KEEP)
            SyncMode.WIFI_ONLY -> SyncSchedulePlan(NetworkType.UNMETERED, ExistingWorkPolicy.KEEP)
            SyncMode.MANUAL -> SyncSchedulePlan()
        }
    }

object SyncScheduler {
    private const val UNIQUE_WORK = "mnemo-audio-sync"

    suspend fun enqueueForCurrentPolicy(context: Context) {
        val app = context.applicationContext as MnemoApplication
        apply(context, syncSchedulePlan(app.preferences.current().syncMode, SyncScheduleReason.NEW_DATA))
    }

    suspend fun rescheduleForCurrentPolicy(context: Context) {
        val app = context.applicationContext as MnemoApplication
        apply(
            context,
            syncSchedulePlan(app.preferences.current().syncMode, SyncScheduleReason.POLICY_CHANGE),
        )
    }

    fun enqueueManual(context: Context) =
        apply(context, syncSchedulePlan(SyncMode.MANUAL, SyncScheduleReason.MANUAL))

    private fun apply(context: Context, plan: SyncSchedulePlan) {
        if (plan.cancelExisting) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK)
            return
        }
        val networkType = plan.networkType ?: return
        enqueue(context, networkType, checkNotNull(plan.existingWorkPolicy))
    }

    private fun enqueue(
        context: Context,
        networkType: NetworkType,
        existingWorkPolicy: ExistingWorkPolicy,
    ) {
        val constraints = Constraints.Builder().setRequiredNetworkType(networkType).build()
        val request = OneTimeWorkRequestBuilder<AudioSyncWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_WORK,
            existingWorkPolicy,
            request,
        )
    }
}
