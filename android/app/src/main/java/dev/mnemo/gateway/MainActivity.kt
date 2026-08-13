package dev.mnemo.gateway

import android.Manifest
import android.app.Activity
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.SettingsBluetooth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mnemo.gateway.ble.BleConnectionService
import dev.mnemo.gateway.ble.ConnectionStatus
import dev.mnemo.gateway.data.GatewayConfig
import dev.mnemo.gateway.data.SyncMode
import dev.mnemo.gateway.ui.MnemoTheme
import dev.mnemo.gateway.ui.MnemoTokens
import java.util.regex.Pattern

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { }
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
        requestRuntimePermissions()
        setContent { MnemoApp(viewModel, ::pairWearable) }
    }

    private fun requestRuntimePermissions() {
        val permissions = buildList {
            if (Build.VERSION.SDK_INT >= 31) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(permissions.toTypedArray())
    }

    private fun pairWearable() {
        if (Build.VERSION.SDK_INT < 26 ||
            !packageManager.hasSystemFeature("android.software.companion_device_setup")
        ) {
            viewModel.showMessage("System-Pairing ist nicht verfügbar; BLE-Adresse manuell eintragen")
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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MnemoApp(viewModel: MainViewModel, pairWearable: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    val message by viewModel.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val destinations = listOf(
        Triple("Gerät", Icons.Outlined.SettingsBluetooth, "Wearable und Gateway"),
        Triple("Timeline", Icons.Outlined.History, "Erinnerungen"),
        Triple("Aufgaben", Icons.Outlined.CheckCircleOutline, "Offene Aufgaben"),
        Triple("Fragen", Icons.Outlined.ChatBubbleOutline, "Gedächtnis fragen"),
    )
    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); viewModel.clearMessage() }
    }
    MnemoTheme {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "mnemo",
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontFamily = FontFamily.Serif,
                                ),
                            )
                            Text(
                                destinations[tab].third,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                NavigationBar {
                    destinations.forEachIndexed { index, destination ->
                        NavigationBarItem(
                            selected = tab == index,
                            onClick = { tab = index },
                            icon = {
                                Icon(
                                    destination.second,
                                    contentDescription = destination.third,
                                )
                            },
                            label = {
                                Text(
                                    destination.first,
                                    maxLines = 1,
                                    overflow = TextOverflow.Clip,
                                )
                            },
                        )
                    }
                }
            },
        ) { padding ->
            when (tab) {
                0 -> DeviceScreen(viewModel, pairWearable, Modifier.padding(padding))
                1 -> TimelineScreen(viewModel, Modifier.padding(padding))
                2 -> TaskScreen(viewModel, Modifier.padding(padding))
                else -> ChatScreen(viewModel, Modifier.padding(padding))
            }
        }
    }
}

