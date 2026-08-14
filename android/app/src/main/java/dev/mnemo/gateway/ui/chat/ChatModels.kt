package dev.mnemo.gateway.ui.chat

import dev.mnemo.gateway.data.MemoryAnswer

data class ChatUiState(
    val question: String = "",
    val answer: MemoryAnswer? = null,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val failedQuestion: String? = null,
)
