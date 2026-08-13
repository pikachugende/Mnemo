package dev.mnemo.gateway.ui.setup

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.mnemo.gateway.data.AudioSource
import dev.mnemo.gateway.data.SyncMode
import dev.mnemo.gateway.ui.MnemoTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(
    state: SetupUiState,
    onDraftChange: (SetupDraft) -> Unit,
    onVerifyBackend: () -> Unit,
    onPairWearable: () -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("mnemo einrichten", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Schritt ${state.step.position} von ${SetupStep.COUNT}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                },
            )
        },
        bottomBar = {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.step != SetupStep.WELCOME) {
                    OutlinedButton(
                        onClick = onBack,
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                        enabled = !state.isSaving,
                    ) { Text("Zurück") }
                }
                Button(
                    onClick = if (state.step == SetupStep.REVIEW) onFinish else onNext,
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                    enabled = !state.isSaving &&
                        state.backendVerification !is BackendVerificationState.Checking,
                ) {
                    if (state.isSaving) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(end = 8.dp),
                        )
                        Text("Speichern")
                    } else {
                        Text(if (state.step == SetupStep.REVIEW) "Einrichtung abschließen" else "Weiter")
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item { Spacer(Modifier.height(4.dp)) }
            item {
                when (state.step) {
                    SetupStep.WELCOME -> WelcomeStep()
                    SetupStep.BACKEND -> BackendStep(state, onDraftChange, onVerifyBackend)
                    SetupStep.SOURCE -> SourceStep(state, onDraftChange, onPairWearable)
                    SetupStep.PRIVACY -> PrivacyStep(state, onDraftChange)
                    SetupStep.REVIEW -> ReviewStep(state)
                }
            }
            state.validationMessage?.let { message ->
                item { SetupError(message) }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun WelcomeStep() {
    SetupSection(
        title = "Dein Gedächtnis, unter deiner Kontrolle",
        supporting = "Mnemo speichert Audio zunächst auf deinem Gerät und sendet es nach deiner Sync-Regel an deinen eigenen Server.",
    ) {
        InfoCard(
            title = "Was du einrichtest",
            body = "Verbinde zuerst dein Backend. Danach wählst du das Telefon oder ein ESP32-Wearable als Audioquelle.",
        )
        InfoCard(
            title = "Aufnahme bleibt sichtbar",
            body = "Informiere beteiligte Personen und beachte die Regeln an deinem Aufenthaltsort. Du entscheidest, wann aufgenommen wird.",
        )
    }
}

@Composable
private fun BackendStep(
    state: SetupUiState,
    onDraftChange: (SetupDraft) -> Unit,
    onVerifyBackend: () -> Unit,
) {
    SetupSection(
        title = "Backend verbinden",
        supporting = "Kopiere die Android-Zugangsdaten, die das Setup auf deinem Server ausgegeben hat.",
    ) {
        OutlinedTextField(
            value = state.draft.backendUrl,
            onValueChange = { onDraftChange(state.draft.copy(backendUrl = it)) },
            label = { Text("Backend-URL (HTTPS)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        OutlinedTextField(
            value = state.draft.deviceId,
            onValueChange = { onDraftChange(state.draft.copy(deviceId = it)) },
            label = { Text("Geräte-ID") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        SecretField(
            value = state.draft.deviceToken,
            onValueChange = { onDraftChange(state.draft.copy(deviceToken = it)) },
            label = "Upload-Token",
            hasStoredValue = state.hasStoredDeviceToken,
        )
        SecretField(
            value = state.draft.memoryToken,
            onValueChange = { onDraftChange(state.draft.copy(memoryToken = it)) },
            label = "Memory-Token",
            hasStoredValue = state.hasStoredMemoryToken,
        )
        Button(
            onClick = onVerifyBackend,
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
            enabled = state.backendVerification !is BackendVerificationState.Checking,
        ) {
            Text(
                if (state.backendVerification is BackendVerificationState.Checking) {
                    "Verbindung wird geprüft"
                } else {
                    "Verbindung prüfen"
                },
            )
        }
        VerificationStatus(state.backendVerification)
    }
}

@Composable
private fun SecretField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    hasStoredValue: Boolean,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        supportingText = if (hasStoredValue) {
            { Text("Gespeicherter Wert bleibt erhalten, wenn das Feld leer ist") }
        } else {
            null
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
    )
}

@Composable
private fun VerificationStatus(status: BackendVerificationState) {
    when (status) {
        BackendVerificationState.Idle -> Text(
            "Noch nicht geprüft",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        BackendVerificationState.Checking -> Row(
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator()
            Text("Server und Zugangsdaten werden geprüft")
        }
        BackendVerificationState.Success -> Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.CheckCircleOutline, contentDescription = null, tint = MnemoTokens.Success)
            Text("Backend und beide Tokens funktionieren", color = MnemoTokens.Success)
        }
        is BackendVerificationState.Error -> SetupError(status.message)
    }
}

@Composable
private fun SourceStep(
    state: SetupUiState,
    onDraftChange: (SetupDraft) -> Unit,
    onPairWearable: () -> Unit,
) {
    SetupSection(
        title = "Audioquelle wählen",
        supporting = "Du kannst später erneut durch diese Einrichtung gehen.",
    ) {
        Column(
            Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SourceChoice(
                selected = state.draft.audioSource == AudioSource.PHONE,
                icon = { Icon(Icons.Outlined.Mic, contentDescription = null) },
                title = "Telefon-Mikrofon",
                body = "Ideal zum Testen ohne zusätzliche Hardware.",
                onClick = { onDraftChange(state.draft.copy(audioSource = AudioSource.PHONE)) },
            )
            SourceChoice(
                selected = state.draft.audioSource == AudioSource.WEARABLE,
                icon = { Icon(Icons.Outlined.Bluetooth, contentDescription = null) },
                title = "ESP32-Wearable",
                body = "Empfängt gepufferte Aufnahmen über Bluetooth Low Energy.",
                onClick = { onDraftChange(state.draft.copy(audioSource = AudioSource.WEARABLE)) },
            )
        }
        if (state.draft.audioSource == AudioSource.WEARABLE) {
            HorizontalDivider()
            Text(
                "Bluetooth wird erst angefragt, wenn du auf Koppeln tippst.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedButton(
                onClick = onPairWearable,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
            ) { Text("Wearable koppeln") }
            OutlinedTextField(
                value = state.draft.wearableAddress,
                onValueChange = { onDraftChange(state.draft.copy(wearableAddress = it)) },
                label = { Text("BLE-Adresse") },
                supportingText = { Text("Beispiel: AA:BB:CC:DD:EE:FF") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        }
    }
}

@Composable
private fun SourceChoice(
    selected: Boolean,
    icon: @Composable () -> Unit,
    title: String,
    body: String,
    onClick: () -> Unit,
) {
    Card(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = 72.dp).selectable(
            selected = selected,
            onClick = onClick,
            role = Role.RadioButton,
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ),
    ) {
        Row(
            Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null)
            icon()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun PrivacyStep(state: SetupUiState, onDraftChange: (SetupDraft) -> Unit) {
    SetupSection(
        title = "Sync und Privatsphäre",
        supporting = "Nicht gesendete Aufnahmen bleiben im privaten App-Speicher gepuffert.",
    ) {
        Text("Wann darf Mnemo synchronisieren?", style = MaterialTheme.typography.titleMedium)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SyncMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.draft.syncMode == mode,
                    onClick = { onDraftChange(state.draft.copy(syncMode = mode)) },
                    label = { Text(mode.setupLabel()) },
                )
            }
        }
        InfoCard(
            title = "Du behältst die Kontrolle",
            body = "Stoppe Aufnahmen sichtbar in der App. Lösche Erinnerungen über die Timeline. Server-Backups folgen ihrer eigenen Aufbewahrung.",
        )
    }
}

@Composable
private fun ReviewStep(state: SetupUiState) {
    SetupSection(
        title = "Bereit für Mnemo",
        supporting = "Prüfe deine Auswahl. Erst danach wird die Einrichtung als abgeschlossen gespeichert.",
    ) {
        ReviewRow("Backend", state.draft.backendUrl)
        ReviewRow("Audioquelle", when (state.draft.audioSource) {
            AudioSource.PHONE -> "Telefon-Mikrofon"
            AudioSource.WEARABLE -> "ESP32-Wearable"
            null -> "Nicht gewählt"
        })
        if (state.draft.audioSource == AudioSource.WEARABLE) {
            ReviewRow("Wearable", state.draft.wearableAddress)
        }
        ReviewRow("Synchronisierung", state.draft.syncMode.setupLabel())
        InfoCard(
            title = "Danach startet der Chat",
            body = "Aufnahmen und Antworten sind getrennt. Du kannst sofort fragen, sobald dein Backend Erinnerungen verarbeitet hat.",
        )
    }
}

@Composable
private fun ReviewRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        Text(value.ifBlank { "Nicht angegeben" }, style = MaterialTheme.typography.bodyLarge)
    }
    HorizontalDivider()
}

@Composable
private fun SetupSection(
    title: String,
    supporting: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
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
        content()
    }
}

@Composable
private fun InfoCard(title: String, body: String) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun SetupError(message: String) {
    Card(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Text(
            message,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(14.dp),
        )
    }
}

private fun SyncMode.setupLabel(): String = when (this) {
    SyncMode.ALWAYS -> "Immer"
    SyncMode.WIFI_ONLY -> "Nur WLAN"
    SyncMode.MANUAL -> "Manuell"
}
