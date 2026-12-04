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

package io.locian.data.repository

import androidx.room.withTransaction
import io.locian.core.model.ChatMessage
import io.locian.core.model.ChatRole
import io.locian.core.model.ContextMemory
import io.locian.core.model.Conversation
import io.locian.core.model.ResponseLength
import io.locian.core.model.RetrievedContext
import io.locian.data.database.LocianDatabase
import io.locian.data.database.dao.ContextMemoryDao
import io.locian.data.database.dao.ConversationDao
import io.locian.data.database.dao.MessageDao
import io.locian.data.database.entities.ContextMemoryEntity
import io.locian.data.database.entities.ConversationEntity
import io.locian.data.database.entities.MessageEntity
import io.locian.data.repository.context.ContextAnalyzer
import io.locian.data.repository.context.ContextRetriever
import io.locian.domain.inference.repository.ChatRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

interface DatabaseTransactionRunner {
    suspend fun <T> runInTransaction(block: suspend () -> T): T
}

@Singleton
class RoomTransactionRunner @Inject constructor(
    private val database: LocianDatabase
) : DatabaseTransactionRunner {
    override suspend fun <T> runInTransaction(block: suspend () -> T): T {
        return database.withTransaction { block() }
    }
}

@Singleton
class ChatRepositoryImpl @Inject constructor(
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
    private val contextMemoryDao: ContextMemoryDao,
    private val transactionRunner: DatabaseTransactionRunner
) : ChatRepository {

    companion object {
        private const val ACTIVE_WINDOW_MESSAGES = 10
        private const val SUMMARY_FETCH_WINDOW = 24
        private const val MAX_MEMORIES_PER_CONVERSATION = 30
    }

    override fun getAllConversations(): Flow<List<Conversation>> {
        return conversationDao.getAllConversations().map { list ->
            list.map { it.toDomain() }
        }
    }

    override fun searchConversations(query: String): Flow<List<Conversation>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return getAllConversations()
        }
        val likeQuery = "%$trimmed%"
        val ftsQuery = ContextRetriever.buildFtsQuery(trimmed)
        val flow = if (ftsQuery.isNotBlank()) {
            conversationDao.searchConversationsFts(likeQuery, ftsQuery)
        } else {
            conversationDao.searchConversationsLike(likeQuery)
        }
        return flow.map { list -> list.map { it.toDomain() } }
    }

    override suspend fun getConversation(id: Long): Conversation? {
        return withContext(Dispatchers.IO) {
            conversationDao.getConversationById(id)?.toDomain()
        }
    }

    override suspend fun createConversation(
        title: String,
        modelId: String,
        systemPrompt: String?,
        preferredResponseLength: ResponseLength?
    ): Long {
        return withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val entity = ConversationEntity(
                title = title,
                modelId = modelId,
                systemPrompt = systemPrompt,
                preferredResponseLength = preferredResponseLength?.name,
                messageCount = 0,
                createdAt = now,
                updatedAt = now
            )
            conversationDao.insertConversation(entity)
        }
    }

    override suspend fun updateConversationTitle(id: Long, title: String) {
        withContext(Dispatchers.IO) {
            conversationDao.updateTitle(id, title)
        }
    }

    override suspend fun updatePreferredResponseLength(
        conversationId: Long,
        responseLength: ResponseLength?
    ) {
        withContext(Dispatchers.IO) {
            conversationDao.updatePreferredResponseLength(conversationId, responseLength?.name)
        }
    }

    override suspend fun deleteConversation(id: Long) {
        withContext(Dispatchers.IO) {
            conversationDao.deleteConversationById(id)
        }
    }

    override fun getMessages(conversationId: Long): Flow<List<ChatMessage>> {
        return messageDao.getMessagesForConversation(conversationId).map { list ->
            list.map { it.toDomain() }
        }
    }

    override suspend fun getRecentMessages(conversationId: Long, limit: Int): List<ChatMessage> {
        return withContext(Dispatchers.IO) {
            messageDao.getRecentMessagesSync(conversationId, limit).map { it.toDomain() }
        }
    }

    override suspend fun saveMessage(message: ChatMessage) {
        withContext(Dispatchers.IO) {
            try {
                transactionRunner.runInTransaction {
                    val conv = conversationDao.getConversationById(message.conversationId)
                        ?: return@runInTransaction

                    val now = System.currentTimeMillis()
                    messageDao.insertMessage(MessageEntity.fromDomain(message))

                    // Extract and merge structured context memories from this message
                    val candidates = ContextAnalyzer.extractMemories(message)
                    if (candidates.isNotEmpty()) {
                        val existing = contextMemoryDao
                            .getMemoriesForConversation(conv.id, limit = 40)
                            .map { it.toDomain() }
                        val (toUpdate, toInsert) = ContextAnalyzer.mergeMemories(
                            existing = existing,
                            candidates = candidates,
                            conversationId = conv.id,
                            nowMs = now
                        )
                        for (updated in toUpdate) {
                            contextMemoryDao.updateMemory(ContextMemoryEntity.fromDomain(updated))
                        }
                        if (toInsert.isNotEmpty()) {
                            contextMemoryDao.insertMemories(toInsert.map { ContextMemoryEntity.fromDomain(it) })
                            contextMemoryDao.trimConversationMemories(conv.id, MAX_MEMORIES_PER_CONVERSATION)
                        }
                    }

                    // Update rolling conversation summary & topic tags for fast future context retrieval
                    val totalCount = messageDao.getMessageCountSync(conv.id)
                    val recentWindow = messageDao
                        .getRecentMessagesSync(conv.id, SUMMARY_FETCH_WINDOW)
                        .map { it.toDomain() }
                    val topicTags = ContextAnalyzer.extractTopicTags(recentWindow, maxTags = 6)

                    val updatedSummary = if (totalCount > ACTIVE_WINDOW_MESSAGES && recentWindow.size > ACTIVE_WINDOW_MESSAGES) {
                        val evictedTurns = recentWindow.dropLast(ACTIVE_WINDOW_MESSAGES)
                        val anchorTurns = if (totalCount > SUMMARY_FETCH_WINDOW) {
                            messageDao.getOlderMessagesSync(
                                conversationId = conv.id,
                                beforeTimestamp = recentWindow.first().timestamp,
                                limit = 2
                            ).map { it.toDomain() }
                        } else {
                            emptyList()
                        }
                        ContextAnalyzer.buildRollingSummary(anchorTurns + evictedTurns, topicTags)
                            ?: conv.contextSummary
                    } else {
                        conv.contextSummary
                    }

                    val updatedTitle = if (
                        message.role == ChatRole.USER &&
                        (conv.title == "New Chat" || conv.title.isBlank())
                    ) {
                        val cleanTitle = message.content.trim()
                        if (cleanTitle.length > 36) cleanTitle.take(36) + "..." else cleanTitle
                    } else {
                        conv.title
                    }

                    conversationDao.updateContextMetadata(
                        id = conv.id,
                        title = updatedTitle,
                        contextSummary = updatedSummary,
                        topicTags = topicTags.takeIf { it.isNotEmpty() }?.joinToString(","),
                        messageCount = totalCount,
                        updatedAt = now
                    )
                }
            } catch (e: Exception) {
                android.util.Log.e("ChatRepository", "Failed to save message: ${e.localizedMessage}", e)
            }
        }
    }

    override suspend fun clearMessagesForConversation(conversationId: Long) {
        withContext(Dispatchers.IO) {
            transactionRunner.runInTransaction {
                messageDao.deleteMessagesForConversation(conversationId)
                contextMemoryDao.deleteMemoriesForConversation(conversationId)
                val conv = conversationDao.getConversationById(conversationId) ?: return@runInTransaction
                conversationDao.updateContextMetadata(
                    id = conversationId,
                    title = conv.title,
                    contextSummary = null,
                    topicTags = null,
                    messageCount = 0,
                    updatedAt = System.currentTimeMillis()
                )
            }
        }
    }

    override suspend fun retrieveContextForQuery(
        conversationId: Long,
        query: String,
        recentMessageIds: Set<String>,
        maxBudgetChars: Int
    ): RetrievedContext {
        return withContext(Dispatchers.IO) {
            if (maxBudgetChars <= 0) return@withContext RetrievedContext()

            val conv = conversationDao.getConversationById(conversationId)
            val convMemories = contextMemoryDao.getMemoriesForConversation(conversationId, limit = 20)
            val crossMemories = contextMemoryDao.getCrossConversationMemories(conversationId, limit = 12)
            val allMemories = (convMemories + crossMemories).distinctBy { it.id }.map { it.toDomain() }

            val recentMsgs = messageDao.getRecentMessagesSync(conversationId, limit = 8).map { it.toDomain() }

            val ftsQuery = ContextRetriever.buildFtsQuery(query)
            val ftsHits = if (ftsQuery.isNotBlank() && !ContextAnalyzer.isTrivialQuery(query)) {
                val sameChatHits = runCatching {
                    messageDao.searchConversationMessagesFts(conversationId, ftsQuery, limit = 8)
                }.getOrDefault(emptyList())
                val globalHits = runCatching {
                    messageDao.searchMessagesFts(ftsQuery, limit = 8)
                }.getOrDefault(emptyList())
                (sameChatHits + globalHits).distinctBy { it.id }.map { it.toDomain() }
            } else {
                emptyList()
            }

            val retrieved = ContextRetriever.assembleContext(
                conversationId = conversationId,
                query = query,
                conversationSummary = conv?.contextSummary,
                memories = allMemories,
                ftsCandidates = ftsHits,
                recentMessages = recentMsgs,
                recentMessageIds = recentMessageIds,
                maxBudgetChars = maxBudgetChars
            )

            val usedIds = retrieved.relevantMemories.map { it.id }.filter { it > 0L }
            if (usedIds.isNotEmpty()) {
                runCatching { contextMemoryDao.touchMemories(usedIds) }
            }

            retrieved
        }
    }

    override fun observeMemoriesForConversation(conversationId: Long): Flow<List<ContextMemory>> {
        return contextMemoryDao.observeMemoriesForConversation(conversationId).map { list ->
            list.map { it.toDomain() }
        }
    }

    override suspend fun deleteMemory(memoryId: Long) {
        withContext(Dispatchers.IO) {
            contextMemoryDao.deleteMemoryById(memoryId)
        }
    }
}
