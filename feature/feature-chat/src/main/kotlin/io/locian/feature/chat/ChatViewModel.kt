// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 Aman Kumar. All rights reserved.
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//     http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

package io.locian.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.locian.core.common.AppResult
import io.locian.core.model.ChatMessage
import io.locian.core.model.ChatRole
import io.locian.core.model.InferenceConfig
import io.locian.core.model.ResponseLength
import io.locian.core.model.RetrievedContext
import io.locian.data.datastore.AppPreferences
import io.locian.domain.inference.repository.InferenceRequest
import io.locian.domain.inference.usecases.LoadModelUseCase
import io.locian.domain.inference.usecases.ManageConversationUseCase
import io.locian.domain.inference.usecases.StreamChatResponseUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class ChatUiState(
    val conversationId: Long? = null,
    val conversationTitle: String = "New Chat",
    val messages: List<ChatMessage> = emptyList(),
    val isLoadingConversation: Boolean = false,
    val isGenerating: Boolean = false,
    val streamingText: String = "",
    val activeModelName: String? = null,
    val isModelLoaded: Boolean = false,
    val isWarmingUpModel: Boolean = false,
    val showThinking: Boolean = true,
    val responseLength: ResponseLength = ResponseLength.BALANCED,
    val memoryCount: Int = 0,
    val usedRetrievedContext: Boolean = false,
    val latestSpeed: Float? = null,
    val latestTtft: Long? = null,
    val latestTokens: Int? = null,
    val errorMessage: String? = null
)

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val streamChatResponseUseCase: StreamChatResponseUseCase,
    private val loadModelUseCase: LoadModelUseCase,
    private val manageConversationUseCase: ManageConversationUseCase,
    private val appPreferences: AppPreferences
) : ViewModel() {

    companion object {
        private const val HISTORY_SYNC_LIMIT = 10
        private const val STREAM_UI_UPDATE_INTERVAL_MS = 32L
        private const val AUTO_WARMUP_MAX_BYTES = 2_300_000_000L

        private val FAST_GREETING_PHRASES = setOf(
            "hi", "hii", "hiii", "hello", "hey", "heyy", "yo", "sup",
            "good morning", "good afternoon", "good evening", "how are you",
            "how r u", "whats up", "what's up", "thanks", "thank you", "thx",
            "ok", "okay", "cool", "nice", "great", "awesome", "yes", "no", "bye"
        )
    }

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var streamJob: Job? = null
    private var messagesJob: Job? = null
    private var memoriesJob: Job? = null
    private var warmupJob: Job? = null
    private var latestConfig: InferenceConfig = InferenceConfig()

    init {
        appPreferences.activeModelName.onEach { modelName ->
            _uiState.update { it.copy(activeModelName = modelName) }
        }.launchIn(viewModelScope)

        appPreferences.activeModelPath.onEach { path ->
            _uiState.update { it.copy(isModelLoaded = !path.isNullOrEmpty()) }
            if (!path.isNullOrEmpty() && !loadModelUseCase.isModelLoaded()) {
                triggerModelWarmup(path)
            }
        }.launchIn(viewModelScope)

        appPreferences.showThinking.onEach { show ->
            _uiState.update { it.copy(showThinking = show) }
        }.launchIn(viewModelScope)

        appPreferences.inferenceConfig.onEach { conf ->
            latestConfig = conf
            if (_uiState.value.conversationId == null) {
                _uiState.update { it.copy(responseLength = conf.responseLength) }
            }
        }.launchIn(viewModelScope)
    }

    private fun triggerModelWarmup(modelPath: String) {
        if (warmupJob?.isActive == true) return
        warmupJob = viewModelScope.launch(Dispatchers.IO) {
            val file = File(modelPath)
            if (!file.exists() || file.length() !in 1L..AUTO_WARMUP_MAX_BYTES) {
                return@launch
            }
            if (loadModelUseCase.isModelLoaded()) return@launch
            _uiState.update { it.copy(isWarmingUpModel = true) }
            runCatching {
                val conf = appPreferences.inferenceConfig.first()
                latestConfig = conf
                val warmupPrompt = buildEffectiveSystemPrompt(
                    baseSystemPrompt = conf.systemPrompt,
                    conversationSystemPrompt = null,
                    responseLength = conf.responseLength
                )
                loadModelUseCase(modelPath, conf.copy(systemPrompt = warmupPrompt))
            }
            _uiState.update { it.copy(isWarmingUpModel = false) }
        }
    }

    fun setConversation(id: Long) {
        stopGeneration()
        messagesJob?.cancel()
        memoriesJob?.cancel()

        viewModelScope.launch {
            val conv = manageConversationUseCase.getConversation(id)
            val title = conv?.title ?: "Chat"
            val effectiveLength = conv?.preferredResponseLength ?: latestConfig.responseLength

            _uiState.update {
                it.copy(
                    conversationId = id,
                    conversationTitle = title,
                    isLoadingConversation = true,
                    messages = emptyList(),
                    streamingText = "",
                    isGenerating = false,
                    responseLength = effectiveLength,
                    usedRetrievedContext = false,
                    errorMessage = null
                )
            }

            if (loadModelUseCase.isModelLoaded()) {
                val recentHistory = manageConversationUseCase.getRecentMessages(id, HISTORY_SYNC_LIMIT)
                val effectivePrompt = buildEffectiveSystemPrompt(
                    baseSystemPrompt = latestConfig.systemPrompt,
                    conversationSystemPrompt = conv?.systemPrompt,
                    responseLength = effectiveLength
                )
                withContext(Dispatchers.IO) {
                    streamChatResponseUseCase.syncConversationContext(id, effectivePrompt, recentHistory)
                }
            } else {
                streamChatResponseUseCase.clearSession()
            }

            messagesJob = manageConversationUseCase.getMessages(id).onEach { msgs ->
                _uiState.update {
                    it.copy(
                        messages = msgs,
                        isLoadingConversation = false
                    )
                }
            }.launchIn(viewModelScope)

            memoriesJob = manageConversationUseCase.observeMemories(id).onEach { memories ->
                _uiState.update { it.copy(memoryCount = memories.size) }
            }.launchIn(viewModelScope)
        }
    }

    fun startNewConversation() {
        stopGeneration()
        streamChatResponseUseCase.clearSession()

        messagesJob?.cancel()
        messagesJob = null
        memoriesJob?.cancel()
        memoriesJob = null

        _uiState.update {
            it.copy(
                conversationId = null,
                conversationTitle = "New Chat",
                isLoadingConversation = false,
                messages = emptyList(),
                streamingText = "",
                isGenerating = false,
                responseLength = latestConfig.responseLength,
                memoryCount = 0,
                usedRetrievedContext = false,
                errorMessage = null,
                latestSpeed = null,
                latestTtft = null,
                latestTokens = null
            )
        }
    }

    fun setResponseLength(length: ResponseLength) {
        _uiState.update { it.copy(responseLength = length) }
        viewModelScope.launch {
            appPreferences.setResponseLength(length)
            val activeConvId = _uiState.value.conversationId
            if (activeConvId != null) {
                manageConversationUseCase.updatePreferredResponseLength(activeConvId, length)
            }
        }
    }

    fun sendMessage(prompt: String) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty() || _uiState.value.isGenerating) return

        viewModelScope.launch {
            warmupJob?.join()
            val config = appPreferences.inferenceConfig.first()
            latestConfig = config
            val selectedLength = _uiState.value.responseLength

            if (!loadModelUseCase.isModelLoaded()) {
                val activePath = appPreferences.activeModelPath.first()
                if (!activePath.isNullOrEmpty() && File(activePath).exists()) {
                    val loadRes = loadModelUseCase(activePath, config)
                    if (loadRes !is AppResult.Success) {
                        val errorMsg = (loadRes as? AppResult.Error)?.message ?: "Unknown error"
                        _uiState.update { it.copy(errorMessage = "Failed to load active model: $errorMsg") }
                        return@launch
                    }
                } else {
                    _uiState.update { it.copy(errorMessage = "Please download and load a model from the Models tab first.") }
                    return@launch
                }
            }

            var convId = _uiState.value.conversationId
            var convSystemPrompt: String? = null
            val isNewConversation = convId == null

            if (convId == null) {
                val title = if (trimmed.length > 30) trimmed.take(30) + "..." else trimmed
                convId = manageConversationUseCase.createConversation(
                    title = title,
                    modelId = _uiState.value.activeModelName ?: "model",
                    systemPrompt = config.systemPrompt,
                    preferredResponseLength = selectedLength
                )
                convSystemPrompt = config.systemPrompt
                _uiState.update { it.copy(conversationId = convId, conversationTitle = title) }

                messagesJob?.cancel()
                messagesJob = manageConversationUseCase.getMessages(convId).onEach { msgs ->
                    _uiState.update { it.copy(messages = msgs) }
                }.launchIn(viewModelScope)

                memoriesJob?.cancel()
                memoriesJob = manageConversationUseCase.observeMemories(convId).onEach { memories ->
                    _uiState.update { it.copy(memoryCount = memories.size) }
                }.launchIn(viewModelScope)
            } else {
                convSystemPrompt = manageConversationUseCase.getConversation(convId)?.systemPrompt
            }

            val activeConvId = convId
            val effectiveSystemPrompt = buildEffectiveSystemPrompt(
                baseSystemPrompt = config.systemPrompt,
                conversationSystemPrompt = convSystemPrompt,
                responseLength = selectedLength
            )

            // Ensure native LLM context matches persisted DB history if model reloaded or app restarted
            val recentWindow = if (!isNewConversation && !streamChatResponseUseCase.isSessionSyncedFor(activeConvId)) {
                val history = manageConversationUseCase.getRecentMessages(activeConvId, HISTORY_SYNC_LIMIT)
                withContext(Dispatchers.IO) {
                    streamChatResponseUseCase.syncConversationContext(activeConvId, effectiveSystemPrompt, history)
                }
                history
            } else {
                if (isNewConversation) {
                    streamChatResponseUseCase.markSessionConversation(activeConvId)
                }
                _uiState.value.messages.takeLast(HISTORY_SYNC_LIMIT)
            }

            val userMsg = ChatMessage(
                conversationId = activeConvId,
                role = ChatRole.USER,
                content = trimmed
            )

            _uiState.update {
                it.copy(
                    messages = it.messages + userMsg,
                    isGenerating = true,
                    streamingText = "",
                    errorMessage = null
                )
            }

            // Persist user turn in background while preparing context so inference starts immediately
            val saveUserJob = viewModelScope.launch(Dispatchers.IO) {
                streamChatResponseUseCase.saveMessage(userMsg)
            }

            val isSimplePrompt = isFastDirectPrompt(trimmed)
            val retrievedContext = if (isSimplePrompt) {
                RetrievedContext()
            } else {
                val recentIds = recentWindow.map { it.id }.toSet() + userMsg.id
                streamChatResponseUseCase.retrieveContext(
                    conversationId = activeConvId,
                    query = trimmed,
                    recentMessageIds = recentIds,
                    maxBudgetChars = selectedLength.contextBudgetChars
                )
            }

            _uiState.update { it.copy(usedRetrievedContext = retrievedContext.hasContext) }

            val enableThinking = _uiState.value.showThinking &&
                selectedLength.enableThinking &&
                !isSimplePrompt
            val maxThinkingTokens = if (enableThinking) selectedLength.maxThinkingTokens else 0
            val maxNewTokens = if (isSimplePrompt && selectedLength == ResponseLength.BALANCED) {
                128
            } else {
                selectedLength.maxResponseTokens
            }

            val request = InferenceRequest(
                prompt = trimmed,
                contextBlock = retrievedContext.formattedPromptBlock,
                systemPromptOverride = effectiveSystemPrompt,
                maxNewTokens = maxNewTokens,
                maxThinkingTokens = maxThinkingTokens,
                enableThinking = enableThinking
            )

            val accumulated = StringBuilder()
            var tokenCount = 0
            var lastUiEmitMs = 0L

            streamJob = streamChatResponseUseCase(request)
                .onEach { token ->
                    accumulated.append(token)
                    tokenCount++
                    val now = System.currentTimeMillis()
                    if (tokenCount == 1 || now - lastUiEmitMs >= STREAM_UI_UPDATE_INTERVAL_MS) {
                        lastUiEmitMs = now
                        _uiState.update { it.copy(streamingText = accumulated.toString()) }
                    }
                }
                .catch { error ->
                    _uiState.update {
                        it.copy(
                            isGenerating = false,
                            errorMessage = error.localizedMessage ?: "Inference error"
                        )
                    }
                }
                .launchIn(viewModelScope)

            streamJob?.invokeOnCompletion {
                val fullResponse = accumulated.toString()
                val (speed, ttft, _) = streamChatResponseUseCase.getTelemetry()

                _uiState.update {
                    it.copy(
                        isGenerating = false,
                        streamingText = "",
                        latestSpeed = if (speed > 0f) speed else null,
                        latestTtft = if (ttft > 0) ttft else null,
                        latestTokens = if (tokenCount > 0) tokenCount else null
                    )
                }

                if (fullResponse.isNotBlank()) {
                    viewModelScope.launch {
                        saveUserJob.join()
                        val assistantMsg = ChatMessage(
                            conversationId = activeConvId,
                            role = ChatRole.ASSISTANT,
                            content = fullResponse,
                            tokensPerSecond = speed,
                            timeToFirstTokenMs = ttft,
                            totalTokens = tokenCount
                        )
                        streamChatResponseUseCase.saveMessage(assistantMsg)
                    }
                }
            }
        }
    }

    fun stopGeneration() {
        streamJob?.cancel()
        streamJob = null
        streamChatResponseUseCase.stopGeneration()
        _uiState.update { it.copy(isGenerating = false) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    private fun isFastDirectPrompt(prompt: String): Boolean {
        val normalized = prompt.trim().lowercase().trimEnd('.', '!', '?')
        return normalized in FAST_GREETING_PHRASES
    }

    private fun buildEffectiveSystemPrompt(
        baseSystemPrompt: String,
        conversationSystemPrompt: String?,
        responseLength: ResponseLength
    ): String {
        val base = conversationSystemPrompt?.takeIf { it.isNotBlank() } ?: baseSystemPrompt
        return buildString {
            append(base.trim())
            append("\n\nStick strictly to verified facts; if unsure or lacking information, state that clearly instead of guessing.")
            append("\n\n[Response Style: ")
            append(responseLength.label)
            append("]\n")
            append(responseLength.instructionHint)
        }
    }
}
