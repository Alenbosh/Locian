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

package io.locian.data.repository.context

import io.locian.core.common.MessageContentParser
import io.locian.core.model.ChatMessage
import io.locian.core.model.ChatRole
import io.locian.core.model.ContextMemory
import io.locian.core.model.MemoryType

data class ExtractedMemoryCandidate(
    val memoryType: MemoryType,
    val content: String,
    val keywords: List<String>,
    val importance: Float
)

object ContextAnalyzer {

    private val STOP_WORDS = setOf(
        "a", "an", "and", "are", "as", "at", "be", "been", "being", "but", "by",
        "can", "could", "did", "do", "does", "doing", "done", "for", "from", "get",
        "got", "had", "has", "have", "having", "he", "her", "here", "hers", "him",
        "his", "how", "i", "if", "in", "into", "is", "it", "its", "just", "let",
        "like", "may", "me", "might", "more", "most", "much", "must", "my", "near",
        "need", "no", "not", "now", "of", "on", "only", "or", "other", "our", "out",
        "over", "please", "really", "should", "so", "some", "such", "than", "that",
        "the", "their", "them", "then", "there", "these", "they", "this", "those",
        "through", "to", "too", "under", "up", "use", "very", "want", "was", "we",
        "were", "what", "when", "where", "which", "while", "who", "why", "will",
        "with", "would", "you", "your", "about", "also", "because", "before", "after",
        "make", "give", "tell", "explain", "write", "show", "help"
    )

    private val GREETING_WORDS = setOf(
        "hi", "hello", "hey", "yo", "sup", "thanks", "thank", "thx", "ok", "okay",
        "cool", "nice", "great", "awesome", "yes", "no", "yep", "nope", "sure", "bye"
    )

    private val PREFERENCE_PATTERNS = listOf(
        Regex("""\b(?:i\s+prefer|prefer\s+to|always\s+use|never\s+use|keep\s+responses|respond\s+in|please\s+always)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:remember\s+that|don'?t\s+forget)\b""", RegexOption.IGNORE_CASE)
    )

    private val FACT_PATTERNS = listOf(
        Regex("""\b(?:my\s+name\s+is|call\s+me)\s+([A-Za-z][A-Za-z0-9 _-]{1,32})""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:i\s+am|i'?m)\s+(?:a|an|working\s+on|building|developing|using|studying|learning)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:i\s+use|i\s+work\s+(?:at|on|with)|my\s+(?:project|app|stack|device|phone|language)\s+is)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:we\s+are\s+building|our\s+(?:app|project|system|database)\s+(?:is|uses))\b""", RegexOption.IGNORE_CASE)
    )

    /**
     * Tokenizes input text into normalized lowercase terms, splitting camelCase and snake_case
     * identifiers and filtering common stopwords.
     */
    fun tokenize(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val result = ArrayList<String>(24)
        val rawTokens = text.split(Regex("""[^A-Za-z0-9_]+"""))
        for (raw in rawTokens) {
            if (raw.isBlank()) continue
            val lowerFull = raw.lowercase().replace("_", "")
            if (lowerFull.length >= 2 && lowerFull !in STOP_WORDS) {
                result.add(lowerFull)
            }
            // Split camelCase / snake_case parts so "LocianDatabase" also indexes "locian" and "database"
            val parts = raw
                .replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
                .split('_', ' ')
            if (parts.size > 1) {
                for (part in parts) {
                    val norm = part.lowercase()
                    if (norm.length >= 2 && norm != lowerFull && norm !in STOP_WORDS) {
                        result.add(norm)
                    }
                }
            }
        }
        return result
    }

    fun bigrams(tokens: List<String>): Set<String> {
        if (tokens.size < 2) return emptySet()
        val set = HashSet<String>(tokens.size)
        for (i in 0 until tokens.size - 1) {
            if (tokens[i] != tokens[i + 1]) {
                set.add("${tokens[i]}_${tokens[i + 1]}")
            }
        }
        return set
    }

