package dev.mnemo.gateway.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mnemo.gateway.MainViewModel
import dev.mnemo.gateway.ble.ConnectionStatus
import dev.mnemo.gateway.data.GatewayConfig
import dev.mnemo.gateway.data.SyncMode
import dev.mnemo.gateway.ui.chat.ChatScreen
import dev.mnemo.gateway.ui.recording.PhoneRecordingUiState
import dev.mnemo.gateway.ui.recording.blocksSetupRestart
import dev.mnemo.gateway.ui.setup.SetupGate
import dev.mnemo.gateway.ui.setup.SetupScreen

@Composable
fun MnemoApp(
    viewModel: MainViewModel,
    pairWearable: () -> Unit,
    phoneRecordingState: PhoneRecordingUiState,
    onStartPhoneRecording: () -> Unit,
    onStopPhoneRecording: () -> Unit,
    onDiscardPhoneRecording: () -> Unit,
    onRetryPhoneRecording: () -> Unit,
) {
    val gate by viewModel.setupGate.collectAsStateWithLifecycle()
    val setup by viewModel.setupUiState.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }
    MnemoTheme {
        when (gate) {
            SetupGate.LOADING -> SetupLoadingScreen()
            SetupGate.REQUIRED -> Box(Modifier.fillMaxSize()) {
                SetupScreen(
                    state = setup,
                    onDraftChange = viewModel::updateSetupDraft,
                    onVerifyBackend = viewModel::verifyBackend,
                    onPairWearable = pairWearable,
                    onBack = viewModel::setupBack,
                    onNext = viewModel::setupNext,
                    onFinish = viewModel::finishSetup,
                )
                SnackbarHost(
                    hostState = snackbar,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 86.dp),
                )
            }
            SetupGate.COMPLETE -> MainScaffold(
                viewModel = viewModel,
                pairWearable = pairWearable,
                snackbar = snackbar,
                recordingState = phoneRecordingState,
                onStartRecording = onStartPhoneRecording,
                onStopRecording = onStopPhoneRecording,
                onDiscardRecording = onDiscardPhoneRecording,
                onRetryRecording = onRetryPhoneRecording,
            )
        }
    }
}

@Composable
private fun SetupLoadingScreen() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator()
            Text("Einrichtung wird geladen")
        }
    }
}

private data class Destination(
    val label: String,
    val supporting: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScaffold(
    viewModel: MainViewModel,
    pairWearable: () -> Unit,
    snackbar: SnackbarHostState,
    recordingState: PhoneRecordingUiState,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onDiscardRecording: () -> Unit,
    onRetryRecording: () -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val destinations = listOf(
        Destination("Chat", "Gedächtnis fragen", Icons.Outlined.ChatBubbleOutline),
        Destination("Timeline", "Erinnerungen", Icons.Outlined.History),
        Destination("Aufgaben", "Offene Aufgaben", Icons.Outlined.CheckCircleOutline),
        Destination("Einstellungen", "Gerät und Gateway", Icons.Outlined.Settings),
    )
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
                            style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                        )
                        val activeRecording = recordingState as? PhoneRecordingUiState.Recording
                        Text(
                            activeRecording?.let { "Aufnahme ${formatRecordingTime(it.elapsedSeconds)}" }
                                ?: destinations[tab].supporting,
                            color = if (activeRecording != null) {
                                MnemoTokens.Error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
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
                            Icon(destination.icon, contentDescription = destination.supporting)
                        },
                        label = {
                            Text(destination.label, maxLines = 1, overflow = TextOverflow.Clip)
                        },
                    )
                }
            }
        },
    ) { padding ->
        when (tab) {
            0 -> {
                val chat by viewModel.chat.collectAsStateWithLifecycle()
                ChatScreen(
                    state = chat,
                    recordingState = recordingState,
                    onQuestionChange = viewModel::updateQuestion,
                    onSubmit = viewModel::submitQuestion,
                    onRetry = viewModel::retryQuestion,
                    onStartRecording = onStartRecording,
                    onStopRecording = onStopRecording,
                    onDiscardRecording = onDiscardRecording,
                    onRetryRecording = onRetryRecording,
                    modifier = Modifier.padding(padding),
                )
            }
            1 -> TimelineScreen(viewModel, Modifier.padding(padding))
            2 -> TaskScreen(viewModel, Modifier.padding(padding))
            else -> SettingsScreen(
                viewModel = viewModel,
                pairWearable = pairWearable,
                runSetupAgain = viewModel::restartSetup,
                recordingState = recordingState,
                modifier = Modifier.padding(padding),
            )
        }
    }
}

private fun formatRecordingTime(totalSeconds: Long): String =
    "%02d:%02d".format(totalSeconds.coerceAtLeast(0) / 60, totalSeconds.coerceAtLeast(0) % 60)

