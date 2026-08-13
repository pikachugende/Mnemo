package dev.mnemo.gateway.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.mnemo.gateway.ui.chat.ChatScreen
import dev.mnemo.gateway.ui.chat.ChatUiState
import dev.mnemo.gateway.ui.recording.PhoneRecordingUiState
import dev.mnemo.gateway.ui.setup.SetupScreen
import dev.mnemo.gateway.ui.setup.SetupUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SetupAndChatScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun welcomeExplainsProgressBeforeContinuing() {
        var continued = false
        compose.setContent {
            MnemoTheme {
                SetupScreen(
                    state = SetupUiState(),
                    onDraftChange = {},
                    onVerifyBackend = {},
                    onPairWearable = {},
                    onBack = {},
                    onNext = { continued = true },
                    onFinish = {},
                )
            }
        }

        compose.onNodeWithText("Schritt 1 von 5").assertIsDisplayed()
        compose.onNodeWithText("Dein Gedächtnis, unter deiner Kontrolle").assertIsDisplayed()
        compose.onNodeWithText("Weiter").performClick()
        compose.runOnIdle { assertTrue(continued) }
    }

    @Test
    fun loadingChatDisablesDuplicateSubmissionAndShowsRecordingAction() {
        compose.setContent {
            MnemoTheme {
                ChatScreen(
                    state = ChatUiState(question = "Was war gestern?", isLoading = true),
                    recordingState = PhoneRecordingUiState.Idle,
                    onQuestionChange = {},
                    onSubmit = {},
                    onRetry = {},
                    onStartRecording = {},
                    onStopRecording = {},
                    onDiscardRecording = {},
                    onRetryRecording = {},
                )
            }
        }

        compose.onNodeWithText("Antwort wird gesucht").assertIsNotEnabled()
        compose.onNodeWithText("Mit Telefon aufnehmen").assertIsDisplayed()
    }
}