    fun isTrivialQuery(query: String): Boolean {
        val trimmed = query.trim().lowercase().trimEnd('.', '!', '?')
        if (trimmed.isEmpty()) return true
        val rawWords = trimmed.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (rawWords.size <= 2 && rawWords.all { it in GREETING_WORDS || it in STOP_WORDS }) {
            return true
        }
        return tokenize(query).isEmpty()
    }

    fun jaccardSimilarity(a: Collection<String>, b: Collection<String>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val setA = a.toSet()
        val setB = b.toSet()
        val intersection = setA.count { it in setB }
        val union = setA.size + setB.size - intersection
        return if (union == 0) 0f else intersection.toFloat() / union.toFloat()
    }

    /**
     * Extracts up to [maxTags] representative topic keywords for a conversation.
     */
    fun extractTopicTags(messages: List<ChatMessage>, maxTags: Int = 6): List<String> {
        if (messages.isEmpty()) return emptyList()
        val weights = HashMap<String, Float>()
        for (msg in messages) {
            val clean = if (msg.role == ChatRole.ASSISTANT) {
                MessageContentParser.stripThinkingBlocks(msg.content)
            } else {
                msg.content
            }
            val roleBoost = if (msg.role == ChatRole.USER) 1.5f else 0.8f
            val seenInMsg = HashSet<String>()
            for (token in tokenize(clean)) {
                if (token.length < 3 || token.all { it.isDigit() }) continue
                if (seenInMsg.add(token)) {
                    val lengthBonus = if (token.length >= 6) 1.25f else 1.0f
                    weights[token] = (weights[token] ?: 0f) + roleBoost * lengthBonus
                }
            }
        }
        return weights.entries
            .sortedByDescending { it.value }
            .take(maxTags)
            .map { it.key }
    }

    /**
     * Extracts durable context memories (preferences, user facts, key topics) from a message
     * without making an expensive secondary LLM call.
     */
    fun extractMemories(message: ChatMessage): List<ExtractedMemoryCandidate> {
        val clean = if (message.role == ChatRole.ASSISTANT) {
            MessageContentParser.stripThinkingBlocks(message.content)
        } else {
            message.content.trim()
        }
        if (clean.length < 12) return emptyList()

        val candidates = ArrayList<ExtractedMemoryCandidate>(3)
        val sentences = clean
            .split(Regex("""(?<=[.!?\n])\s+|\n+"""))
            .map { it.trim() }
            .filter { it.length in 12..220 }

        for (sentence in sentences) {
            val isQuestion = sentence.endsWith("?")
            val hasPreferenceCue = PREFERENCE_PATTERNS.any { it.containsMatchIn(sentence) }
            val hasFactCue = FACT_PATTERNS.any { it.containsMatchIn(sentence) }

            when {
                hasPreferenceCue && !isQuestion -> {
                    val tokens = tokenize(sentence).distinct()
                    if (tokens.size >= 2) {
                        candidates.add(
                            ExtractedMemoryCandidate(
                                memoryType = MemoryType.PREFERENCE,
                                content = normalizeMemoryText(sentence),
                                keywords = tokens.take(12),
                                importance = 0.95f
                            )
                        )
                    }
                }
                hasFactCue && !isQuestion -> {
                    val tokens = tokenize(sentence).distinct()
                    if (tokens.size >= 2) {
                        candidates.add(
                            ExtractedMemoryCandidate(
                                memoryType = MemoryType.FACT,
                                content = normalizeMemoryText(sentence),
                                keywords = tokens.take(12),
                                importance = 0.90f
                            )
                        )
                    }
                }
            }
            if (candidates.size >= 2) break
        }

        // Capture a salient topic summary only for declarative multi-term statements (never questions)
        if (candidates.isEmpty() && message.role == ChatRole.USER && clean.length >= 36 && !clean.endsWith("?")) {
            val firstSentence = sentences.firstOrNull { !it.endsWith("?") && it.length >= 24 }
            if (firstSentence != null) {
                val tokens = tokenize(firstSentence).distinct()
                if (tokens.size >= 4 && tokens.count { it.length >= 4 } >= 3) {
                    candidates.add(
                        ExtractedMemoryCandidate(
                            memoryType = MemoryType.TOPIC,
                            content = normalizeMemoryText(firstSentence),
                            keywords = tokens.take(12),
                            importance = 0.50f
                        )
                    )
                }
            }
        }

        return candidates.take(2)
    }

