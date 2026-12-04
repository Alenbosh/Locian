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

package io.locian.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class ResponseLength(
    val label: String,
    val maxResponseTokens: Int,
    val maxThinkingTokens: Int,
    val enableThinking: Boolean,
    val contextBudgetChars: Int,
    val instructionHint: String
) {
    SHORT(
        label = "Short",
        maxResponseTokens = 160,
        maxThinkingTokens = 0,
        enableThinking = false,
        contextBudgetChars = 320,
        instructionHint = "Respond concisely and directly in 2-4 crisp sentences or short bullet points. Omit filler."
    ),
    BALANCED(
        label = "Balanced",
        maxResponseTokens = 512,
        maxThinkingTokens = 128,
        enableThinking = true,
        contextBudgetChars = 700,
        instructionHint = "Provide a clear, well-structured, balanced answer with key details."
    ),
    LONG(
        label = "Long",
        maxResponseTokens = 1536,
        maxThinkingTokens = 384,
        enableThinking = true,
        contextBudgetChars = 1400,
        instructionHint = "Provide a thorough, comprehensive, and well-structured response with clear explanations and examples."
    )
}

@Serializable
data class InferenceConfig(
    val temperature: Float = 0.7f,
    val minP: Float = 0.05f,
    val topP: Float = 0.9f,
    val repeatPenalty: Float = 1.10f,
    val contextLength: Int = 2048,
    val nThreads: Int = 4,
    val useMmap: Boolean = true,
    val useMlock: Boolean = false,
    val nGpuLayers: Int = 0,
    val responseLength: ResponseLength = ResponseLength.BALANCED,
    val systemPrompt: String = "You are Locian, a helpful and precise offline AI assistant running locally on the user's Android device. Provide direct, concise, and accurate answers. Keep internal reasoning concise."
)
