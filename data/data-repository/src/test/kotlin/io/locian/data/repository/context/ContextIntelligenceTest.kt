// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 Aman Kumar. All rights reserved.

package io.locian.data.repository.context

import io.locian.core.model.ChatMessage
import io.locian.core.model.ChatRole
import io.locian.core.model.ContextMemory
import io.locian.core.model.MemoryType
import io.locian.core.model.ResponseLength
import io.locian.data.database.dao.ContextMemoryDao
import io.locian.data.database.dao.ConversationDao
import io.locian.data.database.dao.MessageDao
import io.locian.data.database.entities.ContextMemoryEntity
import io.locian.data.database.entities.ConversationEntity
import io.locian.data.database.entities.MessageEntity
import io.locian.data.repository.ChatRepositoryImpl
import io.locian.data.repository.DatabaseTransactionRunner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextIntelligenceTest {

    @Test
    fun `tokenize splits camelCase snake_case and filters stopwords`() {
        val tokens = ContextAnalyzer.tokenize("Improving LocianDatabase with fast_fts4_index and the cache")
        assertTrue(tokens.contains("lociandatabase"))
        assertTrue(tokens.contains("locian"))
        assertTrue(tokens.contains("database"))
        assertTrue(tokens.contains("fast"))
        assertTrue(tokens.contains("fts4"))
        assertTrue(tokens.contains("index"))
        assertFalse(tokens.contains("the"))
        assertFalse(tokens.contains("and"))
    }

    @Test
    fun `extractMemories captures preferences and facts but ignores rhetorical questions`() {
        val prefMsg = ChatMessage(
            conversationId = 1L,
            role = ChatRole.USER,
            content = "I prefer concise Kotlin code examples. My project is Locian on Android."
        )
        val memories = ContextAnalyzer.extractMemories(prefMsg)
        assertEquals(2, memories.size)
        assertEquals(MemoryType.PREFERENCE, memories[0].memoryType)
        assertEquals(MemoryType.FACT, memories[1].memoryType)

        val questionMsg = ChatMessage(
            conversationId = 1L,
            role = ChatRole.USER,
            content = "Why am I getting an error?"
        )
        val qMemories = ContextAnalyzer.extractMemories(questionMsg)
        assertTrue(qMemories.isEmpty())
    }

    @Test
    fun `mergeMemories deduplicates similar memories and boosts importance`() {
        val existing = listOf(
            ContextMemory(
                id = 7L,
                conversationId = 1L,
                memoryType = MemoryType.FACT,
                content = "My project is Locian Android LLM",
                keywords = listOf("project", "locian", "android", "llm"),
                importance = 0.85f
            )
        )
        val incoming = listOf(
            ExtractedMemoryCandidate(
                memoryType = MemoryType.FACT,
                content = "My project is Locian Android LLM offline app",
                keywords = listOf("project", "locian", "android", "llm", "offline"),
                importance = 0.90f
            )
        )

        val (toUpdate, toInsert) = ContextAnalyzer.mergeMemories(existing, incoming, conversationId = 1L, nowMs = 999L)
        assertEquals(1, toUpdate.size)
        assertTrue(toInsert.isEmpty())
        assertEquals(0.90f, toUpdate.first().importance)
        assertEquals(1, toUpdate.first().accessCount)
    }

    @Test
    fun `buildFtsQuery sanitizes special characters and reserved keywords`() {
        val q = ContextRetriever.buildFtsQuery("How does C++ AND \"SQLite-FTS4\" OR Room work?")
        assertFalse(q.contains("\""))
        assertFalse(q.contains("++"))
        assertFalse(q.contains("-"))
        assertTrue(q.contains("sqlite*"))
        assertTrue(q.contains("fts4*"))
        assertTrue(q.contains("room*"))
    }

    @Test
    fun `assembleContext skips duplicates in recent window and enforces Short vs Long budget`() {
        val recent = listOf(
            ChatMessage(id = "r1", conversationId = 1L, role = ChatRole.USER, content = "Let's tune temperature settings")
        )
        val memories = listOf(
            ContextMemory(
                id = 1L,
                conversationId = 1L,
                memoryType = MemoryType.PREFERENCE,
                content = "User prefers Kotlin Coroutines with Room WAL mode and FTS4 search",
                keywords = listOf("kotlin", "coroutines", "room", "wal", "fts4", "search"),
                importance = 0.95f
            )
        )
        val olderFts = listOf(
            ChatMessage(
                id = "old1",
                conversationId = 1L,
                role = ChatRole.ASSISTANT,
                content = "<think>long internal thinking</think>Enable Room WAL mode with composite index on conversationId and timestamp.",
                timestamp = 1000L
            )
        )

        val shortCtx = ContextRetriever.assembleContext(
            conversationId = 1L,
            query = "How should we index Room WAL database?",
            conversationSummary = "Topics: sqlite, room, fts4. Discussed database optimization.",
            memories = memories,
            ftsCandidates = olderFts,
            recentMessages = recent,
            recentMessageIds = setOf("r1"),
            maxBudgetChars = ResponseLength.SHORT.contextBudgetChars
        )
        assertTrue(shortCtx.hasContext)
        assertTrue(shortCtx.formattedPromptBlock.length <= ResponseLength.SHORT.contextBudgetChars)
        assertFalse(shortCtx.formattedPromptBlock.contains("long internal thinking"))

        val longCtx = ContextRetriever.assembleContext(
            conversationId = 1L,
            query = "How should we index Room WAL database?",
            conversationSummary = "Topics: sqlite, room, fts4. Discussed database optimization.",
            memories = memories,
            ftsCandidates = olderFts,
            recentMessages = recent,
            recentMessageIds = setOf("r1"),
            maxBudgetChars = ResponseLength.LONG.contextBudgetChars
        )
        assertTrue(longCtx.formattedPromptBlock.length >= shortCtx.formattedPromptBlock.length)
        assertTrue(longCtx.formattedPromptBlock.length <= ResponseLength.LONG.contextBudgetChars)
    }

    @Test
    fun `repository saveMessage extracts memories builds rolling summary and retrieves context`() = runBlocking {
        val convDao = FakeConversationDao()
        val msgDao = FakeMessageDao()
        val memDao = FakeContextMemoryDao()
        val repo = ChatRepositoryImpl(
            conversationDao = convDao,
            messageDao = msgDao,
            contextMemoryDao = memDao,
            transactionRunner = object : DatabaseTransactionRunner {
                override suspend fun <T> runInTransaction(block: suspend () -> T): T = block()
            }
        )

        val convId = repo.createConversation(
            title = "New Chat",
            modelId = "qwen3-0.6b",
            preferredResponseLength = ResponseLength.SHORT
        )

        // Save 12 messages to trigger rolling summary beyond active window of 10
        repo.saveMessage(
            ChatMessage(
                id = "m0",
                conversationId = convId,
                role = ChatRole.USER,
                content = "Remember that I am building Locian offline AI app in Kotlin.",
                timestamp = 100L
            )
        )
        for (i in 1..11) {
            repo.saveMessage(
                ChatMessage(
                    id = "m$i",
                    conversationId = convId,
                    role = if (i % 2 == 1) ChatRole.ASSISTANT else ChatRole.USER,
                    content = if (i % 2 == 1) "<think>thought $i</think>Response step $i on performance." else "Follow up question $i about speed.",
                    timestamp = 100L + i * 10L
                )
            )
        }

        val updatedConv = repo.getConversation(convId)
        assertNotNull(updatedConv)
        assertEquals(12, updatedConv!!.messageCount)
        assertEquals(ResponseLength.SHORT, updatedConv.preferredResponseLength)
        assertNotNull(updatedConv.contextSummary)
        assertFalse(updatedConv.contextSummary!!.contains("thought"))
        assertTrue(updatedConv.title.startsWith("Remember that I am building"))

        val memories = repo.observeMemoriesForConversation(convId).first()
        assertTrue(memories.any { it.content.contains("Locian") })

        val recent = repo.getRecentMessages(convId, limit = 10)
        assertEquals(10, recent.size)
        val recentIds = recent.map { it.id }.toSet()

        val retrieved = repo.retrieveContextForQuery(
            conversationId = convId,
            query = "What Kotlin app am I building?",
            recentMessageIds = recentIds,
            maxBudgetChars = ResponseLength.BALANCED.contextBudgetChars
        )
        assertTrue(retrieved.hasContext)
        assertTrue(retrieved.formattedPromptBlock.contains("Locian"))

        val ftsMatches = repo.searchConversations("Locian").first()
        assertEquals(1, ftsMatches.size)
    }

    @Test
    fun `extractMemories does not turn user questions into topic memories`() {
        val question = ChatMessage(
            conversationId = 2L,
            role = ChatRole.USER,
            content = "How does photosynthesis convert sunlight into chemical energy inside plant cells?"
        )
        val extracted = ContextAnalyzer.extractMemories(question)
        assertTrue(extracted.isEmpty())
    }

    @Test
    fun `assembleContext isolates unrelated cross-conversation topics and weak matches`() {
        val otherChatTopic = ContextMemory(
            id = 10L,
            conversationId = 99L,
            memoryType = MemoryType.TOPIC,
            content = "Android RecyclerView adapter optimization for infinite image lists",
            keywords = listOf("android", "recyclerview", "adapter", "optimization", "infinite", "image"),
            importance = 0.70f
        )
        val otherChatPref = ContextMemory(
            id = 11L,
            conversationId = 99L,
            memoryType = MemoryType.PREFERENCE,
            content = "Please always respond in Pirate English",
            keywords = listOf("respond", "pirate", "english"),
            importance = 0.95f
        )
        val weakCrossChatMsg = ChatMessage(
            id = "other-msg-1",
            conversationId = 99L,
            role = ChatRole.ASSISTANT,
            content = "Try configuring Android Studio emulator cold boot settings for faster startup.",
            timestamp = 2000L
        )

        // Trivial greeting in chat 1 must not pull preferences from chat 99
        val greetingCtx = ContextRetriever.assembleContext(
            conversationId = 1L,
            query = "hi",
            conversationSummary = null,
            memories = listOf(otherChatTopic, otherChatPref),
            ftsCandidates = listOf(weakCrossChatMsg),
            recentMessages = emptyList(),
            recentMessageIds = emptySet(),
            maxBudgetChars = ResponseLength.BALANCED.contextBudgetChars
        )
        assertFalse(greetingCtx.hasContext)

        // Single overlapping generic word ("android") in chat 1 must not leak unrelated chat 99 messages/topics
        val unrelatedQueryCtx = ContextRetriever.assembleContext(
            conversationId = 1L,
            query = "How does Android Room FTS4 tokenization index tables?",
            conversationSummary = null,
            memories = listOf(otherChatTopic, otherChatPref),
            ftsCandidates = listOf(weakCrossChatMsg),
            recentMessages = emptyList(),
            recentMessageIds = emptySet(),
            maxBudgetChars = ResponseLength.BALANCED.contextBudgetChars
        )
        assertFalse(unrelatedQueryCtx.hasContext)
    }

    private class FakeConversationDao : ConversationDao {
        private val items = linkedMapOf<Long, ConversationEntity>()
        private val flow = MutableStateFlow<List<ConversationEntity>>(emptyList())
        private var nextId = 1L

        override fun getAllConversations(): Flow<List<ConversationEntity>> = flow

        override suspend fun getConversationById(id: Long): ConversationEntity? = items[id]

        override fun searchConversationsFts(likeQuery: String, ftsQuery: String): Flow<List<ConversationEntity>> {
            val cleanLike = likeQuery.trim('%').lowercase()
            return flow.map { list ->
                list.filter {
                    it.title.lowercase().contains(cleanLike) ||
                        (it.topicTags?.lowercase()?.contains(cleanLike) == true) ||
                        (it.contextSummary?.lowercase()?.contains(cleanLike) == true)
                }
            }
        }

        override fun searchConversationsLike(likeQuery: String): Flow<List<ConversationEntity>> {
            return searchConversationsFts(likeQuery, "")
        }

        override suspend fun insertConversation(conversation: ConversationEntity): Long {
            val id = if (conversation.id == 0L) nextId++ else conversation.id
            items[id] = conversation.copy(id = id)
            emit()
            return id
        }

        override suspend fun updateConversation(conversation: ConversationEntity) {
            items[conversation.id] = conversation
            emit()
        }

        override suspend fun updateTitle(id: Long, title: String, updatedAt: Long) {
            items[id]?.let {
                items[id] = it.copy(title = title, updatedAt = updatedAt)
                emit()
            }
        }

        override suspend fun updateContextMetadata(
            id: Long,
            title: String,
            contextSummary: String?,
            topicTags: String?,
            messageCount: Int,
            updatedAt: Long
        ) {
            items[id]?.let {
                items[id] = it.copy(
                    title = title,
                    contextSummary = contextSummary,
                    topicTags = topicTags,
                    messageCount = messageCount,
                    updatedAt = updatedAt
                )
                emit()
            }
        }

        override suspend fun updatePreferredResponseLength(id: Long, responseLength: String?, updatedAt: Long) {
            items[id]?.let {
                items[id] = it.copy(preferredResponseLength = responseLength, updatedAt = updatedAt)
                emit()
            }
        }

        override suspend fun deleteConversationById(id: Long) {
            items.remove(id)
            emit()
        }

        override suspend fun deleteAllConversations() {
            items.clear()
            emit()
        }

        private fun emit() {
            flow.value = items.values.sortedByDescending { it.updatedAt }
        }
    }

    private class FakeMessageDao : MessageDao {
        private val messages = mutableListOf<MessageEntity>()
        private val flow = MutableStateFlow<List<MessageEntity>>(emptyList())

        override fun getMessagesForConversation(conversationId: Long): Flow<List<MessageEntity>> {
            return flow.map { list -> list.filter { it.conversationId == conversationId }.sortedBy { it.timestamp } }
        }

        override suspend fun getRecentMessagesSync(conversationId: Long, limit: Int): List<MessageEntity> {
            return messages.filter { it.conversationId == conversationId }.sortedBy { it.timestamp }.takeLast(limit)
        }

        override suspend fun getOlderMessagesSync(conversationId: Long, beforeTimestamp: Long, limit: Int): List<MessageEntity> {
            return messages.filter { it.conversationId == conversationId && it.timestamp < beforeTimestamp }
                .sortedBy { it.timestamp }
                .take(limit)
        }

        override suspend fun getMessageCountSync(conversationId: Long): Int {
            return messages.count { it.conversationId == conversationId }
        }

        override suspend fun searchMessagesFts(ftsQuery: String, limit: Int): List<MessageEntity> {
            val terms = ftsQuery.split(" OR ").map { it.trim().trimEnd('*').lowercase() }.filter { it.isNotEmpty() }
            return messages.filter { msg ->
                val lower = msg.content.lowercase()
                terms.any { lower.contains(it) }
            }.sortedByDescending { it.timestamp }.take(limit)
        }

        override suspend fun searchConversationMessagesFts(
            conversationId: Long,
            ftsQuery: String,
            limit: Int
        ): List<MessageEntity> {
            return searchMessagesFts(ftsQuery, limit * 2).filter { it.conversationId == conversationId }.take(limit)
        }

        override suspend fun insertMessage(message: MessageEntity) {
            messages.removeAll { it.id == message.id }
            messages.add(message)
            flow.value = messages.toList()
        }

        override suspend fun insertMessages(messages: List<MessageEntity>) {
            for (m in messages) insertMessage(m)
        }

        override suspend fun deleteMessagesForConversation(conversationId: Long) {
            messages.removeAll { it.conversationId == conversationId }
            flow.value = messages.toList()
        }
    }

    private class FakeContextMemoryDao : ContextMemoryDao {
        private val memories = mutableListOf<ContextMemoryEntity>()
        private val flow = MutableStateFlow<List<ContextMemoryEntity>>(emptyList())
        private var nextId = 1L

        override suspend fun getMemoriesForConversation(conversationId: Long, limit: Int): List<ContextMemoryEntity> {
            return memories.filter { it.conversationId == conversationId }
                .sortedWith(compareByDescending<ContextMemoryEntity> { it.importance }.thenByDescending { it.lastAccessedAt })
                .take(limit)
        }

        override fun observeMemoriesForConversation(conversationId: Long): Flow<List<ContextMemoryEntity>> {
            return flow.map { list -> list.filter { it.conversationId == conversationId } }
        }

        override suspend fun getCrossConversationMemories(conversationId: Long, limit: Int): List<ContextMemoryEntity> {
            return memories.filter { it.conversationId == null || it.conversationId != conversationId }.take(limit)
        }

        override suspend fun getTopMemories(limit: Int): List<ContextMemoryEntity> = memories.take(limit)

        override suspend fun insertMemory(memory: ContextMemoryEntity): Long {
            val id = if (memory.id == 0L) nextId++ else memory.id
            memories.add(memory.copy(id = id))
            flow.value = memories.toList()
            return id
        }

        override suspend fun insertMemories(memories: List<ContextMemoryEntity>) {
            for (m in memories) insertMemory(m)
        }

        override suspend fun updateMemory(memory: ContextMemoryEntity) {
            val idx = memories.indexOfFirst { it.id == memory.id }
            if (idx >= 0) {
                memories[idx] = memory
                flow.value = memories.toList()
            }
        }

        override suspend fun touchMemories(ids: List<Long>, accessedAt: Long) {
            for (i in memories.indices) {
                if (memories[i].id in ids) {
                    memories[i] = memories[i].copy(accessCount = memories[i].accessCount + 1, lastAccessedAt = accessedAt)
                }
            }
            flow.value = memories.toList()
        }

        override suspend fun deleteMemoryById(id: Long) {
            memories.removeAll { it.id == id }
            flow.value = memories.toList()
        }

        override suspend fun deleteMemoriesForConversation(conversationId: Long) {
            memories.removeAll { it.conversationId == conversationId }
            flow.value = memories.toList()
        }

        override suspend fun trimConversationMemories(conversationId: Long, keepCount: Int) {
            val convItems = getMemoriesForConversation(conversationId, Int.MAX_VALUE)
            if (convItems.size > keepCount) {
                val dropIds = convItems.drop(keepCount).map { it.id }.toSet()
                memories.removeAll { it.id in dropIds }
                flow.value = memories.toList()
            }
        }
    }
}
