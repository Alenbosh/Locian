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
import io.locian.core.model.ContextSnippet
import io.locian.core.model.MemoryType
import io.locian.core.model.RetrievedContext
import kotlin.math.exp

object ContextRetriever {

    private val FTS_RESERVED = setOf("and", "or", "not", "near")

    /**
     * Converts free-form user text into a safe SQLite FTS4 MATCH expression.
     * Strips special punctuation/operators to avoid SQLite syntax exceptions.
     */
    fun buildFtsQuery(rawQuery: String, maxTerms: Int = 6): String {
        val terms = ContextAnalyzer.tokenize(rawQuery)
            .map { it.replace(Regex("""[^a-z0-9]"""), "") }
            .filter { it.length >= 2 && it !in FTS_RESERVED }
            .distinct()
            .take(maxTerms)

        if (terms.isEmpty()) return ""
        return terms.joinToString(" OR ") { term ->
            if (term.length >= 4) "$term*" else term
        }
    }

    /**
     * Ranks candidate memories and FTS message hits, filters out messages already inside
     * the recent conversation window, and formats a concise context block within [maxBudgetChars].
     */
    fun assembleContext(
        conversationId: Long,
        query: String,
        conversationSummary: String?,
        memories: List<ContextMemory>,
        ftsCandidates: List<ChatMessage>,
        recentMessages: List<ChatMessage>,
        recentMessageIds: Set<String>,
        maxBudgetChars: Int,
        nowMs: Long = System.currentTimeMillis()
    ): RetrievedContext {
        if (maxBudgetChars <= 0) return RetrievedContext()

        val queryTokens = ContextAnalyzer.tokenize(query).distinct()
        val queryBigrams = ContextAnalyzer.bigrams(ContextAnalyzer.tokenize(query))
        val isTrivial = ContextAnalyzer.isTrivialQuery(query)

        val recentTokenSets = recentMessages.map { msg ->
            val clean = if (msg.role == ChatRole.ASSISTANT) {
                MessageContentParser.stripThinkingBlocks(msg.content)
            } else {
                msg.content
            }
            ContextAnalyzer.tokenize(clean)
        }

        val rankedMemories = memories
            .mapNotNull { mem ->
                val score = scoreMemory(
                    memory = mem,
                    queryTokens = queryTokens,
                    queryBigrams = queryBigrams,
                    currentConversationId = conversationId,
                    isTrivial = isTrivial,
                    nowMs = nowMs
                )
                val threshold = if (mem.conversationId == conversationId) 0.35f else 0.52f
                if (score >= threshold) mem to score else null
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .filterNot { mem ->
                // Skip if the exact fact is already clearly covered in the latest 2 turns
                recentTokenSets.takeLast(3).any { recent ->
                    ContextAnalyzer.jaccardSimilarity(mem.keywords, recent) >= 0.72f
                }
            }

        val rankedSnippets = if (isTrivial || queryTokens.isEmpty()) {
            emptyList()
        } else {
            ftsCandidates
                .asSequence()
                .filter { it.id !in recentMessageIds }
                .mapNotNull { msg ->
                    val clean = if (msg.role == ChatRole.ASSISTANT) {
                        MessageContentParser.stripThinkingBlocks(msg.content)
                    } else {
                        msg.content
                    }.replace(Regex("""\s+"""), " ").trim()
                    if (clean.length < 10) return@mapNotNull null

                    val isSameConv = msg.conversationId == conversationId
                    val score = scoreMessage(
                        cleanText = clean,
                        queryTokens = queryTokens,
                        queryBigrams = queryBigrams,
                        isSameConversation = isSameConv,
                        timestamp = msg.timestamp,
                        nowMs = nowMs
                    )
                    val threshold = if (isSameConv) 0.34f else 0.52f
                    if (score >= threshold) {
                        ContextSnippet(
                            messageId = msg.id,
                            conversationId = msg.conversationId,
                            role = msg.role,
                            content = clean.take(180),
                            score = score,
                            timestamp = msg.timestamp
                        )
                    } else {
                        null
                    }
                }
                .sortedByDescending { it.score }
                .filterNot { snippet ->
                    val snippetTokens = ContextAnalyzer.tokenize(snippet.content)
                    recentTokenSets.any { recent ->
                        ContextAnalyzer.jaccardSimilarity(snippetTokens, recent) >= 0.75f
                    }
                }
                .take(4)
                .toList()
        }

        val sb = StringBuilder()
        val chosenMemories = ArrayList<ContextMemory>()
        val chosenSnippets = ArrayList<ContextSnippet>()
        var usedSummary: String? = null

        fun appendLine(line: String): Boolean {
            val headerLen = if (sb.isEmpty()) "[Context from Local Memory]\n".length else 0
            if (sb.length + headerLen + line.length + 1 > maxBudgetChars) return false
            if (sb.isEmpty()) {
                sb.append("[Context from Local Memory - use only if directly relevant; ignore unrelated notes]\n")
            }
            sb.append(line).append('\n')
            return true
        }

        // 1. High-priority persistent user preferences and facts
        for (mem in rankedMemories.filter {
            it.memoryType == MemoryType.PREFERENCE || it.memoryType == MemoryType.FACT
        }.take(3)) {
            if (appendLine("- ${mem.content}")) {
                chosenMemories.add(mem)
            }
        }

        // 2. Earlier conversation summary (covers turns evicted from sliding window)
        if (!conversationSummary.isNullOrBlank()) {
            val summaryText = conversationSummary.take((maxBudgetChars * 0.45f).toInt().coerceAtLeast(140))
            if (appendLine("- Earlier in this chat: $summaryText")) {
                usedSummary = summaryText
            }
        }

        // 3. Topic memories
        for (mem in rankedMemories.filter {
            it.memoryType != MemoryType.PREFERENCE && it.memoryType != MemoryType.FACT
        }.take(2)) {
            if (appendLine("- Topic note: ${mem.content}")) {
                chosenMemories.add(mem)
            }
        }

        // 4. Relevant FTS message snippets (prioritizing older turns or cross-chat matches)
        for (snippet in rankedSnippets) {
            val origin = if (snippet.conversationId == conversationId) "Earlier turn" else "Related chat"
            val roleLabel = if (snippet.role == ChatRole.USER) "User" else "Assistant"
            val text = if (snippet.content.length > 150) snippet.content.take(147) + "..." else snippet.content
            if (appendLine("- $origin ($roleLabel): $text")) {
                chosenSnippets.add(snippet)
            }
        }

        return RetrievedContext(
            conversationSummary = usedSummary,
            relevantMemories = chosenMemories,
            relevantSnippets = chosenSnippets,
            formattedPromptBlock = sb.toString().trim()
        )
    }

    private data class OverlapStats(val score: Float, val matchedCount: Int)

    private fun scoreMemory(
        memory: ContextMemory,
        queryTokens: List<String>,
        queryBigrams: Set<String>,
        currentConversationId: Long,
        isTrivial: Boolean,
        nowMs: Long
    ): Float {
        val isSameConv = memory.conversationId == currentConversationId
        if (isTrivial || queryTokens.isEmpty()) {
            // Only surface strong same-conversation user preferences on trivial/ambiguous prompts
            return if (isSameConv && memory.memoryType == MemoryType.PREFERENCE && memory.importance >= 0.90f) {
                memory.importance * 0.45f
            } else {
                0f
            }
        }

        // Do not leak generic topic notes from unrelated conversations into another chat
        if (!isSameConv && memory.memoryType == MemoryType.TOPIC) {
            return 0f
        }

        val memTokens = memory.keywords.ifEmpty { ContextAnalyzer.tokenize(memory.content) }
        val overlap = computeOverlap(queryTokens, memTokens)
        val requiredMatches = if (!isSameConv && queryTokens.size >= 2) 2 else 1
        if (overlap.matchedCount < requiredMatches && !(isSameConv && memory.memoryType == MemoryType.PREFERENCE)) {
            return 0f
        }
        if (!isSameConv && overlap.score < 0.45f) {
            return 0f
        }

        val sameConvBoost = when {
            isSameConv -> 1.35f
            memory.memoryType == MemoryType.PREFERENCE || memory.memoryType == MemoryType.FACT -> 1.05f
            else -> 0.75f
        }

        val memBigrams = ContextAnalyzer.bigrams(ContextAnalyzer.tokenize(memory.content))
        val bigramMatches = queryBigrams.count { it in memBigrams }
        val recency = computeRecencyWeight(memory.lastAccessedAt, nowMs)

        // Same-conversation user preferences remain active with modest relevance
        val baseScore = if (memory.memoryType == MemoryType.PREFERENCE && isSameConv) {
            maxOf(overlap.score, 0.25f)
        } else {
            overlap.score
        }

        return (baseScore + bigramMatches * 0.18f) * sameConvBoost * (0.55f + 0.45f * memory.importance) * recency
    }

    private fun scoreMessage(
        cleanText: String,
        queryTokens: List<String>,
        queryBigrams: Set<String>,
        isSameConversation: Boolean,
        timestamp: Long,
        nowMs: Long
    ): Float {
        val candTokens = ContextAnalyzer.tokenize(cleanText)
        if (candTokens.isEmpty()) return 0f

        val overlap = computeOverlap(queryTokens, candTokens)
        if (overlap.score <= 0f) return 0f

        val requiredMatches = if (!isSameConversation && queryTokens.size >= 2) 2 else 1
        if (overlap.matchedCount < requiredMatches) return 0f
        if (!isSameConversation && overlap.score < 0.45f) return 0f

        val candBigrams = ContextAnalyzer.bigrams(candTokens)
        val bigramMatches = queryBigrams.count { it in candBigrams }
        val convBoost = if (isSameConversation) 1.45f else 0.85f
        val recency = computeRecencyWeight(timestamp, nowMs)

        return (overlap.score + bigramMatches * 0.20f) * convBoost * recency
    }

    private fun computeOverlap(queryTokens: List<String>, targetTokens: List<String>): OverlapStats {
        if (queryTokens.isEmpty() || targetTokens.isEmpty()) return OverlapStats(0f, 0)
        val targetSet = targetTokens.toSet()
        var matchedWeight = 0f
        var totalWeight = 0f
        var matchedCount = 0
        for (q in queryTokens) {
            val termWeight = if (q.length >= 6 || q.any { it.isDigit() }) 1.4f else 1.0f
            totalWeight += termWeight
            val matched = q in targetSet || (
                q.length >= 4 && targetSet.any { it.length >= 4 && (it.startsWith(q) || q.startsWith(it)) }
            )
            if (matched) {
                matchedWeight += termWeight
                matchedCount++
            }
        }
        return OverlapStats(
            score = if (totalWeight == 0f) 0f else matchedWeight / totalWeight,
            matchedCount = matchedCount
        )
    }

    private fun computeRecencyWeight(timestampMs: Long, nowMs: Long): Float {
        val ageHours = ((nowMs - timestampMs).coerceAtLeast(0L)) / 3_600_000.0
        // Smooth decay from 1.0 down to 0.72 over ~30 days so older durable context still ranks well
        return (0.72 + 0.28 * exp(-ageHours / 168.0)).toFloat()
    }
}
