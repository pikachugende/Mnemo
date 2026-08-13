package dev.mnemo.gateway.ble

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.BluetoothProfile
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.mnemo.gateway.MnemoApplication
import dev.mnemo.gateway.R
import dev.mnemo.gateway.data.ClockAnchorRecord
import dev.mnemo.gateway.data.DurableFrameStore
import dev.mnemo.gateway.protocol.AudioPacket
import dev.mnemo.gateway.protocol.MnemoPacketCodec
import java.util.UUID
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import dev.mnemo.gateway.data.ChunkState
import dev.mnemo.gateway.sync.SyncScheduler
import org.json.JSONObject

class BleConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Bluetooth callbacks cannot suspend. An unbounded single-consumer channel
    // prevents silent packet drops; persistent storage-pressure alerts are the
    // operational backstop. Packets are small and the consumer fsyncs in order.
    private val incoming = Channel<ByteArray>(capacity = Channel.UNLIMITED)
    private lateinit var app: MnemoApplication
    private lateinit var durableStore: DurableFrameStore
    private var gatt: BluetoothGatt? = null
    private var control: BluetoothGattCharacteristic? = null
    private var reply: BluetoothGattCharacteristic? = null
    private var audio: BluetoothGattCharacteristic? = null
    private var statusCharacteristic: BluetoothGattCharacteristic? = null
    @Volatile private var clockAnchor: ClockAnchorRecord? = null
    private val priorClockAnchors = mutableMapOf<Long, ClockAnchorRecord>()
    private val sessionsWithoutClockAnchor = mutableSetOf<Long>()
    @Volatile private var wearableDurableThroughSequence: Long? = null
    private var statusReadStartedAtEpochMs: Long = 0
    private var wearableStoragePressure = false
    private val characteristicWriteResults = Channel<Int>(capacity = Channel.BUFFERED)
    private val ackRequests = Channel<Long>(capacity = Channel.CONFLATED)
    private val characteristicWriteMutex = Mutex()
    private var reconnectJob: Job? = null
    private var setupTimeoutJob: Job? = null
    private var stopped = false
    private var reconnectAttempt = 0
    private var negotiatedMtu = 23

    override fun onCreate() {
        super.onCreate()
        app = application as MnemoApplication
        durableStore = DurableFrameStore(this, app.database)
        createNotificationChannel()
        startForegroundNow()
        scope.launch {
            for (bytes in incoming) {
                runCatching { MnemoPacketCodec.decode(bytes) }
                    .onSuccess { packet ->
                        if (packet is AudioPacket) {
                            val anchor = clockAnchor?.takeIf { it.sessionId == packet.sessionId }
                                ?: priorClockAnchor(packet.sessionId)
                            val estimatedStart = anchor?.let {
                                it.epochMs + (packet.monotonicStartUs - it.monotonicUs) / 1000
                            }
                            val result = durableStore.persist(
                                packet,
                                estimatedStart,
                                anchor?.uncertaintyMs ?: UNANCHORED_CLOCK_UNCERTAINTY_MS,
                                wearableDurableThroughSequence,
                            )
                            if (result.durableThroughSequence >= 0) sendAck(result.durableThroughSequence)
                        }
                    }
                    .onFailure {
                        ConnectionStatusStore.set(ConnectionStatus.ERROR)
                        updateNotification(getString(R.string.ble_notification_error))
                    }
            }
        }
        scope.launch {
            for (sequence in ackRequests) {
                val characteristic = control ?: continue
                val currentGatt = gatt ?: continue
                if (hasConnectPermission()) {
                    writeCharacteristic(currentGatt, characteristic, CborControl.ack(sequence))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopConnection()
            ACTION_PLAY_REPLY -> {
                if (!s_connectionStateReady()) connectConfiguredWearable()
                val path = intent.getStringExtra(EXTRA_REPLY_PATH)
                val chunkId = intent.getStringExtra(EXTRA_CHUNK_ID)
                if (path != null && chunkId != null) scope.launch { sendReply(path, chunkId) }
            }
            else -> connectConfiguredWearable()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopped = true
        reconnectJob?.cancel()
        setupTimeoutJob?.cancel()
        if (hasConnectPermission()) runCatching { gatt?.close() }
        gatt = null
        incoming.close()
        ackRequests.close()
        characteristicWriteResults.close()
        scope.coroutineContext[Job]?.cancel()
        ConnectionStatusStore.set(ConnectionStatus.STOPPED)
        super.onDestroy()
    }

    private fun connectConfiguredWearable() {
        if (!hasConnectPermission()) {
            ConnectionStatusStore.set(ConnectionStatus.PERMISSION_REQUIRED)
            return
        }
        stopped = false
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            val address = app.preferences.config.first().wearableAddress
            if (!BluetoothAdapter.checkBluetoothAddress(address)) {
                ConnectionStatusStore.set(ConnectionStatus.ERROR)
                return@launch
            }
            val manager = getSystemService(android.bluetooth.BluetoothManager::class.java)
            val adapter = manager.adapter
            if (adapter?.isEnabled != true) {
                ConnectionStatusStore.set(ConnectionStatus.ERROR)
                return@launch
            }
            ConnectionStatusStore.set(ConnectionStatus.CONNECTING)
            @Suppress("MissingPermission")
            val device = adapter.getRemoteDevice(address)
            @Suppress("MissingPermission")
            gatt?.close()
            @Suppress("MissingPermission")
            gatt = device.connectGatt(
                this@BleConnectionService,
                true,
                callback,
                android.bluetooth.BluetoothDevice.TRANSPORT_LE,
            )
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                reconnectAttempt = 0
                negotiatedMtu = 23
                ConnectionStatusStore.set(ConnectionStatus.DISCOVERING)
                setupTimeoutJob?.cancel()
                setupTimeoutJob = scope.launch {
                    delay(10_000)
                    if (ConnectionStatusStore.status.value == ConnectionStatus.DISCOVERING) {
                        if (hasConnectPermission()) {
                            @Suppress("MissingPermission")
                            runCatching { this@BleConnectionService.gatt?.disconnect() }
                        }
                        scheduleReconnect()
                    }
                }
                if (hasConnectPermission()) {
                    @Suppress("MissingPermission")
                    gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                    @Suppress("MissingPermission")
                    if (!gatt.requestMtu(REQUIRED_ATT_MTU)) failSetup(gatt)
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                control = null
                audio = null
                statusCharacteristic = null
                clockAnchor = null
                wearableDurableThroughSequence = null
                wearableStoragePressure = false
                setupTimeoutJob?.cancel()
                scheduleReconnect()
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (!hasConnectPermission()) return
            if (status != BluetoothGatt.GATT_SUCCESS || mtu < REQUIRED_ATT_MTU) {
                failSetup(gatt)
                return
            }
            negotiatedMtu = mtu
            @Suppress("MissingPermission")
            gatt.discoverServices()
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS || !hasConnectPermission()) {
                scheduleReconnect()
                return
            }
            val service = gatt.getService(SERVICE_UUID) ?: run {
                failSetup(gatt)
                return
            }
            control = service.getCharacteristic(CONTROL_UUID) ?: run {
                failSetup(gatt)
                return
            }
            reply = service.getCharacteristic(REPLY_UUID) ?: run {
                failSetup(gatt)
                return
            }
            audio = service.getCharacteristic(AUDIO_UUID) ?: run {
                failSetup(gatt)
                return
            }
            statusCharacteristic = service.getCharacteristic(STATUS_UUID) ?: run {
                failSetup(gatt)
                return
            }
            statusReadStartedAtEpochMs = System.currentTimeMillis()
            @Suppress("MissingPermission")
            if (!gatt.readCharacteristic(checkNotNull(statusCharacteristic))) failSetup(gatt)
        }

        @Deprecated("Compatibility callback for Android 12 and older")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            @Suppress("DEPRECATION")
            finishStatusRead(gatt, characteristic, characteristic.value, status)
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            finishStatusRead(gatt, characteristic, value, status)
        }

        private fun finishStatusRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            readStatus: Int,
        ) {
            val uncertainty = maxOf(100, System.currentTimeMillis() - statusReadStartedAtEpochMs + 100)
            if (characteristic.uuid != STATUS_UUID ||
                readStatus != BluetoothGatt.GATT_SUCCESS ||
                !acceptStatus(value, uncertainty)
            ) {
                failSetup(gatt)
                return
            }
            subscribeStatus(gatt)
        }

        private fun subscribeStatus(gatt: BluetoothGatt) {
            val statusToSubscribe = statusCharacteristic ?: return
            subscribeCharacteristic(gatt, statusToSubscribe)
        }

        private fun subscribeAudio(gatt: BluetoothGatt) {
            val audioToSubscribe = audio ?: return
            subscribeCharacteristic(gatt, audioToSubscribe)
        }

        private fun subscribeCharacteristic(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (!hasConnectPermission()) return
            @Suppress("MissingPermission")
            if (!gatt.setCharacteristicNotification(characteristic, true)) {
                failSetup(gatt)
                return
            }
            val descriptor = characteristic.getDescriptor(CCCD_UUID) ?: run {
                failSetup(gatt)
                return
            }
            val submitted = if (Build.VERSION.SDK_INT >= 33) {
                @Suppress("MissingPermission")
                gatt.writeDescriptor(
                    descriptor,
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE,
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION", "MissingPermission")
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION", "MissingPermission")
                gatt.writeDescriptor(descriptor)
            }
            if (!submitted) failSetup(gatt)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (descriptor.uuid != CCCD_UUID) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                failSetup(gatt)
                return
            }
            when (descriptor.characteristic.uuid) {
                STATUS_UUID -> subscribeAudio(gatt)
                AUDIO_UUID -> markStreamReady()
            }
        }

        private fun markStreamReady() {
            setupTimeoutJob?.cancel()
            updateNotification(
                getString(
                    if (wearableStoragePressure) {
                        R.string.ble_notification_storage_pressure
                    } else {
                        R.string.ble_notification_text
                    },
                ),
            )
            ConnectionStatusStore.set(
                if (wearableStoragePressure) {
                    ConnectionStatus.STORAGE_PRESSURE
                } else {
                    ConnectionStatus.CONNECTED
                },
            )
        }

        @Deprecated("Compatibility callback for Android 12 and older")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            handleNotification(gatt, characteristic.uuid, characteristic.value.copyOf())
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            handleNotification(gatt, characteristic.uuid, value.copyOf())
        }

        private fun handleNotification(gatt: BluetoothGatt, uuid: UUID, value: ByteArray) {
            when (uuid) {
                AUDIO_UUID -> incoming.trySend(value)
                STATUS_UUID -> {
                    if (!acceptStatus(value, STATUS_NOTIFICATION_UNCERTAINTY_MS)) {
                        failSetup(gatt)
                    } else if (s_connectionStateReady()) {
                        markStreamReady()
                    }
                }
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            characteristicWriteResults.trySend(status)
        }
    }

    private suspend fun sendReply(path: String, chunkId: String) {
        var succeeded = false
        try {
            var waits = 0
            while (!connectionReadyForReply() && waits++ < 150) {
                delay(100)
            }
            check(connectionReadyForReply()) { "Wearable ist nicht für Wiedergabe verbunden" }
            val pcm = wavPcm16Mono16k(File(path).readBytes())
            val characteristic = checkNotNull(reply)
            val currentGatt = checkNotNull(gatt)
            val maximum = maxOf(20, negotiatedMtu - 3)
            var offset = 0
            var failedWrites = 0
            while (offset < pcm.size && failedWrites < 10) {
                val end = minOf(pcm.size, offset + maximum)
                val block = pcm.copyOfRange(offset, end)
                if (!writeCharacteristic(currentGatt, characteristic, block)) {
                    failedWrites += 1
                    delay(50)
                    continue
                }
                failedWrites = 0
                offset = end
            }
            check(offset == pcm.size) { "Antwortübertragung ist wiederholt fehlgeschlagen" }
            succeeded = true
            File(path).delete()
        } catch (_: Exception) {
            succeeded = false
        }
        val chunk = app.database.chunks().get(chunkId)
        if (chunk != null) {
            val sourceDeleted = if (succeeded) {
                chunk.contentPath?.let { sourcePath ->
                    val source = File(sourcePath)
                    !source.exists() || source.delete()
                } ?: true
            } else {
                false
            }
            app.database.chunks().update(
                chunk.copy(
                    state = if (succeeded) ChunkState.SYNCED.name else ChunkState.READY.name,
                    contentPath = if (succeeded && sourceDeleted) null else chunk.contentPath,
                    replyState = if (succeeded) "SENT" else "PENDING",
                    lastError = when {
                        !succeeded -> "Antwort konnte nicht zum Wearable übertragen werden"
                        !sourceDeleted -> "Lokale Frage-Audiodatei konnte nicht gelöscht werden"
                        else -> null
                    },
                ),
            )
        }
        if (!succeeded) SyncScheduler.enqueueForCurrentPolicy(this)
    }

    private fun connectionReadyForReply(): Boolean =
        s_connectionStateReady() && reply != null && hasConnectPermission()

    private fun s_connectionStateReady(): Boolean =
        ConnectionStatusStore.status.value in setOf(
            ConnectionStatus.CONNECTED,
            ConnectionStatus.STORAGE_PRESSURE,
        ) && gatt != null

    private fun wavPcm16Mono16k(bytes: ByteArray): ByteArray {
        require(bytes.size >= 44 && String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE")
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var formatValid = false
        var audio: ByteArray? = null
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4)
            val length = buffer.getInt(offset + 4)
            require(length >= 0 && offset + 8L + length <= bytes.size)
            if (id == "fmt " && length >= 16) {
                val encoding = buffer.getShort(offset + 8).toInt() and 0xffff
                val channels = buffer.getShort(offset + 10).toInt() and 0xffff
                val rate = buffer.getInt(offset + 12)
                val bits = buffer.getShort(offset + 22).toInt() and 0xffff
                formatValid = encoding == 1 && channels == 1 && rate == 16000 && bits == 16
            } else if (id == "data") {
                audio = bytes.copyOfRange(offset + 8, offset + 8 + length)
            }
            offset += 8 + length + (length and 1)
        }
        require(formatValid && audio != null) { "Antwort muss PCM16 mono 16 kHz WAV sein" }
        return audio
    }

    private fun scheduleReconnect() {
        if (stopped) return
        ConnectionStatusStore.set(ConnectionStatus.RETRYING)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            val seconds = minOf(60L, 1L shl minOf(reconnectAttempt++, 6))
            delay(seconds * 1000)
            if (isActive) connectConfiguredWearable()
        }
    }

    private fun sendAck(sequence: Long) {
        ackRequests.trySend(sequence)
    }

    private fun acceptStatus(value: ByteArray, uncertaintyMs: Long): Boolean = runCatching {
        val payload = JSONObject(String(value, Charsets.UTF_8))
        check(payload.getInt("protocol") == 1) { "Unsupported wearable protocol" }
        val now = System.currentTimeMillis()
        val anchor = ClockAnchorRecord(
            sessionId = payload.getString("session").toULong().toLong(),
            monotonicUs = payload.getString("monotonic_now_us").toLong(),
            epochMs = now,
            uncertaintyMs = uncertaintyMs,
            observedAtEpochMs = now,
        )
        val durableAck = payload.optString("durable_ack")
            .takeIf { it.isNotBlank() && it != "null" }
            ?.toULong()
            ?.toLong()
        clockAnchor = anchor
        wearableDurableThroughSequence = durableAck
        wearableStoragePressure = payload.optBoolean("storage_pressure", false)
        scope.launch {
            priorClockAnchors[anchor.sessionId] = anchor
            sessionsWithoutClockAnchor.remove(anchor.sessionId)
            app.database.clockAnchors().put(anchor)
        }
    }.isSuccess

    private suspend fun priorClockAnchor(sessionId: Long): ClockAnchorRecord? {
        priorClockAnchors[sessionId]?.let { return it }
        if (sessionId in sessionsWithoutClockAnchor) return null
        val stored = app.database.clockAnchors().get(sessionId)
        if (stored == null) {
            sessionsWithoutClockAnchor += sessionId
        } else {
            priorClockAnchors[sessionId] = stored
        }
        return stored
    }

    private fun failSetup(currentGatt: BluetoothGatt) {
        ConnectionStatusStore.set(ConnectionStatus.ERROR)
        if (hasConnectPermission()) {
            @Suppress("MissingPermission")
            runCatching { currentGatt.disconnect() }
        }
    }

    private suspend fun writeCharacteristic(
        currentGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
    ): Boolean = characteristicWriteMutex.withLock {
        while (characteristicWriteResults.tryReceive().isSuccess) Unit
        val submitted = if (Build.VERSION.SDK_INT >= 33) {
            @Suppress("MissingPermission")
            currentGatt.writeCharacteristic(
                characteristic,
                value,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
            ) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            characteristic.value = value
            @Suppress("DEPRECATION", "MissingPermission")
            currentGatt.writeCharacteristic(characteristic)
        }
        if (!submitted) return@withLock false
        withTimeoutOrNull(3_000) { characteristicWriteResults.receive() } ==
            BluetoothGatt.GATT_SUCCESS
    }

    private fun stopConnection() {
        stopped = true
        reconnectJob?.cancel()
        setupTimeoutJob?.cancel()
        if (hasConnectPermission()) {
            @Suppress("MissingPermission")
            gatt?.disconnect()
            @Suppress("MissingPermission")
            gatt?.close()
        }
        gatt = null
        ConnectionStatusStore.set(ConnectionStatus.STOPPED)
        stopSelf()
    }

    private fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < 31 || ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_CONNECT,
        ) == PackageManager.PERMISSION_GRANTED

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.ble_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    private fun startForegroundNow() {
        val notification = buildNotification(getString(R.string.ble_notification_text))
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= 29) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
        )
    }

    private fun buildNotification(text: String) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mnemo)
            .setContentTitle(getString(R.string.ble_notification_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(text))
    }

    companion object {
        const val ACTION_START = "dev.mnemo.gateway.START_BLE"
        const val ACTION_STOP = "dev.mnemo.gateway.STOP_BLE"
        const val ACTION_PLAY_REPLY = "dev.mnemo.gateway.PLAY_REPLY"
        const val EXTRA_REPLY_PATH = "reply_path"
        const val EXTRA_CHUNK_ID = "chunk_id"
        private const val CHANNEL_ID = "mnemo_ble"
        private const val NOTIFICATION_ID = 1001
        private const val REQUIRED_ATT_MTU = 247
        private const val STATUS_NOTIFICATION_UNCERTAINTY_MS = 500L
        private const val UNANCHORED_CLOCK_UNCERTAINTY_MS = 315_576_000_000L
        val SERVICE_UUID: UUID = UUID.fromString("7a1e0000-6d6e-656d-6f2d-6d656d6f7279")
        val CONTROL_UUID: UUID = UUID.fromString("7a1e0001-6d6e-656d-6f2d-6d656d6f7279")
        val AUDIO_UUID: UUID = UUID.fromString("7a1e0002-6d6e-656d-6f2d-6d656d6f7279")
        val STATUS_UUID: UUID = UUID.fromString("7a1e0003-6d6e-656d-6f2d-6d656d6f7279")
        val REPLY_UUID: UUID = UUID.fromString("7a1e0004-6d6e-656d-6f2d-6d656d6f7279")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
