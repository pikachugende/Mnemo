package dev.mnemo.gateway.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import dev.mnemo.gateway.ui.MnemoTokens
import dev.mnemo.gateway.ui.recording.PhoneRecordingCard
import dev.mnemo.gateway.ui.recording.PhoneRecordingUiState

@Composable
fun ChatScreen(
    state: ChatUiState,
    recordingState: PhoneRecordingUiState,
    onQuestionChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onRetry: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onDiscardRecording: () -> Unit,
    onRetryRecording: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(state.errorMessage) {
        if (state.errorMessage != null) focusRequester.requestFocus()
    }
    LazyColumn(
        modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Gedächtnis fragen",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    "Antworten nennen die Ereignisse, auf denen sie beruhen.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        item {
            OutlinedTextField(
                value = state.question,
                onValueChange = onQuestionChange,
                label = { Text("Was habe ich besprochen?") },
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                minLines = 3,
                enabled = !state.isLoading,
                isError = state.errorMessage != null,
                supportingText = state.errorMessage?.let { message ->
                    { Text(message) }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (state.question.isNotBlank() && !state.isLoading) {
                            focusManager.clearFocus()
                            onSubmit()
                        }
                    },
                ),
            )
        }
        item {
            Button(
                onClick = {
                    focusManager.clearFocus()
                    onSubmit()
                },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                enabled = state.question.isNotBlank() && !state.isLoading,
            ) {
                if (state.isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 10.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Text("Antwort wird gesucht")
                } else {
                    Text("Frage senden")
                }
            }
        }
        state.errorMessage?.let {
            item {
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                        .semantics { liveRegion = LiveRegionMode.Assertive },
                    enabled = !state.isLoading,
                ) { Text("Erneut versuchen") }
            }
        }
        state.answer?.let { memoryAnswer ->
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
                                "Hinweis · Die Antwort enthält eine ausdrücklich markierte Schlussfolgerung.",
                                color = MnemoTokens.Warning,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
        item {
            PhoneRecordingCard(
                state = recordingState,
                onStart = onStartRecording,
                onStop = onStopRecording,
                onDiscard = onDiscardRecording,
                onRetry = onRetryRecording,
            )
        }
    }
}
