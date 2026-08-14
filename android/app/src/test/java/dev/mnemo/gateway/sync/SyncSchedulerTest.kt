package dev.mnemo.gateway.sync

import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import dev.mnemo.gateway.data.SyncMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncSchedulerTest {
    @Test
    fun policyChangeReplacesStaleNetworkConstraint() {
        assertEquals(
            SyncSchedulePlan(NetworkType.UNMETERED, ExistingWorkPolicy.REPLACE),
            syncSchedulePlan(SyncMode.WIFI_ONLY, SyncScheduleReason.POLICY_CHANGE),
        )
        assertEquals(
            SyncSchedulePlan(NetworkType.CONNECTED, ExistingWorkPolicy.REPLACE),
            syncSchedulePlan(SyncMode.ALWAYS, SyncScheduleReason.POLICY_CHANGE),
        )
    }

    @Test
    fun manualModeCancelsAutomaticWorkAndManualActionOverridesIt() {
        assertTrue(
            syncSchedulePlan(SyncMode.MANUAL, SyncScheduleReason.POLICY_CHANGE).cancelExisting,
        )
        assertEquals(
            SyncSchedulePlan(NetworkType.CONNECTED, ExistingWorkPolicy.REPLACE),
            syncSchedulePlan(SyncMode.MANUAL, SyncScheduleReason.MANUAL),
        )
    }

    @Test
    fun newDataKeepsCompatibleExistingWork() {
        assertEquals(
            SyncSchedulePlan(NetworkType.CONNECTED, ExistingWorkPolicy.KEEP),
            syncSchedulePlan(SyncMode.ALWAYS, SyncScheduleReason.NEW_DATA),
        )
    }
}
