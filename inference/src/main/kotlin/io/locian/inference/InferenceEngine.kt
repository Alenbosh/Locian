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

package io.locian.inference

import android.os.Build
import android.util.Log
import io.locian.core.common.MessageContentParser
import io.locian.core.model.ChatMessage
import io.locian.core.model.ChatRole
import io.locian.core.model.InferenceConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

class InferenceEngine(private val nativeLibDir: String? = null) {

    companion object {
        private const val TAG = "InferenceEngine"
        @Volatile
        private var isNativeLibraryLoaded = false
        @Volatile
        private var isBackendsInitialized = false

        init {
            loadNativeLibraries()
        }

        @JvmStatic
        private external fun getCPUFeatures(): String

        private fun loadNativeLibraries() {
            if (isNativeLibraryLoaded) return
            try {
                System.loadLibrary("locian_cpu_features")
                val cpuFeatures = runCatching { getCPUFeatures() }.getOrDefault("")
                Log.i(TAG, "Detected CPU features: $cpuFeatures")
                System.loadLibrary("locian_inference")
                isNativeLibraryLoaded = true
                Log.i(TAG, "Successfully loaded native inference library")
            } catch (e: Throwable) {
                Log.e(TAG, "Fatal: unable to load native inference library", e)
            }
        }
    }

    init {
        ensureBackendsInitialized()
    }

    private fun ensureBackendsInitialized() {
        if (!isNativeLibraryLoaded || isBackendsInitialized) return
        synchronized(InferenceEngine::class.java) {
            if (!isBackendsInitialized) {
                runCatching {
                    initBackends(nativeLibDir)
                    isBackendsInitialized = true
                }.onFailure {
                    Log.w(TAG, "Failed to initialize GGML backends from $nativeLibDir", it)
                }
            }
        }
    }

    private val nativeLock = Any()
    @Volatile
    private var nativeHandle: Long = 0L
    @Volatile
    private var syncedConversationId: Long? = null
    private val isInterrupted = AtomicBoolean(false)
    private val isGenerating = AtomicBoolean(false)

    val isModelLoaded: Boolean
        get() = nativeHandle != 0L

    fun isSessionSyncedFor(conversationId: Long?): Boolean {
        return nativeHandle != 0L && conversationId != null && syncedConversationId == conversationId
    }

    fun loadModel(modelPath: String, config: InferenceConfig = InferenceConfig()): Boolean {
        val file = File(modelPath)
        if (!file.exists()) {
            throw FileNotFoundException("Model file does not exist at $modelPath")
        }

        stopGeneration()
        ensureBackendsInitialized()
        synchronized(nativeLock) {
            syncedConversationId = null
            if (nativeHandle != 0L) {
                close(nativeHandle)
                nativeHandle = 0L
            }

            nativeHandle = loadModel(
                modelPath = modelPath,
                minP = config.minP,
                temperature = config.temperature,
                topP = config.topP,
                repeatPenalty = config.repeatPenalty,
                repeatLastN = 64,
                storeChats = true,
                contextSize = config.contextLength.toLong(),
                chatTemplate = "",
                systemPrompt = config.systemPrompt,
                nThreads = config.nThreads,
                useMmap = config.useMmap,
                useMlock = config.useMlock
            )

            return nativeHandle != 0L
        }
    }

    fun addChatMessage(message: String, role: String) {
        synchronized(nativeLock) {
            if (nativeHandle != 0L) {
                addChatMessage(nativeHandle, message, role)
            }
        }
    }

    fun clearMessages() {
        stopGeneration()
        ensureBackendsInitialized()
        synchronized(nativeLock) {
            syncedConversationId = null
            if (nativeHandle != 0L) {
                clearMessages(nativeHandle)
            }
        }
    }

    /**
     * Hydrates native LLM session state from persisted conversation history.
     * Strips <think> blocks from assistant turns so KV context stays compact and fast.
     */
    fun syncConversationContext(
        conversationId: Long?,
        systemPrompt: String?,
        history: List<ChatMessage>
    ) {
        stopGeneration()
        ensureBackendsInitialized()
        synchronized(nativeLock) {
            val handle = nativeHandle
            if (handle == 0L) return
            clearMessages(handle)
            if (systemPrompt != null) {
                setSystemPrompt(handle, systemPrompt)
            }
            for (msg in history) {
                val roleStr = when (msg.role) {
                    ChatRole.USER -> "user"
                    ChatRole.ASSISTANT -> "assistant"
                    ChatRole.SYSTEM -> "system"
                }
                val content = if (msg.role == ChatRole.ASSISTANT) {
                    MessageContentParser.stripThinkingBlocks(msg.content)
                } else {
                    msg.content
                }
                if (content.isNotBlank()) {
                    addChatMessage(handle, content, roleStr)
                }
            }
            syncedConversationId = conversationId
        }
    }

