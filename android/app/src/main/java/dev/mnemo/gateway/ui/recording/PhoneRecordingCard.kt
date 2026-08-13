package dev.mnemo.gateway.ui.recording

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.mnemo.gateway.ui.MnemoTokens

sealed interface PhoneRecordingUiState {
    data object Idle : PhoneRecordingUiState
    data object Starting : PhoneRecordingUiState
    data class Recording(val elapsedSeconds: Long) : PhoneRecordingUiState
    data object Stopping : PhoneRecordingUiState
    data class Error(val message: String) : PhoneRecordingUiState
    data class Unavailable(val message: String) : PhoneRecordingUiState
}

@Composable
fun PhoneRecordingCard(
    state: PhoneRecordingUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Mit dem Telefon aufnehmen", style = MaterialTheme.typography.titleMedium)
            Text(
                "Teste Mnemo ohne ESP32. Die Aufnahme ist sichtbar und kann jederzeit gestoppt werden.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            when (state) {
                PhoneRecordingUiState.Idle -> Button(
                    onClick = onStart,
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                ) {
                    Icon(Icons.Outlined.Mic, contentDescription = null)
                    Text(" Mit Telefon aufnehmen")
                }
                PhoneRecordingUiState.Starting -> RecordingProgress("Mikrofon wird gestartet")
                is PhoneRecordingUiState.Recording -> {
                    Text(
                        "Aufnahme läuft: ${formatElapsed(state.elapsedSeconds)}",
                        color = MnemoTokens.Error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    Button(
                        onClick = onStop,
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                    ) {
                        Icon(Icons.Outlined.StopCircle, contentDescription = null)
                        Text(" Aufnahme stoppen")
                    }
                }
                PhoneRecordingUiState.Stopping -> RecordingProgress("Aufnahme wird gespeichert")
                is PhoneRecordingUiState.Error -> {
                    Text(
                        state.message,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                    OutlinedButton(
                        onClick = onRetry,
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                    ) { Text("Erneut versuchen") }
                }
                is PhoneRecordingUiState.Unavailable -> {
                    Text(
                        state.message,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = onStart,
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                    ) { Text("Mit Telefon aufnehmen") }
                }
            }
        }
    }
}

@Composable
private fun RecordingProgress(label: String) {
    Row(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator()
        Text(label)
    }
}

private fun formatElapsed(totalSeconds: Long): String {
    val safeSeconds = totalSeconds.coerceAtLeast(0)
    return "%02d:%02d".format(safeSeconds / 60, safeSeconds % 60)
}
