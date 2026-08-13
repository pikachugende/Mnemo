package dev.mnemo.gateway.ble

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import dev.mnemo.gateway.MnemoApplication
import dev.mnemo.gateway.data.shouldAutoConnectWearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as MnemoApplication
                val config = app.preferences.current()
                val setup = app.preferences.currentSetup()
                if (shouldAutoConnectWearable(setup, config)) {
                    ContextCompat.startForegroundService(
                        context,
                        Intent(context, BleConnectionService::class.java).setAction(BleConnectionService.ACTION_START),
                    )
                }
            } finally {
                pending.finish()
            }
        }
    }
}