@Composable
private fun SettingsScreen(
    viewModel: MainViewModel,
    pairWearable: () -> Unit,
    runSetupAgain: () -> Unit,
    recordingState: PhoneRecordingUiState,
    modifier: Modifier = Modifier,
) {
    val stored by viewModel.config.collectAsStateWithLifecycle()
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val pending by viewModel.pending.collectAsStateWithLifecycle()
    val synced by viewModel.synced.collectAsStateWithLifecycle()
    var backend by rememberSaveable(stored.backendUrl) { mutableStateOf(stored.backendUrl) }
    var deviceId by rememberSaveable(stored.deviceId) { mutableStateOf(stored.deviceId) }
    var address by rememberSaveable(stored.wearableAddress) { mutableStateOf(stored.wearableAddress) }
    // Credentials must never be serialized into Android's saved-instance-state bundle.
    var deviceToken by remember { mutableStateOf("") }
    var memoryToken by remember { mutableStateOf("") }
    var syncMode by rememberSaveable(stored.syncMode) { mutableStateOf(stored.syncMode) }
    val setupBlocked = recordingState.blocksSetupRestart()
    LazyColumn(
        modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            SectionHeading(
                title = "Einstellungen",
                supporting = "Verwalte Audioquelle, Backend und Synchronisierung.",
            )
        }
        item {
            OutlinedButton(
                onClick = runSetupAgain,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                enabled = !setupBlocked,
            ) { Text("Einrichtung erneut starten") }
            Text(
                if (setupBlocked) {
                    "Warte, bis die Aufnahme beendet und gespeichert ist."
                } else {
                    "Gespeicherte Tokens und Audiodaten bleiben erhalten."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        item {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Wearable", style = MaterialTheme.typography.titleMedium)
                    ConnectionStatusLine(connection)
                    Text(
                        "$pending Chunks warten · $synced synchronisiert",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = pairWearable,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                        ) { Text("Koppeln") }
                        Button(
                            onClick = viewModel::startConnection,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                            enabled = connection != ConnectionStatus.CONNECTED &&
                                connection != ConnectionStatus.STORAGE_PRESSURE,
                        ) { Text("Verbinden") }
                    }
                    OutlinedButton(
                        onClick = viewModel::stopConnection,
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                        enabled = connection != ConnectionStatus.STOPPED,
                    ) { Text("Verbindung stoppen") }
                }
            }
        }
        item { HorizontalDivider() }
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
                label = { Text("Memory-Token") },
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
                        label = { Text(mode.label()) },
                    )
                }
            }
        }
        item {
            Button(
                onClick = {
                    viewModel.saveConfig(
                        GatewayConfig(
                            backend,
                            deviceId,
                            address,
                            syncMode,
                            autoConnect = stored.autoConnect,
                        ),
                        deviceToken,
                        memoryToken,
                    )
                },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
            ) { Text("Einstellungen speichern") }
        }
        item {
            OutlinedButton(
                onClick = viewModel::syncNow,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
            ) { Text("Jetzt synchronisieren") }
        }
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
                    "„${event.title}“ sowie Audio, Transkript, Fakten und Aufgaben werden aus dem aktiven System entfernt. Offline-Backups folgen ihrer eigenen Aufbewahrungsfrist.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteEvent(event)
                        deleteCandidate = null
                    },
                ) { Text("Endgültig löschen", color = MaterialTheme.colorScheme.error) }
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
        SectionHeading("Erinnerungen", "Durchsuche Ereignisse nach Gespräch, Person oder Thema.")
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
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
        ) { Text("Erinnerungen durchsuchen") }
        if (events.isEmpty()) {
            EmptyState("Noch keine Erinnerungen", "Verbinde eine Audioquelle oder ändere den Suchbegriff.")
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(events, key = { it.id }) { event ->
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                            ) { Text("Erinnerung löschen") }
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
            "Offene Aufgaben",
            "Aus Gesprächen extrahiert und immer mit einem Beleg verknüpft.",
        )
        if (tasks.isEmpty()) {
            EmptyState(
                "Alles erledigt",
                "Neue Aufgaben erscheinen nach der nächsten Verarbeitung automatisch.",
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(tasks, key = { it.id }) { task ->
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                            ) { Text("Als erledigt markieren") }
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
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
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
            Modifier.size(8.dp).clip(CircleShape).background(color).semantics {
                contentDescription = "Status: $label"
            },
        )
        Text(label, color = color, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun SyncMode.label(): String = when (this) {
    SyncMode.ALWAYS -> "Immer"
    SyncMode.WIFI_ONLY -> "WLAN"
    SyncMode.MANUAL -> "Manuell"
}
