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

package io.locian.core.common

/**
 * Represents parsed content of a chat message that may contain
 * internal reasoning/thought blocks (<think>...</think> or <thought>...</thought>).
 */
data class ParsedMessage(
    val thinking: String? = null,
    val response: String = "",
    val isStillThinking: Boolean = false
)

object MessageContentParser {

    private data class TagPair(val open: String, val close: String)

    private val THINK_TAG_PAIRS = listOf(
        TagPair("<think>", "</think>"),
        TagPair("<thought>", "</thought>"),
        TagPair("<|channel>thought", "<channel|>")
    )

    /**
     * Parses message content into reasoning thinking block and clean response text.
     * Handles standard `<think>...</think>`, `<thought>...</thought>`, Gemma `<|channel>thought...<channel|>`,
     * prefilled opening tags (only closing tag emitted), and unclosed streaming reasoning blocks.
     */
    fun parse(content: String, isStreaming: Boolean = false): ParsedMessage {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) {
            return ParsedMessage(thinking = null, response = "", isStillThinking = isStreaming)
        }

        for (pair in THINK_TAG_PAIRS) {
            val openIdx = content.indexOf(pair.open)
            val closeIdx = content.indexOf(pair.close)

            if (openIdx >= 0) {
                val thinkStart = openIdx + pair.open.length
                return if (closeIdx > openIdx) {
                    val thinking = content.substring(thinkStart, closeIdx).trim()
                    val response = content.substring(closeIdx + pair.close.length).trimStart()
                    ParsedMessage(
                        thinking = thinking.ifEmpty { null },
                        response = response,
                        isStillThinking = false
                    )
                } else {
                    val thinking = content.substring(thinkStart).trimStart()
                    ParsedMessage(
                        thinking = thinking,
                        response = if (!isStreaming && thinking.isNotBlank()) thinking else "",
                        isStillThinking = isStreaming
                    )
                }
            }

            if (closeIdx >= 0) {
                val thinking = content.substring(0, closeIdx).trim()
                val response = content.substring(closeIdx + pair.close.length).trimStart()
                return ParsedMessage(
                    thinking = thinking.ifEmpty { null },
                    response = response,
                    isStillThinking = false
                )
            }
        }

        return ParsedMessage(
            thinking = null,
            response = content,
            isStillThinking = false
        )
    }

    /**
     * Extracts clean visible response text with internal reasoning blocks removed.
     * Used when hydrating LLM conversation history or indexing messages for context retrieval.
     */
    fun stripThinkingBlocks(content: String): String {
        if (content.isBlank()) return ""
        val parsed = parse(content, isStreaming = false)
        if (parsed.thinking != null) {
            return parsed.response.trim()
        }
        return parsed.response.ifBlank { content }.trim()
    }
}
