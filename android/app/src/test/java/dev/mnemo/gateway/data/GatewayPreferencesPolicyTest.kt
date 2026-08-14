package dev.mnemo.gateway.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayPreferencesPolicyTest {
    private val wearableConfig = GatewayConfig(
        wearableAddress = "AA:BB:CC:DD:EE:FF",
        autoConnect = true,
    )

    @Test
    fun onlyWearableSourceAutoConnectsAtBoot() {
        assertTrue(
            shouldAutoConnectWearable(
                SetupPreferences(onboardingVersion = 1, audioSource = AudioSource.WEARABLE),
                wearableConfig,
            ),
        )
        assertFalse(
            shouldAutoConnectWearable(
                SetupPreferences(onboardingVersion = 1, audioSource = AudioSource.PHONE),
                wearableConfig,
            ),
        )
    }

    @Test
    fun wearableNeedsAddressAndAutoConnectPreference() {
        val setup = SetupPreferences(onboardingVersion = 1, audioSource = AudioSource.WEARABLE)

        assertFalse(shouldAutoConnectWearable(setup, wearableConfig.copy(autoConnect = false)))
        assertFalse(shouldAutoConnectWearable(setup, wearableConfig.copy(wearableAddress = "")))
    }
}