@Composable
private fun DeviceScreen(
    viewModel: MainViewModel,
    pairWearable: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val stored by viewModel.config.collectAsStateWithLifecycle()
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val pending by viewModel.pending.collectAsStateWithLifecycle()
    val synced by viewModel.synced.collectAsStateWithLifecycle()
    var backend by remember(stored.backendUrl) { mutableStateOf(stored.backendUrl) }
    var deviceId by remember(stored.deviceId) { mutableStateOf(stored.deviceId) }
    var address by remember(stored.wearableAddress) { mutableStateOf(stored.wearableAddress) }
    var deviceToken by remember { mutableStateOf("") }
    var memoryToken by remember { mutableStateOf("") }
    var syncMode by remember(stored.syncMode) { mutableStateOf(stored.syncMode) }
    LazyColumn(
        modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            SectionHeading(
                title = "Gateway einrichten",
                supporting = "Audio bleibt lokal gepuffert, bis die gewählte Sync-Regel eine Übertragung erlaubt.",
            )
        }
        item {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            ) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text("Wearable", style = MaterialTheme.typography.titleMedium)
                            ConnectionStatusLine(connection)
                            Text(
                                "$pending Chunks warten · $synced synchronisiert",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = pairWearable,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                        ) { Text("Koppeln", maxLines = 1) }
                        Button(
                            onClick = viewModel::startConnection,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                            enabled = connection != ConnectionStatus.CONNECTED &&
                                connection != ConnectionStatus.STORAGE_PRESSURE,
                        ) { Text("Verbinden", maxLines = 1) }
                    }
                    OutlinedButton(
                        onClick = viewModel::stopConnection,
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                        enabled = connection != ConnectionStatus.STOPPED,
                    ) { Text("Verbindung stoppen", maxLines = 1) }
                }
            }
        }
        item {
            HorizontalDivider()
            Spacer(Modifier.height(4.dp))
            Text("Verbindung", style = MaterialTheme.typography.titleMedium)
        }
        item {
            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                label = { Text("Wearable-BLE-Adresse") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        }
        item {
            OutlinedTextField(
                value = backend,
                onValueChange = { backend = it },
                label = { Text("Backend-URL (HTTPS)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        }
        item {
            OutlinedTextField(
                value = deviceId,
                onValueChange = { deviceId = it },
                label = { Text("Backend-Geräte-ID") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        }
        item {
            OutlinedTextField(
                value = deviceToken,
                onValueChange = { deviceToken = it },
                label = { Text("Upload-Token") },
                supportingText = { Text("Leer lassen, um den gespeicherten Wert zu behalten") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
        }
        item {
            OutlinedTextField(
                value = memoryToken,
                onValueChange = { memoryToken = it },
                label = { Text("Memory-Token (Lesen/Schreiben)") },
                supportingText = { Text("Leer lassen, um den gespeicherten Wert zu behalten") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
        }
        item {
            Text("Synchronisierung", style = MaterialTheme.typography.titleMedium)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SyncMode.entries.forEach { mode ->
                    FilterChip(
                        selected = mode == syncMode,
                        onClick = { syncMode = mode },
                        label = { Text(mode.label(), maxLines = 1) },
                    )
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        viewModel.saveConfig(
                            GatewayConfig(backend, deviceId, address, syncMode, autoConnect = true),
                            deviceToken,
                            memoryToken,
                        )
                    },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                ) { Text("Einstellungen speichern", maxLines = 1) }
                OutlinedButton(
                    onClick = viewModel::syncNow,
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                ) { Text("Jetzt synchronisieren", maxLines = 1) }
            }
        }
        item { Spacer(Modifier.height(4.dp)) }
    }
}

@Composable
private fun TimelineScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    val events by viewModel.events.collectAsStateWithLifecycle()
    val summary by viewModel.summary.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var summaryPeriod by remember { mutableStateOf("day") }
    var deleteCandidate by remember { mutableStateOf<dev.mnemo.gateway.data.RemoteEvent?>(null) }
    LaunchedEffect(Unit) {
        viewModel.loadEvents()
        viewModel.loadSummary(summaryPeriod)
    }
    deleteCandidate?.let { event ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("Erinnerung löschen?") },
            text = {
                Text(
                    "„${event.title}“ sowie Audio, Transkript, Fakten und Aufgaben werden " +
                        "aus dem aktiven System entfernt. Offline-Backups folgen ihrer eigenen " +
                        "Aufbewahrungsfrist.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteEvent(event)
                        deleteCandidate = null
                    },
                ) {
                    Text("Endgültig löschen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) { Text("Abbrechen") }
            },
        )
    }
    Column(
        modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SectionHeading(
            title = "Erinnerungen",
            supporting = "Durchsuche Ereignisse nach Gespräch, Person oder Thema.",
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf("day" to "Heute", "week" to "Diese Woche").forEach { (period, label) ->
                FilterChip(
                    selected = summaryPeriod == period,
                    onClick = {
                        summaryPeriod = period
                        viewModel.loadSummary(period)
                    },
                    label = { Text(label) },
                )
            }
        }
        summary?.takeIf { it.period == summaryPeriod }?.let { current ->
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                ),
            ) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Zusammenfassung", style = MaterialTheme.typography.titleMedium)
                    Text(current.summary)
                    Text(
                        "${current.eventIds.size} Ereignisse · ${current.start.take(10)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Suchbegriff") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            Button(
                onClick = { viewModel.loadEvents(query) },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
            ) { Text("Erinnerungen durchsuchen", maxLines = 1) }
        }
        if (events.isEmpty()) {
            EmptyState(
                title = "Noch keine Erinnerungen",
                supporting = "Verbinde das Wearable oder ändere den Suchbegriff.",
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(events, key = { it.id }) { event ->
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Column(
                            Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(event.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                event.startedAt.take(16),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Text(event.summary)
                            if (event.people.isNotEmpty()) {
                                Text(
                                    "Personen · ${event.people.joinToString()}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            OutlinedButton(
                                onClick = { deleteCandidate = event },
                                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                            ) {
                                Text("Erinnerung löschen", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.loadTasks() }
    Column(
        modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SectionHeading(
            title = "Offene Aufgaben",
            supporting = "Aus Gesprächen extrahiert und immer mit einem Beleg verknüpft.",
        )
        if (tasks.isEmpty()) {
            EmptyState(
                title = "Alles erledigt",
                supporting = "Neue Aufgaben erscheinen nach der nächsten Verarbeitung automatisch.",
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(tasks, key = { it.id }) { task ->
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Column(
                            Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(task.text, style = MaterialTheme.typography.titleMedium)
                            task.dueAt?.let {
                                Text(
                                    "Fällig · ${it.take(16)}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            if (task.evidenceQuote.isNotBlank()) {
                                Text(
                                    "Beleg · „${task.evidenceQuote}“",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            OutlinedButton(
                                onClick = { viewModel.completeTask(task.id) },
                                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                            ) {
                                Text("Als erledigt markieren", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    val answer by viewModel.answer.collectAsStateWithLifecycle()
    var question by remember { mutableStateOf("") }
    LazyColumn(
        modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            SectionHeading(
                title = "Gedächtnis fragen",
                supporting = "Antworten nennen die Ereignisse, auf denen sie beruhen.",
            )
        }
        item {
        OutlinedTextField(
            question,
            { question = it },
            label = { Text("Was habe ich …?") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
        )
        }
        item {
            Button(
                onClick = { viewModel.ask(question) },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                enabled = question.isNotBlank(),
            ) { Text("Gedächtnis fragen", maxLines = 1) }
        }
        answer?.let { memoryAnswer ->
            item {
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Antwort", style = MaterialTheme.typography.titleMedium)
                        Text(memoryAnswer.answer)
                        if (memoryAnswer.citations.isNotEmpty()) {
                            HorizontalDivider()
                            Text(
                                "Belege · ${memoryAnswer.citations.joinToString()}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (memoryAnswer.degraded) {
                            Text(
                                "Retrieval-Modus · kein Sprachmodell konfiguriert",
                                color = MnemoTokens.Warning,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (memoryAnswer.inference) {
                            Text(
                                "Hinweis · Die Antwort enthält eine ausdrücklich markierte " +
                                    "Schlussfolgerung.",
                                color = MnemoTokens.Warning,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeading(title: String, supporting: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(
            supporting,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun EmptyState(title: String, supporting: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 32.dp),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            supporting,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun ConnectionStatusLine(status: ConnectionStatus) {
    val (label, color) = when (status) {
        ConnectionStatus.STOPPED -> "Gestoppt" to MnemoTokens.InkMuted
        ConnectionStatus.CONNECTING -> "Verbindung wird aufgebaut" to MnemoTokens.Warning
        ConnectionStatus.DISCOVERING -> "Dienste werden geprüft" to MnemoTokens.Warning
        ConnectionStatus.CONNECTED -> "Verbunden" to MnemoTokens.Success
        ConnectionStatus.STORAGE_PRESSURE -> "Speicher fast voll" to MnemoTokens.Warning
        ConnectionStatus.RETRYING -> "Neuer Verbindungsversuch" to MnemoTokens.Warning
        ConnectionStatus.PERMISSION_REQUIRED -> "Bluetooth-Berechtigung fehlt" to MnemoTokens.Error
        ConnectionStatus.ERROR -> "Verbindungsfehler" to MnemoTokens.Error
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
                .semantics { contentDescription = "Statusanzeige" },
        )
        Text(label, color = color, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun SyncMode.label(): String = when (this) {
    SyncMode.ALWAYS -> "Immer"
    SyncMode.WIFI_ONLY -> "WLAN"
    SyncMode.MANUAL -> "Manuell"
}
