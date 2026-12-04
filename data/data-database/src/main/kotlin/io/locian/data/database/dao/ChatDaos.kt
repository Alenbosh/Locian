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

package io.locian.data.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import io.locian.data.database.entities.ContextMemoryEntity
import io.locian.data.database.entities.ConversationEntity
import io.locian.data.database.entities.MessageEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    fun getAllConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun getConversationById(id: Long): ConversationEntity?

    @Query(
        """
        SELECT DISTINCT c.* FROM conversations AS c
        LEFT JOIN messages AS m ON c.id = m.conversationId
        WHERE c.title LIKE :likeQuery
           OR IFNULL(c.topicTags, '') LIKE :likeQuery
           OR m.rowid IN (SELECT rowid FROM messages_fts WHERE messages_fts MATCH :ftsQuery)
        ORDER BY c.updatedAt DESC
        """
    )
    fun searchConversationsFts(likeQuery: String, ftsQuery: String): Flow<List<ConversationEntity>>

    @Query(
        """
        SELECT DISTINCT c.* FROM conversations AS c
        LEFT JOIN messages AS m ON c.id = m.conversationId
        WHERE c.title LIKE :likeQuery
           OR IFNULL(c.topicTags, '') LIKE :likeQuery
           OR IFNULL(m.content, '') LIKE :likeQuery
        ORDER BY c.updatedAt DESC
        """
    )
    fun searchConversationsLike(likeQuery: String): Flow<List<ConversationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertConversation(conversation: ConversationEntity): Long

    @Update
    suspend fun updateConversation(conversation: ConversationEntity)

    @Query("UPDATE conversations SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateTitle(id: Long, title: String, updatedAt: Long = System.currentTimeMillis())

    @Query(
        """
        UPDATE conversations
        SET title = :title,
            contextSummary = :contextSummary,
            topicTags = :topicTags,
            messageCount = :messageCount,
            updatedAt = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateContextMetadata(
        id: Long,
        title: String,
        contextSummary: String?,
        topicTags: String?,
        messageCount: Int,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE conversations SET preferredResponseLength = :responseLength, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updatePreferredResponseLength(
        id: Long,
        responseLength: String?,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteConversationById(id: Long)

    @Query("DELETE FROM conversations")
    suspend fun deleteAllConversations()
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC")
    fun getMessagesForConversation(conversationId: Long): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT * FROM (
            SELECT * FROM messages
            WHERE conversationId = :conversationId
            ORDER BY timestamp DESC
            LIMIT :limit
        )
        ORDER BY timestamp ASC
        """
    )
    suspend fun getRecentMessagesSync(conversationId: Long, limit: Int): List<MessageEntity>

    @Query(
        """
        SELECT * FROM messages
        WHERE conversationId = :conversationId AND timestamp < :beforeTimestamp
        ORDER BY timestamp ASC
        LIMIT :limit
        """
    )
    suspend fun getOlderMessagesSync(conversationId: Long, beforeTimestamp: Long, limit: Int): List<MessageEntity>

    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId")
    suspend fun getMessageCountSync(conversationId: Long): Int

    @Query(
        """
        SELECT m.* FROM messages AS m
        INNER JOIN messages_fts AS fts ON m.rowid = fts.rowid
        WHERE messages_fts MATCH :ftsQuery
        ORDER BY m.timestamp DESC
        LIMIT :limit
        """
    )
    suspend fun searchMessagesFts(ftsQuery: String, limit: Int): List<MessageEntity>

    @Query(
        """
        SELECT m.* FROM messages AS m
        INNER JOIN messages_fts AS fts ON m.rowid = fts.rowid
        WHERE m.conversationId = :conversationId AND messages_fts MATCH :ftsQuery
        ORDER BY m.timestamp DESC
        LIMIT :limit
        """
    )
    suspend fun searchConversationMessagesFts(
        conversationId: Long,
        ftsQuery: String,
        limit: Int
    ): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(messages: List<MessageEntity>)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteMessagesForConversation(conversationId: Long)
}

@Dao
interface ContextMemoryDao {
    @Query(
        """
        SELECT * FROM context_memories
        WHERE conversationId = :conversationId
        ORDER BY importance DESC, lastAccessedAt DESC
        LIMIT :limit
        """
    )
    suspend fun getMemoriesForConversation(conversationId: Long, limit: Int): List<ContextMemoryEntity>

    @Query(
        """
        SELECT * FROM context_memories
        WHERE conversationId = :conversationId
        ORDER BY importance DESC, lastAccessedAt DESC
        """
    )
    fun observeMemoriesForConversation(conversationId: Long): Flow<List<ContextMemoryEntity>>

    @Query(
        """
        SELECT * FROM context_memories
        WHERE conversationId IS NULL OR conversationId != :conversationId
        ORDER BY importance DESC, lastAccessedAt DESC
        LIMIT :limit
        """
    )
    suspend fun getCrossConversationMemories(conversationId: Long, limit: Int): List<ContextMemoryEntity>

    @Query(
        """
        SELECT * FROM context_memories
        ORDER BY importance DESC, lastAccessedAt DESC
        LIMIT :limit
        """
    )
    suspend fun getTopMemories(limit: Int): List<ContextMemoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMemory(memory: ContextMemoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMemories(memories: List<ContextMemoryEntity>)

    @Update
    suspend fun updateMemory(memory: ContextMemoryEntity)

    @Query("UPDATE context_memories SET accessCount = accessCount + 1, lastAccessedAt = :accessedAt WHERE id IN (:ids)")
    suspend fun touchMemories(ids: List<Long>, accessedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM context_memories WHERE id = :id")
    suspend fun deleteMemoryById(id: Long)

    @Query("DELETE FROM context_memories WHERE conversationId = :conversationId")
    suspend fun deleteMemoriesForConversation(conversationId: Long)

    @Query(
        """
        DELETE FROM context_memories
        WHERE conversationId = :conversationId
          AND id NOT IN (
              SELECT id FROM context_memories
              WHERE conversationId = :conversationId
              ORDER BY importance DESC, lastAccessedAt DESC
              LIMIT :keepCount
          )
        """
    )
    suspend fun trimConversationMemories(conversationId: Long, keepCount: Int)
}
