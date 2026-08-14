package dev.mnemo.gateway.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.mnemo.gateway.ui.chat.ChatScreen
import dev.mnemo.gateway.ui.chat.ChatUiState
import dev.mnemo.gateway.ui.recording.PhoneRecordingUiState
import dev.mnemo.gateway.ui.recording.PhoneRecordingRecovery
import dev.mnemo.gateway.ui.setup.SetupScreen
import dev.mnemo.gateway.ui.setup.SetupStep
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

    @Test
    fun permanentMicrophoneDenialNamesTheSettingsAction() {
        compose.setContent {
            MnemoTheme {
                ChatScreen(
                    state = ChatUiState(),
                    recordingState = PhoneRecordingUiState.Error(
                        "Der Mikrofonzugriff ist deaktiviert.",
                        PhoneRecordingRecovery.OPEN_SETTINGS,
                    ),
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

        compose.onNodeWithText("App-Einstellungen öffnen").assertIsDisplayed()
    }

    @Test
    fun audioSourcesExposeOneRadioTargetPerChoice() {
        compose.setContent {
            MnemoTheme {
                SetupScreen(
                    state = SetupUiState(step = SetupStep.SOURCE),
                    onDraftChange = {},
                    onVerifyBackend = {},
                    onPairWearable = {},
                    onBack = {},
                    onNext = {},
                    onFinish = {},
                )
            }
        }

        val radioRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        compose.onAllNodes(radioRole).assertCountEquals(2)
    }
}