    fun markSessionConversation(conversationId: Long?) {
        syncedConversationId = conversationId
    }

    fun generate(
        prompt: String,
        contextBlock: String = "",
        systemPromptOverride: String? = null,
        maxNewTokens: Int = -1,
        maxThinkingTokens: Int = 256,
        enableThinking: Boolean = true
    ): Flow<String> = callbackFlow {
        val handle = nativeHandle
        check(handle != 0L) { "Model is not loaded" }
        check(!isGenerating.getAndSet(true)) { "Generation is already in progress" }
        isInterrupted.set(false)

        try {
            synchronized(nativeLock) {
                val activeHandle = nativeHandle
                check(activeHandle != 0L) { "Model is not loaded" }
                startCompletionWithOptions(
                    modelPtr = activeHandle,
                    prompt = prompt,
                    contextBlock = contextBlock.ifBlank { null },
                    systemPromptOverride = systemPromptOverride,
                    maxNewTokens = maxNewTokens,
                    maxThinkingTokens = maxThinkingTokens,
                    enableThinking = enableThinking
                )
            }

            while (true) {
                val activeHandle = nativeHandle
                if (activeHandle == 0L) break
                val piece = synchronized(nativeLock) {
                    if (nativeHandle == 0L) "[EOG]" else completionLoop(nativeHandle)
                }
                if (piece == null || piece == "[EOG]") {
                    break
                }
                if (piece.isNotEmpty()) {
                    trySend(piece)
                }
                if (isInterrupted.get()) {
                    // Run one last completionLoop so native _finishCompletion() flushes partial reply into _messages
                    synchronized(nativeLock) {
                        if (nativeHandle != 0L) {
                            completionLoop(nativeHandle)
                        }
                    }
                    break
                }
            }
        } catch (e: Throwable) {
            close(e)
        } finally {
            isGenerating.set(false)
            channel.close()
        }

        awaitClose {
            stopGeneration()
        }
    }.flowOn(Dispatchers.IO)

    /** Runs a bounded generation on the dedicated benchmark engine that owns this native handle. */
    suspend fun runBenchmark(prompt: String, maxSteps: Int) {
        coroutineContext.ensureActive()
        startCompletion(nativeHandle, prompt)
        repeat(maxSteps) {
            coroutineContext.ensureActive()
            val piece = completionLoop(nativeHandle)
            if (piece == null || piece == "[EOG]") return
        }
    }

    fun stopGeneration() {
        isInterrupted.set(true)
        val handle = nativeHandle
        if (handle != 0L) {
            stopCompletion(handle)
        }
    }

    fun getResponseGenerationSpeed(): Float {
        val handle = nativeHandle
        return if (handle != 0L) getResponseGenerationSpeed(handle) else 0f
    }

    fun getTimeToFirstToken(): Float {
        val handle = nativeHandle
        return if (handle != 0L) getTimeToFirstToken(handle) else 0f
    }

    fun getContextSizeUsed(): Int {
        val handle = nativeHandle
        return if (handle != 0L) getContextSizeUsed(handle) else 0
    }

    fun close() {
        stopGeneration()
        ensureBackendsInitialized()
        synchronized(nativeLock) {
            syncedConversationId = null
            if (nativeHandle != 0L) {
                close(nativeHandle)
                nativeHandle = 0L
            }
        }
    }

    // Native methods
    private external fun initBackends(nativeLibDir: String?)

    private external fun loadModel(
        modelPath: String,
        minP: Float,
        temperature: Float,
        topP: Float,
        repeatPenalty: Float,
        repeatLastN: Int,
        storeChats: Boolean,
        contextSize: Long,
        chatTemplate: String,
        systemPrompt: String,
        nThreads: Int,
        useMmap: Boolean,
        useMlock: Boolean
    ): Long

    private external fun addChatMessage(modelPtr: Long, message: String, role: String)
    private external fun clearMessages(modelPtr: Long)
    private external fun setSystemPrompt(modelPtr: Long, systemPrompt: String?)
    private external fun startCompletion(modelPtr: Long, prompt: String): Boolean
    private external fun startCompletionWithOptions(
        modelPtr: Long,
        prompt: String,
        contextBlock: String?,
        systemPromptOverride: String?,
        maxNewTokens: Int,
        maxThinkingTokens: Int,
        enableThinking: Boolean
    ): Boolean
    private external fun completionLoop(modelPtr: Long): String?
    private external fun stopCompletion(modelPtr: Long)
    private external fun getResponseGenerationSpeed(modelPtr: Long): Float
    private external fun getTimeToFirstToken(modelPtr: Long): Float
    private external fun getContextSizeUsed(modelPtr: Long): Int
    private external fun close(modelPtr: Long)
}
