package dev.mnemo.gateway

import android.Manifest
import android.app.Activity
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mnemo.gateway.ble.BleConnectionService
import dev.mnemo.gateway.ui.MnemoApp
import java.util.regex.Pattern

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val permissionHistory by lazy {
        getSharedPreferences(PERMISSION_HISTORY, MODE_PRIVATE)
    }

    private val microphonePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            viewModel.startPhoneRecording()
        } else {
            val permanentlyDenied =
                !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
            viewModel.microphonePermissionDenied(permanentlyDenied)
        }
    }

    private val wearablePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val required = wearablePermissions(includeNotifications = false)
        if (required.all { grants[it] == true || permissionGranted(it) }) {
            pairWearable()
        } else {
            viewModel.wearablePermissionDenied()
        }
        if (Build.VERSION.SDK_INT >= 33 && grants[Manifest.permission.POST_NOTIFICATIONS] == false) {
            viewModel.showMessage("Ohne Benachrichtigungen ist die Hintergrundverbindung eingeschränkt")
        }
    }

    private val associationLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        @Suppress("DEPRECATION")
        val scan = result.data?.getParcelableExtra<android.os.Parcelable>(
            CompanionDeviceManager.EXTRA_DEVICE,
        ) as? ScanResult
        scan?.device?.address?.let(viewModel::setWearableAddress)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val recordingState by viewModel.phoneRecording.collectAsStateWithLifecycle()
            MnemoApp(
                viewModel = viewModel,
                pairWearable = ::requestWearablePermissionsAndPair,
                phoneRecordingState = recordingState,
                onStartPhoneRecording = ::requestMicrophoneAndStart,
                onStopPhoneRecording = viewModel::stopPhoneRecording,
                onDiscardPhoneRecording = viewModel::discardPhoneRecording,
                onRetryPhoneRecording = ::requestMicrophoneAndStart,
            )
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setPhoneRecordingForeground(true)
        when {
            permissionGranted(Manifest.permission.RECORD_AUDIO) ->
                viewModel.microphonePermissionAvailable()
            microphonePermissionWasRequested() &&
                !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) ->
                viewModel.microphonePermissionDenied(permanent = true)
        }
    }

    override fun onStop() {
        if (!isChangingConfigurations) {
            viewModel.setPhoneRecordingForeground(false)
        }
        super.onStop()
    }

    private fun requestMicrophoneAndStart() {
        if (permissionGranted(Manifest.permission.RECORD_AUDIO)) {
            viewModel.startPhoneRecording()
        } else if (microphonePermissionWasRequested() &&
            !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        ) {
            viewModel.microphonePermissionDenied(permanent = true)
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null),
                ),
            )
        } else {
            permissionHistory.edit().putBoolean(MICROPHONE_REQUESTED, true).apply()
            microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun microphonePermissionWasRequested(): Boolean =
        permissionHistory.getBoolean(MICROPHONE_REQUESTED, false)

    private fun requestWearablePermissionsAndPair() {
        val permissions = wearablePermissions(includeNotifications = true)
        val missing = permissions.filterNot(::permissionGranted)
        if (missing.isEmpty()) {
            pairWearable()
        } else {
            wearablePermissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun wearablePermissions(includeNotifications: Boolean): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (includeNotifications && Build.VERSION.SDK_INT >= 33) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun permissionGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun pairWearable() {
        if (Build.VERSION.SDK_INT < 26 ||
            !packageManager.hasSystemFeature("android.software.companion_device_setup")
        ) {
            viewModel.showMessage("System-Pairing ist nicht verfügbar. Trage die BLE-Adresse ein.")
            return
        }
        val filter = BluetoothLeDeviceFilter.Builder()
            .setNamePattern(Pattern.compile("Mnemo.*"))
            .setScanFilter(
                ScanFilter.Builder()
                    .setServiceUuid(ParcelUuid(BleConnectionService.SERVICE_UUID))
                    .build(),
            )
            .build()
        val request = AssociationRequest.Builder()
            .addDeviceFilter(filter)
            .setSingleDevice(false)
            .build()
        val manager = getSystemService(CompanionDeviceManager::class.java)
        if (Build.VERSION.SDK_INT >= 33) {
            manager.associate(
                request,
                mainExecutor,
                object : CompanionDeviceManager.Callback() {
                    override fun onAssociationPending(intentSender: android.content.IntentSender) {
                        associationLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                    }

                    override fun onAssociationCreated(associationInfo: AssociationInfo) {
                        associationInfo.deviceMacAddress?.toString()
                            ?.let(viewModel::setWearableAddress)
                    }

                    override fun onFailure(error: CharSequence?) {
                        viewModel.showMessage(error?.toString() ?: "Wearable wurde nicht gefunden")
                    }
                },
            )
        } else {
            @Suppress("DEPRECATION")
            manager.associate(
                request,
                object : CompanionDeviceManager.Callback() {
                    override fun onDeviceFound(intentSender: android.content.IntentSender) {
                        associationLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                    }

                    override fun onFailure(error: CharSequence?) {
                        viewModel.showMessage(error?.toString() ?: "Wearable wurde nicht gefunden")
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        }
    }

    private companion object {
        const val PERMISSION_HISTORY = "permission_history"
        const val MICROPHONE_REQUESTED = "microphone_requested"
    }
}
