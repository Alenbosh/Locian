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
data class Conversation(
    val id: Long = 0L,
    val title: String,
    val modelId: String = "",
    val systemPrompt: String? = null,
    val contextSummary: String? = null,
    val topicTags: List<String> = emptyList(),
    val preferredResponseLength: ResponseLength? = null,
    val messageCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
enum class MemoryType {
    FACT,
    PREFERENCE,
    TOPIC,
    SUMMARY,
    SNIPPET
}

@Serializable
data class ContextMemory(
    val id: Long = 0L,
    val conversationId: Long? = null,
    val memoryType: MemoryType = MemoryType.FACT,
    val content: String,
    val keywords: List<String> = emptyList(),
    val importance: Float = 0.7f,
    val accessCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val lastAccessedAt: Long = System.currentTimeMillis()
)

data class ContextSnippet(
    val messageId: String,
    val conversationId: Long,
    val role: ChatRole,
    val content: String,
    val score: Float,
    val timestamp: Long
)

data class RetrievedContext(
    val conversationSummary: String? = null,
    val relevantMemories: List<ContextMemory> = emptyList(),
    val relevantSnippets: List<ContextSnippet> = emptyList(),
    val formattedPromptBlock: String = ""
) {
    val hasContext: Boolean
        get() = formattedPromptBlock.isNotBlank()
}