    /**
     * Merges a new memory candidate into existing memories, avoiding duplicates and boosting
     * importance when a topic or fact recurs.
     */
    fun mergeMemories(
        existing: List<ContextMemory>,
        candidates: List<ExtractedMemoryCandidate>,
        conversationId: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<List<ContextMemory>, List<ContextMemory>> {
        val toInsert = ArrayList<ContextMemory>()
        val toUpdate = ArrayList<ContextMemory>()

        for (cand in candidates) {
            val match = existing.firstOrNull { mem ->
                jaccardSimilarity(mem.keywords, cand.keywords) >= 0.60f ||
                    mem.content.equals(cand.content, ignoreCase = true)
            }
            if (match != null) {
                val mergedKeywords = (match.keywords + cand.keywords).distinct().take(16)
                val updatedContent = if (cand.content.length > match.content.length && cand.importance >= match.importance) {
                    cand.content
                } else {
                    match.content
                }
                toUpdate.add(
                    match.copy(
                        content = updatedContent,
                        keywords = mergedKeywords,
                        importance = maxOf(match.importance, cand.importance),
                        accessCount = match.accessCount + 1,
                        lastAccessedAt = nowMs
                    )
                )
            } else {
                toInsert.add(
                    ContextMemory(
                        conversationId = conversationId,
                        memoryType = cand.memoryType,
                        content = cand.content,
                        keywords = cand.keywords,
                        importance = cand.importance,
                        accessCount = 0,
                        createdAt = nowMs,
                        lastAccessedAt = nowMs
                    )
                )
            }
        }
        return toUpdate to toInsert
    }

    /**
     * Builds a compact rolling summary of older conversation turns pushed out of the active
     * sliding window, preserving key goals, entities, and answers in minimal characters.
     */
    fun buildRollingSummary(
        olderMessages: List<ChatMessage>,
        topicTags: List<String>,
        maxChars: Int = 550
    ): String? {
        if (olderMessages.isEmpty()) return null

        val sb = StringBuilder()
        if (topicTags.isNotEmpty()) {
            sb.append("Topics: ").append(topicTags.take(5).joinToString(", ")).append(". ")
        }

        val lines = ArrayList<String>()
        for (msg in olderMessages) {
            val clean = if (msg.role == ChatRole.ASSISTANT) {
                MessageContentParser.stripThinkingBlocks(msg.content)
            } else {
                msg.content
            }.replace(Regex("""\s+"""), " ").trim()

            if (clean.isBlank()) continue
            val firstClause = extractLeadSummary(clean, if (msg.role == ChatRole.USER) 95 else 110)
            val prefix = if (msg.role == ChatRole.USER) "User" else "Assistant"
            lines.add("$prefix: $firstClause")
        }

        if (lines.isEmpty()) return sb.toString().trim().ifEmpty { null }

        // Prioritize earliest anchor turns and most recent evicted turns so arc stays intact
        val selected = if (lines.size <= 4) {
            lines
        } else {
            listOf(lines.first()) + lines.takeLast(3)
        }

        for (line in selected) {
            if (sb.length + line.length + 3 > maxChars) break
            if (sb.isNotEmpty() && !sb.endsWith(" ")) sb.append(" | ")
            sb.append(line)
        }

        return sb.toString().trim().take(maxChars).ifEmpty { null }
    }

    private fun extractLeadSummary(text: String, maxLen: Int): String {
        val firstSentenceEnd = text.indexOfAny(charArrayOf('.', '!', '?', '\n'))
        val candidate = if (firstSentenceEnd in 16..maxLen) {
            text.substring(0, firstSentenceEnd + 1)
        } else {
            text
        }
        return if (candidate.length <= maxLen) {
            candidate
        } else {
            candidate.take(maxLen - 3).trimEnd() + "..."
        }
    }

    private fun normalizeMemoryText(text: String): String {
        return text.replace(Regex("""\s+"""), " ").trim().take(180)
    }
}
